package to.pubky.maps.android

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.Service
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.settings.ExperimentalScreen
import to.pubky.maps.settings.ServersScreen
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.OwnPlace

/** Typed posts are behind their switch: off, the place page and Server lists are as before. */
@RunWith(RobolectricTestRunner::class)
class TypedPostsSwitchTest {
    @get:Rule
    val compose = createComposeRule()

    private fun placePage(onTypedPost: (() -> Unit)?) {
        compose.setContent {
            PubkyMapsTheme {
                PlaceSections(
                    page =
                        PlacePageState(
                            PlaceRef(
                                uri = "https://www.openstreetmap.org/node/1",
                                name = "Café",
                                point = GeoPoint(47.0, 8.0),
                                osm = null,
                                source = PlaceSource.Map,
                            ),
                            loading = emptySet(),
                        ),
                    context =
                        PlacePageContext(
                            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
                            nowMillis = 1_795_608_000_000,
                            timeZone = TimeZone.UTC,
                            language = "en",
                            distance = null,
                        ),
                    actions =
                        PlacePageActions(
                            onClose = {},
                            onShare = {},
                            openIn = emptyList(),
                            onOpenIn = {},
                            onOpenLink = {},
                            onLoadMorePosts = {},
                            writes =
                                PlaceWriteActions(
                                    own = OwnPlace.None,
                                    viewer = "me",
                                    onToggleSave = {},
                                    onTag = {},
                                    onToggleTag = {},
                                    onPost = {},
                                    onPhoto = {},
                                    onAddToList = {},
                                    onTypedPost = onTypedPost,
                                ),
                        ),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            }
        }
    }

    @Test
    fun switchedOffThePlacePageHasNoTypedPosts() {
        placePage(onTypedPost = null)

        compose.onAllNodesWithText("Typed posts").assertCountEquals(0)
        compose.onAllNodesWithText("Add").assertCountEquals(0)
    }

    @Test
    fun switchedOnThePlacePageOffersATypedPost() {
        var opened = 0
        placePage(onTypedPost = { opened++ })

        compose.onNodeWithText("Typed posts").performScrollTo()
        compose.onNodeWithText("Add").performScrollTo().performClick()
        assertEquals(1, opened)
    }

    @Test
    fun serverListsDoNotListTheExperimentalNexus() {
        compose.setContent { PubkyMapsTheme { ServersScreen(AppSettings(), onOpenService = {}, onBack = {}) } }

        compose.onAllNodesWithText("Experimental Nexus").assertCountEquals(0)
    }

    @Test
    fun experimentalTurnsTheSwitchOnAndOpensItsServerList() {
        val changes = mutableListOf<Boolean>()
        val opened = mutableListOf<Service>()
        compose.setContent {
            PubkyMapsTheme {
                ExperimentalScreen(
                    settings = AppSettings(),
                    grant = TypedPostsGrant.Unknown,
                    onTypedPostsChange = { changes += it },
                    onOpenService = { opened += it },
                    onSignInAgain = {},
                    onBack = {},
                )
            }
        }

        compose.onNodeWithText("Typed posts (experimental)").performClick()
        compose.onNodeWithText("Experimental Nexus").performClick()
        assertEquals(listOf(true), changes)
        assertEquals(listOf(Service.ExperimentalNexus), opened)
        compose.onAllNodesWithText("Sign in again").assertCountEquals(0)
    }
}
