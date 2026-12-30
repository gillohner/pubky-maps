package to.pubky.maps.search

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteProgress
import to.pubky.maps.routing.cumulativeMeters
import kotlin.time.Instant

/** The clock hour an overnight search along the route looks ahead to: where the driver is at 20:00. */
internal const val OVERNIGHT_EVENING_HOUR = 20

/**
 * Half the length of route searched around the point reached at [OVERNIGHT_EVENING_HOUR]: 15 km
 * before and after it, the same 30 km of road the corridor ahead of the driver covers.
 */
internal const val EVENING_WINDOW_HALF_METERS = CORRIDOR_LOOKAHEAD_METERS / 2

/** Step size when walking along the remaining route time to cross `hour:00` across time zones. */
private const val EVENING_STEP_SECONDS = 300.0

/** Binary-search refinements inside one [EVENING_STEP_SECONDS] interval (~0.02 ms). */
private const val EVENING_REFINE_STEPS = 24

/**
 * The stretch of a route around where the driver is at [hour]:00 at the current pace: [targetAlong]
 * metres from the route's start, searched from [startAlong] to [endAlong] (metres from the start), and
 * [aheadMeters] from the driver to [targetAlong]. Rows found there show their distance from the driver.
 */
data class EveningWindow(
    val hour: Int,
    val targetAlong: Double,
    val startAlong: Double,
    val endAlong: Double,
    val aheadMeters: Double,
) {
    /** "20:00", the clock time of [hour]. */
    val clock: String
        get() = "${hour.toString().padStart(2, '0')}:00"

    /** "Near 20:00", the chip that moves the search there. */
    val label: String
        get() = "Near $clock"
}

/**
 * Seconds from the route's start at each of its points: the routing server's time of each step,
 * spread over the step's length, so a motorway stretch goes by faster than a town; the route's whole
 * time spread over its length when the steps carry no time.
 */
internal fun routeElapsedSeconds(
    route: Route,
    along: DoubleArray = cumulativeMeters(route.points),
): DoubleArray {
    val out = DoubleArray(along.size)
    if (along.isEmpty()) return out
    val total = along.last()
    val steps = route.steps.filter { it.shapeIndex in along.indices }.sortedBy { it.shapeIndex }
    if (steps.isEmpty() || steps.sumOf { it.seconds } <= 0.0) {
        for (i in along.indices) out[i] = if (total > 0.0) route.seconds * along[i] / total else 0.0
        return out
    }
    var elapsed = 0.0
    for ((index, step) in steps.withIndex()) {
        val from = step.shapeIndex
        val to = steps.getOrNull(index + 1)?.shapeIndex ?: along.lastIndex
        val length = along[to] - along[from]
        for (i in from..to) {
            out[i] = elapsed + if (length > 0.0) step.seconds * (along[i] - along[from]) / length else 0.0
        }
        elapsed += step.seconds
    }
    for (i in 0 until steps.first().shapeIndex) out[i] = 0.0
    return out
}

/** The value of [ys] at [x] on the line through ([xs], [ys]), both ascending; clamped at the ends. */
private fun interpolate(
    xs: DoubleArray,
    ys: DoubleArray,
    x: Double,
): Double {
    if (xs.isEmpty()) return 0.0
    if (x <= xs.first()) return ys.first()
    if (x >= xs.last()) return ys.last()
    var i = 0
    while (i < xs.size - 2 && xs[i + 1] < x) i++
    val span = xs[i + 1] - xs[i]
    val t = if (span <= 0.0) 0.0 else (x - xs[i]) / span
    return ys[i] + t * (ys[i + 1] - ys[i])
}

/**
 * Where on [route] the driver, [driverAlong] metres from its start with [secondsLeft] to go (the
 * arrival guidance shows), is at the next [hour]:00, told by the clock where they will be then (the
 * zone of [zoneAt] at the place reached; a route into another zone is told by that zone's clock).
 * Null when the route ends before then, when that point is within [EVENING_WINDOW_HALF_METERS] of
 * the driver (the corridor ahead already covers it), or when the route has no length or time.
 */
internal fun eveningWindow(
    route: Route,
    driverAlong: Double,
    secondsLeft: Double,
    now: Instant,
    zoneAt: (GeoPoint?) -> TimeZone,
    hour: Int = OVERNIGHT_EVENING_HOUR,
): EveningWindow? {
    val points = route.points
    if (points.size < 2 || !secondsLeft.isFinite() || secondsLeft <= 0.0 || hour !in 0..23) return null
    val along = cumulativeMeters(points)
    val total = along.last()
    if (total <= 0.0 || driverAlong >= total) return null
    val elapsed = routeElapsedSeconds(route, along)
    val driverElapsed = interpolate(along, elapsed, driverAlong)
    val remainingOnRoute = elapsed.last() - driverElapsed
    if (remainingOnRoute <= 0.0) return null
    // The route's own times scaled to the time left that guidance shows, so the two agree.
    val scale = remainingOnRoute / secondsLeft

    fun alongAfter(seconds: Double): Double = interpolate(elapsed, along, driverElapsed + seconds * scale)

    fun localAt(seconds: Double): LocalDateTime {
        val instant = Instant.fromEpochMilliseconds(now.toEpochMilliseconds() + (seconds * 1000.0).toLong())
        return instant.toLocalDateTime(zoneAt(pointAtDistance(points, along, alongAfter(seconds))))
    }

    var t0 = 0.0
    var l0 = localAt(0.0)
    while (t0 < secondsLeft) {
        val t1 = minOf(t0 + EVENING_STEP_SECONDS, secondsLeft)
        val l1 = localAt(t1)
        if (l0.hour < hour && (l1.date > l0.date || (l1.date == l0.date && l1.hour >= hour))) {
            var lo = t0
            var hi = t1
            repeat(EVENING_REFINE_STEPS) {
                val mid = (lo + hi) * 0.5
                val lm = localAt(mid)
                if (lm.date > l0.date || (lm.date == l0.date && lm.hour >= hour)) {
                    hi = mid
                } else {
                    lo = mid
                }
            }
            if (hi >= secondsLeft) return null
            val target = alongAfter(hi)
            val ahead = target - driverAlong
            if (ahead <= EVENING_WINDOW_HALF_METERS) return null
            return EveningWindow(
                hour = hour,
                targetAlong = target,
                startAlong = target - EVENING_WINDOW_HALF_METERS,
                endAlong = minOf(target + EVENING_WINDOW_HALF_METERS, total),
                aheadMeters = ahead,
            )
        }
        t0 = t1
        l0 = l1
    }
    return null
}

/**
 * Where on [route] a planned trip starting now reaches [hour]:00, or null when the route ends
 * before then or [hour]:00 lies within [EVENING_WINDOW_HALF_METERS] of the start.
 */
internal fun plannedEveningWindow(
    route: Route?,
    clock: PlaceClock,
    hour: Int = OVERNIGHT_EVENING_HOUR,
): EveningWindow? = route?.let { eveningWindow(it, 0.0, it.seconds, clock.now, clock::zoneAt, hour) }

/**
 * Resolves the [hour]:00 window for [route]: from [progress] while [guiding], or from the route
 * start (`0.0`, full `route.seconds`) while planning before Start.
 */
internal fun eveningWindowFor(
    route: Route?,
    progress: RouteProgress?,
    guiding: Boolean,
    clock: PlaceClock,
    hour: Int = OVERNIGHT_EVENING_HOUR,
): EveningWindow? {
    if (route == null) return null
    if (!guiding) return plannedEveningWindow(route, clock, hour)
    if (progress == null || progress.arrived) return null
    return eveningWindow(route, progress.along, progress.secondsLeft, clock.now, clock::zoneAt, hour)
}

/** The points of [route] from [window]'s start to its end, the line its corridor is searched around. */
internal fun eveningWindowPoints(
    route: Route,
    window: EveningWindow,
): List<GeoPoint> = slicePolyline(route.points, cumulativeMeters(route.points), window.startAlong, window.endAlong)
