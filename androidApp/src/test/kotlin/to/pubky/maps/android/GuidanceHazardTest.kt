package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.GUIDANCE_HAZARD_CARD_TAG
import to.pubky.maps.routing.GuidanceBar
import to.pubky.maps.routing.GuidanceHazardCard
import to.pubky.maps.routing.GuidanceHazardReportUi
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.HazardKind

/**
 * In-drive hazard reporting: **Report hazard** in the column of map buttons (never beside End), its
 * card in the bar's place with the banner in view, the picker and the public step, and system Back
 * pressed as a device does (a key event to the focused window) going one step back.
 */
@RunWith(RobolectricTestRunner::class)
class GuidanceHazardTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val point = GeoPoint(35.68123, 139.76712)

    /**
     * Back as the device's key sends it: a key event to the focused window (a dialog's own window
     * when one is open), not a call to the activity's dispatcher.
     */
    private fun pressBack() {
        compose.waitForIdle()
        Espresso.pressBackUnconditionally()
        compose.waitForIdle()
    }

    private fun reportUi(
        picked: HazardKind? = null,
        selectingOther: Boolean = false,
        note: String = "",
        canPost: Boolean = true,
        posting: Boolean = false,
        postError: String? = null,
        unavailable: String? = null,
        onPickKind: (HazardKind) -> Unit = {},
        onBackToPicker: () -> Unit = {},
        onPost: () -> Unit = {},
        onDismiss: () -> Unit = {},
    ) = GuidanceHazardReportUi(
        point = if (unavailable == null) point else null,
        unavailable = unavailable,
        heading = 120,
        allowedKinds = HazardKind.visibleFor(allowSpeedCameras = true, allowPolice = true),
        picked = picked,
        selectingOther = selectingOther,
        note = note,
        canPost = canPost,
        posting = posting,
        postError = postError,
        onPickKind = onPickKind,
        onNoteChange = {},
        onConfirmOther = {},
        onBackToPicker = onBackToPicker,
        onPost = onPost,
        onDismiss = onDismiss,
    )

    @Test
    fun reportHazardIsNotOnTheBarBesideEnd() {
        compose.setContent {
            PubkyMapsTheme { GuidanceBar(GuidanceFixtures.ui().copy(onReportHazard = {})) }
        }
        compose.onNodeWithText("End").assertExists()
        compose.onAllNodesWithContentDescription("Report hazard").assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun reportHazardSitsOnTopOfTheMapButtonsFarFromEndAndItsCardTakesTheBarsPlace() {
        var opened = 0
        var ui by mutableStateOf(GuidanceFixtures.ui(onSearchAlongRoute = {}).copy(onReportHazard = { opened++ }))
        compose.setContent { PubkyMapsTheme { PlaceholderMap(guidance = ui) } }

        val report = compose.onNodeWithContentDescription("Report hazard").getUnclippedBoundsInRoot()
        val end = compose.onNodeWithText("End").getUnclippedBoundsInRoot()
        val voice = compose.onNodeWithContentDescription("Voice guidance", substring = true).getUnclippedBoundsInRoot()
        assertTrue("over the voice's switch, not next to End", report.bottom <= voice.top)
        assertTrue("a slip from Report never lands on End", end.top - report.bottom >= 96.dp)
        compose.onNodeWithContentDescription("Report hazard").performClick()
        assertEquals(1, opened)

        ui = ui.copy(onReportHazard = null, reportHazard = reportUi())
        compose.waitForIdle()
        compose.onNodeWithTag(GUIDANCE_HAZARD_CARD_TAG).assertExists()
        compose.onAllNodesWithText("End").assertCountEquals(0)
        compose.onAllNodesWithContentDescription("Report hazard").assertCountEquals(0)
        // The next turn's banner and the voice's switch stay in view.
        val banner = compose.onNodeWithTag("guidance-banner", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val card = compose.onNodeWithTag(GUIDANCE_HAZARD_CARD_TAG).getUnclippedBoundsInRoot()
        assertTrue("the card leaves the banner uncovered", banner.bottom <= card.top)
        compose.onNodeWithContentDescription("Voice guidance", substring = true).assertExists()
        // Search along the route would hide the banner and take the bar's place: not while the card is open.
        compose.onAllNodesWithContentDescription("Search along route").assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun deviceBackInGuidanceGoesOneStepBackThenClosesTheCardThenLeavesGuidanceAlone() {
        var picked by mutableStateOf<HazardKind?>(HazardKind.Police)
        var open by mutableStateOf(true)
        compose.setContent {
            PubkyMapsTheme {
                val card =
                    reportUi(picked = picked, onBackToPicker = { picked = null }, onDismiss = { open = false })
                        .takeIf { open }
                PlaceholderMap(guidance = GuidanceFixtures.ui(onSearchAlongRoute = {}).copy(reportHazard = card))
            }
        }
        compose.onNodeWithText("Post this hazard publicly?").assertExists()

        pressBack()
        assertEquals("one step back", null, picked)
        assertTrue(open)
        compose.onNodeWithText("Obstacle").assertExists()

        pressBack()
        assertEquals("out of the card", false, open)
        compose.onAllNodesWithTag(GUIDANCE_HAZARD_CARD_TAG).assertCountEquals(0)
        compose.onNodeWithText("End").assertExists()
    }

    @Test
    fun pickingAHazardOpensThePublicStepAndNeverPostsByItself() {
        var picked by mutableStateOf<HazardKind?>(null)
        var posted = 0
        compose.setContent {
            PubkyMapsTheme {
                GuidanceHazardCard(reportUi(picked = picked, onPickKind = { picked = it }, onPost = { posted++ }))
            }
        }
        compose.onNodeWithText("Obstacle").performClick()
        compose.waitForIdle()
        assertEquals(HazardKind.Obstacle, picked)
        assertEquals("picking a hazard must not post without explicit confirmation", 0, posted)

        compose.onNodeWithText("Post this hazard publicly?").assertExists()
        compose.onNodeWithText("At geo:35.68123,139.76712").assertExists()
        compose.onNodeWithText("Post").performClick()
        assertEquals(1, posted)
    }

    @Test
    fun deviceBackGoesOneStepBackFromThePublicStepThenClosesTheCard() {
        var picked by mutableStateOf<HazardKind?>(HazardKind.Ice)
        var dismissed = 0
        compose.setContent {
            PubkyMapsTheme {
                GuidanceHazardCard(reportUi(picked = picked, onBackToPicker = { picked = null }, onDismiss = { dismissed++ }))
            }
        }
        compose.onNodeWithText("Post this hazard publicly?").assertExists()

        pressBack()
        assertEquals(null, picked)
        assertEquals("one step back, not out of the card", 0, dismissed)
        compose.onNodeWithText("Obstacle").assertExists()

        pressBack()
        assertEquals(1, dismissed)
        assertTrue("the activity stays", !compose.activity.isFinishing)
    }

    @Test
    fun whilePostingBackAndCloseDoNothing() {
        var backs = 0
        var dismissed = 0
        compose.setContent {
            PubkyMapsTheme {
                GuidanceHazardCard(
                    reportUi(picked = HazardKind.Ice, posting = true, onBackToPicker = { backs++ }, onDismiss = { dismissed++ }),
                )
            }
        }
        compose.onNodeWithText("Post").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Close").assertIsNotEnabled()
        // Taken and ignored while the post goes out: it never falls through to what lies under the card.
        pressBack()
        assertEquals(0, backs)
        assertEquals(0, dismissed)
        assertTrue("the activity stays", !compose.activity.isFinishing)
    }

    @Test
    fun otherNeedsAValidNoteAndASignOutInBetweenSaysWhy() {
        var note by mutableStateOf("  ")
        var picked by mutableStateOf<HazardKind?>(null)
        var canPost by mutableStateOf(true)
        compose.setContent {
            PubkyMapsTheme {
                GuidanceHazardCard(reportUi(picked = picked, selectingOther = picked == null, note = note, canPost = canPost))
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

        picked = HazardKind.Other
        canPost = false
        compose.waitForIdle()
        compose.onNodeWithText("Sign in and allow typed posts in Settings → Experimental to post hazards.").assertExists()
        compose.onAllNodesWithText("Post").assertCountEquals(0)
    }

    @Test
    fun withoutAFreshPositionTheCardOnlySaysWhy() {
        var dismissed = 0
        compose.setContent {
            PubkyMapsTheme {
                GuidanceHazardCard(
                    reportUi(unavailable = "No fresh GPS position yet. Try again once GPS finds you.", onDismiss = { dismissed++ }),
                )
            }
        }
        compose.onNodeWithText("No fresh GPS position yet. Try again once GPS finds you.").assertExists()
        compose.onAllNodesWithText("Obstacle").assertCountEquals(0)
        compose.onAllNodesWithText("Post").assertCountEquals(0)
        compose.onNodeWithText("OK").performClick()
        assertEquals(1, dismissed)
    }
}
