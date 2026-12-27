package to.pubky.maps.map

import androidx.compose.ui.graphics.luminance
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.StreetViewStart
import to.pubky.maps.routing.TransitLegMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TransitVectorLayerTest {
    @Test
    fun parsesCorridorRoutesJsonSafely() {
        val raw =
            """[[123,"S2","Zürich HB","Ziegelbrücke","#0066CC"],[456,"IR 36","Basel SBB","Zürich Flughafen",""],[789,""],["bad"]]"""
        val parsed = parseCorridorRoutes(raw)
        assertEquals(2, parsed.size)
        assertEquals(CorridorTransitRoute(123L, "S2", "Zürich HB", "Ziegelbrücke", "#0066CC"), parsed[0])
        assertEquals(CorridorTransitRoute(456L, "IR 36", "Basel SBB", "Zürich Flughafen", null), parsed[1])
        assertEquals(emptyList(), parseCorridorRoutes(null))
        assertEquals(emptyList(), parseCorridorRoutes("not json"))
    }

    @Test
    fun parsesTransitRouteFeatureAndSwitchesCorridorLines() {
        val props =
            JsonObject(
                mapOf(
                    "rel_id" to JsonPrimitive(101L),
                    "mode" to JsonPrimitive("tram"),
                    "ref" to JsonPrimitive("4"),
                    "refs" to JsonPrimitive("4, 11"),
                    "colour" to JsonPrimitive("#336699"),
                    "name" to JsonPrimitive("Tram 4: Bahnhof Tiefenbrunnen => Bahnhof Altstetten"),
                    "from" to JsonPrimitive("Bahnhof Tiefenbrunnen"),
                    "to" to JsonPrimitive("Bahnhof Altstetten"),
                    "operator" to JsonPrimitive("VBZ"),
                    "routes" to
                        JsonPrimitive(
                            """[[101,"4","Bahnhof Tiefenbrunnen","Bahnhof Altstetten","#336699"],[202,"11","Rehalp","Auzelg","#009944"]]""",
                        ),
                ),
            )
        val route = parseTransitRouteFeature(props)!!
        assertEquals(101L, route.relId)
        assertEquals(TransitLegMode.Tram, route.mode)
        assertEquals("4", route.ref)
        assertEquals(listOf("4", "11"), route.refs)
        assertEquals("#336699", route.colourHex)
        assertEquals("VBZ", route.operatorName)
        assertEquals(2, route.corridorRoutes.size)

        val switched = route.selectCorridorRoute(route.corridorRoutes[1])
        assertEquals(202L, switched.relId)
        assertEquals("11", switched.ref)
        assertEquals("Rehalp", switched.from)
        assertEquals("Auzelg", switched.to)
        assertEquals("#009944", switched.colourHex)
        assertNull(switched.operatorName)
        assertNull(switched.name)

        assertNull(parseTransitRouteFeature(JsonObject(mapOf("mode" to JsonPrimitive("bus")))))
    }

    @Test
    fun parsesTransitStopFeatureIntoPlaceRefWithDeparturesOsmId() {
        val pt = GeoPoint(47.37818, 8.54021)
        val stationProps =
            JsonObject(
                mapOf(
                    "osm_id" to JsonPrimitive(268080054L),
                    "osm_type" to JsonPrimitive(0),
                    "name" to JsonPrimitive("Zürich HB"),
                    "mode" to JsonPrimitive("train"),
                    "rank" to JsonPrimitive(1),
                    "refs" to JsonPrimitive("S2,S7,IR36"),
                    "rel_ids" to JsonPrimitive("101, 202,bad"),
                ),
            )
        val stop = parseTransitStopFeature(stationProps, pt)!!
        assertEquals(OsmId(OsmType.Node, 268080054L), stop.osmId)
        assertEquals("Zürich HB", stop.name)
        assertEquals(1, stop.rank)
        assertEquals(setOf(101L, 202L), stop.relIds)

        val place = transitStopPlaceOf(stationProps, pt)!!
        assertEquals("https://www.openstreetmap.org/node/268080054", place.uri)
        assertEquals("Station", place.category)
        assertEquals(OsmId(OsmType.Node, 268080054L), place.osm)

        val wayTramProps =
            JsonObject(
                mapOf(
                    "osm_id" to JsonPrimitive(999L),
                    "osm_type" to JsonPrimitive(1),
                    "name" to JsonPrimitive("Paradeplatz"),
                    "mode" to JsonPrimitive("tram"),
                    "rank" to JsonPrimitive(2),
                ),
            )
        val wayPlace = transitStopPlaceOf(wayTramProps, pt)!!
        assertEquals(OsmId(OsmType.Way, 999L), wayPlace.osm)
        assertEquals("Tram stop", wayPlace.category)
    }

    @Test
    fun ordersAndDeduplicatesStopsAlongLineSegments() {
        val s1 =
            TransitVectorStop(OsmId(OsmType.Node, 1), "Central", "tram", TransitLegMode.Tram, GeoPoint(47.376, 8.544), 2, null, setOf(1L))
        val s2 =
            TransitVectorStop(
                OsmId(OsmType.Node, 2),
                "Bahnhofquai",
                "tram",
                TransitLegMode.Tram,
                GeoPoint(47.377, 8.541),
                2,
                null,
                setOf(1L),
            )
        val s3 =
            TransitVectorStop(
                OsmId(OsmType.Node, 3),
                "Bahnhofstrasse/HB",
                "tram",
                TransitLegMode.Tram,
                GeoPoint(47.3775, 8.539),
                2,
                null,
                setOf(1L),
            )
        val s1Dup = s1.copy(rank = 3)
        val segments =
            listOf(
                listOf(GeoPoint(47.3755, 8.545), GeoPoint(47.3772, 8.5405)),
                listOf(GeoPoint(47.3772, 8.5405), GeoPoint(47.378, 8.538)),
            )

        val ordered = orderStopsAlongSegments(listOf(s3, s1, s1Dup, s2), segments, fromName = "Central", toName = "Bahnhofstrasse/HB")
        assertEquals(listOf("Central", "Bahnhofquai", "Bahnhofstrasse/HB"), ordered.map { it.name })

        // Matching reversed endpoints reverses the stop order along the geometry.
        val reversed = orderStopsAlongSegments(listOf(s1, s2, s3), segments, fromName = "Bahnhofstrasse/HB", toName = "Central")
        assertEquals(listOf("Bahnhofstrasse/HB", "Bahnhofquai", "Central"), reversed.map { it.name })
    }

    @Test
    fun darkTransitColorLightensLowLuminanceColoursAndFallsBackPerMode() {
        val lightBlue = transitVectorColor(TransitLegMode.Bus, "#001166", dark = false)
        val darkBlue = transitVectorColor(TransitLegMode.Bus, "#001166", dark = true)
        assertTrue(darkBlue.luminance() > lightBlue.luminance())

        val fallback = transitVectorColor(TransitLegMode.Ferry, "not-a-color", dark = false)
        val ferryDefault = transitVectorColor(TransitLegMode.Ferry, null, dark = false)
        assertEquals(ferryDefault, fallback)
    }

    @Test
    fun mapTapPriorityGivesStopFirstAndLineOverUnnamedPlaceAndStreetView() =
        runTest {
            val namedShop = PlaceRef("https://osm.org/node/1", "Coop", GeoPoint(47.37, 8.54), osm = null, source = PlaceSource.Map)
            val unnamedRoad = PlaceRef("https://osm.org/way/2", "", GeoPoint(47.37, 8.54), osm = null, source = PlaceSource.Map)
            val stopPlace =
                PlaceRef(
                    "https://osm.org/node/3",
                    "Bahnhofplatz",
                    GeoPoint(47.37, 8.54),
                    osm = null,
                    source = PlaceSource.Map,
                    category = "Tram stop",
                )
            val route =
                TappedTransitRoute(11L, "tram", TransitLegMode.Tram, "11", listOf("11"), "#009944", null, "A", "B", "VBZ", emptyList())

            // Stop wins even when a named POI sits underneath.
            val hitStop =
                mapTapAt(
                    coverage = true,
                    placeAt = { namedShop },
                    streetAt = { StreetViewStart.AtId("p1") },
                    transitActive = true,
                    transitStopAt = { stopPlace },
                    transitRouteAt = { route },
                    isNamedPlace = { !it.name.isNullOrBlank() },
                )
            assertEquals(MapTap.Place(stopPlace), hitStop)

            // Named POI wins over transit route line.
            val hitShop =
                mapTapAt(
                    coverage = true,
                    placeAt = { namedShop },
                    streetAt = { StreetViewStart.AtId("p1") },
                    transitActive = true,
                    transitStopAt = { null },
                    transitRouteAt = { route },
                    isNamedPlace = { !it.name.isNullOrBlank() },
                )
            assertEquals(MapTap.Place(namedShop), hitShop)

            // Transit route line beats an unnamed feature under the finger AND beats street view line.
            val hitRouteOverUnnamed =
                mapTapAt(
                    coverage = true,
                    placeAt = { unnamedRoad },
                    streetAt = { StreetViewStart.Near(GeoPoint(47.37, 8.54), "seq", 20.0) },
                    transitActive = true,
                    transitStopAt = { null },
                    transitRouteAt = { route },
                    isNamedPlace = { !it.name.isNullOrBlank() },
                )
            assertEquals(MapTap.TransitRoute(route), hitRouteOverUnnamed)

            // When transit layer is off, unnamed place still resolves normally and transit is ignored.
            val hitWhenOff =
                mapTapAt(
                    coverage = true,
                    placeAt = { unnamedRoad },
                    streetAt = { StreetViewStart.AtId("p1") },
                    transitActive = false,
                    transitStopAt = { stopPlace },
                    transitRouteAt = { route },
                    isNamedPlace = { !it.name.isNullOrBlank() },
                )
            assertEquals(MapTap.Place(unnamedRoad), hitWhenOff)
        }
}
