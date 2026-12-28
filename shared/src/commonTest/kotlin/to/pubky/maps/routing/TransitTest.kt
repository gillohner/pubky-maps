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
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.isTransitStop
import to.pubky.maps.ui.MapColors
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
    private val tokyoTrip = fixture("motis-trip-tokyo-hanzomon.json")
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
        assertFalse(occ.hasMediumOrHigh)
        assertEquals("Occupancy: 1st class low, 2nd class low", occupancySpokenText(occ))
        val cardNow = Instant.parse("2026-12-25T20:00:00Z")
        val medCardDesc = transitCardDescription(enriched.itineraries[0].copy(occupancy = TransitOccupancy(1, 2)), now = cardNow)
        assertTrue("Occupancy: 1st class low, 2nd class medium" in medCardDesc, "Medium occupancy belongs in trip card description")
        val lowCardDesc = transitCardDescription(enriched.itineraries[0], now = cardNow)
        assertFalse("Occupancy" in lowCardDesc, "Low/low occupancy must stay out of trip card description")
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

    @Test
    fun nycPathwayWalkCancelledDoesNotMarkItineraryCancelledButCancelledTransitLegDoes() {
        val us = parseMotisPlan(nyc, "https://api.transitous.org")
        val first = us.itineraries[0]
        assertTrue(first.legs.any { !it.isTransit && it.cancelled })
        assertFalse(first.hasCancelledLeg)

        val cancelledTrain =
            first.copy(
                legs =
                    first.legs.mapIndexed { idx, leg ->
                        if (idx == 1) leg.copy(cancelled = true) else leg
                    },
            )
        assertTrue(cancelledTrain.hasCancelledLeg)
    }

    @Test
    fun itineraryTransfersComputesChangeTimesDetectsMissedConnectionsAndPicksNextOption() {
        val p = GeoPoint(47.05, 8.31)
        val tDep1 = Instant.parse("2026-12-25T20:00:00Z")
        val tArr1Late = Instant.parse("2026-12-25T20:15:00Z")
        val tDep2 = Instant.parse("2026-12-25T20:13:00Z")
        val tArr2 = Instant.parse("2026-12-25T20:40:00Z")
        val leg1 =
            TransitLeg(
                mode = TransitLegMode.RegionalRail,
                routeShortName = "IR70",
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = "Zürich HB",
                agencyName = "SBB",
                from = TransitStopPoint("Luzern", p, time = tDep1, scheduledTime = tDep1),
                to = TransitStopPoint("Zug", p, time = tArr1Late, scheduledTime = Instant.parse("2026-12-25T20:08:00Z")),
                durationSeconds = 900,
                distanceMeters = null,
                points = listOf(p, p),
                intermediateStops = emptyList(),
                realTime = true,
                cancelled = false,
            )
        val walk =
            TransitLeg(
                mode = TransitLegMode.Walk,
                routeShortName = null,
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from = TransitStopPoint("Zug", p),
                to = TransitStopPoint("Zug Postplatz", p),
                durationSeconds = 180,
                distanceMeters = 160.0,
                points = listOf(p, p),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val leg2 =
            leg1.copy(
                mode = TransitLegMode.Bus,
                routeShortName = "1",
                from = TransitStopPoint("Zug Postplatz", p, time = tDep2, scheduledTime = tDep2),
                to = TransitStopPoint("Baar", p, time = tArr2, scheduledTime = tArr2),
            )
        val broken =
            TransitItinerary(
                id = "broken",
                startTime = tDep1,
                endTime = tArr2,
                durationSeconds = 2400,
                transfers = 1,
                legs = listOf(leg1, walk, leg2),
            )
        val transfers = itineraryTransfers(broken)
        assertEquals(1, transfers.size)
        assertTrue(transfers[0].missedConnection)
        assertTrue(broken.hasMissedConnection)
        assertTrue(broken.isDisrupted)

        // Tight connection: arrives 20:11, next departs 20:13 (2 min), but transfer walk is 3 min (180 s) -> missed
        val tight =
            broken.copy(
                id = "tight",
                legs = listOf(leg1.copy(to = leg1.to.copy(time = Instant.parse("2026-12-25T20:11:00Z"))), walk, leg2),
            )
        assertTrue(tight.hasMissedConnection)

        // Good connection: arrives 20:09, next departs 20:13 (4 min >= 3 min walk) -> OK
        val viable =
            broken.copy(
                id = "viable",
                startTime = Instant.parse("2026-12-25T20:30:00Z"),
                legs = listOf(leg1.copy(to = leg1.to.copy(time = Instant.parse("2026-12-25T20:09:00Z"))), walk, leg2),
            )
        assertFalse(viable.hasMissedConnection)
        assertEquals(4, itineraryTransfers(viable)[0].changeMinutes)

        val cancelled =
            viable.copy(
                id = "cancelled",
                startTime = Instant.parse("2026-12-25T20:15:00Z"),
                legs = listOf(leg1.copy(cancelled = true)),
            )
        val plan = TransitPlan(listOf(broken, cancelled, viable), server = "https://api.transitous.org")
        assertEquals(2, plan.nextViableOptionIndex(0))
    }

    @Test
    fun parsesMotisTripRunAndFindsRideRange() {
        val tokyoPlan = parseMotisPlan(tokyo, "https://api.transitous.org")
        val hanzomonLeg = tokyoPlan.itineraries[0].firstTransitLeg!!
        assertNotNull(hanzomonLeg.tripId)
        assertEquals("東京メトロ半蔵門線 Tokyo Metro Hanzōmon Line", hanzomonLeg.lineDetailName)

        val run = parseMotisTrip(tokyoTrip, hanzomonLeg.tripId!!, "https://api.transitous.org")
        assertNotNull(run)
        val fullLeg = run.leg!!
        val stops = fullLeg.allStops()
        assertEquals(36, stops.size)
        assertEquals("水天宮前 Suitengumae", stops.first().name)
        assertEquals("中央林間 Chūō-Rinkan", stops.last().name)

        val rideRange = findRideRangeInTripRun(stops, hanzomonLeg.from, hanzomonLeg.to)
        assertNotNull(rideRange)
        assertEquals("大手町 Otemachi", stops[rideRange.first].name)
        assertEquals("渋谷 Shibuya", stops[rideRange.last].name)
        assertEquals(8, rideRange.count())
    }

    @Test
    fun httpClientFetchesTripRunCachesInMemoryHandles404AndFallsBack() =
        runTest {
            var tripHits = 0
            var seenPreferredFirst = false
            val engine =
                MockEngine { request ->
                    tripHits++
                    when (request.url.host) {
                        "primary.test" -> {
                            respondError(HttpStatusCode.ServiceUnavailable)
                        }

                        "preferred.test" -> {
                            seenPreferredFirst = tripHits == 1
                            if (request.url.parameters["tripId"] == "missing") {
                                respondError(HttpStatusCode.NotFound)
                            } else {
                                respond(tokyoTrip, HttpStatusCode.OK, jsonHeaders)
                            }
                        }

                        else -> {
                            respondError(HttpStatusCode.InternalServerError)
                        }
                    }
                }
            var now = Instant.parse("2026-12-25T20:00:00Z")
            val routing =
                HttpTransitRouting(
                    client = HttpClient(engine) { expectSuccess = false },
                    servers = { listOf("https://primary.test", "https://preferred.test") },
                    clock =
                        object : Clock {
                            override fun now(): Instant = now
                        },
                    cacheTtl = 120.seconds,
                )

            val found = assertIs<TransitTripRunAnswer.Found>(routing.trip("hanzomon-1", preferredServer = "https://preferred.test"))
            assertTrue(seenPreferredFirst)
            assertEquals(1, tripHits)
            assertEquals(
                36,
                found.run.leg!!
                    .allStops()
                    .size,
            )

            // Cached within 2 min -> 0 new HTTP requests
            now += 60.seconds
            assertIs<TransitTripRunAnswer.Found>(routing.trip("hanzomon-1", preferredServer = "https://preferred.test"))
            assertEquals(1, tripHits)

            // 404 returns NotFound without retrying other servers, and is cached
            assertEquals(TransitTripRunAnswer.NotFound, routing.trip("missing", preferredServer = "https://preferred.test"))
            assertEquals(2, tripHits)
            assertEquals(TransitTripRunAnswer.NotFound, routing.trip("missing", preferredServer = "https://preferred.test"))
            assertEquals(2, tripHits)

            // All servers failing returns Unreachable and is never cached
            val failing =
                HttpTransitRouting(
                    client = HttpClient(MockEngine { respondError(HttpStatusCode.BadGateway) }) { expectSuccess = false },
                    servers = { listOf("https://down1.test", "https://down2.test") },
                )
            assertEquals(TransitTripRunAnswer.Unreachable, failing.trip("hanzomon-1"))
            assertEquals(TransitTripRunAnswer.Unreachable, failing.trip("hanzomon-1"))

            // Invalid/empty trip payload returns null from parseMotisTrip
            assertNull(parseMotisTrip("""{"legs":[]}""", "empty", "https://motis.test"))
            assertNull(
                parseMotisTrip(
                    """{"startTime":"2026-12-25T20:00:00Z","endTime":"2026-12-25T20:30:00Z","legs":[]}""",
                    "no-legs",
                    "https://motis.test",
                ),
            )
        }

    @Test
    fun stopToPlaceRefUsesTransitCategoryAndGeoUri() {
        val stop = TransitStopPoint("Zug", GeoPoint(47.17446, 8.51552), track = "5", scheduledTrack = "3")
        assertTrue(stop.platformChanged)
        val railRef = stop.toPlaceRef(TransitLegMode.RegionalRail)!!
        assertEquals(PlaceSource.Map, railRef.source)
        assertTrue(railRef.uri.startsWith("geo:47.17446,8.51552"))
        assertTrue(isTransitStop(null, emptyList(), railRef.category))

        val tramRef = stop.toPlaceRef(TransitLegMode.Tram)!!
        assertTrue(isTransitStop(null, emptyList(), tramRef.category))
        val busRef = stop.toPlaceRef(TransitLegMode.Bus)!!
        assertTrue(isTransitStop(null, emptyList(), busRef.category))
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

    @Test
    fun bypassCacheFetchesFreshPlanAndTripAndUpdatesCache() =
        runTest {
            var planHits = 0
            var tripHits = 0
            val engine =
                MockEngine { request ->
                    if (request.url.encodedPath.endsWith("/trip")) {
                        tripHits++
                        respond(tokyoTrip, HttpStatusCode.OK, jsonHeaders)
                    } else {
                        planHits++
                        respond(luzernZurich, HttpStatusCode.OK, jsonHeaders)
                    }
                }
            val now = Instant.parse("2026-12-25T20:00:00Z")
            val routing =
                HttpTransitRouting(
                    client = HttpClient(engine) { expectSuccess = false },
                    servers = { listOf("https://motis.test") },
                    clock =
                        object : Clock {
                            override fun now(): Instant = now
                        },
                    cacheTtl = 120.seconds,
                )

            val from = GeoPoint(47.0502, 8.3093)
            val to = GeoPoint(47.3769, 8.5417)
            assertIs<TransitPlanAnswer.Found>(routing.plan(from, to, TransitTimeChoice(), null))
            assertIs<TransitPlanAnswer.Found>(routing.plan(from, to, TransitTimeChoice(), null))
            assertEquals(1, planHits)

            // bypassCache = true hits server again even within TTL
            assertIs<TransitPlanAnswer.Found>(routing.plan(from, to, TransitTimeChoice(), null, bypassCache = true))
            assertEquals(2, planHits)

            assertIs<TransitTripRunAnswer.Found>(routing.trip("hanzomon-1"))
            assertIs<TransitTripRunAnswer.Found>(routing.trip("hanzomon-1"))
            assertEquals(1, tripHits)

            assertIs<TransitTripRunAnswer.Found>(routing.trip("hanzomon-1", preferredServer = null, bypassCache = true))
            assertEquals(2, tripHits)
        }

    @Test
    fun swissEnrichmentPreservesMotisComputedDelayOverOpendataZero() {
        val motis = parseMotisPlan(luzernZurich, "https://api.transitous.org")
        val first = motis.itineraries[0]
        val delayedFirst =
            first.copy(
                legs =
                    first.legs.map { leg ->
                        if (!leg.isTransit) {
                            leg
                        } else {
                            val sched = leg.from.scheduledTime!!
                            leg.copy(
                                from =
                                    leg.from.copy(
                                        delayMinutes = null,
                                        scheduledTime = sched,
                                        time = sched + 360.seconds,
                                    ),
                            )
                        }
                    },
            )
        val swiss =
            parseSwissConnections(chConnections).map { conn ->
                conn.copy(sections = conn.sections.map { sec -> sec.copy(delayMinutes = 0) })
            }

        val enriched = enrichWithSwissConnections(motis.copy(itineraries = listOf(delayedFirst)), swiss)
        assertEquals(
            6,
            enriched.itineraries[0]
                .firstTransitLeg
                ?.from
                ?.computedDelayMinutes,
        )
    }

    @Test
    fun cursorPagingSkipsOpendataEnrichmentInSwitzerland() =
        runTest {
            var motisHits = 0
            var swissHits = 0
            val engine =
                MockEngine { request ->
                    when (request.url.host) {
                        "motis.test" -> {
                            motisHits++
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
            val routing =
                HttpTransitRouting(
                    client = HttpClient(engine) { expectSuccess = false },
                    servers = { listOf("https://motis.test") },
                    swissServers = { listOf("https://swiss.test") },
                )
            val luzern = GeoPoint(47.0502, 8.3093)
            val zurich = GeoPoint(47.3769, 8.5417)

            assertIs<TransitPlanAnswer.Found>(routing.plan(luzern, zurich, TransitTimeChoice(), null))
            assertEquals(1, motisHits)
            assertEquals(1, swissHits)

            assertIs<TransitPlanAnswer.Found>(routing.plan(luzern, zurich, TransitTimeChoice(), "LATER|1"))
            assertEquals(2, motisHits)
            assertEquals(1, swissHits)
        }

    @Test
    fun offlineModeBypassesInMemoryCacheForPlansAndTrips() =
        runTest {
            var planHits = 0
            var tripHits = 0
            val engine =
                MockEngine { request ->
                    if (request.url.encodedPath.endsWith("/trip")) {
                        tripHits++
                        respond(tokyoTrip, HttpStatusCode.OK, jsonHeaders)
                    } else {
                        planHits++
                        respond(luzernZurich, HttpStatusCode.OK, jsonHeaders)
                    }
                }
            val routing =
                HttpTransitRouting(
                    client = HttpClient(engine) { expectSuccess = false },
                    servers = { listOf("https://motis.test") },
                )
            val from = GeoPoint(47.0502, 8.3093)
            val to = GeoPoint(47.3769, 8.5417)

            assertIs<TransitPlanAnswer.Found>(routing.plan(from, to, TransitTimeChoice(), null))
            assertIs<TransitTripRunAnswer.Found>(routing.trip("hanzomon-1"))
            assertEquals(1, planHits)
            assertEquals(1, tripHits)

            OfflineMode.set(true)
            try {
                assertEquals(TransitPlanAnswer.Unreachable, routing.plan(from, to, TransitTimeChoice(), null))
                assertEquals(TransitTripRunAnswer.Unreachable, routing.trip("hanzomon-1"))
                assertEquals(1, planHits)
                assertEquals(1, tripHits)
            } finally {
                OfflineMode.set(false)
            }
        }

    @Test
    fun displayEndpointsMatchDoorToDoorSpanIncludingTrailingWalk() {
        val ch = parseMotisPlan(luzernZurich, "https://api.transitous.org")
        // Itinerary 0 starts with a 5-min walk (20:05) to a +1-min delayed IR70 (planned 20:09, live 20:10):
        // planned walk start is 20:04 alongside "+1", while trailing walk reaches 20:59.
        val first = ch.itineraries[0]
        val (dep0, arr0) = first.displayEndpoints()
        assertEquals(Instant.parse("2026-12-25T20:04:00Z"), dep0)
        assertEquals(first.endTime, arr0)

        // Itinerary 1 has no delay: endpoints equal startTime/endTime and match durationSeconds.
        val second = ch.itineraries[1]
        val (dep1, arr1) = second.displayEndpoints()
        assertEquals(second.startTime, dep1)
        assertEquals(second.endTime, arr1)
        assertEquals(second.durationSeconds, (arr1 - dep1).inWholeSeconds)
    }

    @Test
    fun displayEndpointsSubtractsMotisDelayAfterWalksAndSurvivesLiveRecompute() {
        val walkIn =
            TransitLeg(
                mode = TransitLegMode.Walk,
                routeShortName = null,
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from = TransitStopPoint("Start", GeoPoint(47.05, 8.30)),
                to = TransitStopPoint("Luzern", GeoPoint(47.0502, 8.3093)),
                durationSeconds = 600,
                distanceMeters = 700.0,
                points = emptyList(),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val train =
            TransitLeg(
                mode = TransitLegMode.RegionalRail,
                routeShortName = "IR70",
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = "Zürich HB",
                agencyName = "SBB",
                from =
                    TransitStopPoint(
                        "Luzern",
                        GeoPoint(47.0502, 8.3093),
                        time = Instant.parse("2026-12-25T22:10:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T22:00:00Z"),
                    ),
                to =
                    TransitStopPoint(
                        "Zürich HB",
                        GeoPoint(47.3769, 8.5417),
                        time = Instant.parse("2026-12-25T22:40:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T22:30:00Z"),
                        arrivalTime = Instant.parse("2026-12-25T22:40:00Z"),
                        scheduledArrivalTime = Instant.parse("2026-12-25T22:30:00Z"),
                    ),
                durationSeconds = 1800,
                distanceMeters = null,
                points = emptyList(),
                intermediateStops = emptyList(),
                realTime = true,
                cancelled = false,
                tripId = "trip-ir70",
            )
        val walkOut =
            walkIn.copy(
                from = TransitStopPoint("Zürich HB", GeoPoint(47.3769, 8.5417)),
                to = TransitStopPoint("END", GeoPoint(47.38, 8.55)),
                durationSeconds = 300,
            )
        val delayed =
            TransitItinerary(
                id = "delayed",
                startTime = Instant.parse("2026-12-25T22:00:00Z"),
                endTime = Instant.parse("2026-12-25T22:45:00Z"),
                durationSeconds = 2700,
                transfers = 0,
                legs = listOf(walkIn, train, walkOut),
            )
        val (dep, arr) = delayed.displayEndpoints()
        assertEquals(Instant.parse("2026-12-25T21:50:00Z"), dep)
        assertEquals(Instant.parse("2026-12-25T22:35:00Z"), arr)

        // Same after recomputeItineraryWindow via live trip run update (+12 dep / +15 arr)
        val liveLeg =
            train.copy(
                from = train.from.copy(time = Instant.parse("2026-12-25T22:12:00Z")),
                to =
                    train.to.copy(
                        time = Instant.parse("2026-12-25T22:45:00Z"),
                        arrivalTime = Instant.parse("2026-12-25T22:45:00Z"),
                    ),
            )
        val recomputed =
            mergeLiveTripRunIntoItinerary(
                delayed,
                mapOf(
                    "trip-ir70" to
                        TransitTripRun(
                            "trip-ir70",
                            delayed.copy(id = "run", legs = listOf(liveLeg)),
                            "https://api.transitous.org",
                        ),
                ),
            )
        val (depRecomputed, arrRecomputed) = recomputed.displayEndpoints()
        assertEquals(Instant.parse("2026-12-25T21:50:00Z"), depRecomputed)
        assertEquals(Instant.parse("2026-12-25T22:35:00Z"), arrRecomputed)
    }

    @Test
    fun displayEndpointsKeepsOpendataOnlyDelayAndEarlyTrainsUnchanged() {
        val walkIn =
            TransitLeg(
                mode = TransitLegMode.Walk,
                routeShortName = null,
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from = TransitStopPoint("Start", GeoPoint(47.05, 8.30)),
                to = TransitStopPoint("Luzern", GeoPoint(47.0502, 8.3093)),
                durationSeconds = 600,
                distanceMeters = 700.0,
                points = emptyList(),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val opendataTrain =
            TransitLeg(
                mode = TransitLegMode.RegionalRail,
                routeShortName = "IR70",
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = "Zürich HB",
                agencyName = "SBB",
                from =
                    TransitStopPoint(
                        "Luzern",
                        GeoPoint(47.0502, 8.3093),
                        time = Instant.parse("2026-12-25T22:00:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T22:00:00Z"),
                        delayMinutes = 5,
                    ),
                to =
                    TransitStopPoint(
                        "Zürich HB",
                        GeoPoint(47.3769, 8.5417),
                        time = Instant.parse("2026-12-25T22:30:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T22:30:00Z"),
                        arrivalTime = Instant.parse("2026-12-25T22:30:00Z"),
                        scheduledArrivalTime = Instant.parse("2026-12-25T22:30:00Z"),
                        delayMinutes = 5,
                    ),
                durationSeconds = 1800,
                distanceMeters = null,
                points = emptyList(),
                intermediateStops = emptyList(),
                realTime = true,
                cancelled = false,
            )
        val walkOut =
            walkIn.copy(
                from = TransitStopPoint("Zürich HB", GeoPoint(47.3769, 8.5417)),
                to = TransitStopPoint("END", GeoPoint(47.38, 8.55)),
                durationSeconds = 300,
            )
        val swissTrip =
            TransitItinerary(
                id = "swiss",
                startTime = Instant.parse("2026-12-25T21:50:00Z"),
                endTime = Instant.parse("2026-12-25T22:35:00Z"),
                durationSeconds = 2700,
                transfers = 0,
                legs = listOf(walkIn, opendataTrain, walkOut),
            )
        val (swissDep, swissArr) = swissTrip.displayEndpoints()
        assertEquals(Instant.parse("2026-12-25T21:50:00Z"), swissDep)
        assertEquals(Instant.parse("2026-12-25T22:35:00Z"), swissArr)

        val earlyTrain =
            opendataTrain.copy(
                from =
                    TransitStopPoint(
                        "Luzern",
                        GeoPoint(47.0502, 8.3093),
                        time = Instant.parse("2026-12-25T21:55:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T22:00:00Z"),
                    ),
                to =
                    TransitStopPoint(
                        "Zürich HB",
                        GeoPoint(47.3769, 8.5417),
                        time = Instant.parse("2026-12-25T22:25:00Z"),
                        scheduledTime = Instant.parse("2026-12-25T22:30:00Z"),
                        arrivalTime = Instant.parse("2026-12-25T22:25:00Z"),
                        scheduledArrivalTime = Instant.parse("2026-12-25T22:30:00Z"),
                    ),
            )
        val earlyTrip =
            TransitItinerary(
                id = "early",
                startTime = Instant.parse("2026-12-25T21:45:00Z"),
                endTime = Instant.parse("2026-12-25T22:30:00Z"),
                durationSeconds = 2700,
                transfers = 0,
                legs = listOf(walkIn, earlyTrain, walkOut),
            )
        val (earlyDep, earlyArr) = earlyTrip.displayEndpoints()
        assertEquals(Instant.parse("2026-12-25T21:45:00Z"), earlyDep)
        assertEquals(Instant.parse("2026-12-25T22:30:00Z"), earlyArr)
    }

    @Test
    fun legAndItineraryBoundingBoxesTakeTheShorterAntimeridianArc() {
        val leg =
            TransitLeg(
                mode = TransitLegMode.Ferry,
                routeShortName = "F1",
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = "Welagi",
                agencyName = null,
                from = TransitStopPoint("Wairiki", GeoPoint(-16.78, 179.95)),
                to = TransitStopPoint("Welagi", GeoPoint(-16.75, -179.95)),
                durationSeconds = 900,
                distanceMeters = 10_000.0,
                points = listOf(GeoPoint(-16.78, 179.95), GeoPoint(-16.75, -179.95)),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val legBox = leg.boundingBox()!!
        assertEquals(179.95, legBox.west, 1e-6)
        assertEquals(180.05, legBox.east, 1e-6)

        val trip =
            TransitItinerary(
                id = "fiji",
                startTime = Instant.parse("2026-12-25T21:45:00Z"),
                endTime = Instant.parse("2026-12-25T22:00:00Z"),
                durationSeconds = 900,
                transfers = 0,
                legs = listOf(leg),
            )
        val tripBox = trip.boundingBox()!!
        assertEquals(179.95, tripBox.west, 1e-6)
        assertEquals(180.05, tripBox.east, 1e-6)
    }

    @Test
    fun tightTransferDetectedWhenLessThanTwoMinutesSpareAndSaferOptionPreferred() {
        val p = GeoPoint(47.05, 8.31)
        val bus =
            TransitLeg(
                mode = TransitLegMode.Bus,
                routeShortName = "1",
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = "Luzern",
                agencyName = "vbl",
                from = TransitStopPoint("Kriens", p, time = Instant.parse("2026-12-26T16:50:00Z")),
                to = TransitStopPoint("Luzern", p, arrivalTime = Instant.parse("2026-12-26T17:02:00Z")),
                durationSeconds = 720,
                distanceMeters = null,
                points = listOf(p, p),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        // Gil's case: 17:02 -> 17:06 (240 s), 326 m walk needs 272 s at 1.2 m/s -> tight, not missed.
        val walk326 =
            TransitLeg(
                mode = TransitLegMode.Walk,
                routeShortName = null,
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from = TransitStopPoint("Luzern", p),
                to = TransitStopPoint("Luzern Bahnhof", p),
                durationSeconds = 240,
                distanceMeters = 326.0,
                points = listOf(p, p),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        val trainAt06 =
            bus.copy(
                mode = TransitLegMode.Rail,
                routeShortName = "S3",
                from = TransitStopPoint("Luzern Bahnhof", p, time = Instant.parse("2026-12-26T17:06:00Z")),
                to = TransitStopPoint("Merlischachen", p, arrivalTime = Instant.parse("2026-12-26T17:20:00Z")),
            )
        val tightTrip =
            TransitItinerary(
                id = "tight-0",
                startTime = Instant.parse("2026-12-26T16:50:00Z"),
                endTime = Instant.parse("2026-12-26T17:20:00Z"),
                durationSeconds = 1800,
                transfers = 1,
                legs = listOf(bus, walk326, trainAt06),
            )
        val info0 = itineraryTransfers(tightTrip).single()
        assertFalse(info0.missedConnection)
        assertTrue(info0.tightConnection)
        assertEquals(4, info0.changeMinutes)
        assertEquals(4, info0.walkMinutes)
        assertTrue(tightTrip.hasTightConnection)

        // 272 s needed for 326 m: 5 min (300 s) is enough -> NOT tight (no extra spare minutes on top).
        val trainAt07 = trainAt06.copy(from = trainAt06.from.copy(time = Instant.parse("2026-12-26T17:07:00Z")))
        val safeAt07 =
            tightTrip.copy(
                id = "safe-07",
                startTime = Instant.parse("2026-12-26T17:00:00Z"),
                legs = listOf(bus, walk326, trainAt07),
            )
        assertFalse(safeAt07.hasTightConnection)

        // 20 m change with MOTIS' 120 s minimum walk duration and a 1 min delay (60 s left) -> NOT missed, NOT tight.
        val walk20m =
            walk326.copy(
                durationSeconds = 120,
                distanceMeters = 20.0,
            )
        val busDelayed =
            bus.copy(
                to = bus.to.copy(arrivalTime = Instant.parse("2026-12-26T17:05:00Z")),
            )
        val shortChange =
            tightTrip.copy(
                id = "short-20m",
                legs = listOf(busDelayed, walk20m, trainAt06),
            )
        assertFalse(shortChange.hasMissedConnection)
        assertFalse(shortChange.hasTightConnection)

        // Without a distance, the walk leg's durationSeconds is used; without a walk leg, 0 s.
        val walkNoDist = walk326.copy(durationSeconds = 240, distanceMeters = null)
        assertFalse(tightTrip.copy(id = "no-dist-ok", legs = listOf(bus, walkNoDist, trainAt06)).hasTightConnection)
        assertTrue(
            tightTrip
                .copy(
                    id = "no-dist-missed",
                    legs =
                        listOf(
                            bus,
                            walkNoDist,
                            trainAt06.copy(from = trainAt06.from.copy(time = Instant.parse("2026-12-26T17:05:00Z"))),
                        ),
                ).hasMissedConnection,
        )
        assertFalse(tightTrip.copy(id = "no-walk", legs = listOf(bus, trainAt06)).hasTightConnection)

        // Interlined through-running pair is never tight or missed and is marked stayOnBoard.
        val stayOnBoardTrip =
            tightTrip.copy(
                id = "stay-on-board",
                legs =
                    listOf(
                        bus,
                        trainAt06.copy(
                            from = trainAt06.from.copy(time = Instant.parse("2026-12-26T17:01:00Z")),
                            interlineWithPreviousLeg = true,
                        ),
                    ),
            )
        val stayInfo = itineraryTransfers(stayOnBoardTrip).single()
        assertTrue(stayInfo.stayOnBoard)
        assertFalse(stayInfo.tightConnection)
        assertFalse(stayInfo.missedConnection)
        assertFalse(stayOnBoardTrip.hasTightConnection)
        assertFalse(stayOnBoardTrip.hasMissedConnection)

        // nextSaferOptionIndex picks only a later loaded safer trip, never an earlier one.
        val earlierSafe = safeAt07.copy(id = "earlier-safe", startTime = Instant.parse("2026-12-26T16:30:00Z"))
        val onlyEarlierPlan = TransitPlan(listOf(earlierSafe, tightTrip), server = "https://api.transitous.org")
        assertNull(onlyEarlierPlan.nextSaferOptionIndex(1))
        assertEquals(0, onlyEarlierPlan.nextViableOptionIndex(1))

        val plan = TransitPlan(listOf(earlierSafe, tightTrip, safeAt07), server = "https://api.transitous.org")
        assertEquals(2, plan.nextSaferOptionIndex(1))
        assertEquals(2, plan.nextViableOptionIndex(1))
    }

    @Test
    fun parsesInterlineWithPreviousLegFromMotisPlan() {
        val json =
            """
            {
              "itineraries": [
                {
                  "startTime": "2026-12-26T17:00:00Z",
                  "endTime": "2026-12-26T17:30:00Z",
                  "duration": 1800,
                  "transfers": 0,
                  "legs": [
                    {
                      "mode": "BUS",
                      "routeShortName": "1",
                      "from": {"name": "A", "lat": 47.0, "lon": 8.3, "departure": "2026-12-26T17:00:00Z"},
                      "to": {"name": "B", "lat": 47.02, "lon": 8.31, "arrival": "2026-12-26T17:15:00Z"},
                      "duration": 900,
                      "interlineWithPreviousLeg": false
                    },
                    {
                      "mode": "BUS",
                      "routeShortName": "2",
                      "from": {"name": "B", "lat": 47.02, "lon": 8.31, "departure": "2026-12-26T17:15:00Z"},
                      "to": {"name": "C", "lat": 47.05, "lon": 8.35, "arrival": "2026-12-26T17:30:00Z"},
                      "duration": 900,
                      "interlineWithPreviousLeg": true
                    }
                  ]
                }
              ]
            }
            """.trimIndent()
        val trip = parseMotisPlan(json, "https://api.transitous.org").itineraries.single()
        assertFalse(trip.legs[0].interlineWithPreviousLeg)
        assertTrue(trip.legs[1].interlineWithPreviousLeg)
        val transfer = itineraryTransfers(trip).single()
        assertTrue(transfer.stayOnBoard)
        assertFalse(transfer.tightConnection)
        assertFalse(transfer.missedConnection)
    }

    @Test
    fun darkModeLineAndBadgeColorsMeetContrastRequirements() {
        for (mode in TransitLegMode.entries) {
            val leg =
                TransitLeg(
                    mode = mode,
                    routeShortName = "1",
                    routeLongName = null,
                    routeColorHex = null,
                    routeTextColorHex = null,
                    headsign = null,
                    agencyName = null,
                    from = TransitStopPoint("A", null),
                    to = TransitStopPoint("B", null),
                    durationSeconds = 60,
                    distanceMeters = null,
                    points = emptyList(),
                    intermediateStops = emptyList(),
                    realTime = false,
                    cancelled = false,
                )
            val lineRatio = transitContrastRatio(transitLegColor(leg, dark = true), to.pubky.maps.ui.MapColors.TransitDarkSurface)
            assertTrue(lineRatio >= 3.0, "$mode dark line ratio was $lineRatio")
            val (bg, fg) = transitBadgeColors(leg, dark = true)
            val bgRatio = transitContrastRatio(bg, to.pubky.maps.ui.MapColors.TransitDarkSurface)
            val textRatio = transitContrastRatio(bg, fg)
            assertTrue(bgRatio >= 3.0, "$mode dark badge surface ratio was $bgRatio")
            assertTrue(textRatio >= 4.5, "$mode dark badge text ratio was $textRatio")
        }
        val darkHexLeg =
            TransitLeg(
                mode = TransitLegMode.Bus,
                routeShortName = "71",
                routeLongName = null,
                routeColorHex = "4a148c",
                routeTextColorHex = null,
                headsign = null,
                agencyName = null,
                from = TransitStopPoint("A", null),
                to = TransitStopPoint("B", null),
                durationSeconds = 60,
                distanceMeters = null,
                points = emptyList(),
                intermediateStops = emptyList(),
                realTime = false,
                cancelled = false,
            )
        assertTrue(transitContrastRatio(transitLegColor(darkHexLeg, dark = true), to.pubky.maps.ui.MapColors.TransitDarkSurface) >= 3.5)
        assertTrue(transitContrastRatio(transitWalkColor(dark = true), to.pubky.maps.ui.MapColors.TransitDarkSurface) >= 3.5)
    }

    @Test
    fun platformLabelsAndHeaderDayFormattingMatchUserExpectations() {
        assertEquals("Stop\u00A0C", formatPlatformLabel("C", TransitLegMode.Bus))
        assertEquals("Stop\u00A0Bahnhofquai", formatPlatformLabel("Bahnhofquai", TransitLegMode.Tram))
        assertEquals("Pl.\u00A011", formatPlatformLabel("11", TransitLegMode.Rail))
        assertEquals("Pl.\u00A03", formatPlatformLabel("3", TransitLegMode.RegionalRail))

        val zurich = TimeZone.of("Europe/Zurich")
        val now = Instant.parse("2026-12-26T12:00:00Z") // 13:00 CET
        val soonDep = Instant.parse("2026-12-26T12:15:00Z") // 13:15 CET
        val soonArr = Instant.parse("2026-12-26T12:45:00Z") // 13:45 CET
        assertEquals("13:15 → 13:45", formatTransitHeaderTimes(soonDep, soonArr, zurich, now))

        val laterDep = Instant.parse("2026-12-26T15:51:00Z") // 16:51 CET
        val laterArr = Instant.parse("2026-12-26T16:30:00Z") // 17:30 CET
        assertEquals("Today 16:51 → 17:30", formatTransitHeaderTimes(laterDep, laterArr, zurich, now))
        assertEquals("Today 16:51", formatTransitTimeChoiceClock(laterDep, zurich, now))

        val tomorrowDep = Instant.parse("2026-12-27T07:18:00Z") // 08:18 CET
        val tomorrowArr = Instant.parse("2026-12-27T08:12:00Z") // 09:12 CET
        assertEquals("Tomorrow 08:18 → 09:12", formatTransitHeaderTimes(tomorrowDep, tomorrowArr, zurich, now))
        assertEquals("Tomorrow 08:18", formatTransitTimeChoiceClock(tomorrowDep, zurich, now))

        // Over-midnight trip matches the card's weekday clock ("Sun 00:15") instead of "Tomorrow 00:15".
        val lateNow = Instant.parse("2026-12-26T22:00:00Z") // 23:00 CET (Sat)
        val lateDep = Instant.parse("2026-12-26T22:40:00Z") // 23:40 CET (Sat)
        val midnightArr = Instant.parse("2026-12-26T23:15:00Z") // 00:15 CET (Sun)
        assertEquals("Sun 00:15", formatTransitClock(midnightArr, zurich, reference = lateDep))
        assertEquals("23:40 → Sun 00:15", formatTransitHeaderTimes(lateDep, midnightArr, zurich, lateNow))
    }

    @Test
    fun parseMotisAndSwissIgnoreMalformedNestedFieldsAndSkipBadItineraries() {
        val planJson =
            """
            {
              "itineraries": [
                {"startTime": "2026-12-26T10:00:00Z", "endTime": "2026-12-26T10:20:00Z", "legs": null},
                {"startTime": "2026-12-26T10:00:00Z", "endTime": "2026-12-26T10:20:00Z", "legs": {"bad": 1}},
                {
                  "startTime": "2026-12-26T11:00:00Z",
                  "endTime": "2026-12-26T11:15:00Z",
                  "legs": [
                    {
                      "mode": "TRAM",
                      "routeShortName": "4",
                      "from": {"name": "Bellevue", "lat": 47.367, "lon": 8.545},
                      "to": {"name": "Stadelhofen", "lat": 47.366, "lon": 8.548},
                      "duration": 900,
                      "intermediateStops": null
                    }
                  ]
                }
              ]
            }
            """.trimIndent()
        val plan = parseMotisPlan(planJson, "https://motis.test")
        assertEquals(1, plan.itineraries.size)
        assertEquals(
            "4",
            plan.itineraries
                .single()
                .legs
                .single()
                .badgeLabel,
        )

        assertEquals(emptyList(), parseSwissConnections("""{"connections":null}"""))
        assertFailsWith<IllegalArgumentException> { parseSwissConnections("""{"connections":{"error":"bad"}}""") }
        assertFailsWith<IllegalArgumentException> { parseMotisTrip("""{"legs":null}""", "t1", "https://motis.test") }
        assertFailsWith<IllegalArgumentException> { parseMotisTrip("""{"legs":{"bad":1}}""", "t1", "https://motis.test") }
        val swissJson =
            """
            {
              "connections": [
                {"from": {"departureTimestamp": 1700000000}, "to": {"arrivalTimestamp": 1700000600}, "sections": null},
                {
                  "from": {"departureTimestamp": 1700001000},
                  "to": {"arrivalTimestamp": 1700001600},
                  "sections": [
                    {
                      "journey": {"category": "S", "number": "2"},
                      "departure": {"departureTimestamp": 1700001000},
                      "arrival": {"arrivalTimestamp": 1700001600}
                    }
                  ]
                }
              ]
            }
            """.trimIndent()
        val connections = parseSwissConnections(swissJson)
        assertEquals(2, connections.size)
        assertEquals(emptyList(), connections[0].sections)
        assertEquals("S2", connections[1].sections.single().line)
    }

    @Test
    fun fromStopToEndBoundsAcrossAntimeridianTakesShorterPacificArc() {
        val westSide = GeoPoint(-17.80, 179.95)
        val eastSide = GeoPoint(-17.75, -179.95)
        val stops =
            listOf(
                TransitStopPoint("Origin", GeoPoint(-17.85, 179.90)),
                TransitStopPoint("Mid", westSide),
                TransitStopPoint("End", eastSide),
            )
        val shapeLeg =
            TransitLeg(
                mode = TransitLegMode.Ferry,
                routeShortName = "F1",
                routeLongName = null,
                routeColorHex = null,
                routeTextColorHex = null,
                headsign = "Suva",
                agencyName = null,
                from = stops[0],
                to = stops[2],
                durationSeconds = 3600L,
                distanceMeters = null,
                points = stops.mapNotNull { it.point },
                intermediateStops = listOf(stops[1]),
                realTime = false,
                cancelled = false,
            )
        val shapeBounds = assertNotNull(fromStopToEndBounds(shapeLeg, stops, boardStopIndex = 1))
        assertTrue(
            shapeBounds.east - shapeBounds.west < 1.0,
            "Expected Pacific arc < 1 deg wide, got west=${shapeBounds.west} east=${shapeBounds.east}",
        )

        val noShapeLeg = shapeLeg.copy(points = emptyList())
        val noShapeBounds = assertNotNull(fromStopToEndBounds(noShapeLeg, stops, boardStopIndex = 1))
        assertTrue(
            noShapeBounds.east - noShapeBounds.west < 1.0,
            "Expected stop-only Pacific arc < 1 deg wide, got west=${noShapeBounds.west} east=${noShapeBounds.east}",
        )

        // Denser polyline crossing ±180° where Mid sits slightly west of its closest polyline vertex.
        val denseMid = GeoPoint(-17.80, 179.99)
        val denseStops =
            listOf(
                stops[0],
                TransitStopPoint("Mid", denseMid),
                stops[2],
            )
        val denseLeg =
            shapeLeg.copy(
                intermediateStops = listOf(denseStops[1]),
                points =
                    listOf(
                        GeoPoint(-17.85, 179.90),
                        GeoPoint(-17.82, 179.95),
                        GeoPoint(-17.80, -179.99),
                        GeoPoint(-17.77, -179.97),
                        GeoPoint(-17.75, -179.95),
                    ),
            )
        val denseBounds = assertNotNull(fromStopToEndBounds(denseLeg, denseStops, boardStopIndex = 1))
        assertTrue(
            denseBounds.east - denseBounds.west < 1.0,
            "Expected dense Pacific arc < 1 deg wide, got west=${denseBounds.west} east=${denseBounds.east}",
        )
        assertTrue(denseBounds.south >= -17.81, "Expected split at -17.80 vertex across ±180°, got south=${denseBounds.south}")
    }

    @Test
    fun longMultiItineraryTransitPlansDecodeUnchangedWithinPointLimit() {
        // Matches the 6-itinerary Tromsø–Palermo scale (325,287 total points).
        val legShape = "??".repeat(54_214)
        val extraLegShape = "??".repeat(3)

        fun itinerary(
            idx: Int,
            withExtra: Boolean,
        ): String =
            """
            {
              "startTime": "2026-12-26T10:0$idx:00Z",
              "endTime": "2026-12-26T12:0$idx:00Z",
              "legs": [
                {
                  "mode": "RAIL",
                  "routeShortName": "IC$idx",
                  "from": {"name": "A", "lat": 47.0, "lon": 8.0},
                  "to": {"name": "B", "lat": 47.5, "lon": 8.5},
                  "duration": 3600,
                  "legGeometry": {"points": "${if (withExtra) legShape + extraLegShape else legShape}", "precision": 6}
                }
              ]
            }
            """.trimIndent()
        val items = (0 until 6).joinToString(",") { itinerary(it, withExtra = it == 0) }
        val plan = parseMotisPlan("""{"itineraries":[$items]}""", "https://api.transitous.org")
        assertEquals(6, plan.itineraries.size)
        assertEquals(325_287, plan.itineraries.sumOf { it.legs.sumOf { leg -> leg.points.size } })
    }

    @Test
    fun transitPlanAndTripRefuseAnswersExceedingPointBudgetAcrossAllLegsAndHandOver() =
        runTest {
            fun motisLeg(pointsCount: Int): String =
                """
                {
                  "mode": "RAIL",
                  "routeShortName": "S1",
                  "from": {"name": "A", "lat": 47.0, "lon": 8.0},
                  "to": {"name": "B", "lat": 47.5, "lon": 8.5},
                  "duration": 600,
                  "legGeometry": {"points": "${"??".repeat(pointsCount)}", "precision": 6}
                }
                """.trimIndent()

            fun planWithTwoItineraries(
                firstPts: Int,
                secondPts: Int,
            ): String =
                """
                {
                  "itineraries": [
                    {"startTime": "2026-12-26T10:00:00Z", "endTime": "2026-12-26T10:10:00Z", "legs": [${motisLeg(firstPts)}]},
                    {"startTime": "2026-12-26T10:20:00Z", "endTime": "2026-12-26T10:30:00Z", "legs": [${motisLeg(secondPts)}]}
                  ]
                }
                """.trimIndent()

            fun tripWithTwoLegs(
                firstPts: Int,
                secondPts: Int,
            ): String =
                """
                {
                  "startTime": "2026-12-26T10:00:00Z",
                  "endTime": "2026-12-26T10:20:00Z",
                  "legs": [${motisLeg(firstPts)}, ${motisLeg(secondPts)}]
                }
                """.trimIndent()

            val overPlan = planWithTwoItineraries(300_000, 200_001)
            val singleItineraryTwoLegsOver =
                """{"itineraries":[{"startTime":"2026-12-26T10:00:00Z","endTime":"2026-12-26T10:20:00Z","legs":[${motisLeg(
                    300_000,
                )},${motisLeg(200_001)}]}]}"""
            val overTrip = tripWithTwoLegs(300_000, 200_001)
            val badVarintPlan =
                """{"itineraries":[{"startTime":"2026-12-26T10:00:00Z","endTime":"2026-12-26T10:10:00Z","legs":[{"mode":"RAIL","routeShortName":"S1","from":{"name":"A","lat":47.0,"lon":8.0},"to":{"name":"B","lat":47.5,"lon":8.5},"duration":600,"legGeometry":{"points":"${"~".repeat(
                    20,
                )}?","precision":6}}]}]}"""
            assertFailsWith<IllegalArgumentException> { parseMotisPlan(overPlan, "https://motis.test") }
            assertFailsWith<IllegalArgumentException> { parseMotisPlan(singleItineraryTwoLegsOver, "https://motis.test") }
            assertFailsWith<IllegalArgumentException> { parseMotisPlan(badVarintPlan, "https://motis.test") }
            assertFailsWith<IllegalArgumentException> { parseMotisTrip(overTrip, "t1", "https://motis.test") }

            val client =
                HttpClient(
                    MockEngine { request ->
                        when {
                            request.url.host == "over.test" && request.url.encodedPath.endsWith("/plan") -> {
                                respond(overPlan, HttpStatusCode.OK, jsonHeaders)
                            }

                            request.url.host == "over.test" && request.url.encodedPath.endsWith("/trip") -> {
                                respond(overTrip, HttpStatusCode.OK, jsonHeaders)
                            }

                            request.url.host == "ok.test" && request.url.encodedPath.endsWith("/plan") -> {
                                respond(luzernZurich, HttpStatusCode.OK, jsonHeaders)
                            }

                            request.url.host == "ok.test" && request.url.encodedPath.endsWith("/trip") -> {
                                respond(tokyoTrip, HttpStatusCode.OK, jsonHeaders)
                            }

                            else -> {
                                respondError(HttpStatusCode.NotFound)
                            }
                        }
                    },
                ) { expectSuccess = false }

            val from = GeoPoint(47.0502, 8.3093)
            val to = GeoPoint(47.3769, 8.5417)
            val fallbackRouting = HttpTransitRouting(client, { listOf("https://over.test", "https://ok.test") })
            val planFound = assertIs<TransitPlanAnswer.Found>(fallbackRouting.plan(from, to, TransitTimeChoice(), null))
            assertEquals("https://ok.test", planFound.plan.server)
            val tripFound = assertIs<TransitTripRunAnswer.Found>(fallbackRouting.trip("hanzomon-1"))
            assertEquals("https://ok.test", tripFound.run.server)

            val onlyOver = HttpTransitRouting(client, { listOf("https://over.test") })
            assertEquals(TransitPlanAnswer.Unreachable, onlyOver.plan(from, to, TransitTimeChoice(), null))
            assertEquals(TransitTripRunAnswer.Unreachable, onlyOver.trip("hanzomon-1"))
        }
}
