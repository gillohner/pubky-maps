package to.pubky.maps.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.filterNotNull
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.OpeningLine
import to.pubky.maps.place.OpeningSchedule
import to.pubky.maps.place.OpeningText
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.openingLine
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.pillShape
import to.pubky.maps.ui.rememberSafeLinkOpener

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
    /** Opens the user's bookmarks and collections; null where there are none. */
    val onOpenSaved: (() -> Unit)? = null,
    /** Removes one recent search (a long press on it); null where the history cannot be changed. */
    val onRemoveRecent: ((RecentSearch) -> Unit)? = null,
)

/**
 * The search bar: a magnifier and "Search" on the map, with [endActions] at its end (the offline
 * icon and Settings); while searching, a back arrow and a clear button take the place of the
 * magnifier and of those. Focus follows the mode: typing raises the keyboard, anything else lowers
 * it. [hint] is what the empty bar says and TalkBack calls the field ("Choose start" for the route
 * card's start).
 */
@Composable
fun SearchBar(
    state: SearchState,
    actions: SearchActions,
    modifier: Modifier = Modifier,
    elevated: Boolean = true,
    hint: String = SEARCH_HINT,
    endActions: (@Composable RowScope.() -> Unit)? = null,
) {
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val editing = state.mode == SearchMode.Editing
    // The field keeps its own text and selection, so typing never waits for the controller's state
    // (a late value would reset the keyboard's composition); it starts again from the controller's
    // text only when the controller set the text itself (a recent search picked, the bar cleared).
    var field by remember(state.textSetBySearch) { mutableStateOf(TextFieldValue(state.query, TextRange(state.query.length))) }
    LaunchedEffect(editing) {
        if (editing) focusRequester.requestFocus() else focusManager.clearFocus()
    }
    Surface(
        modifier = modifier.heightIn(min = SearchBarHeight).fillMaxWidth(),
        shape = pillShape(SearchBarHeight),
        color = if (elevated) MapSurfaces.control else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = if (elevated) MapSurfaces.edge else null,
        shadowElevation = if (elevated) Elevation.raised else Elevation.none,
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
            Box(Modifier.weight(1f).padding(start = if (state.mode == SearchMode.Idle) Space.xs else 0.dp)) {
                if (field.text.isEmpty()) {
                    Text(
                        hint,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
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
 * The list under the bar: recent searches while the text is short, else the results with a line on
 * what is missing. [userLocation] gives each result its distance. [onFirstRowEnd], when given, hears
 * how far (in pixels, from the list's top) the first result reaches, with the lines above it, each
 * time it is laid out with the list at its top (the first row of any kind while there is no result).
 * [listState] is the list's scroll position, for a container that moves it. [now] says whether a
 * result with kept opening hours is open, at the result's own local time; without it rows show no hours.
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
        if (state.searching) {
            item(key = "progress") { LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.xs)) }
        }
        // Over the status line, so the chips stay where they are when a line comes or goes.
        if (shownRecents == null && state.offersScope) item(key = "scope") { ScopeChips(state.listedScope, actions.onScopeChange) }
        statusLine(state)?.let { line -> item(key = STATUS_KEY) { StatusLine(line, offline = state.offline) } }
        if (shownRecents != null) {
            val openSaved = actions.onOpenSaved
            if (openSaved != null && state.query.isBlank()) {
                item(key = "saved") {
                    ListItem(
                        headlineContent = { Text("Bookmarks") },
                        supportingContent = { Text("Your bookmarks and collections") },
                        leadingContent = {
                            Icon(
                                AppIcons.BookmarkBorder,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        modifier = Modifier.clickable(onClick = openSaved),
                    )
                }
            }
            if (shownRecents.isNotEmpty() && state.query.isBlank()) {
                item(key = "recent-title") { ListTitle("Recent searches") }
            }
            items(shownRecents, key = { "recent:${it.key}" }) { entry ->
                RecentRow(
                    entry = entry,
                    userLocation = userLocation,
                    onClick = { actions.onSelectRecent(entry) },
                    onRemove = actions.onRemoveRecent?.let { remove -> { remove(entry) } },
                )
            }
        } else {
            for (group in resultGroups(state.listed, state.listedScope)) {
                group.title?.let { title -> item(key = "group:$title") { ListTitle(title) } }
                items(group.results, key = ::resultKey) { result ->
                    ResultRow(result, userLocation, now, selected = result == state.selected) { actions.onSelect(result) }
                }
            }
            // The list may cover the map and its credits: the results' sources are named under them.
            if (state.listed.isNotEmpty() && credits.isNotEmpty()) item(key = "credits") { CreditsLine(credits) }
        }
    }
}

internal fun resultKey(result: SearchResult): String = "result:${result.place.uri}"

/**
 * The key of the row the phone sheet's lowest height shows whole: the first result row drawn (the
 * first of [resultGroups], which puts those in this area over the [SearchState.listed] elsewhere);
 * with no result under the chips, the line saying so. Null for the list's first row (recent searches).
 */
internal fun firstRowKey(
    state: SearchState,
    recentsShown: Boolean,
): String? =
    when {
        recentsShown -> null
        state.listed.isNotEmpty() -> resultKey(resultGroups(state.listed, state.listedScope).first().results.first())
        state.offersScope && statusLine(state) != null -> STATUS_KEY
        else -> null
    }

private const val STATUS_KEY = "status"

/** A titled part of the results; [title] is null for a list that is not split. */
internal data class ResultGroup(
    val title: String?,
    val results: List<SearchResult>,
)

/**
 * The results as the list shows them: "In this area" (inside the map in view), then "Elsewhere",
 * once some are elsewhere. A list wholly in view, or searched without a known view, has no titles:
 * a title over every row would say nothing; nor has one the user asked for [SearchScope.Everywhere],
 * which is one list in score order.
 */
internal fun resultGroups(
    results: List<SearchResult>,
    scope: SearchScope = SearchScope.AreaFirst,
): List<ResultGroup> {
    if (scope == SearchScope.Everywhere || results.none { it.inView == false }) return listOf(ResultGroup(null, results))
    val (inside, outside) = results.partition { it.inView == true }
    return listOfNotNull(
        ResultGroup(IN_THIS_AREA, inside).takeIf { inside.isNotEmpty() },
        ResultGroup(ELSEWHERE, outside),
    )
}

internal const val IN_THIS_AREA = "In this area"
internal const val ELSEWHERE = "Elsewhere"

/** The chips' words. */
internal const val THIS_AREA = "This area"
internal const val EVERYWHERE = "Everywhere"

/**
 * The chips over the results, as Google Maps puts its filter chips over its list: "This area" lists
 * only the places in the map in view, "Everywhere" the best matches wherever they are; neither picked
 * (as at first, and after the picked one is tapped again), the places in view come first and some
 * elsewhere follow. They wrap rather than scroll at a large font, so neither is cut.
 */
@Composable
private fun ScopeChips(
    scope: SearchScope,
    onScopeChange: (SearchScope) -> Unit,
) {
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = Space.lg),
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        for ((chip, label) in listOf(SearchScope.ThisArea to THIS_AREA, SearchScope.Everywhere to EVERYWHERE)) {
            val picked = scope == chip
            FilterChip(
                selected = picked,
                onClick = { onScopeChange(if (picked) SearchScope.AreaFirst else chip) },
                label = { Text(label) },
                leadingIcon = if (picked) ({ LabelIcon(AppIcons.Check) }) else null,
            )
        }
    }
}

/** A heading in the list: "Recent searches", "In this area", "Elsewhere". */
@Composable
private fun ListTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = Space.lg, top = Space.md, bottom = Space.xs).semantics { heading() },
    )
}

/**
 * Where the row with [key] (else the list's first row) ends, from the list's top, or null while the
 * list is scrolled away from its top. While that row is not laid out yet (the rows above it fill a
 * low sheet), a pixel past the last row laid out: a sheet grown to that lays out the next row, and so
 * reaches the one with [key].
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
    return if (row == null) end + 1 else end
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
    if (state.listed.isNotEmpty() || state.photon != SourceState.Idle || state.pinakes != SourceState.Idle) return null
    if (text.isEmpty()) return recents
    if (text.length >= SearchController.MIN_QUERY_LENGTH) return null
    val prefix = normalizeForMatch(text)
    return recents.filter { r ->
        normalizeForMatch(r.query).startsWith(prefix) || r.place?.let { normalizeForMatch(it.title).startsWith(prefix) } == true
    }
}

/** One line on what the list lacks: offline, one source missing, nothing found, or Search to press. */
internal fun statusLine(state: SearchState): String? {
    if (state.waitsForSearch) {
        return "Press Search to look up “${state.query.trim()}”. It may be coordinates or a plus code, so it is not searched as you type."
    }
    townNotFound(state)?.let { return it }
    return when {
        state.offline && state.offlineMaps == SourceState.Answered -> {
            if (state.listed.isEmpty() && state.resultsAreCurrent) {
                if (state.listedScope == SearchScope.ThisArea && state.resultsViewKnown) {
                    "Search is offline, and nothing in this area of your offline maps matches “${state.query.trim()}”."
                } else {
                    "Search is offline, and nothing in your offline maps matches “${state.query.trim()}”."
                }
            } else {
                "Search is offline: these places are from your offline maps. Street addresses need a connection."
            }
        }

        state.offline -> {
            "Search is offline: neither Photon nor Pinakes is answering. Check your connection or the server lists in Settings."
        }

        state.photon == SourceState.Unreachable && state.offlineMaps == SourceState.Answered -> {
            "Photon is not answering: places and streets come from your offline maps, street addresses are missing."
        }

        state.photon == SourceState.Unreachable -> {
            "Addresses and streets are missing: Photon is not answering."
        }

        state.pinakes == SourceState.Unreachable -> {
            "Places from Pubky are missing: Pinakes is not answering."
        }

        !state.searching &&
            state.resultsAreCurrent &&
            state.listed.isEmpty() &&
            (state.photon == SourceState.Answered || state.pinakes == SourceState.Answered) -> {
            // A category's places in view are on the map, from its tiles (CategoryPins), list or not.
            if (state.categoryOnMap != null) {
                "Nothing to list for “${state.query.trim()}”: the map marks any in view."
            } else if (state.listedScope == SearchScope.ThisArea && state.resultsViewKnown) {
                "Nothing in this area matches “${state.query.trim()}”"
            } else {
                "No results for “${state.query.trim()}”"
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
        state.offlineMaps == SourceState.Answered -> "“${near.town}” is not in your offline maps, and Photon is not answering. $alone"
        else -> "The town “${near.town}” cannot be looked up: Photon is not answering. $alone"
    }
}

@Composable
private fun StatusLine(
    text: String,
    offline: Boolean,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.md),
    ) {
        if (offline) Icon(AppIcons.CloudOff, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * A search result: its name, then its kind and address, then whether it is open now when an offline
 * area keeps its opening hours ("Open · Closes 18:00" in green, as Google Maps' result rows have it;
 * the hours the place page shows, from the same element). At normal size a usual name and address
 * take one line each. They may wrap (name to 2 lines, kind and address to 3) so that at Android's
 * largest font a row still names the place and its town in full, as Google Maps' and OsmAnd's result
 * rows grow: the kind fills the first line and the address needs two more at 200 % beside the
 * distance. The caps keep one long name or address from filling the list.
 */
@Composable
private fun ResultRow(
    result: SearchResult,
    userLocation: GeoPoint?,
    now: PlaceClock?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val place = result.place
    val detail = resultDetail(result).takeIf { it.isNotEmpty() }
    val schedule = remember(result.openingHours) { result.openingHours?.let(OpeningSchedule::parse) }
    val opening =
        remember(schedule, now, place.point) {
            schedule?.let { s -> now?.at(place.point)?.let { local -> openingLine(s.status(local), local) } }
        }
    ListItem(
        headlineContent = { Text(place.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent =
            if (detail != null || opening != null) {
                {
                    Column {
                        detail?.let { Text(it, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                        opening?.let { OpeningText(it) }
                    }
                }
            } else {
                null
            },
        leadingContent = { Icon(result.kind.icon, contentDescription = null) },
        trailingContent = {
            Column(horizontalAlignment = Alignment.End) {
                distanceText(userLocation, place.point)?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
                if (result.onPubky) {
                    Text("On Pubky", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        },
        colors =
            ListItemDefaults.colors(
                containerColor = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
            ),
        modifier = Modifier.clickable(onClick = onClick),
    )
}

/** The words of the long-press menu on a recent search, and of its TalkBack action. */
internal const val REMOVE_RECENT = "Remove from recent searches"

/** What TalkBack says a long press on a recent search does: it opens the menu. */
internal const val RECENT_OPTIONS = "Show options"

/**
 * A past search. A long press opens a menu to remove it ([onRemove], when the history can change): the
 * row keeps the distance as its only trailing item, as quiet as Google Maps' and CoMaps' history rows.
 * Its name and its kind and address wrap as a result row's do (name to 2 lines, kind and address to 3):
 * at normal size a usual name and address take one line each, and at Android's largest font the row
 * still names the place and its town, so two recent places of the same name stay apart.
 * TalkBack lists "Remove from recent searches" among the row's actions, which removes it at once.
 */
@Composable
private fun RecentRow(
    entry: RecentSearch,
    userLocation: GeoPoint?,
    onClick: () -> Unit,
    onRemove: (() -> Unit)?,
) {
    val place = entry.place
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        ListItem(
            headlineContent = { Text(place?.title ?: entry.query, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            supportingContent =
                place?.let { p ->
                    listOfNotNull(p.category, p.address ?: p.locality).joinToString(" · ").takeIf { it.isNotEmpty() }?.let { detail ->
                        { Text(detail, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                    }
                },
            leadingContent = { Icon(AppIcons.History, contentDescription = null) },
            trailingContent =
                distanceText(userLocation, place?.point)?.let { d -> { Text(d, style = MaterialTheme.typography.labelMedium) } },
            // The row the menu is for stays marked while the menu is open.
            colors =
                ListItemDefaults.colors(
                    containerColor = if (menuOpen) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                ),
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
        )
        if (onRemove != null) {
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                offset = DpOffset(x = 56.dp, y = 0.dp),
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

/** "Museum · Heimplatz 1, 8001 Zürich" (or the coordinates of a typed point). */
internal fun resultDetail(result: SearchResult): String {
    val place = result.place
    val second =
        if (place.source == PlaceSource.Coordinates) {
            place.name?.let { place.point?.let { p -> "${p.lat}, ${p.lon}" } }
        } else {
            place.address ?: place.locality
        }
    return listOfNotNull(place.category, second).joinToString(" · ")
}

/** How far [to] is from [from] ("1.2 km"), null when either is unknown. */
fun distanceText(
    from: GeoPoint?,
    to: GeoPoint?,
): String? = if (from != null && to != null) formatDistance(distanceMeters(from, to)) else null

/** A panel's divider under the bar, as in the full-screen search page. */
@Composable
internal fun SearchDivider() = HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

/**
 * "Search this area" over the map, once the user has moved it with results open
 * ([SearchState.canSearchThisArea]): a pill under the search bar, as Google Maps shows its own,
 * in the primary colour so it reads as the one action on the map. 40 dp tall, its touch target the
 * 48 dp Material asks for.
 */
@Composable
fun SearchThisAreaButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        // TalkBack says "Search this area, button": a clickable Surface names no role of its own.
        modifier = modifier.semantics { role = Role.Button },
        shape = pillShape(SearchThisAreaHeight),
        color = MapSurfaces.control,
        contentColor = MaterialTheme.colorScheme.primary,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        Row(
            Modifier.heightIn(min = SearchThisAreaHeight).padding(start = Space.md, end = Space.lg),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LabelIcon(AppIcons.Search)
            Spacer(Modifier.width(Space.sm))
            Text(SEARCH_THIS_AREA, style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** The words of [SearchThisAreaButton], as Google Maps says it. */
internal const val SEARCH_THIS_AREA = "Search this area"

private val SearchThisAreaHeight = 40.dp
