package to.pubky.maps.android

import android.os.Bundle
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.HazardSpot
import to.pubky.maps.map.rememberGuidanceHazardReport
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.HazardReportPhase
import to.pubky.maps.write.TypedDraft

/**
 * Verifies real Android [Bundle] save/restore across [ComponentActivity] destruction while a
 * hazard report finishes on [to.pubky.maps.write.WriteController] before the new Activity is created.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class GuidanceHazardRecreationTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val point = GeoPoint(35.68123, 139.76712)
    private var activeScope: CoroutineScope? = null

    @After
    fun tearDown() {
        activeScope?.cancel()
        activeScope = null
    }

    private fun idleMain() {
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
        }
    }

    @Test
    fun activityDestroyedMidSendAndCompletedBeforeRecreateClosesCardImmediately() {
        val scheduler = TestCoroutineScheduler()
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(scheduler))
        activeScope = scope
        val builtDrafts = mutableListOf<TypedDraft>()
        val writer = hazardTestWriteController(scope, scheduler, onBuildTypedPost = { builtDrafts += it })
        scheduler.runCurrent()

        fun attachContent(activity: ComponentActivity) {
            activity.setContent {
                PubkyMapsTheme {
                    val host =
                        rememberGuidanceHazardReport(
                            guiding = true,
                            isTransit = false,
                            arrived = false,
                            writes = writer,
                            typedPosts = true,
                            typedPostsGrant = TypedPostsGrant.Allowed,
                            allowSpeedCameraHazards = true,
                            allowPoliceHazards = true,
                            readSpot = { HazardSpot.At(point, heading = 120) },
                        )
                    PlaceholderMap(
                        guidance =
                            GuidanceFixtures.ui().copy(
                                onReportHazard = host.onOpen,
                                reportHazard = host.card,
                            ),
                    )
                }
            }
        }

        val bundle = Bundle()
        val first = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        var second: ActivityController<ComponentActivity>? = null
        try {
            attachContent(first.get())
            idleMain()
            compose.onNodeWithContentDescription("Report hazard").performClick()
            idleMain()
            compose.onNodeWithText("Ice").performClick()
            idleMain()
            compose.onNodeWithText("Post").performClick()
            idleMain()
            assertEquals(1, builtDrafts.size)
            assertEquals(HazardReportPhase.Sending, writer.hazardReport.value?.phase)

            first
                .saveInstanceState(bundle)
                .pause()
                .stop()
                .destroy()
            // Send completes while no Activity exists.
            scheduler.runCurrent()
            assertEquals(HazardReportPhase.Sent, writer.hazardReport.value?.phase)

            second =
                Robolectric
                    .buildActivity(ComponentActivity::class.java)
                    .create(bundle)
                    .start()
                    .resume()
                    .visible()
            attachContent(second.get())
            idleMain()

            compose.onAllNodesWithText("Post this hazard publicly?").assertCountEquals(0)
            compose.onNodeWithContentDescription("Report hazard").assertExists()
            compose.onNodeWithText("End").assertExists()
            assertNull(writer.hazardReport.value)
            assertEquals(1, builtDrafts.size)
        } finally {
            if (!first.get().isDestroyed) first.destroy()
            second?.destroy()
        }
    }
}
