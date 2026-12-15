package to.pubky.maps.android

import android.content.Context

/** Release builds trust only the build's own keys for the list of regions (the debug build's test key). */
@Suppress("UNUSED_PARAMETER")
internal fun regionsTestKeys(context: Context): List<ByteArray> = emptyList()
