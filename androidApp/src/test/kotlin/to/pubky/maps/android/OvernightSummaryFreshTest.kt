package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.OVERNIGHT_QUERY
import to.pubky.maps.search.OvernightBottomCardPager
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchReach
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * The Overnight card's price line follows the row's facts: a place whose `amenity` list names it a charger first
 * has no price line, and when newer facts name it a car park first (`parking;charging_station`) the line comes,
 * though the row is still a charger, still a place to stay and its details are the same.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class OvernightSummaryFreshTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val osm = OsmId(OsmType.Node, 502L)

    // The card's details stay the same object: only the facts' order of amenities changes.
    private val details = OsmDetails.from(mapOf("fee" to "no", "motorhome" to "yes"))

    private fun spot(amenity: String) =
        SearchResult(
            place =
                PlaceRef(
                    uri = osm.url,
                    name = "Parkplatz Seeufer",
                    point = GeoPoint(47.05, 8.31),
                    osm = osm,
                    source = PlaceSource.Map,
                    category = "Car park",
                    facts = mapOf("amenity" to amenity, "motorhome" to "yes", "fee" to "no"),
                ),
            kind = PlaceKind.Parking,
            osmDetails = details,
        )

    private var result by mutableStateOf(spot("charging_station;parking"))

    @Test
    fun thePriceLineComesWhenNewerFactsNameTheChargerACarParkFirst() {
        compose.setContent {
            PubkyMapsTheme {
                OvernightBottomCardPager(
                    state =
                        SearchState(
                            mode = SearchMode.Results,
                            query = OVERNIGHT_QUERY,
                            resultsQuery = OVERNIGHT_QUERY,
                            overnightView = true,
                            listsStaySpots = true,
                            results = listOf(result),
                            photon = SourceState.Answered,
                            pinakes = SourceState.Answered,
                        ),
                    userLocation = null,
                    now = null,
                    reach = SearchReach.Online,
                    extrasByUri = emptyMap(),
                    onFocusSpot = {},
                    onOpenSpot = {},
                    onDirections = {},
                    onClearFilters = {},
                    onSearchThisArea = null,
                )
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithText("Free", useUnmergedTree = true).assertCountEquals(0)

        compose.runOnUiThread { result = spot("parking;charging_station") }
        compose.waitForIdle()
        compose.onAllNodesWithText("Free", useUnmergedTree = true).assertCountEquals(1)
    }
}
