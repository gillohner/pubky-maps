package to.pubky.maps.write

/**
 * The spec's whitespace (`FROZEN_WHITESPACE` in pubky-social-specs): the 25 White_Space code points of
 * Unicode 15.1, frozen. Kotlin's [String.trim] is not it: it keeps U+0085 (next line) and drops
 * U+001C..U+001F, so text it called trimmed or blank could be refused by the core, or kept by it.
 */
private val FROZEN_WHITESPACE =
    setOf(
        0x0009,
        0x000A,
        0x000B,
        0x000C,
        0x000D,
        0x0020,
        0x0085,
        0x00A0,
        0x1680,
        0x2000,
        0x2001,
        0x2002,
        0x2003,
        0x2004,
        0x2005,
        0x2006,
        0x2007,
        0x2008,
        0x2009,
        0x200A,
        0x2028,
        0x2029,
        0x202F,
        0x205F,
        0x3000,
    )

/** True when [c] is the spec's whitespace (`is_frozen_whitespace`); every one of them is a single UTF-16 unit. */
internal fun isFrozenWhitespace(c: Char): Boolean = c.code in FROZEN_WHITESPACE

/** [text] without the spec's whitespace at either end (`frozen_trim`). */
internal fun frozenTrim(text: String): String = text.trim(::isFrozenWhitespace)

/** Characters as the spec (and OpenStreetMap) counts them: code points, so most emoji are one (a flag is two). */
internal fun codePointCount(text: String): Int {
    var count = 0
    var i = 0
    while (i < text.length) {
        i += if (text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) 2 else 1
        count++
    }
    return count
}
