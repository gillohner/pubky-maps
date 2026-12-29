package to.pubky.maps.routes

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.MAX_ROUTE_POLYLINE_POINTS
import to.pubky.maps.routing.PolylinePointBudget
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot

/**
 * 5-decimal Google Encoded Polyline encoding, decoding and Douglas-Peucker simplification for
 * `maps` `route` posts (`route.line`), matching `core/maps-specs/src/polyline.rs`.
 */
object Polyline5 {
    private const val SCALE = 100_000.0
    private const val MIN_LAT_E5 = -9_000_000L
    private const val MAX_LAT_E5 = 9_000_000L
    private const val MIN_LON_E5 = -18_000_000L
    private const val MAX_LON_E5 = 18_000_000L

    /** Encodes [points] (>= 2 finite coordinates) into a 5-decimal polyline string. */
    fun encode(points: List<GeoPoint>): String {
        require(points.size >= 2) { "Route line must have at least 2 points" }
        val out = StringBuilder(points.size * 6)
        var prevLat = 0L
        var prevLon = 0L
        for (p in points) {
            val latE5 = scaleCoord(p.lat, 90.0)
            val lonE5 = scaleCoord(p.lon, 180.0)
            encodeSignedDelta(latE5 - prevLat, out)
            encodeSignedDelta(lonE5 - prevLon, out)
            prevLat = latE5
            prevLon = lonE5
        }
        return out.toString()
    }

    /**
     * Decodes a 5-decimal encoded polyline [line] into `(lat, lon)` points, or returns null when
     * malformed or longer than [maxPoints] (the same limit as every route line the app reads).
     */
    fun decodeOrNull(
        line: String,
        maxPoints: Int = MAX_ROUTE_POLYLINE_POINTS,
    ): List<GeoPoint>? {
        if (line.isEmpty()) return null
        val budget = PolylinePointBudget(maxPoints)
        var index = 0
        var lat = 0L
        var lon = 0L
        val points = ArrayList<GeoPoint>()
        while (index < line.length) {
            try {
                budget.consumePoint()
            } catch (_: IllegalArgumentException) {
                return null
            }
            val dLat = decodeDelta(line, index) ?: return null
            index = dLat.nextIndex
            if (index >= line.length) return null
            val dLon = decodeDelta(line, index) ?: return null
            index = dLon.nextIndex
            lat += dLat.value
            lon += dLon.value
            if (lat !in MIN_LAT_E5..MAX_LAT_E5 || lon !in MIN_LON_E5..MAX_LON_E5) return null
            points += GeoPoint(lat / SCALE, lon / SCALE)
        }
        return points.takeIf { it.size >= 2 }
    }

    private fun scaleCoord(
        value: Double,
        maxDegrees: Double,
    ): Long {
        require(value.isFinite() && value >= -maxDegrees && value <= maxDegrees) {
            "Route polyline coordinate out of range"
        }
        val scaled = floor(value * SCALE + 0.5).toLong()
        val bound = (maxDegrees * SCALE).toLong()
        return scaled.coerceIn(-bound, bound)
    }

    private fun encodeSignedDelta(
        delta: Long,
        out: StringBuilder,
    ) {
        var v = if (delta < 0L) (delta shl 1).inv() else (delta shl 1)
        while (v >= 0x20L) {
            out.append(((0x20L or (v and 0x1fL)) + 63L).toInt().toChar())
            v = v ushr 5
        }
        out.append((v + 63L).toInt().toChar())
    }

    private data class DecodedDelta(
        val value: Long,
        val nextIndex: Int,
    )

    private fun decodeDelta(
        line: String,
        startIndex: Int,
    ): DecodedDelta? {
        var index = startIndex
        var result = 0L
        var shift = 0
        while (true) {
            if (index >= line.length) return null
            val code = line[index++].code
            if (code !in 63..126) return null
            if (shift >= 60) return null
            val chunk = (code - 63).toLong()
            result = result or ((chunk and 0x1fL) shl shift)
            shift += 5
            if (chunk < 0x20L) break
        }
        val delta = if ((result and 1L) != 0L) (result ushr 1).inv() else (result ushr 1)
        return DecodedDelta(delta, index)
    }
}

/**
 * Simplifies [points] using Douglas-Peucker until [fits] accepts the candidate (for example,
 * ensuring the serialized `route` content stays within the 200,000-character spec cap), always
 * preserving the start and end points.
 */
fun simplifyRoutePoints(
    points: List<GeoPoint>,
    fits: (List<GeoPoint>) -> Boolean,
): List<GeoPoint> {
    val clean = deduplicateAdjacent(points)
    if (clean.size <= 2 || fits(clean)) return clean
    var toleranceMeters = 1.0
    var best = clean
    repeat(24) {
        val candidate = douglasPeucker(best, toleranceMeters)
        best = candidate
        if (candidate.size <= 2 || fits(candidate)) return candidate
        toleranceMeters *= 2.0
    }
    return listOf(clean.first(), clean.last())
}

private fun deduplicateAdjacent(points: List<GeoPoint>): List<GeoPoint> {
    val valid = points.filter { it.lat.isFinite() && it.lon.isFinite() && it.lat in -90.0..90.0 && it.lon in -180.0..180.0 }
    if (valid.size <= 2) return valid
    val out = ArrayList<GeoPoint>(valid.size)
    out += valid.first()
    for (i in 1 until valid.lastIndex) {
        val prev = out.last()
        val cur = valid[i]
        if (cur.lat != prev.lat || cur.lon != prev.lon) out += cur
    }
    val last = valid.last()
    if (out.size == 1 || last.lat != out.last().lat || last.lon != out.last().lon) {
        out += last
    }
    if (out.size == 1) out += last
    return out
}

private fun douglasPeucker(
    points: List<GeoPoint>,
    toleranceMeters: Double,
): List<GeoPoint> {
    if (points.size <= 2) return points
    val keep = BooleanArray(points.size)
    keep[0] = true
    keep[points.lastIndex] = true
    val stack = ArrayDeque<Pair<Int, Int>>()
    stack.addLast(0 to points.lastIndex)
    while (stack.isNotEmpty()) {
        val (start, end) = stack.removeLast()
        if (end - start <= 1) continue
        var maxDist = -1.0
        var maxIdx = -1
        val a = points[start]
        val b = points[end]
        for (i in (start + 1) until end) {
            val d = perpendicularMeters(points[i], a, b)
            if (d > maxDist) {
                maxDist = d
                maxIdx = i
            }
        }
        if (maxDist > toleranceMeters && maxIdx > 0) {
            keep[maxIdx] = true
            stack.addLast(start to maxIdx)
            stack.addLast(maxIdx to end)
        }
    }
    val out = ArrayList<GeoPoint>(points.size)
    for (i in points.indices) {
        if (keep[i]) out += points[i]
    }
    return out
}

private const val METERS_PER_DEG_LAT = 111_194.9266

private fun perpendicularMeters(
    p: GeoPoint,
    a: GeoPoint,
    b: GeoPoint,
): Double {
    val refLatRad = ((a.lat + b.lat) * 0.5) * (PI / 180.0)
    val cosLat = cos(refLatRad).coerceAtLeast(1e-6)
    val ax = a.lon * METERS_PER_DEG_LAT * cosLat
    val ay = a.lat * METERS_PER_DEG_LAT
    val bx = b.lon * METERS_PER_DEG_LAT * cosLat
    val by = b.lat * METERS_PER_DEG_LAT
    val px = p.lon * METERS_PER_DEG_LAT * cosLat
    val py = p.lat * METERS_PER_DEG_LAT
    val dx = bx - ax
    val dy = by - ay
    val lenSq = dx * dx + dy * dy
    if (lenSq <= 0.0) return hypot(px - ax, py - ay)
    val t = (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0.0, 1.0)
    return hypot(px - (ax + t * dx), py - (ay + t * dy))
}
