package to.pubky.maps.osm

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import to.pubky.maps.place.formatCoordinate
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.floatingLabelClearance
import to.pubky.maps.write.Kept
import to.pubky.maps.write.KeptBadge
import to.pubky.maps.write.WritePage
import kotlin.random.Random

/** What the page says when a note was not sent. */
fun notSentText(answer: NoteAnswer): String =
    when (answer) {
        is NoteAnswer.Refused -> {
            "The server did not take the note: ${answer.reason.trimEnd('.')}."
        }

        NoteAnswer.NoAnswer -> {
            "No answer in time: the note may be on the map already. Send it again only if it is not there tomorrow."
        }

        NoteAnswer.Failed -> {
            "Not sent: the server had a problem. Send it again later."
        }

        NoteAnswer.Unauthorized -> {
            "Your OpenStreetMap sign-in ended. Sign in again in Settings, or tap Send to send without an account."
        }

        NoteAnswer.Sent, NoteAnswer.Unreachable -> {
            "Not sent: no server could be reached. Check your connection and send it again."
        }
    }

/** Where the note goes on the map, in words. */
internal fun NoteTarget.pointText(): String = "${formatCoordinate(point.lat)}, ${formatCoordinate(point.lon)}"

/** What a page names the note's place by: its name, else its point. */
internal fun NoteTarget.placeText(): String = name ?: pointText()

/**
 * Where the page's text says the note goes: the point, under a place's name in the top bar; "the point
 * above" when the top bar ([placeText]) already names the place by its point (a dropped pin), so the
 * page does not show the same coordinates twice.
 */
internal fun NoteTarget.whereText(): String = pointText().let { if (placeText() == it) "the point above" else it }

/**
 * Report a problem with the map at a place: a note to OpenStreetMap's mappers, public and without the
 * user's name, at the place's point. [send] is how the page's note went, null before Send.
 */
@Composable
fun NotePage(
    target: NoteTarget,
    text: String,
    onTextChange: (String) -> Unit,
    send: NoteSend?,
    onSend: () -> Unit,
    onClose: () -> Unit,
    osmUser: OsmUser? = null,
    stayAnonymous: Boolean = false,
    onStayAnonymousChange: (Boolean) -> Unit = {},
) {
    val sending = send == NoteSend.Sending
    WritePage(
        title = "Report a map problem",
        place = target.placeText(),
        onClose = onClose,
        action =
            if (send == NoteSend.Sent || send == NoteSend.Waiting) {
                null
            } else {
                { Button(onClick = onSend, enabled = !sending && canSendNote(target, text)) { Text(if (sending) "Sending" else "Send") } }
            },
    ) {
        if (send == NoteSend.Sent) {
            Done(
                "Thank you, your note is on the map",
                "OpenStreetMap's mappers see it at the place and fix the map there. That can take a few days.",
                onClose,
            )
        } else if (send == NoteSend.Waiting) {
            Done(
                "Your note waits on this phone",
                "No OpenStreetMap server could be reached. The app tries again by itself as soon as one can be, also when " +
                    "it is closed. Until then it is under Notes waiting in Settings.",
                onClose,
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                KeptBadge(Kept.Public)
                val whoText =
                    if (osmUser != null && !stayAnonymous) {
                        "Anyone can read it on OpenStreetMap, under your name (${osmUser.displayName}) for good, at ${target.whereText()}."
                    } else {
                        "Anyone can read it on OpenStreetMap. It goes without your name, at ${target.whereText()}."
                    }
                Text(
                    whoText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (osmUser != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = TouchTarget)
                                .toggleable(
                                    value = stayAnonymous,
                                    enabled = !sending,
                                    role = Role.Switch,
                                    onValueChange = onStayAnonymousChange,
                                ),
                    ) {
                        Column(Modifier.weight(1f).padding(end = Space.md)) {
                            Text("Stay anonymous", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "Send without your OpenStreetMap account",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = stayAnonymous, enabled = !sending, onCheckedChange = null)
                    }
                }
            }
            val left = noteCharactersLeft(target, text)
            OutlinedTextField(
                value = text,
                onValueChange = onTextChange,
                enabled = !sending,
                label = { Text("What is wrong or missing?") },
                placeholder = { Text("For example: it closed, it moved, the opening hours changed, the entrance is round the back.") },
                supportingText = noteCountText(left)?.let { { Text(it) } },
                isError = left < 0,
                minLines = 6,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth().floatingLabelClearance("What is wrong or missing?").heightIn(min = 160.dp),
            )
            (send as? NoteSend.NotSent)?.let {
                Text(
                    notSentText(it.answer),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            Text(
                "Volunteers who map OpenStreetMap read notes and fix the map for every app that uses it." +
                    if (target.name != null || target.osm != null) " The note names the place for them." else "",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** The page once its note left it: sent, or waiting on the phone. */
@Composable
private fun Done(
    title: String,
    text: String,
    onDone: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Button(onClick = onDone) { Text("Done") }
}

/**
 * How far the page saw its note get, kept with its text: a page laid out anew after Android stopped the
 * app finds no note of its own in a new [NoteController] (until its outbox was read, for a waiting
 * note), and must not offer the same public note again as if it had never left. [MaybeSent]: on its
 * way, or no answer came in time; it may be on the map. [Waiting]: in the outbox.
 */
internal enum class SeenSend { MaybeSent, Sent, Waiting }

/** What the page keeps of this send: a note refused or not reached by any server is not on the map and may go again. */
internal fun NoteSend.seen(): SeenSend? =
    when (this) {
        NoteSend.Sending -> SeenSend.MaybeSent
        NoteSend.Sent -> SeenSend.Sent
        NoteSend.Waiting -> SeenSend.Waiting
        is NoteSend.NotSent -> SeenSend.MaybeSent.takeIf { answer == NoteAnswer.NoAnswer }
    }

/**
 * What the page shows: the controller's [live] send, else what the page [seen] before the app was
 * stopped. A note that may have arrived shows [NoteAnswer.NoAnswer]'s text: send again only if it is
 * not on the map. A note seen waiting shows as waiting, also when the outbox has sent it since: it is
 * never offered again.
 */
internal fun shownSend(
    live: NoteSend?,
    seen: SeenSend?,
): NoteSend? =
    live ?: when (seen) {
        SeenSend.Sent -> NoteSend.Sent
        SeenSend.Waiting -> NoteSend.Waiting
        SeenSend.MaybeSent -> NoteSend.NotSent(NoteAnswer.NoAnswer)
        null -> null
    }

/**
 * The note page on the live [notes]: the text, the page's name and how far its note got kept over the
 * page being laid out anew, also after Android stopped the app.
 */
@Composable
fun NoteRoute(
    notes: NoteController,
    target: NoteTarget,
    onClose: () -> Unit,
    osmUser: OsmUser? = null,
) {
    val pageId = rememberSaveable { Random.nextLong().toULong().toString(36) }
    var text by rememberSaveable { mutableStateOf("") }
    var stayAnonymous by rememberSaveable { mutableStateOf(false) }
    var seen by rememberSaveable { mutableStateOf<SeenSend?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    val sends by notes.sends.collectAsStateWithLifecycle()
    val live = sends[pageId]
    LaunchedEffect(live, attempt) { if (live != null) seen = live.seen() }
    val close = {
        notes.forget(pageId)
        onClose()
    }
    SystemBack(onBack = close)
    NotePage(
        target = target,
        text = text,
        onTextChange = { text = it },
        send = shownSend(live, seen),
        onSend = {
            notes.send(pageId, target, text, signedIn = osmUser != null && !stayAnonymous)
            // Kept before the first frame, so a state saved before the controller's answer is seen still has it.
            notes.sends.value[pageId]?.let { seen = it.seen() }
            attempt++
        },
        onClose = close,
        osmUser = osmUser,
        stayAnonymous = stayAnonymous,
        onStayAnonymousChange = { stayAnonymous = it },
    )
}
