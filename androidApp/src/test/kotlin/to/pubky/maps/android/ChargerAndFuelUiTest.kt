package to.pubky.maps.android

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchCategory
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchScope
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp")
class ChargerAndFuelUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val berlin = GeoPoint(52.52, 13.405)

    private val chargingCategory =
        SearchCategory(
            tags = listOf(OsmTag("amenity", "charging_station")),
            kind = PlaceKind.Fuel,
            allowsUnnamed = true,
        )

    private fun chargingResult(
        id: Long,
        name: String,
        facts: Map<String, String>,
    ): SearchResult {
        val osm = OsmId(OsmType.Node, id)
        val ref =
            PlaceRef(
                uri = osm.url,
                name = name,
                point = GeoPoint(52.521, 13.406),
                osm = osm,
                source = PlaceSource.Map,
                category = "Charging station",
                facts = facts,
            )
        return SearchResult(
            place = ref,
            osmDetails = OsmDetails.from(facts),
            kind = PlaceKind.Fuel,
        )
    }

    @Test
    fun plugAndMinKwDropdownChipsInvokeFilterCallbacksAndReset() {
        val plugChanges = mutableListOf<String?>()
        val powerChanges = mutableListOf<Int?>()
        val results =
            listOf(
                chargingResult(
                    1L,
                    "Fastned Berlin",
                    mapOf(
                        "amenity" to "charging_station",
                        "operator" to "Fastned",
                        "socket:type2_combo" to "2",
                        "socket:type2_combo:output" to "300 kW",
                        "fee" to "yes",
                    ),
                ),
                chargingResult(
                    2L,
                    "Kiez Charger",
                    mapOf("amenity" to "charging_station"),
                ),
            )
        var filters = SearchFilters()
        compose.setContent {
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
                    onOpenYou = {},
                    search =
                        MapSearch(
                            SearchState(
                                mode = SearchMode.Results,
                                query = "charging",
                                resultsQuery = "charging",
                                resultsCategory = chargingCategory,
                                resultsCategoryQuery = "charging",
                                results = results,
                                filters = filters,
                                overpass = SourceState.Answered,
                            ),
                            recents = emptyList(),
                            userLocation = berlin,
                            actions =
                                SearchActions(
                                    onChargerPlugChange = { plugChanges += it },
                                    onMinPowerKwChange = { powerChanges += it },
                                ),
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }

        // Row shows socket summary and fee for Fastned, and "Plug not known" for Kiez Charger.
        compose.onNodeWithText("2× CCS 300 kW · Paid", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Plug not known", substring = true).assertIsDisplayed()

        // Pick CCS from Plug dropdown.
        compose.onNodeWithText("Plug").performClick()
        compose.onNode(hasText("CCS") and hasAnyAncestor(isPopup())).performClick()
        assertEquals(listOf("type2_combo"), plugChanges)

        // Pick 150+ kW from Min kW dropdown.
        compose.onNodeWithText("Min kW").performClick()
        compose.onNode(hasText("150+ kW") and hasAnyAncestor(isPopup())).performClick()
        assertEquals(listOf(150), powerChanges)
    }

    @Test
    fun activeChargerFiltersCanBeClearedFromDropdownAndShowEmptyMessage() {
        val plugChanges = mutableListOf<String?>()
        val powerChanges = mutableListOf<Int?>()
        compose.setContent {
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
                    onOpenYou = {},
                    search =
                        MapSearch(
                            SearchState(
                                mode = SearchMode.Results,
                                query = "charging",
                                resultsQuery = "charging",
                                resultsCategory = chargingCategory,
                                resultsCategoryQuery = "charging",
                                scope = SearchScope.ThisArea,
                                resultsViewKnown = true,
                                results = emptyList(),
                                filters = SearchFilters(chargerPlug = "type2_combo", minPowerKw = 300),
                                overpass = SourceState.Answered,
                                photon = SourceState.Answered,
                                pinakes = SourceState.Answered,
                            ),
                            recents = emptyList(),
                            userLocation = berlin,
                            actions =
                                SearchActions(
                                    onChargerPlugChange = { plugChanges += it },
                                    onMinPowerKwChange = { powerChanges += it },
                                ),
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }

        compose.onNodeWithText("No matching charging stations in this area").assertIsDisplayed()

        compose.onNodeWithText("CCS").performClick()
        compose.onNode(hasText("Any plug") and hasAnyAncestor(isPopup())).performClick()
        assertEquals(listOf<String?>(null), plugChanges)

        compose.onNodeWithText("300+ kW").performClick()
        compose.onNode(hasText("Any power") and hasAnyAncestor(isPopup())).performClick()
        assertEquals(listOf<Int?>(null), powerChanges)
    }

    @Test
    fun placePageShowsPlugNotKnownForUntaggedChargerAndFuelDetailsForFuelStation() {
        val unknownCharger =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/701",
                        name = "Pillar Charger",
                        point = berlin,
                        osm = OsmId(OsmType.Node, 701),
                        source = PlaceSource.Map,
                        category = "Charging station",
                        facts = mapOf("amenity" to "charging_station", "operator" to "Stadtwerke"),
                    ),
                loading = emptySet(),
            )
        compose.setContent {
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
                    onOpenYou = {},
                    placePage = placeSlot(unknownCharger, stop = SheetStop.Full),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }

        compose.onNodeWithText("Plug not known").assertIsDisplayed()
        compose.onNodeWithText("Run by Stadtwerke").assertIsDisplayed()
    }

    @Test
    fun photonNameSearchWithoutOsmFactsDoesNotShowPlugNotKnown() {
        val barePhotonResult =
            chargingResult(
                3L,
                "Fastned Bare",
                emptyMap(),
            ).let {
                SearchResult(
                    place = it.place.copy(facts = emptyMap(), source = PlaceSource.Photon),
                    osmDetails = null,
                    kind = it.kind,
                )
            }
        compose.setContent {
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
                    onOpenYou = {},
                    search =
                        MapSearch(
                            SearchState(
                                mode = SearchMode.Results,
                                query = "Fastned",
                                resultsQuery = "Fastned",
                                results = listOf(barePhotonResult),
                                photon = SourceState.Answered,
                                pinakes = SourceState.Answered,
                            ),
                            recents = emptyList(),
                            userLocation = berlin,
                            actions = SearchActions(),
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }

        compose.onNodeWithText("Fastned Bare").assertIsDisplayed()
        compose.onNodeWithText("Plug not known", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Plug").assertDoesNotExist()
    }
}
