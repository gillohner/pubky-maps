@file:OptIn(TestOnlyReset::class)

package to.pubky.maps.place

import to.pubky.maps.config.TestOnlyReset
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.osm.LocalOsmEdit
import to.pubky.maps.osm.OsmEditPatch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OvernightSleepingRulesTest {
    @Test
    fun allCoveredRulesHaveLinkedSourceShortSentencesNoBannedWordsAndNeverClaimAllowedHere() {
        val codes =
            listOf(
                "DE" to null,
                "FR" to null,
                "BE" to null,
                "NO" to null,
                "IT" to null,
                "PT" to null,
                "SE" to null,
                "JP" to null,
            ) + SWISS_CANTON_NAMES.keys.map { "CH" to it }

        val bannedWords = listOf("allowed here", "covers", "notes", "is distinguished from", "art.", "§", "r111", "prot ")
        for ((cc, canton) in codes) {
            val rule = overnightSleepingRuleFor(cc, canton)
            assertNotNull(rule, "Expected rule for $cc/$canton")
            assertFalse(rule.regionLabel.isNullOrBlank(), "Missing regionLabel for $cc/$canton")
            val summary = rule.summary
            assertFalse(summary.isNullOrBlank(), "Missing summary for $cc/$canton")
            assertFalse(rule.source.isNullOrBlank(), "Missing source for $cc/$canton")
            assertFalse(rule.sourceUrl.isNullOrBlank(), "Missing sourceUrl for $cc/$canton")
            assertFalse(rule.checkedDate.isNullOrBlank(), "Missing checkedDate for $cc/$canton")
            assertTrue(
                summary.endsWith("Signs and local rules come first."),
                "Must end with 'Signs and local rules come first.' for $cc/$canton",
            )
            val sentences = summary.trim().split('.').filter { it.isNotBlank() }
            assertTrue(sentences.size <= 2, "Expected at most 2 sentences for $cc/$canton, got ${sentences.size}: $summary")
            val lower = summary.lowercase()
            for (word in bannedWords) {
                assertFalse(word in lower, "Unexpected '$word' in $cc/$canton: $summary")
            }
        }
    }

    @Test
    fun swissCantonRulesMatchTcsAnswersForLuJuGeAndBe() {
        val lu = overnightSleepingRuleFor("CH", "LU")
        assertNotNull(lu)
        assertEquals("Canton Luzern, Switzerland", lu.regionLabel)
        assertEquals("TCS (tcs.ch)", lu.source)
        assertFalse("conflict" in (lu.summary ?: "").lowercase())
        assertTrue("road law" in (lu.summary ?: "").lowercase())
        assertTrue("camping is not" in (lu.summary ?: "").lowercase())

        val ju = overnightSleepingRuleFor("CH", "JU")
        val zh = overnightSleepingRuleFor("CH", "ZH")
        assertNotNull(ju)
        assertNotNull(zh)
        assertEquals(zh.summary, ju.summary)
        assertFalse("prohibited" in (ju.summary ?: "").lowercase())

        val ge = overnightSleepingRuleFor("CH", "GE")
        assertNotNull(ge)
        assertTrue("24 hours" in (ge.summary ?: ""))
        assertTrue("permission" in (ge.summary ?: "").lowercase())

        val be = overnightSleepingRuleFor("CH", "BE")
        assertNotNull(be)
        assertTrue("City of Bern" in (be.summary ?: ""))
        for (canton in SWISS_CANTON_NAMES.keys - "BE") {
            val other = overnightSleepingRuleFor("CH", canton)
            assertFalse("Bern" in (other?.summary ?: ""), "City of Bern must not appear in $canton")
        }

        val se = overnightSleepingRuleFor("SE")
        assertNotNull(se)
        assertTrue("driving off-road is illegal." in (se.summary ?: "").lowercase())
        assertFalse("or parking" in (se.summary ?: "").lowercase())

        val ow = overnightSleepingRuleFor("CH", "OW")
        assertNotNull(ow)
        assertTrue("One night without a permit" in (ow.summary ?: ""))
        assertFalse("unpermitted" in (ow.summary ?: "").lowercase())

        val ti = overnightSleepingRuleFor("CH", "TI")
        assertNotNull(ti)
        assertTrue("prohibited." in (ti.summary ?: ""))
        assertFalse("cantonal law" in (ti.summary ?: "").lowercase())
    }

    @Test
    fun uncoveredCountriesAndUnresolvedSwitzerlandReturnNullWithoutBoilerplate() {
        for (cc in listOf("LI", "AT", "ES", "NL", "GB", "US", "CA", "AU", "NZ", "KE", "BR", "TH", "AE", null)) {
            assertNull(overnightSleepingRuleFor(cc), "Expected null for $cc")
        }
        assertNull(overnightSleepingRuleFor("CH", null))
    }

    @Test
    fun ruleShowsOnCarParksOnlyAndNotOnCampsitesCaravanSitesDroppedPinsOrCafes() {
        val carPark =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/way/1",
                        name = "City Parking",
                        point = GeoPoint(52.52, 13.40),
                        osm = OsmId(OsmType.Way, 1),
                        source = PlaceSource.Map,
                        category = "Parking",
                        facts = mapOf("amenity" to "parking", "addr:country" to "DE"),
                    ),
            )
        val carParkRule = overnightSleepingRuleFor(carPark)
        assertNotNull(carParkRule)
        assertEquals("Germany", carParkRule.regionLabel)
        assertNull(carParkRule.localTagNotice)

        val multiTagCarPark =
            carPark.copy(
                place =
                    carPark.place.copy(
                        facts = mapOf("amenity" to "parking;charging_station", "addr:country" to "DE"),
                    ),
            )
        assertNotNull(overnightSleepingRuleFor(multiTagCarPark))

        val caravanSite =
            carPark.copy(
                place =
                    carPark.place.copy(
                        category = "Caravan site",
                        facts = mapOf("tourism" to "caravan_site", "addr:country" to "DE"),
                    ),
            )
        assertNull(overnightSleepingRuleFor(caravanSite))

        val campSite =
            carPark.copy(
                place =
                    carPark.place.copy(
                        category = "Campsite",
                        facts = mapOf("tourism" to "camp_site", "addr:country" to "DE"),
                    ),
            )
        assertNull(overnightSleepingRuleFor(campSite))

        val cafe =
            carPark.copy(
                place =
                    carPark.place.copy(
                        category = "Café",
                        facts = mapOf("amenity" to "cafe", "addr:country" to "DE"),
                    ),
            )
        assertNull(overnightSleepingRuleFor(cafe))

        val droppedPin =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "geo:47.05,8.31",
                        name = "47.05, 8.31",
                        point = GeoPoint(47.05, 8.31),
                        osm = null,
                        source = PlaceSource.Coordinates,
                    ),
            )
        assertNull(overnightSleepingRuleFor(droppedPin))
    }

    @Test
    fun restrictingOsmTagsCoverConditionalsVehicleTagsPermitResidentsDiscouragedAndUncoveredCountries() {
        fun parkingWith(
            facts: Map<String, String>,
            country: String = "CH",
            state: String? = "LU",
        ) = PlacePageState(
            place =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/way/2",
                    name = "Parkplatz",
                    point = GeoPoint(47.05, 8.31),
                    osm = OsmId(OsmType.Way, 2),
                    source = PlaceSource.Map,
                    category = "Parking",
                    facts =
                        facts +
                            ("amenity" to "parking") +
                            ("addr:country" to country) +
                            (state?.let { mapOf("addr:state" to it) }.orEmpty()),
                ),
        )

        assertNull(overnightSleepingRuleFor(parkingWith(mapOf("motorhome" to "yes")))?.localTagNotice)
        val noOvernight = overnightSleepingRuleFor(parkingWith(mapOf("overnight" to "no")))
        assertTrue(noOvernight?.localTagNotice?.contains("no overnight", ignoreCase = true) == true)

        val conditionalOvernight = overnightSleepingRuleFor(parkingWith(mapOf("overnight:conditional" to "no @ (22:00-06:00)")))
        assertTrue(conditionalOvernight?.localTagNotice?.contains("overnight", ignoreCase = true) == true)

        val noCampingAlone = overnightSleepingRuleFor(parkingWith(mapOf("camping" to "no")))
        assertTrue(noCampingAlone?.localTagNotice?.contains("no overnight", ignoreCase = true) == true)

        val conditionalCamping = overnightSleepingRuleFor(parkingWith(mapOf("camping:conditional" to "no @ (May-Sep)")))
        assertTrue(conditionalCamping?.localTagNotice?.contains("restrict overnight", ignoreCase = true) == true)

        val permitCamping = overnightSleepingRuleFor(parkingWith(mapOf("camping" to "permit")))
        assertTrue(permitCamping?.localTagNotice?.contains("restrict overnight", ignoreCase = true) == true)

        // camping=no with overnight=yes is not an overnight ban; permit/conditional camping restricts rather than bans.
        val noCampingWithOvernightYes =
            overnightSleepingRuleFor(parkingWith(mapOf("overnight" to "yes", "camping" to "no")))
        assertEquals("OpenStreetMap tags: no camping here.", noCampingWithOvernightYes?.localTagNotice)

        val prohibitedCampingWithOvernightYes =
            overnightSleepingRuleFor(parkingWith(mapOf("overnight" to "yes", "camping" to "prohibited")))
        assertEquals("OpenStreetMap tags: no camping here.", prohibitedCampingWithOvernightYes?.localTagNotice)

        val permitCampingWithOvernightYes =
            overnightSleepingRuleFor(parkingWith(mapOf("overnight" to "yes", "camping" to "permit")))
        assertEquals("OpenStreetMap tags restrict camping here.", permitCampingWithOvernightYes?.localTagNotice)

        val conditionalCampingWithOvernightYes =
            overnightSleepingRuleFor(
                parkingWith(mapOf("overnight" to "yes", "camping:conditional" to "no @ (May-Sep)")),
            )
        assertEquals("OpenStreetMap tags restrict camping here.", conditionalCampingWithOvernightYes?.localTagNotice)

        val inlineConditionalCampingWithOvernightYes =
            overnightSleepingRuleFor(
                parkingWith(mapOf("overnight" to "yes", "camping" to "no @ (May-Sep)")),
            )
        assertEquals("OpenStreetMap tags restrict camping here.", inlineConditionalCampingWithOvernightYes?.localTagNotice)

        for (tag in listOf(
            "motorhome" to "no",
            "motorhome" to "discouraged",
            "access" to "private",
            "access" to "permit",
            "access" to "residents",
            "motor_vehicle" to "no",
            "vehicle" to "permit",
            "access:conditional" to "no @ (22:00-06:00)",
            "motor_vehicle:conditional" to "residents @ (Mo-Fr)",
        )) {
            val restricted = overnightSleepingRuleFor(parkingWith(mapOf(tag)))
            assertNotNull(restricted?.localTagNotice, "Expected notice for $tag")
            assertTrue("restrict" in restricted.localTagNotice.lowercase(), "Unexpected notice for $tag: ${restricted.localTagNotice}")
        }

        // Uncovered country still shows the one-line OSM tag notice with no country summary or source.
        val uncoveredWithTag =
            overnightSleepingRuleFor(
                parkingWith(
                    facts = mapOf("access:conditional" to "no @ (22:00-06:00)"),
                    country = "KE",
                    state = null,
                ),
            )
        assertNotNull(uncoveredWithTag)
        assertNull(uncoveredWithTag.regionLabel)
        assertNull(uncoveredWithTag.summary)
        assertNull(uncoveredWithTag.source)
        assertNotNull(uncoveredWithTag.localTagNotice)
    }

    @Test
    fun explicitAddrStateAcceptsIsoAndNamedSwissCantons() {
        val viaIso =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/3",
                        name = "Parkplatz",
                        point = GeoPoint(47.05, 8.31),
                        osm = OsmId(OsmType.Node, 3),
                        source = PlaceSource.Map,
                        category = "Parking",
                        facts = mapOf("amenity" to "parking", "addr:country" to "CH", "addr:state" to "CH-OW"),
                    ),
            )
        assertEquals("Canton Obwalden, Switzerland", overnightSleepingRuleFor(viaIso)?.regionLabel)

        val viaName =
            viaIso.copy(
                place = viaIso.place.copy(facts = mapOf("amenity" to "parking", "addr:country" to "CH", "is_in:state" to "Ticino")),
            )
        assertEquals("Canton Ticino, Switzerland", overnightSleepingRuleFor(viaName)?.regionLabel)
    }

    @Test
    fun swissCantonsParseRequiresAll26CantonsAndFiniteCoordinates() {
        val missingCantonsTsv =
            """
            C	OW
            P	8.35,46.78,8.45,46.85	8.35,46.78;8.45,46.78;8.45,46.85;8.35,46.85
            C	NW
            P	8.25,46.75,8.55,47.00	8.25,46.75;8.55,46.75;8.55,47.00;8.25,47.00
            H	8.35,46.78;8.45,46.78;8.45,46.85;8.35,46.85
            """.trimIndent()
        assertNull(SwissCantons.parse(missingCantonsTsv))
        assertNull(SwissCantons.parse(""))
        assertNull(SwissCantons.parse("not valid tsv"))

        val all26ValidTsv =
            buildString {
                for ((index, code) in SWISS_CANTON_NAMES.keys.sorted().withIndex()) {
                    val lon = 6.0 + index * 0.1
                    appendLine("C\t$code")
                    appendLine("P\t$lon,46.8,${lon + 0.05},46.85\t$lon,46.8;${lon + 0.05},46.8;${lon + 0.05},46.85;$lon,46.85")
                }
            }
        val parsed = SwissCantons.parse(all26ValidTsv)
        assertNotNull(parsed)
        assertEquals(26, parsed.size)

        val withNaN = all26ValidTsv.replaceFirst("6.0,46.8,6.05,46.85", "NaN,46.8,6.05,46.85")
        assertNull(SwissCantons.parse(withNaN))

        val withInfinity = all26ValidTsv.replaceFirst("6.0,46.8;", "Infinity,46.8;")
        assertNull(SwissCantons.parse(withInfinity))

        val withUnknownCanton = all26ValidTsv + "C\tXX\nP\t7.0,47.0,7.1,47.1\t7.0,47.0;7.1,47.0;7.1,47.1;7.0,47.1\n"
        assertNull(SwissCantons.parse(withUnknownCanton))

        SwissCantons.clearLoadedForTest()
        assertNull(SwissCantons.cantonCodeIfLoaded(GeoPoint(47.05, 8.31)))
        assertNull(SwissCantons.cantonCodeIfLoaded(GeoPoint(52.52, 13.40)))
    }

    @Test
    fun pinakesCardFactsOverrideOlderKeptAndSearchFactsWhileLocalOsmEditOverridesBoth() {
        val base =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/way/701",
                        name = "Bahnhofparking",
                        point = null,
                        osm = OsmId(OsmType.Way, 701),
                        source = PlaceSource.Map,
                        category = "Parking",
                        facts = mapOf("amenity" to "parking", "overnight" to "yes", "addr:state" to "AG"),
                    ),
                keptDetails =
                    KeptDetails(
                        facts = mapOf("amenity" to "parking", "overnight" to "yes", "addr:state" to "ZH"),
                        fetchedAt = 1_000L,
                    ),
                card =
                    PlaceCardInfo(
                        id = "card-701",
                        uri = "https://www.openstreetmap.org/way/701",
                        name = "Bahnhofparking",
                        type = "ParkingFacility",
                        category = "amenity/parking",
                        address = null,
                        lat = null,
                        lon = null,
                        description = null,
                        image = null,
                        credits = emptyList(),
                        attribution = null,
                        alsoOn = emptyList(),
                        refs = emptyList(),
                        collections = 0,
                        facts =
                            mapOf(
                                "amenity" to "parking",
                                "addr:country" to "CH",
                                "addr:state" to "LU",
                                "overnight" to "no",
                            ),
                    ),
            )
        // Pinakes card carried no OsmDetails fields (so cardOsm is null), yet its newer tags must
        // override stale keptDetails and place.facts on colliding keys.
        assertNull(base.osm)
        val fromCard = overnightSleepingRuleFor(base)
        assertEquals("Canton Luzern, Switzerland", fromCard?.regionLabel)
        assertNotNull(fromCard?.localTagNotice)

        // Optimistic local OSM edit overrides card.facts.
        val edited =
            base.copy(
                localOsmEdit =
                    LocalOsmEdit(
                        osm = OsmId(OsmType.Way, 701),
                        patch =
                            OsmEditPatch(
                                setTags = mapOf("addr:state" to "ZG"),
                                removeTags = setOf("overnight"),
                            ),
                        sent = false,
                        editedAt = 1_000L,
                    ),
            )
        val afterEdit = overnightSleepingRuleFor(edited)
        assertEquals("Canton Zug, Switzerland", afterEdit?.regionLabel)
        assertNull(afterEdit?.localTagNotice)
    }
}
