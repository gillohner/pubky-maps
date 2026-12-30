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
import org.robolectric.RobolectricTestRunner
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.GuidanceLocationCollectionEffect
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.RouteStep
import to.pubky.maps.routing.Routing
import to.pubky.maps.routing.TollTraceRouting
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.Turn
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

        fun emitFix(
            point: GeoPoint,
            measuredAt: Instant,
            mark: kotlin.time.TimeMark,
        ) {
            events.tryEmit(
                LocationEvent.Update(
                    measurement = LocationMeasurement(position = Position(point.lon, point.lat), measuredAt = measuredAt),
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
            val m0 = scheduler.timeSource.markNow()
            directions.startGuidance(route.points[0], accuracyMeters = 5.0, measuredAt = t0, fixMark = m0)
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
            directions.startGuidance(route.points[0], accuracyMeters = 5.0, fixMark = scheduler.timeSource.markNow())
            scheduler.advanceTimeBy(10.seconds)
            directions.guide(route.points[2], accuracyMeters = 5.0, fixMark = scheduler.timeSource.markNow())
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
}
