package to.pubky.maps.android

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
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
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.Service
import to.pubky.maps.experimentalGrant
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
import to.pubky.maps.typed.TypedContent
import to.pubky.maps.typed.TypedPlaceUi
import to.pubky.maps.typed.TypedPostView
import to.pubky.maps.typed.summarize
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.OwnPlace
import to.pubky.maps.write.PaidHow

/** Typed posts are behind their switch: off, the place page is as before. */
@RunWith(RobolectricTestRunner::class)
class TypedPostsSwitchTest {
    @get:Rule
    val compose = createComposeRule()

    private fun placePage(
        onTypedPost: (() -> Unit)?,
        typed: TypedPlaceUi? = null,
    ) {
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
                            typed = typed,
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
        // The typed posts' Add button; the Add row of the empty Pubky sections is no button itself.
        compose.onAllNodes(hasText("Add") and hasClickAction()).assertCountEquals(0)
    }

    @Test
    fun switchedOnThePlacePageOffersATypedPost() {
        var opened = 0
        placePage(onTypedPost = { opened++ })

        compose.onNodeWithText("Typed posts").performScrollTo()
        compose.onNode(hasText("Add") and hasClickAction()).performScrollTo().performClick()
        assertEquals(1, opened)
    }

    private fun mine(canDelete: Boolean): TypedPlaceUi {
        val post =
            TypedPostView(
                "pubky://me/pub/maps/v1/posts/A",
                "me",
                1_795_600_000_000,
                "https://www.openstreetmap.org/node/1",
                content = TypedContent.Paid(true, listOf(PaidHow.Lightning), at = 1_795_600_000_000),
            )
        return TypedPlaceUi(
            summarize(
                listOf(post),
                1_795_608_000_000,
            ),
            listOf(post),
            loading = false,
            unreachable = false,
            canDelete = canDelete,
            onDelete = {
            },
        )
    }

    @Test
    fun yourPostsHaveDeleteWhenTheSignInAllowsIt() {
        placePage(onTypedPost = {}, typed = mine(canDelete = true))

        compose.onAllNodesWithContentDescription("Delete typed post").assertCountEquals(1)
    }

    @Test
    fun withoutThePermissionYourPostsHaveNoDeleteButSaySignInAgain() {
        placePage(onTypedPost = {}, typed = mine(canDelete = false))

        compose.onAllNodesWithContentDescription("Delete typed post").assertCountEquals(0)
        compose.onAllNodesWithText("sign in again in Settings → Experimental", substring = true).assertCountEquals(1)
    }

    @Test
    fun serverListsDoNotListTheExperimentalNexus() {
        compose.setContent { PubkyMapsTheme { ServersScreen(AppSettings(), onOpenService = {}, onBack = {}) } }

        compose.onAllNodesWithText("Experimental Nexus").assertCountEquals(0)
    }

    @Test
    fun experimentalTurnsTheSwitchOnAndOpensItsServerList() {
        val opened = mutableListOf<Service>()
        val changes = mutableListOf<Boolean>()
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

    @Test
    fun experimentalGrantRequiresBothTypedPostsAndPrivateRoutesPermissions() {
        val me = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
        val base =
            AccountState.SignedIn(
                user = AccountUser(me, "Ada", null),
                cached = CachedAccount(me, "Ada", null, emptyList(), emptyList()),
                connection = Connection.Online,
                typedPostsGranted = true,
                privateRoutesGranted = false,
            )
        assertEquals(TypedPostsGrant.NotAllowed, experimentalGrant(base))
        assertEquals(TypedPostsGrant.Allowed, experimentalGrant(base.copy(privateRoutesGranted = true)))
    }
}
