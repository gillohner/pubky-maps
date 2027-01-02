package to.pubky.maps.map

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.osm.LocalCreatedOsmPlace
import to.pubky.maps.osm.LocalOsmEdit
import to.pubky.maps.osm.OsmEditPatch
import to.pubky.maps.osm.OsmEditTarget
import to.pubky.maps.osm.OsmSiteKind
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Unit tests for OpenStreetMap place-edit and place-creation targets derived from [PlacePageState]. */
class PlaceTargetsTest {
    private val schober = GeoPoint(47.37159, 8.54531)
    private val cardPoint = GeoPoint(47.37165, 8.54540)
    private val node = OsmId(OsmType.Node, 270803095)

    private fun card(
        name: String?,
        point: GeoPoint? = cardPoint,
        category: String? = null,
        type: String? = null,
        address: String? = null,
        facts: Map<String, String> = emptyMap(),
    ) = PlaceCardInfo(
        id = "c1",
        uri = node.url,
        name = name,
        type = type,
        category = category,
        address = address,
        lat = point?.lat,
        lon = point?.lon,
        description = null,
        image = null,
        credits = emptyList(),
        attribution = null,
        alsoOn = emptyList(),
        refs = emptyList(),
        collections = 0,
        facts = facts,
    )

    @Test
    fun osmEditTargetPrefersCardNameAndResolvesBareHouseNumber() {
        val stalePlace = PlaceRef(node.url, "Old Schober", schober, node, PlaceSource.Map)
        assertEquals(
            OsmEditTarget(node, "Conditorei Schober", schober),
            PlacePageState(stalePlace, card = card("Conditorei Schober")).osmEditTarget,
        )

        val way = OsmId(OsmType.Way, 100200)
        val house = PlaceRef(way.url, "22", schober, way, PlaceSource.Map, category = "House")
        val houseCard =
            card(
                name = "22",
                point = schober,
                category = "building/house",
                type = "House",
                address = "Gotthardstrasse 22, 8002 Zürich",
                facts = mapOf("addr:street" to "Gotthardstrasse", "addr:housenumber" to "22"),
            )
        assertEquals(
            OsmEditTarget(way, "Gotthardstrasse 22", schober),
            PlacePageState(house, card = houseCard).osmEditTarget,
        )

        val restaurant22 = PlaceRef(node.url, "22", schober, node, PlaceSource.Map, category = "Restaurant")
        val restaurantCard =
            card(
                name = "22",
                point = schober,
                category = "amenity/restaurant",
                type = "Restaurant",
                facts = mapOf("amenity" to "restaurant", "addr:street" to "Gotthardstrasse", "addr:housenumber" to "22"),
            )
        assertEquals(
            OsmEditTarget(node, "22", schober),
            PlacePageState(restaurant22, card = restaurantCard).osmEditTarget,
        )
    }

    @Test
    fun osmEditTargetHandlesLocallyCreatedPlacesWithoutLeakingPinNames() {
        val pinPoint = GeoPoint(47.37031, 8.55601)
        val pin = PlaceRef("geo:47.37031,8.55601", "Home", pinPoint, null, PlaceSource.Coordinates)
        assertNull(PlacePageState(pin).osmEditTarget)

        val pendingCreated =
            LocalCreatedOsmPlace(
                id = "create-1",
                point = pinPoint,
                osm = OsmId(OsmType.Node, 987654),
                tags = mapOf("amenity" to "cafe", "name" to "Café Aurora"),
                sent = false,
                createdAt = 1_000L,
            )
        assertNull(PlacePageState(pin, localCreatedOsmPlace = pendingCreated).osmEditTarget)

        val sentCreated = pendingCreated.copy(sent = true)
        val editedName =
            LocalOsmEdit(
                osm = OsmId(OsmType.Node, 987654),
                patch = OsmEditPatch(setTags = mapOf("name" to "Café Aurora 2")),
                sent = false,
                editedAt = 2_000L,
            )
        assertEquals(
            OsmEditTarget(OsmId(OsmType.Node, 987654), "Café Aurora 2", pinPoint),
            PlacePageState(pin, localCreatedOsmPlace = sentCreated, localOsmEdit = editedName).osmEditTarget,
        )

        val unnamedBench =
            LocalCreatedOsmPlace(
                id = "create-2",
                point = pinPoint,
                osm = OsmId(OsmType.Node, 987655),
                tags = mapOf("amenity" to "bench"),
                sent = true,
                createdAt = 3_000L,
            )
        assertEquals(
            OsmEditTarget(OsmId(OsmType.Node, 987655), null, pinPoint),
            PlacePageState(pin, localCreatedOsmPlace = unnamedBench).osmEditTarget,
        )
    }

    @Test
    fun osmEditTargetRejectsViewsOvertureAndPlacesWithoutOsmId() {
        val view = PlaceRef(node.url, "Conditorei Schober", schober, node, PlaceSource.LinkText, pointIsView = true)
        assertNull(PlacePageState(view).osmEditTarget)

        val overture = PlaceRef("https://baeckerei.ch", "Bäckerei", schober, node, PlaceSource.Overture, overtureId = "ov-1")
        assertNull(PlacePageState(overture).osmEditTarget)

        val fuelStation = PlaceRef("fuel:it:1", "Eni", schober, node, PlaceSource.FuelPrice)
        assertNull(PlacePageState(fuelStation).osmEditTarget)
        assertNull(PlacePageState(fuelStation).noteTarget)

        val noOsm = PlaceRef("https://example.org", "Place", schober, null, PlaceSource.LinkText)
        assertNull(PlacePageState(noOsm).osmEditTarget)

        val queryPlace = PlaceRef(node.url, "Conditorei Schober", schober, node, PlaceSource.LinkText, query = "Schober")
        assertEquals(
            OsmEditTarget(node, "Conditorei Schober", schober),
            PlacePageState(queryPlace).osmEditTarget,
        )
    }

    @Test
    fun addOsmPlacePointOnlyAllowsPinnedCoordinatesWithoutExistingOsmOrCreation() {
        val pinPoint = GeoPoint(47.37031, 8.55601)
        val pin = PlaceRef("geo:47.37031,8.55601", null, pinPoint, null, PlaceSource.Coordinates)
        assertEquals(pinPoint, PlacePageState(pin).addOsmPlacePoint)

        val savedHomePin = PlaceRef("geo:47.37031,8.55601", "Home", pinPoint, null, PlaceSource.Coordinates)
        assertEquals(pinPoint, PlacePageState(savedHomePin).addOsmPlacePoint)

        val viewPin = PlaceRef("geo:47.37031,8.55601", null, pinPoint, null, PlaceSource.Coordinates, pointIsView = true)
        assertNull(PlacePageState(viewPin).addOsmPlacePoint)

        val queryPin = PlaceRef("geo:0,0?q=test", null, pinPoint, null, PlaceSource.Coordinates, query = "test")
        assertNull(PlacePageState(queryPin).addOsmPlacePoint)

        val withOsm = PlaceRef(node.url, null, pinPoint, node, PlaceSource.Coordinates)
        assertNull(PlacePageState(withOsm).addOsmPlacePoint)

        val mapPlace = PlaceRef(node.url, "Schober", pinPoint, node, PlaceSource.Map)
        assertNull(PlacePageState(mapPlace).addOsmPlacePoint)

        val created =
            LocalCreatedOsmPlace(
                id = "create-1",
                point = pinPoint,
                osm = null,
                tags = mapOf("amenity" to "cafe"),
                sent = false,
                createdAt = 1_000L,
            )
        assertNull(PlacePageState(pin, localCreatedOsmPlace = created).addOsmPlacePoint)
    }

    @Test
    fun noteTargetIgnoresBlankCardNameAndKeepsOpenerName() {
        val place = PlaceRef(node.url, "Conditorei Schober", schober, node, PlaceSource.Map)
        val blankCard = card(name = "   ", point = schober)
        assertEquals(
            "Conditorei Schober",
            PlacePageState(place, card = blankCard).noteTarget?.name,
        )
        assertEquals(
            "Conditorei Schober",
            PlacePageState(place, card = blankCard).osmEditTarget?.name,
        )

        val kept = KeptDetails(mapOf("addr:street" to "Seestrasse", "addr:housenumber" to "22"), 1_000L)
        val blankAddress = PlaceRef(node.url, "22", schober, node, PlaceSource.Map, category = "House")
        assertEquals(
            "Seestrasse 22",
            PlacePageState(blankAddress, card = blankCard, keptDetails = kept).osmEditTarget?.name,
        )
    }

    @Test
    fun unnamedOsmElementsKeepNullNameAndResolveCreatedPlaceMatchedByOsmLink() {
        val unnamedMap = PlaceRef(node.url, null, schober, node, PlaceSource.Map, category = "Bench")
        assertEquals(OsmEditTarget(node, null, schober), PlacePageState(unnamedMap).osmEditTarget)
        assertNull(PlacePageState(unnamedMap).noteTarget?.name)

        val createdOsm = OsmId(OsmType.Node, 987654)
        val linkPlace = PlaceRef(createdOsm.url, null, schober, createdOsm, PlaceSource.LinkText)
        val sentCreated =
            LocalCreatedOsmPlace(
                id = "create-link-1",
                point = schober,
                osm = createdOsm,
                tags = mapOf("amenity" to "cafe", "name" to "Café Aurora"),
                sent = true,
                createdAt = 1_000L,
            )
        assertEquals(
            OsmEditTarget(createdOsm, "Café Aurora", schober),
            PlacePageState(linkPlace, localCreatedOsmPlace = sentCreated).osmEditTarget,
        )
        assertEquals("Café Aurora", PlacePageState(linkPlace, localCreatedOsmPlace = sentCreated).noteTarget?.name)

        val clearedNameEdit =
            LocalOsmEdit(
                osm = createdOsm,
                patch = OsmEditPatch(removeTags = setOf("name")),
                sent = false,
                editedAt = 2_000L,
            )
        assertNull(
            PlacePageState(linkPlace, localCreatedOsmPlace = sentCreated, localOsmEdit = clearedNameEdit).osmEditTarget?.name,
        )
    }

    @Test
    fun osmEditTargetCarriesOvernightSiteKindAcrossSources() {
        val karuraCamp = PlaceRef(node.url, "Karura Camp", schober, node, PlaceSource.Map, category = "Campsite")
        assertEquals(
            OsmEditTarget(node, "Karura Camp", schober, OsmSiteKind.CampSite),
            PlacePageState(karuraCamp).osmEditTarget,
        )

        val caravanCard = card("Aire de Lyon", category = "tourism/caravan_site", facts = mapOf("tourism" to "caravan_site;camp_site"))
        assertEquals(
            OsmEditTarget(node, "Aire de Lyon", schober, OsmSiteKind.CaravanSite),
            PlacePageState(PlaceRef(node.url, "Aire de Lyon", schober, node, PlaceSource.Pinakes), card = caravanCard).osmEditTarget,
        )

        val pinPoint = GeoPoint(-1.2921, 36.8219)
        val createdParking =
            LocalCreatedOsmPlace(
                id = "create-park",
                point = pinPoint,
                osm = OsmId(OsmType.Node, 987656),
                tags = mapOf("amenity" to "parking", "motorhome" to "yes"),
                sent = true,
                createdAt = 4_000L,
            )
        val geoParking = PlaceRef("geo:-1.2921,36.8219", null, pinPoint, null, PlaceSource.Coordinates)
        assertEquals(
            OsmEditTarget(OsmId(OsmType.Node, 987656), null, pinPoint, OsmSiteKind.Parking),
            PlacePageState(geoParking, localCreatedOsmPlace = createdParking).osmEditTarget,
        )

        val pinakesParking = PlaceRef(node.url, "Depot Park", schober, node, PlaceSource.Pinakes, category = "Parking facility")
        assertEquals(OsmSiteKind.Parking, PlacePageState(pinakesParking).osmEditTarget?.siteKind)

        // Authoritative non-site OSM facts or card categories override a stale Pinakes place.category.
        val retaggedCafeCard = card("Old Camp Café", category = "amenity/cafe")
        assertNull(PlacePageState(karuraCamp, card = retaggedCafeCard).osmEditTarget?.siteKind)
        val retaggedCafeFacts = card("Old Camp Café", facts = mapOf("amenity" to "cafe"))
        assertNull(PlacePageState(karuraCamp, card = retaggedCafeFacts).osmEditTarget?.siteKind)

        val cafe = PlaceRef(node.url, "Café Lima", schober, node, PlaceSource.Map, category = "Café")
        assertNull(PlacePageState(cafe).osmEditTarget?.siteKind)

        // Semicolon-separated category on a bookmark opened offline (no card or osmFacts yet).
        val offlineCaravanBookmark =
            PlaceRef(node.url, "Aire Mixed", schober, node, PlaceSource.Pinakes, category = "tourism/caravan_site;camp_site")
        assertEquals(OsmSiteKind.CaravanSite, PlacePageState(offlineCaravanBookmark).osmEditTarget?.siteKind)
        val offlineParkingBookmark =
            PlaceRef(node.url, "Park & Dump", schober, node, PlaceSource.Pinakes, category = "amenity/parking;toilets")
        assertEquals(OsmSiteKind.Parking, PlacePageState(offlineParkingBookmark).osmEditTarget?.siteKind)
    }
}
