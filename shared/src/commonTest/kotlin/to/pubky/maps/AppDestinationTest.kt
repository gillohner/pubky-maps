package to.pubky.maps

import kotlinx.serialization.json.Json
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.osm.NoteTarget
import to.pubky.maps.osm.OsmEditTarget
import to.pubky.maps.osm.OsmSiteKind
import to.pubky.maps.place.StreetViewStart
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AppDestinationTest {
    private val json = Json

    @Test
    fun noteDestinationParsesValidCoordinatesAndRejectsMalformedOrOutOfRangeCoordinates() {
        val original = NoteDestination(NoteTarget(GeoPoint(47.37, 8.54), "Zurich", OsmId(OsmType.Node, 42L)))
        val roundTripped = json.decodeFromString<NoteDestination>(json.encodeToString(NoteDestination.serializer(), original))
        assertEquals(
            NoteTarget(GeoPoint(47.37, 8.54), "Zurich", OsmId(OsmType.Node, 42L)),
            roundTripped.target(),
        )
        assertEquals(
            NoteTarget(GeoPoint(-90.0, 180.0), "Pin", null),
            NoteDestination(lat = "-90.0", lon = "180.0", name = "Pin", osm = "invalid").target(),
        )
        assertEquals(
            NoteTarget(GeoPoint(47.37, 8.54), "Pin", null),
            NoteDestination(lat = "47.37", lon = "8.54", name = "Pin", osm = "Node/0").target(),
        )
        assertEquals(
            NoteTarget(GeoPoint(90.0, -180.0), null, OsmId(OsmType.Relation, 9L)),
            NoteDestination(lat = "90.0", lon = "-180.0", name = null, osm = "Relation/9").target(),
        )

        val badCoords =
            listOf(
                "" to "8.54",
                "47.37" to "",
                "abc" to "8.54",
                "47.37" to "xyz",
                "NaN" to "8.54",
                "47.37" to "NaN",
                "Infinity" to "8.54",
                "47.37" to "-Infinity",
                "90.001" to "8.54",
                "-90.001" to "8.54",
                "47.37" to "180.001",
                "47.37" to "-180.001",
            )
        for ((lat, lon) in badCoords) {
            assertNull(NoteDestination(lat = lat, lon = lon, name = "Shop", osm = "Node/42").target(), "lat=$lat lon=$lon")
        }
    }

    @Test
    fun osmEditDestinationReturnsTargetAndDropsNonFiniteOrOutOfRangeCoordinates() {
        val valid = OsmEditDestination(OsmEditTarget(OsmId(OsmType.Way, 7L), "Cafe", GeoPoint(47.37, 8.54)), "edit-1")
        val roundTripped = json.decodeFromString<OsmEditDestination>(json.encodeToString(OsmEditDestination.serializer(), valid))
        assertEquals(OsmEditTarget(OsmId(OsmType.Way, 7L), "Cafe", GeoPoint(47.37, 8.54)), roundTripped.target())
        assertEquals("edit-1", roundTripped.waitingEditId)

        val camp = OsmEditDestination(OsmEditTarget(OsmId(OsmType.Way, 8L), "Camp Bondi", GeoPoint(-33.89, 151.27), OsmSiteKind.CampSite))
        val campRoundTripped = json.decodeFromString<OsmEditDestination>(json.encodeToString(OsmEditDestination.serializer(), camp))
        assertEquals(
            OsmEditTarget(OsmId(OsmType.Way, 8L), "Camp Bondi", GeoPoint(-33.89, 151.27), OsmSiteKind.CampSite),
            campRoundTripped.target(),
        )
        assertNull(OsmEditDestination(osm = "Way/8", siteKind = "UnknownKind").target()?.siteKind)

        assertNull(OsmEditDestination(osm = "invalid", lat = "47.37", lon = "8.54").target())
        assertNull(OsmEditDestination(osm = "Node/0", lat = "47.37", lon = "8.54").target())
        assertNull(OsmEditDestination(osm = "Way/-1", lat = "47.37", lon = "8.54").target())

        val badCoords =
            listOf(
                null to null,
                "47.37" to null,
                null to "8.54",
                "abc" to "8.54",
                "47.37" to "xyz",
                "NaN" to "8.54",
                "47.37" to "NaN",
                "Infinity" to "8.54",
                "47.37" to "-Infinity",
                "90.001" to "8.54",
                "-90.001" to "8.54",
                "47.37" to "180.001",
                "47.37" to "-180.001",
            )
        for ((lat, lon) in badCoords) {
            val target = OsmEditDestination(osm = "Node/42", name = "Shop", lat = lat, lon = lon).target()
            assertEquals(OsmEditTarget(OsmId(OsmType.Node, 42L), "Shop", null), target, "lat=$lat lon=$lon")
        }
    }

    @Test
    fun osmAddPlaceDestinationParsesBoundsAndRejectsInvalidCoordinates() {
        val roundTripped =
            json.decodeFromString<OsmAddPlaceDestination>(
                json.encodeToString(OsmAddPlaceDestination.serializer(), OsmAddPlaceDestination("-90.0", "180.0", "create-1")),
            )
        assertEquals(GeoPoint(-90.0, 180.0), roundTripped.point())
        assertEquals("create-1", roundTripped.waitingEditId)
        assertEquals(GeoPoint(90.0, -180.0), OsmAddPlaceDestination("90.0", "-180.0").point())

        val badCoords =
            listOf(
                "" to "8.54",
                "47.37" to "",
                "abc" to "8.54",
                "NaN" to "8.54",
                "47.37" to "NaN",
                "Infinity" to "8.54",
                "47.37" to "-Infinity",
                "90.001" to "8.54",
                "-90.001" to "8.54",
                "47.37" to "180.001",
                "47.37" to "-180.001",
            )
        for ((lat, lon) in badCoords) {
            assertNull(OsmAddPlaceDestination(lat, lon).point(), "lat=$lat lon=$lon")
        }
    }

    @Test
    fun streetViewDestinationValidatesPhotoAndCoordinates() {
        val atId = StreetViewDestination.of(StreetViewStart.AtId("photo-1"))
        assertEquals(
            StreetViewStart.AtId("photo-1"),
            json.decodeFromString<StreetViewDestination>(json.encodeToString(StreetViewDestination.serializer(), atId)).start(),
        )
        assertNull(StreetViewDestination(photo = "", lat = "47.37", lon = "8.54").start())
        assertNull(StreetViewDestination(photo = "   ", lat = "47.37", lon = "8.54").start())

        val near = StreetViewDestination.of(StreetViewStart.Near(GeoPoint(47.37, 8.54), "seq-1"))
        assertEquals(
            StreetViewStart.Near(GeoPoint(47.37, 8.54), "seq-1"),
            json.decodeFromString<StreetViewDestination>(json.encodeToString(StreetViewDestination.serializer(), near)).start(),
        )

        val badCoords =
            listOf(
                null to "8.54",
                "47.37" to null,
                "abc" to "8.54",
                "NaN" to "8.54",
                "47.37" to "NaN",
                "Infinity" to "8.54",
                "47.37" to "-Infinity",
                "90.001" to "8.54",
                "-90.001" to "8.54",
                "47.37" to "180.001",
                "47.37" to "-180.001",
            )
        for ((lat, lon) in badCoords) {
            assertNull(StreetViewDestination(lat = lat, lon = lon, sequence = "seq-1").start(), "lat=$lat lon=$lon")
        }
    }
}
