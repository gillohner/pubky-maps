package to.pubky.maps.map

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.osm.LocalCreatedOsmPlace
import to.pubky.maps.osm.LocalOsmEdit
import to.pubky.maps.osm.NoteTarget
import to.pubky.maps.osm.OsmEditPatch
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class NoteTargetTest {
    private val schober = GeoPoint(47.37159, 8.54531)
    private val node = OsmId(OsmType.Node, 270803095)

    @Test
    fun aNoteIsAboutThePlacesOwnPointNameAndElement() {
        val place = PlaceRef(node.url, "Conditorei Schober", schober, node, PlaceSource.Map)
        assertEquals(NoteTarget(schober, "Conditorei Schober", node), PlacePageState(place).noteTarget)
        assertEquals(NoteTarget(GeoPoint(47.37031, 8.55601)), PlacePageState(droppedPin(47.37031, 8.55601)).noteTarget)
    }

    @Test
    fun aPointOfItsOwnGoesWithoutTheUsersLabel() {
        // Typed coordinates or a point saved from its page, named by the user: the public note leaves the name out.
        val home = PlaceRef("geo:47.37031,8.55601", "Home", GeoPoint(47.37031, 8.55601), null, PlaceSource.Coordinates)
        assertEquals(NoteTarget(GeoPoint(47.37031, 8.55601)), PlacePageState(home).noteTarget)
    }

    @Test
    fun aPlaceWhosePointIsOnlyAViewOrASearchHasNoNote() {
        // The centre of a map view or of a search is not where the problem is: no note goes there.
        val view = PlaceRef("https://maps.app.goo.gl/x", "Kunsthaus", schober, null, PlaceSource.LinkText, pointIsView = true)
        assertNull(PlacePageState(view).noteTarget)
        assertNull(PlacePageState(PlaceRef("https://example.org", null, null, null, PlaceSource.LinkText)).noteTarget)
    }

    @Test
    fun anOverturePlaceNeverWritesBackToOsmNotes() {
        val overture = PlaceRef("https://baeckerei-muster.ch", "Bäckerei Muster", schober, null, PlaceSource.Overture, overtureId = "ov-1")
        assertNull(PlacePageState(overture).noteTarget)
    }

    @Test
    fun aBareHouseNumberAddressResolvesToStreetAndNumber() {
        val way = OsmId(OsmType.Way, 100200)
        val house = PlaceRef(way.url, "22", schober, way, PlaceSource.Map, category = "House")
        val card =
            PlaceCardInfo(
                id = "c1",
                uri = way.url,
                name = "22",
                type = "House",
                category = "building/house",
                address = "Gotthardstrasse 22, 8002 Zürich",
                lat = schober.lat,
                lon = schober.lon,
                description = null,
                image = null,
                credits = emptyList(),
                attribution = null,
                alsoOn = emptyList(),
                refs = emptyList(),
                collections = 0,
                facts = mapOf("addr:street" to "Gotthardstrasse", "addr:housenumber" to "22"),
            )
        assertEquals(NoteTarget(schober, "Gotthardstrasse 22", way), PlacePageState(house, card = card).noteTarget)

        val keptHouse = PlaceRef(way.url, "22", schober, way, PlaceSource.Map, category = "building/house")
        val kept = KeptDetails(mapOf("addr:street" to "Seestrasse", "addr:housenumber" to "22"), 1_000L)
        assertEquals(NoteTarget(schober, "Seestrasse 22", way), PlacePageState(keptHouse, keptDetails = kept).noteTarget)
    }

    @Test
    fun aLocallyCreatedOsmPlaceUsesItsCreatedNameAndSentOsmIdWithoutLeakingPinLabels() {
        val pin = PlaceRef("geo:47.37031,8.55601", "Home", GeoPoint(47.37031, 8.55601), null, PlaceSource.Coordinates)
        val pendingCafe =
            LocalCreatedOsmPlace(
                id = "create-1",
                point = GeoPoint(47.37031, 8.55601),
                osm = null,
                tags = mapOf("amenity" to "cafe", "name" to "Café Aurora"),
                sent = false,
                createdAt = 1_000L,
            )
        assertEquals(
            NoteTarget(GeoPoint(47.37031, 8.55601), "Café Aurora", null),
            PlacePageState(pin, localCreatedOsmPlace = pendingCafe).noteTarget,
        )

        val sentOsm = OsmId(OsmType.Node, 987654L)
        val sentCafe = pendingCafe.copy(osm = sentOsm, sent = true)
        assertEquals(
            NoteTarget(GeoPoint(47.37031, 8.55601), "Café Aurora", sentOsm),
            PlacePageState(pin, localCreatedOsmPlace = sentCafe).noteTarget,
        )

        val sentBench =
            LocalCreatedOsmPlace(
                id = "create-2",
                point = GeoPoint(47.37031, 8.55601),
                osm = sentOsm,
                tags = mapOf("amenity" to "bench"),
                sent = true,
                createdAt = 2_000L,
            )
        assertEquals(
            NoteTarget(GeoPoint(47.37031, 8.55601), null, sentOsm),
            PlacePageState(pin, localCreatedOsmPlace = sentBench).noteTarget,
        )

        val renamedEdit =
            LocalOsmEdit(
                osm = sentOsm,
                patch = OsmEditPatch(setTags = mapOf("name" to "Café Aurora 2")),
                sent = false,
                editedAt = 3_000L,
            )
        assertEquals(
            NoteTarget(GeoPoint(47.37031, 8.55601), "Café Aurora 2", sentOsm),
            PlacePageState(pin, localCreatedOsmPlace = sentCafe, localOsmEdit = renamedEdit).noteTarget,
        )

        val clearedNameEdit =
            LocalOsmEdit(
                osm = sentOsm,
                patch = OsmEditPatch(removeTags = setOf("name")),
                sent = false,
                editedAt = 4_000L,
            )
        assertEquals(
            NoteTarget(GeoPoint(47.37031, 8.55601), null, sentOsm),
            PlacePageState(pin, localCreatedOsmPlace = sentCafe, localOsmEdit = clearedNameEdit).noteTarget,
        )
    }
}
