package to.pubky.maps.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DataKind
import to.pubky.maps.config.StorageChoice
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.BadgeTone
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.RadioRow
import to.pubky.maps.ui.SectionHeader
import to.pubky.maps.ui.Space

/**
 * "What is stored online": for each kind of data the app has ([DataKind.inApp]), where it is kept.
 * Kinds that are public by nature say so instead of offering a choice.
 */
@Composable
fun StoredOnlineScreen(
    settings: AppSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onBack: () -> Unit,
) {
    var choosingKey by rememberSaveable { mutableStateOf<String?>(null) }
    SettingsPage(title = "What is stored online", onBack = onBack) {
        item {
            PageIntro("Choose where Pubky Maps keeps each kind of data you make.")
        }
        item { SectionHeader("You choose") }
        for (kind in DataKind.entries.filter { it.inApp && it.hasChoice }) {
            item {
                val choice = settings.storage(kind)
                ListItem(
                    headlineContent = {
                        if (choice == StorageChoice.Public) PublicTitle(kind.title) else Text(kind.title)
                    },
                    supportingContent = { Text("${choice.title}. ${choice.explanation}") },
                    modifier = Modifier.clickable(onClickLabel = "Change") { choosingKey = kind.key },
                )
            }
        }
        item { SectionHeader("Public by nature") }
        for (kind in DataKind.entries.filter { it.inApp && !it.hasChoice }) {
            item {
                ListItem(
                    headlineContent = { PublicTitle(kind.title) },
                    supportingContent = { Text(PUBLIC_BY_NATURE) },
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                )
            }
        }
    }
    val choosing = choosingKey?.let { DataKind.fromKey(it) }
    if (choosing != null) {
        StorageChoiceDialog(
            kind = choosing,
            selected = settings.storage(choosing),
            onSelect = { choice ->
                choosingKey = null
                onUpdate { it.withStorage(choosing, choice) }
            },
            onDismiss = { choosingKey = null },
        )
    }
}

/** The places one kind of data can be kept, each with a line saying what it means. */
@Composable
fun StorageChoiceDialog(
    kind: DataKind,
    selected: StorageChoice,
    onSelect: (StorageChoice) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(kind.title) },
        text = {
            Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                Text(kind.description, modifier = Modifier.padding(bottom = Space.sm))
                for (choice in kind.choices) {
                    RadioRow(
                        selected = choice == selected,
                        title = choice.title,
                        summary = choice.explanation,
                        onSelect = { onSelect(choice) },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** A kind's title with the "Public" badge, as the write pages and Bookmarks show it. */
@Composable
private fun PublicTitle(title: String) {
    TitleWithBadge(title, PUBLIC_BADGE, badgeIcon = AppIcons.Public, badgeTone = BadgeTone.Public)
}
