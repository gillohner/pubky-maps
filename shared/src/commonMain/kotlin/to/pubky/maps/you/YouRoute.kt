package to.pubky.maps.you

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.emptyFlow
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUi
import to.pubky.maps.account.accountPlaceLabel
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DataKind
import to.pubky.maps.config.StorageChoice
import to.pubky.maps.routes.SavedRoutesController
import to.pubky.maps.routes.SavedRoutesState
import to.pubky.maps.typed.TypedIndexState
import to.pubky.maps.typed.TypedPostIndex
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.WriteController
import to.pubky.maps.write.WriteTarget
import to.pubky.maps.write.WriteUi

/** The You page wired to live [account], [writes] and [savedRoutes] state. */
@Composable
fun YouRoute(
    account: AccountUi?,
    writes: WriteUi?,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAccount: (() -> Unit)? = null,
    onOpenPlace: ((place: String) -> Unit)? = null,
    onOpenAllBookmarks: (() -> Unit)? = null,
    onOpenCollection: ((uri: String) -> Unit)? = null,
    onOpenAllCollections: (() -> Unit)? = null,
    savedRoutes: SavedRoutesController? = null,
    onOpenRoute: ((id: String) -> Unit)? = null,
    onOpenAllRoutes: (() -> Unit)? = null,
    onOpenAllPosts: (() -> Unit)? = null,
    settings: AppSettings? = null,
    updateReady: Boolean = false,
    typedIndex: TypedPostIndex? = null,
) {
    val accountState =
        account
            ?.controller
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value ?: AccountState.SignedOut()
    val own =
        writes
            ?.controller
            ?.own
            ?.collectAsStateWithLifecycle()
            ?.value ?: OwnData()
    val routesState =
        savedRoutes
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value ?: SavedRoutesState()
    val typedIndexState =
        typedIndex
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value ?: TypedIndexState()
    LaunchedEffect(account, writes, savedRoutes, typedIndex) {
        account?.controller?.refresh()
        writes?.controller?.refreshLists()
        savedRoutes?.load()
        savedRoutes?.refreshPrivate()
        typedIndex?.refresh()
    }
    val controller = writes?.controller
    val maxPhotoAttachments = rememberMaxPhotoAttachments(controller)
    val names = own.names
    val normalize: (String) -> String = remember(controller) { { controller?.normalize(it) ?: it } }
    val placeLabel: (String) -> String = remember(names, normalize) { { place -> accountPlaceLabel(place, names, normalize) } }
    YouScreen(
        state =
            youUiState(
                account = accountState,
                own = own,
                placeLabel = placeLabel,
                refreshing = own.listsLoading,
                settings = settings,
                savedRoutes = routesState.routes,
                typedIndex = typedIndexState.posts,
                privateRoutesHidden = routesState.privateRoutesHidden,
            ),
        onBack = onBack,
        onOpenSettings = onOpenSettings,
        onOpenAccount = onOpenAccount,
        onOpenPlace = onOpenPlace,
        onOpenAllBookmarks = onOpenAllBookmarks,
        onOpenCollection = onOpenCollection,
        onOpenAllCollections = onOpenAllCollections,
        onCreateCollection = controller?.let { c -> { name, description, kept -> c.createList(null, name, kept, description) } },
        onOpenRoute = onOpenRoute,
        onOpenAllRoutes = onOpenAllRoutes,
        onOpenAllPosts = onOpenAllPosts,
        onEditPost = postEditHandler(controller),
        onDeletePost = postDeleteHandler(controller),
        photos = writes?.photos,
        maxPhotoAttachments = maxPhotoAttachments,
        photoLocationsPublic = settings?.storage(DataKind.PhotoLocations) == StorageChoice.Public,
        writeMessages = controller?.messages ?: emptyFlow(),
        routeMessages = savedRoutes?.screenMessages ?: emptyFlow(),
        updateReady = updateReady,
    )
}

@Composable
internal fun rememberMaxPhotoAttachments(controller: WriteController?): Int? {
    var maxPhotoAttachments by remember(controller) { mutableStateOf<Int?>(null) }
    LaunchedEffect(controller) {
        maxPhotoAttachments =
            controller?.let { c ->
                try {
                    c.photoLimit()
                } catch (e: CancellationException) {
                    throw e
                } catch (
                    @Suppress("TooGenericExceptionCaught") _: Throwable,
                ) {
                    null
                }
            }
    }
    return maxPhotoAttachments
}

internal fun postEditHandler(controller: WriteController?): ((EditPostSubmission, (Boolean) -> Unit) -> Unit)? =
    controller?.let { c ->
        { submission, onQueued ->
            val raw = submission.item.rawPost
            if (raw != null) {
                c.editPost(
                    target = WriteTarget(submission.item.place, submission.item.placeName),
                    post = raw,
                    newText = submission.text,
                    keptAttachments = submission.keptAttachments,
                    addedPhotos = submission.addedPhotos,
                    baseAttachments = submission.baseAttachments,
                    onQueued = onQueued,
                )
            } else {
                onQueued(false)
            }
        }
    }

internal fun postDeleteHandler(controller: WriteController?): ((YouPostItem) -> Unit)? =
    controller?.let { c ->
        { item ->
            val uri = item.uri
            if (uri != null) {
                val target = WriteTarget(item.place, item.placeName)
                if (item.isRating || item.isMapsTyped) c.deleteTypedPost(target, uri) else c.deletePost(target, uri)
            }
        }
    }
