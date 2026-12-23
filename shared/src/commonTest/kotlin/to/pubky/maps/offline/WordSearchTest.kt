package to.pubky.maps.offline

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.GeoBox
import to.pubky.maps.search.SearchArea
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The rules of offline search over places held in memory, as a country's search file holds more of
 * them than one look-up reads: what a look-up misses must be found another way.
 */
class WordSearchTest {
    /** [places] as an index answers for them, counting the look-ups that read every place of a word. */
    private class Places(
        val places: List<OfflinePlace>,
    ) : PlaceWords {
        var everywhere = 0
        var exactCalls = 0
        val fromAt = ArrayList<Pair<String, GeoPoint>>()
        val boxes = ArrayList<Double>()

        private fun has(
            place: OfflinePlace,
            word: String,
            whole: Boolean = false,
        ) = wordsOf(place).any { if (whole) it == word else it.startsWith(word) }

        private fun nearest(
            found: List<OfflinePlace>,
            at: GeoPoint,
            limit: Long,
        ) = found
            .sortedBy {
                (it.point.lat - at.lat) * (it.point.lat - at.lat) + (it.point.lon - at.lon) * (it.point.lon - at.lon)
            }.take(limit.toInt())

        override fun countFrom(word: String): Long = places.count { has(it, word) }.toLong()

        override fun count(word: String): Long = places.count { has(it, word, whole = true) }.toLong()

        override fun from(
            word: String,
            at: GeoPoint,
            limit: Long,
        ): List<OfflinePlace> {
            everywhere++
            fromAt += word to at
            return nearest(places.filter { has(it, word) }, at, limit)
        }

        override fun fromIn(
            word: String,
            box: GeoBox,
            at: GeoPoint,
            limit: Long,
        ): List<OfflinePlace> {
            boxes += box.north - box.south
            return nearest(places.filter { has(it, word) && box.contains(it.point) }, at, limit)
        }

        override fun fromWithin(
            word: String,
            view: GeoBox,
            at: GeoPoint,
            limit: Long,
        ): List<OfflinePlace> = nearest(places.filter { has(it, word) && view.contains(it.point) }, at, limit)

        override fun exact(
            word: String,
            at: GeoPoint,
            limit: Long,
        ): List<OfflinePlace> {
            exactCalls++
            val (labels, others) = places.filter { has(it, word, whole = true) }.partition { it.key == "place" }
            return (nearest(labels, at, limit) + nearest(others, at, limit)).take(limit.toInt())
        }

        override fun exactIn(
            word: String,
            box: GeoBox,
            at: GeoPoint,
            limit: Long,
        ): List<OfflinePlace> =
            nearest(places.filter { it.key != "place" && has(it, word, whole = true) && box.contains(it.point) }, at, limit)

        override fun labels(
            word: String,
            at: GeoPoint,
            limit: Long,
        ): List<OfflinePlace> = nearest(places.filter { it.key == "place" && has(it, word, whole = true) }, at, limit)

        override fun countIn(box: GeoBox): Long = places.count { box.contains(it.point) }.toLong()
    }

    private val zurich = SearchArea(GeoPoint(47.3769, 8.5417), zoom = 14.0, halfDiagonalMeters = 3_000.0)
    private val bern = GeoPoint(46.9480, 7.4474)

    private fun shop(
        id: Long,
        name: String,
        point: GeoPoint,
        locality: String?,
    ) = OfflinePlace(name, OsmId(OsmType.Node, id), "shop", "supermarket", "Supermarket", point, locality)

    /** 600 shops of one chain around Zürich, more than the 400 a look-up reads, and three in Bern. */
    private val chain =
        (0 until 600).map { shop(1_000L + it, "Coop", GeoPoint(47.3769 + (it % 25) * 0.002, 8.5417 + (it / 25) * 0.002), "Zürich") } +
            (0 until 3).map { shop(5_000L + it, "Coop", GeoPoint(bern.lat + it * 0.001, bern.lon), "Länggasse, Bern") }

    @Test
    fun aTownNarrowsTheSearchAlsoWhenItIsFoundByOtherNames() {
        // The city as a region's search file has it: found by its name in other languages too.
        val city = OfflinePlace("Bern", OsmId(OsmType.Node, 1), "place", "city", "City", bern, otherWords = "berna berne")
        val found = WordSearch(Places(chain + city)).search("coop bern", zurich)
        // The shops around the town, 95 km from the map, the one nearest the map first.
        assertEquals(listOf(5_002L, 5_001L, 5_000L), found.map { it.osm?.id })
    }

    @Test
    fun aTownStillNarrowsTheSearchByItsNameAlone() {
        val city = OfflinePlace("Bern", OsmId(OsmType.Node, 1), "place", "city", "City", bern)
        assertEquals(3, WordSearch(Places(chain + city)).search("coop bern", zurich).size)
    }

    @Test
    fun twoTownsWithTheSameNameLookUpOtherWordsOnlyAroundTheNearest() {
        val nearer = OfflinePlace("Bern", OsmId(OsmType.Node, 1), "place", "city", "City", bern)
        val farther = OfflinePlace("Bern", OsmId(OsmType.Node, 2), "place", "city", "City", GeoPoint(46.85, 7.35))
        val index = Places(chain + nearer + farther)
        val found = WordSearch(index).search("coop bern", zurich)
        assertEquals(3, found.size)
        // Only the nearest "Bern" triggers a lookup for "coop"; the second identical town is not searched again.
        assertEquals(listOf("bern" to zurich.centre, "coop" to zurich.centre, "coop" to bern), index.fromAt)

        // When the nearest match is a hamlet (not a city/town), a farther city with the same name is still searched.
        val hamlet = OfflinePlace("Bern", OsmId(OsmType.Node, 3), "place", "hamlet", "Hamlet", GeoPoint(47.25, 8.30))
        val withHamlet = Places(chain + hamlet + nearer)
        assertEquals(3, WordSearch(withHamlet).search("coop bern", zurich).size)
        assertEquals(
            listOf("bern" to zurich.centre, "coop" to zurich.centre, "coop" to hamlet.point, "coop" to bern),
            withHamlet.fromAt,
        )

        // When a single-name city matches in full, a farther two-name city with one matching word is still searched.
        val biel = GeoPoint(47.1368, 7.2468)
        val bielCity = OfflinePlace("Biel", OsmId(OsmType.Node, 4), "place", "city", "City", GeoPoint(47.25, 8.30))
        val bielBienne = OfflinePlace("Biel/Bienne", OsmId(OsmType.Node, 5), "place", "city", "City", biel)
        val bielShop = shop(6_000L, "Coop", biel, "Biel/Bienne")
        assertEquals(
            listOf(6_000L),
            WordSearch(Places(chain + bielCity + bielBienne + bielShop)).search("coop biel", zurich).map { it.osm?.id },
        )
    }

    @Test
    fun aPrefixWithNoExactMatchesSkipsExactLookup() {
        val index = Places(chain)
        assertEquals(30, WordSearch(index).search("coo", zurich).size)
        assertEquals(0, index.exactCalls)
    }

    @Test
    fun aTownTypedByAnotherOfItsNamesNarrowsTheSearch() {
        val named = OfflinePlace("Bern", OsmId(OsmType.Node, 1), "place", "city", "City", bern, otherWords = "berna berne")
        // Alone, the other name finds the town itself.
        assertEquals(listOf("Bern"), WordSearch(Places(chain + named)).search("berne", zurich).map { it.name })
        // With another word it stands for the town's name in the places around it, which have "Bern" as their town.
        val found = WordSearch(Places(chain + named)).search("coop berne", zurich)
        assertEquals(listOf(5_002L, 5_001L, 5_000L), found.map { it.osm?.id })
        // A village's other name does not: only a city or a town is named by one word of several.
        val village = named.copy(value = "village")
        assertEquals(emptyList(), WordSearch(Places(chain + village)).search("coop berne", zurich))
        // Nor is a word of fewer than four letters taken for a town.
        val short = named.copy(otherWords = "brn")
        assertEquals(emptyList(), WordSearch(Places(chain + short)).search("coop brn", zurich))
        // A place that has the words as typed is the answer alone: the other name stands in only when nothing has them.
        val own = shop(8_000, "Coop Berne", GeoPoint(47.0, 8.0), "Luzern")
        assertEquals(listOf(8_000L), WordSearch(Places(chain + named + own)).search("coop berne", zurich).map { it.osm?.id })
    }

    @Test
    fun aTownOfTwoNamesNarrowsTheSearchByOneOfThem() {
        val biel = GeoPoint(47.1368, 7.2468)
        val city = OfflinePlace("Biel/Bienne", OsmId(OsmType.Node, 2), "place", "city", "City", biel)
        val shops = (0 until 2).map { shop(6_000L + it, "Coop", GeoPoint(biel.lat + it * 0.001, biel.lon), "Biel/Bienne") }
        assertEquals(listOf(6_001L, 6_000L), WordSearch(Places(chain + shops + city)).search("coop biel", zurich).map { it.osm?.id })
        assertEquals(listOf(6_001L, 6_000L), WordSearch(Places(chain + shops + city)).search("coop bienne", zurich).map { it.osm?.id })
        // A hamlet named by the word alone, nearer the map, does not hide the city's shops.
        val hamlet = OfflinePlace("Biel", OsmId(OsmType.Node, 3), "place", "hamlet", "Hamlet", GeoPoint(47.30, 8.60))
        val found = WordSearch(Places(chain + shops + city + hamlet)).search("coop biel", zurich)
        assertEquals(listOf(6_001L, 6_000L), found.map { it.osm?.id })
    }

    @Test
    fun aTownNamedAsTypedInAnotherLanguageIsListedThoughOthersAreNearer() {
        val geneva = GeoPoint(46.2044, 6.1432)
        val city = OfflinePlace("Genève", OsmId(OsmType.Node, 4), "place", "city", "City", geneva, otherWords = "geneva genf")
        assertTrue(city.isNamed("geneva"))
        assertTrue(city.isNamed("geneve"))
        assertTrue(!city.isNamed("gen"), "a start of a name is not the name")
        assertTrue(!city.copy(key = "tourism", value = "hotel").isNamed("geneva"), "a town, not a hotel named after one")
        assertTrue(!city.copy(otherWords = "an geneva").isNamed("an"), "a short word of another name is no name")
        assertTrue(!city.copy(value = "village").isNamed("geneva"), "a city or a town")
        // 40 hotels with the word, all nearer the map than the city: more than a search lists.
        val hotels =
            (0 until 40).map {
                OfflinePlace(
                    "Hotel Geneva $it",
                    OsmId(OsmType.Node, 7_000L + it),
                    "tourism",
                    "hotel",
                    "Hotel",
                    GeoPoint(47.38 + it * 0.001, 8.54),
                )
            }
        val found = WordSearch(Places(hotels + city)).search("geneva", zurich)
        assertEquals("Genève", found.first().name)
        assertEquals(30, found.size)
    }

    @Test
    fun aCommonWordWithNoPlaceNearbyIsLookedUpInLargerBoxesNotEverywhere() {
        // 6,000 streets, more than a word's index is read for, the nearest 6 km from the map: a valley
        // in the mountains. The box grows until it holds the nearest; no look-up reads all 6,000.
        val streets =
            (0 until 6_000).map {
                OfflinePlace(
                    "Weg ${it % 100}",
                    OsmId(OsmType.Way, it.toLong()),
                    "highway",
                    "path",
                    "Street",
                    GeoPoint(47.3769 + 0.055 + (it % 80) * 0.0005, 8.5417 + (it / 80) * 0.0005),
                )
            }
        val index = Places(streets)
        val found = WordSearch(index).search("weg", zurich)
        assertEquals(30, found.size)
        assertEquals(0, index.everywhere, "every place with the word was read")
        assertTrue(index.boxes.size in 2..6, "boxes tried: ${index.boxes}")
        // The same places as reading every one of them gives.
        val all = WordSearch(Places(streets), boxFrom = Long.MAX_VALUE).search("weg", zurich)
        assertEquals(all.map { it.osm }, found.map { it.osm })
    }
}
