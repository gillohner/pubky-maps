package to.pubky.maps.settings

import androidx.compose.runtime.Composable
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.LookUpSite
import to.pubky.maps.config.OpenInApp
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.SectionHeader

/** Switches for the apps in a place's Open in menu and the sites in Look it up on. */
@Composable
fun OpenInAppsScreen(
    settings: AppSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onBack: () -> Unit,
) {
    SettingsPage(title = "Open in other apps", onBack = onBack) {
        item {
            PageIntro(
                "The apps a place's Open in menu offers and the sites Look it up on shows. " +
                    "Switch off the ones you never use.",
            )
        }
        item { SectionHeader("Open in menu") }
        for (app in OpenInApp.entries) {
            item {
                SwitchRow(
                    title = app.title,
                    summary = app.note,
                    checked = settings.isOpenInEnabled(app),
                    onCheckedChange = { on -> onUpdate { it.withOpenIn(app, on) } },
                )
            }
        }
        item { SectionHeader("Look it up on") }
        for (site in LookUpSite.entries) {
            item {
                SwitchRow(
                    title = site.title,
                    summary = site.note,
                    checked = settings.isLookUpEnabled(site),
                    onCheckedChange = { on -> onUpdate { it.withLookUp(site, on) } },
                )
            }
        }
    }
}
