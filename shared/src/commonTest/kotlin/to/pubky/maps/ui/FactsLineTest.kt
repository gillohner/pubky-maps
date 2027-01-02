package to.pubky.maps.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class FactsLineTest {
    @Test
    fun factsAreJoinedWithADotThatStaysWithTheFactBefore() {
        assertEquals("2 places\u00A0· not sent yet", factsLine("2 places", "not sent yet"))
        assertEquals("Car\u00A0· 1.4 km\u00A0· 5 min", factsLine("Car", "1.4 km", "5 min"))
    }

    @Test
    fun missingFactsLeaveNoDot() {
        assertEquals("2 places", factsLine("2 places", null))
        assertEquals("not sent yet", factsLine(null, "not sent yet"))
        assertEquals("", factsLine(null, null))
    }

    @Test
    fun factsJoinedElsewhereKeepTheirDotWithTheFactBefore() {
        assertEquals("Café\u00A0· Napfgasse 4, 8001 Zürich", keepFactSeparators("Café · Napfgasse 4, 8001 Zürich"))
        assertEquals("Café\u00A0· Zürich", keepFactSeparators("Café\u00A0· Zürich"))
        assertEquals("Napfgasse 4", keepFactSeparators("Napfgasse 4"))
    }

    @Test
    fun aHostNameMayBreakOnlyAfterItsDot() {
        assertEquals("Occupancy: opentransportdata.\u200Bswiss", breakableAfterDots("Occupancy: opentransportdata.swiss"))
        assertEquals("api.\u200Btransitous.\u200Borg", breakableAfterDots("api.transitous.org"))
    }

    @Test
    fun numbersAndSentenceEndsKeepTheirDots() {
        assertEquals("Photos: Panoramax, CC BY-SA 4.0", breakableAfterDots("Photos: Panoramax, CC BY-SA 4.0"))
        assertEquals("Timetable: Transitous sources", breakableAfterDots("Timetable: Transitous sources"))
        assertEquals("Open. Closes 18:00.", breakableAfterDots("Open. Closes 18:00."))
    }

    @Test
    fun keepUnitSpacesHoldsNumbersToTheirUnitsWithoutTouchingModelNumbers() {
        assertEquals("Motorhomes allowed · Max length 8.5\u00A0m", keepUnitSpaces("Motorhomes allowed · Max length 8.5 m"))
        assertEquals("2× CCS 180\u00A0kW, 4× Type 2 22.1\u00A0kW", keepUnitSpaces("2× CCS 180 kW, 4× Type 2 22.1 kW"))
        assertEquals("Max height 12.5\u00A0ft", keepUnitSpaces("Max height 12.5 ft"))
    }

    @Test
    fun keepUnitSpacesHandlesPowerUnitsAnyCaseKwCurrencyCodesAndRelativeAges() {
        assertEquals(
            "Power hookup (3.6\u00A0kw, 16\u00A0A, 230\u00A0V, 500\u00A0W)",
            keepUnitSpaces("Power hookup (3.6 kw, 16 A, 230 V, 500 W)"),
        )
        assertEquals(
            "2× CEE red 16\u00A0A · CEE red 32\u00A0A",
            keepUnitSpaces("2× CEE red 16 A · CEE red 32 A"),
        )
        assertEquals(
            "14.49\u00A0kr/L · 300.9\u00A0ISK/L · 1.85\u00A0CHF · Paid (0.69\u00A0EUR/kWh)",
            keepUnitSpaces("14.49 kr/L · 300.9 ISK/L · 1.85 CHF · Paid (0.69 EUR/kWh)"),
        )
        assertEquals(
            "5\u00A0min ago · 3\u00A0h ago · 15 Nov 2026 · 2 a.m.",
            keepUnitSpaces("5 min ago · 3 h ago · 15 Nov 2026 · 2 a.m."),
        )
    }
}
