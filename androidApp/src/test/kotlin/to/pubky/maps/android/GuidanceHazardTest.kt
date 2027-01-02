package to.pubky.maps.android

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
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
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.GuidanceBar
import to.pubky.maps.routing.GuidanceHazardDialog
import to.pubky.maps.routing.GuidanceHazardReportUi
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.HazardKind

/**
 * Tests and screenshots for in-drive hazard reporting ([GuidanceBar] button, picker dialog, and
 * per-hazard public confirmation step).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class GuidanceHazardTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val point = GeoPoint(47.37689, 8.54169)

    private fun reportUi(
        picked: HazardKind? = null,
        selectingOther: Boolean = false,
        note: String = "",
        canPost: Boolean = true,
        postError: String? = null,
        allowSpeedCameras: Boolean = false,
        allowPolice: Boolean = false,
        onPickKind: (HazardKind) -> Unit = {},
        onConfirmOther: () -> Unit = {},
        onBackToPicker: () -> Unit = {},
        onPost: () -> Unit = {},
        onDismiss: () -> Unit = {},
    ) = GuidanceHazardReportUi(
        point = point,
        heading = 120,
        allowedKinds = HazardKind.visibleFor(allowSpeedCameras, allowPolice),
        picked = picked,
        selectingOther = selectingOther,
        note = note,
        canPost = canPost,
        postError = postError,
        onPickKind = onPickKind,
        onNoteChange = {},
        onConfirmOther = onConfirmOther,
        onBackToPicker = onBackToPicker,
        onPost = onPost,
        onDismiss = onDismiss,
    )

    @Test
    fun guidanceBarHidesReportHazardWhenExperimentalIsOffAndShowsItWhenOn() {
        var opened = 0
        var onReport by mutableStateOf<(() -> Unit)?>(null)
        compose.setContent {
            PubkyMapsTheme {
                GuidanceBar(GuidanceFixtures.ui().copy(onReportHazard = onReport))
            }
        }
        compose.onAllNodesWithContentDescription("Report hazard").assertCountEquals(0)

        onReport = { opened++ }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Report hazard").performClick()
        assertEquals(1, opened)
    }

    @Test
    fun pickingAHazardOpensConfirmationAndNeverPostsAutomatically() {
        var picked by mutableStateOf<HazardKind?>(null)
        var posted = 0
        compose.setContent {
            PubkyMapsTheme {
                GuidanceHazardDialog(reportUi(picked = picked, onPickKind = { picked = it }, onPost = { posted++ }))
            }
        }
        compose.onNodeWithText("Obstacle").performClick()
        compose.waitForIdle()
        assertEquals(HazardKind.Obstacle, picked)
        assertEquals("picking a hazard must not post without explicit confirmation", 0, posted)

        compose.onNodeWithText("Post this hazard publicly?").assertExists()
        compose.onNodeWithText("At geo:47.37689,8.54169").assertExists()
        compose.onNodeWithText("Post").performClick()
        assertEquals(1, posted)
    }

    @Test
    fun otherHazardRequiresValidNoteAndBackMatchesVisibleButtons() {
        var picked by mutableStateOf<HazardKind?>(null)
        var selectingOther by mutableStateOf(true)
        var note by mutableStateOf("  ")
        var canPost by mutableStateOf(true)
        var postError by mutableStateOf<String?>(null)
        var backs = 0
        var dismisses = 0
        compose.setContent {
            PubkyMapsTheme {
                GuidanceHazardDialog(
                    reportUi(
                        picked = picked,
                        selectingOther = selectingOther,
                        note = note,
                        canPost = canPost,
                        postError = postError,
                        onBackToPicker = { backs++ },
                        onDismiss = { dismisses++ },
                    ),
                )
            }
        }
        compose.onNodeWithText("Next").assertIsNotEnabled()

        note = "Bad\u0007bell"
        compose.waitForIdle()
        compose.onNodeWithText("Control characters are not allowed").assertExists()
        compose.onNodeWithText("Next").assertIsNotEnabled()

        note = "Rockslide"
        compose.waitForIdle()
        compose.onNodeWithText("Next").assertIsEnabled()

        selectingOther = false
        picked = HazardKind.Ice
        postError = "Could not post the hazard right now."
        compose.waitForIdle()
        compose.onNodeWithText("Could not post the hazard right now.").assertExists()

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, backs)
        assertEquals(0, dismisses)

        canPost = false
        postError = null
        compose.waitForIdle()
        compose.onNodeWithText("Sign in and allow typed posts in Settings → Experimental to post hazards.").assertExists()
        compose.onNodeWithText("Close").assertExists()

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, backs)
        assertEquals(1, dismisses)
    }

    private fun captureDialog(
        name: String,
        widthDp: Int,
        heightDp: Int,
        dark: Boolean,
        largeFont: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        val device = if (widthDp >= 1000) "tablet" else "phone"
        val theme = if (dark) "dark" else "light"
        val font = if (largeFont) "-large-font" else ""
        captureRoboImage(
            filePath = "screenshots/$name$font-$device-$theme.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = widthDp, heightDp = heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) {
            ScreenshotTheme { content() }
        }
    }

    @Test fun pickerPhoneLight() = captureDialog("guidance-hazard-picker", 412, 915, false) { GuidanceHazardDialog(reportUi()) }

    @Test fun pickerPhoneDark() = captureDialog("guidance-hazard-picker", 412, 915, true) { GuidanceHazardDialog(reportUi()) }

    @Test fun pickerTabletLight() = captureDialog("guidance-hazard-picker", 1280, 800, false) { GuidanceHazardDialog(reportUi()) }

    @Test fun pickerTabletDark() = captureDialog("guidance-hazard-picker", 1280, 800, true) { GuidanceHazardDialog(reportUi()) }

    @Test
    fun confirmPhoneLight() =
        captureDialog("guidance-hazard-confirm", 412, 915, false) {
            GuidanceHazardDialog(reportUi(picked = HazardKind.Obstacle))
        }

    @Test
    fun confirmPhoneDark() =
        captureDialog("guidance-hazard-confirm", 412, 915, true) {
            GuidanceHazardDialog(reportUi(picked = HazardKind.Obstacle))
        }

    @Test
    fun confirmTabletLight() =
        captureDialog("guidance-hazard-confirm", 1280, 800, false) {
            GuidanceHazardDialog(reportUi(picked = HazardKind.Obstacle))
        }

    @Test
    fun confirmTabletDark() =
        captureDialog("guidance-hazard-confirm", 1280, 800, true) {
            GuidanceHazardDialog(reportUi(picked = HazardKind.Obstacle))
        }

    @Test
    fun confirmLargeFontPhoneLight() =
        captureDialog("guidance-hazard-confirm", 412, 915, false, largeFont = true) {
            GuidanceHazardDialog(reportUi(picked = HazardKind.Obstacle))
        }
}
