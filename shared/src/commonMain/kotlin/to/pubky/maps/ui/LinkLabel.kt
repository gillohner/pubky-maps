package to.pubky.maps.ui

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.getTextLayoutResult
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDecoration

private const val ZERO_WIDTH_SPACE = '​'

/**
 * [text] with a zero-width space after each dot inside a word ("opentransportdata.swiss"), so a
 * host name that does not fit breaks after its dot ("opentransportdata." / "swiss") instead of
 * between any two letters ("opentransportdata.s" / "wiss"), which is all the line breaker can do
 * in a word without spaces. Only a dot with a letter on each side gets one: "CC BY-SA 4.0", "1.4 km"
 * and "s3.amazonaws.com"'s first dot are left as they are.
 */
fun breakableAfterDots(text: String): String =
    buildString(text.length + 2) {
        text.forEachIndexed { i, c ->
            append(c)
            if (c == '.' && text.getOrNull(i - 1)?.isLetter() == true && text.getOrNull(i + 1)?.isLetter() == true) {
                append(ZERO_WIDTH_SPACE)
            }
        }
    }

/**
 * A credit or link label that may name a host: drawn through [breakableAfterDots], while TalkBack
 * and every lookup by text read [text] as written, without the zero-width spaces. Keep a click on
 * the [modifier] before this, or on a parent, which merges it.
 */
@Composable
fun LinkLabelText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    textDecoration: TextDecoration? = null,
) {
    // Read only by the semantics action below, so a new layout causes no recomposition.
    val layout = remember { arrayOfNulls<TextLayoutResult>(1) }
    Text(
        breakableAfterDots(text),
        modifier =
            modifier.clearAndSetSemantics {
                this.text = AnnotatedString(text)
                getTextLayoutResult { results -> layout[0]?.let(results::add) != null }
            },
        style = style,
        color = color,
        textDecoration = textDecoration,
        onTextLayout = { layout[0] = it },
    )
}
