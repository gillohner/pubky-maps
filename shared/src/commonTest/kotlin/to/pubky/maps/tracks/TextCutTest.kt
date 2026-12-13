package to.pubky.maps.tracks

import kotlin.test.Test
import kotlin.test.assertEquals

class TextCutTest {
    /** [text] cut at [end] as [cutEnd] places it. */
    private fun cut(
        text: String,
        end: Int,
    ) = text.take(cutEnd(text, end))

    @Test
    fun plainTextIsCutWhereAsked() {
        assertEquals("abc", cut("abcdef", 3))
        assertEquals("", cut("abc", 0))
        assertEquals("abc", cut("abc", 5))
    }

    @Test
    fun anEmojiIsNotCutInTwo() {
        // 😀 is two UTF-16 units.
        assertEquals("a", cut("a\uD83D\uDE00b", 2))
        assertEquals("a\uD83D\uDE00", cut("a\uD83D\uDE00b", 3))
    }

    @Test
    fun aJoinedEmojiStaysWhole() {
        // 👨\u200D👩\u200D👧: man, joiner, woman, joiner, girl.
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67"
        val text = "a$family" + "b"
        for (end in 2..family.length) assertEquals("a", cut(text, end), "end $end")
        assertEquals("a$family", cut(text, 1 + family.length))
    }

    @Test
    fun aSkinToneStaysWithItsEmoji() {
        // 👍🏽: thumbs up, medium skin tone.
        val thumb = "\uD83D\uDC4D\uD83C\uDFFD"
        assertEquals("a", cut("a$thumb", 3))
        assertEquals("a", cut("a$thumb", 4))
        assertEquals("a$thumb", cut("a$thumb", 5))
    }

    @Test
    fun aFlagIsNotCutBetweenItsLetters() {
        // 🇨🇭🇩🇪: two flags of two regional indicators each, two units per indicator.
        val swiss = "\uD83C\uDDE8\uD83C\uDDED"
        val german = "\uD83C\uDDE9\uD83C\uDDEA"
        val text = "a$swiss$german"
        assertEquals("a", cut(text, 3))
        assertEquals("a$swiss", cut(text, 5))
        assertEquals("a$swiss", cut(text, 7))
        assertEquals("a$swiss$german", cut(text, 9))
    }

    @Test
    fun aSubdivisionFlagKeepsItsTags() {
        // England's flag: a black flag, the tags g b e n g, a cancel tag.
        val england = "\uD83C\uDFF4" + listOf(0x67, 0x62, 0x65, 0x6E, 0x67, 0x7F).joinToString("") { "\uDB40" + (0xDC00 + it).toChar() }
        assertEquals("a", cut("a${england}b", 5))
        assertEquals("a$england", cut("a${england}b", 1 + england.length))
    }

    @Test
    fun accentsSelectorsAndKeycapsStayWithTheirCharacter() {
        // e and a combining acute accent.
        assertEquals("ab", cut("abe\u0301", 3))
        // ❤\uFE0F: a heart and its emoji selector.
        assertEquals("a", cut("a\u2764\uFE0F", 2))
        // 1\uFE0F\u20E3: a digit, its selector, the keycap.
        assertEquals("a", cut("a1\uFE0F\u20E3", 3))
    }

    @Test
    fun aCharacterFromTheTextsStartIsCutOnlyBetweenCodePoints() {
        // Nothing whole fits before the cut, so it keeps what it can.
        val accents = "e" + "\u0301".repeat(10)
        assertEquals("e\u0301\u0301", cut(accents, 3))
        val family = "\uD83D\uDC68\u200D\uD83D\uDC69"
        assertEquals("\uD83D\uDC68\u200D", cut(family, 4))
        assertEquals("", cut(family, 1))
    }
}
