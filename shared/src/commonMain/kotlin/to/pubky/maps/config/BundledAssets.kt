package to.pubky.maps.config

/**
 * Reads a bundled text asset under `assets/` (decompressing `.gz` if needed); null when
 * unavailable on the current platform or test environment.
 */
internal expect fun readBundledAssetText(path: String): String?

/** Registers the platform asset opener (`context.assets.open` on Android, fixture lookup in tests). */
expect fun registerBundledAssets(opener: (String) -> ByteArray?)
