package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.decodeURLQueryComponent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.mapCreditsOf
import to.pubky.maps.map.wheelchairBadgeLayers
import to.pubky.maps.map.wheelchairPinFeatures
import to.pubky.maps.map.wheelchairPlaceOfPin
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.registerTestSearchAssets
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.coroutines.CoroutineContext
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * The map's wheelchair access layer. `fixtures/overpass/wheelchair-zurich-cell.tsv` is 20 lines of
 * ovp.dresel.systems' answer to [overpassWheelchairQuery] for the grid cell (546, 3031), Zürich's
 * Enge and Selnau (2026-12-16: 1,358 places, 79 kB, 7 s): named nodes, two public toilets without a
 * name, ways, a multipolygon, one way whose centre lies south of the cell, the probe and the end line.
 */
class WheelchairPlacesTest {
    private val answer = FileSystem.SYSTEM.read("src/commonTest/fixtures/overpass/wheelchair-zurich-cell.tsv".toPath()) { readUtf8() }
    private val cell = WheelchairCell(546, 3031)
    private val server = "https://ovp.dresel.systems/api/interpreter"

    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    @Test
    fun aCellIsASixtyFourthOfADegree() {
        assertEquals(GeoBox(west = 8.53125, south = 47.359375, east = 8.546875, north = 47.375), cell.box)
    }

    @Test
    fun aViewAsksTheCellsItTouchesTheOneAtItsCentreFirst() {
        // A phone's view at zoom 16 in Zürich's centre: inside one cell.
        assertEquals(listOf(cell), cellsOf(GeoBox(west = 8.535, south = 47.362, east = 8.539, north = 47.368)))
        // Across a corner of four cells, nearest the centre (north-east of the corner) first.
        val corner = cellsOf(GeoBox(west = 8.544, south = 47.372, east = 8.5525, north = 47.379))
        assertEquals(WheelchairCell(547, 3032), corner.first())
        assertEquals(setOf(546, 547), corner.map { it.x }.toSet())
        assertEquals(setOf(3031, 3032), corner.map { it.y }.toSet())
        // A view whose east edge lies on the grid touches no cell beyond it.
        assertEquals(listOf(cell), cellsOf(GeoBox(west = 8.535, south = 47.362, east = 8.546875, north = 47.368)))
        // South and west of 0°, the cells count down.
        assertEquals(listOf(WheelchairCell(-1, -1)), cellsOf(GeoBox(west = -0.01, south = -0.01, east = -0.005, north = -0.005)))
    }

    @Test
    fun theQueryNamesTheCellAndLeavesOutStreetsPlatformsStopPositionsAndRoutes() {
        val access = "[wheelchair~\"^(yes|limited|no)$\"]"
        assertEquals(
            "[out:csv(::type,::id,::lat,::lon,name,amenity,wheelchair;false)][timeout:20][bbox:47.359375,8.531250,47.375000,8.546875];" +
                "(node$access[name][public_transport!=stop_position];" +
                "way$access[name][!highway][railway!=platform][public_transport!=platform];" +
                "relation$access[name][type=multipolygon];nwr[amenity=toilets]$access[!name];);" +
                "out center qt 3000;way[highway];make probe name=count(ways);out;make end;out;",
            overpassWheelchairQuery(cell.box),
        )
    }

    @Test
    fun anAnswerGivesThePlacesWhoseCentreIsInTheCell() {
        val parsed = assertNotNull(parseOverpassWheelchair(answer, cell.box))
        assertTrue(parsed.mapped)
        // 18 places, less the way whose centre lies south of the cell (another cell's).
        assertEquals(17, parsed.places.size)
        assertNull(parsed.places.find { it.osm == OsmId(OsmType.Way, 509201280) })
        assertEquals(
            WheelchairPlace(OsmId(OsmType.Node, 92612575), 47.3648083, 8.5313604, "Burgermeister", Wheelchair.Yes),
            parsed.places.find { it.name == "Burgermeister" },
        )
        assertEquals(Wheelchair.No, parsed.places.find { it.name == "Art of Flowers" }?.access)
        assertEquals(Wheelchair.Limited, parsed.places.find { it.name == "Lago Montagna" }?.access)
        // A quoted name keeps its quotes.
        assertNotNull(parsed.places.find { it.name == "Brunnen mit \"wasserspeiendem Schwan\"" })
        // A way and a relation come as their centre.
        assertEquals(47.3607154, parsed.places.find { it.osm == OsmId(OsmType.Way, 507576676) }?.lat)
        assertEquals("Kongresshaus Zürich", parsed.places.find { it.osm.type == OsmType.Relation }?.name)
        // Public toilets without a name are marked, and their page says what they are.
        val toilets = parsed.places.filter { it.toilets }
        assertEquals(2, toilets.size)
        assertEquals(listOf(null, null), toilets.map { it.name })
        assertEquals("Toilets", toilets.first().toPlaceRef().name)
        assertEquals("https://www.openstreetmap.org/node/1032369187", toilets.first().toPlaceRef().uri)
        assertEquals(PlaceSource.Map, toilets.first().toPlaceRef().source)
    }

    @Test
    fun anAnswerCutOffOrAnErrorPageIsNoAnswer() {
        assertNull(parseOverpassWheelchair(answer.substringBefore("probe"), cell.box))
        // The end line without the probe: not this query's answer.
        assertNull(parseOverpassWheelchair(answer.lines().filterNot { it.startsWith("probe") }.joinToString("\n"), cell.box))
        assertNull(parseOverpassWheelchair("<?xml version=\"1.0\"?>\n<html><body>runtime error</body></html>", cell.box))
        // A server with no street in the cell holds no map there.
        val unmapped = assertNotNull(parseOverpassWheelchair("probe\t1\t\t\t0\t\t\nend\t2\t\t\t\t\t\n", cell.box))
        assertFalse(unmapped.mapped)
        assertEquals(emptyList(), unmapped.places)

        val badCoords =
            "node\t1\tNaN\t8.54\tNaN Lat\t\tyes\n" +
                "node\t2\t47.365\tNaN\tNaN Lon\t\tyes\n" +
                "node\t3\tInfinity\t8.54\tInf Lat\t\tyes\n" +
                "node\t4\t-Infinity\t8.54\tNegInf Lat\t\tyes\n" +
                "node\t5\t47.365\tInfinity\tInf Lon\t\tyes\n" +
                "node\t6\t47.365\t-Infinity\tNegInf Lon\t\tyes\n" +
                "node\t7\t47.359\t8.54\tSouth Out\t\tyes\n" +
                "node\t8\t47.365\t8.531\tWest Out\t\tyes\n" +
                "node\t9\t47.375\t8.54\tNorth Edge\t\tyes\n" +
                "node\t10\t47.365\t8.546875\tEast Edge\t\tyes\n" +
                "node\t11\t47.359375\t8.53125\tSouth West Edge\t\tyes\n" +
                "probe\t1\t\t\t1\t\t\n" +
                "end\t2\t\t\t\t\t\n"
        assertEquals(listOf(11L), assertNotNull(parseOverpassWheelchair(badCoords, cell.box)).places.map { it.osm.id })
        val earthBounds =
            "node\t12\t-90.0\t-180.0\tSouth Pole West\t\tyes\n" +
                "node\t13\t90.0\t180.0\tNorth Pole East\t\tyes\n" +
                "node\t14\t-91.0\t8.54\tToo South\t\tyes\n" +
                "node\t15\t91.0\t8.54\tToo North\t\tyes\n" +
                "node\t16\t47.365\t-181.0\tToo West\t\tyes\n" +
                "node\t17\t47.365\t181.0\tToo East\t\tyes\n" +
                "probe\t1\t\t\t1\t\t\n" +
                "end\t2\t\t\t\t\t\n"
        assertEquals(
            listOf(12L, 13L),
            assertNotNull(parseOverpassWheelchair(earthBounds, GeoBox(-200.0, -100.0, 200.0, 100.0))).places.map { it.osm.id },
        )
    }

    @Test
    fun aServerThatFailsOrHoldsNoMapOfTheCellHandsOverToTheNext() =
        runTest {
            val asked = mutableListOf<String>()
            val queries = mutableListOf<String>()
            val engine =
                MockEngine { request ->
                    asked += request.url.host
                    queries += (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
                    when (request.url.host) {
                        "down.test" -> respondError(HttpStatusCode.GatewayTimeout)
                        "europe.test" -> respond("probe\t1\t\t\t0\t\t\nend\t2\t\t\t\t\t\n")
                        "cut.test" -> respond(answer.substringBefore("probe"))
                        else -> respond(answer)
                    }
                }
            val servers = listOf("https://down.test/api/interpreter", "https://europe.test/api/interpreter", "https://cut.test/i", server)
            val result =
                assertIs<SourceAnswer.Answered<List<WheelchairPlace>>>(OverpassWheelchair(HttpClient(engine)).placesIn(servers, cell.box))
            assertEquals(server, result.server)
            assertEquals(17, result.value.size)
            assertEquals(listOf("down.test", "europe.test", "cut.test", "ovp.dresel.systems"), asked)
            // Posted as Overpass' data form field.
            assertEquals("data=" + overpassWheelchairQuery(cell.box), queries.first().replace('+', ' ').decodeURLQueryComponent())
        }

    @Test
    fun aCellNoServerHoldsAMapOfIsEmpty() =
        runTest {
            val engine = MockEngine { respond("probe\t1\t\t\t0\t\t\nend\t2\t\t\t\t\t\n") }
            val servers = listOf("https://a.test/i", "https://b.test/i")
            val result =
                assertIs<SourceAnswer.Answered<List<WheelchairPlace>>>(OverpassWheelchair(HttpClient(engine)).placesIn(servers, cell.box))
            assertEquals(emptyList(), result.value)
            // One server failing and the other holding no map: unreachable, asked again later.
            val mixed =
                MockEngine { request ->
                    if (request.url.host ==
                        "a.test"
                    ) {
                        respondError(HttpStatusCode.ServiceUnavailable)
                    } else {
                        respond("probe\t1\t\t\t0\t\t\nend\t2\t\t\t\t\t\n")
                    }
                }
            assertEquals(SourceAnswer.Unreachable, OverpassWheelchair(HttpClient(mixed)).placesIn(servers, cell.box))
        }

    @Test
    fun asksFromZoomFourteenAndNothingFurtherOut() =
        runTest {
            val run = LayerRun(this)
            run.layer.onCameraIdle(enge, zoom = 13.9, servers = listOf(server))
            runCurrent()
            assertEquals(emptyList(), run.source.asked)
            assertTrue(run.layer.state.value.zoomedOut)

            run.layer.onCameraIdle(enge, zoom = 14.0, servers = listOf(server))
            runCurrent()
            assertEquals(listOf(cell.box), run.source.asked)
            assertFalse(run.layer.state.value.zoomedOut)
        }

    @Test
    fun wideZoomFourteenViewAsksAtMostNineCentreCells() =
        runTest {
            val run = LayerRun(this)
            // 4x4 = 16 cells centered near cell (546, 3031)
            val wideView = GeoBox(west = 8.516, south = 47.344, east = 8.578, north = 47.406)
            assertEquals(16, cellsOf(wideView).size)
            run.layer.onCameraIdle(wideView, zoom = 14.0, servers = listOf(server))
            runCurrent()
            assertEquals(WheelchairLayer.MAX_VIEW_CELLS, run.source.asked.size)
            assertEquals(cellsOf(wideView).take(WheelchairLayer.MAX_VIEW_CELLS).map { it.box }, run.source.asked)
        }

    @Test
    fun theCellsInViewAreAskedOneAtATimeAndDrawnAsTheyCome() =
        runTest {
            val run = LayerRun(this, hold = true)
            val view = GeoBox(west = 8.544, south = 47.372, east = 8.5525, north = 47.379)
            run.layer.onCameraIdle(view, zoom = 16.5, servers = listOf(server))
            runCurrent()
            assertFalse(run.layer.state.value.zoomedOut)
            // One request at a time, the centre's cell first.
            assertEquals(listOf(WheelchairCell(547, 3032).box), run.source.asked)
            run.source.release(placeIn(WheelchairCell(547, 3032), "Kunsthaus"))
            runCurrent()
            assertEquals(
                listOf("Kunsthaus"),
                run.layer.state.value.places
                    .map { it.name },
            )
            assertEquals(2, run.source.asked.size)
            repeat(3) { i ->
                run.source.release(placeIn(cellsOf(view)[i + 1], "Place $i"))
                runCurrent()
            }
            assertEquals(4, run.source.asked.size)
            assertEquals(4, run.layer.state.value.places.size)
            // Back over the same streets: nothing is asked again.
            run.layer.onCameraIdle(view, zoom = 17.0, servers = listOf(server))
            runCurrent()
            assertEquals(4, run.source.asked.size)
            assertEquals(4, run.layer.state.value.places.size)
        }

    @Test
    fun aViewThatMovesOnWhileACellIsAskedAsksItsOwnCellsNext() =
        runTest {
            val run = LayerRun(this, hold = true)
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            assertEquals(listOf(cell.box), run.source.asked)
            // The user pans one cell east before the answer came: the running request is not cancelled
            // (Overpass refuses the same query twice at once), the new view's cell is asked after it.
            val east = WheelchairCell(547, 3031)
            run.layer.onCameraIdle(GeoBox(8.548, 47.362, 8.552, 47.368), zoom = 16.0, servers = listOf(server))
            runCurrent()
            assertEquals(1, run.source.asked.size)
            run.source.release(placeIn(cell, "Enge"))
            runCurrent()
            assertEquals(listOf(cell.box, east.box), run.source.asked)
            // The old view's places are not drawn in the new one.
            assertEquals(emptyList(), run.layer.state.value.places)
            run.source.release(placeIn(east, "Seefeld"))
            runCurrent()
            assertEquals(
                listOf("Seefeld"),
                run.layer.state.value.places
                    .map { it.name },
            )
        }

    @Test
    fun aSingleFailedCellDoesNotShowTheNoticeAndASecondFailureBacksOffUntilTryAgain() =
        runTest {
            val health = ServiceHealth()
            val clock = MovableClock(Instant.parse("2026-12-16T09:00:00Z"))
            val run = LayerRun(this, health = health, clock = clock, answer = SourceAnswer.Unreachable)
            // First failed cell: recorded, no map notice yet for a badge layer.
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            assertFalse(run.layer.state.value.unreachable)
            assertEquals(emptySet(), health.missing.value)
            // Rest within the first minute asks nothing.
            run.layer.onCameraIdle(enge, zoom = 16.2, servers = listOf(server))
            runCurrent()
            assertEquals(1, run.source.asked.size)
            // Second failed cell (1 minute later): now the outage shows, and next backoff doubles to 2 minutes.
            clock.at += 1.minutes
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            assertEquals(2, run.source.asked.size)
            assertTrue(run.layer.state.value.unreachable)
            assertEquals(setOf(ServicePart.Wheelchair), health.missing.value)
            clock.at += 1.minutes
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            assertEquals(2, run.source.asked.size)
            // Try again asks at once; an answer takes the notice back.
            run.source.answer = SourceAnswer.Answered(listOf(placeIn(cell, "Enge")), server)
            health.tryAgain()
            runCurrent()
            assertEquals(3, run.source.asked.size)
            assertFalse(run.layer.state.value.unreachable)
            assertEquals(emptySet(), health.missing.value)
            assertEquals(
                listOf("Enge"),
                run.layer.state.value.places
                    .map { it.name },
            )
        }

    @Test
    fun aTryAgainThatFailsAgainSaysSoAtOnce() =
        runTest {
            val health = ServiceHealth()
            val clock = MovableClock(Instant.parse("2026-12-16T09:00:00Z"))
            val run = LayerRun(this, health = health, clock = clock, answer = SourceAnswer.Unreachable)
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            clock.at += 1.minutes
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            assertEquals(setOf(ServicePart.Wheelchair), health.missing.value)
            health.tryAgain()
            assertEquals(setOf(ServicePart.Wheelchair), health.retrying.value)
            runCurrent()
            assertEquals(3, run.source.asked.size)
            // The chip's list does not wait on "Trying again…": the part failed again.
            assertEquals(emptySet(), health.retrying.value)
            assertEquals(setOf(ServicePart.Wheelchair), health.missing.value)
            assertTrue(run.layer.state.value.unreachable)
        }

    @Test
    fun theOutageIsTakenBackWhenNoCellInViewIsMissing() =
        runTest {
            val health = ServiceHealth()
            val clock = MovableClock(Instant.parse("2026-12-16T09:00:00Z"))
            val run = LayerRun(this, health = health, clock = clock, answer = SourceAnswer.Unreachable)
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            clock.at += 1.minutes
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            assertEquals(setOf(ServicePart.Wheelchair), health.missing.value)
            // Zoomed out, nothing of the layer is drawn or missing.
            run.layer.onCameraIdle(enge, zoom = 13.0, servers = listOf(server))
            assertFalse(run.layer.state.value.unreachable)
            assertEquals(emptySet(), health.missing.value)
            assertFalse(run.layer.tryAgain())
            // Back in, within the backoff: the failed cell is missing again, and said so.
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            assertTrue(run.layer.state.value.unreachable)
            assertEquals(setOf(ServicePart.Wheelchair), health.missing.value)
            assertEquals(2, run.source.asked.size)
            // Over a kept cell elsewhere, nothing is missing.
            val east = WheelchairCell(547, 3031)
            run.source.answer = SourceAnswer.Answered(listOf(placeIn(east, "Seefeld")), server)
            run.layer.onCameraIdle(GeoBox(8.548, 47.362, 8.552, 47.368), zoom = 16.0, servers = listOf(server))
            runCurrent()
            assertFalse(run.layer.state.value.unreachable)
            assertEquals(emptySet(), health.missing.value)
        }

    @Test
    fun turnedOffAndOnWhileACellIsAskedItsQueryIsNotSentTwice() =
        runTest {
            val run = LayerRun(this, hold = true)
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            run.layer.hide()
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            // Overpass would refuse the same query while the first runs: the running one is let finish.
            assertEquals(1, run.source.asked.size)
            run.source.release(placeIn(cell, "Enge"))
            runCurrent()
            assertEquals(
                listOf("Enge"),
                run.layer.state.value.places
                    .map { it.name },
            )
            assertEquals(1, run.source.asked.size)
        }

    @Test
    fun anAnswerThatComesAfterTheLayerWasTurnedOffDrawsNothing() =
        runTest {
            val run = LayerRun(this, hold = true)
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            run.layer.hide()
            run.source.release(placeIn(cell, "Enge"))
            runCurrent()
            assertEquals(WheelchairLayerState(), run.layer.state.value)
            // Kept for the next time.
            assertNotNull(run.layer.detailsOf(placeIn(cell, "Enge").osm))
        }

    @Test
    fun aFailedCellIsAskedAgainAtARestAfterTheMinute() =
        runTest {
            val clock = MovableClock(Instant.parse("2026-12-16T09:00:00Z"))
            val run = LayerRun(this, clock = clock, answer = SourceAnswer.Unreachable)
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            clock.at += 1.minutes
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            assertEquals(2, run.source.asked.size)
        }

    @Test
    fun aKeptCellIsAskedAgainAfterSevenDays() =
        runTest {
            val clock = MovableClock(Instant.parse("2026-12-16T09:00:00Z"))
            val run = LayerRun(this, clock = clock)
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            clock.at += 6.days
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            assertEquals(1, run.source.asked.size)
            clock.at += 1.days
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            assertEquals(2, run.source.asked.size)
        }

    @Test
    fun turnedOffTheLayerDrawsNothingTakesItsLineBackAndKeepsItsCells() =
        runTest {
            val health = ServiceHealth()
            val clock = MovableClock(Instant.parse("2026-12-16T09:00:00Z"))
            val run = LayerRun(this, health = health, clock = clock, answer = SourceAnswer.Unreachable)
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            clock.at += 1.minutes
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            assertEquals(setOf(ServicePart.Wheelchair), health.missing.value)
            run.layer.hide()
            assertEquals(WheelchairLayerState(), run.layer.state.value)
            assertEquals(emptySet(), health.missing.value)
            // Nothing to try again while it is off.
            assertFalse(run.layer.tryAgain())

            run.source.answer = SourceAnswer.Answered(listOf(placeIn(cell, "Enge")), server)
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            run.layer.hide()
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            // The cell was kept: drawn again without a request.
            assertEquals(3, run.source.asked.size)
            assertEquals(
                listOf("Enge"),
                run.layer.state.value.places
                    .map { it.name },
            )
        }

    @Test
    fun theOldestCellsOutOfViewGoFirstPastTheCap() =
        runTest {
            val clock = MovableClock(Instant.parse("2026-12-16T09:00:00Z"))
            val run = LayerRun(this, clock = clock, maxCells = 2, perCell = true)
            val cells = listOf(WheelchairCell(540, 3031), WheelchairCell(541, 3031), WheelchairCell(542, 3031))
            for (c in cells) {
                clock.at += 1.minutes
                run.layer.onCameraIdle(c.inner(), zoom = 16.0, servers = listOf(server))
                runCurrent()
            }
            assertEquals(3, run.source.asked.size)
            // The first cell went; the second is still kept.
            run.layer.onCameraIdle(cells[1].inner(), zoom = 16.0, servers = listOf(server))
            runCurrent()
            assertEquals(3, run.source.asked.size)
            run.layer.onCameraIdle(cells[0].inner(), zoom = 16.0, servers = listOf(server))
            runCurrent()
            assertEquals(4, run.source.asked.size)
        }

    @Test
    fun thePageOfAPlaceTheLayerDrewSaysItsAccess() =
        runTest {
            val run =
                LayerRun(this, answer = SourceAnswer.Answered(assertNotNull(parseOverpassWheelchair(answer, cell.box)).places, server))
            val starbucks = OsmId(OsmType.Node, 305017101)
            assertNull(run.layer.detailsOf(starbucks))
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server))
            runCurrent()
            val kept = assertNotNull(run.layer.detailsOf(starbucks))
            assertEquals(mapOf("wheelchair" to "yes"), kept.facts)
            assertEquals(Wheelchair.Yes, OsmDetails.from(kept.facts)?.wheelchair)
            assertEquals(mapOf("wheelchair" to "limited"), run.layer.detailsOf(OsmId(OsmType.Node, 1418197176))?.facts)
            assertNull(run.layer.detailsOf(OsmId(OsmType.Node, 1)))
        }

    @Test
    fun aBadgeTapOpensItsPlace() {
        val places = assertNotNull(parseOverpassWheelchair(answer, cell.box)).places
        val features = wheelchairPinFeatures(places)
        assertEquals(places.size, features.features.size)
        val amara = places.first { it.name == "Amara" }
        val feature = features.features[places.indexOf(amara)]
        assertEquals("Yes", feature.properties?.get("access")?.let { (it as kotlinx.serialization.json.JsonPrimitive).content })
        assertEquals(amara, wheelchairPlaceOfPin(listOf(feature.properties), places))
        assertNull(wheelchairPlaceOfPin(listOf(null), places))
    }

    @Test
    fun badgesGiveWayToEachOtherAccessibleFirst() {
        // The last layer composed is the upper one, which MapLibre places first.
        assertEquals(listOf(Wheelchair.No, Wheelchair.Limited, Wheelchair.Yes), wheelchairBadgeLayers.map { it.access })
        assertEquals(
            listOf("pubky-wheelchair-dots-no", "pubky-wheelchair-dots-limited", "pubky-wheelchair-dots-yes"),
            wheelchairBadgeLayers.map { it.dotId },
        )
        assertEquals(listOf("pubky-wheelchair-no", "pubky-wheelchair-limited", "pubky-wheelchair-yes"), wheelchairBadgeLayers.map { it.id })
        // A badge that ignored placement would be seen by no other badge, and none would give way.
        assertTrue(wheelchairBadgeLayers.none { it.ignorePlacement || it.allowOverlap })
    }

    @Test
    fun theBadgesCreditOpenStreetMapOnce() {
        val plain = listOf(AttributionLink("My tiles", "https://tiles.example.org"))
        assertEquals(plain, mapCreditsOf(plain, emptyList(), wheelchair = false))
        assertEquals(plain + ServerDefaults.openStreetMap, mapCreditsOf(plain, emptyList(), wheelchair = true))
        // A style and a layer that credit OpenStreetMap already show it once.
        val style = plain + ServerDefaults.openStreetMap
        assertEquals(style, mapCreditsOf(style, listOf(ServerDefaults.openStreetMap), wheelchair = true))
    }

    @Test
    fun offlineModeDrawsKeptPlacesWithoutAskingOverpassAndReportsNoOutage() =
        runTest {
            val health = ServiceHealth()
            val keptOffline =
                listOf(
                    placeIn(cell, "Offline Café"),
                    placeIn(WheelchairCell(547, 3032), "Elsewhere"),
                )
            val run = LayerRun(this, health = health, offline = KeptWheelchairPlaces { keptOffline })
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server), online = false)
            runCurrent()
            assertEquals(emptyList(), run.source.asked)
            assertEquals(
                listOf("Offline Café"),
                run.layer.state.value.places
                    .map { it.name },
            )
            assertFalse(run.layer.state.value.unreachable)
            assertEquals(emptySet(), health.missing.value)
            assertFalse(run.layer.tryAgain())
        }

    @Test
    fun keptOfflinePlacesShowWhileOverpassFailsAndOverpassReplacesThemWhenOnline() =
        runTest {
            val health = ServiceHealth()
            val clock = MovableClock(Instant.parse("2026-12-16T09:00:00Z"))
            val east = WheelchairCell(547, 3031)
            val view = GeoBox(west = 8.535, south = 47.362, east = 8.552, north = 47.368)
            val offlineList = listOf(placeIn(cell, "Region Enge"), placeIn(east, "Region Seefeld"))
            val run =
                LayerRun(
                    this,
                    health = health,
                    clock = clock,
                    answer = SourceAnswer.Unreachable,
                    offline = KeptWheelchairPlaces { offlineList },
                )
            // First failed cell alone: kept offline places draw, no map notice yet.
            run.layer.onCameraIdle(view, zoom = 16.0, servers = listOf(server), online = true)
            runCurrent()
            assertEquals(
                listOf("Region Enge", "Region Seefeld"),
                run.layer.state.value.places
                    .map { it.name },
            )
            assertFalse(run.layer.state.value.unreachable)
            assertEquals(emptySet(), health.missing.value)

            // Second failed cell (next minute): outage is named while kept offline places stay drawn.
            clock.at += 1.minutes
            run.layer.onCameraIdle(view, zoom = 16.0, servers = listOf(server), online = true)
            runCurrent()
            assertTrue(run.layer.state.value.unreachable)
            assertEquals(setOf(ServicePart.Wheelchair), health.missing.value)

            // Offline mode: outage is cleared and kept places stay drawn.
            run.layer.onCameraIdle(view, zoom = 16.0, servers = listOf(server), online = false)
            runCurrent()
            assertFalse(run.layer.state.value.unreachable)
            assertEquals(emptySet(), health.missing.value)
            assertEquals(
                listOf("Region Enge", "Region Seefeld"),
                run.layer.state.value.places
                    .map { it.name },
            )

            // Back online with Overpass answering Enge and failing once on Seefeld:
            // Live Enge replaces Region Enge, Seefeld keeps offline fallback, no notice after one failed cell.
            run.source.byCell[cell] = SourceAnswer.Answered(listOf(placeIn(cell, "Live Enge")), server)
            run.source.byCell[east] = SourceAnswer.Unreachable
            run.layer.onCameraIdle(view, zoom = 16.0, servers = listOf(server), online = true)
            runCurrent()
            assertEquals(
                listOf("Live Enge", "Region Seefeld"),
                run.layer.state.value.places
                    .map { it.name },
            )
            assertFalse(run.layer.state.value.unreachable)
            assertEquals(emptySet(), health.missing.value)

            // A second failure on Seefeld shows the notice, then Seefeld answering clears it.
            clock.at += 1.minutes
            run.layer.onCameraIdle(view, zoom = 16.0, servers = listOf(server), online = true)
            runCurrent()
            assertTrue(run.layer.state.value.unreachable)

            run.source.byCell[east] = SourceAnswer.Answered(listOf(placeIn(east, "Live Seefeld")), server)
            health.tryAgain()
            runCurrent()
            assertEquals(
                listOf("Live Enge", "Live Seefeld"),
                run.layer.state.value.places
                    .map { it.name },
            )
            assertFalse(run.layer.state.value.unreachable)
        }

    @Test
    fun hidingBeforeOfflineReadFinishesDrawsNothing() =
        runTest {
            val queued = ArrayDeque<Runnable>()
            val heldIo =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        queued += block
                    }
                }
            val run =
                LayerRun(
                    this,
                    offline = KeptWheelchairPlaces { listOf(placeIn(cell, "Late Café")) },
                    io = heldIo,
                )
            run.layer.onCameraIdle(enge, zoom = 16.0, servers = listOf(server), online = false)
            runCurrent()
            assertEquals(1, queued.size)
            run.layer.hide()
            while (queued.isNotEmpty()) queued.removeFirst().run()
            runCurrent()
            assertEquals(WheelchairLayerState(), run.layer.state.value)
        }

    @Test
    fun overpassUsesContinentEndpointOutsideEuropeAndBacksOffOn5xxErrors() =
        runTest {
            val clock = MovableClock(Instant.parse("2026-12-26T04:00:00Z"))
            val fallback = ServerFallback(clock, backOffOnFailure = true)
            val hits = mutableListOf<String>()
            val tokyoCell = gridCellOf(35.68, 139.65)
            val emptyProbe = "probe\t1\t\t\t0\t\t\nend\t2\t\t\t\t\t\n"
            val tokyoOk =
                "node\t99\t${tokyoCell.box.south + 0.002}\t${tokyoCell.box.west + 0.002}\tTokyo Cafe\t\tyes\n" +
                    "probe\t1\t\t\t120\t\t\nend\t2\t\t\t\t\t\n"
            val engine =
                MockEngine { request ->
                    hits += request.url.encodedPath
                    when (request.url.host) {
                        "ovp.dresel.systems" -> {
                            if (request.url.encodedPath == "/api-as/interpreter") {
                                respondError(HttpStatusCode.GatewayTimeout)
                            } else {
                                respond(emptyProbe)
                            }
                        }

                        "overpass-api.de" -> {
                            respond(tokyoOk)
                        }

                        else -> {
                            respondError(HttpStatusCode.BadGateway)
                        }
                    }
                }
            val source = OverpassWheelchair(HttpClient(engine), clock, fallback)
            val servers = ServerDefaults.lists[to.pubky.maps.config.Service.Overpass].map { it.url }

            // First call: selects /api-as/interpreter (not Europe /api/), backs off 504 for 30 s, falls back to overpass-api.de.
            val first = assertIs<SourceAnswer.Answered<List<WheelchairPlace>>>(source.placesIn(servers, tokyoCell.box))
            assertEquals("Tokyo Cafe", first.value.single().name)
            assertEquals(listOf("/api-as/interpreter", "/api/interpreter"), hits)

            // Second call 10 s later skips backed-off /api-as/interpreter and goes straight to overpass-api.de.
            clock.at += 10.seconds
            hits.clear()
            source.placesIn(servers, tokyoCell.box)
            assertEquals(listOf("/api/interpreter"), hits)

            // User-triggered clearErrorCooldowns allows retrying /api-as/interpreter immediately.
            fallback.clearErrorCooldowns()
            hits.clear()
            source.placesIn(servers, tokyoCell.box)
            assertEquals(listOf("/api-as/interpreter", "/api/interpreter"), hits)

            // Unmapped empty answer does not trigger error backoff.
            val unmappedEngine = MockEngine { respond(emptyProbe) }
            val unmappedFallback = ServerFallback(clock, backOffOnFailure = true)
            val oceanCell = gridCellOf(-77.85, 166.67)
            val s = OverpassWheelchair(HttpClient(unmappedEngine), clock, unmappedFallback)
            assertIs<SourceAnswer.Answered<List<WheelchairPlace>>>(s.placesIn(listOf(server), oceanCell.box))
            val hits2 = mutableListOf<String>()
            val s2 =
                OverpassWheelchair(
                    HttpClient(
                        MockEngine { req ->
                            hits2 += req.url.host
                            respond(emptyProbe)
                        },
                    ),
                    clock,
                    unmappedFallback,
                )
            s2.placesIn(listOf(server), oceanCell.box)
            assertEquals(listOf("ovp.dresel.systems"), hits2)
        }

    @Test
    fun zoomingOutResetsFailureStreakAndTryAgainRunsCallbackWhenBusy() =
        runTest {
            val health = ServiceHealth()
            val clock = MovableClock(Instant.parse("2026-12-16T09:00:00Z"))
            val cellA = cell
            val cellB = WheelchairCell(cell.x + 1, cell.y)
            val heldB = CompletableDeferred<SourceAnswer<List<WheelchairPlace>>>()
            var tryAgainCalls = 0
            var askCountA = 0
            val layer =
                WheelchairLayer(
                    source = { _, box ->
                        when (cellsOf(box).first()) {
                            cellA -> {
                                askCountA++
                                if (askCountA == 1) {
                                    SourceAnswer.Unreachable
                                } else {
                                    SourceAnswer.Answered(listOf(placeIn(cellA, "Recovered A")), server)
                                }
                            }

                            else -> {
                                heldB.await()
                            }
                        }
                    },
                    scope = backgroundScope,
                    health = health,
                    clock = clock,
                    onTryAgain = { tryAgainCalls++ },
                )

            // One failure in A leaves no outage notice yet.
            layer.onCameraIdle(cellA.inner(), zoom = 16.0, servers = listOf(server))
            runCurrent()
            assertFalse(layer.state.value.unreachable)
            assertEquals(1, askCountA)

            // Zooming out resets consecutiveFailures, so another isolated failure on B still does not notify.
            layer.onCameraIdle(cellA.inner(), zoom = 13.0, servers = listOf(server))
            runCurrent()
            val eastBox = cellB.inner()
            layer.onCameraIdle(eastBox, zoom = 16.0, servers = listOf(server))
            runCurrent()
            heldB.complete(SourceAnswer.Unreachable)
            runCurrent()
            assertFalse(layer.state.value.unreachable)

            // Back on A (failed earlier, now in 1m backoff); a pan puts B in-flight while user taps Try again.
            val busy = CompletableDeferred<SourceAnswer<List<WheelchairPlace>>>()
            var stage = 0
            val busyLayer =
                WheelchairLayer(
                    source = { _, box ->
                        when (cellsOf(box).first()) {
                            cellA -> {
                                stage++
                                if (stage == 1) {
                                    SourceAnswer.Unreachable
                                } else {
                                    SourceAnswer.Answered(listOf(placeIn(cellA, "Retried A")), server)
                                }
                            }

                            else -> {
                                busy.await()
                            }
                        }
                    },
                    scope = backgroundScope,
                    health = health,
                    clock = clock,
                    onTryAgain = { tryAgainCalls++ },
                )
            val viewBoth = GeoBox(cellA.box.west + 0.002, cellA.box.south + 0.002, cellB.box.east - 0.002, cellA.box.north - 0.002)
            busyLayer.onCameraIdle(cellA.inner(), zoom = 16.0, servers = listOf(server))
            runCurrent()
            // Move to view holding A (in backoff) and B (starts fetching and suspends).
            busyLayer.onCameraIdle(viewBoth, zoom = 16.0, servers = listOf(server))
            runCurrent()
            // User taps Try again while B is still in flight; onTryAgain must still run and A must be retried.
            assertTrue(busyLayer.tryAgain())
            busy.complete(SourceAnswer.Answered(listOf(placeIn(cellB, "Live B")), server))
            runCurrent()
            assertEquals(1, tryAgainCalls)
            assertEquals(
                setOf("Live B", "Retried A"),
                busyLayer.state.value.places
                    .map { it.name }
                    .toSet(),
            )
        }

    @Test
    fun tryAgainWhileServerStillDownKeepsOutageNoticeUp() =
        runTest {
            val health = ServiceHealth()
            val clock = MovableClock(Instant.parse("2026-12-26T04:00:00Z"))
            val cachedCell = WheelchairCell(cell.x + 1, cell.y)
            val failingCell = cell
            var allowSucceed = false
            val layer =
                WheelchairLayer(
                    source = { _, box ->
                        val target = cellsOf(box).first()
                        when {
                            target == cachedCell -> SourceAnswer.Answered(listOf(placeIn(cachedCell, "Cached East")), server)
                            allowSucceed -> SourceAnswer.Answered(listOf(placeIn(failingCell, "Recovered West")), server)
                            else -> SourceAnswer.Unreachable
                        }
                    },
                    scope = backgroundScope,
                    health = health,
                    clock = clock,
                )

            // Two failures on failingCell trigger the outage notice (minFailuresForNotice = 2).
            layer.onCameraIdle(failingCell.inner(), zoom = 16.0, servers = listOf(server))
            runCurrent()
            assertFalse(layer.state.value.unreachable)

            clock.at += 1.minutes
            layer.onCameraIdle(failingCell.inner(), zoom = 16.0, servers = listOf(server))
            runCurrent()
            assertTrue(layer.state.value.unreachable)
            assertTrue(ServicePart.Wheelchair in health.missing.value)

            // Pan over cachedCell (resets consecutiveFailures = 0), then back to failingCell.
            layer.onCameraIdle(cachedCell.inner(), zoom = 16.0, servers = listOf(server))
            runCurrent()
            assertFalse(layer.state.value.unreachable)

            layer.onCameraIdle(failingCell.inner(), zoom = 16.0, servers = listOf(server))
            runCurrent()
            assertTrue(layer.state.value.unreachable)
            assertTrue(ServicePart.Wheelchair in health.missing.value)

            // Tapping Try again while the server still fails must keep the outage notice up.
            health.tryAgain()
            runCurrent()
            assertTrue(layer.state.value.unreachable)
            assertTrue(ServicePart.Wheelchair in health.missing.value)

            // Once the server answers, Try again clears the notice.
            allowSucceed = true
            health.tryAgain()
            runCurrent()
            assertFalse(layer.state.value.unreachable)
            assertFalse(ServicePart.Wheelchair in health.missing.value)
            assertEquals(
                listOf("Recovered West"),
                layer.state.value.places
                    .map { it.name },
            )
        }

    @Test
    fun offlinePanDuringDiskReadLoadsNewlyPannedCell() =
        runTest {
            val cellA = cell
            val cellB = WheelchairCell(cell.x + 1, cell.y)
            val queued = ArrayDeque<Runnable>()
            val heldIo =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        queued += block
                    }
                }
            val readCells = mutableListOf<GridCell>()
            val diskCache =
                object : OverpassCellCache<WheelchairPlace> {
                    override fun read(cell: GridCell): CachedCell<WheelchairPlace>? {
                        readCells += cell
                        return when (cell) {
                            cellA -> CachedCell(listOf(placeIn(cellA, "Disk A")), Instant.parse("2026-12-26T03:00:00Z"))
                            cellB -> CachedCell(listOf(placeIn(cellB, "Disk B")), Instant.parse("2026-12-26T03:00:00Z"))
                            else -> null
                        }
                    }

                    override fun write(
                        cell: GridCell,
                        places: List<WheelchairPlace>,
                        fetchedAt: Instant,
                        cutoff: Instant,
                    ) {}
                }
            val layer =
                WheelchairLayer(
                    source = { _, _ -> SourceAnswer.Unreachable },
                    scope = backgroundScope,
                    clock = MovableClock(Instant.parse("2026-12-26T04:00:00Z")),
                    diskCache = diskCache,
                    io = heldIo,
                )

            // Start an offline disk read on cellA; pan to cellB while cellA's disk read is queued on IO.
            layer.onCameraIdle(cellA.inner(), zoom = 16.0, servers = listOf(server), online = false)
            runCurrent()
            assertEquals(1, queued.size)

            layer.onCameraIdle(cellB.inner(), zoom = 16.0, servers = listOf(server), online = false)
            runCurrent()

            while (queued.isNotEmpty()) {
                queued.removeFirst().run()
                runCurrent()
            }
            assertEquals(listOf(cellA, cellB), readCells)
            assertEquals(
                listOf("Disk B"),
                layer.state.value.places
                    .map { it.name },
            )
        }

    /** A view inside the cell (546, 3031), as a phone at zoom 16 over Enge. */
    private val enge = GeoBox(west = 8.535, south = 47.362, east = 8.539, north = 47.368)

    private fun WheelchairCell.inner(): GeoBox = GeoBox(box.west + 0.001, box.south + 0.001, box.east - 0.001, box.north - 0.001)

    private fun placeIn(
        cell: WheelchairCell,
        name: String,
    ): WheelchairPlace {
        val box = cell.box
        val id = (cell.x * 10_000L + cell.y)
        return WheelchairPlace(OsmId(OsmType.Node, id), (box.south + box.north) / 2, (box.west + box.east) / 2, name, Wheelchair.Yes)
    }

    private inner class LayerRun(
        scope: TestScope,
        hold: Boolean = false,
        health: ServiceHealth? = null,
        clock: Clock = MovableClock(Instant.parse("2026-12-16T09:00:00Z")),
        answer: SourceAnswer<List<WheelchairPlace>> = SourceAnswer.Answered(emptyList(), server),
        maxCells: Int = WheelchairLayer.MAX_CELLS,
        perCell: Boolean = false,
        offline: KeptWheelchairPlaces? = null,
        io: CoroutineDispatcher = Dispatchers.Unconfined,
    ) {
        val source = FakeSource(answer, hold, perCell)
        val layer =
            WheelchairLayer(
                source,
                scope.backgroundScope,
                health = health,
                clock = clock,
                maxCells = maxCells,
                offline = offline,
                io = io,
            )
    }

    private inner class FakeSource(
        var answer: SourceAnswer<List<WheelchairPlace>>,
        private val hold: Boolean,
        private val perCell: Boolean,
    ) : WheelchairSource {
        val asked = mutableListOf<GeoBox>()
        val byCell = HashMap<WheelchairCell, SourceAnswer<List<WheelchairPlace>>>()
        private var waiting: CompletableDeferred<WheelchairPlace>? = null

        /** Answers the request held with [place]. */
        fun release(place: WheelchairPlace) {
            assertNotNull(waiting).complete(place)
        }

        override suspend fun placesIn(
            servers: List<String>,
            box: GeoBox,
        ): SourceAnswer<List<WheelchairPlace>> {
            asked += box
            val c = cellsOf(box).first()
            byCell[c]?.let { return it }
            if (hold) {
                val held = CompletableDeferred<WheelchairPlace>()
                waiting = held
                return SourceAnswer.Answered(listOf(held.await()), server)
            }
            if (perCell) {
                return SourceAnswer.Answered(listOf(placeIn(c, "${c.x}")), server)
            }
            return answer
        }
    }

    private class MovableClock(
        var at: Instant,
    ) : Clock {
        override fun now(): Instant = at
    }

    @Test
    fun corruptCoordinatesInToPlaceRefAndOfflineCellGroupingDoNotCrashOrPoisonCellZero() =
        runTest {
            assertNull(WheelchairPlace(OsmId(OsmType.Node, 1), 95.0, 8.5, "Bad", Wheelchair.Yes).toPlaceRef().point)
            assertNull(ForagingForest(OsmId(OsmType.Way, 1), Double.NaN, 8.5, "Bad", ForestType.Mixed).toPlaceRef().point)

            val badOffline = WheelchairPlace(OsmId(OsmType.Node, 1), Double.NaN, 8.5, "NaN Place", Wheelchair.Yes)
            val nullIsland = GridCell(0, 0)
            val run =
                LayerRun(
                    this,
                    offline = KeptWheelchairPlaces { listOf(badOffline) },
                )
            run.layer.onCameraIdle(nullIsland.box, zoom = 16.0, servers = listOf(server), online = false)
            runCurrent()
            assertEquals(emptyList(), run.layer.state.value.places)
        }
}
