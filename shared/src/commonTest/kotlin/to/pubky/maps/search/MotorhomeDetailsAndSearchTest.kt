package to.pubky.maps.search

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.MOTORHOME_LAYER_FACT_KEYS
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.OvernightRowSummary
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.SeasonState
import to.pubky.maps.place.isChargingStation
import to.pubky.maps.place.isFuelStation
import to.pubky.maps.place.isMotorhomePlace
import to.pubky.maps.place.isMotorhomeSite
import to.pubky.maps.place.isNamedByOtherAmenity
import to.pubky.maps.place.isOvernightOpenOrInSeason
import to.pubky.maps.place.overnightRowSummary
import to.pubky.maps.place.parseMaxLengthMeters
import to.pubky.maps.place.placeDetailsSummaryText
import to.pubky.maps.place.seasonStateAt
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
        assertEquals("Max length 8.5 m", details.maxLengthText(DistanceUnit.Kilometres))
        assertEquals("Season: Apr-Oct", details.season)

        val summary =
            assertNotNull(
                placeDetailsSummaryText(
                    title = "Stellplatz Donaubad",
                    isChargingStation = false,
                    isFuelStation = false,
                    isMotorhomePlace = true,
                    osm = details,
                    unit = DistanceUnit.Kilometres,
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
        assertNull(camp.maxLengthText(DistanceUnit.Kilometres))
        assertEquals("Open all year", camp.season)
        assertEquals("Free", camp.fee)
        // Plural `caravans` takes priority over singular `caravan`, and supports all taginfo values cleanly.
        val caravansPlural =
            assertNotNull(
                OsmDetails.from(
                    mapOf(
                        "tourism" to "caravan_site",
                        "motorhome" to "yes",
                        "caravans" to "yes",
                        "caravan" to "no",
                        "power_supply" to "customers",
                        "water_point" to "customers",
                        "sanitary_dump_station" to "customers",
                        "seasonal" to "yearlong",
                        "charge" to "unknown",
                    ),
                ),
            )
        assertEquals("Motorhomes allowed", caravansPlural.motorhome)
        assertEquals("Power hookup (customers)", caravansPlural.powerSupply)
        assertEquals("Fresh water (customers)", caravansPlural.waterPoint)
        assertEquals("Dump station (customers)", caravansPlural.dumpStation)
        assertEquals("Open all year", caravansPlural.season)
        assertNull(caravansPlural.fee)
    }

    @Test
    fun parsesAllLiveTaginfoMotorhomeTop100ValuesWithoutCrashOrPlaceholders() {
        for ((key, values) in TAGINFO_TOP_100) {
            for (value in values) {
                val parsed = OsmDetails.from(mapOf("tourism" to "caravan_site", key to value))
                val fields =
                    listOfNotNull(
                        parsed?.motorhome,
                        parsed?.powerSupply,
                        parsed?.waterPoint,
                        parsed?.dumpStation,
                        parsed?.maxLengthText(DistanceUnit.Kilometres),
                        parsed?.season,
                        parsed?.fee,
                    )
                for (text in fields) {
                    assertFalse(text.contains("unknown", ignoreCase = true) && key != "charge", "$key=$value -> $text")
                    assertFalse(text.endsWith("()"), "$key=$value -> $text")
                    assertFalse("Max length -" in text || "Max length ?" in text, "$key=$value -> $text")
                }
            }
        }
        val slashSeason = OsmDetails.from(mapOf("tourism" to "caravan_site", "seasonal" to "summer/autumn"))
        assertEquals("Season: summer, autumn", slashSeason?.season)
        val zeroMaxLength = OsmDetails.from(mapOf("tourism" to "caravan_site", "maxlength" to "0"))
        assertNull(zeroMaxLength?.maxLengthText(DistanceUnit.Kilometres))
    }

    @Test
    fun resolvesMotorhomeAndLpgSearchCategoriesInEuropeanLanguages() {
        val caravanWords =
            listOf(
                "Stellplatz" to listOf("de"),
                "Stellplätze" to listOf("de"),
                "Wohnmobilstellplatz" to listOf("de"),
                "aire" to listOf("fr"),
                "aires" to listOf("fr"),
                "aire de service" to listOf("en"),
                "aire de camping car" to listOf("en"),
                "area sosta" to listOf("it"),
                "area sosta camper" to listOf("en"),
                "area autocaravanas" to listOf("es"),
                "caravan site" to listOf("en"),
                "motorhome" to listOf("en"),
                "campervan" to listOf("en"),
                "camper stop" to listOf("en"),
                "rv park" to listOf("en"),
                "rv site" to listOf("en"),
            )
        for ((word, langs) in caravanWords) {
            val cat = assertNotNull(searchCategoryOf(word, langs), "$word $langs")
            assertTrue(OsmTag("tourism", "caravan_site") in cat.tags, "$word -> ${cat.tags}")
            assertTrue(cat.allowsUnnamed, word)
            assertTrue(cat.requiredFacts.isEmpty(), word)
        }

        for ((word, langs) in listOf("camping" to listOf("en"), "campsite" to listOf("en"), "camping" to listOf("fr"))) {
            val cat = assertNotNull(searchCategoryOf(word, langs), word)
            assertEquals(listOf(OsmTag("tourism", "camp_site")), cat.tags, word)
        }

        for (word in listOf("dump station", "sanitary dump station", "camper service")) {
            val cat = assertNotNull(searchCategoryOf(word), word)
            assertEquals(listOf(OsmTag("amenity", "sanitary_dump_station")), cat.tags, word)
            assertTrue(cat.allowsUnnamed, word)
        }

        val waterCat = assertNotNull(searchCategoryOf("water point"))
        assertEquals(listOf(OsmTag("amenity", "water_point")), waterCat.tags)
        assertTrue(waterCat.allowsUnnamed)

        // Common non-motorhome brand/product/POIs must remain plain name searches globally.
        val falsePositiveWords =
            listOf(
                "aire" to listOf("en"),
                "aire" to listOf("es"),
                "caravan" to listOf("en"),
                "camper" to listOf("en"),
                "rv" to listOf("en"),
                "wohnmobil" to listOf("de"),
                "wohnmobile" to listOf("de"),
                "camping car" to listOf("fr"),
                "autocaravana" to listOf("es"),
                "autocaravanas" to listOf("es"),
                "vidange" to listOf("fr"),
                "entsorgung" to listOf("de"),
                "scarico" to listOf("it"),
                "fresh water" to listOf("en"),
                "wasserstelle" to listOf("de"),
                "frischwasser" to listOf("de"),
                "point d eau" to listOf("en"),
                "grey water" to listOf("en"),
                "black water" to listOf("en"),
                "chemical toilet" to listOf("en"),
                "waste disposal" to listOf("en"),
            )
        for ((word, langs) in falsePositiveWords) {
            assertNull(searchCategoryOf(word, langs), "expected plain name search for '$word' in $langs")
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

    @Test
    fun parsesMaxLengthInMetersAndImperialAndBuildsOvernightSummaryWithoutRepeatingDetails() {
        assertEquals(8.5, parseMaxLengthMeters(mapOf("maxlength" to "8.5m"))!!, 1e-6)
        assertEquals(8.5, parseMaxLengthMeters(mapOf("maxlength" to "8,5 metres"))!!, 1e-6)
        assertEquals(19.812, parseMaxLengthMeters(mapOf("maxlength" to "65'"))!!, 1e-3)
        assertEquals(8.0772, parseMaxLengthMeters(mapOf("maxlength" to "26'6\""))!!, 1e-3)
        assertEquals(7.62, parseMaxLengthMeters(mapOf("maxlength" to "25 ft"))!!, 1e-3)
        assertEquals(9.0, parseMaxLengthMeters(mapOf("maxlength" to "6.5;9.0"))!!, 1e-6)
        assertNull(parseMaxLengthMeters(mapOf("maxlength" to "0")))
        assertNull(parseMaxLengthMeters(mapOf("maxlength" to "none")))
        assertNull(parseMaxLengthMeters(mapOf("maxlength" to "-5 ft")))
        assertNull(parseMaxLengthMeters(mapOf("maxlength" to "6;none")))
        assertNull(parseMaxLengthMeters(mapOf("maxlength" to "6;unlimited")))
        assertNull(parseMaxLengthMeters(mapOf("maxlength" to "6;default")))
        assertNull(parseMaxLengthMeters(mapOf("maxlength" to "6;10 m (caravans)")))
        assertEquals("Max length 8.5 m", OsmDetails.from(mapOf("maxlength" to "8,5m"))?.maxLengthText(DistanceUnit.Kilometres))
        assertNull(OsmDetails.from(mapOf("maxlength" to "0 ft"))?.maxLengthText(DistanceUnit.Kilometres))
        assertNull(OsmDetails.from(mapOf("maxlength" to "-5 ft"))?.maxLengthText(DistanceUnit.Kilometres))

        for (noPower in listOf("0", "no;none", "false;unknown", "0;none")) {
            val details = assertNotNull(OsmDetails.from(mapOf("tourism" to "caravan_site", "power_supply" to noPower)), noPower)
            assertEquals("No power", details.powerSupply, noPower)
            assertNull(
                overnightRowSummary(isOvernightPlace = true, isChargingStation = false, isFuelStation = false, osm = details),
                noPower,
            )
        }

        val longTariffText =
            "PKW 2 Std 3 EUR,4 Std 6 EUR, 8 Std 10 EUR, Tag 12 EUR, Busse LKW Wohnmobile 1 Std 3 EUR, 4 Std 6 EUR"
        val longTariffSite =
            assertNotNull(
                OsmDetails.from(
                    mapOf(
                        "amenity" to "parking",
                        "motorhome" to "yes",
                        "fee" to "yes",
                        "charge" to longTariffText,
                        "water_point" to "yes",
                    ),
                ),
            )
        assertEquals("Paid ($longTariffText)", longTariffSite.fee)
        assertEquals(
            OvernightRowSummary(priceText = "Paid", hasPower = false, hasWater = true, hasDump = false),
            overnightRowSummary(isOvernightPlace = true, isChargingStation = false, isFuelStation = false, osm = longTariffSite),
        )

        val paidSite =
            OsmDetails.from(
                mapOf(
                    "tourism" to "caravan_site",
                    "motorhome" to "yes",
                    "fee" to "yes",
                    "charge" to "15 EUR",
                    "power_supply" to "cee_blue;16a",
                    "water_point" to "yes",
                    "sanitary_dump_station" to "yes",
                    "maxlength" to "8.5m",
                    "seasonal" to "Apr-Oct",
                ),
            )
        assertEquals(
            OvernightRowSummary(priceText = "15 EUR", hasPower = true, hasWater = true, hasDump = true),
            overnightRowSummary(isOvernightPlace = true, isChargingStation = false, isFuelStation = false, osm = paidSite),
        )
        val compactSummary =
            placeDetailsSummaryText(
                title = "Stellplatz",
                isChargingStation = false,
                isFuelStation = false,
                isMotorhomePlace = true,
                osm = paidSite,
                includeOvernightAmenities = false,
                unit = DistanceUnit.Kilometres,
            )
        assertEquals("Motorhomes allowed · Max length 8.5 m · Season: Apr-Oct", compactSummary)

        val freeNoDump =
            OsmDetails.from(
                mapOf(
                    "tourism" to "caravan_site",
                    "fee" to "no",
                    "power_supply" to "no",
                    "water_point" to "yes",
                    "drinking_water" to "no",
                    "sanitary_dump_station" to "no",
                ),
            )
        assertEquals(
            OvernightRowSummary(priceText = "Free", hasPower = false, hasWater = true, hasDump = false),
            overnightRowSummary(isOvernightPlace = true, isChargingStation = false, isFuelStation = false, osm = freeNoDump),
        )
        val negativeKept =
            placeDetailsSummaryText(
                title = "Free Aire",
                isChargingStation = false,
                isFuelStation = false,
                isMotorhomePlace = true,
                osm = freeNoDump,
                includeOvernightAmenities = false,
                unit = DistanceUnit.Kilometres,
            )
        assertTrue("No power" in negativeKept.orEmpty(), negativeKept)
        assertTrue("Fresh water (not drinking)" in negativeKept.orEmpty(), negativeKept)
        assertTrue("No dump station" in negativeKept.orEmpty(), negativeKept)
        assertFalse("Free" in negativeKept.orEmpty(), negativeKept)

        // Unknown overnight tags omit the summary bar entirely.
        val bareSite = OsmDetails.from(mapOf("tourism" to "camp_site", "seasonal" to "Apr-Oct"))
        assertNull(overnightRowSummary(isOvernightPlace = true, isChargingStation = false, isFuelStation = false, osm = bareSite))
    }

    private companion object {
        @Suppress("MaxLineLength")
        private val TAGINFO_TOP_100: Map<String, List<String>> =
            mapOf(
                "motorhome" to
                    listOf(
                        "yes",
                        "no",
                        "designated",
                        "discouraged",
                        "permissive",
                        "unknown",
                        "permit",
                        "destination",
                        "customers",
                        "limited",
                        "private",
                        "only",
                        "viewpoint",
                        "official",
                        "ys",
                        "agricultural",
                        "good",
                        "cabins",
                        "yes @ (19:00-08:00)",
                        "no @ 22:00-06:00",
                        "forestry;agricultural",
                        "06:00-22:00",
                    ),
                "caravans" to
                    listOf(
                        "yes",
                        "no",
                        "designated",
                        "only",
                        "discouraged",
                        "through 50ft",
                        "unknown",
                        "permit",
                        "3",
                        "unknow",
                        "permissive",
                        "no @ (22:00-08:00)",
                        "official",
                        "yes (1)",
                        "20",
                        "60",
                        "350",
                        "river;town",
                        "no @ (22:30-09:00)",
                        "asphalt",
                        "232",
                        "220",
                        "260",
                        "4",
                        "120",
                        "50",
                        "12",
                        "11",
                        "13",
                        "169",
                        "grass",
                        "farmyard",
                        "limited",
                        "fence",
                        "RV through 40 ft",
                        "unsuitable",
                        "multi",
                        "150",
                        "yea",
                        "no@(Oct-Apr)",
                        "motorhome_stopover",
                        "no @ (Oct 16-May 14)",
                        "30",
                        "t",
                        "5",
                        "2",
                        "Static",
                        "caravan_site",
                        "35",
                        "80",
                        "36",
                    ),
                "caravan" to
                    listOf(
                        "no",
                        "yes",
                        "designated",
                        "discouraged",
                        "destination",
                        "unsuitable",
                        "customers",
                        "official",
                        "no @ (20:00-8:00)",
                        "only",
                        "limitied",
                        "no @ (22:00-08:00)",
                        "discourage",
                    ),
                "power_supply" to
                    listOf(
                        "yes",
                        "no",
                        "cee_17_blue",
                        "wind",
                        "nema_5_15",
                        "cee_7_3",
                        "extra_box",
                        "socket",
                        "cee_7_4",
                        "50",
                        "solar",
                        "cee_7_5",
                        "unknown",
                        "forest",
                        "USB-A",
                        "intern",
                        "nema_14_50",
                        "true",
                        "false",
                        "terminal",
                        "transformer",
                        "30; 20",
                        "limited",
                        "bs_1363",
                        "cee_17_blue;cee_17_red",
                        "as3112",
                        "220V",
                        "cee_17_red",
                        "USB",
                        "line",
                        "3",
                        "usb",
                        "Ф10ю",
                        "20;30;50",
                        "substation",
                        "2",
                        "Transformation",
                        "pole",
                        "Ф48к",
                        "30; 50; 20",
                        "y",
                        "electricity",
                        "customers",
                        "Ф32ц",
                        "schuko",
                        "as_3112",
                        "20",
                        "cee_red_63a",
                        "Ф35ц",
                        "20; 30; 50",
                        "Ф30ц",
                        "Ф22Ю",
                        "50; 30; 20",
                        "Ф7м",
                        "575 kW",
                        "cee_blue",
                        "cee_17_blue;cee_7_5",
                        "as3123_5pin",
                        "DC",
                        "Ф50к",
                        "power",
                        "Ф67к",
                        "zesco",
                        "generator",
                        "Yes",
                        "Ф23Ю",
                        "4xschuko;1xcceblue",
                        "400 kW",
                        "type;cee_17_red",
                        "110V",
                        "Ф2М",
                        "22 kW",
                        "gas",
                        "fee",
                        "12",
                        "Ф37Ю",
                        "general",
                        "10:00-22:00",
                        "6 EUR/night",
                        "cee_17_blue;sev_1011",
                        "5-15R",
                        "traction",
                        "Ф66к",
                        "yes;cee_17_blue",
                        "yes;sites_1_to_20_only",
                        "30; 50",
                        "plant",
                        "1.50 EUR/night",
                        "nema_5_20",
                        "nema_5_30",
                        "cee_17_blue;schuko",
                        "oil",
                        "60kW",
                        "cee_7_1;cee_7_3",
                        "tower",
                        "220",
                        "SOLAR",
                        "NEA power line",
                        "Ф50к; Ф37Ю",
                        "electric mains",
                        "Ф33ц",
                        "3P+N",
                        "Ф27ц",
                        "Ф9Т",
                        "Ф9ю",
                        "car",
                        "50 kVA",
                        "sev_1011",
                        "Fee",
                        "portal",
                        "22.08 kW",
                        "time_limit",
                        "15",
                        "10",
                        "cee_17_blue;cee_7_4",
                        "max 6A",
                        "free",
                        "Zesco",
                        "50kw",
                        "Ф52к",
                        "reservation",
                    ),
                "water_point" to
                    listOf(
                        "yes",
                        "no",
                        "operational",
                        "unknown",
                        "non operational",
                        "customers",
                        "tap",
                        "river",
                        "truck",
                        "unset",
                        "4",
                        "natural",
                        "https://turismodelasubbetica.es/cabra/agendas/autocaravanas",
                        "water",
                        "sanitary_dump_station",
                        "yes (during opening times)",
                        "asphalt",
                        "possible",
                        "gillnet",
                        "limited",
                        "nearby",
                        "Apr-Oct",
                        "Fee includes all facilities. Payment terminal at the toiliets",
                        "separate",
                        "intermittant",
                        "Non-Potable",
                        "nn",
                        "n'",
                        "water plant",
                        "gate",
                        "tank",
                        "customer",
                        "valve",
                        "remote",
                        "1",
                        "non-drinking",
                        "1 EUR/100 liter",
                    ),
                "drinking_water" to
                    listOf(
                        "yes",
                        "no",
                        "conditional",
                        "untreated",
                        "unknown",
                        "seasonal",
                        "treated",
                        "unspecified",
                        "boil",
                        "fountain",
                        "mineral",
                        "unwatched",
                        "Tubewell (private)",
                        "conditional;untreated",
                        "pump",
                        "rainwater_tank",
                        "legal:no",
                        "yes;used",
                        "Tubewell (Shared)",
                        "?",
                        "-1",
                        "N/A",
                        "nearby",
                        "unsigned",
                        "separate",
                        "informal",
                        "not_surveyed_spring",
                        "conditonal",
                        "unsafe",
                        "refill",
                        "bubbler",
                        "legal=no",
                        "stream",
                        "reservoir",
                        "water_tap",
                        "yes;no",
                        "legal",
                        "well",
                        "uncontrolled",
                        "*",
                        "grey_water",
                        "limited",
                        "Tubewell (Shared))",
                        "a la main",
                        "bottle_refill",
                        "unsure",
                        "安農溪分洪堰水門",
                        "catched_spring",
                        "alkaline",
                        "customers",
                        "free",
                        "Eau potable",
                        "maybe",
                        "unknow",
                        "Esri World Imagery",
                        "grade4",
                        "draught",
                        "f",
                        "1",
                        "meter",
                        "bubb",
                        "yes/no",
                        "Fuente Alta (1 min)",
                        "uncontrolled_water",
                        "manantial",
                        "driveway",
                        "outdoor",
                        "手水処",
                        "historic",
                        "false;true",
                        "Barranco Piedra Partida (10 min)",
                        "treating_needed",
                        "probably",
                        "közkút",
                        "indefined",
                        "refill=*",
                        "instead",
                        "Fuente Encañada (10 min)",
                        "separated",
                        "borehole",
                        "toret",
                        "not_surveyed",
                        "access:customers",
                        "non contrôlée",
                        "yes;seasonal",
                        "fixme",
                        "Tubewell (Public)",
                        "bottled_water",
                        "deep_well",
                        "survey",
                        "Untreated",
                        "Barranco del Aceral (20 min)",
                        "recycled",
                        "served",
                        "inaccessible",
                        "contitional",
                        "water",
                        "no control",
                        "community",
                        "تكنولوجيا عالم المياه",
                    ),
                "sanitary_dump_station" to
                    listOf(
                        "yes",
                        "no",
                        "customers",
                        "public",
                        "unknown",
                        "grey_water",
                        "separate",
                        "yno",
                        "grey_water=yes",
                        "sanitary_dump_station",
                        "separated",
                        "np",
                        "Tampere",
                        "Apr-Oct",
                        "no;yes",
                        "extern",
                        "office",
                        "yes (during opening times)",
                        "parking_lot",
                        "sidewalk",
                        "seasonal",
                        "u",
                        "#",
                        "planned",
                        "black_water",
                        "bilge_water",
                        "yes;no",
                        "harbour_office",
                        "chemical_toilets",
                        "toilet",
                        "chemical_toilet=yes",
                    ),
                "sanitary_dump_station:grey_water" to
                    listOf(
                        "yes",
                        "no",
                        "designated",
                        "customers",
                        "9.60 EUR",
                        "Aire de Camping Cars Colpo",
                        "service",
                        "Aire de la ferme de la baie",
                        "possible but not at ground level",
                        "Camping Charolles Aire Camping Car",
                        "railway",
                        "17 EUR/24 hours",
                        "https://furgoneteate.com/area-de-autocaravanas-de-castro-de-rei/",
                        "https://www.lorientbretagnesudtourisme.fr/fr/fiche/" +
                            "aire-de-services-de-lanveur-languidic_TFOGAIRELANVEUR/",
                        "only",
                        "harbour",
                        "unknown",
                        "Apr-Oct",
                        "check exacpt position",
                        "gate",
                        "n",
                        "es",
                    ),
                "sanitary_dump_station:chemical_toilet" to
                    listOf(
                        "yes",
                        "no",
                        "restrictions",
                        "village",
                        "y",
                        "water_point",
                        "designated",
                        "disabled",
                        "+33 03 22 51 44 42",
                        "only",
                        "customers",
                        "Aire pour camping-cars Peyragudes",
                        "File:Camping-Car Park Mèze service area.jpg",
                        "grass",
                        "coutryside",
                        "summer",
                        "Stellplatz \"Premium\" with wellness, bread, etc 60 EUR/2 pax",
                    ),
                "seasonal" to
                    listOf(
                        "yes",
                        "no",
                        "wet_season",
                        "winter",
                        "summer",
                        "dry_season",
                        "spring;summer;autumn",
                        "spring",
                        "summer;autumn",
                        "no_snow",
                        "spring;summer",
                        "summer/autumn",
                        "spring/summer/autumn",
                        "christmas",
                        "winter;wet season;dry season",
                        "autumn",
                        "yes @ Jul 11",
                        "spring;summer;fall",
                        "spring-summer",
                        "autumn/winter/spring",
                        "wet",
                        "spring/summer",
                        "*",
                        "winter;summer",
                        "winter;spring",
                        "autumn;winter;spring",
                        "Apr-Oct",
                        "3",
                        "autumn;winter",
                        "spring;autumn",
                        "frost-free_period",
                        "spring, summer, fall",
                        "autumn;spring;summer",
                        "June-Aug",
                        "summer;spring;fall",
                        "Winter",
                        "all",
                        "Esri",
                        "yearlong",
                        "spring;autumn;winter",
                        "spring;summer;autum",
                        "-Winter",
                        "April-October",
                        "No winter maintenance",
                        "winter=no",
                        "summer;winter",
                        "summer; autumn",
                        "spring-autumn",
                        "summer;spring",
                        "dry_weather",
                        "dry weather only",
                        "Apr 15 - Oct 15",
                        "winter;dry_season",
                        "summer+",
                        "dry",
                        "spring; summer; fall",
                        "1",
                        "early April through September",
                        "Mar16-Nov14",
                        "spring; summer; autumn",
                        "track",
                        "wet_season;dry_season;winter;autumn;summer",
                        "hot_season",
                        "unknown",
                        "grade5",
                        "typhoon",
                        "monsoon",
                        "heavy_rain",
                        "spring-fall",
                        "on",
                        "Summer",
                        "path",
                        "spring;summer;half authum",
                        "winter;wet_season",
                        "pa",
                        "spring;summer;autumn;winter",
                        "Jun-Aug",
                        "spring, summer",
                        "spring;summer;automn",
                        "snow",
                        "spring,summer,autumn",
                        "May-Oct",
                        "stream",
                        "winter/spring",
                        "residential",
                        "4",
                        "July",
                        "opening_hours",
                        "autum;winter",
                        "summer;fall;spring",
                        "halloween",
                        "BRG_MAPATHON_2020",
                        "winter;spring;summer;autumn",
                        "frost-free",
                        "dry_season;May- November",
                        "spring - autumn",
                        "spring/summer/fall",
                        "winter;autumn;spring",
                        "yes;winter;cold_season",
                        "May-Sep",
                    ),
                "maxlength" to
                    listOf(
                        "10",
                        "12",
                        "65'",
                        "34.5",
                        "6",
                        "12.40",
                        "8",
                        "9",
                        "15",
                        "15.00",
                        "11",
                        "7",
                        "6.5",
                        "9.5",
                        "5",
                        "none",
                        "30'",
                        "55 ft",
                        "12.0",
                        "25",
                        "14",
                        "20",
                        "7.5",
                        "28'6\"",
                        "40'",
                        "24'0\"",
                        "55'",
                        "12.5",
                        "18.7",
                        "13",
                        "45'",
                        "55'0\"",
                        "35'0\"",
                        "26'",
                        "50'",
                        "21.95",
                        "12.6",
                        "16.7",
                        "21",
                        "39",
                        "5.5",
                        "80'",
                        "18",
                        "45",
                        "40",
                        "9.9",
                        "25'",
                        "26",
                        "10 m",
                        "22",
                        "30",
                        "35'",
                        "19",
                        "60'",
                        "28",
                        "80'0\"",
                        "23",
                        "10.6",
                        "21'",
                        "20'",
                        "29",
                        "27",
                        "110",
                        "16",
                        "10.4",
                        "24",
                        "13.4112",
                        "31",
                        "16.5",
                        "unknown",
                        "38.5",
                        "150'0\"",
                        "35",
                        "100'0\"",
                        "190",
                        "15.7",
                        "46'",
                        "32",
                        "50 ft",
                        "43",
                        "3",
                        "26'0\"",
                        "38.7",
                        "5.00",
                        "13.5",
                        "42",
                        "2",
                        "8.5",
                        "4.5",
                        "46",
                        "36",
                        "34",
                        "30'0\"",
                        "41",
                        "44",
                        "8.0",
                        "5.8",
                        "200",
                        "33",
                        "61'6\"",
                    ),
                "fee" to
                    listOf(
                        "no",
                        "yes",
                        "R.E.O.M. redevance producteur payeur par habitant",
                        "conditional",
                        "donation",
                        "08:00-20:00",
                        "interval",
                        "varies",
                        "Mo-Fr 09:00-18:00",
                        "unknown",
                        "Mo-Sa 09:00-23:00",
                        "Mo-Fr 09:00-17:00",
                        "Mo-Sa 09:00-19:00",
                        "some",
                        "Mo-Th 10:00-18:00,Vr 10:00-21:00,Sa 10:00-17:00",
                        "Mo-Fr 07:00-16:00",
                        "Mo-Fr 07:30-18:00;Sa 07:30-13:00",
                        "Mo-Fr 09:00-18:00,Sa 08:00-14:00",
                        "Mo-Fr 07:00-16:00; PH off",
                        "07:00-19:00",
                        "15 minutes @ 11000 JPY;20 minutes @ 16000 JPY;30 minutes @ 21000 JPY;45 minutes @ 31000 JPY;" +
                            "60 minutes @ 41000 JPY;90 minutes @ 15000 JPY;120 minutes @ 28000 JPY",
                        "Subsidiada",
                        "Internacional",
                        "Private",
                        "private",
                        "Mo-Fr 08:00-18:00",
                        "Mo-Fr 08:00-20:00",
                        "Mo-Fr 08:00-20:00; Sa 08:00-15:00",
                        "Mo-Fr 07:00-20:00,Sa 07:00-14:00",
                        "3",
                        "Mo-Sa 09:30-17:30",
                        "Mo-Sa 09:00-20:00",
                        "Mo-Sa 09:00-17:00",
                        "1.00 CNY",
                        "Mo-Sa 08:00-12:30,14:30-20:00; PH no",
                        "09:00-18:00",
                        "Mo-Su 07:00-17:00",
                        "Mo-Fr 08:00-17:00",
                        "Mo-Sa 08:00-13:00, 17:00-20:00",
                        "24/7",
                        "2100",
                        "Mo-Su 09:00-19:00",
                        "2",
                        "mo-fr 8:00-17:00",
                        "permit",
                        "00:00",
                        "30",
                        "Mo-Sa 09:00-18:00",
                        "Mo-Fr 08:00-19:00",
                        "Mo-Sa 10:00-20:00",
                        "500",
                        "06:00-20:00",
                        "5",
                        "07:30-17:00",
                        "1850",
                        "200",
                        "08:00-19:00",
                        "ATM",
                        "Mo-Fr 09:00-01:00; Sa 09:00-13:00",
                        "10:00-18:00",
                        "Mo-Sa 08:00-19:00",
                        "Mo-Fr",
                        "10",
                        "Discover Pass",
                        "Mo-Sa 08:00-18:00",
                        "Mo-Fr 08:00-18:00; Sa 08:00-12:00",
                        "Mo-Fr 08:00-16:00",
                        "08:00-22:00",
                        "Mo-Fr 07:00-18:00",
                        "Jun-Aug Mo-Fr 09:00-20:00; Sep-May Mo-Fr 09:00-18:00",
                        "08:00-18:00",
                        "40",
                        "Mo-Sa 07:00-19:00",
                        "purchase",
                        "Mo-Fr 09:00-18:00; PH off",
                        "1 GBP",
                        "Permit Only",
                        "50",
                        "2.5",
                        "Mo-Th 09:00-16:00,Fr 09:00-13:00",
                        "1.00",
                        "yes @ ( > 4 hours )",
                        "toll",
                        "voluntary",
                        "20",
                        "Mo-Sa 09:00-12:00",
                        "100",
                        "Bancolombia",
                        "Mo-Su 08:00-20:00",
                        "09:00-16:00",
                        "seasonal",
                        "Parking Permit Required",
                        "300",
                        "Bankomat",
                        "blue_zone",
                        "Resident",
                        "Mo-Fr 07:00-17:00",
                        "Mo-Fr 07:00-19:00",
                        "Privat",
                        "0.5",
                    ),
                "charge" to
                    listOf(
                        "2.00 CNY",
                        "2.7 EUR/hour",
                        "1.00 CNY",
                        "88 RUB",
                        "15 EUR/year",
                        "1 EUR",
                        "0.50 EUR",
                        "2 CNY",
                        "1.50 EUR/hour",
                        "20 CZK/hour",
                        "14",
                        "8 HKD",
                        "210 JPY",
                        "5 EUR",
                        "5",
                        "0",
                        "￥2",
                        "1.00 EUR/hour",
                        "10 EUR",
                        "1 GEL",
                        "2 EUR/hour",
                        "2 EUR",
                        "10",
                        "1 CNY",
                        "3 EUR",
                        "3 EUR/hour",
                        "1 EUR/hour",
                        "5 USD",
                        "1.00 EUR/h @ (08:00-20:00)",
                        "30 CZK/hour",
                        "15 EUR",
                        "50 CZK/hour",
                        "50 HKD",
                        "10 USD",
                        "10 CZK/hour",
                        "10 CZK/hour;40 CZK/day",
                        "6 EUR",
                        "0.5 EUR",
                        "8 EUR",
                        "3.45 CAD",
                        "12 EUR",
                        "1.30 PEN",
                        "0.363 EUR/kWh",
                        "0.60 EUR/hour",
                        "1.00~2.00 CNY",
                        "4 EUR",
                        "200 XOF",
                        "2.50 USD",
                        "43 RUB",
                        "50 HUF/minute",
                        "0.50 EUR/hour",
                        "yes",
                        "1.00 USD/hour",
                        "20 USD",
                        "1.00 EUR",
                        "2.40 USD/hour",
                        "0.80 EUR/hour",
                        "0.60 AZN",
                        "20 EUR",
                        "7 EUR",
                        "3.00 CNY",
                        "5 EUR/day",
                        "100 JPY",
                        "50 EUR",
                        "1-2 CNY",
                        "2 USD",
                        "100 CZK",
                        "¥2",
                        "2.25 USD",
                        "3.75 CAD",
                        "10000 VND",
                        "0.31 EUR/kWh",
                        "1 CHF",
                        "35 RUB",
                        "4 EUR/hour",
                        "4.00 CAD",
                        "15 USD",
                        "1.0 CNY",
                        "2.00 EUR",
                        "1.80 EUR/hour",
                        "40 CZK/hour",
                        "0.58 EUR/kWh",
                        "6000 VND",
                        "2.00 EUR/hour",
                        "2 PLN",
                        "43 HKD",
                        "100 JPY / 24 hours",
                        "0.50 USD",
                        "9000 VND/battery",
                        "0.45 USD / kWh",
                        "3 USD",
                        "0.60 EUR",
                        "0.56 EUR/hour",
                        "1 USD",
                        "1.20 EUR/hour",
                        "300 XOF",
                        "1.50 CNY",
                        "4.50 EUR/hour",
                        "6 EUR/person; 3 EUR/child; 3.5 EUR/person/max 3 stops; 1.5 EUR/child/max 3 stops; " +
                            "9 EUR/family",
                        "15",
                    ),
            )
    }

    @Test
    fun seasonStateAtEvaluatesHemispheresMonthsRangesAndAmbiguousTags() {
        val jan = LocalDate(2026, 1, 15)
        val jul = LocalDate(2026, 7, 15)

        // Northern hemisphere (default / Ulm lat 48.4)
        assertEquals(SeasonState.OutOfSeason, seasonStateAt("summer", jan, 48.4))
        assertEquals(SeasonState.InSeason, seasonStateAt("summer", jul, 48.4))
        assertEquals(SeasonState.InSeason, seasonStateAt("winter", jan, 48.4))
        assertEquals(SeasonState.OutOfSeason, seasonStateAt("winter", jul, 48.4))
        assertEquals(SeasonState.OutOfSeason, seasonStateAt("Apr-Oct", jan, 48.4))
        assertEquals(SeasonState.InSeason, seasonStateAt("Apr-Oct", jul, 48.4))
        assertEquals(SeasonState.InSeason, seasonStateAt("Nov-Mar", jan, 48.4))
        assertEquals(SeasonState.OutOfSeason, seasonStateAt("Nov-Mar", jul, 48.4))
        assertEquals(SeasonState.InSeason, seasonStateAt("Apr 15-Oct 15", LocalDate(2026, 5, 1), 48.4))
        assertEquals(SeasonState.OutOfSeason, seasonStateAt("Apr 15-Oct 15", LocalDate(2026, 4, 10), 48.4))
        assertEquals(SeasonState.InSeason, seasonStateAt("spring/summer", LocalDate(2026, 4, 1), 48.4))
        assertEquals(SeasonState.InSeason, seasonStateAt("spring-autumn", LocalDate(2026, 10, 15), 48.4))
        assertEquals(SeasonState.OutOfSeason, seasonStateAt("spring-autumn", jan, 48.4))
        assertEquals(SeasonState.OpenAllYear, seasonStateAt("no", jan, 48.4))
        assertEquals(SeasonState.OpenAllYear, seasonStateAt("yearlong", jan, 48.4))
        assertEquals(SeasonState.Unknown, seasonStateAt("yes", jan, 48.4))
        assertEquals(SeasonState.Unknown, seasonStateAt(null, jan, 48.4))

        // Southern hemisphere (Sydney lat -33.86): summer is Dec-Feb, winter is Jun-Aug.
        assertEquals(SeasonState.InSeason, seasonStateAt("summer", jan, -33.86))
        assertEquals(SeasonState.OutOfSeason, seasonStateAt("summer", jul, -33.86))
        assertEquals(SeasonState.OutOfSeason, seasonStateAt("winter", jan, -33.86))
        assertEquals(SeasonState.InSeason, seasonStateAt("winter", jul, -33.86))
    }

    @Test
    fun isOvernightOpenOrInSeasonChecksHoursSeasonAndTimezone() {
        val berlin = GeoPoint(52.52, 13.40)
        // 2026-01-12 is a Monday. 14:00 CET = 13:00 UTC; 21:00 CET = 20:00 UTC.
        val mondayAfternoon = PlaceClock(LocalDateTime(2026, 1, 12, 13, 0).toInstant(TimeZone.UTC), TimeZone.UTC)
        val mondayNight = PlaceClock(LocalDateTime(2026, 1, 12, 20, 0).toInstant(TimeZone.UTC), TimeZone.UTC)
        val julyAfternoon = PlaceClock(LocalDateTime(2026, 7, 15, 12, 0).toInstant(TimeZone.UTC), TimeZone.UTC)

        // Open weekday afternoon vs closed at night.
        assertTrue(isOvernightOpenOrInSeason("Mo-Fr 08:00-18:00", null, berlin, mondayAfternoon))
        assertFalse(isOvernightOpenOrInSeason("Mo-Fr 08:00-18:00", null, berlin, mondayNight))

        // 24/7 opening_hours still excluded when seasonal=summer in January.
        assertFalse(isOvernightOpenOrInSeason("24/7", "summer", berlin, mondayAfternoon))
        assertTrue(isOvernightOpenOrInSeason("24/7", "summer", berlin, julyAfternoon))

        // Seasonal Apr-Oct without opening_hours is closed in winter and open in summer.
        assertFalse(isOvernightOpenOrInSeason(null, "Apr-Oct", berlin, mondayAfternoon))
        assertTrue(isOvernightOpenOrInSeason(null, "Apr-Oct", berlin, julyAfternoon))

        // Unknown hours/season or bare seasonal=yes does not claim to be open now.
        assertFalse(isOvernightOpenOrInSeason(null, null, berlin, mondayAfternoon))
        assertFalse(isOvernightOpenOrInSeason(null, "yes", berlin, mondayAfternoon))

        // Non-blank opening_hours that cannot be parsed or evaluates to Unknown must NOT count as open even if seasonal fits.
        assertFalse(isOvernightOpenOrInSeason("by appointment", "no", berlin, mondayAfternoon))
        assertFalse(isOvernightOpenOrInSeason("closed for renovation", "Apr-Oct", berlin, julyAfternoon))
        assertFalse(isOvernightOpenOrInSeason("sunrise-sunset", "no", berlin, mondayNight))

        // Explicit Open opening_hours stays open even with seasonal=yes.
        assertTrue(isOvernightOpenOrInSeason("24/7", "yes", berlin, mondayAfternoon))

        // Seasonal exclusions (Apr-Oct; Aug off) and named seasons without latitude.
        assertEquals(SeasonState.OutOfSeason, seasonStateAt("Apr-Oct; Aug off", LocalDate(2026, 8, 15), 48.4))
        assertEquals(SeasonState.InSeason, seasonStateAt("Apr-Oct; Aug off", LocalDate(2026, 7, 15), 48.4))
        assertEquals(SeasonState.OutOfSeason, seasonStateAt("Apr-Oct; Aug closed", LocalDate(2026, 8, 15), 48.4))
        assertEquals(SeasonState.Unknown, seasonStateAt("summer", LocalDate(2026, 7, 15), null))
        assertEquals(SeasonState.Unknown, seasonStateAt("winter", LocalDate(2026, 1, 15), Double.NaN))
        assertEquals(SeasonState.InSeason, seasonStateAt("Apr-Oct", LocalDate(2026, 7, 15), null))

        // Unreadable seasonal exclusions containing off/closed must never fall through to InSeason.
        assertEquals(SeasonState.Unknown, seasonStateAt("summer; Aug off", LocalDate(2026, 7, 15), 48.4))
        assertEquals(SeasonState.Unknown, seasonStateAt("summer; Aug off", LocalDate(2026, 8, 15), 48.4))
        assertEquals(SeasonState.OutOfSeason, seasonStateAt("Apr-Oct, Aug off", LocalDate(2026, 8, 15), 48.4))
        assertEquals(SeasonState.OutOfSeason, seasonStateAt("Apr-Oct, Aug off", LocalDate(2026, 7, 15), 48.4))
        assertEquals(SeasonState.Unknown, seasonStateAt("no; Aug off", LocalDate(2026, 7, 15), 48.4))
        assertEquals(SeasonState.Unknown, seasonStateAt("Apr-Oct; 2026 Aug off", LocalDate(2026, 8, 15), 48.4))
        assertFalse(isOvernightOpenOrInSeason(null, "summer; Aug off", berlin, julyAfternoon))
        assertFalse(
            isOvernightOpenOrInSeason(
                null,
                "Apr-Oct, Aug off",
                berlin,
                LocalDateTime(2026, 8, 15, 12, 0).let {
                    PlaceClock(it.toInstant(TimeZone.UTC), TimeZone.UTC)
                },
            ),
        )
    }

    @Test
    fun powerSupplyAcceptsOnlyYesSocketTypesAndAmountsAcrossTaginfoTopValues() {
        val accepted =
            setOf(
                "yes",
                "Yes",
                "y",
                "true",
                "electricity",
                "power",
                "customers",
                "socket",
                "cee_17_blue",
                "nema_5_15",
                "cee_7_3",
                "cee_7_4",
                "cee_7_5",
                "USB-A",
                "nema_14_50",
                "30; 20",
                "bs_1363",
                "cee_17_blue;cee_17_red",
                "as3112",
                "220V",
                "cee_17_red",
                "USB",
                "3",
                "usb",
                "20;30;50",
                "2",
                "30; 50; 20",
                "schuko",
                "as_3112",
                "20",
                "cee_red_63a",
                "50; 30; 20",
                "20; 30; 50",
                "575 kW",
                "cee_blue",
                "cee_17_blue;cee_7_5",
                "as3123_5pin",
                "4xschuko;1xcceblue",
                "400 kW",
                "type;cee_17_red",
                "110V",
                "22 kW",
                "12",
                "cee_17_blue;sev_1011",
                "5-15R",
                "yes;cee_17_blue",
                "yes;sites_1_to_20_only",
                "30; 50",
                "nema_5_20",
                "nema_5_30",
                "cee_17_blue;schuko",
                "60kW",
                "cee_7_1;cee_7_3",
                "220",
                "50",
                "50 kVA",
                "sev_1011",
                "22.08 kW",
                "15",
                "10",
                "cee_17_blue;cee_7_4",
                "max 6A",
                "50kw",
            )
        val extraRejected =
            listOf(
                "private",
                "broken",
                "disused",
                "out_of_order",
                "unavailable",
                "not_available",
                "disabled",
                "off",
            )
        val allCases = TAGINFO_TOP_100.getValue("power_supply").distinct() + extraRejected
        for (value in allCases) {
            val details = OsmDetails.from(mapOf("tourism" to "caravan_site", "power_supply" to value))
            val hasPower = details?.hasPowerSupply == true
            val expected = value in accepted
            assertEquals(expected, hasPower, "power_supply=$value -> powerSupply=${details?.powerSupply}")
            if (!expected && value !in setOf("no", "false", "0")) {
                assertNull(details?.powerSupply, "power_supply=$value should not format as ${details?.powerSupply}")
            }
        }
    }

    @Test
    fun overnightFiltersMatchFreePowerWaterDumpOpenNowAndNoCampsites() {
        val winterClock = PlaceClock(LocalDateTime(2026, 1, 12, 13, 0).toInstant(TimeZone.UTC), TimeZone.UTC)
        val freeSite =
            SearchResult(
                place =
                    PlaceRef(
                        uri = "osm:node/9101",
                        name = "Free Stellplatz",
                        point = ulm,
                        osm = OsmId(OsmType.Node, 9101),
                        source = PlaceSource.Map,
                        category = "Caravan site",
                        facts =
                            mapOf(
                                "tourism" to "caravan_site",
                                "fee" to "no",
                                "power_supply" to "yes",
                                "water_point" to "yes",
                                "sanitary_dump_station" to "yes",
                                "opening_hours" to "24/7",
                            ),
                    ),
                kind = PlaceKind.CaravanSite,
                osmDetails =
                    OsmDetails.from(
                        mapOf(
                            "tourism" to "caravan_site",
                            "fee" to "no",
                            "power_supply" to "yes",
                            "water_point" to "yes",
                            "sanitary_dump_station" to "yes",
                            "opening_hours" to "24/7",
                        ),
                    ),
            )
        val paidSummerCampsite =
            SearchResult(
                place =
                    PlaceRef(
                        uri = "osm:node/9102",
                        name = "Summer Camp",
                        point = ulm,
                        osm = OsmId(OsmType.Node, 9102),
                        source = PlaceSource.Map,
                        category = "Campsite",
                        facts =
                            mapOf(
                                "tourism" to "camp_site",
                                "fee" to "yes",
                                "power_supply" to "yes",
                                "water_point" to "no",
                                "sanitary_dump_station" to "no",
                                "seasonal" to "summer",
                            ),
                    ),
                kind = PlaceKind.CampSite,
                osmDetails =
                    OsmDetails.from(
                        mapOf(
                            "tourism" to "camp_site",
                            "fee" to "yes",
                            "power_supply" to "yes",
                            "water_point" to "no",
                            "sanitary_dump_station" to "no",
                            "seasonal" to "summer",
                        ),
                    ),
            )
        val untaggedParking =
            SearchResult(
                place =
                    PlaceRef(
                        uri = "osm:node/9103",
                        name = "Parkplatz",
                        point = ulm,
                        osm = OsmId(OsmType.Node, 9103),
                        source = PlaceSource.Map,
                        category = "Parking",
                        facts = mapOf("amenity" to "parking", "motorhome" to "yes"),
                    ),
                kind = PlaceKind.Parking,
            )
        val standaloneWater =
            SearchResult(
                place =
                    PlaceRef(
                        uri = "osm:node/9104",
                        name = "Wasserstelle",
                        point = ulm,
                        osm = OsmId(OsmType.Node, 9104),
                        source = PlaceSource.Map,
                        category = "Water",
                        facts = mapOf("amenity" to "water_point"),
                    ),
                kind = PlaceKind.Other,
            )
        val closedWater =
            standaloneWater.copy(
                place =
                    standaloneWater.place.copy(
                        uri = "osm:node/9105",
                        facts = mapOf("amenity" to "water_point", "water_point" to "no"),
                    ),
            )
        val standaloneDump =
            SearchResult(
                place =
                    PlaceRef(
                        uri = "osm:node/9106",
                        name = "Entsorgung",
                        point = ulm,
                        osm = OsmId(OsmType.Node, 9106),
                        source = PlaceSource.Map,
                        category = "Sanitary dump",
                        facts = mapOf("amenity" to "sanitary_dump_station"),
                    ),
                kind = PlaceKind.CaravanSite,
            )

        val all = listOf(freeSite, paidSummerCampsite, untaggedParking)
        assertEquals(listOf(freeSite), all.applyOvernightFilter(OvernightFilters(free = true), winterClock))
        assertEquals(listOf(freeSite, paidSummerCampsite), all.applyOvernightFilter(OvernightFilters(power = true), winterClock))
        assertEquals(
            listOf(freeSite, standaloneWater),
            (all + listOf(standaloneWater, closedWater)).applyOvernightFilter(OvernightFilters(water = true), winterClock),
        )
        assertEquals(
            listOf(freeSite, standaloneDump),
            (all + standaloneDump).applyOvernightFilter(OvernightFilters(dump = true), winterClock),
        )
        assertEquals(listOf(freeSite), all.applyOvernightFilter(OvernightFilters(water = true), winterClock))
        assertEquals(listOf(freeSite), all.applyOvernightFilter(OvernightFilters(dump = true), winterClock))
        assertEquals(listOf(freeSite), all.applyOvernightFilter(OvernightFilters(openNow = true), winterClock))
        assertEquals(
            listOf(freeSite, untaggedParking),
            all.applyOvernightFilter(OvernightFilters(noCampsites = true), winterClock),
        )
        assertEquals(
            listOf(freeSite),
            all.applyOvernightFilter(
                OvernightFilters(free = true, power = true, water = true, dump = true, openNow = true, noCampsites = true),
                winterClock,
            ),
        )
    }

    private fun overnightSite(
        id: Long,
        facts: Map<String, String>,
    ): SearchResult {
        val all = mapOf("tourism" to "camp_site") + facts
        return SearchResult(
            place =
                PlaceRef(
                    uri = "osm:node/$id",
                    name = "Site $id",
                    point = ulm,
                    osm = OsmId(OsmType.Node, id),
                    source = PlaceSource.Map,
                    category = "Campsite",
                    facts = all,
                ),
            kind = PlaceKind.CampSite,
            osmDetails = OsmDetails.from(all),
        )
    }

    @Test
    fun overnightFiltersMatchToiletsShowersDogsAndOpenAllYear() {
        val summerClock = PlaceClock(LocalDateTime(2026, 7, 12, 13, 0).toInstant(TimeZone.UTC), TimeZone.UTC)
        val full = overnightSite(9201, mapOf("toilets" to "yes", "shower" to "hot", "dog" to "leashed", "seasonal" to "no"))
        val customers = overnightSite(9202, mapOf("toilets" to "customers", "shower" to "customers", "dog" to "yes"))
        val noneOfThem = overnightSite(9203, mapOf("toilets" to "no", "shower" to "no", "dog" to "no", "seasonal" to "summer"))
        val terraceDogs = overnightSite(9204, mapOf("dog" to "outside", "opening_hours" to "24/7"))
        val seasonalAllDay = overnightSite(9205, mapOf("seasonal" to "yes", "opening_hours" to "24/7"))
        val silent = overnightSite(9206, emptyMap())
        val unknownSeasonAllDay = overnightSite(9207, mapOf("seasonal" to "unknown", "opening_hours" to "24/7"))
        val all = listOf(full, customers, noneOfThem, terraceDogs, seasonalAllDay, silent, unknownSeasonAllDay)

        assertEquals(listOf(full, customers), all.applyOvernightFilter(OvernightFilters(toilets = true), summerClock))
        assertEquals(listOf(full, customers), all.applyOvernightFilter(OvernightFilters(showers = true), summerClock))
        // "outside" is a café's terrace: no pitch for a dog.
        assertEquals(listOf(full, customers), all.applyOvernightFilter(OvernightFilters(dogs = true), summerClock))
        // seasonal=no, or 24/7 with no season; a season (even a 24/7 one) and silence are not the whole year.
        assertEquals(
            listOf(full, terraceDogs, unknownSeasonAllDay),
            all.applyOvernightFilter(OvernightFilters(allYear = true), summerClock),
        )
        assertEquals(
            listOf(full),
            all.applyOvernightFilter(OvernightFilters(toilets = true, showers = true, dogs = true, allYear = true), summerClock),
        )
        assertEquals(
            "Toilets · Showers · Dogs allowed · Open all year",
            OvernightFilters(toilets = true, showers = true, dogs = true, allYear = true).summaryLabel(),
        )
    }

    @Test
    fun toiletsShowersAndDogsReadAsPlacePageLines() {
        fun d(vararg facts: Pair<String, String>) = assertNotNull(OsmDetails.from(mapOf(*facts)))
        assertEquals("Toilets", d("toilets" to "yes").toilets)
        assertEquals("Toilets (customers)", d("toilets" to "customers").toilets)
        assertEquals("No toilets", d("toilets" to "no").toilets)
        assertEquals("Hot showers", d("shower" to "hot").shower)
        assertEquals("Cold showers", d("shower" to "Cold").shower)
        assertEquals("Showers", d("shower" to "yes").shower)
        assertEquals("No showers", d("shower" to "no").shower)
        assertEquals("Dogs allowed", d("dog" to "yes").dogs)
        assertEquals("Dogs on a lead", d("dog" to "leashed").dogs)
        assertEquals("Dogs outside only", d("dog" to "outside").dogs)
        assertEquals("No dogs", d("dog" to "no").dogs)
        // A value the app cannot read says nothing rather than a guess.
        assertNull(OsmDetails.from(mapOf("toilets" to "chemical", "shower" to "fee", "dog" to "maybe")))
        for (key in listOf("toilets", "shower", "dog")) {
            assertTrue(key in OsmDetails.KEYS, "$key not kept for offline areas")
            assertTrue(key in MOTORHOME_LAYER_FACT_KEYS, "$key not asked by the Motorhomes layer")
            assertTrue("\"$key\"" in overpassCategoryQuery(assertNotNull(searchCategoryOf("Stellplatz")), view, ulm), "$key not asked")
        }
    }

    @Test
    fun openAllYearTakesEverySeasonalValueThePlacePageReadsAsAllYear() {
        // The filter and the place page's "Open all year" line read one set of values.
        for (value in listOf("no", "year_round", "year-round", "all_year", "always", "Yearlong")) {
            assertTrue(isOpenAllYear(hours = null, seasonal = value), value)
            assertEquals("Open all year", OsmDetails.from(mapOf("tourism" to "camp_site", "seasonal" to value))?.season, value)
        }
        assertEquals(false, isOpenAllYear(hours = "24/7", seasonal = "summer"))
    }

    @Test
    fun aPlainToiletsShowersOrDogsLineIsLeftOutWhereItOnlyRepeatsTheKindOfPlace() {
        assertNull(OsmDetails.from(mapOf("amenity" to "toilets", "toilets" to "yes"))?.toilets)
        assertNull(OsmDetails.from(mapOf("amenity" to "shower", "shower" to "yes"))?.shower)
        assertNull(OsmDetails.from(mapOf("leisure" to "dog_park", "dog" to "yes"))?.dogs)
        // A line that adds something stays.
        assertEquals("Toilets (customers)", OsmDetails.from(mapOf("amenity" to "toilets", "toilets" to "customers"))?.toilets)
        assertEquals("Hot showers", OsmDetails.from(mapOf("amenity" to "shower", "shower" to "hot"))?.shower)
        assertEquals("Dogs on a lead", OsmDetails.from(mapOf("leisure" to "dog_park", "dog" to "leashed"))?.dogs)
        // On a campsite the plain line is news.
        assertEquals("Toilets", OsmDetails.from(mapOf("tourism" to "camp_site", "toilets" to "yes"))?.toilets)
    }

    @Test
    fun laundryFilterKeepsSitesWithAWashingMachineOrALaundry() {
        val machine = overnightSite(9301, mapOf("washing_machine" to "yes"))
        val machineForAFee = overnightSite(9302, mapOf("washing_machine" to "yes;fee"))
        val twoMachines = overnightSite(9303, mapOf("washing_machine" to "2"))
        val laundry = overnightSite(9304, mapOf("laundry" to "self_service"))
        val customers = overnightSite(9305, mapOf("washing_machine" to "customers"))
        val machineNoLaundry = overnightSite(9306, mapOf("washing_machine" to "yes", "laundry" to "no"))
        val none = overnightSite(9307, mapOf("washing_machine" to "no"))
        val sink = overnightSite(9308, mapOf("laundry" to "sink"))
        val silent = overnightSite(9309, emptyMap())
        val all = listOf(machine, machineForAFee, twoMachines, laundry, customers, machineNoLaundry, none, sink, silent)

        assertEquals(
            listOf(machine, machineForAFee, twoMachines, laundry, customers, machineNoLaundry),
            all.applyOvernightFilter(OvernightFilters(laundry = true)),
        )
        assertEquals("Showers · Laundry", OvernightFilters(showers = true, laundry = true).summaryLabel())
        // Stay spots say nothing of a laundry: none is asked under the filter.
        assertFalse(OvernightFilters(laundry = true).canListStaySpot)
    }

    @Test
    fun washingMachineAndLaundryReadAsOnePlacePageLine() {
        fun line(vararg facts: Pair<String, String>) = OsmDetails.from(mapOf("tourism" to "camp_site") + facts)?.laundry
        assertEquals("Washing machine", line("washing_machine" to "yes"))
        assertEquals("Washing machine", line("washing_machine" to "Seasonal"))
        assertEquals("Washing machine", line("washing_machine" to "3"))
        assertEquals("Washing machine (customers)", line("washing_machine" to "customers"))
        assertEquals("Laundry", line("laundry" to "yes"))
        assertEquals("Laundry", line("laundry" to "machine"))
        assertEquals("No laundry", line("washing_machine" to "no"))
        assertEquals("No laundry", line("laundry" to "no"))
        // The one that has a machine wins over the one that says no.
        assertEquals("Washing machine", line("washing_machine" to "yes", "laundry" to "no"))
        assertEquals("Laundry", line("washing_machine" to "no", "laundry" to "yes"))
        // A hand-wash sink or a value the app cannot read says nothing rather than a guess.
        assertNull(line("laundry" to "sink"))
        assertNull(line("washing_machine" to "maybe"))
        // On a launderette the line only repeats the kind.
        assertNull(OsmDetails.from(mapOf("shop" to "laundry", "laundry" to "yes", "washing_machine" to "yes"))?.laundry)
        for (key in listOf("washing_machine", "laundry")) {
            assertTrue(key in OsmDetails.KEYS, "$key not kept for offline areas")
            assertTrue(key in MOTORHOME_LAYER_FACT_KEYS, "$key not asked by the Motorhomes layer")
            assertTrue("\"$key\"" in overpassCategoryQuery(assertNotNull(searchCategoryOf("Stellplatz")), view, ulm), "$key not asked")
        }
        assertEquals(setOf("washing_machine", "laundry"), OvernightFilter.Laundry.factKeys)
    }

    @Test
    fun backcountryReadsAsPlacePageLineAndMatchesNatureFilter() {
        fun line(vararg facts: Pair<String, String>) = OsmDetails.from(mapOf("tourism" to "camp_site") + facts)?.backcountry
        assertEquals("Backcountry", line("backcountry" to "yes"))
        assertEquals("Backcountry", line("backcountry" to "designated"))
        assertNull(line("backcountry" to "no"))
        assertNull(line("backcountry" to "maybe"))

        val backcountrySite = overnightSite(9401, mapOf("tourism" to "camp_site", "backcountry" to "yes"))
        val notBackcountry = overnightSite(9402, mapOf("tourism" to "camp_site", "backcountry" to "no"))
        val silentSite = overnightSite(9403, mapOf("tourism" to "camp_site"))
        assertEquals(
            listOf(backcountrySite),
            listOf(backcountrySite, notBackcountry, silentSite).applyOvernightFilter(OvernightFilters(nature = true)),
        )
        assertTrue("backcountry" in OsmDetails.KEYS, "backcountry not kept for offline areas")
        assertTrue("backcountry" in MOTORHOME_LAYER_FACT_KEYS, "backcountry not asked by the Motorhomes layer")
        assertTrue(
            "\"backcountry\"" in overpassCategoryQuery(assertNotNull(searchCategoryOf("Stellplatz")), view, ulm),
            "backcountry not asked",
        )
        assertEquals(setOf("backcountry"), OvernightFilter.Nature.factKeys)
    }

    @Test
    fun semicolonDelimitedTourismCarriesMotorhomeFactsRowSummaryAndNoCampsitesRule() {
        val mixedFacts = mapOf("tourism" to "caravan_site;camp_site", "fee" to "no", "drinking_water" to "yes")
        assertTrue(isMotorhomeSite(mixedFacts))
        assertTrue(isMotorhomeSite(mapOf("tourism" to "caravan_site;camp_site", "fee" to "no")))
        assertTrue(isMotorhomePlace(osmCategory = "tourism/caravan_site;camp_site"))
        assertTrue(isMotorhomePlace(category = "tourism/caravan_site;camp_site"))
        assertEquals("Drinking water", OsmDetails.from(mixedFacts)?.waterPoint)
        val feeOnlyOsm = OsmDetails.from(mapOf("tourism" to "caravan_site;camp_site", "fee" to "no"))
        assertEquals(
            OvernightRowSummary(priceText = "Free", hasPower = false, hasWater = false, hasDump = false),
            overnightRowSummary(
                isOvernightPlace = isMotorhomePlace(facts = mapOf("tourism" to "caravan_site;camp_site", "fee" to "no")),
                isChargingStation = false,
                isFuelStation = false,
                osm = feeOnlyOsm,
            ),
        )

        val tokyoMixed =
            SearchRanking
                .rankWithMeta(
                    query = "RV",
                    area = SearchArea(GeoPoint(35.68, 139.76), zoom = 13.0, halfDiagonalMeters = 3_000.0),
                    photon = emptyList(),
                    pinakes = emptyList(),
                    offline =
                        listOf(
                            OfflinePlace(
                                name = "お台場RVキャンプ",
                                osm = OsmId(OsmType.Way, 9401),
                                key = "tourism",
                                value = "caravan_site;camp_site",
                                category = categoryOf("tourism", "caravan_site;camp_site", null),
                                point = GeoPoint(35.681, 139.761),
                                facts = mixedFacts,
                            ),
                            OfflinePlace(
                                name = "Pure Caravan Aire",
                                osm = OsmId(OsmType.Way, 9402),
                                key = "tourism",
                                value = "caravan_site;picnic_site",
                                category = categoryOf("tourism", "caravan_site;picnic_site", null),
                                point = GeoPoint(35.682, 139.762),
                                facts = mapOf("tourism" to "caravan_site;picnic_site", "fee" to "no"),
                            ),
                            OfflinePlace(
                                name = "Tent Picnic Camp",
                                osm = OsmId(OsmType.Way, 9403),
                                key = "tourism",
                                value = "camp_site;picnic_site",
                                category = categoryOf("tourism", "camp_site;picnic_site", null),
                                point = GeoPoint(35.683, 139.763),
                                facts = mapOf("tourism" to "camp_site;picnic_site", "fee" to "no"),
                            ),
                        ),
                ).results
                .associateBy { it.place.title }

        val mixedRow = assertNotNull(tokyoMixed["お台場RVキャンプ"])
        assertEquals(PlaceKind.CaravanSite, mixedRow.kind)
        assertEquals("Caravan site", mixedRow.place.category)
        assertTrue(mixedRow.isOvernightPlace)
        assertTrue(mixedRow.isOvernightSiteKind)
        assertTrue(mixedRow.isCampsitePlace())
        assertEquals(
            OvernightRowSummary(priceText = "Free", hasPower = false, hasWater = true, hasDump = false),
            mixedRow.overnightSummary(),
        )

        val pureCaravanRow = assertNotNull(tokyoMixed["Pure Caravan Aire"])
        assertFalse(pureCaravanRow.isCampsitePlace())
        val tentCampRow = assertNotNull(tokyoMixed["Tent Picnic Camp"])
        assertTrue(tentCampRow.isCampsitePlace())

        assertEquals(
            listOf("Pure Caravan Aire"),
            tokyoMixed.values
                .toList()
                .applyOvernightFilter(OvernightFilters(noCampsites = true))
                .map { it.place.title },
        )

        val multiWater =
            SearchResult(
                place =
                    PlaceRef(
                        uri = "osm:node/9404",
                        name = "Semicolon Water",
                        point = ulm,
                        osm = OsmId(OsmType.Node, 9404),
                        source = PlaceSource.Map,
                        facts = mapOf("amenity" to "drinking_water;water_point"),
                    ),
                kind = PlaceKind.Other,
            )
        val multiDump =
            SearchResult(
                place =
                    PlaceRef(
                        uri = "osm:node/9405",
                        name = "Semicolon Dump",
                        point = ulm,
                        osm = OsmId(OsmType.Node, 9405),
                        source = PlaceSource.Map,
                        facts = mapOf("amenity" to "parking;sanitary_dump_station"),
                    ),
                kind = PlaceKind.Parking,
            )
        assertEquals(listOf(multiWater), listOf(multiWater, multiDump).applyOvernightFilter(OvernightFilters(water = true)))
        assertEquals(listOf(multiDump), listOf(multiWater, multiDump).applyOvernightFilter(OvernightFilters(dump = true)))
    }

    @Test
    fun semicolonDelimitedAmenityCountsAsChargerOrFuelAndCarParkFirstKeepsOvernightLine() {
        assertTrue(isChargingStation(facts = mapOf("amenity" to "parking;charging_station")))
        assertTrue(isChargingStation(facts = mapOf("amenity" to " Charging_Station ; parking")))
        assertTrue(isChargingStation(osmCategory = "amenity/parking;charging_station"))
        assertTrue(isChargingStation(category = "amenity/parking;charging_station"))
        assertTrue(isFuelStation(facts = mapOf("amenity" to "fuel;car_wash")))
        assertTrue(isFuelStation(osmCategory = "amenity/car_wash;fuel"))
        assertFalse(isChargingStation(facts = mapOf("amenity" to "parking;charging_stations")))
        assertFalse(isChargingStation(osmCategory = "tourism/charging_station"))
        assertFalse(isFuelStation(facts = mapOf("shop" to "fuel")))
        assertFalse(isFuelStation(osmCategory = "shop/fuel"))
        assertFalse(isFuelStation(category = "amenity/parking"))

        fun row(amenity: String): SearchResult {
            val facts = mapOf("amenity" to amenity, "motorhome" to "yes", "fee" to "no", "power_supply" to "yes")
            return SearchResult(
                place =
                    PlaceRef(
                        uri = "osm:node/9410",
                        name = "Aire Nakano",
                        point = GeoPoint(35.70, 139.66),
                        osm = OsmId(OsmType.Node, 9410),
                        category = categoryOf("amenity", amenity, null),
                        source = PlaceSource.Map,
                        facts = facts,
                    ),
                kind = PlaceKind.Parking,
                osmDetails = OsmDetails.from(facts),
            )
        }
        // A car park first that also has a charger: charger facts, and the overnight line stays.
        val carParkFirst = row("parking;charging_station")
        assertTrue(carParkFirst.isChargingStation)
        assertEquals(
            OvernightRowSummary(priceText = "Free", hasPower = true, hasWater = false, hasDump = false),
            carParkFirst.overnightSummary(),
        )
        // The overnight line above says "Free" and the power: the details line does not repeat them.
        assertEquals(
            "${to.pubky.maps.place.PLUG_NOT_KNOWN} · Motorhomes allowed",
            carParkFirst.rowDetailsSummary(
                includeMissingPlug = true,
                includeOvernightAmenities = false,
                unit = DistanceUnit.Kilometres,
            ),
        )
        // With no overnight line the details line keeps the price.
        assertEquals(
            "${to.pubky.maps.place.PLUG_NOT_KNOWN} · Free · Motorhomes allowed · Power hookup",
            carParkFirst.rowDetailsSummary(includeMissingPlug = true, unit = DistanceUnit.Kilometres),
        )
        // A charger or petrol station first keeps today's rule: no overnight line.
        assertNull(row("charging_station;parking").overnightSummary())
        val fuelFirst = row("fuel;car_wash")
        assertTrue(fuelFirst.isFuelStation)
        assertNull(fuelFirst.overnightSummary())
        assertNotNull(row("parking").overnightSummary())
    }

    @Test
    fun rawPinakesAmenityCategoryNamesTheRowWhenItsFactsHaveNoAmenity() {
        assertTrue(isNamedByOtherAmenity(category = "amenity/parking;charging_station", facts = null))
        assertTrue(isNamedByOtherAmenity(category = " Amenity /parking;fuel", facts = mapOf("fee" to "no")))
        assertFalse(isNamedByOtherAmenity(category = "amenity/charging_station;parking", facts = null))
        assertFalse(isNamedByOtherAmenity(category = "amenity/fuel;car_wash", facts = mapOf("amenity" to " ; ")))
        assertFalse(isNamedByOtherAmenity(category = "Charging station", facts = null))
        assertFalse(isNamedByOtherAmenity(category = "tourism/parking;charging_station", facts = null))
        assertFalse(isNamedByOtherAmenity(category = null, facts = null))
        // The row's own facts win over its category.
        assertFalse(
            isNamedByOtherAmenity(
                category = "amenity/parking;charging_station",
                facts = mapOf("amenity" to "charging_station;parking"),
            ),
        )
        assertTrue(
            isNamedByOtherAmenity(category = "amenity/charging_station", facts = mapOf("amenity" to "parking;charging_station")),
        )

        // A São Paulo car park with a charger, known only by its Pinakes category: its facts say a motorhome may stay
        // but carry no `amenity`.
        fun row(category: String): SearchResult {
            val facts = mapOf("motorhome" to "yes", "fee" to "no", "power_supply" to "yes")
            return SearchResult(
                place =
                    PlaceRef(
                        uri = "osm:way/7720",
                        name = "Estacionamento Vila Madalena",
                        point = GeoPoint(-23.5534, -46.6907),
                        osm = OsmId(OsmType.Way, 7720),
                        category = category,
                        source = PlaceSource.Pinakes,
                        facts = facts,
                    ),
                kind = PlaceKind.Parking,
                osmDetails = OsmDetails.from(facts),
            )
        }
        val carParkFirst = row("amenity/parking;charging_station")
        assertTrue(carParkFirst.isOvernightPlace)
        assertTrue(carParkFirst.isChargingStation)
        assertTrue(carParkFirst.isNamedByOtherAmenity)
        assertEquals(
            OvernightRowSummary(priceText = "Free", hasPower = true, hasWater = false, hasDump = false),
            carParkFirst.overnightSummary(),
        )
        // A charger or petrol station first still drops the overnight line.
        assertNull(row("amenity/charging_station;parking").overnightSummary())
        assertNull(row("amenity/fuel;parking").overnightSummary())
    }

    @Test
    fun negativeMotorhomeOrUtilityFactsDoNotMakeNonOvernightPlaceAnOvernightSite() {
        for (negativePlace in listOf(
            "Restaurant" to
                mapOf(
                    "amenity" to "restaurant;fuel",
                    "motorhome" to "no",
                    "fee" to "no",
                    "drinking_water" to "yes",
                ),
            "Parking" to
                mapOf(
                    "amenity" to "parking;fuel",
                    "motorhome" to "no",
                    "fee" to "no",
                    "drinking_water" to "yes",
                ),
        )) {
            val (categoryLabel, facts) = negativePlace
            assertFalse(isMotorhomeSite(facts), facts.toString())
            assertFalse(isMotorhomePlace(category = categoryLabel, facts = facts), facts.toString())
            assertNull(OsmDetails.from(facts)?.waterPoint, facts.toString())

            val amenity = facts.getValue("amenity")
            val row =
                SearchResult(
                    place =
                        PlaceRef(
                            uri = "osm:way/7730",
                            name = "Raststätte",
                            point = ulm,
                            osm = OsmId(OsmType.Way, 7730),
                            category = categoryOf("amenity", amenity, null),
                            source = PlaceSource.Map,
                            facts = facts,
                        ),
                    kind = placeKindOf("amenity", amenity, null),
                    osmDetails = OsmDetails.from(facts),
                )
            assertFalse(row.isOvernightPlace, facts.toString())
            assertNull(row.overnightSummary(), facts.toString())
        }

        for (negativeFacts in listOf(
            emptyMap(),
            mapOf("amenity" to "parking", "motorhome" to "no", "fee" to "yes"),
            mapOf("amenity" to "parking", "caravans" to "no"),
            mapOf("amenity" to "parking", "caravan" to "discouraged"),
            mapOf("amenity" to "parking", "motorhome" to "false"),
            mapOf("amenity" to "parking", "motorhome" to "none"),
            mapOf("amenity" to "parking", "motorhome" to ""),
            mapOf("amenity" to "parking", "power_supply" to "no"),
            mapOf("amenity" to "parking", "power_supply" to "0"),
            mapOf("amenity" to "parking", "water_point" to "no"),
            mapOf("amenity" to "parking", "water_point" to "yes;no"),
            mapOf("amenity" to "parking", "sanitary_dump_station" to "no"),
            mapOf("amenity" to "parking", "sanitary_dump_station" to "only;no"),
            mapOf("amenity" to "parking", "sanitary_dump_station:grey_water" to "no"),
            mapOf("amenity" to "parking", "sanitary_dump_station:grey_water" to "yes;no"),
            mapOf(
                "amenity" to "parking",
                "sanitary_dump_station:grey_water" to "yes",
                "Sanitary_dump_station:grey_water" to "no",
            ),
            mapOf("amenity" to "parking", "motorhome" to "yes;no"),
            mapOf("amenity" to "parking", "motorhome" to "yes", "Motorhome" to "no"),
        )) {
            assertFalse(isMotorhomeSite(negativeFacts), negativeFacts.toString())
        }
    }

    @Test
    fun positiveMotorhomeSiteFactsAcceptSemicolonCaseSubkeysAndUnknownValues() {
        for (positiveFacts in listOf(
            mapOf("amenity" to "parking", "motorhome" to "yes"),
            mapOf("amenity" to "parking", "motorhome" to "yes;designated"),
            mapOf("amenity" to "parking", "Motorhome" to "yes"),
            mapOf("amenity" to "parking", "motorhome" to "permit_required"),
            mapOf("amenity" to "parking", "motorhome" to "no", "caravans" to "yes"),
            mapOf("amenity" to "parking", "power_supply" to "cee_blue"),
            mapOf("amenity" to "parking", "water_point" to "customers"),
            mapOf("amenity" to "parking", "water_point" to "public"),
            mapOf("amenity" to "parking", "sanitary_dump_station" to "only"),
            mapOf("amenity" to "parking", "sanitary_dump_station:grey_water" to "customers"),
            mapOf("amenity" to "parking", "sanitary_dump_station:black_water" to "yes"),
            mapOf("amenity" to "parking", " Sanitary_dump_station:cassette " to "yes"),
            mapOf("amenity" to "parking", "sanitary_dump_station" to "no", "sanitary_dump_station:grey_water" to "yes"),
            mapOf(
                "amenity" to "parking",
                "sanitary_dump_station:grey_water" to "no",
                "sanitary_dump_station:chemical_toilet" to "yes",
            ),
            mapOf("tourism" to "camp_site", "motorhome" to "no", "fee" to "no"),
            mapOf("amenity" to "water_point", "motorhome" to "no"),
        )) {
            assertTrue(isMotorhomeSite(positiveFacts), positiveFacts.toString())
        }

        val designatedCarPark =
            mapOf(
                "amenity" to "parking",
                "motorhome" to "yes;designated",
                "fee" to "no",
                "drinking_water" to "yes",
            )
        val designatedDetails = OsmDetails.from(designatedCarPark)
        assertEquals("Drinking water", designatedDetails?.waterPoint)
        val designatedRow =
            SearchResult(
                place =
                    PlaceRef(
                        uri = "osm:way/7731",
                        name = "Stellplatz am See",
                        point = ulm,
                        osm = OsmId(OsmType.Way, 7731),
                        category = "Parking",
                        source = PlaceSource.Map,
                        facts = designatedCarPark,
                    ),
                kind = PlaceKind.Parking,
                osmDetails = designatedDetails,
            )
        assertTrue(designatedRow.isOvernightPlace)
        assertEquals(
            OvernightRowSummary(priceText = "Free", hasPower = false, hasWater = true, hasDump = false),
            designatedRow.overnightSummary(),
        )
    }

    @Test
    fun pinakesRowWithRawAmenityParkingCategoryIsSizedForVehicle() {
        fun pinakesRow(
            category: String,
            maxHeight: String = "2.1",
        ): SearchResult {
            val facts = mapOf("maxheight" to maxHeight)
            return SearchResult(
                place =
                    PlaceRef(
                        uri = "osm:way/7740",
                        name = "City Garage",
                        point = GeoPoint(-23.5534, -46.6907),
                        osm = OsmId(OsmType.Way, 7740),
                        category = category,
                        source = PlaceSource.Pinakes,
                        facts = facts,
                    ),
                kind = PlaceKind.Other,
                osmDetails = OsmDetails.from(facts),
            )
        }

        val parkingWithCharger = pinakesRow("amenity/parking;charging_station")
        assertTrue(parkingWithCharger.isSizedForVehicle)
        assertTrue(parkingWithCharger.tooSmallForVehicle(vehicleLengthMeters = null, vehicleHeightMeters = 2.5))

        val parkingWithFuel = pinakesRow(" Amenity /fuel;parking")
        assertTrue(parkingWithFuel.isSizedForVehicle)
        assertTrue(parkingWithFuel.tooSmallForVehicle(vehicleLengthMeters = null, vehicleHeightMeters = 2.5))

        val parkingLabelOnly = pinakesRow("Parking")
        assertTrue(parkingLabelOnly.isSizedForVehicle)
        assertTrue(parkingLabelOnly.tooSmallForVehicle(vehicleLengthMeters = null, vehicleHeightMeters = 2.5))

        val parkingFacilityLabel = pinakesRow("Parking facility")
        assertTrue(parkingFacilityLabel.isSizedForVehicle)
        assertTrue(parkingFacilityLabel.tooSmallForVehicle(vehicleLengthMeters = null, vehicleHeightMeters = 2.5))

        val restaurantWithFuel = pinakesRow("amenity/restaurant;fuel")
        assertFalse(restaurantWithFuel.isSizedForVehicle)
        assertFalse(restaurantWithFuel.tooSmallForVehicle(vehicleLengthMeters = null, vehicleHeightMeters = 2.5))

        val pinakesTypeOnlyParking =
            PinakesPlace(
                uri = "osm:way/7741",
                name = "Garage Paulista",
                point = GeoPoint(-23.5534, -46.6907),
                type = "ParkingFacility",
                osm = OsmId(OsmType.Way, 7741),
                collections = 1,
                rank = 0,
                typePath = emptyList(),
            )
        val unhiddenPinakes =
            SearchRanking.rankWithMeta(
                area = SearchArea(GeoPoint(-23.5534, -46.6907), zoom = 14.0, halfDiagonalMeters = 1_500.0),
                query = "overnight",
                photon = emptyList(),
                category = OVERNIGHT_CATEGORY,
                pinakes = listOf(pinakesTypeOnlyParking),
                keptFacts = mapOf(OsmId(OsmType.Way, 7741) to mapOf("motorhome" to "yes", "maxheight" to "2.1")),
            )
        assertEquals(PlaceKind.Parking, unhiddenPinakes.results.single().kind)

        val rankedPinakes =
            SearchRanking.rankWithMeta(
                area = SearchArea(GeoPoint(-23.5534, -46.6907), zoom = 14.0, halfDiagonalMeters = 1_500.0),
                query = "overnight",
                photon = emptyList(),
                category = OVERNIGHT_CATEGORY,
                pinakes = listOf(pinakesTypeOnlyParking),
                keptFacts = mapOf(OsmId(OsmType.Way, 7741) to mapOf("motorhome" to "yes", "maxheight" to "2.1")),
                vehicleHeightMeters = 2.5,
            )
        assertTrue(rankedPinakes.results.isEmpty())
        assertEquals(1, rankedPinakes.hiddenTooShortCount)

        // Online merge with a Photon match whose own tag gives PlaceKind.Other must still inherit Parking from card.type.
        val photonBuilding =
            PhotonPlace(
                osm = OsmId(OsmType.Way, 7741),
                name = "Garage Paulista",
                point = GeoPoint(-23.5534, -46.6907),
                osmKey = "amenity",
                osmValue = "charging_station",
                type = "amenity",
                street = null,
                houseNumber = null,
                postcode = null,
                city = "São Paulo",
                state = null,
                country = "Brazil",
                rank = 0,
            )
        val mergedOnline =
            SearchRanking.rankWithMeta(
                area = SearchArea(GeoPoint(-23.5534, -46.6907), zoom = 14.0, halfDiagonalMeters = 1_500.0),
                query = "parking",
                photon = listOf(photonBuilding),
                pinakes = listOf(pinakesTypeOnlyParking),
                keptFacts = mapOf(OsmId(OsmType.Way, 7741) to mapOf("maxheight" to "2.1")),
            )
        assertEquals(PlaceKind.Parking, mergedOnline.results.single().kind)
        assertTrue(mergedOnline.results.single().isSizedForVehicle)

        val mergedOnlineHidden =
            SearchRanking.rankWithMeta(
                area = SearchArea(GeoPoint(-23.5534, -46.6907), zoom = 14.0, halfDiagonalMeters = 1_500.0),
                query = "overnight",
                photon = listOf(photonBuilding),
                category = OVERNIGHT_CATEGORY,
                pinakes = listOf(pinakesTypeOnlyParking),
                keptFacts = mapOf(OsmId(OsmType.Way, 7741) to mapOf("motorhome" to "yes", "maxheight" to "2.1")),
                vehicleHeightMeters = 2.5,
            )
        assertTrue(mergedOnlineHidden.results.isEmpty())
        assertEquals(1, mergedOnlineHidden.hiddenTooShortCount)
    }
}
