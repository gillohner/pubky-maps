package to.pubky.maps.search

import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PinakesTest {
    @Test
    fun readsAPlaceCard() {
        val card = Fixtures.pinakes("conditorei-schober").single()
        assertEquals("https://www.openstreetmap.org/node/270803095", card.uri)
        assertEquals("Conditorei schober", card.name)
        assertEquals("CafeOrCoffeeShop", card.type)
        assertEquals(OsmId(OsmType.Node, 270803095), card.osm)
        assertEquals(3, card.collections)
    }

    @Test
    fun aWikidataCardIsTheOsmElementItsExactAlsoOnLinkNames() {
        val q72 = Fixtures.pinakes("zuerich").single { it.uri == "https://www.wikidata.org/wiki/Q72" }
        assertEquals(OsmId(OsmType.Relation, 1682248), q72.osm)
    }

    @Test
    fun aMaybeLinkIsNoIdentityAndCardsWithoutAPointAreDropped() {
        val json =
            """
            {"items":[
              {"id":"a","uri":"https://example.org/cafe","status":"ok","type":"Place","name":"Cafe","point":{"lat":47.1,"lon":8.1},
               "also_on":[{"uri":"https://www.openstreetmap.org/node/9","kind":"maybe"}],"refs":[],"collections":0,"type_path":[],"open_in":[],"credits":[]},
              {"id":"b","uri":"https://example.org/nowhere","status":"ok","type":"Place","name":"Nowhere","point":null,
               "also_on":[],"refs":[],"collections":0,"type_path":[],"open_in":[],"credits":[]},
              {"id":"c","uri":"https://example.org/old","status":"ok","type":"Place","name":"Old spelling","point":{"lat":47.2,"lon":8.2},
               "also_on":[],"refs":["http://openstreetmap.org/way/12/"],"collections":1,"type_path":[],"open_in":[],"credits":[]}
            ],"cursor":null,"reach_truncated":false}
            """.trimIndent()
        val cards = parsePinakes(json)
        assertEquals(listOf("Cafe", "Old spelling"), cards.map { it.name })
        assertNull(cards[0].osm)
        assertEquals(OsmId(OsmType.Way, 12), cards[1].osm)
        assertEquals(2, cards[1].rank)
    }

    @Test
    fun osmLinksInEverySpelling() {
        assertEquals(OsmId(OsmType.Node, 1), osmIdFromUrl("https://www.openstreetmap.org/node/1"))
        assertEquals(OsmId(OsmType.Way, 2), osmIdFromUrl("http://openstreetmap.org/way/2/"))
        assertEquals(OsmId(OsmType.Relation, 3), osmIdFromUrl(" https://openstreetmap.org/relation/3 "))
        assertNull(osmIdFromUrl("https://www.openstreetmap.org/node/0"))
        assertNull(osmIdFromUrl("https://www.openstreetmap.org/changeset/5"))
        assertNull(osmIdFromUrl("https://www.openstreetmap.org/node/5/history"))
        assertNull(osmIdFromUrl("https://evil.example/openstreetmap.org/node/5"))
    }

    @Test
    fun searchUrlAsksForPlacesAroundTheMap() {
        val url = pinakesSearchUrl("https://pinakes.example.org", "kunst haus", Fixtures.zurich, viewer = null)
        assertEquals(
            "https://pinakes.example.org/v1/search?q=kunst+haus&type=Place&near=47.3769%2C8.5417&radius=10000&limit=10",
            url,
        )
        assertFalse("boost" in url)
    }

    @Test
    fun aKindOfPlaceIsAskedByItsOsmTagInPlaceOfTheText() {
        // Pinakes' text search reads names: "cafes" finds no café that lacks the word.
        val url =
            pinakesSearchUrl("https://pinakes.example.org", "cafes", Fixtures.zurich, viewer = null, category = OsmTag("amenity", "cafe"))
        assertEquals(
            "https://pinakes.example.org/v1/search?category=amenity%2Fcafe&type=Place&near=47.3769%2C8.5417&radius=10000&limit=10",
            url,
        )
    }

    @Test
    fun theAnswersOfAKindsTagsInterleaveByPositionAndHoldEachCardOnce() {
        fun card(
            uri: String,
            rank: Int,
        ) = Fixtures.pinakes("conditorei-schober").single().copy(uri = uri, rank = rank)
        val bars = listOf(card("bar-a", 0), card("both", 1), card("bar-b", 2))
        val pubs = listOf(card("both", 0), card("pub-a", 1))
        val merged = mergeCategoryAnswers(listOf(bars, pubs))
        assertEquals(listOf("bar-a", "both", "pub-a", "bar-b"), merged.map { it.uri })
        assertEquals(listOf(0, 0, 1, 2), merged.map { it.rank })
    }

    @Test
    fun theViewsSearchAsksForItsBoxInsteadOfARadius() {
        // Pinakes answers 400 to bbox and near together.
        val url = pinakesSearchUrl("https://pinakes.example.org", "cafe", Fixtures.zurich, viewer = null, within = Fixtures.oldTown)
        assertEquals(
            "https://pinakes.example.org/v1/search?q=cafe&type=Place&bbox=8.5418%2C47.3692%2C8.5462%2C47.3758&limit=10",
            url,
        )
    }

    @Test
    fun signedInSearchesRankWhatTheFollowedReferencedHigher() {
        val url =
            pinakesSearchUrl(
                "https://pinakes.example.org",
                "cafe",
                Fixtures.zurich,
                viewer = "o4dksfbqk85ogzdb5osziw6befigbuxmuxkuxq8434q89uj56uyy",
            )
        assertTrue(url.endsWith("&boost=following&viewer=o4dksfbqk85ogzdb5osziw6befigbuxmuxkuxq8434q89uj56uyy"), url)
    }

    @Test
    fun tagSearchAsksTagsAndTypesWithOptionalWordsOrCategory() {
        val single =
            pinakesSearchUrl(
                "https://pinakes.example.org",
                "",
                Fixtures.zurich,
                viewer = null,
                tags = listOf("coffee"),
                type = "Place,Event",
            )
        assertEquals(
            "https://pinakes.example.org/v1/search?tags=coffee&type=Place%2CEvent&near=47.3769%2C8.5417&radius=10000&limit=10",
            single,
        )
        val multi =
            pinakesSearchUrl(
                "https://pinakes.example.org",
                "schober",
                Fixtures.zurich,
                viewer = null,
                tags = listOf("coffee", "cake"),
                type = "Place,Event",
            )
        assertEquals(
            "https://pinakes.example.org/v1/search?q=schober&tags=coffee%2Ccake&match=all&type=Place%2CEvent&near=47.3769%2C8.5417&radius=10000&limit=10",
            multi,
        )
        val cat =
            pinakesSearchUrl(
                "https://pinakes.example.org",
                "",
                Fixtures.zurich,
                viewer = null,
                category = OsmTag("amenity", "cafe"),
                tags = listOf("coffee"),
                type = "Place,Event",
            )
        assertEquals(
            "https://pinakes.example.org/v1/search?category=amenity%2Fcafe&tags=coffee&type=Place%2CEvent&near=47.3769%2C8.5417&radius=10000&limit=10",
            cat,
        )
    }

    @Test
    fun theRadiusFollowsTheMap() {
        assertEquals(10_000, Fixtures.zurich.pinakesRadiusMeters)
        assertEquals(30_000, Fixtures.zurich.copy(halfDiagonalMeters = 10_000.0).pinakesRadiusMeters)
        assertEquals(200_000, Fixtures.zurich.copy(halfDiagonalMeters = 5_000_000.0).pinakesRadiusMeters)
        assertTrue(Fixtures.zurich.proximityScaleMeters == 3333.0)
    }

    @Test
    fun parsesValidTagFacetsSortedByCountAndMergesAcrossLists() {
        val json =
            """
            {"items":[],
             "facets":{"tags":[
               {"label":" Brunch ","count":1},
               {"label":"Café","count":3},
               {"label":"empty","count":0},
               {"label":":,","count":4},
               {"label":"bad#tag","count":4},
               {"label":"art","count":1}
             ]}}
            """.trimIndent()
        val parsed = parsePinakesAnswer(json)
        assertEquals(
            listOf(
                PinakesTagFacet("cafe", 3),
                PinakesTagFacet("art", 1),
                PinakesTagFacet("brunch", 1),
            ),
            parsed.tagFacets,
        )
        val merged =
            mergeTagFacets(
                listOf(
                    listOf(PinakesTagFacet("coffee", 2), PinakesTagFacet("cake", 1)),
                    listOf(PinakesTagFacet("coffee", 5), PinakesTagFacet("brunch", 2)),
                ),
            )
        assertEquals(
            listOf(
                PinakesTagFacet("coffee", 5),
                PinakesTagFacet("brunch", 2),
                PinakesTagFacet("cake", 1),
            ),
            merged,
        )
    }

    @Test
    fun searchAndEventsUrlsIncludeFacetAndOptionalEventQuery() {
        val url = pinakesSearchUrl("https://pinakes.example.org", "zurich", Fixtures.zurich, viewer = null, facet = "tags")
        assertTrue("&facet=tags&" in url, url)
        val eventsUrl =
            pinakesEventsUrl(
                "https://pinakes.example.org",
                Fixtures.zurich,
                tags = listOf("coffee"),
                query = "zurich",
                facet = "tags",
            )
        assertTrue(
            "q=zurich" in eventsUrl && "type=Event" in eventsUrl && "tags=coffee" in eventsUrl && "facet=tags" in eventsUrl,
            eventsUrl,
        )
    }
}
