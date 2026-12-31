package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.AppInfo
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.config.AppSettings
import to.pubky.maps.settings.ExperimentalScreen
import to.pubky.maps.settings.ServersScreen
import to.pubky.maps.settings.SettingsScreen
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.ListRow
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.RowEnd
import to.pubky.maps.update.UpdateChannel
import to.pubky.maps.update.UpdateStatus
import to.pubky.maps.update.UpdatesUiState
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.SavedRow
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState
import to.pubky.maps.you.YouScreen
import to.pubky.maps.you.youUiState

/**
 * A list row (`ListRow`: Settings and its pages) keeps every word whole: at 200 % font on a 280 dp
 * split screen a word that does not fit beside the icon and the chevron or switch moves the chevron
 * or switch under the text, at the end; at the normal font it stays beside the text.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w280dp-h915dp-notnight-mdpi")
class ListRowLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private val experimentalSummary = "Features still being tried out"
    private val typedPosts = "Typed posts (experimental)"

    private fun show(
        fontScale: Float,
        content: @Composable () -> Unit,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                PubkyMapsTheme { content() }
            }
        }
        compose.waitForIdle()
    }

    @Composable
    private fun Settings() =
        SettingsScreen(
            appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
            settings = AppSettings(),
            onOpenServers = {},
            onOpenStoredOnline = {},
            onOpenOpenIn = {},
            onThemeChange = {},
            onOpenLicences = {},
            onBack = {},
            updates =
                UpdatesUiState(
                    channel = UpdateChannel.Edge,
                    autoCheck = true,
                    status = UpdateStatus.UpToDate("0.1.0-edge.11"),
                    dialog = null,
                ),
            recentSearchCount = 12,
            offlineMaps = "2 areas on this phone",
        )

    /** Every text on screen breaks its lines only at spaces and hyphens, with no mid-word ellipsis. */
    private fun assertEveryWordWhole(allowEllipsis: Boolean = false) {
        val nodes = compose.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes()
        for (node in nodes) {
            val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: continue
            val results = mutableListOf<TextLayoutResult>()
            action(results)
            val layout = results.firstOrNull() ?: continue
            val text = layout.layoutInput.text.text
            for (line in 0 until layout.lineCount - 1) {
                val end = layout.getLineEnd(line)
                val atBreak = text[end - 1].isWhitespace() || text[end - 1] == '-' || (end < text.length && text[end].isWhitespace())
                assertTrue("\"$text\" broke mid-word after \"${text.substring(0, end)}\"", atBreak)
            }
            if (!allowEllipsis && layout.lineCount > 0) {
                assertFalse("\"$text\" was truncated with ellipsis", layout.isLineEllipsized(layout.lineCount - 1))
            }
        }
    }

    @Test
    fun settingsRowsKeepEveryWordWholeAndPutTheChevronUnderAtLargeFontOnSplitScreen() {
        show(fontScale = 2f) { Settings() }
        assertEveryWordWhole()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Experimental"))
        compose.waitForIdle()
        val row = compose.onNodeWithText("Experimental")
        compose.onRoot().captureRoboImage("screenshots/settings-experimental-large-font-splitphone-light.png")

        assertEveryWordWhole()
        val rowBounds = row.getUnclippedBoundsInRoot()
        val summaryBounds = compose.onNodeWithText(experimentalSummary, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "the chevron (24 dp) sits under the summary: row $rowBounds, summary $summaryBounds",
            rowBounds.bottom - summaryBounds.bottom >= 24.dp,
        )
    }

    @Test
    fun experimentalSwitchKeepsItsTitleWholeAndToggles() {
        var on by mutableStateOf(false)
        show(fontScale = 2f) {
            var typed by remember { mutableStateOf(false) }
            ExperimentalScreen(
                settings = AppSettings().copy(typedPosts = typed),
                grant = TypedPostsGrant.NotAllowed,
                onTypedPostsChange = {
                    typed = it
                    on = it
                },
                onOpenService = {},
                onSignInAgain = {},
                onBack = {},
            )
        }
        compose.onRoot().captureRoboImage("screenshots/experimental-large-font-splitphone-light.png")

        assertEveryWordWhole()
        val row = compose.onNodeWithText(typedPosts)
        val rowBounds = row.getUnclippedBoundsInRoot()
        val titleBounds = compose.onNodeWithText(typedPosts, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "the switch sits under the title, not beside it: row $rowBounds, title $titleBounds",
            rowBounds.right - titleBounds.right < 52.dp,
        )

        assertEquals(ToggleableState.Off, row.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState))
        row.performClick()
        compose.waitForIdle()
        assertTrue(on)
        assertEquals(ToggleableState.On, row.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState))
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun theChevronStaysBesideTheTextAtNormalFont() {
        show(fontScale = 1f) { Settings() }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Experimental"))
        compose.waitForIdle()
        val row = compose.onNodeWithText("Experimental")

        val rowBounds = row.getUnclippedBoundsInRoot()
        val summaryBounds = compose.onNodeWithText(experimentalSummary, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "the chevron (24 dp) sits beside the summary: row $rowBounds, summary $summaryBounds",
            rowBounds.right - summaryBounds.right >= 24.dp,
        )
        assertTrue("no line under the text for the chevron", rowBounds.bottom - summaryBounds.bottom < 16.dp)
    }

    @Test
    fun youSignedOutProfileRowKeepsEveryWordWholeAtLargeFontOnSplitScreen() {
        show(fontScale = 2f) {
            YouScreen(
                state =
                    youUiState(
                        account = AccountState.SignedOut(),
                        own = OwnData(),
                        placeLabel = { it },
                        settings = AppSettings(),
                    ),
                onBack = {},
                onOpenSettings = {},
                onOpenAccount = {},
            )
        }
        compose.onRoot().captureRoboImage("screenshots/you-signed-out-large-font-splitphone-light.png")
        assertEveryWordWhole()
    }

    @Test
    fun youSignedInProfileAndCollectionRowsKeepEveryWordWholeAtLargeFontOnSplitScreen() {
        val pk = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
        val user = AccountUser(pk, "Christopher")
        val cached = CachedAccount(pk, "Christopher", null, emptyList(), emptyList())
        val collection =
            OwnList(
                uri = "pubky://$pk/pub/pubky.app/lists/col-1",
                kept = Kept.Private,
                name = "Bakeries",
                items = listOf("https://www.openstreetmap.org/node/1"),
                description = "Destinations and cafés",
                coverImage = "pubky://$pk/pub/pubky.app/files/cover-1",
            )
        show(fontScale = 2f) {
            YouScreen(
                state =
                    youUiState(
                        account = AccountState.SignedIn(user, cached, Connection.Connecting),
                        own = OwnData(viewer = pk, known = true, lists = listOf(collection)),
                        placeLabel = { it },
                        settings = AppSettings(),
                    ),
                onBack = {},
                onOpenSettings = {},
                onOpenAccount = {},
                onOpenCollection = {},
            )
        }
        compose.onRoot().captureRoboImage("screenshots/you-large-font-splitphone-light.png")
        assertEveryWordWhole()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Destinations and cafés"))
        compose.waitForIdle()
        assertEveryWordWhole()
    }

    @Test
    fun bookmarksOverviewCollectionRowsKeepEveryWordWholeAtLargeFontOnSplitScreen() {
        val pk = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
        val collection =
            OwnList(
                uri = "pubky://$pk/pub/pubky.app/lists/col-1",
                kept = Kept.Private,
                name = "Bakeries",
                items = listOf("https://www.openstreetmap.org/node/1"),
                description = "Destinations and cafés",
                coverImage = "pubky://$pk/pub/pubky.app/files/cover-1",
            )
        show(fontScale = 2f) {
            SavedScreen(
                state =
                    SavedScreenState(
                        places = listOf(SavedRow("https://www.openstreetmap.org/node/1", "Bakery", Kept.Private)),
                        lists = listOf(collection),
                        signedIn = true,
                    ),
                onOpen = { _, _ -> },
                onBack = {},
            )
        }
        compose.onRoot().captureRoboImage("screenshots/write-saved-collections-large-font-splitphone-light.png")
        assertEveryWordWhole()
    }

    @Test
    fun accountSettingsRowKeepsEveryWordWholeWhenSignedInAtLargeFontOnSplitScreen() {
        val pk = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
        val user = AccountUser(pk, "Christopher")
        val cached = CachedAccount(pk, "Christopher", null, emptyList(), emptyList())
        show(fontScale = 2f) {
            SettingsScreen(
                appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
                settings = AppSettings(),
                onOpenServers = {},
                onOpenStoredOnline = {},
                onOpenOpenIn = {},
                onThemeChange = {},
                onOpenLicences = {},
                onBack = {},
                account = AccountState.SignedIn(user, cached, Connection.Online),
                onOpenAccount = {},
            )
        }
        compose.onRoot().captureRoboImage("screenshots/settings-signed-in-large-font-splitphone-light.png")
        assertEveryWordWhole()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun youSignedInRowKeepsChevronBesideTextAtNormalFont() {
        val pk = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
        val user = AccountUser(pk, "Ada Lovelace")
        val cached = CachedAccount(pk, "Ada Lovelace", null, emptyList(), emptyList())
        show(fontScale = 1f) {
            YouScreen(
                state =
                    youUiState(
                        account = AccountState.SignedIn(user, cached, Connection.Online),
                        own = OwnData(viewer = pk, known = true),
                        placeLabel = { it },
                        settings = AppSettings(),
                    ),
                onBack = {},
                onOpenSettings = {},
                onOpenAccount = {},
            )
        }
        val row = compose.onNodeWithText("Ada Lovelace")
        val rowBounds = row.getUnclippedBoundsInRoot()
        val idBounds = compose.onNodeWithText("8pin…5ewo", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "the chevron (24 dp) sits beside the profile summary: row $rowBounds, id $idBounds",
            rowBounds.right - idBounds.right >= 24.dp,
        )
        assertTrue("no line under the text for the chevron", rowBounds.bottom - idBounds.bottom < 16.dp)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun accountSettingsRowKeepsChevronBesideTextAtNormalFont() {
        val pk = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
        val user = AccountUser(pk, "Ada Lovelace")
        val cached = CachedAccount(pk, "Ada Lovelace", null, emptyList(), emptyList())
        show(fontScale = 1f) {
            SettingsScreen(
                appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
                settings = AppSettings(),
                onOpenServers = {},
                onOpenStoredOnline = {},
                onOpenOpenIn = {},
                onThemeChange = {},
                onOpenLicences = {},
                onBack = {},
                account = AccountState.SignedIn(user, cached, Connection.Online),
                onOpenAccount = {},
            )
        }
        val row = compose.onNodeWithText("Ada Lovelace")
        val rowBounds = row.getUnclippedBoundsInRoot()
        val idBounds = compose.onNodeWithText("8pin…5ewo", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "the chevron (24 dp) sits beside Settings' account summary: row $rowBounds, id $idBounds",
            rowBounds.right - idBounds.right >= 24.dp,
        )
        assertTrue("no line under the text for the chevron", rowBounds.bottom - idBounds.bottom < 16.dp)
    }

    @Test
    fun youSignedOutProfileRowWithLongNoticeMovesChevronUnderAndKeepsWordsWhole() {
        val notice = "Authentication incomplete."
        show(fontScale = 2f) {
            YouScreen(
                state =
                    youUiState(
                        account = AccountState.SignedOut(notice = notice),
                        own = OwnData(),
                        placeLabel = { it },
                        settings = AppSettings(),
                    ),
                onBack = {},
                onOpenSettings = {},
                onOpenAccount = {},
            )
        }
        assertEveryWordWhole()
        val row = compose.onNodeWithText("Sign in")
        val rowBounds = row.getUnclippedBoundsInRoot()
        val noticeBounds = compose.onNodeWithText(notice, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "chevron sits under the supporting block when notice needs the full width: row $rowBounds, notice $noticeBounds",
            rowBounds.bottom - noticeBounds.bottom >= 24.dp,
        )
    }

    @Test
    fun youSignedInProfileRowWithShortNameChecksMonospaceIdAlone() {
        val pk = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
        val user = AccountUser(pk, "Ada")
        val cached = CachedAccount(pk, "Ada", null, emptyList(), emptyList())
        show(fontScale = 2f) {
            YouScreen(
                state =
                    youUiState(
                        account = AccountState.SignedIn(user, cached, Connection.Online),
                        own = OwnData(viewer = pk, known = true),
                        placeLabel = { it },
                        settings = AppSettings(),
                    ),
                onBack = {},
                onOpenSettings = {},
                onOpenAccount = {},
            )
        }
        assertEveryWordWhole()
        val row = compose.onNodeWithText("Ada")
        val rowBounds = row.getUnclippedBoundsInRoot()
        val idBounds = compose.onNodeWithText("8pin…5ewo", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "chevron sits under monospace ID when no note is shown: row $rowBounds, id $idBounds",
            rowBounds.bottom - idBounds.bottom >= 24.dp,
        )
    }

    @Test
    fun listRowMeasuresSupportingMonospaceTexts() {
        val id = "8pin…5ewo"
        show(fontScale = 2f) {
            ListRow(
                title = "Ada",
                summary = null,
                end = RowEnd.Page,
                leading = { Box(Modifier.size(48.dp)) },
                leadingWidth = 48.dp,
                supporting = { Text(id, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) },
                supportingMonospaceTexts = listOf(id),
                onClick = {},
            )
        }
        assertEveryWordWhole()
        val rowBounds = compose.onNodeWithText("Ada").getUnclippedBoundsInRoot()
        val idBounds = compose.onNodeWithText(id, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "supportingMonospaceTexts stacks chevron under monospace ID: row $rowBounds, id $idBounds",
            rowBounds.bottom - idBounds.bottom >= 24.dp,
        )
    }

    @Test
    fun bookmarksCollectionRowWithCoverAndLongDescriptionMovesChevronUnder() {
        val pk = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
        val description = "Destinations and cafés"
        val collection =
            OwnList(
                uri = "pubky://$pk/pub/pubky.app/lists/col-1",
                kept = Kept.Private,
                name = "Bakeries",
                items = listOf("https://www.openstreetmap.org/node/1", "https://www.openstreetmap.org/node/2"),
                description = description,
                coverImage = "pubky://$pk/pub/pubky.app/files/cover-1",
            )
        show(fontScale = 2f) {
            SavedScreen(
                state =
                    SavedScreenState(
                        places = listOf(SavedRow("https://www.openstreetmap.org/node/1", "Bakery", Kept.Private)),
                        lists = listOf(collection),
                        signedIn = true,
                    ),
                onOpen = { _, _ -> },
                onBack = {},
            )
        }
        assertEveryWordWhole()
        compose.onNodeWithText(description, useUnmergedTree = true).assertIsDisplayed()
        val rowBounds = compose.onNodeWithText("Bakeries").getUnclippedBoundsInRoot()
        val factsBounds = compose.onNodeWithText("2 places", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "chevron sits under collection facts: row $rowBounds, facts $factsBounds",
            rowBounds.bottom - factsBounds.bottom >= 24.dp,
        )
    }

    @Test
    fun youCollectionRowWithCoverAndLongDescriptionMovesChevronUnder() {
        val pk = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
        val description = "Destinations and cafés"
        val collection =
            OwnList(
                uri = "pubky://$pk/pub/pubky.app/lists/col-1",
                kept = Kept.Private,
                name = "Bakeries",
                items = listOf("https://www.openstreetmap.org/node/1"),
                description = description,
                coverImage = "pubky://$pk/pub/pubky.app/files/cover-1",
            )
        val user = AccountUser(pk, "Ada")
        val cached = CachedAccount(pk, "Ada", null, emptyList(), emptyList())
        show(fontScale = 2f) {
            YouScreen(
                state =
                    youUiState(
                        account = AccountState.SignedIn(user, cached, Connection.Online),
                        own = OwnData(viewer = pk, known = true, lists = listOf(collection)),
                        placeLabel = { it },
                        settings = AppSettings(),
                    ),
                onBack = {},
                onOpenSettings = {},
                onOpenAccount = {},
                onOpenCollection = {},
            )
        }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText(description))
        compose.waitForIdle()
        assertEveryWordWhole()
        val rowBounds = compose.onNodeWithText("Bakeries").getUnclippedBoundsInRoot()
        val factsBounds = compose.onNodeWithText("1 place", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "chevron sits under collection facts on You: row $rowBounds, facts $factsBounds",
            rowBounds.bottom - factsBounds.bottom >= 24.dp,
        )
    }

    @Test
    fun listRowMeasuresLeadingWidth() {
        // An 11-letter word (~165 dp in bodyLarge at 2f) fits in 208 dp (no leading) and 168 dp
        // (24 dp icon), but not in 144 dp beside a 48 dp avatar/thumbnail and 24 dp chevron.
        val title = "Collections"
        show(fontScale = 2f) {
            ListRow(
                title = title,
                summary = "Short",
                end = RowEnd.Page,
                leading = { Box(Modifier.size(48.dp)) },
                leadingWidth = 48.dp,
                onClick = {},
            )
        }
        assertEveryWordWhole()
        val sizedRow = compose.onNodeWithText(title).getUnclippedBoundsInRoot()
        val sizedSummary = compose.onNodeWithText("Short", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "leadingWidth = 48.dp moves chevron under when word exceeds 144 dp: row $sizedRow, summary $sizedSummary",
            sizedRow.bottom - sizedSummary.bottom >= 24.dp,
        )
    }

    @Test
    fun listRowUnmeasuredLeadingKeepsEndBeside() {
        show(fontScale = 2f) {
            ListRow(
                title = "Collections",
                summary = "Short",
                end = RowEnd.Page,
                leading = { Box(Modifier.size(48.dp)) },
                onClick = {},
            )
        }
        val unsizedRow = compose.onNodeWithText("Collections").getUnclippedBoundsInRoot()
        val unsizedSummary = compose.onNodeWithText("Short", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "leading without leadingWidth keeps end beside: row $unsizedRow, summary $unsizedSummary",
            unsizedRow.bottom - unsizedSummary.bottom < 16.dp,
        )
    }

    @Test
    fun listRowMovesChevronUnderInRtl() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                PubkyMapsTheme {
                    ListRow(
                        title = "Collections",
                        summary = null,
                        end = RowEnd.Page,
                        leading = { Box(Modifier.size(48.dp)) },
                        leadingWidth = 48.dp,
                        supporting = { Text("Destinations nearby") },
                        supportingTexts = listOf("Destinations nearby"),
                        onClick = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        assertEveryWordWhole()
        val rtlRow = compose.onNodeWithText("Collections").getUnclippedBoundsInRoot()
        val rtlText = compose.onNodeWithText("Destinations nearby", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "RTL row moves chevron below supporting text: row $rtlRow, text $rtlText",
            rtlRow.bottom - rtlText.bottom >= 24.dp,
        )
    }

    @Test
    fun serviceRowWithSynonymBadgeKeepsEveryWordWholeAtLargeFontOnSplitScreen() {
        show(fontScale = 2f) {
            ServersScreen(
                settings = AppSettings(),
                onOpenService = {},
                onBack = {},
            )
        }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Places"))
        compose.waitForIdle()
        assertEveryWordWhole()
    }
}
