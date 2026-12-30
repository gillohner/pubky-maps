package to.pubky.maps.config

internal actual fun readBundledAssetText(path: String): String? = null

internal actual fun readBundledAssetLines(
    path: String,
    onLine: (String) -> Unit,
): Boolean = false

internal actual fun hasBundledAssets(): Boolean = false

actual fun registerBundledAssets(opener: (String) -> ByteArray?) {}
