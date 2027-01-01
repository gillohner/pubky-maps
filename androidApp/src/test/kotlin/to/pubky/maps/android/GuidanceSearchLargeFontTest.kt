package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.fuel.FuelCountryMeta
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelPriceEntry
import to.pubky.maps.fuel.FuelStation
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapScreen
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.GuidanceSearchUi
import to.pubky.maps.search.AlongRoutePlace
import to.pubky.maps.search.AlongRouteState
import to.pubky.maps.search.AlongRouteTile
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchResult
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * At Android's largest font size (200 %) on a phone, along-route search rows show their whole
 * name, fuel prices, detour distances and category/address without squeezing or cutting lines off.
 * Native graphics, so text is measured with real fonts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class GuidanceSearchLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private fun assertShownWhole(vararg texts: String) {
        texts.forEach { text ->
            val nodes = compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes()
            assertTrue("'$text' is not displayed", nodes.isNotEmpty())
            nodes.forEach { node ->
                val layouts = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                val layout = layouts.single()
                assertFalse(
                    "'$text' is cut off",
                    layout.didOverflowHeight || (0 until layout.lineCount).any(layout::isLineEllipsized),
                )
            }
        }
    }

    @Test
    fun fuelResultRowShowsWholePriceDetourAndAddressAtLargeFont() {
        val meta =
            FuelCountryMeta(
                country = "it",
                sourceName = "MIMIT Osservaprezzi Carburanti",
                sourceUrl = "https://carburanti.mise.gov.it/",
                rhythmHours = 36,
                priceRhythmHours = 168,
                fetchedAt = 1_796_996_400L,
                file = "it.json.gz",
            )
        val prices =
            FuelStationPrices(
                FuelStation(
                    "it301",
                    "it",
                    45.464,
                    9.190,
                    brand = "Eni",
                    prices =
                        listOf(
                            FuelPriceEntry(FuelGrade.Diesel, 1.679, selfServe = true),
                            FuelPriceEntry(FuelGrade.Petrol95, 1.789, selfServe = true),
                        ),
                ),
                meta,
            )
        val searchUi =
            GuidanceSearchUi(
                state =
                    AlongRouteState(
                        open = true,
                        query = "Fuel",
                        activeTile = AlongRouteTile.Fuel,
                        sortByCheapest = true,
                        availableFuelGrades = listOf(FuelGrade.Diesel, FuelGrade.Petrol95),
                        activeFuelGrade = FuelGrade.Diesel,
                        results =
                            listOf(
                                AlongRoutePlace(
                                    result =
                                        SearchResult(
                                            place =
                                                PlaceRef(
                                                    uri = "osm:node/301",
                                                    name = "Eni Station",
                                                    point = GeoPoint(45.464, 9.190),
                                                    osm = OsmId(OsmType.Node, 301),
                                                    source = PlaceSource.Map,
                                                    category = "Petrol station",
                                                    address = "Corso Buenos Aires 14",
                                                ),
                                            kind = PlaceKind.Fuel,
                                            fuelPrices = prices,
                                        ),
                                    detourMeters = 120.0,
                                    alongMeters = 850.0,
                                    detourSeconds = 180.0,
                                    fuelPrices = prices,
                                ),
                            ),
                    ),
                onClose = {},
                onBackToTiles = {},
                onPickTile = {},
                onSubmitQuery = {},
                onPickPlace = {},
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme(darkTheme = false) {
                    MapScreen(
                        attribution =
                            ServerDefaults.lists
                                .mapStyles(darkTheme = false)
                                .first()
                                .attribution,
                        mapUnavailable = false,
                        onRetryMap = {},
                        onMyLocation = {},
                        onOpenYou = {},
                        guidance = GuidanceFixtures.ui(alongRouteSearch = searchUi),
                    ) {}
                }
            }
        }
        compose.waitForIdle()
        assertShownWhole(
            "Eni Station",
            "€1.679",
            "+3\u00A0min\u00A0· 850\u00A0m",
        )
        compose.onNodeWithText("Petrol station", substring = true, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Corso Buenos Aires 14", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun categoryTilesAndBorderlessSearchBarWorkWithoutTruncationAtLargeFont() {
        val submitted = mutableListOf<String>()
        var clearedToTiles = false
        compose.setContent {
            var state by remember { mutableStateOf(AlongRouteState(open = true)) }
            val searchUi =
                GuidanceSearchUi(
                    state = state,
                    onClose = {},
                    onBackToTiles = {
                        clearedToTiles = true
                        state = AlongRouteState(open = true)
                    },
                    onPickTile = {},
                    onSubmitQuery = { query ->
                        submitted += query
                        state = AlongRouteState(open = true, query = query, loading = true)
                    },
                    onPickPlace = {},
                    onVoiceSearch = {},
                )
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme(darkTheme = false) {
                    MapScreen(
                        attribution =
                            ServerDefaults.lists
                                .mapStyles(darkTheme = false)
                                .first()
                                .attribution,
                        mapUnavailable = false,
                        onRetryMap = {},
                        onMyLocation = {},
                        onOpenYou = {},
                        guidance = GuidanceFixtures.ui(alongRouteSearch = searchUi),
                    ) {}
                }
            }
        }
        compose.waitForIdle()
        assertShownWhole("Fuel", "Charging", "Food", "Coffee", "Toilets", "Parking", "Groceries", "Overnight")
        compose.onNodeWithContentDescription("Voice search").assertIsDisplayed()
        compose.onNodeWithContentDescription("Search or speak along route").performTextInput("bakery")
        compose.onNodeWithContentDescription("Search or speak along route").performImeAction()
        assertEquals(listOf("bakery"), submitted)
        compose.onNodeWithText("bakery").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        assertEquals(true, clearedToTiles)
        compose.onNodeWithText("Add a stop along your route").assertIsDisplayed()
        compose.onNodeWithContentDescription("Search or speak along route").performTextInput("coffee")
        compose.onNodeWithContentDescription("Search").performClick()
        assertEquals(listOf("bakery", "coffee"), submitted)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Add a stop along your route").assertIsDisplayed()
    }

    @Test
    fun manyResultsAtLargeFontStayAboveCreditsAndBarAndHandleVariants() {
        val meta =
            FuelCountryMeta(
                country = "it",
                sourceName = "MIMIT Osservaprezzi Carburanti",
                sourceUrl = "https://carburanti.mise.gov.it/",
                rhythmHours = 36,
                priceRhythmHours = 168,
                fetchedAt = 1_796_996_400L,
                file = "it.json.gz",
            )
        val prices =
            FuelStationPrices(
                FuelStation(
                    "it301",
                    "it",
                    45.464,
                    9.190,
                    brand = "Eni",
                    prices =
                        listOf(
                            FuelPriceEntry(FuelGrade.Diesel, 1.679, selfServe = true),
                            FuelPriceEntry(FuelGrade.Petrol95, 1.789, selfServe = true),
                        ),
                ),
                meta,
            )
        val items =
            listOf(
                AlongRoutePlace(
                    result =
                        SearchResult(
                            place =
                                PlaceRef(
                                    uri = "osm:node/301",
                                    name = "Wohnmobilstellplatz Donaubad",
                                    point = GeoPoint(45.464, 9.190),
                                    osm = OsmId(OsmType.Node, 301),
                                    source = PlaceSource.Map,
                                    category = "Petrol station",
                                    address = "Corso Buenos Aires 14",
                                ),
                            kind = PlaceKind.Fuel,
                            fuelPrices = prices,
                        ),
                    detourMeters = 20.0,
                    alongMeters = 850.0,
                    detourSeconds = 720.0,
                    fuelPrices = prices,
                ),
                AlongRoutePlace(
                    result =
                        SearchResult(
                            place =
                                PlaceRef(
                                    uri = "osm:node/302",
                                    name = "Q8 Easy",
                                    point = GeoPoint(45.470, 9.200),
                                    osm = OsmId(OsmType.Node, 302),
                                    source = PlaceSource.Map,
                                    category = "Petrol station",
                                    address = "Via Padova 82",
                                ),
                            kind = PlaceKind.Fuel,
                            fuelPrices = prices,
                        ),
                    detourMeters = 180.0,
                    alongMeters = 1_400.0,
                    detourSeconds = null,
                    fuelPrices = prices,
                ),
                AlongRoutePlace(
                    result =
                        SearchResult(
                            place =
                                PlaceRef(
                                    uri = "osm:node/303",
                                    name = "IP Matic",
                                    point = GeoPoint(45.475, 9.205),
                                    osm = OsmId(OsmType.Node, 303),
                                    source = PlaceSource.Map,
                                    category = "Petrol station",
                                    address = "Viale Monza 120",
                                ),
                            kind = PlaceKind.Fuel,
                            fuelPrices = prices,
                        ),
                    detourMeters = 240.0,
                    alongMeters = 2_100.0,
                    detourSeconds = 300.0,
                    fuelPrices = prices,
                ),
                AlongRoutePlace(
                    result =
                        SearchResult(
                            place =
                                PlaceRef(
                                    uri = "osm:node/304",
                                    name = "Tamoil Express",
                                    point = GeoPoint(45.480, 9.210),
                                    osm = OsmId(OsmType.Node, 304),
                                    source = PlaceSource.Map,
                                    category = "Petrol station",
                                    address = "Via Lorenteggio 40",
                                ),
                            kind = PlaceKind.Fuel,
                            fuelPrices = prices,
                        ),
                    detourMeters = 320.0,
                    alongMeters = 3_200.0,
                    detourSeconds = 360.0,
                    fuelPrices = prices,
                ),
            )
        val searchUi =
            GuidanceSearchUi(
                state =
                    AlongRouteState(
                        open = true,
                        query = "Fuel",
                        activeTile = AlongRouteTile.Fuel,
                        sortByCheapest = true,
                        availableFuelGrades = listOf(FuelGrade.Diesel, FuelGrade.Petrol95),
                        activeFuelGrade = FuelGrade.Diesel,
                        results = items,
                    ),
                onClose = {},
                onBackToTiles = {},
                onPickTile = {},
                onSubmitQuery = {},
                onPickPlace = {},
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme(darkTheme = false) {
                    MapScreen(
                        attribution =
                            ServerDefaults.lists
                                .mapStyles(darkTheme = false)
                                .first()
                                .attribution,
                        mapUnavailable = false,
                        onRetryMap = {},
                        onMyLocation = {},
                        onOpenYou = {},
                        guidance = GuidanceFixtures.ui(alongRouteSearch = searchUi),
                    ) {}
                }
            }
        }
        compose.waitForIdle()
        assertShownWhole("Wohnmobilstellplatz Donaubad", "€1.679", "+12\u00A0min\u00A0· 850\u00A0m")
        compose.onNodeWithText("1.4\u00A0km\u00A0· 180\u00A0m off route", useUnmergedTree = true).assertIsDisplayed()

        // The bottom results sheet stays below the turn banner and credits/controls stay above it at 200% font.
        val sheetSurface = checkNotNull(compose.onNodeWithText("Fuel").fetchSemanticsNode().parent)
        val sheetBounds = sheetSurface.boundsInRoot
        val sheetTop = with(compose.density) { sheetBounds.top.toDp() }
        val bannerBounds = compose.onNodeWithText("Turn left onto Rudolf-Brun-Brücke.").getUnclippedBoundsInRoot()
        val voiceBounds = compose.onNodeWithContentDescription("Voice guidance").getUnclippedBoundsInRoot()
        val creditsBounds = compose.onNodeWithContentDescription("Map data:", substring = true).getUnclippedBoundsInRoot()
        assertTrue("bannerBottom=${bannerBounds.bottom} overlaps sheetTop=$sheetTop", bannerBounds.bottom <= sheetTop)
        assertTrue("voiceBottom=${voiceBounds.bottom} overlaps sheetTop=$sheetTop", voiceBounds.bottom <= sheetTop)
        assertTrue("creditsBottom=${creditsBounds.bottom} overlaps sheetTop=$sheetTop", creditsBounds.bottom <= sheetTop)
    }
}
