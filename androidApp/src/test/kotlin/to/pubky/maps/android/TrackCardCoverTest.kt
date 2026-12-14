package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.AreaPickerUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * While a track's card shows, the map screen reports how high the card and the controls over it
 * cover the map, as laid out: at a large font the card is taller, and the track's fit (TrackLineTest)
 * leaves its end above the card instead of under it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class TrackCardCoverTest {
    @get:Rule
    val compose = createComposeRule()

    private val hike =
        OpenTrack(
            track = Track("Uetliberg", listOf(listOf(GeoPoint(47.3779, 8.5403), GeoPoint(47.3497, 8.4914)))),
            title = "Uetliberg",
            openedAt = 1,
        )

    private var cover: Dp? = null
    private var cardShown by mutableStateOf(true)
    private var fontScale by mutableStateOf(1f)
    private var pickingArea by mutableStateOf(false)

    private fun show() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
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
                        track = if (cardShown) trackSlot(hike) else null,
                        areaPicker = if (pickingArea) AreaPickerUi(fits = true) else null,
                        onCardCover = { cover = it },
                    ) { Box(Modifier.fillMaxSize()) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun myLocationTop() = compose.onNodeWithContentDescription("Show my location").getUnclippedBoundsInRoot().top

    @Test
    fun theCoverRunsFromMyLocationToTheBottomEdge() {
        show()
        val measured = checkNotNull(cover)
        assertEquals(915f - myLocationTop().value, measured.value, 1f)
        // The sheet at its lowest stop, my location and the credits riding on it: under what the fit
        // takes before the sheet is laid out.
        assertTrue("cover $measured", measured in 150.dp..240.dp)
    }

    @Test
    fun aLargeFontCoversMore() {
        show()
        val usual = checkNotNull(cover)
        fontScale = 2f
        compose.waitForIdle()
        val large = checkNotNull(cover)
        // From the top of what rides on the sheet: the credits chip, taller than my location at this size.
        assertTrue("cover $large", large.value >= 915f - myLocationTop().value - 1f)
        // The sheet's lines and the credits chip grow; the chip shares its line with My location.
        assertTrue("cover $usual at 100 %, $large at 200 %", large > usual + 40.dp)
    }

    @Test
    fun noCardNoCover() {
        show()
        checkNotNull(cover)
        cardShown = false
        compose.waitForIdle()
        assertNull(cover)
    }

    /** The area picker takes the map (as guidance does): no card shows, so none covers it. */
    @Test
    fun noCoverWhileTheAreaPickerTakesTheMap() {
        show()
        checkNotNull(cover)
        pickingArea = true
        compose.waitForIdle()
        assertNull(cover)
    }
}
