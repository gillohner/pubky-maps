package to.pubky.maps.tracks

import android.content.Context
import okio.FileSystem
import okio.Path.Companion.toOkioPath

/**
 * The track shown, kept in the no-backup folder (a file someone sent can mark their home, so it
 * stays on this phone) until it is closed.
 */
fun androidKeptTrackStore(context: Context): KeptTrackStore =
    KeptTrackFile(
        fileSystem = FileSystem.SYSTEM,
        path = { context.noBackupFilesDir.toOkioPath() / "open-track.txt" },
    )
