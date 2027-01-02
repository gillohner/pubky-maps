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
    fun allCoveredRulesHaveSourceDateSignsNoticeAndNeverClaimAllowedHere() {
        val codes =
            listOf(
                "CH" to null,
                "LI" to null,
                "DE" to null,
                "FR" to null,
                "IT" to null,
                "AT" to null,
                "ES" to null,
                "PT" to null,
                "NL" to null,
                "BE" to null,
                "GB" to null,
                "NO" to null,
                "SE" to null,
                "US" to null,
                "CA" to null,
                "AU" to null,
                "NZ" to null,
                "JP" to null,
            ) + SWISS_CANTON_NAMES.keys.map { "CH" to it }

        for ((cc, canton) in codes) {
            val rule = overnightSleepingRuleFor(cc, canton)
            assertFalse(rule.regionLabel.isNullOrBlank(), "Missing regionLabel for $cc/$canton")
            assertFalse(rule.source.isNullOrBlank(), "Missing source for $cc/$canton")
            assertFalse(rule.checkedDate.isNullOrBlank(), "Missing checkedDate for $cc/$canton")
            assertFalse("allowed here" in rule.summary.lowercase(), "Must never say 'allowed here' for $cc/$canton")
            assertTrue("signs" in rule.summary.lowercase(), "Must state signs win for $cc/$canton")
        }
    }

    @Test
    fun luzernExplainsConflictingSourcesAndNeverSaysAllowedHere() {
        val rule = overnightSleepingRuleFor("CH", "LU")
        assertEquals("Canton Luzern, Switzerland", rule.regionLabel)
        assertTrue("conflict" in rule.summary.lowercase())
        assertTrue("TCS" in rule.summary)
        assertTrue("municipal" in rule.summary.lowercase())
        assertTrue("signs" in rule.summary.lowercase())
        assertFalse("allowed here" in rule.summary.lowercase())
        assertTrue((rule.source ?: "").contains("TCS"))
        assertNotNull(rule.sourceUrl)
        assertNotNull(rule.checkedDate)
    }

    @Test
    fun nonCoveredCountryAndNullCountryReturnPlainGlobalFallbackWithoutErrorOrFakeSource() {
        for (cc in listOf("KE", "BR", "TH", "AE", null)) {
            val rule = overnightSleepingRuleFor(cc)
            assertNull(rule.regionLabel)
            assertNull(rule.source)
            assertNull(rule.checkedDate)
            assertFalse("allowed here" in rule.summary.lowercase())
            assertTrue("signs" in rule.summary.lowercase())
        }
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
    fun restrictingOsmTagsAddLocalTagNoticeWhilePermissiveMotorhomeTagDoesNot() {
        fun parkingWith(facts: Map<String, String>) =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/way/2",
                        name = "Parkplatz",
                        point = GeoPoint(47.05, 8.31),
                        osm = OsmId(OsmType.Way, 2),
                        source = PlaceSource.Map,
                        category = "Parking",
                        facts = facts + ("amenity" to "parking") + ("addr:country" to "CH") + ("addr:state" to "LU"),
                    ),
            )

        assertNull(overnightSleepingRuleFor(parkingWith(mapOf("motorhome" to "yes")))?.localTagNotice)
        val noOvernight = overnightSleepingRuleFor(parkingWith(mapOf("overnight" to "no")))
        assertNotNull(noOvernight?.localTagNotice)
        assertTrue(noOvernight.localTagNotice.contains("no overnight", ignoreCase = true))

        val noCamping = overnightSleepingRuleFor(parkingWith(mapOf("camping" to "no")))
        assertNotNull(noCamping?.localTagNotice)

        val noMotorhome = overnightSleepingRuleFor(parkingWith(mapOf("motorhome" to "no")))
        assertNotNull(noMotorhome?.localTagNotice)

        val privateAccess = overnightSleepingRuleFor(parkingWith(mapOf("access" to "private")))
        assertNotNull(privateAccess?.localTagNotice)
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
                place = viaIso.place.copy(facts = mapOf("amenity" to "parking", "addr:country" to "CH", "addr:state" to "Ticino")),
            )
        assertEquals("Canton Ticino, Switzerland", overnightSleepingRuleFor(viaName)?.regionLabel)
    }

    @Test
    fun swissCantonsParseHandlesEnclavesHolesAndOutOfBoundsSafely() {
        val tsv =
            """
            C	OW
            P	8.35,46.78,8.45,46.85	8.35,46.78;8.45,46.78;8.45,46.85;8.35,46.85
            C	NW
            P	8.25,46.75,8.55,47.00	8.25,46.75;8.55,46.75;8.55,47.00;8.25,47.00
            H	8.35,46.78;8.45,46.78;8.45,46.85;8.35,46.85
            """.trimIndent()
        val parsed = SwissCantons.parse(tsv)
        assertEquals(listOf("OW", "NW"), parsed.map { it.code })
        // Enclave smaller polygon sorts first.
        assertTrue(parsed[0].polygons[0].contains(8.40, 46.82))
        assertFalse(parsed[1].polygons[0].contains(8.40, 46.82))
        assertTrue(parsed[1].polygons[0].contains(8.36, 46.95))

        SwissCantons.clearLoadedForTest()
        assertNull(SwissCantons.cantonCodeIfLoaded(GeoPoint(47.05, 8.31)))
        assertNull(SwissCantons.cantonCodeIfLoaded(GeoPoint(52.52, 13.40)))
    }

    @Test
    fun pinakesCardFactsWithoutOsmDetailsAndLocalOsmEditStillDriveCarParkRuleAndNotice() {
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
                        facts = mapOf("amenity" to "parking"),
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
        // Pinakes card carried no OsmDetails fields (so cardOsm is null), yet its tags must not be
        // shadowed by place.facts {"amenity": "parking"}.
        assertNull(base.osm)
        val fromCard = overnightSleepingRuleFor(base)
        assertEquals("Canton Luzern, Switzerland", fromCard?.regionLabel)
        assertNotNull(fromCard?.localTagNotice)

        // Optimistic local OSM edit overrides addr:state and clears overnight=no.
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
