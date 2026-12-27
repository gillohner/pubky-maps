package to.pubky.maps.android

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
                Column {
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

        compose.onNodeWithText("S-Bahn S2").assertIsDisplayed()
        compose.onNodeWithText("Zürich HB → Ziegelbrücke").assertIsDisplayed()
        compose.onNodeWithText("2 stops in view · SBB CFF FFS").assertIsDisplayed()

        compose.onNode(hasText("IR 36") and hasClickAction()).performClick()
        assertEquals(listOf(202L), selectedCorridor)

        compose.onNodeWithText("Thalwil").performClick()
        assertEquals(listOf("Thalwil"), focusedStops)
        assertEquals(listOf("https://www.openstreetmap.org/node/11"), openedStops.map { it.uri })

        compose.onNodeWithText("Open route on OpenStreetMap").performClick()
        assertEquals(listOf(101L), openedRelations)
    }

    @Test
    fun showsLoadingAndSingularStopCount() {
        val oneStop = details.copy(stops = details.stops.take(1))
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                Column {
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
        compose.onNodeWithText("1 stop in view · SBB CFF FFS").assertIsDisplayed()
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
}
