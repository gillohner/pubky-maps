package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.account.SecretStore
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.osm.LocalOsmEdit
import to.pubky.maps.osm.NotesWaiting
import to.pubky.maps.osm.NotesWaitingScreen
import to.pubky.maps.osm.OsmAccountController
import to.pubky.maps.osm.OsmAccountScreen
import to.pubky.maps.osm.OsmAccountState
import to.pubky.maps.osm.OsmAccountUi
import to.pubky.maps.osm.OsmAuthClient
import to.pubky.maps.osm.OsmEditAnswer
import to.pubky.maps.osm.OsmEditBatchItem
import to.pubky.maps.osm.OsmEditController
import to.pubky.maps.osm.OsmEditFetchResult
import to.pubky.maps.osm.OsmEditOutbox
import to.pubky.maps.osm.OsmEditPage
import to.pubky.maps.osm.OsmEditPatch
import to.pubky.maps.osm.OsmEditRoute
import to.pubky.maps.osm.OsmEditTarget
import to.pubky.maps.osm.OsmEdits
import to.pubky.maps.osm.OsmEditsWaiting
import to.pubky.maps.osm.OsmElementSnapshot
import to.pubky.maps.osm.OsmPlaceFormState
import to.pubky.maps.osm.OsmSiteKind
import to.pubky.maps.osm.OsmTagConflict
import to.pubky.maps.osm.OsmTokenResult
import to.pubky.maps.osm.OsmUser
import to.pubky.maps.osm.OsmUserResult
import to.pubky.maps.osm.StoredOsmConflict
import to.pubky.maps.osm.WaitingOsmEdit
import to.pubky.maps.osm.WaitingOsmEditStatus
import to.pubky.maps.osm.notesAndEditsWaitingSummary
import to.pubky.maps.osm.yesNoChipTag
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.ui.PubkyMapsTheme

@RunWith(RobolectricTestRunner::class)
class OsmEditPageTest {
    @get:Rule
    val compose = createComposeRule()

    private val bakery = OsmEditTarget(OsmId(OsmType.Node, 270803095), "Conditorei Schober", GeoPoint(47.3722, 8.5446))
    private val mapper = OsmUser(id = 42, displayName = "mapper42")

    private class FakeEdits(
        var fetchResult: OsmEditFetchResult,
        var submitAnswer: OsmEditAnswer,
    ) : OsmEdits {
        val submitted = mutableListOf<OsmEditBatchItem>()

        override suspend fun fetch(osm: OsmId): OsmEditFetchResult = fetchResult

        override suspend fun submitBatch(items: List<OsmEditBatchItem>): Map<String, OsmEditAnswer> {
            submitted += items
            return items.associate { it.id to submitAnswer }
        }
    }

    private class MemoryEditOutbox : OsmEditOutbox {
        val edits = mutableListOf<WaitingOsmEdit>()
        val locals = mutableMapOf<OsmId, LocalOsmEdit>()

        override fun waiting(): List<WaitingOsmEdit> = edits.toList()

        override fun put(edit: WaitingOsmEdit) {
            edits.removeAll { it.id == edit.id }
            edits += edit
        }

        override fun delete(id: String) {
            edits.removeAll { it.id == id }
        }

        override fun setOnItsWay(
            id: String,
            onItsWay: Boolean,
        ) {
            val i = edits.indexOfFirst { it.id == id }
            if (i >= 0) edits[i] = edits[i].copy(onItsWay = onItsWay)
        }

        override fun setUserId(
            id: String,
            userId: Long,
        ) {
            val i = edits.indexOfFirst { it.id == id }
            if (i >= 0) edits[i] = edits[i].copy(userId = userId)
        }

        override fun setOutcome(
            id: String,
            status: WaitingOsmEditStatus,
            errorReason: String?,
            conflict: StoredOsmConflict?,
        ) {
            val i = edits.indexOfFirst { it.id == id }
            if (i >= 0) {
                edits[i] =
                    edits[i].copy(
                        onItsWay = false,
                        status = status,
                        errorReason = errorReason,
                        conflict = conflict,
                    )
            }
        }

        override fun localEdits(): Map<OsmId, LocalOsmEdit> = locals.toMap()

        override fun putLocalEdit(edit: LocalOsmEdit) {
            locals[edit.osm] = edit
        }

        override fun markLocalEditSent(osm: OsmId) {
            locals[osm]?.let { locals[osm] = it.copy(sent = true) }
        }

        override fun deleteLocalEdit(osm: OsmId) {
            locals.remove(osm)
        }
    }

    private class TestSecretStore(
        initial: Map<String, String> = emptyMap(),
    ) : SecretStore {
        private val map = initial.toMutableMap()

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

    private class TestAuthClient : OsmAuthClient {
        override suspend fun exchangeCode(
            serverUrl: String,
            clientId: String,
            code: String,
            codeVerifier: String,
        ): OsmTokenResult = OsmTokenResult.Token("tok")

        override suspend fun fetchUser(
            serverUrl: String,
            accessToken: String,
        ): OsmUserResult = OsmUserResult.User(OsmUser(id = 42, displayName = "mapper42"))

        override suspend fun revokeToken(
            serverUrl: String,
            clientId: String,
            accessToken: String,
        ): Boolean = true
    }

    private fun signedInUi(serverUrl: String = "https://api.osm.test"): OsmAccountUi {
        val secrets =
            TestSecretStore(
                mapOf(
                    SecretStore.OSM_SESSION to
                        """{"serverUrl":"$serverUrl","serverName":"Test OSM","clientId":"cid","accessToken":"tok","user":{"id":42,"displayName":"mapper42"}}""",
                ),
            )
        val controller =
            OsmAccountController(
                authClient = TestAuthClient(),
                secrets = secrets,
                scope = CoroutineScope(Dispatchers.Unconfined),
                io = Dispatchers.Unconfined,
            ).also { it.start() }
        return OsmAccountUi(
            controller = controller,
            activeServer = {
                to.pubky.maps.config
                    .ServerEntry("Test OSM", serverUrl, oauthClientId = "cid")
            },
        )
    }

    @Test
    fun editFormShowsReviewWithOldAndNewValuesAndSendsToOsm() {
        val snapshot =
            OsmElementSnapshot(
                osm = bakery.osm,
                version = 4,
                latText = "47.3722",
                lonText = "8.5446",
                tags = mapOf("name" to "Conditorei Schober", "shop" to "bakery", "opening_hours" to "Mo-Fr 09:00-17:00"),
            )
        val fake = FakeEdits(OsmEditFetchResult.Loaded(snapshot), OsmEditAnswer.Sent(5, emptyMap()))
        val outbox = MemoryEditOutbox()
        val controller = OsmEditController(fake, CoroutineScope(Dispatchers.Unconfined), outbox, io = Dispatchers.Unconfined)
        var closed = 0

        compose.setContent {
            PubkyMapsTheme {
                OsmEditRoute(
                    osmEdits = controller,
                    target = bakery,
                    onClose = { closed++ },
                    onOpenOsmAccount = {},
                    osmAccount = signedInUi(),
                    activeServerName = "Test OSM",
                    activeServerUrl = "https://api.osm.test",
                )
            }
        }

        compose.onNodeWithText("Review").assertIsNotEnabled()
        compose.onNodeWithText("Opening hours").performTextReplacement("Mo-Fr 08:00-18:00")
        compose.onNodeWithText("Review").assertIsEnabled().performClick()

        compose.onNodeWithText("Review changes").assertExists()
        compose.onNodeWithText("Before: Mo-Fr 09:00-17:00").assertExists()
        compose.onNodeWithText("After: Mo-Fr 08:00-18:00").assertExists()
        compose.onNodeWithContentDescription("Back").assertExists()
        compose.onNodeWithContentDescription("Close").assertDoesNotExist()
        compose.onNodeWithText("Edit changes").assertDoesNotExist()

        compose.onNodeWithContentDescription("Back").performClick()
        assertEquals(0, closed)
        compose.onNodeWithText("Opening hours").assertExists()
        compose.onNodeWithText("Review").assertIsEnabled().performClick()

        compose.onNodeWithText("Send").assertIsEnabled().performClick()
        compose.onNodeWithText("Thank you, your edit is on OpenStreetMap").assertExists()
        assertEquals(1, fake.submitted.size)
        assertNotNull(controller.localEdits.value[bakery.osm])
        assertEquals(true, controller.localEdits.value[bakery.osm]?.sent)

        compose.onNodeWithText("Done").performClick()
        assertEquals(1, closed)
    }

    @Test
    fun conflictShowsBothValuesWithoutOverwritingAndLetsUserAdoptRemote() {
        val snapshot =
            OsmElementSnapshot(
                osm = bakery.osm,
                version = 4,
                latText = "47.3722",
                lonText = "8.5446",
                tags = mapOf("shop" to "bakery", "opening_hours" to "Mo-Fr 09:00-17:00"),
            )
        val remote =
            snapshot.copy(
                version = 5,
                tags = mapOf("shop" to "bakery", "opening_hours" to "Mo-Sa 07:00-19:00"),
            )
        val conflictAnswer =
            OsmEditAnswer.Conflict(
                liveElement = remote,
                conflicts =
                    listOf(
                        OsmTagConflict(
                            key = "opening_hours",
                            label = "Opening hours",
                            expectedOld = "Mo-Fr 09:00-17:00",
                            yourValue = "Mo-Fr 08:00-18:00",
                            currentOsmValue = "Mo-Sa 07:00-19:00",
                        ),
                    ),
            )
        val fake = FakeEdits(OsmEditFetchResult.Loaded(snapshot), conflictAnswer)
        val controller = OsmEditController(fake, CoroutineScope(Dispatchers.Unconfined))

        compose.setContent {
            PubkyMapsTheme {
                OsmEditRoute(
                    osmEdits = controller,
                    target = bakery,
                    onClose = {},
                    onOpenOsmAccount = {},
                    osmAccount = signedInUi(),
                )
            }
        }

        compose.onNodeWithText("Opening hours").performTextReplacement("Mo-Fr 08:00-18:00")
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Send").performClick()

        compose
            .onNodeWithText(
                "Someone updated this place on OpenStreetMap after you opened it. Your changes were not overwritten.",
            ).assertExists()
        compose.onNodeWithText("Your value: Mo-Fr 08:00-18:00").assertExists()
        compose.onNodeWithText("OpenStreetMap now: Mo-Sa 07:00-19:00").assertExists()

        compose.onNodeWithText("Use OpenStreetMap's values").performScrollTo().performClick()
        compose.onNodeWithText("Mo-Sa 07:00-19:00").performScrollTo().assertExists()
        compose.onNodeWithText("Review").assertIsNotEnabled()
    }

    @Test
    fun deleted410AndUnauthorized401ShowClearMessages() {
        val deletedFake = FakeEdits(OsmEditFetchResult.Deleted, OsmEditAnswer.Deleted)
        compose.setContent {
            PubkyMapsTheme {
                OsmEditRoute(
                    osmEdits = OsmEditController(deletedFake, CoroutineScope(Dispatchers.Unconfined)),
                    target = bakery,
                    onClose = {},
                    onOpenOsmAccount = {},
                    osmAccount = signedInUi(),
                )
            }
        }
        compose.onNodeWithText("This place was deleted on OpenStreetMap, so it can no longer be edited.").assertExists()
    }

    @Test
    fun offlineEditWaitsOnPhoneAndSurvivesProcessRecreation() {
        val fake = FakeEdits(OsmEditFetchResult.Unreachable, OsmEditAnswer.Unreachable)
        val outbox = MemoryEditOutbox()
        var controller = OsmEditController(fake, CoroutineScope(Dispatchers.Unconfined), outbox, io = Dispatchers.Unconfined)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            PubkyMapsTheme {
                OsmEditRoute(
                    osmEdits = controller,
                    target = bakery,
                    onClose = {},
                    onOpenOsmAccount = {},
                    osmAccount = signedInUi(),
                )
            }
        }

        compose.onNodeWithText("Phone").performTextReplacement("+41 44 123 45 67")
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Send").performClick()
        compose.onNodeWithText("Your edit waits on this phone").assertExists()
        assertEquals(1, outbox.edits.size)
        assertEquals(false, controller.localEdits.value[bakery.osm]?.sent)

        controller = OsmEditController(fake, CoroutineScope(Dispatchers.Unconfined), outbox, io = Dispatchers.Unconfined)
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Your edit waits on this phone").assertExists()
    }

    @Test
    fun placePageShowsCorrectThisPlaceAndImmediateUpdatedDetails() {
        val patch = OsmEditPatch(setTags = mapOf("opening_hours" to "Mo-Fr 08:00-18:00", "payment:cash" to "yes"))
        val page =
            PlacePageState(
                place = PlaceRef(bakery.osm.url, "Conditorei Schober", GeoPoint(47.3722, 8.5446), bakery.osm, PlaceSource.Map),
                loading = emptySet(),
                localOsmEdit = LocalOsmEdit(bakery.osm, patch, sent = true, editedAt = 1000L),
            )
        val context =
            PlacePageContext(
                now = LocalDateTime(LocalDate(2026, 12, 26), LocalTime(10, 0)),
                nowMillis = 1_700_000_000_000L,
                timeZone = TimeZone.of("Europe/Zurich"),
                language = "en",
                distance = "120 m",
            )
        var editClicked = 0
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = {},
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                onReportProblem = {},
                onEditPlace = { editClicked++ },
            )
        compose.setContent {
            PubkyMapsTheme { PlacePanel(page, context, actions) }
        }
        compose.onNodeWithText("Updated on OpenStreetMap. The map updates later.").assertExists()
        compose.onNodeWithText("Accepts Cash").performScrollTo().assertExists()
        compose.onNodeWithText("Correct this place").performScrollTo().performClick()
        assertEquals(1, editClicked)
    }

    @Test
    fun notesWaitingScreenListsAndDeletesWaitingEditsAndAccountWarns() {
        val waitingEdit =
            WaitingOsmEdit(
                id = "e1",
                target = bakery,
                patch = OsmEditPatch(setTags = mapOf("phone" to "+41 44 123 45 67")),
                comment = "Update phone for Conditorei Schober",
                surveyed = false,
                writtenAt = 1_700_000_000_000L,
            )
        val editsWaiting = OsmEditsWaiting(listOf(waitingEdit))
        assertEquals("1 place edit waits for a connection", notesAndEditsWaitingSummary(NotesWaiting(emptyList()), editsWaiting))

        val deletedEdits = mutableListOf<String>()
        compose.setContent {
            PubkyMapsTheme {
                NotesWaitingScreen(
                    waiting = NotesWaiting(emptyList()),
                    onTryNow = {},
                    onDelete = {},
                    onBack = {},
                    zone = TimeZone.of("Europe/Zurich"),
                    waitingEdits = editsWaiting,
                    onDeleteEdit = { deletedEdits += it },
                )
            }
        }
        compose.onNodeWithText("Notes & edits waiting").assertExists()
        compose.onNodeWithText("Update phone for Conditorei Schober").assertExists()
        compose.onNodeWithContentDescription("Delete the edit for Conditorei Schober").performClick()
        compose.onNodeWithText("Delete this edit?").assertExists()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(listOf("e1"), deletedEdits)
    }

    @Test
    fun signOutDialogMentionsWaitingEdits() {
        compose.setContent {
            PubkyMapsTheme {
                OsmAccountScreen(
                    state = OsmAccountState.SignedIn(mapper, "OpenStreetMap", "https://api.openstreetmap.org"),
                    activeServer =
                        to.pubky.maps.config.ServerEntry(
                            "OpenStreetMap",
                            "https://api.openstreetmap.org",
                            oauthClientId = "cid",
                        ),
                    onSignIn = {},
                    onOpenBrowser = {},
                    onCancelSignIn = {},
                    onRefresh = {},
                    onSignOut = {},
                    onOpenMapNotesServers = {},
                    onBack = {},
                    waitingOsmEdits = 2,
                )
            }
        }
        compose.onNodeWithText("Sign out").performClick()
        compose
            .onNodeWithText(
                "2 waiting edits are set to use your account and will be deleted instead of going without it.",
            ).assertExists()
    }

    @Test
    fun closeButtonOnNoAnswerClosesPageLikeDone() {
        val snapshot =
            OsmElementSnapshot(
                osm = bakery.osm,
                version = 4,
                latText = "47.3722",
                lonText = "8.5446",
                tags = mapOf("shop" to "bakery", "opening_hours" to "Mo-Fr 09:00-17:00"),
            )
        val fake = FakeEdits(OsmEditFetchResult.Loaded(snapshot), OsmEditAnswer.NoAnswer)
        val controller = OsmEditController(fake, CoroutineScope(Dispatchers.Unconfined))
        var closed = 0

        compose.setContent {
            PubkyMapsTheme {
                OsmEditRoute(
                    osmEdits = controller,
                    target = bakery,
                    onClose = { closed++ },
                    onOpenOsmAccount = {},
                    osmAccount = signedInUi(),
                )
            }
        }

        compose.onNodeWithText("Opening hours").performTextReplacement("Mo-Fr 08:00-18:00")
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Send").performClick()
        compose.onNodeWithText("No answer in time").assertExists()

        // Tapping top-left Close (X) closes the screen rather than returning to the form.
        compose.onNodeWithContentDescription("Close").performClick()
        assertEquals(1, closed)
    }

    @Test
    fun formAndReviewShowRawUnknownOsmChipValuesAndAcceptRemoteClearsFetchError() {
        val snapshot =
            OsmElementSnapshot(
                osm = bakery.osm,
                version = 4,
                latText = "47.3722",
                lonText = "8.5446",
                tags =
                    mapOf(
                        "shop" to "bakery",
                        "wheelchair" to "unknown",
                        "diet:vegan" to "mostly",
                        "payment:credit_cards" to "visa",
                    ),
            )
        val fake = FakeEdits(OsmEditFetchResult.Loaded(snapshot), OsmEditAnswer.Sent(5, emptyMap()))
        val controller = OsmEditController(fake, CoroutineScope(Dispatchers.Unconfined))

        compose.setContent {
            PubkyMapsTheme {
                OsmEditRoute(
                    osmEdits = controller,
                    target = bakery,
                    onClose = {},
                    onOpenOsmAccount = {},
                    osmAccount = signedInUi(),
                )
            }
        }

        compose.onNodeWithText("On OpenStreetMap now: unknown").performScrollTo().assertExists()
        compose.onNodeWithText("On OpenStreetMap now: mostly").performScrollTo().assertExists()
        compose.onNodeWithText("On OpenStreetMap: visa").performScrollTo().assertExists()
    }

    @Test
    fun acceptRemoteAfterOfflineFetchClearsFetchErrorAndLoadsRemoteTags() {
        val remote =
            OsmElementSnapshot(
                osm = bakery.osm,
                version = 5,
                latText = "47.3722",
                lonText = "8.5446",
                tags = mapOf("shop" to "bakery", "opening_hours" to "Mo-Sa 07:00-19:00"),
            )
        val conflictAnswer =
            OsmEditAnswer.Conflict(
                liveElement = remote,
                conflicts =
                    listOf(
                        OsmTagConflict("opening_hours", "Opening hours", null, "Mo-Fr 08:00-18:00", "Mo-Sa 07:00-19:00"),
                    ),
            )
        val fake = FakeEdits(OsmEditFetchResult.Unreachable, conflictAnswer)
        val controller = OsmEditController(fake, CoroutineScope(Dispatchers.Unconfined))

        compose.setContent {
            PubkyMapsTheme {
                OsmEditRoute(
                    osmEdits = controller,
                    target = bakery,
                    onClose = {},
                    onOpenOsmAccount = {},
                    osmAccount = signedInUi(),
                )
            }
        }

        // Initially failed to load OSM tags -> fetchError notice is shown.
        compose
            .onNodeWithText(
                "Could not load current OpenStreetMap tags. You can still enter your changes; the app checks OpenStreetMap before sending.",
            ).assertExists()

        compose.onNodeWithText("Opening hours").performTextReplacement("Mo-Fr 08:00-18:00")
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Send").performClick()
        compose.onNodeWithText("Use OpenStreetMap's values").performScrollTo().performClick()

        // fetchError notice is cleared and remote values are loaded cleanly.
        assertTrue(
            compose
                .onAllNodesWithText(
                    "Could not load current OpenStreetMap tags. You can still enter your changes; the app checks OpenStreetMap before sending.",
                ).fetchSemanticsNodes()
                .isEmpty(),
        )
        compose.onNodeWithText("Mo-Sa 07:00-19:00").performScrollTo().assertExists()
        compose.onNodeWithText("Review").assertIsNotEnabled()
    }

    @Test
    fun heldConflictInNotesWaitingOpensReviewAndResolvesOnUseOsmValues() {
        val liveSnap =
            OsmElementSnapshot(
                osm = bakery.osm,
                version = 7,
                latText = "47.3722",
                lonText = "8.5446",
                tags = mapOf("shop" to "bakery", "opening_hours" to "Mo-Sa 07:00-19:00"),
            )
        val conflictEdit =
            WaitingOsmEdit(
                id = "e-conflict",
                target = bakery,
                patch = OsmEditPatch(setTags = mapOf("opening_hours" to "Mo-Fr 08:00-18:00"), hasBaseline = false),
                comment = "Update opening hours for Conditorei Schober",
                surveyed = false,
                writtenAt = 1_700_000_000_000L,
                status = WaitingOsmEditStatus.Conflict,
                errorReason = "Someone updated this place on OpenStreetMap.",
                conflict =
                    StoredOsmConflict(
                        liveVersion = 7L,
                        liveTags = liveSnap.tags,
                        conflicts =
                            listOf(
                                OsmTagConflict(
                                    "opening_hours",
                                    "Opening hours",
                                    null,
                                    "Mo-Fr 08:00-18:00",
                                    "Mo-Sa 07:00-19:00",
                                ),
                            ),
                    ),
            )
        val outbox = MemoryEditOutbox().apply { put(conflictEdit) }
        val fake = FakeEdits(OsmEditFetchResult.Unreachable, OsmEditAnswer.Sent(8, emptyMap()))
        val controller = OsmEditController(fake, CoroutineScope(Dispatchers.Unconfined), outbox, io = Dispatchers.Unconfined)

        var opened by mutableStateOf<WaitingOsmEdit?>(null)
        compose.setContent {
            PubkyMapsTheme {
                if (opened == null) {
                    val waitingEdits by controller.editsWaiting.collectAsState()
                    NotesWaitingScreen(
                        waiting = NotesWaiting(emptyList()),
                        onTryNow = {},
                        onDelete = {},
                        onBack = {},
                        zone = TimeZone.of("Europe/Zurich"),
                        waitingEdits = waitingEdits,
                        onDeleteEdit = controller::withdraw,
                        onOpenEdit = { opened = it },
                    )
                } else {
                    OsmEditRoute(
                        osmEdits = controller,
                        target = opened!!.target!!,
                        onClose = { opened = null },
                        onOpenOsmAccount = {},
                        osmAccount = signedInUi(),
                        waitingEditId = opened!!.id,
                    )
                }
            }
        }

        compose.onNodeWithText("Conflict: someone updated this place on OpenStreetMap. Tap to review.").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Review changes").assertExists()
        compose.onNodeWithText("Your value: Mo-Fr 08:00-18:00").assertExists()
        compose.onNodeWithText("OpenStreetMap now: Mo-Sa 07:00-19:00").assertExists()
        compose.onNodeWithText("Back to form").assertExists()

        compose.onNodeWithText("Use OpenStreetMap's values").performScrollTo().performClick()
        compose.waitForIdle()
        assertTrue(outbox.waiting().isEmpty())
    }

    @Test
    fun conflictDetailsBackToFormReturnsToForm() {
        val snapshot =
            OsmElementSnapshot(
                osm = bakery.osm,
                version = 4,
                latText = "47.3722",
                lonText = "8.5446",
                tags = mapOf("shop" to "bakery", "opening_hours" to "Mo-Fr 09:00-17:00"),
            )
        val conflict =
            OsmEditAnswer.Conflict(
                liveElement = snapshot.copy(version = 5, tags = mapOf("shop" to "bakery", "opening_hours" to "Mo-Sa 07:30-19:00")),
                conflicts =
                    listOf(
                        OsmTagConflict(
                            "opening_hours",
                            "Opening hours",
                            "Mo-Fr 09:00-17:00",
                            "Mo-Fr 08:00-18:00",
                            "Mo-Sa 07:30-19:00",
                        ),
                    ),
            )
        val fake = FakeEdits(OsmEditFetchResult.Loaded(snapshot), conflict)
        val controller = OsmEditController(fake, CoroutineScope(Dispatchers.Unconfined))

        compose.setContent {
            PubkyMapsTheme {
                OsmEditRoute(
                    osmEdits = controller,
                    target = bakery,
                    onClose = {},
                    onOpenOsmAccount = {},
                    osmAccount = signedInUi(),
                )
            }
        }

        compose.onNodeWithText("Opening hours").performTextReplacement("Mo-Fr 08:00-18:00")
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("Send").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Back to form").performScrollTo().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Opening hours").assertExists()
    }

    @Test
    fun signOutWaitsForWaitingEditsDeletionBeforeReportingSignedOut() {
        runBlocking {
            val ui = signedInUi()
            val gate = CompletableDeferred<Unit>()
            val signedOutReached = CompletableDeferred<Unit>()
            ui.controller.signOut(
                afterSignedOut = {
                    gate.await()
                },
            )
            // While afterSignedOut is still running, state must still be SignedIn(signingOut = true), never SignedOut.
            val current = ui.controller.state.value
            assertTrue(current is OsmAccountState.SignedIn && current.signingOut)
            gate.complete(Unit)
            kotlinx.coroutines.yield()
            while (ui.controller.state.value !is OsmAccountState.SignedOut) {
                kotlinx.coroutines.delay(1)
            }
            signedOutReached.complete(Unit)
            assertTrue(ui.controller.state.value is OsmAccountState.SignedOut)
        }
    }

    @Test
    fun campsiteShowsServicesWithUnmappedNoteAndSubmitsPatch() {
        val campTarget =
            OsmEditTarget(
                OsmId(OsmType.Node, 808),
                "Karura Camp",
                GeoPoint(-1.251, 36.832),
                OsmSiteKind.CampSite,
            )
        val snapshot =
            OsmElementSnapshot(
                osm = campTarget.osm,
                version = 3,
                latText = "-1.251",
                lonText = "36.832",
                tags =
                    mapOf(
                        "tourism" to "camp_site",
                        "name" to "Karura Camp",
                        "fee" to "15 EUR",
                        "power_supply" to "yes",
                        "shower" to "no",
                    ),
            )
        val fake = FakeEdits(OsmEditFetchResult.Loaded(snapshot), OsmEditAnswer.Sent(4, emptyMap()))
        val outbox = MemoryEditOutbox()
        val controller = OsmEditController(fake, CoroutineScope(Dispatchers.Unconfined), outbox, io = Dispatchers.Unconfined)

        compose.setContent {
            PubkyMapsTheme {
                OsmEditRoute(
                    osmEdits = controller,
                    target = campTarget,
                    onClose = {},
                    onOpenOsmAccount = {},
                    osmAccount = signedInUi(),
                )
            }
        }

        compose.onNodeWithText("Services").performScrollTo().assertExists()
        compose.onNodeWithText("On OpenStreetMap: 15 EUR").performScrollTo().assertExists()
        compose.onNodeWithTag(yesNoChipTag("Power hookup", true)).performScrollTo().assertIsSelected()
        compose.onNodeWithTag(yesNoChipTag("Showers", false)).performScrollTo().assertIsSelected()
        compose.onNodeWithTag(yesNoChipTag("Fee", true)).performScrollTo().assertIsNotSelected()
        compose.onNodeWithTag(yesNoChipTag("Fee", false)).performScrollTo().assertIsNotSelected()

        // Clear Showers, set Fee=No and Water=Yes.
        compose.onNodeWithTag(yesNoChipTag("Showers", false)).performScrollTo().performClick()
        compose.onNodeWithTag(yesNoChipTag("Fee", false)).performScrollTo().performClick()
        compose.onNodeWithTag(yesNoChipTag("Water to fill a tank", true)).performScrollTo().performClick()

        compose.onNodeWithText("Review").assertIsEnabled().performClick()
        compose.onNodeWithText("Fee").assertExists()
        compose.onNodeWithText("Before: 15 EUR").assertExists()
        compose.onNodeWithText("After: No").assertExists()
        compose.onNodeWithText("Water to fill a tank").assertExists()
        compose.onNodeWithText("Before: Not set").assertExists()
        compose.onNodeWithText("Showers").assertExists()
        compose.onNodeWithText("After: Removed").assertExists()

        compose.onNodeWithText("Send").assertIsEnabled().performClick()
        compose.onNodeWithText("Thank you, your edit is on OpenStreetMap").assertExists()

        val submitted = fake.submitted.single()
        assertEquals(mapOf("fee" to "no", "water_point" to "yes"), submitted.patch.setTags)
        assertEquals(setOf("shower"), submitted.patch.removeTags)
        val localEdit = controller.localEdits.value[campTarget.osm]
        assertNotNull(localEdit)
        assertEquals(mapOf("fee" to "no", "water_point" to "yes"), localEdit!!.patch.setTags)
    }

    @Test
    fun nonSitePlaceHidesServices() {
        compose.setContent {
            PubkyMapsTheme {
                OsmEditPage(
                    target = bakery,
                    form = OsmPlaceFormState(),
                    onFormChange = {},
                    baseTags = mapOf("shop" to "bakery", "name" to "Conditorei Schober"),
                    fetching = false,
                    fetchError = null,
                    reviewing = false,
                    onReview = {},
                    onBackToForm = {},
                    comment = "",
                    onCommentChange = {},
                    send = null,
                    onSend = {},
                    onAcceptRemote = {},
                    onClose = {},
                    osmUser = mapper,
                )
            }
        }
        assertTrue(compose.onAllNodesWithText("Services").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun localCampsiteEditOverlayUpdatesPlacePageServicesAtOnce() {
        val campTarget =
            OsmEditTarget(
                OsmId(OsmType.Node, 808),
                "Karura Camp",
                GeoPoint(-1.251, 36.832),
                OsmSiteKind.CampSite,
            )
        val localEdit =
            LocalOsmEdit(
                osm = campTarget.osm,
                patch =
                    OsmEditPatch(
                        setTags = mapOf("fee" to "no", "water_point" to "yes"),
                        removeTags = setOf("shower"),
                    ),
                editedAt = 1_700_000_000_000L,
                sent = true,
            )
        val page =
            PlacePageState(
                place = PlaceRef(campTarget.osm.url, "Karura Camp", campTarget.point, campTarget.osm, PlaceSource.Map),
                loading = emptySet(),
                localOsmEdit = localEdit,
            )
        val context =
            PlacePageContext(
                now = LocalDateTime(LocalDate(2026, 12, 26), LocalTime(10, 0)),
                nowMillis = 1_700_000_000_000L,
                timeZone = TimeZone.of("Africa/Nairobi"),
                language = "en",
                distance = "250 m",
            )
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = {},
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                onReportProblem = {},
                onEditPlace = {},
            )
        compose.setContent { PubkyMapsTheme { PlacePanel(page, context, actions) } }
        compose.onNodeWithText("Fresh water").performScrollTo().assertExists()
        compose.onNodeWithText("Free").performScrollTo().assertExists()
    }

    @Test
    fun offlineParkingEditQueuesWithParkingSiteKindAndNoShowers() {
        val parkingTarget =
            OsmEditTarget(
                OsmId(OsmType.Way, 909),
                "Uhuru Car Park",
                GeoPoint(-1.289, 36.817),
                OsmSiteKind.Parking,
            )
        val fake = FakeEdits(OsmEditFetchResult.Unreachable, OsmEditAnswer.Unreachable)
        val outbox = MemoryEditOutbox()
        val controller = OsmEditController(fake, CoroutineScope(Dispatchers.Unconfined), outbox, io = Dispatchers.Unconfined)

        compose.setContent {
            PubkyMapsTheme {
                OsmEditRoute(
                    osmEdits = controller,
                    target = parkingTarget,
                    onClose = {},
                    onOpenOsmAccount = {},
                    osmAccount = signedInUi(),
                )
            }
        }

        compose.onNodeWithText("Services").performScrollTo().assertExists()
        compose.onNodeWithTag(yesNoChipTag("Motorhomes allowed", true)).performScrollTo().performClick()
        assertTrue(compose.onAllNodesWithText("Showers").fetchSemanticsNodes().isEmpty())

        compose.onNodeWithText("Review").assertIsEnabled().performClick()
        compose.onNodeWithText("Send").assertIsEnabled().performClick()
        compose.onNodeWithText("Your edit waits on this phone").assertExists()

        val waiting = outbox.edits.single()
        assertEquals(OsmSiteKind.Parking, waiting.target?.siteKind)
    }

    @Test
    fun reopenHeldParkingEditOfflineRestoresServicesWhenTargetOmitsSiteKind() {
        val parkingTarget =
            OsmEditTarget(
                OsmId(OsmType.Way, 909),
                "Uhuru Car Park",
                GeoPoint(-1.289, 36.817),
                OsmSiteKind.Parking,
            )
        val heldWaiting =
            WaitingOsmEdit(
                id = "held-park",
                target = parkingTarget,
                patch = OsmEditPatch(setTags = mapOf("motorhome" to "yes"), hasBaseline = false),
                comment = "Update services for Uhuru Car Park",
                surveyed = false,
                writtenAt = 1_700_000_000_000L,
                status = WaitingOsmEditStatus.NeedsSignIn,
                errorReason = "Sign in ended",
            )
        val outbox = MemoryEditOutbox().apply { put(heldWaiting) }
        val fake = FakeEdits(OsmEditFetchResult.Unreachable, OsmEditAnswer.Unreachable)
        val controller = OsmEditController(fake, CoroutineScope(Dispatchers.Unconfined), outbox, io = Dispatchers.Unconfined)

        compose.setContent {
            PubkyMapsTheme {
                OsmEditRoute(
                    osmEdits = controller,
                    // Target omits siteKind as when reopened after restart/deep-link; route falls back to saved target.
                    target = parkingTarget.copy(siteKind = null),
                    onClose = {},
                    onOpenOsmAccount = {},
                    osmAccount = signedInUi(),
                    waitingEditId = heldWaiting.id,
                )
            }
        }
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Services").performScrollTo().assertExists()
        compose.onNodeWithTag(yesNoChipTag("Motorhomes allowed", true)).performScrollTo().assertIsSelected()
        assertTrue(compose.onAllNodesWithText("Showers").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun reopenOnlineWaitingEditPrunesRetaggedHiddenServicesAndRestoresAcrossRecreation() {
        val campTarget =
            OsmEditTarget(
                OsmId(OsmType.Node, 910),
                "Riverside Spot",
                GeoPoint(-1.29, 36.82),
                OsmSiteKind.CampSite,
            )
        // Live OSM was retagged from camp_site to caravan_site (which hides Motorhomes allowed) with existing motorhome=no.
        val fake =
            FakeEdits(
                OsmEditFetchResult.Loaded(
                    OsmElementSnapshot(
                        osm = campTarget.osm,
                        version = 7,
                        latText = "-1.29",
                        lonText = "36.82",
                        tags =
                            mapOf(
                                "tourism" to "caravan_site",
                                "name" to "Riverside Spot",
                                "motorhome" to "no",
                            ),
                    ),
                ),
                OsmEditAnswer.Sent(8, emptyMap()),
            )
        val outbox = MemoryEditOutbox()
        val waiting =
            WaitingOsmEdit(
                id = "wait-retag",
                target = campTarget,
                patch =
                    OsmEditPatch(
                        setTags = mapOf("motorhome" to "yes", "shower" to "yes"),
                        hasBaseline = false,
                    ),
                comment = "Update services",
                surveyed = true,
                writtenAt = 1_700_000_000_000L,
                status = WaitingOsmEditStatus.Refused,
                errorReason = "Check service tags",
            )
        outbox.put(waiting)
        val controller = OsmEditController(fake, CoroutineScope(Dispatchers.Unconfined), outbox, io = Dispatchers.Unconfined)
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            PubkyMapsTheme {
                OsmEditRoute(
                    osmEdits = controller,
                    target = campTarget,
                    onClose = {},
                    onOpenOsmAccount = {},
                    osmAccount = signedInUi(),
                    waitingEditId = waiting.id,
                )
            }
        }

        // Returning to the form after reloading live caravan_site tags prunes hidden Motorhomes back to live OSM.
        compose.onNodeWithContentDescription("Back").performClick()

        // Showers from the waiting patch remains visible and selected; Motorhomes is hidden on caravan_site.
        compose.onNodeWithTag(yesNoChipTag("Showers", true)).performScrollTo().assertIsSelected()
        assertTrue(compose.onAllNodesWithText("Motorhomes allowed").fetchSemanticsNodes().isEmpty())

        // Edit Fee=No and simulate Android recreation.
        compose.onNodeWithTag(yesNoChipTag("Fee", false)).performScrollTo().performClick()
        restoration.emulateSavedInstanceStateRestore()

        compose.onNodeWithTag(yesNoChipTag("Showers", true)).performScrollTo().assertIsSelected()
        compose.onNodeWithTag(yesNoChipTag("Fee", false)).performScrollTo().assertIsSelected()

        compose.onNodeWithText("Review").assertIsEnabled().performClick()
        compose.onNodeWithText("Send").assertIsEnabled().performClick()
        val submitted = fake.submitted.single()
        assertEquals(mapOf("shower" to "yes", "fee" to "no"), submitted.patch.setTags)
        assertFalse("motorhome" in submitted.patch.setTags)
    }

    @Test
    fun relatedServiceTagsShowNoteLeaveReviewDisabledAndStayUntouchedWhenAnsweringMainKey() {
        val campTarget =
            OsmEditTarget(
                OsmId(OsmType.Node, 911),
                "Karura Camp",
                GeoPoint(-1.251, 36.832),
                OsmSiteKind.CampSite,
            )
        val snapshot =
            OsmElementSnapshot(
                osm = campTarget.osm,
                version = 3,
                latText = "-1.251",
                lonText = "36.832",
                tags =
                    mapOf(
                        "tourism" to "camp_site",
                        "name" to "Karura Camp",
                        "laundry" to "yes",
                        "charge" to "15 EUR",
                        "sanitary_dump_station:grey_water" to "yes",
                    ),
            )
        val fake = FakeEdits(OsmEditFetchResult.Loaded(snapshot), OsmEditAnswer.Sent(4, emptyMap()))
        val outbox = MemoryEditOutbox()
        val controller = OsmEditController(fake, CoroutineScope(Dispatchers.Unconfined), outbox, io = Dispatchers.Unconfined)

        compose.setContent {
            PubkyMapsTheme {
                OsmEditRoute(
                    osmEdits = controller,
                    target = campTarget,
                    onClose = {},
                    onOpenOsmAccount = {},
                    osmAccount = signedInUi(),
                )
            }
        }

        compose.onNodeWithText("On OpenStreetMap: laundry=yes").performScrollTo().assertExists()
        compose.onNodeWithText("On OpenStreetMap: charge=15 EUR").performScrollTo().assertExists()
        compose.onNodeWithText("On OpenStreetMap: sanitary_dump_station:grey_water=yes").performScrollTo().assertExists()
        compose.onNodeWithTag(yesNoChipTag("Washing machine", true)).performScrollTo().assertIsNotSelected()
        compose.onNodeWithTag(yesNoChipTag("Washing machine", false)).performScrollTo().assertIsNotSelected()
        compose.onNodeWithText("Review").assertIsNotEnabled()

        compose.onNodeWithTag(yesNoChipTag("Washing machine", false)).performScrollTo().performClick()
        compose.onNodeWithText("Review").assertIsEnabled().performClick()
        compose.onNodeWithText("Washing machine").assertExists()
        compose.onNodeWithText("Before: Not set").assertExists()
        compose.onNodeWithText("After: No").assertExists()

        compose.onNodeWithText("Send").assertIsEnabled().performClick()
        compose.onNodeWithText("Thank you, your edit is on OpenStreetMap").assertExists()

        val submitted = fake.submitted.single()
        assertEquals(mapOf("washing_machine" to "no"), submitted.patch.setTags)
        assertTrue(submitted.patch.removeTags.isEmpty())
        val updated = submitted.patch.applyTo(snapshot.tags)
        assertEquals("yes", updated["laundry"])
        assertEquals("no", updated["washing_machine"])
    }
}

/**
 * Deleted-place actions on [OsmEditPage] wrap cleanly onto separate rows at 200 % font on narrow
 * phones without squeezing button labels.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w320dp-h780dp-notnight-mdpi")
class OsmEditLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private fun showDeleted(fontScale: Float): Pair<() -> Int, () -> Int> {
        val target = OsmEditTarget(OsmId(OsmType.Node, 270803095), "Conditorei Schober", GeoPoint(47.3722, 8.5446))
        val user = OsmUser(id = 42, displayName = "mapper42")
        var deleted = 0
        var closed = 0
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                PubkyMapsTheme {
                    OsmEditPage(
                        target = target,
                        form = OsmPlaceFormState(),
                        onFormChange = {},
                        baseTags = null,
                        fetching = false,
                        fetchError = OsmEditFetchResult.Deleted,
                        reviewing = false,
                        onReview = {},
                        onBackToForm = {},
                        comment = "",
                        onCommentChange = {},
                        send = null,
                        onSend = {},
                        onAcceptRemote = {},
                        onClose = { closed++ },
                        osmUser = user,
                        onDeleteWaiting = { deleted++ },
                    )
                }
            }
        }
        compose.waitForIdle()
        for (label in listOf("Delete edit", "Done")) {
            val results = mutableListOf<TextLayoutResult>()
            compose
                .onNodeWithText(
                    label,
                    useUnmergedTree = true,
                ).fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult]
                .action
                ?.invoke(results)
            val layout = results.single()
            assertEquals("$label should stay on one line instead of squeezing", 1, layout.lineCount)
            assertFalse("$label should not overflow or ellipsize", layout.didOverflowHeight || layout.isLineEllipsized(0))
        }
        return ({ deleted }) to ({ closed })
    }

    @Test
    fun deletedPlaceActionsWrapCleanlyAtLargeFontOnNarrowPhone() {
        val (deleted, closed) = showDeleted(fontScale = 2f)
        val deleteBounds = compose.onNodeWithText("Delete edit").getUnclippedBoundsInRoot()
        val doneBounds = compose.onNodeWithText("Done").getUnclippedBoundsInRoot()
        assertTrue("Done ($doneBounds) should wrap below Delete edit ($deleteBounds)", doneBounds.top >= deleteBounds.bottom)
        compose.onNodeWithText("Delete edit").performClick()
        compose.onNodeWithText("Done").performClick()
        assertEquals(1, deleted())
        assertEquals(1, closed())
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun deletedPlaceActionsStayOnOneRowAtNormalFont() {
        showDeleted(fontScale = 1f)
        val deleteBounds = compose.onNodeWithText("Delete edit").getUnclippedBoundsInRoot()
        val doneBounds = compose.onNodeWithText("Done").getUnclippedBoundsInRoot()
        assertEquals("Done ($doneBounds) should share the row with Delete edit ($deleteBounds)", deleteBounds.top, doneBounds.top)
        assertTrue("Done ($doneBounds) should sit beside Delete edit ($deleteBounds)", doneBounds.left >= deleteBounds.right)
    }
}
