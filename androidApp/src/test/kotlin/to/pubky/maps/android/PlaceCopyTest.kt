package to.pubky.maps.android

import android.content.ClipboardManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkProvider
import to.pubky.maps.place.PlaceHeader
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.ui.PubkyMapsTheme

/** The place page copies its coordinates (a tap on their row) and its address (a long press on the line under the category). */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class PlaceCopyTest {
    @get:Rule
    val compose = createComposeRule()

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = null,
            provider = LinkProvider.Google,
        )

    private val page =
        PlacePageState(
            place =
                PlaceRef(
                    "https://www.openstreetmap.org/node/1",
                    "Kunsthaus",
                    GeoPoint(47.3701, 8.5481),
                    null,
                    PlaceSource.Map,
                    address = "Heimplatz 1, 8001 Zürich",
                ),
            loading = emptySet(),
        )

    private val actions =
        PlacePageActions(onClose = {}, onShare = null, openIn = emptyList(), onOpenIn = {}, onOpenLink = {}, onLoadMorePosts = {})

    private val haptics = mutableListOf<HapticFeedbackType>()

    private val clipboard: ClipboardManager
        get() = RuntimeEnvironment.getApplication().getSystemService(ClipboardManager::class.java)

    private val clipText: String?
        get() =
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString()

    @Before
    fun showPage() {
        haptics.clear()
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(
                    LocalHapticFeedback provides
                        object : HapticFeedback {
                            override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
                                haptics.add(hapticFeedbackType)
                            }
                        },
                ) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        PlaceHeader(page, context, actions)
                        PlaceSections(page, context, actions)
                    }
                }
            }
        }
        compose.waitForIdle()
        // The clock moves only when a test moves it, so the "Copied" mark is seen before its timer ends.
        compose.mainClock.autoAdvance = false
    }

    @Test
    fun aTapOnTheCoordinatesCopiesThemAndSaysSoForAMoment() {
        compose.onNodeWithText("47.3701, 8.5481").performClick()
        frames()

        assertEquals("47.3701, 8.5481", clipText)
        compose.onNodeWithText("Copied").assertExists()
        compose.mainClock.advanceTimeBy(2_500)
        frames()
        assertEquals(0, compose.onAllNodesWithText("Copied").fetchSemanticsNodes().size)
    }

    @Test
    fun aSecondTapOnTheCoordinatesRestartsTheTwoSecondCopiedMark() {
        compose.onNodeWithText("47.3701, 8.5481").performClick()
        frames()
        compose.onNodeWithText("Copied").assertExists()

        compose.mainClock.advanceTimeBy(1_500)
        frames()
        compose.onNodeWithText("Copied").assertExists()

        // While "Copied" shows, the row is found by it: TalkBack hears "Coordinates copied" alone.
        compose.onNode(hasClickAction() and hasText("Copied")).performClick()
        frames()
        compose.onNodeWithText("Copied").assertExists()

        // 2,500 ms after the first tap (past its 2 s deadline), 1,000 ms after the second tap.
        compose.mainClock.advanceTimeBy(1_000)
        frames()
        compose.onNodeWithText("Copied").assertExists()

        // 2,200 ms after the second tap, the restarted timer clears the mark.
        compose.mainClock.advanceTimeBy(1_200)
        frames()
        assertEquals(0, compose.onAllNodesWithText("Copied").fetchSemanticsNodes().size)
    }

    @Test
    fun aLongPressOnTheAddressCopiesTheAddressAloneNotWhereTheLinkCameFrom() {
        // A long press waits out its timeout on the clock.
        compose.mainClock.autoAdvance = true
        compose.onNodeWithText("Heimplatz 1, 8001 Zürich\u00A0· From a Google Maps link").performTouchInput { longClick() }

        assertEquals("Heimplatz 1, 8001 Zürich", clipText)
        assertEquals(listOf(HapticFeedbackType.LongPress), haptics)
    }

    @Test
    fun aLongPressOnTheAddressTriggersLongPressHapticAndRestartsTheCopiedMark() {
        compose.onNodeWithText("Heimplatz 1, 8001 Zürich\u00A0· From a Google Maps link").performTouchInput { longClick() }
        frames()

        assertEquals("Heimplatz 1, 8001 Zürich", clipText)
        assertEquals(listOf(HapticFeedbackType.LongPress), haptics)
        compose.onNodeWithText("Address copied").assertExists()

        // longClick() advances ~500 ms for the long-press timeout, so 1,000 ms keeps us inside the first 2 s timer.
        compose.mainClock.advanceTimeBy(1_000)
        frames()
        compose.onNodeWithText("Address copied").assertExists()

        // Second long press on the row while "Address copied" is shown restarts the timer and fires haptics again.
        compose.onNodeWithText("Address copied").performTouchInput { longClick() }
        frames()
        assertEquals(listOf(HapticFeedbackType.LongPress, HapticFeedbackType.LongPress), haptics)
        compose.onNodeWithText("Address copied").assertExists()

        // Past the first 2 s deadline (~2,500+ ms after the first copy), ~1,050 ms into the restarted timer.
        compose.mainClock.advanceTimeBy(1_000)
        frames()
        compose.onNodeWithText("Address copied").assertExists()

        // Past the restarted 2 s deadline (~2,250+ ms after the second copy).
        compose.mainClock.advanceTimeBy(1_200)
        frames()
        assertEquals(0, compose.onAllNodesWithText("Address copied").fetchSemanticsNodes().size)
    }

    @Test
    fun talkBackOffersCopyAddressAsTheLongPressActionAndTheLineSaysItCopied() {
        val line =
            compose.onNode(
                SemanticsMatcher("long press copies the address") {
                    it.config.getOrElseNullable(SemanticsActions.OnLongClick) { null }?.label == "Copy address"
                },
            )
        line.performSemanticsAction(SemanticsActions.OnLongClick)
        frames()

        assertEquals("Heimplatz 1, 8001 Zürich", clipText)
        compose.onNodeWithText("Address copied").assertExists()
        compose.mainClock.advanceTimeBy(2_500)
        frames()
        assertEquals(0, compose.onAllNodesWithText("Address copied").fetchSemanticsNodes().size)
    }

    /**
     * Draws two frames, enough for a tap's state to show, without running the two-second timer; after each,
     * the main looper runs the layout (with the clock stopped, a frame recomposes but does not lay out).
     */
    private fun frames() {
        repeat(2) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
    }
}
