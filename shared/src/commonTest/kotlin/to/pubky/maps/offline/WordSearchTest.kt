package to.pubky.maps.offline

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.regions.ordered
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.squaredDegreeDistance
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.normalizeForMatch
import to.pubky.maps.search.umlautSpellingFolded
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
        ) = found.sortedBy { squaredDegreeDistance(it.point, at) }.take(limit.toInt())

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
    fun aCityNamedInFullIsNotLookedAroundAgainAtATownNamedAfterIt() {
        val city = OfflinePlace("Bern", OsmId(OsmType.Node, 1), "place", "city", "City", bern)
        val muri = GeoPoint(46.9290, 7.4871)
        val town = OfflinePlace("Muri bei Bern", OsmId(OsmType.Node, 2), "place", "town", "Town", muri)
        val shops = chain + shop(7_000L, "Coop", muri, "Muri bei Bern")
        val index = Places(shops + city + town)
        val found = WordSearch(index).search("coop bern", zurich)
        // Bern's lookup reads the shop of its neighbour too; the neighbour is not looked around a second time.
        assertEquals(setOf(5_000L, 5_001L, 5_002L, 7_000L), found.map { it.osm?.id }.toSet())
        assertEquals(listOf("bern" to zurich.centre, "coop" to zurich.centre, "coop" to bern), index.fromAt)

        // Without a city of that name, the town named after it still narrows the search.
        val alone = Places(shops + town)
        assertTrue(7_000L in WordSearch(alone).search("coop bern", zurich).map { it.osm?.id })
        assertEquals(listOf("bern" to zurich.centre, "coop" to zurich.centre, "coop" to muri), alone.fromAt)

        // A word of the neighbour's other names still names it.
        val otherNames = Places(shops + city + town.copy(otherWords = "bern muri"))
        WordSearch(otherNames).search("coop bern", zurich)
        assertEquals(listOf("bern" to zurich.centre, "coop" to zurich.centre, "coop" to bern, "coop" to muri), otherNames.fromAt)
    }

    @Test
    fun aTownBesideTheCityNamedInFullIsLookedAroundWhenAnotherWordOfItsNameIsTyped() {
        val city = OfflinePlace("Bern", OsmId(OsmType.Node, 1), "place", "city", "City", bern)
        val muri = GeoPoint(46.9290, 7.4871)
        val town = OfflinePlace("Muri bei Bern", OsmId(OsmType.Node, 2), "place", "town", "Town", muri)
        // 450 shops within 1 km of Bern: the look-up around Bern holds none of its neighbour's.
        val inBern =
            (0 until 450).map {
                shop(
                    8_000L + it,
                    "Coop",
                    GeoPoint(bern.lat + (it % 30) * 0.0002, bern.lon + (it / 30) * 0.0002),
                    "Bern",
                )
            }
        val index = Places(chain + inBern + city + town + shop(7_000L, "Coop", muri, "Muri bei Bern"))
        // "muri" is typed too: the neighbour is the place meant, and its shop is found around it.
        assertEquals(listOf(7_000L), WordSearch(index).search("coop bern muri", zurich).map { it.osm?.id })
        assertTrue("coop" to muri in index.fromAt)

        // Named by "bern" alone, it is still not looked around.
        index.fromAt.clear()
        WordSearch(index).search("restaurant bern", zurich)
        assertTrue(index.fromAt.none { it.second == muri })
    }

    @Test
    fun aTownBesideTheTownLookedAroundIsHiddenByAnyTownTypedInFullBesideIt() {
        val city = OfflinePlace("Bern", OsmId(OsmType.Node, 1), "place", "city", "City", bern)
        val ostermundigen = GeoPoint(46.9564, 7.4874)
        val nearest = OfflinePlace("Ostermundigen", OsmId(OsmType.Node, 2), "place", "town", "Town", ostermundigen)
        val muri = GeoPoint(46.9290, 7.4871)
        val town = OfflinePlace("Muri bei Bern", OsmId(OsmType.Node, 3), "place", "town", "Town", muri)
        val shops = chain + shop(7_000L, "Coop", muri, "Muri bei Bern")
        // Ostermundigen, nearer the map, is the town typed in full that is looked around; Muri bei
        // Bern, named by "bern" alone, lies 3 km from Bern, also typed in full: not looked around.
        val index = Places(shops + city + nearest + town)
        WordSearch(index).search("coop bern ostermundigen", zurich)
        assertEquals(listOf(ostermundigen), index.fromAt.filter { it.first == "coop" && it.second != zurich.centre }.map { it.second })

        // With the city of that name more than 10 km from it, the town still counts by "bern".
        val far = Places(shops + city.copy(point = GeoPoint(46.75, 7.30)) + nearest + town)
        WordSearch(far).search("coop bern ostermundigen", zurich)
        assertTrue("coop" to muri in far.fromAt)

        // With the town looked around far from it ("coop zurich bern" looks around Zürich), the town
        // beside Bern is the only one looked around there.
        val zurichCity = OfflinePlace("Zürich", OsmId(OsmType.Node, 4), "place", "city", "City", GeoPoint(47.3800, 8.5450))
        val elsewhere = Places(shops + city + zurichCity + town)
        WordSearch(elsewhere).search("coop zurich bern", zurich)
        assertTrue("coop" to muri in elsewhere.fromAt)
    }

    @Test
    fun aTownBesideTwoTownsTypedInFullIsHiddenOnlyWhenTheyAllLieBesideIt() {
        val city = OfflinePlace("Bern", OsmId(OsmType.Node, 1), "place", "city", "City", bern)
        val muriBeiBern = GeoPoint(46.9290, 7.4871)
        val town = OfflinePlace("Muri bei Bern", OsmId(OsmType.Node, 2), "place", "town", "Town", muriBeiBern)
        val shops = chain + shop(7_000L, "Coop", muriBeiBern, "Muri bei Bern")

        fun muriAt(point: GeoPoint) = OfflinePlace("Muri", OsmId(OsmType.Node, 3), "place", "town", "Town", point)

        fun looksAroundMuriBeiBern(muri: OfflinePlace): Boolean {
            val index = Places(shops + city + town + muri)
            WordSearch(index).search("coop bern muri", zurich)
            return "coop" to muriBeiBern in index.fromAt
        }
        // A town named Muri 2 km away, nearer the map and so the town looked around, and Bern 3 km
        // away, both typed in full, hold both typed words of its name (bern, muri): it is not looked around.
        assertFalse(looksAroundMuriBeiBern(muriAt(GeoPoint(46.9150, 7.5000))))
        // With Muri 11 km away and farther from the map, Bern is the town looked around, and Bern alone
        // beside it does not name "muri": Muri bei Bern is looked around.
        assertTrue(looksAroundMuriBeiBern(muriAt(GeoPoint(46.8500, 7.4000))))
    }

    @Test
    fun aTownBesideTheCityNamedInFullIsStillLookedAroundByAWholePartOfItsName() {
        val bielBienne = GeoPoint(47.1368, 7.2468)
        val biel = GeoPoint(47.1700, 7.2900)
        val city = OfflinePlace("Biel", OsmId(OsmType.Node, 1), "place", "city", "City", biel)
        val twoNames = OfflinePlace("Biel/Bienne", OsmId(OsmType.Node, 2), "place", "city", "City", bielBienne)
        val index = Places(chain + city + twoNames + shop(7_000L, "Coop", bielBienne, "Biel/Bienne"))
        // 5 km apart, "biel" is all of one of the other city's names: it is looked around too.
        assertEquals(listOf(7_000L), WordSearch(index).search("coop biel", zurich).map { it.osm?.id })
        assertEquals(listOf("biel" to zurich.centre, "coop" to zurich.centre, "coop" to biel, "coop" to bielBienne), index.fromAt)
    }

    @Test
    fun aTownFarFromTheCityNamedInFullIsStillLookedAroundByAWordOfItsName() {
        val far = GeoPoint(51.5274, 12.1609)
        val lech = GeoPoint(48.0480, 10.8820)
        val landsberg = OfflinePlace("Landsberg", OsmId(OsmType.Node, 1), "place", "town", "Town", far)
        val town = OfflinePlace("Landsberg am Lech", OsmId(OsmType.Node, 2), "place", "town", "Town", lech)
        val index = Places(chain + landsberg + town + shop(7_000L, "Coop", lech, "Landsberg am Lech"))
        val found = WordSearch(index).search("coop landsberg", zurich)
        // 400 km apart they are two places: the nearer town's shop is found, looked up around it.
        assertEquals(listOf(7_000L), found.map { it.osm?.id })
        assertEquals(listOf("landsberg" to zurich.centre, "coop" to zurich.centre, "coop" to far, "coop" to lech), index.fromAt)
    }

    @Test
    fun umlautsTypedAsAeOeUeFindThePlacesWrittenWithThem() {
        val bakery = OfflinePlace("Bäckerei Kündig", OsmId(OsmType.Node, 7_000), "shop", "bakery", "Bakery", GeoPoint(47.3770, 8.5420))
        val city = OfflinePlace("Zürich", OsmId(OsmType.Node, 7_001), "place", "city", "City", GeoPoint(47.3800, 8.5450))
        val street = OfflinePlace("Zürichstrasse", null, "highway", "residential", "Street", GeoPoint(47.3771, 8.5418))
        val index = Places(chain + bakery + city + street)
        assertEquals(listOf(7_000L), WordSearch(index).search("baeckerei", zurich).map { it.osm?.id })
        assertEquals(listOf(7_000L), WordSearch(index).search("baeckerei kuendig", zurich).map { it.osm?.id })
        // A region keeps a place's other names without accents: there the spelling alone finds it.
        val sterchi = shop(7_002, "Sterchi", GeoPoint(47.3768, 8.5416), "Zürich").copy(otherWords = "backerei konditorei")
        assertEquals(listOf(7_002L), WordSearch(Places(chain + sterchi)).search("baeckerei", zurich).map { it.osm?.id })
        // Typed so far, the spelling finds the places too: "baeck" is "back".
        assertEquals(listOf(7_000L), WordSearch(index).search("baeck", zurich).map { it.osm?.id })
        // The city before the street named after it, though the street is nearer: "zuerich" names Zürich,
        // in one source's answer and in the answers of regions and areas put together, which read the query as typed.
        assertEquals(listOf("Zürich", "Zürichstrasse"), WordSearch(index).search("zuerich", zurich).map { it.name })
        assertEquals(listOf("Zürich", "Zürichstrasse"), ordered(listOf(street, city), normalizeForMatch("zuerich"), zurich).map { it.name })
    }

    @Test
    fun anUmlautsSpellingFindsOnlyPlacesWithTheUmlautWhereItWasTyped() {
        val aesch = OfflinePlace("Aesch", OsmId(OsmType.Node, 7_100), "place", "village", "Village", GeoPoint(47.47, 7.59))
        val asch = OfflinePlace("Äsch", OsmId(OsmType.Node, 7_101), "place", "hamlet", "Hamlet", GeoPoint(47.30, 8.50))
        val blueBar = shop(7_102, "Blue Bar", GeoPoint(47.3772, 8.5419), "Zürich")
        val flowers = shop(7_103, "Blumen Krämer", GeoPoint(47.3770, 8.5417), "Zürich")
        val mueller = shop(7_104, "Mueller Optik", GeoPoint(47.3775, 8.5425), "Zürich")
        val muller = shop(7_105, "Müller Reisen", GeoPoint(47.3765, 8.5410), "Zürich")
        val index = Places(chain + aesch + asch + blueBar + flowers + mueller + muller)
        // Both spellings are places' names: Aesch as written, Äsch by its umlaut.
        assertEquals(setOf(7_100L, 7_101L), WordSearch(index).search("aesch", zurich).map { it.osm?.id }.toSet())
        assertEquals(setOf(7_104L, 7_105L), WordSearch(index).search("mueller", zurich).map { it.osm?.id }.toSet())
        // "blue" also looks up "blu", but Blumen has no "ü" where "ue" was typed.
        assertEquals(listOf(7_102L), WordSearch(index).search("blue", zurich).map { it.osm?.id })
        // A word of three letters is still being typed, or French: "rue" is not "Rüti".
        val rueti = shop(7_106, "Rüti Beck", GeoPoint(47.3771, 8.5421), "Rüti")
        assertEquals(emptyList(), WordSearch(Places(chain + rueti)).search("rue", zurich))
        // A word nothing has either way finds nothing.
        assertEquals(emptyList(), WordSearch(index).search("queue", zurich))
        assertEquals("munchen", umlautSpellingFolded("muenchen"))
    }

    @Test
    fun anUmlautsSpellingFindsThePlacesInViewBeyondTheNearestBesideIt() {
        // A tall, narrow view, 300 m wide and 4.4 km tall: 450 bakeries just east of it, all nearer
        // the centre than those in view 1.7 km up; the nearest 400 read for "backerei" lie beside it.
        val bakery = { id: Long, name: String, point: GeoPoint ->
            OfflinePlace(name, OsmId(OsmType.Node, id), "shop", "bakery", "Bakery", point, "Zürich")
        }
        val beside =
            (0 until 450).map {
                bakery(8_000L + it, "Bäckerei $it", GeoPoint(47.3769 + (it % 30) * 0.0003, 8.5442 + (it / 30) * 0.0003))
            }
        val up = GeoPoint(47.3919, 8.5417)
        val inView = (0 until 3).map { bakery(9_000L + it, "Bäckerei Hoch $it", GeoPoint(up.lat + it * 0.0002, up.lon)) }
        val area = zurich.copy(view = GeoBox(west = 8.5397, south = 47.3569, east = 8.5437, north = 47.3969))
        val found = WordSearch(Places(beside + inView)).search("baeckerei", area)
        // The view's own first, read through the spelling's look-up in view, then the nearest beside it.
        assertEquals(listOf(9_000L, 9_001L, 9_002L), found.take(3).map { it.osm?.id })
        assertEquals(3 + WordSearch.RESULTS, found.size)
        // A place in view written with "ae" is found by the word as typed, and one written without the
        // umlaut is read by the spelling's look-up but has no "ä" where "ae" was typed.
        val written = bakery(9_100L, "Baeckerei Alt", GeoPoint(up.lat - 0.0002, up.lon))
        val plain = bakery(9_101L, "Backerei Neu", GeoPoint(up.lat - 0.0004, up.lon))
        val both = WordSearch(Places(beside + inView + written + plain)).search("baeckerei", area)
        assertEquals(listOf(9_100L, 9_000L, 9_001L, 9_002L), both.take(4).map { it.osm?.id })
        assertEquals(4 + WordSearch.RESULTS, both.size)
        assertTrue(both.none { it.osm?.id == 9_101L })
    }

    @Test
    fun aWordWithItsOwnPlacesDoesNotReadEveryPlaceOfACommonSpelling() {
        // 5,001 places start a word with "cour", more than a word beside another may look up.
        val courts =
            (0 until 5_001).map {
                shop(
                    9_000L + it,
                    "Cour ${it % 50}",
                    GeoPoint(
                        47.3769 + (it % 70) * 0.001,
                        8.5417 + (it / 70) * 0.001,
                    ),
                    null,
                )
            }
        val coeur = shop(7_300, "Coeur Bar", GeoPoint(46.95, 7.45), "Bern")
        val index = Places(courts + coeur)
        assertEquals(listOf(7_300L), WordSearch(index).search("coeur", zurich).map { it.osm?.id })
        // "coeur" is read as typed alone: no box around the map for every "cour".
        assertEquals(listOf("coeur" to zurich.centre), index.fromAt)
        assertEquals(emptyList(), index.boxes)
    }

    @Test
    fun aTownNamedByItsUmlautsSpellingNarrowsTheSearch() {
        val point = GeoPoint(47.0847, 8.4325)
        val village = OfflinePlace("Küssnacht", OsmId(OsmType.Node, 7_200), "place", "village", "Village", point)
        val shops = (0 until 2).map { shop(7_210L + it, "Coop", GeoPoint(point.lat + it * 0.001, point.lon), "Küssnacht") }
        val index = Places(chain + shops + village)
        // The 400 Coops nearest the map are all in Zürich: those of Küssnacht are looked up around it.
        assertEquals(listOf(7_211L, 7_210L), WordSearch(index).search("coop kussnacht", zurich).map { it.osm?.id })
        assertEquals(listOf(7_211L, 7_210L), WordSearch(index).search("coop kuessnacht", zurich).map { it.osm?.id })
    }

    @Test
    fun aCityNamedInFullByItsUmlautsSpellingIsNotLookedAroundAgainAtATownNamedAfterIt() {
        val gottingen = GeoPoint(51.5413, 9.9158)
        val rosdorf = GeoPoint(51.5000, 9.9000)
        val city = OfflinePlace("Göttingen", OsmId(OsmType.Node, 1), "place", "city", "City", gottingen)
        val town = OfflinePlace("Rosdorf bei Göttingen", OsmId(OsmType.Node, 2), "place", "town", "Town", rosdorf)
        val shops = chain + shop(7_300L, "Coop", gottingen, "Göttingen") + shop(7_301L, "Coop", rosdorf, "Rosdorf bei Göttingen")

        // "goettingen" names the city in full: its look-up reads its neighbour's shop, the neighbour is not looked around.
        val index = Places(shops + city + town)
        assertEquals(setOf(7_300L, 7_301L), WordSearch(index).search("coop goettingen", zurich).map { it.osm?.id }.toSet())
        assertTrue("coop" to gottingen in index.fromAt)
        assertTrue(index.fromAt.none { it.second == rosdorf })

        // Another word of the neighbour's name is typed too: it is looked around.
        index.fromAt.clear()
        assertEquals(listOf(7_301L), WordSearch(index).search("coop goettingen rosdorf", zurich).map { it.osm?.id })
        assertTrue("coop" to rosdorf in index.fromAt)

        // Without the city, the town named after it narrows the search by the same spelling.
        val alone = Places(shops + town)
        assertTrue(7_301L in WordSearch(alone).search("coop goettingen", zurich).map { it.osm?.id })
        assertTrue("coop" to rosdorf in alone.fromAt)

        // A city 5 km away, all of one of whose names is typed by its umlauts' spelling, is still looked around.
        val twoNames = OfflinePlace("Göttingen/Gottinga", OsmId(OsmType.Node, 3), "place", "city", "City", rosdorf)
        val beside = Places(shops + city + twoNames)
        WordSearch(beside).search("coop goettingen", zurich)
        assertTrue("coop" to gottingen in beside.fromAt)
        assertTrue("coop" to rosdorf in beside.fromAt)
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
    fun aTownTypedByAnotherOfItsNamesWithUmlautsSpelledNarrowsTheSearch() {
        // Moutier, whose German name Münster a region keeps without accents among its other names.
        val moutier = GeoPoint(47.2795, 7.3707)
        val town = OfflinePlace("Moutier", OsmId(OsmType.Node, 9), "place", "town", "Town", moutier, otherWords = "munster")
        val shops = (0 until 2).map { shop(9_000L + it, "Coop", GeoPoint(moutier.lat + it * 0.001, moutier.lon), "Vieille Ville, Moutier") }
        // "muenster", as a keyboard without umlauts writes it, names it as "munster" does.
        for (typed in listOf("coop munster", "coop muenster")) {
            assertEquals(listOf(9_001L, 9_000L), WordSearch(Places(chain + shops + town)).search(typed, zurich).map { it.osm?.id }, typed)
        }
        assertTrue(town.isNamed("muenster"))
        // Alone, it finds the town before the streets with the word nearer the map.
        val streets = (0 until 5).map { shop(9_100L + it, "Münstergasse", GeoPoint(47.37 + it * 0.001, 8.54), "Zürich") }
        assertEquals("Moutier", WordSearch(Places(streets + town)).search("muenster", zurich).first().name)
        // A spelling of fewer than four letters is no name, as a word of another name of fewer is not.
        val short = town.copy(otherWords = "bos")
        assertFalse(short.isNamed("boes"))
        assertEquals(emptyList(), WordSearch(Places(chain + shops + short)).search("coop boes", zurich))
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

    @Test
    fun commonWordAndPolarSearchesWrapAcrossAntimeridianAndClampToGlobe() {
        // Places straddling ±180° around 179.99° / -179.99° (Fiji): box searches must split at ±180°
        // and count places across the dateline in the circle instead of scanning outside or passing > 180°.
        val eastSide =
            (0 until 35).map {
                OfflinePlace(
                    "Coastal Track E$it",
                    OsmId(OsmType.Way, 10_000L + it),
                    "highway",
                    "path",
                    "Street",
                    GeoPoint(-16.79 + (it % 7) * 0.001, 179.985 + (it / 7) * 0.002),
                )
            }
        val westSide =
            (0 until 5_965).map {
                val nearDateline = it < 35
                val lon = if (nearDateline) -179.998 + (it / 7) * 0.002 else -179.5 + (it / 80) * 0.01
                val lat = if (nearDateline) -16.79 + (it % 7) * 0.001 else -16.79 + (it % 80) * 0.005
                OfflinePlace(
                    "Coastal Track W$it",
                    OsmId(OsmType.Way, 20_000L + it),
                    "highway",
                    "path",
                    "Street",
                    GeoPoint(lat, lon),
                )
            }
        val seenBoxes = ArrayList<GeoBox>()
        val baseIndex = Places(eastSide + westSide)
        val checkingIndex =
            object : PlaceWords by baseIndex {
                override fun fromIn(
                    word: String,
                    box: GeoBox,
                    at: GeoPoint,
                    limit: Long,
                ): List<OfflinePlace> {
                    seenBoxes += box
                    return baseIndex.fromIn(word, box, at, limit)
                }

                override fun countIn(box: GeoBox): Long {
                    seenBoxes += box
                    return baseIndex.countIn(box)
                }
            }
        val taveuni = SearchArea(GeoPoint(-16.79, 179.995), zoom = 14.0, halfDiagonalMeters = 3_000.0)
        val found = WordSearch(checkingIndex).search("track", taveuni)
        assertTrue(seenBoxes.isNotEmpty())
        assertTrue(
            seenBoxes.all { it.west >= -180.0 && it.east <= 180.0 && it.south >= -90.0 && it.north <= 90.0 },
            "boxes must stay within globe bounds: $seenBoxes",
        )
        assertTrue(found.any { it.point.lon < 0.0 }, "must find nearest tracks across -180°: $found")
        assertEquals(0, baseIndex.everywhere, "common word near ±180° should resolve via split boxes")

        // Near the north pole, queried boxes must clamp to north <= 90.0.
        seenBoxes.clear()
        val polar =
            (0 until 450).map {
                OfflinePlace(
                    "Pole Buoy $it",
                    OsmId(OsmType.Node, 30_000L + it),
                    "man_made",
                    "beacon",
                    "Beacon",
                    GeoPoint(
                        89.995,
                        -179.5 + it * 0.001,
                    ),
                )
            } +
                (0 until 5_600).map {
                    OfflinePlace(
                        "Pole Buoy Far $it",
                        OsmId(OsmType.Node, 40_000L + it),
                        "man_made",
                        "beacon",
                        "Beacon",
                        GeoPoint(
                            89.5,
                            0.0 + it * 0.001,
                        ),
                    )
                }
        val polarArea = SearchArea(GeoPoint(89.995, 179.995), zoom = 14.0, halfDiagonalMeters = 3_000.0)
        val polarIndex = Places(polar)
        WordSearch(
            object : PlaceWords by polarIndex {
                override fun countIn(box: GeoBox): Long {
                    seenBoxes += box
                    return polarIndex.countIn(box)
                }
            },
        ).search("buoy", polarArea)
        assertTrue(seenBoxes.all { it.north <= 90.0 && it.south >= -90.0 }, "polar boxes must clamp to ±90°: $seenBoxes")

        // View-constrained common-word searches near ±180° and near 90° exercise within(), nearestIn(), and intersectedWith().
        seenBoxes.clear()
        val viewBoxes = ArrayList<GeoBox>()
        val eastViewArea =
            SearchArea(
                GeoPoint(-16.79, 179.995),
                zoom = 14.0,
                halfDiagonalMeters = 3_000.0,
                view = GeoBox(west = 179.985, south = -16.80, east = 180.0, north = -16.78),
            )
        val inViewFound =
            WordSearch(
                object : PlaceWords by baseIndex {
                    override fun fromIn(
                        word: String,
                        box: GeoBox,
                        at: GeoPoint,
                        limit: Long,
                    ): List<OfflinePlace> {
                        viewBoxes += box
                        return baseIndex.fromIn(word, box, at, limit)
                    }

                    override fun countIn(box: GeoBox): Long {
                        viewBoxes += box
                        return baseIndex.countIn(box)
                    }
                },
            ).search("track", eastViewArea)
        assertTrue(
            eastViewArea.view in viewBoxes,
            "within() must intersect antimeridian box with view: $viewBoxes",
        )
        assertTrue(
            inViewFound.isNotEmpty() && inViewFound.any { it.point.lon < 0.0 },
            "must return outside dateline hits after in-view: $inViewFound",
        )

        val polarViewArea =
            SearchArea(
                GeoPoint(89.995, -179.3),
                zoom = 14.0,
                halfDiagonalMeters = 3_000.0,
                view = GeoBox(west = -179.6, south = 89.98, east = -179.0, north = 90.0),
            )
        val polarInView = WordSearch(Places(polar)).search("buoy", polarViewArea)
        assertEquals(30, polarInView.size)

        // Direct GeoBox.intersectedWith checks: overlapping vs disjoint.
        val a = GeoBox(west = 179.9, south = -17.0, east = 180.0, north = -16.5)
        val b = GeoBox(west = 179.95, south = -16.8, east = 180.0, north = -16.0)
        assertEquals(GeoBox(west = 179.95, south = -16.8, east = 180.0, north = -16.5), a.intersectedWith(b))
        assertEquals(null, GeoBox(west = -180.0, south = -17.0, east = -179.9, north = -16.5).intersectedWith(a))
    }
}
