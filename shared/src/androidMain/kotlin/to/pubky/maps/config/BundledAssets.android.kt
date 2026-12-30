package to.pubky.maps.config

import to.pubky.maps.offline.inflateZlibOrGzip
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream
import kotlin.concurrent.Volatile

private const val MAX_BUNDLED_ASSET_BYTES = 16 shl 20

@Volatile
private var assetOpener: ((String) -> ByteArray?)? = null

@Volatile
private var streamOpener: ((String) -> InputStream?)? = null

actual fun registerBundledAssets(opener: (String) -> ByteArray?) {
    streamOpener = null
    assetOpener = opener
}

/** Registers a streaming opener so large bundled assets can be parsed without buffering the whole file. */
fun registerBundledAssetStreams(opener: (String) -> InputStream?) {
    streamOpener = opener
}

internal actual fun hasBundledAssets(): Boolean = assetOpener != null || streamOpener != null

private fun openAssetStream(path: String): InputStream? {
    val openStream = streamOpener
    if (openStream != null) {
        return runCatching { openStream(path) }.getOrNull()
            ?: path.takeIf { it.endsWith(".gz") }?.let { gz ->
                runCatching { openStream(gz.removeSuffix(".gz")) }.getOrNull()
            }
    }
    val openBytes = assetOpener ?: return null
    val bytes =
        runCatching { openBytes(path) }.getOrNull()
            ?: path.takeIf { it.endsWith(".gz") }?.let { gz ->
                runCatching { openBytes(gz.removeSuffix(".gz")) }.getOrNull()
            }
            ?: return null
    return ByteArrayInputStream(bytes)
}

internal actual fun readBundledAssetLines(
    path: String,
    onLine: (String) -> Unit,
): Boolean {
    val rawStream = openAssetStream(path) ?: return false
    return runCatching {
        rawStream.use { stream ->
            val buffered = BufferedInputStream(stream, 8192)
            buffered.mark(2)
            val b0 = buffered.read()
            val b1 = buffered.read()
            buffered.reset()
            val uncompressed: InputStream =
                if (b0 == 0x1f && b1 == 0x8b) {
                    GZIPInputStream(buffered, 8192)
                } else {
                    buffered
                }
            val bounded =
                object : InputStream() {
                    private var total = 0

                    override fun read(): Int {
                        val v = uncompressed.read()
                        if (v >= 0 && ++total > MAX_BUNDLED_ASSET_BYTES) {
                            throw IOException("Bundled asset exceeded $MAX_BUNDLED_ASSET_BYTES bytes")
                        }
                        return v
                    }

                    override fun read(
                        b: ByteArray,
                        off: Int,
                        len: Int,
                    ): Int {
                        val n = uncompressed.read(b, off, len)
                        if (n > 0) {
                            total += n
                            if (total > MAX_BUNDLED_ASSET_BYTES) {
                                throw IOException("Bundled asset exceeded $MAX_BUNDLED_ASSET_BYTES bytes")
                            }
                        }
                        return n
                    }

                    override fun close() = uncompressed.close()
                }
            BufferedReader(InputStreamReader(bounded, Charsets.UTF_8), 8192).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    onLine(line)
                }
            }
        }
        true
    }.getOrDefault(false)
}

internal actual fun readBundledAssetText(path: String): String? {
    val open = assetOpener ?: return null
    // AGP's asset merger strips `.gz` and decompresses `.tsv.gz` into `.tsv` inside the APK, while
    // host tests read the raw `.tsv.gz` files from source assets.
    val bytes =
        runCatching { open(path) }.getOrNull()
            ?: path.takeIf { it.endsWith(".gz") }?.let { gz ->
                runCatching { open(gz.removeSuffix(".gz")) }.getOrNull()
            }
            ?: return null
    val gzipped = bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()
    val raw =
        if (gzipped) {
            runCatching { inflateZlibOrGzip(bytes, MAX_BUNDLED_ASSET_BYTES) }.getOrNull() ?: return null
        } else {
            bytes
        }
    return raw.decodeToString()
}
