package to.pubky.maps.android

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import to.pubky.maps.account.AccountController
import to.pubky.maps.account.AccountSession
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUi
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.account.Page
import to.pubky.maps.account.PageAnswer
import to.pubky.maps.account.PubkyCore
import to.pubky.maps.account.PubkyRing
import to.pubky.maps.account.RingCallback
import to.pubky.maps.account.SavedPlace
import to.pubky.maps.account.SecretStore
import to.pubky.maps.account.SignInLink
import to.pubky.maps.account.SignInStep
import to.pubky.maps.account.Signer
import to.pubky.maps.account.WebPagePlaces
import to.pubky.maps.account.accountPlaceLabel
import to.pubky.maps.cache.AccountCache
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.Service
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.TYPED_POSTS_DELETE_NOT_ALLOWED_LINE
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.typed.StoredTypedIndex
import to.pubky.maps.typed.TypedContent
import to.pubky.maps.typed.TypedIndexStore
import to.pubky.maps.typed.TypedPostIndex
import to.pubky.maps.typed.TypedPostReader
import to.pubky.maps.typed.TypedPostView
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.write.BuiltPhotoSet
import to.pubky.maps.write.BuiltWrite
import to.pubky.maps.write.CachedOwnPost
import to.pubky.maps.write.CollectionRevision
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.EditPostAttachment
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
import to.pubky.maps.write.PhotoInput
import to.pubky.maps.write.PhotoLaunchers
import to.pubky.maps.write.PhotoResult
import to.pubky.maps.write.PreparedPhoto
import to.pubky.maps.write.PubkyWrites
import to.pubky.maps.write.QueuedOp
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.write.WriteController
import to.pubky.maps.write.WriteOp
import to.pubky.maps.write.WriteStore
import to.pubky.maps.write.WriteUi
import to.pubky.maps.you.EARLIER_POSTS_ON_PLACES_LINE
import to.pubky.maps.you.EditPostSubmission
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
        compose.onNodeWithText("3\u00A0h ago").assertIsDisplayed()
        compose.onNodeWithText("2\u00A0days ago").assertIsDisplayed()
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
    fun aSentPaymentHasDeleteThatAsksAsATypedPost() {
        val deleted = mutableListOf<YouPostItem>()
        val paidUri = "pubky://$pk/pub/maps/v1/posts/pay1"
        val own =
            OwnData(
                viewer = pk,
                known = true,
                postsKnown = true,
                typedPosts =
                    listOf(
                        OwnTypedPost(cafe, TypedDraft.Paid(true, listOf(PaidHow.Lightning)), at = now - 60_000L, uri = paidUri),
                    ),
                names = mapOf(cafe to "Café Henrici"),
            )
        compose.setContent {
            PubkyMapsTheme {
                MyPostsScreen(
                    state =
                        youUiState(
                            account = AccountState.SignedIn(user, cached, Connection.Online),
                            own = own,
                            placeLabel = { own.names[it] ?: it },
                            settings = AppSettings(typedPosts = true),
                        ),
                    onBack = {},
                    onDeletePost = { deleted += it },
                    nowMillis = now,
                    timeZone = TimeZone.UTC,
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Delete typed post").assertHasClickAction().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Delete this typed post?").assertIsDisplayed()
        compose.onNodeWithText("Delete").performClick()
        compose.waitForIdle()

        assertEquals(listOf(paidUri), deleted.map { it.uri })
    }

    @Test
    fun aSignInWithoutTypedPostsSaysWhyASentPaymentHasNoDelete() {
        val own =
            OwnData(
                viewer = pk,
                known = true,
                postsKnown = true,
                typedPosts =
                    listOf(
                        OwnTypedPost(
                            cafe,
                            TypedDraft.Paid(true, listOf(PaidHow.Lightning)),
                            at = now - 60_000L,
                            uri = "pubky://$pk/pub/maps/v1/posts/pay1",
                        ),
                        OwnTypedPost(
                            cafe,
                            TypedDraft.Rating(9, "Great coffee"),
                            at = now - 120_000L,
                            uri = "pubky://$pk/pub/social/v1/posts/r1",
                        ),
                    ),
                names = mapOf(cafe to "Café Henrici"),
            )
        var granted by mutableStateOf<Boolean?>(false)
        compose.setContent {
            PubkyMapsTheme {
                MyPostsScreen(
                    state =
                        youUiState(
                            account = AccountState.SignedIn(user, cached, Connection.Online, typedPostsGranted = granted),
                            own = own,
                            placeLabel = { own.names[it] ?: it },
                            settings = AppSettings(typedPosts = true),
                        ),
                    onBack = {},
                    onDeletePost = {},
                    nowMillis = now,
                    timeZone = TimeZone.UTC,
                )
            }
        }
        compose.waitForIdle()

        compose.onAllNodesWithContentDescription("Delete typed post").assertCountEquals(0)
        compose.onNodeWithText(TYPED_POSTS_DELETE_NOT_ALLOWED_LINE).assertIsDisplayed()

        // The Ratings chip hides the payment, and the line with it.
        compose.onNodeWithText("Ratings").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText(TYPED_POSTS_DELETE_NOT_ALLOWED_LINE).assertCountEquals(0)
        compose.onNodeWithText("All").performClick()
        compose.waitForIdle()

        // Not known (an older sign-in): Delete is offered and the line goes.
        granted = null
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Delete typed post").assertHasClickAction()
        compose.onAllNodesWithText(TYPED_POSTS_DELETE_NOT_ALLOWED_LINE).assertCountEquals(0)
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
        compose.onNodeWithText("Rating\u00A0· ★ 4.5\u00A0· Great coffee").assertIsDisplayed()
        compose.onAllNodesWithText("Paid here\u00A0· Paid with Lightning", substring = true).assertCountEquals(0)
        compose.onNodeWithContentDescription("Delete rating").performClick()
        compose.onNodeWithText("Delete this rating?").assertIsDisplayed()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(listOf(ratingUri), deleted.map { it.uri })
    }

    @Test
    fun mapsKindsFilterChipsFilterRowsToggleAndResetWhenLastMatchLeaves() {
        var postsState by mutableStateOf(
            OwnData(
                viewer = user.publicKey,
                known = true,
                postsKnown = true,
                posts = listOf(OwnPost(cafe, "Sunny terrace", at = now - 1_000L, uri = "p1")),
                typedPosts =
                    listOf(
                        OwnTypedPost(cafe, TypedDraft.Paid(true, listOf(PaidHow.Lightning)), at = now - 2_000L, uri = "t-paid"),
                        OwnTypedPost(
                            park,
                            TypedDraft.Condition("amenity=drinking_water", ConditionIs.Ok),
                            at = now - 3_000L,
                            uri = "t-cond",
                        ),
                        OwnTypedPost(
                            park,
                            TypedDraft.Found("Cantharellus cibarius", "Chanterelle", where = to.pubky.maps.write.FoundWhere.Place),
                            at = now - 4_000L,
                            uri = "t-found",
                        ),
                        OwnTypedPost(cafe, TypedDraft.Rating(10, "Friendly"), at = now - 5_000L, uri = "t-rat"),
                    ),
                names = mapOf(cafe to "Café Henrici", park to "Lindenhof"),
            ),
        )
        val cached = CachedAccount(user.publicKey, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        val account = AccountState.SignedIn(user, cached, Connection.Online)
        compose.setContent {
            PubkyMapsTheme {
                MyPostsScreen(
                    state =
                        youUiState(
                            account = account,
                            own = postsState,
                            placeLabel = { postsState.names[it] ?: it },
                            settings = AppSettings(typedPosts = true),
                        ),
                    onBack = {},
                    nowMillis = now,
                    timeZone = TimeZone.UTC,
                )
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("All").assertIsSelected()
        for (chip in listOf("All", "Posts", "Ratings", "Payments", "Conditions")) {
            val bounds = compose.onNodeWithText(chip).fetchSemanticsNode().touchBoundsInRoot
            assertTrue("$chip touch target too small: $bounds", bounds.height >= TouchTarget.value - 1f)
        }
        compose.onNodeWithText("Sunny terrace").assertIsDisplayed()
        compose.onNodeWithText("Paid here\u00A0· Paid with Lightning").assertIsDisplayed()
        compose.onNodeWithText("Condition\u00A0· Drinking water: ok").assertIsDisplayed()
        compose.onNodeWithText("Found\u00A0· Chanterelle (Cantharellus cibarius)").assertIsDisplayed()

        compose.onNodeWithText("Payments").performClick()
        compose.onNodeWithText("Payments").assertIsSelected()
        compose.onNodeWithText("Paid here\u00A0· Paid with Lightning").assertIsDisplayed()
        compose.onAllNodesWithText("Sunny terrace").assertCountEquals(0)
        compose.onAllNodesWithText("Condition\u00A0· Drinking water: ok").assertCountEquals(0)

        // Tapping the active chip again returns to All.
        compose.onNodeWithText("Payments").performClick()
        compose.onNodeWithText("All").assertIsSelected()
        for (chip in listOf("All", "Posts", "Ratings", "Payments", "Conditions")) {
            val bounds = compose.onNodeWithText(chip).fetchSemanticsNode().touchBoundsInRoot
            assertTrue("$chip touch target too small: $bounds", bounds.height >= TouchTarget.value - 1f)
        }
        compose.onNodeWithText("Sunny terrace").assertIsDisplayed()

        // Removing all other kinds drops the filter bar and resets back to All (and stays All if another kind returns).
        compose.onNodeWithText("Conditions").performClick()
        compose.onNodeWithText("Conditions").assertIsSelected()
        compose.runOnUiThread {
            postsState = postsState.copy(typedPosts = emptyList())
        }
        compose.waitForIdle()
        compose.onAllNodesWithText("All").assertCountEquals(0)
        compose.onNodeWithText("Sunny terrace").assertIsDisplayed()

        compose.runOnUiThread {
            postsState =
                postsState.copy(
                    typedPosts =
                        listOf(
                            OwnTypedPost(cafe, TypedDraft.Paid(true, listOf(PaidHow.Lightning)), at = now - 2_000L, uri = "t-paid"),
                        ),
                )
        }
        compose.waitForIdle()
        compose.onNodeWithText("All").assertIsSelected()
        compose.onNodeWithText("Sunny terrace").assertIsDisplayed()
        compose.onNodeWithText("Paid here\u00A0· Paid with Lightning").assertIsDisplayed()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun myPostsRouteIncludesOwnMapsKindsFromTypedIndexOnlyWhenEnabled() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val otherUser = "y4euc58yekpqjh9x4m6h4c3d3f7r7f7h7p7r7s7t7u7v7w7x7y7z"
            val secrets =
                object : SecretStore {
                    private val map = mutableMapOf("session" to "stored-secret")

                    override suspend fun read(name: String): String? = map[name]

                    override suspend fun write(
                        name: String,
                        value: String,
                    ) {
                        map[name] = value
                    }

                    override suspend fun delete(name: String) {
                        map.remove(name)
                    }
                }
            val emptyCache =
                object : AccountCache {
                    override fun read(): CachedAccount? = cached

                    override fun begin(publicKey: String) = Unit

                    override fun replace(account: CachedAccount) = Unit

                    override fun clear() = Unit
                }
            val noRing =
                object : PubkyRing {
                    override fun isInstalled() = false

                    override fun open(link: String) = false
                }
            val noWebPages =
                object : WebPagePlaces {
                    override fun needsCard(target: String) = false

                    override suspend fun known(uri: String): PageAnswer? = null

                    override suspend fun forget() = Unit

                    override suspend fun askAgain() = Unit

                    override suspend fun isPlace(uri: String): Boolean? = null

                    override suspend fun save() = Unit
                }
            val health = ServiceHealth()
            val fakeCore =
                object : PubkyCore {
                    override fun startSignIn(
                        typedPosts: Boolean,
                        signer: Signer,
                    ) = SignInLink("", "", "", signer)

                    override fun resumeSignIn(pendingState: String) = SignInLink("", "", "", Signer.PubkyRing)

                    override suspend fun awaitSignIn(): SignInStep = throw UnsupportedOperationException()

                    override fun cancelSignIn() = Unit

                    override fun ringCallback(
                        url: String,
                        nonce: String,
                    ): RingCallback? = null

                    override suspend fun installedSession(): SignInStep.SignedIn? = null

                    override suspend fun restoreSession(secret: String) = AccountSession(pk, "homeserver.example")

                    override suspend fun signOut(): Boolean = true

                    override fun forgetSession() = Unit

                    override suspend fun publicGet(uri: String): ByteArray = error("unused")

                    override suspend fun get(path: String): ByteArray = error("unused")

                    override suspend fun list(
                        dir: String,
                        cursor: String?,
                    ) = Page<String>(emptyList(), null)

                    override suspend fun listBookmarks(cursor: String?) = Page<SavedPlace>(emptyList(), null)

                    override fun mayBeMapPlace(target: String) = true
                }
            val accountController =
                AccountController(
                    createCore = { fakeCore },
                    secrets = secrets,
                    cache = emptyCache,
                    health = health,
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { now },
                    webPages = noWebPages,
                )
            accountController.start()
            runCurrent()
            val accountUi = AccountUi(accountController, noRing, health)
            val accountFlow = accountController.state
            val enabledFlow = MutableStateFlow(true)
            val typedIndex =
                TypedPostIndex(
                    reader = {
                        object : TypedPostReader {
                            override suspend fun own(limit: Int): List<TypedPostView> =
                                listOf(
                                    TypedPostView(
                                        uri = "pubky://$pk/pub/maps/v1/posts/pay1",
                                        author = pk,
                                        createdAt = now - 2_000L,
                                        parent = cafe,
                                        content = TypedContent.Paid(true, listOf(PaidHow.Lightning), at = now - 2_000L),
                                    ),
                                    TypedPostView(
                                        uri = "pubky://$pk/pub/maps/v1/posts/cond1",
                                        author = pk,
                                        createdAt = now - 3_000L,
                                        parent = park,
                                        content = TypedContent.Condition("amenity=toilets", ConditionIs.Ok, expiresAt = now + 86_400_000L),
                                    ),
                                )

                            override suspend fun of(
                                user: String,
                                limit: Int,
                            ) = emptyList<TypedPostView>()

                            override suspend fun follows() = emptyList<String>()

                            override suspend fun read(versionUri: String) = throw UnsupportedOperationException()

                            override fun normalize(link: String) = link
                        }
                    },
                    store =
                        object : TypedIndexStore {
                            private var kept: StoredTypedIndex? = null

                            override fun read(): StoredTypedIndex? = kept

                            override fun write(index: StoredTypedIndex) {
                                kept = index
                            }

                            override fun clear() {
                                kept = null
                            }
                        },
                    account = accountFlow,
                    enabled = enabledFlow,
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { now },
                )
            typedIndex.start()
            runCurrent()

            var typedSetting by mutableStateOf(true)
            compose.setContent {
                PubkyMapsTheme {
                    MyPostsRoute(
                        account = accountUi,
                        writes = null,
                        onBack = {},
                        settings = AppSettings(typedPosts = typedSetting),
                        typedIndex = typedIndex,
                    )
                }
            }
            compose.waitForIdle()
            compose.onNodeWithText("Posts").assertIsDisplayed()
            compose.onNodeWithText("Payments").assertIsDisplayed()
            compose.onNodeWithText("Conditions").assertIsDisplayed()
            compose.onNodeWithText("Paid here\u00A0· Paid with Lightning").assertIsDisplayed()
            compose.onNodeWithText("Condition\u00A0· Toilet: ok").assertIsDisplayed()
            assertTrue(
                typedIndex.state.value.posts
                    .none { it.author == otherUser },
            )

            compose.runOnUiThread {
                typedSetting = false
                enabledFlow.value = false
            }
            runCurrent()
            compose.waitForIdle()
            compose.onAllNodesWithText("Paid here\u00A0· Paid with Lightning").assertCountEquals(0)
        }

    @Test
    fun socialPostRowActionsOpenEditPostPageAndDeleteConfirmationDialog() {
        val noteUri = "pubky://${user.publicKey}/pub/social/v1/posts/n1"
        val edited = mutableListOf<EditPostSubmission>()
        val deleted = mutableListOf<YouPostItem>()
        val own =
            OwnData(
                viewer = user.publicKey,
                known = true,
                postsKnown = true,
                posts = listOf(OwnPost(cafe, "Original note", at = 200L, uri = noteUri)),
                names = mapOf(cafe to "Café Henrici"),
            )
        val cached = CachedAccount(user.publicKey, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        val state =
            youUiState(
                account = AccountState.SignedIn(user, cached, Connection.Online),
                own = own,
                placeLabel = { own.names[it] ?: it },
            )
        compose.setContent {
            PubkyMapsTheme {
                MyPostsScreen(
                    state = state,
                    onBack = {},
                    onEditPost = { submission, onQueued ->
                        edited += submission
                        onQueued(true)
                    },
                    onDeletePost = { deleted += it },
                )
            }
        }

        // MoreVert opens Edit / Delete menu.
        compose.onNodeWithContentDescription("Post options").performClick()
        compose.onNodeWithText("Edit").performClick()
        compose.onNodeWithText("Edit post").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("Updated note")
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        assertEquals(listOf("Updated note"), edited.map { it.text })
        assertEquals(listOf(noteUri), edited.map { it.item.uri })

        // Back on MyPostsScreen, open Delete confirmation for social post.
        compose.onNodeWithContentDescription("Post options").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Delete this post?").assertIsDisplayed()
        compose.onAllNodesWithText("Attached photos stay public in your files.", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Delete").performClick()
        assertEquals(listOf(noteUri), deleted.map { it.uri })
    }

    @Test
    fun deletingPhotoPostNotesPublicPhotosRemain() {
        val pk = user.publicKey
        val photoUri = "pubky://$pk/pub/social/v1/posts/i1"
        val fileUri = "pubky://$pk/pub/social/v1/files/espresso.jpg"
        val own =
            OwnData(
                viewer = pk,
                known = true,
                postsKnown = true,
                posts =
                    listOf(
                        OwnPost(
                            place = cafe,
                            text = "Espresso outside",
                            at = 200L,
                            uri = photoUri,
                            photoFiles = listOf(fileUri),
                            attachments = listOf(fileUri),
                            kind = "image",
                        ),
                    ),
                names = mapOf(cafe to "Café Example"),
            )
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        val state =
            youUiState(
                account = AccountState.SignedIn(user, cached, Connection.Online),
                own = own,
                placeLabel = { own.names[it] ?: it },
            )
        compose.setContent {
            PubkyMapsTheme {
                MyPostsScreen(
                    state = state,
                    onBack = {},
                    onEditPost = { _, _ -> },
                    onDeletePost = {},
                )
            }
        }
        compose.onNodeWithContentDescription("Post options").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Delete this post?").assertIsDisplayed()
        compose.onNodeWithText("Attached photos stay public in your files.", substring = true).assertIsDisplayed()
    }

    @Test
    fun editingWithRealWriteControllerKeepsEditorOpenWithErrorWhenFileStoreThrows() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val pk = user.publicKey
            val photoUri = "pubky://$pk/pub/social/v1/posts/i1"
            val oldFile = "pubky://$pk/pub/social/v1/files/old.jpg"
            val cachedPost = CachedOwnPost(photoUri, cafe, "image", "Original caption", 200L, listOf(oldFile), listOf("Old alt"))
            val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
            val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x01, 0x02)
            val secrets =
                object : SecretStore {
                    private val map = mutableMapOf("session" to "stored-secret")

                    override suspend fun read(name: String): String? = map[name]

                    override suspend fun write(
                        name: String,
                        value: String,
                    ) {
                        map[name] = value
                    }

                    override suspend fun delete(name: String) {
                        map.remove(name)
                    }
                }
            val accountCache =
                object : AccountCache {
                    override fun read(): CachedAccount? = cached

                    override fun begin(publicKey: String) = Unit

                    override fun replace(account: CachedAccount) = Unit

                    override fun clear() = Unit
                }
            val noRing =
                object : PubkyRing {
                    override fun isInstalled() = false

                    override fun open(link: String) = false
                }
            val noWebPages =
                object : WebPagePlaces {
                    override fun needsCard(target: String) = false

                    override suspend fun known(uri: String): PageAnswer? = null

                    override suspend fun forget() = Unit

                    override suspend fun askAgain() = Unit

                    override suspend fun isPlace(uri: String): Boolean? = null

                    override suspend fun save() = Unit
                }
            val health = ServiceHealth()
            val fakeCore =
                object : PubkyCore {
                    override fun startSignIn(
                        typedPosts: Boolean,
                        signer: Signer,
                    ) = SignInLink("", "", "", signer)

                    override fun resumeSignIn(pendingState: String) = SignInLink("", "", "", Signer.PubkyRing)

                    override suspend fun awaitSignIn(): SignInStep = throw UnsupportedOperationException()

                    override fun cancelSignIn() = Unit

                    override fun ringCallback(
                        url: String,
                        nonce: String,
                    ): RingCallback? = null

                    override suspend fun installedSession(): SignInStep.SignedIn? = null

                    override suspend fun restoreSession(secret: String) = AccountSession(pk, "homeserver.example")

                    override suspend fun signOut(): Boolean = true

                    override fun forgetSession() = Unit

                    override suspend fun publicGet(uri: String): ByteArray = error("unused")

                    override suspend fun get(path: String): ByteArray = error("unused")

                    override suspend fun list(
                        dir: String,
                        cursor: String?,
                    ) = Page<String>(emptyList(), null)

                    override suspend fun listBookmarks(cursor: String?) = Page<SavedPlace>(emptyList(), null)

                    override fun mayBeMapPlace(target: String) = true
                }
            val accountController =
                AccountController(
                    createCore = { fakeCore },
                    secrets = secrets,
                    cache = accountCache,
                    health = health,
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_000L },
                    webPages = noWebPages,
                )
            accountController.start()
            runCurrent()
            val accountUi = AccountUi(accountController, noRing, health)

            var shouldThrow = true
            var writtenIndex = 0
            val writtenFiles = mutableMapOf<String, ByteArray>()
            val controller =
                WriteController(
                    account = accountController.state,
                    writes = {
                        object : PubkyWrites {
                            override suspend fun tag(
                                place: String,
                                label: String,
                            ) = CachedTag("", place, label, 1)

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
                            ) = BuiltPhotoSet(
                                filePaths = photos.indices.map { idx -> "/pub/social/v1/files/new-$idx.jpg" },
                                post = BuiltWrite("/pub/social/v1/posts/i1/e2.json", photoUri, "{}"),
                            )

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
                                draft: to.pubky.maps.write.TypedDraft,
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
                            ) = OwnList(listUri, Kept.Private, "", emptyList())

                            override suspend fun editListMany(
                                listUri: String,
                                places: List<String>,
                                remove: Boolean,
                            ) = OwnList(listUri, Kept.Private, "", emptyList())

                            override suspend fun reviseList(
                                listUri: String,
                                revision: CollectionRevision,
                            ) = OwnList(listUri, Kept.Private, "", emptyList())

                            override suspend fun deleteList(listUri: String) = Unit

                            override suspend fun editPost(
                                postUri: String,
                                text: String,
                                keepAttachments: List<EditPostAttachment>?,
                                addPhotos: List<PhotoAttachmentInput>,
                                baseAttachments: List<String>?,
                            ): CachedOwnPost {
                                val nextAttachments =
                                    (keepAttachments?.map { it.fileUri } ?: emptyList()) +
                                        addPhotos.indices.map { "pubky://${user.publicKey}/pub/social/v1/files/new-$it.jpg" }
                                val nextAlts =
                                    (keepAttachments?.map { it.alt } ?: emptyList()) + addPhotos.map { it.alt }
                                return CachedOwnPost(postUri, cafe, "image", text, 200L, nextAttachments, nextAlts)
                            }

                            override suspend fun lists(
                                private: Boolean,
                                skip: List<String>,
                            ) = ListScan(
                                emptyList(),
                                emptyList(),
                                posts = if (private) emptyList() else listOf(cachedPost),
                                complete = true,
                            )

                            override suspend fun save(place: String) = CachedBookmark("", place)

                            override suspend fun unsave(place: String) = Unit

                            override fun normalize(place: String) = place
                        }
                    },
                    store =
                        object : WriteStore {
                            private val ops = mutableListOf<QueuedOp>()
                            private var seq = 0L

                            override fun queue() = ops.toList()

                            override fun enqueue(op: WriteOp) = QueuedOp(++seq, op).also { ops += it }

                            override fun remove(seq: Long) {
                                ops.removeAll { it.seq == seq }
                            }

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

                            override fun labels() = mapOf(cafe to "Café Henrici")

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
                            override fun write(bytes: ByteArray): String {
                                if (shouldThrow) throw IllegalStateException("disk full")
                                val path = "/outbox/${++writtenIndex}.photo"
                                writtenFiles[path] = bytes
                                return path
                            }

                            override fun read(path: String): ByteArray? = writtenFiles[path]

                            override fun delete(path: String) {
                                writtenFiles.remove(path)
                            }

                            override fun deleteAllBut(keep: Set<String>) = Unit
                        },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_000L },
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings() },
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

            var deliverPhoto: ((PhotoResult) -> Unit)? = null
            val photos =
                PhotoInput(
                    rememberLaunchers = { onResult ->
                        deliverPhoto = onResult
                        PhotoLaunchers(choose = { _, _ -> }, take = null)
                    },
                )
            val ui = WriteUi(controller, photos = photos)
            compose.setContent {
                CompositionLocalProvider(
                    LocalRemoteImage provides { _, _, modifier, _, _, _ ->
                        Canvas(modifier) { drawRect(Color(0xFF4D7C8A)) }
                    },
                ) {
                    PubkyMapsTheme {
                        MyPostsRoute(account = accountUi, writes = ui, onBack = {})
                    }
                }
            }
            compose.waitForIdle()
            runCurrent()

            compose.onNodeWithContentDescription("Post options").performClick()
            compose.onNodeWithText("Edit").performClick()
            compose.onNodeWithText("Edit post").assertIsDisplayed()

            compose.onNode(hasSetTextAction()).performTextReplacement("Draft caption that must stay")
            compose.onNodeWithText("Add photos").performClick()
            compose.runOnUiThread {
                deliverPhoto?.invoke(
                    PhotoResult.Ready(
                        listOf(PreparedPhoto(jpeg, "image/jpeg", 4, 3, keptLocation = false, removedLocation = false)),
                    ),
                )
            }
            compose.waitForIdle()
            compose
                .onNode(
                    SemanticsMatcher("add alt 2") {
                        it.config.getOrNull(SemanticsActions.OnClick)?.label == "Add alt text for photo 2"
                    },
                ).performClick()
            compose
                .onNode(
                    hasSetTextAction() and
                        androidx.compose.ui.test
                            .hasText(""),
                ).performTextReplacement("Sunset bench")
            compose.onNodeWithContentDescription("Done").performClick()

            // First Save fails because OutboxFiles throws: editor stays open with all user edits and shows the reason.
            compose.onNodeWithText("Save").performClick()
            compose.onNodeWithText("Save").assertIsNotEnabled()
            runCurrent()
            compose.waitForIdle()
            compose.onNodeWithText("Edit post").assertIsDisplayed()
            compose.onNodeWithText("Draft caption that must stay").assertIsDisplayed()
            compose.onNodeWithContentDescription("Remove photo 2").assertExists()
            compose.onNodeWithText("Couldn't keep the photos on this phone: disk full").assertIsDisplayed()

            // Once disk write succeeds, saving closes the editor and updates the list.
            shouldThrow = false
            compose.onNodeWithText("Save").performClick()
            runCurrent()
            compose.waitForIdle()
            compose.onAllNodesWithText("Edit post").assertCountEquals(0)
            compose.onNodeWithText("Draft caption that must stay").assertIsDisplayed()
        }

    @Test
    fun pendingPostRetryStacksCleanlyWhenNarrowAtLargeFont() {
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
                        ),
                    ),
                names = mapOf(cafe to "Café Henrici"),
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                PubkyMapsTheme {
                    Box(Modifier.width(240.dp)) {
                        MyPostsScreen(
                            state =
                                youUiState(
                                    account = AccountState.SignedIn(user, cached, Connection.Offline),
                                    own = own,
                                    placeLabel = { accountPlaceLabel(it, own.names) { s -> s } },
                                ),
                            onBack = {},
                            onOpenPlace = {},
                            onRetryWrites = {},
                            nowMillis = now,
                            timeZone = TimeZone.UTC,
                        )
                    }
                }
            }
        }
        compose.waitForIdle()

        val statusNode = compose.onNodeWithText("Not sent yet", useUnmergedTree = true)
        val statusLayouts = mutableListOf<TextLayoutResult>()
        statusNode
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(statusLayouts)
        assertEquals("Not sent yet must stay on 1 full-width line", 1, statusLayouts.single().lineCount)
        val retryBounds = compose.onAllNodesWithText("Retry")[1].getUnclippedBoundsInRoot()
        val statusBounds = statusNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Retry (${retryBounds.top}) should stack below Not sent yet (${statusBounds.bottom}) when narrow at 200 %",
            retryBounds.top >= statusBounds.bottom - 1.dp,
        )
    }
}
