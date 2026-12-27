package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.decodeURLQueryComponent
import io.ktor.http.headersOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.mapCreditsOf
import to.pubky.maps.map.veganBadgeLayers
import to.pubky.maps.map.veganPinFeatures
import to.pubky.maps.map.veganPlaceOfPin
import to.pubky.maps.schedulerClock
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.registerTestSearchAssets
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/**
 * The map's vegan layer. `fixtures/overpass/vegan-zurich-cell.tsv` is the recorded Overpass answer
 * for Zürich cell (546, 3031) from ovp.dresel.systems.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VeganPlacesTest {
    private val answer = FileSystem.SYSTEM.read("src/commonTest/fixtures/overpass/vegan-zurich-cell.tsv".toPath()) { readUtf8() }
    private val cell = GridCell(546, 3031)

    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    @Test
    fun theQueryAsksForNamedPlacesWithDietVeganAndTheRoadProbe() {
        val vegan = "[\"diet:vegan\"~\"^(only|yes|limited)$\"]"
        assertEquals(
            "[out:csv(::type,::id,::lat,::lon,name,\"diet:vegan\";false)][timeout:20][bbox:47.359375,8.531250,47.375000,8.546875];" +
                "(node$vegan[name];" +
                "way$vegan[name][!highway][railway!=platform][public_transport!=platform];" +
                "relation$vegan[name][type=multipolygon];);" +
                "out center qt 3000;way[highway];make probe name=count(ways);out;make end;out;",
            overpassVeganQuery(cell.box),
        )
    }

    @Test
    fun aRealOverpassAnswerParsesEachPlaceAndFiltersEdgesAndInvalidLines() {
        val parsed = assertNotNull(parseOverpassVegan(answer, cell.box))
        assertTrue(parsed.mapped)
        assertEquals(15, parsed.places.size)
        assertEquals(
            VeganPlace(OsmId(OsmType.Node, 7063607023), 47.3687319, 8.5357146, "roots", Vegan.Only),
            parsed.places.find { it.name == "roots" },
        )
        assertEquals(Vegan.Yes, parsed.places.find { it.name == "Haus Hiltl" }?.vegan)

        val mixed =
            "node\t1\t47.36\t8.535\tLimited Spot\tlimited\n" +
                "way\t2\t47.365\t8.54\tVegan Way\tonly\n" +
                "relation\t3\t47.359375\t8.53125\tSouth West Edge\tyes\n" +
                "node\t4\t47.365\t8.54\tNon Vegan\tno\n" +
                "node\t5\t47.3750\t8.54\tNorth Edge\tyes\n" +
                "node\t6\t47.365\t8.546875\tEast Edge\tyes\n" +
                "node\t11\t47.359\t8.54\tSouth Out\tyes\n" +
                "node\t12\t47.365\t8.531\tWest Out\tyes\n" +
                "node\t7\tNaN\t8.54\tNaN Lat\tyes\n" +
                "node\t8\t47.365\tNaN\tNaN Lon\tyes\n" +
                "node\t9\tInfinity\t8.54\tInf Lat\tyes\n" +
                "node\t10\t47.365\t-Infinity\tNegInf Lon\tyes\n" +
                "node\t13\t-Infinity\t8.54\tNegInf Lat\tyes\n" +
                "node\t14\t47.365\tInfinity\tInf Lon\tyes\n" +
                "probe\t1\t\t\t42\t\n" +
                "end\t2\t\t\t\t\n"
        val custom = assertNotNull(parseOverpassVegan(mixed, cell.box))
        assertEquals(3, custom.places.size)
        assertEquals(Vegan.Limited, custom.places[0].vegan)
        assertEquals(OsmId(OsmType.Way, 2), custom.places[1].osm)
        assertEquals(OsmId(OsmType.Relation, 3), custom.places[2].osm)
        val earthBounds =
            "node\t15\t-90.0\t-180.0\tSouth Pole West\tyes\n" +
                "node\t16\t90.0\t180.0\tNorth Pole East\tyes\n" +
                "node\t17\t-91.0\t8.54\tToo South\tyes\n" +
                "node\t18\t91.0\t8.54\tToo North\tyes\n" +
                "node\t19\t47.365\t-181.0\tToo West\tyes\n" +
                "node\t20\t47.365\t181.0\tToo East\tyes\n" +
                "probe\t1\t\t\t1\t\n" +
                "end\t2\t\t\t\t\n"
        assertEquals(
            listOf(15L, 16L),
            assertNotNull(parseOverpassVegan(earthBounds, GeoBox(-200.0, -100.0, 200.0, 100.0))).places.map { it.osm.id },
        )

        assertNull(parseOverpassVegan(answer.substringBefore("probe"), cell.box))
        assertNull(parseOverpassVegan(answer.substringBefore("end"), cell.box))
        val unmapped = assertNotNull(parseOverpassVegan("probe\t1\t\t\t0\t\nend\t2\t\t\t\t\n", cell.box))
        assertEquals(emptyList(), unmapped.places)
        assertEquals(false, unmapped.mapped)
    }

    @Test
    fun overpassHandsOverOn429CutOffAndUnmappedRegions() =
        runTest {
            val asked = mutableListOf<String>()
            val queries = mutableListOf<String?>()
            val engine =
                MockEngine { request ->
                    asked += request.url.host
                    queries += (request.body as? FormDataContent)?.formData?.get("data")
                    when (request.url.host) {
                        "eu.example" -> respond("probe\t1\t\t\t0\t\nend\t2\t\t\t\t\n", HttpStatusCode.OK)
                        "busy.example" -> respondError(HttpStatusCode.TooManyRequests, headers = headersOf(HttpHeaders.RetryAfter, "60"))
                        "cut.example" -> respond(answer.substringBefore("end"), HttpStatusCode.OK)
                        else -> respond(answer, HttpStatusCode.OK)
                    }
                }
            val servers =
                listOf("eu.example", "busy.example", "cut.example", "ok.example").map { "https://$it/api/interpreter" }
            val got = assertIs<SourceAnswer.Answered<List<VeganPlace>>>(OverpassVegan(HttpClient(engine)).placesIn(servers, cell.box))
            assertEquals("https://ok.example/api/interpreter", got.server)
            assertEquals(15, got.value.size)
            assertEquals(listOf("eu.example", "busy.example", "cut.example", "ok.example"), asked)
            assertEquals(overpassVeganQuery(cell.box), queries.first()?.replace('+', ' ')?.decodeURLQueryComponent())

            val ocean =
                assertIs<SourceAnswer.Answered<List<VeganPlace>>>(
                    OverpassVegan(HttpClient(engine)).placesIn(listOf("https://eu.example/api/interpreter"), cell.box),
                )
            assertEquals(emptyList(), ocean.value)
        }

    @Test
    fun layerAsksCellsInViewCachesDrawsOfflineFallbackAndExposesDetails() =
        runTest {
            val clock = schedulerClock()
            val health = ServiceHealth()
            val source = FakeVeganSource()
            val offlinePlace = VeganPlace(OsmId(OsmType.Node, 9001), 47.367, 8.539, "Offline Café", Vegan.Only)
            val layer =
                VeganLayer(
                    source,
                    this,
                    health = health,
                    clock = clock,
                    offline = KeptVeganPlaces { listOf(offlinePlace) },
                    io = StandardTestDispatcher(testScheduler),
                )
            // Zoomed out (< 14) asks nothing and shows nothing; zoom 14 draws and asks.
            layer.onCameraIdle(cell.inner(), zoom = 13.9, servers = listOf("https://ovp.example"))
            runCurrent()
            assertEquals(emptyList(), source.asked)
            assertEquals(VeganLayerState(zoomedOut = true), layer.state.value)

            // Offline mode / no connection at zoom 14 draws kept offline places and reports no outage.
            layer.onCameraIdle(cell.inner(), zoom = 14.0, servers = listOf("https://ovp.example"), online = false)
            runCurrent()
            assertEquals(emptyList(), source.asked)
            assertEquals(listOf(offlinePlace), layer.state.value.places)
            assertEquals(emptySet(), health.missing.value)

            // Online: asks Overpass and replaces offline places with fresh answer, exposing detailsOf.
            val onlinePlace = VeganPlace(OsmId(OsmType.Node, 7063607023), 47.3687319, 8.5357146, "roots", Vegan.Only)
            source.answer = SourceAnswer.Answered(listOf(onlinePlace), "https://ovp.example")
            layer.onCameraIdle(cell.inner(), zoom = 16.0, servers = listOf("https://ovp.example"), online = true)
            runCurrent()
            assertEquals(listOf(cell.box), source.asked)
            assertEquals(listOf(onlinePlace), layer.state.value.places)
            assertEquals(mapOf("diet:vegan" to "only"), layer.detailsOf(onlinePlace.osm)?.facts)
            assertEquals(
                onlinePlace.toPlaceRef(),
                PlaceRef(
                    "https://www.openstreetmap.org/node/7063607023",
                    "roots",
                    GeoPoint(47.3687319, 8.5357146),
                    onlinePlace.osm,
                    PlaceSource.Map,
                ),
            )

            // First failed cell alone does not show the map notice; second failed cell triggers ServicePart.Vegan, and Try again recovers it.
            val east = GridCell(547, 3031)
            val west = GridCell(545, 3031)
            source.answer = SourceAnswer.Unreachable
            layer.onCameraIdle(east.inner(), zoom = 16.0, servers = listOf("https://ovp.example"), online = true)
            runCurrent()
            assertEquals(emptySet(), health.missing.value)
            assertEquals(false, layer.state.value.unreachable)

            layer.onCameraIdle(west.inner(), zoom = 16.0, servers = listOf("https://ovp.example"), online = true)
            runCurrent()
            assertEquals(setOf(ServicePart.Vegan), health.missing.value)
            assertEquals(true, layer.state.value.unreachable)

            val westOnline = VeganPlace(OsmId(OsmType.Node, 777), 47.367, 8.52, "West Vegan", Vegan.Yes)
            source.answer = SourceAnswer.Answered(listOf(westOnline), "https://ovp.example")
            health.tryAgain()
            runCurrent()
            assertEquals(emptySet(), health.missing.value)
            assertEquals(listOf(westOnline), layer.state.value.places)

            // Hide clears state and stops asking.
            layer.hide()
            assertEquals(VeganLayerState(), layer.state.value)
        }

    @Test
    fun overpassVeganRoutesSaoPauloToSouthAmericaEndpointAndBacksOffOn502() =
        runTest {
            val clock = schedulerClock()
            val fallback =
                to.pubky.maps.search
                    .ServerFallback(clock, backOffOnFailure = true)
            val saoPauloCell = gridCellOf(-23.5505, -46.6333)
            val paths = mutableListOf<String>()
            val spOk =
                "node\t88\t${saoPauloCell.box.south + 0.002}\t${saoPauloCell.box.west + 0.002}\tSP Veg\tonly\n" +
                    "probe\t1\t\t\t100\t\nend\t2\t\t\t\t\n"
            val engine =
                MockEngine { req ->
                    paths += "${req.url.host}${req.url.encodedPath}"
                    when {
                        req.url.host == "ovp.dresel.systems" && req.url.encodedPath == "/api-sa/interpreter" -> {
                            respondError(HttpStatusCode.BadGateway)
                        }

                        req.url.host == "overpass-api.de" -> {
                            respond(spOk)
                        }

                        else -> {
                            respondError(HttpStatusCode.ServiceUnavailable)
                        }
                    }
                }
            val source = OverpassVegan(HttpClient(engine), clock, fallback)
            val servers = ServerDefaults.lists[to.pubky.maps.config.Service.Overpass].map { it.url }

            val first = assertIs<SourceAnswer.Answered<List<VeganPlace>>>(source.placesIn(servers, saoPauloCell.box))
            assertEquals("SP Veg", first.value.single().name)
            assertEquals(
                listOf("ovp.dresel.systems/api-sa/interpreter", "overpass-api.de/api/interpreter"),
                paths,
            )

            // Within 30 s cooldown after 502, ovp.dresel.systems/api-sa is skipped.
            advanceTimeBy(1.minutes / 2 - kotlin.time.Duration.parse("5s"))
            paths.clear()
            source.placesIn(servers, saoPauloCell.box)
            assertEquals(listOf("overpass-api.de/api/interpreter"), paths)
        }

    @Test
    fun badgeLayersTappingAndCreditsMatchSpec() {
        val roots = VeganPlace(OsmId(OsmType.Node, 7063607023), 47.3687319, 8.5357146, "roots", Vegan.Only)
        val hiltl = VeganPlace(OsmId(OsmType.Node, 119247298), 47.3733042, 8.5367495, "Haus Hiltl", Vegan.Yes)
        val places = listOf(roots, hiltl)
        val features = veganPinFeatures(places)
        assertEquals(roots, veganPlaceOfPin(listOf(features.features[0].properties), places))
        assertNull(veganPlaceOfPin(listOf(null), places))
        assertEquals(listOf(Vegan.Limited, Vegan.Yes, Vegan.Only), veganBadgeLayers.map { it.vegan })
        assertEquals(
            listOf("pubky-vegan-dots-limited", "pubky-vegan-dots-yes", "pubky-vegan-dots-only"),
            veganBadgeLayers.map { it.dotId },
        )
        assertEquals(listOf("pubky-vegan-limited", "pubky-vegan-yes", "pubky-vegan-only"), veganBadgeLayers.map { it.id })
        assertTrue(veganBadgeLayers.none { it.ignorePlacement || it.allowOverlap })

        val plain = listOf(AttributionLink("Map style", "https://example.org"))
        assertEquals(plain, mapCreditsOf(plain, emptyList(), openStreetMap = false))
        assertEquals(plain + ServerDefaults.openStreetMap, mapCreditsOf(plain, emptyList(), openStreetMap = true))

        // Merging kept region/area details with newer live layers fills missing layer tags without overwriting or resurrecting older ones.
        val region = KeptDetails(mapOf("opening_hours" to "24/7"), fetchedAt = 1_000L)
        val newerVegan = KeptDetails(mapOf("diet:vegan" to "only"), fetchedAt = 2_000L)
        val olderWheelchair = KeptDetails(mapOf("wheelchair" to "yes"), fetchedAt = 500L)
        assertEquals(
            KeptDetails(mapOf("opening_hours" to "24/7", "diet:vegan" to "only"), fetchedAt = 1_000L),
            mergeKeptDetails(region, olderWheelchair, newerVegan),
        )
        assertEquals(KeptDetails(mapOf("wheelchair" to "yes"), fetchedAt = 500L), mergeKeptDetails(null, olderWheelchair))
        assertNull(mergeKeptDetails(null, null, null))
    }

    @Test
    fun wideZoomFourteenViewAsksAtMostNineCentreCells() =
        runTest {
            val source = FakeVeganSource()
            val layer = VeganLayer(source, this, io = StandardTestDispatcher(testScheduler))
            val wideView = GeoBox(west = 8.516, south = 47.344, east = 8.578, north = 47.406)
            assertEquals(16, cellsOf(wideView).size)
            layer.onCameraIdle(wideView, zoom = 14.0, servers = listOf("https://ovp.example"))
            runCurrent()
            assertEquals(VeganLayer.MAX_VIEW_CELLS, source.asked.size)
            assertEquals(cellsOf(wideView).take(VeganLayer.MAX_VIEW_CELLS).map { it.box }, source.asked)
        }

    private fun GridCell.inner(): GeoBox = GeoBox(box.west + 0.001, box.south + 0.001, box.east - 0.001, box.north - 0.001)

    private class FakeVeganSource : VeganSource {
        val asked = mutableListOf<GeoBox>()
        var answer: SourceAnswer<List<VeganPlace>> = SourceAnswer.Answered(emptyList(), "https://ovp.example")

        override suspend fun placesIn(
            servers: List<String>,
            box: GeoBox,
        ): SourceAnswer<List<VeganPlace>> {
            asked += box
            return answer
        }
    }

    @Test
    fun toPlaceRefLeavesPointNullWhenCoordinatesAreInvalid() {
        assertNull(VeganPlace(OsmId(OsmType.Node, 1), 91.0, 8.5, "Bad", Vegan.Yes).toPlaceRef().point)
    }
}
