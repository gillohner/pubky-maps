package to.pubky.maps.search

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.LocalPublicPhotoRedirects
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.OpeningSchedule
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.openingLine
import to.pubky.maps.ui.ActionTooltip
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.KeepFocusClearOfEdgeFade
import to.pubky.maps.ui.LOADING
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.NoteWithAction
import to.pubky.maps.ui.SkeletonBar
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TextIcon
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.currentDistanceUnit
import to.pubky.maps.ui.keepFactSeparators
import to.pubky.maps.ui.keepUnitSpaces
import to.pubky.maps.ui.rememberLineCount
import to.pubky.maps.ui.rememberLongestWordWidthPx
import to.pubky.maps.ui.scrollEdgeFade
import to.pubky.maps.ui.successColor
import to.pubky.maps.ui.unbrokenFact
import kotlin.math.roundToInt

/** Photo and star rating preview attached to one spot in the Overnight view. */
data class OvernightSpotExtras(
    val photoUrl: String? = null,
    val stars: Double? = null,
    val reviewCount: Int = 0,
)

private val OvernightPhotoSize = 84.dp

/** The kind's icon in the tile that holds the photo's place, large enough to read as the spot's kind. */
private val OvernightTileIconSize = 36.dp
private val OvernightUtilityIconSize = 16.sp
private val OvernightStarIconSize = 16.sp
private const val LARGE_FONT_CARD_THRESHOLD = 1.3f

/** The test tag of [OvernightSpotCard]'s name row. */
const val OVERNIGHT_CARD_TITLE = "overnight-card-title"

/** Formats a 0.5–5.0 star rating (stays and own ratings go down to half a star) to one decimal place (e.g. `"4.6"`). */
internal fun formatOvernightRating(stars: Double): String {
    val tenths = (stars.coerceIn(0.5, 5.0) * 10.0).roundToInt()
    return "${tenths / 10}.${tenths % 10}"
}

/**
 * Single horizontal row of icon filter buttons (`Free`, then the icons of the other [OvernightFilter]s;
 * `No campsites` only when [includeNoCampsites], `Quiet` only when [includeQuiet]) shown in the Overnight view; it scrolls sideways where the screen is narrower, fading out towards a
 * side while more filters follow there (a filter in view can end just inside the screen's edge). As
 * wide as its filters unless [modifier] says otherwise: beside the bar an empty end would keep touches
 * from the map.
 */
@Composable
fun OvernightFilterIconRow(
    filters: OvernightFilters,
    includeNoCampsites: Boolean,
    includeQuiet: Boolean,
    onToggle: (OvernightFilter) -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = Space.lg, vertical = Space.xs),
) {
    val visibleFilters =
        remember(includeNoCampsites, includeQuiet) {
            OvernightFilter.entries.filter {
                (it != OvernightFilter.NoCampsites || includeNoCampsites) && (it != OvernightFilter.Quiet || includeQuiet)
            }
        }
    val listState = rememberLazyListState()
    KeepFocusClearOfEdgeFade {
        LazyRow(
            modifier = modifier.scrollEdgeFade(listState),
            state = listState,
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            items(visibleFilters, key = { it.name }) { filter ->
                val picked = filters.isSelected(filter)
                OvernightFilterIconButton(
                    filter = filter,
                    selected = picked,
                    onClick = { onToggle(filter) },
                )
            }
        }
    }
}

@Composable
private fun OvernightFilterIconButton(
    filter: OvernightFilter,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val container = if (selected) scheme.primaryContainer else MapSurfaces.control
    val border = if (selected) BorderStroke(1.dp, scheme.primary) else MapSurfaces.edge
    val tint = if (selected) scheme.onPrimaryContainer else scheme.onSurfaceVariant
    val isFree = filter == OvernightFilter.Free
    ActionTooltip(filter.label) {
        Surface(
            onClick = onClick,
            modifier =
                (if (isFree) Modifier.heightIn(min = TouchTarget) else Modifier.size(TouchTarget))
                    .semantics {
                        contentDescription = filter.label
                        role = Role.Checkbox
                        toggleableState = if (selected) ToggleableState.On else ToggleableState.Off
                    },
            shape = CircleShape,
            color = container,
            border = border,
            shadowElevation = Elevation.raised,
            contentColor = tint,
        ) {
            if (isFree) {
                Box(
                    modifier = Modifier.padding(horizontal = Space.md, vertical = Space.xs),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = filter.label,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
            } else {
                Box(contentAlignment = Alignment.Center) {
                    OvernightFilterIcon(filter = filter, tint = tint)
                }
            }
        }
    }
}

@Composable
private fun OvernightFilterIcon(
    filter: OvernightFilter,
    tint: Color = LocalContentColor.current,
) {
    when (filter) {
        OvernightFilter.Free -> {}

        OvernightFilter.Power -> {
            Icon(AppIcons.Bolt, contentDescription = null, tint = tint)
        }

        OvernightFilter.Water -> {
            Icon(AppIcons.WaterDrop, contentDescription = null, tint = tint)
        }

        OvernightFilter.Dump -> {
            Icon(AppIcons.Valve, contentDescription = null, tint = tint)
        }

        OvernightFilter.Toilets -> {
            Icon(AppIcons.Wc, contentDescription = null, tint = tint)
        }

        OvernightFilter.Showers -> {
            Icon(AppIcons.Shower, contentDescription = null, tint = tint)
        }

        OvernightFilter.Dogs -> {
            Icon(AppIcons.Pets, contentDescription = null, tint = tint)
        }

        OvernightFilter.Laundry -> {
            Icon(AppIcons.LocalLaundryService, contentDescription = null, tint = tint)
        }

        OvernightFilter.Quiet -> {
            Icon(AppIcons.Bedtime, contentDescription = null, tint = tint)
        }

        OvernightFilter.Nature -> {
            Icon(AppIcons.Forest, contentDescription = null, tint = tint)
        }

        OvernightFilter.OpenNow -> {
            Icon(AppIcons.Schedule, contentDescription = null, tint = tint)
        }

        OvernightFilter.AllYear -> {
            Icon(AppIcons.Event, contentDescription = null, tint = tint)
        }

        OvernightFilter.NoCampsites -> {
            NoCampsitesFilterIcon(tint)
        }
    }
}

@Composable
private fun NoCampsitesFilterIcon(tint: Color) {
    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
        Icon(AppIcons.Camping, contentDescription = null, tint = tint)
        Canvas(Modifier.size(24.dp)) {
            val pad = 3.dp.toPx()
            drawLine(
                color = tint,
                start = Offset(pad, size.height - pad),
                end = Offset(size.width - pad, pad),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}

/**
 * Status line for the Overnight view: reuses [statusLine] and also reports when Overpass failed so
 * partial results from Pinakes or Photon never look complete.
 */
internal fun overnightStatusLine(
    state: SearchState,
    reach: SearchReach = SearchReach.Online,
): String? {
    if (state.overnightView &&
        state.listed.isEmpty() &&
        !state.searching &&
        !state.filters.hasOvernightFilter &&
        state.hiddenTooShortCount == 0
    ) {
        if (state.offline) {
            return if (state.offlineMaps == SourceState.Answered) {
                "Search is offline: places from your offline maps"
            } else {
                statusLine(state, reach)
            }
        }
        return when {
            state.photon == SourceState.Unreachable && state.offlineMaps == SourceState.Answered -> {
                "Search is not answering: places from your offline maps"
            }

            state.photon == SourceState.Unreachable && state.overpass != SourceState.Answered -> {
                "Search is not answering: no addresses or streets"
            }

            state.pinakes == SourceState.Unreachable -> {
                "Pubky places are not answering"
            }

            state.overpass == SourceState.Unreachable && state.offlineMaps != SourceState.Loading -> {
                "Map places are not answering"
            }

            else -> {
                null
            }
        }
    }
    statusLine(state, reach)?.let { return it }
    if (state.overpass == SourceState.Unreachable && state.offlineMaps != SourceState.Loading) {
        return "Map places are not answering"
    }
    return null
}

/**
 * Runs the pager's own [scroll]. A drag or a TalkBack scroll that takes the pager over ends the
 * scroll and wins; this still returns, so the caller goes on (ends its first sync, clears its mark
 * of the pager's own scroll: a TalkBack scroll sends no drag that would clear it). A cancel of the
 * caller itself (its keys changed) still throws, which leaves both to the restarted caller, and so
 * does a failure of [scroll] other than a takeover.
 */
internal suspend fun PagerState.scrollUnlessTakenOver(scroll: suspend PagerState.() -> Unit) {
    // The scroll runs as a child: its cancel by another scroll does not cancel the caller.
    coroutineScope { launch { scroll() } }
}

/** Snaps a restored pager to [page], through [scrollUnlessTakenOver]. */
suspend fun PagerState.snapToRestoredPage(page: Int) = scrollUnlessTakenOver { scrollToPage(page) }

/**
 * Swipeable bottom card pager for the Overnight view: shows a loading skeleton while querying, an
 * actionable status card when empty, or a [HorizontalPager] of overnight spots with photo, name,
 * stars, price, service icons, distance and a **Directions** button (plus one muted status line
 * when a source did not answer).
 */
@Composable
fun OvernightBottomCardPager(
    state: SearchState,
    userLocation: GeoPoint?,
    now: PlaceClock?,
    reach: SearchReach,
    extrasByUri: Map<String, OvernightSpotExtras>,
    onFocusSpot: (SearchResult) -> Unit,
    onOpenSpot: (SearchResult) -> Unit,
    onDirections: (SearchResult) -> Unit,
    onClearFilters: () -> Unit,
    onSearchThisArea: (() -> Unit)?,
    onShowNearest: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = Space.lg,
) {
    val results = state.listed
    val status = overnightStatusLine(state, reach)
    when {
        showsSkeleton(state) -> {
            OvernightSkeletonCard(modifier = modifier.padding(horizontal = horizontalPadding))
        }

        results.isEmpty() -> {
            OvernightEmptyCard(
                state = state,
                userLocation = userLocation,
                status = status,
                onClearFilters = onClearFilters,
                onSearchThisArea = onSearchThisArea,
                onShowNearest = onShowNearest,
                modifier = modifier.padding(horizontal = horizontalPadding),
            )
        }

        else -> {
            val focusedIndex =
                state.focusedOvernightResult
                    ?.let { focused -> results.indexOfFirst { it.place.uri == focused.place.uri } }
                    ?.takeIf { it >= 0 }
                    ?: 0
            val pagerState =
                rememberPagerState(
                    initialPage = focusedIndex,
                    pageCount = { results.size },
                )
            val listKeys = remember(results) { results.map { it.place.uri } }
            var previousListKeys by remember { mutableStateOf(listKeys) }
            var expectedPage by remember { mutableIntStateOf(focusedIndex) }
            var initialSyncDone by remember { mutableStateOf(false) }
            var programmaticTargetUri by remember { mutableStateOf<String?>(null) }
            val currentResults by rememberUpdatedState(results)
            val currentFocus by rememberUpdatedState(onFocusSpot)
            LaunchedEffect(pagerState.interactionSource) {
                pagerState.interactionSource.interactions.collect { interaction ->
                    if (interaction is DragInteraction.Start) {
                        programmaticTargetUri = null
                    }
                }
            }
            LaunchedEffect(focusedIndex, listKeys) {
                val listChanged = listKeys != previousListKeys
                previousListKeys = listKeys
                val pageBeforeWait = expectedPage
                val targetUri = results.getOrNull(focusedIndex)?.place?.uri
                val wasProgrammatic = programmaticTargetUri != null && programmaticTargetUri == targetUri
                if (!wasProgrammatic) programmaticTargetUri = null
                if (!initialSyncDone) {
                    // Hold onFocusSpot until a restored pager snaps to focusedIndex, e.g. after
                    // rotation when a nearer spot arrived and shifted the saved page index.
                    if (focusedIndex in results.indices) {
                        expectedPage = focusedIndex
                        if (pagerState.currentPage != focusedIndex || pagerState.currentPageOffsetFraction != 0f) {
                            programmaticTargetUri = targetUri
                            pagerState.snapToRestoredPage(focusedIndex)
                        }
                        programmaticTargetUri = null
                    }
                    // Also after a drag interrupted the snap: the effect does not run again for the
                    // same keys, so a sync left open would hold every later swipe.
                    initialSyncDone = true
                    return@LaunchedEffect
                }
                val wasScrolling = pagerState.isScrollInProgress
                if (wasScrolling && !wasProgrammatic) {
                    snapshotFlow { pagerState.isScrollInProgress }.first { !it }
                }
                val userSwipedToOtherPage = wasScrolling && !wasProgrammatic && pagerState.settledPage != pageBeforeWait
                if (!userSwipedToOtherPage && focusedIndex in results.indices) {
                    expectedPage = focusedIndex
                    if (listChanged) {
                        if (pagerState.currentPage != focusedIndex) {
                            programmaticTargetUri = targetUri
                            pagerState.scrollUnlessTakenOver { scrollToPage(focusedIndex) }
                        }
                        programmaticTargetUri = null
                    } else if (pagerState.targetPage != focusedIndex || wasProgrammatic) {
                        programmaticTargetUri = targetUri
                        pagerState.scrollUnlessTakenOver { animateScrollToPage(focusedIndex) }
                        programmaticTargetUri = null
                    }
                }
            }
            LaunchedEffect(pagerState) {
                snapshotFlow {
                    if (!initialSyncDone) {
                        null
                    } else {
                        pagerState.settledPage.takeIf {
                            !pagerState.isScrollInProgress && it == pagerState.currentPage
                        }
                    }
                }.filterNotNull()
                    .distinctUntilChanged()
                    .collect { page ->
                        if (page != expectedPage) {
                            expectedPage = page
                            val item = currentResults.getOrNull(page) ?: return@collect
                            currentFocus(item)
                        }
                    }
            }
            val scope = rememberCoroutineScope()
            Column(
                modifier = modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(Space.xs),
            ) {
                if (status != null) {
                    Surface(
                        modifier =
                            Modifier
                                .padding(horizontal = horizontalPadding)
                                .align(Alignment.CenterHorizontally),
                        shape = MaterialTheme.shapes.large,
                        color = MapSurfaces.control,
                        border = MapSurfaces.edge,
                        shadowElevation = Elevation.raised,
                    ) {
                        Text(
                            text = status,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier =
                                Modifier
                                    .padding(horizontal = Space.md, vertical = Space.xs)
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
                HorizontalPager(
                    state = pagerState,
                    beyondViewportPageCount = 1,
                    contentPadding = PaddingValues(horizontal = horizontalPadding),
                    pageSpacing = Space.md,
                    key = { page -> results[page].place.uri },
                    modifier = Modifier.fillMaxWidth(),
                ) { page ->
                    val result = results[page]
                    val nextAction =
                        if (page + 1 < results.size) {
                            {
                                scope.launch { pagerState.animateScrollToPage(page + 1) }
                                Unit
                            }
                        } else {
                            null
                        }
                    val prevAction =
                        if (page > 0) {
                            {
                                scope.launch { pagerState.animateScrollToPage(page - 1) }
                                Unit
                            }
                        } else {
                            null
                        }
                    OvernightSpotCard(
                        result = result,
                        index = page,
                        total = results.size,
                        userLocation = userLocation,
                        now = now,
                        extras = extrasByUri[result.place.uri],
                        onOpenSpot = { onOpenSpot(result) },
                        onDirections = { onDirections(result) },
                        onPrevious = prevAction,
                        onNext = nextAction,
                    )
                }
            }
        }
    }
}

@Composable
private fun OvernightSkeletonCard(modifier: Modifier = Modifier) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .clearAndSetSemantics { contentDescription = LOADING },
        shape = MaterialTheme.shapes.extraLarge,
        color = MapSurfaces.control,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(Space.md),
            verticalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                Box(Modifier.size(OvernightPhotoSize).clip(MaterialTheme.shapes.medium).background(MapSurfaces.skeleton))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
                    SkeletonBar(Modifier.fillMaxWidth(0.75f), height = 18.dp)
                    SkeletonBar(Modifier.fillMaxWidth(0.5f))
                    SkeletonBar(Modifier.fillMaxWidth(0.4f))
                }
            }
        }
    }
}

@Composable
private fun OvernightEmptyCard(
    state: SearchState,
    userLocation: GeoPoint?,
    status: String?,
    onClearFilters: () -> Unit,
    onSearchThisArea: (() -> Unit)?,
    onShowNearest: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val inArea = state.listedScope == SearchScope.ThisArea && state.resultsViewKnown
    val showAreaEmpty =
        inArea &&
            !state.filters.hasOvernightFilter &&
            state.hiddenTooShortCount == 0 &&
            // Said only when the places to stay could be read: offline from the offline maps, online
            // with Pinakes and Overpass answering; with one of them down, its outage is the line.
            if (state.offline) {
                state.offlineMaps == SourceState.Answered
            } else {
                state.pinakes != SourceState.Unreachable && state.overpass != SourceState.Unreachable
            }
    val line = if (showAreaEmpty) "No places to stay in this area" else (status ?: "No overnight spots found")
    val secondaryStatus = status?.takeIf { showAreaEmpty }
    val nearest = state.nearestOvernightElsewhere
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MapSurfaces.control,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(Space.md),
            verticalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            Text(
                text = line,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (secondaryStatus != null) {
                Text(
                    text = secondaryStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            when {
                state.filters.hasOvernightFilter -> {
                    OutlinedButton(
                        onClick = onClearFilters,
                        modifier = Modifier.heightIn(min = TouchTarget),
                    ) {
                        Text("Clear filters")
                    }
                }

                inArea && nearest != null && onShowNearest != null -> {
                    val distance = distanceText(userLocation, nearest.place.point, currentDistanceUnit)
                    val label =
                        if (distance != null) {
                            "Show nearest: ${nearest.place.title}, $distance"
                        } else {
                            "Show nearest: ${nearest.place.title}"
                        }
                    OutlinedButton(
                        onClick = onShowNearest,
                        modifier = Modifier.heightIn(min = TouchTarget),
                    ) {
                        Text(
                            text = label,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                state.canSearchThisArea && onSearchThisArea != null -> {
                    OutlinedButton(
                        onClick = onSearchThisArea,
                        modifier = Modifier.heightIn(min = TouchTarget),
                    ) {
                        Text("Search this area")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OvernightSpotCard(
    result: SearchResult,
    index: Int,
    total: Int,
    userLocation: GeoPoint?,
    now: PlaceClock?,
    extras: OvernightSpotExtras?,
    onOpenSpot: () -> Unit,
    onDirections: () -> Unit,
    onPrevious: (() -> Unit)? = null,
    onNext: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val place = result.place
    val summary = rememberOvernightSummary(result)
    val distance = distanceText(userLocation, place.point, currentDistanceUnit)?.let(::unbrokenFact)
    val schedule = remember(result.openingHours) { result.openingHours?.let(OpeningSchedule::parse) }
    val opening =
        remember(schedule, now, place.point) {
            schedule?.let { s -> now?.at(place.point)?.let { local -> openingLine(s.status(local), local) } }
        }
    val unit = currentDistanceUnit
    val maxLengthText = remember(result.osmDetails, unit) { result.osmDetails?.maxLengthText(unit)?.let(::keepUnitSpaces) }
    val maxHeightText = remember(result.osmDetails, unit) { result.osmDetails?.maxHeightText(unit)?.let(::keepUnitSpaces) }
    val lastStayText = remember(result.stay) { result.stay?.lastStayText() }
    val groundTexts = remember(result.stay) { result.stay?.groundTexts().orEmpty() }
    val largeFont = LocalDensity.current.fontScale >= LARGE_FONT_CARD_THRESHOLD
    val a11yActions =
        buildList {
            if (onPrevious != null) {
                add(
                    CustomAccessibilityAction("Previous spot") {
                        onPrevious()
                        true
                    },
                )
            }
            if (onNext != null) {
                add(
                    CustomAccessibilityAction("Next spot") {
                        onNext()
                        true
                    },
                )
            }
        }
    var photoFailed by remember(extras?.photoUrl) { mutableStateOf(false) }
    val showPhoto = extras?.photoUrl != null && !photoFailed

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.extraLarge)
                .clickable(role = Role.Button, onClickLabel = "Open place page", onClick = onOpenSpot)
                .semantics {
                    if (a11yActions.isNotEmpty()) customActions = a11yActions
                },
        shape = MaterialTheme.shapes.extraLarge,
        color = MapSurfaces.control,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(Space.md)) {
            val titleStyle = MaterialTheme.typography.titleMedium
            val longestTitleWordPx = rememberLongestWordWidthPx(listOf(place.title to titleStyle))
            val titleMaxLines = if (largeFont) 3 else 2
            // Each part rounded as the layout rounds it (84 dp is 220.5 px at 2.625x), so the
            // measure is never a pixel wider than the room the name really gets.
            val besideRoomPx =
                with(LocalDensity.current) {
                    val mark = if (result.onPubky) PubkyMarkSize.roundToPx() + Space.sm.roundToPx() else 0
                    maxWidth.roundToPx() - OvernightPhotoSize.roundToPx() - Space.md.roundToPx() - mark
                }
            val titleLinesBeside = rememberLineCount(place.title, titleStyle, besideRoomPx)
            // A name with a word wider than the room beside the photo ("Wohnmobilstellplatz" at
            // 200 % font), or one that would take more lines there than the card gives it, goes
            // above the photo on the card's whole width, as Google Maps' place card puts a long
            // name, so it reads whole instead of breaking inside a word or ending in "…".
            val titleAbove = longestTitleWordPx > besideRoomPx || titleLinesBeside > titleMaxLines
            val titleRow: @Composable () -> Unit = {
                Row(
                    modifier = Modifier.fillMaxWidth().testTag(OVERNIGHT_CARD_TITLE),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Space.sm),
                ) {
                    Text(
                        text = place.title,
                        style = titleStyle,
                        maxLines = titleMaxLines,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (result.onPubky) PubkyMark()
                }
            }
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(Space.sm),
            ) {
                if (titleAbove) titleRow()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(Space.md),
                ) {
                    // The photo's place always holds the kind's icon, with the photo over it: a photo
                    // that comes late or fails leaves the card's size as it was.
                    Box(
                        modifier =
                            Modifier
                                .size(OvernightPhotoSize)
                                .clip(MaterialTheme.shapes.medium)
                                .background(MaterialTheme.colorScheme.secondaryContainer),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            result.kind.icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(OvernightTileIconSize),
                        )
                        if (showPhoto) {
                            val photoUrl = checkNotNull(extras.photoUrl)
                            CompositionLocalProvider(LocalPublicPhotoRedirects provides true) {
                                LocalRemoteImage.current(
                                    photoUrl,
                                    null,
                                    Modifier.matchParentSize(),
                                    true,
                                    ContentScale.Crop,
                                ) {
                                    photoFailed = true
                                }
                            }
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(Space.xs),
                    ) {
                        if (!titleAbove) titleRow()
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(Space.sm),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            extras?.stars?.let { stars ->
                                val ratingText = formatOvernightRating(stars)
                                val label =
                                    if (extras.reviewCount > 1) "$ratingText (${extras.reviewCount})" else ratingText
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier =
                                        Modifier.semantics(mergeDescendants = true) {
                                            contentDescription =
                                                if (extras.reviewCount > 1) {
                                                    // A stay spot's stars are always its rated stays' (mergeOvernightExtras).
                                                    val rated = if (result.stay?.stars != null) "rated stays" else "reviews"
                                                    "Rated $ratingText out of 5 from ${extras.reviewCount} $rated"
                                                } else {
                                                    "Rated $ratingText out of 5"
                                                }
                                        },
                                ) {
                                    TextIcon(
                                        AppIcons.Star,
                                        contentDescription = null,
                                        size = OvernightStarIconSize,
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                    Spacer(Modifier.width(Space.xs))
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                            val priceOrKind = summary?.priceText?.let(::keepUnitSpaces) ?: place.category
                            if (priceOrKind != null) {
                                Text(
                                    text = priceOrKind,
                                    style =
                                        MaterialTheme.typography.bodyMedium.copy(
                                            fontWeight = if (summary?.priceText != null) FontWeight.SemiBold else FontWeight.Normal,
                                        ),
                                    color =
                                        if (summary?.priceText != null) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (distance != null) {
                                Text(
                                    text = distance,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        val hasServices =
                            summary?.hasPower == true ||
                                summary?.hasWater == true ||
                                summary?.hasDump == true ||
                                opening != null ||
                                maxLengthText != null ||
                                maxHeightText != null ||
                                groundTexts.isNotEmpty() ||
                                lastStayText != null
                        if (hasServices) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(Space.sm),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (summary != null) {
                                    OvernightUtilityIcons(summary = summary, iconSize = OvernightUtilityIconSize)
                                }
                                if (opening != null) {
                                    Text(
                                        text = keepFactSeparators(opening.text),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (opening.open) successColor else MaterialTheme.colorScheme.error,
                                    )
                                }
                                for (limit in listOfNotNull(maxLengthText, maxHeightText) + groundTexts) {
                                    Text(
                                        text = limit,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (lastStayText != null) {
                                    Text(
                                        text = lastStayText,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
                NoteWithAction(
                    note = {
                        Text(
                            text = "${index + 1} of $total",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    action =
                        if (place.point != null) {
                            {
                                Button(
                                    onClick = onDirections,
                                    modifier = Modifier.heightIn(min = TouchTarget),
                                ) {
                                    LabelIcon(AppIcons.Directions)
                                    Spacer(Modifier.width(Space.sm))
                                    Text("Directions")
                                }
                            }
                        } else {
                            null
                        },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
