package to.pubky.maps.osm

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.appendPathSegments
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okio.ByteString.Companion.encodeUtf8
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.net.ResponseLimits
import to.pubky.maps.net.getLimited
import to.pubky.maps.net.readLimitedText
import to.pubky.maps.net.submitFormLimited
import kotlin.io.encoding.Base64

/** Custom-tab OAuth 2 return address declared in the Android manifest beside Pubky Ring's `auth` host. */
const val OSM_REDIRECT_URI = "pubkymaps://osm"

/** Only the OpenStreetMap scopes the app uses (user profile display name, map edits, map notes). */
const val OSM_OAUTH_SCOPES = "read_prefs write_api write_notes"

private val base64UrlNoPadding = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

/** The signed-in OpenStreetMap mapper as shown in Settings and on notes. */
@Serializable
data class OsmUser(
    val id: Long? = null,
    val displayName: String,
)

/** Credentials stored encrypted in `SecretStore`. [toString] redacts the bearer token. */
@Serializable
data class OsmCredentials(
    val serverUrl: String,
    val serverName: String,
    val clientId: String,
    val accessToken: String,
    val user: OsmUser? = null,
    val signInId: String? = null,
) {
    override fun toString(): String =
        "OsmCredentials(serverUrl=$serverUrl, serverName=$serverName, clientId=$clientId, accessToken=<redacted>, user=$user)"
}

/**
 * Pending PKCE OAuth 2 flow kept encrypted across process restarts while the Custom Tab is open.
 * [startedAt] is when the flow started, in epoch milliseconds; 0 for one stored before the app kept it.
 */
@Serializable
data class PendingOsmSignIn(
    val serverUrl: String,
    val serverName: String,
    val clientId: String,
    val state: String,
    val codeVerifier: String,
    val startedAt: Long = 0L,
) {
    override fun toString(): String =
        "PendingOsmSignIn(serverUrl=$serverUrl, serverName=$serverName, clientId=$clientId, state=<redacted>, " +
            "codeVerifier=<redacted>, startedAt=$startedAt)"
}

/** What `pubkymaps://osm?...` carried back from the browser tab. */
sealed interface OsmCallback {
    data class Code(
        val code: String,
        val state: String,
    ) : OsmCallback {
        override fun toString(): String = "Code(<redacted>)"
    }

    data class Error(
        val error: String,
        val description: String?,
        val state: String?,
    ) : OsmCallback

    data object Invalid : OsmCallback
}

/** Generates a 43-character RFC 7636 PKCE `code_verifier`. */
fun generatePkceVerifier(): String = base64UrlNoPadding.encode(secureRandomBytes(32))

/** Computes the RFC 7636 `S256` `code_challenge` for [verifier]. */
fun pkceS256Challenge(verifier: String): String = base64UrlNoPadding.encode(verifier.encodeUtf8().sha256().toByteArray())

/** Generates a random OAuth 2 `state` parameter. */
fun generateOAuthState(): String = base64UrlNoPadding.encode(secureRandomBytes(24))

/** Builds the OpenStreetMap OAuth 2 authorization URL opened in the Custom Tab. */
fun osmAuthorizeUrl(
    serverUrl: String,
    clientId: String,
    state: String,
    codeChallenge: String,
): String =
    URLBuilder(ServerDefaults.osmOAuthBaseUrl(serverUrl))
        .apply {
            appendPathSegments("oauth2", "authorize")
            parameters.append("response_type", "code")
            parameters.append("client_id", clientId)
            parameters.append("redirect_uri", OSM_REDIRECT_URI)
            parameters.append("scope", OSM_OAUTH_SCOPES)
            parameters.append("state", state)
            parameters.append("code_challenge", codeChallenge)
            parameters.append("code_challenge_method", "S256")
        }.buildString()

/** Parses [url] returned to `pubkymaps://osm`. */
fun parseOsmCallback(url: String): OsmCallback {
    val parsed = runCatching { Url(url) }.getOrNull() ?: return OsmCallback.Invalid
    if (parsed.protocol.name != "pubkymaps" || parsed.host != "osm") return OsmCallback.Invalid
    val error = parsed.parameters["error"]?.trim()?.ifEmpty { null }
    val state = parsed.parameters["state"]?.trim()?.ifEmpty { null }
    if (error != null) {
        return OsmCallback.Error(error, parsed.parameters["error_description"]?.trim()?.ifEmpty { null }, state)
    }
    val code = parsed.parameters["code"]?.trim()?.ifEmpty { null }
    return if (code != null && state != null) OsmCallback.Code(code, state) else OsmCallback.Invalid
}

/** Result of exchanging an authorization code for a token. */
sealed interface OsmTokenResult {
    data class Token(
        val accessToken: String,
    ) : OsmTokenResult {
        override fun toString(): String = "Token(<redacted>)"
    }

    data class Refused(
        val reason: String,
    ) : OsmTokenResult

    data object Unreachable : OsmTokenResult
}

/** Result of reading `/api/0.6/user/details.json`. */
sealed interface OsmUserResult {
    data class User(
        val user: OsmUser,
    ) : OsmUserResult

    data object Unauthorized : OsmUserResult

    data object Unreachable : OsmUserResult

    data object Failed : OsmUserResult
}

/** Network operations for OpenStreetMap OAuth 2 and mapper profile reading. */
interface OsmAuthClient {
    suspend fun exchangeCode(
        serverUrl: String,
        clientId: String,
        code: String,
        codeVerifier: String,
    ): OsmTokenResult

    suspend fun fetchUser(
        serverUrl: String,
        accessToken: String,
    ): OsmUserResult

    suspend fun revokeToken(
        serverUrl: String,
        clientId: String,
        accessToken: String,
    ): Boolean
}

internal fun osmTokenUrl(serverUrl: String): String =
    URLBuilder(ServerDefaults.osmOAuthBaseUrl(serverUrl)).apply { appendPathSegments("oauth2", "token") }.buildString()

internal fun osmRevokeUrl(serverUrl: String): String =
    URLBuilder(ServerDefaults.osmOAuthBaseUrl(serverUrl)).apply { appendPathSegments("oauth2", "revoke") }.buildString()

internal fun osmUserDetailsUrl(serverUrl: String): String =
    URLBuilder(serverUrl.trimEnd('/')).apply { appendPathSegments("api", "0.6", "user", "details.json") }.buildString()

private val osmAuthJson =
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

/** Ktor implementation of [OsmAuthClient] enforcing [ResponseLimits.SMALL_JSON_BYTES] and Offline mode. */
class HttpOsmAuthClient(
    private val client: HttpClient,
) : OsmAuthClient {
    override suspend fun exchangeCode(
        serverUrl: String,
        clientId: String,
        code: String,
        codeVerifier: String,
    ): OsmTokenResult {
        val form =
            parameters {
                append("grant_type", "authorization_code")
                append("code", code)
                append("redirect_uri", OSM_REDIRECT_URI)
                append("client_id", clientId)
                append("code_verifier", codeVerifier)
            }
        return try {
            client.submitFormLimited(
                osmTokenUrl(serverUrl),
                form,
                ResponseLimits.SMALL_JSON_BYTES,
                block = { header(HttpHeaders.Accept, "application/json") },
            ) { response ->
                if (response.status.value in 300..399) return@submitFormLimited OsmTokenResult.Unreachable
                val body = response.readLimitedText(ResponseLimits.SMALL_JSON_BYTES)
                val obj = runCatching { osmAuthJson.parseToJsonElement(body) as? JsonObject }.getOrNull()
                if (!response.status.isSuccess()) {
                    val reason =
                        (obj?.get("error_description") as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }
                            ?: (obj?.get("error") as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }
                            ?: "HTTP ${response.status.value}"
                    return@submitFormLimited OsmTokenResult.Refused(reason)
                }
                val token = (obj?.get("access_token") as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }
                val grantedScope = (obj?.get("scope") as? JsonPrimitive)?.contentOrNull?.trim()?.ifEmpty { null }
                when {
                    token == null -> {
                        OsmTokenResult.Refused("Missing access token")
                    }

                    grantedScope != null && "write_notes" !in grantedScope.split(' ') -> {
                        OsmTokenResult.Refused("Permission to write map notes was not granted")
                    }

                    else -> {
                        OsmTokenResult.Token(token)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            OsmTokenResult.Unreachable
        }
    }

    override suspend fun fetchUser(
        serverUrl: String,
        accessToken: String,
    ): OsmUserResult =
        try {
            client.getLimited(
                osmUserDetailsUrl(serverUrl),
                ResponseLimits.SMALL_JSON_BYTES,
                block = {
                    header(HttpHeaders.Authorization, "Bearer $accessToken")
                    header(HttpHeaders.Accept, "application/json")
                },
            ) { response ->
                if (response.status == HttpStatusCode.Unauthorized) return@getLimited OsmUserResult.Unauthorized
                if (response.status.value in 300..399) return@getLimited OsmUserResult.Unreachable
                if (!response.status.isSuccess()) return@getLimited OsmUserResult.Failed
                val body = response.readLimitedText(ResponseLimits.SMALL_JSON_BYTES)
                val userObj =
                    runCatching {
                        (osmAuthJson.parseToJsonElement(body) as? JsonObject)?.get("user") as? JsonObject
                    }.getOrNull() ?: return@getLimited OsmUserResult.Failed
                val displayName =
                    (userObj["display_name"] as? JsonPrimitive)
                        ?.contentOrNull
                        ?.trim()
                        ?.ifEmpty { null }
                        ?: return@getLimited OsmUserResult.Failed
                val id = (userObj["id"] as? JsonPrimitive)?.longOrNull
                OsmUserResult.User(OsmUser(id = id, displayName = displayName))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            OsmUserResult.Unreachable
        }

    override suspend fun revokeToken(
        serverUrl: String,
        clientId: String,
        accessToken: String,
    ): Boolean {
        val form =
            parameters {
                append("token", accessToken)
                append("client_id", clientId)
            }
        return try {
            client.submitFormLimited(osmRevokeUrl(serverUrl), form, ResponseLimits.SMALL_JSON_BYTES) { response ->
                response.status.isSuccess()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }
}

internal fun encodeOsmCredentials(credentials: OsmCredentials): String =
    osmAuthJson.encodeToString(OsmCredentials.serializer(), credentials)

internal fun decodeOsmCredentials(text: String): OsmCredentials? =
    runCatching { osmAuthJson.decodeFromString(OsmCredentials.serializer(), text) }.getOrNull()

internal fun encodePendingOsmSignIn(pending: PendingOsmSignIn): String = osmAuthJson.encodeToString(PendingOsmSignIn.serializer(), pending)

internal fun decodePendingOsmSignIn(text: String): PendingOsmSignIn? =
    runCatching { osmAuthJson.decodeFromString(PendingOsmSignIn.serializer(), text) }.getOrNull()

/** Creates the production [OsmAuthClient] backed by the app's OpenStreetMap HTTP client. */
fun osmAuthClient(appVersion: String): OsmAuthClient = HttpOsmAuthClient(osmHttpClient(appVersion))
