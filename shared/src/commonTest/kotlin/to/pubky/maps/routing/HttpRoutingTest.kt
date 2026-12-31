package to.pubky.maps.routing

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.plugins.UserAgent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.Fixtures
import to.pubky.maps.search.searchUserAgent
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HttpRoutingTest {
    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val requests = ArrayList<String>()
    private val times = ArrayList<Long>()
    private val from = GeoPoint(47.3779, 8.5403)
    private val to = GeoPoint(47.3702, 8.5486)

    /** Serves by host: "ok" answers the Zürich route, the others as named. */
    private fun TestScope.routing(
        servers: List<String>,
        behaviour: (host: String) -> String = { "ok" },
    ): HttpRouting {
        val engine =
            MockEngine { request ->
                requests += "${request.method.value} ${request.url} ${request.headers[HttpHeaders.UserAgent]}"
                times += currentTime
                when (behaviour(request.url.host)) {
                    "ok" -> {
                        respond(Fixtures.read("hauptbahnhof-kunsthaus.valhalla.json"), HttpStatusCode.OK, json)
                    }

                    "far" -> {
                        respond("""{"error_code":154,"error":"too far","status_code":400}""", HttpStatusCode.BadRequest, json)
                    }

                    "bad100" -> {
                        respond(
                            """{"error_code":100,"error":"Failed to parse json request","status_code":400}""",
                            HttpStatusCode.BadRequest,
                            json,
                        )
                    }

                    "bad422" -> {
                        respond(
                            """{"error_code":422,"error":"Failed to parse intermediate request","status_code":400}""",
                            HttpStatusCode.BadRequest,
                            json,
                        )
                    }

                    "400html" -> {
                        respond("<html>bad</html>", HttpStatusCode.BadRequest)
                    }

                    "500" -> {
                        respondError(HttpStatusCode.InternalServerError)
                    }

                    else -> {
                        throw okio.IOException("connection refused")
                    }
                }
            }
        val client = HttpClient(engine) { install(UserAgent) { agent = searchUserAgent("1.2.3") } }
        return HttpRouting(client, { servers }, timeSource = testScheduler.timeSource)
    }

    @Test
    fun aRouteIsPostedToTheFirstServerWithTheAppsUserAgent() =
        runTest {
            val answer = routing(listOf("https://valhalla.test")).route(from, to, TravelMode.Car)
            val found = assertIs<RouteAnswer.Found>(answer)
            assertEquals("https://valhalla.test", found.server)
            assertEquals(94, found.route.points.size)
            assertEquals(listOf("${HttpMethod.Post.value} https://valhalla.test/route PubkyMaps/1.2.3"), requests)
        }

    @Test
    fun aFailingServerHandsOverToTheNext() =
        runTest {
            val r =
                routing(listOf("https://down.test", "https://broken.test", "https://up.test")) {
                    if (it ==
                        "up.test"
                    ) {
                        "ok"
                    } else if (it == "broken.test") {
                        "500"
                    } else {
                        "down"
                    }
                }
            val found = assertIs<RouteAnswer.Found>(r.route(from, to, TravelMode.Walk))
            assertEquals("https://up.test", found.server)
            assertEquals(3, requests.size)
        }

    @Test
    fun aRefusingServerHandsOverAndItsRefusalIsTheAnswerWhenNoneFindsARoute() =
        runTest {
            // A server with a shorter limit or a smaller region than the next.
            val r = routing(listOf("https://a.test", "https://b.test")) { if (it == "a.test") "far" else "ok" }
            assertIs<RouteAnswer.Found>(r.route(from, to, TravelMode.Walk))
            assertEquals(2, requests.size)
            val alone = routing(listOf("https://a.test", "https://down.test")) { if (it == "a.test") "far" else "down" }
            assertEquals(RouteAnswer.NoRoute(NoRouteReason.TooFar), alone.route(from, to, TravelMode.Walk))
        }

    @Test
    fun aBadRequestWithoutAValhallaErrorIsAFailingServer() =
        runTest {
            val r = routing(listOf("https://proxy.test", "https://b.test")) { if (it == "proxy.test") "400html" else "ok" }
            assertIs<RouteAnswer.Found>(r.route(from, to, TravelMode.Car))
            assertEquals(2, requests.size)
        }

    @Test
    fun aValhallaRequestErrorCodeIsAFailingServerNotNotConnected() =
        runTest {
            val handedOver =
                routing(listOf("https://bad100.test", "https://b.test")) {
                    if (it == "bad100.test") "bad100" else "ok"
                }
            val found = assertIs<RouteAnswer.Found>(handedOver.route(from, to, TravelMode.Car))
            assertEquals("https://b.test", found.server)
            assertEquals(2, requests.size)

            val allFailed =
                routing(listOf("https://bad100.test", "https://bad422.test")) {
                    if (it == "bad100.test") "bad100" else "bad422"
                }
            assertEquals(RouteAnswer.Unreachable, allFailed.route(from, to, TravelMode.Car))
            assertEquals(
                OptimizedRouteAnswer.Unreachable,
                allFailed.optimizeRoute(listOf(from, GeoPoint(47.374, 8.544), to), TravelMode.Car),
            )

            val thenRefused =
                routing(listOf("https://bad422.test", "https://far.test")) {
                    if (it == "bad422.test") "bad422" else "far"
                }
            assertEquals(RouteAnswer.NoRoute(NoRouteReason.TooFar), thenRefused.route(from, to, TravelMode.Walk))
        }

    @Test
    fun noServerAnsweringIsUnreachable() =
        runTest {
            val r = routing(listOf("https://a.test", "https://b.test")) { "down" }
            assertEquals(RouteAnswer.Unreachable, r.route(from, to, TravelMode.Car))
        }

    @Test
    fun requestsUseTheConfiguredDistanceUnits() =
        runTest {
            var activeUnit = DistanceUnit.MilesFeet
            val sentUnits = ArrayList<String>()
            val engine =
                MockEngine { request ->
                    val text = (request.body as TextContent).text
                    sentUnits +=
                        Json
                            .parseToJsonElement(text)
                            .jsonObject["units"]!!
                            .jsonPrimitive.content
                    respond(Fixtures.read("hauptbahnhof-kunsthaus.valhalla.json"), HttpStatusCode.OK, json)
                }
            val client = HttpClient(engine) { install(UserAgent) { agent = searchUserAgent("1.2.3") } }
            val r = HttpRouting(client, { listOf("https://valhalla.test") }, timeSource = testScheduler.timeSource, units = { activeUnit })

            r.route(from, to, TravelMode.Car)
            activeUnit = DistanceUnit.Kilometres
            r.route(from, to, TravelMode.Bike)
            assertEquals(listOf("miles", "kilometers"), sentUnits)
        }

    @Test
    fun requestsToOneServerAreASecondApart() =
        runTest {
            val r = routing(listOf("https://valhalla.test"))
            r.route(from, to, TravelMode.Car)
            r.route(from, to, TravelMode.Bike)
            r.route(from, to, TravelMode.Walk)
            assertEquals(listOf(0L, 1_000L, 2_000L), times)
        }

    @Test
    fun detourSecondsUsesValhallaMatrixAndRespectsOneSecondSpacing() =
        runTest {
            val candA = GeoPoint(47.3750, 8.5430)
            val candB = GeoPoint(47.3730, 8.5450)
            val candUnreachable = GeoPoint(47.3800, 8.5500)
            var matrixCall = 0
            val engine =
                MockEngine { request ->
                    requests += "${request.method.value} ${request.url}"
                    times += currentTime
                    matrixCall += 1
                    val payload =
                        if (matrixCall == 1) {
                            """{"sources_to_targets":[[{"time":300.0},{"time":120.0},{"time":180.0},{"time":null}]]}"""
                        } else {
                            """{"sources_to_targets":[[{"time":420.0}],[{"time":240.0}],[{"time":null}]]}"""
                        }
                    respond(payload, HttpStatusCode.OK, json)
                }
            val client = HttpClient(engine) { install(UserAgent) { agent = searchUserAgent("1.2.3") } }
            val r = HttpRouting(client, { listOf("https://valhalla.test") }, timeSource = testScheduler.timeSource)
            val detours = r.detourSeconds(from, to, listOf(candA, candB, candUnreachable), TravelMode.Car)
            // candA: 120 + 420 - 300 = 240 s; candB: 180 + 240 - 300 = 120 s; candUnreachable: null
            assertEquals(listOf(240.0, 120.0, null), detours)
            assertEquals(listOf(0L, 1_000L), times)
            assertEquals(
                listOf(
                    "POST https://valhalla.test/sources_to_targets",
                    "POST https://valhalla.test/sources_to_targets",
                ),
                requests,
            )
        }

    @Test
    fun detourSecondsFallsBackToRouteWhenMatrixIsNotSupported() =
        runTest {
            val cand = GeoPoint(47.3750, 8.5430)
            val engine =
                MockEngine { request ->
                    requests += "${request.method.value} ${request.url}"
                    times += currentTime
                    if (request.url.encodedPath.endsWith("/sources_to_targets")) {
                        respondError(HttpStatusCode.NotFound)
                    } else {
                        respond(Fixtures.read("hauptbahnhof-kunsthaus.valhalla.json"), HttpStatusCode.OK, json)
                    }
                }
            val client = HttpClient(engine) { install(UserAgent) { agent = searchUserAgent("1.2.3") } }
            val r = HttpRouting(client, { listOf("https://valhalla.test") }, timeSource = testScheduler.timeSource)
            val detours = r.detourSeconds(from, to, listOf(cand), TravelMode.Car)
            assertEquals(1, detours.size)
            assertEquals(0.0, detours.single() ?: -1.0, 0.01)
            assertEquals(listOf(0L, 1_000L, 2_000L), times)
        }

    @Test
    fun detourSecondsTriesLaterServerMatrixBeforeRouteFallbackAndHandlesBadRequest() =
        runTest {
            val cand = GeoPoint(47.3750, 8.5430)
            var secondCalls = 0
            val engine =
                MockEngine { request ->
                    requests += "${request.method.value} ${request.url}"
                    if (request.url.host == "a.test") {
                        respondError(HttpStatusCode.NotFound)
                    } else {
                        secondCalls += 1
                        val payload =
                            if (secondCalls == 1) {
                                """{"sources_to_targets":[[{"time":200.0},{"time":150.0}]]}"""
                            } else {
                                """{"sources_to_targets":[[{"time":170.0}]]}"""
                            }
                        respond(payload, HttpStatusCode.OK, json)
                    }
                }
            val client = HttpClient(engine) { install(UserAgent) { agent = searchUserAgent("1.2.3") } }
            val r = HttpRouting(client, { listOf("https://a.test", "https://b.test") }, timeSource = testScheduler.timeSource)
            val detours = r.detourSeconds(from, to, listOf(cand), TravelMode.Car)
            assertEquals(listOf(120.0), detours)
            assertEquals(
                listOf(
                    "POST https://a.test/sources_to_targets",
                    "POST https://b.test/sources_to_targets",
                    "POST https://b.test/sources_to_targets",
                ),
                requests,
            )

            // HTTP 400 on /sources_to_targets falls back to /route too.
            requests.clear()
            val badRequestEngine =
                MockEngine { request ->
                    requests += "${request.method.value} ${request.url}"
                    if (request.url.encodedPath.endsWith("/sources_to_targets")) {
                        respondError(HttpStatusCode.BadRequest)
                    } else {
                        respond(Fixtures.read("hauptbahnhof-kunsthaus.valhalla.json"), HttpStatusCode.OK, json)
                    }
                }
            val r400 = HttpRouting(HttpClient(badRequestEngine), { listOf("https://a.test") }, timeSource = testScheduler.timeSource)
            val fallbackDetours = r400.detourSeconds(from, to, listOf(cand), TravelMode.Car)
            assertEquals(0.0, fallbackDetours.single() ?: -1.0, 0.01)
            assertTrue(requests.any { it.endsWith("/route") })
        }

    @Test
    fun optimizeRoutePostsOptimizedRouteReordersStopsAndRespectsSpacing() =
        runTest {
            val stopA = GeoPoint(47.375, 8.543)
            val stopB = GeoPoint(47.373, 8.546)
            val stopC = GeoPoint(47.371, 8.547)
            val times = ArrayList<Long>()
            var calls = 0
            val engine =
                MockEngine { request ->
                    requests += "${request.method.value} ${request.url}"
                    times += testScheduler.currentTime
                    calls += 1
                    if (calls == 1) {
                        respondError(HttpStatusCode.ServiceUnavailable)
                    } else {
                        val resp =
                            """{"trip":{"locations":[{"original_index":0},{"original_index":3},""" +
                                """{"original_index":1},{"original_index":2},{"original_index":4}],""" +
                                """"legs":[{"shape":"_p~iF~ps|U_ulLnnqC","summary":{"time":60.0,"length":1.0}}],""" +
                                """"summary":{"time":60.0,"length":1.0}}}"""
                        respond(resp, HttpStatusCode.OK, json)
                    }
                }
            val client = HttpClient(engine) { install(UserAgent) { agent = searchUserAgent("1.2.3") } }
            val r = HttpRouting(client, { listOf("https://a.test", "https://b.test") }, timeSource = testScheduler.timeSource)
            val answer = r.optimizeRoute(listOf(from, stopA, stopB, stopC, to), TravelMode.Bike)
            val found = answer as OptimizedRouteAnswer.Found
            assertEquals("https://b.test", found.server)
            assertEquals(listOf(2, 0, 1), found.orderedStopIndices)
            assertEquals(
                listOf("POST https://a.test/optimized_route", "POST https://b.test/optimized_route"),
                requests,
            )
            // First call to each server runs without waiting; repeat call on same server waits 1 s.
            r.optimizeRoute(listOf(from, stopA, stopB, stopC, to), TravelMode.Bike)
            assertEquals(1_000L, times.last() - times[1])
        }

    @Test
    fun optimizeRouteReturnsNoRouteOn400AndUnreachableOnNetworkError() =
        runTest {
            val badClient =
                HttpClient(
                    MockEngine {
                        respond(
                            """{"error_code":171,"error":"No suitable edges near location","status_code":400}""",
                            HttpStatusCode.BadRequest,
                            json,
                        )
                    },
                )
            val noRouteRouting = HttpRouting(badClient, { listOf("https://a.test") }, timeSource = testScheduler.timeSource)
            assertEquals(
                OptimizedRouteAnswer.NoRoute(NoRouteReason.NoRoadNear),
                noRouteRouting.optimizeRoute(listOf(from, GeoPoint(47.375, 8.543), to), TravelMode.Car),
            )

            val failingClient = HttpClient(MockEngine { throw kotlinx.io.IOException("offline") })
            val unreachableRouting = HttpRouting(failingClient, { listOf("https://a.test") }, timeSource = testScheduler.timeSource)
            assertEquals(
                OptimizedRouteAnswer.Unreachable,
                unreachableRouting.optimizeRoute(listOf(from, GeoPoint(47.375, 8.543), to), TravelMode.Car),
            )
        }

    @Test
    fun vehicleLimitsArePostedAndRefusedLowBridgeNeverFallsBackWithoutLimits() =
        runTest {
            val tallVehicle = VehicleProfile(heightMeters = 3.2, avoidTolls = true)
            val postedBodies = ArrayList<String>()
            val engine =
                MockEngine { request ->
                    postedBodies += (request.body as TextContent).text
                    respond(
                        """{"error_code":442,"error":"No path could be found for input","status_code":400}""",
                        HttpStatusCode.BadRequest,
                        json,
                    )
                }
            val client = HttpClient(engine) { install(UserAgent) { agent = searchUserAgent("1.2.3") } }
            val r =
                HttpRouting(client, { listOf("https://valhalla.test") }, timeSource = testScheduler.timeSource, vehicle = { tallVehicle })
            val answer = r.route(listOf(from, to), TravelMode.Car, tallVehicle)
            assertEquals(RouteAnswer.NoRoute(NoRouteReason.NotConnected), answer)
            assertEquals(1, postedBodies.size)
            assertTrue("costing_options" in postedBodies.single())
            assertTrue("\"height\":3.2" in postedBodies.single())
            assertTrue("\"use_tolls\":0.0" in postedBodies.single())

            // Server 500 or malformed error also must never silently retry without vehicle limits.
            val errBodies = ArrayList<String>()
            val errClient =
                HttpClient(
                    MockEngine { request ->
                        errBodies += (request.body as TextContent).text
                        respondError(HttpStatusCode.InternalServerError)
                    },
                )
            val errRouting = HttpRouting(errClient, { listOf("https://valhalla.test") }, timeSource = testScheduler.timeSource)
            assertEquals(
                RouteAnswer.Unreachable,
                errRouting.route(listOf(from, to), TravelMode.Car, tallVehicle),
            )
            assertEquals(1, errBodies.size)
            assertTrue("costing_options" in errBodies.single())

            // optimizeRoute also sends car vehicle options and refuses without silent retry.
            val optBodies = ArrayList<String>()
            val optClient =
                HttpClient(
                    MockEngine { request ->
                        optBodies += (request.body as TextContent).text
                        respond(
                            """{"error_code":442,"error":"No path could be found for input","status_code":400}""",
                            HttpStatusCode.BadRequest,
                            json,
                        )
                    },
                )
            val optRouting = HttpRouting(optClient, { listOf("https://valhalla.test") }, timeSource = testScheduler.timeSource)
            assertEquals(
                OptimizedRouteAnswer.NoRoute(NoRouteReason.NotConnected),
                optRouting.optimizeRoute(listOf(from, GeoPoint(47.375, 8.543), to), TravelMode.Car, tallVehicle),
            )
            assertEquals(1, optBodies.size)
            assertTrue("\"height\":3.2" in optBodies.single())
        }

    @Test
    fun traceAttributesUsesSingleServerRespectsSpacingAndReturnsNullOnErrorsWithoutPoisoningFallback() =
        runTest {
            val traceHosts = ArrayList<String>()
            val tracePaths = ArrayList<String>()
            val traceTimes = ArrayList<Long>()
            val traceBodies = ArrayList<String>()
            var traceMode = "ok"
            val engine =
                MockEngine { request ->
                    traceHosts += request.url.host
                    tracePaths += request.url.encodedPath
                    traceTimes += currentTime
                    traceBodies += (request.body as TextContent).text
                    if (request.url.encodedPath.endsWith("/route")) {
                        respond(Fixtures.read("hauptbahnhof-kunsthaus.valhalla.json"), HttpStatusCode.OK, json)
                    } else {
                        when (traceMode) {
                            "ok" -> {
                                respond(
                                    """{"units":"kilometers","admins":[{"country_code":"CH"}],""" +
                                        """"edges":[{"toll":true,"length":1.0,"begin_shape_index":0,""" +
                                        """"end_shape_index":1,"end_node":{"admin_index":0}}]}""",
                                    HttpStatusCode.OK,
                                    json,
                                )
                            }

                            "443" -> {
                                respond(
                                    """{"error_code":443,"error":"Cannot find edges within edge_walk tolerances","status_code":400}""",
                                    HttpStatusCode.BadRequest,
                                    json,
                                )
                            }

                            "500" -> {
                                respondError(HttpStatusCode.InternalServerError)
                            }

                            else -> {
                                throw kotlinx.io.IOException("network down")
                            }
                        }
                    }
                }
            val client = HttpClient(engine) { install(UserAgent) { agent = searchUserAgent("1.2.3") } }
            val routing = HttpRouting(client, { listOf("https://b.test", "https://a.test") }, timeSource = testScheduler.timeSource)

            val routeAnswer = assertIs<RouteAnswer.Found>(routing.route(listOf(from, to), TravelMode.Car))
            assertEquals("https://b.test", routeAnswer.server)

            // Same-server trace respects 1s pacing and posts edge_walk request.
            val okJson = routing.traceAttributes("https://b.test", "encoded~1")
            assertTrue(okJson != null && "\"country_code\":\"CH\"" in okJson)
            assertEquals(1_000L, traceTimes.last())
            val reqJson = Json.parseToJsonElement(traceBodies.last()).jsonObject
            assertEquals("edge_walk", reqJson["shape_match"]!!.jsonPrimitive.content)

            // Errors (443, 500, network failure) return null, never fail over to another server, and never cool down b.test.
            for (mode in listOf("443", "500", "io")) {
                traceMode = mode
                assertNull(routing.traceAttributes("https://b.test", "encoded~err"))
            }
            assertEquals(listOf("b.test", "b.test", "b.test", "b.test", "b.test"), traceHosts)
            assertEquals(
                listOf("/route", "/trace_attributes", "/trace_attributes", "/trace_attributes", "/trace_attributes"),
                tracePaths,
            )
            assertEquals(listOf(0L, 1_000L, 2_000L, 3_000L, 4_000L), traceTimes)

            // Subsequent route still uses https://b.test first rather than skipping it on fallback cooldown.
            val nextRoute = assertIs<RouteAnswer.Found>(routing.route(listOf(from, to), TravelMode.Car))
            assertEquals("https://b.test", nextRoute.server)
        }

    @Test
    fun oversizedPolylineAnswerCountsAsUnreachableAndHandsOverToNextServer() =
        runTest {
            val twoLegsOverLimit =
                """{"trip":{"locations":[{"original_index":0},{"original_index":1},{"original_index":2}],""" +
                    """"legs":[{"shape":"${"??".repeat(
                        300_000,
                    )}"},{"shape":"${"??".repeat(200_001)}"}],"summary":{"time":60.0,"length":1.0}}}"""
            val client =
                HttpClient(
                    MockEngine { request ->
                        requests += "${request.method.value} ${request.url.host}${request.url.encodedPath}"
                        if (request.url.host == "over.test") {
                            respond(twoLegsOverLimit, HttpStatusCode.OK, json)
                        } else {
                            respond(Fixtures.read("hauptbahnhof-kunsthaus.valhalla.json"), HttpStatusCode.OK, json)
                        }
                    },
                )
            val fallbackRouting =
                HttpRouting(client, { listOf("https://over.test", "https://ok.test") }, timeSource = testScheduler.timeSource)
            val found = assertIs<RouteAnswer.Found>(fallbackRouting.route(from, to, TravelMode.Car))
            assertEquals("https://ok.test", found.server)
            assertEquals(listOf("POST over.test/route", "POST ok.test/route"), requests)

            val onlyOver = HttpRouting(client, { listOf("https://over.test") }, timeSource = testScheduler.timeSource)
            assertEquals(RouteAnswer.Unreachable, onlyOver.route(from, to, TravelMode.Car))
            assertEquals(
                OptimizedRouteAnswer.Unreachable,
                onlyOver.optimizeRoute(listOf(from, GeoPoint(47.375, 8.543), to), TravelMode.Car),
            )
        }

    @Test
    fun baselineRoutePostsWithoutAvoidFlagsPreservesDimensionsRespectsSpacingAndPrefersRouteServer() =
        runTest {
            val postedBodies = ArrayList<String>()
            val postedHosts = ArrayList<String>()
            val postTimes = ArrayList<Long>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        postTimes += testScheduler.currentTime
                        postedHosts += request.url.host
                        postedBodies += (request.body as TextContent).text
                        respond(Fixtures.read("hauptbahnhof-kunsthaus.valhalla.json"), HttpStatusCode.OK, json)
                    },
                )
            val activeVehicle = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 3.2, avoidTolls = true, avoidMotorways = true)
            val routing =
                HttpRouting(
                    client,
                    { listOf("https://a.test", "https://b.test") },
                    timeSource = testScheduler.timeSource,
                )
            val baselineClient = assertIs<AvoidBaselineRouting>(routing)

            assertIs<RouteAnswer.Found>(routing.route(listOf(from, to), TravelMode.Car, activeVehicle))
            assertIs<RouteAnswer.Found>(
                baselineClient.baselineRoute(listOf(from, to), activeVehicle.withoutAvoidsForRouting(), "https://b.test"),
            )
            assertIs<RouteAnswer.Found>(
                baselineClient.baselineRoute(listOf(from, to), activeVehicle.withoutAvoidsForRouting(), "https://b.test"),
            )

            assertEquals(3, postedBodies.size)
            assertEquals(listOf("a.test", "b.test", "b.test"), postedHosts)
            assertEquals(listOf(0L, 0L, 1_000L), postTimes)
            assertTrue("\"use_tolls\":0.0" in postedBodies[0])
            assertTrue("\"height\":3.2" in postedBodies[1])
            assertTrue("use_tolls" !in postedBodies[1])
            assertTrue("use_ferry" !in postedBodies[1])
            assertTrue("use_highways" !in postedBodies[1])
        }

    @Test
    fun baselineRouteAsksOnlyPreferredServerAndNeverFallsBackOnFailureOrRemoval() =
        runTest {
            val postedHosts = ArrayList<String>()
            var bStatus = HttpStatusCode.InternalServerError
            var bBody = ""
            var currentServers = listOf("https://a.test", "https://b.test")
            val client =
                HttpClient(
                    MockEngine { request ->
                        postedHosts += request.url.host
                        when (request.url.host) {
                            "b.test" -> respond(bBody, bStatus, json)
                            else -> respond(Fixtures.read("hauptbahnhof-kunsthaus.valhalla.json"), HttpStatusCode.OK, json)
                        }
                    },
                )
            val routing =
                HttpRouting(
                    client,
                    { currentServers },
                    timeSource = testScheduler.timeSource,
                )
            val baselineClient = assertIs<AvoidBaselineRouting>(routing)

            assertEquals(
                RouteAnswer.Unreachable,
                baselineClient.baselineRoute(listOf(from, to), VehicleProfile.Default, "https://b.test"),
            )
            assertEquals(listOf("b.test"), postedHosts)

            postedHosts.clear()
            bStatus = HttpStatusCode.BadRequest
            bBody = """{"error_code":171,"error":"No suitable edges near location"}"""
            assertEquals(
                RouteAnswer.NoRoute(NoRouteReason.NoRoadNear),
                baselineClient.baselineRoute(listOf(from, to), VehicleProfile.Default, "https://b.test"),
            )
            assertEquals(listOf("b.test"), postedHosts)

            postedHosts.clear()
            currentServers = listOf("https://a.test")
            assertEquals(
                RouteAnswer.Unreachable,
                baselineClient.baselineRoute(listOf(from, to), VehicleProfile.Default, "https://b.test"),
            )
            assertTrue(postedHosts.isEmpty())

            // Null preferredServer still falls back across configured servers.
            postedHosts.clear()
            currentServers = listOf("https://b.test", "https://a.test")
            bStatus = HttpStatusCode.InternalServerError
            bBody = ""
            val fallbackFound =
                assertIs<RouteAnswer.Found>(
                    baselineClient.baselineRoute(listOf(from, to), VehicleProfile.Default, null),
                )
            assertEquals("https://a.test", fallbackFound.server)
            assertEquals(listOf("b.test", "a.test"), postedHosts)

            // 429 on preferredServer cools down that server without falling back to another server.
            postedHosts.clear()
            bStatus = HttpStatusCode.TooManyRequests
            assertEquals(
                RouteAnswer.Unreachable,
                baselineClient.baselineRoute(listOf(from, to), VehicleProfile.Default, "https://b.test"),
            )
            assertEquals(listOf("b.test"), postedHosts)
            postedHosts.clear()
            assertEquals(
                RouteAnswer.Unreachable,
                baselineClient.baselineRoute(listOf(from, to), VehicleProfile.Default, "https://b.test"),
            )
            assertTrue(postedHosts.isEmpty())
        }

    @Test
    fun routeWithAlternativesRequestsAlternatesForTwoPointsAndOmitsForStops() =
        runTest {
            val postedBodies = ArrayList<String>()
            val bodyWithAlternates =
                """{"trip":{"legs":[{"shape":"_p~iF~ps|U_ulLnnqC","summary":{"time":2700.0,"length":35.0,"has_highway":true}}],""" +
                    """"summary":{"time":2700.0,"length":35.0,"has_highway":true}},""" +
                    """"alternates":[{"trip":{"legs":[{"shape":"_p~iF~ps|U~abL_caG",""" +
                    """"summary":{"time":3300.0,"length":39.0,"has_highway":false}}],""" +
                    """"summary":{"time":3300.0,"length":39.0,"has_highway":false}}}]}"""
            val client =
                HttpClient(
                    MockEngine { request ->
                        postedBodies += (request.body as TextContent).text
                        respond(bodyWithAlternates, HttpStatusCode.OK, json)
                    },
                )
            val routing = HttpRouting(client, { listOf("https://v.test") }, timeSource = testScheduler.timeSource)
            val altClient = assertIs<AlternativeRouting>(routing)

            val twoPoints =
                assertIs<RouteAnswer.Found>(
                    altClient.routeWithAlternatives(listOf(from, to), TravelMode.Car, VehicleProfile.Default),
                )
            assertEquals(1, twoPoints.alternatives.size)
            assertEquals(
                2,
                Json
                    .parseToJsonElement(postedBodies[0])
                    .jsonObject["alternates"]!!
                    .jsonPrimitive.content
                    .toInt(),
            )

            val threePoints =
                assertIs<RouteAnswer.Found>(
                    altClient.routeWithAlternatives(
                        listOf(from, GeoPoint(47.374, 8.544), to),
                        TravelMode.Car,
                        VehicleProfile.Default,
                    ),
                )
            assertEquals(emptyList(), threePoints.alternatives)
            assertNull(Json.parseToJsonElement(postedBodies[1]).jsonObject["alternates"])
        }

    @Test
    fun routeWithAlternativesRetriesWithoutAlternatesOn400WithoutNoRouteCodeAndRemembersServer() =
        runTest {
            val postedBodies = ArrayList<String>()
            val okBody = Fixtures.read("hauptbahnhof-kunsthaus.valhalla.json")
            val client =
                HttpClient(
                    MockEngine { request ->
                        val body = (request.body as TextContent).text
                        postedBodies += body
                        val hasAlternates = Json.parseToJsonElement(body).jsonObject["alternates"] != null
                        when {
                            request.url.host == "noroad.test" -> {
                                respond(
                                    """{"error_code":171,"error":"No suitable edges near location"}""",
                                    HttpStatusCode.BadRequest,
                                    json,
                                )
                            }

                            request.url.host == "err163.test" && hasAlternates -> {
                                respond(
                                    """{"error_code":163,"error":"Exceeded max alternates"}""",
                                    HttpStatusCode.BadRequest,
                                    json,
                                )
                            }

                            hasAlternates -> {
                                respond("Bad Request", HttpStatusCode.BadRequest)
                            }

                            else -> {
                                respond(okBody, HttpStatusCode.OK, json)
                            }
                        }
                    },
                )

            // 1. Server returns HTTP 400 without a code -> retries without alternates via waitTurn -> returns main route.
            val routing = HttpRouting(client, { listOf("https://noalt.test") }, timeSource = testScheduler.timeSource)
            val first =
                assertIs<RouteAnswer.Found>(
                    routing.routeWithAlternatives(listOf(from, to), TravelMode.Car, VehicleProfile.Default),
                )
            assertEquals("https://noalt.test", first.server)
            assertEquals(emptyList(), first.alternatives)
            assertEquals(2, postedBodies.size)
            assertEquals(
                2,
                Json
                    .parseToJsonElement(postedBodies[0])
                    .jsonObject["alternates"]!!
                    .jsonPrimitive.content
                    .toInt(),
            )
            assertNull(Json.parseToJsonElement(postedBodies[1]).jsonObject["alternates"])

            // 2. Subsequent route to the same server omits alternates immediately (only 1 request).
            val second =
                assertIs<RouteAnswer.Found>(
                    routing.routeWithAlternatives(listOf(from, to), TravelMode.Car, VehicleProfile.Default),
                )
            assertEquals("https://noalt.test", second.server)
            assertEquals(3, postedBodies.size)
            assertNull(Json.parseToJsonElement(postedBodies[2]).jsonObject["alternates"])

            // 3. Valhalla 163 ("Exceeded max alternates") also retries without alternates and remembers the server.
            postedBodies.clear()
            val routing163 = HttpRouting(client, { listOf("https://err163.test") }, timeSource = testScheduler.timeSource)
            assertIs<RouteAnswer.Found>(routing163.routeWithAlternatives(listOf(from, to), TravelMode.Car, VehicleProfile.Default))
            assertEquals(2, postedBodies.size)
            assertNull(Json.parseToJsonElement(postedBodies[1]).jsonObject["alternates"])
            assertIs<RouteAnswer.Found>(routing163.routeWithAlternatives(listOf(from, to), TravelMode.Car, VehicleProfile.Default))
            assertEquals(3, postedBodies.size)
            assertNull(Json.parseToJsonElement(postedBodies[2]).jsonObject["alternates"])

            // 4. Known no-route code (171) does not retry without alternates.
            postedBodies.clear()
            val noRoadRouting = HttpRouting(client, { listOf("https://noroad.test") }, timeSource = testScheduler.timeSource)
            assertEquals(
                RouteAnswer.NoRoute(NoRouteReason.NoRoadNear),
                noRoadRouting.routeWithAlternatives(listOf(from, to), TravelMode.Car, VehicleProfile.Default),
            )
            assertEquals(1, postedBodies.size)
        }

    @Test
    fun unrelated400OrServerFailureOnRetryDoesNotDisableAlternatesWhileNoRouteRefusalDoes() =
        runTest {
            val bodyWithAlternates =
                """{"trip":{"legs":[{"shape":"_p~iF~ps|U_ulLnnqC","summary":{"time":2700.0,"length":35.0,"has_highway":true}}],""" +
                    """"summary":{"time":2700.0,"length":35.0,"has_highway":true}},""" +
                    """"alternates":[{"trip":{"legs":[{"shape":"_p~iF~ps|U~abL_caG",""" +
                    """"summary":{"time":3300.0,"length":39.0,"has_highway":false}}],""" +
                    """"summary":{"time":3300.0,"length":39.0,"has_highway":false}}}]}"""
            val okBody = Fixtures.read("hauptbahnhof-kunsthaus.valhalla.json")

            // 1. Both requests fail with an unrelated 400 (no no-route code) -> alternates stay enabled.
            val postedBodies = ArrayList<String>()
            var failMode: String? = "400"
            val client =
                HttpClient(
                    MockEngine { request ->
                        val body = (request.body as TextContent).text
                        postedBodies += body
                        val hasAlternates = Json.parseToJsonElement(body).jsonObject["alternates"] != null
                        when (failMode) {
                            "400" -> {
                                respond(
                                    """{"error_code":100,"error":"Failed to parse json request"}""",
                                    HttpStatusCode.BadRequest,
                                    json,
                                )
                            }

                            "400-then-500" -> {
                                if (hasAlternates) {
                                    respond("Bad Request", HttpStatusCode.BadRequest)
                                } else {
                                    respondError(HttpStatusCode.InternalServerError)
                                }
                            }

                            "400-then-corrupt-200" -> {
                                if (hasAlternates) {
                                    respond("Bad Request", HttpStatusCode.BadRequest)
                                } else {
                                    respond("not-json", HttpStatusCode.OK, json)
                                }
                            }

                            "163-then-171" -> {
                                if (hasAlternates) {
                                    respond(
                                        """{"error_code":163,"error":"Exceeded max alternates"}""",
                                        HttpStatusCode.BadRequest,
                                        json,
                                    )
                                } else {
                                    respond(
                                        """{"error_code":171,"error":"No suitable edges near location"}""",
                                        HttpStatusCode.BadRequest,
                                        json,
                                    )
                                }
                            }

                            else -> {
                                if (hasAlternates) {
                                    respond(bodyWithAlternates, HttpStatusCode.OK, json)
                                } else {
                                    respond(okBody, HttpStatusCode.OK, json)
                                }
                            }
                        }
                    },
                )

            val routing400 = HttpRouting(client, { listOf("https://flaky.test") }, timeSource = testScheduler.timeSource)
            assertEquals(
                RouteAnswer.Unreachable,
                routing400.routeWithAlternatives(listOf(from, to), TravelMode.Car, VehicleProfile.Default),
            )
            assertEquals(2, postedBodies.size)
            failMode = null
            val recovered400 =
                assertIs<RouteAnswer.Found>(
                    routing400.routeWithAlternatives(listOf(from, to), TravelMode.Car, VehicleProfile.Default),
                )
            assertEquals(1, recovered400.alternatives.size)
            assertEquals(
                2,
                Json
                    .parseToJsonElement(postedBodies[2])
                    .jsonObject["alternates"]!!
                    .jsonPrimitive.content
                    .toInt(),
            )

            // 2. First request returns 400 without no-route code, retry returns 500 -> alternates stay enabled.
            postedBodies.clear()
            failMode = "400-then-500"
            val routing500 = HttpRouting(client, { listOf("https://flaky500.test") }, timeSource = testScheduler.timeSource)
            assertEquals(
                RouteAnswer.Unreachable,
                routing500.routeWithAlternatives(listOf(from, to), TravelMode.Car, VehicleProfile.Default),
            )
            assertEquals(2, postedBodies.size)
            failMode = null
            val recovered500 =
                assertIs<RouteAnswer.Found>(
                    routing500.routeWithAlternatives(listOf(from, to), TravelMode.Car, VehicleProfile.Default),
                )
            assertEquals(1, recovered500.alternatives.size)

            // 3. First request returns 400 without no-route code, retry returns corrupt 200 -> alternates stay enabled.
            postedBodies.clear()
            failMode = "400-then-corrupt-200"
            val routingCorrupt = HttpRouting(client, { listOf("https://corrupt.test") }, timeSource = testScheduler.timeSource)
            assertEquals(
                RouteAnswer.Unreachable,
                routingCorrupt.routeWithAlternatives(listOf(from, to), TravelMode.Car, VehicleProfile.Default),
            )
            assertEquals(2, postedBodies.size)
            failMode = null
            val recoveredCorrupt =
                assertIs<RouteAnswer.Found>(
                    routingCorrupt.routeWithAlternatives(listOf(from, to), TravelMode.Car, VehicleProfile.Default),
                )
            assertEquals(1, recoveredCorrupt.alternatives.size)

            // 4. First request returns 163, retry returns known no-route code (171) -> server is remembered.
            postedBodies.clear()
            failMode = "163-then-171"
            val routingRefusal = HttpRouting(client, { listOf("https://refuse.test") }, timeSource = testScheduler.timeSource)
            assertEquals(
                RouteAnswer.NoRoute(NoRouteReason.NoRoadNear),
                routingRefusal.routeWithAlternatives(listOf(from, to), TravelMode.Car, VehicleProfile.Default),
            )
            assertEquals(2, postedBodies.size)
            failMode = null
            val afterRefusal =
                assertIs<RouteAnswer.Found>(
                    routingRefusal.routeWithAlternatives(listOf(from, to), TravelMode.Car, VehicleProfile.Default),
                )
            assertEquals(emptyList(), afterRefusal.alternatives)
            assertEquals(3, postedBodies.size)
            assertNull(Json.parseToJsonElement(postedBodies[2]).jsonObject["alternates"])

            // 5. Failover: a.test failing both requests with unrelated 400 hands over to b.test without disabling alternates on a.test.
            val serverHosts = ArrayList<String>()
            var aFails = true
            val failoverClient =
                HttpClient(
                    MockEngine { request ->
                        serverHosts += request.url.host
                        if (request.url.host == "a.test" && aFails) {
                            respond("Bad Request", HttpStatusCode.BadRequest)
                        } else {
                            respond(bodyWithAlternates, HttpStatusCode.OK, json)
                        }
                    },
                )
            val failoverRouting =
                HttpRouting(
                    failoverClient,
                    { listOf("https://a.test", "https://b.test") },
                    timeSource = testScheduler.timeSource,
                )
            val fromB =
                assertIs<RouteAnswer.Found>(
                    failoverRouting.routeWithAlternatives(listOf(from, to), TravelMode.Car, VehicleProfile.Default),
                )
            assertEquals("https://b.test", fromB.server)
            assertEquals(1, fromB.alternatives.size)
            assertEquals(listOf("a.test", "a.test", "b.test"), serverHosts)

            serverHosts.clear()
            aFails = false
            val recoveredA =
                assertIs<RouteAnswer.Found>(
                    failoverRouting.routeWithAlternatives(listOf(from, to), TravelMode.Car, VehicleProfile.Default),
                )
            assertEquals("https://a.test", recoveredA.server)
            assertEquals(1, recoveredA.alternatives.size)
            assertEquals(listOf("a.test"), serverHosts)
        }

    @Test
    fun traceRouteTriesMapSnapThenWalkOrSnapAndPreservesBreakStops() =
        runTest {
            val postedPaths = ArrayList<String>()
            val postedBodies = ArrayList<String>()
            val okBody =
                """{"trip":{"legs":[{"shape":"_p~iF~ps|U_ulLnnqC","summary":{"time":120.0,"length":1.5}}],""" +
                    """"summary":{"time":120.0,"length":1.5}},"alternates":[null,{}]}"""
            val client =
                HttpClient(
                    MockEngine { request ->
                        postedPaths += request.url.encodedPath
                        val bodyText = (request.body as TextContent).text
                        postedBodies += bodyText
                        val shapeMatch =
                            Json
                                .parseToJsonElement(bodyText)
                                .jsonObject["shape_match"]
                                ?.jsonPrimitive
                                ?.content
                        if (request.url.host == "a.test" && shapeMatch == "map_snap") {
                            respond("""{"error_code":442}""", HttpStatusCode.BadRequest, json)
                        } else {
                            respond(okBody, HttpStatusCode.OK, json)
                        }
                    },
                )
            val routing = HttpRouting(client, { listOf("https://a.test") }, timeSource = testScheduler.timeSource)
            val mid = GeoPoint(47.374, 8.544)
            val pts = listOf(from, mid, GeoPoint(47.376, 8.546), to)
            val found = assertIs<RouteAnswer.Found>(routing.traceRoute(pts, TravelMode.Walk, stopIndices = setOf(1)))
            assertEquals("https://a.test", found.server)
            assertEquals(listOf("/trace_route", "/trace_route"), postedPaths)

            val firstJson = Json.parseToJsonElement(postedBodies[0]).jsonObject
            val secondJson = Json.parseToJsonElement(postedBodies[1]).jsonObject
            assertEquals("map_snap", firstJson["shape_match"]?.jsonPrimitive?.content)
            assertEquals("walk_or_snap", secondJson["shape_match"]?.jsonPrimitive?.content)
            val shape = firstJson["shape"]!!.jsonArray
            assertEquals("break", shape[0].jsonObject["type"]?.jsonPrimitive?.content)
            assertEquals("break", shape[1].jsonObject["type"]?.jsonPrimitive?.content)
            assertEquals("via", shape[2].jsonObject["type"]?.jsonPrimitive?.content)
            assertEquals("break", shape[3].jsonObject["type"]?.jsonPrimitive?.content)
        }

    @Test
    fun traceRoute10kPointsWithoutStopsSendsEncodedPolylineOnceOffMainThread() =
        runTest {
            val delegate = StandardTestDispatcher(testScheduler)
            var workDispatches = 0
            val trackingWork =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        workDispatches += 1
                        delegate.dispatch(context, block)
                    }
                }
            val postedBodies = ArrayList<String>()
            val workAtPost = ArrayList<Int>()
            val okBody =
                """{"trip":{"legs":[{"shape":"_p~iF~ps|U_ulLnnqC","summary":{"time":120.0,"length":1.5}}],""" +
                    """"summary":{"time":120.0,"length":1.5}},"alternates":[null,{}]}"""
            val client =
                HttpClient(
                    MockEngine { request ->
                        workAtPost += workDispatches
                        postedBodies += (request.body as TextContent).text
                        respond(okBody, HttpStatusCode.OK, json)
                    },
                )
            val routing = HttpRouting(client, { listOf("https://a.test") }, timeSource = testScheduler.timeSource, work = trackingWork)
            val tenThousand = List(10_000) { i -> GeoPoint(47.0 + i * 0.00001, 8.0) }
            val found = assertIs<RouteAnswer.Found>(routing.traceRoute(tenThousand, TravelMode.Walk))
            assertEquals("https://a.test", found.server)
            assertEquals(1, postedBodies.size)
            // Body built once in work before posting, and response parsed in work after.
            assertEquals(listOf(1), workAtPost)
            assertEquals(2, workDispatches)
            val req = Json.parseToJsonElement(postedBodies.single()).jsonObject
            assertNull(req["shape"], "Expected encoded_polyline instead of JSON shape array when no stops")
            val encoded = req["encoded_polyline"]?.jsonPrimitive?.content
            assertTrue(!encoded.isNullOrEmpty())
            assertEquals(10_000, decodePolyline6(encoded).size)

            // When map_snap is refused with 400, walk_or_snap body is built lazily on work for the retry.
            workDispatches = 0
            workAtPost.clear()
            postedBodies.clear()
            var call = 0
            val retryClient =
                HttpClient(
                    MockEngine { request ->
                        workAtPost += workDispatches
                        postedBodies += (request.body as TextContent).text
                        call += 1
                        if (call == 1) {
                            respond("""{"error_code":442}""", HttpStatusCode.BadRequest, json)
                        } else {
                            respond(okBody, HttpStatusCode.OK, json)
                        }
                    },
                )
            val retryRouting =
                HttpRouting(retryClient, { listOf("https://a.test") }, timeSource = testScheduler.timeSource, work = trackingWork)
            assertIs<RouteAnswer.Found>(retryRouting.traceRoute(tenThousand, TravelMode.Walk))
            assertEquals(listOf(1, 2), workAtPost)
            assertEquals(3, workDispatches)
        }

    @Test
    fun traceRouteRejectsSplitOutAndBackResponseWithAlternatesAndAcceptsOnePartResponse() =
        runTest {
            val splitClient =
                HttpClient(
                    MockEngine {
                        respond(Fixtures.read("out-and-back-trace.valhalla.json"), HttpStatusCode.OK, json)
                    },
                )
            val splitRouting = HttpRouting(splitClient, { listOf("https://a.test") }, timeSource = testScheduler.timeSource)
            assertEquals(
                RouteAnswer.NoRoute(NoRouteReason.NotConnected),
                splitRouting.traceRoute(listOf(from, to), TravelMode.Car),
            )

            val okBody =
                """{"trip":{"legs":[{"shape":"_p~iF~ps|U_ulLnnqC","summary":{"time":120.0,"length":1.5}}],""" +
                    """"summary":{"time":120.0,"length":1.5}},"alternates":[null,{}]}"""
            val okClient = HttpClient(MockEngine { respond(okBody, HttpStatusCode.OK, json) })
            val okRouting = HttpRouting(okClient, { listOf("https://a.test") }, timeSource = testScheduler.timeSource)
            val found = assertIs<RouteAnswer.Found>(okRouting.traceRoute(listOf(from, to), TravelMode.Car))
            assertEquals(1_500.0, found.route.meters, 1.0)
        }
}
