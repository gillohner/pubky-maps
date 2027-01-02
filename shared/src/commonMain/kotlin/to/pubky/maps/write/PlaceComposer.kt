package to.pubky.maps.write

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.dateText
import to.pubky.maps.place.formatCoordinate
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.AppDropdownMenu
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.MapSheet
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.OutlinedSingleLineField
import to.pubky.maps.ui.PanelSheetMaxWidth
import to.pubky.maps.ui.SheetHeights
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.TextIcon
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.floatingLabelClearance
import kotlin.time.Clock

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

/** Whether the place composer is writing a general post or a `"Slept here"` stay report. */
enum class ComposerMode {
    Post,
    SleptHere,
}

/** Draft held across closing/swiping away the composer sheet for one place. */
data class PlaceComposerDraft(
    val text: String = "",
    val rating: Int = 0,
    val photos: List<ComposerPhoto> = emptyList(),
    val nextPhotoId: Int = 1,
    val preparing: Boolean = false,
    val posting: Boolean = false,
    val error: String? = null,
    val mode: ComposerMode = ComposerMode.Post,
    val nightChoice: SleptNightChoice = SleptNightChoice.LastNight,
    val earlierDateText: String = "",
    val quiet: SleptQuiet? = null,
    val level: SleptLevel? = null,
    val surroundings: SleptSurroundings? = null,
    val legalSigns: SleptLegalSigns? = null,
    /** Where a stay on a point of its own is written ([WriteTarget.pointPage]); places keep their own link. */
    val spot: SleptSpot = SleptSpot.Rounded,
) {
    /**
     * Where this draft is written for [target]: a stay on a point of its own set to
     * [SleptSpot.Rounded] goes to the point rounded to about 100 m ([roundedSpotUri]); anything else to [target].
     */
    fun sendTarget(target: WriteTarget): WriteTarget {
        val point = target.point
        if (!roundsSpot(target.pointPage) || point == null) return target
        return target.copy(uri = roundedSpotUri(point), point = roundedSpot(point))
    }

    /**
     * True when this draft is a stay "Within about 100 m" on a point of its own ([pointPage]): its
     * photos then go without their GPS spot, whatever Photo locations says, or the photo would say
     * to the metre where the person slept.
     */
    fun roundsSpot(pointPage: Boolean): Boolean = mode == ComposerMode.SleptHere && spot == SleptSpot.Rounded && pointPage

    /**
     * True when this draft's photos go without their GPS spot, whatever Photo locations says: a stay
     * on a point of its own with a Spot choice ([spotChoice]) when it is [SleptSpot.Rounded]
     * ([roundsSpot]), and any other stay on a `geo:` point ([geoPoint]), such as a spot someone put on
     * Pubky: the point says where the spot is, a photo's spot could say more, to the metre where the
     * person slept.
     */
    fun photosWithoutLocation(
        spotChoice: Boolean,
        geoPoint: Boolean,
    ): Boolean = if (spotChoice) roundsSpot(pointPage = true) else mode == ComposerMode.SleptHere && geoPoint

    /**
     * The photos as they are sent to [target]: without their GPS spot when [photosWithoutLocation],
     * decided when the post is sent, so the order of picking a photo, switching to Slept here or to
     * Within about 100 m, or restoring the draft does not matter. Null when a photo's spot could not
     * be removed.
     */
    fun sendPhotos(target: WriteTarget): List<ComposerPhoto>? {
        // As sendTarget and the sheet's Spot choice: only a point of its own with its point known has one.
        val spotChoice = target.pointPage && target.point != null
        if (!photosWithoutLocation(spotChoice, geoPoint = target.uri.startsWith("geo:", ignoreCase = true))) return photos
        return photos.map { item -> item.copy(photo = item.photo.withoutLocation() ?: return null) }
    }

    /** Resolves the selected night date for [ComposerMode.SleptHere] against [today], or null if invalid. */
    fun resolvedNightDate(today: LocalDate): LocalDate? =
        when (nightChoice) {
            SleptNightChoice.LastNight -> defaultSleptNightDate(today)
            SleptNightChoice.Tonight -> today
            SleptNightChoice.Earlier -> parseSleptNightDate(earlierDateText, today)
        }

    /** Formats the text sent for this draft, or null when [ComposerMode.SleptHere] has an invalid date. */
    fun formattedText(today: LocalDate): String? =
        when (mode) {
            ComposerMode.Post -> {
                text
            }

            ComposerMode.SleptHere -> {
                val night = resolvedNightDate(today) ?: return null
                formatSleptHerePost(
                    nightDate = night,
                    rating = rating,
                    quiet = quiet,
                    level = level,
                    legalSigns = legalSigns,
                    note = text,
                    surroundings = surroundings,
                )
            }
        }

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

    /**
     * True when the draft has content to send and every field is within its spec limits.
     *
     * `grant` remains in the signature for callers and tests; social ratings write to `/pub/social/v1/posts/`.
     */
    @Suppress("UNUSED_PARAMETER")
    fun canPost(
        typedPosts: Boolean,
        grant: TypedPostsGrant = TypedPostsGrant.Allowed,
        maxPhotos: Int? = null,
        today: LocalDate? = null,
    ): Boolean {
        if (preparing || posting) return false
        if (maxPhotos != null && photos.size > maxPhotos) return false
        if (photos.any { altLength(it.alt) > ALT_MAX }) return false
        if (mode == ComposerMode.SleptHere) {
            val formatted = today?.let(::formattedText) ?: return false
            return postLength(formatted) in 1..POST_MAX
        }
        val textLen = postLength(text)
        if (textLen > POST_MAX) return false
        val rated = typedPosts && rating in TypedLimits.RATING_MIN_HALF_STARS..TypedLimits.RATING_MAX_HALF_STARS
        return textLen > 0 || photos.isNotEmpty() || rated
    }
}

private val ThumbnailSize = 96.dp
private val ThumbnailRemoveBadgeSize = 24.dp
private val ThumbnailRemoveIconSize = 16.dp
private val AltCheckIconSize = 12.sp

/**
 * State holder for [PlaceComposerSheet] used by the map route. Tracks in-flight submissions per
 * place URI ([isPosting]) across place switches so a second tap, a click while the sheet slides
 * out, or reopening the composer while photos are still being written cannot send the same post
 * twice, and switching away and back never leaves **Post** disabled once queueing finishes.
 */
@Stable
class PlaceComposerState(
    placeUri: String? = null,
    open: Boolean = false,
    text: String = "",
    rating: Int = 0,
    pickingPlaceUri: String? = null,
    maxPhotos: Int? = null,
    private val postingPlaces: MutableState<Set<String>> = mutableStateOf(emptySet()),
) {
    var placeUri: String? = placeUri
        private set
    var open by mutableStateOf(open)
        private set
    var text by mutableStateOf(text)
        private set
    var rating by mutableIntStateOf(rating)
        private set
    var draft by mutableStateOf(PlaceComposerDraft())
        private set
    var pickingPlaceUri by mutableStateOf(pickingPlaceUri)
    var maxPhotos by mutableStateOf(maxPhotos)

    /** True while the currently shown place has a post being built or written to disk. */
    val posting: Boolean
        get() = isPosting(placeUri)

    fun isPosting(uri: String?): Boolean = uri != null && uri in postingPlaces.value

    fun activeDraft(): PlaceComposerDraft = draft.copy(text = text, rating = rating, posting = posting)

    fun switchPlace(uri: String?) {
        if (uri == placeUri) return
        placeUri = uri
        open = false
        text = ""
        rating = 0
        draft = PlaceComposerDraft()
        pickingPlaceUri = null
    }

    fun open() {
        if (draft.mode != ComposerMode.Post) {
            draft = draft.copy(mode = ComposerMode.Post, error = null)
        }
        open = true
    }

    fun openSleptHere() {
        if (draft.mode != ComposerMode.SleptHere) {
            draft = draft.copy(mode = ComposerMode.SleptHere, error = null)
        }
        open = true
    }

    fun close() {
        open = false
    }

    fun updateText(value: String) {
        if (posting) return
        text = value
        if (draft.error != null) draft = draft.copy(error = null)
    }

    fun updateRating(value: Int) {
        if (posting) return
        rating = value
    }

    fun updateNightChoice(choice: SleptNightChoice) {
        if (posting) return
        draft = draft.copy(nightChoice = choice, error = null)
    }

    fun updateEarlierDate(value: String) {
        if (posting) return
        draft = draft.copy(earlierDateText = value.take(10), error = null)
    }

    fun toggleQuiet(value: SleptQuiet) {
        if (posting) return
        draft = draft.copy(quiet = if (draft.quiet == value) null else value)
    }

    fun toggleLevel(value: SleptLevel) {
        if (posting) return
        draft = draft.copy(level = if (draft.level == value) null else value)
    }

    fun toggleSurroundings(value: SleptSurroundings) {
        if (posting) return
        draft = draft.copy(surroundings = if (draft.surroundings == value) null else value)
    }

    fun toggleLegalSigns(value: SleptLegalSigns) {
        if (posting) return
        draft = draft.copy(legalSigns = if (draft.legalSigns == value) null else value)
    }

    fun updateSpot(value: SleptSpot) {
        if (posting) return
        draft = draft.copy(spot = value, error = null)
    }

    fun removePhoto(id: Int) {
        if (posting) return
        draft = draft.withoutPhoto(id)
    }

    fun updateAlt(
        id: Int,
        alt: String,
    ) {
        if (posting) return
        draft = draft.withAlt(id, alt)
    }

    fun onPhotoResult(result: PhotoResult) {
        if (posting) return
        draft =
            when (result) {
                PhotoResult.Preparing -> draft.copy(preparing = true, error = null)
                is PhotoResult.Ready -> draft.withPhotos(result.photos, maxPhotos)
                is PhotoResult.Failed -> draft.copy(preparing = false, error = result.reason)
                PhotoResult.Cancelled -> draft.copy(preparing = false)
            }
    }

    // `grant` remains for callers; social ratings write to `/pub/social/v1/posts/`.
    @Suppress("UNUSED_PARAMETER")
    fun submit(
        target: WriteTarget,
        targetUri: String,
        typedPosts: Boolean,
        grant: TypedPostsGrant = TypedPostsGrant.Allowed,
        visible: Boolean = open,
        today: LocalDate = Clock.System.todayIn(TimeZone.currentSystemDefault()),
        compose: (
            target: WriteTarget,
            text: String,
            photos: List<ComposerPhoto>,
            rating: Int,
            onQueued: (Boolean) -> Unit,
        ) -> Unit,
    ) {
        if (!visible || !open || isPosting(targetUri)) return
        val currentDraft = draft.copy(text = text, rating = rating, posting = false)
        if (!currentDraft.canPost(typedPosts, grant, maxPhotos, today)) return
        val submitText = currentDraft.formattedText(today) ?: return
        val photos = currentDraft.sendPhotos(target)
        if (photos == null) {
            val choose = if (target.pointPage && target.point != null) " or choose Exact point" else ""
            draft = draft.copy(error = "A photo's location could not be removed. Remove the photo$choose.")
            return
        }
        postingPlaces.value = postingPlaces.value + targetUri
        open = false
        compose(
            currentDraft.sendTarget(target),
            submitText,
            photos,
            // A stay's stars are in its own text: a second rating object could outlive an edit or delete of it.
            if (typedPosts && currentDraft.mode == ComposerMode.Post) currentDraft.rating else 0,
        ) { queued ->
            // Clear before the open-place guard so switching away and back never leaves Post off.
            postingPlaces.value = postingPlaces.value - targetUri
            if (placeUri != targetUri) return@compose
            if (queued) {
                open = false
                text = ""
                rating = 0
                draft = PlaceComposerDraft()
            } else {
                open = true
            }
        }
    }

    companion object {
        val Saver: Saver<PlaceComposerState, Any> =
            listSaver<PlaceComposerState, Any?>(
                save = { state ->
                    listOf(
                        state.placeUri,
                        state.open,
                        state.text,
                        state.rating,
                        state.pickingPlaceUri,
                        state.maxPhotos,
                        state.draft.mode.name,
                        state.draft.nightChoice.name,
                        state.draft.earlierDateText,
                        state.draft.quiet?.name,
                        state.draft.level?.name,
                        state.draft.legalSigns?.name,
                        state.draft.spot.name,
                        state.draft.surroundings?.name,
                    )
                },
                restore = { saved ->
                    if (saved.size != 6 && saved.size != 12 && saved.size != 13 && saved.size != 14) return@listSaver null
                    val placeUri =
                        when (val raw = saved[0]) {
                            null -> null
                            is String -> raw
                            else -> return@listSaver null
                        }
                    val open = saved[1] as? Boolean ?: return@listSaver null
                    val text = saved[2] as? String ?: return@listSaver null
                    val rating =
                        (saved[3] as? Int)?.takeIf {
                            it == 0 || it in TypedLimits.RATING_MIN_HALF_STARS..TypedLimits.RATING_MAX_HALF_STARS
                        } ?: return@listSaver null
                    val pickingPlaceUri =
                        when (val raw = saved[4]) {
                            null -> null
                            is String -> raw
                            else -> return@listSaver null
                        }
                    val maxPhotos =
                        when (val raw = saved[5]) {
                            null -> null
                            is Int -> raw.takeIf { it >= 0 } ?: return@listSaver null
                            else -> return@listSaver null
                        }
                    val restoredDraft =
                        if (saved.size >= 12) {
                            val mode =
                                (saved[6] as? String)?.let { name -> ComposerMode.entries.firstOrNull { it.name == name } }
                                    ?: ComposerMode.Post
                            val night =
                                (saved[7] as? String)?.let { name -> SleptNightChoice.entries.firstOrNull { it.name == name } }
                                    ?: SleptNightChoice.LastNight
                            val earlier = saved[8] as? String ?: ""
                            val quiet = (saved[9] as? String)?.let { name -> SleptQuiet.entries.firstOrNull { it.name == name } }
                            val level = (saved[10] as? String)?.let { name -> SleptLevel.entries.firstOrNull { it.name == name } }
                            val signs = (saved[11] as? String)?.let { name -> SleptLegalSigns.entries.firstOrNull { it.name == name } }
                            val spot =
                                (saved.getOrNull(12) as? String)?.let { name -> SleptSpot.entries.firstOrNull { it.name == name } }
                                    ?: SleptSpot.Rounded
                            val surroundings =
                                (saved.getOrNull(13) as? String)?.let { name ->
                                    SleptSurroundings.entries.firstOrNull { it.name == name }
                                }
                            PlaceComposerDraft(
                                mode = mode,
                                nightChoice = night,
                                earlierDateText = earlier,
                                quiet = quiet,
                                level = level,
                                surroundings = surroundings,
                                legalSigns = signs,
                                spot = spot,
                            )
                        } else {
                            PlaceComposerDraft()
                        }
                    PlaceComposerState(
                        placeUri = placeUri,
                        open = open,
                        text = text,
                        rating = rating,
                        pickingPlaceUri = pickingPlaceUri,
                        maxPhotos = maxPhotos,
                    ).apply { draft = restoredDraft }
                },
            )
    }
}

/** Remembers a [PlaceComposerState] across activity recreation and switches cleanly between places. */
@Composable
fun rememberPlaceComposerState(
    placeUri: String?,
    initial: () -> PlaceComposerState = { PlaceComposerState(placeUri = placeUri) },
): PlaceComposerState {
    val state = rememberSaveable(saver = PlaceComposerState.Saver, init = initial)
    if (state.placeUri != placeUri) state.switchPlace(placeUri)
    return state
}

/**
 * One composer for posts, photos and (when experimental typed posts are on) star ratings, shown as
 * a bottom sheet over the place page so the place stays visible behind the scrim and the keyboard
 * pushes the composer up cleanly. Swiping down, tapping the scrim or pressing Back closes the sheet
 * while keeping [draft].
 *
 * `grant` and `onSignInAgain` remain in the signature for callers; social ratings write to `/pub/social/v1/posts/`.
 */
@Suppress("UNUSED_PARAMETER")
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
    publicExplained: Boolean = true,
    snackbars: @Composable () -> Unit = {},
    today: LocalDate = Clock.System.todayIn(TimeZone.currentSystemDefault()),
    onNightChoiceChange: (SleptNightChoice) -> Unit = {},
    onEarlierDateChange: (String) -> Unit = {},
    onQuietToggle: (SleptQuiet) -> Unit = {},
    onLevelToggle: (SleptLevel) -> Unit = {},
    onSurroundingsToggle: (SleptSurroundings) -> Unit = {},
    onLegalSignsToggle: (SleptLegalSigns) -> Unit = {},
    /** Set on a point of its own (a dropped pin, typed coordinates): a stay offers to round its spot. */
    onSpotChange: ((SleptSpot) -> Unit)? = null,
    /** The point a [SleptSpot.Rounded] stay is written on, said under the choice ([roundedSpot]). */
    roundedPoint: GeoPoint? = null,
    /** The place is a `geo:` point: a stay on it sends its photos without their spot ([PlaceComposerDraft.photosWithoutLocation]). */
    geoPoint: Boolean = false,
) {
    // Composed while open, and while it slides out after.
    var composed by remember { mutableStateOf(false) }
    if (visible) SideEffect { composed = true }
    if (!visible && !composed) return
    val currentOnClose by rememberUpdatedState(onClose)
    var editingAltId by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(visible, draft.posting) { if (!visible || draft.posting) editingAltId = null }
    LaunchedEffect(draft.photos) {
        if (editingAltId != null && draft.photos.none { it.id == editingAltId }) editingAltId = null
    }
    if (visible) {
        SystemBack {
            if (editingAltId != null) editingAltId = null else currentOnClose()
        }
    }
    val sleptHereMode = draft.mode == ComposerMode.SleptHere
    val canSubmit = visible && draft.canPost(typedPosts, grant, maxPhotos, today)
    val headerTitle =
        if (sleptHereMode) {
            placeName?.let { "Slept here · $it" } ?: "Slept here"
        } else {
            placeName
        }
    val paneTitle =
        if (sleptHereMode) {
            placeName?.let { "Slept here at $it" } ?: "Slept here"
        } else {
            placeName?.let { "Post about $it" } ?: "Share your experience"
        }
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
        paneTitle = paneTitle,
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
                placeName = headerTitle,
                canSubmit = canSubmit,
                onPost = onPost,
                publicDescription = if (sleptHereMode) SLEPT_HERE_PUBLIC else POSTS_ARE_PUBLIC,
            )
        },
        body = {
            PlaceComposerBody(
                visible = visible,
                draft = draft,
                typedPosts = typedPosts,
                maxPhotos = maxPhotos,
                focusOnOpen = focusOnOpen,
                publicExplained = publicExplained,
                today = today,
                editingAltId = editingAltId,
                onEditingAltChange = { editingAltId = it },
                onTextChange = onTextChange,
                onRatingChange = onRatingChange,
                onNightChoiceChange = onNightChoiceChange,
                onEarlierDateChange = onEarlierDateChange,
                onQuietToggle = onQuietToggle,
                onLevelToggle = onLevelToggle,
                onSurroundingsToggle = onSurroundingsToggle,
                onLegalSignsToggle = onLegalSignsToggle,
                onSpotChange = onSpotChange,
                roundedPoint = roundedPoint,
                geoPoint = geoPoint,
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
    publicDescription: String = POSTS_ARE_PUBLIC,
) {
    val currentOnPost by rememberUpdatedState(onPost)
    Layout(
        contents =
            listOf(
                {
                    Text(
                        text = placeName ?: "Share your experience",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                },
                {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(Space.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PublicPostIcon(description = publicDescription)
                        Button(onClick = { if (canSubmit) currentOnPost() }, enabled = canSubmit) {
                            Text("Post")
                        }
                    }
                },
            ),
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = Space.lg, end = Space.lg, bottom = Space.sm),
    ) { (titleParts, actionParts), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val actionsPlaceable = actionParts.single().measure(loose)
        val titlePart = titleParts.single()
        val hGap = Space.sm.roundToPx()
        val vGap = Space.xs.roundToPx()
        val rowWidth =
            if (constraints.hasBoundedWidth) {
                constraints.maxWidth
            } else {
                constraints.constrainWidth(
                    titlePart.maxIntrinsicWidth(Constraints.Infinity) + hGap + actionsPlaceable.width,
                )
            }
        val besideWidth = (rowWidth - actionsPlaceable.width - hGap).coerceAtLeast(0)
        val longestWordWidth = titlePart.minIntrinsicWidth(Constraints.Infinity)
        val beside = longestWordWidth <= besideWidth
        val titleMaxWidth = if (beside) besideWidth else rowWidth
        val titleMaxHeight =
            if (!beside && constraints.hasBoundedHeight) {
                (constraints.maxHeight - actionsPlaceable.height - vGap).coerceAtLeast(0)
            } else {
                constraints.maxHeight
            }
        val titlePlaceable =
            titlePart.measure(
                Constraints(
                    minWidth = 0,
                    maxWidth = titleMaxWidth,
                    minHeight = 0,
                    maxHeight = titleMaxHeight,
                ),
            )
        val totalHeight =
            constraints.constrainHeight(
                if (beside) {
                    maxOf(titlePlaceable.height, actionsPlaceable.height)
                } else {
                    actionsPlaceable.height + vGap + titlePlaceable.height
                },
            )
        layout(rowWidth, totalHeight) {
            if (beside) {
                titlePlaceable.placeRelative(0, (totalHeight - titlePlaceable.height) / 2)
                actionsPlaceable.placeRelative(
                    rowWidth - actionsPlaceable.width,
                    (totalHeight - actionsPlaceable.height) / 2,
                )
            } else {
                actionsPlaceable.placeRelative(rowWidth - actionsPlaceable.width, 0)
                titlePlaceable.placeRelative(0, actionsPlaceable.height + vGap)
            }
        }
    }
}

@Composable
private fun PlaceComposerBody(
    visible: Boolean,
    draft: PlaceComposerDraft,
    typedPosts: Boolean,
    maxPhotos: Int?,
    focusOnOpen: Boolean,
    publicExplained: Boolean,
    today: LocalDate,
    editingAltId: Int?,
    onEditingAltChange: (Int?) -> Unit,
    onTextChange: (String) -> Unit,
    onRatingChange: (Int) -> Unit,
    onNightChoiceChange: (SleptNightChoice) -> Unit,
    onEarlierDateChange: (String) -> Unit,
    onQuietToggle: (SleptQuiet) -> Unit,
    onLevelToggle: (SleptLevel) -> Unit,
    onSurroundingsToggle: (SleptSurroundings) -> Unit,
    onLegalSignsToggle: (SleptLegalSigns) -> Unit,
    onSpotChange: ((SleptSpot) -> Unit)?,
    roundedPoint: GeoPoint?,
    geoPoint: Boolean,
    onChoosePhotos: (() -> Unit)?,
    onTakePhoto: (() -> Unit)?,
    onRemovePhoto: (Int) -> Unit,
    onAltChange: (Int, String) -> Unit,
) {
    val sleptHereMode = draft.mode == ComposerMode.SleptHere
    val textFocus = remember { FocusRequester() }
    val altFocus = remember { FocusRequester() }
    val altBringIntoView = remember { BringIntoViewRequester() }
    LaunchedEffect(visible, focusOnOpen, sleptHereMode) {
        if (visible && focusOnOpen && !sleptHereMode) textFocus.requestFocus()
    }
    LaunchedEffect(editingAltId) {
        if (editingAltId != null) {
            altBringIntoView.bringIntoView()
            altFocus.requestFocus()
        }
    }
    val editable = !draft.posting
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Space.lg),
        verticalArrangement = Arrangement.spacedBy(Space.md),
    ) {
        // A stay always says what goes public (its line under the night), so the first-time note would say it twice.
        if (!publicExplained && !sleptHereMode) KeptNote(Kept.Public)
        if (sleptHereMode) {
            SleptHereFields(
                draft = draft,
                today = today,
                editable = editable,
                onNightChoiceChange = onNightChoiceChange,
                onEarlierDateChange = onEarlierDateChange,
                onQuietToggle = onQuietToggle,
                onLevelToggle = onLevelToggle,
                onSurroundingsToggle = onSurroundingsToggle,
                onLegalSignsToggle = onLegalSignsToggle,
                onSpotChange = onSpotChange,
                roundedPoint = roundedPoint,
            )
        }
        if (sleptHereMode || typedPosts) {
            StarsRow(
                rating = draft.rating,
                enabled = editable,
                onRatingChange = onRatingChange,
            )
        }
        val textLength =
            if (sleptHereMode) {
                draft.formattedText(today)?.let(::postLength) ?: postLength(draft.text)
            } else {
                postLength(draft.text)
            }
        val showTextCount = textLength >= POST_MAX - POST_COUNT_FROM
        OutlinedTextField(
            value = draft.text,
            onValueChange = { if (editable) onTextChange(it) },
            enabled = editable,
            placeholder = { Text(if (sleptHereMode) "What was the night like? (optional)" else "Share your experience") },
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
                editable = editable,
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
            PostAltField(
                photoNumber = altIndex + 1,
                alt = item.alt,
                enabled = editable,
                onAltChange = { onAltChange(item.id, it) },
                onDone = { onEditingAltChange(null) },
                modifier = Modifier.focusRequester(altFocus).bringIntoViewRequester(altBringIntoView),
            )
        }
        draft.error?.let { error ->
            Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }
        // A stay within about 100 m, or on a point someone put on Pubky, sends its photos without their spot (PlaceComposerDraft.sendPhotos).
        if (draft.photos.any { it.photo.keptLocation } &&
            !draft.photosWithoutLocation(spotChoice = onSpotChange != null, geoPoint = geoPoint)
        ) {
            Text(
                "Camera photo keeps its location (Photo locations: Public).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (onChoosePhotos != null) {
            val atLimit = maxPhotos != null && draft.photos.size >= maxPhotos
            AddPhotosButton(
                enabled = editable && !draft.preparing && !atLimit,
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
internal fun PostAltField(
    photoNumber: Int,
    alt: String,
    enabled: Boolean,
    onAltChange: (String) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = "Alt text for photo $photoNumber (optional)"
    val altLen = altLength(alt)
    val showAltCount = altLen >= ALT_MAX - ALT_COUNT_FROM
    OutlinedTextField(
        value = alt,
        onValueChange = { if (enabled) onAltChange(it) },
        enabled = enabled,
        label = { Text(label) },
        placeholder = { Text("For people who cannot see this photo") },
        supportingText = if (showAltCount) ({ Text(countText(altLen, ALT_MAX)) }) else null,
        isError = altLen > ALT_MAX,
        trailingIcon = {
            IconButton(onClick = onDone, enabled = enabled) {
                Icon(AppIcons.Check, contentDescription = "Done")
            }
        },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier = modifier.fillMaxWidth().floatingLabelClearance(label),
    )
}

@Composable
private fun StarsRow(
    rating: Int,
    enabled: Boolean,
    onRatingChange: (Int) -> Unit,
) {
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        HalfStarPickerRow(rating = rating, enabled = enabled, onRatingChange = onRatingChange)
        if (rating in TypedLimits.RATING_MIN_HALF_STARS..TypedLimits.RATING_MAX_HALF_STARS) {
            Text(
                ratingStarsText(rating),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ThumbnailStrip(
    photos: List<ComposerPhoto>,
    preparing: Boolean,
    editable: Boolean,
    editingAltId: Int?,
    onToggleAlt: (Int) -> Unit,
    onRemovePhoto: (Int) -> Unit,
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
        itemsIndexed(photos, key = { _, item -> item.id }) { index, item ->
            PhotoThumbnail(
                index = index,
                item = item,
                editable = editable,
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
    editable: Boolean,
    altEditing: Boolean,
    onToggleAlt: () -> Unit,
    onRemove: () -> Unit,
) {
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
        ThumbnailRemoveBadge(
            index = index,
            enabled = editable,
            onRemove = onRemove,
            modifier = Modifier.align(Alignment.TopEnd),
        )
        ThumbnailAltBadge(
            index = index,
            alt = item.alt,
            enabled = editable,
            altEditing = altEditing,
            onToggleAlt = onToggleAlt,
            modifier = Modifier.align(Alignment.BottomStart),
        )
    }
}

@Composable
internal fun ThumbnailRemoveBadge(
    index: Int,
    enabled: Boolean,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .size(TouchTarget)
            .semantics { contentDescription = "Remove photo ${index + 1}" }
            .clickable(enabled = enabled, role = Role.Button, onClick = onRemove)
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
}

@Composable
internal fun ThumbnailAltBadge(
    index: Int,
    alt: String,
    enabled: Boolean,
    altEditing: Boolean,
    onToggleAlt: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasAlt = photoAlt(alt) != null
    val altError = altLength(alt) > ALT_MAX
    val colors = MaterialTheme.colorScheme
    Box(
        modifier
            .heightIn(min = TouchTarget)
            .widthIn(min = TouchTarget)
            .clickable(
                enabled = enabled,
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
                    TextIcon(AppIcons.Check, contentDescription = null, size = AltCheckIconSize)
                }
            }
        }
    }
}

@Composable
internal fun AddPhotosButton(
    enabled: Boolean,
    onChoose: () -> Unit,
    onTake: (() -> Unit)?,
) {
    var menuOpen by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) { if (!enabled) menuOpen = false }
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

/** Said on every stay: it tells where someone slept and when ("Tonight" is where they are now). */
internal const val SLEPT_HERE_PUBLIC = "Public: anyone can see this place and date."

@Composable
private fun SleptHereFields(
    draft: PlaceComposerDraft,
    today: LocalDate,
    editable: Boolean,
    onNightChoiceChange: (SleptNightChoice) -> Unit,
    onEarlierDateChange: (String) -> Unit,
    onQuietToggle: (SleptQuiet) -> Unit,
    onLevelToggle: (SleptLevel) -> Unit,
    onSurroundingsToggle: (SleptSurroundings) -> Unit,
    onLegalSignsToggle: (SleptLegalSigns) -> Unit,
    onSpotChange: ((SleptSpot) -> Unit)?,
    roundedPoint: GeoPoint?,
) {
    val resolvedNight = draft.resolvedNightDate(today)
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Text("Night", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            for (choice in SleptNightChoice.entries) {
                FilterChip(
                    selected = draft.nightChoice == choice,
                    onClick = { if (editable) onNightChoiceChange(choice) },
                    enabled = editable,
                    label = { Text(choice.label) },
                )
            }
        }
        if (draft.nightChoice == SleptNightChoice.Earlier) {
            val invalidEarlier = draft.earlierDateText.isNotBlank() && resolvedNight == null
            OutlinedSingleLineField(
                value = draft.earlierDateText,
                onValueChange = { if (editable) onEarlierDateChange(it) },
                enabled = editable,
                label = { Text("Date") },
                placeholder = { Text("YYYY-MM-DD") },
                isError = invalidEarlier,
                supportingText =
                    if (invalidEarlier) {
                        { Text("Enter YYYY-MM-DD (not in the future)") }
                    } else {
                        null
                    },
                modifier = Modifier.fillMaxWidth().floatingLabelClearance("Date"),
            )
        }
        Text(
            text = resolvedNight?.let { "Night of ${dateText(it)}" } ?: "Pick a valid date",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // TalkBack hears this line on the globe beside Post, before Post, so it is not read a second time here.
        Text(
            text = SLEPT_HERE_PUBLIC,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { hideFromAccessibility() },
        )
    }
    // A spot no map has is a point of the user's own: it may be where they sleep tonight, so it can be blurred.
    onSpotChange?.let { onSpot ->
        Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            Text("Spot", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                for (spot in SleptSpot.entries) {
                    FilterChip(
                        selected = draft.spot == spot,
                        onClick = { if (editable) onSpot(spot) },
                        enabled = editable,
                        label = { Text(spot.label) },
                    )
                }
            }
            // The title names the pin's own point; this says where a rounded stay really goes.
            if (draft.spot == SleptSpot.Rounded && roundedPoint != null) {
                Text(
                    text = "Posted at ${formatCoordinate(roundedPoint.lat)}, ${formatCoordinate(roundedPoint.lon)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    SleptChipGroup(
        title = "Noise",
        entries = SleptQuiet.entries,
        selected = draft.quiet,
        label = { it.label },
        enabled = editable,
        onToggle = onQuietToggle,
    )
    SleptChipGroup(
        title = "Ground",
        entries = SleptLevel.entries,
        selected = draft.level,
        label = { it.label },
        enabled = editable,
        onToggle = onLevelToggle,
    )
    SleptChipGroup(
        title = "Surroundings",
        entries = SleptSurroundings.entries,
        selected = draft.surroundings,
        label = { it.label },
        enabled = editable,
        onToggle = onSurroundingsToggle,
    )
    SleptChipGroup(
        title = "Legal signs seen",
        entries = SleptLegalSigns.entries,
        selected = draft.legalSigns,
        label = { it.label },
        enabled = editable,
        onToggle = onLegalSignsToggle,
    )
}

@Composable
private fun <T> SleptChipGroup(
    title: String,
    entries: List<T>,
    selected: T?,
    label: (T) -> String,
    enabled: Boolean,
    onToggle: (T) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Text(title, style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            for (item in entries) {
                FilterChip(
                    selected = selected == item,
                    onClick = { if (enabled) onToggle(item) },
                    enabled = enabled,
                    label = { Text(label(item)) },
                )
            }
        }
    }
}
