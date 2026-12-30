package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.LocalImagePreload
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.RemoteImageContent
import to.pubky.maps.place.StreetLink
import to.pubky.maps.place.StreetLinkKind
import to.pubky.maps.place.StreetPhoto
import to.pubky.maps.place.StreetViewRoute
import to.pubky.maps.place.StreetViewer
import to.pubky.maps.place.StreetWalk
import to.pubky.maps.place.StreetWalkSource
import to.pubky.maps.place.StreetWalkState
import to.pubky.maps.place.start
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.ui.PubkyMapsTheme

/** A straight street northwards from 47° N 8° E, photos 6 m apart, and a side street 9 m to the east. */
internal object Street {
    private const val METRES_PER_DEGREE = 111_320.0
    val origin = GeoPoint(47.0, 8.0)

    fun at(
        north: Double,
        east: Double = 0.0,
    ) = GeoPoint(origin.lat + north / METRES_PER_DEGREE, origin.lon + east / (METRES_PER_DEGREE * 0.682))

    fun photo(
        n: Int,
        panorama: Boolean = true,
        author: String? = "Koreller",
    ) = StreetPhoto(
        id = "p$n",
        thumbnailUrl = "https://x.test/p$n/thumb.jpg",
        viewerUrl = "https://x.test/#focus=pic&pic=p$n",
        author = author,
        taken = "Jul 2025",
        licence = "CC-BY-SA-4.0",
        licenceUrl = "https://creativecommons.org/licenses/by-sa/4.0/",
        photoUrl = "https://x.test/p$n/sd.jpg",
        panorama = panorama,
        point = at(6.0 * n),
        heading = 0.0,
        sequence = "s",
        links =
            listOf(
                StreetLink("p${n - 1}", at(6.0 * (n - 1)), StreetLinkKind.Previous),
                StreetLink("p${n + 1}", at(6.0 * (n + 1)), StreetLinkKind.Next),
            ),
    )

    val side = StreetLink("x1", at(6.0 * 5, east = 9.0), StreetLinkKind.Other)

    fun state(
        n: Int = 5,
        panorama: Boolean = true,
    ) = photo(n, panorama).let { StreetWalkState(it, it.links + side) }
}

/**
 * Street view: the arrows on the road and what a tap on them or on the road does, the turn with
 * TalkBack, the photo's credits and Report, what it says while a photo loads or a server fails, and
 * how few controls it has.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class StreetViewerTest {
    @get:Rule
    val compose = createComposeRule()

    private var state by mutableStateOf<StreetWalkState?>(Street.state())
    private var yaw by mutableDoubleStateOf(0.0)
    private val steps = ArrayList<String>()
    private val opened = ArrayList<String>()
    private var retried = 0

    private val drawn: RemoteImageContent = { _, _, modifier, _, _, _ -> Box(modifier) }

    private fun show() {
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(LocalRemoteImage provides drawn) {
                    StreetViewer(state, { yaw }, { yaw = it }, { steps += it.id }, { retried++ }, { opened += it }, onBack = {})
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun eachStepHasAnArrowThatSaysWhereItGoesAndStepsThere() {
        show()
        compose.onNodeWithContentDescription("Next photo, 6 m ahead").performClick()
        compose.onNodeWithContentDescription("Previous photo, 6 m behind").performClick()
        compose.onNodeWithContentDescription("Other street, 9 m to the right").performClick()
        assertEquals(listOf("p6", "p4", "x1"), steps)
    }

    /**
     * A step changes the list of steps while the arrows of the old one are still laid out (the
     * emulator test crashed on it: an arrow read the new list at its old place).
     */
    @Test
    fun theStepsChangingUnderTheArrowsLaysThemOutAgain() {
        show()
        // Four arrows, then the next photo's two steps without the side street, then the turns arriving.
        compose.runOnUiThread { state = Street.photo(6).let { StreetWalkState(it, it.links) } }
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("Other street, 9 m to the right").assertCountEquals(0)
        compose.onNodeWithContentDescription("Previous photo, 6 m behind").assertExists()
        compose.runOnUiThread { state = Street.photo(6).let { StreetWalkState(it, listOf(it.links[1])) } }
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription("Previous photo, 6 m behind").assertCountEquals(0)
        compose.runOnUiThread { state = Street.state(6) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Next photo, 6 m ahead").assertExists()
    }

    @Test
    fun aTapOnTheRoadStepsTheWayItPointsAndATapOnTheSkyDoesNot() {
        show()
        val stage = compose.onNodeWithContentDescription("Street view, photo by Koreller, Jul 2025, looking north")
        // Above the road: nothing.
        stage.performTouchInput { click(center.copy(y = height * 0.3f)) }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), steps)
        // The road straight ahead: the next photo.
        stage.performTouchInput { click(center.copy(y = height * 0.8f)) }
        compose.waitForIdle()
        assertEquals(listOf("p6"), steps)
    }

    @Test
    fun turningIsATalkBackActionAndTheViewSaysWhichWayItLooks() {
        show()
        val stage = compose.onNodeWithContentDescription("Street view, photo by Koreller, Jul 2025, looking north")
        val turnRight =
            stage
                .fetchSemanticsNode()
                .config[SemanticsActions.CustomActions]
                .first { it.label == "Turn right" }
        compose.runOnUiThread { turnRight.action() }
        compose.waitForIdle()
        assertEquals(45.0, yaw, 0.001)
        compose.onNodeWithContentDescription("Street view, photo by Koreller, Jul 2025, looking north-east").assertExists()
        // The arrows say where their steps lie from the new direction.
        compose.onNodeWithContentDescription("Other street, 9 m to the right").assertExists()
        compose.onNodeWithContentDescription("Next photo, 6 m to the left").assertExists()
    }

    @Test
    fun aFlatPhotoLooksWhereItsCameraLookedAndCannotTurn() {
        yaw = 120.0
        state = Street.state(panorama = false)
        show()
        assertEquals(0.0, yaw, 0.001)
        val stage = compose.onNodeWithContentDescription("Street view, photo by Koreller, Jul 2025, looking north")
        assertTrue(stage.fetchSemanticsNode().config[SemanticsActions.CustomActions].isEmpty())
    }

    @Test
    fun thePhotoNamesWhoTookItWhenItsLicenceAndReportsOnPanoramax() {
        show()
        compose.onNodeWithText("Koreller").assertExists()
        compose.onNodeWithText("Jul 2025 · 360° photo").assertExists()
        compose.onNodeWithText("Panoramax, CC BY-SA 4.0").performClick()
        compose.onNodeWithContentDescription("Report").performClick()
        assertEquals(listOf("https://creativecommons.org/licenses/by-sa/4.0/", "https://x.test/#focus=pic&pic=p5"), opened)
    }

    @Test
    fun aBlankLicenceFallsBackToPanoramaxCredit() {
        val current = Street.state()
        state = current.copy(photo = Street.photo(5).copy(licence = "   ", licenceUrl = null))
        show()
        compose.onNodeWithText("Panoramax").assertExists()
        compose.onAllNodesWithText("Panoramax,    ").assertCountEquals(0)
    }

    @Test
    fun beforeTheFirstPhotoItSaysWhatIsHappening() {
        state = null
        show()
        compose.onNodeWithText("Loading street view…").assertExists()
        compose.runOnUiThread { state = StreetWalkState(failed = true) }
        compose.onNodeWithText("No Panoramax server could be reached.").assertExists()
        compose.onNodeWithText("Try again").performClick()
        assertEquals(1, retried)
        compose.runOnUiThread { state = StreetWalkState(gone = true) }
        compose.onNodeWithText("Panoramax has no photo here.").assertExists()
    }

    @Test
    fun aFailedStepKeepsThePhotoAndOffersTryAgain() {
        state = Street.state().copy(failed = true)
        show()
        compose.onNodeWithText("Couldn't reach Panoramax").assertExists()
        compose.onNodeWithText("Koreller").assertExists()
        compose.onNodeWithText("Try again").performClick()
        assertEquals(1, retried)
    }

    /**
     * Tap targets: Back, an arrow per step (three here), the licence and Report: 6. The viewer before
     * had 7 with four photos of a place (Back, the licence, Open in Panoramax, four photos) and no way
     * to move.
     */
    @Test
    fun streetViewHasBackAnArrowPerStepTheLicenceAndReport() {
        show()
        compose
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick), useUnmergedTree = true)
            .assertCountEquals(6)
        compose.onAllNodesWithContentDescription("Back").assertCountEquals(1)
    }
}

/**
 * Step-failed notice layout and dark-mode border, run with native graphics so text is measured with
 * real fonts and pixels reflect the rendered `outlineVariant` border.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class StreetViewerStepNoticeTest {
    @get:Rule
    val compose = createComposeRule()

    private fun showNotice(
        dark: Boolean = false,
        fontScale: Float = 1f,
        onScheme: (Color) -> Unit = {},
    ) {
        compose.setContent {
            PubkyMapsTheme(darkTheme = dark) {
                onScheme(MaterialTheme.colorScheme.outlineVariant)
                val density = LocalDensity.current
                CompositionLocalProvider(
                    LocalDensity provides Density(density.density, fontScale = fontScale),
                    LocalRemoteImage provides { _, _, modifier, _, _, _ -> Box(modifier) },
                ) {
                    StreetViewer(
                        state = Street.state().copy(failed = true),
                        yaw = { 0.0 },
                        onYaw = {},
                        onStep = {},
                        onRetry = {},
                        onOpenLink = {},
                        onBack = {},
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun atNormalFontTryAgainSitsBesideTheStepNotice() {
        showNotice(fontScale = 1f)
        val note = compose.onNodeWithText("Couldn't reach Panoramax").getUnclippedBoundsInRoot()
        val retry = compose.onNodeWithText("Try again").getUnclippedBoundsInRoot()
        assertTrue("Try again ($retry) should sit beside the note ($note) at 100% font", retry.left >= note.right)
    }

    @Test
    fun atLargestFontTryAgainSitsUnderTheStepNoticeWithBackAtTheTop() {
        showNotice(fontScale = 2f)
        val back = compose.onNodeWithContentDescription("Back").getUnclippedBoundsInRoot()
        val note = compose.onNodeWithText("Couldn't reach Panoramax").getUnclippedBoundsInRoot()
        val retry = compose.onNodeWithText("Try again").getUnclippedBoundsInRoot()
        assertTrue("Try again ($retry) should sit under the note ($note) at 200% font", retry.top >= note.bottom)
        assertTrue("Notice ($note) should use full width over Try again ($retry)", note.right > retry.left)
        assertTrue("Back ($back) should align with the top of the notice ($note)", back.top <= note.top)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun atTabletWidthTheStepNoticeHugsItsContentBesideBack() {
        showNotice(fontScale = 1f)
        val note = compose.onNodeWithText("Couldn't reach Panoramax").getUnclippedBoundsInRoot()
        val retry = compose.onNodeWithText("Try again").getUnclippedBoundsInRoot()
        assertTrue("Try again ($retry) should sit beside the note ($note)", retry.left >= note.right)
        assertTrue("Notice pill should hug its text on tablet instead of spanning 1280 dp ($retry)", retry.right < 450.dp)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-mdpi")
    fun inDarkModeTheStepNoticeDrawsAnOutlineVariantEdge() {
        var outline = Color.Unspecified
        showNotice(dark = true) { outline = it }
        val notice = compose.onNodeWithText("Couldn't reach Panoramax").getUnclippedBoundsInRoot()
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        val (y, xStart, xEnd) =
            with(compose.density) {
                Triple(
                    ((notice.top.toPx() + notice.bottom.toPx()) / 2f).toInt().coerceIn(0, pixels.height - 1),
                    (notice.left.toPx() - 20.dp.toPx()).toInt().coerceAtLeast(0),
                    (notice.left.toPx() - 12.dp.toPx())
                        .toInt()
                        .coerceAtLeast(0)
                        .coerceAtMost(pixels.width - 1),
                )
            }
        val hasEdge =
            (xStart..xEnd).any { x ->
                val c = pixels[x, y]
                kotlin.math.abs(c.red - outline.red) < 0.03f &&
                    kotlin.math.abs(c.green - outline.green) < 0.03f &&
                    kotlin.math.abs(c.blue - outline.blue) < 0.03f
            }
        assertTrue("Expected dark StepNotice to draw outlineVariant edge left of $notice", hasEdge)
    }
}

/**
 * Street view on the walk: a step to a photo asked for ahead shows at once, its picture handed to the
 * image loader before the step.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class StreetViewRouteTest {
    @get:Rule
    val compose = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After
    fun stop() = scope.cancel()

    private val source =
        object : StreetWalkSource {
            val asked = ArrayList<String>()

            override suspend fun photo(id: String): SourceAnswer<StreetPhoto?> {
                asked += id
                return SourceAnswer.Answered(id.removePrefix("p").toIntOrNull()?.let { Street.photo(it) }, "https://x.test")
            }

            override suspend fun around(
                point: GeoPoint,
                radiusM: Double,
                sequence: String?,
            ): SourceAnswer<List<StreetPhoto>> = SourceAnswer.Answered(emptyList(), "https://x.test")
        }

    @Test
    fun aStepAskedForAheadShowsAtOnceWithItsPictureLoadedBefore() {
        val walk = StreetWalk(source, scope)
        val preloaded = ArrayList<String>()
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(
                    LocalRemoteImage provides { _, _, modifier, _, _, _ -> Box(modifier) },
                    LocalImagePreload provides { { photo: StreetPhoto -> preloaded += photo.photoUrl } },
                ) {
                    StreetViewRoute(walk, onOpenLink = {}, onBack = {}, minimap = { _, modifier -> Box(modifier) })
                }
            }
        }
        compose.runOnUiThread {
            walk.start(
                to.pubky.maps.place.StreetViewStart
                    .AtPhoto(Street.photo(5), face = Street.at(30.0, east = 20.0)),
            )
        }
        compose.waitForIdle()
        assertTrue(preloaded.toString(), "https://x.test/p6/sd.jpg" in preloaded)
        // Turned to face the place, east of the photo.
        compose.onNodeWithContentDescription("Street view, photo by Koreller, Jul 2025, looking east").assertExists()
        val askedBefore = source.asked.size
        compose.onNodeWithContentDescription("Next photo, 6 m to the left").performClick()
        compose.waitForIdle()
        assertEquals(
            "p6",
            walk.state.value
                ?.photo
                ?.id,
        )
        // Shown from what was asked ahead: the step asked for the photo after it, not for itself.
        assertTrue(source.asked.drop(askedBefore).none { it == "p6" })
    }
}

/** With "Remove animations", a step shows the new photo one frame later, the old one gone. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class StreetViewerWithoutAnimationsTest {
    private class Scale(
        override val scaleFactor: Float,
    ) : MotionDurationScale

    @get:Rule
    val compose = createComposeRule(effectContext = Scale(0f))

    private var state by mutableStateOf<StreetWalkState?>(Street.state())

    @Test
    fun aStepIsThereOnTheNextFrame() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(LocalRemoteImage provides { _, _, modifier, _, _, _ -> Box(modifier) }) {
                    StreetViewer(state, { 0.0 }, {}, {}, {}, {}, onBack = {})
                }
            }
        }
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        compose.runOnUiThread {
            state = Street.state(6).let { it.copy(photo = it.photo?.copy(author = "immergis")) }
            Snapshot.sendApplyNotifications()
        }
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        compose.onNodeWithText("immergis").assertExists()
        compose.onAllNodesWithContentDescription("Street view, photo by Koreller, Jul 2025, looking north").assertCountEquals(0)
    }
}
