package to.pubky.maps.search

/**
 * Reads a bundled search data file under `search/` (decompressing `.gz` if needed); null when
 * unavailable on the current platform or test environment.
 */
internal expect fun readSearchAssetText(name: String): String?

internal expect fun registerSearchAssets(opener: (String) -> ByteArray?)
