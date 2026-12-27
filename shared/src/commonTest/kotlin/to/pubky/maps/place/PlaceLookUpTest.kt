package to.pubky.maps.place

import to.pubky.maps.config.LookUpSite
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PlaceLookUpTest {
    private val allSites = LookUpSite.entries.toSet()

    private fun osmPlace(
        name: String? = "Example",
        category: String? = null,
        address: String? = null,
        locality: String? = null,
        source: PlaceSource = PlaceSource.Pinakes,
    ) = PlaceRef(
        uri = "https://www.openstreetmap.org/node/100",
        name = name,
        point = GeoPoint(47.0502, 8.3093),
        osm = OsmId(OsmType.Node, 100),
        source = source,
        address = address,
        category = category,
        locality = locality,
    )

    private fun card(
        name: String? = "Example",
        category: String? = null,
        type: String? = null,
        typePath: List<String> = emptyList(),
        address: String? = null,
        alsoOn: List<AlsoOnLink> = emptyList(),
        facts: Map<String, String> = emptyMap(),
        event: CardEvent? = null,
    ) = PlaceCardInfo(
        id = "card-1",
        uri = "https://www.openstreetmap.org/node/100",
        name = name,
        type = type,
        category = category,
        address = address,
        lat = 47.0502,
        lon = 8.3093,
        description = null,
        image = null,
        credits = emptyList(),
        attribution = "© OpenStreetMap contributors (ODbL)",
        alsoOn = alsoOn,
        refs = listOf("https://www.openstreetmap.org/node/100"),
        collections = 0,
        facts = facts,
        typePath = typePath,
        event = event,
    )

    @Test
    fun hotelsGetBookingTripadvisorAndGoogleMaps() {
        val page =
            PlacePageState(
                place = osmPlace(name = "Hotel Schweizerhof", category = "Hotel"),
                card = card(name = "Hotel Schweizerhof", category = "tourism/hotel", address = "Schweizerhofquai 3, 6002 Luzern"),
                loading = emptySet(),
            )
        val links = placeLookUpLinks(page, allSites)
        assertEquals(listOf(LookUpSite.BookingCom, LookUpSite.Tripadvisor, LookUpSite.GoogleMaps), links.map { it.site })
        assertEquals(listOf("Search on Booking.com", "Search on Tripadvisor", "Search on Google Maps"), links.map { it.label })
        assertTrue(links.none { it.isExactMatch })
        assertEquals(
            "https://www.booking.com/searchresults.html?ss=Hotel+Schweizerhof+Luzern",
            links[0].url,
        )
        assertEquals(
            "https://www.tripadvisor.com/Search?q=Hotel+Schweizerhof+Luzern",
            links[1].url,
        )
        assertEquals(
            "https://www.google.com/maps/search/?api=1&query=Hotel+Schweizerhof+Luzern",
            links[2].url,
        )
        // No affiliate codes in generated search URLs.
        links.forEach { link ->
            assertFalse("aid=" in link.url, link.url)
            assertFalse("partner" in link.url, link.url)
            assertFalse("utm_" in link.url, link.url)
        }
    }

    @Test
    fun foodAndSightsGetTripadvisorAndGoogleMapsOnly() {
        val food =
            PlacePageState(
                place = osmPlace(name = "Dishoom", category = "Restaurant", address = "12 Upper St Martin's Lane, WC2H 9FB London"),
                card = card(name = "Dishoom", category = "amenity/restaurant"),
                loading = emptySet(),
            )
        val foodLinks = placeLookUpLinks(food, allSites)
        assertEquals(listOf(LookUpSite.Tripadvisor, LookUpSite.GoogleMaps), foodLinks.map { it.site })
        assertEquals("https://www.tripadvisor.com/Search?q=Dishoom+London", foodLinks[0].url)
        assertEquals("https://www.google.com/maps/search/?api=1&query=Dishoom+London", foodLinks[1].url)

        val sight =
            PlacePageState(
                place = osmPlace(name = "東京国立博物館", category = "Museum", address = "13-9 Uenokoen, Taito-ku, 110-8712 Tokyo"),
                card = card(name = "東京国立博物館", category = "tourism/museum"),
                loading = emptySet(),
            )
        val sightLinks = placeLookUpLinks(sight, allSites)
        assertEquals(listOf(LookUpSite.Tripadvisor, LookUpSite.GoogleMaps), sightLinks.map { it.site })
        assertTrue(sightLinks[0].url.startsWith("https://www.tripadvisor.com/Search?q="))
        assertTrue(sightLinks[1].url.startsWith("https://www.google.com/maps/search/?api=1&query="))
        assertTrue("Tokyo" in lookUpQuery(sight).orEmpty())

        val saoPaulo =
            PlacePageState(
                place = osmPlace(name = "MASP", category = "Museum", address = "Av. Paulista 1578, São Paulo, 01310-200"),
                card = card(name = "MASP", category = "tourism/museum"),
                loading = emptySet(),
            )
        assertEquals("MASP São Paulo", lookUpQuery(saoPaulo))

        val sydney =
            PlacePageState(
                place = osmPlace(name = "Sydney Opera House", category = "Attraction", address = "Bennelong Point, Sydney, NSW 2000"),
                card = card(name = "Sydney Opera House", category = "tourism/attraction"),
                loading = emptySet(),
            )
        assertEquals("Sydney Opera House", lookUpQuery(sydney))

        val artGallerySydney =
            PlacePageState(
                place = osmPlace(name = "Art Gallery of NSW", category = "Museum", address = "Art Gallery Rd, Sydney, NSW 2000"),
                card = card(name = "Art Gallery of NSW", category = "tourism/museum"),
                loading = emptySet(),
            )
        assertEquals("Art Gallery of NSW Sydney", lookUpQuery(artGallerySydney))

        val toronto =
            PlacePageState(
                place = osmPlace(name = "Royal York", category = "Hotel", address = "100 Front St W, Toronto, ON M5J 1E3"),
                card = card(name = "Royal York", category = "tourism/hotel"),
                loading = emptySet(),
            )
        assertEquals("Royal York Toronto", lookUpQuery(toronto))

        val ukTrailing =
            PlacePageState(
                place = osmPlace(name = "The Wolseley", category = "Restaurant", address = "160 Piccadilly, London, W1J 9EB"),
                card = card(name = "The Wolseley", category = "amenity/restaurant"),
                loading = emptySet(),
            )
        assertEquals("The Wolseley London", lookUpQuery(ukTrailing))
    }

    @Test
    fun citiesShopsTransitEventsAndDroppedPinsGetNone() {
        val city =
            PlacePageState(
                place = osmPlace(name = "Zürich", category = "place/city"),
                card = card(name = "Zürich", category = "place/city", typePath = listOf("Thing", "Place", "AdministrativeArea", "City")),
                loading = emptySet(),
            )
        assertEquals(emptyList(), placeLookUpLinks(city, allSites))

        val pharmacy =
            PlacePageState(
                place = osmPlace(name = "Bahnhof Apotheke", category = "Pharmacy"),
                card = card(name = "Bahnhof Apotheke", category = "amenity/pharmacy"),
                loading = emptySet(),
            )
        assertEquals(emptyList(), placeLookUpLinks(pharmacy, allSites))

        val transit =
            PlacePageState(
                place = osmPlace(name = "Luzern", category = "Station"),
                card = card(name = "Luzern", category = "railway/station"),
                loading = emptySet(),
            )
        assertEquals(emptyList(), placeLookUpLinks(transit, allSites))

        val droppedPin =
            PlacePageState(
                place = PlaceRef("geo:47.37,8.54", null, GeoPoint(47.37, 8.54), null, PlaceSource.Coordinates),
                loading = emptySet(),
            )
        assertEquals(emptyList(), placeLookUpLinks(droppedPin, allSites))

        val building =
            PlacePageState(
                place = osmPlace(name = "Office Block", category = "Building"),
                loading = emptySet(),
            )
        assertEquals(emptyList(), placeLookUpLinks(building, allSites))

        val event =
            PlacePageState(
                place = osmPlace(name = "Jazz Night", category = "Event"),
                card =
                    card(
                        name = "Jazz Night",
                        type = "Event",
                        typePath = listOf("Thing", "Event"),
                        event = CardEvent(startMillis = 1_800_000_000_000L),
                    ),
                loading = emptySet(),
            )
        assertEquals(emptyList(), placeLookUpLinks(event, allSites))

        val loadingEvent =
            PlacePageState(
                place = osmPlace(name = "Jazz Night", category = "Event").copy(event = CardEvent(startMillis = 1_800_000_000_000L)),
                loading = setOf(PlacePart.Card),
            )
        assertEquals(emptyList(), placeLookUpLinks(loadingEvent, allSites))

        val loadedNonEventCard =
            PlacePageState(
                place = osmPlace(name = "Grand Hotel", category = "Hotel").copy(event = CardEvent(startMillis = 1_800_000_000_000L)),
                card = card(name = "Grand Hotel", type = "Hotel", category = "tourism/hotel"),
                loading = emptySet(),
            )
        assertTrue(placeLookUpLinks(loadedNonEventCard, allSites).isNotEmpty())

        val nightclub =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "overture:nightclub",
                        name = "Club Night",
                        point = GeoPoint(52.5, 13.4),
                        osm = null,
                        source = PlaceSource.Overture,
                        category = "Nightclub",
                    ),
                loading = emptySet(),
            )
        assertEquals(emptyList(), placeLookUpLinks(nightclub, allSites))
    }

    @Test
    fun exactLinksFromPinakesAlsoOnAndOsmTagsOpenThePageAndSaySo() {
        val page =
            PlacePageState(
                place = osmPlace(name = "Grand Hotel", category = "Hotel", address = "100 Main St, New York, NY 10001"),
                card =
                    card(
                        name = "Grand Hotel",
                        category = "tourism/hotel",
                        alsoOn =
                            listOf(
                                AlsoOnLink("Google Maps", "https://www.google.com/maps?cid=999", derived = true),
                                AlsoOnLink("Wikidata", "https://www.wikidata.org/wiki/Q123", derived = true),
                            ),
                        facts =
                            mapOf(
                                "website:booking" to "https://www.booking.com/hotel/us/grand.html",
                                "contact:tripadvisor" to "www.tripadvisor.com/Hotel_Review-g60763-d123.html",
                            ),
                    ),
                loading = emptySet(),
            )
        val links = placeLookUpLinks(page, allSites)
        assertEquals(listOf("Booking.com", "Tripadvisor", "Google Maps"), links.map { it.label })
        assertTrue(links.all { it.isExactMatch })
        assertEquals("https://www.booking.com/hotel/us/grand.html", links[0].url)
        assertEquals("https://www.tripadvisor.com/Hotel_Review-g60763-d123.html", links[1].url)
        assertEquals("https://www.google.com/maps?cid=999", links[2].url)
    }

    @Test
    fun ownBookingEngineAndBadTripadvisorTagsDoNotClaimExactMatches() {
        val page =
            PlacePageState(
                place = osmPlace(name = "Hotel Krone", category = "Hotel"),
                card =
                    card(
                        name = "Hotel Krone",
                        category = "tourism/hotel",
                        address = "10001 Berlin",
                        facts =
                            mapOf(
                                "website:booking" to "https://book.hotelkrone.example/rooms",
                                "contact:tripadvisor" to "https://tripadvisor.com.evil.example/fake",
                            ),
                    ),
                loading = emptySet(),
            )
        val links = placeLookUpLinks(page, allSites)
        assertEquals(listOf("Search on Booking.com", "Search on Tripadvisor", "Search on Google Maps"), links.map { it.label })
        assertEquals("https://www.booking.com/searchresults.html?ss=Hotel+Krone+Berlin", links[0].url)
        assertTrue(links.none { it.isExactMatch })
        assertNull(OsmDetails.tripadvisorLink("javascript:alert(1)"))
        assertNull(OsmDetails.tripadvisorLink("https://www.tripadvisor.com/"))
        assertNull(OsmDetails.tripadvisorLink("no"))
        assertNull(OsmDetails.tripadvisorLink("https://www.tripadvisor.com:99999/Hotel_Review-1"))
        assertNull(bookingComLink("https://.booking.com/hotel/de/krone.html"))
        assertEquals("https://www.booking.com/hotel/de/krone.html", bookingComLink("www.booking.com/hotel/de/krone.html"))
    }

    @Test
    fun reservationWebsiteAndSemicolonValuesAndSpoofedGoogleLinksAreHandledSafely() {
        val reservationBooking =
            PlacePageState(
                place = osmPlace(name = "Hotel Bellevue", category = "Hotel", address = "Kochergasse 3, 3011 Bern"),
                card =
                    card(
                        name = "Hotel Bellevue",
                        category = "tourism/hotel",
                        alsoOn =
                            listOf(
                                AlsoOnLink("Google Maps", "https://maps.google.evil.com/maps?cid=1", derived = true),
                                AlsoOnLink("Google Maps", "https://maps.google.co.uk/maps?cid=99", derived = true),
                            ),
                        facts =
                            mapOf(
                                "website:booking" to "https://book.bellevue.example",
                                "reservation:website" to "https://reserve.bellevue.example;https://www.booking.com/hotel/ch/bellevue.html",
                            ),
                    ),
                loading = emptySet(),
            )
        val links = placeLookUpLinks(reservationBooking, allSites)
        assertEquals(listOf("Booking.com", "Search on Tripadvisor", "Google Maps"), links.map { it.label })
        assertEquals("https://www.booking.com/hotel/ch/bellevue.html", links[0].url)
        assertEquals("https://maps.google.co.uk/maps?cid=99", links[2].url)

        // Opened directly from a Tripadvisor URL: treated as an exact match, not Search on Tripadvisor.
        val fromTripadvisor =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.tripadvisor.com/Restaurant_Review-g188113-d42",
                        name = "Kronenhalle",
                        point = GeoPoint(47.367, 8.546),
                        osm = null,
                        source = PlaceSource.Pinakes,
                        category = "Restaurant",
                    ),
                loading = emptySet(),
            )
        val taLinks = placeLookUpLinks(fromTripadvisor, allSites)
        assertEquals(listOf("Tripadvisor", "Search on Google Maps"), taLinks.map { it.label })
        assertEquals("https://www.tripadvisor.com/Restaurant_Review-g188113-d42", taLinks[0].url)
        assertTrue(taLinks[0].isExactMatch)
    }

    @Test
    fun offlineAndOverturePlacesUseCategoryAndLocality() {
        val offlineCafe =
            PlacePageState(
                place = osmPlace(name = "Café Schurter", category = "Café", source = PlaceSource.Map, locality = "Altstadt, Zürich"),
                failed = setOf(PlacePart.Card),
                loading = emptySet(),
                keptDetails = KeptDetails(mapOf("contact:tripadvisor" to "https://www.tripadvisor.com/Restaurant_Review-d42"), 1_000L),
            )
        val offlineLinks = placeLookUpLinks(offlineCafe, allSites)
        assertEquals(listOf("Tripadvisor", "Search on Google Maps"), offlineLinks.map { it.label })
        assertEquals("https://www.tripadvisor.com/Restaurant_Review-d42", offlineLinks[0].url)
        assertEquals("https://www.google.com/maps/search/?api=1&query=Caf%C3%A9+Schurter+Z%C3%BCrich", offlineLinks[1].url)

        val overtureBistro =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "overture:1",
                        name = "Bistro Mitte",
                        point = GeoPoint(52.52, 13.40),
                        osm = null,
                        source = PlaceSource.Overture,
                        category = "French restaurant",
                        locality = "Mitte, Berlin",
                    ),
                loading = emptySet(),
            )
        val ovLinks = placeLookUpLinks(overtureBistro, allSites)
        assertEquals(listOf("Search on Tripadvisor", "Search on Google Maps"), ovLinks.map { it.label })
        assertEquals("Bistro Mitte Berlin", lookUpQuery(overtureBistro))
    }

    @Test
    fun unnamedPlaceAndDisabledSettingsAreOmitted() {
        val unnamed =
            PlacePageState(
                place = osmPlace(name = null, category = "Restaurant"),
                card = card(name = null, category = "amenity/restaurant"),
                loading = emptySet(),
            )
        assertEquals(emptyList(), placeLookUpLinks(unnamed, allSites))

        val hotel =
            PlacePageState(
                place = osmPlace(name = "Hotel Zürich", category = "Hotel", address = "Bahnhofstrasse 1, 8001 Zürich"),
                card = card(name = "Hotel Zürich", category = "tourism/hotel"),
                loading = emptySet(),
            )
        // Name already contains town -> not repeated.
        assertEquals("Hotel Zürich", lookUpQuery(hotel))
        val onlyTripadvisor = placeLookUpLinks(hotel, setOf(LookUpSite.Tripadvisor))
        assertEquals(listOf(LookUpSite.Tripadvisor), onlyTripadvisor.map { it.site })
    }

    @Test
    fun typedFactsUpgradeBookingAndTripadvisorToExactMatchesWhenOsmLacksThem() {
        val hotel =
            PlacePageState(
                place = osmPlace(name = "Hotel Limmat", category = "Hotel", address = "Limmatquai 1, 8001 Zürich"),
                card = card(name = "Hotel Limmat", category = "tourism/hotel"),
                loading = emptySet(),
            )
        val links =
            placeLookUpLinks(
                page = hotel,
                enabledSites = allSites,
                typedFacts =
                    mapOf(
                        "website:booking" to "https://www.booking.com/hotel/ch/limmat.html",
                        "contact:tripadvisor" to "https://www.tripadvisor.com/Hotel_Review-g188113.html",
                    ),
            )
        val booking = links.first { it.site == LookUpSite.BookingCom }
        val tripadvisor = links.first { it.site == LookUpSite.Tripadvisor }
        assertTrue(booking.isExactMatch)
        assertEquals("https://www.booking.com/hotel/ch/limmat.html", booking.url)
        assertTrue(tripadvisor.isExactMatch)
        assertEquals("https://www.tripadvisor.com/Hotel_Review-g188113.html", tripadvisor.url)
    }
}
