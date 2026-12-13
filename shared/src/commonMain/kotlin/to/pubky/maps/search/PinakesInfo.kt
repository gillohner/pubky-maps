package to.pubky.maps.search

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import to.pubky.maps.config.ServerCheck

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
    /** The kinds of links it resolves (`web`, `osm`, `geo`, `event`, ...). */
    val resolves: List<String>,
)

/** Pinakes' info URL on [server]. */
fun pinakesInfoUrl(server: String): String = URLBuilder(server).apply { appendPathSegments("v1", "info") }.buildString()

/** Reads Pinakes' info answer; an answer without a version or a card shape is not one. */
fun parsePinakesInfo(json: String): PinakesInfo {
    val info = SearchJson.decodeFromString(PinakesInfoAnswer.serializer(), json)
    require(info.version.isNotBlank()) { "No version" }
    return PinakesInfo(version = info.version.trim(), apiShape = info.apiShape, resolves = info.resolves)
}

/**
 * Asks [server] for its `/v1/info` before it joins the Pinakes list: accepted when it answers as a
 * Pinakes in the card shape the app reads; refused when it answers otherwise (a page that is no
 * Pinakes info, another card shape); unreachable when it does not answer (no connection, a timeout,
 * a server error or "too many requests"), which the user may add anyway.
 */
suspend fun checkPinakesServer(
    client: HttpClient,
    server: String,
): ServerCheck {
    val (status, body) =
        try {
            val response = client.get(pinakesInfoUrl(server)) { header(HttpHeaders.Accept, "application/json") }
            response.status to response.bodyAsText()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ServerCheck.Unreachable("No answer from this address. Check it, or add it anyway.")
        }
    if (status.value >= 500 || status == HttpStatusCode.TooManyRequests || status == HttpStatusCode.RequestTimeout) {
        return ServerCheck.Unreachable("This server answered with an error (HTTP ${status.value}). Try again later, or add it anyway.")
    }
    val info =
        try {
            if (status.isSuccess()) parsePinakesInfo(body) else null
        } catch (e: IllegalArgumentException) {
            // Not JSON, or JSON without a version and a card shape (SerializationException is one too).
            null
        } ?: return ServerCheck.Refused("This address does not answer as a Pinakes server.")
    if (info.apiShape != PINAKES_API_SHAPE) {
        return ServerCheck.Refused(
            "This Pinakes (version ${info.version}) answers in card shape ${info.apiShape}. Pubky Maps reads shape $PINAKES_API_SHAPE.",
        )
    }
    return ServerCheck.Accepted
}

@Serializable
private data class PinakesInfoAnswer(
    val version: String,
    @SerialName("api_shape") val apiShape: Int,
    val resolves: List<String> = emptyList(),
)
