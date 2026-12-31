package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePart
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetFrame
import to.pubky.maps.ui.SheetStop

/**
 * At half a place page that is still loading its card takes half the room, as the page it becomes
 * does, so the sheet does not jump up when the card arrives (and the map left in view, where a picked
 * place is centred, stays the same). Once the card is in, or has failed, a short page is as tall as
 * its content.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class PlaceSheetLoadingTest {
    @get:Rule
    val compose = createComposeRule()

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = null,
        )

    private val place = PlaceRef("https://www.openstreetmap.org/node/1", "Conditorei Schober", GeoPoint(47.37, 8.54), null, PlaceSource.Map)

    /** Just opened: every part still loading. */
    private val loading = PlacePageState(place = place)

    /** Loaded with more than half a screen of posts. */
    private val long =
        PlacePageState(
            place = place,
            posts =
                (1..30).map {
                    PlacePost(
                        "pubky://a/pub/social/v1/posts/$it",
                        "a",
                        "note",
                        "Post number $it about the hot chocolate.",
                        1_795_000_000_000,
                        emptyList(),
                    )
                },
            loading = emptySet(),
        )

    /** A card with nothing to show under the header. */
    private val card =
        PlaceCardInfo(
            id = "1",
            uri = place.uri,
            name = "Conditorei Schober",
            type = null,
            category = null,
            address = null,
            lat = 47.37,
            lon = 8.54,
            description = null,
            image = null,
            credits = emptyList(),
            attribution = null,
            alsoOn = emptyList(),
            refs = listOf(place.uri),
            collections = 0,
            facts = emptyMap(),
        )

    /** Loaded with nothing to show under the header. */
    private val short = PlacePageState(place = place, loading = emptySet())

    private val actions =
        PlacePageActions(onClose = {}, onShare = null, openIn = emptyList(), onOpenIn = {}, onOpenLink = {}, onLoadMorePosts = {})

    private var shown by mutableStateOf(loading)

    private fun showAtHalf(page: PlacePageState) = showAt(page, SheetStop.Half)

    private fun showAt(
        page: PlacePageState,
        stop: SheetStop,
    ) {
        shown = page
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    PlaceSheet(
                        shown,
                        context,
                        actions,
                        stop,
                        {},
                        frame = SheetFrame(topSpace = 0.dp, bottomInset = 0.dp),
                        modifier = Modifier.align(Alignment.BottomCenter).height(MaxHeight),
                        sheetModifier = Modifier.testTag("sheet"),
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun sheetHeight(): Dp {
        val bounds = compose.onNodeWithTag("sheet").getUnclippedBoundsInRoot()
        return bounds.bottom - bounds.top
    }

    private fun assertNear(
        expected: Dp,
        actual: Dp,
    ) = assertEquals(expected.value, actual.value, 1f)

    @Test
    fun aLoadingPageTakesHalfTheRoomAtHalf() {
        showAtHalf(loading)
        assertNear(MaxHeight / 2, sheetHeight())
    }

    @Test
    fun theSheetKeepsItsHeightWhenTheLoadedPageArrives() {
        showAtHalf(loading)
        val before = sheetHeight()
        shown = long
        compose.waitForIdle()
        assertNear(before, sheetHeight())
    }

    @Test
    fun aShortPageShrinksToItsContentOnceItsCardIsIn() {
        showAtHalf(loading)
        shown = short
        compose.waitForIdle()
        val after = sheetHeight()
        assertTrue("the short page's sheet is $after tall", after < MaxHeight / 2 - 50.dp)
    }

    @Test
    fun aPageWhoseCardFailedIsAsTallAsItsContent() {
        // Every other part has answered with nothing: no grey bars hold room for them.
        showAtHalf(loading.copy(loading = emptySet(), failed = setOf(PlacePart.Card)))
        assertTrue("the sheet is ${sheetHeight()} tall", sheetHeight() < MaxHeight / 2 - 50.dp)
    }

    @Test
    fun aShortPageWithItsCardAlreadyInIsAsTallAsItsContentWhileTheRestLoads() {
        // A cached page: its card is shown while the network is asked again.
        showAtHalf(short.copy(card = card, loading = setOf(PlacePart.Card, PlacePart.Social)))
        // The grey bars of the Tags still loading are part of its content.
        assertTrue("the sheet is ${sheetHeight()} tall", sheetHeight() < MaxHeight / 2)
    }

    @Test
    fun theLowestStopKeepsItsHeightWhenTheCardBringsAnAddress() {
        // A place tapped on the map has no address until its card brings one; meanwhile the line under
        // the category holds its coordinates, so the header has the line the address then takes.
        showAt(loading, SheetStop.Lowest)
        val before = sheetHeight()
        shown = short.copy(card = card.copy(address = "Napfgasse 4, 8001 Zürich"))
        compose.waitForIdle()
        // Under the header at the lowest stop, out of TalkBack's reach there (it fades in above it).
        compose.onNodeWithText("Napfgasse 4, 8001 Zürich", useUnmergedTree = true).assertExists()
        assertNear(before, sheetHeight())
    }

    @Test
    fun theLowestStopKeepsItsHeightWhenTheCardBringsOpeningHours() {
        // A place tapped on the map is an OSM element: its card may bring opening hours, and their line
        // ("Open · Closes 18:00") is held while it loads, so the actions do not move up when they come.
        val node = OsmId(OsmType.Node, 1)
        val tapped = loading.copy(place = place.copy(osm = node))
        showAt(tapped, SheetStop.Lowest)
        val before = sheetHeight()
        val hours = mapOf("opening_hours" to "Mo-Su 08:00-18:00")
        shown = short.copy(place = tapped.place, card = card.copy(address = "Napfgasse 4, 8001 Zürich", facts = hours))
        compose.waitForIdle()
        // Under the header at the lowest stop, out of TalkBack's reach there (it fades in above it).
        compose.onNodeWithText("Napfgasse 4, 8001 Zürich", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Open\u00A0· Closes 18:00").assertExists()
        assertNear(before, sheetHeight())
    }

    private companion object {
        val MaxHeight = 800.dp
    }
}
