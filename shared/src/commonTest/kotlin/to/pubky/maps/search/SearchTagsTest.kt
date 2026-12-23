package to.pubky.maps.search

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.GeoBox
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class SearchTagsTest {
    @Test
    fun parsesSingleAndMultipleTagsWithOptionalWordsAndEvents() {
        assertEquals(TagSearch(listOf("coffee"), text = null), parseTagSearch("#coffee"))
        assertEquals(
            TagSearch(listOf("cafe", "cake"), text = null),
            parseTagSearch(" #Café  #Cake "),
            "folds diacritics and case as TagLabels does",
        )
        assertEquals(
            TagSearch(listOf("coffee"), text = null),
            parseTagSearch("#coffee #Coffee"),
            "repeated tags collapse",
        )
        assertEquals(
            TagSearch(listOf("a", "b", "c"), text = null),
            parseTagSearch("#a #b #c #d"),
            "capped at 3 tags so match=all stays within Pinakes' limit",
        )
        assertEquals(TagSearch(listOf("coffee"), text = "schober"), parseTagSearch("schober #coffee"))
        assertEquals(TagSearch(listOf("coffee"), text = "cafes"), parseTagSearch("#coffee cafes"))
        assertEquals(
            TagSearch(listOf("bitcoin-meetup"), text = null, eventsOnly = true),
            parseTagSearch("events #bitcoin_meetup"),
        )
        assertEquals(
            TagSearch(listOf("coffee"), text = null),
            parseTagSearch("#coffee #"),
            "a bare # while typing a second tag does not search for '#'",
        )
    }

    @Test
    fun nonTagTokensAndPlainTextReturnNull() {
        for (text in listOf("", "kunsthaus", "#", "##coffee", "Apt #4", "Platform #2", "#12", "#abcdefghijklmnopqrstu")) {
            assertNull(parseTagSearch(text), text)
        }
    }

    @Test
    fun unwrapsGeoQueryTextAndStatusLine() {
        assertEquals("#coffee", searchQueryText("geo:0,0?q=%23coffee"))
        assertEquals("kunsthaus", searchQueryText(" kunsthaus "))
        val emptyGeo =
            SearchState(
                mode = SearchMode.Results,
                query = "geo:0,0?q=%23coffee",
                resultsQuery = "geo:0,0?q=%23coffee",
                pinakes = SourceState.Answered,
            )
        assertEquals("No results for “#coffee”", statusLine(emptyGeo))
    }

    @Test
    fun tagSearchRanksPlacesByDistanceOrderAndSocialAndKeepsTaggedEventsSeparate() {
        val venueOsm = OsmId(OsmType.Node, 270803095)
        val schober = Fixtures.pinakes("conditorei-schober").single()
        val henrici = Fixtures.pinakes("cafes").single { it.name == "Henrici" }
        val eventAtSchober =
            PinakesPlace(
                uri = "https://events.example/cupping",
                name = "Coffee Cupping",
                point = schober.point,
                type = "Event",
                osm = venueOsm,
                collections = 1,
                rank = 2,
                typePath = listOf("Thing", "Event"),
                event = EventTime(Instant.parse("2026-12-23T18:00:00Z"), null, "Meetup"),
            )
        val area = Fixtures.zurich.copy(view = GeoBox(west = 8.53, south = 47.365, east = 8.55, north = 47.38))
        val rows = SearchRanking.rank("#coffee", area, emptyList(), listOf(schober, henrici, eventAtSchober))
        assertEquals(listOf("Conditorei schober", "Henrici", "Coffee Cupping"), rows.map { it.place.title })
        val eventRow = rows.last()
        assertEquals("https://events.example/cupping", eventRow.place.uri)
        assertNull(eventRow.place.osm, "an event row opens the event, not its venue")
        assertTrue(eventRow.event != null)
    }

    @Test
    fun wordsBesideATagScoreAgainstThoseWordsOnly() {
        val schober = Fixtures.pinakes("conditorei-schober").single().copy(rank = 5)
        val henrici = Fixtures.pinakes("cafes").single { it.name == "Henrici" }.copy(rank = 0)
        val rows = SearchRanking.rank("schober #coffee", Fixtures.zurich, emptyList(), listOf(henrici, schober))
        assertEquals(listOf("Conditorei schober", "Henrici"), rows.map { it.place.title })
    }

    @Test
    fun eventsWithATagKeepsOnlyEventsSoonestFirst() {
        val place = Fixtures.pinakes("conditorei-schober").single()
        val events = Fixtures.pinakes("events-zurich").take(2)
        val rows = SearchRanking.rank("events #meetup", Fixtures.zurich, emptyList(), listOf(place) + events)
        assertEquals(listOf("Agentic Trio", "Bitcoin Meetup Zürich"), rows.map { it.place.title })
        assertTrue(rows.all { it.event != null })
    }

    @Test
    fun statusLinesAndOfflineStateHandleTagSearches() {
        val failing =
            SearchState(
                mode = SearchMode.Results,
                query = "#coffee",
                resultsQuery = "#coffee",
                photon = SourceState.Idle,
                pinakes = SourceState.Unreachable,
            )
        assertTrue(failing.linesOffline)
        assertEquals("Pubky tags are not answering. Check the server lists in Settings.", statusLine(failing, SearchReach.Online))
        assertEquals("Pubky tags need a connection. Check your connection.", statusLine(failing, SearchReach.NoConnection))
        assertEquals("Pubky tags need a connection: Offline mode is on", statusLine(failing, SearchReach.OfflineMode))

        val empty =
            SearchState(
                mode = SearchMode.Results,
                query = "#coffee",
                resultsQuery = "#coffee",
                photon = SourceState.Idle,
                pinakes = SourceState.Answered,
                resultsViewKnown = true,
                scope = SearchScope.ThisArea,
            )
        assertFalse(empty.linesOffline)
        assertEquals("Nothing in this area matches “#coffee”", statusLine(empty))
        assertEquals("No results for “#coffee”", statusLine(empty.copy(scope = SearchScope.AreaFirst)))
        assertEquals(
            "Events are not answering. Check the server lists in Settings.",
            statusLine(failing.copy(query = "events #meetup", resultsQuery = "events #meetup"), SearchReach.Online),
        )
        val filteredEmpty =
            SearchState(
                mode = SearchMode.Results,
                query = "cafes",
                resultsQuery = "cafes",
                pinakes = SourceState.Answered,
                resultsViewKnown = true,
                scope = SearchScope.ThisArea,
                filters = SearchFilters(tags = listOf("brunch")),
            )
        assertEquals("Nothing in this area matches “cafes #brunch”", statusLine(filteredEmpty))
        assertEquals(
            "No upcoming events in this area",
            statusLine(filteredEmpty.copy(filters = SearchFilters(type = SearchTypeFilter.Events))),
        )
    }

    @Test
    fun rankingRespectsTypeAndTagFilters() {
        val schober = Fixtures.pinakes("conditorei-schober").single()
        val event = Fixtures.pinakes("events-zurich").first()
        val onlyPlaces =
            SearchRanking.rank(
                "#coffee",
                Fixtures.zurich,
                emptyList(),
                listOf(schober, event),
                filters = SearchFilters(type = SearchTypeFilter.Places),
            )
        assertEquals(listOf("Conditorei schober"), onlyPlaces.map { it.place.title })

        val onlyEvents =
            SearchRanking.rank(
                "#coffee",
                Fixtures.zurich,
                emptyList(),
                listOf(schober, event),
                filters = SearchFilters(type = SearchTypeFilter.Events),
            )
        assertEquals(listOf(event.name), onlyEvents.map { it.place.title })
        assertTrue(onlyEvents.single().event != null)
    }
}
