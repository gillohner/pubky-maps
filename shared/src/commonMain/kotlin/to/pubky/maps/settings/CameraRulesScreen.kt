package to.pubky.maps.settings

import androidx.compose.runtime.Composable
import to.pubky.maps.config.AppSettings
import to.pubky.maps.routing.CAMERA_RULE_SOURCES
import to.pubky.maps.ui.ListRow
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.RowEnd
import to.pubky.maps.ui.SectionHeader

internal const val CAMERA_RULES_TITLE = "Camera rules by country"
internal const val CAMERA_RULES_SUMMARY =
    "Follow each country's rules on planned routes. Off: show all mapped cameras."
internal const val CAMERA_RULES_OFF_SUMMARY = "Off: show all mapped cameras."

internal const val CAMERA_RULES_BEHAVIOUR_NOTE =
    "When on, planned Car routes hide cameras in Switzerland and Liechtenstein and group cameras in France into 4 km zones. " +
        "Off: show every mapped camera."

internal const val CAMERA_RULES_ABSENCE_NOTE =
    "Rules can change or apply differently to warnings while driving. Always follow local traffic laws yourself."

/**
 * Settings → Local rules → Camera rules by country: toggles whether country enforcement camera
 * rules apply on planned Car routes, explains both states, warns that rules can change or differ
 * while driving, and lists the covered countries with their legal sources and check dates.
 */
@Composable
fun CameraRulesScreen(
    settings: AppSettings,
    onCameraRulesChange: (Boolean) -> Unit,
    onBack: () -> Unit,
) {
    SettingsPage(title = CAMERA_RULES_TITLE, onBack = onBack) {
        item {
            SwitchRow(
                title = CAMERA_RULES_TITLE,
                summary = CAMERA_RULES_SUMMARY,
                checked = settings.cameraRulesByCountry,
                onCheckedChange = onCameraRulesChange,
            )
        }
        item { PageIntro(CAMERA_RULES_BEHAVIOUR_NOTE) }
        item { PageIntro(CAMERA_RULES_ABSENCE_NOTE) }
        item { SectionHeader("Countries with rules") }
        for (entry in CAMERA_RULE_SOURCES) {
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
