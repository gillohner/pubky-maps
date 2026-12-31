package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.CardEvent
import to.pubky.maps.place.EventStatus
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceHeader
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePart
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchRanking
import to.pubky.maps.search.parsePinakes
import to.pubky.maps.ui.PubkyMapsTheme
import kotlin.time.Instant

/**
 * An event opened from search shows its time in the place header while its card loads and if the
 * card read fails, keeps its header height steady when the card arrives, and updates to cancelled
 * or card-specific states once the card loads.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaceEventLoadingTest {
    @get:Rule
    val compose = createComposeRule()

    private val eventUri = "https://www.meetup.com/bitcoin-meetup-switzerland/events/frxnbvykccbjb/"

    private val searchJson =
        """
        {
          "items": [
            {
              "id": "e1",
              "uri": "$eventUri",
              "type": "Event",
              "type_path": ["Thing", "Event"],
              "name": "Bitcoin Meetup Zürich",
              "site": "Meetup",
              "point": { "lat": 47.376877, "lon": 8.538444 },
              "start": "2027-01-06T18:00:00Z",
              "end": "2027-01-06T21:00:00Z",
              "collections": 0
            }
          ]
        }
        """.trimIndent()

    private val zurichArea = SearchArea(centre = GeoPoint(47.3769, 8.5384), zoom = 14.0, halfDiagonalMeters = 2_000.0)

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2027-01-05"), LocalTime(12, 0)),
            nowMillis = Instant.parse("2027-01-05T11:00:00Z").toEpochMilliseconds(),
            timeZone = TimeZone.UTC,
            language = "en",
            distance = "850 m",
        )

    private val actions =
        PlacePageActions(onClose = {}, onShare = null, openIn = emptyList(), onOpenIn = {}, onOpenLink = {}, onLoadMorePosts = {})

    private fun rankedEventPlace() =
        SearchRanking
            .rank("events", zurichArea, emptyList(), parsePinakes(searchJson))
            .single()
            .place

    @Test
    fun eventHeaderShowsSearchTimeWhileLoadingAndWhenCardFailsAndUpdatesWhenCardArrives() {
        val place = rankedEventPlace()
        var shown by mutableStateOf(PlacePageState(place = place, loading = setOf(PlacePart.Card)))

        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                PubkyMapsTheme {
                    Box(Modifier.testTag("header")) {
                        PlaceHeader(shown, context, actions)
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Tomorrow, 19:00–22:00\u00A0· 850\u00A0m").assertExists()
        val loadingBounds = compose.onNodeWithTag("header").getUnclippedBoundsInRoot()
        val loadingHeight = loadingBounds.bottom - loadingBounds.top

        // If the card read fails (offline / Pinakes down), the event time stays visible.
        shown = PlacePageState(place = place, loading = emptySet(), failed = setOf(PlacePart.Card))
        compose.waitForIdle()
        compose.onNodeWithText("Tomorrow, 19:00–22:00\u00A0· 850\u00A0m").assertExists()

        // When a matching scheduled card arrives, the header height stays identical (no sheet stop jump).
        val scheduledCard =
            PlaceCardInfo(
                id = "e1",
                uri = eventUri,
                name = "Bitcoin Meetup Zürich",
                type = "Event",
                category = null,
                address = null,
                lat = 47.376877,
                lon = 8.538444,
                description = null,
                image = null,
                credits = emptyList(),
                attribution = null,
                alsoOn = emptyList(),
                refs = listOf(eventUri),
                collections = 0,
                facts = emptyMap(),
                typePath = listOf("Thing", "Event"),
                event =
                    CardEvent(
                        startMillis = Instant.parse("2027-01-06T18:00:00Z").toEpochMilliseconds(),
                        endMillis = Instant.parse("2027-01-06T21:00:00Z").toEpochMilliseconds(),
                        zone = "Europe/Zurich",
                    ),
            )
        shown = PlacePageState(place = place, card = scheduledCard, loading = emptySet())
        compose.waitForIdle()
        val loadedBounds = compose.onNodeWithTag("header").getUnclippedBoundsInRoot()
        assertEquals(loadingHeight, loadedBounds.bottom - loadedBounds.top)

        // When the card says the event was cancelled, the card overrides the search time.
        shown =
            PlacePageState(
                place = place,
                card = scheduledCard.copy(event = scheduledCard.event!!.copy(status = EventStatus.Cancelled)),
                loading = emptySet(),
            )
        compose.waitForIdle()
        compose.onNodeWithText("Cancelled\u00A0· Tomorrow, 19:00–22:00\u00A0· 850\u00A0m").assertExists()
    }

    @Test
    fun eventHeaderUsesSearchCardsTimeZoneBeforeCardArrives() {
        val nySearchJson =
            """
            {
              "items": [
                {
                  "id": "e2",
                  "uri": "$eventUri",
                  "type": "Event",
                  "type_path": ["Thing", "Event"],
                  "name": "New York Talk",
                  "site": "Luma",
                  "point": { "lat": 47.376877, "lon": 8.538444 },
                  "start": "2027-01-06T18:00:00Z",
                  "end": "2027-01-06T21:00:00Z",
                  "tz": "America/New_York",
                  "collections": 0
                }
              ]
            }
            """.trimIndent()
        val nyPlace =
            SearchRanking
                .rank("events", zurichArea, emptyList(), parsePinakes(nySearchJson))
                .single()
                .place
        compose.setContent {
            PubkyMapsTheme {
                PlaceHeader(PlacePageState(place = nyPlace, loading = setOf(PlacePart.Card)), context, actions)
            }
        }
        compose.waitForIdle()
        // 18:00Z–21:00Z in America/New_York (EST = UTC-5) is 13:00–16:00, not Zürich 19:00–22:00.
        compose.onNodeWithText("Tomorrow, 13:00–16:00\u00A0· 850\u00A0m").assertExists()
    }
}
