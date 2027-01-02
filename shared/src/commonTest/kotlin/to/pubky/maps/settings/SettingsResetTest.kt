package to.pubky.maps.settings

import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DataKind
import to.pubky.maps.config.DistanceChoice
import to.pubky.maps.config.LookUpSite
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapType
import to.pubky.maps.config.OpenInApp
import to.pubky.maps.config.Service
import to.pubky.maps.config.SettingsCodec
import to.pubky.maps.config.StorageChoice
import to.pubky.maps.config.ThemeChoice
import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.config.withDetail
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SettingsResetTest {
    /** Every setting away from its default. */
    private val edited =
        (
            AppSettings().withServerAdded(Service.Photon, "https://photon.example.org", "Mine") as
                AppSettings.AddServerResult.Added
        ).settings
            .withServerRemoved(Service.PkarrRelay, "https://pkarr.pubky.org")
            .withStorage(DataKind.SavedPlaces, StorageChoice.PhoneOnly)
            .withStorage(DataKind.Lists, StorageChoice.Public)
            .withStorage(DataKind.PhotoLocations, StorageChoice.Public)
            .withOpenIn(OpenInApp.Waze, false)
            .copy(
                guidanceOnLockScreen = false,
                mushroomPickingBans = false,
                cameraRulesByCountry = false,
                hazardSpeedCameras = false,
                hazardPolice = false,
                cameraWarnings = false,
                voiceGuidance = false,
                streetPhotosLayer = true,
                theme = ThemeChoice.Dark,
                distance = DistanceChoice.Miles,
                typedPosts = true,
                regionsWifiOnly = false,
                regionsOnRemovable = true,
                zoomButtons = true,
                offlineMode = true,
                mapType = MapType.Satellite,
                vehicle = VehicleProfile(kind = VehicleKind.Van, heightMeters = 2.8, avoidTolls = true),
            ).withDetail(MapDetail.Hiking, true)

    @Test
    fun aResetPutsEverySettingBackToItsDefault() {
        val reset = edited.resetToDefaults()

        assertEquals(AppSettings().servers, reset.servers)
        assertTrue(Service.entries.all { reset.isDefaultServerList(it) })
        for (kind in DataKind.entries) assertEquals(kind.default, reset.storage(kind), "$kind")
        assertTrue(OpenInApp.entries.all { reset.isOpenInEnabled(it) == it.onByDefault })
        // Every other field as a new phone has it.
        assertEquals(AppSettings(storageChoices = reset.storageChoices), reset)
        assertEquals(emptyList(), settingsToReset(reset))
    }

    @Test
    fun aKindWhosePlaceWasChosenKeepsTodaysDefaultAsAChoice() {
        val reset = edited.resetToDefaults()

        // So a later default can never make it more public, as any choice the user made.
        assertEquals(
            mapOf(
                DataKind.SavedPlaces to StorageChoice.HomeserverPrivate,
                DataKind.Lists to StorageChoice.HomeserverPrivate,
                DataKind.PhotoLocations to StorageChoice.PhoneOnly,
            ),
            reset.storageChoices,
        )
        // Kept so in the settings file too.
        val codec = SettingsCodec()
        assertEquals(reset, codec.decode(codec.encode(reset)))
    }

    @Test
    fun aResetOfDefaultsChangesNothing() {
        assertEquals(AppSettings(), AppSettings().resetToDefaults())
        assertEquals(edited.resetToDefaults(), edited.resetToDefaults().resetToDefaults())
    }

    @Test
    fun theDialogNamesEachChangedSettingInTheOrderOfSettings() {
        assertEquals(
            listOf(
                "Theme",
                "Distance",
                "Zoom buttons",
                "My vehicle",
                "Camera warnings",
                "The map's type and layers",
                "Offline mode",
                "Download on Wi-Fi only",
                "Keep new regions on the SD card",
                "Open in other apps",
                "What is stored online: Bookmarks and Collections to Homeserver, private; Photo locations to Phone only",
                "Show guidance on the lock screen",
                "Mushroom picking bans",
                "Camera rules by country",
                HAZARD_SPEED_CAMERAS_TITLE,
                HAZARD_POLICE_TITLE,
                "Voice guidance",
                "2 server lists",
                "Typed posts (experimental)",
                "Check for updates automatically",
            ),
            settingsToReset(edited, autoCheckOff = true),
        )
    }

    @Test
    fun theDialogNamesOnlyWhatIsNotAtItsDefault() {
        assertEquals(emptyList(), settingsToReset(AppSettings()))
        assertEquals(listOf("Theme"), settingsToReset(AppSettings(theme = ThemeChoice.Light)))
        assertEquals(listOf("Show guidance on the lock screen"), settingsToReset(AppSettings(guidanceOnLockScreen = false)))
        assertEquals(listOf("Distance"), settingsToReset(AppSettings(distance = DistanceChoice.Kilometres)))
        assertEquals(listOf("My vehicle"), settingsToReset(AppSettings(vehicle = VehicleProfile(avoidFerries = true))))
        assertEquals(listOf("The map's type and layers"), settingsToReset(AppSettings(streetPhotosLayer = true)))
        assertEquals(listOf("The map's type and layers"), settingsToReset(AppSettings().withDetail(MapDetail.PubkyPlaces, false)))
        assertEquals(listOf("Camera rules by country"), settingsToReset(AppSettings(cameraRulesByCountry = false)))
        assertEquals(listOf(HAZARD_SPEED_CAMERAS_TITLE), settingsToReset(AppSettings(hazardSpeedCameras = false)))
        assertEquals(listOf(HAZARD_POLICE_TITLE), settingsToReset(AppSettings(hazardPolice = false)))
        assertEquals(listOf("Camera warnings"), settingsToReset(AppSettings(cameraWarnings = false)))
        // A choice equal to today's default changes nothing the user sees.
        assertEquals(emptyList(), settingsToReset(AppSettings().withStorage(DataKind.SavedPlaces, StorageChoice.HomeserverPrivate)))
        assertEquals(
            listOf("1 server list"),
            settingsToReset(AppSettings().withServerRemoved(Service.PkarrRelay, "https://pkarr.pubky.org")),
        )
        assertEquals(
            listOf("Open in other apps"),
            settingsToReset(AppSettings().withLookUp(LookUpSite.Tripadvisor, false)),
        )
        assertTrue(AppSettings().withLookUp(LookUpSite.BookingCom, false).resetToDefaults().isLookUpEnabled(LookUpSite.BookingCom))
    }

    @Test
    fun afterALostFileTheDialogSaysWhereEachKindGoesBack() {
        // The app kept every kind as privately as it can; a reset takes the defaults again.
        assertEquals(
            listOf("What is stored online: Bookmarks and Collections to Homeserver, private"),
            settingsToReset(AppSettings.afterLostFile()),
        )
    }

    @Test
    fun theRowSaysHowManySettingsChanged() {
        assertEquals("Every setting is at its default", resetSummary(0))
        assertEquals("1 setting changed", resetSummary(1))
        assertEquals("12 settings changed", resetSummary(12))
    }
}
