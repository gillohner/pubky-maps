package to.pubky.maps.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.sp

/**
 * Single-line outlined text field whose [placeholder] wraps across lines at large fonts or narrow
 * widths while keeping the editable line and focused cursor aligned with line 1 (`singleLine = false`
 * on [OutlinedTextFieldDefaults.DecorationBox] and `singleLine = true` on [BasicTextField]).
 *
 * When a placeholder fits on one line (at normal font size or wider screens), its layout matches
 * Material 3's `OutlinedTextField(singleLine = true)` identically.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OutlinedSingleLineField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val colors = OutlinedTextFieldDefaults.colors()
    val textColor =
        when {
            !enabled -> colors.disabledTextColor
            isError -> colors.errorTextColor
            focused -> colors.focusedTextColor
            else -> colors.unfocusedTextColor
        }
    val baseStyle = LocalTextStyle.current
    val textStyle = baseStyle.merge(TextStyle(color = baseStyle.color.takeOrElse { textColor }))
    val cursorColor = if (isError) colors.errorCursorColor else colors.cursorColor
    val labelLineHeight =
        MaterialTheme.typography.bodySmall.lineHeight
            .takeIf { it.isSp } ?: 16.sp
    val labelTopPadding = with(LocalDensity.current) { labelLineHeight.toDp() / 2f }
    val labelModifier =
        if (label != null) {
            Modifier.semantics(mergeDescendants = true) {}.padding(top = labelTopPadding)
        } else {
            Modifier
        }
    val errorModifier = if (isError) Modifier.semantics { error("Invalid input") } else Modifier
    // Keep Material 3's centered layout whenever a label-only or typed state is shown, and switch
    // DecorationBox to top-aligned (singleLine = false) while an empty wrapped placeholder is visible
    // so the cursor aligns with line 1 instead of floating centred across wrapped lines.
    val decorationSingleLine = value.isNotEmpty() || (label != null && !focused)

    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier =
            modifier
                .then(labelModifier)
                .then(errorModifier)
                .defaultMinSize(
                    minWidth = OutlinedTextFieldDefaults.MinWidth,
                    minHeight = OutlinedTextFieldDefaults.MinHeight,
                ),
        enabled = enabled,
        textStyle = textStyle,
        cursorBrush = SolidColor(cursorColor),
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        interactionSource = interactionSource,
        singleLine = true,
        decorationBox = { innerTextField ->
            OutlinedTextFieldDefaults.DecorationBox(
                value = value,
                visualTransformation = VisualTransformation.None,
                innerTextField = innerTextField,
                placeholder = placeholder,
                label = label,
                leadingIcon = leadingIcon,
                trailingIcon = trailingIcon,
                supportingText = supportingText,
                singleLine = decorationSingleLine,
                enabled = enabled,
                isError = isError,
                interactionSource = interactionSource,
                colors = colors,
                container = {
                    OutlinedTextFieldDefaults.Container(
                        enabled = enabled,
                        isError = isError,
                        interactionSource = interactionSource,
                        colors = colors,
                    )
                },
            )
        },
    )
}
