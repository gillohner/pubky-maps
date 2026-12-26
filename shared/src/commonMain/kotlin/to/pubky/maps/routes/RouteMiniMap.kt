package to.pubky.maps.routes

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.fitBoundingBox
import to.pubky.maps.map.longitudeAlongArc
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.isAppDark
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

/** Projected preview geometry in 0..1 normalized coordinates inside [RouteMiniMap]. */
internal data class ProjectedMiniMap(
    val lines: List<List<Pair<Float, Float>>>,
    val waypoints: List<Pair<Float, Float>>,
)

/**
 * Projects geographic [lines] and [waypoints] onto normalized 0..1 coordinates preserving local
 * aspect ratio (`cos(midLat)` longitude scaling). A degenerate single point centers at `(0.5, 0.5)`.
 */
internal fun projectMiniMap(
    lines: List<List<GeoPoint>>,
    waypoints: List<GeoPoint>,
): ProjectedMiniMap {
    val all =
        buildList {
            lines.forEach { addAll(it) }
            addAll(waypoints)
        }
    if (all.isEmpty()) return ProjectedMiniMap(emptyList(), emptyList())
    val bounds = fitBoundingBox(all) ?: return ProjectedMiniMap(emptyList(), emptyList())
    val minLat = bounds.south
    val maxLat = bounds.north
    val minLon = bounds.west
    val maxLon = bounds.east
    val midLat = (minLat + maxLat) / 2.0
    val cosLat = cos(midLat * PI / 180.0).coerceAtLeast(0.15)
    val spanX = (maxLon - minLon) * cosLat
    val spanY = maxLat - minLat
    val maxSpan = max(spanX, spanY)
    if (maxSpan < 1e-7) {
        val normLines = lines.map { seg -> seg.map { 0.5f to 0.5f } }
        val normWaypoints = waypoints.map { 0.5f to 0.5f }
        return ProjectedMiniMap(normLines, normWaypoints)
    }
    val xOffset = (1.0 - spanX / maxSpan) / 2.0
    val yOffset = (1.0 - spanY / maxSpan) / 2.0

    fun project(p: GeoPoint): Pair<Float, Float> {
        val lon = longitudeAlongArc(p.lon, minLon)
        val nx = ((lon - minLon) * cosLat / maxSpan + xOffset).toFloat().coerceIn(0f, 1f)
        val ny = ((maxLat - p.lat) / maxSpan + yOffset).toFloat().coerceIn(0f, 1f)
        return nx to ny
    }
    return ProjectedMiniMap(
        lines = lines.map { seg -> seg.map(::project) },
        waypoints = waypoints.map(::project),
    )
}

/**
 * Small offline map thumbnail showing a route or track's shape (with start/end markers or waypoint
 * dots) without making network requests.
 */
@Composable
fun RouteMiniMap(
    previewLines: List<List<GeoPoint>>,
    previewWaypoints: List<GeoPoint>,
    kind: SavedRouteKind,
    modifier: Modifier = Modifier,
) {
    val lineColor =
        when (kind) {
            SavedRouteKind.Planned -> MapColors.Route
            SavedRouteKind.Track -> if (isAppDark) MapColors.TrackProfileDark else MapColors.Track
        }
    val casingColor =
        when (kind) {
            SavedRouteKind.Planned -> MapColors.RouteCasing.copy(alpha = 0.3f)
            SavedRouteKind.Track -> MapColors.TrackCasing.copy(alpha = 0.3f)
        }
    val gridColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
    val startRing = MaterialTheme.colorScheme.surfaceContainerLowest
    val projected = projectMiniMap(previewLines, previewWaypoints)

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.clearAndSetSemantics {},
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            // Subtle map grid lines so the thumbnail immediately reads as a small map.
            val gridStep = min(w, h) / 3f
            if (gridStep > 0f) {
                for (i in 1..2) {
                    val x = w * i / 3f
                    val y = h * i / 3f
                    drawLine(gridColor, Offset(x, 0f), Offset(x, h), strokeWidth = 1.dp.toPx())
                    drawLine(gridColor, Offset(0f, y), Offset(w, y), strokeWidth = 1.dp.toPx())
                }
            }
            val pad = min(w, h) * 0.18f
            val innerW = (w - 2f * pad).coerceAtLeast(1f)
            val innerH = (h - 2f * pad).coerceAtLeast(1f)

            fun toPx(pt: Pair<Float, Float>) = Offset(pad + pt.first * innerW, pad + pt.second * innerH)

            val strokePx = 2.5.dp.toPx()
            val casingPx = 4.dp.toPx()
            for (seg in projected.lines) {
                if (seg.size < 2) continue
                val path =
                    Path().apply {
                        val first = toPx(seg.first())
                        moveTo(first.x, first.y)
                        for (i in 1 until seg.size) {
                            val pt = toPx(seg[i])
                            lineTo(pt.x, pt.y)
                        }
                    }
                drawPath(path, casingColor, style = Stroke(width = casingPx, cap = StrokeCap.Round, join = StrokeJoin.Round))
                drawPath(path, lineColor, style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }

            val firstLinePoint =
                projected.lines
                    .firstOrNull()
                    ?.firstOrNull()
                    ?.let(::toPx)
            val lastLinePoint =
                projected.lines
                    .lastOrNull()
                    ?.lastOrNull()
                    ?.let(::toPx)
            if (firstLinePoint != null && lastLinePoint != null) {
                // Start: hollow white-centered ring; end: filled destination marker.
                drawCircle(lineColor, radius = 3.5.dp.toPx(), center = firstLinePoint)
                drawCircle(startRing, radius = 1.8.dp.toPx(), center = firstLinePoint)
                drawCircle(startRing, radius = 4.dp.toPx(), center = lastLinePoint)
                drawCircle(lineColor, radius = 2.8.dp.toPx(), center = lastLinePoint)
            } else {
                for (wp in projected.waypoints) {
                    val c = toPx(wp)
                    drawCircle(startRing, radius = 3.5.dp.toPx(), center = c)
                    drawCircle(lineColor, radius = 2.4.dp.toPx(), center = c)
                }
            }
        }
    }
}
