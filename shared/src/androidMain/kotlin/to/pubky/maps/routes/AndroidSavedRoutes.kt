package to.pubky.maps.routes

import android.content.Context
import kotlinx.coroutines.flow.StateFlow
import okio.FileSystem
import okio.Path.Companion.toPath
import to.pubky.maps.account.AccountState
import to.pubky.maps.config.AppSettings
import to.pubky.maps.write.WriteController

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

/** Connects [SavedRoutesController] to [writes]'s private-route outbox and homeserver sync. */
fun writeControllerPrivateRoutesBridge(
    writes: () -> WriteController,
    accountState: () -> AccountState,
    settings: () -> AppSettings,
): PrivateRoutesBridge =
    object : PrivateRoutesBridge {
        override val routes: StateFlow<List<OwnPrivateRoute>> get() = writes().privateRoutes

        override val privateRoutesHidden: StateFlow<Boolean> get() = writes().privateRoutesHidden

        override val signedOut: StateFlow<Boolean> get() = writes().accountSignedOut

        override fun canSavePrivate(): Boolean {
            if (!settings().typedPosts) return false
            val signedIn = (accountState() as? AccountState.SignedIn)?.takeUnless { it.signingOut } ?: return false
            return signedIn.privateRoutesGranted == true
        }

        override fun normalizeUri(uri: String): String = writes().normalize(uri)

        override fun save(
            draft: PrivateRouteDraft,
            routeSignature: String?,
            gpxHash: String?,
            onQueued: (SavedRoute?) -> Unit,
        ) = writes().savePrivateRoute(draft, routeSignature, gpxHash, onQueued)

        override fun rename(
            uri: String,
            name: String,
        ) = writes().renamePrivateRoute(uri, name)

        override fun delete(
            uri: String,
            name: String,
        ) = writes().deletePrivateRoute(uri, name)

        override fun refresh() = writes().refreshPrivateRoutes()
    }
