package to.pubky.maps.tracks

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.distanceMeters

/** Distance removed from both the start and end of a route/track when privacy-trimming a GPX share. */
const val GPX_SHARE_TRIM_METERS = 200.0

/** True when trimming [trimMeters] from both ends of [lines] leaves at least one segment of 2+ points. */
fun canTrimGpxEnds(
    lines: List<List<GeoPoint>>,
    trimMeters: Double = GPX_SHARE_TRIM_METERS,
): Boolean = trimLineEnds(lines, trimMeters).any { it.size >= 2 }

/**
 * Cuts [trimMeters] from the beginning and [trimMeters] from the end of [lines], interpolating
 * the exact cut points along crossing segments and dropping segments that end up shorter than 2
 * points. Returns empty when the track is too short to leave a line.
 */
fun trimLineEnds(
    lines: List<List<GeoPoint>>,
    trimMeters: Double = GPX_SHARE_TRIM_METERS,
): List<List<GeoPoint>> {
    val nonEmpty = lines.filter { it.size >= 2 }
    if (nonEmpty.isEmpty()) return emptyList()
    if (trimMeters <= 0.0) return nonEmpty
    val afterStart = trimStart(nonEmpty, trimMeters)
    if (afterStart.isEmpty()) return emptyList()
    return trimStart(afterStart.reversed().map { it.reversed() }, trimMeters)
        .reversed()
        .map { it.reversed() }
        .filter { it.size >= 2 }
}

private fun trimStart(
    lines: List<List<GeoPoint>>,
    trimMeters: Double,
): List<List<GeoPoint>> {
    var remaining = trimMeters
    val result = mutableListOf<List<GeoPoint>>()
    var done = false
    for (segment in lines) {
        if (done) {
            result += segment
            continue
        }
        val kept = trimSegmentStart(segment, remaining)
        if (kept.leftover <= 0.0 && kept.points.size >= 2) {
            result += kept.points
            done = true
        } else {
            remaining = kept.leftover
        }
    }
    return result
}

private data class StartTrim(
    val points: List<GeoPoint>,
    val leftover: Double,
)

private fun trimSegmentStart(
    segment: List<GeoPoint>,
    trimMeters: Double,
): StartTrim {
    var remaining = trimMeters
    for (i in 1 until segment.size) {
        val a = segment[i - 1]
        val b = segment[i]
        val step = distanceMeters(a, b)
        if (step <= 0.0) continue
        if (remaining < step) {
            val fraction = (remaining / step).coerceIn(0.0, 1.0)
            val cut = interpolatePoint(a, b, fraction)
            val tail = segment.subList(i, segment.size)
            val out = if (distanceMeters(cut, b) > 0.01) listOf(cut) + tail else tail
            return StartTrim(out, leftover = 0.0)
        }
        remaining -= step
    }
    return StartTrim(emptyList(), leftover = remaining)
}

private fun interpolatePoint(
    a: GeoPoint,
    b: GeoPoint,
    fraction: Double,
): GeoPoint = GeoPoint(lat = a.lat + (b.lat - a.lat) * fraction, lon = a.lon + (b.lon - a.lon) * fraction)

/** Filters [waypoints] to drop any within [trimMeters] of the original [start] or [end] points. */
fun filterWaypointsOutsideTrimmedEnds(
    waypoints: List<GpxWaypoint>,
    start: GeoPoint?,
    end: GeoPoint?,
    trimMeters: Double = GPX_SHARE_TRIM_METERS,
): List<GpxWaypoint> =
    waypoints.filter { wp ->
        val nearStart = start != null && distanceMeters(wp.point, start) < trimMeters
        val nearEnd = end != null && distanceMeters(wp.point, end) < trimMeters
        !nearStart && !nearEnd
    }

/**
 * Prepares [rawGpx] for sharing. When [trimEnds] is false, returns [rawGpx] unchanged (keeping
 * all timestamps, heights, extensions and waypoints). When [trimEnds] is true, trims the first and
 * last 200 m of the line and removes waypoints within 200 m of the original endpoints; returns null
 * instead of falling back to untrimmed coordinates if the track is unreadable or too short.
 */
fun trimGpxForShare(
    rawGpx: String,
    title: String,
    trimEnds: Boolean,
    trimMeters: Double = GPX_SHARE_TRIM_METERS,
): String? {
    if (!trimEnds) return rawGpx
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
    return GpxWriter.multiSegmentTrack(
        name = parsed.name ?: title,
        lines = trimmedLines,
        copyright = null,
        waypoints = keptWaypoints,
    )
}

/** Coordinates and waypoints of a planned route ready to serialize to GPX. */
data class TrimmedPlannedRoute(
    val points: List<GeoPoint>,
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
    if (!trimEnds) return TrimmedPlannedRoute(points, waypoints)
    val trimmed = trimLineEnds(listOf(points), trimMeters).firstOrNull() ?: return null
    val keptWaypoints = filterWaypointsOutsideTrimmedEnds(waypoints, points.first(), points.last(), trimMeters)
    return TrimmedPlannedRoute(trimmed, keptWaypoints)
}
