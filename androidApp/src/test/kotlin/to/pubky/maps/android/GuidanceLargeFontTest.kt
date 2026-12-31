package to.pubky.maps.android

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.GuidanceBanner
import to.pubky.maps.routing.GuidanceBar
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteProgress
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStep
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.Turn
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * At twice the font size the banner's turn arrow grows with the distance beside it (40 dp at the
 * normal size, as large as the words at 200 %). End is a word without an icon, shown whole at every
 * font size: beside the time left where both fit on one line, else under it.
 *
 * The arrow has no semantics of its own, so it is measured as the room before the distance: the
 * banner's padding and gap (16 dp each).
 */
@RunWith(RobolectricTestRunner::class)
// Real text measuring: the default graphics give every font size about the same width.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class GuidanceLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private val hb = GeoPoint(47.3779, 8.5403)
    private val kunsthaus = GeoPoint(47.3702, 8.5486)
    private val route =
        Route(
            listOf(hb, kunsthaus),
            seconds = 289.0,
            meters = 1401.0,
            steps =
                listOf(
                    RouteStep("Drive north.", Turn.Depart, 35.0, hb, 0),
                    RouteStep("Turn left onto Rudolf-Brun-Brücke.", Turn.Left, 329.0, hb, 1),
                    RouteStep("Your destination is on the right.", Turn.Arrive, 0.0, kunsthaus, 1),
                ),
        )
    private val onTheWay = RouteProgress(0, 530.0, 3.0, false, false, 1, 150.0, 870.0, 180.0, 180.0)

    private fun guiding(fontScale: Float) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                PubkyMapsTheme(darkTheme = false) {
                    val ui =
                        GuidanceUi(
                            Directions(
                                "osm:node/1",
                                kunsthaus,
                                TravelMode.Car,
                                hb,
                                RouteStatus.Found(route, "https://v.test"),
                                guiding = true,
                                progress = onTheWay,
                            ),
                            placeName = "Kunsthaus Zürich",
                            arrival = "12:03",
                            // The user moved the map: Re-centre shows.
                            following = false,
                            onRecenter = {},
                            onRouteAgain = {},
                            onEnd = {},
                        )
                    Column {
                        GuidanceBanner(ui)
                        GuidanceBar(ui)
                    }
                }
            }
        }
    }

    /** The turn arrow's width: the distance starts after the banner's 16 dp padding, the arrow and a 16 dp gap. */
    private fun turnIcon(): Dp = compose.onNodeWithText("150 m").getUnclippedBoundsInRoot().left - 32.dp

    /** How far End's word starts inside its button: a button's 24 dp padding when it has no icon. */
    private fun endsWordInset(): Dp {
        val button = compose.onNodeWithText("End").getUnclippedBoundsInRoot()
        val word = compose.onNodeWithText("End", useUnmergedTree = true).getUnclippedBoundsInRoot()
        return word.left - button.left
    }

    @Test
    fun atTheNormalFontSizeTheTurnArrowKeepsItsSize() {
        guiding(fontScale = 1f)
        assertEquals(40f, turnIcon().value, 0.5f)
    }

    @Test
    fun atTwiceTheFontSizeTheTurnArrowGrowsWithTheDistance() {
        guiding(fontScale = 2f)
        // 24 sp is drawn 36 dp tall at 200 %: the arrow grows by the same 1.5.
        assertEquals(60f, turnIcon().value, 1f)
    }

    @Test
    fun endIsAWordWithoutAnIconAtEveryFontSize() {
        guiding(fontScale = 1f)
        assertEquals(24f, endsWordInset().value, 0.5f)
    }

    @Test
    fun atTwiceTheFontSizeEndIsShownWholeUnderOrBesideTheTimeLeft() {
        guiding(fontScale = 2f)
        assertEquals(24f, endsWordInset().value, 0.5f)
        val end = compose.onNodeWithText("End").assertIsDisplayed().getUnclippedBoundsInRoot()
        val left = compose.onNodeWithText("3\u00A0min\u00A0· 870\u00A0m").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("End is inside the 412 dp screen: $end", end.left.value >= 0f && end.right.value <= 412f)
        assertTrue("the time left is not squeezed by End: $left, $end", left.right <= end.left || end.top >= left.bottom)
    }
}
