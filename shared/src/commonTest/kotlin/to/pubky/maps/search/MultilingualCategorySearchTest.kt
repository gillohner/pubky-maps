@file:OptIn(TestOnlyReset::class)

package to.pubky.maps.search

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import to.pubky.maps.config.TestOnlyReset
import to.pubky.maps.links.GeoPoint
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Multilingual category resolution using bundled `@openstreetmap/id-tagging-schema` presets and
 * Natural Earth + CLDR country languages across all loop test cities.
 */
class MultilingualCategorySearchTest {
    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    private data class CityCase(
        val name: String,
        val centre: GeoPoint,
        val expectedCountry: String,
        val expectedLanguages: List<String>,
        val queries: List<Pair<String, String>>,
    )

    private val cities =
        listOf(
            CityCase(
                name = "Lucerne",
                centre = GeoPoint(47.0502, 8.3093),
                expectedCountry = "CH",
                expectedLanguages = listOf("de", "fr", "it"),
                queries =
                    listOf(
                        "apotheke" to "amenity=pharmacy",
                        "pharmacie" to "amenity=pharmacy",
                        "toilette" to "amenity=toilets",
                        "cafe" to "amenity=cafe",
                        "ATM" to "amenity=atm",
                    ),
            ),
            CityCase(
                name = "Berlin",
                centre = GeoPoint(52.5200, 13.4050),
                expectedCountry = "DE",
                expectedLanguages = listOf("de"),
                queries =
                    listOf(
                        "apotheke" to "amenity=pharmacy",
                        "supermarkt" to "shop=supermarket",
                        "geldautomat" to "amenity=atm",
                        "toilette" to "amenity=toilets",
                    ),
            ),
            CityCase(
                name = "London",
                centre = GeoPoint(51.5072, -0.1276),
                expectedCountry = "GB",
                expectedLanguages = listOf("en-GB", "en"),
                queries =
                    listOf(
                        "pharmacy" to "amenity=pharmacy",
                        "chemist" to "amenity=pharmacy",
                        "cash machine" to "amenity=atm",
                        "toilets" to "amenity=toilets",
                    ),
            ),
            CityCase(
                name = "New York",
                centre = GeoPoint(40.7128, -74.0060),
                expectedCountry = "US",
                expectedLanguages = listOf("en"),
                queries =
                    listOf(
                        "pharmacy" to "amenity=pharmacy",
                        "supermarket" to "shop=supermarket",
                        "cafe" to "amenity=cafe",
                        "ATM" to "amenity=atm",
                        "toilet" to "amenity=toilets",
                    ),
            ),
            CityCase(
                name = "São Paulo",
                centre = GeoPoint(-23.5505, -46.6333),
                expectedCountry = "BR",
                expectedLanguages = listOf("pt-BR", "pt"),
                queries =
                    listOf(
                        "farmacia" to "amenity=pharmacy",
                        "supermercado" to "shop=supermarket",
                        "cafeteria" to "amenity=cafe",
                        "caixa eletronico" to "amenity=atm",
                        "banheiro" to "amenity=toilets",
                        "banheiros" to "amenity=toilets",
                    ),
            ),
            CityCase(
                name = "Nairobi",
                centre = GeoPoint(-1.2921, 36.8219),
                expectedCountry = "KE",
                expectedLanguages = listOf("en"),
                queries =
                    listOf(
                        "pharmacy" to "amenity=pharmacy",
                        "supermarket" to "shop=supermarket",
                        "ATM" to "amenity=atm",
                        "toilet" to "amenity=toilets",
                    ),
            ),
            CityCase(
                name = "Dubai",
                centre = GeoPoint(25.2048, 55.2708),
                expectedCountry = "AE",
                expectedLanguages = listOf("ar"),
                queries =
                    listOf(
                        "صيدلية" to "amenity=pharmacy",
                        "سوبر ماركت" to "shop=supermarket",
                        "صراف آلي" to "amenity=atm",
                        "مقهى" to "amenity=cafe",
                    ),
            ),
            CityCase(
                name = "Bangkok",
                centre = GeoPoint(13.7563, 100.5018),
                expectedCountry = "TH",
                expectedLanguages = listOf("th"),
                queries =
                    listOf(
                        "คาเฟ่" to "amenity=cafe",
                        "ห้องน้ำ" to "amenity=toilets",
                        "ซูเปอร์มาร์เก็ต" to "shop=supermarket",
                    ),
            ),
            CityCase(
                name = "Tokyo",
                centre = GeoPoint(35.6762, 139.6503),
                expectedCountry = "JP",
                expectedLanguages = listOf("ja"),
                queries =
                    listOf(
                        "薬局" to "amenity=pharmacy",
                        "スーパーマーケット" to "shop=supermarket",
                        "喫茶店" to "amenity=cafe",
                        "ATM" to "amenity=atm",
                        "トイレ" to "amenity=toilets",
                    ),
            ),
            CityCase(
                name = "Sydney",
                centre = GeoPoint(-33.8688, 151.2093),
                expectedCountry = "AU",
                expectedLanguages = listOf("en"),
                queries =
                    listOf(
                        "pharmacy" to "amenity=pharmacy",
                        "supermarket" to "shop=supermarket",
                        "cafe" to "amenity=cafe",
                        "ATM" to "amenity=atm",
                        "toilet" to "amenity=toilets",
                    ),
            ),
        )

    @Test
    fun countryAndLanguagesResolveInAllTenCitiesAndRecognizeLocalCategoryWords() {
        for (city in cities) {
            assertEquals(city.expectedCountry, CountryLanguages.countryCodeOf(city.centre), city.name)
            val langs = CountryLanguages.languagesFor(city.centre, phoneLanguage = "en")
            assertEquals("en", langs.first(), city.name)
            for (expectedLang in city.expectedLanguages) {
                assertTrue(expectedLang in langs, "${city.name}: expected $expectedLang in $langs")
            }
            for ((query, expectedTag) in city.queries) {
                val category = assertNotNull(searchCategoryOf(query, langs), "${city.name}: $query ($langs)")
                val primary = "${category.tags.first().key}=${category.tags.first().value}"
                assertEquals(expectedTag, primary, "${city.name}: $query -> $primary")
            }
        }
    }

    @Test
    fun phoneLanguageWorksAnywhereWithoutRequiringLocalCountryMatch() {
        val tokyo = GeoPoint(35.6762, 139.6503)
        val germanPhoneInTokyo = CountryLanguages.languagesFor(tokyo, phoneLanguage = "de-CH")
        val apothekeTag = searchCategoryOf("apotheke", germanPhoneInTokyo)?.tags?.first()
        assertEquals("amenity=pharmacy", apothekeTag?.let { "${it.key}=${it.value}" })
        val jpTag = searchCategoryOf("薬局", germanPhoneInTokyo)?.tags?.first()
        assertEquals("amenity=pharmacy", jpTag?.let { "${it.key}=${it.value}" })
        val enTag = searchCategoryOf("pharmacy", germanPhoneInTokyo)?.tags?.first()
        assertEquals("amenity=pharmacy", enTag?.let { "${it.key}=${it.value}" })

        val langsWithScript = CountryLanguages.languagesFor(tokyo, phoneLanguage = "zh-Hant-TW")
        assertTrue("zh-TW" in langsWithScript, langsWithScript.toString())
        assertTrue("zh" in langsWithScript, langsWithScript.toString())
    }

    @Test
    fun highLatitudeAndAntimeridianCountriesResolveAccurately() {
        assertEquals("SE", CountryLanguages.countryCodeOf(GeoPoint(67.8558, 20.2253)), "Kiruna, Sweden")
        assertEquals("US", CountryLanguages.countryCodeOf(GeoPoint(71.2906, -156.7886)), "Utqiagvik, Alaska")
        assertEquals("US", CountryLanguages.countryCodeOf(GeoPoint(66.8983, -162.5967)), "Kotzebue, Alaska")
        assertEquals("FJ", CountryLanguages.countryCodeOf(GeoPoint(-18.1416, 178.4419)), "Suva, Fiji")
        assertEquals("RU", CountryLanguages.countryCodeOf(GeoPoint(64.7337, 177.4968)), "Anadyr, Russia")
    }

    @Test
    fun previouslyMissingIsoTerritoriesResolveCountryAndPresetLanguages() {
        assertEquals("AZ", CountryLanguages.countryCodeOf(GeoPoint(40.4093, 49.8671)), "Baku, Azerbaijan")
        assertEquals("KH", CountryLanguages.countryCodeOf(GeoPoint(11.5564, 104.9282)), "Phnom Penh, Cambodia")
        assertEquals("LA", CountryLanguages.countryCodeOf(GeoPoint(17.9757, 102.6331)), "Vientiane, Laos")
        assertEquals("MM", CountryLanguages.countryCodeOf(GeoPoint(16.8409, 96.1735)), "Yangon, Myanmar")
        assertEquals("FO", CountryLanguages.countryCodeOf(GeoPoint(62.0079, -6.7910)), "Tórshavn, Faroe Islands")
        assertEquals("GI", CountryLanguages.countryCodeOf(GeoPoint(36.1408, -5.3536)), "Gibraltar")
        assertEquals("TV", CountryLanguages.countryCodeOf(GeoPoint(-8.5211, 179.1962)), "Funafuti, Tuvalu")
        assertEquals("AQ", CountryLanguages.countryCodeOf(GeoPoint(-77.85, 166.67)), "McMurdo, Antarctica")
        assertEquals("AQ", CountryLanguages.countryCodeOf(GeoPoint(-78.46, 106.84)), "Vostok, Antarctica")
        assertEquals("AQ", CountryLanguages.countryCodeOf(GeoPoint(-89.0, 0.0)), "South Pole, Antarctica")

        val kinshasa = GeoPoint(-4.3276, 15.3136)
        assertEquals("CD", CountryLanguages.countryCodeOf(kinshasa), "Kinshasa, DR Congo")
        val cdLangs = CountryLanguages.languagesFor(kinshasa, phoneLanguage = "en")
        assertTrue("fr" in cdLangs, "Expected French for DR Congo: $cdLangs")
        assertEquals(OsmTag("amenity", "pharmacy"), searchCategoryOf("pharmacie", cdLangs)?.tags?.first())
        assertEquals(OsmTag("shop", "bakery"), searchCategoryOf("boulangerie", cdLangs)?.tags?.first())

        val dili = GeoPoint(-8.5569, 125.5603)
        assertEquals("TL", CountryLanguages.countryCodeOf(dili), "Dili, Timor-Leste")
        val tlLangs = CountryLanguages.languagesFor(dili, phoneLanguage = "en")
        assertTrue("pt" in tlLangs, "Expected Portuguese for Timor-Leste: $tlLangs")
        assertEquals(OsmTag("amenity", "pharmacy"), searchCategoryOf("farmácia", tlLangs)?.tags?.first())
    }

    @Test
    fun concurrentEnsureLoadedResolvesPresetsAndCountriesCleanly() =
        runTest {
            CategoryPresets.clearLoadedForTest()
            CountryLanguages.clearLoadedForTest()
            val jobs =
                (1..6).map {
                    async {
                        CategoryPresets.ensureLoaded(Dispatchers.Default)
                        CountryLanguages.ensureLoaded(Dispatchers.Default)
                    }
                }
            jobs.awaitAll()
            assertTrue(CategoryPresets.isLoaded())
            assertEquals("CD", CountryLanguages.countryCodeIfLoaded(GeoPoint(-4.3276, 15.3136)))
            assertEquals(OsmTag("amenity", "pharmacy"), searchCategoryOf("pharmacie", listOf("fr"))?.tags?.first())
        }

    @Test
    fun namedPlacesAddressesAndBrandsAreNeverTurnedIntoCategories() {
        val allLangs = listOf("en", "de", "fr", "pt-BR", "pt", "ja", "th", "ar")
        val namedQueries =
            listOf(
                "Tokyo Tower",
                "10 Downing Street",
                "Torstrasse 100",
                "cafe odeon",
                "Migros",
                "Zürich Hauptbahnhof",
            )
        for (query in namedQueries) {
            assertNull(searchCategoryOf(query, allLangs), query)
        }
    }
}
