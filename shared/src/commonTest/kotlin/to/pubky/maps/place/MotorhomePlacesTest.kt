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
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

@OptIn(ExperimentalCoroutinesApi::class)
class MotorhomePlacesTest {
    private val cell = gridCellOf(47.365, 8.538, MotorhomeLayer.CELL_STEP)
    private val cellBox = cell.box(MotorhomeLayer.CELL_STEP)

    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    @Test
    fun queryAsksForCaravanCampDumpAndVehicleFilteredWaterPointsOnEighthDegreeCell() {
        assertEquals(0.125, cellBox.north - cellBox.south, 1e-9)
        assertEquals(0.125, cellBox.east - cellBox.west, 1e-9)
        assertEquals(GeoBox(west = 8.5, south = 47.25, east = 8.625, north = 47.375), cellBox)
        val extraCols = MOTORHOME_LAYER_FACT_KEYS.joinToString(",") { "\"$it\"" }
        assertTrue("caravans" in MOTORHOME_LAYER_FACT_KEYS)
        assertEquals(
            "[out:csv(::type,::id,::lat,::lon,name,tourism,amenity,$extraCols;false)][timeout:20]" +
                "[bbox:47.250000,8.500000,47.375000,8.625000];" +
                "nwr[\"tourism\"~\"^(.*;)? *(caravan_site|camp_site) *(;.*)?$\",i]->.sites;" +
                "nwr[\"amenity\"~\"^(.*;)? *(sanitary_dump_station|water_point) *(;.*)?$\",i]->.services;" +
                "nwr.services[\"amenity\"~\"^(.*;)? *sanitary_dump_station *(;.*)?$\",i]->.dumps;" +
                "nwr.services[\"amenity\"~\"^(.*;)? *water_point *(;.*)?$\",i]->.water;" +
                "(.sites;.dumps;)->.sd;" +
                "(.sd;" +
                "nwr.water[\"motorhome\"][\"motorhome\"!=\"no\"];" +
                "nwr.water[\"caravans\"][\"caravans\"!=\"no\"];" +
                "nwr.water[\"caravan\"][\"caravan\"!=\"no\"];" +
                "nwr.water(around.sd:50););" +
                "out center qt 3000;way[highway];make probe name=count(ways);out;make end;out;",
            overpassMotorhomeQuery(cellBox),
        )
    }

    @Test
    fun overpassQueryAndParserAdmitSemicolonMotorhomeTagsAndRejectSubstrings() {
        val query = overpassMotorhomeQuery(cellBox)
        val tourismRegex =
            Regex(Regex.escape("[\"tourism\"~\"") + "([^\"]+)" + Regex.escape("\",i]"))
                .find(query)
                ?.groupValues
                ?.get(1)
                ?.let { Regex(it, RegexOption.IGNORE_CASE) }
        assertNotNull(tourismRegex, "expected case-insensitive regex selector for tourism in $query")
        val matchingTourism =
            listOf(
                "caravan_site",
                "camp_site",
                "caravan_site;camp_site",
                "camp_site; caravan_site",
                "Caravan_Site ; camp_site",
                "attraction; camp_site ; hotel",
            )
        for (ok in matchingTourism) {
            assertTrue(tourismRegex.matches(ok), "tourism regex should match $ok")
        }
        val nonMatchingTourism =
            listOf(
                "my_caravan_site",
                "caravan_site_extra",
                "park caravan_site",
                "a; park caravan_site",
                "caravan_site extra; hotel",
                "picnic_site",
            )
        for (bad in nonMatchingTourism) {
            assertTrue(!tourismRegex.matches(bad), "tourism regex must reject $bad")
        }

        val amenityPatterns =
            Regex(Regex.escape("[\"amenity\"~\"") + "([^\"]+)" + Regex.escape("\",i]"))
                .findAll(query)
                .map { Regex(it.groupValues[1], RegexOption.IGNORE_CASE) }
                .toList()
        assertEquals(3, amenityPatterns.size, "expected regex selectors for services, dump and water in $query")
        // Only the services selector scans the whole cell; dump and water pick from its set.
        assertEquals(1, Regex(Regex.escape("nwr[\"amenity\"")).findAll(query).count(), query)
        assertEquals(2, Regex(Regex.escape("nwr.services[\"amenity\"")).findAll(query).count(), query)
        val (servicesRegex, dumpRegex, waterRegex) = amenityPatterns
        assertTrue(servicesRegex.matches("parking;sanitary_dump_station"))
        assertTrue(servicesRegex.matches("drinking_water ; Water_Point"))
        assertTrue(!servicesRegex.matches("sanitary_dump_station_closed"))
        assertTrue(!servicesRegex.matches("tap water_point"))
        assertTrue(!dumpRegex.matches("water_point"))
        assertTrue(!waterRegex.matches("sanitary_dump_station"))
        assertTrue(dumpRegex.matches("parking;sanitary_dump_station"))
        assertTrue(dumpRegex.matches("Parking ; Sanitary_Dump_Station ; toilets"))
        assertTrue(!dumpRegex.matches("sanitary_dump_station_closed"))
        assertTrue(waterRegex.matches("drinking_water;water_point"))
        assertTrue(waterRegex.matches("Water_Point ; Toilets"))
        assertTrue(!waterRegex.matches("water_point_park"))
        assertTrue(!waterRegex.matches("tap water_point"))

        val emptyFacts = MOTORHOME_LAYER_FACT_KEYS.joinToString("\t") { "" }

        fun factCols(overrides: Map<String, String>): String = MOTORHOME_LAYER_FACT_KEYS.joinToString("\t") { overrides[it].orEmpty() }
        val raw =
            "node\t801\t47.365\t8.538\t東京RVパーク\tcamp_site;caravan_site\t\t$emptyFacts\n" +
                "way\t802\t47.366\t8.539\tNairobi Picnic Camp\tcamp_site; picnic_site\t\t$emptyFacts\n" +
                "node\t803\t47.367\t8.540\tParque Camper\t\tparking;sanitary_dump_station\t$emptyFacts\n" +
                "node\t804\t47.368\t8.541\t\t\tdrinking_water;water_point\t$emptyFacts\n" +
                "node\t805\t47.369\t8.542\tFake Site\tmy_caravan_site\t\t$emptyFacts\n" +
                "node\t806\t47.370\t8.543\tMixed Site\tCaravan_Site ; camp_site\t\t$emptyFacts\n" +
                "node\t807\t47.371\t8.544\tForbidden Water\t\twater_point;toilets\t" +
                factCols(mapOf("motorhome" to "no")) + "\n" +
                "probe\t0\t0\t0\t50\t\t\t$emptyFacts\n" +
                "end\t0\t0\t0\t\t\t\t$emptyFacts\n"
        val parsed = assertNotNull(parseOverpassMotorhomes(raw, cellBox))
        assertEquals(5, parsed.places.size)
        val byId = parsed.places.associateBy { it.osm }
        assertEquals(MotorhomeKind.CaravanSite, byId[OsmId(OsmType.Node, 801)]?.kind)
        assertEquals("camp_site;caravan_site", byId[OsmId(OsmType.Node, 801)]?.facts?.get("tourism"))
        assertEquals(MotorhomeKind.CampSite, byId[OsmId(OsmType.Way, 802)]?.kind)
        assertEquals(MotorhomeKind.DumpStation, byId[OsmId(OsmType.Node, 803)]?.kind)
        assertEquals("parking;sanitary_dump_station", byId[OsmId(OsmType.Node, 803)]?.facts?.get("amenity"))
        assertEquals(MotorhomeKind.WaterPoint, byId[OsmId(OsmType.Node, 804)]?.kind)
        assertNull(byId[OsmId(OsmType.Node, 805)])
        assertEquals(MotorhomeKind.CaravanSite, byId[OsmId(OsmType.Node, 806)]?.kind)
        assertNull(byId[OsmId(OsmType.Node, 807)])
    }

    @Test
    fun parsesCaravanCampDumpWaterUnnamedAndFiltersEdgesAndNoVehicleWater() {
        val tabs = "\t".repeat(MOTORHOME_LAYER_FACT_KEYS.size)
        val mhIdx = MOTORHOME_LAYER_FACT_KEYS.indexOf("motorhome")
        val dwIdx = MOTORHOME_LAYER_FACT_KEYS.indexOf("drinking_water")

        fun factCols(overrides: Map<String, String>): String = MOTORHOME_LAYER_FACT_KEYS.joinToString("\t") { overrides[it].orEmpty() }
        val row1 =
            "node\t101\t47.365\t8.538\tStellplatz Limmat\tcaravan_site\t\t" +
                factCols(
                    mapOf(
                        "motorhome" to "yes",
                        "caravans" to "yes",
                        "power_supply" to "cee_blue",
                        "water_point" to "yes",
                        "sanitary_dump_station" to "yes",
                        "sanitary_dump_station:grey_water" to "yes",
                        "sanitary_dump_station:chemical_toilet" to "yes",
                        "maxlength" to "9",
                        "seasonal" to "Apr-Oct",
                        "drinking_water" to "yes",
                        "charge" to "15 EUR",
                    ),
                ) + "\n"
        val row2 =
            "way\t202\t47.368\t8.540\tCamping Fischers Fritz\tcamp_site\t\t" +
                factCols(mapOf("motorhome" to "yes", "caravan" to "yes", "power_supply" to "no", "drinking_water" to "no")) + "\n"
        val row3 =
            "node\t303\t47.369\t8.542\t\t\tsanitary_dump_station\t" +
                factCols(
                    mapOf(
                        "water_point" to "yes",
                        "sanitary_dump_station" to "yes",
                        "sanitary_dump_station:grey_water" to "yes",
                        "sanitary_dump_station:chemical_toilet" to "yes",
                        "drinking_water" to "no",
                    ),
                ) +
                "\n"
        val row4 =
            "node\t404\t47.370\t8.543\t\t\twater_point\t" +
                factCols(mapOf("water_point" to "yes", "drinking_water" to "no")) + "\n"
        val row5ForbiddenWater =
            "node\t405\t47.371\t8.544\t\t\twater_point\t" +
                factCols(mapOf("motorhome" to "no", "caravans" to "no", "water_point" to "yes")) + "\n"
        assertTrue(mhIdx >= 0 && dwIdx >= 0)
        val raw =
            row1 +
                row2 +
                row3 +
                row4 +
                row5ForbiddenWater +
                // On north/east excluded boundary or outside west/south -> ignored.
                "node\t505\t47.375\t8.540\tNorth Edge\tcaravan_site\t$tabs\n" +
                "node\t506\t47.365\t8.625\tEast Edge\tcamp_site\t$tabs\n" +
                "node\t507\t47.249\t8.540\tSouth Out\tcamp_site\t$tabs\n" +
                // Invalid coordinates or unrelated tags -> ignored.
                "node\t508\tNaN\t8.540\tBad Lat\tcamp_site\t$tabs\n" +
                "node\t509\t47.365\t8.540\tHotel Only\thotel\t$tabs\n" +
                "probe\t0\t0\t0\t120\t\t$tabs\n" +
                "end\t0\t0\t0\t\t\t$tabs\n"

        val parsed = assertNotNull(parseOverpassMotorhomes(raw, cellBox))
        assertTrue(parsed.mapped)
        assertEquals(4, parsed.places.size)

        val caravan = parsed.places[0]
        assertEquals(MotorhomeKind.CaravanSite, caravan.kind)
        assertEquals("Stellplatz Limmat", caravan.name)
        assertEquals("yes", caravan.facts["caravans"])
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

        assertNull(parseOverpassMotorhomes(raw.substringBefore("end"), cellBox))
        assertNull(parseOverpassMotorhomes(raw.substringBefore("probe"), cellBox))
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
                        cellBox,
                    ),
                )
            assertEquals(1, got.value.size)
            assertEquals("Aire du Lac", got.value.single().name)
            assertEquals(overpassMotorhomeQuery(cellBox), queries.first()?.replace('+', ' ')?.decodeURLQueryComponent())
        }

    @Test
    fun layerShowsOfflineDrawsAtZoom11ExposesDetailsAndTriggersHealthOnTwoFailures() =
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

            // Below zoom 11: layer stays hidden without querying Overpass.
            layer.onCameraIdle(cellBox, zoom = 10.5, servers = listOf("https://ovp.example"), online = true)
            runCurrent()
            assertEquals(MotorhomeLayerState(zoomedOut = true), layer.state.value)
            assertEquals(0, source.calls.size)

            // Offline mode skips Overpass and draws kept offline places from zoom 11.
            layer.onCameraIdle(cellBox, zoom = 11.0, servers = listOf("https://ovp.example"), online = false)
            runCurrent()
            assertEquals(listOf(offlinePlace), layer.state.value.places)
            assertEquals(0, source.calls.size)

            // At zoom 11 online: online answer replaces offline places and populates detailsOf.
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
            layer.onCameraIdle(cellBox, zoom = 11.0, servers = listOf("https://ovp.example"), online = true)
            runCurrent()
            assertEquals(listOf(onlinePlace), layer.state.value.places)
            assertEquals("yes", layer.detailsOf(onlinePlace.osm)?.facts?.get("water_point"))

            // First failed cell does not raise outage; second failed cell raises ServicePart.Motorhomes; tryAgain clears it.
            val cell2 = gridCellOf(47.40, 8.54, MotorhomeLayer.CELL_STEP)
            val cell3 = gridCellOf(47.55, 8.54, MotorhomeLayer.CELL_STEP)
            source.answer = SourceAnswer.Unreachable
            layer.onCameraIdle(cell2.box(MotorhomeLayer.CELL_STEP), zoom = 11.0, servers = listOf("https://ovp.example"), online = true)
            runCurrent()
            assertEquals(emptySet(), health.missing.value)
            layer.onCameraIdle(cell3.box(MotorhomeLayer.CELL_STEP), zoom = 11.0, servers = listOf("https://ovp.example"), online = true)
            runCurrent()
            assertEquals(setOf(ServicePart.Motorhomes), health.missing.value)

            advanceTimeBy(2.minutes)
            source.answer = SourceAnswer.Answered(emptyList(), "https://ovp.example")
            layer.tryAgain()
            runCurrent()
            assertEquals(emptySet(), health.missing.value)

            // Going offline again on the cached cell keeps cached online data without calling Overpass.
            val callsBeforeOffline = source.calls.size
            layer.onCameraIdle(cellBox, zoom = 11.0, servers = listOf("https://ovp.example"), online = false)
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

    @Test
    fun corruptCoordinatesAndNonPositiveIdsAreSkippedAcrossParsingAndOfflineHelpers() {
        assertNull(MotorhomePlace(OsmId(OsmType.Node, 1), 95.0, 8.5, "Bad", MotorhomeKind.CaravanSite).toPlaceRef().point)

        val tabs = "\t".repeat(MOTORHOME_LAYER_FACT_KEYS.size)
        val outOfEarthCsv =
            "node\t1\t95.0\t8.5\tNorth Pole+\tcaravan_site\t\t$tabs\n" +
                "probe\t1\t\t\t1\t\t$tabs\n" +
                "end\t2\t\t\t\t\t$tabs\n"
        val parsedOut = parseOverpassMotorhomes(outOfEarthCsv, GeoBox(west = 8.0, south = 94.0, east = 9.0, north = 96.0))
        assertEquals(emptyList(), parsedOut?.places)

        assertNull(motorhomePlaceFromFacts(OsmId(OsmType.Node, 1), Double.NaN, 8.5, "NaN", "tourism", "caravan_site", null))
        assertNull(motorhomePlaceFromFacts(OsmId(OsmType.Node, 0), 47.36, 8.54, "Zero", "tourism", "caravan_site", null))

        val nanWater = MotorhomePlace(OsmId(OsmType.Node, 10), Double.NaN, 8.54, null, MotorhomeKind.WaterPoint)
        assertEquals(emptyList(), filterTimedMotorhomes(listOf(TimedMotorhome(nanWater.osm, nanWater, 1L) to nanWater), cellBox))

        val validWater = MotorhomePlace(OsmId(OsmType.Node, 11), 47.36, 8.54, null, MotorhomeKind.WaterPoint)
        val badSite = MotorhomePlace(OsmId(OsmType.Node, 12), Double.NaN, 8.54, null, MotorhomeKind.CaravanSite)
        assertTrue(!isVehicleWaterPoint(validWater, listOf(badSite)))
    }

    @Test
    fun semicolonDelimitedTourismAndAmenityResolveMotorhomeKindsAndPreserveFullFacts() {
        assertEquals(MotorhomeKind.CaravanSite, motorhomeKindOf("caravan_site;camp_site", null))
        assertEquals(MotorhomeKind.CaravanSite, motorhomeKindOf(" Camp_Site ; caravan_site ", null))
        assertEquals(MotorhomeKind.CampSite, motorhomeKindOf("camp_site;picnic_site", null))
        assertEquals(MotorhomeKind.DumpStation, motorhomeKindOf(null, "parking;sanitary_dump_station"))
        assertEquals(MotorhomeKind.WaterPoint, motorhomeKindOf(null, "drinking_water;water_point"))

        val fromTagOnly =
            motorhomePlaceFromFacts(
                osm = OsmId(OsmType.Way, 701),
                lat = 35.68,
                lon = 139.76,
                name = "東京RVパーク",
                tagKey = "tourism",
                tagValue = "caravan_site;camp_site",
                factsJson = """{"fee":"no"}""",
            )
        assertEquals(MotorhomeKind.CaravanSite, fromTagOnly?.kind)
        assertEquals("caravan_site;camp_site", fromTagOnly?.facts?.get("tourism"))
        assertEquals("no", fromTagOnly?.facts?.get("fee"))

        val reversed =
            motorhomePlaceFromFacts(
                osm = OsmId(OsmType.Way, 702),
                lat = -1.29,
                lon = 36.82,
                name = "Nairobi Camp",
                tagKey = "tourism",
                tagValue = "camp_site;caravan_site",
                factsJson = """{"tourism":"camp_site;caravan_site","power_supply":"yes"}""",
            )
        assertEquals(MotorhomeKind.CaravanSite, reversed?.kind)
        assertEquals("camp_site;caravan_site", reversed?.facts?.get("tourism"))

        val dumpAtParking =
            motorhomePlaceFromFacts(
                osm = OsmId(OsmType.Node, 703),
                lat = -23.55,
                lon = -46.63,
                name = "Parque Camper",
                tagKey = "amenity",
                tagValue = "parking;sanitary_dump_station",
                factsJson = null,
            )
        assertEquals(MotorhomeKind.DumpStation, dumpAtParking?.kind)
        assertEquals("parking;sanitary_dump_station", dumpAtParking?.facts?.get("amenity"))
    }

    @Test
    fun aLayerPlaceWithAChargerInItsAmenityListHasNoPlugsAsked() {
        // The layer asks for no `socket:*` tag, so its row must not say "Plug not known"; `amenity` alone is no proof.
        val dump =
            MotorhomePlace(
                OsmId(OsmType.Node, 7),
                47.0,
                8.3,
                kind = MotorhomeKind.DumpStation,
                facts = mapOf("amenity" to "sanitary_dump_station;charging_station"),
            ).toPlaceRef()
        assertFalse(dump.plugsAsked)
        assertTrue(dump.copy(askedPlugs = true).plugsAsked)
        assertTrue(dump.copy(facts = dump.facts + ("socket:type2" to "2")).plugsAsked)
    }
}
