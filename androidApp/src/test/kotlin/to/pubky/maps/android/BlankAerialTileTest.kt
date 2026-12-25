package to.pubky.maps.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.AerialBorderColor
import to.pubky.maps.offline.AerialTileFilter
import to.pubky.maps.offline.filterAerialTileBorder
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class BlankAerialTileTest {
    private fun encode(
        bitmap: Bitmap,
        format: Bitmap.CompressFormat = Bitmap.CompressFormat.JPEG,
        quality: Int = 90,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        bitmap.compress(format, quality, out)
        return out.toByteArray()
    }

    private fun resourceBytes(path: String): ByteArray = javaClass.classLoader!!.getResourceAsStream(path)!!.use { it.readBytes() }

    @Test
    fun solidWhiteAndPnoaVoidTilesReturnEmpty() {
        val white = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val voidTile = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(0x20, 0x1a, 0x26)) }
        try {
            assertEquals(AerialTileFilter.Empty, filterAerialTileBorder(encode(white), AerialBorderColor.White))
            assertEquals(AerialTileFilter.Empty, filterAerialTileBorder(encode(voidTile), AerialBorderColor.PnoaVoid))
            assertEquals(
                AerialTileFilter.Empty,
                filterAerialTileBorder(encode(voidTile, Bitmap.CompressFormat.PNG), AerialBorderColor.PnoaVoid),
            )
            // White filter leaves solid #201A26 intact and vice versa.
            assertEquals(AerialTileFilter.Keep, filterAerialTileBorder(encode(voidTile), AerialBorderColor.White))
            assertEquals(AerialTileFilter.Keep, filterAerialTileBorder(encode(white), AerialBorderColor.PnoaVoid))
        } finally {
            white.recycle()
            voidTile.recycle()
        }
    }

    @Test
    fun realIgnBaselBorderTileStripsWhiteBorderToTransparentPngAndMeasuresSpeed() {
        val raw = resourceBytes("aerial/ign-basel-z13-4268-2862.jpg")
        assertTrue("Expected real ~9.8 KB IGN Basel tile", raw.size in 9000..11000)

        // Warm up once, then measure per-tile time.
        val first = filterAerialTileBorder(raw, AerialBorderColor.White)
        assertTrue(first is AerialTileFilter.TransparentPng)

        val iterations = 10
        val startNs = System.nanoTime()
        var result: AerialTileFilter = AerialTileFilter.Keep
        repeat(iterations) {
            result = filterAerialTileBorder(raw, AerialBorderColor.White)
        }
        val avgMs = (System.nanoTime() - startNs) / iterations / 1_000_000.0
        assertTrue("Expected border filter to run quickly (was $avgMs ms)", avgMs < 200.0)

        val png = (result as AerialTileFilter.TransparentPng).bytes
        val decoded = BitmapFactory.decodeByteArray(png, 0, png.size)
        try {
            assertTrue(decoded.hasAlpha())
            assertEquals(256, decoded.width)
            assertEquals(256, decoded.height)
            // Bottom-right was solid white border in Basel -> transparent; top-left was French imagery -> opaque.
            assertEquals(0, Color.alpha(decoded.getPixel(255, 255)))
            assertEquals(255, Color.alpha(decoded.getPixel(0, 0)))

            var transparentCount = 0
            var opaqueCount = 0
            for (y in 0 until decoded.height) {
                for (x in 0 until decoded.width) {
                    when (Color.alpha(decoded.getPixel(x, y))) {
                        0 -> transparentCount++
                        255 -> opaqueCount++
                    }
                }
            }
            assertTrue("Expected large transparent border wedge (got $transparentCount)", transparentCount > 30_000)
            assertTrue("Expected opaque imagery part (got $opaqueCount)", opaqueCount > 20_000)
        } finally {
            decoded.recycle()
        }
    }

    @Test
    fun realSnowTileAndInteriorWhiteRoofsAreKeptIntact() {
        val realSnow = resourceBytes("aerial/swisstopo-snow-z15-17110-11583.jpg")
        assertEquals(AerialTileFilter.Keep, filterAerialTileBorder(realSnow, AerialBorderColor.White))

        // Synthetic snow & white-roof tile: interior bright white pixels surrounded by rock/forest.
        val interiorSnow =
            Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(40, 80, 50))
                for (y in 80..160) {
                    for (x in 80..160) {
                        setPixel(x, y, Color.WHITE)
                    }
                }
            }
        // Partly blank border tile that ALSO contains an interior white roof surrounded by dark trees.
        val borderPlusRoof =
            Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(35, 70, 45))
                for (y in 0 until 256) {
                    for (x in 192 until 256) {
                        setPixel(x, y, Color.WHITE)
                    }
                }
                for (y in 80..120) {
                    for (x in 40..80) {
                        setPixel(x, y, Color.WHITE)
                    }
                }
            }
        try {
            assertEquals(AerialTileFilter.Keep, filterAerialTileBorder(encode(interiorSnow), AerialBorderColor.White))

            val partial =
                filterAerialTileBorder(
                    encode(borderPlusRoof, Bitmap.CompressFormat.PNG),
                    AerialBorderColor.White,
                ) as AerialTileFilter.TransparentPng
            val decoded = BitmapFactory.decodeByteArray(partial.bytes, 0, partial.bytes.size)
            try {
                // Edge-connected white border is stripped; interior white roof and green forest stay opaque.
                assertEquals(0, Color.alpha(decoded.getPixel(240, 128)))
                assertEquals(255, Color.alpha(decoded.getPixel(60, 100)))
                assertEquals(Color.WHITE, decoded.getPixel(60, 100))
                assertEquals(255, Color.alpha(decoded.getPixel(20, 20)))
            } finally {
                decoded.recycle()
            }
        } finally {
            interiorSnow.recycle()
            borderPlusRoof.recycle()
        }
    }

    @Test
    fun pnoaPartialBorderStripsOnlyPnoaVoidAndKeepsNormalTilesFast() {
        val lake = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(0x0a, 0x2d, 0x41)) }
        val pnoaPartial =
            Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(90, 105, 65))
                for (y in 0 until 100) {
                    for (x in 0 until 256) {
                        setPixel(x, y, Color.rgb(0x20, 0x1a, 0x26))
                    }
                }
                for (y in 160..190) {
                    for (x in 100..130) {
                        setPixel(x, y, Color.WHITE)
                    }
                }
            }
        try {
            val lakeStart = System.nanoTime()
            assertEquals(AerialTileFilter.Keep, filterAerialTileBorder(encode(lake), AerialBorderColor.White))
            val lakeMs = (System.nanoTime() - lakeStart) / 1_000_000.0
            assertTrue("Normal tile should stay fast (was $lakeMs ms)", lakeMs < 100.0)

            val partial =
                filterAerialTileBorder(
                    encode(pnoaPartial, Bitmap.CompressFormat.PNG),
                    AerialBorderColor.PnoaVoid,
                ) as AerialTileFilter.TransparentPng
            val decoded = BitmapFactory.decodeByteArray(partial.bytes, 0, partial.bytes.size)
            try {
                assertEquals(0, Color.alpha(decoded.getPixel(128, 20)))
                assertEquals(255, Color.alpha(decoded.getPixel(115, 175)))
                assertEquals(255, Color.alpha(decoded.getPixel(128, 220)))
            } finally {
                decoded.recycle()
            }
        } finally {
            lake.recycle()
            pnoaPartial.recycle()
        }
    }

    @Test
    fun realUsgsBuffaloZ12StripsSolidWhiteBorderAndZ13PngWithAlphaPassesUnchanged() {
        val z12 = resourceBytes("aerial/usgs-buffalo-z12-1149-1506.jpg")
        val filteredZ12 = filterAerialTileBorder(z12, AerialBorderColor.White) as AerialTileFilter.TransparentPng
        val decodedZ12 = BitmapFactory.decodeByteArray(filteredZ12.bytes, 0, filteredZ12.bytes.size)
        try {
            assertTrue(decodedZ12.hasAlpha())
            // Left/centre-left Canadian side was solid white border -> transparent; right Buffalo side stays opaque.
            assertEquals(0, Color.alpha(decodedZ12.getPixel(0, 255)))
            assertEquals(0, Color.alpha(decodedZ12.getPixel(128, 128)))
            assertEquals(255, Color.alpha(decodedZ12.getPixel(255, 255)))

            var transparentCount = 0
            var opaqueCount = 0
            for (y in 0 until decodedZ12.height) {
                for (x in 0 until decodedZ12.width) {
                    when (Color.alpha(decodedZ12.getPixel(x, y))) {
                        0 -> transparentCount++
                        255 -> opaqueCount++
                    }
                }
            }
            assertTrue("Expected large transparent border wedge on Buffalo z12 (got $transparentCount)", transparentCount > 35_000)
            assertTrue("Expected opaque Buffalo imagery part (got $opaqueCount)", opaqueCount > 10_000)
        } finally {
            decodedZ12.recycle()
        }

        // Real USGS z13 PNG with alpha border passes through unchanged without re-encoding.
        val z13 = resourceBytes("aerial/usgs-buffalo-z13-2299-3013.png")
        assertEquals(AerialTileFilter.Keep, filterAerialTileBorder(z13, AerialBorderColor.White))

        // Synthetic PNG whose edge contains semi-transparent/transparent white (alpha < 255) also stays Keep.
        val alphaWhite =
            Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(40, 80, 50))
                for (y in 0 until 256) {
                    for (x in 0 until 128) {
                        setPixel(x, y, Color.argb(252, 255, 255, 255))
                    }
                }
            }
        try {
            assertEquals(
                AerialTileFilter.Keep,
                filterAerialTileBorder(encode(alphaWhite, Bitmap.CompressFormat.PNG), AerialBorderColor.White),
            )
        } finally {
            alphaWhite.recycle()
        }
    }

    @Test
    fun emptyPayloadReturnsKeep() {
        assertEquals(AerialTileFilter.Keep, filterAerialTileBorder(ByteArray(0), AerialBorderColor.White))
    }
}
