package to.pubky.maps.search

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.placeDetailsSummaryText
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MotorhomeDetailsAndSearchTest {
    private val ulm = GeoPoint(48.401, 9.987)
    private val view = GeoBox(9.90, 48.35, 10.10, 48.45)

    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    @Test
    fun parsesAllMotorhomeFactsCleanlyAndIgnoresDrinkingWaterOnNonMotorhomePlaces() {
        val facts =
            mapOf(
                "tourism" to "caravan_site",
                "motorhome" to "yes",
                "caravan" to "no",
                "fee" to "yes",
                "charge" to "15 EUR",
                "power_supply" to "cee_blue;16a",
                "water_point" to "yes",
                "drinking_water" to "no",
                "sanitary_dump_station" to "yes",
                "sanitary_dump_station:grey_water" to "yes",
                "sanitary_dump_station:chemical_toilet" to "yes",
                "maxlength" to "8.5m",
                "seasonal" to "Apr-Oct",
            )
        val details = assertNotNull(OsmDetails.from(facts))
        assertEquals("Motorhomes allowed · No caravans", details.motorhome)
        assertEquals("Paid (15 EUR)", details.fee)
        assertEquals("Power hookup (CEE blue, 16A)", details.powerSupply)
        assertEquals("Fresh water (not drinking)", details.waterPoint)
        assertEquals("Dump station (grey water, chemical toilet)", details.dumpStation)
        assertEquals("Max length 8.5 m", details.maxLength)
        assertEquals("Season: Apr-Oct", details.season)

        val summary =
            assertNotNull(
                placeDetailsSummaryText(
                    title = "Stellplatz Donaubad",
                    isChargingStation = false,
                    isFuelStation = false,
                    isMotorhomePlace = true,
                    osm = details,
                ),
            )
        assertTrue("Motorhomes allowed" in summary)
        assertTrue("Power hookup (CEE blue, 16A)" in summary)
        assertTrue("Dump station (grey water, chemical toilet)" in summary)
        assertTrue("Max length 8.5 m" in summary)
        assertTrue("Paid (15 EUR)" in summary)

        // Plain cafe with drinking_water=yes must not grow a spurious motorhome water row.
        val cafe = OsmDetails.from(mapOf("amenity" to "cafe", "drinking_water" to "yes", "cuisine" to "coffee_shop"))
        assertNull(cafe?.waterPoint)
        assertFalse(cafe?.hasMotorhomeFacts ?: true)

        // Free year-round camp site with motorhomes disabled.
        val camp =
            assertNotNull(
                OsmDetails.from(
                    mapOf(
                        "tourism" to "camp_site",
                        "motorhome" to "no",
                        "power_supply" to "no",
                        "sanitary_dump_station" to "no",
                        "drinking_water" to "yes",
                        "maxlength" to "none",
                        "seasonal" to "no",
                        "fee" to "no",
                    ),
                ),
            )
        assertEquals("No motorhomes", camp.motorhome)
        assertEquals("No power", camp.powerSupply)
        assertEquals("No dump station", camp.dumpStation)
        assertEquals("Drinking water", camp.waterPoint)
        assertNull(camp.maxLength)
        assertEquals("Open all year", camp.season)
        assertEquals("Free", camp.fee)
    }

    @Test
    fun resolvesMotorhomeAndLpgSearchCategoriesInEuropeanLanguages() {
        val caravanWords =
            listOf(
                "Stellplatz" to listOf("de"),
                "Stellplätze" to listOf("de"),
                "Wohnmobilstellplatz" to listOf("de"),
                "aire" to listOf("fr"),
                "area sosta" to listOf("it"),
                "area autocaravanas" to listOf("es"),
                "caravan site" to listOf("en"),
                "motorhome" to listOf("en"),
                "campervan" to listOf("en"),
            )
        for ((word, langs) in caravanWords) {
            val cat = assertNotNull(searchCategoryOf(word, langs), "$word $langs")
            assertEquals(listOf(OsmTag("tourism", "caravan_site")), cat.tags, word)
            assertTrue(cat.allowsUnnamed, word)
            assertTrue(cat.requiredFacts.isEmpty(), word)
        }

        for ((word, langs) in listOf("camping" to listOf("en"), "campsite" to listOf("en"), "camping" to listOf("fr"))) {
            val cat = assertNotNull(searchCategoryOf(word, langs), word)
            assertEquals(listOf(OsmTag("tourism", "camp_site")), cat.tags, word)
        }

        for (word in listOf("dump station", "sanitary dump station", "chemical toilet", "vidange", "entsorgung")) {
            val cat = assertNotNull(searchCategoryOf(word), word)
            assertEquals(listOf(OsmTag("amenity", "sanitary_dump_station")), cat.tags, word)
            assertTrue(cat.allowsUnnamed, word)
        }

        for (word in listOf("water point", "fresh water", "wasserstelle")) {
            val cat = assertNotNull(searchCategoryOf(word), word)
            assertEquals(listOf(OsmTag("amenity", "water_point")), cat.tags, word)
            assertTrue(cat.allowsUnnamed, word)
        }

        val lpgWords =
            listOf(
                "lpg" to listOf("en"),
                "autogas" to listOf("de"),
                "gpl" to listOf("fr"),
                "gpl" to listOf("it"),
                "glp" to listOf("es"),
            )
        for ((word, langs) in lpgWords) {
            val cat = assertNotNull(searchCategoryOf(word, langs), "$word $langs")
            assertEquals(listOf(OsmTag("amenity", "fuel")), cat.tags, word)
            assertEquals(mapOf("fuel:lpg" to setOf("yes", "only")), cat.requiredFacts, word)
            assertTrue(cat.allowsUnnamed, word)
        }
    }

    @Test
    fun lpgQueryRequiresFuelLpgAndRankingExcludesNonLpgStations() {
        val lpg = assertNotNull(searchCategoryOf("LPG"))
        val query = overpassCategoryQuery(lpg, view, ulm)
        assertTrue("[\"amenity\"=\"fuel\"][\"fuel:lpg\"~\"^(only|yes)$\"]" in query, query)

        val state =
            SearchState(
                mode = SearchMode.Results,
                resultsQuery = "LPG",
                resultsCategoryQuery = "LPG",
                resultsCategory = lpg,
                overpass = SourceState.Answered,
            )
        assertNull(state.categoryOnMap, "LPG must not highlight all base-map fuel tiles")

        val stellplatzState =
            state.copy(
                resultsQuery = "Stellplatz",
                resultsCategoryQuery = "Stellplatz",
                resultsCategory = assertNotNull(searchCategoryOf("Stellplatz", listOf("de"))),
            )
        assertEquals(listOf(OsmTag("tourism", "caravan_site")), stellplatzState.categoryOnMap?.tags)

        val lpgOsm = OsmId(OsmType.Node, 1001)
        val petrolOnlyOsm = OsmId(OsmType.Node, 1002)
        val ranked =
            SearchRanking.rank(
                query = "LPG",
                area = SearchArea(ulm, zoom = 14.0, halfDiagonalMeters = 1_500.0, view = view),
                photon =
                    listOf(
                        PhotonPlace(
                            osm = petrolOnlyOsm,
                            name = "Aral Petrol Only",
                            point = GeoPoint(48.402, 9.988),
                            osmKey = "amenity",
                            osmValue = "fuel",
                            type = "fuel",
                            street = null,
                            houseNumber = null,
                            postcode = null,
                            city = "Ulm",
                            state = null,
                            country = "Germany",
                            rank = 0,
                        ),
                    ),
                pinakes = emptyList(),
                overpass =
                    listOf(
                        OfflinePlace(
                            name = "Shell Autogas",
                            osm = lpgOsm,
                            key = "amenity",
                            value = "fuel",
                            category = "Petrol station",
                            point = GeoPoint(48.405, 9.990),
                            facts = mapOf("amenity" to "fuel", "fuel:lpg" to "yes", "fuel:diesel" to "yes"),
                        ),
                    ),
                category = lpg,
            )
        assertEquals(listOf(lpgOsm), ranked.mapNotNull { it.place.osm })
    }

    @Test
    fun overpassCategoryExtrasIncludeMotorhomeDetailTags() {
        val caravan = assertNotNull(searchCategoryOf("Stellplatz"))
        val query = overpassCategoryQuery(caravan, view, ulm)
        for (tag in listOf("power_supply", "water_point", "sanitary_dump_station", "maxlength", "seasonal", "fee")) {
            assertTrue("\"$tag\"" in query, "$tag missing from $query")
        }
        val extras = extraDetailKeysFor(caravan)
        val cols =
            extras.joinToString("\t") { key ->
                when (key) {
                    "power_supply" -> "yes"
                    "water_point" -> "yes"
                    "sanitary_dump_station" -> "yes"
                    "maxlength" -> "8"
                    "seasonal" -> "yes"
                    "fee" -> "no"
                    else -> ""
                }
            }
        val csv =
            "probe\t0\t0\t0\t25\t\t\t\t\t\t\t\t" + "\t".repeat(extras.size) + "\n" +
                "node\t77\t48.402\t9.988\t\t\t\t\t\t\tUlm\t\tcaravan_site\t$cols\n" +
                "end\t0\t0\t0\t\t\t\t\t\t\t\t\t" + "\t".repeat(extras.size) + "\n"
        val parsed = assertNotNull(parseOverpassCategory(csv, caravan, ulm)).places.single()
        assertEquals("Caravan site", parsed.name)
        assertEquals("yes", parsed.facts["power_supply"])
        assertEquals("8", parsed.facts["maxlength"])
        assertEquals("caravan_site", parsed.facts["tourism"])
    }

    @Test
    fun overpassCategoryCacheSeparatesFuelFromLpg() =
        runTest {
            var requests = 0
            val engine =
                MockEngine { _ ->
                    requests++
                    val fuel = assertNotNull(searchCategoryOf("fuel"))
                    val cols =
                        extraDetailKeysFor(fuel).joinToString("\t") {
                            if (requests == 1 &&
                                it == "fuel:lpg"
                            ) {
                                ""
                            } else if (it == "fuel:lpg") {
                                "yes"
                            } else {
                                ""
                            }
                        }
                    val name = if (requests == 1) "Petrol Only" else "Autogas Only"
                    val body =
                        "probe\t0\t0\t0\t12\t\t\t\t\t\t\t\t" + "\t".repeat(extraDetailKeysFor(fuel).size) + "\n" +
                            "node\t$requests\t48.402\t9.988\t$name\t$name\t$name\t\t\t\tUlm\t\tfuel\t$cols\n" +
                            "end\t0\t0\t0\t\t\t\t\t\t\t\t\t" + "\t".repeat(extraDetailKeysFor(fuel).size) + "\n"
                    respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/csv"))
                }
            val search =
                OverpassCategorySearch(
                    HttpClient(engine),
                    fallback = ServerFallback(),
                    servers = { listOf("https://ovp.example") },
                )
            val area = SearchArea(ulm, zoom = 14.0, halfDiagonalMeters = 1_500.0, view = view)
            val fuelRes = assertNotNull((search.search(assertNotNull(searchCategoryOf("fuel")), area) as? SourceAnswer.Answered)?.value)
            val lpgRes = assertNotNull((search.search(assertNotNull(searchCategoryOf("LPG")), area) as? SourceAnswer.Answered)?.value)
            assertEquals(2, requests, "LPG must not reuse the plain fuel cache entry")
            assertEquals(listOf("Petrol Only"), fuelRes.map { it.name })
            assertEquals(listOf("Autogas Only"), lpgRes.map { it.name })
        }
}
