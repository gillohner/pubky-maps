package to.pubky.maps.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.OPENING_LINK
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePart
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.ui.LOADING
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SHEET_HANDLE
import to.pubky.maps.ui.SheetStop

/**
 * TalkBack is never left with a silent sheet while something loads: a link still being read opens a
 * sheet titled "Opening the link…" whose grey bars say "Loading…" once, and a place whose card is
 * still on its way says "Loading…" where its photo, text and details come.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class PlaceLoadingTalkBackTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aLinkBeingReadIsAPaneThatSaysLoading() {
        compose.setContent { PubkyMapsTheme { PlaceholderMap(placePage = placeSlot(null, stop = SheetStop.Lowest)) } }
        compose.waitForIdle()
        compose
            .onNodeWithContentDescription(LOADING)
            .assertExists()
        compose
            .onAllNodesWithContentDescription(LOADING)
            .assertCountEquals(1)
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, OPENING_LINK)).assertExists()
    }

    @Test
    fun aCardStillLoadingSaysLoadingWhereItComes() {
        val place = PlaceRef("osm:node/1", "Kunsthaus", GeoPoint(47.3702, 8.5486), null, PlaceSource.Pinakes)
        compose.setContent {
            PubkyMapsTheme {
                PlaceholderMap(placePage = placeSlot(PlacePageState(place, loading = setOf(PlacePart.Card)), stop = SheetStop.Half))
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(LOADING).assertExists()
        compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Kunsthaus")).assertExists()
    }

    @Test
    fun atTheLowestStopTheNameSaysLoadingWhileThePageIsOutOfReach() {
        val place = PlaceRef("osm:node/1", "Kunsthaus", GeoPoint(47.3702, 8.5486), null, PlaceSource.Pinakes)
        var page by mutableStateOf(PlacePageState(place))
        compose.setContent { PubkyMapsTheme { PlaceholderMap(placePage = placeSlot(page, stop = SheetStop.Lowest)) } }
        compose.waitForIdle()
        // The page's grey bars are under the header, out of TalkBack's tree at this stop: the name says it.
        compose.onAllNodesWithContentDescription(LOADING).assertCountEquals(0)
        compose.onNodeWithText("Kunsthaus").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, LOADING))
        // Once every part has answered, nothing says it.
        page = PlacePageState(place, loading = emptySet())
        compose.waitForIdle()
        compose.onNodeWithText("Kunsthaus").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
    }

    @Test
    fun aPlaceWhoseEveryPartLoadsSaysLoadingOnce() {
        val place = PlaceRef("osm:node/1", "Kunsthaus", GeoPoint(47.3702, 8.5486), null, PlaceSource.Pinakes)
        // A new page: the card, the Tags, the Posts and the Collections all load, each with grey bars.
        compose.setContent { PubkyMapsTheme { PlaceholderMap(placePage = placeSlot(PlacePageState(place), stop = SheetStop.Full)) } }
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription(LOADING).assertCountEquals(1)
    }

    @Test
    fun theLinksSheetBecomesThePlacesSheetAtHalf() {
        val place = PlaceRef("osm:node/1", "Kunsthaus", GeoPoint(47.3702, 8.5486), null, PlaceSource.Pinakes)
        var page by mutableStateOf<PlacePageState?>(null)
        compose.setContent {
            PubkyMapsTheme {
                PlaceholderMap(placePage = placeSlot(page, stop = if (page == null) SheetStop.Lowest else SheetStop.Half))
            }
        }
        compose.waitForIdle()
        page = PlacePageState(place)
        compose.waitForIdle()
        assertAtHalf()
    }

    @Test
    fun aPlaceThatComesWhileTheLinksSheetStillOpensGoesToHalf() {
        val place = PlaceRef("osm:node/1", "Kunsthaus", GeoPoint(47.3702, 8.5486), null, PlaceSource.Pinakes)
        var round by mutableStateOf(0)
        var page by mutableStateOf<PlacePageState?>(null)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PubkyMapsTheme {
                // A new sheet each round: the link is read again.
                key(round) { PlaceholderMap(placePage = placeSlot(page, stop = if (page == null) SheetStop.Lowest else SheetStop.Half)) }
            }
        }
        for (frames in listOf(0, 1, 2, 3, 5, 8, 12, 20)) {
            compose.runOnUiThread {
                page = null
                round++
                androidx.compose.runtime.snapshots.Snapshot
                    .sendApplyNotifications()
            }
            repeat(frames + 1) { compose.mainClock.advanceTimeByFrame() }
            compose.runOnUiThread {
                page = PlacePageState(place)
                androidx.compose.runtime.snapshots.Snapshot
                    .sendApplyNotifications()
            }
            compose.mainClock.advanceTimeBy(3_000)
            assertAtHalf("the place came $frames frames after the link")
        }
    }

    private fun assertAtHalf(case: String = "") {
        val handle = compose.onNodeWithContentDescription(SHEET_HANDLE).getUnclippedBoundsInRoot()
        // Half of the room under the search bar (915 dp, the bar's 88 dp over it): the sheet's top at about 501 dp.
        assertTrue("$case: the handle is at ${handle.top}", handle.top.value in 450f..550f)
    }
}
