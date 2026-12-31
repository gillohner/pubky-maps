package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.account.SecretStore
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.osm.NoteAnswer
import to.pubky.maps.osm.NoteController
import to.pubky.maps.osm.NoteOutbox
import to.pubky.maps.osm.NoteTarget
import to.pubky.maps.osm.OsmAccountController
import to.pubky.maps.osm.OsmAccountKey
import to.pubky.maps.osm.OsmAccountRoute
import to.pubky.maps.osm.OsmAccountScreen
import to.pubky.maps.osm.OsmAccountState
import to.pubky.maps.osm.OsmAccountUi
import to.pubky.maps.osm.OsmAuthClient
import to.pubky.maps.osm.OsmEditAnswer
import to.pubky.maps.osm.OsmEditBatchItem
import to.pubky.maps.osm.OsmEditController
import to.pubky.maps.osm.OsmEditFetchResult
import to.pubky.maps.osm.OsmEditOutbox
import to.pubky.maps.osm.OsmEditPatch
import to.pubky.maps.osm.OsmEditTarget
import to.pubky.maps.osm.OsmEdits
import to.pubky.maps.osm.OsmNotes
import to.pubky.maps.osm.OsmTokenResult
import to.pubky.maps.osm.OsmUser
import to.pubky.maps.osm.OsmUserResult
import to.pubky.maps.osm.WaitingNote
import to.pubky.maps.osm.WaitingNoteStatus
import to.pubky.maps.osm.WaitingOsmEdit
import to.pubky.maps.osm.WaitingOsmEditStatus
import to.pubky.maps.ui.PubkyMapsTheme

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class OsmAccountTest {
    @get:Rule
    val compose = createComposeRule()

    private val defaultServer = ServerDefaults.lists[to.pubky.maps.config.Service.OsmApi].first()
    private val customNoClient = ServerEntry("Custom OSM", "https://osm.example.org")

    @Test
    fun signedOutShowsSignInAndServerRow() {
        var signIns = 0
        var serverEdits = 0
        compose.setContent {
            PubkyMapsTheme {
                OsmAccountScreen(
                    state = OsmAccountState.SignedOut(),
                    activeServer = defaultServer,
                    onSignIn = { signIns++ },
                    onOpenBrowser = {},
                    onCancelSignIn = {},
                    onRefresh = {},
                    onSignOut = {},
                    onOpenMapNotesServers = { serverEdits++ },
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("Sign in with OpenStreetMap").performClick()
        compose.onNodeWithText("Server").performClick()
        assertEquals(1, signIns)
        assertEquals(1, serverEdits)
    }

    @Test
    fun missingClientIdHidesSignInAndExplains() {
        compose.setContent {
            PubkyMapsTheme {
                OsmAccountScreen(
                    state = OsmAccountState.SignedOut(),
                    activeServer = customNoClient,
                    onSignIn = {},
                    onOpenBrowser = {},
                    onCancelSignIn = {},
                    onRefresh = {},
                    onSignOut = {},
                    onOpenMapNotesServers = {},
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("Sign in with OpenStreetMap").assertDoesNotExist()
        compose.onNodeWithText("This OpenStreetMap server has no OAuth client ID", substring = true).assertIsDisplayed()
    }

    @Test
    fun signedInShowsUserRefreshAndSignOutConfirmationWithWaitingWarning() {
        var refreshes = 0
        var signOuts = 0
        compose.setContent {
            PubkyMapsTheme {
                OsmAccountScreen(
                    state = OsmAccountState.SignedIn(OsmUser(1L, "AdaMapper"), defaultServer.name, defaultServer.url),
                    activeServer = defaultServer,
                    onSignIn = {},
                    onOpenBrowser = {},
                    onCancelSignIn = {},
                    onRefresh = { refreshes++ },
                    onSignOut = { signOuts++ },
                    onOpenMapNotesServers = {},
                    onBack = {},
                    waitingSignedInNotes = 2,
                )
            }
        }
        compose.onNodeWithText("AdaMapper").assertIsDisplayed()
        compose.onNodeWithContentDescription("Refresh").performClick()
        assertEquals(1, refreshes)

        compose.onNodeWithText("Sign out").performClick()
        compose.onNodeWithText("Sign out of OpenStreetMap?").assertIsDisplayed()
        compose.onNodeWithText("2 waiting notes are set to use your account", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Keep signed in").performClick()
        assertEquals(0, signOuts)

        compose.onNodeWithText("Sign out").performClick()
        compose.onAllNodesWithText("Sign out").onLast().performClick()
        assertEquals(1, signOuts)
    }

    @Test
    fun signingOutAccountBKeepsAccountAHeldNotesAndEditsAndNamesOnlyAccountBForDeletion() {
        val point = GeoPoint(47.3722, 8.5446)
        val osm = OsmId(OsmType.Node, 270803095)
        val accountANote =
            WaitingNote(
                id = "note-a",
                target = NoteTarget(point, "Café A", osm),
                text = "Account A note",
                writtenAt = 100L,
                signedIn = true,
                serverUrl = defaultServer.url,
                userId = 101L,
                signInId = "signin-a",
                status = WaitingNoteStatus.NeedsSignIn,
                errorReason = "Waiting for the OpenStreetMap account that wrote it.",
            )
        val accountBNote =
            WaitingNote(
                id = "note-b",
                target = NoteTarget(point, "Café B", osm),
                text = "Account B note",
                writtenAt = 200L,
                signedIn = true,
                serverUrl = defaultServer.url,
                userId = 202L,
                signInId = "signin-b",
                status = WaitingNoteStatus.Waiting,
            )
        val accountAEdit =
            WaitingOsmEdit(
                id = "edit-a",
                target = OsmEditTarget(osm, "Café A", point),
                patch = OsmEditPatch(setTags = mapOf("phone" to "+41 44 111 22 33")),
                comment = "Update phone",
                surveyed = false,
                writtenAt = 150L,
                serverUrl = defaultServer.url,
                userId = 101L,
                signInId = "signin-a",
                status = WaitingOsmEditStatus.NeedsSignIn,
                errorReason = "Waiting for the OpenStreetMap account that wrote it.",
            )
        val accountBEdit =
            WaitingOsmEdit(
                id = "edit-b",
                target = OsmEditTarget(OsmId(OsmType.Way, 999), "Café B", point),
                patch = OsmEditPatch(setTags = mapOf("phone" to "+41 44 999 00 00")),
                comment = "Update phone B",
                surveyed = false,
                writtenAt = 250L,
                serverUrl = defaultServer.url,
                userId = 202L,
                signInId = "signin-b",
                status = WaitingOsmEditStatus.Waiting,
            )
        val noteOutbox =
            object : NoteOutbox {
                val list = mutableListOf(accountANote, accountBNote)

                override fun waiting(): List<WaitingNote> = list.toList()

                override fun put(note: WaitingNote) {
                    list.removeAll { it.id == note.id }
                    list += note
                }

                override fun delete(id: String) {
                    list.removeAll { it.id == id }
                }

                override fun setOnItsWay(
                    id: String,
                    onItsWay: Boolean,
                ) = Unit

                override fun deleteSignedIn(
                    exceptId: String?,
                    account: OsmAccountKey?,
                ) {
                    list.removeAll { it.signedIn && it.id != exceptId && (account == null || it.matchesAccount(account)) }
                }
            }
        val editOutbox =
            object : OsmEditOutbox {
                val list = mutableListOf(accountAEdit, accountBEdit)

                override fun waiting(): List<WaitingOsmEdit> = list.toList()

                override fun put(edit: WaitingOsmEdit) {
                    list.removeAll { it.id == edit.id }
                    list += edit
                }

                override fun delete(id: String) {
                    list.removeAll { it.id == id }
                }

                override fun setOnItsWay(
                    id: String,
                    onItsWay: Boolean,
                ) = Unit

                override fun deleteAllSignedIn(
                    exceptIds: Set<String>,
                    account: OsmAccountKey?,
                ) {
                    list.removeAll { it.id !in exceptIds && (account == null || it.matchesAccount(account)) }
                }
            }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val secretMap =
                mutableMapOf(
                    SecretStore.OSM_SESSION to
                        """{"serverUrl":"${defaultServer.url}","serverName":"${defaultServer.name}","clientId":"cid","accessToken":"tok-b","user":{"id":202,"displayName":"MapperB"},"signInId":"signin-b"}""",
                )
            val secrets =
                object : SecretStore {
                    override suspend fun read(name: String): String? = secretMap[name]

                    override suspend fun write(
                        name: String,
                        value: String,
                    ) {
                        secretMap[name] = value
                    }

                    override suspend fun delete(name: String) {
                        secretMap.remove(name)
                    }
                }
            val authClient =
                object : OsmAuthClient {
                    override suspend fun exchangeCode(
                        serverUrl: String,
                        clientId: String,
                        code: String,
                        codeVerifier: String,
                    ) = OsmTokenResult.Unreachable

                    override suspend fun fetchUser(
                        serverUrl: String,
                        accessToken: String,
                    ) = OsmUserResult.User(OsmUser(202L, "MapperB"))

                    override suspend fun revokeToken(
                        serverUrl: String,
                        clientId: String,
                        accessToken: String,
                    ) = true
                }
            val accountController =
                OsmAccountController(
                    authClient = authClient,
                    secrets = secrets,
                    scope = scope,
                    io = Dispatchers.Unconfined,
                ).apply { start() }
            val ui = OsmAccountUi(accountController) { defaultServer }
            val notes =
                NoteController(
                    notes = OsmNotes { _, _ -> NoteAnswer.Unreachable },
                    scope = scope,
                    outbox = noteOutbox,
                    io = Dispatchers.Unconfined,
                    currentAuth = accountController::currentAuth,
                )
            val edits =
                OsmEditController(
                    edits =
                        object : OsmEdits {
                            override suspend fun fetch(osm: OsmId) = OsmEditFetchResult.Unreachable

                            override suspend fun submitBatch(items: List<OsmEditBatchItem>) =
                                items.associate { it.id to OsmEditAnswer.Unreachable }
                        },
                    scope = scope,
                    outbox = editOutbox,
                    io = Dispatchers.Unconfined,
                    currentAuth = accountController::currentAuth,
                )

            compose.setContent {
                PubkyMapsTheme {
                    OsmAccountRoute(
                        osmAccount = ui,
                        notes = notes,
                        onOpenMapNotesServers = {},
                        onBack = {},
                        activeServer = defaultServer,
                        osmEdits = edits,
                    )
                }
            }
            compose.waitUntil(5_000) { accountController.state.value is OsmAccountState.SignedIn }

            compose.onNodeWithText("Sign out").performClick()
            compose
                .onNodeWithText(
                    "1 waiting note and 1 waiting edit are set to use your account and will be deleted instead of going without it.",
                ).assertIsDisplayed()
            compose
                .onNodeWithText("1 waiting note and 1 waiting edit from another OpenStreetMap account stay on this phone.")
                .assertIsDisplayed()

            compose.onAllNodesWithText("Sign out").onLast().performClick()
            compose.waitUntil(5_000) { accountController.state.value is OsmAccountState.SignedOut }

            assertEquals(listOf("note-a"), noteOutbox.waiting().map { it.id })
            assertEquals(listOf("edit-a"), editOutbox.waiting().map { it.id })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun signingOutUnknownUserIdMatchesOnlyItsOwnSignInIdAndSessionEndDismissesDialog() {
        val point = GeoPoint(47.3722, 8.5446)
        val osm = OsmId(OsmType.Node, 270803095)
        val unknownANote =
            WaitingNote(
                id = "note-unknown-a",
                target = NoteTarget(point, "Café A", osm),
                text = "Unknown A",
                writtenAt = 100L,
                signedIn = true,
                serverUrl = defaultServer.url,
                userId = null,
                signInId = "signin-a",
                status = WaitingNoteStatus.NeedsSignIn,
            )
        val unknownBNote =
            WaitingNote(
                id = "note-unknown-b",
                target = NoteTarget(point, "Café B", osm),
                text = "Unknown B",
                writtenAt = 200L,
                signedIn = true,
                serverUrl = defaultServer.url,
                userId = null,
                signInId = "signin-b",
                status = WaitingNoteStatus.Waiting,
            )
        val noteOutbox =
            object : NoteOutbox {
                val list = mutableListOf(unknownANote, unknownBNote)

                override fun waiting(): List<WaitingNote> = list.toList()

                override fun put(note: WaitingNote) = Unit

                override fun delete(id: String) = Unit

                override fun setOnItsWay(
                    id: String,
                    onItsWay: Boolean,
                ) = Unit

                override fun deleteSignedIn(
                    exceptId: String?,
                    account: OsmAccountKey?,
                ) {
                    list.removeAll { it.signedIn && it.id != exceptId && (account == null || it.matchesAccount(account)) }
                }
            }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val secretMap =
                mutableMapOf(
                    SecretStore.OSM_SESSION to
                        """{"serverUrl":"${defaultServer.url}","serverName":"${defaultServer.name}","clientId":"cid","accessToken":"tok-b","user":null,"signInId":"signin-b"}""",
                )
            val secrets =
                object : SecretStore {
                    override suspend fun read(name: String): String? = secretMap[name]

                    override suspend fun write(
                        name: String,
                        value: String,
                    ) {
                        secretMap[name] = value
                    }

                    override suspend fun delete(name: String) {
                        secretMap.remove(name)
                    }
                }
            val authClient =
                object : OsmAuthClient {
                    override suspend fun exchangeCode(
                        serverUrl: String,
                        clientId: String,
                        code: String,
                        codeVerifier: String,
                    ) = OsmTokenResult.Unreachable

                    override suspend fun fetchUser(
                        serverUrl: String,
                        accessToken: String,
                    ) = OsmUserResult.Unreachable

                    override suspend fun revokeToken(
                        serverUrl: String,
                        clientId: String,
                        accessToken: String,
                    ) = true
                }
            val accountController =
                OsmAccountController(
                    authClient = authClient,
                    secrets = secrets,
                    scope = scope,
                    io = Dispatchers.Unconfined,
                ).apply { start() }
            val ui = OsmAccountUi(accountController) { defaultServer }
            val notes =
                NoteController(
                    notes = OsmNotes { _, _ -> NoteAnswer.Unreachable },
                    scope = scope,
                    outbox = noteOutbox,
                    io = Dispatchers.Unconfined,
                    currentAuth = accountController::currentAuth,
                )

            compose.setContent {
                PubkyMapsTheme {
                    OsmAccountRoute(
                        osmAccount = ui,
                        notes = notes,
                        onOpenMapNotesServers = {},
                        onBack = {},
                        activeServer = defaultServer,
                    )
                }
            }
            compose.waitUntil(5_000) { accountController.state.value is OsmAccountState.SignedIn }

            // Open confirmation dialog: matches only signin-b for deletion, keeps signin-a.
            compose.onNodeWithText("Sign out").performClick()
            compose
                .onNodeWithText(
                    "1 waiting note is set to use your account and will be deleted instead of going without it.",
                ).assertIsDisplayed()
            compose.onNodeWithText("1 waiting note from another OpenStreetMap account stays on this phone.").assertIsDisplayed()

            // Background 401 dismisses the dialog cleanly without deleting anything.
            accountController.onTokenRejected("tok-b")
            compose.waitUntil(5_000) { accountController.state.value is OsmAccountState.SignedOut }
            compose.onNodeWithText("Sign out of OpenStreetMap?").assertDoesNotExist()
            assertEquals(listOf("note-unknown-a", "note-unknown-b"), noteOutbox.waiting().map { it.id })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun signingOutAccountBWithNoOwnItemsShowsOnlyOtherAccountNotice() {
        compose.setContent {
            PubkyMapsTheme {
                OsmAccountScreen(
                    state =
                        OsmAccountState.SignedIn(
                            OsmUser(202L, "MapperB"),
                            defaultServer.name,
                            defaultServer.url,
                            signInId = "signin-b",
                        ),
                    activeServer = defaultServer,
                    onSignIn = {},
                    onOpenBrowser = {},
                    onCancelSignIn = {},
                    onRefresh = {},
                    onSignOut = {},
                    onOpenMapNotesServers = {},
                    onBack = {},
                    waitingSignedInNotes = 0,
                    waitingOsmEdits = 0,
                    heldOtherAccountNotes = 1,
                    heldOtherAccountEdits = 0,
                )
            }
        }
        compose.onNodeWithText("Sign out").performClick()
        compose.onNodeWithText("1 waiting note from another OpenStreetMap account stays on this phone.").assertIsDisplayed()
        compose.onNodeWithText("will be deleted", substring = true).assertDoesNotExist()
    }

    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        Tablet(1280, 800),
    }

    private fun capture(
        name: String,
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        val theme = if (dark) "dark" else "light"
        val variant = if (largeFont) "-large-font" else ""
        captureRoboImage(
            filePath = "screenshots/$name$variant-${device.name.lowercase()}-$theme.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = device.widthDp, heightDp = device.heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) {
            ScreenshotTheme { content() }
        }
    }

    @Composable
    private fun Screen(
        state: OsmAccountState,
        server: ServerEntry = defaultServer,
    ) = OsmAccountScreen(
        state = state,
        activeServer = server,
        onSignIn = {},
        onOpenBrowser = {},
        onCancelSignIn = {},
        onRefresh = {},
        onSignOut = {},
        onOpenMapNotesServers = {},
        onBack = {},
    )

    private val signedInState = OsmAccountState.SignedIn(OsmUser(1L, "AdaMapper"), "OpenStreetMap", "https://api.openstreetmap.org")
    private val signingInState =
        OsmAccountState.SigningIn(
            "https://www.openstreetmap.org/oauth2/authorize",
            "OpenStreetMap",
            "https://api.openstreetmap.org",
        )

    @Test
    fun signedOutPhoneLight() = capture("osm-account", Device.Phone, dark = false) { Screen(OsmAccountState.SignedOut()) }

    @Test
    fun signedOutPhoneDark() = capture("osm-account", Device.Phone, dark = true) { Screen(OsmAccountState.SignedOut()) }

    @Test
    fun signedOutTabletLight() = capture("osm-account", Device.Tablet, dark = false) { Screen(OsmAccountState.SignedOut()) }

    @Test
    fun signedOutLargeFontPhoneLight() =
        capture("osm-account", Device.Phone, dark = false, largeFont = true) { Screen(OsmAccountState.SignedOut()) }

    @Test
    fun signingInPhoneLight() = capture("osm-account-signing-in", Device.Phone, dark = false) { Screen(signingInState) }

    @Test
    fun signedInPhoneLight() = capture("osm-account-signed-in", Device.Phone, dark = false) { Screen(signedInState) }

    @Test
    fun signedInPhoneDark() = capture("osm-account-signed-in", Device.Phone, dark = true) { Screen(signedInState) }

    @Test
    fun signedInTabletDark() = capture("osm-account-signed-in", Device.Tablet, dark = true) { Screen(signedInState) }

    @Test
    @Config(qualifiers = "w640dp-h360dp-notnight-mdpi")
    fun largeFontShortLandscapeSignOutDialogScrollsToActionButtons() {
        var signOuts = 0
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    OsmAccountScreen(
                        state = signedInState,
                        activeServer = defaultServer,
                        onSignIn = {},
                        onOpenBrowser = {},
                        onCancelSignIn = {},
                        onRefresh = {},
                        onSignOut = { signOuts++ },
                        onOpenMapNotesServers = {},
                        onBack = {},
                        waitingSignedInNotes = 2,
                        waitingOsmEdits = 1,
                        heldOtherAccountNotes = 1,
                        heldOtherAccountEdits = 1,
                    )
                }
            }
        }
        compose.onNodeWithText("Sign out").performClick()
        compose
            .onNode(hasScrollAction() and hasAnyAncestor(isDialog()))
            .performScrollToNode(hasText("on this phone", substring = true))
        compose.onNodeWithText("Keep signed in").assertIsDisplayed()
        compose
            .onAllNodesWithText("Sign out")
            .onLast()
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, signOuts)
    }
}
