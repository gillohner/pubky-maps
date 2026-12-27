package to.pubky.maps.map

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceFixtures
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.StopKind
import to.pubky.maps.place.TransitStop
import to.pubky.maps.place.isTransitStop
import to.pubky.maps.place.parsePinakesCard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Which place pages ask the timetable for departures, and for which stop. */
class DepartureStopTest {
    private val bahnhofplatz = GeoPoint(47.37717, 8.53951)

    private fun card(
        name: String,
        category: String?,
        point: GeoPoint?,
        types: List<String> = emptyList(),
    ) = PlaceCardInfo(
        id = "1",
        uri = "https://www.openstreetmap.org/node/1",
        name = name,
        type = types.lastOrNull(),
        category = category,
        address = null,
        lat = point?.lat,
        lon = point?.lon,
        description = null,
        image = null,
        credits = emptyList(),
        attribution = null,
        alsoOn = emptyList(),
        refs = emptyList(),
        collections = 0,
        facts = emptyMap(),
        typePath = types,
    )

    @Test
    fun aStopTappedOnTheMapIsAskedForAtOnceByItsNameAndPoint() {
        // OpenMapTiles (OpenFreeMap) and Shortbread (VersaTiles) tiles name a stop's kind each their way.
        val omt = tappedPlace(26093941, mapOf("name" to "Bahnhofplatz/HB", "class" to "railway", "subclass" to "tram_stop"), bahnhofplatz)!!
        assertEquals(TransitStop("Bahnhofplatz/HB", bahnhofplatz, StopKind.Rail), PlacePageState(omt).departureStop)
        val bus = tappedPlace(12345671, mapOf("name" to "Zürich, Central", "class" to "bus", "subclass" to "bus_stop"), bahnhofplatz)!!
        assertEquals(TransitStop("Zürich, Central", bahnhofplatz, StopKind.Bus), PlacePageState(bus).departureStop)
        val shortbread = tappedPlace(26093941, mapOf("name" to "Bahnhofplatz/HB", "kind" to "tram_stop"), bahnhofplatz)!!
        assertEquals(TransitStop("Bahnhofplatz/HB", bahnhofplatz, StopKind.Rail), PlacePageState(shortbread).departureStop)
        val ferry =
            tappedPlace(
                26093951,
                mapOf("name" to "Bürkliplatz", "class" to "ferry_terminal", "subclass" to "ferry_terminal"),
                bahnhofplatz,
            )!!
        assertEquals(TransitStop("Bürkliplatz", bahnhofplatz, StopKind.Ferry), PlacePageState(ferry).departureStop)
    }

    @Test
    fun aLinksStopIsAskedForOnceItsCardSaysWhatAndWhereItIs() {
        val node = OsmId(OsmType.Node, 2609394)
        val link = PlaceRef(node.url, null, null, node, PlaceSource.LinkText)
        assertNull(PlacePageState(link).departureStop)
        val station = card("Zürich HB", "railway/station", GeoPoint(47.37818, 8.54021))
        assertEquals(
            TransitStop("Zürich HB", GeoPoint(47.37818, 8.54021), StopKind.Rail),
            PlacePageState(link, card = station).departureStop,
        )
        val typed = card("Zürich HB", null, GeoPoint(47.37818, 8.54021), listOf("Thing", "Place", "CivicStructure", "TrainStation"))
        assertEquals(TransitStop("Zürich HB", GeoPoint(47.37818, 8.54021), StopKind.Rail), PlacePageState(link, card = typed).departureStop)
        val typeOnly = card("Zürich HB", null, GeoPoint(47.37818, 8.54021), emptyList()).copy(type = "TrainStation")
        assertEquals(
            TransitStop("Zürich HB", GeoPoint(47.37818, 8.54021), StopKind.Rail),
            PlacePageState(link, card = typeOnly).departureStop,
        )
        val pinakesResult =
            PlaceRef(
                "https://pinakes.test/1",
                "Zürich HB",
                GeoPoint(47.37818, 8.54021),
                null,
                PlaceSource.Pinakes,
                category = "Train station",
            )
        assertEquals(TransitStop("Zürich HB", GeoPoint(47.37818, 8.54021), StopKind.Rail), PlacePageState(pinakesResult).departureStop)
    }

    @Test
    fun theEmulatorFixturesStopCardIsAStop() {
        // scripts/ci/emulator-place.sh opens this card's link and expects its departures.
        val card = parsePinakesCard(PlaceFixtures.read("pinakes-card-bahnhofplatz.json"))
        val link = PlaceRef(card.uri, null, null, null, PlaceSource.LinkText)
        assertEquals(TransitStop("Bahnhofplatz/HB", bahnhofplatz, StopKind.Rail), PlacePageState(link, card = card).departureStop)
    }

    @Test
    fun otherPlacesAskNothingWhileStopsOutsideSwitzerlandAlsoAsk() {
        val cafe = tappedPlace(12345691, mapOf("name" to "Schober", "class" to "cafe", "subclass" to "cafe"), bahnhofplatz)!!
        assertNull(PlacePageState(cafe).departureStop)
        val munich =
            tappedPlace(
                12345681,
                mapOf("name" to "Marienplatz", "class" to "railway", "subclass" to "station"),
                GeoPoint(48.1372, 11.5755),
            )!!
        assertEquals(TransitStop("Marienplatz", GeoPoint(48.1372, 11.5755), StopKind.Rail), PlacePageState(munich).departureStop)
        val tokyoSubway =
            tappedPlace(
                21497616471L,
                mapOf("name" to "東京", "class" to "railway", "subclass" to "subway"),
                GeoPoint(35.6812546, 139.766706),
            )!!
        assertEquals(TransitStop("東京", GeoPoint(35.6812546, 139.766706), StopKind.Rail), PlacePageState(tokyoSubway).departureStop)
    }

    @Test
    fun aPointOfTheUsersOwnOrAMapViewAsksNothing() {
        val pin = PlaceRef("geo:47.37717,8.53951", "Tram stop", bahnhofplatz, null, PlaceSource.Coordinates, category = "Tram stop")
        assertNull(PlacePageState(pin).departureStop)
        val view =
            PlaceRef(
                "https://maps.app.goo.gl/x",
                "Bahnhofplatz",
                bahnhofplatz,
                null,
                PlaceSource.LinkText,
                pointIsView = true,
                category = "Tram stop",
            )
        assertNull(PlacePageState(view).departureStop)
    }

    @Test
    fun stopFactsRefineStopKindForCombinedAndBusOnlyPlatforms() {
        val damPoint = GeoPoint(52.3735765, 4.8915153)
        val damLink = PlaceRef("https://www.openstreetmap.org/node/9140785825", "Dam", damPoint, null, PlaceSource.LinkText)
        val combinedDam =
            card("Dam", "highway/bus_stop", damPoint).copy(
                facts = mapOf("highway" to "bus_stop", "tram" to "yes", "bus" to "yes"),
            )
        // Combined tram + bus platform leaves StopKind neutral so nearby TRAM platforms are not ranked below buses.
        assertEquals(TransitStop("Dam", damPoint, null), PlacePageState(damLink, card = combinedDam).departureStop)

        val busOnlyPoint = GeoPoint(52.3735426, 4.8936043)
        val busOnlyLink = PlaceRef("https://www.openstreetmap.org/node/6841654483", "Dam", busOnlyPoint, null, PlaceSource.LinkText)
        val busOnlyDam =
            card("Dam", "highway/bus_stop", busOnlyPoint).copy(
                facts = mapOf("highway" to "bus_stop", "bus" to "yes"),
            )
        assertEquals(TransitStop("Dam", busOnlyPoint, StopKind.Bus), PlacePageState(busOnlyLink, card = busOnlyDam).departureStop)

        // A rail station carrying tram=yes and train=yes stays StopKind.Rail.
        val stationLink = PlaceRef("https://www.openstreetmap.org/node/3", null, null, null, PlaceSource.LinkText)
        val station =
            card("Zürich HB", "railway/station", bahnhofplatz).copy(
                facts = mapOf("railway" to "station", "train" to "yes", "tram" to "yes", "bus" to "yes"),
            )
        assertEquals(TransitStop("Zürich HB", bahnhofplatz, StopKind.Rail), PlacePageState(stationLink, card = station).departureStop)

        // The same station offline, known only from the map and the details kept on the phone.
        val offline =
            PlacePageState(
                PlaceRef("https://www.openstreetmap.org/node/3", "Zürich HB", bahnhofplatz, null, PlaceSource.Map, category = "Station"),
                keptDetails = KeptDetails(mapOf("train" to "yes", "tram" to "yes", "bus" to "yes"), fetchedAt = 1_000L),
            )
        assertEquals(TransitStop("Zürich HB", bahnhofplatz, StopKind.Rail), offline.departureStop)
    }

    @Test
    fun aerialwayStationsFunicularsLightRailAndMonorailAreRecognizedAsTransitStops() {
        val point = GeoPoint(47.37, 8.54)
        val aerialwayRef = PlaceRef("https://www.openstreetmap.org/node/10", "Felsenegg", point, null, PlaceSource.LinkText)
        val aerialwayCard = card("Felsenegg", "aerialway/station", point)
        assertEquals(TransitStop("Felsenegg", point, null), PlacePageState(aerialwayRef, card = aerialwayCard).departureStop)

        val funicularRef = PlaceRef("https://www.openstreetmap.org/node/11", "Polybahn", point, null, PlaceSource.LinkText)
        assertTrue(isTransitStop("railway/funicular", emptyList<String>(), null))
        assertEquals(
            TransitStop("Polybahn", point, StopKind.Rail),
            PlacePageState(funicularRef, card = card("Polybahn", "railway/funicular", point)).departureStop,
        )

        val platform = PlaceRef("https://www.openstreetmap.org/node/12", "Platform", point, null, PlaceSource.Map, category = "Platform")
        assertEquals(
            StopKind.Rail,
            PlacePageState(platform, keptDetails = KeptDetails(mapOf("light_rail" to "yes"), 1_000L)).departureStop?.kind,
        )
        assertEquals(
            StopKind.Rail,
            PlacePageState(platform, keptDetails = KeptDetails(mapOf("monorail" to "yes"), 1_000L)).departureStop?.kind,
        )
        assertEquals(
            StopKind.Rail,
            PlacePageState(platform, keptDetails = KeptDetails(mapOf("funicular" to "yes"), 1_000L)).departureStop?.kind,
        )
        assertNull(PlacePageState(platform, keptDetails = KeptDetails(mapOf("aerialway" to "station"), 1_000L)).departureStop?.kind)
        val offlineAerialwayStation =
            PlaceRef("https://www.openstreetmap.org/node/13", "Felsenegg", point, null, PlaceSource.Map, category = "Station")
        assertNull(
            PlacePageState(offlineAerialwayStation, keptDetails = KeptDetails(mapOf("aerialway" to "station"), 1_000L))
                .departureStop
                ?.kind,
        )
    }
}
