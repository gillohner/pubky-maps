package to.pubky.maps.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.map.MapDataUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.routeCredits
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.RouteProgress
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.PubkyMapsTheme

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
                    onOpenSettings = {},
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
        compose.onNodeWithText("3 min · 870 m").assertIsDisplayed()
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
    fun whileANewRouteIsAskedForTheRouteStillSaysWhatIsLeftAndOffersNoOther() {
        guiding(GuidanceFixtures.ui(GuidanceFixtures.onTheWay.copy(offRoute = true, offBy = 120.0), rerouting = true))
        compose.onNodeWithText("Finding a new route…").assertIsDisplayed()
        compose.onNodeWithText("You're about 120 m off the route").assertIsDisplayed()
        compose.onNodeWithText("Find a new route").assertDoesNotExist()
        compose.onNodeWithText("3 min · 870 m").assertIsDisplayed()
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
        compose.onNodeWithText("3 min · 870 m").assertIsDisplayed()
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
        compose.onNodeWithText("5 min · 1.4 km").assertExists()
        compose.onNodeWithText("End").assertExists()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithText("5 min · 1.4 km").assertDoesNotExist()
        compose.onNodeWithContentDescription("Swap start and destination").assertDoesNotExist()
        assertEquals(3, tapTargets().size)
        guidance = null
        compose.waitForIdle()
        compose.onNodeWithText("End").assertDoesNotExist()
        compose.onNodeWithContentDescription("Swap start and destination").assertIsDisplayed()
        compose.onNodeWithText("5 min · 1.4 km").assertIsDisplayed()
    }

    @Test
    fun arrivedTheBannerNamesThePlace() {
        guiding(GuidanceFixtures.ui(GuidanceFixtures.onTheWay.copy(arrived = true, metersLeft = 5.0, toNextStep = 5.0)))
        compose.onNodeWithText("You have arrived").assertIsDisplayed()
        compose.onNodeWithText(RouteFixtures.PLACE_NAME).assertIsDisplayed()
        // The bar says when, not a minute and metres left under "You have arrived".
        compose.onNodeWithText("Arrived at 12:05").assertIsDisplayed()
        compose.onNodeWithText("Arrive at 12:05").assertDoesNotExist()
        compose.onNodeWithText(" min · ", substring = true).assertDoesNotExist()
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
        compose.onNodeWithText("6 min · 1.6 km").assertIsDisplayed()
        compose.onNodeWithText("destination", substring = true, ignoreCase = true).assertDoesNotExist()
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
                    onOpenSettings = {},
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
