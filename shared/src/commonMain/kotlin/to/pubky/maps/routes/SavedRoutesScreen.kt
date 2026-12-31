package to.pubky.maps.routes

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import to.pubky.maps.tracks.ShareGpxDialog
import to.pubky.maps.tracks.canTrimGpxEnds
import to.pubky.maps.ui.AppDropdownMenu
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.PageBar
import to.pubky.maps.ui.PageBarTitle
import to.pubky.maps.ui.PageColumnBox
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.PageWidth
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.currentDistanceUnit
import to.pubky.maps.you.KeptAndPendingRow

private val MINI_MAP_LIST_SIZE = 64.dp
private val NARROW_STACK_WIDTH = 340.dp
private const val NAME_COUNTER_AT = 80
private const val LARGE_FONT_SCALE = 1.3f

/** Empty hint shown on Routes and under Routes on You when no routes are kept on this phone. */
const val SAVED_ROUTES_EMPTY_HINT = "Routes and GPX tracks kept on this phone show here. Tap Keep on a route or track."

/** Full list of routes and GPX tracks saved on this phone: open on the map, rename, share GPX, or delete. */
@Composable
fun SavedRoutesScreen(
    routes: List<SavedRoute>,
    onBack: () -> Unit,
    onOpen: (id: String) -> Unit,
    onRename: (id: String, name: String) -> Unit,
    onShare: ((id: String, trimEnds: Boolean) -> Unit)? = null,
    onDelete: (id: String) -> Unit,
    messages: Flow<SavedRouteMessage> = emptyFlow(),
    showStorageBadges: Boolean = false,
    privateRoutesHidden: Boolean = false,
) {
    val snackbars = remember { SnackbarHostState() }
    var renamingId by rememberSaveable { mutableStateOf<String?>(null) }
    var sharingId by rememberSaveable { mutableStateOf<String?>(null) }
    val renamingRoute = renamingId?.let { id -> routes.firstOrNull { it.id == id } }
    val sharingRoute = sharingId?.let { id -> routes.firstOrNull { it.id == id } }

    LaunchedEffect(messages) {
        messages.collectLatest { message ->
            snackbars.currentSnackbarData?.dismiss()
            snackbars.showSavedRouteMessage(message)
        }
    }

    if (renamingRoute != null) {
        RenameSavedRoutePage(
            initialName = renamingRoute.name,
            onSave = { newName ->
                onRename(renamingRoute.id, newName)
                renamingId = null
            },
            onClose = { renamingId = null },
        )
        return
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbars) },
        topBar = {
            PageBar(
                maxWidth = PageWidth,
                title = { PageBarTitle("Routes", modifier = Modifier.semantics { heading() }) },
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
                if (routes.isEmpty()) {
                    item(key = "empty") {
                        PageIntro(if (privateRoutesHidden) HIDDEN_PRIVATE_ROUTES_LINE else SAVED_ROUTES_EMPTY_HINT)
                    }
                } else {
                    items(routes, key = { it.id }) { route ->
                        SavedRouteRow(
                            route = route,
                            showStorageBadges = showStorageBadges,
                            onOpen = { onOpen(route.id) },
                            onRename = { renamingId = route.id },
                            onShare = onShare?.let { { sharingId = route.id } },
                            onDelete = { onDelete(route.id) },
                        )
                    }
                    if (privateRoutesHidden) {
                        item(key = "hidden-private-routes") { PageIntro(HIDDEN_PRIVATE_ROUTES_LINE) }
                    }
                }
            }
        }
    }
    if (sharingRoute != null && onShare != null) {
        val canTrim = sharingRoute.canTrimEnds ?: canTrimGpxEnds(sharingRoute.previewLines)
        ShareGpxDialog(
            defaultTrimEnds = canTrim,
            canTrimEnds = canTrim,
            onConfirm = { trimEnds ->
                val id = sharingRoute.id
                sharingId = null
                onShare(id, trimEnds)
            },
            onDismiss = { sharingId = null },
        )
    }
}

@Composable
private fun SavedRouteRow(
    route: SavedRoute,
    showStorageBadges: Boolean,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onShare: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    val unit = currentDistanceUnit
    val facts = savedRouteFactsText(route, unit)
    val spokenFacts = savedRouteFactsText(route, unit, spoken = true)
    val largeFont = LocalDensity.current.fontScale >= LARGE_FONT_SCALE
    var menuOpen by remember { mutableStateOf(false) }
    val rowModifier =
        Modifier
            .clickable(onClickLabel = "Open route", onClick = onOpen)
            .semantics {
                customActions =
                    buildList {
                        add(
                            CustomAccessibilityAction("Rename") {
                                onRename()
                                true
                            },
                        )
                        if (onShare != null) {
                            add(
                                CustomAccessibilityAction("Share as GPX file") {
                                    onShare()
                                    true
                                },
                            )
                        }
                        add(
                            CustomAccessibilityAction("Delete") {
                                onDelete()
                                true
                            },
                        )
                    }
            }
    val headline: @Composable () -> Unit = {
        Text(
            route.name,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = if (largeFont) Int.MAX_VALUE else 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
    val supporting: @Composable () -> Unit = {
        Column {
            Text(
                facts,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (largeFont) Int.MAX_VALUE else 3,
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
    }
    val miniMap: @Composable () -> Unit = {
        RouteMiniMap(
            previewLines = route.previewLines,
            previewWaypoints = route.previewWaypoints,
            kind = route.kind,
            modifier = Modifier.size(MINI_MAP_LIST_SIZE),
        )
    }
    val moreMenu: @Composable () -> Unit = {
        Box {
            IconButton(onClick = { menuOpen = true }) {
                Icon(AppIcons.MoreVert, contentDescription = "More actions for ${route.name}")
            }
            AppDropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                DropdownMenuItem(
                    text = { Text("Rename") },
                    onClick = {
                        menuOpen = false
                        onRename()
                    },
                )
                if (onShare != null) {
                    DropdownMenuItem(
                        text = { Text("Share as GPX file") },
                        onClick = {
                            menuOpen = false
                            onShare()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text("Delete") },
                    onClick = {
                        menuOpen = false
                        onDelete()
                    },
                )
            }
        }
    }

    BoxWithConstraints {
        if (largeFont && maxWidth < NARROW_STACK_WIDTH) {
            Column(
                rowModifier
                    .fillMaxWidth()
                    .padding(horizontal = Space.lg, vertical = Space.sm),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    miniMap()
                    Spacer(Modifier.weight(1f))
                    moreMenu()
                }
                Spacer(Modifier.height(Space.sm))
                headline()
                CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
                    ProvideTextStyle(MaterialTheme.typography.bodyMedium) {
                        supporting()
                    }
                }
            }
        } else {
            ListItem(
                headlineContent = headline,
                supportingContent = supporting,
                leadingContent = miniMap,
                trailingContent = moreMenu,
                modifier = rowModifier,
            )
        }
    }
}

/** Full-screen / centred-column editor for renaming a saved route within [MAX_SAVED_ROUTE_NAME] characters. */
@Composable
fun RenameSavedRoutePage(
    initialName: String,
    onSave: (String) -> Unit,
    onClose: () -> Unit,
) {
    var text by rememberSaveable(initialName) { mutableStateOf(initialName) }
    val normalized = normalizeSavedRouteName(text)
    val tooLong = text.trim().length > MAX_SAVED_ROUTE_NAME
    val valid = normalized.isNotEmpty() && !tooLong

    SystemBack { onClose() }
    Scaffold(
        topBar = {
            PageBar(
                maxWidth = PageWidth,
                title = { PageBarTitle("Rename route", modifier = Modifier.semantics { heading() }) },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(AppIcons.Close, contentDescription = "Close")
                    }
                },
                actions = {
                    Button(
                        onClick = { onSave(normalized) },
                        enabled = valid,
                        modifier = Modifier.padding(end = Space.md),
                    ) {
                        Text("Done")
                    }
                },
            )
        },
    ) { barsPadding ->
        Box(
            Modifier.fillMaxSize().padding(barsPadding).imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                Modifier
                    .widthIn(max = PageWidth)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = Space.lg, vertical = Space.md),
            ) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text("Name") },
                    singleLine = true,
                    isError = tooLong,
                    trailingIcon =
                        if (text.isNotEmpty()) {
                            {
                                IconButton(onClick = { text = "" }) {
                                    Icon(AppIcons.Cancel, contentDescription = "Clear name")
                                }
                            }
                        } else {
                            null
                        },
                    supportingText =
                        if (text.trim().length >= NAME_COUNTER_AT) {
                            {
                                Text(
                                    "${text.trim().length} / $MAX_SAVED_ROUTE_NAME",
                                    color = if (tooLong) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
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

/**
 * Shows [message] (with Undo when it has one) and runs its Undo when tapped.
 */
suspend fun SnackbarHostState.showSavedRouteMessage(message: SavedRouteMessage) {
    val result =
        showSnackbar(
            message = message.text,
            actionLabel = message.undo?.let { "Undo" },
            duration = SnackbarDuration.Short,
        )
    if (result == SnackbarResult.ActionPerformed) message.undo?.invoke()
}
