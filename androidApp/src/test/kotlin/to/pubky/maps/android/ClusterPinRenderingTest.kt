package to.pubky.maps.android

import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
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
import to.pubky.maps.map.ClusterLayerKind
import to.pubky.maps.map.ClusterPinPainter
import to.pubky.maps.map.cappedClusterFontScale
import to.pubky.maps.map.clusterPillSize

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClusterPinRenderingTest {
    @get:Rule
    val compose = createComposeRule()

    private fun renderBitmap(
        measurer: TextMeasurer,
        kind: ClusterLayerKind,
        label: String,
        fontScale: Float,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    ): Bitmap {
        val density = Density(density = 2f, fontScale = fontScale)
        val scale = cappedClusterFontScale(fontScale)
        val style =
            with(density) {
                TextStyle(
                    color = kind.foregroundColor,
                    fontSize = (12f * scale).dp.toSp(),
                    fontWeight = FontWeight.Bold,
                    textDirection = TextDirection.Ltr,
                )
            }
        val layout = measurer.measure(label, style, density = density, layoutDirection = layoutDirection)
        val textWidthDp = with(density) { layout.size.width.toDp() }
        val sizeDp = clusterPillSize(textWidthDp, scale)
        val widthPx = with(density) { sizeDp.width.toPx() }.toInt().coerceAtLeast(1)
        val heightPx = with(density) { sizeDp.height.toPx() }.toInt().coerceAtLeast(1)
        val painter =
            ClusterPinPainter(
                textLayout = layout,
                glyph = kind.glyph,
                fillColor = kind.fillColor,
                foregroundColor = kind.foregroundColor,
                borderColor = kind.borderColor,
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
    fun rendersPubkyAndBitcoinClusterBitmapsWithExpectedPaletteAndCappedScale() {
        lateinit var measurer: TextMeasurer
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 1f)) {
                measurer = rememberTextMeasurer()
            }
        }
        compose.waitForIdle()

        val pubkyNormal = renderBitmap(measurer, ClusterLayerKind.PubkyPlaces, "14", fontScale = 1.0f)
        val pubkyScaled = renderBitmap(measurer, ClusterLayerKind.PubkyPlaces, "99+", fontScale = 1.3f)
        val pubkyDouble = renderBitmap(measurer, ClusterLayerKind.PubkyPlaces, "99+", fontScale = 2.0f)

        assertTrue(pubkyScaled.width > pubkyNormal.width)
        assertTrue(pubkyScaled.height > pubkyNormal.height)
        assertEquals(pubkyScaled.width, pubkyDouble.width)
        assertEquals(pubkyScaled.height, pubkyDouble.height)

        val pubkyColors = pubkyNormal.pixels()
        assertTrue("Pubky fill color missing", ClusterLayerKind.PubkyPlaces.fillColor.toArgb() in pubkyColors)
        assertTrue("Pubky foreground color missing", ClusterLayerKind.PubkyPlaces.foregroundColor.toArgb() in pubkyColors)

        val btcRtl = renderBitmap(measurer, ClusterLayerKind.Bitcoin, "8", fontScale = 1.0f, layoutDirection = LayoutDirection.Rtl)
        val btcColors = btcRtl.pixels()
        assertTrue("Bitcoin fill color missing", ClusterLayerKind.Bitcoin.fillColor.toArgb() in btcColors)
        assertTrue("Bitcoin foreground color missing", ClusterLayerKind.Bitcoin.foregroundColor.toArgb() in btcColors)
    }
}
