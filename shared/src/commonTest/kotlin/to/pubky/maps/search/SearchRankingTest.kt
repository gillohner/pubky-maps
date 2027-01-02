package to.pubky.maps.search

import kotlinx.serialization.Serializable
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceSource
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class SearchRankingTest {
    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    private fun rank(
        slug: String,
        query: String,
    ) = SearchRanking.rank(query, Fixtures.zurich, Fixtures.photon(slug), Fixtures.pinakes(slug))

    @Test
    fun theSameOsmPlaceFromBothSourcesIsOneRowWithTheCardAndPhotonsAddress() {
        val rows = rank("kunsthaus", "kunsthaus")
        val museum = rows.filter { it.place.osm == OsmId(OsmType.Relation, 3768127) }
        assertEquals(1, museum.size)
        val row = museum.single()
        assertEquals("https://www.openstreetmap.org/relation/3768127", row.place.uri)
        assertEquals(PlaceSource.Pinakes, row.place.source)
        assertEquals("Heimplatz 1, 8001 Zürich", row.place.address)
        assertEquals("Museum", row.place.category)
        assertEquals(0, row.photonRank)
        assertEquals(0, row.pinakesRank)
        assertEquals(2, row.collections)
        assertTrue(row.onPubky)
    }

    @Test
    fun anOsmCardAndAWikidataCardOfOnePlaceAreOneRow() {
        val rows = rank("zuerich", "zürich")
        val city = rows.filter { it.place.osm == OsmId(OsmType.Relation, 1682248) }
        assertEquals(1, city.size)
        assertEquals("https://www.openstreetmap.org/relation/1682248", city.single().place.uri)
        assertTrue(rows.none { it.place.uri == "https://www.wikidata.org/wiki/Q72" })
    }

    @Test
    fun aPlaceOnlyPinakesKnowsIsListed() {
        val rows = rank("hauptbahnhof", "hauptbahnhof")
        val hb = rows.single { it.place.osm == OsmId(OsmType.Node, 1236383343) }
        assertNull(hb.photonRank)
        assertEquals(PlaceSource.Pinakes, hb.place.source)
        assertEquals("Train station", hb.place.category)
    }

    @Test
    fun aPlaceOnlyPhotonKnowsKeepsItsOsmLink() {
        val row = rank("zoo", "zoo").single { it.place.osm == OsmId(OsmType.Relation, 9344765) }
        assertEquals("https://www.openstreetmap.org/relation/9344765", row.place.uri)
        assertEquals(PlaceSource.Photon, row.place.source)
        assertEquals("Zoo", row.place.category)
        assertEquals(17.0, row.place.zoom)
    }

    @Test
    fun aStopListedAsSeveralPlatformsIsOneRow() {
        val rows = rank("kunsthaus", "kunsthaus")
        assertEquals(1, rows.count { it.place.title == "Kunsthaus" && it.place.category == "Tram stop" })
        assertEquals(1, rows.count { it.place.title == "Kunsthaus" && it.place.category == "Bus stop" })
        // A platform of the stop is the stop.
        assertEquals(0, rows.count { it.place.title == "Kunsthaus" && it.place.category == "Platform" })
        assertEquals(1, rank("letzigrund", "letzigrund").count { it.place.category == "Platform" })
        // Same-name shops are distinct places and stay.
        assertTrue(rank("spruengli", "sprüngli").count { it.place.title == "Sprüngli" } >= 5)
    }

    @Test
    fun everyRowHasAKindForItsIcon() {
        assertEquals(PlaceKind.Culture, rank("kunsthaus", "kunsthaus").first().kind)
        assertEquals(PlaceKind.Transit, rank("hauptbahnhof", "hauptbahnhof").first().kind)
        assertEquals(PlaceKind.Area, rank("zuerich", "zürich").first().kind)
        assertEquals(PlaceKind.Street, rank("bahnhofstrasse", "bahnhofstrasse").first().kind)
        assertEquals(PlaceKind.Cafe, rank("conditorei-schober", "conditorei schober").first().kind)
        assertEquals(PlaceKind.Nature, rank("uetliberg", "uetliberg").first().kind)
        assertEquals(PlaceKind.Education, rank("eth", "eth").first().kind)
        assertEquals(PlaceKind.Bakery, rank("spruengli", "sprüngli").first().kind)
    }

    @Test
    fun textMatchLevels() {
        fun t(
            query: String,
            title: String,
            address: String? = null,
        ) = SearchRanking.textMatch(normalizeForMatch(query), title, address)
        assertEquals(1.0, t("Zurich", "Zürich"))
        assertEquals(0.9, t("zoo", "Zoo Zürich"))
        assertEquals(0.8, t("hauptbahnhof", "Zürich Hauptbahnhof"))
        assertEquals(0.75, t("zoo", "Zoologieweiher"))
        assertEquals(0.7, t("haupt zur", "Zürich Hauptbahnhof"))
        assertEquals(0.5, t("bahnhof", "Zürich Hauptbahnhof"))
        assertEquals(0.4, t("sprungli bahnhofstrasse", "Sprüngli", "Bahnhofstrasse 21, 8001 Zürich"))
        assertEquals(0.2, t("xyz", "Sprüngli"))
        // Umlauts typed as "ae", "oe" and "ue" grade as the umlauts: Zürich above a place spelled "Zuerich".
        assertEquals(1.0, t("zuerich", "Zürich"))
        assertEquals(0.9, t("zuerich", "Zuerich Apotheke"))
        assertEquals(0.4, t("spruengli bahnhofstrasse", "Sprüngli", "Bahnhofstrasse 21, 8001 Zürich"))
        assertEquals(0.4, t("spruengli bahnhofstrasse", "Sprüngli", "Bahnhofstrasse 21, 3000 Bern"))
        assertEquals(0.4, t("spruengli kuessnacht", "Sprüngli", "Küssnacht"))
        assertEquals(0.4, t("kuessnacht", "", "Küssnacht"))
        assertEquals(0.4, t("coop kuessnacht", "Coop", "Küssnacht"))
        assertEquals(0.4, t("coop kuessnacht", "Coop", "Bahnhofstrasse 1, 6403 Küssnacht"))
        assertEquals(0.2, t("coop blue", "Coop", "Blumenweg 1, Zürich"))
        assertEquals(0.2, t("blue", "Blumen Krämer"))
        assertEquals("backerei", umlautSpellingFolded("baeckerei"))
        assertEquals("feuerwehrgeratehaus", umlautSpellingFolded("feuerwehrgeraetehaus"))
        assertEquals("steuerburo", umlautSpellingFolded("steuerbuero"))
        assertEquals(null, umlautSpellingFolded("rue"))
        assertEquals(null, umlautSpellingFolded("quelle"))
        assertEquals(null, umlautSpellingFolded("neue"))
        assertEquals(null, umlautSpellingFolded("bern"))
        assertEquals("baeckerei kuendig", umlautsSpelled("Bäckerei Kündig"))
    }

    @Test
    fun overtureResultsRankBelowOsmAndPinakesAndMergeMatchingUri() {
        val exactOverture =
            OfflinePlace(
                name = "Kunsthaus",
                osm = null,
                key = "overture",
                value = "coffee_shop",
                category = "Coffee shop",
                point = GeoPoint(47.3702, 8.5480),
                locality = "8001 Zürich",
                address = "Heimplatz 2",
                overtureId = "ov-1",
                uri = "https://coffee-kunsthaus.ch",
            )
        val osmPartial =
            OfflinePlace(
                name = "Kunsthaus Café Zürich",
                osm = OsmId(OsmType.Node, 42),
                key = "amenity",
                value = "cafe",
                category = "Café",
                point = GeoPoint(47.3705, 8.5485),
            )
        val pinakesOnOverture =
            PinakesPlace(
                uri = "https://coffee-kunsthaus.ch",
                name = "Kunsthaus Coffee",
                type = "CafeOrCoffeeShop",
                osm = null,
                point = GeoPoint(47.3702, 8.5480),
                rank = 0,
                collections = 2,
            )
        val ranked =
            SearchRanking.rank(
                query = "kunsthaus",
                area = Fixtures.zurich,
                photon = emptyList(),
                pinakes = listOf(pinakesOnOverture),
                offline = listOf(osmPartial, exactOverture),
            )
        assertEquals(2, ranked.size, "Overture and Pinakes sharing uri merge into one row")
        assertEquals(PlaceSource.Map, ranked[0].place.source, "OSM result ranks above Overture even with partial text match")
        assertEquals(PlaceSource.Overture, ranked[1].place.source)
        assertEquals("ov-1", ranked[1].place.overtureId)
        assertEquals(PlaceKind.Cafe, ranked[1].kind)
        assertTrue(ranked[1].onPubky)
        assertEquals(2, ranked[1].collections)
    }

    @Test
    fun normalizationIgnoresCaseAccentsAndPunctuation() {
        assertEquals("strasse 1 zurich", normalizeForMatch("  Straße  1,Zürich "))
        assertEquals("eth zurich zentrum", normalizeForMatch("ETH Zürich, Zentrum"))
        assertEquals("", normalizeForMatch(""))
        assertEquals("", normalizeForMatch("  -- , . "))
        assertEquals("cafe 42", normalizeForMatch("CAFE-42!"))
        assertEquals("cafe zurich", normalizeForMatch(" --cafe Zürich--"))
        assertTrue(hasNormalizedWordStartingWith("grand cafe odeon", "gra"))
        assertTrue(hasNormalizedWordStartingWith("grand cafe odeon", "caf"))
        assertTrue(hasNormalizedWordStartingWith("grand cafe odeon", "ode"))
        assertTrue(!hasNormalizedWordStartingWith("grand cafe odeon", "feo"))
        assertTrue(!hasNormalizedWordStartingWith("grand cafe odeon", "odeonx"))
        assertTrue(!hasNormalizedWordStartingWith("grand cafe odeon", "grandc"))
        assertTrue(!hasNormalizedWordStartingWith("grand cafe odeon", ""))
        assertTrue(!hasNormalizedWordStartingWith("", "a"))
    }

    @Test
    fun aPlaceFoundByAnotherNameRanksAsOneFoundByItsName() {
        val here = Fixtures.zurich.centre
        // As a downloaded region's search file gives them: Genève with its names in other languages.
        val city = OfflinePlace("Genève", OsmId(OsmType.Node, 1), "place", "city", "City", here, otherWords = "geneva genf ginevra")
        val street = OfflinePlace("Genevastrasse", OsmId(OsmType.Way, 2), "highway", "residential", "Street", here)
        val lake = OfflinePlace("Lac de Genève", OsmId(OsmType.Way, 3), "natural", "water", "Water", here)
        val rows = SearchRanking.rank("geneva", Fixtures.zurich, emptyList(), emptyList(), listOf(street, lake, city))
        assertEquals(listOf("Genève", "Genevastrasse", "Lac de Genève"), rows.map { it.place.title })
        // A word typed in part matches the other names as it matches a name.
        assertEquals(
            "Genève",
            SearchRanking
                .rank("ginev", Fixtures.zurich, emptyList(), emptyList(), listOf(lake, city))
                .first()
                .place.title,
        )
        // Without other names nothing changes: the name alone is compared.
        val plain =
            SearchRanking.rank(
                "geneva",
                Fixtures.zurich,
                emptyList(),
                emptyList(),
                listOf(street, lake, city.copy(otherWords = null)),
            )
        assertEquals("Genevastrasse", plain.first().place.title)
        // A card kept for the element does not take the other names from its row.
        val card =
            PinakesPlace("https://www.openstreetmap.org/node/1", "Genève", here, "City", OsmId(OsmType.Node, 1), collections = 0, rank = 0)
        val withCard = SearchRanking.rank("geneva", Fixtures.zurich, emptyList(), listOf(card), listOf(street, lake, city))
        assertEquals(listOf("Genève", "Genevastrasse", "Lac de Genève"), withCard.map { it.place.title })
    }

    @Test
    fun umlautsSpelledInLocalityAddressAndOtherNamesRankAboveWeakerMatches() {
        val here = Fixtures.zurich.centre
        // Offline locality match when the title itself has no umlaut ("Coop" in "Küssnacht").
        val coopBern = OfflinePlace("Coop", OsmId(OsmType.Node, 10), "shop", "supermarket", "Supermarket", here, locality = "Bern")
        val coopKuessnacht =
            OfflinePlace(
                "Coop",
                OsmId(OsmType.Node, 11),
                "shop",
                "supermarket",
                "Supermarket",
                GeoPoint(here.lat + 0.002, here.lon),
                locality = "Küssnacht",
            )
        val offlineLocality =
            SearchRanking.rank("coop kuessnacht", Fixtures.zurich, emptyList(), emptyList(), listOf(coopBern, coopKuessnacht))
        assertEquals(listOf("Küssnacht", "Bern"), offlineLocality.map { it.place.locality })

        // Online address match when the title itself has no umlaut.
        val onlineBern = photonPlace(12, "Coop", here.lat, here.lon, rank = 0, key = "shop", value = "supermarket").copy(city = "Bern")
        val onlineKuessnacht =
            PhotonPlace(
                osm = OsmId(OsmType.Node, 13),
                name = "Coop",
                point = GeoPoint(here.lat + 0.002, here.lon),
                osmKey = "shop",
                osmValue = "supermarket",
                type = "house",
                street = "Bahnhofstrasse",
                houseNumber = "1",
                postcode = "6403",
                city = "Küssnacht",
                state = null,
                country = null,
                rank = 0,
            )
        val onlineAddress = SearchRanking.rank("coop kuessnacht", Fixtures.zurich, listOf(onlineBern, onlineKuessnacht), emptyList())
        assertEquals(listOf("Bahnhofstrasse 1, 6403 Küssnacht", "Bern"), onlineAddress.map { it.place.address })

        // Alternate name stored without accents ("backerei konditorei") ranks 0.8 / 0.7 for "baeckerei" / "baeck".
        val sterchi =
            OfflinePlace(
                "Sterchi",
                OsmId(OsmType.Node, 14),
                "shop",
                "bakery",
                "Bakery",
                GeoPoint(here.lat + 0.002, here.lon),
                otherWords = "backerei konditorei",
            )
        val streetMatch =
            OfflinePlace(
                "Café",
                OsmId(OsmType.Node, 15),
                "amenity",
                "cafe",
                "Café",
                here,
                address = "Bäckereistrasse 1",
            )
        val backhaus = OfflinePlace("Backhaus", OsmId(OsmType.Node, 16), "shop", "bakery", "Bakery", here)
        val baeckereihaus = OfflinePlace("Baeckereihaus", OsmId(OsmType.Node, 22), "shop", "bakery", "Bakery", here)
        assertEquals(
            listOf("Sterchi", "Baeckereihaus", "Café", "Backhaus"),
            SearchRanking
                .rank(
                    "baeckerei",
                    Fixtures.zurich,
                    emptyList(),
                    emptyList(),
                    listOf(backhaus, baeckereihaus, streetMatch, sterchi),
                ).map {
                    it.place.title
                },
        )
        assertEquals(
            listOf("Baeckereihaus", "Sterchi", "Café", "Backhaus"),
            SearchRanking
                .rank(
                    "baeck",
                    Fixtures.zurich,
                    emptyList(),
                    emptyList(),
                    listOf(backhaus, baeckereihaus, streetMatch, sterchi),
                ).map {
                    it.place.title
                },
        )
        // Words shorter than MIN_SPELLING_LETTERS do not fold against otherWords.
        val baecker = OfflinePlace("Baecker", OsmId(OsmType.Node, 17), "shop", "bakery", "Bakery", GeoPoint(here.lat + 0.01, here.lon))
        assertEquals(
            listOf("Baecker", "Sterchi"),
            SearchRanking.rank("bae", Fixtures.zurich, emptyList(), emptyList(), listOf(sterchi.copy(point = here), baecker)).map {
                it.place.title
            },
        )

        // Umlaut in title combines with a word of otherWords (whole words 0.8 and prefixes 0.7).
        val mueller =
            OfflinePlace(
                "Müller",
                OsmId(OsmType.Node, 18),
                "shop",
                "bakery",
                "Bakery",
                GeoPoint(here.lat + 0.002, here.lon),
                otherWords = "konditorei",
            )
        val konditorei =
            OfflinePlace(
                "Konditorei",
                OsmId(OsmType.Node, 19),
                "shop",
                "bakery",
                "Bakery",
                here,
                address = "Müllergasse 1",
            )
        assertEquals(
            listOf("Müller", "Konditorei"),
            SearchRanking.rank("mueller konditorei", Fixtures.zurich, emptyList(), emptyList(), listOf(konditorei, mueller)).map {
                it.place.title
            },
        )
        assertEquals(
            listOf("Müller", "Konditorei"),
            SearchRanking.rank("muell kond", Fixtures.zurich, emptyList(), emptyList(), listOf(konditorei, mueller)).map {
                it.place.title
            },
        )

        // An unaccented title ("Blumen") with otherWords is never treated as an umlaut match for "blue".
        val blumen =
            OfflinePlace(
                "Blumen",
                OsmId(OsmType.Node, 20),
                "shop",
                "florist",
                "Florist",
                here,
                otherWords = "florist",
            )
        val bluemenStreet =
            OfflinePlace(
                "Café",
                OsmId(OsmType.Node, 21),
                "amenity",
                "cafe",
                "Café",
                GeoPoint(here.lat + 0.002, here.lon),
                address = "Blümenweg 1",
            )
        assertEquals(
            listOf("Café", "Blumen"),
            SearchRanking.rank("blue", Fixtures.zurich, emptyList(), emptyList(), listOf(blumen, bluemenStreet)).map {
                it.place.title
            },
        )
    }

    @Test
    fun aTransitStopRanksBelowThePlaceItIsNamedAfter() {
        val rows = rank("zoo", "zoo")
        assertEquals("Zoo Zürich", rows.first().place.title)
        assertEquals(Prominence.Minor, rows.first { it.place.title == "Zoo" }.prominence)
        assertEquals(Prominence.Landmark, rows.first().prominence)
    }

    @Test
    fun aSemicolonTagListIsALandmarkOrMinorByAnyValueAndLandmarkWins() {
        assertEquals(Prominence.Landmark, prominenceOf("tourism", "attraction;museum"))
        assertEquals(Prominence.Landmark, prominenceOf("tourism", "museum; information"))
        assertEquals(Prominence.Landmark, prominenceOf("tourism", "Information;Museum"))
        assertEquals(Prominence.Minor, prominenceOf("highway", "bus_stop;crossing"))
        assertEquals(Prominence.Minor, prominenceOf("highway", "traffic_signals;bus_stop"))
        assertEquals(Prominence.Ordinary, prominenceOf("amenity", "cafe;restaurant"))
        assertEquals(Prominence.Ordinary, prominenceOf("highway", " ; "))
        assertEquals(Prominence.Ordinary, prominenceOf("tourism", "museums"))
        assertEquals(Prominence.Minor, prominenceOf("information", null))
        assertEquals(Prominence.Minor, prominenceOf(" Information ", "something"))
        assertEquals(Prominence.Ordinary, prominenceOf("shop", "bakery;cafe"))
        assertEquals(Prominence.Ordinary, prominenceOf(null, "museum"))
        assertEquals(Prominence.Landmark, prominenceOf(" Tourism", "Museum"))
    }

    @Test
    fun aFarExactMatchBeatsANearPartialOne() {
        val rows = rank("lugano", "lugano")
        assertEquals("Lugano", rows.first().place.title)
        assertTrue(rows.indexOfFirst { it.place.title == "Lugano Bar" } > 0)
    }

    @Test
    fun aPlacePeopleUseOnPubkyWinsAmongEqualMatches() {
        val area = Fixtures.zurich
        val photon = listOf(photonPlace(1, "Cafe Nord", 47.3770, 8.5418, rank = 0), photonPlace(2, "Cafe Nord", 47.3771, 8.5419, rank = 1))
        val pinakes =
            listOf(
                PinakesPlace(
                    "https://www.openstreetmap.org/node/2",
                    "Cafe Nord",
                    GeoPoint(47.3771, 8.5419),
                    "CafeOrCoffeeShop",
                    OsmId(OsmType.Node, 2),
                    collections = 4,
                    rank = 0,
                ),
            )
        val rows = SearchRanking.rank("cafe nord", area, photon, pinakes)
        assertEquals(OsmId(OsmType.Node, 2), rows.first().place.osm)
    }

    @Test
    fun atMostFifteenRows() {
        val photon = (1..20).map { photonPlace(it.toLong(), "Spot $it", 47.37, 8.54, rank = it - 1) }
        assertEquals(SearchRanking.MAX_RESULTS, SearchRanking.rank("spot", Fixtures.zurich, photon, emptyList()).size)
    }

    @Test
    fun distanceFormatting() {
        assertEquals("0 m", formatDistance(3.0))
        assertEquals("350 m", formatDistance(347.0))
        assertEquals("1 km", formatDistance(998.0))
        assertEquals("1.2 km", formatDistance(1_240.0))
        assertEquals("10 km", formatDistance(9_960.0))
        assertEquals("156 km", formatDistance(155_800.0))
        assertEquals(155.8, distanceMeters(Fixtures.zurich.centre, GeoPoint(46.0038007, 8.9512275)) / 1000, 0.1)
    }

    @Test
    fun categorySearchRanksNearbyPlacesFirstAndHidesFarNameMatchesUntilEverywhere() {
        val berlin =
            SearchArea(
                GeoPoint(52.5200, 13.4050),
                zoom = 15.0,
                halfDiagonalMeters = 1_200.0,
                view = GeoBox(13.385, 52.510, 13.425, 52.530),
            )
        val apotheke = searchCategoryOf("apotheke", listOf("de", "en"))!!
        // Photon only returns a literal "Pharmacy" in Toronto (6,465 km) and a nearby shop named Apotheke.
        val torontoPharmacy =
            photonPlace(999, "Pharmacy", 43.6532, -79.3832, rank = 0, key = "shop", value = "gift")
        val nearNameOnly =
            photonPlace(998, "Apotheke Museum", 52.5210, 13.4060, rank = 1, key = "tourism", value = "museum")
        // Overpass returns local German-named pharmacies with opening hours (none containing "apotheke" in name).
        val overpass =
            listOf(
                OfflinePlace(
                    name = "Bären-Apotheke",
                    osm = OsmId(OsmType.Node, 1),
                    key = "amenity",
                    value = "pharmacy",
                    category = "Pharmacy",
                    point = GeoPoint(52.5202, 13.4052),
                    address = "Torstraße 10, Berlin",
                    openingHours = "Mo-Fr 08:00-19:00",
                ),
                OfflinePlace(
                    name = "Grüne Gesundbrunnen",
                    osm = OsmId(OsmType.Node, 2),
                    key = "amenity",
                    value = "pharmacy",
                    category = "Pharmacy",
                    point = GeoPoint(52.5208, 13.4058),
                ),
            )
        val local =
            SearchRanking.rankWithMeta(
                query = "apotheke",
                area = berlin,
                photon = listOf(torontoPharmacy, nearNameOnly),
                pinakes = emptyList(),
                scope = SearchScope.AreaFirst,
                category = apotheke,
                overpass = overpass,
            )
        assertTrue(local.farLeftOut)
        assertEquals(listOf("Bären-Apotheke", "Grüne Gesundbrunnen", "Apotheke Museum"), local.results.map { it.place.title })
        assertEquals("Mo-Fr 08:00-19:00", local.results.first().openingHours)

        val everywhere =
            SearchRanking.rankWithMeta(
                query = "apotheke",
                area = berlin,
                photon = listOf(torontoPharmacy, nearNameOnly),
                pinakes = emptyList(),
                scope = SearchScope.Everywhere,
                category = apotheke,
                overpass = overpass,
            )
        assertTrue(everywhere.results.any { it.place.title == "Pharmacy" })
    }

    @Test
    fun overnightListsOnlyTheCarParksThatSayMotorhomesMayParkFromEverySource() {
        val bangkok =
            SearchArea(
                GeoPoint(13.7563, 100.5018),
                zoom = 13.0,
                halfDiagonalMeters = 4_000.0,
                view = GeoBox(100.48, 13.74, 100.52, 13.77),
            )

        fun offline(
            id: Long,
            name: String,
            key: String,
            value: String,
            facts: Map<String, String> = emptyMap(),
        ) = OfflinePlace(
            name = name,
            osm = OsmId(OsmType.Way, id),
            key = key,
            value = value,
            category = null,
            point = GeoPoint(13.7560 + id * 0.0001, 100.5020),
            facts = facts,
        )
        val ranked =
            SearchRanking.rankWithMeta(
                query = "overnight",
                area = bangkok,
                photon =
                    listOf(
                        photonPlace(11, "ลานจอดรถ Photon", 13.7570, 100.5010, 0, key = "amenity", value = "parking"),
                        photonPlace(12, "Kept Van Parking", 13.7571, 100.5011, 1, key = "amenity", value = "parking"),
                        photonPlace(13, "Customers Parking", 13.7572, 100.5012, 2, key = "amenity", value = "parking"),
                    ),
                pinakes = emptyList(),
                offline =
                    listOf(
                        offline(1, "ลานจอดรถ Region", "amenity", "parking"),
                        offline(2, "Tents Only", "tourism", "camp_site", mapOf("caravans" to "no")),
                        offline(6, "No Caravan Singular", "tourism", "camp_site", mapOf("caravan" to "no")),
                        offline(7, "Private Camp", "tourism", "camp_site", mapOf("access" to "private")),
                    ),
                category = OVERNIGHT_CATEGORY,
                overpass =
                    listOf(
                        offline(3, "RV Park Riverside", "tourism", "caravan_site"),
                        offline(4, "Riverside Camp", "tourism", "camp_site"),
                        offline(5, "Night Market Parking", "amenity", "parking", mapOf("motorhome" to "yes")),
                        offline(8, "Daytime Motorhome Parking", "amenity", "parking", mapOf("motorhome" to "yes", "overnight" to "no")),
                        offline(9, "No Camping Lot", "amenity", "parking", mapOf("motorhome" to "yes", "camping" to "no")),
                    ),
                keptFacts =
                    mapOf(
                        OsmId(OsmType.Node, 12) to mapOf("amenity" to "parking", "motorhome" to "designated"),
                        OsmId(OsmType.Node, 13) to mapOf("amenity" to "parking", "motorhome" to "yes", "access" to "customers"),
                    ),
            )
        assertEquals(
            setOf("RV Park Riverside", "Riverside Camp", "Night Market Parking", "Kept Van Parking"),
            ranked.results.map { it.place.title }.toSet(),
        )
    }

    @Test
    fun frenchAireKeepsExactVillageNamedAireBesideOvernightPlaces() {
        // Photon's type or any value of a `place` list makes the village a settlement.
        for ((osmValue, type) in listOf("village" to "locality", "hamlet;village" to "other")) {
            assertAireKeepsVillage("place", osmValue, type)
        }
        assertAireKeepsVillage("Place", "Village", "other")
    }

    private fun assertAireKeepsVillage(
        osmKey: String,
        osmValue: String,
        type: String,
    ) {
        val annecy =
            SearchArea(
                GeoPoint(45.899, 6.129),
                zoom = 13.0,
                halfDiagonalMeters = 3_000.0,
                view = GeoBox(6.10, 45.88, 6.16, 45.92),
            )
        val frAire = assertNotNull(searchCategoryOf("aire", listOf("fr")))
        val aireVillage =
            PhotonPlace(
                osm = OsmId(OsmType.Relation, 9_001),
                name = "Aire",
                point = GeoPoint(43.700, -0.263),
                osmKey = osmKey,
                osmValue = osmValue,
                type = type,
                street = null,
                houseNumber = null,
                postcode = "40800",
                city = "Aire-sur-l'Adour",
                state = "Nouvelle-Aquitaine",
                country = "France",
                rank = 0,
            )
        val farNonSettlement =
            photonPlace(9_002, "Aire", 43.710, -0.260, rank = 1, key = "amenity", value = "cafe")
        val ranked =
            SearchRanking.rankWithMeta(
                query = "aire",
                area = annecy,
                photon = listOf(aireVillage, farNonSettlement),
                pinakes = emptyList(),
                scope = SearchScope.AreaFirst,
                category = frAire,
                overpass =
                    listOf(
                        OfflinePlace(
                            "Aire du Lac",
                            OsmId(OsmType.Node, 1),
                            "tourism",
                            "caravan_site",
                            null,
                            GeoPoint(45.90, 6.13),
                        ),
                        OfflinePlace(
                            "Camping Plage",
                            OsmId(OsmType.Node, 2),
                            "tourism",
                            "camp_site",
                            null,
                            GeoPoint(45.901, 6.131),
                        ),
                    ),
            )
        assertEquals(
            setOf("Aire du Lac", "Camping Plage", "Aire"),
            ranked.results.map { it.place.title }.toSet(),
            "$osmKey=$osmValue, type $type",
        )
        assertTrue(ranked.results.none { it.place.osm == OsmId(OsmType.Node, 9_002) })
    }

    @Test
    fun unnamedCategoryResultsAndFamousAddressesRankCorrectly() {
        val tokyo =
            SearchArea(
                GeoPoint(35.6762, 139.6503),
                zoom = 14.0,
                halfDiagonalMeters = 6_000.0,
                view = GeoBox(139.635, 35.650, 139.760, 35.690),
            )
        val atm = searchCategoryOf("ATM")!!
        val rows =
            SearchRanking.rank(
                query = "ATM",
                area = tokyo,
                photon = listOf(photonPlace(50, "Atrium Mall", 35.6763, 139.6504, rank = 0, key = "shop", value = "mall")),
                pinakes = emptyList(),
                category = atm,
                overpass =
                    listOf(
                        OfflinePlace("Seven Bank", OsmId(OsmType.Node, 10), "amenity", "atm", "ATM", GeoPoint(35.6764, 139.6505)),
                        OfflinePlace("ATM", OsmId(OsmType.Node, 11), "amenity", "atm", "ATM", GeoPoint(35.6768, 139.6508)),
                    ),
            )
        assertEquals(listOf("Seven Bank", "ATM", "Atrium Mall"), rows.map { it.place.title })

        val tokyoTower =
            SearchRanking.rank(
                query = "Tokyo Tower",
                area = tokyo,
                photon =
                    listOf(
                        photonPlace(60, "Tokyo Tower", 35.6586, 139.7454, rank = 0, key = "tourism", value = "attraction"),
                        photonPlace(61, "Tower Cafe", 35.6762, 139.6503, rank = 1, key = "amenity", value = "cafe"),
                    ),
                pinakes = emptyList(),
                category = searchCategoryOf("Tokyo Tower", listOf("en", "ja")),
            )
        assertEquals("Tokyo Tower", tokyoTower.first().place.title)
    }

    @Test
    fun farPhotonSettlementWhoseWholeNameMatchesCategoryStaysListed() {
        val berlin =
            SearchArea(
                GeoPoint(52.5200, 13.4050),
                zoom = 15.0,
                halfDiagonalMeters = 1_200.0,
                view = GeoBox(13.385, 52.510, 13.425, 52.530),
            )
        val liegeCategory = assertNotNull(searchCategoryOf("Liege", listOf("de", "en")))
        val liegeCity =
            PhotonPlace(
                osm = OsmId(OsmType.Relation, 1_407_192),
                name = "Liège",
                point = GeoPoint(50.6326, 5.5797),
                osmKey = "place",
                osmValue = "city",
                type = "city",
                street = null,
                houseNumber = null,
                postcode = null,
                city = "Liège",
                state = "Wallonia",
                country = "Belgium",
                rank = 0,
            )
        val farNamedCafe =
            photonPlace(777, "Liege", 48.1351, 11.5820, rank = 1, key = "amenity", value = "cafe")
        val localLounger =
            OfflinePlace(
                name = "Parkliege",
                osm = OsmId(OsmType.Node, 888),
                key = "amenity",
                value = "lounger",
                category = "Lounger",
                point = GeoPoint(52.5205, 13.4055),
            )

        val withoutLocal =
            SearchRanking.rankWithMeta(
                query = "Liege",
                area = berlin,
                photon = listOf(liegeCity, farNamedCafe),
                pinakes = emptyList(),
                scope = SearchScope.AreaFirst,
                category = liegeCategory,
            )
        assertTrue(withoutLocal.results.any { it.place.title == "Liège" })
        assertTrue(withoutLocal.results.none { it.place.title == "Liege" })
        assertTrue(withoutLocal.farLeftOut)

        val withLocal =
            SearchRanking.rankWithMeta(
                query = "Liege",
                area = berlin,
                photon = listOf(liegeCity, farNamedCafe),
                pinakes = emptyList(),
                scope = SearchScope.AreaFirst,
                category = liegeCategory,
                overpass = listOf(localLounger),
            )
        assertEquals(listOf("Parkliege", "Liège"), withLocal.results.map { it.place.title })
        assertTrue(withLocal.farLeftOut)
    }

    @Test
    fun offlineCategoryAndNameMatchesRankKindFirstAndCutOffFarNameMatches() {
        val zurich =
            SearchArea(
                GeoPoint(47.3769, 8.5417),
                zoom = 15.0,
                halfDiagonalMeters = 800.0,
                view = GeoBox(8.530, 47.370, 8.555, 47.385),
            )
        val stationCategory = SearchCategory(listOf(OsmTag("railway", "station")), PlaceKind.Transit)
        val station =
            OfflinePlace(
                name = "Zürich HB",
                osm = OsmId(OsmType.Node, 1001),
                key = "railway",
                value = "station",
                category = "Train station",
                point = GeoPoint(47.3779, 8.5403),
            )
        val nearRestaurant =
            OfflinePlace(
                name = "Restaurant Bahnhof",
                osm = OsmId(OsmType.Node, 1002),
                key = "amenity",
                value = "restaurant",
                category = "Restaurant",
                point = GeoPoint(47.3770, 8.5416),
            )
        val farRestaurant =
            OfflinePlace(
                name = "Restaurant Bahnhof Aarau",
                osm = OsmId(OsmType.Node, 1003),
                key = "amenity",
                value = "restaurant",
                category = "Restaurant",
                point = GeoPoint(47.3920, 8.0510),
            )
        val osmNullStation =
            OfflinePlace(
                name = "Bahnhof Selnau",
                osm = null,
                key = "railway",
                value = "station",
                category = "Train station",
                point = GeoPoint(47.3720, 8.5320),
            )
        val osmNullNearRestaurant =
            OfflinePlace(
                name = "Café Bahnhof",
                osm = null,
                key = "amenity",
                value = "cafe",
                category = "Café",
                point = GeoPoint(47.3772, 8.5419),
            )

        // With both category and name matches: station comes first, nearby restaurant follows, far restaurant is cut off.
        val both =
            SearchRanking.rankWithMeta(
                query = "bahnhof",
                area = zurich,
                photon = emptyList(),
                pinakes = emptyList(),
                offline = listOf(farRestaurant, nearRestaurant, station, osmNullNearRestaurant, osmNullStation),
                scope = SearchScope.AreaFirst,
                category = stationCategory,
            )
        assertTrue(both.farLeftOut)
        assertEquals(
            listOf("Zürich HB", "Bahnhof Selnau", "Restaurant Bahnhof", "Café Bahnhof"),
            both.results.map { it.place.title },
        )

        // With no place of the kind: name matches still show.
        val namesOnly =
            SearchRanking.rankWithMeta(
                query = "bahnhof",
                area = zurich,
                photon = emptyList(),
                pinakes = emptyList(),
                offline = listOf(nearRestaurant, farRestaurant),
                scope = SearchScope.AreaFirst,
                category = stationCategory,
            )
        assertTrue(namesOnly.farLeftOut)
        assertEquals(listOf("Restaurant Bahnhof"), namesOnly.results.map { it.place.title })

        // Everywhere includes the far restaurant too.
        val everywhere =
            SearchRanking.rankWithMeta(
                query = "bahnhof",
                area = zurich,
                photon = emptyList(),
                pinakes = emptyList(),
                offline = listOf(farRestaurant, nearRestaurant, station),
                scope = SearchScope.Everywhere,
                category = stationCategory,
            )
        assertTrue(everywhere.results.any { it.place.title == "Restaurant Bahnhof Aarau" })
    }

    @Test
    fun overpassRowFoundThroughSecondaryPresetTagStillCountsAsCategoryMatch() {
        val london =
            SearchArea(
                GeoPoint(51.5072, -0.1276),
                zoom = 15.0,
                halfDiagonalMeters = 800.0,
                view = GeoBox(-0.140, 51.500, -0.115, 51.515),
            )
        val chemist = assertNotNull(searchCategoryOf("chemist", listOf("en-GB", "en")))
        val secondaryOverpass =
            OfflinePlace(
                name = "Boots",
                osm = OsmId(OsmType.Node, 2001),
                key = "shop",
                value = "chemist",
                category = "Chemist shop",
                point = GeoPoint(51.5080, -0.1280),
            )
        val closerNameOnly =
            OfflinePlace(
                name = "Chemist Bar",
                osm = OsmId(OsmType.Node, 2002),
                key = "amenity",
                value = "bar",
                category = "Bar",
                point = GeoPoint(51.5072, -0.1276),
            )
        val ranked =
            SearchRanking.rank(
                query = "chemist",
                area = london,
                photon = emptyList(),
                pinakes = emptyList(),
                offline = listOf(closerNameOnly),
                scope = SearchScope.AreaFirst,
                category = chemist,
                overpass = listOf(secondaryOverpass),
            )
        assertEquals(listOf("Boots", "Chemist Bar"), ranked.map { it.place.title })
    }

    /**
     * The Zürich query set (fixtures recorded from the live Photon and Pinakes): for every query the
     * first result is the place a person typing it means. Prints the top three of each query.
     */
    @Test
    fun zurichQuerySet() {
        val spec = SearchJson.decodeFromString(QuerySet.serializer(), Fixtures.read("queries.json"))
        val area = SearchArea(GeoPoint(spec.lat, spec.lon), spec.zoom.toDouble(), spec.halfDiagonalM)
        assertEquals(spec.radiusM, area.pinakesRadiusMeters)
        val failures = ArrayList<String>()
        for (case in spec.queries) {
            val rows = SearchRanking.rank(case.query, area, Fixtures.photon(case.fixture), Fixtures.pinakes(case.fixture))
            val top =
                rows.take(3).joinToString(" | ") { r ->
                    val km = r.place.point?.let { formatDistance(distanceMeters(area.centre, it)) }
                    "${r.place.title} (${r.place.category ?: "-"}, $km${if (r.onPubky) ", Pubky" else ""}, ${(r.score * 1000).toInt() / 1000.0})"
                }
            println("query-set ${case.query}: $top")
            val first = rows.firstOrNull()
            val e = case.expect
            val problem =
                when {
                    first == null -> "no result"
                    first.place.title != e.title -> "first is ${first.place.title}"
                    e.category != null && first.place.category != e.category -> "category ${first.place.category}"
                    e.onPubky != null && first.onPubky != e.onPubky -> "onPubky ${first.onPubky}"
                    distanceMeters(first.place.point!!, GeoPoint(e.lat, e.lon)) > e.withinM -> "too far from the expected point"
                    else -> null
                }
            if (problem != null) failures += "${case.query}: $problem"
        }
        assertTrue(spec.queries.size >= 10)
        failures.forEach { println("query-set miss: $it") }
        val hits = spec.queries.size - failures.size
        println("query-set: $hits of ${spec.queries.size} first results right")
        // The plan's target: the first result is the right one for 9 in 10 queries.
        if (hits * 10 < spec.queries.size * 9) fail("only $hits of ${spec.queries.size} right:\n" + failures.joinToString("\n"))
    }

    @Test
    fun mergedOfflinePlaceKeepsStreetNameWhenPinakesCardHasBareHouseNumber() {
        val point = GeoPoint(47.065, 8.408)
        val osm = OsmId(OsmType.Way, 196957343)
        val offline =
            to.pubky.maps.offline.OfflinePlace(
                name = "Gotthardstrasse 22",
                osm = osm,
                key = "building",
                value = "house",
                category = "Building",
                point = point,
                address = "Gotthardstrasse 22, 6415 Arth",
            )
        val bareCard =
            PinakesPlace(
                uri = osm.url,
                name = "22",
                point = point,
                type = "Place",
                osm = osm,
                collections = 1,
                rank = 0,
            )
        val ranked =
            SearchRanking.rank(
                query = "Gotthardstrasse 22",
                area = Fixtures.oldTownArea,
                photon = emptyList(),
                pinakes = listOf(bareCard),
                offline = listOf(offline),
            )
        assertEquals("Gotthardstrasse 22", ranked.single().place.title)

        // A restaurant "22" keeps its numeric name even when Pinakes and Photon/offline carry an address.
        val restaurantOsm = OsmId(OsmType.Node, 9001)
        val restaurantOffline =
            OfflinePlace(
                name = "22",
                osm = restaurantOsm,
                key = "amenity",
                value = "restaurant",
                category = "Restaurant",
                point = point,
                address = "Bahnhofstrasse 5, 8001 Zürich",
            )
        val restaurantCard =
            bareCard.copy(
                uri = restaurantOsm.url,
                name = "22",
                type = "Restaurant",
                osm = restaurantOsm,
            )
        assertEquals(
            "22",
            SearchRanking
                .rank("22", Fixtures.oldTownArea, emptyList(), listOf(restaurantCard), offline = listOf(restaurantOffline))
                .single()
                .place
                .title,
        )
    }

    @Serializable
    private data class QuerySet(
        val lat: Double,
        val lon: Double,
        val zoom: Int,
        @kotlinx.serialization.SerialName("radius_m") val radiusM: Int,
        @kotlinx.serialization.SerialName("half_diagonal_m") val halfDiagonalM: Double,
        val queries: List<QueryCase>,
    )

    @Serializable
    private data class QueryCase(
        val query: String,
        val fixture: String,
        val expect: Expected,
    )

    @kotlinx.serialization.Serializable
    private data class Expected(
        val title: String,
        val category: String? = null,
        @kotlinx.serialization.SerialName("on_pubky") val onPubky: Boolean? = null,
        val lat: Double,
        val lon: Double,
        @kotlinx.serialization.SerialName("within_m") val withinM: Double,
    )

    @Test
    fun chargerFilterAppliesBeforeMaxResultsCapAndPreservesFactsOnPlaceRef() {
        val centre = GeoPoint(52.52, 13.405)
        val view = GeoBox(west = 13.38, south = 52.50, east = 13.43, north = 52.54)
        val area = SearchArea(centre, zoom = 14.0, halfDiagonalMeters = 2_000.0, view = view)
        val charging = assertNotNull(searchCategoryOf("charging"))
        val slowNear =
            (1..18).map { i ->
                OfflinePlace(
                    name = "Slow $i",
                    osm = OsmId(OsmType.Node, 100L + i),
                    key = "amenity",
                    value = "charging_station",
                    category = "Charging station",
                    point = GeoPoint(52.52 + i * 0.0002, 13.405),
                    facts =
                        mapOf(
                            "amenity" to "charging_station",
                            "socket:type2" to "2",
                            "socket:type2:output" to "22 kW",
                        ),
                )
            }
        val fastFarther =
            OfflinePlace(
                name = "Ionity Fast",
                osm = OsmId(OsmType.Node, 999L),
                key = "amenity",
                value = "charging_station",
                category = "Charging station",
                point = GeoPoint(52.526, 13.405),
                facts =
                    mapOf(
                        "amenity" to "charging_station",
                        "operator" to "Ionity",
                        "socket:type2_combo" to "4",
                        "socket:type2_combo:output" to "350 kW",
                        "fee" to "yes",
                    ),
            )
        val filtered =
            SearchRanking.rank(
                query = "charging",
                area = area,
                photon = emptyList(),
                pinakes = emptyList(),
                scope = SearchScope.ThisArea,
                filters = SearchFilters(chargerPlug = "type2_combo", minPowerKw = 150),
                category = charging,
                overpass = slowNear + fastFarther,
            )
        assertEquals(listOf("Ionity Fast"), filtered.map { it.place.title })
        assertEquals(
            listOf("4× CCS 350 kW"),
            filtered
                .single()
                .osmDetails
                ?.sockets
                ?.map { it.displayText() },
        )
        assertEquals("350 kW", filtered.single().place.facts["socket:type2_combo:output"])
    }

    @Test
    fun stopRowsUseKeptDetailsBesideKeptHoursAndDropStopPositionsBesidePlatformsOrStops() {
        val tramStopOsm = OsmId(OsmType.Node, 9140785825)
        val busOnlyOsm = OsmId(OsmType.Node, 6841654483)
        val platformOsm = OsmId(OsmType.Way, 7001)
        val stopPosOsm = OsmId(OsmType.Node, 7002)
        val entranceOsm = OsmId(OsmType.Node, 7003)

        val damPhoton =
            listOf(
                photonPlace(tramStopOsm.id, "Dam", 52.37357, 4.89151, rank = 0, key = "highway", value = "bus_stop"),
                photonPlace(platformOsm.id, "Dam", 52.37358, 4.89152, rank = 1, key = "public_transport", value = "platform")
                    .copy(osm = platformOsm),
                photonPlace(stopPosOsm.id, "Dam", 52.37359, 4.89153, rank = 2, key = "public_transport", value = "stop_position"),
                photonPlace(busOnlyOsm.id, "Dam", 52.37354, 4.89360, rank = 3, key = "highway", value = "bus_stop"),
                photonPlace(entranceOsm.id, "Dam", 52.37360, 4.89154, rank = 4, key = "entrance", value = "yes"),
            )
        val area = SearchArea(GeoPoint(52.3735, 4.8915), zoom = 16.0, halfDiagonalMeters = 500.0)
        val rows =
            SearchRanking.rank(
                query = "Dam",
                area = area,
                photon = damPhoton,
                pinakes = emptyList(),
                keptFacts =
                    mapOf(
                        tramStopOsm to mapOf("tram" to "yes", "bus" to "yes"),
                        busOnlyOsm to mapOf("bus" to "yes"),
                    ),
                keptHours = mapOf(tramStopOsm to "Mo-Su 05:00-24:00"),
            )
        // Kept details upgrade the combined bus-stop row and offline rows; Platform + Stop position drop against it; Entrance stays.
        assertEquals(setOf(tramStopOsm, busOnlyOsm, entranceOsm), rows.map { it.place.osm }.toSet())
        val combinedRow = rows.first { it.place.osm == tramStopOsm }
        assertEquals("Tram and bus stop", combinedRow.place.category)
        assertEquals("Mo-Su 05:00-24:00", combinedRow.openingHours)
        assertEquals("Bus stop", rows.first { it.place.osm == busOnlyOsm }.place.category)

        // When only a generic Platform and a Stop position exist within 150 m, Stop position is dropped too.
        val platformOnly =
            listOf(
                photonPlace(platformOsm.id, "Letzi", 47.38, 8.50, rank = 0, key = "public_transport", value = "platform")
                    .copy(osm = platformOsm),
                photonPlace(stopPosOsm.id, "Letzi", 47.3801, 8.5001, rank = 1, key = "public_transport", value = "stop_position"),
            )
        val deduped =
            SearchRanking.rank(
                "Letzi",
                SearchArea(GeoPoint(47.38, 8.50), 16.0, halfDiagonalMeters = 500.0),
                platformOnly,
                emptyList(),
            )
        assertEquals(listOf(platformOsm), deduped.map { it.place.osm })

        // Offline search rows carrying vehicle tags in facts also show the specific stop kind.
        val offlineRows =
            SearchRanking.rank(
                query = "Dam",
                area = area,
                photon = emptyList(),
                pinakes = emptyList(),
                offline =
                    listOf(
                        OfflinePlace(
                            name = "Dam",
                            osm = tramStopOsm,
                            key = "highway",
                            value = "bus_stop",
                            category = "Bus stop",
                            point = GeoPoint(52.37357, 4.89151),
                            facts = mapOf("tram" to "yes"),
                        ),
                    ),
            )
        assertEquals("Tram stop", offlineRows.single().place.category)
    }

    @Test
    fun aStopTaggedWithASemicolonListIsOneStopWithItsSameNamePlatformsAndStops() {
        // OSM maps a stop that is also a crossing as `highway=bus_stop;crossing`; it is still the stop.
        val listStop = OsmId(OsmType.Node, 8101)
        val plainStop = OsmId(OsmType.Node, 8102)
        val platform = OsmId(OsmType.Node, 8103)
        val farStop = OsmId(OsmType.Node, 8104)
        val tokyo =
            listOf(
                photonPlace(listStop.id, "渋谷駅前", 35.65900, 139.70060, rank = 0, key = "highway", value = "bus_stop;crossing"),
                photonPlace(plainStop.id, "渋谷駅前", 35.65910, 139.70070, rank = 1, key = "highway", value = "bus_stop"),
                photonPlace(platform.id, "渋谷駅前", 35.65905, 139.70050, rank = 2, key = "public_transport", value = "platform"),
                // 400 m away: another stop of that name and tag, kept by distance alone.
                photonPlace(farStop.id, "渋谷駅前", 35.66260, 139.70060, rank = 3, key = "highway", value = "bus_stop;crossing"),
            )
        val rows =
            SearchRanking.rank(
                "渋谷駅前",
                SearchArea(GeoPoint(35.6590, 139.7006), 16.0, halfDiagonalMeters = 800.0),
                tokyo,
                emptyList(),
            )
        assertEquals(listOf(listStop, farStop), rows.map { it.place.osm })
        assertTrue(rows.all { it.prominence == Prominence.Minor })
    }

    @Test
    fun aStopWhoseSemicolonListStartsWithANonStopIsLabelledAsAStopAndFoldedWithin150Metres() {
        val crossingFirstStop = OsmId(OsmType.Node, 8111)
        val plainStop = OsmId(OsmType.Node, 8112)
        val platform = OsmId(OsmType.Node, 8113)
        val farTrafficStop = OsmId(OsmType.Node, 8114)
        val area = SearchArea(GeoPoint(35.6590, 139.7006), 16.0, halfDiagonalMeters = 800.0)
        val tokyo =
            listOf(
                photonPlace(crossingFirstStop.id, "渋谷駅前", 35.65900, 139.70060, rank = 0, key = "highway", value = "crossing;bus_stop"),
                photonPlace(plainStop.id, "渋谷駅前", 35.65910, 139.70070, rank = 1, key = "highway", value = "bus_stop"),
                photonPlace(platform.id, "渋谷駅前", 35.65905, 139.70050, rank = 2, key = "public_transport", value = "platform"),
                // 400 m away: another stop of that name and tag, kept by distance alone.
                photonPlace(
                    farTrafficStop.id,
                    "渋谷駅前",
                    35.66260,
                    139.70060,
                    rank = 3,
                    key = "highway",
                    value = "traffic_signals;bus_stop",
                ),
            )
        val rows = SearchRanking.rank("渋谷駅前", area, tokyo, emptyList())
        assertEquals(listOf(crossingFirstStop, farTrafficStop), rows.map { it.place.osm })
        assertTrue(rows.all { it.place.category == "Bus stop" && it.prominence == Prominence.Minor })

        val plainFirst =
            listOf(
                photonPlace(plainStop.id, "渋谷駅前", 35.65910, 139.70070, rank = 0, key = "highway", value = "bus_stop"),
                photonPlace(crossingFirstStop.id, "渋谷駅前", 35.65900, 139.70060, rank = 1, key = "highway", value = "crossing;bus_stop"),
            )
        val foldedIntoPlain = SearchRanking.rank("渋谷駅前", area, plainFirst, emptyList())
        assertEquals(listOf(plainStop), foldedIntoPlain.map { it.place.osm })

        val tramStop = OsmId(OsmType.Node, 8115)
        val offlineTramStop =
            SearchRanking.rank(
                query = "Dam",
                area = area,
                photon = emptyList(),
                pinakes = emptyList(),
                offline =
                    listOf(
                        OfflinePlace(
                            name = "Dam",
                            osm = tramStop,
                            key = "highway",
                            value = "crossing;bus_stop",
                            category = categoryOf("highway", "crossing;bus_stop", null),
                            point = GeoPoint(35.65900, 139.70060),
                            facts = mapOf("tram" to "yes"),
                        ),
                    ),
            )
        assertEquals("Tram stop", offlineTramStop.single().place.category)

        val photonTramStop =
            SearchRanking.rank(
                query = "Dam",
                area = area,
                photon =
                    listOf(
                        photonPlace(
                            tramStop.id,
                            "Dam",
                            35.65900,
                            139.70060,
                            rank = 0,
                            key = "highway",
                            value = "crossing;bus_stop",
                        ),
                    ),
                pinakes = emptyList(),
                keptFacts = mapOf(tramStop to mapOf("tram" to "yes")),
            )
        assertEquals("Tram stop", photonTramStop.single().place.category)
    }

    @Test
    fun overnightVehicleLengthAndPinakesTagRulesAndMergedPhotonAddressWorkEndToEnd() {
        val bern =
            SearchArea(
                GeoPoint(46.948, 7.447),
                zoom = 13.0,
                halfDiagonalMeters = 3_000.0,
                view = GeoBox(7.40, 46.92, 7.50, 46.97),
            )
        // 1. Photon car park matched by Overpass facts preserves Photon's street address.
        val photonParkingOsm = OsmId(OsmType.Way, 701)
        val photonParking =
            PhotonPlace(
                osm = photonParkingOsm,
                name = "P+R Neufeld",
                point = GeoPoint(46.960, 7.435),
                osmKey = "amenity",
                osmValue = "parking",
                type = "house",
                street = "Neubrückstrasse",
                houseNumber = "190",
                postcode = "3012",
                city = "Bern",
                state = null,
                country = "Switzerland",
                rank = 0,
            )
        val overpassParking =
            OfflinePlace(
                name = "P+R Neufeld",
                osm = photonParkingOsm,
                key = "amenity",
                value = "parking",
                category = "Parking",
                point = GeoPoint(46.960, 7.435),
                facts = mapOf("amenity" to "parking", "motorhome" to "yes", "fee" to "no"),
            )
        // 2. Pinakes cards found by text/type respect tagFacts even without an Overpass hit on that element.
        val pinakesUnadmittedParking =
            PinakesPlace(
                uri = "https://pubky.example/p/parking-plain",
                name = "Parkhaus Bahnhof",
                point = GeoPoint(46.949, 7.439),
                type = "ParkingFacility",
                osm = OsmId(OsmType.Way, 702),
                collections = 2,
                rank = 0,
                typePath = listOf("Thing", "Place", "CivicStructure", "ParkingFacility"),
            )
        val pinakesRefusedCamp =
            PinakesPlace(
                uri = "https://pubky.example/p/camp-refused",
                name = "Tents Only Meadow",
                point = GeoPoint(46.951, 7.450),
                type = "Campground",
                osm = OsmId(OsmType.Way, 703),
                collections = 1,
                rank = 1,
                typePath = listOf("Thing", "Place", "LodgingBusiness", "Campground"),
            )
        val pinakesRvPark =
            PinakesPlace(
                uri = "https://pubky.example/p/rv-good",
                name = "Wohnmobilstellplatz Aare",
                point = GeoPoint(46.946, 7.449),
                type = "RVPark",
                osm = OsmId(OsmType.Way, 704),
                collections = 3,
                rank = 2,
                typePath = listOf("Thing", "Place", "LodgingBusiness", "RVPark"),
            )
        // 3. Site shorter than 7.5 m vehicle is hidden; equal / unknown sites remain.
        val shortSite =
            OfflinePlace(
                name = "Tiny Camper Spot",
                osm = OsmId(OsmType.Node, 705),
                key = "tourism",
                value = "caravan_site",
                category = "Caravan site",
                point = GeoPoint(46.947, 7.448),
                facts = mapOf("tourism" to "caravan_site", "maxlength" to "6.0m"),
            )
        val fitSite =
            OfflinePlace(
                name = "Long Camper Site",
                osm = OsmId(OsmType.Node, 706),
                key = "tourism",
                value = "caravan_site",
                category = "Caravan site",
                point = GeoPoint(46.948, 7.446),
                facts = mapOf("tourism" to "caravan_site", "maxlength" to "7.5"),
            )
        val meta =
            SearchRanking.rankWithMeta(
                query = "overnight",
                area = bern,
                photon = listOf(photonParking),
                pinakes = listOf(pinakesUnadmittedParking, pinakesRefusedCamp, pinakesRvPark),
                category = OVERNIGHT_CATEGORY,
                overpass = listOf(overpassParking, shortSite, fitSite),
                keptFacts = mapOf(OsmId(OsmType.Way, 703) to mapOf("tourism" to "camp_site", "caravans" to "no")),
                vehicleLengthMeters = 7.5,
            )
        val titles = meta.results.map { it.place.title }.toSet()
        assertEquals(setOf("P+R Neufeld", "Wohnmobilstellplatz Aare", "Long Camper Site"), titles)
        assertEquals(1, meta.hiddenTooShortCount)
        assertEquals(setOf(OsmId(OsmType.Node, 705)), meta.hiddenTooShortOsmIds)
        val parkedRow = meta.results.first { it.place.osm == photonParkingOsm }
        assertTrue(parkedRow.place.address?.contains("Neubrückstrasse") == true, parkedRow.place.address)
        assertEquals(PlaceKind.Parking, parkedRow.kind)
        assertEquals(PlaceKind.CaravanSite, meta.results.first { it.place.osm == OsmId(OsmType.Node, 706) }.kind)

        // Active #tag chip filter also keeps overnight tag rules and vehicle length hiding.
        val taggedMeta =
            SearchRanking.rankWithMeta(
                query = "overnight",
                area = bern,
                photon = listOf(photonParking),
                pinakes = listOf(pinakesUnadmittedParking, pinakesRefusedCamp, pinakesRvPark),
                filters = SearchFilters(tags = listOf("quiet")),
                category = OVERNIGHT_CATEGORY,
                overpass = listOf(overpassParking, shortSite, fitSite),
                keptFacts = mapOf(OsmId(OsmType.Way, 703) to mapOf("tourism" to "camp_site", "caravans" to "no")),
                vehicleLengthMeters = 7.5,
            )
        assertEquals(
            setOf("P+R Neufeld", "Wohnmobilstellplatz Aare", "Long Camper Site"),
            taggedMeta.results.map { it.place.title }.toSet(),
        )
        assertEquals(1, taggedMeta.hiddenTooShortCount)

        // Fresher Overpass facts win over stale offline pack facts when merging for Photon admission.
        val staleCampOsm = OsmId(OsmType.Way, 707)
        val mergedWins =
            SearchRanking.rankWithMeta(
                query = "overnight",
                area = bern,
                photon =
                    listOf(
                        photonPlace(707, "Overpass Updated Camp", 46.9485, 7.4465, rank = 0, key = "tourism", value = "camp_site")
                            .copy(osm = staleCampOsm),
                    ),
                pinakes = emptyList(),
                offline =
                    listOf(
                        OfflinePlace(
                            "Overpass Updated Camp",
                            staleCampOsm,
                            "tourism",
                            "camp_site",
                            "Campsite",
                            GeoPoint(46.9485, 7.4465),
                            facts = mapOf("tourism" to "camp_site", "caravans" to "no"),
                        ),
                    ),
                category = OVERNIGHT_CATEGORY,
                overpass =
                    listOf(
                        OfflinePlace(
                            "Overpass Updated Camp",
                            staleCampOsm,
                            "tourism",
                            "camp_site",
                            "Campsite",
                            GeoPoint(46.9485, 7.4465),
                            facts = mapOf("tourism" to "camp_site", "caravans" to "yes"),
                        ),
                    ),
            )
        assertEquals(listOf("Overpass Updated Camp"), mergedWins.results.map { it.place.title })

        // Fresh Overpass refusal wins over stale offline admission.
        val staleAdmittedCampOsm = OsmId(OsmType.Way, 708)
        val overpassRefusalWins =
            SearchRanking.rankWithMeta(
                query = "overnight",
                area = bern,
                photon =
                    listOf(
                        photonPlace(708, "Overpass Refused Camp", 46.9486, 7.4466, rank = 0, key = "tourism", value = "camp_site")
                            .copy(osm = staleAdmittedCampOsm),
                    ),
                pinakes = emptyList(),
                offline =
                    listOf(
                        OfflinePlace(
                            "Overpass Refused Camp",
                            staleAdmittedCampOsm,
                            "tourism",
                            "camp_site",
                            "Campsite",
                            GeoPoint(46.9486, 7.4466),
                            facts = mapOf("tourism" to "camp_site", "caravans" to "yes"),
                        ),
                    ),
                category = OVERNIGHT_CATEGORY,
                overpass =
                    listOf(
                        OfflinePlace(
                            "Overpass Refused Camp",
                            staleAdmittedCampOsm,
                            "tourism",
                            "camp_site",
                            "Campsite",
                            GeoPoint(46.9486, 7.4466),
                            facts = mapOf("tourism" to "camp_site", "caravans" to "no"),
                        ),
                    ),
            )
        assertEquals(emptyList(), overpassRefusalWins.results)

        // Car park carrying tourism=information and no motorhome tag must still be refused by Overnight.
        val infoCarParkOsm = OsmId(OsmType.Way, 709)
        val infoCarPark =
            PinakesPlace(
                uri = "https://pubky.example/p/parking-info",
                name = "Wanderparkplatz mit Infotafel",
                point = GeoPoint(46.9487, 7.4467),
                type = "ParkingFacility",
                osm = infoCarParkOsm,
                collections = 1,
                rank = 0,
                typePath = listOf("Thing", "Place", "CivicStructure", "ParkingFacility"),
            )
        val infoParkingRanked =
            SearchRanking.rankWithMeta(
                query = "overnight",
                area = bern,
                photon = emptyList(),
                pinakes = listOf(infoCarPark),
                category = OVERNIGHT_CATEGORY,
                keptFacts = mapOf(infoCarParkOsm to mapOf("tourism" to "information", "amenity" to "parking")),
            )
        assertEquals(emptyList(), infoParkingRanked.results)

        // #tag filter + length filter + active charger filter keeps finishLinearRanking filtering.
        val ccsSite =
            OfflinePlace(
                name = "CCS Caravan Spot",
                osm = OsmId(OsmType.Node, 710),
                key = "tourism",
                value = "caravan_site",
                category = "Caravan site",
                point = GeoPoint(46.9488, 7.4468),
                facts = mapOf("tourism" to "caravan_site", "maxlength" to "10.0", "socket:type2_combo" to "2"),
            )
        val noPlugSite =
            OfflinePlace(
                name = "Plain Caravan Spot",
                osm = OsmId(OsmType.Node, 711),
                key = "tourism",
                value = "caravan_site",
                category = "Caravan site",
                point = GeoPoint(46.9489, 7.4469),
                facts = mapOf("tourism" to "caravan_site", "amenity" to "charging_station", "maxlength" to "10.0"),
            )
        val taggedChargerAndLength =
            SearchRanking.rankWithMeta(
                query = "overnight",
                area = bern,
                photon = emptyList(),
                pinakes = emptyList(),
                offline = listOf(shortSite, ccsSite, noPlugSite),
                filters = SearchFilters(tags = listOf("quiet"), chargerPlug = "type2_combo"),
                category = OVERNIGHT_CATEGORY,
                vehicleLengthMeters = 7.5,
            )
        assertEquals(listOf("CCS Caravan Spot"), taggedChargerAndLength.results.map { it.place.title })
        assertEquals(1, taggedChargerAndLength.unknownChargerCount)
        assertEquals(1, taggedChargerAndLength.hiddenTooShortCount)
        assertTrue(shortSite.osm in taggedChargerAndLength.hiddenTooShortOsmIds)
    }

    @Test
    fun overnightTagFilterVehicleSizeHidesLowSitesAndCarParksButKeepsNamedRoadsAndFuelStations() {
        val tokyo = GeoPoint(35.681, 139.767)
        val tokyoArea =
            SearchArea(
                tokyo,
                zoom = 13.0,
                halfDiagonalMeters = 3_000.0,
                view = GeoBox(139.74, 35.66, 139.80, 139.79),
            )
        val lowSiteOsm = OsmId(OsmType.Node, 8101)
        val lowCarParkOsm = OsmId(OsmType.Way, 8102)
        val namedRoadOsm = OsmId(OsmType.Way, 8103)
        val namedFuelOsm = OsmId(OsmType.Node, 8104)
        val fitSiteOsm = OsmId(OsmType.Node, 8105)

        val lowSite =
            OfflinePlace(
                name = "狭いキャンピング",
                osm = lowSiteOsm,
                key = "tourism",
                value = "caravan_site",
                category = "Caravan site",
                point = GeoPoint(35.682, 139.767),
                facts = mapOf("tourism" to "caravan_site", "maxheight" to "2.5"),
            )
        val lowCarPark =
            OfflinePlace(
                name = "低い駐車場",
                osm = lowCarParkOsm,
                key = "amenity",
                value = "parking",
                category = "Parking",
                point = GeoPoint(35.683, 139.767),
                facts = mapOf("amenity" to "parking", "motorhome" to "yes", "maxheight" to "2.1"),
            )
        val namedRoadPhoton =
            photonPlace(
                id = 8103,
                name = "キャンプ通り",
                lat = 35.684,
                lon = 139.767,
                rank = 0,
                key = "highway",
                value = "secondary",
            ).copy(osm = namedRoadOsm)
        val namedFuel =
            OfflinePlace(
                name = "キャンプ給油所",
                osm = namedFuelOsm,
                key = "amenity",
                value = "fuel",
                category = "Petrol station",
                point = GeoPoint(35.685, 139.767),
                facts = mapOf("amenity" to "fuel", "motorhome" to "designated", "maxheight" to "2.5"),
            )
        val fitSite =
            OfflinePlace(
                name = "広いオートキャンプ場",
                osm = fitSiteOsm,
                key = "tourism",
                value = "caravan_site",
                category = "Caravan site",
                point = GeoPoint(35.686, 139.767),
                facts = mapOf("tourism" to "caravan_site", "maxheight" to "3.5"),
            )
        val keptFacts =
            mapOf(
                namedRoadOsm to mapOf("motorhome" to "yes", "maxheight" to "2.0"),
            )

        val byTagChip =
            SearchRanking.rankWithMeta(
                query = "overnight",
                area = tokyoArea,
                photon = listOf(namedRoadPhoton),
                pinakes = emptyList(),
                offline = listOf(lowSite, lowCarPark, namedFuel, fitSite),
                keptFacts = keptFacts,
                filters = SearchFilters(tags = listOf("quiet")),
                category = OVERNIGHT_CATEGORY,
                vehicleHeightMeters = 3.2,
            )
        assertEquals(
            setOf("キャンプ通り", "キャンプ給油所", "広いオートキャンプ場"),
            byTagChip.results.map { it.place.title }.toSet(),
        )
        assertEquals(2, byTagChip.hiddenTooShortCount)
        assertEquals(setOf(lowSiteOsm, lowCarParkOsm), byTagChip.hiddenTooShortOsmIds)

        val byTagQuery =
            SearchRanking.rankWithMeta(
                query = "#quiet overnight",
                area = tokyoArea,
                photon = listOf(namedRoadPhoton),
                pinakes = emptyList(),
                offline = listOf(lowSite, lowCarPark, namedFuel, fitSite),
                keptFacts = keptFacts,
                category = OVERNIGHT_CATEGORY,
                vehicleHeightMeters = 3.2,
            )
        assertEquals(
            setOf("キャンプ通り", "キャンプ給油所", "広いオートキャンプ場"),
            byTagQuery.results.map { it.place.title }.toSet(),
        )
        assertEquals(2, byTagQuery.hiddenTooShortCount)
        assertEquals(setOf(lowSiteOsm, lowCarParkOsm), byTagQuery.hiddenTooShortOsmIds)

        val withoutHeight =
            SearchRanking.rankWithMeta(
                query = "#quiet overnight",
                area = tokyoArea,
                photon = listOf(namedRoadPhoton),
                pinakes = emptyList(),
                offline = listOf(lowSite, lowCarPark, namedFuel, fitSite),
                keptFacts = keptFacts,
                category = OVERNIGHT_CATEGORY,
                vehicleHeightMeters = null,
            )
        assertEquals(
            setOf("狭いキャンピング", "低い駐車場", "キャンプ通り", "キャンプ給油所", "広いオートキャンプ場"),
            withoutHeight.results.map { it.place.title }.toSet(),
        )
        assertEquals(0, withoutHeight.hiddenTooShortCount)
        assertEquals(emptySet(), withoutHeight.hiddenTooShortOsmIds)

        // Tag-filter searches read Pinakes cards with kept facts in the app.
        val pinakesCards =
            listOf(
                PinakesPlace(
                    uri = "https://pubky.example/p/low-camp",
                    name = "狭いキャンプ場",
                    point = GeoPoint(35.682, 139.767),
                    type = "Campground",
                    osm = lowSiteOsm,
                    collections = 1,
                    rank = 0,
                    typePath = listOf("Thing", "Place", "Campground"),
                ),
                PinakesPlace(
                    uri = "https://pubky.example/p/low-park",
                    name = "低い駐車場",
                    point = GeoPoint(35.683, 139.767),
                    type = "ParkingFacility",
                    osm = lowCarParkOsm,
                    collections = 1,
                    rank = 1,
                    typePath = listOf("Thing", "Place", "CivicStructure", "ParkingFacility"),
                ),
                PinakesPlace(
                    uri = "https://pubky.example/p/road",
                    name = "キャンプ通り",
                    point = GeoPoint(35.684, 139.767),
                    type = "LocalBusiness",
                    osm = namedRoadOsm,
                    collections = 1,
                    rank = 2,
                    typePath = listOf("Thing", "Place", "LocalBusiness"),
                ),
                PinakesPlace(
                    uri = "https://pubky.example/p/fuel",
                    name = "キャンプ給油所",
                    point = GeoPoint(35.685, 139.767),
                    type = "GasStation",
                    osm = namedFuelOsm,
                    collections = 1,
                    rank = 3,
                    typePath = listOf("Thing", "Place", "LocalBusiness", "GasStation"),
                ),
                PinakesPlace(
                    uri = "https://pubky.example/p/fit-rv",
                    name = "広いオートキャンプ場",
                    point = GeoPoint(35.686, 139.767),
                    type = "RVPark",
                    osm = fitSiteOsm,
                    collections = 1,
                    rank = 4,
                    typePath = listOf("Thing", "Place", "RVPark"),
                ),
            )
        val pinakesKeptFacts =
            mapOf(
                lowSiteOsm to mapOf("tourism" to "camp_site", "maxheight" to "2.5"),
                lowCarParkOsm to mapOf("amenity" to "parking", "motorhome" to "yes", "maxheight" to "2.1"),
                namedRoadOsm to mapOf("motorhome" to "yes", "maxheight" to "2.0"),
                namedFuelOsm to mapOf("amenity" to "fuel", "motorhome" to "designated", "maxheight" to "2.5"),
                fitSiteOsm to mapOf("tourism" to "caravan_site", "maxheight" to "3.5"),
            )
        val pinakesByTagChip =
            SearchRanking.rankWithMeta(
                query = "overnight",
                area = tokyoArea,
                photon = emptyList(),
                pinakes = pinakesCards,
                offline = emptyList(),
                keptFacts = pinakesKeptFacts,
                filters = SearchFilters(tags = listOf("quiet")),
                category = OVERNIGHT_CATEGORY,
                vehicleHeightMeters = 3.2,
            )
        assertEquals(
            setOf("キャンプ通り", "キャンプ給油所", "広いオートキャンプ場"),
            pinakesByTagChip.results.map { it.place.title }.toSet(),
        )
        assertEquals(2, pinakesByTagChip.hiddenTooShortCount)
        assertEquals(setOf(lowSiteOsm, lowCarParkOsm), pinakesByTagChip.hiddenTooShortOsmIds)

        val pinakesByTagQuery =
            SearchRanking.rankWithMeta(
                query = "#quiet overnight",
                area = tokyoArea,
                photon = emptyList(),
                pinakes = pinakesCards,
                offline = emptyList(),
                keptFacts = pinakesKeptFacts,
                category = OVERNIGHT_CATEGORY,
                vehicleHeightMeters = 3.2,
            )
        assertEquals(
            setOf("キャンプ通り", "キャンプ給油所", "広いオートキャンプ場"),
            pinakesByTagQuery.results.map { it.place.title }.toSet(),
        )
        assertEquals(2, pinakesByTagQuery.hiddenTooShortCount)
        assertEquals(setOf(lowSiteOsm, lowCarParkOsm), pinakesByTagQuery.hiddenTooShortOsmIds)
    }

    @Test
    fun pinakesAdmissionSplitsSemicolonTagsAndFactLists() {
        val berlinCentre = GeoPoint(52.5200, 13.4050)
        val berlinView = GeoBox(13.390, 52.510, 13.420, 52.530)
        val berlinArea = SearchArea(berlinCentre, zoom = 14.0, halfDiagonalMeters = 1_500.0, view = berlinView)

        val refusedMixOsm = OsmId(OsmType.Way, 9801)
        val admittedMixOsm = OsmId(OsmType.Way, 9802)
        val refusedParkingOsm = OsmId(OsmType.Way, 9803)
        val admittedParkingOsm = OsmId(OsmType.Way, 9804)
        val overnightPinakes =
            SearchRanking.rankWithMeta(
                query = "overnight",
                area = berlinArea,
                photon = emptyList(),
                pinakes =
                    listOf(
                        PinakesPlace(
                            uri = "https://pubky.example/p/rv-camp-refused",
                            name = "Wohnmobil & Tents Only",
                            point = GeoPoint(52.521, 13.406),
                            type = "RVPark",
                            osm = refusedMixOsm,
                            collections = 2,
                            rank = 0,
                            typePath = listOf("Thing", "Place", "LodgingBusiness", "RVPark"),
                        ),
                        PinakesPlace(
                            uri = "https://pubky.example/p/rv-camp-ok",
                            name = "Spree RV & Camp",
                            point = GeoPoint(52.522, 13.407),
                            type = "RVPark",
                            osm = admittedMixOsm,
                            collections = 2,
                            rank = 1,
                            typePath = listOf("Thing", "Place", "LodgingBusiness", "RVPark"),
                        ),
                        PinakesPlace(
                            uri = "https://pubky.example/p/park-dump-no-mh",
                            name = "Day Park & Dump",
                            point = GeoPoint(52.523, 13.408),
                            type = "ParkingFacility",
                            osm = refusedParkingOsm,
                            collections = 1,
                            rank = 2,
                            typePath = listOf("Thing", "Place", "CivicStructure", "ParkingFacility"),
                        ),
                        PinakesPlace(
                            uri = "https://pubky.example/p/park-dump-ok",
                            name = "Nairobi Camper Park & Dump",
                            point = GeoPoint(52.524, 13.409),
                            type = "ParkingFacility",
                            osm = admittedParkingOsm,
                            collections = 1,
                            rank = 3,
                            typePath = listOf("Thing", "Place", "CivicStructure", "ParkingFacility"),
                        ),
                    ),
                category = OVERNIGHT_CATEGORY,
                keptFacts =
                    mapOf(
                        refusedMixOsm to mapOf("tourism" to "caravan_site;camp_site", "caravans" to "no"),
                        admittedMixOsm to mapOf("tourism" to "caravan_site;camp_site", "fee" to "no"),
                        refusedParkingOsm to mapOf("amenity" to "parking;sanitary_dump_station"),
                        admittedParkingOsm to
                            mapOf("amenity" to "parking;sanitary_dump_station", "motorhome" to "yes;designated"),
                    ),
            )
        assertEquals(
            setOf("Spree RV & Camp", "Nairobi Camper Park & Dump"),
            overnightPinakes.results.map { it.place.title }.toSet(),
        )

        val lpgMixOsm = OsmId(OsmType.Node, 9805)
        val nonLpgMixOsm = OsmId(OsmType.Node, 9806)
        val mixedLpgOsm = OsmId(OsmType.Node, 9807)
        val blankLpgOsm = OsmId(OsmType.Node, 9808)
        val lpgCategory = assertNotNull(searchCategoryOf("LPG"))
        val lpgRanked =
            SearchRanking.rankWithMeta(
                query = "LPG",
                area = berlinArea,
                photon =
                    listOf(
                        photonPlace(9806, "Tokyo Autowaschanlage", 52.521, 13.406, 0, key = "amenity", value = "fuel;car_wash"),
                        // A `no` in the list wins over its `yes`; a value of only `;` stays out as before.
                        photonPlace(9807, "Nairobi Gas & Go", 52.523, 13.408, 1, key = "amenity", value = "fuel"),
                        photonPlace(9808, "Dubai Fuel Corner", 52.524, 13.409, 2, key = "amenity", value = "fuel"),
                    ),
                pinakes =
                    listOf(
                        PinakesPlace(
                            uri = "https://pubky.example/p/lpg-mix",
                            name = "ENEOS LPG & Wash",
                            point = GeoPoint(52.522, 13.407),
                            type = "LocalBusiness",
                            osm = lpgMixOsm,
                            collections = 1,
                            rank = 0,
                            typePath = listOf("Thing", "Place", "LocalBusiness"),
                        ),
                    ),
                category = lpgCategory,
                keptFacts =
                    mapOf(
                        lpgMixOsm to mapOf("amenity" to "fuel;car_wash", "fuel:lpg" to "yes;only"),
                        nonLpgMixOsm to mapOf("amenity" to "fuel;car_wash"),
                        mixedLpgOsm to mapOf("amenity" to "fuel", "fuel:lpg" to "yes;no"),
                        blankLpgOsm to mapOf("amenity" to "fuel", "fuel:lpg" to " ; "),
                    ),
            )
        assertEquals(listOf("ENEOS LPG & Wash"), lpgRanked.results.map { it.place.title })
    }

    @Test
    fun pinakesAdmissionNormalizesCategoryAndFactKeys() {
        val berlinCentre = GeoPoint(52.5200, 13.4050)
        val berlinView = GeoBox(13.390, 52.510, 13.420, 52.530)
        val berlinArea = SearchArea(berlinCentre, zoom = 14.0, halfDiagonalMeters = 1_500.0, view = berlinView)

        val unnormalizedCategory =
            SearchCategory(
                tags = listOf(OsmTag("tourism", "camp_site")),
                kind = PlaceKind.Hotel,
                tagFacts =
                    mapOf(
                        OsmTag("amenity", "parking") to TagFacts(refused = mapOf("fee" to setOf("yes"))),
                        OsmTag(" Amenity ", "Parking") to TagFacts(required = mapOf("motorhome" to setOf("yes"))),
                    ),
            )
        val localNoMotorhome = OsmId(OsmType.Way, 9831)
        val schemaNoMotorhome = OsmId(OsmType.Way, 9832)
        val admittedMix = OsmId(OsmType.Way, 9833)
        val refusedPaidMix = OsmId(OsmType.Way, 9835)
        val unrelatedTourism = OsmId(OsmType.Way, 9834)
        val ranked =
            SearchRanking.rankWithMeta(
                query = "overnight",
                area = berlinArea,
                photon = emptyList(),
                pinakes =
                    listOf(
                        PinakesPlace(
                            uri = "https://pubky.example/p/local-no-mh",
                            name = "Local Day Park",
                            point = GeoPoint(52.521, 13.406),
                            type = "LocalBusiness",
                            osm = localNoMotorhome,
                            collections = 1,
                            rank = 0,
                            typePath = listOf("Thing", "Place", "LocalBusiness"),
                        ),
                        PinakesPlace(
                            uri = "https://pubky.example/p/schema-no-mh",
                            name = "Schema Day Park",
                            point = GeoPoint(52.522, 13.407),
                            type = "ParkingFacility",
                            osm = schemaNoMotorhome,
                            collections = 1,
                            rank = 1,
                            typePath = listOf("Thing", "Place", "CivicStructure", "ParkingFacility"),
                        ),
                        PinakesPlace(
                            uri = "https://pubky.example/p/admitted-mix",
                            name = "Sydney Camper Park",
                            point = GeoPoint(52.523, 13.408),
                            type = "LocalBusiness",
                            osm = admittedMix,
                            collections = 1,
                            rank = 2,
                            typePath = listOf("Thing", "Place", "LocalBusiness"),
                        ),
                        PinakesPlace(
                            uri = "https://pubky.example/p/refused-paid-mix",
                            name = "Paid Camper Park",
                            point = GeoPoint(52.5235, 13.4085),
                            type = "LocalBusiness",
                            osm = refusedPaidMix,
                            collections = 1,
                            rank = 3,
                            typePath = listOf("Thing", "Place", "LocalBusiness"),
                        ),
                        PinakesPlace(
                            uri = "https://pubky.example/p/mixed-no",
                            name = "Mixed Case No Park",
                            point = GeoPoint(52.5236, 13.4086),
                            type = "LocalBusiness",
                            osm = OsmId(OsmType.Way, 9836),
                            collections = 1,
                            rank = 4,
                            typePath = listOf("Thing", "Place", "LocalBusiness"),
                        ),
                        PinakesPlace(
                            uri = "https://pubky.example/p/mixed-fee",
                            name = "Blank Exact Fee Park",
                            point = GeoPoint(52.5237, 13.4087),
                            type = "LocalBusiness",
                            osm = OsmId(OsmType.Way, 9837),
                            collections = 1,
                            rank = 5,
                            typePath = listOf("Thing", "Place", "LocalBusiness"),
                        ),
                    ),
                category = unnormalizedCategory,
                keptFacts =
                    mapOf(
                        localNoMotorhome to mapOf("Amenity" to "parking"),
                        admittedMix to mapOf("Amenity" to "parking;sanitary_dump_station", "motorhome" to "yes"),
                        refusedPaidMix to mapOf("Amenity" to "parking;sanitary_dump_station", "motorhome" to "yes", "fee" to "yes"),
                        OsmId(OsmType.Way, 9836) to
                            mapOf("Amenity" to "parking", "motorhome" to "yes", "Motorhome" to "no"),
                        OsmId(OsmType.Way, 9837) to
                            mapOf("Amenity" to "parking", "motorhome" to "yes", "fee" to "", "Fee" to "yes"),
                    ),
            )
        assertEquals(listOf("Sydney Camper Park"), ranked.results.map { it.place.title })

        val requiredCategory =
            SearchCategory(
                tags = listOf(OsmTag("amenity", "parking")),
                kind = PlaceKind.Parking,
                requiredFacts = mapOf("motorhome" to setOf("yes")),
            )
        val unrelatedRanked =
            SearchRanking.rankWithMeta(
                query = "overnight",
                area = berlinArea,
                photon = emptyList(),
                pinakes =
                    listOf(
                        PinakesPlace(
                            uri = "https://pubky.example/p/unrelated-tourism",
                            name = "Hotel Near Park",
                            point = GeoPoint(52.524, 13.409),
                            type = "LocalBusiness",
                            osm = unrelatedTourism,
                            collections = 1,
                            rank = 0,
                            typePath = listOf("Thing", "Place", "LocalBusiness"),
                        ),
                    ),
                category = requiredCategory,
                keptFacts = mapOf(unrelatedTourism to mapOf("Tourism" to "hotel", "motorhome" to "yes")),
            )
        assertEquals(emptyList(), unrelatedRanked.results)
    }

    @Test
    fun categoryTagPairsMatchSemicolonTagsAcrossPhotonAndOffline() {
        val berlinCentre = GeoPoint(52.5200, 13.4050)
        val berlinView = GeoBox(13.390, 52.510, 13.420, 52.530)
        val berlinArea = SearchArea(berlinCentre, zoom = 14.0, halfDiagonalMeters = 1_500.0, view = berlinView)

        // Category places ~5 km away (outside view and 3 km NEARBY_CATEGORY_METERS, inside 15 km category radius)
        // must still be recognized as category matches when their OSM value is semicolon-delimited.
        val cafeCategory = assertNotNull(searchCategoryOf("cafe"))
        val cafeNearby =
            SearchRanking.rankWithMeta(
                query = "cafe",
                area = berlinArea,
                photon =
                    listOf(
                        photonPlace(9810, "Cafe Mitte", 52.5205, 13.4055, rank = 0, key = "amenity", value = "cafe"),
                        photonPlace(9811, "Backstube Morgenrot", 52.520, 13.480, rank = 1, key = "amenity", value = "cafe;bakery"),
                        PhotonPlace(
                            osm = null,
                            name = "Unnamed Espresso Corner",
                            point = GeoPoint(52.521, 13.481),
                            osmKey = "amenity",
                            osmValue = "bar;cafe",
                            type = "cafe",
                            street = null,
                            houseNumber = null,
                            postcode = null,
                            city = null,
                            state = null,
                            country = null,
                            rank = 2,
                        ),
                    ),
                pinakes = emptyList(),
                offline =
                    listOf(
                        OfflinePlace(
                            name = "Kaffeerösterei Ost",
                            osm = OsmId(OsmType.Node, 9812),
                            key = "amenity",
                            value = "cafe;roastery",
                            category = "Café",
                            point = GeoPoint(52.522, 13.482),
                        ),
                        OfflinePlace(
                            name = "Street Coffee Point",
                            osm = null,
                            key = "amenity",
                            value = "kiosk;cafe",
                            category = "Café",
                            point = GeoPoint(52.523, 13.483),
                        ),
                    ),
                category = cafeCategory,
            )
        assertEquals(
            setOf("Cafe Mitte", "Backstube Morgenrot", "Unnamed Espresso Corner", "Kaffeerösterei Ost", "Street Coffee Point"),
            cafeNearby.results.map { it.place.title }.toSet(),
        )

        val campsiteCategory = assertNotNull(searchCategoryOf("campsite"))
        val campsiteNearby =
            SearchRanking.rankWithMeta(
                query = "campsite",
                area = berlinArea,
                photon =
                    listOf(
                        photonPlace(9820, "Stadtcamping", 52.5205, 13.4055, rank = 0, key = "tourism", value = "camp_site"),
                    ),
                pinakes = emptyList(),
                offline =
                    listOf(
                        OfflinePlace(
                            name = "Nairobi Caravan & Camp",
                            osm = OsmId(OsmType.Way, 9821),
                            key = "tourism",
                            value = "caravan_site;camp_site",
                            category = "Caravan site",
                            point = GeoPoint(52.521, 13.480),
                        ),
                    ),
                category = campsiteCategory,
            )
        assertEquals(
            setOf("Stadtcamping", "Nairobi Caravan & Camp"),
            campsiteNearby.results.map { it.place.title }.toSet(),
        )
    }
}

internal fun photonPlace(
    id: Long,
    name: String,
    lat: Double,
    lon: Double,
    rank: Int,
    key: String = "amenity",
    value: String = "cafe",
) = PhotonPlace(
    osm = OsmId(OsmType.Node, id),
    name = name,
    point = GeoPoint(lat, lon),
    osmKey = key,
    osmValue = value,
    type = "house",
    street = null,
    houseNumber = null,
    postcode = null,
    city = "Zürich",
    state = null,
    country = null,
    rank = rank,
)
