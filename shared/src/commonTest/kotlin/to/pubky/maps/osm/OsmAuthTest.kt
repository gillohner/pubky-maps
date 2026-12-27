package to.pubky.maps.osm

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.decodeURLQueryComponent
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.net.OfflineModeGate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class OsmAuthTest {
    @Test
    fun pkceChallengeMatchesRfc7636Vector() {
        // RFC 7636 Appendix B test vector.
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", pkceS256Challenge(verifier))
    }

    @Test
    fun authorizeUrlRoutesLiveApiToWwwAndKeepsDevAndCustomHosts() {
        val liveUrl =
            osmAuthorizeUrl(
                serverUrl = "https://api.openstreetmap.org",
                clientId = ServerDefaults.OSM_LIVE_CLIENT_ID,
                state = "state-1",
                codeChallenge = "challenge-1",
            )
        assertTrue(liveUrl.startsWith("https://www.openstreetmap.org/oauth2/authorize?"), liveUrl)
        assertTrue("response_type=code" in liveUrl)
        assertTrue("client_id=${ServerDefaults.OSM_LIVE_CLIENT_ID}" in liveUrl)
        assertTrue("redirect_uri=pubkymaps%3A%2F%2Fosm" in liveUrl)
        assertTrue("scope=read_prefs+write_api+write_notes" in liveUrl)
        assertTrue("state=state-1" in liveUrl)
        assertTrue("code_challenge=challenge-1" in liveUrl)
        assertTrue("code_challenge_method=S256" in liveUrl)

        val devUrl =
            osmAuthorizeUrl(
                serverUrl = ServerDefaults.OSM_DEV_SERVER_URL,
                clientId = ServerDefaults.OSM_DEV_CLIENT_ID,
                state = "s",
                codeChallenge = "c",
            )
        assertTrue(devUrl.startsWith("https://master.apis.dev.openstreetmap.org/oauth2/authorize?"), devUrl)
    }

    @Test
    fun parseOsmCallbackHandlesCodeErrorsAndWrongHosts() {
        val code = assertIs<OsmCallback.Code>(parseOsmCallback("pubkymaps://osm?code=secret-code&state=state-xyz"))
        assertEquals("secret-code", code.code)
        assertEquals("state-xyz", code.state)

        val denied = assertIs<OsmCallback.Error>(parseOsmCallback("pubkymaps://osm?error=access_denied&state=state-xyz"))
        assertEquals("access_denied", denied.error)
        assertEquals("state-xyz", denied.state)

        assertEquals(OsmCallback.Invalid, parseOsmCallback("pubkymaps://osm?code=only-code"))
        assertEquals(OsmCallback.Invalid, parseOsmCallback("pubkymaps://osm?state=only-state"))
        assertEquals(OsmCallback.Invalid, parseOsmCallback("pubkymaps://auth/success?code=1&state=2"))
        assertEquals(OsmCallback.Invalid, parseOsmCallback("https://openstreetmap.org/?code=1&state=2"))
    }

    @Test
    fun sensitiveTypesRedactTokensCodesAndVerifiersInToString() {
        val creds = OsmCredentials("https://api.openstreetmap.org", "OpenStreetMap", "cid", "super-secret-token", OsmUser(1L, "Ada"))
        val pending = PendingOsmSignIn("https://api.openstreetmap.org", "OSM", "cid", "secret-state", "secret-verifier")
        val callback = OsmCallback.Code("secret-code", "secret-state")
        val signingIn = OsmAccountState.SigningIn("https://www.openstreetmap.org/oauth2/authorize?state=secret-state", "OSM", "u")
        val noteAuth = OsmNoteAuth("https://api.openstreetmap.org", "super-secret-token")

        assertFalse("super-secret-token" in creds.toString())
        assertFalse("secret-state" in pending.toString())
        assertFalse("secret-verifier" in pending.toString())
        assertFalse("secret-code" in callback.toString())
        assertFalse("secret-state" in signingIn.toString())
        assertFalse("super-secret-token" in noteAuth.toString())
    }

    @Test
    fun exchangeCodeFetchUserAndRevokeTalkToExpectedEndpoints() =
        runTest {
            val seen = ArrayList<String>()
            var lastAuthHeader: String? = null
            val engine =
                MockEngine { request ->
                    seen += "${request.method.value} ${request.url}"
                    lastAuthHeader = request.headers[HttpHeaders.Authorization]
                    when (request.url.encodedPath) {
                        "/oauth2/token" -> {
                            val body = (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
                            val form =
                                body.split("&").associate { pair ->
                                    val (k, v) = pair.split("=", limit = 2)
                                    k.decodeURLQueryComponent(plusIsSpace = true) to v.decodeURLQueryComponent(plusIsSpace = true)
                                }
                            assertEquals("authorization_code", form["grant_type"])
                            assertEquals("auth-code", form["code"])
                            assertEquals(OSM_REDIRECT_URI, form["redirect_uri"])
                            assertEquals(ServerDefaults.OSM_LIVE_CLIENT_ID, form["client_id"])
                            assertEquals("verifier-1", form["code_verifier"])
                            respond(
                                """{"access_token":"tok-123","token_type":"Bearer","scope":"read_prefs write_api write_notes"}""",
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        }

                        "/api/0.6/user/details.json" -> {
                            respond(
                                """{"version":"0.6","user":{"id":42,"display_name":"AdaMapper"}}""",
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        }

                        "/oauth2/revoke" -> {
                            respond("", HttpStatusCode.OK)
                        }

                        else -> {
                            respondError(HttpStatusCode.NotFound)
                        }
                    }
                }
            val client = HttpOsmAuthClient(HttpClient(engine))
            val token =
                assertIs<OsmTokenResult.Token>(
                    client.exchangeCode(
                        "https://api.openstreetmap.org",
                        ServerDefaults.OSM_LIVE_CLIENT_ID,
                        "auth-code",
                        "verifier-1",
                    ),
                )
            assertEquals("tok-123", token.accessToken)
            val userResult = assertIs<OsmUserResult.User>(client.fetchUser("https://api.openstreetmap.org", token.accessToken))
            assertEquals(OsmUser(42L, "AdaMapper"), userResult.user)
            assertEquals("Bearer tok-123", lastAuthHeader)
            assertTrue(client.revokeToken("https://api.openstreetmap.org", ServerDefaults.OSM_LIVE_CLIENT_ID, token.accessToken))
            assertEquals(
                listOf(
                    "POST https://www.openstreetmap.org/oauth2/token",
                    "GET https://api.openstreetmap.org/api/0.6/user/details.json",
                    "POST https://www.openstreetmap.org/oauth2/revoke",
                ),
                seen,
            )
        }

    @Test
    fun exchangeCodeRefusesMissingScopeAndHandlesOffline() =
        runTest {
            val engine =
                MockEngine {
                    respond(
                        """{"access_token":"tok-1","scope":"read_prefs"}""",
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, "application/json"),
                    )
                }
            val client = HttpOsmAuthClient(HttpClient(engine) { install(OfflineModeGate) })
            assertIs<OsmTokenResult.Refused>(client.exchangeCode(ServerDefaults.OSM_DEV_SERVER_URL, "cid", "c", "v"))

            OfflineMode.set(true)
            try {
                assertEquals(OsmTokenResult.Unreachable, client.exchangeCode(ServerDefaults.OSM_DEV_SERVER_URL, "cid", "c", "v"))
            } finally {
                OfflineMode.set(false)
            }
        }

    @Test
    fun fetchUserReturnsUnauthorizedOn401AndUnreachableOnRedirect() =
        runTest {
            val client =
                HttpOsmAuthClient(
                    HttpClient(MockEngine { respond("", HttpStatusCode.Unauthorized) }),
                )
            assertEquals(OsmUserResult.Unauthorized, client.fetchUser(ServerDefaults.OSM_DEV_SERVER_URL, "revoked"))

            val redirectClient =
                HttpClient(
                    MockEngine {
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://other.invalid/"))
                    },
                ) { followRedirects = false }
            val authClient = HttpOsmAuthClient(redirectClient)
            assertEquals(OsmUserResult.Unreachable, authClient.fetchUser(ServerDefaults.OSM_DEV_SERVER_URL, "tok"))
            assertEquals(OsmTokenResult.Unreachable, authClient.exchangeCode(ServerDefaults.OSM_DEV_SERVER_URL, "cid", "c", "v"))
        }

    @Test
    fun fetchUserReturnsFailedOnMalformedUserFieldsInsteadOfUnreachable() =
        runTest {
            val badDisplayNameClient =
                HttpOsmAuthClient(
                    HttpClient(
                        MockEngine {
                            respond(
                                """{"version":"0.6","user":{"id":{},"display_name":{}}}""",
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        },
                    ),
                )
            assertEquals(OsmUserResult.Failed, badDisplayNameClient.fetchUser(ServerDefaults.OSM_DEV_SERVER_URL, "tok"))

            val badUserArrayClient =
                HttpOsmAuthClient(
                    HttpClient(
                        MockEngine {
                            respond(
                                """{"version":"0.6","user":[]}""",
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        },
                    ),
                )
            assertEquals(OsmUserResult.Failed, badUserArrayClient.fetchUser(ServerDefaults.OSM_DEV_SERVER_URL, "tok"))

            val badIdWithNameClient =
                HttpOsmAuthClient(
                    HttpClient(
                        MockEngine {
                            respond(
                                """{"version":"0.6","user":{"id":{},"display_name":"AdaMapper"}}""",
                                HttpStatusCode.OK,
                                headersOf(HttpHeaders.ContentType, "application/json"),
                            )
                        },
                    ),
                )
            assertEquals(
                OsmUserResult.User(OsmUser(id = null, displayName = "AdaMapper")),
                badIdWithNameClient.fetchUser(ServerDefaults.OSM_DEV_SERVER_URL, "tok"),
            )
        }
}
