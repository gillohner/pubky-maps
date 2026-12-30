package to.pubky.maps.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
import to.pubky.maps.account.CoreFailure
import to.pubky.maps.account.WebPagePlaces
import to.pubky.maps.config.AppSettings
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.osm.NotePage
import to.pubky.maps.osm.NoteTarget
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.BuiltPhotoSet
import to.pubky.maps.write.BuiltWrite
import to.pubky.maps.write.CollectionRevision
import to.pubky.maps.write.FactLinkKind
import to.pubky.maps.write.FoundChoices
import to.pubky.maps.write.ListScan
import to.pubky.maps.write.OutboxFiles
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.PhoneData
import to.pubky.maps.write.PhoneSaved
import to.pubky.maps.write.PhoneStore
import to.pubky.maps.write.PhotoAttachmentInput
import to.pubky.maps.write.PubkyWrites
import to.pubky.maps.write.QueuedOp
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.write.TypedForm
import to.pubky.maps.write.TypedKind
import to.pubky.maps.write.TypedPostPage
import to.pubky.maps.write.TypedPostRoute
import to.pubky.maps.write.WriteController
import to.pubky.maps.write.WriteOp
import to.pubky.maps.write.WriteStore
import to.pubky.maps.write.WriteTarget

/**
 * The button at the end of a write page's bar (Post, Send) ends 16 dp from the screen's edge (the
 * fields' margin on a phone), at the normal font and at Android's largest (200 %) on a 360 dp phone,
 * instead of sitting 4 dp from it; on a tablet the bar is centred with the fields, so Post or Send
 * ends and Close starts where the text field does, not at the screen's edges. Native graphics, so
 * text is measured with real fonts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class WritePageActionTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(
        fontScale: Float = 1f,
        page: @Composable () -> Unit,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                PubkyMapsTheme { page() }
            }
        }
    }

    private val typedPost: @Composable () -> Unit = {
        TypedPostPage(
            placeName = "Conditorei Schober",
            form = TypedForm(kind = TypedKind.Rating, rating = 8),
            onFormChange = {},
            choices = FoundChoices(osmArea = false, point = null),
            grant = TypedPostsGrant.Allowed,
            onPost = {},
            onSignInAgain = {},
            onClose = {},
        )
    }

    @Composable
    private fun note() =
        NotePage(
            NoteTarget(GeoPoint(47.3722, 8.5446), "Conditorei Schober"),
            "",
            onTextChange = {},
            send = null,
            onSend = {},
            onClose = {},
        )

    /** The gap between [button]'s end and the screen's right edge. */
    private fun endGap(button: String): Dp {
        val screen = compose.onRoot().getUnclippedBoundsInRoot()
        return screen.right - compose.onNodeWithText(button).getUnclippedBoundsInRoot().right
    }

    private fun assertEndGap16(button: String) = assertEquals(16f, endGap(button).value, 0.5f)

    @Test
    fun postKeepsThePageMargin() {
        show(page = typedPost)
        assertEndGap16("Post")
    }

    @Test
    fun postLinesUpWithTheTextField() {
        show(page = typedPost)
        val field = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        assertEquals(
            field.right.value,
            compose
                .onNodeWithText("Post")
                .getUnclippedBoundsInRoot()
                .right.value,
            0.5f,
        )
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp")
    fun postKeepsThePageMarginAtTheLargestFont() {
        show(fontScale = 2f, page = typedPost)
        assertEndGap16("Post")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun onATabletPostEndsAndCloseStartsWithTheTextField() {
        show(page = typedPost)
        val field = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        val postButton = compose.onNodeWithText("Post").getUnclippedBoundsInRoot()
        // Close's 24 dp icon is centred in its button.
        val close = compose.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot()
        val closeIconStart = (close.left + close.right) / 2 - 12.dp
        assertEquals(field.right.value, postButton.right.value, 0.5f)
        assertEquals(field.left.value, closeIconStart.value, 0.5f)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun onATabletASendLinesUpWithTheNotesField() {
        show { note() }
        val field = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        assertEquals(
            field.right.value,
            compose
                .onNodeWithText("Send")
                .getUnclippedBoundsInRoot()
                .right.value,
            0.5f,
        )
    }

    @Test
    fun aNotesSendKeepsThePageMargin() {
        show { note() }
        assertEndGap16("Send")
    }

    @Test
    fun conditionStartsWithoutASelectionWhenPlaceHasNoKnownTag() {
        var closed = 0
        val controller = routeController(buildRefused = false)
        show {
            TypedPostRoute(
                writes = controller,
                target = WriteTarget("https://www.openstreetmap.org/node/1", "Unknown place", GeoPoint(47.37, 8.54)),
                grant = TypedPostsGrant.Allowed,
                onSignInAgain = {},
                onClose = { closed++ },
            )
        }
        compose.onNodeWithText("Condition").performClick()
        compose.onNodeWithText("Post").assertIsNotEnabled()
        compose.onNodeWithText("Toilet").performClick()
        compose.onNodeWithText("Post").assertIsEnabled()
        assertEquals(0, closed)
    }

    @Test
    fun conditionPrefillsFromKeptDetailsFactsWhenKnown() {
        val controller = routeController(buildRefused = false)
        show {
            TypedPostRoute(
                writes = controller,
                target = WriteTarget("https://www.openstreetmap.org/node/2", "Public toilet", GeoPoint(47.37, 8.54)),
                grant = TypedPostsGrant.Allowed,
                onSignInAgain = {},
                onClose = {},
                placeFacts = mapOf("amenity" to "toilets"),
            )
        }
        compose.onNodeWithText("Condition").performClick()
        compose.onNodeWithText("Post").assertIsEnabled()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun typedPostRouteStaysOpenWhenCoreRefusesDraft() =
        runTest {
            var closed = 0
            val dispatcher = StandardTestDispatcher(testScheduler)
            val controller = routeController(buildRefused = true, scope = backgroundScope, io = dispatcher)
            show {
                TypedPostRoute(
                    writes = controller,
                    target = WriteTarget("https://www.openstreetmap.org/node/1", "Conditorei Schober", GeoPoint(47.3722, 8.5446)),
                    grant = TypedPostsGrant.Allowed,
                    onSignInAgain = {},
                    onClose = { closed++ },
                )
            }
            runCurrent()
            compose.onNodeWithText("Note (optional)").performTextInput("Keep this note")
            compose.onNodeWithText("Post").performClick()
            runCurrent()
            compose.waitForIdle()
            assertEquals(0, closed)
            compose.onNodeWithText("Add a typed post").assertExists()
            compose.onNodeWithText("Keep this note").assertExists()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun addLinkModeOpensFactsFocusedAndPostsNormalizedOsmKey() =
        runTest {
            var closed = 0
            val builtDrafts = mutableListOf<TypedDraft>()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val controller =
                routeController(
                    buildRefused = false,
                    scope = backgroundScope,
                    io = dispatcher,
                    onBuildTypedPost = { builtDrafts += it },
                )
            show {
                TypedPostRoute(
                    writes = controller,
                    target = WriteTarget("https://www.openstreetmap.org/node/1", "Conditorei Schober", GeoPoint(47.3722, 8.5446)),
                    grant = TypedPostsGrant.Allowed,
                    onSignInAgain = {},
                    onClose = { closed++ },
                    initialKind = TypedKind.Facts,
                    focusLink = true,
                )
            }
            runCurrent()
            compose.onNodeWithText("Website address").assertExists()
            compose.onNodeWithText("Post").assertIsNotEnabled()

            compose.onNodeWithText("Instagram").performClick()
            compose.onNodeWithText(FactLinkKind.Instagram.fieldLabel).performTextInput("bad link")
            compose.onNodeWithText("Enter an Instagram link or @handle").assertExists()
            compose.onNodeWithText("Post").assertIsNotEnabled()

            compose.onNodeWithContentDescription("Clear link").performClick()
            compose.onNodeWithText(FactLinkKind.Instagram.fieldLabel).performTextInput("@cafe_zurich")
            compose.onNodeWithText("https://www.instagram.com/cafe_zurich/").assertExists()
            compose.onNodeWithText("Post").assertIsEnabled()

            compose.onNodeWithText("Post").performClick()
            runCurrent()
            compose.waitForIdle()

            assertEquals(1, closed)
            assertEquals(
                listOf(TypedDraft.Facts(tags = mapOf("contact:instagram" to "https://www.instagram.com/cafe_zurich/"), note = null)),
                builtDrafts,
            )
        }

    @Test
    fun publicIconKeeps18DpAtNormalFontAndScalesWithFontSizeAt200Percent() {
        var fontScale by mutableStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                PubkyMapsTheme { typedPost() }
            }
        }
        val normalBounds = compose.onNodeWithContentDescription("Posts are public").getUnclippedBoundsInRoot()
        assertEquals(18f, (normalBounds.right - normalBounds.left).value, 0.5f)
        assertEquals(18f, (normalBounds.bottom - normalBounds.top).value, 0.5f)

        compose.runOnUiThread { fontScale = 2f }
        compose.waitForIdle()
        val largeBounds = compose.onNodeWithContentDescription("Posts are public").getUnclippedBoundsInRoot()
        assertEquals(30f, (largeBounds.right - largeBounds.left).value, 1f)
        assertEquals(30f, (largeBounds.bottom - largeBounds.top).value, 1f)
        val postBounds = compose.onNodeWithText("Post").getBoundsInRoot()
        assertTrue("expected public icon left of Post ($largeBounds vs $postBounds)", largeBounds.right <= postBounds.left + 0.5.dp)
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp")
    fun typedPostPublicIconAndPostKeepMarginOnNarrowPhoneAt200PercentFont() {
        show(fontScale = 2f, page = typedPost)
        assertEndGap16("Post")
        val largeBounds = compose.onNodeWithContentDescription("Posts are public").getUnclippedBoundsInRoot()
        assertEquals(30f, (largeBounds.right - largeBounds.left).value, 1f)
        val titleBounds = compose.onNodeWithText("Add a typed post").getBoundsInRoot()
        val postBounds = compose.onNodeWithText("Post").getBoundsInRoot()
        assertTrue("expected title ($titleBounds) left of public icon ($largeBounds)", titleBounds.right <= largeBounds.left + 0.5.dp)
        assertTrue("expected public icon ($largeBounds) left of Post ($postBounds)", largeBounds.right <= postBounds.left + 0.5.dp)
    }

    private fun routeController(
        buildRefused: Boolean,
        scope: kotlinx.coroutines.CoroutineScope = TestScope(),
        io: kotlinx.coroutines.CoroutineDispatcher = StandardTestDispatcher(),
        onBuildTypedPost: (TypedDraft) -> Unit = {},
    ): WriteController {
        val pk = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
        val account =
            MutableStateFlow<AccountState>(
                AccountState.SignedIn(
                    AccountUser(pk, "Ada"),
                    to.pubky.maps.cache
                        .CachedAccount(pk, "Ada", 1L, emptyList(), emptyList()),
                    Connection.Online,
                ),
            )
        val writes =
            object : PubkyWrites {
                override suspend fun tag(
                    place: String,
                    label: String,
                ) = to.pubky.maps.cache
                    .CachedTag("/pub/social/v1/tags/1.json", place, label, 1L)

                override suspend fun untag(
                    place: String,
                    label: String,
                ) = Unit

                override fun buildPost(
                    author: String,
                    place: String,
                    text: String,
                ) = BuiltWrite("", "", "")

                override val maxPhotoAttachments: Int = 10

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
                ): BuiltWrite {
                    if (buildRefused) throw CoreFailure.Other("refused by core")
                    onBuildTypedPost(draft)
                    return BuiltWrite("/pub/maps/v1/posts/1/1.json", "pubky://$author/pub/maps/v1/posts/1", "{}")
                }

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
                ) = OwnList(listUri, to.pubky.maps.write.Kept.Public, "L", emptyList())

                override suspend fun editListMany(
                    listUri: String,
                    places: List<String>,
                    remove: Boolean,
                ) = OwnList(listUri, to.pubky.maps.write.Kept.Public, "L", emptyList())

                override suspend fun reviseList(
                    listUri: String,
                    revision: CollectionRevision,
                ) = OwnList(listUri, to.pubky.maps.write.Kept.Public, "L", emptyList())

                override suspend fun deleteList(listUri: String) = Unit

                override suspend fun lists(
                    private: Boolean,
                    skip: List<String>,
                ) = ListScan(emptyList(), emptyList())

                override suspend fun save(place: String) =
                    to.pubky.maps.cache
                        .CachedBookmark("/priv/social/v1/bookmarks/1.json", place)

                override suspend fun unsave(place: String) = Unit

                override fun normalize(place: String) = place
            }
        val store =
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

                override fun summaries() = emptyMap<String, to.pubky.maps.write.KeptSummary>()

                override fun putSummary(
                    place: String,
                    summary: to.pubky.maps.write.KeptSummary,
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
            }
        val phone =
            object : PhoneStore {
                override fun read() = PhoneData()

                override fun save(saved: PhoneSaved) = Unit

                override fun unsave(place: String) = Unit

                override fun putList(list: OwnList) = Unit

                override fun deleteList(uri: String) = Unit

                override fun putPointPlace(place: String) = Unit

                override fun deletePointPlace(place: String) = Unit

                override fun flag(name: String) = true

                override fun setFlag(name: String) = Unit

                override fun putHiddenOverture(ovId: String) = Unit

                override fun deleteHiddenOverture(ovId: String) = Unit
            }
        val files =
            object : OutboxFiles {
                override fun write(bytes: ByteArray) = ""

                override fun read(path: String): ByteArray? = null

                override fun delete(path: String) = Unit

                override fun deleteAllBut(keep: Set<String>) = Unit
            }
        return WriteController(
            writes = { writes },
            store = store,
            phone = phone,
            files = files,
            account = account,
            updateAccount = {},
            refreshAccount = {},
            settings = { AppSettings(typedPosts = true) },
            scope = scope,
            io = io,
            now = { 1_000L },
            webPages =
                object : WebPagePlaces {
                    override fun needsCard(target: String) = false

                    override suspend fun known(uri: String): to.pubky.maps.account.PageAnswer? = null

                    override suspend fun forget() = Unit

                    override suspend fun askAgain() = Unit

                    override suspend fun isPlace(uri: String): Boolean? = null

                    override suspend fun save() = Unit
                },
        )
    }
}
