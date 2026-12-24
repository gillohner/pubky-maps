package to.pubky.maps.place

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.account.shortPubkyId
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.LinkProvider
import to.pubky.maps.links.OpenInAction
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.ui.AppDropdownMenu
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.LOADING
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.SkeletonBar
import to.pubky.maps.ui.SkeletonBlock
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.TextIcon
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.successColor
import to.pubky.maps.write.KeptLine
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.OwnPlace
import to.pubky.maps.write.inlineTagDone
import to.pubky.maps.write.inlineTagFeedback
import to.pubky.maps.write.inlineTagInput
import to.pubky.maps.write.mergeOwnTags
import to.pubky.maps.write.ownPostRows
import to.pubky.maps.write.pendingText
import to.pubky.maps.write.tagSuggestions
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** What the place page can do, wired by the map. */
data class PlacePageActions(
    val onClose: () -> Unit,
    /** Shares the place; null where sharing is not available. */
    val onShare: (() -> Unit)?,
    /** The "Open in" apps switched on in settings, installed ones first. */
    val openIn: List<OpenInAction>,
    val onOpenIn: (OpenInAction) -> Unit,
    /** Opens a web, `tel:` or `mailto:` link in another app. */
    val onOpenLink: (String) -> Unit,
    val onLoadMorePosts: () -> Unit,
    /** The user's writes about the place (Save, Tag, Post, Photo, Add to list); null where there are none. */
    val writes: PlaceWriteActions? = null,
    /** Opens directions to the place; null where routing is not available or the place has no point. */
    val onDirections: (() -> Unit)? = null,
    /** The directions open to the place, which take the page's place in its sheet or panel; null when none are open. */
    val directions: DirectionsUi? = null,
    /** Opens a note to OpenStreetMap about a problem with the map at the place; null where notes are not available or the place has no point. */
    val onReportProblem: (() -> Unit)? = null,
    /** The place as the start of directions to other places; null where [onDirections] is. */
    val routeStart: RouteStartChoice? = null,
    /** Street-level photos that show the place, from Panoramax; empty while none are known. */
    val streetPhotos: List<StreetPhoto> = emptyList(),
    /** Opens one of [streetPhotos] in the app's photo viewer. */
    val onOpenStreetPhoto: (StreetPhoto) -> Unit = {},
    /** The next departures when the place is a public transport stop the timetable has; null for other places. */
    val departures: DeparturesState? = null,
    /** The place's typed posts (experimental); null while Settings > Experimental's switch is off. */
    val typed: to.pubky.maps.typed.TypedPlaceUi? = null,
)

/** "Start here" on a place page: the place as the start of directions to the places opened next. */
data class RouteStartChoice(
    /** The place is the chosen start. */
    val chosen: Boolean,
    /** Chooses the place as the start, or clears it when it is. */
    val onToggle: () -> Unit,
)

/** What the user can do on the place page, and what they have about it. */
data class PlaceWriteActions(
    val own: OwnPlace,
    /** The signed-in user, null when signed out. */
    val viewer: String?,
    /** Saves the place, or removes it when it is saved. */
    val onToggleSave: () -> Unit,
    /** Called when opening inline tagging; when [signInToTag] is true, asks the user to sign in first. */
    val onTag: () -> Unit,
    /** Tags the place with a label people used, or removes the user's own tag. */
    val onToggleTag: (String) -> Unit,
    val onPost: () -> Unit,
    val onPhoto: () -> Unit,
    val onAddToList: () -> Unit,
    /** Opening inline tagging or tapping a tag needs sign-in first (user is signed out). */
    val signInToTag: Boolean = false,
    /** Writes wait for the homeserver (no connection, or [busy]). */
    val waiting: Boolean = false,
    val busy: Boolean = false,
    /** Opens the typed post page (experimental); null while Settings > Experimental's switch is off. */
    val onTypedPost: (() -> Unit)? = null,
)

/** The place page's clock and language, passed in so screenshots and tests are fixed. */
data class PlacePageContext(
    /** The time at the place ([PlaceClock.at]), for its opening hours. */
    val now: LocalDateTime,
    val nowMillis: Long,
    /** The phone's zone, for when posts were written and the page was kept. */
    val timeZone: TimeZone,
    /** The phone's language (ISO 639-1), for which Wikipedia to link. */
    val language: String,
    /** How far the place is from the user ("1.2 km"), null when unknown. */
    val distance: String?,
    /** The app whose link opened the place, null when it was not a link. */
    val provider: LinkProvider? = null,
)

/**
 * The top of the place page: its name, one line ("Café · 790 m · Open · Closes 18:00") and the
 * actions ([PlaceActionBar]). On a phone it is what the sheet shows at its lowest stop: Directions
 * and Bookmark there, Share and More once the sheet is [expanded] above it; the panel beside the map
 * shows all of them and Close ([onClose]).
 * While the sheet is at its lowest stop the page under the header is out of TalkBack's reach, so the
 * name says "Loading…" there while a part of the page still loads.
 */
@Composable
fun PlaceHeader(
    page: PlacePageState,
    context: PlacePageContext,
    actions: PlacePageActions,
    modifier: Modifier = Modifier,
    expanded: Boolean = true,
    onClose: (() -> Unit)? = null,
    /** The page under the header is out of TalkBack's reach though the sheet is above its lowest stop (a header that scrolls with it). */
    pageHidden: Boolean = false,
    onOpenTag: (() -> Unit)? = null,
) {
    val headerActions =
        if (onOpenTag != null && actions.writes != null) {
            actions.copy(writes = actions.writes.copy(onTag = onOpenTag))
        } else {
            actions
        }
    Column(modifier.padding(start = Space.lg, end = if (onClose != null) Space.xs else Space.lg, bottom = Space.md)) {
        Row(verticalAlignment = Alignment.Top) {
            Text(
                text = page.title,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .weight(1f)
                        .padding(top = if (onClose != null) Space.sm else 0.dp)
                        .semantics {
                            heading()
                            if ((!expanded || pageHidden) && page.loading.isNotEmpty()) stateDescription = LOADING
                        },
            )
            if (onClose != null) IconButton(onClick = onClose) { Icon(AppIcons.Close, contentDescription = "Close") }
        }
        PlaceLine(page, context, Modifier.padding(top = Space.xs, end = if (onClose != null) Space.md else 0.dp))
        PlaceActionBar(placeActionBar(headerActions), expanded = expanded, modifier = Modifier.padding(top = Space.md))
    }
}

/**
 * The one line under the name: what the place is, how far it is, and whether it is open now, in the
 * theme's green when open and its error red when closed. While the card of an OpenStreetMap place
 * loads, a grey bar holds the hours' place, so the line does not grow when they come. An event's
 * line says when it is in place of what it is ([eventLine]), as its search row does: green while
 * under way, red once over, cancelled or put off.
 */
@Composable
private fun PlaceLine(
    page: PlacePageState,
    context: PlacePageContext,
    modifier: Modifier = Modifier,
) {
    page.card?.event?.let { event ->
        EventPlaceLine(page, event, context, modifier)
        return
    }
    val facts = listOfNotNull(page.categoryText(), context.distance).joinToString(" · ")
    val hours =
        page.osm
            ?.openingHours
            ?.let(OpeningSchedule::parse)
            ?.let { openingLine(it.status(context.now), context.now) }
    val loading = hours == null && page.holdsHoursLine
    if (facts.isEmpty() && hours == null && !loading) return
    val style = MaterialTheme.typography.bodyMedium
    val hoursColor = if (hours?.open == true) successColor else MaterialTheme.colorScheme.error
    val text =
        buildAnnotatedString {
            append(facts)
            if (hours != null) {
                if (facts.isNotEmpty()) append(" · ")
                withStyle(SpanStyle(color = hoursColor)) { append(hours.text) }
            } else if (loading && facts.isNotEmpty()) {
                append(" ·")
            }
        }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (text.isNotEmpty()) Text(text, style = style, modifier = Modifier.weight(1f, fill = false))
        if (loading) HoursLineLoading(Modifier.padding(start = if (text.isNotEmpty()) Space.sm else 0.dp))
    }
}

/** [PlaceLine] of an event: "Tomorrow, 19:00–22:00 · 850 m", its time in the event's own zone. */
@Composable
private fun EventPlaceLine(
    page: PlacePageState,
    event: CardEvent,
    context: PlacePageContext,
    modifier: Modifier = Modifier,
) {
    val zone = event.zoneOf(page.place.point ?: page.card?.point, context.timeZone)
    val line = eventLine(event, Instant.fromEpochMilliseconds(context.nowMillis), zone)
    val color =
        when (line.tone) {
            EventTone.Now -> successColor
            EventTone.Off -> MaterialTheme.colorScheme.error
            EventTone.Plain -> Color.Unspecified
        }
    val text =
        buildAnnotatedString {
            withStyle(SpanStyle(color = color)) { append(line.text) }
            context.distance?.let { append(" · $it") }
        }
    Text(text, style = MaterialTheme.typography.bodyMedium, modifier = modifier)
}

/**
 * The room of the opening-hours line while the card that may bring it loads: a grey bar, as the
 * page's other loading lines, in a line of the hours' own text height at every font size, so the
 * header (and the phone sheet's lowest stop) does not grow when the hours come. TalkBack skips it.
 * One line: hours that wrap at a large font in a narrow panel still add their second line.
 */
@Composable
private fun HoursLineLoading(modifier: Modifier = Modifier) {
    Box(modifier.clearAndSetSemantics {}, contentAlignment = Alignment.CenterStart) {
        Text(" ", style = MaterialTheme.typography.bodyMedium)
        SkeletonBar(Modifier.width(96.dp))
    }
}

@Composable
private fun OfflineNote(
    page: PlacePageState,
    context: PlacePageContext,
) {
    if (!page.offline) return
    val saved = page.shownAt?.let { Instant.fromEpochMilliseconds(it).toLocalDateTime(context.timeZone) }
    val text =
        when {
            saved != null -> "Offline: showing the copy from ${savedText(saved)}."
            PlacePart.Card in page.failed && PlacePart.Social in page.failed -> "Offline: Pubky details could not load."
            else -> "Some Pubky details could not load."
        }
    NoteWithIcon(AppIcons.CloudOff, text)
}

/** What TalkBack says of the clock on a post or collection that waits to be sent. */
internal const val NOT_SENT_YET = "Not sent yet"

/** Draws a remote image (see [LocalRemoteImage]). */
typealias RemoteImageContent = @Composable (
    url: String,
    contentDescription: String?,
    modifier: Modifier,
    placeholder: Boolean,
    contentScale: ContentScale,
    onError: () -> Unit,
) -> Unit

/**
 * Draws a remote image: a grey placeholder while it loads when [placeholder] is set (else nothing, so
 * what is under it shows), scaled into its bounds by `contentScale` (pages crop, the photo viewer fits),
 * [onError] when it cannot be loaded (the caller then leaves it out). The app uses Coil; screenshot
 * tests provide a local stand-in, since images load over the network.
 */
val LocalRemoteImage =
    staticCompositionLocalOf<RemoteImageContent> {
        { url, contentDescription, modifier, placeholder, contentScale, onError ->
            val grey = if (placeholder) ColorPainter(MapSurfaces.skeleton) else null
            AsyncImage(
                model = url,
                contentDescription = contentDescription,
                modifier = modifier,
                placeholder = grey,
                error = grey,
                onError = { onError() },
                contentScale = contentScale,
            )
        }
    }

/** A remote image that is left out once it fails to load. */
@Composable
private fun RemoteImage(
    url: String,
    contentDescription: String?,
    modifier: Modifier,
    onFailed: () -> Unit = {},
    overlay: @Composable BoxScope.() -> Unit = {},
) {
    var failed by remember(url) { mutableStateOf(false) }
    if (failed) return
    Box(modifier) {
        LocalRemoteImage.current(url, contentDescription, Modifier.matchParentSize(), true, ContentScale.Crop) {
            failed = true
            onFailed()
        }
        overlay()
    }
}

/**
 * The page under the header: where the place is (its address, its district and town, where a link
 * came from), the offline note, then the sections, each shown only when it has something and each
 * from its own source: a stop's departures, the card's photo
 * and text (else the text of the file the place came from), OSM details, Pubky Tags, Photos, Posts and
 * Collections, "Also on", street-level photos and the data credits (with the card text's credit).
 * A part that still loads shows grey bars of its shape, which cross-fade to it. Signed in, the Pubky
 * sections that have nothing give way to one **Add** row; what waits to be sent has a clock, which a
 * line at the top explains once.
 */
@Composable
fun PlaceSections(
    page: PlacePageState,
    context: PlacePageContext,
    actions: PlacePageActions,
    modifier: Modifier = Modifier,
    tagEditing: Boolean? = null,
    onTagEditingChange: ((Boolean) -> Unit)? = null,
) {
    Column(modifier) {
        val writes = actions.writes
        val viewer = writes?.viewer ?: page.viewer
        val tags = mergeOwnTags(page.tags, writes?.own?.labels, viewer)
        val pendingTags =
            writes
                ?.own
                ?.tags
                .orEmpty()
                .filter { it.pending }
                .map { it.label }
                .toSet()
        val ownRows =
            if (writes != null &&
                viewer != null
            ) {
                ownPostRows(writes.own.posts + writes.own.photos, page.posts, viewer)
            } else {
                emptyList()
            }
        val ownLists = writes?.own?.lists.orEmpty()
        val waiting = pendingTags.isNotEmpty() || ownRows.any { it.pending } || ownLists.any { it.pending }
        var localTagEditing by rememberSaveable(page.place.uri) { mutableStateOf(false) }
        val editingTag = tagEditing ?: localTagEditing
        val setEditingTag: (Boolean) -> Unit =
            onTagEditingChange ?: { localTagEditing = it }
        // Grey bars say "Loading…" once on the page: the first part that loads says it.
        var loadingSaid = page.cardLoading
        val tagsLoading = PlacePart.Social in page.loading && tags.isEmpty()
        val tagsSay = tagsLoading && !loadingSaid
        loadingSaid = loadingSaid || tagsLoading
        if (tagsLoading || tags.isNotEmpty() || writes != null) {
            Loading(tagsLoading, skeleton = { TagsSkeleton(spoken = tagsSay) }) {
                InlineTags(
                    placeUri = page.place.uri,
                    tags = tags,
                    people = page.people,
                    viewer = viewer,
                    pending = pendingTags,
                    writes = writes,
                    suggestions = tagSuggestions(page, tags.filter { it.mine }.map { it.label }.toSet()),
                    editing = editingTag,
                    onEditingChange = setEditingTag,
                )
            }
        }
        PlaceIntro(page, context, actions, waiting = waiting)
        val card = page.card
        // What a stop's page is opened for, as Google Maps has it first.
        actions.departures?.let { DeparturesSection(it, card?.name ?: page.place.name, context, actions.onOpenLink) }
        val wikiUrl = page.wikipedia?.url ?: card?.alsoOn?.let { alsoOnWikipediaUrl(it, context.language) }
        val hasAbout = page.wikipedia != null || card?.description != null
        val wikivoyage = page.wikivoyage
        Loading(page.cardLoading, skeleton = { SkeletonBlock(listOf(1f, 0.8f, 0.6f)) }) {
            Column {
                card?.image?.let { image -> CardImage(image, card.credit("image"), actions) }
                if (hasAbout) {
                    AboutSection(page, wikiUrl, actions)
                } else {
                    // A GPX waypoint's description from its file (not a Wikipedia introduction).
                    page.place.description?.let { Description(it) }
                }
                wikivoyage?.let { TravelGuideSection(page.place.uri, it, actions) }
                val osm = page.osm
                val organizer = card?.event?.organizer?.takeIf { organizerText(it) != null }
                // The details come with the card: with no card shown yet, a section of coordinates alone would
                // grow and then jump when the card's rows arrive above them. A card from the cache is the page as it will
                // stay, so its coordinates show at once: waiting for the fresh card would push every section
                // under Details down by a row when it comes.
                val coordinates = page.coordinatesText
                if (osm != null || organizer != null || coordinates != null) {
                    DetailsSection(osm, organizer, coordinates, context, actions)
                }
            }
        }
        val addable = mutableListOf<AddKind>()
        val photos = (ownRows.flatMap { it.images } + page.photos).distinctBy { it.url }
        val posts = ownRows.filter { it.images.isEmpty() || it.content.isNotEmpty() } + page.posts
        val postsLoading = PlacePart.Posts in page.loading && photos.isEmpty() && posts.isEmpty()
        val postsSay = postsLoading && !loadingSaid
        loadingSaid = loadingSaid || postsLoading
        Loading(postsLoading, skeleton = { SectionSkeleton(spoken = postsSay) }) {
            Column {
                if (photos.isNotEmpty()) PhotosSection(photos, actions)
                if (posts.isNotEmpty()) {
                    SectionTitle(
                        "Posts",
                        action = writes?.let { w -> { SectionAction(AppIcons.Post, "Write a post", w.onPost) } },
                        actionInset = SectionActionInset,
                    )
                    posts.forEach { post -> PostRow(post, page.people[post.author], context) }
                    if (page.morePosts) MorePostsRow(page.loadingMorePosts, actions.onLoadMorePosts)
                }
            }
        }
        if (photos.isEmpty()) addable += AddKind.Photo
        if (posts.isEmpty()) addable += AddKind.Post
        // Typed posts (experimental): both are null while their switch is off.
        if (writes?.onTypedPost != null || actions.typed != null) TypedPostsSection(writes, actions.typed, context)
        // The user's own lists are known from their homeserver: one that no longer holds the place is left out.
        val lists = page.lists.filterNot { it.uri in writes?.own?.allLists.orEmpty() && ownLists.none { own -> own.uri == it.uri } }
        val listed = lists.isNotEmpty() || ownLists.isNotEmpty() || page.listCount > 0
        val listsLoading = PlacePart.Lists in page.loading && !listed
        val listsSay = listsLoading && !loadingSaid
        Loading(listsLoading, skeleton = { SectionSkeleton(spoken = listsSay) }) {
            if (listed) ListsSection(lists, page.listCount, ownLists, page.people, writes)
        }
        if (!listed) addable += AddKind.Collection
        // Each Pubky section with nothing in it gives way to one row of what can be added, once every
        // part has answered: a row shown while one still loads would lose a button when it comes.
        val pubkyLoading = page.loading.any { it != PlacePart.Card }
        if (writes != null && !pubkyLoading && addable.isNotEmpty()) AddRow(addable, writes)
        if (page.nothingOnPubky && writes == null) NothingOnPubky()
        val alsoOn =
            card
                ?.let {
                    alsoOnShown(
                        it.alsoOn,
                        page.place.uri,
                        context.language,
                        hasWebsite = page.osm?.website != null,
                        hasWikipedia = hasAbout && wikiUrl != null,
                        hasWikivoyage = wikivoyage != null,
                    )
                }.orEmpty()
        if (alsoOn.isNotEmpty()) AlsoOnSection(alsoOn, actions)
        // From outside Pubky, as "Also on": after the Pubky sections, before the map problem button.
        if (actions.streetPhotos.isNotEmpty()) StreetPhotosSection(actions.streetPhotos, actions.onOpenStreetPhoto, actions.onOpenLink)
        // After the card, as the coordinates: under a loading page it would drop down as the sections come.
        if (!page.cardLoading) actions.onReportProblem?.let { ReportProblemButton(it) }
        DataCredits(page)
    }
}

/**
 * Under the header: the place's address (else its district and town, else while the card loads its
 * coordinates, and where a link came from), the offline note, "Directions to other places start
 * here." while the place is the chosen start, and, while something of the user's waits to be sent,
 * the one line that says what the clock on it means.
 */
@Composable
private fun PlaceIntro(
    page: PlacePageState,
    context: PlacePageContext,
    actions: PlacePageActions,
    waiting: Boolean,
) {
    val detail = page.detailText(context.provider)
    val start = actions.routeStart?.chosen == true
    if (detail == null && !page.offline && !start && !waiting) return
    Column(Modifier.padding(horizontal = Space.lg).padding(bottom = Space.sm), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        detail?.let { DetailLine(it, page.streetAddress) }
        OfflineNote(page, context)
        if (start) SmallText("Directions to other places start here.")
        if (waiting) {
            val writes = actions.writes
            NoteWithIcon(AppIcons.Schedule, pendingText(writes?.waiting == true, writes?.busy == true))
        }
    }
}

/** A small line with its icon: the offline note, the clock's meaning. */
@Composable
private fun NoteWithIcon(
    icon: ImageVector,
    text: String,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextIcon(icon, contentDescription = null, size = 16.sp, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(Space.sm))
        SmallText(text)
    }
}

/**
 * [content] once it has loaded, else [skeleton] in its place; the two cross-fade, and the page under
 * them moves with the spatial spring as the height changes.
 */
@Composable
private fun Loading(
    loading: Boolean,
    skeleton: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    AnimatedContent(
        targetState = loading,
        transitionSpec = {
            (fadeIn(Motion.effects()) togetherWith fadeOut(Motion.effectsFast()))
                .using(SizeTransform(clip = false) { _, _ -> Motion.spatial() })
        },
        label = "loading",
    ) { isLoading -> if (isLoading) skeleton() else content() }
}

/** Grey bars for a Pubky section still loading: a title and two lines. */
@Composable
private fun SectionSkeleton(spoken: Boolean) {
    Column(Modifier.padding(top = Space.md)) {
        SkeletonBlock(listOf(0.4f, 1f, 0.7f), spoken = spoken)
    }
}

/** What the Add row offers in place of a Pubky section that has nothing. */
internal enum class AddKind(
    val label: String,
) {
    Photo("Photo"),
    Post("Post"),
    Collection("Collection"),
}

/**
 * One row in place of the empty Photos, Posts and Collections sections: "Add" and a button for
 * each, as Google Maps' "Add photos" and "Write a review" sit together under a place with none.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AddRow(
    kinds: List<AddKind>,
    writes: PlaceWriteActions,
) {
    Column {
        SectionTitle("Add")
        // Buttons 40 dp high in their 48 dp touch targets: lines that wrap are 8 dp apart.
        FlowRow(Modifier.padding(horizontal = Space.lg), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            kinds.forEach { kind ->
                val (icon, onClick) =
                    when (kind) {
                        AddKind.Photo -> AppIcons.AddPhoto to writes.onPhoto
                        AddKind.Post -> AppIcons.Post to writes.onPost
                        AddKind.Collection -> AppIcons.AddToList to writes.onAddToList
                    }
                OutlinedButton(onClick = onClick, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
                    LabelIcon(icon)
                    Spacer(Modifier.width(Space.sm))
                    Text(kind.label)
                }
            }
        }
    }
}

/**
 * A section's title, its [action] (an add button, a badge) at the end of the same line while the
 * title fits beside it on one line, else under the title, its visible start ([actionInset] inside
 * its bounds) in line with the title's, so a long title at a large font keeps its words whole
 * instead of breaking inside them in the room the action leaves.
 */
@Composable
internal fun SectionTitle(
    text: String,
    action: (@Composable () -> Unit)? = null,
    actionInset: Dp = 0.dp,
) {
    Column {
        if (action == null) {
            SectionTitleText(text, Modifier.fillMaxWidth())
            return@Column
        }
        Layout(content = {
            SectionTitleText(text)
            action()
        }) { measurables, constraints ->
            val (title, button) = measurables
            val width = constraints.maxWidth
            val underStart = (SectionTitleStart - actionInset).roundToPx()
            val actionPlaceable =
                button.measure(
                    Constraints(maxWidth = (width - underStart).coerceAtLeast(0), maxHeight = constraints.maxHeight),
                )
            val besideEnd = 8.dp.roundToPx()
            val besideTop = 8.dp.roundToPx()
            val room = width - actionPlaceable.width - besideEnd
            if (title.maxIntrinsicWidth(constraints.maxHeight) <= room) {
                // As a Row centring the title and the action (8 dp from its top and end) on one line.
                val titlePlaceable = title.measure(Constraints.fixedWidth(room.coerceAtLeast(0)))
                val boxHeight = actionPlaceable.height + besideTop
                val height = maxOf(titlePlaceable.height, boxHeight)
                layout(width, height) {
                    titlePlaceable.placeRelative(0, Alignment.CenterVertically.align(titlePlaceable.height, height))
                    actionPlaceable.placeRelative(room, Alignment.CenterVertically.align(boxHeight, height) + besideTop)
                }
            } else {
                val titlePlaceable = title.measure(Constraints.fixedWidth(width))
                layout(width, titlePlaceable.height + actionPlaceable.height) {
                    titlePlaceable.placeRelative(0, 0)
                    actionPlaceable.placeRelative(underStart, titlePlaceable.height)
                }
            }
        }
    }
}

@Composable
private fun SectionTitleText(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        modifier =
            modifier
                .padding(start = SectionTitleStart, end = Space.lg, top = Space.xl, bottom = Space.sm)
                .semantics { heading() },
    )
}

private val SectionTitleStart = 16.dp

/** Where a [SectionAction]'s icon starts inside it: its text button's padding. */
internal val SectionActionInset = ButtonDefaults.TextButtonContentPadding.calculateStartPadding(LayoutDirection.Ltr)

/** Where a tag pill's or `+ Tag`'s leading icon starts: Material's chip with a leading icon. */
private val ChipIconStart = 8.dp

/** The gap between a tag pill's or `+ Tag`'s leading icon and its words, as Material's chips. */
private val ChipIconGap = 8.dp

/** A section's add button beside its title ("Write a post", "Add to collection"). */
@Composable
internal fun SectionAction(
    icon: ImageVector,
    text: String,
    onClick: () -> Unit,
) {
    TextButton(onClick = onClick, modifier = Modifier.heightIn(min = TouchTarget)) {
        LabelIcon(icon)
        Spacer(Modifier.width(Space.sm))
        Text(text)
    }
}

/** The clock on what waits to be sent; the line at the page's top says what it means. */
@Composable
private fun WaitingMark(modifier: Modifier = Modifier) {
    TextIcon(
        AppIcons.Schedule,
        contentDescription = NOT_SENT_YET,
        size = 16.sp,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

/** Small text that must stay readable: 12 sp, the theme's secondary text colour (WCAG AA on its surfaces). */
@Composable
internal fun SmallText(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = modifier)
}

/** The card's image with its credit as a small strip over its bottom edge; tapping the strip opens the licence. */
@Composable
private fun CardImage(
    url: String,
    credit: PlaceCredit?,
    actions: PlacePageActions,
) {
    RemoteImage(
        url,
        contentDescription = "Photo of the place",
        modifier =
            Modifier
                .padding(horizontal = Space.lg, vertical = Space.sm)
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(MaterialTheme.shapes.medium),
    ) {
        credit?.let {
            Text(
                creditText("Photo", it),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.6f))
                        .then(
                            it.link?.let { link -> Modifier.clickable(onClickLabel = it.linkLabel) { actions.onOpenLink(link) } }
                                ?: Modifier,
                        ).padding(horizontal = Space.sm, vertical = Space.xs),
            )
        }
    }
}

@Composable
private fun Description(text: String) {
    Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.sm))
}

@Composable
private fun AboutSection(
    page: PlacePageState,
    wikiUrl: String?,
    actions: PlacePageActions,
) {
    val wikipedia = page.wikipedia
    val card = page.card
    val text = wikipedia?.extract ?: card?.description ?: return
    val cardCredit = if (wikipedia == null) card?.credit("description") else null
    val fromWikipedia = wikipedia != null || cardCredit?.provider == "wikipedia"
    WikiSummarySection(
        placeUri = page.place.uri,
        title = "About",
        text = text,
        readUrl = wikiUrl,
        readLabel = "Read on Wikipedia",
        creditText = if (fromWikipedia) "Wikipedia, CC BY-SA 4.0" else cardCredit?.let { creditText("Text", it) },
        creditUrl = if (fromWikipedia) httpLink(cardCredit?.licenseUrl) ?: ServerDefaults.CC_BY_SA_4_URL else cardCredit?.link,
        creditLabel = if (fromWikipedia) "Open the licence" else cardCredit?.linkLabel,
        onOpenLink = actions.onOpenLink,
    )
}

@Composable
private fun TravelGuideSection(
    placeUri: String,
    guide: WikipediaSummary,
    actions: PlacePageActions,
) {
    WikiSummarySection(
        placeUri = placeUri,
        title = "Travel guide",
        text = guide.extract,
        readUrl = guide.url,
        readLabel = "Read on Wikivoyage",
        creditText = "Wikivoyage, CC BY-SA 4.0",
        creditUrl = ServerDefaults.CC_BY_SA_4_URL,
        creditLabel = "Open the licence",
        onOpenLink = actions.onOpenLink,
    )
}

@Composable
private fun WikiSummarySection(
    placeUri: String,
    title: String,
    text: String,
    readUrl: String?,
    readLabel: String,
    creditText: String?,
    creditUrl: String?,
    creditLabel: String?,
    onOpenLink: (String) -> Unit,
) {
    var expanded by remember(placeUri, title) { mutableStateOf(false) }
    var hasOverflow by remember(placeUri, title, text) { mutableStateOf(false) }

    Column {
        SectionTitle(title)
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = if (expanded) Int.MAX_VALUE else 4,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { result -> if (!expanded) hasOverflow = result.hasVisualOverflow },
            modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.xs),
        )
        if (hasOverflow && !expanded) {
            TextButton(
                onClick = { expanded = true },
                modifier = Modifier.padding(horizontal = Space.lg - SectionActionInset).heightIn(min = TouchTarget),
            ) {
                Text("More")
            }
        }
        if (readUrl != null) {
            OutlinedButton(
                onClick = { onOpenLink(readUrl) },
                contentPadding = PaddingValues(horizontal = 16.dp),
                modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.xs).heightIn(min = TouchTarget),
            ) {
                Text(readLabel)
            }
        }
        if (creditText != null) {
            SmallText(
                creditText,
                creditUrl
                    ?.let { link ->
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = TouchTarget)
                            .clickable(onClickLabel = creditLabel) { onOpenLink(link) }
                            .padding(horizontal = Space.lg)
                            .wrapContentHeight(Alignment.CenterVertically)
                    } ?: Modifier.padding(horizontal = Space.lg, vertical = Space.xs),
            )
        }
    }
}

/** OpenStreetMap's details and event organiser of the place, then its coordinates (last, as CoMaps and OsmAnd list them). */
@Composable
private fun DetailsSection(
    osm: OsmDetails?,
    organizer: EventOrganizer?,
    coordinates: String?,
    context: PlacePageContext,
    actions: PlacePageActions,
) {
    Column {
        SectionTitle("Details")
        organizer?.let { OrganizerRow(it, actions) }
        osm?.let { OsmDetailRows(it, context, actions) }
        coordinates?.let { CoordinatesRow(it) }
    }
}

@Composable
private fun OrganizerRow(
    organizer: EventOrganizer,
    actions: PlacePageActions,
) {
    val text = organizerText(organizer) ?: return
    val url = organizer.url
    DetailRow(
        icon = AppIcons.Business,
        text = text,
        clickLabel = if (url != null) "Open the organiser's page" else null,
        onClick = url?.let { { actions.onOpenLink(it) } },
    )
}

@Composable
private fun OsmDetailRows(
    osm: OsmDetails,
    context: PlacePageContext,
    actions: PlacePageActions,
) {
    Column {
        osm.openingHours?.let { HoursRow(it, context) }
        osm.phone?.let { phone ->
            DetailRow(AppIcons.Phone, phone, "Call") { actions.onOpenLink("tel:" + phone.filter { it.isDigit() || it == '+' }) }
        }
        osm.website?.let { site ->
            DetailRow(
                AppIcons.Website,
                webUrlDisplayText(site),
                "Open the website",
            ) { actions.onOpenLink(site) }
        }
        osm.email?.let { mail -> DetailRow(AppIcons.Mail, mail, "Write an email") { actions.onOpenLink("mailto:$mail") } }
        osm.wheelchair?.let { DetailRow(AppIcons.Accessible, it.text) }
        if (osm.cuisine.isNotEmpty()) DetailRow(AppIcons.Restaurant, osm.cuisine.joinToString(", "))
        osm.vegan?.let { DetailRow(AppIcons.Eco, it.text) }
        osm.level?.let { DetailRow(AppIcons.Floor, it) }
        osm.operator?.let { DetailRow(AppIcons.Business, "Run by $it") }
        if (osm.bitcoin.isNotEmpty()) DetailRow(AppIcons.Bolt, "Accepts " + osm.bitcoin.joinToString(", "))
    }
}

@Composable
private fun DetailRow(
    icon: ImageVector,
    text: String,
    /** What TalkBack says a tap does ("Call"); set with [onClick]. */
    clickLabel: String? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = TouchTarget)
                .then(if (onClick != null) Modifier.clickable(onClickLabel = clickLabel, onClick = onClick) else Modifier)
                .padding(horizontal = Space.lg, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(Space.lg))
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = if (onClick != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/**
 * The place's coordinates; a tap copies them, as on CoMaps' and OsmAnd's place pages (Google Maps copies
 * its address and plus code rows the same way). The copy icon says the row copies rather than opens.
 */
@Composable
private fun CoordinatesRow(coordinates: String) {
    val copy = rememberCopyText()
    val mark = rememberCopiedMark()
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = TouchTarget)
                .clickable(onClickLabel = "Copy coordinates") {
                    copy(coordinates)
                    mark.copied()
                }.padding(start = Space.lg, end = Space.lg, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(AppIcons.Place, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(Space.lg))
        Text(coordinates, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(Space.sm))
        if (mark.shown) {
            CopiedText("Copied")
        } else {
            Icon(AppIcons.ContentCopy, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/**
 * The line under what the place is (its address, else its district and town, else while the card
 * loads its coordinates, and where a link came from). When it holds a postal address, a long press copies the address alone, as in CoMaps and OsmAnd; TalkBack offers it as
 * the long-press action. The line then says "Address copied" for a moment: Android 12 and older show
 * nothing when an app copies, and a long press has no other mark of having worked.
 */
@Composable
private fun DetailLine(
    text: String,
    address: String?,
) {
    val copy = rememberCopyText()
    val mark = rememberCopiedMark()
    val haptics = LocalHapticFeedback.current
    val style = MaterialTheme.typography.bodyMedium
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    if (address == null) {
        Text(text, style = style, color = color)
        return
    }
    val copyAddress = {
        copy(address)
        mark.copied()
    }
    Box(
        Modifier
            .pointerInput(address) {
                detectTapGestures(
                    onLongPress = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        copyAddress()
                    },
                )
            }.semantics(mergeDescendants = true) {
                onLongClick("Copy address") {
                    copyAddress()
                    true
                }
            },
    ) {
        // The line stays laid out, hidden from sight and TalkBack, so it keeps its height while it says
        // "Address copied".
        if (mark.shown) {
            Text(text, style = style, color = Color.Transparent, modifier = Modifier.clearAndSetSemantics {})
            CopiedText("Address copied")
        } else {
            Text(text, style = style, color = color)
        }
    }
}

@Composable
private fun CopiedText(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** Whether a row says it copied: for two seconds after its last copy. */
@Stable
private class CopiedMark {
    private var copies by mutableIntStateOf(0)
    var shown by mutableStateOf(false)
        private set

    fun copied() {
        copies++
        shown = true
    }

    @Composable
    fun Timer() {
        // Keyed on the count, so a second copy within the two seconds starts them again.
        LaunchedEffect(copies) {
            if (shown) {
                delay(2.seconds)
                shown = false
            }
        }
    }
}

@Composable
private fun rememberCopiedMark(): CopiedMark = remember { CopiedMark() }.also { it.Timer() }

/**
 * Puts plain text on the clipboard. The newer `LocalClipboard` takes a platform `ClipEntry` that common
 * code cannot build from text on Android; the older clipboard manager takes text on every target.
 */
@Suppress("DEPRECATION")
@Composable
private fun rememberCopyText(): (String) -> Unit {
    val clipboard = LocalClipboardManager.current
    return remember(clipboard) { { text -> clipboard.setText(AnnotatedString(text)) } }
}

/** The opening hours: the week from today, opened with a tap; as written when the page cannot read them. */
@Composable
private fun HoursRow(
    text: String,
    context: PlacePageContext,
) {
    val schedule = OpeningSchedule.parse(text)
    val week = schedule?.let { weekRows(it, context.now.date) }
    var expanded by remember { mutableStateOf(false) }
    Column(
        Modifier
            .fillMaxWidth()
            .then(
                if (week != null) {
                    // As a licence row: TalkBack hears the state and what a tap does once, on the row.
                    Modifier
                        .clickable(onClickLabel = if (expanded) "Hide the week" else "Show the week") { expanded = !expanded }
                        .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                } else {
                    Modifier
                },
            ).padding(horizontal = Space.lg, vertical = Space.md),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.Schedule, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(Space.lg))
            val today = week?.first()
            Text(
                text = if (today != null) "Today: ${today.hours}" else text,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            if (week != null) {
                Icon(if (expanded) AppIcons.ExpandLess else AppIcons.ExpandMore, contentDescription = null)
            }
        }
        if (week != null && expanded) {
            Column(Modifier.padding(start = 40.dp, top = Space.sm), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                week.forEach { row ->
                    val weight = if (row.today) FontWeight.Bold else FontWeight.Normal
                    Row {
                        Text(row.day, style = MaterialTheme.typography.bodyMedium, fontWeight = weight, modifier = Modifier.width(112.dp))
                        Text(row.hours, style = MaterialTheme.typography.bodyMedium, fontWeight = weight)
                    }
                }
            }
        }
        if (schedule?.mentionsHolidays == true) SmallText("Hours may differ on holidays.", Modifier.padding(start = 40.dp, top = Space.xs))
    }
}

/** A person's name, else their short key. */
private fun personName(
    id: String,
    person: PlacePerson?,
): String = person?.name ?: shortPubkyId(id)

/** A person's picture, else the first letter of their name, else a person icon (never a key's first character). */
@Composable
private fun Avatar(
    person: PlacePerson?,
    size: Int = 32,
) {
    Box(
        Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        val initial = person?.name?.firstOrNull { it.isLetter() }
        if (initial != null) {
            Text(
                initial.uppercase(),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.clearAndSetSemantics {},
            )
        } else {
            Icon(
                AppIcons.AccountCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size((size * 3 / 4).dp),
            )
        }
        person?.avatarUrl?.let { url ->
            // No placeholder: the initial or icon under it shows while it loads and when it fails.
            LocalRemoteImage.current(url, null, Modifier.size(size.dp), false, ContentScale.Crop) {}
        }
    }
}

/** Grey chip placeholders while the place's tags load. */
@Composable
private fun TagsSkeleton(spoken: Boolean) {
    Row(
        Modifier
            .padding(horizontal = Space.lg, vertical = Space.xs)
            .clearAndSetSemantics { if (spoken) contentDescription = LOADING },
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        SkeletonBar(Modifier.width(72.dp), height = 32.dp)
        SkeletonBar(Modifier.width(88.dp), height = 32.dp)
    }
}

/**
 * Inline Pubky tags right under the place page's action buttons: chips with counts (the user's own
 * filled), one-tap add/remove with Undo in a snackbar, and a final `+ Tag` chip that turns into a
 * text field in place with suggestion chips below while focused.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InlineTags(
    placeUri: String,
    tags: List<PlaceTag>,
    people: Map<String, PlacePerson>,
    viewer: String?,
    pending: Set<String>,
    writes: PlaceWriteActions?,
    suggestions: List<String>,
    editing: Boolean,
    onEditingChange: (Boolean) -> Unit,
) {
    var text by rememberSaveable(placeUri) { mutableStateOf("") }
    // True while the inline field or one of its suggestion chips holds focus.
    var hasFocus by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    var columnCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var fieldCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var columnSize by remember { mutableStateOf(IntSize.Zero) }
    val imeBottomPx = WindowInsets.ime.getBottom(LocalDensity.current)
    val active = editing && writes != null && !writes.signInToTag
    LaunchedEffect(placeUri, active) {
        if (!active) {
            text = ""
            hasFocus = false
            fieldCoords = null
        } else {
            focusRequester.requestFocus()
        }
    }
    SystemBack(enabled = active) { onEditingChange(false) }
    val mineLabels = remember(tags) { tags.filter { it.mine }.mapTo(HashSet()) { it.label } }
    val feedback = if (active) inlineTagFeedback(text) else null
    val submit: (String) -> Unit = { label ->
        if (label !in mineLabels) writes?.onToggleTag?.invoke(label)
    }
    // Keep the open field, its count/error line and suggestion chips scrolled above the keyboard.
    LaunchedEffect(active, hasFocus, feedback?.text, suggestions, columnSize, imeBottomPx) {
        if (!active) return@LaunchedEffect
        repeat(2) { withFrameNanos {} }
        val col = columnCoords?.takeIf { it.isAttached } ?: return@LaunchedEffect
        val field = fieldCoords?.takeIf { it.isAttached }
        val top = field?.let { col.localPositionOf(it, Offset.Zero).y }?.coerceAtLeast(0f) ?: 0f
        val bottom = columnSize.height.toFloat().coerceAtLeast(top + 1f)
        val width = columnSize.width.toFloat().coerceAtLeast(1f)
        bringIntoViewRequester.bringIntoView(Rect(0f, top, width, bottom))
    }
    Column(
        Modifier
            .padding(bottom = Space.xs)
            .bringIntoViewRequester(bringIntoViewRequester)
            .onGloballyPositioned {
                columnCoords = it
                columnSize = it.size
            }.onFocusChanged { hasFocus = it.hasFocus },
    ) {
        FlowRow(
            modifier = Modifier.padding(horizontal = Space.lg),
            horizontalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            tags.forEach { tag ->
                TagChip(
                    tag = tag,
                    people = people,
                    viewer = viewer,
                    pending = tag.label in pending,
                    writes = writes,
                )
            }
            if (writes != null) {
                if (active) {
                    InlineTagField(
                        text = text,
                        isError = feedback?.isError == true,
                        focusRequester = focusRequester,
                        modifier = Modifier.onGloballyPositioned { fieldCoords = it },
                        onValueChange = { updated ->
                            val result = inlineTagInput(text, updated, mineLabels)
                            text = result.text
                            result.submit?.let(submit)
                        },
                        onDone = {
                            val result = inlineTagDone(text, mineLabels)
                            text = result.text
                            result.submit?.let(submit)
                            if (result.close) onEditingChange(false)
                        },
                        onClose = {
                            if (text.isNotEmpty()) {
                                text = ""
                                focusRequester.requestFocus()
                            } else {
                                onEditingChange(false)
                            }
                        },
                    )
                } else {
                    AddTagChip(
                        onClick = {
                            writes.onTag()
                            if (!writes.signInToTag) onEditingChange(true)
                        },
                    )
                }
            }
        }
        if (feedback != null) {
            Text(
                text = feedback.text,
                style = MaterialTheme.typography.bodySmall,
                color = if (feedback.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier
                        .padding(horizontal = Space.lg, vertical = Space.xs)
                        .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (active && hasFocus && suggestions.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.padding(horizontal = Space.lg),
                horizontalArrangement = Arrangement.spacedBy(Space.sm),
            ) {
                suggestions.forEach { suggestion ->
                    SuggestionTagChip(
                        label = suggestion,
                        onClick = {
                            submit(suggestion)
                            focusRequester.requestFocus()
                        },
                    )
                }
            }
        }
    }
}

private const val SEE_WHO_TAGGED = "See who tagged"

@Composable
private fun TagChip(
    tag: PlaceTag,
    people: Map<String, PlacePerson>,
    viewer: String?,
    pending: Boolean,
    writes: PlaceWriteActions?,
) {
    val toggle = writes?.let { w -> { w.onToggleTag(tag.label) } }
    val taggers = remember(tag, people, viewer) { tagChipPeople(tag, people, viewer) }
    var menuOpen by remember { mutableStateOf(false) }
    val openTaggers: (() -> Unit)? = taggers?.let { { menuOpen = true } }
    val haptics = LocalHapticFeedback.current
    val gestureModifier =
        when {
            toggle != null -> {
                Modifier
                    .combinedClickable(
                        onClickLabel = if (tag.mine) "Remove your tag" else "Tag it ${tag.label} too",
                        role = Role.Button,
                        onLongClickLabel = openTaggers?.let { SEE_WHO_TAGGED },
                        onLongClick = openTaggers,
                        onClick = toggle,
                    ).semantics {
                        if (openTaggers != null) {
                            customActions =
                                listOf(
                                    CustomAccessibilityAction(SEE_WHO_TAGGED) {
                                        openTaggers()
                                        true
                                    },
                                )
                        }
                    }
            }

            openTaggers != null -> {
                Modifier
                    .pointerInput(tag.label, taggers) {
                        detectTapGestures(
                            onLongPress = {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                openTaggers()
                            },
                        )
                    }.semantics(mergeDescendants = true) {
                        onLongClick(SEE_WHO_TAGGED) {
                            openTaggers()
                            true
                        }
                        customActions =
                            listOf(
                                CustomAccessibilityAction(SEE_WHO_TAGGED) {
                                    openTaggers()
                                    true
                                },
                            )
                    }
            }

            else -> {
                Modifier
            }
        }
    Box(
        Modifier
            .widthIn(min = TouchTarget)
            .heightIn(min = TouchTarget)
            .then(gestureModifier),
        contentAlignment = Alignment.Center,
    ) {
        val colors = MaterialTheme.colorScheme
        Surface(
            shape = MaterialTheme.shapes.small,
            color = if (tag.mine) colors.primaryContainer else colors.surfaceContainerHigh,
            contentColor = if (tag.mine) colors.onPrimaryContainer else colors.onSurface,
        ) {
            Row(
                Modifier
                    .heightIn(min = 36.dp)
                    .padding(start = if (pending) ChipIconStart else 12.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (pending) {
                    LabelIcon(
                        AppIcons.Schedule,
                        contentDescription = pendingText(writes?.waiting == true, writes?.busy == true),
                    )
                    Spacer(Modifier.width(ChipIconGap))
                }
                Text(tag.label, style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.width(6.dp))
                Text(tag.count.toString(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            }
        }
        if (taggers != null) {
            AppDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                Column(
                    Modifier.padding(horizontal = Space.md, vertical = Space.xs),
                    verticalArrangement = Arrangement.spacedBy(Space.sm),
                ) {
                    if (taggers.includeViewer) {
                        TaggerRow(viewer?.let { people[it] }, "You")
                    }
                    taggers.others.forEach { id ->
                        TaggerRow(people[id], personName(id, people[id]))
                    }
                    if (taggers.unlisted > 0) {
                        val word = if (taggers.unlisted == 1) "other" else "others"
                        SmallText("and ${taggers.unlisted} $word")
                    }
                }
            }
        }
    }
}

@Composable
private fun TaggerRow(
    person: PlacePerson?,
    name: String,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Avatar(person, size = 24)
        Spacer(Modifier.width(Space.sm))
        Text(name, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Test tag on `+ Tag`'s visible word (`Text("Tag")`), whose semantics are cleared so TalkBack reads only `"Add tag"`. */
const val ADD_TAG_WORD = "add_tag_word"

@Composable
private fun AddTagChip(onClick: () -> Unit) {
    Box(
        Modifier
            .widthIn(min = TouchTarget)
            .heightIn(min = TouchTarget)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "Add tag" },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = MapSurfaces.sheet,
            contentColor = MaterialTheme.colorScheme.primary,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        ) {
            Row(
                Modifier.heightIn(min = 36.dp).padding(start = ChipIconStart, end = Space.md),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LabelIcon(AppIcons.Add)
                Spacer(Modifier.width(ChipIconGap))
                Text(
                    "Tag",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.clearAndSetSemantics { testTag = ADD_TAG_WORD },
                )
            }
        }
    }
}

@Composable
private fun InlineTagField(
    text: String,
    isError: Boolean,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
    onValueChange: (String) -> Unit,
    onDone: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.heightIn(min = TouchTarget), contentAlignment = Alignment.CenterStart) {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = colors.surface,
            border = BorderStroke(1.5.dp, if (isError) colors.error else colors.primary),
        ) {
            Row(
                Modifier.heightIn(min = 36.dp).padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = text,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.labelLarge.copy(color = colors.onSurface),
                    cursorBrush = SolidColor(colors.primary),
                    keyboardOptions =
                        KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            imeAction = ImeAction.Done,
                        ),
                    keyboardActions = KeyboardActions(onDone = { onDone() }),
                    modifier =
                        Modifier
                            .widthIn(min = 84.dp)
                            .weight(1f, fill = false)
                            .focusRequester(focusRequester)
                            .semantics { contentDescription = "Add tag" },
                    decorationBox = { innerTextField ->
                        Box(
                            Modifier.heightIn(min = TouchTarget),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (text.isEmpty()) {
                                Text(
                                    "Add tag",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.onSurfaceVariant,
                                    maxLines = 1,
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                            }
                            innerTextField()
                        }
                    },
                )
                IconButton(onClick = onClose) {
                    Icon(
                        AppIcons.Close,
                        contentDescription = if (text.isEmpty()) "Close tag input" else "Clear tag",
                        tint = colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun SuggestionTagChip(
    label: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .widthIn(min = TouchTarget)
            .heightIn(min = TouchTarget)
            .clickable(onClickLabel = "Tag it $label", role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = MapSurfaces.sheet,
            contentColor = colors.onSurface,
            border = BorderStroke(1.dp, colors.outlineVariant),
        ) {
            Row(
                Modifier.heightIn(min = 36.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(label, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun PhotosSection(
    photos: List<PlacePhoto>,
    actions: PlacePageActions,
) {
    // Photos that fail to load are left out; with none left, so is the section.
    val failed = remember(photos) { mutableStateListOf<String>() }
    val shown = photos.filterNot { it.url in failed }
    if (shown.isEmpty() && actions.writes == null) return
    Column {
        SectionTitle("Photos")
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            actions.writes?.let { writes ->
                item(key = "add-photo") {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.primary,
                        modifier =
                            Modifier
                                .size(120.dp)
                                .clip(MaterialTheme.shapes.small)
                                .clickable(role = Role.Button, onClick = writes.onPhoto),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxSize(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Icon(AppIcons.AddPhoto, contentDescription = null)
                            Spacer(Modifier.height(Space.sm))
                            // At a large font the label wraps: centred it stays under the icon, and the
                            // padding keeps its lines off the tile's rounded edges.
                            Text(
                                "Add photo",
                                style = MaterialTheme.typography.labelLarge,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = Space.sm),
                            )
                        }
                    }
                }
            }
            items(shown, key = { it.url }) { photo ->
                RemoteImage(
                    photo.thumbnailUrl,
                    contentDescription = "Photo",
                    modifier =
                        Modifier
                            .size(120.dp)
                            .clip(MaterialTheme.shapes.small)
                            // A photo not sent yet is a file on this phone: nothing to open.
                            .then(
                                if (!photo.url.startsWith("file://")) {
                                    Modifier.clickable(
                                        onClickLabel = "Open the photo",
                                        role = Role.Button,
                                    ) { actions.onOpenLink(photo.url) }
                                } else {
                                    Modifier
                                },
                            ),
                    onFailed = { failed += photo.url },
                )
            }
        }
    }
}

@Composable
private fun PostRow(
    post: PlacePost,
    author: PlacePerson?,
    context: PlacePageContext,
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.sm)) {
        Avatar(author, size = 40)
        Spacer(Modifier.width(Space.md))
        Column(Modifier.weight(1f)) {
            val then = Instant.fromEpochMilliseconds(post.indexedAt).toLocalDateTime(context.timeZone)
            // A post not sent yet has the clock that the page's top explains, where its age would be.
            Row(verticalAlignment = Alignment.CenterVertically) {
                val name = personName(post.author, author)
                Text(
                    if (post.pending) name else "$name · ${ageText(context.nowMillis, post.indexedAt, then.date)}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (post.pending) WaitingMark(Modifier.padding(start = Space.sm))
            }
            if (post.content.isNotEmpty()) {
                Text(post.content, style = MaterialTheme.typography.bodyLarge, maxLines = 8, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** "More posts" as a full-width row at the section's margin. */
@Composable
private fun MorePostsRow(
    loading: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = TouchTarget)
            .clickable(enabled = !loading, role = Role.Button, onClick = onClick)
            .padding(horizontal = Space.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            if (loading) "Loading…" else "More posts",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        if (!loading) Icon(AppIcons.ExpandMore, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
    }
}

/**
 * The public lists holding the place, as text: there is no list screen yet, so the rows do not look
 * tappable (a chevron would promise one).
 */
@Composable
private fun ListsSection(
    lists: List<PlaceList>,
    listCount: Int,
    ownLists: List<OwnList>,
    people: Map<String, PlacePerson>,
    writes: PlaceWriteActions?,
) {
    // The user's own lists come from their homeserver (Pinakes lags, and private ones are not public).
    val others = lists.filterNot { list -> ownLists.any { it.uri == list.uri } }
    val ownPublicCounted = lists.size - others.size
    val count = maxOf(listCount - ownPublicCounted, others.size) + ownLists.size
    Column {
        SectionTitle(
            when (count) {
                0 -> "Collections"
                1 -> "In 1 collection"
                else -> "In $count collections"
            },
            action = writes?.let { w -> { SectionAction(AppIcons.AddToList, "Add to collection", w.onAddToList) } },
            actionInset = SectionActionInset,
        )
        ownLists.forEach { list ->
            Column(Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.sm)) {
                Text(list.name, style = MaterialTheme.typography.bodyLarge)
                KeptLine(list.kept) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        SmallText(placeListLine("Your collection", list.items.size), Modifier.weight(1f, fill = false))
                        if (list.pending) WaitingMark(Modifier.padding(start = Space.sm))
                    }
                }
            }
        }
        others.forEach { list ->
            Column(Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.sm)) {
                Text(list.name ?: "A collection", style = MaterialTheme.typography.bodyLarge)
                val by = if (list.mine) "Your collection" else "By ${personName(list.author, people[list.author])}"
                SmallText(placeListLine(by, list.itemCount))
            }
        }
        if (count > others.size + ownLists.size) {
            SmallText("Showing ${others.size + ownLists.size} of $count.", Modifier.padding(horizontal = Space.lg, vertical = Space.xs))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlsoOnSection(
    links: List<AlsoOnLink>,
    actions: PlacePageActions,
) {
    Column {
        SectionTitle("Also on")
        FlowRow(
            modifier = Modifier.padding(horizontal = Space.lg),
            horizontalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            links.forEach { link ->
                OutlinedButton(
                    onClick = { actions.onOpenLink(link.uri) },
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    modifier = Modifier.heightIn(min = TouchTarget),
                ) {
                    Text(link.site)
                }
            }
        }
    }
}

/** Google Maps' "Suggest an edit" at the end of a place: here a note to OpenStreetMap's mappers. */
@Composable
private fun ReportProblemButton(onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick,
        contentPadding = PaddingValues(start = 12.dp, end = 16.dp),
        modifier = Modifier.padding(start = Space.lg, end = Space.lg, top = Space.xl).heightIn(min = TouchTarget),
    ) {
        LabelIcon(AppIcons.Flag)
        Spacer(Modifier.width(Space.sm))
        Text("Report a map problem")
    }
}

@Composable
private fun NothingOnPubky() {
    Text(
        "Nobody on Pubky has tagged or written about this place yet.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.md),
    )
}

/**
 * Where the page's data came from, as the sources' licences ask: one line per source at the end.
 */
@Composable
private fun DataCredits(page: PlacePageState) {
    val lines =
        listOfNotNull(
            page.card?.let { "Place card: Pinakes" },
            page.card?.attribution ?: page.osm?.let { "© OpenStreetMap contributors (ODbL)" },
            "Tags and posts: Pubky (Nexus)".takeIf { page.tags.isNotEmpty() || page.posts.isNotEmpty() || page.photos.isNotEmpty() },
        )
    if (lines.isEmpty()) return
    Column(
        Modifier.padding(start = Space.lg, end = Space.lg, top = Space.xl, bottom = Space.lg),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        lines.forEach { SmallText(it) }
    }
}
