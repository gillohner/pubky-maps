package to.pubky.maps.android

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.account.accountPlaceLabel
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.Service
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.OwnPost
import to.pubky.maps.write.OwnTypedPost
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.you.EARLIER_POSTS_ON_PLACES_LINE
import to.pubky.maps.you.MyPostsScreen
import to.pubky.maps.you.PLACE_POSTS_ONLY_LINE
import to.pubky.maps.you.youUiState

/**
 * [MyPostsScreen] UI tests: photo grid (local & Nexus with server fallback and failure placeholder),
 * place opening, signing-out click disable, waiting/offline Retry banner + row button, empty states,
 * and TalkBack headings/targets.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class MyPostsUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val pk = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
    private val user = AccountUser(pk, "Ada Lovelace")
    private val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
    private val cafe = "https://www.openstreetmap.org/node/2405123"
    private val park = "https://www.openstreetmap.org/way/555"
    private val now = 1_795_600_000_000L

    @Test
    fun showsPostsWithDatesPhotoGridAndOpensPlaceOrPhotoLink() {
        val openedPlaces = mutableListOf<String>()
        val openedLinks = mutableListOf<String>()
        val requestedUrls = mutableListOf<String>()
        val own =
            OwnData(
                viewer = pk,
                known = true,
                postsKnown = true,
                posts =
                    listOf(
                        OwnPost(
                            place = cafe,
                            text = "Best terrace in town.",
                            at = now - 3 * 3_600_000L,
                            uri = "pubky://$pk/pub/social/v1/posts/p1",
                        ),
                        OwnPost(
                            place = park,
                            text = "",
                            at = now - 10 * 86_400_000L,
                            uri = "pubky://$pk/pub/social/v1/posts/p2",
                            attachments =
                                listOf(
                                    "pubky://$pk/pub/social/v1/files/0035A1.jpg",
                                    "pubky://$pk/pub/social/v1/files/0035A2.jpg",
                                ),
                            kind = "image",
                        ),
                    ),
                typedPosts =
                    listOf(
                        OwnTypedPost(cafe, TypedDraft.Review(rating = 4, text = "Good filter"), at = now - 2 * 86_400_000L, uri = "t1"),
                    ),
                names = mapOf(cafe to "Café Henrici", park to "Lindenhof"),
            )
        val settings =
            AppSettings(
                serverOverrides =
                    mapOf(
                        Service.Nexus to
                            listOf(
                                ServerEntry("Primary", "https://nexus-1.example.org"),
                                ServerEntry("Fallback", "https://nexus-2.example.org"),
                            ),
                    ),
            )
        compose.setContent {
            CompositionLocalProvider(
                LocalRemoteImage provides { url, _, modifier, _, _, onError ->
                    requestedUrls += url
                    LaunchedEffect(url) {
                        if (url.startsWith("https://nexus-1.example.org")) onError()
                    }
                    Canvas(modifier) { drawRect(Color.LightGray) }
                },
            ) {
                PubkyMapsTheme {
                    MyPostsScreen(
                        state =
                            youUiState(
                                account = AccountState.SignedIn(user, cached, Connection.Online),
                                own = own,
                                placeLabel = { accountPlaceLabel(it, own.names) { s -> s } },
                                settings = settings,
                            ),
                        onBack = {},
                        onOpenPlace = { openedPlaces += it },
                        onOpenLink = { openedLinks += it },
                        nowMillis = now,
                        timeZone = TimeZone.UTC,
                    )
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Posts (3)").assertIsDisplayed()
        compose.onNodeWithText("3 h ago").assertIsDisplayed()
        compose.onNodeWithText("2 days ago").assertIsDisplayed()
        compose.onNodeWithText("15 Nov 2026").assertIsDisplayed()
        compose.onNodeWithText("Best terrace in town.").assertIsDisplayed()
        // Caption-less photo post does not repeat "2 photos" above its photo grid.
        compose.onAllNodesWithText("2 photos").assertCountEquals(0)
        // Server fallback: primary failed, fell back to secondary Nexus server.
        assertTrue(requestedUrls.any { it.startsWith("https://nexus-2.example.org/v1/static/files/$pk/0035A1.jpg") })

        compose.onNodeWithText("Lindenhof").performClick()
        assertEquals(listOf(park), openedPlaces)

        compose.onAllNodesWithContentDescription("Photo")[0].performClick()
        assertEquals(listOf("https://nexus-2.example.org/v1/static/files/$pk/0035A1.jpg/main"), openedLinks)
    }

    @Test
    fun offlineWaitingPostShowsBannerAndRetryButton() {
        var retries = 0
        var signedInState by mutableStateOf(AccountState.SignedIn(user, cached, Connection.Offline))
        val own =
            OwnData(
                viewer = pk,
                known = true,
                postsKnown = true,
                offline = true,
                posts =
                    listOf(
                        OwnPost(
                            place = cafe,
                            text = "Waiting note",
                            at = now - 60_000L,
                            uri = null,
                            photoFiles = listOf("/tmp/local.jpg"),
                        ),
                    ),
                names = mapOf(cafe to "Café Henrici"),
            )
        compose.setContent {
            CompositionLocalProvider(LocalRemoteImage provides { _, _, modifier, _, _, _ -> Canvas(modifier) { drawRect(Color.Gray) } }) {
                PubkyMapsTheme {
                    MyPostsScreen(
                        state =
                            youUiState(
                                account = signedInState,
                                own = own,
                                placeLabel = { accountPlaceLabel(it, own.names) { s -> s } },
                                settings =
                                    AppSettings(
                                        serverOverrides = mapOf(Service.Nexus to ServerDefaults.lists[Service.Nexus]),
                                    ),
                            ),
                        onBack = {},
                        onOpenPlace = {},
                        onRetryWrites = { retries++ },
                        onOpenLink = {},
                        nowMillis = now,
                        timeZone = TimeZone.UTC,
                    )
                }
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Your homeserver can't be reached. Some posts are waiting to send.").assertIsDisplayed()
        compose.onNodeWithText("Not sent yet").assertIsDisplayed()
        // Local photo file is not externally clickable.
        compose.onNodeWithContentDescription("Photo").assertHasNoClickAction()

        compose.onAllNodesWithText("Retry")[0].performClick()
        compose.onAllNodesWithText("Retry")[1].performClick()
        assertEquals(2, retries)

        // While signing out, place header is disabled.
        compose.runOnUiThread { signedInState = signedInState.copy(signingOut = true) }
        compose.waitForIdle()
        compose.onAllNodesWithText("Café Henrici").assertCountEquals(0)
    }

    @Test
    fun emptyStatesAndAccessibilityAreClean() {
        var postsKnown by mutableStateOf(false)
        compose.setContent {
            PubkyMapsTheme {
                MyPostsScreen(
                    state =
                        youUiState(
                            account = AccountState.SignedIn(user, cached, Connection.Online),
                            own = OwnData(viewer = pk, known = true, postsKnown = postsKnown),
                            placeLabel = { it },
                        ),
                    onBack = {},
                    onOpenPlace = {},
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Posts").assertIsDisplayed()
        compose.onNodeWithText(EARLIER_POSTS_ON_PLACES_LINE, substring = true).assertIsDisplayed()

        compose.runOnUiThread { postsKnown = true }
        compose.waitForIdle()
        compose.onNodeWithText("Posts (0)").assertIsDisplayed()
        compose.onNodeWithText("No posts about places yet. $PLACE_POSTS_ONLY_LINE").assertIsDisplayed()

        val headings =
            compose
                .onAllNodes(isHeading())
                .fetchSemanticsNodes()
                .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString { t -> t.text } }
        assertTrue("Posts (0)" in headings)

        for (node in compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()) {
            assertTrue(node.touchBoundsInRoot.height >= TouchTarget.value - 1f)
        }
    }

    @Test
    fun signedOutOrSigningOutHasNoPlaceClickAction() {
        val own =
            OwnData(
                viewer = pk,
                known = true,
                postsKnown = true,
                posts = listOf(OwnPost(cafe, "Hi", at = now, uri = "u1")),
                names =
                    mapOf(cafe to "Cafe"),
            )
        compose.setContent {
            PubkyMapsTheme {
                MyPostsScreen(
                    state = youUiState(AccountState.SignedIn(user, cached, Connection.Online), own, { own.names[it] ?: it }),
                    onBack = {},
                    onOpenPlace = null,
                    nowMillis = now,
                    timeZone = TimeZone.UTC,
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Cafe").assertHasNoClickAction()
    }
}
