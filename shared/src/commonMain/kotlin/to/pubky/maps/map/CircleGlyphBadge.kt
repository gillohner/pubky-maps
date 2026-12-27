package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.expressions.ast.Expression
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.value.BooleanValue
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.sources.GeoJsonSource
import org.maplibre.spatialk.geojson.Feature

private const val BADGE_CIRCLE = "M12 1a11 11 0 1 0 0 22a11 11 0 1 0 0-22z"
private const val DEFAULT_GLYPH_SCALE = 0.62f
private val LayerDotRadius = 4.dp
private val LayerDotStrokeWidth = 1.5.dp
private val LayerDotHitPadding = 8.dp

/**
 * Draws a small coloured map dot (with a crisp white rim and 8 dp hit padding) for zoom ranges
 * before full 20 dp glyph badges kick in. Without a [filter] the layer has none: MapLibre refuses
 * `const(true)`, and the whole map turns blank.
 */
@Composable
internal fun PlaceDotLayer(
    id: String,
    source: GeoJsonSource,
    minZoom: Float = 0f,
    maxZoom: Float,
    filter: Expression<BooleanValue>? = null,
    color: Color,
    onClick: ClickEvent.(List<Feature<*, JsonObject?>>) -> ClickResult,
) {
    CircleLayer(
        id = id,
        source = source,
        minZoom = minZoom,
        maxZoom = maxZoom,
        filter = filter,
        radius = const(LayerDotRadius),
        color = const(color),
        strokeColor = const(Color.White),
        strokeWidth = const(LayerDotStrokeWidth),
        hitPadding = LayerDotHitPadding,
        onClick = onClick,
    )
}

/**
 * Builds a circular 20 dp map badge with a 2 px white rim and a Material Symbols 960-grid glyph in
 * the middle, shared by the map's Overpass-backed layers.
 */
internal fun circleGlyphBadge(
    name: String,
    fill: Color,
    glyphColor: Color,
    glyphPath: String,
    size: Dp = 20.dp,
    glyphScale: Float = DEFAULT_GLYPH_SCALE,
): ImageVector =
    ImageVector
        .Builder(name = name, defaultWidth = size, defaultHeight = size, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            PathParser().parsePathString(BADGE_CIRCLE).toNodes(),
            fill = SolidColor(fill),
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2f,
        ).addGroup(
            // Material Symbols glyphs sit on a 960 grid whose y runs from -960 to 0.
            scaleX = glyphScale * 24f / 960f,
            scaleY = glyphScale * 24f / 960f,
            translationX = 12f - 12f * glyphScale,
            translationY = 12f - 12f * glyphScale + 24f * glyphScale,
        ).addPath(PathParser().parsePathString(glyphPath).toNodes(), fill = SolidColor(glyphColor))
        .clearGroup()
        .build()
