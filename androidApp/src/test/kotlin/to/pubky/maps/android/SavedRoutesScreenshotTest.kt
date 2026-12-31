package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routes.SavedRoute
import to.pubky.maps.routes.SavedRouteKind
import to.pubky.maps.routes.SavedRoutesScreen
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.tracks.ShareGpxDialog
import to.pubky.maps.write.Kept

/**
 * Screenshots of Saved routes (phone 412x915 dp, tablet 1280x800 dp, light/dark, empty, and
 * 200 % font) plus a saved GPX track card state.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class SavedRoutesScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        SplitPhone(280, 915),
        Tablet(1280, 800),
    }

    private val routes =
        listOf(
            SavedRoute(
                id = "r1",
                name = "To Kunsthaus Zürich by bike",
                kind = SavedRouteKind.Planned,
                mode = TravelMode.Bike,
                meters = 2400.0,
                seconds = 540.0,
                previewLines =
                    listOf(
                        listOf(
                            GeoPoint(47.3779, 8.5403),
                            GeoPoint(47.3745, 8.5442),
                            GeoPoint(47.3712, 8.5468),
                            GeoPoint(47.3702, 8.5484),
                        ),
                    ),
                savedAt = 300L,
            ),
            SavedRoute(
                id = "r2",
                name = "Uetliberg & Felsenegg",
                kind = SavedRouteKind.Track,
                meters = 4300.0,
                seconds = 5700.0,
                climbUpMeters = 468.0,
                climbDownMeters = 7.0,
                previewLines =
                    listOf(
                        listOf(
                            GeoPoint(47.3779, 8.5403),
                            GeoPoint(47.3700, 8.5200),
                            GeoPoint(47.3600, 8.5000),
                        ),
                        listOf(
                            GeoPoint(47.3550, 8.4950),
                            GeoPoint(47.3497, 8.4914),
                        ),
                    ),
                savedAt = 200L,
            ),
            SavedRoute(
                id = "r3",
                name = "Aussichtspunkte",
                kind = SavedRouteKind.Track,
                meters = 0.0,
                waypointsCount = 4,
                previewWaypoints =
                    listOf(
                        GeoPoint(47.3497, 8.4914),
                        GeoPoint(47.3121, 8.5020),
                        GeoPoint(47.3946, 8.5195),
                        GeoPoint(47.3700, 8.5500),
                    ),
                savedAt = 100L,
            ),
        )

    private fun capture(
        name: String,
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        val theme = if (dark) "dark" else "light"
        val font = if (largeFont) "-large-font" else ""
        captureRoboImage(
            filePath = "screenshots/$name$font-${device.name.lowercase()}-$theme.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = device.widthDp, heightDp = device.heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) {
            ScreenshotTheme { content() }
        }
    }

    @Test
    fun savedRoutesPhoneLight() =
        capture("saved-routes", Device.Phone, dark = false) {
            SavedRoutesScreen(routes = routes, onBack = {}, onOpen = {}, onRename = { _, _ -> }, onShare = { _, _ -> }, onDelete = {})
        }

    @Test
    fun savedRoutesPhoneDark() =
        capture("saved-routes", Device.Phone, dark = true) {
            SavedRoutesScreen(routes = routes, onBack = {}, onOpen = {}, onRename = { _, _ -> }, onShare = { _, _ -> }, onDelete = {})
        }

    @Test
    fun savedRoutesTabletLight() =
        capture("saved-routes", Device.Tablet, dark = false) {
            SavedRoutesScreen(routes = routes, onBack = {}, onOpen = {}, onRename = { _, _ -> }, onShare = { _, _ -> }, onDelete = {})
        }

    @Test
    fun savedRoutesTabletDark() =
        capture("saved-routes", Device.Tablet, dark = true) {
            SavedRoutesScreen(routes = routes, onBack = {}, onOpen = {}, onRename = { _, _ -> }, onShare = { _, _ -> }, onDelete = {})
        }

    @Test
    fun savedRoutesLargeFontPhoneLight() =
        capture("saved-routes", Device.Phone, dark = false, largeFont = true) {
            SavedRoutesScreen(routes = routes, onBack = {}, onOpen = {}, onRename = { _, _ -> }, onShare = { _, _ -> }, onDelete = {})
        }

    @Test
    fun savedRoutesLongLargeFontSplitPhoneLight() =
        capture("saved-routes-long", Device.SplitPhone, dark = false, largeFont = true) {
            SavedRoutesScreen(
                routes =
                    listOf(
                        routes[1].copy(
                            name = "To Kunsthaus Zürich by bike",
                            meters = 123_000.0,
                            seconds = 38_100.0,
                            climbUpMeters = 1468.0,
                            climbDownMeters = 1230.0,
                            waypointsCount = 4,
                        ),
                    ),
                onBack = {},
                onOpen = {},
                onRename = { _, _ -> },
                onShare = { _, _ -> },
                onDelete = {},
            )
        }

    @Test
    fun savedRoutesEmptyPhoneLight() =
        capture("saved-routes-empty", Device.Phone, dark = false) {
            SavedRoutesScreen(routes = emptyList(), onBack = {}, onOpen = {}, onRename = { _, _ -> }, onShare = { _, _ -> }, onDelete = {})
        }

    @Test
    fun savedRoutesRenamePhoneLight() =
        capture("saved-routes-rename", Device.Phone, dark = false) {
            to.pubky.maps.routes
                .RenameSavedRoutePage(initialName = "To Kunsthaus Zürich by bike", onSave = {}, onClose = {})
        }

    @Test
    fun youWithRoutesTabletLight() =
        capture("you-routes", Device.Tablet, dark = false) {
            to.pubky.maps.you.YouScreen(
                state =
                    to.pubky.maps.you.youUiState(
                        account =
                            to.pubky.maps.account.AccountState
                                .SignedOut(),
                        own =
                            to.pubky.maps.write
                                .OwnData(),
                        placeLabel = { it },
                        savedRoutes = routes,
                    ),
                onBack = {},
                onOpenSettings = {},
                onOpenRoute = {},
                onOpenAllRoutes = {},
            )
        }

    @Test
    fun savedRoutesPrivateAndPhoneBadgesPhoneLight() =
        capture("saved-routes-private", Device.Phone, dark = false) {
            SavedRoutesScreen(
                routes =
                    listOf(
                        routes[0].copy(kept = Kept.Private, pending = false),
                        routes[1].copy(kept = Kept.Private, pending = true),
                        routes[2].copy(kept = Kept.Phone, pending = false),
                    ),
                onBack = {},
                onOpen = {},
                onRename = { _, _ -> },
                onShare = { _, _ -> },
                onDelete = {},
                showStorageBadges = true,
            )
        }

    @Test
    fun shareGpxDialogPhoneLight() =
        capture("share-gpx-dialog", Device.Phone, dark = false) {
            ShareGpxDialog(
                defaultTrimEnds = true,
                canTrimEnds = true,
                onConfirm = {},
                onDismiss = {},
            )
        }

    @Test
    fun shareGpxDialogPhoneDark() =
        capture("share-gpx-dialog", Device.Phone, dark = true) {
            ShareGpxDialog(
                defaultTrimEnds = true,
                canTrimEnds = true,
                onConfirm = {},
                onDismiss = {},
            )
        }

    @Test
    fun shareGpxDialogLargeFontPhoneLight() =
        capture("share-gpx-dialog", Device.Phone, dark = false, largeFont = true) {
            ShareGpxDialog(
                defaultTrimEnds = true,
                canTrimEnds = true,
                onConfirm = {},
                onDismiss = {},
            )
        }

    @Test
    fun savedRoutesHiddenPhoneLight() =
        capture("saved-routes-hidden", Device.Phone, dark = false) {
            SavedRoutesScreen(
                routes = emptyList(),
                onBack = {},
                onOpen = {},
                onRename = { _, _ -> },
                onShare = { _, _ -> },
                onDelete = {},
                privateRoutesHidden = true,
            )
        }
}
