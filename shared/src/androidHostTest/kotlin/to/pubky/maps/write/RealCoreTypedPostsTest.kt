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
}
