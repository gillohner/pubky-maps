package to.pubky.maps.tracks

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.formatDistance
import kotlin.math.roundToInt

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

/** The height of the chart's line at [fraction] of its width: its [heights] are drawn evenly from edge to edge. */
internal fun heightAt(
    heights: List<Double>,
    fraction: Double,
): Double {
    if (heights.size == 1) return heights[0]
    val x = fraction * heights.lastIndex
    val before = x.toInt().coerceAtMost(heights.lastIndex - 1)
    val t = x - before
    return heights[before] + (heights[before + 1] - heights[before]) * t
}

/** What the chart names at its mark: how far along the track it is and how high ("3.2 km · 612 m"). */
internal fun markLabel(
    along: Double,
    height: Double,
): String = "${formatDistance(along).replace(' ', '\u00A0')} · ${height.roundToInt()}\u00A0m"

/** What TalkBack says of the mark: "At 1.2 km, 523 m". */
internal fun markSpoken(
    along: Double,
    height: Double,
): String = "At ${formatDistance(along)}, ${height.roundToInt()} m"
