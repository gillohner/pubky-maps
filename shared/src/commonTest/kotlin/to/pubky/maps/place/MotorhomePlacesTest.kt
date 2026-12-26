package to.pubky.maps.place

import androidx.compose.ui.graphics.Color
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
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.badgeStyle
import to.pubky.maps.map.mapCreditsOf
import to.pubky.maps.map.motorhomeBadgeLayers
import to.pubky.maps.map.motorhomePinFeatures
import to.pubky.maps.map.motorhomePlaceOfPin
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

@OptIn(ExperimentalCoroutinesApi::class)
class MotorhomePlacesTest {
    private val cell = GridCell(546, 3031)

    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    @Test
    fun queryAsksForCaravanCampDumpAndWaterWithDetailsAndProbe() {
        val extraCols = MOTORHOME_LAYER_FACT_KEYS.joinToString(",") { "\"$it\"" }
        assertEquals(
            "[out:csv(::type,::id,::lat,::lon,name,tourism,amenity,$extraCols;false)][timeout:20]" +
                "[bbox:47.359375,8.531250,47.375000,8.546875];" +
                "(nwr[\"tourism\"~\"^(caravan_site|camp_site)$\"];" +
                "nwr[\"amenity\"~\"^(sanitary_dump_station|water_point)$\"];);" +
                "out center qt 3000;way[highway];make probe name=count(ways);out;make end;out;",
            overpassMotorhomeQuery(cell.box),
        )
    }

    @Test
    fun parsesCaravanCampDumpWaterUnnamedAndFiltersEdges() {
        val tabs = "\t".repeat(MOTORHOME_LAYER_FACT_KEYS.size)
        val row1 =
            "node\t101\t47.365\t8.538\tStellplatz Limmat\tcaravan_site\t\t" +
                "yes\t\tcee_blue\tyes\tyes\tyes\tyes\tyes\t9\tApr-Oct\tyes\t15 EUR\n"
        val raw =
            row1 +
                "way\t202\t47.368\t8.540\tCamping Fischers Fritz\tcamp_site\t\tyes\tyes\tno\t\t\t\t\t\t\t\tno\t\n" +
                "node\t303\t47.369\t8.542\t\t\tsanitary_dump_station\t\t\t\tyes\t\tyes\tyes\tyes\t\t\tno\t\n" +
                "node\t404\t47.370\t8.543\t\t\twater_point\t\t\t\tyes\tno\t\t\t\t\t\tno\t\n" +
                // On north/east excluded boundary or outside west/south -> ignored.
                "node\t505\t47.375\t8.540\tNorth Edge\tcaravan_site\t$tabs\n" +
                "node\t506\t47.365\t8.546875\tEast Edge\tcamp_site\t$tabs\n" +
                "node\t507\t47.359\t8.540\tSouth Out\tcamp_site\t$tabs\n" +
                // Invalid coordinates or unrelated tags -> ignored.
                "node\t508\tNaN\t8.540\tBad Lat\tcamp_site\t$tabs\n" +
                "node\t509\t47.365\t8.540\tHotel Only\thotel\t$tabs\n" +
                "probe\t0\t0\t0\t120\t\t$tabs\n" +
                "end\t0\t0\t0\t\t\t$tabs\n"

        val parsed = assertNotNull(parseOverpassMotorhomes(raw, cell.box))
        assertTrue(parsed.mapped)
        assertEquals(4, parsed.places.size)

        val caravan = parsed.places[0]
        assertEquals(MotorhomeKind.CaravanSite, caravan.kind)
        assertEquals("Stellplatz Limmat", caravan.name)
        assertEquals("9", caravan.facts["maxlength"])
        assertEquals("Apr-Oct", caravan.facts["seasonal"])
        assertEquals("15 EUR", caravan.facts["charge"])

        val camp = parsed.places[1]
        assertEquals(MotorhomeKind.CampSite, camp.kind)
        assertEquals(OsmId(OsmType.Way, 202), camp.osm)

        val dump = parsed.places[2]
        assertEquals(MotorhomeKind.DumpStation, dump.kind)
        assertNull(dump.name)
        assertEquals("Dump station", dump.toPlaceRef().title)

        val water = parsed.places[3]
        assertEquals(MotorhomeKind.WaterPoint, water.kind)
        assertEquals("no", water.facts["drinking_water"])
        assertEquals("Water point", water.toPlaceRef().title)

        assertNull(parseOverpassMotorhomes(raw.substringBefore("end"), cell.box))
        assertNull(parseOverpassMotorhomes(raw.substringBefore("probe"), cell.box))
    }

    @Test
    fun overpassFailoverPostsQueryAndReadsNextServer() =
        runTest {
            val queries = mutableListOf<String?>()
            val tabs = "\t".repeat(MOTORHOME_LAYER_FACT_KEYS.size)
            val ok =
                "node\t101\t47.365\t8.538\tAire du Lac\tcaravan_site\t$tabs\n" +
                    "probe\t0\t0\t0\t12\t\t$tabs\n" +
                    "end\t0\t0\t0\t\t\t$tabs\n"
            val engine =
                MockEngine { request ->
                    queries += (request.body as? FormDataContent)?.formData?.get("data")
                    when (request.url.host) {
                        "down.example" -> respondError(HttpStatusCode.ServiceUnavailable)
                        else -> respond(ok, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/csv"))
                    }
                }
            val got =
                assertIs<SourceAnswer.Answered<List<MotorhomePlace>>>(
                    OverpassMotorhomes(HttpClient(engine)).placesIn(
                        listOf("https://down.example/api/interpreter", "https://good.example/api/interpreter"),
                        cell.box,
                    ),
                )
            assertEquals(1, got.value.size)
            assertEquals("Aire du Lac", got.value.single().name)
            assertEquals(overpassMotorhomeQuery(cell.box), queries.first()?.replace('+', ' ')?.decodeURLQueryComponent())
        }

    @Test
    fun layerShowsOfflineDrawsAtZoom14ExposesDetailsAndTriggersHealthOnTwoFailures() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val source = FakeMotorhomeSource()
            val health = ServiceHealth()
            val offlinePlace =
                MotorhomePlace(
                    osm = OsmId(OsmType.Node, 9001),
                    lat = 47.367,
                    lon = 8.539,
                    name = "Offline Stellplatz",
                    kind = MotorhomeKind.CaravanSite,
                    facts = mapOf("tourism" to "caravan_site", "power_supply" to "yes", "fee" to "no"),
                )
            val layer =
                MotorhomeLayer(
                    source,
                    backgroundScope,
                    health,
                    clock = schedulerClock(),
                    offline = KeptMotorhomePlaces { listOf(offlinePlace) },
                    io = dispatcher,
                )

            // Below zoom 14: layer stays hidden without querying Overpass.
            layer.onCameraIdle(cell.box, zoom = 13.0, servers = listOf("https://ovp.example"), online = true)
            runCurrent()
            assertEquals(MotorhomeLayerState(zoomedOut = true), layer.state.value)
            assertEquals(0, source.calls.size)

            // Offline mode skips Overpass and draws kept offline places before cells load.
            layer.onCameraIdle(cell.box, zoom = 14.0, servers = listOf("https://ovp.example"), online = false)
            runCurrent()
            assertEquals(listOf(offlinePlace), layer.state.value.places)
            assertEquals(0, source.calls.size)

            // At zoom 14 online: online answer replaces offline places and populates detailsOf.
            val onlinePlace =
                MotorhomePlace(
                    osm = OsmId(OsmType.Node, 101),
                    lat = 47.365,
                    lon = 8.538,
                    name = "Aire du Pont",
                    kind = MotorhomeKind.CaravanSite,
                    facts = mapOf("tourism" to "caravan_site", "water_point" to "yes", "sanitary_dump_station" to "yes"),
                )
            source.answer = SourceAnswer.Answered(listOf(onlinePlace), "https://ovp.example")
            layer.onCameraIdle(cell.box, zoom = 14.0, servers = listOf("https://ovp.example"), online = true)
            runCurrent()
            assertEquals(listOf(onlinePlace), layer.state.value.places)
            assertEquals("yes", layer.detailsOf(onlinePlace.osm)?.facts?.get("water_point"))

            // First failed cell does not raise outage; second failed cell raises ServicePart.Motorhomes; tryAgain clears it.
            val cell2 = GridCell(547, 3031)
            val cell3 = GridCell(548, 3031)
            source.answer = SourceAnswer.Unreachable
            layer.onCameraIdle(cell2.box, zoom = 14.0, servers = listOf("https://ovp.example"), online = true)
            runCurrent()
            assertEquals(emptySet(), health.missing.value)
            layer.onCameraIdle(cell3.box, zoom = 14.0, servers = listOf("https://ovp.example"), online = true)
            runCurrent()
            assertEquals(setOf(ServicePart.Motorhomes), health.missing.value)

            advanceTimeBy(2.minutes)
            source.answer = SourceAnswer.Answered(emptyList(), "https://ovp.example")
            layer.tryAgain()
            runCurrent()
            assertEquals(emptySet(), health.missing.value)

            // Going offline again on the cached cell keeps cached online data without calling Overpass.
            val callsBeforeOffline = source.calls.size
            layer.onCameraIdle(cell.box, zoom = 14.0, servers = listOf("https://ovp.example"), online = false)
            runCurrent()
            assertEquals(callsBeforeOffline, source.calls.size)

            layer.hide()
            assertEquals(MotorhomeLayerState(), layer.state.value)
        }

    @Test
    fun pinLookupPriorityAndCreditsWorkAsDocumented() {
        val caravan = MotorhomePlace(OsmId(OsmType.Node, 1), 47.36, 8.53, "Aire", MotorhomeKind.CaravanSite)
        val water = MotorhomePlace(OsmId(OsmType.Node, 2), 47.37, 8.54, null, MotorhomeKind.WaterPoint)
        val features = motorhomePinFeatures(listOf(caravan, water))
        assertEquals(caravan, motorhomePlaceOfPin(listOf(features.features[0].properties), listOf(caravan, water)))
        assertEquals(water, motorhomePlaceOfPin(listOf(features.features[1].properties), listOf(caravan, water)))
        assertNull(motorhomePlaceOfPin(listOf(null), listOf(caravan, water)))

        assertEquals(
            listOf(MotorhomeKind.WaterPoint, MotorhomeKind.DumpStation, MotorhomeKind.CampSite, MotorhomeKind.CaravanSite),
            motorhomeBadgeLayers.map { it.kind },
        )
        assertTrue(motorhomeBadgeLayers.none { it.ignorePlacement || it.allowOverlap })
        for (kind in MotorhomeKind.entries) {
            assertEquals(Color.White, kind.badgeStyle().second)
        }
        val base = listOf(AttributionLink("Map style", "https://example.org"))
        assertEquals(base, mapCreditsOf(base, emptyList(), openStreetMap = false))
        assertEquals(base + ServerDefaults.openStreetMap, mapCreditsOf(base, emptyList(), openStreetMap = true))
    }

    private class FakeMotorhomeSource : MotorhomeSource {
        val calls = mutableListOf<GeoBox>()
        var answer: SourceAnswer<List<MotorhomePlace>> =
            SourceAnswer.Answered(emptyList(), "https://ovp.example")

        override suspend fun placesIn(
            servers: List<String>,
            box: GeoBox,
        ): SourceAnswer<List<MotorhomePlace>> {
            calls += box
            return answer
        }
    }
}
