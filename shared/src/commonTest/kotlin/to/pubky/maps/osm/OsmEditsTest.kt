package to.pubky.maps.osm

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.UserAgent
import io.ktor.client.request.preparePut
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.net.SignallingReadChannel
import to.pubky.maps.place.Wheelchair
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.filterOsmPlaceCategories
import to.pubky.maps.search.osmPlaceCategories
import to.pubky.maps.search.searchUserAgent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OsmEditsTest {
    private val bakery = OsmEditTarget(OsmId(OsmType.Node, 270803095), "Conditorei Schober", GeoPoint(47.3722, 8.5446))
    private val cafe = OsmEditTarget(OsmId(OsmType.Way, 9001), "Café Central", GeoPoint(47.3730, 8.5450))
    private val farShop = OsmEditTarget(OsmId(OsmType.Node, 9002), "Berlin Shop", GeoPoint(52.5200, 13.4050))
    private val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")

    private class RecordedCall(
        val method: HttpMethod,
        val path: String,
        val body: String,
        val auth: String?,
        val userAgent: String?,
    )

    private fun nodeJson(
        id: Long = 270803095,
        version: Long = 4,
        visible: Boolean = true,
        tags: Map<String, String> = mapOf("name" to "Conditorei Schober", "shop" to "bakery", "roof:shape" to "gabled"),
    ): String {
        val tagEntries = tags.entries.joinToString(",") { (k, v) -> "\"$k\":\"$v\"" }
        return buildString {
            append("""{"version":"0.6","elements":[{"type":"node","id":$id,"lat":47.3722015,"lon":8.5446025,""")
            append(""""version":$version,"visible":$visible,"tags":{$tagEntries}}]}""")
        }
    }

    @Test
    fun updatesChangedTagsPreservesUnknownTagsAndSendsSurveyOnlyWhenChecked() =
        runTest {
            val calls = mutableListOf<RecordedCall>()
            val engine =
                MockEngine { request ->
                    val body = (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
                    calls +=
                        RecordedCall(
                            request.method,
                            request.url.encodedPath,
                            body,
                            request.headers[HttpHeaders.Authorization],
                            request.headers[HttpHeaders.UserAgent],
                        )
                    when {
                        request.method == HttpMethod.Get && request.url.encodedPath == "/api/0.6/node/270803095.json" -> {
                            respond(nodeJson(), HttpStatusCode.OK, jsonHeaders)
                        }

                        request.method == HttpMethod.Put && request.url.encodedPath == "/api/0.6/changeset/create" -> {
                            respond("8801", HttpStatusCode.OK)
                        }

                        request.method == HttpMethod.Put && request.url.encodedPath == "/api/0.6/node/270803095" -> {
                            respond("5", HttpStatusCode.OK)
                        }

                        request.method == HttpMethod.Put && request.url.encodedPath == "/api/0.6/changeset/8801/close" -> {
                            respond("", HttpStatusCode.OK)
                        }

                        else -> {
                            error("Unexpected ${request.method} ${request.url.encodedPath}")
                        }
                    }
                }
            val client = HttpClient(engine) { install(UserAgent) { agent = searchUserAgent("0.3.0") } }
            val edits =
                HttpOsmEdits(
                    client = client,
                    appVersion = "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "secret-token") },
                )

            val initial = mapOf("name" to "Conditorei Schober", "shop" to "bakery", "roof:shape" to "gabled")
            val form =
                OsmPlaceFormState.fromOsmTags(initial).copy(
                    openingHours = "Mo-Fr 08:00-18:00",
                    wheelchair = Wheelchair.Yes,
                    vegan = OsmDietChoice.Yes,
                    payments = mapOf(OsmPaymentKind.Cash to true),
                    surveyed = true,
                )
            val (patch, changes) = buildOsmPlaceDiff(initial, form)
            val comment = buildOsmChangesetComment(bakery.name, changes, closedForGood = false)
            val answer = edits.submit(bakery, patch, comment, surveyed = true)

            val sent = assertIs<OsmEditAnswer.Sent>(answer)
            assertEquals(5L, sent.newVersion)
            assertEquals("gabled", sent.mergedTags["roof:shape"])
            assertEquals("Mo-Fr 08:00-18:00", sent.mergedTags["opening_hours"])
            assertEquals("yes", sent.mergedTags["wheelchair"])

            assertEquals(4, calls.size)
            assertEquals("PubkyMaps/0.3.0", calls[1].userAgent)
            assertEquals("Bearer secret-token", calls[1].auth)
            assertTrue(calls[1].body.contains("""<tag k="created_by" v="Pubky Maps 0.3.0"/>"""))
            assertTrue(calls[1].body.contains("""<tag k="source" v="survey"/>"""))
            assertTrue(calls[1].body.contains("""<tag k="comment" v="$comment"/>"""))

            val elementXml = calls[2].body
            assertTrue(elementXml.contains("""<node id="270803095" changeset="8801" version="4" lat="47.3722015" lon="8.5446025">"""))
            assertTrue(elementXml.contains("""<tag k="roof:shape" v="gabled"/>"""))
            assertTrue(elementXml.contains("""<tag k="opening_hours" v="Mo-Fr 08:00-18:00"/>"""))
            assertTrue(elementXml.contains("""<tag k="wheelchair" v="yes"/>"""))
            assertTrue(elementXml.contains("""<tag k="diet:vegan" v="yes"/>"""))
            assertTrue(elementXml.contains("""<tag k="payment:cash" v="yes"/>"""))
        }

    @Test
    fun omitsSourceSurveyWhenUserDidNotCheckSurveyed() =
        runTest {
            val csBodies = mutableListOf<String>()
            val engine =
                MockEngine { request ->
                    val body = (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
                    if (request.url.encodedPath == "/api/0.6/changeset/create") csBodies += body
                    when {
                        request.method == HttpMethod.Get -> respond(nodeJson(), HttpStatusCode.OK, jsonHeaders)
                        request.url.encodedPath.endsWith("/create") -> respond("99", HttpStatusCode.OK)
                        request.url.encodedPath.endsWith("/close") -> respond("", HttpStatusCode.OK)
                        else -> respond("5", HttpStatusCode.OK)
                    }
                }
            val edits =
                HttpOsmEdits(
                    HttpClient(engine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            val patch = OsmEditPatch(setTags = mapOf("phone" to "+41 44 123 45 67"))
            edits.submit(bakery, patch, "Update phone", surveyed = false)
            assertFalse(csBodies.single().contains("source"))
        }

    @Test
    fun closedForGoodMovesPrimaryTagToDisusedWithoutDeletingObject() =
        runTest {
            val elementBodies = mutableListOf<String>()
            val engine =
                MockEngine { request ->
                    val body = (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
                    if (request.url.encodedPath == "/api/0.6/node/270803095" && request.method == HttpMethod.Put) {
                        elementBodies += body
                    }
                    when {
                        request.method == HttpMethod.Get -> {
                            respond(
                                nodeJson(
                                    tags =
                                        mapOf(
                                            "name" to "Conditorei Schober",
                                            "shop" to "bakery",
                                            "opening_hours" to "Mo-Fr 08:00-18:00",
                                            "addr:street" to "Napfgasse",
                                        ),
                                ),
                                HttpStatusCode.OK,
                                jsonHeaders,
                            )
                        }

                        request.url.encodedPath.endsWith("/create") -> {
                            respond("42", HttpStatusCode.OK)
                        }

                        request.url.encodedPath.endsWith("/close") -> {
                            respond("", HttpStatusCode.OK)
                        }

                        else -> {
                            respond("5", HttpStatusCode.OK)
                        }
                    }
                }
            val edits =
                HttpOsmEdits(
                    HttpClient(engine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            val patch = OsmEditPatch(closedForGood = true, expectedPrimaryKey = "shop", expectedPrimaryValue = "bakery")
            val answer = assertIs<OsmEditAnswer.Sent>(edits.submit(bakery, patch, "Mark closed for good", surveyed = false))
            assertNull(answer.mergedTags["shop"])
            assertNull(answer.mergedTags["opening_hours"])
            assertEquals("bakery", answer.mergedTags["disused:shop"])
            assertEquals("Napfgasse", answer.mergedTags["addr:street"])
            assertTrue(elementBodies.single().contains("""<tag k="disused:shop" v="bakery"/>"""))
            assertFalse(elementBodies.single().contains("""k="shop""""))
        }

    @Test
    fun conflictOnFreshReadNeverOpensChangesetOrOverwrites() =
        runTest {
            var openedChangeset = false
            val engine =
                MockEngine { request ->
                    if (request.url.encodedPath.contains("changeset")) openedChangeset = true
                    respond(
                        nodeJson(
                            version = 7,
                            tags = mapOf("name" to "Conditorei Schober", "opening_hours" to "Mo-Su 09:00-19:00"),
                        ),
                        HttpStatusCode.OK,
                        jsonHeaders,
                    )
                }
            val edits =
                HttpOsmEdits(
                    HttpClient(engine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            val patch =
                OsmEditPatch(
                    setTags = mapOf("opening_hours" to "Mo-Fr 08:00-18:00"),
                    expectedOld = mapOf("opening_hours" to "Mo-Fr 09:00-17:00"),
                )
            val conflict = assertIs<OsmEditAnswer.Conflict>(edits.submit(bakery, patch, "Update hours", surveyed = false))
            assertFalse(openedChangeset)
            assertEquals(1, conflict.conflicts.size)
            assertEquals("Mo-Fr 08:00-18:00", conflict.conflicts.single().yourValue)
            assertEquals("Mo-Su 09:00-19:00", conflict.conflicts.single().currentOsmValue)
        }

    @Test
    fun server409ConflictReturnsLiveElementWithoutRetrying() =
        runTest {
            var getCount = 0
            var putCount = 0
            var closedChangeset = false
            val engine =
                MockEngine { request ->
                    when {
                        request.method == HttpMethod.Get -> {
                            getCount++
                            val ver = if (getCount == 1) 4L else 5L
                            val hrs = if (getCount == 1) "Mo-Fr 09:00-17:00" else "Mo-Sa 08:00-20:00"
                            respond(nodeJson(version = ver, tags = mapOf("opening_hours" to hrs)), HttpStatusCode.OK, jsonHeaders)
                        }

                        request.url.encodedPath.endsWith("/create") -> {
                            respond("77", HttpStatusCode.OK)
                        }

                        request.url.encodedPath.endsWith("/close") -> {
                            closedChangeset = true
                            respond("", HttpStatusCode.OK)
                        }

                        else -> {
                            putCount++
                            respond("Version mismatch", HttpStatusCode.Conflict)
                        }
                    }
                }
            val edits =
                HttpOsmEdits(
                    HttpClient(engine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            val patch =
                OsmEditPatch(
                    setTags = mapOf("opening_hours" to "Mo-Fr 08:00-18:00"),
                    expectedOld = mapOf("opening_hours" to "Mo-Fr 09:00-17:00"),
                )
            val conflict = assertIs<OsmEditAnswer.Conflict>(edits.submit(bakery, patch, "Update hours", surveyed = false))
            assertEquals(1, putCount)
            assertTrue(closedChangeset)
            assertEquals(5L, conflict.liveElement?.version)
            assertEquals("Mo-Sa 08:00-20:00", conflict.liveElement?.tags?.get("opening_hours"))
        }

    @Test
    fun deleted410AndUnauthorized401AreReportedAndRejectedTokenIsCleared() =
        runTest {
            var rejected: String? = null
            val deletedEngine = MockEngine { respond("", HttpStatusCode.Gone) }
            val deletedEdits =
                HttpOsmEdits(
                    HttpClient(deletedEngine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            assertEquals(OsmEditAnswer.Deleted, deletedEdits.submit(bakery, OsmEditPatch(setTags = mapOf("phone" to "123")), "c", false))

            val authEngine =
                MockEngine { request ->
                    when {
                        request.method == HttpMethod.Get -> respond(nodeJson(), HttpStatusCode.OK, jsonHeaders)
                        else -> respond("", HttpStatusCode.Unauthorized)
                    }
                }
            val authEdits =
                HttpOsmEdits(
                    HttpClient(authEngine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "revoked-token") },
                    onUnauthorized = { rejected = it },
                )
            assertEquals(OsmEditAnswer.Unauthorized, authEdits.submit(bakery, OsmEditPatch(setTags = mapOf("phone" to "123")), "c", false))
            assertEquals("revoked-token", rejected)
        }

    @Test
    fun nearbyBatchSharesOneChangesetWhileDistantPlaceGetsItsOwn() =
        runTest {
            var changesets = 0
            val elementChangesets = mutableListOf<String>()
            val engine =
                MockEngine { request ->
                    when {
                        request.method == HttpMethod.Get && request.url.encodedPath == "/api/0.6/node/270803095.json" -> {
                            respond(nodeJson(270803095, 4, true, mapOf("shop" to "bakery")), HttpStatusCode.OK, jsonHeaders)
                        }

                        request.method == HttpMethod.Get && request.url.encodedPath == "/api/0.6/way/9001.json" -> {
                            respond(
                                """{"version":"0.6","elements":[{"type":"way","id":9001,"version":2,"visible":true,"nodes":[1,2],"tags":{"amenity":"cafe"}}]}""",
                                HttpStatusCode.OK,
                                jsonHeaders,
                            )
                        }

                        request.method == HttpMethod.Get && request.url.encodedPath == "/api/0.6/node/9002.json" -> {
                            respond(nodeJson(9002, 1, true, mapOf("shop" to "books")), HttpStatusCode.OK, jsonHeaders)
                        }

                        request.url.encodedPath == "/api/0.6/changeset/create" -> {
                            changesets++
                            respond("${100 + changesets}", HttpStatusCode.OK)
                        }

                        request.url.encodedPath.endsWith("/close") -> {
                            respond("", HttpStatusCode.OK)
                        }

                        else -> {
                            val body = (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
                            elementChangesets += Regex("""changeset="(\d+)"""").find(body)!!.groupValues[1]
                            respond("5", HttpStatusCode.OK)
                        }
                    }
                }
            val edits =
                HttpOsmEdits(
                    HttpClient(engine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            val batch =
                listOf(
                    OsmEditBatchItem("1", bakery, OsmEditPatch(setTags = mapOf("phone" to "111")), "c1", surveyed = false),
                    OsmEditBatchItem("2", cafe, OsmEditPatch(setTags = mapOf("phone" to "222")), "c2", surveyed = false),
                    OsmEditBatchItem("3", farShop, OsmEditPatch(setTags = mapOf("phone" to "333")), "c3", surveyed = false),
                )
            val answers = edits.submitBatch(batch)
            assertEquals(2, changesets)
            assertEquals(listOf("101", "101", "102"), elementChangesets)
            assertTrue(answers.values.all { it is OsmEditAnswer.Sent })
        }

    @Test
    fun offlineConnectFailureIsUnreachableAndPutTimeoutIsNoAnswer() =
        runTest {
            val offlineEngine = MockEngine { throw ConnectTimeoutException("offline") }
            val offlineEdits =
                HttpOsmEdits(
                    HttpClient(offlineEngine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            assertEquals(OsmEditAnswer.Unreachable, offlineEdits.submit(bakery, OsmEditPatch(setTags = mapOf("phone" to "1")), "c", false))

            val slowPutEngine =
                MockEngine { request ->
                    when {
                        request.method == HttpMethod.Get -> respond(nodeJson(), HttpStatusCode.OK, jsonHeaders)
                        request.url.encodedPath.endsWith("/create") -> respond("1", HttpStatusCode.OK)
                        else -> throw HttpRequestTimeoutException(request.url.toString(), 15_000)
                    }
                }
            val slowEdits =
                HttpOsmEdits(
                    HttpClient(slowPutEngine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            assertEquals(OsmEditAnswer.NoAnswer, slowEdits.submit(bakery, OsmEditPatch(setTags = mapOf("phone" to "1")), "c", false))
        }

    @Test
    fun xmlEscapingAndFormValidationWork() {
        val escaped = xmlEscape("""Cafe "A & B" <1>'s""")
        assertEquals("Cafe &quot;A &amp; B&quot; &lt;1&gt;&apos;s", escaped)
        assertFalse(validateOsmPlaceForm(OsmPlaceFormState(phone = "not-a-phone")).valid)
        assertFalse(validateOsmPlaceForm(OsmPlaceFormState(website = "not valid url")).valid)
        assertTrue(validateOsmPlaceForm(OsmPlaceFormState(openingHours = "Mo-Fr 08:00-18:00", phone = "+41 44 123 45 67")).valid)
    }

    @Test
    fun samePlaceBatchEditsAdvanceVersionAndHttp409ReturnsTagConflicts() =
        runTest {
            val versionsSent = mutableListOf<String>()
            val uploadedBodies = mutableListOf<String>()
            val engine =
                MockEngine { request ->
                    when {
                        request.method == HttpMethod.Get -> {
                            respond(
                                nodeJson(
                                    version = 4,
                                    tags = mapOf("shop" to "bakery", "opening_hours" to "Mo-Fr 09:00-17:00"),
                                ),
                                HttpStatusCode.OK,
                                jsonHeaders,
                            )
                        }

                        request.url.encodedPath == "/api/0.6/changeset/create" -> {
                            respond("201", HttpStatusCode.OK)
                        }

                        request.url.encodedPath.endsWith("/close") -> {
                            respond("", HttpStatusCode.OK)
                        }

                        else -> {
                            val body = (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
                            uploadedBodies += body
                            val ver = Regex("""version="(\d+)"""").find(body)!!.groupValues[1]
                            versionsSent += ver
                            respond("${ver.toLong() + 1}", HttpStatusCode.OK)
                        }
                    }
                }
            val edits =
                HttpOsmEdits(
                    HttpClient(engine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            val batch =
                listOf(
                    OsmEditBatchItem(
                        "e1",
                        bakery,
                        OsmEditPatch(setTags = mapOf("opening_hours" to "Mo-Fr 08:00-18:00")),
                        "c1",
                        surveyed = false,
                    ),
                    OsmEditBatchItem(
                        "e2",
                        bakery,
                        OsmEditPatch(setTags = mapOf("phone" to "+41 44 123 45 67")),
                        "c2",
                        surveyed = false,
                    ),
                )
            val answers = edits.submitBatch(batch)
            assertEquals(listOf("4", "5"), versionsSent)
            assertTrue(answers["e1"] is OsmEditAnswer.Sent)
            assertTrue(answers["e2"] is OsmEditAnswer.Sent)
            assertTrue(uploadedBodies[1].contains("""k="opening_hours" v="Mo-Fr 08:00-18:00""""))
            assertTrue(uploadedBodies[1].contains("""k="phone" v="+41 44 123 45 67""""))

            var getCount = 0
            val conflictEngine =
                MockEngine { request ->
                    when {
                        request.method == HttpMethod.Get -> {
                            getCount++
                            val tags =
                                if (getCount == 1) {
                                    mapOf("shop" to "bakery", "opening_hours" to "Mo-Fr 09:00-17:00")
                                } else {
                                    mapOf("shop" to "bakery", "opening_hours" to "Mo-Sa 07:00-19:00")
                                }
                            respond(nodeJson(version = if (getCount == 1) 4 else 5, tags = tags), HttpStatusCode.OK, jsonHeaders)
                        }

                        request.url.encodedPath == "/api/0.6/changeset/create" -> {
                            respond("202", HttpStatusCode.OK)
                        }

                        request.url.encodedPath.endsWith("/close") -> {
                            respond("", HttpStatusCode.OK)
                        }

                        else -> {
                            respond("Version mismatch", HttpStatusCode.Conflict)
                        }
                    }
                }
            val conflictEdits =
                HttpOsmEdits(
                    HttpClient(conflictEngine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            val conflictAns =
                conflictEdits.submit(
                    bakery,
                    OsmEditPatch(
                        setTags = mapOf("opening_hours" to "Mo-Fr 08:00-18:00"),
                        expectedOld = mapOf("opening_hours" to "Mo-Fr 09:00-17:00"),
                    ),
                    "c",
                    false,
                )
            val conflict = conflictAns as OsmEditAnswer.Conflict
            assertEquals(1, conflict.conflicts.size)
            assertEquals("Mo-Sa 07:00-19:00", conflict.conflicts.single().currentOsmValue)
        }

    @Test
    fun unauthorizedMidBatchMarksSiblingsUnauthorizedAndOfflineCloseWithoutPrimaryTagRefuses() =
        runTest {
            var unauthorizedCount = 0
            val engine =
                MockEngine { request ->
                    when {
                        request.method == HttpMethod.Get && request.url.encodedPath.endsWith("270803095.json") -> {
                            respond(nodeJson(tags = mapOf("public_transport" to "platform")), HttpStatusCode.OK, jsonHeaders)
                        }

                        request.method == HttpMethod.Get -> {
                            respond(nodeJson(), HttpStatusCode.OK, jsonHeaders)
                        }

                        request.url.encodedPath == "/api/0.6/changeset/create" -> {
                            respond("301", HttpStatusCode.OK)
                        }

                        request.url.encodedPath.endsWith("/close") -> {
                            respond("", HttpStatusCode.OK)
                        }

                        else -> {
                            respond("bad token", HttpStatusCode.Unauthorized)
                        }
                    }
                }
            val edits =
                HttpOsmEdits(
                    HttpClient(engine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                    onUnauthorized = { unauthorizedCount++ },
                )
            val nearNode = OsmEditTarget(OsmId(OsmType.Node, 270803099), "Near Café", GeoPoint(47.3728, 8.5448))
            val nearbySecond = OsmEditTarget(OsmId(OsmType.Node, 270803100), "Next Door", GeoPoint(47.3731, 8.5450))
            val answers =
                edits.submitBatch(
                    listOf(
                        OsmEditBatchItem("closed", bakery, OsmEditPatch(closedForGood = true), "close", surveyed = false),
                        OsmEditBatchItem("b1", nearNode, OsmEditPatch(setTags = mapOf("phone" to "111")), "c1", surveyed = false),
                        OsmEditBatchItem("b2", nearbySecond, OsmEditPatch(setTags = mapOf("phone" to "222")), "c2", surveyed = false),
                        OsmEditBatchItem("b3", farShop, OsmEditPatch(setTags = mapOf("phone" to "333")), "c3", surveyed = false),
                    ),
                )
            assertTrue(answers["closed"] is OsmEditAnswer.Refused)
            assertEquals(OsmEditAnswer.Unauthorized, answers["b1"])
            assertEquals(OsmEditAnswer.Unauthorized, answers["b2"])
            assertEquals(OsmEditAnswer.Unauthorized, answers["b3"])
            assertEquals(1, unauthorizedCount)
        }

    @Test
    fun websiteWithoutSchemeMatchesExistingHttpsWebsiteWithoutDiff() {
        val base = mapOf("shop" to "bakery", "website" to "https://schober.ch")
        val form = OsmPlaceFormState.fromOsmTags(base).copy(website = "schober.ch")
        val (patch, changes) = buildOsmPlaceDiff(base, form)
        assertTrue(patch.isEmpty)
        assertTrue(changes.isEmpty())
    }

    @Test
    fun offlineEditConflictsWithLiveValueAndContactKeysAndClosingConfirmedAgainstLiveKind() =
        runTest {
            val engine =
                MockEngine { request ->
                    if (request.method == HttpMethod.Get) {
                        respond(
                            nodeJson(
                                version = 3,
                                tags =
                                    mapOf(
                                        "shop" to "bakery",
                                        "opening_hours" to "Mo-Su 09:00-19:00",
                                        "contact:phone" to "+41 44 999 88 77",
                                        "contact:website" to "https://old.example",
                                    ),
                            ),
                            HttpStatusCode.OK,
                            jsonHeaders,
                        )
                    } else {
                        error("Unexpected write without baseline confirmation: ${request.method} ${request.url.encodedPath}")
                    }
                }
            val edits =
                HttpOsmEdits(
                    HttpClient(engine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )

            val (hoursPatch, _) = buildOsmPlaceDiff(null, OsmPlaceFormState(openingHours = "Mo-Fr 08:00-18:00"))
            val hoursConflict = assertIs<OsmEditAnswer.Conflict>(edits.submit(bakery, hoursPatch, "hours", false))
            assertEquals("Mo-Su 09:00-19:00", hoursConflict.conflicts.single().currentOsmValue)

            val (phonePatch, _) = buildOsmPlaceDiff(null, OsmPlaceFormState(phone = "+41 44 111 22 33"))
            val phoneConflict = assertIs<OsmEditAnswer.Conflict>(edits.submit(bakery, phonePatch, "phone", false))
            assertEquals("+41 44 999 88 77", phoneConflict.conflicts.single().currentOsmValue)

            val (sitePatch, _) = buildOsmPlaceDiff(null, OsmPlaceFormState(website = "https://new.example"))
            val siteConflict = assertIs<OsmEditAnswer.Conflict>(edits.submit(bakery, sitePatch, "website", false))
            assertEquals("https://old.example", siteConflict.conflicts.single().currentOsmValue)

            val (closePatch, _) = buildOsmPlaceDiff(null, OsmPlaceFormState(closedForGood = true))
            val closeConflict = assertIs<OsmEditAnswer.Conflict>(edits.submit(bakery, closePatch, "close", false))
            assertEquals("shop=bakery", closeConflict.conflicts.single().currentOsmValue)
        }

    @Test
    fun closingCafeBakeryMovesAllPrimaryPoiKeysToDisusedAndShowsAllInReview() {
        val base =
            mapOf(
                "name" to "Bäcker Café",
                "shop" to "bakery",
                "amenity" to "cafe",
                "opening_hours" to "24/7",
                "addr:street" to "Marktgasse",
            )
        val (patch, changes) = buildOsmPlaceDiff(base, OsmPlaceFormState.fromOsmTags(base).copy(closedForGood = true))
        assertEquals("shop=bakery, amenity=cafe", changes.single().oldDisplay)

        val merged = patch.applyTo(base)
        assertNull(merged["shop"])
        assertNull(merged["amenity"])
        assertNull(merged["opening_hours"])
        assertEquals("bakery", merged["disused:shop"])
        assertEquals("cafe", merged["disused:amenity"])
        assertEquals("Marktgasse", merged["addr:street"])
    }

    @Test
    fun xmlEscapePreservesTabsAndLineBreaksByteForByte() {
        assertEquals("line1&#10;line2&#13;&#10;&#9;indented", xmlEscape("line1\nline2\r\n\tindented"))
        val snap =
            OsmElementSnapshot(
                osm = bakery.osm,
                version = 4,
                latText = "47.3722",
                lonText = "8.5446",
                tags = mapOf("shop" to "bakery", "note" to "First line\nSecond\tcol\r"),
            )
        val xml = elementUpdateXml(snap, 10L, snap.tags + ("phone" to "+41 44 123 45 67"))
        assertTrue(xml.contains("""<tag k="note" v="First line&#10;Second&#9;col&#13;"/>"""))
    }

    @Test
    fun malformedWayNodeOrRelationMemberFailsInsteadOfShorteningAndDeletedNodeWithoutCoordsIsDeleted() {
        val wayJson =
            """{"version":"0.6","elements":[{"type":"way","id":9001,"version":2,"visible":true,""" +
                """"nodes":[10,"bad",20],"tags":{"amenity":"cafe"}}]}"""
        assertNull(parseOsmElementJson(cafe.osm, wayJson))

        val relOsm = OsmId(OsmType.Relation, 777)
        val relJson =
            """{"version":"0.6","elements":[{"type":"relation","id":777,"version":3,"visible":true,""" +
                """"members":[{"type":"node","ref":1,"role":"stop"},{"type":"way","role":"inner"}],"tags":{"name":"Route"}}]}"""
        assertNull(parseOsmElementJson(relOsm, relJson))

        val deletedNodeJson = """{"version":"0.6","elements":[{"type":"node","id":270803095,"version":8,"visible":false}]}"""
        val deletedSnap = parseOsmElementJson(bakery.osm, deletedNodeJson)
        assertFalse(deletedSnap!!.visible)
    }

    @Test
    fun untouchedInvalidFieldsDoNotBlockReviewAndSemicolonListsAndHttpsLengthWork() {
        val quirkyBase =
            mapOf(
                "shop" to "bakery",
                "phone" to "ask at counter",
                "website" to "ftp://legacy.example",
            )
        // Untouched quirky tags stay valid when editing another field.
        val editedOther = OsmPlaceFormState.fromOsmTags(quirkyBase).copy(wheelchair = Wheelchair.Yes)
        assertTrue(validateOsmPlaceForm(editedOther, quirkyBase).valid)

        // Semicolon-separated phone and website lists are valid.
        val multiForm =
            OsmPlaceFormState(
                phone = "+41 44 111 22 33; +41 44 222 33 44",
                website = "a.example; b.example",
            )
        assertTrue(validateOsmPlaceForm(multiForm).valid)
        val (patch, _) = buildOsmPlaceDiff(emptyMap(), multiForm)
        assertEquals("https://a.example;https://b.example", patch.setTags["website"])

        // 250-char schemeless URL exceeds 255 once "https://" is added.
        val borderlineUrl = "example.com/" + "a".repeat(238)
        assertEquals(250, borderlineUrl.length)
        assertFalse(validateOsmPlaceForm(OsmPlaceFormState(website = borderlineUrl)).valid)
    }

    @Test
    fun bothPhoneAndContactPhonePresentUpdatesSameOrKeepsDifferentSecondNumber() {
        val sameBase = mapOf("shop" to "bakery", "phone" to "+41 44 111 22 33", "contact:phone" to "+41 44 111 22 33")
        val (samePatch, _) = buildOsmPlaceDiff(sameBase, OsmPlaceFormState.fromOsmTags(sameBase).copy(phone = "+41 44 555 66 77"))
        assertEquals("+41 44 555 66 77", samePatch.setTags["phone"])
        assertEquals("+41 44 555 66 77", samePatch.setTags["contact:phone"])

        val diffBase = mapOf("shop" to "bakery", "phone" to "+41 44 111 22 33", "contact:phone" to "+41 44 999 88 77")
        val (diffPatch, _) = buildOsmPlaceDiff(diffBase, OsmPlaceFormState.fromOsmTags(diffBase).copy(phone = "+41 44 555 66 77"))
        assertEquals("+41 44 555 66 77", diffPatch.setTags["phone"])
        assertFalse("contact:phone" in diffPatch.setTags)
        assertFalse("contact:phone" in diffPatch.removeTags)

        val (clearDiffPatch, _) = buildOsmPlaceDiff(diffBase, OsmPlaceFormState.fromOsmTags(diffBase).copy(phone = ""))
        assertTrue("phone" in clearDiffPatch.removeTags)
        assertFalse("contact:phone" in clearDiffPatch.removeTags)
    }

    @Test
    fun unknownChipValuesShowRawValueInBeforeColumn() {
        val base =
            mapOf(
                "shop" to "bakery",
                "wheelchair" to "unknown",
                "diet:vegan" to "mostly",
                "payment:credit_cards" to "visa",
            )
        val form =
            OsmPlaceFormState.fromOsmTags(base).copy(
                wheelchair = Wheelchair.Yes,
                vegan = OsmDietChoice.Yes,
                payments = mapOf(OsmPaymentKind.CreditCards to true),
            )
        val (_, changes) = buildOsmPlaceDiff(base, form)
        val byKey = changes.associateBy { it.key }
        assertEquals("unknown", byKey["wheelchair"]?.oldDisplay)
        assertEquals("mostly", byKey["diet:vegan"]?.oldDisplay)
        assertEquals("visa", byKey["payment:credit_cards"]?.oldDisplay)
    }

    @Test
    fun submitBatchRejectsAccountMismatchBeforeSending() =
        runTest {
            var hitNetwork = false
            val engine =
                MockEngine {
                    hitNetwork = true
                    respond("", HttpStatusCode.OK)
                }
            val edits =
                HttpOsmEdits(
                    HttpClient(engine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok-b", userId = 202L) },
                )
            val ans =
                edits.submitBatch(
                    listOf(
                        OsmEditBatchItem(
                            "e1",
                            bakery,
                            OsmEditPatch(setTags = mapOf("phone" to "123")),
                            "c",
                            surveyed = false,
                            expectedServerUrl = "https://api.osm.test",
                            expectedUserId = 101L,
                        ),
                    ),
                )
            assertFalse(hitNetwork)
            assertEquals(OsmEditAnswer.Unauthorized, ans["e1"])
        }

    @Test
    fun unauthorized401OnInitialLiveFetchClearsTokenAndReturnsUnauthorized() =
        runTest {
            var rejected: String? = null
            val engine = MockEngine { respond("", HttpStatusCode.Unauthorized) }
            val edits =
                HttpOsmEdits(
                    HttpClient(engine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "expired-tok", userId = 42L) },
                    onUnauthorized = { rejected = it },
                )
            val ans = edits.submit(bakery, OsmEditPatch(setTags = mapOf("phone" to "123")), "c", false)
            assertEquals(OsmEditAnswer.Unauthorized, ans)
            assertEquals("expired-tok", rejected)
        }

    @Test
    fun submitBatchRejectsUnknownIdsAndUsesOwnEarlierEditAsBaseline() =
        runTest {
            var hitNetwork = false
            val noMatchEngine =
                MockEngine {
                    hitNetwork = true
                    respond("", HttpStatusCode.OK)
                }
            val unknownEdits =
                HttpOsmEdits(
                    HttpClient(noMatchEngine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok-b", userId = null) },
                )
            val rejected =
                unknownEdits.submitBatch(
                    listOf(
                        OsmEditBatchItem(
                            "e1",
                            bakery,
                            OsmEditPatch(setTags = mapOf("phone" to "+41 44 111 22 33"), hasBaseline = false),
                            "c1",
                            surveyed = false,
                            expectedServerUrl = "https://api.osm.test",
                            expectedUserId = null,
                        ),
                    ),
                )
            assertFalse(hitNetwork)
            assertEquals(OsmEditAnswer.Unauthorized, rejected["e1"])

            val uploaded = mutableListOf<String>()
            var currentTags = mapOf("shop" to "bakery")
            var currentVersion = 4L
            val okEngine =
                MockEngine { request ->
                    when {
                        request.method == HttpMethod.Get -> {
                            respond(nodeJson(version = currentVersion, tags = currentTags), HttpStatusCode.OK, jsonHeaders)
                        }

                        request.url.encodedPath == "/api/0.6/changeset/create" -> {
                            respond("501", HttpStatusCode.OK)
                        }

                        request.url.encodedPath.endsWith("/close") -> {
                            respond("", HttpStatusCode.OK)
                        }

                        else -> {
                            val body = (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
                            uploaded += body
                            currentVersion++
                            val phone = Regex("""k="phone" v="([^"]+)"""").find(body)?.groupValues?.get(1)
                            if (phone != null) currentTags = currentTags + ("phone" to phone)
                            respond(currentVersion.toString(), HttpStatusCode.OK)
                        }
                    }
                }
            val batchEdits =
                HttpOsmEdits(
                    HttpClient(okEngine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            val twoOffline =
                listOf(
                    OsmEditBatchItem(
                        "e1",
                        bakery,
                        OsmEditPatch(setTags = mapOf("phone" to "+41 44 111 22 33"), hasBaseline = false),
                        "c1",
                        surveyed = false,
                    ),
                    OsmEditBatchItem(
                        "e2",
                        bakery,
                        OsmEditPatch(setTags = mapOf("phone" to "+41 44 111 22 44"), hasBaseline = false),
                        "c2",
                        surveyed = false,
                    ),
                )
            val ans = batchEdits.submitBatch(twoOffline)
            assertIs<OsmEditAnswer.Sent>(ans["e1"])
            assertIs<OsmEditAnswer.Sent>(ans["e2"])
            assertTrue(uploaded.last().contains("""k="phone" v="+41 44 111 22 44""""))

            // When live OSM already carries somebody else's phone, both offline edits conflict with that value.
            val conflictEngine =
                MockEngine { request ->
                    when {
                        request.method == HttpMethod.Get -> {
                            respond(
                                nodeJson(version = 4, tags = mapOf("shop" to "bakery", "phone" to "+41 44 999 88 77")),
                                HttpStatusCode.OK,
                                jsonHeaders,
                            )
                        }

                        else -> {
                            error("Unexpected ${request.method} ${request.url.encodedPath}")
                        }
                    }
                }
            val conflictEdits =
                HttpOsmEdits(
                    HttpClient(conflictEngine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            val conflictAns = conflictEdits.submitBatch(twoOffline)
            val c1 = assertIs<OsmEditAnswer.Conflict>(conflictAns["e1"])
            val c2 = assertIs<OsmEditAnswer.Conflict>(conflictAns["e2"])
            assertEquals("+41 44 999 88 77", c1.conflicts.single().currentOsmValue)
            assertEquals("+41 44 999 88 77", c2.conflicts.single().currentOsmValue)
        }

    @Test
    fun cancellingDuringRefusedErrorBodyReadPropagatesCancellationInsteadOfRefused() =
        runTest {
            val bodyStarted = CompletableDeferred<Unit>()
            val readFirstChunkDrained = CompletableDeferred<Unit>()
            val engine =
                MockEngine { request ->
                    when {
                        request.method == HttpMethod.Get -> {
                            respond(nodeJson(), HttpStatusCode.OK, jsonHeaders)
                        }

                        request.url.encodedPath == "/api/0.6/changeset/create" -> {
                            val stream =
                                backgroundScope
                                    .writer {
                                        channel.writeFully("partial ".encodeToByteArray())
                                        channel.flush()
                                        bodyStarted.complete(Unit)
                                        awaitCancellation()
                                    }.channel
                            respond(
                                content = SignallingReadChannel(stream, readFirstChunkDrained),
                                status = HttpStatusCode.BadRequest,
                            )
                        }

                        else -> {
                            error("Unexpected ${request.method} ${request.url.encodedPath}")
                        }
                    }
                }
            val client = HttpClient(engine)
            val edits =
                HttpOsmEdits(
                    client,
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            var readThrewCancellation = false
            val readJob =
                launch {
                    client.preparePut("https://api.osm.test/api/0.6/changeset/create").execute { response ->
                        try {
                            edits.readOsmError(response)
                        } catch (e: CancellationException) {
                            readThrewCancellation = true
                            throw e
                        }
                    }
                }
            bodyStarted.await()
            readFirstChunkDrained.await()
            readJob.cancel()
            readJob.join()
            assertTrue(readFirstChunkDrained.isCompleted, "readOsmError did not start draining error body before cancel")
            assertTrue(readThrewCancellation, "readOsmError swallowed CancellationException")

            val bodyStartedSubmit = CompletableDeferred<Unit>()
            val submitFirstChunkDrained = CompletableDeferred<Unit>()
            val submitEngine =
                MockEngine { request ->
                    when {
                        request.method == HttpMethod.Get -> {
                            respond(nodeJson(), HttpStatusCode.OK, jsonHeaders)
                        }

                        request.url.encodedPath == "/api/0.6/changeset/create" -> {
                            val stream =
                                backgroundScope
                                    .writer {
                                        channel.writeFully("partial ".encodeToByteArray())
                                        channel.flush()
                                        bodyStartedSubmit.complete(Unit)
                                        awaitCancellation()
                                    }.channel
                            respond(
                                content = SignallingReadChannel(stream, submitFirstChunkDrained),
                                status = HttpStatusCode.BadRequest,
                            )
                        }

                        else -> {
                            error("Unexpected ${request.method} ${request.url.encodedPath}")
                        }
                    }
                }
            val submitEdits =
                HttpOsmEdits(
                    HttpClient(submitEngine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            var returnedAnswer: OsmEditAnswer? = null
            var caughtCancellation = false
            val job =
                launch {
                    try {
                        returnedAnswer =
                            submitEdits.submit(bakery, OsmEditPatch(setTags = mapOf("phone" to "+41 44 123 45 67")), "c", false)
                    } catch (_: CancellationException) {
                        caughtCancellation = true
                    }
                }
            bodyStartedSubmit.await()
            submitFirstChunkDrained.await()
            job.cancel()
            job.join()

            assertTrue(submitFirstChunkDrained.isCompleted, "submit did not start draining error body before cancel")
            assertTrue(caughtCancellation, "expected CancellationException, got answer=$returnedAnswer")
            assertNull(returnedAnswer)
        }

    @Test
    fun parseOsmNearbyMapJsonResolvesNodesWaysRelationsAndSkipsRoads() {
        val origin = GeoPoint(47.3722, 8.5446)
        val mapJson =
            """
            {
              "version": "0.6",
              "elements": [
                {"type":"node","id":1,"lat":47.3722,"lon":8.5446,"tags":{"name":"Café Luna","amenity":"cafe"}},
                {"type":"node","id":10,"lat":47.3723,"lon":8.5447},
                {"type":"node","id":11,"lat":47.3723,"lon":8.5448},
                {"type":"way","id":20,"nodes":[10,11],"tags":{"name":"Boulangerie","shop":"bakery"}},
                {"type":"way","id":21,"nodes":[10,11],"tags":{"name":"Bahnhofstrasse","highway":"residential"}},
                {"type":"node","id":30,"lat":47.3800,"lon":8.5600,"tags":{"name":"Far Away","amenity":"restaurant"}}
              ]
            }
            """.trimIndent()
        val parsed = parseOsmNearbyMapJson(mapJson, origin)!!
        assertEquals(listOf(OsmId(OsmType.Node, 1), OsmId(OsmType.Way, 20)), parsed.map { it.osm })
        assertEquals("Café Luna", parsed[0].name)
        assertEquals("Café", parsed[0].categoryLabel)
        assertEquals("Bakery", parsed[1].categoryLabel)
    }

    @Test
    fun findNearbyPlaceMatchesFlagsSameNameOrNearbySameCategory() {
        val origin = GeoPoint(47.3722, 8.5446)
        val cafeCat = osmPlaceCategories().first { it.tag == OsmTag("amenity", "cafe") }
        val places =
            listOf(
                OsmNearbyPlace(
                    OsmId(OsmType.Node, 1),
                    "Café Luna",
                    "Café",
                    "amenity",
                    "cafe",
                    origin,
                    12.0,
                    mapOf(
                        "amenity" to "cafe",
                        "name" to "Café Luna",
                    ),
                ),
                OsmNearbyPlace(
                    OsmId(OsmType.Node, 2),
                    "Other Bistro",
                    "Café",
                    "amenity",
                    "cafe",
                    origin,
                    20.0,
                    mapOf(
                        "amenity" to "cafe",
                        "name" to "Other Bistro",
                    ),
                ),
                OsmNearbyPlace(
                    OsmId(OsmType.Node, 3),
                    "Park Bench",
                    "Bench",
                    "amenity",
                    "bench",
                    origin,
                    10.0,
                    mapOf("amenity" to "bench"),
                ),
            )
        val byName = findNearbyPlaceMatches(places, cafeCat, "Cafe Luna")
        assertTrue(byName.first { it.place.osm.id == 1L }.isLikelySame)
        assertFalse(byName.first { it.place.osm.id == 2L }.isLikelySame)
        assertFalse(byName.first { it.place.osm.id == 3L }.isLikelySame)

        val unnamedSameCategory = findNearbyPlaceMatches(places, cafeCat, "")
        assertTrue(unnamedSameCategory.first { it.place.osm.id == 1L }.isLikelySame)
        assertTrue(unnamedSameCategory.first { it.place.osm.id == 2L }.isLikelySame)
        assertFalse(unnamedSameCategory.first { it.place.osm.id == 3L }.isLikelySame)
    }

    @Test
    fun submitCreateChecksNearbyLiveAndCreatesNodeOrCatchesUnconfirmedDuplicate() =
        runTest {
            val pin = GeoPoint(47.3722, 8.5446)
            val createdXmls = mutableListOf<String>()
            val csXmls = mutableListOf<String>()
            val cleanEngine =
                MockEngine { request ->
                    val body = (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
                    when {
                        request.method == HttpMethod.Get && request.url.encodedPath == "/api/0.6/map" -> {
                            assertTrue(request.url.parameters["bbox"]?.contains(",") == true)
                            respond("""{"version":"0.6","elements":[]}""", HttpStatusCode.OK, jsonHeaders)
                        }

                        request.method == HttpMethod.Put && request.url.encodedPath == "/api/0.6/changeset/create" -> {
                            csXmls += body
                            respond("9901", HttpStatusCode.OK)
                        }

                        request.method == HttpMethod.Put && request.url.encodedPath == "/api/0.6/node/create" -> {
                            createdXmls += body
                            respond("777123", HttpStatusCode.OK)
                        }

                        request.method == HttpMethod.Put && request.url.encodedPath == "/api/0.6/changeset/9901/close" -> {
                            respond("", HttpStatusCode.OK)
                        }

                        else -> {
                            error("Unexpected ${request.method} ${request.url.encodedPath}")
                        }
                    }
                }
            val edits =
                HttpOsmEdits(
                    HttpClient(cleanEngine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            val target = OsmCreateTarget(pin, "Café Luna", "Café", "amenity", "cafe", nearbyConfirmed = true)
            val tags = mapOf("amenity" to "cafe", "name" to "Café Luna", "opening_hours" to "Mo-Fr 08:00-18:00")
            val sent = assertIs<OsmEditAnswer.Sent>(edits.submitCreate(target, tags, "Add Café Luna (Café)", surveyed = true))
            assertEquals(OsmId(OsmType.Node, 777123), sent.createdOsm)
            assertTrue(csXmls.single().contains("""<tag k="source" v="survey"/>"""))
            assertTrue(createdXmls.single().contains("""<node changeset="9901" lat="47.3722000" lon="8.5446000">"""))
            assertTrue(createdXmls.single().contains("""<tag k="amenity" v="cafe"/>"""))
            assertTrue(createdXmls.single().contains("""<tag k="name" v="Café Luna"/>"""))

            // When live OSM already has a matching café nearby not in confirmedOsmIds, submitCreate holds as NearbyDuplicate.
            val dupEngine =
                MockEngine { request ->
                    when {
                        request.method == HttpMethod.Get && request.url.encodedPath == "/api/0.6/map" -> {
                            respond(
                                """{"version":"0.6","elements":[{"type":"node","id":555,"lat":47.37221,"lon":8.54461,"tags":{"name":"Café Luna","amenity":"cafe"}}]}""",
                                HttpStatusCode.OK,
                                jsonHeaders,
                            )
                        }

                        else -> {
                            error("Must not create changeset when duplicate found: ${request.url.encodedPath}")
                        }
                    }
                }
            val dupEdits =
                HttpOsmEdits(
                    HttpClient(dupEngine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            val unconfirmedTarget = target.copy(nearbyConfirmed = false, confirmedOsmIds = emptySet())
            val dup = assertIs<OsmEditAnswer.NearbyDuplicate>(dupEdits.submitCreate(unconfirmedTarget, tags, "Add", surveyed = false))
            assertEquals(OsmId(OsmType.Node, 555), dup.matches.single().osm)

            // Even if confirmed OsmIds held Node/10, a brand-new Node/555 still triggers NearbyDuplicate.
            val staleConfirmed = target.copy(nearbyConfirmed = true, confirmedOsmIds = setOf("Node/10"))
            val dup2 = assertIs<OsmEditAnswer.NearbyDuplicate>(dupEdits.submitCreate(staleConfirmed, tags, "Add", surveyed = false))
            assertEquals(OsmId(OsmType.Node, 555), dup2.matches.single().osm)
        }

    @Test
    fun submitBatchGroupsNearbyEditAndCreateIntoSingleChangesetAndFiltersCategories() =
        runTest {
            val csComments = mutableListOf<String>()
            val engine =
                MockEngine { request ->
                    val body = (request.body as? OutgoingContent.ByteArrayContent)?.bytes()?.decodeToString().orEmpty()
                    when {
                        request.method == HttpMethod.Get && request.url.encodedPath == "/api/0.6/node/270803095.json" -> {
                            respond(nodeJson(), HttpStatusCode.OK, jsonHeaders)
                        }

                        request.method == HttpMethod.Get && request.url.encodedPath == "/api/0.6/map" -> {
                            respond("""{"version":"0.6","elements":[]}""", HttpStatusCode.OK, jsonHeaders)
                        }

                        request.method == HttpMethod.Put && request.url.encodedPath == "/api/0.6/changeset/create" -> {
                            csComments += body
                            respond("888", HttpStatusCode.OK)
                        }

                        request.method == HttpMethod.Put && request.url.encodedPath == "/api/0.6/node/270803095" -> {
                            respond("5", HttpStatusCode.OK)
                        }

                        request.method == HttpMethod.Put && request.url.encodedPath == "/api/0.6/node/create" -> {
                            respond("777999", HttpStatusCode.OK)
                        }

                        request.method == HttpMethod.Put && request.url.encodedPath.endsWith("/close") -> {
                            respond("", HttpStatusCode.OK)
                        }

                        else -> {
                            error("Unexpected ${request.method} ${request.url.encodedPath}")
                        }
                    }
                }
            val edits =
                HttpOsmEdits(
                    HttpClient(engine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            val batch =
                listOf(
                    OsmEditBatchItem(
                        "e1",
                        bakery,
                        OsmEditPatch(setTags = mapOf("phone" to "+41 44 111 22 33")),
                        "Update phone",
                        surveyed = true,
                    ),
                    OsmEditBatchItem(
                        id = "c1",
                        target = null,
                        patch = OsmEditPatch(setTags = mapOf("amenity" to "toilets")),
                        comment = "Add Toilets",
                        surveyed = true,
                        createTarget = OsmCreateTarget(GeoPoint(47.3725, 8.5448), null, "Toilets", "amenity", "toilets"),
                    ),
                )
            val ans = edits.submitBatch(batch)
            assertEquals(1, csComments.size)
            assertTrue(csComments.single().contains("Update and add 2 places near Conditorei Schober"))
            assertIs<OsmEditAnswer.Sent>(ans["e1"])
            val created = assertIs<OsmEditAnswer.Sent>(ans["c1"])
            assertEquals(OsmId(OsmType.Node, 777999), created.createdOsm)

            val filtered = filterOsmPlaceCategories("wc", languages = listOf("en"))
            assertTrue(filtered.any { it.tag == OsmTag("amenity", "toilets") })
        }

    @Test
    fun submitCreateUpload5xxIsNotTreatedAsPreUploadFailed() =
        runTest {
            val pin = GeoPoint(47.3722, 8.5446)
            val target = OsmCreateTarget(pin, "Café Luna", "Café", "amenity", "cafe", nearbyConfirmed = true)
            val tags = mapOf("amenity" to "cafe", "name" to "Café Luna")

            val upload500Engine =
                MockEngine { request ->
                    when {
                        request.method == HttpMethod.Get && request.url.encodedPath == "/api/0.6/map" -> {
                            respond("""{"version":"0.6","elements":[]}""", HttpStatusCode.OK, jsonHeaders)
                        }

                        request.method == HttpMethod.Put && request.url.encodedPath == "/api/0.6/changeset/create" -> {
                            respond("9901", HttpStatusCode.OK)
                        }

                        request.method == HttpMethod.Put && request.url.encodedPath == "/api/0.6/node/create" -> {
                            respond("Internal error", HttpStatusCode.InternalServerError)
                        }

                        request.method == HttpMethod.Put && request.url.encodedPath.endsWith("/close") -> {
                            respond("", HttpStatusCode.OK)
                        }

                        else -> {
                            error("Unexpected ${request.method} ${request.url.encodedPath}")
                        }
                    }
                }
            val upload500Edits =
                HttpOsmEdits(
                    HttpClient(upload500Engine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            val upload500Answer = upload500Edits.submitCreate(target, tags, "Add Café Luna", surveyed = false)
            assertEquals(OsmEditAnswer.MaybeSent, upload500Answer)

            // Broken connection during PUT /node/create also returns MaybeSent.
            val brokenUploadEngine =
                MockEngine { request ->
                    when {
                        request.method == HttpMethod.Get && request.url.encodedPath == "/api/0.6/map" -> {
                            respond("""{"version":"0.6","elements":[]}""", HttpStatusCode.OK, jsonHeaders)
                        }

                        request.method == HttpMethod.Put && request.url.encodedPath == "/api/0.6/changeset/create" -> {
                            respond("9901", HttpStatusCode.OK)
                        }

                        request.method == HttpMethod.Put && request.url.encodedPath == "/api/0.6/node/create" -> {
                            throw IOException("Connection reset by peer")
                        }

                        request.method == HttpMethod.Put && request.url.encodedPath.endsWith("/close") -> {
                            respond("", HttpStatusCode.OK)
                        }

                        else -> {
                            error("Unexpected ${request.method} ${request.url.encodedPath}")
                        }
                    }
                }
            val brokenUploadEdits =
                HttpOsmEdits(
                    HttpClient(brokenUploadEngine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            assertEquals(OsmEditAnswer.MaybeSent, brokenUploadEdits.submitCreate(target, tags, "Add Café Luna", surveyed = false))

            // Connect timeout before sending on PUT /node/create stays Unreachable.
            val connectTimeoutEdits =
                HttpOsmEdits(
                    HttpClient(
                        MockEngine { request ->
                            when {
                                request.method == HttpMethod.Get && request.url.encodedPath == "/api/0.6/map" -> {
                                    respond("""{"version":"0.6","elements":[]}""", HttpStatusCode.OK, jsonHeaders)
                                }

                                request.method == HttpMethod.Put && request.url.encodedPath == "/api/0.6/changeset/create" -> {
                                    respond("9901", HttpStatusCode.OK)
                                }

                                request.method == HttpMethod.Put && request.url.encodedPath == "/api/0.6/node/create" -> {
                                    throw ConnectTimeoutException("connect timed out")
                                }

                                request.method == HttpMethod.Put && request.url.encodedPath.endsWith("/close") -> {
                                    respond("", HttpStatusCode.OK)
                                }

                                else -> {
                                    error("Unexpected ${request.method} ${request.url.encodedPath}")
                                }
                            }
                        },
                    ),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            assertEquals(OsmEditAnswer.Unreachable, connectTimeoutEdits.submitCreate(target, tags, "Add Café Luna", surveyed = false))

            // Pre-upload 500 on GET /api/0.6/map or PUT /changeset/create stays OsmEditAnswer.Failed so it retries normally.
            val nearby500Edits =
                HttpOsmEdits(
                    HttpClient(
                        MockEngine { request ->
                            when {
                                request.method == HttpMethod.Get && request.url.encodedPath == "/api/0.6/map" -> {
                                    respond("Internal error", HttpStatusCode.InternalServerError)
                                }

                                else -> {
                                    error("Unexpected ${request.method} ${request.url.encodedPath}")
                                }
                            }
                        },
                    ),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            assertEquals(OsmEditAnswer.Failed, nearby500Edits.submitCreate(target, tags, "Add Café Luna", surveyed = false))
            val cs500Engine =
                MockEngine { request ->
                    when {
                        request.method == HttpMethod.Get && request.url.encodedPath == "/api/0.6/map" -> {
                            respond("""{"version":"0.6","elements":[]}""", HttpStatusCode.OK, jsonHeaders)
                        }

                        request.method == HttpMethod.Put && request.url.encodedPath == "/api/0.6/changeset/create" -> {
                            respond("Internal error", HttpStatusCode.InternalServerError)
                        }

                        else -> {
                            error("Unexpected ${request.method} ${request.url.encodedPath}")
                        }
                    }
                }
            val cs500Edits =
                HttpOsmEdits(
                    HttpClient(cs500Engine),
                    "0.3.0",
                    servers = { listOf("https://api.osm.test") },
                    auth = { OsmNoteAuth("https://api.osm.test", "tok") },
                )
            assertEquals(OsmEditAnswer.Failed, cs500Edits.submitCreate(target, tags, "Add Café Luna", surveyed = false))
        }

    @Test
    fun parseOsmNearbyMapJsonSkipsMalformedElementsAndOutOfRangeCoordinates() {
        val origin = GeoPoint(47.3722, 8.5446)
        assertNull(parseOsmNearbyMapJson("""{"elements":null}""", origin))
        assertNull(parseOsmNearbyMapJson("""{"elements":{}}""", origin))

        val mixed =
            """
            {
              "version": "0.6",
              "elements": [
                {"type":"node","id":1,"lat":999.0,"lon":8.5446,"tags":{"name":"Bad Lat","amenity":"cafe"}},
                {"type":"node","id":{"bad":1},"lat":47.3722,"lon":8.5446,"tags":{"name":"Bad Id","amenity":"cafe"}},
                {"type":"node","id":2,"lat":"not-a-num","lon":8.5446,"tags":{"name":"NaN Lat","amenity":"cafe"}},
                {"type":"node","id":3,"lat":47.3722,"lon":8.5446,"visible":"not-bool","tags":{"name":"Café Luna","amenity":"cafe"}}
              ]
            }
            """.trimIndent()
        val parsed = parseOsmNearbyMapJson(mixed, origin)!!
        assertEquals(listOf(OsmId(OsmType.Node, 3)), parsed.map { it.osm })
    }

    @Test
    fun parseOsmElementJsonRejectsMalformedTypesAndOutOfRangeNodeCoordinates() {
        val nodeId = OsmId(OsmType.Node, 42)
        assertNull(parseOsmElementJson(nodeId, """{"elements":null}"""))
        assertNull(parseOsmElementJson(nodeId, """{"elements":["bad"]}"""))
        assertNull(parseOsmElementJson(nodeId, """{"elements":[{"version":{},"visible":true}]}"""))
        assertNull(
            parseOsmElementJson(
                nodeId,
                """{"elements":[{"type":"node","id":42,"version":2,"lat":999.0,"lon":8.5446,"visible":true}]}""",
            ),
        )
        assertNull(
            parseOsmElementJson(
                nodeId,
                """{"elements":[{"type":"node","id":42,"version":2,"lat":"NaN","lon":"8.5446","visible":true}]}""",
            ),
        )
    }
}
