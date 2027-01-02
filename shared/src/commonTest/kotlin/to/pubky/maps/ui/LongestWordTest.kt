package to.pubky.maps.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class LongestWordTest {
    @Test
    fun splitBreakableWordsKeepsNonBreakingSpacesWhole() {
        assertEquals(listOf("13:02\u00A0+3"), splitBreakableWords("13:02\u00A0+3"))
        assertEquals(listOf("Pl.\u00A032", "Stop\u202FC"), splitBreakableWords("Pl.\u00A032 Stop\u202FC"))
        assertEquals(listOf("Rudolf-Brun-Brücke."), splitBreakableWords("Rudolf-Brun-Brücke."))
        assertEquals(listOf("U", "Turmstr.", "Pos.\u00A04"), splitBreakableWords(" U\tTurmstr.\nPos.\u00A04 "))
    }

    @Test
    fun splitBreakableWordsBreaksAtAZeroWidthSpace() {
        assertEquals(listOf("Search", "on", "Booking.", "com"), splitBreakableWords(breakableAfterDots("Search on Booking.com")))
        assertEquals(listOf("Booking.com"), splitBreakableWords("Booking.com"))
    }
}
