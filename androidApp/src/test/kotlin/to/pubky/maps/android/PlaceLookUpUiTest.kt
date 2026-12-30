package to.pubky.maps.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.AppTheme
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.LookUpSite
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.AlsoOnLink
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlacePart
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.settings.OpenInAppsScreen

/**
 * UI behaviour tests for the place page's "Look it up on" section and its switches in
 * Settings → Open in other apps.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaceLookUpUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val context =
        PlacePageContext(
            now = LocalDateTime(2026, 12, 26, 12, 0),
            nowMillis = 1_798_286_400_000L,
            timeZone = TimeZone.of("Europe/Zurich"),
            language = "en",
            distance = "240 m",
        )

    private fun hotelPage(
        alsoOn: List<AlsoOnLink> = emptyList(),
        facts: Map<String, String> = emptyMap(),
        loading: Set<PlacePart> = emptySet(),
    ) = PlacePageState(
        place =
            PlaceRef(
                uri = "https://www.openstreetmap.org/node/501",
                name = "Hotel Schweizerhof",
                point = GeoPoint(47.0544, 8.3106),
                osm = OsmId(OsmType.Node, 501),
                source = PlaceSource.Pinakes,
                address = "Schweizerhofquai 3, 6002 Luzern",
                category = "Hotel",
            ),
        card =
            if (PlacePart.Card in loading) {
                null
            } else {
                PlaceCardInfo(
                    id = "hotel-1",
                    uri = "https://www.openstreetmap.org/node/501",
                    name = "Hotel Schweizerhof",
                    type = "Hotel",
                    category = "tourism/hotel",
                    address = "Schweizerhofquai 3, 6002 Luzern",
                    lat = 47.0544,
                    lon = 8.3106,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = "© OpenStreetMap contributors (ODbL)",
                    alsoOn = alsoOn,
                    refs = listOf("https://www.openstreetmap.org/node/501"),
                    collections = 0,
                    facts = facts,
                )
            },
        loading = loading,
    )

    @Test
    fun hotelShowsSearchLinksWhenNoExactLinkExistsAndOpensUrlsOnTap() {
        val opened = mutableListOf<String>()
        compose.setContent {
            AppTheme(AppSettings(), onDarkChange = {}) {
                PlacePanel(
                    page = hotelPage(),
                    context = context,
                    actions =
                        PlacePageActions(
                            onClose = {},
                            onShare = {},
                            openIn = emptyList(),
                            onOpenIn = {},
                            onOpenLink = { opened += it },
                            onLoadMorePosts = {},
                        ),
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Look it up on"))
        compose.onNodeWithText("Search on Booking.com").performScrollTo().performClick()
        compose.onNodeWithText("Search on Tripadvisor").performScrollTo().performClick()
        compose.onNodeWithText("Search on Google Maps").performScrollTo().performClick()

        assertEquals(
            listOf(
                "https://www.booking.com/searchresults.html?ss=Hotel+Schweizerhof+Luzern",
                "https://www.tripadvisor.com/Search?q=Hotel+Schweizerhof+Luzern",
                "https://www.google.com/maps/search/?api=1&query=Hotel+Schweizerhof+Luzern",
            ),
            opened,
        )
    }

    @Test
    fun exactAlsoOnLinksShowAsSiteNamesAndAreNotDuplicatedInAlsoOn() {
        val opened = mutableListOf<String>()
        compose.setContent {
            AppTheme(AppSettings(), onDarkChange = {}) {
                PlacePanel(
                    page =
                        hotelPage(
                            alsoOn =
                                listOf(
                                    AlsoOnLink("Google Maps", "https://www.google.com/maps?cid=42", derived = true),
                                    AlsoOnLink("Wikidata", "https://www.wikidata.org/wiki/Q42", derived = true),
                                ),
                            facts = mapOf("contact:tripadvisor" to "https://www.tripadvisor.com/Hotel_Review-d42"),
                        ),
                    context = context,
                    actions =
                        PlacePageActions(
                            onClose = {},
                            onShare = {},
                            openIn = emptyList(),
                            onOpenIn = {},
                            onOpenLink = { opened += it },
                            onLoadMorePosts = {},
                        ),
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Look it up on"))
        compose.onNodeWithText("Search on Booking.com").assertExists()
        compose.onNodeWithText("Tripadvisor").performScrollTo().performClick()
        compose.onNodeWithText("Google Maps").performScrollTo().performClick()
        compose.onNodeWithText("Wikidata").assertExists()
        compose.onNodeWithText("Search on Tripadvisor").assertDoesNotExist()
        compose.onNodeWithText("Search on Google Maps").assertDoesNotExist()

        assertEquals(
            listOf(
                "https://www.tripadvisor.com/Hotel_Review-d42",
                "https://www.google.com/maps?cid=42",
            ),
            opened,
        )
    }

    @Test
    fun waitingCardDoesNotShowLookUpSectionUntilResolved() {
        compose.setContent {
            AppTheme(AppSettings(), onDarkChange = {}) {
                PlacePanel(
                    page = hotelPage(loading = setOf(PlacePart.Card)),
                    context = context,
                    actions =
                        PlacePageActions(
                            onClose = {},
                            onShare = {},
                            openIn = emptyList(),
                            onOpenIn = {},
                            onOpenLink = {},
                            onLoadMorePosts = {},
                        ),
                )
            }
        }
        compose.onNodeWithText("Look it up on").assertDoesNotExist()
    }

    @Test
    fun disabledSitesAreHiddenFromLookUpSection() {
        compose.setContent {
            AppTheme(AppSettings(), onDarkChange = {}) {
                PlacePanel(
                    page =
                        hotelPage(
                            alsoOn = listOf(AlsoOnLink("Google Maps", "https://www.google.com/maps?cid=42", derived = true)),
                        ),
                    context = context,
                    actions =
                        PlacePageActions(
                            onClose = {},
                            onShare = {},
                            openIn = emptyList(),
                            onOpenIn = {},
                            onOpenLink = {},
                            onLoadMorePosts = {},
                            lookUpSites = setOf(LookUpSite.BookingCom),
                        ),
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Look it up on"))
        compose.onNodeWithText("Search on Booking.com").assertExists()
        compose.onNodeWithText("Search on Tripadvisor").assertDoesNotExist()
        compose.onNodeWithText("Google Maps").assertDoesNotExist()
        compose.onNodeWithText("Search on Google Maps").assertDoesNotExist()
    }

    @Test
    fun restaurantShowsTripadvisorAndGoogleMapsWithoutBooking() {
        val restaurant =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/317024417",
                        name = "Antica Roma",
                        point = GeoPoint(47.3722, 8.5446),
                        osm = OsmId(OsmType.Node, 317024417),
                        source = PlaceSource.Pinakes,
                        address = "Napfgasse 4, 8001 Zürich",
                        category = "Restaurant",
                    ),
                card =
                    PlaceCardInfo(
                        id = "antica",
                        uri = "https://www.openstreetmap.org/node/317024417",
                        name = "Antica Roma",
                        type = "Restaurant",
                        category = "amenity/restaurant",
                        address = "Napfgasse 4, 8001 Zürich",
                        lat = 47.3722,
                        lon = 8.5446,
                        description = null,
                        image = null,
                        credits = emptyList(),
                        attribution = "© OpenStreetMap contributors (ODbL)",
                        alsoOn = emptyList(),
                        refs = listOf("https://www.openstreetmap.org/node/317024417"),
                        collections = 0,
                        facts = emptyMap(),
                    ),
                loading = emptySet(),
            )
        compose.setContent {
            AppTheme(AppSettings(), onDarkChange = {}) {
                PlacePanel(
                    page = restaurant,
                    context = context,
                    actions =
                        PlacePageActions(
                            onClose = {},
                            onShare = {},
                            openIn = emptyList(),
                            onOpenIn = {},
                            onOpenLink = {},
                            onLoadMorePosts = {},
                        ),
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Look it up on"))
        compose.onNodeWithText("Search on Tripadvisor").assertExists()
        compose.onNodeWithText("Search on Google Maps").assertExists()
        compose.onNodeWithText("Search on Booking.com").assertDoesNotExist()
        compose.onNodeWithText("Booking.com").assertDoesNotExist()
    }

    @Test
    fun openInOtherAppsScreenTogglesLookUpSites() {
        var settings by mutableStateOf(AppSettings())
        compose.setContent {
            AppTheme(settings, onDarkChange = {}) {
                OpenInAppsScreen(
                    settings = settings,
                    onUpdate = { transform -> settings = transform(settings) },
                    onBack = {},
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Booking.com"))
        compose.onNodeWithText("Booking.com").performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Tripadvisor"))
        compose.onNodeWithText("Tripadvisor").performClick()
        val lookUpGoogle = hasText("Hotels, food and sights: opens the place page or searches Google Maps.")
        compose.onNode(hasScrollAction()).performScrollToNode(lookUpGoogle)
        compose.onNode(lookUpGoogle).performScrollTo().performClick()
        assertEquals(false, settings.isLookUpEnabled(LookUpSite.BookingCom))
        assertEquals(false, settings.isLookUpEnabled(LookUpSite.Tripadvisor))
        assertEquals(false, settings.isLookUpEnabled(LookUpSite.GoogleMaps))
        assertEquals(true, settings.isOpenInEnabled(to.pubky.maps.config.OpenInApp.GoogleMaps))
    }
}
