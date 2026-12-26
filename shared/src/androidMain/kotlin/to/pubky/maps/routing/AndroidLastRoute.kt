package to.pubky.maps.routing

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import okio.FileSystem
import okio.Path.Companion.toOkioPath

/** [LastRouteStore] backed by `noBackupFilesDir/last-route.json`. */
fun androidLastRouteStore(
    context: Context,
    scope: CoroutineScope,
): LastRouteStore =
    DataStoreLastRouteStore(
        fileSystem = FileSystem.SYSTEM,
        producePath = { context.noBackupFilesDir.toOkioPath() / "last-route.json" },
        scope = scope,
    )
