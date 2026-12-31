package to.pubky.maps.android

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.AppInfo
import to.pubky.maps.account.AccountState
import to.pubky.maps.config.AppSettings
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.offline.OfflineMap
import to.pubky.maps.offline.OfflineMapStatus
import to.pubky.maps.offline.OfflineMapsScreen
import to.pubky.maps.offline.OfflineMapsState
import to.pubky.maps.offline.regions.RegionsUi
import to.pubky.maps.settings.SettingsScreen
import to.pubky.maps.update.UpdateChannel
import to.pubky.maps.update.UpdateStatus
import to.pubky.maps.update.UpdatesUiState
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.SavedRow
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState

/**
 * The tap targets of the list pages the redesign's slice 6 changes, counted the same way on every
 * version: every node TalkBack can click (rows, switches, buttons, the bar's Back), on a window
 * tall enough that each list composes all of its rows. The fixtures are the reference screenshots'
 * (Settings signed out with 12 recent searches; Offline maps with two regions, one downloading, and
 * a custom area in each state; Bookmarks with five places and two collections).
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h4000dp-notnight-mdpi")
class ListTapTargetsTest {
    @get:Rule
    val compose = createComposeRule()

    private fun count(content: @Composable () -> Unit): Int {
        compose.setContent { content() }
        compose.waitForIdle()
        return tapTargets()
    }

    private fun tapTargets() = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes().size

    /** The badges that say where something is kept, each a text of its own. */
    private fun badges() =
        listOf("Private", "Public", "On this phone").sumOf {
            compose.onAllNodesWithText(it, useUnmergedTree = true).fetchSemanticsNodes().size
        }

    @Test
    fun settings() {
        val found =
            count {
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
                            UpdateChannel.Edge,
                            autoCheck = true,
                            status = UpdateStatus.UpToDate("0.1.0-edge.11"),
                            dialog = null,
                        ),
                    account = AccountState.SignedOut(),
                    recentSearchCount = 12,
                    offlineMaps = "2 areas on this phone",
                )
            }
        // Back; Account; Theme, Distance, Zoom buttons, My vehicle, Camera warnings, Offline maps, Open in other apps, Map data;
        // What is stored online, Show guidance on the lock screen, Clear search history;
        // Mushroom picking bans, Camera rules by country; Server lists, Experimental; Check for updates,
        // Check automatically, Licence, Source code, Open-source licences.
        assertEquals(22, found)
    }

    private val areas =
        OfflineMapsState.Ready(
            listOf(
                OfflineMap("d", "Bern", 4, OfflineMapStatus.Downloading(42), 6_300_000),
                OfflineMap("c", "Zürich", 3, OfflineMapStatus.Ready, 18_400_000),
                OfflineMap("b", "Lugano", 2, OfflineMapStatus.Paused(64), 9_100_000),
                OfflineMap("a", "Map around 46.20° N, 6.14° E", 1, OfflineMapStatus.TooLarge, 50_200_000),
            ),
        )

    @Test
    fun offlineMaps() {
        val found =
            count {
                OfflineMapsScreen(
                    areas,
                    onDownloadArea = {},
                    onResume = {},
                    onDelete = {},
                    onBack = {},
                    regions = RegionsUi(catalog = RegionFixtures.catalog, phone = RegionFixtures.some),
                )
            }
        // Each custom area is one row and one control at its end, as a region's row.
        assertEquals(EXPECTED_OFFLINE_MAPS, found)
    }

    private val places =
        listOf(
            SavedRow(
                "https://www.openstreetmap.org/node/270803095",
                "Conditorei Schober",
                Kept.Private,
                summary = "Café · Napfgasse 4, 8001 Zürich",
            ),
            SavedRow("https://maps.app.goo.gl/x1", "Lindenhof", Kept.Private, pending = true, summary = "Park · Altstadt, Zürich"),
            SavedRow("geo:47.36667,8.55", null, Kept.Phone),
            SavedRow("https://www.openstreetmap.org/node/1", "Coop", Kept.Private, point = GeoPoint(47.37586, 8.54253)),
            SavedRow("https://www.openstreetmap.org/node/2", "Coop", Kept.Phone, point = GeoPoint(47.36722, 8.54493)),
        )

    private val lists =
        listOf(
            OwnList(
                "pubky://me/pub/social/v1/posts/1",
                Kept.Public,
                "Coffee in Zürich",
                listOf("https://www.openstreetmap.org/node/270803095"),
            ),
            OwnList("phone:1", Kept.Phone, "Sunday walks", emptyList()),
        )

    @Test
    fun bookmarks() {
        val overview =
            count {
                SavedScreen(
                    SavedScreenState(places = places, lists = lists, signedIn = true),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onCreateList = { _, _, _ -> },
                    onRemoveFromList = { _, _, _ -> },
                    onDeleteList = {},
                    onUpdateList = { _, _ -> },
                    onRemoveMany = { _, onDone -> onDone(true) },
                    onAddManyToList = { _, _, onDone -> onDone(true) },
                    onCreateListWithPlaces = { _, _, _, _, onDone -> onDone(true) },
                )
            }
        val overviewBadges = badges()
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.waitForIdle()
        val bookmarked = tapTargets()
        val bookmarkedBadges = badges()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Coffee in Zürich").performClick()
        compose.waitForIdle()
        val collection = tapTargets()
        // The page's line says once where its rows are kept; a row is marked only where it differs.
        assertEquals(2, overviewBadges)
        assertEquals(3, bookmarkedBadges)
        // Back, Bookmarked places, New collection, two collections;
        // Back, Select, Filter field, Sort chip, two kind chips (Café, Park), and the five places;
        // Back, Edit collection, Delete collection, the place row and its Remove icon.
        assertEquals(5, overview)
        assertEquals(11, bookmarked)
        assertEquals(5, collection)
    }

    private companion object {
        /**
         * The bar's Back and Search regions; the two switches; each row on the phone (the regions and
         * the four areas) with the one control at its end; Update all; the continents; Custom area.
         */
        const val EXPECTED_OFFLINE_MAPS = 21
    }
}
