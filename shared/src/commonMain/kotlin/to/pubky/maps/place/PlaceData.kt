package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.contentType
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.net.ResponseLimits
import to.pubky.maps.net.getLimited
import to.pubky.maps.net.postLimited
import to.pubky.maps.search.PINAKES_RESOLVES_OSM
import to.pubky.maps.search.PINAKES_RESOLVES_WEB
import to.pubky.maps.search.PinakesLimits
import to.pubky.maps.search.SearchHttpException
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.search.mayResolve
import to.pubky.maps.search.parameter
import to.pubky.maps.search.postSearchText
import to.pubky.maps.search.readSearchTextOrThrow
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * What the place page and the map's Pubky places layer read: Pinakes (cards, places in an area) and
 * Nexus (tags, posts, people). Each answer says which server gave it, or that no server of the list
 * answered.
 */
interface PlaceData {
    /** The card of the first of [uris] Pinakes knows; an answer of null when it knows none. */
    suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?>

    /**
     * The cards Pinakes knows among [uris] (1 to [LOOKUP_BATCH] links), read together in one request
     * (or in turns of the server's own lookup limit): one card for each link it knows, in the order
     * asked, none for a link it does not know. A link Pinakes refuses (no scheme, longer than 2048
     * bytes) makes it refuse them all.
     */
    suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>>

    /**
     * The card Pinakes makes of [uri], an OpenStreetMap element it does not know yet, when asked to
     * read it (`POST /v1/resolve`); an answer of null when it could not read it within its few seconds
     * or refuses the link. Only servers that read OpenStreetMap elements are asked. Pinakes keeps
     * what it read, so a later [card] finds the link.
     */
    suspend fun resolve(uri: String): SourceAnswer<PlaceCardInfo?>

    /**
     * The preview card Pinakes makes of a place's own website [uri] (`GET /v1/resources/by-uri`,
     * falling back to `POST /v1/resolve` on servers supporting [PINAKES_RESOLVES_WEB]).
     */
    suspend fun resolveWebsite(uri: String): SourceAnswer<PlaceCardInfo?> = SourceAnswer.Answered(null, server = "")

    /**
     * The places someone referenced on Pubky in [bbox] (west, south, east, north), one page from
     * [cursor], most active first. Places only in Pinakes' catalogues (every OSM point of interest)
     * are left out: the map marks a place as a Pubky place only when people tagged, posted about or
     * collected it.
     */
    suspend fun placesIn(
        bbox: GeoBox,
        cursor: String?,
    ): SourceAnswer<MapPlacesPage>

    /** Nexus' views of [uris] (at most 100), with the [viewer]'s own tags marked. */
    suspend fun views(
        uris: List<String>,
        viewer: String?,
    ): SourceAnswer<List<ResourceView>>

    /** Posts replying to ([embeds] false) or embedding ([embeds] true) the Nexus resource [resourceId], newest first. */
    suspend fun posts(
        resourceId: String,
        embeds: Boolean,
        skip: Int,
        limit: Int,
    ): SourceAnswer<List<PlacePost>>

    /** Profiles of [ids] (at most 100), with whether the [viewer] follows each. */
    suspend fun people(
        ids: List<String>,
        viewer: String?,
    ): SourceAnswer<List<PlacePerson>>

    /**
     * Earliest time Pinakes accepts a request again when every server on its list is currently
     * rate-limited (`429 Retry-After`) or cooling down; null when a server may be tried now.
     */
    suspend fun pinakesRetryAt(): Instant? = null
}

/** The most links one Pinakes lookup (`POST /v1/resources/lookup`) takes. */
const val LOOKUP_BATCH = 500

/** A map area: west, south, east, north in degrees. */
data class GeoBox(
    val west: Double,
    val south: Double,
    val east: Double,
    val north: Double,
) {
    fun contains(other: GeoBox): Boolean = other.west >= west && other.east <= east && other.south >= south && other.north <= north

    /** The intersection of this box and [other], or null when they do not meet. */
    fun intersectedWith(other: GeoBox): GeoBox? {
        val w = maxOf(west, other.west)
        val s = maxOf(south, other.south)
        val e = minOf(east, other.east)
        val n = minOf(north, other.north)
        return if (w <= e && s <= n) GeoBox(w, s, e, n) else null
    }

    fun overlaps(other: GeoBox): Boolean = west < other.east && east > other.west && south < other.north && north > other.south

    fun contains(point: GeoPoint): Boolean = point.lon in west..east && point.lat in south..north

    fun contains(
        lat: Double,
        lon: Double,
    ): Boolean = lon in west..east && lat in south..north

    val center: GeoPoint get() = GeoPoint((south + north) / 2.0, (west + east) / 2.0)

    /** Returns [center] when finite and within WGS84 bounds, or null otherwise. */
    internal fun centerOrNull(): GeoPoint? = geoPointOrNull((south + north) / 2.0, (west + east) / 2.0)

    /** This box widened to the [step]-degree grid around it, kept on the globe. */
    fun snappedOutward(step: Double): GeoBox =
        GeoBox(
            west = (floor(west / step) * step).coerceAtLeast(-180.0),
            south = (floor(south / step) * step).coerceAtLeast(-90.0),
            east = (ceil(east / step) * step).coerceAtMost(180.0),
            north = (ceil(north / step) * step).coerceAtMost(90.0),
        )

    /** This box grown by [share] of its size on each side, kept on the globe. */
    fun expandedBy(share: Double): GeoBox {
        val dx = (east - west) * share
        val dy = (north - south) * share
        return GeoBox(
            west = (west - dx).coerceAtLeast(-180.0),
            south = (south - dy).coerceAtLeast(-90.0),
            east = (east + dx).coerceAtMost(180.0),
            north = (north + dy).coerceAtMost(90.0),
        )
    }
}

/** Wraps a longitude in degrees onto `[-180.0, 180.0)`. */
fun wrapLongitude(lon: Double): Double = ((lon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0

/**
 * Splits a map view (`west`, `south`, `east`, `north`) into one or two [GeoBox]es in `[-180, 180]`
 * by `[-90, 90]`: a view `360°` or wider becomes the whole width, otherwise both longitudes wrap
 * onto `[-180, 180]` and an antimeridian crossing (`west > east`) splits into two boxes. A view with
 * a coordinate that is not a number (or both longitudes infinite) is no place on the globe and gives
 * none: its edges would stay `NaN`, and reading a search file's cells for them throws.
 */
fun splitViewBoxes(
    west: Double,
    south: Double,
    east: Double,
    north: Double,
): List<GeoBox> {
    if (south.isNaN() || north.isNaN() || west.isNaN() || east.isNaN()) return emptyList()
    val clampedSouth = south.coerceIn(-90.0, 90.0)
    val clampedNorth = north.coerceIn(clampedSouth, 90.0)
    if (east - west >= 360.0) return listOf(GeoBox(-180.0, clampedSouth, 180.0, clampedNorth))
    val w = wrapLongitude(west)
    val e = wrapLongitude(east).let { if (it == -180.0 && east > west) 180.0 else it }
    if (w.isNaN() || e.isNaN()) return emptyList()
    return if (w <= e) {
        listOf(GeoBox(w, clampedSouth, e, clampedNorth))
    } else {
        listOf(
            GeoBox(w, clampedSouth, 180.0, clampedNorth),
            GeoBox(-180.0, clampedSouth, e, clampedNorth),
        )
    }
}

/** Shortest signed longitude step from [fromLon] to [toLon] in degrees, in `[-180.0, 180.0)`. */
fun wrappedLongitudeDelta(
    fromLon: Double,
    toLon: Double,
): Double = wrapLongitude(toLon - fromLon)

/** Squared Euclidean distance in degrees between [point] and [at], wrapping across `±180°`. */
internal fun squaredDegreeDistance(
    point: GeoPoint,
    at: GeoPoint,
): Double {
    val dLat = point.lat - at.lat
    val dLon = wrappedLongitudeDelta(at.lon, point.lon)
    return dLat * dLat + dLon * dLon
}

/**
 * Splits a box extending [radiusMeters] north, south, east, and west from ([lat], [lon]) into
 * one or two [GeoBox]es in `[-180, 180]` by `[-90, 90]`.
 */
fun splitBoxesAround(
    lat: Double,
    lon: Double,
    radiusMeters: Double,
): List<GeoBox> {
    val dLat = radiusMeters / METERS_PER_DEGREE
    val dLon = dLat / cos(lat * PI / 180.0).coerceAtLeast(0.01)
    return splitViewBoxes(lon - dLon, lat - dLat, lon + dLon, lat + dLat)
}

private const val METERS_PER_DEGREE = 111_320.0

/**
 * [PlaceData] over HTTP: Pinakes and Nexus through their server lists (read at every request, so a
 * settings change applies to the next one), the next server when one fails (see [ServerFallback]).
 * Pinakes' 404 on a card is an answer (it does not know the link), not a failure.
 */
class HttpPlaceData(
    private val client: HttpClient,
    private val pinakesServers: () -> List<String>,
    private val nexusServers: () -> List<String>,
    /**
     * What each Pinakes said it takes in one request (`/v1/info`); null for a server that has not
     * said, which gets the app's own caps ([LOOKUP_BATCH], [MAP_PAGE]).
     */
    private val pinakesLimits: (server: String) -> PinakesLimits? = { null },
    /**
     * The kinds of link each Pinakes said it reads on demand (`/v1/info`'s `resolves`); null for a
     * server that has not said, which is asked.
     */
    private val pinakesResolves: (server: String) -> Set<String>? = { null },
    private val clock: Clock = Clock.System,
    private val hasNetwork: () -> Boolean = { true },
    private val decodeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : PlaceData {
    private val pinakes = ServerFallback(clock = clock, hasNetwork = hasNetwork)

    /**
     * Pinakes' reads on demand have their own, lower rate limit: a server that refuses more of them
     * for a while still answers card reads and searches.
     */
    private val previews = ServerFallback(clock = clock, hasNetwork = hasNetwork)
    private val nexus = ServerFallback(clock = clock, hasNetwork = hasNetwork)

    override suspend fun pinakesRetryAt(): Instant? = pinakes.nextAttemptAt(pinakesServers())

    override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> =
        pinakes.first(pinakesServers()) { server ->
            uris.distinct().firstNotNullOfOrNull { uri ->
                val url = url(server, "v1", "resources", "by-uri") { append("uri", uri) }
                getOrNull(url)?.let { json -> withContext(decodeDispatcher) { parseKnownCard(json) } }
            }
        }

    override suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>> =
        pinakes.first(pinakesServers()) { server ->
            // A server that takes fewer links per lookup would refuse the whole batch: it gets them in
            // turns of its size, and a turn it fails hands the whole batch to the next server.
            val batch = pinakesLimits(server)?.lookup ?: LOOKUP_BATCH
            uris.distinct().take(LOOKUP_BATCH).chunked(batch).flatMap { links ->
                val body = JsonObject(mapOf("uris" to JsonArray(links.map(::JsonPrimitive))))
                val json = post(url(server, "v1", "resources", "lookup"), body.toString())
                withContext(decodeDispatcher) { parsePinakesCards(json) }
            }
        }

    override suspend fun resolve(uri: String): SourceAnswer<PlaceCardInfo?> = resolveKind(uri, PINAKES_RESOLVES_OSM)

    override suspend fun resolveWebsite(uri: String): SourceAnswer<PlaceCardInfo?> =
        when (val known = card(listOf(uri))) {
            SourceAnswer.Unreachable -> {
                SourceAnswer.Unreachable
            }

            is SourceAnswer.Answered -> {
                val existing = known.value
                if (existing != null && (existing.name != null || existing.description != null || existing.image != null)) {
                    known
                } else {
                    resolveKind(uri, PINAKES_RESOLVES_WEB)
                }
            }
        }

    private suspend fun resolveKind(
        uri: String,
        kind: String,
    ): SourceAnswer<PlaceCardInfo?> =
        // A server without a reader for them refuses the link (400) as it would a broken one, which
        // would end the read there: it is not asked, and the next one that reads them is.
        previews.first(pinakesServers().filter { mayResolve(pinakesResolves(it), kind) }) { server ->
            val body = JsonObject(mapOf("uri" to JsonPrimitive(uri)))
            client.postLimited(url(server, "v1", "resolve"), ResponseLimits.SEARCH_AND_PLACE_BYTES, block = {
                headers.append(HttpHeaders.Accept, "application/json")
                contentType(ContentType.Application.Json)
                setBody(body.toString())
            }) { response ->
                // A link it refuses (no scheme, too long): no card, not a failure. A server without the route (404, 405) hands over.
                if (response.status.value in NO_PREVIEW) {
                    null
                } else {
                    val json = response.readSearchTextOrThrow(ResponseLimits.SEARCH_AND_PLACE_BYTES)
                    withContext(decodeDispatcher) { parseResolvedCard(json) }
                }
            }
        }

    override suspend fun placesIn(
        bbox: GeoBox,
        cursor: String?,
    ): SourceAnswer<MapPlacesPage> =
        pinakes.first(pinakesServers()) { server ->
            val url =
                url(server, "v1", "search") {
                    append("bbox", bbox.parameter())
                    append("type", "Place")
                    append("referenced", "true")
                    append("sort", "activity")
                    // A server with smaller pages would refuse 500; the caller's page count stays the same.
                    append("limit", (pinakesLimits(server)?.searchPage?.coerceAtMost(MAP_PAGE) ?: MAP_PAGE).toString())
                    if (cursor != null) append("cursor", cursor)
                }
            val json = getOrNull(url) ?: throw SearchHttpException(HttpStatusCode.NotFound.value, null)
            withContext(decodeDispatcher) { parseMapPlaces(json) }
        }

    override suspend fun views(
        uris: List<String>,
        viewer: String?,
    ): SourceAnswer<List<ResourceView>> =
        nexus.first(nexusServers()) { server ->
            val url =
                url(server, "v1", "stream", "resources", "by_ids") {
                    append("limit_tags", TAGS_PER_PLACE.toString())
                    append("limit_taggers", TAGGERS_PER_TAG.toString())
                }
            val body =
                JsonObject(
                    buildMap {
                        put("uris", JsonArray(uris.take(BATCH).map(::JsonPrimitive)))
                        if (viewer != null) put("viewer_id", JsonPrimitive(viewer))
                    },
                )
            parseNexusResourceViews(post(url, body.toString()))
        }

    override suspend fun posts(
        resourceId: String,
        embeds: Boolean,
        skip: Int,
        limit: Int,
    ): SourceAnswer<List<PlacePost>> =
        nexus.first(nexusServers()) { server ->
            val url =
                url(server, "v1", "resource", resourceId, if (embeds) "embeds" else "replies") {
                    append("skip", skip.toString())
                    append("limit", limit.toString())
                }
            // A resource Nexus no longer has has no posts.
            getOrNull(url)?.let { parseNexusPosts(it, server) }.orEmpty()
        }

    override suspend fun people(
        ids: List<String>,
        viewer: String?,
    ): SourceAnswer<List<PlacePerson>> =
        nexus.first(nexusServers()) { server ->
            val body =
                JsonObject(
                    buildMap {
                        put("user_ids", JsonArray(ids.take(BATCH).map(::JsonPrimitive)))
                        if (viewer != null) put("viewer_id", JsonPrimitive(viewer))
                    },
                )
            parseNexusUsers(post(url(server, "v1", "stream", "users", "by_ids"), body.toString()), server)
        }

    /** The body of a 2xx answer, null on 404; any other status is a failure of the server. */
    private suspend fun getOrNull(url: String): String? =
        client.getLimited(url, ResponseLimits.SEARCH_AND_PLACE_BYTES, block = {
            headers.append(HttpHeaders.Accept, "application/json")
        }) { response ->
            if (response.status == HttpStatusCode.NotFound) null else response.readSearchTextOrThrow(ResponseLimits.SEARCH_AND_PLACE_BYTES)
        }

    private suspend fun post(
        url: String,
        json: String,
    ): String = client.postSearchText(url, json, ResponseLimits.SEARCH_AND_PLACE_BYTES)

    private fun url(
        server: String,
        vararg path: String,
        query: io.ktor.http.ParametersBuilder.() -> Unit = {},
    ): String =
        URLBuilder(server)
            .apply {
                appendPathSegments(*path)
                parameters.query()
            }.buildString()

    private companion object {
        /** Nexus' and Pinakes' batch routes take at most 100 entries. */
        const val BATCH = 100
        const val TAGS_PER_PLACE = 20
        const val TAGGERS_PER_TAG = 5

        /** Pinakes' answers to a read on demand that mean no card on any server: a refused link. */
        val NO_PREVIEW = setOf(400, 422)

        /** Pinakes' largest page. */
        const val MAP_PAGE = 500
    }
}
