package to.pubky.maps.config

/**
 * Reads a bundled text asset under `assets/` (decompressing `.gz` if needed); null when
 * unavailable on the current platform or test environment.
 */
internal expect fun readBundledAssetText(path: String): String?

/**
 * Streams a bundled text asset under `assets/` line by line (decompressing `.gz` if needed) and
 * returns true once the whole file has been read. Returns false when unavailable or corrupt.
 */
internal expect fun readBundledAssetLines(
    path: String,
    onLine: (String) -> Unit,
): Boolean

/** Whether any bundled asset opener has been registered for this process. */
internal expect fun hasBundledAssets(): Boolean

/** Registers the platform asset opener (`context.assets.open` on Android, fixture lookup in tests). */
expect fun registerBundledAssets(opener: (String) -> ByteArray?)
