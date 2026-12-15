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
        // Its name in another language finds the town itself, but is no name of the places around it.
        val named = OfflinePlace("Bern", OsmId(OsmType.Node, 1), "place", "city", "City", bern, otherWords = "berna berne")
        assertEquals(listOf("Bern"), WordSearch(Places(chain + named)).search("berne", zurich).map { it.name })
        assertEquals(emptyList(), WordSearch(Places(chain + named)).search("coop berne", zurich))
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
