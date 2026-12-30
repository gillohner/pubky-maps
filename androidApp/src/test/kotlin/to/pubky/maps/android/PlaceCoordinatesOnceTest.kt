package to.pubky.maps.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkProvider
import to.pubky.maps.map.waypointPlace
import to.pubky.maps.place.PlaceHeader
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.tracks.Waypoint
import to.pubky.maps.ui.PubkyMapsTheme

/** A point with no address (a GPX waypoint, a link's point) shows its coordinates once: in Details, where a tap copies them. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class PlaceCoordinatesOnceTest {
    @get:Rule
    val compose = createComposeRule()

    private val actions =
        PlacePageActions(onClose = {}, onShare = null, openIn = emptyList(), onOpenIn = {}, onOpenLink = {}, onLoadMorePosts = {})

    private fun show(provider: LinkProvider?) {
        val context =
            PlacePageContext(
                now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
                nowMillis = 1_795_608_000_000,
                timeZone = TimeZone.UTC,
                language = "en",
                distance = "850 m",
                provider = provider,
            )
        val page = PlacePageState(waypointPlace(Waypoint("Uto Kulm", GeoPoint(47.3497, 8.4914), null)), loading = emptySet())
        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PlaceHeader(page, context, actions)
                    PlaceSections(page, context, actions)
                }
            }
        }
    }

    @Test
    fun aWaypointsCoordinatesShowOnlyUnderDetails() {
        show(provider = null)
        compose.onNodeWithText("Details").assertExists()
        compose.onAllNodesWithText("47.3497, 8.4914", substring = true).assertCountEquals(1)
    }

    @Test
    fun aLinksPointSaysWhereTheLinkCameFromWithoutItsCoordinates() {
        show(provider = LinkProvider.Google)
        compose.onNodeWithText("From a Google Maps link").assertExists()
        compose.onAllNodesWithText("47.3497, 8.4914", substring = true).assertCountEquals(1)
    }

    @Test
    fun anUnfollowedShortLinkSaysItNeedsAConnection() {
        val context =
            PlacePageContext(
                now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
                nowMillis = 1_795_608_000_000,
                timeZone = TimeZone.UTC,
                language = "en",
                distance = null,
                provider = LinkProvider.Google,
            )
        val page =
            PlacePageState(
                PlaceRef(
                    uri = "https://maps.app.goo.gl/AbCdEf123",
                    name = "Zürich Hauptbahnhof",
                    point = null,
                    osm = null,
                    source = PlaceSource.LinkText,
                    offline = true,
                    shortLinkUnfollowed = true,
                ),
                loading = emptySet(),
            )
        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PlaceHeader(page, context, actions)
                    PlaceSections(page, context, actions)
                }
            }
        }
        compose.onNodeWithText("Short links need a connection").assertExists()
    }
}
