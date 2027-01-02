package to.pubky.maps.search

import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.parseMaxHeightMeters
import to.pubky.maps.place.parseMaxLengthMeters
import to.pubky.maps.place.placeDetailsSummaryText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A site's `maxheight` (a car park's barrier) against the height set in My vehicle. */
class VehicleHeightTest {
    @Test
    fun maxHeightReadsMetresAndFeetAndLeavesOutALimitWithoutANumber() {
        assertEquals(2.1, parseMaxHeightMeters(mapOf("maxheight" to "2.1"))!!, 1e-6)
        assertEquals(2.1, parseMaxHeightMeters(mapOf("maxheight" to "2,1 m"))!!, 1e-6)
        assertEquals(2.286, parseMaxHeightMeters(mapOf("maxheight" to "7'6\""))!!, 1e-3)
        assertEquals(3.5, parseMaxHeightMeters(mapOf("maxheight" to "2.5;3.5"))!!, 1e-6)
        for (value in listOf("default", "below_default", "no_sign", "no_indications", "none", "0", "-2", "low")) {
            assertNull(parseMaxHeightMeters(mapOf("maxheight" to value)), value)
        }
        assertNull(parseMaxHeightMeters(mapOf("maxlength" to "2.1")))

        assertEquals("Max height 2.1 m", heightText("2,1m", DistanceUnit.Kilometres))
        assertNull(heightText("below_default", DistanceUnit.Kilometres))

        val carPark = OsmDetails.from(mapOf("amenity" to "parking", "motorhome" to "yes", "maxheight" to "2.1"))!!
        assertEquals("Max height 2.1 m", carPark.maxHeightText(DistanceUnit.Kilometres))
        assertEquals(2.1, carPark.maxHeightMeters!!, 1e-6)
        assertTrue(carPark.hasMotorhomeFacts)
        assertTrue(
            "Max height 2.1 m" in
                placeDetailsSummaryText("P1", false, false, isMotorhomePlace = false, osm = carPark, unit = DistanceUnit.Kilometres)!!,
        )
        // A plain car park's barrier is a line on its page, not a motorhome line on its search row.
        val plain = OsmDetails.from(mapOf("amenity" to "parking", "fee" to "yes", "maxheight" to "2.0"))!!
        assertEquals(false, plain.hasMotorhomeFacts)
        assertTrue(plain.hasDetailRows)
        assertNull(placeDetailsSummaryText("Q-Park", false, false, isMotorhomePlace = false, osm = plain, unit = DistanceUnit.Kilometres))
        // Asked from Overpass and kept in offline areas with the other details.
        assertTrue("maxheight" in OsmDetails.KEYS)
        assertTrue("maxheight" in extraDetailKeysFor(OVERNIGHT_CATEGORY))
    }

    @Test
    fun aSizeLimitReadsInTheDistanceUnitOfSettingsRoundedDownAndOnlyWhenItParses() {
        // A New York garage signed in feet, read with Miles (feet) and with Kilometres.
        assertEquals("Max height 12.5 ft", heightText("12'6\"", DistanceUnit.MilesFeet))
        assertEquals("Max height 3.81 m", heightText("12'6\"", DistanceUnit.Kilometres))
        assertEquals("Max height 7.5 ft", heightText("7'6\"", DistanceUnit.MilesFeet))
        assertEquals("Max height 2.28 m", heightText("7'6\"", DistanceUnit.Kilometres))
        // A Tokyo or Sydney car park in metres, read in feet (the UK's Miles, yards too): 6.89 ft is never "6.9 ft".
        assertEquals("Max height 6.8 ft", heightText("2.1", DistanceUnit.MilesFeet))
        assertEquals("Max height 6.8 ft", heightText("2.1 m", DistanceUnit.MilesYards))
        assertEquals("Max height 2.3 m", heightText("2.3", DistanceUnit.Kilometres))
        assertEquals("Max height 2.28 m", heightText("2.289", DistanceUnit.Kilometres))
        // Two entrances or levels: both limits, never only the higher one the search compares with.
        assertEquals("Max height 2.5–3.5 m", heightText("2.5;3.5", DistanceUnit.Kilometres))
        assertEquals("Max height 8.2–11.4 ft", heightText("3.5;2.5", DistanceUnit.MilesFeet))
        assertEquals("Max height 2.1 m", heightText("2.1;2.104", DistanceUnit.Kilometres))
        assertEquals("Max length 27.8 ft", OsmDetails.from(mapOf("maxlength" to "8.5"))?.maxLengthText(DistanceUnit.MilesFeet))
        assertEquals("Max length 8 m", OsmDetails.from(mapOf("maxlength" to "26'3\""))?.maxLengthText(DistanceUnit.Kilometres))
        // What does not parse is no row, no search row part and no limit (before: "Max height low", "Max height 0;0").
        for (value in listOf("low", "0;0", "2.1 (trucks)", "3 m;none", "0.004", "0.02", "2.1;0.05")) {
            val details = OsmDetails.from(mapOf("amenity" to "parking", "motorhome" to "yes", "maxheight" to value))!!
            assertNull(details.maxHeightText(DistanceUnit.Kilometres), value)
            assertNull(details.maxHeightText(DistanceUnit.MilesFeet), value)
            val row = placeDetailsSummaryText("P", false, false, isMotorhomePlace = false, osm = details, unit = DistanceUnit.Kilometres)
            assertFalse(row.orEmpty().contains("Max height"), "$value -> $row")
            // Nor a limit the search hides a site by.
            assertNull(parseMaxHeightMeters(mapOf("maxheight" to value)), value)
        }
        assertNull(OsmDetails.from(mapOf("maxheight" to "low")))
        assertNull(OsmDetails.from(mapOf("tourism" to "caravan_site", "maxlength" to "long"))?.maxLengthText(DistanceUnit.Kilometres))
        // The search row says it in the same unit as the page.
        val garage = OsmDetails.from(mapOf("amenity" to "parking", "motorhome" to "yes", "maxheight" to "12'6\""))!!
        val garageRow =
            placeDetailsSummaryText("Garage", false, false, isMotorhomePlace = false, osm = garage, unit = DistanceUnit.MilesFeet)
        assertTrue("Max height 12.5 ft" in garageRow!!, garageRow)
    }

    @Test
    fun typographicPrimesFeetAndInchesWordsAndCentimetresReadAsSizes() {
        // Each form as the page shows it and as the search compares it.
        val heights =
            mapOf(
                "7’0”" to 2.1336,
                "6′2″" to 1.8796,
                "8ft 9in" to 2.667,
                "7 ft 5 in" to 2.2606,
                "8 feet 9 inches" to 2.667,
                "7' 6in" to 2.286,
                "8ft 9''" to 2.667,
                "200cm" to 2.0,
                "460 cm" to 4.6,
                "3.5" to 3.5,
            )
        for ((value, meters) in heights) {
            assertEquals(meters, parseMaxHeightMeters(mapOf("maxheight" to value))!!, 1e-3, value)
            val details = OsmDetails.from(mapOf("amenity" to "parking", "maxheight" to value))!!
            assertEquals(meters, details.maxHeightMeters!!, 1e-3, value)
        }
        assertEquals("Max height 7 ft", heightText("7’0”", DistanceUnit.MilesFeet))
        assertEquals("Max height 1.87 m", heightText("6′2″", DistanceUnit.Kilometres))
        assertEquals("Max height 8.7 ft", heightText("8ft 9in", DistanceUnit.MilesFeet))
        assertEquals("Max height 2.26 m", heightText("7 ft 5 in", DistanceUnit.Kilometres))
        assertEquals("Max height 2 m", heightText("200cm", DistanceUnit.Kilometres))
        assertEquals("Max length 4.6 m", OsmDetails.from(mapOf("maxlength" to "460 cm"))?.maxLengthText(DistanceUnit.Kilometres))
        assertEquals(4.6, parseMaxLengthMeters(mapOf("maxlength" to "460 cm"))!!, 1e-6)
        assertEquals(8.077, parseMaxLengthMeters(mapOf("maxlength" to "26’6”"))!!, 1e-3)
        // Inches need their unit after feet words; a stray number is still no size.
        assertNull(parseMaxHeightMeters(mapOf("maxheight" to "8 ft 9")))
        assertNull(parseMaxHeightMeters(mapOf("maxheight" to "5 cm")))
    }

    @Test
    fun aSizeWithANoBreakSpaceReadsAsTheSameSizeAndOtherScriptsDigitsAsNone() {
        // A no-break or narrow no-break space (pasted from a sign's text) reads as a plain one: Android's `\s` would
        // take it and the JVM's would not, so the page would show a size the tests never did.
        val heights =
            mapOf(
                "7\u00A0ft" to 2.1336,
                "2.1\u00A0m" to 2.1,
                "200\u202Fcm" to 2.0,
                "7'\u00A06\"" to 2.286,
                "8\u2009ft\u20099\u2009in" to 2.667,
            )
        for ((value, meters) in heights) {
            assertEquals(meters, parseMaxHeightMeters(mapOf("maxheight" to value))!!, 1e-3, value)
        }
        assertEquals("Max height 7 ft", heightText("7\u00A0ft", DistanceUnit.MilesFeet))
        assertEquals(8.5, parseMaxLengthMeters(mapOf("maxlength" to "8.5\u00A0m"))!!, 1e-6)
        // Digits of other scripts are no size on the phone either (Android's `\d` reads them, its number parser not).
        for (value in listOf("\u0662\u0660\u0660cm", "\uFF12.\uFF11", "\u0968.\u0967 m")) {
            assertNull(parseMaxHeightMeters(mapOf("maxheight" to value)), value)
            assertNull(heightText(value, DistanceUnit.Kilometres), value)
        }
    }

    @Test
    fun aSizeNoRoadOrPitchHasIsNoSize() {
        // A height tagged in centimetres without its unit (`210`) read "Max height 210 m"; no barrier, bridge or
        // tunnel on a road is 50 m high, no vehicle limit or pitch 100 m long.
        for (value in listOf("210", "50.5", "6000 cm", "200 ft", "30000000")) {
            assertNull(parseMaxHeightMeters(mapOf("maxheight" to value)), value)
            assertNull(heightText(value, DistanceUnit.Kilometres), value)
            assertNull(heightText(value, DistanceUnit.MilesFeet), value)
        }
        assertNull(parseMaxHeightMeters(mapOf("maxheight" to "2.1;210")))
        for (value in listOf("850", "100.5", "400 ft", "30000000")) {
            assertNull(parseMaxLengthMeters(mapOf("maxlength" to value)), value)
            assertNull(
                OsmDetails.from(mapOf("tourism" to "caravan_site", "maxlength" to value))?.maxLengthText(DistanceUnit.MilesFeet),
                value,
            )
        }
        // The largest real ones still read.
        assertEquals("Max height 50 m", heightText("50", DistanceUnit.Kilometres))
        assertEquals("Max height 164 ft", heightText("50", DistanceUnit.MilesFeet))
        assertEquals(100.0, parseMaxLengthMeters(mapOf("maxlength" to "100"))!!, 1e-6)
        assertEquals(25.25, parseMaxLengthMeters(mapOf("maxlength" to "25.25"))!!, 1e-6)
    }

    @Test
    fun anOvernightSearchHidesSitesLowerOrShorterThanTheVehicleAndKeepsThoseThatSayNothing() {
        // Tokyo: a multi-storey car park with a 2.1 m barrier, an open car park that says nothing,
        // a motorhome site that takes 3.8 m but only 6 m long.
        val tokyo =
            SearchArea(
                GeoPoint(35.681, 139.767),
                zoom = 13.0,
                halfDiagonalMeters = 3_000.0,
                view = GeoBox(139.74, 35.66, 139.79, 35.70),
            )

        fun site(
            id: Long,
            name: String,
            facts: Map<String, String>,
        ) = OfflinePlace(
            name = name,
            osm = OsmId(OsmType.Way, id),
            key = facts.keys.first(),
            value = facts.values.first(),
            category = if (facts["amenity"] == "parking") "Parking" else "Caravan site",
            point = GeoPoint(35.681 + id * 0.001, 139.767),
            facts = facts,
        )
        val lowCarPark = site(1, "丸の内駐車場", mapOf("amenity" to "parking", "motorhome" to "yes", "maxheight" to "2.1"))
        val openCarPark = site(2, "八重洲駐車場", mapOf("amenity" to "parking", "motorhome" to "yes"))
        val shortSite = site(3, "RVパーク東京", mapOf("tourism" to "caravan_site", "maxheight" to "3.8", "maxlength" to "6"))

        fun rank(
            length: Double?,
            height: Double?,
        ) = SearchRanking.rankWithMeta(
            query = "overnight",
            area = tokyo,
            photon = emptyList(),
            pinakes = emptyList(),
            category = OVERNIGHT_CATEGORY,
            overpass = listOf(lowCarPark, openCarPark, shortSite),
            vehicleLengthMeters = length,
            vehicleHeightMeters = height,
        )

        val byHeight = rank(length = null, height = 3.0)
        assertEquals(setOf("八重洲駐車場", "RVパーク東京"), byHeight.results.map { it.place.title }.toSet())
        assertEquals(1, byHeight.hiddenTooShortCount)
        assertEquals(setOf(OsmId(OsmType.Way, 1)), byHeight.hiddenTooShortOsmIds)

        val both = rank(length = 7.0, height = 3.0)
        assertEquals(listOf("八重洲駐車場"), both.results.map { it.place.title })
        assertEquals(2, both.hiddenTooShortCount)

        // A barrier exactly the vehicle's height lets it in; no height set hides nothing by height.
        assertEquals(3, rank(length = null, height = 2.1).results.size)
        assertEquals(3, rank(length = null, height = null).results.size)
        assertEquals(3, rank(length = null, height = Double.NaN).results.size)
    }

    @Test
    fun anOvernightSearchChecksTheVehicleOnlyAgainstPlacesToStayNotRoadsOrShopsFoundByName() {
        // A road under a low bridge, a petrol station's canopy or a building's entrance that a motorhome
        // search finds by its name is no site that is too small: its limit is for the road or the canopy.
        // Before, each row was hidden and counted as "too small for your vehicle".
        // Berlin: a street under a railway bridge, a petrol station and a low motorhome site, all named "Camping".
        val berlin = GeoPoint(52.52, 13.405)
        val berlinRanked =
            rankOvernight(
                "camping",
                berlin,
                listOf(
                    place(
                        21,
                        "Campingweg",
                        GeoPoint(52.521, 13.405),
                        "Residential road",
                        mapOf("highway" to "residential", "maxheight" to "2.8"),
                    ),
                    place(
                        22,
                        "Camping Tankstelle",
                        GeoPoint(52.522, 13.405),
                        "Fuel",
                        mapOf("amenity" to "fuel", "maxheight" to "3.0"),
                    ),
                    place(
                        23,
                        "Wohnmobilstellplatz Camping",
                        GeoPoint(52.523, 13.405),
                        "Caravan site",
                        mapOf("tourism" to "caravan_site", "maxheight" to "2.9"),
                    ),
                ),
            )
        assertEquals(setOf("Campingweg", "Camping Tankstelle"), berlinRanked.results.map { it.place.title }.toSet())
        assertEquals(1, berlinRanked.hiddenTooShortCount)
        assertEquals(setOf(OsmId(OsmType.Way, 23)), berlinRanked.hiddenTooShortOsmIds)

        // Bangkok: a building and a short road found by name, a car park that takes motorhomes but only 6 m long.
        val bangkok = GeoPoint(13.756, 100.502)
        val bangkokRanked =
            rankOvernight(
                "แคมป์",
                bangkok,
                listOf(
                    place(
                        31,
                        "อาคารแคมป์",
                        GeoPoint(13.757, 100.502),
                        "Building",
                        mapOf("building" to "commercial", "maxheight" to "2.2"),
                    ),
                    place(
                        32,
                        "ซอยแคมป์",
                        GeoPoint(13.758, 100.502),
                        "Service road",
                        mapOf("highway" to "service", "maxlength" to "6"),
                    ),
                    place(
                        33,
                        "ลานจอดรถแคมป์",
                        GeoPoint(13.759, 100.502),
                        "Parking",
                        mapOf("amenity" to "parking", "motorhome" to "yes", "maxlength" to "6"),
                    ),
                ),
            )
        assertEquals(setOf("อาคารแคมป์", "ซอยแคมป์"), bangkokRanked.results.map { it.place.title }.toSet())
        assertEquals(1, bangkokRanked.hiddenTooShortCount)

        // New York: a dump station's 3 m roof still counts, it is a stop for the motorhome itself.
        val newYork = GeoPoint(40.713, -74.006)
        val newYorkRanked =
            rankOvernight(
                "rv",
                newYork,
                listOf(
                    place(
                        41,
                        "RV Dump Station",
                        GeoPoint(40.714, -74.006),
                        "Dump station",
                        mapOf("amenity" to "sanitary_dump_station", "maxheight" to "9'10\""),
                    ),
                    place(
                        42,
                        "RV Tunnel Road",
                        GeoPoint(40.715, -74.006),
                        "Road",
                        mapOf("highway" to "tertiary", "maxheight" to "10'"),
                    ),
                ),
            )
        assertEquals(listOf("RV Tunnel Road"), newYorkRanked.results.map { it.place.title })
        assertEquals(1, newYorkRanked.hiddenTooShortCount)
    }

    @Test
    fun aRestAreaOrFarmThatTakesMotorhomesAndASiteInASemicolonListAreCheckedButARoadOrBuildingWithMotorhomeYesIsNot() {
        // Before, a stop that says motorhomes may stop there (`motorhome=yes|designated|permissive`) was only
        // checked on a car park, and `parking;sanitary_dump_station` or `caravan_site;camp_site` matched no kind,
        // so such a stop that the vehicle does not fit was listed as if it did. Rows are built as the app builds
        // them: the row's own tag as key and value with its category label, and only the kept facts, which hold
        // no `highway`, `building` or `shop`.
        // Lyon: a motorway rest area and a farm that take motorhomes, one 2.9 m roof, one 6 m pitch; a street
        // and a building with `motorhome=yes` (an access tag there) under a low bridge or door stay listed.
        val lyon = GeoPoint(45.764, 4.836)
        val lyonRanked =
            rankOvernight(
                "aire camping-car",
                lyon,
                listOf(
                    taggedPlace(
                        51,
                        "Aire camping-car de Lyon",
                        GeoPoint(45.765, 4.836),
                        "highway",
                        "rest_area",
                        mapOf(
                            "motorhome" to "yes",
                            "maxheight" to "2.9",
                        ),
                    ),
                    taggedPlace(
                        52,
                        "Ferme camping-car",
                        GeoPoint(45.766, 4.836),
                        "place",
                        "farm",
                        mapOf(
                            "motorhome" to "permissive",
                            "maxlength" to "6",
                        ),
                    ),
                    taggedPlace(
                        53,
                        "Rue de l'Aire camping-car",
                        GeoPoint(45.767, 4.836),
                        "highway",
                        "residential",
                        mapOf("motorhome" to "yes", "maxheight" to "2.8"),
                    ),
                    taggedPlace(
                        54,
                        "Garage camping-car",
                        GeoPoint(45.768, 4.836),
                        "building",
                        "yes",
                        mapOf(
                            "motorhome" to "yes",
                            "maxheight" to "2.4",
                        ),
                    ),
                ),
            )
        assertEquals(
            setOf("Rue de l'Aire camping-car", "Garage camping-car"),
            lyonRanked.results.map { it.place.title }.toSet(),
        )
        assertEquals(2, lyonRanked.hiddenTooShortCount)
        assertEquals(setOf(OsmId(OsmType.Way, 51), OsmId(OsmType.Way, 52)), lyonRanked.hiddenTooShortOsmIds)

        // Tokyo: a car park with a dump station and a caravan site that is also a campsite, in `;` lists; a road
        // and a petrol station with `motorhome=designated` stay listed.
        val tokyo = GeoPoint(35.681, 139.767)
        val tokyoRanked =
            rankOvernight(
                "キャンプ",
                tokyo,
                listOf(
                    taggedPlace(
                        61,
                        "キャンプ駐車場",
                        GeoPoint(35.682, 139.767),
                        "amenity",
                        "parking;sanitary_dump_station",
                        mapOf(
                            "amenity" to "parking;sanitary_dump_station",
                            "motorhome" to "yes",
                            "maxheight" to "2.1",
                        ),
                    ),
                    taggedPlace(
                        62,
                        "キャンプ場",
                        GeoPoint(35.683, 139.767),
                        "tourism",
                        " Caravan_Site ; camp_site",
                        mapOf("tourism" to " Caravan_Site ; camp_site", "maxlength" to "5"),
                    ),
                    taggedPlace(
                        63,
                        "キャンプ通り",
                        GeoPoint(35.684, 139.767),
                        "highway",
                        "tertiary",
                        mapOf(
                            "motorhome" to "designated",
                            "maxheight" to "2.5",
                        ),
                    ),
                    taggedPlace(
                        64,
                        "キャンプ給油所",
                        GeoPoint(35.685, 139.767),
                        "amenity",
                        "fuel",
                        mapOf(
                            "amenity" to "fuel",
                            "motorhome" to "designated",
                            "maxheight" to "2.5",
                        ),
                    ),
                ),
            )
        assertEquals(setOf("キャンプ通り", "キャンプ給油所"), tokyoRanked.results.map { it.place.title }.toSet())
        assertEquals(2, tokyoRanked.hiddenTooShortCount)

        // Without motorhome=yes, parking;sanitary_dump_station is left out by Overnight (and still
        // checked for vehicle size in a dump station search).
        val dayDumpOnly =
            taggedPlace(
                65,
                "昼間ダンプ駐車場",
                GeoPoint(35.686, 139.767),
                "amenity",
                "parking;sanitary_dump_station",
                mapOf("amenity" to "parking;sanitary_dump_station", "maxheight" to "2.1"),
            )
        val overnightDayDump = rankOvernight("キャンプ", tokyo, listOf(dayDumpOnly))
        assertEquals(emptyList(), overnightDayDump.results)
        assertEquals(0, overnightDayDump.hiddenTooShortCount)

        val dumpCategory = assertNotNull(searchCategoryOf("dump station"))
        val dumpSearch =
            SearchRanking.rankWithMeta(
                query = "dump station",
                area =
                    SearchArea(
                        tokyo,
                        zoom = 13.0,
                        halfDiagonalMeters = 3_000.0,
                        view = GeoBox(tokyo.lon - 0.03, tokyo.lat - 0.02, tokyo.lon + 0.03, tokyo.lat + 0.02),
                    ),
                photon = emptyList(),
                pinakes = emptyList(),
                category = dumpCategory,
                overpass = listOf(dayDumpOnly),
                vehicleHeightMeters = 3.2,
            )
        assertEquals(emptyList(), dumpSearch.results)
        assertEquals(1, dumpSearch.hiddenTooShortCount)
    }

    @Test
    fun theStopLabelsAreTheOnesCategoryOfGivesARestAreaServicesAndAFarm() {
        assertEquals("Rest area", categoryOf("highway", "rest_area", null))
        assertEquals("Services", categoryOf("highway", "services", null))
        assertEquals("Farm", categoryOf("place", "farm", null))
        assertEquals("Farmyard", categoryOf("landuse", "farmyard", null))
    }

    @Test
    fun aSizeIsSetOnlyWithALengthOrHeightAboveZero() {
        assertNull(VehicleSize.of(null, null))
        assertNull(VehicleSize.of(0.0, Double.POSITIVE_INFINITY))
        assertEquals(VehicleSize(null, 3.1), VehicleSize.of(-1.0, 3.1))
        assertEquals(VehicleSize(7.2, null), VehicleSize.of(7.2, null))
    }

    @Test
    fun aSearchThatIsNoOvernightSearchHidesNothingByHeight() {
        // Sydney: car parks searched as car parks keep their barrier, whatever the vehicle.
        val sydney =
            SearchArea(
                GeoPoint(-33.868, 151.209),
                zoom = 14.0,
                halfDiagonalMeters = 2_000.0,
                view = GeoBox(151.19, -33.88, 151.23, -33.85),
            )
        val carPark =
            OfflinePlace(
                name = "Wilson Parking Kent Street",
                osm = OsmId(OsmType.Way, 11),
                key = "amenity",
                value = "parking",
                category = "Parking",
                point = GeoPoint(-33.868, 151.205),
                facts = mapOf("amenity" to "parking", "maxheight" to "2.0"),
            )
        val ranked =
            SearchRanking.rankWithMeta(
                query = "parking",
                area = sydney,
                photon = emptyList(),
                pinakes = emptyList(),
                category = searchCategoryOf("parking"),
                overpass = listOf(carPark),
                vehicleHeightMeters = 3.0,
            )
        assertEquals(listOf("Wilson Parking Kent Street"), ranked.results.map { it.place.title })
        assertEquals(0, ranked.hiddenTooShortCount)
    }

    private fun place(
        id: Long,
        name: String,
        point: GeoPoint,
        category: String,
        facts: Map<String, String>,
    ) = OfflinePlace(
        name = name,
        osm = OsmId(OsmType.Way, id),
        key = facts.keys.first(),
        value = facts.values.first(),
        category = category,
        point = point,
        facts = facts,
    )

    /** A row as the app builds one: its own tag as [key] and [value], labelled by [categoryOf], and the kept [facts]. */
    private fun taggedPlace(
        id: Long,
        name: String,
        point: GeoPoint,
        key: String,
        value: String,
        facts: Map<String, String>,
    ) = OfflinePlace(
        name = name,
        osm = OsmId(OsmType.Way, id),
        key = key,
        value = value,
        category = categoryOf(key, value, null),
        point = point,
        facts = facts,
    )

    private fun rankOvernight(
        query: String,
        centre: GeoPoint,
        places: List<OfflinePlace>,
    ) = SearchRanking.rankWithMeta(
        query = query,
        area =
            SearchArea(
                centre,
                zoom = 13.0,
                halfDiagonalMeters = 3_000.0,
                view = GeoBox(centre.lon - 0.03, centre.lat - 0.02, centre.lon + 0.03, centre.lat + 0.02),
            ),
        photon = emptyList(),
        pinakes = emptyList(),
        category = OVERNIGHT_CATEGORY,
        overpass = places,
        vehicleLengthMeters = 7.5,
        vehicleHeightMeters = 3.2,
    )

    private fun heightText(
        maxheight: String,
        unit: DistanceUnit,
    ): String? = OsmDetails.from(mapOf("amenity" to "parking", "maxheight" to maxheight))?.maxHeightText(unit)
}
