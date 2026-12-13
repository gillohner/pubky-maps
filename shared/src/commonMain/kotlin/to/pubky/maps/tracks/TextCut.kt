package to.pubky.maps.tracks

/**
 * Where [text] can be cut at [end] or before it without splitting a character as it shows: the
 * halves of a surrogate pair, a letter and its accents or variation selector, an emoji and its skin
 * tone, the emoji of a sequence joined by a zero-width joiner (👨‍👩‍👧), a flag's two letters (🇨🇭) or a
 * subdivision flag's tags (England's). A cut inside one goes back to its start; a cluster that starts
 * at the text's start (a run of accents, nothing before it to keep) is split only between code points.
 * A simplified form of Unicode's grapheme rules (UAX #29): anything after a joiner stays with it (a
 * cut falls earlier than the rules' at most), and marks count only in the first plane, as the common
 * library knows no character's category beyond it (a few scripts' marks there may still be cut off).
 */
internal fun cutEnd(
    text: String,
    end: Int,
): Int {
    if (end <= 0) return 0
    if (end >= text.length) return text.length
    var at = end
    while (at > 0 && joins(text, at)) at = codePointStart(text, at - 1)
    if (at > 0) return at
    // Nothing whole fits: split only between code points.
    return if (text[end].isLowSurrogate() && text[end - 1].isHighSurrogate()) end - 1 else end
}

/** True when the characters of [text] either side of [at] (0 < at < length) show as one. */
private fun joins(
    text: String,
    at: Int,
): Boolean {
    if (text[at].isLowSurrogate() && text[at - 1].isHighSurrogate()) return true
    val after = codePointAt(text, at)
    val before = codePointAt(text, codePointStart(text, at - 1))
    return when {
        before == ZERO_WIDTH_JOINER || extends(after) -> true
        isRegionalIndicator(before) && isRegionalIndicator(after) -> regionalIndicatorsBefore(text, at) % 2 == 1
        else -> false
    }
}

/** True when [code] belongs with the character before it: an accent or other mark, a selector, a skin tone, a tag, a joiner. */
private fun extends(code: Int): Boolean =
    code == ZERO_WIDTH_JOINER ||
        code in SKIN_TONES ||
        code in TAGS ||
        code in VARIATION_SELECTORS_SUPPLEMENT ||
        (code < 0x10000 && code.toChar().category in MARKS)

/** How many regional indicators (a flag's letters) come right before [at]; a flag is two of them, so an odd count ends inside one. */
private fun regionalIndicatorsBefore(
    text: String,
    at: Int,
): Int {
    var count = 0
    var i = at
    while (i > 0) {
        val start = codePointStart(text, i - 1)
        if (!isRegionalIndicator(codePointAt(text, start))) break
        count++
        i = start
    }
    return count
}

private fun isRegionalIndicator(code: Int): Boolean = code in 0x1F1E6..0x1F1FF

/** Where the code point that [at] is in starts: one back when [at] is the second half of a surrogate pair. */
private fun codePointStart(
    text: String,
    at: Int,
): Int = if (at > 0 && text[at].isLowSurrogate() && text[at - 1].isHighSurrogate()) at - 1 else at

/** The code point that starts at [at]: a surrogate pair read as one, a lone half as itself. */
private fun codePointAt(
    text: String,
    at: Int,
): Int {
    val high = text[at]
    if (high.isHighSurrogate() && at + 1 < text.length && text[at + 1].isLowSurrogate()) {
        return 0x10000 + ((high.code - 0xD800) shl 10) + (text[at + 1].code - 0xDC00)
    }
    return high.code
}

private const val ZERO_WIDTH_JOINER = 0x200D
private val SKIN_TONES = 0x1F3FB..0x1F3FF
private val TAGS = 0xE0020..0xE007F
private val VARIATION_SELECTORS_SUPPLEMENT = 0xE0100..0xE01EF

/** Marks drawn with the letter before them; the first plane's variation selectors (U+FE00-FE0F) and the keycap (U+20E3) are among them. */
private val MARKS = setOf(CharCategory.NON_SPACING_MARK, CharCategory.ENCLOSING_MARK, CharCategory.COMBINING_SPACING_MARK)
