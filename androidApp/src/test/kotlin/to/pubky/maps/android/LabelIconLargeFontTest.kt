package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteHeader
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * A labelled button's icon grows with its label: on the route sheet at twice the font size Start's
 * arrow is 30 dp beside its 26 dp word, not 18 dp. At the normal size it keeps Material's 18 dp.
 *
 * The icon has no semantics of its own, so it is measured as the room before its word: the button's
 * start padding (24 dp for a filled button) and the 8 dp gap.
 */
@RunWith(RobolectricTestRunner::class)
// Real text layout, as the other large-font tests measure it.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class LabelIconLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private val here = GeoPoint(47.3779, 8.5403)
    private val kunsthaus = GeoPoint(47.3702, 8.5486)
    private val found = RouteStatus.Found(Route(listOf(here, kunsthaus), 289.0, 1401.0), "s")

    /** The route sheet's header for a route from the user's position, which has Start. */
    private fun header(fontScale: Float) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                PubkyMapsTheme(darkTheme = false) {
                    RouteHeader(
                        DirectionsUi(
                            Directions("osm:node/1", kunsthaus, TravelMode.Car, here, found),
                            onMode = {},
                            onStep = {},
                            onClose = {},
                            onSwap = {},
                            onRetry = {},
                            onOpenSettings = null,
                            onStart = {},
                        ),
                        placeName = "Kunsthaus",
                    )
                }
            }
        }
    }

    /** The icon of the button labelled [label]: its words start after [padding], the icon and an 8 dp gap. */
    private fun buttonIcon(
        label: String,
        padding: Dp,
    ): Dp {
        val button = compose.onNodeWithText(label).getUnclippedBoundsInRoot()
        val words = compose.onNodeWithText(label, useUnmergedTree = true).getUnclippedBoundsInRoot()
        return words.left - button.left - padding - 8.dp
    }

    @Test
    fun atTheNormalFontSizeStartsArrowKeepsMaterialsSize() {
        header(fontScale = 1f)
        assertEquals(18f, buttonIcon("Start", 24.dp).value, 0.5f)
    }

    @Test
    fun atTwiceTheFontSizeStartsArrowGrowsWithItsWord() {
        header(fontScale = 2f)
        // 18 sp is drawn 30 dp tall at 200 %, as the 14 sp label beside it grows to 26 dp.
        assertEquals(30f, buttonIcon("Start", 24.dp).value, 1f)
    }
}
