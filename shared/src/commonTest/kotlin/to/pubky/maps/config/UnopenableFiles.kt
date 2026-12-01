package to.pubky.maps.config

import kotlinx.coroutines.CoroutineScope
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Source
import okio.fakefilesystem.FakeFileSystem

/** [files], whose files cannot be opened for reading (as on a failing storage) until [opens]. */
internal class UnopenableFiles(
    files: FileSystem,
) : ForwardingFileSystem(files) {
    var opens = false

    override fun source(file: Path): Source {
        if (!opens) throw IOException("cannot open $file")
        return super.source(file)
    }
}

/**
 * A settings repository in [scope] whose file holds [stored] but cannot be opened until the returned
 * files' [UnopenableFiles.opens]: the app runs on the built-in lists meanwhile.
 */
internal fun unopenableSettings(
    stored: AppSettings,
    scope: CoroutineScope,
): Pair<SettingsRepository, UnopenableFiles> {
    val path = "/data/files/datastore/settings.json".toPath()
    val fileSystem = FakeFileSystem()
    fileSystem.createDirectories(path.parent!!)
    fileSystem.write(path) { writeUtf8(SettingsCodec().encode(stored)) }
    val files = UnopenableFiles(fileSystem)
    return DataStoreSettingsRepository(files, path, scope) to files
}
