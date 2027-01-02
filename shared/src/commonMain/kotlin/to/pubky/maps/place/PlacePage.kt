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
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.getTextLayoutResult
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.account.shortPubkyId
import to.pubky.maps.config.LookUpSite
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.fuel.formatFuelTimestamp
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkProvider
import to.pubky.maps.links.OpenInAction
import to.pubky.maps.net.AllowedPhotoOriginKey
import to.pubky.maps.net.PublicPhotoRedirectsKey
import to.pubky.maps.net.SameOriginImageRedirectsKey
import to.pubky.maps.osm.OsmSiteKind
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.search.CountryLanguages
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.icon
import to.pubky.maps.ui.AppDropdownMenu
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.FACT_SEPARATOR
import to.pubky.maps.ui.LOADING
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.LinkLabelText
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.NoteWithAction
import to.pubky.maps.ui.SkeletonBar
import to.pubky.maps.ui.SkeletonBlock
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.TextIcon
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.breakableAfterDots
import to.pubky.maps.ui.currentDistanceUnit
import to.pubky.maps.ui.factsLine
import to.pubky.maps.ui.keepFactSeparators
import to.pubky.maps.ui.keepUnitSpaces
import to.pubky.maps.ui.rememberLongestWordWidthPx
import to.pubky.maps.ui.rememberSafeLinkOpener
import to.pubky.maps.ui.rememberWordWidthsPx
import to.pubky.maps.ui.successColor
import to.pubky.maps.ui.unbrokenFact
import to.pubky.maps.write.OwnPlace
import to.pubky.maps.write.SleptHerePost
import to.pubky.maps.write.SleptLegalSigns
import to.pubky.maps.write.formatSleptStarValue
import to.pubky.maps.write.inlineTagDone
import to.pubky.maps.write.inlineTagFeedback
import to.pubky.maps.write.inlineTagInput
import to.pubky.maps.write.isOvernightSite
import to.pubky.maps.write.isOvernightStayPlace
import to.pubky.maps.write.mergeOwnTags
import to.pubky.maps.write.overnightSiteKind
import to.pubky.maps.write.ownPostRows
import to.pubky.maps.write.parseSleptHerePost
import to.pubky.maps.write.pendingText
import to.pubky.maps.write.sortPlacePosts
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
    /** Adds this place as a stop on an already open route; null when no route is open or stops are full. */
    val onAddStop: (() -> Unit)? = null,
    /** Adds this place as a `through` shaping point on an already open road route; null when unavailable. */
    val onAddThroughPoint: (() -> Unit)? = null,
    /** The directions open to the place, which take the page's place in its sheet or panel; null when none are open. */
    val directions: DirectionsUi? = null,
    /** Opens a note to OpenStreetMap about a problem with the map at the place; null where notes are not available or the place has no point. */
    val onReportProblem: (() -> Unit)? = null,
    /** Opens the short form to correct this OpenStreetMap place's details; null for non-OSM places. */
    val onEditPlace: (() -> Unit)? = null,
    /** Opens the short form to add a missing OpenStreetMap place at this pin; null when not at an unmapped pin. */
    val onAddPlace: (() -> Unit)? = null,
    /** The place as the start of directions to other places; null where [onDirections] is. */
    val routeStart: RouteStartChoice? = null,
    /** Street-level photos that show the place, from Panoramax; empty while none are known. */
    val streetPhotos: List<StreetPhoto> = emptyList(),
    /** Opens one of [streetPhotos] in the app's photo viewer. */
    val onOpenStreetPhoto: (StreetPhoto) -> Unit = {},
    /** The next departures when the place is a public transport stop the timetable has; null for other places. */
    val departures: DeparturesState? = null,
    /** Opens the vehicle run for a tapped departure on this stop's board; null in static previews. */
    val onSelectDeparture: ((DeparturesState, Departure) -> Unit)? = null,
    /** Inline loading or failure notice shown on the tapped departure row while the board stays visible. */
    val departureRowNotice: DepartureRowNotice? = null,
    /** Full vehicle run currently shown in place of this stop's sections; null when viewing the stop page. */
    val departureRun: DepartureRunUi? = null,
    /** Restored scroll offset when returning to this stop's page from a departure run or deeper stop. */
    val initialPlaceScroll: Int = 0,
    /** Reports the stop page's current scroll position so Back restores the exact scroll place. */
    val onPlaceScrollChanged: ((Int) -> Unit)? = null,
    /** Clears the pending restored scroll offset once applied so later board refreshes stay put. */
    val onPlaceScrollRestored: (() -> Unit)? = null,
    /** The place's typed posts (experimental); null while Settings > Experimental's switch is off. */
    val typed: to.pubky.maps.typed.TypedPlaceUi? = null,
    /** Hides an Overture Maps place marked "Not here?" on this phone; null for other places. */
    val onNotHere: (() -> Unit)? = null,
    /** Called once the Details website row scrolls into view, to resolve a preview card via Pinakes. */
    val onWebsitePreviewVisible: (String) -> Unit = {},
    /** Whether Offline mode is currently on, so turning it off re-triggers visible preview loads. */
    val offlineMode: Boolean = false,
    /** Which sites "Look it up on" is enabled to offer on hotels, food and sights. */
    val lookUpSites: Set<LookUpSite> = LookUpSite.entries.toSet(),
    /** Ordered Nexus server base URLs for resolving and failing over cached own photo attachments when Nexus has not answered yet. */
    val nexusServers: List<String> = emptyList(),
)

/** Open departure run state and callbacks wired from the map into [PlaceSheet] / [PlacePanel]. */
data class DepartureRunUi(
    val run: DepartureRunState,
    val onBack: () -> Unit,
    val onFocusStop: (TransitStopPoint) -> Unit,
    val onOpenStopPlace: (TransitStopPoint, TransitLegMode?) -> Unit,
    val onOpenLink: (String) -> Unit,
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
    /** Opens "Add a link" in the typed post page's Facts kind; null while Settings > Experimental's switch is off. */
    val onAddLink: (() -> Unit)? = null,
    /** Opens the `"Slept here"` stay composer for motorhome sites, campsites, and car parks; null elsewhere. */
    val onSleptHere: (() -> Unit)? = null,
    /** Social posts deleted locally in this run (so stale Nexus results stay hidden). */
    val ownPostsDeleted: Set<String> = emptySet(),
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
    /** Increments once bundled time zone boundaries finish loading so event lines re-evaluate. */
    val zonesVersion: Int = 0,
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
) {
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
        PlaceLine(
            page,
            context,
            actions.departures,
            Modifier.padding(top = Space.xs, end = if (onClose != null) Space.md else 0.dp),
        )
        PlaceActionBar(placeActionBar(actions), expanded = expanded, modifier = Modifier.padding(top = Space.md))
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
    departures: DeparturesState?,
    modifier: Modifier = Modifier,
) {
    page.event?.let { event ->
        EventPlaceLine(page, event, context, modifier)
        return
    }
    val facts = factsLine(page.categoryText(departures), context.lineDistance)
    val closedForGood = page.localOsmEdit?.patch?.closedForGood == true
    val hours =
        if (closedForGood) {
            null
        } else {
            page.osm
                ?.openingHours
                ?.let(OpeningSchedule::parse)
                ?.let { openingLine(it.status(context.now), context.now) }
        }
    val loading = !closedForGood && hours == null && page.holdsHoursLine
    if (facts.isEmpty() && hours == null && !loading && !closedForGood) return
    val style = MaterialTheme.typography.bodyMedium
    val hoursColor = if (hours?.open == true) successColor else MaterialTheme.colorScheme.error
    val text =
        buildAnnotatedString {
            append(facts)
            if (closedForGood) {
                if (facts.isNotEmpty()) append(FACT_SEPARATOR)
                withStyle(SpanStyle(color = MaterialTheme.colorScheme.error)) { append("Closed for good") }
            } else if (hours != null) {
                if (facts.isNotEmpty()) append(FACT_SEPARATOR)
                // The hours' own text is the search rows' too ("Open · Closes 18:00"), joined there.
                withStyle(SpanStyle(color = hoursColor)) { append(keepFactSeparators(hours.text)) }
            } else if (loading && facts.isNotEmpty()) {
                append(FACT_SEPARATOR.trimEnd())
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
    val zone = event.zoneOf(placeActionPoint(page.place, page.card), context.timeZone)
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
            context.lineDistance?.let { append(FACT_SEPARATOR + it) }
        }
    Text(text, style = MaterialTheme.typography.bodyMedium, modifier = modifier)
}

/**
 * The distance as [PlaceLine] shows it, a no-break space holding its number to its unit: with the
 * dot kept after it, "km ·" is one word, and a plain space let a narrow line end with "1.2" alone.
 */
private val PlacePageContext.lineDistance: String? get() = distance?.let(::unbrokenFact)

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
    val text = offlineNoteText(page, saved?.let(::savedText))
    NoteWithIcon(AppIcons.CloudOff, text)
}

/**
 * Plain-English summary of what is missing and which fallback answered for [page], shown under the
 * place intro whenever any part failed.
 */
internal fun offlineNoteText(
    page: PlacePageState,
    savedDate: String?,
): String {
    val shown = shownPubkyLabel(page)
    val hasSavedDetails = page.card != null || page.osm != null || page.wikipedia != null || page.wikivoyage != null
    return when {
        page.followedFallback && shown != null && PlacePart.Card in page.failed -> {
            if (savedDate != null) {
                if (hasSavedDetails) "Place details are from $savedDate." else "Some of this is from $savedDate."
            } else {
                "Showing $shown from people you follow (no place card)."
            }
        }

        page.followedFallback && shown != null -> {
            if (savedDate != null) {
                "Some of this is from $savedDate."
            } else {
                "Showing $shown from people you follow. Those of others could not load."
            }
        }

        PlacePart.Card in page.failed && PlacePart.Social in page.loading -> {
            if (savedDate != null) {
                "Offline: showing the copy from $savedDate."
            } else {
                "Loading tags and posts (no place card)."
            }
        }

        PlacePart.Social in page.loading && PlacePart.Social in page.failed -> {
            if (savedDate != null) {
                "Offline: showing the copy from $savedDate."
            } else {
                "Checking people you follow for tags and posts."
            }
        }

        PlacePart.Card in page.failed && PlacePart.Social !in page.failed -> {
            when {
                shown == null && savedDate != null -> "Offline: showing the copy from $savedDate."
                shown == null -> "Place card could not load."
                savedDate != null -> "Place details are from $savedDate."
                else -> "Showing $shown (no place card)."
            }
        }

        savedDate != null -> {
            "Offline: showing the copy from $savedDate."
        }

        PlacePart.Card in page.failed && PlacePart.Social in page.failed -> {
            "Offline: Pubky details could not load."
        }

        PlacePart.Social in page.failed -> {
            if (page.card != null) {
                "Showing the place card only (tags and posts could not load)."
            } else {
                "Tags and posts could not load."
            }
        }

        else -> {
            "Some Pubky details could not load."
        }
    }
}

private fun shownPubkyLabel(page: PlacePageState): String? {
    val hasTags = page.tags.isNotEmpty()
    val hasPosts = page.posts.isNotEmpty()
    val hasPhotos = page.photos.isNotEmpty()
    return when {
        hasTags && hasPosts -> "tags and posts"
        hasTags && hasPhotos -> "tags and photos"
        hasTags -> "tags"
        hasPosts -> "posts"
        hasPhotos -> "photos"
        else -> null
    }
}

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
 * Optional observer invoked when the default [LocalRemoteImage] loader decodes an image's pixel
 * dimensions, used to reject tracking pixels, tiny logos, and extreme banner shapes.
 */
val LocalRemoteImageSizeObserver =
    staticCompositionLocalOf<((url: String, widthPx: Float, heightPx: Float) -> Unit)?> { null }

/**
 * Draws a remote image: a grey placeholder while it loads when [placeholder] is set (else nothing, so
 * what is under it shows), scaled into its bounds by `contentScale` (pages crop, the photo viewer fits),
 * [onError] when it cannot be loaded (the caller then leaves it out). The app uses Coil; screenshot
 * tests provide a local stand-in, since images load over the network.
 */
private const val PREVIEW_IMAGE_DECODE_PX = 800

/**
 * When true, [LocalRemoteImage] marks requests with [SameOriginImageRedirectsKey] so [appImageLoader]
 * rejects HTTP redirects to another origin and isolates cache keys inside the loader.
 */
internal val LocalSameOriginImageRedirects = staticCompositionLocalOf { false }

/**
 * When true, [LocalRemoteImage] marks requests with [PublicPhotoRedirectsKey] (and optional
 * [LocalAllowedPhotoOrigin]) so [appImageLoader] validates every address and redirect hop with `photoLink`.
 */
internal val LocalPublicPhotoRedirects = staticCompositionLocalOf { false }

/** Optional Panoramax server origin allowed alongside public HTTPS hosts when [LocalPublicPhotoRedirects] is true. */
internal val LocalAllowedPhotoOrigin = staticCompositionLocalOf<String?> { null }

val LocalRemoteImage =
    staticCompositionLocalOf<RemoteImageContent> {
        { url, contentDescription, modifier, placeholder, contentScale, onError ->
            val grey = if (placeholder) ColorPainter(MapSurfaces.skeleton) else null
            val sizeObserver = LocalRemoteImageSizeObserver.current
            val sameOriginOnly = LocalSameOriginImageRedirects.current
            val publicPhotoOnly = LocalPublicPhotoRedirects.current
            val allowedOrigin = LocalAllowedPhotoOrigin.current
            val model: Any =
                if (sizeObserver != null || sameOriginOnly || publicPhotoOnly) {
                    val platformContext = LocalPlatformContext.current
                    remember(platformContext, url, sizeObserver != null, sameOriginOnly, publicPhotoOnly, allowedOrigin) {
                        ImageRequest
                            .Builder(platformContext)
                            .data(url)
                            .apply {
                                if (sizeObserver != null) {
                                    size(PREVIEW_IMAGE_DECODE_PX, PREVIEW_IMAGE_DECODE_PX)
                                }
                                if (sameOriginOnly) {
                                    extras.set(SameOriginImageRedirectsKey, true)
                                } else if (publicPhotoOnly) {
                                    extras.set(PublicPhotoRedirectsKey, true)
                                    if (allowedOrigin != null) {
                                        extras.set(AllowedPhotoOriginKey, allowedOrigin)
                                    }
                                }
                            }.build()
                    }
                } else {
                    url
                }
            AsyncImage(
                model = model,
                contentDescription = contentDescription,
                modifier = modifier,
                placeholder = grey,
                error = grey,
                onSuccess = { success ->
                    val size = success.painter.intrinsicSize
                    if (size.width.isFinite() && size.height.isFinite()) {
                        sizeObserver?.invoke(url, size.width, size.height)
                    }
                },
                onError = { onError() },
                contentScale = contentScale,
            )
        }
    }

/**
 * Wraps [content] with [LocalRemoteImageSizeObserver] so only the website preview image uses
 * [PREVIEW_IMAGE_DECODE_PX] and rejects tracking pixels, tiny icons, or extreme banner shapes.
 */
@Composable
private fun ObserveWebsiteImageSize(
    expectedUrl: String,
    onGenericSize: () -> Unit,
    content: @Composable () -> Unit,
) {
    val parentSizeObserver = LocalRemoteImageSizeObserver.current
    CompositionLocalProvider(
        LocalRemoteImageSizeObserver provides { url, widthPx, heightPx ->
            parentSizeObserver?.invoke(url, widthPx, heightPx)
            if (url == expectedUrl && isGenericImageSize(widthPx, heightPx)) {
                onGenericSize()
            }
        },
        content = content,
    )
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
 * The page under the header: inline Pubky Tags, where the place is (its address, its district and
 * town, where a link came from) and the offline note, a stop's departures, quick-action links
 * (Book/Reserve, Menu, Call, Website, Instagram, Facebook), the photo strip (card photo and Pubky photos),
 * description (About and Travel guide, else the text of the file the place came from under From the
 * file for linked waypoints), OSM details, one Posts list (with a Share your experience prompt and each post card's
 * author, date, text and photos), "Also on", street-level photos, Report a map problem, and the data
 * credits. A part that still loads shows grey bars of its shape, which cross-fade to it. Waiting
 * writes show a clock on their chip or card without extra lines; collections stay under Bookmark.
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
    val websiteUrl = websitePreviewTarget(page)
    val rawWebsitePreview = page.websitePreview?.takeIf { websiteUrl != null && sameWebLink(it.url, websiteUrl) }
    var websiteImageRejected by remember(page.place.uri, rawWebsitePreview?.imageUrl) { mutableStateOf(false) }
    val activeWebsitePreview =
        rawWebsitePreview?.let { preview ->
            if (websiteImageRejected) preview.copy(imageUrl = null) else preview
        }
    val countriesVersion by CountryLanguages.version.collectAsStateWithLifecycle()
    val cantonsVersion by SwissCantons.version.collectAsStateWithLifecycle()
    val isCarPark = page.overnightSiteKind() == OsmSiteKind.Parking
    val carParkPoint = (page.place.point ?: page.card?.point).takeIf { isCarPark }
    val parkingFacts = if (isCarPark) page.parkingRuleFacts() else null
    val explicitCountry = explicitCountryCode(parkingFacts)
    val explicitCanton = explicitSwissCantonCode(parkingFacts)
    val needsCountries = isCarPark && carParkPoint != null && explicitCountry == null
    val needsCantons =
        isCarPark &&
            carParkPoint != null &&
            explicitCanton == null &&
            (explicitCountry == "CH" || (explicitCountry == null && SwissCantons.isNearSwitzerland(carParkPoint)))
    val tablesReady = (!needsCountries || CountryLanguages.isLoaded()) && (!needsCantons || SwissCantons.isLoaded)
    var boundariesSettled by remember(needsCountries, needsCantons, carParkPoint) { mutableStateOf(tablesReady) }
    LaunchedEffect(needsCountries, needsCantons, carParkPoint) {
        if (!needsCountries && !needsCantons) {
            boundariesSettled = true
            return@LaunchedEffect
        }
        coroutineScope {
            if (needsCountries) launch { CountryLanguages.ensureLoaded() }
            if (needsCantons) launch { SwissCantons.ensureLoaded() }
        }
        boundariesSettled = true
    }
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
        val hiddenNexusPosts =
            if (writes != null) {
                writes.ownPostsDeleted +
                    (writes.own.posts + writes.own.photos)
                        .filter { it.edited || it.pending }
                        .mapNotNull { it.uri }
            } else {
                emptySet()
            }
        val visibleNexusPosts = page.posts.filterNot { it.uri in hiddenNexusPosts }
        val ownRows =
            if (writes != null &&
                viewer != null
            ) {
                ownPostRows(writes.own.posts + writes.own.photos, visibleNexusPosts, viewer, actions.nexusServers)
            } else {
                emptyList()
            }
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
        PlaceIntro(page, context, actions)
        val card = page.card
        // What a stop's page is opened for, as Google Maps has it first.
        actions.departures?.let { depState ->
            DeparturesSection(
                state = depState,
                placeName = card?.name ?: page.place.name,
                context = context,
                onOpenLink = actions.onOpenLink,
                onSelectDeparture = actions.onSelectDeparture?.let { select -> { dep -> select(depState, dep) } },
                rowNotice = actions.departureRowNotice,
            )
        }
        PlaceQuickLinksRow(
            page.osm,
            actions.typed
                ?.summary
                ?.facts
                ?.ownTags,
            actions.onOpenLink,
        )
        page.fuelPrices?.let { fuel ->
            FuelPricesSection(fuel, page.place.point ?: card?.point, context, actions.onOpenLink)
        }
        page.chargerStatus?.let { status ->
            LiveAvailabilitySection(status, page.place.point ?: card?.point, context)
        }
        val photos = (ownRows.flatMap { it.images } + page.photos).distinctBy { it.url }
        PhotoStrip(
            cardImage = card?.image,
            cardCredit = card?.credit("image"),
            websitePreview = activeWebsitePreview,
            onWebsiteImageFailed = { websiteImageRejected = true },
            photos = photos,
            actions = actions,
        )
        val wikiUrl = page.wikipedia?.url ?: card?.alsoOn?.let { alsoOnWikipediaUrl(it, context.language) }
        val hasAbout = page.wikipedia != null || card?.description != null
        val fileDescription = if (hasAbout) null else page.fileDescription(actions.departures)
        val wikivoyage = page.wikivoyage
        Loading(page.cardLoading, skeleton = { SkeletonBlock(listOf(1f, 0.8f, 0.6f)) }) {
            Column {
                if (hasAbout) {
                    AboutSection(page, wikiUrl, actions)
                } else if (fileDescription != null) {
                    if (page.place.osm != null) {
                        FromFileSection(fileDescription)
                    } else {
                        // A plain GPX waypoint's description from its file (not a Wikipedia introduction).
                        Description(fileDescription)
                    }
                }
                wikivoyage?.let { TravelGuideSection(page.place.uri, it, actions) }
                val osm = page.osm
                val showMissingPlug =
                    !page.cardLoading &&
                        page.chargerStatus == null &&
                        page.askedPlugs &&
                        page.osmFacts != null &&
                        isChargingStation(page.place.category, card?.category, page.osmFacts) &&
                        osm?.sockets.isNullOrEmpty()
                val organizer = card?.event?.organizer?.takeIf { organizerText(it) != null }
                // The details come with the card: with no card shown yet, a section of coordinates alone would
                // grow and then jump when the card's rows arrive above them. A card from the cache is the page as it will
                // stay, so its coordinates show at once: waiting for the fresh card would push every section
                // under Details down by a row when it comes.
                val coordinates = page.coordinatesText
                val onAddLink = writes?.onAddLink
                if (osm?.hasDetailRows == true ||
                    showMissingPlug ||
                    organizer != null ||
                    coordinates != null ||
                    websiteUrl != null ||
                    onAddLink != null
                ) {
                    DetailsSection(
                        placeUri = page.place.uri,
                        osm = osm,
                        showMissingPlug = showMissingPlug,
                        organizer = organizer,
                        coordinates = coordinates,
                        websitePreviewTarget = websiteUrl,
                        websitePreview = activeWebsitePreview,
                        websitePreviewAsked = page.isWebsitePreviewAsked(websiteUrl),
                        onWebsiteImageFailed = { websiteImageRejected = true },
                        onWebsiteVisible = { websiteUrl?.let(actions.onWebsitePreviewVisible) },
                        onAddLink = onAddLink,
                        context = context,
                        actions = actions,
                    )
                }
                val sleepingRule =
                    remember(page, countriesVersion, cantonsVersion, boundariesSettled, tablesReady) {
                        if (boundariesSettled || tablesReady) overnightSleepingRuleFor(page) else null
                    }
                sleepingRule?.let { rule ->
                    SleepingInVehicleSection(rule, actions.onOpenLink)
                }
            }
        }
        // Dates stay calendar dates where a night was logged, also on a place that is no site or car park.
        val stayDates = page.isOvernightSite() || (ownRows + visibleNexusPosts).any { parseSleptHerePost(it.content) != null }
        val posts = sortPlacePosts(ownRows + visibleNexusPosts, page.people, viewer, actions.typed?.follows.orEmpty())
        val postsLoading = PlacePart.Posts in page.loading && posts.isEmpty()
        val postsSay = postsLoading && !loadingSaid
        if (writes != null) {
            SectionTitle("Posts")
            if (stayDates || page.isOvernightStayPlace()) {
                writes.onSleptHere?.let { SleptHereRow(onClick = it) }
            }
            ShareYourExperienceRow(viewerPerson = viewer?.let { page.people[it] }, onClick = writes.onPost)
            Loading(
                postsLoading,
                skeleton = {
                    Column(Modifier.padding(top = Space.xs)) {
                        SkeletonBlock(listOf(1f, 0.7f), spoken = postsSay)
                    }
                },
            ) {
                if (posts.isNotEmpty()) {
                    Column {
                        posts.forEach { post ->
                            PostCard(
                                post = post,
                                author = page.people[post.author],
                                context = context,
                                writes = writes,
                                actions = actions,
                                viewer = viewer,
                                alwaysShowDate = stayDates,
                            )
                        }
                        if (page.morePosts) MorePostsRow(page.loadingMorePosts, actions.onLoadMorePosts)
                    }
                }
            }
        } else if (postsLoading || posts.isNotEmpty()) {
            Loading(postsLoading, skeleton = { SectionSkeleton(spoken = postsSay) }) {
                Column {
                    SectionTitle("Posts")
                    posts.forEach { post ->
                        PostCard(
                            post = post,
                            author = page.people[post.author],
                            context = context,
                            writes = writes,
                            actions = actions,
                            viewer = viewer,
                            alwaysShowDate = stayDates,
                        )
                    }
                    if (page.morePosts) MorePostsRow(page.loadingMorePosts, actions.onLoadMorePosts)
                }
            }
        }
        // Typed posts (experimental): both are null while their switch is off.
        if (writes?.onTypedPost != null || actions.typed != null) {
            TypedPostsSection(writes, actions.typed, context, page.people, actions.onOpenLink)
        }
        if (page.nothingOnPubky && writes == null) NothingOnPubky()
        val lookUpCategory = lookUpCategoryOf(page.place, card)
        val lookUpLinks =
            if (!page.cardLoading) {
                placeLookUpLinks(
                    page,
                    actions.lookUpSites,
                    actions.typed
                        ?.summary
                        ?.facts
                        ?.ownTags,
                )
            } else {
                emptyList()
            }
        val excludedAlsoOn = if (lookUpCategory != null) lookUpSitesFor(lookUpCategory).toSet() else emptySet()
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
                        excludedSites = excludedAlsoOn,
                    )
                }.orEmpty()
        if (alsoOn.isNotEmpty()) AlsoOnSection(alsoOn, actions)
        if (lookUpLinks.isNotEmpty()) LookUpSection(lookUpLinks, actions.onOpenLink)
        if (page.mangroveReviews.isNotEmpty()) {
            MangroveReviewsSection(page, context, actions)
        }
        // From outside Pubky, as "Also on": after the Pubky sections, before the map problem rows.
        if (actions.streetPhotos.isNotEmpty()) StreetPhotosSection(actions.streetPhotos, actions.onOpenStreetPhoto, actions.onOpenLink)
        // After the card, as the coordinates: under a loading page it would drop down as the sections come.
        if (!page.cardLoading) {
            if (
                page.place.source != PlaceSource.Overture &&
                page.place.source != PlaceSource.FuelPrice &&
                page.place.source != PlaceSource.ChargerStatus
            ) {
                if (actions.onEditPlace != null || actions.onAddPlace != null || actions.onReportProblem != null) {
                    Column(Modifier.padding(top = Space.lg)) {
                        actions.onEditPlace?.let { EditPlaceRow(it) }
                        actions.onAddPlace?.let { AddPlaceRow(it) }
                        actions.onReportProblem?.let { ReportProblemRow(it) }
                    }
                }
            } else if (page.place.source == PlaceSource.Overture) {
                actions.onNotHere?.let {
                    Column(Modifier.padding(top = Space.lg)) { NotHereRow(it) }
                }
            }
        }
        DataCredits(page, activeWebsitePreview != null && (activeWebsitePreview.text != null || activeWebsitePreview.imageUrl != null))
    }
}

/**
 * Under the tags: the place's address (else its district and town, else while the card loads its
 * coordinates, and where a link came from), the offline note, the Overture disclaimer when from
 * Overture, and "Directions to other places start here." while the place is the chosen start.
 */
@Composable
private fun PlaceIntro(
    page: PlacePageState,
    context: PlacePageContext,
    actions: PlacePageActions,
) {
    val detail = page.detailText(context.provider)
    val overture = page.place.source == PlaceSource.Overture
    val start = actions.routeStart?.chosen == true
    val localEdit = page.localOsmEdit
    val localCreated = page.localCreatedOsmPlace
    val shortLinkUnfollowed = page.place.shortLinkUnfollowed
    if (detail == null && !page.offline && !overture && !start && localEdit == null && localCreated == null && !shortLinkUnfollowed) return
    Column(Modifier.padding(horizontal = Space.lg).padding(bottom = Space.sm), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        detail?.let { DetailLine(it, page.streetAddress) }
        if (overture) NoteWithIcon(AppIcons.Info, OVERTURE_NOTE)
        if (localEdit != null) {
            val editNote =
                if (localEdit.sent) {
                    "Updated on OpenStreetMap. The map updates later."
                } else {
                    "Your OpenStreetMap edit waits to send. The map updates later."
                }
            NoteWithIcon(AppIcons.Schedule, editNote)
        } else if (localCreated != null) {
            val createdNote =
                if (localCreated.sent) {
                    "Added to OpenStreetMap. The map updates later."
                } else {
                    "Your new OpenStreetMap place waits to send. The map updates later."
                }
            NoteWithIcon(AppIcons.Schedule, createdNote)
        }
        if (shortLinkUnfollowed) NoteWithIcon(AppIcons.CloudOff, SHORT_LINK_OFFLINE_NOTE)
        if (!shortLinkUnfollowed || page.shownAt != null) OfflineNote(page, context)
        if (start) SmallText("Directions to other places start here.")
    }
}

internal const val OVERTURE_NOTE = "From Overture, may be out of date"
internal const val SHORT_LINK_OFFLINE_NOTE = "Short links need a connection"

/** A small line with its icon: the offline note. */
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

/**
 * A section's title, its [action] (an add button, a badge) at the end of the same line while the
 * title fits beside it on one line, else under the title, its visible start ([actionInset] inside
 * its bounds) in line with the title's, so a long title at a large font keeps its words whole
 * instead of breaking inside them in the room the action leaves.
 */
@Composable
fun SectionTitle(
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
val SectionActionInset = ButtonDefaults.TextButtonContentPadding.calculateStartPadding(LayoutDirection.Ltr)

/** Where a tag pill's or `+ Tag`'s leading icon starts: Material's chip with a leading icon. */
internal val ChipIconStart = 8.dp

/** The gap between a tag pill's or `+ Tag`'s leading icon and its words, as Material's chips. */
internal val ChipIconGap = 8.dp

/** A section's add button beside its title ("Add", "Add to collection"). */
@Composable
fun SectionAction(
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

/** The clock on a pending post card. */
@Composable
private fun WaitingMark(
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    TextIcon(
        AppIcons.Schedule,
        contentDescription = contentDescription,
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

/**
 * The place's photo strip right under Tags and the intro: when only the card image exists, shows it
 * wide (16:9); when Pubky photos exist, shows a horizontal strip with the card photo first (when any)
 * and the Pubky photos beside it. Failed images are left out; if all fail, nothing is shown.
 */
@Composable
private fun PhotoStrip(
    cardImage: String?,
    cardCredit: PlaceCredit?,
    websitePreview: WebsitePreview?,
    onWebsiteImageFailed: () -> Unit,
    photos: List<PlacePhoto>,
    actions: PlacePageActions,
) {
    var cardFailed by remember(cardImage) { mutableStateOf(false) }
    val failedPhotos = remember(photos) { mutableStateListOf<String>() }
    val showCard = cardImage != null && !cardFailed
    val shownPhotos = photos.filterNot { it.url in failedPhotos }
    val websitePhotoUrl = websitePreview?.imageUrl?.takeIf { !showCard && shownPhotos.isEmpty() }
    if (!showCard && shownPhotos.isEmpty() && websitePhotoUrl == null) return
    if (websitePhotoUrl != null) {
        val preview = checkNotNull(websitePreview)
        ObserveWebsiteImageSize(websitePhotoUrl, onWebsiteImageFailed) {
            CardImage(
                url = websitePhotoUrl,
                creditText = preview.photoCreditText(),
                creditLink = preview.photoCreditLink(),
                creditLabel = preview.photoCreditLabel(),
                actions = actions,
                onFailed = onWebsiteImageFailed,
            )
        }
        return
    }
    if (showCard && shownPhotos.isEmpty()) {
        CardImage(
            url = cardImage,
            creditText = cardCredit?.let { creditText("Photo", it) },
            creditLink = cardCredit?.link,
            creditLabel = cardCredit?.linkLabel,
            actions = actions,
            onFailed = { cardFailed = true },
        )
        return
    }
    LazyRow(
        contentPadding = PaddingValues(horizontal = Space.lg),
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
        modifier = Modifier.padding(vertical = Space.sm),
    ) {
        if (showCard) {
            item(key = "card-image") {
                CardImageContent(
                    url = cardImage,
                    creditText = cardCredit?.let { creditText("Photo", it) },
                    creditLink = cardCredit?.link,
                    creditLabel = cardCredit?.linkLabel,
                    actions = actions,
                    modifier = Modifier,
                    imageModifier =
                        Modifier
                            .height(140.dp)
                            .aspectRatio(16f / 9f)
                            .clip(MaterialTheme.shapes.medium),
                    onFailed = { cardFailed = true },
                )
            }
        }
        items(shownPhotos, key = { it.url }) { photo ->
            PlacePhotoImage(
                photo = photo,
                nexusServers = actions.nexusServers,
                modifier =
                    Modifier
                        .size(140.dp)
                        .clip(MaterialTheme.shapes.medium),
                onOpenLink = actions.onOpenLink,
                onFailed = { failedPhotos += photo.url },
            )
        }
    }
}

/** The card's or website's image, full width, with its credit (see [CardImageContent]); tapping the credit opens the link. */
@Composable
private fun CardImage(
    url: String,
    creditText: String?,
    creditLink: String?,
    creditLabel: String?,
    actions: PlacePageActions,
    onFailed: () -> Unit = {},
) {
    CardImageContent(
        url = url,
        creditText = creditText,
        creditLink = creditLink,
        creditLabel = creditLabel,
        actions = actions,
        modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.sm),
        imageModifier =
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(MaterialTheme.shapes.medium),
        onFailed = onFailed,
    )
}

/**
 * The photo with its credit: at a normal font a one-line strip over the photo's bottom edge; at a
 * large font the whole credit sits below the photo, as wide as the photo, so licence and source stay
 * readable and the photo is not covered. Tapping the credit opens its link.
 */
@Composable
private fun CardImageContent(
    url: String,
    creditText: String?,
    creditLink: String?,
    creditLabel: String?,
    actions: PlacePageActions,
    modifier: Modifier,
    imageModifier: Modifier,
    onFailed: () -> Unit,
) {
    val creditClick =
        creditLink?.let { link -> Modifier.clickable(onClickLabel = creditLabel) { actions.onOpenLink(link) } } ?: Modifier
    val creditBelow = creditText != null && LocalDensity.current.fontScale >= LARGE_FONT_SCALE
    CompositionLocalProvider(
        LocalPublicPhotoRedirects provides true,
        LocalAllowedPhotoOrigin provides null,
    ) {
        if (!creditBelow) {
            RemoteImage(
                url,
                contentDescription = "Photo of the place",
                modifier = modifier.then(imageModifier),
                onFailed = onFailed,
            ) {
                creditText?.let { text ->
                    Text(
                        text,
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier =
                            Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .background(Color.Black.copy(alpha = 0.6f))
                                .then(creditClick)
                                .padding(horizontal = Space.sm, vertical = Space.xs),
                    )
                }
            }
            return@CompositionLocalProvider
        }
        var imageFailed by remember(url) { mutableStateOf(false) }
        if (imageFailed) return@CompositionLocalProvider
        // The credit is measured at the photo's width, so in the strip it does not widen the item.
        Layout(
            content = {
                RemoteImage(
                    url,
                    contentDescription = "Photo of the place",
                    modifier = imageModifier,
                    onFailed = {
                        imageFailed = true
                        onFailed()
                    },
                )
                Box(
                    Modifier
                        .heightIn(min = if (creditLink != null) TouchTarget else 0.dp)
                        .then(creditClick)
                        .padding(horizontal = Space.xs, vertical = Space.xs),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        checkNotNull(creditText),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            modifier = modifier,
        ) { measurables, constraints ->
            val image = measurables[0].measure(constraints.copy(minHeight = 0))
            val credit = measurables[1].measure(Constraints(minWidth = image.width, maxWidth = image.width))
            layout(image.width, constraints.constrainHeight(image.height + credit.height)) {
                image.place(0, 0)
                credit.place(0, image.height)
            }
        }
    }
}

@Composable
private fun Description(text: String) {
    Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.sm))
}

@Composable
private fun FromFileSection(text: String) {
    Column {
        SectionTitle("From the file")
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.xs),
        )
    }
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
            ExternalTextButton(readLabel) { onOpenLink(readUrl) }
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

@Composable
private fun ExternalTextButton(
    label: String,
    onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick,
        modifier = Modifier.padding(horizontal = Space.lg - SectionActionInset).heightIn(min = TouchTarget),
    ) {
        Text(label, modifier = Modifier.weight(1f, fill = false))
        Spacer(Modifier.width(Space.sm))
        LabelIcon(AppIcons.OpenInNew)
    }
}

/** OpenStreetMap's details and event organiser of the place, then its coordinates (last, as CoMaps and OsmAnd list them). */
@Composable
private fun DetailsSection(
    placeUri: String,
    osm: OsmDetails?,
    showMissingPlug: Boolean = false,
    organizer: EventOrganizer?,
    coordinates: String?,
    websitePreviewTarget: String?,
    websitePreview: WebsitePreview?,
    websitePreviewAsked: Boolean,
    onWebsiteImageFailed: () -> Unit,
    onWebsiteVisible: () -> Unit,
    onAddLink: (() -> Unit)? = null,
    context: PlacePageContext,
    actions: PlacePageActions,
) {
    Column {
        SectionTitle("Details")
        organizer?.let { OrganizerRow(it, actions) }
        if (osm != null) {
            OsmDetailRows(
                placeUri = placeUri,
                osm = osm,
                showMissingPlug = showMissingPlug,
                websitePreviewTarget = websitePreviewTarget,
                websitePreview = websitePreview,
                websitePreviewAsked = websitePreviewAsked,
                onWebsiteImageFailed = onWebsiteImageFailed,
                onWebsiteVisible = onWebsiteVisible,
                context = context,
                actions = actions,
            )
        } else {
            if (showMissingPlug) DetailRow(AppIcons.Bolt, PLUG_NOT_KNOWN)
            if (websitePreviewTarget != null) {
                WebsiteDetailBlock(
                    placeUri = placeUri,
                    site = websitePreviewTarget,
                    previewTarget = websitePreviewTarget,
                    preview = websitePreview,
                    previewAsked = websitePreviewAsked,
                    onWebsiteImageFailed = onWebsiteImageFailed,
                    onWebsiteVisible = onWebsiteVisible,
                    actions = actions,
                )
            }
        }
        onAddLink?.let { addLink ->
            DetailRow(
                icon = AppIcons.Add,
                text = "Add a link",
                clickLabel = "Add a link",
                role = Role.Button,
                onClick = addLink,
            )
        }
        coordinates?.let { CoordinatesRow(it) }
    }
}

/**
 * Canton or country rules on sleeping in a parked vehicle, shown on car parks only with the
 * verified source and check date, plus any one-line OpenStreetMap restriction notice.
 */
@Composable
private fun SleepingInVehicleSection(
    rule: OvernightSleepingRule,
    onOpenLink: (String) -> Unit,
) {
    Column {
        SectionTitle("Sleeping in a vehicle")
        rule.regionLabel?.let { region ->
            Text(
                region,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.xs),
            )
        }
        rule.summary?.let { summary ->
            Text(
                summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.xs),
            )
        }
        rule.localTagNotice?.let { notice ->
            Text(
                notice,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.xs),
            )
        }
        val sourceLine =
            listOfNotNull(
                rule.source?.let { "Source: $it" },
                rule.checkedDate?.let { unbrokenFact("Checked $it") },
            ).joinToString(FACT_SEPARATOR)
        if (sourceLine.isNotEmpty()) {
            val safeUrl = rule.sourceUrl?.let(::httpLink)
            if (safeUrl != null) {
                Text(
                    sourceLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = TouchTarget)
                            .clickable(onClickLabel = "Open source", role = Role.Button) { onOpenLink(safeUrl) }
                            .padding(horizontal = Space.lg, vertical = Space.xs)
                            .wrapContentHeight(Alignment.CenterVertically),
                )
            } else {
                SmallText(
                    sourceLine,
                    modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.xs),
                )
            }
        }
    }
}

/**
 * Live or cached fuel prices for a petrol station: each grade with its price, age indicator when
 * older than the source's reporting rhythm, timestamp, and clickable source link.
 */
@Composable
private fun FuelPricesSection(
    prices: FuelStationPrices,
    placePoint: GeoPoint?,
    context: PlacePageContext,
    onOpenLink: (String) -> Unit,
) {
    val nowEpochSec = context.nowMillis / 1000L
    val zone = remember(placePoint, context.timeZone, context.zonesVersion) { placePoint?.let(::placeTimeZone) ?: context.timeZone }
    val ordered = remember(prices) { prices.orderedPrices() }
    if (ordered.isEmpty()) return
    Column {
        SectionTitle("Fuel prices")
        for (entry in ordered) {
            val isOld = entry.isOld(prices.meta, nowEpochSec)
            val priceText =
                keepUnitSpaces(
                    entry.formattedPrice(includeLiterUnit = true).let {
                        if (prices.isCountryMax) "at most $it" else it
                    },
                )
            NoteWithAction(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Space.lg, vertical = 6.dp),
                note = {
                    Text(
                        entry.gradeLabel(),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(end = Space.md),
                    )
                },
                action = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(Space.md),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (isOld) {
                            Text(
                                "Old",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Text(
                            priceText,
                            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = if (isOld) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                        )
                    }
                },
            )
        }
        val ts = prices.latestTimestampEpochSec()
        val timeOld = prices.isLatestTimestampOld(nowEpochSec)
        val listLabel = prices.effectiveListCompanyLabel?.let { "$it reference price" } ?: "Reference price"
        val timeText =
            when {
                ts != null -> {
                    val formatted = formatFuelTimestamp(ts, nowEpochSec, zone)
                    when {
                        timeOld && prices.isCountryMax -> factsLine("Old", "Legal maximum", formatted)
                        timeOld && prices.isCountryList -> factsLine("Old", listLabel, formatted)
                        timeOld -> factsLine("Old", formatted)
                        prices.isCountryMax -> factsLine("Legal maximum", "Updated $formatted")
                        prices.isCountryList -> factsLine(listLabel, "Updated $formatted")
                        else -> "Updated $formatted"
                    }
                }

                prices.isCountryMax -> {
                    "Legal maximum"
                }

                prices.isCountryList -> {
                    listLabel
                }

                else -> {
                    null
                }
            }
        if (timeText != null) {
            Text(
                timeText,
                style = MaterialTheme.typography.bodySmall,
                color = if (timeOld) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.lg, vertical = 2.dp),
            )
        }
        val sourceUrl = remember(prices.meta.sourceUrl) { httpLink(prices.meta.sourceUrl) }
        val sourceModifier =
            if (sourceUrl != null) {
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = TouchTarget)
                    .clickable(onClickLabel = "Open fuel price source", role = Role.Button) {
                        onOpenLink(sourceUrl)
                    }.padding(horizontal = Space.lg, vertical = Space.xs)
            } else {
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Space.lg, vertical = Space.xs)
            }
        Row(
            sourceModifier,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "Source: ${prices.meta.sourceName}",
                style = MaterialTheme.typography.bodySmall,
                color = if (sourceUrl != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Live EV charger availability per plug group with freshness timestamp and source link.
 */
@Composable
private fun LiveAvailabilitySection(
    status: LiveChargerStatus,
    placePoint: GeoPoint?,
    context: PlacePageContext,
) {
    val nowMillis = context.nowMillis
    val isOld = status.isOld(nowMillis)
    val zone = remember(placePoint, context.timeZone, context.zonesVersion) { placePoint?.let(::placeTimeZone) ?: context.timeZone }
    val checkedAt = Instant.fromEpochMilliseconds(status.fetchedAtMs).toLocalDateTime(zone)
    val nowDate = Instant.fromEpochMilliseconds(nowMillis).toLocalDateTime(zone).date
    val timeText =
        if (checkedAt.date == nowDate) {
            clock(checkedAt.hour * 60 + checkedAt.minute)
        } else {
            savedText(checkedAt)
        }
    val openLink = rememberSafeLinkOpener()
    val safeSourceUrl = httpLink(status.sourceUrl)
    val linkStyle =
        TextLinkStyles(
            style = SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline),
        )
    val labelStyle = MaterialTheme.typography.bodyLarge
    val countStyle = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold)
    val labels = status.connectors.map { keepUnitSpaces(it.plugText()) }
    val counts = status.connectors.map { it.availabilityText() }
    val longestWordPx =
        rememberLongestWordWidthPx(
            labels.map { it to labelStyle } + counts.map { it to countStyle },
        )
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val sectionPx = constraints.maxWidth
        Column {
            SectionTitle("Live availability")
            // A plug name or availability word wider than the room beside the bolt ("CHAdeMO" or
            // "available" at 200 % font on a narrow split screen) would break inside itself; then
            // every row drops the bolt, a decoration the section's title already says, so the
            // labels keep one start and read whole. Each part is rounded as the row's layout rounds it.
            val besideBoltPx =
                with(LocalDensity.current) {
                    sectionPx - 2 * Space.lg.roundToPx() - LIVE_AVAILABILITY_ICON_SIZE.roundToPx() - Space.md.roundToPx()
                }
            val showBolt = longestWordPx <= besideBoltPx
            status.connectors.forEachIndexed { index, connector ->
                val countColor = if (connector.available > 0) successColor else MaterialTheme.colorScheme.error
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = TouchTarget)
                        .padding(horizontal = Space.lg, vertical = Space.xs)
                        .semantics(mergeDescendants = true) {},
                    horizontalArrangement = Arrangement.spacedBy(Space.md),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showBolt) {
                        TextIcon(
                            AppIcons.Bolt,
                            contentDescription = null,
                            size = LIVE_AVAILABILITY_ICON_SIZE,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    NoteWithAction(
                        modifier = Modifier.weight(1f),
                        horizontalGap = Space.md,
                        note = {
                            Text(
                                labels[index],
                                style = labelStyle,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        },
                        action = {
                            Text(
                                counts[index],
                                style = countStyle,
                                color = countColor,
                            )
                        },
                    )
                }
            }
            val footer =
                buildAnnotatedString {
                    if (isOld) {
                        withStyle(SpanStyle(color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Medium)) {
                            append("Old")
                        }
                        append(FACT_SEPARATOR)
                    }
                    append("Checked $timeText$FACT_SEPARATOR")
                    if (safeSourceUrl != null) {
                        withLink(LinkAnnotation.Url(safeSourceUrl, linkStyle) { openLink(safeSourceUrl) }) {
                            append(status.sourceName)
                        }
                    } else {
                        append(status.sourceName)
                    }
                }
            Text(
                text = footer,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.xs),
            )
        }
    }
}

private val LIVE_AVAILABILITY_ICON_SIZE = 20.sp

@Composable
private fun OrganizerRow(
    organizer: EventOrganizer,
    actions: PlacePageActions,
) {
    val text = organizerText(organizer) ?: return
    val url = httpLink(organizer.url)
    DetailRow(
        icon = AppIcons.Business,
        text = text,
        clickLabel = if (url != null) "Open the organiser's page" else null,
        onClick = url?.let { { actions.onOpenLink(it) } },
    )
}

@Composable
private fun OsmDetailRows(
    placeUri: String,
    osm: OsmDetails,
    showMissingPlug: Boolean = false,
    websitePreviewTarget: String?,
    websitePreview: WebsitePreview?,
    websitePreviewAsked: Boolean,
    onWebsiteImageFailed: () -> Unit,
    onWebsiteVisible: () -> Unit,
    context: PlacePageContext,
    actions: PlacePageActions,
) {
    Column {
        osm.openingHours?.let { OpeningHoursRow(it, context) }
        // "150 kW" and "8.5 m" keep the number with its unit at 200 % font, as search rows and the Overnight card do.
        if (osm.sockets.isNotEmpty()) {
            DetailRow(AppIcons.Bolt, keepUnitSpaces(osm.sockets.joinToString(FACT_SEPARATOR) { it.displayText() }))
        } else if (showMissingPlug) {
            DetailRow(AppIcons.Bolt, PLUG_NOT_KNOWN)
        }
        if (osm.fuels.isNotEmpty()) {
            DetailRow(PlaceKind.Fuel.icon, osm.fuels.joinToString(", "))
        }
        // "Motorhomes allowed · No caravans" is the search rows' text too, joined there.
        osm.motorhome?.let { DetailRow(AppIcons.RvHookup, keepFactSeparators(it)) }
        osm.powerSupply?.let { DetailRow(AppIcons.Bolt, keepUnitSpaces(it)) }
        osm.waterPoint?.let { DetailRow(AppIcons.WaterDrop, it) }
        osm.dumpStation?.let { DetailRow(AppIcons.Info, it) }
        osm.maxLengthText(currentDistanceUnit)?.let { DetailRow(AppIcons.Straighten, keepUnitSpaces(it)) }
        osm.maxHeightText(currentDistanceUnit)?.let { DetailRow(AppIcons.Height, keepUnitSpaces(it)) }
        osm.season?.let { DetailRow(AppIcons.Event, it) }
        osm.toilets?.let { DetailRow(AppIcons.Wc, it) }
        osm.shower?.let { DetailRow(AppIcons.Shower, it) }
        osm.dogs?.let { DetailRow(AppIcons.Pets, it) }
        osm.laundry?.let { DetailRow(AppIcons.LocalLaundryService, it) }
        osm.backcountry?.let { DetailRow(AppIcons.Forest, it) }
        osm.phone?.let { phone ->
            val tel = OsmDetails.telUri(phone)
            DetailRow(AppIcons.Phone, phone, if (tel != null) "Call" else null, onClick = tel?.let { { actions.onOpenLink(it) } })
        }
        val shownWebsite = osm.website ?: websitePreviewTarget
        shownWebsite?.let { site ->
            WebsiteDetailBlock(
                placeUri = placeUri,
                site = site,
                previewTarget = websitePreviewTarget,
                preview = websitePreview,
                previewAsked = websitePreviewAsked,
                onWebsiteImageFailed = onWebsiteImageFailed,
                onWebsiteVisible = onWebsiteVisible,
                actions = actions,
            )
        }
        osm.email?.let { mail -> DetailRow(AppIcons.Mail, mail, "Write an email") { actions.onOpenLink("mailto:$mail") } }
        osm.wheelchair?.let { DetailRow(AppIcons.Accessible, it.text) }
        osm.sacScale?.let { DetailRow(AppIcons.Landscape, it.title) }
        osm.trailVisibility?.let { DetailRow(AppIcons.Landscape, "Trail visibility: $it") }
        osm.surface?.let { DetailRow(AppIcons.Landscape, "Surface: $it") }
        if (osm.cuisine.isNotEmpty()) DetailRow(AppIcons.Restaurant, osm.cuisine.joinToString(", "))
        osm.vegan?.let { DetailRow(AppIcons.Eco, it.text) }
        osm.vegetarian?.let { DetailRow(AppIcons.Eco, it.text) }
        osm.level?.let { DetailRow(AppIcons.Floor, it) }
        osm.operator?.let { DetailRow(AppIcons.Business, "Run by $it") }
        osm.fee?.let { DetailRow(AppIcons.Info, keepUnitSpaces(it)) }
        if (osm.payments.isNotEmpty()) DetailRow(AppIcons.Check, "Accepts " + osm.payments.joinToString(", "))
        if (osm.bitcoin.isNotEmpty()) DetailRow(AppIcons.Bolt, "Accepts " + osm.bitcoin.joinToString(", "))
    }
}

@Composable
private fun WebsiteDetailBlock(
    placeUri: String,
    site: String,
    previewTarget: String?,
    preview: WebsitePreview?,
    previewAsked: Boolean,
    onWebsiteImageFailed: () -> Unit,
    onWebsiteVisible: () -> Unit,
    actions: PlacePageActions,
) {
    val windowSize = LocalWindowInfo.current.containerSize
    var inView by remember(placeUri, site, previewTarget) { mutableStateOf(false) }
    var askedForView by remember(placeUri, previewTarget, actions.offlineMode) { mutableStateOf(false) }
    val currentOnVisible by rememberUpdatedState(onWebsiteVisible)
    LaunchedEffect(inView, previewAsked, previewTarget, actions.offlineMode) {
        if (inView && previewTarget != null && !previewAsked && !actions.offlineMode && !askedForView) {
            askedForView = true
            currentOnVisible()
        }
    }
    Column {
        DetailRow(
            icon = AppIcons.Website,
            text = webUrlDisplayText(site),
            clickLabel = "Open the website",
            modifier =
                if (previewTarget != null) {
                    Modifier.onGloballyPositioned { coords ->
                        val bounds = if (coords.isAttached) coords.boundsInWindow() else Rect.Zero
                        val visible =
                            coords.isAttached &&
                                bounds.width > 0f &&
                                bounds.height > 0f &&
                                bounds.bottom > 0f &&
                                bounds.top < windowSize.height.toFloat() &&
                                bounds.right > 0f &&
                                bounds.left < windowSize.width.toFloat()
                        if (visible != inView) inView = visible
                    }
                } else {
                    Modifier
                },
            onClick = { actions.onOpenLink(site) },
        )
        if (preview != null && (preview.text != null || preview.imageUrl != null)) {
            WebsitePreviewCard(preview, actions, onImageFailed = onWebsiteImageFailed)
        }
    }
}

@Composable
private fun WebsitePreviewCard(
    preview: WebsitePreview,
    actions: PlacePageActions,
    onImageFailed: () -> Unit,
) {
    val text = preview.text
    val imageUrl = preview.imageUrl
    if (text == null && imageUrl == null) return
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.lg, vertical = Space.xs)
                .clip(MaterialTheme.shapes.medium)
                .clickable(onClickLabel = "Open the website", role = Role.Button) { actions.onOpenLink(preview.url) }
                .semantics(mergeDescendants = true) {},
    ) {
        Row(
            Modifier.padding(Space.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val largeFont = LocalDensity.current.fontScale >= LARGE_FONT_SCALE
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Space.xs),
            ) {
                Text(
                    preview.siteName,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (largeFont) 4 else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (text != null) {
                    Text(
                        text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = if (largeFont) 6 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (imageUrl != null) {
                Spacer(Modifier.width(Space.md))
                CompositionLocalProvider(
                    LocalPublicPhotoRedirects provides true,
                    LocalAllowedPhotoOrigin provides null,
                ) {
                    ObserveWebsiteImageSize(imageUrl, onImageFailed) {
                        RemoteImage(
                            imageUrl,
                            contentDescription = null,
                            modifier =
                                Modifier
                                    .size(72.dp)
                                    .clip(MaterialTheme.shapes.small),
                            onFailed = onImageFailed,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailRow(
    icon: ImageVector,
    text: String,
    /** What TalkBack says a tap does ("Call"); set with [onClick]. */
    clickLabel: String? = null,
    modifier: Modifier = Modifier,
    role: Role? = null,
    /**
     * The labels of this row's section ("Search on Tripadvisor", "Search on Google Maps"): at large fonts on
     * a narrow screen, when a word of one of them would break beside the decorative icon ("Tripadvis" /
     * "or") but fits the whole row, every row of the section gives the icon's room to its text, so the
     * rows stay aligned, as the coordinates row drops its pin. These labels are site names: a row that
     * has them draws its text through [LinkLabelText], so a name wider than the whole row ("Booking.com"
     * at 200 dp) breaks after its dot ("Booking." / "com"), and the icon steps aside when that part fits
     * the row but not beside the icon. Empty for rows whose text can be a web
     * address, an email or a fact: an address breaks at its slashes and dots, which the measure of whole
     * words does not see, so those rows keep their icon.
     */
    iconStepsAsideFor: List<String> = emptyList(),
    onClick: (() -> Unit)? = null,
) {
    val style = MaterialTheme.typography.bodyLarge
    val wordWidthsPx = rememberWordWidthsPx(iconStepsAsideFor.map { breakableAfterDots(it) to style })
    val color = if (onClick != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Layout(
        contents =
            listOf(
                { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
                {
                    if (iconStepsAsideFor.isEmpty()) {
                        Text(text, style = style, color = color)
                    } else {
                        LinkLabelText(text, style = style, color = color)
                    }
                },
            ),
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = TouchTarget)
                .then(if (onClick != null) Modifier.clickable(onClickLabel = clickLabel, role = role, onClick = onClick) else Modifier)
                .padding(horizontal = Space.lg, vertical = 10.dp),
    ) { (iconParts, textParts), constraints ->
        val iconPlaceable = iconParts.single().measure(Constraints())
        val iconAndGap = iconPlaceable.width + Space.lg.roundToPx()
        val textMeasurable = textParts.single()
        val width =
            if (constraints.hasBoundedWidth) {
                constraints.maxWidth
            } else {
                constraints.constrainWidth(iconAndGap + textMeasurable.maxIntrinsicWidth(Constraints.Infinity))
            }
        val besideWidth = (width - iconAndGap).coerceAtLeast(0)
        val showIcon = wordWidthsPx.none { it in (besideWidth + 1)..width }
        val textPlaceable = textMeasurable.measure(Constraints(maxWidth = if (showIcon) besideWidth else width))
        val height = constraints.constrainHeight(maxOf(if (showIcon) iconPlaceable.height else 0, textPlaceable.height))
        layout(width, height) {
            if (showIcon) iconPlaceable.placeRelative(0, Alignment.CenterVertically.align(iconPlaceable.height, height))
            textPlaceable.placeRelative(
                if (showIcon) iconAndGap else 0,
                Alignment.CenterVertically.align(textPlaceable.height, height),
            )
        }
    }
}

/**
 * The place's coordinates; a tap copies them, as on CoMaps' and OsmAnd's place pages (Google Maps copies
 * its address and plus code rows the same way). The copy icon says the row copies rather than opens.
 * When a coordinate, or "Copied" with short coordinates, would break inside a word beside the
 * decorative pin or the trailing copy mark at large fonts on narrow screens, the row drops the pin and moves the mark underneath so
 * wrapping happens only after the comma. After a tap "Copied" shows where the coordinates are, as the
 * address line does, so the row keeps its size and its lines.
 */
@Composable
private fun CoordinatesRow(coordinates: String) {
    val copy = rememberCopyText()
    val mark = rememberCopiedMark(coordinates)
    val style = MaterialTheme.typography.bodyLarge
    // Keep "-" attached to its digits in layout so "-13.3777" never leaves "-" alone at line end,
    // while keeping TalkBack, test lookups, and the copied clipboard text as plain ASCII.
    val display = remember(coordinates) { coordinates.replace("-", "-\u2060") }
    // "Copied" counts too, always: with short coordinates ("0, 0") it is the longer word, and
    // deciding on it only after the tap would move the pin.
    val longestTokenPx =
        rememberLongestWordWidthPx(listOf(display to style, COPIED to MaterialTheme.typography.labelLarge))
    val layout = remember(coordinates) { arrayOfNulls<TextLayoutResult>(1) }
    val textModifier =
        if (display == coordinates) {
            Modifier
        } else {
            Modifier.clearAndSetSemantics {
                this.text = AnnotatedString(coordinates)
                getTextLayoutResult { results -> layout[0]?.let(results::add) != null }
            }
        }
    Layout(
        contents =
            listOf(
                {
                    Icon(
                        AppIcons.Place,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                {
                    Box(contentAlignment = Alignment.CenterStart) {
                        // Kept in place while "Copied" is drawn over it.
                        // TalkBack hears "Coordinates copied" alone, as the address line's mark; the
                        // tag and layout let tests check that the hidden coordinates keep their place.
                        Text(
                            display,
                            modifier =
                                if (mark.shown) {
                                    Modifier.clearAndSetSemantics {
                                        testTag = COORDINATES_UNDER_COPIED_TAG
                                        getTextLayoutResult { results -> layout[0]?.let(results::add) != null }
                                    }
                                } else {
                                    textModifier
                                },
                            style = style,
                            color = if (mark.shown) Color.Transparent else Color.Unspecified,
                            onTextLayout = { layout[0] = it },
                        )
                        if (mark.shown) CopiedText(COPIED, spoken = "Coordinates copied")
                    }
                },
                {
                    Icon(
                        AppIcons.ContentCopy,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            ),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = TouchTarget)
                .clickable(onClickLabel = "Copy coordinates") {
                    copy(coordinates)
                    mark.copied()
                }.padding(start = Space.lg, end = Space.lg, top = 10.dp, bottom = 10.dp),
    ) { (pinParts, coordsParts, actionParts), constraints ->
        val pinGap = Space.lg.roundToPx()
        val actionGap = Space.sm.roundToPx()
        val underGap = Space.xs.roundToPx()
        val pinPlaceable = pinParts.single().measure(Constraints())
        val actionPlaceable = actionParts.single().measure(constraints.copy(minWidth = 0, minHeight = 0))
        val coordsMeasurable = coordsParts.single()
        val pinAndGap = pinPlaceable.width + pinGap
        val actionAndGap = actionGap + actionPlaceable.width
        val outerWidth =
            if (constraints.hasBoundedWidth) {
                constraints.maxWidth
            } else {
                constraints.constrainWidth(
                    pinAndGap + coordsMeasurable.maxIntrinsicWidth(Constraints.Infinity) + actionAndGap,
                )
            }
        val showPin = longestTokenPx <= outerWidth - pinAndGap - actionAndGap
        val besideWidth =
            if (showPin) {
                outerWidth - pinAndGap - actionAndGap
            } else {
                outerWidth - actionAndGap
            }
        val actionBeside = longestTokenPx <= besideWidth
        val coordsMaxWidth =
            when {
                actionBeside -> besideWidth
                showPin -> outerWidth - pinAndGap
                else -> outerWidth
            }.coerceAtLeast(0)
        val coordsPlaceable = coordsMeasurable.measure(Constraints(maxWidth = coordsMaxWidth))
        val mainHeight =
            when {
                showPin && actionBeside -> maxOf(pinPlaceable.height, coordsPlaceable.height, actionPlaceable.height)
                showPin -> maxOf(pinPlaceable.height, coordsPlaceable.height)
                actionBeside -> maxOf(coordsPlaceable.height, actionPlaceable.height)
                else -> coordsPlaceable.height
            }
        val contentHeight = if (actionBeside) mainHeight else mainHeight + underGap + actionPlaceable.height
        val height = constraints.constrainHeight(contentHeight)
        val coordsX = if (showPin) pinAndGap else 0
        layout(outerWidth, height) {
            val rowHeight = if (actionBeside) height else mainHeight
            if (showPin) {
                pinPlaceable.placeRelative(0, Alignment.CenterVertically.align(pinPlaceable.height, rowHeight))
            }
            coordsPlaceable.placeRelative(coordsX, Alignment.CenterVertically.align(coordsPlaceable.height, rowHeight))
            val actionX = outerWidth - actionPlaceable.width
            val actionY =
                if (actionBeside) {
                    Alignment.CenterVertically.align(actionPlaceable.height, height)
                } else {
                    mainHeight + underGap
                }
            actionPlaceable.placeRelative(actionX, actionY)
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
    val mark = rememberCopiedMark(address)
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
private fun CopiedText(
    text: String,
    spoken: String? = null,
) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier =
            Modifier.semantics {
                liveRegion = LiveRegionMode.Polite
                if (spoken != null) contentDescription = spoken
            },
    )
}

/** The coordinates row's mark, short so it fits where the coordinates are. */
private const val COPIED = "Copied"

/** The coordinates hidden under "Copied", which TalkBack skips. */
const val COORDINATES_UNDER_COPIED_TAG = "coordinates-under-copied"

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
private fun rememberCopiedMark(key: Any? = Unit): CopiedMark = remember(key) { CopiedMark() }.also { it.Timer() }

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
private fun OpeningHoursRow(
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
            HoursWeekTable(week)
        }
        if (schedule?.mentionsHolidays == true) {
            SmallText("Hours may differ on holidays.", Modifier.padding(start = HOURS_WEEK_INDENT, top = Space.xs))
        }
    }
}

/**
 * The seven days of opening hours under [OpeningHoursRow]: side-by-side aligned columns (`112 dp`
 * minimum, widened to fit the longest day name at large fonts) when the remaining width can hold
 * the widest time span on one line, and stacked day-above-hours on narrower windows so neither day
 * names nor time ranges break mid-token.
 */
@Composable
private fun HoursWeekTable(week: List<HoursRow>) {
    if (week.isEmpty()) return
    val bodyMedium = MaterialTheme.typography.bodyMedium
    val dayStyle = bodyMedium.copy(fontWeight = FontWeight.Bold)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val (widestDayPx, widestTokenPx) =
        remember(week, dayStyle, measurer, density, layoutDirection) {
            val dayMax = week.maxOf { measurer.measure(it.day, dayStyle, maxLines = 1).size.width }
            val tokenMax =
                week.maxOf { row ->
                    row.hours
                        .split(HOURS_TOKEN_SPLIT)
                        .filter { it.isNotEmpty() }
                        .maxOfOrNull { token -> measurer.measure(token, dayStyle, maxLines = 1).size.width }
                        ?: 0
                }
            dayMax to tokenMax
        }
    Layout(
        content = {
            week.forEach { row ->
                val weight = if (row.today) FontWeight.Bold else FontWeight.Normal
                Text(row.day, style = bodyMedium, fontWeight = weight)
                Text(row.hours, style = bodyMedium, fontWeight = weight)
            }
        },
        modifier = Modifier.fillMaxWidth().padding(start = HOURS_WEEK_INDENT, top = Space.sm),
    ) { measurables, constraints ->
        val rowGap = Space.xs.roundToPx()
        val stackedDayGap = Space.sm.roundToPx()
        val dayCol = maxOf(HOURS_DAY_MIN_WIDTH.roundToPx(), widestDayPx + Space.md.roundToPx())
        val maxW = if (constraints.hasBoundedWidth) constraints.maxWidth else maxOf(constraints.minWidth, dayCol + widestTokenPx)
        val sideBySide = dayCol + widestTokenPx <= maxW
        if (sideBySide) {
            val hoursMaxW = (maxW - dayCol).coerceAtLeast(0)
            val dayConstraints = Constraints(maxWidth = dayCol)
            val hoursConstraints = Constraints(maxWidth = hoursMaxW)
            var totalH = 0
            val rows =
                week.indices.map { i ->
                    val dayPlaceable = measurables[i * 2].measure(dayConstraints)
                    val hoursPlaceable = measurables[i * 2 + 1].measure(hoursConstraints)
                    val rowH = maxOf(dayPlaceable.height, hoursPlaceable.height)
                    totalH += rowH + if (i < week.lastIndex) rowGap else 0
                    Triple(dayPlaceable, hoursPlaceable, rowH)
                }
            layout(maxW, constraints.constrainHeight(totalH)) {
                var y = 0
                for ((dayPlaceable, hoursPlaceable, rowH) in rows) {
                    dayPlaceable.placeRelative(0, y)
                    hoursPlaceable.placeRelative(dayCol, y)
                    y += rowH + rowGap
                }
            }
        } else {
            val fullConstraints = Constraints(maxWidth = maxW)
            var totalH = 0
            val rows =
                week.indices.map { i ->
                    val dayPlaceable = measurables[i * 2].measure(fullConstraints)
                    val hoursPlaceable = measurables[i * 2 + 1].measure(fullConstraints)
                    totalH += dayPlaceable.height + hoursPlaceable.height + if (i < week.lastIndex) stackedDayGap else 0
                    dayPlaceable to hoursPlaceable
                }
            layout(maxW, constraints.constrainHeight(totalH)) {
                var y = 0
                for ((dayPlaceable, hoursPlaceable) in rows) {
                    dayPlaceable.placeRelative(0, y)
                    y += dayPlaceable.height
                    hoursPlaceable.placeRelative(0, y)
                    y += hoursPlaceable.height + stackedDayGap
                }
            }
        }
    }
}

private val HOURS_WEEK_INDENT = 40.dp
private val HOURS_DAY_MIN_WIDTH = 112.dp
private val HOURS_TOKEN_SPLIT = Regex("\\s+")

/** A person's name, else their short key. */
internal fun personName(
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
internal fun TaggerRow(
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
                        if (text.isEmpty()) AppIcons.Close else AppIcons.Cancel,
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

/** Prompt row at the top of Posts on motorhome sites, campsites, and car parks to log a night's stay. */
@Composable
private fun SleptHereRow(onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.lg, vertical = Space.xs)
                .heightIn(min = TouchTarget)
                .semantics { role = Role.Button },
    ) {
        Row(
            Modifier.padding(horizontal = Space.md, vertical = Space.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                AppIcons.Hotel,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(Modifier.width(Space.md))
            Text(
                "Slept here",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** The prompt row at the top of the Posts list that opens the unified post/photo composer. */
@Composable
private fun ShareYourExperienceRow(
    viewerPerson: PlacePerson?,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.lg, vertical = Space.xs)
                .heightIn(min = TouchTarget)
                .semantics { role = Role.Button },
    ) {
        Row(
            Modifier.padding(horizontal = Space.md, vertical = Space.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Avatar(viewerPerson, size = 32)
            Spacer(Modifier.width(Space.md))
            Text(
                "Share your experience",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(Space.sm))
            Icon(
                AppIcons.Post,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** One post card in the Posts list: author avatar, name, date (or pending clock), text and attached photos. */
@Composable
private fun PostCard(
    post: PlacePost,
    author: PlacePerson?,
    context: PlacePageContext,
    writes: PlaceWriteActions?,
    actions: PlacePageActions,
    viewer: String? = null,
    alwaysShowDate: Boolean = false,
) {
    val slept = remember(post.content) { parseSleptHerePost(post.content) }
    val follows = actions.typed?.follows.orEmpty()
    val isFollowed = viewer != null && post.author != viewer && (author?.followed == true || post.author in follows)
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.lg, vertical = Space.xs),
    ) {
        Column(
            Modifier.padding(Space.md),
            verticalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Avatar(author, size = 40)
                Spacer(Modifier.width(Space.md))
                Column(Modifier.weight(1f)) {
                    val name = personName(post.author, author)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            name,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (post.pending) {
                            WaitingMark(
                                contentDescription = pendingText(writes?.waiting == true, writes?.busy == true),
                                modifier = Modifier.padding(start = Space.sm),
                            )
                        }
                    }
                    val subtitle =
                        when {
                            slept != null -> {
                                val thenDate =
                                    if (!post.pending) {
                                        Instant.fromEpochMilliseconds(post.indexedAt).toLocalDateTime(context.timeZone).date
                                    } else {
                                        null
                                    }
                                buildList {
                                    add(unbrokenFact("Night of ${dateText(slept.nightDate)}"))
                                    if (isFollowed) add("Following")
                                    if (thenDate != null && thenDate != slept.nightDate) {
                                        add(unbrokenFact("Posted ${dateText(thenDate)}"))
                                    }
                                }.joinToString(FACT_SEPARATOR)
                            }

                            !post.pending -> {
                                val then = Instant.fromEpochMilliseconds(post.indexedAt).toLocalDateTime(context.timeZone)
                                val dateLabel =
                                    if (alwaysShowDate) {
                                        unbrokenFact(dateText(then.date))
                                    } else {
                                        keepUnitSpaces(ageText(context.nowMillis, post.indexedAt, then.date))
                                    }
                                if (alwaysShowDate && isFollowed) "$dateLabel${FACT_SEPARATOR}Following" else dateLabel
                            }

                            isFollowed -> {
                                "Following"
                            }

                            else -> {
                                null
                            }
                        }
                    if (subtitle != null) {
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (slept != null) {
                SleptHereCardBody(slept)
            } else if (post.content.isNotEmpty()) {
                Text(post.content, style = MaterialTheme.typography.bodyLarge, maxLines = 8, overflow = TextOverflow.Ellipsis)
            }
            if (post.images.isNotEmpty()) {
                PostCardPhotos(post.images, actions)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SleptHereCardBody(slept: SleptHerePost) {
    val hasAttrs =
        slept.rating != null ||
            slept.quiet != null ||
            slept.level != null ||
            slept.surroundings != null ||
            slept.legalSigns != null
    if (hasAttrs) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(Space.md),
            verticalArrangement = Arrangement.spacedBy(Space.xs),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            slept.rating?.let { rating ->
                val ratingText = formatSleptStarValue(rating)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.clearAndSetSemantics { contentDescription = "Rated $ratingText out of 5" },
                ) {
                    TextIcon(AppIcons.Star, contentDescription = null, size = 16.sp, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(Space.xs))
                    Text(ratingText, style = MaterialTheme.typography.titleSmall)
                }
            }
            slept.quiet?.let { quiet ->
                Text(quiet.label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            slept.level?.let { level ->
                Text(level.label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            slept.surroundings?.let { surroundings ->
                Text(surroundings.label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            slept.legalSigns?.let { signs ->
                Text(
                    signs.label,
                    style = MaterialTheme.typography.bodyMedium,
                    color =
                        if (signs == SleptLegalSigns.NoOvernight) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                )
            }
        }
    }
    slept.note?.let { note ->
        Text(note, style = MaterialTheme.typography.bodyLarge, maxLines = 8, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun PostCardPhotos(
    images: List<PlacePhoto>,
    actions: PlacePageActions,
) {
    val failed = remember(images) { mutableStateListOf<String>() }
    val shown = images.distinctBy { it.url }.filterNot { it.url in failed }
    if (shown.isEmpty()) return
    LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
        items(shown, key = { it.url }) { photo ->
            PlacePhotoImage(
                photo = photo,
                nexusServers = actions.nexusServers,
                modifier =
                    Modifier
                        .size(96.dp)
                        .clip(MaterialTheme.shapes.small),
                onOpenLink = actions.onOpenLink,
                onFailed = { failed += photo.url },
            )
        }
    }
}

private fun placePhotoCandidates(
    photo: PlacePhoto,
    nexusServers: List<String>,
): List<PlacePhoto> {
    val attachment = photo.attachment ?: return listOf(photo)
    val alternates = nexusServers.mapNotNull { nexusImage(attachment, it) }.filter { it.url != photo.url }
    return (listOf(photo) + alternates).distinctBy { it.url }
}

@Composable
private fun PlacePhotoImage(
    photo: PlacePhoto,
    nexusServers: List<String>,
    modifier: Modifier,
    onOpenLink: (String) -> Unit,
    onFailed: () -> Unit,
) {
    val candidates = remember(photo, nexusServers) { placePhotoCandidates(photo, nexusServers) }
    var attempt by remember(candidates) { mutableIntStateOf(0) }
    val current = candidates.getOrNull(attempt) ?: return
    RemoteImage(
        current.thumbnailUrl,
        contentDescription = "Photo",
        modifier =
            modifier
                // A photo not sent yet is a file on this phone: nothing to open.
                .then(
                    if (!current.url.startsWith("file://")) {
                        Modifier.clickable(
                            onClickLabel = "Open the photo",
                            role = Role.Button,
                        ) { onOpenLink(current.url) }
                    } else {
                        Modifier
                    },
                ),
        onFailed = {
            if (attempt + 1 < candidates.size) {
                attempt++
            } else {
                onFailed()
            }
        },
    )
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

@Composable
private fun AlsoOnSection(
    links: List<AlsoOnLink>,
    actions: PlacePageActions,
) {
    Column {
        SectionTitle("Also on")
        val labels = links.map { it.site }
        links.forEach { link ->
            DetailRow(
                icon = AppIcons.OpenInNew,
                text = link.site,
                clickLabel = "Open ${link.site}",
                role = Role.Button,
                onClick = { actions.onOpenLink(link.uri) },
                iconStepsAsideFor = labels,
            )
        }
    }
}

@Composable
private fun LookUpSection(
    links: List<LookUpLink>,
    onOpenLink: (String) -> Unit,
) {
    Column {
        SectionTitle("Look it up on")
        val labels = links.map { it.label }
        links.forEach { link ->
            DetailRow(
                icon = if (link.isExactMatch) AppIcons.OpenInNew else AppIcons.Search,
                text = link.label,
                clickLabel = link.clickLabel,
                role = Role.Button,
                onClick = { onOpenLink(link.url) },
                iconStepsAsideFor = labels,
            )
        }
    }
}

private const val INITIAL_MANGROVE_REVIEWS = 3

/** Read-only open reviews from Mangrove (`mangrove.reviews`) with attribution and link to Mangrove. */
@Composable
private fun MangroveReviewsSection(
    page: PlacePageState,
    context: PlacePageContext,
    actions: PlacePageActions,
) {
    val reviews = page.mangroveReviews
    val webSubject =
        mangroveSubjectFor(page.place, page.card)
            ?: reviews.firstNotNullOfOrNull { r -> r.subject.takeUnless { it.startsWith("urn:maresi:", ignoreCase = true) } }
            ?: reviews.first().subject
    var expanded by remember(page.place.uri) { mutableStateOf(false) }
    val rated = reviews.mapNotNull { it.rating }
    val summaryText =
        if (rated.isNotEmpty()) {
            val average = rated.average()
            factsLine("${formatMangroveRating(average)} / 5", reviewCountText(reviews.size))
        } else {
            reviewCountText(reviews.size)
        }
    val summaryDescription =
        if (rated.isNotEmpty()) {
            "${formatMangroveRating(rated.average())} out of 5, ${reviewCountText(reviews.size)}"
        } else {
            reviewCountText(reviews.size)
        }
    val shown = if (expanded) reviews else reviews.take(INITIAL_MANGROVE_REVIEWS)

    Column {
        SectionTitle("Reviews from Mangrove")
        Row(
            modifier =
                Modifier
                    .padding(horizontal = Space.lg)
                    .padding(bottom = Space.sm)
                    .semantics(mergeDescendants = true) { contentDescription = summaryDescription },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (rated.isNotEmpty()) {
                TextIcon(AppIcons.Star, contentDescription = null, size = 16.sp, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(Space.xs))
            }
            Text(
                summaryText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        shown.forEach { review ->
            MangroveReviewCard(review, context, actions)
        }
        if (reviews.size > INITIAL_MANGROVE_REVIEWS && !expanded) {
            TextButton(
                onClick = { expanded = true },
                modifier = Modifier.padding(horizontal = Space.lg - SectionActionInset).heightIn(min = TouchTarget),
            ) {
                Text("Show all ${reviews.size} reviews")
            }
        }
        ExternalTextButton("Read on Mangrove") { actions.onOpenLink(mangroveSubjectWebUrl(webSubject)) }
        mangroveCreditEntries(reviews).forEach { (creditLabel, licenceUrl) ->
            SmallText(
                creditLabel,
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = TouchTarget)
                    .clickable(onClickLabel = "Open the licence") { actions.onOpenLink(licenceUrl) }
                    .padding(horizontal = Space.lg)
                    .wrapContentHeight(Alignment.CenterVertically),
            )
        }
    }
}

private fun reviewCountText(count: Int): String = if (count == 1) "1 review" else "$count reviews"

@Composable
private fun MangroveReviewCard(
    review: MangroveReview,
    context: PlacePageContext,
    actions: PlacePageActions,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.lg, vertical = Space.xs),
    ) {
        Column(
            Modifier.padding(Space.md),
            verticalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(
                        review.author ?: "Anonymous",
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val then = Instant.fromEpochMilliseconds(review.writtenAtMillis).toLocalDateTime(context.timeZone)
                    Text(
                        keepUnitSpaces(ageText(context.nowMillis, review.writtenAtMillis, then.date)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                review.rating?.let { rating ->
                    val ratingText = formatMangroveRating(rating)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier =
                            Modifier
                                .padding(start = Space.sm)
                                .semantics(mergeDescendants = true) { contentDescription = "Rated $ratingText out of 5" },
                    ) {
                        TextIcon(AppIcons.Star, contentDescription = null, size = 16.sp, tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(Space.xs))
                        Text(ratingText, style = MaterialTheme.typography.titleSmall)
                    }
                }
            }
            val notice =
                listOfNotNull(
                    if (review.generated) "Automated review" else null,
                    if (review.affiliated) "Affiliated with this place" else null,
                ).joinToString(FACT_SEPARATOR)
            if (notice.isNotEmpty()) {
                SmallText(notice)
            }
            review.opinion?.let { opinion ->
                Text(opinion, style = MaterialTheme.typography.bodyLarge, maxLines = 8, overflow = TextOverflow.Ellipsis)
            }
            if (review.images.isNotEmpty()) {
                MangroveReviewPhotos(review.images, actions)
            }
            if (review.license.uppercase() != "CC-BY-4.0") {
                SmallText(licenceText(review.license))
            }
        }
    }
}

@Composable
private fun MangroveReviewPhotos(
    images: List<MangroveReviewImage>,
    actions: PlacePageActions,
) {
    var failed by remember(images) { mutableStateOf(emptySet<String>()) }
    var loaded by remember(images) { mutableStateOf(emptySet<String>()) }
    val shown = images.distinctBy { it.url }.filterNot { it.url in failed }
    if (shown.isEmpty()) return
    CompositionLocalProvider(LocalSameOriginImageRedirects provides true) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            items(shown, key = { it.url }) { image ->
                if (isAutoLoadedMangrovePhotoUrl(image.url) || image.url in loaded) {
                    RemoteImage(
                        image.url,
                        contentDescription = image.label ?: "Review photo",
                        modifier =
                            Modifier
                                .size(96.dp)
                                .clip(MaterialTheme.shapes.small)
                                .clickable(onClickLabel = "Open the photo", role = Role.Button) { actions.onOpenLink(image.url) },
                        onFailed = { failed = failed + image.url },
                    )
                } else {
                    ExternalReviewPhotoTile(
                        image = image,
                        onLoad = { loaded = loaded + image.url },
                    )
                }
            }
        }
    }
}

/** Test tag on [ExternalReviewPhotoTile]'s gallery icon. */
const val EXTERNAL_PHOTO_ICON_TAG = "external-review-photo-icon"

/** Placeholder tile for a Mangrove review photo hosted outside `files.mangrove.reviews`, loaded on tap. */
@Composable
fun ExternalReviewPhotoTile(
    image: MangroveReviewImage,
    onLoad: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val host = mangrovePhotoHost(image.url)
    val clickLabel = host?.let { "Show photo from $it" } ?: "Show this photo"
    Box(
        modifier =
            modifier
                .widthIn(min = 96.dp, max = 220.dp)
                .heightIn(min = 96.dp)
                .clip(MaterialTheme.shapes.small)
                .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                .clickable(onClickLabel = clickLabel, role = Role.Button, onClick = onLoad)
                .padding(Space.sm),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            TextIcon(
                AppIcons.Gallery,
                contentDescription = null,
                size = EXTERNAL_PHOTO_ICON_SIZE,
                modifier = Modifier.semantics { testTag = EXTERNAL_PHOTO_ICON_TAG },
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(Space.xs))
            Text(
                "Load photo",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (host != null) {
                Text(
                    host,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private val EXTERNAL_PHOTO_ICON_SIZE = 20.sp

private const val LARGE_FONT_SCALE = 1.3f

/** Opens the short form to correct an OpenStreetMap place's details. */
@Composable
private fun EditPlaceRow(onClick: () -> Unit) {
    DetailRow(icon = AppIcons.Edit, text = "Correct this place", role = Role.Button, onClick = onClick)
}

/** Opens the short form to add a missing OpenStreetMap place at this pin. */
@Composable
private fun AddPlaceRow(onClick: () -> Unit) {
    DetailRow(icon = AppIcons.Add, text = "Add a missing place", role = Role.Button, onClick = onClick)
}

/** Google Maps' "Suggest an edit" at the end of a place: here a note to OpenStreetMap's mappers. */
@Composable
private fun ReportProblemRow(onClick: () -> Unit) {
    DetailRow(icon = AppIcons.Flag, text = "Report a map problem", role = Role.Button, onClick = onClick)
}

/** Lets the user hide a stale Overture Maps place on this phone. */
@Composable
private fun NotHereRow(onClick: () -> Unit) {
    DetailRow(icon = AppIcons.Close, text = "Not here?", role = Role.Button, onClick = onClick)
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
private fun DataCredits(
    page: PlacePageState,
    hasWebsitePreview: Boolean = false,
) {
    val pubkyCredit =
        when {
            page.tags.isEmpty() && page.posts.isEmpty() && page.photos.isEmpty() -> null
            page.followedFallback -> "Tags and posts: Pubky (people you follow)"
            else -> "Tags and posts: Pubky (Nexus)"
        }
    val mapLines =
        when (page.place.source) {
            PlaceSource.Overture -> ServerDefaults.overtureAttribution.map { it.label }
            PlaceSource.FuelPrice -> listOfNotNull(page.fuelPrices?.meta?.let { "Fuel prices: ${it.sourceName}" })
            PlaceSource.ChargerStatus -> emptyList()
            else -> listOfNotNull(page.card?.attribution ?: page.osm?.let { "© OpenStreetMap contributors (ODbL)" })
        }
    val pinakesLine =
        when {
            page.card != null -> "Place card: Pinakes"
            hasWebsitePreview -> "Website preview: Pinakes"
            else -> null
        }
    val chargerLine = page.chargerStatus?.let { "Live charger status: ${it.sourceName}" }
    val lines =
        listOfNotNull(pinakesLine) +
            mapLines +
            listOfNotNull(
                chargerLine,
                pubkyCredit,
                if (page.mangroveReviews.isNotEmpty()) "Reviews: Mangrove" else null,
            )
    if (lines.isEmpty()) return
    Column(
        Modifier.padding(start = Space.lg, end = Space.lg, top = Space.xl, bottom = Space.lg),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        lines.forEach { SmallText(it) }
    }
}
