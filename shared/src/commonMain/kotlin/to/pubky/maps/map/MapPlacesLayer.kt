package to.pubky.maps.map

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import to.pubky.maps.config.reaches
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.KeptPubkyPlaces
import to.pubky.maps.place.FollowedPlaceSource
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.MapPlace
import to.pubky.maps.place.PlaceData
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.areaPlaces
import to.pubky.maps.place.resolveAddressPlaceName
import to.pubky.maps.place.splitViewBoxes
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.TAG_LABELS_BY_VALUE
import to.pubky.maps.search.categoryOf
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.search.osmIdFromUrl
import to.pubky.maps.search.schemaTypeLabel
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** Which fallback source supplied the map's Pubky places while Pinakes could not be reached. */
enum class MapPlacesFallback {
    Followed,
    OfflineAreas,
    FollowedAndOffline,
}

/** The places Pinakes holds in the area last asked for. */
data class MapPlacesState(
    val places: List<MapPlace> = emptyList(),
    /** The area they are for; null before the first answer. */
    val area: GeoBox? = null,
    /** Pinakes had more places in the area than the cap. */
    val truncated: Boolean = false,
    /** The map is zoomed out too far to show them. */
    val hidden: Boolean = true,
    /** Non-null when Pinakes failed and a fallback source answered for the view. */
    val fallback: MapPlacesFallback? = null,
    /** True while asking Pinakes or fallback sources for the current view. */
    val loading: Boolean = false,
    /** True when the last fetch failed and no places (including fallbacks) could be shown. */
    val unreachable: Boolean = false,
)

/**
 * The map's Pubky places layer: the places people referenced on Pubky in view, from Pinakes'
 * `search?bbox=&type=Place&referenced=true`, until Pinakes has a cluster endpoint. Asked when the
 * camera stops, from zoom [MIN_ZOOM] in, for the view grown by half on each side (so small pans need
 * no request), at most [MAX_PAGES] pages of up to 500 (a Pinakes' own `search_page` when smaller),
 * the most active first ([areaPlaces]: a page whose cursor fails asks the area again from its first
 * page, once). Asked again when the view leaves that area, when it was cut at the cap and the user
 * zoomed in two levels, or after [maxAge].
 * When every Pinakes server fails, the places kept for the offline areas ([offline]) are shown where
 * one overlaps the asked area, and elsewhere what is shown stays.
 */
class MapPlacesLayer(
    private val data: PlaceData,
    private val scope: CoroutineScope,
    private val clock: Clock = Clock.System,
    private val maxAge: Duration = 5.minutes,
    /** Told when every Pinakes server failed (the map names it) and when one answers again. */
    private val health: ServiceHealth? = null,
    /** The Pubky places of the offline areas, read on [io]. */
    private val offline: KeptPubkyPlaces? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Direct homeserver reader for places of people the user follows when Pinakes fails. */
    private val followed: FollowedPlaceSource? = null,
    private val viewer: () -> String? = { null },
) {
    private val _state = MutableStateFlow(MapPlacesState())
    val state: StateFlow<MapPlacesState> = _state.asStateFlow()

    private var job: Job? = null
    private var askToken = 0L
    private var asked: Asked? = null
    private var shownFollowed: List<MapPlace> = emptyList()

    /** The view the camera last stopped on, asked again by the map's Try again. */
    private var lastView: Pair<GeoBox, Double>? = null

    init {
        // The map's Try again: the last view's places again where the layer shows; further out than
        // [MIN_ZOOM], or before the map has rested anywhere (Pinakes missing from a link's card), one
        // page of a grid cell at the view's centre, drawn nowhere, only to hear whether Pinakes answers.
        health?.whenTriedAgain(ServicePart.Pinakes) { retry() }
    }

    /** Re-asks the last resting view (or probes Pinakes when zoomed out / before first view). */
    fun retry(): Boolean {
        val last = lastView
        if (last != null && last.second reaches MIN_ZOOM) {
            asked = null
            onCameraIdle(last.first, last.second, forceFollowed = true)
        } else {
            askWhetherPinakesAnswers(last?.first)
        }
        return true
    }

    private data class Asked(
        val area: GeoBox,
        val zoom: Double,
        val at: Instant,
        val truncated: Boolean,
    )

    private fun askWhetherPinakesAnswers(view: GeoBox?) {
        val lon = view?.let { (it.west + it.east) / 2 } ?: 0.0
        val lat = view?.let { (it.south + it.north) / 2 } ?: 0.0
        val cell =
            GeoBox(
                west = lon,
                south = lat,
                east = minOf(lon + GRID_DEGREES, 180.0),
                north = minOf(lat + GRID_DEGREES, 90.0),
            ).snappedOutward(GRID_DEGREES)
        scope.launch {
            when (data.placesIn(cell, cursor = null)) {
                is SourceAnswer.Answered -> health?.recovered(ServicePart.Pinakes)
                SourceAnswer.Unreachable -> health?.failed(ServicePart.Pinakes)
            }
        }
    }

    /** The camera stopped on [view] at [zoom]. */
    fun onCameraIdle(
        view: GeoBox,
        zoom: Double,
        forceFollowed: Boolean = false,
    ) {
        lastView = view to zoom
        if (!(zoom reaches MIN_ZOOM)) {
            _state.value = _state.value.copy(hidden = true, loading = false, unreachable = false)
            return
        }
        val inFlight = job?.isActive == true
        _state.value = _state.value.copy(hidden = false, loading = inFlight)
        val last = asked
        val fresh =
            !forceFollowed &&
                last != null &&
                last.area.contains(view) &&
                clock.now() - last.at < maxAge &&
                !(last.truncated && zoom >= last.zoom + 2)
        if (fresh) return
        val area = view.expandedBy(0.5).snappedOutward(GRID_DEGREES)
        asked = Asked(area, zoom, clock.now(), truncated = false)
        val token = ++askToken
        job?.cancel()
        _state.value = _state.value.copy(loading = true, unreachable = false)
        job =
            scope.launch {
                val fetched = data.areaPlaces(area, MAX_PAGES)
                if (askToken != token) return@launch
                if (fetched == null) {
                    // Asked again on the next stop of the camera.
                    asked = null
                    health?.failed(ServicePart.Pinakes)
                    val kept = keptIn(area)
                    if (askToken != token) return@launch
                    val carriedFollowed = shownFollowed.filter { area.contains(it.lat, it.lon) }
                    if (kept != null || carriedFollowed.isNotEmpty()) {
                        val initial = (kept.orEmpty() + carriedFollowed).distinctBy { it.uri }
                        val initialFallback =
                            when {
                                !kept.isNullOrEmpty() && carriedFollowed.isNotEmpty() -> MapPlacesFallback.FollowedAndOffline
                                !kept.isNullOrEmpty() -> MapPlacesFallback.OfflineAreas
                                carriedFollowed.isNotEmpty() -> MapPlacesFallback.Followed
                                else -> null
                            }
                        _state.value =
                            MapPlacesState(
                                initial,
                                area,
                                initial.size >= MAX_PLACES,
                                hidden = _state.value.hidden,
                                fallback = initialFallback,
                                loading = activeViewerLoading(viewer(), followed),
                                unreachable = false,
                            )
                    }
                    val activeViewer = viewer()
                    val followedPlaces =
                        if (activeViewer != null && followed != null) {
                            (followed.placesIn(area, activeViewer, force = forceFollowed) as? SourceAnswer.Answered)?.value.orEmpty()
                        } else {
                            emptyList()
                        }
                    if (askToken != token) return@launch
                    shownFollowed = followedPlaces
                    if (kept == null && followedPlaces.isEmpty()) {
                        if (carriedFollowed.isNotEmpty()) {
                            _state.value = _state.value.copy(places = emptyList(), fallback = null, loading = false, unreachable = true)
                        } else {
                            _state.value = _state.value.copy(fallback = null, loading = false, unreachable = true)
                        }
                        return@launch
                    }
                    val merged = (kept.orEmpty() + followedPlaces).distinctBy { it.uri }
                    val fallback =
                        when {
                            followedPlaces.isNotEmpty() && !kept.isNullOrEmpty() -> MapPlacesFallback.FollowedAndOffline
                            followedPlaces.isNotEmpty() -> MapPlacesFallback.Followed
                            !kept.isNullOrEmpty() -> MapPlacesFallback.OfflineAreas
                            else -> null
                        }
                    _state.value =
                        MapPlacesState(
                            merged,
                            area,
                            merged.size >= MAX_PLACES,
                            hidden = _state.value.hidden,
                            fallback = fallback,
                            loading = false,
                            unreachable = false,
                        )
                    return@launch
                }
                shownFollowed = emptyList()
                health?.recovered(ServicePart.Pinakes)
                asked = asked?.copy(truncated = fetched.more)
                _state.value = MapPlacesState(fetched.places, area, fetched.more, hidden = _state.value.hidden)
            }
    }

    private fun activeViewerLoading(
        viewer: String?,
        followed: FollowedPlaceSource?,
    ): Boolean = viewer != null && followed != null

    /** The kept places in [area]; null without an offline area there, or when they cannot be read. */
    private suspend fun keptIn(area: GeoBox): List<MapPlace>? {
        val kept = offline ?: return null
        return withContext(io) {
            try {
                kept.placesIn(area, MAX_PLACES)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
    }

    companion object {
        /** Below this zoom an area holds too many places for a request; a cluster endpoint will lift it. */
        const val MIN_ZOOM = 12.0

        /**
         * Up to 1,000 places (fewer from a Pinakes with pages under 500): enough for a city centre,
         * cheap for Pinakes' 120 requests a minute.
         */
        const val MAX_PAGES = 2

        /** As many places as [MAX_PAGES] pages of Pinakes hold. */
        private const val MAX_PLACES = MAX_PAGES * 500L

        /**
         * Asked areas are widened to a 1/16° grid (about 7 km), so a request never says where exactly the
         * user looks, and nearby views ask for the same area.
         */
        const val GRID_DEGREES = 0.0625
    }
}

/**
 * The map's view as a box on the globe. MapLibre gives longitudes of the world copy in view (they can
 * pass ±180); they are wrapped back. A view of the whole width is the whole width; a view across the
 * antimeridian has no single box and is null.
 */
fun viewBox(
    west: Double,
    south: Double,
    east: Double,
    north: Double,
): GeoBox? = splitViewBoxes(west, south, east, north).singleOrNull()

/**
 * Whether the layer may ask for the area in view. Not while a [PlaceSource.Coordinates] page is open
 * (typed coordinates, a dropped pin, a point saved from its own page and reopened) and the user has
 * not moved the map since: the view is around the point, which never leaves the phone.
 */
fun layerMayAsk(
    shownSource: PlaceSource?,
    movedByUserSinceShown: Boolean,
): Boolean = shownSource != PlaceSource.Coordinates || movedByUserSinceShown

/** The place page reference of a Pubky places layer pin. */
fun MapPlace.toPlaceRef(): PlaceRef =
    PlaceRef(
        uri = uri,
        name = name,
        point = geoPointOrNull(lat, lon),
        osm = osmIdFromUrl(uri),
        source = PlaceSource.Pinakes,
        category =
            category?.let { categoryOf(it.substringBefore('/'), it.substringAfter('/', "").ifEmpty { null }, photonType = null) }
                ?: type?.let(::schemaTypeLabel),
    )

/**
 * The OpenStreetMap element of a base map feature. OpenFreeMap's OpenMapTiles and VersaTiles'
 * Shortbread tiles (both built with Planetiler) give a feature the id `osm id × 10 + kind`: 1 node,
 * 2 way, 3 relation; 0 on aggregated transit stops, which are nodes. Checked against OpenStreetMap
 * on Zürich's tiles.
 */
fun osmIdOfTileFeature(id: Long): OsmId? {
    if (id < 10) return null
    val osm = id / 10
    val type =
        when (id % 10) {
            0L, 1L -> OsmType.Node
            2L -> OsmType.Way
            3L -> OsmType.Relation
            else -> return null
        }
    return OsmId(type, osm)
}

/** The source layers of points of interest in the base map schemas the app's styles use. */
val PoiSourceLayers = setOf("poi", "pois", "public_transport")

/**
 * The place page reference of a tapped base map point of interest: its OSM element, the name it
 * shows on the map, and its kind from the tile's `class`/`subclass` (OpenMapTiles) or tag keys
 * (Shortbread). Null without an OSM id or a name.
 */
fun tappedPlace(
    id: Long?,
    properties: Map<String, String>,
    point: GeoPoint,
): PlaceRef? {
    val osm = id?.let(::osmIdOfTileFeature) ?: return null
    val rawName = (properties["name"] ?: properties["name_int"])?.trim()?.ifEmpty { null } ?: return null
    val street = (properties["addr:street"] ?: properties["street"])?.trim()?.ifEmpty { null }
    val houseNumber = (properties["addr:housenumber"] ?: properties["housenumber"])?.trim()?.ifEmpty { null }
    val category =
        properties["subclass"]?.let { TAG_LABELS_BY_VALUE[it] ?: categoryOf(omtKeyOf(properties["class"], it), it, photonType = null) }
            ?: listOf("amenity", "shop", "tourism", "leisure", "historic", "office", "man_made")
                .firstNotNullOfOrNull { key -> properties[key]?.let { categoryOf(key, it, photonType = null) } }
            ?: properties["kind"]?.let { categoryOf("place", it, photonType = null) }
    val name =
        resolveAddressPlaceName(
            name = rawName,
            street = street,
            houseNumber = houseNumber,
            facts = properties,
            osmKey = properties["subclass"]?.let { omtKeyOf(properties["class"], it) } ?: properties["class"],
            osmValue = properties["subclass"],
            category = category,
        ) ?: rawName
    return PlaceRef(uri = osm.url, name = name, point = point, osm = osm, source = PlaceSource.Map, category = category)
}

/**
 * The OSM key of an OpenMapTiles subclass. OpenMapTiles groups many shop values under classes of
 * their own (`class=clothing_store`, `subclass=clothes`; `class=bicycle`, `subclass=bicycle`), so a
 * subclass that OpenMapTiles takes only from `shop` is a shop ("Clothes shop", as search says), and
 * any other subclass is named by its value under its class.
 */
private fun omtKeyOf(
    omtClass: String?,
    subclass: String,
): String = if (subclass in OMT_SHOP_VALUES) "shop" else omtClass ?: "amenity"

// The shop values of OpenMapTiles' POI layer (layers/poi/mapping.yaml, `def_poi_mapping_shop`),
// without `charity` and `ice_cream`, which it also takes from `office` and `amenity`. `charity` goes
// by its class (`class=office`, `subclass=charity` is a charity's office, not a shop); `ice_cream`
// is named by [TAG_LABELS_BY_VALUE] before its key is asked for.
internal val OMT_SHOP_VALUES =
    setOf(
        "accessories",
        "alcohol",
        "antiques",
        "art",
        "bag",
        "bakery",
        "beauty",
        "bed",
        "beverages",
        "bicycle",
        "books",
        "boutique",
        "butcher",
        "camera",
        "car",
        "car_repair",
        "car_parts",
        "carpet",
        "chemist",
        "chocolate",
        "clothes",
        "coffee",
        "computer",
        "confectionery",
        "convenience",
        "copyshop",
        "cosmetics",
        "deli",
        "delicatessen",
        "department_store",
        "doityourself",
        "dry_cleaning",
        "electronics",
        "erotic",
        "fabric",
        "farm",
        "florist",
        "frozen_food",
        "furniture",
        "garden_centre",
        "general",
        "gift",
        "greengrocer",
        "hairdresser",
        "hardware",
        "hearing_aids",
        "hifi",
        "interior_decoration",
        "jewelry",
        "kiosk",
        "lamps",
        "laundry",
        "locksmith",
        "mall",
        "massage",
        "mobile_phone",
        "motorcycle",
        "music",
        "musical_instrument",
        "newsagent",
        "optician",
        "outdoor",
        "paint",
        "perfume",
        "perfumery",
        "pet",
        "photo",
        "second_hand",
        "shoes",
        "sports",
        "stationery",
        "supermarket",
        "tailor",
        "tattoo",
        "ticket",
        "tobacco",
        "toys",
        "travel_agency",
        "video",
        "video_games",
        "watches",
        "weapons",
        "wholesale",
        "wine",
    )
