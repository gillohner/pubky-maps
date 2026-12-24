package to.pubky.maps.android

import android.graphics.Bitmap
import android.graphics.Color
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.offline.isBlankAerialTile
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

    @Test
    fun solidWhiteAndPnoaVoidTilesCountAsBlank() {
        val white = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val voidTile = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(0x20, 0x1a, 0x26)) }
        try {
            assertTrue(isBlankAerialTile(encode(white)))
            assertTrue(isBlankAerialTile(encode(voidTile)))
            assertTrue(isBlankAerialTile(encode(voidTile, Bitmap.CompressFormat.PNG)))
        } finally {
            white.recycle()
            voidTile.recycle()
        }
    }

    @Test
    fun lakeWaterAndRealPhotoTilesAreKept() {
        val lake = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(0x0a, 0x2d, 0x41)) }
        val mixed =
            Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.WHITE)
                for (y in 0 until 128) {
                    for (x in 0 until 256) {
                        setPixel(x, y, Color.rgb(40, 110, 60))
                    }
                }
            }
        try {
            assertFalse(isBlankAerialTile(encode(lake)))
            assertFalse(isBlankAerialTile(encode(mixed)))
        } finally {
            lake.recycle()
            mixed.recycle()
        }
    }

    @Test
    fun largePayloadsSkipBlankDecoding() {
        assertFalse(isBlankAerialTile(ByteArray(5000)))
        assertFalse(isBlankAerialTile(ByteArray(0)))
    }
}
