package to.pubky.maps.android

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchScope
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SHEET_HANDLE
import kotlin.math.abs

/**
 * At its lowest height the phone results sheet shows its handle and its whole first result, and none
 * of the second, as Google Maps' collapsed results show one whole result: at the normal font size and
 * at twice it, and still when the first result changes while the sheet is down. Native graphics, so
 * text is measured with real fonts. A list that holds only a line on why nothing is listed opens
 * there too, and results raise it to half, until the user moves it. Also its pictures (phone: light and dark, and light at the large font).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-notnight")
class ResultsSheetPeekTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    /** The user stands near Zürich's main station, so each row has a distance. */
    private val here = GeoPoint(47.3779, 8.5403)

    private fun result(
        name: String,
        category: String,
        address: String,
        rank: Int,
        onPubky: Boolean = false,
    ) = SearchResult(
        PlaceRef(
            uri = "https://www.openstreetmap.org/node/${name.hashCode()}",
            name = name,
            point = GeoPoint(47.3702 + rank / 1000.0, 8.5479),
            osm = null,
            source = if (onPubky) PlaceSource.Pinakes else PlaceSource.Photon,
            category = category,
            address = address,
        ),
        photonRank = rank,
        pinakesRank = if (onPubky) 0 else null,
        collections = if (onPubky) 2 else 0,
        kind = PlaceKind.Culture,
    )

    private val kunsthaus = result("Kunsthaus", "Museum", "Heimplatz 1, 8001 Zürich", rank = 0, onPubky = true)
    private val shop = result("Kunsthaus Zürich Shop", "Bookshop", "Heimplatz 1, 8001 Zürich", rank = 1)
    private val aarau = result("Kunsthaus Aarau", "Museum", "Aargauerplatz, 5000 Aarau", rank = 2)

    private fun state(
        results: List<SearchResult>,
        photon: SourceState = SourceState.Answered,
        pinakes: SourceState = SourceState.Answered,
        query: String = "kunsthaus",
    ) = SearchState(
        mode = SearchMode.Results,
        query = query,
        resultsQuery = query,
        results = results,
        photon = photon,
        pinakes = pinakes,
    )

    private fun show(
        fontScale: Float,
        search: MutableState<SearchState> = mutableStateOf(state(listOf(kunsthaus, shop, aarau))),
        navigationBar: Dp = 0.dp,
    ) {
        // Drawn behind the system bars, as the app is: the sheet itself keeps clear of them.
        WindowCompat.setDecorFitsSystemWindows(compose.activity.window, false)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                PubkyMapsTheme {
                    MapScreen(
                        attribution =
                            ServerDefaults.lists
                                .mapStyles(darkTheme = false)
                                .first()
                                .attribution,
                        mapUnavailable = false,
                        onRetryMap = {},
                        onMyLocation = {},
                        onOpenSettings = {},
                        search = MapSearch(search.value, recents = emptyList(), userLocation = here, actions = SearchActions()),
                    ) {
                        val dark = isSystemInDarkTheme()
                        Box(
                            Modifier.fillMaxSize().background(placeholderMapColor(dark)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("Map", color = if (dark) Color(0xFF8A8D93) else Color(0xFF9A968E))
                        }
                    }
                }
            }
        }
        if (navigationBar > 0.dp) {
            val px = (navigationBar.value * compose.activity.resources.displayMetrics.density).toInt()
            val bars = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, px)).build()
            ViewCompat.dispatchApplyWindowInsets(compose.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0), bars)
        }
        compose.waitForIdle()
    }

    /** A fast drag down on the handle: from half the sheet goes on to its lowest height. */
    private fun lower() {
        compose.sheetHandle(HALF_OPEN).performTouchInput {
            swipe(center, center + Offset(0f, 400.dp.toPx()), durationMillis = 300)
        }
        compose.waitForIdle()
        compose.sheetHandle(COLLAPSED).assertExists()
    }

    private fun handleTop(): Dp = compose.onNodeWithContentDescription(SHEET_HANDLE).getUnclippedBoundsInRoot().top

    /** The result's row, by the result's name. */
    private fun row(detail: String): SemanticsMatcher = hasText(detail) and hasClickAction()

    /** The row of the result named [detail] is laid out whole between the handle and the [navigationBar] at the bottom. */
    private fun assertWhole(
        detail: String,
        navigationBar: Dp = 0.dp,
    ) {
        val bottom = compose.onRoot().getUnclippedBoundsInRoot().bottom - navigationBar
        val handle = compose.sheetHandle(COLLAPSED).getUnclippedBoundsInRoot()
        val row = compose.onNode(row(detail)).getUnclippedBoundsInRoot()
        assertTrue("the row starts at ${row.top}, above the handle's end at ${handle.bottom}", row.top >= handle.bottom)
        assertTrue("the row ends at ${row.bottom}, the screen at $bottom", row.bottom <= bottom)
    }

    /** No part of the row of the result named [detail] is on the screen (a pixel of rounding aside). */
    private fun assertHidden(detail: String) {
        val shown = compose.onAllNodes(row(detail)).fetchSemanticsNodes().map { it.boundsInRoot.height }
        assertTrue("$shown px of the row show", shown.all { it <= 1f })
    }

    @Test
    fun atTheNormalFontSizeTheLowestHeightShowsTheWholeFirstResult() {
        show(fontScale = 1f)
        lower()
        assertWhole("Kunsthaus")
        assertHidden("Kunsthaus Zürich Shop")
    }

    @Test
    fun atTwiceTheFontSizeTheLowestHeightShowsTheWholeFirstResult() {
        show(fontScale = 2f)
        lower()
        assertWhole("Kunsthaus")
        assertHidden("Kunsthaus Zürich Shop")
    }

    @Test
    fun theLowestHeightShowsTheWholeFirstResultAboveTheNavigationBar() {
        show(fontScale = 2f, navigationBar = 48.dp)
        lower()
        assertWhole("Kunsthaus", navigationBar = 48.dp)
        // Not even behind the bar.
        assertHidden("Kunsthaus Zürich Shop")
    }

    @Test
    fun aNewFirstResultKeepsTheSheetDownAndShowsWhole() {
        val search = mutableStateOf(state(listOf(aarau)))
        show(fontScale = 2f, search)
        lower()
        val before = handleTop()
        // Other results while the sheet is down: a first row of another height (its name takes two lines).
        val longNamed = result("Kunsthaus Zürich Shop und Buchhandlung", "Bookshop", "Heimplatz 1, 8001 Zürich", rank = 1)
        search.value = state(listOf(longNamed, kunsthaus))
        compose.waitForIdle()
        compose.sheetHandle(COLLAPSED).assertExists()
        assertTrue("the sheet stayed at ${handleTop()}", handleTop() != before)
        assertWhole("Kunsthaus Zürich Shop und Buchhandlung")
        assertHidden("Kunsthaus")
    }

    @Test
    fun resultsUnderANewLineAboveThemGrowTheLowSheetToTheWholeFirstResult() {
        // Lowered while the search runs: only the progress line is there to measure.
        val search = mutableStateOf(state(emptyList(), photon = SourceState.Loading, pinakes = SourceState.Loading))
        show(fontScale = 2f, search)
        lower()
        // The results come with a line on a missing source above them.
        search.value = state(listOf(kunsthaus, shop), pinakes = SourceState.Unreachable)
        compose.waitForIdle()
        assertWhole("Kunsthaus")
        assertHidden("Kunsthaus Zürich Shop")
    }

    @Test
    @Config(qualifiers = "w412dp-h340dp")
    fun onAShortScreenTheLowestHeightIsNoHigherThanHalf() {
        // A phone in split screen: at twice the font size the first result alone is taller than half the
        // window, so the lowest height is half, and a short slow drag up from half comes back to half.
        show(fontScale = 2f)
        val middle = compose.onRoot().getUnclippedBoundsInRoot().bottom / 2
        // With half as its lowest stop, the handle says "Collapsed" there.
        compose.sheetHandle(COLLAPSED).performTouchInput {
            swipe(center, center - Offset(0f, 60.dp.toPx()), durationMillis = 2000)
        }
        compose.waitForIdle()
        assertTrue("the sheet starts at ${handleTop()}, above the middle $middle", handleTop() >= middle - 1.dp)
    }

    /** Twelve results, each with an address of its own, so the list scrolls at half height. */
    private val many =
        (1..12).map { n -> result("Museum $n", "Museum", "Teststrasse $n, 8001 Zürich", rank = n) }

    @Test
    fun aSheetLoweredWhileItsListIsScrolledShowsTheWholeFirstResult() {
        show(fontScale = 1f, mutableStateOf(state(many)))
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(6)
        compose.waitForIdle()
        lower()
        assertWhole("Museum 1")
        assertHidden("Museum 2")
        assertHidden("Museum 7")
    }

    @Test
    fun aNewResultAboveTheShownOneAtTheLowestHeightIsTheOneShown() {
        val search = mutableStateOf(state(listOf(aarau)))
        show(fontScale = 1f, search)
        lower()
        // The old first result is still there, now second: the sheet shows the new first one.
        search.value = state(listOf(kunsthaus, aarau))
        compose.waitForIdle()
        assertWhole("Kunsthaus")
        assertHidden("Kunsthaus Aarau")
    }

    @Test
    fun aSheetLoweredByItsListShowsANewResultAboveTheShownOne() {
        val search = mutableStateOf(state(listOf(aarau)))
        show(fontScale = 1f, search)
        // A slow drag down on the list (at its top) lowers the sheet as far as it goes, without a flick.
        compose.onNode(hasScrollToIndexAction()).performTouchInput {
            swipe(topCenter + Offset(0f, 8.dp.toPx()), topCenter + Offset(0f, 900.dp.toPx()), durationMillis = 3000)
        }
        compose.waitForIdle()
        compose.sheetHandle(COLLAPSED).assertExists()
        search.value = state(listOf(kunsthaus, aarau))
        compose.waitForIdle()
        assertWhole("Kunsthaus")
        assertHidden("Kunsthaus Aarau")
    }

    @Test
    fun aScrollAtTheLowestHeightStays() {
        // TalkBack moves on to a later result by scrolling the list; at the lowest height that row stays shown.
        show(fontScale = 1f, mutableStateOf(state(many)))
        lower()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(3)
        compose.waitForIdle()
        assertWhole("Museum 4")
        assertHidden("Museum 1")
    }

    @Test
    @Config(qualifiers = "w412dp-h340dp")
    fun onAShortScreenTheSheetHasNoLowestHeightOfItsOwn() {
        // In split screen at twice the font size the first result alone takes more than half the window:
        // a lowest height would look the same as half, so there is none, and a tap on the handle (or
        // TalkBack's resize action) at once goes to full and back.
        show(fontScale = 2f)
        // Half is the lowest of its two stops, so the handle says "Collapsed" there.
        compose.sheetHandle(COLLAPSED).performTouchInput {
            swipe(center, center + Offset(0f, 200.dp.toPx()), durationMillis = 200)
        }
        compose.waitForIdle()
        compose.sheetHandle(COLLAPSED).performClick()
        compose.waitForIdle()
        compose.sheetHandle(OPEN).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.sheetHandle(COLLAPSED).assertExists()
    }

    /** The answer "nothing found": all the list holds is the line saying so. */
    private val nothingFound = state(emptyList())

    private val noResultsLine = "No results for “kunsthaus”"

    @Test
    fun aSearchWithNothingToListOpensLowWithItsWholeLine() {
        show(fontScale = 1f, mutableStateOf(nothingFound))
        compose.sheetHandle(COLLAPSED).assertExists()
        val bottom = compose.onRoot().getUnclippedBoundsInRoot().bottom
        val handle = compose.sheetHandle(COLLAPSED).getUnclippedBoundsInRoot()
        val line = compose.onNode(hasText(noResultsLine)).getUnclippedBoundsInRoot()
        assertTrue("the line starts at ${line.top}, above the handle's end at ${handle.bottom}", line.top >= handle.bottom)
        assertTrue("the line ends at ${line.bottom}, the screen at $bottom", line.bottom <= bottom)
        // No more than the line: the map above it stays in view.
        assertTrue("the sheet starts at ${handle.top}, ${bottom - handle.top} above the bottom", bottom - handle.top < 120.dp)
    }

    /**
     * With the chips over it: the sheet rises from the bottom edge, so at first only the chips are laid
     * out; the lowest stop still reaches the line under them, past the list's end padding.
     */
    @Test
    fun aSearchWithNothingInTheAreaOpensLowWithItsChipsAndItsWholeLine() {
        val nothingHere = state(emptyList(), query = "cafe odeon").copy(scope = SearchScope.ThisArea, resultsViewKnown = true)
        show(fontScale = 1f, mutableStateOf(nothingHere))
        compose.sheetHandle(COLLAPSED).assertExists()
        compose.onNodeWithText("This area").assertIsDisplayed()
        val bottom = compose.onRoot().getUnclippedBoundsInRoot().bottom
        val line = compose.onNode(hasText("Nothing in this area matches “cafe odeon”")).getUnclippedBoundsInRoot()
        assertTrue("the line ends at ${line.bottom}, the screen at $bottom", line.bottom <= bottom)
    }

    /** The same with a result under the chips: the lowest stop shows the chips and the whole first result. */
    @Test
    fun underTheChipsTheLowestHeightShowsTheWholeFirstResult() {
        val inArea = kunsthaus.copy(inView = true)
        val elsewhere = aarau.copy(inView = false)
        val mixed = state(listOf(inArea, elsewhere)).copy(resultsViewKnown = true)
        show(fontScale = 1f, mutableStateOf(mixed))
        compose.onNodeWithText("This area").assertIsDisplayed()
        lower()
        compose.onNodeWithText("This area").assertIsDisplayed()
        assertWhole("Kunsthaus")
        assertHidden("Kunsthaus Aarau")
    }

    @Test
    fun aSheetOpenedWhileTheSearchRunsComesDownWhenNothingIsFound() {
        val search = mutableStateOf(state(emptyList(), photon = SourceState.Loading, pinakes = SourceState.Loading))
        show(fontScale = 1f, search)
        compose.sheetHandle(HALF_OPEN).assertExists()
        search.value = nothingFound
        compose.waitForIdle()
        compose.sheetHandle(COLLAPSED).assertExists()
    }

    @Test
    fun aSlideDownCutShortByASearchRunningAgainStillEndsLow() {
        val search = mutableStateOf(state(listOf(kunsthaus, shop)))
        show(fontScale = 1f, search)
        compose.sheetHandle(HALF_OPEN).assertExists()
        val half = handleTop()
        compose.mainClock.autoAdvance = false
        search.value = nothingFound
        // A few frames into the slide down, the search runs again (Everywhere tapped, say): the list
        // asks for no height while it runs.
        var frames = 0
        while (handleTop() == half && frames < 30) {
            compose.mainClock.advanceTimeByFrame()
            frames++
        }
        repeat(4) { compose.mainClock.advanceTimeByFrame() }
        val sliding = handleTop()
        assertTrue("the sheet is on its way down: at $sliding, half at $half", sliding > half + 8.dp)
        search.value = state(emptyList(), photon = SourceState.Loading, pinakes = SourceState.Loading)
        compose.mainClock.advanceTimeBy(2_000)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertLowWithItsLine()
        // And nothing found again leaves it there.
        search.value = nothingFound
        compose.waitForIdle()
        assertLowWithItsLine()
    }

    @Test
    @Config(qualifiers = "w412dp-h200dp")
    fun aSheetAtHalfForWantOfALowestHeightStaysWhileTheSearchRunsAgain() {
        // In a small split-screen window at twice the font size the line on why nothing is listed leaves no lowest
        // height, so the sheet is at half; the shorter row of a search running again (Everywhere
        // tapped, say) makes room for one, but the answer is not in yet: the sheet stays.
        val search = mutableStateOf(nothingFound)
        show(fontScale = 2f, search)
        compose.sheetHandle(COLLAPSED).assertExists()
        val half = handleTop()
        search.value = state(emptyList(), photon = SourceState.Loading, pinakes = SourceState.Loading)
        compose.waitForIdle()
        assertTrue("the sheet starts at ${handleTop()}, at half it started at $half", abs((handleTop() - half).value) < 1f)
    }

    @Test
    @Config(qualifiers = "w412dp-h400dp")
    fun aSheetAtHalfForWantOfALowestHeightGoesDownWhenNothingIsFoundAgainWithRoomForOne() {
        // At twice the font size in a small window, the line on why nothing matches a long query fills
        // three lines and leaves no lowest height, so the sheet is at half. The search runs again (its
        // shorter row makes room for a lowest height, the sheet stays), and the line for a short query
        // fits one line: the sheet goes down to it.
        val search = mutableStateOf(state(emptyList(), query = "kunsthaus zürich heimplatz museum shop"))
        show(fontScale = 2f, search)
        // Half is the lowest of its two stops.
        compose.sheetHandle(COLLAPSED).assertExists()
        val half = handleTop()
        search.value = state(emptyList(), photon = SourceState.Loading, pinakes = SourceState.Loading)
        compose.waitForIdle()
        // A lowest stop has come under it: the sheet is still at half.
        compose.sheetHandle(HALF_OPEN).assertExists()
        assertTrue("the sheet starts at ${handleTop()}, at half it started at $half", abs((handleTop() - half).value) < 1f)
        search.value = state(emptyList(), query = "zoo")
        compose.waitForIdle()
        compose.sheetHandle(COLLAPSED).assertExists()
    }

    /** The sheet is at its lowest height, no more than the no-results line above the bottom. */
    private fun assertLowWithItsLine() {
        val bottom = compose.onRoot().getUnclippedBoundsInRoot().bottom
        val handle = compose.onNodeWithContentDescription(SHEET_HANDLE).getUnclippedBoundsInRoot()
        assertTrue("the sheet starts at ${handle.top}, ${bottom - handle.top} above the bottom", bottom - handle.top < 120.dp)
    }

    @Test
    fun resultsAfterNothingFoundRaiseTheSheetToHalf() {
        val search = mutableStateOf(nothingFound)
        show(fontScale = 1f, search)
        compose.sheetHandle(COLLAPSED).assertExists()
        // The user picks Everywhere, say, and that lists places.
        search.value = state(listOf(kunsthaus, shop))
        compose.waitForIdle()
        compose.sheetHandle(HALF_OPEN).assertExists()
    }

    @Test
    fun aSheetTheUserMovedStaysWhenNothingIsFound() {
        val search = mutableStateOf(state(listOf(kunsthaus, shop)))
        show(fontScale = 1f, search)
        compose.sheetHandle(HALF_OPEN).performClick()
        compose.waitForIdle()
        search.value = nothingFound
        compose.waitForIdle()
        compose.sheetHandle(OPEN).assertExists()
    }

    @Test
    fun aLowSheetTheUserRaisedStaysWhenResultsCome() {
        val search = mutableStateOf(nothingFound)
        show(fontScale = 1f, search)
        compose.sheetHandle(COLLAPSED).performClick()
        compose.waitForIdle()
        compose.sheetHandle(HALF_OPEN).performClick()
        compose.waitForIdle()
        search.value = state(listOf(kunsthaus, shop))
        compose.waitForIdle()
        compose.sheetHandle(OPEN).assertExists()
    }

    @Test
    fun aSheetLoweredByTheUserStaysDownWhenResultsCome() {
        val search = mutableStateOf(state(listOf(aarau)))
        show(fontScale = 1f, search)
        lower()
        search.value = nothingFound
        compose.waitForIdle()
        search.value = state(listOf(kunsthaus, shop))
        compose.waitForIdle()
        compose.sheetHandle(COLLAPSED).assertExists()
    }

    @Test
    fun aSheetLoweredByItsListStaysDownWhenResultsCome() {
        val search = mutableStateOf(state(listOf(aarau)))
        show(fontScale = 1f, search)
        // A slow drag down on the list (at its top) lowers the sheet, without a flick.
        compose.onNode(hasScrollToIndexAction()).performTouchInput {
            swipe(topCenter + Offset(0f, 8.dp.toPx()), topCenter + Offset(0f, 900.dp.toPx()), durationMillis = 3000)
        }
        compose.waitForIdle()
        compose.sheetHandle(COLLAPSED).assertExists()
        search.value = nothingFound
        compose.waitForIdle()
        search.value = state(listOf(kunsthaus, shop))
        compose.waitForIdle()
        compose.sheetHandle(COLLAPSED).assertExists()
    }

    @Test
    fun peekPhoneLight() {
        show(fontScale = 1f)
        lower()
        compose.onRoot().captureRoboImage("screenshots/search-results-peek-phone-light.png")
    }

    @Test
    @Config(qualifiers = "+night")
    fun peekPhoneDark() {
        show(fontScale = 1f)
        lower()
        compose.onRoot().captureRoboImage("screenshots/search-results-peek-phone-dark.png")
    }

    @Test
    fun peekLargeFontPhoneLight() {
        show(fontScale = 2f)
        lower()
        compose.onRoot().captureRoboImage("screenshots/search-results-peek-large-font-phone-light.png")
    }
}
