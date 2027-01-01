package to.pubky.maps.android

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import kotlinx.datetime.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.fuel.FuelCountryMeta
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelPriceEntry
import to.pubky.maps.fuel.FuelStation
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.RecentSearch
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchList
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * At Android's largest font size (200 %) on a phone, a search result row shows the place's whole name,
 * its whole line of facts (kind, distance, opening hours) and its whole address, beside the Pubky
 * mark: no line ends in "…". A recent search's row under the empty search bar shows its whole name,
 * facts and address too.
 * Native graphics, so text is measured with real fonts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class SearchRowLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    /** The user stands near Zürich's main station, so each row has a distance. */
    private val here = GeoPoint(47.3779, 8.5403)

    private fun result(
        name: String,
        category: String,
        address: String,
        onPubky: Boolean = false,
    ) = SearchResult(
        PlaceRef(
            uri = "https://www.openstreetmap.org/node/${name.hashCode()}",
            name = name,
            point = GeoPoint(47.3702, 8.5479),
            osm = null,
            source = if (onPubky) PlaceSource.Pinakes else PlaceSource.Photon,
            category = category,
            address = address,
        ),
        photonRank = 0,
        pinakesRank = if (onPubky) 0 else null,
        collections = if (onPubky) 2 else 0,
        kind = PlaceKind.Culture,
    )

    private fun showAtFontScale(
        fontScale: Float,
        vararg results: SearchResult,
        now: PlaceClock? = null,
        recents: List<RecentSearch> = emptyList(),
        actions: SearchActions = SearchActions(),
    ) {
        // With no results asked for, the empty bar lists the recent searches instead.
        val state =
            if (results.isEmpty()) {
                SearchState(mode = SearchMode.Editing)
            } else {
                SearchState(
                    mode = SearchMode.Editing,
                    query = "kunsthaus",
                    resultsQuery = "kunsthaus",
                    results = results.toList(),
                    photon = SourceState.Answered,
                    pinakes = SourceState.Answered,
                )
            }
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                PubkyMapsTheme {
                    SearchList(
                        state,
                        recents = recents,
                        userLocation = here,
                        actions = actions,
                        modifier = Modifier.fillMaxSize(),
                        now = now,
                    )
                }
            }
        }
    }

    private fun showAtLargeFont(
        vararg results: SearchResult,
        now: PlaceClock? = null,
        recents: List<RecentSearch> = emptyList(),
        actions: SearchActions = SearchActions(),
    ) = showAtFontScale(2f, *results, now = now, recents = recents, actions = actions)

    private fun textLayoutOf(text: String): TextLayoutResult {
        val node = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        return layouts.single()
    }

    /** Each of [texts] is in the list and laid out without cutting a line. */
    private fun assertShownWhole(vararg texts: String) {
        texts.forEach { text ->
            val layout = textLayoutOf(text)
            // Not hasVisualOverflow: it reports an ellipsized text as too wide even when it fits.
            assertFalse("'$text' is cut", (0 until layout.lineCount).any(layout::isLineEllipsized))
        }
    }

    @Test
    fun aResultOnPubkyShowsItsWholeAddress() {
        showAtLargeFont(result("Kunsthaus", "Museum", "Heimplatz 1, 8001 Zürich", onPubky = true))
        assertShownWhole("Kunsthaus", "Museum\u00A0· 1\u00A0km", "Heimplatz 1, 8001 Zürich")
    }

    @Test
    fun aResultWithALongerTownShowsItsWholeAddress() {
        showAtLargeFont(result("Kunsthaus Aarau", "Museum", "Aargauerplatz, 5000 Aarau"))
        assertShownWhole("Kunsthaus Aarau", "Museum\u00A0· 1\u00A0km", "Aargauerplatz, 5000 Aarau")
    }

    @Test
    fun aLongNameWraps() {
        showAtLargeFont(result("Kunsthaus Zürich Shop", "Bookshop", "Heimplatz 1, 8001 Zürich"))
        assertShownWhole("Kunsthaus Zürich Shop", "Bookshop\u00A0· 1\u00A0km", "Heimplatz 1, 8001 Zürich")
    }

    @Test
    fun theOpeningHoursLineIsShownWhole() {
        // Wednesday evening: closed, and it opens again another day.
        showAtLargeFont(
            result("Kunsthaus", "Museum", "Heimplatz 1, 8001 Zürich", onPubky = true).copy(openingHours = "Tu-Su 10:00-18:00"),
            now = zurichClock(LocalDateTime(2026, 11, 25, 19, 0)),
        )
        assertShownWhole("Kunsthaus", "Museum\u00A0· 1\u00A0km\u00A0· Closed\u00A0· Opens Thu 10:00", "Heimplatz 1, 8001 Zürich")
    }

    @Test
    fun aRecentPlaceShowsItsWholeAddress() {
        val place = result("Conditorei Schober", "Café", "Napfgasse 4, 8001 Zürich").place
        showAtLargeFont(recents = listOf(RecentSearch("conditorei schober", place)))
        assertShownWhole("Conditorei Schober", "Café\u00A0· 1\u00A0km", "Napfgasse 4, 8001 Zürich")
    }

    @Test
    fun aLongRecentNameWraps() {
        val place = result("Kunsthaus Zürich Shop", "Bookshop", "Heimplatz 1, 8001 Zürich").place
        showAtLargeFont(recents = listOf(RecentSearch("kunsthaus shop", place)))
        assertShownWhole("Kunsthaus Zürich Shop", "Bookshop\u00A0· 1\u00A0km", "Heimplatz 1, 8001 Zürich")
    }

    @Test
    fun aRecentTextWraps() {
        showAtLargeFont(recents = listOf(RecentSearch("bahnhofstrasse 1, 8001 zürich")))
        assertShownWhole("bahnhofstrasse 1, 8001 zürich")
    }

    @Test
    fun aChargerResultShowsItsWholePlugAndPaymentDetails() {
        val facts =
            mapOf(
                "amenity" to "charging_station",
                "socket:type2_combo" to "4",
                "socket:type2_combo:output" to "300 kW",
                "socket:chademo" to "1",
                "socket:chademo:output" to "50 kW",
                "fee" to "yes",
                "payment:contactless" to "yes",
                "payment:app" to "yes",
            )
        val charger =
            SearchResult(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/101",
                        name = "Fastned Berlin Mitte",
                        point = here,
                        osm = OsmId(OsmType.Node, 101L),
                        source = PlaceSource.Map,
                        address = "Invalidenstraße 65, 10557 Berlin",
                        category = "Charging station",
                        facts = facts,
                    ),
                osmDetails = OsmDetails.from(facts),
                kind = PlaceKind.Fuel,
            )
        showAtLargeFont(charger)
        assertShownWhole(
            "Fastned Berlin Mitte",
            "Charging station\u00A0· 0\u00A0m",
            "4× CCS 300\u00A0kW, 1× CHAdeMO 50\u00A0kW\u00A0· Paid\u00A0· Contactless, App",
            "Invalidenstraße 65, 10557 Berlin",
        )
    }

    @Test
    fun aMultiGradeFuelResultShowsAllPricesWhole() {
        val meta =
            FuelCountryMeta(
                country = "be",
                sourceName = "SPF Economie",
                sourceUrl = "https://example.org/",
                rhythmHours = 24,
                priceRhythmHours = 24,
                fetchedAt = 1_796_996_400L,
                file = "be.json.gz",
            )
        val station =
            SearchResult(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/301",
                        name = "TotalEnergies Bruxelles",
                        point = here,
                        osm = OsmId(OsmType.Node, 301L),
                        source = PlaceSource.Map,
                        address = "Boulevard du Souverain 100, 1170 Bruxelles",
                        category = "Petrol station",
                        facts = mapOf("amenity" to "fuel"),
                    ),
                osmDetails = OsmDetails.from(mapOf("amenity" to "fuel")),
                kind = PlaceKind.Fuel,
                fuelPrices =
                    FuelStationPrices(
                        FuelStation(
                            id = "be-1",
                            country = "be",
                            lat = here.lat,
                            lon = here.lon,
                            brand = "TotalEnergies",
                            prices =
                                listOf(
                                    FuelPriceEntry(FuelGrade.Diesel, 1.829, updatedAtEpochSec = 1_796_800_000L),
                                    FuelPriceEntry(FuelGrade.Petrol95, 1.789, updatedAtEpochSec = 1_796_800_000L),
                                ),
                        ),
                        meta,
                        isCountryMax = true,
                    ),
            )
        showAtLargeFont(station)
        assertShownWhole(
            "TotalEnergies Bruxelles",
            "At most: Diesel €1.829 (Old)\u00A0· Petrol 95 €1.789 (Old)",
            "Boulevard du Souverain 100, 1170 Bruxelles",
        )
    }

    @Test
    fun aLongAddressResultShowsItsWholeAddress() {
        val longAddress = "Kurfürstendamm 123, Charlottenburg-Wilmersdorf, 10711 Berlin"
        showAtLargeFont(result("Theater am Kurfürstendamm", "Theatre", longAddress))
        assertShownWhole("Theater am Kurfürstendamm", longAddress)
    }

    @Test
    fun aLongAddressRecentPlaceShowsItsWholeAddress() {
        val longAddress = "Kurfürstendamm 123, Charlottenburg-Wilmersdorf, 10711 Berlin"
        val place = result("Theater am Kurfürstendamm", "Theatre", longAddress).place
        showAtLargeFont(recents = listOf(RecentSearch("kurfürstendamm", place)))
        assertShownWhole("Theater am Kurfürstendamm", longAddress)
    }

    @Test
    @Config(qualifiers = "w320dp-h915dp")
    fun startPageShortcutTilesAndRouteBookmarksRowShowWholeAtLargeFontOnNarrowPhone() {
        showAtLargeFont(actions = SearchActions(onOpenSaved = {}))
        compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Bookmarks"))
        assertShownWhole("Overnight", "Events", "Bookmarks")
    }

    @Test
    @Config(qualifiers = "w320dp-h915dp")
    fun routeSearchBookmarksRowShowsWholeSubtitleAtLargeFontOnNarrowPhone() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    SearchList(
                        SearchState(mode = SearchMode.Editing),
                        recents = emptyList(),
                        userLocation = here,
                        actions = SearchActions(onOpenSaved = {}),
                        modifier = Modifier.fillMaxSize(),
                        grid = false,
                    )
                }
            }
        }
        compose.waitForIdle()
        assertShownWhole("Bookmarks", "Your bookmarks and collections")
    }

    @Test
    fun oversizedRawAddressCapsAtTwoLinesAtNormalFont() {
        val hugeAddress =
            "Building 12, North Industrial Corridor, Long Street Name Extension, District 9, 8001 Zürich, Switzerland"
        showAtFontScale(1f, result("Test Place", "Museum", hugeAddress))
        val layout = textLayoutOf(hugeAddress)
        assertEquals(2, layout.lineCount)
        assertTrue(layout.isLineEllipsized(1))
    }

    @Test
    fun oversizedRawAddressCapsAtFourLinesAtLargeFont() {
        val hugeAddress =
            "Building 12, North Industrial Corridor, Long Street Name Extension, District 9, 8001 Zürich, Switzerland"
        showAtLargeFont(result("Test Place", "Museum", hugeAddress))
        val layout = textLayoutOf(hugeAddress)
        assertEquals(4, layout.lineCount)
        assertTrue(layout.isLineEllipsized(3))
    }
}
