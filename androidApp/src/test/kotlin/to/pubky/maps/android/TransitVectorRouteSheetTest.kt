package to.pubky.maps.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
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
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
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
        compose.onNodeWithText("SBB CFF FFS\u00A0· 2\u00A0stops in view").assertIsDisplayed()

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
        compose.onNodeWithText("SBB CFF FFS\u00A0· 1\u00A0stop in view").assertIsDisplayed()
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
        compose.onNodeWithText("SBB CFF FFS\u00A0· 2\u00A0stops").assertIsDisplayed()
        compose.onNodeWithText("Stops could not be loaded.").assertIsDisplayed()
        compose.onNodeWithText("Try again").performClick()
        assertEquals(1, retried)
        compose.onNodeWithText("Stops need a connection.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("No stops listed for this line.").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun phoneHeaderMatchesBodyEndMarginAndWrapsLongTitleAndStopsAtLargeFont() {
        val longTitle = "Zürich Flughafen, Fracht → Schaffhausen, Bahnhofplatz Süd"
        val longStop = "Zürich Flughafen, Terminal 2 / Check-in Ost und Fernbusbahnhof"
        val longRoute =
            s2.copy(
                from = "Zürich Flughafen, Fracht",
                to = "Schaffhausen, Bahnhofplatz Süd",
                corridorRoutes = emptyList(),
            )
        val longDetails =
            details.copy(
                stops =
                    listOf(
                        details.stops.first().copy(name = longStop),
                        details.stops.last(),
                    ),
            )
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2f)) {
                PubkyMapsTheme(darkTheme = false) {
                    Column(Modifier.testTag("sheet-col").width(412.dp).verticalScroll(rememberScrollState())) {
                        TransitVectorRouteHeader(route = longRoute, onBack = null, onClose = null)
                        TransitVectorRouteBody(
                            route = longRoute,
                            details = longDetails,
                            focusedStop = null,
                            onSelectCorridorRoute = {},
                            onFocusStop = {},
                            onOpenStop = {},
                            onOpenOsmRelation = {},
                        )
                    }
                }
            }
        }

        val containerBounds = compose.onNodeWithTag("sheet-col").fetchSemanticsNode().boundsInRoot
        val titleNode = compose.onNodeWithText(longTitle).assertIsDisplayed()
        val titleBounds = titleNode.fetchSemanticsNode().boundsInRoot
        val pxPerDp = compose.density.density
        assertTrue(
            "Expected >= 16 dp end margin on phone header, got ${(containerBounds.right - titleBounds.right) / pxPerDp} dp",
            containerBounds.right - titleBounds.right >= 15.5f * pxPerDp,
        )
        assertNotEllipsized(longTitle, minLines = 3)
        compose.onNodeWithText(longStop).performScrollTo().assertIsDisplayed()
        assertNotEllipsized(longStop, minLines = 3)
        val osmBounds =
            compose
                .onNodeWithText("Open route on OpenStreetMap")
                .performScrollTo()
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue("Expected OSM link height >= 48 dp, got ${osmBounds.height / pxPerDp}", osmBounds.height >= 47.5f * pxPerDp)
    }

    @Test
    fun shortCorridorChipMeetsMinimumTouchTargetAndRetryAlignsWithText() {
        val shortLineRoute =
            TappedTransitRoute(
                relId = 1L,
                modeRaw = "bus",
                mode = TransitLegMode.Bus,
                ref = "1",
                refs = listOf("1", "4"),
                colourHex = "#6A1B9A",
                name = "Bus 1",
                from = "Ebikon",
                to = "Obernau",
                operatorName = "VBL",
                corridorRoutes =
                    listOf(
                        CorridorTransitRoute(1L, "1", "Ebikon", "Obernau", "#6A1B9A"),
                        CorridorTransitRoute(4L, "4", "Hubelmatt", "Bahnhof", "#1565C0"),
                    ),
            )
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                Column(Modifier.width(412.dp).verticalScroll(rememberScrollState())) {
                    TransitVectorRouteBody(
                        route = shortLineRoute,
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
                        onRetryStops = {},
                    )
                }
            }
        }

        val pxPerDp = compose.density.density
        val chipBounds = compose.onNode(hasText("4") and hasClickAction()).fetchSemanticsNode().boundsInRoot
        assertTrue("Expected chip width >= 48 dp, got ${chipBounds.width / pxPerDp}", chipBounds.width >= 47.5f * pxPerDp)
        assertTrue("Expected chip height >= 48 dp, got ${chipBounds.height / pxPerDp}", chipBounds.height >= 47.5f * pxPerDp)

        val failedBounds = compose.onNodeWithText("Stops could not be loaded.").fetchSemanticsNode().boundsInRoot
        val retryButtonBounds = compose.onNode(hasText("Try again") and hasClickAction()).fetchSemanticsNode().boundsInRoot
        val retryTextBounds = compose.onNodeWithText("Try again", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected Try again button height >= 48 dp, got ${retryButtonBounds.height / pxPerDp}",
            retryButtonBounds.height >= 47.5f * pxPerDp,
        )
        assertTrue(
            "Expected Try again text left (${retryTextBounds.left}) aligned with message (${failedBounds.left})",
            abs(retryTextBounds.left - failedBounds.left) <= 1f * pxPerDp,
        )
    }

    @Test
    fun rtlAndHeaderActionsPreserveMarginsAndCallbacks() {
        var backed = 0
        var closed = 0
        val phoneTitle = "Ebikon, Fildern → Obernau, Dorf"
        val phoneRoute =
            s2.copy(
                ref = "S1",
                from = "Ebikon, Fildern",
                to = "Obernau, Dorf",
                corridorRoutes = emptyList(),
            )
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(
                LocalLayoutDirection provides LayoutDirection.Rtl,
                LocalDensity provides Density(base.density, fontScale = 2f),
            ) {
                PubkyMapsTheme(darkTheme = false) {
                    Column(Modifier.testTag("rtl-col").width(360.dp).verticalScroll(rememberScrollState())) {
                        TransitVectorRouteHeader(
                            route = phoneRoute,
                            onBack = null,
                            onClose = null,
                        )
                        TransitVectorRouteHeader(
                            route = s2.copy(from = "Zürich Flughafen, Fracht", to = "Schaffhausen, Bahnhofplatz"),
                            onBack = { backed++ },
                            onClose = { closed++ },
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
                            onRetryStops = {},
                        )
                    }
                }
            }
        }

        val pxPerDp = compose.density.density
        val containerBounds = compose.onNodeWithTag("rtl-col").fetchSemanticsNode().boundsInRoot
        val phoneBadgeBounds = compose.onNodeWithText("S1").fetchSemanticsNode().boundsInRoot
        val phoneTitleBounds = compose.onNodeWithText(phoneTitle).fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected >= 16 dp RTL start margin on phone header, got ${(containerBounds.right - phoneBadgeBounds.right) / pxPerDp} dp",
            containerBounds.right - phoneBadgeBounds.right >= 15.5f * pxPerDp,
        )
        assertTrue(
            "Expected >= 16 dp RTL end margin on phone header, got ${(phoneTitleBounds.left - containerBounds.left) / pxPerDp} dp",
            phoneTitleBounds.left - containerBounds.left >= 15.5f * pxPerDp,
        )
        val backBounds = compose.onNodeWithContentDescription("Back").fetchSemanticsNode().boundsInRoot
        val closeBounds = compose.onNodeWithContentDescription("Close").fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected >= 4 dp RTL start margin on Back button, got ${(containerBounds.right - backBounds.right) / pxPerDp} dp",
            containerBounds.right - backBounds.right >= 3.5f * pxPerDp,
        )
        assertTrue(
            "Expected >= 4 dp RTL end margin on Close button, got ${(closeBounds.left - containerBounds.left) / pxPerDp} dp",
            closeBounds.left - containerBounds.left >= 3.5f * pxPerDp,
        )
        assertTrue("Expected Back at RTL start (right of Close)", backBounds.left >= closeBounds.right)

        val failedBounds =
            compose
                .onNodeWithText("Stops could not be loaded.")
                .performScrollTo()
                .fetchSemanticsNode()
                .boundsInRoot
        val retryTextBounds =
            compose
                .onNodeWithText("Try again", useUnmergedTree = true)
                .performScrollTo()
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue(
            "Expected RTL Try again text right (${retryTextBounds.right}) aligned with message (${failedBounds.right})",
            abs(retryTextBounds.right - failedBounds.right) <= 1f * pxPerDp,
        )
        val osmBounds =
            compose
                .onNodeWithText("Open route on OpenStreetMap")
                .performScrollTo()
                .fetchSemanticsNode()
                .boundsInRoot
        assertTrue("Expected RTL OSM link height >= 48 dp, got ${osmBounds.height / pxPerDp}", osmBounds.height >= 47.5f * pxPerDp)
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithContentDescription("Close").performClick()
        assertEquals(1, backed)
        assertEquals(1, closed)
    }

    @Test
    fun narrowLargeFontVectorRouteHeaderStacksBadgeAboveLongTitle() {
        val narrowTitle = "Zürich HB → Ziegelbrücke"
        val narrowRoute =
            s2.copy(
                ref = "IR 36",
                from = "Zürich HB",
                to = "Ziegelbrücke",
                corridorRoutes = emptyList(),
            )
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2f)) {
                PubkyMapsTheme(darkTheme = false) {
                    Column(Modifier.width(280.dp)) {
                        TransitVectorRouteHeader(
                            route = narrowRoute,
                            onBack = {},
                            onClose = {},
                        )
                    }
                }
            }
        }

        val badgeBounds =
            compose
                .onNodeWithText("IR 36")
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val titleBounds =
            compose
                .onNodeWithText(narrowTitle)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        assertNotEllipsized(narrowTitle)
        assertTrue(
            "Narrow 280 dp vector header should stack title (${titleBounds.top}) below badge (${badgeBounds.bottom})",
            titleBounds.top >= badgeBounds.bottom,
        )
        val layouts = mutableListOf<TextLayoutResult>()
        compose
            .onNodeWithText(narrowTitle)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        assertTrue("Expected <= 2 lines for stacked '$narrowTitle', got ${layouts.first().lineCount}", layouts.first().lineCount <= 2)
    }

    private fun assertNotEllipsized(
        text: String,
        minLines: Int = 1,
    ) {
        val matcher = SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and hasText(text)
        val node = compose.onNode(matcher).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        assertTrue("Expected text layout for $text", results.isNotEmpty())
        val layout = results.first()
        assertTrue("Expected >= $minLines lines for '$text', got ${layout.lineCount}", layout.lineCount >= minLines)
        assertFalse("'$text' overflowed height", layout.didOverflowHeight)
        for (line in 0 until layout.lineCount) {
            assertFalse("Line $line of '$text' was ellipsized", layout.isLineEllipsized(line))
        }
    }
}
