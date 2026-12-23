package to.pubky.maps.write

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The line under the inline tag field shows only from 16 of 20 characters or when nothing usable is left. */
class TagFieldNoteTest {
    @Test
    fun anEmptyOrShortValidFieldShowsNoLineAndNormalisesSilently() {
        assertNull(inlineTagFeedback(""))
        // Only the spec's whitespace is no tag yet, and no error.
        assertNull(inlineTagFeedback(" ${Char(0x3000)}"))
        assertNull(inlineTagFeedback("cozy"))
        assertNull(inlineTagFeedback("Café crème"))
        assertNull(inlineTagFeedback("a".repeat(15)))
    }

    @Test
    fun aCounterAppearsFromSixteenOfTwentyCharacters() {
        assertEquals(InlineTagFeedback("16\u00A0/\u00A020", isError = false), inlineTagFeedback("a".repeat(16)))
        assertEquals(InlineTagFeedback("20\u00A0/\u00A020", isError = false), inlineTagFeedback("a".repeat(20)))
        // Whitespace around it is trimmed, so it is not counted.
        assertEquals(InlineTagFeedback("16\u00A0/\u00A020", isError = false), inlineTagFeedback("  " + "a".repeat(16) + " "))
        // ß folds to two letters, which count against the limit; the colon is dropped and not counted.
        assertEquals(InlineTagFeedback("17\u00A0/\u00A020", isError = false), inlineTagFeedback("Straße:" + "a".repeat(10)))
    }

    @Test
    fun charactersAreCountedAsTheSpecCountsThem() {
        // One code point each, though an emoji is two UTF-16 chars.
        assertNull(inlineTagFeedback("咖啡"))
        assertEquals(InlineTagFeedback("16\u00A0/\u00A020", isError = false), inlineTagFeedback("🍰".repeat(16)))
        assertEquals(InlineTagFeedback("21\u00A0/\u00A020", isError = true), inlineTagFeedback("🍰".repeat(21)))
    }

    @Test
    fun aTagThatCannotBeSentSaysWhyInRed() {
        assertEquals(InlineTagFeedback("21\u00A0/\u00A020", isError = true), inlineTagFeedback("a".repeat(21)))
        assertEquals(InlineTagFeedback("Type a word for the tag.", isError = true), inlineTagFeedback(":,"))
    }
}
