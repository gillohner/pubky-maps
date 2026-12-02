package to.pubky.maps.write

import kotlin.test.Test
import kotlin.test.assertEquals

/** A collection's description is counted and kept as the spec and pubky.app read it. */
class ListDescriptionTest {
    @Test
    fun theLengthIsTheSpecsCharactersOfTheTextSent() {
        assertEquals(14, descriptionLength("Worth the walk"))
        assertEquals(14, descriptionLength("  Worth the walk \n"), "the spaces around it are not sent")
        assertEquals(3, descriptionLength("☕🍰🥐"), "an emoji is one character, as the spec counts code points")
        assertEquals(LIST_DESCRIPTION_MAX, descriptionLength("🍰".repeat(LIST_DESCRIPTION_MAX)))
    }

    @Test
    fun aBlankDescriptionIsNone() {
        assertEquals(null, listDescription(null))
        assertEquals(null, listDescription(" \n "))
        assertEquals("Worth the walk", listDescription(" Worth the walk "))
    }

    @Test
    fun theTrimIsTheSpecsWhitespaceNotKotlins() {
        assertEquals(null, listDescription("\u0085"), "next line is the spec's whitespace: a description of only it is none")
        assertEquals("Worth the walk", listDescription("\u0085Worth the walk\u3000\u00A0"))
        assertEquals(0, descriptionLength("\u0085 \u2028"))
        assertEquals(
            "\u001FWorth\u001F",
            listDescription("\u001FWorth\u001F"),
            "U+001F is no spec whitespace, so it is sent as typed (Kotlin's trim drops it)",
        )
        assertEquals("\u200BWorth\uFEFF", listDescription("\u200BWorth\uFEFF"), "nor are zero-width space and BOM")
    }

    @Test
    fun aNameIsTrimmedAndCountedAsTheSpecDoes() {
        assertEquals(null, listName("\u0085"), "a name of only the spec's whitespace is blank")
        assertEquals(null, listName(" \u3000\n"))
        assertEquals("Coffee", listName("\u0085 Coffee\u2029"))
        assertEquals(6, nameLength("  Coffee "), "the spaces around it are not sent")
        assertEquals(60, nameLength("🍰".repeat(60)), "an emoji is one character, as the spec counts code points")
    }
}
