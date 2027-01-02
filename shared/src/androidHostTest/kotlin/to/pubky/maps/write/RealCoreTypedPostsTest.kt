package to.pubky.maps.write

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import to.pubky.maps.account.CoreFailure
import to.pubky.maps.core.FoundSpot
import to.pubky.maps.core.PubkyMapsCore
import to.pubky.maps.core.conditionDefaultLifetimeMs
import to.pubky.maps.core.decodeRoutePolyline
import to.pubky.maps.core.defaultCoreConfig
import to.pubky.maps.core.foundSpotUri
import to.pubky.maps.core.hazardDefaultLifetimeMs
import to.pubky.maps.core.readPrivateRoute
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routes.MAX_ROUTE_CONTENT_CHARS
import to.pubky.maps.routes.PRIVATE_ROUTE_ID_PREFIX
import to.pubky.maps.routes.Polyline5
import to.pubky.maps.routes.PrivateRouteRecord
import to.pubky.maps.routes.SavedRouteKind
import to.pubky.maps.routes.privateRouteToGpx
import to.pubky.maps.routes.privateRouteToSavedRoute
import to.pubky.maps.routes.savedRouteFactsText
import to.pubky.maps.routes.toPrivateRouteDraft
import to.pubky.maps.tracks.Climb
import to.pubky.maps.tracks.Gpx
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
import to.pubky.maps.tracks.Waypoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

private const val AUTHOR = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
private const val PLACE = "https://www.openstreetmap.org/way/270803095"

/** Typed posts (experimental) built by the real Rust core through [UniffiPubkyWrites]. */
class RealCoreTypedPostsTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private val writes =
        runBlocking {
            val config = defaultCoreConfig()
            config.dhtEnabled = false
            config.pkarrRelays = listOf("http://127.0.0.1:9")
            config.authRelayUrls = listOf("http://127.0.0.1:9/inbox")
            PubkyMapsCore.create(config)
        }.let { core -> UniffiPubkyWrites { core } }

    @Test
    fun everyKindBuildsUnderItsFolderAboutThePlace() {
        val drafts =
            listOf(
                TypedDraft.Paid(accepted = true, methods = listOf(PaidHow.Onchain)),
                TypedDraft.Condition("amenity=shelter", ConditionIs.Dirty, "Leaves inside"),
                TypedDraft.Hazard(HazardKind.Obstacle, heading = 120, note = "Branch on road"),
                TypedDraft.Rating(7, "Good espresso"),
                TypedDraft.Facts(
                    mapOf(
                        "wheelchair" to "yes",
                        "toilets:wheelchair" to "no",
                        "website" to "https://cafe.example",
                        "website:menu" to "https://cafe.example/menu_2026",
                        "website:booking" to "https://book.cafe.example",
                        "contact:instagram" to "https://www.instagram.com/cafe_zurich/",
                        "contact:facebook" to "https://www.facebook.com/cafe_zurich",
                        "contact:tripadvisor" to "https://www.tripadvisor.com/Restaurant_Review-g188113.html",
                    ),
                    null,
                ),
                TypedDraft.Found(
                    scientificName = "Cantharellus cibarius",
                    vernacularName = "Chanterelle",
                    count = 2,
                    eventDate = "2026-09-12",
                    embed = "https://www.wikidata.org/wiki/Q188749",
                    where = FoundWhere.Place,
                ),
            )
        for (draft in drafts) {
            val built = writes.buildTypedPost(AUTHOR, "http://osm.org/way/270803095", draft)
            val dir = if (draft is TypedDraft.Rating) "/pub/social/v1/posts/" else "/pub/maps/v1/posts/"
            assertTrue(built.path.startsWith(dir), built.path)
            assertTrue(built.uri.startsWith("pubky://$AUTHOR$dir"), built.uri)
            val body = json(built.json)
            assertEquals(draft.kind.key, body["kind"]!!.jsonPrimitive.content)
            assertEquals(PLACE, body["parent"]!!.jsonPrimitive.content, "the place spelled as Tags and Posts spell it")
        }
    }

    @Test
    fun aFindIsRoundedWithoutUncertaintyParamAndNeverPlacedAtAPointLink() {
        val point = GeoPoint(47.005, -8.545)
        val coarse =
            writes.buildTypedPost(
                AUTHOR,
                "geo:47.005,-8.545",
                TypedDraft.Found("Bufo bufo", where = FoundWhere.Coarse(point)),
            )
        assertEquals("geo:47.01,-8.54", json(coarse.json)["parent"]!!.jsonPrimitive.content)
        assertEquals("About 1 km around it (47.01, -8.54)", foundChoiceText(FoundChoice.Coarse, point))
        assertEquals(
            foundSpotUri("geo:1,1", FoundSpot.Coarse(47.376887, 8.541694)),
            "geo:${twoDecimals(47.376887)},${twoDecimals(8.541694)}",
        )
        assertFailsWith<CoreFailure> {
            writes.buildTypedPost(AUTHOR, "geo:47.005,-8.545", TypedDraft.Found("Bufo bufo", where = FoundWhere.Place))
        }
        // A node's link is its exact point.
        assertFailsWith<CoreFailure> {
            writes.buildTypedPost(
                AUTHOR,
                "https://www.openstreetmap.org/node/1",
                TypedDraft.Found("Bufo bufo", where = FoundWhere.Place),
            )
        }
    }

    @Test
    fun thePageSaysTheConditionLifetimesTheCoreSets() {
        for (preset in ConditionPresets) {
            assertEquals(conditionDefaultLifetimeMs(preset.tag), conditionLifetimeDays(preset.tag) * 86_400_000L, preset.tag)
        }
    }

    @Test
    fun thePageSaysTheHazardLifetimesTheCoreSets() {
        for (kind in HazardKind.entries) {
            assertEquals(hazardDefaultLifetimeMs(kind.toCore()), kind.defaultLifetimeMillis, kind.name)
        }
    }

    @Test
    fun privateRouteBuildsUnderPrivMapsAndRoundTripsThroughGpx() {
        val trackPoints =
            listOf(
                GeoPoint(47.3769, 8.5417),
                GeoPoint(47.3740, 8.5440),
                GeoPoint(47.3702, 8.5484),
            )
        val openTrack =
            OpenTrack(
                track =
                    Track(
                        name = "Limmat stroll",
                        lines = listOf(trackPoints),
                        waypoints = listOf(Waypoint("Bridge", GeoPoint(47.3740, 8.5440))),
                        climb = Climb(up = 18.0, down = 12.0),
                        duration = 25.minutes,
                    ),
                title = "Limmat stroll",
                openedAt = 1L,
            )
        val draft = assertNotNull(toPrivateRouteDraft(openTrack, normalizeUri = writes::normalize))
        val built = writes.buildPrivateRoute(AUTHOR, draft)
        assertTrue(built.path.startsWith("/priv/maps/v1/posts/"), built.path)
        assertTrue(built.uri.startsWith("pubky://$AUTHOR/priv/maps/v1/posts/"), built.uri)

        val coreParsed = readPrivateRoute("pubky://$AUTHOR${built.path}", built.json.encodeToByteArray())
        assertEquals("Limmat stroll", coreParsed.name)
        assertEquals(true, coreParsed.recorded)
        assertEquals(18L, coreParsed.ascentM)
        assertEquals(12L, coreParsed.descentM)
        assertEquals(1500L, coreParsed.durationS)
        val coreLine = decodeRoutePolyline(coreParsed.line)
        val kotlinLine = assertNotNull(Polyline5.decodeOrNull(draft.line))
        assertEquals(coreLine.size, kotlinLine.size)

        val record =
            PrivateRouteRecord(
                uri = built.uri,
                path = built.path,
                id = coreParsed.id,
                editId = coreParsed.editId,
                createdAtMs = coreParsed.createdAtMs,
                draft = draft,
            )
        val gpx = assertNotNull(privateRouteToGpx(record))
        val reparsed = assertNotNull(Gpx.read(gpx))
        assertEquals("Limmat stroll", reparsed.name)
        assertEquals(1, reparsed.lines.size)
        assertEquals(3, reparsed.lines[0].size)
        assertEquals(listOf("Bridge"), reparsed.waypoints.map { it.name })
        assertTrue(PRIVATE_ROUTE_ID_PREFIX.isNotEmpty())
    }

    @Test
    fun longTrackIsSimplifiedBelowSpecCapAndAcceptedByCore() {
        val longLine =
            List(42_000) { i ->
                GeoPoint(47.30 + i * 0.00012, 8.50 + ((i % 100) * 0.00003))
            }
        val openTrack =
            OpenTrack(
                track = Track(name = "Ultra traverse", lines = listOf(longLine)),
                title = "Ultra traverse",
                openedAt = 2L,
            )
        val draft = assertNotNull(toPrivateRouteDraft(openTrack))
        assertTrue(draft.line.length < MAX_ROUTE_CONTENT_CHARS, "line length=${draft.line.length}")
        val built = writes.buildPrivateRoute(AUTHOR, draft)
        val contentJson = json(built.json)["content"]!!.jsonPrimitive.content
        assertTrue(contentJson.length <= MAX_ROUTE_CONTENT_CHARS, "content length=${contentJson.length}")
    }

    @Test
    fun noTimesTrackWithClimbKeepsClimbInCoreRoutePostAndSavedSummary() {
        val trackPoints =
            listOf(
                GeoPoint(47.3769, 8.5417),
                GeoPoint(47.3740, 8.5440),
                GeoPoint(47.3702, 8.5484),
            )
        val openTrack =
            OpenTrack(
                track =
                    Track(
                        name = "Uetliberg ridge",
                        lines = listOf(trackPoints),
                        climb = Climb(up = 420.0, down = 0.0),
                    ),
                title = "Uetliberg ridge",
                openedAt = 3L,
            )
        val draft = assertNotNull(toPrivateRouteDraft(openTrack, normalizeUri = writes::normalize))
        val built = writes.buildPrivateRoute(AUTHOR, draft)
        val coreParsed = readPrivateRoute("pubky://$AUTHOR${built.path}", built.json.encodeToByteArray())
        assertEquals(false, coreParsed.recorded)
        assertEquals(420L, coreParsed.ascentM)
        assertEquals(0L, coreParsed.descentM)

        val record =
            PrivateRouteRecord(
                uri = built.uri,
                path = built.path,
                id = coreParsed.id,
                editId = coreParsed.editId,
                createdAtMs = coreParsed.createdAtMs,
                draft = draft,
            )
        val saved = privateRouteToSavedRoute(record)
        assertEquals(SavedRouteKind.Planned, saved.kind)
        assertEquals(420.0, saved.climbUpMeters)
        assertEquals(0.0, saved.climbDownMeters)
        assertTrue(saved.canTrimEnds == true)
        val facts = savedRouteFactsText(saved)
        assertTrue(facts.contains("↑\u00A0420\u00A0m ↓\u00A00\u00A0m"), "missing climb in: $facts")
    }
}
