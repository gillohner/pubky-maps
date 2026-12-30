package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import kotlinx.datetime.TimeZone
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.AppInfo
import to.pubky.maps.account.AccountScreen
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.account.accountPlaceLabel
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DataKind
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.OpenInApp
import to.pubky.maps.config.Service
import to.pubky.maps.config.StorageChoice
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.UpdateNotice
import to.pubky.maps.osm.OsmAccountState
import to.pubky.maps.osm.OsmUser
import to.pubky.maps.search.PinakesInfo
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.pinakesServerNotes
import to.pubky.maps.settings.LicencesScreen
import to.pubky.maps.settings.OpenInAppsScreen
import to.pubky.maps.settings.ServerListScreen
import to.pubky.maps.settings.ServersScreen
import to.pubky.maps.settings.SettingsScreen
import to.pubky.maps.settings.StoredOnlineScreen
import to.pubky.maps.settings.parseLicences
import to.pubky.maps.status.ServicePart
import to.pubky.maps.update.AvailableUpdate
import to.pubky.maps.update.UpdateChannel
import to.pubky.maps.update.UpdateDialog
import to.pubky.maps.update.UpdateDialogHost
import to.pubky.maps.update.UpdateStatus
import to.pubky.maps.update.UpdatesUiState
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.OwnPost
import to.pubky.maps.write.OwnTag
import to.pubky.maps.write.OwnTypedPost
import to.pubky.maps.write.SavedEntry
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.you.YouScreen
import to.pubky.maps.you.youUiState

/**
 * Screenshots of every screen on a phone (412x915 dp) and a tablet (1280x800 dp), light and dark.
 * MapLibre cannot draw on the JVM, so the map screen shows a flat placeholder under its controls.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class ScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        Tablet(1280, 800),

        /** A phone tall enough to show a whole settings page at 200 % font. */
        TallPhone(412, 2200),
    }

    /**
     * [largeFont] captures at Android's largest font size (200 %) to check that nothing is cut off;
     * [highContrast] in the colours for a phone that asks for more contrast.
     */
    private fun capture(
        name: String,
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
        highContrast: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        val theme = if (dark) "dark" else "light"
        val variant = (if (largeFont) "-large-font" else "") + (if (highContrast) "-high-contrast" else "")
        captureRoboImage(
            filePath = "screenshots/$name$variant-${device.name.lowercase()}-$theme.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = device.widthDp, heightDp = device.heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) {
            ScreenshotTheme(highContrast = highContrast) { content() }
        }
    }

    @Composable
    private fun Map(
        mapUnavailable: Boolean = false,
        missing: Set<ServicePart> = emptySet(),
        updateReady: Boolean = false,
        you: AccountUser? = null,
    ) {
        PlaceholderMap(
            mapUnavailable = mapUnavailable,
            you = you,
            updateReady = updateReady,
            missing = missing,
            update = if (updateReady) UpdateNotice(onInstall = {}, onDismiss = {}) else null,
            search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
            layers = MapLayersUi(MapLayerChoice.atStart()),
        )
    }

    /** Settings as a user might have them: an own light map style first, Waze off, lists public. */
    private val edited =
        (
            AppSettings().withServerAdded(Service.MapStyleLight, "https://tiles.example.org/styles/bright.json", "My tiles") as
                AppSettings.AddServerResult.Added
        ).settings
            .withServerMoved(Service.MapStyleLight, "https://tiles.example.org/styles/bright.json", -2)
            .withOpenIn(OpenInApp.Waze, false)
            .withStorage(DataKind.Lists, StorageChoice.Public)

    @Composable
    private fun Settings(
        account: AccountState = AccountState.SignedOut(),
        osmAccount: OsmAccountState = OsmAccountState.SignedOut(),
        status: UpdateStatus = UpdateStatus.UpToDate("0.1.0-edge.11"),
    ) {
        SettingsScreen(
            appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
            settings = AppSettings(),
            onOpenServers = {},
            onOpenStoredOnline = {},
            onOpenOpenIn = {},
            onThemeChange = {},
            onOpenLicences = {},
            onBack = {},
            updates =
                UpdatesUiState(
                    channel = UpdateChannel.Edge,
                    autoCheck = true,
                    status = status,
                    dialog = null,
                ),
            account = account,
            osmAccount = osmAccount,
            recentSearchCount = 12,
            offlineMaps = "2 areas on this phone",
        )
    }

    private val user = AccountUser("8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo", "Ada Lovelace")
    private val cached =
        CachedAccount(
            publicKey = user.publicKey,
            name = user.name,
            refreshedAt = 1,
            tags =
                listOf(
                    CachedTag("/pub/social/v1/tags/1.json", "https://www.openstreetmap.org/node/2405123", "great coffee", 3),
                    CachedTag("/pub/social/v1/tags/2.json", "https://www.openstreetmap.org/way/48210334", "quiet", 2),
                    CachedTag("/pub/social/v1/tags/3.json", "geo:47.37689,8.54169", "bench with a view", 1),
                ),
            bookmarks =
                listOf(
                    CachedBookmark("/priv/social/v1/bookmarks/a.json", "https://www.openstreetmap.org/node/2405123"),
                    CachedBookmark("/priv/social/v1/bookmarks/b.json", "https://www.openstreetmap.org/relation/1682248"),
                ),
        )

    /** Names the app stored for two of the places; the relation and the geo point have none. */
    private val placeNames =
        mapOf(
            "https://www.openstreetmap.org/node/2405123" to "Café Henrici",
            "https://www.openstreetmap.org/way/48210334" to "Lindenhof",
        )

    @Composable
    private fun Account(state: AccountState) {
        AccountScreen(
            state = state,
            ringOnThisPhone = false,
            onSignIn = {},
            onOpenRing = {},
            onCancelSignIn = {},
            onRefresh = {},
            onSignOut = {},
            onBack = {},
        )
    }

    private val cafeUri = "https://www.openstreetmap.org/node/2405123"
    private val lindenhofUri = "https://www.openstreetmap.org/way/48210334"
    private val relationUri = "https://www.openstreetmap.org/relation/1682248"
    private val benchUri = "geo:47.37689,8.54169"

    @Composable
    private fun You(
        account: AccountState = signedIn,
        updateReady: Boolean = false,
    ) {
        val isSignedIn = account is AccountState.SignedIn
        val now = 1_795_600_000_000L
        val own =
            OwnData(
                viewer = if (isSignedIn) user.publicKey else null,
                known = isSignedIn,
                postsKnown = isSignedIn,
                saved =
                    listOf(
                        SavedEntry(cafeUri, Kept.Private, "Café Henrici", summary = "Café · Niederdorfstrasse 1, Zürich"),
                        SavedEntry(benchUri, Kept.Phone, "View bench", summary = "47.37689, 8.54169"),
                        SavedEntry(relationUri, Kept.Private, null),
                    ),
                lists =
                    listOf(
                        OwnList(
                            "pubky://${user.publicKey}/pub/social/v1/posts/0034B",
                            Kept.Public,
                            "Coffee in Zürich",
                            listOf(cafeUri),
                            description = "Quiet espresso spots",
                        ),
                        OwnList("phone:1", Kept.Phone, "Weekend walk", listOf(benchUri)),
                    ),
                posts =
                    listOf(
                        OwnPost(
                            cafeUri,
                            "Sunny terrace and great flat white.",
                            at = now - 2 * 3_600_000L,
                            uri = "pubky://${user.publicKey}/pub/social/v1/posts/p1",
                        ),
                        OwnPost(lindenhofUri, "", at = now - 20 * 86_400_000L, uri = null, photoFile = "/tmp/view.jpg"),
                    ),
                typedPosts =
                    listOf(
                        OwnTypedPost(
                            cafeUri,
                            TypedDraft.Rating(rating = 9, text = "Friendly staff"),
                            at = now - 5 * 86_400_000L,
                            uri = "u",
                        ),
                    ),
                tags =
                    listOf(
                        to.pubky.maps.write
                            .OwnTag(cafeUri, "great coffee"),
                        to.pubky.maps.write
                            .OwnTag(lindenhofUri, "quiet"),
                        to.pubky.maps.write
                            .OwnTag(benchUri, "bench with a view"),
                    ),
                names = placeNames,
            )
        YouScreen(
            state =
                youUiState(account = account, own = own, placeLabel = { place ->
                    accountPlaceLabel(place, placeNames, normalize = { it })
                }),
            onBack = {},
            onOpenSettings = {},
            onOpenAccount = {},
            onOpenPlace = {},
            onOpenAllBookmarks = {},
            onOpenCollection = {},
            onOpenAllCollections = {},
            onCreateCollection = { _, _, _ -> },
            onOpenAllPosts = if (isSignedIn) ({}) else null,
            onEditPost = { _, _ -> },
            onDeletePost = {},
            updateReady = updateReady,
            nowMillis = now,
            timeZone = TimeZone.UTC,
        )
    }

    @Composable
    private fun YouColdSignedOut() {
        YouScreen(
            state =
                youUiState(
                    account = signedOut,
                    own = OwnData(),
                    placeLabel = { it },
                    settings = AppSettings(),
                ),
            onBack = {},
            onOpenSettings = {},
            onOpenAccount = {},
            onOpenPlace = {},
            onOpenAllBookmarks = {},
            onOpenCollection = {},
            onOpenAllCollections = {},
            onCreateCollection = { _, _, _ -> },
            onOpenAllPosts = null,
            onEditPost = { _, _ -> },
            onDeletePost = {},
            nowMillis = 1_795_600_000_000L,
            timeZone = TimeZone.UTC,
        )
    }

    private val signedOut = AccountState.SignedOut()
    private val signedIn = AccountState.SignedIn(user, cached, Connection.Online)
    private val offline = AccountState.SignedIn(user, cached, Connection.Offline)
    private val homeserverMissing = setOf(ServicePart.Homeserver)

    @Test
    fun youPhoneLight() = capture("you", Device.Phone, dark = false) { You() }

    @Test
    fun youPhoneDark() = capture("you", Device.Phone, dark = true) { You() }

    @Test
    fun youTabletLight() = capture("you", Device.Tablet, dark = false) { You() }

    @Test
    fun youTabletDark() = capture("you", Device.Tablet, dark = true) { You() }

    @Test
    fun youSignedOutPhoneLight() = capture("you-signed-out", Device.Phone, dark = false) { You(account = signedOut) }

    @Test
    fun youSignedOutPhoneDark() = capture("you-signed-out", Device.Phone, dark = true) { You(account = signedOut) }

    @Test
    fun youSignedOutEmptyPhoneLight() = capture("you-signed-out-empty", Device.Phone, dark = false) { YouColdSignedOut() }

    @Test
    fun youSignedOutEmptyPhoneDark() = capture("you-signed-out-empty", Device.Phone, dark = true) { YouColdSignedOut() }

    @Test
    fun youSignedOutEmptyTabletLight() = capture("you-signed-out-empty", Device.Tablet, dark = false) { YouColdSignedOut() }

    @Test
    fun youSignedOutEmptyTabletDark() = capture("you-signed-out-empty", Device.Tablet, dark = true) { YouColdSignedOut() }

    @Test
    fun youSignedOutEmptyLargeFontPhoneLight() =
        capture("you-signed-out-empty", Device.Phone, dark = false, largeFont = true) { YouColdSignedOut() }

    @Test
    fun youOfflinePhoneLight() = capture("you-offline", Device.Phone, dark = false) { You(account = offline) }

    @Test
    fun youUpdateReadyPhoneLight() = capture("you-update-ready", Device.Phone, dark = false) { You(updateReady = true) }

    @Test
    fun youLargeFontPhoneLight() = capture("you", Device.Phone, dark = false, largeFont = true) { You() }

    @Test
    fun mapSignedInPhoneLight() = capture("map-signed-in", Device.Phone, dark = false) { Map(you = user) }

    @Test
    fun mapSignedInPhoneDark() = capture("map-signed-in", Device.Phone, dark = true) { Map(you = user) }

    @Test
    fun accountPhoneLight() = capture("account", Device.Phone, dark = false) { Account(signedOut) }

    @Test
    fun accountPhoneDark() = capture("account", Device.Phone, dark = true) { Account(signedOut) }

    @Test
    fun accountTabletLight() = capture("account", Device.Tablet, dark = false) { Account(signedOut) }

    @Test
    fun accountTabletDark() = capture("account", Device.Tablet, dark = true) { Account(signedOut) }

    @Test
    fun accountNoticePhoneLight() =
        capture("account-notice", Device.Phone, dark = false) {
            Account(AccountState.SignedOut("The sign-in was cancelled in Pubky Ring."))
        }

    @Test
    fun signedInPhoneLight() = capture("signed-in", Device.Phone, dark = false) { Account(signedIn) }

    @Test
    fun signedInPhoneDark() = capture("signed-in", Device.Phone, dark = true) { Account(signedIn) }

    @Test
    fun signedInTabletLight() = capture("signed-in", Device.Tablet, dark = false) { Account(signedIn) }

    @Test
    fun signedInTabletDark() = capture("signed-in", Device.Tablet, dark = true) { Account(signedIn) }

    @Test
    fun signedInOfflinePhoneLight() = capture("signed-in-offline", Device.Phone, dark = false) { Account(offline) }

    @Test
    fun signedInOfflinePhoneDark() = capture("signed-in-offline", Device.Phone, dark = true) { Account(offline) }

    @Test
    fun mapDegradedPhoneLight() = capture("map-degraded", Device.Phone, dark = false) { Map(missing = homeserverMissing) }

    @Test
    fun mapDegradedPhoneDark() = capture("map-degraded", Device.Phone, dark = true) { Map(missing = homeserverMissing) }

    @Test
    fun mapDegradedTabletLight() = capture("map-degraded", Device.Tablet, dark = false) { Map(missing = homeserverMissing) }

    @Test
    fun mapDegradedTabletDark() = capture("map-degraded", Device.Tablet, dark = true) { Map(missing = homeserverMissing) }

    /** With every Synonym host blocked and no search server answering. */
    private val synonymBlocked = setOf(ServicePart.Homeserver, ServicePart.Pinakes, ServicePart.Search)

    @Test
    fun mapDegradedLargeFontPhoneLight() =
        capture("map-degraded", Device.Phone, dark = false, largeFont = true) { Map(missing = homeserverMissing) }

    @Test
    fun mapDegradedLargeFontPhoneDark() =
        capture("map-degraded", Device.Phone, dark = true, largeFont = true) { Map(missing = homeserverMissing) }

    @Test
    fun mapDegradedSeveralPhoneLight() = capture("map-degraded-several", Device.Phone, dark = false) { Map(missing = synonymBlocked) }

    @Test
    fun mapDegradedSeveralPhoneDark() = capture("map-degraded-several", Device.Phone, dark = true) { Map(missing = synonymBlocked) }

    @Test
    fun mapDegradedSeveralTabletLight() = capture("map-degraded-several", Device.Tablet, dark = false) { Map(missing = synonymBlocked) }

    @Test
    fun mapDegradedSeveralTabletDark() = capture("map-degraded-several", Device.Tablet, dark = true) { Map(missing = synonymBlocked) }

    @Test
    fun mapDegradedSeveralLargeFontPhoneLight() =
        capture("map-degraded-several", Device.Phone, dark = false, largeFont = true) { Map(missing = synonymBlocked) }

    @Test
    fun settingsSignedInPhoneLight() = capture("settings-signed-in", Device.Phone, dark = false) { Settings(offline) }

    @Composable
    private fun Licences() {
        LicencesScreen(libraries = parseLicences(SAMPLE_LICENCES_JSON), onBack = {})
    }

    @Composable
    private fun Servers() = ServersScreen(settings = edited, onOpenService = {}, onBack = {})

    @Composable
    private fun ServerList(service: Service = Service.MapStyleLight) =
        ServerListScreen(service = service, settings = edited, onUpdate = {}, onAddServer = {}, onBack = {})

    /** The Pinakes list with a server the app leaves out, as its `/v1/info` said another card shape. */
    @Composable
    private fun PinakesNotUsed() {
        val newer = "https://pinakes.example.org"
        val settings =
            (AppSettings().withServerAdded(Service.Pinakes, newer, "Newer Pinakes") as AppSettings.AddServerResult.Added)
                .settings
                .withServerMovedTo(Service.Pinakes, newer, 0)
        ServerListScreen(
            service = Service.Pinakes,
            settings = settings,
            onUpdate = {},
            onAddServer = {},
            onBack = {},
            notes = pinakesServerNotes(mapOf(newer to PinakesInfo(version = "0.3.0", apiShape = 3))),
        )
    }

    @Composable
    private fun StoredOnline() = StoredOnlineScreen(settings = edited, onUpdate = {}, onBack = {})

    @Composable
    private fun OpenInApps() = OpenInAppsScreen(settings = edited, onUpdate = {}, onBack = {})

    @Test
    fun mapPhoneLight() = capture("map", Device.Phone, dark = false) { Map() }

    @Test
    fun mapPhoneDark() = capture("map", Device.Phone, dark = true) { Map() }

    @Test
    fun mapTabletLight() = capture("map", Device.Tablet, dark = false) { Map() }

    @Test
    fun mapTabletDark() = capture("map", Device.Tablet, dark = true) { Map() }

    @Test
    fun mapUnavailablePhoneLight() = capture("map-unavailable", Device.Phone, dark = false) { Map(mapUnavailable = true) }

    @Test
    fun mapUnavailablePhoneDark() = capture("map-unavailable", Device.Phone, dark = true) { Map(mapUnavailable = true) }

    @Test
    fun mapUnavailableTabletLight() = capture("map-unavailable", Device.Tablet, dark = false) { Map(mapUnavailable = true) }

    @Test
    fun mapUnavailableTabletDark() = capture("map-unavailable", Device.Tablet, dark = true) { Map(mapUnavailable = true) }

    @Test
    fun mapUnavailableLargeFontPhoneLight() =
        capture("map-unavailable", Device.Phone, dark = false, largeFont = true) { Map(mapUnavailable = true) }

    @Test
    fun mapUnavailableLargeFontPhoneDark() =
        capture("map-unavailable", Device.Phone, dark = true, largeFont = true) { Map(mapUnavailable = true) }

    @Test
    fun settingsPhoneLight() = capture("settings", Device.Phone, dark = false) { Settings() }

    @Test
    fun settingsHighContrastPhoneLight() = capture("settings", Device.Phone, dark = false, highContrast = true) { Settings() }

    @Test
    fun settingsHighContrastPhoneDark() = capture("settings", Device.Phone, dark = true, highContrast = true) { Settings() }

    @Test
    fun youHighContrastPhoneLight() = capture("you", Device.Phone, dark = false, highContrast = true) { You() }

    @Test
    fun youHighContrastPhoneDark() = capture("you", Device.Phone, dark = true, highContrast = true) { You() }

    @Test
    fun youHighContrastTabletDark() = capture("you", Device.Tablet, dark = true, highContrast = true) { You() }

    @Test
    fun settingsPhoneDark() = capture("settings", Device.Phone, dark = true) { Settings() }

    @Test
    fun settingsTabletLight() = capture("settings", Device.Tablet, dark = false) { Settings() }

    @Test
    fun settingsTabletDark() = capture("settings", Device.Tablet, dark = true) { Settings() }

    @Test
    fun licencesPhoneLight() = capture("licences", Device.Phone, dark = false) { Licences() }

    @Test
    fun licencesPhoneDark() = capture("licences", Device.Phone, dark = true) { Licences() }

    @Test
    fun licencesTabletLight() = capture("licences", Device.Tablet, dark = false) { Licences() }

    @Test
    fun licencesTabletDark() = capture("licences", Device.Tablet, dark = true) { Licences() }

    @Test
    fun licencesLargeFontPhoneLight() = capture("licences", Device.Phone, dark = false, largeFont = true) { Licences() }

    private val updateReady get() = UpdateStatus.Available(update)

    @Test
    fun settingsUpdateReadyPhoneLight() = capture("settings-update-ready", Device.Phone, dark = false) { Settings(status = updateReady) }

    @Test
    fun settingsUpdateReadyPhoneDark() = capture("settings-update-ready", Device.Phone, dark = true) { Settings(status = updateReady) }

    @Test
    fun settingsUpdateReadyTabletLight() = capture("settings-update-ready", Device.Tablet, dark = false) { Settings(status = updateReady) }

    @Test
    fun settingsUpdateReadyTabletDark() = capture("settings-update-ready", Device.Tablet, dark = true) { Settings(status = updateReady) }

    @Test
    fun settingsUpdateReadyLargeFontPhoneLight() =
        capture("settings-update-ready", Device.Phone, dark = false, largeFont = true) { Settings(status = updateReady) }

    @Test
    fun mapUpdateReadyPhoneLight() = capture("map-update-ready", Device.Phone, dark = false) { Map(updateReady = true) }

    @Test
    fun mapUpdateReadyPhoneDark() = capture("map-update-ready", Device.Phone, dark = true) { Map(updateReady = true) }

    @Test
    fun mapUpdateReadyTabletLight() = capture("map-update-ready", Device.Tablet, dark = false) { Map(updateReady = true) }

    @Test
    fun mapUpdateReadyTabletDark() = capture("map-update-ready", Device.Tablet, dark = true) { Map(updateReady = true) }

    @Test
    fun mapUpdateReadyLargeFontPhoneLight() =
        capture("map-update-ready", Device.Phone, dark = false, largeFont = true) { Map(updateReady = true) }

    @Test
    fun settingsLargeFontPhoneLight() = capture("settings", Device.Phone, dark = false, largeFont = true) { Settings() }

    @Test
    fun serversPhoneLight() = capture("servers", Device.Phone, dark = false) { Servers() }

    @Test
    fun serversPhoneDark() = capture("servers", Device.Phone, dark = true) { Servers() }

    @Test
    fun serversTabletLight() = capture("servers", Device.Tablet, dark = false) { Servers() }

    @Test
    fun serversTabletDark() = capture("servers", Device.Tablet, dark = true) { Servers() }

    @Test
    fun serversLargeFontTallPhoneLight() = capture("servers", Device.TallPhone, dark = false, largeFont = true) { Servers() }

    @Test
    fun serversLargeFontTallPhoneDark() = capture("servers", Device.TallPhone, dark = true, largeFont = true) { Servers() }

    @Test
    fun serverListPhoneLight() = capture("server-list", Device.Phone, dark = false) { ServerList() }

    @Test
    fun serverListPhoneDark() = capture("server-list", Device.Phone, dark = true) { ServerList() }

    @Test
    fun serverListTabletLight() = capture("server-list", Device.Tablet, dark = false) { ServerList() }

    @Test
    fun serverListTabletDark() = capture("server-list", Device.Tablet, dark = true) { ServerList() }

    @Test
    fun serverListLargeFontPhoneLight() = capture("server-list", Device.Phone, dark = false, largeFont = true) { ServerList() }

    @Test
    fun serverListSynonymPhoneLight() = capture("server-list-synonym", Device.Phone, dark = false) { ServerList(Service.PkarrRelay) }

    @Test
    fun serverListPinakesNotUsedPhoneLight() = capture("server-list-pinakes-not-used", Device.Phone, dark = false) { PinakesNotUsed() }

    @Test
    fun serverListPinakesNotUsedPhoneDark() = capture("server-list-pinakes-not-used", Device.Phone, dark = true) { PinakesNotUsed() }

    @Test
    fun storedOnlinePhoneLight() = capture("stored-online", Device.Phone, dark = false) { StoredOnline() }

    @Test
    fun storedOnlinePhoneDark() = capture("stored-online", Device.Phone, dark = true) { StoredOnline() }

    @Test
    fun storedOnlineTabletLight() = capture("stored-online", Device.Tablet, dark = false) { StoredOnline() }

    @Test
    fun storedOnlineTabletDark() = capture("stored-online", Device.Tablet, dark = true) { StoredOnline() }

    @Test
    fun storedOnlineLargeFontTallPhoneLight() =
        capture("stored-online", Device.TallPhone, dark = false, largeFont = true) { StoredOnline() }

    @Test
    fun storedOnlineLargeFontTallPhoneDark() = capture("stored-online", Device.TallPhone, dark = true, largeFont = true) { StoredOnline() }

    @Test
    fun openInPhoneLight() = capture("open-in", Device.Phone, dark = false) { OpenInApps() }

    @Test
    fun openInPhoneDark() = capture("open-in", Device.Phone, dark = true) { OpenInApps() }

    @Test
    fun openInTabletLight() = capture("open-in", Device.Tablet, dark = false) { OpenInApps() }

    @Test
    fun openInTabletDark() = capture("open-in", Device.Tablet, dark = true) { OpenInApps() }

    @Test
    fun openInLargeFontTallPhoneLight() = capture("open-in", Device.TallPhone, dark = false, largeFont = true) { OpenInApps() }

    private val update = AvailableUpdate(versionCode = 1_000_012, versionName = "0.1.0-edge.12", sizeBytes = 14_236_512)

    /** The update dialog over the map, as it shows after the start-up check. */
    @Composable
    private fun Update(dialog: UpdateDialog = UpdateDialog.Offer(update, installedVersionName = "0.1.0-edge.11")) {
        Map()
        UpdateDialogHost(
            dialog = dialog,
            onInstall = {},
            onOpenSettings = {},
            onCancelDownload = {},
            onDismiss = {},
            onCheckForUpdates = {},
        )
    }

    @Test
    fun updatePhoneLight() = capture("update", Device.Phone, dark = false) { Update() }

    @Test
    fun updatePhoneDark() = capture("update", Device.Phone, dark = true) { Update() }

    @Test
    fun updateTabletLight() = capture("update", Device.Tablet, dark = false) { Update() }

    @Test
    fun updateTabletDark() = capture("update", Device.Tablet, dark = true) { Update() }

    private val downloading = UpdateDialog.Downloading(update, downloadedBytes = 6_100_000)
    private val permission = UpdateDialog.NeedsPermission(update)
    private val refused =
        UpdateDialog.NotInstalled(
            "The downloaded file arrived damaged or changed on its way, so nothing was installed.",
            UpdateDialog.NotInstalled.Next.TryAgain,
        )
    private val gone =
        UpdateDialog.NotInstalled(
            "Pubky Maps 0.1.0-edge.12 is no longer on the update server. A newer version may have replaced it.",
            UpdateDialog.NotInstalled.Next.CheckForUpdates,
        )
    private val unreachable =
        UpdateDialog.NotInstalled(
            "The update server could not be reached. Check your connection.",
            UpdateDialog.NotInstalled.Next.CheckAgain,
        )

    @Test
    fun updateDownloadingPhoneLight() = capture("update-downloading", Device.Phone, dark = false) { Update(downloading) }

    @Test
    fun updateDownloadingPhoneDark() = capture("update-downloading", Device.Phone, dark = true) { Update(downloading) }

    @Test
    fun updateDownloadingTabletLight() = capture("update-downloading", Device.Tablet, dark = false) { Update(downloading) }

    @Test
    fun updateDownloadingTabletDark() = capture("update-downloading", Device.Tablet, dark = true) { Update(downloading) }

    @Test
    fun updatePermissionPhoneLight() = capture("update-permission", Device.Phone, dark = false) { Update(permission) }

    @Test
    fun updatePermissionPhoneDark() = capture("update-permission", Device.Phone, dark = true) { Update(permission) }

    @Test
    fun updatePermissionTabletLight() = capture("update-permission", Device.Tablet, dark = false) { Update(permission) }

    @Test
    fun updatePermissionTabletDark() = capture("update-permission", Device.Tablet, dark = true) { Update(permission) }

    @Test
    fun updateRefusedPhoneLight() = capture("update-refused", Device.Phone, dark = false) { Update(refused) }

    @Test
    fun updateRefusedPhoneDark() = capture("update-refused", Device.Phone, dark = true) { Update(refused) }

    @Test
    fun updateRefusedTabletLight() = capture("update-refused", Device.Tablet, dark = false) { Update(refused) }

    @Test
    fun updateRefusedTabletDark() = capture("update-refused", Device.Tablet, dark = true) { Update(refused) }

    @Test
    fun updateGonePhoneLight() = capture("update-gone", Device.Phone, dark = false) { Update(gone) }

    @Test
    fun updateGonePhoneDark() = capture("update-gone", Device.Phone, dark = true) { Update(gone) }

    @Test
    fun updateGoneTabletLight() = capture("update-gone", Device.Tablet, dark = false) { Update(gone) }

    @Test
    fun updateGoneTabletDark() = capture("update-gone", Device.Tablet, dark = true) { Update(gone) }

    @Test
    fun updateUnreachablePhoneLight() = capture("update-unreachable", Device.Phone, dark = false) { Update(unreachable) }

    @Test
    fun updateUnreachablePhoneDark() = capture("update-unreachable", Device.Phone, dark = true) { Update(unreachable) }

    @Test
    fun updateUnreachableTabletLight() = capture("update-unreachable", Device.Tablet, dark = false) { Update(unreachable) }

    @Test
    fun updateUnreachableTabletDark() = capture("update-unreachable", Device.Tablet, dark = true) { Update(unreachable) }
}
