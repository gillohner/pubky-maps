package to.pubky.maps.search

import io.ktor.http.Url
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceTimeZones
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class SearchEventsTest {
    private val zurich = TimeZone.of("Europe/Zurich")

    private fun at(text: String) = Instant.parse(text)

    @Test
    fun onlyTheWordAsAWholeIsASearchForEvents() {
        for (text in listOf("events", "Events", " EVENT ", "upcoming events", "Évents")) {
            assertTrue(isEventSearch(text), text)
        }
        for (text in listOf("events zürich", "event hall", "eventim", "concerts", "", "cafe")) {
            assertFalse(isEventSearch(text), text)
        }
    }

    @Test
    fun theAskIsForEventsFromADayBackSoonestFirstAroundTheCentreOrInTheView() {
        val near = Url(pinakesEventsUrl("https://pinakes.example", Fixtures.zurich))
        assertEquals("/v1/search", near.encodedPath)
        assertEquals("Event", near.parameters["type"])
        assertEquals("now-1d", near.parameters["from"])
        assertEquals("start", near.parameters["sort"])
        assertEquals("47.3769,8.5417", near.parameters["near"])
        assertEquals("10000", near.parameters["radius"])
        assertEquals("30", near.parameters["limit"])
        assertNull(near.parameters["q"], "no text: the word asks for events, it names none")
        assertNull(near.parameters["to"])
        assertNull(near.parameters["viewer"])

        val box = GeoBox(west = 8.5418, south = 47.3692, east = 8.5462, north = 47.3758)
        val inView = Url(pinakesEventsUrl("https://pinakes.example", Fixtures.zurich, within = box))
        assertEquals(box.parameter(), inView.parameters["bbox"])
        assertNull(inView.parameters["near"], "Pinakes takes a box or a radius, not both")
        assertNull(inView.parameters["radius"])
    }

    @Test
    fun aRecordedAnswerReadsEachEventsTimesAndService() {
        val events = Fixtures.pinakes("events-zurich")
        assertEquals(6, events.size)
        val concert = events.first { it.name == "Annett Louisan @ Volkshaus" }
        assertEquals(EventTime(at("2026-11-16T19:00:00Z"), at("2026-11-16T23:00:00Z"), "Songkick"), concert.event)
        assertEquals(PlaceKind.Event, placeKindOf(concert.typePath), "a MusicEvent is an event")
        assertTrue(events.all { it.event != null })
    }

    @Test
    fun onlyAnEventsCardWithAReadableStartHasATime() {
        val json =
            """
            {"items":[
              {"uri":"https://example.com/a","type":"Event","type_path":["Thing","Event"],"name":"A","point":{"lat":47.37,"lon":8.54},"start":"2026-12-20T18:00:00+01:00","end":null,"site":" "},
              {"uri":"https://example.com/b","type":"Event","type_path":["Thing","Event"],"name":"B","point":{"lat":47.37,"lon":8.54},"start":"next friday"},
              {"uri":"https://example.com/c","type":"Museum","type_path":["Thing","Place","Museum"],"name":"C","point":{"lat":47.37,"lon":8.54},"start":"2026-12-20T18:00:00Z"},
              {"uri":"https://example.com/d","type":"Event","type_path":["Thing","Event"],"name":"Holiday","point":null,"start":"2026-12-24T00:00:00Z"}
            ]}
            """.trimIndent()
        val cards = parsePinakes(json)
        assertEquals(listOf("A", "B", "C"), cards.map { it.name }, "a card with no point is on no map")
        assertEquals(EventTime(at("2026-12-20T17:00:00Z"), null, null), cards[0].event, "an offset is read, a blank site is none")
        assertNull(cards[1].event, "a start that is no time")
        assertNull(cards[2].event, "a place is no event")
    }

    @Test
    fun anEventIsUpcomingUntilItEnds() {
        val now = at("2026-12-15T20:00:00Z")
        assertTrue(EventTime(at("2026-12-15T18:00:00Z"), at("2026-12-15T21:00:00Z"), null).upcomingAt(now), "under way")
        assertFalse(EventTime(at("2026-12-15T17:00:00Z"), at("2026-12-15T19:00:00Z"), null).upcomingAt(now), "over")
        assertTrue(EventTime(at("2026-12-16T18:00:00Z"), null, null).upcomingAt(now))
        assertTrue(EventTime(at("2026-12-15T19:00:00Z"), null, null).upcomingAt(now), "begun an hour ago with no end")
        assertTrue(EventTime(at("2026-12-15T17:00:01Z"), null, null).upcomingAt(now), "still within three hours without an end")
        assertFalse(EventTime(at("2026-12-15T17:00:00Z"), null, null).upcomingAt(now), "three hours past start without an end")
    }

    @Test
    fun aRowSaysWhenInThePlacesClock() {
        // Monday 14 December 2026, 10:00 in Zürich.
        val now = at("2026-12-14T09:00:00Z")

        fun text(
            start: String,
            end: String? = null,
        ) = eventTimeText(EventTime(at(start), end?.let(::at), null), now, zurich)

        assertEquals("Today, 19:00–22:00", text("2026-12-14T18:00:00Z", "2026-12-14T21:00:00Z"))
        assertEquals("Tomorrow, 19:00", text("2026-12-15T18:00:00Z"))
        assertEquals("Wed 6 Jan, 19:00–22:00", text("2027-01-06T18:00:00Z", "2027-01-06T21:00:00Z"))
        assertEquals("Today, 22:00–02:00", text("2026-12-14T21:00:00Z", "2026-12-15T01:00:00Z"), "an evening past midnight")
        assertEquals("Sat 19 Dec, 10:00 – Sun 20 Dec", text("2026-12-19T09:00:00Z", "2026-12-20T17:00:00Z"))
        assertEquals("Now, until 12:30", text("2026-12-14T08:00:00Z", "2026-12-14T11:30:00Z"))
        assertEquals("Now, until 02:00", text("2026-12-13T21:00:00Z", "2026-12-15T01:00:00Z"), "less than a day left")
        assertEquals("Now, until tomorrow", text("2026-12-13T21:00:00Z", "2026-12-15T20:00:00Z"))
        assertEquals("Now, until Wed 16 Dec", text("2026-12-13T21:00:00Z", "2026-12-16T20:00:00Z"))
        assertEquals("Fri 15 Oct 2027, 20:00", text("2027-10-15T18:00:00Z"), "a date next year names its year")
        assertEquals("Today, 19:00", text("2026-12-14T18:00:00Z", "2026-12-14T18:00:00Z"), "an end no later than the start is none")
        assertEquals("Today, 12:00 – tomorrow", text("2026-12-14T11:00:00Z", "2026-12-15T08:00:00Z"), "not an evening run late")
        assertEquals("Ended", text("2026-12-14T07:00:00Z", "2026-12-14T09:00:00Z"), "the list stays open past its end")
        assertEquals("Now", text("2026-12-14T09:00:00Z"), "just started, no end")
        assertEquals("Now", text("2026-12-14T08:00:00Z"), "begun an hour ago, no end")
        assertEquals("Now", text("2026-12-14T06:00:01Z"), "just before three hours without an end")
        assertEquals("Ended", text("2026-12-14T06:00:00Z"), "three hours past start without an end")
    }

    @Test
    fun theRowOfAnEventSaysWhenAndWhereItIsListed() {
        val card = Fixtures.pinakes("events-zurich").first { it.name == "Annett Louisan @ Volkshaus" }
        val row = SearchRanking.rank("events", Fixtures.zurich, emptyList(), listOf(card)).single()
        assertEquals("Mon 16 Nov, 20:00–00:00\u00A0· 1.1\u00A0km", resultFacts(row, "1.1 km", "Mon 16 Nov, 20:00–00:00"))
        assertEquals("Music event\u00A0· 1.1\u00A0km", resultFacts(row, "1.1 km"), "with no clock, its kind")
        assertTrue(rowsTellTime(listOf(row)), "the routes tick the clock for an event's row")
        assertFalse(rowsTellTime(listOf(row.copy(event = null))))
        assertTrue(rowsTellTime(listOf(row.copy(event = null, openingHours = "Mo-Su 10:00-18:00"))))
        assertEquals("Songkick", resultAddress(row))
        assertEquals(GeoPoint(47.37546, 8.52722), row.place.point)
    }

    @Test
    fun eventsRankSoonestFirstInViewFirstAndNoPlaceAmongThem() {
        val events = Fixtures.pinakes("events-zurich")
        // Around Zürich's main station: the Volkshaus concert and the meetups of 11 Nov and 6 Jan in view.
        val view = GeoBox(west = 8.52, south = 47.37, east = 8.545, north = 47.38)
        val area = Fixtures.zurich.copy(view = view)
        val rows = SearchRanking.rank("events", area, Fixtures.photon("kunsthaus"), events + Fixtures.pinakes("kunsthaus"))
        assertEquals(
            listOf(
                "Bitcoin Meetup Zürich" to "2026-11-11T18:00:00Z",
                "Annett Louisan @ Volkshaus" to "2026-11-16T19:00:00Z",
                "Bitcoin Meetup Zürich" to "2026-12-09T18:00:00Z",
                "Bitcoin Meetup Zürich" to "2027-01-06T18:00:00Z",
                "Agentic Trio" to "2026-11-10T16:30:00Z",
                "Noah Kahan @ Hallenstadion" to "2026-11-25T18:00:00Z",
            ),
            rows.map { it.place.name to it.event?.start.toString() },
        )
        assertEquals(listOf(true, true, true, true, false, false), rows.map { it.inView })
    }

    @Test
    fun anEventWithItsVenuesOsmLinkStaysItsOwnRow() {
        val json =
            """
            {"items":[
              {"uri":"https://example.com/concert","type":"MusicEvent","type_path":["Thing","Event","MusicEvent"],"name":"Concert","point":{"lat":47.37546,"lon":8.52722},"start":"2026-12-20T19:00:00Z","refs":["https://www.openstreetmap.org/node/42"]},
              {"uri":"https://example.com/talk","type":"Event","type_path":["Thing","Event"],"name":"Talk","point":{"lat":47.37546,"lon":8.52722},"start":"2026-12-21T19:00:00Z","refs":["https://www.openstreetmap.org/node/42"]}
            ]}
            """.trimIndent()
        val rows = SearchRanking.rank("events", Fixtures.zurich, emptyList(), parsePinakes(json))
        assertEquals(listOf("https://example.com/concert", "https://example.com/talk"), rows.map { it.place.uri })
        assertTrue(rows.all { it.place.osm == null }, "the row opens the event, not its venue")
    }

    @Test
    fun anAllDayEventSaysItsDaysAlone() {
        // Monday 14 December 2026, 10:00 in Zürich.
        val now = at("2026-12-14T09:00:00Z")

        fun text(
            start: String,
            end: String? = null,
        ) = eventTimeText(EventTime(at(start), end?.let(::at), null, allDay = true), now, zurich)

        assertEquals("Sat 19 Dec", text("2026-12-18T23:00:00Z", "2026-12-19T23:00:00Z"), "ends at the midnight after its day")
        assertEquals("Sat 19 Dec", text("2026-12-18T23:00:00Z"), "no end: one day")
        assertEquals("Sat 19 Dec – Sun 20 Dec", text("2026-12-18T23:00:00Z", "2026-12-20T23:00:00Z"))
        assertEquals("Tomorrow", text("2026-12-14T23:00:00Z", "2026-12-15T23:00:00Z"))
        assertEquals("Today", text("2026-12-13T23:00:00Z", "2026-12-14T23:00:00Z"), "under way on its last day")
        assertEquals("Now, until tomorrow", text("2026-12-12T23:00:00Z", "2026-12-15T23:00:00Z"))
        assertEquals("Ended", text("2026-12-12T23:00:00Z", "2026-12-13T23:00:00Z"))
        assertEquals("Today", text("2026-12-13T23:00:00Z", "2026-12-13T23:00:00Z"), "an end at its start: one day")
        assertEquals("Sat 19 Dec", text("2026-12-19T00:00:00Z", "2026-12-20T00:00:00Z"), "a date alone, written in UTC")
        assertEquals(
            "Sat 19 Dec",
            eventTimeText(
                EventTime(at("2026-12-19T00:00:00Z"), at("2026-12-20T00:00:00Z"), null, allDay = true),
                now,
                TimeZone.of("America/New_York"),
            ),
            "west of UTC too",
        )
        assertEquals("Sun 28 Mar", text("2027-03-27T23:00:00Z"), "summer time's 23-hour day, no end")
        assertEquals("Sun 28 Mar", text("2027-03-27T23:00:00Z", "2027-03-28T22:00:00Z"), "summer time's 23-hour day")
        val today = EventTime(at("2026-12-13T23:00:00Z"), at("2026-12-13T23:00:00Z"), null, allDay = true)
        assertFalse(today.overAt(now, zurich), "its day is not over")
        assertTrue(today.startedAt(now, zurich))
        assertTrue(EventTime(at("2026-12-12T23:00:00Z"), null, null, allDay = true).overAt(now, zurich), "yesterday")
        assertFalse(EventTime(at("2026-12-14T23:00:00Z"), null, null, allDay = true).startedAt(now, zurich), "tomorrow")
    }

    @Test
    fun anEndNotAfterItsStartIsNoEnd() {
        val now = at("2026-12-14T09:00:00Z")
        assertTrue(EventTime(at("2026-12-14T10:00:00Z"), at("2026-12-14T10:00:00Z"), null).upcomingAt(now))
        assertTrue(EventTime(at("2026-12-14T08:00:00Z"), at("2026-12-14T08:00:00Z"), null).upcomingAt(now))
        assertFalse(EventTime(at("2026-12-14T08:00:00Z"), at("2026-12-14T07:00:00Z"), null).overAt(now, zurich))
        assertEquals("Now", eventTimeText(EventTime(at("2026-12-14T08:00:00Z"), at("2026-12-14T07:00:00Z"), null), now, zurich))
        assertFalse(EventTime(at("2026-12-14T06:00:00Z"), at("2026-12-14T06:00:00Z"), null).upcomingAt(now))
        assertTrue(EventTime(at("2026-12-14T06:00:00Z"), at("2026-12-14T05:00:00Z"), null).overAt(now, zurich))
    }

    @Test
    fun aSearchEventCardReadsOptionalTimeZoneAndCarriesTimingOntoPlaceRef() =
        runTest {
            registerTestSearchAssets()
            PlaceTimeZones.ensureLoaded()
            val json =
                """
                {"items":[
                  {"uri":"https://example.com/ny","type":"Event","type_path":["Thing","Event"],"name":"NY Talk","site":"Luma","point":{"lat":47.3769,"lon":8.5384},"start":"2026-12-20T18:00:00Z","end":"2026-12-20T20:00:00Z","tz":"America/New_York"},
                  {"uri":"https://example.com/bad","type":"Event","type_path":["Thing","Event"],"name":"Bad Zone","point":{"lat":47.3769,"lon":8.5384},"start":"2026-12-20T18:00:00Z","tz":"Mars/Olympus"}
                ]}
                """.trimIndent()
            val cards = parsePinakes(json)
            assertEquals("America/New_York", cards[0].event?.zone)
            assertNull(cards[1].event?.zone, "an unknown zone is left out")

            val nyPoint = GeoPoint(47.3769, 8.5384)
            assertEquals(TimeZone.of("America/New_York"), cards[0].event!!.zoneOf(nyPoint, TimeZone.UTC))
            assertEquals(zurich, cards[1].event!!.zoneOf(nyPoint, TimeZone.UTC), "else the place's own clock")

            val ranked = SearchRanking.rank("events", Fixtures.zurich, emptyList(), cards)
            val nyPlace = ranked.first { it.place.uri == "https://example.com/ny" }.place
            assertEquals(
                to.pubky.maps.place.CardEvent(
                    startMillis = at("2026-12-20T18:00:00Z").toEpochMilliseconds(),
                    endMillis = at("2026-12-20T20:00:00Z").toEpochMilliseconds(),
                    zone = "America/New_York",
                ),
                nyPlace.event,
            )
        }
}
