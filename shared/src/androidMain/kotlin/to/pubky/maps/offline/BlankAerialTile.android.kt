package to.pubky.maps.offline

import android.graphics.BitmapFactory
import kotlin.math.abs

private const val MAX_BLANK_AERIAL_TILE_BYTES = 4096
private const val SAMPLE_AXIS_STEPS = 32
private const val WHITE_CHANNEL_MIN = 252
private const val PNOA_VOID_R = 0x20
private const val PNOA_VOID_G = 0x1a
private const val PNOA_VOID_B = 0x26
private const val VOID_TOLERANCE = 4

/**
 * Returns true when [bytes] is a tiny solid blank border tile (solid white from WMTS services
 * such as IGN France, basemap.at or PDOK, or solid `#201A26` from PNOA Spain outside coverage)
 * so MapLibre treats it as empty instead of painting an opaque box over Sentinel-2.
 */
actual fun isBlankAerialTile(bytes: ByteArray): Boolean {
    if (bytes.isEmpty() || bytes.size > MAX_BLANK_AERIAL_TILE_BYTES) return false
    val bitmap = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull() ?: return false
    try {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return false
        val stepX = maxOf(1, w / SAMPLE_AXIS_STEPS)
        val stepY = maxOf(1, h / SAMPLE_AXIS_STEPS)
        var allWhite = true
        var allPnoaVoid = true
        var y = 0
        while (y < h && (allWhite || allPnoaVoid)) {
            var x = 0
            while (x < w && (allWhite || allPnoaVoid)) {
                val px = bitmap.getPixel(x, y)
                val r = (px ushr 16) and 0xff
                val g = (px ushr 8) and 0xff
                val b = px and 0xff
                if (allWhite && (r < WHITE_CHANNEL_MIN || g < WHITE_CHANNEL_MIN || b < WHITE_CHANNEL_MIN)) {
                    allWhite = false
                }
                if (
                    allPnoaVoid &&
                    (
                        abs(
                            r - PNOA_VOID_R,
                        ) > VOID_TOLERANCE || abs(g - PNOA_VOID_G) > VOID_TOLERANCE || abs(b - PNOA_VOID_B) > VOID_TOLERANCE
                    )
                ) {
                    allPnoaVoid = false
                }
                x += stepX
            }
            y += stepY
        }
        return allWhite || allPnoaVoid
    } finally {
        bitmap.recycle()
    }
}
