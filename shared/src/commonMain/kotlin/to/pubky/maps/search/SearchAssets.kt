package to.pubky.maps.search

import to.pubky.maps.config.readBundledAssetText
import to.pubky.maps.config.registerBundledAssets

/**
 * Reads a bundled search data file under `search/` (decompressing `.gz` if needed); null when
 * unavailable on the current platform or test environment.
 */
internal fun readSearchAssetText(name: String): String? = readBundledAssetText("search/$name")

internal fun registerSearchAssets(opener: (String) -> ByteArray?) = registerBundledAssets(opener)
