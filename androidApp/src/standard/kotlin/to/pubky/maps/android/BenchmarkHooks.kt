package to.pubky.maps.android

import android.content.Context
import to.pubky.maps.map.MapRenderStats

/** Only `benchmarkRelease` rewrites built-in Satellite URLs to fixture tiles or records MapLibre render stats. */
@Suppress("UNUSED_PARAMETER")
internal fun benchmarkSatelliteRewrite(context: Context): ((String) -> String?)? = null

@Suppress("UNUSED_PARAMETER")
internal fun benchmarkMapRenderStats(context: Context): ((MapRenderStats) -> Unit)? = null
