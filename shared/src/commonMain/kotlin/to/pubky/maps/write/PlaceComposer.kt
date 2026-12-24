package to.pubky.maps.write

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.AppDropdownMenu
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.MapSheet
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.PanelSheetMaxWidth
import to.pubky.maps.ui.SheetHeights
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.TouchTarget

/** The spec's limit for a note post and a photo's caption, in characters (code points). */
const val POST_MAX = 2000

/** Show the post character count once the user is within this many characters of [POST_MAX] (or past it). */
const val POST_COUNT_FROM = 200

/** How long [text] is for the spec: code points once trimmed as the core trims a post (`frozen_trim`). */
internal fun postLength(text: String): Int = codePointCount(frozenTrim(text))

/** True when [text] can be posted as a standalone note: something to say, within the spec's limit. */
fun canPost(text: String): Boolean = postLength(text) in 1..POST_MAX

/** The spec's limit for a photo's description (alt text), in characters (code points). */
const val ALT_MAX = 1000

/** Show the alt character count once the user is within this many characters of [ALT_MAX] (or past it). */
internal const val ALT_COUNT_FROM = 200

/** The description sent with a photo: trimmed by the spec's whitespace, none when nothing is left. */
internal fun photoAlt(alt: String?): String? = alt?.let(::frozenTrim)?.ifEmpty { null }

/** How long a photo's description is for the spec: code points of what is sent. */
internal fun altLength(alt: String): Int = codePointCount(photoAlt(alt).orEmpty())

/** Picks or takes photos for the composer. On Android: the system photo picker and the camera app. */
class PhotoInput(
    /**
     * The composer's launchers, remembered in composition. Each prepares the photos (re-encoded on the
     * phone, metadata stripped; the GPS spot kept only when asked) and hands back the result.
     */
    val rememberLaunchers: @Composable (onResult: (PhotoResult) -> Unit) -> PhotoLaunchers,
)

/** Starts the picker or the camera; [take] is null where there is no camera app. [keepLocation] keeps a photo's GPS spot. */
class PhotoLaunchers(
    val choose: (keepLocation: Boolean, remaining: Int?) -> Unit,
    val take: ((keepLocation: Boolean) -> Unit)?,
)

sealed interface PhotoResult {
    data object Preparing : PhotoResult

    class Ready(
        val photos: List<PreparedPhoto>,
    ) : PhotoResult {
        constructor(photo: PreparedPhoto) : this(listOf(photo))
    }

    data class Failed(
        val reason: String,
    ) : PhotoResult

    data object Cancelled : PhotoResult
}

/** One attached photo in the composer, with optional image description (alt text). */
data class ComposerPhoto(
    val id: Int,
    val photo: PreparedPhoto,
    val alt: String = "",
)

/** Draft held across closing/swiping away the composer sheet for one place. */
data class PlaceComposerDraft(
    val text: String = "",
    val rating: Int = 0,
    val photos: List<ComposerPhoto> = emptyList(),
    val nextPhotoId: Int = 1,
    val preparing: Boolean = false,
    val error: String? = null,
) {
    /**
     * Appends up to [maxPhotos] total photos (assigning unique ids), drops any extras returned past
     * that limit with an error message, and clears the preparing flag.
     */
    fun withPhotos(
        added: List<PreparedPhoto>,
        maxPhotos: Int? = null,
    ): PlaceComposerDraft {
        val room = maxPhotos?.let { (it - photos.size).coerceAtLeast(0) } ?: added.size
        val accepted = added.take(room)
        val dropped = added.size - accepted.size
        var nextId = nextPhotoId
        val items = accepted.map { photo -> ComposerPhoto(id = nextId++, photo = photo) }
        val error =
            if (dropped > 0 && maxPhotos != null) {
                "Up to $maxPhotos photos per post ($dropped skipped)."
            } else {
                null
            }
        return copy(
            photos = photos + items,
            nextPhotoId = nextId,
            preparing = false,
            error = error,
        )
    }

    fun withoutPhoto(id: Int): PlaceComposerDraft = copy(photos = photos.filterNot { it.id == id }, error = null)

    fun withAlt(
        id: Int,
        alt: String,
    ): PlaceComposerDraft = copy(photos = photos.map { if (it.id == id) it.copy(alt = alt) else it })

    /** True when the draft has content to send and every field is within its spec limits and permissions. */
    fun canPost(
        typedPosts: Boolean,
        grant: TypedPostsGrant = TypedPostsGrant.Allowed,
        maxPhotos: Int? = null,
    ): Boolean {
        if (preparing) return false
        val textLen = postLength(text)
        if (textLen > POST_MAX) return false
        if (maxPhotos != null && photos.size > maxPhotos) return false
        if (photos.any { altLength(it.alt) > ALT_MAX }) return false
        val rated = typedPosts && rating in 1..5
        if (rated && grant == TypedPostsGrant.NotAllowed) return false
        return textLen > 0 || photos.isNotEmpty() || rated
    }
}

private val ThumbnailSize = 96.dp
private val ThumbnailRemoveBadgeSize = 24.dp
private val ThumbnailRemoveIconSize = 16.dp
private val AltCheckIconSize = 12.dp
private val PublicIconSize = 18.dp
private const val STAR_COUNT = 5

/**
 * One composer for posts, photos and (when experimental typed posts are on) star ratings, shown as
 * a bottom sheet over the place page so the place stays visible behind the scrim and the keyboard
 * pushes the composer up cleanly. Swiping down, tapping the scrim or pressing Back closes the sheet
 * while keeping [draft].
 */
@Composable
fun PlaceComposerSheet(
    visible: Boolean,
    placeName: String?,
    draft: PlaceComposerDraft,
    onTextChange: (String) -> Unit,
    onRatingChange: (Int) -> Unit,
    onChoosePhotos: (() -> Unit)?,
    onTakePhoto: (() -> Unit)?,
    onRemovePhoto: (Int) -> Unit,
    onAltChange: (Int, String) -> Unit,
    onPost: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    typedPosts: Boolean = false,
    grant: TypedPostsGrant = TypedPostsGrant.Allowed,
    maxPhotos: Int? = null,
    onSignInAgain: (() -> Unit)? = null,
    focusOnOpen: Boolean = true,
    snackbars: @Composable () -> Unit = {},
) {
    // Composed while open, and while it slides out after.
    var composed by remember { mutableStateOf(false) }
    if (visible) SideEffect { composed = true }
    if (!visible && !composed) return
    val currentOnClose by rememberUpdatedState(onClose)
    var editingAltId by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(visible) { if (!visible) editingAltId = null }
    LaunchedEffect(draft.photos) {
        if (editingAltId != null && draft.photos.none { it.id == editingAltId }) editingAltId = null
    }
    if (visible) {
        SystemBack {
            if (editingAltId != null) editingAltId = null else currentOnClose()
        }
    }
    val canSubmit = draft.canPost(typedPosts, grant, maxPhotos)
    val navBottom =
        WindowInsets.navigationBars
            .exclude(WindowInsets.ime)
            .asPaddingValues()
            .calculateBottomPadding()
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val snackbarBottom =
        WindowInsets.ime
            .union(WindowInsets.navigationBars)
            .asPaddingValues()
            .calculateBottomPadding() + Space.sm
    MapSheet(
        stop = if (visible) SheetStop.Lowest else SheetStop.Hidden,
        onStopChange = { if (it == SheetStop.Hidden) currentOnClose() },
        onClosed = { composed = false },
        paneTitle = placeName?.let { "Post about $it" } ?: "Share your experience",
        topSpace = statusTop + Space.lg,
        bottomInset = navBottom,
        snackbarSpace = snackbarBottom,
        modifier = modifier,
        heights = SheetHeights.One,
        scrim = true,
        maxSheetWidth = PanelSheetMaxWidth,
        snackbars = snackbars,
        header = {
            PlaceComposerHeader(
                placeName = placeName,
                canSubmit = canSubmit,
                onPost = onPost,
            )
        },
        body = {
            PlaceComposerBody(
                visible = visible,
                draft = draft,
                typedPosts = typedPosts,
                grant = grant,
                maxPhotos = maxPhotos,
                onSignInAgain = onSignInAgain,
                focusOnOpen = focusOnOpen,
                editingAltId = editingAltId,
                onEditingAltChange = { editingAltId = it },
                onTextChange = onTextChange,
                onRatingChange = onRatingChange,
                onChoosePhotos = onChoosePhotos,
                onTakePhoto = onTakePhoto,
                onRemovePhoto = onRemovePhoto,
                onAltChange = onAltChange,
            )
        },
    )
}

@Composable
private fun PlaceComposerHeader(
    placeName: String?,
    canSubmit: Boolean,
    onPost: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = Space.lg, end = Space.lg, bottom = Space.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = placeName ?: "Share your experience",
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        Spacer(Modifier.width(Space.sm))
        Icon(
            AppIcons.Public,
            contentDescription = "Posts are public",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(PublicIconSize),
        )
        Spacer(Modifier.width(Space.sm))
        Button(onClick = onPost, enabled = canSubmit) {
            Text("Post")
        }
    }
}

@Composable
private fun PlaceComposerBody(
    visible: Boolean,
    draft: PlaceComposerDraft,
    typedPosts: Boolean,
    grant: TypedPostsGrant,
    maxPhotos: Int?,
    onSignInAgain: (() -> Unit)?,
    focusOnOpen: Boolean,
    editingAltId: Int?,
    onEditingAltChange: (Int?) -> Unit,
    onTextChange: (String) -> Unit,
    onRatingChange: (Int) -> Unit,
    onChoosePhotos: (() -> Unit)?,
    onTakePhoto: (() -> Unit)?,
    onRemovePhoto: (Int) -> Unit,
    onAltChange: (Int, String) -> Unit,
) {
    val textFocus = remember { FocusRequester() }
    val altFocus = remember { FocusRequester() }
    val altBringIntoView = remember { BringIntoViewRequester() }
    LaunchedEffect(visible, focusOnOpen) {
        if (visible && focusOnOpen) textFocus.requestFocus()
    }
    LaunchedEffect(editingAltId) {
        if (editingAltId != null) {
            altBringIntoView.bringIntoView()
            altFocus.requestFocus()
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Space.lg),
        verticalArrangement = Arrangement.spacedBy(Space.md),
    ) {
        if (typedPosts) {
            StarsRow(
                rating = draft.rating,
                onRatingChange = onRatingChange,
                notAllowed = draft.rating > 0 && grant == TypedPostsGrant.NotAllowed,
                onSignInAgain = onSignInAgain,
            )
        }
        val textLength = postLength(draft.text)
        val showTextCount = textLength >= POST_MAX - POST_COUNT_FROM
        OutlinedTextField(
            value = draft.text,
            onValueChange = onTextChange,
            placeholder = { Text("Share your experience") },
            supportingText = if (showTextCount) ({ Text(countText(textLength, POST_MAX)) }) else null,
            isError = textLength > POST_MAX,
            minLines = 2,
            maxLines = 6,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth().focusRequester(textFocus),
        )
        if (draft.photos.isNotEmpty() || draft.preparing) {
            ThumbnailStrip(
                photos = draft.photos,
                preparing = draft.preparing,
                editingAltId = editingAltId,
                onToggleAlt = { id -> onEditingAltChange(if (editingAltId == id) null else id) },
                onRemovePhoto = { id ->
                    if (editingAltId == id) onEditingAltChange(null)
                    onRemovePhoto(id)
                },
            )
        }
        val altIndex =
            editingAltId?.let { id -> draft.photos.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
                ?: draft.photos.indexOfFirst { altLength(it.alt) > ALT_MAX }.takeIf { it >= 0 }
        if (altIndex != null) {
            val item = draft.photos[altIndex]
            val altLen = altLength(item.alt)
            val showAltCount = altLen >= ALT_MAX - ALT_COUNT_FROM
            OutlinedTextField(
                value = item.alt,
                onValueChange = { onAltChange(item.id, it) },
                label = { Text("Alt text for photo ${altIndex + 1} (optional)") },
                placeholder = { Text("For people who cannot see this photo") },
                supportingText = if (showAltCount) ({ Text(countText(altLen, ALT_MAX)) }) else null,
                isError = altLen > ALT_MAX,
                trailingIcon = {
                    IconButton(onClick = { onEditingAltChange(null) }) {
                        Icon(AppIcons.Check, contentDescription = "Done")
                    }
                },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth().focusRequester(altFocus).bringIntoViewRequester(altBringIntoView),
            )
        }
        draft.error?.let { error ->
            Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        if (draft.photos.any { it.photo.keptLocation }) {
            Text(
                "Camera photo keeps its location (Photo locations: Public).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (onChoosePhotos != null) {
            val atLimit = maxPhotos != null && draft.photos.size >= maxPhotos
            AddPhotosButton(
                enabled = !draft.preparing && !atLimit,
                onChoose = onChoosePhotos,
                onTake = onTakePhoto,
            )
            if (atLimit) {
                Text(
                    "Up to $maxPhotos photos per post.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StarsRow(
    rating: Int,
    onRatingChange: (Int) -> Unit,
    notAllowed: Boolean,
    onSignInAgain: (() -> Unit)?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalAlignment = Alignment.CenterVertically) {
            for (star in 1..STAR_COUNT) {
                val filled = star <= rating
                val selected = star == rating
                IconButton(
                    onClick = { onRatingChange(if (selected) 0 else star) },
                    modifier =
                        Modifier.size(TouchTarget).semantics {
                            stateDescription = if (selected) "Selected" else "Not selected"
                        },
                ) {
                    Icon(
                        if (filled) AppIcons.Star else AppIcons.StarBorder,
                        contentDescription = if (star == 1) "1 star" else "$star stars",
                        tint = if (filled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (notAllowed) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                Text(
                    "Your sign-in does not allow star ratings yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                onSignInAgain?.let { signIn ->
                    TextButton(onClick = signIn, contentPadding = PaddingValues(horizontal = Space.sm)) {
                        Text("Sign in again")
                    }
                }
            }
        }
    }
}

@Composable
private fun ThumbnailStrip(
    photos: List<ComposerPhoto>,
    preparing: Boolean,
    editingAltId: Int?,
    onToggleAlt: (Int) -> Unit,
    onRemovePhoto: (Int) -> Unit,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
        itemsIndexed(photos, key = { _, item -> item.id }) { index, item ->
            PhotoThumbnail(
                index = index,
                item = item,
                altEditing = editingAltId == item.id,
                onToggleAlt = { onToggleAlt(item.id) },
                onRemove = { onRemovePhoto(item.id) },
            )
        }
        if (preparing) {
            item(key = "preparing") {
                Box(
                    Modifier
                        .size(ThumbnailSize)
                        .clip(MaterialTheme.shapes.medium)
                        .background(MapSurfaces.skeleton),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            }
        }
    }
}

@Composable
private fun PhotoThumbnail(
    index: Int,
    item: ComposerPhoto,
    altEditing: Boolean,
    onToggleAlt: () -> Unit,
    onRemove: () -> Unit,
) {
    val hasAlt = photoAlt(item.alt) != null
    val altError = altLength(item.alt) > ALT_MAX
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .size(ThumbnailSize)
            .clip(MaterialTheme.shapes.medium)
            .background(MapSurfaces.skeleton),
    ) {
        AsyncImage(
            model = item.photo.bytes,
            contentDescription = item.alt.ifBlank { "Photo ${index + 1}" },
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .size(TouchTarget)
                .semantics { contentDescription = "Remove photo ${index + 1}" }
                .clickable(role = Role.Button, onClick = onRemove)
                .padding(Space.xs),
            contentAlignment = Alignment.TopEnd,
        ) {
            Surface(
                shape = CircleShape,
                color = Color.Black.copy(alpha = 0.65f),
                contentColor = Color.White,
                modifier = Modifier.size(ThumbnailRemoveBadgeSize),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(AppIcons.Close, contentDescription = null, modifier = Modifier.size(ThumbnailRemoveIconSize))
                }
            }
        }
        Box(
            Modifier
                .align(Alignment.BottomStart)
                .heightIn(min = TouchTarget)
                .widthIn(min = TouchTarget)
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (hasAlt) "Edit alt text for photo ${index + 1}" else "Add alt text for photo ${index + 1}",
                    onClick = onToggleAlt,
                ).padding(start = Space.xs, bottom = Space.xs),
            contentAlignment = Alignment.BottomStart,
        ) {
            Surface(
                shape = MaterialTheme.shapes.small,
                color =
                    when {
                        altError -> colors.errorContainer
                        hasAlt || altEditing -> colors.primaryContainer
                        else -> Color.Black.copy(alpha = 0.65f)
                    },
                contentColor =
                    when {
                        altError -> colors.onErrorContainer
                        hasAlt || altEditing -> colors.onPrimaryContainer
                        else -> Color.White
                    },
            ) {
                Row(
                    Modifier.padding(horizontal = Space.sm, vertical = Space.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Space.xs),
                ) {
                    Text("Alt", style = MaterialTheme.typography.labelMedium)
                    if (hasAlt && !altError) {
                        Icon(AppIcons.Check, contentDescription = null, modifier = Modifier.size(AltCheckIconSize))
                    }
                }
            }
        }
    }
}

@Composable
private fun AddPhotosButton(
    enabled: Boolean,
    onChoose: () -> Unit,
    onTake: (() -> Unit)?,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(
            onClick = { if (onTake != null) menuOpen = true else onChoose() },
            enabled = enabled,
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        ) {
            LabelIcon(AppIcons.AddPhoto)
            Spacer(Modifier.width(Space.sm))
            Text("Add photos")
        }
        if (onTake != null) {
            AppDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("Choose photos") },
                    leadingIcon = { Icon(AppIcons.Gallery, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onChoose()
                    },
                )
                DropdownMenuItem(
                    text = { Text("Take a photo") },
                    leadingIcon = { Icon(AppIcons.Camera, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onTake()
                    },
                )
            }
        }
    }
}
