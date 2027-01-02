package to.pubky.maps.place

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sqrt

private const val BOUNDARY_METERS_PER_DEG_LAT = 111_320.0
private const val BOUNDARY_MIN_COS_LAT = 0.05

/** A closed polygon ring encoded as interleaved `(lon, lat)` float coordinates. */
internal class BoundaryRing(
    val coords: FloatArray,
) {
    val count: Int get() = coords.size / 2

    fun contains(
        lon: Double,
        lat: Double,
    ): Boolean {
        var inside = false
        val n = count
        var j = n - 1
        for (i in 0 until n) {
            val xi = coords[2 * i].toDouble()
            val yi = coords[2 * i + 1].toDouble()
            val xj = coords[2 * j].toDouble()
            val yj = coords[2 * j + 1].toDouble()
            if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) {
                inside = !inside
            }
            j = i
        }
        return inside
    }

    fun distanceSqTo(
        lon: Double,
        lat: Double,
    ): Double {
        var best = Double.POSITIVE_INFINITY
        val n = count
        for (i in 0 until n) {
            val next = if (i + 1 < n) i + 1 else 0
            val ax = coords[2 * i].toDouble()
            val ay = coords[2 * i + 1].toDouble()
            val bx = coords[2 * next].toDouble()
            val by = coords[2 * next + 1].toDouble()
            val dx = bx - ax
            val dy = by - ay
            val len2 = dx * dx + dy * dy
            val d =
                if (len2 == 0.0) {
                    (lon - ax) * (lon - ax) + (lat - ay) * (lat - ay)
                } else {
                    val t = (((lon - ax) * dx + (lat - ay) * dy) / len2).coerceIn(0.0, 1.0)
                    val cx = ax + t * dx
                    val cy = ay + t * dy
                    (lon - cx) * (lon - cx) + (lat - cy) * (lat - cy)
                }
            if (d < best) best = d
        }
        return best
    }

    /** Shortest distance in meters from `(lon, lat)` to any segment of this ring. */
    fun distanceMetersTo(
        lon: Double,
        lat: Double,
    ): Double {
        val cosLat = cos(lat * PI / 180.0).coerceAtLeast(BOUNDARY_MIN_COS_LAT)
        val metersPerDegLon = BOUNDARY_METERS_PER_DEG_LAT * cosLat
        var bestSq = Double.POSITIVE_INFINITY
        val n = count
        for (i in 0 until n) {
            val next = if (i + 1 < n) i + 1 else 0
            val ax = (coords[2 * i].toDouble() - lon) * metersPerDegLon
            val ay = (coords[2 * i + 1].toDouble() - lat) * BOUNDARY_METERS_PER_DEG_LAT
            val bx = (coords[2 * next].toDouble() - lon) * metersPerDegLon
            val by = (coords[2 * next + 1].toDouble() - lat) * BOUNDARY_METERS_PER_DEG_LAT
            val dx = bx - ax
            val dy = by - ay
            val len2 = dx * dx + dy * dy
            val dSq =
                if (len2 == 0.0) {
                    ax * ax + ay * ay
                } else {
                    val t = ((-ax * dx - ay * dy) / len2).coerceIn(0.0, 1.0)
                    val cx = ax + t * dx
                    val cy = ay + t * dy
                    cx * cx + cy * cy
                }
            if (dSq < bestSq) bestSq = dSq
        }
        return sqrt(bestSq)
    }

    /** Appends parameter values `t in [0, 1]` where segment `(ax, ay)-(bx, by)` crosses an edge of this ring. */
    fun collectCrossings(
        ax: Double,
        ay: Double,
        bx: Double,
        by: Double,
        out: MutableList<Double>,
    ) {
        val n = count
        if (n < 2) return
        val abx = bx - ax
        val aby = by - ay
        for (i in 0 until n) {
            val next = if (i + 1 < n) i + 1 else 0
            val cx = coords[2 * i].toDouble()
            val cy = coords[2 * i + 1].toDouble()
            val dx = coords[2 * next].toDouble()
            val dy = coords[2 * next + 1].toDouble()
            if (maxOf(ax, bx) < minOf(cx, dx) || minOf(ax, bx) > maxOf(cx, dx)) continue
            if (maxOf(ay, by) < minOf(cy, dy) || minOf(ay, by) > maxOf(cy, dy)) continue
            val cdx = dx - cx
            val cdy = dy - cy
            val denom = abx * cdy - aby * cdx
            if (kotlin.math.abs(denom) <= 1e-12) continue
            val acx = cx - ax
            val acy = cy - ay
            val t = (acx * cdy - acy * cdx) / denom
            val u = (acx * aby - acy * abx) / denom
            if (t in -1e-9..(1.0 + 1e-9) && u in -1e-9..(1.0 + 1e-9)) {
                out += t.coerceIn(0.0, 1.0)
            }
        }
    }
}

/** Tolerance squared (~1e-8 deg ≈ 1 mm) so points lying directly on a ring edge do not count as strictly interior. */
private const val BOUNDARY_ON_EDGE_DEG_SQ = 1e-16

/** A bounding-boxed outer ring with optional interior holes. */
internal class BoundaryPolygon(
    val west: Float,
    val south: Float,
    val east: Float,
    val north: Float,
    val outer: BoundaryRing,
    val holes: List<BoundaryRing>,
) {
    fun mayContain(
        lon: Double,
        lat: Double,
        pad: Double = 0.0,
    ): Boolean = lon in (west - pad)..(east + pad) && lat in (south - pad)..(north + pad)

    fun contains(
        lon: Double,
        lat: Double,
    ): Boolean {
        if (!mayContain(lon, lat)) return false
        if (!outer.contains(lon, lat)) return false
        return holes.none { it.contains(lon, lat) }
    }

    /** True when `(lon, lat)` lies inside this polygon or strictly closer than [radiusMeters] to its boundary. */
    fun isWithinMeters(
        lon: Double,
        lat: Double,
        radiusMeters: Double,
    ): Boolean {
        val cosLat = cos(lat * PI / 180.0).coerceAtLeast(BOUNDARY_MIN_COS_LAT)
        val padLat = radiusMeters / BOUNDARY_METERS_PER_DEG_LAT
        val padLon = radiusMeters / (BOUNDARY_METERS_PER_DEG_LAT * cosLat)
        if (lon !in (west - padLon)..(east + padLon) || lat !in (south - padLat)..(north + padLat)) return false
        if (contains(lon, lat)) return true
        if (outer.distanceMetersTo(lon, lat) < radiusMeters) return true
        return holes.any { it.distanceMetersTo(lon, lat) < radiusMeters }
    }

    /** True when `(lon, lat)` lies strictly inside this polygon and not on its outer or hole edges. */
    fun strictlyContains(
        lon: Double,
        lat: Double,
    ): Boolean {
        if (!contains(lon, lat)) return false
        if (outer.distanceSqTo(lon, lat) <= BOUNDARY_ON_EDGE_DEG_SQ) return false
        return holes.none { it.distanceSqTo(lon, lat) <= BOUNDARY_ON_EDGE_DEG_SQ }
    }

    /**
     * Returns `(tEnter, tExit)` within `0.0..1.0` for the span where segment `(ax, ay)-(bx, by)`
     * lies strictly inside this polygon, or null when it never enters the interior.
     */
    fun segmentOverlapRange(
        ax: Double,
        ay: Double,
        bx: Double,
        by: Double,
    ): Pair<Double, Double>? {
        val minX = minOf(ax, bx)
        val maxX = maxOf(ax, bx)
        val minY = minOf(ay, by)
        val maxY = maxOf(ay, by)
        if (maxX < west || minX > east || maxY < south || minY > north) return null
        val ts = ArrayList<Double>(8)
        ts += 0.0
        ts += 1.0
        outer.collectCrossings(ax, ay, bx, by, ts)
        for (hole in holes) {
            hole.collectCrossings(ax, ay, bx, by, ts)
        }
        ts.sort()
        val dx = bx - ax
        val dy = by - ay
        var enterT = Double.POSITIVE_INFINITY
        var exitT = Double.NEGATIVE_INFINITY
        for (i in 0 until ts.size - 1) {
            val t0 = ts[i]
            val t1 = ts[i + 1]
            if (t1 - t0 <= 1e-9) continue
            val mid = (t0 + t1) * 0.5
            if (strictlyContains(ax + mid * dx, ay + mid * dy)) {
                if (t0 < enterT) enterT = t0
                if (t1 > exitT) exitT = t1
            }
        }
        return if (enterT <= exitT) enterT to exitT else null
    }

    /** True when the segment `(ax, ay)-(bx, by)` has a positive-length stretch strictly inside this polygon. */
    fun crossesSegment(
        ax: Double,
        ay: Double,
        bx: Double,
        by: Double,
    ): Boolean = segmentOverlapRange(ax, ay, bx, by) != null
}

/** Coastal fallback radius (~33 km) when simplified shorelines place a coastal spot slightly offshore. */
private const val COASTAL_TOLERANCE_DEG_SQ = 0.3 * 0.3
private const val COASTAL_BBOX_PAD_DEG = 0.35

/**
 * Finds the first item in [items] containing `(lon, lat)`, falling back to the nearest outer ring
 * within ~33 km so coastal cities are not dropped over water while open ocean stays null.
 */
internal inline fun <T> findContainingOrNearest(
    items: List<T>,
    lon: Double,
    lat: Double,
    polygonsOf: (T) -> List<BoundaryPolygon>,
): T? {
    items.firstOrNull { item -> polygonsOf(item).any { it.contains(lon, lat) } }?.let { return it }
    var best: T? = null
    var bestDist = COASTAL_TOLERANCE_DEG_SQ
    for (item in items) {
        for (poly in polygonsOf(item)) {
            if (!poly.mayContain(lon, lat, pad = COASTAL_BBOX_PAD_DEG)) continue
            val d = poly.outer.distanceSqTo(lon, lat)
            if (d < bestDist) {
                bestDist = d
                best = item
            }
        }
    }
    return best
}

/** Parses `"lon,lat;lon,lat;..."` into a [BoundaryRing], or null if malformed or fewer than 3 vertices. */
internal fun parseBoundaryRing(encoded: String): BoundaryRing? {
    if (encoded.isEmpty()) return null
    val pairs = encoded.split(';')
    if (pairs.size < 3) return null
    val coords = FloatArray(pairs.size * 2)
    var i = 0
    for (pair in pairs) {
        val comma = pair.indexOf(',')
        if (comma <= 0) return null
        val lon = pair.substring(0, comma).toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
        val lat = pair.substring(comma + 1).toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
        coords[i++] = lon
        coords[i++] = lat
    }
    return BoundaryRing(coords)
}

/** Parses `"west,south,east,north"` bounds; returns null when invalid. */
internal fun parseBoundaryBounds(encoded: String): FloatArray? {
    val parts = encoded.split(',')
    if (parts.size != 4) return null
    val w = parts[0].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
    val s = parts[1].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
    val e = parts[2].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
    val n = parts[3].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
    if (w > e || s > n) return null
    return floatArrayOf(w, s, e, n)
}
