package to.pubky.maps.search

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.filterNotNull
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.fuelSummaryText
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.ChargerPlug
import to.pubky.maps.place.LiveChargerStatus
import to.pubky.maps.place.OpeningLine
import to.pubky.maps.place.OpeningSchedule
import to.pubky.maps.place.OvernightRowSummary
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.chargerPlugLabel
import to.pubky.maps.place.openingLine
import to.pubky.maps.ui.AppDropdownMenu
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.FACT_SEPARATOR
import to.pubky.maps.ui.KeepFocusClearOfEdgeFade
import to.pubky.maps.ui.LOADING
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.SectionHeader
import to.pubky.maps.ui.SkeletonBar
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TextIcon
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.currentDistanceUnit
import to.pubky.maps.ui.factsLine
import to.pubky.maps.ui.keepFactSeparators
import to.pubky.maps.ui.keepUnitSpaces
import to.pubky.maps.ui.pillShape
import to.pubky.maps.ui.placeBoundsKey
import to.pubky.maps.ui.rememberSafeLinkOpener
import to.pubky.maps.ui.scrollEdgeFade
import to.pubky.maps.ui.sharedBoundsOf
import to.pubky.maps.ui.staggeredEnter
import to.pubky.maps.ui.successColor
import to.pubky.maps.ui.unbrokenFact

/** Height of the search bar on the map. */
internal val SearchBarHeight = 56.dp

/** The text the bar shows when empty. */
internal const val SEARCH_HINT = "Search"

/** What the empty bar says without a connection: search looks only at what is on the phone. */
internal const val SEARCH_OFFLINE_HINT = "Search offline"

/** What the search screens can do; the map route wires these to a [SearchController]. */
data class SearchActions(
    val onStartEditing: () -> Unit = {},
    val onQueryChange: (String) -> Unit = {},
    val onSubmit: () -> Unit = {},
    val onSelect: (SearchResult) -> Unit = {},
    val onSelectRecent: (RecentSearch) -> Unit = {},
    val onClearQuery: () -> Unit = {},
    val onBack: () -> Unit = {},
    /** "Search this area": the results' text asked again for the map in view. */
    val onSearchThisArea: () -> Unit = {},
    /** The user picked which places the results list (the chips This area / Everywhere). */
    val onScopeChange: (SearchScope) -> Unit = {},
    /** The user picked or unpicked a resource type filter chip (Places / Events). */
    val onTypeFilterChange: (SearchTypeFilter?) -> Unit = {},
    /** The user picked or cleared an EV charger plug filter (`socket:<key>`). */
    val onChargerPlugChange: (String?) -> Unit = {},
    /** The user picked or cleared an EV charger minimum kW filter. */
    val onMinPowerKwChange: (Int?) -> Unit = {},
    /** The user toggled the "Available now" EV charger filter chip. */
    val onAvailableOnlyChange: (Boolean) -> Unit = {},
    /** The user tapped the line to show stations omitted for lacking plug or kW data. */
    val onShowUnknownChargers: () -> Unit = {},
    /** The user toggled sorting fuel stations by cheapest price. */
    val onToggleCheapestFuel: () -> Unit = {},
    /** The user picked a fuel grade for cheapest sorting and row pricing. */
    val onFuelGradeChange: (FuelGrade?) -> Unit = {},
    /** The user toggled an overnight/motorhome/camping filter chip over the results. */
    val onToggleOvernightFilter: (OvernightFilter) -> Unit = {},
    /** The user tapped a Pubky tag filter chip over the results. */
    val onToggleTagFilter: (String) -> Unit = {},
    /** Opens the user's bookmarks and collections; null where there are none. */
    val onOpenSaved: (() -> Unit)? = null,
    /** Removes one recent search (a long press on it); null where the history cannot be changed. */
    val onRemoveRecent: ((RecentSearch) -> Unit)? = null,
    /** A tile of the search page's grid: its kind of place is searched at once. */
    val onKind: (SearchGridKind) -> Unit = {},
    /** The search page's Overnight entry: opens the Overnight map view with pins, icon filters and card pager. */
    val onOvernight: () -> Unit = {},
    /** Focuses a spot in the Overnight view's swipeable card. */
    val onFocusOvernight: (SearchResult) -> Unit = {},
    /** Clears all active overnight filter icons in the Overnight view. */
    val onClearOvernightFilters: () -> Unit = {},
    /** Shows the nearest overnight place outside the searched area after an empty area search. */
    val onShowNearestOvernight: (() -> Unit)? = null,
    /** Starts directions straight to a spot from its card (e.g. the Overnight view's card). */
    val onDirections: ((SearchResult) -> Unit)? = null,
    /** The search page's Events row: upcoming events around the map are searched at once. */
    val onEvents: () -> Unit = {},
    /** The search page's Nature tile: opens the Nature theme on the map. */
    val onNature: () -> Unit = {},
    /**
     * Action when tapping the "zoom in to see any on the map" line on a kind of place's empty
     * results ([offersZoomInForMarks]): the map zooms in to where they are drawn. Null where no map
     * shows or the current map style cannot draw category marks.
     */
    val onZoomInForMarks: (() -> Unit)? = null,
)

private const val SEARCH_HINT_MAX_LINES = 3

/**
 * The search bar: a magnifier and "Search" on the map, with [endActions] at its end (the offline
 * icon and Settings); while searching, a back arrow and a clear button take the place of the
 * magnifier and of those. Focus follows the mode: typing raises the keyboard, anything else lowers
 * it. [hint] is what the empty bar says and TalkBack calls the field ("Choose start" for the route
 * card's start); at large fonts or on narrow screens a long hint wraps cleanly up to
 * [SEARCH_HINT_MAX_LINES] lines instead of clipping on one line. On the search page, which is the
 * bar grown to a page, it has no [container] of its own: the page is its container, in the same
 * fill. While the bar and the page are both on screen (one grows into the other), only the one
 * search is going to [takesFocus]: two fields asking for it in one frame would leave it with the
 * one that is leaving, and the keyboard would go with it.
 */
@Composable
fun SearchBar(
    state: SearchState,
    actions: SearchActions,
    modifier: Modifier = Modifier,
    container: Boolean = true,
    hint: String = SEARCH_HINT,
    takesFocus: Boolean = true,
    endActions: (@Composable RowScope.() -> Unit)? = null,
) {
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val editing = state.mode == SearchMode.Editing
    // The field keeps its own text and selection, so typing never waits for the controller's state
    // (a late value would reset the keyboard's composition); it starts again from the controller's
    // text only when the controller set the text itself (a recent search picked, the bar cleared).
    var field by remember(state.textSetBySearch) { mutableStateOf(TextFieldValue(state.query, TextRange(state.query.length))) }
    LaunchedEffect(editing, takesFocus) {
        if (!takesFocus) return@LaunchedEffect
        if (editing) focusRequester.requestFocus() else focusManager.clearFocus()
    }
    Surface(
        modifier = modifier.heightIn(min = SearchBarHeight).fillMaxWidth(),
        shape = pillShape(SearchBarHeight),
        color = if (container) MapSurfaces.control else Color.Transparent,
        border = if (container) MapSurfaces.edge else null,
        shadowElevation = if (container) Elevation.raised else Elevation.none,
    ) {
        Row(Modifier.heightIn(min = SearchBarHeight), verticalAlignment = Alignment.CenterVertically) {
            if (state.mode == SearchMode.Idle) {
                Icon(
                    AppIcons.Search,
                    contentDescription = null,
                    modifier = Modifier.padding(start = Space.lg, end = Space.xs),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                IconButton(onClick = actions.onBack) { Icon(AppIcons.ArrowBack, contentDescription = "Back") }
            }
            // On the page the text starts where the rows' text does, under it.
            val textStart =
                when {
                    state.mode == SearchMode.Idle -> Space.xs
                    container -> 0.dp
                    else -> Space.sm
                }
            Box(
                Modifier
                    .weight(1f)
                    .padding(start = textStart)
                    .heightIn(min = TouchTarget)
                    .padding(vertical = Space.xs)
                    .pointerInput(focusRequester) {
                        detectTapGestures { focusRequester.requestFocus() }
                    },
                contentAlignment = Alignment.CenterStart,
            ) {
                // Keep the 1-line field aligned with line 1 of a wrapped hint, while still
                // centering a 1-line field or hint inside the 48 dp touch target above.
                Box(contentAlignment = Alignment.TopStart) {
                    if (field.text.isEmpty()) {
                        Text(
                            hint,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = SEARCH_HINT_MAX_LINES,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = field,
                        onValueChange = {
                            val textChanged = it.text != field.text
                            field = it
                            if (textChanged) actions.onQueryChange(it.text)
                        },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, keyboardType = KeyboardType.Text),
                        keyboardActions = KeyboardActions(onSearch = { actions.onSubmit() }),
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester)
                                .onFocusChanged { if (it.isFocused && !editing) actions.onStartEditing() }
                                .semantics { contentDescription = hint },
                    )
                }
            }
            if (field.text.isNotEmpty()) {
                IconButton(onClick = actions.onClearQuery) { Icon(AppIcons.Cancel, contentDescription = "Clear search") }
            } else if (state.mode == SearchMode.Idle && endActions != null) {
                endActions()
                Spacer(Modifier.width(Space.xs))
            } else {
                Spacer(Modifier.width(Space.md))
            }
        }
    }
}

/**
 * The list under the bar. With an empty bar it is where search starts: the [grid] of kinds of place
 * ([SEARCH_GRID]) plus Overnight, Events and (when [SearchActions.onOpenSaved] is set) Bookmarks,
 * then the recent searches (those that start with the
 * text while it is too short to search); without the [grid] (route search), Bookmarks stays a row
 * when [SearchActions.onOpenSaved] is set. Else the results come first: the chips only while they change the list
 * ([SearchState.offersChips]), then the rows, then one line on what is missing ([statusLine]). While
 * a search with nothing listed yet runs, grey rows hold the results' place and cross-fade to them;
 * rows that join or move slide into place.
 *
 * [userLocation] gives each result its distance. [onFirstRowEnd], when given, hears how far (in
 * pixels, from the list's top) the first result reaches, with the chips above it, each time it is
 * laid out with the list at its top (the first row of any kind while there is no result).
 * [listState] is the list's scroll position, for a container that moves it. [now] says whether a
 * result with kept opening hours is open, at the result's own local time; without it rows show no hours.
 * With [rowsGrow] (the results over the map: their sheet or panel), a picked row's bounds grow into
 * its place's header; the search page's rows do not, or each would fly into the sheet that follows it.
 * [reach] says whether the phone has a connection, for the line on what is missing ([statusLine]).
 */
@Composable
fun SearchList(
    state: SearchState,
    recents: List<RecentSearch>,
    userLocation: GeoPoint?,
    actions: SearchActions,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    credits: List<AttributionLink> = emptyList(),
    onFirstRowEnd: ((Int) -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
    now: PlaceClock? = null,
    grid: Boolean = true,
    rowsGrow: Boolean = false,
    reach: SearchReach = SearchReach.Online,
) {
    val shownRecents = recentsFor(state, recents)
    if (onFirstRowEnd != null) {
        val report by rememberUpdatedState(onFirstRowEnd)
        val firstKey = firstRowKey(state, recentsShown = shownRecents != null)
        LaunchedEffect(listState, firstKey) {
            snapshotFlow { firstRowEnd(listState.layoutInfo, firstKey) }.filterNotNull().collect { report(it) }
        }
    }
    LazyColumn(modifier = modifier, state = listState, contentPadding = contentPadding) {
        if (shownRecents != null) {
            // A line on why nothing is searched ("Press Search to look up …") comes before the recent searches.
            statusLine(state, reach)?.let { line ->
                item(key = STATUS_KEY) { StatusLine(line, offline = state.linesOffline, Modifier.rowMotion(this)) }
            }
            if (state.query.isBlank()) {
                if (grid) {
                    item(key = "grid") { KindGrid(actions, Modifier.rowMotion(this)) }
                } else {
                    actions.onOpenSaved?.let { openSaved -> item(key = "saved") { BookmarksRow(openSaved, Modifier.rowMotion(this)) } }
                }
                if (shownRecents.isNotEmpty()) item(key = "recent-title") { SectionHeader("Recent searches", Modifier.rowMotion(this)) }
            }
            items(shownRecents, key = { "recent:${it.key}" }) { entry ->
                RecentRow(
                    entry = entry,
                    userLocation = userLocation,
                    onClick = { actions.onSelectRecent(entry) },
                    onRemove = actions.onRemoveRecent?.let { remove -> { remove(entry) } },
                    modifier = Modifier.rowMotion(this),
                )
            }
        } else {
            // Over the results, so the chips stay where they are when rows come or go.
            if (state.offersChips) item(key = "filters") { FilterChips(state, actions, Modifier.rowMotion(this)) }
            if (showsSkeleton(state)) {
                items(SKELETON_ROWS, key = { "skeleton:$it" }) { index -> SkeletonRow(spoken = index == 0, Modifier.rowMotion(this)) }
            }
            for (group in resultGroups(state.listed, state.listedScope, keepOrder = keepChargerResultOrder(state))) {
                group.title?.let { title -> item(key = "group:$title") { SectionHeader(title, Modifier.rowMotion(this)) } }
                items(group.results, key = ::resultKey) { result ->
                    ResultRow(
                        result,
                        userLocation,
                        now,
                        selected = result == state.selected,
                        grows = rowsGrow,
                        includeMissingPlug = result.place.plugsAsked,
                        preferredFuelGrade = state.activeFuelGrade,
                        modifier = Modifier.rowMotion(this),
                    ) { actions.onSelect(result) }
                }
            }
            val showUnknownLine = showsUnknownChargersLine(state)
            if (state.listed.isNotEmpty() && showUnknownLine) {
                item(key = UNKNOWN_CHARGERS_KEY) {
                    UnknownChargersLine(
                        count = state.unknownChargerCount,
                        availableOnly = state.filters.availableOnly,
                        missingPlugPower = state.unknownHasMissingPlugPower,
                        onClick = actions.onShowUnknownChargers,
                        modifier = Modifier.rowMotion(this),
                    )
                }
            }
            // After the results: what is missing is said once, under what was found.
            statusLine(state, reach)?.let { line ->
                val zoomIn = actions.onZoomInForMarks.takeIf { offersZoomInForMarks(state, reach) }
                item(key = STATUS_KEY) {
                    StatusLine(
                        line,
                        offline = state.linesOffline,
                        modifier = Modifier.rowMotion(this),
                        onClick = zoomIn,
                        onClickLabel = if (zoomIn != null) ZOOM_IN_FOR_MARKS else null,
                        live = state.mode == SearchMode.Results,
                    )
                }
            }
            if (state.listed.isEmpty() && showUnknownLine) {
                item(key = UNKNOWN_CHARGERS_KEY) {
                    UnknownChargersLine(
                        count = state.unknownChargerCount,
                        availableOnly = state.filters.availableOnly,
                        missingPlugPower = state.unknownHasMissingPlugPower,
                        onClick = actions.onShowUnknownChargers,
                        modifier = Modifier.rowMotion(this),
                    )
                }
            }
            // The list may cover the map and its credits: the results' sources are named under them.
            if (state.listed.isNotEmpty() && credits.isNotEmpty()) item(key = "credits") { CreditsLine(credits) }
        }
    }
}

/** A row that joins fades in, one that leaves fades out ([Motion.effects]), and one that moves slides ([Motion.spatialFast]). */
private fun Modifier.rowMotion(scope: LazyItemScope): Modifier =
    with(scope) {
        this@rowMotion.animateItem(fadeInSpec = Motion.effects(), placementSpec = Motion.spatialFast(), fadeOutSpec = Motion.effects())
    }

private fun showsUnknownChargersLine(state: SearchState): Boolean =
    state.unknownChargerCount > 0 && !(state.filters.availableOnly && state.chargerStatusFailed)

/** Grey rows hold the results' place while a search runs with nothing listed yet. */
internal fun showsSkeleton(state: SearchState): Boolean = state.searching && state.listed.isEmpty()

/** As many grey rows as a sheet at half shows of a list at the normal font. */
private const val SKELETON_ROWS = 4

internal fun resultKey(result: SearchResult): String = "result:${result.place.uri}"

/**
 * The key of the row the phone sheet's lowest stop shows whole: the first result row drawn (the
 * first of [resultGroups], which puts those in this area over the [SearchState.listed] elsewhere);
 * with no result under the chips, the first grey row of a running search, else the line saying why
 * nothing is listed. Null for the list's first row (recent searches).
 */
internal fun firstRowKey(
    state: SearchState,
    recentsShown: Boolean,
): String? =
    when {
        recentsShown -> {
            null
        }

        state.listed.isNotEmpty() -> {
            resultKey(resultGroups(state.listed, state.listedScope, keepOrder = keepChargerResultOrder(state)).first().results.first())
        }

        showsSkeleton(state) -> {
            "skeleton:0"
        }

        showsUnknownChargersLine(state) -> {
            UNKNOWN_CHARGERS_KEY
        }

        state.offersChips && statusLine(state) != null -> {
            STATUS_KEY
        }

        else -> {
            null
        }
    }

private fun keepChargerResultOrder(state: SearchState): Boolean = state.showUnknownChargers && state.filters.hasChargerFilter

private const val STATUS_KEY = "status"
private const val UNKNOWN_CHARGERS_KEY = "unknown-chargers"

/** TalkBack click label on the "zoom in to see any on the map" status line button. */
internal const val ZOOM_IN_FOR_MARKS = "Zoom in"

/** A titled part of the results; [title] is null for a list that is not split. */
internal data class ResultGroup(
    val title: String?,
    val results: List<SearchResult>,
)

/**
 * The results as the list shows them: those inside the map in view first, with no title (the first
 * row of the list is a result), then "Elsewhere", once some are elsewhere. A list wholly in view,
 * wholly elsewhere or searched without a known view is one list without a title: a title over every
 * row would say nothing; nor has one the user asked for [SearchScope.Everywhere], which is one list
 * in score order.
 */
internal fun resultGroups(
    results: List<SearchResult>,
    scope: SearchScope = SearchScope.AreaFirst,
    keepOrder: Boolean = false,
): List<ResultGroup> {
    if (keepOrder || scope == SearchScope.Everywhere || results.none { it.inView == false }) return listOf(ResultGroup(null, results))
    val (inside, outside) = results.partition { it.inView == true }
    if (inside.isEmpty()) return listOf(ResultGroup(null, outside))
    return listOf(ResultGroup(null, inside), ResultGroup(ELSEWHERE, outside))
}

internal const val ELSEWHERE = "Elsewhere"

/** The chips' words. */
internal const val THIS_AREA = "This area"
internal const val EVERYWHERE = "Everywhere"
internal const val PLACES_FILTER = "Places"
internal const val EVENTS_FILTER = "Events"
internal const val PLUG_FILTER = "Plug"
internal const val ANY_PLUG = "Any plug"
internal const val MIN_POWER_FILTER = "Min kW"
internal const val ANY_POWER = "Any power"
internal const val CHEAPEST_FILTER = "Cheapest"
internal const val FUEL_GRADE_FILTER = "Fuel"
internal const val AVAILABLE_NOW_FILTER = "Available now"

/**
 * The filter chips over the results, in one horizontal row: scope ("This area", "Everywhere"),
 * resource type ("Places", "Events"), EV charger filters ("Plug", "Min kW") and Pubky tags (`#tag`).
 */
@Composable
private fun FilterChips(
    state: SearchState,
    actions: SearchActions,
    modifier: Modifier = Modifier,
) {
    val scope = state.listedScope
    val tags = state.offeredTags
    var plugMenuOpen by remember { mutableStateOf(false) }
    var powerMenuOpen by remember { mutableStateOf(false) }
    var fuelMenuOpen by remember { mutableStateOf(false) }
    val chipRowState = rememberLazyListState()
    KeepFocusClearOfEdgeFade {
        LazyRow(
            modifier = modifier.fillMaxWidth().scrollEdgeFade(chipRowState),
            state = chipRowState,
            contentPadding = PaddingValues(horizontal = Space.lg),
            horizontalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            if (state.offersScope) {
                for ((chip, label) in listOf(SearchScope.ThisArea to THIS_AREA, SearchScope.Everywhere to EVERYWHERE)) {
                    item(key = "scope:$chip") {
                        val picked = scope == chip
                        FilterChip(
                            selected = picked,
                            onClick = { actions.onScopeChange(if (picked) SearchScope.AreaFirst else chip) },
                            label = { Text(label) },
                            leadingIcon = if (picked) ({ LabelIcon(AppIcons.Check) }) else null,
                        )
                    }
                }
            }
            if (state.offersTypeFilter) {
                for ((chip, label) in listOf(SearchTypeFilter.Places to PLACES_FILTER, SearchTypeFilter.Events to EVENTS_FILTER)) {
                    item(key = "type:$chip") {
                        val picked = state.filters.type == chip
                        FilterChip(
                            selected = picked,
                            onClick = { actions.onTypeFilterChange(if (picked) null else chip) },
                            label = { Text(label) },
                            leadingIcon = if (picked) ({ LabelIcon(AppIcons.Check) }) else null,
                        )
                    }
                }
            }
            if (state.offersAvailableChargerFilter) {
                item(key = "charger:available") {
                    val picked = state.filters.availableOnly
                    FilterChip(
                        selected = picked,
                        onClick = { actions.onAvailableOnlyChange(!picked) },
                        label = { Text(AVAILABLE_NOW_FILTER) },
                        leadingIcon = if (picked) ({ LabelIcon(AppIcons.Check) }) else null,
                    )
                }
            }
            if (state.offersChargerFilter) {
                item(key = "charger:plug") {
                    val pickedPlug = state.filters.chargerPlug
                    Box {
                        FilterChip(
                            selected = pickedPlug != null,
                            onClick = { plugMenuOpen = true },
                            label = { Text(pickedPlug?.let(::chargerPlugLabel) ?: PLUG_FILTER) },
                            leadingIcon = if (pickedPlug != null) ({ LabelIcon(AppIcons.Check) }) else null,
                            trailingIcon = { LabelIcon(AppIcons.ExpandMore) },
                        )
                        AppDropdownMenu(expanded = plugMenuOpen, onDismissRequest = { plugMenuOpen = false }) {
                            if (pickedPlug != null) {
                                DropdownMenuItem(
                                    text = { Text(ANY_PLUG) },
                                    onClick = {
                                        plugMenuOpen = false
                                        actions.onChargerPlugChange(null)
                                    },
                                )
                            }
                            for (plug in ChargerPlug.entries.filter { it.inFilter }) {
                                val selected = plug.osmKey == pickedPlug
                                DropdownMenuItem(
                                    text = { Text(plug.label) },
                                    leadingIcon = if (selected) ({ LabelIcon(AppIcons.Check) }) else null,
                                    onClick = {
                                        plugMenuOpen = false
                                        actions.onChargerPlugChange(if (selected) null else plug.osmKey)
                                    },
                                )
                            }
                        }
                    }
                }
                item(key = "charger:power") {
                    val pickedKw = state.filters.minPowerKw
                    Box {
                        FilterChip(
                            selected = pickedKw != null,
                            onClick = { powerMenuOpen = true },
                            label = { Text(pickedKw?.let { "$it+ kW" } ?: MIN_POWER_FILTER) },
                            leadingIcon = if (pickedKw != null) ({ LabelIcon(AppIcons.Check) }) else null,
                            trailingIcon = { LabelIcon(AppIcons.ExpandMore) },
                        )
                        AppDropdownMenu(expanded = powerMenuOpen, onDismissRequest = { powerMenuOpen = false }) {
                            if (pickedKw != null) {
                                DropdownMenuItem(
                                    text = { Text(ANY_POWER) },
                                    onClick = {
                                        powerMenuOpen = false
                                        actions.onMinPowerKwChange(null)
                                    },
                                )
                            }
                            for (kw in CHARGER_POWER_OPTIONS) {
                                val selected = kw == pickedKw
                                DropdownMenuItem(
                                    text = { Text("$kw+ kW") },
                                    leadingIcon = if (selected) ({ LabelIcon(AppIcons.Check) }) else null,
                                    onClick = {
                                        powerMenuOpen = false
                                        actions.onMinPowerKwChange(if (selected) null else kw)
                                    },
                                )
                            }
                        }
                    }
                }
            }
            if (state.offersFuelFilter) {
                item(key = "fuel:cheapest") {
                    val picked = state.filters.cheapestFuel
                    FilterChip(
                        selected = picked,
                        onClick = actions.onToggleCheapestFuel,
                        label = { Text(CHEAPEST_FILTER) },
                        leadingIcon = if (picked) ({ LabelIcon(AppIcons.Check) }) else null,
                    )
                }
                if (state.availableFuelGrades.size > 1 || state.filters.fuelGrade != null) {
                    item(key = "fuel:grade") {
                        val active = state.activeFuelGrade
                        Box {
                            FilterChip(
                                selected = state.filters.fuelGrade != null,
                                onClick = { fuelMenuOpen = true },
                                label = { Text(active?.label ?: FUEL_GRADE_FILTER) },
                                leadingIcon = if (state.filters.fuelGrade != null) ({ LabelIcon(AppIcons.Check) }) else null,
                                trailingIcon = { LabelIcon(AppIcons.ExpandMore) },
                            )
                            AppDropdownMenu(expanded = fuelMenuOpen, onDismissRequest = { fuelMenuOpen = false }) {
                                for (grade in state.availableFuelGrades) {
                                    val selected = grade == active
                                    DropdownMenuItem(
                                        text = { Text(grade.label) },
                                        leadingIcon = if (selected) ({ LabelIcon(AppIcons.Check) }) else null,
                                        onClick = {
                                            fuelMenuOpen = false
                                            actions.onFuelGradeChange(if (grade == state.filters.fuelGrade) null else grade)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (state.offersOvernightFilter) {
                overnightFilterChips(
                    filters = state.filters.overnight,
                    includeNoCampsites = state.offersNoCampsitesFilter,
                    includeQuiet = state.offersQuietFilter,
                    onToggle = actions.onToggleOvernightFilter,
                )
            }
            items(tags, key = { "tag:$it" }) { tag ->
                val picked = tag in state.filters.tags
                FilterChip(
                    selected = picked,
                    onClick = { actions.onToggleTagFilter(tag) },
                    label = { Text("#$tag") },
                    leadingIcon = if (picked) ({ LabelIcon(AppIcons.Check) }) else null,
                )
            }
        }
    }
}

/**
 * Where the row with [key] (else the list's first row) ends, from the list's top, or null while the
 * list is scrolled away from its top. While that row is not laid out yet (the rows above it fill a
 * low sheet, as the chips do while the sheet rises from the bottom edge), a pixel past the last row
 * laid out and the list's end padding, which no row is laid out in: a sheet grown to that lays out
 * the next row, and so reaches the one with [key].
 */
private fun firstRowEnd(
    layout: LazyListLayoutInfo,
    key: String?,
): Int? {
    val shown = layout.visibleItemsInfo
    val top = shown.firstOrNull() ?: return null
    if (top.index != 0 || top.offset != 0) return null
    val row = if (key == null) top else shown.firstOrNull { it.key == key }
    val end = (row ?: shown.last()).let { it.offset + it.size - layout.viewportStartOffset }
    return if (row == null) end + layout.afterContentPadding + 1 else end
}

/** The sources of the results, each a link (Photon, OpenStreetMap). */
@Composable
private fun CreditsLine(credits: List<AttributionLink>) {
    val openLink = rememberSafeLinkOpener()
    val linkStyles = TextLinkStyles(style = SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant))
    val text =
        buildAnnotatedString {
            credits.forEachIndexed { i, link ->
                if (i > 0) append("  ")
                withLink(LinkAnnotation.Url(link.url, linkStyles) { openLink(link.url) }) { append(link.lineLabel) }
            }
        }
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.md),
    )
}

/**
 * The recent searches to show: all of them for an empty bar, those starting with the text while it is
 * too short to search; null once results are what the list shows.
 */
internal fun recentsFor(
    state: SearchState,
    recents: List<RecentSearch>,
): List<RecentSearch>? {
    val text = state.query.trim()
    if (state.listed.isNotEmpty() || state.photon != SourceState.Idle || state.pinakes != SourceState.Idle ||
        state.overpass != SourceState.Idle
    ) {
        return null
    }
    if (text.isEmpty()) return recents
    if (text.length >= SearchController.MIN_QUERY_LENGTH) return null
    val prefix = normalizeForMatch(text)
    return recents.filter { r ->
        normalizeForMatch(r.query).startsWith(prefix) || r.place?.let { normalizeForMatch(it.title).startsWith(prefix) } == true
    }
}

/** Why search may reach no server, for the line that says what to do about it ([statusLine]). */
enum class SearchReach {
    /** The phone has a connection: servers that do not answer are a matter of the server lists. */
    Online,

    /** The phone has no connection. */
    NoConnection,

    /** Offline mode is on: the app asks no server. */
    OfflineMode,
}

/**
 * One line on what the list lacks, in plain words: offline, one source missing, nothing found, or
 * Search to press. It names no server software: "search" is the addresses and streets, "Pubky
 * places" what people referenced on Pubky, "events" a search for events; which server that is, is in Settings. With no server
 * answering, [reach] says what to check: the connection only when the phone has none, else the
 * server lists (or nothing, in Offline mode).
 */
internal fun statusLine(
    state: SearchState,
    reach: SearchReach = SearchReach.Online,
): String? {
    val text = state.query.trim()
    if (state.waitsForSearch) return "Press Search to look up “$text”"
    townNotFound(state)?.let { return it }
    val queryText = searchQueryText(text)
    if (isEventSearch(queryText) || state.filters.type == SearchTypeFilter.Events) return eventsLine(state, reach)
    val tagSearch = parseTagSearch(queryText)
    if (tagSearch != null || state.filters.tags.isNotEmpty()) {
        val display =
            if (state.filters.tags.isEmpty()) {
                queryText
            } else {
                listOfNotNull(
                    queryText.takeIf { it.isNotEmpty() },
                    *state.filters.tags
                        .map { "#$it" }
                        .toTypedArray(),
                ).joinToString(" ")
            }
        return tagSearchLine(state, display, tagSearch?.eventsOnly == true, reach)
    }
    val emptyChargerFilter =
        state.filters.hasChargerFilter &&
            !state.searching &&
            state.resultsAreCurrent &&
            state.listed.isEmpty() &&
            !(state.filters.availableOnly && state.chargerStatusFailed) &&
            (state.overpass == SourceState.Answered || state.offlineMaps == SourceState.Answered)
    val emptyOvernightFilter =
        state.filters.hasOvernightFilter &&
            !state.searching &&
            state.resultsAreCurrent &&
            state.listed.isEmpty() &&
            (
                state.overpass == SourceState.Answered ||
                    state.offlineMaps == SourceState.Answered ||
                    (state.overpass == SourceState.Idle && (state.photon == SourceState.Answered || state.pinakes == SourceState.Answered))
            )
    val emptyTooShort =
        !state.searching &&
            state.resultsAreCurrent &&
            state.listed.isEmpty() &&
            state.hiddenTooShortCount > 0 &&
            !(state.offline && state.offlineMissingFactKeys)
    return when {
        emptyChargerFilter -> {
            emptyChargerFilterMessage(state)
        }

        emptyOvernightFilter -> {
            emptyOvernightFilterMessage(state)
        }

        emptyTooShort -> {
            tooShortMessage(state.hiddenTooShortCount)
        }

        state.offline -> {
            when {
                state.offlineMaps == SourceState.Loading -> {
                    null
                }

                state.offlineMaps == SourceState.Answered -> {
                    if (state.listed.isEmpty() && state.resultsAreCurrent) {
                        if (state.offlineMissingFactKeys) {
                            if ("fuel:lpg" in state.resolvedCategory()?.requiredFacts.orEmpty()) {
                                "Your offline maps don't say who sells LPG"
                            } else {
                                "Your offline maps don't hold those details"
                            }
                        } else if (state.hiddenTooShortCount > 0) {
                            tooShortMessage(state.hiddenTooShortCount)
                        } else if (state.listedScope == SearchScope.ThisArea && state.resultsViewKnown) {
                            "Nothing in this area of your offline maps matches “$text”"
                        } else {
                            "Nothing in your offline maps matches “$text”"
                        }
                    } else {
                        "Search is offline: places from your offline maps"
                    }
                }

                else -> {
                    when (reach) {
                        SearchReach.Online -> "Search is offline. Check the server lists in Settings."
                        SearchReach.NoConnection -> "Search is offline. Check your connection."
                        SearchReach.OfflineMode -> "Search is offline: Offline mode is on"
                    }
                }
            }
        }

        state.photon == SourceState.Unreachable && state.offlineMaps == SourceState.Loading -> {
            null
        }

        state.photon == SourceState.Unreachable && state.offlineMaps == SourceState.Answered -> {
            "Search is not answering: places from your offline maps"
        }

        state.photon == SourceState.Unreachable && state.overpass != SourceState.Answered -> {
            "Search is not answering: no addresses or streets"
        }

        state.pinakes == SourceState.Unreachable -> {
            "Pubky places are not answering"
        }

        state.chargerStatusFailed -> {
            "Live charger status is not answering"
        }

        !state.searching &&
            state.resultsAreCurrent &&
            state.listed.isEmpty() &&
            (state.photon == SourceState.Answered || state.pinakes == SourceState.Answered || state.overpass == SourceState.Answered) -> {
            // A category's places in view are on the map, from its tiles (CategoryPins), list or not.
            if (state.filters.hasChargerFilter) {
                emptyChargerFilterMessage(state)
            } else if (state.filters.hasOvernightFilter) {
                emptyOvernightFilterMessage(state)
            } else if (state.hiddenTooShortCount > 0) {
                tooShortMessage(state.hiddenTooShortCount)
            } else if (state.categoryOnMap != null) {
                // Further out than the zoom where the base map's tiles hold every point of interest, the
                // map has (almost) no badges to mark: say how to see them rather than point at an empty map.
                if (state.mapTooFarForMarks) {
                    categoryZoomInLine(text)
                } else {
                    "Nothing to list for “$text”: the map marks any in view"
                }
            } else if (state.listedScope == SearchScope.ThisArea && state.resultsViewKnown) {
                "Nothing in this area matches “$text”"
            } else {
                "No results for “$text”"
            }
        }

        else -> {
            null
        }
    }
}

private fun categoryZoomInLine(text: String): String = "Nothing to list for “$text”: zoom in to see any on the map"

/**
 * Whether the results' "zoom in to see any on the map" line acts as a button: a kind of place with
 * nothing to list while the map is further out than its tiles hold places ([SearchState.mapTooFarForMarks]).
 * Only on the results, the sheet or panel beside the map, where the user sees the map zoom; the
 * search page covers it on a phone.
 */
internal fun offersZoomInForMarks(
    state: SearchState,
    reach: SearchReach = SearchReach.Online,
): Boolean = state.mode == SearchMode.Results && statusLine(state, reach) == categoryZoomInLine(state.query.trim())

private fun tooShortMessage(count: Int): String =
    if (count == 1) "1 place here is too small for your vehicle" else "$count places here are too small for your vehicle"

private fun emptyChargerFilterMessage(state: SearchState): String {
    val inArea = state.listedScope == SearchScope.ThisArea && state.resultsViewKnown
    return if (state.filters.availableOnly) {
        if (inArea) "No available charging stations in this area" else "No available charging stations match your filter"
    } else if (inArea) {
        "No matching charging stations in this area"
    } else {
        "No charging stations match your plug or power filter"
    }
}

private fun emptyOvernightFilterMessage(state: SearchState): String {
    val summary = keepFactSeparators(state.filters.overnight.summaryLabel())
    val inArea = state.listedScope == SearchScope.ThisArea && state.resultsViewKnown
    return when {
        // Quiet is what stays on Pubky say, and no offline map holds them: the stays were not read,
        // also when a cached Overpass answer makes the search itself not offline.
        state.filters.overnight.quiet &&
            (state.staySpots == SourceState.Unreachable || (state.offline && state.staySpots != SourceState.Answered)) -> {
            "Quiet comes from stays on Pubky, which need a connection"
        }

        state.filters.overnight.nature &&
            state.filters.overnight.canListStaySpot &&
            !state.offline &&
            state.staySpots == SourceState.Unreachable -> {
            "Can't reach stays on Pubky for Nature"
        }

        state.offline && state.offlineMaps == SourceState.Answered -> {
            state.filters.overnight.offlineMissingLine(state.offlineOvernightWithoutFacts) ?: if (inArea) {
                "Nothing in this area of your offline maps matches $summary"
            } else {
                "Nothing in your offline maps matches $summary"
            }
        }

        inArea -> {
            "Nothing in this area matches $summary"
        }

        else -> {
            "No overnight places match $summary"
        }
    }
}

/**
 * Adds overnight/motorhome/camping filter chips (every [OvernightFilter]; `No campsites` only when
 * [includeNoCampsites], `Quiet` only when [includeQuiet]: where the search lists stay spots, the only
 * places it can keep).
 */
internal fun androidx.compose.foundation.lazy.LazyListScope.overnightFilterChips(
    filters: OvernightFilters,
    includeNoCampsites: Boolean,
    includeQuiet: Boolean,
    onToggle: (OvernightFilter) -> Unit,
    keyPrefix: String = "overnight",
    enabled: Boolean = true,
) {
    for (filter in OvernightFilter.entries) {
        if (filter == OvernightFilter.NoCampsites && !includeNoCampsites) continue
        if (filter == OvernightFilter.Quiet && !includeQuiet) continue
        item(key = "$keyPrefix:${filter.name}") {
            val picked = filters.isSelected(filter)
            FilterChip(
                selected = picked,
                onClick = { onToggle(filter) },
                enabled = enabled,
                label = { Text(filter.label) },
                leadingIcon = if (picked) ({ LabelIcon(AppIcons.Check) }) else null,
            )
        }
    }
}

/**
 * The line of a search for events ([isEventSearch]), which asks Pinakes alone: none of its servers
 * answering (what to check, as for search offline), or no event coming up in the area.
 */
private fun eventsLine(
    state: SearchState,
    reach: SearchReach,
): String? =
    when {
        state.pinakes == SourceState.Unreachable -> {
            when (reach) {
                SearchReach.Online -> "Events are not answering. Check the server lists in Settings."
                SearchReach.NoConnection -> "Events need a connection. Check your connection."
                SearchReach.OfflineMode -> "Events need a connection: Offline mode is on"
            }
        }

        !state.searching && state.resultsAreCurrent && state.listed.isEmpty() && state.hiddenTooShortCount > 0 -> {
            tooShortMessage(state.hiddenTooShortCount)
        }

        !state.searching && state.resultsAreCurrent && state.listed.isEmpty() && state.pinakes == SourceState.Answered -> {
            if (state.listedScope == SearchScope.ThisArea &&
                state.resultsViewKnown
            ) {
                "No upcoming events in this area"
            } else {
                "No upcoming events nearby"
            }
        }

        else -> {
            null
        }
    }

/**
 * The line of a `#tag` search ([parseTagSearch]), which asks Pinakes alone: none of its servers
 * answering (what to check, as for events), or no matching place or upcoming event.
 */
private fun tagSearchLine(
    state: SearchState,
    rawText: String,
    eventsOnly: Boolean,
    reach: SearchReach,
): String? {
    if (eventsOnly) return eventsLine(state, reach)
    return when {
        state.pinakes == SourceState.Unreachable -> {
            when (reach) {
                SearchReach.Online -> "Pubky tags are not answering. Check the server lists in Settings."
                SearchReach.NoConnection -> "Pubky tags need a connection. Check your connection."
                SearchReach.OfflineMode -> "Pubky tags need a connection: Offline mode is on"
            }
        }

        !state.searching && state.resultsAreCurrent && state.listed.isEmpty() && state.hiddenTooShortCount > 0 -> {
            tooShortMessage(state.hiddenTooShortCount)
        }

        !state.searching && state.resultsAreCurrent && state.listed.isEmpty() && state.pinakes == SourceState.Answered -> {
            if (state.listedScope == SearchScope.ThisArea && state.resultsViewKnown) {
                "Nothing in this area matches “$rawText”"
            } else {
                "No results for “$rawText”"
            }
        }

        else -> {
            null
        }
    }
}

/** Why a short plus code with its town ([plusCodeNearTown]), also in a `geo:` URI's `q=`, shows no point: its town was not found. */
private fun townNotFound(state: SearchState): String? {
    val text = state.query.trim()
    val near = plusCodeNearTown((parseGeoInput(text) as? GeoInput.Query)?.text ?: text) ?: return null
    if (state.searching || !state.resultsAreCurrent || state.listed.isNotEmpty() || state.photon == SourceState.Idle) return null
    val alone = "Search ${near.code} alone to place it near the map's centre."
    return when {
        state.photon == SourceState.Answered -> "No town “${near.town}” found to place the plus code ${near.code}."
        state.offlineMaps == SourceState.Answered -> "“${near.town}” is not in your offline maps, and search is not answering. $alone"
        else -> "The town “${near.town}” cannot be looked up: search is not answering. $alone"
    }
}

/**
 * The line on what is missing. [offline], its cloud stands where a row's icon does and its text
 * where a row's text does; without an icon the line starts at the list's edge, as a title does.
 * When [onClick] is given, the line itself is a full-touch-target button in the primary colour.
 * [live] marks the line as a polite live region on the results so TalkBack reads updates
 * such as zooming in past the marks threshold without interrupting typing.
 */
@Composable
private fun StatusLine(
    text: String,
    offline: Boolean,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    live: Boolean = false,
) {
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .then(
                    if (onClick != null) {
                        Modifier
                            .heightIn(min = TouchTarget)
                            .clickable(role = Role.Button, onClickLabel = onClickLabel, onClick = onClick)
                    } else {
                        Modifier
                    },
                ).then(
                    if (live) {
                        Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                    } else {
                        Modifier
                    },
                ).padding(horizontal = Space.lg, vertical = Space.md),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (offline) {
            Box(Modifier.width(TouchTarget), contentAlignment = Alignment.Center) {
                Icon(AppIcons.CloudOff, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(Space.sm))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (onClick != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun UnknownChargersLine(
    count: Int,
    availableOnly: Boolean,
    missingPlugPower: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label =
        when {
            !availableOnly -> "$count more without plug or power data"
            missingPlugPower -> "$count more without live status or plug data"
            else -> "$count more without live status"
        }
    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = TouchTarget)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = Space.lg, vertical = Space.md),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
    }
}

/** The side of the round tonal container that holds a row's icon. */
internal val RowIconSize = 40.dp

/**
 * A row's icon in its round tonal container: a result's kind in the secondary tone, the list's own
 * rows in a quiet one. It stands in the middle of a slot as wide as the bar's Back button, so the
 * icons are under the arrow and the rows' text under the field's.
 */
@Composable
private fun RowIcon(
    icon: ImageVector,
    quiet: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.width(TouchTarget), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(RowIconSize).background(if (quiet) scheme.surfaceContainerHighest else scheme.secondaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = if (quiet) scheme.onSurfaceVariant else scheme.onSecondaryContainer)
        }
    }
}

/**
 * The shape every row of the list has: its icon in a 40 dp tonal circle, its name (up to 2 lines),
 * then [lines] under it, and [end] at its end. The text starts at the same place in every row.
 */
@Composable
private fun ListRow(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    quiet: Boolean = false,
    container: Color = Color.Transparent,
    end: (@Composable () -> Unit)? = null,
    lines: @Composable () -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .background(container)
            .heightIn(min = RowIconSize + Space.lg)
            .padding(horizontal = Space.lg, vertical = Space.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowIcon(icon, quiet)
        Column(Modifier.weight(1f).padding(start = Space.sm)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            lines()
        }
        if (end != null) {
            Spacer(Modifier.width(Space.md))
            end()
        }
    }
}

private const val LARGE_FONT_SCALE = 1.3f
private const val ADDRESS_MAX_LINES = 2
private const val LARGE_FONT_ADDRESS_MAX_LINES = 4

@Composable
private fun rowAddressMaxLines(): Int =
    if (LocalDensity.current.fontScale >= LARGE_FONT_SCALE) LARGE_FONT_ADDRESS_MAX_LINES else ADDRESS_MAX_LINES

/** A line under a row's name: its facts, details, or its address. */
@Composable
private fun RowLine(
    text: String,
    maxLines: Int = Int.MAX_VALUE,
) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

/** What TalkBack says of the mark on a place people referenced on Pubky. */
internal const val ON_PUBKY = "On Pubky"

/**
 * The small mark of a place people referenced on Pubky: a dot in the teal such a place's badge has
 * on the map, with its white centre, so the row and the map say it the same way. Without the
 * badge's white ring, which stands out from a map but would ring the dot on a dark sheet.
 */
@Composable
internal fun PubkyMark() {
    Box(
        Modifier.size(PubkyMarkSize).background(MapColors.PubkyPlace, CircleShape).semantics { contentDescription = ON_PUBKY },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(PubkyMarkCentre).background(Color.White, CircleShape))
    }
}

internal val PubkyMarkSize = 16.dp
private val PubkyMarkCentre = 6.dp

/**
 * A search result: its kind's icon in a tonal circle, its name, one line of facts ("Café · 790 m ·
 * Open · Closes 18:00": its kind, how far it is, and whether it is open now when an offline area
 * keeps its opening hours, in the theme's green or red as on the place page), its address, and the
 * Pubky mark when people referenced it; an event's row says when it is in place of its kind
 * ("Tomorrow, 19:00–22:00 · 790 m") and the service it is listed on in place of an address. Facts,
 * fuel prices, and EV/motorhome details wrap in full; the name takes up to 2 lines and the address
 * takes up to 2 lines (4 from 130 % font) so at Android's largest font a row still shows its details
 * and town whole. Where it [grows], its bounds are shared
 * with its place page's header ([sharedBoundsOf]): picked, it grows into it.
 */
@Composable
private fun ResultRow(
    result: SearchResult,
    userLocation: GeoPoint?,
    now: PlaceClock?,
    selected: Boolean,
    grows: Boolean,
    includeMissingPlug: Boolean = true,
    preferredFuelGrade: FuelGrade? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val place = result.place
    val schedule = remember(result.openingHours) { result.openingHours?.let(OpeningSchedule::parse) }
    val opening =
        remember(schedule, now, place.point) {
            schedule?.let { s -> now?.at(place.point)?.let { local -> openingLine(s.status(local), local) } }
        }
    val eventLine =
        remember(result.event, now, place.point) {
            result.event?.let { event -> now?.let { eventTimeText(event, it.now, event.zoneOf(place.point, it.phoneZone)) } }
        }
    val unit = currentDistanceUnit
    val facts = resultFacts(result, distanceText(userLocation, place.point, unit), eventLine)
    val nowEpochSec = now?.now?.epochSeconds ?: result.fuelPrices?.meta?.fetchedAt ?: 0L
    val fuelSummary =
        remember(result.fuelPrices, preferredFuelGrade, nowEpochSec) {
            result.fuelPrices?.let { fuelSummaryText(it, preferredFuelGrade, nowEpochSec) }
        }
    val overnightSummary = rememberOvernightSummary(result)
    val detailSummary =
        remember(
            place.title,
            result.isChargingStation,
            result.isFuelStation,
            result.isMotorhomePlace,
            result.osmDetails,
            result.chargerStatus,
            includeMissingPlug,
            fuelSummary == null,
            overnightSummary == null,
            unit,
        ) {
            result.rowDetailsSummary(
                includeMissingPlug,
                includeFuels = fuelSummary == null,
                includeOvernightAmenities = overnightSummary == null,
                unit = unit,
            )
        }
    ListRow(
        icon = result.kind.icon,
        title = place.title,
        modifier = modifier.sharedBoundsOf(placeBoundsKey(place.uri).takeIf { grows }).clickable(onClick = onClick),
        container = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        end = if (result.onPubky) ({ PubkyMark() }) else null,
    ) {
        overnightSummary?.let { OvernightSummaryLine(it) }
        if (facts.isNotEmpty() || opening != null || result.chargerStatus != null) {
            FactsLine(
                facts = facts,
                opening = opening,
                chargerStatus = result.chargerStatus,
                point = place.point,
                now = now,
            )
        }
        fuelSummary?.let { RowLine(keepFactSeparators(keepUnitSpaces(it))) }
        detailSummary?.let { RowLine(keepFactSeparators(keepUnitSpaces(it))) }
        resultAddress(result)?.let { RowLine(it, maxLines = rowAddressMaxLines()) }
    }
}

private val OVERNIGHT_ICON_SIZE = 16.sp

/**
 * [SearchResult.overnightSummary] of [result], kept while what it reads stays: also whether a `;` list names the
 * row by a car park first (`amenity=parking;charging_station`), which keeps the line a charger drops; the facts
 * or category that say it may arrive after the row is shown.
 */
@Composable
internal fun rememberOvernightSummary(result: SearchResult): OvernightRowSummary? =
    remember(
        result.isOvernightPlace,
        result.isChargingStation,
        result.isFuelStation,
        result.osmDetails,
        result.isNamedByOtherAmenity,
    ) {
        result.overnightSummary()
    }

/**
 * First-line summary on overnight/camping/motorhome rows: price or `"Free"`, then small power,
 * fresh water and dump station icons where known. Wraps cleanly at large font scales.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OvernightSummaryLine(
    summary: OvernightRowSummary,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        summary.priceText?.let { price ->
            Text(
                text = keepUnitSpaces(price),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        OvernightUtilityIcons(summary = summary, iconSize = OVERNIGHT_ICON_SIZE)
    }
}

/** Shared power hookup, fresh water and dump station icons for Overnight rows and cards. */
@Composable
internal fun OvernightUtilityIcons(
    summary: OvernightRowSummary,
    iconSize: TextUnit,
) {
    if (summary.hasPower) {
        TextIcon(
            AppIcons.Bolt,
            contentDescription = "Power hookup",
            size = iconSize,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (summary.hasWater) {
        TextIcon(
            AppIcons.WaterDrop,
            contentDescription = "Fresh water",
            size = iconSize,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (summary.hasDump) {
        TextIcon(
            AppIcons.Valve,
            contentDescription = "Dump station",
            size = iconSize,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** "Café · 790 m · Open · Closes 18:00": the facts, then the hours and/or live charger status in green/red. */
@Composable
private fun FactsLine(
    facts: String,
    opening: OpeningLine?,
    chargerStatus: LiveChargerStatus? = null,
    point: GeoPoint? = null,
    now: PlaceClock? = null,
) {
    val hoursColor = if (opening?.open == true) successColor else MaterialTheme.colorScheme.error
    val statusColor = if (chargerStatus?.hasAvailable == true) successColor else MaterialTheme.colorScheme.error
    val nowMillis = now?.now?.toEpochMilliseconds()
    val isOld = chargerStatus != null && nowMillis != null && chargerStatus.isOld(nowMillis)
    val checkTime =
        if (chargerStatus != null && now != null) {
            chargerStatus.rowCheckTimeText(point, nowMillis, now.phoneZone)
        } else {
            null
        }
    val text =
        buildAnnotatedString {
            append(facts)
            if (opening != null) {
                if (facts.isNotEmpty()) append(FACT_SEPARATOR)
                withStyle(SpanStyle(color = hoursColor)) { append(keepFactSeparators(opening.text)) }
            }
            if (chargerStatus != null) {
                if (facts.isNotEmpty() || opening != null) append(FACT_SEPARATOR)
                withStyle(SpanStyle(color = statusColor)) { append(chargerStatus.availabilitySummaryText()) }
                if (isOld) {
                    append(FACT_SEPARATOR)
                    withStyle(SpanStyle(color = MaterialTheme.colorScheme.error)) { append("Old") }
                } else if (checkTime != null) {
                    append(FACT_SEPARATOR)
                    append(checkTime)
                }
            }
        }
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A grey row in a result's shape, while a search runs: TalkBack hears "Loading…" on the first one only. */
@Composable
private fun SkeletonRow(
    spoken: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = RowIconSize + Space.lg)
            .padding(horizontal = Space.lg, vertical = Space.sm)
            .clearAndSetSemantics { if (spoken) contentDescription = LOADING },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(TouchTarget), contentAlignment = Alignment.Center) {
            Box(Modifier.size(RowIconSize).background(MapSurfaces.skeleton, CircleShape))
        }
        Column(Modifier.weight(1f).padding(start = Space.sm), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            SkeletonBar(Modifier.fillMaxWidth(0.5f), height = 16.dp)
            SkeletonBar(Modifier.fillMaxWidth(0.75f))
        }
    }
}

private const val BOOKMARKS_LABEL = "Bookmarks"

private data class GridShortcut(
    val icon: ImageVector,
    val label: String,
    val onClick: () -> Unit,
)

/**
 * The shortcuts search starts from ([SEARCH_GRID], then Overnight, Events, and Bookmarks when
 * [SearchActions.onOpenSaved] is set): four tiles in a row, each its icon in a tonal circle over
 * its word. Where the longest word does not fit a quarter of the width (a large font, a narrow
 * panel), two in a row, and one where it does not fit half: no word is broken. With the page they
 * come in one after the other ([staggeredEnter]). One layout places the tiles, so the row they are
 * in is decided while measuring and the page's first frame composes them once.
 */
@Composable
private fun KindGrid(
    actions: SearchActions,
    modifier: Modifier = Modifier,
) {
    val shortcuts =
        remember(actions.onKind, actions.onOvernight, actions.onEvents, actions.onOpenSaved, actions.onNature) {
            buildList {
                for (kind in SEARCH_GRID) {
                    add(GridShortcut(kind.category.kind.icon, kind.label) { actions.onKind(kind) })
                }
                add(GridShortcut(AppIcons.RvHookup, OVERNIGHT_QUERY, actions.onOvernight))
                add(GridShortcut(PlaceKind.Event.icon, EVENTS_QUERY, actions.onEvents))
                actions.onOpenSaved?.let { openSaved ->
                    add(GridShortcut(AppIcons.BookmarkBorder, BOOKMARKS_LABEL, openSaved))
                }
                add(GridShortcut(AppIcons.Forest, NATURE_LABEL, actions.onNature))
            }
        }
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelMedium
    val density = LocalDensity.current
    val widestWord =
        remember(measurer, style, density, shortcuts) {
            shortcuts.flatMap { it.label.split(' ') }.maxOf { measurer.measure(it, style, maxLines = 1).size.width }
        }
    Layout(
        content = {
            shortcuts.forEachIndexed { index, tile ->
                KindTile(tile.icon, tile.label, Modifier.staggeredEnter(index), tile.onClick)
            }
        },
        modifier = modifier.fillMaxWidth().padding(horizontal = Space.sm),
    ) { tiles, constraints ->
        val gap = Space.xs.roundToPx()
        val columns = gridColumns(constraints.maxWidth, gap, widestWord)
        val tileWidth = (constraints.maxWidth - gap * (columns - 1)) / columns
        val placed = tiles.map { it.measure(Constraints(minWidth = tileWidth, maxWidth = tileWidth)) }
        val rows = placed.chunked(columns)
        val rowHeights = rows.map { row -> row.maxOf { it.height } }
        layout(constraints.maxWidth, rowHeights.sum()) {
            var y = 0
            rows.forEachIndexed { index, row ->
                // Relative: the first tile is at the end where the phone reads from the right.
                row.forEachIndexed { column, tile -> tile.placeRelative(column * (tileWidth + gap), y) }
                y += rowHeights[index]
            }
        }
    }
}

/**
 * How many tiles the grid has in a row: the most of four, two or one whose tiles, [gap] apart in
 * [width], are at least as wide as [widestWord] (all in px).
 */
internal fun gridColumns(
    width: Int,
    gap: Int,
    widestWord: Int,
): Int = listOf(GRID_COLUMNS, GRID_COLUMNS / 2).firstOrNull { columns -> (width - gap * (columns - 1)) / columns >= widestWord } ?: 1

internal const val GRID_COLUMNS = 4
internal const val NATURE_LABEL = "Nature"

@Composable
private fun KindTile(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier
            .clip(MaterialTheme.shapes.medium)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = TouchTarget)
            .padding(vertical = Space.sm),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.size(TouchTarget).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer) }
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center,
            maxLines = 2,
            modifier = Modifier.padding(top = Space.xs),
        )
    }
}

/** The row that opens the user's Bookmarks and Collections when the grid is hidden (route search). */
@Composable
private fun BookmarksRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ListRow(AppIcons.BookmarkBorder, BOOKMARKS_LABEL, modifier.clickable(onClick = onClick), quiet = true) {
        RowLine("Your bookmarks and collections")
    }
}

/** The words of the long-press menu on a recent search, and of its TalkBack action. */
internal const val REMOVE_RECENT = "Remove from recent searches"

/** What TalkBack says a long press on a recent search does: it opens the menu. */
internal const val RECENT_OPTIONS = "Show options"

/**
 * A past search, in a result row's shape with the history icon: a place's kind and distance, then its
 * address; a text alone has one line. A long press opens a menu to remove it ([onRemove], when the
 * history can change). TalkBack lists "Remove from recent searches" among the row's actions, which
 * removes it at once.
 */
@Composable
private fun RecentRow(
    entry: RecentSearch,
    userLocation: GeoPoint?,
    onClick: () -> Unit,
    onRemove: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val place = entry.place
    var menuOpen by remember { mutableStateOf(false) }
    Box(modifier) {
        ListRow(
            icon = AppIcons.History,
            title = place?.title ?: entry.query,
            quiet = true,
            // The row the menu is for stays marked while the menu is open.
            container = if (menuOpen) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
            modifier =
                Modifier
                    .combinedClickable(
                        onClick = onClick,
                        onLongClick = onRemove?.let { { menuOpen = true } },
                        onLongClickLabel = onRemove?.let { RECENT_OPTIONS },
                    ).semantics {
                        if (onRemove != null) {
                            customActions =
                                listOf(
                                    CustomAccessibilityAction(REMOVE_RECENT) {
                                        onRemove()
                                        true
                                    },
                                )
                        }
                    },
        ) {
            if (place != null) {
                factsLine(
                    place.category,
                    distanceText(userLocation, place.point, currentDistanceUnit)?.let(::unbrokenFact),
                ).takeIf { it.isNotEmpty() }
                    ?.let { RowLine(it) }
                (place.address ?: place.locality)?.let { RowLine(it, maxLines = rowAddressMaxLines()) }
            }
        }
        if (onRemove != null) {
            AppDropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                offset = DpOffset(x = TouchTarget + Space.sm, y = 0.dp),
            ) {
                DropdownMenuItem(
                    text = { Text(REMOVE_RECENT) },
                    leadingIcon = { Icon(AppIcons.Close, contentDescription = null) },
                    onClick = {
                        menuOpen = false
                        onRemove()
                    },
                )
            }
        }
    }
}

/**
 * Whether [rows] need the clock: a row with opening hours says open or closed by it, an event's says
 * when it is ([eventTimeText]). The routes tick it once a minute only then.
 */
fun rowsTellTime(rows: List<SearchResult>): Boolean =
    rows.any { it.openingHours != null || it.event != null || it.fuelPrices != null || it.chargerStatus != null }

/**
 * "Museum · 1.2 km": a result's kind and how far it is ([distance], null when the user's place is
 * unknown); for an event, when it is ([eventTime], [eventTimeText]) in place of its kind.
 */
internal fun resultFacts(
    result: SearchResult,
    distance: String?,
    eventTime: String? = null,
): String = factsLine(eventTime ?: result.place.category, distance?.let(::unbrokenFact))

/**
 * "Heimplatz 1, 8001 Zürich", the district and town of an offline place, the coordinates of a named
 * point, or the service an event is listed on ("Meetup").
 */
internal fun resultAddress(result: SearchResult): String? {
    val place = result.place
    return if (place.source == PlaceSource.Coordinates) {
        place.name?.let { place.point?.let { p -> "${p.lat}, ${p.lon}" } }
    } else {
        place.address ?: place.locality ?: result.event?.site
    }
}

/** How far [to] is from [from] ("1.2 km", "0.7 mi"), null when either is unknown. */
fun distanceText(
    from: GeoPoint?,
    to: GeoPoint?,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String? = if (from != null && to != null) formatDistance(distanceMeters(from, to), unit) else null
