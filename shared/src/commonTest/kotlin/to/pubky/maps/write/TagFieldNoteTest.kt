package to.pubky.maps.write

import kotlin.test.Test
import kotlin.test.assertEquals

/** The line under the Tag page's field counts the tag it makes, as the other write fields count theirs. */
class TagFieldNoteTest {
    @Test
    fun anEmptyFieldSaysWhatToTypeAndItsLimit() {
        assertEquals(TagFieldNote("One word or a few. 0\u00A0/\u00A020", error = false), tagFieldNote(""))
        // Only the spec's whitespace is no tag yet, and no error.
        assertEquals(TagFieldNote("One word or a few. 0\u00A0/\u00A020", error = false), tagFieldNote(" ${Char(0x3000)}"))
    }

    @Test
    fun aTagTypedAsItIsSentIsCounted() {
        assertEquals(TagFieldNote("One word or a few. 4\u00A0/\u00A020", error = false), tagFieldNote("cozy"))
        assertEquals(TagFieldNote("One word or a few. 20\u00A0/\u00A020", error = false), tagFieldNote("a".repeat(20)))
        // Whitespace around it is trimmed, so it is not counted.
        assertEquals(TagFieldNote("One word or a few. 4\u00A0/\u00A020", error = false), tagFieldNote("  cozy "))
    }

    @Test
    fun aFoldedTagIsNamedAndItsOwnLengthCounted() {
        assertEquals(TagFieldNote("Tagged as “cafe-creme”. 10\u00A0/\u00A020", error = false), tagFieldNote("Café crème"))
        // ß folds to two letters, which count against the limit; the colon is dropped and not counted.
        assertEquals(TagFieldNote("Tagged as “strasse”. 7\u00A0/\u00A020", error = false), tagFieldNote("Straße:"))
    }

    @Test
    fun charactersAreCountedAsTheSpecCountsThem() {
        // One code point each, though an emoji is two UTF-16 chars.
        assertEquals(TagFieldNote("One word or a few. 2\u00A0/\u00A020", error = false), tagFieldNote("咖啡"))
        assertEquals(TagFieldNote("One word or a few. 1\u00A0/\u00A020", error = false), tagFieldNote("🍰"))
    }

    @Test
    fun aTagThatCannotBeSentSaysWhyInRed() {
        assertEquals(
            TagFieldNote("A tag has at most 20 characters (21 now).", error = true),
            tagFieldNote("a".repeat(21)),
        )
        assertEquals(TagFieldNote("Type a word for the tag.", error = true), tagFieldNote(":,"))
    }
}
