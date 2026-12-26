package to.pubky.maps.offline

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import to.pubky.maps.config.AerialBorderColor
import java.io.ByteArrayOutputStream
import kotlin.math.abs

private const val WHITE_CHANNEL_MIN = 250
private const val BLACK_CHANNEL_MAX = 10
private const val PNOA_VOID_R = 0x20
private const val PNOA_VOID_G = 0x1a
private const val PNOA_VOID_B = 0x26
private const val VOID_TOLERANCE = 6
private const val MIN_CLEARED_BORDER_PIXELS = 16
private const val BORDER_DILATE_PX = 2

/**
 * Maximum decoded pixel count accepted by [filterAerialTileBorder] (`2048 x 2048`, 4,194,304 px).
 * Built-in aerial tiles are 256 px or 512 px square; capping via `inJustDecodeBounds` before
 * allocating pixel and BFS buffers avoids `OutOfMemoryError` on oversized compressed tiles.
 */
internal const val MAX_AERIAL_TILE_PIXELS: Long = 2048L * 2048L

internal fun aerialTileDimensionsAllowed(
    width: Int,
    height: Int,
): Boolean = width > 0 && height > 0 && width.toLong() * height.toLong() <= MAX_AERIAL_TILE_PIXELS

/**
 * Strips solid opaque edge-connected border pixels ([AerialBorderColor.White] for
 * IGN/swisstopo/basemap.at/PDOK/USGS z12/Finland MML/Stockholm/Melbourne/São Paulo/Rio de Janeiro,
 * [AerialBorderColor.PnoaVoid] `#201A26` for PNOA Spain, [AerialBorderColor.Black] for Poland
 * ORTO/ACT Canberra/Veneto) to transparent alpha in a PNG—plus a 2 px 8-connected fringe around
 * that cleared border to remove JPEG ringing dots, traversing already-transparent edges onto
 * adjacent opaque wedges—so layers underneath (swisstopo or Sentinel-2) show through without holes
 * or border fringes, while leaving interior white snow or roofs, dark shadows, already-transparent
 * PNGs (such as USGS z13+ alpha tiles) and images over `2048 x 2048` pixels untouched.
 * Whole-tile blanks return [AerialTileFilter.Empty]; normal photo tiles, pure transparent PNGs
 * and oversized images return [AerialTileFilter.Keep].
 */
actual fun filterAerialTileBorder(
    bytes: ByteArray,
    borderColor: AerialBorderColor,
): AerialTileFilter {
    if (bytes.isEmpty()) return AerialTileFilter.Keep
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    val boundsOk = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds) }.isSuccess
    if (!boundsOk || !aerialTileDimensionsAllowed(bounds.outWidth, bounds.outHeight)) {
        return AerialTileFilter.Keep
    }
    val bitmap = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull() ?: return AerialTileFilter.Keep
    val w = bitmap.width
    val h = bitmap.height
    if (!aerialTileDimensionsAllowed(w, h)) {
        bitmap.recycle()
        return AerialTileFilter.Keep
    }
    val hasBorderEdge = hasAnyEdgeBorderPixel(bitmap, w, h, borderColor)
    if (!hasBorderEdge) {
        bitmap.recycle()
        return AerialTileFilter.Keep
    }
    val total = w * h
    val pixels = IntArray(total)
    try {
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
    } finally {
        bitmap.recycle()
    }

    val visited = BooleanArray(total)
    val queue = IntArray(total)
    val opaqueCleared = IntArray(total)
    var head = 0
    var tail = 0
    var opaqueCount = 0

    fun enqueue(idx: Int) {
        if (visited[idx]) return
        val px = pixels[idx]
        if (isBorderPixel(px, borderColor)) {
            visited[idx] = true
            queue[tail++] = idx
            opaqueCleared[opaqueCount++] = idx
        } else if (isFullyTransparent(px)) {
            // Traverse pre-existing alpha=0 borders too so part-transparent tiles with opaque border wedges are still stripped.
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
        pixels[idx] = 0
        val x = idx % w
        val y = idx / w
        if (x > 0) enqueue(idx - 1)
        if (x + 1 < w) enqueue(idx + 1)
        if (y > 0) enqueue(idx - w)
        if (y + 1 < h) enqueue(idx + w)
    }

    if (opaqueCount < MIN_CLEARED_BORDER_PIXELS) return AerialTileFilter.Keep
    if (tail == total) return AerialTileFilter.Empty

    // Clear 2 px more (8-connected) around the already-cleared opaque border to remove JPEG ringing
    // fringe without touching tiles that had no edge-connected border cleared.
    var ringStart = 0
    var ringEnd = opaqueCount
    for (i in 0 until opaqueCount) queue[i] = opaqueCleared[i]
    tail = opaqueCount
    var clearedTotal = head
    repeat(BORDER_DILATE_PX) {
        for (i in ringStart until ringEnd) {
            val idx = queue[i]
            val x = idx % w
            val y = idx / w
            for (dy in -1..1) {
                val ny = y + dy
                if (ny !in 0 until h) continue
                for (dx in -1..1) {
                    if (dx == 0 && dy == 0) continue
                    val nx = x + dx
                    if (nx !in 0 until w) continue
                    val nIdx = ny * w + nx
                    if (!visited[nIdx]) {
                        visited[nIdx] = true
                        pixels[nIdx] = 0
                        queue[tail++] = nIdx
                        clearedTotal++
                    }
                }
            }
        }
        ringStart = ringEnd
        ringEnd = tail
    }
    if (clearedTotal == total) return AerialTileFilter.Empty

    val transparent = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    val out = ByteArrayOutputStream(bytes.size.coerceAtLeast(4096))
    return try {
        if (!transparent.compress(Bitmap.CompressFormat.PNG, 100, out)) {
            AerialTileFilter.Keep
        } else {
            AerialTileFilter.TransparentPng(out.toByteArray())
        }
    } finally {
        transparent.recycle()
    }
}

private fun hasAnyEdgeBorderPixel(
    bitmap: Bitmap,
    w: Int,
    h: Int,
    borderColor: AerialBorderColor,
): Boolean {
    for (x in 0 until w) {
        if (isBorderOrTransparent(bitmap.getPixel(x, 0), borderColor)) return true
        if (h > 1 && isBorderOrTransparent(bitmap.getPixel(x, h - 1), borderColor)) return true
    }
    for (y in 1 until h - 1) {
        if (isBorderOrTransparent(bitmap.getPixel(0, y), borderColor)) return true
        if (w > 1 && isBorderOrTransparent(bitmap.getPixel(w - 1, y), borderColor)) return true
    }
    return false
}

private fun isFullyTransparent(px: Int): Boolean = ((px ushr 24) and 0xff) == 0

private fun isBorderOrTransparent(
    px: Int,
    borderColor: AerialBorderColor,
): Boolean = isFullyTransparent(px) || isBorderPixel(px, borderColor)

private fun isBorderPixel(
    px: Int,
    borderColor: AerialBorderColor,
): Boolean {
    if ((px ushr 24) and 0xff != 0xff) return false
    val r = (px ushr 16) and 0xff
    val g = (px ushr 8) and 0xff
    val b = px and 0xff
    return when (borderColor) {
        AerialBorderColor.White -> {
            r >= WHITE_CHANNEL_MIN && g >= WHITE_CHANNEL_MIN && b >= WHITE_CHANNEL_MIN
        }

        AerialBorderColor.PnoaVoid -> {
            abs(r - PNOA_VOID_R) <= VOID_TOLERANCE &&
                abs(g - PNOA_VOID_G) <= VOID_TOLERANCE &&
                abs(b - PNOA_VOID_B) <= VOID_TOLERANCE
        }

        AerialBorderColor.Black -> {
            r <= BLACK_CHANNEL_MAX && g <= BLACK_CHANNEL_MAX && b <= BLACK_CHANNEL_MAX
        }
    }
}
