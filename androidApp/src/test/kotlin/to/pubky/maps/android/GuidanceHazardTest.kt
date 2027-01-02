package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.account.PageAnswer
import to.pubky.maps.account.WebPagePlaces
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.config.AppSettings
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.HazardSpot
import to.pubky.maps.map.rememberGuidanceHazardReport
import to.pubky.maps.routing.GUIDANCE_HAZARD_CARD_TAG
import to.pubky.maps.routing.GuidanceBar
import to.pubky.maps.routing.GuidanceHazardCard
import to.pubky.maps.routing.GuidanceHazardReportUi
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.BuiltPhotoSet
import to.pubky.maps.write.BuiltWrite
import to.pubky.maps.write.CollectionRevision
import to.pubky.maps.write.HazardKind
import to.pubky.maps.write.Kept
import to.pubky.maps.write.KeptSummary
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
import to.pubky.maps.write.WriteController
import to.pubky.maps.write.WriteOp
import to.pubky.maps.write.WriteStore

/**
 * In-drive hazard reporting: **Report hazard** in the column of map buttons (never beside End), its
 * card in the bar's place with the banner in view, the picker and the public step, and system Back
 * pressed as a device does (a key event to the focused window) going one step back.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class GuidanceHazardTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val point = GeoPoint(35.68123, 139.76712)
    private var activeScope: CoroutineScope? = null

    @After
    fun tearDown() {
        activeScope?.cancel()
        activeScope = null
    }

    /**
     * Back as the device's key sends it: a key event to the focused window (a dialog's own window
     * when one is open), not a call to the activity's dispatcher.
     */
    private fun pressBack() {
        compose.waitForIdle()
        Espresso.pressBackUnconditionally()
        compose.waitForIdle()
    }

    private fun reportUi(
        picked: HazardKind? = null,
        selectingOther: Boolean = false,
        note: String = "",
        canPost: Boolean = true,
        posting: Boolean = false,
        postError: String? = null,
        unavailable: String? = null,
        onPickKind: (HazardKind) -> Unit = {},
        onBackToPicker: () -> Unit = {},
        onPost: () -> Unit = {},
        onDismiss: () -> Unit = {},
    ) = GuidanceHazardReportUi(
        point = if (unavailable == null) point else null,
        unavailable = unavailable,
        heading = 120,
        allowedKinds = HazardKind.visibleFor(allowSpeedCameras = true, allowPolice = true),
        picked = picked,
        selectingOther = selectingOther,
        note = note,
        canPost = canPost,
        posting = posting,
        postError = postError,
        onPickKind = onPickKind,
        onNoteChange = {},
        onConfirmOther = {},
        onBackToPicker = onBackToPicker,
        onPost = onPost,
        onDismiss = onDismiss,
    )

    @Test
    fun reportHazardIsNotOnTheBarBesideEnd() {
        compose.setContent {
            PubkyMapsTheme { GuidanceBar(GuidanceFixtures.ui().copy(onReportHazard = {})) }
        }
        compose.onNodeWithText("End").assertExists()
        compose.onAllNodesWithContentDescription("Report hazard").assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun reportHazardSitsOnTopOfTheMapButtonsFarFromEndAndItsCardTakesTheBarsPlace() {
        var opened = 0
        var ui by mutableStateOf(GuidanceFixtures.ui(onSearchAlongRoute = {}).copy(onReportHazard = { opened++ }))
        compose.setContent { PubkyMapsTheme { PlaceholderMap(guidance = ui) } }

        val report = compose.onNodeWithContentDescription("Report hazard").getUnclippedBoundsInRoot()
        val end = compose.onNodeWithText("End").getUnclippedBoundsInRoot()
        val voice = compose.onNodeWithContentDescription("Voice guidance", substring = true).getUnclippedBoundsInRoot()
        assertTrue("over the voice's switch, not next to End", report.bottom <= voice.top)
        assertTrue("a slip from Report never lands on End", end.top - report.bottom >= 96.dp)
        compose.onNodeWithContentDescription("Report hazard").performClick()
        assertEquals(1, opened)

        ui = ui.copy(onReportHazard = null, reportHazard = reportUi())
        compose.waitForIdle()
        compose.onNodeWithTag(GUIDANCE_HAZARD_CARD_TAG).assertExists()
        compose.onAllNodesWithText("End").assertCountEquals(0)
        compose.onAllNodesWithContentDescription("Report hazard").assertCountEquals(0)
        // The next turn's banner and the voice's switch stay in view.
        val banner = compose.onNodeWithTag("guidance-banner", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val card = compose.onNodeWithTag(GUIDANCE_HAZARD_CARD_TAG).getUnclippedBoundsInRoot()
        assertTrue("the card leaves the banner uncovered", banner.bottom <= card.top)
        compose.onNodeWithContentDescription("Voice guidance", substring = true).assertExists()
        // Search along the route would hide the banner and take the bar's place: not while the card is open.
        compose.onAllNodesWithContentDescription("Search along route").assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun deviceBackInGuidanceGoesOneStepBackThenClosesTheCardThenLeavesGuidanceAlone() {
        var picked by mutableStateOf<HazardKind?>(HazardKind.Police)
        var open by mutableStateOf(true)
        compose.setContent {
            PubkyMapsTheme {
                val card =
                    reportUi(picked = picked, onBackToPicker = { picked = null }, onDismiss = { open = false })
                        .takeIf { open }
                PlaceholderMap(guidance = GuidanceFixtures.ui(onSearchAlongRoute = {}).copy(reportHazard = card))
            }
        }
        compose.onNodeWithText("Post this hazard publicly?").assertExists()

        pressBack()
        assertEquals("one step back", null, picked)
        assertTrue(open)
        compose.onNodeWithText("Obstacle").assertExists()

        pressBack()
        assertEquals("out of the card", false, open)
        compose.onAllNodesWithTag(GUIDANCE_HAZARD_CARD_TAG).assertCountEquals(0)
        compose.onNodeWithText("End").assertExists()
    }

    @Test
    fun pickingAHazardOpensThePublicStepAndNeverPostsByItself() {
        var picked by mutableStateOf<HazardKind?>(null)
        var posted = 0
        compose.setContent {
            PubkyMapsTheme {
                GuidanceHazardCard(reportUi(picked = picked, onPickKind = { picked = it }, onPost = { posted++ }))
            }
        }
        compose.onNodeWithText("Obstacle").performClick()
        compose.waitForIdle()
        assertEquals(HazardKind.Obstacle, picked)
        assertEquals("picking a hazard must not post without explicit confirmation", 0, posted)

        compose.onNodeWithText("Post this hazard publicly?").assertExists()
        compose.onNodeWithText("At geo:35.68123,139.76712").assertExists()
        compose.onNodeWithText("Post").performClick()
        assertEquals(1, posted)
    }

    @Test
    fun deviceBackGoesOneStepBackFromThePublicStepThenClosesTheCard() {
        var picked by mutableStateOf<HazardKind?>(HazardKind.Ice)
        var dismissed = 0
        compose.setContent {
            PubkyMapsTheme {
                GuidanceHazardCard(reportUi(picked = picked, onBackToPicker = { picked = null }, onDismiss = { dismissed++ }))
            }
        }
        compose.onNodeWithText("Post this hazard publicly?").assertExists()

        pressBack()
        assertEquals(null, picked)
        assertEquals("one step back, not out of the card", 0, dismissed)
        compose.onNodeWithText("Obstacle").assertExists()

        pressBack()
        assertEquals(1, dismissed)
        assertTrue("the activity stays", !compose.activity.isFinishing)
    }

    @Test
    fun whilePostingBackAndCloseDoNothing() {
        var backs = 0
        var dismissed = 0
        compose.setContent {
            PubkyMapsTheme {
                GuidanceHazardCard(
                    reportUi(picked = HazardKind.Ice, posting = true, onBackToPicker = { backs++ }, onDismiss = { dismissed++ }),
                )
            }
        }
        compose.onNodeWithText("Post").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Close").assertIsNotEnabled()
        // Taken and ignored while the post goes out: it never falls through to what lies under the card.
        pressBack()
        assertEquals(0, backs)
        assertEquals(0, dismissed)
        assertTrue("the activity stays", !compose.activity.isFinishing)
    }

    @Test
    fun otherNeedsAValidNoteAndASignOutInBetweenSaysWhy() {
        var note by mutableStateOf("  ")
        var picked by mutableStateOf<HazardKind?>(null)
        var canPost by mutableStateOf(true)
        compose.setContent {
            PubkyMapsTheme {
                GuidanceHazardCard(reportUi(picked = picked, selectingOther = picked == null, note = note, canPost = canPost))
            }
        }
        compose.onNodeWithText("Next").assertIsNotEnabled()
        note = "Bad\u0007bell"
        compose.waitForIdle()
        compose.onNodeWithText("Control characters are not allowed").assertExists()
        compose.onNodeWithText("Next").assertIsNotEnabled()
        note = "Rockslide"
        compose.waitForIdle()
        compose.onNodeWithText("Next").assertIsEnabled()

        picked = HazardKind.Other
        canPost = false
        compose.waitForIdle()
        compose.onNodeWithText("Sign in and allow typed posts in Settings → Experimental to post hazards.").assertExists()
        compose.onAllNodesWithText("Post").assertCountEquals(0)
    }

    @Test
    fun withoutAFreshPositionTheCardOnlySaysWhy() {
        var dismissed = 0
        compose.setContent {
            PubkyMapsTheme {
                GuidanceHazardCard(
                    reportUi(unavailable = "No fresh GPS position yet. Try again once GPS finds you.", onDismiss = { dismissed++ }),
                )
            }
        }
        compose.onNodeWithText("No fresh GPS position yet. Try again once GPS finds you.").assertExists()
        compose.onAllNodesWithText("Obstacle").assertCountEquals(0)
        compose.onAllNodesWithText("Post").assertCountEquals(0)
        compose.onNodeWithText("OK").performClick()
        assertEquals(1, dismissed)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun recreatingDuringInFlightPostKeepsCardBusyAndClosesWithoutDoublePosting() {
        val scheduler = TestCoroutineScheduler()
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(scheduler))
        activeScope = scope
        val builtDrafts = mutableListOf<TypedDraft>()
        val writer = hazardTestWriteController(scope, scheduler, onBuildTypedPost = { builtDrafts += it })
        scheduler.runCurrent()

        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            PubkyMapsTheme {
                val host =
                    rememberGuidanceHazardReport(
                        guiding = true,
                        isTransit = false,
                        arrived = false,
                        writes = writer,
                        typedPosts = true,
                        typedPostsGrant = TypedPostsGrant.Allowed,
                        allowSpeedCameraHazards = true,
                        allowPoliceHazards = true,
                        readSpot = { HazardSpot.At(point, heading = 120) },
                    )
                PlaceholderMap(
                    guidance =
                        GuidanceFixtures.ui().copy(
                            onReportHazard = host.onOpen,
                            reportHazard = host.card,
                        ),
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Report hazard").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Ice").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Post this hazard publicly?").assertExists()

        // Tap Post twice before recomposition: live hazardPostId guard prevents a duplicate send.
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("Post").performClick()
        compose.onNodeWithText("Post").performClick()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(1, builtDrafts.size)
        compose.onNodeWithText("Post").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Close").assertIsNotEnabled()

        // Activity / configuration change recreates the composition mid-send with the same WriteController.
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()

        compose.onNodeWithText("Post this hazard publicly?").assertExists()
        compose.onNodeWithText("Post").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Close").assertIsNotEnabled()
        compose.onNodeWithText("Post").performClick()
        compose.waitForIdle()
        assertEquals("recreated card must stay disabled and never build a duplicate post", 1, builtDrafts.size)
        pressBack()
        compose.onNodeWithText("Post this hazard publicly?").assertExists()

        // Completing the in-flight send closes the recreated card cleanly.
        scheduler.runCurrent()
        compose.waitForIdle()
        compose.onAllNodesWithText("Post this hazard publicly?").assertCountEquals(0)
        compose.onNodeWithContentDescription("Report hazard").assertExists()
        compose.onNodeWithText("End").assertExists()
        assertEquals(1, builtDrafts.size)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun recreatingDuringInFlightFailureShowsErrorInRecreatedCardAndAllowsRetry() {
        val scheduler = TestCoroutineScheduler()
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(scheduler))
        activeScope = scope
        val builtDrafts = mutableListOf<TypedDraft>()
        var failQueue = true
        val writer =
            hazardTestWriteController(
                scope = scope,
                scheduler = scheduler,
                onBuildTypedPost = { builtDrafts += it },
                onEnqueue = { if (failQueue) throw IllegalStateException("disk full") },
            )
        scheduler.runCurrent()

        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            PubkyMapsTheme {
                val host =
                    rememberGuidanceHazardReport(
                        guiding = true,
                        isTransit = false,
                        arrived = false,
                        writes = writer,
                        typedPosts = true,
                        typedPostsGrant = TypedPostsGrant.Allowed,
                        allowSpeedCameraHazards = true,
                        allowPoliceHazards = true,
                        readSpot = { HazardSpot.At(point, heading = 120) },
                    )
                PlaceholderMap(
                    guidance =
                        GuidanceFixtures.ui().copy(
                            onReportHazard = host.onOpen,
                            reportHazard = host.card,
                        ),
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Report hazard").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Ice").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Post").performClick()
        compose.waitForIdle()
        assertEquals(1, builtDrafts.size)

        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        compose.onNodeWithText("Post").assertIsNotEnabled()

        // First send fails on IO after recreation: recreated card shows the error and unlocks retry.
        scheduler.runCurrent()
        compose.waitForIdle()
        compose.onNodeWithText("Could not post the hazard right now.").assertExists()
        compose.onNodeWithText("Post").assertIsEnabled()

        failQueue = false
        compose.onNodeWithText("Post").performClick()
        compose.waitForIdle()
        scheduler.runCurrent()
        compose.waitForIdle()
        assertEquals(2, builtDrafts.size)
        compose.onAllNodesWithText("Post this hazard publicly?").assertCountEquals(0)
        compose.onNodeWithText("End").assertExists()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun endingGuidanceOrDisablingKindMidSendKeepsStateConsistent() {
        val scheduler = TestCoroutineScheduler()
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(scheduler))
        activeScope = scope
        val writer = hazardTestWriteController(scope, scheduler)
        scheduler.runCurrent()

        var guiding by mutableStateOf(true)
        var allowPolice by mutableStateOf(true)
        compose.setContent {
            PubkyMapsTheme {
                val host =
                    rememberGuidanceHazardReport(
                        guiding = guiding,
                        isTransit = false,
                        arrived = false,
                        writes = writer,
                        typedPosts = true,
                        typedPostsGrant = TypedPostsGrant.Allowed,
                        allowSpeedCameraHazards = true,
                        allowPoliceHazards = allowPolice,
                        readSpot = { HazardSpot.At(point, heading = 120) },
                    )
                PlaceholderMap(
                    guidance =
                        GuidanceFixtures.ui().copy(
                            onReportHazard = host.onOpen,
                            reportHazard = host.card,
                        ),
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Report hazard").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Police").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Post").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Post").assertIsNotEnabled()

        // Toggling Police off mid-send must keep the busy confirmation card intact until completion.
        allowPolice = false
        compose.waitForIdle()
        compose.onNodeWithText("Post this hazard publicly?").assertExists()
        compose.onNodeWithText("Post").assertIsNotEnabled()

        // Ending guidance mid-send closes the card and clears the tracked report; a fresh drive opens clean.
        guiding = false
        compose.waitForIdle()
        assertNull(writer.hazardReport.value)
        scheduler.runCurrent()
        assertNull(writer.hazardReport.value)

        guiding = true
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Report hazard").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Obstacle").assertExists()
        compose.onAllNodesWithText("Post this hazard publicly?").assertCountEquals(0)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal fun hazardTestWriteController(
    scope: CoroutineScope,
    scheduler: TestCoroutineScheduler,
    onBuildTypedPost: (TypedDraft) -> Unit = {},
    onEnqueue: (WriteOp) -> Unit = {},
): WriteController {
    val me = "o1gg96ewuojmopcjbz8895478wdtxtzzuxnfjjz8o8e77csa1ngo"
    val account =
        MutableStateFlow<AccountState>(
            AccountState.SignedIn(
                user = AccountUser(me, "Ada"),
                cached = CachedAccount(me, "Ada", 1_000L, emptyList<CachedTag>(), emptyList<CachedBookmark>()),
                connection = Connection.Online,
            ),
        )
    val writes =
        object : PubkyWrites {
            override suspend fun tag(
                place: String,
                label: String,
            ) = CachedTag("/pub/social/v1/tags/1.json", place, label, 1L)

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
            ) = OwnList(listUri, Kept.Public, "L", emptyList())

            override suspend fun editListMany(
                listUri: String,
                places: List<String>,
                remove: Boolean,
            ) = OwnList(listUri, Kept.Public, "L", emptyList())

            override suspend fun reviseList(
                listUri: String,
                revision: CollectionRevision,
            ) = OwnList(listUri, Kept.Public, "L", emptyList())

            override suspend fun deleteList(listUri: String) = Unit

            override suspend fun lists(
                private: Boolean,
                skip: List<String>,
            ) = ListScan(emptyList(), emptyList())

            override suspend fun save(place: String) = CachedBookmark("/priv/social/v1/bookmarks/1.json", place)

            override suspend fun unsave(place: String) = Unit

            override fun normalize(place: String) = place
        }
    var nextSeq = 0L
    val store =
        object : WriteStore {
            override fun queue() = emptyList<QueuedOp>()

            override fun enqueue(op: WriteOp): QueuedOp {
                onEnqueue(op)
                return QueuedOp(++nextSeq, op)
            }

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
        io = StandardTestDispatcher(scheduler),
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
}
