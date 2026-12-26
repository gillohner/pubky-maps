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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
import to.pubky.maps.account.PageAnswer
import to.pubky.maps.account.WebPagePlaces
import to.pubky.maps.account.accountPlaceLabel
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.Service
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.write.BuiltPhotoSet
import to.pubky.maps.write.BuiltWrite
import to.pubky.maps.write.CachedOwnPost
import to.pubky.maps.write.CollectionRevision
import to.pubky.maps.write.Kept
import to.pubky.maps.write.KeptSummary
import to.pubky.maps.write.ListScan
import to.pubky.maps.write.OutboxFiles
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.OwnPost
import to.pubky.maps.write.OwnTypedPost
import to.pubky.maps.write.PaidHow
import to.pubky.maps.write.PhoneData
import to.pubky.maps.write.PhoneSaved
import to.pubky.maps.write.PhoneStore
import to.pubky.maps.write.PhotoAttachmentInput
import to.pubky.maps.write.PubkyWrites
import to.pubky.maps.write.QueuedOp
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.write.WriteController
import to.pubky.maps.write.WriteOp
import to.pubky.maps.write.WriteStore
import to.pubky.maps.write.WriteUi
import to.pubky.maps.you.EARLIER_POSTS_ON_PLACES_LINE
import to.pubky.maps.you.MyPostsRoute
import to.pubky.maps.you.MyPostsScreen
import to.pubky.maps.you.PLACE_POSTS_ONLY_LINE
import to.pubky.maps.you.YouPostItem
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
                        OwnTypedPost(cafe, TypedDraft.Rating(rating = 8, text = "Good filter"), at = now - 2 * 86_400_000L, uri = "t1"),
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

    @Test
    fun myPostsRouteSkipsRefreshWhenPostsLoadedAndRefreshesOtherwise() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            var listsCalls = 0
            var scanComplete = true
            val controller =
                WriteController(
                    writes = {
                        object : PubkyWrites {
                            override suspend fun tag(
                                place: String,
                                label: String,
                            ) = CachedTag("", place, label, 1L)

                            override suspend fun untag(
                                place: String,
                                label: String,
                            ) = Unit

                            override fun buildPost(
                                author: String,
                                place: String,
                                text: String,
                            ) = BuiltWrite("", "", "")

                            override val maxPhotoAttachments = 10

                            override fun buildPhotos(
                                author: String,
                                place: String,
                                photos: List<PhotoAttachmentInput>,
                                caption: String?,
                            ) = BuiltPhotoSet(emptyList(), BuiltWrite("", "", ""))

                            override fun buildList(
                                author: String,
                                name: String,
                                description: String?,
                                places: List<String>,
                                private: Boolean,
                            ) = BuiltWrite("", "", "")

                            override fun buildTypedPost(
                                author: String,
                                place: String,
                                draft: TypedDraft,
                            ) = BuiltWrite("", "", "")

                            override suspend fun putTypedPost(
                                path: String,
                                json: String,
                            ) = Unit

                            override suspend fun deleteTypedPost(uri: String) = Unit

                            override suspend fun put(
                                path: String,
                                json: String,
                            ) = Unit

                            override suspend fun putFile(
                                path: String,
                                bytes: ByteArray,
                            ) = Unit

                            override suspend fun editList(
                                listUri: String,
                                place: String,
                                remove: Boolean,
                            ) = OwnList("", Kept.Public, "", emptyList())

                            override suspend fun editListMany(
                                listUri: String,
                                places: List<String>,
                                remove: Boolean,
                            ) = OwnList("", Kept.Public, "", emptyList())

                            override suspend fun reviseList(
                                listUri: String,
                                revision: CollectionRevision,
                            ) = OwnList("", Kept.Public, "", emptyList())

                            override suspend fun deleteList(listUri: String) = Unit

                            override suspend fun lists(
                                private: Boolean,
                                skip: List<String>,
                            ): ListScan {
                                listsCalls++
                                return ListScan(emptyList(), emptyList(), complete = scanComplete)
                            }

                            override suspend fun save(place: String) = CachedBookmark("", place)

                            override suspend fun unsave(place: String) = Unit

                            override fun normalize(place: String) = place
                        }
                    },
                    store =
                        object : WriteStore {
                            override fun queue() = emptyList<QueuedOp>()

                            override fun enqueue(op: WriteOp) = QueuedOp(1L, op)

                            override fun remove(seq: Long) = Unit

                            override fun lists() = emptyList<OwnList>()

                            override fun replaceLists(
                                private: Boolean,
                                lists: List<OwnList>,
                            ) = Unit

                            override fun putList(list: OwnList) = Unit

                            override fun deleteList(uri: String) = Unit

                            override fun otherPosts(private: Boolean) = emptyList<String>()

                            override fun addOtherPosts(
                                private: Boolean,
                                ids: List<String>,
                            ) = Unit

                            override fun labels() = emptyMap<String, String>()

                            override fun putLabel(
                                place: String,
                                name: String,
                            ) = Unit

                            override fun points() = emptyMap<String, GeoPoint>()

                            override fun putPoint(
                                place: String,
                                point: GeoPoint,
                            ) = Unit

                            override fun summaries() = emptyMap<String, KeptSummary>()

                            override fun putSummary(
                                place: String,
                                summary: KeptSummary,
                            ) = Unit

                            override fun namelessPlaces(
                                since: Long,
                                until: Long,
                            ) = emptySet<String>()

                            override fun putNamelessPlaces(
                                places: Set<String>,
                                answeredAt: Long,
                            ) = Unit

                            override fun forgetNamelessPlaces() = Unit
                        },
                    phone =
                        object : PhoneStore {
                            override fun read() = PhoneData()

                            override fun save(saved: PhoneSaved) = Unit

                            override fun unsave(place: String) = Unit

                            override fun putList(list: OwnList) = Unit

                            override fun deleteList(uri: String) = Unit

                            override fun putPointPlace(place: String) = Unit

                            override fun deletePointPlace(place: String) = Unit

                            override fun flag(name: String) = false

                            override fun setFlag(name: String) = Unit

                            override fun putHiddenOverture(ovId: String) = Unit

                            override fun deleteHiddenOverture(ovId: String) = Unit
                        },
                    files =
                        object : OutboxFiles {
                            override fun write(bytes: ByteArray) = ""

                            override fun read(path: String): ByteArray? = null

                            override fun delete(path: String) = Unit

                            override fun deleteAllBut(keep: Set<String>) = Unit
                        },
                    account = MutableStateFlow(AccountState.SignedIn(user, cached, Connection.Online)),
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings() },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_000L },
                    webPages =
                        object : WebPagePlaces {
                            override fun needsCard(target: String) = false

                            override suspend fun known(uri: String): PageAnswer? = null

                            override suspend fun forget() = Unit

                            override suspend fun askAgain() = Unit

                            override suspend fun isPlace(uri: String): Boolean? = null

                            override suspend fun save() = Unit
                        },
                )
            runCurrent()
            assertEquals(2, listsCalls)
            assertTrue(controller.own.value.postsLoaded)

            // postsLoaded is already true: opening MyPostsRoute must not scan again.
            val ui = WriteUi(controller, photos = null)
            var routeKey by mutableStateOf(0)
            compose.setContent {
                PubkyMapsTheme {
                    if (routeKey >= 0) {
                        androidx.compose.runtime.key(routeKey) {
                            MyPostsRoute(account = null, writes = ui, onBack = {})
                        }
                    }
                }
            }
            compose.waitForIdle()
            runCurrent()
            assertEquals(2, listsCalls)

            // When an earlier scan was incomplete, opening MyPostsRoute triggers a new scan.
            scanComplete = false
            controller.refreshLists()
            runCurrent()
            assertEquals(4, listsCalls)
            compose.runOnUiThread { routeKey = 1 }
            compose.waitForIdle()
            runCurrent()
            assertEquals(6, listsCalls)
        }

    @Test
    fun ownRatingShownAndDeletableOnMyPostsWithTypedPostsOff() {
        val ratingUri = "pubky://${user.publicKey}/pub/social/v1/posts/r1"
        val deleted = mutableListOf<YouPostItem>()
        val own =
            OwnData(
                viewer = user.publicKey,
                known = true,
                postsKnown = true,
                typedPosts =
                    listOf(
                        OwnTypedPost(cafe, TypedDraft.Rating(9, "Great coffee"), at = 200L, uri = ratingUri),
                        OwnTypedPost(cafe, TypedDraft.Paid(true, listOf(PaidHow.Lightning)), at = 100L, uri = "u1"),
                    ),
                names = mapOf(cafe to "Café Henrici"),
            )
        val cached = CachedAccount(user.publicKey, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        val state =
            youUiState(
                account = AccountState.SignedIn(user, cached, Connection.Online),
                own = own,
                placeLabel = { own.names[it] ?: it },
                settings = AppSettings(typedPosts = false),
            )
        compose.setContent {
            PubkyMapsTheme {
                MyPostsScreen(
                    state = state,
                    onBack = {},
                    onDeletePost = { deleted += it },
                )
            }
        }
        compose.onNodeWithText("Rating · ★ 4.5 · Great coffee").assertIsDisplayed()
        compose.onAllNodesWithText("Paid here · Paid with Lightning", substring = true).assertCountEquals(0)
        compose.onNodeWithContentDescription("Delete rating").performClick()
        compose.onNodeWithText("Delete this rating?").assertIsDisplayed()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(listOf(ratingUri), deleted.map { it.uri })
    }
}
