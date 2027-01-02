package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapTheme
import to.pubky.maps.config.MapType
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.FORAGING_LAYER_NOTE
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.place.CellRegionLookup
import to.pubky.maps.place.ForagingCell
import to.pubky.maps.place.ForagingForecast
import to.pubky.maps.place.ForagingRating
import to.pubky.maps.place.ForagingRegion
import to.pubky.maps.place.ForagingSpecies
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.SpeciesForecast
import to.pubky.maps.routing.EmissionZone
import to.pubky.maps.routing.EmissionZoneMapCompliance
import to.pubky.maps.routing.EmissionZoneSeverity
import to.pubky.maps.routing.LocalRouteOptions
import to.pubky.maps.routing.MapEmissionZoneDetail
import to.pubky.maps.routing.RouteEmissionZoneDetail
import to.pubky.maps.routing.RouteOptions
import to.pubky.maps.routing.ZoneCrossing
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SHEET_HANDLE
import to.pubky.maps.ui.SheetStop
import kotlin.time.Instant

/**
 * The map's layers: a panel over the bottom half of the map with no shade, so the map above shows
 * what a switch does and moves under a finger, with **Map type** (three little maps, one picked) and
 * **On the map** / **Highlight places** (one toggle per layer); a drag up shows the rest, and Back, a
 * drag down or the handle's Close closes it. Without a connection or in Offline mode what needs one
 * is greyed out with one line why; a layer whose servers do not answer is named with Try again.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
@OptIn(ExperimentalRoborazziApi::class)
class MapLayersTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var type by mutableStateOf(MapType.Default)
    private var details by mutableStateOf(MapLayerChoice.DEFAULT_DETAILS)
    private var usable by mutableStateOf(true)
    private var activeTheme by mutableStateOf<MapTheme?>(null)
    private var openedThemes = mutableListOf<MapTheme>()
    private var hasEmissionClass by mutableStateOf(false)
    private var emissionZone by mutableStateOf<MapEmissionZoneDetail?>(null)
    private var openedMyVehicle = 0
    private var unreachable by mutableStateOf(emptyList<String>())
    private var bitcoinNeedsList by mutableStateOf(false)
    private val changes = mutableListOf<String>()
    private var retries = 0
    private val snackbars = SnackbarHostState()
    private var searchState by mutableStateOf(SearchState())
    private var foragingCell by mutableStateOf<ForagingForecast?>(null)
    private var foragingRegion by mutableStateOf<CellRegionLookup?>(null)
    private var mushroomPickingBans by mutableStateOf(true)
    private var openedMushroomPickingBans = 0
    private var foragingNow by mutableStateOf<Instant?>(null)
    private var placePage by mutableStateOf<PlacePageSlot?>(null)
    private val mapDataShown = mutableStateOf(false)

    /** How far a finger moved the map, in px. */
    private var mapDragged = 0f

    private fun show(
        layers: Boolean = true,
        restoration: StateRestorationTester? = null,
    ) {
        val content: @androidx.compose.runtime.Composable () -> Unit = {
            CompositionLocalProvider(
                LocalRouteOptions provides
                    RouteOptions(
                        vehicle = to.pubky.maps.config.VehicleProfile.Default,
                        onVehicleChange = {},
                        onOpenMyVehicle = { openedMyVehicle++ },
                    ),
            ) {
                PubkyMapsTheme {
                    PlaceholderMap(
                        mapModifier = Modifier.pointerInput(Unit) { detectDragGestures { _, drag -> mapDragged += drag.getDistance() } },
                        snackbarHostState = snackbars,
                        foragingCell = foragingCell,
                        foragingRegion = foragingRegion,
                        mushroomPickingBans = mushroomPickingBans,
                        onOpenMushroomPickingBans = { openedMushroomPickingBans++ },
                        foragingNow = foragingNow,
                        onCloseForagingCell = { foragingCell = null },
                        emissionZone = emissionZone,
                        onCloseEmissionZone = { emissionZone = null },
                        placePage = placePage,
                        mapDataShown = mapDataShown,
                        search = MapSearch(searchState, recents = emptyList(), userLocation = null, actions = SearchActions()),
                        layers =
                            if (layers) {
                                MapLayersUi(
                                    choice = MapLayerChoice(type, details, usable),
                                    onMapTypeChange = {
                                        changes += "type ${it.key}"
                                        type = it
                                    },
                                    onDetailChange = { detail, on ->
                                        changes += "${detail.key} $on"
                                        details = if (on) details + detail else details - detail
                                    },
                                    unreachable = unreachable,
                                    onRetry = { retries++ },
                                    bitcoinNeedsList = bitcoinNeedsList,
                                    hasEmissionClass = hasEmissionClass,
                                    activeTheme = activeTheme,
                                    onOpenTheme = { theme ->
                                        openedThemes += theme
                                        activeTheme = theme
                                    },
                                )
                            } else {
                                null
                            },
                    )
                }
            }
        }
        if (restoration != null) restoration.setContent(content) else compose.setContent(content)
    }

    private fun openLayers() {
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
    }

    private fun detail(name: String) = compose.onNode(isToggleable() and hasText(name))

    private fun theme(name: String) = compose.onNode(inPanel and hasClickAction() and hasText(name))

    private fun mapType(name: String) = compose.onNode(isSelectable() and hasText(name))

    private val inPanel = hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Map layers"))

    /** The tap targets inside the open panel: every node TalkBack or a finger can click. */
    private fun tapTargets(): List<String> =
        compose
            .onAllNodes(hasClickAction() and inPanel)
            .fetchSemanticsNodes()
            .filter { it.boundsInRoot.height > 0f && it.boundsInRoot.width > 0f }
            .map { node ->
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
                    ?: node.config
                        .getOrNull(SemanticsProperties.Text)
                        ?.joinToString()
                        .orEmpty()
            }

    @Test
    fun thePanelHasTheMapTypesAndADetailPerLayerEachATapTarget() {
        show()
        compose.onNodeWithText("Map layers").assertDoesNotExist()
        openLayers()
        expandPanel()
        compose.onNodeWithText("Map type").assertIsDisplayed()
        compose.onNodeWithText("On the map").assertIsDisplayed()
        compose.onNodeWithText("Highlight places").assertIsDisplayed()
        compose.onNodeWithText("Themes").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Offline mode").assertDoesNotExist()
        compose.onNodeWithText("Trail conditions").assertDoesNotExist()
        compose.onNodeWithText("Foraging").assertDoesNotExist()
        compose.onNodeWithText("Emission zones").assertDoesNotExist()
        val visibleDetails = MapDetail.entries.filter { it.inLayersPanel && it != MapDetail.EmissionZones }
        assertEquals(
            // The handle steps the panel between half the screen and its top.
            listOf(SHEET_HANDLE, "Default", "Terrain", "Satellite") +
                visibleDetails.map { it.title } +
                MapTheme.entries.map { it.title },
            tapTargets(),
        )
        for (name in listOf("Default", "Terrain", "Satellite")) mapType(name).assertTouchTargetAtLeast48Dp()
        for (layer in visibleDetails) detail(layer.title).assertTouchTargetAtLeast48Dp()
        for (item in MapTheme.entries) theme(item.title).assertTouchTargetAtLeast48Dp()
    }

    @Test
    fun natureThemeShowsInThemesOpensThemeAndReflectsPinnedState() {
        show()
        openLayers()
        detail("Foraging").assertDoesNotExist()
        theme("Nature").performScrollTo().assertIsDisplayed()

        // Tapping Nature closes Layers and opens the Nature theme.
        theme("Nature").performClick()
        compose.waitForIdle()
        assertEquals(listOf(MapTheme.Nature), openedThemes)
        panel().assertDoesNotExist()

        // Reopening Layers while Nature is active shows "Open"; pinning shows "Pinned" when closed.
        openLayers()
        theme("Nature").performScrollTo().assertIsDisplayed().assert(stateIs("Open"))
        closeByTheHandle()

        activeTheme = null
        details = details + MapDetail.Foraging
        openLayers()
        theme("Nature").performScrollTo().assertIsDisplayed().assert(stateIs("Pinned"))
    }

    @Test
    fun emissionZonesShowsOnlyWhenVehicleHasEmissionClassOrAlreadyOn() {
        show()
        openLayers()
        detail("Emission zones").assertDoesNotExist()

        hasEmissionClass = true
        compose.waitForIdle()
        detail("Emission zones").performScrollTo().assertIsDisplayed().assertIsOff()

        hasEmissionClass = false
        compose.waitForIdle()
        detail("Emission zones").assertDoesNotExist()

        closeByTheHandle()
        details = details + MapDetail.EmissionZones
        openLayers()
        detail("Emission zones").performScrollTo().assertIsDisplayed().assertIsOn()

        // Turning Emission zones off while no emission class is set keeps the tile until closed.
        detail("Emission zones").performClick()
        detail("Emission zones").assertIsDisplayed().assertIsOff()
        closeByTheHandle()
        openLayers()
        detail("Emission zones").assertDoesNotExist()
    }

    @Test
    fun emissionZonesTileScreenshotsLight() {
        hasEmissionClass = true
        details = details + MapDetail.EmissionZones
        show()
        openLayers()
        detail("Emission zones").performScrollTo().assertIsDisplayed().assertIsOn()
        captureScreenRoboImage("screenshots/map-layers-emission-zones-phone-light.png")
    }

    @Test
    @Config(qualifiers = "+night")
    fun emissionZonesTileScreenshotsDark() {
        hasEmissionClass = true
        details = details + MapDetail.EmissionZones
        show()
        openLayers()
        detail("Emission zones").performScrollTo().assertIsDisplayed().assertIsOn()
        captureScreenRoboImage("screenshots/map-layers-emission-zones-phone-dark.png")
    }

    @Test
    fun tappingEmissionZoneOnMapOpensRuleDialogWithoutRouteCrossingSentence() {
        val munich =
            EmissionZone(
                id = "osm:r4016166",
                country = "DE",
                name = "Umweltzone München",
                dieselMinEuro = 5,
                sticker = "de_green",
                hours = "24/7",
                source = "Umweltbundesamt + OpenStreetMap",
                checkedDate = "2026-12-29",
                url = "https://stadt.muenchen.de/infos/umweltzone-muenchen.html",
                ruleNote = "Green sticker required; diesel Euro 5 or better",
            )
        show()
        emissionZone =
            MapEmissionZoneDetail(
                zone = munich,
                compliance = EmissionZoneMapCompliance.Blocked,
                detail =
                    RouteEmissionZoneDetail(
                        zone = munich,
                        shortName = "Munich",
                        crossing = ZoneCrossing.Crosses,
                        severity = EmissionZoneSeverity.Blocked,
                        ruleText = "Diesel below Euro 5 not allowed",
                        hoursText = "24/7",
                        outOfHours = false,
                        needsEmissionClassAction = true,
                    ),
            )
        compose.waitForIdle()

        compose.onNodeWithText("Umweltzone München").assertIsDisplayed()
        compose.onNodeWithText("Diesel below Euro 5 not allowed").assertIsDisplayed()
        compose.onNodeWithText("Route crosses this zone.").assertDoesNotExist()
        compose.onNodeWithText("Active hours: 24/7").assertIsDisplayed()
        compose.onNodeWithText("Source: Umweltbundesamt + OpenStreetMap\u00A0· checked 2026-12-29").assertIsDisplayed()
        captureScreenRoboImage("screenshots/map-emission-zone-dialog-phone-light.png")
        compose.onNodeWithText("My vehicle").performClick()
        assertEquals(1, openedMyVehicle)
        assertEquals(null, emissionZone)
    }

    @Test
    fun tappedMapEmissionZoneOutOfHoursSaysNowInsteadOfForThisDrive() {
        val milan =
            EmissionZone(
                id = "osm:r99",
                country = "IT",
                name = "Area B",
                hours = "Mo-Fr 07:30-19:30",
                source = "OpenStreetMap",
                checkedDate = "2026-12-29",
                ruleNote = "Diesel Euro 5 or better",
            )
        show()
        emissionZone =
            MapEmissionZoneDetail(
                zone = milan,
                compliance = EmissionZoneMapCompliance.CheckOrNote,
                detail =
                    RouteEmissionZoneDetail(
                        zone = milan,
                        shortName = "Milan Area B",
                        crossing = ZoneCrossing.Crosses,
                        severity = EmissionZoneSeverity.Note,
                        ruleText = "Diesel Euro 5 or better",
                        hoursText = "Mo-Fr 07:30-19:30",
                        outOfHours = true,
                        needsEmissionClassAction = false,
                    ),
            )
        compose.waitForIdle()
        compose.onNodeWithText("Active hours: Mo-Fr 07:30-19:30 (outside active hours now)").assertIsDisplayed()
        compose.onNodeWithText("Active hours: Mo-Fr 07:30-19:30 (outside active hours for this drive)").assertDoesNotExist()
    }

    @Test
    fun aMapTypeIsPickedOneAtATime() {
        show()
        openLayers()
        mapType("Default").assertIsSelected()
        mapType("Terrain").assertIsNotSelected().performClick()
        mapType("Terrain").assertIsSelected()
        mapType("Default").assertIsNotSelected()
        mapType("Satellite").performClick()
        mapType("Satellite").assertIsSelected()
        mapType("Terrain").assertIsNotSelected()
        assertEquals(listOf("type terrain", "type satellite"), changes)
    }

    @Test
    fun eachDetailSwitchesOnAndOffAndPubkyPlacesAndBookmarksStartOn() {
        show()
        openLayers()
        detail("Pubky places").assertIsOn()
        detail("Bookmarks").assertIsOn()
        val off =
            listOf(
                "Street view",
                "Transit",
                "Cycling",
                "Hiking",
                "Bitcoin",
                "Vegan",
                "Wheelchair access",
                "Outdoor essentials",
                "Motorhomes",
            )
        for (name in off) {
            detail(name).assertIsOff()
        }
        detail("Hiking").performClick()
        detail("Hiking").assertIsOn()
        detail("Pubky places").performClick()
        detail("Pubky places").assertIsOff()
        detail("Hiking").performClick()
        assertEquals(listOf("hiking true", "pubky_places false", "hiking false"), changes)
    }

    @Test
    fun talkBackReadsMapTypesAsRadioButtonsDetailsAsSwitchesAndThePanelByItsTitle() {
        show()
        openLayers()
        expandPanel()
        mapType("Terrain").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
        detail("Hiking").assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Map layers")).assertIsDisplayed()
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading) and hasText("Map type")).assertIsDisplayed()
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading) and hasText("On the map")).assertIsDisplayed()
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading) and hasText("Highlight places")).assertIsDisplayed()
        // Its handle closes it, for TalkBack too.
        assertTrue(handleActions().contains("Close"))
        // TalkBack has the panel to itself: the map's controls behind it are out of its reach.
        for (control in listOf("You", "Map layers", "Show my location")) {
            compose.onNodeWithContentDescription(control).assertDoesNotExist()
        }
        compose.onNodeWithText("Search").assertDoesNotExist()
        closeByTheHandle()
        compose.onNodeWithContentDescription("Show my location").assertIsDisplayed()
    }

    @Test
    fun theLayersButtonSaysWhatIsNotAsTheMapStarts() {
        show()
        compose.onNodeWithContentDescription("Map layers").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        // Pubky places off is not "on": the button names only what was added.
        details = details - MapDetail.PubkyPlaces
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Map layers").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        type = MapType.Terrain
        details = details + MapDetail.Hiking + MapDetail.StreetPhotos
        compose.waitForIdle()
        compose
            .onNodeWithContentDescription("Map layers")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Terrain, Street view, Hiking on"))
    }

    private fun stateIs(state: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state)

    @Test
    fun inOfflineModeWhatNeedsAConnectionIsGreyedOutWithOneLineWhy() {
        type = MapType.Terrain
        details = details + MapDetail.Hiking + MapDetail.Bitcoin
        show()
        openLayers()
        compose.onNodeWithText("Offline mode").assertDoesNotExist()
        compose.onNodeWithText("Greyed-out layers need a connection.").assertDoesNotExist()
        usable = false
        compose.waitForIdle()
        compose.onNodeWithText("Greyed-out layers need a connection.").assertIsDisplayed()
        // TalkBack hears the kept choice and why it is greyed out.
        mapType("Terrain").assertIsNotEnabled().assert(stateIs("Selected, needs a connection"))
        mapType("Satellite").assertIsNotEnabled().assert(stateIs("Not selected, needs a connection"))
        mapType("Default").assertIsEnabled()
        detail("Hiking").assertIsNotEnabled().assert(stateIs("On, needs a connection"))
        for (name in listOf("Street view", "Cycling")) {
            detail(name).assertIsNotEnabled().assert(stateIs("Off, needs a connection"))
        }
        // What the phone holds stays: the Pubky places of the regions, the bookmarks.
        detail("Pubky places").assertIsEnabled()
        detail("Bookmarks").assertIsEnabled()
        // And transit routes & stops from downloaded region packs.
        detail("Transit").assertIsEnabled().assertIsOff()
        // And the places that take bitcoin, drawn from BTC Map's copy on the phone.
        detail("Bitcoin").assertIsEnabled().assertIsOn()
        // And wheelchair access, vegan places and outdoor essentials, drawn from the regions' and areas' kept data.
        detail("Vegan").assertIsEnabled().assertIsOff()
        detail("Wheelchair access").assertIsEnabled().assertIsOff()
        detail("Outdoor essentials").assertIsEnabled().assertIsOff()
        detail("Motorhomes").assertIsEnabled().assertIsOff()
        captureScreenRoboImage("screenshots/map-layers-offline-greyed-phone-light.png")
        detail("Hiking").performClick()
        assertEquals(emptyList<String>(), changes)
    }

    @Test
    fun bitcoinOnWithNoListOnThePhoneAndNoConnectionSaysWhyTheMapShowsNone() {
        details = details + MapDetail.Bitcoin
        usable = false
        show()
        openLayers()
        compose.onNodeWithText("The Bitcoin layer needs a connection once to get its places.").assertDoesNotExist()
        bitcoinNeedsList = true
        compose.waitForIdle()
        compose.onNodeWithText("The Bitcoin layer needs a connection once to get its places.").performScrollTo().assertIsDisplayed()
        // The toggle stays usable: once the list is in, the layer draws it without a connection.
        detail("Bitcoin").assertIsEnabled().assertIsOn()
        captureScreenRoboImage("screenshots/map-layers-bitcoin-needs-list-phone-light.png")
        detail("Bitcoin").performClick()
        assertEquals(listOf("bitcoin false"), changes)
    }

    @Test
    fun theHandleBackAndADragDownCloseThePanel() {
        show()
        openLayers()
        closeByTheHandle()
        compose.onNodeWithText("Map layers").assertDoesNotExist()
        openLayers()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithText("Map layers").assertDoesNotExist()
        openLayers()
        compose.onNodeWithContentDescription(SHEET_HANDLE).performTouchInput { swipeDown(startY = centerY, endY = centerY + 900f) }
        compose.waitForIdle()
        compose.onNodeWithText("Map layers").assertDoesNotExist()
        assertEquals(emptyList<String>(), changes)
    }

    private fun panel() = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Map layers"))

    @Test
    fun thePanelLeavesHalfTheMapInSightWithoutAShadeAndTheMapMovesWhileItIsOpen() {
        show()
        openLayers()
        val screen = compose.onRoot().getUnclippedBoundsInRoot()
        val top = panel().getUnclippedBoundsInRoot().top.value
        assertTrue("the panel's top at $top of ${screen.bottom}", top >= screen.bottom.value * 0.5f - 1f)
        // A drag on the map above the panel moves the map, and the panel stays open: no shade takes it.
        compose.onRoot().performTouchInput { swipeLeft(startX = width * 0.8f, endX = width * 0.2f, durationMillis = 300) }
        compose.waitForIdle()
        assertTrue("the map moved $mapDragged px", mapDragged > 100f)
        panel().assertIsDisplayed()
        // A switch shows on the map above at once: the panel stays where it was.
        detail("Street view").performClick()
        compose.waitForIdle()
        assertEquals(listOf("street_photos true"), changes)
        assertEquals(top, panel().getUnclippedBoundsInRoot().top.value, 1f)
    }

    @Test
    fun aDragUpOnTheHandleShowsTheRestOfTheLayersAndTalkBackCollapsesItAgain() {
        show()
        openLayers()
        val handle = compose.onNodeWithContentDescription(SHEET_HANDLE)
        handle.assert(stateIs("Collapsed"))
        val lowTop = panel().getUnclippedBoundsInRoot().top.value
        handle.performTouchInput { swipeUp(startY = centerY, endY = centerY - 900f) }
        compose.waitForIdle()
        val highTop = panel().getUnclippedBoundsInRoot().top.value
        assertTrue("the panel rose from $lowTop to $highTop", highTop < lowTop - 100f)
        handle.assert(stateIs("Open"))
        detail(MapDetail.entries.last { it.inLayersPanel && it != MapDetail.EmissionZones }.title).performScrollTo().assertIsDisplayed()
        theme("Nature").performScrollTo().assertIsDisplayed()
        val collapse = handle.fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == "Collapse" }
        compose.runOnIdle { collapse.action() }
        compose.waitForIdle()
        assertEquals(lowTop, panel().getUnclippedBoundsInRoot().top.value, 1f)
    }

    @Test
    fun layersNoServerAnswersForAreNamedOnceWithTryAgain() {
        details = details + MapDetail.StreetPhotos + MapDetail.Hiking
        type = MapType.Terrain
        unreachable = listOf("the terrain map", "street-level photos", "the hiking layer")
        show()
        openLayers()
        compose
            .onNodeWithText(
                "Can't reach the terrain map, street-level photos and the hiking layer",
            ).performScrollTo()
            .assertIsDisplayed()
        captureScreenRoboImage("screenshots/map-layers-unreachable-phone-light.png")
        compose.onNodeWithText("Try again").performScrollTo().performClick()
        assertEquals(1, retries)
        unreachable = emptyList()
        compose.waitForIdle()
        compose.onNodeWithText("Try again").assertDoesNotExist()
    }

    @Test
    fun aSnackbarWhileThePanelIsOpenShowsOverItWithinTalkBacksReach() {
        show()
        openLayers()
        compose.runOnIdle { CoroutineScope(Dispatchers.Main).launch { snackbars.showSnackbar("Couldn't share the place") } }
        compose.waitForIdle()
        // One host draws it, in TalkBack's reach: the map's controls under the shade are cleared, so a
        // snackbar left in their host would not be found. It sits over the panel, not behind it.
        compose.onAllNodesWithText("Couldn't share the place").assertCountEquals(1)
        val snackbar = compose.onNodeWithText("Couldn't share the place").assertIsDisplayed().getUnclippedBoundsInRoot()
        val panel = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Map layers")).getUnclippedBoundsInRoot()
        assertTrue(snackbar.bottom <= panel.top)
        captureScreenRoboImage("screenshots/map-layers-snackbar-phone-light.png")
    }

    @Test
    fun aPhonesResultsSheetTakingTheMapClosesThePanelAndKeepsOneSnackbarHost() {
        show()
        openLayers()
        compose.onNodeWithText("Map layers").assertIsDisplayed()
        // As when a phone turns to portrait beside the results panel: the sheet takes the map.
        searchState = SearchState(mode = SearchMode.Results, query = "Cafe", resultsQuery = "Cafe")
        compose.waitForIdle()
        compose.onNodeWithText("Map layers").assertDoesNotExist()
        compose.runOnIdle { CoroutineScope(Dispatchers.Main).launch { snackbars.showSnackbar("Couldn't share the place") } }
        compose.waitForIdle()
        compose.onAllNodesWithText("Couldn't share the place").assertCountEquals(1)
        // Closed, not hidden: it does not come back over the map once the sheet goes.
        searchState = SearchState()
        compose.waitForIdle()
        compose.onNodeWithText("Map layers").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun onAWideScreenTheSearchOpeningInTheSidePanelClosesThePanelAndLayersStillOpenBesideIt() {
        show()
        openLayers()
        // As a tap on the search bar above the unshaded panel: the search opens in the side panel.
        searchState = SearchState(mode = SearchMode.Editing, query = "Ca")
        compose.waitForIdle()
        compose.onNodeWithText("Map layers").assertDoesNotExist()
        // Opened beside a panel that is already there, it stays.
        searchState = SearchState(mode = SearchMode.Results, query = "Cafe", resultsQuery = "Cafe")
        compose.waitForIdle()
        openLayers()
        panel().assertIsDisplayed()
        // Tapping the search field again while results are open closes Layers instead of leaving it beside typing.
        searchState = SearchState(mode = SearchMode.Editing, query = "Cafe", resultsQuery = "Cafe")
        compose.waitForIdle()
        compose.onNodeWithText("Map layers").assertDoesNotExist()
    }

    @Test
    fun aRaisedLayersPanelStaysRaisedAcrossScreenRecreationAndResetsWhenClosed() {
        val restoration = StateRestorationTester(compose)
        show(restoration = restoration)
        openLayers()
        val handle = compose.onNodeWithContentDescription(SHEET_HANDLE)
        handle.assert(stateIs("Collapsed"))
        val lowTop = panel().getUnclippedBoundsInRoot().top.value
        expandPanel()
        handle.assert(stateIs("Open"))
        val highTop = panel().getUnclippedBoundsInRoot().top.value
        assertTrue("the panel rose from $lowTop to $highTop", highTop < lowTop - 100f)

        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        panel().assertIsDisplayed()
        compose.onNodeWithContentDescription(SHEET_HANDLE).assert(stateIs("Open"))
        assertEquals(highTop, panel().getUnclippedBoundsInRoot().top.value, 1f)

        closeByTheHandle()
        openLayers()
        compose.onNodeWithContentDescription(SHEET_HANDLE).assert(stateIs("Collapsed"))
        assertEquals(lowTop, panel().getUnclippedBoundsInRoot().top.value, 1f)

        // Closing externally via Back also resets the raised stop before reopening.
        expandPanel()
        compose.onNodeWithContentDescription(SHEET_HANDLE).assert(stateIs("Open"))
        back()
        panel().assertDoesNotExist()
        openLayers()
        compose.onNodeWithContentDescription(SHEET_HANDLE).assert(stateIs("Collapsed"))
        assertEquals(lowTop, panel().getUnclippedBoundsInRoot().top.value, 1f)
    }

    @Test
    @Config(qualifiers = "w412dp-h1900dp-notnight-mdpi")
    fun aRaisedLayersPanelReturnsToFullWhenContentShrinksBelowHalfAndGrowsAgain() {
        usable = false
        hasEmissionClass = true
        details = details + MapDetail.Bitcoin + MapDetail.Foraging + MapDetail.EmissionZones
        bitcoinNeedsList = true
        unreachable = listOf("street-level photos", "the hiking layer")
        show()
        openLayers()
        val handle = compose.onNodeWithContentDescription(SHEET_HANDLE)
        handle.assert(stateIs("Collapsed"))
        val lowTop = panel().getUnclippedBoundsInRoot().top.value
        expandPanel()
        handle.assert(stateIs("Open"))
        val highTop = panel().getUnclippedBoundsInRoot().top.value
        assertTrue("the panel rose from $lowTop to $highTop", highTop < lowTop - 100f)

        // Content shrinks below half: only one stop remains while short.
        usable = true
        hasEmissionClass = false
        details = MapLayerChoice.DEFAULT_DETAILS
        bitcoinNeedsList = false
        unreachable = emptyList()
        compose.waitForIdle()
        assertFalse(handleActions().contains("Expand"))
        assertFalse(handleActions().contains("Collapse"))

        // Content grows past half again: the panel returns to Full instead of dropping back to half.
        usable = false
        hasEmissionClass = true
        details = details + MapDetail.Bitcoin + MapDetail.Foraging + MapDetail.EmissionZones
        bitcoinNeedsList = true
        unreachable = listOf("street-level photos", "the hiking layer")
        compose.waitForIdle()
        handle.assert(stateIs("Open"))
        assertEquals(highTop, panel().getUnclippedBoundsInRoot().top.value, 1f)

        // Lowered back to half, the same shrink and grow returns to half.
        val collapse = handle.fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == "Collapse" }
        compose.runOnIdle { collapse.action() }
        compose.waitForIdle()
        handle.assert(stateIs("Collapsed"))
        assertEquals(lowTop, panel().getUnclippedBoundsInRoot().top.value, 1f)

        usable = true
        hasEmissionClass = false
        details = MapLayerChoice.DEFAULT_DETAILS
        bitcoinNeedsList = false
        unreachable = emptyList()
        compose.waitForIdle()

        usable = false
        hasEmissionClass = true
        details = details + MapDetail.Bitcoin + MapDetail.Foraging + MapDetail.EmissionZones
        bitcoinNeedsList = true
        unreachable = listOf("street-level photos", "the hiking layer")
        compose.waitForIdle()
        handle.assert(stateIs("Collapsed"))
        assertEquals(lowTop, panel().getUnclippedBoundsInRoot().top.value, 1f)
    }

    @Test
    @Config(qualifiers = "w412dp-h1900dp-notnight-mdpi")
    fun aCancelledCloseDragWithOneOpenStopStaysAtHalfWhenThePanelGrows() {
        show()
        openLayers()
        val handle = compose.onNodeWithContentDescription(SHEET_HANDLE)
        assertFalse(handleActions().contains("Expand"))
        assertFalse(handleActions().contains("Collapse"))

        // Cancelled close drag while the panel has only one open stop.
        handle.performTouchInput { swipeDown(centerY, centerY + 80f, durationMillis = 1000) }
        compose.waitForIdle()
        panel().assertIsDisplayed()

        // Content grows past half: the panel stays at half instead of jumping to Full.
        usable = false
        hasEmissionClass = true
        details = details + MapDetail.Bitcoin + MapDetail.Foraging + MapDetail.EmissionZones
        bitcoinNeedsList = true
        unreachable = listOf("street-level photos", "the hiking layer")
        compose.waitForIdle()
        handle.assert(stateIs("Collapsed"))

        // Dragging all the way down while only one open stop exists still closes the panel.
        usable = true
        hasEmissionClass = false
        details = MapLayerChoice.DEFAULT_DETAILS
        bitcoinNeedsList = false
        unreachable = emptyList()
        compose.waitForIdle()
        assertFalse(handleActions().contains("Expand"))
        handle.performTouchInput { swipeDown(centerY, centerY + 450f, durationMillis = 300) }
        compose.waitForIdle()
        panel().assertDoesNotExist()
    }

    @Test
    fun aPhonesSearchPageTakingTheMapClosesThePanel() {
        show()
        openLayers()
        // As when a phone turns to portrait while its search is being typed beside the map.
        searchState = SearchState(mode = SearchMode.Editing, query = "Ca")
        compose.waitForIdle()
        compose.onNodeWithText("Map layers").assertDoesNotExist()
        searchState = SearchState()
        compose.waitForIdle()
        compose.onNodeWithText("Map layers").assertDoesNotExist()
    }

    @Test
    fun noLayersButtonWhereTheMapHasNoLayers() {
        show(layers = false)
        compose.onNodeWithContentDescription("Map layers").assertDoesNotExist()
        compose.onNodeWithContentDescription("Show my location").assertIsDisplayed()
    }

    @Test
    fun tappingLayersOverAResultsSheetOpensThePanelOverItAndHidesTheSheetFromTalkBack() {
        searchState =
            SearchState(
                mode = SearchMode.Results,
                query = "Cafe",
                resultsQuery = "Cafe",
            )
        show()
        compose.waitForIdle()
        openLayers()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Map layers")).assertIsDisplayed()
        compose.onNodeWithText("Street view").assertIsDisplayed()
        // While Map layers is open over the results sheet, the sheet and its controls are out of TalkBack's reach.
        compose.onNodeWithContentDescription("Show my location").assertDoesNotExist()
        compose.onNodeWithContentDescription("Map layers").assertDoesNotExist()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithText("Map layers").assertDoesNotExist()
        compose.onNodeWithContentDescription("Map layers").assertIsDisplayed()
        compose.onNodeWithContentDescription("Show my location").assertIsDisplayed()
    }

    /** A place's page at its lowest stop, showing the place [uri] (and its composer while [composerOpen]). */
    private fun place(
        uri: String,
        composerOpen: Boolean = false,
    ) = placeSlot(
        PlacePageState(PlaceRef(uri, "Kunsthaus", GeoPoint(47.3702, 8.5486), null, PlaceSource.Pinakes)),
        stop = SheetStop.Lowest,
        shows = uri,
        composerOpen = composerOpen,
        composer = { Text("Write about the place") },
    )

    private fun back() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
    }

    @Test
    fun mapDataTheForagingForecastOrTheComposerOpeningClosesThePanelSoTwoSheetsNeverStack() {
        show()
        openLayers()
        // As the credits chip tapped beside the unshaded panel: Map data opens, and once Back closes it
        // the map is there, not Layers left under it.
        mapDataShown.value = true
        compose.waitForIdle()
        back()
        assertFalse(mapDataShown.value)
        panel().assertDoesNotExist()
        // As a foraging badge tapped on the map above the panel.
        openLayers()
        foragingCell = sampleForagingForecast()
        foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich"))
        foragingNow = Instant.parse("2026-09-15T10:00:00Z")
        compose.waitForIdle()
        back()
        compose.onNodeWithText("Foraging forecast").assertDoesNotExist()
        panel().assertDoesNotExist()
        // Opened over a place's sheet Layers still opens; the place's composer opening closes it.
        placePage = place("osm:node/1")
        compose.waitForIdle()
        openLayers()
        panel().assertIsDisplayed()
        placePage = place("osm:node/1", composerOpen = true)
        compose.waitForIdle()
        panel().assertDoesNotExist()
        assertEquals(emptyList<String>(), changes)
    }

    @Test
    fun anotherPlaceOpeningBesideThePanelClosesItAndTheSamePlaceKeepsIt() {
        placePage = place("osm:node/1")
        show()
        openLayers()
        panel().assertIsDisplayed()
        // The same place given again (the page recomposed) leaves the panel open.
        placePage = place("osm:node/1")
        compose.waitForIdle()
        panel().assertIsDisplayed()
        // As another pin tapped on the map above the unshaded panel: still a place's sheet, another place.
        placePage = place("osm:node/2")
        compose.waitForIdle()
        panel().assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun onAWideScreenAnotherPlaceOpeningInTheSidePanelClosesThePanel() {
        placePage = place("osm:node/1")
        show()
        openLayers()
        panel().assertIsDisplayed()
        placePage = place("osm:node/2")
        compose.waitForIdle()
        panel().assertDoesNotExist()
    }

    private fun someChosen() {
        type = MapType.Terrain
        details = details + MapDetail.StreetPhotos + MapDetail.Hiking
    }

    @Test
    fun theLayersPhoneLight() {
        someChosen()
        show()
        openLayers()
        captureScreenRoboImage("screenshots/map-layers-phone-light.png")
    }

    @Test
    fun theLayersAsTheMapStartsPhoneLight() {
        show()
        openLayers()
        captureScreenRoboImage("screenshots/map-layers-off-phone-light.png")
    }

    @Test
    @Config(qualifiers = "+night")
    fun theLayersPhoneDark() {
        someChosen()
        show()
        openLayers()
        captureScreenRoboImage("screenshots/map-layers-phone-dark.png")
    }

    @Test
    @Config(qualifiers = "+night")
    fun theLayersGreyedOutPhoneDark() {
        usable = false
        someChosen()
        show()
        openLayers()
        captureScreenRoboImage("screenshots/map-layers-offline-greyed-phone-dark.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun theLayersTabletLight() {
        someChosen()
        show()
        openLayers()
        captureScreenRoboImage("screenshots/map-layers-tablet-light.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun theLayersTabletDark() {
        someChosen()
        show()
        openLayers()
        captureScreenRoboImage("screenshots/map-layers-tablet-dark.png")
    }

    @Test
    @Config(qualifiers = "w915dp-h412dp-notnight-mdpi")
    fun inLandscapeThePanelKeepsHalfTheMapAndADragUpShowsTheRest() {
        someChosen()
        show()
        openLayers()
        val screen = compose.onRoot().getUnclippedBoundsInRoot()
        val lowTop = panel().getUnclippedBoundsInRoot().top.value
        assertTrue("the panel's top at $lowTop of ${screen.bottom}", lowTop >= screen.bottom.value * 0.5f - 1f)
        mapType("Terrain").assertIsDisplayed()
        captureScreenRoboImage("screenshots/map-layers-landscape-phone-light.png")
        compose.onNodeWithContentDescription(SHEET_HANDLE).performTouchInput { swipeUp(startY = centerY, endY = centerY - 600f) }
        compose.waitForIdle()
        assertTrue(panel().getUnclippedBoundsInRoot().top.value < lowTop - 100f)
        detail("Motorhomes").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w412dp-h160dp-notnight-mdpi")
    fun inAShortWindowAtTheLargestFontThePanelIsNeverLowerThanItsHandleAndTitle() {
        RuntimeEnvironment.setFontScale(2f)
        show()
        openLayers()
        // Half of a split screen's room is less than the handle and the title at twice the font size:
        // the panel stops at both, so the title is whole above the window's bottom edge.
        val screen = compose.onRoot().getUnclippedBoundsInRoot()
        val title = compose.onNode(hasText("Map layers") and inPanel).getUnclippedBoundsInRoot()
        assertTrue("the title ends at ${title.bottom} under the window's ${screen.bottom}", title.bottom <= screen.bottom)
    }

    @Test
    fun theLargestFontKeepsEveryNameWhole() {
        RuntimeEnvironment.setFontScale(2f)
        someChosen()
        unreachable = listOf("the hiking layer")
        show()
        openLayers()
        for (layer in MapDetail.entries.filter { it.inLayersPanel && it != MapDetail.EmissionZones }) {
            detail(
                layer.title,
            ).assertExists()
        }
        theme("Nature").assertExists()
        captureScreenRoboImage("screenshots/map-layers-large-font-phone-light.png")
        // No text of the panel is cut or ellipsized: each wraps to the lines it needs and every line fits its box.
        val texts =
            compose
                .onAllNodes(inPanel and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
                .fetchSemanticsNodes()
        assertTrue("only ${texts.size} texts in the panel", texts.size >= 12)
        for (node in texts) {
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.single()
            val text = layout.layoutInput.text
            assertFalse("\"$text\" is cut at its bottom", layout.didOverflowHeight)
            for (line in 0 until layout.lineCount) {
                assertFalse("\"$text\" is ellipsized", layout.isLineEllipsized(line))
                val width = layout.getLineRight(line) - layout.getLineLeft(line)
                assertTrue("\"$text\" line $line is ${width}px in ${layout.size.width}px", width <= layout.size.width + 1f)
            }
        }
        // Raised, the panel scrolls to its end: the last details and the line of layers it cannot reach.
        expandPanel()
        compose.onNodeWithText("Try again").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Can't reach the hiking layer").assertIsDisplayed()
        detail("Hiking").assertIsDisplayed()
        // Wholly in view: Try again's bottom is above the screen's.
        val retry = compose.onNodeWithText("Try again").getUnclippedBoundsInRoot()
        assertTrue(retry.bottom <= compose.onRoot().getUnclippedBoundsInRoot().bottom)
        captureScreenRoboImage("screenshots/map-layers-large-font-end-phone-light.png")
    }

    @Test
    @Config(qualifiers = "w280dp-h780dp-notnight-mdpi")
    fun theLargestFontOnSplitPhoneKeepsEveryNameWholeAndStacksDetails() {
        RuntimeEnvironment.setFontScale(2f)
        someChosen()
        unreachable = listOf("the hiking layer")
        show()
        openLayers()
        captureScreenRoboImage("screenshots/map-layers-large-font-splitphone-light.png")
        val texts =
            compose
                .onAllNodes(inPanel and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
                .fetchSemanticsNodes()
        assertTrue("only ${texts.size} texts in the panel", texts.size >= 12)
        for (node in texts) {
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.single()
            val text = layout.layoutInput.text.text
            assertFalse("\"$text\" is cut at its bottom", layout.didOverflowHeight)
            val words = text.split(Regex("\\s+")).filter { it.isNotEmpty() }
            assertTrue("\"$text\" broke mid-word into ${layout.lineCount} lines", layout.lineCount <= words.size.coerceAtLeast(1))
            for (line in 0 until layout.lineCount) {
                if (line < layout.lineCount - 1) {
                    val end = layout.getLineEnd(line)
                    val breaksAtSpace =
                        (end > 0 && text[end - 1].isWhitespace()) ||
                            (end < text.length && text[end].isWhitespace())
                    assertTrue("\"$text\" broke mid-word at line $line end=$end", breaksAtSpace)
                }
                assertFalse("\"$text\" is ellipsized", layout.isLineEllipsized(line))
                val width = layout.getLineRight(line) - layout.getLineLeft(line)
                assertTrue("\"$text\" line $line is ${width}px in ${layout.size.width}px", width <= layout.size.width + 1f)
            }
        }
        expandPanel()
        compose.onNodeWithText("Try again").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Can't reach the hiking layer").assertIsDisplayed()
        detail("Wheelchair access").performScrollTo().assertIsDisplayed()
        captureScreenRoboImage("screenshots/map-layers-large-font-end-splitphone-light.png")
    }

    @Test
    fun foragingLayerShowsForecastDisclaimerAndForecastPanel() {
        details = details + MapDetail.Foraging
        show()
        openLayers()
        compose.onNodeWithText(FORAGING_LAYER_NOTE).performScrollTo().assertIsDisplayed()
        closeByTheHandle()

        foragingCell = sampleForagingForecast()
        foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich"))
        foragingNow = Instant.parse("2026-09-15T10:00:00Z")
        compose.waitForIdle()
        compose.onNodeWithText("Foraging forecast").assertIsDisplayed()
        compose.onNodeWithText("47.35° N, 8.55° E").assertIsDisplayed()
        compose.onNodeWithText("Good · 72 / 100").assertIsDisplayed()
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading) and hasText("In season")).assertIsDisplayed()
        compose.onNodeWithText("Chanterelle (Cantharellus cibarius)").assertIsDisplayed()
        compose.onNodeWithText("Canton Zürich, Switzerland · Open today").assertIsDisplayed()
        compose.onNodeWithText("Open-Meteo (CC BY 4.0)").assertIsDisplayed()
        compose.onNodeWithText("open-meteo.com").assertIsDisplayed()
        captureScreenRoboImage("screenshots/foraging-forecast-phone-light.png")

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithText("Foraging forecast").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "+night")
    fun foragingForecastPhoneDark() {
        foragingCell = sampleForagingForecast()
        foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich"))
        foragingNow = Instant.parse("2026-09-15T10:00:00Z")
        show()
        captureScreenRoboImage("screenshots/foraging-forecast-phone-dark.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun foragingForecastTabletLight() {
        foragingCell = sampleForagingForecast()
        foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich"))
        foragingNow = Instant.parse("2026-09-15T10:00:00Z")
        show()
        captureScreenRoboImage("screenshots/foraging-forecast-tablet-light.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun foragingForecastTabletDark() {
        foragingCell = sampleForagingForecast()
        foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich"))
        foragingNow = Instant.parse("2026-09-15T10:00:00Z")
        show()
        captureScreenRoboImage("screenshots/foraging-forecast-tablet-dark.png")
    }

    @Test
    fun foragingForecastLargeFontKeepsEveryTextWhole() {
        RuntimeEnvironment.setFontScale(2f)
        foragingCell = sampleForagingForecast()
        foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich"))
        foragingNow = Instant.parse("2026-09-15T10:00:00Z")
        show()
        compose.onNodeWithText("Foraging forecast").assertIsDisplayed()
        captureScreenRoboImage("screenshots/foraging-forecast-large-font-phone-light.png")
    }

    @Test
    fun foragingForecastShowsClosedDayBannerAndToggle() {
        foragingCell = sampleForagingForecast()
        foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich"))
        foragingNow = Instant.parse("2026-09-05T10:00:00Z")
        mushroomPickingBans = true
        show()
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading) and hasText("Picking closed today")).assertIsDisplayed()
        compose.onNodeWithText("Canton Zürich, Switzerland").assertIsDisplayed()
        compose
            .onNodeWithText("Closed 1st–10th of each month · Max 1 kg/person/day · No picking in nature reserves.")
            .assertIsDisplayed()
        captureScreenRoboImage("screenshots/foraging-forecast-closed-phone-light.png")

        mushroomPickingBans = false
        compose.waitForIdle()
        compose
            .onNode(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading) and
                    hasText("Sharing is on although picking is banned today"),
            ).assertIsDisplayed()
        compose.onNodeWithText("Picking closed today").assertDoesNotExist()
        captureScreenRoboImage("screenshots/foraging-forecast-closed-off-phone-light.png")
        compose.onNodeWithText("Change").performClick()
        assertEquals(1, openedMushroomPickingBans)
    }

    @Test
    fun foragingForecastShowsNightBanBannerAndOverrideToggle() {
        foragingCell = sampleForagingForecast()
        foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Fribourg"))
        foragingNow = Instant.parse("2026-09-15T19:30:00Z") // 21:30 CEST (closed 20:00–07:00)
        mushroomPickingBans = true
        show()
        compose
            .onNode(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading) and hasText("Picking closed at night"),
            ).assertIsDisplayed()

        mushroomPickingBans = false
        compose.waitForIdle()
        compose
            .onNode(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading) and
                    hasText("Sharing is on although picking is banned at night"),
            ).assertIsDisplayed()
        compose.onNodeWithText("Picking closed at night").assertDoesNotExist()
        compose.onNodeWithText("Change").performClick()
        assertEquals(1, openedMushroomPickingBans)
    }

    @Test
    @Config(qualifiers = "+night")
    fun foragingForecastClosedPhoneDark() {
        foragingCell = sampleForagingForecast()
        foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich"))
        foragingNow = Instant.parse("2026-09-05T10:00:00Z")
        mushroomPickingBans = true
        show()
        captureScreenRoboImage("screenshots/foraging-forecast-closed-phone-dark.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun foragingForecastClosedTabletLight() {
        foragingCell = sampleForagingForecast()
        foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich"))
        foragingNow = Instant.parse("2026-09-05T10:00:00Z")
        mushroomPickingBans = true
        show()
        captureScreenRoboImage("screenshots/foraging-forecast-closed-tablet-light.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun foragingForecastClosedTabletDark() {
        foragingCell = sampleForagingForecast()
        foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich"))
        foragingNow = Instant.parse("2026-09-05T10:00:00Z")
        mushroomPickingBans = true
        show()
        captureScreenRoboImage("screenshots/foraging-forecast-closed-tablet-dark.png")
    }

    private fun sampleForagingForecast(): ForagingForecast =
        ForagingForecast(
            cell = ForagingCell(473, 85),
            score = 72,
            rating = ForagingRating.Good,
            rain14dMm = 42.0,
            rainRecent5dMm = 14.0,
            tempMean7dC = 14.0,
            tempMin7dC = 8.0,
            inSeason =
                listOf(
                    SpeciesForecast(ForagingSpecies.Chanterelle, 72, ForagingRating.Good),
                    SpeciesForecast(ForagingSpecies.Porcini, 68, ForagingRating.Good),
                ),
            fetchedAt = 1_700_000_000_000L,
        )

    private fun handleActions(): List<String> =
        compose
            .onNodeWithContentDescription(SHEET_HANDLE)
            .fetchSemanticsNode()
            .config[SemanticsActions.CustomActions]
            .map { it.label }

    /** Raises the panel to its top, as TalkBack's Expand on its handle (a drag up does the same). */
    private fun expandPanel() {
        val handle = compose.onNodeWithContentDescription(SHEET_HANDLE).fetchSemanticsNode()
        compose.runOnIdle { handle.config[SemanticsActions.CustomActions].single { it.label == "Expand" }.action() }
        compose.waitForIdle()
    }

    /** TalkBack's Close on the panel's handle; the panel slides out and leaves. */
    private fun closeByTheHandle() {
        val handle = compose.onNodeWithContentDescription(SHEET_HANDLE).fetchSemanticsNode()
        compose.runOnIdle { handle.config[SemanticsActions.CustomActions].single { it.label == "Close" }.action() }
        compose.waitForIdle()
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertTouchTargetAtLeast48Dp() {
        val touch = fetchSemanticsNode().touchBoundsInRoot
        assertTrue("touch target ${touch.width} x ${touch.height} px", touch.width >= 48f && touch.height >= 48f)
    }
}

/**
 * With Android's "Remove animations" (duration scale 0) the Layers panel is risen to its stop as soon
 * as its button is tapped and gone as soon as it closes, with a pick and a switch made in between. The
 * tiles' colours and icon move with `animate*AsState` and `AnimatedContent`, which Compose ends on
 * their first frame at this scale.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class MapLayersWithoutAnimationsTest {
    private class Scale(
        override val scaleFactor: Float,
    ) : MotionDurationScale

    @get:Rule
    val compose = createComposeRule(effectContext = Scale(0f))

    private var details by mutableStateOf(MapLayerChoice.DEFAULT_DETAILS)
    private var type by mutableStateOf(MapType.Default)

    private fun twoFrames() = repeat(2) { compose.mainClock.advanceTimeByFrame() }

    /**
     * The frames opening or closing takes without animations: the tap's recomposition, the panel's
     * first composition, the measure of its content (the sheet's stop), the move that ends on its first
     * frame, and the layout where it ended (as MapSheetTest's opening).
     */
    private fun panelFrames() = repeat(5) { compose.mainClock.advanceTimeByFrame() }

    @Test
    fun thePanelAndItsChoicesAreThereAtOnce() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    layers =
                        MapLayersUi(
                            MapLayerChoice(type, details, usable = true),
                            onMapTypeChange = { type = it },
                            onDetailChange = { d, on -> details = if (on) details + d else details - d },
                        ),
                ) {}
            }
        }
        twoFrames()
        compose.onNodeWithContentDescription("Map layers").performClick()
        panelFrames()
        val panel = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Map layers")).assertIsDisplayed()
        // Risen to its stop: its bottom on the screen's bottom edge, not on its way up.
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        assertEquals(root.bottom.value, panel.getUnclippedBoundsInRoot().bottom.value, 1f)
        compose.onNode(isSelectable() and hasText("Terrain")).performClick()
        // In view at the panel's half-screen stop: a scroll would wait for a clock that is stopped here.
        compose.onNode(isToggleable() and hasText("Street view")).performClick()
        compose.runOnUiThread { Snapshot.sendApplyNotifications() }
        twoFrames()
        compose.onNode(isSelectable() and hasText("Terrain")).assertIsSelected()
        compose.onNode(isToggleable() and hasText("Street view")).assertIsOn()
        compose.onNodeWithContentDescription(SHEET_HANDLE).fetchSemanticsNode().let { handle ->
            compose.runOnUiThread { handle.config[SemanticsActions.CustomActions].single { it.label == "Close" }.action() }
        }
        panelFrames()
        compose.onNodeWithText("Map type").assertDoesNotExist()
        assertFalse(details.isEmpty())
    }
}
