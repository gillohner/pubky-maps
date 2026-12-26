package to.pubky.maps.android

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.OpenInApp
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OpenInAction
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.place.PlaceHeader
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.place.RouteStartChoice
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SHEET_HANDLE
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnPlace
import to.pubky.maps.write.SavedEntry

/**
 * The place page's actions (redesign slice 3): at the sheet's lowest stop only Directions, with its
 * word, and Bookmark; over it Share and More (every other action, each by its words) join them. The
 * panel beside the map on a wide screen shows all four and Close. Every icon is a 48 dp target whose
 * words are its TalkBack label and its long-press tooltip. The screenshots are of the whole screen, as
 * the More menu and the tooltip are popups.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
@OptIn(ExperimentalRoborazziApi::class)
class PlaceIconActionsTest {
    @get:Rule
    val compose = createComposeRule()

    private val osm = "https://www.openstreetmap.org/node/270803095"

    private val page =
        PlacePageState(
            PlaceRef(
                uri = osm,
                name = "Conditorei Schober",
                point = GeoPoint(47.3722, 8.5446),
                osm = OsmId(OsmType.Node, 270803095),
                source = PlaceSource.Map,
                address = "Napfgasse 4, 8001 Zürich",
                category = "Café",
            ),
            loading = emptySet(),
        )

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = "850 m",
        )

    private val organic =
        OpenInAction(OpenInApp.OrganicMaps, "Organic Maps", "om://map?ll=47.37,8.54", "app.organicmaps", inBrowser = false)
    private val google = OpenInAction(OpenInApp.GoogleMaps, "Google Maps", "https://www.google.com/maps", null, inBrowser = true)

    /** What was tapped, by the action's words. */
    private val tapped = mutableListOf<String>()
    private val opened = mutableListOf<OpenInAction>()
    private var bookmarked by mutableStateOf(false)
    private var addStop by mutableStateOf(false)

    private fun actions() =
        PlacePageActions(
            onClose = {},
            onShare = { tapped += "Share" },
            openIn = listOf(organic, google),
            onOpenIn = { opened += it },
            onOpenLink = {},
            onLoadMorePosts = {},
            writes =
                PlaceWriteActions(
                    own =
                        if (bookmarked) {
                            OwnPlace.None.copy(
                                saved = listOf(SavedEntry(osm, Kept.Private, "Conditorei Schober")),
                            )
                        } else {
                            OwnPlace.None
                        },
                    viewer = "8pinxsr5ctu1ou5ruzomw4fiz4fe1jybsr6o9dnb8jxcc7bpc3wo",
                    onToggleSave = { tapped += "Bookmark" },
                    onTag = { tapped += "Tag" },
                    onToggleTag = {},
                    onPost = { tapped += "Post" },
                    onPhoto = {},
                    onAddToList = { tapped += "Add to collection" },
                ),
            onDirections = { tapped += "Directions" },
            onAddStop = if (addStop) ({ tapped += "Add stop" }) else null,
            routeStart = RouteStartChoice(chosen = false, onToggle = { tapped += "Start here" }),
        )

    /** The view the screen is in, for what TalkBack is given. */
    private var hostView: View? = null

    private var stop by mutableStateOf(SheetStop.Lowest)

    private fun show(at: SheetStop = SheetStop.Lowest) {
        stop = at
        compose.setContent {
            hostView = LocalView.current
            PubkyMapsTheme {
                val actions = actions()
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = isSystemInDarkTheme())
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    placePage =
                        PlacePageSlot(
                            full = stop == SheetStop.Full,
                            sheet = { frame ->
                                PlaceSheet(page, context, actions, stop, { stop = it }, frame)
                            },
                            panel = { modifier -> PlacePanel(page, context, actions, modifier) },
                        ),
                ) { Placeholder() }
            }
        }
        compose.waitForIdle()
    }

    @Composable
    private fun Placeholder() {
        Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
    }

    private fun iconButton(label: String) = compose.onNode(hasContentDescription(label) and hasClickAction())

    /** The area a finger can tap, at least 48 x 48 dp (the screenshots are at mdpi: 1 px is 1 dp). */
    private fun SemanticsNodeInteraction.assertTouchTargetAtLeast48Dp(): SemanticsNodeInteraction {
        val touch = fetchSemanticsNode().touchBoundsInRoot
        assertTrue("touch target ${touch.width} x ${touch.height} px", touch.width >= 48f && touch.height >= 48f)
        return this
    }

    /** The tap targets inside the place sheet (or panel): every node TalkBack or a finger can click. */
    private fun tapTargets(): List<String> =
        compose
            .onAllNodes(
                hasClickAction() and hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Conditorei Schober")),
            ).fetchSemanticsNodes()
            // What the sheet's edge cuts off is not on the screen: its bounds clipped to the sheet are empty.
            .filter { it.boundsInRoot.height > 0f && it.boundsInRoot.width > 0f }
            .map { node ->
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
                    ?: node.config
                        .getOrNull(SemanticsProperties.Text)
                        ?.joinToString()
                        .orEmpty()
            }

    @Test
    fun theLowestStopHasThreeTapTargetsTheHandleDirectionsAndBookmark() {
        show()
        assertEquals(listOf(SHEET_HANDLE, "Directions", "Bookmark"), tapTargets())
        compose.onNode(hasText("Directions") and hasClickAction()).assertIsDisplayed().assertTouchTargetAtLeast48Dp()
        iconButton("Bookmark").assertIsDisplayed().assertTouchTargetAtLeast48Dp()
        iconButton("Share").assertDoesNotExist()
        iconButton("More").assertDoesNotExist()
        captureScreenRoboImage("screenshots/place-actions-phone-light.png")
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-mdpi")
    fun theLowestStopPhoneDark() {
        show()
        captureScreenRoboImage("screenshots/place-actions-phone-dark.png")
    }

    @Test
    fun overTheLowestStopShareAndMoreJoinThem() {
        show()
        // The handle steps the sheet up: Share and More fade in beside Bookmark.
        compose.onNodeWithContentDescription(SHEET_HANDLE).performClick()
        compose.waitForIdle()
        assertEquals(SheetStop.Half, stop)
        iconButton("Share").assertIsDisplayed().assertTouchTargetAtLeast48Dp()
        iconButton("More").assertIsDisplayed().assertTouchTargetAtLeast48Dp()
        // And leave again when it comes back down.
        val handle = compose.onNodeWithContentDescription(SHEET_HANDLE).fetchSemanticsNode()
        compose.runOnIdle { handle.config[SemanticsActions.CustomActions].single { it.label == "Collapse" }.action() }
        compose.waitForIdle()
        assertEquals(SheetStop.Lowest, stop)
        iconButton("Share").assertDoesNotExist()
    }

    @Test
    fun aFlickDownFromTheLowestStopClosesThePlace() {
        show()
        for (ms in listOf(50L, 200L)) {
            stop = SheetStop.Lowest
            compose.waitForIdle()
            // From the handle to the screen's bottom edge, as a finger flicks the sheet away.
            compose.onNodeWithContentDescription(SHEET_HANDLE).performTouchInput { swipe(center, Offset(centerX, centerY + 180f), ms) }
            compose.waitForIdle()
            assertEquals("a flick of $ms ms", SheetStop.Hidden, stop)
        }
    }

    @Test
    fun eachActionDoesItsAction() {
        show(SheetStop.Half)
        compose.onNode(hasText("Directions") and hasClickAction()).performClick()
        iconButton("Bookmark").performClick()
        iconButton("Share").performClick()
        listOf("Start here", "Tag", "Post", "Add to collection").forEach { label ->
            iconButton("More").performClick()
            compose.onNode(hasText(label) and hasAnyAncestor(isPopup())).performClick()
            compose.waitForIdle()
        }
        iconButton("More").performClick()
        compose.onNode(hasText("Open in Google Maps (web)") and hasAnyAncestor(isPopup())).performClick()
        assertEquals(listOf("Directions", "Bookmark", "Share", "Start here", "Tag", "Post", "Add to collection"), tapped)
        assertEquals(listOf(google), opened)
    }

    @Test
    fun theMoreMenuHasEveryOtherActionByItsWords() {
        show(SheetStop.Half)
        iconButton("More").performClick()
        listOf("Start here", "Tag", "Post", "Add to collection", "Open in Organic Maps", "Open in Google Maps (web)").forEach {
            compose.onNode(hasText(it) and hasAnyAncestor(isPopup())).assertIsDisplayed()
        }
        captureScreenRoboImage("screenshots/place-actions-more-phone-light.png")
    }

    @Test
    @Config(qualifiers = "+night-mdpi")
    fun theMoreMenuPhoneDark() {
        show(SheetStop.Half)
        iconButton("More").performClick()
        compose.onNode(hasText("Tag") and hasAnyAncestor(isPopup())).assertIsDisplayed()
        captureScreenRoboImage("screenshots/place-actions-more-phone-dark.png")
    }

    @Test
    fun aBookmarkedPlaceSaysBookmarked() {
        bookmarked = true
        show()
        iconButton("Bookmarked").assertIsDisplayed()
        iconButton("Bookmark").assertDoesNotExist()
    }

    @Test
    fun aLongPressShowsTheWords() {
        show()
        compose.onNodeWithText("Bookmark").assertDoesNotExist()
        iconButton("Bookmark").performTouchInput { longClick() }
        compose.onNodeWithText("Bookmark").assertExists()
        captureScreenRoboImage("screenshots/place-actions-tooltip-phone-light.png")
    }

    @Test
    fun theLargestFontKeepsOneRow() {
        RuntimeEnvironment.setFontScale(2f)
        show(SheetStop.Half)
        val directions = compose.onNode(hasText("Directions") and hasClickAction()).getUnclippedBoundsInRoot()
        val more = iconButton("More").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("More is on Directions' line: $directions, $more", more.top < directions.bottom && more.bottom > directions.top)
        captureScreenRoboImage("screenshots/place-actions-large-font-phone-light.png")
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-night-mdpi")
    fun aSmallPhoneKeepsOneRow() {
        show(SheetStop.Half)
        iconButton("More").assertIsDisplayed()
        captureScreenRoboImage("screenshots/place-actions-half-smallphone-dark.png")
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-notnight-mdpi")
    fun aSmallPhoneAtTheLargestFontPutsShareUnderMore() {
        RuntimeEnvironment.setFontScale(2f)
        show(SheetStop.Half)
        val more = iconButton("More").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("More ends at ${more.right}, inside the 360 dp screen", more.right.value <= 360f)
        iconButton("Share").assertDoesNotExist()
        iconButton("More").performClick()
        compose.onNode(hasText("Share") and hasAnyAncestor(isPopup())).assertIsDisplayed()
        captureScreenRoboImage("screenshots/place-actions-large-font-smallphone-light.png")
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-notnight-mdpi")
    fun aSmallPhoneAtTheLargestFontWithAddStopPutsAddStopUnderMore() {
        RuntimeEnvironment.setFontScale(2f)
        addStop = true
        show(SheetStop.Half)
        val more = iconButton("More").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("More ends at ${more.right}, inside the 360 dp screen", more.right.value <= 360f)
        iconButton("Add stop").assertDoesNotExist()
        iconButton("More").performClick()
        compose.onNode(hasText("Add stop") and hasAnyAncestor(isPopup())).assertIsDisplayed().performClick()
        assertEquals(listOf("Add stop"), tapped)
    }

    @Test
    fun theActionBarCountsTheGapBetweenAddStopAndBookmarkIcons() {
        addStop = true
        var headerWidth by mutableStateOf(412.dp)
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.width(headerWidth)) {
                    PlaceHeader(page, context, actions(), expanded = true)
                }
            }
        }
        compose.waitForIdle()
        val directionsBounds = compose.onNode(hasText("Directions") and hasClickAction()).getUnclippedBoundsInRoot()
        val directionsWidth = directionsBounds.right - directionsBounds.left
        val horizontalPadding = directionsBounds.left * 2
        val barWidthWithOneGap = directionsWidth + 4.dp + 48.dp * 3
        // 2 dp wider than a single-gap calculation, 2 dp narrower than the actual row with two 4 dp gaps.
        headerWidth = horizontalPadding + barWidthWithOneGap + 2.dp
        compose.waitForIdle()
        val more = iconButton("More").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(
            "More ends at ${more.right}, inside ${(headerWidth - directionsBounds.left).value} dp",
            more.right.value <= (headerWidth - directionsBounds.left).value + 0.5f,
        )
        iconButton("Add stop").assertDoesNotExist()
        iconButton("More").performClick()
        compose.onNode(hasText("Add stop") and hasAnyAncestor(isPopup())).assertIsDisplayed()
    }

    private fun panel(screenshot: String) {
        show()
        compose.onNode(hasText("Directions") and hasClickAction()).assertIsDisplayed().assertTouchTargetAtLeast48Dp()
        listOf("Bookmark", "Share", "More", "Close").forEach { iconButton(it).assertIsDisplayed().assertTouchTargetAtLeast48Dp() }
        compose.onNodeWithContentDescription(SHEET_HANDLE).assertDoesNotExist()
        captureScreenRoboImage("screenshots/$screenshot.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun theTabletPanelShowsEveryActionAndClose() = panel("place-actions-tablet-light")

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun theTabletPanelDark() = panel("place-actions-tablet-dark")

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun thePanelsMoreHasTheRest() {
        show()
        iconButton("More").performClick()
        compose.onNode(hasText("Tag") and hasAnyAncestor(isPopup())).assertIsDisplayed()
        captureScreenRoboImage("screenshots/place-actions-more-tablet-light.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun thePanelsMoreDark() {
        show()
        iconButton("More").performClick()
        compose.onNode(hasText("Tag") and hasAnyAncestor(isPopup())).assertIsDisplayed()
        captureScreenRoboImage("screenshots/place-actions-more-tablet-dark.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun theTabletPanelAtTheLargestFont() {
        RuntimeEnvironment.setFontScale(2f)
        panel("place-actions-large-font-tablet-light")
    }
}
