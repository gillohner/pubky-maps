package to.pubky.maps.write

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The Bookmarks page says once where its rows are kept; a row is marked only where it differs or waits. */
class KeptMarksTest {
    @Test
    fun aPageIsKeptWhereMoreThanHalfOfItsRowsAre() {
        assertNull(pageKept(emptyList()))
        assertEquals(Kept.Private, pageKept(listOf(Kept.Private, Kept.Private, Kept.Phone)))
        assertEquals(Kept.Public, pageKept(listOf(Kept.Public, Kept.Public, Kept.Private)))
        assertEquals(Kept.Phone, pageKept(listOf(Kept.Phone)))
    }

    @Test
    fun withoutAKindThatHoldsMostRowsEachRowKeepsItsBadge() {
        assertNull(pageKept(listOf(Kept.Public, Kept.Phone)))
        assertNull(pageKept(listOf(Kept.Public, Kept.Phone, Kept.Private)))
        assertNull(pageKept(listOf(Kept.Public, Kept.Public, Kept.Phone, Kept.Phone)))
    }

    @Test
    fun thePageLineSaysWhereAndWhetherRowsDiffer() {
        assertEquals("Kept on your homeserver, not public.", keptPageText(Kept.Private, others = false))
        assertEquals("Kept only on this phone, unless a row says otherwise.", keptPageText(Kept.Phone, others = true))
        assertEquals("Public: anyone can read them.", keptPageText(Kept.Public, others = false))
    }

    @Test
    fun aRowSaysItsFactsAndWhetherItWaits() {
        assertEquals("2 places", rowFactsText("2 places", pending = false))
        assertEquals("2 places\u00A0· not sent yet", rowFactsText("2 places", pending = true))
        assertEquals("Not sent yet", rowFactsText(null, pending = true))
    }
}
