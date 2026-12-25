package to.pubky.maps.offline.regions

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

private const val TAG = "PubkyMapsRegionOverture"

/**
 * The Overture Maps places files of the regions on the phone ([downloads]), read with Android's
 * SQLite. Files of deleted or updated regions are closed immediately ([scope] follows the regions).
 */
fun androidRegionOverture(
    downloads: RegionDownloads,
    scope: CoroutineScope,
    log: Boolean,
): RegionOverture {
    val overture =
        RegionOverture(
            phone = downloads.state,
            pathOf = downloads::pathOf,
            open = ::AndroidSqliteReader,
            lock =
                object : Lock {
                    override fun <T> withLock(block: () -> T): T = synchronized(this, block)
                },
            searched = if (log) ({ millis, places -> Log.d(TAG, "searched Overture in $millis ms: $places places") }) else null,
        )
    scope.launch { downloads.state.collect { overture.closeGone() } }
    return overture
}
