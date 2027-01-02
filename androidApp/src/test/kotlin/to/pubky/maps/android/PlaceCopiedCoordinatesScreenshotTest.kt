package to.pubky.maps.android

import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * The place page's coordinates row right after a tap, at 200 % font, on a phone and on a 200 dp split
 * screen, light and dark: "Copied" is drawn over the hidden coordinates, so a colour that made them
 * visible again (digits under "Copied") or a row that grew would show here, not only in the layout tests.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaceCopiedCoordinatesScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val page =
        PlacePageState(
            place =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/1",
                    name = "Opera House",
                    point = GeoPoint(52.5163, 13.3777),
                    osm = OsmId(OsmType.Node, 1),
                    source = PlaceSource.Map,
                    category = "Theatre",
                ),
            loading = emptySet(),
        )
    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = null,
            provider = null,
        )
    private val actions =
        PlacePageActions(onClose = {}, onShare = null, openIn = emptyList(), onOpenIn = {}, onOpenLink = {}, onLoadMorePosts = {})

    private fun captureCopied(
        name: String,
        widthDp: Int,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Surface(Modifier.width(widthDp.dp)) {
                        PlaceSections(page, context, actions)
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("52.5163, 13.3777").performClick()
        compose.waitForIdle()
        // The mark's 2 s timer stands still while the row is taken.
        compose.mainClock.autoAdvance = false
        // Only the row: the rest of the page changes for reasons of its own.
        compose.onNode(hasClickAction() and hasText("Copied")).captureRoboImage("screenshots/$name.png")
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun copiedLargeFontPhoneLight() = captureCopied("place-coordinates-copied-large-font-phone-light", 412)

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-mdpi")
    fun copiedLargeFontPhoneDark() = captureCopied("place-coordinates-copied-large-font-phone-dark", 412)

    @Test
    @Config(qualifiers = "w200dp-h915dp-notnight-mdpi")
    fun copiedLargeFontSplitPhoneLight() = captureCopied("place-coordinates-copied-large-font-splitphone-light", 200)

    @Test
    @Config(qualifiers = "w200dp-h915dp-night-mdpi")
    fun copiedLargeFontSplitPhoneDark() = captureCopied("place-coordinates-copied-large-font-splitphone-dark", 200)
}
