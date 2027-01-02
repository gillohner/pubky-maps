package to.pubky.maps.search

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.categoryText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CategoryLabelsTest {
    private fun label(
        key: String,
        value: String,
    ) = categoryOf(key, value, photonType = null)

    @Test
    fun aShopIsCalledWhatPeopleCallIt() {
        assertEquals("Bakery", label("shop", "bakery"))
        assertEquals("Supermarket", label("shop", "supermarket"))
        assertEquals("Bookshop", label("shop", "books"))
        assertEquals("Shoe shop", label("shop", "shoes"))
        assertEquals("Convenience store", label("shop", "convenience"))
        assertEquals("Hairdresser", label("shop", "hairdresser"))
    }

    @Test
    fun otherShopsStillSayShop() {
        assertEquals("Gift shop", label("shop", "gift"))
        assertEquals("Mobile phone shop", label("shop", "mobile_phone"))
        assertEquals("Shop", label("shop", "yes"))
    }

    @Test
    fun abbreviationsAndPluralsReadAsNames() {
        assertEquals("ATM", label("amenity", "atm"))
        assertEquals("Town hall", label("amenity", "townhall"))
        assertEquals("Doctor", label("amenity", "doctors"))
        assertEquals("Café", label("amenity", "cafe"))
        assertEquals("Bus stop", label("highway", "bus_stop"))
        assertNull(categoryOf("boundary", "administrative", photonType = null))
    }

    @Test
    fun eachValueNamesOneKindOfPlace() {
        // A tile that drops the key is looked up by the value alone.
        val values = TAG_LABELS.keys.map { it.substringAfter('/') }
        val repeated = values.filter { value -> values.count { it == value } > 1 }
        assertEquals(emptyList(), repeated)
        assertEquals("ATM", TAG_LABELS_BY_VALUE["atm"])
    }

    @Test
    fun thePlacePageNamesTheCategoryAsSearchDoes() {
        val uri = "https://www.openstreetmap.org/node/1"
        val page =
            PlacePageState(
                place = PlaceRef(uri, "Babu's Bakery", GeoPoint(47.37, 8.53), null, PlaceSource.Map),
                card =
                    PlaceCardInfo(
                        id = "p1",
                        uri = uri,
                        name = "Babu's Bakery",
                        type = null,
                        category = "shop/bakery",
                        address = null,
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
                    ),
            )
        assertEquals("Bakery", page.categoryText())
    }

    @Test
    fun semicolonDelimitedTagValuesLabelTheFirstKindInsteadOfRawSemicolons() {
        assertEquals("Caravan site", label("tourism", "caravan_site;camp_site"))
        assertEquals("Caravan site", label("tourism", " Caravan_Site ; camp_site"))
        assertEquals("Camp site", label("tourism", "camp_site;caravan_site"))
        assertEquals("Parking", label("amenity", "parking;sanitary_dump_station"))
        assertEquals("Bakery", label("shop", "bakery;pastry"))
        assertNull(categoryOf("tourism", " ; ", photonType = null))
    }

    @Test
    fun semicolonDelimitedStopTagsWinOverEarlierNonStopValuesAndSkipUnlabelledTokens() {
        assertEquals("Bus stop", label("highway", "crossing;bus_stop"))
        assertEquals("Bus stop", label("highway", "traffic_signals;bus_stop"))
        assertEquals("Bus stop", label("highway", "bus_stop;crossing"))
        assertEquals("Platform", label("highway", "crossing;platform"))
        assertEquals("Tram stop", label("railway", "level_crossing;tram_stop"))
        assertEquals("Station", label("railway", "switch;station"))
        assertEquals("Platform", label("public_transport", "no;platform"))
        assertEquals("Stop position", label("public_transport", "stop_position;platform"))
        assertEquals("Crossing", label("highway", "___;crossing"))
        assertEquals("Bus stop", label(" HIGHWAY ", "crossing;BUS_STOP"))
        assertEquals("Bakery", label("shop", "___;bakery"))
        assertEquals("Street", categoryOf("highway", "crossing;bus_stop", photonType = "street"))
        assertEquals("Street", categoryOf("highway", "___", photonType = "street"))
        assertNull(categoryOf("highway", " ; ", photonType = "street"))
        assertNull(categoryOf(null, "bus_stop", photonType = null))
        assertNull(categoryOf(" ", "bus_stop", photonType = null))
        assertNull(label("highway", "___"))
        assertNull(label("shop", "___"))
        assertNull(label("place", "___"))
        assertNull(label("___", "yes"))
        assertNull(label(" BOUNDARY ", "administrative;bus_stop"))
    }

    @Test
    fun aStopSignInASemicolonListIsNoTransitStop() {
        // highway=stop is a stop sign: the road feature keeps its label, a bus stop at it is a bus stop.
        assertEquals("Crossing", label("highway", "crossing;stop"))
        assertEquals("Rest area", label("highway", "rest_area;stop"))
        assertEquals("Bus stop", label("highway", "stop;bus_stop"))
    }

    @Test
    fun anAmenitySemicolonListKeepsItsFirstValueOverAStationValue() {
        // The fuel, charger and motorhome rules read an amenity list's first value.
        assertEquals("Petrol station", label("amenity", "fuel;bus_station"))
        assertEquals("Charging station", label("amenity", "charging_station;bus_station"))
        assertEquals("Water point", label("amenity", "water_point;ferry_terminal"))
        assertEquals("Parking", label("amenity", "parking;bus_station"))
        assertEquals("Café", label("amenity", "cafe;ferry_terminal"))
    }

    @Test
    fun railwayTrackTypesInASemicolonListAreNoStops() {
        assertEquals("Rail", label("railway", "rail;light_rail"))
        assertEquals("Level crossing", label("railway", "level_crossing;subway"))
        assertEquals("Disused", label("railway", "disused;funicular"))
        assertEquals("Level crossing", label("railway", "level_crossing;monorail"))
    }

    @Test
    fun aSpecificStopValueWinsOverAGeneralOneInASemicolonList() {
        assertEquals("Bus stop", label("highway", "platform;bus_stop"))
        assertEquals("Bus stop", label("highway", "crossing;platform;bus_stop"))
        assertEquals("Tram stop", label("railway", "level_crossing;stop;tram_stop"))
        assertEquals("Station", label("public_transport", "no;stop_area;station"))
        // Two general values: the first one names the list.
        assertEquals("Stop position", label("public_transport", "stop_position;platform"))
    }

    @Test
    fun aerowaySemicolonListsKeepTheirFirstValueAsNonStops() {
        assertEquals("Runway", label("aeroway", "runway;helipad"))
        assertEquals("Airport", label("aeroway", "aerodrome;terminal"))
        assertEquals("Apron", label("aeroway", "apron;aerodrome"))
        assertEquals("Helipad", label("aeroway", "helipad;gate"))
    }
}
