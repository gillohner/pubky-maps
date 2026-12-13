package to.pubky.maps.android

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowStatFs
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.map.AreaPickerUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.offline.mapDatabaseFile
import to.pubky.maps.offline.mapStorageFreeBytes
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * The area picker's card names the phone's free space for an area that fits in one download (also
 * while it is measured), and warns when it may be too little; the free space is read from the folder
 * of MapLibre's database.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class AreaPickerFreeSpaceTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(picker: AreaPickerUi) {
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
                    onOpenSettings = {},
                    search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                    areaPicker = picker,
                ) { Box(Modifier.fillMaxSize()) }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun anAreaThatFitsNamesTheFreeSpace() {
        show(AreaPickerUi(fits = true, freeBytes = 12_340_000_000))
        compose.onNodeWithText("12.3 GB free on this phone.").assertIsDisplayed()
    }

    @Test
    fun littleFreeSpaceIsAWarning() {
        show(AreaPickerUi(fits = true, freeBytes = 40_000_000))
        compose
            .onNodeWithText("Only 40.0 MB free on this phone, less than a download may take. Free some space first.")
            .assertIsDisplayed()
    }

    @Test
    fun aTooLargeAreaNamesNoFreeSpace() {
        show(AreaPickerUi(fits = false, freeBytes = 12_340_000_000))
        compose.onNodeWithText("free on this phone", substring = true).assertDoesNotExist()
    }

    @Test
    fun whileTheAreaIsMeasuredTheFreeSpaceStays() {
        // The map moving: the line stays, so the card and the frame keep their size during a pan.
        show(AreaPickerUi(fits = null, freeBytes = 12_340_000_000))
        compose.onNodeWithText("12.3 GB free on this phone.").assertIsDisplayed()
    }

    @Test
    fun freeSpaceNotReadYetNamesNone() {
        show(AreaPickerUi(fits = true, freeBytes = null))
        compose.onNodeWithText("free on this phone", substring = true).assertDoesNotExist()
    }

    @Test
    fun theFreeSpaceIsWhatTheMapDatabasesFolderHasForTheApp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(context.noBackupFilesDir, mapDatabaseFile(context).parentFile)
        // 4 KB blocks: 1,000 available to the app of 3,000 free.
        ShadowStatFs.registerStats(context.noBackupFilesDir, 10_000, 3_000, 1_000)
        assertEquals(4_096_000L, runBlocking { mapStorageFreeBytes(context) })
    }
}
