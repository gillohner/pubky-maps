package to.pubky.maps.osm

import io.ktor.client.HttpClient
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import to.pubky.maps.config.ServerUrl
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.net.OfflineModeGate
import to.pubky.maps.net.ResponseLimits
import to.pubky.maps.net.ResponseSizeLimit
import to.pubky.maps.net.isOfflineMode
import to.pubky.maps.net.readLimitedText
import to.pubky.maps.net.submitFormLimited
import to.pubky.maps.search.searchHttpEngine
import to.pubky.maps.search.searchUserAgent
import to.pubky.maps.write.codePointCount

/** The place a note is about: where it goes on the map, and what the place is when the app knows. */
data class NoteTarget(
    val point: GeoPoint,
    val name: String? = null,
    /** The OpenStreetMap element the place is, so mappers find it at once; null for a point or another link. */
    val osm: OsmId? = null,
)

/** The element as one word for a page's route (`Node/123`); [osmIdOfRouteText] reads it back. */
val OsmId.routeText: String get() = "${type.name}/$id"

/** The element [routeText] wrote; null for any other text. */
fun osmIdOfRouteText(text: String): OsmId? {
    val parts = text.split("/")
    if (parts.size != 2) return null
    val type = OsmType.entries.firstOrNull { it.name == parts[0] } ?: return null
    return parts[1].toLongOrNull()?.takeIf { it > 0L }?.let { OsmId(type, it) }
}

/** What the OpenStreetMap API servers answered for one note. */
sealed interface NoteAnswer {
    data object Sent : NoteAnswer

    /** A server answered that it does not take the note, with the reason it gave. */
    data class Refused(
        val reason: String,
    ) : NoteAnswer

    /**
     * No server of the list could be reached: the request reached none of them (no connection, no
     * name, refused), so the note is on no server and can be sent again without becoming two.
     */
    data object Unreachable : NoteAnswer

    /**
     * Not taken, and a server may have seen the request: one failed (a 5xx, a 429, an answer not from
     * the API) or the connection broke after it went out. Sent again only by the user.
     */
    data object Failed : NoteAnswer

    /**
     * The request went out but no answer came in time: the server may have taken the note. Not asked
     * of another server, so one note never becomes two.
     */
    data object NoAnswer : NoteAnswer

    /** The signed-in OpenStreetMap OAuth 2 token was missing, revoked, or rejected with 401. */
    data object Unauthorized : NoteAnswer
}

/** Leaves notes on the map for OpenStreetMap's mappers. */
fun interface OsmNotes {
    suspend fun create(
        target: NoteTarget,
        text: String,
    ): NoteAnswer

    /** Sends a note either anonymously (`signedIn = false`) or with the user's OSM account (`signedIn = true`). */
    suspend fun create(
        target: NoteTarget,
        text: String,
        signedIn: Boolean,
    ): NoteAnswer = create(target, text)

    /**
     * Sends a queued note, verifying [expectedServerUrl], [expectedUserId], and [expectedSignInId]
     * against the active session right before sending when [signedIn] is true.
     */
    suspend fun create(
        target: NoteTarget,
        text: String,
        signedIn: Boolean,
        expectedServerUrl: String? = null,
        expectedUserId: Long? = null,
        expectedSignInId: String? = null,
    ): NoteAnswer = create(target, text, signedIn)
}

/** OpenStreetMap's limit for a note's text, in characters. */
const val NOTE_MAX = 2000

/** What the app adds under every note, so mappers see where notes come from (as other apps tag theirs). */
private const val NOTE_SIGNATURE = "#PubkyMaps"

/**
 * The note as it goes to OpenStreetMap: what the user wrote, then the place it is about (its name and
 * element link, when known) and the app's tag.
 */
fun noteText(
    target: NoteTarget,
    text: String,
): String {
    val about = listOfNotNull(target.name?.trim()?.ifEmpty { null }, target.osm?.url).joinToString(", ")
    return listOfNotNull(text.trim(), about.ifEmpty { null }?.let { "Place: $it" }, NOTE_SIGNATURE).joinToString("\n\n")
}

/** How many characters are left for the user's text of a note about [target] (negative when over). */
fun noteCharactersLeft(
    target: NoteTarget,
    text: String,
): Int = NOTE_MAX - codePointCount(noteText(target, text))

/** From how many characters left on, the note page counts them down. */
internal const val NOTE_COUNT_FROM = 200

/**
 * What the note page says under the text about its length, from the characters [left] as
 * [noteCharactersLeft] counts them; null while far from the limit. The count starts at
 * [NOTE_COUNT_FROM] left, as Google Maps' report page shows none and a count from the start would read
 * an odd number (OpenStreetMap's 2000 less the place line and tag the app adds).
 */
fun noteCountText(left: Int): String? =
    when {
        left < 0 -> "${characters(-left)} too long"
        left <= NOTE_COUNT_FROM -> "${characters(left)} left"
        else -> null
    }

private fun characters(count: Int): String = if (count == 1) "1 character" else "$count characters"

/** True when a note can be sent: something to say, within OpenStreetMap's limit. */
fun canSendNote(
    target: NoteTarget,
    text: String,
): Boolean = text.isNotBlank() && noteCharactersLeft(target, text) >= 0

/** The notes endpoint of the OpenStreetMap API at [server]. */
fun osmNotesUrl(server: String): String = URLBuilder(server).apply { appendPathSegments("api", "0.6", "notes.json") }.buildString()

/**
 * Notes through the OpenStreetMap API servers of the list, without an account: the API takes a note
 * from anyone and shows it as anonymous. The servers are asked in order ([servers] is read at every
 * note, so a settings change applies to the next one, and may wait, as for the user's settings to be
 * read from the phone); a server that cannot be reached or fails (no
 * connection, a connection that timed out, a 5xx, a 429, or an answer that is not the API's, as from a
 * wrong address, a web site answering every path or a proxy: a 4xx without the API's `Error` header, a
 * 2xx whose body is not the GeoJSON `Feature` of a new note) hands over to the next one. A server that
 * refuses the note itself (a 4xx with the API's `Error` header: text too long, anonymous notes off, the
 * user's address blocked) is the answer: another server would take the same request no differently. A
 * request that went out and timed out waiting for its answer is [NoteAnswer.NoAnswer], since the note
 * may be on the map already. Which failures came before the request went out is the platform's to say
 * ([failedBeforeSending]; Android's engine throws a plain socket timeout when connecting a note). When
 * every server failed, the answer is [NoteAnswer.Unreachable] only if the request reached none of them,
 * else [NoteAnswer.Failed]. A failed note is not reported to [to.pubky.maps.status.ServiceHealth] or the
 * map's notice: it is the user's own action, and its page says what happened.
 */
class HttpOsmNotes(
    private val client: HttpClient,
    private val servers: suspend () -> List<String>,
    private val auth: suspend () -> OsmNoteAuth? = { null },
    private val onUnauthorized: (String) -> Unit = {},
) : OsmNotes {
    constructor(
        client: HttpClient,
        servers: suspend () -> List<String>,
    ) : this(client, servers, { null }, {})

    override suspend fun create(
        target: NoteTarget,
        text: String,
    ): NoteAnswer = create(target, text, signedIn = false)

    override suspend fun create(
        target: NoteTarget,
        text: String,
        signedIn: Boolean,
    ): NoteAnswer = create(target, text, signedIn, expectedServerUrl = null, expectedUserId = null, expectedSignInId = null)

    override suspend fun create(
        target: NoteTarget,
        text: String,
        signedIn: Boolean,
        expectedServerUrl: String?,
        expectedUserId: Long?,
        expectedSignInId: String?,
    ): NoteAnswer {
        val activeAuth =
            if (signedIn) {
                auth() ?: return NoteAnswer.Unauthorized
            } else {
                null
            }
        if (activeAuth != null &&
            !osmAccountMatches(expectedServerUrl, expectedUserId, expectedSignInId, activeAuth)
        ) {
            return NoteAnswer.Unauthorized
        }
        val candidateServers =
            if (activeAuth != null) {
                val authParsed = ServerUrl.parse(activeAuth.serverUrl)
                servers()
                    .filter { server -> ServerUrl.parse(server) == authParsed }
                    .ifEmpty { return NoteAnswer.Refused("Your OpenStreetMap sign-in is for another server") }
            } else {
                servers()
            }
        val form =
            parameters {
                append("lat", target.point.lat.toString())
                append("lon", target.point.lon.toString())
                append("text", noteText(target, text))
            }
        var reachedOne = false
        for (server in candidateServers) {
            try {
                var redirect = false
                val answered =
                    client.submitFormLimited(osmNotesUrl(server), form, ResponseLimits.SMALL_JSON_BYTES, block = {
                        header(HttpHeaders.Accept, "application/json")
                        if (activeAuth != null) {
                            header(HttpHeaders.Authorization, "Bearer ${activeAuth.accessToken}")
                        }
                    }) { response ->
                        val status = response.status
                        // The API says why it refuses in its "Error" header ("No text was given", "Text is too long").
                        val error = response.headers["Error"]?.trim()?.ifEmpty { null }
                        when {
                            activeAuth != null && status == HttpStatusCode.Unauthorized -> {
                                onUnauthorized(activeAuth.accessToken)
                                NoteAnswer.Unauthorized
                            }

                            // Redirects are never followed so bearer tokens stay on the configured server; treat 3xx as not reached.
                            status.value in 300..399 -> {
                                redirect = true
                                null
                            }

                            // A 2xx that is not a new note (a web page, an empty answer) made none: the next server.
                            status.isSuccess() && isNewNote(response) -> {
                                NoteAnswer.Sent
                            }

                            status.value in 400..499 && status != HttpStatusCode.TooManyRequests && error != null -> {
                                NoteAnswer.Refused(
                                    error,
                                )
                            }

                            else -> {
                                null
                            }
                        }
                    }
                if (answered != null) return answered
                if (!redirect) reachedOne = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: HttpRequestTimeoutException) {
                return NoteAnswer.NoAnswer
            } catch (e: Exception) {
                when {
                    // Never connected: nothing reached the server (also Offline mode's refusal: the note waits).
                    e is ConnectTimeoutException || failedBeforeSending(e) || e.isOfflineMode() -> {}

                    e is SocketTimeoutException -> {
                        return NoteAnswer.NoAnswer
                    }

                    // The next server; this one may have the request when it broke after connecting.
                    else -> {
                        reachedOne = true
                    }
                }
            }
        }
        return if (reachedOne) NoteAnswer.Failed else NoteAnswer.Unreachable
    }
}

/**
 * Whether a 2xx is the note the API made: its body is a GeoJSON `Feature` (the API answers a new note
 * with it). Anything else, such as a web page or an empty answer, made no note. Reading is streamed
 * up to [ResponseLimits.SMALL_JSON_BYTES], so an oversized body fails instead of buffering, and a
 * stalled body read times out cleanly into [NoteAnswer.NoAnswer].
 */
private suspend fun isNewNote(response: HttpResponse): Boolean {
    val body = response.readLimitedText(ResponseLimits.SMALL_JSON_BYTES)
    val feature = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull()
    return (feature?.get("type") as? JsonPrimitive)?.content == "Feature"
}

/** Whether [e] failed a request before any of it went out, so no server can have the note. */
internal expect fun failedBeforeSending(e: Throwable): Boolean

/** Timeouts of one note: the API answers in well under a second; longer means it is stuck. */
private const val CONNECT_TIMEOUT_MS = 5_000L
private const val REQUEST_TIMEOUT_MS = 15_000L

/**
 * The HTTP client of OpenStreetMap notes and OAuth requests: the platform engine, the app's
 * User-Agent as the OSM API usage policy asks, and redirects disabled so bearer tokens are never
 * forwarded to another host.
 */
fun osmHttpClient(appVersion: String): HttpClient = osmHttpClient(appVersion, CONNECT_TIMEOUT_MS, REQUEST_TIMEOUT_MS)

/**
 * [osmHttpClient] with its timeouts. A read waits four times the request's whole time, so a request
 * waiting for its answer always ends as a request timeout ([NoteAnswer.NoAnswer]: Android's engine then
 * closes the connection, and the stalled read fails as closed), never as a socket timeout. On Android a
 * plain socket timeout is then only ever the TCP connect timeout, before any byte goes out
 * ([failedBeforeSending]); a stalled TLS handshake runs under Android's read timeout and hits the
 * request timeout first (`NoAnswer`).
 */
internal fun osmHttpClient(
    appVersion: String,
    connectTimeoutMs: Long,
    requestTimeoutMs: Long,
): HttpClient =
    HttpClient(searchHttpEngine()) {
        expectSuccess = false
        followRedirects = false
        install(OfflineModeGate)
        install(ResponseSizeLimit) { maxBytes = ResponseLimits.SMALL_JSON_BYTES }
        install(UserAgent) { agent = searchUserAgent(appVersion) }
        install(HttpTimeout) {
            connectTimeoutMillis = connectTimeoutMs
            requestTimeoutMillis = requestTimeoutMs
            socketTimeoutMillis = 4 * requestTimeoutMs
        }
    }
