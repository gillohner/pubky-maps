package to.pubky.maps.place

import androidx.compose.runtime.saveable.SaverScope
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath
import okio.SYSTEM
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.Service
import to.pubky.maps.map.ForagingForecastSaver
import to.pubky.maps.map.foragingAttributionHost
import to.pubky.maps.map.foragingBadgeFeatures
import to.pubky.maps.map.foragingCellTitle
import to.pubky.maps.map.foragingForecastOfPin
import to.pubky.maps.map.foragingHeatFeatures
import to.pubky.maps.map.mapCreditsOf
import to.pubky.maps.schedulerClock
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/**
 * The Foraging layer: 0.1° grid cells, Open-Meteo 14-day rain and temperature client, seasonal
 * fruiting score calculation, and layer caching/outages. `fixtures/place/open-meteo-zurich.json`
 * is a recorded Open-Meteo answer for Zürich (47.35, 8.55).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ForagingForecastTest {
    private val zurichFixture = FileSystem.SYSTEM.read("src/commonTest/fixtures/place/open-meteo-zurich.json".toPath()) { readUtf8() }
    private val zurichCell = ForagingCell(473, 85)

    @Test
    fun gridCellsCoverViewNearestCentreFirstAndCapCount() {
        val view = GeoBox(west = 8.42, south = 47.22, east = 8.68, north = 47.48)
        val cells = foragingCellsOf(view, maxCells = 4)
        assertEquals(4, cells.size)
        // Centre is (47.35, 8.55) -> cell (473, 85) first.
        assertEquals(zurichCell, cells.first())
        assertEquals(47.35, zurichCell.centerLat, 1e-6)
        assertEquals(8.55, zurichCell.centerLon, 1e-6)
        // Negative coordinates (Southern/Western Hemisphere) stay bounded too.
        val huge = GeoBox(west = -180.0, south = -90.0, east = 180.0, north = 90.0)
        assertEquals(ForagingLayer.MAX_VIEW_CELLS, foragingCellsOf(huge).size)
    }

    @Test
    fun phoneAndTabletViewsAtMinZoomGetEveryTouchedCell() {
        // At MIN_ZOOM (10.0) with 512 dp tiles, a 412x915 dp phone at 47° N spans ~0.283° x 0.428°,
        // and a 1280x800 dp tablet spans ~0.879° x 0.375° (at the equator, up to ~0.879° x 0.549°).
        fun viewAround(
            lat: Double,
            lon: Double,
            widthDp: Double,
            heightDp: Double,
            zoom: Double,
        ): GeoBox {
            val degPerDpLon = 360.0 / (512.0 * 2.0.pow(zoom))
            val degPerDpLat = degPerDpLon * cos(lat * PI / 180.0)
            val halfLon = widthDp * degPerDpLon / 2.0
            val halfLat = heightDp * degPerDpLat / 2.0
            return GeoBox(lon - halfLon, lat - halfLat, lon + halfLon, lat + halfLat)
        }

        fun touchedCount(view: GeoBox): Int {
            val west = floor(view.west / ForagingCell.STEP).toInt()
            val east = (ceil(view.east / ForagingCell.STEP).toInt() - 1).coerceAtLeast(west)
            val south = floor(view.south / ForagingCell.STEP).toInt()
            val north = (ceil(view.north / ForagingCell.STEP).toInt() - 1).coerceAtLeast(south)
            return (east - west + 1) * (north - south + 1)
        }

        val zurichPhone = viewAround(47.37, 8.54, 412.0, 915.0, ForagingLayer.MIN_ZOOM)
        val zurichTablet = viewAround(47.37, 8.54, 1280.0, 800.0, ForagingLayer.MIN_ZOOM)
        val equatorTablet = viewAround(0.0, 0.0, 1280.0, 800.0, ForagingLayer.MIN_ZOOM)

        for (view in listOf(zurichPhone, zurichTablet, equatorTablet)) {
            val expected = touchedCount(view)
            assertTrue(expected <= ForagingLayer.MAX_VIEW_CELLS, "touched=$expected cap=${ForagingLayer.MAX_VIEW_CELLS}")
            assertEquals(expected, foragingCellsOf(view).size)
        }
        assertTrue(ForagingLayer.MAX_CELLS >= ForagingLayer.MAX_VIEW_CELLS * 2)
    }

    @Test
    fun defaultCacheHoldsTwoFullTabletViewsWithoutEvictingEarlierView() =
        runTest {
            val clock = schedulerClock()
            val source = FakeWeatherSource()
            val weather = parseOpenMeteoResponse(zurichFixture, listOf(zurichCell)).getValue(zurichCell)
            source.handler = { cells -> SourceAnswer.Answered(cells.associateWith { weather }, "https://om.example") }
            val layer = ForagingLayer(source, this, clock = clock)

            val zurichTablet = GeoBox(west = 8.10, south = 47.18, east = 8.98, north = 47.56)
            val bernTablet = GeoBox(west = 7.00, south = 46.76, east = 7.88, north = 47.14)

            layer.onCameraIdle(zurichTablet, zoom = ForagingLayer.MIN_ZOOM, servers = listOf("https://om.example"))
            runCurrent()
            val zurichCount = layer.state.value.cells.size
            assertEquals(foragingCellsOf(zurichTablet).size, zurichCount)

            layer.onCameraIdle(bernTablet, zoom = ForagingLayer.MIN_ZOOM, servers = listOf("https://om.example"))
            runCurrent()
            assertEquals(foragingCellsOf(bernTablet).size, layer.state.value.cells.size)

            source.asked.clear()
            layer.onCameraIdle(zurichTablet, zoom = ForagingLayer.MIN_ZOOM, servers = listOf("https://om.example"))
            runCurrent()
            assertTrue(source.asked.isEmpty(), "Expected cached Zurich tablet view not to be evicted")
            assertEquals(zurichCount, layer.state.value.cells.size)
        }

    @Test
    fun attributionHostUsesStrictHostParsing() {
        assertEquals("open-meteo.com", foragingAttributionHost("https://open-meteo.com/en/terms"))
        assertEquals("api.example", foragingAttributionHost("https://api.example:8443/v1"))
        assertEquals("https://user:pass@api.example/v1", foragingAttributionHost("https://user:pass@api.example/v1"))
        assertEquals("not a url", foragingAttributionHost("not a url"))
    }

    @Test
    fun urlFormatsTwoDecimalsAndAsksFourteenPastDays() {
        val cells = listOf(ForagingCell(473, 85), ForagingCell(-338, 1512))
        assertEquals(
            "https://api.open-meteo.com/v1/forecast?latitude=47.35,-33.75&longitude=8.55,151.25" +
                "&past_days=14&forecast_days=1&daily=temperature_2m_mean,temperature_2m_min,precipitation_sum&timezone=UTC",
            openMeteoForecastUrl("https://api.open-meteo.com/", cells),
        )
    }

    @Test
    fun recordedOpenMeteoResponseParsesAndScoresBySeason() {
        val parsed = parseOpenMeteoResponse(zurichFixture, listOf(zurichCell))
        val weather = parsed.getValue(zurichCell)
        assertEquals(15, weather.rainMm.size)
        assertEquals(15, weather.tempMeanC.size)
        assertEquals(15, weather.tempMinC.size)

        // In December in Zürich, Oyster mushroom is in season and mild wet conditions score Fair/Good.
        val dec = computeForagingForecast(zurichCell, weather, month = 12)
        assertTrue(dec.score in 40..95, "score=${dec.score}")
        assertEquals(listOf(ForagingSpecies.Oyster), dec.inSeason.map { it.species })
        assertEquals("47.35° N, 8.55° E", foragingCellTitle(dec))
    }

    @Test
    fun fruitingScoreRespondsToRainTemperatureFrostAndHemisphere() {
        val moistWarm =
            ForagingWeather(
                rainMm = List(14) { if (it in 4..12) 5.0 else 1.0 },
                tempMeanC = List(14) { 14.0 },
                tempMinC = List(14) { 8.0 },
            )
        val dry = moistWarm.copy(rainMm = List(14) { 0.0 })
        val frozen = moistWarm.copy(tempMeanC = List(14) { 6.0 }, tempMinC = List(14) { -4.0 })

        val autumnPeak = computeForagingForecast(zurichCell, moistWarm, month = 9)
        assertEquals(ForagingRating.Peak, autumnPeak.rating)
        assertTrue(autumnPeak.score >= 85)
        assertTrue(ForagingSpecies.Chanterelle in autumnPeak.inSeason.map { it.species })
        assertTrue(ForagingSpecies.Porcini in autumnPeak.inSeason.map { it.species })

        val autumnDry = computeForagingForecast(zurichCell, dry, month = 9)
        assertEquals(ForagingRating.Low, autumnDry.rating)
        assertTrue(autumnDry.score < 25)

        val autumnFrozen = computeForagingForecast(zurichCell, frozen, month = 9)
        assertTrue(autumnFrozen.score < autumnPeak.score / 2)

        // Spring includes Morels.
        val spring = computeForagingForecast(zurichCell, moistWarm, month = 4)
        assertEquals(listOf(ForagingSpecies.Morel), spring.inSeason.map { it.species })

        // Southern Hemisphere shifts September -> March (Oyster/Morel, not Northern autumn Chanterelle/Porcini).
        val sydney = ForagingCell(-338, 1512)
        val southernSept = computeForagingForecast(sydney, moistWarm, month = 9)
        assertEquals(
            setOf(ForagingSpecies.Morel, ForagingSpecies.Oyster),
            southernSept.inSeason.map { it.species }.toSet(),
        )
    }

    @Test
    fun foragingSeasonFollowsHemisphereMonths() {
        // Northern Hemisphere (Lucerne): March–November is in season; December–February is winter.
        for (month in 3..11) assertTrue(isForagingSeason(47.05, month), "north month $month")
        for (month in listOf(12, 1, 2)) assertFalse(isForagingSeason(47.05, month), "north month $month")

        // Southern Hemisphere (Sydney): shifted by 6 months (June–August winter, December summer).
        assertTrue(isForagingSeason(-33.86, 12))
        assertFalse(isForagingSeason(-33.86, 7))
        assertFalse(isForagingSeason(-33.86, 8))
        assertTrue(isForagingSeason(-33.86, 9))
    }

    @Test
    fun parseRejectsErrorsCaptivePortalsAndMismatchedCounts() {
        val multiJson = "[${zurichFixture.trim()}, ${zurichFixture.trim()}]"
        val twoCells = listOf(zurichCell, ForagingCell(474, 85))
        assertEquals(2, parseOpenMeteoResponse(multiJson, twoCells).size)

        assertFailsWith<IllegalArgumentException> {
            parseOpenMeteoResponse(zurichFixture, twoCells)
        }
        assertFailsWith<IllegalArgumentException> {
            parseOpenMeteoResponse("""{"error":true,"reason":"bad"}""", listOf(zurichCell))
        }
        assertFailsWith<Exception> {
            parseOpenMeteoResponse("<html>Sign in</html>", listOf(zurichCell))
        }
    }

    @Test
    fun httpOpenMeteoFallsBackOn429ErrorAndCaptivePortal() =
        runTest {
            val asked = mutableListOf<String>()
            val engine =
                MockEngine { request ->
                    asked += request.url.host
                    when (request.url.host) {
                        "busy.example" -> respondError(HttpStatusCode.TooManyRequests, headers = headersOf(HttpHeaders.RetryAfter, "60"))
                        "portal.example" -> respond("<html>Login</html>", HttpStatusCode.OK)
                        else -> respond(zurichFixture, HttpStatusCode.OK)
                    }
                }
            val servers = listOf("https://busy.example", "https://portal.example", "https://ok.example")
            val got =
                assertIs<SourceAnswer.Answered<Map<ForagingCell, ForagingWeather>>>(
                    HttpOpenMeteo(HttpClient(engine)).weatherIn(servers, listOf(zurichCell)),
                )
            assertEquals("https://ok.example", got.server)
            assertEquals(listOf("busy.example", "portal.example", "ok.example"), asked)
            assertEquals(1, got.value.size)
        }

    @Test
    fun layerBatchesCellsCachesAndReportsOutages() =
        runTest {
            val clock = schedulerClock()
            val health = ServiceHealth()
            val source = FakeWeatherSource()
            val layer = ForagingLayer(source, this, health = health, clock = clock, maxCells = 2)
            val view = GeoBox(west = 8.51, south = 47.31, east = 8.59, north = 47.39)

            // Zoomed out (< 10.0) asks nothing.
            layer.onCameraIdle(view, zoom = 9.5, servers = listOf("https://om.example"))
            runCurrent()
            assertTrue(source.asked.isEmpty())
            assertTrue(layer.state.value.zoomedOut)

            // Offline asks nothing and clears any outage.
            layer.onCameraIdle(view, zoom = 11.0, servers = listOf("https://om.example"), online = false)
            runCurrent()
            assertTrue(source.asked.isEmpty())
            assertTrue(health.missing.value.isEmpty())

            // Online asks uncached cells once, draws heat + badge features and credits Open-Meteo.
            val weather = parseOpenMeteoResponse(zurichFixture, listOf(zurichCell)).getValue(zurichCell)
            source.handler = { cells -> SourceAnswer.Answered(cells.associateWith { weather }, "https://om.example") }
            layer.onCameraIdle(view, zoom = 11.0, servers = listOf("https://om.example"), online = true)
            runCurrent()
            assertEquals(listOf(listOf(zurichCell)), source.asked)
            assertEquals(1, layer.state.value.cells.size)
            assertFalse(layer.state.value.unreachable)

            val heat = foragingHeatFeatures(layer.state.value.cells)
            val badges = foragingBadgeFeatures(layer.state.value.cells)
            assertEquals(1, heat.features.size)
            assertEquals(
                layer.state.value.cells
                    .single(),
                foragingForecastOfPin(listOf(badges.features.single().properties), layer.state.value.cells),
            )
            assertNull(foragingForecastOfPin(listOf(null), layer.state.value.cells))

            val plain = ServerDefaults.lists.mapAttribution()
            assertEquals(
                plain + ServerDefaults.lists[Service.OpenMeteo].first().attribution,
                mapCreditsOf(plain, ServerDefaults.lists[Service.OpenMeteo].flatMap { it.attribution }),
            )

            // Panning back within 6 h uses cache.
            source.asked.clear()
            layer.onCameraIdle(view, zoom = 11.0, servers = listOf("https://om.example"), online = true)
            runCurrent()
            assertTrue(source.asked.isEmpty())

            // After 6 h cache expires and refreshes.
            advanceTimeBy(6.hours)
            layer.onCameraIdle(view, zoom = 11.0, servers = listOf("https://om.example"), online = true)
            runCurrent()
            assertEquals(1, source.asked.size)

            // Failure in a new cell reports ServicePart.Foraging, backs off, and Try again recovers.
            val east = ForagingCell(473, 86)
            val eastView = GeoBox(west = 8.61, south = 47.31, east = 8.69, north = 47.39)
            source.handler = { SourceAnswer.Unreachable }
            layer.onCameraIdle(eastView, zoom = 11.0, servers = listOf("https://om.example"), online = true)
            runCurrent()
            assertEquals(setOf(ServicePart.Foraging), health.missing.value)
            assertTrue(layer.state.value.unreachable)

            // Before retryAfter, idle asks nothing again.
            source.asked.clear()
            advanceTimeBy(1.minutes)
            layer.onCameraIdle(eastView, zoom = 11.0, servers = listOf("https://om.example"), online = true)
            runCurrent()
            assertTrue(source.asked.isEmpty())

            // Changing the Open-Meteo server list clears failed backoff and retries immediately.
            source.handler = { cells -> SourceAnswer.Answered(cells.associateWith { weather }, "https://om2.example") }
            layer.onCameraIdle(eastView, zoom = 11.0, servers = listOf("https://om2.example"), online = true)
            runCurrent()
            assertEquals(listOf(listOf(east)), source.asked)
            assertTrue(health.missing.value.isEmpty())
            assertFalse(layer.state.value.unreachable)

            // Try again asks immediately after a failure and clears the outage.
            val south = ForagingCell(472, 85)
            val southView = GeoBox(west = 8.51, south = 47.21, east = 8.59, north = 47.29)
            source.asked.clear()
            source.handler = { SourceAnswer.Unreachable }
            layer.onCameraIdle(southView, zoom = 11.0, servers = listOf("https://om2.example"), online = true)
            runCurrent()
            assertEquals(setOf(ServicePart.Foraging), health.missing.value)
            source.asked.clear()
            source.handler = { cells -> SourceAnswer.Answered(cells.associateWith { weather }, "https://om2.example") }
            health.tryAgain()
            runCurrent()
            assertEquals(listOf(listOf(south)), source.asked)
            assertTrue(health.missing.value.isEmpty())
            assertFalse(layer.state.value.unreachable)

            // Hide clears state and failure backoff, and stops reporting outages.
            val west = ForagingCell(473, 84)
            val westView = GeoBox(west = 8.41, south = 47.31, east = 8.49, north = 47.39)
            source.handler = { SourceAnswer.Unreachable }
            layer.onCameraIdle(westView, zoom = 11.0, servers = listOf("https://om2.example"), online = true)
            runCurrent()
            assertEquals(setOf(ServicePart.Foraging), health.missing.value)
            layer.hide()
            assertEquals(ForagingLayerState(), layer.state.value)
            assertTrue(health.missing.value.isEmpty())

            // Turning back on after hide retries immediately without waiting for retryAfter.
            source.asked.clear()
            source.handler = { cells -> SourceAnswer.Answered(cells.associateWith { weather }, "https://om2.example") }
            layer.onCameraIdle(westView, zoom = 11.0, servers = listOf("https://om2.example"), online = true)
            runCurrent()
            assertEquals(listOf(listOf(west)), source.asked)
            assertEquals(1, layer.state.value.cells.size)
        }

    @Test
    fun saverRoundTripsForecastAndNull() {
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
        val scope = SaverScope { true }
        val saved = with(ForagingForecastSaver) { scope.save(forecast) }!! as List<*>
        assertEquals(forecast, ForagingForecastSaver.restore(saved))
        assertNull(with(ForagingForecastSaver) { scope.save(null) })

        // Truncated, wrong-typed, out-of-range cell/score, negative/non-finite weather, invalid enum, and overflowing count return null.
        assertNull(ForagingForecastSaver.restore(saved.take(5)))
        assertNull(ForagingForecastSaver.restore(saved.toMutableList().also { it[0] = 950 }))
        assertNull(ForagingForecastSaver.restore(saved.toMutableList().also { it[1] = -1801 }))
        assertNull(ForagingForecastSaver.restore(saved.toMutableList().also { it[2] = 101 }))
        assertNull(ForagingForecastSaver.restore(saved.toMutableList().also { it[3] = 99 }))
        assertNull(ForagingForecastSaver.restore(saved.toMutableList().also { it[4] = Double.NaN }))
        assertNull(ForagingForecastSaver.restore(saved.toMutableList().also { it[5] = -1.0 }))
        assertNull(ForagingForecastSaver.restore(saved.toMutableList().also { it[9] = Int.MAX_VALUE }))
        assertNull(ForagingForecastSaver.restore(saved.toMutableList().also { it[9] = -1 }))
        assertNull(ForagingForecastSaver.restore(saved.toMutableList().also { it[10] = 999 }))
        assertNull(ForagingForecastSaver.restore(saved.toMutableList().also { it[11] = -5 }))
    }

    private class FakeWeatherSource : ForagingWeatherSource {
        val asked = mutableListOf<List<ForagingCell>>()
        var handler: (List<ForagingCell>) -> SourceAnswer<Map<ForagingCell, ForagingWeather>> = {
            SourceAnswer.Answered(emptyMap(), "https://om.example")
        }

        override suspend fun weatherIn(
            servers: List<String>,
            cells: List<ForagingCell>,
        ): SourceAnswer<Map<ForagingCell, ForagingWeather>> {
            asked += cells
            return handler(cells)
        }
    }
}
