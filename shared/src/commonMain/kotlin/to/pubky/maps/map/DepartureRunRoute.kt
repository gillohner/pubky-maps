package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.unit.DpSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import org.maplibre.compose.camera.CameraFit
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.map.MapState
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.DeparturesApi
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.Departure
import to.pubky.maps.place.DepartureRowNotice
import to.pubky.maps.place.DepartureRunRestore
import to.pubky.maps.place.DepartureRunState
import to.pubky.maps.place.DepartureRunUi
import to.pubky.maps.place.DeparturesController
import to.pubky.maps.place.DeparturesState
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceRefSaver
import to.pubky.maps.place.PlaceServices
import to.pubky.maps.place.StopBoard
import to.pubky.maps.place.StopKind
import to.pubky.maps.place.TransitStop
import to.pubky.maps.routing.TransitLeg
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.routing.fromStopToEndBounds
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.ui.SheetStop
import kotlin.time.Instant

/** Camera snapshot saved before opening a departure run or a stop from the run so Back restores it. */
data class SavedCameraView(
    val lat: Double,
    val lon: Double,
    val zoom: Double,
    val bearing: Double,
    val pitch: Double,
) {
    fun toCameraUpdate(): CameraUpdate =
        CameraUpdate(
            center = Position(longitude = lon, latitude = lat),
            zoom = zoom,
            bearing = bearing,
            pitch = pitch,
        )

    companion object {
        fun of(position: CameraPosition): SavedCameraView =
            SavedCameraView(
                lat = position.center.latitude,
                lon = position.center.longitude,
                zoom = position.zoom,
                bearing = position.bearing,
                pitch = position.pitch,
            )
    }
}

/** Saved state for the stop page that opened the active departure run. */
data class DepartureActiveHost(
    val hostPlaceUri: String,
    val hostSheetStop: SheetStop,
    val hostScrollOffset: Int,
    val hostCamera: SavedCameraView,
)

/** One stop-browsing hop pushed onto the Back stack when tapping a stop's arrow inside a departure run. */
data class DepartureBackEntry(
    val stopPlace: PlaceRef,
    val hostPlace: PlaceRef,
    val restore: DepartureRunRestore,
    val hostSheetStop: SheetStop,
    val hostScrollOffset: Int,
    val hostCamera: SavedCameraView,
    val runCamera: SavedCameraView,
    val runSheetStop: SheetStop,
)

/** Pending scroll offset to restore once a stop's page returns from a departure run or deeper stop. */
data class DeparturePendingScroll(
    val placeUri: String,
    val offset: Int,
    val nonce: Int,
)

/** Map camera operations required by [rememberDepartureRunSlotConfig] and [DepartureRunMapEffects]. */
interface DepartureRunMapBridge {
    fun currentCamera(): SavedCameraView

    suspend fun fitRun(
        bounds: GeoBox,
        rooms: Flow<PageRoom?>,
    )

    suspend fun moveToStep(
        point: GeoPoint,
        rooms: Flow<PageRoom?>,
    )

    suspend fun moveToBrowsedStop(
        point: GeoPoint,
        zoom: Double,
        rooms: Flow<androidx.compose.ui.unit.DpRect?>,
    )

    suspend fun restoreCamera(camera: SavedCameraView)
}

/** Departure run callbacks and saved restore state passed from overlays into [rememberPlacePage]. */
@Stable
class DepartureRunSlotConfig(
    val onSelectDeparture: ((DeparturesState, Departure) -> Unit)?,
    val rowNotice: DepartureRowNotice?,
    val runUi: DepartureRunUi?,
    val runSheetStop: SheetStop?,
    val onRunSheetStopChange: (SheetStop) -> Unit,
    val pendingPlaceStopRestore: Pair<String, SheetStop>?,
    val onPlaceStopRestored: () -> Unit,
    val onPlaceSheetStopChanged: (String, SheetStop) -> Unit,
    val initialPlaceScroll: Int,
    val onPlaceScrollChanged: (String, Int) -> Unit,
    val onPlaceScrollRestored: () -> Unit,
)

@Composable
fun rememberDepartureRunSlotConfig(
    places: PlaceServices?,
    shown: ShownPlace?,
    linkOpening: Boolean,
    hasDirections: Boolean,
    ui: MapRouteUiState,
    mapState: MapState,
    moves: CameraMoves,
    onOpenLink: (String) -> Unit,
): DepartureRunSlotConfig? {
    val bridge =
        remember(mapState, moves) {
            object : DepartureRunMapBridge {
                override fun currentCamera(): SavedCameraView = SavedCameraView.of(mapState.cameraPosition)

                override suspend fun fitRun(
                    bounds: GeoBox,
                    rooms: Flow<PageRoom?>,
                ) {
                    val room = routeRoom(rooms)
                    val box =
                        org.maplibre.spatialk.geojson.BoundingBox(
                            west = bounds.west,
                            south = bounds.south,
                            east = bounds.east,
                            north = bounds.north,
                        )
                    moves.toFit(box, CameraFit(fitPadding = routeFitPadding(room, mapState.viewport?.size)))
                }

                override suspend fun moveToStep(
                    point: GeoPoint,
                    rooms: Flow<PageRoom?>,
                ) {
                    mapState.moveToStep(moves, point, rooms)
                }

                override suspend fun moveToBrowsedStop(
                    point: GeoPoint,
                    zoom: Double,
                    rooms: Flow<androidx.compose.ui.unit.DpRect?>,
                ) {
                    mapState.moveToPlaceForDepartureStop(moves, point, zoom, rooms)
                }

                override suspend fun restoreCamera(camera: SavedCameraView) {
                    moves.step(camera.toCameraUpdate())
                }
            }
        }
    return rememberDepartureRunSlotConfig(places, shown, linkOpening, hasDirections, ui, bridge, onOpenLink)
}

@Composable
fun rememberDepartureRunSlotConfig(
    places: PlaceServices?,
    shown: ShownPlace?,
    linkOpening: Boolean,
    hasDirections: Boolean,
    ui: MapRouteUiState,
    bridge: DepartureRunMapBridge,
    onOpenLink: (String) -> Unit,
): DepartureRunSlotConfig? {
    val departures = places?.departures ?: return null
    val rawRun = departures.runState.collectAsStateWithLifecycle().value
    val activeRun = rawRun?.takeIf { !hasDirections }
    val rowNotice = departures.rowNotice.collectAsStateWithLifecycle().value
    val currentShown by rememberUpdatedState(shown)

    LaunchedEffect(activeRun?.mapKey) {
        if (activeRun != null && ui.departureRunSheetStopState.value == null) {
            ui.departureRunSheetStopState.value = SheetStop.Half
        }
    }

    DepartureRunMapEffects(
        departures = departures,
        activeRun = activeRun,
        shownPlaceUri = shown?.place?.uri,
        linkOpening = linkOpening,
        ui = ui,
        bridge = bridge,
    )

    val onBackFromRun: () -> Unit = {
        val host = ui.activeDepartureHostState.value
        val openPlace = currentShown
        ui.activeDepartureHostState.value = null
        ui.activeDepartureRestoreState.value = null
        ui.departureRunSheetStopState.value = null
        departures.closeRun()
        if (host != null && openPlace != null && host.hostPlaceUri == openPlace.place.uri) {
            ui.pendingPlaceStopRestoreState.value = host.hostPlaceUri to host.hostSheetStop
            ui.pendingDepartureScrollState.value =
                DeparturePendingScroll(
                    host.hostPlaceUri,
                    host.hostScrollOffset,
                    (ui.pendingDepartureScrollState.value?.nonce ?: 0) + 1,
                )
            ui.pendingCameraRestoreState.value = host.hostCamera
        }
    }

    val runUi =
        activeRun?.let { run ->
            DepartureRunUi(
                run = run,
                onBack = onBackFromRun,
                onFocusStop = departures::focusRunStop,
                onOpenStopPlace = { stopPoint, mode ->
                    val nextPlace = stopPoint.toPlaceRef(mode) ?: return@DepartureRunUi
                    val hostPlace = currentShown?.place ?: return@DepartureRunUi
                    val host = ui.activeDepartureHostState.value
                    val entry =
                        DepartureBackEntry(
                            stopPlace = nextPlace,
                            hostPlace = hostPlace,
                            restore = run.toRestore(),
                            hostSheetStop = host?.hostSheetStop ?: currentShown?.initialStop ?: SheetStop.Lowest,
                            hostScrollOffset = host?.hostScrollOffset ?: 0,
                            hostCamera = host?.hostCamera ?: bridge.currentCamera(),
                            runCamera = bridge.currentCamera(),
                            runSheetStop = ui.departureRunSheetStopState.value ?: SheetStop.Half,
                        )
                    ui.departureBackStackState.value = ui.departureBackStackState.value + entry
                    ui.activeDepartureHostState.value = null
                    ui.activeDepartureRestoreState.value = null
                    ui.departureRunSheetStopState.value = null
                    departures.closeRun()
                    ui.browsingDepartureStopState.value = nextPlace
                },
                onOpenLink = onOpenLink,
            )
        }

    val initialScroll =
        ui.pendingDepartureScrollState.value
            ?.takeIf { it.placeUri == shown?.place?.uri }
            ?.offset ?: 0

    return remember(
        departures,
        rowNotice,
        runUi,
        ui.departureRunSheetStopState.value,
        ui.pendingPlaceStopRestoreState.value,
        initialScroll,
    ) {
        DepartureRunSlotConfig(
            onSelectDeparture = { depState, departure ->
                val board = depState.board ?: return@DepartureRunSlotConfig
                val openPlace = currentShown ?: return@DepartureRunSlotConfig
                val hostUri = openPlace.place.uri
                val scrollOffset =
                    ui.currentPlaceScrollState.value
                        ?.takeIf { it.first == hostUri }
                        ?.second ?: 0
                val hostStop =
                    ui.currentPlaceSheetStopState.value
                        ?.takeIf { it.first == hostUri }
                        ?.second ?: openPlace.initialStop
                ui.activeDepartureHostState.value =
                    DepartureActiveHost(
                        hostPlaceUri = hostUri,
                        hostSheetStop = hostStop,
                        hostScrollOffset = scrollOffset,
                        hostCamera = bridge.currentCamera(),
                    )
                departures.selectDeparture(depState.stop, board, departure)
            },
            rowNotice = rowNotice,
            runUi = runUi,
            runSheetStop = ui.departureRunSheetStopState.value,
            onRunSheetStopChange = { ui.departureRunSheetStopState.value = it },
            pendingPlaceStopRestore = ui.pendingPlaceStopRestoreState.value,
            onPlaceStopRestored = { ui.pendingPlaceStopRestoreState.value = null },
            onPlaceSheetStopChanged = { uri, sheetStop -> ui.currentPlaceSheetStopState.value = uri to sheetStop },
            initialPlaceScroll = initialScroll,
            onPlaceScrollChanged = { uri, offset -> ui.currentPlaceScrollState.value = uri to offset },
            onPlaceScrollRestored = { ui.pendingDepartureScrollState.value = null },
        )
    }
}

fun popDepartureBackStack(
    ui: MapRouteUiState,
    departures: DeparturesController?,
) {
    val stack = ui.departureBackStackState.value
    val last = stack.lastOrNull()
    if (last != null) {
        val remaining = stack.dropLast(1)
        val restoredStop = remaining.lastOrNull()?.stopPlace
        ui.departureBackStackState.value = remaining
        ui.centeredBrowsedStopKeyState.value = restoredStop?.let { browsedStopKey(remaining.size, it.uri) }
        ui.browsingDepartureStopState.value = restoredStop
        ui.suppressAutoCentreUriState.value = last.hostPlace.uri
        ui.activeDepartureHostState.value =
            DepartureActiveHost(
                hostPlaceUri = last.hostPlace.uri,
                hostSheetStop = last.hostSheetStop,
                hostScrollOffset = last.hostScrollOffset,
                hostCamera = last.hostCamera,
            )
        ui.activeDepartureRestoreState.value = last.restore
        ui.departureRunSheetStopState.value = last.runSheetStop
        ui.pendingCameraRestoreState.value = last.runCamera
        departures?.restoreRun(last.restore)
    } else {
        ui.centeredBrowsedStopKeyState.value = null
        ui.browsingDepartureStopState.value = null
    }
}

internal fun DepartureRunState.toRestore(): DepartureRunRestore =
    DepartureRunRestore(
        hostStop = hostStop,
        hostBoard = hostBoard,
        departure = departure,
        leg = leg,
        boardStopIndex = boardStopIndex,
        hasShape = hasShape,
        tripId = tripId,
        server = server,
        fittedRunKey = fittedRunKey,
        focusedPoint = focusedStop?.point,
        focusedName = focusedStop?.name,
    )

/**
 * Clears departure-run navigation when directions open; when directions target the stop currently
 * being browsed from a run, promotes that stop into [MapRouteUiState.tappedState] and closes search
 * and linked places first so the sheet stays on that stop with its route open.
 */
@Composable
fun DepartureRunDirectionsSyncEffect(
    directionsPlaceUri: String?,
    ui: MapRouteUiState,
    closeSearch: () -> Unit,
    closeLinkedPlace: () -> Unit,
    departures: DeparturesController?,
) {
    LaunchedEffect(directionsPlaceUri) {
        val dirUri = directionsPlaceUri ?: return@LaunchedEffect
        val browsed = ui.browsingDepartureStopState.value
        if (browsed != null && browsed.uri == dirUri) {
            closeSearch()
            closeLinkedPlace()
            ui.tappedState.value = browsed
        }
        clearDepartureRunNavigation(ui, departures)
    }
}

/** Keeps an open departure run restored across process death and drives its fit, stop focus and camera restoration. */
@Composable
fun DepartureRunMapEffects(
    departures: DeparturesController?,
    activeRun: DepartureRunState?,
    shownPlaceUri: String?,
    linkOpening: Boolean,
    ui: MapRouteUiState,
    bridge: DepartureRunMapBridge,
) {
    LaunchedEffect(shownPlaceUri, linkOpening) {
        if (shownPlaceUri == null && !linkOpening) {
            clearDepartureRunNavigation(ui, departures)
        }
    }

    LaunchedEffect(departures, ui.activeDepartureRestoreState.value != null) {
        val ctrl = departures ?: return@LaunchedEffect
        val restore = ui.activeDepartureRestoreState.value ?: return@LaunchedEffect
        if (ctrl.runState.value == null) {
            ctrl.restoreRun(restore)
        }
    }

    LaunchedEffect(activeRun) {
        if (activeRun != null) {
            ui.activeDepartureRestoreState.value = activeRun.toRestore()
        }
    }

    LaunchedEffect(activeRun?.mapKey, activeRun?.fittedRunKey) {
        val ctrl = departures ?: return@LaunchedEffect
        val run = activeRun ?: return@LaunchedEffect
        if (run.fittedRunKey == run.mapKey) return@LaunchedEffect
        val hostUri = shownPlaceUri ?: return@LaunchedEffect
        val bounds = fromStopToEndBounds(run.leg, run.leg.allStops(), run.boardStopIndex) ?: return@LaunchedEffect
        if (ctrl.runState.value?.mapKey != run.mapKey) return@LaunchedEffect
        val box =
            GeoBox(
                west = bounds.southwest.longitude,
                south = bounds.southwest.latitude,
                east = bounds.northeast.longitude,
                north = bounds.northeast.latitude,
            )
        ctrl.markRunFitted(run.mapKey)
        bridge.fitRun(box, ui.pageRoomsOf(hostUri))
    }

    LaunchedEffect(activeRun?.focusedStop?.tapCount) {
        val ctrl = departures ?: return@LaunchedEffect
        val run = activeRun ?: return@LaunchedEffect
        val focus = run.focusedStop ?: return@LaunchedEffect
        if (focus.tapCount == run.focusedMovedForTap) return@LaunchedEffect
        val hostUri = shownPlaceUri ?: return@LaunchedEffect
        ctrl.markRunFocusMoved(focus.tapCount)
        bridge.moveToStep(focus.point, ui.pageRoomsOf(hostUri))
    }

    LaunchedEffect(ui.browsingDepartureStopState.value, ui.departureBackStackState.value.size) {
        val browsed = ui.browsingDepartureStopState.value ?: return@LaunchedEffect
        val key = browsedStopKey(ui.departureBackStackState.value.size, browsed.uri)
        if (ui.centeredBrowsedStopKeyState.value == key) return@LaunchedEffect
        ui.centeredBrowsedStopKeyState.value = key
        val point = browsed.point ?: return@LaunchedEffect
        if (ui.pendingCameraRestoreState.value != null) return@LaunchedEffect
        bridge.moveToBrowsedStop(point, browsed.zoom ?: STEP_ZOOM, ui.roomsOf(browsed.uri))
    }

    LaunchedEffect(ui.pendingCameraRestoreState.value) {
        val cam = ui.pendingCameraRestoreState.value ?: return@LaunchedEffect
        ui.pendingCameraRestoreState.value = null
        bridge.restoreCamera(cam)
    }
}

private fun browsedStopKey(
    depth: Int,
    uri: String,
): String = "$depth:$uri"

private suspend fun MapState.moveToPlaceForDepartureStop(
    moves: CameraMoves,
    point: GeoPoint,
    zoom: Double,
    rooms: Flow<androidx.compose.ui.unit.DpRect?>,
) {
    val size: DpSize? = viewport?.size
    val room = openedRoom(rooms)
    val centre = centreShowing(point, room, size, zoom, cameraPosition.bearing)
    moves.toPlace(Position(longitude = centre.lon, latitude = centre.lat), zoom)
}

fun clearDepartureRunNavigation(
    ui: MapRouteUiState,
    departures: DeparturesController?,
) {
    ui.centeredBrowsedStopKeyState.value = null
    ui.browsingDepartureStopState.value = null
    ui.departureBackStackState.value = emptyList()
    ui.activeDepartureHostState.value = null
    ui.activeDepartureRestoreState.value = null
    ui.departureRunSheetStopState.value = null
    ui.pendingPlaceStopRestoreState.value = null
    ui.pendingDepartureScrollState.value = null
    ui.pendingCameraRestoreState.value = null
    ui.suppressAutoCentreUriState.value = null
    departures?.closeRun()
}

private const val MAX_SAVED_EPOCH_SECONDS = 253_402_300_799L

private fun instantFromSavedSeconds(raw: Any?): Instant? =
    (raw as? Long)?.takeIf { it in 0L..MAX_SAVED_EPOCH_SECONDS }?.let(Instant::fromEpochSeconds)

private fun saveCamera(cam: SavedCameraView): List<Any?> = listOf(cam.lat, cam.lon, cam.zoom, cam.bearing, cam.pitch)

private fun restoreCamera(saved: List<*>): SavedCameraView? {
    if (saved.size < 5) return null
    val lat = saved[0] as? Double ?: return null
    val lon = saved[1] as? Double ?: return null
    val point = geoPointOrNull(lat, lon) ?: return null
    val zoom = (saved[2] as? Double)?.takeIf { it.isFinite() } ?: return null
    val bearing = (saved[3] as? Double)?.takeIf { it.isFinite() } ?: return null
    val pitch = (saved[4] as? Double)?.takeIf { it.isFinite() } ?: return null
    return SavedCameraView(point.lat, point.lon, zoom, bearing, pitch)
}

internal val DepartureActiveHostSaver: Saver<DepartureActiveHost?, Any> =
    listSaver(
        save = { host ->
            if (host == null) {
                emptyList()
            } else {
                listOf(host.hostPlaceUri, host.hostSheetStop.name, host.hostScrollOffset) + saveCamera(host.hostCamera)
            }
        },
        restore = { saved ->
            if (saved.size < 8) {
                null
            } else {
                val uri = saved[0] as? String ?: return@listSaver null
                val stopName = saved[1] as? String ?: return@listSaver null
                val stop = SheetStop.entries.firstOrNull { it.name == stopName } ?: SheetStop.Lowest
                val scroll = ((saved[2] as? Int) ?: 0).coerceAtLeast(0)
                val cam = restoreCamera(saved.subList(3, 8)) ?: return@listSaver null
                DepartureActiveHost(uri, stop, scroll, cam)
            }
        },
    )

private fun saveStopPoint(stop: TransitStopPoint): List<Any?> =
    listOf(
        stop.name,
        stop.point?.lat,
        stop.point?.lon,
        stop.track,
        stop.scheduledTrack,
        stop.time?.epochSeconds,
        stop.scheduledTime?.epochSeconds,
        stop.delayMinutes,
        stop.timeZoneId,
        stop.cancelled,
        stop.stopId,
        stop.arrivalTime?.epochSeconds,
        stop.scheduledArrivalTime?.epochSeconds,
    )

private fun restoreStopPoint(raw: Any?): TransitStopPoint? {
    val list = raw as? List<*> ?: return null
    if (list.size < 13) return null
    val name = list[0] as? String ?: return null
    val lat = list[1] as? Double
    val lon = list[2] as? Double
    val point = if (lat != null && lon != null) geoPointOrNull(lat, lon) else null
    return TransitStopPoint(
        name = name,
        point = point,
        track = list[3] as? String,
        scheduledTrack = list[4] as? String,
        time = instantFromSavedSeconds(list[5]),
        scheduledTime = instantFromSavedSeconds(list[6]),
        delayMinutes = list[7] as? Int,
        timeZoneId = list[8] as? String,
        cancelled = list[9] as? Boolean ?: false,
        stopId = list[10] as? String,
        arrivalTime = instantFromSavedSeconds(list[11]),
        scheduledArrivalTime = instantFromSavedSeconds(list[12]),
    )
}

private fun saveTransitLeg(leg: TransitLeg): List<Any?> {
    val stops = leg.allStops().map(::saveStopPoint)
    val pts = ArrayList<Double>(leg.points.size * 2)
    for (p in leg.points) {
        pts.add(p.lat)
        pts.add(p.lon)
    }
    return listOf(
        leg.mode.name,
        leg.routeShortName,
        leg.routeLongName,
        leg.routeColorHex,
        leg.routeTextColorHex,
        leg.headsign,
        leg.agencyName,
        leg.durationSeconds,
        leg.distanceMeters,
        leg.realTime,
        leg.cancelled,
        leg.tripId,
        leg.tripShortName,
        stops,
        pts,
    )
}

private fun restoreTransitLeg(raw: Any?): TransitLeg? {
    val list = raw as? List<*> ?: return null
    if (list.size < 15) return null
    val modeName = list[0] as? String ?: return null
    val mode = TransitLegMode.entries.firstOrNull { it.name == modeName } ?: TransitLegMode.Other
    val rawStops = list[13] as? List<*> ?: return null
    val stops = rawStops.mapNotNull(::restoreStopPoint)
    // Reject truncated or partially corrupt stop lists so boardStopIndex never shifts to a wrong stop.
    if (stops.size < 2 || stops.size != rawStops.size) return null
    val rawPts = list[14] as? List<*> ?: emptyList<Any?>()
    val pts =
        buildList {
            var i = 0
            while (i + 1 < rawPts.size) {
                val lat = rawPts[i] as? Double
                val lon = rawPts[i + 1] as? Double
                if (lat != null && lon != null) geoPointOrNull(lat, lon)?.let(::add)
                i += 2
            }
        }
    return TransitLeg(
        mode = mode,
        routeShortName = list[1] as? String,
        routeLongName = list[2] as? String,
        routeColorHex = list[3] as? String,
        routeTextColorHex = list[4] as? String,
        headsign = list[5] as? String,
        agencyName = list[6] as? String,
        from = stops.first(),
        to = stops.last(),
        durationSeconds = (list[7] as? Long)?.coerceAtLeast(0L) ?: 0L,
        distanceMeters = (list[8] as? Double)?.takeIf { it.isFinite() && it >= 0.0 },
        points = pts,
        intermediateStops = if (stops.size > 2) stops.subList(1, stops.lastIndex) else emptyList(),
        realTime = list[9] as? Boolean ?: false,
        cancelled = list[10] as? Boolean ?: false,
        tripId = list[11] as? String,
        tripShortName = list[12] as? String,
    )
}

private fun saveRunRestoreData(restore: DepartureRunRestore): List<Any?> =
    listOf(
        restore.hostStop.name,
        restore.hostStop.point.lat,
        restore.hostStop.point.lon,
        restore.hostStop.kind?.name,
        restore.hostBoard.stop,
        restore.hostBoard.timeZoneId,
        restore.hostBoard.credit?.label,
        restore.hostBoard.credit?.url,
        restore.hostBoard.server,
        restore.hostBoard.api?.name,
        restore.hostBoard.stopId,
        restore.hostBoard.stopPoint?.lat,
        restore.hostBoard.stopPoint?.lon,
        restore.departure.line,
        restore.departure.to,
        restore.departure.planned,
        restore.departure.delay,
        restore.departure.platform,
        restore.departure.live,
        restore.departure.mode?.name,
        restore.departure.tripId,
        restore.departure.routeColorHex,
        restore.departure.routeTextColorHex,
        restore.departure.headsign,
        restore.departure.boardStopId,
        restore.departure.boardStopName,
        restore.departure.boardStopPoint?.lat,
        restore.departure.boardStopPoint?.lon,
        saveTransitLeg(restore.leg),
        restore.boardStopIndex,
        restore.hasShape,
        restore.tripId,
        restore.server,
        restore.fittedRunKey,
        restore.focusedPoint?.lat,
        restore.focusedPoint?.lon,
        restore.focusedName,
    )

private fun restoreRunRestoreData(saved: List<*>): DepartureRunRestore? {
    if (saved.size < 37) return null
    val hostLat = saved[1] as? Double ?: return null
    val hostLon = saved[2] as? Double ?: return null
    val hostPoint = geoPointOrNull(hostLat, hostLon) ?: return null
    val hostKind = (saved[3] as? String)?.let { k -> StopKind.entries.firstOrNull { it.name == k } }
    val hostStop = TransitStop(saved[0] as? String, hostPoint, hostKind)
    val boardStop = saved[4] as? String ?: return null
    val creditLabel = saved[6] as? String
    val creditUrl = saved[7] as? String
    val credit = if (creditLabel != null && creditUrl != null) AttributionLink(creditLabel, creditUrl) else null
    val boardApi = (saved[9] as? String)?.let { a -> DeparturesApi.entries.firstOrNull { it.name == a } }
    val boardLat = saved[11] as? Double
    val boardLon = saved[12] as? Double
    val hostBoard =
        StopBoard(
            stop = boardStop,
            departures = emptyList(),
            timeZoneId = saved[5] as? String,
            credit = credit,
            server = saved[8] as? String,
            api = boardApi,
            stopId = saved[10] as? String,
            stopPoint = if (boardLat != null && boardLon != null) geoPointOrNull(boardLat, boardLon) else null,
        )
    val depLine = saved[13] as? String ?: return null
    val depTo = saved[14] as? String ?: return null
    val depPlanned = saved[15] as? Long ?: return null
    val depMode = (saved[19] as? String)?.let { m -> TransitLegMode.entries.firstOrNull { it.name == m } }
    val depBoardLat = saved[26] as? Double
    val depBoardLon = saved[27] as? Double
    val departure =
        Departure(
            line = depLine,
            to = depTo,
            planned = depPlanned,
            delay = saved[16] as? Int,
            platform = saved[17] as? String,
            live = saved[18] as? Boolean ?: false,
            mode = depMode,
            tripId = saved[20] as? String,
            routeColorHex = saved[21] as? String,
            routeTextColorHex = saved[22] as? String,
            headsign = saved[23] as? String,
            boardStopId = saved[24] as? String,
            boardStopName = saved[25] as? String,
            boardStopPoint = if (depBoardLat != null && depBoardLon != null) geoPointOrNull(depBoardLat, depBoardLon) else null,
        )
    val leg = restoreTransitLeg(saved[28]) ?: return null
    val focLat = saved[34] as? Double
    val focLon = saved[35] as? Double
    return DepartureRunRestore(
        hostStop = hostStop,
        hostBoard = hostBoard,
        departure = departure,
        leg = leg,
        boardStopIndex = (saved[29] as? Int)?.takeIf { it in leg.allStops().indices },
        hasShape = saved[30] as? Boolean ?: false,
        tripId = saved[31] as? String,
        server = saved[32] as? String,
        fittedRunKey = saved[33] as? String,
        focusedPoint = if (focLat != null && focLon != null) geoPointOrNull(focLat, focLon) else null,
        focusedName = saved[36] as? String,
    )
}

internal val DepartureRunRestoreSaver: Saver<DepartureRunRestore?, Any> =
    listSaver(
        save = { restore -> if (restore == null) emptyList() else saveRunRestoreData(restore) },
        restore = { saved -> restoreRunRestoreData(saved) },
    )

internal val DepartureBackStackSaver: Saver<List<DepartureBackEntry>, Any> =
    listSaver(
        save = { entries ->
            entries.map { entry ->
                val stopSaved = with(PlaceRefSaver) { save(entry.stopPlace) }
                val hostSaved = with(PlaceRefSaver) { save(entry.hostPlace) }
                listOf(
                    stopSaved,
                    hostSaved,
                    saveRunRestoreData(entry.restore),
                    entry.hostSheetStop.name,
                    entry.hostScrollOffset,
                    saveCamera(entry.hostCamera),
                    saveCamera(entry.runCamera),
                    entry.runSheetStop.name,
                )
            }
        },
        restore = { saved ->
            saved.mapNotNull { row ->
                if (row.size < 8) return@mapNotNull null
                val stopPlace = row[0]?.let { with(PlaceRefSaver) { restore(it) } } ?: return@mapNotNull null
                val hostPlace = row[1]?.let { with(PlaceRefSaver) { restore(it) } } ?: return@mapNotNull null
                val restoreData = (row[2] as? List<*>)?.let(::restoreRunRestoreData) ?: return@mapNotNull null
                val hostStopName = row[3] as? String ?: return@mapNotNull null
                val hostStop = SheetStop.entries.firstOrNull { it.name == hostStopName } ?: SheetStop.Lowest
                val hostScroll = (row[4] as? Int ?: 0).coerceAtLeast(0)
                val hostCam = (row[5] as? List<*>)?.let(::restoreCamera) ?: return@mapNotNull null
                val runCam = (row[6] as? List<*>)?.let(::restoreCamera) ?: return@mapNotNull null
                val runStopName = row[7] as? String ?: return@mapNotNull null
                val runStop = SheetStop.entries.firstOrNull { it.name == runStopName } ?: SheetStop.Half
                DepartureBackEntry(
                    stopPlace = stopPlace,
                    hostPlace = hostPlace,
                    restore = restoreData,
                    hostSheetStop = hostStop,
                    hostScrollOffset = hostScroll,
                    hostCamera = hostCam,
                    runCamera = runCam,
                    runSheetStop = runStop,
                )
            }
        },
    )
