package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.RemoteImageContent
import to.pubky.maps.search.OVERNIGHT_CARD_TITLE
import to.pubky.maps.search.OVERNIGHT_QUERY
import to.pubky.maps.search.OvernightBottomCardPager
import to.pubky.maps.search.OvernightSpotExtras
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchReach
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * The Overnight card's name keeps every word whole: a word wider than the room beside the photo
 * ("Wohnmobilstellplatz" at 200 % font) puts the name above the photo on the card's whole width;
 * so does a name that would take more than the card's lines beside it. A name that fits stays
 * beside it. Native graphics, so text is measured with real fonts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class OvernightCardLargeFontTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var width by mutableIntStateOf(412)

    private val osm = OsmId(OsmType.Node, 501L)

    /** [StandInImage] with a tag, so the test finds where the photo is. */
    private val taggedImage: RemoteImageContent = { url, description, modifier, public, scale, onError ->
        StandInImage(url, description, modifier.testTag(PHOTO), public, scale, onError)
    }

    private fun spot(name: String) =
        SearchResult(
            place =
                PlaceRef(
                    uri = osm.url,
                    name = name,
                    point = GeoPoint(48.401, 9.987),
                    osm = osm,
                    source = PlaceSource.Map,
                    category = "Caravan site",
                    facts = mapOf("tourism" to "caravan_site"),
                ),
            kind = PlaceKind.CaravanSite,
        )

    private fun show(
        name: String,
        fontScale: Float = 2f,
        photo: Boolean = true,
    ) {
        val state =
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                overnightView = true,
                results = listOf(spot(name)),
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
            )
        val extras = if (photo) mapOf(osm.url to OvernightSpotExtras(photoUrl = "https://example.org/spot.jpg")) else emptyMap()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale),
                LocalRemoteImage provides taggedImage,
            ) {
                PubkyMapsTheme {
                    Box(Modifier.width(width.dp)) {
                        OvernightBottomCardPager(
                            state = state,
                            userLocation = null,
                            now = null,
                            reach = SearchReach.Online,
                            extrasByUri = extras,
                            onFocusSpot = {},
                            onOpenSpot = {},
                            onDirections = {},
                            onClearFilters = {},
                            onSearchThisArea = null,
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    /** The name breaks only at spaces and is never cut with an ellipsis. */
    private fun assertWhole(
        name: String,
        w: Int,
    ) {
        val node = compose.onNodeWithText(name, useUnmergedTree = true).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        node.config
            .getOrNull(SemanticsActions.GetTextLayoutResult)
            ?.action
            ?.invoke(results)
        val layout = results.single()
        for (line in 0 until layout.lineCount) {
            assertFalse("\"$name\" is cut on line $line at $w dp", layout.isLineEllipsized(line))
            if (line == layout.lineCount - 1) continue
            val end = layout.getLineEnd(line)
            val atSpace = name[end - 1].isWhitespace() || (end < name.length && name[end].isWhitespace())
            assertTrue("\"$name\" broke mid-word after \"${name.substring(0, end)}\" at $w dp", atSpace)
        }
    }

    private fun titleBounds() = compose.onNodeWithTag(OVERNIGHT_CARD_TITLE, useUnmergedTree = true).getUnclippedBoundsInRoot()

    private fun photoBounds() = compose.onNodeWithTag(PHOTO, useUnmergedTree = true).getUnclippedBoundsInRoot()

    @Test
    fun aLongWordAtLargeFontPutsTheNameAboveThePhotoWhole() {
        val name = "Wohnmobilstellplatz Donaubad"
        show(name)
        // From a 348 dp phone to a 412 dp one: at 200 % font the word does not fit beside the photo
        // anywhere in between, and fits the card's whole width. (Narrower, it is wider than the card.)
        for (w in 348..412 step 4) {
            compose.runOnUiThread { width = w }
            compose.waitForIdle()
            assertWhole(name, w)
            val title = titleBounds()
            val photo = photoBounds()
            assertTrue("the name ($title) is above the photo ($photo) at $w dp", title.bottom <= photo.top)
        }
    }

    @Test
    fun aManyWordNameThatWouldBeCutBesideThePhotoGoesAboveItWhole() {
        // Every word fits beside the photo, but the whole name takes more than three lines there.
        val name = "Aire de camping-car du Lac de Madine Nonsard Heudicourt"
        show(name)
        for (w in 360..412 step 4) {
            compose.runOnUiThread { width = w }
            compose.waitForIdle()
            assertWhole(name, w)
            val title = titleBounds()
            val photo = photoBounds()
            assertTrue("the name ($title) is above the photo ($photo) at $w dp", title.bottom <= photo.top)
        }
    }

    @Test
    fun aLongJapaneseNameWithShortPartsGoesAboveThePhotoUncut() {
        // Each part fits beside the photo, the whole name does not in three lines there. Japanese
        // may break between any two characters, so only the cut and the place are checked.
        val name = "RVパーク 道の駅 富士川楽座 第二駐車場 車中泊エリア 東側"
        show(name)
        val node = compose.onNodeWithText(name, useUnmergedTree = true).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        node.config
            .getOrNull(SemanticsActions.GetTextLayoutResult)
            ?.action
            ?.invoke(results)
        val layout = results.single()
        for (line in 0 until layout.lineCount) assertFalse("\"$name\" is cut on line $line", layout.isLineEllipsized(line))
        val title = titleBounds()
        val photo = photoBounds()
        assertTrue("the name ($title) is above the photo ($photo)", title.bottom <= photo.top)
    }

    @Test
    fun withoutAPhotoTheKindsSmallerIconLeavesRoomAndNarrowerTheNameGoesAbove() {
        val name = "Wohnmobilstellplatz Donaubad"
        show(name, photo = false)
        assertWhole(name, width)
        // The card's padding plus its own: a name beside the 48 dp icon starts past 80 dp.
        assertTrue("on a 412 dp phone the name (${titleBounds()}) is beside the icon", titleBounds().left > 80.dp)

        compose.runOnUiThread { width = 360 }
        compose.waitForIdle()
        assertWhole(name, width)
        assertTrue("at 360 dp the name (${titleBounds()}) starts at the card's start edge", titleBounds().left < 40.dp)
    }

    @Test
    fun shortWordsAtLargeFontStayBesideThePhoto() {
        val name = "Parkplatz Donauhalle"
        show(name)
        assertWhole(name, width)
        val title = titleBounds()
        val photo = photoBounds()
        assertTrue("the name ($title) is beside the photo ($photo)", title.left >= photo.right && title.top < photo.bottom)
    }

    @Test
    fun aLongWordAtNormalFontStaysBesideThePhoto() {
        val name = "Wohnmobilstellplatz Donaubad"
        show(name, fontScale = 1f)
        assertWhole(name, width)
        val title = titleBounds()
        val photo = photoBounds()
        assertTrue("the name ($title) is beside the photo ($photo)", title.left >= photo.right && title.top < photo.bottom)
    }

    private companion object {
        const val PHOTO = "overnight-card-photo"
    }
}
