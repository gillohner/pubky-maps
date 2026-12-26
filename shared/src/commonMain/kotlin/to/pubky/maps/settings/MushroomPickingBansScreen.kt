package to.pubky.maps.settings

import androidx.compose.runtime.Composable
import to.pubky.maps.config.AppSettings
import to.pubky.maps.place.FORAGING_RULE_SOURCES
import to.pubky.maps.ui.ListRow
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.RowEnd
import to.pubky.maps.ui.SectionHeader

internal const val MUSHROOM_PICKING_BANS_TITLE = "Mushroom picking bans"
internal const val MUSHROOM_PICKING_BANS_SUMMARY =
    "On days when picking is banned, mark the area closed and turn off sharing finds. Off: only show the rule."
internal const val MUSHROOM_PICKING_BANS_OFF_SUMMARY = "Off: only show the rule."

internal const val MUSHROOM_PICKING_BANS_BEHAVIOUR_NOTE =
    "The local rule is always shown on the Foraging sheet and when sharing a find, whether this switch is on or off. " +
        "When on, banned days or hours mark the area closed and turn off sharing finds there."

internal const val MUSHROOM_PICKING_BANS_ABSENCE_NOTE =
    "No rule shown here does not mean picking is allowed. Always check national, regional, municipal and reserve rules yourself."

/**
 * Settings → Local rules → Mushroom picking bans: toggles whether banned days or hours mark a
 * Foraging area closed and disable sharing finds, explains both states, warns that no rule shown
 * does not mean picking is allowed, and lists the covered countries and cantons with their sources
 * and check dates.
 */
@Composable
fun MushroomPickingBansScreen(
    settings: AppSettings,
    onMushroomPickingBansChange: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    SettingsPage(title = MUSHROOM_PICKING_BANS_TITLE, onBack = onBack) {
        item {
            SwitchRow(
                title = MUSHROOM_PICKING_BANS_TITLE,
                summary = MUSHROOM_PICKING_BANS_SUMMARY,
                checked = settings.mushroomPickingBans,
                onCheckedChange = onMushroomPickingBansChange,
            )
        }
        item { PageIntro(MUSHROOM_PICKING_BANS_BEHAVIOUR_NOTE) }
        item { PageIntro(MUSHROOM_PICKING_BANS_ABSENCE_NOTE) }
        item { SectionHeader("Countries and cantons with rules") }
        for (entry in FORAGING_RULE_SOURCES) {
            item {
                ListRow(
                    title = entry.region,
                    summary = "${entry.detail}\nSource: ${entry.source} · Checked ${entry.checkedDate}",
                    end = RowEnd.None,
                )
            }
        }
    }
}
