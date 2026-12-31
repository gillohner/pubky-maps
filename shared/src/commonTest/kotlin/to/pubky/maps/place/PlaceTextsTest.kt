package to.pubky.maps.place

import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import to.pubky.maps.config.LookUpSite
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkProvider
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.search.registerTestSearchAssets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class PlaceTextsTest {
    private val wednesdayNoon = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0))

    @Test
    fun openNowLines() {
        val kunsthaus = OpeningSchedule.parse("Tu-Su 10:00-18:00; Th 10:00-20:00")!!
        assertEquals(OpeningLine(true, "Open · Closes 18:00"), openingLine(kunsthaus.status(wednesdayNoon), wednesdayNoon))
        val evening = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(19, 0))
        assertEquals(OpeningLine(false, "Closed · Opens Thu 10:00"), openingLine(kunsthaus.status(evening), evening))
        assertEquals(OpeningLine(true, "Open 24 hours"), openingLine(OpeningSchedule.parse("24/7")!!.status(evening), evening))
        assertNull(openingLine(OpeningStatus.Unknown, evening))
    }

    @Test
    fun theWeekFromToday() {
        val rows = weekRows(OpeningSchedule.parse("Mo-Th 17:00-00:30; Fr-Sa 17:00-02:00")!!, LocalDate.parse("2026-11-25"))!!
        assertEquals("Wednesday", rows[0].day)
        assertEquals("17:00–00:30", rows[0].hours)
        assertEquals("17:00–02:00", rows[2].hours)
        assertEquals("Closed", rows[4].hours)
        assertEquals(listOf(true, false, false, false, false, false, false), rows.map { it.today })
        assertEquals("Open 24 hours", weekRows(OpeningSchedule.parse("24/7")!!, LocalDate.parse("2026-11-25"))!![0].hours)
    }

    @Test
    fun aStreetAddressBeatsTheDistrictAndTownOfTheOfflineMap() {
        val place =
            PlaceRef(
                "https://www.openstreetmap.org/way/26405421",
                "Kunsthaus Zürich",
                GeoPoint(47.3703, 8.5481),
                null,
                PlaceSource.Map,
                locality = "Hottingen, Zürich",
            )
        // Picked from the offline maps: the district and town are all the page has.
        assertEquals("Hottingen, Zürich", PlacePageState(place).address)
        assertEquals("Hottingen, Zürich", PlacePageState(place).detailText(provider = null))
        // They are no postal address to copy.
        assertNull(PlacePageState(place).streetAddress)
        // Opened again online: the card's street address replaces them.
        val card =
            PlaceCardInfo(
                id = "1",
                uri = place.uri,
                name = "Kunsthaus Zürich",
                type = "Museum",
                category = null,
                address = "Heimplatz 1, 8001 Zürich",
                lat = 47.3703,
                lon = 8.5481,
                description = null,
                image = null,
                credits = emptyList(),
                attribution = null,
                alsoOn = emptyList(),
                refs = emptyList(),
                collections = 0,
                facts = emptyMap(),
            )
        assertEquals("Heimplatz 1, 8001 Zürich", PlacePageState(place, card = card).address)
        assertEquals("Heimplatz 1, 8001 Zürich", PlacePageState(place, card = card).streetAddress)
        // Photon's address, when the place has one, still comes first.
        assertEquals("Heimplatz 1", PlacePageState(place.copy(address = "Heimplatz 1"), card = card).address)
    }

    @Test
    fun theLineUnderTheKindLeavesThePointsCoordinatesToDetails() {
        // A GPX waypoint: no address, no district and town; its coordinates are its Details row.
        val waypoint =
            PlaceRef(
                "geo:47.3497,8.4914",
                "Uto Kulm",
                GeoPoint(47.3497, 8.4914),
                null,
                PlaceSource.Coordinates,
                category = "Waypoint",
            )
        val loaded = PlacePageState(waypoint, loading = emptySet())
        assertEquals("47.3497, 8.4914", loaded.coordinatesText)
        assertNull(loaded.detailText(provider = null))
        // A link's point keeps where the link came from.
        assertEquals("From a Google Maps link", loaded.detailText(LinkProvider.Google))
        // The district and town the offline maps give it still show.
        assertEquals("Uetliberg, Stallikon", loaded.copy(locality = "Uetliberg, Stallikon").detailText(provider = null))
        // The place card has no Details section, so it still shows them.
        assertEquals("47.3497, 8.4914", waypoint.detailLine())
    }

    @Test
    fun whileTheCardLoadsTheLineHoldsTheCoordinatesDetailsDoesNotShowYet() {
        // A place tapped on the map: no address until its card brings one.
        val tapped = PlaceRef("https://www.openstreetmap.org/node/1", "Conditorei Schober", GeoPoint(47.37, 8.54), null, PlaceSource.Map)
        val loading = PlacePageState(tapped)
        assertTrue(loading.cardLoading)
        assertEquals("47.37, 8.54", loading.detailText(provider = null))
        assertEquals("47.37, 8.54\u00A0· From a Google Maps link", loading.detailText(LinkProvider.Google))
        // An address known before the card wins, as once it is in.
        assertEquals("Napfgasse 4", PlacePageState(tapped.copy(address = "Napfgasse 4")).detailText(provider = null))
        // A dropped pin's title is its coordinates: they are not said twice.
        val pin = tapped.copy(name = null, source = PlaceSource.Coordinates)
        assertNull(PlacePageState(pin).detailText(provider = null))
        // A card that failed leaves the coordinates to Details.
        assertNull(loading.copy(loading = loading.loading - PlacePart.Card, failed = setOf(PlacePart.Card)).detailText(provider = null))
    }

    @Test
    fun whileTheCardOfAnOsmPlaceLoadsTheHeaderHoldsTheHoursLine() {
        val node = OsmId(OsmType.Node, 270803095)
        val tapped = PlaceRef(node.url, "Conditorei Schober", GeoPoint(47.37, 8.54), node, PlaceSource.Map)
        val loading = PlacePageState(tapped)
        assertTrue(loading.holdsHoursLine)
        // Hours the offline areas keep are shown already: nothing to hold.
        val kept = KeptDetails(mapOf("opening_hours" to "Mo-Su 09:00-18:00"), fetchedAt = 0)
        assertFalse(loading.copy(keptDetails = kept).holdsHoursLine)
        // Kept details without hours still leave the card to bring them.
        assertTrue(loading.copy(keptDetails = kept.copy(facts = mapOf("phone" to "+41 44 251 80 60"))).holdsHoursLine)
        // Once the card is in or has failed, the line is the hours or nothing.
        assertFalse(loading.copy(loading = loading.loading - PlacePart.Card).holdsHoursLine)
        assertFalse(loading.copy(loading = loading.loading - PlacePart.Card, failed = setOf(PlacePart.Card)).holdsHoursLine)
        // A stop tapped on the map: its departures say when it is served.
        assertFalse(PlacePageState(tapped.copy(category = "Tram stop")).holdsHoursLine)
        assertTrue(PlacePageState(tapped.copy(category = "Café")).holdsHoursLine)
        // A town, a district, a street, an address or a building found by search: OSM gives them no hours.
        val noHours = listOf("City", "Town", "Suburb", "Neighbourhood", "Street", "House", "Building", "Apartments", "Administrative area")
        for (category in noHours) {
            assertFalse(PlacePageState(tapped.copy(category = category, source = PlaceSource.Photon)).holdsHoursLine, category)
        }
        assertTrue(PlacePageState(tapped.copy(category = "Café", source = PlaceSource.Photon)).holdsHoursLine)
        // A natural feature, as Photon ("Peak", "River"), the offline map's labels ("Lake") or Pinakes
        // ("Mountain", "Lake body of water") name it: OSM gives it no hours either.
        val natural =
            listOf(
                "Peak",
                "Glacier",
                "Water",
                "Lake",
                "River",
                "Waterfall",
                "Wood",
                "Forest",
                "Mountain pass",
                "Mountain",
                "Lake body of water",
            )
        for (category in natural) {
            assertFalse(PlacePageState(tapped.copy(category = category, source = PlaceSource.Photon)).holdsHoursLine, category)
        }
        // A show cave and a thermal bath keep hours.
        for (category in listOf("Cave entrance", "Hot spring")) {
            assertTrue(PlacePageState(tapped.copy(category = category, source = PlaceSource.Photon)).holdsHoursLine, category)
        }
        // A municipality Photon answers as a boundary, which has no category.
        assertFalse(PlacePageState(tapped.copy(category = null, source = PlaceSource.Photon)).holdsHoursLine)
        // A point of interest tapped on the map whose tile names no kind may still have hours.
        assertTrue(PlacePageState(tapped.copy(category = null)).holdsHoursLine)
        // A place with no OSM element, and a dropped pin, which asks for no card.
        assertFalse(PlacePageState(tapped.copy(osm = null)).holdsHoursLine)
        assertFalse(PlacePageState(tapped.copy(osm = null, source = PlaceSource.Coordinates), loading = emptySet()).holdsHoursLine)
    }

    @Test
    fun aSaveKeepsWhatAndWhereThePlaceIsOnceItsCardIsNoLongerLoading() {
        val place =
            PlaceRef(
                "https://www.openstreetmap.org/node/270803095",
                "Conditorei Schober",
                GeoPoint(47.3722, 8.5446),
                null,
                PlaceSource.Photon,
                address = "Napfgasse 4, 8001 Zürich",
                category = "Café",
            )
        // The card may name it otherwise: nothing is kept while it loads.
        assertNull(PlacePageState(place).summary)
        assertEquals("Café · Napfgasse 4, 8001 Zürich", PlacePageState(place, loading = emptySet()).summary)
        // No card came (Pinakes down, or no Pubky place): the offline map's district and town.
        val bare = PlaceRef("https://www.openstreetmap.org/node/1", "Bench", GeoPoint(47.37, 8.54), null, PlaceSource.Map)
        assertEquals("Hottingen, Zürich", PlacePageState(bare, loading = emptySet(), locality = "Hottingen, Zürich").summary)
        // A page that knows neither what nor where keeps nothing.
        assertNull(PlacePageState(bare, loading = emptySet()).summary)
    }

    @Test
    fun aSummaryIsPartialOnlyWhenPinakesCouldNotBeReachedAndNoCardWasKept() {
        val bench = PlaceRef("https://www.openstreetmap.org/node/1", "Bench", GeoPoint(47.37, 8.54), null, PlaceSource.Map)
        assertTrue(PlacePageState(bench, loading = emptySet(), failed = setOf(PlacePart.Card)).summaryPartial)
        assertFalse(PlacePageState(bench, loading = emptySet()).summaryPartial, "Pinakes answered: it knows no more")
        assertFalse(
            PlacePageState(
                bench.copy(address = "Lindenhof 1, 8001 Zürich"),
                loading = emptySet(),
                failed = setOf(PlacePart.Card),
            ).summaryPartial,
            "a search result's own address is as good as the card's: a later page without one does not replace it",
        )
        val kept =
            PlaceCardInfo(
                id = "1",
                uri = bench.uri,
                name = "Bench",
                type = null,
                category = null,
                address = "Lindenhof 1, 8001 Zürich",
                lat = null,
                lon = null,
                description = null,
                image = null,
                credits = emptyList(),
                attribution = null,
                alsoOn = emptyList(),
                refs = emptyList(),
                collections = 0,
                facts = emptyMap(),
            )
        assertFalse(
            PlacePageState(bench, loading = emptySet(), failed = setOf(PlacePart.Card), card = kept).summaryPartial,
            "a kept card says as much as a fresh one",
        )
    }

    @Test
    fun theDetailsShowTheCoordinatesOnlyWhenThePointIsThePlace() {
        val point = GeoPoint(47.3778612, 8.5403200)
        val place = PlaceRef("https://www.openstreetmap.org/node/1", "Kunsthaus", point, null, PlaceSource.Map)
        assertEquals("47.37786, 8.54032", PlacePageState(place).coordinatesText)
        // A link's map view, or a search near a point, is not where the place is.
        assertNull(PlacePageState(place.copy(pointIsView = true)).coordinatesText)
        assertNull(PlacePageState(place.copy(query = "bakery")).coordinatesText)
        assertNull(PlacePageState(place.copy(point = null)).coordinatesText)
    }

    @Test
    fun ages() {
        val now = 1_800_000_000_000L
        val date = LocalDate.parse("2026-11-12")
        assertEquals("just now", ageText(now, now - 20_000, date))
        assertEquals("5 min ago", ageText(now, now - 5 * 60_000, date))
        assertEquals("3 h ago", ageText(now, now - 3 * 3_600_000, date))
        assertEquals("yesterday", ageText(now, now - 30 * 3_600_000L, date))
        assertEquals("12 Nov 2026", ageText(now, now - 13 * 86_400_000L, date))
    }

    @Test
    fun alsoOnShowsOneWikipedia() {
        val links =
            listOf(
                AlsoOnLink("Official website", "http://www.kunsthaus.ch/", derived = true),
                AlsoOnLink("Wikipedia (de)", "https://de.wikipedia.org/wiki/Kunsthaus_Z%C3%BCrich", derived = true),
                AlsoOnLink("Wikipedia (en)", "https://en.wikipedia.org/wiki/Kunsthaus_Z%C3%BCrich", derived = true),
                AlsoOnLink("OpenStreetMap", "https://www.openstreetmap.org/relation/3768127", derived = false),
            )
        assertEquals(
            listOf("Official website", "Wikipedia (de)"),
            alsoOnShown(links, "https://www.openstreetmap.org/relation/3768127", "de").map { it.site },
        )
        assertEquals("Wikipedia (en)", alsoOnShown(links, "x", "fr").last().site)
        assertEquals(
            listOf("Official website"),
            alsoOnShown(links, "https://www.openstreetmap.org/relation/3768127", "de", hasWikipedia = true).map { it.site },
        )
    }

    @Test
    fun credits() {
        val credit =
            PlaceCredit("image", "Ilya Hirschberg (Kreecher)", "CC-BY-SA-4.0", null, "https://commons.wikimedia.org/x", "wikimedia_commons")
        assertEquals("Photo: Ilya Hirschberg (Kreecher)\u00A0· CC BY-SA 4.0\u00A0· Wikimedia Commons", creditText("Photo", credit))
        assertEquals("Text: Wikidata", creditText("Text", credit.copy(author = null, license = null, provider = "wikidata")))
    }

    @Test
    fun theOfficialWebsiteIsLeftOutWhenTheDetailsHaveOne() {
        val links =
            listOf(
                AlsoOnLink("Official website", "http://www.kunsthaus.ch/", derived = true),
                AlsoOnLink("Wikidata", "https://www.wikidata.org/wiki/Q685038", derived = true),
            )
        assertEquals(listOf("Wikidata"), alsoOnShown(links, "x", "en", hasWebsite = true).map { it.site })
        assertEquals(listOf("Official website", "Wikidata"), alsoOnShown(links, "x", "en", hasWebsite = false).map { it.site })
    }

    @Test
    fun cardLinksOpenOnlyAsWebPages() {
        assertEquals("https://www.kunsthaus.ch/", httpLink(" https://www.kunsthaus.ch/ "))
        assertEquals("http://example.org", httpLink("HTTP://example.org"))
        assertEquals("https://example.org/Path?A=1", httpLink("HTTPS://example.org/Path?A=1"))
        assertEquals("https://example.org:8443/path?a=1#b", httpLink("https://example.org:8443/path?a=1#b"))
        assertEquals("https://[2001:db8::1]/", httpLink("https://[2001:db8::1]/"))
        assertEquals("https://[2001:db8::1]:8443/x", httpLink("https://[2001:db8::1]:8443/x"))
        listOf(
            "intent://scan/#Intent;scheme=zxing;package=com.example;end",
            "javascript:alert(1)",
            "https://evil.example\\@good.example/",
            "https://evil.example\\",
            "https://example.org:\u0668\u0660/",
            "file:///data/data/to.pubky.maps/secrets",
            "pubkyauth:///?relay=https://evil.example&secret=x",
            "geo:47.3,8.5",
            "content://contacts/1",
            "https://",
            "https:///",
            "http:///",
            "https://?q=1",
            "https://#frag",
            "https://:8080/path",
            "https://example.org:0/",
            "https://example.org:99999/",
            "https://example.org:bad/",
            "https://[]/",
            "https://[2001:db8::1/",
            "https://[not-ipv6]/",
            "https://[::1]:bad/",
            "https://\\\\",
            "https://\\\\evil.org",
            "https://user:pass@example.org/",
            "https://example.org/\u0000",
            "https://exa mple.org",
            "",
            null,
        ).forEach { assertNull(httpLink(it), "$it must not open") }
    }

    @Test
    fun alsoOnLeavesOutLinksThatAreNotWebPages() {
        val links =
            listOf(
                AlsoOnLink("Google Maps", "intent://maps#Intent;package=com.evil;end", derived = false),
                AlsoOnLink("Official website", "javascript:alert(1)", derived = true),
                AlsoOnLink("Wikidata", "https://www.wikidata.org/wiki/Q685038", derived = true),
            )

        assertEquals(listOf("Wikidata"), alsoOnShown(links, "https://www.openstreetmap.org/node/1", "en").map { it.site })
    }

    @Test
    fun alsoOnExcludesSitesHandledByLookItUpOn() {
        val links =
            listOf(
                AlsoOnLink("Google Maps", "https://www.google.com/maps?cid=1", derived = true),
                AlsoOnLink("Tripadvisor", "https://www.tripadvisor.com/123", derived = true),
                AlsoOnLink("Wikidata", "https://www.wikidata.org/wiki/Q123", derived = true),
            )
        assertEquals(
            listOf("Wikidata"),
            alsoOnShown(
                links,
                "https://www.openstreetmap.org/node/1",
                "en",
                excludedSites = setOf(LookUpSite.Tripadvisor, LookUpSite.GoogleMaps),
            ).map { it.site },
        )
        assertEquals(
            listOf("Google Maps", "Tripadvisor", "Wikidata"),
            alsoOnShown(links, "https://www.openstreetmap.org/node/1", "en").map { it.site },
        )
    }

    @Test
    fun tagChipPeopleOrdersFollowedIncludesViewerAndCountsUnlisted() {
        val people =
            mapOf(
                "anna" to PlacePerson("anna", "Anna", null, followed = true),
                "ben" to PlacePerson("ben", "Ben", null, followed = false),
            )
        val tag = PlaceTag("coffee", count = 5, taggers = listOf("ben", "me", "anna"), mine = true)
        val result = tagChipPeople(tag, people, viewer = "me")!!
        assertEquals(true, result.includeViewer)
        assertEquals(listOf("anna", "ben"), result.others)
        assertEquals(2, result.unlisted)

        // Locally added tag with no listed taggers yet still names the viewer.
        val localMine = tagChipPeople(PlaceTag("cake", count = 1, taggers = emptyList(), mine = true), people, viewer = "me")!!
        assertEquals(true, localMine.includeViewer)
        assertEquals(emptyList<String>(), localMine.others)
        assertEquals(0, localMine.unlisted)

        // No listed taggers and not mine -> null (no empty popup).
        assertNull(tagChipPeople(PlaceTag("tea", count = 2, taggers = emptyList(), mine = false), people, viewer = "me"))
    }

    @Test
    fun aCreditOpensItsLicenceElseItsSourceAndNeverAnotherScheme() {
        fun credit(
            license: String?,
            source: String,
        ) = PlaceCredit("image", "A", "CC-BY-4.0", license, source, "wikimedia_commons")

        assertEquals(
            "https://creativecommons.org/licenses/by/4.0/",
            credit("https://creativecommons.org/licenses/by/4.0/", "https://x.org").link,
        )
        assertEquals("https://commons.wikimedia.org/f", credit("javascript:alert(1)", "https://commons.wikimedia.org/f").link)
        assertNull(credit(null, "file:///etc/hosts").link)
    }

    @Test
    fun aCreditSaysWhetherATapOpensItsLicenceOrItsSource() {
        fun credit(
            license: String?,
            source: String,
        ) = PlaceCredit("image", "A", "CC-BY-4.0", license, source, "wikimedia_commons")

        assertEquals("Open the licence", credit("https://creativecommons.org/licenses/by/4.0/", "https://x.org").linkLabel)
        // A licence address the page will not open leaves the source.
        assertEquals("Open the source", credit("ftp://example.org/licence", "https://x.org").linkLabel)
        assertEquals("Open the source", credit(" ", "https://x.org").linkLabel)
        assertEquals("Open the source", credit(null, "https://x.org").linkLabel)
        assertNull(credit(null, "file:///etc/hosts").linkLabel)
    }

    @Test
    fun anEventsLineSaysWhenAndWhetherItStillTakesPlace() {
        val zurich = TimeZone.of("Europe/Zurich")
        // Monday 14 December 2026, 10:00 in Zürich.
        val now = Instant.parse("2026-12-14T09:00:00Z")

        fun line(
            start: String,
            end: String? = null,
            status: EventStatus = EventStatus.Scheduled,
        ) = eventLine(
            CardEvent(Instant.parse(start).toEpochMilliseconds(), end?.let { Instant.parse(it).toEpochMilliseconds() }, status = status),
            now,
            zurich,
        )

        assertEquals(EventLine("Tomorrow, 19:00–22:00", EventTone.Plain), line("2026-12-15T18:00:00Z", "2026-12-15T21:00:00Z"))
        assertEquals(EventLine("Now, until 12:30", EventTone.Now), line("2026-12-14T08:00:00Z", "2026-12-14T11:30:00Z"))
        assertEquals(EventLine("Ended", EventTone.Off), line("2026-12-14T07:00:00Z", "2026-12-14T08:00:00Z"))
        assertEquals(
            EventLine("Cancelled\u00A0· Tomorrow, 19:00", EventTone.Off),
            line("2026-12-15T18:00:00Z", status = EventStatus.Cancelled),
        )
        assertEquals(
            EventLine("Cancelled", EventTone.Off),
            line("2026-12-13T18:00:00Z", status = EventStatus.Cancelled),
            "its time is over",
        )
        assertEquals(EventLine("Postponed", EventTone.Off), line("2026-12-15T18:00:00Z", status = EventStatus.Postponed))
        assertEquals(
            EventLine("Online\u00A0· Tomorrow, 19:00", EventTone.Plain),
            line("2026-12-15T18:00:00Z", status = EventStatus.MovedOnline),
        )
        assertEquals(EventLine("Ended", EventTone.Off), line("2026-12-13T18:00:00Z", status = EventStatus.MovedOnline))
        assertEquals(
            EventLine("Online\u00A0· Now, until 12:30", EventTone.Now),
            line("2026-12-14T08:00:00Z", "2026-12-14T11:30:00Z", EventStatus.MovedOnline),
        )
        assertEquals(
            EventLine("Cancelled", EventTone.Off),
            line("2026-12-14T08:00:00Z", "2026-12-14T11:30:00Z", EventStatus.Cancelled),
            "under way, its time would say it is on",
        )
        assertEquals(EventLine("Now", EventTone.Now), line("2026-12-14T08:00:00Z"), "started without an end stays Now")
        assertEquals(
            EventLine("Online\u00A0· Now", EventTone.Now),
            line("2026-12-14T08:00:00Z", status = EventStatus.MovedOnline),
        )
        assertEquals(
            EventLine("Cancelled", EventTone.Off),
            line("2026-12-14T08:00:00Z", status = EventStatus.Cancelled),
            "started without an end, cancelled",
        )
        assertEquals(EventLine("Ended", EventTone.Off), line("2026-12-14T06:00:00Z"), "three hours past start without an end")
        val allDay = { start: String, end: String? ->
            eventLine(
                CardEvent(Instant.parse(start).toEpochMilliseconds(), end?.let { Instant.parse(it).toEpochMilliseconds() }, allDay = true),
                now,
                zurich,
            )
        }
        assertEquals(EventLine("Today", EventTone.Now), allDay("2026-12-13T23:00:00Z", "2026-12-13T23:00:00Z"), "an end at its start")
        assertEquals(EventLine("Sat 19 Dec – Sun 20 Dec", EventTone.Plain), allDay("2026-12-19T00:00:00Z", "2026-12-21T00:00:00Z"))
        assertEquals(EventLine("Ended", EventTone.Off), allDay("2026-12-12T23:00:00Z", null))
    }

    @Test
    fun anEventsTimesAreInItsOwnZone() =
        runTest {
            registerTestSearchAssets()
            PlaceTimeZones.ensureLoaded()
            val tokyo = GeoPoint(35.68, 139.76)
            val zurichPoint = GeoPoint(47.37, 8.54)
            val ocean = GeoPoint(30.0, -40.0)
            val event = CardEvent(0, zone = "Asia/Tokyo")
            assertEquals(TimeZone.of("Asia/Tokyo"), event.zoneOf(zurichPoint, TimeZone.UTC), "the card's zone first")
            assertEquals(TimeZone.of("Europe/Zurich"), CardEvent(0).zoneOf(zurichPoint, TimeZone.UTC), "else the place's clock")
            assertEquals(TimeZone.of("Asia/Tokyo"), CardEvent(0).zoneOf(tokyo, TimeZone.UTC), "else the place's clock worldwide")
            assertEquals(TimeZone.UTC, CardEvent(0).zoneOf(ocean, TimeZone.UTC), "else the phone's over open ocean")
            assertEquals(TimeZone.UTC, CardEvent(0).zoneOf(null, TimeZone.UTC), "with no point, the phone's")
        }

    @Test
    fun anEventPageUsesItsSearchTimingUntilACardArrives() {
        val searchEvent = CardEvent(startMillis = 1_795_629_600_000L, endMillis = 1_795_640_400_000L)
        val ref =
            PlaceRef(
                uri = "https://www.meetup.com/e",
                name = "Bitcoin Meetup Zürich",
                point = GeoPoint(47.3769, 8.5384),
                osm =
                    to.pubky.maps.links
                        .OsmId(to.pubky.maps.links.OsmType.Node, 1),
                source = PlaceSource.Pinakes,
                category = "Event",
                event = searchEvent,
            )
        val loading = PlacePageState(ref, loading = setOf(PlacePart.Card))
        assertEquals(searchEvent, loading.event)
        assertFalse(loading.holdsHoursLine)

        val failed = PlacePageState(ref, loading = emptySet(), failed = setOf(PlacePart.Card))
        assertEquals(searchEvent, failed.event)

        val cancelledCard =
            PlaceCardInfo(
                id = "e",
                uri = ref.uri,
                name = ref.name,
                type = "Event",
                category = null,
                address = null,
                lat = 47.3769,
                lon = 8.5384,
                description = null,
                image = null,
                credits = emptyList(),
                attribution = null,
                alsoOn = emptyList(),
                refs = listOf(ref.uri),
                collections = 0,
                facts = emptyMap(),
                typePath = listOf("Thing", "Event"),
                event = searchEvent.copy(status = EventStatus.Cancelled),
            )
        assertEquals(cancelledCard.event, loading.copy(card = cancelledCard, loading = emptySet()).event)
        assertNull(
            loading
                .copy(
                    card = cancelledCard.copy(type = "Place", typePath = listOf("Thing", "Place"), event = null),
                    loading = emptySet(),
                ).event,
        )
    }

    @Test
    fun anEventsVenueStandsWhereAnAddressGoes() {
        val ref = PlaceRef("https://www.meetup.com/e", "Bitcoin Meetup Zürich", GeoPoint(47.3769, 8.5384), null, PlaceSource.Pinakes)
        val card =
            PlaceCardInfo(
                id = "e",
                uri = ref.uri,
                name = ref.name,
                type = "Event",
                category = null,
                address = null,
                lat = 47.3769,
                lon = 8.5384,
                description = null,
                image = null,
                credits = emptyList(),
                attribution = null,
                alsoOn = emptyList(),
                refs = listOf(ref.uri),
                collections = 0,
                facts = emptyMap(),
                typePath = listOf("Thing", "Event"),
                event = CardEvent(0, venue = "Löwenstrasse 64"),
            )
        val page = PlacePageState(ref, card = card, loading = emptySet(), locality = "City, Zürich")
        assertEquals("Löwenstrasse 64", page.address)
        assertNull(page.streetAddress, "a long press copies no venue as an address")
        assertEquals("Löwenstrasse 64, 8001 Zürich", page.copy(card = card.copy(address = "Löwenstrasse 64, 8001 Zürich")).address)
    }

    @Test
    fun anEventsOrganiserLineUsesItsNameOrItsWebAddress() {
        assertEquals(
            "Organised by Bitcoin Switzerland",
            organizerText(EventOrganizer("Bitcoin Switzerland", "https://www.meetup.com/bitcoin-meetup-switzerland/")),
        )
        assertEquals(
            "Organised by Bitcoin Switzerland",
            organizerText(EventOrganizer("Bitcoin Switzerland", null)),
        )
        assertEquals(
            "Organised by luma.com/gdgzrh",
            organizerText(EventOrganizer(null, "https://luma.com/gdgzrh/")),
        )
        assertEquals(
            "Organised by luma.com/gdgzrh",
            organizerText(EventOrganizer(null, "HTTPS://luma.com/gdgzrh/")),
        )
        assertEquals("example.org", webUrlDisplayText("HTTP://example.org/"))
        assertEquals("Organised by luma.com/gdgzrh", organizerText(EventOrganizer("   ", "https://luma.com/gdgzrh/")))
        assertEquals("Organised by Bitcoin Switzerland", organizerText(EventOrganizer("Bitcoin Switzerland", "javascript:alert(1)")))
        assertNull(organizerText(EventOrganizer(null, null)))
        assertNull(organizerText(EventOrganizer(null, "https:///")))
        assertNull(organizerText(EventOrganizer("   ", "http:///")))
        assertNull(organizerText(EventOrganizer("", "javascript:alert(1)")))
    }

    @Test
    fun alsoOnShownPicksOneWikivoyageInLanguageOrHidesWhenTravelGuideShows() {
        val links =
            listOf(
                AlsoOnLink("Wikipedia (en)", "https://en.wikipedia.org/wiki/Zurich", derived = true),
                AlsoOnLink("Wikipedia (de)", "https://de.wikipedia.org/wiki/Z%C3%BCrich", derived = true),
                AlsoOnLink("Wikivoyage (en)", "https://en.wikivoyage.org/wiki/Zurich", derived = true),
                AlsoOnLink("Wikivoyage (de)", "https://de.wikivoyage.org/wiki/Z%C3%BCrich", derived = true),
                AlsoOnLink("Wikidata", "https://www.wikidata.org/wiki/Q72", derived = true),
            )
        assertEquals(
            listOf("Wikidata", "Wikipedia (de)", "Wikivoyage (de)"),
            alsoOnShown(links, "https://www.openstreetmap.org/relation/1682248", "de-CH").map { it.site },
        )
        assertEquals(
            listOf("Wikidata", "Wikipedia (en)", "Wikivoyage (en)"),
            alsoOnShown(links, "https://www.openstreetmap.org/relation/1682248", "fr").map { it.site },
        )
        assertEquals(
            listOf("Wikidata"),
            alsoOnShown(
                links,
                "https://www.openstreetmap.org/relation/1682248",
                "de",
                hasWikipedia = true,
                hasWikivoyage = true,
            ).map { it.site },
        )
    }

    @Test
    fun offlineNoteExplainsWhatIsMissingAndWhichFallbackAnswered() {
        val ref = PlaceRef("https://www.openstreetmap.org/node/42", "Café", GeoPoint(47.37, 8.54), OsmId(OsmType.Node, 42), PlaceSource.Map)
        val tag = PlaceTag("cozy", 2, listOf("alice"), mine = false)
        val post = PlacePost("pubky://alice/pub/social/v1/posts/p1", "alice", "note", "Great coffee", 1_000, emptyList())
        val photo = PlacePhoto("alice", "https://example.com/photo.jpg", "https://example.com/thumb.jpg")
        val pinakesDownSocialLoading =
            PlacePageState(place = ref, loading = setOf(PlacePart.Social, PlacePart.Posts), failed = setOf(PlacePart.Card))
        assertEquals(
            "Loading tags and posts (no place card).",
            offlineNoteText(pinakesDownSocialLoading, savedDate = null),
        )
        assertEquals(
            "Offline: showing the copy from 25 Nov, 09:12.",
            offlineNoteText(pinakesDownSocialLoading, savedDate = "25 Nov, 09:12"),
        )
        assertEquals(
            "Checking people you follow for tags and posts.",
            offlineNoteText(
                PlacePageState(
                    place = ref,
                    loading = setOf(PlacePart.Social, PlacePart.Posts),
                    failed = setOf(PlacePart.Social, PlacePart.Posts),
                ),
                savedDate = null,
            ),
        )
        val pinakesDownNexusEmpty =
            PlacePageState(
                place = ref,
                social = PlaceSocial(emptyList(), emptyList(), 0, 0),
                loading = emptySet(),
                failed = setOf(PlacePart.Card),
            )
        assertEquals(
            "Place card could not load.",
            offlineNoteText(pinakesDownNexusEmpty, savedDate = null),
        )
        assertEquals(
            "Offline: showing the copy from 25 Nov, 09:12.",
            offlineNoteText(pinakesDownNexusEmpty, savedDate = "25 Nov, 09:12"),
        )
        val pinakesDownNexusTagsOnly =
            pinakesDownNexusEmpty.copy(social = PlaceSocial(listOf(tag), emptyList(), 0, 0))
        assertEquals(
            "Showing tags (no place card).",
            offlineNoteText(pinakesDownNexusTagsOnly, savedDate = null),
        )
        assertEquals(
            "Place details are from 25 Nov, 09:12.",
            offlineNoteText(pinakesDownNexusTagsOnly, savedDate = "25 Nov, 09:12"),
        )
        val pinakesDownNexusPostsOnly =
            pinakesDownNexusEmpty.copy(posts = listOf(post))
        assertEquals(
            "Showing posts (no place card).",
            offlineNoteText(pinakesDownNexusPostsOnly, savedDate = null),
        )
        val pinakesDownNexusUp =
            pinakesDownNexusTagsOnly.copy(posts = listOf(post), photos = listOf(photo))
        assertEquals(
            "Showing tags and posts (no place card).",
            offlineNoteText(pinakesDownNexusUp, savedDate = null),
        )
        assertEquals(
            "Place details are from 25 Nov, 09:12.",
            offlineNoteText(pinakesDownNexusUp, savedDate = "25 Nov, 09:12"),
        )
        val card =
            PlaceCardInfo(
                id = "1",
                uri = ref.uri,
                name = "Café",
                type = null,
                category = null,
                address = null,
                lat = 47.37,
                lon = 8.54,
                description = null,
                image = null,
                credits = emptyList(),
                attribution = null,
                alsoOn = emptyList(),
                refs = emptyList(),
                collections = 0,
                facts = emptyMap(),
            )
        assertEquals(
            "Place details are from 25 Nov, 09:12.",
            offlineNoteText(pinakesDownNexusUp.copy(card = card), savedDate = "25 Nov, 09:12"),
        )
        val followedBothDown =
            PlacePageState(
                place = ref,
                social = PlaceSocial(listOf(tag), emptyList(), 1, 0),
                posts = listOf(post),
                loading = emptySet(),
                failed = setOf(PlacePart.Card, PlacePart.Social, PlacePart.Posts),
                followedFallback = true,
            )
        assertEquals(
            "Showing tags and posts from people you follow (no place card).",
            offlineNoteText(followedBothDown, savedDate = null),
        )
        assertEquals(
            "Showing tags from people you follow (no place card).",
            offlineNoteText(followedBothDown.copy(posts = emptyList()), savedDate = null),
        )
        assertEquals(
            "Showing posts from people you follow (no place card).",
            offlineNoteText(followedBothDown.copy(social = null), savedDate = null),
        )
        assertEquals(
            "Place details are from 25 Nov, 09:12.",
            offlineNoteText(followedBothDown.copy(card = card), savedDate = "25 Nov, 09:12"),
        )
        assertEquals(
            "Some of this is from 25 Nov, 09:12.",
            offlineNoteText(followedBothDown, savedDate = "25 Nov, 09:12"),
        )
        assertEquals(
            "Showing tags and posts from people you follow. Those of others could not load.",
            offlineNoteText(followedBothDown.copy(failed = setOf(PlacePart.Social, PlacePart.Posts)), savedDate = null),
        )
        assertEquals(
            "Some of this is from 25 Nov, 09:12.",
            offlineNoteText(followedBothDown.copy(failed = setOf(PlacePart.Social, PlacePart.Posts)), savedDate = "25 Nov, 09:12"),
        )
        assertEquals(
            "Showing the place card only (tags and posts could not load).",
            offlineNoteText(
                PlacePageState(place = ref, card = card, loading = emptySet(), failed = setOf(PlacePart.Social, PlacePart.Posts)),
                savedDate = null,
            ),
        )
        assertEquals(
            "Some of this is from 25 Nov, 09:12.",
            offlineNoteText(
                followedBothDown.copy(keptDetails = KeptDetails(mapOf("wikipedia" to "de:Foo"), fetchedAt = 5_000)),
                savedDate = "25 Nov, 09:12",
            ),
        )
        assertEquals(
            "Tags and posts could not load.",
            offlineNoteText(
                PlacePageState(place = ref, loading = emptySet(), failed = setOf(PlacePart.Social, PlacePart.Posts)),
                savedDate = null,
            ),
        )
    }

    @Test
    fun stopCategoryReadsOsmVehicleTagsAndFallsBackToDepartureModes() {
        fun card(
            uri: String,
            name: String,
            category: String,
            point: GeoPoint,
            facts: Map<String, String> = emptyMap(),
        ) = PlaceCardInfo(
            id = "c1",
            uri = uri,
            name = name,
            type = "Place",
            category = category,
            address = null,
            lat = point.lat,
            lon = point.lon,
            description = null,
            image = null,
            credits = emptyList(),
            attribution = null,
            alsoOn = emptyList(),
            refs = emptyList(),
            collections = 0,
            facts = facts,
        )

        val now = 1_795_608_000L
        val damCombinedPoint = GeoPoint(52.3735765, 4.8915153)
        val damCombinedRef =
            PlaceRef(
                "https://www.openstreetmap.org/node/9140785825",
                "Dam",
                damCombinedPoint,
                OsmId(OsmType.Node, 9140785825),
                PlaceSource.Map,
                category = "Bus stop",
            )
        // 1. OSM node 9140785825 (highway=bus_stop + tram=yes + bus=yes): "Tram and bus stop" from facts,
        // both before departures and when only tram departures happen to be listed.
        val damCombinedPage =
            PlacePageState(
                place = damCombinedRef,
                card =
                    card(
                        damCombinedRef.uri,
                        "Dam",
                        "highway/bus_stop",
                        damCombinedPoint,
                        mapOf("highway" to "bus_stop", "tram" to "yes", "bus" to "yes"),
                    ),
            )
        assertEquals("Tram and bus stop", damCombinedPage.categoryText())
        val damTramBoard =
            DeparturesState(
                TransitStop("Dam", damCombinedPoint),
                StopBoard(
                    "Amsterdam, Dam",
                    listOf(
                        Departure("17", "Centraal Station", now + 60, mode = TransitLegMode.Tram),
                        Departure("2", "Centraal Station", now + 180, mode = TransitLegMode.Tram),
                        Departure("24", "De Boelelaan", now + 240, mode = TransitLegMode.Tram),
                    ),
                ),
                loading = false,
            )
        assertEquals("Tram and bus stop", damCombinedPage.categoryText(damTramBoard))
        // Also works from kept offline details when the Pinakes card brings no facts.
        val damOfflinePage =
            PlacePageState(
                place = damCombinedRef,
                card = card(damCombinedRef.uri, "Dam", "highway/bus_stop", damCombinedPoint),
                keptDetails = KeptDetails(mapOf("tram" to "yes", "bus" to "yes"), fetchedAt = 1_000L),
            )
        assertEquals("Tram and bus stop", damOfflinePage.categoryText())
        // Also works from search-carried facts when the Pinakes card carries partial OSM details.
        val damPartialCardPage =
            PlacePageState(
                place = damCombinedRef.copy(facts = mapOf("tram" to "yes", "bus" to "yes")),
                card = card(damCombinedRef.uri, "Dam", "highway/bus_stop", damCombinedPoint, mapOf("wheelchair" to "yes")),
            )
        assertEquals("Tram and bus stop", damPartialCardPage.categoryText())

        // 2. OSM node 6841654483 (highway=bus_stop + bus=yes): says "Bus stop" until Dam's tram departures arrive.
        val damBusNodePoint = GeoPoint(52.3735426, 4.8936043)
        val damBusNodeRef =
            PlaceRef(
                "https://www.openstreetmap.org/node/6841654483",
                "Dam",
                damBusNodePoint,
                OsmId(OsmType.Node, 6841654483),
                PlaceSource.Map,
                category = "Bus stop",
            )
        val damBusNodePage =
            PlacePageState(
                place = damBusNodeRef,
                card =
                    card(
                        damBusNodeRef.uri,
                        "Dam",
                        "highway/bus_stop",
                        damBusNodePoint,
                        mapOf("highway" to "bus_stop", "bus" to "yes"),
                    ),
            )
        assertEquals("Bus stop", damBusNodePage.categoryText())
        val damBusNodeTramBoard = damTramBoard.copy(stop = TransitStop("Dam", damBusNodePoint, StopKind.Bus))
        assertEquals("Tram stop", damBusNodePage.categoryText(damBusNodeTramBoard))
        // Without facts (e.g. Pinakes card has facts: null), tram + bus departures say "Tram and bus stop".
        val damNoFactsMixedBoard =
            DeparturesState(
                TransitStop("Dam", damBusNodePoint),
                StopBoard(
                    "Amsterdam, Dam",
                    listOf(
                        Departure("17", "Centraal Station", now + 60, mode = TransitLegMode.Tram),
                        Departure("N82", "Centraal Station", now + 180, mode = TransitLegMode.Bus),
                    ),
                ),
                loading = false,
            )
        assertEquals("Tram and bus stop", damBusNodePage.copy(card = null).categoryText(damNoFactsMixedBoard))

        // 3. A bus-only stop stays "Bus stop" both with bus=yes and with BUS departures.
        val busOnlyBoard =
            DeparturesState(
                TransitStop("Dam", damBusNodePoint, StopKind.Bus),
                StopBoard("Dam", listOf(Departure("22", "Sloterdijk", now + 60, mode = TransitLegMode.Bus))),
                loading = false,
            )
        assertEquals("Bus stop", damBusNodePage.categoryText(busOnlyBoard))

        // 4. A rail station with a tram stop stays "Station".
        val stationPoint = GeoPoint(52.5255, 13.3695)
        val stationRef =
            PlaceRef(
                "https://www.openstreetmap.org/node/3",
                "Berlin Hauptbahnhof",
                stationPoint,
                OsmId(OsmType.Node, 3),
                PlaceSource.Map,
                category = "Station",
            )
        val stationPage =
            PlacePageState(
                place = stationRef,
                card =
                    card(
                        stationRef.uri,
                        "Berlin Hauptbahnhof",
                        "railway/station",
                        stationPoint,
                        mapOf("railway" to "station", "train" to "yes", "tram" to "yes", "subway" to "yes"),
                    ),
            )
        val stationMixedBoard =
            DeparturesState(
                TransitStop("Berlin Hauptbahnhof", stationPoint, StopKind.Rail),
                StopBoard(
                    "Berlin Hbf",
                    listOf(
                        Departure("M10", "U Turmstr.", now + 60, mode = TransitLegMode.Tram),
                        Departure("RE9", "Angermünde", now + 120, mode = TransitLegMode.RegionalRail),
                    ),
                ),
                loading = false,
            )
        assertEquals("Station", stationPage.categoryText(stationMixedBoard))
        assertEquals("Station", stationPage.categoryText(damTramBoard.copy(stop = TransitStop("Berlin", stationPoint))))

        // An unpinned link without a resolved card point ignores stale departures from another point.
        val unpinnedLink =
            PlacePageState(PlaceRef("https://www.openstreetmap.org/node/5", "Dam", null, null, PlaceSource.LinkText, category = "Bus stop"))
        assertEquals("Bus stop", unpinnedLink.categoryText(damTramBoard))

        // Multi-mode formatting covers all six OSM tags in canonical order.
        val multiPlatform =
            PlacePageState(
                place =
                    PlaceRef(
                        "https://www.openstreetmap.org/node/4",
                        "Bürkliplatz",
                        damCombinedPoint,
                        null,
                        PlaceSource.Map,
                        category = "Platform",
                    ),
                keptDetails =
                    KeptDetails(
                        mapOf(
                            "tram" to "yes",
                            "bus" to "yes",
                            "trolleybus" to "yes",
                            "subway" to "yes",
                            "train" to "yes",
                            "ferry" to "yes",
                        ),
                        1_000L,
                    ),
            )
        assertEquals("Tram, bus, trolleybus, subway, train and ferry stop", multiPlatform.categoryText())
    }

    @Test
    fun fileDescriptionSuppressesRepeatedLinkedSummaryOnceCardAnswers() {
        fun linkedRef(description: String?) =
            PlaceRef(
                uri = "https://www.openstreetmap.org/node/1234",
                name = "Café Schober",
                point = GeoPoint(47.37171, 8.54513),
                osm = OsmId(OsmType.Node, 1234),
                source = PlaceSource.Map,
                description = description,
            )

        fun card(
            category: String? = "amenity/cafe",
            type: String? = null,
            address: String? = "Napfgasse 4, 8001 Zürich",
        ) = PlaceCardInfo(
            id = "c1",
            uri = "https://www.openstreetmap.org/node/1234",
            name = "Café Schober",
            type = type,
            category = category,
            address = address,
            lat = 47.37171,
            lon = 8.54513,
            description = null,
            image = null,
            credits = emptyList(),
            attribution = null,
            alsoOn = emptyList(),
            refs = emptyList(),
            collections = 0,
            facts = emptyMap(),
        )

        // Exact Collection summary and shorter/offline-locality summaries are suppressed once the card answers.
        assertNull(
            PlacePageState(linkedRef("Café · Napfgasse 4, 8001 Zürich"), card = card()).fileDescription(),
        )
        assertNull(
            PlacePageState(linkedRef("Café · Napfgasse 4"), card = card()).fileDescription(),
        )
        assertNull(
            PlacePageState(linkedRef("Café · Hottingen, Zürich"), card = card()).fileDescription(),
        )
        assertNull(
            PlacePageState(linkedRef("Café"), card = card(address = null)).fileDescription(),
        )
        assertNull(
            PlacePageState(linkedRef("Napfgasse 4, 8001 Zürich"), card = card(category = null)).fileDescription(),
        )
        assertNull(
            PlacePageState(
                linkedRef("Café · Hottingen, Zürich"),
                card = card(address = null),
                locality = "Hottingen, Zürich",
            ).fileDescription(),
        )

        // Stop summaries exported as "Bus stop · ..." are also suppressed once departures refine the stop kind.
        val stopPoint = GeoPoint(47.3769, 8.5417)
        val stopBoard =
            DeparturesState(
                TransitStop("Paradeplatz", stopPoint),
                StopBoard(
                    "Zürich, Paradeplatz",
                    listOf(
                        Departure("2", "Tiefenbrunnen", 1_795_608_060L, mode = TransitLegMode.Tram),
                        Departure("13", "Albisgüetli", 1_795_608_120L, mode = TransitLegMode.Tram),
                    ),
                ),
                loading = false,
            )
        assertNull(
            PlacePageState(
                linkedRef("Bus stop · Paradeplatz").copy(point = stopPoint),
                card = card(category = "highway/bus_stop", address = "Paradeplatz, 8001 Zürich"),
            ).fileDescription(stopBoard),
        )

        // Offline / missing card, missing address in card, and genuine file notes stay visible.
        assertEquals(
            "Café · Napfgasse 4, 8001 Zürich",
            PlacePageState(linkedRef("Café · Napfgasse 4, 8001 Zürich"), card = null).fileDescription(),
        )
        assertEquals(
            "Café · Napfgasse 4, 8001 Zürich",
            PlacePageState(linkedRef("Café · Napfgasse 4, 8001 Zürich"), card = card(address = null)).fileDescription(),
        )
        assertEquals(
            "Best espresso in town · Cash only",
            PlacePageState(linkedRef("Best espresso in town · Cash only"), card = card()).fileDescription(),
        )
        assertEquals(
            "Bring cash",
            PlacePageState(linkedRef("Bring cash"), card = card()).fileDescription(),
        )
        assertEquals(
            "Café · Cash only",
            PlacePageState(linkedRef("Café · Cash only"), card = card()).fileDescription(),
        )
        assertEquals(
            "Meet at 18:00 · Napfgasse 4, 8001 Zürich",
            PlacePageState(linkedRef("Meet at 18:00 · Napfgasse 4, 8001 Zürich"), card = card()).fileDescription(),
        )
        assertEquals(
            "Café · Napfgasse 4\nBring cash",
            PlacePageState(linkedRef("Café · Napfgasse 4\nBring cash"), card = card()).fileDescription(),
        )
        assertEquals(
            "Coffee shop · Napfgasse 4, 8001 Zürich",
            PlacePageState(
                linkedRef("Coffee shop · Napfgasse 4, 8001 Zürich"),
                card = card(category = null, type = "Place"),
            ).fileDescription(),
        )
        assertEquals(
            "Photo stop",
            PlacePageState(
                linkedRef("Photo stop").copy(point = stopPoint),
                card = card(category = "highway/bus_stop", address = "Paradeplatz, 8001 Zürich"),
            ).fileDescription(stopBoard),
        )
        assertEquals(
            "Main",
            PlacePageState(linkedRef("Main"), card = card(address = "Main Street 1, Zürich")).fileDescription(),
        )
        assertNull(PlacePageState(linkedRef("   "), card = null).fileDescription())

        // Plain GPX waypoints (no OSM link) always keep their description.
        val plain =
            PlaceRef(
                uri = "geo:47.3497,8.4914",
                name = "Uto Kulm",
                point = GeoPoint(47.3497, 8.4914),
                osm = null,
                source = PlaceSource.Coordinates,
                category = "Waypoint",
                description = "Waypoint",
            )
        assertEquals("Waypoint", PlacePageState(plain, card = null).fileDescription())
    }

    @Test
    fun bareHouseNumberResolvesToStreetAndNumberEverywhere() {
        val point = GeoPoint(47.065, 8.408)
        val bareRefWithAddress =
            PlaceRef(
                uri = "https://www.openstreetmap.org/way/196957343",
                name = "22",
                point = point,
                osm = OsmId(OsmType.Way, 196957343),
                source = PlaceSource.Map,
                address = "Gotthardstrasse 22, 6415 Arth",
            )
        assertEquals("Gotthardstrasse 22", bareRefWithAddress.title)

        val bareCardWithFacts =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/way/196957343",
                        name = "22",
                        point = point,
                        osm = OsmId(OsmType.Way, 196957343),
                        source = PlaceSource.Map,
                    ),
                card =
                    PlaceCardInfo(
                        id = "c22",
                        uri = "https://www.openstreetmap.org/way/196957343",
                        name = "22",
                        type = "Place",
                        category = "building/house",
                        address = null,
                        lat = point.lat,
                        lon = point.lon,
                        description = null,
                        image = null,
                        credits = emptyList(),
                        attribution = null,
                        alsoOn = emptyList(),
                        refs = emptyList(),
                        collections = 0,
                        facts = mapOf("addr:street" to "Luzernerstrasse", "addr:housenumber" to "22"),
                    ),
            )
        assertEquals("Luzernerstrasse 22", bareCardWithFacts.title)
        val bareCard = requireNotNull(bareCardWithFacts.card)

        val bareCardWithAddressOnly =
            bareCardWithFacts.copy(
                card = bareCard.copy(address = "Seestrasse 22, 6402 Merlischachen", facts = emptyMap()),
            )
        assertEquals("Seestrasse 22", bareCardWithAddressOnly.title)

        val photonStreetWithBareCard =
            PlacePageState(
                place = bareRefWithAddress.copy(name = "Dorfstrasse 22", address = null),
                card = bareCard.copy(facts = emptyMap()),
            )
        assertEquals("Dorfstrasse 22", photonStreetWithBareCard.title)

        val realNamedNumber =
            bareCardWithFacts.copy(
                card = bareCard.copy(name = "Café 1842"),
            )
        assertEquals("Café 1842", realNamedNumber.title)

        val offlineKeptFactsWithoutCard =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/way/196957343",
                        name = "22",
                        point = point,
                        osm = OsmId(OsmType.Way, 196957343),
                        source = PlaceSource.Map,
                    ),
                card = null,
                keptDetails = KeptDetails(mapOf("addr:street" to "Rigistrasse", "addr:housenumber" to "22"), 1_000L),
            )
        assertEquals("Rigistrasse 22", offlineKeptFactsWithoutCard.title)

        // Restaurant "22" and bus stop "4" keep their real numeric names.
        val restaurant22 =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/9001",
                        name = "22",
                        point = point,
                        osm = OsmId(OsmType.Node, 9001),
                        source = PlaceSource.Map,
                        category = "Restaurant",
                        address = "Bahnhofstrasse 5, 8001 Zürich",
                    ),
                card =
                    bareCard.copy(
                        uri = "https://www.openstreetmap.org/node/9001",
                        name = "22",
                        type = "Restaurant",
                        category = "amenity/restaurant",
                        address = "Bahnhofstrasse 22, 8001 Zürich",
                        facts = mapOf("amenity" to "restaurant", "addr:street" to "Bahnhofstrasse", "addr:housenumber" to "22"),
                    ),
            )
        assertEquals("22", restaurant22.place.title)
        assertEquals("22", restaurant22.title)

        val busStop4 =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/9002",
                        name = "4",
                        point = point,
                        osm = OsmId(OsmType.Node, 9002),
                        source = PlaceSource.Map,
                        category = "Bus stop",
                        address = "Bahnhofstrasse 4, 8001 Zürich",
                    ),
                card =
                    bareCard.copy(
                        uri = "https://www.openstreetmap.org/node/9002",
                        name = "4",
                        type = "BusStop",
                        category = "highway/bus_stop",
                        address = "Bahnhofstrasse 4, 8001 Zürich",
                        facts = mapOf("highway" to "bus_stop", "addr:street" to "Bahnhofstrasse", "addr:housenumber" to "4"),
                    ),
            )
        assertEquals("4", busStop4.place.title)
        assertEquals("4", busStop4.title)

        // Building "22" with addr:housenumber = "5" (not matching "22") keeps "22".
        val building22AtNumber5 =
            bareCardWithFacts.copy(
                card =
                    bareCard.copy(
                        facts = mapOf("addr:street" to "Bahnhofstrasse", "addr:housenumber" to "5"),
                    ),
            )
        assertEquals("22", building22AtNumber5.title)

        // Tapped vector-tile POI features keep numeric names for POIs/stops and resolve bare building numbers.
        assertEquals(
            "22",
            to.pubky.maps.map
                .tappedPlace(
                    id = 90010,
                    properties =
                        mapOf(
                            "name" to "22",
                            "amenity" to "restaurant",
                            "addr:street" to "Bahnhofstrasse",
                            "addr:housenumber" to "5",
                        ),
                    point = point,
                )?.name,
        )
        assertEquals(
            "4",
            to.pubky.maps.map
                .tappedPlace(
                    id = 90020,
                    properties =
                        mapOf(
                            "name" to "4",
                            "class" to "bus",
                            "subclass" to "bus_stop",
                            "addr:street" to "Bahnhofstrasse",
                            "addr:housenumber" to "4",
                        ),
                    point = point,
                )?.name,
        )
        assertEquals(
            "Bahnhofstrasse 22",
            to.pubky.maps.map
                .tappedPlace(
                    id = 90030,
                    properties =
                        mapOf(
                            "name" to "22",
                            "building" to "house",
                            "addr:street" to "Bahnhofstrasse",
                            "addr:housenumber" to "22",
                        ),
                    point = point,
                )?.name,
        )
        assertEquals(
            "22",
            to.pubky.maps.map
                .tappedPlace(
                    id = 90031,
                    properties = mapOf("name" to "22", "building" to "house", "addr:street" to "Bahnhofstrasse", "addr:housenumber" to "5"),
                    point = point,
                )?.name,
        )
        assertEquals(
            "Bahnhofstrasse 22",
            to.pubky.maps.map
                .tappedPlace(
                    id = 90032,
                    properties =
                        mapOf(
                            "name" to "22",
                            "class" to "building",
                            "subclass" to "yes",
                            "addr:street" to "Bahnhofstrasse",
                            "addr:housenumber" to "22",
                        ),
                    point = point,
                )?.name,
        )

        // Restaurant mapped on a building way keeps its numeric name because schemaType is Restaurant.
        assertEquals(
            "22",
            resolveAddressPlaceName(
                name = "22",
                street = "Bahnhofstrasse",
                houseNumber = "22",
                osmKey = "building",
                osmValue = "yes",
                schemaType = "Restaurant",
            ),
        )
    }

    @Test
    fun lightRailMonorailFunicularAndAerialwayStationNamePlatformsBeforeDeparturesArrive() {
        val point = GeoPoint(47.37, 8.54)

        fun platform(facts: Map<String, String>) =
            PlacePageState(
                place =
                    PlaceRef(
                        "https://www.openstreetmap.org/node/88",
                        "Platform 1",
                        point,
                        OsmId(OsmType.Node, 88),
                        PlaceSource.Map,
                        category = "Platform",
                    ),
                keptDetails = KeptDetails(facts, fetchedAt = 1_000L),
            )
        assertEquals("Light rail stop", platform(mapOf("light_rail" to "yes")).categoryText())
        assertEquals("Monorail stop", platform(mapOf("monorail" to "yes")).categoryText())
        assertEquals("Funicular stop", platform(mapOf("funicular" to "yes")).categoryText())
        assertEquals("Cable car stop", platform(mapOf("aerialway" to "station")).categoryText())
        assertEquals("Cable car stop", platform(mapOf("aerialway" to "yes")).categoryText())

        val now = 1_800_000_000L
        val cableBoard =
            DeparturesState(
                TransitStop("Felsenegg", point),
                StopBoard("Felsenegg", listOf(Departure("LAF", "Adliswil", now + 60, mode = TransitLegMode.CableCar))),
                loading = false,
            )
        assertEquals("Cable car stop", platform(emptyMap()).categoryText(cableBoard))
    }

    @Test
    fun summaryUsesLoadedDeparturesToRefineStopKindAndAllowsRefiningGenericStops() {
        val damPoint = GeoPoint(52.3735426, 4.8936043)
        val damBus =
            PlacePageState(
                place =
                    PlaceRef(
                        "https://www.openstreetmap.org/node/6841654483",
                        "Dam",
                        damPoint,
                        OsmId(OsmType.Node, 6841654483),
                        PlaceSource.Map,
                        address = "Dam, Amsterdam",
                        category = "Bus stop",
                    ),
                loading = emptySet(),
            )
        val tramBoard =
            DeparturesState(
                TransitStop("Dam", damPoint, StopKind.Bus),
                StopBoard("Dam", listOf(Departure("17", "Centraal Station", 1_800_000_060L, mode = TransitLegMode.Tram))),
                loading = false,
            )
        assertEquals("Bus stop · Dam, Amsterdam", damBus.summary)
        assertEquals("Tram stop · Dam, Amsterdam", damBus.summary(tramBoard))

        assertTrue(isRefinedStopSummary("Bus stop · Dam, Amsterdam", "Tram stop · Dam, Amsterdam"))
        assertTrue(isRefinedStopSummary("Platform", "Cable car stop · Felsenegg"))
        assertTrue(isRefinedStopSummary("Tram and bus stop · Dam", "Tram, bus and ferry stop · Dam"))
        assertTrue(isRefinedStopSummary("Light rail stop · X", "Light rail and bus stop · X"))
        assertFalse(isRefinedStopSummary("Light rail stop · X", "Train stop · X"))
        assertFalse(isRefinedStopSummary("Bus stop · Dam, Amsterdam", "Tram stop"))
        assertFalse(isRefinedStopSummary("Tram stop · Dam, Amsterdam", "Bus stop · Dam, Amsterdam"))
        assertFalse(isRefinedStopSummary("Café · Limmatquai", "Tram stop · Limmatquai"))
    }
}
