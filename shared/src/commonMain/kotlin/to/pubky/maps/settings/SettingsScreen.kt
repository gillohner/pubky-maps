package to.pubky.maps.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import to.pubky.maps.AppInfo
import to.pubky.maps.account.AccountSettingsRow
import to.pubky.maps.account.AccountState
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.OpenInApp
import to.pubky.maps.config.Service
import to.pubky.maps.config.SynonymHosts
import to.pubky.maps.config.ThemeChoice
import to.pubky.maps.ui.rememberSafeLinkOpener
import to.pubky.maps.update.UpdateDialog
import to.pubky.maps.update.UpdateReadyCard
import to.pubky.maps.update.UpdateSettingsRows
import to.pubky.maps.update.UpdatesUiState
import to.pubky.maps.update.readyToInstall

private const val SOURCE_URL = "https://github.com/gillohner/pubky-maps"
private const val LICENCE_URL = "$SOURCE_URL/blob/main/LICENSE"

/**
 * Settings: a grouped list, one group per topic (the [account] where there is one, offline maps
 * where there are ([offlineMaps], their summary, not null) and the notes to OpenStreetMap waiting on
 * the phone while some do ([notesWaiting], their summary, not null), servers, privacy, other apps,
 * display, about, experimental, map data). Groups with more to set open their own page. About shows
 * the update rows in builds that update themselves ([updates] not null); an update ready to install
 * also shows as a card above every group, with Install ([onInstallUpdate]). Privacy has "Clear search
 * history" where search keeps one ([recentSearchCount] not null).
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
    val withSynonym = Service.listed.count { service -> settings.servers[service].any { SynonymHosts.isSynonymServer(it.url) } }
    val appsOn = OpenInApp.entries.count { settings.isOpenInEnabled(it) }
    SettingsPage(title = "Settings", onBack = onBack) {
        // First, as Android's own Settings shows a waiting system update: one tap installs it.
        updates?.readyToInstall?.let { update ->
            item {
                UpdateReadyCard(
                    update = update,
                    installedVersionName = appInfo.versionName,
                    downloading = updates.dialog is UpdateDialog.Downloading,
                    onInstall = onInstallUpdate,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                )
            }
        }
        if (account != null) {
            item { SectionHeader("Account") }
            item { AccountSettingsRow(state = account, onOpen = onOpenAccount) }
        }
        if (offlineMaps != null || notesWaiting != null) item { SectionHeader("Offline") }
        if (offlineMaps != null) {
            item { LinkRow(title = "Offline maps", summary = offlineMaps, onClick = onOpenOfflineMaps) }
        }
        if (notesWaiting != null) {
            item { LinkRow(title = "Notes waiting", summary = notesWaiting, onClick = onOpenNotesWaiting) }
        }
        item { SectionHeader("Servers") }
        item {
            LinkRow(
                title = "Server lists",
                summary =
                    "Map styles, search, places and Pubky services. " +
                        "$withSynonym of ${Service.listed.size} lists use Synonym servers.",
                onClick = onOpenServers,
            )
        }
        item { SectionHeader("Privacy") }
        item {
            LinkRow(
                title = "What is stored online",
                summary = "Phone only, on your homeserver or public, for each kind of data.",
                onClick = onOpenStoredOnline,
            )
        }
        if (recentSearchCount != null) {
            item {
                ListItem(
                    headlineContent = { Text("Clear search history") },
                    supportingContent = {
                        Text(
                            when (recentSearchCount) {
                                0 -> "No recent searches. They are kept on this phone only."
                                1 -> "1 recent search, kept on this phone only."
                                else -> "$recentSearchCount recent searches, kept on this phone only."
                            },
                        )
                    },
                    modifier = Modifier.clickable(enabled = recentSearchCount > 0) { confirmClear = true },
                )
            }
        }
        item { SectionHeader("Other apps") }
        item {
            LinkRow(
                title = "Open in other apps",
                summary = "$appsOn of ${OpenInApp.entries.size} apps are offered for a place.",
                onClick = onOpenOpenIn,
            )
        }
        // No Local rules group: no feature has a rule a country sets yet, and a switch that changes
        // nothing is not shown.
        item { SectionHeader("Map") }
        item {
            ListItem(
                headlineContent = { Text("Theme") },
                supportingContent = { Text(settings.theme.title) },
                modifier = Modifier.clickable(onClickLabel = "Change") { choosingTheme = true },
            )
        }
        item {
            ListItem(
                headlineContent = { Text("Zoom buttons") },
                supportingContent = {
                    Text(
                        "Zoom in and out on the map. Always shown while TalkBack, Switch Access or Voice Access is on.",
                    )
                },
                trailingContent = { Switch(checked = settings.zoomButtons, onCheckedChange = null) },
                modifier = Modifier.toggleable(value = settings.zoomButtons, role = Role.Switch, onValueChange = onZoomButtonsChange),
            )
        }
        item { SectionHeader("About") }
        item {
            ListItem(
                headlineContent = { Text("Pubky Maps") },
                supportingContent = { Text("Version ${appInfo.versionName} (${appInfo.versionCode})") },
            )
        }
        if (updates != null) {
            item { UpdateSettingsRows(updates, onCheckForUpdates, onAutoCheckUpdatesChange) }
        }
        item {
            ListItem(
                headlineContent = { Text("Licence") },
                supportingContent = { Text("MIT. The source code is open.") },
                modifier = Modifier.clickable { openLink(LICENCE_URL) },
            )
        }
        item {
            ListItem(
                headlineContent = { Text("Source code") },
                supportingContent = { Text(SOURCE_URL.removePrefix("https://")) },
                modifier = Modifier.clickable { openLink(SOURCE_URL) },
            )
        }
        item {
            ListItem(
                headlineContent = { Text("Open-source licences") },
                supportingContent = { Text("The libraries in this app and their licences") },
                modifier = Modifier.clickable(onClick = onOpenLicences),
            )
        }
        // After About, as Android's own Developer options: out of the way of everyday settings.
        item { SectionHeader("Experimental") }
        item {
            LinkRow(
                title = "Experimental",
                summary = if (settings.typedPosts) "Typed posts are on." else "Features still being tried out. All off.",
                onClick = onOpenExperimental,
            )
        }
        item { SectionHeader("Map data") }
        items(settings.servers.allAttribution()) { link ->
            ListItem(
                headlineContent = { Text(link.label) },
                supportingContent = { Text(link.url.removePrefix("https://").removeSuffix("/")) },
                modifier = Modifier.clickable { openLink(link.url) },
            )
        }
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
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .selectable(selected = choice == selected, role = Role.RadioButton) { onSelect(choice) }
                                .padding(vertical = 12.dp),
                    ) {
                        RadioButton(selected = choice == selected, onClick = null)
                        Text(choice.title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 16.dp))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
