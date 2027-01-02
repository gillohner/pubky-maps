@file:OptIn(TestOnlyReset::class)

package to.pubky.maps.search

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import to.pubky.maps.config.TestOnlyReset
import to.pubky.maps.fuel.FuelCountriesAnswer
import to.pubky.maps.fuel.FuelCountryMeta
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelPriceEntry
import to.pubky.maps.fuel.FuelPriceLookup
import to.pubky.maps.fuel.FuelStation
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.fuel.LoadedFuelCountry
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.categoryUnmarkedIds
import to.pubky.maps.map.tileIdsOf
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.OfflinePlaceSearch
import to.pubky.maps.place.ChargerStatusIndex
import to.pubky.maps.place.ChargerStatusLoadResult
import to.pubky.maps.place.ChargerStatusLookup
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.KeptPlaceDetails
import to.pubky.maps.place.LiveChargerStatus
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.coroutines.CoroutineContext
import kotlin.math.abs
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SearchControllerTest {
    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    /**
     * Answers from the fixtures after [photonDelay] / [pinakesDelay] ms, or Unreachable when told to
     * fail; a request for the map in view after [viewDelay] ms, Photon's from [viewFixture].
     */
    private class FakeSearch : PlaceSearch {
        val photonQueries = ArrayList<String>()
        val pinakesQueries = ArrayList<Pair<String, String?>>()
        val pinakesFilters = ArrayList<SearchFilters>()
        val photonWithin = ArrayList<GeoBox?>()
        val pinakesWithin = ArrayList<GeoBox?>()
        var photonDelay = 100L
        var pinakesDelay = 200L
        var viewDelay = 500L
        var photonDown = false
        var pinakesDown = false
        var viewDown = false
        var fixture = "kunsthaus"
        var viewFixture: String? = null

        /** Pinakes knows none of the places (no Pinakes fixture for [fixture]). */
        var pinakesEmpty = false

        /** Photon answers with no place. */
        var photonEmpty = false

        /** Photon answers with these places in place of [fixture]'s. */
        var photonPlaces: List<PhotonPlace>? = null

        /** Pinakes answers with these cards in place of [fixture]'s. */
        var pinakesCards: List<PinakesPlace>? = null

        /** Tag facets Pinakes returns on the near / view answers. */
        var pinakesFacets: List<PinakesTagFacet> = emptyList()
        var pinakesViewFacets: List<PinakesTagFacet>? = null

        var overpassResult: SourceAnswer<List<OfflinePlace>> = SourceAnswer.Unreachable
        val overpassQueries = ArrayList<SearchCategory>()

        override suspend fun overpassCategory(
            category: SearchCategory,
            area: SearchArea,
        ): SourceAnswer<List<OfflinePlace>> {
            overpassQueries += category
            return overpassResult
        }

        /** Dynamic Pinakes responder when a test exercises filter transitions. */
        var pinakesResponder: ((query: String, within: GeoBox?, filters: SearchFilters) -> PinakesAnswer)? = null

        override suspend fun photon(
            query: String,
            area: SearchArea,
            within: GeoBox?,
        ): SourceAnswer<List<PhotonPlace>> {
            photonQueries += query
            photonWithin += within
            if (within != null) {
                delay(viewDelay)
                return if (viewDown) SourceAnswer.Unreachable else SourceAnswer.Answered(Fixtures.photon(viewFixture ?: fixture), "p")
            }
            delay(photonDelay)
            return when {
                photonDown -> SourceAnswer.Unreachable
                photonEmpty -> SourceAnswer.Answered(emptyList(), "p")
                photonPlaces != null -> SourceAnswer.Answered(photonPlaces!!, "p")
                else -> SourceAnswer.Answered(Fixtures.photon(fixture), "p")
            }
        }

        override suspend fun pinakes(
            query: String,
            area: SearchArea,
            viewer: String?,
            within: GeoBox?,
            filters: SearchFilters,
        ): SourceAnswer<PinakesAnswer> {
            pinakesQueries += query to viewer
            pinakesFilters += filters
            pinakesWithin += within
            delay(if (within != null) viewDelay else pinakesDelay)
            val down = if (within != null) viewDown else pinakesDown
            return when {
                down -> {
                    SourceAnswer.Unreachable
                }

                pinakesResponder != null -> {
                    SourceAnswer.Answered(pinakesResponder!!(query, within, filters), "k")
                }

                pinakesEmpty -> {
                    SourceAnswer.Answered(PinakesAnswer(), "k")
                }

                else -> {
                    val facets = if (within != null) pinakesViewFacets ?: pinakesFacets else pinakesFacets
                    SourceAnswer.Answered(PinakesAnswer(pinakesCards ?: Fixtures.pinakes(fixture), facets), "k")
                }
            }
        }
    }

    private val area = Fixtures.zurich
    private val search = FakeSearch()
    private val recents = InMemoryRecentSearchStore()

    private val health = ServiceHealth()

    /** The offline maps' places: [offlinePlaces] for every query, null as when no area can be searched. */
    private var offlinePlaces: List<OfflinePlace>? = null
    private var offlineCategoryPlaces: List<OfflinePlace>? = null
    private val offlineQueries = ArrayList<String>()
    private val offlineCategoryQueries = ArrayList<List<OsmTag>>()

    /** Whether the offline maps that answer hold street addresses (a downloaded region's search file does). */
    private val offline =
        object : OfflinePlaceSearch {
            override suspend fun search(
                query: String,
                area: SearchArea,
            ): List<OfflinePlace>? {
                offlineQueries += query
                return offlinePlaces
            }

            override suspend fun searchCategory(
                tags: List<OsmTag>,
                area: SearchArea,
                requiredFacts: Map<String, Set<String>>,
            ): List<OfflinePlace>? {
                offlineCategoryQueries += tags
                return offlineCategoryPlaces
            }
        }

    /** The opening hours and OSM facts the offline areas keep, by element; the elements each look-up asked for. */
    private var keptHours: Map<OsmId, String> = emptyMap()
    private var keptFacts: Map<OsmId, Map<String, String>> = emptyMap()
    private var keptAskedPlugs: Set<OsmId> = emptySet()
    private var keptHoursFail = false
    private var keptHoursDelay = 0L
    private val hoursAsked = ArrayList<Set<OsmId>>()
    private val hours =
        object : KeptOpeningHours {
            override suspend fun hoursOf(elements: Collection<OsmId>): Map<OsmId, String> {
                hoursAsked += elements.toSet()
                if (keptHoursDelay > 0L) delay(keptHoursDelay)
                if (keptHoursFail) error("the offline places db cannot be read")
                return keptHours.filterKeys { it in elements }
            }

            override suspend fun factsOf(elements: Collection<OsmId>): Map<OsmId, Map<String, String>> {
                if (keptFacts.isEmpty()) return emptyMap()
                hoursAsked += elements.toSet()
                if (keptHoursDelay > 0L) delay(keptHoursDelay)
                if (keptHoursFail) error("the offline places db cannot be read")
                return keptFacts.filterKeys { it in elements }
            }

            override suspend fun askedPlugsOf(elements: Collection<OsmId>): Set<OsmId> = keptAskedPlugs.filter { it in elements }.toSet()
        }

    private fun TestScope.controller(viewer: String? = null) =
        SearchController(
            search,
            recents,
            this,
            viewer = { viewer },
            health = health,
            offline = offline,
            hours = hours,
            io = UnconfinedTestDispatcher(testScheduler),
        )

    private fun SearchController.type(text: String) {
        for (i in 1..text.length) onQueryChange(text.take(i), area)
    }

    /** Further out than the zoom the tiles hold every place, the line of an empty kind of place says to zoom in. */
    @Test
    fun theMapIsTooFarForMarksBelowTheZoomTheTilesHoldEveryPlace() =
        runTest {
            val c = controller()
            assertFalse(c.state.value.mapTooFarForMarks)
            c.mapZoomed(11.0)
            assertTrue(c.state.value.mapTooFarForMarks)
            c.mapZoomed(CATEGORY_MARKS_MIN_ZOOM - 0.1)
            assertTrue(c.state.value.mapTooFarForMarks)
            c.mapZoomed(CATEGORY_MARKS_MIN_ZOOM - 5e-9)
            assertFalse(c.state.value.mapTooFarForMarks, "a flight settled a hair under 14 still reaches the tiles' places")
            c.mapZoomed(CATEGORY_MARKS_MIN_ZOOM)
            assertFalse(c.state.value.mapTooFarForMarks)
            // It is the map's: a search, a pan and closing search keep it, so every line knows it at once.
            c.mapZoomed(9.0)
            c.type("cafe")
            c.submit(area)
            advanceUntilIdle()
            c.mapMovedByUser()
            assertTrue(c.state.value.mapTooFarForMarks)
            c.close()
            assertTrue(c.state.value.mapTooFarForMarks)
        }

    /** A tile of the search page's grid: its word is searched at once and shown on the map, and is no recent search. */
    @Test
    fun aTileOfTheGridSearchesItsKindAtOnceAndIsNoRecentSearch() =
        runTest {
            val c = controller()
            c.startEditing()
            val cafes = SEARCH_GRID.single { it.label == "Cafés" }
            c.searchKind(cafes, area)
            // No typing pause: asked before any time has passed.
            runCurrent()
            assertEquals(listOf("Cafés"), search.photonQueries.distinct())
            advanceUntilIdle()
            val s = c.state.value
            assertEquals(SearchMode.Results, s.mode)
            assertEquals("Cafés", s.query)
            // The bar takes the text search set.
            assertEquals(1, s.textSetBySearch)
            assertEquals(cafes.category, s.categoryOnMap)
            assertEquals(emptyList<RecentSearch>(), recents.entries.value)
        }

    /** The search page's Events row asks Pinakes alone at once, keeps a lone event in the list, and is no recent search. */
    @Test
    fun theEventsEntrySearchesPinakesAtOnceAndIsNoRecentSearch() =
        runTest {
            search.pinakesCards = Fixtures.pinakes("events-zurich").take(1)
            val c = controller()
            c.startEditing()
            c.searchEvents(area)
            // No typing pause: asked before any time has passed.
            runCurrent()
            assertEquals(emptyList<String>(), search.photonQueries)
            assertEquals(listOf("Events"), search.pinakesQueries.map { it.first }.distinct())
            advanceUntilIdle()
            val s = c.state.value
            assertEquals(SearchMode.Results, s.mode)
            assertEquals("Events", s.query)
            assertEquals(1, s.textSetBySearch)
            assertEquals(1, s.listed.size)
            assertEquals(emptyList<RecentSearch>(), recents.entries.value)
        }

    /** The lines on what is missing name no server software. */
    @Test
    fun theStatusLinesNameNoServerSoftware() {
        val asked = SearchState(mode = SearchMode.Results, query = "kunsthaus", resultsQuery = "kunsthaus")
        val lines =
            listOf(
                asked.copy(photon = SourceState.Unreachable, pinakes = SourceState.Unreachable),
                asked.copy(photon = SourceState.Unreachable, pinakes = SourceState.Unreachable, offlineMaps = SourceState.Answered),
                asked.copy(photon = SourceState.Unreachable, pinakes = SourceState.Answered),
                asked.copy(photon = SourceState.Unreachable, pinakes = SourceState.Answered, offlineMaps = SourceState.Answered),
                asked.copy(photon = SourceState.Answered, pinakes = SourceState.Unreachable),
                asked.copy(photon = SourceState.Answered, pinakes = SourceState.Answered),
                asked.copy(query = "2X32+XJ Lugano", resultsQuery = "2X32+XJ Lugano", photon = SourceState.Unreachable),
            ).map { checkNotNull(statusLine(it)) }
        assertEquals(
            listOf(
                "Search is offline. Check the server lists in Settings.",
                "Nothing in your offline maps matches “kunsthaus”",
                "Search is not answering: no addresses or streets",
                "Search is not answering: places from your offline maps",
                "Pubky places are not answering",
                "No results for “kunsthaus”",
                "The town “Lugano” cannot be looked up: search is not answering. Search 2X32+XJ alone to place it near the map's centre.",
            ),
            lines,
        )
        for (line in lines) for (name in listOf("Photon", "Pinakes", "Nexus")) assertTrue(name !in line, line)
    }

    /** A search for events asks Pinakes alone and lists its events soonest first, Search asking nothing again. */
    @Test
    fun aSearchForEventsAsksPinakesAloneAndListsItsEventsSoonestFirst() =
        runTest {
            search.fixture = "events-zurich"
            offlinePlaces = emptyList()
            val c = controller(viewer = "pk:viewer")
            c.startEditing()
            c.type("events")
            advanceUntilIdle()
            assertEquals(emptyList(), search.photonQueries, "Photon would list places named so")
            assertEquals(emptyList(), offlineQueries)
            assertEquals("events", search.pinakesQueries.last().first)
            val s = c.state.value
            assertEquals(SourceState.Idle, s.photon)
            assertEquals(SourceState.Answered, s.pinakes)
            assertFalse(s.searching)
            assertEquals(
                listOf(
                    "Agentic Trio",
                    "Bitcoin Meetup Zürich",
                    "Annett Louisan @ Volkshaus",
                    "Noah Kahan @ Hallenstadion",
                    "Bitcoin Meetup Zürich",
                    "Bitcoin Meetup Zürich",
                ),
                s.results.map { it.place.name },
            )
            assertTrue(s.results.all { it.kind == PlaceKind.Event && it.event != null })
            assertNull(statusLine(s))
            val asked = search.pinakesQueries.size
            c.submit(area)
            advanceUntilIdle()
            assertEquals(asked, search.pinakesQueries.size, "the answer in is the answer: nothing asked again")
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertFalse(ServicePart.Search in health.missing.value)
        }

    /** Search leaves a lone event in the list, whose row says when it is, where a lone place opens. */
    @Test
    fun searchLeavesALoneEventInTheList() =
        runTest {
            search.pinakesCards = Fixtures.pinakes("events-zurich").take(1)
            val c = controller()
            c.startEditing()
            c.onQueryChange("Events", area)
            c.submit(area)
            advanceUntilIdle()
            val s = c.state.value
            assertEquals(SearchMode.Results, s.mode)
            assertNull(s.selected)
            assertEquals(listOf("Agentic Trio"), s.results.map { it.place.name })
        }

    /**
     * Pinakes not answering a search for events: the search ends with the line, the map's notice does
     * not call search missing (Photon was not asked), and Search asks again; a text after it asks Photon again.
     */
    @Test
    fun aSearchForEventsWithPinakesDownSaysSoAndSearchAsksAgain() =
        runTest {
            search.fixture = "events-zurich"
            search.pinakesDown = true
            val c = controller()
            c.startEditing()
            c.type("events")
            advanceUntilIdle()
            val s = c.state.value
            assertFalse(s.searching)
            assertEquals(SourceState.Unreachable, s.pinakes)
            assertTrue(s.linesOffline)
            assertEquals("Events are not answering. Check the server lists in Settings.", statusLine(s))
            assertFalse(ServicePart.Search in health.missing.value)
            val asked = search.pinakesQueries.size
            search.pinakesDown = false
            c.submit(area)
            advanceUntilIdle()
            assertEquals(asked + 1, search.pinakesQueries.size, "Search asks Pinakes again")
            assertEquals(6, c.state.value.results.size)
            search.fixture = "kunsthaus"
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            assertEquals(listOf("kunsthaus"), search.photonQueries)
            assertEquals(SourceState.Answered, c.state.value.photon)
        }

    /** Closing a lone event's page goes back to its row, which says when it is. */
    @Test
    fun closingALoneEventsPageGoesBackToItsRow() =
        runTest {
            search.pinakesCards = Fixtures.pinakes("events-zurich").take(1)
            val c = controller()
            c.startEditing()
            c.onQueryChange("events", area)
            c.submit(area)
            advanceUntilIdle()
            c.select(
                c.state.value.results
                    .single(),
            )
            c.closeCard()
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertEquals(
                listOf("Agentic Trio"),
                c.state.value.listed
                    .map { it.place.name },
            )
        }

    /** The lines of a search for events: Pinakes alone not answering, and no event coming up. */
    @Test
    fun theLinesOfASearchForEvents() {
        val asked = SearchState(mode = SearchMode.Results, query = "events", resultsQuery = "events")
        val down = asked.copy(pinakes = SourceState.Unreachable)
        assertEquals("Events are not answering. Check the server lists in Settings.", statusLine(down, SearchReach.Online))
        assertEquals("Events need a connection. Check your connection.", statusLine(down, SearchReach.NoConnection))
        assertEquals("Events need a connection: Offline mode is on", statusLine(down, SearchReach.OfflineMode))
        assertEquals("No upcoming events nearby", statusLine(asked.copy(pinakes = SourceState.Answered)))
        assertEquals(
            "No upcoming events in this area",
            statusLine(asked.copy(pinakes = SourceState.Answered, scope = SearchScope.ThisArea, resultsViewKnown = true)),
        )
        assertNull(statusLine(asked.copy(pinakes = SourceState.Loading)))
    }

    /** With no server answering, the line says to check the connection only when the phone has none. */
    @Test
    fun theOfflineLineBlamesTheConnectionOnlyWhenThePhoneHasNone() {
        val offline =
            SearchState(
                mode = SearchMode.Results,
                query = "kunsthaus",
                resultsQuery = "kunsthaus",
                photon = SourceState.Unreachable,
                pinakes = SourceState.Unreachable,
            )
        assertEquals("Search is offline. Check the server lists in Settings.", statusLine(offline, SearchReach.Online))
        assertEquals("Search is offline. Check your connection.", statusLine(offline, SearchReach.NoConnection))
        assertEquals("Search is offline: Offline mode is on", statusLine(offline, SearchReach.OfflineMode))
        // What the offline maps found is said the same way, whatever the reason.
        val place = PlaceRef(uri = "geo:1,1", name = "A", point = null, osm = null, source = PlaceSource.Photon)
        val fromMaps = offline.copy(offlineMaps = SourceState.Answered, results = listOf(SearchResult(place)))
        for (reach in SearchReach.entries) {
            assertEquals("Search is offline: places from your offline maps", statusLine(fromMaps, reach))
        }
    }

    /** Grey rows hold the results' place only while a search runs with nothing to list yet. */
    @Test
    fun greyRowsShowOnlyWhileASearchRunsWithNothingListed() {
        val running = SearchState(mode = SearchMode.Results, query = "kunsthaus", photon = SourceState.Loading)
        assertTrue(showsSkeleton(running))
        assertEquals("skeleton:0", firstRowKey(running, recentsShown = false))
        val answered = running.copy(photon = SourceState.Answered, resultsQuery = "kunsthaus")
        assertTrue(!showsSkeleton(answered))
    }

    @Test
    fun typingAsksOnceAfterAPauseAndNeverForShortText() =
        runTest {
            val c = controller()
            c.startEditing()
            c.type("ku")
            advanceTimeBy(1_000)
            assertEquals(emptyList<String>(), search.photonQueries)
            c.type("kunsthaus")
            advanceTimeBy(299)
            assertEquals(emptyList<String>(), search.photonQueries)
            advanceTimeBy(2)
            runCurrent()
            assertEquals(listOf("kunsthaus"), search.photonQueries)
            assertEquals(listOf<Pair<String, String?>>("kunsthaus" to null), search.pinakesQueries)
            advanceUntilIdle()
            assertEquals(
                "Kunsthaus",
                c.state.value.results
                    .first()
                    .place.title,
            )
            assertEquals(SearchMode.Editing, c.state.value.mode)
        }

    @Test
    fun resultsShowAsEachSourceAnswers() =
        runTest {
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceTimeBy(300 + 101)
            val afterPhoton = c.state.value
            assertEquals(SourceState.Answered, afterPhoton.photon)
            assertEquals(SourceState.Loading, afterPhoton.pinakes)
            assertTrue(afterPhoton.searching)
            assertFalse(afterPhoton.results.first().onPubky)
            advanceUntilIdle()
            assertTrue(
                c.state.value.results
                    .first()
                    .onPubky,
            )
            assertFalse(c.state.value.searching)
        }

    @Test
    fun oneSourceDownStillShowsTheOther() =
        runTest {
            search.pinakesDown = true
            search.photonDelay = 5_000
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            val s = c.state.value
            assertEquals(SourceState.Unreachable, s.pinakes)
            assertEquals(SourceState.Answered, s.photon)
            assertFalse(s.offline)
            assertEquals(
                "Kunsthaus",
                s.results
                    .first()
                    .place.title,
            )
        }

    @Test
    fun bothSourcesDownIsOffline() =
        runTest {
            search.photonDown = true
            search.pinakesDown = true
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            assertTrue(c.state.value.offline)
            assertEquals(emptyList<SearchResult>(), c.state.value.results)
        }

    @Test
    fun withoutPhotonTheOfflineMapsAnswer() =
        runTest {
            search.photonDown = true
            search.pinakesDown = true
            offlinePlaces =
                listOf(
                    OfflinePlace(
                        "Kunsthaus Zürich",
                        OsmId(OsmType.Way, 26_405_421),
                        "tourism",
                        "museum",
                        "Museum",
                        GeoPoint(47.3703, 8.5481),
                        locality = "Hottingen, Zürich",
                    ),
                    OfflinePlace("Kunsthausstrasse", null, "highway", "minor", "Street", GeoPoint(47.37, 8.548)),
                )
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            val s = c.state.value
            assertEquals(listOf("kunsthaus"), offlineQueries)
            assertEquals(SourceState.Answered, s.offlineMaps)
            assertTrue(s.offline)
            assertEquals(listOf("Kunsthaus Zürich", "Kunsthausstrasse"), s.results.map { it.place.title })
            val museum = s.results.first()
            assertEquals(PlaceSource.Map, museum.place.source)
            assertEquals("https://www.openstreetmap.org/way/26405421", museum.place.uri)
            assertEquals("Museum", museum.place.category)
            // The district and town the tiles' labels give it stand as its address.
            assertEquals("Hottingen, Zürich", museum.place.locality)
            assertEquals("Museum" to "Hottingen, Zürich", resultFacts(museum, distance = null) to resultAddress(museum))
            assertEquals(PlaceKind.Culture, museum.kind)
            assertEquals(Prominence.Landmark, museum.prominence)
            val street = s.results[1]
            assertEquals(PlaceKind.Street, street.kind)
            assertEquals(16.0, street.place.zoom)
            assertTrue(street.place.uri.startsWith("geo:47.37"), street.place.uri)
            assertEquals(null, street.place.locality)
            assertEquals("Street" to null, resultFacts(street, distance = null) to resultAddress(street))
            // Online search is still missing in ServiceHealth (the results say it, not the map's notice).
            assertEquals(setOf(ServicePart.Search), health.missing.value)
            assertEquals(
                "Search is offline: places from your offline maps",
                statusLine(s),
            )
        }

    @Test
    fun aRegionsPlacesComeWithTheirAddressesAndTheListSaysSo() =
        runTest {
            search.photonDown = true
            search.pinakesDown = true
            val centre = area.centre
            offlinePlaces =
                listOf(
                    // A house found by its street and number, and a café with its own address.
                    OfflinePlace(
                        "Heimplatz 1",
                        OsmId(OsmType.Way, 77),
                        "building",
                        "yes",
                        null,
                        centre,
                        locality = "Hottingen, Zürich",
                        address = "8001 Zürich",
                        house = true,
                    ),
                    OfflinePlace(
                        "Kunsthaus Bar",
                        OsmId(OsmType.Node, 78),
                        "amenity",
                        "bar",
                        "Bar",
                        centre,
                        locality = "Hottingen, Zürich",
                        address = "Heimplatz 1, 8001 Zürich",
                    ),
                )
            val c = controller()
            c.onQueryChange("heimplatz 1", area)
            advanceUntilIdle()
            val s = c.state.value
            val house = s.results.first { it.place.name == "Heimplatz 1" }
            assertEquals("8001 Zürich", house.place.address)
            assertEquals("8001 Zürich", resultAddress(house), "the postcode and town where Photon's rows have them")
            assertEquals(PlaceKind.Street, house.kind)
            assertEquals(17.0, house.place.zoom)
            assertEquals("https://www.openstreetmap.org/way/77", house.place.uri)
            val bar = s.results.first { it.place.name == "Kunsthaus Bar" }
            assertEquals("Heimplatz 1, 8001 Zürich", resultAddress(bar), "a street address before the district and town")
            assertEquals("Bar", resultFacts(bar, distance = null))
            assertEquals("Search is offline: places from your offline maps", statusLine(s))

            // With Pinakes answering, only Photon is missing: the offline maps stand in for it.
            search.pinakesDown = false
            c.onQueryChange("heimplatz 1a", area)
            advanceUntilIdle()
            assertEquals("Search is not answering: places from your offline maps", statusLine(c.state.value))
        }

    @Test
    fun theOfflineMapsAreAskedOnlyWhenPhotonFails() =
        runTest {
            offlinePlaces = emptyList()
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            assertEquals(emptyList<String>(), offlineQueries)
            assertEquals(SourceState.Idle, c.state.value.offlineMaps)
        }

    @Test
    fun withoutOfflineMapsSearchSaysItIsOffline() =
        runTest {
            search.photonDown = true
            search.pinakesDown = true
            offlinePlaces = null
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            assertEquals(SourceState.Idle, c.state.value.offlineMaps)
            assertEquals(
                "Search is offline. Check the server lists in Settings.",
                statusLine(c.state.value),
            )
            offlinePlaces = emptyList()
            c.onQueryChange("kunsthaus museum", area)
            advanceUntilIdle()
            assertEquals(SourceState.Answered, c.state.value.offlineMaps)
            assertEquals(
                "Nothing in your offline maps matches “kunsthaus museum”",
                statusLine(c.state.value),
            )
        }

    @Test
    fun anOfflinePlaceJoinsThePinakesCardOfItsElement() =
        runTest {
            search.photonDown = true
            val card = Fixtures.pinakes("kunsthaus").first { it.osm != null }
            offlinePlaces = listOf(OfflinePlace("Kunsthaus", card.osm, "tourism", "museum", "Museum", card.point, "Hottingen, Zürich"))
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            val rows =
                c.state.value.results
                    .filter { it.place.osm == card.osm }
            assertEquals(1, rows.size)
            assertTrue(rows.single().onPubky)
            assertEquals("Museum", rows.single().place.category)
            // A Pinakes card has no address: the offline place's district and town stand for it.
            assertEquals("Hottingen, Zürich", rows.single().place.locality)
            assertEquals("Museum" to "Hottingen, Zürich", resultFacts(rows.single(), distance = null) to resultAddress(rows.single()))
            assertEquals(
                "Search is not answering: places from your offline maps",
                statusLine(c.state.value),
            )
        }

    @Test
    fun rowsCarryTheOpeningHoursKeptForTheirElement() =
        runTest {
            val museum = OsmId(OsmType.Relation, 3_768_127)
            val stop = OsmId(OsmType.Node, 4_878_436_674)
            keptHours = mapOf(museum to "Tu-Su 10:00-18:00", stop to "24/7")
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceTimeBy(300 + 101)
            // Photon's rows have their hours as soon as they show, before Pinakes answers.
            val afterPhoton = c.state.value
            assertEquals(SourceState.Loading, afterPhoton.pinakes)
            assertEquals("Tu-Su 10:00-18:00", afterPhoton.results.single { it.place.osm == museum }.openingHours)
            advanceUntilIdle()
            val results = c.state.value.results
            // The museum's row is now Pinakes' card (on Pubky) and keeps its hours.
            val museumRow = results.single { it.place.osm == museum }
            assertTrue(museumRow.onPubky)
            assertEquals("Tu-Su 10:00-18:00", museumRow.openingHours)
            assertEquals("24/7", results.single { it.place.osm == stop }.openingHours)
            assertTrue(results.filter { it.place.osm != museum && it.place.osm != stop }.all { it.openingHours == null })
            // One look-up per answer, for its elements only.
            assertEquals(
                listOf(
                    Fixtures.photon("kunsthaus").mapNotNull { it.osm }.toSet(),
                    Fixtures.pinakes("kunsthaus").mapNotNull { it.osm }.toSet(),
                ),
                hoursAsked,
            )
        }

    @Test
    fun aPinakesCardGetsItsKeptHoursWithoutPhoton() =
        runTest {
            search.photonDown = true
            val museum = OsmId(OsmType.Relation, 3_768_127)
            keptHours = mapOf(museum to "Tu-Su 10:00-18:00")
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            val card =
                c.state.value.results
                    .single()
            assertTrue(card.onPubky)
            assertEquals("Tu-Su 10:00-18:00", card.openingHours)
        }

    @Test
    fun offlinePlacesCarryTheirKeptOpeningHours() =
        runTest {
            search.photonDown = true
            search.pinakesDown = true
            val museum = OsmId(OsmType.Way, 26_405_421)
            offlinePlaces =
                listOf(
                    OfflinePlace("Kunsthaus Zürich", museum, "tourism", "museum", "Museum", GeoPoint(47.3703, 8.5481)),
                    OfflinePlace("Kunsthausstrasse", null, "highway", "minor", "Street", GeoPoint(47.37, 8.548)),
                )
            keptHours = mapOf(museum to "Tu-Su 10:00-18:00")
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            assertEquals(
                listOf("Tu-Su 10:00-18:00", null),
                c.state.value.results
                    .map { it.openingHours },
            )
            // Pinakes' empty answer has no element to look up.
            assertEquals(listOf(setOf(museum)), hoursAsked)
        }

    @Test
    fun aPhotonRowShowingKeptHoursIsMarkedAsMapData() =
        runTest {
            val photon = Fixtures.photon("kunsthaus")
            val withHours = photon.mapNotNull { it.osm }.first()
            keptHours = mapOf(withHours to "Tu-Su 10:00-18:00")
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            val results = c.state.value.results
            val row = results.single { it.place.osm == withHours }
            assertEquals("Tu-Su 10:00-18:00", row.openingHours)
            // The results credit the offline maps for it (searchCredits), and Photon alone for the others.
            assertTrue(row.fromMapData)
            assertTrue(results.filter { it.place.osm != withHours }.none { it.fromMapData })
        }

    @Test
    fun unreadableKeptHoursLeaveTheRowsWithout() =
        runTest {
            keptHoursFail = true
            keptHours = Fixtures.photon("kunsthaus").mapNotNull { it.osm }.associateWith { "24/7" }
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            val results = c.state.value.results
            assertTrue(results.isNotEmpty())
            assertTrue(results.all { it.openingHours == null })
            assertEquals(SourceState.Answered, c.state.value.photon)
        }

    @Test
    fun theViewerGoesToPinakes() =
        runTest {
            val c = controller(viewer = "pubkyid")
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            assertEquals(listOf<Pair<String, String?>>("kunsthaus" to "pubkyid"), search.pinakesQueries)
        }

    @Test
    fun coordinatesNeedNoNetwork() =
        runTest {
            val c = controller()
            c.onQueryChange("47.37, 8.54", area)
            advanceUntilIdle()
            assertEquals(emptyList<String>(), search.photonQueries)
            assertEquals(
                PlaceSource.Coordinates,
                c.state.value.results
                    .single()
                    .place.source,
            )
            c.submit(area)
            advanceUntilIdle()
            assertEquals(SearchMode.Selected, c.state.value.mode)
            assertEquals(
                PlaceSource.Coordinates,
                c.state.value.selected
                    ?.place
                    ?.source,
            )
            assertEquals(listOf(RecentSearch("47.37, 8.54")), recents.entries.value)
        }

    @Test
    fun coordinatesTypedWithPausesNeverGoToTheNetwork() =
        runTest {
            val c = controller()
            c.startEditing()
            // A pause after every character, as a slow typist (or a slow emulator's adb) makes.
            val typed = "47.37,8.54"
            for (i in 1..typed.length) {
                c.onQueryChange(typed.take(i), area)
                advanceTimeBy(1_000)
            }
            advanceUntilIdle()
            assertEquals(emptyList<String>(), search.photonQueries)
            assertEquals(emptyList<Pair<String, String?>>(), search.pinakesQueries)
            assertEquals(emptyList<String>(), offlineQueries)
            assertEquals(
                PlaceSource.Coordinates,
                c.state.value.results
                    .single()
                    .place.source,
            )
        }

    /** The line that tells to press Search for [text], held as it may be a point being typed. */
    private fun pressSearchFor(text: String) = "Press Search to look up “$text”"

    @Test
    fun textHeldAsAPointBeingTypedSaysToPressSearchAfterThePause() =
        runTest {
            // Road names, currencies, the start of coordinates and of a plus code, and one typed into a geo: link.
            for (typed in listOf(
                "M25",
                "CHF",
                "WC2H",
                "London WC2H",
                "Zürich 9G8F",
                "9G8F+6 Zürich",
                "47.37,",
                "-33",
                "8FVC9G",
                "geo:0,0?q=9G8F+6X",
            )) {
                val c = controller()
                search.photonQueries.clear()
                c.startEditing()
                c.onQueryChange(typed, area)
                advanceTimeBy(299)
                runCurrent()
                // Not at once: no line while the user types on.
                assertNull(statusLine(c.state.value), typed)
                advanceTimeBy(2)
                runCurrent()
                assertEquals(pressSearchFor(typed), statusLine(c.state.value), typed)
                assertEquals(emptyList<String>(), search.photonQueries, typed)
                // Search looks it up: the line goes, the sources are asked.
                c.submit(area)
                assertNull(statusLine(c.state.value), typed)
                advanceUntilIdle()
                assertEquals(1, search.photonQueries.size, typed)
                assertFalse(c.state.value.waitsForSearch, typed)
            }
        }

    @Test
    fun theLineToPressSearchGoesAtOnceWhenTheTextChanges() =
        runTest {
            val c = controller()
            c.startEditing()
            c.type("M25")
            advanceTimeBy(1_000)
            assertEquals(pressSearchFor("M25"), statusLine(c.state.value))
            // Spaces around it change nothing.
            c.onQueryChange("M25 ", area)
            assertEquals(pressSearchFor("M25"), statusLine(c.state.value))
            // The next word makes it text to search as you type.
            c.onQueryChange("M25 m", area)
            assertNull(statusLine(c.state.value))
            advanceTimeBy(1_000)
            assertNull(statusLine(c.state.value))
            assertEquals(listOf("M25 m"), search.photonQueries)
            // A whole point shows its pin, no line.
            c.onQueryChange("47.37,", area)
            advanceTimeBy(1_000)
            assertEquals(pressSearchFor("47.37,"), statusLine(c.state.value))
            c.onQueryChange("47.37,8.54", area)
            assertNull(statusLine(c.state.value))
            assertEquals(
                PlaceSource.Coordinates,
                c.state.value.results
                    .single()
                    .place.source,
            )
            advanceTimeBy(1_000)
            assertNull(statusLine(c.state.value))
            // Cleared, the bar shows the recent searches again.
            c.onQueryChange("47.37,", area)
            advanceTimeBy(1_000)
            c.clearQuery()
            assertNull(statusLine(c.state.value))
            advanceUntilIdle()
            assertFalse(c.state.value.waitsForSearch)
        }

    @Test
    fun coordinatesTypedWithoutAPauseShowNoLineToPressSearch() =
        runTest {
            val c = controller()
            c.startEditing()
            val typed = "47.37, 8.54"
            for (i in 1..typed.length) {
                c.onQueryChange(typed.take(i), area)
                advanceTimeBy(150)
                assertFalse(c.state.value.waitsForSearch, typed.take(i))
            }
            advanceUntilIdle()
            assertNull(statusLine(c.state.value))
        }

    @Test
    fun textSearchedAsYouTypeAndUnreadableGeoLinksShowNoLineToPressSearch() =
        runTest {
            // Searched as you type; a geo: URI Search cannot read; a plus code whose town is still short;
            // a longitude that may still get its W (Search places it as it is, no lookup).
            for (typed in listOf("kunsthaus", "8001", "geo:abc", "9G8F+6X Zü", "40.446 N 79.982")) {
                val c = controller()
                c.startEditing()
                c.onQueryChange(typed, area)
                advanceUntilIdle()
                assertFalse(c.state.value.waitsForSearch, typed)
            }
        }

    @Test
    fun degreesMinutesAndSecondsBeingTypedShowNoOtherPoint() =
        runTest {
            val c = controller()
            c.startEditing()
            val typed = "47° 22' 12.5\" N, 8° 32' 4\" E"
            // The latitudes shown on the way: "47° 22" is no point at 47, 22, "47°" none at 4, 7.
            val shown = mutableListOf<Double>()
            for (i in 1..typed.length) {
                c.onQueryChange(typed.take(i), area)
                advanceTimeBy(1_000)
                c.state.value.results
                    .singleOrNull { it.place.source == PlaceSource.Coordinates }
                    ?.let { shown += it.place.point!!.lat }
            }
            advanceUntilIdle()
            assertEquals(emptyList<String>(), search.photonQueries)
            assertTrue(shown.isNotEmpty())
            assertEquals(emptyList(), shown.filter { abs(it - 47.370139) > 1e-4 })
        }

    @Test
    fun aWestLongitudeBeingTypedShowsNoPinInTheEast() =
        runTest {
            val c = controller()
            c.startEditing()
            val typed = "40.446 N 79.982 W"
            // The longitudes shown on the way: "40.446 N 79.982" is no point in China before its " W".
            val shown = mutableListOf<Double>()
            for (i in 1..typed.length) {
                c.onQueryChange(typed.take(i), area)
                advanceTimeBy(1_000)
                c.state.value.results
                    .singleOrNull { it.place.source == PlaceSource.Coordinates }
                    ?.let { shown += it.place.point!!.lon }
            }
            advanceUntilIdle()
            assertEquals(emptyList<String>(), search.photonQueries)
            assertEquals(emptyList<Pair<String, String?>>(), search.pinakesQueries)
            assertEquals(listOf(-79.982), shown)
        }

    @Test
    fun openingHoursAreSearchedAsTextNotOpenedAsAPoint() =
        runTest {
            val c = controller()
            c.startEditing()
            val typed = "12.05-14.30"
            val shown = mutableListOf<GeoPoint>()
            for (i in 1..typed.length) {
                c.onQueryChange(typed.take(i), area)
                advanceTimeBy(1_000)
                c.state.value.results
                    .filter { it.place.source == PlaceSource.Coordinates }
                    .forEach { shown += it.place.point!! }
            }
            advanceUntilIdle()
            // "12.05" is held as a latitude being typed; from "12.05-" on it is text, searched as you type.
            assertEquals(emptyList(), shown)
            assertEquals(typed, search.photonQueries.last())
            assertTrue(search.photonQueries.all { '-' in it }, search.photonQueries.toString())
            // Search opens no point either: the text's own results stay listed.
            c.submit(area)
            advanceUntilIdle()
            assertNull(c.state.value.selected)
            assertEquals(
                emptyList(),
                c.state.value.results
                    .filter { it.place.source == PlaceSource.Coordinates },
            )
        }

    @Test
    fun searchOpensALongitudeWithNoLetterAsEast() =
        runTest {
            val c = controller()
            c.startEditing()
            c.onQueryChange("47.37N 8.54", area)
            advanceUntilIdle()
            assertEquals(emptyList(), c.state.value.results)
            assertNull(statusLine(c.state.value))
            c.submit(area)
            advanceUntilIdle()
            assertEquals(emptyList<String>(), search.photonQueries)
            assertEquals(emptyList<Pair<String, String?>>(), search.pinakesQueries)
            assertEquals(SearchMode.Selected, c.state.value.mode)
            assertEquals(
                GeoPoint(47.37, 8.54),
                c.state.value.selected
                    ?.place
                    ?.point,
            )
            // The same at the end of a geo: URI typed by hand; a label after it shows the point.
            c.onQueryChange("geo:0,0?q=47.37N+8.54", area)
            advanceUntilIdle()
            assertEquals(emptyList(), c.state.value.results)
            c.onQueryChange("geo:0,0?q=47.37N+8.54(Ho", area)
            assertEquals(
                GeoPoint(47.37, 8.54),
                c.state.value.results
                    .single()
                    .place.point,
            )
        }

    @Test
    fun theStartOfCoordinatesIsSearchedOnlyWhenSearchIsPressed() =
        runTest {
            val c = controller()
            c.onQueryChange("47.37, 8.", area)
            advanceUntilIdle()
            assertEquals(emptyList<String>(), search.photonQueries)
            // The list says so rather than staying empty.
            assertEquals(pressSearchFor("47.37, 8."), statusLine(c.state.value))
            c.submit(area)
            runCurrent()
            assertEquals(listOf("47.37, 8."), search.photonQueries)
            // A plus code's first part waits too; a whole number (a postcode) is still searched as it is typed.
            c.onQueryChange("8FVC9G", area)
            advanceUntilIdle()
            c.onQueryChange("8001", area)
            advanceUntilIdle()
            assertEquals(listOf("47.37, 8.", "8001"), search.photonQueries)
        }

    @Test
    fun aGeoSearchLinkSearchesItsText() =
        runTest {
            val c = controller()
            c.onQueryChange("geo:0,0?q=kunsthaus", area)
            advanceUntilIdle()
            c.onQueryChange("geo:0,0?q=Kunsthaus+Z%C3%BCrich", area)
            advanceUntilIdle()
            assertEquals(listOf("kunsthaus", "Kunsthaus Zürich"), search.photonQueries)
        }

    @Test
    fun aShortPlusCodeTypedIntoAGeoLinkIsSearchedOnlyWhenSearchIsPressed() =
        runTest {
            // Its "+" may be a space ("3584+CX", a postcode): no point, and nothing sent as it is typed,
            // also while a label is typed after it.
            for ((typed, searched) in listOf(
                "geo:0,0?q=9G8F+6X" to "9G8F 6X",
                "geo:0,0?q=9G8F+6X(Home)" to "9G8F 6X(Home)",
                "geo:0,0?q=CFGH+2W+%28Utr" to "CFGH 2W (Utr",
            )) {
                val c = controller()
                search.photonQueries.clear()
                search.pinakesQueries.clear()
                for (i in "geo:0,0?q=".length + 1..typed.length) {
                    c.onQueryChange(typed.take(i), area)
                    advanceTimeBy(1_000)
                }
                advanceUntilIdle()
                assertEquals(emptyList<String>(), search.photonQueries, typed)
                assertEquals(emptyList<Pair<String, String?>>(), search.pinakesQueries, typed)
                c.submit(area)
                runCurrent()
                assertEquals(listOf(searched), search.photonQueries, typed)
            }
        }

    @Test
    fun aGeoSearchLinkTypedByHandDoesNotSendTheFirstPartOfAPoint() =
        runTest {
            val c = controller()
            // Each link and the point the search bar reads from the same point typed without the link.
            val links =
                mapOf(
                    "geo:0,0?q=47.37,8.54" to "47.37,8.54",
                    "geo:0,0?q=47.37,8.54(Home)" to "47.37,8.54",
                    // The comma as a percent escape: "%" and "%2" are typed before it is one.
                    "geo:0,0?q=47.37%2C8.54" to "47.37,8.54",
                    // A plus code's "+" is a space in a URI's query; typed into a link it is the code's.
                    "geo:0,0?q=8FVC9G8F+6X" to "8FVC9G8F+6X",
                    "geo:0,0?q=8FVC9G8F+6X+" to "8FVC9G8F+6X",
                    "geo:0,0?q=9G8F%2B6X" to "9G8F+6X",
                    "geo:0,0?q=47.37N+8.54E" to "47.37N 8.54E",
                    // Degree sign (2 bytes) and prime (3 bytes) as escapes, typed one character at a time.
                    "geo:0,0?q=47%C2%B022%E2%80%B2N+8%C2%B032%E2%80%B2E" to "47°22'N 8°32'E",
                )
            for ((typed, bar) in links) {
                for (i in "geo:0,0?q=".length + 1..typed.length) {
                    c.onQueryChange(typed.take(i), area)
                    advanceTimeBy(1_000)
                }
                advanceUntilIdle()
                assertEquals(emptyList<String>(), search.photonQueries, typed)
                assertEquals(emptyList<Pair<String, String?>>(), search.pinakesQueries, typed)
                assertEquals(emptyList<String>(), offlineQueries, typed)
                val point = (parseGeoInput(bar, area.centre) as GeoInput.Point).point
                assertEquals(
                    point,
                    c.state.value.results
                        .single()
                        .place.point,
                    typed,
                )
            }
        }

    @Test
    fun aFullPlusCodeWithASpaceInAGeoLinkOpensItsPointAndSendsNothingWhileTyped() =
        runTest {
            val c = controller()
            val expectedPoint = (parseGeoInput("8FVC9G8F+6X") as GeoInput.Point).point
            for ((typed, expectedLabel) in listOf(
                "geo:0,0?q=8FVC9G8F 6X" to null,
                "geo:0,0?q=8FVC9G8F 6X (Home)" to "Home",
                "geo:0,0?q=8FVC9G8F%206X" to null,
                "geo:0,0?q=8FVC9G8F 6X Zürich" to null,
            )) {
                for (i in "geo:0,0?q=".length + 1..typed.length) {
                    c.onQueryChange(typed.take(i), area)
                    advanceTimeBy(1_000)
                }
                advanceUntilIdle()
                assertEquals(emptyList<String>(), search.photonQueries, typed)
                assertEquals(emptyList<Pair<String, String?>>(), search.pinakesQueries, typed)
                assertEquals(emptyList<String>(), offlineQueries, typed)
                val shown =
                    c.state.value.results
                        .single()
                        .place
                assertEquals(expectedPoint, shown.point, typed)
                assertEquals(expectedLabel, shown.name, typed)
            }
            // Town-first with a space inside the full code (`Zürich 8FVC9G8F 6X`): nothing sent from the code's 4th char on.
            val townFirst = "geo:0,0?q=Zürich 8FVC9G8F 6X"
            val codeStart = townFirst.indexOf("8FVC")
            for (i in codeStart + 4..townFirst.length) {
                c.onQueryChange(townFirst.take(i), area)
                advanceTimeBy(1_000)
            }
            advanceUntilIdle()
            assertEquals(emptyList<String>(), search.photonQueries)
            assertEquals(emptyList<Pair<String, String?>>(), search.pinakesQueries)
            assertEquals(
                expectedPoint,
                c.state.value.results
                    .single()
                    .place.point,
            )
            // Past its space with only one character (`8FVC9G8F 6`), it waits for Search instead of sending.
            c.onQueryChange("geo:0,0?q=8FVC9G8F 6", area)
            advanceTimeBy(1_000)
            advanceUntilIdle()
            assertEquals(emptyList<String>(), search.photonQueries)
            assertTrue(c.state.value.waitsForSearch)
            // UK postcodes with OLC letters (`WC2H 9JQ`) still search as text.
            c.onQueryChange("geo:0,0?q=WC2H 9JQ", area)
            advanceTimeBy(1_000)
            advanceUntilIdle()
            assertEquals(listOf("WC2H 9JQ"), search.photonQueries)
        }

    @Test
    fun searchKeyAsksAtOnceEvenForShortTextAndShowsTheResultsOnTheMap() =
        runTest {
            val c = controller()
            c.onQueryChange("ku", area)
            c.submit(area)
            runCurrent()
            assertEquals(listOf("ku"), search.photonQueries)
            advanceUntilIdle()
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertEquals(listOf(RecentSearch("ku")), recents.entries.value)
        }

    @Test
    fun searchKeyDoesNotAskAgainForResultsAlreadyShown() =
        runTest {
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            c.submit(area)
            advanceUntilIdle()
            assertEquals(1, search.photonQueries.size)
            assertEquals(SearchMode.Results, c.state.value.mode)
        }

    @Test
    fun aSingleResultOpensAtOnce() =
        runTest {
            search.fixture = "conditorei-schober"
            val c = controller()
            c.onQueryChange("conditorei schober", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(SearchMode.Selected, c.state.value.mode)
            assertEquals(
                "Conditorei schober",
                c.state.value.selected
                    ?.place
                    ?.title,
            )
        }

    @Test
    fun pickingAResultRemembersThePlaceAndBackReturnsToTheResults() =
        runTest {
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            c.submit(area)
            advanceUntilIdle()
            val museum =
                c.state.value.results
                    .first()
            c.select(museum)
            assertEquals(SearchMode.Selected, c.state.value.mode)
            assertEquals(listOf(RecentSearch("kunsthaus", museum.place)), recents.entries.value)
            assertTrue(c.back())
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertNull(c.state.value.selected)
            assertTrue(c.back())
            assertEquals(SearchState(textSetBySearch = 1, picks = 1), c.state.value)
            assertFalse(c.back())
        }

    @Test
    fun theMapMovesOncePerPickAndNotAgainWhenTheCardIsShownAgain() =
        runTest {
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            c.submit(area)
            advanceUntilIdle()
            val museum =
                c.state.value.results
                    .first()
            assertNull(c.state.value.pickToMoveTo, "no place picked yet")
            c.select(museum)
            val pick = assertNotNull(c.state.value.pickToMoveTo)
            c.mapMoved(pick)
            assertNull(c.state.value.pickToMoveTo, "the map moved for this pick")

            // Back to the card from the bar is no new pick: the user's pan since stays.
            c.startEditing()
            assertNull(c.state.value.pickToMoveTo)
            assertTrue(c.back())
            assertEquals(SearchMode.Selected, c.state.value.mode)
            assertNull(c.state.value.pickToMoveTo)

            // The same place picked again moves the map again, as does one picked after leaving search.
            c.select(museum)
            val again = assertNotNull(c.state.value.pickToMoveTo)
            assertTrue(again > pick)
            c.mapMoved(again)
            c.close()
            assertNull(c.state.value.pickToMoveTo)
            c.selectRecent(RecentSearch("kunsthaus", museum.place), area)
            val afterClose = assertNotNull(c.state.value.pickToMoveTo, "a pick after closing search is new, not taken as moved")
            assertTrue(afterClose > again)
        }

    @Test
    fun theMapFitsTheResultsOncePerSearchAndAgainAfterSearchCloses() =
        runTest {
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            assertNull(c.state.value.resultsToFit, "typing shows the list, not the results on the map")
            c.submit(area)
            advanceUntilIdle()
            val results = assertNotNull(c.state.value.resultsToFit)
            assertEquals(c.state.value.results, results)
            c.resultsFitted(" kunsthaus ")
            // Coming back from Settings, from a place's card or from the bar fits nothing again.
            assertNull(c.state.value.resultsToFit)
            c.select(results.first())
            assertTrue(c.back())
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertNull(c.state.value.resultsToFit)
            c.startEditing()
            assertTrue(c.back())
            assertNull(c.state.value.resultsToFit)
            // Clearing the bar and asking the same text again keeps the user's map too.
            c.clearQuery()
            c.onQueryChange("kunsthaus", area)
            c.submit(area)
            advanceUntilIdle()
            assertNull(c.state.value.resultsToFit)
            // So does the same text picked from the recent searches.
            c.selectRecent(RecentSearch("kunsthaus"), area)
            advanceUntilIdle()
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertNull(c.state.value.resultsToFit)

            // Another text is another search; so is the same text once search was closed.
            c.onQueryChange("kunsthaus zürich", area)
            c.submit(area)
            advanceUntilIdle()
            assertNotNull(c.state.value.resultsToFit)
            c.resultsFitted("kunsthaus zürich")
            c.close()
            c.onQueryChange("kunsthaus zürich", area)
            c.submit(area)
            advanceUntilIdle()
            assertNotNull(c.state.value.resultsToFit)
        }

    @Test
    fun resultsWithoutAPointLeaveNothingToFit() =
        runTest {
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            c.submit(area)
            advanceUntilIdle()
            val shown = c.state.value
            assertNotNull(shown.resultsToFit)
            val withoutPoints = shown.copy(results = shown.results.map { it.copy(place = it.place.copy(point = null)) })
            assertNull(withoutPoints.resultsToFit)
        }

    @Test
    fun aMoveReportedLateForAnEarlierPickDoesNotCountForTheLaterOne() =
        runTest {
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            val (first, second) =
                c.state.value.results
                    .take(2)
            c.select(first)
            val firstPick = assertNotNull(c.state.value.pickToMoveTo)
            c.select(second)
            val secondPick = assertNotNull(c.state.value.pickToMoveTo)
            // The first pick's move, cut short by the second pick, ends after it.
            c.mapMoved(firstPick)
            assertEquals(secondPick, c.state.value.pickToMoveTo)
            c.mapMoved(secondPick)
            assertNull(c.state.value.pickToMoveTo)
        }

    @Test
    fun leavingTheCardLeavesNothingToMoveToAndEveryWayOfPickingIsANewPick() =
        runTest {
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            val museum =
                c.state.value.results
                    .first()
            c.select(museum)
            val pick = assertNotNull(c.state.value.pickToMoveTo)
            // Back to the results before the map moved: nothing left to move to (the map stops its move).
            assertTrue(c.back())
            assertNull(c.state.value.pickToMoveTo)
            c.mapMoved(pick)

            // Clearing the bar keeps the count, so the next pick is new.
            c.clearQuery()
            assertEquals(pick, c.state.value.picks)
            // A typed point opens at once on Search.
            c.onQueryChange("47.37, 8.54", area)
            c.submit(area)
            val typedPoint = assertNotNull(c.state.value.pickToMoveTo)
            assertTrue(typedPoint > pick)
            c.mapMoved(typedPoint)
            // A lone result opens on Search.
            c.close()
            search.fixture = "conditorei-schober"
            c.onQueryChange("conditorei schober", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(SearchMode.Selected, c.state.value.mode)
            val lone = assertNotNull(c.state.value.pickToMoveTo)
            assertTrue(lone > typedPoint)
        }

    @Test
    fun backWhileTypingShowsTheResultsOnTheMapOrLeaves() =
        runTest {
            val c = controller()
            c.startEditing()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            assertTrue(c.back())
            assertEquals(SearchMode.Results, c.state.value.mode)
            // A space typed after the text (a keyboard adds one after a suggestion) keeps the results.
            c.startEditing()
            c.onQueryChange("kunsthaus ", area)
            assertTrue(c.back())
            assertEquals(SearchMode.Results, c.state.value.mode)
            c.startEditing()
            c.onQueryChange("k", area)
            assertTrue(c.back())
            assertEquals(SearchMode.Idle, c.state.value.mode)
            assertEquals("", c.state.value.query)
        }

    @Test
    fun aRecentPlaceOpensWithoutASearchAndARecentTextSearchesAgain() =
        runTest {
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            val museum =
                c.state.value.results
                    .first()
            c.close()
            search.photonQueries.clear()
            c.selectRecent(RecentSearch("kunsthaus", museum.place), area)
            assertEquals(SearchMode.Selected, c.state.value.mode)
            assertEquals(
                museum.place,
                c.state.value.selected
                    ?.place,
            )
            assertEquals(emptyList<String>(), search.photonQueries)
            // Closing the card of a lone result leaves search.
            c.closeCard()
            assertEquals(SearchMode.Idle, c.state.value.mode)

            c.selectRecent(RecentSearch("zoo"), area)
            runCurrent()
            assertEquals(listOf("zoo"), search.photonQueries)
        }

    @Test
    fun aRecentPlaceReopenedLooksUpKeptOpeningHours() =
        runTest {
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            val museum =
                c.state.value.results
                    .first()
            val osm = assertNotNull(museum.place.osm)
            c.close()
            hoursAsked.clear()
            keptHours = mapOf(osm to "Tu-Su 10:00-18:00")

            c.selectRecent(RecentSearch("kunsthaus", museum.place), area)
            advanceUntilIdle()
            assertTrue(hoursAsked.any { osm in it })
            assertEquals(
                "Tu-Su 10:00-18:00",
                c.state.value.selected
                    ?.openingHours,
            )
            assertEquals(
                "Tu-Su 10:00-18:00",
                c.state.value.results
                    .single()
                    .openingHours,
            )

            // A suspended recent-place hours lookup cancels cleanly on closeCard() and does not
            // masquerade as an in-flight search for the previous query on submit().
            keptHoursDelay = 500L
            c.closeCard()
            assertEquals(SearchMode.Idle, c.state.value.mode)
            c.selectRecent(RecentSearch("kunsthaus", museum.place), area)
            runCurrent()
            c.closeCard()
            advanceUntilIdle()
            assertEquals(SearchMode.Idle, c.state.value.mode)

            search.photonQueries.clear()
            c.selectRecent(RecentSearch("kunsthaus", museum.place), area)
            runCurrent()
            c.startEditing()
            c.submit(area)
            advanceUntilIdle()
            assertTrue(search.photonQueries.isNotEmpty(), "submit() must search the sources instead of joining keptHours")
            keptHoursDelay = 0L

            keptHoursFail = true
            c.close()
            c.selectRecent(RecentSearch("kunsthaus", museum.place), area)
            advanceUntilIdle()
            assertEquals(SearchMode.Selected, c.state.value.mode)
            assertNull(
                c.state.value.selected
                    ?.openingHours,
            )
        }

    @Test
    fun stopSearchRowAndRecentEntryUseKeptDetailsVehicleTagsWithoutNewRequest() =
        runTest {
            val stopOsm = OsmId(OsmType.Node, 9140785825)
            val stopPoint = GeoPoint(52.37357, 4.89151)
            search.pinakesEmpty = true
            search.photonPlaces =
                listOf(
                    PhotonPlace(
                        osm = stopOsm,
                        name = "Dam",
                        point = stopPoint,
                        osmKey = "highway",
                        osmValue = "bus_stop",
                        type = null,
                        street = null,
                        houseNumber = null,
                        postcode = null,
                        city = "Amsterdam",
                        state = null,
                        country = "Netherlands",
                        rank = 0,
                    ),
                )
            keptFacts = mapOf(stopOsm to mapOf("tram" to "yes", "opening_hours" to "Mo-Su 05:00-24:00"))
            val c = controller()
            c.onQueryChange("Dam", area)
            advanceUntilIdle()
            val row =
                c.state.value.results
                    .single()
            assertEquals("Tram stop", row.place.category)
            assertEquals("Mo-Su 05:00-24:00", row.openingHours)

            c.select(row)
            assertEquals(
                "Tram stop",
                recents.entries.value
                    .single()
                    .place
                    ?.category,
            )

            // Reopening an older recent stored as "Bus stop" upgrades result, selection, and stored recent from keptDetails.
            val staleRecent = RecentSearch("Dam", row.place.copy(category = "Bus stop", facts = emptyMap()))
            recents.clear()
            recents.add(staleRecent)
            c.close()
            search.photonQueries.clear()
            c.selectRecent(staleRecent, area)
            advanceUntilIdle()
            assertEquals(emptyList<String>(), search.photonQueries)
            assertEquals(
                "Tram stop",
                c.state.value.selected
                    ?.place
                    ?.category,
            )
            assertEquals(
                "Tram stop",
                c.state.value.results
                    .single()
                    .place.category,
            )
            assertEquals(
                "Tram stop",
                recents.entries.value
                    .single()
                    .place
                    ?.category,
            )
        }

    @Test
    fun reopeningARecentPlaceWithKeptDetailsInTheSameSessionCreditsTheMap() =
        runTest {
            val pharmacyOsm = OsmId(OsmType.Node, 40)
            val pharmacyPoint = GeoPoint(51.5072, -0.1276)
            search.pinakesEmpty = true
            search.photonPlaces =
                listOf(
                    PhotonPlace(
                        osm = pharmacyOsm,
                        name = "Boots",
                        point = pharmacyPoint,
                        osmKey = "amenity",
                        osmValue = "pharmacy",
                        type = "house",
                        street = "Regent Street",
                        houseNumber = "1",
                        postcode = "W1B 4EA",
                        city = "London",
                        state = null,
                        country = "United Kingdom",
                        rank = 0,
                    ),
                )
            val details = mapOf("opening_hours" to "Mo-Sa 08:00-20:00", "wheelchair" to "yes")
            keptFacts = mapOf(pharmacyOsm to details)
            keptAskedPlugs = setOf(pharmacyOsm)

            val c = controller()
            c.onQueryChange("Boots", area)
            advanceUntilIdle()
            val row =
                c.state.value.results
                    .single()
            assertTrue(row.fromMapData)
            assertEquals(details, row.place.facts)

            // Picking keeps kept facts on the open selection while storing the recent without transient facts.
            c.select(row)
            assertEquals(
                details,
                c.state.value.selected
                    ?.place
                    ?.facts,
            )
            assertTrue(
                c.state.value.selected
                    ?.place
                    ?.askedPlugs == true,
            )
            val savedRecent = recents.entries.value.single()
            assertEquals(emptyMap(), savedRecent.place?.facts)
            assertEquals(false, savedRecent.place?.askedPlugs)

            // Reopening from recents in the same session resolves kept details and marks the row fromMapData.
            c.close()
            c.selectRecent(savedRecent, area)
            advanceUntilIdle()
            val reopened = assertNotNull(c.state.value.selected)
            assertEquals("Mo-Sa 08:00-20:00", reopened.openingHours)
            assertEquals(details, reopened.place.facts)
            assertTrue(reopened.place.askedPlugs)
            assertTrue(reopened.fromMapData)
            assertTrue(
                c.state.value.results
                    .single()
                    .fromMapData,
            )

            // Reopening does not write transient facts back into recents, so a second reopen still credits the map.
            val recentAfterReopen = recents.entries.value.single()
            assertEquals(emptyMap(), recentAfterReopen.place?.facts)
            assertEquals(false, recentAfterReopen.place?.askedPlugs)

            c.close()
            c.selectRecent(recentAfterReopen, area)
            advanceUntilIdle()
            assertTrue(
                c.state.value.results
                    .single()
                    .fromMapData,
            )
        }

    @Test
    fun aPlacePickedOnTheMapGoesBackToTheResultsHoweverFewTheyAre() =
        runTest {
            // A category search the sources list nothing for; the map marks the cafés of its tiles.
            search.photonDown = true
            search.pinakesEmpty = true
            val c = controller()
            c.startEditing()
            c.onQueryChange("cafe", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertEquals(emptyList(), c.state.value.results)
            val mark =
                SearchResult(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/893293243",
                        name = "Cafe Neumärt",
                        point = GeoPoint(47.372784, 8.546731),
                        osm = OsmId(OsmType.Node, 893293243),
                        source = PlaceSource.Map,
                        category = "Café",
                    ),
                    kind = PlaceKind.Cafe,
                )
            c.select(mark)
            assertEquals(SearchMode.Selected, c.state.value.mode)
            c.closeCard()
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertEquals("cafe", c.state.value.resultsQuery)
            assertEquals(null, c.state.value.selected)
            // Back from its card does the same.
            c.select(mark)
            assertTrue(c.back())
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertEquals("cafe", c.state.value.query)
        }

    @Test
    fun aKindOfPlaceListingOneRowKeepsItsListAndMarks() =
        runTest {
            // "bakery" names a kind of place; the sources list one bakery, the map marks the others.
            search.fixture = "conditorei-schober"
            val c = controller()
            c.startEditing()
            c.onQueryChange("bakery", area)
            c.submit(area)
            advanceUntilIdle()
            val row =
                c.state.value.results
                    .single()
            // Not opened at once, as a lone result of a name is: the list stays with the marks.
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertNotNull(c.state.value.categoryOnMap)
            // Picked by hand, its card's close and Back go back to the list, as a mark's do.
            c.select(row)
            c.closeCard()
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertNotNull(c.state.value.categoryOnMap)
            c.select(row)
            assertTrue(c.back())
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertEquals("bakery", c.state.value.query)
        }

    @Test
    fun newTextCancelsTheSearchStillRunning() =
        runTest {
            search.photonDelay = 1_000
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceTimeBy(500)
            c.onQueryChange("kunsthaus zürich", area)
            advanceUntilIdle()
            assertEquals(listOf("kunsthaus", "kunsthaus zürich"), search.photonQueries)
            assertEquals("kunsthaus zürich", c.state.value.resultsQuery)
        }

    @Test
    fun clearingTheBarKeepsTyping() =
        runTest {
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            c.clearQuery()
            assertEquals(SearchState(mode = SearchMode.Editing, textSetBySearch = 1), c.state.value)
        }

    @Test
    fun spacesAroundTheTextAskNothingNew() =
        runTest {
            val c = controller()
            c.onQueryChange("zoo", area)
            advanceTimeBy(350)
            c.onQueryChange("zoo ", area)
            advanceUntilIdle()
            assertEquals(listOf("zoo"), search.photonQueries)
            assertTrue(c.state.value.resultsAreCurrent)
            assertTrue(
                c.state.value.results
                    .isNotEmpty(),
            )
        }

    @Test
    fun searchKeyWaitsForTheSearchAlreadyOnItsWay() =
        runTest {
            search.photonDelay = 1_000
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceTimeBy(500)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(listOf("kunsthaus"), search.photonQueries)
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertTrue(
                c.state.value.results
                    .isNotEmpty(),
            )
        }

    @Test
    fun aGeoUriTheAppCannotReadIsNoSearch() =
        runTest {
            val c = controller()
            c.onQueryChange("geo:somewhere", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(emptyList<String>(), search.photonQueries)
        }

    @Test
    fun shorteningTheTextWhileASearchStartsLeavesNoSpinner() =
        runTest {
            search.photonDelay = 1_000
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceTimeBy(400)
            c.onQueryChange("ku", area)
            advanceUntilIdle()
            assertFalse(c.state.value.searching)
            assertEquals(emptyList<SearchResult>(), c.state.value.results)
        }

    @Test
    fun searchAsksAgainASourceThatFailed() =
        runTest {
            search.photonDown = true
            search.pinakesDown = true
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            assertTrue(c.state.value.offline)
            assertEquals(setOf(ServicePart.Search), health.missing.value)
            // The connection is back: Search asks both again.
            search.photonDown = false
            search.pinakesDown = false
            c.submit(area)
            advanceUntilIdle()
            assertEquals(listOf("kunsthaus", "kunsthaus"), search.photonQueries)
            assertFalse(c.state.value.offline)
            assertEquals(emptySet(), health.missing.value)
            assertTrue(
                c.state.value.results
                    .isNotEmpty(),
            )
        }

    @Test
    fun oneSourceFailedIsAskedAgainToo() =
        runTest {
            search.pinakesDown = true
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            search.pinakesDown = false
            c.submit(area)
            advanceUntilIdle()
            assertEquals(2, search.pinakesQueries.size)
            assertEquals(SourceState.Answered, c.state.value.pinakes)
            // Both never down at once: search was never named offline.
            assertEquals(emptySet(), health.missing.value)
        }

    @Test
    fun leavingSearchCancelsTheSearchSearchWasWaitingFor() =
        runTest {
            search.photonDelay = 5_000
            search.pinakesDelay = 5_000
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceTimeBy(400)
            c.submit(area)
            c.close()
            advanceUntilIdle()
            // The requests were cancelled: nothing came back into the closed search.
            assertEquals(SearchState(textSetBySearch = 1), c.state.value)
            assertTrue(currentTime < 5_000L, "the search ran on after close: $currentTime ms")
        }

    @Test
    fun anUnreadableGeoUriIsNoHistoryEntry() =
        runTest {
            val c = controller()
            c.onQueryChange("geo:somewhere", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(emptyList<RecentSearch>(), recents.entries.value)
        }

    @Test
    fun closingSearchClearsItsOutageFromTheMap() =
        runTest {
            search.photonDown = true
            search.pinakesDown = true
            val c = controller()
            c.onQueryChange("kunsthaus", area)
            advanceUntilIdle()
            assertEquals(setOf(ServicePart.Search), health.missing.value)
            c.close()
            assertEquals(emptySet(), health.missing.value)
        }

    private fun TestScope.oldTownSearch(): SearchController {
        search.fixture = "cafe-oldtown"
        search.viewFixture = "cafe-oldtown-view"
        search.pinakesEmpty = true
        return controller()
    }

    @Test
    fun withTheViewKnownEachSourceIsAlsoAskedForTheView() =
        runTest {
            val c = oldTownSearch()
            c.onQueryChange("caf", Fixtures.oldTownArea)
            advanceUntilIdle()
            assertEquals(listOf(null, Fixtures.oldTown), search.photonWithin.sortedBy { it != null })
            assertEquals(listOf(null, Fixtures.oldTown), search.pinakesWithin.sortedBy { it != null })
            val rows = c.state.value.results
            // Café Yucca only the view's answer has; the view's places list first.
            assertEquals(
                setOf("Café & Conditorei 1842", "Café Zähringer", "Café Wühre", "Café Yucca"),
                rows.takeWhile { it.inView == true }.map { it.place.title }.toSet(),
            )
            assertTrue(rows.drop(4).isNotEmpty() && rows.drop(4).all { it.inView == false })
            assertEquals(SourceState.Answered, c.state.value.photon)
        }

    @Test
    fun aSlowViewRequestHoldsBackNothing() =
        runTest {
            val c = oldTownSearch()
            search.viewDelay = 5_000
            c.onQueryChange("caf", Fixtures.oldTownArea)
            advanceTimeBy(300 + 201)
            // The near answers show; the source is still loading until the view's answer comes.
            val early = c.state.value
            assertTrue("Cafe Neumärt" in early.results.map { it.place.title })
            assertTrue("Café Yucca" !in early.results.map { it.place.title })
            assertEquals(SourceState.Loading, early.photon)
            assertTrue(early.searching)
            advanceUntilIdle()
            assertTrue(
                "Café Yucca" in
                    c.state.value.results
                        .map { it.place.title },
            )
            assertFalse(c.state.value.searching)
        }

    @Test
    fun oneOfTheTwoAnsweringIsAnAnswer() =
        runTest {
            val c = oldTownSearch()
            search.viewDown = true
            c.onQueryChange("cafe", Fixtures.oldTownArea)
            advanceUntilIdle()
            assertEquals(SourceState.Answered, c.state.value.photon)
            assertEquals(SourceState.Answered, c.state.value.pinakes)
            assertTrue(
                c.state.value.results
                    .isNotEmpty(),
            )
            assertEquals(emptySet(), health.missing.value)

            search.viewDown = false
            search.photonDown = true
            search.pinakesDown = true
            c.onQueryChange("cafes", Fixtures.oldTownArea)
            advanceUntilIdle()
            assertEquals(SourceState.Answered, c.state.value.photon)
            assertTrue(
                "Café Yucca" in
                    c.state.value.results
                        .map { it.place.title },
            )

            search.viewDown = true
            c.onQueryChange("cafe bar", Fixtures.oldTownArea)
            advanceUntilIdle()
            assertTrue(c.state.value.offline)
            assertEquals(setOf(ServicePart.Search), health.missing.value)
        }

    @Test
    fun aViewWiderThanARegionIsNotAskedOnItsOwn() =
        runTest {
            val c = oldTownSearch()
            // The whole of Switzerland and more: 150 km to a corner.
            c.onQueryChange("cafe", Fixtures.oldTownArea.copy(halfDiagonalMeters = 150_000.0))
            advanceUntilIdle()
            assertEquals(listOf<GeoBox?>(null), search.photonWithin)
            assertEquals(listOf<GeoBox?>(null), search.pinakesWithin)
            // The results still list the view's places first.
            assertEquals(
                true,
                c.state.value.results
                    .first()
                    .inView,
            )
            // No view known: asked once too.
            search.photonWithin.clear()
            c.onQueryChange("cafes", Fixtures.oldTownArea.copy(view = null))
            advanceUntilIdle()
            assertEquals(listOf<GeoBox?>(null), search.photonWithin)
        }

    /** The old town's view panned about 700 m east, along the lake. */
    private val pannedView = GeoBox(west = 8.5508, south = 47.3692, east = 8.5552, north = 47.3758)
    private val pannedArea = Fixtures.oldTownArea.copy(centre = GeoPoint(47.3725, 8.553), view = pannedView)

    /**
     * The old town's cafés searched, their results shown on the map and fitted; by a text that names
     * no kind of place ("caf"), so the list has both those in view and those elsewhere, as a search
     * for a name has.
     */
    private fun TestScope.cafeResultsOnTheMap(fitted: Boolean = true): SearchController {
        val c = oldTownSearch()
        c.onQueryChange("caf", Fixtures.oldTownArea)
        c.submit(Fixtures.oldTownArea)
        advanceUntilIdle()
        if (fitted) c.resultsFitted("caf")
        search.photonWithin.clear()
        search.pinakesWithin.clear()
        search.photonQueries.clear()
        return c
    }

    @Test
    fun movingTheMapWithResultsOpenOffersToSearchThisArea() =
        runTest {
            val c = cafeResultsOnTheMap()
            assertFalse(c.state.value.canSearchThisArea)
            c.mapMovedByUser()
            assertTrue(c.state.value.canSearchThisArea)
            val before = c.state.value.results
            val recentsBefore = recents.entries.value

            c.searchThisArea(pannedArea)
            // Asked at once, no typing pause; the offer is gone and the old results stay until answers come.
            runCurrent()
            assertEquals(listOf("caf", "caf"), search.photonQueries)
            assertEquals(listOf(null, pannedView), search.photonWithin.sortedBy { it != null })
            assertEquals(listOf(null, pannedView), search.pinakesWithin.sortedBy { it != null })
            assertFalse(c.state.value.canSearchThisArea)
            assertEquals(before, c.state.value.results)
            assertTrue(c.state.value.searching)

            advanceUntilIdle()
            val after = c.state.value
            assertEquals(SearchMode.Results, after.mode)
            assertFalse(after.searching)
            // Ranked for the new view: the old town's cafés are elsewhere now.
            assertEquals(false, after.results.first { it.place.title == "Café Zähringer" }.inView)
            // The map stays where the user put it, and the history gets no second entry.
            assertNull(after.resultsToFit)
            assertEquals(recentsBefore, recents.entries.value)
        }

    @Test
    fun searchThisAreaNeverFitsTheMapItWasAskedFor() =
        runTest {
            // The first results were never fitted (none had a point, or the map was not ready).
            val c = cafeResultsOnTheMap(fitted = false)
            c.mapMovedByUser()
            c.searchThisArea(pannedArea)
            advanceUntilIdle()
            assertTrue(
                c.state.value.results
                    .any { it.place.point != null },
            )
            assertNull(c.state.value.resultsToFit)
        }

    @Test
    fun searchThisAreaIsOfferedOnlyForTheResultsOfATextSearch() =
        runTest {
            val c = controller()
            // Not with search closed.
            c.mapMovedByUser()
            assertFalse(c.state.value.mapMovedSinceAsked)
            // Not for typed coordinates on the map: no source was asked, there is no text to search for.
            c.onQueryChange("47.37, 8.54", area)
            c.back()
            assertEquals(SearchMode.Results, c.state.value.mode)
            c.mapMovedByUser()
            assertFalse(c.state.value.canSearchThisArea)
            c.searchThisArea(pannedArea)
            advanceUntilIdle()
            assertEquals(emptyList<String>(), search.photonQueries)
        }

    @Test
    fun anotherSearchOrClosingAnswersTheMapAsItIs() =
        runTest {
            val c = cafeResultsOnTheMap()
            c.mapMovedByUser()
            // A new text asks for the map as it is now: nothing to offer once it is asked.
            c.startEditing()
            c.onQueryChange("cafes", pannedArea)
            advanceUntilIdle()
            c.submit(pannedArea)
            advanceUntilIdle()
            assertFalse(c.state.value.canSearchThisArea)

            c.mapMovedByUser()
            c.close()
            assertFalse(c.state.value.mapMovedSinceAsked)
        }

    @Test
    fun theMapMovedBesideAPickedPlaceOffersItBackInTheResults() =
        runTest {
            val c = cafeResultsOnTheMap()
            c.select(
                c.state.value.results
                    .first(),
            )
            assertFalse(c.state.value.canSearchThisArea)
            c.mapMovedByUser()
            assertFalse(c.state.value.canSearchThisArea)
            c.closeCard()
            assertTrue(c.state.value.canSearchThisArea)
        }

    @Test
    fun aScopeListsTheAnswersAgainWithoutAskingOrMovingTheMap() =
        runTest {
            val c = cafeResultsOnTheMap()
            val areaFirst = c.state.value.results
            assertTrue(c.state.value.offersScope)
            assertTrue(areaFirst.any { it.inView == false })

            c.setScope(SearchScope.ThisArea)
            val inArea = c.state.value.results
            assertEquals(areaFirst.filter { it.inView == true }, inArea)
            assertEquals(SearchScope.ThisArea, c.state.value.scope)
            // Still offered, so the pick can be undone though nothing elsewhere is listed now.
            assertTrue(c.state.value.offersScope)

            c.setScope(SearchScope.Everywhere)
            val everywhere = c.state.value.results
            assertEquals(areaFirst.map { it.place.uri }.toSet(), everywhere.map { it.place.uri }.toSet())
            assertTrue(everywhere.take(4).any { it.inView == false }, everywhere.map { it.place.title }.toString())

            c.setScope(SearchScope.AreaFirst)
            assertEquals(areaFirst, c.state.value.results)
            advanceUntilIdle()
            assertEquals(emptyList<String>(), search.photonQueries)
            assertEquals(emptyList<GeoBox?>(), search.pinakesWithin)
            assertNull(c.state.value.resultsToFit)
            assertEquals(SearchMode.Results, c.state.value.mode)
        }

    @Test
    fun thePickedScopeHoldsForTheNextSearchesUntilSearchCloses() =
        runTest {
            val c = cafeResultsOnTheMap()
            c.setScope(SearchScope.ThisArea)
            // Picked before the answers come: they list for it.
            c.startEditing()
            c.onQueryChange("cafes", Fixtures.oldTownArea)
            advanceUntilIdle()
            val rows = c.state.value.results
            assertTrue(rows.isNotEmpty() && rows.all { it.inView == true }, rows.map { it.place.title to it.inView }.toString())
            c.clearQuery()
            assertEquals(SearchScope.ThisArea, c.state.value.scope)
            c.mapMovedByUser()
            c.onQueryChange("cafe", Fixtures.oldTownArea)
            c.submit(Fixtures.oldTownArea)
            advanceUntilIdle()
            c.mapMovedByUser()
            c.searchThisArea(pannedArea)
            advanceUntilIdle()
            val inPanned = c.state.value.results
            assertTrue(inPanned.isNotEmpty() && inPanned.all { it.inView == true }, inPanned.map { it.place.title }.toString())
            c.close()
            assertEquals(SearchScope.AreaFirst, c.state.value.scope)
            assertFalse(c.state.value.offersScope)
        }

    /** A view in Bern: the old town's cafés are all elsewhere. */
    private val bern =
        Fixtures.oldTownArea.copy(
            centre = GeoPoint(46.948, 7.447),
            view = GeoBox(west = 7.44, south = 46.944, east = 7.454, north = 46.952),
        )

    @Test
    fun nothingInTheAreaSaysSoAndKeepsTheChips() =
        runTest {
            val c = cafeResultsOnTheMap()
            c.setScope(SearchScope.ThisArea)
            c.startEditing()
            c.onQueryChange("cafes", bern)
            c.submit(bern)
            advanceUntilIdle()
            assertEquals(emptyList(), c.state.value.results)
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertTrue(c.state.value.offersScope)
            // A kind of place: the map marks those of its tiles in view, so the line does not say there are none.
            assertEquals("Nothing to list for “cafes”: the map marks any in view", statusLine(c.state.value))
            assertEquals(
                "Nothing in this area matches “cafes odeon”",
                statusLine(c.state.value.copy(query = "cafes odeon", resultsQuery = "cafes odeon")),
            )
            // Typing again and Back return to these results, not out of search.
            c.startEditing()
            assertTrue(c.back())
            assertEquals(SearchMode.Results, c.state.value.mode)
            // Nothing listed, nothing fitted: the chips still must not fly the map off to the places elsewhere.
            c.setScope(SearchScope.Everywhere)
            val rows = c.state.value.results
            assertTrue(rows.isNotEmpty() && rows.all { it.inView == false })
            assertNull(c.state.value.resultsToFit)
            c.setScope(SearchScope.AreaFirst)
            assertEquals(
                rows.map { it.place.uri }.toSet(),
                c.state.value.results
                    .map { it.place.uri }
                    .toSet(),
            )
            assertNull(c.state.value.resultsToFit)
            // The map stayed on the area: the chips stay too, so This area can be picked again.
            assertTrue(c.state.value.offersScope)
            c.setScope(SearchScope.ThisArea)
            assertEquals(emptyList(), c.state.value.results)
        }

    @Test
    fun chipsKeptAfterAnUnpickGoWithTheNextText() =
        runTest {
            val c = cafeResultsOnTheMap()
            c.setScope(SearchScope.ThisArea)
            c.startEditing()
            c.onQueryChange("cafes", bern)
            c.submit(bern)
            advanceUntilIdle()
            c.setScope(SearchScope.AreaFirst)
            assertTrue(c.state.value.offersScope)
            // A new text searched with every result elsewhere: no pick, no chips, and its fit moves the map once marks are read.
            c.startEditing()
            c.onQueryChange("cafe", bern)
            c.submit(bern)
            advanceUntilIdle()
            assertTrue(
                c.state.value.results
                    .all { it.inView == false },
            )
            assertFalse(c.state.value.offersScope)
            c.mapMarked("cafe", emptyList())
            assertNotNull(c.state.value.resultsToFit)
            // The same text searched again later is a new search too: a chip tapped for it, another text, it again.
            c.resultsFitted("cafe")
            c.setScope(SearchScope.ThisArea)
            c.setScope(SearchScope.AreaFirst)
            assertTrue(c.state.value.offersScope)
            for (text in listOf("cafes", "cafe")) {
                c.startEditing()
                c.onQueryChange(text, bern)
                c.submit(bern)
                advanceUntilIdle()
            }
            assertEquals("cafe", c.state.value.resultsQuery)
            assertFalse(c.state.value.offersScope)
        }

    @Test
    fun aChipTappedWhileTypingLeavesTheFitToSearch() =
        runTest {
            val c = oldTownSearch()
            c.startEditing()
            c.onQueryChange("cafe", Fixtures.oldTownArea)
            advanceUntilIdle()
            assertEquals(SearchMode.Editing, c.state.value.mode)
            assertTrue(c.state.value.offersScope)
            c.setScope(SearchScope.Everywhere)
            c.submit(Fixtures.oldTownArea)
            advanceUntilIdle()
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertNotNull(c.state.value.resultsToFit)
        }

    @Test
    fun aChipTappedBeforeAnyPointArrivedStillFitsSlowerResults() =
        runTest {
            search.photonDelay = 50L
            search.viewDelay = 200L
            search.pinakesDelay = 500L
            search.photonEmpty = true
            search.viewDown = true
            search.pinakesResponder = { _, within, _ ->
                PinakesAnswer(items = if (within != null) emptyList() else Fixtures.pinakes("grossmuenster"))
            }
            val c = controller()
            c.setScope(SearchScope.ThisArea)
            c.startEditing()
            c.onQueryChange("grossmuenster", bern)
            c.submit(bern)
            advanceTimeBy(400)
            runCurrent()
            assertTrue(c.state.value.searching)
            assertTrue(
                c.state.value.results
                    .none { it.place.point != null },
            )
            assertTrue(c.state.value.offersScope)

            c.setScope(SearchScope.Everywhere)
            assertNull(c.state.value.fittedQuery)

            advanceUntilIdle()
            assertFalse(c.state.value.searching)
            assertTrue(
                c.state.value.results
                    .any { it.place.point != null },
            )
            assertNotNull(c.state.value.resultsToFit)
        }

    @Test
    fun setScopeStillListsElsewhereResultsWhenEmptyInViewAnswersCoalesce() =
        runTest {
            search.photonDelay = 50L
            search.pinakesDelay = 50L
            search.viewDelay = 200L
            search.photonEmpty = false
            search.fixture = "cafe-oldtown"
            search.pinakesEmpty = true
            search.viewDown = true
            val c = controller()
            c.setScope(SearchScope.ThisArea)
            c.startEditing()
            c.onQueryChange("cafe", bern)
            c.submit(bern)
            advanceTimeBy(400)
            runCurrent()
            assertEquals(emptyList(), c.state.value.results)

            c.setScope(SearchScope.Everywhere)
            assertTrue(
                c.state.value.results
                    .isNotEmpty(),
                "Everywhere should list Photon near results even when StateFlow coalesced empty This area lists",
            )
            advanceUntilIdle()
            assertNotNull(c.state.value.resultsToFit)

            // Once a result with a point is already shown, tapping a scope chip keeps the map there.
            c.close()
            search.photonDelay = 50L
            search.viewDelay = 50L
            search.pinakesDelay = 500L
            search.photonEmpty = false
            search.viewDown = false
            search.pinakesResponder = null
            search.pinakesEmpty = true
            search.fixture = "cafe-oldtown"
            search.viewFixture = "cafe-oldtown"
            c.startEditing()
            c.onQueryChange("cafe", Fixtures.oldTownArea)
            c.submit(Fixtures.oldTownArea)
            advanceTimeBy(400)
            runCurrent()
            assertTrue(c.state.value.searching)
            assertTrue(
                c.state.value.results
                    .any { it.place.point != null },
            )
            c.setScope(SearchScope.Everywhere)
            assertEquals("cafe", c.state.value.fittedQuery)
            advanceUntilIdle()
            assertNull(c.state.value.resultsToFit)
        }

    @Test
    fun aChipTappedWhileCategoryOverpassWaitsWithOffScreenResultsStillFitsLater() =
        runTest {
            val delayedOverpass =
                object : PlaceSearch by search {
                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> {
                        delay(500L)
                        return SourceAnswer.Answered(emptyList(), "o")
                    }
                }
            search.photonDelay = 50L
            search.viewDelay = 50L
            search.pinakesDelay = 50L
            search.photonEmpty = false
            search.viewDown = true
            search.pinakesEmpty = true
            search.fixture = "cafe-oldtown"
            val c = SearchController(delayedOverpass, recents, this, hours = hours, io = UnconfinedTestDispatcher(testScheduler))
            c.startEditing()
            c.onQueryChange("cafe", bern)
            c.submit(bern)
            advanceTimeBy(400)
            runCurrent()
            assertEquals(SourceState.Loading, c.state.value.overpass)
            assertTrue(
                c.state.value.results
                    .any { it.place.point != null },
            )
            assertNull(c.state.value.resultsToFit)

            c.setScope(SearchScope.Everywhere)
            assertNull(c.state.value.fittedQuery)

            advanceUntilIdle()
            assertNotNull(c.state.value.resultsToFit)
            c.mapMarked("cafe", emptyList())
            assertNotNull(c.state.value.resultsToFit)
        }

    @Test
    fun aLonePlaceInThisAreaKeepsTheListAndItsChips() =
        runTest {
            // The panned view holds one of the cafés, the others are elsewhere.
            val c = cafeResultsOnTheMap()
            c.setScope(SearchScope.ThisArea)
            c.startEditing()
            c.onQueryChange("cafes", pannedArea)
            c.submit(pannedArea)
            advanceUntilIdle()
            val rows = c.state.value.results
            assertEquals(1, rows.size, rows.map { it.place.title }.toString())
            // Search does not open it as it opens a lone result: the list stays with its chips.
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertTrue(c.state.value.offersScope)
            c.select(rows.single())
            c.closeCard()
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertEquals(SearchScope.ThisArea, c.state.value.scope)
        }

    @Test
    fun noChipsWhereAScopeWouldChangeNothing() =
        runTest {
            val c = oldTownSearch()
            // No view known: one list whatever the scope.
            c.onQueryChange("cafe", Fixtures.oldTownArea.copy(view = null))
            advanceUntilIdle()
            assertTrue(
                c.state.value.results
                    .isNotEmpty(),
            )
            assertFalse(c.state.value.offersScope)
            // Typed coordinates: no source asked.
            c.onQueryChange("47.37, 8.54", area)
            assertFalse(c.state.value.offersScope)
            // Every result in view: This area and Everywhere list the same.
            search.fixture = "cafe-oldtown-view"
            search.viewFixture = "cafe-oldtown-view"
            c.onQueryChange("cafes", Fixtures.oldTownArea)
            advanceUntilIdle()
            assertTrue(
                c.state.value.results
                    .all { it.inView == true },
            )
            assertFalse(c.state.value.offersScope)
        }

    /** A café the map's tiles mark at [lat], [lon] for a search for cafés ([SearchController.mapMarked]). */
    private fun mark(
        node: Long,
        name: String,
        lat: Double,
        lon: Double,
    ) = SearchResult(
        PlaceRef(
            uri = "https://www.openstreetmap.org/node/$node",
            name = name,
            point = GeoPoint(lat, lon),
            osm = OsmId(OsmType.Node, node),
            source = PlaceSource.Map,
            category = "Café",
        ),
        kind = PlaceKind.Cafe,
        inView = true,
    )

    // In the old town's view: near its centre (47.3725, 8.544), farther out, and outside it.
    private val nearMark = mark(1, "Café Nahe", 47.3726, 8.5441)
    private val farMark = mark(2, "Café Weiter", 47.3700, 8.5422)
    private val outsideMark = mark(3, "Café Draussen", 47.3800, 8.5500)

    // Café Zähringer, which Photon lists, as the map's tiles hold it.
    private val listedMark = mark(288340413, "Café Zähringer", 47.3735998, 8.5447955)

    @Test
    fun aKindOfPlaceListsThePlacesTheMapMarksInTheAreaSearchedAfterThoseInView() =
        runTest {
            val c = oldTownSearch()
            c.startEditing()
            c.onQueryChange("cafe", Fixtures.oldTownArea)
            c.submit(Fixtures.oldTownArea)
            advanceUntilIdle()
            val results = c.state.value.results
            c.mapMarked("cafe", listOf(farMark, outsideMark, listedMark, nearMark, nearMark))
            val s = c.state.value
            // Outside the view searched, or listed already (once from each tile it lies on): no row.
            assertEquals(listOf(nearMark, farMark), s.marked)
            // A kind of place lists this area: the results in it, then the marks, nearest the centre first.
            assertEquals(SearchScope.ThisArea, s.listedScope)
            assertEquals(results + listOf(nearMark, farMark), s.listed)
            assertEquals(listOf(null), resultGroups(s.listed, s.listedScope).map { it.title })
            // Unpicked: the places in this area end with them; "Elsewhere" follows.
            c.setScope(SearchScope.AreaFirst)
            val groups = resultGroups(c.state.value.listed, c.state.value.listedScope)
            assertEquals(null, groups.first().title)
            assertEquals(
                listOf("Café Nahe", "Café Weiter"),
                groups
                    .first()
                    .results
                    .takeLast(2)
                    .map { it.place.title },
            )
            assertEquals(ELSEWHERE, groups.last().title)
            assertTrue(groups.last().results.none { it.place.source == PlaceSource.Map })
            // The map's pins stay those of the results: the marks keep their own marks.
            assertEquals(results, s.results)
            assertEquals(
                c.state.value.results
                    .filter { it.inView == true },
                results,
            )
            // This area lists them too; Everywhere, the best matches wherever they are, does not.
            c.setScope(SearchScope.ThisArea)
            assertEquals(
                listOf("Café Nahe", "Café Weiter"),
                c.state.value.listed
                    .takeLast(2)
                    .map { it.place.title },
            )
            c.setScope(SearchScope.Everywhere)
            assertEquals(c.state.value.results, c.state.value.listed)
        }

    @Test
    fun marksInViewOfferTheChipsWhenEveryResultIsElsewhere() =
        runTest {
            // Photon lists only cafés outside this small view of the old town (cafe-oldtown's near answer).
            search.fixture = "cafe-oldtown"
            search.viewDown = true
            search.pinakesEmpty = true
            val c = controller()
            val view = GeoBox(west = 8.5435, south = 47.3722, east = 8.5445, north = 47.3728)
            val small = SearchArea(centre = GeoPoint(47.3725, 8.544), zoom = 18.0, halfDiagonalMeters = 50.0, view = view)
            c.startEditing()
            c.onQueryChange("cafe", small)
            c.submit(small)
            advanceUntilIdle()
            val results = c.state.value.results
            // Nothing in the area to list from servers, and marks have not been read yet: wait before fitting Elsewhere.
            assertTrue(results.isNotEmpty() && results.all { it.inView == false })
            assertEquals(SearchScope.AreaFirst, c.state.value.listedScope)
            assertEquals(results, c.state.value.listed)
            assertFalse(c.state.value.offersScope)
            assertNull(c.state.value.resultsToFit)
            c.mapMarked("cafe", listOf(nearMark))
            // "This area" now lists the café the map marks there, alone, and the chips offer the others without zooming out.
            assertEquals(SearchScope.ThisArea, c.state.value.listedScope)
            assertNull(c.state.value.resultsToFit)
            assertEquals(listOf(nearMark), c.state.value.listed)
            assertTrue(c.state.value.offersScope)
            assertEquals(listOf(null), resultGroups(c.state.value.listed, c.state.value.listedScope).map { it.title })
            // The phone sheet's lowest height shows the first row drawn, the mark in this area, not
            // the first result, which is drawn under it, elsewhere.
            assertEquals(resultKey(nearMark), firstRowKey(c.state.value, recentsShown = false))
            assertEquals(null, firstRowKey(c.state.value, recentsShown = true))
            // Unpicked, the results elsewhere are back under the mark.
            c.setScope(SearchScope.AreaFirst)
            assertEquals(listOf(null, ELSEWHERE), resultGroups(c.state.value.listed, c.state.value.listedScope).map { it.title })
            assertEquals(results + nearMark, c.state.value.listed)
        }

    @Test
    fun aKindOfPlaceListsThisAreaUntilAChipSaysOtherwise() =
        runTest {
            val c = oldTownSearch()
            c.startEditing()
            c.onQueryChange("cafe", Fixtures.oldTownArea)
            c.submit(Fixtures.oldTownArea)
            advanceUntilIdle()
            val s = c.state.value
            // Only the cafés in view, as if This area were picked: its chip shows picked, and the fit
            // frames them, as it never leaves the area.
            assertEquals(SearchScope.AreaFirst, s.scope)
            assertEquals(SearchScope.ThisArea, s.listedScope)
            assertEquals(
                setOf("Café & Conditorei 1842", "Café Zähringer", "Café Wühre", "Café Yucca"),
                s.results.map { it.place.title }.toSet(),
            )
            assertEquals(s.results, s.resultsToFit)
            // The chips offer the cafés elsewhere.
            assertTrue(s.offersScope)
            assertEquals(SearchMode.Results, s.mode)
            c.resultsFitted("cafe")

            // Unpicking This area lists both, without asking again or moving the map.
            c.setScope(SearchScope.AreaFirst)
            val both = c.state.value
            assertEquals(SearchScope.AreaFirst, both.listedScope)
            assertEquals(s.results, both.results.takeWhile { it.inView == true })
            assertTrue(both.results.any { it.inView == false })
            assertTrue(both.offersScope)
            assertNull(both.resultsToFit)
            assertEquals(listOf<String>("cafe", "cafe"), search.photonQueries)

            // The unpick was for that search: the next kind of place lists its area again.
            c.startEditing()
            c.onQueryChange("cafes", Fixtures.oldTownArea)
            c.submit(Fixtures.oldTownArea)
            advanceUntilIdle()
            assertEquals(SearchScope.ThisArea, c.state.value.listedScope)
            assertTrue(
                c.state.value.results
                    .all { it.inView == true },
            )

            // Everywhere is a pick, held for the next kind of place too.
            c.setScope(SearchScope.Everywhere)
            c.startEditing()
            c.onQueryChange("cafe", Fixtures.oldTownArea)
            c.submit(Fixtures.oldTownArea)
            advanceUntilIdle()
            assertEquals(SearchScope.Everywhere, c.state.value.listedScope)
            assertTrue(
                c.state.value.results
                    .any { it.inView == false },
            )

            // A text that names no kind of place lists both, as before.
            c.setScope(SearchScope.AreaFirst)
            c.startEditing()
            c.onQueryChange("caf", Fixtures.oldTownArea)
            c.submit(Fixtures.oldTownArea)
            advanceUntilIdle()
            assertEquals(SearchScope.AreaFirst, c.state.value.listedScope)
            assertTrue(
                c.state.value.results
                    .any { it.inView == false },
            )
        }

    @Test
    fun thisAreaPickedOverAKindOfPlaceHoldsForTheTextsSearchedNext() =
        runTest {
            val c = oldTownSearch()
            c.startEditing()
            c.onQueryChange("cafe", Fixtures.oldTownArea)
            c.submit(Fixtures.oldTownArea)
            advanceUntilIdle()
            assertEquals(SearchScope.ThisArea, c.state.value.listedScope)
            // This area listed by default is no pick; picked, it holds for a name searched next.
            c.setScope(SearchScope.ThisArea)
            assertEquals(SearchScope.ThisArea, c.state.value.scope)
            c.startEditing()
            c.onQueryChange("caf", Fixtures.oldTownArea)
            c.submit(Fixtures.oldTownArea)
            advanceUntilIdle()
            assertEquals(SearchScope.ThisArea, c.state.value.listedScope)
            assertTrue(
                c.state.value.results
                    .all { it.inView == true },
            )
        }

    @Test
    fun aKindOfPlaceWithEveryResultInViewOffersNoChips() =
        runTest {
            search.fixture = "cafe-oldtown-view"
            search.viewFixture = "cafe-oldtown-view"
            search.pinakesEmpty = true
            val c = controller()
            c.onQueryChange("cafe", Fixtures.oldTownArea)
            advanceUntilIdle()
            assertEquals(SearchScope.ThisArea, c.state.value.listedScope)
            assertTrue(
                c.state.value.results
                    .all { it.inView == true },
            )
            // Nothing elsewhere to leave out: the chips would change nothing.
            assertFalse(c.state.value.offersScope)
        }

    @Test
    fun aKindOfPlaceTheMapWasFittedToElsewhereKeepsListingThem() =
        runTest {
            // As aKindOfPlaceListsItsAreaOnceAnAnswerHasAPlaceInIt, but searched: the map fits the
            // near answer's cafés, all elsewhere, before the view's answer has one in the area.
            search.fixture = "cafe-oldtown"
            search.viewFixture = "cafe-oldtown-view"
            search.pinakesEmpty = true
            search.viewDelay = 5_000
            val c = controller()
            val yucca = Fixtures.photon("cafe-oldtown-view").first { it.name == "Café Yucca" }.point
            val view = GeoBox(west = yucca.lon - 0.0002, south = yucca.lat - 0.0002, east = yucca.lon + 0.0002, north = yucca.lat + 0.0002)
            val small = SearchArea(centre = yucca, zoom = 19.0, halfDiagonalMeters = 30.0, view = view)
            c.startEditing()
            c.onQueryChange("cafe", small)
            c.submit(small)
            advanceTimeBy(300 + 201)
            c.mapMarked("cafe", emptyList())
            assertNotNull(c.state.value.resultsToFit)
            c.resultsFitted("cafe")
            advanceUntilIdle()
            // The map is on the cafés elsewhere: they stay listed and drawn, with Café Yucca in the area.
            val s = c.state.value
            assertEquals(SearchScope.AreaFirst, s.listedScope)
            assertTrue("Café Yucca" in s.results.map { it.place.title })
            assertTrue(s.results.any { it.inView == false })
            assertEquals(s.results, s.listed)
            c.mapMarked("cafe", listOf(mark(7, "Café Klein", yucca.lat, yucca.lon + 0.0001)))
            assertEquals(SearchScope.AreaFirst, c.state.value.listedScope)
            assertTrue(
                c.state.value.listed
                    .any { it.inView == false },
            )
        }

    @Test
    fun theRowsSearchThisAreaKeepsOfTheAreaBeforeListNothingInTheNewOne() =
        runTest {
            val c = oldTownSearch()
            c.startEditing()
            c.onQueryChange("cafe", Fixtures.oldTownArea)
            c.submit(Fixtures.oldTownArea)
            advanceUntilIdle()
            c.resultsFitted("cafe")
            c.mapMarked("cafe", listOf(nearMark, farMark))
            assertEquals(SearchScope.ThisArea, c.state.value.listedScope)
            // Moved to Bern, where none of the answers' cafés is: Search this area stays in This area
            // with nothing listed (no old-town mark leaks in) and offers Everywhere for places elsewhere.
            c.mapMovedByUser()
            c.searchThisArea(bern)
            advanceUntilIdle()
            val s = c.state.value
            assertEquals(SearchScope.ThisArea, s.listedScope)
            assertTrue(s.listed.isEmpty())
            assertTrue(s.marked.isEmpty())
            assertTrue(s.elsewhereLeftOut)
            assertTrue(s.offersScope)
            c.setScope(SearchScope.AreaFirst)
            assertEquals(SearchScope.AreaFirst, c.state.value.listedScope)
            assertTrue(
                c.state.value.listed
                    .isNotEmpty() &&
                    c.state.value.listed
                        .all { it.inView == false },
            )
        }

    @Test
    fun aKindOfPlaceListsItsAreaOnceAnAnswerHasAPlaceInIt() =
        runTest {
            // The near answer has only cafés outside this small view; the view's answer, later, has one in it.
            search.fixture = "cafe-oldtown"
            search.viewFixture = "cafe-oldtown-view"
            search.pinakesEmpty = true
            search.viewDelay = 5_000
            val c = controller()
            val yucca = Fixtures.photon("cafe-oldtown-view").first { it.name == "Café Yucca" }.point
            val view = GeoBox(west = yucca.lon - 0.0002, south = yucca.lat - 0.0002, east = yucca.lon + 0.0002, north = yucca.lat + 0.0002)
            val small = SearchArea(centre = yucca, zoom = 19.0, halfDiagonalMeters = 30.0, view = view)
            c.onQueryChange("cafe", small)
            advanceTimeBy(300 + 201)
            assertEquals(SearchScope.AreaFirst, c.state.value.listedScope)
            assertTrue(
                c.state.value.results
                    .isNotEmpty() &&
                    c.state.value.results
                        .all { it.inView == false },
            )
            advanceUntilIdle()
            assertEquals(SearchScope.ThisArea, c.state.value.listedScope)
            assertEquals(
                listOf("Café Yucca"),
                c.state.value.results
                    .map { it.place.title },
            )
            assertTrue(c.state.value.offersScope)
        }

    @Test
    fun theMarksListedStayOnceTheUserMovesTheMapUntilTheAreaIsSearchedAgain() =
        runTest {
            val c = oldTownSearch()
            c.startEditing()
            c.onQueryChange("cafe", Fixtures.oldTownArea)
            c.submit(Fixtures.oldTownArea)
            advanceUntilIdle()
            c.mapMarked("cafe", listOf(farMark))
            // The map's own fit draws other marks (zoomed in, fewer are in view): they add rows, none go.
            c.mapMarked("cafe", listOf(nearMark))
            assertEquals(listOf(nearMark, farMark), c.state.value.marked)
            // A pan: the marks of the new view are not those of the area searched.
            c.mapMovedByUser()
            c.mapMarked("cafe", listOf(nearMark, mark(4, "Café Neu", 47.3725, 8.5445)))
            assertEquals(listOf(nearMark, farMark), c.state.value.marked)
            // Search this area, the map moved north: its view's marks, nearest its centre; the old ones
            // in it stay listed, those outside it go.
            val north = GeoBox(west = 8.5418, south = 47.3712, east = 8.5462, north = 47.3778)
            val northArea = SearchArea(centre = GeoPoint(47.3745, 8.544), zoom = 16.0, halfDiagonalMeters = 400.0, view = north)
            c.searchThisArea(northArea)
            runCurrent()
            val northMark = mark(5, "Café Nord", 47.3770, 8.5440)
            c.mapMarked("cafe", listOf(northMark, farMark))
            assertEquals(listOf(nearMark, northMark), c.state.value.marked)
            advanceUntilIdle()
            assertEquals(listOf(nearMark, northMark), c.state.value.marked)
            // A pick moves the map: the list it goes back to is the one it left.
            c.select(nearMark)
            c.closeCard()
            assertEquals(SearchMode.Results, c.state.value.mode)
            c.mapMarked("cafe", listOf(mark(4, "Café Neu", 47.3745, 8.5445)))
            assertEquals(listOf(nearMark, northMark), c.state.value.marked)
        }

    @Test
    fun marksAreListedOnlyForTheKindOfPlaceSearchedAndGoWithItsText() =
        runTest {
            val c = oldTownSearch()
            c.startEditing()
            c.onQueryChange("cafe", Fixtures.oldTownArea)
            c.submit(Fixtures.oldTownArea)
            advanceUntilIdle()
            // For another text than the results answer: nothing.
            c.mapMarked("bakery", listOf(nearMark))
            assertEquals(emptyList(), c.state.value.marked)
            c.mapMarked("cafe", listOf(nearMark))
            assertEquals(listOf(nearMark), c.state.value.marked)
            // Another text drops them with its answers.
            c.onQueryChange("cafe odeon", Fixtures.oldTownArea)
            c.submit(Fixtures.oldTownArea)
            advanceUntilIdle()
            assertEquals(emptyList(), c.state.value.marked)
            // "cafe odeon" names one place, not a kind: the map marks nothing to list.
            c.mapMarked("cafe odeon", listOf(nearMark))
            assertEquals(emptyList(), c.state.value.marked)
            c.close()
            assertEquals(emptyList(), c.state.value.listed)
        }

    @Test
    fun theMarksCountAsReadForTheAreaSearchedOnceTheMapHasReadThemEvenNone() =
        runTest {
            search.photonDown = true
            search.viewDown = true
            search.pinakesEmpty = true
            val c = controller()
            c.startEditing()
            c.onQueryChange("cafe", Fixtures.oldTownArea)
            c.submit(Fixtures.oldTownArea)
            advanceUntilIdle()
            // The answers are in, the map's marks not yet: a kind of place may still list some.
            assertFalse(c.state.value.marksRead)
            // A read for another text does not count.
            c.mapMarked("bakery", emptyList())
            assertFalse(c.state.value.marksRead)
            // The map marks none there: nothing to list is the answer.
            c.mapMarked("cafe", emptyList())
            assertTrue(c.state.value.marksRead)
            // A pan: the map is no longer on the area searched.
            c.mapMovedByUser()
            assertFalse(c.state.value.marksRead)
            // Search this area asks again: its view's marks are not read yet, then they are (some).
            c.searchThisArea(Fixtures.oldTownArea)
            advanceUntilIdle()
            assertFalse(c.state.value.marksRead)
            c.mapMarked("cafe", listOf(nearMark))
            assertTrue(c.state.value.marksRead)
            // A pick moves the map to it.
            c.select(nearMark)
            assertFalse(c.state.value.marksRead)
        }

    @Test
    fun aKindOfPlaceNothingIsListedForListsTheMarksWithTheirKeptHours() =
        runTest {
            search.photonDown = true
            search.viewDown = true
            search.pinakesEmpty = true
            keptHours = mapOf(OsmId(OsmType.Node, 1) to "Mo-Su 07:00-19:00")
            val c = controller()
            c.startEditing()
            c.onQueryChange("cafe", Fixtures.oldTownArea)
            c.submit(Fixtures.oldTownArea)
            advanceUntilIdle()
            assertEquals(emptyList(), c.state.value.results)
            c.mapMarked("cafe", listOf(farMark, nearMark))
            val s = c.state.value
            assertEquals(listOf("Café Nahe", "Café Weiter"), s.listed.map { it.place.title })
            assertEquals("Mo-Su 07:00-19:00", s.listed.first().openingHours)
            assertEquals(null, s.listed.last().openingHours)
            // The rows are there: no line says there is nothing to list, and Back from the bar returns to them.
            assertTrue(statusLine(s)?.startsWith("Nothing to list") != true)
            c.startEditing()
            assertTrue(c.back())
            assertEquals(SearchMode.Results, c.state.value.mode)
        }

    @Test
    fun markedRowsAreTheNearestThirtyInTheView() {
        val many = (0 until 40).map { mark(100L + it, "Café $it", 47.3725 + it * 0.00005, 8.544) }
        val rows = markedRows(listed = emptyList(), many.reversed(), Fixtures.oldTownArea, results = emptyList())
        assertEquals((0 until SearchController.MAX_MARKED_ROWS).map { "Café $it" }, rows.map { it.place.title })
        // Without a known view, every mark counts and none says it is in view.
        val unknown = markedRows(listed = emptyList(), listOf(outsideMark), Fixtures.zurich, results = emptyList())
        assertEquals(listOf(null), unknown.map { it.inView })
    }

    @Test
    fun aFullListOfMarksKeepsItsRowsWhenALaterReadDrawsNearerOnes() {
        // Thirty listed, the farthest last; a later read draws a nearer one, which would push it out.
        val listed = (0 until SearchController.MAX_MARKED_ROWS).map { mark(200L + it, "Café $it", 47.3726 + it * 0.00005, 8.5441) }
        val nearer = mark(300, "Café Mitte", 47.3725, 8.544)
        val rows = markedRows(listed, listOf(nearer) + listed, Fixtures.oldTownArea, results = emptyList())
        assertEquals(listed.map { it.place.uri }, rows.map { it.place.uri })
        // One fewer listed: the nearer one joins, first.
        val fewer = markedRows(listed.dropLast(1), listOf(nearer), Fixtures.oldTownArea, results = emptyList())
        assertEquals(listOf(nearer.place.uri) + listed.dropLast(1).map { it.place.uri }, fewer.map { it.place.uri })
    }

    @Test
    fun searchThisAreaListsTheNewViewsNearestMarksOverAFullListOfTheOldOnes() =
        runTest {
            val c = oldTownSearch()
            c.startEditing()
            c.onQueryChange("cafe", Fixtures.oldTownArea)
            c.submit(Fixtures.oldTownArea)
            advanceUntilIdle()
            // Thirty listed north of the old town's centre.
            val north = (0 until SearchController.MAX_MARKED_ROWS).map { mark(400L + it, "Café N$it", 47.3726 + it * 0.00005, 8.5441) }
            c.mapMarked("cafe", north)
            assertEquals(
                north.map { it.place.uri },
                c.state.value.marked
                    .map { it.place.uri },
            )
            // The map moved a little south, so all thirty are still in view; the new centre has its own.
            c.mapMovedByUser()
            val south =
                SearchArea(centre = GeoPoint(47.3715, 8.544), zoom = 16.0, halfDiagonalMeters = 400.0, view = Fixtures.oldTownArea.view)
            c.searchThisArea(south)
            runCurrent()
            val nearSouth = mark(500, "Café Süd", 47.3715, 8.544)
            c.mapMarked("cafe", listOf(nearSouth))
            val marked = c.state.value.marked
            assertEquals(nearSouth.place.uri, marked.first().place.uri)
            assertEquals(SearchController.MAX_MARKED_ROWS, marked.size)
            // From then on the new area's thirty are kept.
            c.mapMarked("cafe", listOf(mark(501, "Café Mitte Süd", 47.37151, 8.544)))
            assertEquals(
                marked.map { it.place.uri },
                c.state.value.marked
                    .map { it.place.uri },
            )
            advanceUntilIdle()
        }

    // 2X32+XJ is a spot in Lugano (8FRC2X32+XJ, 46.005, 8.9515). Placed near the map in Zürich it
    // would be 8FVC2X32+XJ, 110 km north of it.
    private fun assertInLugano(result: SearchResult) {
        val point = assertNotNull(result.place.point)
        assertTrue(abs(point.lat - 46.005) < 1e-3 && abs(point.lon - 8.9515) < 1e-3, "$point")
        assertEquals(PlaceSource.Coordinates, result.place.source)
    }

    @Test
    fun aShortPlusCodeWithItsTownIsPlacedNearTheTownAndOnlyTheTownIsAsked() =
        runTest {
            search.fixture = "lugano"
            val c = controller()
            c.startEditing()
            c.type("2X32+XJ Lugano")
            advanceUntilIdle()
            // Typed one letter at a time: one question after the pause, for the town only.
            assertEquals(listOf("Lugano"), search.photonQueries)
            assertEquals(emptyList(), search.pinakesQueries)
            assertInLugano(
                c.state.value.results
                    .single(),
            )
            assertNull(statusLine(c.state.value))
            // Search opens it without asking again.
            c.submit(area)
            advanceUntilIdle()
            assertEquals(SearchMode.Selected, c.state.value.mode)
            assertInLugano(assertNotNull(c.state.value.selected))
            assertEquals(listOf("Lugano"), search.photonQueries)
        }

    @Test
    fun aPlusCodeWithThePostcodeBeforeItsTownSendsOnlyTheTown() =
        runTest {
            search.fixture = "lugano"
            val c = controller()
            c.startEditing()
            // Typed one character at a time with a pause after each: the code never goes out, also
            // not while the postcode is typed; the town is looked up from its first letter on.
            val typed = "2X32+XJ 6900 Lugano"
            for (i in 1..typed.length) {
                c.onQueryChange(typed.take(i), area)
                advanceUntilIdle()
            }
            assertEquals(emptyList(), search.photonQueries.filter { "2X32" in it.uppercase() })
            assertEquals(emptyList(), search.pinakesQueries)
            assertEquals(listOf("6900 L", "6900 Lu", "6900 Lug", "6900 Luga", "6900 Lugan", "6900 Lugano"), search.photonQueries)
            // Search places it near the town found.
            c.submit(area)
            advanceUntilIdle()
            assertEquals(SearchMode.Selected, c.state.value.mode)
            assertInLugano(assertNotNull(c.state.value.selected))
        }

    @Test
    fun aPlusCodeAfterItsTownSendsOnlyTheTown() =
        runTest {
            search.fixture = "lugano"
            val c = controller()
            c.startEditing()
            // Typed one character at a time with a pause after each: the town is searched as text
            // with the code's first 3 characters, then nothing goes out until the code is whole, and
            // then only the town is looked up.
            val typed = "Lugano 2X32+XJ"
            for (i in 1..typed.length) {
                c.onQueryChange(typed.take(i), area)
                advanceUntilIdle()
            }
            assertEquals(listOf("Lug", "Luga", "Lugan", "Lugano", "Lugano 2", "Lugano 2X", "Lugano 2X3", "Lugano"), search.photonQueries)
            assertEquals(emptyList(), search.pinakesQueries.filter { "2X32" in it.first.uppercase() })
            assertInLugano(
                c.state.value.results
                    .single(),
            )
            // Search opens it without asking again.
            c.submit(area)
            advanceUntilIdle()
            assertEquals(SearchMode.Selected, c.state.value.mode)
            assertInLugano(assertNotNull(c.state.value.selected))
            assertEquals("Lugano", search.photonQueries.last())
        }

    @Test
    fun aPlusCodeAfterItsTownInAGeoLinkSendsOnlyTheTown() =
        runTest {
            search.fixture = "lugano"
            val c = controller()
            c.startEditing()
            val typed = "geo:0,0?q=Lugano+2X32%2BXJ"
            for (i in "geo:0,0?q=".length + 1..typed.length) {
                c.onQueryChange(typed.take(i), area)
                advanceUntilIdle()
            }
            assertEquals(emptyList(), search.photonQueries.filter { "2X32" in it.uppercase() })
            assertEquals(emptyList(), search.pinakesQueries.filter { "2X32" in it.first.uppercase() })
            assertEquals("Lugano", search.photonQueries.last())
            assertInLugano(
                c.state.value.results
                    .single(),
            )
        }

    @Test
    fun aPlusCodeAfterItsTownWithTextOrALabelAfterItSendsOnlyTheTown() =
        runTest {
            search.fixture = "lugano"
            // Typed one character at a time with a pause after each, then Search: the whole code never
            // goes out, with a country or a label typed after it, in the bar and in a geo: link.
            for (typed in listOf("Lugano 2X32+XJ, Switzerland", "Lugano 2X32+XJ (Home)", "geo:0,0?q=Lugano+2X32%2BXJ(Home)")) {
                search.photonQueries.clear()
                search.pinakesQueries.clear()
                val c = controller()
                c.startEditing()
                for (i in 1..typed.length) {
                    c.onQueryChange(typed.take(i), area)
                    advanceUntilIdle()
                }
                c.submit(area)
                advanceUntilIdle()
                assertEquals(emptyList(), search.photonQueries.filter { "2X32" in it.uppercase() }, typed)
                assertEquals(emptyList(), search.pinakesQueries.filter { "2X32" in it.first.uppercase() }, typed)
                assertEquals(SearchMode.Selected, c.state.value.mode, typed)
                assertInLugano(assertNotNull(c.state.value.selected))
            }
            assertEquals("Lugano", search.photonQueries.last())
        }

    @Test
    fun aPlusCodeAsGoogleMapsCopiesItOpensOnSearch() =
        runTest {
            search.fixture = "lugano"
            val c = controller()
            c.onQueryChange("2x32+xj, Lugano, Switzerland", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(listOf("Lugano, Switzerland"), search.photonQueries)
            assertEquals(emptyList(), search.pinakesQueries)
            assertEquals(SearchMode.Selected, c.state.value.mode)
            assertInLugano(assertNotNull(c.state.value.selected))
        }

    @Test
    fun aPlusCodeInAGeoLinkWithItsTownIsPlacedNearTheTown() =
        runTest {
            search.fixture = "lugano"
            val c = controller()
            c.onQueryChange("geo:0,0?q=2X32%2BXJ+Lugano", area)
            advanceUntilIdle()
            assertEquals(listOf("Lugano"), search.photonQueries)
            assertEquals(emptyList(), search.pinakesQueries)
            assertInLugano(
                c.state.value.results
                    .single(),
            )
        }

    @Test
    fun anUnfinishedPlusCodeBeforeALabelInTheBarIsHeldUntilSearch() =
        runTest {
            for (typed in listOf("9G8F+6(H", "9G8F+ (Home)", "Zürich 9G8F+6(Ho")) {
                search.photonQueries.clear()
                search.pinakesQueries.clear()
                val c = controller()
                c.startEditing()
                c.onQueryChange(typed, area)
                advanceUntilIdle()
                assertEquals(emptyList<String>(), search.photonQueries, typed)
                assertEquals(emptyList<Pair<String, String?>>(), search.pinakesQueries, typed)
                assertEquals(pressSearchFor(typed), statusLine(c.state.value), typed)
                c.submit(area)
                runCurrent()
                assertEquals(listOf(typed), search.photonQueries, typed)
            }
            search.photonQueries.clear()
            val c = controller()
            c.startEditing()
            c.onQueryChange("9G8F+6X (Home) x", area)
            advanceUntilIdle()
            assertEquals(listOf("9G8F+6X (Home) x"), search.photonQueries)
        }

    @Test
    fun aFullPlusCodeWithItsTownIsItsOwnPointAndNothingIsAskedAlsoInAGeoLink() =
        runTest {
            val full = (parseGeoInput("8FVC9G8F+6X") as GeoInput.Point).point
            // Its "+" escaped or typed, with or without a comma: as in the bar, the town is not needed
            // and not sent.
            val links =
                listOf(
                    "geo:0,0?q=8FVC9G8F%2B6X+Z%C3%BCrich",
                    "geo:0,0?q=8FVC9G8F+6X+Zürich",
                    "geo:0,0?q=8fvc9g8f+6x,+Zürich",
                    "geo:0,0?q=8FVC9G8F%2B6X%2C%20Zürich",
                    // Paused at the comma in the bar too.
                    "8FVC9G8F+6X, Zürich",
                )
            for (typed in links) {
                val c = controller()
                val first = if (typed.startsWith("geo:")) "geo:0,0?q=".length + 1 else 1
                for (i in first..typed.length) {
                    c.onQueryChange(typed.take(i), area)
                    advanceTimeBy(1_000)
                }
                advanceUntilIdle()
                c.submit(area)
                advanceUntilIdle()
                assertEquals(emptyList<String>(), search.photonQueries, typed)
                assertEquals(emptyList<Pair<String, String?>>(), search.pinakesQueries, typed)
                assertEquals(emptyList<String>(), offlineQueries, typed)
                assertEquals(SearchMode.Selected, c.state.value.mode, typed)
                assertEquals(full, assertNotNull(c.state.value.selected).place.point, typed)
            }
        }

    @Test
    fun aPlusCodesTownIsAskedOnceThreeOfItsLettersAreTyped() =
        runTest {
            search.fixture = "lugano"
            val c = controller()
            c.type("2X32+XJ Lu")
            advanceUntilIdle()
            // Not the code with a letter or two after it as text, nor the town's first letters.
            assertEquals(emptyList<String>(), search.photonQueries)
            assertEquals(emptyList(), search.pinakesQueries)
            assertEquals(emptyList(), c.state.value.results)
        }

    @Test
    fun withoutPhotonAPlusCodesTownIsFoundInTheOfflineMaps() =
        runTest {
            search.photonDown = true
            offlinePlaces =
                listOf(
                    OfflinePlace("Lugano railway station", null, "railway", "station", null, GeoPoint(46.0055, 8.9468)),
                    OfflinePlace("Lugano", null, "place", "city", null, GeoPoint(46.0038, 8.9512)),
                )
            val c = controller()
            c.onQueryChange("2X32+XJ Lugano", area)
            advanceUntilIdle()
            assertEquals(listOf("Lugano"), offlineQueries)
            assertInLugano(
                c.state.value.results
                    .single(),
            )
            assertNull(statusLine(c.state.value))
        }

    @Test
    fun aPlusCodesTownLookedUpWithoutPhotonMarksSearchMissingInServiceHealth() =
        runTest {
            search.photonDown = true
            offlinePlaces = listOf(OfflinePlace("Lugano", null, "place", "city", null, GeoPoint(46.0038, 8.9512)))
            val c = controller()
            // Photon is the only server a plus code's town is asked of: ServiceHealth records search
            // as missing, as typed and on Search, also when the offline maps place the code.
            c.type("2X32+XJ Lugano")
            advanceUntilIdle()
            assertInLugano(
                c.state.value.results
                    .single(),
            )
            assertEquals(setOf(ServicePart.Search), health.missing.value)
            offlinePlaces = emptyList()
            c.onQueryChange("2X32+XJ Lugano, Switzerland", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(emptyList(), c.state.value.results)
            assertEquals(setOf(ServicePart.Search), health.missing.value)
            // Photon is back: the next lookup clears it.
            search.photonDown = false
            search.fixture = "lugano"
            c.submit(area)
            advanceUntilIdle()
            assertInLugano(assertNotNull(c.state.value.selected))
            assertEquals(emptySet(), health.missing.value)
            assertEquals(emptyList(), search.pinakesQueries)
        }

    @Test
    fun searchAsksPhotonAgainForAPlusCodesTownTheOfflineMapsPlaced() =
        runTest {
            search.photonDown = true
            offlinePlaces = listOf(OfflinePlace("Lugano", null, "place", "city", null, GeoPoint(46.0038, 8.9512)))
            val c = controller()
            c.type("2X32+XJ Lugano")
            advanceUntilIdle()
            assertInLugano(
                c.state.value.results
                    .single(),
            )
            assertEquals(listOf("Lugano"), search.photonQueries)
            assertEquals(setOf(ServicePart.Search), health.missing.value)
            // Photon still down: Search asks it again, and the offline maps' point opens.
            c.submit(area)
            advanceUntilIdle()
            assertEquals(listOf("Lugano", "Lugano"), search.photonQueries)
            assertInLugano(assertNotNull(c.state.value.selected))
            assertEquals(setOf(ServicePart.Search), health.missing.value)
            // The connection is back: Search retries Photon, as for any source whose last answer was
            // a failure, and opens the point it places.
            search.photonDown = false
            search.fixture = "lugano"
            c.submit(area)
            advanceUntilIdle()
            assertEquals(listOf("Lugano", "Lugano", "Lugano"), search.photonQueries)
            assertInLugano(assertNotNull(c.state.value.selected))
            assertEquals(emptySet(), health.missing.value)
            // Placed by Photon, the point is answered: Search again asks nothing.
            c.onQueryChange("2X32+XJ Lugano", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(listOf("Lugano", "Lugano", "Lugano"), search.photonQueries)
            assertEquals(emptyList(), search.pinakesQueries)
        }

    @Test
    fun searchAsksPhotonAgainForAPlusCodesTownInAGeoLinkTheOfflineMapsPlaced() =
        runTest {
            search.photonDown = true
            offlinePlaces = listOf(OfflinePlace("Lugano", null, "place", "city", null, GeoPoint(46.0038, 8.9512)))
            val c = controller()
            c.onQueryChange("geo:0,0?q=2X32%2BXJ+Lugano", area)
            advanceUntilIdle()
            assertInLugano(
                c.state.value.results
                    .single(),
            )
            search.photonDown = false
            search.fixture = "lugano"
            c.submit(area)
            advanceUntilIdle()
            assertEquals(listOf("Lugano", "Lugano"), search.photonQueries)
            assertInLugano(assertNotNull(c.state.value.selected))
            assertEquals(emptySet(), health.missing.value)
        }

    @Test
    fun whileItsTownIsTypedAPlusCodeShowsAPinOnlyForATownOfThatName() =
        runTest {
            search.fixture = "lugano"
            val c = controller()
            c.type("2X32+XJ Lug")
            advanceUntilIdle()
            // Photon's first answer for "Lug" may be Lugo or a shop next to the map: no pin, no line yet.
            assertEquals(listOf("Lug"), search.photonQueries)
            assertEquals(emptyList(), c.state.value.results)
            assertNull(statusLine(c.state.value))
            // Search takes the first town answered.
            c.submit(area)
            advanceUntilIdle()
            assertEquals(listOf("Lug", "Lug"), search.photonQueries)
            assertInLugano(assertNotNull(c.state.value.selected))
        }

    @Test
    fun aSearchPressedWhileTheTownIsLookedUpAsTypedAsksForAnyTown() =
        runTest {
            search.fixture = "lugano"
            val c = controller()
            c.onQueryChange("2X32+XJ Lug", area)
            advanceTimeBy(350)
            runCurrent()
            assertEquals(listOf("Lug"), search.photonQueries)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(listOf("Lug", "Lug"), search.photonQueries)
            assertInLugano(assertNotNull(c.state.value.selected))
        }

    @Test
    fun aPlusCodeWhoseTownIsNotFoundSaysWhyOnSearch() =
        runTest {
            search.photonEmpty = true
            val c = controller()
            c.onQueryChange("2X32+XJ Atlantis", area)
            advanceUntilIdle()
            // As typed it is held: no line until Search.
            assertEquals(emptyList(), c.state.value.results)
            assertNull(statusLine(c.state.value))
            c.submit(area)
            advanceUntilIdle()
            assertEquals(emptyList(), c.state.value.results)
            assertEquals("No town “Atlantis” found to place the plus code 2X32+XJ.", statusLine(c.state.value))
            c.onQueryChange("geo:0,0?q=2X32%2BXJ+Atlantis", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals("No town “Atlantis” found to place the plus code 2X32+XJ.", statusLine(c.state.value))
            search.photonDown = true
            c.onQueryChange("2X32+XJ Lugano", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(emptyList(), c.state.value.results)
            assertEquals(
                "The town “Lugano” cannot be looked up: search is not answering. Search 2X32+XJ alone to place it near the map's centre.",
                statusLine(c.state.value),
            )
            offlinePlaces = emptyList()
            c.onQueryChange("2X32+XJ Lugano, Switzerland", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(
                "“Lugano, Switzerland” is not in your offline maps, and search is not answering. Search 2X32+XJ alone to place it near the map's centre.",
                statusLine(c.state.value),
            )
            // While the town is looked up the line says nothing yet.
            search.photonDown = false
            c.onQueryChange("2X32+XJ Atlantis", area)
            c.submit(area)
            advanceTimeBy(50)
            runCurrent()
            assertTrue(c.state.value.searching)
            assertNull(statusLine(c.state.value))
        }

    @Test
    fun aPlusCodesTownIsTheFirstPlaceAnswered() {
        val lugano = Fixtures.photon("lugano")
        val city = GeoPoint(46.0038007, 8.9512275)
        assertEquals(city, townPoint(lugano, emptyList()))
        // "Lugano Bar" in Zürich, listed first near the map, is no town; Photon's first answer is taken
        // when none is one.
        val bar = lugano.single { it.name == "Lugano Bar" }
        assertEquals(city, townPoint(listOf(bar) + lugano, emptyList()))
        assertEquals(bar.point, townPoint(listOf(bar), emptyList()))
        // Without Photon's answers, the offline maps' the same way.
        val offlineBar = OfflinePlace("Lugano Bar", null, "amenity", "bar", null, bar.point)
        val offlineCity = OfflinePlace("Lugano", null, "place", "city", null, city)
        assertEquals(city, townPoint(emptyList(), listOf(offlineBar, offlineCity)))
        assertEquals(bar.point, townPoint(emptyList(), listOf(offlineBar)))
        assertEquals(bar.point, townPoint(listOf(bar), listOf(offlineCity)))
        assertNull(townPoint(emptyList(), emptyList()))
        // A town named as typed: only answers of that name, accents and case aside.
        assertEquals(city, townPoint(listOf(bar) + lugano, emptyList(), named = "lugano"))
        assertNull(townPoint(lugano, emptyList(), named = "Lug"))
        assertEquals(city, townPoint(emptyList(), listOf(offlineBar, offlineCity), named = "LUGANO"))
        val zuerich = Fixtures.photon("zuerich")
        assertEquals(zuerich.first().point, townPoint(zuerich, emptyList(), named = "Zurich"))
    }

    @Test
    fun aTagSearchAsksPinakesAloneLeavesALoneEventInTheListAndReturnsToItOnClose() =
        runTest {
            val c = controller(viewer = "pk:viewer")
            val event = Fixtures.pinakes("events-zurich").first()
            search.pinakesCards = listOf(event)
            c.type("#meetup")
            advanceUntilIdle()
            assertEquals(emptyList<String>(), search.photonQueries, "Photon has no Pubky tags")
            assertEquals(emptyList<String>(), offlineQueries)
            assertEquals(listOf<Pair<String, String?>>("#meetup" to "pk:viewer"), search.pinakesQueries)
            assertEquals(SourceState.Idle, c.state.value.photon)
            assertEquals(SourceState.Answered, c.state.value.pinakes)

            c.submit(area)
            advanceUntilIdle()
            assertEquals(SearchMode.Results, c.state.value.mode, "a lone event stays listed")
            assertNull(c.state.value.selected)

            c.select(
                c.state.value.listed
                    .single(),
            )
            assertEquals(SearchMode.Selected, c.state.value.mode)
            c.closeCard()
            assertEquals(SearchMode.Results, c.state.value.mode, "closing an event returns to its row")

            search.pinakesDown = true
            c.onQueryChange("#coffee", area)
            advanceUntilIdle()
            assertTrue(c.state.value.linesOffline)
            assertEquals(emptySet(), health.missing.value, "Pinakes-only searches say it in the list")
        }

    @Test
    fun aTagSearchWithOnePlaceOpensOnSubmitAndSearchThisAreaReasksIt() =
        runTest {
            val c = controller()
            val schober = Fixtures.pinakes("conditorei-schober").single()
            val henrici = Fixtures.pinakes("cafes").single { it.name == "Henrici" }
            search.pinakesCards = listOf(schober, henrici)
            c.onQueryChange("#coffee", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(SearchMode.Results, c.state.value.mode)
            c.mapMovedByUser()
            assertTrue(c.state.value.canSearchThisArea)
            search.pinakesQueries.clear()
            c.searchThisArea(area)
            advanceUntilIdle()
            assertEquals(emptyList<String>(), search.photonQueries)
            assertEquals(listOf<Pair<String, String?>>("#coffee" to null), search.pinakesQueries)

            search.pinakesCards = listOf(schober)
            c.onQueryChange("#cake", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(SearchMode.Selected, c.state.value.mode, "a lone place opens on Search")
            assertEquals(
                "Conditorei schober",
                c.state.value.selected
                    ?.place
                    ?.title,
            )
        }

    @Test
    fun tagFilterChipsSurfaceFacetsReaskPinakesWithoutRefittingAndResetOnNewQuery() =
        runTest {
            val schober = Fixtures.pinakes("conditorei-schober").single()
            val henrici = Fixtures.pinakes("cafes").single { it.name == "Henrici" }
            search.fixture = "cafe-oldtown"
            search.viewFixture = "cafe-oldtown-view"
            search.pinakesCards = listOf(schober, henrici)
            search.pinakesFacets =
                listOf(
                    PinakesTagFacet("coffee", 2),
                    PinakesTagFacet("brunch", 1),
                    PinakesTagFacet("cake", 1),
                    PinakesTagFacet("zurich", 1),
                    PinakesTagFacet("wifi", 1),
                    PinakesTagFacet("quiet", 1),
                )
            search.pinakesViewFacets = listOf(PinakesTagFacet("coffee", 2), PinakesTagFacet("brunch", 1))
            val c = controller()
            c.startEditing()
            c.onQueryChange("cafes", Fixtures.oldTownArea)
            c.submit(Fixtures.oldTownArea)
            advanceUntilIdle()

            // Category defaults to ThisArea, so offeredTags uses the view's facets.
            assertEquals(listOf("coffee", "brunch"), c.state.value.offeredTags)
            // Unpicking ThisArea merges near + view facets, capped at MAX_TAG_CHIPS (5).
            c.setScope(SearchScope.AreaFirst)
            assertEquals(listOf("coffee", "brunch", "cake", "quiet", "wifi"), c.state.value.offeredTags)

            // Mark fitted as MapRoute does when Results open, then pick #coffee.
            c.resultsFitted("cafes")
            assertNull(c.state.value.resultsToFit)
            search.photonQueries.clear()
            search.pinakesFilters.clear()
            search.pinakesResponder = { _, _, filters ->
                if ("coffee" in filters.tags) {
                    PinakesAnswer(
                        items = listOf(schober, henrici),
                        tagFacets = listOf(PinakesTagFacet("coffee", 2), PinakesTagFacet("brunch", 1)),
                    )
                } else {
                    PinakesAnswer(items = listOf(schober, henrici), tagFacets = search.pinakesFacets)
                }
            }
            c.toggleTagFilter("coffee")
            advanceUntilIdle()

            assertEquals(emptyList<String>(), search.photonQueries, "filtering by a Pubky tag asks Pinakes alone")
            assertEquals(SearchFilters(tags = listOf("coffee")), search.pinakesFilters.last())
            assertNull(c.state.value.categoryOnMap, "unmarked tile badges leave when filtered")
            assertNull(c.state.value.resultsToFit, "tapping a chip does not re-fit the map")
            // "coffee" is selected first, "brunch" (1 < 2) stays offered, "coffee" isn't duplicated.
            assertEquals(listOf("coffee", "brunch"), c.state.value.offeredTags)
            assertEquals(
                listOf("Conditorei schober", "Henrici"),
                c.state.value.listed
                    .map { it.place.title },
            )

            // Search this area keeps the picked tag chip; unpicking restores Photon + Pinakes.
            c.mapMovedByUser()
            search.pinakesFilters.clear()
            c.searchThisArea(Fixtures.oldTownArea)
            advanceUntilIdle()
            assertEquals(SearchFilters(tags = listOf("coffee")), search.pinakesFilters.last())
            assertEquals(SearchFilters(tags = listOf("coffee")), c.state.value.filters)

            c.toggleTagFilter("coffee")
            advanceUntilIdle()
            assertTrue(search.photonQueries.isNotEmpty(), "unpicking the tag chip restores Photon")
            assertEquals(SearchFilters(), c.state.value.filters)

            // Typing a new query resets active filter chips.
            c.toggleTagFilter("coffee")
            advanceUntilIdle()
            assertTrue(c.state.value.filters.active)
            c.onQueryChange("kunsthaus", Fixtures.oldTownArea)
            assertEquals(SearchFilters(), c.state.value.filters)
        }

    @Test
    fun typeFilterChipsOfferPlacesAndEventsWhenBothPresentAndStayAccessible() =
        runTest {
            val schober = Fixtures.pinakes("conditorei-schober").single()
            val cupping = Fixtures.pinakes("events-zurich").first()
            search.pinakesResponder = { _, _, filters ->
                val items =
                    when (filters.type) {
                        SearchTypeFilter.Places -> listOf(schober)
                        SearchTypeFilter.Events -> listOf(cupping)
                        null -> listOf(schober, cupping)
                    }
                PinakesAnswer(
                    items = items,
                    tagFacets = listOf(PinakesTagFacet("coffee", 2), PinakesTagFacet("cake", 1)),
                )
            }
            val c = controller()
            c.onQueryChange("#coffee", area)
            c.submit(area)
            advanceUntilIdle()

            assertTrue(c.state.value.offersTypeFilter)
            // "#coffee" is already typed, so it is not offered again as a tag chip.
            assertEquals(listOf("cake"), c.state.value.offeredTags)

            // Filter to Places: leaves only the 1 place, keeps both chips so the user can unpick or switch,
            // and Back from opening that single place returns to Results with the chips.
            c.setTypeFilter(SearchTypeFilter.Places)
            advanceUntilIdle()
            assertEquals(
                listOf("Conditorei schober"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertTrue(c.state.value.offersTypeFilter, "picked type stays visible to unpick")
            c.select(
                c.state.value.listed
                    .single(),
            )
            c.closeCard()
            assertEquals(SearchMode.Results, c.state.value.mode)

            // Switch to Events, then unpick back to all.
            c.setTypeFilter(SearchTypeFilter.Events)
            advanceUntilIdle()
            assertEquals(
                listOf(cupping.name),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(SearchFilters(type = SearchTypeFilter.Events), search.pinakesFilters.last())

            c.setTypeFilter(null)
            advanceUntilIdle()
            assertEquals(
                listOf("Conditorei schober", cupping.name),
                c.state.value.listed
                    .map { it.place.title },
            )
        }

    @Test
    fun pinakesOnlySingleItemDoesNotOfferUselessTagChipsAndTypedThreeTagSearchOffersNone() =
        runTest {
            val schober = Fixtures.pinakes("conditorei-schober").single()
            search.pinakesCards = listOf(schober)
            search.pinakesFacets = listOf(PinakesTagFacet("coffee", 1), PinakesTagFacet("cake", 1))
            val c = controller()
            c.onQueryChange("#coffee", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(emptyList(), c.state.value.offeredTags, "cake(1) cannot narrow 1 Pinakes-only item")
            assertFalse(c.state.value.offersTypeFilter, "only places present")

            // Already at MAX_TAG_FILTERS (3): no further unpicked tag chips offered.
            c.onQueryChange("#a #b #c", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(emptyList(), c.state.value.offeredTags)
        }

    @Test
    fun filteredCategorySearchListsBothInViewAndElsewhereAndScopesPinakesCountToThisArea() =
        runTest {
            val schober = Fixtures.pinakes("conditorei-schober").single()
            val outsideCafe =
                schober.copy(
                    uri = "https://www.openstreetmap.org/node/999",
                    name = "Outside Café",
                    point = GeoPoint(47.45, 8.65),
                    osm = OsmId(OsmType.Node, 999),
                    rank = 1,
                )
            search.fixture = "cafe-oldtown"
            search.viewFixture = "cafe-oldtown-view"
            search.pinakesResponder = { _, within, filters ->
                when {
                    "coffee" in filters.tags && within != null -> {
                        PinakesAnswer(
                            items = listOf(schober),
                            tagFacets = listOf(PinakesTagFacet("coffee", 1), PinakesTagFacet("cake", 1)),
                        )
                    }

                    "coffee" in filters.tags -> {
                        PinakesAnswer(
                            items = listOf(schober, outsideCafe),
                            tagFacets = listOf(PinakesTagFacet("coffee", 2), PinakesTagFacet("cake", 2)),
                        )
                    }

                    else -> {
                        PinakesAnswer(
                            items = listOf(schober, outsideCafe),
                            tagFacets = listOf(PinakesTagFacet("coffee", 2)),
                        )
                    }
                }
            }
            val c = controller()
            c.onQueryChange("cafes", Fixtures.oldTownArea)
            c.submit(Fixtures.oldTownArea)
            advanceUntilIdle()
            assertEquals(SearchScope.ThisArea, c.state.value.listedScope)

            // Filtering "cafes" by #coffee drops category default ThisArea: listedScope and listed
            // both keep AreaFirst (in-view + elsewhere) and do not re-select ThisArea.
            c.toggleTagFilter("coffee")
            advanceUntilIdle()
            assertEquals(SearchScope.AreaFirst, c.state.value.listedScope)
            assertEquals(
                listOf("Conditorei schober", "Outside Café"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(listOf("coffee"), c.state.value.offeredTags)

            // Switching to ThisArea scopes pinakesItemCount to the 1 in-view item, so cake(1) cannot narrow it.
            c.setScope(SearchScope.ThisArea)
            assertEquals(listOf("coffee"), c.state.value.offeredTags)

            // Toggling an already-typed tag is ignored and does not consume a tag slot.
            c.onQueryChange("#coffee", area)
            c.submit(area)
            advanceUntilIdle()
            c.toggleTagFilter("coffee")
            assertEquals(emptyList(), c.state.value.filters.tags)
        }

    @Test
    fun singleMergedPlaceOffersNoTagChipsAndCloseLeavesSearch() =
        runTest {
            search.fixture = "conditorei-schober"
            search.pinakesFacets = listOf(PinakesTagFacet("coffee", 1), PinakesTagFacet("cake", 1))
            val c = controller()
            c.onQueryChange("conditorei schober", area)
            c.submit(area)
            advanceUntilIdle()

            assertEquals(1, c.state.value.listed.size)
            assertEquals(SourceState.Answered, c.state.value.photon)
            assertEquals(SourceState.Answered, c.state.value.pinakes)
            assertEquals(emptyList(), c.state.value.offeredTags)
            assertFalse(c.state.value.offersChips)
            assertEquals(SearchMode.Selected, c.state.value.mode)

            c.closeCard()
            assertEquals(SearchMode.Idle, c.state.value.mode)
        }

    @Test
    fun emptyPhotonAndOfflineStillHideTagsCarriedByEveryListedRow() =
        runTest {
            val schober = Fixtures.pinakes("conditorei-schober").single()
            val henrici = Fixtures.pinakes("cafes").single { it.name == "Henrici" }
            search.photonEmpty = true
            search.pinakesCards = listOf(schober, henrici)
            search.pinakesFacets = listOf(PinakesTagFacet("coffee", 2), PinakesTagFacet("cake", 1))
            val c = controller()
            c.onQueryChange("schober", area)
            c.submit(area)
            advanceUntilIdle()

            assertEquals(SourceState.Answered, c.state.value.photon)
            assertEquals(2, c.state.value.listed.size)
            assertEquals(listOf("cake"), c.state.value.offeredTags)

            // Same when Photon is unreachable and offline maps answered empty.
            search.photonDown = true
            offlinePlaces = emptyList()
            c.onQueryChange("henrici", area)
            c.submit(area)
            advanceUntilIdle()

            assertEquals(SourceState.Answered, c.state.value.offlineMaps)
            assertEquals(listOf("cake"), c.state.value.offeredTags)
        }

    @Test
    fun editingBackReturnsToEmptyResultsOnlyWithScopeOrActiveFilter() =
        runTest {
            val schober = Fixtures.pinakes("conditorei-schober").single()
            val henrici = Fixtures.pinakes("cafes").single { it.name == "Henrici" }
            search.photonEmpty = true
            search.pinakesResponder = { _, _, filters ->
                if ("coffee" in filters.tags) {
                    PinakesAnswer(items = emptyList(), tagFacets = emptyList())
                } else {
                    PinakesAnswer(
                        items = listOf(schober, henrici),
                        tagFacets = listOf(PinakesTagFacet("coffee", 1)),
                    )
                }
            }
            val c = controller()
            c.onQueryChange("schober", area)
            c.submit(area)
            advanceUntilIdle()

            // Active filter narrowing to 0 rows stays reachable on Back from Editing.
            c.toggleTagFilter("coffee")
            advanceUntilIdle()
            assertEquals(emptyList(), c.state.value.listed)
            assertTrue(c.state.value.filters.active)
            c.startEditing()
            assertTrue(c.back())
            assertEquals(SearchMode.Results, c.state.value.mode)

            // With no results, no scope chip, and no active filter, Back leaves search.
            c.toggleTagFilter("coffee")
            advanceUntilIdle()
            search.pinakesResponder = { _, _, _ -> PinakesAnswer(items = emptyList(), tagFacets = emptyList()) }
            c.onQueryChange("nothing", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(emptyList(), c.state.value.listed)
            assertFalse(c.state.value.offersChips)
            c.startEditing()
            assertTrue(c.back())
            assertEquals(SearchMode.Idle, c.state.value.mode)
        }

    @Test
    fun hideOvertureRemovesPlaceFromResultsAndClosesSelection() =
        runTest {
            search.photonDown = true
            search.pinakesDown = true
            offlinePlaces =
                listOf(
                    OfflinePlace(
                        name = "Stale Bakery",
                        osm = null,
                        key = "overture",
                        value = "bakery",
                        category = "Bakery",
                        point = GeoPoint(47.37, 8.54),
                        overtureId = "ov-hide-1",
                        uri = "geo:47.37,8.54",
                    ),
                    OfflinePlace(
                        name = "Other Bakery",
                        osm = OsmId(OsmType.Node, 2),
                        key = "amenity",
                        value = "bakery",
                        category = "Bakery",
                        point = GeoPoint(47.371, 8.541),
                    ),
                )
            val c = controller()
            c.onQueryChange("bakery", area)
            c.submit(area)
            advanceUntilIdle()

            val overtureRow =
                c.state.value.listed
                    .single { it.place.overtureId == "ov-hide-1" }
            c.select(overtureRow)
            assertEquals(SearchMode.Selected, c.state.value.mode)

            c.hideOverture("ov-hide-1")
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertNull(c.state.value.selected)
            assertEquals(
                listOf("Other Bakery"),
                c.state.value.listed
                    .map { it.place.title },
            )

            // Toggling scope after hiding must not resurrect the hidden Overture place from answers.
            c.setScope(SearchScope.Everywhere)
            assertEquals(
                listOf("Other Bakery"),
                c.state.value.listed
                    .map { it.place.title },
            )

            // Undo restores the hidden Overture place to results.
            c.unhideOverture("ov-hide-1")
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertEquals(
                listOf("Other Bakery", "Stale Bakery"),
                c.state.value.listed
                    .map { it.place.title },
            )
        }

    @Test
    fun unhideOvertureAfterHidingLoneResultRestoresScopeEverywhere() =
        runTest {
            search.photonDown = true
            search.pinakesDown = true
            offlinePlaces =
                listOf(
                    OfflinePlace(
                        name = "Lone Overture Bakery",
                        osm = null,
                        key = "overture",
                        value = "bakery",
                        category = "Bakery",
                        point = GeoPoint(47.37, 8.54),
                        overtureId = "ov-lone-1",
                        uri = "http://www.lone-bakery.ch/a?id=3",
                    ),
                )
            val c = controller()
            c.onQueryChange("bakery", area)
            c.submit(area)
            advanceUntilIdle()

            c.setScope(SearchScope.Everywhere)
            val row =
                c.state.value.listed
                    .single()
            c.select(row)
            assertEquals(SearchMode.Selected, c.state.value.mode)

            c.hideOverture("ov-lone-1")
            assertEquals(SearchMode.Idle, c.state.value.mode)
            assertEquals(emptyList(), c.state.value.listed)

            c.unhideOverture("ov-lone-1")
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertEquals(SearchScope.Everywhere, c.state.value.scope)
            assertEquals(
                listOf("Lone Overture Bakery"),
                c.state.value.listed
                    .map { it.place.title },
            )
        }

    @Test
    fun unhideOvertureKeepsCurrentMapTooFarForMarksAfterZoomingAcrossThreshold() =
        runTest {
            search.photonDown = true
            search.pinakesDown = true
            offlinePlaces =
                listOf(
                    OfflinePlace(
                        name = "Lone Overture Bakery",
                        osm = null,
                        key = "overture",
                        value = "bakery",
                        category = "Bakery",
                        point = GeoPoint(47.37, 8.54),
                        overtureId = "ov-lone-zoom",
                        uri = "http://www.lone-bakery.ch/a?id=4",
                    ),
                )
            val c = controller()
            c.mapZoomed(11.0)
            assertTrue(c.state.value.mapTooFarForMarks)
            c.onQueryChange("bakery", area)
            c.submit(area)
            advanceUntilIdle()

            c.select(
                c.state.value.listed
                    .single(),
            )
            c.hideOverture("ov-lone-zoom")
            assertEquals(SearchMode.Idle, c.state.value.mode)

            // User zooms in across zoom 14 before tapping Undo: Undo must keep the live map zoom state.
            c.mapZoomed(15.0)
            assertFalse(c.state.value.mapTooFarForMarks)
            c.unhideOverture("ov-lone-zoom")
            assertFalse(c.state.value.mapTooFarForMarks)
        }

    @Test
    fun multilingualCategorySearchQueriesOverpassAndRanksLocalResultsBeforeFarNameMatches() =
        runTest {
            val berlin =
                SearchArea(
                    GeoPoint(52.5200, 13.4050),
                    zoom = 15.0,
                    halfDiagonalMeters = 1_200.0,
                    view = GeoBox(13.385, 52.510, 13.425, 52.530),
                )
            search.photonEmpty = true
            search.pinakesEmpty = true
            search.overpassResult =
                SourceAnswer.Answered(
                    listOf(
                        OfflinePlace(
                            name = "Bären-Apotheke",
                            osm = OsmId(OsmType.Node, 501),
                            key = "amenity",
                            value = "pharmacy",
                            category = "Pharmacy",
                            point = GeoPoint(52.5204, 13.4055),
                        ),
                    ),
                    "overpass",
                )
            val c =
                SearchController(
                    search,
                    recents,
                    this,
                    health = health,
                    languagesFor = { a -> CountryLanguages.languagesFor(a.centre, "en") },
                    io = UnconfinedTestDispatcher(testScheduler),
                )
            c.onQueryChange("apotheke", berlin)
            c.submit(berlin)
            advanceUntilIdle()

            assertEquals(listOf(listOf(OsmTag("amenity", "pharmacy"))), search.overpassQueries.map { it.tags })
            val state = c.state.value
            assertEquals(
                "amenity",
                state.categoryOnMap
                    ?.tags
                    ?.first()
                    ?.key,
            )
            assertEquals(
                "pharmacy",
                state.categoryOnMap
                    ?.tags
                    ?.first()
                    ?.value,
            )
            assertEquals(listOf("Bären-Apotheke"), state.listed.map { it.place.title })

            // Closing a single category result card returns to the list instead of leaving search.
            c.select(state.listed.single())
            c.closeCard()
            assertEquals(SearchMode.Results, c.state.value.mode)

            // Famous address does not trigger category Overpass query.
            search.overpassQueries.clear()
            c.startEditing()
            c.onQueryChange("Torstrasse 100", berlin)
            c.submit(berlin)
            advanceUntilIdle()
            assertEquals(emptyList(), search.overpassQueries)
            assertNull(c.state.value.categoryOnMap)
        }

    @Test
    fun offlineCategoryWordAlsoAsksTextSearchListsKindFirstAndSkipsTextSearchOnline() =
        runTest {
            val berlin =
                SearchArea(
                    GeoPoint(52.5200, 13.4050),
                    zoom = 15.0,
                    halfDiagonalMeters = 1_200.0,
                    view = GeoBox(13.385, 52.510, 13.425, 52.530),
                )
            val postOffice =
                OfflinePlace(
                    name = "Postfiliale Mitte",
                    osm = OsmId(OsmType.Node, 701),
                    key = "amenity",
                    value = "post_office",
                    category = "Post office",
                    point = GeoPoint(52.5210, 13.4060),
                )
            val closerHotelPost =
                OfflinePlace(
                    name = "Hotel Post",
                    osm = OsmId(OsmType.Node, 702),
                    key = "tourism",
                    value = "hotel",
                    category = "Hotel",
                    point = GeoPoint(52.5201, 13.4051),
                )
            val postStrasse =
                OfflinePlace(
                    name = "Poststraße",
                    osm = null,
                    key = "highway",
                    value = "residential",
                    category = "Street",
                    point = GeoPoint(52.5202, 13.4052),
                )

            // Offline: category + text search both run; kind comes first even when a name match is closer, one row per element.
            search.photonDown = true
            search.pinakesDown = true
            offlineCategoryPlaces = listOf(postOffice)
            offlinePlaces = listOf(postOffice, closerHotelPost, postStrasse)
            val c = controller()
            c.onQueryChange("post", berlin)
            c.submit(berlin)
            advanceUntilIdle()

            assertEquals(listOf("post"), offlineQueries)
            assertEquals(listOf(listOf(OsmTag("amenity", "post_office"))), offlineCategoryQueries)
            assertEquals(SourceState.Answered, c.state.value.offlineMaps)
            assertEquals(
                listOf("Postfiliale Mitte", "Hotel Post", "Poststraße"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(
                1,
                c.state.value.listed
                    .count { it.place.osm == postOffice.osm },
            )

            // Offline with no place of the kind: text-search name matches still show.
            offlineQueries.clear()
            offlineCategoryPlaces = emptyList()
            offlinePlaces = listOf(closerHotelPost, postStrasse)
            c.onQueryChange("post", berlin)
            c.submit(berlin)
            advanceUntilIdle()

            assertEquals(listOf("post"), offlineQueries)
            assertEquals(
                listOf("Hotel Post", "Poststraße"),
                c.state.value.listed
                    .map { it.place.title },
            )

            // Online (Photon answers): text search of the offline maps is not asked.
            offlineQueries.clear()
            search.photonDown = false
            search.pinakesDown = false
            offlineCategoryPlaces = listOf(postOffice)
            c.onQueryChange("post", berlin)
            c.submit(berlin)
            advanceUntilIdle()

            assertEquals(emptyList(), offlineQueries)
        }

    @Test
    fun chargerSearchMergesKeptDetailsAndFiltersClientSideByPlugAndMinKw() =
        runTest {
            val fastOsm = OsmId(OsmType.Node, 901)
            val slowOsm = OsmId(OsmType.Node, 902)
            val unknownOsm = OsmId(OsmType.Node, 903)
            val view = GeoBox(west = 8.53, south = 47.365, east = 8.55, north = 47.38)
            val zurich = SearchArea(GeoPoint(47.372, 8.54), zoom = 14.0, halfDiagonalMeters = 1_500.0, view = view)
            var overpassAsks = 0
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(
                        listOf(photonPlace(unknownOsm.id, "Town Charger", 47.3725, 8.541, rank = 0, value = "charging_station")),
                        "https://photon.example",
                    )

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(), "https://pinakes.example")

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> {
                        overpassAsks++
                        return SourceAnswer.Answered(
                            listOf(
                                OfflinePlace(
                                    name = "Fastned Zürich",
                                    osm = fastOsm,
                                    key = "amenity",
                                    value = "charging_station",
                                    category = "Charging station",
                                    point = GeoPoint(47.371, 8.54),
                                    facts =
                                        mapOf(
                                            "amenity" to "charging_station",
                                            "operator" to "Fastned",
                                            "socket:type2_combo" to "2",
                                            "socket:type2_combo:output" to "300 kW",
                                            "fee" to "yes",
                                        ),
                                ),
                                OfflinePlace(
                                    name = "ewz Slow",
                                    osm = slowOsm,
                                    key = "amenity",
                                    value = "charging_station",
                                    category = "Charging station",
                                    point = GeoPoint(47.373, 8.542),
                                ),
                            ),
                            "https://ovp.example",
                        )
                    }
                }
            val kept =
                KeptPlaceDetails { osm ->
                    if (osm == slowOsm) {
                        KeptDetails(
                            mapOf(
                                "amenity" to "charging_station",
                                "socket:type2" to "2",
                                "socket:type2:output" to "22 kW",
                                "fee" to "no",
                                "payment:rfid" to "yes",
                            ),
                            fetchedAt = 1_000L,
                        )
                    } else {
                        null
                    }
                }
            val controller =
                SearchController(
                    search = search,
                    recents = recents,
                    scope = this,
                    hours = kept.openingHours(UnconfinedTestDispatcher(testScheduler)),
                    io = UnconfinedTestDispatcher(testScheduler),
                )
            controller.startEditing()
            controller.onQueryChange("charging", zurich)
            controller.submit(zurich)
            advanceUntilIdle()

            assertEquals(1, overpassAsks)
            assertTrue(controller.state.value.offersChargerFilter)
            assertNotNull(controller.state.value.categoryOnMap)
            assertEquals(
                listOf("Town Charger", "Fastned Zürich", "ewz Slow"),
                controller.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(
                "2× Type 2 22 kW",
                controller.state.value.listed
                    .single { it.place.osm == slowOsm }
                    .osmDetails
                    ?.sockets
                    ?.single()
                    ?.displayText(),
            )

            // Filtering by CCS + 150+ kW keeps only Fastned without re-asking Overpass.
            controller.setChargerPlug("type2_combo")
            controller.setMinPowerKw(150)
            assertEquals(1, overpassAsks)
            assertNull(controller.state.value.categoryOnMap)
            assertTrue(controller.state.value.offersChargerFilter)
            assertEquals(
                listOf("Fastned Zürich"),
                controller.state.value.listed
                    .map { it.place.title },
            )

            // Filtering to 300+ kW on Type 2 leaves none, keeping chips visible so the user can clear.
            controller.setChargerPlug("type2")
            controller.setMinPowerKw(300)
            assertTrue(
                controller.state.value.listed
                    .isEmpty(),
            )
            assertTrue(controller.state.value.offersChargerFilter)

            // Clearing restores all three stations.
            controller.setChargerPlug(null)
            controller.setMinPowerKw(null)
            assertEquals(3, controller.state.value.listed.size)
            assertNotNull(controller.state.value.categoryOnMap)
        }

    @Test
    fun chargerFilterFallsBackOutsideViewDespiteMarkedTileBadgesAndHidesChipsForBarePhotonSearch() =
        runTest {
            val view = GeoBox(west = 8.53, south = 47.365, east = 8.55, north = 47.38)
            val area = SearchArea(GeoPoint(47.372, 8.54), zoom = 14.0, halfDiagonalMeters = 1_500.0, view = view)
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ): SourceAnswer<List<PhotonPlace>> =
                        if (query == "Fastned") {
                            SourceAnswer.Answered(
                                listOf(photonPlace(990L, "Fastned Station", 47.372, 8.54, rank = 0, value = "charging_station")),
                                "https://photon.example",
                            )
                        } else {
                            SourceAnswer.Answered(emptyList(), "https://photon.example")
                        }

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(), "https://pinakes.example")

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ) = SourceAnswer.Answered(
                        listOf(
                            OfflinePlace(
                                name = "Farther Fastned",
                                osm = OsmId(OsmType.Node, 991),
                                key = "amenity",
                                value = "charging_station",
                                category = "Charging station",
                                point = GeoPoint(47.39, 8.54),
                                facts =
                                    mapOf(
                                        "amenity" to "charging_station",
                                        "socket:type2_combo" to "2",
                                        "socket:type2_combo:output" to "300 kW",
                                    ),
                            ),
                        ),
                        "https://ovp.example",
                    )
                }
            val controller = SearchController(search, recents, this, io = UnconfinedTestDispatcher(testScheduler))

            // Bare Photon name search without socket facts should not expose unusable charger filter chips.
            controller.startEditing()
            controller.onQueryChange("Fastned", area)
            controller.submit(area)
            advanceUntilIdle()
            assertFalse(controller.state.value.offersChargerFilter)

            // Category search with view-marked tile badge inside view still falls back to outside-view Fastned when filtered.
            controller.onQueryChange("charging", area)
            controller.submit(area)
            advanceUntilIdle()
            controller.mapMarked(
                "charging",
                listOf(
                    SearchResult(
                        PlaceRef(
                            uri = "https://www.openstreetmap.org/node/992",
                            name = "Slow Tile Charger",
                            point = GeoPoint(47.3721, 8.5401),
                            osm = OsmId(OsmType.Node, 992),
                            source = PlaceSource.Map,
                            category = "Charging station",
                        ),
                        kind = placeKindOf("amenity", "charging_station", photonType = null),
                    ),
                ),
            )
            assertEquals(SearchScope.ThisArea, controller.state.value.listedScope)

            controller.setChargerPlug("type2_combo")
            controller.setMinPowerKw(150)
            assertEquals(SearchScope.AreaFirst, controller.state.value.listedScope)
            assertEquals(
                listOf("Farther Fastned"),
                controller.state.value.listed
                    .map { it.place.title },
            )
        }

    @Test
    fun chargerFilterCountsAndRevealsOnlyUnknownStationsAfterMatches() =
        runTest {
            val view = GeoBox(west = 8.53, south = 47.365, east = 8.55, north = 47.38)
            val area = SearchArea(GeoPoint(47.372, 8.54), zoom = 14.0, halfDiagonalMeters = 1_500.0, view = view)
            val places =
                listOf(
                    OfflinePlace(
                        name = "CCS Fast",
                        osm = OsmId(OsmType.Node, 1001),
                        key = "amenity",
                        value = "charging_station",
                        category = "Charging station",
                        point = GeoPoint(47.372, 8.540),
                        facts =
                            mapOf(
                                "amenity" to "charging_station",
                                "socket:type2_combo" to "2",
                                "socket:type2_combo:output" to "150 kW",
                            ),
                    ),
                    OfflinePlace(
                        name = "Known Type2 Only",
                        osm = OsmId(OsmType.Node, 1002),
                        key = "amenity",
                        value = "charging_station",
                        category = "Charging station",
                        point = GeoPoint(47.3721, 8.5401),
                        facts =
                            mapOf(
                                "amenity" to "charging_station",
                                "socket:type2" to "2",
                                "socket:type2:output" to "22 kW",
                            ),
                    ),
                    OfflinePlace(
                        name = "Unknown A",
                        osm = OsmId(OsmType.Node, 1003),
                        key = "amenity",
                        value = "charging_station",
                        category = "Charging station",
                        point = GeoPoint(47.3722, 8.5402),
                        facts = mapOf("amenity" to "charging_station"),
                    ),
                    OfflinePlace(
                        name = "Unknown B",
                        osm = OsmId(OsmType.Node, 1004),
                        key = "amenity",
                        value = "charging_station",
                        category = "Charging station",
                        point = GeoPoint(47.3723, 8.5403),
                        facts = mapOf("amenity" to "charging_station"),
                    ),
                    OfflinePlace(
                        name = "Unknown C",
                        osm = OsmId(OsmType.Node, 1005),
                        key = "amenity",
                        value = "charging_station",
                        category = "Charging station",
                        point = GeoPoint(47.3724, 8.5404),
                        facts = mapOf("amenity" to "charging_station"),
                    ),
                )
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "https://photon.example")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Unreachable

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ) = SourceAnswer.Answered(places, "https://ovp.example")
                }
            val controller = SearchController(search, recents, this, io = UnconfinedTestDispatcher(testScheduler))
            controller.startEditing()
            controller.onQueryChange("charging", area)
            controller.submit(area)
            advanceUntilIdle()

            // 1 matching (CCS Fast), 1 known non-matching (Type2 Only), 3 unknown.
            controller.setChargerPlug("type2_combo")
            assertEquals(
                listOf("CCS Fast"),
                controller.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(3, controller.state.value.unknownChargerCount)
            assertFalse(controller.state.value.showUnknownChargers)

            // Tapping the line reveals the 3 unknown after the match and hides the count.
            controller.showUnknownChargers()
            assertEquals(
                listOf("CCS Fast", "Unknown A", "Unknown B", "Unknown C"),
                controller.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(0, controller.state.value.unknownChargerCount)

            // Raising min kW to 300 gives 0 matches and resets to hiding the 3 unknown.
            controller.setMinPowerKw(300)
            assertEquals(
                emptyList<String>(),
                controller.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(3, controller.state.value.unknownChargerCount)
            assertFalse(controller.state.value.showUnknownChargers)
        }

    @Test
    fun vehiclePlugPreselectsChargerFilterAndVehicleFuelBoostsMatchingStations() =
        runTest {
            val area =
                SearchArea(
                    GeoPoint(47.372, 8.54),
                    zoom = 14.0,
                    halfDiagonalMeters = 5_000.0,
                    view = GeoBox(47.36, 8.53, 47.38, 8.55),
                )
            val places =
                listOf(
                    OfflinePlace(
                        name = "CCS Bay",
                        osm = OsmId(OsmType.Node, 2001),
                        key = "amenity",
                        value = "charging_station",
                        category = "Charging station",
                        point = GeoPoint(47.3725, 8.5400),
                        facts = mapOf("amenity" to "charging_station", "socket:type2_combo" to "2"),
                    ),
                    OfflinePlace(
                        name = "Type2 Only Bay",
                        osm = OsmId(OsmType.Node, 2002),
                        key = "amenity",
                        value = "charging_station",
                        category = "Charging station",
                        point = GeoPoint(47.3720, 8.5400),
                        facts = mapOf("amenity" to "charging_station", "socket:type2" to "2"),
                    ),
                    OfflinePlace(
                        name = "Petrol Pump",
                        osm = OsmId(OsmType.Node, 2003),
                        key = "amenity",
                        value = "fuel",
                        category = "Fuel station",
                        point = GeoPoint(47.3720, 8.5400),
                        facts = mapOf("amenity" to "fuel", "fuel:octane_95" to "yes"),
                    ),
                    OfflinePlace(
                        name = "Diesel Pump",
                        osm = OsmId(OsmType.Node, 2004),
                        key = "amenity",
                        value = "fuel",
                        category = "Fuel station",
                        point = GeoPoint(47.37205, 8.5400),
                        facts = mapOf("amenity" to "fuel", "fuel:diesel" to "yes"),
                    ),
                )
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "https://photon.example")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Unreachable

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ) = SourceAnswer.Answered(
                        places.filter { p -> category.tags.any { it.key == p.key && it.value == p.value } },
                        "https://ovp.example",
                    )
                }
            var defaultPlug: String? = "type2_combo"
            var preferredFuel: String? = "fuel:diesel"
            val controller =
                SearchController(
                    search,
                    recents,
                    this,
                    defaultChargerPlug = { defaultPlug },
                    preferredFuel = { preferredFuel },
                    io = UnconfinedTestDispatcher(testScheduler),
                )

            // EV charging search pre-selects My vehicle's EV plug and filters to matching stations.
            controller.startEditing()
            controller.onQueryChange("charging", area)
            controller.submit(area)
            advanceUntilIdle()
            assertEquals("type2_combo", controller.state.value.filters.chargerPlug)
            assertEquals(
                listOf("CCS Bay"),
                controller.state.value.listed
                    .map { it.place.title },
            )

            // Clearing the plug chip keeps it cleared across re-searches on the same query.
            controller.setChargerPlug(null)
            assertNull(controller.state.value.filters.chargerPlug)
            assertEquals(
                listOf("Type2 Only Bay", "CCS Bay"),
                controller.state.value.listed
                    .map { it.place.title },
            )
            controller.searchThisArea(area)
            advanceUntilIdle()
            assertNull(controller.state.value.filters.chargerPlug)

            // Picking a recent text search starts a fresh query lifecycle and re-applies defaultChargerPlug.
            controller.selectRecent(RecentSearch("charging"), area)
            advanceUntilIdle()
            assertEquals("type2_combo", controller.state.value.filters.chargerPlug)

            // Toggling a Pinakes type filter over an open charging search keeps the auto-selected chargerPlug.
            controller.setTypeFilter(SearchTypeFilter.Places)
            advanceUntilIdle()
            assertEquals("type2_combo", controller.state.value.filters.chargerPlug)

            // Fuel search boosts stations selling My vehicle's preferred fuel while keeping others visible,
            // and drops any auto-applied charger plug filter when leaving charging searches.
            defaultPlug = null
            controller.onQueryChange("fuel", area)
            controller.submit(area)
            advanceUntilIdle()
            assertNull(controller.state.value.filters.chargerPlug)
            assertEquals(
                listOf("Diesel Pump", "Petrol Pump"),
                controller.state.value.listed
                    .map { it.place.title },
            )

            // Without fuel preference, the slightly closer Petrol Pump ranks first.
            preferredFuel = null
            controller.onQueryChange("fuel", area)
            controller.submit(area)
            advanceUntilIdle()
            assertEquals(
                listOf("Petrol Pump", "Diesel Pump"),
                controller.state.value.listed
                    .map { it.place.title },
            )
        }

    @Test
    fun onVehicleChangedReranksOpenFuelSearchAndDropsPriceWhenNewFuelMissing() =
        runTest {
            val recents = InMemoryRecentSearchStore()
            val area =
                SearchArea(GeoPoint(48.8566, 2.3522), zoom = 14.0, halfDiagonalMeters = 2_000.0, view = GeoBox(2.32, 48.84, 2.39, 48.88))
            val frMeta =
                to.pubky.maps.fuel.FuelCountryMeta(
                    country = "fr",
                    sourceName = "Prix des carburants",
                    sourceUrl = "https://www.prix-carburants.gouv.fr/",
                    rhythmHours = 24,
                    priceRhythmHours = 168,
                    fetchedAt = 1_800_000_000L,
                    file = "fr.json.gz",
                )
            val totalStation =
                to.pubky.maps.fuel.FuelStation(
                    id = "tot-1",
                    country = "fr",
                    lat = 48.8566,
                    lon = 2.3522,
                    brand = "Total",
                    prices =
                        listOf(
                            to.pubky.maps.fuel
                                .FuelPriceEntry(to.pubky.maps.fuel.FuelGrade.Diesel, 1.679),
                            to.pubky.maps.fuel
                                .FuelPriceEntry(to.pubky.maps.fuel.FuelGrade.Petrol95, 1.829),
                        ),
                )
            val totalPlace =
                OfflinePlace(
                    name = "Total",
                    osm = OsmId(OsmType.Node, 3001),
                    key = "amenity",
                    value = "fuel",
                    category = "Petrol station",
                    point = GeoPoint(48.8566, 2.3522),
                    facts = mapOf("amenity" to "fuel", "fuel:diesel" to "yes", "fuel:octane_95" to "yes"),
                )
            var overpassCalls = 0
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "https://photon.example")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(emptyList()), "https://pinakes.example")

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> {
                        overpassCalls++
                        return SourceAnswer.Answered(listOf(totalPlace), "https://ovp.example")
                    }
                }
            val fuelLookup =
                object : to.pubky.maps.fuel.FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea) = listOf("fr")

                    override suspend fun countriesForPoints(points: List<GeoPoint>) = listOf("fr")

                    override suspend fun loadCountries(countries: List<String>) =
                        to.pubky.maps.fuel.FuelCountriesAnswer(
                            mapOf(
                                "fr" to
                                    to.pubky.maps.fuel
                                        .LoadedFuelCountry(frMeta, listOf(totalStation)),
                            ),
                        )

                    override suspend fun lookupForPlace(place: PlaceRef): to.pubky.maps.fuel.FuelStationPrices? = null
                }
            var preferredFuel: String? = "fuel:diesel"
            val controller =
                SearchController(
                    search = search,
                    recents = recents,
                    scope = this,
                    preferredFuel = { preferredFuel },
                    fuelPrices = fuelLookup,
                    io = UnconfinedTestDispatcher(testScheduler),
                )
            controller.searchKind(SearchGridKind("Petrol stations"), area)
            advanceUntilIdle()
            assertEquals(1, overpassCalls)
            assertEquals(to.pubky.maps.fuel.FuelGrade.Diesel, controller.state.value.activeFuelGrade)

            // Select the station so mode becomes Selected, then switch vehicle fuel to Petrol 95.
            controller.select(
                controller.state.value.listed
                    .single(),
            )
            preferredFuel = "fuel:octane_95"
            controller.onVehicleChanged()
            assertEquals(SearchMode.Selected, controller.state.value.mode)
            assertEquals(to.pubky.maps.fuel.FuelGrade.Petrol95, controller.state.value.activeFuelGrade)
            assertEquals(1, overpassCalls)

            // Switch to Hydrogen (absent from the feed): activeFuelGrade clears rather than falling back to Diesel.
            preferredFuel = "fuel:hydrogen"
            controller.onVehicleChanged()
            assertNull(controller.state.value.activeFuelGrade)
            assertEquals(1, overpassCalls)
        }

    @Test
    fun offlineLpgSearchWithoutFuelLpgDetailsExplainsGapInsteadOfClaimingZeroMatches() =
        runTest {
            val search =
                FakeSearch().apply {
                    photonDown = true
                    pinakesDown = true
                    overpassResult = SourceAnswer.Unreachable
                }
            val ulmArea = SearchArea(GeoPoint(48.401, 9.987), zoom = 14.0, halfDiagonalMeters = 1_500.0)
            val offlineWithoutLpg =
                object : OfflinePlaceSearch {
                    override suspend fun search(
                        query: String,
                        area: SearchArea,
                    ): List<OfflinePlace> = emptyList()

                    override suspend fun searchCategory(
                        tags: List<OsmTag>,
                        area: SearchArea,
                        requiredFacts: Map<String, Set<String>>,
                    ): List<OfflinePlace> = emptyList()

                    override suspend fun hasFactKeys(
                        keys: Set<String>,
                        area: SearchArea,
                    ): Boolean = false
                }
            val controller =
                SearchController(
                    search,
                    recents,
                    this,
                    offline = offlineWithoutLpg,
                    io = UnconfinedTestDispatcher(testScheduler),
                )
            controller.startEditing()
            controller.onQueryChange("LPG", ulmArea)
            controller.submit(ulmArea)
            advanceUntilIdle()

            assertTrue(controller.state.value.offline)
            assertTrue(controller.state.value.offlineMissingFactKeys)
            assertEquals("Your offline maps don't say who sells LPG", statusLine(controller.state.value))
        }

    /** Offline maps with the overnight [sites], whose details hold only [keptKeys]. */
    private fun offlineOvernight(
        sites: List<OfflinePlace>,
        keptKeys: Set<String>,
    ) = object : OfflinePlaceSearch {
        override suspend fun search(
            query: String,
            area: SearchArea,
        ): List<OfflinePlace> = emptyList()

        override suspend fun searchCategory(
            tags: List<OsmTag>,
            area: SearchArea,
            requiredFacts: Map<String, Set<String>>,
        ): List<OfflinePlace> = sites.filter { site -> tags.any { it.key == site.key && it.value == site.value } }

        override suspend fun hasFactKeys(
            keys: Set<String>,
            area: SearchArea,
        ): Boolean = keys.any { it in keptKeys }
    }

    private fun offlineCaravanSite(
        id: Long,
        name: String,
        facts: Map<String, String>,
    ) = OfflinePlace(
        name = name,
        osm = OsmId(OsmType.Node, id),
        key = "tourism",
        value = "caravan_site",
        category = "Caravan site",
        point = GeoPoint(48.401 + id * 0.0001, 9.987),
        facts = mapOf("tourism" to "caravan_site") + facts,
    )

    private suspend fun kotlinx.coroutines.test.TestScope.offlineOvernightShowersLine(
        offline: OfflinePlaceSearch,
        filter: OvernightFilter = OvernightFilter.Showers,
    ): String? {
        val search =
            FakeSearch().apply {
                photonDown = true
                pinakesDown = true
                overpassResult = SourceAnswer.Unreachable
            }
        val ulmArea = SearchArea(GeoPoint(48.401, 9.987), zoom = 14.0, halfDiagonalMeters = 1_500.0)
        val controller = SearchController(search, recents, this, offline = offline, io = UnconfinedTestDispatcher(testScheduler))
        controller.startEditing()
        controller.onQueryChange("overnight", ulmArea)
        controller.submit(ulmArea)
        advanceUntilIdle()
        assertTrue(controller.state.value.offline)
        assertTrue(
            controller.state.value.listed
                .isNotEmpty(),
            "the sites are listed before a filter",
        )
        controller.toggleOvernightFilter(filter)
        assertEquals(emptyList(), controller.state.value.listed)
        return statusLine(controller.state.value)
    }

    @Test
    fun offlineOvernightFilterWhoseTagsOfflineMapsLackSaysSoInsteadOfNothingMatches() =
        runTest {
            // An area saved before showers were kept: its sites have power, but no `shower` anywhere.
            val sites = listOf(offlineCaravanSite(1, "Stellplatz Donau", mapOf("power_supply" to "yes")))
            assertEquals(
                "Your offline maps don't say which sites have showers",
                offlineOvernightShowersLine(offlineOvernight(sites, keptKeys = setOf("power_supply"))),
            )
        }

    @Test
    fun offlineQuietSaysItNeedsAConnectionRatherThanNothingMatches() =
        runTest {
            // Quiet is what stays on Pubky say; no offline map holds them, whatever tags it keeps.
            val sites = listOf(offlineCaravanSite(1, "Stellplatz Donau", mapOf("shower" to "yes")))
            assertEquals(
                "Quiet comes from stays on Pubky, which need a connection",
                offlineOvernightShowersLine(offlineOvernight(sites, keptKeys = setOf("shower")), OvernightFilter.Quiet),
            )
        }

    @Test
    fun offlineNatureSaysItNeedsAConnectionRatherThanNothingMatches() =
        runTest {
            // Nature works like Quiet: stays on Pubky only, never offline maps.
            val sites = listOf(offlineCaravanSite(1, "Stellplatz Donau", mapOf("shower" to "yes")))
            assertEquals(
                "Nature comes from stays on Pubky, which need a connection",
                offlineOvernightShowersLine(offlineOvernight(sites, keptKeys = setOf("shower")), OvernightFilter.Nature),
            )
        }

    @Test
    fun offlineOvernightFilterWhoseTagsOfflineMapsHoldKeepsNothingMatchesLine() =
        runTest {
            // The maps hold `shower`, and no site here has one: a true "nothing matches".
            val sites =
                listOf(
                    offlineCaravanSite(1, "Stellplatz Donau", mapOf("shower" to "no")),
                    offlineCaravanSite(2, "Stellplatz Iller", emptyMap()),
                )
            assertEquals(
                "Nothing in your offline maps matches Showers",
                offlineOvernightShowersLine(offlineOvernight(sites, keptKeys = setOf("shower"))),
            )
        }

    @Test
    fun failedAssetLoadDoesNotRetryReadingAssetsSynchronouslyDuringSearchOrScopeEvaluation() =
        runTest {
            val reads = mutableListOf<String>()
            CategoryPresets.clearLoadedForTest()
            CountryLanguages.clearLoadedForTest()
            registerSearchAssets { path ->
                reads += path
                null
            }
            try {
                val search = FakeSearch()
                val recents = InMemoryRecentSearchStore()
                val berlin = SearchArea(GeoPoint(52.5200, 13.4050), zoom = 15.0, halfDiagonalMeters = 1_200.0)
                val controller =
                    SearchController(
                        search,
                        recents,
                        this,
                        languagesFor = { a -> CountryLanguages.languagesForIfLoaded(a.centre, "en") },
                        io = UnconfinedTestDispatcher(testScheduler),
                    )
                controller.startEditing()
                controller.onQueryChange("apotheke", berlin)
                controller.submit(berlin)
                advanceUntilIdle()

                val readsAfterRun = reads.size
                assertTrue(readsAfterRun > 0)
                val state = controller.state.value
                assertNull(state.resolvedCategory())
                assertNull(state.categoryOnMap)
                assertEquals(SearchScope.AreaFirst, state.listedScope)
                controller.resultsFitted("apotheke")
                assertEquals(readsAfterRun, reads.size, "State evaluation and resultsFitted() must not re-read failed assets")
            } finally {
                registerTestSearchAssets()
            }
        }

    @Test
    fun categorySearchDoesNotFitElsewhereBeforeMarksReadOrWhenMarkedHasInViewPlaces() =
        runTest {
            val zocalo = GeoPoint(19.4326, -99.1332)
            val zocaloView = GeoBox(west = -99.140, south = 19.426, east = -99.126, north = 19.439)
            val zocaloArea = SearchArea(centre = zocalo, zoom = 15.0, halfDiagonalMeters = 1_000.0, view = zocaloView)
            val offscreenPhoton =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 8101),
                    name = "Farmacias Farmapronto",
                    point = GeoPoint(19.4100, -99.1500),
                    osmKey = "amenity",
                    osmValue = "pharmacy",
                    type = "house",
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = null,
                    state = null,
                    country = "Mexico",
                    rank = 0,
                )
            val inViewMark =
                SearchResult(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/8102",
                        name = "Gom",
                        point = GeoPoint(19.4320, -99.1340),
                        osm = OsmId(OsmType.Node, 8102),
                        source = PlaceSource.Map,
                        category = "Pharmacy",
                    ),
                    kind = PlaceKind.Pharmacy,
                    inView = true,
                )
            search.overpassResult = SourceAnswer.Unreachable
            search.photonPlaces = listOf(offscreenPhoton)
            search.viewDown = true
            search.pinakesEmpty = true
            val c = controller()

            c.startEditing()
            c.onQueryChange("pharmacy", zocaloArea)
            c.submit(zocaloArea)
            advanceUntilIdle()

            // Before mapMarked reports marksRead, resultsToFit must not jump to Elsewhere results.
            assertFalse(c.state.value.marksRead)
            assertNull(c.state.value.resultsToFit)

            // When mapMarked reports an in-view tile POI, listedScope becomes ThisArea and resultsToFit stays null.
            c.mapMarked("pharmacy", listOf(inViewMark))
            val withMark = c.state.value
            assertTrue(withMark.marksRead)
            assertEquals(SearchScope.ThisArea, withMark.listedScope)
            assertNull(withMark.resultsToFit)
            assertFalse(withMark.fittedElsewhere)
            assertEquals(listOf("Gom"), withMark.listed.map { it.place.title })

            // Tapping Everywhere after marksRead keeps the map where it is and lists Elsewhere.
            c.setScope(SearchScope.Everywhere)
            assertEquals("pharmacy", c.state.value.fittedQuery)
            assertNull(c.state.value.resultsToFit)
            assertEquals(
                listOf("Farmacias Farmapronto"),
                c.state.value.listed
                    .map { it.place.title },
            )

            // With no marks in view (emptyList) and no in-view results, resultsToFit frames Elsewhere once marksRead is true.
            search.photonPlaces = listOf(offscreenPhoton.copy(name = "Panadería Sur", osmKey = "shop", osmValue = "bakery"))
            c.close()
            c.startEditing()
            c.onQueryChange("bakery", zocaloArea)
            c.submit(zocaloArea)
            advanceUntilIdle()
            assertNull(c.state.value.resultsToFit)
            // Panning while waiting for marksRead must not suddenly trigger an Elsewhere auto-fit.
            c.mapMovedByUser()
            assertNull(c.state.value.resultsToFit)
            c.close()
            c.startEditing()
            c.onQueryChange("bakery", zocaloArea)
            c.submit(zocaloArea)
            advanceUntilIdle()
            assertNull(c.state.value.resultsToFit)
            c.mapMarked("bakery", emptyList())
            assertTrue(c.state.value.marksRead)
            assertNotNull(c.state.value.resultsToFit)
        }

    @Test
    fun farPhotonResultsRankAfterCloserCategoryMarksWhileNearAndPubkyStayFirst() =
        runTest {
            val centre = GeoPoint(19.4326, -99.1332)
            val wideView = GeoBox(west = -99.160, south = 19.410, east = -99.106, north = 19.455)
            val wideArea = SearchArea(centre = centre, zoom = 14.0, halfDiagonalMeters = 3_000.0, view = wideView)
            val closePhoton =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 8201),
                    name = "Farmacia Centro",
                    point = GeoPoint(19.4342, -99.1332), // ~180 m
                    osmKey = "amenity",
                    osmValue = "pharmacy",
                    type = "house",
                    street = "Calle Tacuba",
                    houseNumber = "12",
                    postcode = null,
                    city = "Ciudad de México",
                    state = null,
                    country = "Mexico",
                    rank = 0,
                )
            val farPhoton =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 8202),
                    name = "Farmacias Farmapronto",
                    point = GeoPoint(19.4182, -99.1332), // ~1.6 km (1 mi)
                    osmKey = "amenity",
                    osmValue = "pharmacy",
                    type = "house",
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = null,
                    state = null,
                    country = "Mexico",
                    rank = 1,
                )
            val pubkyPharmacy =
                PinakesPlace(
                    uri = "https://www.openstreetmap.org/node/8203",
                    name = "Farmacia Pubky",
                    point = GeoPoint(19.4218, -99.1332), // ~1.2 km, onPubky = true
                    type = "Pharmacy",
                    osm = OsmId(OsmType.Node, 8203),
                    collections = 2,
                    rank = 0,
                )
            val elsewherePhoton =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 8206),
                    name = "Farmacia Lejana",
                    point = GeoPoint(19.3900, -99.1332), // ~4.7 km, outside wideView
                    osmKey = "amenity",
                    osmValue = "pharmacy",
                    type = "house",
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = null,
                    state = null,
                    country = "Mexico",
                    rank = 2,
                )
            val closerMark =
                SearchResult(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/8204",
                        name = "Gom",
                        point = GeoPoint(19.4268, -99.1332), // ~645 m (0.4 mi)
                        osm = OsmId(OsmType.Node, 8204),
                        source = PlaceSource.Map,
                        category = "Pharmacy",
                    ),
                    kind = PlaceKind.Pharmacy,
                    inView = true,
                )
            val fartherMark =
                SearchResult(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/8205",
                        name = "Farmacia Sur",
                        point = GeoPoint(19.4146, -99.1332), // ~2.0 km
                        osm = OsmId(OsmType.Node, 8205),
                        source = PlaceSource.Map,
                        category = "Pharmacy",
                    ),
                    kind = PlaceKind.Pharmacy,
                    inView = true,
                )
            search.overpassResult = SourceAnswer.Unreachable
            search.photonPlaces = listOf(closePhoton, farPhoton, elsewherePhoton)
            search.viewDown = true
            search.pinakesCards = listOf(pubkyPharmacy)
            val c = controller()

            c.startEditing()
            c.onQueryChange("pharmacy", wideArea)
            c.submit(wideArea)
            advanceUntilIdle()
            c.mapMarked("pharmacy", listOf(fartherMark, closerMark))

            val expectedInViewOrder =
                listOf(
                    "Farmacia Centro",
                    "Farmacia Pubky",
                    "Gom",
                    "Farmacias Farmapronto",
                    "Farmacia Sur",
                )
            assertEquals(
                expectedInViewOrder,
                c.state.value.listed
                    .map { it.place.title },
            )

            // Panning the map nulls markedArea, yet keeps the same centre-based order without jumping.
            c.mapMovedByUser()
            assertEquals(
                expectedInViewOrder,
                c.state.value.listed
                    .map { it.place.title },
            )

            // Applying a filter after panning keeps markedCentre so tile marks stay ordered against far Photon results.
            c.setTypeFilter(SearchTypeFilter.Places)
            advanceUntilIdle()
            assertEquals(
                expectedInViewOrder,
                c.state.value.listed
                    .map { it.place.title },
            )
            c.setTypeFilter(null)
            advanceUntilIdle()

            // Unpicking This area keeps Elsewhere after all in-view rows and tile marks.
            c.setScope(SearchScope.AreaFirst)
            assertEquals(
                expectedInViewOrder + "Farmacia Lejana",
                c.state.value.listed
                    .map { it.place.title },
            )
        }

    @Test
    fun waitingOnCategoryCoversOverpassMarksAndScopeConsistently() {
        val base =
            SearchState(
                mode = SearchMode.Results,
                query = "cafe",
                resultsQuery = "cafe",
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
                overpass = SourceState.Answered,
                markedArea = Fixtures.oldTownArea,
                marksRead = true,
                resultsViewKnown = true,
            )
        assertFalse(base.waitingOnCategory(SearchScope.AreaFirst))
        assertFalse(base.waitingOnCategory(SearchScope.AreaFirst, includeDefaultArea = true))

        val waitingOnOverpass = base.copy(overpass = SourceState.Loading, marksRead = true)
        assertTrue(waitingOnOverpass.waitingOnCategory(SearchScope.Everywhere))
        assertTrue(waitingOnOverpass.waitingOnCategory(SearchScope.AreaFirst))

        val waitingOnMarks = base.copy(marksRead = false)
        assertTrue(waitingOnMarks.waitingOnCategory(SearchScope.AreaFirst))
        assertFalse(waitingOnMarks.waitingOnCategory(SearchScope.Everywhere))

        val settledEmpty = waitingOnMarks.copy(marksRead = true)
        assertFalse(settledEmpty.waitingOnCategory(SearchScope.AreaFirst))
        assertFalse(settledEmpty.waitingOnCategory(SearchScope.AreaFirst, includeDefaultArea = true))

        val defaultAreaFromMarks = settledEmpty.copy(marked = listOf(nearMark))
        assertFalse(defaultAreaFromMarks.waitingOnCategory(SearchScope.AreaFirst))
        assertTrue(defaultAreaFromMarks.waitingOnCategory(SearchScope.AreaFirst, includeDefaultArea = true))

        val waitingOnOffline = base.copy(offlineMaps = SourceState.Loading, marksRead = true)
        assertTrue(waitingOnOffline.waitingOnCategory(SearchScope.Everywhere))
        assertTrue(waitingOnOffline.waitingOnCategory(SearchScope.AreaFirst))
    }

    @Test
    fun categoryOfflineSearchTracksLoadingAndTerminalStatesAcrossOutcomesAndAvoidsStatusBlink() =
        runTest {
            val zocalo = GeoPoint(19.4326, -99.1332)
            val zocaloView = GeoBox(west = -99.140, south = 19.426, east = -99.126, north = 19.439)
            val zocaloArea = SearchArea(centre = zocalo, zoom = 15.0, halfDiagonalMeters = 1_000.0, view = zocaloView)
            var nextOfflineResult: suspend () -> List<OfflinePlace>? = { emptyList() }
            val delayedOffline =
                object : OfflinePlaceSearch {
                    override suspend fun search(
                        query: String,
                        area: SearchArea,
                    ): List<OfflinePlace>? = null

                    override suspend fun searchCategory(
                        tags: List<OsmTag>,
                        area: SearchArea,
                        requiredFacts: Map<String, Set<String>>,
                    ): List<OfflinePlace>? = nextOfflineResult()
                }
            search.photonEmpty = true
            search.viewDown = true
            search.pinakesEmpty = true
            search.overpassResult = SourceAnswer.Unreachable
            val c = SearchController(search, recents, this, offline = delayedOffline, io = UnconfinedTestDispatcher(testScheduler))

            // 1. While offline category search is in flight, offlineMaps=Loading, searching=true, sourcesSettled=false.
            val emptyGate = CompletableDeferred<List<OfflinePlace>?>()
            nextOfflineResult = { emptyGate.await() }
            c.startEditing()
            c.onQueryChange("cafe", zocaloArea)
            c.submit(zocaloArea)
            advanceTimeBy(300)
            runCurrent()
            assertEquals(SourceState.Loading, c.state.value.offlineMaps)
            // After all online sources finish, offlineMaps keeps searching=true and sourcesSettled=false until offlineCategoryJob finishes.
            advanceTimeBy(600)
            runCurrent()
            val duringOfflineLoading = c.state.value
            assertEquals(SourceState.Answered, duringOfflineLoading.photon)
            assertEquals(SourceState.Answered, duringOfflineLoading.pinakes)
            assertEquals(SourceState.Unreachable, duringOfflineLoading.overpass)
            assertEquals(SourceState.Loading, duringOfflineLoading.offlineMaps)
            assertTrue(duringOfflineLoading.searching)
            assertFalse(duringOfflineLoading.sourcesSettled)
            assertTrue(duringOfflineLoading.waitingOnCategory(SearchScope.AreaFirst))
            assertNull(statusLine(duringOfflineLoading))
            assertTrue(showsSkeleton(duringOfflineLoading))

            // Status line must not blink offline or "no addresses" while offlineMaps is still Loading.
            val loadingOffline =
                SearchState(
                    mode = SearchMode.Results,
                    query = "cafe",
                    resultsQuery = "cafe",
                    photon = SourceState.Unreachable,
                    pinakes = SourceState.Unreachable,
                    overpass = SourceState.Unreachable,
                    offlineMaps = SourceState.Loading,
                )
            assertNull(statusLine(loadingOffline, SearchReach.Online))
            assertNull(statusLine(loadingOffline, SearchReach.OfflineMode))
            assertNull(statusLine(loadingOffline.copy(pinakes = SourceState.Answered), SearchReach.Online))

            // Empty completion publishes terminal Answered state.
            emptyGate.complete(emptyList())
            advanceUntilIdle()
            assertEquals(SourceState.Answered, c.state.value.offlineMaps)
            assertFalse(c.state.value.searching)
            assertTrue(c.state.value.sourcesSettled)

            // 2. Null completion (no regions / unreadable) publishes terminal Idle state (never stuck Loading).
            val nullGate = CompletableDeferred<List<OfflinePlace>?>()
            nextOfflineResult = { nullGate.await() }
            c.close()
            c.startEditing()
            c.onQueryChange("bakery", zocaloArea)
            c.submit(zocaloArea)
            advanceTimeBy(300)
            runCurrent()
            assertEquals(SourceState.Loading, c.state.value.offlineMaps)
            assertFalse(c.state.value.sourcesSettled)
            nullGate.complete(null)
            advanceUntilIdle()
            assertEquals(SourceState.Idle, c.state.value.offlineMaps)
            assertFalse(c.state.value.searching)
            assertTrue(c.state.value.sourcesSettled)

            // 3. Throwing completion (unreadable DB) also publishes terminal Idle state.
            nextOfflineResult = { throw IllegalStateException("corrupt search db") }
            c.close()
            c.startEditing()
            c.onQueryChange("pharmacy", zocaloArea)
            c.submit(zocaloArea)
            advanceUntilIdle()
            assertEquals(SourceState.Idle, c.state.value.offlineMaps)
            assertFalse(c.state.value.searching)
            assertTrue(c.state.value.sourcesSettled)

            // 4. Found offline places publish terminal Answered state and appear in results.
            val localPharmacy =
                OfflinePlace(
                    name = "Farmacia Zócalo",
                    osm = OsmId(OsmType.Node, 8801),
                    key = "amenity",
                    value = "pharmacy",
                    category = "Pharmacy",
                    point = GeoPoint(19.4330, -99.1330),
                )
            nextOfflineResult = { listOf(localPharmacy) }
            c.close()
            c.startEditing()
            c.onQueryChange("pharmacy", zocaloArea)
            c.submit(zocaloArea)
            advanceUntilIdle()
            assertEquals(SourceState.Answered, c.state.value.offlineMaps)
            assertFalse(c.state.value.searching)
            assertTrue(c.state.value.sourcesSettled)
            assertEquals(
                listOf("Farmacia Zócalo"),
                c.state.value.listed
                    .map { it.place.title },
            )
        }

    @Test
    fun overnightHidesTooShortSitesUpdatesLiveOnVehicleChangeAndSkipsBaseTileMarksForHiddenIds() =
        runTest {
            var vehicleLength: Double? = 8.0
            val bern =
                SearchArea(
                    GeoPoint(46.948, 7.447),
                    zoom = 13.0,
                    halfDiagonalMeters = 3_000.0,
                    view = GeoBox(7.40, 46.92, 7.50, 46.97),
                )
            val shortOsm = OsmId(OsmType.Node, 9101)
            val fitOsm = OsmId(OsmType.Node, 9102)
            val shortSite =
                OfflinePlace(
                    name = "Compact Stellplatz",
                    osm = shortOsm,
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(46.948, 7.447),
                    facts = mapOf("tourism" to "caravan_site", "maxlength" to "6.5"),
                )
            val fitSite =
                OfflinePlace(
                    name = "Big Rig Stellplatz",
                    osm = fitOsm,
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(46.949, 7.448),
                    facts = mapOf("tourism" to "caravan_site", "maxlength" to "10"),
                )
            val search =
                FakeSearch().apply {
                    photonEmpty = true
                    viewDown = true
                    pinakesEmpty = true
                    overpassResult = SourceAnswer.Answered(listOf(shortSite, fitSite), "overpass")
                }
            val recents = InMemoryRecentSearchStore()
            val c =
                SearchController(
                    search,
                    recents,
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                    vehicleLengthMeters = { vehicleLength },
                )

            c.startEditing()
            c.onQueryChange("overnight", bern)
            c.submit(bern)
            advanceUntilIdle()
            assertEquals(
                listOf("Big Rig Stellplatz"),
                c.state.value.results
                    .map { it.place.title },
            )
            assertEquals(1, c.state.value.hiddenTooShortCount)
            assertTrue(shortOsm in c.state.value.hiddenTooShortOsmIds)

            // Even if base-map tiles report shortOsm without maxlength, mapMarked must not re-add it.
            c.mapMarked(
                "overnight",
                listOf(
                    SearchResult(
                        place = PlaceRef(shortOsm.url, "Compact Stellplatz", GeoPoint(46.948, 7.447), shortOsm, PlaceSource.Map),
                        kind = PlaceKind.CaravanSite,
                        inView = true,
                    ),
                ),
            )
            assertEquals(
                listOf("Big Rig Stellplatz"),
                c.state.value.listed
                    .map { it.place.title },
            )

            // Raising vehicle length to 12 m hides both and exposes count for empty status line.
            vehicleLength = 12.0
            c.onVehicleChanged()
            assertEquals(emptyList(), c.state.value.listed)
            assertEquals(2, c.state.value.hiddenTooShortCount)
            assertNull(c.state.value.fittedQuery, "onVehicleChanged must not falsely mark results as fitted")
            assertEquals("2 places here are too small for your vehicle", statusLine(c.state.value.copy(pinakes = SourceState.Unreachable)))

            // Lowering vehicle length to 5 m reveals both immediately without re-querying Overpass.
            vehicleLength = 5.0
            c.onVehicleChanged()
            assertEquals(
                setOf("Compact Stellplatz", "Big Rig Stellplatz"),
                c.state.value.listed
                    .map { it.place.title }
                    .toSet(),
            )
            assertEquals(0, c.state.value.hiddenTooShortCount)
        }

    @Test
    fun overnightHidesCarParksLowerThanTheVehicleAndShowsThemWhenTheHeightGoes() =
        runTest {
            var vehicleHeight: Double? = 3.2
            // São Paulo: a shopping car park with a 2.1 m barrier, a motorhome site that says 3.5 m.
            val saoPaulo =
                SearchArea(
                    GeoPoint(-23.561, -46.656),
                    zoom = 13.0,
                    halfDiagonalMeters = 3_000.0,
                    view = GeoBox(-46.70, -23.60, -46.62, -23.52),
                )
            val lowOsm = OsmId(OsmType.Way, 9201)
            val lowCarPark =
                OfflinePlace(
                    name = "Estacionamento Paulista",
                    osm = lowOsm,
                    key = "amenity",
                    value = "parking",
                    category = "Parking",
                    point = GeoPoint(-23.561, -46.656),
                    facts = mapOf("amenity" to "parking", "motorhome" to "yes", "maxheight" to "2.1"),
                )
            val highSite =
                OfflinePlace(
                    name = "Camping Ibirapuera",
                    osm = OsmId(OsmType.Node, 9202),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(-23.588, -46.658),
                    facts = mapOf("tourism" to "caravan_site", "maxheight" to "3.5 m"),
                )
            val search =
                FakeSearch().apply {
                    photonEmpty = true
                    viewDown = true
                    pinakesEmpty = true
                    overpassResult = SourceAnswer.Answered(listOf(lowCarPark, highSite), "overpass")
                }
            val c =
                SearchController(
                    search,
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                    vehicleHeightMeters = { vehicleHeight },
                )

            c.startEditing()
            c.onQueryChange("overnight", saoPaulo)
            c.submit(saoPaulo)
            advanceUntilIdle()
            assertEquals(
                listOf("Camping Ibirapuera"),
                c.state.value.results
                    .map { it.place.title },
            )
            assertEquals(1, c.state.value.hiddenTooShortCount)
            assertTrue(lowOsm in c.state.value.hiddenTooShortOsmIds)

            vehicleHeight = null
            c.onVehicleChanged()
            assertEquals(
                setOf("Estacionamento Paulista", "Camping Ibirapuera"),
                c.state.value.listed
                    .map { it.place.title }
                    .toSet(),
            )
            assertEquals(0, c.state.value.hiddenTooShortCount)
        }

    @Test
    fun overnightTagSearchAndChipFilterKeepRulesAndLengthFilterWithStatusLine() =
        runTest {
            val vehicleLength = 7.5
            val bern =
                SearchArea(
                    GeoPoint(46.948, 7.447),
                    zoom = 13.0,
                    halfDiagonalMeters = 3_000.0,
                    view = GeoBox(7.40, 46.92, 7.50, 46.97),
                )
            val shortOsm = OsmId(OsmType.Node, 9201)
            val refusedCampOsm = OsmId(OsmType.Node, 9202)
            val tagPlaceSearch =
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
                    ): SourceAnswer<PinakesAnswer> =
                        SourceAnswer.Answered(
                            PinakesAnswer(
                                items =
                                    listOf(
                                        PinakesPlace(
                                            uri = "https://pubky.example/p/short",
                                            name = "Tiny Overnight Spot",
                                            point = GeoPoint(46.948, 7.447),
                                            type = "RVPark",
                                            osm = shortOsm,
                                            collections = 1,
                                            rank = 0,
                                            typePath = listOf("Thing", "Place", "RVPark"),
                                        ),
                                        PinakesPlace(
                                            uri = "https://pubky.example/p/refused",
                                            name = "No Caravan Camp",
                                            point = GeoPoint(46.949, 7.448),
                                            type = "Campground",
                                            osm = refusedCampOsm,
                                            collections = 1,
                                            rank = 1,
                                            typePath = listOf("Thing", "Place", "Campground"),
                                        ),
                                    ),
                            ),
                            "pinakes",
                        )
                }
            val hours =
                object : KeptOpeningHours {
                    override suspend fun hoursOf(elements: Collection<OsmId>): Map<OsmId, String> = emptyMap()

                    override suspend fun factsOf(elements: Collection<OsmId>): Map<OsmId, Map<String, String>> =
                        mapOf(
                            shortOsm to mapOf("tourism" to "caravan_site", "maxlength" to "6.0"),
                            refusedCampOsm to mapOf("tourism" to "camp_site", "caravans" to "no"),
                        ).filterKeys { it in elements }
                }
            val c =
                SearchController(
                    tagPlaceSearch,
                    InMemoryRecentSearchStore(),
                    this,
                    hours = hours,
                    io = UnconfinedTestDispatcher(testScheduler),
                    vehicleLengthMeters = { vehicleLength },
                )

            c.startEditing()
            c.onQueryChange("#quiet overnight", bern)
            c.submit(bern)
            advanceUntilIdle()
            assertEquals(emptyList(), c.state.value.listed)
            assertEquals(1, c.state.value.hiddenTooShortCount)
            assertEquals("1 place here is too small for your vehicle", statusLine(c.state.value))
        }

    @Test
    fun mapMarkedSkipsHiddenTooShortOsmIdsBeforeCappingAtMaxRowsAndKeptDetails() =
        runTest {
            val vehicleLength = 8.0
            val bern =
                SearchArea(
                    GeoPoint(46.948, 7.447),
                    zoom = 13.0,
                    halfDiagonalMeters = 3_000.0,
                    view = GeoBox(7.40, 46.92, 7.50, 46.97),
                )
            val shortOsm = OsmId(OsmType.Node, 9300)
            val promotedOsm = OsmId(OsmType.Node, 9335)
            val shortSite =
                OfflinePlace(
                    name = "Too Short For 8m",
                    osm = shortOsm,
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(46.9480, 7.4470),
                    facts = mapOf("tourism" to "caravan_site", "maxlength" to "6.0"),
                )
            val search =
                FakeSearch().apply {
                    photonEmpty = true
                    viewDown = true
                    pinakesEmpty = true
                    overpassResult = SourceAnswer.Answered(listOf(shortSite), "overpass")
                }
            val hours =
                object : KeptOpeningHours {
                    override suspend fun hoursOf(elements: Collection<OsmId>): Map<OsmId, String> =
                        if (promotedOsm in elements) mapOf(promotedOsm to "24/7") else emptyMap()
                }
            val c =
                SearchController(
                    search,
                    InMemoryRecentSearchStore(),
                    this,
                    hours = hours,
                    io = UnconfinedTestDispatcher(testScheduler),
                    vehicleLengthMeters = { vehicleLength },
                )

            c.startEditing()
            c.onQueryChange("overnight", bern)
            c.submit(bern)
            advanceUntilIdle()
            assertTrue(shortOsm in c.state.value.hiddenTooShortOsmIds)

            val drawn =
                buildList {
                    add(
                        SearchResult(
                            place = PlaceRef(shortOsm.url, "Too Short For 8m", GeoPoint(46.9480, 7.4470), shortOsm, PlaceSource.Map),
                            kind = PlaceKind.CaravanSite,
                            inView = true,
                        ),
                    )
                    for (i in 1..SearchController.MAX_MARKED_ROWS) {
                        val osm = if (i == SearchController.MAX_MARKED_ROWS) promotedOsm else OsmId(OsmType.Node, 9300L + i)
                        add(
                            SearchResult(
                                place =
                                    PlaceRef(
                                        osm.url,
                                        "Marked Site $i",
                                        GeoPoint(46.9480 + i * 0.0001, 7.4470),
                                        osm,
                                        PlaceSource.Map,
                                    ),
                                kind = PlaceKind.CaravanSite,
                                inView = true,
                            ),
                        )
                    }
                }
            c.mapMarked("overnight", drawn)
            advanceUntilIdle()
            val listedPromoted =
                c.state.value.listed
                    .firstOrNull { it.place.osm == promotedOsm }
            assertNotNull(listedPromoted, "Slot 31 promoted mark must join MAX_MARKED_ROWS when hidden shortOsm was excluded first")
            assertEquals("24/7", listedPromoted.openingHours)
            assertTrue(
                c.state.value.listed
                    .none { it.place.osm == shortOsm },
            )
        }

    @Test
    fun typedTagWithCategoryKeepsOnlyTaggedPlacesAndSuppressesMapMarksDefaultAreaAndChargerChips() =
        runTest {
            val bern =
                SearchArea(
                    GeoPoint(46.948, 7.447),
                    zoom = 13.0,
                    halfDiagonalMeters = 3_000.0,
                    view = GeoBox(7.40, 46.92, 7.50, 46.97),
                )
            val taggedCafeOsm = OsmId(OsmType.Node, 9401)
            val taggedChargerOsm = OsmId(OsmType.Node, 9402)
            val untaggedCafeMarkOsm = OsmId(OsmType.Node, 9403)
            val tagOnlySearch =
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
                    ): SourceAnswer<PinakesAnswer> =
                        SourceAnswer.Answered(
                            PinakesAnswer(
                                items =
                                    if ("charging" in query || "charging" in filters.tags || query.isBlank()) {
                                        listOf(
                                            PinakesPlace(
                                                uri = "https://pubky.example/p/charger",
                                                name = "Quiet Fast Charger",
                                                point = GeoPoint(46.948, 7.447),
                                                type = "CivicStructure",
                                                osm = taggedChargerOsm,
                                                collections = 1,
                                                rank = 0,
                                                typePath = listOf("Thing", "Place", "CivicStructure"),
                                            ),
                                        )
                                    } else {
                                        listOf(
                                            // Elsewhere match so ThisArea default would hide it if active.
                                            PinakesPlace(
                                                uri = "https://pubky.example/p/far-cafe",
                                                name = "Quiet Far Cafe",
                                                point = GeoPoint(47.376, 8.541),
                                                type = "CafeOrCoffeeShop",
                                                osm = taggedCafeOsm,
                                                collections = 1,
                                                rank = 0,
                                                typePath = listOf("Thing", "Place", "CafeOrCoffeeShop"),
                                            ),
                                        )
                                    },
                            ),
                            "pinakes",
                        )
                }
            val hours =
                object : KeptOpeningHours {
                    override suspend fun hoursOf(elements: Collection<OsmId>): Map<OsmId, String> = emptyMap()

                    override suspend fun factsOf(elements: Collection<OsmId>): Map<OsmId, Map<String, String>> =
                        mapOf(
                            taggedChargerOsm to mapOf("amenity" to "charging_station", "socket:type2_combo" to "2"),
                        ).filterKeys { it in elements }
                }
            val c =
                SearchController(
                    tagOnlySearch,
                    InMemoryRecentSearchStore(),
                    this,
                    hours = hours,
                    io = UnconfinedTestDispatcher(testScheduler),
                )

            c.startEditing()
            c.onQueryChange("#quiet cafe", bern)
            c.submit(bern)
            advanceUntilIdle()
            assertNull(c.state.value.resolvedCategory())
            assertNull(c.state.value.categoryOnMap)
            assertNull(c.state.value.markedArea)
            assertEquals(SearchScope.AreaFirst, c.state.value.listedScope)

            // Untargeted base-map marks must not enter the list or switch listedScope to ThisArea.
            c.mapMarked(
                "#quiet cafe",
                listOf(
                    SearchResult(
                        place =
                            PlaceRef(
                                untaggedCafeMarkOsm.url,
                                "Untagged Local Cafe",
                                GeoPoint(46.948, 7.447),
                                untaggedCafeMarkOsm,
                                PlaceSource.Map,
                            ),
                        kind = PlaceKind.Cafe,
                        inView = true,
                    ),
                ),
            )
            assertEquals(
                listOf("Quiet Far Cafe"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(SearchScope.AreaFirst, c.state.value.listedScope)

            c.onQueryChange("#quiet charging", bern)
            c.submit(bern)
            advanceUntilIdle()
            assertNull(c.state.value.resolvedCategory())
            assertNull(c.state.value.categoryOnMap)
            assertFalse(c.state.value.offersChargerFilter)
        }

    @Test
    fun vehicleHeightChangeThatKeepsResultsEqualDoesNotBreakLaterLengthOrScopeChanges() =
        runTest {
            var vehicleLength: Double? = 6.0
            val bern =
                SearchArea(
                    GeoPoint(46.948, 7.447),
                    zoom = 13.0,
                    halfDiagonalMeters = 3_000.0,
                    view = GeoBox(7.40, 46.92, 7.50, 46.97),
                )
            val shortSite =
                OfflinePlace(
                    name = "5m Stellplatz",
                    osm = OsmId(OsmType.Node, 9501),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(46.948, 7.447),
                    facts = mapOf("tourism" to "caravan_site", "maxlength" to "5.0"),
                )
            val mediumSite =
                OfflinePlace(
                    name = "8m Stellplatz",
                    osm = OsmId(OsmType.Node, 9502),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(46.949, 7.448),
                    facts = mapOf("tourism" to "caravan_site", "maxlength" to "8.0"),
                )
            val elsewhereSite =
                OfflinePlace(
                    name = "Elsewhere 10m Stellplatz",
                    osm = OsmId(OsmType.Node, 9503),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(46.990, 7.448),
                    facts = mapOf("tourism" to "caravan_site", "maxlength" to "10.0"),
                )
            val search =
                FakeSearch().apply {
                    photonEmpty = true
                    viewDown = true
                    pinakesEmpty = true
                    overpassResult = SourceAnswer.Answered(listOf(shortSite, mediumSite, elsewhereSite), "overpass")
                }
            val c =
                SearchController(
                    search,
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                    vehicleLengthMeters = { vehicleLength },
                )

            c.startEditing()
            c.onQueryChange("overnight", bern)
            c.submit(bern)
            advanceUntilIdle()
            assertEquals(
                listOf("8m Stellplatz"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(SearchScope.ThisArea, c.state.value.listedScope)

            // No-op vehicle update (e.g. changing height while length stays 6.0 m).
            c.onVehicleChanged()
            assertEquals(
                listOf("8m Stellplatz"),
                c.state.value.listed
                    .map { it.place.title },
            )

            // Subsequent length change must still re-rank: when in-view spots become too short,
            // listed falls back to AreaFirst showing the 10 m elsewhere spot; at 12 m all are hidden.
            vehicleLength = 9.0
            c.onVehicleChanged()
            assertEquals(
                listOf("Elsewhere 10m Stellplatz"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(SearchScope.AreaFirst, c.state.value.listedScope)
            assertEquals(2, c.state.value.hiddenTooShortCount)

            vehicleLength = 12.0
            c.onVehicleChanged()
            assertEquals(emptyList(), c.state.value.listed)
            assertEquals(3, c.state.value.hiddenTooShortCount)

            // Lowering back and tapping Everywhere must both still work!
            vehicleLength = 5.0
            c.onVehicleChanged()
            assertEquals(
                listOf("5m Stellplatz", "8m Stellplatz"),
                c.state.value.listed
                    .map { it.place.title },
            )

            c.setScope(SearchScope.Everywhere)
            assertEquals(SearchScope.Everywhere, c.state.value.listedScope)
            assertTrue(
                "Elsewhere 10m Stellplatz" in
                    c.state.value.listed
                        .map { it.place.title },
            )
        }

    @Test
    fun baseMapMarkTooShortInOfflineDetailsIsHiddenFromListAndMapInitiallyAndAfterVehicleChange() =
        runTest {
            var vehicleLength: Double? = 7.0
            val bern =
                SearchArea(
                    GeoPoint(46.948, 7.447),
                    zoom = 13.0,
                    halfDiagonalMeters = 3_000.0,
                    view = GeoBox(7.40, 46.92, 7.50, 46.97),
                )
            val shortMarkOsm = OsmId(OsmType.Node, 9601)
            val fitMarkOsm = OsmId(OsmType.Node, 9602)
            val search =
                FakeSearch().apply {
                    photonEmpty = true
                    viewDown = true
                    pinakesEmpty = true
                    overpassResult = SourceAnswer.Unreachable
                }
            val hours =
                object : KeptOpeningHours {
                    override suspend fun hoursOf(elements: Collection<OsmId>): Map<OsmId, String> = emptyMap()

                    override suspend fun factsOf(elements: Collection<OsmId>): Map<OsmId, Map<String, String>> =
                        mapOf(
                            shortMarkOsm to mapOf("tourism" to "caravan_site", "maxlength" to "6.0"),
                            fitMarkOsm to mapOf("tourism" to "caravan_site", "maxlength" to "9.0"),
                        ).filterKeys { it in elements }
                }
            val c =
                SearchController(
                    search,
                    InMemoryRecentSearchStore(),
                    this,
                    hours = hours,
                    io = UnconfinedTestDispatcher(testScheduler),
                    vehicleLengthMeters = { vehicleLength },
                )

            c.startEditing()
            c.onQueryChange("overnight", bern)
            c.submit(bern)
            advanceUntilIdle()
            val shortMark =
                SearchResult(
                    place = PlaceRef(shortMarkOsm.url, "6m Tile Site", GeoPoint(46.948, 7.447), shortMarkOsm, PlaceSource.Map),
                    kind = PlaceKind.CaravanSite,
                    inView = true,
                )
            val fitMark =
                SearchResult(
                    place = PlaceRef(fitMarkOsm.url, "9m Tile Site", GeoPoint(46.949, 7.448), fitMarkOsm, PlaceSource.Map),
                    kind = PlaceKind.CaravanSite,
                    inView = true,
                )
            c.mapMarked("overnight", listOf(shortMark, fitMark))
            advanceUntilIdle()

            assertEquals(
                listOf("9m Tile Site"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertTrue(shortMarkOsm in c.state.value.hiddenTooShortOsmIds)
            assertEquals(1, c.state.value.hiddenTooShortCount)
            assertTrue(
                96011L in
                    categoryUnmarkedIds(
                        c.state.value.results,
                        c.state.value.selected,
                        emptyList(),
                        emptyList(),
                        c.state.value.hiddenTooShortOsmIds,
                    ),
            )

            // Raising vehicle length to 10 m hides 9m Tile Site too from list and map.
            vehicleLength = 10.0
            c.onVehicleChanged()
            assertEquals(emptyList(), c.state.value.listed)
            assertEquals(setOf(shortMarkOsm, fitMarkOsm), c.state.value.hiddenTooShortOsmIds)
            assertEquals(2, c.state.value.hiddenTooShortCount)
            assertEquals("2 places here are too small for your vehicle", statusLine(c.state.value))

            // Lowering vehicle length to 5 m brings both back to list and map.
            vehicleLength = 5.0
            c.onVehicleChanged()
            assertEquals(
                setOf("6m Tile Site", "9m Tile Site"),
                c.state.value.listed
                    .map { it.place.title }
                    .toSet(),
            )
            assertEquals(emptySet(), c.state.value.hiddenTooShortOsmIds)
            assertEquals(0, c.state.value.hiddenTooShortCount)
        }

    @Test
    fun baseMapMarksHidingLowSitesAndCarParksByVehicleSizeKeepNamedRoadsAndFuelStations() =
        runTest {
            var vehicleHeight: Double? = 3.2
            val tokyo =
                SearchArea(
                    GeoPoint(35.681, 139.767),
                    zoom = 13.0,
                    halfDiagonalMeters = 3_000.0,
                    view = GeoBox(139.74, 35.66, 139.80, 139.79),
                )
            val caravanOsm = OsmId(OsmType.Node, 9611)
            val parkingOsm = OsmId(OsmType.Way, 9612)
            val roadOsm = OsmId(OsmType.Way, 9613)
            val fuelOsm = OsmId(OsmType.Node, 9614)
            val search =
                FakeSearch().apply {
                    photonEmpty = true
                    viewDown = true
                    pinakesEmpty = true
                    overpassResult = SourceAnswer.Unreachable
                }
            val hours =
                object : KeptOpeningHours {
                    override suspend fun hoursOf(elements: Collection<OsmId>): Map<OsmId, String> = emptyMap()

                    override suspend fun factsOf(elements: Collection<OsmId>): Map<OsmId, Map<String, String>> =
                        mapOf(
                            caravanOsm to mapOf("tourism" to "caravan_site", "maxheight" to "2.5"),
                            parkingOsm to mapOf("amenity" to "parking", "motorhome" to "yes", "maxheight" to "2.1"),
                            roadOsm to mapOf("motorhome" to "yes", "maxheight" to "2.0"),
                            fuelOsm to mapOf("amenity" to "fuel", "motorhome" to "designated", "maxheight" to "2.5"),
                        ).filterKeys { it in elements }
                }
            val c =
                SearchController(
                    search,
                    InMemoryRecentSearchStore(),
                    this,
                    hours = hours,
                    io = UnconfinedTestDispatcher(testScheduler),
                    vehicleHeightMeters = { vehicleHeight },
                )

            c.startEditing()
            c.onQueryChange("overnight", tokyo)
            c.submit(tokyo)
            advanceUntilIdle()
            val caravanMark =
                SearchResult(
                    place = PlaceRef(caravanOsm.url, "2.5m Caravan Site", GeoPoint(35.681, 139.767), caravanOsm, PlaceSource.Map),
                    kind = PlaceKind.CaravanSite,
                    inView = true,
                )
            val parkingMark =
                SearchResult(
                    place = PlaceRef(parkingOsm.url, "2.1m Motorhomes Parking", GeoPoint(35.682, 139.767), parkingOsm, PlaceSource.Map),
                    kind = PlaceKind.Parking,
                    inView = true,
                )
            val roadMark =
                SearchResult(
                    place =
                        PlaceRef(
                            roadOsm.url,
                            "明治通り",
                            GeoPoint(35.683, 139.767),
                            roadOsm,
                            PlaceSource.Map,
                            category = "Secondary road",
                        ),
                    kind = PlaceKind.Other,
                    inView = true,
                )
            val fuelMark =
                SearchResult(
                    place =
                        PlaceRef(
                            fuelOsm.url,
                            "丸の内給油所",
                            GeoPoint(35.684, 139.767),
                            fuelOsm,
                            PlaceSource.Map,
                            category = "Petrol station",
                        ),
                    kind = PlaceKind.Fuel,
                    inView = true,
                )
            c.mapMarked("overnight", listOf(caravanMark, parkingMark, roadMark, fuelMark))
            advanceUntilIdle()

            assertEquals(
                setOf("明治通り", "丸の内給油所"),
                c.state.value.listed
                    .map { it.place.title }
                    .toSet(),
            )
            assertEquals(setOf(caravanOsm, parkingOsm), c.state.value.hiddenTooShortOsmIds)
            assertEquals(2, c.state.value.hiddenTooShortCount)
            val hiddenTileIds =
                categoryUnmarkedIds(
                    results = c.state.value.results,
                    selected = c.state.value.selected,
                    highlights = emptyList(),
                    saved = emptyList(),
                    hiddenOsmIds = c.state.value.hiddenTooShortOsmIds,
                )
            assertTrue(tileIdsOf(caravanOsm).all { it in hiddenTileIds })
            assertTrue(tileIdsOf(parkingOsm).all { it in hiddenTileIds })
            assertTrue(tileIdsOf(roadOsm).none { it in hiddenTileIds })
            assertTrue(tileIdsOf(fuelOsm).none { it in hiddenTileIds })

            vehicleHeight = 1.8
            c.onVehicleChanged()
            assertEquals(
                setOf("2.5m Caravan Site", "2.1m Motorhomes Parking", "明治通り", "丸の内給油所"),
                c.state.value.listed
                    .map { it.place.title }
                    .toSet(),
            )
            assertEquals(emptySet(), c.state.value.hiddenTooShortOsmIds)
            assertEquals(0, c.state.value.hiddenTooShortCount)

            vehicleHeight = 3.2
            c.onVehicleChanged()
            assertEquals(
                setOf("明治通り", "丸の内給油所"),
                c.state.value.listed
                    .map { it.place.title }
                    .toSet(),
            )
            assertEquals(setOf(caravanOsm, parkingOsm), c.state.value.hiddenTooShortOsmIds)
            assertEquals(2, c.state.value.hiddenTooShortCount)
        }

    @Test
    fun hidingOnlyInViewBaseMapMarkOnVehicleChangeFallsBackToElsewhereAndRestoresThisArea() =
        runTest {
            var vehicleLength: Double? = 7.0
            val bern =
                SearchArea(
                    GeoPoint(46.948, 7.447),
                    zoom = 13.0,
                    halfDiagonalMeters = 3_000.0,
                    view = GeoBox(7.40, 46.92, 7.50, 46.97),
                )
            val markOsm = OsmId(OsmType.Node, 9701)
            val elsewhereSite =
                OfflinePlace(
                    name = "Elsewhere 10m Stellplatz",
                    osm = OsmId(OsmType.Node, 9702),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(46.990, 7.448),
                    facts = mapOf("tourism" to "caravan_site", "maxlength" to "10.0"),
                )
            val search =
                FakeSearch().apply {
                    photonEmpty = true
                    viewDown = true
                    pinakesEmpty = true
                    overpassResult = SourceAnswer.Answered(listOf(elsewhereSite), "overpass")
                }
            val hours =
                object : KeptOpeningHours {
                    override suspend fun hoursOf(elements: Collection<OsmId>): Map<OsmId, String> = emptyMap()

                    override suspend fun factsOf(elements: Collection<OsmId>): Map<OsmId, Map<String, String>> =
                        mapOf(markOsm to mapOf("tourism" to "caravan_site", "maxlength" to "8.0")).filterKeys { it in elements }
                }
            val c =
                SearchController(
                    search,
                    InMemoryRecentSearchStore(),
                    this,
                    hours = hours,
                    io = UnconfinedTestDispatcher(testScheduler),
                    vehicleLengthMeters = { vehicleLength },
                )

            c.startEditing()
            c.onQueryChange("overnight", bern)
            c.submit(bern)
            advanceUntilIdle()
            val mark =
                SearchResult(
                    place = PlaceRef(markOsm.url, "8m Tile Site", GeoPoint(46.948, 7.447), markOsm, PlaceSource.Map),
                    kind = PlaceKind.CaravanSite,
                    inView = true,
                )
            c.mapMarked("overnight", listOf(mark))
            advanceUntilIdle()
            assertEquals(SearchScope.ThisArea, c.state.value.listedScope)
            assertEquals(
                listOf("8m Tile Site"),
                c.state.value.listed
                    .map { it.place.title },
            )

            // Raising vehicle length hides the only in-view base-map mark, so listedScope falls back to AreaFirst.
            vehicleLength = 9.0
            c.onVehicleChanged()
            assertEquals(SearchScope.AreaFirst, c.state.value.listedScope)
            assertEquals(
                listOf("Elsewhere 10m Stellplatz"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(1, c.state.value.hiddenTooShortCount)

            // Lowering vehicle length restores the in-view mark and returns listedScope to ThisArea.
            vehicleLength = 7.0
            c.onVehicleChanged()
            assertEquals(SearchScope.ThisArea, c.state.value.listedScope)
            assertEquals(
                listOf("8m Tile Site"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(0, c.state.value.hiddenTooShortCount)
        }

    @Test
    fun vehicleLengthChangingWhileOverpassAnswersUpdatesListAndMapTogether() =
        runTest {
            var vehicleLength: Double? = 5.0
            val bern =
                SearchArea(
                    GeoPoint(46.948, 7.447),
                    zoom = 13.0,
                    halfDiagonalMeters = 3_000.0,
                    view = GeoBox(7.40, 46.92, 7.50, 46.97),
                )
            val shortSite =
                OfflinePlace(
                    name = "6m Stellplatz",
                    osm = OsmId(OsmType.Node, 9801),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(46.948, 7.447),
                    facts = mapOf("tourism" to "caravan_site", "maxlength" to "6.0"),
                )
            val elsewhereSite =
                OfflinePlace(
                    name = "Elsewhere 10m Stellplatz",
                    osm = OsmId(OsmType.Node, 9802),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(46.990, 7.448),
                    facts = mapOf("tourism" to "caravan_site", "maxlength" to "10.0"),
                )
            val ioDelegate = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler)
            var flipLengthAfterIoBlock = false
            val switchingIo =
                object : kotlinx.coroutines.CoroutineDispatcher() {
                    override fun dispatch(
                        context: kotlin.coroutines.CoroutineContext,
                        block: kotlinx.coroutines.Runnable,
                    ) {
                        ioDelegate.dispatch(context) {
                            block.run()
                            if (flipLengthAfterIoBlock) {
                                flipLengthAfterIoBlock = false
                                vehicleLength = 9.0
                            }
                        }
                    }
                }
            val overpassGate = CompletableDeferred<Unit>()
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "p")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(), "k")

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> {
                        overpassGate.await()
                        return SourceAnswer.Answered(listOf(shortSite, elsewhereSite), "overpass")
                    }
                }
            val c =
                SearchController(
                    search,
                    InMemoryRecentSearchStore(),
                    this,
                    io = switchingIo,
                    vehicleLengthMeters = { vehicleLength },
                )

            c.startEditing()
            c.onQueryChange("overnight", bern)
            c.submit(bern)
            advanceTimeBy(1_000)
            runCurrent()
            assertEquals("overnight", c.state.value.resultsQuery)
            // Now photon/pinakes publishes have settled; flip vehicleLength right as Overpass's
            // publish finishes ranking preRanked on io and before _state.update reconciles marks.
            flipLengthAfterIoBlock = true
            overpassGate.complete(Unit)
            advanceUntilIdle()

            // Length changed to 9 m while publish ranked on io: both list and map must drop the 6 m site
            // and fall back to Elsewhere rather than showing a stale 6 m site from preRanked.
            assertEquals(
                listOf("Elsewhere 10m Stellplatz"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(SearchScope.AreaFirst, c.state.value.listedScope)
            assertEquals(1, c.state.value.hiddenTooShortCount)
            assertTrue(OsmId(OsmType.Node, 9801) in c.state.value.hiddenTooShortOsmIds)
        }

    @Test
    fun baseMapMarkWithoutLengthWhoseOverpassResultIsTooShortShowsElsewhereAfterMapMoves() =
        runTest {
            var vehicleLength: Double? = 5.0
            val bern =
                SearchArea(
                    GeoPoint(46.948, 7.447),
                    zoom = 13.0,
                    halfDiagonalMeters = 3_000.0,
                    view = GeoBox(7.40, 46.92, 7.50, 46.97),
                )
            val bernMoved =
                SearchArea(
                    GeoPoint(46.9485, 7.4475),
                    zoom = 13.0,
                    halfDiagonalMeters = 3_000.0,
                    view = GeoBox(7.40, 46.92, 7.50, 46.97),
                )
            val markOsm = OsmId(OsmType.Node, 9811)
            val elsewhereOsm = OsmId(OsmType.Node, 9812)
            val shortSite =
                OfflinePlace(
                    name = "6m Stellplatz",
                    osm = markOsm,
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(46.948, 7.447),
                    facts = mapOf("tourism" to "caravan_site", "maxlength" to "6.0"),
                )
            val elsewhereSite =
                OfflinePlace(
                    name = "Elsewhere 10m Stellplatz",
                    osm = elsewhereOsm,
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(46.990, 7.448),
                    facts = mapOf("tourism" to "caravan_site", "maxlength" to "10.0"),
                )
            var overpassGate: CompletableDeferred<Unit>? = CompletableDeferred()
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "p")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(), "k")

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> {
                        overpassGate?.await()
                        return SourceAnswer.Answered(listOf(shortSite, elsewhereSite), "overpass")
                    }
                }
            val c =
                SearchController(
                    search,
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                    vehicleLengthMeters = { vehicleLength },
                )

            c.startEditing()
            c.onQueryChange("overnight", bern)
            c.submit(bern)
            advanceTimeBy(1_000)
            runCurrent()
            assertEquals("overnight", c.state.value.resultsQuery)
            // Base-map tile mark has no maxlength (no offline pack); it arrives before Overpass answers.
            val markWithoutLength =
                SearchResult(
                    place = PlaceRef(markOsm.url, "6m Stellplatz", GeoPoint(46.948, 7.447), markOsm, PlaceSource.Map),
                    kind = PlaceKind.CaravanSite,
                    inView = true,
                )
            c.mapMarked("overnight", listOf(markWithoutLength))
            runCurrent()
            assertEquals(
                listOf(markOsm.url),
                c.state.value.marked
                    .map { it.place.uri },
            )

            // Overpass answers while vehicle is 5 m: 6m Stellplatz is now in ranked.results;
            // SearchState.listed deduplicates it by OSM id while marked keeps the mark until hidden.
            overpassGate?.complete(Unit)
            advanceUntilIdle()
            assertEquals(
                listOf("6m Stellplatz"),
                c.state.value.listed
                    .map { it.place.title },
            )

            // Vehicle grows to 8 m and the user moves the map before searching the moved area:
            // no stale fact-less mark remains to block Elsewhere fallback.
            vehicleLength = 8.0
            c.mapMovedByUser()
            c.onVehicleChanged()
            assertEquals(
                listOf("Elsewhere 10m Stellplatz"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(SearchScope.AreaFirst, c.state.value.listedScope)

            // Searching the moved area stays in This area with nothing listed (no stale mark, no outside fallback).
            overpassGate = null
            c.searchThisArea(bernMoved)
            advanceUntilIdle()
            assertEquals(
                emptyList<String>(),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(SearchScope.ThisArea, c.state.value.listedScope)
            assertEquals(1, c.state.value.hiddenTooShortCount)
            // Unpicking This area shows the elsewhere place without any stale fact-less mark.
            c.setScope(SearchScope.AreaFirst)
            assertEquals(
                listOf("Elsewhere 10m Stellplatz"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(SearchScope.AreaFirst, c.state.value.listedScope)

            // Same when vehicleLength is already 8 m before the fact-less mark arrives ahead of Overpass.
            val gate2 = CompletableDeferred<Unit>()
            overpassGate = gate2
            c.close()
            c.startEditing()
            c.onQueryChange("overnight", bernMoved)
            c.submit(bernMoved)
            advanceTimeBy(1_000)
            runCurrent()
            c.mapMarked("overnight", listOf(markWithoutLength))
            runCurrent()
            assertEquals(
                listOf(markOsm.url),
                c.state.value.marked
                    .map { it.place.uri },
            )

            gate2.complete(Unit)
            advanceUntilIdle()
            assertEquals(emptyList(), c.state.value.marked)
            assertEquals(
                listOf("Elsewhere 10m Stellplatz"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(SearchScope.AreaFirst, c.state.value.listedScope)
        }

    @Test
    fun cheapestToggleWithMapMoveKeepsAllTwentyPlacesInView() =
        runTest {
            val paris = GeoPoint(48.8566, 2.3522)
            val area = SearchArea(centre = paris, zoom = 14.0, halfDiagonalMeters = 2_000.0, view = GeoBox(2.32, 48.84, 2.38, 48.87))
            val frMeta =
                FuelCountryMeta(
                    country = "fr",
                    sourceName = "Prix des carburants",
                    sourceUrl = "https://www.prix-carburants.gouv.fr/",
                    rhythmHours = 24,
                    priceRhythmHours = 168,
                    fetchedAt = 1_798_326_000L,
                    sourceUpdatedAt = 1_798_325_800L,
                    stationCount = 20,
                    file = "fr.json.gz",
                    sha256 = "",
                )
            val overpassStations =
                (1..20).map { i ->
                    OfflinePlace(
                        osm = OsmId(OsmType.Node, 9900L + i),
                        name = "Station $i",
                        point = GeoPoint(48.8566 + i * 0.0005, 2.3522),
                        category = "Petrol station",
                        key = "amenity",
                        value = "fuel",
                        facts = mapOf("amenity" to "fuel"),
                    )
                }
            val fuelStations =
                (1..20).map { i ->
                    val price = if (i == 20) 1.50 else 1.80 + i * 0.01
                    FuelStation(
                        id = "f$i",
                        country = "fr",
                        lat = 48.8566 + i * 0.0005,
                        lon = 2.3522,
                        prices = listOf(FuelPriceEntry(FuelGrade.Diesel, price)),
                    )
                }
            val placeSearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "https://photon.example")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(), "https://pinakes.example")

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ) = SourceAnswer.Answered(overpassStations, "https://overpass.example")
                }
            val fuelLookup =
                object : FuelPriceLookup {
                    override suspend fun countriesForArea(area: SearchArea): List<String> = listOf("fr")

                    override suspend fun countriesForPoints(points: List<GeoPoint>): List<String> = emptyList()

                    override suspend fun loadCountries(countries: List<String>): FuelCountriesAnswer =
                        FuelCountriesAnswer(mapOf("fr" to LoadedFuelCountry(frMeta, fuelStations)))

                    override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? = null
                }
            val c =
                SearchController(
                    search = placeSearch,
                    recents = InMemoryRecentSearchStore(),
                    scope = this,
                    fuelPrices = fuelLookup,
                    io = UnconfinedTestDispatcher(testScheduler),
                )

            c.searchKind(SearchGridKind("Petrol stations"), area)
            advanceUntilIdle()
            val marks =
                overpassStations.map { s ->
                    val osm = s.osm!!
                    SearchResult(
                        place = PlaceRef(osm.url, s.name, s.point, osm, PlaceSource.Map),
                        kind = PlaceKind.Fuel,
                        inView = true,
                    )
                }
            c.mapMarked("Petrol stations", marks)
            runCurrent()

            val initialUris =
                c.state.value.listed
                    .map { it.place.uri }
            assertEquals(20, initialUris.size)
            assertEquals(overpassStations.map { it.osm!!.url }, initialUris)

            // Toggling Cheapest lifts Station 20 into ranked.results; moving the map drops markedArea.
            c.toggleCheapestFuel()
            assertEquals(
                "Station 20",
                c.state.value.listed
                    .first()
                    .place.title,
            )
            c.mapMovedByUser()

            // Toggling Cheapest off again must restore the exact same 20 rows, including Station 20.
            c.toggleCheapestFuel()
            assertEquals(
                initialUris,
                c.state.value.listed
                    .map { it.place.uri },
            )
        }

    @Test
    fun vehicleLengthRaisedAndLoweredWithMapMoveKeepsAllTwentyPlacesInView() =
        runTest {
            var vehicleLength: Double? = 5.0
            val bern =
                SearchArea(
                    GeoPoint(46.948, 7.447),
                    zoom = 13.0,
                    halfDiagonalMeters = 3_000.0,
                    view = GeoBox(7.40, 46.92, 7.50, 46.97),
                )
            val sites =
                (1..20).map { i ->
                    OfflinePlace(
                        name = "Overnight $i",
                        osm = OsmId(OsmType.Node, 9950L + i),
                        key = "tourism",
                        value = "caravan_site",
                        category = "Caravan site",
                        point = GeoPoint(46.948 + i * 0.0005, 7.447),
                        facts = mapOf("tourism" to "caravan_site", "maxlength" to if (i == 1) "6.0" else "10.0"),
                    )
                }
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "p")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(), "k")

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ) = SourceAnswer.Answered(sites, "overpass")
                }
            val c =
                SearchController(
                    search,
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                    vehicleLengthMeters = { vehicleLength },
                )

            c.startEditing()
            c.onQueryChange("overnight", bern)
            c.submit(bern)
            advanceUntilIdle()
            val marks =
                sites.map { s ->
                    val osm = s.osm!!
                    SearchResult(
                        place = PlaceRef(osm.url, s.name, s.point, osm, PlaceSource.Map),
                        kind = PlaceKind.CaravanSite,
                        inView = true,
                    )
                }
            c.mapMarked("overnight", marks)
            runCurrent()

            val initialRows =
                c.state.value.listed
                    .map { it.place.osm }
            assertEquals(20, initialRows.size)
            assertEquals(sites.map { it.osm }, initialRows)

            // Raising vehicle length hides Overnight 1 (6 m) and lifts Overnight 16 into ranked.results.
            vehicleLength = 8.0
            c.onVehicleChanged()
            val whileRaised = c.state.value.listed
            assertEquals(19, whileRaised.size)
            assertEquals(19, whileRaised.mapNotNull { it.place.osm }.toSet().size)
            c.mapMovedByUser()

            // Lowering vehicle length back to 5 m must restore all 20 rows, including Overnight 16.
            vehicleLength = 5.0
            c.onVehicleChanged()
            assertEquals(
                initialRows,
                c.state.value.listed
                    .map { it.place.osm },
            )
        }

    @Test
    fun searchStateListedDeduplicatesMarkedByOsmId() {
        val osm = OsmId(OsmType.Node, 9977L)
        val point = GeoPoint(46.948, 7.447)
        val pubkyRow =
            SearchResult(
                place = PlaceRef("https://pubky.example/p/site", "Site", point, osm, PlaceSource.Pinakes),
                kind = PlaceKind.CaravanSite,
                inView = true,
            )
        val mapMark =
            SearchResult(
                place = PlaceRef(osm.url, "Site", point, osm, PlaceSource.Map),
                kind = PlaceKind.CaravanSite,
                inView = true,
            )
        val s =
            SearchState(
                mode = SearchMode.Results,
                query = "overnight",
                resultsQuery = "overnight",
                results = listOf(pubkyRow),
                marked = listOf(mapMark),
                resultsViewKnown = true,
            )
        assertEquals(
            listOf("https://pubky.example/p/site"),
            s.listed.map { it.place.uri },
        )
    }

    private class GateIoDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        var holdDispatches = false
        var inIo = false
        var dispatches = 0
        var onAfterBlock: (() -> Unit)? = null
        val pending = ArrayDeque<Runnable>()

        override fun isDispatchNeeded(context: CoroutineContext): Boolean = holdDispatches || delegate.isDispatchNeeded(context)

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            dispatches++
            val wrapped =
                Runnable {
                    val prev = inIo
                    inIo = true
                    try {
                        block.run()
                    } finally {
                        inIo = prev
                    }
                    onAfterBlock?.invoke()
                }
            if (holdDispatches) {
                pending.addLast(wrapped)
            } else {
                delegate.dispatch(context, wrapped)
            }
        }

        fun drainAll() {
            holdDispatches = false
            while (pending.isNotEmpty()) {
                pending.removeFirst().run()
            }
        }
    }

    @Test
    fun publishReRanksOffMainThreadWhenScopeChangesDuringIoRanking() =
        runTest {
            CategoryPresets.ensureLoaded()
            CountryLanguages.ensureLoaded()
            val io = GateIoDispatcher(StandardTestDispatcher(testScheduler))
            val inViewPlace =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 88001L),
                    name = "Near Cafe",
                    point = GeoPoint(47.370, 8.540),
                    osmKey = "amenity",
                    osmValue = "cafe",
                    type = null,
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = "Zürich",
                    state = null,
                    country = "Switzerland",
                    rank = 0,
                )
            val farPlace =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 88002L),
                    name = "Far Cafe",
                    point = GeoPoint(47.500, 8.700),
                    osmKey = "amenity",
                    osmValue = "cafe",
                    type = null,
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = "Winterthur",
                    state = null,
                    country = "Switzerland",
                    rank = 0,
                )
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(
                        if (within != null) listOf(inViewPlace) else listOf(inViewPlace, farPlace),
                        "p",
                    )

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> {
                        delay(200)
                        return SourceAnswer.Answered(PinakesAnswer(), "k")
                    }
                }
            var afterPause = false
            var rankedOutsideIo = false
            val c =
                SearchController(
                    search = search,
                    recents = InMemoryRecentSearchStore(),
                    scope = this,
                    preferredFuel = {
                        if (afterPause && !io.inIo) rankedOutsideIo = true
                        null
                    },
                    io = io,
                )

            c.startEditing()
            c.onQueryChange("cafe", area)
            io.holdDispatches = true
            c.submit(area)
            advanceTimeBy(SearchController.DEBOUNCE)
            runCurrent()
            assertTrue(io.pending.isNotEmpty())

            c.setScope(SearchScope.Everywhere)
            afterPause = true
            io.drainAll()
            advanceUntilIdle()

            assertFalse(rankedOutsideIo, "publish re-ranked synchronously on Main instead of io")
            assertEquals(SearchScope.Everywhere, c.state.value.scope)
            assertTrue(
                c.state.value.listed
                    .any { it.place.name == "Far Cafe" },
            )
        }

    @Test
    fun publishReRanksOffMainThreadWhenVehicleLengthAndMarksChangeDuringIoRanking() =
        runTest {
            CategoryPresets.ensureLoaded()
            CountryLanguages.ensureLoaded()
            val io = GateIoDispatcher(StandardTestDispatcher(testScheduler))
            val bern =
                SearchArea(
                    GeoPoint(46.948, 7.447),
                    zoom = 13.0,
                    halfDiagonalMeters = 3_000.0,
                    view = GeoBox(7.40, 46.92, 7.50, 46.97),
                )
            val shortSite =
                OfflinePlace(
                    name = "Short Site",
                    osm = OsmId(OsmType.Node, 88011L),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(46.9485, 7.4475),
                    facts = mapOf("tourism" to "caravan_site", "maxlength" to "6.0"),
                )
            val longSite =
                OfflinePlace(
                    name = "Long Site",
                    osm = OsmId(OsmType.Node, 88012L),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(46.9490, 7.4480),
                    facts = mapOf("tourism" to "caravan_site", "maxlength" to "10.0"),
                )
            val markSite =
                SearchResult(
                    place =
                        PlaceRef(
                            uri = OsmId(OsmType.Node, 88013L).url,
                            name = "Marked Site",
                            point = GeoPoint(46.9495, 7.4485),
                            osm = OsmId(OsmType.Node, 88013L),
                            source = PlaceSource.Map,
                        ),
                    kind = PlaceKind.CaravanSite,
                    inView = true,
                )
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "p")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> {
                        delay(200)
                        return SourceAnswer.Answered(PinakesAnswer(), "k")
                    }

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ) = SourceAnswer.Answered(listOf(shortSite, longSite), "overpass")
                }
            var vehicleLength: Double? = 5.0
            var afterPause = false
            var rankedOutsideIo = false
            val c =
                SearchController(
                    search = search,
                    recents = InMemoryRecentSearchStore(),
                    scope = this,
                    preferredFuel = {
                        if (afterPause && !io.inIo) rankedOutsideIo = true
                        null
                    },
                    io = io,
                    vehicleLengthMeters = { vehicleLength },
                )

            c.startEditing()
            c.onQueryChange("overnight", bern)
            io.holdDispatches = true
            c.submit(bern)
            advanceTimeBy(SearchController.DEBOUNCE)
            runCurrent()
            assertTrue(io.pending.isNotEmpty())

            // Change vehicle length before the first publish commits (shown == null).
            vehicleLength = 8.0
            afterPause = true
            io.drainAll()
            runCurrent()

            assertFalse(rankedOutsideIo, "publish re-ranked on Main after vehicle length change")
            assertEquals(
                listOf("Long Site"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(1, c.state.value.hiddenTooShortCount)

            // Hold the delayed Pinakes publish and add map marks while io runs.
            afterPause = false
            io.holdDispatches = true
            advanceTimeBy(200)
            runCurrent()
            assertTrue(io.pending.isNotEmpty())

            c.mapMarked("overnight", listOf(markSite))
            afterPause = true
            io.drainAll()
            advanceUntilIdle()

            assertFalse(rankedOutsideIo, "publish re-ranked on Main after mapMarked")
            assertTrue(c.state.value.marksRead)
            assertEquals(
                listOf("Long Site", "Marked Site"),
                c.state.value.listed
                    .map { it.place.title },
            )
        }

    @Test
    fun publishReRanksOffMainThreadWhenFiltersChangeDuringIoRanking() =
        runTest {
            CategoryPresets.ensureLoaded()
            CountryLanguages.ensureLoaded()
            val io = GateIoDispatcher(StandardTestDispatcher(testScheduler))
            val type2Bay =
                OfflinePlace(
                    name = "Type2 Only Bay",
                    osm = OsmId(OsmType.Node, 88021L),
                    key = "amenity",
                    value = "charging_station",
                    category = "Charging station",
                    point = GeoPoint(47.371, 8.541),
                    facts = mapOf("amenity" to "charging_station", "socket:type2" to "2"),
                )
            val ccsBay =
                OfflinePlace(
                    name = "CCS Bay",
                    osm = OsmId(OsmType.Node, 88022L),
                    key = "amenity",
                    value = "charging_station",
                    category = "Charging station",
                    point = GeoPoint(47.372, 8.542),
                    facts = mapOf("amenity" to "charging_station", "socket:type2_combo" to "2"),
                )
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "p")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> {
                        delay(200)
                        return SourceAnswer.Answered(PinakesAnswer(), "k")
                    }

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ) = SourceAnswer.Answered(listOf(type2Bay, ccsBay), "overpass")
                }
            var afterPause = false
            var rankedOutsideIo = false
            val c =
                SearchController(
                    search = search,
                    recents = InMemoryRecentSearchStore(),
                    scope = this,
                    defaultChargerPlug = { "type2_combo" },
                    preferredFuel = {
                        if (afterPause && !io.inIo) rankedOutsideIo = true
                        null
                    },
                    io = io,
                )

            c.startEditing()
            c.onQueryChange("charging", area)
            c.submit(area)
            advanceTimeBy(SearchController.DEBOUNCE)
            runCurrent()
            assertEquals(
                listOf("CCS Bay"),
                c.state.value.listed
                    .map { it.place.title },
            )

            io.holdDispatches = true
            advanceTimeBy(200)
            runCurrent()
            assertTrue(io.pending.isNotEmpty())

            c.setChargerPlug(null)
            afterPause = true
            io.drainAll()
            advanceUntilIdle()

            assertFalse(rankedOutsideIo, "publish re-ranked on Main after filter change")
            assertNull(c.state.value.filters.chargerPlug)
            assertEquals(
                setOf("Type2 Only Bay", "CCS Bay"),
                c.state.value.listed
                    .map { it.place.title }
                    .toSet(),
            )
        }

    @Test
    fun publishRefusesAbaStateAndKeepsShownResultsSyncedWithLiveState() =
        runTest {
            CategoryPresets.ensureLoaded()
            CountryLanguages.ensureLoaded()
            val io = GateIoDispatcher(StandardTestDispatcher(testScheduler))
            val type2Bay =
                OfflinePlace(
                    name = "Type2 Only Bay",
                    osm = OsmId(OsmType.Node, 88025L),
                    key = "amenity",
                    value = "charging_station",
                    category = "Charging station",
                    point = GeoPoint(47.371, 8.541),
                    facts = mapOf("amenity" to "charging_station", "socket:type2" to "2"),
                )
            val ccsBay =
                OfflinePlace(
                    name = "CCS Bay",
                    osm = OsmId(OsmType.Node, 88026L),
                    key = "amenity",
                    value = "charging_station",
                    category = "Charging station",
                    point = GeoPoint(47.372, 8.542),
                    facts = mapOf("amenity" to "charging_station", "socket:type2_combo" to "2"),
                )
            val chargerGate = CompletableDeferred<Unit>()
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "p")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Answered(PinakesAnswer(), "k")

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ) = SourceAnswer.Answered(listOf(type2Bay, ccsBay), "overpass")
                }
            val chargerLookup =
                object : ChargerStatusLookup {
                    override suspend fun touchesSupportedCountry(area: SearchArea) = true

                    override suspend fun touchesSupportedCountry(points: List<GeoPoint>) = true

                    override suspend fun loadIndexForArea(area: SearchArea): ChargerStatusLoadResult {
                        chargerGate.await()
                        return ChargerStatusLoadResult(
                            index =
                                ChargerStatusIndex(
                                    stations = emptyList(),
                                    fetchedAtMs = 0L,
                                    sourceName = "NDW",
                                    sourceUrl = "https://ndw.example",
                                ),
                        )
                    }

                    override suspend fun loadIndexForPoints(points: List<GeoPoint>) = ChargerStatusLoadResult()

                    override suspend fun lookupForPlace(
                        place: PlaceRef,
                        facts: Map<String, String>?,
                    ): LiveChargerStatus? = null
                }
            val c =
                SearchController(
                    search = search,
                    recents = InMemoryRecentSearchStore(),
                    scope = this,
                    chargerStatus = chargerLookup,
                    io = io,
                )

            c.searchKind(SearchGridKind("Charging stations"), area)
            runCurrent()
            // Establish fittedQuery on state so an ABA plug toggle returns to an equal SearchState with a new List instance.
            c.setChargerPlug("type2_combo")
            c.setChargerPlug(null)
            val beforeAbaState = c.state.value
            val beforeAbaResults = beforeAbaState.results
            assertEquals(setOf("Type2 Only Bay", "CCS Bay"), beforeAbaState.listed.map { it.place.title }.toSet())

            io.holdDispatches = true
            chargerGate.complete(Unit)
            runCurrent()
            assertTrue(io.pending.isNotEmpty())

            // Toggle charger plug away and back while io runs: state equals beforeAbaState, but results is a fresh List.
            c.setChargerPlug("type2_combo")
            c.setChargerPlug(null)
            val afterAbaState = c.state.value
            assertEquals(beforeAbaState, afterAbaState)
            assertTrue(afterAbaState.results !== beforeAbaResults)

            io.drainAll()
            advanceUntilIdle()

            // Filtering immediately after publish must still re-rank because shown.results === state.value.results.
            c.setChargerPlug("type2_combo")
            assertEquals(
                listOf("CCS Bay"),
                c.state.value.listed
                    .map { it.place.title },
            )
        }

    @Test
    fun publishCommitsAfterRepeatedCasContentionAndIgnoresChangedQuery() =
        runTest {
            CategoryPresets.ensureLoaded()
            CountryLanguages.ensureLoaded()
            val io = GateIoDispatcher(StandardTestDispatcher(testScheduler))
            val viewedArea =
                SearchArea(
                    GeoPoint(47.370, 8.540),
                    zoom = 14.0,
                    halfDiagonalMeters = 2_000.0,
                    view = GeoBox(8.50, 47.35, 8.58, 47.40),
                )
            val nearCafe =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 88031L),
                    name = "Near Cafe",
                    point = GeoPoint(47.370, 8.540),
                    osmKey = "amenity",
                    osmValue = "cafe",
                    type = null,
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = "Zürich",
                    state = null,
                    country = "Switzerland",
                    rank = 0,
                )
            val farCafe =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 88032L),
                    name = "Far Cafe",
                    point = GeoPoint(47.500, 8.700),
                    osmKey = "amenity",
                    osmValue = "cafe",
                    type = null,
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = "Winterthur",
                    state = null,
                    country = "Switzerland",
                    rank = 0,
                )
            val nearFuel =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 88035L),
                    name = "Near Fuel",
                    point = GeoPoint(47.370, 8.540),
                    osmKey = "amenity",
                    osmValue = "fuel",
                    type = null,
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = "Zürich",
                    state = null,
                    country = "Switzerland",
                    rank = 0,
                )
            val nearBakery =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 88033L),
                    name = "Fresh Bakery",
                    point = GeoPoint(47.371, 8.541),
                    osmKey = "shop",
                    osmValue = "bakery",
                    type = null,
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = "Zürich",
                    state = null,
                    country = "Switzerland",
                    rank = 0,
                )
            val farBakery =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 88034L),
                    name = "Far Bakery",
                    point = GeoPoint(47.510, 8.710),
                    osmKey = "shop",
                    osmValue = "bakery",
                    type = null,
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = "Winterthur",
                    state = null,
                    country = "Switzerland",
                    rank = 0,
                )
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ): SourceAnswer<List<PhotonPlace>> {
                        if (within != null) delay(500)
                        val rows =
                            when {
                                query.contains("bakery", ignoreCase = true) -> {
                                    if (within != null) listOf(nearBakery) else listOf(nearBakery, farBakery)
                                }

                                query.contains("fuel", ignoreCase = true) -> {
                                    listOf(nearFuel)
                                }

                                else -> {
                                    if (within != null) listOf(nearCafe) else listOf(nearCafe, farCafe)
                                }
                            }
                        return SourceAnswer.Answered(rows, "p")
                    }

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> {
                        delay(500)
                        return SourceAnswer.Unreachable
                    }

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> {
                        delay(500)
                        return SourceAnswer.Answered(PinakesAnswer(), "k")
                    }
                }
            var contentionLeft = SearchController.MAX_PUBLISH_ATTEMPTS
            var moves = 0
            var rankedCalls = 0
            var mainCallsAfterAllRetries = 0
            var changeQueryOnFallback = false
            lateinit var c: SearchController
            io.onAfterBlock = {
                if (contentionLeft > 0) {
                    contentionLeft--
                    c.mapMoved(++moves)
                }
            }
            c =
                SearchController(
                    search = search,
                    recents = InMemoryRecentSearchStore(),
                    scope = this,
                    preferredFuel = {
                        if (io.inIo) {
                            rankedCalls++
                        } else if (changeQueryOnFallback && io.dispatches >= SearchController.MAX_PUBLISH_ATTEMPTS) {
                            mainCallsAfterAllRetries++
                            if (mainCallsAfterAllRetries == 2) {
                                c.onQueryChange("bakery", viewedArea)
                            }
                        }
                        null
                    },
                    io = io,
                )

            // Exhaust all MAX_PUBLISH_ATTEMPTS CAS retries on the first publish and verify fallback commit + shown sync.
            c.startEditing()
            c.onQueryChange("cafe", viewedArea)
            c.submit(viewedArea)
            advanceTimeBy(SearchController.DEBOUNCE)
            runCurrent()

            assertEquals(0, contentionLeft)
            assertEquals(SearchController.MAX_PUBLISH_ATTEMPTS, io.dispatches)
            assertEquals(SearchController.MAX_PUBLISH_ATTEMPTS, moves)
            assertEquals(SearchController.MAX_PUBLISH_ATTEMPTS, c.state.value.mapMovedFor)
            // Only the first attempt ranks; non-ranking CAS retries and the fallback reuse cachedRanked.
            assertEquals(2, rankedCalls)
            assertEquals(SourceState.Loading, c.state.value.photon)
            assertEquals(
                listOf("Near Cafe"),
                c.state.value.listed
                    .map { it.place.title },
            )

            // setScope must work immediately after the fallback commit (shown.results === state.results).
            c.setScope(SearchScope.Everywhere)
            assertEquals(SearchScope.Everywhere, c.state.value.scope)
            assertEquals(
                setOf("Near Cafe", "Far Cafe"),
                c.state.value.listed
                    .map { it.place.title }
                    .toSet(),
            )
            advanceUntilIdle()

            // Query change occurring during the fallback _state.update retry resets listed = null and ignores stale Shown.
            c.setScope(SearchScope.AreaFirst)
            io.dispatches = 0
            contentionLeft = SearchController.MAX_PUBLISH_ATTEMPTS
            changeQueryOnFallback = true
            c.onQueryChange("fuel", viewedArea)
            c.submit(viewedArea)
            advanceTimeBy(SearchController.DEBOUNCE)
            runCurrent()
            changeQueryOnFallback = false
            advanceUntilIdle()

            assertEquals(0, contentionLeft)
            assertTrue(mainCallsAfterAllRetries >= 2)
            assertEquals("bakery", c.state.value.resultsQuery)
            assertEquals(
                listOf("Fresh Bakery"),
                c.state.value.listed
                    .map { it.place.title },
            )
            c.setScope(SearchScope.Everywhere)
            assertEquals(
                setOf("Fresh Bakery", "Far Bakery"),
                c.state.value.listed
                    .map { it.place.title }
                    .toSet(),
            )
        }

    @Test
    fun overnightFilterChipsToggleLocallySuppressTileMarksAndFallBackToElsewhere() =
        runTest {
            val view = GeoBox(west = 9.95, south = 48.38, east = 10.05, north = 48.42)
            val area = SearchArea(centre = GeoPoint(48.40, 10.00), zoom = 14.0, halfDiagonalMeters = 4_000.0, view = view)
            val paidInView =
                OfflinePlace(
                    name = "Paid Camp In View",
                    osm = OsmId(OsmType.Node, 8801),
                    key = "tourism",
                    value = "camp_site",
                    category = "Campsite",
                    point = GeoPoint(48.401, 10.001),
                    facts =
                        mapOf(
                            "tourism" to "camp_site",
                            "fee" to "yes",
                            "power_supply" to "yes",
                            "seasonal" to "summer",
                        ),
                )
            val freeElsewhere =
                OfflinePlace(
                    name = "Free Stellplatz Nearby",
                    osm = OsmId(OsmType.Node, 8802),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(48.45, 10.00),
                    facts =
                        mapOf(
                            "tourism" to "caravan_site",
                            "fee" to "no",
                            "water_point" to "yes",
                            "sanitary_dump_station" to "yes",
                            "opening_hours" to "24/7",
                        ),
                )
            val fake =
                FakeSearch().apply {
                    photonDown = true
                    viewDown = true
                    pinakesEmpty = true
                    overpassResult = SourceAnswer.Answered(listOf(paidInView, freeElsewhere), "overpass")
                }
            val winterClock = PlaceClock(LocalDateTime(2026, 1, 15, 12, 0).toInstant(TimeZone.UTC), TimeZone.UTC)
            val c =
                SearchController(
                    fake,
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                    clock = { winterClock },
                )
            c.startEditing()
            c.onQueryChange("overnight", area)
            c.submit(area)
            advanceUntilIdle()

            // Base-map tile badge in view is listed while no overnight filter is active.
            val tileMark =
                SearchResult(
                    place =
                        PlaceRef(
                            uri = "osm:node/8899",
                            name = "Tile Caravan Site",
                            point = GeoPoint(48.402, 10.002),
                            osm = OsmId(OsmType.Node, 8899),
                            source = PlaceSource.Map,
                            category = "Caravan site",
                        ),
                    kind = PlaceKind.CaravanSite,
                )
            c.mapMarked("overnight", listOf(tileMark))
            assertTrue(c.state.value.offersOvernightFilter)
            assertTrue(c.state.value.offersNoCampsitesFilter)
            assertNotNull(c.state.value.categoryOnMap)
            assertEquals(
                listOf("Paid Camp In View", "Tile Caravan Site"),
                c.state.value.listed
                    .map { it.place.title },
            )

            // Toggling Free filters locally (no extra Overpass query), suppresses tile marks, and falls back to Elsewhere.
            val queriesBefore = fake.overpassQueries.size
            c.toggleOvernightFilter(OvernightFilter.Free)
            assertEquals(queriesBefore, fake.overpassQueries.size)
            assertNull(c.state.value.categoryOnMap)
            assertEquals(SearchScope.AreaFirst, c.state.value.listedScope)
            assertEquals(
                listOf("Free Stellplatz Nearby"),
                c.state.value.listed
                    .map { it.place.title },
            )

            // Combining Free + Open now + No campsites keeps the 24/7 free caravan site; adding Power clears it.
            c.toggleOvernightFilter(OvernightFilter.OpenNow)
            c.toggleOvernightFilter(OvernightFilter.NoCampsites)
            assertEquals(
                listOf("Free Stellplatz Nearby"),
                c.state.value.listed
                    .map { it.place.title },
            )
            c.toggleOvernightFilter(OvernightFilter.Power)
            assertEquals(emptyList(), c.state.value.listed)

            // Clearing all overnight filters restores tile marks and categoryOnMap without re-querying Overpass.
            c.toggleOvernightFilter(OvernightFilter.Free)
            c.toggleOvernightFilter(OvernightFilter.OpenNow)
            c.toggleOvernightFilter(OvernightFilter.NoCampsites)
            c.toggleOvernightFilter(OvernightFilter.Power)
            assertFalse(c.state.value.filters.hasOvernightFilter)
            assertNotNull(c.state.value.categoryOnMap)
            assertEquals(
                listOf("Paid Camp In View", "Tile Caravan Site"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(queriesBefore, fake.overpassQueries.size)

            // Changing the query clears overnight filters.
            c.onQueryChange("cafe", area)
            assertFalse(c.state.value.filters.hasOvernightFilter)
        }

    @Test
    fun campsiteSearchOmitsNoCampsitesChipWhileOvernightWorksOfflineInWinter() =
        runTest {
            val view = GeoBox(west = 9.95, south = 48.38, east = 10.05, north = 48.42)
            val area = SearchArea(centre = GeoPoint(48.40, 10.00), zoom = 14.0, halfDiagonalMeters = 4_000.0, view = view)
            val winterCamp =
                OfflinePlace(
                    name = "Winter Camp",
                    osm = OsmId(OsmType.Node, 8901),
                    key = "tourism",
                    value = "camp_site",
                    category = "Campsite",
                    point = GeoPoint(48.401, 10.001),
                    facts = mapOf("tourism" to "camp_site", "seasonal" to "no", "fee" to "no"),
                )
            val summerOnlyCamp =
                OfflinePlace(
                    name = "Summer Only Camp",
                    osm = OsmId(OsmType.Node, 8902),
                    key = "tourism",
                    value = "camp_site",
                    category = "Campsite",
                    point = GeoPoint(48.402, 10.002),
                    facts = mapOf("tourism" to "camp_site", "seasonal" to "summer", "fee" to "no"),
                )
            val fake =
                FakeSearch().apply {
                    photonDown = true
                    viewDown = true
                    pinakesDown = true
                    overpassResult = SourceAnswer.Unreachable
                }
            val offline =
                object : OfflinePlaceSearch {
                    override suspend fun search(
                        query: String,
                        area: SearchArea,
                    ) = emptyList<OfflinePlace>()

                    override suspend fun searchCategory(
                        tags: List<OsmTag>,
                        area: SearchArea,
                        requiredFacts: Map<String, Set<String>>,
                    ) = listOf(winterCamp, summerOnlyCamp)
                }
            val winterClock = PlaceClock(LocalDateTime(2026, 1, 15, 12, 0).toInstant(TimeZone.UTC), TimeZone.UTC)
            val c =
                SearchController(
                    search = fake,
                    recents = InMemoryRecentSearchStore(),
                    scope = this,
                    offline = offline,
                    io = UnconfinedTestDispatcher(testScheduler),
                    clock = { winterClock },
                )

            c.startEditing()
            c.onQueryChange("campsite", area)
            c.submit(area)
            advanceUntilIdle()
            assertTrue(c.state.value.offersOvernightFilter)
            assertFalse(c.state.value.offersNoCampsitesFilter)

            c.toggleOvernightFilter(OvernightFilter.OpenNow)
            assertEquals(
                listOf("Winter Camp"),
                c.state.value.listed
                    .map { it.place.title },
            )
        }

    @Test
    fun overnightFilterChipsStayHiddenForNonOvernightCategoriesAndMixedTextSearches() =
        runTest {
            val view = GeoBox(west = 9.95, south = 48.38, east = 10.05, north = 48.42)
            val area = SearchArea(centre = GeoPoint(48.40, 10.00), zoom = 14.0, halfDiagonalMeters = 4_000.0, view = view)
            val camp =
                OfflinePlace(
                    name = "Donau Camp",
                    osm = OsmId(OsmType.Node, 8911),
                    key = "tourism",
                    value = "camp_site",
                    category = "Campsite",
                    point = GeoPoint(48.401, 10.001),
                    facts = mapOf("tourism" to "camp_site", "fee" to "no"),
                )
            val parkingWithMotorhome =
                OfflinePlace(
                    name = "Parkplatz Donau",
                    osm = OsmId(OsmType.Node, 8912),
                    key = "amenity",
                    value = "parking",
                    category = "Parking",
                    point = GeoPoint(48.402, 10.002),
                    facts = mapOf("amenity" to "parking", "motorhome" to "yes"),
                )
            val townUlm =
                PhotonPlace(
                    osm = OsmId(OsmType.Relation, 8913),
                    name = "Ulm",
                    point = GeoPoint(48.400, 10.000),
                    osmKey = "place",
                    osmValue = "city",
                    type = "city",
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = "Ulm",
                    state = null,
                    country = "Germany",
                    rank = 0,
                )
            val campPhoton =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 8911),
                    name = "Donau Camp",
                    point = GeoPoint(48.401, 10.001),
                    osmKey = "tourism",
                    osmValue = "camp_site",
                    type = "camp_site",
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = "Ulm",
                    state = null,
                    country = "Germany",
                    rank = 1,
                )
            val fake =
                FakeSearch().apply {
                    viewDown = true
                    pinakesEmpty = true
                    overpassResult = SourceAnswer.Answered(listOf(parkingWithMotorhome, camp), "overpass")
                }
            val c =
                SearchController(
                    fake,
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                )

            // Non-overnight category ("parking") with an incidental campsite or motorhome parking must NOT offer overnight chips.
            fake.photonEmpty = true
            c.startEditing()
            c.onQueryChange("parking", area)
            c.submit(area)
            advanceUntilIdle()
            assertFalse(c.state.value.offersOvernightFilter)

            // Free-text town search ("Ulm") returning Ulm + 1 campsite must NOT offer overnight chips.
            fake.photonEmpty = false
            fake.photonPlaces = listOf(townUlm, campPhoton)
            c.startEditing()
            c.onQueryChange("Ulm", area)
            c.submit(area)
            advanceUntilIdle()
            assertFalse(c.state.value.offersOvernightFilter)

            // Free-text search whose shown results are ALL overnight sites offers overnight chips and keeps them when empty.
            fake.photonPlaces = listOf(campPhoton)
            c.startEditing()
            c.onQueryChange("Donau Camp", area)
            c.submit(area)
            advanceUntilIdle()
            assertTrue(c.state.value.offersOvernightFilter)

            c.toggleOvernightFilter(OvernightFilter.Power)
            assertEquals(emptyList(), c.state.value.listed)
            assertTrue(c.state.value.offersOvernightFilter)
        }

    /**
     * A text search whose results are all sites tagged with both kinds in a `;` list
     * (`tourism=caravan_site;camp_site`) offers the overnight chips, as one tagged `caravan_site` or `camp_site`
     * alone does; before, only the whole value was compared, so such sites did not count as overnight sites.
     */
    @Test
    fun aTextSearchWhoseSitesAreCaravanAndCampSitesInASemicolonListOffersTheOvernightChips() =
        runTest {
            search.photonDown = true
            search.pinakesDown = true
            search.viewDown = true
            val cities =
                listOf(
                    // Tokyo (Japanese names), Nairobi and São Paulo.
                    Triple("キャンプ", GeoPoint(35.681, 139.767), listOf("若洲キャンプ場", "キャンプ村")),
                    Triple("camp", GeoPoint(-1.286, 36.817), listOf("Nairobi Camp", "Karen Camp")),
                    Triple("camping", GeoPoint(-23.55, -46.633), listOf("Camping Paulista", "Camping Serra")),
                )
            for ((query, centre, names) in cities) {
                val here =
                    SearchArea(
                        centre = centre,
                        zoom = 13.0,
                        halfDiagonalMeters = 3_000.0,
                        view = GeoBox(centre.lon - 0.03, centre.lat - 0.02, centre.lon + 0.03, centre.lat + 0.02),
                    )
                offlinePlaces =
                    names.mapIndexed { i, name ->
                        val value = if (i == 0) "caravan_site;camp_site" else " Camp_Site ; caravan_site"
                        OfflinePlace(
                            name = name,
                            osm = OsmId(OsmType.Way, 7681L + i),
                            key = "tourism",
                            value = value,
                            category = categoryOf("tourism", value, null),
                            point = GeoPoint(centre.lat + 0.001 * (i + 1), centre.lon),
                            facts = mapOf("tourism" to value),
                        )
                    }
                val c = controller()
                c.startEditing()
                c.onQueryChange(query, here)
                c.submit(here)
                advanceUntilIdle()
                val listed =
                    c.state.value.listed
                        .map { it.place.title }
                        .toSet()
                assertEquals(names.toSet(), listed, query)
                assertTrue(c.state.value.offersOvernightFilter, query)
            }
        }

    @Test
    fun switchingToEventsOrTagFilterClearsActiveOvernightFilter() =
        runTest {
            val view = GeoBox(west = 9.95, south = 48.38, east = 10.05, north = 48.42)
            val area = SearchArea(centre = GeoPoint(48.40, 10.00), zoom = 14.0, halfDiagonalMeters = 4_000.0, view = view)
            val freeCamp =
                OfflinePlace(
                    name = "Free Camp",
                    osm = OsmId(OsmType.Node, 8921),
                    key = "tourism",
                    value = "camp_site",
                    category = "Campsite",
                    point = GeoPoint(48.401, 10.001),
                    facts = mapOf("tourism" to "camp_site", "fee" to "no"),
                )
            val schober = Fixtures.pinakes("conditorei-schober").single()
            val cupping = Fixtures.pinakes("events-zurich").first()
            val fake =
                FakeSearch().apply {
                    photonDown = true
                    viewDown = true
                    overpassResult = SourceAnswer.Answered(listOf(freeCamp), "overpass")
                    pinakesResponder = { _, _, filters ->
                        val items =
                            when {
                                filters.type == SearchTypeFilter.Events -> listOf(cupping)
                                "coffee" in filters.tags -> listOf(schober)
                                else -> listOf(schober, cupping)
                            }
                        PinakesAnswer(
                            items = items,
                            tagFacets = listOf(PinakesTagFacet("coffee", 2)),
                        )
                    }
                }
            val c =
                SearchController(
                    fake,
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                )

            c.startEditing()
            c.onQueryChange("overnight", area)
            c.submit(area)
            advanceUntilIdle()
            c.toggleOvernightFilter(OvernightFilter.Free)
            assertTrue(c.state.value.filters.hasOvernightFilter)

            // Switching to Events clears the active overnight filter and keeps the event visible.
            c.setTypeFilter(SearchTypeFilter.Events)
            advanceUntilIdle()
            assertFalse(c.state.value.filters.hasOvernightFilter)
            assertFalse(c.state.value.offersOvernightFilter)
            assertEquals(
                listOf(cupping.name),
                c.state.value.listed
                    .map { it.place.title },
            )

            // Re-run overnight + Free, then switch to a #tag chip -> overnight filter clears and tagged place shows.
            c.setTypeFilter(null)
            advanceUntilIdle()
            c.toggleOvernightFilter(OvernightFilter.Free)
            assertTrue(c.state.value.filters.hasOvernightFilter)
            c.toggleTagFilter("coffee")
            advanceUntilIdle()
            assertFalse(c.state.value.filters.hasOvernightFilter)
            assertFalse(c.state.value.offersOvernightFilter)
            assertEquals(
                listOf(schober.name),
                c.state.value.listed
                    .map { it.place.title },
            )
        }

    @Test
    fun togglingOpenNowLoadsTimeZonesAndReFiltersPlacesInOtherZones() =
        runTest {
            val tokyo = GeoPoint(35.6762, 139.6503)
            val area = SearchArea(centre = tokyo, zoom = 14.0, halfDiagonalMeters = 2_000.0)
            val tokyoSite =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 8931),
                    name = "Tokyo RV Stop",
                    point = tokyo,
                    osmKey = "tourism",
                    osmValue = "caravan_site",
                    type = "caravan_site",
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = "Tokyo",
                    state = null,
                    country = "Japan",
                    rank = 0,
                )
            val fake =
                FakeSearch().apply {
                    viewDown = true
                    pinakesEmpty = true
                    photonPlaces = listOf(tokyoSite)
                }
            keptHours = mapOf(OsmId(OsmType.Node, 8931) to "Mo-Fr 09:00-17:00")
            val zurichZone = TimeZone.of("Europe/Zurich")
            val tokyoZone = TimeZone.of("Asia/Tokyo")
            // Monday 14:00 CET = 22:00 JST (open in phone zone, closed in Tokyo!).
            val instant = LocalDateTime(2026, 1, 12, 14, 0).toInstant(zurichZone)
            val fakeZonesVersion = MutableStateFlow(0)
            val ensureGate = CompletableDeferred<Unit>()
            var ensureCalls = 0
            val c =
                SearchController(
                    search = fake,
                    recents = InMemoryRecentSearchStore(),
                    scope = this,
                    hours = hours,
                    io = UnconfinedTestDispatcher(testScheduler),
                    clock = {
                        PlaceClock(instant, zurichZone, zonesVersion = fakeZonesVersion.value).apply {
                            zoneLookup = { if (fakeZonesVersion.value == 0) null else tokyoZone }
                        }
                    },
                    zonesVersion = fakeZonesVersion,
                    ensureTimeZonesLoaded = {
                        ensureCalls++
                        ensureGate.await()
                        fakeZonesVersion.value = 1
                    },
                )

            // Free-text query (category == null) did not load time zones during run().
            c.startEditing()
            c.onQueryChange("Tokyo RV Stop", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(0, ensureCalls)
            assertTrue(c.state.value.offersOvernightFilter)

            // Toggling Open now starts loading time zones; once loaded, Tokyo RV Stop is re-filtered out.
            c.toggleOvernightFilter(OvernightFilter.OpenNow)
            runCurrent()
            assertEquals(1, ensureCalls)
            assertEquals(
                listOf("Tokyo RV Stop"),
                c.state.value.listed
                    .map { it.place.title },
            )

            ensureGate.complete(Unit)
            advanceUntilIdle()
            assertEquals(emptyList(), c.state.value.listed)
        }

    @Test
    fun searchOvernightStartsDedicatedOvernightViewTracksFocusAndClearsOnExitOrEdit() =
        runTest {
            val bern =
                SearchArea(
                    GeoPoint(46.948, 7.447),
                    zoom = 13.0,
                    halfDiagonalMeters = 3_000.0,
                    view = GeoBox(7.40, 46.92, 7.50, 46.97),
                )
            val osm1 = OsmId(OsmType.Node, 88101)
            val osm2 = OsmId(OsmType.Node, 88102)
            val site1 =
                OfflinePlace(
                    name = "Aare Stellplatz",
                    osm = osm1,
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(46.949, 7.448),
                    facts = mapOf("tourism" to "caravan_site", "fee" to "no"),
                )
            val site2 =
                OfflinePlace(
                    name = "Gurzelen Camp",
                    osm = osm2,
                    key = "tourism",
                    value = "camp_site",
                    category = "Campsite",
                    point = GeoPoint(46.950, 7.450),
                    facts = mapOf("tourism" to "camp_site", "fee" to "yes", "charge" to "15 EUR"),
                )
            val search =
                FakeSearch().apply {
                    photonEmpty = true
                    viewDown = true
                    pinakesEmpty = true
                    overpassResult = SourceAnswer.Answered(listOf(site1, site2), "overpass")
                }
            val recents = InMemoryRecentSearchStore()
            val c =
                SearchController(
                    search,
                    recents,
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                )

            c.startEditing()
            c.searchOvernight(bern)
            advanceUntilIdle()

            val started = c.state.value
            assertTrue(started.overnightView)
            assertEquals(SearchMode.Results, started.mode)
            assertEquals(OVERNIGHT_QUERY, started.query)
            assertTrue(recents.entries.value.isEmpty())

            // Focusing a spot survives opening its card and closing it back to the Overnight view.
            val second = started.listed.first { it.place.uri == osm2.url }
            c.focusOvernightResult(second)
            assertEquals(osm2.url, c.state.value.focusedOvernightUri)
            c.select(second)
            assertEquals(SearchMode.Selected, c.state.value.mode)
            assertTrue(c.state.value.overnightView)
            assertEquals(osm2.url, c.state.value.focusedOvernightUri)

            c.closeCard()
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertTrue(c.state.value.overnightView)
            assertEquals(osm2.url, c.state.value.focusedOvernightUri)

            // Filtering and clearing overnight filters stays inside the Overnight view.
            c.toggleOvernightFilter(OvernightFilter.Free)
            assertEquals(
                listOf(osm1.url),
                c.state.value.listed
                    .map { it.place.uri },
            )
            assertTrue(c.state.value.overnightView)
            c.clearOvernightFilters()
            assertEquals(OvernightFilters(), c.state.value.filters.overnight)
            assertTrue(c.state.value.overnightView)

            // Typing a new query leaves the dedicated Overnight view.
            c.startEditing()
            c.onQueryChange("overnight", bern)
            assertFalse(c.state.value.overnightView)
            assertNull(c.state.value.focusedOvernightUri)

            // Re-entering and closing completely resets Overnight state.
            c.searchOvernight(bern)
            advanceUntilIdle()
            assertTrue(c.state.value.overnightView)
            c.close()
            assertFalse(c.state.value.overnightView)
            assertNull(c.state.value.focusedOvernightUri)
        }

    @Test
    fun aSpotPickedWithAddASpotOpensOverTheOvernightViewAndClosingItBringsTheViewBack() =
        runTest {
            // São Paulo: one campsite in view, the spot to add is a lay-by elsewhere on the map.
            val saoPaulo =
                SearchArea(
                    GeoPoint(-23.55, -46.633),
                    zoom = 13.0,
                    halfDiagonalMeters = 3_000.0,
                    view = GeoBox(-46.68, -23.58, -46.59, -23.52),
                )
            val camp = OsmId(OsmType.Node, 88201)
            val search =
                FakeSearch().apply {
                    photonEmpty = true
                    viewDown = true
                    pinakesEmpty = true
                    overpassResult =
                        SourceAnswer.Answered(
                            listOf(
                                OfflinePlace(
                                    name = "Camping Ibirapuera",
                                    osm = camp,
                                    key = "tourism",
                                    value = "camp_site",
                                    category = "Campsite",
                                    point = GeoPoint(-23.55, -46.64),
                                    facts = mapOf("tourism" to "camp_site"),
                                ),
                            ),
                            "overpass",
                        )
                }
            val recents = InMemoryRecentSearchStore()
            val c = SearchController(search, recents, this, io = UnconfinedTestDispatcher(testScheduler))
            val spot =
                PlaceRef(
                    uri = "geo:-23.56,-46.62",
                    name = null,
                    point = GeoPoint(-23.56, -46.62),
                    osm = null,
                    source = PlaceSource.Coordinates,
                    zoom = 13.0,
                )

            // Outside the Overnight view there is no view to open over: nothing changes.
            assertFalse(c.selectSpot(spot))
            assertEquals(SearchMode.Idle, c.state.value.mode)

            c.startEditing()
            assertFalse(c.selectSpot(spot))
            assertEquals(SearchMode.Editing, c.state.value.mode)
            c.searchOvernight(saoPaulo)
            advanceUntilIdle()
            assertEquals(
                listOf(camp.url),
                c.state.value.listed
                    .map { it.place.uri },
            )
            val picksBefore = c.state.value.picks

            assertTrue(c.selectSpot(spot))
            val picked = c.state.value
            assertEquals(SearchMode.Selected, picked.mode)
            assertTrue(picked.overnightView)
            assertEquals(spot.uri, picked.selected?.place?.uri)
            assertEquals(picksBefore + 1, picked.picks)
            assertNull(picked.focusedOvernightUri)
            assertTrue(recents.entries.value.isEmpty())
            // Over the spot's page there is no view to open over a second time.
            assertFalse(c.selectSpot(spot.copy(uri = "geo:-23.57,-46.61")))
            assertEquals(
                spot.uri,
                c.state.value.selected
                    ?.place
                    ?.uri,
            )

            // A lone campsite listed: closing the spot's page still goes back to the view, not out of search.
            c.closeCard()
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertTrue(c.state.value.overnightView)
            assertEquals(
                listOf(camp.url),
                c.state.value.listed
                    .map { it.place.uri },
            )
            assertNull(c.state.value.selected)
        }

    @Test
    fun overnightSearchThisAreaEmptyAreaStaysInAreaAndShowNearestMovesToIt() =
        runTest {
            val lucerne =
                SearchArea(
                    GeoPoint(47.050, 8.310),
                    zoom = 14.0,
                    halfDiagonalMeters = 1_500.0,
                    view = GeoBox(8.295, 47.040, 8.345, 47.060),
                )
            val emptyEast =
                SearchArea(
                    GeoPoint(47.050, 8.380),
                    zoom = 14.0,
                    halfDiagonalMeters = 1_500.0,
                    view = GeoBox(8.365, 47.040, 8.395, 47.060),
                )
            val lidoOsm = OsmId(OsmType.Way, 90101)
            val lido =
                OfflinePlace(
                    name = "Camping International Lido Luzern",
                    osm = lidoOsm,
                    key = "tourism",
                    value = "camp_site",
                    category = "Campsite",
                    point = GeoPoint(47.051, 8.338),
                    facts = mapOf("tourism" to "camp_site", "fee" to "yes"),
                )
            val search =
                FakeSearch().apply {
                    photonEmpty = true
                    viewDown = true
                    pinakesEmpty = true
                    overpassResult = SourceAnswer.Answered(listOf(lido), "overpass")
                }
            val c = SearchController(search, InMemoryRecentSearchStore(), this, io = UnconfinedTestDispatcher(testScheduler))

            c.searchOvernight(lucerne)
            advanceUntilIdle()
            assertEquals(
                listOf("Camping International Lido Luzern"),
                c.state.value.listed
                    .map { it.place.title },
            )
            c.resultsFitted(OVERNIGHT_QUERY)

            // Prior ThisArea/Everywhere scope from another search must not stick in Overnight view.
            c.setScope(SearchScope.ThisArea)
            c.startEditing()
            c.searchOvernight(lucerne)
            advanceUntilIdle()
            assertEquals(SearchScope.AreaFirst, c.state.value.scope)
            c.resultsFitted(OVERNIGHT_QUERY)

            c.mapMovedByUser()
            c.searchThisArea(emptyEast)
            // Before any source answers, the out-of-area card and pins are already gone.
            assertTrue(c.state.value.searching)
            assertEquals(SearchScope.ThisArea, c.state.value.listedScope)
            assertTrue(
                c.state.value.listed
                    .isEmpty(),
            )
            assertNull(c.state.value.focusedOvernightResult)
            assertNull(c.state.value.resultsToFit)
            assertNull(c.state.value.overnightFocusToMove)

            advanceUntilIdle()
            val after = c.state.value
            assertFalse(after.searching)
            assertEquals(SearchScope.ThisArea, after.listedScope)
            assertTrue(after.listed.isEmpty())
            assertTrue(after.results.isEmpty())
            assertNull(after.focusedOvernightResult)
            assertNull(after.resultsToFit)
            assertNull(after.overnightFocusToMove)
            assertEquals("Camping International Lido Luzern", after.nearestOvernightElsewhere?.place?.title)

            // Only tapping Show nearest switches back to the nearest spot and moves the map.
            c.showNearestOvernight()
            val nearest = c.state.value
            assertEquals(SearchScope.AreaFirst, nearest.listedScope)
            assertEquals(listOf("Camping International Lido Luzern"), nearest.listed.map { it.place.title })
            assertEquals("Camping International Lido Luzern", nearest.focusedOvernightResult?.place?.title)
            assertNotNull(nearest.resultsToFit)
            c.resultsFitted(OVERNIGHT_QUERY)
            val focusMove = assertNotNull(c.state.value.overnightFocusToMove)
            c.overnightFocusMoved(focusMove)
            assertNull(c.state.value.overnightFocusToMove)
        }

    @Test
    fun overnightSearchThisAreaKeepsOnlyInAreaPlacesWhileSlowerSourceAnswers() =
        runTest {
            val startArea =
                SearchArea(
                    GeoPoint(35.68, 139.76),
                    zoom = 13.0,
                    halfDiagonalMeters = 2_500.0,
                    view = GeoBox(139.74, 35.66, 139.78, 35.70),
                )
            val pannedArea =
                SearchArea(
                    GeoPoint(35.74, 139.82),
                    zoom = 13.0,
                    halfDiagonalMeters = 2_500.0,
                    view = GeoBox(139.80, 35.72, 139.84, 35.76),
                )
            val farSpot =
                PinakesPlace(
                    uri = "https://www.openstreetmap.org/node/90201",
                    name = "Far Shinjuku Spot",
                    point = GeoPoint(35.685, 139.70),
                    type = "Campground",
                    osm = OsmId(OsmType.Node, 90201),
                    collections = 1,
                    rank = 0,
                )
            val inAreaSpot =
                OfflinePlace(
                    name = "Arakawa Camper Stop",
                    osm = OsmId(OsmType.Node, 90202),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(35.741, 139.821),
                    facts = mapOf("tourism" to "caravan_site"),
                )
            val overpassGate = CompletableDeferred<Unit>()
            var searchCount = 0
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
                    ): SourceAnswer<PinakesAnswer> =
                        if (within == null) {
                            SourceAnswer.Answered(PinakesAnswer(items = listOf(farSpot)), "pinakes")
                        } else {
                            SourceAnswer.Answered(PinakesAnswer(), "pinakes")
                        }

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> {
                        searchCount++
                        if (searchCount > 1) overpassGate.await()
                        return SourceAnswer.Answered(
                            if (area.centre.lat < 35.70) emptyList() else listOf(inAreaSpot),
                            "overpass",
                        )
                    }
                }
            val c = SearchController(search, InMemoryRecentSearchStore(), this, io = UnconfinedTestDispatcher(testScheduler))
            c.searchOvernight(startArea)
            advanceUntilIdle()
            c.resultsFitted(OVERNIGHT_QUERY)

            c.mapMovedByUser()
            c.searchThisArea(pannedArea)
            runCurrent()
            // Pinakes answered first with a far spot while Overpass is still loading: nothing outside shows.
            assertTrue(c.state.value.searching)
            assertEquals(SearchScope.ThisArea, c.state.value.listedScope)
            assertTrue(
                c.state.value.listed
                    .isEmpty(),
            )
            assertTrue(
                c.state.value.results
                    .isEmpty(),
            )
            assertNull(c.state.value.resultsToFit)
            assertNull(c.state.value.overnightFocusToMove)

            overpassGate.complete(Unit)
            advanceUntilIdle()
            assertFalse(c.state.value.searching)
            assertEquals(
                listOf("Arakawa Camper Stop"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertNull(c.state.value.resultsToFit)
            assertNull(c.state.value.overnightFocusToMove)
        }

    @Test
    fun overnightSearchThisAreaDropsOldFocusWhenOutsideAndKeepsWhenInside() =
        runTest {
            val view1 = GeoBox(8.30, 47.04, 8.36, 47.07)
            val area1 = SearchArea(GeoPoint(47.055, 8.33), zoom = 13.0, halfDiagonalMeters = 2_500.0, view = view1)
            val view2 = GeoBox(8.33, 47.04, 8.39, 47.07) // spotB inside, spotA outside
            val area2 = SearchArea(GeoPoint(47.055, 8.36), zoom = 13.0, halfDiagonalMeters = 2_500.0, view = view2)
            val view3 = GeoBox(8.40, 47.04, 8.46, 47.07) // spotB outside, spotC inside
            val area3 = SearchArea(GeoPoint(47.055, 8.43), zoom = 13.0, halfDiagonalMeters = 2_500.0, view = view3)

            val spotA =
                OfflinePlace(
                    name = "Spot A",
                    osm = OsmId(OsmType.Node, 90301),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.055, 8.31),
                    facts = mapOf("tourism" to "caravan_site"),
                )
            val spotB =
                OfflinePlace(
                    name = "Spot B",
                    osm = OsmId(OsmType.Node, 90302),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.055, 8.35),
                    facts = mapOf("tourism" to "caravan_site"),
                )
            val spotC =
                OfflinePlace(
                    name = "Spot C",
                    osm = OsmId(OsmType.Node, 90303),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.055, 8.43),
                    facts = mapOf("tourism" to "caravan_site"),
                )
            var gate: CompletableDeferred<Unit>? = null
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
                    ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> {
                        gate?.await()
                        return SourceAnswer.Answered(listOf(spotA, spotB, spotC), "overpass")
                    }
                }
            val c = SearchController(search, InMemoryRecentSearchStore(), this, io = UnconfinedTestDispatcher(testScheduler))
            c.searchOvernight(area1)
            advanceUntilIdle()
            c.resultsFitted(OVERNIGHT_QUERY)

            val bResult =
                c.state.value.listed
                    .first { it.place.title == "Spot B" }
            c.focusOvernightResult(bResult)
            val move1 = assertNotNull(c.state.value.overnightFocusToMove)
            c.overnightFocusMoved(move1)

            // Pan slightly: Spot B is still inside area2.view. Even while slower Overpass waits, focus on B stays.
            val pauseGate = CompletableDeferred<Unit>()
            gate = pauseGate
            c.mapMovedByUser()
            c.searchThisArea(area2)
            runCurrent()
            assertEquals(bResult.place.uri, c.state.value.focusedOvernightUri)
            assertNull(c.state.value.overnightFocusToMove)
            pauseGate.complete(Unit)
            advanceUntilIdle()
            assertEquals(
                listOf("Spot B"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(bResult.place.uri, c.state.value.focusedOvernightUri)
            assertEquals(
                bResult.place.uri,
                c.state.value.focusedOvernightResult
                    ?.place
                    ?.uri,
            )
            assertNull(c.state.value.overnightFocusToMove)

            // Pan further: Spot B is outside area3.view, Spot C is inside. Old focus is dropped at once.
            gate = null
            c.mapMovedByUser()
            c.searchThisArea(area3)
            assertNull(c.state.value.focusedOvernightUri)
            advanceUntilIdle()
            assertEquals(
                listOf("Spot C"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertNull(c.state.value.focusedOvernightUri)
            assertNull(c.state.value.chosenOvernightResult)
            assertEquals(
                "Spot C",
                c.state.value.focusedOvernightResult
                    ?.place
                    ?.title,
            )
            assertNull(c.state.value.overnightFocusToMove)
        }

    @Test
    fun overnightFilterLeavingNoneAndAddASpotReturnAfterSearchThisAreaStayInAreaWithoutMoving() =
        runTest {
            val startArea =
                SearchArea(
                    GeoPoint(47.05, 8.31),
                    zoom = 13.0,
                    halfDiagonalMeters = 2_000.0,
                    view = GeoBox(8.29, 47.04, 8.33, 47.06),
                )
            val pannedArea =
                SearchArea(
                    GeoPoint(47.05, 8.38),
                    zoom = 13.0,
                    halfDiagonalMeters = 2_000.0,
                    view = GeoBox(8.36, 47.04, 8.40, 47.06),
                )
            val freeOutside =
                OfflinePlace(
                    name = "Free Outside",
                    osm = OsmId(OsmType.Node, 90401),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.05, 8.31),
                    facts = mapOf("tourism" to "caravan_site", "fee" to "no"),
                )
            val paidInside =
                OfflinePlace(
                    name = "Paid Inside",
                    osm = OsmId(OsmType.Node, 90402),
                    key = "tourism",
                    value = "camp_site",
                    category = "Campsite",
                    point = GeoPoint(47.05, 8.38),
                    facts = mapOf("tourism" to "camp_site", "fee" to "yes"),
                )
            val search =
                FakeSearch().apply {
                    photonEmpty = true
                    viewDown = true
                    pinakesEmpty = true
                    overpassResult = SourceAnswer.Answered(listOf(freeOutside, paidInside), "overpass")
                }
            val c = SearchController(search, InMemoryRecentSearchStore(), this, io = UnconfinedTestDispatcher(testScheduler))
            c.searchOvernight(startArea)
            advanceUntilIdle()
            c.resultsFitted(OVERNIGHT_QUERY)

            c.mapMovedByUser()
            c.searchThisArea(pannedArea)
            advanceUntilIdle()
            assertEquals(
                listOf("Paid Inside"),
                c.state.value.listed
                    .map { it.place.title },
            )

            // Toggling Free leaves none in pannedArea: must NOT fall back to Free Outside or move the map.
            c.toggleOvernightFilter(OvernightFilter.Free)
            assertEquals(SearchScope.ThisArea, c.state.value.listedScope)
            assertTrue(
                c.state.value.listed
                    .isEmpty(),
            )
            assertNull(c.state.value.resultsToFit)
            assertNull(c.state.value.overnightFocusToMove)
            assertEquals("Nothing in this area matches Free", overnightStatusLine(c.state.value))

            c.clearOvernightFilters()
            assertEquals(
                listOf("Paid Inside"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertNull(c.state.value.resultsToFit)
            assertNull(c.state.value.overnightFocusToMove)

            // Add a spot: pan elsewhere, pick a spot, close its page -> map must NOT move back.
            c.mapMovedByUser()
            val addedSpot =
                PlaceRef(
                    uri = "geo:47.06,8.42",
                    name = null,
                    point = GeoPoint(47.06, 8.42),
                    osm = null,
                    source = PlaceSource.Coordinates,
                    zoom = 14.0,
                )
            assertTrue(c.selectSpot(addedSpot))
            c.closeCard()
            assertEquals(SearchMode.Results, c.state.value.mode)
            assertTrue(c.state.value.overnightView)
            assertTrue(c.state.value.searchedThisArea)
            assertNull(c.state.value.resultsToFit)
            assertNull(c.state.value.overnightFocusToMove)
        }

    @Test
    fun cafeAndFuelAfterSearchThisAreaStayInAreaEvenWhileSlowerSourceAnswersFirst() =
        runTest {
            val startArea =
                SearchArea(
                    GeoPoint(-23.55, -46.63),
                    zoom = 14.0,
                    halfDiagonalMeters = 1_500.0,
                    view = GeoBox(-46.65, -23.56, -46.61, -23.54),
                )
            val emptyArea =
                SearchArea(
                    GeoPoint(-23.62, -46.70),
                    zoom = 14.0,
                    halfDiagonalMeters = 1_500.0,
                    view = GeoBox(-46.72, -23.63, -46.68, -23.61),
                )
            for ((query, tagKey, tagValue, label) in listOf(
                listOf("cafe", "amenity", "cafe", "Café"),
                listOf("fuel", "amenity", "fuel", "Fuel station"),
            )) {
                val farPlace =
                    PhotonPlace(
                        osm = OsmId(OsmType.Node, 90501),
                        name = "Far $label",
                        point = startArea.centre,
                        osmKey = tagKey,
                        osmValue = tagValue,
                        type = tagValue,
                        street = null,
                        houseNumber = null,
                        postcode = null,
                        city = null,
                        state = null,
                        country = null,
                        rank = 0,
                    )
                val overpassGate = CompletableDeferred<Unit>()
                var isSecondSearch = false
                val search =
                    object : PlaceSearch {
                        override suspend fun photon(
                            query: String,
                            area: SearchArea,
                            within: GeoBox?,
                        ): SourceAnswer<List<PhotonPlace>> =
                            if (within ==
                                null
                            ) {
                                SourceAnswer.Answered(listOf(farPlace), "photon")
                            } else {
                                SourceAnswer.Answered(emptyList(), "photon")
                            }

                        override suspend fun pinakes(
                            query: String,
                            area: SearchArea,
                            viewer: String?,
                            within: GeoBox?,
                            filters: SearchFilters,
                        ) = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                        override suspend fun overpassCategory(
                            category: SearchCategory,
                            area: SearchArea,
                        ): SourceAnswer<List<OfflinePlace>> {
                            if (isSecondSearch) overpassGate.await()
                            return SourceAnswer.Answered(emptyList(), "overpass")
                        }
                    }
                val c = SearchController(search, InMemoryRecentSearchStore(), this, io = UnconfinedTestDispatcher(testScheduler))
                c.startEditing()
                c.onQueryChange(query, startArea)
                c.submit(startArea)
                advanceUntilIdle()
                c.resultsFitted(query)

                isSecondSearch = true
                c.mapMovedByUser()
                c.searchThisArea(emptyArea)
                runCurrent()
                assertEquals(SearchScope.ThisArea, c.state.value.listedScope)
                assertTrue(
                    c.state.value.listed
                        .isEmpty(),
                )
                assertNull(c.state.value.resultsToFit)

                overpassGate.complete(Unit)
                advanceUntilIdle()
                assertEquals(SearchScope.ThisArea, c.state.value.listedScope)
                assertTrue(
                    c.state.value.listed
                        .isEmpty(),
                )
                assertTrue(c.state.value.offersScope)
                assertNull(c.state.value.resultsToFit)

                // Unpicking This area lets the user view places elsewhere without moving the map.
                c.setScope(SearchScope.AreaFirst)
                assertEquals(
                    listOf("Far $label"),
                    c.state.value.listed
                        .map { it.place.title },
                )
                assertNull(c.state.value.resultsToFit)
            }
        }

    @Test
    fun unchosenFirstOvernightCardStaysShownWhenLateNearerOverpassOrOfflineSpotArrivesAndResetsWhenFilteredOut() =
        runTest {
            val view = GeoBox(8.30, 47.04, 8.36, 47.07)
            val area = SearchArea(GeoPoint(47.055, 8.33), zoom = 13.0, halfDiagonalMeters = 2_500.0, view = view)
            val farPinakes =
                PinakesPlace(
                    uri = "https://www.openstreetmap.org/node/90601",
                    name = "Far Pinakes Spot",
                    point = GeoPoint(47.055, 8.355),
                    type = "Caravan site",
                    osm = OsmId(OsmType.Node, 90601),
                    collections = 1,
                    rank = 0,
                )
            val nearOsm = OsmId(OsmType.Node, 90602)
            val nearOverpass =
                OfflinePlace(
                    name = "Near Overpass Free Spot",
                    osm = nearOsm,
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.055, 8.3301),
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
            val c = SearchController(search, InMemoryRecentSearchStore(), this, io = UnconfinedTestDispatcher(testScheduler))
            c.searchOvernight(area)
            runCurrent()
            assertEquals(
                listOf("Far Pinakes Spot"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(
                farPinakes.uri,
                c.state.value.focusedOvernightResult
                    ?.place
                    ?.uri,
            )
            assertNull(c.state.value.chosenOvernightResult)

            // Overpass answers later with a nearer spot that ranks first in listed.
            overpassGate.complete(Unit)
            advanceUntilIdle()
            assertEquals(
                listOf("Near Overpass Free Spot", "Far Pinakes Spot"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(
                farPinakes.uri,
                c.state.value.focusedOvernightResult
                    ?.place
                    ?.uri,
            )
            assertNull(c.state.value.chosenOvernightResult)
            assertNull(c.state.value.overnightFocusToMove)

            // A filter that drops the held card advances to the first remaining spot.
            c.toggleOvernightFilter(OvernightFilter.Free)
            assertEquals(
                listOf("Near Overpass Free Spot"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(
                nearOsm.url,
                c.state.value.focusedOvernightResult
                    ?.place
                    ?.uri,
            )
            assertNull(c.state.value.chosenOvernightResult)
        }

    @Test
    fun heldOvernightCardSurvivesSelectSpotDuringLateSourceAndDoesNotResurfaceAfterExplicitFocusIsFilteredOut() =
        runTest {
            val view1 = GeoBox(8.28, 47.04, 8.38, 47.07)
            val area1 = SearchArea(GeoPoint(47.055, 8.32), zoom = 13.0, halfDiagonalMeters = 3_500.0, view = view1)
            val view2 = GeoBox(8.33, 47.04, 8.39, 47.07) // spotB inside, spotA outside
            val area2 = SearchArea(GeoPoint(47.055, 8.365), zoom = 13.0, halfDiagonalMeters = 2_500.0, view = view2)
            val view3 = GeoBox(8.42, 47.04, 8.48, 47.07) // spotB outside, spotC inside
            val area3 = SearchArea(GeoPoint(47.055, 8.45), zoom = 13.0, halfDiagonalMeters = 2_500.0, view = view3)

            val spotA =
                OfflinePlace(
                    name = "Spot A",
                    osm = OsmId(OsmType.Node, 90701),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.055, 8.319),
                    facts = mapOf("tourism" to "caravan_site", "fee" to "no"),
                )
            val spotB =
                PinakesPlace(
                    uri = "https://www.openstreetmap.org/node/90702",
                    name = "Spot B",
                    point = GeoPoint(47.055, 8.36),
                    type = "Campground",
                    osm = OsmId(OsmType.Node, 90702),
                    collections = 1,
                    rank = 0,
                )
            val spotC =
                OfflinePlace(
                    name = "Spot C",
                    osm = OsmId(OsmType.Node, 90703),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.055, 8.45),
                    facts = mapOf("tourism" to "caravan_site", "power_supply" to "yes"),
                )
            val spotD =
                OfflinePlace(
                    name = "Spot D",
                    osm = OsmId(OsmType.Node, 90704),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.055, 8.3649),
                    facts = mapOf("tourism" to "caravan_site", "power_supply" to "yes"),
                )
            val gate1 = CompletableDeferred<Unit>()
            var overpassGate: CompletableDeferred<Unit>? = gate1
            var nextOverpass: List<OfflinePlace> = listOf(spotA)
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
                    ) = SourceAnswer.Answered(PinakesAnswer(items = listOf(spotB)), "pinakes")

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> {
                        overpassGate?.await()
                        return SourceAnswer.Answered(nextOverpass, "overpass")
                    }
                }
            val c = SearchController(search, InMemoryRecentSearchStore(), this, io = UnconfinedTestDispatcher(testScheduler))
            c.searchOvernight(area1)
            runCurrent()
            assertEquals(
                spotB.uri,
                c.state.value.focusedOvernightResult
                    ?.place
                    ?.uri,
            )

            // Open Add a spot while Overpass is still in flight; late nearer spotA arrives before closeCard.
            val addedSpot =
                PlaceRef(
                    uri = "geo:47.056,8.352",
                    name = null,
                    point = GeoPoint(47.056, 8.352),
                    osm = null,
                    source = PlaceSource.Coordinates,
                )
            assertTrue(c.selectSpot(addedSpot))
            gate1.complete(Unit)
            advanceUntilIdle()
            c.closeCard()
            assertEquals(
                listOf("Spot A", "Spot B"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(
                spotB.uri,
                c.state.value.focusedOvernightResult
                    ?.place
                    ?.uri,
            )
            assertNull(c.state.value.chosenOvernightResult)

            // Search this area keeps held Spot B while inside area2, then drops it when outside area3.
            val gate2 = CompletableDeferred<Unit>()
            overpassGate = gate2
            nextOverpass = listOf(spotD)
            c.mapMovedByUser()
            c.searchThisArea(area2)
            runCurrent()
            assertEquals(
                spotB.uri,
                c.state.value.focusedOvernightResult
                    ?.place
                    ?.uri,
            )
            gate2.complete(Unit)
            advanceUntilIdle()
            assertEquals(
                listOf("Spot D", "Spot B"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(
                spotB.uri,
                c.state.value.focusedOvernightResult
                    ?.place
                    ?.uri,
            )

            overpassGate = null
            nextOverpass = listOf(spotC)
            c.mapMovedByUser()
            c.searchThisArea(area3)
            advanceUntilIdle()
            assertEquals(
                listOf("Spot C"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(
                spotC.osm?.url,
                c.state.value.focusedOvernightResult
                    ?.place
                    ?.uri,
            )

            // Explicit focus on Spot A in area1 then filter removing Spot A must advance to first matching, not old hold.
            c.close()
            nextOverpass = listOf(spotA, spotD)
            c.searchOvernight(area1)
            advanceUntilIdle()
            val dResult =
                c.state.value.listed
                    .first { it.place.title == "Spot D" }
            val aResult =
                c.state.value.listed
                    .first { it.place.title == "Spot A" }
            c.focusOvernightResult(aResult)
            assertEquals(aResult.place.uri, c.state.value.focusedOvernightUri)
            assertNull(c.state.value.heldOvernightUri)
            c.toggleOvernightFilter(OvernightFilter.Power)
            assertEquals(
                listOf("Spot D"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(
                dResult.place.uri,
                c.state.value.focusedOvernightResult
                    ?.place
                    ?.uri,
            )
            assertNull(c.state.value.chosenOvernightResult)
        }

    @Test
    fun searchThisAreaDropsHoldWhenHeldSpotLeavesViewAndShowsNewAreasNearestSpot() =
        runTest {
            val view1 = GeoBox(8.28, 47.04, 8.38, 47.07)
            val area1 = SearchArea(GeoPoint(47.055, 8.32), zoom = 13.0, halfDiagonalMeters = 3_500.0, view = view1)
            val view2 = GeoBox(8.35, 47.04, 8.43, 47.07) // spotA outside, unseen spotB at edge inside, spotC nearest
            val area2 = SearchArea(GeoPoint(47.055, 8.39), zoom = 13.0, halfDiagonalMeters = 3_000.0, view = view2)

            val spotA =
                OfflinePlace(
                    name = "Spot A",
                    osm = OsmId(OsmType.Node, 90801),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.055, 8.320),
                    facts = mapOf("tourism" to "caravan_site"),
                )
            val spotB =
                OfflinePlace(
                    name = "Spot B",
                    osm = OsmId(OsmType.Node, 90802),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.055, 8.365),
                    facts = mapOf("tourism" to "caravan_site"),
                )
            val spotC =
                OfflinePlace(
                    name = "Spot C",
                    osm = OsmId(OsmType.Node, 90803),
                    key = "tourism",
                    value = "caravan_site",
                    category = "Caravan site",
                    point = GeoPoint(47.055, 8.390),
                    facts = mapOf("tourism" to "caravan_site"),
                )
            var sourceGate: CompletableDeferred<Unit>? = null
            var overpassGate: CompletableDeferred<Unit>? = null
            var nextOverpass: List<OfflinePlace> = listOf(spotA, spotB)
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ): SourceAnswer<List<PhotonPlace>> {
                        sourceGate?.await()
                        return SourceAnswer.Answered(emptyList(), "photon")
                    }

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> {
                        sourceGate?.await()
                        return SourceAnswer.Answered(PinakesAnswer(), "pinakes")
                    }

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> {
                        overpassGate?.await()
                        return SourceAnswer.Answered(nextOverpass, "overpass")
                    }
                }
            val c = SearchController(search, InMemoryRecentSearchStore(), this, io = UnconfinedTestDispatcher(testScheduler))
            c.searchOvernight(area1)
            advanceUntilIdle()
            assertEquals(
                listOf("Spot A", "Spot B"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(spotA.osm?.url, c.state.value.heldOvernightUri)
            assertEquals(
                spotA.osm?.url,
                c.state.value.focusedOvernightResult
                    ?.place
                    ?.uri,
            )

            // Pan so held Spot A leaves view2 while unseen Spot B remains inside at the edge, then Search this area.
            // Overpass answers first with Spot C (nearer) and Spot B (leftover) while Photon/Pinakes are still loading.
            val gate2 = CompletableDeferred<Unit>()
            val otherSourcesGate2 = CompletableDeferred<Unit>()
            overpassGate = gate2
            sourceGate = otherSourcesGate2
            nextOverpass = listOf(spotB, spotC)
            c.mapMovedByUser()
            c.searchThisArea(area2)
            runCurrent()
            assertNull(c.state.value.heldOvernightUri)

            // Neither tile marks for the new area nor opening/closing Add a spot may promote leftover Spot B before a new answer arrives.
            val spotBMark =
                SearchResult(
                    place =
                        PlaceRef(
                            uri = spotB.osm!!.url,
                            name = spotB.name,
                            point = spotB.point,
                            osm = spotB.osm,
                            category = spotB.category,
                            source = PlaceSource.Map,
                        ),
                    kind = PlaceKind.CaravanSite,
                    inView = true,
                )
            c.mapMarked(OVERNIGHT_QUERY, listOf(spotBMark))
            assertNull(c.state.value.heldOvernightUri)
            val addedSpot =
                PlaceRef(
                    uri = "geo:47.055,8.385",
                    name = null,
                    point = GeoPoint(47.055, 8.385),
                    osm = null,
                    source = PlaceSource.Coordinates,
                )
            assertTrue(c.selectSpot(addedSpot))
            c.closeCard()
            assertNull(c.state.value.heldOvernightUri)

            gate2.complete(Unit)
            runCurrent()
            assertEquals(
                listOf("Spot C", "Spot B"),
                c.state.value.listed
                    .map { it.place.title },
            )
            assertEquals(
                spotC.osm?.url,
                c.state.value.focusedOvernightResult
                    ?.place
                    ?.uri,
            )
            assertEquals(spotC.osm?.url, c.state.value.heldOvernightUri)
            assertNull(c.state.value.chosenOvernightResult)

            otherSourcesGate2.complete(Unit)
            advanceUntilIdle()
            assertEquals(
                spotC.osm?.url,
                c.state.value.focusedOvernightResult
                    ?.place
                    ?.uri,
            )
        }

    @Test
    fun reconciledHeldOvernightUriReturnsNullWhileResultsAreStale() =
        runTest {
            val view = GeoBox(8.30, 47.04, 8.36, 47.07)
            val area = SearchArea(GeoPoint(47.055, 8.33), zoom = 13.0, halfDiagonalMeters = 2_500.0, view = view)
            val oldCafe =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 90901),
                    name = "Old Cafe",
                    point = GeoPoint(47.055, 8.33),
                    osmKey = "amenity",
                    osmValue = "cafe",
                    type = "amenity",
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = null,
                    state = null,
                    country = null,
                    rank = 1,
                )
            val staleState =
                SearchState(
                    overnightView = true,
                    mode = SearchMode.Results,
                    query = OVERNIGHT_QUERY,
                    resultsQuery = "cafe",
                    results =
                        listOf(
                            SearchResult(
                                PlaceRef(
                                    uri = oldCafe.osm!!.url,
                                    name = oldCafe.name,
                                    point = oldCafe.point,
                                    osm = oldCafe.osm,
                                    category = "Café",
                                    source = PlaceSource.Photon,
                                ),
                                kind = PlaceKind.Cafe,
                                inView = true,
                            ),
                        ),
                )
            assertNull(staleState.reconciledHeldOvernightUri())

            var gate: CompletableDeferred<Unit>? = null
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ): SourceAnswer<List<PhotonPlace>> {
                        gate?.await()
                        return SourceAnswer.Answered(
                            if (query == "cafe") listOf(oldCafe) else emptyList(),
                            "photon",
                        )
                    }

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> {
                        gate?.await()
                        return SourceAnswer.Answered(PinakesAnswer(), "pinakes")
                    }

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> {
                        gate?.await()
                        return SourceAnswer.Answered(emptyList(), "overpass")
                    }
                }
            val c = SearchController(search, InMemoryRecentSearchStore(), this, io = UnconfinedTestDispatcher(testScheduler))
            c.onQueryChange("cafe", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(
                listOf("Old Cafe"),
                c.state.value.listed
                    .map { it.place.title },
            )

            gate = CompletableDeferred()
            c.searchOvernight(area)
            runCurrent()
            assertNull(c.state.value.heldOvernightUri)
            gate.complete(Unit)
            advanceUntilIdle()
        }

    @Test
    fun hideOvertureKeepsFocusedOvernightMapBadgeInListed() =
        runTest {
            search.photonDown = true
            search.pinakesDown = true
            offlinePlaces =
                listOf(
                    OfflinePlace(
                        name = "Stale Overture Camp",
                        osm = null,
                        key = "tourism",
                        value = "caravan_site",
                        category = "Caravan site",
                        point = GeoPoint(47.37, 8.54),
                        overtureId = "ov-overnight-1",
                        uri = "geo:47.37,8.54",
                    ),
                )
            val badgeOsm = OsmId(OsmType.Node, 90950)
            val badgeMark =
                SearchResult(
                    place =
                        PlaceRef(
                            uri = badgeOsm.url,
                            name = "Tile Badge Site",
                            point = GeoPoint(47.371, 8.541),
                            osm = badgeOsm,
                            category = "Caravan site",
                            source = PlaceSource.Map,
                        ),
                    kind = PlaceKind.CaravanSite,
                    inView = true,
                )
            val c = controller()
            c.searchOvernight(area)
            advanceUntilIdle()
            c.mapMarked(OVERNIGHT_QUERY, listOf(badgeMark))
            val focusedBadge =
                c.state.value.listed
                    .first { it.place.uri == badgeOsm.url }
            c.focusOvernightResult(focusedBadge)
            assertEquals(badgeOsm.url, c.state.value.focusedOvernightUri)

            c.hideOverture("ov-overnight-1")
            assertEquals(badgeOsm.url, c.state.value.focusedOvernightUri)
            assertEquals(
                badgeOsm.url,
                c.state.value.focusedOvernightResult
                    ?.place
                    ?.uri,
            )
        }

    @Test
    fun selectRecentWithTextEntryClearsOvernightAwaitingAreaAnswer() =
        runTest {
            val emptyArea =
                SearchArea(
                    centre = GeoPoint(46.0, 9.0),
                    zoom = 15.0,
                    halfDiagonalMeters = 2_500.0,
                    view = GeoBox(8.99, 45.99, 9.01, 46.01),
                )
            val camp =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 90951),
                    name = "Camping Lido",
                    point = GeoPoint(47.37, 8.54),
                    osmKey = "tourism",
                    osmValue = "caravan_site",
                    type = "caravan_site",
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = null,
                    state = null,
                    country = null,
                    rank = 1,
                )
            var gate: CompletableDeferred<Unit>? = null
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ): SourceAnswer<List<PhotonPlace>> {
                        gate?.await()
                        return SourceAnswer.Answered(
                            if (area.centre == emptyArea.centre) emptyList() else listOf(camp),
                            "photon",
                        )
                    }

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> {
                        gate?.await()
                        return SourceAnswer.Answered(PinakesAnswer(), "pinakes")
                    }

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> {
                        gate?.await()
                        return SourceAnswer.Answered(emptyList(), "overpass")
                    }
                }
            val c = SearchController(search, InMemoryRecentSearchStore(), this, io = UnconfinedTestDispatcher(testScheduler))
            c.searchOvernight(area)
            advanceUntilIdle()
            assertEquals(
                "Camping Lido",
                c.state.value.focusedOvernightResult
                    ?.place
                    ?.title,
            )

            gate = CompletableDeferred()
            c.mapMovedByUser()
            c.searchThisArea(emptyArea)
            runCurrent()
            assertTrue(c.state.value.overnightAwaitingAreaAnswer)

            c.selectRecent(RecentSearch("cafe"), area)
            runCurrent()
            assertFalse(c.state.value.overnightAwaitingAreaAnswer)
            gate.complete(Unit)
            advanceUntilIdle()
            assertFalse(c.state.value.overnightAwaitingAreaAnswer)
        }

    @Test
    fun overnightFilterAndScopeTappedBeforeTheNewAreaAnswersListTheAnswersInHandForIt() =
        runTest {
            val view1 = GeoBox(8.30, 47.04, 8.36, 47.07)
            val area1 = SearchArea(GeoPoint(47.055, 8.33), zoom = 13.0, halfDiagonalMeters = 2_500.0, view = view1)
            val view2 = GeoBox(8.34, 47.04, 8.40, 47.07)
            val area2 = SearchArea(GeoPoint(47.055, 8.37), zoom = 13.0, halfDiagonalMeters = 2_500.0, view = view2)

            fun spot(
                id: Long,
                name: String,
                lon: Double,
                fee: String,
            ) = OfflinePlace(
                name = name,
                osm = OsmId(OsmType.Node, id),
                key = "tourism",
                value = "caravan_site",
                category = "Caravan site",
                point = GeoPoint(47.055, lon),
                facts = mapOf("tourism" to "caravan_site", "fee" to fee),
            )
            val west = spot(90401, "West Stop", 8.31, "no")
            val freeInBoth = spot(90402, "Free Stop", 8.35, "no")
            val paidInBoth = spot(90403, "Paid Stop", 8.355, "yes")
            // Every source of the new area waits, so the taps come before its first answer.
            val newAreaGate = CompletableDeferred<Unit>()
            var gated = false
            val search =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ): SourceAnswer<List<PhotonPlace>> {
                        if (gated) newAreaGate.await()
                        return SourceAnswer.Answered(emptyList(), "photon")
                    }

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> {
                        if (gated) newAreaGate.await()
                        return SourceAnswer.Answered(PinakesAnswer(), "pinakes")
                    }

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> {
                        if (gated) newAreaGate.await()
                        return SourceAnswer.Answered(listOf(west, freeInBoth, paidInBoth), "overpass")
                    }
                }
            val c = SearchController(search, InMemoryRecentSearchStore(), this, io = UnconfinedTestDispatcher(testScheduler))
            c.searchOvernight(area1)
            advanceUntilIdle()
            c.resultsFitted(OVERNIGHT_QUERY)
            c.mapMovedByUser()
            gated = true
            c.searchThisArea(area2)
            runCurrent()
            assertTrue(c.state.value.searching)
            assertEquals(
                setOf("Free Stop", "Paid Stop"),
                c.state.value.listed
                    .map { it.place.title }
                    .toSet(),
            )

            // A filter tapped while the new area is still asked lists only the spots that match it.
            c.toggleOvernightFilter(OvernightFilter.Free)
            assertEquals(
                listOf("Free Stop"),
                c.state.value.listed
                    .map { it.place.title },
            )
            c.toggleOvernightFilter(OvernightFilter.Free)

            // Everywhere lists the answers elsewhere again; unpicking it ends the stay in the area.
            c.setScope(SearchScope.Everywhere)
            assertEquals(
                setOf("West Stop", "Free Stop", "Paid Stop"),
                c.state.value.listed
                    .map { it.place.title }
                    .toSet(),
            )
            assertFalse(c.state.value.searchedThisArea)
            c.setScope(SearchScope.AreaFirst)
            assertFalse(c.state.value.searchedThisArea)

            newAreaGate.complete(Unit)
            advanceUntilIdle()
            assertFalse(c.state.value.searching)
        }

    @Test
    fun searchThisAreaDecidesAKindOfPlaceWithTheNewAreasLanguages() =
        runTest {
            val berlin =
                SearchArea(
                    GeoPoint(52.5200, 13.4050),
                    zoom = 15.0,
                    halfDiagonalMeters = 1_200.0,
                    view = GeoBox(13.385, 52.510, 13.425, 52.530),
                )
            val tokyo =
                SearchArea(
                    GeoPoint(35.6812, 139.7671),
                    zoom = 15.0,
                    halfDiagonalMeters = 1_200.0,
                    view = GeoBox(139.747, 35.671, 139.787, 35.691),
                )
            val pharmacyIn: (SearchArea, Long) -> OfflinePlace = { a, id ->
                OfflinePlace(
                    name = "Pharmacy $id",
                    osm = OsmId(OsmType.Node, id),
                    key = "amenity",
                    value = "pharmacy",
                    category = "Pharmacy",
                    point = a.centre,
                )
            }
            search.photonEmpty = true
            search.pinakesEmpty = true
            search.overpassResult = SourceAnswer.Answered(listOf(pharmacyIn(berlin, 601), pharmacyIn(tokyo, 602)), "overpass")
            val c =
                SearchController(
                    search,
                    recents,
                    this,
                    health = health,
                    languagesFor = { a -> CountryLanguages.languagesFor(a.centre, "en") },
                    io = UnconfinedTestDispatcher(testScheduler),
                )
            // "Apotheke" is a kind of place in Berlin, but only a word in Tokyo (Japanese and English).
            assertNull(searchCategoryOf("apotheke", CountryLanguages.languagesFor(tokyo.centre, "en")))
            c.onQueryChange("apotheke", berlin)
            c.submit(berlin)
            advanceUntilIdle()
            assertNotNull(c.state.value.categoryOnMap)
            c.resultsFitted("apotheke")
            c.mapMovedByUser()
            c.searchThisArea(tokyo)
            assertFalse(c.state.value.searchedThisArea, "a name in Tokyo's languages does not stay in the area")
            advanceUntilIdle()
            assertFalse(c.state.value.searchedThisArea)

            // "薬局" is a word in Berlin (German and English) and a kind of place in Tokyo.
            assertNull(searchCategoryOf("薬局", CountryLanguages.languagesFor(berlin.centre, "en")))
            c.startEditing()
            c.onQueryChange("薬局", berlin)
            c.submit(berlin)
            advanceUntilIdle()
            c.resultsFitted("薬局")
            c.mapMovedByUser()
            c.searchThisArea(tokyo)
            assertTrue(c.state.value.searchedThisArea, "a kind of place in Tokyo's languages stays in the area")
        }

    @Test
    fun searchThisAreaDropsOldTileMarksWhenWordIsAPlainNameInNewArea() =
        runTest {
            val berlin =
                SearchArea(
                    GeoPoint(52.5200, 13.4050),
                    zoom = 15.0,
                    halfDiagonalMeters = 1_200.0,
                    view = GeoBox(13.385, 52.510, 13.425, 52.530),
                )
            val tokyo =
                SearchArea(
                    GeoPoint(35.6812, 139.7671),
                    zoom = 15.0,
                    halfDiagonalMeters = 1_200.0,
                    view = GeoBox(139.747, 35.671, 139.787, 35.691),
                )
            val berlinMark =
                SearchResult(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/901",
                        name = "Berlin Apotheke Tile",
                        point = berlin.centre,
                        osm = OsmId(OsmType.Node, 901),
                        source = PlaceSource.Map,
                        category = "Pharmacy",
                    ),
                    kind = PlaceKind.Pharmacy,
                    inView = true,
                )
            val tokyoGate = CompletableDeferred<Unit>()
            var gateTokyo = false
            val gatedSearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ): SourceAnswer<List<PhotonPlace>> {
                        if (gateTokyo) tokyoGate.await()
                        return SourceAnswer.Answered(emptyList(), "photon")
                    }

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> {
                        if (gateTokyo) tokyoGate.await()
                        return SourceAnswer.Answered(PinakesAnswer(), "pinakes")
                    }

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Answered(emptyList(), "overpass")
                }
            val c =
                SearchController(
                    gatedSearch,
                    recents,
                    this,
                    health = health,
                    languagesFor = { a -> CountryLanguages.languagesFor(a.centre, "en") },
                    io = UnconfinedTestDispatcher(testScheduler),
                )
            c.onQueryChange("apotheke", berlin)
            c.submit(berlin)
            advanceUntilIdle()
            assertNotNull(c.state.value.categoryOnMap)
            c.mapMarked("apotheke", listOf(berlinMark))
            assertEquals(listOf(berlinMark), c.state.value.marked)
            assertEquals(
                listOf("Berlin Apotheke Tile"),
                c.state.value.listed
                    .map { it.place.title },
            )

            c.resultsFitted("apotheke")
            c.mapMovedByUser()
            gateTokyo = true
            c.searchThisArea(tokyo)
            runCurrent()

            assertTrue(c.state.value.searching)
            assertNull(c.state.value.categoryOnMap, "moving to Tokyo makes 'apotheke' a plain name, not a map category")
            assertEquals(emptyList(), c.state.value.marked, "old Berlin tile marks must drop immediately while Tokyo loads")
            assertTrue(
                c.state.value.listed
                    .none { it.place.uri == berlinMark.place.uri },
                "no old Berlin tile mark may stay listed while Tokyo loads",
            )

            tokyoGate.complete(Unit)
            advanceUntilIdle()

            assertFalse(c.state.value.searching)
            assertNull(c.state.value.categoryOnMap)
            assertEquals(emptyList(), c.state.value.marked)
            assertEquals(emptyList(), c.state.value.listed)
            assertEquals("No results for “apotheke”", statusLine(c.state.value))
        }

    @Test
    fun resubmitInAreaWhereWordIsAPlainNameDropsOldTileMarks() =
        runTest {
            val berlin =
                SearchArea(
                    GeoPoint(52.5200, 13.4050),
                    zoom = 15.0,
                    halfDiagonalMeters = 1_200.0,
                    view = GeoBox(13.385, 52.510, 13.425, 52.530),
                )
            val tokyo =
                SearchArea(
                    GeoPoint(35.6812, 139.7671),
                    zoom = 15.0,
                    halfDiagonalMeters = 1_200.0,
                    view = GeoBox(139.747, 35.671, 139.787, 35.691),
                )
            val berlinMark =
                SearchResult(
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/902",
                        name = "Berlin Apotheke Tile",
                        point = berlin.centre,
                        osm = OsmId(OsmType.Node, 902),
                        source = PlaceSource.Map,
                        category = "Pharmacy",
                    ),
                    kind = PlaceKind.Pharmacy,
                    inView = true,
                )
            var photonReachable = false
            val retrySearch =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ): SourceAnswer<List<PhotonPlace>> =
                        if (photonReachable) {
                            SourceAnswer.Answered(emptyList(), "photon")
                        } else {
                            SourceAnswer.Unreachable
                        }

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(), "pinakes")

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Answered(emptyList(), "overpass")
                }
            val c =
                SearchController(
                    retrySearch,
                    recents,
                    this,
                    health = health,
                    languagesFor = { a -> CountryLanguages.languagesFor(a.centre, "en") },
                    io = UnconfinedTestDispatcher(testScheduler),
                )
            c.onQueryChange("apotheke", berlin)
            c.submit(berlin)
            advanceUntilIdle()
            c.mapMarked("apotheke", listOf(berlinMark))
            assertEquals(listOf(berlinMark), c.state.value.marked)

            // Re-submitting the same query in Tokyo (where Photon was Unreachable so submit re-runs)
            // runs without searchThisArea and must still drop old tile marks in run() and marksForPublish().
            photonReachable = true
            c.startEditing()
            c.submit(tokyo)
            advanceUntilIdle()

            assertNull(c.state.value.categoryOnMap)
            assertNull(c.state.value.markedArea)
            assertEquals(emptyList(), c.state.value.marked)
            assertEquals(emptyList(), c.state.value.listed)
            assertEquals("No results for “apotheke”", statusLine(c.state.value))
        }
}
