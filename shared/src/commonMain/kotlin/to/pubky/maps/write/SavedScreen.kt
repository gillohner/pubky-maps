package to.pubky.maps.write

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.BookmarksMapRequest
import to.pubky.maps.place.formatCoordinate
import to.pubky.maps.search.formatDistance
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.tracks.rememberShareCooldown
import to.pubky.maps.ui.AppDropdownMenu
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.ListRow
import to.pubky.maps.ui.OutlinedSingleLineField
import to.pubky.maps.ui.PageBar
import to.pubky.maps.ui.PageBarTitle
import to.pubky.maps.ui.PageColumnBox
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.PageWidth
import to.pubky.maps.ui.RowEnd
import to.pubky.maps.ui.SectionHeader
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.TextIcon
import to.pubky.maps.ui.currentDistanceUnit
import to.pubky.maps.ui.makeRoom

/** A bookmark or a collection entry on the Bookmarks page: the place as stored, its name when known. */
data class SavedRow(
    val place: String,
    val name: String?,
    val kept: Kept,
    val pending: Boolean = false,
    /** Where it is, when known: told under its name when another place has its name and its summary does not tell them apart. */
    val point: GeoPoint? = null,
    /** What and where it is ("Café · Napfgasse 4, 8001 Zürich"), told under its name; null when not known. */
    val summary: String? = null,
    /** Epoch ms when saved on this phone (or first seen after sign-in); 0 when unknown. */
    val savedAt: Long = 0L,
    /** Saved from the page of a point of its own (a dropped pin, typed coordinates): see [OwnData.pointPlaces]. */
    val pointPage: Boolean = false,
)

/** What the Bookmarks page shows. */
data class SavedScreenState(
    val places: List<SavedRow>,
    val lists: List<OwnList>,
    /**
     * [lists] holds every collection there is to know of for now ([OwnData.listsKnown]); before, a
     * collection missing from it may still come (a restored screen, a sign-in, a read of the homeserver).
     */
    val listsKnown: Boolean = true,
    /** The take of the account [lists] are for ([OwnData.take]); null while the account is not known yet. */
    val take: AccountTake? = null,
    /** Names of places, for collection entries. */
    val names: Map<String, String> = emptyMap(),
    /** What and where places are ([SavedRow.summary]), for collection entries. */
    val summaries: Map<String, String> = emptyMap(),
    /** Where places are ([OwnData.points]), for collection entries ([collectionPoint]). */
    val points: Map<String, GeoPoint> = emptyMap(),
    /** The homeserver is being read again. */
    val refreshing: Boolean = false,
    /** Signed in: bookmarks and collections on the homeserver are shown too. */
    val signedIn: Boolean = false,
    /** Storage choices offered when creating a collection from Bookmarks. */
    val keptChoices: List<Kept> = Kept.entries.toList(),
    /** Default storage choice when creating a collection from Bookmarks. */
    val defaultKept: Kept = Kept.Private,
    /** Reference point (the user's position or last map centre) for Nearest sort in Bookmarks. */
    val referencePoint: GeoPoint? = null,
    /** Cached local `file://...` URIs for homeserver collection covers (`coverImage` URI -> local URI). */
    val coverFiles: Map<String, String> = emptyMap(),
    /** Nexus server URLs in order for loading public collection cover photos. */
    val nexusServers: List<String> = emptyList(),
    /** Whether Bookmarks stay on this phone only (no sign-in needed to bookmark a place). */
    val bookmarksOnPhone: Boolean = false,
    /** Whether Collections stay on this phone only (no sign-in needed to add a place). */
    val listsOnPhone: Boolean = false,
)

/**
 * The user's bookmarks and collections, from this phone's copy (refreshed from the homeserver when the
 * screen opens). The bookmarks are one row above the collections and open as their own page
 * ([BookmarkedPlacesPage]), as pubky.app's collections page has its Bookmarks card first and Google
 * Maps, CoMaps and OsmAnd keep starred places, bookmarks and favourites in a list among the others,
 * so a long run of bookmarks never pushes the collections off the screen. A tap on a collection opens
 * its own page ([CollectionPage]); back (the arrow or the system back) returns here.
 * A tap on a place opens it on the map, with the name its row shows. [onShareFile] hands the
 * Bookmarked places or the open collection to another app as a GPX file ([bookmarksGpx],
 * [collectionGpx]); null where the app cannot share files.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SavedScreen(
    state: SavedScreenState,
    onOpen: (place: String, name: String?) -> Unit,
    onBack: () -> Unit,
    onShareFile: ((SharedFile) -> Unit)? = null,
    messages: Flow<String> = emptyFlow(),
    writeMessages: Flow<WriteMessage> = emptyFlow(),
    onCreateList: ((name: String, description: String, kept: Kept) -> Unit)? = null,
    onRemoveFromList: ((place: String, name: String?, list: OwnList) -> Unit)? = null,
    onDeleteList: ((list: OwnList) -> Unit)? = null,
    onShowOnMap: ((list: OwnList) -> Unit)? = null,
    onShowBookmarksOnMap: ((BookmarksMapRequest) -> Unit)? = null,
    onUpdateList: ((list: OwnList, revision: CollectionRevision) -> Unit)? = null,
    onUpdateListWithCover: ((list: OwnList, revision: CollectionRevision, newCover: PreparedPhoto?) -> Unit)? = null,
    photos: PhotoInput? = null,
    onShareText: ((String) -> Unit)? = null,
    onRemoveMany: ((List<BookmarkActionTarget>, (Boolean) -> Unit) -> Unit)? = null,
    onAddManyToList: ((List<WriteTarget>, OwnList, (Boolean) -> Unit) -> Unit)? = null,
    onCreateListWithPlaces: ((List<WriteTarget>, name: String, description: String, kept: Kept, (Boolean) -> Unit) -> Unit)? = null,
    initialBookmarks: Boolean = false,
    initialCollection: String? = null,
    onMissingCollection: () -> Unit = onBack,
) {
    val openedDirectly = rememberSaveable { initialBookmarks || initialCollection != null }
    var openList by rememberSaveable { mutableStateOf(initialCollection) }
    // The take of the account the open collection was last kept or opened for.
    var openFor by rememberSaveable(stateSaver = AccountTakeSaver) { mutableStateOf<AccountTake?>(null) }
    var bookmarksOpen by rememberSaveable { mutableStateOf(initialBookmarks && initialCollection == null) }
    var newCollectionOpen by rememberSaveable { mutableStateOf(false) }
    var focusNewRow by remember { mutableStateOf(false) }
    var confirmDeleteUri by rememberSaveable { mutableStateOf<String?>(null) }
    var editingListUri by rememberSaveable { mutableStateOf<String?>(null) }
    var bookmarkSort by rememberSaveable { mutableStateOf(BookmarkSort.Newest) }
    var bookmarkKindFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var bookmarkQuery by rememberSaveable { mutableStateOf("") }
    var selectingBookmarks by rememberSaveable { mutableStateOf(false) }
    var selectedBookmarkKeys by rememberSaveable(stateSaver = BookmarkKeySetSaver) { mutableStateOf(emptySet()) }
    var pickingCollectionForBookmarks by rememberSaveable { mutableStateOf(false) }
    var newCollectionForSelection by rememberSaveable { mutableStateOf(false) }
    var batchSubmitting by remember { mutableStateOf(false) }
    // Read from the state each time, so the page shows the collection as it changes. A collection
    // missing from it is forgotten once all the collections are known without it (removed on another
    // device, none left, signed out); until then it is kept, as a screen restored after Android
    // stopped the app (an earlier run's take) gets this phone's own collections before the account's.
    // An account's collection leaves its page at once when the account was taken again ([retaken]),
    // also when its read already brought it back: here in composition, so its page does not show for
    // one frame. One on this phone ([Kept.Phone]) stays open, as it outlives a sign-out.
    val retaken = retaken(openFor, state.take)
    val open =
        openList
            ?.let { uri -> state.lists.firstOrNull { it.uri == uri } }
            ?.takeUnless { retaken && it.kept != Kept.Phone }
    val canManageBookmarks = onRemoveMany != null || onAddManyToList != null
    val availableBookmarkKinds = remember(state.places) { bookmarkKinds(state.places) }
    val shownBookmarks =
        remember(state.places, bookmarkSort, bookmarkKindFilter, bookmarkQuery, state.referencePoint, state.points) {
            filterAndSortBookmarks(
                places = state.places,
                sort = bookmarkSort,
                kindFilter = bookmarkKindFilter,
                query = bookmarkQuery,
                referencePoint = state.referencePoint,
                points = state.points,
            )
        }
    LaunchedEffect(open, state.listsKnown, state.take) {
        when {
            open == null && (state.listsKnown || retaken) && openedDirectly && initialCollection != null -> {
                onMissingCollection()
            }

            open == null && (state.listsKnown || retaken) -> {
                openList = null
                editingListUri = null
            }

            state.take != null -> {
                openFor = state.take
            }
        }
    }
    LaunchedEffect(open, confirmDeleteUri) {
        if (confirmDeleteUri != null && open?.uri != confirmDeleteUri) confirmDeleteUri = null
    }
    LaunchedEffect(open, editingListUri) {
        if (editingListUri != null && open != null && open.uri != editingListUri) editingListUri = null
    }
    LaunchedEffect(onCreateList) {
        if (onCreateList == null) newCollectionOpen = false
    }
    val updateListWithCover: ((OwnList, CollectionRevision, PreparedPhoto?) -> Unit)? =
        onUpdateListWithCover ?: onUpdateList?.let { fn -> { l, rev, _ -> fn(l, rev) } }
    LaunchedEffect(updateListWithCover == null) {
        if (updateListWithCover == null) editingListUri = null
    }
    LaunchedEffect(availableBookmarkKinds, bookmarkKindFilter) {
        if (bookmarkKindFilter != null && (availableBookmarkKinds.size < 2 || bookmarkKindFilter !in availableBookmarkKinds)) {
            bookmarkKindFilter = null
        }
    }
    LaunchedEffect(state.places, bookmarksOpen, open) {
        val valid = state.places.map { BookmarkKey(it.place, it.kept) }.toSet()
        if (selectedBookmarkKeys.any { it !in valid }) selectedBookmarkKeys = selectedBookmarkKeys intersect valid
        if (selectedBookmarkKeys.isEmpty()) {
            pickingCollectionForBookmarks = false
            newCollectionForSelection = false
        }
        if (!bookmarksOpen || open != null || state.places.isEmpty() || !canManageBookmarks) {
            selectingBookmarks = false
            selectedBookmarkKeys = emptySet()
            pickingCollectionForBookmarks = false
            newCollectionForSelection = false
        }
    }
    LaunchedEffect(bookmarkSort, state.referencePoint) {
        if (bookmarkSort == BookmarkSort.Nearest && state.referencePoint == null) {
            bookmarkSort = BookmarkSort.Newest
        }
    }
    val resetSelection = {
        batchSubmitting = false
        selectingBookmarks = false
        selectedBookmarkKeys = emptySet()
        pickingCollectionForBookmarks = false
        newCollectionForSelection = false
    }
    SystemBack(enabled = pickingCollectionForBookmarks || selectingBookmarks || (!openedDirectly && (open != null || bookmarksOpen))) {
        when {
            pickingCollectionForBookmarks -> {
                pickingCollectionForBookmarks = false
            }

            selectingBookmarks -> {
                resetSelection()
            }

            else -> {
                openList = null
                bookmarksOpen = false
            }
        }
    }
    // Here, not in the overview, which leaves while a page is open: back finds it where it was.
    val overviewScroll = rememberLazyListState()
    // Opening one page drops the other, also a collection kept from a restored screen.
    val openBookmarks = {
        openList = null
        confirmDeleteUri = null
        editingListUri = null
        bookmarksOpen = true
    }
    val openCollection = { uri: String ->
        bookmarksOpen = false
        resetSelection()
        confirmDeleteUri = null
        editingListUri = null
        openList = uri
        openFor = state.take
    }
    val snackbars = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    // A message about one page's file ("… in this collection …") is not about the next page.
    LaunchedEffect(openList, bookmarksOpen) { snackbars.currentSnackbarData?.dismiss() }
    LaunchedEffect(messages) {
        messages.collect { text ->
            snackbars.makeRoom()
            snackbars.showSnackbar(text, duration = SnackbarDuration.Short)
        }
    }
    LaunchedEffect(writeMessages) {
        writeMessages.collect { message -> launch { snackbars.showWriteMessage(message) } }
    }
    // The open page's places as a file, and what the message after the share says; null on the
    // overview, which lists collections too, and where no place has a point.
    val share: (() -> PlacesGpx?)? =
        when {
            open != null && open.items.any { collectionPoint(it, open, state) != null } -> {
                { collectionGpx(open, state) }
            }

            open == null && bookmarksOpen && !selectingBookmarks && state.places.any { it.point != null } -> {
                { bookmarksGpx(state.places) }
            }

            else -> {
                null
            }
        }
    val shareFile = onShareFile.takeIf { share != null }
    val shareCooldown = rememberShareCooldown(open?.uri to bookmarksOpen)
    val deleting = open?.takeIf { confirmDeleteUri == it.uri }
    if (deleting != null && onDeleteList != null) {
        DeleteCollectionDialog(
            list = deleting,
            onConfirm = {
                confirmDeleteUri = null
                onDeleteList(deleting)
                if (openedDirectly) onBack() else openList = null
            },
            onDismiss = { confirmDeleteUri = null },
        )
    }
    val selectedItems =
        remember(state.places, state.points, selectedBookmarkKeys) {
            state.places
                .filter { BookmarkKey(it.place, it.kept) in selectedBookmarkKeys }
                .map { row ->
                    BookmarkActionTarget(
                        kept = row.kept,
                        target =
                            WriteTarget(
                                uri = row.place,
                                name = row.name ?: state.names[row.place],
                                point = row.point ?: state.points[row.place] ?: geoLinkPoint(row.place),
                                pointPage = row.pointPage,
                            ),
                        savedAt = row.savedAt,
                    )
                }
        }
    if (newCollectionForSelection && pickingCollectionForBookmarks && onCreateListWithPlaces != null) {
        NewCollectionPage(
            keptChoices = state.keptChoices,
            defaultKept = state.defaultKept,
            placeCount = selectedItems.map { it.target.uri }.distinct().size,
            submitting = batchSubmitting,
            onCreate = { name, description, kept ->
                batchSubmitting = true
                onCreateListWithPlaces(selectedItems.map { it.target }, name, description, kept) { accepted ->
                    batchSubmitting = false
                    if (accepted) resetSelection()
                }
            },
            onClose = { newCollectionForSelection = false },
        )
        return
    }
    if (newCollectionOpen && onCreateList != null) {
        NewCollectionPage(
            keptChoices = state.keptChoices,
            defaultKept = state.defaultKept,
            onCreate = { name, description, kept ->
                onCreateList(name, description, kept)
                focusNewRow = true
                newCollectionOpen = false
            },
            onClose = {
                focusNewRow = true
                newCollectionOpen = false
            },
        )
        return
    }
    val editing = open?.takeIf { editingListUri == it.uri }
    if (editing != null && updateListWithCover != null) {
        EditCollectionPage(
            list = editing,
            state = state,
            onClose = { editingListUri = null },
            photos = photos,
            onSaveWithCover = { revision, newCover ->
                updateListWithCover(editing, revision, newCover)
                editingListUri = null
            },
        )
        return
    }
    val inBookmarksPage = open == null && bookmarksOpen
    Scaffold(
        snackbarHost = { SnackbarHost(snackbars) },
        topBar = {
            // Capped and centred with the list, so on a tablet the back arrow and the share button
            // sit over the rows, not at the screen's edges.
            PageBar(
                maxWidth = PageWidth,
                title = {
                    PageBarTitle(
                        when {
                            pickingCollectionForBookmarks -> {
                                val n = selectedItems.size
                                if (n == 1) "Add 1 place to collection" else "Add $n places to collection"
                            }

                            inBookmarksPage && selectingBookmarks -> {
                                if (selectedBookmarkKeys.isEmpty()) "Select bookmarks" else "${selectedBookmarkKeys.size} selected"
                            }

                            else -> {
                                open?.name
                                    ?: when {
                                        openedDirectly && initialCollection != null -> "Collection"
                                        bookmarksOpen -> BOOKMARKED_PLACES
                                        else -> "Bookmarks"
                                    }
                            }
                        },
                        modifier = Modifier.semantics { heading() },
                    )
                },
                navigationIcon = {
                    when {
                        pickingCollectionForBookmarks -> {
                            IconButton(onClick = { pickingCollectionForBookmarks = false }) {
                                Icon(AppIcons.ArrowBack, contentDescription = "Back")
                            }
                        }

                        inBookmarksPage && selectingBookmarks -> {
                            IconButton(onClick = resetSelection) {
                                Icon(AppIcons.Close, contentDescription = "Cancel selection")
                            }
                        }

                        else -> {
                            IconButton(
                                onClick = {
                                    when {
                                        openedDirectly -> onBack()
                                        open != null -> openList = null
                                        bookmarksOpen -> bookmarksOpen = false
                                        else -> onBack()
                                    }
                                },
                            ) {
                                Icon(AppIcons.ArrowBack, contentDescription = "Back")
                            }
                        }
                    }
                },
                actions = {
                    if (pickingCollectionForBookmarks) return@PageBar
                    if (inBookmarksPage && selectingBookmarks) {
                        val visibleKeys = shownBookmarks.map { BookmarkKey(it.row.place, it.row.kept) }.toSet()
                        val allVisibleSelected = visibleKeys.isNotEmpty() && visibleKeys.all { it in selectedBookmarkKeys }
                        if (visibleKeys.isNotEmpty()) {
                            TextButton(
                                onClick = {
                                    selectedBookmarkKeys =
                                        if (allVisibleSelected) {
                                            selectedBookmarkKeys - visibleKeys
                                        } else {
                                            selectedBookmarkKeys + visibleKeys
                                        }
                                },
                            ) {
                                Text(if (allVisibleSelected) "Clear" else "Select all")
                            }
                        }
                        return@PageBar
                    }
                    if (inBookmarksPage && canManageBookmarks && state.places.isNotEmpty()) {
                        TextButton(onClick = { selectingBookmarks = true }) {
                            Text("Select")
                        }
                    }
                    // The file icon, as OsmAnd and CoMaps export a favourites group as a file
                    // from its list: the places for another map app, a watch or a GPS unit. Only on the
                    // Bookmarked places page and a collection's, and only when a place has a point: a
                    // control is shown only when it works.
                    if (shareFile != null && share != null) {
                        IconButton(onClick = {
                            shareCooldown.runNow {
                                // Written on the tap, not on each recomposition: a few hundred waypoints at most.
                                val gpx = share() ?: return@runNow false
                                shareFile(gpx.file)
                                val leftOut = if (open != null) collectionLeftOutText(gpx.leftOut) else bookmarksLeftOutText(gpx.leftOut)
                                leftOut?.let { text ->
                                    // Until dismissed: the share sheet covers it and the user may be in
                                    // the other app for a while, so a timed one would be gone unseen.
                                    scope.launch {
                                        snackbars.currentSnackbarData?.dismiss()
                                        snackbars.showSnackbar(text, withDismissAction = true, duration = SnackbarDuration.Indefinite)
                                    }
                                }
                                true
                            }
                        }) {
                            Icon(
                                AppIcons.ExportFile,
                                contentDescription = if (open != null) "Share collection as GPX file" else "Share bookmarks as GPX file",
                            )
                        }
                    }
                    if (open != null && updateListWithCover != null && (open.kept == Kept.Phone || state.signedIn)) {
                        IconButton(onClick = { editingListUri = open.uri }) {
                            Icon(AppIcons.Edit, contentDescription = "Edit collection")
                        }
                    }
                    if (open != null && onDeleteList != null && (open.kept == Kept.Phone || state.signedIn)) {
                        IconButton(onClick = { confirmDeleteUri = open.uri }) {
                            Icon(AppIcons.Delete, contentDescription = "Delete collection")
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (inBookmarksPage && selectingBookmarks && !pickingCollectionForBookmarks && selectedItems.isNotEmpty()) {
                BookmarksSelectionBar(
                    enabled = !batchSubmitting,
                    onAddToCollection =
                        onAddManyToList?.let {
                            { pickingCollectionForBookmarks = true }
                        },
                    onRemove =
                        onRemoveMany?.let { remove ->
                            {
                                batchSubmitting = true
                                remove(selectedItems) { accepted ->
                                    batchSubmitting = false
                                    if (accepted) resetSelection()
                                }
                            }
                        },
                )
            }
        },
    ) { barsPadding ->
        PageColumnBox(barsPadding) { padding ->
            when {
                pickingCollectionForBookmarks && onAddManyToList != null -> {
                    AddBookmarksToCollectionPage(
                        state = state,
                        selectedPlaces = selectedItems.map { it.target.uri }.toSet(),
                        submitting = batchSubmitting,
                        padding = padding,
                        onSelectList = { list ->
                            batchSubmitting = true
                            onAddManyToList(selectedItems.map { it.target }, list) { accepted ->
                                batchSubmitting = false
                                if (accepted) resetSelection()
                            }
                        },
                        onNewList = onCreateListWithPlaces?.let { { newCollectionForSelection = true } },
                    )
                }

                open != null -> {
                    CollectionPage(
                        open,
                        state,
                        padding,
                        onOpen,
                        onRemoveFromList = onRemoveFromList,
                        onShowOnMap = onShowOnMap,
                        onShareText = onShareText,
                    )
                }

                openedDirectly && initialCollection != null -> {
                    if (state.refreshing) {
                        LazyColumn(contentPadding = padding, modifier = Modifier.widthIn(max = PageWidth).fillMaxWidth()) {
                            item(key = "refreshing") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                        }
                    }
                }

                bookmarksOpen -> {
                    BookmarkedPlacesPage(
                        state = state,
                        shown = shownBookmarks,
                        kinds = availableBookmarkKinds,
                        sort = bookmarkSort,
                        onSortChange = { bookmarkSort = it },
                        kindFilter = bookmarkKindFilter,
                        onKindFilterChange = { bookmarkKindFilter = it },
                        query = bookmarkQuery,
                        onQueryChange = { bookmarkQuery = it },
                        selecting = selectingBookmarks,
                        selectedKeys = selectedBookmarkKeys,
                        canSelect = canManageBookmarks,
                        onToggleSelect = { key ->
                            selectedBookmarkKeys =
                                if (key in selectedBookmarkKeys) selectedBookmarkKeys - key else selectedBookmarkKeys + key
                        },
                        onStartSelect = { key ->
                            selectingBookmarks = true
                            selectedBookmarkKeys = selectedBookmarkKeys + key
                        },
                        padding = padding,
                        onOpen = onOpen,
                        onShowOnMap =
                            onShowBookmarksOnMap?.let { showOnMap ->
                                {
                                    showOnMap(
                                        BookmarksMapRequest(
                                            sort = bookmarkSort,
                                            kindFilter = bookmarkKindFilter,
                                            query = bookmarkQuery,
                                            referencePoint = state.referencePoint,
                                        ),
                                    )
                                }
                            },
                    )
                }

                else -> {
                    BookmarksOverview(
                        state,
                        padding,
                        overviewScroll,
                        openBookmarks,
                        openCollection,
                        focusNewRow = focusNewRow,
                        onNewRowFocusTaken = { focusNewRow = false },
                        onNewList = onCreateList?.let { { newCollectionOpen = true } },
                    )
                }
            }
        }
    }
}

/**
 * Whether the account was taken again in this run of the app after [openFor], the take the open
 * collection was last kept or opened for ([now] the current one): signed out and in again, also with
 * the same account, while the page was in the back stack under the Account page. A run does not know
 * the takes of an earlier one, so when Android stops the app during a sign-in in Pubky Ring after a
 * sign-out, this is false and the page waits for the read as a restored one does.
 */
private fun retaken(
    openFor: AccountTake?,
    now: AccountTake?,
): Boolean = now != null && openFor != null && openFor.run == now.run && openFor != now

/** [BookmarkKey] set in saved state: flat list of place and kept name pairs. */
private val BookmarkKeySetSaver =
    listSaver<Set<BookmarkKey>, String>(
        save = { keys -> keys.flatMap { listOf(it.place, it.kept.name) } },
        restore = { raw ->
            raw
                .chunked(2)
                .mapNotNull { pair ->
                    if (pair.size != 2) return@mapNotNull null
                    Kept.entries.firstOrNull { it.name == pair[1] }?.let { kept -> BookmarkKey(pair[0], kept) }
                }.toSet()
        },
    )

/** [AccountTake] in saved state: not saved when null. */
internal val AccountTakeSaver =
    Saver<AccountTake?, LongArray>(
        save = { take -> take?.let { longArrayOf(it.run, it.number.toLong()) } },
        restore = {
            if (it.size != 2) return@Saver null
            val number = it[1]
            if (number !in 0L..Int.MAX_VALUE.toLong()) return@Saver null
            AccountTake(it[0], number.toInt())
        },
    )

/** The row and the page title for the user's bookmarks, as pubky.app's Bookmarks card names its posts. */
internal const val BOOKMARKED_PLACES = "Bookmarked places"

private const val NO_BOOKMARKS_HINT = "Places you bookmark show here. Tap Bookmark on a place's page."

private const val NO_BOOKMARKS_SIGN_IN_HINT =
    "Bookmarks are kept on your homeserver. Sign in, or choose Phone only in Settings → What is stored online to keep them on this phone."

private const val NO_BOOKMARKS_ROW = "None yet. Tap Bookmark on a place's page."

private const val NO_BOOKMARKS_SIGN_IN_ROW = "None yet. Sign in to bookmark, or choose Phone only in Settings."

private const val NO_COLLECTIONS_HOMESERVER =
    "Collections are kept on your homeserver. Choose Phone only in Settings → What is stored online to keep them on this phone."

private const val EMPTY_COLLECTION_HOMESERVER =
    "No places in it yet. Sign in to add places from a place's page, or choose Phone only in Settings → What is stored online."

/**
 * The lines a place's or collection's name takes in a row of the Bookmarks and Account pages before
 * it ends in "…". On one line, 200 % font cut "OpenStreetMap relation 1682248" to "OpenStreetMap
 * relation…", so two places the phone knows no name for read the same; Google Maps' saved lists
 * wrap a name to two lines too.
 */
internal const val ROW_LINES = 2

/**
 * The lines of what and where a bookmarked place is ("Supermarket · Bahnhofbrücke 1, 8001 Zürich").
 * At 200 % font it breaks after the kind, and on two lines the street that tells two Coops apart
 * was the part cut off.
 */
internal const val SUMMARY_LINES = 3

/**
 * The Bookmarks page: one row for the bookmarks (how many, how many still wait to be sent), then the
 * collections. Without bookmarks the row says how to make one and opens nothing: an empty page would
 * be a tap for nothing.
 */
@Composable
private fun BookmarksOverview(
    state: SavedScreenState,
    padding: PaddingValues,
    scroll: LazyListState,
    onOpenBookmarks: () -> Unit,
    onOpenList: (uri: String) -> Unit,
    focusNewRow: Boolean = false,
    onNewRowFocusTaken: () -> Unit = {},
    onNewList: (() -> Unit)? = null,
) {
    val listsKept = pageKept(state.lists.map { it.kept })
    LazyColumn(state = scroll, contentPadding = padding, modifier = Modifier.widthIn(max = PageWidth).fillMaxWidth()) {
        if (state.refreshing) item(key = "refreshing") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        item(key = "bookmarks") {
            val empty = state.places.isEmpty()
            val emptyRowSummary = if (state.signedIn || state.bookmarksOnPhone) NO_BOOKMARKS_ROW else NO_BOOKMARKS_SIGN_IN_ROW
            // Without bookmarks the row only says how to make one: no chevron, no tap.
            ListRow(
                title = BOOKMARKED_PLACES,
                summary = if (empty) emptyRowSummary else bookmarksFacts(state.places),
                end = if (empty) RowEnd.None else RowEnd.Page,
                icon = AppIcons.Bookmark,
                onClick = if (empty) null else onOpenBookmarks,
                onClickLabel = "Open bookmarks",
                titleMaxLines = ROW_LINES,
            )
        }
        item(key = "lists-title") { SectionHeader("Your collections") }
        if (onNewList != null) {
            item(key = "new-collection") {
                NewCollectionRow(
                    takeFocus = focusNewRow,
                    onFocusTaken = onNewRowFocusTaken,
                    onOpen = onNewList,
                )
            }
        }
        if (state.lists.isEmpty()) {
            item(key = "lists-empty") {
                val hint =
                    when {
                        onNewList != null -> {
                            "Collections you make show here."
                        }

                        state.signedIn || state.listsOnPhone -> {
                            "Collections you make show here. Tap Add to collection on a place's page."
                        }

                        else -> {
                            NO_COLLECTIONS_HOMESERVER
                        }
                    }
                PageIntro(hint)
            }
        }
        if (listsKept != null) item(key = "lists-kept") { KeptPageLine(listsKept, state.lists.any { it.kept != listsKept }) }
        items(state.lists, key = { "list:${it.uri}" }) { list ->
            val rowKept = list.kept.takeIf { it != listsKept }
            val facts = rowFactsText(list.placesText, list.pending)
            ListRow(
                title = list.name,
                summary = null,
                end = RowEnd.Page,
                icon = if (list.coverImage == null) AppIcons.SavedList else null,
                leading =
                    if (list.coverImage != null) {
                        { CollectionCoverThumbnail(list.coverImage, state.coverFiles, state.nexusServers) }
                    } else {
                        null
                    },
                leadingWidth = if (list.coverImage != null) COLLECTION_THUMBNAIL_SIZE else 0.dp,
                supportingTexts = listOfNotNull(list.description, facts),
                onClick = { onOpenList(list.uri) },
                onClickLabel = "Open collection",
                titleMaxLines = ROW_LINES,
                supporting = {
                    Column {
                        // Under the name, as pubky.app's collection cards show it: two lines here, so a
                        // long one does not push the next collection away; all of it on its page.
                        list.description?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                        RowFacts(list.placesText, rowKept, list.pending)
                    }
                },
            )
        }
        if (!state.signedIn) {
            item(key = "signed-out") {
                PageIntro("Sign in to see the bookmarks and collections you keep on your homeserver.")
            }
        }
    }
}

/**
 * How many places are bookmarked and how many of them wait to be sent ("5 places · 1 not sent yet"),
 * counted as the bookmarks page lists them.
 */
internal fun bookmarksFacts(places: List<SavedRow>): String {
    val count = places.size
    val pending = places.count { it.pending }
    val total = if (count == 1) "1 place" else "$count places"
    return if (pending == 0) total else "$total · $pending not sent yet"
}

/** The bookmarked places, with sort (Newest, Nearest, Name), kind and text filters, and multi-select. */
@Composable
private fun BookmarkedPlacesPage(
    state: SavedScreenState,
    shown: List<BookmarkRowItem>,
    kinds: List<String>,
    sort: BookmarkSort,
    onSortChange: (BookmarkSort) -> Unit,
    kindFilter: String?,
    onKindFilterChange: (String?) -> Unit,
    query: String,
    onQueryChange: (String) -> Unit,
    selecting: Boolean,
    selectedKeys: Set<BookmarkKey>,
    canSelect: Boolean,
    onToggleSelect: (BookmarkKey) -> Unit,
    onStartSelect: (BookmarkKey) -> Unit,
    padding: PaddingValues,
    onOpen: (place: String, name: String?) -> Unit,
    onShowOnMap: (() -> Unit)? = null,
) {
    val placesToTellApart = remember(state.places) { rowsToTellApart(state.places.map { RowText(it.place, it.name, it.summary) }) }
    val kept = pageKept(state.places.map { it.kept })
    var sortMenuOpen by remember { mutableStateOf(false) }
    val distanceUnit = currentDistanceUnit
    LazyColumn(contentPadding = padding, modifier = Modifier.widthIn(max = PageWidth).fillMaxWidth()) {
        if (state.refreshing) item(key = "refreshing") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        // Removed on another device while the page is open: the page stays and says how to add one.
        if (state.places.isEmpty()) {
            val hint = if (state.signedIn || state.bookmarksOnPhone) NO_BOOKMARKS_HINT else NO_BOOKMARKS_SIGN_IN_HINT
            item(key = "places-empty") { PageIntro(hint) }
            return@LazyColumn
        }
        item(key = "bookmarks-controls") {
            Column(
                verticalArrangement = Arrangement.spacedBy(Space.xs),
                modifier = Modifier.padding(top = Space.xs, bottom = Space.xs),
            ) {
                OutlinedSingleLineField(
                    value = query,
                    onValueChange = onQueryChange,
                    placeholder = { Text("Filter bookmarks") },
                    leadingIcon = { Icon(AppIcons.Search, contentDescription = null) },
                    trailingIcon =
                        if (query.isNotEmpty()) {
                            {
                                IconButton(onClick = { onQueryChange("") }) {
                                    Icon(AppIcons.Cancel, contentDescription = "Clear filter")
                                }
                            }
                        } else {
                            null
                        },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = Space.lg),
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(Space.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = Space.lg),
                ) {
                    Box {
                        FilterChip(
                            selected = sort != BookmarkSort.Newest,
                            onClick = { sortMenuOpen = true },
                            label = { Text("Sort: ${sort.label}") },
                            trailingIcon = { LabelIcon(AppIcons.ExpandMore) },
                        )
                        AppDropdownMenu(
                            expanded = sortMenuOpen,
                            onDismissRequest = { sortMenuOpen = false },
                        ) {
                            BookmarkSort.entries.forEach { option ->
                                val enabled = option != BookmarkSort.Nearest || state.referencePoint != null
                                DropdownMenuItem(
                                    text = {
                                        if (option == BookmarkSort.Nearest && state.referencePoint == null) {
                                            Text("${option.label} (no location yet)")
                                        } else {
                                            Text(option.label)
                                        }
                                    },
                                    enabled = enabled,
                                    leadingIcon =
                                        if (sort == option) {
                                            { Icon(AppIcons.Check, contentDescription = null) }
                                        } else {
                                            null
                                        },
                                    onClick = {
                                        sortMenuOpen = false
                                        onSortChange(option)
                                    },
                                )
                            }
                        }
                    }
                    if (kinds.size >= 2) {
                        kinds.forEach { kind ->
                            val picked = kindFilter == kind
                            FilterChip(
                                selected = picked,
                                onClick = { onKindFilterChange(if (picked) null else kind) },
                                label = { Text(kind) },
                            )
                        }
                    }
                }
                if (!selecting && onShowOnMap != null && shown.any { it.point != null }) {
                    FilledTonalButton(
                        onClick = onShowOnMap,
                        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                        modifier = Modifier.padding(horizontal = Space.lg),
                    ) {
                        LabelIcon(AppIcons.Place)
                        Spacer(Modifier.width(Space.sm))
                        Text("Show on map")
                    }
                }
            }
        }
        if (kept != null) item(key = "kept") { KeptPageLine(kept, state.places.any { it.kept != kept }) }
        if (shown.isEmpty()) {
            item(key = "filter-empty") {
                Column(modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.md)) {
                    Text("No bookmarks match your filter.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(
                        onClick = {
                            onQueryChange("")
                            onKindFilterChange(null)
                        },
                    ) {
                        Text("Clear filters")
                    }
                }
            }
        } else {
            items(shown, key = { "place:${it.row.kept}:${it.row.place}" }) { item ->
                val row = item.row
                val key = BookmarkKey(row.place, row.kept)
                val where =
                    whereText(row.place, item.point)
                        .takeIf { RowText(row.place, row.name, row.summary).key() in placesToTellApart }
                val distance =
                    if (sort == BookmarkSort.Nearest) {
                        item.distanceMeters?.let { formatDistance(it, distanceUnit) }
                    } else {
                        null
                    }
                val line = listOfNotNull(distance, savedLine(row.summary, where)).joinToString(" · ").ifEmpty { null }
                PlaceRow(
                    row = row,
                    line = line,
                    kept = row.kept.takeIf { it != kept },
                    selecting = selecting,
                    selected = key in selectedKeys,
                    canSelect = canSelect,
                    onToggleSelect = { onToggleSelect(key) },
                    onStartSelect = { onStartSelect(key) },
                    onOpen = onOpen,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookmarksSelectionBar(
    enabled: Boolean = true,
    onAddToCollection: (() -> Unit)?,
    onRemove: (() -> Unit)?,
) {
    Surface(tonalElevation = 3.dp) {
        Column(modifier = Modifier.fillMaxWidth()) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxWidth().navigationBarsPadding(),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Space.sm),
                    verticalArrangement = Arrangement.spacedBy(Space.xs),
                    modifier =
                        Modifier
                            .widthIn(max = PageWidth)
                            .fillMaxWidth()
                            .padding(horizontal = Space.lg, vertical = Space.sm),
                ) {
                    if (onAddToCollection != null) {
                        FilledTonalButton(onClick = onAddToCollection, enabled = enabled) {
                            LabelIcon(AppIcons.AddToList)
                            Spacer(Modifier.width(Space.xs))
                            Text("Add to collection")
                        }
                    }
                    if (onRemove != null) {
                        OutlinedButton(
                            onClick = onRemove,
                            enabled = enabled,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        ) {
                            LabelIcon(AppIcons.Delete)
                            Spacer(Modifier.width(Space.xs))
                            Text("Remove")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AddBookmarksToCollectionPage(
    state: SavedScreenState,
    selectedPlaces: Set<String>,
    submitting: Boolean,
    padding: PaddingValues,
    onSelectList: (OwnList) -> Unit,
    onNewList: (() -> Unit)?,
) {
    val visibleLists = state.lists.filter { state.signedIn || it.kept == Kept.Phone }
    val listsKept = pageKept(visibleLists.map { it.kept })
    val canCreateNew = selectedPlaces.size <= OwnList.MAX_LIST_ITEMS
    LazyColumn(contentPadding = padding, modifier = Modifier.widthIn(max = PageWidth).fillMaxWidth()) {
        if (onNewList != null) {
            item(key = "new-collection") {
                NewCollectionRow(
                    takeFocus = false,
                    onFocusTaken = {},
                    onOpen = onNewList,
                    enabled = canCreateNew && !submitting,
                    summary =
                        if (!canCreateNew) {
                            "A collection holds at most ${OwnList.MAX_LIST_ITEMS} places (${selectedPlaces.size} selected)."
                        } else {
                            null
                        },
                )
            }
        }
        if (visibleLists.isEmpty()) {
            item(key = "no-lists") {
                PageIntro(
                    if (onNewList != null) {
                        "No collections yet. Create one above."
                    } else {
                        "No collections yet."
                    },
                )
            }
        }
        if (listsKept != null) {
            item(key = "lists-kept") { KeptPageLine(listsKept, visibleLists.any { it.kept != listsKept }) }
        }
        items(visibleLists, key = { "pick:${it.uri}" }) { list ->
            val room = (OwnList.MAX_LIST_ITEMS - list.items.size - list.otherItems).coerceAtLeast(0)
            val existing = list.items.toSet()
            val toAddCount = selectedPlaces.count { it !in existing }
            val fits = !list.full && toAddCount <= room
            val enabled = fits && !submitting
            ListRow(
                title = list.name,
                summary = null,
                end = RowEnd.None,
                icon = AppIcons.SavedList,
                onClick =
                    if (enabled) {
                        { onSelectList(list) }
                    } else {
                        null
                    },
                onClickLabel = "Add to ${list.name}",
                titleMaxLines = ROW_LINES,
                enabled = enabled,
                supporting = {
                    Column {
                        list.description?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                        if (list.full) {
                            val fullText =
                                if (list.otherItems > 0) {
                                    "Full: ${list.placesText} and ${list.otherItemsText}"
                                } else {
                                    "Full: ${list.items.size} of ${OwnList.MAX_LIST_ITEMS} places"
                                }
                            RowFacts(fullText, list.kept.takeIf { it != listsKept }, list.pending)
                        } else {
                            val roomText =
                                when {
                                    !fits && room == 1 -> "only room for 1 more"
                                    !fits -> "only room for $room more"
                                    room == 1 -> "room for 1 more"
                                    else -> "room for $room more"
                                }
                            RowFacts("${list.placesText} · $roomText", list.kept.takeIf { it != listsKept }, list.pending)
                        }
                    }
                },
            )
        }
    }
}

/**
 * One collection's page: all of its description, where it is kept and how many places it holds, then
 * its places (a tap opens one on the map) and a line for the items that are not places. Its name is
 * the top bar's title, as Google Maps' list page puts the list's name at the top.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CollectionPage(
    list: OwnList,
    state: SavedScreenState,
    padding: PaddingValues,
    onOpen: (place: String, name: String?) -> Unit,
    onRemoveFromList: ((place: String, name: String?, list: OwnList) -> Unit)? = null,
    onShowOnMap: ((list: OwnList) -> Unit)? = null,
    onShareText: ((String) -> Unit)? = null,
) {
    val names = list.items.associateWith { list.names[it] ?: state.names[it] }
    val entriesToTellApart = rowsToTellApart(list.items.map { RowText(it, names[it], state.summaries[it]) })
    val canRemove = onRemoveFromList != null && (list.kept == Kept.Phone || state.signedIn)
    val canShowOnMap = onShowOnMap != null && list.items.any { collectionPoint(it, list, state) != null }
    val canShare = onShareText != null && list.items.isNotEmpty()
    LazyColumn(contentPadding = padding, modifier = Modifier.widthIn(max = PageWidth).fillMaxWidth()) {
        if (state.refreshing) item(key = "refreshing") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        item(key = "about") {
            Column(
                verticalArrangement = Arrangement.spacedBy(Space.sm),
                modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.sm),
            ) {
                if (list.coverImage != null) {
                    CollectionCoverBanner(
                        coverImage = list.coverImage,
                        coverFiles = state.coverFiles,
                        nexusServers = state.nexusServers,
                        contentDescription = "${list.name} cover photo",
                    )
                }
                list.description?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
                CollectionFacts(list)
                if (canShowOnMap || canShare) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Space.sm),
                        verticalArrangement = Arrangement.spacedBy(Space.xs),
                    ) {
                        if (canShowOnMap) {
                            FilledTonalButton(
                                onClick = { onShowOnMap(list) },
                                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                            ) {
                                LabelIcon(AppIcons.Place)
                                Spacer(Modifier.width(Space.sm))
                                Text("Show on map")
                            }
                        }
                        if (canShare) {
                            OutlinedButton(
                                onClick = { onShareText(collectionShareText(list, state)) },
                                contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                            ) {
                                LabelIcon(AppIcons.Share)
                                Spacer(Modifier.width(Space.sm))
                                Text("Share")
                            }
                        }
                    }
                }
            }
        }
        if (list.items.isEmpty()) {
            val hint =
                if (state.signedIn || state.listsOnPhone) {
                    "No places in it yet. Tap Add to collection on a place's page."
                } else {
                    EMPTY_COLLECTION_HOMESERVER
                }
            item(key = "empty") { PageIntro(hint) }
        }
        // Keyed by position: a collection made elsewhere may hold the same link twice, and two equal keys crash the list.
        itemsIndexed(list.items, key = { index, _ -> "item:$index" }) { _, place ->
            val name = names[place]
            val summary = state.summaries[place]
            val where =
                whereText(place, collectionPoint(place, list, state)).takeIf {
                    RowText(place, name, summary).key() in
                        entriesToTellApart
                }
            val line = savedLine(summary, where)
            val note = list.notes[place]
            ListItem(
                headlineContent = { Text(name ?: placeText(place), maxLines = ROW_LINES, overflow = TextOverflow.Ellipsis) },
                supportingContent =
                    if (line != null || note != null) {
                        {
                            Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                                if (line != null) Text(line, maxLines = SUMMARY_LINES, overflow = TextOverflow.Ellipsis)
                                if (note != null) {
                                    Text(
                                        note,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = NOTE_PREVIEW_LINES,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    } else {
                        null
                    },
                leadingContent = { Icon(AppIcons.Place, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                trailingContent =
                    if (canRemove) {
                        {
                            IconButton(onClick = { onRemoveFromList(place, name, list) }) {
                                Icon(
                                    AppIcons.Close,
                                    contentDescription = "Remove ${name ?: placeText(place)} from ${list.name}",
                                )
                            }
                        }
                    } else {
                        null
                    },
                modifier = Modifier.clickable { onOpen(place, name) },
            )
        }
        // Another app's posts or profiles in the collection (pubky.app shares the folder): counted, not listed.
        if (list.otherItems > 0) {
            item(key = "others") {
                val why = if (list.otherItems == 1) "it is not a place" else "they are not places"
                PageIntro("${list.otherItemsText} not shown: $why.")
            }
        }
    }
}

/** Where a collection is kept (with a plain sentence) and how many places it holds ("Public · 2 places"). */
@Composable
private fun CollectionFacts(list: OwnList) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        KeptLine(list.kept) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (list.pending) {
                    TextIcon(AppIcons.Schedule, contentDescription = null, size = PendingIconSize)
                    Spacer(Modifier.width(Space.xs))
                }
                Text(rowFactsText(list.placesText, list.pending))
            }
        }
        Text(
            list.kept.explanation,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DeleteCollectionDialog(
    list: OwnList,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val where =
        if (list.kept == Kept.Phone) {
            "This removes the collection from this phone. Bookmarked places stay bookmarked."
        } else {
            "This deletes the collection from your homeserver. Bookmarked places stay bookmarked."
        }
    val extra =
        if (list.otherItems > 0) {
            "\n\nIt also holds ${list.otherItemsText} from other Pubky apps, which will be removed too."
        } else {
            ""
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete “${list.name}”?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(where + extra)
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Delete", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

/**
 * A bookmarked place: its name, what and where it is, and a mark only where it differs from the page:
 * kept elsewhere than the page's line says ([kept], null when as the page says), or not sent yet.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PlaceRow(
    row: SavedRow,
    line: String?,
    kept: Kept?,
    selecting: Boolean = false,
    selected: Boolean = false,
    canSelect: Boolean = false,
    onToggleSelect: () -> Unit = {},
    onStartSelect: () -> Unit = {},
    onOpen: (place: String, name: String?) -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val interactionModifier =
        when {
            selecting -> {
                Modifier.toggleable(
                    value = selected,
                    role = Role.Checkbox,
                    onValueChange = { onToggleSelect() },
                )
            }

            canSelect -> {
                Modifier
                    .combinedClickable(
                        onClick = { onOpen(row.place, row.name) },
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onStartSelect()
                        },
                    ).semantics {
                        customActions =
                            listOf(
                                CustomAccessibilityAction("Select") {
                                    onStartSelect()
                                    true
                                },
                            )
                    }
            }

            else -> {
                Modifier.clickable { onOpen(row.place, row.name) }
            }
        }
    ListItem(
        headlineContent = { Text(row.name ?: placeText(row.place), maxLines = ROW_LINES, overflow = TextOverflow.Ellipsis) },
        supportingContent =
            if (line != null || kept != null || row.pending) {
                {
                    Column {
                        // Above the mark, as a map app's saved list puts what and where a place is under its name.
                        if (line != null) Text(line, maxLines = SUMMARY_LINES, overflow = TextOverflow.Ellipsis)
                        if (kept != null || row.pending) RowFacts(null, kept, row.pending)
                    }
                }
            } else {
                null
            },
        leadingContent =
            if (selecting) {
                { Checkbox(checked = selected, onCheckedChange = null) }
            } else {
                { Icon(AppIcons.Bookmark, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            },
        modifier = interactionModifier,
    )
}

/**
 * A row's facts and marks: [facts] ("2 places"), the badge of where it is kept when that differs
 * from the page ([kept] not null), and the clock of what waits to be sent ([pending]).
 */
@Composable
private fun RowFacts(
    facts: String?,
    kept: Kept?,
    pending: Boolean,
) {
    val text: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (pending) {
                TextIcon(AppIcons.Schedule, contentDescription = null, size = PendingIconSize)
                Spacer(Modifier.width(Space.xs))
            }
            Text(rowFactsText(facts, pending))
        }
    }
    when {
        kept != null && (facts != null || pending) -> KeptLine(kept, text = text)
        kept != null -> KeptBadge(kept)
        else -> text()
    }
}

/** A row's facts in words: "2 places", "2 places · not sent yet", "Not sent yet". */
internal fun rowFactsText(
    facts: String?,
    pending: Boolean,
): String = listOfNotNull(facts, "not sent yet".takeIf { pending }).joinToString(" · ").replaceFirstChar { it.uppercase() }

/** The clock beside "Not sent yet", in sp so it grows with the text. */
private val PendingIconSize = 16.sp

/**
 * Where a page's rows are kept, said once at its top: the badge and its sentence. With [others],
 * some rows are kept elsewhere and carry their own badge.
 */
@Composable
private fun KeptPageLine(
    kept: Kept,
    others: Boolean,
) {
    KeptLine(kept, Modifier.padding(horizontal = Space.lg, vertical = Space.sm)) {
        PageIntro(keptPageText(kept, others), padding = PaddingValues(0.dp))
    }
}

/**
 * Where more than half of a page's rows are kept ([kept]), which the page then says once
 * ([keptPageText]) so that only the other rows carry a badge. Null when no kind holds most of them
 * (two collections, one public and one on the phone: each keeps its own badge) or the page has none.
 */
internal fun pageKept(kept: List<Kept>): Kept? =
    kept
        .groupingBy { it }
        .eachCount()
        .entries
        .firstOrNull { it.value * 2 > kept.size }
        ?.key

/** The sentence beside the page's badge; with [others], rows kept elsewhere say so. */
internal fun keptPageText(
    kept: Kept,
    others: Boolean,
): String {
    val where =
        when (kept) {
            Kept.Phone -> "Kept only on this phone."
            Kept.Private -> "Kept on your homeserver, not public."
            Kept.Public -> "Public: anyone can read them."
        }
    return if (others) where.removeSuffix(".") + ", unless a row says otherwise." else where
}

/** A row's place, name and summary, as [rowsToTellApart] compares rows. */
internal data class RowText(
    val place: String,
    val name: String?,
    val summary: String?,
) {
    /** What tells this row from another: its place, then its name and summary compared as [sameName] does. */
    internal fun key(): Triple<String, String?, String?> = Triple(place, sameName(name), sameName(summary))
}

/**
 * The rows among [rows] ([RowText.key]) that need [whereText] under their name: another place has the
 * same name and the row's summary does not tell them apart, because the row has none or the other
 * place has the same one. Two Coops on different streets are told apart by their summaries; a Coop
 * with a summary and one without by the bare one's point (the other's summary tells it already, and
 * the bare row would otherwise have no line at all); two with the same summary or none by both points.
 * A place kept twice (on the phone and on the homeserver) is one place; a place without a name shows
 * its link and is never one.
 */
internal fun rowsToTellApart(rows: List<RowText>): Set<Triple<String, String?, String?>> {
    val named = rows.map { it.key() }.filter { it.second != null }.distinct()
    val byName = named.groupBy { it.second }
    return named
        .filter { (place, name, summary) ->
            byName.getValue(name).any { (otherPlace, _, otherSummary) ->
                otherPlace != place && (summary == null || otherSummary == summary)
            }
        }.toSet()
}

/** A name as the eye compares two rows: case and the spaces around it do not tell places apart. */
internal fun sameName(name: String?): String? = name?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

/**
 * The line under a row's name: what and where the place is ("Café · Napfgasse 4, 8001 Zürich"), then
 * [where] when the row needs it to be told apart from a same-named one; null when there is neither.
 */
internal fun savedLine(
    summary: String?,
    where: String?,
): String? = listOfNotNull(summary, where).joinToString(" · ").ifEmpty { null }

/**
 * Where a place is, for a row its name and summary do not tell from another place ([rowsToTellApart]): its point ("47.37689,
 * 8.54169"), else its link in words. The point is what tells two Coops with no stored address apart.
 */
internal fun whereText(
    place: String,
    point: GeoPoint?,
): String = point?.let { "${formatCoordinate(it.lat)}, ${formatCoordinate(it.lon)}" } ?: placeText(place)

/**
 * A place's link in words: "OpenStreetMap node 270803095", "47.37687, 8.54169". It is a row's name only
 * for a place whose name is not known, and the line under a shared name only when its point is not
 * known: a named place shows its name alone, as map apps' saved lists do, because the link is the
 * app's reference, not something the user reads.
 */
internal fun placeText(place: String): String {
    val osm = Regex("^https://www\\.openstreetmap\\.org/(node|way|relation)/(\\d+)$").matchEntire(place)
    if (osm != null) return "OpenStreetMap ${osm.groupValues[1]} ${osm.groupValues[2]}"
    if (place.startsWith("geo:")) {
        return place
            .removePrefix("geo:")
            .substringBefore('?')
            .substringBefore(';')
            .replace(",", ", ")
    }
    return place.removePrefix("https://").removePrefix("http://").removePrefix("www.")
}
