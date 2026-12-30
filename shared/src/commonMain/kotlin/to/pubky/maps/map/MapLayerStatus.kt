package to.pubky.maps.map

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.Service
import to.pubky.maps.config.effectiveTileSpec
import to.pubky.maps.config.reaches
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.offline.regions.RegionMapFiles
import to.pubky.maps.place.BitcoinLayer
import to.pubky.maps.place.BitcoinLayerState
import to.pubky.maps.place.CellLayerState
import to.pubky.maps.place.ForagingFindsState
import to.pubky.maps.place.ForagingForestLayerState
import to.pubky.maps.place.ForagingLayer
import to.pubky.maps.place.ForagingLayerState
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.MapPlace
import to.pubky.maps.place.MotorhomeLayer
import to.pubky.maps.place.MotorhomeLayerState
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.StreetPhotoLayerState
import to.pubky.maps.place.TrailConditionsLayer
import to.pubky.maps.place.TrailConditionsLayerState
import to.pubky.maps.place.TrailWay
import to.pubky.maps.place.TransitOverpassCell
import to.pubky.maps.place.TransitOverpassLayer
import to.pubky.maps.place.TransitOverpassLayerState
import to.pubky.maps.place.VeganLayer
import to.pubky.maps.place.VeganLayerState
import to.pubky.maps.place.WheelchairLayer
import to.pubky.maps.place.WheelchairLayerState
import to.pubky.maps.routing.EmissionZone
import to.pubky.maps.routing.isEmissionZoneActiveToday
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.status.ServicePart
import to.pubky.maps.write.SavedEntry
import kotlin.math.max
import kotlin.time.Clock

/** What one enabled [MapDetail] layer is doing on the map right now. */
sealed interface MapDetailStatus {
    /** At least one item, tile or feature of the layer is drawn in view. */
    data object Drawn : MapDetailStatus

    /** Disabled while Offline mode is on or there is no connection (only when [MapDetail.needsConnection]). */
    data object Offline : MapDetailStatus

    /** Needs a connection once to fetch its initial data (e.g. Bitcoin with no list on the phone). */
    data object NeedsConnection : MapDetailStatus

    /** The camera is zoomed out further than [minZoom]; tapping zooms in. */
    data class TooFarOut(
        val minZoom: Double,
    ) : MapDetailStatus

    /** Fetching, reading or checking data to draw in view. */
    data object Loading : MapDetailStatus

    /** Checked or ready, with nothing in the current view; tapping goes to [nearest] when known. */
    data class Empty(
        val nearest: GeoPoint? = null,
    ) : MapDetailStatus

    /** Every server of its list failed while nothing is drawn in view. */
    data object Unreachable : MapDetailStatus
}

/** Category of [MapDetailStatus] used to reset a swiped-away map notice only when the layer draws or changes state. */
enum class LayerStatusKind {
    TooFarOut,
    Loading,
    Empty,
    NeedsConnection,
    Unreachable,
}

/** The [LayerStatusKind] for non-drawn states, or null when the layer draws or is offline-disabled. */
val MapDetailStatus.kind: LayerStatusKind?
    get() =
        when (this) {
            MapDetailStatus.Drawn, MapDetailStatus.Offline -> null
            is MapDetailStatus.TooFarOut -> LayerStatusKind.TooFarOut
            MapDetailStatus.Loading -> LayerStatusKind.Loading
            is MapDetailStatus.Empty -> LayerStatusKind.Empty
            MapDetailStatus.NeedsConnection -> LayerStatusKind.NeedsConnection
            MapDetailStatus.Unreachable -> LayerStatusKind.Unreachable
        }

/** Precomputed viewport overlap and nearest-outside-view stop/midpoint for Overpass transit cells. */
data class TransitOverpassViewCheck(
    val drawsInView: Boolean,
    val nearestOutside: GeoPoint?,
)

/** Single-entry memo avoiding per-zoom-frame Overpass cell geometry scans while [cells] and [view] hold. */
class TransitOverpassViewMemo {
    private var lastCells: List<TransitOverpassCell>? = null
    private var lastView: GeoBox? = null
    private var lastCheck: TransitOverpassViewCheck? = null

    fun get(
        cells: List<TransitOverpassCell>,
        view: GeoBox?,
    ): TransitOverpassViewCheck {
        lastCheck?.takeIf { lastCells === cells && lastView == view }?.let { return it }
        val draws = transitOverpassDrawsInView(cells, view)
        val nearest = if (draws) null else nearestTransitOverpassOutsideView(cells, view)
        return TransitOverpassViewCheck(drawsInView = draws, nearestOutside = nearest).also { check ->
            lastCells = cells
            lastView = view
            lastCheck = check
        }
    }
}

/** Precomputed viewport overlap and nearest-outside-view zone centre for emission zones. */
data class EmissionZonesViewCheck(
    val ready: Boolean,
    val drawsInView: Boolean,
    val nearestOutside: GeoPoint? = null,
)

/** Single-entry memo avoiding per-zoom-frame emission-zone bbox and nearest-centre scans while [activeZones] and [view] hold. */
class EmissionZonesViewMemo {
    private var lastActiveZones: List<EmissionZone>? = null
    private var lastView: GeoBox? = null
    private var lastCheck: EmissionZonesViewCheck? = null

    fun get(
        activeZones: List<EmissionZone>,
        view: GeoBox?,
    ): EmissionZonesViewCheck {
        lastCheck?.takeIf { lastActiveZones === activeZones && lastView == view }?.let { return it }
        val draws =
            if (view == null) {
                activeZones.isNotEmpty()
            } else {
                activeZones.any { zone ->
                    zone.polygons.any { poly ->
                        poly.outer.count >= 3 &&
                            view.east >= poly.west &&
                            view.west <= poly.east &&
                            view.north >= poly.south &&
                            view.south <= poly.north
                    }
                }
            }
        val check =
            if (draws) {
                EmissionZonesViewCheck(ready = true, drawsInView = true)
            } else {
                EmissionZonesViewCheck(
                    ready = true,
                    drawsInView = false,
                    nearestOutside = nearestGeoPoint(view, activeZones) { it.center },
                )
            }
        lastActiveZones = activeZones
        lastView = view
        lastCheck = check
        return check
    }
}

/** Inputs needed to evaluate [MapDetailStatus] for every enabled [MapDetail]. */
data class MapDetailStatusSignals(
    val choice: MapLayerChoice,
    val zoom: Double,
    val view: GeoBox?,
    val tileStates: Map<Service, TileLayerState> = emptyMap(),
    val tileServers: Map<Service, List<ServerEntry>> = emptyMap(),
    val pubkyPlaces: MapPlacesState? = null,
    val ownLoaded: Boolean = false,
    val savedPins: List<SavedEntry> = emptyList(),
    val streetPhotos: StreetPhotoLayerState = StreetPhotoLayerState.Off,
    val streetPhotosDrawn: Boolean? = null,
    val bitcoin: BitcoinLayerState = BitcoinLayerState.Off,
    val poiBaseReady: Boolean = false,
    val outdoorDrawn: Boolean? = null,
    val wheelchair: WheelchairLayerState? = null,
    val vegan: VeganLayerState? = null,
    val motorhomes: MotorhomeLayerState? = null,
    val trailConditions: TrailConditionsLayerState? = null,
    val foraging: ForagingLayerState? = null,
    val foragingForests: ForagingForestLayerState? = null,
    val foragingFinds: ForagingFindsState? = null,
    val foragingUnreachable: Boolean = false,
    val transitVectorActive: Boolean = false,
    val transitVectorDrawn: Boolean? = null,
    val transitVectorRemoteFailed: Boolean = false,
    val customTransitServer: Boolean = false,
    val transitCatalogPending: Boolean = false,
    val transitOverpass: TransitOverpassLayerState? = null,
    val transitOverpassViewCheck: TransitOverpassViewCheck? = null,
    val emissionZonesLoaded: Boolean = false,
    val emissionZones: List<EmissionZone> = emptyList(),
    val emissionZonesViewCheck: EmissionZonesViewCheck? = null,
    val held: Boolean = false,
    val heldDetails: Set<MapDetail> = emptySet(),
) {
    fun isHeld(detail: MapDetail): Boolean = held || detail in heldDetails
}

/**
 * Whether [zoom] has reached a MapLibre tile source's whole integer [sourceMinZoom] (`6.0`, etc.).
 *
 * Unlike layer `minZoom` (stepped down 1 float ULP by `layerMinZoom`), `VectorTileSource.minZoom`
 * is an integer and MapLibre loads no tiles below `sourceMinZoom.toDouble()`.
 */
internal fun reachesSourceMinZoom(
    zoom: Double,
    sourceMinZoom: Number,
): Boolean = zoom >= sourceMinZoom.toDouble()

/** Evaluates [MapDetailStatus] for every detail currently switched on in [signals]. */
fun detailStatusesOf(signals: MapDetailStatusSignals): Map<MapDetail, MapDetailStatus> =
    MapDetail.entries.mapNotNull { detail -> detailStatus(detail, signals)?.let { detail to it } }.toMap()

/** Evaluates the current [MapDetailStatus] of [detail], or null when it is switched off. */
fun detailStatus(
    detail: MapDetail,
    signals: MapDetailStatusSignals,
): MapDetailStatus? {
    if (detail !in signals.choice.details) return null
    if (!signals.choice.available(detail)) return MapDetailStatus.Offline
    val zoom = signals.zoom
    val view = signals.view
    return when (detail) {
        MapDetail.PubkyPlaces -> {
            pubkyPlacesStatus(
                zoom = zoom,
                view = view,
                usable = signals.choice.usable,
                state = signals.pubkyPlaces,
                held = signals.isHeld(detail),
            )
        }

        MapDetail.Bookmarks -> {
            bookmarksStatus(view, signals.ownLoaded, signals.savedPins)
        }

        MapDetail.StreetPhotos -> {
            streetPhotosStatus(zoom, signals.streetPhotos, signals.streetPhotosDrawn)
        }

        MapDetail.Transit -> {
            transitStatus(zoom, signals)
        }

        MapDetail.Cycling -> {
            tileOverlayStatus(detail.service, zoom, signals)
        }

        MapDetail.Hiking -> {
            hikingStatus(zoom, signals)
        }

        MapDetail.Bitcoin -> {
            bitcoinStatus(signals.choice.usable, signals.bitcoin)
        }

        MapDetail.Outdoor -> {
            outdoorStatus(zoom, signals.poiBaseReady, signals.outdoorDrawn)
        }

        MapDetail.Wheelchair -> {
            cellLayerStatus(
                zoom = zoom,
                view = view,
                minZoom = WheelchairLayer.MIN_ZOOM,
                usable = signals.choice.usable,
                state = signals.wheelchair,
                held = signals.isHeld(detail),
            ) { GeoPoint(it.lat, it.lon) }
        }

        MapDetail.Vegan -> {
            cellLayerStatus(
                zoom = zoom,
                view = view,
                minZoom = VeganLayer.MIN_ZOOM,
                usable = signals.choice.usable,
                state = signals.vegan,
                held = signals.isHeld(detail),
            ) { GeoPoint(it.lat, it.lon) }
        }

        MapDetail.Motorhomes -> {
            cellLayerStatus(
                zoom = zoom,
                view = view,
                minZoom = MotorhomeLayer.MIN_ZOOM,
                usable = signals.choice.usable,
                state = signals.motorhomes,
                held = signals.isHeld(detail),
            ) { GeoPoint(it.lat, it.lon) }
        }

        MapDetail.EmissionZones -> {
            emissionZonesStatus(
                zoom = zoom,
                view = view,
                loaded = signals.emissionZonesLoaded,
                zones = signals.emissionZones,
                viewCheck = signals.emissionZonesViewCheck,
            )
        }

        MapDetail.Foraging -> {
            foragingStatus(
                zoom = zoom,
                foraging = signals.foraging,
                forests = signals.foragingForests,
                finds = signals.foragingFinds,
                foragingUnreachable = signals.foragingUnreachable,
                held = signals.isHeld(detail),
            )
        }
    }
}

private fun pubkyPlacesStatus(
    zoom: Double,
    view: GeoBox?,
    usable: Boolean,
    state: MapPlacesState?,
    held: Boolean = false,
): MapDetailStatus? {
    if (!(zoom reaches MapPlacesLayer.MIN_ZOOM)) return MapDetailStatus.TooFarOut(MapPlacesLayer.MIN_ZOOM)
    val places = state?.takeIf { !it.hidden }?.places.orEmpty()
    val inView = if (view == null) places else places.filter { view.contains(it.lat, it.lon) }
    if (inView.isNotEmpty()) return MapDetailStatus.Drawn
    if (state?.loading == true) return MapDetailStatus.Loading
    if (held && (state == null || state.hidden)) return null
    if (state == null || state.hidden) return MapDetailStatus.Loading
    if (usable && state.unreachable) return MapDetailStatus.Unreachable
    return MapDetailStatus.Empty(nearestGeoPoint(view, state.places) { GeoPoint(it.lat, it.lon) })
}

private fun bookmarksStatus(
    view: GeoBox?,
    ownLoaded: Boolean,
    savedPins: List<SavedEntry>,
): MapDetailStatus {
    if (!ownLoaded) return MapDetailStatus.Loading
    val inView = if (view == null) savedPins else savedPins.filter { it.point?.let(view::contains) == true }
    if (inView.isNotEmpty()) return MapDetailStatus.Drawn
    return MapDetailStatus.Empty(nearestGeoPoint(view, savedPins) { it.point })
}

private fun streetPhotosStatus(
    zoom: Double,
    state: StreetPhotoLayerState,
    drawn: Boolean?,
): MapDetailStatus {
    if (!(zoom reaches STREET_PHOTO_GRID_ZOOM)) return MapDetailStatus.TooFarOut(STREET_PHOTO_GRID_ZOOM.toDouble())
    return when (state) {
        StreetPhotoLayerState.Off, StreetPhotoLayerState.Finding -> {
            MapDetailStatus.Loading
        }

        StreetPhotoLayerState.Unreachable -> {
            MapDetailStatus.Unreachable
        }

        is StreetPhotoLayerState.Shown -> {
            when (drawn) {
                true -> MapDetailStatus.Drawn
                false -> MapDetailStatus.Empty()
                null -> MapDetailStatus.Loading
            }
        }
    }
}

private fun transitStatus(
    zoom: Double,
    signals: MapDetailStatusSignals,
): MapDetailStatus? {
    if (signals.customTransitServer) {
        if (!signals.choice.usable) return MapDetailStatus.NeedsConnection
        return tileOverlayStatus(Service.Transit, zoom, signals)
    }
    if (signals.transitVectorActive) {
        if (!reachesSourceMinZoom(zoom, RegionMapFiles.TRANSIT_MIN_ZOOM)) {
            return MapDetailStatus.TooFarOut(RegionMapFiles.TRANSIT_MIN_ZOOM.toDouble())
        }
        return when {
            signals.transitVectorDrawn == true -> MapDetailStatus.Drawn
            signals.transitVectorRemoteFailed && signals.choice.usable -> MapDetailStatus.Unreachable
            signals.transitVectorDrawn == false -> MapDetailStatus.Empty()
            else -> MapDetailStatus.Loading
        }
    }
    if (signals.transitCatalogPending) {
        return MapDetailStatus.Loading
    }
    if (!(zoom reaches TransitOverpassLayer.MIN_ZOOM)) {
        return MapDetailStatus.TooFarOut(TransitOverpassLayer.MIN_ZOOM)
    }
    val state = signals.transitOverpass
    val cells = state?.takeIf { !it.zoomedOut }?.places.orEmpty()
    if (state?.loading == true) return MapDetailStatus.Loading
    if (signals.choice.usable && state != null && !state.zoomedOut && (state.unreachable || state.hasFailedCellInView)) {
        return MapDetailStatus.Unreachable
    }
    val viewCheck = signals.transitOverpassViewCheck
    val drawsInView = viewCheck?.drawsInView ?: transitOverpassDrawsInView(cells, signals.view)
    if (drawsInView) return MapDetailStatus.Drawn
    if (!signals.choice.usable) return MapDetailStatus.NeedsConnection
    if (signals.isHeld(MapDetail.Transit) && (state == null || state.zoomedOut)) return null
    if (state == null || state.zoomedOut) return MapDetailStatus.Loading
    return MapDetailStatus.Empty(viewCheck?.nearestOutside ?: nearestTransitOverpassOutsideView(cells, signals.view))
}

private fun tileOverlayStatus(
    service: Service?,
    zoom: Double,
    signals: MapDetailStatusSignals,
): MapDetailStatus {
    if (service == null) return MapDetailStatus.Drawn
    return when (val state = signals.tileStates[service]) {
        null, TileLayerState.Finding -> {
            val minConfigured =
                signals.tileServers[service]
                    ?.firstOrNull()
                    ?.let { effectiveTileSpec(service, it).minZoom }
                    ?: 0
            if (minConfigured > 0 && !(zoom reaches minConfigured)) {
                MapDetailStatus.TooFarOut(minConfigured.toDouble())
            } else {
                MapDetailStatus.Loading
            }
        }

        TileLayerState.Unreachable -> {
            MapDetailStatus.Unreachable
        }

        is TileLayerState.Shown -> {
            val spec = effectiveTileSpec(service, state.server)
            if (!(zoom reaches spec.minZoom)) MapDetailStatus.TooFarOut(spec.minZoom.toDouble()) else MapDetailStatus.Drawn
        }
    }
}

private fun hikingStatus(
    zoom: Double,
    signals: MapDetailStatusSignals,
): MapDetailStatus {
    val tileStatus = tileOverlayStatus(Service.Hiking, zoom, signals)
    if (tileStatus == MapDetailStatus.Drawn) return MapDetailStatus.Drawn
    val trails = signals.trailConditions
    if (zoom reaches TrailConditionsLayer.MIN_ZOOM && trails != null && !trails.zoomedOut) {
        val view = signals.view
        val inView = if (view == null) trails.places else trails.places.filter { trailOverlaps(it, view) }
        if (inView.isNotEmpty()) return MapDetailStatus.Drawn
        if (tileStatus == MapDetailStatus.Unreachable && trails.loading) return MapDetailStatus.Loading
    }
    return tileStatus
}

private fun trailOverlaps(
    trail: TrailWay,
    view: GeoBox,
): Boolean {
    if (trail.points.isEmpty()) return false
    val south = trail.points.minOf { it.lat }
    val north = trail.points.maxOf { it.lat }
    val west = trail.points.minOf { it.lon }
    val east = trail.points.maxOf { it.lon }
    return west <= view.east && east >= view.west && south <= view.north && north >= view.south
}

private fun bitcoinStatus(
    usable: Boolean,
    state: BitcoinLayerState,
): MapDetailStatus =
    when (state) {
        BitcoinLayerState.Off, BitcoinLayerState.Loading -> {
            MapDetailStatus.Loading
        }

        BitcoinLayerState.NeedsConnection -> {
            MapDetailStatus.NeedsConnection
        }

        BitcoinLayerState.Unreachable -> {
            MapDetailStatus.Unreachable
        }

        is BitcoinLayerState.Shown -> {
            when {
                state.hasInView -> MapDetailStatus.Drawn
                usable && state.unreachable -> MapDetailStatus.Unreachable
                else -> MapDetailStatus.Empty(state.nearestOutOfView)
            }
        }
    }

private fun outdoorStatus(
    zoom: Double,
    poiBaseReady: Boolean,
    drawn: Boolean?,
): MapDetailStatus {
    if (!(zoom reaches OUTDOOR_MIN_ZOOM)) return MapDetailStatus.TooFarOut(OUTDOOR_MIN_ZOOM)
    if (!poiBaseReady) return MapDetailStatus.Loading
    return when (drawn) {
        true -> MapDetailStatus.Drawn
        false -> MapDetailStatus.Empty()
        null -> MapDetailStatus.Loading
    }
}

private inline fun <P> cellLayerStatus(
    zoom: Double,
    view: GeoBox?,
    minZoom: Double,
    usable: Boolean,
    state: CellLayerState<P>?,
    held: Boolean = false,
    pointOf: (P) -> GeoPoint,
): MapDetailStatus? {
    if (!(zoom reaches minZoom)) return MapDetailStatus.TooFarOut(minZoom)
    val places = state?.takeIf { !it.zoomedOut }?.places.orEmpty()
    val inView = if (view == null) places else places.filter { view.contains(pointOf(it)) }
    if (inView.isNotEmpty()) return MapDetailStatus.Drawn
    if (state?.loading == true) return MapDetailStatus.Loading
    if (held && (state == null || state.zoomedOut)) return null
    if (state == null || state.zoomedOut) return MapDetailStatus.Loading
    if (usable && (state.unreachable || state.hasFailedCellInView)) return MapDetailStatus.Unreachable
    return MapDetailStatus.Empty(nearestGeoPoint(view, state.places, pointOf))
}

private fun foragingStatus(
    zoom: Double,
    foraging: ForagingLayerState?,
    forests: ForagingForestLayerState?,
    finds: ForagingFindsState?,
    foragingUnreachable: Boolean,
    held: Boolean = false,
): MapDetailStatus? {
    if (!(zoom reaches ForagingLayer.MIN_ZOOM)) return MapDetailStatus.TooFarOut(ForagingLayer.MIN_ZOOM)
    val hasCells = foraging?.takeIf { !it.zoomedOut }?.cells?.isNotEmpty() == true
    val hasForests = forests?.takeIf { !it.zoomedOut }?.places?.isNotEmpty() == true
    val hasFinds = finds?.takeIf { !it.zoomedOut }?.cells?.isNotEmpty() == true
    if (hasCells || hasForests || hasFinds) return MapDetailStatus.Drawn
    val forestsLoading = forests != null && !forests.zoomedOut && forests.loading
    if (foraging?.loading == true || forestsLoading) return MapDetailStatus.Loading
    if (held && (foraging == null || foraging.zoomedOut)) return null
    if (foraging == null || foraging.zoomedOut) return MapDetailStatus.Loading
    val forestUnreachable = forests?.unreachable == true || forests?.hasFailedCellInView == true
    if (foraging.unreachable || forestUnreachable || foragingUnreachable) return MapDetailStatus.Unreachable
    return MapDetailStatus.Empty()
}

private inline fun <T> nearestGeoPoint(
    view: GeoBox?,
    items: List<T>,
    pointOf: (T) -> GeoPoint?,
): GeoPoint? {
    val center = view?.center ?: return null
    return items
        .mapNotNull(pointOf)
        .minByOrNull { distanceMeters(center, it) }
}

private fun emissionZonesStatus(
    zoom: Double,
    view: GeoBox?,
    loaded: Boolean,
    zones: List<EmissionZone>,
    viewCheck: EmissionZonesViewCheck? = null,
    nowAtPoint: (GeoPoint) -> LocalDateTime = { pt ->
        PlaceClock(Clock.System.now(), TimeZone.currentSystemDefault()).at(pt)
    },
): MapDetailStatus {
    if (!(zoom reaches EMISSION_ZONE_MIN_ZOOM)) return MapDetailStatus.TooFarOut(EMISSION_ZONE_MIN_ZOOM)
    if (!loaded) return MapDetailStatus.Loading
    if (viewCheck != null) {
        if (!viewCheck.ready) return MapDetailStatus.Loading
        return if (viewCheck.drawsInView) {
            MapDetailStatus.Drawn
        } else {
            MapDetailStatus.Empty(viewCheck.nearestOutside)
        }
    }
    val activeZones =
        zones.filter { zone ->
            isEmissionZoneActiveToday(zone, nowAtPoint)
        }
    val inView =
        if (view == null) {
            activeZones
        } else {
            activeZones.filter { zone ->
                zone.polygons.any { poly ->
                    poly.outer.count >= 3 &&
                        view.east >= poly.west &&
                        view.west <= poly.east &&
                        view.north >= poly.south &&
                        view.south <= poly.north
                }
            }
        }
    if (inView.isNotEmpty()) return MapDetailStatus.Drawn
    return MapDetailStatus.Empty(nearestGeoPoint(view, activeZones) { it.center })
}

/** Short 1-2 word status shown under a layer's tile in the Layers panel when it is on and draws nothing. */
internal fun tileStatusLabel(status: MapDetailStatus): String? =
    when (status) {
        MapDetailStatus.Drawn, MapDetailStatus.Offline -> null
        is MapDetailStatus.TooFarOut -> "Zoom in"
        MapDetailStatus.Loading -> "Loading…"
        is MapDetailStatus.Empty -> "None here"
        MapDetailStatus.NeedsConnection -> "Needs connection"
        MapDetailStatus.Unreachable -> "Can't reach"
    }

/** One short line explaining why [detail] currently draws nothing in [status]; null when [MapDetailStatus.Drawn]. */
fun layerStatusMessage(
    detail: MapDetail,
    status: MapDetailStatus,
): String? =
    when (status) {
        MapDetailStatus.Drawn -> {
            null
        }

        MapDetailStatus.Offline -> {
            "${detail.title} needs a connection"
        }

        MapDetailStatus.NeedsConnection -> {
            if (detail == MapDetail.Bitcoin) "${detail.title} needs a connection once" else "${detail.title} needs a connection"
        }

        is MapDetailStatus.TooFarOut -> {
            "Zoom in to see ${detail.zoomPhrase()}"
        }

        MapDetailStatus.Loading -> {
            "Loading ${detail.loadingPhrase()}"
        }

        is MapDetailStatus.Empty -> {
            "No ${detail.emptyPhrase()} here"
        }

        MapDetailStatus.Unreachable -> {
            detail.servicePart?.missingText ?: "Can't reach ${detail.reachName}"
        }
    }

/** Builds the map notice for the layer switched on last, or null when it draws or is disabled offline. */
internal fun layerNoticeOf(
    detail: MapDetail?,
    statuses: Map<MapDetail, MapDetailStatus>,
): MapNotice.LayerStatus? {
    val active = detail ?: return null
    val status = statuses[active] ?: return null
    if (status == MapDetailStatus.Drawn || status == MapDetailStatus.Offline) return null
    return MapNotice.LayerStatus(active, status)
}

/** Target zoom when tapping a "No … here" notice to jump to [this] layer's nearest known place. */
internal fun MapDetail.nearestTargetZoom(currentZoom: Double): Double =
    when (this) {
        MapDetail.PubkyPlaces -> max(currentZoom, MapPlacesLayer.MIN_ZOOM + 2.0)
        MapDetail.Bookmarks, MapDetail.Bitcoin -> max(currentZoom, BitcoinLayer.MIN_OSM_ZOOM + 1.0)
        MapDetail.Wheelchair -> max(currentZoom, WheelchairLayer.MIN_ZOOM + 0.1)
        MapDetail.Vegan -> max(currentZoom, VeganLayer.MIN_ZOOM + 0.1)
        MapDetail.Motorhomes -> max(currentZoom, MotorhomeLayer.MIN_ZOOM + 0.1)
        MapDetail.EmissionZones -> max(currentZoom, EMISSION_ZONE_MIN_ZOOM + 0.5)
        MapDetail.Outdoor -> max(currentZoom, OUTDOOR_MIN_ZOOM + 0.1)
        MapDetail.Foraging -> max(currentZoom, ForagingLayer.MIN_ZOOM + 0.1)
        MapDetail.StreetPhotos -> max(currentZoom, STREET_PHOTO_LINES_ZOOM.toDouble())
        MapDetail.Transit, MapDetail.Cycling, MapDetail.Hiking -> max(currentZoom, 15.0)
    }

/** The [ServicePart] reported by [this] layer when its servers cannot be reached; null when local. */
internal val MapDetail.servicePart: ServicePart?
    get() =
        when (this) {
            MapDetail.PubkyPlaces -> ServicePart.Pinakes
            MapDetail.Bookmarks -> null
            MapDetail.StreetPhotos -> ServicePart.StreetPhotos
            MapDetail.Transit, MapDetail.Cycling, MapDetail.Hiking -> ServicePart.MapLayers
            MapDetail.Bitcoin -> ServicePart.Bitcoin
            MapDetail.Outdoor -> null
            MapDetail.Wheelchair -> ServicePart.Wheelchair
            MapDetail.Vegan -> ServicePart.Vegan
            MapDetail.Motorhomes -> ServicePart.Motorhomes
            MapDetail.EmissionZones -> null
            MapDetail.Foraging -> ServicePart.Foraging
        }

internal fun MapDetail.zoomPhrase(): String = phrase()

internal fun MapDetail.loadingPhrase(): String = phrase()

internal fun MapDetail.emptyPhrase(): String = phrase()

private fun MapDetail.phrase(): String =
    when (this) {
        MapDetail.PubkyPlaces -> "Pubky places"
        MapDetail.Bookmarks -> "bookmarks"
        MapDetail.StreetPhotos -> "street view"
        MapDetail.Transit -> "transit"
        MapDetail.Cycling -> "cycling routes"
        MapDetail.Hiking -> "hiking trails"
        MapDetail.Bitcoin -> "bitcoin places"
        MapDetail.Outdoor -> "outdoor essentials"
        MapDetail.Wheelchair -> "wheelchair access"
        MapDetail.Vegan -> "vegan places"
        MapDetail.Motorhomes -> "motorhome places"
        MapDetail.EmissionZones -> "emission zones"
        MapDetail.Foraging -> "foraging forecast"
    }
