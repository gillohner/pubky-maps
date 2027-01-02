package to.pubky.maps.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints

/**
 * Splits [text] on breakable whitespace while keeping non-breaking spaces (`U+00A0`, `U+2007`,
 * `U+202F`) attached to their neighbours, matching Compose line breaking across both JVM tests and
 * Android ICU (where `Regex("\\s+")` splits on `U+00A0`). A zero-width space (`U+200B`, as
 * [breakableAfterDots] puts after a host's dot) is a break too, so "Booking.com" counts as "Booking." and
 * "com" there, as the line breaker cuts it.
 */
internal fun splitBreakableWords(text: String): List<String> =
    buildList {
        var start = -1
        text.forEachIndexed { index, ch ->
            val breakable = (ch.isWhitespace() && ch != '\u00A0' && ch != '\u2007' && ch != '\u202F') || ch == '\u200B'
            if (breakable) {
                if (start >= 0) {
                    add(text.substring(start, index))
                    start = -1
                }
            } else if (start < 0) {
                start = index
            }
        }
        if (start >= 0) add(text.substring(start))
    }

/**
 * Width in px of the widest breakable-whitespace-delimited token in [text] drawn with [style], so
 * hyphenated names (`Rudolf-Brun-Brücke.`, `Angermünde,`) and non-breaking pairs (`13:02\u00A0+3`,
 * `Pl.\u00A032`) stay whole when deciding whether a column is wide enough beside something else.
 */
internal fun longestWordWidthPx(
    text: String,
    style: TextStyle,
    measurer: TextMeasurer,
): Int =
    splitBreakableWords(text)
        .maxOfOrNull { token -> measurer.measure(token, style, softWrap = false, maxLines = 1).size.width }
        ?: 0

/**
 * Width in px of the widest whitespace-delimited token across [texts], so hyphenated street names
 * (such as `Rudolf-Brun-Brücke.`) are measured whole instead of splitting at hyphens. A layout that
 * puts a text beside something else checks it against the room there: a word wider than that room
 * would break inside itself.
 */
@Composable
internal fun rememberLongestWordWidthPx(texts: List<Pair<String, TextStyle>>): Int {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val measurer = rememberTextMeasurer(cacheSize = 0)
    return remember(texts, measurer, density, layoutDirection) {
        texts.maxOfOrNull { (text, style) -> longestWordWidthPx(text, style, measurer) } ?: 0
    }
}

/**
 * Width in px of each distinct breakable-whitespace-delimited word across [texts], so a layout can
 * tell whether giving a text more room would keep one of its words whole, even where another word
 * is too long for any room.
 */
@Composable
internal fun rememberWordWidthsPx(texts: List<Pair<String, TextStyle>>): List<Int> {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val measurer = rememberTextMeasurer(cacheSize = 0)
    return remember(texts, measurer, density, layoutDirection) {
        texts
            .flatMap { (text, style) -> splitBreakableWords(text).map { it to style } }
            .distinct()
            .map { (word, style) -> measurer.measure(word, style, softWrap = false, maxLines = 1).size.width }
    }
}

/**
 * How many lines [text] takes in [widthPx] with no line limit, so a layout can tell before drawing
 * whether a text beside something else would be cut there and give it more room instead.
 */
@Composable
internal fun rememberLineCount(
    text: String,
    style: TextStyle,
    widthPx: Int,
): Int {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val measurer = rememberTextMeasurer(cacheSize = 0)
    return remember(text, style, widthPx, measurer, density, layoutDirection) {
        measurer.measure(text, style, constraints = Constraints(maxWidth = widthPx.coerceAtLeast(0))).lineCount
    }
}
