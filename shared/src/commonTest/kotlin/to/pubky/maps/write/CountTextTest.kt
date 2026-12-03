package to.pubky.maps.write

import kotlin.test.Test
import kotlin.test.assertEquals

class CountTextTest {
    /** No-break spaces around the slash, so a wrapping note never splits the count over two lines. */
    @Test
    fun aCountHoldsItsNumberAndItsLimitTogether() {
        assertEquals("16\u00A0/\u00A02000", countText(16, POST_MAX))
        assertEquals("0\u00A0/\u00A0100", countText(0, LIST_NAME_MAX))
        assertEquals("1001\u00A0/\u00A01000", countText(1001, ALT_MAX))
    }
}
