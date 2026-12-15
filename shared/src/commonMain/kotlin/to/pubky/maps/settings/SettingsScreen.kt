package to.pubky.maps.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import to.pubky.maps.AppInfo
import to.pubky.maps.account.AccountSettingsRow
import to.pubky.maps.account.AccountState
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.OpenInApp
import to.pubky.maps.config.Service
import to.pubky.maps.config.SynonymHosts
import to.pubky.maps.config.ThemeChoice
import to.pubky.maps.map.MapDataPanel
import to.pubky.maps.map.MapDataUi
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.ListRow
import to.pubky.maps.ui.RadioRow
import to.pubky.maps.ui.RowEnd
import to.pubky.maps.ui.SectionHeader
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.rememberSafeLinkOpener
import to.pubky.maps.update.UpdateDialog
import to.pubky.maps.update.UpdateReadyCard
import to.pubky.maps.update.UpdateSettingsRows
import to.pubky.maps.update.UpdatesUiState
import to.pubky.maps.update.readyToInstall

private const val SOURCE_URL = "https://github.com/gillohner/pubky-maps"
private const val LICENCE_URL = "$SOURCE_URL/blob/main/LICENSE"

/**
 * Settings: five groups. Account (the [account] where there is one); Map (Theme, Zoom buttons, the
 * offline maps where there are ([offlineMaps], their line, not null), Open in other apps and Map
 * data, which opens the map's own Map data sheet); Privacy (What is stored online, "Clear search
 * history" where search keeps one ([recentSearchCount] not null) and the notes to OpenStreetMap
 * waiting on the phone while some do ([notesWaiting], their line, not null)); Servers (Server lists,
 * Experimental); About, with the update rows in builds that update themselves ([updates] not null).
 * An update ready to install also shows as a card above every group, with Install
 * ([onInstallUpdate]). Every row is a [ListRow]: its end says whether a tap opens a page, a link,
 * flips a switch or (nothing) opens a dialog or only informs.
 */
@Composable
fun SettingsScreen(
    appInfo: AppInfo,
    settings: AppSettings,
    onOpenServers: () -> Unit,
    onOpenStoredOnline: () -> Unit,
    onOpenOpenIn: () -> Unit,
    onThemeChange: (ThemeChoice) -> Unit,
    onOpenLicences: () -> Unit,
    onBack: () -> Unit,
    updates: UpdatesUiState? = null,
    onCheckForUpdates: () -> Unit = {},
    onAutoCheckUpdatesChange: (Boolean) -> Unit = {},
    onInstallUpdate: () -> Unit = {},
    account: AccountState? = null,
    onOpenAccount: () -> Unit = {},
    recentSearchCount: Int? = null,
    onClearRecentSearches: () -> Unit = {},
    offlineMaps: String? = null,
    onOpenOfflineMaps: () -> Unit = {},
    notesWaiting: String? = null,
    onOpenNotesWaiting: () -> Unit = {},
    onOpenExperimental: () -> Unit = {},
    onZoomButtonsChange: (Boolean) -> Unit = {},
) {
    val openLink = rememberSafeLinkOpener()
    var confirmClear by remember { mutableStateOf(false) }
    var choosingTheme by rememberSaveable { mutableStateOf(false) }
    var showingMapData by rememberSaveable { mutableStateOf(false) }
    val withSynonym = Service.listed.count { service -> settings.servers[service].any { SynonymHosts.isSynonymServer(it.url) } }
    val appsOn = OpenInApp.entries.count { settings.isOpenInEnabled(it) }
    // Back closes the sheet first, as on the map.
    SystemBack(enabled = showingMapData) { showingMapData = false }
    Box(Modifier.fillMaxSize()) {
        // Under the sheet the page is out of TalkBack's reach, as the map is under its sheets.
        val under = if (showingMapData) Modifier.clearAndSetSemantics { } else Modifier
        Box(under) {
            SettingsPage(title = "Settings", onBack = onBack) {
                // First, as Android's own Settings shows a waiting system update: one tap installs it.
                updates?.readyToInstall?.let { update ->
                    item {
                        UpdateReadyCard(
                            update = update,
                            installedVersionName = appInfo.versionName,
                            downloading = updates.dialog is UpdateDialog.Downloading,
                            onInstall = onInstallUpdate,
                            modifier = Modifier.padding(start = Space.lg, end = Space.lg, top = Space.sm),
                        )
                    }
                }
                if (account != null) {
                    item { SectionHeader("Account") }
                    item { AccountSettingsRow(state = account, onOpen = onOpenAccount) }
                }
                item { SectionHeader("Map") }
                item {
                    // A dialog, not a page: the row ends in nothing and its line says the choice, as Android's own Settings does.
                    ListRow(
                        title = "Theme",
                        summary = settings.theme.title,
                        end = RowEnd.None,
                        icon = AppIcons.Palette,
                        onClick = { choosingTheme = true },
                        onClickLabel = "Change",
                    )
                }
                item {
                    SwitchRow(
                        title = "Zoom buttons",
                        summary = ZOOM_BUTTONS_SUMMARY,
                        checked = settings.zoomButtons,
                        onCheckedChange = onZoomButtonsChange,
                        icon = AppIcons.ZoomIn,
                    )
                }
                if (offlineMaps != null) {
                    item { LinkRow("Offline maps", offlineMaps, onOpenOfflineMaps, AppIcons.DownloadForOffline) }
                }
                item { LinkRow("Open in other apps", openInSummary(appsOn, OpenInApp.entries.size), onOpenOpenIn, AppIcons.Apps) }
                item {
                    // The map's own Map data sheet, with every credit of the server lists.
                    ListRow(
                        title = "Map data",
                        summary = "Who made the map and its data",
                        end = RowEnd.None,
                        icon = AppIcons.Copyright,
                        onClick = { showingMapData = true },
                        onClickLabel = "Show",
                    )
                }
                item { SectionHeader("Privacy") }
                item {
                    LinkRow("What is stored online", "Phone, homeserver or public, for each kind", onOpenStoredOnline, AppIcons.Cloud)
                }
                if (recentSearchCount != null) {
                    item {
                        ListRow(
                            title = "Clear search history",
                            summary = recentSearchesSummary(recentSearchCount),
                            end = RowEnd.None,
                            icon = AppIcons.History,
                            // With none, the row only says so.
                            onClick = if (recentSearchCount > 0) ({ confirmClear = true }) else null,
                            onClickLabel = "Clear",
                        )
                    }
                }
                if (notesWaiting != null) {
                    item { LinkRow("Notes waiting", notesWaiting, onOpenNotesWaiting, AppIcons.Schedule) }
                }
                item { SectionHeader("Servers") }
                item {
                    LinkRow("Server lists", serverListsSummary(withSynonym, Service.listed.size), onOpenServers, AppIcons.Dns)
                }
                item {
                    LinkRow(
                        title = "Experimental",
                        summary = if (settings.typedPosts) "Typed posts are on" else "Features still being tried out",
                        onClick = onOpenExperimental,
                        icon = AppIcons.Science,
                    )
                }
                item { SectionHeader("About") }
                item {
                    ListRow(
                        title = "Pubky Maps",
                        summary = "Version ${appInfo.versionName} (${appInfo.versionCode})",
                        end = RowEnd.None,
                        icon = AppIcons.Info,
                    )
                }
                if (updates != null) {
                    item { UpdateSettingsRows(updates, onCheckForUpdates, onAutoCheckUpdatesChange) }
                }
                item {
                    ListRow(
                        "Licence",
                        "MIT: the source code is open",
                        RowEnd.Link,
                        icon = AppIcons.License,
                        onClick = { openLink(LICENCE_URL) },
                    )
                }
                item {
                    ListRow(
                        title = "Source code",
                        summary = SOURCE_URL.removePrefix("https://"),
                        end = RowEnd.Link,
                        icon = AppIcons.Code,
                        onClick = { openLink(SOURCE_URL) },
                    )
                }
                item { LinkRow("Open-source licences", "The libraries in this app", onOpenLicences, AppIcons.LibraryBooks) }
            }
        }
        MapDataPanel(
            visible = showingMapData,
            ui = MapDataUi(map = settings.servers.allAttribution()),
            onClose = { showingMapData = false },
        )
    }
    if (choosingTheme) {
        ThemeChoiceDialog(
            selected = settings.theme,
            onSelect = { choice ->
                choosingTheme = false
                onThemeChange(choice)
            },
            onDismiss = { choosingTheme = false },
        )
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear search history?") },
            text = { Text("Your recent searches are deleted from this phone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    onClearRecentSearches()
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}

/** The Zoom buttons switch's line. */
internal const val ZOOM_BUTTONS_SUMMARY = "Always shown with assistive apps"

/** The Open in other apps row's line: how many of the apps a place offers. */
internal fun openInSummary(
    on: Int,
    all: Int,
): String = "$on of $all apps offered for a place"

/** The Server lists row's line: how many lists name a Synonym server. */
internal fun serverListsSummary(
    withSynonym: Int,
    all: Int,
): String = if (withSynonym == 0) "No list uses a Synonym server" else "$withSynonym of $all lists use Synonym servers"

/** The Clear search history row's line. */
internal fun recentSearchesSummary(count: Int): String =
    when (count) {
        0 -> "No recent searches"
        1 -> "1 recent search, on this phone only"
        else -> "$count recent searches, on this phone only"
    }

/** Light or dark for the app and its map, or as the phone is; a tap picks one and closes the dialog. */
@Composable
private fun ThemeChoiceDialog(
    selected: ThemeChoice,
    onSelect: (ThemeChoice) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Theme") },
        text = {
            Column(Modifier.selectableGroup()) {
                for (choice in ThemeChoice.entries) {
                    RadioRow(selected = choice == selected, title = choice.title, onSelect = { onSelect(choice) })
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
