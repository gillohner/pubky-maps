package to.pubky.maps.account

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.alexzhirkevich.qrose.rememberQrCodePainter
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.ListRow
import to.pubky.maps.ui.PageBar
import to.pubky.maps.ui.PageColumnBox
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.PageWidth
import to.pubky.maps.ui.RowEnd
import to.pubky.maps.ui.SectionHeader
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.rememberSafeLinkOpener
import to.pubky.maps.write.ROW_LINES
import to.pubky.maps.write.placeText

// Where people get Pubky Ring: links to open, not servers the app talks to.
private const val RING_PLAY_URL = "https://play.google.com/store/apps/details?id=to.pubky.ring"
private const val RING_APP_STORE_URL = "https://apps.apple.com/app/pubky-ring/id6739356756"
private const val RING_GITHUB_URL = "https://github.com/pubky/pubky-ring/releases"

/** At most this many tags and bookmarks are listed; the count says how many there are. */
private const val LISTED_ITEMS = 50

/**
 * The page's side margin, as on Settings, Bookmarks and the write pages: the sign-in text, its
 * buttons and Sign out start in line with the signed-in rows' icons and the bar's back arrow.
 */
private val PageMargin = 16.dp

/**
 * The account page: sign in with Pubky Ring or Pubky Passport, wait for the approval (Ring on this
 * phone, a QR code for Ring on another one, or Passport in a browser tab), and once signed in the user
 * and what this phone has of their data. [ringOnThisPhone] says whether an app here handles Ring's
 * `pubkyauth://` links; [browserMissing] that no browser took Passport's page.
 */
@Composable
fun AccountScreen(
    state: AccountState,
    ringOnThisPhone: Boolean,
    onSignIn: () -> Unit,
    onOpenRing: (String) -> Unit,
    onCancelSignIn: () -> Unit,
    onRefresh: () -> Unit,
    onSignOut: () -> Unit,
    onBack: () -> Unit,
    /** Why the app asks to sign in now ("Sign in to tag this place."), shown above the sign-in. */
    reason: String? = null,
    /** How a place (as the cache spells it) reads in a list: its name, else its link in words. */
    placeLabel: (String) -> String = ::placeText,
    /**
     * Opens a listed place (as the cache spells it) on the map. Null where the app cannot open places;
     * the rows are then not tappable.
     */
    onOpenPlace: ((place: String) -> Unit)? = null,
    /** Starts a sign-in that Pubky Passport approves, and opens Passport. */
    onSignInWithPassport: () -> Unit = {},
    /** Opens Passport's page again for the running sign-in's link. */
    onOpenPassport: (String) -> Unit = {},
    browserMissing: Boolean = false,
) {
    Scaffold(
        topBar = {
            // Capped and centred with the page's column, as on Settings and Bookmarks: on a tablet the
            // back arrow sits over the text's start and Refresh ends where the rows do.
            PageBar(
                maxWidth = PageWidth,
                title = { Text("Account") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(AppIcons.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (state is AccountState.SignedIn && !state.signingOut) {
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
                    AccountState.Loading -> {
                        Loading()
                    }

                    is AccountState.SignedOut -> {
                        SignedOut(state, onSignIn, onSignInWithPassport, reason)
                    }

                    is AccountState.SigningIn -> {
                        if (state.signer == Signer.PubkyPassport) {
                            SigningInWithPassport(state, browserMissing, onOpenPassport, onCancelSignIn)
                        } else {
                            SigningIn(state, ringOnThisPhone, onOpenRing, onCancelSignIn)
                        }
                    }

                    is AccountState.SignedIn -> {
                        SignedIn(state, onSignOut, placeLabel, onOpenPlace)
                    }

                    is AccountState.Unavailable -> {
                        Paragraph(state.reason)
                    }
                }
            }
        }
    }
}

@Composable
private fun Loading() {
    Row(
        Modifier.padding(horizontal = PageMargin, vertical = Space.xl),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.lg),
    ) {
        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
        Text("Signing you in…", style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun SignedOut(
    state: AccountState.SignedOut,
    onSignIn: () -> Unit,
    onSignInWithPassport: () -> Unit,
    reason: String?,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = PageMargin, vertical = Space.lg),
        verticalArrangement = Arrangement.spacedBy(Space.lg),
    ) {
        reason?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary) }
        Text("Sign in with Pubky", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Sign in to tag and bookmark places with your Pubky identity. Pubky Ring or Pubky Passport holds " +
                "your keys and approves the sign-in; Pubky Maps never sees them.",
            style = MaterialTheme.typography.bodyLarge,
        )
        state.notice?.let {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        }
        Button(onClick = onSignIn) { Text("Sign in with Pubky Ring") }
        Text(
            "No Pubky identity yet? Pubky Ring creates one.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Shown whether Ring is on this phone or not: Passport needs only a browser.
        OutlinedButton(onClick = onSignInWithPassport) { Text("Sign in with Pubky Passport") }
        Text(
            "Sign in with Google, no app needed.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * A sign-in that Pubky Passport approves in a browser tab. Passport has no way back into the app (it
 * takes only HTTPS return links), so the page says to come back, and the approval arrives through the
 * relay while the page is in front.
 */
@Composable
private fun SigningInWithPassport(
    state: AccountState.SigningIn,
    browserMissing: Boolean,
    onOpenPassport: (String) -> Unit,
    onCancel: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = PageMargin, vertical = Space.lg),
        verticalArrangement = Arrangement.spacedBy(Space.lg),
    ) {
        Text("Approve in Pubky Passport", style = MaterialTheme.typography.headlineSmall)
        Text(
            when {
                browserMissing -> "No browser on this phone opened Pubky Passport. Install or turn on a browser, then try again."
                state.relayChanged -> "The sign-in moved to another relay. Open Pubky Passport again to approve it."
                else -> "Approve the sign-in in Pubky Passport, then come back to Pubky Maps."
            },
            style = MaterialTheme.typography.bodyLarge,
            color = if (browserMissing) MaterialTheme.colorScheme.error else Color.Unspecified,
        )
        Button(onClick = { onOpenPassport(state.link) }) { Text("Open Pubky Passport") }
        Waiting("Waiting for your approval…")
        OutlinedButton(onClick = onCancel) { Text("Cancel") }
    }
}

@Composable
private fun SigningIn(
    state: AccountState.SigningIn,
    ringOnThisPhone: Boolean,
    onOpenRing: (String) -> Unit,
    onCancel: () -> Unit,
) {
    var showQr by rememberSaveable { mutableStateOf(false) }
    // As wide as the page's column, not as its widest line, so the QR code centres on the page.
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = PageMargin, vertical = Space.lg),
        verticalArrangement = Arrangement.spacedBy(Space.lg),
    ) {
        Text("Approve in Pubky Ring", style = MaterialTheme.typography.headlineSmall)
        when {
            state.returned -> {
                Waiting("Finishing the sign-in…")
                // Should the approval not arrive, the user can approve again.
                if (ringOnThisPhone) TextButton(onClick = { onOpenRing(state.link) }) { Text("Open Pubky Ring again") }
            }

            ringOnThisPhone && !showQr -> {
                Text(
                    if (state.relayChanged) {
                        "The sign-in moved to another relay. Open Pubky Ring again to approve it."
                    } else {
                        "Approve the sign-in in Pubky Ring, then come back to Pubky Maps."
                    },
                    style = MaterialTheme.typography.bodyLarge,
                )
                Button(onClick = { onOpenRing(state.link) }) { Text("Open Pubky Ring") }
                Waiting("Waiting for your approval…")
                TextButton(onClick = { showQr = true }) { Text("Use Pubky Ring on another device") }
            }

            else -> {
                Text(
                    if (ringOnThisPhone) {
                        "Scan this code with Pubky Ring on your other device."
                    } else {
                        "Scan this code with Pubky Ring on another device. Pubky Ring is not on this phone."
                    },
                    style = MaterialTheme.typography.bodyLarge,
                )
                SignInQrCode(state.link, Modifier.align(Alignment.CenterHorizontally))
                Waiting("Waiting for your approval…")
                if (!ringOnThisPhone) GetRing()
            }
        }
        OutlinedButton(onClick = onCancel) { Text("Cancel") }
    }
}

@Composable
private fun Waiting(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.md)) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The link as a QR code, dark on white in both themes (scanners expect that), with a quiet zone. */
@Composable
private fun SignInQrCode(
    link: String,
    modifier: Modifier = Modifier,
) {
    val painter = rememberQrCodePainter(link)
    Surface(modifier = modifier, shape = MaterialTheme.shapes.medium, color = Color.White) {
        Image(
            painter = painter,
            contentDescription = "QR code of the sign-in link",
            modifier =
                Modifier
                    .padding(Space.lg)
                    .size(240.dp),
        )
    }
}

@Composable
private fun GetRing() {
    val openLink = rememberSafeLinkOpener()
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Text("Get Pubky Ring", style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            OutlinedButton(onClick = { openLink(RING_PLAY_URL) }) { Text("Google Play") }
            OutlinedButton(onClick = { openLink(RING_APP_STORE_URL) }) { Text("App Store") }
            OutlinedButton(onClick = { openLink(RING_GITHUB_URL) }) { Text("GitHub") }
        }
    }
}

@Composable
private fun SignedIn(
    state: AccountState.SignedIn,
    onSignOut: () -> Unit,
    placeLabel: (String) -> String,
    onOpenPlace: ((place: String) -> Unit)?,
) {
    // Only the rows shown are named; naming a place may ask the core to spell it.
    val tags =
        remember(state.cached.tags, placeLabel) {
            state.cached.tags
                .take(LISTED_ITEMS)
                .map { PlaceRow(it.place, it.label, placeLabel(it.place)) }
        }
    val saved =
        remember(state.cached.bookmarks, placeLabel) {
            state.cached.bookmarks
                .take(LISTED_ITEMS)
                .map { PlaceRow(it.place, placeLabel(it.place), null) }
        }
    // While signing out the rows are the account's last look, no longer places to go to (as on the
    // Bookmarks page, which counts a signing-out account as signed out).
    val openPlace = onOpenPlace.takeUnless { state.signingOut }
    var confirmSignOut by rememberSaveable { mutableStateOf(false) }
    if (state.refreshing || state.signingOut) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
    ListItem(
        leadingContent = { Avatar(state.user) },
        headlineContent = {
            Text(
                state.user.name ?: "No profile name",
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        supportingContent = {
            Text(
                shortPubkyId(state.user.publicKey),
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.semantics { contentDescription = "Pubky ID ${state.user.publicKey}" },
            )
        },
    )
    ConnectionLine(state)
    ItemSection(
        title = "Your tags",
        count = state.cached.tags.size,
        empty = "No tags yet.",
        items = tags,
        icon = AppIcons.Tag,
        onOpen = openPlace,
    )
    ItemSection(
        title = "Your bookmarks",
        count = state.cached.bookmarks.size,
        empty = "No bookmarks yet.",
        items = saved,
        icon = AppIcons.Bookmark,
        onOpen = openPlace,
    )
    OutlinedButton(
        onClick = { confirmSignOut = true },
        enabled = !state.signingOut,
        modifier = Modifier.padding(horizontal = PageMargin, vertical = Space.lg),
    ) { Text("Sign out") }
    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign out?") },
            text = { Text("This phone forgets your Pubky data. It stays on your homeserver.") },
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

/** The user's initial in a circle: [size] 48 dp at the top of the Account page, 40 dp in the Settings row. */
@Composable
private fun Avatar(
    user: AccountUser,
    size: Dp = AvatarSize,
) {
    val initial = user.name?.firstOrNull()?.uppercaseChar()
    Box(
        Modifier
            .size(size)
            .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (initial != null) {
            Text(initial.toString(), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
        } else {
            Icon(AppIcons.AccountCircle, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}

@Composable
private fun ConnectionLine(state: AccountState.SignedIn) {
    val (text, offline) =
        when (state.connection) {
            Connection.Connecting -> {
                "Connecting to your homeserver…" to false
            }

            Connection.Online -> {
                (if (state.refreshing) "Reading your data from your homeserver…" else "Up to date with your homeserver") to
                    false
            }

            Connection.Offline -> {
                "Your homeserver can't be reached. Showing this phone's copy." to true
            }
        }
    Row(
        Modifier.padding(horizontal = PageMargin),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        if (offline) Icon(AppIcons.CloudOff, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A listed tag or bookmark: its [place] as the cache spells it, and its two lines. */
private class PlaceRow(
    val place: String,
    val headline: String,
    val supporting: String?,
)

/**
 * A section of the user's tags or bookmarks. Each row opens its place on the map ([onOpen]), as a
 * row of the Bookmarks page and of Google Maps' and CoMaps' own lists does, behind the icon of its
 * kind (tinted as on the Bookmarks page).
 */
@Composable
private fun ItemSection(
    title: String,
    count: Int,
    empty: String,
    items: List<PlaceRow>,
    icon: ImageVector,
    onOpen: ((place: String) -> Unit)?,
) {
    SectionHeader(if (count > 0) "$title ($count)" else title, padding = ItemSectionTitlePadding)
    if (items.isEmpty()) {
        Paragraph(empty)
        return
    }
    items.take(LISTED_ITEMS).forEach { row ->
        ListItem(
            headlineContent = { Text(row.headline, maxLines = ROW_LINES, overflow = TextOverflow.Ellipsis) },
            supportingContent = row.supporting?.let { { Text(it, maxLines = ROW_LINES, overflow = TextOverflow.Ellipsis) } },
            leadingContent = { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
            modifier = if (onOpen != null) Modifier.clickable { onOpen(row.place) } else Modifier,
        )
    }
    if (count > LISTED_ITEMS) Paragraph("and ${count - LISTED_ITEMS} more")
}

@Composable
private fun Paragraph(text: String) {
    PageIntro(text, padding = PaddingValues(horizontal = PageMargin, vertical = Space.sm))
}

/** A section's title on the Account page: the list pages' title, its margins the page's. */
private val ItemSectionTitlePadding = PaddingValues(start = PageMargin, end = PageMargin, top = Space.xl, bottom = Space.sm)

/** The Settings row of the account: who is signed in, or the way to sign in. */
@Composable
fun AccountSettingsRow(
    state: AccountState,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (headline, supporting) =
        when (state) {
            is AccountState.SignedIn -> {
                (state.user.name ?: shortPubkyId(state.user.publicKey)) to
                    if (state.connection == Connection.Offline) {
                        "${shortPubkyId(state.user.publicKey)} · homeserver unreachable"
                    } else {
                        shortPubkyId(state.user.publicKey)
                    }
            }

            is AccountState.SigningIn -> {
                "Signing in…" to if (state.signer == Signer.PubkyPassport) "Waiting for Pubky Passport" else "Waiting for Pubky Ring"
            }

            AccountState.Loading -> {
                "Account" to "Signing you in…"
            }

            is AccountState.SignedOut -> {
                "Sign in with Pubky Ring" to "Tag and bookmark places on Pubky"
            }

            is AccountState.Unavailable -> {
                "Account" to "Sign-in is not available on this phone"
            }
        }
    // The row family's, with the avatar in the icon's place: 40 dp, so the text starts at 72 dp.
    ListRow(
        title = headline,
        summary = supporting,
        end = RowEnd.Page,
        leading =
            if (state is AccountState.SignedIn) {
                { Avatar(state.user, size = RowAvatarSize) }
            } else {
                { Icon(AppIcons.AccountCircle, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            },
        // The headline is capped at two lines because a profile name can be of any length; the line wraps.
        titleMaxLines = 2,
        onClick = onOpen,
        onClickLabel = "Open",
        modifier = modifier,
    )
}

/** The avatar at the top of the Account page. */
private val AvatarSize = 48.dp

/** The avatar in Settings' Account row: Material's large list item leading size. */
private val RowAvatarSize = 40.dp
