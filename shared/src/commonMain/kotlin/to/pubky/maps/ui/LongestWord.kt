package to.pubky.maps.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer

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
        texts.maxOfOrNull { (text, style) ->
            text
                .split(WHITESPACE_SPLIT)
                .filter { it.isNotEmpty() }
                .maxOfOrNull { token -> measurer.measure(token, style, softWrap = false, maxLines = 1).size.width }
                ?: 0
        } ?: 0
    }
}

private val WHITESPACE_SPLIT = Regex("\\s+")
