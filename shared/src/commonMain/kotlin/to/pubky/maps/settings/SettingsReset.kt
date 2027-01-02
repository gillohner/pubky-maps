package to.pubky.maps.settings

import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DataKind
import to.pubky.maps.config.DistanceChoice
import to.pubky.maps.config.MapType
import to.pubky.maps.config.StorageChoice
import to.pubky.maps.config.ThemeChoice
import to.pubky.maps.config.VehicleProfile

/**
 * The settings after Settings' Reset settings: every setting at its default, as on a new phone.
 * Settings keep only the user's own changes, so this drops them, with two exceptions:
 * - a kind of data whose place the user had chosen keeps today's default as a choice made, so a
 *   later default can never make it more public, as any choice the user made;
 * - nothing else the app keeps is a setting: the sign-in, Bookmarks, Collections, Tags, Posts,
 *   downloaded maps, recent searches and writes waiting to be sent are not in [AppSettings].
 */
fun AppSettings.resetToDefaults(): AppSettings = AppSettings(storageChoices = storageChoices.keys.associateWith { it.default })

/**
 * What [resetToDefaults] changes in [settings], each as Settings or its pages name it, in the order
 * of Settings' rows; empty when every setting the app shows is at its default. [autoCheckOff] is the
 * updater's "Check automatically" switch, kept by the updater, not in [AppSettings], and reset too.
 */
internal fun settingsToReset(
    settings: AppSettings,
    autoCheckOff: Boolean = false,
): List<String> =
    buildList {
        if (settings.theme != ThemeChoice.System) add("Theme")
        if (settings.distance != DistanceChoice.Automatic) add("Distance")
        if (settings.zoomButtons) add("Zoom buttons")
        if (settings.vehicle != VehicleProfile.Default) add("My vehicle")
        if (!settings.cameraWarnings) add("Camera warnings")
        if (settings.mapType != MapType.Default || settings.mapDetails.isNotEmpty() || settings.streetPhotosLayer) {
            add("The map's type and layers")
        }
        if (settings.offlineMode) add("Offline mode")
        if (!settings.regionsWifiOnly) add("Download on Wi-Fi only")
        if (settings.regionsOnRemovable) add("Keep new regions on the SD card")
        if (settings.openInChoices.any { (app, on) -> on != app.onByDefault } ||
            settings.lookUpChoices.any { (site, on) -> on != site.onByDefault }
        ) {
            add("Open in other apps")
        }
        storedOnlineToReset(settings)?.let(::add)
        if (!settings.guidanceOnLockScreen) add("Show guidance on the lock screen")
        if (!settings.mushroomPickingBans) add("Mushroom picking bans")
        if (!settings.cameraRulesByCountry) add("Camera rules by country")
        if (!settings.hazardSpeedCameras) add(HAZARD_SPEED_CAMERAS_TITLE)
        if (!settings.hazardPolice) add(HAZARD_POLICE_TITLE)
        if (!settings.voiceGuidance) add("Voice guidance")
        val lists = settings.serverOverrides.size
        if (lists > 0) add(if (lists == 1) "1 server list" else "$lists server lists")
        if (settings.typedPosts) add("Typed posts (experimental)")
        if (autoCheckOff) add("Check for updates automatically")
    }

/**
 * The What is stored online line of the reset dialog, naming where each kind goes back to ("What is
 * stored online: Bookmarks to Homeserver, private"), as that moves the user's next data; null when
 * every kind is at its default.
 */
private fun storedOnlineToReset(settings: AppSettings): String? {
    val back: Map<StorageChoice, List<DataKind>> =
        DataKind.entries
            .filter { it.inApp && it.hasChoice && settings.storage(it) != it.default }
            .groupBy { it.default }
    if (back.isEmpty()) return null
    val parts = back.map { (choice, kinds) -> "${kinds.joinToString(" and ") { it.title }} to ${choice.title}" }
    return "What is stored online: ${parts.joinToString("; ")}"
}

/**
 * The Reset settings row's line: how many of the dialog's lines are not at their default (the server
 * lists count once, as the Server lists row).
 */
internal fun resetSummary(changed: Int): String =
    when (changed) {
        0 -> "Every setting is at its default"
        1 -> "1 setting changed"
        else -> "$changed settings changed"
    }

/** What the reset dialog says stays as it is. */
internal const val RESET_KEEPS =
    "Not changed: your sign-in, Bookmarks, Collections, Tags and Posts, downloaded maps, " +
        "recent searches and what waits to be sent."

/** The snackbar after a reset, with Undo. */
internal const val SETTINGS_RESET = "Settings reset"

/** The Reset settings row's line while the settings file cannot be read from the phone. */
internal const val SETTINGS_UNREADABLE = "The settings file could not be read"

/** The snackbar when storing a reset fails, as on a full disk. */
internal const val RESET_FAILED = "Could not reset settings"

/** The snackbar when storing Undo after a reset fails, as on a full disk. */
internal const val RESET_UNDO_FAILED = "Could not restore settings"
