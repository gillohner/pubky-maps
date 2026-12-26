package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.osm.OsmAccountScreen
import to.pubky.maps.osm.OsmAccountState
import to.pubky.maps.osm.OsmUser
import to.pubky.maps.ui.PubkyMapsTheme

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class OsmAccountTest {
    @get:Rule
    val compose = createComposeRule()

    private val defaultServer = ServerDefaults.lists[to.pubky.maps.config.Service.OsmApi].first()
    private val customNoClient = ServerEntry("Custom OSM", "https://osm.example.org")

    @Test
    fun signedOutShowsSignInAndServerRow() {
        var signIns = 0
        var serverEdits = 0
        compose.setContent {
            PubkyMapsTheme {
                OsmAccountScreen(
                    state = OsmAccountState.SignedOut(),
                    activeServer = defaultServer,
                    onSignIn = { signIns++ },
                    onOpenBrowser = {},
                    onCancelSignIn = {},
                    onRefresh = {},
                    onSignOut = {},
                    onOpenMapNotesServers = { serverEdits++ },
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("Sign in with OpenStreetMap").performClick()
        compose.onNodeWithText("Server").performClick()
        assertEquals(1, signIns)
        assertEquals(1, serverEdits)
    }

    @Test
    fun missingClientIdHidesSignInAndExplains() {
        compose.setContent {
            PubkyMapsTheme {
                OsmAccountScreen(
                    state = OsmAccountState.SignedOut(),
                    activeServer = customNoClient,
                    onSignIn = {},
                    onOpenBrowser = {},
                    onCancelSignIn = {},
                    onRefresh = {},
                    onSignOut = {},
                    onOpenMapNotesServers = {},
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("Sign in with OpenStreetMap").assertDoesNotExist()
        compose.onNodeWithText("This OpenStreetMap server has no OAuth client ID", substring = true).assertIsDisplayed()
    }

    @Test
    fun signedInShowsUserRefreshAndSignOutConfirmationWithWaitingWarning() {
        var refreshes = 0
        var signOuts = 0
        compose.setContent {
            PubkyMapsTheme {
                OsmAccountScreen(
                    state = OsmAccountState.SignedIn(OsmUser(1L, "AdaMapper"), defaultServer.name, defaultServer.url),
                    activeServer = defaultServer,
                    onSignIn = {},
                    onOpenBrowser = {},
                    onCancelSignIn = {},
                    onRefresh = { refreshes++ },
                    onSignOut = { signOuts++ },
                    onOpenMapNotesServers = {},
                    onBack = {},
                    waitingSignedInNotes = 2,
                )
            }
        }
        compose.onNodeWithText("AdaMapper").assertIsDisplayed()
        compose.onNodeWithContentDescription("Refresh").performClick()
        assertEquals(1, refreshes)

        compose.onNodeWithText("Sign out").performClick()
        compose.onNodeWithText("Sign out of OpenStreetMap?").assertIsDisplayed()
        compose.onNodeWithText("2 waiting notes are set to use your account", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Keep signed in").performClick()
        assertEquals(0, signOuts)

        compose.onNodeWithText("Sign out").performClick()
        compose.onAllNodesWithText("Sign out").onLast().performClick()
        assertEquals(1, signOuts)
    }

    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        Tablet(1280, 800),
    }

    private fun capture(
        name: String,
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        val theme = if (dark) "dark" else "light"
        val variant = if (largeFont) "-large-font" else ""
        captureRoboImage(
            filePath = "screenshots/$name$variant-${device.name.lowercase()}-$theme.png",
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

    @Composable
    private fun Screen(
        state: OsmAccountState,
        server: ServerEntry = defaultServer,
    ) = OsmAccountScreen(
        state = state,
        activeServer = server,
        onSignIn = {},
        onOpenBrowser = {},
        onCancelSignIn = {},
        onRefresh = {},
        onSignOut = {},
        onOpenMapNotesServers = {},
        onBack = {},
    )

    private val signedInState = OsmAccountState.SignedIn(OsmUser(1L, "AdaMapper"), "OpenStreetMap", "https://api.openstreetmap.org")
    private val signingInState =
        OsmAccountState.SigningIn(
            "https://www.openstreetmap.org/oauth2/authorize",
            "OpenStreetMap",
            "https://api.openstreetmap.org",
        )

    @Test
    fun signedOutPhoneLight() = capture("osm-account", Device.Phone, dark = false) { Screen(OsmAccountState.SignedOut()) }

    @Test
    fun signedOutPhoneDark() = capture("osm-account", Device.Phone, dark = true) { Screen(OsmAccountState.SignedOut()) }

    @Test
    fun signedOutTabletLight() = capture("osm-account", Device.Tablet, dark = false) { Screen(OsmAccountState.SignedOut()) }

    @Test
    fun signedOutLargeFontPhoneLight() =
        capture("osm-account", Device.Phone, dark = false, largeFont = true) { Screen(OsmAccountState.SignedOut()) }

    @Test
    fun signingInPhoneLight() = capture("osm-account-signing-in", Device.Phone, dark = false) { Screen(signingInState) }

    @Test
    fun signedInPhoneLight() = capture("osm-account-signed-in", Device.Phone, dark = false) { Screen(signedInState) }

    @Test
    fun signedInPhoneDark() = capture("osm-account-signed-in", Device.Phone, dark = true) { Screen(signedInState) }

    @Test
    fun signedInTabletDark() = capture("osm-account-signed-in", Device.Tablet, dark = true) { Screen(signedInState) }
}
