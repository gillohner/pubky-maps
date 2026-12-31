package to.pubky.maps.android

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.maplibre.compose.location.LocationAccuracyAuthorization
import org.maplibre.compose.location.LocationBackendAvailability
import org.maplibre.compose.location.LocationEvent
import org.maplibre.compose.location.LocationMeasurement
import org.maplibre.compose.location.LocationPermission
import org.maplibre.compose.location.LocationProvider
import org.maplibre.compose.location.LocationRequest
import org.maplibre.compose.location.LocationTrackingStatus
import org.maplibre.compose.location.LocationUnavailableReason
import org.maplibre.compose.location.rememberLocationState
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.extensions.meters
import org.robolectric.RobolectricTestRunner
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.GuidanceLocationCollectionEffect
import to.pubky.maps.map.TrackGuidanceStarter
import to.pubky.maps.map.rememberStartDirections
import to.pubky.maps.map.rememberStartTrackGuidance
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.NoLocationReason
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStep
import to.pubky.maps.routing.Routing
import to.pubky.maps.routing.TollTraceRouting
import to.pubky.maps.routing.TraceRouteRouting
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.Turn
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Verifies [GuidanceLocationCollectionEffect] recovers [LocationState] from [LocationTrackingStatus.Unavailable]
 * during on-screen guidance (`!bgLocationActive`) and never calls `stopEstimation()` while
 * [GuidanceService] runs guidance (`bgLocationActive == true`).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class GuidanceLocationRecoveryTest {
    private val scheduler = TestCoroutineScheduler()
    private val dispatcher = StandardTestDispatcher(scheduler)

    @get:Rule
    val compose = createComposeRule(effectContext = dispatcher)

    private class FakeLocationProvider(
        var servicesEnabled: Boolean = true,
    ) : LocationProvider {
        override val backendAvailability: LocationBackendAvailability = LocationBackendAvailability.Available
        private val permFlow =
            MutableStateFlow<LocationPermission>(
                LocationPermission.Granted(LocationAccuracyAuthorization.Precise),
            )
        override val permission: StateFlow<LocationPermission> = permFlow
        private val events = MutableSharedFlow<LocationEvent>(extraBufferCapacity = 16)
        var subscriptions: Int = 0
            private set

        override fun updates(request: LocationRequest): Flow<LocationEvent> =
            flow {
                subscriptions += 1
                if (!servicesEnabled) {
                    emit(LocationEvent.Unavailable(LocationUnavailableReason.ServicesDisabled))
                    kotlinx.coroutines.awaitCancellation()
                }
                events.collect { emit(it) }
            }

        fun setPermission(permission: LocationPermission) {
            permFlow.value = permission
        }

        fun emitFix(
            point: GeoPoint,
            measuredAt: Instant,
            mark: kotlin.time.TimeMark,
            accuracyMeters: Double? = null,
        ) {
            events.tryEmit(
                LocationEvent.Update(
                    measurement =
                        LocationMeasurement(
                            position = Position(point.lon, point.lat),
                            horizontalAccuracy = accuracyMeters?.meters,
                            measuredAt = measuredAt,
                        ),
                    measurementMark = mark,
                ),
            )
        }

        fun emitUnavailable() {
            servicesEnabled = false
            events.tryEmit(LocationEvent.Unavailable(LocationUnavailableReason.ServicesDisabled))
        }
    }

    private fun tunnelRoute(): Pair<Route, String> {
        val points = List(21) { i -> GeoPoint(47.0 + i * 0.0009, 8.5) }
        val route =
            Route(
                seconds = 100.0,
                meters = 2000.0,
                points = points,
                steps =
                    listOf(
                        RouteStep("Drive north.", Turn.Depart, 2000.0, points.first(), shapeIndex = 0, seconds = 100.0),
                        RouteStep("Arrive.", Turn.Arrive, 0.0, points.last(), shapeIndex = 20, seconds = 0.0),
                    ),
            )
        val traceJson =
            """{"units":"kilometers","edges":[{"tunnel":true,"toll":false,"length":2.0,"speed":72.0,"begin_shape_index":0,"end_shape_index":20}]}"""
        return route to traceJson
    }

    @Test
    fun locationOffAndOnWithoutServiceRetriesLocationStateAndResumesGuidance() {
        val (route, traceJson) = tunnelRoute()
        val routing =
            object : Routing, TollTraceRouting {
                override suspend fun route(
                    points: List<GeoPoint>,
                    mode: TravelMode,
                ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                override suspend fun traceAttributes(
                    server: String,
                    encodedPolyline: String,
                ): String = traceJson
            }
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val directions =
                DirectionsController(
                    routing = routing,
                    scope = scope,
                    work = dispatcher,
                    timeSource = scheduler.timeSource,
                    camerasOnRoute = { _, _ -> null },
                )
            directions.start("osm:node/1", route.points.last(), route.points.first())
            scheduler.advanceUntilIdle()

            val t0 = Instant.parse("2026-12-30T10:00:00Z")
            val provider = FakeLocationProvider()
            directions.startGuidance(route.points[0], accuracyMeters = 5.0, measuredAt = t0, age = Duration.ZERO)
            var latestStatus: LocationTrackingStatus? = null

            compose.mainClock.autoAdvance = false
            compose.setContent {
                val locationState = rememberLocationState(provider = provider)
                latestStatus = locationState.status
                val open = directions.directions.collectAsState().value
                GuidanceLocationCollectionEffect(
                    directions = directions,
                    locationState = locationState,
                    guiding = open?.guiding == true,
                    isTransit = false,
                    arrived = false,
                    bgLocationActive = false,
                )
            }
            compose.mainClock.advanceTimeBy(100)

            // Drive into the tunnel and enter tunnel estimation.
            compose.mainClock.advanceTimeBy(10_000)
            provider.emitFix(route.points[2], t0 + 10.seconds, scheduler.timeSource.markNow())
            compose.mainClock.advanceTimeBy(5_000)
            assertTrue("Expected tunnel estimation before location loss", directions.directions.value!!.tunnelEstimated)
            assertEquals(route.points[2], directions.directions.value!!.realPosition)

            // User switches location OFF -> status becomes Unavailable -> stopEstimation() runs.
            val subscriptionsBeforeOff = provider.subscriptions
            provider.emitUnavailable()
            compose.mainClock.advanceTimeBy(100)
            assertTrue(latestStatus is LocationTrackingStatus.Unavailable)
            val stopped = directions.directions.value!!
            assertFalse("stopEstimation must run when location turns off without service", stopped.positionEstimated)
            assertEquals(route.points[2], stopped.position)

            // Within ~1 s, GuidanceLocationCollectionEffect retries locationState so recovery works once location is back on.
            provider.servicesEnabled = true
            compose.mainClock.advanceTimeBy(1_000)
            assertTrue(
                "locationState.retry() must resubscribe LocationProvider while Unavailable during guidance",
                provider.subscriptions > subscriptionsBeforeOff,
            )

            // Deliver a real fix after location is back ON -> guide() accepts it and tunnel estimation resumes!
            compose.mainClock.advanceTimeBy(5_000)
            provider.emitFix(route.points[4], t0 + 16.seconds, scheduler.timeSource.markNow())
            compose.mainClock.advanceTimeBy(100)
            assertTrue(latestStatus is LocationTrackingStatus.Tracking)
            assertEquals(route.points[4], directions.directions.value!!.realPosition)

            compose.mainClock.advanceTimeBy(5_000)
            assertTrue(
                "Tunnel estimation must resume after location returns without service",
                directions.directions.value!!.tunnelEstimated,
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun unavailableLocationStateInUiDoesNotStopServiceEstimationWhileBgLocationActive() {
        val (route, traceJson) = tunnelRoute()
        val routing =
            object : Routing, TollTraceRouting {
                override suspend fun route(
                    points: List<GeoPoint>,
                    mode: TravelMode,
                ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                override suspend fun traceAttributes(
                    server: String,
                    encodedPolyline: String,
                ): String = traceJson
            }
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val directions =
                DirectionsController(
                    routing = routing,
                    scope = scope,
                    work = dispatcher,
                    timeSource = scheduler.timeSource,
                    camerasOnRoute = { _, _ -> null },
                )
            directions.start("osm:node/1", route.points.last(), route.points.first())
            scheduler.advanceUntilIdle()
            directions.startGuidance(route.points[0], accuracyMeters = 5.0, age = Duration.ZERO)
            scheduler.advanceTimeBy(10.seconds)
            directions.guide(route.points[2], accuracyMeters = 5.0, age = Duration.ZERO)
            repeat(5) {
                scheduler.advanceTimeBy(1.seconds)
                directions.tickGuidance()
            }
            assertTrue(directions.directions.value!!.tunnelEstimated)

            val provider = FakeLocationProvider(servicesEnabled = false)
            var latestStatus: LocationTrackingStatus? = null
            var bgActive by mutableStateOf(true)
            var recompositionTick by mutableStateOf(0)

            compose.mainClock.autoAdvance = false
            compose.setContent {
                @Suppress("UNUSED_EXPRESSION")
                recompositionTick
                val locationState = rememberLocationState(provider = provider)
                latestStatus = locationState.status
                GuidanceLocationCollectionEffect(
                    directions = directions,
                    locationState = locationState,
                    guiding = true,
                    isTransit = false,
                    arrived = false,
                    bgLocationActive = bgActive,
                )
            }
            repeat(3) {
                compose.mainClock.advanceTimeByFrame()
                scheduler.runCurrent()
            }
            assertTrue("Expected Unavailable status, got $latestStatus", latestStatus is LocationTrackingStatus.Unavailable)
            assertTrue(
                "Stale Unavailable UI LocationState must NOT kill active GuidanceService estimation",
                directions.directions.value!!.tunnelEstimated,
            )

            // Recompose while bgLocationActive remains true: still must not stop service estimation.
            compose.runOnUiThread { recompositionTick = 1 }
            compose.mainClock.advanceTimeBy(200)
            compose.waitForIdle()
            assertTrue(directions.directions.value!!.tunnelEstimated)

            // If service stops handing back ownership while UI locationState is genuinely Unavailable, stopEstimation runs.
            compose.runOnUiThread { bgActive = false }
            compose.mainClock.advanceTimeBy(200)
            compose.waitForIdle()
            assertFalse(
                "Expected stopEstimation once bgLocationActive=false and status=$latestStatus",
                directions.directions.value!!.positionEstimated,
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun retryBacksOffAndStopsWhenArrivedOrBgActive() {
        val (route, traceJson) = tunnelRoute()
        val routing =
            object : Routing, TollTraceRouting {
                override suspend fun route(
                    points: List<GeoPoint>,
                    mode: TravelMode,
                ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                override suspend fun traceAttributes(
                    server: String,
                    encodedPolyline: String,
                ): String = traceJson
            }
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val directions =
                DirectionsController(
                    routing = routing,
                    scope = scope,
                    work = dispatcher,
                    timeSource = scheduler.timeSource,
                    camerasOnRoute = { _, _ -> null },
                )
            directions.start("osm:node/1", route.points.last(), route.points.first())
            scheduler.advanceUntilIdle()
            directions.startGuidance(route.points[0], accuracyMeters = 5.0)

            val provider = FakeLocationProvider(servicesEnabled = false)
            var arrived by mutableStateOf(false)
            var bgActive by mutableStateOf(false)
            compose.mainClock.autoAdvance = false
            compose.setContent {
                val locationState = rememberLocationState(provider = provider)
                GuidanceLocationCollectionEffect(
                    directions = directions,
                    locationState = locationState,
                    guiding = true,
                    isTransit = false,
                    arrived = arrived,
                    bgLocationActive = bgActive,
                )
            }
            compose.mainClock.advanceTimeBy(100)
            assertEquals(1, provider.subscriptions)

            // Over 7 s while still Unavailable: retries at 1 s, +2 s (=3 s), +4 s (=7 s) -> 3 retries (total 4).
            compose.mainClock.advanceTimeBy(7_000)
            assertEquals(4, provider.subscriptions)

            // Cap at 10 s: next wait is 8 s (total 15 s) -> +1 retry (5), then 10 s (total 25 s) -> +1 retry (6).
            compose.mainClock.advanceTimeBy(8_000)
            assertEquals(5, provider.subscriptions)
            compose.mainClock.advanceTimeBy(10_000)
            assertEquals(6, provider.subscriptions)

            // While service runs guidance, no retry occurs.
            compose.runOnUiThread { bgActive = true }
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(15_000)
            assertEquals(6, provider.subscriptions)

            // Once arrived, no retry occurs either.
            compose.runOnUiThread {
                bgActive = false
                arrived = true
            }
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(15_000)
            assertEquals(6, provider.subscriptions)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun collectionEffectAcceptsFutureAndNormalMarksAndIgnoresSixtySecondOldMark() {
        val (route, traceJson) = tunnelRoute()
        val routing =
            object : Routing, TollTraceRouting {
                override suspend fun route(
                    points: List<GeoPoint>,
                    mode: TravelMode,
                ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                override suspend fun traceAttributes(
                    server: String,
                    encodedPolyline: String,
                ): String = traceJson
            }
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val directions =
                DirectionsController(
                    routing = routing,
                    scope = scope,
                    work = dispatcher,
                    timeSource = scheduler.timeSource,
                    camerasOnRoute = { _, _ -> null },
                )
            directions.start("osm:node/1", route.points.last(), route.points.first())
            scheduler.advanceUntilIdle()
            scheduler.advanceTimeBy(120.seconds)

            val t0 = Instant.parse("2026-12-30T10:00:00Z")
            val provider = FakeLocationProvider()
            directions.startGuidance(route.points[0], accuracyMeters = 5.0, measuredAt = t0, age = Duration.ZERO)

            compose.mainClock.autoAdvance = false
            compose.setContent {
                val locationState = rememberLocationState(provider = provider)
                GuidanceLocationCollectionEffect(
                    directions = directions,
                    locationState = locationState,
                    guiding = true,
                    isTransit = false,
                    arrived = false,
                    bgLocationActive = false,
                )
            }
            compose.mainClock.advanceTimeBy(100)

            // Future measurementMark -> clamped to age 0 -> accepted, and subsequent normal marks are all taken.
            provider.emitFix(route.points[1], t0 + 1.seconds, scheduler.timeSource.markNow() + 60.seconds)
            compose.mainClock.advanceTimeBy(100)
            assertEquals(route.points[1], directions.directions.value?.realPosition)

            compose.mainClock.advanceTimeBy(1_000)
            provider.emitFix(route.points[2], t0 + 2.seconds, scheduler.timeSource.markNow())
            compose.mainClock.advanceTimeBy(100)
            assertEquals(route.points[2], directions.directions.value?.realPosition)

            // 60 s old measurementMark -> age 60 s > 5 s -> ignored.
            provider.emitFix(route.points[0], t0 + 3.seconds, scheduler.timeSource.markNow() - 60.seconds)
            compose.mainClock.advanceTimeBy(100)
            assertEquals(route.points[2], directions.directions.value?.realPosition)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun rememberStartTrackGuidanceIgnoresCoarseFirstFixUntilGoodFixArrivesAndRequestsOnce() {
        val line = listOf(GeoPoint(47.000, 8.500), GeoPoint(47.005, 8.500), GeoPoint(47.010, 8.500))
        val matched =
            Route(
                seconds = 120.0,
                meters = 1_110.0,
                points = line,
                steps =
                    listOf(
                        RouteStep("Head north.", Turn.Depart, 1_110.0, line.first(), shapeIndex = 0, seconds = 120.0),
                        RouteStep("Arrive.", Turn.Arrive, 0.0, line.last(), shapeIndex = line.lastIndex, seconds = 0.0),
                    ),
            )
        val tracePositions = ArrayList<GeoPoint>()
        val routing =
            object : Routing, TraceRouteRouting {
                override suspend fun route(
                    points: List<GeoPoint>,
                    mode: TravelMode,
                ): RouteAnswer = RouteAnswer.Unreachable

                override suspend fun traceRoute(
                    points: List<GeoPoint>,
                    mode: TravelMode,
                    vehicle: VehicleProfile,
                    stopIndices: Set<Int>,
                ): RouteAnswer {
                    tracePositions += points.first()
                    return RouteAnswer.Found(matched, "https://v.test")
                }
            }
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val directions =
                DirectionsController(
                    routing = routing,
                    scope = scope,
                    work = dispatcher,
                    timeSource = scheduler.timeSource,
                    camerasOnRoute = { _, _ -> null },
                )
            val provider = FakeLocationProvider()
            val t0 = Instant.parse("2026-12-30T10:00:00Z")
            lateinit var starter: TrackGuidanceStarter
            compose.mainClock.autoAdvance = false
            compose.setContent {
                val locationState = rememberLocationState(provider = provider)
                rememberStartDirections(directions, locationState)
                starter = rememberStartTrackGuidance(directions, locationState)
            }
            compose.mainClock.advanceTimeBy(100)

            // Cached 1 km fix present before Start tap: must stay Locating with 0 trace requests.
            val coarsePoint = GeoPoint(47.020, 8.520)
            provider.emitFix(coarsePoint, t0, scheduler.timeSource.markNow(), accuracyMeters = 1_000.0)
            compose.mainClock.advanceTimeBy(100)

            val track = OpenTrack(Track("Hike", listOf(line)), "Hike", 1L)
            starter.start(track, TravelMode.Walk)
            compose.mainClock.advanceTimeBy(100)
            assertEquals(RouteStatus.Locating, directions.directions.value?.status)
            assertEquals(0, tracePositions.size)

            // A fresh fine fix arrives -> one trace request, starting from the fine position.
            provider.emitFix(line.first(), t0 + 1.seconds, scheduler.timeSource.markNow(), accuracyMeters = 5.0)
            compose.mainClock.advanceTimeBy(100)
            scheduler.advanceUntilIdle()
            assertEquals(1, tracePositions.size)
            assertTrue(directions.directions.value?.status is RouteStatus.Found)
            assertEquals(line.first(), directions.directions.value?.position)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun rememberStartTrackGuidanceWithApproximatePermissionShowsApproximateNoticeAndRecoversOnPrecise() {
        val line = listOf(GeoPoint(47.000, 8.500), GeoPoint(47.005, 8.500), GeoPoint(47.010, 8.500))
        val matched =
            Route(
                seconds = 120.0,
                meters = 1_110.0,
                points = line,
                steps =
                    listOf(
                        RouteStep("Head north.", Turn.Depart, 1_110.0, line.first(), shapeIndex = 0, seconds = 120.0),
                        RouteStep("Arrive.", Turn.Arrive, 0.0, line.last(), shapeIndex = line.lastIndex, seconds = 0.0),
                    ),
            )
        var traceCalls = 0
        val routing =
            object : Routing, TraceRouteRouting {
                override suspend fun route(
                    points: List<GeoPoint>,
                    mode: TravelMode,
                ): RouteAnswer = RouteAnswer.Unreachable

                override suspend fun traceRoute(
                    points: List<GeoPoint>,
                    mode: TravelMode,
                    vehicle: VehicleProfile,
                    stopIndices: Set<Int>,
                ): RouteAnswer {
                    traceCalls += 1
                    return RouteAnswer.Found(matched, "https://v.test")
                }
            }
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val directions =
                DirectionsController(
                    routing = routing,
                    scope = scope,
                    work = dispatcher,
                    timeSource = scheduler.timeSource,
                    camerasOnRoute = { _, _ -> null },
                )
            val provider = FakeLocationProvider()
            provider.setPermission(LocationPermission.Granted(LocationAccuracyAuthorization.Approximate))
            val t0 = Instant.parse("2026-12-30T10:00:00Z")
            lateinit var starter: TrackGuidanceStarter
            compose.mainClock.autoAdvance = false
            compose.setContent {
                val locationState = rememberLocationState(provider = provider)
                rememberStartDirections(directions, locationState)
                starter = rememberStartTrackGuidance(directions, locationState)
            }
            compose.mainClock.advanceTimeBy(100)
            provider.emitFix(GeoPoint(47.020, 8.520), t0, scheduler.timeSource.markNow(), accuracyMeters = 2_000.0)
            compose.mainClock.advanceTimeBy(100)

            starter.start(OpenTrack(Track("Approx", listOf(line)), "Approx", 2L), TravelMode.Walk)
            compose.mainClock.advanceTimeBy(100)
            assertEquals(RouteStatus.NoLocation(NoLocationReason.Approximate), directions.directions.value?.status)
            assertEquals(0, traceCalls)

            // Revoking location permission updates NoLocation from Approximate to AccessOff, and restoring Approximate updates back.
            provider.setPermission(LocationPermission.NotGranted(canRequest = false))
            compose.mainClock.advanceTimeBy(100)
            assertEquals(RouteStatus.NoLocation(NoLocationReason.AccessOff), directions.directions.value?.status)

            provider.setPermission(LocationPermission.Granted(LocationAccuracyAuthorization.Approximate))
            compose.mainClock.advanceTimeBy(100)
            assertEquals(RouteStatus.NoLocation(NoLocationReason.Approximate), directions.directions.value?.status)

            // Transitioning from NoFix -> Approximate -> Precise updates the notice and resumes locating.
            provider.setPermission(LocationPermission.Granted(LocationAccuracyAuthorization.Precise))
            compose.mainClock.advanceTimeBy(100)
            starter.start(OpenTrack(Track("NoFix", listOf(line)), "NoFix", 3L), TravelMode.Walk)
            compose.mainClock.advanceTimeBy(100)
            assertEquals(RouteStatus.Locating, directions.directions.value?.status)
            directions.locationMissing(NoLocationReason.NoFix)
            assertEquals(RouteStatus.NoLocation(NoLocationReason.NoFix), directions.directions.value?.status)

            provider.setPermission(LocationPermission.Granted(LocationAccuracyAuthorization.Approximate))
            compose.mainClock.advanceTimeBy(100)
            assertEquals(RouteStatus.NoLocation(NoLocationReason.Approximate), directions.directions.value?.status)

            provider.setPermission(LocationPermission.Granted(LocationAccuracyAuthorization.Precise))
            compose.mainClock.advanceTimeBy(100)
            assertEquals(RouteStatus.Locating, directions.directions.value?.status)
            provider.emitFix(line.first(), t0 + 1.seconds, scheduler.timeSource.markNow(), accuracyMeters = 5.0)
            compose.mainClock.advanceTimeBy(100)
            scheduler.advanceUntilIdle()
            assertEquals(1, traceCalls)
            assertTrue(directions.directions.value?.status is RouteStatus.Found)

            // Transitioning from Approximate to Precise while device location is Unavailable immediately reports LocationOff.
            provider.setPermission(LocationPermission.Granted(LocationAccuracyAuthorization.Approximate))
            compose.mainClock.advanceTimeBy(100)
            starter.start(OpenTrack(Track("LocationOff", listOf(line)), "LocationOff", 4L), TravelMode.Walk)
            compose.mainClock.advanceTimeBy(100)
            assertEquals(RouteStatus.NoLocation(NoLocationReason.Approximate), directions.directions.value?.status)

            provider.emitUnavailable()
            compose.mainClock.advanceTimeBy(100)
            provider.setPermission(LocationPermission.Granted(LocationAccuracyAuthorization.Precise))
            compose.mainClock.advanceTimeBy(100)
            assertEquals(RouteStatus.NoLocation(NoLocationReason.LocationOff), directions.directions.value?.status)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun savedRouteShowingALocationNoticeSaysAccessIsNeededAtOnceWhenTheProviderReportsNotDetermined() {
        val line = listOf(GeoPoint(47.000, 8.500), GeoPoint(47.005, 8.500), GeoPoint(47.010, 8.500))
        val routing =
            object : Routing, TraceRouteRouting {
                override suspend fun route(
                    points: List<GeoPoint>,
                    mode: TravelMode,
                ): RouteAnswer = RouteAnswer.Unreachable

                override suspend fun traceRoute(
                    points: List<GeoPoint>,
                    mode: TravelMode,
                    vehicle: VehicleProfile,
                    stopIndices: Set<Int>,
                ): RouteAnswer = RouteAnswer.Unreachable
            }
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val directions =
                DirectionsController(
                    routing = routing,
                    scope = scope,
                    work = dispatcher,
                    timeSource = scheduler.timeSource,
                    camerasOnRoute = { _, _ -> null },
                )
            val provider = FakeLocationProvider()
            provider.setPermission(LocationPermission.Granted(LocationAccuracyAuthorization.Approximate))
            lateinit var starter: TrackGuidanceStarter
            compose.mainClock.autoAdvance = false
            compose.setContent {
                val locationState = rememberLocationState(provider = provider)
                rememberStartDirections(directions, locationState)
                starter = rememberStartTrackGuidance(directions, locationState)
            }
            compose.mainClock.advanceTimeBy(100)
            provider.emitFix(
                GeoPoint(47.020, 8.520),
                Instant.parse("2026-12-30T10:00:00Z"),
                scheduler.timeSource.markNow(),
                accuracyMeters = 2_000.0,
            )
            compose.mainClock.advanceTimeBy(100)
            starter.start(OpenTrack(Track("Approx", listOf(line)), "Approx", 2L), TravelMode.Walk)
            compose.mainClock.advanceTimeBy(100)
            assertEquals(RouteStatus.NoLocation(NoLocationReason.Approximate), directions.directions.value?.status)

            // A provider reports NotDetermined (Android's says NotGranted instead): the saved route says at
            // once that location access is needed, as for a refusal, instead of locating for the 30 s wait.
            provider.setPermission(LocationPermission.NotDetermined)
            compose.mainClock.advanceTimeBy(100)
            assertEquals(RouteStatus.NoLocation(NoLocationReason.AccessNotAllowed), directions.directions.value?.status)
        } finally {
            scope.cancel()
        }
    }
}
