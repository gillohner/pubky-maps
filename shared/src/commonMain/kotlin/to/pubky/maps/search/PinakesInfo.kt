package to.pubky.maps.search

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import to.pubky.maps.config.ServerCheck
import to.pubky.maps.net.ResponseLimits
import to.pubky.maps.net.ResponseTooLargeException
import to.pubky.maps.net.getLimited
import to.pubky.maps.net.readLimitedText

/**
 * The card shape the app reads: Pinakes' `api_shape` 2, one flat object per card. A server that
 * answers in another shape would fill pages and the map with cards the parsers cannot read.
 */
const val PINAKES_API_SHAPE = 2

/** What a Pinakes server says about itself at `GET /v1/info`. */
data class PinakesInfo(
    val version: String,
    /** The shape of its cards; the app reads [PINAKES_API_SHAPE]. */
    val apiShape: Int,
    val limits: PinakesLimits = PinakesLimits(),
    /**
     * The kinds of link it reads on demand (`POST /v1/resolve`), from its `resolves`, such as
     * [PINAKES_RESOLVES_OSM]; null where its info has no `resolves` list (an older Pinakes), which says
     * nothing about what it reads, and empty when it reads none.
     */
    val resolves: Set<String>? = null,
)

/** The kind of link in a Pinakes' `resolves` for an OpenStreetMap element. */
const val PINAKES_RESOLVES_OSM = "osm"

/** The kind of link in a Pinakes' `resolves` for a web page preview. */
const val PINAKES_RESOLVES_WEB = "web"

/**
 * Whether a Pinakes that said it reads the kinds [resolves] (null when its info has no `resolves`
 * list) may be asked to read a link of [kind]; one that did not say is asked.
 */
fun mayResolve(
    resolves: Set<String>?,
    kind: String,
): Boolean = resolves == null || kind in resolves

/**
 * The most a Pinakes takes in one request, from the `limits` of its `/v1/info`; null where it names
 * none (or a value the app cannot use), and the app's own cap applies.
 */
data class PinakesLimits(
    /** Links in one `POST /v1/resources/lookup`. */
    val lookup: Int? = null,
    /** Cards on one page of `GET /v1/search`. */
    val searchPage: Int? = null,
)

/** Pinakes' info URL on [server]. */
fun pinakesInfoUrl(server: String): String = URLBuilder(server).apply { appendPathSegments("v1", "info") }.buildString()

/** Reads Pinakes' info answer; an answer without a version or a card shape is not one. */
fun parsePinakesInfo(json: String): PinakesInfo {
    val info = SearchJson.decodeFromString(PinakesInfoAnswer.serializer(), json)
    require(info.version.isNotBlank()) { "No version" }
    return PinakesInfo(
        version = info.version.trim(),
        apiShape = info.apiShape,
        limits = parseLimits(info.limits),
        resolves = parseResolves(info.resolves),
    )
}

/**
 * The kinds of link a Pinakes reads on demand; null when its `resolves` is no list, so a server whose
 * answer the app cannot read there is asked as one that names none. Kinds that are no text are left out.
 */
private fun parseResolves(resolves: JsonElement?): Set<String>? {
    val kinds = resolves as? JsonArray ?: return null
    return kinds.mapNotNullTo(HashSet()) { kind ->
        (kind as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
            ?.trim()
            ?.lowercase()
    }
}

/**
 * The limits the app uses; one it cannot read (not a whole number above 0) is left out rather than
 * the whole answer, so the server stays in use with the app's own caps.
 */
private fun parseLimits(limits: JsonElement?): PinakesLimits {
    val values = limits as? JsonObject ?: return PinakesLimits()

    fun positive(name: String): Int? = (values[name] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it > 0 }
    return PinakesLimits(lookup = positive("lookup"), searchPage = positive("search_page"))
}

/** What a server answered when asked for its `/v1/info`. */
sealed interface PinakesInfoRead {
    /** It answered as a Pinakes, with [info]. */
    data class Read(
        val info: PinakesInfo,
    ) : PinakesInfoRead

    /** It answered, but not as a Pinakes: a page that is no Pinakes info, or a refusal (404, 403). */
    data object NotPinakes : PinakesInfoRead

    /**
     * It did not answer: no connection or a timeout ([status] null), a server error or "too many
     * requests" ([status] its HTTP status). That says nothing about the address.
     */
    data class Unreachable(
        val status: Int?,
    ) : PinakesInfoRead
}

/** Asks [server] for its `/v1/info`. */
suspend fun readPinakesInfo(
    client: HttpClient,
    server: String,
): PinakesInfoRead {
    val (status, body) =
        try {
            client.getLimited(pinakesInfoUrl(server), ResponseLimits.SMALL_JSON_BYTES, block = {
                header(HttpHeaders.Accept, "application/json")
            }) { response ->
                val text = if (response.status.isSuccess()) response.readLimitedText(ResponseLimits.SMALL_JSON_BYTES) else ""
                response.status to text
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: ResponseTooLargeException) {
            return PinakesInfoRead.NotPinakes
        } catch (e: Exception) {
            return PinakesInfoRead.Unreachable(status = null)
        }
    if (status.value >= 500 || status == HttpStatusCode.TooManyRequests || status == HttpStatusCode.RequestTimeout) {
        return PinakesInfoRead.Unreachable(status.value)
    }
    val info =
        try {
            if (status.isSuccess()) parsePinakesInfo(body) else null
        } catch (e: IllegalArgumentException) {
            // Not JSON, or JSON without a version and a card shape (SerializationException is one too).
            null
        } ?: return PinakesInfoRead.NotPinakes
    return PinakesInfoRead.Read(info)
}

/** Why a Pinakes that sends cards in another shape than [PINAKES_API_SHAPE] is of no use to the app. */
fun otherCardShape(info: PinakesInfo): String =
    "This Pinakes (version ${info.version}) sends places in a form Pubky Maps cannot read (card shape ${info.apiShape}, not $PINAKES_API_SHAPE)."

/**
 * Asks [server] for its `/v1/info` before it joins the Pinakes list: accepted when it answers as a
 * Pinakes in the card shape the app reads; refused when it answers otherwise (a page that is no
 * Pinakes info, another card shape); unreachable when it does not answer (no connection, a timeout,
 * a server error or "too many requests"), which the user may add anyway.
 */
suspend fun checkPinakesServer(
    client: HttpClient,
    server: String,
): ServerCheck =
    when (val read = readPinakesInfo(client, server)) {
        is PinakesInfoRead.Unreachable -> {
            if (read.status == null) {
                ServerCheck.Unreachable("No answer from this address. Check it, or add it anyway.")
            } else {
                ServerCheck.Unreachable("This server answered with an error (HTTP ${read.status}). Try again later, or add it anyway.")
            }
        }

        PinakesInfoRead.NotPinakes -> {
            ServerCheck.Refused("This address does not answer as a Pinakes server.")
        }

        is PinakesInfoRead.Read -> {
            if (read.info.apiShape == PINAKES_API_SHAPE) ServerCheck.Accepted else ServerCheck.Refused(otherCardShape(read.info))
        }
    }

@Serializable
private data class PinakesInfoAnswer(
    val version: String,
    @SerialName("api_shape") val apiShape: Int,
    val limits: JsonElement? = null,
    val resolves: JsonElement? = null,
)
