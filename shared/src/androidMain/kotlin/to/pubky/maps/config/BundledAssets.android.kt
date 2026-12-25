package to.pubky.maps.config

import to.pubky.maps.offline.inflateZlibOrGzip
import kotlin.concurrent.Volatile

private const val MAX_BUNDLED_ASSET_BYTES = 16 shl 20

@Volatile
private var assetOpener: ((String) -> ByteArray?)? = null

actual fun registerBundledAssets(opener: (String) -> ByteArray?) {
    assetOpener = opener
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
