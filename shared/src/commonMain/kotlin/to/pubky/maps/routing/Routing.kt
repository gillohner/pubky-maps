package to.pubky.maps.routing

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.client.request.header
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.net.OfflineModeGate
import to.pubky.maps.net.ResponseLimits
import to.pubky.maps.net.ResponseSizeLimit
import to.pubky.maps.net.postLimited
import to.pubky.maps.net.readLimitedText
import to.pubky.maps.search.SearchHttpException
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.searchHttpEngine
import to.pubky.maps.search.searchUserAgent
import to.pubky.maps.search.throwIfNotSuccess
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** What the routing servers answered for one route. */
sealed interface RouteAnswer {
    data class Found(
        val route: Route,
        val server: String,
        val alternatives: List<Route> = emptyList(),
    ) : RouteAnswer

    /** A server answered that it has no route between the two points. */
    data class NoRoute(
        val reason: NoRouteReason,
    ) : RouteAnswer

    /** No server of the list answered. */
    data object Unreachable : RouteAnswer
}

/** What the routing servers answered for an `/optimized_route` request. */
sealed interface OptimizedRouteAnswer {
    /** [server] found an optimized [route] with intermediate stop order [orderedStopIndices]. */
    data class Found(
        val route: Route,
        val orderedStopIndices: List<Int>,
        val server: String,
    ) : OptimizedRouteAnswer

    data class NoRoute(
        val reason: NoRouteReason,
    ) : OptimizedRouteAnswer

    data object Unreachable : OptimizedRouteAnswer
}

/** Reorders intermediate stops between the fixed start and destination using `/optimized_route`. */
interface OptimizedRouting {
    suspend fun optimizeRoute(
        points: List<GeoPoint>,
        mode: TravelMode,
    ): OptimizedRouteAnswer

    suspend fun optimizeRoute(
        points: List<GeoPoint>,
        mode: TravelMode,
        vehicle: VehicleProfile,
    ): OptimizedRouteAnswer = optimizeRoute(points, mode)
}

/** Routes through [points] with an explicit [VehicleProfile] for [TravelMode.Car]. */
interface VehicleRouting {
    suspend fun route(
        points: List<GeoPoint>,
        mode: TravelMode,
        vehicle: VehicleProfile,
    ): RouteAnswer
}

/** Routes through [waypoints] (supporting `break` and `through` locations) with an explicit [VehicleProfile]. */
interface WaypointRouting {
    suspend fun routeWaypoints(
        waypoints: List<RouteWaypoint>,
        mode: TravelMode,
        vehicle: VehicleProfile,
    ): RouteAnswer
}

/** Routes through two [points] while requesting up to [maxAlternatives] alternative routes when supported. */
interface AlternativeRouting {
    suspend fun routeWithAlternatives(
        points: List<GeoPoint>,
        mode: TravelMode,
        vehicle: VehicleProfile,
        maxAlternatives: Int = DEFAULT_ROUTE_ALTERNATIVES,
    ): RouteAnswer
}

/** Matches a saved or recorded polyline onto the road/path network via `/trace_route`. */
interface TraceRouteRouting {
    suspend fun traceRoute(
        points: List<GeoPoint>,
        mode: TravelMode,
        vehicle: VehicleProfile = VehicleProfile.Default,
        stopIndices: Set<Int> = emptySet(),
    ): RouteAnswer
}

/** Reads `/trace_attributes` JSON from the same routing [server] that returned the route. */
fun interface TollTraceRouting {
    suspend fun traceAttributes(
        server: String,
        encodedPolyline: String,
    ): String?

    suspend fun traceAttributes(
        server: String,
        encodedPolyline: String,
        mode: TravelMode,
    ): String? = traceAttributes(server, encodedPolyline)
}

/**
 * Fetches the un-avoided Car baseline route for [points] so planning can show how much time avoid
 * options add. When [preferredServer] is non-null, only that server is asked.
 */
fun interface AvoidBaselineRouting {
    suspend fun baselineRoute(
        points: List<GeoPoint>,
        vehicleWithoutAvoids: VehicleProfile,
        preferredServer: String?,
    ): RouteAnswer

    suspend fun baselineRouteWaypoints(
        waypoints: List<RouteWaypoint>,
        vehicleWithoutAvoids: VehicleProfile,
        preferredServer: String?,
    ): RouteAnswer = baselineRoute(waypoints.map { it.point }, vehicleWithoutAvoids, preferredServer)
}

/** Routes through [points] in order (start, any stops, end), through the routing servers of the user's list. */
fun interface Routing {
    suspend fun route(
        points: List<GeoPoint>,
        mode: TravelMode,
    ): RouteAnswer
}

/** Routes between two points, through the routing servers of the user's list. */
suspend fun Routing.route(
    from: GeoPoint,
    to: GeoPoint,
    mode: TravelMode,
): RouteAnswer = route(listOf(from, to), mode)

/**
 * Computes extra travel time in seconds for detouring via each candidate in [candidates] between
 * [origin] and [nextTarget] using the server's matrix endpoint when supported.
 */
interface MatrixRouting {
    suspend fun detourSeconds(
        origin: GeoPoint,
        nextTarget: GeoPoint,
        candidates: List<GeoPoint>,
        mode: TravelMode,
    ): List<Double?>
}

/**
 * Extra travel time in seconds for each candidate in [candidates] when inserted between [origin]
 * and [nextTarget] for [mode]; uses [MatrixRouting] when available, else falls back to routing
 * individual candidates (capped to [MAX_FALLBACK_DETOUR_ROUTES]).
 */
suspend fun Routing.computeDetourSeconds(
    origin: GeoPoint,
    nextTarget: GeoPoint,
    candidates: List<GeoPoint>,
    mode: TravelMode,
): List<Double?> {
    if (candidates.isEmpty()) return emptyList()
    if (this is MatrixRouting) return detourSeconds(origin, nextTarget, candidates, mode)
    return routeDetourFallback(this, origin, nextTarget, candidates, mode)
}

internal const val MAX_FALLBACK_DETOUR_ROUTES = 5

private suspend fun routeDetourFallback(
    routing: Routing,
    origin: GeoPoint,
    nextTarget: GeoPoint,
    candidates: List<GeoPoint>,
    mode: TravelMode,
): List<Double?> {
    val direct = (routing.route(listOf(origin, nextTarget), mode) as? RouteAnswer.Found)?.route?.seconds
    return candidates.mapIndexed { index, point ->
        if (direct == null || index >= MAX_FALLBACK_DETOUR_ROUTES) {
            null
        } else {
            val via = (routing.route(listOf(origin, point, nextTarget), mode) as? RouteAnswer.Found)?.route?.seconds
            via?.let { (it - direct).coerceAtLeast(0.0) }
        }
    }
}

/**
 * Valhalla over HTTP: asks the servers of the list in order ([servers] is read at every route, so a
 * settings change applies to the next one) and moves to the next one when a server fails (no
 * connection, timeout, error status, an answer it cannot read; a 429 is skipped until its Retry-After
 * as in search). A server that refuses the route itself (HTTP 400 with a Valhalla error code: too far,
 * no road near, not connected) hands over too, since servers differ in their limits and regions; the
 * first refusal is the answer when no server finds a route. Requests to one server are at least
 * [spacing] apart (FOSSGIS: one request a second).
 */
class HttpRouting(
    private val client: HttpClient,
    private val servers: () -> List<String>,
    clock: Clock = Clock.System,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val spacing: Duration = 1.seconds,
    private val units: () -> DistanceUnit = { DistanceUnit.Kilometres },
    private val vehicle: () -> VehicleProfile = { VehicleProfile.Default },
    private val work: CoroutineDispatcher = Dispatchers.Default,
) : Routing,
    VehicleRouting,
    WaypointRouting,
    AlternativeRouting,
    MatrixRouting,
    OptimizedRouting,
    TollTraceRouting,
    AvoidBaselineRouting,
    TraceRouteRouting {
    private val fallback = ServerFallback(clock)
    private val mutex = Mutex()
    private val lastRequest = HashMap<String, TimeMark>()
    private val noAlternatesServers = HashSet<String>()

    override suspend fun route(
        points: List<GeoPoint>,
        mode: TravelMode,
    ): RouteAnswer = route(points, mode, vehicle())

    override suspend fun route(
        points: List<GeoPoint>,
        mode: TravelMode,
        vehicle: VehicleProfile,
    ): RouteAnswer = routeWaypoints(points.map { RouteWaypoint(it) }, mode, vehicle)

    override suspend fun routeWaypoints(
        waypoints: List<RouteWaypoint>,
        mode: TravelMode,
        vehicle: VehicleProfile,
    ): RouteAnswer =
        executeRouteRequest(
            waypoints = waypoints,
            mode = mode,
            vehicle = vehicle,
            urlFor = ::valhallaRouteUrl,
            onSuccess = { text, routeUnits, server, _ ->
                val route = withContext(Dispatchers.Default) { parseValhallaRoute(text, routeUnits) }
                RouteAnswer.Found(route, server)
            },
            onRefusal = { RouteAnswer.NoRoute(it) },
            onUnreachable = { RouteAnswer.Unreachable },
        )

    override suspend fun routeWithAlternatives(
        points: List<GeoPoint>,
        mode: TravelMode,
        vehicle: VehicleProfile,
        maxAlternatives: Int,
    ): RouteAnswer {
        val askAlternatives = if (points.size == 2 && mode != TravelMode.Transit) maxAlternatives.coerceAtLeast(0) else 0
        return executeRouteRequest(
            waypoints = points.map { RouteWaypoint(it) },
            mode = mode,
            vehicle = vehicle,
            alternates = askAlternatives,
            urlFor = ::valhallaRouteUrl,
            onSuccess = { text, routeUnits, server, askedWithAlternates ->
                if (askedWithAlternates) {
                    val parsed = withContext(Dispatchers.Default) { parseValhallaRouteWithAlternatives(text, routeUnits) }
                    RouteAnswer.Found(parsed.route, server, parsed.alternatives)
                } else {
                    val route = withContext(Dispatchers.Default) { parseValhallaRoute(text, routeUnits) }
                    RouteAnswer.Found(route, server)
                }
            },
            onRefusal = { RouteAnswer.NoRoute(it) },
            onUnreachable = { RouteAnswer.Unreachable },
        )
    }

    override suspend fun baselineRoute(
        points: List<GeoPoint>,
        vehicleWithoutAvoids: VehicleProfile,
        preferredServer: String?,
    ): RouteAnswer = baselineRouteWaypoints(points.map { RouteWaypoint(it) }, vehicleWithoutAvoids, preferredServer)

    override suspend fun baselineRouteWaypoints(
        waypoints: List<RouteWaypoint>,
        vehicleWithoutAvoids: VehicleProfile,
        preferredServer: String?,
    ): RouteAnswer {
        val currentServers = servers()
        val serverList =
            when {
                preferredServer == null -> currentServers
                preferredServer in currentServers -> listOf(preferredServer)
                else -> return RouteAnswer.Unreachable
            }
        return executeRouteRequest(
            waypoints = waypoints,
            mode = TravelMode.Car,
            vehicle = vehicleWithoutAvoids,
            urlFor = ::valhallaRouteUrl,
            serverList = serverList,
            onSuccess = { text, routeUnits, server, _ ->
                val route = withContext(Dispatchers.Default) { parseValhallaRoute(text, routeUnits) }
                RouteAnswer.Found(route, server)
            },
            onRefusal = { RouteAnswer.NoRoute(it) },
            onUnreachable = { RouteAnswer.Unreachable },
        )
    }

    override suspend fun optimizeRoute(
        points: List<GeoPoint>,
        mode: TravelMode,
    ): OptimizedRouteAnswer = optimizeRoute(points, mode, vehicle())

    override suspend fun optimizeRoute(
        points: List<GeoPoint>,
        mode: TravelMode,
        vehicle: VehicleProfile,
    ): OptimizedRouteAnswer =
        executeRouteRequest(
            waypoints = points.map { RouteWaypoint(it) },
            mode = mode,
            vehicle = vehicle,
            urlFor = ::valhallaOptimizedRouteUrl,
            onSuccess = { text, routeUnits, server, _ ->
                val optimized = withContext(Dispatchers.Default) { parseValhallaOptimizedRoute(text, routeUnits) }
                val stopCount = (points.size - 2).coerceAtLeast(0)
                val ordered = extractIntermediateOrder(optimized.originalIndices, points.size, stopCount)
                OptimizedRouteAnswer.Found(optimized.route, ordered, server)
            },
            onRefusal = { OptimizedRouteAnswer.NoRoute(it) },
            onUnreachable = { OptimizedRouteAnswer.Unreachable },
        )

    private suspend fun <T> executeRouteRequest(
        waypoints: List<RouteWaypoint>,
        mode: TravelMode,
        vehicle: VehicleProfile,
        urlFor: (String) -> String,
        serverList: List<String> = servers(),
        alternates: Int = 0,
        onSuccess: suspend (text: String, routeUnits: DistanceUnit, server: String, askedWithAlternates: Boolean) -> T,
        onRefusal: (NoRouteReason) -> T,
        onUnreachable: () -> T,
    ): T {
        val routeUnits = units()
        val bodyWithoutAlternates = valhallaRouteWaypointsBody(waypoints, mode, routeUnits, vehicle, alternates = 0)
        val bodyWithAlternates =
            if (alternates >
                0
            ) {
                valhallaRouteWaypointsBody(waypoints, mode, routeUnits, vehicle, alternates = alternates)
            } else {
                bodyWithoutAlternates
            }
        var refusal: NoRouteReason? = null
        val answer =
            fallback.first(serverList) { server ->
                val askWithAlternates = alternates > 0 && mutex.withLock { server !in noAlternatesServers }
                val requestBody = if (askWithAlternates) bodyWithAlternates else bodyWithoutAlternates
                waitTurn(server)
                val firstOutcome =
                    client.postLimited(urlFor(server), ResponseLimits.ROUTE_BYTES, block = {
                        contentType(ContentType.Application.Json)
                        header(HttpHeaders.Accept, "application/json")
                        setBody(requestBody)
                    }) { response ->
                        when {
                            response.status.isSuccess() -> {
                                val text = response.readLimitedText(ResponseLimits.ROUTE_BYTES)
                                RoutePostOutcome.Success(onSuccess(text, routeUnits, server, askWithAlternates))
                            }

                            response.status == HttpStatusCode.BadRequest -> {
                                val text = response.readLimitedText(ResponseLimits.SMALL_JSON_BYTES)
                                val reason = valhallaErrorCode(text)?.let(::noRouteReason)
                                if (reason != null) {
                                    if (refusal == null) refusal = reason
                                    throw SearchHttpException(response.status.value, null)
                                }
                                if (askWithAlternates) {
                                    RoutePostOutcome.RetryWithoutAlternates
                                } else {
                                    throw SearchHttpException(response.status.value, null)
                                }
                            }

                            else -> {
                                response.throwIfNotSuccess()
                                error("Unreachable non-success status ${response.status}")
                            }
                        }
                    }
                when (firstOutcome) {
                    is RoutePostOutcome.Success -> {
                        firstOutcome.value
                    }

                    RoutePostOutcome.RetryWithoutAlternates -> {
                        waitTurn(server)
                        client.postLimited(urlFor(server), ResponseLimits.ROUTE_BYTES, block = {
                            contentType(ContentType.Application.Json)
                            header(HttpHeaders.Accept, "application/json")
                            setBody(bodyWithoutAlternates)
                        }) { response ->
                            when {
                                response.status.isSuccess() -> {
                                    val text = response.readLimitedText(ResponseLimits.ROUTE_BYTES)
                                    val result = onSuccess(text, routeUnits, server, false)
                                    mutex.withLock { noAlternatesServers += server }
                                    result
                                }

                                response.status == HttpStatusCode.BadRequest -> {
                                    val text = response.readLimitedText(ResponseLimits.SMALL_JSON_BYTES)
                                    val reason = valhallaErrorCode(text)?.let(::noRouteReason)
                                    if (reason != null) {
                                        if (refusal == null) refusal = reason
                                        mutex.withLock { noAlternatesServers += server }
                                    }
                                    throw SearchHttpException(response.status.value, null)
                                }

                                else -> {
                                    response.throwIfNotSuccess()
                                    error("Unreachable non-success status ${response.status}")
                                }
                            }
                        }
                    }
                }
            }
        return when (answer) {
            is SourceAnswer.Answered -> answer.value
            SourceAnswer.Unreachable -> refusal?.let(onRefusal) ?: onUnreachable()
        }
    }

    override suspend fun detourSeconds(
        origin: GeoPoint,
        nextTarget: GeoPoint,
        candidates: List<GeoPoint>,
        mode: TravelMode,
    ): List<Double?> {
        if (candidates.isEmpty()) return emptyList()
        val currentVehicle = vehicle()
        val fromOriginBody = valhallaMatrixBody(listOf(origin), listOf(nextTarget) + candidates, mode, currentVehicle)
        val toTargetBody = valhallaMatrixBody(candidates, listOf(nextTarget), mode, currentVehicle)
        var matrixRejected = false
        val answer =
            fallback.first(servers()) { server ->
                val fromOriginText =
                    postValhallaJson(server, valhallaMatrixUrl(server), fromOriginBody)
                        ?: run {
                            matrixRejected = true
                            throw MatrixUnsupportedException()
                        }
                val toTargetText =
                    postValhallaJson(server, valhallaMatrixUrl(server), toTargetBody)
                        ?: run {
                            matrixRejected = true
                            throw MatrixUnsupportedException()
                        }
                withContext(Dispatchers.Default) {
                    val legOne = parseValhallaMatrixTimes(fromOriginText).firstOrNull().orEmpty()
                    val legTwo = parseValhallaMatrixTimes(toTargetText)
                    val direct = legOne.firstOrNull()
                    candidates.indices.map { i ->
                        val toCand = legOne.getOrNull(i + 1)
                        val fromCand = legTwo.getOrNull(i)?.firstOrNull()
                        if (direct != null && toCand != null && fromCand != null) {
                            (toCand + fromCand - direct).coerceAtLeast(0.0)
                        } else {
                            null
                        }
                    }
                }
            }
        return when (answer) {
            is SourceAnswer.Answered -> {
                answer.value
            }

            SourceAnswer.Unreachable -> {
                if (matrixRejected) routeDetourFallback(this, origin, nextTarget, candidates, mode) else List(candidates.size) { null }
            }
        }
    }

    /** Posts [body] to [url] on [server] respecting [waitTurn]; returns null when matrix is unsupported or rejects candidates. */
    private suspend fun postValhallaJson(
        server: String,
        url: String,
        body: String,
    ): String? {
        waitTurn(server)
        return client.postLimited(url, ResponseLimits.ROUTE_BYTES, block = {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.Accept, "application/json")
            setBody(body)
        }) { response ->
            when {
                response.status.isSuccess() -> {
                    response.readLimitedText(ResponseLimits.ROUTE_BYTES)
                }

                response.status in MATRIX_UNSUPPORTED_STATUSES -> {
                    null
                }

                else -> {
                    response.throwIfNotSuccess()
                    error("Unreachable non-success status ${response.status}")
                }
            }
        }
    }

    override suspend fun traceRoute(
        points: List<GeoPoint>,
        mode: TravelMode,
        vehicle: VehicleProfile,
        stopIndices: Set<Int>,
    ): RouteAnswer {
        if (points.size < 2 || mode == TravelMode.Transit) return RouteAnswer.NoRoute(NoRouteReason.NotConnected)
        val routeUnits = units()
        val snapBody =
            withContext(work) {
                valhallaTraceRouteBody(points, mode, routeUnits, vehicle, shapeMatch = "map_snap", stopIndices = stopIndices)
            }
        var walkBody: String? = null
        var refusal: NoRouteReason? = null
        val answer =
            fallback.first(servers()) { server ->
                val url = valhallaTraceRouteUrl(server)
                val firstOutcome =
                    postTraceRoute(server, url, snapBody, routeUnits) { reason ->
                        if (refusal == null) refusal = reason
                    }
                when (firstOutcome) {
                    is TraceRoutePostOutcome.Found -> {
                        firstOutcome.answer
                    }

                    TraceRoutePostOutcome.RetryWalkOrSnap -> {
                        val retryBody =
                            walkBody
                                ?: withContext(work) {
                                    valhallaTraceRouteBody(
                                        points,
                                        mode,
                                        routeUnits,
                                        vehicle,
                                        shapeMatch = "walk_or_snap",
                                        stopIndices = stopIndices,
                                    )
                                }.also { walkBody = it }
                        when (
                            val second =
                                postTraceRoute(server, url, retryBody, routeUnits) { reason ->
                                    if (refusal == null) refusal = reason
                                }
                        ) {
                            is TraceRoutePostOutcome.Found -> second.answer
                            TraceRoutePostOutcome.RetryWalkOrSnap -> throw SearchHttpException(HttpStatusCode.BadRequest.value, null)
                        }
                    }
                }
            }
        return when (answer) {
            is SourceAnswer.Answered -> answer.value
            SourceAnswer.Unreachable -> refusal?.let { RouteAnswer.NoRoute(it) } ?: RouteAnswer.Unreachable
        }
    }

    private suspend fun postTraceRoute(
        server: String,
        url: String,
        body: String,
        routeUnits: DistanceUnit,
        onRefusal: (NoRouteReason) -> Unit,
    ): TraceRoutePostOutcome {
        waitTurn(server)
        return client.postLimited(url, ResponseLimits.ROUTE_BYTES, block = {
            contentType(ContentType.Application.Json)
            header(HttpHeaders.Accept, "application/json")
            setBody(body)
        }) { response ->
            when {
                response.status.isSuccess() -> {
                    val text = response.readLimitedText(ResponseLimits.ROUTE_BYTES)
                    val route = withContext(work) { parseValhallaTraceRoute(text, routeUnits) }
                    val answer = route?.let { RouteAnswer.Found(it, server) } ?: RouteAnswer.NoRoute(NoRouteReason.NotConnected)
                    TraceRoutePostOutcome.Found(answer)
                }

                response.status == HttpStatusCode.BadRequest -> {
                    val text = response.readLimitedText(ResponseLimits.SMALL_JSON_BYTES)
                    val reason = valhallaErrorCode(text)?.let(::noRouteReason)
                    if (reason != null) onRefusal(reason)
                    TraceRoutePostOutcome.RetryWalkOrSnap
                }

                else -> {
                    response.throwIfNotSuccess()
                    error("Unreachable non-success status ${response.status}")
                }
            }
        }
    }

    override suspend fun traceAttributes(
        server: String,
        encodedPolyline: String,
    ): String? = traceAttributes(server, encodedPolyline, TravelMode.Car)

    override suspend fun traceAttributes(
        server: String,
        encodedPolyline: String,
        mode: TravelMode,
    ): String? {
        val body = valhallaTraceAttributesBody(encodedPolyline, mode)
        return try {
            waitTurn(server)
            client.postLimited(valhallaTraceAttributesUrl(server), ResponseLimits.ROUTE_BYTES, block = {
                contentType(ContentType.Application.Json)
                header(HttpHeaders.Accept, "application/json")
                setBody(body)
            }) { response ->
                if (response.status.isSuccess()) {
                    response.readLimitedText(ResponseLimits.ROUTE_BYTES)
                } else {
                    null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /** Waits until [spacing] has passed since the last request to [server], and takes the turn. */
    private suspend fun waitTurn(server: String) {
        mutex.withLock {
            val last = lastRequest[server]
            if (last != null) {
                val wait = spacing - last.elapsedNow()
                if (wait.isPositive()) delay(wait)
            }
            lastRequest[server] = timeSource.markNow()
        }
    }
}

private sealed interface RoutePostOutcome<out T> {
    data class Success<T>(
        val value: T,
    ) : RoutePostOutcome<T>

    data object RetryWithoutAlternates : RoutePostOutcome<Nothing>
}

private sealed interface TraceRoutePostOutcome {
    data class Found(
        val answer: RouteAnswer,
    ) : TraceRoutePostOutcome

    data object RetryWalkOrSnap : TraceRoutePostOutcome
}

private class MatrixUnsupportedException : Exception()

private val MATRIX_UNSUPPORTED_STATUSES =
    setOf(HttpStatusCode.BadRequest, HttpStatusCode.NotFound, HttpStatusCode.MethodNotAllowed, HttpStatusCode.NotImplemented)

/** Valhalla's route endpoint on [server]. */
fun valhallaRouteUrl(server: String): String = URLBuilder(server).apply { appendPathSegments("route") }.buildString()

/** Valhalla's optimized route endpoint on [server]. */
fun valhallaOptimizedRouteUrl(server: String): String = URLBuilder(server).apply { appendPathSegments("optimized_route") }.buildString()

internal fun extractIntermediateOrder(
    originalIndices: List<Int>,
    totalPoints: Int,
    stopCount: Int,
): List<Int> {
    if (stopCount == 0) return emptyList()
    if (originalIndices.size == totalPoints &&
        originalIndices.firstOrNull() == 0 &&
        originalIndices.lastOrNull() == totalPoints - 1
    ) {
        val middle = originalIndices.subList(1, originalIndices.lastIndex).map { it - 1 }
        if (middle.size == stopCount && middle.toSet().size == stopCount && middle.all { it in 0 until stopCount }) {
            return middle
        }
    }
    return (0 until stopCount).toList()
}

/** Valhalla's matrix endpoint on [server]. */
fun valhallaMatrixUrl(server: String): String = URLBuilder(server).apply { appendPathSegments("sources_to_targets") }.buildString()

/** Valhalla's `/trace_attributes` endpoint on [server]. */
fun valhallaTraceAttributesUrl(server: String): String = URLBuilder(server).apply { appendPathSegments("trace_attributes") }.buildString()

/** Valhalla's `/trace_route` endpoint on [server]. */
fun valhallaTraceRouteUrl(server: String): String = URLBuilder(server).apply { appendPathSegments("trace_route") }.buildString()

/** Timeouts of one route: a long route takes Valhalla a few seconds, longer means the server is stuck. */
private const val CONNECT_TIMEOUT_MS = 5_000L
private const val REQUEST_TIMEOUT_MS = 15_000L

/** The HTTP client of routing: the platform engine and the app's User-Agent, as FOSSGIS asks. */
fun routingHttpClient(appVersion: String): HttpClient =
    HttpClient(searchHttpEngine()) {
        expectSuccess = false
        install(OfflineModeGate)
        install(ResponseSizeLimit) { maxBytes = ResponseLimits.ROUTE_BYTES }
        install(UserAgent) { agent = searchUserAgent(appVersion) }
        install(HttpTimeout) {
            connectTimeoutMillis = CONNECT_TIMEOUT_MS
            requestTimeoutMillis = REQUEST_TIMEOUT_MS
        }
    }
