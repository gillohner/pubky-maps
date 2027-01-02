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

    @Test
    fun keepUnitSpacesHoldsThreeCapitalsOnlyWhenTheyAreACurrencyCode() {
        assertEquals("Closed 15 MAI 2026 · 3 OKT · 1 DEZ · 7 GEN", keepUnitSpaces("Closed 15 MAI 2026 · 3 OKT · 1 DEZ · 7 GEN"))
        assertEquals("1× Type 2 CCS 22\u00A0kW · 2 LPG pumps · 4 CNG", keepUnitSpaces("1× Type 2 CCS 22 kW · 2 LPG pumps · 4 CNG"))
        assertEquals(
            "5\u00A0EUR · 1000\u00A0JPY · 30\u00A0THB · 100\u00A0KES · 15\u00A0AED/h · 12\u00A0BRL · 2.50\u00A0USD",
            keepUnitSpaces("5 EUR · 1000 JPY · 30 THB · 100 KES · 15 AED/h · 12 BRL · 2.50 USD"),
        )
        assertEquals("20\u00A0HRK · 10\u00A0BGN", keepUnitSpaces("20 HRK · 10 BGN"))
        assertEquals(
            "16\u00A0AMP · 3.7\u00A0KVA · 50\u00A0HZ · 230\u00A0VOLT · 230\u00A0VAC · 12\u00A0vdc · 22\u00A0kWh · 5\u00A0KWD",
            keepUnitSpaces("16 AMP · 3.7 KVA · 50 HZ · 230 VOLT · 230 VAC · 12 vdc · 22 kWh · 5 KWD"),
        )
    }

    @Test
    fun keepUnitSpacesHoldsDaysAndOsmPowerUnitsButNotClockOrDateWords() {
        assertEquals("2\u00A0days ago", keepUnitSpaces("2 days ago"))
        assertEquals("Reported 1\u00A0day before", keepUnitSpaces("Reported 1 day before"))
        assertEquals(
            "Power hookup (3.7\u00A0kVA, 50\u00A0Hz, 16\u00A0amp, 230\u00A0volt, 10\u00A0amps, 110\u00A0volts)",
            keepUnitSpaces("Power hookup (3.7 kVA, 50 Hz, 16 amp, 230 volt, 10 amps, 110 volts)"),
        )
        assertEquals(
            "3600\u00A0VA · 3.7\u00A0kva · 50\u00A0hz · 16\u00A0Amp · 230\u00A0Volts",
            keepUnitSpaces("3600 VA · 3.7 kva · 50 hz · 16 Amp · 230 Volts"),
        )
        assertEquals("Open from 2 A.M. · 16\u00A0A", keepUnitSpaces("Open from 2 A.M. · 16 A"))
        assertEquals("Walk 5\u00A0min.", keepUnitSpaces("Walk 5 min."))
        assertEquals("2 AUG · 2 APR · 3 Vienna", keepUnitSpaces("2 AUG · 2 APR · 3 Vienna"))
        assertEquals("Closed 15 MAY 2026 · 5\u00A0EUR", keepUnitSpaces("Closed 15 MAY 2026 · 5 EUR"))
        assertEquals("1 DEC · 3 JAN · 2.50\u00A0USD", keepUnitSpaces("1 DEC · 3 JAN · 2.50 USD"))
        assertEquals("2 dayshift", keepUnitSpaces("2 dayshift"))
    }
}
