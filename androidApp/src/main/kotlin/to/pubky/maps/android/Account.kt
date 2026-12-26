package to.pubky.maps.android

import android.content.Context
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import to.pubky.maps.account.AccountController
import to.pubky.maps.account.AccountUi
import to.pubky.maps.account.AndroidAvatarStore
import to.pubky.maps.account.AndroidPubkyRing
import to.pubky.maps.account.EncryptedFileSecretStore
import to.pubky.maps.account.SharedCore
import to.pubky.maps.account.WebPagePlaces
import to.pubky.maps.account.androidKeystoreKey
import to.pubky.maps.account.createUniffiPubkyCore
import to.pubky.maps.cache.SqlAccountCache
import to.pubky.maps.cache.db.CacheDatabase
import to.pubky.maps.status.ServiceHealth
import java.io.File

/** The Keystore key the secrets are encrypted with. */
private const val SECRETS_KEY_ALIAS = "pubky-maps-secrets"

/** Keystore-encrypted secrets kept in the no-backup folder for Pubky and OpenStreetMap sign-ins. */
internal fun androidSecretStore(context: Context): EncryptedFileSecretStore {
    val key by lazy { androidKeystoreKey(SECRETS_KEY_ALIAS) }
    return EncryptedFileSecretStore(File(context.noBackupFilesDir, "secrets"), { key }, Dispatchers.IO)
}

/**
 * The account of this process: secrets (session, running sign-in) encrypted with a Keystore key,
 * the cache of the user's data in SQLite, both in the no-backup folder (they never leave the
 * phone in a backup), and the process's shared Rust [core], built off the main thread when the
 * account first needs it (a stored session or running sign-in at start, the Account page, a sign-in),
 * with the cache in [driver] ([accountCacheDriver]). A refresh
 * leaves out the bookmarks and tags of web pages that [webPages] says are not places. Pubky Passport
 * opens on [passportOrigin], read at each open.
 */
internal fun startAccount(
    context: Context,
    scope: CoroutineScope,
    health: ServiceHealth,
    core: SharedCore,
    driver: SqlDriver,
    webPages: WebPagePlaces,
    typedPosts: () -> Boolean,
    passportOrigin: () -> String,
    secrets: EncryptedFileSecretStore = androidSecretStore(context),
): AccountUi {
    val cache = SqlAccountCache(driver)
    val avatars = AndroidAvatarStore(File(context.noBackupFilesDir, "avatars"))
    val controller =
        AccountController(
            createCore = { createUniffiPubkyCore(core::get) },
            secrets = secrets,
            cache = cache,
            health = health,
            scope = scope,
            io = Dispatchers.IO,
            now = System::currentTimeMillis,
            webPages = webPages,
            typedPosts = typedPosts,
            avatars = avatars,
        )
    controller.start(prepare = { importCiFixture(context, secrets, cache, avatars) })
    return AccountUi(controller, AndroidPubkyRing(context), health, passportOrigin)
}

/**
 * The account cache's database in the no-backup folder; it opens on its first query, off the main
 * thread. The outbox of writes and the web pages answered no place share it, so sign-out clears them
 * with the account's data.
 */
internal fun accountCacheDriver(context: Context): SqlDriver =
    AndroidSqliteDriver(CacheDatabase.Schema, context, File(context.noBackupFilesDir, "account-cache.db").path)
