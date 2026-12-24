package to.pubky.maps.android

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureScreenRoboImage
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
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapControlsUi
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapPlacesFallback
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlacePart
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSocial
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceTag
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop

private const val PHONE_LIGHT = "w412dp-h915dp-notnight-mdpi"
private const val PHONE_DARK = "w412dp-h915dp-night-mdpi"
private const val TABLET_LIGHT = "w1280dp-h800dp-notnight-mdpi"
private const val TABLET_DARK = "w1280dp-h800dp-night-mdpi"

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaceFallbackTest {
    @get:Rule
    val compose = createComposeRule()

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = "620 m",
        )

    private val ref =
        PlaceRef(
            uri = "https://www.openstreetmap.org/node/42",
            name = "Café Schober",
            point = GeoPoint(47.3724, 8.5442),
            osm = OsmId(OsmType.Node, 42),
            source = PlaceSource.Map,
            category = "Café",
        )

    private val followedPage =
        PlacePageState(
            place = ref,
            social =
                PlaceSocial(
                    tags = listOf(PlaceTag("pastries", 1, listOf("alice"), mine = false)),
                    resourceIds = emptyList(),
                    replyCount = 1,
                    embedCount = 0,
                ),
            people = mapOf("alice" to PlacePerson("alice", "Alice", null, followed = true)),
            posts =
                listOf(
                    PlacePost(
                        "pubky://alice/pub/social/v1/posts/p1",
                        "alice",
                        "note",
                        "Warm croissants",
                        1_795_597_920_000,
                        emptyList(),
                    ),
                ),
            loading = emptySet(),
            failed = setOf(PlacePart.Card, PlacePart.Social, PlacePart.Posts),
            followedFallback = true,
        )

    private val plainActions =
        PlacePageActions(
            onClose = {},
            onShare = {},
            openIn = emptyList(),
            onOpenIn = {},
            onOpenLink = {},
            onLoadMorePosts = {},
        )

    @Test
    fun followedFallbackPageShowsNoteAndFollowedCredit() {
        compose.setContent {
            PubkyMapsTheme {
                PlacePanel(followedPage, context, plainActions)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Showing tags and posts from people you follow (no place card, Also on, or collections).").assertExists()
        compose.onNodeWithText("Tags and posts: Pubky (people you follow)").assertExists()
    }

    @Test
    fun pinakesDownWithNexusUpShowsMissingCardNote() {
        val page =
            PlacePageState(
                place = ref,
                social = followedPage.social,
                people = followedPage.people,
                posts = followedPage.posts,
                loading = emptySet(),
                failed = setOf(PlacePart.Card),
            )
        compose.setContent {
            PubkyMapsTheme {
                PlacePanel(page, context, plainActions)
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("No place card, Also on, or collections: showing tags and posts.").assertExists()
        compose.onNodeWithText("Tags and posts: Pubky (Nexus)").assertExists()
    }

    @Test
    fun missingServicesPanelShowsPinakesFallbackDetail() {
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
                    missing = setOf(ServicePart.Pinakes),
                    pinakesFallback = MapPlacesFallback.Followed,
                    layers = MapLayersUi(MapLayerChoice.atStart()),
                    controls = MapControlsUi(connected = true),
                ) { Placeholder() }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(ServicePart.Pinakes.missingText).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Showing places from people you follow (no cards or other users' places)").assertExists()
    }

    @Composable
    private fun Placeholder() {
        val dark = isSystemInDarkTheme()
        Box(Modifier.fillMaxSize().background(placeholderMapColor(dark)), contentAlignment = Alignment.Center) {
            Text("Map", color = if (dark) Color(0xFF8A8D93) else Color(0xFF9A968E))
        }
    }

    private fun captureFollowedPlace(file: String) {
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = isSystemInDarkTheme())
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenSettings = {},
                    placePage =
                        PlacePageSlot(
                            full = false,
                            sheet = { frame -> PlaceSheet(followedPage, context, plainActions, SheetStop.Half, {}, frame) },
                            panel = { modifier -> PlacePanel(followedPage, context, plainActions, modifier) },
                        ),
                ) { Placeholder() }
            }
        }
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/$file.png")
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun followedFallbackPhoneLight() = captureFollowedPlace("place-followed-fallback-phone-light")

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun followedFallbackPhoneDark() = captureFollowedPlace("place-followed-fallback-phone-dark")

    @Test
    @Config(qualifiers = TABLET_LIGHT)
    fun followedFallbackTabletLight() = captureFollowedPlace("place-followed-fallback-tablet-light")

    @Test
    @Config(qualifiers = TABLET_DARK)
    fun followedFallbackTabletDark() = captureFollowedPlace("place-followed-fallback-tablet-dark")
}
