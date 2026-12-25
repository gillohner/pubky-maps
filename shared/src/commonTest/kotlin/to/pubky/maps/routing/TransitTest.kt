package to.pubky.maps.routing

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.plugins.UserAgent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import okio.FileSystem
import okio.Path.Companion.toPath
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.ui.MapColors
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class TransitTest {
    private fun fixture(name: String) = FileSystem.SYSTEM.read("src/commonTest/fixtures/transport/$name".toPath()) { readUtf8() }

    private val luzernZurich = fixture("motis-plan-luzern-zurich.json")
    private val berlin = fixture("motis-plan-berlin.json")
    private val nyc = fixture("motis-plan-nyc.json")
    private val tokyo = fixture("motis-plan-tokyo.json")
    private val chConnections = fixture("opendata-connections-luzern-zurich.json")
    private val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")

    @Test
    fun parsesTransitousPlanAcrossCitiesAndScripts() {
        val ch = parseMotisPlan(luzernZurich, "https://api.transitous.org")
        assertEquals(2, ch.itineraries.size)
        assertNotNull(ch.previousCursor)
        assertNotNull(ch.nextCursor)
        val first = ch.itineraries[0]
        assertEquals(0, first.transfers)
        val ir70 = first.firstTransitLeg!!
        assertEquals("IR70", ir70.badgeLabel)
        assertEquals("3", ir70.from.shownTrack)
        assertEquals(1, ir70.from.computedDelayMinutes)
        assertTrue(ir70.points.size > 10)
        assertEquals("Europe/Zurich", ir70.from.timeZoneId)

        val de = parseMotisPlan(berlin, "https://api.transitous.org")
        assertTrue(de.itineraries.isNotEmpty())
        assertEquals("Europe/Berlin", de.itineraries[0].timeZoneId)

        val us = parseMotisPlan(nyc, "https://api.transitous.org")
        assertTrue(us.itineraries.isNotEmpty())
        val nycFirst = us.itineraries[0].firstTransitLeg!!
        assertEquals(TransitLegMode.Subway, nycFirst.mode)
        assertEquals("S", nycFirst.badgeLabel)
        assertEquals("7c858c", nycFirst.routeColorHex)
        assertNull(nycFirst.from.shownTrack)
        assertEquals("America/New_York", nycFirst.from.timeZoneId)

        val jp = parseMotisPlan(tokyo, "https://api.transitous.org")
        assertTrue(jp.itineraries.isNotEmpty())
        assertEquals("Asia/Tokyo", jp.itineraries[0].timeZoneId)
    }

    @Test
    fun enrichesSwissTripsWithOccupancyFromOpendataCh() {
        val motis = parseMotisPlan(luzernZurich, "https://api.transitous.org")
        val swiss = parseSwissConnections(chConnections)
        val enriched = enrichWithSwissConnections(motis, swiss)

        assertTrue(enriched.enrichedBySwiss)
        val occ = enriched.itineraries[0].occupancy
        assertNotNull(occ)
        assertEquals(1, occ.firstClass)
        assertEquals(1, occ.secondClass)
        assertEquals("1st Low · 2nd Low", occupancyText(occ))
    }

    @Test
    fun badgeColorsPickHighContrastForegroundForYellowAndDarkBlue() {
        val dummyStop = TransitStopPoint("Stop", GeoPoint(40.7, -74.0))
        val yellowLeg =
            TransitLeg(
                mode = TransitLegMode.Subway,
                routeShortName = "R",
                routeLongName = null,
                routeColorHex = "f6bc26",
                routeTextColorHex = null,
                headsign = "Queens",
                agencyName = "MTA",
                from = dummyStop,
                to = dummyStop,
                durationSeconds = 600,
                distanceMeters = null,
                points = emptyList(),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val (yellowBg, yellowFg) = transitBadgeColors(yellowLeg)
        assertEquals(MapColors.TransitBadgeDarkText, yellowFg)
        assertTrue(contrastRatio(yellowBg, yellowFg) >= 4.5)

        val blueLeg = yellowLeg.copy(routeColorHex = "1f6fb2")
        val (blueBg, blueFg) = transitBadgeColors(blueLeg)
        assertEquals(MapColors.TransitBadgeLightText, blueFg)
        assertTrue(contrastRatio(blueBg, blueFg) >= 4.5)
    }

    @Test
    fun internalNumericRouteCodesFallBackToModeLabel() {
        val dummyStop = TransitStopPoint("Stop", GeoPoint(47.0, 8.3))
        val internal =
            TransitLeg(
                mode = TransitLegMode.Bus,
                routeShortName = "12345",
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from = dummyStop,
                to = dummyStop,
                durationSeconds = 300,
                distanceMeters = null,
                points = emptyList(),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        assertEquals("Bus", internal.badgeLabel)
        assertEquals("333", internal.copy(routeShortName = "333").badgeLabel)
        assertEquals("8605-10", internal.copy(routeShortName = "8605-10").badgeLabel)
    }

    @Test
    fun formatsTimesInStopTimezoneWithWeekdayOnDifferentDay() {
        val tokyoZone = resolveTransitZone("Asia/Tokyo")
        val ref = Instant.parse("2026-12-25T10:00:00Z") // 19:00 JST
        val sameDay = Instant.parse("2026-12-25T14:30:00Z") // 23:30 JST
        val nextDay = Instant.parse("2026-12-25T16:15:00Z") // 01:15 JST on Dec 26 (Sat)
        assertEquals("23:30", formatTransitClock(sameDay, tokyoZone, ref))
        assertEquals("Sat 01:15", formatTransitClock(nextDay, tokyoZone, ref))
        assertEquals(TimeZone.of("Asia/Tokyo"), tokyoZone)
    }

    @Test
    fun mergesEarlierAndLaterPagesWithoutDuplicates() {
        val base = parseMotisPlan(luzernZurich, "https://api.transitous.org")
        val firstOnly = base.copy(itineraries = listOf(base.itineraries[0]), previousCursor = "PREV_1", nextCursor = "NEXT_1")
        val secondOnly =
            base.copy(
                itineraries = listOf(base.itineraries[0], base.itineraries[1]),
                previousCursor = "PREV_2",
                nextCursor = "NEXT_2",
            )

        val withLater = mergeTransitPlans(firstOnly, secondOnly, earlier = false)
        assertEquals(2, withLater.itineraries.size)
        assertEquals("PREV_1", withLater.previousCursor)
        assertEquals("NEXT_2", withLater.nextCursor)

        val prepended =
            mergeTransitPlans(
                base.copy(itineraries = listOf(base.itineraries[1]), previousCursor = "PREV_1", nextCursor = "NEXT_1"),
                base.copy(itineraries = listOf(base.itineraries[0]), previousCursor = "PREV_0", nextCursor = "NEXT_0"),
                earlier = true,
            )
        assertEquals(listOf(base.itineraries[0].id, base.itineraries[1].id), prepended.itineraries.map { it.id })
        assertEquals("PREV_0", prepended.previousCursor)
        assertEquals("NEXT_1", prepended.nextCursor)
    }

    @Test
    fun httpClientAsksOnceCachesInMemoryFallsBackAndQueriesSwissOnlyInSwissBox() =
        runTest {
            var motisHits = 0
            var swissHits = 0
            var seenUserAgent: String? = null
            var seenCursor: String? = null
            var seenArriveBy: String? = null
            val engine =
                MockEngine { request ->
                    seenUserAgent = request.headers[HttpHeaders.UserAgent]
                    when (request.url.host) {
                        "fail.test" -> {
                            respondError(HttpStatusCode.ServiceUnavailable)
                        }

                        "motis.test" -> {
                            motisHits++
                            seenCursor = request.url.parameters["pageCursor"]
                            seenArriveBy = request.url.parameters["arriveBy"]
                            respond(luzernZurich, HttpStatusCode.OK, jsonHeaders)
                        }

                        "swiss.test" -> {
                            swissHits++
                            respond(chConnections, HttpStatusCode.OK, jsonHeaders)
                        }

                        else -> {
                            respondError(HttpStatusCode.NotFound)
                        }
                    }
                }
            var now = Instant.parse("2026-12-25T20:00:00Z")
            val clock =
                object : Clock {
                    override fun now(): Instant = now
                }
            val client =
                HttpClient(engine) {
                    expectSuccess = false
                    install(UserAgent) { agent = transitUserAgent("0.2.0") }
                }
            val routing =
                HttpTransitRouting(
                    client = client,
                    servers = { listOf("https://fail.test", "https://motis.test") },
                    swissServers = { listOf("https://swiss.test") },
                    clock = clock,
                    cacheTtl = 120.seconds,
                )

            val luzern = GeoPoint(47.0502, 8.3093)
            val zurich = GeoPoint(47.3769, 8.5417)

            // 1. Swiss trip: falls back from fail.test to motis.test, enriches via swiss.test
            val first = assertIs<TransitPlanAnswer.Found>(routing.plan(luzern, zurich, TransitTimeChoice(), null))
            assertEquals("PubkyMaps/0.2.0 (+https://github.com/gillohner/pubky-maps)", seenUserAgent)
            assertEquals(1, motisHits)
            assertEquals(1, swissHits)
            assertTrue(first.plan.enrichedBySwiss)

            // 2. Same "Now" trip across a minute boundary still hits 2-min memory cache -> 0 new requests
            now += 65.seconds
            val cached = assertIs<TransitPlanAnswer.Found>(routing.plan(luzern, zurich, TransitTimeChoice(), null))
            assertEquals(1, motisHits)
            assertEquals(1, swissHits)
            assertEquals(first.plan.itineraries.size, cached.plan.itineraries.size)

            // 3. Outside Swiss box (NYC): 0 requests to swiss.test, arriveBy & cursor sent
            val nycFrom = GeoPoint(40.7580, -73.9855)
            val nycTo = GeoPoint(40.7128, -74.0060)
            routing.plan(
                nycFrom,
                nycTo,
                TransitTimeChoice(TransitTimeMode.ArriveBy, Instant.parse("2026-12-26T09:00:00Z")),
                "LATER|123",
            )
            assertEquals(2, motisHits)
            assertEquals(1, swissHits)
            assertEquals("true", seenArriveBy)
            assertEquals("LATER|123", seenCursor)

            // 4. After TTL expires, fresh request goes out
            now += 60.seconds
            routing.plan(luzern, zurich, TransitTimeChoice(), null)
            assertEquals(3, motisHits)
        }

    @Test
    fun httpClientReturnsNoTripsOnEmptyItinerariesAndUnreachableOnAllFail() =
        runTest {
            var hits = 0
            var failAll = false
            val engine =
                MockEngine {
                    hits++
                    if (failAll) {
                        respondError(HttpStatusCode.BadGateway)
                    } else {
                        respond("""{"itineraries":[]}""", HttpStatusCode.OK, jsonHeaders)
                    }
                }
            val routing =
                HttpTransitRouting(
                    client = HttpClient(engine) { expectSuccess = false },
                    servers = { listOf("https://motis.test") },
                )
            assertEquals(
                TransitPlanAnswer.NoTrips,
                routing.plan(GeoPoint(25.2, 55.27), GeoPoint(25.1, 55.17), TransitTimeChoice(), null),
            )
            assertFalse(failAll)

            failAll = true
            assertEquals(
                TransitPlanAnswer.Unreachable,
                routing.plan(GeoPoint(40.7, -74.0), GeoPoint(40.8, -73.9), TransitTimeChoice(), null),
            )
            val afterFailHits = hits
            // Unreachable is never cached so retry issues a fresh request
            assertEquals(
                TransitPlanAnswer.Unreachable,
                routing.plan(GeoPoint(40.7, -74.0), GeoPoint(40.8, -73.9), TransitTimeChoice(), null),
            )
            assertEquals(afterFailHits + 1, hits)
        }

    private fun contrastRatio(
        a: androidx.compose.ui.graphics.Color,
        b: androidx.compose.ui.graphics.Color,
    ): Double {
        fun lum(c: androidx.compose.ui.graphics.Color): Double {
            fun lin(v: Float): Double = if (v <= 0.03928f) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
            return 0.2126 * lin(c.red) + 0.7152 * lin(c.green) + 0.0722 * lin(c.blue)
        }
        val la = lum(a)
        val lb = lum(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }
}
