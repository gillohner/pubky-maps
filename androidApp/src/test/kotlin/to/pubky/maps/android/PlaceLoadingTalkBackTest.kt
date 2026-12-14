package to.pubky.maps.android

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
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
    fun aPlaceWhoseEveryPartLoadsSaysLoadingOnce() {
        val place = PlaceRef("osm:node/1", "Kunsthaus", GeoPoint(47.3702, 8.5486), null, PlaceSource.Pinakes)
        // A new page: the card, the Tags, the Posts and the Collections all load, each with grey bars.
        compose.setContent { PubkyMapsTheme { PlaceholderMap(placePage = placeSlot(PlacePageState(place), stop = SheetStop.Full)) } }
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription(LOADING).assertCountEquals(1)
    }
}
