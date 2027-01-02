package to.pubky.maps.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.launch
import to.pubky.maps.AppInfo
import to.pubky.maps.account.AccountSettingsRow
import to.pubky.maps.account.AccountState
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DistanceChoice
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.LookUpSite
import to.pubky.maps.config.OpenInApp
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.Service
import to.pubky.maps.config.SynonymHosts
import to.pubky.maps.config.ThemeChoice
import to.pubky.maps.config.vehicleSettingsSummary
import to.pubky.maps.map.MapDataPanel
import to.pubky.maps.map.MapDataUi
import to.pubky.maps.osm.OsmAccountSettingsRow
import to.pubky.maps.osm.OsmAccountState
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

internal const val HAZARD_SPEED_CAMERAS_TITLE = "Speed camera hazards"
internal const val HAZARD_SPEED_CAMERAS_ON_SUMMARY =
    "Other people's reports are shown, and Report hazard offers Speed camera. Check local traffic laws first."
internal const val HAZARD_SPEED_CAMERAS_OFF_SUMMARY =
    "Off: other people's speed camera reports are hidden, and Report hazard doesn't offer Speed camera. " +
        "Your own reports stay visible."
internal const val HAZARD_POLICE_TITLE = "Police hazards"
internal const val HAZARD_POLICE_ON_SUMMARY =
    "Other people's reports are shown, and Report hazard offers Police. Check local traffic laws first."
internal const val HAZARD_POLICE_OFF_SUMMARY =
    "Off: other people's police reports are hidden, and Report hazard doesn't offer Police. Your own reports stay visible."

private const val SOURCE_URL = ServerDefaults.APP_SOURCE_URL
private const val LICENCE_URL = "$SOURCE_URL/blob/main/LICENSE"

/**
 * Settings: six groups. Account (the [account] where there is one); Map (Theme, Distance, Zoom buttons,
 * My vehicle, the offline maps where there are ([offlineMaps], their line, not null), Open in other apps and Map
 * data, which opens the map's own Map data sheet); Privacy (What is stored online, "Clear search
 * history" where search keeps one ([recentSearchCount] not null) and the notes to OpenStreetMap
 * waiting on the phone while some do ([notesWaiting], their line, not null)); Local rules
 * (Mushroom picking bans and Camera rules by country, each opening its own page); Servers (Server
 * lists, Experimental); About, with
 * the update rows in builds that update themselves ([updates] not null) and, last, Reset settings
 * where settings can be changed ([onUpdateSettings] not null): it asks first, listing what goes back
 * to its default, then puts every setting back and offers Undo. While the settings file cannot be
 * read from the phone ([settingsStored] is false), Reset settings says so and takes no tap instead
 * of reading the stand-in as a changed setting.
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
    onDistanceChange: (DistanceChoice) -> Unit = {},
    phoneDistanceUnit: DistanceUnit = DistanceUnit.Kilometres,
    updates: UpdatesUiState? = null,
    onCheckForUpdates: () -> Unit = {},
    onAutoCheckUpdatesChange: (Boolean) -> Unit = {},
    onInstallUpdate: () -> Unit = {},
    account: AccountState? = null,
    onOpenAccount: () -> Unit = {},
    osmAccount: OsmAccountState? = null,
    onOpenOsmAccount: () -> Unit = {},
    recentSearchCount: Int? = null,
    onClearRecentSearches: () -> Unit = {},
    offlineMaps: String? = null,
    onOpenOfflineMaps: () -> Unit = {},
    notesWaiting: String? = null,
    onOpenNotesWaiting: () -> Unit = {},
    onOpenExperimental: () -> Unit = {},
    onZoomButtonsChange: (Boolean) -> Unit = {},
    onOpenMyVehicle: () -> Unit = {},
    onCameraWarningsChange: (Boolean) -> Unit = {},
    onOpenMushroomPickingBans: () -> Unit = {},
    onOpenCameraRules: () -> Unit = {},
    onGuidanceOnLockScreenChange: (Boolean) -> Unit = {},
    onUpdateSettings: (suspend ((AppSettings) -> AppSettings, afterStored: () -> Unit) -> Boolean)? = null,
    settingsStored: Boolean = true,
    onHazardSpeedCamerasChange: (Boolean) -> Unit = {},
    onHazardPoliceChange: (Boolean) -> Unit = {},
) {
    val openLink = rememberSafeLinkOpener()
    var confirmClear by remember { mutableStateOf(false) }
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    val snackbars = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val autoCheckOff = updates?.autoCheck == false
    val toReset = settingsToReset(settings, autoCheckOff)
    var resetDone by remember { mutableStateOf<ResetDone?>(null) }
    // A change after the reset ends the Undo offer: Undo would silently take that change back too.
    LaunchedEffect(settings, updates?.autoCheck, resetDone) {
        val done = resetDone ?: return@LaunchedEffect
        val autoCheck = updates?.autoCheck
        if (!done.autoCheckSettled && autoCheck == done.autoCheckAfter) {
            done.autoCheckSettled = true
        }
        val settingsChanged = settings != done.before && settings != done.after
        val autoCheckChanged = done.autoCheckSettled && autoCheck != done.autoCheckAfter
        if (settingsChanged || autoCheckChanged) {
            resetDone = null
            snackbars.currentSnackbarData?.dismiss()
        }
    }
    var choosingTheme by rememberSaveable { mutableStateOf(false) }
    var choosingDistance by rememberSaveable { mutableStateOf(false) }
    var showingMapData by rememberSaveable { mutableStateOf(false) }
    val withSynonym = Service.listed.count { service -> settings.servers[service].any { SynonymHosts.isSynonymServer(it.url) } }
    val appsOn =
        OpenInApp.entries.count { settings.isOpenInEnabled(it) } +
            LookUpSite.entries.count { settings.isLookUpEnabled(it) }
    val appsAll = OpenInApp.entries.size + LookUpSite.entries.size
    // Back closes the sheet first, as on the map.
    SystemBack(enabled = showingMapData) { showingMapData = false }
    Box(Modifier.fillMaxSize()) {
        // Under the sheet the page is out of TalkBack's reach, as the map is under its sheets.
        val under = if (showingMapData) Modifier.clearAndSetSemantics { } else Modifier
        Box(under) {
            SettingsPage(title = "Settings", onBack = onBack, snackbarHost = { SnackbarHost(snackbars) }) {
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
                if (account != null || osmAccount != null) {
                    item { SectionHeader(if (osmAccount != null) "Accounts" else "Account") }
                    if (account != null) item { AccountSettingsRow(state = account, onOpen = onOpenAccount) }
                    if (osmAccount != null) item { OsmAccountSettingsRow(state = osmAccount, onOpen = onOpenOsmAccount) }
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
                    ListRow(
                        title = "Distance",
                        summary = settings.distance.rowSummary(phoneDistanceUnit),
                        end = RowEnd.None,
                        icon = AppIcons.Straighten,
                        onClick = { choosingDistance = true },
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
                item {
                    LinkRow(
                        title = "My vehicle",
                        summary = vehicleSettingsSummary(settings.vehicle, settings.distance.resolve(phoneDistanceUnit)),
                        onClick = onOpenMyVehicle,
                        icon = AppIcons.Car,
                    )
                }
                item {
                    SwitchRow(
                        title = CAMERA_WARNINGS_TITLE,
                        summary = CAMERA_WARNINGS_SUMMARY,
                        checked = settings.cameraWarnings,
                        onCheckedChange = onCameraWarningsChange,
                        icon = AppIcons.Camera,
                    )
                }
                if (offlineMaps != null) {
                    item { LinkRow("Offline maps", offlineMaps, onOpenOfflineMaps, AppIcons.DownloadForOffline) }
                }
                item { LinkRow("Open in other apps", openInSummary(appsOn, appsAll), onOpenOpenIn, AppIcons.Apps) }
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
                item {
                    SwitchRow(
                        title = GUIDANCE_ON_LOCK_SCREEN_TITLE,
                        summary = GUIDANCE_ON_LOCK_SCREEN_SUMMARY,
                        checked = settings.guidanceOnLockScreen,
                        onCheckedChange = onGuidanceOnLockScreenChange,
                        icon = AppIcons.Lock,
                    )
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
                item { SectionHeader("Local rules") }
                item {
                    LinkRow(
                        title = MUSHROOM_PICKING_BANS_TITLE,
                        summary = if (settings.mushroomPickingBans) MUSHROOM_PICKING_BANS_SUMMARY else MUSHROOM_PICKING_BANS_OFF_SUMMARY,
                        onClick = onOpenMushroomPickingBans,
                        icon = AppIcons.Forest,
                    )
                }
                item {
                    LinkRow(
                        title = CAMERA_RULES_TITLE,
                        summary = if (settings.cameraRulesByCountry) CAMERA_RULES_SUMMARY else CAMERA_RULES_OFF_SUMMARY,
                        onClick = onOpenCameraRules,
                        icon = AppIcons.Camera,
                    )
                }
                if (settings.typedPosts) {
                    item {
                        SwitchRow(
                            title = HAZARD_SPEED_CAMERAS_TITLE,
                            summary =
                                if (settings.hazardSpeedCameras) {
                                    HAZARD_SPEED_CAMERAS_ON_SUMMARY
                                } else {
                                    HAZARD_SPEED_CAMERAS_OFF_SUMMARY
                                },
                            checked = settings.hazardSpeedCameras,
                            onCheckedChange = onHazardSpeedCamerasChange,
                            icon = AppIcons.Camera,
                        )
                    }
                    item {
                        SwitchRow(
                            title = HAZARD_POLICE_TITLE,
                            summary = if (settings.hazardPolice) HAZARD_POLICE_ON_SUMMARY else HAZARD_POLICE_OFF_SUMMARY,
                            checked = settings.hazardPolice,
                            onCheckedChange = onHazardPoliceChange,
                            icon = AppIcons.Warning,
                        )
                    }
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
                if (onUpdateSettings != null) {
                    // Last, as OsmAnd ends a profile's settings with its reset and Android's own Settings
                    // keeps its resets under System, beside About phone: rarely needed, never passed on
                    // the way to another row. In About, as Settings has no group of one row.
                    item {
                        ListRow(
                            title = "Reset settings",
                            summary = if (settingsStored) resetSummary(toReset.size) else SETTINGS_UNREADABLE,
                            end = RowEnd.None,
                            icon = AppIcons.RestartAlt,
                            // With nothing to put back, or while the file could not be read, the row only says so.
                            onClick = if (settingsStored && toReset.isNotEmpty()) ({ confirmReset = true }) else null,
                            onClickLabel = "Reset",
                        )
                    }
                }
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
    if (choosingDistance) {
        DistanceChoiceDialog(
            selected = settings.distance,
            phoneUnit = phoneDistanceUnit,
            onSelect = { choice ->
                choosingDistance = false
                onDistanceChange(choice)
            },
            onDismiss = { choosingDistance = false },
        )
    }
    if (confirmReset && settingsStored && onUpdateSettings != null) {
        ResetSettingsDialog(
            toReset = toReset,
            onReset = {
                confirmReset = false
                resetDone = null
                val turnedAutoCheckOn = autoCheckOff
                val autoCheckBefore = updates?.autoCheck
                val autoCheckAfter = if (turnedAutoCheckOn) true else autoCheckBefore
                scope.launch {
                    var pending: ResetDone? = null
                    // The stored settings, as the change gets them, not this screen's copy: while the file
                    // cannot be read the screen shows a stand-in, which Undo must never write.
                    val saved =
                        onUpdateSettings(
                            { stored ->
                                stored.resetToDefaults().also {
                                    pending = ResetDone(stored, it, autoCheckAfter, autoCheckBefore == autoCheckAfter)
                                }
                            },
                            { if (turnedAutoCheckOn) onAutoCheckUpdatesChange(true) },
                        )
                    val done = pending
                    if (!saved || done == null) {
                        snackbars.currentSnackbarData?.dismiss()
                        snackbars.showSnackbar(RESET_FAILED)
                        return@launch
                    }
                    resetDone = done
                    snackbars.currentSnackbarData?.dismiss()
                    // Long: 10 s to see what changed and take it back.
                    val undo = snackbars.showSnackbar(SETTINGS_RESET, actionLabel = "Undo", duration = SnackbarDuration.Long)
                    val active = resetDone
                    if (undo == SnackbarResult.ActionPerformed && active != null) {
                        resetDone = null
                        val restored =
                            onUpdateSettings(
                                { active.before },
                                { if (turnedAutoCheckOn) onAutoCheckUpdatesChange(false) },
                            )
                        if (!restored) {
                            snackbars.showSnackbar(RESET_UNDO_FAILED)
                        }
                    } else if (resetDone == done) {
                        resetDone = null
                    }
                }
            },
            onDismiss = { confirmReset = false },
        )
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear search history?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Your recent searches are deleted from this phone.")
                }
            },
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

/** Title and summary of Settings → Map → Camera warnings. */
internal const val CAMERA_WARNINGS_TITLE = "Camera warnings"
internal const val CAMERA_WARNINGS_SUMMARY = "Quiet warning and voice alert before speed cameras"

/** Title and summary of Settings → Privacy → Show guidance on the lock screen. */
internal const val GUIDANCE_ON_LOCK_SCREEN_TITLE = "Show guidance on the lock screen"
internal const val GUIDANCE_ON_LOCK_SCREEN_SUMMARY = "Only guidance shows without unlocking"

/** The Open in other apps row's line: how many of the apps and sites a place offers. */
internal fun openInSummary(
    on: Int,
    all: Int,
): String = "$on of $all offered for a place"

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
            Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                for (choice in ThemeChoice.entries) {
                    RadioRow(selected = choice == selected, title = choice.title, onSelect = { onSelect(choice) })
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Distance units for the map, search, places, routes and guidance; a tap picks one and closes the dialog. */
@Composable
private fun DistanceChoiceDialog(
    selected: DistanceChoice,
    phoneUnit: DistanceUnit,
    onSelect: (DistanceChoice) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Distance") },
        text = {
            Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                for (choice in DistanceChoice.entries) {
                    val summary =
                        when (choice) {
                            DistanceChoice.Automatic -> "From the phone's region (${phoneUnit.label})"
                            DistanceChoice.Kilometres -> "Kilometres and metres"
                            DistanceChoice.Miles -> if (phoneUnit == DistanceUnit.MilesYards) "Miles and yards" else "Miles and feet"
                        }
                    RadioRow(
                        selected = choice == selected,
                        title = choice.title,
                        summary = summary,
                        onSelect = { onSelect(choice) },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/**
 * Asks before Reset settings: what goes back to its default ([toReset]), one line each, then what a
 * reset leaves as it is. Scrolls at a large font, where the list is taller than the dialog.
 */
@Composable
private fun ResetSettingsDialog(
    toReset: List<String>,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Reset settings?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("These go back to their defaults:")
                for (line in toReset) {
                    // A wrapped line starts under its text, not under the bullet; TalkBack reads the text alone.
                    Row(Modifier.padding(start = Space.sm, top = Space.xs)) {
                        Text("•", modifier = Modifier.clearAndSetSemantics { })
                        Text(line, modifier = Modifier.padding(start = Space.sm))
                    }
                }
                Text(RESET_KEEPS, modifier = Modifier.padding(top = Space.md))
            }
        },
        confirmButton = { TextButton(onClick = onReset) { Text("Reset") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** The stored settings and update-check state a reset left, for Undo. */
private class ResetDone(
    val before: AppSettings,
    val after: AppSettings,
    val autoCheckAfter: Boolean?,
    var autoCheckSettled: Boolean,
)
