package to.pubky.maps.routing

import to.pubky.maps.links.GeoPoint
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.Instant
import kotlin.time.TimeMark

/** How long without a real GPS fix before guidance starts dead-reckoning along the route. */
internal val ESTIMATE_QUIET_AFTER: Duration = 2.5.seconds

/** Maximum duration of dead-reckoning outside any tunnel (e.g. streets between high buildings). */
internal val MAX_OUTSIDE_GAP_ELAPSED: Duration = 10.seconds

/** Approach window before a tunnel portal where a GPS dropout is treated as entering the tunnel. */
private const val PRE_TUNNEL_MAX_SECONDS = 10.0
private const val PRE_TUNNEL_MIN_METERS = 30.0
private const val PRE_TUNNEL_MAX_METERS = 250.0

/** Minimum real speed (m/s) required before dead-reckoning advances the position. */
private const val MIN_MOVING_SPEED_MPS = 0.4

/** Rolling window of real on-route fixes used to measure the pre-gap speed. */
private val SPEED_WINDOW: Duration = 5.seconds
private val FALLBACK_SPEED_WINDOW: Duration = 15.seconds

/** Coarse fixes worse than this accuracy (e.g. cell/Wi-Fi fallback) never interrupt tunnel estimation. */
internal const val MAX_TUNNEL_INTERRUPT_ACCURACY_METERS = 150.0

/** Post-tunnel fixes worse than this accuracy never count toward an automatic reroute. */
internal const val POST_TUNNEL_GOOD_ACCURACY_METERS = 35.0

/** Agreeing off-route fixes required to trigger a reroute shortly after exiting a tunnel. */
internal const val POST_TUNNEL_REROUTE_FIXES = 3

/** Maximum duration of the post-tunnel recovery guard once a good on-route fix has been seen. */
internal val POST_TUNNEL_RECOVERY_WINDOW: Duration = 20.seconds

/** Maximum implied speed (m/s) between consecutive off-route fixes considered agreeing. */
private const val MAX_AGREEING_JUMP_SPEED_MPS = 60.0
private const val MAX_AGREEING_JUMP_BASE_METERS = 60.0

internal sealed interface TunnelFixDecision {
    /** Coarse fallback fix while inside/waiting at a tunnel: ignore so estimation continues. */
    data object IgnoreInTunnel : TunnelFixDecision

    data class AcceptOnRoute(
        val progress: RouteProgress,
    ) : TunnelFixDecision

    data class AcceptOffRoute(
        val progress: RouteProgress,
        val countForReroute: Boolean,
        val requiredFixes: Int,
        val currentAgreeing: Int? = null,
    ) : TunnelFixDecision
}

internal data class TunnelEstimateTick(
    val point: GeoPoint,
    val progress: RouteProgress,
    val tunnelEstimated: Boolean,
    val waitingAtTunnelEnd: Boolean,
    val estimatingOutside: Boolean,
    val signalQuietFor: Duration,
)

/**
 * Tracks real GPS speed, dead-reckoning inside tunnels and short urban-canyon gaps, tunnel-exit
 * waiting, and post-tunnel poor-fix reroute suppression for one guided road route.
 */
internal class TunnelGuidanceEstimator {
    private data class SpeedSample(
        val along: Double,
        val elapsed: Duration,
        val measuredAt: Instant?,
    )

    private data class OffFixSample(
        val point: GeoPoint,
        val elapsed: Duration,
    )

    private class PostTunnelRecovery(
        val startedMark: TimeMark,
        var goodOnRouteCount: Int = 0,
        var agreeingOffFixes: Int = 0,
        var lastOffFix: OffFixSample? = null,
    )

    private val speedSamples = ArrayList<SpeedSample>()
    private var sessionStartMark: TimeMark? = null
    private var lastRouteRef: Route? = null
    private var lastRealFixMark: TimeMark? = null
    private var lastRealProgress: RouteProgress? = null
    private var lastTickQuiet: Duration = Duration.ZERO
    private var estimatedAlong: Double? = null
    private var activeTunnelEstimated: Boolean = false
    private var activeWaitingAtTunnelEnd: Boolean = false
    private var activeEstimatingOutside: Boolean = false
    private var carriedSpeedMps: Double? = null
    private var recovery: PostTunnelRecovery? = null

    fun reset(keepCarriedSpeed: Boolean = false) {
        if (!keepCarriedSpeed) {
            carriedSpeedMps = null
            lastRealFixMark = null
        }
        speedSamples.clear()
        sessionStartMark = null
        lastRouteRef = null
        lastRealProgress = null
        lastTickQuiet = Duration.ZERO
        estimatedAlong = null
        activeTunnelEstimated = false
        activeWaitingAtTunnelEnd = false
        activeEstimatingOutside = false
        recovery = null
    }

    /** Stops active dead-reckoning immediately (e.g. when location is switched off or revoked). */
    fun stopEstimation() {
        speedSamples.clear()
        carriedSpeedMps = null
        lastRealFixMark = null
        lastTickQuiet = Duration.ZERO
        estimatedAlong = null
        activeTunnelEstimated = false
        activeWaitingAtTunnelEnd = false
        activeEstimatingOutside = false
    }

    /** Anchors [route] and its [progress] after a reroute or stop change without faking a new GPS fix. */
    fun reanchorOnRoute(
        route: Route,
        progress: RouteProgress?,
    ) {
        lastRouteRef = route
        lastRealProgress = progress
    }

    fun onRealFix(
        route: Route,
        position: GeoPoint,
        accuracyMeters: Double?,
        measuredAt: Instant?,
        nowMark: TimeMark,
    ): TunnelFixDecision {
        if (lastRouteRef !== route) {
            speedSamples.clear()
            lastRouteRef = route
            estimatedAlong = null
            activeTunnelEstimated = false
            activeWaitingAtTunnelEnd = false
            activeEstimatingOutside = false
            lastRealProgress = null
            recovery = null
        }
        val inOrWaitingTunnel = activeTunnelEstimated || activeWaitingAtTunnelEnd
        if (inOrWaitingTunnel && accuracyMeters != null && accuracyMeters > MAX_TUNNEL_INTERRUPT_ACCURACY_METERS) {
            return TunnelFixDecision.IgnoreInTunnel
        }

        val previousAlong = estimatedAlong ?: lastRealProgress?.onRouteAlong ?: 0.0
        val progress = routeProgress(route, position, previousAlong, accuracyMeters)

        if (inOrWaitingTunnel) {
            recovery = PostTunnelRecovery(startedMark = nowMark)
        } else {
            val active = recovery
            if (active != null && active.startedMark.elapsedNow() >= POST_TUNNEL_RECOVERY_WINDOW) {
                recovery = null
            }
        }

        val anchor = sessionStartMark ?: nowMark.also { sessionStartMark = it }
        val nowElapsed = anchor.elapsedNow()

        estimatedAlong = null
        activeTunnelEstimated = false
        activeWaitingAtTunnelEnd = false
        activeEstimatingOutside = false
        lastRealFixMark = nowMark
        lastTickQuiet = Duration.ZERO
        lastRealProgress = progress

        if (!progress.offRoute) {
            val activeRecovery = recovery
            if (activeRecovery != null) {
                activeRecovery.agreeingOffFixes = 0
                activeRecovery.lastOffFix = null
                if (accuracyMeters == null || accuracyMeters <= POST_TUNNEL_GOOD_ACCURACY_METERS) {
                    activeRecovery.goodOnRouteCount += 1
                    if (activeRecovery.goodOnRouteCount >= 2 || activeRecovery.startedMark.elapsedNow() >= POST_TUNNEL_RECOVERY_WINDOW) {
                        recovery = null
                    }
                }
            }
            if (accuracyMeters == null || accuracyMeters <= POST_TUNNEL_GOOD_ACCURACY_METERS) {
                recordSpeedSample(progress.along, nowElapsed, measuredAt)
            }
            return TunnelFixDecision.AcceptOnRoute(progress)
        }

        val activeRecovery = recovery
        if (activeRecovery == null) {
            return TunnelFixDecision.AcceptOffRoute(
                progress = progress,
                countForReroute = true,
                requiredFixes = REROUTE_AFTER_FIXES,
            )
        }
        if (accuracyMeters != null && accuracyMeters > POST_TUNNEL_GOOD_ACCURACY_METERS) {
            return TunnelFixDecision.AcceptOffRoute(
                progress = progress,
                countForReroute = false,
                requiredFixes = POST_TUNNEL_REROUTE_FIXES,
                currentAgreeing = activeRecovery.agreeingOffFixes,
            )
        }
        val prevOff = activeRecovery.lastOffFix
        val agrees =
            if (prevOff == null) {
                false
            } else {
                val dt = (nowElapsed - prevOff.elapsed).toDouble(DurationUnit.SECONDS).coerceAtLeast(0.0)
                val dist = metersBetween(prevOff.point, position)
                dist <= maxOf(MAX_AGREEING_JUMP_BASE_METERS, dt * MAX_AGREEING_JUMP_SPEED_MPS)
            }
        activeRecovery.agreeingOffFixes = if (agrees) activeRecovery.agreeingOffFixes + 1 else 1
        activeRecovery.lastOffFix = OffFixSample(position, nowElapsed)
        return TunnelFixDecision.AcceptOffRoute(
            progress = progress,
            countForReroute = true,
            requiredFixes = POST_TUNNEL_REROUTE_FIXES,
            currentAgreeing = activeRecovery.agreeingOffFixes,
        )
    }

    fun tick(
        route: Route,
        routeTunnels: RouteTunnels,
    ): TunnelEstimateTick? {
        if (route.points.size < 2) return null
        val realFixMark = lastRealFixMark ?: return null
        val realProgress = lastRealProgress ?: return null
        if (realProgress.offRoute || realProgress.arrived) return null
        if (lastRouteRef !== route) return null

        val quiet = realFixMark.elapsedNow()
        if (quiet < ESTIMATE_QUIET_AFTER) return null

        val totalMeters = route.totalMetersByGeometry()
        val maxNonArrivedAlong = (totalMeters - ARRIVED_METERS - 1.0).coerceAtLeast(realProgress.along)

        if (activeWaitingAtTunnelEnd) {
            val stopAlong = (estimatedAlong ?: realProgress.along).coerceAtMost(maxNonArrivedAlong)
            lastTickQuiet = quiet
            return TunnelEstimateTick(
                point = pointAtAlong(route, stopAlong),
                progress = routeProgressAtAlong(route, stopAlong),
                tunnelEstimated = false,
                waitingAtTunnelEnd = true,
                estimatingOutside = false,
                signalQuietFor = quiet,
            )
        }

        val startAlong = estimatedAlong ?: realProgress.along
        val dt =
            if (estimatedAlong == null) {
                quiet.toDouble(DurationUnit.SECONDS)
            } else {
                (quiet - lastTickQuiet).toDouble(DurationUnit.SECONDS).coerceAtLeast(0.0)
            }
        lastTickQuiet = quiet

        val currentTunnel = routeTunnels.tunnelAt(startAlong)
        val measuredSpeed = recentSpeedMps()
        val userSpeed =
            when {
                measuredSpeed != null -> measuredSpeed
                carriedSpeedMps != null -> carriedSpeedMps!!
                currentTunnel != null -> routeTunnels.speedAt(startAlong) ?: fallbackSpeed(route) ?: 0.0
                else -> 0.0
            }
        if (userSpeed < MIN_MOVING_SPEED_MPS) return null
        carriedSpeedMps = userSpeed

        val quietSec = quiet.toDouble(DurationUnit.SECONDS)
        val prevQuietSec = (quietSec - dt).coerceAtLeast(0.0)
        val maxOutsideSec = MAX_OUTSIDE_GAP_ELAPSED.toDouble(DurationUnit.SECONDS)
        val outsideDt = (minOf(quietSec, maxOutsideSec) - prevQuietSec).coerceAtLeast(0.0)

        val nextAlong: Double
        val nowTunnelEstimated: Boolean
        val nowWaitingAtTunnelEnd: Boolean
        val nowEstimatingOutside: Boolean

        if (currentTunnel != null) {
            val limit = minOf(currentTunnel.endAlong, maxNonArrivedAlong)
            val advanced = advanceAlongRoute(route, startAlong, dt, userSpeed, routeTunnels, limit)
            val hitEnd = advanced >= limit - 0.5
            nextAlong = if (hitEnd) limit else advanced
            nowTunnelEstimated = !hitEnd
            nowWaitingAtTunnelEnd = hitEnd
            nowEstimatingOutside = false
        } else {
            val nextTunnel = routeTunnels.nextTunnelAhead(startAlong)
            val approachDist = minOf(PRE_TUNNEL_MAX_METERS, maxOf(PRE_TUNNEL_MIN_METERS, userSpeed * PRE_TUNNEL_MAX_SECONDS))
            if (nextTunnel != null && (nextTunnel.startAlong - startAlong) <= approachDist && outsideDt > 0.0) {
                val portalTarget = minOf(nextTunnel.startAlong, maxNonArrivedAlong)
                val afterApproach = advanceAlongRoute(route, startAlong, outsideDt, userSpeed, routeTunnels, portalTarget)
                if (afterApproach >= nextTunnel.startAlong - 0.25 && nextTunnel.startAlong <= maxNonArrivedAlong) {
                    val timeToPortal = timeToReachAlong(route, startAlong, nextTunnel.startAlong, userSpeed, routeTunnels)
                    val remDt = (dt - timeToPortal).coerceAtLeast(0.0)
                    val tunnelLimit = minOf(nextTunnel.endAlong, maxNonArrivedAlong)
                    val insideAdvanced = advanceAlongRoute(route, nextTunnel.startAlong, remDt, userSpeed, routeTunnels, tunnelLimit)
                    val hitEnd = insideAdvanced >= tunnelLimit - 0.5
                    nextAlong = if (hitEnd) tunnelLimit else insideAdvanced
                    nowTunnelEstimated = !hitEnd
                    nowWaitingAtTunnelEnd = hitEnd
                    nowEstimatingOutside = false
                } else {
                    nextAlong = afterApproach
                    nowTunnelEstimated = false
                    nowWaitingAtTunnelEnd = false
                    nowEstimatingOutside = quietSec <= maxOutsideSec
                }
            } else {
                val limit = minOf(nextTunnel?.startAlong ?: maxNonArrivedAlong, maxNonArrivedAlong)
                nextAlong =
                    if (outsideDt > 0.0) {
                        advanceAlongRoute(route, startAlong, outsideDt, userSpeed, routeTunnels, limit)
                    } else {
                        startAlong.coerceAtMost(limit)
                    }
                nowTunnelEstimated = false
                nowWaitingAtTunnelEnd = false
                nowEstimatingOutside = outsideDt > 0.0 && quietSec <= maxOutsideSec
            }
        }

        estimatedAlong = nextAlong
        activeTunnelEstimated = nowTunnelEstimated
        activeWaitingAtTunnelEnd = nowWaitingAtTunnelEnd
        activeEstimatingOutside = nowEstimatingOutside

        return TunnelEstimateTick(
            point = pointAtAlong(route, nextAlong),
            progress = routeProgressAtAlong(route, nextAlong),
            tunnelEstimated = nowTunnelEstimated,
            waitingAtTunnelEnd = nowWaitingAtTunnelEnd,
            estimatingOutside = nowEstimatingOutside,
            signalQuietFor = quiet,
        )
    }

    private fun recordSpeedSample(
        along: Double,
        elapsed: Duration,
        measuredAt: Instant?,
    ) {
        val last = speedSamples.lastOrNull()
        if (last != null && along < last.along - 5.0) {
            speedSamples.clear()
            carriedSpeedMps = null
        }
        speedSamples += SpeedSample(along, elapsed, measuredAt)
        while (speedSamples.size > 2 && (elapsed - speedSamples.first().elapsed) > FALLBACK_SPEED_WINDOW) {
            speedSamples.removeAt(0)
        }
        recentSpeedMps()?.let { carriedSpeedMps = it }
    }

    private fun recentSpeedMps(): Double? {
        if (speedSamples.size < 2) return null
        val newest = speedSamples.last()
        var oldest = speedSamples.first()
        if (speedSamples.size > 2 && (newest.elapsed - oldest.elapsed) > SPEED_WINDOW) {
            oldest = speedSamples.firstOrNull { (newest.elapsed - it.elapsed) <= SPEED_WINDOW } ?: oldest
            if (oldest === newest) oldest = speedSamples[speedSamples.size - 2]
        }
        val dt =
            if (oldest.measuredAt != null && newest.measuredAt != null && newest.measuredAt > oldest.measuredAt) {
                (newest.measuredAt - oldest.measuredAt).toDouble(DurationUnit.SECONDS)
            } else {
                (newest.elapsed - oldest.elapsed).toDouble(DurationUnit.SECONDS)
            }
        if (dt <= 0.05) return null
        val dAlong = (newest.along - oldest.along).coerceAtLeast(0.0)
        return dAlong / dt
    }

    private fun fallbackSpeed(route: Route): Double? = if (route.seconds > 0.0 && route.meters > 0.0) route.meters / route.seconds else null
}
