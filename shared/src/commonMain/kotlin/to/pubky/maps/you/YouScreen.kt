package to.pubky.maps.you

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.Connection
import to.pubky.maps.account.ProfileAvatar
import to.pubky.maps.account.Signer
import to.pubky.maps.account.shortPubkyId
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DataKind
import to.pubky.maps.config.Service
import to.pubky.maps.config.StorageChoice
import to.pubky.maps.map.UpdateDot
import to.pubky.maps.map.settingsLabel
import to.pubky.maps.place.TYPED_POSTS_DELETE_NOT_ALLOWED_LINE
import to.pubky.maps.routes.HIDDEN_PRIVATE_ROUTES_LINE
import to.pubky.maps.routes.RouteMiniMap
import to.pubky.maps.routes.SAVED_ROUTES_EMPTY_HINT
import to.pubky.maps.routes.SavedRoute
import to.pubky.maps.routes.SavedRouteMessage
import to.pubky.maps.routes.savedRouteFactsText
import to.pubky.maps.routes.showSavedRouteMessage
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.typed.TypedContent
import to.pubky.maps.typed.TypedPostView
import to.pubky.maps.typed.toDraftSummary
import to.pubky.maps.typedPostsGrant
import to.pubky.maps.ui.AppDropdownMenu
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.ListRow
import to.pubky.maps.ui.PageBar
import to.pubky.maps.ui.PageBarTitle
import to.pubky.maps.ui.PageColumnBox
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.PageWidth
import to.pubky.maps.ui.RowEnd
import to.pubky.maps.ui.SectionHeader
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TextIcon
import to.pubky.maps.ui.currentDistanceUnit
import to.pubky.maps.write.COLLECTION_THUMBNAIL_SIZE
import to.pubky.maps.write.CollectionCoverThumbnail
import to.pubky.maps.write.Kept
import to.pubky.maps.write.KeptBadge
import to.pubky.maps.write.KeptLine
import to.pubky.maps.write.NewCollectionPage
import to.pubky.maps.write.NewCollectionRow
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.OwnPost
import to.pubky.maps.write.PhotoInput
import to.pubky.maps.write.ROW_LINES
import to.pubky.maps.write.RowText
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.write.TypedKind
import to.pubky.maps.write.WriteMessage
import to.pubky.maps.write.listStorageChoices
import to.pubky.maps.write.placeText
import to.pubky.maps.write.rowFactsText
import to.pubky.maps.write.rowsToTellApart
import to.pubky.maps.write.savedLine
import to.pubky.maps.write.showWriteMessage
import to.pubky.maps.write.title
import to.pubky.maps.write.whereText
import kotlin.time.Clock

/** How many items each section of the You page shows before a "See all" / "Show all" control. */
internal const val YOU_PREVIEW_ITEMS = 3

/** How many tags the You page's tag cloud shows before "Show all N tags". */
internal const val YOU_TAG_CLOUD_PREVIEW = 12

/** Sign-in value proposition shown on You while signed out. */
const val SIGN_IN_ADDS_LINE =
    "Keep bookmarks, collections, posts and tags on your homeserver across devices."

/** Plain rule shown under Posts on You so users know non-place Pubky posts stay out. */
const val PLACE_POSTS_ONLY_LINE =
    "Only things about places show here; other Pubky posts are not shown."

/** Shown under Posts on You while earlier posts are not yet listed from the homeserver. */
const val EARLIER_POSTS_ON_PLACES_LINE =
    "Posts and photos sent earlier are on their places' pages."

private const val BOOKMARKS_EMPTY_SIGNED_IN = "Places you bookmark show here. Tap Bookmark on a place's page."
private const val BOOKMARKS_EMPTY_PHONE_ONLY = "Places you bookmark on this phone show here. Tap Bookmark on a place's page."
private const val BOOKMARKS_EMPTY_HOMESERVER =
    "Bookmarks are kept on your homeserver. Choose Phone only in Settings → What is stored online to keep them on this phone."
private const val COLLECTIONS_EMPTY_WITH_CREATE = "Collections you make show here."
private const val COLLECTIONS_EMPTY_PLACE_PAGE = "Collections you make show here. Tap Add to collection on a place's page."
private const val COLLECTIONS_EMPTY_HOMESERVER =
    "Collections are kept on your homeserver. Choose Phone only in Settings → What is stored online to keep them on this phone."

private val ACCOUNT_AVATAR_SIZE = 48.dp
private val ROUTE_PREVIEW_SIZE = 48.dp
private val POST_PREVIEW_THUMB_SIZE = 48.dp
internal val PENDING_ICON_SIZE = 16.sp
internal const val SUPPORTING_MAX_LINES = 3

/** One bookmarked place shown on the You page. */
data class YouBookmarkItem(
    val place: String,
    val title: String,
    val supporting: String?,
    val kept: Kept,
    val pending: Boolean = false,
)

/** One post, photo or typed post written about a place. */
data class YouPostItem(
    val place: String,
    val placeName: String,
    val text: String,
    val at: Long,
    val photo: Boolean = false,
    val pending: Boolean = false,
    val typedKindTitle: String? = null,
    val typedKind: TypedKind? = null,
    val uri: String? = null,
    val photoFiles: List<String> = emptyList(),
    val photoAttachments: List<String> = emptyList(),
    val hasText: Boolean = true,
    val canDelete: Boolean = false,
    val canEdit: Boolean = false,
    val attachmentAlts: List<String?> = emptyList(),
    val rawPost: OwnPost? = null,
    val localFiles: Map<String, String> = emptyMap(),
) {
    val editableText: String get() = if (hasText) text else ""
    val isRating: Boolean get() = typedKind == TypedKind.Rating || (typedKind == null && typedKindTitle != null && rawPost == null)

    /** A `maps` typed post (payment, condition, facts or find): deleted as a typed post, not as a place post. */
    val isMapsTyped: Boolean get() = typedKind != null && !isRating
}

/** One tag put on a place. */
data class YouTagItem(
    val place: String,
    val placeName: String,
    val label: String,
    val pending: Boolean = false,
)

/** One tagged place shown inside a [YouTagGroup]'s places page. */
data class YouTagPlace(
    val place: String,
    val placeName: String,
    val supporting: String?,
    val pending: Boolean = false,
)

/** One tag in the You page's tag cloud, grouping every place the user gave [label]. */
data class YouTagGroup(
    val label: String,
    val places: List<YouTagPlace>,
    val hasPending: Boolean = places.any { it.pending },
) {
    /** How many places carry this tag. */
    val count: Int get() = places.size
}

/** Everything shown on the You page: Profile, Bookmarks, Collections, Posts, Routes and Tags. */
data class YouUiState(
    val account: AccountState = AccountState.SignedOut(),
    val bookmarks: List<YouBookmarkItem> = emptyList(),
    val collections: List<OwnList> = emptyList(),
    val posts: List<YouPostItem> = emptyList(),
    val postsKnown: Boolean = false,
    val nexusServers: List<String> = emptyList(),
    val offline: Boolean = false,
    val busy: Boolean = false,
    val routes: List<SavedRoute> = emptyList(),
    val showRouteStorageBadges: Boolean = false,
    val privateRoutesHidden: Boolean = false,
    val tags: List<YouTagItem> = emptyList(),
    val tagCloud: List<YouTagGroup> = emptyList(),
    val tagsKnown: Boolean = true,
    val pendingWrites: Int = 0,
    val refreshing: Boolean = false,
    val keptChoices: List<Kept> = Kept.entries.toList(),
    val defaultKept: Kept = Kept.Private,
    val coverFiles: Map<String, String> = emptyMap(),
    /** Whether Bookmarks stay on this phone only (no sign-in needed to bookmark a place). */
    val bookmarksOnPhone: Boolean = false,
    /** Whether Collections default to this phone only (no sign-in needed for Add to collection). */
    val listsOnPhone: Boolean = false,
)

/** Builds [YouUiState] from [account], phone/cached [own] data, [typedIndex], and [savedRoutes], without network waits. */
fun youUiState(
    account: AccountState,
    own: OwnData,
    placeLabel: (String) -> String,
    refreshing: Boolean = false,
    settings: AppSettings? = null,
    savedRoutes: List<SavedRoute> = emptyList(),
    typedIndex: List<TypedPostView> = emptyList(),
    privateRoutesHidden: Boolean = false,
): YouUiState {
    val signedOutOrEnding = account !is AccountState.SignedIn || account.signingOut
    val visibleSaved =
        if (signedOutOrEnding) {
            own.saved.filter { it.kept == Kept.Phone }
        } else {
            own.saved
        }
    val orderedSaved =
        visibleSaved.sortedWith(
            compareByDescending<to.pubky.maps.write.SavedEntry> { it.pending }
                .thenByDescending { it.savedAt }
                .thenBy { it.kept != Kept.Phone },
        )
    val rowTexts =
        orderedSaved.map { entry ->
            RowText(entry.place, entry.name ?: own.names[entry.place], entry.summary ?: own.summaries[entry.place])
        }
    val toTellApart = rowsToTellApart(rowTexts)
    val bookmarks =
        orderedSaved.zip(rowTexts).map { (entry, rowText) ->
            val title = entry.name ?: own.names[entry.place] ?: placeText(entry.place)
            val where = whereText(entry.place, entry.point ?: own.points[entry.place]).takeIf { rowText.key() in toTellApart }
            YouBookmarkItem(
                place = entry.place,
                title = title,
                supporting = savedLine(entry.summary ?: own.summaries[entry.place], where),
                kept = entry.kept,
                pending = entry.pending,
            )
        }
    val visibleLists =
        if (signedOutOrEnding) {
            own.lists.filter { it.kept == Kept.Phone }
        } else {
            own.lists
        }
    val collections =
        visibleLists.sortedWith(
            compareByDescending<OwnList> { it.pending }
                .thenByDescending { collectionRecencyKey(it.uri) },
        )
    val posts =
        if (signedOutOrEnding) {
            emptyList()
        } else {
            val viewer = account.user.publicKey
            val seenTypedUris = own.typedPosts.mapNotNull { it.uri }.toSet()
            // As on the place page: `maps` typed posts can be deleted unless the sign-in is known not to allow them.
            val mapsTypedDeletable = typedPostsGrant(account) != TypedPostsGrant.NotAllowed
            val sessionTyped =
                own.typedPosts
                    .filter { it.uri == null || it.uri !in own.deletedTypedPosts }
                    .filter { settings?.typedPosts == true || it.draft is TypedDraft.Rating }
                    .map { typed ->
                        YouPostItem(
                            place = typed.place,
                            placeName = placeLabel(typed.place),
                            text = typed.summary.ifEmpty { typed.kind.title },
                            at = typed.at,
                            photo = false,
                            pending = typed.uri == null,
                            typedKindTitle = typed.kind.title,
                            typedKind = typed.kind,
                            uri = typed.uri,
                            canDelete = typed.uri != null && (typed.draft is TypedDraft.Rating || mapsTypedDeletable),
                        )
                    }
            val indexedTyped =
                typedIndex
                    .filter { post ->
                        post.author == viewer &&
                            post.uri !in own.deletedTypedPosts &&
                            post.uri !in seenTypedUris &&
                            (settings?.typedPosts == true || post.content is TypedContent.Rating)
                    }.map { post ->
                        val kind = post.content.kind
                        YouPostItem(
                            place = post.parent,
                            placeName = placeLabel(post.parent),
                            text = post.content.toDraftSummary().ifEmpty { kind.title },
                            at = post.createdAt,
                            photo = false,
                            pending = false,
                            typedKindTitle = kind.title,
                            typedKind = kind,
                            uri = post.uri,
                            canDelete = post.content is TypedContent.Rating || mapsTypedDeletable,
                        )
                    }
            (
                own.posts.map { post ->
                    val trimmed = post.text.trim()
                    val count = maxOf(post.photoFiles.size, post.attachments.size)
                    val body =
                        trimmed.ifEmpty {
                            if (count > 0) {
                                if (count == 1) "1 photo" else "$count photos"
                            } else {
                                "Post"
                            }
                        }
                    YouPostItem(
                        place = post.place,
                        placeName = placeLabel(post.place),
                        text = body,
                        at = post.at,
                        photo = post.isPhoto,
                        pending = post.pending,
                        uri = post.uri,
                        photoFiles = post.photoFiles,
                        photoAttachments = post.attachments,
                        hasText = trimmed.isNotEmpty(),
                        canDelete = post.uri != null && !post.pending,
                        canEdit = post.uri != null && !post.pending && (!post.isPhoto || post.attachments.isNotEmpty()),
                        attachmentAlts = post.attachmentAlts,
                        rawPost = post,
                        localFiles = post.localFiles,
                    )
                } + sessionTyped + indexedTyped
            ).sortedByDescending { it.at }
        }
    val orderedTags =
        if (signedOutOrEnding) {
            emptyList()
        } else {
            val pending = own.tags.filter { it.pending }.asReversed()
            val synced = own.tags.filterNot { it.pending }
            (pending + synced).distinctBy { it.place to it.label }
        }
    val tags =
        orderedTags.map { tag ->
            YouTagItem(
                place = tag.place,
                placeName = placeLabel(tag.place),
                label = tag.label,
                pending = tag.pending,
            )
        }
    val tagCloud =
        orderedTags
            .groupBy { it.label }
            .map { (label, groupTags) ->
                val groupRows =
                    groupTags.map { tag ->
                        RowText(tag.place, own.names[tag.place], own.summaries[tag.place])
                    }
                val groupToTellApart = rowsToTellApart(groupRows)
                val places =
                    groupTags.zip(groupRows).map { (tag, rowText) ->
                        val title = own.names[tag.place] ?: placeLabel(tag.place)
                        val where =
                            whereText(tag.place, own.points[tag.place])
                                .takeIf { rowText.key() in groupToTellApart }
                        YouTagPlace(
                            place = tag.place,
                            placeName = title,
                            supporting = savedLine(own.summaries[tag.place], where),
                            pending = tag.pending,
                        )
                    }
                YouTagGroup(label = label, places = places)
            }.sortedWith(compareByDescending<YouTagGroup> { it.count }.thenByDescending { it.hasPending })
    val tagsKnown =
        when (account) {
            AccountState.Loading -> false
            is AccountState.SignedIn -> account.signingOut || own.known
            is AccountState.SignedOut, is AccountState.SigningIn, is AccountState.Unavailable -> true
        }
    val keptChoices = listStorageChoices(settings, signedIn = !signedOutOrEnding)
    val preferred = settings?.let { Kept.of(it.storage(DataKind.Lists)) } ?: Kept.Private
    val defaultKept = if (preferred in keptChoices) preferred else Kept.Phone
    val bookmarksOnPhone = settings?.storage(DataKind.SavedPlaces) == StorageChoice.PhoneOnly
    val listsOnPhone = settings?.storage(DataKind.Lists) == StorageChoice.PhoneOnly
    return YouUiState(
        account = account,
        bookmarks = bookmarks,
        collections = collections,
        posts = posts,
        postsKnown = !signedOutOrEnding && own.postsKnown,
        nexusServers =
            settings
                ?.servers
                ?.get(Service.Nexus)
                ?.map { it.url }
                .orEmpty(),
        offline = !signedOutOrEnding && (own.offline || account.connection == Connection.Offline),
        busy = !signedOutOrEnding && own.busy,
        routes = savedRoutes,
        showRouteStorageBadges = !signedOutOrEnding && settings?.typedPosts == true,
        privateRoutesHidden = !signedOutOrEnding && settings?.typedPosts != true && privateRoutesHidden,
        tags = tags,
        tagCloud = tagCloud,
        tagsKnown = tagsKnown,
        pendingWrites = if (signedOutOrEnding) 0 else own.pending,
        refreshing = refreshing,
        keptChoices = keptChoices,
        defaultKept = defaultKept,
        coverFiles = own.collectionCovers,
        bookmarksOnPhone = bookmarksOnPhone,
        listsOnPhone = listsOnPhone,
    )
}

private fun collectionRecencyKey(uri: String): String = uri.substringAfterLast('/').removePrefix(OwnList.PHONE_PREFIX)

/**
 * Stable item keys for [YouPostItem] lists: confirmed posts key by their unique URI so filtering or
 * adding/removing items keeps photo fallback state and scroll anchors intact, while pending items
 * (`uri == null`) disambiguate only identical tuples.
 */
internal fun postRowKeys(posts: List<YouPostItem>): List<String> {
    val seen = HashMap<String, Int>(posts.size)
    return posts.map { item ->
        val base =
            if (item.uri != null) {
                "uri:${item.uri}"
            } else {
                "pending:${item.place}:${item.at}:${item.typedKind?.key ?: "social"}:${item.text}"
            }
        val count = seen[base] ?: 0
        seen[base] = count + 1
        if (count == 0) base else "$base#$count"
    }
}

/**
 * The "You" page: everything that belongs to the user on this phone and on their homeserver in one
 * place — Profile, Bookmarks, Collections, Posts and Tags — drawn from local data first
 * and usable offline or signed out, with Settings on the top bar's gear.
 */
@Composable
fun YouScreen(
    state: YouUiState,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAccount: (() -> Unit)? = null,
    onOpenPlace: ((place: String) -> Unit)? = null,
    onOpenAllBookmarks: (() -> Unit)? = null,
    onOpenCollection: ((uri: String) -> Unit)? = null,
    onOpenAllCollections: (() -> Unit)? = null,
    onCreateCollection: ((name: String, description: String, kept: Kept) -> Unit)? = null,
    onOpenRoute: ((id: String) -> Unit)? = null,
    onOpenAllRoutes: (() -> Unit)? = null,
    onOpenAllPosts: (() -> Unit)? = null,
    onEditPost: ((EditPostSubmission, (Boolean) -> Unit) -> Unit)? = null,
    onDeletePost: ((YouPostItem) -> Unit)? = null,
    photos: PhotoInput? = null,
    maxPhotoAttachments: Int? = null,
    photoLocationsPublic: Boolean = false,
    writeMessages: Flow<WriteMessage> = emptyFlow(),
    routeMessages: Flow<SavedRouteMessage> = emptyFlow(),
    updateReady: Boolean = false,
    nowMillis: Long = Clock.System.now().toEpochMilliseconds(),
    timeZone: TimeZone = TimeZone.currentSystemDefault(),
) {
    val account = state.account
    val signedIn = account as? AccountState.SignedIn
    val signingOut = signedIn?.signingOut == true
    val isSignedInActive = signedIn != null && !signingOut
    val openPlace = onOpenPlace.takeUnless { signingOut }
    val editPost = onEditPost.takeUnless { signingOut }
    val deletePost = onDeletePost.takeUnless { signingOut }
    var showAllPosts by rememberSaveable { mutableStateOf(false) }
    var showAllTags by rememberSaveable { mutableStateOf(false) }
    var selectedTagLabel by rememberSaveable { mutableStateOf<String?>(null) }
    var newCollectionOpen by rememberSaveable { mutableStateOf(false) }
    var editingPostUri by rememberSaveable { mutableStateOf<String?>(null) }
    var savingEdit by remember { mutableStateOf(false) }
    var deletingPostUri by rememberSaveable { mutableStateOf<String?>(null) }
    var focusNewRow by remember { mutableStateOf(false) }
    val scroll = rememberLazyListState()
    val tagCloud = state.tagCloud
    val selectedTag = if (signingOut) null else selectedTagLabel?.let { label -> tagCloud.firstOrNull { it.label == label } }
    LaunchedEffect(tagCloud, selectedTagLabel, state.tagsKnown, signingOut) {
        if (signingOut || (state.tagsKnown && selectedTagLabel != null && tagCloud.none { it.label == selectedTagLabel })) {
            selectedTagLabel = null
        }
    }
    LaunchedEffect(isSignedInActive) {
        if (!isSignedInActive) {
            editingPostUri = null
            savingEdit = false
            deletingPostUri = null
        }
    }
    val showSpinner = state.refreshing || signedIn?.refreshing == true || signedIn?.signingOut == true
    val snackbars = remember { SnackbarHostState() }
    LaunchedEffect(writeMessages) {
        writeMessages.collect { message -> launch { snackbars.showWriteMessage(message) } }
    }
    LaunchedEffect(routeMessages) {
        routeMessages.collectLatest { message ->
            snackbars.currentSnackbarData?.dismiss()
            snackbars.showSavedRouteMessage(message)
        }
    }
    if (newCollectionOpen && onCreateCollection != null) {
        NewCollectionPage(
            keptChoices = state.keptChoices,
            defaultKept = state.defaultKept,
            onCreate = { name, description, kept ->
                onCreateCollection(name, description, kept)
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
    if (selectedTag != null) {
        TagPlacesPage(
            group = selectedTag,
            onOpenPlace = openPlace,
            onBack = { selectedTagLabel = null },
        )
        return
    }

    val editingPost = editingPostUri?.let { uri -> state.posts.firstOrNull { it.uri == uri && it.canEdit } }
    LaunchedEffect(editingPost) {
        if (editingPost == null) savingEdit = false
    }
    if (editingPost != null && editPost != null) {
        EditPostPage(
            item = editingPost,
            nexusServers = state.nexusServers,
            onSave = { submission ->
                if (!savingEdit) {
                    savingEdit = true
                    editPost(submission) { queued ->
                        if (editingPostUri == submission.item.uri) {
                            savingEdit = false
                            if (queued) editingPostUri = null
                        }
                    }
                }
            },
            onClose = {
                if (!savingEdit) editingPostUri = null
            },
            photos = photos,
            maxPhotoAttachments = maxPhotoAttachments,
            saving = savingEdit,
            snackbars = snackbars,
            photoLocationsPublic = photoLocationsPublic,
        )
        return
    }

    val deletingPost = deletingPostUri?.let { uri -> state.posts.firstOrNull { it.uri == uri && it.canDelete } }
    if (deletingPost != null && deletePost != null) {
        DeletePostDialog(
            isRating = deletingPost.isRating,
            hasPhotos = deletingPost.photo,
            isMapsTyped = deletingPost.isMapsTyped,
            onConfirm = {
                deletingPostUri = null
                deletePost(deletingPost)
            },
            onDismiss = { deletingPostUri = null },
        )
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbars) },
        topBar = {
            PageBar(
                maxWidth = PageWidth,
                title = { PageBarTitle("You", modifier = Modifier.semantics { heading() }) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(AppIcons.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    Box {
                        IconButton(onClick = onOpenSettings) {
                            Icon(AppIcons.Settings, contentDescription = settingsLabel(updateReady))
                        }
                        if (updateReady) {
                            UpdateDot(
                                ringColor = TopAppBarDefaults.topAppBarColors().containerColor,
                                modifier = Modifier.align(Alignment.TopEnd).padding(top = Space.xs, end = Space.xs),
                            )
                        }
                    }
                },
            )
        },
    ) { barsPadding ->
        PageColumnBox(barsPadding) { columnPadding ->
            LazyColumn(
                state = scroll,
                contentPadding = columnPadding,
                modifier = Modifier.widthIn(max = PageWidth).fillMaxWidth(),
            ) {
                if (showSpinner) {
                    item(key = "progress") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                }
                item(key = "profile") {
                    ProfileHeaderRow(
                        account = account,
                        pendingWrites = state.pendingWrites,
                        onOpenAccount = onOpenAccount,
                    )
                }

                item(key = "bookmarks-header") { SectionHeader("Bookmarks (${state.bookmarks.size})") }
                if (state.bookmarks.isEmpty()) {
                    item(key = "bookmarks-empty") {
                        PageIntro(
                            when {
                                isSignedInActive -> BOOKMARKS_EMPTY_SIGNED_IN
                                state.bookmarksOnPhone -> BOOKMARKS_EMPTY_PHONE_ONLY
                                else -> BOOKMARKS_EMPTY_HOMESERVER
                            },
                        )
                    }
                } else {
                    items(state.bookmarks.take(YOU_PREVIEW_ITEMS), key = { "bm:${it.kept}:${it.place}" }) { item ->
                        BookmarkPreviewRow(
                            item = item,
                            showPhoneBadge = isSignedInActive && item.kept == Kept.Phone,
                            onClick = openPlace?.let { open -> { open(item.place) } },
                        )
                    }
                    if (onOpenAllBookmarks != null) {
                        item(key = "bookmarks-all") {
                            ListRow(
                                title =
                                    if (state.bookmarks.size > YOU_PREVIEW_ITEMS) {
                                        "See all ${state.bookmarks.size} bookmarks"
                                    } else {
                                        "All bookmarks"
                                    },
                                summary = null,
                                end = RowEnd.Page,
                                icon = AppIcons.BookmarkBorder,
                                onClick = onOpenAllBookmarks,
                                onClickLabel = "Open bookmarks",
                            )
                        }
                    }
                }

                item(key = "collections-header") { SectionHeader("Collections (${state.collections.size})") }
                if (onCreateCollection != null) {
                    item(key = "collections-new") {
                        NewCollectionRow(
                            takeFocus = focusNewRow,
                            onFocusTaken = { focusNewRow = false },
                            onOpen = { newCollectionOpen = true },
                        )
                    }
                }
                if (state.collections.isEmpty()) {
                    item(key = "collections-empty") {
                        val hint =
                            when {
                                onCreateCollection != null -> COLLECTIONS_EMPTY_WITH_CREATE
                                isSignedInActive || state.listsOnPhone -> COLLECTIONS_EMPTY_PLACE_PAGE
                                else -> COLLECTIONS_EMPTY_HOMESERVER
                            }
                        PageIntro(hint)
                    }
                } else {
                    items(state.collections.take(YOU_PREVIEW_ITEMS), key = { "col:${it.uri}" }) { collection ->
                        CollectionPreviewRow(
                            collection = collection,
                            coverFiles = state.coverFiles,
                            nexusServers = state.nexusServers,
                            onClick = onOpenCollection?.let { open -> { open(collection.uri) } },
                        )
                    }
                    if (state.collections.size > YOU_PREVIEW_ITEMS && onOpenAllCollections != null) {
                        item(key = "collections-all") {
                            ListRow(
                                title = "See all ${state.collections.size} collections",
                                summary = null,
                                end = RowEnd.Page,
                                icon = AppIcons.SavedList,
                                onClick = onOpenAllCollections,
                                onClickLabel = "Open collections",
                            )
                        }
                    }
                }

                item(key = "posts-header") {
                    SectionHeader(if (!isSignedInActive || state.postsKnown) "Posts (${state.posts.size})" else "Posts")
                }
                if (state.posts.isEmpty()) {
                    item(key = "posts-empty") {
                        PageIntro(
                            when {
                                !isSignedInActive -> "Posts and photos about places are kept on your homeserver."
                                state.postsKnown -> "No posts about places yet. $PLACE_POSTS_ONLY_LINE"
                                else -> "$EARLIER_POSTS_ON_PLACES_LINE $PLACE_POSTS_ONLY_LINE"
                            },
                        )
                    }
                } else {
                    val shownPosts =
                        if (onOpenAllPosts == null && showAllPosts) {
                            state.posts
                        } else {
                            state.posts.take(YOU_PREVIEW_ITEMS)
                        }
                    // As on the place page and You → Posts: say why a sent typed post has no Delete.
                    if (shownPosts.any { it.isMapsTyped && it.uri != null && !it.canDelete }) {
                        item(key = "posts-typed-not-allowed") { PageIntro(TYPED_POSTS_DELETE_NOT_ALLOWED_LINE) }
                    }
                    val postKeys = postRowKeys(shownPosts)
                    itemsIndexed(shownPosts, key = { idx, _ -> postKeys[idx] }) { _, item ->
                        PostPreviewRow(
                            item = item,
                            nexusServers = state.nexusServers,
                            nowMillis = nowMillis,
                            timeZone = timeZone,
                            onClick = openPlace?.let { open -> { open(item.place) } },
                            onEdit =
                                if (item.canEdit && editPost != null && item.uri != null) {
                                    { editingPostUri = item.uri }
                                } else {
                                    null
                                },
                            onDelete =
                                if (item.canDelete && deletePost != null && item.uri != null) {
                                    { deletingPostUri = item.uri }
                                } else {
                                    null
                                },
                        )
                    }
                    if (onOpenAllPosts != null) {
                        item(key = "posts-all") {
                            ListRow(
                                title =
                                    if (state.posts.size > YOU_PREVIEW_ITEMS) {
                                        "See all ${state.posts.size} posts"
                                    } else {
                                        "All posts"
                                    },
                                summary = null,
                                end = RowEnd.Page,
                                icon = AppIcons.Post,
                                onClick = onOpenAllPosts,
                                onClickLabel = "Open posts",
                            )
                        }
                    } else if (state.posts.size > YOU_PREVIEW_ITEMS) {
                        item(key = "posts-more") {
                            TextButton(
                                onClick = { showAllPosts = !showAllPosts },
                                modifier = Modifier.padding(horizontal = Space.lg),
                            ) {
                                Text(if (showAllPosts) "Show fewer" else "Show all")
                            }
                        }
                    }
                    item(key = "posts-note") {
                        PageIntro(
                            if (state.postsKnown) {
                                PLACE_POSTS_ONLY_LINE
                            } else {
                                "$EARLIER_POSTS_ON_PLACES_LINE $PLACE_POSTS_ONLY_LINE"
                            },
                        )
                    }
                }

                item(key = "routes-header") { SectionHeader("Routes (${state.routes.size})") }
                if (state.routes.isEmpty()) {
                    item(key = "routes-empty") {
                        PageIntro(if (state.privateRoutesHidden) HIDDEN_PRIVATE_ROUTES_LINE else SAVED_ROUTES_EMPTY_HINT)
                    }
                } else {
                    items(state.routes.take(YOU_PREVIEW_ITEMS), key = { "route:${it.id}" }) { route ->
                        RoutePreviewRow(
                            route = route,
                            showStorageBadges = state.showRouteStorageBadges,
                            onClick = onOpenRoute?.let { open -> { open(route.id) } },
                        )
                    }
                    if (onOpenAllRoutes != null) {
                        item(key = "routes-all") {
                            ListRow(
                                title =
                                    if (state.routes.size > YOU_PREVIEW_ITEMS) {
                                        "See all ${state.routes.size} routes"
                                    } else {
                                        "All routes"
                                    },
                                summary = null,
                                end = RowEnd.Page,
                                icon = AppIcons.Route,
                                onClick = onOpenAllRoutes,
                                onClickLabel = "Open routes",
                            )
                        }
                    }
                    if (state.privateRoutesHidden) {
                        item(key = "routes-hidden") { PageIntro(HIDDEN_PRIVATE_ROUTES_LINE) }
                    }
                }

                item(key = "tags-header") { SectionHeader("Tags (${tagCloud.size})") }
                if (tagCloud.isEmpty()) {
                    item(key = "tags-empty") {
                        PageIntro(
                            if (isSignedInActive) "No tags yet." else "Tags on places are kept on your homeserver.",
                        )
                    }
                } else {
                    val shownTags = if (showAllTags) tagCloud else tagCloud.take(YOU_TAG_CLOUD_PREVIEW)
                    item(key = "tags-cloud") {
                        TagCloud(
                            groups = shownTags,
                            maxCount = tagCloud.maxOf { it.count },
                            onSelectTag = { selectedTagLabel = it },
                        )
                    }
                    if (tagCloud.size > YOU_TAG_CLOUD_PREVIEW) {
                        item(key = "tags-more") {
                            TextButton(
                                onClick = { showAllTags = !showAllTags },
                                modifier = Modifier.padding(horizontal = Space.lg),
                            ) {
                                Text(if (showAllTags) "Show fewer" else "Show all ${tagCloud.size} tags")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileHeaderRow(
    account: AccountState,
    pendingWrites: Int,
    onOpenAccount: (() -> Unit)?,
) {
    when (account) {
        is AccountState.SignedIn -> {
            val canOpenAccount = onOpenAccount != null && !account.signingOut
            val shortId = shortPubkyId(account.user.publicKey)
            val note =
                when {
                    account.connection == Connection.Offline -> {
                        "Your homeserver can't be reached. Showing this phone's copy."
                    }

                    account.connection == Connection.Connecting -> {
                        "Connecting to your homeserver…"
                    }

                    pendingWrites > 0 -> {
                        "$pendingWrites waiting to send"
                    }

                    else -> {
                        null
                    }
                }
            ListRow(
                title = account.user.name ?: "No profile name",
                summary = null,
                end = if (canOpenAccount) RowEnd.Page else RowEnd.None,
                leading = { ProfileAvatar(account.user, size = ACCOUNT_AVATAR_SIZE) },
                leadingWidth = ACCOUNT_AVATAR_SIZE,
                supportingTexts = listOfNotNull(note),
                supportingMonospaceTexts = listOf(shortId),
                supporting = {
                    Column {
                        Text(
                            shortId,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.semantics { contentDescription = "Pubky ID ${account.user.publicKey}" },
                        )
                        if (note != null) Text(note)
                    }
                },
                onClick = if (canOpenAccount) onOpenAccount else null,
                onClickLabel = "Account",
                titleMaxLines = ROW_LINES,
            )
        }

        is AccountState.SigningIn -> {
            ListRow(
                title = "Signing in…",
                summary =
                    if (account.signer == Signer.PubkyPassport) {
                        "Waiting for Pubky Passport"
                    } else {
                        "Waiting for Pubky Ring"
                    },
                end = RowEnd.Page,
                icon = AppIcons.AccountCircle,
                onClick = onOpenAccount,
                onClickLabel = "Account",
                titleMaxLines = ROW_LINES,
            )
        }

        AccountState.Loading -> {
            ListRow(
                title = "Profile",
                summary = "Signing you in…",
                end = RowEnd.Page,
                icon = AppIcons.AccountCircle,
                onClick = onOpenAccount,
                onClickLabel = "Account",
                titleMaxLines = ROW_LINES,
            )
        }

        is AccountState.SignedOut -> {
            ListRow(
                title = "Sign in",
                summary = null,
                supportingTexts = listOfNotNull(account.notice, SIGN_IN_ADDS_LINE),
                supporting = {
                    Column {
                        account.notice?.let { Text(it) }
                        Text(SIGN_IN_ADDS_LINE)
                    }
                },
                end = RowEnd.Page,
                icon = AppIcons.AccountCircle,
                onClick = onOpenAccount,
                onClickLabel = "Sign in",
                titleMaxLines = ROW_LINES,
            )
        }

        is AccountState.Unavailable -> {
            ListRow(
                title = "Profile",
                summary = "Sign-in is not available on this phone. Places kept on this phone work here.",
                end = RowEnd.Page,
                icon = AppIcons.AccountCircle,
                onClick = onOpenAccount,
                onClickLabel = "Account",
                titleMaxLines = ROW_LINES,
            )
        }
    }
}

@Composable
private fun BookmarkPreviewRow(
    item: YouBookmarkItem,
    showPhoneBadge: Boolean,
    onClick: (() -> Unit)?,
) {
    ListItem(
        headlineContent = { Text(item.title, maxLines = ROW_LINES, overflow = TextOverflow.Ellipsis) },
        supportingContent =
            if (item.supporting != null || showPhoneBadge || item.pending) {
                {
                    Column {
                        item.supporting?.let { Text(it, maxLines = SUPPORTING_MAX_LINES, overflow = TextOverflow.Ellipsis) }
                        if (showPhoneBadge || item.pending) {
                            KeptAndPendingRow(
                                facts = null,
                                kept = if (showPhoneBadge) item.kept else null,
                                pending = item.pending,
                            )
                        }
                    }
                }
            } else {
                null
            },
        leadingContent = { Icon(AppIcons.Bookmark, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    )
}

@Composable
private fun CollectionPreviewRow(
    collection: OwnList,
    coverFiles: Map<String, String>,
    nexusServers: List<String>,
    onClick: (() -> Unit)?,
) {
    val facts = rowFactsText(collection.placesText, collection.pending)
    ListRow(
        title = collection.name,
        summary = null,
        end = if (onClick != null) RowEnd.Page else RowEnd.None,
        icon = if (collection.coverImage == null) AppIcons.SavedList else null,
        leading =
            if (collection.coverImage != null) {
                { CollectionCoverThumbnail(collection.coverImage, coverFiles, nexusServers) }
            } else {
                null
            },
        leadingWidth = if (collection.coverImage != null) COLLECTION_THUMBNAIL_SIZE else 0.dp,
        supportingTexts = listOfNotNull(collection.description, facts),
        onClick = onClick,
        onClickLabel = "Open collection",
        titleMaxLines = ROW_LINES,
        supporting = {
            Column {
                collection.description?.let { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                KeptAndPendingRow(facts = collection.placesText, kept = collection.kept, pending = collection.pending)
            }
        },
    )
}

@Composable
private fun PostPreviewRow(
    item: YouPostItem,
    nexusServers: List<String>,
    nowMillis: Long,
    timeZone: TimeZone,
    onClick: (() -> Unit)?,
    onEdit: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    val line = item.typedKindTitle?.takeUnless { it == item.text }?.let { "$it · ${item.text}" } ?: item.text
    val dateLine = postAgeText(item.at, nowMillis, timeZone)
    val firstAttachment = item.photoAttachments.firstOrNull()
    val localThumb = (firstAttachment?.let { item.localFiles[it] } ?: item.photoFiles.firstOrNull())?.let { "file://$it" }
    val remoteThumb = if (localThumb == null) firstAttachment else null
    ListItem(
        headlineContent = { Text(item.placeName, maxLines = ROW_LINES, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                if (dateLine != null) {
                    Text(
                        dateLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(line, maxLines = SUPPORTING_MAX_LINES, overflow = TextOverflow.Ellipsis)
                if (item.pending) KeptAndPendingRow(facts = null, kept = null, pending = true)
            }
        },
        leadingContent = {
            if (item.photo && (localThumb != null || (remoteThumb != null && nexusServers.isNotEmpty()))) {
                PostPhotoTile(
                    localUrl = localThumb,
                    attachment = remoteThumb,
                    nexusServers = nexusServers,
                    size = POST_PREVIEW_THUMB_SIZE,
                    onOpenLink = null,
                    contentDescription = null,
                )
            } else {
                Icon(
                    if (item.photo) AppIcons.AddPhoto else AppIcons.Post,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        trailingContent =
            if (onEdit != null || onDelete != null) {
                { PostRowActions(onEdit = onEdit, onDelete = onDelete, isRating = item.isRating, isMapsTyped = item.isMapsTyped) }
            } else {
                null
            },
        modifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier,
    )
}

@Composable
internal fun PostRowActions(
    onEdit: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    isRating: Boolean,
    modifier: Modifier = Modifier,
    isMapsTyped: Boolean = false,
) {
    if (onEdit != null && onDelete != null) {
        var menuOpen by remember { mutableStateOf(false) }
        Box(modifier = modifier) {
            IconButton(onClick = { menuOpen = true }) {
                Icon(AppIcons.MoreVert, contentDescription = "Post options")
            }
            AppDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("Edit") },
                    leadingIcon = { Icon(AppIcons.Edit, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onEdit()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Delete") },
                    leadingIcon = { Icon(AppIcons.Delete, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onDelete()
                    },
                )
            }
        }
    } else if (onDelete != null) {
        IconButton(onClick = onDelete, modifier = modifier) {
            Icon(
                AppIcons.Delete,
                contentDescription =
                    when {
                        isRating -> "Delete rating"
                        isMapsTyped -> "Delete typed post"
                        else -> "Delete post"
                    },
            )
        }
    } else if (onEdit != null) {
        IconButton(onClick = onEdit, modifier = modifier) {
            Icon(AppIcons.Edit, contentDescription = "Edit post")
        }
    }
}

@Composable
private fun RoutePreviewRow(
    route: SavedRoute,
    showStorageBadges: Boolean = false,
    onClick: (() -> Unit)?,
) {
    val unit = currentDistanceUnit
    val facts = savedRouteFactsText(route, unit)
    val spokenFacts = savedRouteFactsText(route, unit, spoken = true)
    ListItem(
        headlineContent = { Text(route.name, maxLines = ROW_LINES, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Column {
                Text(
                    facts,
                    maxLines = SUPPORTING_MAX_LINES,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { contentDescription = spokenFacts },
                )
                if (showStorageBadges || route.pending) {
                    KeptAndPendingRow(
                        facts = null,
                        kept = if (showStorageBadges) route.kept else null,
                        pending = route.pending,
                    )
                }
            }
        },
        leadingContent = {
            RouteMiniMap(
                previewLines = route.previewLines,
                previewWaypoints = route.previewWaypoints,
                kind = route.kind,
                modifier = Modifier.size(ROUTE_PREVIEW_SIZE),
            )
        },
        modifier = if (onClick != null) Modifier.clickable(onClickLabel = "Open route", onClick = onClick) else Modifier,
    )
}

@Composable
internal fun KeptAndPendingRow(
    facts: String?,
    kept: Kept?,
    pending: Boolean,
) {
    val text: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (pending) {
                TextIcon(AppIcons.Schedule, contentDescription = null, size = PENDING_ICON_SIZE)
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

@Composable
internal fun DeletePostDialog(
    isRating: Boolean,
    hasPhotos: Boolean = false,
    isMapsTyped: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val message =
        if (hasPhotos) {
            "It is deleted from your homeserver. Attached photos stay public in your files. Apps and indexers that read it may still show it for a while."
        } else {
            "It is deleted from your homeserver. Apps and indexers that read it may still show it for a while."
        }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                when {
                    isRating -> "Delete this rating?"
                    isMapsTyped -> "Delete this typed post?"
                    else -> "Delete this post?"
                },
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(message)
            }
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Delete") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun DeleteRatingDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) = DeletePostDialog(isRating = true, onConfirm = onConfirm, onDismiss = onDismiss)
