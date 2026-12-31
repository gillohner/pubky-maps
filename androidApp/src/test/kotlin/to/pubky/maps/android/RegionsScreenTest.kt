package to.pubky.maps.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.SoftwareKeyboardController
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.net.NetworkKind
import to.pubky.maps.offline.AreaBounds
import to.pubky.maps.offline.OfflineMap
import to.pubky.maps.offline.OfflineMapStatus
import to.pubky.maps.offline.OfflineMapsScreen
import to.pubky.maps.offline.OfflineMapsState
import to.pubky.maps.offline.RegionPageScreen
import to.pubky.maps.offline.regions.DownloadPhase
import to.pubky.maps.offline.regions.RegionActions
import to.pubky.maps.offline.regions.RegionDownload
import to.pubky.maps.offline.regions.RegionsState
import to.pubky.maps.offline.regions.RegionsUi
import to.pubky.maps.ui.PubkyMapsTheme

private const val PHONE_LIGHT = "w412dp-h915dp-notnight-mdpi"
private const val PHONE_DARK = "w412dp-h915dp-night-mdpi"
private const val TABLET_LIGHT = "w1280dp-h800dp-notnight-mdpi"
private const val TABLET_DARK = "w1280dp-h800dp-night-mdpi"

/** A phone tall enough for the whole page of rows at the largest font. */
private const val TALL_PHONE_LIGHT = "w412dp-h2200dp-notnight-mdpi"
private const val TALL_PHONE_DARK = "w412dp-h2200dp-night-mdpi"

/** A tablet tall enough for the whole page, as the phone above. */
private const val TALL_TABLET_LIGHT = "w1280dp-h2200dp-notnight-mdpi"

/**
 * The pages of regions: screenshots of a page with a row in every state (phone and tablet, light and
 * dark, and the largest font), of the search and of the two questions, and what each row's tap, end
 * control and menu do. The Compose clock is stopped for the screenshots: the ring of a download being
 * checked turns without end.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class RegionsScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private val actions =
        RegionActions(
            onDownload = { id, any -> calls += "download $id $any" },
            onDownloadAll = { id, any -> calls += "downloadAll $id $any" },
            onUpdate = { id, any -> calls += "update $id $any" },
            onUpdateAll = { any -> calls += "updateAll $any" },
            onPause = { calls += "pause $it" },
            onResume = { calls += "resume $it" },
            onDownloadNow = { calls += "downloadNow $it" },
            onCancel = { calls += "cancel $it" },
            onDelete = { calls += "delete $it" },
            onShow = { calls += "show $it" },
            onOpen = { calls += "open $it" },
            onWifiOnlyChange = { calls += "wifiOnly $it" },
            onRemovableChange = { calls += "removable $it" },
            onRetryList = { calls += "retry" },
        )
    private val messages = MutableSharedFlow<String>(extraBufferCapacity = 1)

    private fun ui(
        phone: RegionsState = RegionFixtures.everyState,
        network: NetworkKind = NetworkKind.Unmetered,
        wifiOnly: Boolean = true,
    ) = RegionsUi(RegionFixtures.catalog, phone, network, wifiOnly)

    private val areas =
        OfflineMapsState.Ready(
            listOf(
                OfflineMap(
                    "c",
                    "Zürich",
                    DOWNLOADED_DEC_2026,
                    OfflineMapStatus.Ready,
                    18_400_000,
                    bounds = AreaBounds(8.448, 47.32, 8.625, 47.435),
                ),
                OfflineMap("b", "Lugano", 2, OfflineMapStatus.Paused(64), 9_100_000),
            ),
        )

    @Composable
    private fun Europe(ui: RegionsUi) = RegionPageScreen("europe", ui, actions, onBack = { calls += "back" }, messages = messages)

    @Composable
    private fun Root(
        ui: RegionsUi,
        state: OfflineMapsState = areas,
    ) = OfflineMapsScreen(
        state,
        onDownloadArea = { calls += "picker" },
        onResume = { calls += "resumeArea $it" },
        onDelete = { calls += "deleteArea $it" },
        onBack = { calls += "back" },
        onPause = { calls += "pauseArea $it" },
        onShow = { calls += "showArea $it" },
        regions = ui,
        regionActions = actions,
        messages = messages,
    )

    private fun show(
        fontScale: Float = 1f,
        content: @Composable () -> Unit,
    ) {
        compose.setContent {
            PubkyMapsTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) { content() }
            }
        }
    }

    /** With the clock stopped, a moment into the page: the ring that turns is drawn where it is then. */
    private fun capture(
        name: String,
        fontScale: Float = 1f,
        content: @Composable () -> Unit,
    ) {
        compose.mainClock.autoAdvance = false
        show(fontScale, content)
        compose.mainClock.advanceTimeBy(1_000)
        compose.onRoot().captureRoboImage("screenshots/$name.png")
    }

    // A page with a row in every state.

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun statesPhoneLight() = capture("offline-regions-phone-light") { Europe(ui(RegionFixtures.withChecking)) }

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun statesPhoneDark() = capture("offline-regions-phone-dark") { Europe(ui(RegionFixtures.withChecking)) }

    @Test
    @Config(qualifiers = TABLET_LIGHT)
    fun statesTabletLight() = capture("offline-regions-tablet-light") { Europe(ui(RegionFixtures.withChecking)) }

    @Test
    @Config(qualifiers = TABLET_DARK)
    fun statesTabletDark() = capture("offline-regions-tablet-dark") { Europe(ui(RegionFixtures.withChecking)) }

    @Test
    @Config(qualifiers = TALL_PHONE_LIGHT)
    fun statesLargeFontPhoneLight() =
        capture("offline-regions-large-font-phone-light", fontScale = 2f) { Europe(ui(RegionFixtures.withChecking)) }

    // "On this phone" with every state, over the custom areas.

    @Test
    @Config(qualifiers = TALL_PHONE_LIGHT)
    fun onThisPhoneEveryStateLight() = capture("offline-maps-every-state-phone-light") { Root(ui(RegionFixtures.withChecking)) }

    @Test
    @Config(qualifiers = TALL_PHONE_DARK)
    fun onThisPhoneEveryStateDark() = capture("offline-maps-every-state-phone-dark") { Root(ui(RegionFixtures.withChecking)) }

    @Test
    @Config(qualifiers = TALL_TABLET_LIGHT)
    fun onThisPhoneEveryStateTablet() = capture("offline-maps-every-state-tablet-light") { Root(ui(RegionFixtures.withChecking)) }

    @Test
    @Config(qualifiers = TALL_PHONE_LIGHT)
    fun onThisPhoneEveryStateLargeFont() =
        capture("offline-maps-every-state-large-font-phone-light", fontScale = 2f) { Root(ui(RegionFixtures.withChecking)) }

    // Search.

    private fun search(
        name: String,
        fontScale: Float = 1f,
    ) {
        show(fontScale = fontScale) { Root(ui()) }
        compose.onNodeWithContentDescription("Search regions").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("b")
        compose.onNodeWithText("Bayern").assertExists()
        compose.mainClock.autoAdvance = false
        compose.onRoot().captureRoboImage("screenshots/$name.png")
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun searchPhoneLight() = search("offline-regions-search-phone-light")

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun searchPhoneDark() = search("offline-regions-search-phone-dark")

    @Test
    @Config(qualifiers = TABLET_LIGHT)
    fun searchTabletLight() = search("offline-regions-search-tablet-light")

    @Test
    @Config(qualifiers = TABLET_DARK)
    fun searchTabletDark() = search("offline-regions-search-tablet-dark")

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun searchLargeFontPhoneLight() = search("offline-regions-search-large-font-phone-light", fontScale = 2f)

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun searchFindsRegionsByNameWithTheirCountryAndBackClosesIt() {
        var keyboardShows = 0
        var keyboardHides = 0
        val keyboard =
            object : SoftwareKeyboardController {
                override fun show() {
                    keyboardShows++
                }

                override fun hide() {
                    keyboardHides++
                }
            }
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(LocalSoftwareKeyboardController provides keyboard) {
                    Root(ui())
                }
            }
        }
        compose.onNodeWithContentDescription("Search regions").performClick()
        // The page's own rows give way to the results; TalkBack reads only the field's label, not the hint too.
        compose.onNodeWithText("Download on Wi-Fi only").assertDoesNotExist()
        compose.onNodeWithText("Search regions").assertDoesNotExist()
        compose.onNodeWithContentDescription("Clear search").assertDoesNotExist()
        val field = compose.onNodeWithContentDescription("Search regions by name")
        assertTrue(field.getUnclippedBoundsInRoot().let { it.bottom - it.top } >= 48.dp)
        assertEquals(ImeAction.Search, field.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ImeAction))
        field.performTextInput("ber")
        compose.onNodeWithText("Berlin").assertExists()
        // A result names its country.
        compose.onNodeWithText("Germany\u00A0· ", substring = true).assertExists()
        compose.onNodeWithText("Bayern").assertDoesNotExist()
        compose.onNodeWithContentDescription("Clear search").assertHasClickAction()
        compose.onNode(hasSetTextAction()).performTextInput("zzz")
        compose.onNodeWithText("No region is called “berzzz”.").assertExists()
        // Pressing Search on the keyboard clears focus and hides the keyboard while leaving the live results open.
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.onNode(hasSetTextAction()).assertIsNotFocused()
        assertEquals(1, keyboardHides)
        // Clear removes the query, restores focus and reopens the keyboard, and drops the clear icon until typed again.
        val showsBeforeClear = keyboardShows
        compose.onNodeWithContentDescription("Clear search").performClick()
        compose.onNodeWithContentDescription("Clear search").assertDoesNotExist()
        compose.onNodeWithText("Download on Wi-Fi only").assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertIsFocused()
        assertEquals(showsBeforeClear + 1, keyboardShows)
        compose.onNode(hasSetTextAction()).performTextInput("sw")
        compose.onNodeWithText("Switzerland").assertExists()
        // Back leaves the search first, not the page.
        compose.onNodeWithContentDescription("Close search").performClick()
        compose.onNodeWithText("Download on Wi-Fi only").assertExists()
        assertTrue(calls.isEmpty())
        compose.onNodeWithContentDescription("Back").performClick()
        assertEquals(listOf("back"), calls)
    }

    // The two questions: dialogs are windows of their own, so the whole screen is captured.

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun onMobileDataADownloadAsksFirst() {
        show { Europe(ui(network = NetworkKind.Metered)) }
        compose.onNodeWithContentDescription("Download Sweden").performClick()
        compose.onNodeWithText("Download on mobile data?").assertExists()
        compose.onNodeWithText("Sweden is 1.2\u00A0GB. Wait for Wi-Fi, or download now on mobile data.").assertExists()
        captureScreenRoboImage("screenshots/offline-regions-ask-phone-light.png")
        assertTrue(calls.isEmpty())
        compose.onNodeWithText("Wait for Wi-Fi").performClick()
        assertEquals(listOf("download sweden false"), calls)
        compose.onNodeWithText("Download on mobile data?").assertDoesNotExist()
        // The row's tap asks the same; "Download now" downloads on mobile data.
        compose.onNodeWithText("Sweden").performClick()
        compose.onNodeWithText("Download now").performClick()
        assertEquals(listOf("download sweden false", "download sweden true"), calls)
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun onWifiOrWithTheSwitchOffADownloadStartsAtOnce() {
        show { Europe(ui()) }
        compose.onNodeWithContentDescription("Download Sweden").performClick()
        assertEquals(listOf("download sweden false"), calls)
        compose.onNodeWithText("Download on mobile data?").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun onMobileDataWithTheSwitchOffADownloadStartsAtOnce() {
        show { Europe(ui(network = NetworkKind.Metered, wifiOnly = false)) }
        compose.onNodeWithText("Sweden").performClick()
        assertEquals(listOf("download sweden false"), calls)
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun deleteAsksFirst() {
        show { Europe(ui()) }
        compose.onNodeWithContentDescription("More for Liechtenstein").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Delete Liechtenstein?").assertExists()
        captureScreenRoboImage("screenshots/offline-regions-delete-phone-light.png")
        assertTrue(calls.isEmpty())
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(calls.isEmpty())
        compose.onNodeWithContentDescription("More for Liechtenstein").performClick()
        compose.onNodeWithText("Delete").performClick()
        // The dialog's own Delete.
        compose
            .onNode(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.Text,
                    listOf(
                        androidx.compose.ui.text
                            .AnnotatedString("Delete"),
                    ),
                ) and
                    hasClick(),
            ).performClick()
        assertEquals(listOf("delete liechtenstein"), calls)
    }

    private fun hasClick() = SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)

    // What each row does.

    private fun clickLabel(text: String): String? =
        compose
            .onNodeWithText(text)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsActions.OnClick)
            ?.label

    private fun stateOf(text: String): String? =
        compose
            .onNodeWithText(text)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.StateDescription)

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun aRegionOnThePhoneShowsOnTheMapAndItsMenuOffersTheRest() {
        show { Europe(ui()) }
        assertEquals("Show on map", clickLabel("Liechtenstein"))
        assertEquals("On this phone", stateOf("Liechtenstein"))
        compose.onNodeWithText("Liechtenstein").performClick()
        assertEquals(listOf("show liechtenstein"), calls)
        compose.onNodeWithContentDescription("More for Liechtenstein").performClick()
        compose.onNodeWithText("Show on map").performClick()
        assertEquals(listOf("show liechtenstein", "show liechtenstein"), calls)
        // A region with no update offers none.
        compose.onNodeWithContentDescription("More for Liechtenstein").performClick()
        compose.onNodeWithText("Update").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun aRegionWithAnUpdateOffersItInItsMenu() {
        show { Europe(ui()) }
        compose.onNodeWithText("Update\u00A0· 351\u00A0MB").assertExists()
        compose.onNodeWithContentDescription("More for Switzerland").performClick()
        compose.onNodeWithText("Update").performClick()
        assertEquals(listOf("update switzerland false"), calls)
        compose.onNodeWithText("Switzerland").performClick()
        assertEquals(listOf("update switzerland false", "show switzerland"), calls)
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun aDownloadPausesAtItsRingAndItsRowOpensTheMenu() {
        show { Europe(ui()) }
        assertEquals("Downloading", stateOf("Austria"))
        compose.onNodeWithText("248 of 604\u00A0MB").assertExists()
        compose.onNodeWithContentDescription("Pause the download of Austria").performClick()
        assertEquals("Options", clickLabel("Austria"))
        compose.onNodeWithText("Austria").performClick()
        compose.onNodeWithText("Pause").performClick()
        compose.onNodeWithText("Austria").performClick()
        compose.onNodeWithText("Cancel download").performClick()
        assertEquals(listOf("pause austria", "pause austria", "cancel austria"), calls)
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun aPausedDownloadResumesAtItsRing() {
        show { Europe(ui()) }
        compose.onNodeWithText("Paused\u00A0· 202 of 316\u00A0MB").assertExists()
        compose.onNodeWithContentDescription("Resume the download of Belgium").performClick()
        compose.onNodeWithText("Belgium").performClick()
        compose.onNodeWithText("Resume").performClick()
        assertEquals(listOf("resume belgium", "resume belgium"), calls)
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun whatWaitsForWifiCanDownloadNowAndWhatWaitsForAConnectionCannot() {
        show { Europe(ui()) }
        compose.onNodeWithText("Waits for Wi-Fi\u00A0· 291\u00A0MB").assertExists()
        compose.onNodeWithText("Denmark").performClick()
        compose.onNodeWithText("Download now").performClick()
        assertEquals(listOf("downloadNow denmark"), calls)
        compose.onNodeWithText("Waits for a connection\u00A0· 50\u00A0MB").assertExists()
        compose.onNodeWithText("Iceland").performClick()
        compose.onNodeWithText("Download now").assertDoesNotExist()
        compose.onNodeWithText("Cancel download").performClick()
        compose.onNodeWithContentDescription("Cancel the download of Iceland").performClick()
        assertEquals(listOf("downloadNow denmark", "cancel iceland", "cancel iceland"), calls)
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun aFailedDownloadSaysWhyAndTriesAgain() {
        show { Europe(ui()) }
        compose.onNodeWithText("Failed: The file is no longer on the server.").assertExists()
        compose.onNodeWithContentDescription("Try again to download Luxembourg").performClick()
        compose.onNodeWithText("Luxembourg").performClick()
        compose.onNodeWithText("Try again").performClick()
        compose.onNodeWithText("Luxembourg").performClick()
        compose.onNodeWithText("Cancel download").performClick()
        assertEquals(listOf("resume luxembourg", "resume luxembourg", "cancel luxembourg"), calls)
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun aRegionWhoseUpdateFailedKeepsShowOnMapAndDelete() {
        val failedUpdate =
            RegionFixtures.everyState.copy(
                downloads =
                    listOf(
                        RegionDownload(RegionFixtures.pack("liechtenstein"), DownloadPhase.Failed("The server is busy."), 0, auto = true),
                    ),
            )
        show { Europe(ui(failedUpdate)) }
        compose.onNodeWithText("Update failed: The server is busy.").assertExists()
        compose.onNodeWithText("Liechtenstein").performClick()
        compose.onNodeWithContentDescription("More for Liechtenstein").performClick()
        compose.onNodeWithText("Try the update again").performClick()
        compose.onNodeWithContentDescription("More for Liechtenstein").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Delete Liechtenstein?").assertExists()
        assertEquals(listOf("show liechtenstein", "resume liechtenstein"), calls)
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun aDownloadBeingCheckedTakesNoTap() {
        compose.mainClock.autoAdvance = false
        show { Europe(ui(RegionFixtures.withChecking)) }
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Checking the download…").assertExists()
        compose.onNodeWithText("Albania").assertHasNoClickAction()
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun aCountryWithPartsOpensItsPage() {
        show { Europe(ui()) }
        compose.onNodeWithText("1 of 3 on this phone\u00A0· 718\u00A0MB").assertExists()
        assertEquals("Open", clickLabel("Germany"))
        compose.onNodeWithText("Germany").performClick()
        assertEquals(listOf("open germany"), calls)
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun aCountrysPageOffersDownloadAllInItsMenu() {
        show { RegionPageScreen("germany", ui(), actions, onBack = {}) }
        compose.onNodeWithText("Bayern").assertHasClickAction()
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Download all\u00A0· 2 regions\u00A0· 655\u00A0MB").assertExists()
        captureScreenRoboImage("screenshots/offline-regions-download-all-phone-light.png")
        compose.onNodeWithText("Download all\u00A0· 2 regions\u00A0· 655\u00A0MB").performClick()
        assertEquals(listOf("downloadAll germany false"), calls)
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun downloadAllAsksOnMobileDataToo() {
        show { RegionPageScreen("germany", ui(network = NetworkKind.Metered), actions, onBack = {}) }
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Download all\u00A0· 2 regions\u00A0· 655\u00A0MB").performClick()
        compose.onNodeWithText("Germany is 655\u00A0MB. Wait for Wi-Fi, or download now on mobile data.").assertExists()
        compose.onNodeWithText("Download now").performClick()
        assertEquals(listOf("downloadAll germany true"), calls)
    }

    // Offline maps: the switches, "On this phone", the custom areas and the picker.

    @Test
    @Config(qualifiers = TALL_PHONE_LIGHT)
    fun theSquareAreasStayListedAsCustomAreasAndKeepWorking() {
        show { Root(ui(RegionFixtures.some)) }
        // The total counts the regions, the world's map and the areas.
        compose.onNodeWithText("On this phone\u00A0· 421\u00A0MB").assertExists()
        compose.onNodeWithText("Custom areas").assertExists()
        // An area's row is a region's row: its size once, and one control at its end.
        compose.onNodeWithText("18.4\u00A0MB", substring = true).assertExists()
        compose.onNodeWithText("Zürich").performClick()
        compose.onNodeWithContentDescription("Resume the download of Lugano").performClick()
        compose.onNodeWithText("Lugano").performClick()
        compose.onNodeWithText("Cancel download").assertExists()
        // The picker is the page's last row.
        compose.onNodeWithText("Frame a small area on the map (up to 50 MB)").assertExists()
        compose.onNodeWithText("Custom area").performClick()
        assertEquals(listOf("showArea c", "resumeArea b", "picker"), calls)
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun withoutCustomAreasTheirTitleIsNotShown() {
        show { Root(ui(RegionFixtures.some), OfflineMapsState.Ready(emptyList())) }
        compose.onNodeWithText("Custom areas").assertDoesNotExist()
        compose.onNodeWithText("Custom area").assertExists()
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun theWifiSwitchAndUpdateAll() {
        show { Root(ui(RegionFixtures.some)) }
        compose.onNodeWithText("Download on Wi-Fi only").performClick()
        compose.onNodeWithText("Update all\u00A0· 351\u00A0MB").performClick()
        assertEquals(listOf("wifiOnly false", "updateAll false"), calls)
        // The regions on the phone name their country.
        compose.onNodeWithText("Europe\u00A0· 4.3\u00A0MB\u00A0· October 2026").assertExists()
        // The continents open their pages.
        compose.onNodeWithText("2 of 12 on this phone\u00A0· 3.6\u00A0GB").assertExists()
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun aDownloadThatDoesNotFitSaysSoInASnackbar() {
        show { Root(ui(RegionFixtures.some)) }
        messages.tryEmit("Sweden needs 1.2\u00A0GB, and this phone has 640\u00A0MB free.")
        compose.onNodeWithText("Sweden needs 1.2\u00A0GB, and this phone has 640\u00A0MB free.").assertExists()
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun withoutAListThePageOffersToAskAgain() {
        val missing =
            ui(
                RegionsState(loaded = true),
            ).copy(
                catalog =
                    to.pubky.maps.offline.regions.CatalogState(
                        loaded = true,
                        problem = "The list of regions could not be fetched. Check your connection.",
                    ),
            )
        show { Root(missing, OfflineMapsState.Ready(emptyList())) }
        compose.onNodeWithText("The list of regions could not be fetched. Check your connection.").assertExists()
        // No list, no search.
        compose.onNodeWithContentDescription("Search regions").assertDoesNotExist()
        compose.onNodeWithText("Try again").performClick()
        assertEquals(listOf("retry"), calls)
    }
}
