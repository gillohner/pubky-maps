package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsToggleable
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.account.AccountState
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routes.HIDDEN_PRIVATE_ROUTES_LINE
import to.pubky.maps.routes.MAX_SAVED_ROUTE_NAME
import to.pubky.maps.routes.PrivateRouteRecord
import to.pubky.maps.routes.SAVED_ROUTES_EMPTY_HINT
import to.pubky.maps.routes.SavedRoute
import to.pubky.maps.routes.SavedRouteKind
import to.pubky.maps.routes.SavedRouteMessage
import to.pubky.maps.routes.SavedRoutesScreen
import to.pubky.maps.routes.privateRouteToSavedRoute
import to.pubky.maps.routes.toPrivateRouteDraft
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.tracks.Climb
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.ShareGpxDialog
import to.pubky.maps.tracks.Track
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnData
import to.pubky.maps.you.YouScreen
import to.pubky.maps.you.youUiState

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class SavedRoutesUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val zurich = GeoPoint(47.3769, 8.5417)
    private val uetliberg = GeoPoint(47.3497, 8.4914)

    private val samplePlanned =
        SavedRoute(
            id = "r1",
            name = "To Kunsthaus by bike",
            kind = SavedRouteKind.Planned,
            mode = TravelMode.Bike,
            meters = 2400.0,
            seconds = 540.0,
            previewLines = listOf(listOf(zurich, GeoPoint(47.372, 8.546), uetliberg)),
            savedAt = 200L,
        )

    private val sampleTrack =
        SavedRoute(
            id = "r2",
            name = "Uetliberg ridge hike",
            kind = SavedRouteKind.Track,
            meters = 4300.0,
            seconds = 5700.0,
            climbUpMeters = 468.0,
            climbDownMeters = 7.0,
            waypointsCount = 2,
            previewLines = listOf(listOf(zurich, uetliberg)),
            savedAt = 100L,
        )

    @Test
    fun emptyStateShowsHelpfulInstruction() {
        compose.setContent {
            PubkyMapsTheme {
                SavedRoutesScreen(
                    routes = emptyList(),
                    onBack = {},
                    onOpen = {},
                    onRename = { _, _ -> },
                    onShare = { _, _ -> },
                    onDelete = {},
                )
            }
        }
        compose.onNodeWithText("Routes").assert(isHeading()).assertIsDisplayed()
        compose.onNodeWithText(SAVED_ROUTES_EMPTY_HINT).assertIsDisplayed()
    }

    @Test
    fun openShareAndDeleteWithUndoWorkEndToEnd() {
        var routes by mutableStateOf(listOf(samplePlanned, sampleTrack))
        val messages = MutableSharedFlow<SavedRouteMessage>(extraBufferCapacity = 1)
        val opened = mutableListOf<String>()
        val shared = mutableListOf<Pair<String, Boolean>>()

        compose.setContent {
            PubkyMapsTheme {
                SavedRoutesScreen(
                    routes = routes,
                    onBack = {},
                    onOpen = { opened += it },
                    onRename = { id, newName ->
                        routes = routes.map { if (it.id == id) it.copy(name = newName) else it }
                    },
                    onShare = { id, trimEnds -> shared += id to trimEnds },
                    onDelete = { id ->
                        val removed = routes.first { it.id == id }
                        routes = routes.filterNot { it.id == id }
                        messages.tryEmit(
                            SavedRouteMessage("Removed “${removed.name}”") {
                                routes = (listOf(removed) + routes).sortedByDescending { it.savedAt }
                            },
                        )
                    },
                    messages = messages,
                )
            }
        }

        // Row tap opens on the map, and exposes TalkBack custom actions.
        val row = compose.onNodeWithText("To Kunsthaus by bike").assertHasClickAction()
        val actions =
            row
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
        assertEquals(listOf("Rename", "Share as GPX file", "Delete"), actions.map { it.label })
        row.performClick()
        assertEquals(listOf("r1"), opened)

        // Share GPX asks first and checks Cut first and last 200 m by default for routes with a line.
        compose.onNodeWithContentDescription("More actions for To Kunsthaus by bike").performClick()
        compose.onNodeWithText("Share as GPX file").performClick()
        compose.onNodeWithText("Share as GPX file?").assertIsDisplayed()
        compose.onNodeWithText("Cut first and last 200 m").performClick()
        compose.onNodeWithText("Share").performClick()
        assertEquals(listOf("r1" to false), shared)

        // Delete shows Undo and restores the row.
        compose.onNodeWithContentDescription("More actions for To Kunsthaus by bike").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.onAllNodesWithText("To Kunsthaus by bike").assertCountEquals(0)
        compose.onNodeWithText("Undo").performClick()
        compose.onNodeWithText("To Kunsthaus by bike").assertIsDisplayed()
    }

    @Test
    fun renameFromMenuValidatesAndUpdatesRouteName() {
        var routes by mutableStateOf(listOf(samplePlanned))
        compose.setContent {
            PubkyMapsTheme {
                SavedRoutesScreen(
                    routes = routes,
                    onBack = {},
                    onOpen = {},
                    onRename = { id, newName ->
                        routes = routes.map { if (it.id == id) it.copy(name = newName) else it }
                    },
                    onShare = { _, _ -> },
                    onDelete = {},
                )
            }
        }

        compose.onNodeWithContentDescription("More actions for To Kunsthaus by bike").performClick()
        compose.onNodeWithText("Rename").performClick()
        compose.onNodeWithText("Rename route").assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear name").performClick()
        compose.onNodeWithText("Done").assertIsNotEnabled()
        compose.onNodeWithText("Name").performTextInput("a".repeat(MAX_SAVED_ROUTE_NAME + 1))
        compose.onNodeWithText("${MAX_SAVED_ROUTE_NAME + 1} / $MAX_SAVED_ROUTE_NAME").assertIsDisplayed()
        compose.onNodeWithText("Done").assertIsNotEnabled()
        compose.onNodeWithText("Name").performTextClearance()
        compose.onNodeWithText("Name").performTextInput("Evening cycle")
        compose.onNodeWithText("Done").assertIsEnabled().performClick()
        compose.onNodeWithText("Evening cycle").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun tabletBarAndRowsAlignWith720DpColumn() {
        compose.setContent {
            PubkyMapsTheme {
                SavedRoutesScreen(
                    routes = listOf(samplePlanned),
                    onBack = {},
                    onOpen = {},
                    onRename = { _, _ -> },
                    onShare = { _, _ -> },
                    onDelete = {},
                )
            }
        }
        val back = compose.onNodeWithContentDescription("Back").getUnclippedBoundsInRoot()
        assertEquals(296f, ((back.left + back.right) / 2 - 12.dp).value, 0.5f)
        val clickables = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        for (node in clickables) {
            assertTrue(node.touchBoundsInRoot.height >= TouchTarget.value - 1f)
        }
    }

    @Test
    fun youPageShowsSavedRoutesWhileSignedOutAndOpensAllRoutes() {
        val routes =
            (1..4).map { i ->
                samplePlanned.copy(id = "r$i", name = "Saved route $i", savedAt = i.toLong())
            }
        val opened = mutableListOf<String>()
        val messages = MutableSharedFlow<SavedRouteMessage>(extraBufferCapacity = 1)
        var allRoutes = 0
        compose.setContent {
            PubkyMapsTheme {
                YouScreen(
                    state = youUiState(AccountState.SignedOut(), OwnData(), placeLabel = { it }, savedRoutes = routes),
                    onBack = {},
                    onOpenSettings = {},
                    onOpenRoute = { opened += it },
                    onOpenAllRoutes = { allRoutes++ },
                    routeMessages = messages,
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("See all 4 routes"))
        compose.onNodeWithText("Routes (4)").assert(isHeading()).assertIsDisplayed()
        compose.onNodeWithText("Saved route 1").assertIsDisplayed().performClick()
        assertEquals(listOf("r1"), opened)
        compose.onNodeWithText("Saved route 4").assertDoesNotExist()
        compose.onNodeWithText("See all 4 routes").performClick()
        assertEquals(1, allRoutes)

        messages.tryEmit(SavedRouteMessage("Could not read this route."))
        compose.onNodeWithText("Could not read this route.").assertIsDisplayed()
    }

    @Test
    fun undoNoticeRunsUndoOnceAndSecondMessageReplacesFirst() {
        val messages = MutableSharedFlow<SavedRouteMessage>(extraBufferCapacity = 2)
        val undone = mutableListOf<String>()
        compose.setContent {
            PubkyMapsTheme {
                SavedRoutesScreen(
                    routes = listOf(samplePlanned),
                    onBack = {},
                    onOpen = {},
                    onRename = { _, _ -> },
                    onDelete = {},
                    messages = messages,
                )
            }
        }
        messages.tryEmit(SavedRouteMessage("Removed “A”") { undone += "A" })
        compose.onNodeWithText("Removed “A”").assertIsDisplayed()
        messages.tryEmit(SavedRouteMessage("Removed “B”") { undone += "B" })
        compose.onNodeWithText("Removed “B”").assertIsDisplayed()
        compose.onNodeWithText("Undo").performClick()
        compose.waitForIdle()
        assertEquals(listOf("B"), undone)
    }

    @Test
    fun shareDialogOffersTrimAndCancelsWithoutSharingAndShowsStorageBadges() {
        val shortRoute =
            samplePlanned.copy(
                id = "r_short",
                name = "Short walk",
                meters = 180.0,
                previewLines = listOf(listOf(GeoPoint(47.3700, 8.5400), GeoPoint(47.3710, 8.5400))),
                kept = Kept.Private,
                pending = true,
            )
        val phoneTrack =
            sampleTrack.copy(
                kept = Kept.Phone,
                previewLines = listOf(listOf(GeoPoint(47.3700, 8.5400), GeoPoint(47.3800, 8.5400))),
                meters = 1100.0,
            )
        val shared = mutableListOf<Pair<String, Boolean>>()
        compose.setContent {
            PubkyMapsTheme {
                SavedRoutesScreen(
                    routes = listOf(shortRoute, phoneTrack),
                    onBack = {},
                    onOpen = {},
                    onRename = { _, _ -> },
                    onShare = { id, trim -> shared += id to trim },
                    onDelete = {},
                    showStorageBadges = true,
                )
            }
        }
        compose.onNodeWithText("Not sent yet").assertIsDisplayed()
        compose.onNodeWithText("On this phone").assertIsDisplayed()

        // Short route disables trimming and Cancel sends nothing.
        compose.onNodeWithContentDescription("More actions for Short walk").performClick()
        compose.onNodeWithText("Share as GPX file").performClick()
        compose.onNodeWithText("Too short to cut 200 m from both ends.").assertIsDisplayed()
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(shared.isEmpty())

        // Long track defaults trimming ON and shares with trimEnds = true.
        compose.onNodeWithContentDescription("More actions for Uetliberg ridge hike").performClick()
        compose.onNodeWithText("Share as GPX file").performClick()
        compose.onNodeWithText("Hides where you started and finished.").assertIsDisplayed()
        compose.onNodeWithText("Share").performClick()
        assertEquals(listOf("r2" to true), shared)
    }

    @Test
    fun canTrimEndsOnRowWinsOverShortPreviewAndHiddenNoticeAppearsWithoutButtons() {
        val windingRoute =
            samplePlanned.copy(
                id = "r_winding",
                name = "Switchbacks",
                // Preview alone is under 200 m, while precomputed full-line canTrimEnds is true.
                previewLines = listOf(listOf(GeoPoint(47.3700, 8.5400), GeoPoint(47.3710, 8.5400))),
                canTrimEnds = true,
            )
        var routes by mutableStateOf(listOf(windingRoute))
        val shared = mutableListOf<Pair<String, Boolean>>()
        compose.setContent {
            PubkyMapsTheme {
                SavedRoutesScreen(
                    routes = routes,
                    onBack = {},
                    onOpen = {},
                    onRename = { _, _ -> },
                    onShare = { id, trim -> shared += id to trim },
                    onDelete = {},
                    privateRoutesHidden = true,
                )
            }
        }
        compose.onNodeWithText(HIDDEN_PRIVATE_ROUTES_LINE).assertIsDisplayed()
        compose.onNodeWithContentDescription("More actions for Switchbacks").performClick()
        compose.onNodeWithText("Share as GPX file").performClick()
        compose.onNodeWithText("Hides where you started and finished.").assertIsDisplayed()
        compose.onNodeWithText("Share").performClick()
        assertEquals(listOf("r_winding" to true), shared)

        routes = emptyList()
        compose.waitForIdle()
        compose.onNodeWithText(HIDDEN_PRIVATE_ROUTES_LINE).assertIsDisplayed()
        compose.onAllNodesWithText(SAVED_ROUTES_EMPTY_HINT).assertCountEquals(0)
    }

    @Test
    fun noTimesPrivateTrackShowsClimbAndDefaultsTrimEndsOn() {
        val openTrack =
            OpenTrack(
                track =
                    Track(
                        name = "Ridge walk",
                        lines = listOf(listOf(zurich, uetliberg)),
                        climb = Climb(up = 468.0, down = 7.0),
                    ),
                title = "Ridge walk",
                openedAt = 10L,
            )
        val draft = toPrivateRouteDraft(openTrack)!!
        val saved =
            privateRouteToSavedRoute(
                PrivateRouteRecord(
                    uri = "pubky://author/priv/maps/v1/posts/001/002",
                    path = "/priv/maps/v1/posts/001/002",
                    id = "001",
                    editId = "002",
                    createdAtMs = 500L,
                    draft = draft,
                ),
            )
        val shared = mutableListOf<Pair<String, Boolean>>()
        compose.setContent {
            PubkyMapsTheme {
                SavedRoutesScreen(
                    routes = listOf(saved),
                    onBack = {},
                    onOpen = {},
                    onRename = { _, _ -> },
                    onShare = { id, trim -> shared += id to trim },
                    onDelete = {},
                )
            }
        }
        compose.onNodeWithText("↑\u00A0468\u00A0m ↓\u00A07\u00A0m", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("More actions for Ridge walk").performClick()
        compose.onNodeWithText("Share as GPX file").performClick()
        compose.onNodeWithText("Hides where you started and finished.").assertIsDisplayed()
        compose.onNodeWithText("Share").performClick()
        assertEquals(listOf(saved.id to true), shared)
    }

    @Test
    fun youPageShowsHiddenHomeserverRoutesNoticeWhenExperimentalIsOff() {
        compose.setContent {
            PubkyMapsTheme {
                YouScreen(
                    state =
                        youUiState(
                            account = AccountState.SignedOut(),
                            own = OwnData(),
                            placeLabel = { it },
                            savedRoutes = emptyList(),
                        ).copy(privateRoutesHidden = true),
                    onBack = {},
                    onOpenSettings = {},
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(HIDDEN_PRIVATE_ROUTES_LINE))
        compose.onNodeWithText(HIDDEN_PRIVATE_ROUTES_LINE).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-notnight-mdpi")
    fun largeFontNarrowPhoneShowsFullRouteNameAndAllFactsWithoutEllipsis() {
        val longRoute =
            SavedRoute(
                id = "r_long",
                name = "To Kunsthaus Zürich by bike",
                kind = SavedRouteKind.Track,
                meters = 123_000.0,
                seconds = 38_100.0,
                climbUpMeters = 1468.0,
                climbDownMeters = 1230.0,
                waypointsCount = 4,
                kept = Kept.Private,
                pending = true,
                previewLines = listOf(listOf(zurich, uetliberg)),
                savedAt = 300L,
            )
        val opened = mutableListOf<String>()
        val shared = mutableListOf<String>()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                PubkyMapsTheme {
                    SavedRoutesScreen(
                        routes = listOf(longRoute),
                        onBack = {},
                        onOpen = { opened += it },
                        onRename = { _, _ -> },
                        onShare = { id, _ -> shared += id },
                        onDelete = {},
                        showStorageBadges = true,
                    )
                }
            }
        }
        compose.waitForIdle()

        val titleLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("To Kunsthaus Zürich by bike", useUnmergedTree = true).performSemanticsAction(
            SemanticsActions.GetTextLayoutResult,
        ) { it(titleLayouts) }
        val titleLayout = titleLayouts.single()
        assertTrue("title overflowed: lines=${titleLayout.lineCount}", !titleLayout.hasVisualOverflow && !titleLayout.didOverflowHeight)
        assertTrue(
            "expected Kunsthaus to stay on its line without mid-word break, got ${titleLayout.lineCount} lines",
            titleLayout.lineCount <= 3,
        )

        val factsLayouts = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText("4\u00A0waypoints", substring = true), useUnmergedTree = true).performSemanticsAction(
            SemanticsActions.GetTextLayoutResult,
        ) { it(factsLayouts) }
        val factsLayout = factsLayouts.single()
        assertTrue(
            "facts overflowed: lines=${factsLayout.lineCount}, hasVisualOverflow=${factsLayout.hasVisualOverflow}",
            !factsLayout.hasVisualOverflow && !factsLayout.didOverflowHeight,
        )
        assertTrue("expected more than 3 wrapped lines at 280 dp 200 % font, got ${factsLayout.lineCount}", factsLayout.lineCount > 3)

        // Pending row text inherits bodyMedium (14.sp, not 16.sp bodyLarge) in the stacked layout.
        val pendingLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Not sent yet", useUnmergedTree = true).performSemanticsAction(
            SemanticsActions.GetTextLayoutResult,
        ) { it(pendingLayouts) }
        assertEquals(
            14.sp,
            pendingLayouts
                .single()
                .layoutInput.style.fontSize,
        )

        val row = compose.onNodeWithText("To Kunsthaus Zürich by bike").assertHasClickAction()
        val actions =
            row
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
        assertEquals(listOf("Rename", "Share as GPX file", "Delete"), actions.map { it.label })
        val rowBounds = row.getUnclippedBoundsInRoot()
        assertTrue("row height ${rowBounds.bottom - rowBounds.top} < $TouchTarget", rowBounds.bottom - rowBounds.top >= TouchTarget)
        row.performClick()
        assertEquals(listOf("r_long"), opened)

        val moreTouch =
            compose
                .onNodeWithContentDescription("More actions for To Kunsthaus Zürich by bike")
                .fetchSemanticsNode()
                .touchBoundsInRoot
        with(compose.density) {
            assertTrue("more width ${moreTouch.width.toDp()} < $TouchTarget", moreTouch.width.toDp() >= TouchTarget - 0.5.dp)
            assertTrue("more height ${moreTouch.height.toDp()} < $TouchTarget", moreTouch.height.toDp() >= TouchTarget - 0.5.dp)
        }
        compose.onNodeWithContentDescription("More actions for To Kunsthaus Zürich by bike").performClick()
        compose.onNodeWithText("Share as GPX file").performClick()
        compose.onNodeWithText("Share").performClick()
        assertEquals(listOf("r_long"), shared)
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-notnight-mdpi")
    fun shareGpxDialogScrollsOnShortLandscapePhoneAtLargeFont() {
        val confirmed = mutableListOf<Boolean>()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                PubkyMapsTheme {
                    ShareGpxDialog(
                        defaultTrimEnds = true,
                        canTrimEnds = true,
                        onConfirm = { confirmed += it },
                        onDismiss = {},
                    )
                }
            }
        }
        compose.waitForIdle()

        compose.onNode(isDialog()).assertIsDisplayed()
        compose.onNode(hasScrollAction()).assertExists()
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNodeWithText("Share").assertIsDisplayed()
        compose.onNodeWithText("Hides where you started and finished.").performScrollTo().assertIsDisplayed()
        val toggle = compose.onNodeWithText("Cut first and last 200 m").assertIsToggleable()
        val toggleBounds = toggle.getUnclippedBoundsInRoot()
        assertTrue(
            "toggle height ${toggleBounds.bottom - toggleBounds.top} < $TouchTarget",
            toggleBounds.bottom - toggleBounds.top >= TouchTarget,
        )
        toggle.performClick()
        compose.onNodeWithText("Share").performClick()
        assertEquals(listOf(false), confirmed)
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-notnight-mdpi")
    fun shareGpxDialogTooShortToTrimScrollsAndConfirmsUntrimmed() {
        val confirmed = mutableListOf<Boolean>()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    ShareGpxDialog(
                        defaultTrimEnds = true,
                        canTrimEnds = false,
                        onConfirm = { confirmed += it },
                        onDismiss = {},
                    )
                }
            }
        }
        compose.waitForIdle()

        compose.onNode(isDialog()).assertIsDisplayed()
        compose.onNodeWithText("Too short to cut 200 m from both ends.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Cut first and last 200 m").assertIsNotEnabled()
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNodeWithText("Share").assertIsDisplayed().performClick()
        assertEquals(listOf(false), confirmed)
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-notnight-mdpi")
    fun normalFontNarrowPhoneKeepsTwoAndThreeLineCaps() {
        val longRoute =
            SavedRoute(
                id = "r_norm",
                name = "Long route title across central Switzerland and the Alps towards Lucerne",
                kind = SavedRouteKind.Track,
                meters = 123_000.0,
                seconds = 38_100.0,
                climbUpMeters = 1468.0,
                climbDownMeters = 1230.0,
                waypointsCount = 1234,
                previewLines = listOf(listOf(zurich, uetliberg)),
                savedAt = 300L,
            )
        compose.setContent {
            PubkyMapsTheme {
                SavedRoutesScreen(
                    routes = listOf(longRoute),
                    onBack = {},
                    onOpen = {},
                    onRename = { _, _ -> },
                    onShare = { _, _ -> },
                    onDelete = {},
                )
            }
        }
        compose.waitForIdle()

        val titleLayouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(longRoute.name, useUnmergedTree = true).performSemanticsAction(
            SemanticsActions.GetTextLayoutResult,
        ) { it(titleLayouts) }
        assertEquals(2, titleLayouts.single().lineCount)

        val factsLayouts = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText("waypoints", substring = true), useUnmergedTree = true).performSemanticsAction(
            SemanticsActions.GetTextLayoutResult,
        ) { it(factsLayouts) }
        assertEquals(3, factsLayouts.single().lineCount)
    }
}
