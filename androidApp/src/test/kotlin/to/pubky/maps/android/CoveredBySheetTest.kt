package to.pubky.maps.android

import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapRegionsUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.NOTICE_CHIP_TAG
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.offline.regions.RegionNotice
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlacePart
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop

/**
 * A phone's sheet raised over the map's notices under the search bar and the "Search this area" pill
 * covers them: TalkBack does not read them there (as it reads nothing else the sheet covers), and
 * reads them again once the sheet comes down. A short place page's top stop ends under them, so
 * TalkBack reads them there.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class CoveredBySheetTest {
    @get:Rule
    val compose = createComposeRule()

    private var hostView: View? = null

    private val cafe =
        SearchResult(
            PlaceRef(
                uri = "https://www.openstreetmap.org/node/1",
                name = "Café Yucca",
                point = GeoPoint(47.374934, 8.5451911),
                osm = OsmId(OsmType.Node, 1),
                source = PlaceSource.Photon,
                category = "Café",
            ),
        )

    private val results =
        SearchState(
            mode = SearchMode.Results,
            query = "cafe",
            resultsQuery = "cafe",
            results = listOf(cafe),
            photon = SourceState.Answered,
            pinakes = SourceState.Answered,
            mapMovedSinceAsked = true,
        )

    /** The one chip: the map that cannot load is said before the missing part, which waits. */
    private val notices = listOf("The map could not load")

    /** Search as the screen shows it: the results at first, an empty search once a test closes it. */
    private val search = mutableStateOf(results)

    private fun show(
        page: MutableState<PlacePageSlot?> = mutableStateOf(null),
        regions: MapRegionsUi? = null,
    ) = compose.setContent {
        hostView = LocalView.current
        PubkyMapsTheme {
            MapScreen(
                attribution = emptyList(),
                mapUnavailable = true,
                onRetryMap = {},
                onMyLocation = {},
                onOpenSettings = {},
                missing = setOf(ServicePart.Pinakes),
                placePage = page.value,
                search = MapSearch(search.value, emptyList(), userLocation = null, actions = SearchActions()),
                regions = regions,
            ) { Box(Modifier.fillMaxSize()) }
        }
    }

    /** Whether TalkBack would read the node with [text] (false also when it is not in TalkBack's tree at all). */
    private fun readByTalkBack(text: String): Boolean {
        val provider = checkNotNull(hostView?.accessibilityNodeProvider)
        val node = compose.onNodeWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNode()
        return provider.createAccessibilityNodeInfo(node.id)?.isVisibleToUser == true
    }

    private fun stepResults(from: String) {
        compose.sheetHandle(from).performClick()
        compose.waitForIdle()
    }

    @Test
    fun theResultsSheetAtItsTopHidesTheNoticesAndThePillFromTalkBack() {
        show()
        val read = notices + "Search this area"
        assertEquals("at half", read.map { true }, read.map(::readByTalkBack))
        stepResults(from = HALF_OPEN)
        compose.sheetHandle(OPEN).assertExists()
        assertEquals("at the top", read.map { false }, read.map(::readByTalkBack))
        stepResults(from = OPEN)
        assertEquals("back at half", read.map { true }, read.map(::readByTalkBack))
    }

    /**
     * Search closed with the sheet at its top: the sheet fades out with its rows for a moment, and the
     * notices it covered are in TalkBack's reach again, as the top a leaving sheet has is no longer the screen's.
     */
    @Test
    fun closingSearchWithTheSheetAtItsTopGivesTheNoticesBackToTalkBack() {
        show()
        stepResults(from = HALF_OPEN)
        compose.sheetHandle(OPEN).assertExists()
        assertEquals("at the top", notices.map { false }, notices.map(::readByTalkBack))
        // Back: search closes, its state is an empty one.
        search.value = SearchState(textSetBySearch = 1)
        compose.waitForIdle()
        assertEquals("after search closed", notices.map { true }, notices.map(::readByTalkBack))
    }

    /** The same from the search page: the sheet at its top, the bar tapped, search closed from the page. */
    @Test
    fun closingSearchFromThePageAfterTheSheetWasAtItsTopGivesTheNoticesBack() {
        show()
        stepResults(from = HALF_OPEN)
        compose.sheetHandle(OPEN).assertExists()
        search.value = results.copy(mode = SearchMode.Editing)
        compose.waitForIdle()
        search.value = SearchState(textSetBySearch = 1)
        compose.waitForIdle()
        assertEquals("after search closed", notices.map { true }, notices.map(::readByTalkBack))
    }

    @Test
    fun theResultsSheetAtItsTopHidesTheDownloadChipFromTalkBack() {
        val chip = "Download Zürich"
        show(regions = MapRegionsUi(offlineMode = true, notice = RegionNotice.Download("zurich", "Zürich", 180_000_000)))
        assertEquals("at half", true, readByTalkBack(chip))
        stepResults(from = HALF_OPEN)
        assertEquals("at the top", false, readByTalkBack(chip))
        stepResults(from = OPEN)
        assertEquals("back at half", true, readByTalkBack(chip))
    }

    @Test
    fun thePlaceSheetAtItsTopHidesTheNoticesFromTalkBack() {
        // While its card loads, the page takes the whole room: at the top stop it reaches the search bar.
        val page = mutableStateOf<PlacePageSlot?>(slot(PlacePageState(place = cafe.place), SheetStop.Half))
        show(page)
        assertEquals("below the top", notices.map { true }, notices.map(::readByTalkBack))
        page.value = slot(PlacePageState(place = cafe.place), SheetStop.Full)
        compose.waitForIdle()
        assertEquals("at the top", notices.map { false }, notices.map(::readByTalkBack))
        page.value = slot(PlacePageState(place = cafe.place), SheetStop.Lowest)
        compose.waitForIdle()
        assertEquals("lowered again", notices.map { true }, notices.map(::readByTalkBack))
    }

    /** A page with little to show (its card failed, as it does when services fail) ends low on the screen. */
    @Test
    fun aShortPlacePageAtItsTopLeavesTheNoticesToTalkBack() {
        val short = PlacePageState(place = cafe.place, loading = emptySet(), failed = setOf(PlacePart.Card))
        show(mutableStateOf(slot(short, SheetStop.Full)))
        assertEquals("at the top of a short page", notices.map { true }, notices.map(::readByTalkBack))
        val sheetTop = compose.onNodeWithText("Café Yucca", useUnmergedTree = true).getUnclippedBoundsInRoot().top
        val noticesBottom =
            compose
                .onAllNodesWithTag(NOTICE_CHIP_TAG, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .maxOf { it.boundsInRoot.bottom }
                .let { with(compose.density) { it.toDp() } }
        assertTrue("the sheet's header at $sheetTop, the notices end at $noticesBottom", sheetTop > noticesBottom)
    }

    /** The place sheet that takes over from the results sheet at its top says where it ends itself. */
    @Test
    fun aShortPlacePageOpenedFromResultsAtTheirTopLeavesTheNoticesToTalkBack() {
        val page = mutableStateOf<PlacePageSlot?>(null)
        show(page)
        stepResults(from = HALF_OPEN)
        assertEquals("results at the top", notices.map { false }, notices.map(::readByTalkBack))
        page.value = slot(PlacePageState(place = cafe.place, loading = emptySet(), failed = setOf(PlacePart.Card)), SheetStop.Full)
        compose.waitForIdle()
        assertEquals("a short page at the top", notices.map { true }, notices.map(::readByTalkBack))
    }

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = null,
        )

    private val actions =
        PlacePageActions(onClose = {}, onShare = {}, openIn = emptyList(), onOpenIn = {}, onOpenLink = {}, onLoadMorePosts = {})

    private fun slot(
        page: PlacePageState,
        stop: SheetStop,
    ) = PlacePageSlot(
        full = stop == SheetStop.Full,
        sheet = { frame -> PlaceSheet(page, context, actions, stop, {}, frame) },
        panel = { modifier -> PlacePanel(page, context, actions, modifier) },
    )
}
