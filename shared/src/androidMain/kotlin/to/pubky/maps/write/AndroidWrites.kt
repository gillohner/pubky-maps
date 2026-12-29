package to.pubky.maps.write

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import to.pubky.maps.account.AccountController
import to.pubky.maps.account.SharedCore
import to.pubky.maps.account.WebPagePlaces
import to.pubky.maps.account.isSupportedImageBytes
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.SettingsRepository
import to.pubky.maps.routes.SavedRoutesStore
import to.pubky.maps.routes.androidPrivateRouteCache
import to.pubky.maps.routes.androidSavedRoutesStore
import to.pubky.maps.search.PinakesCardShapes
import to.pubky.maps.write.db.PhoneDataDatabase
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID

/**
 * The user's writes for the app process: the outbox and lists in the account cache's database
 * ([accountDriver], deleted at sign-out), what is kept on the phone only in its own database, and
 * photos waiting to be sent in the no-backup folder. Create it once per process. Collection items on
 * web pages that [webPages] says are not places show as other links; places of the account the phone
 * knows no name for are named by [cards]; the answers of both are asked again when the user changes
 * the Pinakes server list in [settings] (compared as read from the phone: the built-in lists used
 * while the settings file cannot be opened are no change of the user's).
 */
fun androidWriteController(
    context: Context,
    scope: CoroutineScope,
    account: AccountController,
    accountDriver: SqlDriver,
    core: SharedCore,
    settings: SettingsRepository,
    webPages: WebPagePlaces,
    cards: PlaceCards,
    /** The Pinakes servers of a list the app can read; the names round starts over when they change. */
    pinakesShapes: PinakesCardShapes,
    savedRoutes: SavedRoutesStore = androidSavedRoutesStore(context),
): WriteController {
    val phoneDriver =
        AndroidSqliteDriver(PhoneDataDatabase.Schema, context, File(context.noBackupFilesDir, "phone-data.db").path)
    return WriteController(
        // The core is built for the first call to the homeserver, not here: the controller builds its
        // writes at start, as places are compared as the core spells them, which only loads the native
        // library (an Error when it cannot, and the app goes on without writes).
        writes = { UniffiPubkyWrites(core::get).also { it.normalize(LIBRARY_PROBE) } },
        store = SqlWriteStore(accountDriver),
        phone = SqlPhoneStore(phoneDriver),
        files = DirectoryOutboxFiles(File(context.noBackupFilesDir, "outbox-photos")),
        covers = DirectoryCollectionCoverStore(File(context.noBackupFilesDir, "collection-covers")),
        account = account.state,
        updateAccount = account::updateCached,
        refreshAccount = account::refreshAfterChange,
        settings = { settings.settings.value ?: AppSettings() },
        scope = scope,
        io = Dispatchers.IO,
        now = System::currentTimeMillis,
        webPages = webPages,
        cards = cards,
        pinakesServers = pinakesShapes.readableAsChanged(settings.pinakesServers()),
        privateRouteCache = androidPrivateRouteCache(context),
        markPrivateRouteDeleted = savedRoutes::markOriginalDeleted,
    )
}

/** [OutboxFiles] in one folder, one file per queued photo (the same photo queued twice is two files). */
class DirectoryOutboxFiles(
    private val dir: File,
) : OutboxFiles {
    override fun write(bytes: ByteArray): String {
        dir.mkdirs()
        val name = "${System.currentTimeMillis()}-${UUID.randomUUID()}"
        val partial = File(dir, "$name.part")
        val file = File(dir, "$name.photo")
        partial.writeBytes(bytes)
        if (!partial.renameTo(file)) throw IOException("the photo could not be stored on this phone")
        return file.path
    }

    override fun read(path: String): ByteArray? = File(path).takeIf { it.parentFile == dir && it.isFile }?.readBytes()

    override fun delete(path: String) {
        File(path).takeIf { it.parentFile == dir }?.delete()
    }

    override fun deleteAllBut(keep: Set<String>) {
        dir.listFiles()?.filterNot { it.path in keep }?.forEach { it.delete() }
    }
}

/** A place [UniffiPubkyWrites.normalize] spells, which loads the core's native library. */
private const val LIBRARY_PROBE = "geo:0,0"

/**
 * Keeps phone-only collection covers (`phone/`) and cached homeserver collection covers
 * (`account/`) inside the no-backup directory. Calls touch disk; invoke off the main thread.
 */
class DirectoryCollectionCoverStore(
    private val dir: File,
) : CollectionCoverStore {
    private val phoneDir = File(dir, "phone")
    private val accountDir = File(dir, "account")

    override fun uri(coverUri: String): String? {
        val file = accountFileFor(coverUri)
        return file
            .takeIf { it.isFile && it.length() in 1..MAX_COLLECTION_COVER_BYTES.toLong() }
            ?.let(::fileUri)
    }

    override fun writePhoneCover(bytes: ByteArray): String? = writeImage(phoneDir, "${sha256Hex(bytes)}$IMAGE_EXT", bytes)

    override fun writeAccountCover(
        coverUri: String,
        bytes: ByteArray,
    ): String? = writeImage(accountDir, accountFileName(coverUri), bytes)

    override fun pruneAccountCovers(keepCoverUris: Set<String>) {
        val keepNames = keepCoverUris.map(::accountFileName).toSet()
        runCatching {
            accountDir.listFiles()?.forEach { entry ->
                if (entry.name !in keepNames) entry.deleteRecursively()
            }
        }
    }

    override fun prunePhoneCovers(keepFileUris: Set<String>) {
        runCatching {
            phoneDir.listFiles()?.forEach { entry ->
                // Accept both file:// + absolutePath and legacy single-slash file:/... URIs in already-saved rows.
                if (fileUri(entry) !in keepFileUris && entry.toURI().toString() !in keepFileUris) {
                    entry.deleteRecursively()
                }
            }
        }
    }

    override fun clearAccountCovers() {
        runCatching { accountDir.deleteRecursively() }
    }

    private fun writeImage(
        folder: File,
        name: String,
        bytes: ByteArray,
    ): String? {
        if (bytes.isEmpty() || bytes.size > MAX_COLLECTION_COVER_BYTES || !isSupportedImageBytes(bytes)) return null
        val file = File(folder, name)
        return runCatching {
            if (!folder.mkdirs() && !folder.isDirectory) return null
            val tmp = File(folder, "$name.part")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                file.writeBytes(bytes)
                tmp.delete()
            }
            fileUri(file)
        }.getOrNull()
    }

    private fun fileUri(file: File): String = "file://${file.absolutePath}"

    private fun accountFileFor(coverUri: String): File = File(accountDir, accountFileName(coverUri))

    private fun accountFileName(coverUri: String): String = "${sha256Hex(coverUri.encodeToByteArray())}$IMAGE_EXT"

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return buildString(digest.size * 2) {
            for (b in digest) {
                append(((b.toInt() ushr 4) and 0xF).toString(16))
                append((b.toInt() and 0xF).toString(16))
            }
        }
    }

    private companion object {
        const val IMAGE_EXT = ".img"
    }
}
