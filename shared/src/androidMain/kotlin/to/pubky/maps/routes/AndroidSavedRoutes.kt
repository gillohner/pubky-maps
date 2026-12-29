package to.pubky.maps.routes

import android.content.Context
import okio.FileSystem
import okio.Path.Companion.toPath

/** Stores saved routes and tracks inside the app's no-backup directory (`saved-routes/`). */
fun androidSavedRoutesStore(context: Context): SavedRoutesStore =
    FileSavedRoutesStore(
        fileSystem = FileSystem.SYSTEM,
        directory = { context.noBackupFilesDir.absolutePath.toPath() / "saved-routes" },
    )

/** Caches the signed-in user's private `route` posts inside the no-backup directory (`private-routes.json`). */
fun androidPrivateRouteCache(context: Context): PrivateRouteCache =
    FilePrivateRouteCache(
        fileSystem = FileSystem.SYSTEM,
        file = { context.noBackupFilesDir.absolutePath.toPath() / "private-routes.json" },
    )
