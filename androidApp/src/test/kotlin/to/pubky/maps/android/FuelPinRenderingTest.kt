package to.pubky.maps.android

import android.graphics.Bitmap
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.map.SearchPinPillPainter
import to.pubky.maps.map.cappedSearchPinFontScale
import to.pubky.maps.map.searchPinPillMaxTextWidthDp
import to.pubky.maps.map.searchPinPillSize
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.PubkyMapsTheme

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FuelPinRenderingTest {
    @get:Rule
    val compose = createComposeRule()

    private fun renderBitmap(
        measurer: TextMeasurer,
        label: String,
        fillColor: Color,
        foregroundColor: Color,
        borderColor: Color,
        fontScale: Float,
        selected: Boolean = false,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    ): Bitmap {
        val density = Density(density = 2f, fontScale = fontScale)
        val scale = cappedSearchPinFontScale(fontScale)
        val baseFont = if (selected) 14f else 12f
        val style =
            with(density) {
                TextStyle(
                    color = foregroundColor,
                    fontSize = (baseFont * scale).dp.toSp(),
                    fontWeight = FontWeight.Bold,
                    textDirection = TextDirection.Ltr,
                )
            }
        val maxTextWidthPx = with(density) { searchPinPillMaxTextWidthDp(scale, selected).roundToPx().coerceAtLeast(1) }
        val layout =
            measurer.measure(
                text = label,
                style = style,
                overflow = TextOverflow.Clip,
                softWrap = false,
                maxLines = 1,
                constraints = Constraints(maxWidth = maxTextWidthPx),
                density = density,
                layoutDirection = layoutDirection,
            )
        val textWidthDp = with(density) { layout.size.width.toDp() }
        val textHeightDp = with(density) { layout.size.height.toDp() }
        val sizeDp = searchPinPillSize(textWidthDp, textHeightDp, scale, selected)
        val widthPx = with(density) { sizeDp.width.toPx() }.toInt().coerceAtLeast(1)
        val heightPx = with(density) { sizeDp.height.toPx() }.toInt().coerceAtLeast(1)
        val painter =
            SearchPinPillPainter(
                textLayout = layout,
                iconPainter = ColorPainter(foregroundColor),
                iconTint = foregroundColor,
                fillColor = fillColor,
                borderColor = borderColor,
                selected = selected,
                scale = scale,
                layoutDirection = layoutDirection,
            )
        val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap.asImageBitmap())
        CanvasDrawScope().draw(density, layoutDirection, canvas, Size(widthPx.toFloat(), heightPx.toFloat())) {
            with(painter) { draw(size) }
        }
        return bitmap
    }

    private fun Bitmap.pixels(): Set<Int> {
        val out = IntArray(width * height)
        getPixels(out, 0, width, 0, 0, width, height)
        return out.toHashSet()
    }

    @Test
    fun rendersLightDarkCheapestAndSelectedFuelPricePillsWithCappedFontScale() {
        lateinit var measurer: TextMeasurer
        lateinit var lightScheme: ColorScheme
        lateinit var darkScheme: ColorScheme
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) { lightScheme = MaterialTheme.colorScheme }
            PubkyMapsTheme(darkTheme = true) { darkScheme = MaterialTheme.colorScheme }
            CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 1f)) {
                measurer = rememberTextMeasurer()
            }
        }
        compose.waitForIdle()

        val normal =
            renderBitmap(
                measurer,
                "€1.679",
                fillColor = Color.White,
                foregroundColor = MapColors.TransitBadgeDarkText,
                borderColor = MapColors.Pin,
                fontScale = 1.0f,
            )
        val scaled =
            renderBitmap(
                measurer,
                "€1.679",
                fillColor = Color.White,
                foregroundColor = MapColors.TransitBadgeDarkText,
                borderColor = MapColors.Pin,
                fontScale = 1.3f,
            )
        val doubleScaled =
            renderBitmap(
                measurer,
                "€1.679",
                fillColor = Color.White,
                foregroundColor = MapColors.TransitBadgeDarkText,
                borderColor = MapColors.Pin,
                fontScale = 2.0f,
            )

        assertTrue(scaled.width > normal.width)
        assertTrue(scaled.height > normal.height)
        assertEquals(scaled.width, doubleScaled.width)
        assertEquals(scaled.height, doubleScaled.height)

        val cheapestLight =
            renderBitmap(
                measurer,
                "€1.629",
                fillColor = lightScheme.primary,
                foregroundColor = lightScheme.onPrimary,
                borderColor = Color.White,
                fontScale = 1.0f,
            )
        val cheapestLightPixels = cheapestLight.pixels()
        assertTrue("Cheapest light primary fill missing", lightScheme.primary.toArgb() in cheapestLightPixels)
        assertTrue("Cheapest light foreground missing", lightScheme.onPrimary.toArgb() in cheapestLightPixels)

        val cheapestDarkRtl =
            renderBitmap(
                measurer,
                "€1.629",
                fillColor = darkScheme.primary,
                foregroundColor = darkScheme.onPrimary,
                borderColor = Color.White,
                fontScale = 1.0f,
                layoutDirection = LayoutDirection.Rtl,
            )
        val cheapestDarkPixels = cheapestDarkRtl.pixels()
        assertTrue("Cheapest dark primary fill missing", darkScheme.primary.toArgb() in cheapestDarkPixels)
        assertTrue("Cheapest dark foreground missing", darkScheme.onPrimary.toArgb() in cheapestDarkPixels)

        val selected =
            renderBitmap(
                measurer,
                "€1.749",
                fillColor = MapColors.Pin,
                foregroundColor = Color.White,
                borderColor = Color.White,
                fontScale = 1.0f,
                selected = true,
            )
        assertTrue(selected.height > normal.height)
        assertTrue("Selected pin fill missing", MapColors.Pin.toArgb() in selected.pixels())

        val hostile =
            renderBitmap(
                measurer,
                "€1.679/${"X".repeat(500)}\nsecond line\nthird line",
                fillColor = Color.White,
                foregroundColor = MapColors.TransitBadgeDarkText,
                borderColor = MapColors.Pin,
                fontScale = 1.0f,
            )
        assertTrue("Oversized pill width exceeded cap: ${hostile.width}", hostile.width <= 140 * 2)
        assertTrue("Oversized pill height exceeded cap: ${hostile.height}", hostile.height <= 44 * 2)
    }
}
