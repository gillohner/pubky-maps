package to.pubky.maps.tracks

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.distanceMeters

/** Distance removed from both the start and end of a route/track when privacy-trimming a GPX share. */
const val GPX_SHARE_TRIM_METERS = 200.0

private const val CIRCLE_BISECT_ITERATIONS = 44
private const val TERNARY_SEARCH_ITERATIONS = 32
private const val MIN_POINT_STEP_METERS = 0.01

/** True when trimming [trimMeters] from both ends of [lines] leaves at least one segment of 2+ points. */
fun canTrimGpxEnds(
    lines: List<List<GeoPoint>>,
    trimMeters: Double = GPX_SHARE_TRIM_METERS,
): Boolean = trimLineEnds(lines, trimMeters).any { it.size >= 2 }

/**
 * Cuts [trimMeters] from the beginning and [trimMeters] from the end of [lines] until the track is
 * both [trimMeters] along and more than [trimMeters] away as the crow flies from the original start
 * and end, and omits any remaining parts of the line passing back inside either circle as gaps
 * between segments. Returns empty when nothing survives outside the trimmed ends.
 */
fun trimLineEnds(
    lines: List<List<GeoPoint>>,
    trimMeters: Double = GPX_SHARE_TRIM_METERS,
): List<List<GeoPoint>> {
    val nonEmpty = lines.filter { it.size >= 2 }
    if (nonEmpty.isEmpty()) return emptyList()
    if (trimMeters <= 0.0) return nonEmpty
    val origStart = nonEmpty.first().first()
    val origEnd = nonEmpty.last().last()
    val cutoff = trimCutoffMeters(trimMeters)
    val afterStart = trimFromStart(nonEmpty, origStart, minAlong = trimMeters, minRadius = cutoff)
    if (afterStart.isEmpty()) return emptyList()
    val afterEnd =
        trimFromStart(
            afterStart.reversed().map { it.reversed() },
            origEnd,
            minAlong = trimMeters,
            minRadius = cutoff,
        ).reversed().map { it.reversed() }
    if (afterEnd.isEmpty()) return emptyList()
    return excludeCircle(excludeCircle(afterEnd, origStart, cutoff), origEnd, cutoff)
        .filter { seg -> seg.size >= 2 && segmentLength(seg) > MIN_POINT_STEP_METERS }
}

private fun trimFromStart(
    lines: List<List<GeoPoint>>,
    origin: GeoPoint,
    minAlong: Double,
    minRadius: Double,
): List<List<GeoPoint>> {
    var along = 0.0
    for (segIdx in lines.indices) {
        val segment = lines[segIdx]
        for (i in 1 until segment.size) {
            val a = segment[i - 1]
            val b = segment[i]
            val step = distanceMeters(a, b)
            if (step <= 0.0) continue
            if (along + step < minAlong) {
                along += step
                continue
            }
            val tAlong = if (along >= minAlong) 0.0 else ((minAlong - along) / step).coerceIn(0.0, 1.0)
            val pAlong = if (tAlong <= 0.0) a else interpolatePoint(a, b, tAlong)
            val dAlong = distanceMeters(pAlong, origin)
            val dEnd = distanceMeters(b, origin)
            val cutPoint =
                when {
                    dAlong > minRadius -> pAlong
                    dEnd > minRadius -> interpolatePoint(a, b, findExitT(a, b, origin, minRadius, tAlong, 1.0))
                    else -> null
                }
            if (cutPoint == null) {
                along += step
                continue
            }
            val tail = segment.subList(i, segment.size)
            val head = if (distanceMeters(cutPoint, b) > MIN_POINT_STEP_METERS) listOf(cutPoint) + tail else tail
            val rest = lines.subList(segIdx + 1, lines.size)
            return if (head.size >= 2 && segmentLength(head) > MIN_POINT_STEP_METERS) {
                listOf(head) + rest
            } else {
                rest
            }
        }
    }
    return emptyList()
}

private fun excludeCircle(
    lines: List<List<GeoPoint>>,
    center: GeoPoint,
    radius: Double,
): List<List<GeoPoint>> {
    val out = mutableListOf<List<GeoPoint>>()
    for (segment in lines) {
        if (segment.size < 2) continue
        var current = mutableListOf<GeoPoint>()

        fun flushCurrent() {
            if (current.size >= 2 && segmentLength(current) > MIN_POINT_STEP_METERS) {
                out += current
            }
            current = mutableListOf()
        }

        fun appendPoint(p: GeoPoint) {
            val prev = current.lastOrNull()
            if (prev == null || distanceMeters(prev, p) > MIN_POINT_STEP_METERS) {
                current += p
            }
        }

        for (i in 1 until segment.size) {
            val a = segment[i - 1]
            val b = segment[i]
            val dA = distanceMeters(a, center)
            val dB = distanceMeters(b, center)
            val tMin = findClosestT(a, b, center)
            val dMin = distanceMeters(interpolatePoint(a, b, tMin), center)
            when {
                dA > radius && dB > radius && dMin > radius -> {
                    appendPoint(a)
                    appendPoint(b)
                }

                dA <= radius && dB <= radius -> {
                    flushCurrent()
                }

                dA > radius && dB <= radius -> {
                    appendPoint(a)
                    val tEnter = findEntryT(a, b, center, radius, 0.0, tMin)
                    appendPoint(interpolatePoint(a, b, tEnter))
                    flushCurrent()
                }

                dA <= radius && dB > radius -> {
                    flushCurrent()
                    val tExit = findExitT(a, b, center, radius, tMin, 1.0)
                    appendPoint(interpolatePoint(a, b, tExit))
                    appendPoint(b)
                }

                else -> {
                    // Starts outside, passes inside (dMin <= radius), exits outside.
                    appendPoint(a)
                    val tEnter = findEntryT(a, b, center, radius, 0.0, tMin)
                    appendPoint(interpolatePoint(a, b, tEnter))
                    flushCurrent()
                    val tExit = findExitT(a, b, center, radius, tMin, 1.0)
                    appendPoint(interpolatePoint(a, b, tExit))
                    appendPoint(b)
                }
            }
        }
        flushCurrent()
    }
    return out
}

private fun findClosestT(
    a: GeoPoint,
    b: GeoPoint,
    center: GeoPoint,
): Double {
    var lo = 0.0
    var hi = 1.0
    repeat(TERNARY_SEARCH_ITERATIONS) {
        val m1 = lo + (hi - lo) / 3.0
        val m2 = hi - (hi - lo) / 3.0
        val d1 = distanceMeters(interpolatePoint(a, b, m1), center)
        val d2 = distanceMeters(interpolatePoint(a, b, m2), center)
        if (d1 < d2) hi = m2 else lo = m1
    }
    return (lo + hi) * 0.5
}

/** Finds the largest `t` in `[lo, hi]` (where `d(lo) > radius` and `d(hi) <= radius`) such that `d(t) > radius`. */
private fun findEntryT(
    a: GeoPoint,
    b: GeoPoint,
    center: GeoPoint,
    radius: Double,
    loStart: Double,
    hiStart: Double,
): Double {
    var lo = loStart
    var hi = hiStart
    repeat(CIRCLE_BISECT_ITERATIONS) {
        val mid = (lo + hi) * 0.5
        if (distanceMeters(interpolatePoint(a, b, mid), center) > radius) lo = mid else hi = mid
    }
    return lo
}

/** Finds the smallest `t` in `[lo, hi]` (where `d(lo) <= radius` and `d(hi) > radius`) such that `d(t) > radius`. */
private fun findExitT(
    a: GeoPoint,
    b: GeoPoint,
    center: GeoPoint,
    radius: Double,
    loStart: Double,
    hiStart: Double,
): Double {
    var lo = loStart
    var hi = hiStart
    repeat(CIRCLE_BISECT_ITERATIONS) {
        val mid = (lo + hi) * 0.5
        if (distanceMeters(interpolatePoint(a, b, mid), center) > radius) hi = mid else lo = mid
    }
    return hi
}

private fun segmentLength(segment: List<GeoPoint>): Double {
    var sum = 0.0
    for (i in 1 until segment.size) {
        sum += distanceMeters(segment[i - 1], segment[i])
    }
    return sum
}

private fun interpolatePoint(
    a: GeoPoint,
    b: GeoPoint,
    fraction: Double,
): GeoPoint = GeoPoint(lat = a.lat + (b.lat - a.lat) * fraction, lon = a.lon + (b.lon - a.lon) * fraction)

private fun trimCutoffMeters(trimMeters: Double): Double = trimMeters + minOf(0.15, trimMeters * 0.001)

/** Filters [waypoints] to drop any within [trimMeters] (plus rounding margin) of the original [start] or [end] points. */
fun filterWaypointsOutsideTrimmedEnds(
    waypoints: List<GpxWaypoint>,
    start: GeoPoint?,
    end: GeoPoint?,
    trimMeters: Double = GPX_SHARE_TRIM_METERS,
): List<GpxWaypoint> {
    if (trimMeters <= 0.0) return waypoints
    val cutoff = trimCutoffMeters(trimMeters)
    return waypoints.filter { wp ->
        val nearStart = start != null && distanceMeters(wp.point, start) <= cutoff
        val nearEnd = end != null && distanceMeters(wp.point, end) <= cutoff
        !nearStart && !nearEnd
    }
}

/**
 * Prepares [rawGpx] for sharing. When [trimEnds] is false, preserves [rawGpx] (keeping all
 * timestamps, heights, extensions and waypoints), writing [title] into the file's `<name>` only
 * when the GPX has none. When [trimEnds] is true, trims the first and last 200 m of the line (and
 * excludes points returning within 200 m of either endpoint) and removes waypoints within 200 m of
 * the original endpoints, writing [copyright] when provided, else the file's own (its data's credit
 * travels with every copy cut from it); returns null instead of falling back
 * to untrimmed coordinates if the track is unreadable or too short.
 */
fun trimGpxForShare(
    rawGpx: String,
    title: String,
    trimEnds: Boolean,
    trimMeters: Double = GPX_SHARE_TRIM_METERS,
    copyright: GpxCopyright? = null,
): String? {
    if (!trimEnds) return Gpx.insertTitleIfUnnamed(rawGpx, title)
    val parsed = Gpx.read(rawGpx) ?: return null
    val trimmedLines = trimLineEnds(parsed.lines, trimMeters)
    if (trimmedLines.isEmpty()) return null
    val origStart = parsed.lines.firstOrNull()?.firstOrNull()
    val origEnd = parsed.lines.lastOrNull()?.lastOrNull()
    val waypoints =
        parsed.waypoints.map {
            GpxWaypoint(name = it.name ?: "Waypoint", point = it.point, description = it.description, link = it.osm?.url)
        }
    val keptWaypoints = filterWaypointsOutsideTrimmedEnds(waypoints, origStart, origEnd, trimMeters)
    // The name the user sees wins: a renamed track's old name (it may be "Home to Work") stays out.
    return GpxWriter.multiSegmentTrack(
        name = title.ifBlank { "Track" },
        lines = trimmedLines,
        copyright = copyright ?: parsed.copyright,
        waypoints = keptWaypoints,
    )
}

/** Coordinates (as one or more segments) and waypoints of a planned route ready to serialize to GPX. */
data class TrimmedPlannedRoute(
    val lines: List<List<GeoPoint>>,
    val waypoints: List<GpxWaypoint>,
)

/**
 * Trims a planned route's [points] and [waypoints] by 200 m on both ends when [trimEnds] is true;
 * returns null instead of falling back to untrimmed points when the line is too short.
 */
fun trimPlannedRouteForShare(
    points: List<GeoPoint>,
    waypoints: List<GpxWaypoint>,
    trimEnds: Boolean,
    trimMeters: Double = GPX_SHARE_TRIM_METERS,
): TrimmedPlannedRoute? {
    if (points.size < 2) return null
    if (!trimEnds) return TrimmedPlannedRoute(listOf(points), waypoints)
    val trimmed = trimLineEnds(listOf(points), trimMeters)
    if (trimmed.isEmpty()) return null
    val keptWaypoints = filterWaypointsOutsideTrimmedEnds(waypoints, points.first(), points.last(), trimMeters)
    return TrimmedPlannedRoute(trimmed, keptWaypoints)
}
