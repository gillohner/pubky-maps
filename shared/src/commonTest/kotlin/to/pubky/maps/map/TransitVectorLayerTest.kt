package to.pubky.maps.map

import androidx.compose.ui.graphics.luminance
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.Geometry
import org.maplibre.spatialk.geojson.LineString
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.StreetViewStart
import to.pubky.maps.routing.TransitLegMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.measureTime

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
                    "seqs" to JsonPrimitive("4, 12, 1"),
                ),
            )
        val stop = parseTransitStopFeature(stationProps, pt)!!
        assertEquals(OsmId(OsmType.Node, 268080054L), stop.osmId)
        assertEquals("Zürich HB", stop.name)
        assertEquals(1, stop.rank)
        assertEquals(setOf(101L, 202L), stop.relIds)
        assertEquals(mapOf(101L to 4, 202L to 12), stop.routeSeqs)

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

        val relFerryProps =
            JsonObject(
                mapOf(
                    "osm_id" to JsonPrimitive(888L),
                    "osm_type" to JsonPrimitive(2),
                    "name" to JsonPrimitive("Westminster Pier"),
                    "mode" to JsonPrimitive("ferry"),
                    "rank" to JsonPrimitive(1),
                ),
            )
        val relPlace = transitStopPlaceOf(relFerryProps, pt)!!
        assertEquals(OsmId(OsmType.Relation, 888L), relPlace.osm)
        assertEquals("Ferry terminal", relPlace.category)
    }

    @Test
    fun ordersStopsByFileSequenceAcrossCutSegmentsRingsAndTwelveLineHub() {
        fun stopFeature(
            osmId: Long,
            name: String,
            lat: Double,
            lon: Double,
            relIds: String,
            seqs: String,
        ): Feature<Geometry, JsonObject?> =
            Feature(
                geometry = Point(Position(lon, lat)),
                properties =
                    JsonObject(
                        mapOf(
                            "osm_id" to JsonPrimitive(osmId),
                            "osm_type" to JsonPrimitive(0),
                            "name" to JsonPrimitive(name),
                            "mode" to JsonPrimitive("bus"),
                            "rank" to JsonPrimitive(3),
                            "rel_ids" to JsonPrimitive(relIds),
                            "seqs" to JsonPrimitive(seqs),
                        ),
                    ),
            )

        fun lineFeature(
            relId: Long,
            vararg pts: Pair<Double, Double>,
        ): Feature<Geometry, JsonObject?> =
            Feature(
                geometry = LineString(pts.map { (lat, lon) -> Position(lon, lat) }),
                properties =
                    JsonObject(
                        mapOf(
                            "rel_id" to JsonPrimitive(relId),
                            "mode" to JsonPrimitive("bus"),
                            "ref" to JsonPrimitive("1"),
                            "operator" to JsonPrimitive("VBL"),
                        ),
                    ),
            )

        // 1. Cut/disconnected tile segments in middle-first and reversed order: seqs restores exact route order
        //    even across a shared duplicate stop from two adjacent tiles.
        val cutRoute =
            TappedTransitRoute(368227L, "bus", TransitLegMode.Bus, "1", listOf("1"), null, null, "Fildern", "Obernau", "VBL", emptyList())
        val cutSegments =
            listOf(
                lineFeature(368227L, 47.046 to 8.303, 47.048 to 8.306), // middle piece first
                lineFeature(368227L, 47.044 to 8.300, 47.046 to 8.303),
                lineFeature(368227L, 47.052 to 8.314, 47.050 to 8.310), // reversed piece
            )
        val cutStops =
            listOf(
                stopFeature(103L, "Paulusplatz", 47.044, 8.300, "368227", "4"),
                stopFeature(101L, "Luzern Bahnhof", 47.050, 8.310, "368227", "0"),
                stopFeature(102L, "Pilatusplatz", 47.047, 8.305, "368227", "2"),
                stopFeature(102L, "Pilatusplatz", 47.047, 8.305, "368227", "2"),
                stopFeature(104L, "Eichhof", 47.041, 8.295, "368227", "5"),
            )
        val cutDetails = computeTransitRouteDetails(cutRoute, cutSegments, cutStops)
        assertEquals(
            listOf("Luzern Bahnhof", "Pilatusplatz", "Paulusplatz", "Eichhof"),
            cutDetails.stops.map { it.name },
        )

        // 2. Ring line (Circle): start/end share name and geometry loops back; seqs keeps full loop order.
        val ringRoute =
            TappedTransitRoute(
                9001L,
                "subway",
                TransitLegMode.Subway,
                "Circle",
                listOf("Circle"),
                "#FFD300",
                null,
                "Edgware Road",
                "Edgware Road",
                "TfL",
                emptyList(),
            )
        val ringSegments =
            listOf(
                lineFeature(9001L, 51.520 to -0.168, 51.524 to -0.138, 51.515 to -0.072, 51.501 to -0.141, 51.520 to -0.168),
            )
        val ringStops =
            listOf(
                stopFeature(203L, "Victoria", 51.496, -0.144, "9001", "8"),
                stopFeature(201L, "Paddington", 51.515, -0.175, "9001", "1"),
                stopFeature(200L, "Edgware Road", 51.520, -0.168, "9001", "0"),
                stopFeature(202L, "Liverpool Street", 51.518, -0.081, "9001", "4"),
                stopFeature(204L, "High Street Kensington", 51.501, -0.193, "9001", "11"),
            )
        val ringDetails = computeTransitRouteDetails(ringRoute, ringSegments, ringStops)
        assertEquals(
            listOf("Edgware Road", "Paddington", "Liverpool Street", "Victoria", "High Street Kensington"),
            ringDetails.stops.map { it.name },
        )

        // 3. Busy hub serving 12 lines: opening the 12th line still includes the hub in its seqs position.
        val line12 = TappedTransitRoute(12L, "bus", TransitLegMode.Bus, "12", listOf("12"), null, null, "Start", "End", "TfL", emptyList())
        val busyHub =
            stopFeature(
                osmId = 301L,
                name = "Victoria Station",
                lat = 51.495,
                lon = -0.144,
                relIds = "1,2,3,4,5,6,7,8,9,10,11,12",
                seqs = "4,9,2,7,1,3,8,6,5,10,11,3",
            )
        val firstStop = stopFeature(300L, "Pimlico", 51.489, -0.133, "12", "0")
        val lastStop = stopFeature(302L, "Hyde Park Corner", 51.503, -0.153, "12", "7")
        val hubDetails =
            computeTransitRouteDetails(
                line12,
                listOf(lineFeature(12L, 51.489 to -0.133, 51.503 to -0.153)),
                listOf(lastStop, busyHub, firstStop),
            )
        assertEquals(12, parseTransitStopFeature(busyHub.properties!!, GeoPoint(51.495, -0.144))!!.relIds.size)
        assertEquals(listOf("Pimlico", "Victoria Station", "Hyde Park Corner"), hubDetails.stops.map { it.name })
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

    @Test
    fun uniqueCorridorRoutesCollapsesOppositeDirectionsIntoOneChipKeepingSelected() {
        val route =
            TappedTransitRoute(
                relId = 102L,
                modeRaw = "bus",
                mode = TransitLegMode.Bus,
                ref = "1",
                refs = listOf("1", "3", "6"),
                colourHex = "#6A1B9A",
                name = "Bus 1: Obernau, Dorf => Ebikon, Fildern",
                from = "Obernau, Dorf",
                to = "Ebikon, Fildern",
                operatorName = "VBL",
                corridorRoutes =
                    listOf(
                        CorridorTransitRoute(101L, "1", "Ebikon, Fildern", "Obernau, Dorf", "#6A1B9A"),
                        CorridorTransitRoute(103L, "3", "Löwenplatz", "Coburg", "#1565C0"),
                        CorridorTransitRoute(106L, "6", "Matthof", "Büttenen", "#2E7D32"),
                        CorridorTransitRoute(102L, "1", "Obernau, Dorf", "Ebikon, Fildern", "#6A1B9A"),
                    ),
            )
        val chips = uniqueCorridorRoutes(route)
        assertEquals(listOf("1", "3", "6"), chips.map { it.ref })
        // Keeps the currently selected direction's relId for line 1.
        assertEquals(102L, chips.first().relId)
        assertEquals("Obernau, Dorf → Ebikon, Fildern", routeTitleOf(route))
    }

    @Test
    fun transitStopPlaceOfUsesFileElementDirectlyWithoutLookup() {
        val pt = GeoPoint(47.3779, 8.5403)
        val zurichHb =
            JsonObject(
                mapOf(
                    "osm_id" to JsonPrimitive(1236383343L),
                    "osm_type" to JsonPrimitive(0),
                    "name" to JsonPrimitive("Zürich Hauptbahnhof"),
                    "mode" to JsonPrimitive("rail"),
                    "rank" to JsonPrimitive(1),
                ),
            )
        val luzernBus =
            JsonObject(
                mapOf(
                    "osm_id" to JsonPrimitive(1939897955L),
                    "osm_type" to JsonPrimitive(0),
                    "name" to JsonPrimitive("Luzern Bahnhof"),
                    "mode" to JsonPrimitive("bus"),
                    "rank" to JsonPrimitive(2),
                ),
            )
        assertEquals(OsmId(OsmType.Node, 1236383343L), transitStopPlaceOf(zurichHb, pt)?.osm)
        assertEquals(OsmId(OsmType.Node, 1939897955L), transitStopPlaceOf(luzernBus, pt)?.osm)
    }

    @Test
    fun computeTransitRouteDetailsChainsLongRouteAndOrdersStopsQuickly() {
        val routeFeatures =
            (0 until 300).map { i ->
                val lat0 = 47.20 + i * 0.001
                val lat1 = lat0 + 0.001
                Feature(
                    geometry = LineString(listOf(Position(8.54, lat0), Position(8.541, lat1))),
                    properties =
                        JsonObject(
                            mapOf(
                                "rel_id" to JsonPrimitive(777L),
                                "mode" to JsonPrimitive("train"),
                                "ref" to JsonPrimitive("S2"),
                                "operator" to JsonPrimitive("SBB"),
                            ),
                        ),
                )
            }
        val stopFeatures =
            (0 until 40).map { j ->
                val lat = 47.20 + j * 0.0075
                Feature(
                    geometry = Point(Position(8.5405, lat)),
                    properties =
                        JsonObject(
                            mapOf(
                                "osm_id" to JsonPrimitive(1000L + j),
                                "osm_type" to JsonPrimitive(0),
                                "name" to JsonPrimitive("Stop $j"),
                                "mode" to JsonPrimitive("train"),
                                "rank" to JsonPrimitive(1),
                                "rel_ids" to JsonPrimitive("777"),
                                "seqs" to JsonPrimitive("$j"),
                            ),
                        ),
                )
            }
        val route =
            TappedTransitRoute(
                777L,
                "train",
                TransitLegMode.Rail,
                "S2",
                listOf("S2"),
                "#0066CC",
                null,
                "Stop 0",
                "Stop 39",
                null,
                emptyList(),
            )
        lateinit var details: TransitVectorRouteDetails
        val elapsed =
            measureTime {
                details = computeTransitRouteDetails(route, routeFeatures.reversed(), stopFeatures.reversed())
            }
        assertEquals(300, details.segments.size)
        assertEquals(40, details.stops.size)
        assertEquals("Stop 0", details.stops.first().name)
        assertEquals("Stop 39", details.stops.last().name)
        assertEquals("SBB", details.operatorName)
        assertTrue(elapsed.inWholeMilliseconds < 1000, "Took too long: $elapsed")
    }

    @Test
    fun darkColorExpressionWrapsToColorInLuminanceLift() {
        val lifted = lightenColorExprForDarkSurface(expr("to-color", expr("get", "colour"), "#6699ff"))
        assertEquals("let", (lifted[0] as JsonPrimitive).content)
        assertTrue(lifted.toString().contains("to-rgba"))
        assertTrue(lifted.toString().contains("rgb"))
    }

    @Test
    fun stopNameTextFieldPutsZoomStepAtTopLevelNotInsideFormat() {
        val expr = stopNameTextFieldExpr(minLabelZoom = 15)
        assertEquals("step", (expr[0] as JsonPrimitive).content)
        assertEquals("[\"zoom\"]", expr[1].toString())
        assertEquals(JsonPrimitive(15), expr[3])
        assertTrue(!expr.toString().contains("format"))
        // Ensure both branches of stopNameTextField build without throwing.
        stopNameTextField(minLabelZoom = 15, hasFont = true)
        stopNameTextField(minLabelZoom = 15, hasFont = false)
    }

    @Test
    fun nightBusRefDetectionAndCorridorLabelSortKeyPrioritizeHigherModesAndDayBuses() {
        assertTrue(isNightBusRef("N82"))
        assertTrue(isNightBusRef("n1"))
        assertTrue(isNightBusRef("N 82"))
        assertTrue(!isNightBusRef("N"))
        assertTrue(!isNightBusRef("North"))
        assertTrue(!isNightBusRef("NE1"))
        assertTrue(!isNightBusRef("52"))
        assertTrue(!isNightBusRef(null))

        val sortExpr = refLabelSortKeyExpr().toString()
        assertTrue(sortExpr.startsWith("[\"match\",[\"get\",\"mode\"]"))
        assertTrue(sortExpr.contains("\"train\",0"))
        assertTrue(sortExpr.contains("\"subway\",1"))
        assertTrue(sortExpr.contains("\"ferry\",3"))
        assertTrue(sortExpr.contains("\"tram\",4"))
        assertTrue(sortExpr.contains("6,5"))
    }
}
