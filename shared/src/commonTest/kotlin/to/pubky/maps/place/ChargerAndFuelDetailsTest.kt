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
        assertEquals(listOf("Diesel", "HGV diesel", "Petrol 95", "E10", "LPG", "AdBlue"), fuelStation.fuels)
        assertEquals("Free", fuelStation.fee)
        // `payment:cards` is omitted when `payment:credit_cards` is already listed.
        assertEquals(listOf("Cash", "Credit cards", "DKV"), fuelStation.payments)
        assertEquals(
            "Diesel, HGV diesel, Petrol 95, E10, LPG, AdBlue · Free · Cash, Credit cards, DKV",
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
}
