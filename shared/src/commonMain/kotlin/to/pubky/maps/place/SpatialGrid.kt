package to.pubky.maps.place

import to.pubky.maps.links.GeoPoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor

internal const val SPATIAL_EARTH_RADIUS_METERS = 6_371_008.8
internal const val SPATIAL_METERS_PER_DEG_LAT = SPATIAL_EARTH_RADIUS_METERS * PI / 180.0
internal const val DEFAULT_SPATIAL_GRID_STEP_DEG = 0.02

/** Expanded bounding box and inclusive grid cell coordinates for a spatial grid query. */
internal data class SpatialCellRange(
    val minLatCell: Int,
    val maxLatCell: Int,
    val minLonCell: Int,
    val maxLonCell: Int,
    val south: Double,
    val north: Double,
    val west: Double,
    val east: Double,
)

internal fun spatialCellCoord(
    deg: Double,
    stepDeg: Double = DEFAULT_SPATIAL_GRID_STEP_DEG,
): Int = floor(deg / stepDeg).toInt()

internal fun spatialCellKey(
    latCell: Int,
    lonCell: Int,
): Long = (latCell.toLong() shl 32) or (lonCell.toLong() and 0xFFFF_FFFFL)

internal fun spatialExpandBox(
    point: GeoPoint,
    radiusMeters: Double,
): GeoBox {
    val dLat = radiusMeters / SPATIAL_METERS_PER_DEG_LAT
    val maxLatAbs = (abs(point.lat) + dLat).coerceAtMost(85.0)
    val cosLat = cos(maxLatAbs * PI / 180.0).coerceAtLeast(0.1)
    val dLon = radiusMeters / (SPATIAL_METERS_PER_DEG_LAT * cosLat)
    return GeoBox(
        west = (point.lon - dLon).coerceAtLeast(-180.0),
        south = (point.lat - dLat).coerceAtLeast(-90.0),
        east = (point.lon + dLon).coerceAtMost(180.0),
        north = (point.lat + dLat).coerceAtMost(90.0),
    )
}

internal fun spatialCellRangeForBox(
    box: GeoBox,
    marginMeters: Double = 0.0,
    stepDeg: Double = DEFAULT_SPATIAL_GRID_STEP_DEG,
): SpatialCellRange {
    val dLat = marginMeters / SPATIAL_METERS_PER_DEG_LAT
    val maxLatAbs = (maxOf(abs(box.south), abs(box.north)) + dLat).coerceAtMost(85.0)
    val cosLat = cos(maxLatAbs * PI / 180.0).coerceAtLeast(0.1)
    val dLon = marginMeters / (SPATIAL_METERS_PER_DEG_LAT * cosLat)
    val south = (box.south - dLat).coerceAtLeast(-90.0)
    val north = (box.north + dLat).coerceAtMost(90.0)
    val west = (box.west - dLon).coerceAtLeast(-180.0)
    val east = (box.east + dLon).coerceAtMost(180.0)
    return SpatialCellRange(
        minLatCell = spatialCellCoord(south, stepDeg),
        maxLatCell = spatialCellCoord(north, stepDeg),
        minLonCell = spatialCellCoord(west, stepDeg),
        maxLonCell = spatialCellCoord(east, stepDeg),
        south = south,
        north = north,
        west = west,
        east = east,
    )
}

internal fun spatialCellRangeForDegrees(
    box: GeoBox,
    padDeg: Double = 0.0,
    stepDeg: Double = DEFAULT_SPATIAL_GRID_STEP_DEG,
): SpatialCellRange {
    val south = (box.south - padDeg).coerceAtLeast(-90.0)
    val north = (box.north + padDeg).coerceAtMost(90.0)
    val west = (box.west - padDeg).coerceAtLeast(-180.0)
    val east = (box.east + padDeg).coerceAtMost(180.0)
    return SpatialCellRange(
        minLatCell = spatialCellCoord(south, stepDeg),
        maxLatCell = spatialCellCoord(north, stepDeg),
        minLonCell = spatialCellCoord(west, stepDeg),
        maxLonCell = spatialCellCoord(east, stepDeg),
        south = south,
        north = north,
        west = west,
        east = east,
    )
}

/** Selects greedy 1-to-1 `(candidate, official)` pairs from [sortedPairs]. */
internal inline fun <P, O> selectGreedyOneToOne(
    sortedPairs: List<P>,
    candCount: Int,
    candIndexOf: (P) -> Int,
    officialKeyOf: (P) -> O,
    onMatch: (P) -> Unit,
) {
    val matchedCand = BooleanArray(candCount)
    val matchedOfficial = HashSet<O>(sortedPairs.size)
    for (pair in sortedPairs) {
        val ci = candIndexOf(pair)
        val ok = officialKeyOf(pair)
        if (matchedCand[ci] || ok in matchedOfficial) continue
        matchedCand[ci] = true
        matchedOfficial.add(ok)
        onMatch(pair)
    }
}
