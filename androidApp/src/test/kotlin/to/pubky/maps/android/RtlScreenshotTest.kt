package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.AppInfo
import to.pubky.maps.account.AccountState
import to.pubky.maps.config.AppSettings
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.osm.OsmAccountState
import to.pubky.maps.place.Departure
import to.pubky.maps.place.DeparturesState
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.StopBoard
import to.pubky.maps.place.TransitStop
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.settings.SettingsScreen
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.update.UpdateChannel
import to.pubky.maps.update.UpdateStatus
import to.pubky.maps.update.UpdatesUiState

/**
 * Right-to-left reference screenshots for screens showing number- and symbol-leading English text:
 * the place page, a stop's departures, and Settings.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class RtlScreenshotTest {
    private val pages = PlaceScreenshotTest()
    private val now = 1_795_608_000L
    private val hbPoint = GeoPoint(47.37818, 8.54021)
    private val hb =
        PlacePageState(
            place =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/3",
                    name = "Zürich HB",
                    point = hbPoint,
                    osm = null,
                    source = PlaceSource.Map,
                    category = "Station",
                    locality = "Altstadt, Zürich",
                ),
            loading = emptySet(),
        )
    private val hbBoard =
        StopBoard(
            "Zürich HB",
            listOf(
                Departure("S2", "Ziegelbrücke", now + 60, platform = "32", mode = TransitLegMode.Rail),
                Departure("S7", "Winterthur", now + 180, delay = 3, platform = "41/42", mode = TransitLegMode.Rail),
                Departure("S14", "Affoltern am Albis", now + 180, platform = "31", mode = TransitLegMode.Rail),
                Departure("IR 36", "Zürich Flughafen", now + 420, delay = 0, platform = "33", mode = TransitLegMode.Rail),
                Departure("IR 35", "Bern", now + 480, platform = "16", mode = TransitLegMode.Rail),
                Departure("S5", "Pfäffikon SZ", now + 540, platform = "43/44", mode = TransitLegMode.Rail),
            ),
        )
    private val hbActions =
        PlacePageActions(
            onClose = {},
            onShare = {},
            openIn = emptyList(),
            onOpenIn = {},
            onOpenLink = {},
            onLoadMorePosts = {},
            onDirections = {},
            onReportProblem = {},
            departures = DeparturesState(TransitStop("Zürich HB", hbPoint), hbBoard, loading = false),
        )

    private fun captureRtl(
        name: String,
        dark: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        val theme = if (dark) "dark" else "light"
        captureRoboImage(
            filePath = "screenshots/$name-rtl-phone-$theme.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = 412, heightDp = 915)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                },
        ) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                ScreenshotTheme {
                    CompositionLocalProvider(LocalRemoteImage provides StandInImage) { content() }
                }
            }
        }
    }

    @Test
    fun placePhoneLight() = captureRtl("place-rich") { pages.Page(pages.rich, SheetStop.Half) }

    @Test
    fun departuresPhoneLight() = captureRtl("place-departures") { pages.Page(hb, SheetStop.Half, hbActions) }

    @Test
    fun settingsPhoneLight() =
        captureRtl("settings") {
            SettingsScreen(
                appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
                settings = AppSettings(),
                onOpenServers = {},
                onOpenStoredOnline = {},
                onOpenOpenIn = {},
                onThemeChange = {},
                onOpenLicences = {},
                onBack = {},
                updates =
                    UpdatesUiState(
                        channel = UpdateChannel.Edge,
                        autoCheck = true,
                        status = UpdateStatus.UpToDate("0.1.0-edge.11"),
                        dialog = null,
                    ),
                account = AccountState.SignedOut(),
                osmAccount = OsmAccountState.SignedOut(),
                recentSearchCount = 12,
                offlineMaps = "2 areas on this phone",
            )
        }
}
