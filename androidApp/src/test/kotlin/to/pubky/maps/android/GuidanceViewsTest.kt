package to.pubky.maps.android

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.fuel.FuelCountryMeta
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelPriceEntry
import to.pubky.maps.fuel.FuelStation
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapControlsUi
import to.pubky.maps.map.MapDataUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.PositionTrouble
import to.pubky.maps.map.rememberAlongRouteSearchUi
import to.pubky.maps.map.rememberGuidanceArrival
import to.pubky.maps.map.rememberPlannedArrivals
import to.pubky.maps.map.routeCredits
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceTimeZones
import to.pubky.maps.routing.CONTINUE_FROM_HERE
import to.pubky.maps.routing.CONTINUE_FROM_HERE_SPOKEN
import to.pubky.maps.routing.CameraKind
import to.pubky.maps.routing.CameraWarning
import to.pubky.maps.routing.CameraWarningStrip
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.GuidanceSearchUi
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.GuidedPlaceCard
import to.pubky.maps.routing.GuidedPlaceCardUi
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.RouteLeg
import to.pubky.maps.routing.RouteProgress
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.routing.Routing
import to.pubky.maps.routing.SavedRouteTarget
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.search.AlongRouteController
import to.pubky.maps.search.AlongRoutePlace
import to.pubky.maps.search.AlongRouteSearch
import to.pubky.maps.search.AlongRouteState
import to.pubky.maps.search.AlongRouteTile
import to.pubky.maps.search.PhotonPlace
import to.pubky.maps.search.PinakesAnswer
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.PlaceSearch
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.PubkyMapsTheme
import kotlin.time.Instant

/** A route guiding the user, over the map: the fixtures the guidance tests share. */
internal object GuidanceFixtures {
    /** On Bahnhofquai, 150 m before the bridge. */
    val onTheWay =
        RouteProgress(
            segment = 0,
            along = 530.0,
            offBy = 3.0,
            offRoute = false,
            arrived = false,
            nextStep = 4,
            toNextStep = 150.0,
            metersLeft = 870.0,
            secondsLeft = 180.0,
            ahead = 180.0,
        )

    fun ui(
        progress: RouteProgress? = onTheWay,
        following: Boolean = true,
        rerouting: Boolean = false,
        noNewRoute: RouteStatus? = null,
        voice: Boolean? = true,
        tapped: MutableList<String> = mutableListOf(),
        onVoiceChange: (Boolean) -> Unit = { tapped += "voice $it" },
        onSearchAlongRoute: (() -> Unit)? = null,
        onSkipNextStop: (() -> Unit)? = null,
        onRemoveStop: ((Int) -> Unit)? = null,
        guidedPlace: GuidedPlaceCardUi? = null,
        alongRouteSearch: GuidanceSearchUi? = null,
    ) = GuidanceUi(
        directions =
            RouteFixtures.directions().copy(guiding = true, progress = progress, rerouting = rerouting, noNewRoute = noNewRoute),
        placeName = RouteFixtures.PLACE_NAME,
        arrival = "12:05",
        following = following,
        onRecenter = { tapped += "re-centre" },
        onRouteAgain = { tapped += "new route" },
        onEnd = { tapped += "end" },
        voice = voice,
        onVoiceChange = onVoiceChange,
        onSearchAlongRoute = onSearchAlongRoute,
        onSkipNextStop = onSkipNextStop,
        onRemoveStop = onRemoveStop,
        guidedPlace = guidedPlace,
        alongRouteSearch = alongRouteSearch,
    )
}

/**
 * Guidance over the map (redesign slice 5): the banner with the next turn, a bar with the time left,
 * the arrival time and End, and the round buttons over the bar: the voice's switch, and Re-centre once
 * the user moved the map. Three tap targets while all goes well: voice, End and the credits chip, whose
 * Map data names routing and Report a map error.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class GuidanceViewsTest {
    @get:Rule
    val compose = createComposeRule()

    private val tapped = mutableListOf<String>()
    private var missing by mutableStateOf(emptySet<ServicePart>())

    private fun guiding(ui: GuidanceUi = GuidanceFixtures.ui(tapped = tapped)) {
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                val credits =
                    ServerDefaults.lists
                        .mapStyles(darkTheme = false)
                        .first()
                        .attribution
                MapScreen(
                    attribution = credits,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    missing = missing,
                    mapData = MapDataUi(credits, routing = routeCredits(ServerDefaults.lists, RouteFixtures.found.server)),
                    guidance = ui,
                ) {}
            }
        }
        compose.waitForIdle()
    }

    /** What TalkBack and a finger can reach, as MapChromeTest counts them. */
    private fun tapTargets(): List<String> =
        compose
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick) and isEnabled())
            .fetchSemanticsNodes()
            .map { node ->
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
                    ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
                    ?: "?"
            }

    @Test
    fun guidanceHasThreeTapTargetsTheVoiceEndAndTheCredits() {
        guiding()
        assertEquals(
            setOf("Voice guidance", "End", "Map data: © OpenMapTiles © OpenStreetMap"),
            tapTargets().toSet(),
        )
        assertEquals(3, tapTargets().size)
    }

    @Test
    fun theBannerSaysTheNextTurnAndTheBarTheTimeLeftAndWhenAndEndEndsIt() {
        guiding()
        compose.onNodeWithText("150 m").assertIsDisplayed()
        compose.onNodeWithText("Turn left onto Rudolf-Brun-Brücke.").assertIsDisplayed()
        compose.onNodeWithText("3\u00A0min\u00A0· 870\u00A0m").assertIsDisplayed()
        compose.onNodeWithText("Arrive at 12:05").assertIsDisplayed()
        compose.onNodeWithContentDescription("Re-centre").assertDoesNotExist()
        compose.onNodeWithText("Find a new route").assertDoesNotExist()
        compose.onNodeWithText("End").performClick()
        assertEquals(listOf("end"), tapped)
    }

    @Test
    fun theBarNamesNeitherThePlaceNorCredits() {
        guiding()
        compose.onNodeWithText(RouteFixtures.PLACE_NAME, substring = true).assertDoesNotExist()
        compose.onNodeWithText("Routing", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Report a map error").assertDoesNotExist()
    }

    @Test
    fun theVoiceAndTheCreditsSitOverTheBarAtItsEnds() {
        guiding()
        val bar = compose.onNodeWithText("End").getUnclippedBoundsInRoot()
        val voice = compose.onNodeWithContentDescription("Voice guidance").getUnclippedBoundsInRoot()
        val credits = compose.onNodeWithContentDescription("Map data", substring = true).getUnclippedBoundsInRoot()
        assertTrue("the voice is over the bar: $voice, $bar", voice.bottom <= bar.top)
        assertTrue("the credits are over the bar: $credits, $bar", credits.bottom <= bar.top)
        assertTrue("the credits at the start, the voice at the end", credits.left < voice.left && voice.right.value > 380f)
        assertEquals("a round button as the map's own", 48f, (voice.right - voice.left).value, 0.5f)
    }

    @Test
    fun theCreditsChipOpensMapDataWithRoutingAndReportAMapError() {
        guiding()
        compose.onNodeWithContentDescription("Map data", substring = true).performClick()
        compose.onNodeWithText("Report a map error").assertExists()
        compose.onNodeWithText("Routing", substring = true).assertExists()
    }

    @Test
    fun aMapThatCannotFollowSaysWhyUnderTheTurnAndOffersTheSettingThatHelps() {
        guiding(GuidanceFixtures.ui().copy(positionTrouble = PositionTrouble.Approximate, onFixPosition = { tapped += "settings" }))
        compose.onNodeWithText("150 m").assertIsDisplayed()
        compose.onNodeWithText("The map can't follow you: only approximate location is allowed").assertIsDisplayed()
        compose.onNodeWithText("Allow").performClick()
        assertEquals(listOf("settings"), tapped)
    }

    @Test
    fun aMissingSignalIsSaidAndOffersNothingToTap() {
        guiding(GuidanceFixtures.ui().copy(positionTrouble = PositionTrouble.NoSignal))
        compose.onNodeWithText("Waiting for a GPS signal").assertIsDisplayed()
        compose.onNodeWithText("Allow").assertDoesNotExist()
        compose.onNodeWithText("Turn on").assertDoesNotExist()
    }

    @Test
    fun tunnelEstimateSaysWhyPolitelyAndOffersNothingToTap() {
        guiding(GuidanceFixtures.ui().copy(positionTrouble = PositionTrouble.TunnelEstimated))
        compose
            .onNodeWithText("In a tunnel, position estimated")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        compose.onNodeWithText("Allow").assertDoesNotExist()
        compose.onNodeWithText("Turn on").assertDoesNotExist()
    }

    @Test
    fun offTheRouteANewRouteIsOfferedAndReCentreFollowsAgain() {
        guiding(GuidanceFixtures.ui(GuidanceFixtures.onTheWay.copy(offRoute = true, offBy = 120.0), following = false, tapped = tapped))
        compose.onNodeWithText("You're off the route").assertIsDisplayed()
        compose.onNodeWithText("Find a new route").performClick()
        // A round button over the voice's, once the user moved the map.
        val recentre = compose.onNodeWithContentDescription("Re-centre").assertIsDisplayed().getUnclippedBoundsInRoot()
        val voice = compose.onNodeWithContentDescription("Voice guidance").getUnclippedBoundsInRoot()
        assertTrue("Re-centre is over the voice: $recentre, $voice", recentre.bottom <= voice.top)
        assertEquals(48f, (recentre.right - recentre.left).value, 0.5f)
        compose.onNodeWithContentDescription("Re-centre").performClick()
        assertEquals(listOf("new route", "re-centre"), tapped)
    }

    @Test
    fun offASavedRouteContinueFromHereIsOfferedWithItsSpokenText() {
        val ui = GuidanceFixtures.ui(GuidanceFixtures.onTheWay.copy(offRoute = true, offBy = 120.0), tapped = tapped)
        val saved = SavedRouteTarget("Rigi loop", emptyList(), reachedLine = true)
        guiding(ui.copy(directions = ui.directions.copy(savedRoute = saved)))
        compose.onNodeWithText("You're off the route").assertIsDisplayed()
        compose.onNodeWithText("Find a new route").assertDoesNotExist()
        compose.onNodeWithContentDescription(CONTINUE_FROM_HERE_SPOKEN).assertIsDisplayed()
        compose.onNodeWithText(CONTINUE_FROM_HERE).performClick()
        assertEquals(listOf("new route"), tapped)
    }

    @Test
    fun whileANewRouteIsAskedForTheRouteStillSaysWhatIsLeftAndOffersNoOther() {
        guiding(GuidanceFixtures.ui(GuidanceFixtures.onTheWay.copy(offRoute = true, offBy = 120.0), rerouting = true))
        compose.onNodeWithText("Finding a new route…").assertIsDisplayed()
        compose.onNodeWithText("You're about 120 m off the route").assertIsDisplayed()
        compose.onNodeWithText("Find a new route").assertDoesNotExist()
        compose.onNodeWithText("3\u00A0min\u00A0· 870\u00A0m").assertIsDisplayed()
    }

    @Test
    fun noNewRouteSaysWhyOnceAndOffersOneAgain() {
        // No routing server answered: the app's missing parts name routing too.
        missing = setOf(ServicePart.Routing)
        guiding(
            GuidanceFixtures.ui(
                GuidanceFixtures.onTheWay.copy(offRoute = true, offBy = 120.0),
                noNewRoute = RouteStatus.Unreachable,
                tapped = tapped,
            ),
        )
        compose.onNodeWithText("No new route").assertIsDisplayed()
        // Said in the banner, and not again in the notice under it.
        assertEquals(1, compose.onAllNodes(hasText("Can't reach routing")).fetchSemanticsNodes().size)
        compose.onNodeWithText("Find a new route").performClick()
        assertEquals(listOf("new route"), tapped)
        compose.onNodeWithText("3\u00A0min\u00A0· 870\u00A0m").assertIsDisplayed()
        // Another missing part is still named under the banner.
        missing = setOf(ServicePart.Routing, ServicePart.Homeserver)
        compose.waitForIdle()
        compose.onNodeWithText("Can't reach your homeserver").assertIsDisplayed()
        assertEquals(1, compose.onAllNodes(hasText("Can't reach routing")).fetchSemanticsNodes().size)
    }

    @Test
    fun routePlanningFadesOutUnderTheBannerAndTheBarAndIsBackAfterEnd() {
        var guidance by mutableStateOf<GuidanceUi?>(null)
        compose.setContent { PubkyMapsTheme(darkTheme = false) { RouteScreen(RouteFixtures.ui(), guidance = guidance) } }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Swap start and destination").assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            guidance = GuidanceFixtures.ui(tapped = tapped)
            Snapshot.sendApplyNotifications()
        }
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        // Both for a moment: the route's sheet on its way out, the bar on its way in.
        compose.onNodeWithText("5\u00A0min\u00A0· 1.4\u00A0km").assertExists()
        compose.onNodeWithText("End").assertExists()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithText("5\u00A0min\u00A0· 1.4\u00A0km").assertDoesNotExist()
        compose.onNodeWithContentDescription("Swap start and destination").assertDoesNotExist()
        assertEquals(3, tapTargets().size)
        guidance = null
        compose.waitForIdle()
        compose.onNodeWithText("End").assertDoesNotExist()
        compose.onNodeWithContentDescription("Swap start and destination").assertIsDisplayed()
        compose.onNodeWithText("5\u00A0min\u00A0· 1.4\u00A0km").assertIsDisplayed()
    }

    @Test
    fun arrivedTheBannerNamesThePlace() {
        guiding(GuidanceFixtures.ui(GuidanceFixtures.onTheWay.copy(arrived = true, metersLeft = 5.0, toNextStep = 5.0)))
        compose.onNodeWithText("You have arrived").assertIsDisplayed()
        compose.onNodeWithText(RouteFixtures.PLACE_NAME).assertIsDisplayed()
        // The bar says when, not a minute and metres left under "You have arrived".
        compose.onNodeWithText("Arrived at 12:05").assertIsDisplayed()
        compose.onNodeWithText("Arrive at 12:05").assertDoesNotExist()
        compose.onNodeWithText("\u00A0min\u00A0· ", substring = true).assertDoesNotExist()
        compose.onNodeWithText("End").assertIsDisplayed()
    }

    @Test
    fun intermediateStopArrivedBannerNamesTheStopInsteadOfDestination() {
        val multiStopUi =
            GuidanceFixtures
                .ui(
                    GuidanceFixtures.onTheWay.copy(
                        arrived = false,
                        nextStep = 2,
                        toNextStep = 10.0,
                        metersLeft = 1_630.0,
                        secondsLeft = 360.0,
                    ),
                ).let { ui ->
                    ui.copy(
                        directions =
                            ui.directions.copy(
                                status = RouteFixtures.multiStopFound,
                                stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2),
                            ),
                    )
                }
        guiding(multiStopUi)
        compose.onNodeWithText("You have arrived at Central.").assertIsDisplayed()
        compose.onNodeWithText("6\u00A0min\u00A0· 1.6\u00A0km").assertIsDisplayed()
        compose.onNodeWithText("destination", substring = true, ignoreCase = true).assertDoesNotExist()
    }

    @Test
    fun searchButtonOpensSevenBigTilesAndPicksResultWithDetourMinutes() {
        var searchState by mutableStateOf(AlongRouteState(open = false))
        val ui =
            GuidanceFixtures.ui(
                tapped = tapped,
                onSearchAlongRoute = { searchState = AlongRouteState(open = true) },
            )
        val cafe =
            AlongRoutePlace(
                result =
                    SearchResult(
                        place =
                            PlaceRef(
                                uri = "osm:node/99",
                                name = "Café Odeon",
                                point = GeoPoint(47.3720, 8.5450),
                                osm = OsmId(OsmType.Node, 99),
                                source = PlaceSource.Photon,
                                category = "Café",
                                address = "Limmatquai 2",
                            ),
                        kind = PlaceKind.Cafe,
                    ),
                detourMeters = 210.0,
                alongMeters = 800.0,
                detourSeconds = 240.0,
            )
        var currentSearch by mutableStateOf<GuidanceSearchUi?>(null)

        fun syncSearch() {
            currentSearch =
                if (!searchState.open) {
                    null
                } else {
                    GuidanceSearchUi(
                        state = searchState,
                        onClose = {
                            searchState = AlongRouteState(open = false)
                            syncSearch()
                        },
                        onBackToTiles = {
                            searchState = AlongRouteState(open = true)
                            syncSearch()
                        },
                        onPickTile = { tile ->
                            tapped += "tile:${tile.label}"
                            searchState = AlongRouteState(open = true, query = tile.label, activeTile = tile, results = listOf(cafe))
                            syncSearch()
                        },
                        onSubmitQuery = { q -> tapped += "query:$q" },
                        onPickPlace = { picked -> tapped += "pick:${picked.result.place.title}" },
                        onSelectPlace = { uri ->
                            searchState = searchState.copy(selectedUri = uri)
                            syncSearch()
                        },
                    )
                }
        }
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                val credits =
                    ServerDefaults.lists
                        .mapStyles(darkTheme = false)
                        .first()
                        .attribution
                MapScreen(
                    attribution = credits,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    guidance =
                        ui.copy(
                            onSearchAlongRoute = {
                                searchState = AlongRouteState(open = true)
                                syncSearch()
                            },
                            alongRouteSearch = currentSearch,
                        ),
                ) {}
            }
        }
        compose.waitForIdle()
        // 1st tap: Search button in guidance
        compose.onNodeWithContentDescription("Search along route").assertIsDisplayed().performClick()
        // While search is open, the Search FAB hides.
        compose.onNodeWithContentDescription("Search along route").assertDoesNotExist()
        for (label in listOf("Fuel", "Charging", "Food", "Coffee", "Toilets", "Parking", "Groceries", "Overnight")) {
            compose.onNodeWithText(label).assertIsDisplayed()
        }
        // Typing in the search field shows Clear search.
        compose.onNodeWithContentDescription("Search or speak along route").performTextInput("bakery")
        compose.onNodeWithText("bakery").assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear search").assertIsDisplayed().performClick()

        // 2nd tap: Coffee tile opens results at the bottom, keeping turn banner visible
        compose.onNodeWithText("Coffee").performClick()
        compose.onNodeWithText("Coffee").assertIsDisplayed()
        compose.onNodeWithText("Café Odeon").assertIsDisplayed()
        compose.onNodeWithText("+4\u00A0min\u00A0· 800\u00A0m").assertIsDisplayed()
        compose.onNodeWithText("Café Odeon").performClick()
        compose.onNodeWithText("Add stop").assertIsDisplayed().performClick()
        assertEquals(listOf("tile:Coffee", "pick:Café Odeon"), tapped)
    }

    @Test
    @Config(qualifiers = "w915dp-h412dp-notnight-mdpi")
    fun landscapeSearchHidesStopRowAndPlaceCardWithoutOverlappingBar() {
        val ui =
            GuidanceFixtures.ui(
                tapped = tapped,
                onSearchAlongRoute = {},
                onSkipNextStop = {},
                onRemoveStop = {},
                guidedPlace =
                    GuidedPlaceCardUi(
                        name = "Migros Central",
                        detail = "Supermarket · 180 m",
                        canAddStop = true,
                        onAddStop = {},
                        onClose = {},
                    ),
                alongRouteSearch =
                    GuidanceSearchUi(
                        state = AlongRouteState(open = true),
                        onClose = {},
                        onBackToTiles = {},
                        onPickTile = {},
                        onSubmitQuery = {},
                        onPickPlace = {},
                    ),
            )
        guiding(ui.copy(directions = ui.directions.copy(stops = listOf(RouteFixtures.stop1))))
        compose.onNodeWithText("Add a stop along your route").assertIsDisplayed()
        compose.onNodeWithText("Migros Central").assertDoesNotExist()
        compose.onNodeWithText("Next: Central").assertDoesNotExist()
        val barBounds = compose.onNodeWithText("End").getUnclippedBoundsInRoot()
        val searchColumn = checkNotNull(compose.onNodeWithText("Add a stop along your route").fetchSemanticsNode().parent)
        val searchBottom = with(compose.density) { searchColumn.boundsInRoot.bottom.toDp() }
        assertTrue(
            "Search panel overlaps guidance bar on landscape phone: bottom=$searchBottom vs barTop=${barBounds.top}",
            searchBottom <= barBounds.top,
        )
    }

    @Test
    fun guidanceStopsBarSkipStopRemoveAndTappedPlaceCardWork() {
        var cardOpen by mutableStateOf(true)
        val base =
            GuidanceFixtures.ui(
                tapped = tapped,
                onSkipNextStop = { tapped += "skip" },
                onRemoveStop = { idx -> tapped += "remove:$idx" },
            )
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                PlaceholderMap(
                    guidance =
                        base.copy(
                            directions = base.directions.copy(stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2), reachedStops = 1),
                            guidedPlace =
                                if (cardOpen) {
                                    GuidedPlaceCardUi(
                                        name = "Migros Central",
                                        detail = "Supermarket · 180 m",
                                        canAddStop = true,
                                        onAddStop = {
                                            tapped += "add-tapped"
                                            cardOpen = false
                                        },
                                        onClose = {
                                            tapped += "close-tapped"
                                            cardOpen = false
                                        },
                                    )
                                } else {
                                    null
                                },
                        ),
                )
            }
        }
        compose.onNodeWithText("Migros Central").assertIsDisplayed()
        // Stop rows stay hidden while the tapped-place card is open so card + bar never cover the turn banner.
        compose.onNodeWithText("Next: Conditorei Schober").assertDoesNotExist()
        compose.onNodeWithText("Add stop").assertIsDisplayed().performClick()
        // First stop was already passed (reachedStops = 1), so the remaining stop stays badge #2 and Next says Conditorei Schober.
        compose.onNodeWithText("Next: Conditorei Schober").assertIsDisplayed()
        compose.onNodeWithText("2").assertIsDisplayed()
        compose.onNodeWithText("Skip stop").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Stops").assertIsDisplayed().performClick()
        compose.onNodeWithText("Stops ahead").assertIsDisplayed()
        compose.onNodeWithContentDescription("Remove Conditorei Schober").performClick()
        assertEquals(listOf("add-tapped", "skip", "remove:0"), tapped)
    }

    @Test
    fun alongRouteSearchClockPropagatesTimeZoneVersionUpdates() {
        runBlocking { PlaceTimeZones.ensureLoaded(Dispatchers.Unconfined) }
        val zonesVersion = MutableStateFlow(0)
        val nyPoint = GeoPoint(40.7128, -74.0060)
        val oceanPoint = GeoPoint(30.0, -40.0)
        val zurich = TimeZone.of("Europe/Zurich")
        val newYork = TimeZone.of("America/New_York")
        // 12:00 in Zürich on Wednesday 2026-11-25 is 06:00 in New York (closed until 08:30).
        val instant = LocalDateTime(2026, 11, 25, 12, 0).toInstant(zurich)
        val alongState =
            AlongRouteState(
                open = true,
                query = "Coffee",
                activeTile = AlongRouteTile.Coffee,
                results =
                    listOf(
                        AlongRoutePlace(
                            result =
                                SearchResult(
                                    place =
                                        PlaceRef(
                                            uri = "https://www.openstreetmap.org/node/999",
                                            name = "NY Espresso",
                                            point = nyPoint,
                                            osm = OsmId(OsmType.Node, 999),
                                            source = PlaceSource.Photon,
                                            category = "Café",
                                            address = "Broadway 1",
                                        ),
                                    kind = PlaceKind.Cafe,
                                    openingHours = "Mo-Fr 08:30-17:00",
                                ),
                            detourMeters = 100.0,
                            alongMeters = 500.0,
                            detourSeconds = 60.0,
                        ),
                        AlongRoutePlace(
                            result =
                                SearchResult(
                                    place =
                                        PlaceRef(
                                            uri = "https://www.openstreetmap.org/node/1000",
                                            name = "Ocean Café",
                                            point = oceanPoint,
                                            osm = OsmId(OsmType.Node, 1000),
                                            source = PlaceSource.Photon,
                                            category = "Café",
                                            address = "Mid Atlantic",
                                        ),
                                    kind = PlaceKind.Cafe,
                                    openingHours = "Mo-Fr 08:30-17:00",
                                ),
                            detourMeters = 150.0,
                            alongMeters = 700.0,
                            detourSeconds = 90.0,
                        ),
                    ),
            )
        var latestClock: PlaceClock? = null
        val savedDefault = java.util.TimeZone.getDefault()
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Europe/Zurich"))
        try {
            compose.setContent {
                val scope = rememberCoroutineScope()
                val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, scope)
                val emptySearch =
                    object : PlaceSearch {
                        override suspend fun photon(
                            query: String,
                            area: SearchArea,
                            within: GeoBox?,
                        ): SourceAnswer<List<PhotonPlace>> = SourceAnswer.Unreachable

                        override suspend fun pinakes(
                            query: String,
                            area: SearchArea,
                            viewer: String?,
                            within: GeoBox?,
                            filters: SearchFilters,
                        ): SourceAnswer<PinakesAnswer> = SourceAnswer.Unreachable
                    }
                val alongController = AlongRouteController(AlongRouteSearch(emptySearch), { emptyList() }, scope)
                val searchUi =
                    rememberAlongRouteSearchUi(
                        alongController = alongController,
                        alongState = alongState,
                        directions = directions,
                        voiceInput = null,
                        now = instant,
                        zonesVersion = zonesVersion,
                    )
                latestClock = searchUi.now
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
                        guidance = GuidanceFixtures.ui(alongRouteSearch = searchUi),
                    ) {}
                }
            }
            compose.waitForIdle()
            assertEquals(PlaceClock(instant, zurich, 0), latestClock)
            compose.onNodeWithText("NY Espresso").assertIsDisplayed()
            compose.onNodeWithText("+1\u00A0min\u00A0· 500\u00A0m\u00A0· Closed").assertIsDisplayed()
            compose.onNodeWithText("+2\u00A0min\u00A0· 700\u00A0m").assertIsDisplayed()

            // Switch system default zone while keeping instant unchanged: only zonesVersion triggers recomposition
            // and AlongRouteResultRow's remember key must invalidate on PlaceClock changes.
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/New_York"))
            zonesVersion.value = 1
            compose.waitForIdle()
            assertEquals(PlaceClock(instant, newYork, 1), latestClock)
            compose.onNodeWithText("+2\u00A0min\u00A0· 700\u00A0m\u00A0· Closed").assertIsDisplayed()
        } finally {
            java.util.TimeZone.setDefault(savedDefault)
        }
    }

    @Test
    fun routeAndGuidanceArrivalsRecomputeWhenTimeZoneVersionUpdates() {
        runBlocking { PlaceTimeZones.ensureLoaded(Dispatchers.Unconfined) }
        val zonesVersion = MutableStateFlow(0)
        val zurich = GeoPoint(47.3769, 8.5417)
        val tokyo = GeoPoint(35.65912, 139.69988)
        val multiRoute =
            Route(
                points = listOf(GeoPoint(47.5596, 7.5886), zurich, tokyo),
                seconds = 3_600.0,
                meters = 500_000.0,
                legs = listOf(RouteLeg(1_800.0, 200_000.0), RouteLeg(1_800.0, 300_000.0)),
            )
        val found = RouteStatus.Found(multiRoute, "https://v.test")
        val departure = Instant.parse("2026-12-27T06:00:00Z")
        val progress =
            RouteProgress(
                segment = 0,
                along = 0.0,
                offBy = 0.0,
                offRoute = false,
                arrived = false,
                nextStep = null,
                toNextStep = 100.0,
                metersLeft = 100.0,
                secondsLeft = 3_600.0,
                ahead = 0.0,
            )
        var directionsState by
            mutableStateOf(
                Directions(
                    placeUri = "geo:35.65912,139.69988",
                    place = tokyo,
                    mode = TravelMode.Car,
                    position = multiRoute.points.first(),
                    status = found,
                    stops = listOf(RouteStop("geo:47.3769,8.5417", zurich, "Zürich")),
                    guiding = true,
                    progress = progress,
                ),
            )
        var planned by mutableStateOf<Pair<String?, List<String>>>(null to emptyList())
        var guidedArrival by mutableStateOf<String?>(null)
        var recompositions = 0
        compose.setContent {
            recompositions++
            planned = rememberPlannedArrivals(directionsState, found, departure, zonesVersion = zonesVersion, phoneZone = TimeZone.UTC)
            guidedArrival = rememberGuidanceArrival(directionsState, departure, zonesVersion = zonesVersion, phoneZone = TimeZone.UTC)
        }
        compose.waitForIdle()
        assertEquals("16:00" to listOf("07:30", "16:00"), planned)
        assertEquals("16:00", guidedArrival)
        val beforeVersionBump = recompositions

        zonesVersion.value = 1
        compose.waitForIdle()
        assertTrue(recompositions > beforeVersionBump)

        directionsState = directionsState.copy(place = zurich, stops = emptyList())
        compose.waitForIdle()
        assertEquals("08:00" to listOf("07:30", "08:00"), planned)
        assertEquals("08:00", guidedArrival)
    }

    @Test
    fun alongRouteResultsReplaceGuidanceBarKeepTurnBannerAndDropClutter() {
        val cafe =
            AlongRoutePlace(
                result =
                    SearchResult(
                        place =
                            PlaceRef(
                                uri = "osm:node/99",
                                name = "Café Odeon",
                                point = GeoPoint(47.3720, 8.5450),
                                osm = OsmId(OsmType.Node, 99),
                                source = PlaceSource.Photon,
                                category = "Café",
                                address = "Limmatquai 2",
                            ),
                        kind = PlaceKind.Cafe,
                    ),
                // Opposite carriageway of a motorway: 20 m perpendicular, +4 min driving detour.
                detourMeters = 20.0,
                alongMeters = 800.0,
                detourSeconds = 240.0,
            )
        val searchUi =
            GuidanceSearchUi(
                state =
                    AlongRouteState(
                        open = true,
                        query = "Coffee",
                        activeTile = AlongRouteTile.Coffee,
                        results = listOf(cafe),
                    ),
                onClose = {},
                onBackToTiles = {},
                onPickTile = {},
                onSubmitQuery = {},
                onPickPlace = {},
            )
        guiding(GuidanceFixtures.ui(alongRouteSearch = searchUi))
        // Turn banner stays visible at the top; GuidanceBar's End is replaced by the bottom sheet.
        compose.onNodeWithText("Turn left onto Rudolf-Brun-Brücke.").assertIsDisplayed()
        compose.onNodeWithText("End").assertDoesNotExist()
        // Search box stays on the tiles page, not in the results sheet.
        compose.onNodeWithContentDescription("Search or speak along route").assertDoesNotExist()
        // Row shows clean 2-line info without category word, address, or false 'On route'.
        compose.onNodeWithText("Café Odeon").assertIsDisplayed()
        compose.onNodeWithText("+4\u00A0min\u00A0· 800\u00A0m").assertIsDisplayed()
        compose.onNodeWithText("Café · Limmatquai 2").assertDoesNotExist()
        compose.onNodeWithText("On route", substring = true).assertDoesNotExist()
    }

    @Test
    fun alongRouteFuelRowNamesFallbackGradeWhenStationLacksActiveGrade() {
        val meta =
            FuelCountryMeta(
                country = "it",
                sourceName = "MIMIT",
                sourceUrl = "https://carburanti.mise.gov.it/",
                rhythmHours = 60,
                priceRhythmHours = 168,
                fetchedAt = 1_796_996_400L,
                file = "it.json.gz",
            )
        val dieselOnlyPrices =
            FuelStationPrices(
                FuelStation(
                    "it1",
                    "it",
                    45.46,
                    9.19,
                    brand = "Eni",
                    prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.549)),
                ),
                meta,
            )
        val petrol95Prices =
            FuelStationPrices(
                FuelStation(
                    "it2",
                    "it",
                    45.47,
                    9.20,
                    brand = "Q8",
                    prices = listOf(FuelPriceEntry(FuelGrade.Petrol95, 1.829)),
                ),
                meta,
            )
        val dieselOnly =
            AlongRoutePlace(
                result =
                    SearchResult(
                        place = PlaceRef("osm:node/1", "Eni Diesel", GeoPoint(45.46, 9.19), null, PlaceSource.Map),
                        kind = PlaceKind.Fuel,
                        fuelPrices = dieselOnlyPrices,
                    ),
                detourMeters = 20.0,
                alongMeters = 500.0,
                detourSeconds = 60.0,
                fuelPrices = dieselOnlyPrices,
            )
        val petrolStation =
            AlongRoutePlace(
                result =
                    SearchResult(
                        place = PlaceRef("osm:node/2", "Q8 Petrol", GeoPoint(45.47, 9.20), null, PlaceSource.Map),
                        kind = PlaceKind.Fuel,
                        fuelPrices = petrol95Prices,
                    ),
                detourMeters = 20.0,
                alongMeters = 800.0,
                detourSeconds = 90.0,
                fuelPrices = petrol95Prices,
            )
        val searchUi =
            GuidanceSearchUi(
                state =
                    AlongRouteState(
                        open = true,
                        query = "Fuel",
                        activeTile = AlongRouteTile.Fuel,
                        availableFuelGrades = listOf(to.pubky.maps.fuel.FuelGrade.Diesel, to.pubky.maps.fuel.FuelGrade.Petrol95),
                        activeFuelGrade = to.pubky.maps.fuel.FuelGrade.Petrol95,
                        results = listOf(dieselOnly, petrolStation),
                    ),
                onClose = {},
                onBackToTiles = {},
                onPickTile = {},
                onSubmitQuery = {},
                onPickPlace = {},
            )
        guiding(GuidanceFixtures.ui(alongRouteSearch = searchUi))
        compose.onNodeWithText("Diesel €1.549").assertIsDisplayed()
        compose.onNodeWithText("€1.829").assertIsDisplayed()
    }

    @Test
    fun alongRouteCountryMaxShowsAtMostPrefixInRowAndPickedCard() {
        val luMeta =
            FuelCountryMeta(
                country = "lu",
                sourceName = "STATEC",
                sourceUrl = "https://statistiques.public.lu/",
                rhythmHours = 24,
                priceRhythmHours = 720,
                fetchedAt = 1_796_996_400L,
                file = "lu.json.gz",
            )
        val maxPrices =
            FuelStationPrices(
                station =
                    FuelStation(
                        "lu1",
                        "lu",
                        49.61,
                        6.13,
                        brand = "Esso",
                        prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.745)),
                    ),
                meta = luMeta,
                isCountryMax = true,
            )
        val station =
            AlongRoutePlace(
                result =
                    SearchResult(
                        place = PlaceRef("osm:node/4001", "Esso Kirchberg", GeoPoint(49.61, 6.13), null, PlaceSource.Map),
                        kind = PlaceKind.Fuel,
                        fuelPrices = maxPrices,
                    ),
                detourMeters = 20.0,
                alongMeters = 500.0,
                detourSeconds = 60.0,
                fuelPrices = maxPrices,
            )
        var state by mutableStateOf(
            AlongRouteState(
                open = true,
                query = "Fuel",
                activeTile = AlongRouteTile.Fuel,
                activeFuelGrade = null,
                results = listOf(station),
            ),
        )
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                val credits =
                    ServerDefaults.lists
                        .mapStyles(darkTheme = false)
                        .first()
                        .attribution
                MapScreen(
                    attribution = credits,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    guidance =
                        GuidanceFixtures.ui(
                            alongRouteSearch =
                                GuidanceSearchUi(
                                    state = state,
                                    onClose = {},
                                    onBackToTiles = {},
                                    onPickTile = {},
                                    onSubmitQuery = {},
                                    onPickPlace = {},
                                ),
                        ),
                ) {}
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("At most: Diesel €1.745").assertIsDisplayed()

        // When an active grade matches the legal-maximum grade (mixed corridor), omit duplicate grade name.
        state = state.copy(activeFuelGrade = FuelGrade.Diesel)
        compose.waitForIdle()
        compose.onNodeWithText("At most: €1.745").assertIsDisplayed()

        // Picked card shows the "At most: " prefix with unit.
        state = state.copy(selectedUri = "osm:node/4001")
        compose.waitForIdle()
        compose.onNodeWithText("At most: Diesel\u00A0· €1.745/L").assertIsDisplayed()

        // Company retail list prices (Taiwan CPC) show "CPC list: " in rows and picked cards without "At most".
        val twNow = 1_796_996_400L
        val twMeta =
            FuelCountryMeta(
                country = "tw",
                sourceName = "CPC Corporation, Taiwan",
                sourceUrl = "https://www.cpc.com.tw/",
                currency = "TWD",
                rhythmHours = 24,
                priceRhythmHours = 192,
                fetchedAt = twNow,
                sourceUpdatedAt = twNow,
                file = "tw.json.gz",
            )
        val listPrices =
            FuelStationPrices(
                FuelStation(
                    id = "list:tw",
                    country = "tw",
                    lat = 25.0330,
                    lon = 121.5654,
                    prices = listOf(FuelPriceEntry(FuelGrade.Petrol92, 31.2, updatedAtEpochSec = twNow - 60, currency = "TWD")),
                ),
                twMeta,
                isCountryList = true,
            )
        state =
            AlongRouteState(
                open = true,
                query = "Fuel",
                activeTile = AlongRouteTile.Fuel,
                availableFuelGrades = listOf(FuelGrade.Petrol92),
                activeFuelGrade = FuelGrade.Petrol92,
                results =
                    listOf(
                        AlongRoutePlace(
                            result =
                                SearchResult(
                                    place =
                                        PlaceRef(
                                            uri = "osm:node/910001",
                                            name = "CPC Taipei",
                                            point = GeoPoint(25.0330, 121.5654),
                                            osm = OsmId(OsmType.Node, 910001),
                                            source = PlaceSource.Map,
                                        ),
                                    kind = PlaceKind.Fuel,
                                    fuelPrices = listPrices,
                                ),
                            detourMeters = 80.0,
                            alongMeters = 800.0,
                            detourSeconds = 60.0,
                            fuelPrices = listPrices,
                        ),
                    ),
            )
        compose.waitForIdle()
        compose.onNodeWithText("CPC list: NT$31.20").assertIsDisplayed()
        state = state.copy(selectedUri = "osm:node/910001")
        compose.waitForIdle()
        compose.onNodeWithText("CPC list: Petrol 92\u00A0· NT$31.20/L").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w915dp-h412dp-notnight-mdpi")
    fun landscapeResultsBottomSheetDoesNotOverlapTurnBanner() {
        val searchUi =
            GuidanceSearchUi(
                state =
                    AlongRouteState(
                        open = true,
                        query = "Fuel",
                        activeTile = AlongRouteTile.Fuel,
                        results =
                            listOf(
                                AlongRoutePlace(
                                    result =
                                        SearchResult(
                                            place = PlaceRef("osm:node/301", "Eni Station", GeoPoint(45.464, 9.190), null, PlaceSource.Map),
                                            kind = PlaceKind.Fuel,
                                        ),
                                    detourMeters = 100.0,
                                    alongMeters = 800.0,
                                    detourSeconds = 120.0,
                                ),
                            ),
                        selectedUri = "osm:node/301",
                    ),
                onClose = {},
                onBackToTiles = {},
                onPickTile = {},
                onSubmitQuery = {},
                onPickPlace = {},
            )
        guiding(GuidanceFixtures.ui(alongRouteSearch = searchUi))
        val banner = compose.onNodeWithText("Turn left onto Rudolf-Brun-Brücke.").getUnclippedBoundsInRoot()
        val addButton = compose.onNodeWithText("Add stop").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("banner bottom=${banner.bottom} overlaps addButton top=${addButton.top}", banner.bottom <= addButton.top)
    }

    @Test
    fun unnamedStationAndEmptyOfflineStatesRenderCleanly() {
        val unnamed =
            AlongRoutePlace(
                result =
                    SearchResult(
                        place = PlaceRef("osm:node/888", name = null, GeoPoint(47.372, 8.545), null, PlaceSource.Map),
                        kind = PlaceKind.Fuel,
                    ),
                detourMeters = 10.0,
                alongMeters = 450.0,
                detourSeconds = 12.0,
            )
        var state by mutableStateOf(
            AlongRouteState(open = true, query = "Fuel", activeTile = AlongRouteTile.Fuel, results = listOf(unnamed)),
        )
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                val credits =
                    ServerDefaults.lists
                        .mapStyles(darkTheme = false)
                        .first()
                        .attribution
                MapScreen(
                    attribution = credits,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    guidance =
                        GuidanceFixtures.ui(
                            alongRouteSearch =
                                GuidanceSearchUi(
                                    state = state,
                                    onClose = {},
                                    onBackToTiles = {},
                                    onPickTile = {},
                                    onSubmitQuery = {},
                                    onPickPlace = {},
                                ),
                        ),
                ) {}
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Petrol station").assertIsDisplayed()
        compose.onNodeWithText("On route\u00A0· 450\u00A0m").assertIsDisplayed()
        compose.onNodeWithText("47.37", substring = true).assertDoesNotExist()

        state = AlongRouteState(open = true, query = "Fuel", activeTile = AlongRouteTile.Fuel, results = emptyList(), unreachable = true)
        compose.waitForIdle()
        compose.onNodeWithText("Can't reach search right now").assertIsDisplayed()

        state = AlongRouteState(open = true, query = "Fuel", activeTile = AlongRouteTile.Fuel, results = emptyList(), unreachable = false)
        compose.waitForIdle()
        compose.onNodeWithText("Nothing found along your route").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w915dp-h412dp-notnight-mdpi")
    fun landscapeLargeFontEightResultsAndBackNavigationStepFromPickedToListToTilesToClose() {
        val fuelStations =
            (1..8).map { i ->
                AlongRoutePlace(
                    result =
                        SearchResult(
                            place = PlaceRef("osm:node/$i", "Station $i", GeoPoint(45.46 + i * 0.002, 9.19), null, PlaceSource.Map),
                            kind = PlaceKind.Fuel,
                        ),
                    detourMeters = i * 40.0,
                    alongMeters = i * 500.0,
                    detourSeconds = i * 60.0,
                )
            }
        val events = mutableListOf<String>()
        var searchState by mutableStateOf(
            AlongRouteState(
                open = true,
                query = "Fuel",
                activeTile = AlongRouteTile.Fuel,
                results = fuelStations,
                selectedUri = "osm:node/2",
            ),
        )
        compose.setContent {
            val baseDensity = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides
                    androidx.compose.ui.unit
                        .Density(baseDensity.density, fontScale = 2f),
            ) {
                PubkyMapsTheme(darkTheme = false) {
                    val credits =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution
                    MapScreen(
                        attribution = credits,
                        mapUnavailable = false,
                        onRetryMap = {},
                        onMyLocation = {},
                        onOpenYou = {},
                        guidance =
                            GuidanceFixtures.ui(
                                alongRouteSearch =
                                    if (!searchState.open) {
                                        null
                                    } else {
                                        GuidanceSearchUi(
                                            state = searchState,
                                            onClose = {
                                                events += "close"
                                                searchState = AlongRouteState(open = false)
                                            },
                                            onBackToTiles = {
                                                events += "tiles"
                                                searchState = AlongRouteState(open = true)
                                            },
                                            onPickTile = {},
                                            onSubmitQuery = {},
                                            onPickPlace = {},
                                            onSelectPlace = { uri ->
                                                events += "select:${uri ?: "none"}"
                                                searchState = searchState.copy(selectedUri = uri)
                                            },
                                        )
                                    },
                            ),
                    ) {}
                }
            }
        }
        compose.waitForIdle()
        val banner = compose.onNodeWithText("Turn left onto Rudolf-Brun-Brücke.").getUnclippedBoundsInRoot()
        val backBounds = compose.onNodeWithContentDescription("Back").getUnclippedBoundsInRoot()
        assertTrue("banner bottom=${banner.bottom} overlaps sheet back top=${backBounds.top}", banner.bottom <= backBounds.top)

        // Step 1: Back from picked station returns to the results list.
        compose.onNodeWithText("Add stop").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()
        assertEquals(listOf("select:none"), events)

        // Step 2: Back from results list returns to tiles; Close from tiles exits search.
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Add a stop along your route").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()
        assertEquals(listOf("select:none", "tiles", "close"), events)
    }

    @Test
    fun rerankingAfterDetoursKeepsTopRowUnclippedAtTopOfList() {
        val rowA =
            AlongRoutePlace(
                result =
                    SearchResult(
                        place = PlaceRef("osm:node/1", "First Reranked", GeoPoint(45.46, 9.19), null, PlaceSource.Map),
                        kind = PlaceKind.Fuel,
                    ),
                detourMeters = 200.0,
                alongMeters = 800.0,
                detourSeconds = 60.0,
            )
        val rowB =
            AlongRoutePlace(
                result =
                    SearchResult(
                        place = PlaceRef("osm:node/2", "Initially Closest", GeoPoint(45.47, 9.20), null, PlaceSource.Map),
                        kind = PlaceKind.Fuel,
                    ),
                detourMeters = 40.0,
                alongMeters = 1_500.0,
                detourSeconds = 240.0,
            )
        val rowC =
            AlongRoutePlace(
                result =
                    SearchResult(
                        place = PlaceRef("osm:node/3", "Third Stop", GeoPoint(45.48, 9.21), null, PlaceSource.Map),
                        kind = PlaceKind.Fuel,
                    ),
                detourMeters = 300.0,
                alongMeters = 2_200.0,
                detourSeconds = 300.0,
            )
        val rowD =
            AlongRoutePlace(
                result =
                    SearchResult(
                        place = PlaceRef("osm:node/4", "Fourth Stop", GeoPoint(45.49, 9.22), null, PlaceSource.Map),
                        kind = PlaceKind.Fuel,
                    ),
                detourMeters = 400.0,
                alongMeters = 2_800.0,
                detourSeconds = 360.0,
            )
        var state by mutableStateOf(
            AlongRouteState(
                open = true,
                query = "Fuel",
                activeTile = AlongRouteTile.Fuel,
                computingDetours = true,
                results =
                    listOf(
                        rowB.copy(detourSeconds = null),
                        rowC.copy(detourSeconds = null),
                        rowD.copy(detourSeconds = null),
                        rowA.copy(detourSeconds = null),
                    ),
            ),
        )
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
                    guidance =
                        GuidanceFixtures.ui(
                            alongRouteSearch =
                                GuidanceSearchUi(
                                    state = state,
                                    onClose = {},
                                    onBackToTiles = {},
                                    onPickTile = {},
                                    onSubmitQuery = {},
                                    onPickPlace = {},
                                ),
                        ),
                ) {}
            }
        }
        compose.waitForIdle()
        // Re-order when detours arrive: rowA moves to index 0 ahead of rowB.
        state = state.copy(computingDetours = false, results = listOf(rowA, rowB, rowC, rowD))
        compose.waitForIdle()

        val headerBounds = compose.onNodeWithText("Fuel").getUnclippedBoundsInRoot()
        val topRowBounds = compose.onNodeWithText("First Reranked").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(
            "top row clipped above header: headerBottom=${headerBounds.bottom} vs rowTop=${topRowBounds.top}",
            topRowBounds.top >= headerBounds.bottom,
        )
    }
}

/**
 * With Android's "Remove animations" (duration scale 0) guidance is there as soon as it starts, shows
 * the next turn as soon as it changes, and is gone as soon as it ends.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class GuidanceWithoutAnimationsTest {
    private class Scale(
        override val scaleFactor: Float,
    ) : MotionDurationScale

    @get:Rule
    val compose = createComposeRule(effectContext = Scale(0f))

    private var guidance by mutableStateOf<GuidanceUi?>(null)

    private fun set(ui: GuidanceUi?) =
        compose.runOnUiThread {
            guidance = ui
            Snapshot.sendApplyNotifications()
        }

    private fun twoFrames() = repeat(2) { compose.mainClock.advanceTimeByFrame() }

    @Test
    fun theBannerAndTheBarAreThereAtOnceAndGoneAtOnce() {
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
                    guidance = guidance,
                ) {}
            }
        }
        twoFrames()
        compose.onNodeWithText("End").assertDoesNotExist()

        set(GuidanceFixtures.ui())
        twoFrames()
        compose.onNodeWithText("Turn left onto Rudolf-Brun-Brücke.").assertIsDisplayed()
        compose.onNodeWithText("End").assertIsDisplayed()

        // The next turn, and the map moved by the user.
        set(GuidanceFixtures.ui(GuidanceFixtures.onTheWay.copy(nextStep = 5, toNextStep = 300.0), following = false))
        twoFrames()
        compose.onNodeWithText("Turn right onto Seilergraben.").assertIsDisplayed()
        compose.onNodeWithText("Turn left onto Rudolf-Brun-Brücke.").assertDoesNotExist()
        compose.onNodeWithContentDescription("Re-centre").assertIsDisplayed()

        set(null)
        twoFrames()
        compose.onNodeWithText("End").assertDoesNotExist()
        compose.onNodeWithText("Turn right onto Seilergraben.").assertDoesNotExist()
        compose.onNodeWithContentDescription("Show my location").assertIsDisplayed()
    }
}

/**
 * At Android's largest font size (200 %), the tapped-place card and guidance stop rows show long
 * stop and place names whole instead of cutting them on one line.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class GuidanceCardsLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private fun assertShownWhole(vararg texts: String) {
        texts.forEach { text ->
            val nodes = compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes()
            assertTrue("'$text' is not displayed", nodes.isNotEmpty())
            nodes.forEach { node ->
                val layouts = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                val layout = layouts.single()
                assertFalse(
                    "'$text' is cut off",
                    layout.didOverflowHeight || (0 until layout.lineCount).any(layout::isLineEllipsized),
                )
            }
        }
    }

    @Test
    fun tappedPlaceCardShowsWholeTitleAndDetailWithCloseAtTopAndAddStopBelowAtLargeFont() {
        val tapped = mutableListOf<String>()
        val ui =
            GuidanceFixtures.ui(
                tapped = tapped,
                guidedPlace =
                    GuidedPlaceCardUi(
                        name = "Conditorei Schober & Café",
                        detail = "Café · Napfgasse 4, 8001 Zürich · 180 m",
                        canAddStop = true,
                        onAddStop = { tapped += "add" },
                        onClose = { tapped += "close" },
                    ),
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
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
                        guidance = ui,
                    ) {}
                }
            }
        }
        compose.waitForIdle()
        assertShownWhole("Conditorei Schober & Café", "Café · Napfgasse 4, 8001 Zürich · 180 m")
        val titleBounds = compose.onNodeWithText("Conditorei Schober & Café").getUnclippedBoundsInRoot()
        val addBounds = compose.onNodeWithText("Add stop").getUnclippedBoundsInRoot()
        val closeBounds = compose.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot()
        assertTrue("Close button should stay beside the title at top-end: $closeBounds vs $titleBounds", closeBounds.top < addBounds.top)
        assertTrue("Add stop should drop below the wrapped text: $addBounds vs $titleBounds", addBounds.top >= titleBounds.bottom)
        compose.onNodeWithText("Add stop").performClick()
        assertEquals(listOf("add"), tapped)
    }

    @Test
    fun tappedPlaceCardWithoutAddStopShowsWholeTitleAndDetailBesideCloseAtLargeFont() {
        val ui =
            GuidanceFixtures.ui(
                guidedPlace =
                    GuidedPlaceCardUi(
                        name = "Conditorei Schober & Café",
                        detail = "Café · Napfgasse 4, 8001 Zürich · 180 m",
                        canAddStop = false,
                        onAddStop = {},
                        onClose = {},
                    ),
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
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
                        guidance = ui,
                    ) {}
                }
            }
        }
        compose.waitForIdle()
        assertShownWhole("Conditorei Schober & Café", "Café · Napfgasse 4, 8001 Zürich · 180 m")
        compose.onNodeWithText("Add stop").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close").assertIsDisplayed()
    }

    @Test
    fun guidanceBarStopsShowWholeNamesCollapsedAndExpandedAtLargeFont() {
        val longStop = RouteStop("osm:node/2", GeoPoint(47.372, 8.545), "Conditorei Schober & Café", OsmId(OsmType.Node, 2))
        val base = GuidanceFixtures.ui(onSkipNextStop = {}, onRemoveStop = {})
        val ui =
            base.copy(
                placeName = "Kunsthaus Zürich Kunsthalle",
                directions = base.directions.copy(stops = listOf(longStop, RouteFixtures.stop1)),
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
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
                        guidance = ui,
                    ) {}
                }
            }
        }
        compose.waitForIdle()
        assertShownWhole("Next: Conditorei Schober & Café (+1)")
        compose.onNodeWithContentDescription("Stops").performClick()
        compose.waitForIdle()
        assertShownWhole("Conditorei Schober & Café", "Kunsthaus Zürich Kunsthalle")
    }

    private fun setLargeFontMap(ui: GuidanceUi) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme(darkTheme = false) {
                    PlaceholderMap(guidance = ui)
                }
            }
        }
        compose.waitForIdle()
    }

    private fun DpRect.overlaps(other: DpRect): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top

    private fun assertControlsVisibleAndClearOfBanner(
        screenHeight: androidx.compose.ui.unit.Dp,
        vararg labels: String,
    ) {
        val bannerBounds = compose.onNodeWithTag("guidance-banner", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val barBounds = compose.onNodeWithTag("guidance-bar", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertFalse("GuidanceBar ($barBounds) overlaps GuidanceBanner ($bannerBounds)", barBounds.overlaps(bannerBounds))
        val creditsNodes =
            compose
                .onAllNodes(
                    hasContentDescription("Map data", substring = true),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes()
        val creditsBounds =
            if (creditsNodes.isNotEmpty()) {
                compose.onNode(hasContentDescription("Map data", substring = true), useUnmergedTree = true).getUnclippedBoundsInRoot()
            } else {
                null
            }
        val buttonBounds =
            listOf("Voice guidance", "Search along route", "Re-centre").mapNotNull { desc ->
                val nodes = compose.onAllNodes(hasContentDescription(desc), useUnmergedTree = true).fetchSemanticsNodes()
                if (nodes.isNotEmpty()) {
                    desc to compose.onNodeWithContentDescription(desc).getUnclippedBoundsInRoot()
                } else {
                    null
                }
            }
        val cardNodes = compose.onAllNodesWithTag("guided-place-card", useUnmergedTree = true).fetchSemanticsNodes()
        if (cardNodes.isNotEmpty()) {
            val cardBounds = compose.onNodeWithTag("guided-place-card", useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertFalse("GuidedPlaceCard ($cardBounds) overlaps GuidanceBanner ($bannerBounds)", cardBounds.overlaps(bannerBounds))
            assertFalse("GuidedPlaceCard ($cardBounds) overlaps GuidanceBar ($barBounds)", cardBounds.overlaps(barBounds))
            if (creditsBounds != null) {
                assertFalse("GuidedPlaceCard ($cardBounds) overlaps Map data ($creditsBounds)", cardBounds.overlaps(creditsBounds))
            }
            buttonBounds.forEach { (desc, btnBounds) ->
                assertFalse("GuidedPlaceCard ($cardBounds) overlaps $desc ($btnBounds)", cardBounds.overlaps(btnBounds))
            }
        }
        val stopsCardNodes = compose.onAllNodesWithTag("guidance-stops-card", useUnmergedTree = true).fetchSemanticsNodes()
        if (stopsCardNodes.isNotEmpty()) {
            val stopsBounds = compose.onNodeWithTag("guidance-stops-card", useUnmergedTree = true).getUnclippedBoundsInRoot()
            assertFalse("GuidanceStopsCard ($stopsBounds) overlaps GuidanceBanner ($bannerBounds)", stopsBounds.overlaps(bannerBounds))
            assertFalse("GuidanceStopsCard ($stopsBounds) overlaps GuidanceBar ($barBounds)", stopsBounds.overlaps(barBounds))
            if (creditsBounds != null) {
                assertFalse("GuidanceStopsCard ($stopsBounds) overlaps Map data ($creditsBounds)", stopsBounds.overlaps(creditsBounds))
            }
            buttonBounds.forEach { (desc, btnBounds) ->
                assertFalse("GuidanceStopsCard ($stopsBounds) overlaps $desc ($btnBounds)", stopsBounds.overlaps(btnBounds))
            }
        }
        labels.forEach { label ->
            val node = compose.onNodeWithText(label)
            node.assertIsDisplayed()
            val bounds = node.getUnclippedBoundsInRoot()
            val clippedPx = node.fetchSemanticsNode().boundsInRoot
            val clippedHeight = with(compose.density) { clippedPx.height.toDp() }
            val height = bounds.bottom - bounds.top
            assertTrue("'$label' height $height < 48.dp: $bounds", height >= 48.dp)
            assertTrue("'$label' clipped height $clippedHeight < 48.dp: $clippedPx", clippedHeight >= 48.dp)
            assertTrue("'$label' clipped above screen: $bounds", bounds.top >= 0.dp)
            assertTrue("'$label' clipped below screen $screenHeight: $bounds", bounds.bottom <= screenHeight)
            assertFalse("'$label' ($bounds) overlaps banner ($bannerBounds)", bounds.overlaps(bannerBounds))
        }
    }

    @Test
    @Config(qualifiers = "w915dp-h412dp-land-notnight-mdpi")
    fun landscapePhoneLargeFontWithStopsOpenKeepsEndAndAddStopVisibleBelowBanner() {
        val base = GuidanceFixtures.ui(onSkipNextStop = {}, onRemoveStop = {}).copy(onSearchAlongRoute = {})
        val ui = base.copy(directions = base.directions.copy(stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2)))
        setLargeFontMap(ui)
        compose.onNodeWithContentDescription("Stops").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Central").assertIsDisplayed()
        compose.onNodeWithText("Skip stop").assertIsDisplayed()
        assertControlsVisibleAndClearOfBanner(screenHeight = 412.dp, "End", "Add stop")
        compose.onRoot().captureRoboImage("screenshots/guidance-stops-open-large-font-landscape-phone-light.png")
    }

    @Test
    @Config(qualifiers = "w915dp-h412dp-land-notnight-mdpi")
    fun landscapePhoneLargeFontWithLongDurationAndStopsOpenKeepsWrappedEndAndStopsVisible() {
        val base =
            GuidanceFixtures
                .ui(
                    progress = GuidanceFixtures.onTheWay.copy(secondsLeft = 6_120.0, metersLeft = 125_000.0),
                    onSkipNextStop = {},
                    onRemoveStop = {},
                ).copy(onSearchAlongRoute = {})
        val ui = base.copy(directions = base.directions.copy(stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2)))
        setLargeFontMap(ui)
        compose.onNodeWithContentDescription("Stops").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Central").assertIsDisplayed()
        assertControlsVisibleAndClearOfBanner(screenHeight = 412.dp, "End", "Add stop")
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-notnight-mdpi")
    fun narrowPhoneLargeFontWithStopsOpenKeepsEndAndAddStopVisibleBelowBanner() {
        val base = GuidanceFixtures.ui(onSkipNextStop = {}, onRemoveStop = {}).copy(onSearchAlongRoute = {})
        val ui = base.copy(directions = base.directions.copy(stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2)))
        setLargeFontMap(ui)
        compose.onNodeWithContentDescription("Stops").performClick()
        compose.waitForIdle()
        assertControlsVisibleAndClearOfBanner(screenHeight = 780.dp, "End", "Add stop")
        compose.onRoot().captureRoboImage("screenshots/guidance-stops-open-large-font-small-phone-light.png")
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-notnight-mdpi")
    fun narrowPhoneLargeFontWithSevenStopsOpenKeepsEndAndAddStopVisibleBelowBanner() {
        val manyStops =
            (1..7).map { idx ->
                RouteStop("osm:node/${100 + idx}", GeoPoint(47.37 + idx * 0.001, 8.54), "Stop $idx", OsmId(OsmType.Node, 100L + idx))
            }
        val base = GuidanceFixtures.ui(onSkipNextStop = {}, onRemoveStop = {}).copy(onSearchAlongRoute = {})
        val ui = base.copy(directions = base.directions.copy(stops = manyStops))
        setLargeFontMap(ui)
        compose.onNodeWithContentDescription("Stops").performClick()
        compose.waitForIdle()
        assertControlsVisibleAndClearOfBanner(screenHeight = 780.dp, "End", "Add stop")
    }

    @Test
    @Config(qualifiers = "w915dp-h412dp-land-notnight-mdpi")
    fun landscapePhoneLargeFontWithTappedPlaceCardHidesStopsAndClearsBanner() {
        val base = GuidanceFixtures.ui(following = false, onSkipNextStop = {}, onRemoveStop = {}).copy(onSearchAlongRoute = {})
        val ui =
            base.copy(
                directions = base.directions.copy(stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2)),
                guidedPlace =
                    GuidedPlaceCardUi(
                        name = "Conditorei Schober & Café Paradeplatz",
                        detail = "Café · Napfgasse 4, 8001 Zürich · 180 m ahead",
                        canAddStop = true,
                        onAddStop = {},
                        onClose = {},
                    ),
            )
        setLargeFontMap(ui)
        compose.onNodeWithText("Next:", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Stops").assertDoesNotExist()
        assertControlsVisibleAndClearOfBanner(screenHeight = 412.dp, "End", "Add stop")
        compose.onRoot().captureRoboImage("screenshots/guidance-tapped-place-large-font-landscape-phone-light.png")
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-notnight-mdpi")
    fun narrowPhoneLargeFontWithTappedPlaceCardHidesStopsAndClearsBanner() {
        val base = GuidanceFixtures.ui(onSkipNextStop = {}, onRemoveStop = {})
        val ui =
            base.copy(
                directions = base.directions.copy(stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2)),
                guidedPlace =
                    GuidedPlaceCardUi(
                        name = "Migros Central",
                        detail = "Supermarket · 180 m",
                        canAddStop = true,
                        onAddStop = {},
                        onClose = {},
                    ),
            )
        setLargeFontMap(ui)
        compose.onNodeWithText("Next:", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Stops").assertDoesNotExist()
        assertControlsVisibleAndClearOfBanner(screenHeight = 780.dp, "End", "Add stop")
        compose.onRoot().captureRoboImage("screenshots/guidance-tapped-place-large-font-small-phone-light.png")
    }

    @Test
    fun tappedPlaceCardBesideRowCentresCloseWithAddStop() {
        val ui =
            GuidanceFixtures.ui(
                guidedPlace =
                    GuidedPlaceCardUi(
                        name = "Bar",
                        detail = "Café",
                        canAddStop = true,
                        onAddStop = {},
                        onClose = {},
                    ),
            )
        setLargeFontMap(ui)
        val addBounds = compose.onNodeWithText("Add stop").getUnclippedBoundsInRoot()
        val closeBounds = compose.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot()
        val addCenterY = (addBounds.top + addBounds.bottom).value / 2f
        val closeCenterY = (closeBounds.top + closeBounds.bottom).value / 2f
        assertTrue(
            "Close ($closeBounds) should be vertically centred with Add stop ($addBounds)",
            kotlin.math.abs(addCenterY - closeCenterY) <= 1f,
        )
    }

    @Test
    fun stopsExpandedResetsForNextGuidanceSession() {
        val base = GuidanceFixtures.ui(onSkipNextStop = {}, onRemoveStop = {})
        val ui = base.copy(directions = base.directions.copy(stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2)))
        var shown by mutableStateOf<GuidanceUi?>(ui)
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                PlaceholderMap(guidance = shown)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Stops").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Stops ahead").assertIsDisplayed()

        shown = null
        compose.waitForIdle()
        shown = ui
        compose.waitForIdle()
        compose.onNodeWithText("Stops ahead").assertDoesNotExist()
        compose.onNodeWithText("Next: Central (+1)").assertIsDisplayed()
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w915dp-h412dp-land-notnight-mdpi")
class GuidanceOverlaySystemBarsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun DpRect.overlaps(other: DpRect): Boolean =
        left < other.right && right > other.left && top < other.bottom && bottom > other.top

    private fun showWithSystemBars(
        ui: GuidanceUi,
        topBarDp: Int = 24,
        bottomBarDp: Int = 24,
        leftBarDp: Int = 32,
        rightBarDp: Int = 0,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme(darkTheme = false) {
                    PlaceholderMap(guidance = ui)
                }
            }
        }
        val density = compose.activity.resources.displayMetrics.density
        val insets =
            WindowInsetsCompat
                .Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, (topBarDp * density).toInt(), 0, 0))
                .setInsets(
                    WindowInsetsCompat.Type.navigationBars(),
                    Insets.of(0, 0, (rightBarDp * density).toInt(), (bottomBarDp * density).toInt()),
                ).setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of((leftBarDp * density).toInt(), 0, 0, 0))
                .build()
        ViewCompat.dispatchApplyWindowInsets(
            compose.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0),
            insets,
        )
        compose.waitForIdle()
    }

    @Test
    fun landscapePhoneLargeFontWithSystemBarsAndAllThreeButtonsKeepsAddStopCloseAndButtonsUnclipped() {
        val ui =
            GuidanceFixtures
                .ui(
                    following = false,
                    voice = true,
                    guidedPlace =
                        GuidedPlaceCardUi(
                            name = "Conditorei Schober & Café Paradeplatz",
                            detail = "Café · Napfgasse 4, 8001 Zürich · 180 m ahead",
                            canAddStop = true,
                            onAddStop = {},
                            onClose = {},
                        ),
                ).copy(onSearchAlongRoute = {})
        showWithSystemBars(ui)
        val bannerBounds = compose.onNodeWithTag("guidance-banner", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val barBounds = compose.onNodeWithTag("guidance-bar", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val cardBounds = compose.onNodeWithTag("guided-place-card", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val creditsBounds =
            compose.onNode(hasContentDescription("Map data", substring = true), useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertFalse("GuidedPlaceCard ($cardBounds) overlaps GuidanceBanner ($bannerBounds)", cardBounds.overlaps(bannerBounds))
        assertFalse("GuidedPlaceCard ($cardBounds) overlaps GuidanceBar ($barBounds)", cardBounds.overlaps(barBounds))
        assertFalse("GuidedPlaceCard ($cardBounds) overlaps Map data ($creditsBounds)", cardBounds.overlaps(creditsBounds))
        listOf("Voice guidance", "Search along route", "Re-centre").forEach { desc ->
            val btnNode = compose.onNodeWithContentDescription(desc)
            btnNode.assertIsDisplayed()
            val btnBounds = btnNode.getUnclippedBoundsInRoot()
            assertFalse("GuidedPlaceCard ($cardBounds) overlaps $desc ($btnBounds)", cardBounds.overlaps(btnBounds))
            val btnClippedPx = btnNode.fetchSemanticsNode().boundsInRoot
            val btnHeight = with(compose.density) { btnClippedPx.height.toDp() }
            assertTrue("$desc height $btnHeight < 48.dp", btnHeight >= 48.dp)
            assertTrue("$desc right ${btnBounds.right} > 915.dp", btnBounds.right <= 915.dp)
        }
        val addNode = compose.onNodeWithText("Add stop")
        addNode.assertIsDisplayed()
        val addClippedPx = addNode.fetchSemanticsNode().boundsInRoot
        val addHeight = with(compose.density) { addClippedPx.height.toDp() }
        val addBounds = addNode.getUnclippedBoundsInRoot()
        assertTrue("Add stop clipped height $addHeight < 48.dp ($addClippedPx)", addHeight >= 48.dp)
        assertTrue("Add stop below screen: $addBounds", addBounds.bottom <= 412.dp)

        val closeNode = compose.onNodeWithContentDescription("Close")
        closeNode.assertIsDisplayed()
        val closeClippedPx = closeNode.fetchSemanticsNode().boundsInRoot
        val closeHeight = with(compose.density) { closeClippedPx.height.toDp() }
        val closeBounds = closeNode.getUnclippedBoundsInRoot()
        assertTrue("Close clipped height $closeHeight < 48.dp ($closeClippedPx)", closeHeight >= 48.dp)
        assertTrue("Close outside screen: $closeBounds", closeBounds.top >= 0.dp && closeBounds.bottom <= 412.dp)
    }

    @Test
    fun landscapePhoneLargeFontWithNoButtonsClearsMapDataWhenStopsOpen() {
        val base = GuidanceFixtures.ui(following = true, voice = null, onSkipNextStop = {}, onRemoveStop = {})
        val manyStops =
            (1..4).map { idx ->
                RouteStop("osm:node/${100 + idx}", GeoPoint(47.37 + idx * 0.001, 8.54), "Stop $idx", OsmId(OsmType.Node, 100L + idx))
            }
        val ui = base.copy(directions = base.directions.copy(stops = manyStops))
        showWithSystemBars(ui)
        compose.onNodeWithContentDescription("Stops").performClick()
        compose.waitForIdle()
        val stopsBounds = compose.onNodeWithTag("guidance-stops-card", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val creditsBounds =
            compose.onNode(hasContentDescription("Map data", substring = true), useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertFalse("GuidanceStopsCard ($stopsBounds) overlaps Map data ($creditsBounds)", stopsBounds.overlaps(creditsBounds))
    }

    @Test
    fun landscapePhoneLargeFontWithThreeButtonNavAndCutoutClearsAllButtonsAndMapData() {
        val ui =
            GuidanceFixtures
                .ui(
                    following = false,
                    voice = true,
                    guidedPlace =
                        GuidedPlaceCardUi(
                            name = "Conditorei Schober & Café Paradeplatz",
                            detail = "Café · Napfgasse 4, 8001 Zürich · 180 m ahead",
                            canAddStop = true,
                            onAddStop = {},
                            onClose = {},
                        ),
                ).copy(onSearchAlongRoute = {})
        showWithSystemBars(ui, topBarDp = 24, bottomBarDp = 0, leftBarDp = 48, rightBarDp = 48)
        val bannerBounds = compose.onNodeWithTag("guidance-banner", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val cardBounds = compose.onNodeWithTag("guided-place-card", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val creditsBounds =
            compose.onNode(hasContentDescription("Map data", substring = true), useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertFalse("GuidedPlaceCard ($cardBounds) overlaps GuidanceBanner ($bannerBounds)", cardBounds.overlaps(bannerBounds))
        assertFalse("GuidedPlaceCard ($cardBounds) overlaps Map data ($creditsBounds)", cardBounds.overlaps(creditsBounds))
        listOf("Voice guidance", "Search along route", "Re-centre").forEach { desc ->
            val btnNode = compose.onNodeWithContentDescription(desc)
            btnNode.assertIsDisplayed()
            val btnBounds = btnNode.getUnclippedBoundsInRoot()
            assertFalse("GuidedPlaceCard ($cardBounds) overlaps $desc ($btnBounds)", cardBounds.overlaps(btnBounds))
            assertTrue("$desc clipped on right: $btnBounds", btnBounds.right <= 915.dp - 48.dp)
        }
        val addHeight =
            with(compose.density) {
                compose
                    .onNodeWithText("Add stop")
                    .fetchSemanticsNode()
                    .boundsInRoot.height
                    .toDp()
            }
        val closeHeight =
            with(compose.density) {
                compose
                    .onNodeWithContentDescription("Close")
                    .fetchSemanticsNode()
                    .boundsInRoot.height
                    .toDp()
            }
        assertTrue("Add stop clipped height $addHeight < 48.dp", addHeight >= 48.dp)
        assertTrue("Close clipped height $closeHeight < 48.dp", closeHeight >= 48.dp)
    }

    @Test
    fun shortHeightWrappedPlaceCardKeepsCloseAndAddStopUnclippedWhileTextScrolls() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme(darkTheme = false) {
                    Box(Modifier.width(320.dp).heightIn(max = 150.dp)) {
                        GuidedPlaceCard(
                            GuidedPlaceCardUi(
                                name = "Conditorei Schober & Café Paradeplatz",
                                detail = "Café · Napfgasse 4, 8001 Zürich · 180 m ahead",
                                canAddStop = true,
                                onAddStop = {},
                                onClose = {},
                            ),
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        val cardBounds = compose.onNodeWithTag("guided-place-card", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("card height ${cardBounds.bottom - cardBounds.top} > 150.dp", cardBounds.bottom - cardBounds.top <= 150.dp)
        val addHeight =
            with(compose.density) {
                compose
                    .onNodeWithText("Add stop")
                    .fetchSemanticsNode()
                    .boundsInRoot.height
                    .toDp()
            }
        val closeHeight =
            with(compose.density) {
                compose
                    .onNodeWithContentDescription("Close")
                    .fetchSemanticsNode()
                    .boundsInRoot.height
                    .toDp()
            }
        assertTrue("Add stop clipped height $addHeight < 48.dp", addHeight >= 48.dp)
        assertTrue("Close clipped height $closeHeight < 48.dp", closeHeight >= 48.dp)
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-notnight-mdpi")
    fun compactLandscapePhoneLargeFontWithSystemBarsAndNoticeKeepsResultsSheetAboveZero() {
        val cafe =
            AlongRoutePlace(
                result =
                    SearchResult(
                        place =
                            PlaceRef(
                                uri = "osm:node/99",
                                name = "Café Odeon",
                                point = GeoPoint(47.3720, 8.5450),
                                osm = OsmId(OsmType.Node, 99),
                                source = PlaceSource.Photon,
                                category = "Café",
                                address = "Limmatquai 2",
                            ),
                        kind = PlaceKind.Cafe,
                    ),
                detourMeters = 20.0,
                alongMeters = 800.0,
                detourSeconds = 240.0,
            )
        val searchUi =
            GuidanceSearchUi(
                state =
                    AlongRouteState(
                        open = true,
                        query = "Coffee",
                        activeTile = AlongRouteTile.Coffee,
                        results = listOf(cafe),
                    ),
                onClose = {},
                onBackToTiles = {},
                onPickTile = {},
                onSubmitQuery = {},
                onPickPlace = {},
            )
        val ui =
            GuidanceFixtures
                .ui(following = false, voice = true, alongRouteSearch = searchUi)
                .copy(positionTrouble = PositionTrouble.Approximate, onFixPosition = {})
        showWithSystemBars(ui, topBarDp = 24, bottomBarDp = 24, leftBarDp = 0, rightBarDp = 0)
        val sheetNode = compose.onNodeWithText("Café Odeon")
        sheetNode.assertIsDisplayed()
        val sheetBounds =
            compose
                .onNodeWithText("Coffee")
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue("Results sheet header collapsed: $sheetBounds", sheetBounds.height > 0f)
        val closeBounds = compose.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot()
        val listBottom = sheetNode.getUnclippedBoundsInRoot().bottom
        assertTrue(
            "Results sheet height collapsed (${listBottom - closeBounds.top})",
            listBottom - closeBounds.top >= 100.dp,
        )
    }

    @Test
    @Config(qualifiers = "w360dp-h450dp-notnight-mdpi")
    fun plannedAlongRouteOverlayKeepsMeasuredButtonsClearOfTop() {
        val results =
            (1..8).map { idx ->
                AlongRoutePlace(
                    result =
                        SearchResult(
                            place =
                                PlaceRef(
                                    uri = "osm:node/${200 + idx}",
                                    name = "Overnight Place $idx",
                                    point = GeoPoint(47.37 + idx * 0.001, 8.54),
                                    osm = OsmId(OsmType.Node, 200L + idx),
                                    source = PlaceSource.Photon,
                                    category = "Caravan site",
                                    address = "Road $idx",
                                ),
                            kind = PlaceKind.CaravanSite,
                        ),
                    detourMeters = 100.0,
                    alongMeters = 20_000.0 + idx * 100.0,
                    detourSeconds = 120.0,
                )
            }
        val searchUi =
            GuidanceSearchUi(
                state =
                    AlongRouteState(
                        open = true,
                        query = "Overnight near 20:00",
                        activeTile = AlongRouteTile.Overnight,
                        offersOvernightFilter = true,
                        results = results,
                    ),
                onClose = {},
                onBackToTiles = {},
                onPickTile = {},
                onSubmitQuery = {},
                onPickPlace = {},
                hasTileSheet = false,
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme(darkTheme = false) {
                    PlaceholderMap(
                        plannedAlongSearch = searchUi,
                        controls = MapControlsUi(zoomButtons = true),
                    )
                }
            }
        }
        compose.waitForIdle()
        val zoomInBounds = compose.onNodeWithContentDescription("Zoom in").getUnclippedBoundsInRoot()
        assertTrue(
            "Zoom in ($zoomInBounds) needs 48.dp top clearance below top margin",
            zoomInBounds.top >= 16.dp + 48.dp + 4.dp,
        )
    }

    @Test
    @Config(qualifiers = "w360dp-h360dp-notnight-mdpi")
    fun plannedAlongRouteOverlayKeepsResultsSheetFloorOnShortNarrowPhone() {
        val results =
            (1..4).map { idx ->
                AlongRoutePlace(
                    result =
                        SearchResult(
                            place =
                                PlaceRef(
                                    uri = "osm:node/${300 + idx}",
                                    name = "Overnight Floor $idx",
                                    point = GeoPoint(47.37 + idx * 0.001, 8.54),
                                    osm = OsmId(OsmType.Node, 300L + idx),
                                    source = PlaceSource.Photon,
                                    category = "Caravan site",
                                    address = "Lane $idx",
                                ),
                            kind = PlaceKind.CaravanSite,
                        ),
                    detourMeters = 100.0,
                    alongMeters = 20_000.0 + idx * 100.0,
                    detourSeconds = 120.0,
                )
            }
        val searchUi =
            GuidanceSearchUi(
                state =
                    AlongRouteState(
                        open = true,
                        query = "Overnight",
                        activeTile = AlongRouteTile.Overnight,
                        results = results,
                    ),
                onClose = {},
                onBackToTiles = {},
                onPickTile = {},
                onSubmitQuery = {},
                onPickPlace = {},
                hasTileSheet = false,
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme(darkTheme = false) {
                    PlaceholderMap(
                        plannedAlongSearch = searchUi,
                        controls = MapControlsUi(zoomButtons = true),
                    )
                }
            }
        }
        compose.waitForIdle()
        val sheetNode = compose.onNodeWithText("Overnight Floor 1")
        sheetNode.assertIsDisplayed()
        val closeBounds = compose.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot()
        val listBottom = sheetNode.getUnclippedBoundsInRoot().bottom
        assertTrue(
            "Results sheet height collapsed (${listBottom - closeBounds.top})",
            listBottom - closeBounds.top >= 100.dp,
        )
    }

    @Test
    fun cameraWarningStripShowsSpeedLimitAverageZoneDangerZoneAndHidesWhenNull() {
        var warning by mutableStateOf<CameraWarning?>(
            CameraWarning("cam:Speed:800", CameraKind.Speed, metersAhead = 250.0, maxSpeed = 50),
        )
        compose.setContent {
            PubkyMapsTheme {
                CameraWarningStrip(warning)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("camera-warning-strip").assertIsDisplayed()
        compose.onNodeWithTag("camera-warning-strip").assert(hasText("Speed camera\u00A0· 250\u00A0m") and hasText("50 km/h"))
        compose.onNodeWithText("Speed camera\u00A0· 250\u00A0m").assertIsDisplayed()
        compose.onNodeWithText("50 km/h").assertIsDisplayed()

        warning = CameraWarning("cam:AverageSpeed:900", CameraKind.AverageSpeed, metersAhead = 1_200.0, maxSpeed = 80, inZone = true)
        compose.waitForIdle()
        compose.onNodeWithText("Average speed zone\u00A0· 1.2\u00A0km left").assertIsDisplayed()
        compose.onNodeWithText("80 km/h").assertIsDisplayed()

        warning = CameraWarning("zone:1200", kind = null, metersAhead = null, inZone = true)
        compose.waitForIdle()
        compose.onNodeWithText("Danger zone").assertIsDisplayed()

        warning = null
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithTag("camera-warning-strip").fetchSemanticsNodes().size)
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-notnight-mdpi")
    fun cameraWarningStripWrapsCleanlyAt200PercentFont() {
        val warning = CameraWarning("cam:SpeedAndRedLight:100", CameraKind.SpeedAndRedLight, metersAhead = 350.0, maxSpeed = 50)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    CameraWarningStrip(warning)
                }
            }
        }
        compose.waitForIdle()
        val words =
            compose
                .onNodeWithText(
                    "Speed and red light camera\u00A0· 350\u00A0m",
                    useUnmergedTree = true,
                ).assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        val limit = compose.onNodeWithText("50 km/h", useUnmergedTree = true).assertIsDisplayed().getUnclippedBoundsInRoot()
        // The limit sits under the words, so they keep the row's width instead of a few letters a line.
        assertTrue("the limit ${limit.top} is under the words ${words.bottom}", limit.top >= words.bottom)
        // The pill starts where the words do; its text sits inside the pill's 8 dp padding.
        assertEquals(words.left.value + 8f, limit.left.value, 0.5f)
    }

    @Test
    fun cameraWarningStripKeepsTheLimitBesideTheWordsAtTheNormalFont() {
        compose.setContent {
            PubkyMapsTheme {
                CameraWarningStrip(CameraWarning("cam:Speed:1", CameraKind.Speed, metersAhead = 250.0, maxSpeed = 50))
            }
        }
        compose.waitForIdle()
        val words = compose.onNodeWithText("Speed camera\u00A0· 250\u00A0m", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val limit = compose.onNodeWithText("50 km/h", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("the limit ${limit.left} is beside the words ${words.right}", limit.left >= words.right)
    }

    @Test
    @Config(qualifiers = "w280dp-h640dp-notnight-mdpi")
    fun cameraWarningStripWrapsCleanlyWithMphAt200PercentFontOnNarrowPhone() {
        val warning =
            CameraWarning(
                "cam:SpeedAndRedLight:100",
                CameraKind.SpeedAndRedLight,
                metersAhead = 402.336,
                maxSpeed = 60,
                maxSpeedMph = true,
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme(distanceUnit = DistanceUnit.MilesFeet) {
                    CameraWarningStrip(warning)
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("camera-warning-strip").assertIsDisplayed()
        compose.onNodeWithText("60 mph").assertIsDisplayed()
        compose.onNodeWithText("Speed and red light camera", substring = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-land-notnight-mdpi")
    fun cameraWarningStripDoesNotOverlapStopsCardOrEndButtonInShortLandscape() {
        val base = GuidanceFixtures.ui(voice = true, onSearchAlongRoute = {})
        val ui =
            base.copy(
                directions =
                    base.directions.copy(
                        stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2),
                        cameraWarning = CameraWarning("cam:Speed:800", CameraKind.Speed, metersAhead = 250.0, maxSpeed = 50),
                    ),
            )
        compose.setContent {
            PubkyMapsTheme {
                PlaceholderMap(guidance = ui)
            }
        }
        compose.waitForIdle()
        val stripBounds = compose.onNodeWithTag("camera-warning-strip").getUnclippedBoundsInRoot()
        val endBounds = compose.onNodeWithText("End").getUnclippedBoundsInRoot()
        assertTrue(stripBounds.bottom <= endBounds.top)
    }
}
