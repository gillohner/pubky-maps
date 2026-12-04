package to.pubky.maps.write

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import to.pubky.maps.account.CoreFailure
import to.pubky.maps.core.FoundSpot
import to.pubky.maps.core.PubkyMapsCore
import to.pubky.maps.core.conditionDefaultLifetimeMs
import to.pubky.maps.core.defaultCoreConfig
import to.pubky.maps.core.foundSpotUri
import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private const val AUTHOR = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
private const val PLACE = "https://www.openstreetmap.org/way/270803095"

/** Typed posts (experimental) built by the real Rust core through [UniffiPubkyWrites]. */
class RealCoreTypedPostsTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    private val writes =
        UniffiPubkyWrites(
            runBlocking {
                val config = defaultCoreConfig()
                config.dhtEnabled = false
                config.pkarrRelays = listOf("http://127.0.0.1:9")
                config.authRelayUrls = listOf("http://127.0.0.1:9/inbox")
                PubkyMapsCore.create(config)
            },
        )

    @Test
    fun everyKindIsAMapsPostAboutThePlace() {
        val drafts =
            listOf(
                TypedDraft.Paid(PaidHow.Onchain),
                TypedDraft.Condition(ConditionAbout.Shelter, ConditionIs.Dirty, "Leaves inside"),
                TypedDraft.Review(3, null),
                TypedDraft.Access(EntranceIs.StepFree, false, null),
                TypedDraft.Found("Bufo bufo", "Common toad", 2, FoundWhere.Place),
            )
        for (draft in drafts) {
            val built = writes.buildTypedPost(AUTHOR, "http://osm.org/way/270803095", draft)
            assertTrue(built.path.startsWith("/pub/maps/v1/posts/"), built.path)
            assertTrue(built.uri.startsWith("pubky://$AUTHOR/pub/maps/v1/posts/"), built.uri)
            val body = json(built.json)
            assertEquals(draft.kind.key, body["kind"]!!.jsonPrimitive.content)
            assertEquals(PLACE, body["parent"]!!.jsonPrimitive.content, "the place spelled as Tags and Posts spell it")
        }
    }

    @Test
    fun aFindIsRoundedAsThePageSaysAndNeverPlacedAtALinkThatNamesAPoint() {
        val point = GeoPoint(47.005, -8.545)
        val coarse = writes.buildTypedPost(AUTHOR, "geo:47.005,-8.545", TypedDraft.Found("Bufo bufo", null, null, FoundWhere.Coarse(point)))
        assertEquals("geo:47.01,-8.55;u=1000", json(coarse.json)["parent"]!!.jsonPrimitive.content)
        assertEquals("About 1 km around it (47.01, -8.55)", foundChoiceText(FoundChoice.Coarse, point))
        assertEquals(
            foundSpotUri("geo:1,1", FoundSpot.Coarse(47.376887, 8.541694)),
            "geo:${twoDecimals(47.376887)},${twoDecimals(8.541694)};u=1000",
        )
        assertFailsWith<CoreFailure> {
            writes.buildTypedPost(AUTHOR, "geo:47.005,-8.545", TypedDraft.Found("Bufo bufo", null, null, FoundWhere.Place))
        }
        // A node's link is its exact point.
        assertFailsWith<CoreFailure> {
            writes.buildTypedPost(
                AUTHOR,
                "https://www.openstreetmap.org/node/1",
                TypedDraft.Found("Bufo bufo", null, null, FoundWhere.Place),
            )
        }
    }

    @Test
    fun thePageSaysTheConditionLifetimesTheCoreSets() {
        for (about in ConditionAbout.entries) {
            assertEquals(conditionDefaultLifetimeMs(about.toCore()), conditionLifetimeDays(about) * 86_400_000L, "$about")
        }
    }
}
