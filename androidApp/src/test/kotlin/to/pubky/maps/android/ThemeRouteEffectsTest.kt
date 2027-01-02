package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.map.CloseThemeWhenMapTaken
import to.pubky.maps.map.ThemeBack

/**
 * The open theme's effects on the live map ([CloseThemeWhenMapTaken], [ThemeBack]): what closes it,
 * that opening it from Search does not, and Back one step at a time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ThemeRouteEffectsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var themeOpen by mutableStateOf(false)
    private var track by mutableStateOf(false)
    private var collection by mutableStateOf(false)
    private var directions by mutableStateOf(false)
    private var guiding by mutableStateOf(false)
    private var areaPicker by mutableStateOf(false)
    private var search by mutableStateOf(false)
    private var closes = 0

    private fun show() {
        compose.setContent {
            CloseThemeWhenMapTaken(
                themeOpen = { themeOpen },
                trackOpen = track,
                collectionOpen = collection,
                directionsOpen = directions,
                guiding = guiding,
                areaPickerOpen = areaPicker,
                searchOpen = search,
                onClose = {
                    closes++
                    themeOpen = false
                },
            )
        }
        compose.waitForIdle()
    }

    @Test
    fun directionsGuidanceAreaPickerSearchTrackAndCollectionCloseTheOpenTheme() {
        show()
        val takers =
            listOf<(Boolean) -> Unit>(
                { directions = it },
                { guiding = it },
                { areaPicker = it },
                { search = it },
                { track = it },
                { collection = it },
            )
        for (take in takers) {
            themeOpen = true
            compose.waitForIdle()
            take(true)
            compose.waitForIdle()
            assertFalse(themeOpen)
            take(false)
            compose.waitForIdle()
        }
        assertEquals(takers.size, closes)
    }

    @Test
    fun openingTheThemeFromSearchKeepsItOpenWhileSearchCloses() {
        search = true
        show()
        // Search's Nature tile opens the theme; the search state reads closed a frame later.
        themeOpen = true
        compose.waitForIdle()
        search = false
        compose.waitForIdle()
        assertTrue(themeOpen)
        assertEquals(0, closes)
    }

    @Test
    fun backFromATappedItemReturnsToTheAreaForecastThenClosesTheTheme() {
        var tapped by mutableStateOf(true)
        var cleared = 0
        var closed = 0
        compose.setContent {
            ThemeBack(enabled = true, tapped = tapped, onClearTapped = {
                cleared++
                tapped = false
            }, onClose = { closed++ })
        }
        compose.waitForIdle()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, cleared)
        assertEquals(0, closed)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, cleared)
        assertEquals(1, closed)
    }
}
