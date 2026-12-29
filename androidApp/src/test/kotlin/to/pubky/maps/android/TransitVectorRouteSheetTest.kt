package to.pubky.maps.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.CorridorTransitRoute
import to.pubky.maps.map.TappedTransitRoute
import to.pubky.maps.map.TransitRouteStopsStatus
import to.pubky.maps.map.TransitVectorRouteBody
import to.pubky.maps.map.TransitVectorRouteDetails
import to.pubky.maps.map.TransitVectorRouteHeader
import to.pubky.maps.map.TransitVectorStop
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.ui.PubkyMapsTheme

@RunWith(RobolectricTestRunner::class)
class TransitVectorRouteSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private val s2 =
        TappedTransitRoute(
            relId = 101L,
            modeRaw = "train",
            mode = TransitLegMode.Rail,
            ref = "S2",
            refs = listOf("S2", "S7", "IR 36"),
            colourHex = "#0066CC",
            name = "S-Bahn S2",
            from = "Zürich HB",
            to = "Ziegelbrücke",
            operatorName = "SBB CFF FFS",
            corridorRoutes =
                listOf(
                    CorridorTransitRoute(101L, "S2", "Zürich HB", "Ziegelbrücke", "#0066CC"),
                    CorridorTransitRoute(202L, "IR 36", "Basel SBB", "Zürich Flughafen", "#D32F2F"),
                ),
        )

    private val details =
        TransitVectorRouteDetails(
            segments = listOf(listOf(GeoPoint(47.378, 8.540), GeoPoint(47.291, 8.565))),
            stops =
                listOf(
                    TransitVectorStop(
                        OsmId(OsmType.Node, 10L),
                        "Zürich HB",
                        "train",
                        TransitLegMode.Rail,
                        GeoPoint(47.378, 8.540),
                        1,
                        null,
                        setOf(101L),
                    ),
                    TransitVectorStop(
                        OsmId(OsmType.Node, 11L),
                        "Thalwil",
                        "train",
                        TransitLegMode.Rail,
                        GeoPoint(47.291, 8.565),
                        1,
                        null,
                        setOf(101L),
                    ),
                ),
        )

    @Test
    fun displaysHeaderEndpointsCorridorSwitcherStopsAndFiresCallbacks() {
        val selectedCorridor = mutableListOf<Long>()
        val focusedStops = mutableListOf<String>()
        val openedStops = mutableListOf<PlaceRef>()
        val openedRelations = mutableListOf<Long>()
        var backed = false

        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    TransitVectorRouteHeader(route = s2, onBack = { backed = true }, onClose = null)
                    TransitVectorRouteBody(
                        route = s2,
                        details = details,
                        focusedStop = GeoPoint(47.291, 8.565),
                        onSelectCorridorRoute = { selectedCorridor += it.relId },
                        onFocusStop = { focusedStops += it.name },
                        onOpenStop = { openedStops += it },
                        onOpenOsmRelation = { openedRelations += it },
                    )
                }
            }
        }

        compose.onNodeWithText("Zürich HB → Ziegelbrücke").assertIsDisplayed()
        compose.onNodeWithText("SBB CFF FFS · 2 stops in view").assertIsDisplayed()

        compose.onNode(hasText("IR 36") and hasClickAction()).performClick()
        assertEquals(listOf(202L), selectedCorridor)

        compose.onNodeWithText("Thalwil").performClick()
        assertEquals(listOf("Thalwil"), focusedStops)
        assertEquals(listOf("https://www.openstreetmap.org/node/11"), openedStops.map { it.uri })

        compose.onNodeWithText("Open route on OpenStreetMap").performClick()
        assertEquals(listOf(101L), openedRelations)
    }

    @Test
    fun deduplicatesOppositeDirectionsInCorridorSwitcherAndHidesNumericFerryBadge() {
        val busWithDupDir =
            TappedTransitRoute(
                relId = 1L,
                modeRaw = "bus",
                mode = TransitLegMode.Bus,
                ref = "1",
                refs = listOf("1", "3", "6"),
                colourHex = "#6A1B9A",
                name = "Bus 1: Ebikon, Fildern => Obernau, Dorf",
                from = "Ebikon, Fildern",
                to = "Obernau, Dorf",
                operatorName = "VBL",
                corridorRoutes =
                    listOf(
                        CorridorTransitRoute(1L, "1", "Ebikon, Fildern", "Obernau, Dorf", "#6A1B9A"),
                        CorridorTransitRoute(3L, "3", "Löwenplatz", "Coburg", "#1565C0"),
                        CorridorTransitRoute(6L, "6", "Matthof", "Büttenen", "#2E7D32"),
                        CorridorTransitRoute(2L, "1", "Obernau, Dorf", "Ebikon, Fildern", "#6A1B9A"),
                    ),
            )
        val ferry =
            TappedTransitRoute(
                relId = 8054856L,
                modeRaw = "ferry",
                mode = TransitLegMode.Ferry,
                ref = "3604",
                refs = listOf("3604"),
                colourHex = null,
                name = "Spazier- und Stadtschiff Luzern-Meggenhorn",
                from = null,
                to = null,
                operatorName = "SGV",
                corridorRoutes =
                    listOf(
                        CorridorTransitRoute(8054856L, "3604", "Luzern", "Meggenhorn", null),
                        CorridorTransitRoute(8054857L, "3600", "Luzern", "Flüelen", null),
                    ),
            )
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    TransitVectorRouteHeader(route = busWithDupDir, onBack = null, onClose = null)
                    TransitVectorRouteBody(
                        route = busWithDupDir,
                        details = details,
                        focusedStop = null,
                        onSelectCorridorRoute = {},
                        onFocusStop = {},
                        onOpenStop = {},
                        onOpenOsmRelation = {},
                    )
                    TransitVectorRouteHeader(route = ferry, onBack = null, onClose = null)
                    TransitVectorRouteBody(
                        route = ferry,
                        details = details,
                        focusedStop = null,
                        onSelectCorridorRoute = {},
                        onFocusStop = {},
                        onOpenStop = {},
                        onOpenOsmRelation = {},
                    )
                }
            }
        }
        // "Ebikon, Fildern → Obernau, Dorf" appears once (not repeated under "Bus 1: ...").
        compose.onNodeWithText("Ebikon, Fildern → Obernau, Dorf").assertIsDisplayed()
        assertEquals(0, compose.onAllNodes(hasText("Bus 1: Ebikon, Fildern => Obernau, Dorf")).fetchSemanticsNodes().size)
        // Line 1 appears once in the header badge and once in the corridor switcher (2 total, not 3).
        assertEquals(2, compose.onAllNodes(hasText("1")).fetchSemanticsNodes().size)
        // Numeric ferry timetable refs "3604" and "3600" are hidden from header badge and corridor chips.
        assertEquals(0, compose.onAllNodes(hasText("3604")).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodes(hasText("3600")).fetchSemanticsNodes().size)
        compose.onNodeWithText("Spazier- und Stadtschiff Luzern-Meggenhorn").assertIsDisplayed()
    }

    @Test
    fun showsLoadingAndSingularStopCount() {
        val oneStop = details.copy(stops = details.stops.take(1))
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    TransitVectorRouteBody(
                        route = s2.copy(corridorRoutes = emptyList()),
                        details = null,
                        focusedStop = null,
                        onSelectCorridorRoute = {},
                        onFocusStop = {},
                        onOpenStop = {},
                        onOpenOsmRelation = {},
                    )
                    TransitVectorRouteBody(
                        route = s2.copy(corridorRoutes = emptyList()),
                        details = oneStop,
                        focusedStop = null,
                        onSelectCorridorRoute = {},
                        onFocusStop = {},
                        onOpenStop = {},
                        onOpenOsmRelation = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Loading stops…").assertIsDisplayed()
        compose.onNodeWithText("SBB CFF FFS · 1 stop in view").assertIsDisplayed()
    }

    @Test
    fun showsZoomHintWhenNoStopsInView() {
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                TransitVectorRouteBody(
                    route = s2.copy(corridorRoutes = emptyList()),
                    details = TransitVectorRouteDetails(emptyList(), emptyList()),
                    focusedStop = null,
                    onSelectCorridorRoute = {},
                    onFocusStop = {},
                    onOpenStop = {},
                    onOpenOsmRelation = {},
                )
            }
        }
        compose.onNodeWithText("Zoom in to load stops along this line.").assertIsDisplayed()
    }

    @Test
    fun displaysAllLineStopsCountFailedRetryAndOfflineMessages() {
        var retried = 0
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    TransitVectorRouteBody(
                        route = s2.copy(corridorRoutes = emptyList()),
                        details = details.copy(allLineStops = true, stopsStatus = TransitRouteStopsStatus.Loaded),
                        focusedStop = null,
                        onSelectCorridorRoute = {},
                        onFocusStop = {},
                        onOpenStop = {},
                        onOpenOsmRelation = {},
                    )
                    TransitVectorRouteBody(
                        route = s2.copy(corridorRoutes = emptyList()),
                        details =
                            TransitVectorRouteDetails(
                                emptyList(),
                                emptyList(),
                                allLineStops = true,
                                stopsStatus = TransitRouteStopsStatus.Failed,
                            ),
                        focusedStop = null,
                        onSelectCorridorRoute = {},
                        onFocusStop = {},
                        onOpenStop = {},
                        onOpenOsmRelation = {},
                        onRetryStops = { retried++ },
                    )
                    TransitVectorRouteBody(
                        route = s2.copy(corridorRoutes = emptyList()),
                        details =
                            TransitVectorRouteDetails(
                                emptyList(),
                                emptyList(),
                                allLineStops = true,
                                stopsStatus = TransitRouteStopsStatus.Offline,
                            ),
                        focusedStop = null,
                        onSelectCorridorRoute = {},
                        onFocusStop = {},
                        onOpenStop = {},
                        onOpenOsmRelation = {},
                    )
                    TransitVectorRouteBody(
                        route = s2.copy(corridorRoutes = emptyList()),
                        details =
                            TransitVectorRouteDetails(
                                emptyList(),
                                emptyList(),
                                allLineStops = true,
                                stopsStatus = TransitRouteStopsStatus.Loaded,
                            ),
                        focusedStop = null,
                        onSelectCorridorRoute = {},
                        onFocusStop = {},
                        onOpenStop = {},
                        onOpenOsmRelation = {},
                    )
                }
            }
        }
        compose.onNodeWithText("SBB CFF FFS · 2 stops").assertIsDisplayed()
        compose.onNodeWithText("Stops could not be loaded.").assertIsDisplayed()
        compose.onNodeWithText("Try again").performClick()
        assertEquals(1, retried)
        compose.onNodeWithText("Stops need a connection.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("No stops listed for this line.").performScrollTo().assertIsDisplayed()
    }
}
