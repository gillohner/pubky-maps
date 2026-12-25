package to.pubky.maps.search

import to.pubky.maps.offline.inflateZlibOrGzip
import kotlin.concurrent.Volatile

private const val MAX_SEARCH_ASSET_BYTES = 16 shl 20

@Volatile
private var assetOpener: ((String) -> ByteArray?)? = null

internal actual fun registerSearchAssets(opener: (String) -> ByteArray?) {
    assetOpener = opener
}

internal actual fun readSearchAssetText(name: String): String? {
    val bytes =
        assetOpener?.let { open ->
            runCatching { open("search/$name") }.getOrNull()
        } ?: return null
    val raw =
        if (name.endsWith(".gz")) {
            runCatching { inflateZlibOrGzip(bytes, MAX_SEARCH_ASSET_BYTES) }.getOrNull() ?: return null
        } else {
            bytes
        }
    return raw.decodeToString()
}
