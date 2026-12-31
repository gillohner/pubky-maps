package to.pubky.maps.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow

/** Most lines a wrapped empty-field hint spans at large fonts before cutting with an ellipsis. */
internal const val DEFAULT_SEARCH_HINT_MAX_LINES = 4

/**
 * Single-line [BasicTextField] whose empty-state [hint] wraps cleanly across lines at large fonts
 * or narrow widths while keeping the editable line and cursor aligned with line 1 (`TopStart`)
 * and preserving the 48 dp [TouchTarget] height when the hint fits on one line.
 *
 * The decorative [hint] clears its own semantics so TalkBack announces only the field's
 * [contentDescription].
 */
@Composable
internal fun SearchHintInput(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    contentDescription: String = hint,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    maxHintLines: Int = DEFAULT_SEARCH_HINT_MAX_LINES,
) {
    val bodyLarge = MaterialTheme.typography.bodyLarge
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        modifier =
            modifier
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .semantics { this.contentDescription = contentDescription },
        decorationBox = { innerTextField ->
            Box(Modifier.fillMaxWidth().heightIn(min = TouchTarget), contentAlignment = Alignment.CenterStart) {
                // Align the single-line input and cursor with line 1 of a wrapped hint, while a
                // 1-line hint or typed text stays vertically centred inside the 48 dp touch target.
                Box(contentAlignment = Alignment.TopStart) {
                    if (value.isEmpty()) {
                        Text(
                            hint,
                            style = bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = maxHintLines,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    }
                    innerTextField()
                }
            }
        },
    )
}
