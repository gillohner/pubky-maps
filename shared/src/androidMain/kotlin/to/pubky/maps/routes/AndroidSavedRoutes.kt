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
