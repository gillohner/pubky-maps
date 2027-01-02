package to.pubky.maps.place

import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.degrees
import to.pubky.maps.offline.overpassRecords
import to.pubky.maps.search.SearchJson
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * What the map's Motorhomes layer distinguishes: dedicated caravan/motorhome sites (`tourism=caravan_site`),
 * campsites (`tourism=camp_site`), sanitary dump stations (`amenity=sanitary_dump_station`), and
 * motorhome fresh water points (`amenity=water_point`), ordered from highest placement priority.
 */
enum class MotorhomeKind(
    val title: String,
    val osmKey: String,
    val osmValue: String,
) {
    CaravanSite("Caravan site", "tourism", "caravan_site"),
    CampSite("Campsite", "tourism", "camp_site"),
    DumpStation("Dump station", "amenity", "sanitary_dump_station"),
    WaterPoint("Water point", "amenity", "water_point"),
}

/** A motorhome site, campsite, dump station or water point from OpenStreetMap, drawn by the Motorhomes layer. */
data class MotorhomePlace(
    val osm: OsmId,
    val lat: Double,
    val lon: Double,
    val name: String? = null,
    val kind: MotorhomeKind,
    val facts: Map<String, String> = emptyMap(),
) {
    fun toPlaceRef(): PlaceRef =
        PlaceRef(
            uri = osm.url,
            name = name ?: kind.title,
            point = geoPointOrNull(lat, lon),
            osm = osm,
            source = PlaceSource.Map,
            category = kind.title,
            facts = facts,
        )
}

/** Where the map's Motorhomes layer gets the places of a 1/64° grid cell. */
fun interface MotorhomeSource {
    suspend fun placesIn(
        servers: List<String>,
        box: GeoBox,
    ): SourceAnswer<List<MotorhomePlace>>
}

/**
 * Kept motorhome places from downloaded regions and custom offline areas: what the Motorhomes
 * layer draws offline, while cells load, or when no Overpass server answers. Calls block on disk.
 */
fun interface KeptMotorhomePlaces {
    fun motorhomeIn(box: GeoBox): List<MotorhomePlace>
}

/**
 * A motorhome place's presence ([place]) or absence (`null`, when a newer region or area dropped
 * its tags) alongside when its source was built or fetched (`fetchedAt` epoch ms).
 */
data class TimedMotorhome(
    val osm: OsmId,
    val place: MotorhomePlace?,
    val fetchedAt: Long,
)

/** [KeptMotorhomePlaces] that also carries `fetchedAt` timestamps so newer sources supersede older ones. */
interface TimedMotorhomePlaces : KeptMotorhomePlaces {
    fun timedMotorhomeIn(box: GeoBox): List<TimedMotorhome>

    override fun motorhomeIn(box: GeoBox): List<MotorhomePlace> =
        timedMotorhomeIn(box)
            .sortedByDescending { it.fetchedAt }
            .distinctBy { it.osm }
            .mapNotNull { it.place }
}

/** OpenStreetMap tag keys requested by the Overpass Motorhomes layer and cached for offline tap inspection. */
internal val MOTORHOME_LAYER_FACT_KEYS: List<String> =
    listOf(
        "motorhome",
        "caravans",
        "caravan",
        "power_supply",
        "water_point",
        "drinking_water",
        "sanitary_dump_station",
        "sanitary_dump_station:grey_water",
        "sanitary_dump_station:chemical_toilet",
        "maxlength",
        "maxheight",
        "seasonal",
        "fee",
        "charge",
        "toilets",
        "shower",
        "dog",
        "washing_machine",
        "laundry",
        "backcountry",
    )

/**
 * Overpass CSV query for one 1/8° cell's motorhome places (caravan sites, camp sites, dump
 * stations, and water points tagged for vehicles or within 50 m of a site or dump station,
 * including `;`-delimited `tourism` and `amenity` tag values) plus motorhome details and a road
 * probe ([PROBES]) to tell empty ocean from mapped land.
 */
internal fun overpassMotorhomeQuery(box: GeoBox): String {
    val bbox =
        listOf(
            degrees(box.south, up = false),
            degrees(box.west, up = false),
            degrees(box.north, up = true),
            degrees(box.east, up = true),
        ).joinToString(",")
    val extraCols = MOTORHOME_LAYER_FACT_KEYS.joinToString(",") { "\"$it\"" }
    val sitesFilter = overpassSemicolonFilter("tourism", "caravan_site", "camp_site")
    val servicesFilter = overpassSemicolonFilter("amenity", "sanitary_dump_station", "water_point")
    val dumpsFilter = overpassSemicolonFilter("amenity", "sanitary_dump_station")
    val waterFilter = overpassSemicolonFilter("amenity", "water_point")
    // The cell's `amenity` values are scanned by regex once (.services); dump stations and water
    // points are then picked from that small set, so the regex never runs over the cell again.
    return "[out:csv(::type,::id,::lat,::lon,name,tourism,amenity,$extraCols;false)][timeout:$QUERY_TIMEOUT_S][bbox:$bbox];" +
        "nwr$sitesFilter->.sites;" +
        "nwr$servicesFilter->.services;" +
        "nwr.services$dumpsFilter->.dumps;" +
        "nwr.services$waterFilter->.water;" +
        "(.sites;.dumps;)->.sd;" +
        "(.sd;" +
        "nwr.water[\"motorhome\"][\"motorhome\"!=\"no\"];" +
        "nwr.water[\"caravans\"][\"caravans\"!=\"no\"];" +
        "nwr.water[\"caravan\"][\"caravan\"!=\"no\"];" +
        "nwr.water(around.sd:50););" +
        "out center qt $MAX_PLACES;way[highway];make $PROBE_LINE name=count(ways);out;make $END_LINE;out;"
}

/**
 * Case-insensitive POSIX ERE filter matching any `;`-delimited token in [values] (with optional
 * spaces around `;`) without `\s` escapes that Overpass POSIX regex engines do not share uniformly.
 */
private fun overpassSemicolonFilter(
    key: String,
    vararg values: String,
): String {
    val token = values.singleOrNull() ?: "(${values.joinToString("|")})"
    return "[\"$key\"~\"^(.*;)? *$token *(;.*)?$\",i]"
}

/**
 * Parses an Overpass CSV response to [overpassMotorhomeQuery]; null when cut off before `end` or
 * without the road probe. Points outside `[west, east)` × `[south, north)` are dropped so cells
 * never duplicate places on shared borders.
 */
internal fun parseOverpassMotorhomes(
    text: String,
    box: GeoBox,
): OverpassCellAnswer<MotorhomePlace>? {
    val places = ArrayList<MotorhomePlace>()
    val seen = HashSet<OsmId>()
    var complete = false
    var roads: Long? = null
    for (cells in overpassRecords(text)) {
        if (cells.size == 1 && cells[0].isBlank()) continue
        if (cells.size == COLUMNS && cells[0] == END_LINE) {
            complete = true
            continue
        }
        if (cells.size == COLUMNS && cells[0] == PROBE_LINE) {
            roads = cells[4].trim().toLongOrNull()
            continue
        }
        if (cells.size != COLUMNS) continue
        val type =
            when (cells[0]) {
                "node" -> OsmType.Node
                "way" -> OsmType.Way
                "relation" -> OsmType.Relation
                else -> continue
            }
        val id = cells[1].toLongOrNull()?.takeIf { it > 0 } ?: continue
        val osm = OsmId(type, id)
        if (osm in seen) continue
        val lat = cells[2].toDoubleOrNull() ?: continue
        val lon = cells[3].toDoubleOrNull() ?: continue
        val point = overpassPointInBox(lat, lon, box) ?: continue
        val name = cells[4].trim().ifEmpty { null }
        val tourism = cells[5].trim().ifEmpty { null }
        val amenity = cells[6].trim().ifEmpty { null }
        val kind = motorhomeKindOf(tourism, amenity) ?: continue
        val facts =
            buildMap {
                put(kind.osmKey, kind.osmValue)
                if (tourism != null) put("tourism", tourism)
                if (amenity != null) put("amenity", amenity)
                MOTORHOME_LAYER_FACT_KEYS.forEachIndexed { idx, key ->
                    cells[BASE_COLS + idx].trim().ifEmpty { null }?.let { put(key, it) }
                }
            }
        seen.add(osm)
        val place = MotorhomePlace(osm = osm, lat = point.lat, lon = point.lon, name = name, kind = kind, facts = facts)
        if (kind == MotorhomeKind.WaterPoint && forbidsVehicleWaterPoint(facts)) continue
        places += place
    }
    val probed = roads ?: return null
    if (!complete) return null
    return OverpassCellAnswer(places, mapped = probed > 0)
}

internal fun motorhomeKindOf(
    tourism: String?,
    amenity: String?,
): MotorhomeKind? {
    val tourismValues = tourism.osmTagValues()
    val amenityValues = amenity.osmTagValues()
    return when {
        "caravan_site" in tourismValues -> MotorhomeKind.CaravanSite
        "camp_site" in tourismValues -> MotorhomeKind.CampSite
        "sanitary_dump_station" in amenityValues -> MotorhomeKind.DumpStation
        "water_point" in amenityValues -> MotorhomeKind.WaterPoint
        else -> null
    }
}

internal fun motorhomePlaceFromFacts(
    osm: OsmId,
    lat: Double,
    lon: Double,
    name: String?,
    tagKey: String?,
    tagValue: String?,
    factsJson: String?,
): MotorhomePlace? {
    if (osm.id <= 0L) return null
    val point = geoPointOrNull(lat, lon) ?: return null
    val kind =
        when (tagKey) {
            "tourism" -> motorhomeKindOf(tourism = tagValue, amenity = null)
            "amenity" -> motorhomeKindOf(tourism = null, amenity = tagValue)
            else -> null
        } ?: return null
    val decoded =
        factsJson
            ?.let { raw ->
                try {
                    SearchJson.decodeFromString(FACTS_SERIALIZER, raw)
                } catch (_: SerializationException) {
                    emptyMap()
                } catch (_: IllegalArgumentException) {
                    emptyMap()
                }
            }.orEmpty()
    val facts =
        if (kind.osmValue in decoded.osmTagValues(kind.osmKey)) {
            decoded
        } else {
            val valueToKeep =
                if (tagKey == kind.osmKey && !tagValue.isNullOrBlank()) {
                    tagValue.trim()
                } else {
                    kind.osmValue
                }
            decoded + (kind.osmKey to valueToKeep)
        }
    return MotorhomePlace(osm = osm, lat = point.lat, lon = point.lon, name = name, kind = kind, facts = facts)
}

/** Maximum distance from a campsite/caravan site/dump station centroid for an offline water point. */
internal const val OFFLINE_WATER_POINT_SITE_METERS = 100.0
private const val METERS_PER_DEGREE = 111_320.0

/**
 * Expands [this] bounding box by [OFFLINE_WATER_POINT_SITE_METERS] on all four sides so offline
 * proximity queries for water points near a border still see sites just outside the box.
 */
internal fun GeoBox.expandedForSiteProximity(): GeoBox {
    val dLat = OFFLINE_WATER_POINT_SITE_METERS / METERS_PER_DEGREE
    val edgeLat = maxOf(abs(south), abs(north)).coerceAtMost(89.0)
    val dLon = dLat / cos(edgeLat * PI / 180.0).coerceAtLeast(0.01)
    return GeoBox(
        west = (west - dLon).coerceAtLeast(-180.0),
        south = (south - dLat).coerceAtLeast(-90.0),
        east = (east + dLon).coerceAtMost(180.0),
        north = (north + dLat).coerceAtMost(90.0),
    )
}

/**
 * Keeps timed motorhome sites, campsites, dump stations, and qualifying water points inside [box].
 * Candidates from the surrounding proximity halo supply centroids for [isVehicleWaterPoint], while
 * non-qualifying water points inside [box] become `TimedMotorhome(osm, null, fetchedAt)` so a newer
 * source suppresses older tags for that element.
 */
internal fun filterTimedMotorhomes(
    candidates: List<Pair<TimedMotorhome, MotorhomePlace>>,
    box: GeoBox,
): List<TimedMotorhome> {
    val sites = candidates.mapNotNull { (_, place) -> place.takeIf { it.kind != MotorhomeKind.WaterPoint } }
    return candidates.mapNotNull { (timed, place) ->
        if (overpassPointInBox(place.lat, place.lon, box) == null) return@mapNotNull null
        if (isVehicleWaterPoint(place, sites)) timed else TimedMotorhome(timed.osm, null, timed.fetchedAt)
    }
}

/**
 * Keeps a water point on the offline Motorhomes layer only when its tags mention vehicles
 * (`motorhome`, `caravans`, `caravan` != `no`) or when it lies within [OFFLINE_WATER_POINT_SITE_METERS]
 * of a caravan site, campsite or dump station in [sites].
 */
internal fun isVehicleWaterPoint(
    place: MotorhomePlace,
    sites: List<MotorhomePlace>,
): Boolean {
    if (place.kind != MotorhomeKind.WaterPoint) return true
    if (hasVehicleWaterPointTags(place.facts)) return true
    if (forbidsVehicleWaterPoint(place.facts)) return false
    val pt = geoPointOrNull(place.lat, place.lon) ?: return false
    return sites.any { site ->
        if (site.kind == MotorhomeKind.WaterPoint) return@any false
        val sitePt = geoPointOrNull(site.lat, site.lon) ?: return@any false
        distanceMeters(pt, sitePt) <= OFFLINE_WATER_POINT_SITE_METERS
    }
}

/** Reads [overpassMotorhomeQuery] from [servers], failing over across the Overpass list. */
class OverpassMotorhomes(
    private val client: HttpClient,
    clock: Clock = Clock.System,
    private val fallback: ServerFallback = ServerFallback(clock, backOffOnFailure = true),
) : MotorhomeSource {
    override suspend fun placesIn(
        servers: List<String>,
        box: GeoBox,
    ): SourceAnswer<List<MotorhomePlace>> =
        fetchOverpassCell(
            client = client,
            fallback = fallback,
            servers = servers,
            box = box,
            query = overpassMotorhomeQuery(box),
            timeoutSeconds = QUERY_TIMEOUT_S,
        ) { parseOverpassMotorhomes(it, box) }
}

/** What the map draws of the Motorhomes layer. */
typealias MotorhomeLayerState = CellLayerState<MotorhomePlace>

/**
 * Runs the map's Motorhomes layer: asks Overpass per 1/8° cell at [MIN_ZOOM] or closer online,
 * drawing small dots from [MIN_ZOOM] and badges from [BADGE_MIN_ZOOM], and draws kept regions
 * and custom offline areas offline or while cells load/fail. The places kept also answer
 * [detailsOf], so tapping a dot or badge immediately populates motorhome details.
 */
class MotorhomeLayer internal constructor(
    private val source: MotorhomeSource,
    scope: CoroutineScope,
    health: ServiceHealth? = null,
    clock: Clock = Clock.System,
    maxAge: Duration = OverpassCellLayer.DEFAULT_MAX_AGE,
    retryAfter: Duration = 1.minutes,
    maxCells: Int = MAX_CELLS,
    private val offline: KeptMotorhomePlaces? = null,
    diskCache: OverpassCellCache<MotorhomePlace>? = null,
    io: CoroutineDispatcher = Dispatchers.IO,
    requestMutex: Mutex? = null,
    onTryAgain: (suspend () -> Unit)? = null,
) : KeptPlaceDetails {
    constructor(
        source: MotorhomeSource,
        scope: CoroutineScope,
        health: ServiceHealth? = null,
        clock: Clock = Clock.System,
        maxAge: Duration = OverpassCellLayer.DEFAULT_MAX_AGE,
        retryAfter: Duration = 1.minutes,
        maxCells: Int = MAX_CELLS,
        offline: KeptMotorhomePlaces? = null,
        io: CoroutineDispatcher = Dispatchers.IO,
        requestMutex: Mutex? = null,
        onTryAgain: (suspend () -> Unit)? = null,
    ) : this(
        source = source,
        scope = scope,
        health = health,
        clock = clock,
        maxAge = maxAge,
        retryAfter = retryAfter,
        maxCells = maxCells,
        offline = offline,
        diskCache = null,
        io = io,
        requestMutex = requestMutex,
        onTryAgain = onTryAgain,
    )

    private val runner =
        OverpassCellLayer(
            servicePart = ServicePart.Motorhomes,
            fetch = source::placesIn,
            scope = scope,
            health = health,
            clock = clock,
            maxAge = maxAge,
            retryAfter = retryAfter,
            maxCells = maxCells,
            minZoom = MIN_ZOOM,
            maxViewCells = MAX_VIEW_CELLS,
            cellStep = CELL_STEP,
            minFailuresForNotice = 2,
            offline = offline?.let { kept -> { box -> kept.motorhomeIn(box) } },
            diskCache = diskCache,
            io = io,
            osmOf = MotorhomePlace::osm,
            latOf = MotorhomePlace::lat,
            lonOf = MotorhomePlace::lon,
            detailFactsOf = MotorhomePlace::facts,
            requestMutex = requestMutex,
            onTryAgain = onTryAgain,
        )

    val state: StateFlow<MotorhomeLayerState> get() = runner.state

    fun tryAgain(): Boolean = runner.tryAgain()

    fun onCameraIdle(
        view: GeoBox,
        zoom: Double,
        servers: List<String>,
        online: Boolean = true,
    ) = runner.onCameraIdle(view, zoom, servers, online)

    fun hide() = runner.hide()

    override fun detailsOf(osm: OsmId): KeptDetails? = runner.detailsOf(osm)

    companion object {
        /** 1/8° cell (~14 km × 9–10 km in Europe): sparse sites need far wider cells than 1/64° city layers. */
        const val CELL_STEP = 1.0 / 8

        /** From this zoom the layer asks Overpass and draws small coloured dots. */
        const val MIN_ZOOM = 11.0

        /** From this zoom the small dots switch to full 20 dp motorhome badges. */
        const val BADGE_MIN_ZOOM = 14.0
        const val MAX_CELLS = OverpassCellLayer.DEFAULT_MAX_CELLS
        const val MAX_VIEW_CELLS = 12
    }
}

private const val END_LINE = "end"
private const val PROBE_LINE = "probe"
private const val BASE_COLS = 7
private val COLUMNS = BASE_COLS + MOTORHOME_LAYER_FACT_KEYS.size
private const val QUERY_TIMEOUT_S = 20
private const val MAX_PLACES = 3000
private val FACTS_SERIALIZER = MapSerializer(String.serializer(), String.serializer())
