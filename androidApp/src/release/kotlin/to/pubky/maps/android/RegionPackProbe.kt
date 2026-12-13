package to.pubky.maps.android

import android.content.Context
import to.pubky.maps.offline.LocalMapFiles

/** Release builds answer no map request from a test's folder (the debug build's region-pack probe). */
@Suppress("UNUSED_PARAMETER")
internal fun regionPackProbe(context: Context): LocalMapFiles? = null
