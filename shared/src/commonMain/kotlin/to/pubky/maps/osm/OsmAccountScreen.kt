package to.pubky.maps.osm

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import to.pubky.maps.account.rememberBrowserTabOpener
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.ListRow
import to.pubky.maps.ui.PageBar
import to.pubky.maps.ui.PageBarTitle
import to.pubky.maps.ui.PageColumnBox
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.PageWidth
import to.pubky.maps.ui.RowEnd
import to.pubky.maps.ui.Space

private val PageMargin = 16.dp

/** The Settings > Accounts row for the user's optional OpenStreetMap account. */
@Composable
fun OsmAccountSettingsRow(
    state: OsmAccountState,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (headline, supporting) =
        when (state) {
            OsmAccountState.Loading -> "OpenStreetMap" to "Checking your sign-in…"
            is OsmAccountState.SignedOut -> "OpenStreetMap" to "Optional: sign in to send notes under your name"
            is OsmAccountState.SigningIn -> "OpenStreetMap" to "Waiting for sign-in on ${state.serverName}"
            is OsmAccountState.SignedIn -> state.user.displayName to "OpenStreetMap · ${state.serverName}"
        }
    ListRow(
        title = headline,
        summary = supporting,
        end = RowEnd.Page,
        icon = AppIcons.Public,
        titleMaxLines = 2,
        onClick = onOpen,
        onClickLabel = "Open",
        modifier = modifier,
    )
}

/**
 * OpenStreetMap account page: sign in with OAuth 2 in a browser tab, see the signed-in mapper name,
 * refresh profile details, or sign out and revoke the token.
 */
@Composable
fun OsmAccountScreen(
    state: OsmAccountState,
    activeServer: ServerEntry,
    onSignIn: () -> Unit,
    onOpenBrowser: (String) -> Unit,
    onCancelSignIn: () -> Unit,
    onRefresh: () -> Unit,
    onSignOut: () -> Unit,
    onOpenMapNotesServers: () -> Unit,
    onBack: () -> Unit,
    browserMissing: Boolean = false,
    waitingSignedInNotes: Int = 0,
    waitingOsmEdits: Int = 0,
    heldOtherAccountNotes: Int = 0,
    heldOtherAccountEdits: Int = 0,
) {
    var confirmSignOut by rememberSaveable { mutableStateOf(false) }
    Scaffold(
        topBar = {
            PageBar(
                maxWidth = PageWidth,
                title = { PageBarTitle("OpenStreetMap") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(AppIcons.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (state is OsmAccountState.SignedIn && !state.signingOut) {
                        IconButton(onClick = onRefresh, enabled = !state.refreshing) {
                            Icon(AppIcons.Refresh, contentDescription = "Refresh")
                        }
                    }
                },
            )
        },
    ) { barsPadding ->
        PageColumnBox(barsPadding) { columnPadding ->
            Column(
                Modifier
                    .widthIn(max = PageWidth)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(columnPadding),
            ) {
                when (state) {
                    OsmAccountState.Loading -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = PageMargin, vertical = Space.md))
                        PageIntro("Checking your OpenStreetMap sign-in…")
                    }

                    is OsmAccountState.SignedOut -> {
                        PageIntro(
                            "Sign in with your OpenStreetMap account to put your name on map notes you send. " +
                                "Everything else in Pubky Maps works without an OpenStreetMap account.",
                        )
                        Text(
                            "Notes and edits under your OpenStreetMap account are public under your OpenStreetMap name for good.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = PageMargin, vertical = Space.sm),
                        )
                        ListRow(
                            title = "Server",
                            summary = activeServer.name,
                            end = RowEnd.Page,
                            icon = AppIcons.Dns,
                            onClick = onOpenMapNotesServers,
                            onClickLabel = "Change",
                        )
                        if (activeServer.oauthClientId.isNullOrBlank()) {
                            Text(
                                "This OpenStreetMap server has no OAuth client ID. Add one or move OpenStreetMap first in Map notes servers.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(horizontal = PageMargin, vertical = Space.sm),
                            )
                        } else {
                            Button(
                                onClick = onSignIn,
                                modifier = Modifier.padding(horizontal = PageMargin, vertical = Space.sm),
                            ) { Text("Sign in with OpenStreetMap") }
                        }
                        if (browserMissing) {
                            Text(
                                "No web browser on this phone could open the OpenStreetMap sign-in page.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(horizontal = PageMargin, vertical = Space.xs),
                            )
                        }
                        state.notice?.let { notice ->
                            Text(
                                notice,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier =
                                    Modifier
                                        .padding(horizontal = PageMargin, vertical = Space.sm)
                                        .semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    }

                    is OsmAccountState.SigningIn -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = PageMargin, vertical = Space.sm))
                        PageIntro("Approve the sign-in on ${state.serverName} in your browser tab, then come back here.")
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(Space.sm),
                            verticalArrangement = Arrangement.spacedBy(Space.sm),
                            modifier = Modifier.padding(horizontal = PageMargin, vertical = Space.sm),
                        ) {
                            Button(onClick = { onOpenBrowser(state.authorizeUrl) }) { Text("Open again") }
                            OutlinedButton(onClick = onCancelSignIn) { Text("Cancel") }
                        }
                        if (browserMissing) {
                            Text(
                                "No web browser on this phone could open the OpenStreetMap sign-in page.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(horizontal = PageMargin, vertical = Space.xs),
                            )
                        }
                    }

                    is OsmAccountState.SignedIn -> {
                        ListRow(
                            title = state.user.displayName,
                            summary = "Signed in on ${state.serverName}",
                            end = RowEnd.None,
                            icon = AppIcons.Public,
                            titleMaxLines = 2,
                        )
                        Text(
                            "Map notes go under your OpenStreetMap name by default, unless you turn on Stay anonymous on the note page. " +
                                "Notes and edits under your name are public for good.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = PageMargin, vertical = Space.sm),
                        )
                        if (state.serverUrl != activeServer.url) {
                            Text(
                                "Map notes currently uses ${activeServer.name}. Signed-in notes go only to ${state.serverName}, or you can stay anonymous.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(horizontal = PageMargin, vertical = Space.sm),
                            )
                        }
                        if (state.signingOut) {
                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = PageMargin, vertical = Space.sm))
                            Text(
                                "Signing out…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = PageMargin, vertical = Space.xs),
                            )
                        } else {
                            OutlinedButton(
                                onClick = { confirmSignOut = true },
                                modifier = Modifier.padding(horizontal = PageMargin, vertical = Space.md),
                            ) { Text("Sign out") }
                        }
                    }
                }
            }
        }
    }
    val canConfirmSignOut = state is OsmAccountState.SignedIn && !state.signingOut
    if (!canConfirmSignOut) confirmSignOut = false
    if (confirmSignOut && canConfirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign out of OpenStreetMap?") },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(Space.sm),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                ) {
                    Text("This phone forgets your OpenStreetMap sign-in. Notes and edits you already sent stay on OpenStreetMap.")
                    val totalWaiting = waitingSignedInNotes + waitingOsmEdits
                    if (totalWaiting > 0) {
                        val what = waitingItemsPhrase(waitingSignedInNotes, waitingOsmEdits)
                        val verb = if (totalWaiting == 1) "is" else "are"
                        Text("$what $verb set to use your account and will be deleted instead of going without it.")
                    }
                    val totalOther = heldOtherAccountNotes + heldOtherAccountEdits
                    if (totalOther > 0) {
                        val otherWhat = waitingItemsPhrase(heldOtherAccountNotes, heldOtherAccountEdits)
                        val verb = if (totalOther == 1) "stays" else "stay"
                        Text("$otherWhat from another OpenStreetMap account $verb on this phone.")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmSignOut = false
                    onSignOut()
                }) { Text("Sign out") }
            },
            dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Keep signed in") } },
        )
    }
}

/** Live OpenStreetMap account screen wired to [osmAccount] and [notes]. */
@Composable
fun OsmAccountRoute(
    osmAccount: OsmAccountUi,
    notes: NoteController?,
    onOpenMapNotesServers: () -> Unit,
    onBack: () -> Unit,
    activeServer: ServerEntry = osmAccount.activeServer(),
    osmEdits: OsmEditController? = null,
) {
    val state by osmAccount.controller.state.collectAsStateWithLifecycle()
    val waiting by notes?.notesWaiting?.collectAsStateWithLifecycle() ?: androidx.compose.runtime.remember { mutableStateOf(null) }
    val waitingEdits by osmEdits?.editsWaiting?.collectAsStateWithLifecycle()
        ?: androidx.compose.runtime.remember { mutableStateOf(null) }
    val scope = rememberCoroutineScope()
    val openTab = rememberBrowserTabOpener()
    var browserMissing by rememberSaveable { mutableStateOf(false) }
    val openBrowser: (String) -> Unit = { url -> browserMissing = !openTab(url) }
    val accountKey = (state as? OsmAccountState.SignedIn)?.accountKey()
    val signedInNotes = waiting?.notes.orEmpty().filter { it.signedIn }
    val allWaitingEdits = waitingEdits?.edits.orEmpty()
    val waitingSignedInNotes = if (accountKey != null) signedInNotes.count { it.matchesAccount(accountKey) } else 0
    val waitingOsmEdits = if (accountKey != null) allWaitingEdits.count { it.matchesAccount(accountKey) } else 0
    val heldOtherAccountNotes = if (accountKey != null) signedInNotes.count { !it.matchesAccount(accountKey) } else 0
    val heldOtherAccountEdits = if (accountKey != null) allWaitingEdits.count { !it.matchesAccount(accountKey) } else 0
    OsmAccountScreen(
        state = state,
        activeServer = activeServer,
        onSignIn = {
            browserMissing = false
            scope.launch {
                osmAccount.controller.signIn(activeServer)?.let(openBrowser)
            }
        },
        onOpenBrowser = openBrowser,
        onCancelSignIn = {
            browserMissing = false
            osmAccount.controller.cancelSignIn()
        },
        onRefresh = osmAccount.controller::refresh,
        onSignOut = {
            osmAccount.controller.signOutAccount { signedOutAccount ->
                if (signedOutAccount != null) {
                    notes?.clearSignedInWaiting(signedOutAccount)
                    osmEdits?.clearSignedInWaiting(signedOutAccount)
                }
            }
        },
        onOpenMapNotesServers = onOpenMapNotesServers,
        onBack = onBack,
        browserMissing = browserMissing,
        waitingSignedInNotes = waitingSignedInNotes,
        waitingOsmEdits = waitingOsmEdits,
        heldOtherAccountNotes = heldOtherAccountNotes,
        heldOtherAccountEdits = heldOtherAccountEdits,
    )
}

private fun waitingItemsPhrase(
    notes: Int,
    edits: Int,
): String {
    val noteLabel = if (notes == 1) "1 waiting note" else "$notes waiting notes"
    val editLabel = if (edits == 1) "1 waiting edit" else "$edits waiting edits"
    return when {
        notes > 0 && edits > 0 -> "$noteLabel and $editLabel"
        edits > 0 -> editLabel
        else -> noteLabel
    }
}
