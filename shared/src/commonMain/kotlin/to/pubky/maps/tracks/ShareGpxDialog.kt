package to.pubky.maps.tracks

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget

/**
 * Confirmation dialog shown before exporting a route or GPX track to another app, offering to cut
 * the first and last 200 m so home or start/end spots are not shared.
 */
@Composable
fun ShareGpxDialog(
    defaultTrimEnds: Boolean,
    canTrimEnds: Boolean,
    onConfirm: (trimEnds: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    var trimEnds by rememberSaveable(defaultTrimEnds, canTrimEnds) {
        mutableStateOf(defaultTrimEnds && canTrimEnds)
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Share as GPX file?") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Anyone you share this file with can see its path.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(top = Space.sm)
                            .heightIn(min = TouchTarget)
                            .toggleable(
                                value = trimEnds && canTrimEnds,
                                enabled = canTrimEnds,
                                role = Role.Checkbox,
                            ) { trimEnds = !trimEnds },
                ) {
                    Checkbox(
                        checked = trimEnds && canTrimEnds,
                        onCheckedChange = null,
                        enabled = canTrimEnds,
                    )
                    Spacer(Modifier.width(Space.sm))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Cut first and last 200 m",
                            style = MaterialTheme.typography.bodyLarge,
                            color =
                                if (canTrimEnds) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        )
                        Text(
                            if (canTrimEnds) {
                                "Hides where you started and finished."
                            } else {
                                "Too short to cut 200 m from both ends."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(trimEnds && canTrimEnds) }) {
                Text("Share")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        },
    )
}
