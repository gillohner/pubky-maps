package to.pubky.maps.search

import to.pubky.maps.offline.inflateZlibOrGzip
import java.io.File
import java.io.InputStream
import kotlin.concurrent.Volatile

private const val MAX_SEARCH_ASSET_BYTES = 16 shl 20

@Volatile
private var assetOpener: ((String) -> InputStream?)? = null

internal fun registerSearchAssets(opener: (String) -> InputStream?) {
    assetOpener = opener
}

internal actual fun readSearchAssetText(name: String): String? {
    val bytes =
        assetOpener?.let { open ->
            runCatching { open("search/$name")?.use { it.readBytes() } }.getOrNull()
        } ?: hostAssetFile(name)?.let { file -> runCatching { file.readBytes() }.getOrNull() }
            ?: return null
    val raw =
        if (name.endsWith(
                ".gz",
            )
        ) {
            runCatching { inflateZlibOrGzip(bytes, MAX_SEARCH_ASSET_BYTES) }.getOrNull() ?: return null
        } else {
            bytes
        }
    return raw.decodeToString()
}

private fun hostAssetFile(name: String): File? =
    listOf(
        File("../androidApp/src/main/assets/search/$name"),
        File("androidApp/src/main/assets/search/$name"),
        File("src/main/assets/search/$name"),
    ).firstOrNull { it.isFile }
