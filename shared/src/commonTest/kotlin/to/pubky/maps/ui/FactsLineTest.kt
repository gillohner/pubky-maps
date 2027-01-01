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
}
