package to.pubky.maps.map

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private const val BADGE_CIRCLE = "M12 1a11 11 0 1 0 0 22a11 11 0 1 0 0-22z"
private const val DEFAULT_GLYPH_SCALE = 0.62f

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
