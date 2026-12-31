package to.pubky.maps.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * Vertically scrollable body container for an [androidx.compose.material3.AlertDialog]'s `text`
 * slot so long messages or stacked controls stay reachable on short landscape and 200 %-font
 * screens without affecting normal layouts.
 */
@Composable
internal fun ScrollableDialogBody(
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = verticalArrangement,
        content = content,
    )
}

/** Plain [Text] wrapped in [ScrollableDialogBody] for an `AlertDialog`'s `text` slot. */
@Composable
internal fun ScrollableDialogText(text: String) {
    ScrollableDialogBody { Text(text) }
}
