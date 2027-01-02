package to.pubky.maps.android

import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.InMemoryRecentSearchStore
import to.pubky.maps.search.OVERNIGHT_QUERY
import to.pubky.maps.search.OvernightFilter
import to.pubky.maps.search.OvernightFilters
import to.pubky.maps.search.OvernightSpotExtras
import to.pubky.maps.search.PhotonPlace
import to.pubky.maps.search.PinakesAnswer
import to.pubky.maps.search.PinakesPlace
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.PlaceSearch
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchCategory
import to.pubky.maps.search.SearchController
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchScope
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.SourceState
import to.pubky.maps.search.snapToRestoredPage
import to.pubky.maps.ui.PubkyMapsTheme

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class OvernightViewTest {
    @get:Rule
    val compose = createComposeRule()

    private val ulm = GeoPoint(48.401, 9.987)

    private fun overnightSpot(
        id: Long,
        name: String,
        kindLabel: String,
        kind: PlaceKind,
        facts: Map<String, String>,
        latOffset: Double = 0.0,
        pinakesRank: Int? = null,
    ): SearchResult {
        val osm = OsmId(OsmType.Node, id)
        return SearchResult(
            place =
                PlaceRef(
                    uri = osm.url,
                    name = name,
                    point = GeoPoint(ulm.lat + latOffset, ulm.lon + latOffset),
                    osm = osm,
                    source = PlaceSource.Map,
                    category = kindLabel,
                    facts = facts,
                ),
            osmDetails = OsmDetails.from(facts),
            kind = kind,
            pinakesRank = pinakesRank,
        )
    }

    private val spot1 =
        overnightSpot(
            id = 501L,
            name = "Wohnmobilstellplatz Donaubad",
            kindLabel = "Caravan site",
            kind = PlaceKind.CaravanSite,
            facts =
                mapOf(
                    "tourism" to "caravan_site",
                    "power_supply" to "yes",
                    "water_point" to "yes",
                    "sanitary_dump_station" to "yes",
                    "maxlength" to "8.5",
                    "fee" to "yes",
                    "charge" to "15 EUR",
                ),
            pinakesRank = 0,
        )

    private val spot2 =
        overnightSpot(
            id = 502L,
            name = "Parkplatz Donauhalle",
            kindLabel = "Parking",
            kind = PlaceKind.Parking,
            facts =
                mapOf(
                    "amenity" to "parking",
                    "motorhome" to "designated",
                    "water_point" to "yes",
                    "fee" to "no",
                ),
            latOffset = 0.01,
        )

    private val extras =
        mapOf(
            spot1.place.uri to OvernightSpotExtras(photoUrl = "https://example.org/donaubad.jpg", stars = 4.6, reviewCount = 12),
            spot2.place.uri to OvernightSpotExtras(stars = 4.2, reviewCount = 4),
        )

    @Composable
    private fun Harness(
        search: SearchState,
        actions: SearchActions,
        spotExtras: Map<String, OvernightSpotExtras> = extras,
    ) {
        val dark = isSystemInDarkTheme()
        PubkyMapsTheme {
            CompositionLocalProvider(LocalRemoteImage provides StandInImage) {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = dark)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    search =
                        MapSearch(
                            state = search,
                            recents = emptyList(),
                            userLocation = ulm,
                            actions = actions,
                            overnightExtras = spotExtras,
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(dark)))
                }
            }
        }
    }

    @Test
    fun threeTapsFromIdleMapOpensSearchTapsOvernightAndStartsDirections() {
        var search by mutableStateOf(SearchState())
        var directedUri: String? = null
        val actions =
            SearchActions(
                onStartEditing = { search = search.copy(mode = SearchMode.Editing) },
                onOvernight = {
                    search =
                        search.copy(
                            mode = SearchMode.Results,
                            query = OVERNIGHT_QUERY,
                            resultsQuery = OVERNIGHT_QUERY,
                            results = listOf(spot1, spot2),
                            overnightView = true,
                            listsStaySpots = true,
                            focusedOvernightUri = spot1.place.uri,
                            photon = SourceState.Answered,
                            pinakes = SourceState.Answered,
                        )
                },
                onDirections = { result -> directedUri = result.place.uri },
            )
        compose.setContent { Harness(search = search, actions = actions) }
        compose.waitForIdle()

        // Tap 1: open Search from idle map.
        compose.onNode(hasSetTextAction()).performClick()
        compose.waitForIdle()

        // Tap 2: open dedicated Overnight view from the Search page.
        compose.onNode(hasText("Overnight") and hasClickAction()).performClick()
        compose.waitForIdle()

        for (filter in OvernightFilter.entries) {
            scrollFilterRowTo(filter)
            compose.onNode(hasContentDescription(filter.label)).assertExists().assertIsToggleable()
        }
        scrollFilterRowTo(OvernightFilter.Free)
        compose.onNodeWithContentDescription(OvernightFilter.Power.label).assertIsOff()
        compose.onNodeWithText("Wohnmobilstellplatz Donaubad").assertIsDisplayed()
        compose.onNodeWithText("4.6", substring = true).assertExists()
        compose.onNodeWithText("15\u00A0EUR").assertExists()
        compose.onNodeWithText("1 of 2").assertExists()

        // Tap 3: start Directions straight from the bottom card.
        compose.onAllNodesWithText("Directions").onFirst().performClick()
        assertEquals(spot1.place.uri, directedUri)
    }

    @Test
    fun swipingPagerFocusesNextSpotAndEmptyStateOffersClearFilters() {
        var search by mutableStateOf(
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                results = listOf(spot1, spot2),
                overnightView = true,
                listsStaySpots = true,
                focusedOvernightUri = spot1.place.uri,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
            ),
        )
        var focusedUri by mutableStateOf<String?>(null)
        var clearedFilters = 0
        compose.setContent {
            Harness(
                search = search,
                actions =
                    SearchActions(
                        onFocusOvernight = { focusedUri = it.place.uri },
                        onClearOvernightFilters = { clearedFilters++ },
                    ),
            )
        }
        compose.waitForIdle()

        compose.onNodeWithText("1 of 2").assertExists()
        compose.onNodeWithText("Wohnmobilstellplatz Donaubad").performTouchInput { swipeLeft() }
        compose.waitForIdle()

        assertEquals(spot2.place.uri, focusedUri)
        compose.onNodeWithText("Parkplatz Donauhalle").assertIsDisplayed()
        compose.onNodeWithText("Free").assertExists()
        compose.onNodeWithText("2 of 2").assertExists()

        search =
            search.copy(
                results = emptyList(),
                filters = SearchFilters(overnight = OvernightFilters(dump = true)),
            )
        compose.waitForIdle()

        compose.onNodeWithText("Clear filters").performClick()
        assertEquals(1, clearedFilters)
    }

    @Test
    fun largeFont200WrapsCardCleanlyWithoutClippingOrTinyFilterTargets() {
        val state =
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                results = listOf(spot1, spot2),
                overnightView = true,
                listsStaySpots = true,
                focusedOvernightUri = spot1.place.uri,
                filters = SearchFilters(overnight = OvernightFilters(power = true)),
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
            )
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2f)) {
                Harness(search = state, actions = SearchActions())
            }
        }
        compose.waitForIdle()

        compose.onNodeWithContentDescription(OvernightFilter.Power.label).assertIsOn()
        compose.onNodeWithContentDescription(OvernightFilter.Free.label).assertIsOff()
        for (filter in OvernightFilter.entries) {
            scrollFilterRowTo(filter)
            val bounds = compose.onNodeWithContentDescription(filter.label).getUnclippedBoundsInRoot()
            assertTrue("${filter.label} width ${bounds.right - bounds.left}", bounds.right - bounds.left >= 47.dp)
            assertTrue("${filter.label} height ${bounds.bottom - bounds.top}", bounds.bottom - bounds.top >= 47.dp)
        }
        val titleBounds = compose.onAllNodesWithText("Wohnmobilstellplatz Donaubad").onFirst().getUnclippedBoundsInRoot()
        val directionsBounds = compose.onAllNodesWithText("Directions").onFirst().getUnclippedBoundsInRoot()
        assertTrue("title fits screen: $titleBounds", titleBounds.left >= 0.dp && titleBounds.right <= 412.dp)
        assertTrue(
            "Directions fits screen: $directionsBounds",
            directionsBounds.left >= 0.dp && directionsBounds.right <= 412.dp && directionsBounds.bottom <= 915.dp,
        )
        compose.onNodeWithText("4.6", substring = true).assertExists()
        compose.onNodeWithText("15\u00A0EUR").assertExists()
        compose.onNodeWithText("1 of 2").assertExists()
    }

    @Test
    fun initialFirstCardDoesNotTriggerFocusAndFreeFilterShowsWordFree() {
        val focused = mutableListOf<String>()
        val state =
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                results = listOf(spot1, spot2),
                overnightView = true,
                listsStaySpots = true,
                focusedOvernightUri = null,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
                overpass = SourceState.Answered,
            )
        compose.setContent {
            Harness(
                search = state,
                actions = SearchActions(onFocusOvernight = { focused += it.place.uri }),
            )
        }
        compose.waitForIdle()

        assertTrue("Expected no focus callback for unchosen first card, got $focused", focused.isEmpty())
        val freeNode = compose.onNodeWithContentDescription(OvernightFilter.Free.label)
        val freeBounds = freeNode.getUnclippedBoundsInRoot()
        val freeHeight = freeBounds.bottom - freeBounds.top
        val freeWidth = freeBounds.right - freeBounds.left
        assertTrue("Free filter should be >= 47 dp tall: $freeBounds", freeHeight >= 47.dp)
        assertTrue("Free filter pill should be wider than tall: $freeBounds", freeWidth > freeHeight)
        assertFalse(
            "Free filter pill should not duplicate Text semantics alongside contentDescription",
            androidx.compose.ui.semantics.SemanticsProperties.Text in freeNode.fetchSemanticsNode().config,
        )
    }

    @Test
    fun filteringOutFocusedCardDownToOneSpotDoesNotFocusUnchosenFirstCard() {
        val spot3 =
            overnightSpot(
                id = 503L,
                name = "Only On Page Three",
                kindLabel = "Caravan site",
                kind = PlaceKind.CaravanSite,
                facts = mapOf("tourism" to "caravan_site"),
                latOffset = 0.02,
            )
        var search by mutableStateOf(
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                results = listOf(spot1, spot2, spot3),
                overnightView = true,
                listsStaySpots = true,
                focusedOvernightUri = spot3.place.uri,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
                overpass = SourceState.Answered,
            ),
        )
        val focused = mutableListOf<String>()
        compose.setContent {
            Harness(
                search = search,
                actions = SearchActions(onFocusOvernight = { focused += it.place.uri }),
            )
        }
        compose.waitForIdle()
        assertTrue(focused.isEmpty())

        // Filter removes spot2 and spot3 so listed shrinks to [spot1] and focusedOvernightUri clears.
        search = search.copy(results = listOf(spot1), focusedOvernightUri = null)
        compose.waitForIdle()

        assertTrue("Expected unchosen first card not to trigger focus, got $focused", focused.isEmpty())
    }

    @Test
    fun sourceFailureShowsMutedStatusLineWithResultsAndHidesWhenAllAnswered() {
        var search by mutableStateOf(
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                results = listOf(spot1, spot2),
                overnightView = true,
                listsStaySpots = true,
                photon = SourceState.Answered,
                pinakes = SourceState.Unreachable,
                overpass = SourceState.Answered,
            ),
        )
        compose.setContent { Harness(search = search, actions = SearchActions()) }
        compose.waitForIdle()

        compose.onNodeWithText("Wohnmobilstellplatz Donaubad").assertIsDisplayed()
        compose.onNodeWithText("Pubky places are not answering").assertIsDisplayed()

        search = search.copy(pinakes = SourceState.Answered, overpass = SourceState.Unreachable)
        compose.waitForIdle()
        compose.onNodeWithText("Map places are not answering").assertIsDisplayed()

        search = search.copy(overpass = SourceState.Answered)
        compose.waitForIdle()
        compose.onNodeWithText("Pubky places are not answering").assertDoesNotExist()
        compose.onNodeWithText("Map places are not answering").assertDoesNotExist()
    }

    @Test
    fun directionsHiddenWhenSpotHasNoPoint() {
        val noPointSpot =
            SearchResult(
                place = spot1.place.copy(point = null),
                osmDetails = spot1.osmDetails,
                kind = spot1.kind,
            )
        val state =
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                results = listOf(noPointSpot),
                overnightView = true,
                listsStaySpots = true,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
                overpass = SourceState.Answered,
            )
        compose.setContent { Harness(search = state, actions = SearchActions()) }
        compose.waitForIdle()

        compose.onNodeWithText("Wohnmobilstellplatz Donaubad").assertIsDisplayed()
        assertFalse(compose.onAllNodesWithText("Directions").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun lateAnswerWhileSwipingDoesNotPullCardBack() {
        val spot3 =
            overnightSpot(
                id = 503L,
                name = "Late Answer Spot",
                kindLabel = "Caravan site",
                kind = PlaceKind.CaravanSite,
                facts = mapOf("tourism" to "caravan_site", "fee" to "no"),
                latOffset = 0.02,
            )
        var search by mutableStateOf(
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                results = listOf(spot1, spot2),
                overnightView = true,
                listsStaySpots = true,
                focusedOvernightUri = spot1.place.uri,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
                overpass = SourceState.Loading,
            ),
        )
        var focusedUri by mutableStateOf<String?>(null)
        compose.setContent {
            Harness(
                search = search,
                actions =
                    SearchActions(
                        onFocusOvernight = {
                            focusedUri = it.place.uri
                            search = search.copy(focusedOvernightUri = it.place.uri)
                        },
                    ),
            )
        }
        compose.waitForIdle()

        // Drag spot1 past halfway toward spot2 without lifting the finger, then deliver a late
        // Overpass answer while the pager is still scrolling: it must not snap back to spot1.
        compose.onNodeWithText("Wohnmobilstellplatz Donaubad").performTouchInput {
            down(center)
            moveBy(
                androidx.compose.ui.geometry
                    .Offset(-width * 0.6f, 0f),
            )
        }
        search =
            search.copy(
                results = listOf(spot1, spot2, spot3),
                overpass = SourceState.Answered,
            )
        compose.onNodeWithText("Wohnmobilstellplatz Donaubad").performTouchInput {
            up()
        }
        compose.waitForIdle()

        assertEquals(spot2.place.uri, focusedUri)
        compose.onNodeWithText("Parkplatz Donauhalle").assertIsDisplayed()
    }

    @Test
    fun lateAnswerDuringPinTapScrollStillReachesTappedSpot() {
        val spot3 =
            overnightSpot(
                id = 503L,
                name = "Tapped Pin Spot",
                kindLabel = "Caravan site",
                kind = PlaceKind.CaravanSite,
                facts = mapOf("tourism" to "caravan_site", "fee" to "no"),
                latOffset = 0.02,
            )
        val spot4 =
            overnightSpot(
                id = 504L,
                name = "Late Fourth Spot",
                kindLabel = "Caravan site",
                kind = PlaceKind.CaravanSite,
                facts = mapOf("tourism" to "caravan_site"),
                latOffset = 0.03,
            )
        var search by mutableStateOf(
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                results = listOf(spot1, spot2, spot3),
                overnightView = true,
                listsStaySpots = true,
                focusedOvernightUri = spot1.place.uri,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
                overpass = SourceState.Loading,
            ),
        )
        val focused = mutableListOf<String>()
        compose.setContent {
            Harness(
                search = search,
                actions = SearchActions(onFocusOvernight = { focused += it.place.uri }),
            )
        }
        compose.waitForIdle()

        compose.mainClock.autoAdvance = false
        search = search.copy(focusedOvernightUri = spot3.place.uri)
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        // Late Overpass result arrives mid-animation: pager must finish scrolling to spot3.
        search =
            search.copy(
                results = listOf(spot1, spot2, spot3, spot4),
                overpass = SourceState.Answered,
            )
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        assertTrue("Expected no spurious intermediate focus, got $focused", focused.isEmpty())
        compose.onNodeWithText("Tapped Pin Spot").assertIsDisplayed()
        compose.onNodeWithText("3 of 4").assertExists()
    }

    @Test
    fun aTalkBackPageTurnThatInterruptsThePagersOwnScrollLeavesLaterTurnsToTheUser() {
        val spot3 =
            overnightSpot(
                id = 503L,
                name = "Third Spot",
                kindLabel = "Caravan site",
                kind = PlaceKind.CaravanSite,
                facts = mapOf("tourism" to "caravan_site", "fee" to "no"),
                latOffset = 0.02,
            )
        val spot4 =
            overnightSpot(
                id = 504L,
                name = "Fourth Spot",
                kindLabel = "Caravan site",
                kind = PlaceKind.CaravanSite,
                facts = mapOf("tourism" to "caravan_site"),
                latOffset = 0.03,
            )
        val lateSpot =
            overnightSpot(
                id = 505L,
                name = "Late Spot",
                kindLabel = "Caravan site",
                kind = PlaceKind.CaravanSite,
                facts = mapOf("tourism" to "caravan_site"),
                latOffset = 0.04,
            )
        var search by mutableStateOf(
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                results = listOf(spot1, spot2, spot3, spot4),
                overnightView = true,
                listsStaySpots = true,
                focusedOvernightUri = spot1.place.uri,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
                overpass = SourceState.Loading,
            ),
        )
        val focused = mutableListOf<String>()
        compose.setContent {
            Harness(
                search = search,
                actions = SearchActions(onFocusOvernight = { focused += it.place.uri }),
            )
        }
        compose.waitForIdle()
        val pager = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.PageRight))

        // A pin tap sends the pager to the second card; TalkBack's page turn takes the scroll over
        // (no drag, so nothing but the pager's own code can clear its mark) and lands on that card.
        val secondCardAtRest = compose.onNodeWithText("Parkplatz Donauhalle").getUnclippedBoundsInRoot().left
        compose.mainClock.autoAdvance = false
        search = search.copy(focusedOvernightUri = spot2.place.uri)
        // Frame by frame until the scroll has begun, under half way: the page turn then goes from the
        // first card to the second.
        val secondCard = compose.onNodeWithText("Parkplatz Donauhalle")
        var secondCardMoving = secondCardAtRest
        var frames = 0
        while (secondCardMoving == secondCardAtRest && frames++ < 30) {
            compose.mainClock.advanceTimeByFrame()
            secondCardMoving = secondCard.getUnclippedBoundsInRoot().left
        }
        assertTrue(
            "The pin tap's scroll runs, under half way: $secondCardAtRest -> $secondCardMoving",
            secondCardMoving < secondCardAtRest && secondCardMoving > secondCardAtRest / 2,
        )
        pager.performSemanticsAction(SemanticsActions.PageRight)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithText("Parkplatz Donauhalle").assertIsDisplayed()
        assertTrue("The second card was the pin tap's; got $focused", focused.isEmpty())

        // The next page turn is the user's: a late answer while it runs must not pull the pager back.
        compose.mainClock.autoAdvance = false
        val thirdCard = compose.onNodeWithText("Third Spot")
        val thirdCardAtRest = thirdCard.getUnclippedBoundsInRoot().left
        pager.performSemanticsAction(SemanticsActions.PageRight)
        // Past half way, where the pager already names the third card its current page.
        frames = 0
        while (thirdCard.getUnclippedBoundsInRoot().left > thirdCardAtRest / 2 && frames++ < 30) {
            compose.mainClock.advanceTimeByFrame()
        }
        assertTrue("The page turn runs past half way", thirdCard.getUnclippedBoundsInRoot().left <= thirdCardAtRest / 2)
        search = search.copy(results = listOf(spot1, spot2, spot3, spot4, lateSpot), overpass = SourceState.Answered)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        compose.onNodeWithText("Third Spot").assertIsDisplayed()
        assertEquals(listOf(spot3.place.uri), focused)
    }

    @Test
    fun measuredCardRoomIsOmittedDuringSkeletonAndGrowsAtLargeFont() {
        var search by mutableStateOf(
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                results = emptyList(),
                overnightView = true,
                listsStaySpots = true,
                photon = SourceState.Loading,
                pinakes = SourceState.Loading,
                overpass = SourceState.Loading,
            ),
        )
        var reportedRoom: androidx.compose.ui.unit.DpRect? = null
        var fontScale by mutableStateOf(1f)
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = fontScale)) {
                val dark = isSystemInDarkTheme()
                PubkyMapsTheme {
                    CompositionLocalProvider(LocalRemoteImage provides StandInImage) {
                        MapScreen(
                            attribution =
                                ServerDefaults.lists
                                    .mapStyles(darkTheme = dark)
                                    .first()
                                    .attribution,
                            mapUnavailable = false,
                            onRetryMap = {},
                            onMyLocation = {},
                            onOpenYou = {},
                            onUncoveredMap = { reportedRoom = it },
                            search =
                                MapSearch(
                                    state = search,
                                    recents = emptyList(),
                                    userLocation = ulm,
                                    actions = SearchActions(),
                                    overnightExtras = extras,
                                ),
                        ) {
                            Box(Modifier.fillMaxSize().background(placeholderMapColor(dark)))
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        assertEquals(null, reportedRoom)

        search =
            search.copy(
                results = listOf(spot1, spot2),
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
                overpass = SourceState.Answered,
            )
        compose.waitForIdle()
        val normalRoom = requireNotNull(reportedRoom)

        fontScale = 2f
        compose.waitForIdle()
        val largeFontRoom = requireNotNull(reportedRoom)
        assertTrue(
            "Expected taller card at 200% font to leave smaller uncovered bottom (${largeFontRoom.bottom} vs ${normalRoom.bottom})",
            largeFontRoom.bottom < normalRoom.bottom,
        )
    }

    private val filteredState =
        SearchState(
            mode = SearchMode.Results,
            query = OVERNIGHT_QUERY,
            resultsQuery = OVERNIGHT_QUERY,
            results = listOf(spot1, spot2),
            overnightView = true,
            listsStaySpots = true,
            focusedOvernightUri = spot1.place.uri,
            filters = SearchFilters(overnight = OvernightFilters(power = true)),
            photon = SourceState.Answered,
            pinakes = SourceState.Answered,
        )

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun onATabletEveryFilterSitsWholeBesideTheBarWithoutScrolling() {
        compose.setContent { Harness(search = filteredState, actions = SearchActions()) }
        compose.waitForIdle()

        val bar = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        for (filter in OvernightFilter.entries) {
            // Clipped bounds: a filter cut off at the row's end, or scrolled out of it, is narrower than its 48 dp.
            val bounds = compose.onNodeWithContentDescription(filter.label).getBoundsInRoot()
            assertTrue("${filter.label} whole in view: $bounds", bounds.right - bounds.left >= 47.dp && bounds.right <= 1280.dp)
            assertTrue("${filter.label} beside the bar ($bar): $bounds", bounds.left > bar.right && bounds.top < bar.bottom)
        }
        // As wide as its filters and their 16 dp end padding: the rest of the top edge is the map's to pan and tap.
        val row = compose.onNode(hasScrollToNodeAction() and filterRow).getBoundsInRoot()
        val last = compose.onNodeWithContentDescription(OvernightFilter.entries.last().label).getBoundsInRoot()
        assertTrue("row ends at its last filter ($last): $row", row.right <= last.right + 17.dp)
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp")
    fun onANarrowTabletTheFilterRowBesideTheBarScrollsOutToTheEndEdge() {
        compose.setContent { Harness(search = filteredState, actions = SearchActions()) }
        compose.waitForIdle()

        val bar = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        val row = compose.onNode(hasScrollToNodeAction() and filterRow).getBoundsInRoot()
        assertTrue("row beside the bar ($bar): $row", row.left > bar.right && row.top < bar.bottom)
        assertEquals("row to the screen's end edge", 800f, row.right.value, 0.5f)
        for (filter in OvernightFilter.entries) {
            scrollFilterRowTo(filter)
            val bounds = compose.onNodeWithContentDescription(filter.label).getBoundsInRoot()
            assertTrue("${filter.label} whole once scrolled to: $bounds", bounds.right - bounds.left >= 47.dp)
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun onATabletTheMapLeftInViewStartsUnderTheBarAsTheFiltersSitBesideIt() {
        var reportedRoom: androidx.compose.ui.unit.DpRect? = null
        compose.setContent {
            val dark = isSystemInDarkTheme()
            PubkyMapsTheme {
                CompositionLocalProvider(LocalRemoteImage provides StandInImage) {
                    MapScreen(
                        attribution =
                            ServerDefaults.lists
                                .mapStyles(darkTheme = dark)
                                .first()
                                .attribution,
                        mapUnavailable = false,
                        onRetryMap = {},
                        onMyLocation = {},
                        onOpenYou = {},
                        onUncoveredMap = { reportedRoom = it },
                        search =
                            MapSearch(
                                state = filteredState,
                                recents = emptyList(),
                                userLocation = ulm,
                                actions = SearchActions(),
                                overnightExtras = extras,
                            ),
                    ) {
                        Box(Modifier.fillMaxSize().background(placeholderMapColor(dark)))
                    }
                }
            }
        }
        compose.waitForIdle()

        val room = requireNotNull(reportedRoom)
        val filters = compose.onNode(hasScrollToNodeAction() and filterRow).getBoundsInRoot()
        // Under the 16 dp margin, the 56 dp bar and its 8 dp gap; not a filter row's height lower.
        assertEquals("room under the bar: $room", 80f, room.top.value, 0.5f)
        assertTrue("filters ($filters) above the room ($room)", filters.bottom <= room.top)
    }

    @Test
    fun onAPhoneTheFilterRowScrollsOutToTheScreenEdges() {
        compose.setContent { Harness(search = filteredState, actions = SearchActions()) }
        compose.waitForIdle()

        val bar = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        val row = compose.onNode(hasScrollToNodeAction() and filterRow).getBoundsInRoot()
        assertEquals("row from the screen's start edge", 0f, row.left.value, 0.5f)
        assertEquals("row to the screen's end edge", 412f, row.right.value, 0.5f)
        assertTrue("row under the bar ($bar): $row", row.top >= bar.bottom)
        val free = compose.onNodeWithContentDescription(OvernightFilter.Free.label).getBoundsInRoot()
        // The bar's field sits inside the bar; the bar itself starts at the map controls' 16 dp margin.
        assertEquals("first filter in line with the bar's start edge", 16f, free.left.value, 0.5f)
    }

    @Test
    fun emptyAreaShowsNoPlacesToStayAndShowNearestButtonAtNormalAndLargeFont() {
        var nearestClicks = 0
        val emptyState =
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                overnightView = true,
                resultsViewKnown = true,
                searchedThisArea = true,
                results = emptyList(),
                nearestOvernightElsewhere = spot2,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
                overpass = SourceState.Answered,
            )
        var showLarge by mutableStateOf(false)
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides if (showLarge) Density(base.density, fontScale = 2f) else base,
            ) {
                Harness(
                    search = emptyState,
                    actions = SearchActions(onShowNearestOvernight = { nearestClicks++ }),
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("No places to stay in this area").assertIsDisplayed()
        compose.onNodeWithText("Show nearest: Parkplatz Donauhalle, 1.3 km").assertIsDisplayed().performClick()
        assertEquals(1, nearestClicks)

        showLarge = true
        compose.waitForIdle()
        val buttonBounds = compose.onNodeWithText("Show nearest: Parkplatz Donauhalle, 1.3 km").getUnclippedBoundsInRoot()
        assertTrue(
            "Show nearest fits screen at 200 % font: $buttonBounds",
            buttonBounds.left >= 0.dp && buttonBounds.right <= 412.dp && buttonBounds.bottom <= 915.dp,
        )
    }

    @Test
    fun emptyAreaNamesTheOutageInsteadOfNoPlacesToStayWhenPinakesIsUnreachable() {
        emptyAreaWithOneSourceDown(pinakes = SourceState.Unreachable, overpass = SourceState.Answered)

        compose.onNodeWithText("Pubky places are not answering").assertIsDisplayed()
        compose.onNodeWithText("No places to stay in this area").assertDoesNotExist()
        compose.onNodeWithText("Show nearest: Wohnmobilstellplatz Donaubad", substring = true).assertIsDisplayed()
    }

    @Test
    fun emptyAreaNamesTheOutageInsteadOfNoPlacesToStayWhenOverpassIsUnreachable() {
        emptyAreaWithOneSourceDown(pinakes = SourceState.Answered, overpass = SourceState.Unreachable)

        compose.onNodeWithText("Map places are not answering").assertIsDisplayed()
        compose.onNodeWithText("No places to stay in this area").assertDoesNotExist()
        compose.onNodeWithText("Show nearest: Wohnmobilstellplatz Donaubad", substring = true).assertIsDisplayed()
    }

    @Test
    fun emptyAreaSaysNoPlacesToStayOfflineWhenTheOfflineMapsAnswered() {
        emptyAreaWithOneSourceDown(
            photon = SourceState.Unreachable,
            pinakes = SourceState.Unreachable,
            overpass = SourceState.Unreachable,
            offlineMaps = SourceState.Answered,
        )

        compose.onNodeWithText("No places to stay in this area").assertIsDisplayed()
        compose.onNodeWithText("Search is offline: places from your offline maps").assertIsDisplayed()
        compose.onNodeWithText("Show nearest: Wohnmobilstellplatz Donaubad", substring = true).assertIsDisplayed()
    }

    /** An Overnight view that Search this area left empty, with the sources in these states. */
    private fun emptyAreaWithOneSourceDown(
        pinakes: SourceState,
        overpass: SourceState,
        photon: SourceState = SourceState.Answered,
        offlineMaps: SourceState = SourceState.Idle,
    ) {
        val emptyState =
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                overnightView = true,
                resultsViewKnown = true,
                searchedThisArea = true,
                results = emptyList(),
                nearestOvernightElsewhere = spot1,
                photon = photon,
                pinakes = pinakes,
                overpass = overpass,
                offlineMaps = offlineMaps,
            )
        compose.setContent {
            Harness(
                search = emptyState,
                actions = SearchActions(onShowNearestOvernight = {}),
            )
        }
        compose.waitForIdle()
    }

    @Test
    fun unchosenFirstCardStaysDisplayedWhenLateNearerSpotIsInsertedBeforeIt() {
        val ulmBox = GeoBox(west = 9.95, south = 48.38, east = 10.03, north = 48.43)
        val ulmArea = SearchArea(centre = ulm, zoom = 13.0, halfDiagonalMeters = 3_000.0, view = ulmBox)
        val farPinakes =
            PinakesPlace(
                uri = spot2.place.uri,
                name = spot2.place.title,
                point = spot2.place.point!!,
                type = "Campground",
                osm = spot2.place.osm,
                collections = 1,
                rank = 0,
            )
        val nearOverpass =
            OfflinePlace(
                name = spot1.place.title,
                osm = spot1.place.osm,
                key = "tourism",
                value = "caravan_site",
                category = "Caravan site",
                point = spot1.place.point!!,
                facts = mapOf("tourism" to "caravan_site", "fee" to "no"),
            )
        val overpassGate = CompletableDeferred<Unit>()
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "photon")

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ) = SourceAnswer.Answered(PinakesAnswer(items = listOf(farPinakes)), "pinakes")

                override suspend fun overpassCategory(
                    category: SearchCategory,
                    area: SearchArea,
                ): SourceAnswer<List<OfflinePlace>> {
                    overpassGate.await()
                    return SourceAnswer.Answered(listOf(nearOverpass), "overpass")
                }
            }
        lateinit var controller: SearchController
        compose.setContent {
            val scope = rememberCoroutineScope()
            val c =
                remember {
                    SearchController(search, InMemoryRecentSearchStore(), scope, io = Dispatchers.Unconfined).also {
                        controller = it
                        it.searchOvernight(ulmArea)
                    }
                }
            val state by c.state.collectAsState()
            Harness(
                search = state,
                actions = SearchActions(onFocusOvernight = c::focusOvernightResult),
            )
        }
        compose.waitForIdle()

        compose.onNodeWithText("Parkplatz Donauhalle").assertIsDisplayed()
        compose.onNodeWithText("1 of 1").assertIsDisplayed()
        assertNull(controller.state.value.chosenOvernightResult)

        // Late nearer Overpass spot arrives at index 0: the card already on screen must stay in place.
        overpassGate.complete(Unit)
        compose.waitForIdle()

        compose.onNodeWithText("Parkplatz Donauhalle").assertIsDisplayed()
        compose.onNodeWithText("2 of 2").assertIsDisplayed()
        assertNull(controller.state.value.chosenOvernightResult)

        // Swiping back to page 1 reveals the nearer spot and records the user's explicit focus.
        compose.onNodeWithText("Parkplatz Donauhalle").performTouchInput { swipeRight() }
        compose.waitForIdle()

        compose.onNodeWithText("Wohnmobilstellplatz Donaubad").assertIsDisplayed()
        compose.onNodeWithText("1 of 2").assertIsDisplayed()
        assertEquals(
            spot1.place.uri,
            controller.state.value.chosenOvernightResult
                ?.place
                ?.uri,
        )
    }

    @Test
    fun restoringAfterRotationWhenANearerSpotArrivesSyncsWithoutFocusingRestoredPage() {
        val spot0 =
            overnightSpot(
                id = 500L,
                name = "Brand New Closer Spot",
                kindLabel = "Caravan site",
                kind = PlaceKind.CaravanSite,
                facts = mapOf("tourism" to "caravan_site"),
                latOffset = 0.001,
            )
        var search by mutableStateOf(
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                results = listOf(spot1, spot2),
                overnightView = true,
                listsStaySpots = true,
                focusedOvernightUri = null,
                heldOvernightUri = spot1.place.uri,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
                overpass = SourceState.Loading,
            ),
        )
        val focused = mutableListOf<String>()
        var updateOnDispose = false
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            DisposableEffect(Unit) {
                onDispose {
                    if (updateOnDispose) {
                        updateOnDispose = false
                        compose.mainClock.autoAdvance = false
                        search =
                            search.copy(
                                results = listOf(spot0, spot1, spot2),
                            )
                    }
                }
            }
            Harness(
                search = search,
                actions =
                    SearchActions(
                        onFocusOvernight = {
                            focused += it.place.uri
                            search = search.copy(focusedOvernightUri = it.place.uri, heldOvernightUri = null)
                        },
                    ),
            )
        }
        compose.waitForIdle()
        compose.onNodeWithText("Wohnmobilstellplatz Donaubad").assertIsDisplayed()
        compose.onNodeWithText("1 of 2").assertIsDisplayed()
        assertTrue(focused.isEmpty())

        // Recreate while a nearer spot arrives ahead of the held first spot: pause the clock in
        // onDispose so frame 0 of the restored composition is inspected before any animation settles.
        updateOnDispose = true
        restoration.emulateSavedInstanceStateRestore()
        compose.mainClock.advanceTimeByFrame()

        assertTrue("Expected no focus callback on restoration, got $focused", focused.isEmpty())
        assertNull(search.focusedOvernightUri)
        compose.onNodeWithText("Wohnmobilstellplatz Donaubad").assertIsDisplayed()
        compose.onNodeWithText("2 of 3").assertIsDisplayed()

        // Touching the pager right after restoration must not cancel into restored page 0 (spot0).
        compose.onNodeWithText("Wohnmobilstellplatz Donaubad").performTouchInput {
            down(center)
            moveBy(
                androidx.compose.ui.geometry
                    .Offset(-20f, 0f),
            )
            up()
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        assertTrue("Expected no focus callback after post-restore touch, got $focused", focused.isEmpty())
        assertNull(search.focusedOvernightUri)
        compose.onNodeWithText("Wohnmobilstellplatz Donaubad").assertIsDisplayed()
        compose.onNodeWithText("2 of 3").assertIsDisplayed()

        // Swiping back to page 0 (spot0) after restoration still focuses spot0 normally.
        compose.onNodeWithText("Wohnmobilstellplatz Donaubad").performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals(listOf(spot0.place.uri), focused)
        compose.onNodeWithText("Brand New Closer Spot").assertIsDisplayed()
        compose.onNodeWithText("1 of 3").assertIsDisplayed()
    }

    @Test
    fun restoringAfterRotationKeepsUserChosenSpotWhenANearerSpotArrives() {
        val spot0 =
            overnightSpot(
                id = 500L,
                name = "Brand New Closer Spot",
                kindLabel = "Caravan site",
                kind = PlaceKind.CaravanSite,
                facts = mapOf("tourism" to "caravan_site"),
                latOffset = 0.001,
            )
        var search by mutableStateOf(
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                results = listOf(spot1, spot2),
                overnightView = true,
                listsStaySpots = true,
                focusedOvernightUri = spot2.place.uri,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
                overpass = SourceState.Loading,
            ),
        )
        val focused = mutableListOf<String>()
        var updateOnDispose = false
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            DisposableEffect(Unit) {
                onDispose {
                    if (updateOnDispose) {
                        updateOnDispose = false
                        search =
                            search.copy(
                                results = listOf(spot0, spot1, spot2),
                                overpass = SourceState.Answered,
                            )
                    }
                }
            }
            Harness(
                search = search,
                actions =
                    SearchActions(
                        onFocusOvernight = {
                            focused += it.place.uri
                            search = search.copy(focusedOvernightUri = it.place.uri)
                        },
                    ),
            )
        }
        compose.waitForIdle()
        compose.onNodeWithText("Parkplatz Donauhalle").assertIsDisplayed()
        compose.onNodeWithText("2 of 2").assertIsDisplayed()
        assertTrue(focused.isEmpty())

        updateOnDispose = true
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()

        assertTrue("Expected no focus callback on restoration, got $focused", focused.isEmpty())
        assertEquals(spot2.place.uri, search.focusedOvernightUri)
        compose.onNodeWithText("Parkplatz Donauhalle").assertIsDisplayed()
        compose.onNodeWithText("3 of 3").assertIsDisplayed()
    }

    /**
     * The restored pager's first snap, taken over by a drag: an earlier scroll that ends slowly keeps
     * the snap waiting for the pager, and the drag then takes it. In the whole view the snap ends
     * inside one frame, before any drag can start, so the race is staged on the pager's own state.
     */
    private fun stageRestoreSnap(): Triple<PagerState, CoroutineScope, CompletableDeferred<Unit>> {
        lateinit var pager: PagerState
        lateinit var scope: CoroutineScope
        compose.setContent {
            pager = rememberPagerState(initialPage = 0) { 3 }
            scope = rememberCoroutineScope()
            HorizontalPager(state = pager, modifier = Modifier.fillMaxSize()) { Box(Modifier.fillMaxSize()) }
        }
        compose.waitForIdle()
        val earlierScrollEnds = CompletableDeferred<Unit>()
        compose.runOnIdle {
            scope.launch {
                pager.scroll {
                    try {
                        awaitCancellation()
                    } finally {
                        withContext(NonCancellable) { earlierScrollEnds.await() }
                    }
                }
            }
        }
        compose.waitForIdle()
        return Triple(pager, scope, earlierScrollEnds)
    }

    @Test
    fun aDragThatInterruptsTheRestoreSnapEndsTheSnapAndWins() {
        val (pager, scope, earlierScrollEnds) = stageRestoreSnap()
        var snapReturned = false
        var dragScrolled = false
        compose.runOnIdle {
            scope.launch {
                pager.snapToRestoredPage(2)
                snapReturned = true
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { scope.launch { pager.scroll(MutatePriority.UserInput) { dragScrolled = true } } }
        compose.waitForIdle()
        compose.runOnIdle { earlierScrollEnds.complete(Unit) }
        compose.waitForIdle()

        // The first sync ends (later swipes report their spot again) and the drag keeps the pager.
        assertTrue("The snap must return when a drag interrupts it", snapReturned)
        assertTrue(dragScrolled)
        assertEquals(0, pager.currentPage)
    }

    @Test
    fun aCancelOfTheCallerStillCancelsTheRestoreSnap() {
        val (pager, scope, earlierScrollEnds) = stageRestoreSnap()
        var snapReturned = false
        lateinit var caller: Job
        compose.runOnIdle {
            caller =
                scope.launch {
                    pager.snapToRestoredPage(2)
                    snapReturned = true
                }
        }
        compose.waitForIdle()
        compose.runOnIdle { caller.cancel() }
        compose.waitForIdle()
        compose.runOnIdle { earlierScrollEnds.complete(Unit) }
        compose.waitForIdle()

        // Keys changed: the sync stays open for the restarted effect.
        assertFalse(snapReturned)
        assertTrue(caller.isCancelled)
        assertEquals(0, pager.currentPage)
    }

    @Test
    fun zoomedOutOvernightViewOmitsQuietAndNatureFilters() {
        val search =
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                results = listOf(spot1),
                overnightView = true,
                listsStaySpots = false,
                focusedOvernightUri = spot1.place.uri,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
            )
        compose.setContent { Harness(search = search, actions = SearchActions()) }
        compose.waitForIdle()

        val row =
            SemanticsMatcher("overnight filter row without stay filters") {
                it.config.getOrNull(SemanticsProperties.CollectionInfo)?.columnCount == OvernightFilter.entries.size - 2
            }
        compose.onNode(hasScrollToNodeAction() and row).performScrollToNode(hasContentDescription(OvernightFilter.OpenNow.label))
        compose.waitForIdle()
        compose.onNodeWithContentDescription(OvernightFilter.Quiet.label).assertDoesNotExist()
        compose.onNodeWithContentDescription(OvernightFilter.Nature.label).assertDoesNotExist()
    }

    @Test
    fun zoomedOutOvernightViewKeepsSelectedNatureFilterOnlyToClearIt() {
        val search =
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                results = emptyList(),
                overnightView = true,
                listsStaySpots = false,
                filters = SearchFilters(overnight = OvernightFilters(nature = true)),
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
            )
        compose.setContent { Harness(search = search, actions = SearchActions()) }
        compose.waitForIdle()

        val row =
            SemanticsMatcher("overnight filter row keeping selected Nature only") {
                it.config.getOrNull(SemanticsProperties.CollectionInfo)?.columnCount == OvernightFilter.entries.size - 1
            }
        compose.onNode(hasScrollToNodeAction() and row).performScrollToNode(hasContentDescription(OvernightFilter.Nature.label))
        compose.waitForIdle()
        compose.onNodeWithContentDescription(OvernightFilter.Nature.label).assertIsOn()
        compose.onNodeWithContentDescription(OvernightFilter.Quiet.label).assertDoesNotExist()
    }

    /** The filter row: the one list with a column for each filter (its first item may have scrolled away). */
    private val filterRow =
        SemanticsMatcher("a row of every overnight filter") {
            it.config.getOrNull(SemanticsProperties.CollectionInfo)?.columnCount == OvernightFilter.entries.size
        }

    /** The row of filters scrolls sideways where they do not all fit: bring [filter] into view. */
    private fun scrollFilterRowTo(filter: OvernightFilter) {
        compose
            .onNode(hasScrollToNodeAction() and filterRow)
            .performScrollToNode(hasContentDescription(filter.label))
        compose.waitForIdle()
    }
}
