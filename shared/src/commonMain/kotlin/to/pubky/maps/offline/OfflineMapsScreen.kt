package to.pubky.maps.offline

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import to.pubky.maps.map.OFFLINE_MODE_SUMMARY
import to.pubky.maps.offline.regions.CatalogState
import to.pubky.maps.offline.regions.RegionActions
import to.pubky.maps.offline.regions.RegionQuestionDialogs
import to.pubky.maps.offline.regions.RegionRowItem
import to.pubky.maps.offline.regions.RegionsUi
import to.pubky.maps.offline.regions.downloadAllOf
import to.pubky.maps.offline.regions.formatRegionSize
import to.pubky.maps.offline.regions.onPhoneRows
import to.pubky.maps.offline.regions.rememberRegionQuestions
import to.pubky.maps.offline.regions.rowOf
import to.pubky.maps.offline.regions.updateAllBytes
import to.pubky.maps.settings.PageIntro
import to.pubky.maps.settings.SectionHeader
import to.pubky.maps.settings.SettingsList
import to.pubky.maps.settings.SwitchRow
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.PageBar
import to.pubky.maps.ui.PageWidth
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.update.formatMegabytes

/**
 * Offline maps: the regions and custom areas on the phone, the list of every region to download
 * (continents, then a page per continent and per country with parts), a search of the regions by
 * name, and "Custom area", which opens the square picker on the map.
 *
 * [regions] is null where region downloads are not available: the page then lists the custom areas
 * only. Tapping a region or an area that is on the phone shows it on the map.
 */
@Composable
fun OfflineMapsScreen(
    state: OfflineMapsState,
    onDownloadArea: () -> Unit,
    onResume: (String) -> Unit,
    onDelete: (String) -> Unit,
    onBack: () -> Unit,
    onPause: (String) -> Unit = {},
    problem: String? = null,
    onShow: (String) -> Unit = {},
    regions: RegionsUi? = null,
    regionActions: RegionActions = RegionActions(),
    /** What the page says in a snackbar: a download that does not fit on the phone. */
    messages: Flow<String> = emptyFlow(),
) {
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val questions = rememberRegionQuestions(regions ?: RegionsUi(), regionActions)
    val tree = regions?.catalog?.tree
    val closeSearch = {
        searching = false
        query = ""
    }
    SystemBack(enabled = searching) { closeSearch() }
    val found = remember(tree, query) { tree?.search(query).orEmpty() }
    RegionsScaffold(
        title = "Offline maps",
        onBack = { if (searching) closeSearch() else onBack() },
        messages = messages,
        search =
            if (tree != null) {
                RegionSearchBar(searching, query, onQueryChange = { query = it }, onOpen = { searching = true })
            } else {
                null
            },
    ) {
        if (regions != null && tree != null && searching) {
            if (query.isNotBlank() && found.isEmpty()) item { PageIntro("No region is called “${query.trim()}”.") }
            items(found, key = { "found:" + it.id }) { region ->
                RegionRowItem(rowOf(region, tree, regions.phone, context = countryOf(tree.ancestors(region.id))), questions, regionActions)
            }
            return@RegionsScaffold
        }
        if (regions != null) {
            item {
                SwitchRow(
                    title = "Offline mode",
                    summary = OFFLINE_MODE_SUMMARY,
                    checked = regions.offlineMode,
                    onCheckedChange = regionActions.onOfflineModeChange,
                )
            }
            item {
                SwitchRow(
                    title = "Download on Wi-Fi only",
                    summary = "On mobile data, a region downloads only when you say so.",
                    checked = regions.wifiOnly,
                    onCheckedChange = regionActions.onWifiOnlyChange,
                )
            }
            if (regions.onRemovable != null) {
                item {
                    SwitchRow(
                        title = "Keep new regions on the SD card",
                        summary = "Regions already on this phone stay where they are.",
                        checked = regions.onRemovable,
                        onCheckedChange = regionActions.onRemovableChange,
                    )
                }
            }
        }
        if (problem != null) {
            item {
                Text(
                    problem,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.sm),
                )
            }
        }
        val rows = regions?.let { onPhoneRows(tree, it.phone) }.orEmpty()
        val areas = (state as? OfflineMapsState.Ready)?.maps.orEmpty()
        val bytes = (regions?.phone?.installedBytes ?: 0) + areas.sumOf { it.bytes }
        item { SectionHeader(if (bytes > 0) "On this phone · ${formatRegionSize(bytes)}" else "On this phone") }
        if (rows.isEmpty() && areas.isEmpty() && state is OfflineMapsState.Ready) {
            item { PageIntro(if (regions != null) "No regions on this phone yet." else "No offline maps yet.") }
        }
        items(rows, key = { "phone:" + it.id }) { row -> RegionRowItem(row, questions, regionActions) }
        updateAllBytes(rows)?.let { update ->
            item {
                TextButton(onClick = { questions.updateAll(update) }, modifier = Modifier.padding(horizontal = Space.xs)) {
                    Text("Update all · ${formatRegionSize(update)}")
                }
            }
        }
        when (state) {
            OfflineMapsState.Loading -> {
                item { PageIntro("Loading the custom areas…") }
            }

            is OfflineMapsState.Failed -> {
                item { PageIntro("The custom areas could not be read: ${state.message}") }
            }

            is OfflineMapsState.Ready -> {
                if (areas.isNotEmpty()) item { SubHeader("Custom areas") }
                areas.forEach { map ->
                    item(key = "area:" + map.id) {
                        OfflineMapRow(
                            map,
                            onShow = { onShow(map.id) }.takeIf { map.bounds != null },
                            onPause = { onPause(map.id) },
                            onResume = { onResume(map.id) },
                            onDelete = { deleting = map.id },
                        )
                    }
                }
            }
        }
        if (regions != null) {
            item { SectionHeader("All regions") }
            if (tree != null) {
                items(tree.roots, key = { "all:" + it.id }) { region ->
                    RegionRowItem(rowOf(region, tree, regions.phone), questions, regionActions)
                }
            } else {
                item { CatalogMissing(regions.catalog, regionActions.onRetryList) }
            }
        }
        item {
            ListItem(
                headlineContent = { Text("Custom area") },
                supportingContent = { Text("Frame a small area on the map (up to 50 MB)") },
                modifier = Modifier.heightIn(min = 72.dp).clickable(onClickLabel = "Open the map", onClick = onDownloadArea),
            )
        }
    }
    RegionQuestionDialogs(questions, regionActions)
    val confirming = (state as? OfflineMapsState.Ready)?.maps?.firstOrNull { it.id == deleting }
    if (confirming != null) {
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete this offline map?") },
            text = { Text("${confirming.name} is deleted from this phone and no longer shows without a connection.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    onDelete(confirming.id)
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
        )
    }
}

/**
 * The page of a continent or of a country with parts ([id]): its parts by name, each a region to
 * download or a heading of its own, and "Download all" in the bar's menu while a region is left.
 */
@Composable
fun RegionPageScreen(
    id: String,
    regions: RegionsUi,
    actions: RegionActions,
    onBack: () -> Unit,
    messages: Flow<String> = emptyFlow(),
) {
    val tree = regions.catalog.tree
    val region = tree?.get(id)
    val questions = rememberRegionQuestions(regions, actions)
    val all = if (tree != null && region != null) downloadAllOf(id, tree, regions.phone) else null
    RegionsScaffold(
        title = region?.name ?: "Regions",
        onBack = onBack,
        messages = messages,
        menu =
            all
                ?.let { (count, bytes) ->
                    listOf(
                        "Download all · ${if (count == 1) "1 region" else "$count regions"} · ${formatRegionSize(bytes)}" to
                            { questions.downloadAll(id, region?.name ?: "This download", bytes) },
                    )
                }.orEmpty(),
    ) {
        if (tree == null || region == null) {
            item { CatalogMissing(regions.catalog, actions.onRetryList) }
        } else {
            items(tree.partsOf(id), key = { it.id }) { part -> RegionRowItem(rowOf(part, tree, regions.phone), questions, actions) }
        }
    }
    RegionQuestionDialogs(questions, actions)
}

/** The country a region is in, from its ancestors (the nearest first): the one below the continent, else the continent. */
internal fun countryOf(ancestors: List<String>): String? = ancestors.dropLast(1).lastOrNull() ?: ancestors.firstOrNull()

/** The search of the regions in a page's bar: closed it is an icon, open it is the field in the title's place. */
internal class RegionSearchBar(
    val open: Boolean,
    val query: String,
    val onQueryChange: (String) -> Unit,
    val onOpen: () -> Unit,
)

/**
 * A page of regions: the settings pages' bar and centred list, with the search of the regions and a
 * menu in the bar, and a snackbar for [messages].
 */
@Composable
private fun RegionsScaffold(
    title: String,
    onBack: () -> Unit,
    messages: Flow<String>,
    search: RegionSearchBar? = null,
    menu: List<Pair<String, () -> Unit>> = emptyList(),
    content: LazyListScope.() -> Unit,
) {
    val snackbars = remember { SnackbarHostState() }
    LaunchedEffect(messages) { messages.collect { snackbars.showSnackbar(it) } }
    var menuOpen by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            PageBar(
                maxWidth = PageWidth,
                title = {
                    if (search != null && search.open) {
                        SearchField(search.query, search.onQueryChange)
                    } else {
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(AppIcons.ArrowBack, contentDescription = if (search?.open == true) "Close search" else "Back")
                    }
                },
                actions = {
                    if (search != null && !search.open) {
                        IconButton(onClick = search.onOpen) { Icon(AppIcons.Search, contentDescription = "Search regions") }
                    }
                    if (menu.isNotEmpty()) {
                        Box {
                            IconButton(onClick = { menuOpen = true }) { Icon(AppIcons.MoreVert, contentDescription = "More") }
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                for ((label, action) in menu) {
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        onClick = {
                                            menuOpen = false
                                            action()
                                        },
                                    )
                                }
                            }
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbars) },
    ) { padding -> SettingsList(padding, rememberLazyListState(), content) }
}

@Composable
private fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    val style = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface)
    Box(Modifier.fillMaxWidth().semantics { contentDescription = "Search regions by name" }) {
        if (query.isEmpty()) Text("Search regions", style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            textStyle = style,
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
        )
    }
}

/** A title inside "On this phone": the custom areas under the regions. */
@Composable
private fun SubHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = Space.lg, end = Space.lg, top = Space.lg, bottom = Space.xs).semantics { heading() },
    )
}

/** In the list's place while the phone has none: that it loads, or why it did not come, with a way to ask again. */
@Composable
private fun CatalogMissing(
    catalog: CatalogState,
    onRetry: () -> Unit,
) {
    Column {
        when {
            !catalog.loaded || catalog.refreshing -> {
                PageIntro("Loading the list of regions…")
            }

            else -> {
                PageIntro(catalog.problem ?: "The list of regions is not on this phone yet.")
                TextButton(onClick = onRetry, modifier = Modifier.padding(horizontal = Space.xs)) { Text("Try again") }
            }
        }
    }
}

@Composable
private fun OfflineMapRow(
    map: OfflineMap,
    /** Null when the map's area is not known (MapLibre lost it): the row then takes no tap. */
    onShow: (() -> Unit)?,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onDelete: () -> Unit,
) {
    val status = map.status
    ListItem(
        // The row's own buttons (Pause, Resume, Delete) keep their taps.
        modifier = if (onShow != null) Modifier.clickable(onClickLabel = "Show on map", onClick = onShow) else Modifier,
        headlineContent = { Text(map.name) },
        supportingContent = {
            Column {
                Text(statusText(map))
                // A paused download keeps its bar where it stopped, as Google Play's and the system's
                // download lists do: pausing does not make the row jump, and the bar shows how far it got.
                // Not a paused update: MapLibre may count its pack complete (its text names no percent).
                val percent =
                    when {
                        status is OfflineMapStatus.Downloading -> status.percent
                        status is OfflineMapStatus.Paused && !status.update -> status.percent
                        else -> null
                    }
                if (percent != null) {
                    LinearProgressIndicator(
                        progress = { percent / 100f },
                        modifier = Modifier.fillMaxWidth().padding(top = Space.sm),
                    )
                }
                // Moved left by the button's own padding, as the route card's buttons under its status, so
                // the label starts where the text above it starts. (Without padding a label narrower than
                // the button's minimum width is centred in it: "Pause" would start 8 dp right of the text.)
                val underText = Modifier.offset(x = (-12).dp)
                if (status is OfflineMapStatus.Downloading) {
                    TextButton(onClick = onPause, modifier = underText) { Text("Pause") }
                }
                if (status is OfflineMapStatus.Paused) {
                    TextButton(onClick = onResume, modifier = underText) { Text("Resume") }
                }
            }
        },
        trailingContent = {
            IconButton(onClick = onDelete) {
                Icon(AppIcons.Delete, contentDescription = "Delete ${map.name}")
            }
        },
    )
}

internal fun statusText(map: OfflineMap): String {
    // A size never breaks between its number and its unit.
    val size = formatMegabytes(map.bytes).replace(' ', '\u00A0')
    return when (val status = map.status) {
        OfflineMapStatus.Ready -> {
            "Ready · $size"
        }

        is OfflineMapStatus.Downloading -> {
            "${if (status.update) "Updating" else "Downloading"} · ${status.percent}% · $size" +
                (status.retrying?.let { "\nTrying again: $it" } ?: "")
        }

        // A paused or stopped download names what it takes on the phone, as Google Maps' and OsmAnd's
        // lists do: it takes room too, and deleting it is what frees it. A pause changes only the first
        // word of the download's line. A paused update names none: MapLibre counts only the new
        // release's tiles fetched so far, while the old release's are still on the phone.
        is OfflineMapStatus.Paused -> {
            if (status.update) {
                "Update paused. Until it finishes, parts of this map may not show without a connection."
            } else {
                "Paused · ${status.percent}% · $size"
            }
        }

        OfflineMapStatus.TooLarge -> {
            "Stopped · $size\nThis area has more map data than one download may take. Delete it and download a smaller area."
        }
    }
}

/**
 * The Settings row of offline maps: how many regions ([regions], null where there are none to
 * download) and custom areas are on the phone.
 */
internal fun offlineMapsSummary(
    state: OfflineMapsState,
    regions: Int? = null,
): String {
    val areas = (state as? OfflineMapsState.Ready)?.maps?.size ?: 0
    val parts =
        listOfNotNull(
            regions?.takeIf { it > 0 }?.let { if (it == 1) "1 region" else "$it regions" },
            areas.takeIf { it > 0 }?.let { if (it == 1) "1 area" else "$it areas" },
        )
    return when {
        parts.isNotEmpty() -> parts.joinToString(" and ") + " on this phone."
        regions != null -> "Download regions to see the map without a connection."
        else -> "Download areas to see the map without a connection."
    }
}
