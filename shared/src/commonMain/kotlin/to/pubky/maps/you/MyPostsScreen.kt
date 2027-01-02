package to.pubky.maps.you

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUi
import to.pubky.maps.account.Connection
import to.pubky.maps.account.accountPlaceLabel
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DataKind
import to.pubky.maps.config.StorageChoice
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.PlacePhoto
import to.pubky.maps.place.TYPED_POSTS_DELETE_NOT_ALLOWED_LINE
import to.pubky.maps.place.ageText
import to.pubky.maps.place.nexusImage
import to.pubky.maps.typed.TypedIndexState
import to.pubky.maps.typed.TypedPostIndex
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.KeepFocusClearOfEdgeFade
import to.pubky.maps.ui.NoteWithAction
import to.pubky.maps.ui.PageBar
import to.pubky.maps.ui.PageBarTitle
import to.pubky.maps.ui.PageColumnBox
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.PageWidth
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.factsLine
import to.pubky.maps.ui.keepFactSeparators
import to.pubky.maps.ui.keepUnitSpaces
import to.pubky.maps.ui.scrollEdgeFade
import to.pubky.maps.write.FactsText
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.PhotoInput
import to.pubky.maps.write.TypedKind
import to.pubky.maps.write.WriteMessage
import to.pubky.maps.write.WriteUi
import to.pubky.maps.write.showWriteMessage
import kotlin.time.Clock
import kotlin.time.Instant

private val POST_GRID_PHOTO_SIZE = 96.dp

/** Filter options on [MyPostsScreen] for regular posts, ratings, and maps typed kinds. */
enum class PostsFilter(
    val label: String,
) {
    All("All"),
    Posts("Posts"),
    Ratings("Ratings"),
    Payments("Payments"),
    Conditions("Conditions"),
    Hazards("Hazards"),
    Facts("Facts"),
    Finds("Finds"),
    ;

    fun matches(item: YouPostItem): Boolean =
        when (this) {
            All -> true
            Posts -> item.typedKind == null
            Ratings -> item.typedKind == TypedKind.Rating
            Payments -> item.typedKind == TypedKind.Paid
            Conditions -> item.typedKind == TypedKind.Condition
            Hazards -> item.typedKind == TypedKind.Hazard
            Facts -> item.typedKind == TypedKind.Facts
            Finds -> item.typedKind == TypedKind.Found
        }
}

/** Full Posts page wired to live [account], [writes], and [typedIndex] state. */
@Composable
fun MyPostsRoute(
    account: AccountUi?,
    writes: WriteUi?,
    onBack: () -> Unit,
    onOpenPlace: ((place: String) -> Unit)? = null,
    onOpenLink: ((String) -> Unit)? = null,
    settings: AppSettings? = null,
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
    val typedIndexState =
        typedIndex
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value ?: TypedIndexState()
    LaunchedEffect(account, writes, typedIndex) {
        account?.controller?.refresh()
        if (!own.postsLoaded) writes?.controller?.refreshLists()
        typedIndex?.refresh()
    }
    val controller = writes?.controller
    val maxPhotoAttachments = rememberMaxPhotoAttachments(controller)
    val names = own.names
    val normalize: (String) -> String = remember(controller) { { controller?.normalize(it) ?: it } }
    val placeLabel: (String) -> String = remember(names, normalize) { { place -> accountPlaceLabel(place, names, normalize) } }
    val accountController = account?.controller
    val retryWrites: (() -> Unit)? =
        if (controller != null || accountController != null) {
            {
                if (accountState is AccountState.SignedIn && accountState.connection != Connection.Online) {
                    account?.health?.tryAgain()
                    accountController?.onNetworkAvailable()
                }
                controller?.flush()
            }
        } else {
            null
        }
    MyPostsScreen(
        state =
            youUiState(
                account = accountState,
                own = own,
                placeLabel = placeLabel,
                refreshing = own.listsLoading,
                settings = settings,
                typedIndex = typedIndexState.posts,
            ),
        onBack = onBack,
        onOpenPlace = onOpenPlace,
        onRetryWrites = retryWrites,
        onOpenLink = onOpenLink,
        onEditPost = postEditHandler(controller),
        onDeletePost = postDeleteHandler(controller),
        photos = writes?.photos,
        maxPhotoAttachments = maxPhotoAttachments,
        photoLocationsPublic = settings?.storage(DataKind.PhotoLocations) == StorageChoice.Public,
        writeMessages = controller?.messages ?: emptyFlow(),
    )
}

/**
 * All posts, photos and typed posts the signed-in user wrote about places: newest first, with the
 * place (tap opens it on the map), date, photo grid, and Retry for waiting or failed writes.
 */
@Composable
fun MyPostsScreen(
    state: YouUiState,
    onBack: () -> Unit,
    onOpenPlace: ((place: String) -> Unit)? = null,
    onRetryWrites: (() -> Unit)? = null,
    onOpenLink: ((String) -> Unit)? = null,
    onEditPost: ((EditPostSubmission, (Boolean) -> Unit) -> Unit)? = null,
    onDeletePost: ((YouPostItem) -> Unit)? = null,
    photos: PhotoInput? = null,
    maxPhotoAttachments: Int? = null,
    photoLocationsPublic: Boolean = false,
    writeMessages: Flow<WriteMessage> = emptyFlow(),
    nowMillis: Long = Clock.System.now().toEpochMilliseconds(),
    timeZone: TimeZone = TimeZone.currentSystemDefault(),
) {
    val account = state.account
    val signedIn = account as? AccountState.SignedIn
    val isSignedInActive = signedIn != null && !signedIn.signingOut
    val openPlace = onOpenPlace.takeUnless { signedIn?.signingOut == true }
    val editPost = onEditPost.takeUnless { signedIn?.signingOut == true }
    val deletePost = onDeletePost.takeUnless { signedIn?.signingOut == true }
    var editingPostUri by rememberSaveable { mutableStateOf<String?>(null) }
    var savingEdit by remember { mutableStateOf(false) }
    var deletingPostUri by rememberSaveable { mutableStateOf<String?>(null) }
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

    val availableFilters =
        remember(state.posts) {
            PostsFilter.entries.filter { it != PostsFilter.All && state.posts.any(it::matches) }
        }
    var selectedFilter by rememberSaveable { mutableStateOf(PostsFilter.All) }
    LaunchedEffect(availableFilters, selectedFilter) {
        if (selectedFilter != PostsFilter.All && (availableFilters.size < 2 || selectedFilter !in availableFilters)) {
            selectedFilter = PostsFilter.All
        }
    }
    val activeFilter = if (availableFilters.size >= 2 && selectedFilter in availableFilters) selectedFilter else PostsFilter.All
    val shownPosts =
        remember(state.posts, activeFilter) {
            if (activeFilter == PostsFilter.All) state.posts else state.posts.filter(activeFilter::matches)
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
                title = {
                    PageBarTitle(
                        if (isSignedInActive && state.postsKnown) "Posts (${state.posts.size})" else "Posts",
                        modifier = Modifier.semantics { heading() },
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(AppIcons.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { barsPadding ->
        PageColumnBox(barsPadding) { columnPadding ->
            LazyColumn(
                contentPadding = columnPadding,
                modifier = Modifier.widthIn(max = PageWidth).fillMaxWidth(),
            ) {
                if (showSpinner) {
                    item(key = "progress") { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                }
                if (isSignedInActive && state.posts.any { it.pending } && (state.offline || state.busy)) {
                    item(key = "waiting-banner") {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.xs),
                        ) {
                            NoteWithAction(
                                note = {
                                    Text(
                                        if (state.busy) {
                                            "Your homeserver is busy. Some posts are waiting to send."
                                        } else {
                                            "Your homeserver can't be reached. Some posts are waiting to send."
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                },
                                action = {
                                    if (onRetryWrites != null) {
                                        TextButton(onClick = onRetryWrites) { Text("Retry") }
                                    }
                                },
                                modifier = Modifier.padding(horizontal = Space.md, vertical = Space.xs),
                            )
                        }
                    }
                }
                if (availableFilters.size >= 2) {
                    item(key = "filter") {
                        val filterScroll = rememberScrollState()
                        KeepFocusClearOfEdgeFade {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(Space.sm),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .scrollEdgeFade(filterScroll)
                                        .horizontalScroll(filterScroll)
                                        .padding(horizontal = Space.lg, vertical = Space.xs),
                            ) {
                                FilterChip(
                                    selected = activeFilter == PostsFilter.All,
                                    onClick = { selectedFilter = PostsFilter.All },
                                    label = { Text(PostsFilter.All.label) },
                                )
                                availableFilters.forEach { filter ->
                                    val picked = activeFilter == filter
                                    FilterChip(
                                        selected = picked,
                                        onClick = { selectedFilter = if (picked) PostsFilter.All else filter },
                                        label = { Text(filter.label) },
                                    )
                                }
                            }
                        }
                    }
                }
                if (state.posts.isEmpty()) {
                    item(key = "empty") {
                        val hint =
                            when {
                                !isSignedInActive -> "Sign in to write posts and share photos about places. $PLACE_POSTS_ONLY_LINE"
                                state.postsKnown -> "No posts about places yet. $PLACE_POSTS_ONLY_LINE"
                                else -> "$EARLIER_POSTS_ON_PLACES_LINE $PLACE_POSTS_ONLY_LINE"
                            }
                        PageIntro(hint)
                    }
                } else {
                    // As on the place page: say, above the list, why a sent typed post has no Delete.
                    if (shownPosts.any { it.isMapsTyped && it.uri != null && !it.canDelete }) {
                        item(key = "typed-not-allowed") { PageIntro(TYPED_POSTS_DELETE_NOT_ALLOWED_LINE) }
                    }
                    val postKeys = postRowKeys(shownPosts)
                    itemsIndexed(shownPosts, key = { idx, _ -> postKeys[idx] }) { index, item ->
                        MyPostRow(
                            item = item,
                            nexusServers = state.nexusServers,
                            showRetry = item.pending && (state.offline || state.busy),
                            onOpenPlace = openPlace?.let { open -> { open(item.place) } },
                            onRetryWrites = onRetryWrites,
                            onOpenLink = onOpenLink,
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
                            nowMillis = nowMillis,
                            timeZone = timeZone,
                        )
                        if (index < shownPosts.lastIndex) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant,
                                modifier = Modifier.padding(horizontal = Space.lg),
                            )
                        }
                    }
                    item(key = "note") {
                        val note =
                            if (state.postsKnown) {
                                PLACE_POSTS_ONLY_LINE
                            } else {
                                "$EARLIER_POSTS_ON_PLACES_LINE $PLACE_POSTS_ONLY_LINE"
                            }
                        PageIntro(note)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MyPostRow(
    item: YouPostItem,
    nexusServers: List<String>,
    showRetry: Boolean,
    onOpenPlace: (() -> Unit)?,
    onRetryWrites: (() -> Unit)?,
    onOpenLink: ((String) -> Unit)?,
    onEdit: (() -> Unit)?,
    onDelete: (() -> Unit)?,
    nowMillis: Long,
    timeZone: TimeZone,
) {
    val dateLine = postAgeText(item.at, nowMillis, timeZone)
    val bodyLine = item.displayLine()
    val hasPhotoSources = item.photo && (item.photoFiles.isNotEmpty() || item.photoAttachments.isNotEmpty())
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = Space.md)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = TouchTarget)
                        .then(
                            if (onOpenPlace != null) {
                                Modifier.clickable(onClickLabel = "Open ${item.placeName}", onClick = onOpenPlace)
                            } else {
                                Modifier
                            },
                        ).padding(
                            start = Space.lg,
                            end =
                                if (onEdit != null || onDelete != null) {
                                    Space.xs
                                } else {
                                    Space.lg
                                },
                            top = Space.sm,
                            bottom = Space.sm,
                        ),
            ) {
                Icon(AppIcons.Place, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(Space.sm))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        item.placeName,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (dateLine != null) {
                        Text(
                            dateLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (onEdit != null || onDelete != null) {
                PostRowActions(
                    onEdit = onEdit,
                    onDelete = onDelete,
                    isRating = item.isRating,
                    modifier = Modifier.padding(end = Space.xs),
                    isMapsTyped = item.isMapsTyped,
                )
            }
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(Space.sm),
            modifier = Modifier.padding(horizontal = Space.lg),
        ) {
            if (item.hasText || !hasPhotoSources || item.typedKindTitle != null) {
                Text(bodyLine, style = MaterialTheme.typography.bodyLarge)
            }
            if (hasPhotoSources) {
                PostPhotoGrid(item = item, nexusServers = nexusServers, onOpenLink = onOpenLink)
            }
            if (item.pending) {
                val retryAction = onRetryWrites?.takeIf { showRetry }
                NoteWithAction(
                    note = {
                        FactsText(
                            facts = null,
                            pending = true,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(end = if (retryAction != null) Space.sm else 0.dp),
                        )
                    },
                    action =
                        retryAction?.let { retry ->
                            { TextButton(onClick = retry) { Text("Retry") } }
                        },
                    hug = true,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PostPhotoGrid(
    item: YouPostItem,
    nexusServers: List<String>,
    onOpenLink: ((String) -> Unit)?,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
        verticalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        if (item.photoAttachments.isNotEmpty()) {
            item.photoAttachments.forEach { attachment ->
                val localPath = item.localFiles[attachment]
                PostPhotoTile(
                    localUrl = localPath?.let { "file://$it" },
                    attachment = if (localPath == null) attachment else null,
                    nexusServers = if (localPath == null) nexusServers else emptyList(),
                    size = POST_GRID_PHOTO_SIZE,
                    onOpenLink = if (localPath == null) onOpenLink else null,
                )
            }
        } else {
            item.photoFiles.forEach { filePath ->
                PostPhotoTile(
                    localUrl = "file://$filePath",
                    attachment = null,
                    nexusServers = emptyList(),
                    size = POST_GRID_PHOTO_SIZE,
                    onOpenLink = null,
                )
            }
        }
    }
}

@Composable
internal fun PostPhotoTile(
    localUrl: String?,
    attachment: String?,
    nexusServers: List<String>,
    size: Dp,
    onOpenLink: ((String) -> Unit)?,
    modifier: Modifier = Modifier,
    contentDescription: String? = "Photo",
) {
    var serverIndex by remember(attachment, nexusServers) { mutableIntStateOf(0) }
    var failed by remember(localUrl, attachment, nexusServers) { mutableStateOf(false) }
    val photo: PlacePhoto? =
        when {
            localUrl != null -> {
                PlacePhoto(author = "", url = localUrl, thumbnailUrl = localUrl)
            }

            attachment != null -> {
                nexusServers.getOrNull(serverIndex)?.let { server -> nexusImage(attachment, server) }
            }

            else -> {
                null
            }
        }
    val semanticsModifier =
        if (contentDescription != null) {
            Modifier.semantics { this.contentDescription = contentDescription }
        } else {
            Modifier
        }
    val clickModifier =
        if (!failed && photo != null && !photo.url.startsWith("file://") && onOpenLink != null) {
            Modifier.clickable(onClickLabel = "Open photo", role = Role.Button) { onOpenLink(photo.url) }
        } else {
            Modifier
        }
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier
                .size(size)
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .then(semanticsModifier)
                .then(clickModifier),
    ) {
        Icon(
            AppIcons.AddPhoto,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!failed && photo != null) {
            LocalRemoteImage.current(
                photo.thumbnailUrl,
                null,
                Modifier.matchParentSize(),
                true,
                ContentScale.Crop,
            ) {
                if (localUrl == null && serverIndex + 1 < nexusServers.size) {
                    serverIndex++
                } else {
                    failed = true
                }
            }
        }
    }
}

/** Keeps rating/kind dots together with any leading typed-post prefix when wrapped. */
internal fun YouPostItem.displayLine(): String {
    val postText = keepFactSeparators(text)
    return typedKindTitle?.takeUnless { it == text }?.let { factsLine(it, postText) } ?: postText
}

/** Formats [atMillis] relative to [nowMillis] in [timeZone], or null when [atMillis] is unknown. */
internal fun postAgeText(
    atMillis: Long,
    nowMillis: Long,
    timeZone: TimeZone,
): String? {
    if (atMillis <= 0L || nowMillis <= 0L) return null
    val then = Instant.fromEpochMilliseconds(atMillis).toLocalDateTime(timeZone)
    return keepUnitSpaces(ageText(nowMillis, atMillis, then.date))
}
