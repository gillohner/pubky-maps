package to.pubky.maps.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.StartSearch
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.RouteStartChoice
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.NoLocationReason
import to.pubky.maps.routing.RouteStart
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * "Start here" on a place page chooses the place as the start of directions to other places and
 * says so; directions from a chosen start name it in the route panel, and the search for the start
 * goes back to the user's position with its Your location row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class StartHereTest {
    @get:Rule
    val compose = createComposeRule()

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = null,
        )

    private val kunsthaus = GeoPoint(47.3702, 8.5486)
    private val hotel = RouteStart("osm:node/9", GeoPoint(47.3667, 8.545), "Hotel Adler")

    private fun page(routeStart: RouteStartChoice?) {
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                PlacePanel(
                    PlacePageState(PlaceRef("osm:node/1", "Kunsthaus", kunsthaus, null, PlaceSource.Pinakes), loading = emptySet()),
                    context,
                    PlacePageActions(
                        onClose = {},
                        onShare = null,
                        openIn = emptyList(),
                        onOpenIn = {},
                        onOpenLink = {},
                        onLoadMorePosts = {},
                        onDirections = {},
                        routeStart = routeStart,
                    ),
                )
            }
        }
    }

    @Test
    fun startHereChoosesThePlaceAndSaysWhatThatDoes() {
        var chosen by mutableStateOf(false)
        page(RouteStartChoice(chosen = false, onToggle = { chosen = !chosen }))
        compose.onNodeWithText("Directions to other places start here.").assertDoesNotExist()
        // Under More, with the place's other actions.
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Start here").performClick()
        assertEquals(true, chosen)
    }

    @Test
    fun aChosenStartReadsStartingHereAndATapClearsIt() {
        var taps = 0
        page(RouteStartChoice(chosen = true, onToggle = { taps += 1 }))
        compose.onNodeWithText("Directions to other places start here.").assertExists()
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Starting here").performClick()
        assertEquals(1, taps)
    }

    @Test
    fun noStartHereWithoutRouting() {
        page(routeStart = null)
        // Nothing else to offer: no More either.
        compose.onNodeWithContentDescription("More").assertDoesNotExist()
        compose.onNodeWithText("Start here").assertDoesNotExist()
    }

    /** Route planning on the Kunsthaus, with the search for one of its ends open over it. */
    private fun planning(
        directions: Directions,
        tapped: MutableList<String>,
        startSearch: StartSearch? = null,
    ) {
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) { RouteScreen(RouteFixtures.ui(directions, tapped = tapped), startSearch = startSearch) }
        }
        compose.waitForIdle()
    }

    private fun startSearch(onYourLocation: (() -> Unit)?) =
        StartSearch(
            MapSearch(SearchState(mode = SearchMode.Editing), recents = emptyList(), userLocation = null, actions = SearchActions()),
            hint = "Choose start",
            onYourLocation = onYourLocation,
        )

    @Test
    fun directionsFromAChosenStartNameItInTheRoutePanel() {
        val tapped = mutableListOf<String>()
        planning(RouteFixtures.directions(mode = TravelMode.Walk, from = hotel), tapped)
        compose.onNodeWithContentDescription("Start: Hotel Adler").assertIsDisplayed().performClick()
        assertEquals(listOf("choose other"), tapped)
    }

    @Test
    fun theSearchForTheStartOffersYourLocationAsTheWayBack() {
        var back = 0
        planning(RouteFixtures.directions(from = hotel), mutableListOf(), startSearch { back += 1 })
        // The bar says which end the search picks.
        compose.onNodeWithText("Choose start").assertIsDisplayed()
        compose.onNode(hasText("Your location") and hasClickAction()).assertIsDisplayed().performClick()
        assertEquals(1, back)
    }

    @Test
    fun aRouteNotFoundFromAChosenStartStillHasTheWayBack() {
        val tapped = mutableListOf<String>()
        planning(RouteFixtures.directions(RouteStatus.Unreachable, from = hotel), tapped)
        compose.onNodeWithText("Try again").assertIsDisplayed()
        compose.onNodeWithContentDescription("Start: Hotel Adler").performClick()
        assertEquals(listOf("choose other"), tapped)
    }

    @Test
    fun theSearchFromTheUsersPositionHasNoYourLocationRow() {
        planning(RouteFixtures.directions(), mutableListOf(), startSearch(onYourLocation = null))
        compose.onNodeWithText("Choose start").assertIsDisplayed()
        compose.onNode(hasText("Your location") and hasClickAction()).assertDoesNotExist()
    }

    @Test
    fun theStartCanBeChosenAlsoWhileThePositionIsMissing() {
        val tapped = mutableListOf<String>()
        planning(RouteFixtures.directions(RouteStatus.NoLocation(NoLocationReason.NoFix)), tapped)
        // Beside Try again for the position: another start is the way on without one.
        compose.onNodeWithText("Try again").assertIsDisplayed()
        compose.onNodeWithContentDescription("Start: Your location").performClick()
        assertEquals(listOf("choose other"), tapped)
    }

    @Test
    fun addStopSearchShowsOvernightNearEveningOptionAndInvokesAction() {
        var opened = 0
        var offerEvening by mutableStateOf<(() -> Unit)?>({ opened += 1 })
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                RouteScreen(
                    RouteFixtures.ui(RouteFixtures.directions(), tapped = mutableListOf()),
                    startSearch =
                        StartSearch(
                            MapSearch(
                                SearchState(mode = SearchMode.Editing),
                                recents = emptyList(),
                                userLocation = null,
                                actions = SearchActions(),
                            ),
                            hint = "Add stop",
                            onChooseOnMap = {},
                            onOvernightNearEvening = offerEvening,
                        ),
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Overnight near 20:00").assertIsDisplayed().performClick()
        assertEquals(1, opened)

        compose.runOnIdle { offerEvening = null }
        compose.waitForIdle()
        compose.onNodeWithText("Overnight near 20:00").assertDoesNotExist()
    }
}
