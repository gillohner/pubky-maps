package to.pubky.maps.write

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DataKind
import to.pubky.maps.config.Service
import to.pubky.maps.config.StorageChoice
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.BookmarksMapRequest
import to.pubky.maps.map.savedPointPlace
import to.pubky.maps.place.PlacePageController
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.ui.makeRoom

/** The user's writes as the app's screens use them; [photos] is null where photos cannot be picked. */
class WriteUi(
    val controller: WriteController,
    val photos: PhotoInput?,
)

/**
 * Shows [writes]' lines in [host] while the screen is on: a new line replaces the one showing, and its
 * action (Undo, Try now) runs when tapped.
 */
@Composable
fun WriteMessages(
    writes: WriteController,
    host: SnackbarHostState,
) {
    LaunchedEffect(writes, host) {
        writes.messages.collect { message -> launch { host.showWriteMessage(message) } }
    }
}

/** Shows [message], replacing the snackbar on screen instead of queueing behind it. */
suspend fun SnackbarHostState.showWriteMessage(message: WriteMessage) {
    makeRoom()
    val result =
        showSnackbar(
            message = message.text,
            actionLabel = message.actionLabel,
            duration = SnackbarDuration.Long,
        )
    if (result == SnackbarResult.ActionPerformed) message.action?.invoke()
}

/** The line the sign-in shows when a write waits for it. */
val WriteIntent.signInReason: String
    get() =
        when (this) {
            WriteIntent.Save -> "Sign in to bookmark this place."
            WriteIntent.Tag -> "Sign in to tag this place."
            WriteIntent.ConfirmCondition -> "Sign in to confirm this condition."
            WriteIntent.Post -> "Sign in to write about this place."
            WriteIntent.Photo -> "Sign in to add a photo of this place."
            WriteIntent.SleptHere -> "Sign in to log a night at this place."
            WriteIntent.AddToList -> "Sign in to add this place to a collection."
            WriteIntent.TypedPost -> "Sign in to add a typed post about this place."
            WriteIntent.AddLink -> "Sign in to add a link to this place."
        }

/** The links of [target]'s place, spelled as the core stores them: every link of the open page when it is the same place. */
private fun links(
    writes: WriteController,
    target: WriteTarget,
    page: PlacePageState?,
): Set<String> {
    val shown = page?.takeIf { it.place.uri == target.uri }
    val links = shown?.let { PlacePageController.placeLinks(it.place, it.card) } ?: listOf(target.uri)
    return links.map(writes::normalize).toSet()
}

/** The list page on the live [writes]: the user's lists are read again when it opens. */
@Composable
fun ListRoute(
    writes: WriteController,
    settings: AppSettings,
    target: WriteTarget,
    page: PlacePageState?,
    signedIn: Boolean,
    onClose: () -> Unit,
) {
    val own by writes.own.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { writes.refreshLists() }
    val links = remember(target, page) { links(writes, target, page) }
    val choices = listStorageChoices(settings, signedIn)
    val preferred = Kept.of(settings.storage(DataKind.Lists))
    var draft by rememberSaveable(stateSaver = NewCollectionDraft.Saver) { mutableStateOf(NewCollectionDraft()) }
    var newKept by rememberSaveable { mutableStateOf(if (preferred in choices) preferred else Kept.Phone) }
    val snackbars = remember { SnackbarHostState() }
    WriteMessages(writes, snackbars)
    ListPage(
        state =
            ListPageState(
                placeName = target.name,
                lists =
                    own.lists
                        .filter { signedIn || it.kept == Kept.Phone }
                        .map { ListChoice(it, holds = it.items.any { item -> item in links }) },
                loading = own.listsLoading,
                stale = signedIn && !own.listsLoaded && !own.listsLoading,
                newOpen = draft.open,
                newName = draft.name,
                newDescription = draft.description,
                newKept = newKept,
                keptChoices = choices,
            ),
        onToggle = { choice ->
            if (choice.holds) writes.removeFromList(target, links, choice.list) else writes.addToList(target, choice.list)
        },
        onNewOpenChange = { draft = draft.withOpen(it) },
        onNewNameChange = { draft = draft.copy(name = it) },
        onNewDescriptionChange = { draft = draft.copy(description = it) },
        onNewKeptChange = { newKept = it },
        onCreate = {
            writes.createList(target, draft.name, newKept, draft.description)
            draft = draft.created()
        },
        onClose = onClose,
        snackbarHostState = snackbars,
    )
}

/**
 * The Bookmarks page on the live [writes]; [onRefresh] reads the account again when it opens. [onOpen]
 * hears the point's page for a place saved from the page of a point of its own ([savedPagePoint]);
 * [onShareFile] hands the Bookmarked places or a collection to another app as a GPX file.
 */
@Composable
fun SavedRoute(
    writes: WriteController,
    signedIn: Boolean,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onOpen: (place: String, point: PlaceRef?) -> Unit,
    onBack: () -> Unit,
    onShareFile: ((SharedFile) -> Unit)? = null,
    messages: Flow<String> = emptyFlow(),
    initialBookmarks: Boolean = false,
    initialCollection: String? = null,
    onMissingCollection: () -> Unit = onBack,
    settings: AppSettings? = null,
    allowCollectionEdits: Boolean = true,
    onShowCollectionOnMap: ((OwnList) -> Unit)? = null,
    onShowBookmarksOnMap: ((BookmarksMapRequest) -> Unit)? = null,
    referencePoint: GeoPoint? = null,
    photos: PhotoInput? = null,
    onShareText: ((String) -> Unit)? = null,
) {
    val own by writes.own.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) {
        onRefresh()
        writes.refreshLists()
    }
    val keptChoices = listStorageChoices(settings, signedIn)
    val preferred = settings?.let { Kept.of(it.storage(DataKind.Lists)) } ?: Kept.Private
    val defaultKept = if (preferred in keptChoices) preferred else Kept.Phone
    SavedScreen(
        state =
            SavedScreenState(
                places =
                    own.saved.map {
                        SavedRow(
                            it.place,
                            it.name ?: own.names[it.place],
                            it.kept,
                            it.pending,
                            it.point,
                            it.summary ?: own.summaries[it.place],
                            it.savedAt,
                            it.pointPage,
                        )
                    },
                lists = own.lists,
                listsKnown = own.listsKnown,
                take = own.take,
                names = own.names,
                summaries = own.summaries,
                points = own.points,
                refreshing = refreshing || own.listsLoading,
                signedIn = signedIn,
                keptChoices = keptChoices,
                defaultKept = defaultKept,
                referencePoint = referencePoint,
                coverFiles = own.collectionCovers,
                nexusServers =
                    settings
                        ?.servers
                        ?.get(Service.Nexus)
                        ?.map { it.url }
                        .orEmpty(),
                bookmarksOnPhone = settings?.storage(DataKind.SavedPlaces) == StorageChoice.PhoneOnly,
                listsOnPhone = settings?.storage(DataKind.Lists) == StorageChoice.PhoneOnly,
            ),
        onOpen = { place, name -> onOpen(place, savedPagePoint(place, name, own)) },
        onBack = onBack,
        onShareFile = onShareFile,
        onShareText = onShareText,
        photos = photos,
        messages = messages,
        writeMessages = if (allowCollectionEdits) writes.messages else emptyFlow(),
        onCreateList = if (allowCollectionEdits) { name, desc, kept -> writes.createList(null, name, kept, desc) } else null,
        onRemoveFromList =
            if (allowCollectionEdits) {
                { place, name, list ->
                    val target =
                        WriteTarget(
                            uri = place,
                            name = name ?: list.names[place] ?: own.names[place],
                            point = list.points[place] ?: own.points[place],
                            pointPage = place in own.pointPlaces,
                            // Kept summaries already live in WriteController with their partial flag;
                            // passing text here with summaryPartial = false would mark a partial one full.
                            summary = null,
                        )
                    writes.removeFromList(target, setOf(writes.normalize(place)), list)
                }
            } else {
                null
            },
        onDeleteList = if (allowCollectionEdits) writes::deleteList else null,
        onShowOnMap = if (allowCollectionEdits) onShowCollectionOnMap else null,
        onShowBookmarksOnMap = if (allowCollectionEdits) onShowBookmarksOnMap else null,
        onUpdateListWithCover = if (allowCollectionEdits) writes::updateList else null,
        onRemoveMany =
            if (allowCollectionEdits) {
                { items, onDone -> writes.unsaveMany(items, onDone) }
            } else {
                null
            },
        onAddManyToList =
            if (allowCollectionEdits) {
                { targets, list, onDone -> writes.addManyToList(targets, list, onDone) }
            } else {
                null
            },
        onCreateListWithPlaces =
            if (allowCollectionEdits) {
                { targets, name, desc, kept, onDone -> writes.createListWithPlaces(targets, name, kept, desc, onDone) }
            } else {
                null
            },
        initialBookmarks = initialBookmarks,
        initialCollection = initialCollection,
        onMissingCollection = onMissingCollection,
    )
}

internal fun listStorageChoices(
    settings: AppSettings?,
    signedIn: Boolean,
): List<Kept> {
    val all =
        if (settings != null) {
            DataKind.Lists.choices.map(Kept::of)
        } else {
            listOf(Kept.Phone, Kept.Private, Kept.Public)
        }
    return all.filter { signedIn || it == Kept.Phone }
}

/**
 * The page a Saved-page row opens without asking any server: a place saved or listed from the page
 * of a point of its own ([OwnData.pointPlaces]) is that point again ([savedPointPlace]). Null for any
 * other place, which is read as its link is.
 */
internal fun savedPagePoint(
    place: String,
    name: String?,
    own: OwnData,
): PlaceRef? = if (place in own.pointPlaces) savedPointPlace(place, name) else null
