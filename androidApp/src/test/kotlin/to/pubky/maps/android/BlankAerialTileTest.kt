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
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.Deflater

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
                // Edge-connected white border and its 2 px ringing fringe are stripped; interior white
                // roof and green forest beyond the 2 px fringe stay opaque.
                assertEquals(0, Color.alpha(decoded.getPixel(240, 128)))
                assertEquals(0, Color.alpha(decoded.getPixel(191, 128)))
                assertEquals(0, Color.alpha(decoded.getPixel(190, 128)))
                assertEquals(255, Color.alpha(decoded.getPixel(189, 128)))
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
    fun liveIgnBaselZ16BorderTilesClearTwoPxRingingFringeAndKeepNonBorderTiles() {
        // Non-border French/Rhine tile at z16 stays Keep (no border cleared, real roofs untouched).
        val clean = resourceBytes("aerial/ign-34147-22897.jpg")
        assertEquals(AerialTileFilter.Keep, filterAerialTileBorder(clean, AerialBorderColor.White))

        val borderTiles =
            listOf(
                "aerial/ign-34147-22899.jpg",
                "aerial/ign-34148-22899.jpg",
                "aerial/ign-34149-22897.jpg",
                "aerial/ign-34149-22898.jpg",
                "aerial/ign-34149-22899.jpg",
            )
        for (path in borderTiles) {
            val raw = resourceBytes(path)
            val src = BitmapFactory.decodeByteArray(raw, 0, raw.size)
            val filtered = filterAerialTileBorder(raw, AerialBorderColor.White) as AerialTileFilter.TransparentPng
            val decoded = BitmapFactory.decodeByteArray(filtered.bytes, 0, filtered.bytes.size)
            try {
                val w = src.width
                val h = src.height
                val baseMask = baseWhiteBorderMask(src)
                var clearedFringeBright = 0
                var opaqueCount = 0
                for (y in 0 until h) {
                    for (x in 0 until w) {
                        val idx = y * w + x
                        val alpha = Color.alpha(decoded.getPixel(x, y))
                        if (alpha == 255) opaqueCount++
                        if (!baseMask[idx] && withinTwoPx(baseMask, w, h, x, y)) {
                            assertEquals("2 px border fringe must be transparent at ($x,$y) in $path", 0, alpha)
                            val px = src.getPixel(x, y)
                            if (Color.red(px) >= 200 && Color.green(px) >= 200 && Color.blue(px) >= 200) {
                                clearedFringeBright++
                            }
                        }
                    }
                }
                assertTrue("Expected bright JPEG fringe cleared on $path (got $clearedFringeBright)", clearedFringeBright > 200)
                assertTrue("Expected opaque imagery remaining on $path (got $opaqueCount)", opaqueCount > 20_000)
            } finally {
                src.recycle()
                decoded.recycle()
            }
        }
    }

    private fun baseWhiteBorderMask(bitmap: Bitmap): BooleanArray {
        val w = bitmap.width
        val h = bitmap.height
        val total = w * h
        val pixels = IntArray(total)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val visited = BooleanArray(total)
        val queue = IntArray(total)
        var head = 0
        var tail = 0

        fun isWhite(px: Int) = Color.red(px) >= 250 && Color.green(px) >= 250 && Color.blue(px) >= 250

        fun enqueue(idx: Int) {
            if (!visited[idx] && isWhite(pixels[idx])) {
                visited[idx] = true
                queue[tail++] = idx
            }
        }
        for (x in 0 until w) {
            enqueue(x)
            if (h > 1) enqueue((h - 1) * w + x)
        }
        for (y in 1 until h - 1) {
            enqueue(y * w)
            if (w > 1) enqueue(y * w + (w - 1))
        }
        while (head < tail) {
            val idx = queue[head++]
            val x = idx % w
            val y = idx / w
            if (x > 0) enqueue(idx - 1)
            if (x + 1 < w) enqueue(idx + 1)
            if (y > 0) enqueue(idx - w)
            if (y + 1 < h) enqueue(idx + w)
        }
        return visited
    }

    private fun withinTwoPx(
        mask: BooleanArray,
        w: Int,
        h: Int,
        x: Int,
        y: Int,
    ): Boolean {
        for (dy in -2..2) {
            val ny = y + dy
            if (ny !in 0 until h) continue
            for (dx in -2..2) {
                val nx = x + dx
                if (nx in 0 until w && mask[ny * w + nx]) return true
            }
        }
        return false
    }

    @Test
    fun emptyPayloadReturnsKeep() {
        assertEquals(AerialTileFilter.Keep, filterAerialTileBorder(ByteArray(0), AerialBorderColor.White))
    }

    @Test
    fun oversizedAndInvalidTilePayloadsReturnKeepWithoutDecodingHugeBitmaps() {
        val atLimit = solidWhitePng(2048, 2048)
        assertEquals(AerialTileFilter.Empty, filterAerialTileBorder(atLimit, AerialBorderColor.White))

        val justOverLimit = solidWhitePng(2049, 2048)
        assertBounds(justOverLimit, 2049, 2048)
        assertEquals(AerialTileFilter.Keep, filterAerialTileBorder(justOverLimit, AerialBorderColor.White))

        // 16384x16384 (~268 MP) compressed well under the tile byte cap would otherwise allocate >3 GB of buffers.
        val bomb = solidWhitePng(16384, 16384)
        assertTrue("Expected compact PNG bomb (was ${bomb.size} B)", bomb.size < 100 * 1024)
        assertBounds(bomb, 16384, 16384)
        assertEquals(AerialTileFilter.Keep, filterAerialTileBorder(bomb, AerialBorderColor.White))

        assertEquals(AerialTileFilter.Keep, filterAerialTileBorder("not an image".encodeToByteArray(), AerialBorderColor.White))
        assertEquals(AerialTileFilter.Keep, filterAerialTileBorder(solidWhitePng(0, 256), AerialBorderColor.White))
    }

    private fun assertBounds(
        bytes: ByteArray,
        expectedWidth: Int,
        expectedHeight: Int,
    ) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        assertEquals(expectedWidth, bounds.outWidth)
        assertEquals(expectedHeight, bounds.outHeight)
    }

    private fun solidWhitePng(
        width: Int,
        height: Int,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val ihdr =
            ByteBuffer
                .allocate(13)
                .putInt(width)
                .putInt(height)
                .put(1) // bit depth: 1-bit grayscale
                .put(0) // color type: grayscale
                .put(0)
                .put(0)
                .put(0)
                .array()
        writePngChunk(out, "IHDR", ihdr)

        val rowBytes = 1 + (width.coerceAtLeast(1) + 7) / 8
        val row =
            ByteArray(rowBytes) { idx ->
                if (idx == 0) 0 else 0xFF.toByte()
            }
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        val compressed = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        for (y in 0 until height.coerceAtLeast(1)) {
            deflater.setInput(row)
            while (!deflater.needsInput()) {
                val n = deflater.deflate(buf)
                if (n > 0) compressed.write(buf, 0, n)
            }
        }
        deflater.finish()
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            if (n > 0) compressed.write(buf, 0, n)
        }
        deflater.end()
        writePngChunk(out, "IDAT", compressed.toByteArray())
        writePngChunk(out, "IEND", ByteArray(0))
        return out.toByteArray()
    }

    private fun writePngChunk(
        out: ByteArrayOutputStream,
        type: String,
        data: ByteArray,
    ) {
        val typeBytes = type.encodeToByteArray()
        out.write(ByteBuffer.allocate(4).putInt(data.size).array())
        out.write(typeBytes)
        out.write(data)
        val crc = CRC32()
        crc.update(typeBytes)
        crc.update(data)
        out.write(ByteBuffer.allocate(4).putInt(crc.value.toInt()).array())
    }

    @Test
    fun solidAndPartialBlackBorderStripsEdgeBlackToTransparentPngAndKeepsInteriorShadows() {
        val solidBlack = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
        val partialBlack =
            Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(65, 95, 55))
                for (y in 0 until 256) {
                    for (x in 0 until 96) {
                        setPixel(x, y, Color.BLACK)
                    }
                }
                // Interior dark shadow far from the edge-connected border stays opaque.
                for (y in 110..140) {
                    for (x in 150..180) {
                        setPixel(x, y, Color.BLACK)
                    }
                }
            }
        try {
            assertEquals(AerialTileFilter.Empty, filterAerialTileBorder(encode(solidBlack), AerialBorderColor.Black))
            val partial =
                filterAerialTileBorder(encode(partialBlack), AerialBorderColor.Black) as AerialTileFilter.TransparentPng
            val decoded = BitmapFactory.decodeByteArray(partial.bytes, 0, partial.bytes.size)
            try {
                assertEquals(0, Color.alpha(decoded.getPixel(30, 128)))
                assertEquals(0, Color.alpha(decoded.getPixel(97, 128)))
                assertEquals(255, Color.alpha(decoded.getPixel(165, 125)))
                assertEquals(255, Color.alpha(decoded.getPixel(220, 128)))
            } finally {
                decoded.recycle()
            }
        } finally {
            solidBlack.recycle()
            partialBlack.recycle()
        }
    }

    @Test
    fun partTransparentTilesWithOpaqueWhiteBorderAreStrippedOrEmpty() {
        // Stockholm/Sao Paulo style: transparent alpha=0 on top half, solid white on bottom half -> Empty.
        val halfTranspHalfWhite =
            Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply {
                for (y in 0 until 128) {
                    for (x in 0 until 256) setPixel(x, y, Color.TRANSPARENT)
                }
                for (y in 128 until 256) {
                    for (x in 0 until 256) setPixel(x, y, Color.WHITE)
                }
            }
        // Alpha=0 outer border surrounding an opaque white wedge + green forest -> only white + 2 px fringe stripped.
        val transpEdgeThenWhiteThenPhoto =
            Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(50, 90, 45))
                for (y in 0 until 256) {
                    for (x in 0 until 16) setPixel(x, y, Color.TRANSPARENT)
                    for (x in 16 until 96) setPixel(x, y, Color.WHITE)
                }
                // Anti-aliased grey transition pixel next to the white border (should clear in 2 px dilation).
                for (y in 0 until 256) setPixel(96, y, Color.rgb(200, 200, 200))
            }
        try {
            assertEquals(
                AerialTileFilter.Empty,
                filterAerialTileBorder(encode(halfTranspHalfWhite, Bitmap.CompressFormat.PNG), AerialBorderColor.White),
            )
            val filtered =
                filterAerialTileBorder(
                    encode(transpEdgeThenWhiteThenPhoto, Bitmap.CompressFormat.PNG),
                    AerialBorderColor.White,
                ) as AerialTileFilter.TransparentPng
            val decoded = BitmapFactory.decodeByteArray(filtered.bytes, 0, filtered.bytes.size)
            try {
                assertEquals(0, Color.alpha(decoded.getPixel(8, 128)))
                assertEquals(0, Color.alpha(decoded.getPixel(50, 128)))
                assertEquals(0, Color.alpha(decoded.getPixel(96, 128)))
                assertEquals(255, Color.alpha(decoded.getPixel(120, 128)))
            } finally {
                decoded.recycle()
            }
        } finally {
            halfTranspHalfWhite.recycle()
            transpEdgeThenWhiteThenPhoto.recycle()
        }
    }
}
