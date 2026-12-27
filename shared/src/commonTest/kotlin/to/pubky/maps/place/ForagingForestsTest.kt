package to.pubky.maps.place

import androidx.compose.runtime.saveable.SaverScope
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
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.ForagingForestSaver
import to.pubky.maps.map.foragingForestFeatures
import to.pubky.maps.map.foragingForestOfPin
import to.pubky.maps.map.foragingPillScore
import to.pubky.maps.schedulerClock
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * Forest leaf types (`landuse=forest` / `natural=wood` + `leaf_type`) on the Foraging layer.
 * `fixtures/overpass/forest-zurich-cell.tsv` is the recorded Overpass answer for Zürich cell
 * (547, 3030) from ovp.dresel.systems.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ForagingForestsTest {
    private val answer = FileSystem.SYSTEM.read("src/commonTest/fixtures/overpass/forest-zurich-cell.tsv".toPath()) { readUtf8() }
    private val cell = GridCell(547, 3030)

    @Test
    fun theQueryAsksForForestsAndWoodsWithLeafTypeAndTheRoadProbe() {
        val leaf = "[leaf_type~\"^(broadleaved|needleleaved|mixed)$\"]"
        assertEquals(
            "[out:csv(::type,::id,::lat,::lon,name,leaf_type;false)][timeout:20][bbox:47.343750,8.546875,47.359375,8.562500];" +
                "(way[landuse=forest]$leaf;" +
                "way[natural=wood]$leaf;" +
                "relation[landuse=forest]$leaf[type=multipolygon];" +
                "relation[natural=wood]$leaf[type=multipolygon];);" +
                "out center qt 500;way[highway];make probe name=count(ways);out;make end;out;",
            overpassForestQuery(cell.box),
        )
    }

    @Test
    fun aRealOverpassAnswerParsesEachForestIncludingCentresOutsideTheCellAndFiltersInvalidLines() {
        val parsed = assertNotNull(parseOverpassForests(answer))
        assertTrue(parsed.mapped)
        // way 978246195 touches the cell even though its centre (47.3594896) lies north of 47.359375.
        assertEquals(3, parsed.places.size)
        assertEquals(
            ForagingForest(OsmId(OsmType.Way, 978246195), 47.3594896, 8.5602764, null, ForestType.Broadleaved),
            parsed.places[0],
        )
        assertEquals(
            ForagingForest(OsmId(OsmType.Way, 1119341147), 47.3537433, 8.5526393, null, ForestType.Mixed),
            parsed.places[1],
        )
        assertEquals(
            ForagingForest(OsmId(OsmType.Way, 312661403), 47.3580214, 8.5608600, null, ForestType.Broadleaved),
            parsed.places[2],
        )

        val customText =
            "way\t10\t47.35\t8.55\tSihlwald\tbroadleaved\n" +
                "relation\t20\t48.3981548\t2.6551917\tFontainebleau\tneedleleaved\n" +
                "relation\t20\t48.3981548\t2.6551917\tFontainebleau\tneedleleaved\n" +
                "node\t30\t47.351\t8.552\tTree\tbroadleaved\n" +
                "way\t40\t47.351\t8.552\tWinter\tleafless\n" +
                "way\t50\tNaN\t8.552\tNaN Lat\tbroadleaved\n" +
                "way\t51\t47.351\tNaN\tNaN Lon\tbroadleaved\n" +
                "way\t52\tInfinity\t8.552\tInf Lat\tbroadleaved\n" +
                "way\t53\t47.351\t-Infinity\tNegInf Lon\tbroadleaved\n" +
                "way\t54\t-Infinity\t8.552\tNegInf Lat\tbroadleaved\n" +
                "way\t55\t47.351\tInfinity\tInf Lon\tbroadleaved\n" +
                "way\t56\t-90.5\t8.552\tPast South\tbroadleaved\n" +
                "way\t57\t90.5\t8.552\tPast North\tbroadleaved\n" +
                "way\t58\t47.351\t-180.5\tPast West\tbroadleaved\n" +
                "way\t59\t47.351\t180.5\tPast East\tbroadleaved\n" +
                "way\t60\t-90.0\t-180.0\tSouth Pole West\tbroadleaved\n" +
                "way\t61\t90.0\t180.0\tNorth Pole East\tmixed\n" +
                "probe\t1\t\t\t99\t\n" +
                "end\t2\t\t\t\t\n"
        val custom = assertNotNull(parseOverpassForests(customText))
        assertEquals(4, custom.places.size)
        assertEquals("Sihlwald", custom.places[0].name)
        assertEquals(ForestType.Broadleaved, custom.places[0].leafType)
        assertEquals(OsmId(OsmType.Relation, 20), custom.places[1].osm)
        assertEquals("Fontainebleau", custom.places[1].name)
        assertEquals(ForestType.Needleleaved, custom.places[1].leafType)
        assertEquals(listOf(10L, 20L, 60L, 61L), custom.places.map { it.osm.id })

        assertNull(parseOverpassForests(answer.substringBefore("probe")))
        assertNull(parseOverpassForests(answer.substringBefore("end")))
        val unmapped = assertNotNull(parseOverpassForests("probe\t1\t\t\t0\t\nend\t2\t\t\t\t\n"))
        assertEquals(emptyList(), unmapped.places)
        assertFalse(unmapped.mapped)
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
            val got =
                assertIs<SourceAnswer.Answered<List<ForagingForest>>>(
                    OverpassForagingForests(HttpClient(engine)).forestsIn(servers, cell.box),
                )
            assertEquals("https://ok.example/api/interpreter", got.server)
            assertEquals(3, got.value.size)
            assertEquals(listOf("eu.example", "busy.example", "cut.example", "ok.example"), asked)
            assertEquals(overpassForestQuery(cell.box), queries.first()?.replace('+', ' ')?.decodeURLQueryComponent())
        }

    @Test
    fun aCellInsideALargeForestShowsItAndTwoCellsShareOneBadgeAndOneCount() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val largeForest =
                ForagingForest(
                    osm = OsmId(OsmType.Relation, 3273950),
                    lat = 48.3981548,
                    lon = 2.6551917,
                    name = "Forêt de Fontainebleau",
                    leafType = ForestType.Needleleaved,
                )
            var calls = 0
            val forestLayer =
                ForagingForestLayer(
                    source = { _, _ ->
                        calls++
                        SourceAnswer.Answered(listOf(largeForest), "https://overpass.example")
                    },
                    scope = backgroundScope,
                    io = dispatcher,
                )
            // View spanning two adjacent 1/64° cells inside 0.1° cell (484, 26), while largeForest's
            // bounding-box centre (48.398) lies south in (483, 26).
            forestLayer.onCameraIdle(
                GeoBox(west = 2.642, south = 48.408, east = 2.658, north = 48.420),
                14.0,
                listOf("https://overpass.example"),
            )
            runCurrent()
            assertEquals(2, calls)
            assertEquals(listOf(largeForest), forestLayer.state.value.places)
            val cellForests = forestLayer.forestsInCell(ForagingCell(484, 26))
            assertEquals(listOf(largeForest), cellForests)
            assertEquals(ForestSummary(needleleaved = 1), summarizeForests(cellForests))
        }

    @Test
    fun forestRatingPillUsesBestMatchingInSeasonSpeciesOrFallsBackToLeafType() {
        val forecast =
            ForagingForecast(
                cell = ForagingCell(473, 85),
                score = 72,
                rating = ForagingRating.Good,
                rain14dMm = 42.0,
                rainRecent5dMm = 14.0,
                tempMean7dC = 14.0,
                tempMin7dC = 8.0,
                inSeason =
                    listOf(
                        SpeciesForecast(ForagingSpecies.Chanterelle, 72, ForagingRating.Good),
                        SpeciesForecast(ForagingSpecies.Porcini, 68, ForagingRating.Good),
                    ),
                fetchedAt = 1_700_000_000_000L,
            )
        assertEquals(ForagingRating.Good to 72, foragingPillScore(forecast, null))
        assertEquals(
            ForagingRating.Good to 68,
            foragingPillScore(
                forecast,
                ForagingForest(OsmId(OsmType.Relation, 77094), 47.38, 8.58, "Zürichberg", ForestType.Broadleaved),
            ),
        )
        assertEquals(
            ForagingRating.Good to 72,
            foragingPillScore(
                forecast,
                ForagingForest(OsmId(OsmType.Way, 965708024), 47.37, 8.55, null, ForestType.Needleleaved),
            ),
        )
        val juneForecast = forecast.copy(inSeason = listOf(SpeciesForecast(ForagingSpecies.Chanterelle, 72, ForagingRating.Good)))
        assertNull(
            foragingPillScore(
                juneForecast,
                ForagingForest(OsmId(OsmType.Relation, 77094), 47.38, 8.58, "Zürichberg", ForestType.Broadleaved),
            ),
        )
    }

    @Test
    fun aFlightThatEndsAHairUnderTheMinZoomStillAsks() =
        runTest {
            var calls = 0
            val layer =
                ForagingForestLayer(
                    source = { _, _ ->
                        calls++
                        SourceAnswer.Answered(emptyList(), "https://overpass.example")
                    },
                    scope = backgroundScope,
                    clock = schedulerClock(),
                    io = StandardTestDispatcher(testScheduler),
                )
            val view = GeoBox(west = 8.547, south = 47.344, east = 8.562, north = 47.359)
            layer.onCameraIdle(view, 13.99, listOf("https://overpass.example"))
            runCurrent()
            assertEquals(0, calls)
            assertTrue(layer.state.value.zoomedOut)

            // Measured on a phone after "geo:47.35,8.55?z=14": MapLibre rests at 13.999999998220481.
            layer.onCameraIdle(view, 13.999999998220481, listOf("https://overpass.example"))
            runCurrent()
            assertEquals(1, calls)
            assertFalse(layer.state.value.zoomedOut)
        }

    @Test
    fun forestLayerRespectsMinZoomCachesAndSharesServicePartIndependently() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val clock = schedulerClock()
            val health = ServiceHealth()
            var weatherFails = false
            var forestFails = false
            var forestCalls = 0

            val weatherLayer =
                ForagingLayer(
                    source = { _, cells ->
                        if (weatherFails) {
                            SourceAnswer.Unreachable
                        } else {
                            SourceAnswer.Answered(
                                cells.associateWith {
                                    ForagingWeather(
                                        rainMm = List(15) { 3.0 },
                                        tempMeanC = List(15) { 14.0 },
                                        tempMinC = List(15) { 8.0 },
                                    )
                                },
                                "https://meteo.example",
                            )
                        }
                    },
                    scope = backgroundScope,
                    health = health,
                    clock = clock,
                )
            val forestLayer =
                ForagingForestLayer(
                    source = { _, _ ->
                        forestCalls++
                        if (forestFails) {
                            SourceAnswer.Unreachable
                        } else {
                            SourceAnswer.Answered(
                                listOf(
                                    ForagingForest(
                                        OsmId(OsmType.Way, 1119341147),
                                        47.3537433,
                                        8.5526393,
                                        "Uetliberg",
                                        ForestType.Mixed,
                                    ),
                                ),
                                "https://overpass.example",
                            )
                        }
                    },
                    scope = backgroundScope,
                    health = health,
                    clock = clock,
                    io = dispatcher,
                )

            val view = GeoBox(west = 8.548, south = 47.345, east = 8.561, north = 47.358)
            // Zoom 12: weather loads, forest layer stays zoomed out without clearing weather's outage later.
            weatherFails = true
            weatherLayer.onCameraIdle(view, 12.0, listOf("https://meteo.example"), online = true)
            forestLayer.onCameraIdle(view, 12.0, listOf("https://overpass.example"), online = true)
            runCurrent()
            assertEquals(0, forestCalls)
            assertTrue(forestLayer.state.value.zoomedOut)
            assertTrue(ServicePart.Foraging in health.missing.value)

            // Weather recovers; zooming to 14 loads forests and records them per 0.1° cell.
            weatherFails = false
            weatherLayer.tryAgain()
            forestLayer.onCameraIdle(view, 14.0, listOf("https://overpass.example"), online = true)
            runCurrent()
            assertEquals(1, forestCalls)
            assertEquals(1, forestLayer.state.value.places.size)
            assertFalse(ServicePart.Foraging in health.missing.value)
            val foragingCell = foragingCellOf(47.3537433, 8.5526393)
            assertEquals(ForagingCell(473, 85), foragingCell)
            assertEquals(1, forestLayer.forestsInCell(foragingCell).size)
            assertNotNull(weatherLayer.forecastOf(foragingCell))

            // Panning back within 7 days uses the cache; after 7 days it refreshes.
            forestLayer.onCameraIdle(view, 14.0, listOf("https://overpass.example"), online = true)
            runCurrent()
            assertEquals(1, forestCalls)

            // First failed cell does not falsely trip ServicePart.Foraging; second failure does.
            advanceTimeBy(7.days + 1.hours)
            forestFails = true
            forestLayer.onCameraIdle(view, 14.0, listOf("https://overpass.example"), online = true)
            runCurrent()
            assertFalse(forestLayer.state.value.unreachable)
            assertFalse(ServicePart.Foraging in health.missing.value)

            advanceTimeBy(2.minutes)
            forestLayer.onCameraIdle(view, 14.0, listOf("https://overpass.example"), online = true)
            runCurrent()
            assertTrue(forestLayer.state.value.unreachable)
            assertTrue(ServicePart.Foraging in health.missing.value)

            // Zooming out below 14 recovers only the forest layer's outage reporter.
            forestLayer.onCameraIdle(view, 13.0, listOf("https://overpass.example"), online = true)
            runCurrent()
            assertFalse(ServicePart.Foraging in health.missing.value)

            // Retry via tryAgain() recovers when Overpass answers again.
            advanceTimeBy(2.minutes)
            forestFails = false
            forestLayer.onCameraIdle(view, 14.0, listOf("https://overpass.example"), online = true)
            runCurrent()
            assertFalse(forestLayer.state.value.unreachable)
            assertFalse(ServicePart.Foraging in health.missing.value)

            // Direct tryAgain() after two failures and hide() clear outage and state.
            advanceTimeBy(7.days + 1.hours)
            forestFails = true
            forestLayer.onCameraIdle(view, 14.0, listOf("https://overpass.example"), online = true)
            runCurrent()
            advanceTimeBy(2.minutes)
            forestLayer.onCameraIdle(view, 14.0, listOf("https://overpass.example"), online = true)
            runCurrent()
            assertTrue(forestLayer.state.value.unreachable)
            forestFails = false
            assertTrue(forestLayer.tryAgain())
            runCurrent()
            assertFalse(forestLayer.state.value.unreachable)

            forestLayer.hide()
            assertEquals(ForagingForestLayerState(), forestLayer.state.value)
        }

    @Test
    fun forestsInCellMatchesForagingCellOfOnDecimalBoundaries() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val boundaryLat = 1.7
            val boundaryLon = 10.7
            val cell = foragingCellOf(boundaryLat, boundaryLon)
            val forestLayer =
                ForagingForestLayer(
                    source = { _, box ->
                        val items =
                            if (boundaryLat >= box.south && boundaryLat < box.north &&
                                boundaryLon >= box.west && boundaryLon < box.east
                            ) {
                                listOf(
                                    ForagingForest(
                                        OsmId(OsmType.Way, 901),
                                        boundaryLat,
                                        boundaryLon,
                                        null,
                                        ForestType.Broadleaved,
                                    ),
                                )
                            } else {
                                emptyList()
                            }
                        SourceAnswer.Answered(items, "https://overpass.example")
                    },
                    scope = backgroundScope,
                    io = dispatcher,
                )
            forestLayer.onCameraIdle(
                GeoBox(west = 10.695, south = 1.695, east = 10.705, north = 1.705),
                14.0,
                listOf("https://overpass.example"),
            )
            runCurrent()
            assertEquals(1, forestLayer.forestsInCell(cell).size)
        }

    @Test
    fun speciesForestMatchingAndSummaryWorkAsExpected() {
        assertTrue(ForagingSpecies.Chanterelle.matchesForest(ForestType.Needleleaved))
        assertTrue(ForagingSpecies.Chanterelle.matchesForest(ForestType.Mixed))
        assertFalse(ForagingSpecies.Chanterelle.matchesForest(ForestType.Broadleaved))
        assertEquals("Prefers conifer or mixed", ForagingSpecies.Chanterelle.forestMatchHint(ForestType.Broadleaved))
        assertEquals("Matches conifer forest", ForagingSpecies.Chanterelle.forestMatchHint(ForestType.Needleleaved))

        assertTrue(ForagingSpecies.Morel.matchesForest(ForestType.Broadleaved))
        assertFalse(ForagingSpecies.Morel.matchesForest(ForestType.Needleleaved))
        assertTrue(ForagingSpecies.Oyster.matchesForest(ForestType.Broadleaved))
        assertFalse(ForagingSpecies.Oyster.matchesForest(ForestType.Needleleaved))
        assertTrue(ForagingSpecies.Porcini.matchesForest(ForestType.Broadleaved))
        assertTrue(ForagingSpecies.Porcini.matchesForest(ForestType.Needleleaved))

        val summary =
            summarizeForests(
                listOf(
                    ForagingForest(OsmId(OsmType.Way, 1), 47.35, 8.55, null, ForestType.Broadleaved),
                    ForagingForest(OsmId(OsmType.Way, 2), 47.35, 8.55, null, ForestType.Broadleaved),
                    ForagingForest(OsmId(OsmType.Way, 3), 47.35, 8.55, null, ForestType.Mixed),
                ),
            )
        assertEquals(3, summary.total)
        assertEquals("2 broadleaf · 1 mixed", summary.formatSummary())
        assertTrue(summary.matches(ForagingSpecies.Chanterelle))
        assertTrue(summary.matches(ForagingSpecies.Morel))

        val coniferOnly = ForestSummary(needleleaved = 2)
        assertFalse(coniferOnly.matches(ForagingSpecies.Morel))
        assertTrue(coniferOnly.matches(ForagingSpecies.Chanterelle))
    }

    @Test
    fun forestFeaturesTapLookupPlaceRefAndSaverRoundTrip() {
        val named = ForagingForest(OsmId(OsmType.Relation, 77094), 47.3803291, 8.5841496, "Zürichberg", ForestType.Broadleaved)
        val unnamed = ForagingForest(OsmId(OsmType.Way, 142285750), 47.3444520, 8.4869886, null, ForestType.Mixed)
        val features = foragingForestFeatures(listOf(named, unnamed))
        assertEquals(2, features.features.size)
        assertEquals(named, foragingForestOfPin(listOf(features.features[0].properties), listOf(named, unnamed)))
        assertEquals(unnamed, foragingForestOfPin(listOf(features.features[1].properties), listOf(named, unnamed)))

        val namedRef = named.toPlaceRef()
        assertEquals("https://www.openstreetmap.org/relation/77094", namedRef.uri)
        assertEquals("Zürichberg", namedRef.name)
        assertEquals(GeoPoint(47.3803291, 8.5841496), namedRef.point)

        val unnamedRef = unnamed.toPlaceRef()
        assertEquals("Mixed forest", unnamedRef.name)

        val scope = SaverScope { true }
        val savedNamed = with(ForagingForestSaver) { scope.save(named) }!! as List<*>
        assertEquals(named, ForagingForestSaver.restore(savedNamed))
        val savedUnnamed = with(ForagingForestSaver) { scope.save(unnamed) }!!
        assertEquals(unnamed, ForagingForestSaver.restore(savedUnnamed))

        assertNull(ForagingForestSaver.restore(savedNamed.take(3)))
        assertNull(ForagingForestSaver.restore(savedNamed.toMutableList().also { it[0] = 99 }))
        assertNull(ForagingForestSaver.restore(savedNamed.toMutableList().also { it[1] = 0L }))
        assertNull(ForagingForestSaver.restore(savedNamed.toMutableList().also { it[2] = Double.NaN }))
        assertNull(ForagingForestSaver.restore(savedNamed.toMutableList().also { it[3] = 185.0 }))
        assertNull(ForagingForestSaver.restore(savedNamed.toMutableList().also { it[4] = 123 }))
        assertNull(ForagingForestSaver.restore(savedNamed.toMutableList().also { it[5] = -1 }))
    }
}
