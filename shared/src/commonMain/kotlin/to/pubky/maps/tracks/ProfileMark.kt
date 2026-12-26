package to.pubky.maps.tracks

import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.elevationValueAndUnit
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.formatDistance

/**
 * The point at [fraction] of the way along [track] (0 its start, 1 its end; outside, the nearest end),
 * where its profile's chart was touched at that fraction of its width; null for a track without a
 * profile. The gaps between its lines do not count, as for its length. Between two points of a line
 * the mark goes straight from one to the other, as the line on the map does.
 */
fun profileMarkPoint(
    track: Track,
    fraction: Double,
): GeoPoint? {
    if (track.profile == null || track.lines.isEmpty() || track.length <= 0.0) return null
    return track.pointAlong(fraction.coerceIn(0.0, 1.0) * track.length)
}

/** Where along the chart's width step [index] of [count] is drawn: at the middle of its part of the track. */
internal fun profileStepAt(
    index: Int,
    count: Int,
): Double = (index + 0.5) / count

/**
 * The height of the chart's line at [fraction] of its width: each of its [heights] is drawn at
 * [profileStepAt], straight from one to the next, and level from the first to the left edge and from
 * the last to the right one.
 */
internal fun heightAt(
    heights: List<Double>,
    fraction: Double,
): Double {
    // How many steps from the first step's middle; a fraction before it or past the last is that end's.
    val x = fraction * heights.size - 0.5
    if (x <= 0.0) return heights[0]
    if (x >= heights.lastIndex) return heights.last()
    val before = x.toInt()
    val t = x - before
    return heights[before] + (heights[before + 1] - heights[before]) * t
}

/** What the chart names at its mark: how far along the track it is and how high ("3.2 km · 612 m"). */
internal fun markLabel(
    along: Double,
    height: Double,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String {
    val (h, heightUnit) = elevationValueAndUnit(height, unit)
    return "${formatDistance(along, unit).replace(' ', '\u00A0')} · $h\u00A0$heightUnit"
}

/** What TalkBack says of the mark: "At 1.2 km, 523 m". */
internal fun markSpoken(
    along: Double,
    height: Double,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String {
    val (h, heightUnit) = elevationValueAndUnit(height, unit)
    return "At ${formatDistance(along, unit)}, $h $heightUnit"
}
