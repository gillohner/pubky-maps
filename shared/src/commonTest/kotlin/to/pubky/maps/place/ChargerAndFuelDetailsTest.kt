package to.pubky.maps.place

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChargerAndFuelDetailsTest {
    @Test
    fun chargerSocketsParseCountsOutputsOrderingAndIgnoreAbsentTags() {
        val details =
            assertNotNull(
                OsmDetails.from(
                    mapOf(
                        "amenity" to "charging_station",
                        "operator" to "Ionity",
                        "fee" to "yes",
                        "charge" to "0.69 EUR/kWh",
                        "payment:contactless" to "yes",
                        "payment:app" to "yes",
                        "payment:cards" to "yes",
                        "socket:type2" to "4",
                        "socket:type2:output" to "11 kW;22kW",
                        "socket:type2_combo" to "2",
                        "socket:type2_combo:output" to "150 kW",
                        "socket:chademo" to "yes",
                        "socket:chademo:output" to "50",
                        "socket:schuko" to "1",
                        "socket:schuko:output" to "3,7 kW",
                        "socket:type1" to "no",
                        "socket:type1:output" to "7.4 kW",
                        "socket:gb_dc" to "2",
                    ),
                ),
            )
        assertEquals(
            listOf(
                ChargerSocket("type2_combo", "CCS", count = 2, powerKw = 150.0),
                ChargerSocket("chademo", "CHAdeMO", count = null, powerKw = 50.0),
                ChargerSocket("type2", "Type 2", count = 4, powerKw = 22.0),
                ChargerSocket("schuko", "Schuko", count = 1, powerKw = 3.7),
                ChargerSocket("gb_dc", "Gb dc", count = 2, powerKw = null),
            ),
            details.sockets,
        )
        assertEquals(
            listOf("2× CCS 150 kW", "CHAdeMO 50 kW", "4× Type 2 22 kW", "1× Schuko 3.7 kW", "2× Gb dc"),
            details.sockets.map { it.displayText() },
        )
        assertEquals("Ionity", details.operator)
        assertEquals("Paid (0.69 EUR/kWh)", details.fee)
        assertEquals(listOf("Contactless", "Cards", "App"), details.payments)
    }

    @Test
    fun chargerFilterChecksMatchingSocketPowerWhenBothPlugAndMinKwAreSet() {
        val details =
            assertNotNull(
                OsmDetails.from(
                    mapOf(
                        "socket:type2_combo" to "2",
                        "socket:type2_combo:output" to "150 kW",
                        "socket:type2" to "2",
                        "socket:type2:output" to "22 kW",
                    ),
                ),
            )
        assertTrue(details.matchesChargerFilter(plugKey = null, minPowerKw = null))
        assertTrue(details.matchesChargerFilter(plugKey = "type2_combo", minPowerKw = 150))
        assertTrue(details.matchesChargerFilter(plugKey = "type2", minPowerKw = 22))
        assertTrue(details.matchesChargerFilter(plugKey = null, minPowerKw = 150))
        assertFalse(details.matchesChargerFilter(plugKey = "type2", minPowerKw = 50))
        assertFalse(details.matchesChargerFilter(plugKey = "chademo", minPowerKw = null))
        assertFalse(details.matchesChargerFilter(plugKey = null, minPowerKw = 300))
    }

    @Test
    fun fuelDetailsIncludeDieselPetrolLpgAdBluePaymentsAndFreeOrPaidFee() {
        val fuelStation =
            assertNotNull(
                OsmDetails.from(
                    mapOf(
                        "amenity" to "fuel",
                        "operator" to "Shell",
                        "fuel:diesel" to "yes",
                        "fuel:HGV_diesel" to "yes",
                        "fuel:octane_95" to "yes",
                        "fuel:octane_91" to "yes",
                        "fuel:octane_92" to "yes",
                        "fuel:octane_87" to "yes",
                        "fuel:e10" to "yes",
                        "fuel:lpg" to "yes",
                        "fuel:adblue" to "yes",
                        "fuel:cng" to "no",
                        "payment:cash" to "yes",
                        "payment:credit_cards" to "yes",
                        "payment:cards" to "yes",
                        "payment:dkv" to "yes",
                        "fee" to "no",
                    ),
                ),
            )
        assertEquals(
            listOf("Diesel", "HGV diesel", "Petrol 95", "E10", "Petrol 91", "Petrol 92", "Petrol 87", "LPG", "AdBlue"),
            fuelStation.fuels,
        )
        assertEquals("Free", fuelStation.fee)
        // `payment:cards` is omitted when `payment:credit_cards` is already listed.
        assertEquals(listOf("Cash", "Credit cards", "DKV"), fuelStation.payments)
        assertEquals(
            "Diesel, HGV diesel, Petrol 95, E10, Petrol 91, Petrol 92, Petrol 87, LPG, AdBlue · Free · Cash, Credit cards, DKV",
            chargerFuelSummaryText(
                title = "Shell",
                isChargingStation = false,
                isFuelStation = true,
                osm = fuelStation,
            ),
        )
    }

    @Test
    fun listSummaryShowsPlugNotKnownOnlyForChargingStationsWithoutSockets() {
        assertEquals(
            PLUG_NOT_KNOWN,
            chargerFuelSummaryText(
                title = "Town Charger",
                isChargingStation = true,
                isFuelStation = false,
                osm = null,
            ),
        )
        assertNull(
            chargerFuelSummaryText(
                title = "Town Charger",
                isChargingStation = true,
                isFuelStation = false,
                osm = null,
                includeMissingPlug = false,
            ),
        )
        assertNull(
            chargerFuelSummaryText(
                title = "Café Odeon",
                isChargingStation = false,
                isFuelStation = false,
                osm = OsmDetails.from(mapOf("operator" to "Odeon", "payment:cash" to "yes")),
            ),
        )
    }

    @Test
    fun parsePowerKwHandlesOsmTaginfoValuesAndRejectsOtherUnits() {
        val rejected =
            listOf(
                "32 A",
                "32A",
                "6.5/150A",
                "43MW",
                "?",
                "yes",
                "unknown",
                "xx kW",
                "22 kVA",
                "22 kWh",
                "150 kWh",
                "1500",
                "2999",
                "30 W",
                "22 kVA; 50",
                "unknown 50",
            )
        for (raw in rejected) {
            assertNull(parsePowerKw(raw), "expected null for '$raw'")
        }

        val expected =
            listOf(
                "11 - 22 kW" to 22.0,
                "3.7 - 11 kw" to 11.0,
                "7-22 kW" to 22.0,
                "5,5 - 11 kW" to 11.0,
                "2x22kW" to 22.0,
                "2×22kW" to 22.0,
                "1x 43kW;4x 22kW" to 43.0,
                "1× 43kW;4× 22kW" to 43.0,
                "1x22kW/2x11kW" to 22.0,
                "1×22kW/2×11kW" to 22.0,
                "11+22 kW" to 22.0,
                "320 kW / 160 kW" to 320.0,
                "150 kW, 300 kW" to 300.0,
                "18 kW; 22 kVA" to 18.0,
                "50 kW DC" to 50.0,
                "HPC 300kW" to 300.0,
                "22kW (11kW)" to 22.0,
                "22" to 22.0,
                "150" to 150.0,
                "1000" to 1000.0,
                "22000" to 22.0,
                "7400" to 7.4,
                "3000" to 3.0,
                "unknown 50 kW" to 50.0,
            )
        for ((raw, kw) in expected) {
            assertEquals(kw, parsePowerKw(raw), "wrong kW for '$raw'")
        }

        val watts22144 = assertNotNull(parsePowerKw("22144"))
        assertEquals(22.1, watts22144, 0.05)
        assertEquals("22.1 kW", formatPowerKw(watts22144))
    }

    @Test
    fun feeTextTreatsFreeNoneAndZeroChargeAsFreeUnlessFeeIsYes() {
        assertEquals("Free", OsmDetails.feeText(mapOf("charge" to "free")))
        assertEquals("Free", OsmDetails.feeText(mapOf("charge" to "none")))
        assertEquals("Free", OsmDetails.feeText(mapOf("charge" to "0")))
        assertEquals("Free", OsmDetails.feeText(mapOf("charge" to "0.00")))
        assertEquals("Paid", OsmDetails.feeText(mapOf("fee" to "yes", "charge" to "free")))
        assertEquals("Paid", OsmDetails.feeText(mapOf("fee" to "yes", "charge" to "none")))
        assertEquals("Paid", OsmDetails.feeText(mapOf("fee" to "yes", "charge" to "0")))
        assertEquals("Paid (0.69 EUR/kWh)", OsmDetails.feeText(mapOf("fee" to "yes", "charge" to "0.69 EUR/kWh")))
        assertEquals("Free", OsmDetails.feeText(mapOf("fee" to "no", "charge" to "free")))
    }

    @Test
    fun osmDetailsFromCountsVegetarianSocketsFuelsFeeAndPaymentsAsNonEmpty() {
        val vegOnly = assertNotNull(OsmDetails.from(mapOf("diet:vegetarian" to "yes")))
        assertEquals(Vegetarian.Yes, vegOnly.vegetarian)
        assertTrue(vegOnly.hasDetailRows)
        assertFalse(vegOnly.isEmpty)

        val socketOnly = assertNotNull(OsmDetails.from(mapOf("socket:type2" to "2")))
        assertEquals(1, socketOnly.sockets.size)
        assertTrue(socketOnly.hasDetailRows)
        assertFalse(socketOnly.isEmpty)

        val fuelOnly = assertNotNull(OsmDetails.from(mapOf("fuel:lpg" to "yes")))
        assertEquals(listOf("LPG"), fuelOnly.fuels)
        assertTrue(fuelOnly.hasDetailRows)
        assertFalse(fuelOnly.isEmpty)

        val feeOnly = assertNotNull(OsmDetails.from(mapOf("fee" to "no")))
        assertEquals("Free", feeOnly.fee)
        assertTrue(feeOnly.hasDetailRows)
        assertFalse(feeOnly.isEmpty)

        val paymentOnly =
            assertNotNull(
                OsmDetails.from(
                    mapOf(
                        "payment:cash" to "yes",
                        "payment:credit_cards" to "yes",
                        "payment:debit_cards" to "yes",
                        "payment:contactless" to "yes",
                    ),
                ),
            )
        assertEquals(listOf("Cash", "Credit cards", "Debit cards", "Contactless"), paymentOnly.payments)
        assertTrue(paymentOnly.hasDetailRows)
        assertFalse(paymentOnly.isEmpty)
    }
}
