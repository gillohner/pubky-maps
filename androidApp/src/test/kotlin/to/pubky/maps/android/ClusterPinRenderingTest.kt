package to.pubky.maps.android

import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.map.BindClusterResolver
import to.pubky.maps.map.ClusterLayerKind
import to.pubky.maps.map.ClusterPinPainter
import to.pubky.maps.map.cappedClusterFontScale
import to.pubky.maps.map.clusterPillSize
import to.pubky.maps.map.measureClusterCount
import to.pubky.maps.map.rememberClusterTextMeasurer
import to.pubky.maps.map.renderClusterBitmap
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext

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
                glyph = kind.createGlyphPath(),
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

    @Test
    fun renderClusterImageMeasuresOnMeasureDispatcherAndPaintsOnPaintDispatcher() =
        runBlocking {
            lateinit var measurer: TextMeasurer
            compose.setContent {
                CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 1f)) {
                    measurer = rememberTextMeasurer()
                }
            }
            compose.waitForIdle()

            val measureExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "cluster-measure") }
            val paintExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "cluster-paint") }
            val measureDelegate = measureExecutor.asCoroutineDispatcher()
            val paintDelegate = paintExecutor.asCoroutineDispatcher()
            var measureDispatches = 0
            var paintDispatches = 0
            var measureThreadName: String? = null
            var paintThreadName: String? = null
            val countingMeasure =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        measureDispatches++
                        measureDelegate.dispatch(context) {
                            measureThreadName = Thread.currentThread().name
                            block.run()
                        }
                    }
                }
            val countingPaint =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        paintDispatches++
                        paintDelegate.dispatch(context) {
                            paintThreadName = Thread.currentThread().name
                            block.run()
                        }
                    }
                }

            val bitmap: ImageBitmap
            try {
                bitmap =
                    renderClusterBitmap(
                        kind = ClusterLayerKind.PubkyPlaces,
                        fontScaleKey = 100,
                        densityKey = 200,
                        density = Density(density = 2f, fontScale = 1f),
                        layoutDirection = LayoutDirection.Ltr,
                        textMeasurer = measurer,
                        countLabel = "14",
                        measureDispatcher = countingMeasure,
                        paintDispatcher = countingPaint,
                    )
            } finally {
                measureExecutor.shutdownNow()
                paintExecutor.shutdownNow()
            }

            assertEquals(1, measureDispatches)
            assertEquals(1, paintDispatches)
            assertEquals("cluster-measure", measureThreadName)
            assertEquals("cluster-paint", paintThreadName)
            assertNotEquals(measureThreadName, paintThreadName)
            val androidBitmap = bitmap.asAndroidBitmap()
            val colors = androidBitmap.pixels()
            assertTrue(ClusterLayerKind.PubkyPlaces.fillColor.toArgb() in colors)
            assertTrue(ClusterLayerKind.PubkyPlaces.foregroundColor.toArgb() in colors)
        }

    @Test
    fun bindClusterResolverClearsOnlyWhenStillOwned() {
        val resolverA = Any()
        val resolverB = Any()
        var current: Any? = null
        var setCalls = 0
        var active by mutableStateOf(true)
        var tick by mutableStateOf(0)

        compose.setContent {
            if (active) {
                @Suppress("UNUSED_VARIABLE")
                val readTick = tick
                BindClusterResolver(
                    ownerKey = "map",
                    resolver = resolverA,
                    getCurrent = { current },
                    setCurrent = {
                        setCalls++
                        current = it
                    },
                )
            }
        }
        compose.waitForIdle()
        assertSame(resolverA, current)
        assertEquals(1, setCalls)

        // Unrelated recomposition must not re-assign the resolver.
        tick++
        compose.waitForIdle()
        assertEquals(1, setCalls)

        // Replacing externally with resolverB must not be wiped when resolverA disposes.
        current = resolverB
        active = false
        compose.waitForIdle()
        assertSame(resolverB, current)

        // Disposing while still ours clears it to null.
        active = true
        compose.waitForIdle()
        assertSame(resolverA, current)
        active = false
        compose.waitForIdle()
        assertNull(current)
    }

    @Test
    fun createGlyphPathReturnsFreshPathPerDrawing() {
        for (kind in ClusterLayerKind.entries) {
            assertNotSame(kind.createGlyphPath(), kind.createGlyphPath())
        }
    }

    @Test
    fun clusterCountMeasurementsDoNotShareParagraphAcrossColorsOrCache() {
        lateinit var cachedMeasurer: TextMeasurer
        lateinit var clusterMeasurer: TextMeasurer
        val density = Density(density = 2f, fontScale = 1f)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides density) {
                cachedMeasurer = rememberTextMeasurer()
                clusterMeasurer = rememberClusterTextMeasurer()
            }
        }
        compose.waitForIdle()

        val pubkyStyle =
            with(density) {
                TextStyle(
                    color = ClusterLayerKind.PubkyPlaces.foregroundColor,
                    fontSize = 12f.dp.toSp(),
                    fontWeight = FontWeight.Bold,
                    textDirection = TextDirection.Ltr,
                )
            }
        val bitcoinStyle = pubkyStyle.copy(color = ClusterLayerKind.Bitcoin.foregroundColor)

        val first = measureClusterCount(cachedMeasurer, "14", pubkyStyle, density, LayoutDirection.Ltr)
        val second = measureClusterCount(cachedMeasurer, "14", bitcoinStyle, density, LayoutDirection.Ltr)
        assertNotSame(first.multiParagraph, second.multiParagraph)

        val uncachedFirst = clusterMeasurer.measure("14", pubkyStyle, density = density, layoutDirection = LayoutDirection.Ltr)
        val uncachedSecond = clusterMeasurer.measure("14", bitcoinStyle, density = density, layoutDirection = LayoutDirection.Ltr)
        assertNotSame(uncachedFirst.multiParagraph, uncachedSecond.multiParagraph)
    }
}
