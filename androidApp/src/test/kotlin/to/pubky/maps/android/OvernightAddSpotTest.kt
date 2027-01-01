package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.ADD_SPOT_PROMPT
import to.pubky.maps.map.AddSpotUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.PICK_THIS_SPOT
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.OVERNIGHT_QUERY
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * The Overnight view's **Add a spot**: the round button puts a pin in the middle of the map, whose bar
 * and **Pick this spot** take the search bar's, the filters' and the card's place; the button gives the
 * point under the pin, Back goes back to the view.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class OvernightAddSpotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    // Nairobi: a campsite in view, the spot to add is somewhere else on the map.
    private val nairobi = GeoPoint(-1.292, 36.822)
    private val campOsm = OsmId(OsmType.Node, 801L)

    private val overnight =
        SearchState(
            mode = SearchMode.Results,
            query = OVERNIGHT_QUERY,
            resultsQuery = OVERNIGHT_QUERY,
            overnightView = true,
            listsStaySpots = true,
            focusedOvernightUri = campOsm.url,
            results =
                listOf(
                    SearchResult(
                        place =
                            PlaceRef(
                                uri = campOsm.url,
                                name = "Jungle Junction",
                                point = nairobi,
                                osm = campOsm,
                                source = PlaceSource.Map,
                                category = "Camp site",
                                facts = mapOf("tourism" to "camp_site"),
                            ),
                        osmDetails = OsmDetails.from(mapOf("tourism" to "camp_site")),
                        kind = PlaceKind.CampSite,
                    ),
                ),
            photon = SourceState.Answered,
            pinakes = SourceState.Answered,
        )

    @Composable
    private fun Harness(
        search: SearchState,
        actions: SearchActions,
        addSpot: AddSpotUi?,
        placePage: PlacePageSlot? = null,
        missing: Set<ServicePart> = emptySet(),
    ) {
        PubkyMapsTheme {
            CompositionLocalProvider(LocalRemoteImage provides StandInImage) {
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
                    search = MapSearch(state = search, recents = emptyList(), userLocation = nairobi, actions = actions),
                    addSpot = addSpot,
                    placePage = placePage,
                    missing = missing,
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(false)))
                }
            }
        }
    }

    @Test
    fun addASpotPutsAPinInTheMiddleAndPickGivesThatPoint() {
        var picking by mutableStateOf(false)
        var picked: DpOffset? = null
        compose.setContent {
            Harness(
                search = overnight,
                actions = SearchActions(),
                addSpot =
                    AddSpotUi(
                        picking = picking,
                        onStart = { picking = true },
                        onBack = { picking = false },
                        onPick = { at ->
                            picking = false
                            picked = at
                        },
                    ),
            )
        }
        compose.onNodeWithText("Jungle Junction").assertIsDisplayed()
        compose.onNodeWithContentDescription("Power").assertIsDisplayed()
        compose.onNodeWithText(PICK_THIS_SPOT).assertDoesNotExist()

        compose.onNodeWithContentDescription("Add a spot").performClick()

        // The pin has the map: no card, no filters, no search bar, and the button is gone too.
        compose.onNodeWithText(ADD_SPOT_PROMPT).assertIsDisplayed()
        compose.onNodeWithText("Jungle Junction").assertDoesNotExist()
        compose.onNodeWithContentDescription("Power").assertDoesNotExist()
        compose.onNodeWithText(OVERNIGHT_QUERY).assertDoesNotExist()
        compose.onNodeWithContentDescription("Add a spot").assertDoesNotExist()
        compose.onNodeWithContentDescription("Show my location").assertIsDisplayed()

        compose.onNodeWithText(PICK_THIS_SPOT).performClick()

        // The middle of the 412x915 dp screen, where the pin's tip stands.
        assertEquals(DpOffset(206.dp, 457.5.dp), picked)
        compose.onNodeWithText("Jungle Junction").assertIsDisplayed()
        compose.onNodeWithText(ADD_SPOT_PROMPT).assertDoesNotExist()
    }

    @Test
    fun backWhilePickingGoesBackToTheOvernightViewNotOutOfIt() {
        var picking by mutableStateOf(true)
        var searchBack = 0
        compose.setContent {
            // The search's own Back closes the view; composed first, as the route composes it before the screen.
            BackHandler { searchBack++ }
            Harness(
                search = overnight,
                actions = SearchActions(),
                addSpot = AddSpotUi(picking = picking, onStart = { picking = true }, onBack = { picking = false }, onPick = {}),
            )
        }
        compose.onNodeWithText(ADD_SPOT_PROMPT).assertIsDisplayed()

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()

        assertEquals(0, searchBack)
        compose.onNodeWithText(ADD_SPOT_PROMPT).assertDoesNotExist()
        compose.onNodeWithText("Jungle Junction").assertIsDisplayed()
        compose.onNodeWithContentDescription("Add a spot").assertIsDisplayed()

        // The bar's own Back does the same.
        compose.onNodeWithContentDescription("Add a spot").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText(ADD_SPOT_PROMPT).assertDoesNotExist()
        assertEquals(0, searchBack)
    }

    @Test
    fun aPageThatOpensWhileThePinIsPlacedEndsThePickAndShows() {
        var picking by mutableStateOf(true)
        var page by mutableStateOf<PlacePageSlot?>(null)
        compose.setContent {
            Harness(
                search = overnight,
                actions = SearchActions(),
                addSpot = AddSpotUi(picking = picking, onStart = { picking = true }, onBack = { picking = false }, onPick = {}),
                placePage = page,
            )
        }
        compose.onNodeWithText(ADD_SPOT_PROMPT).assertIsDisplayed()

        // A link to a place in Dar es Salaam opens while the pin is placed.
        page = PlacePageSlot(full = false, sheet = { Text("Kipepeo Beach") }, panel = { Text("Kipepeo Beach") })
        compose.waitForIdle()

        assertEquals(false, picking)
        compose.onNodeWithText("Kipepeo Beach").assertIsDisplayed()
        compose.onNodeWithText(ADD_SPOT_PROMPT).assertDoesNotExist()
        compose.onNodeWithText(PICK_THIS_SPOT).assertDoesNotExist()
    }

    @Test
    fun backClosesAPanelOverThePinBeforeItEndsThePick() {
        var picking by mutableStateOf(false)
        compose.setContent {
            Harness(
                search = overnight,
                actions = SearchActions(),
                addSpot = AddSpotUi(picking = picking, onStart = { picking = true }, onBack = { picking = false }, onPick = {}),
                missing = setOf(ServicePart.Homeserver),
            )
        }
        // The list of missing parts is open, then the pin is placed (the side panel leaves the button free on a tablet).
        compose.onNodeWithText("Can't reach your homeserver").performClick()
        compose.onNodeWithText("Some services can't be reached").assertIsDisplayed()
        picking = true
        compose.waitForIdle()
        compose.onNodeWithText(PICK_THIS_SPOT, useUnmergedTree = true).assertExists()

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithText("Some services can't be reached").assertDoesNotExist()
        compose.onNodeWithText(ADD_SPOT_PROMPT).assertIsDisplayed()

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithText(ADD_SPOT_PROMPT).assertDoesNotExist()
        compose.onNodeWithText("Jungle Junction").assertIsDisplayed()
    }

    @Test
    fun movingTheMapUnderThePinOffersNoSearchOfTheArea() {
        var picking by mutableStateOf(false)
        compose.setContent {
            Harness(
                search = overnight.copy(mapMovedSinceAsked = true),
                actions = SearchActions(),
                addSpot = AddSpotUi(picking = picking, onStart = { picking = true }, onBack = { picking = false }, onPick = {}),
            )
        }
        compose.onNodeWithText("Search this area").assertIsDisplayed()

        compose.onNodeWithContentDescription("Add a spot").performClick()

        compose.onNodeWithText(ADD_SPOT_PROMPT).assertIsDisplayed()
        compose.onNodeWithText("Search this area").assertDoesNotExist()
    }

    @Test
    fun addASpotIsOnlyInTheOvernightView() {
        var picking by mutableStateOf(false)
        var picked: DpOffset? = null
        compose.setContent {
            Harness(
                search = overnight.copy(overnightView = false),
                actions = SearchActions(),
                addSpot = AddSpotUi(picking = picking, onStart = { picking = true }, onBack = {}, onPick = { picked = it }),
            )
        }
        compose.onNodeWithContentDescription("Add a spot").assertDoesNotExist()
        assertNull(picked)
    }
}
