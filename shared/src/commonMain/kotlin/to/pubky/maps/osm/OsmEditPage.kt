package to.pubky.maps.osm

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import to.pubky.maps.config.ServerUrl
import to.pubky.maps.place.OpeningSchedule
import to.pubky.maps.place.Wheelchair
import to.pubky.maps.ui.NoteWithAction
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.floatingLabelClearance
import to.pubky.maps.write.Kept
import to.pubky.maps.write.KeptBadge
import to.pubky.maps.write.WritePage
import to.pubky.maps.write.WriteSection
import kotlin.random.Random

/** Plain-English message for a place correction that was not sent. */
fun editNotSentText(answer: OsmEditAnswer): String =
    when (answer) {
        is OsmEditAnswer.Refused -> {
            "OpenStreetMap did not take the edit: ${answer.reason.trimEnd('.')}."
        }

        is OsmEditAnswer.Conflict -> {
            "Someone updated this place on OpenStreetMap after you opened it. Your changes were not overwritten."
        }

        is OsmEditAnswer.NearbyDuplicate -> {
            "A similar place already exists nearby on OpenStreetMap. Update it instead, or confirm this is a different place."
        }

        OsmEditAnswer.Deleted -> {
            "This place was deleted on OpenStreetMap, so it can no longer be edited."
        }

        OsmEditAnswer.NoAnswer -> {
            "No answer in time: your edit may be on OpenStreetMap already. Check the place later before sending again."
        }

        OsmEditAnswer.MaybeSent -> {
            OSM_CREATE_MAYBE_SENT_REASON
        }

        OsmEditAnswer.Failed -> {
            "Not sent: the server had a problem. Send it again later."
        }

        OsmEditAnswer.Unauthorized -> {
            "Your OpenStreetMap sign-in ended. Sign in again to send your edit."
        }

        is OsmEditAnswer.Sent, OsmEditAnswer.Unreachable -> {
            "Not sent: no OpenStreetMap server could be reached."
        }
    }

/**
 * Full-screen "Correct this place" flow: edits hours, phone, website, wheelchair, diet, payment, or
 * closed for good, then previews old vs new values before sending to OpenStreetMap API v0.6.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OsmEditPage(
    target: OsmEditTarget,
    form: OsmPlaceFormState,
    onFormChange: (OsmPlaceFormState) -> Unit,
    baseTags: Map<String, String>?,
    fetching: Boolean,
    fetchError: OsmEditFetchResult?,
    reviewing: Boolean,
    onReview: () -> Unit,
    onBackToForm: () -> Unit,
    comment: String,
    onCommentChange: (String) -> Unit,
    send: OsmEditSend?,
    onSend: () -> Unit,
    onAcceptRemote: (OsmElementSnapshot) -> Unit,
    onClose: () -> Unit,
    osmUser: OsmUser?,
    wrongServerNote: String? = null,
    onSignIn: (() -> Unit)? = null,
    onOpenOsmAccount: (() -> Unit)? = null,
    onDeleteWaiting: (() -> Unit)? = null,
) {
    val validation = validateOsmPlaceForm(form, baseTags)
    val (_, changes) = buildOsmPlaceDiff(baseTags, form)
    val sending = send == OsmEditSend.Sending
    val canReview = !fetching && fetchError != OsmEditFetchResult.Deleted && changes.isNotEmpty() && validation.valid
    val canSend = !sending && !fetching && osmUser != null && wrongServerNote == null && changes.isNotEmpty() && validation.valid
    val placeLabel = target.name ?: target.osm.routeText

    val barAction: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? =
        when {
            send == OsmEditSend.Sent || send == OsmEditSend.Waiting || fetchError == OsmEditFetchResult.Deleted -> {
                null
            }

            send is OsmEditSend.NotSent &&
                (send.answer == OsmEditAnswer.NoAnswer || send.answer == OsmEditAnswer.Deleted) -> {
                null
            }

            reviewing -> {
                {
                    Button(onClick = onSend, enabled = canSend) {
                        Text(if (sending) "Sending" else "Send")
                    }
                }
            }

            else -> {
                {
                    Button(onClick = onReview, enabled = canReview) {
                        Text("Review")
                    }
                }
            }
        }

    val backToFormOnClose =
        reviewing &&
            send != OsmEditSend.Sent &&
            send != OsmEditSend.Waiting &&
            fetchError != OsmEditFetchResult.Deleted &&
            (send as? OsmEditSend.NotSent)?.answer != OsmEditAnswer.NoAnswer &&
            (send as? OsmEditSend.NotSent)?.answer != OsmEditAnswer.Deleted

    WritePage(
        title = "Correct this place",
        place = placeLabel,
        onClose = if (backToFormOnClose) onBackToForm else onClose,
        action = barAction,
        navigationBack = backToFormOnClose,
    ) {
        when {
            send == OsmEditSend.Sent -> {
                EditDone(
                    title = "Thank you, your edit is on OpenStreetMap",
                    text = "The place page shows your update now. The map updates later.",
                    onDone = onClose,
                )
            }

            send == OsmEditSend.Waiting -> {
                EditDone(
                    title = "Your edit waits on this phone",
                    text =
                        "No OpenStreetMap server could be reached. The app tries again by itself as soon as one can be, " +
                            "also when it is closed. The place page shows your update now.",
                    onDone = onClose,
                )
            }

            fetchError == OsmEditFetchResult.Deleted || (send as? OsmEditSend.NotSent)?.answer == OsmEditAnswer.Deleted -> {
                Text(
                    "This place was deleted on OpenStreetMap, so it can no longer be edited.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                if (onDeleteWaiting != null) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Space.sm),
                        verticalArrangement = Arrangement.spacedBy(Space.sm),
                    ) {
                        Button(onClick = onDeleteWaiting) { Text("Delete edit") }
                        OutlinedButton(onClick = onClose) { Text("Done") }
                    }
                } else {
                    Button(onClick = onClose) { Text("Done") }
                }
            }

            send is OsmEditSend.NotSent && send.answer == OsmEditAnswer.NoAnswer -> {
                EditDone(
                    title = "No answer in time",
                    text = editNotSentText(send.answer),
                    onDone = onClose,
                )
            }

            reviewing -> {
                ReviewSection(
                    changes = changes,
                    comment = comment,
                    onCommentChange = onCommentChange,
                    surveyed = form.surveyed,
                    osmUser = osmUser,
                    wrongServerNote = wrongServerNote,
                    sending = sending,
                    send = send,
                    onSignIn = onSignIn,
                    onOpenOsmAccount = onOpenOsmAccount,
                    onBackToForm = onBackToForm,
                    onAcceptRemote = onAcceptRemote,
                )
            }

            else -> {
                EditAccountBanner(
                    osmUser = osmUser,
                    wrongServerNote = wrongServerNote,
                    onSignIn = onSignIn,
                    onOpenOsmAccount = onOpenOsmAccount,
                )
                if (fetching) {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(
                            "Loading current OpenStreetMap details…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else if (fetchError == OsmEditFetchResult.Unreachable || fetchError == OsmEditFetchResult.Failed) {
                    Text(
                        "Could not load current OpenStreetMap tags. You can still enter your changes; the app checks OpenStreetMap before sending.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                val alreadyDisused = baseTags != null && isAlreadyDisusedPoi(baseTags)
                if (alreadyDisused) {
                    Text(
                        "This place is already marked closed for good on OpenStreetMap.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                val fieldsEnabled = !fetching && !form.closedForGood
                val canMarkClosed = !alreadyDisused && (baseTags == null || primaryPoiTag(baseTags) != null)
                OsmPlaceDetailSections(
                    form = form,
                    onFormChange = onFormChange,
                    baseTags = baseTags,
                    validation = validation,
                    fieldsEnabled = fieldsEnabled,
                    verificationEnabled = !fetching,
                    showClosedOption = canMarkClosed,
                    siteServices = osmSiteServicesForEdit(baseTags, target.siteKind),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OsmPlaceDetailSections(
    form: OsmPlaceFormState,
    onFormChange: (OsmPlaceFormState) -> Unit,
    baseTags: Map<String, String>?,
    validation: OsmFormValidation,
    fieldsEnabled: Boolean,
    verificationEnabled: Boolean,
    showClosedOption: Boolean,
    siteServices: List<OsmSiteService> = emptyList(),
) {
    WriteSection("Details") {
        val hoursTrimmed = form.openingHours.trim()
        val hoursHint =
            when {
                validation.hoursTooLong -> {
                    "Too long for OpenStreetMap"
                }

                hoursTrimmed.isNotEmpty() && OpeningSchedule.parse(hoursTrimmed) == null -> {
                    "Check format (e.g. Mo-Fr 09:00-18:00 or 24/7)"
                }

                else -> {
                    "e.g. Mo-Fr 09:00-18:00; Sa 09:00-14:00"
                }
            }
        OutlinedTextField(
            value = form.openingHours,
            onValueChange = { onFormChange(form.copy(openingHours = it)) },
            enabled = fieldsEnabled,
            label = { Text("Opening hours") },
            supportingText = { Text(hoursHint) },
            isError = validation.hoursTooLong,
            singleLine = true,
            modifier = Modifier.fillMaxWidth().floatingLabelClearance("Opening hours"),
        )
        OutlinedTextField(
            value = form.phone,
            onValueChange = { onFormChange(form.copy(phone = it)) },
            enabled = fieldsEnabled,
            label = { Text("Phone") },
            supportingText = validation.phoneError?.let { msg -> { Text(msg) } },
            isError = validation.phoneError != null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
            modifier = Modifier.fillMaxWidth().floatingLabelClearance("Phone"),
        )
        OutlinedTextField(
            value = form.website,
            onValueChange = { onFormChange(form.copy(website = it)) },
            enabled = fieldsEnabled,
            label = { Text("Website") },
            supportingText = validation.websiteError?.let { msg -> { Text(msg) } },
            isError = validation.websiteError != null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth().floatingLabelClearance("Website"),
        )
    }

    OsmSiteServicesSection(
        services = siteServices,
        answers = form.services,
        enabled = fieldsEnabled,
        onAnswer = { service, answer ->
            onFormChange(
                form.copy(
                    services = if (answer == null) form.services - service else form.services + (service to answer),
                ),
            )
        },
        baseTags = baseTags,
    )

    WriteSection("Accessibility and diet") {
        Text("Wheelchair access", style = MaterialTheme.typography.labelLarge)
        unmappedChipOsmValue(baseTags, "wheelchair")?.let { raw ->
            Text(
                "On OpenStreetMap now: $raw",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            listOf(Wheelchair.Yes to "Yes", Wheelchair.Limited to "Limited", Wheelchair.No to "No").forEach { (choice, label) ->
                FilterChip(
                    selected = form.wheelchair == choice,
                    onClick = {
                        onFormChange(form.copy(wheelchair = if (form.wheelchair == choice) null else choice))
                    },
                    enabled = fieldsEnabled,
                    label = { Text(label) },
                )
            }
        }
        Text("Vegan", style = MaterialTheme.typography.labelLarge)
        unmappedChipOsmValue(baseTags, "diet:vegan")?.let { raw ->
            Text(
                "On OpenStreetMap now: $raw",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            OsmDietChoice.entries.forEach { choice ->
                FilterChip(
                    selected = form.vegan == choice,
                    onClick = { onFormChange(form.copy(vegan = if (form.vegan == choice) null else choice)) },
                    enabled = fieldsEnabled,
                    label = { Text(choice.label) },
                )
            }
        }
        Text("Vegetarian", style = MaterialTheme.typography.labelLarge)
        unmappedChipOsmValue(baseTags, "diet:vegetarian")?.let { raw ->
            Text(
                "On OpenStreetMap now: $raw",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            OsmDietChoice.entries.forEach { choice ->
                FilterChip(
                    selected = form.vegetarian == choice,
                    onClick = {
                        onFormChange(form.copy(vegetarian = if (form.vegetarian == choice) null else choice))
                    },
                    enabled = fieldsEnabled,
                    label = { Text(choice.label) },
                )
            }
        }
    }

    WriteSection("Payment") {
        OsmPaymentKind.entries.forEach { kind ->
            YesNoRow(
                label = kind.label,
                answer = form.payments[kind],
                enabled = fieldsEnabled,
                onAnswer = { answer ->
                    onFormChange(
                        form.copy(
                            payments = if (answer == null) form.payments - kind else form.payments + (kind to answer),
                        ),
                    )
                },
                note = unmappedChipOsmValue(baseTags, kind.osmKey)?.let { "On OpenStreetMap: $it" },
            )
        }
    }

    if (showClosedOption) {
        WriteSection("Place status") {
            SwitchOptionRow(
                title = "Closed for good",
                summary = "Mark this place permanently closed on OpenStreetMap",
                checked = form.closedForGood,
                enabled = verificationEnabled,
                onCheckedChange = { onFormChange(form.copy(closedForGood = it)) },
            )
            if (form.closedForGood) {
                Text(
                    "Other fields stay unchanged when marking a place closed for good.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    WriteSection("Verification") {
        SwitchOptionRow(
            title = "I checked this in person",
            summary = "Adds source=survey to your OpenStreetMap edit",
            checked = form.surveyed,
            enabled = verificationEnabled,
            onCheckedChange = { onFormChange(form.copy(surveyed = it)) },
        )
    }
}

/** The test tag of [YesNoRow] [label]'s Yes ([yes]) or No chip. */
fun yesNoChipTag(
    label: String,
    yes: Boolean,
): String = "yes-no:$label:${if (yes) "Yes" else "No"}"

/**
 * Shared **Services** section for caravan sites, camp sites, and car parks, used by both
 * [OsmAddPlacePage] and [OsmEditPage]. When [baseTags] is provided, unmapped OpenStreetMap tag
 * values and unset-row related tags (`laundry`, `charge`, `sanitary_dump_station:grey_water`,
 * `sanitary_dump_station:chemical_toilet`) are displayed below each row via [osmSiteServiceNote]
 * so mappers see them before answering.
 */
@Composable
internal fun OsmSiteServicesSection(
    services: List<OsmSiteService>,
    answers: Map<OsmSiteService, Boolean?>,
    enabled: Boolean,
    onAnswer: (OsmSiteService, Boolean?) -> Unit,
    baseTags: Map<String, String>? = null,
) {
    if (services.isEmpty()) return
    WriteSection("Services") {
        Text(
            "Answer what you saw and leave the rest open. Overnight searches filter by these.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        services.forEach { service ->
            YesNoRow(
                label = service.label,
                answer = answers[service],
                enabled = enabled,
                onAnswer = { answer -> onAnswer(service, answer) },
                note = osmSiteServiceNote(baseTags, service),
            )
        }
    }
}

/**
 * One Yes/No question of an OpenStreetMap form, [label] with its [note] beside a Yes and a No chip: tapping the
 * chosen chip again takes the answer back ([onAnswer] null).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun YesNoRow(
    label: String,
    answer: Boolean?,
    enabled: Boolean,
    onAnswer: (Boolean?) -> Unit,
    note: String? = null,
) {
    NoteWithAction(
        modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
        note = {
            Column(Modifier.padding(end = Space.sm)) {
                Text(label, style = MaterialTheme.typography.bodyLarge)
                if (note != null) {
                    Text(
                        note,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        action = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                FilterChip(
                    selected = answer == true,
                    onClick = { onAnswer(if (answer == true) null else true) },
                    enabled = enabled,
                    label = { Text("Yes") },
                    modifier = Modifier.testTag(yesNoChipTag(label, true)),
                )
                FilterChip(
                    selected = answer == false,
                    onClick = { onAnswer(if (answer == false) null else false) },
                    enabled = enabled,
                    label = { Text("No") },
                    modifier = Modifier.testTag(yesNoChipTag(label, false)),
                )
            }
        },
    )
}

@Composable
internal fun EditAccountBanner(
    osmUser: OsmUser?,
    wrongServerNote: String?,
    onSignIn: (() -> Unit)?,
    onOpenOsmAccount: (() -> Unit)?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        KeptBadge(Kept.Public)
        when {
            osmUser == null -> {
                Text(
                    "Sign in with OpenStreetMap to send edits. Your edits are public under your OpenStreetMap name for good.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (onSignIn != null) {
                    Button(onClick = onSignIn) { Text("Sign in with OpenStreetMap") }
                } else if (onOpenOsmAccount != null) {
                    OutlinedButton(onClick = onOpenOsmAccount) { Text("OpenStreetMap account") }
                }
            }

            wrongServerNote != null -> {
                Text(
                    wrongServerNote,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                onOpenOsmAccount?.let { open ->
                    OutlinedButton(onClick = open) { Text("OpenStreetMap account") }
                }
            }

            else -> {
                Text(
                    "Anyone can see your edit on OpenStreetMap, under your name (${osmUser.displayName}) for good.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun ReviewSection(
    changes: List<OsmEditChange>,
    comment: String,
    onCommentChange: (String) -> Unit,
    surveyed: Boolean,
    osmUser: OsmUser?,
    wrongServerNote: String?,
    sending: Boolean,
    send: OsmEditSend?,
    onSignIn: (() -> Unit)?,
    onOpenOsmAccount: (() -> Unit)?,
    onBackToForm: () -> Unit,
    onAcceptRemote: (OsmElementSnapshot) -> Unit,
) {
    EditAccountBanner(
        osmUser = osmUser,
        wrongServerNote = wrongServerNote,
        onSignIn = onSignIn,
        onOpenOsmAccount = onOpenOsmAccount,
    )
    Text(
        "Review changes",
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.semantics { heading() },
    )
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(Space.lg),
            verticalArrangement = Arrangement.spacedBy(Space.md),
        ) {
            changes.forEach { change ->
                Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    Text(
                        change.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    change.oldDisplay?.let { old ->
                        Text(
                            "Before: $old",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        if (change.oldDisplay != null) "After: ${change.newDisplay}" else change.newDisplay,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
    OutlinedTextField(
        value = comment,
        onValueChange = { if (it.length <= OSM_TAG_MAX_CHARS) onCommentChange(it) },
        enabled = !sending,
        label = { Text("Change summary") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier = Modifier.fillMaxWidth().floatingLabelClearance("Change summary"),
    )
    if (surveyed) {
        Text(
            "Source: checked in person (source=survey).",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    val answer = (send as? OsmEditSend.NotSent)?.answer
    if (answer != null) {
        Text(
            editNotSentText(answer),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (answer is OsmEditAnswer.Conflict) {
            ConflictDetails(
                conflict = answer,
                onAcceptRemote = onAcceptRemote,
                onBackToForm = onBackToForm,
            )
        } else if (answer == OsmEditAnswer.Unauthorized) {
            onSignIn?.let { signIn ->
                Button(onClick = signIn) { Text("Sign in with OpenStreetMap") }
            } ?: onOpenOsmAccount?.let { open ->
                OutlinedButton(onClick = open) { Text("OpenStreetMap account") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ConflictDetails(
    conflict: OsmEditAnswer.Conflict,
    onAcceptRemote: (OsmElementSnapshot) -> Unit,
    onBackToForm: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        if (conflict.conflicts.isNotEmpty()) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    Modifier.padding(Space.lg),
                    verticalArrangement = Arrangement.spacedBy(Space.sm),
                ) {
                    conflict.conflicts.forEach { item ->
                        Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                            Text(
                                item.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Text(
                                "Your value: ${item.yourValue ?: "Removed"}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Text(
                                "OpenStreetMap now: ${item.currentOsmValue ?: "Not set"}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            conflict.liveElement?.let { live ->
                Button(onClick = { onAcceptRemote(live) }) { Text("Use OpenStreetMap's values") }
            }
            OutlinedButton(onClick = onBackToForm) { Text("Back to form") }
        }
    }
}

/**
 * A switch with its [title] and [summary]; the whole row is one control. The switch sits beside the
 * text while every word of it fits there, else under the text at the end: at 200 % font on a 280 dp
 * split screen the column beside the switch is narrower than "OpenStreetMap", which then broke
 * mid-word ("OpenStreetMa / p").
 */
@Composable
internal fun SwitchOptionRow(
    title: String,
    summary: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Layout(
        contents =
            listOf(
                {
                    Column {
                        Text(title, style = MaterialTheme.typography.bodyLarge)
                        Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                { Switch(checked = checked, enabled = enabled, onCheckedChange = null) },
            ),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = TouchTarget)
                .toggleable(
                    value = checked,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                ),
    ) { (textParts, switchParts), constraints ->
        val switchPlaceable = switchParts.single().measure(constraints.copy(minWidth = 0, minHeight = 0))
        val text = textParts.single()
        val gap = (Space.md + Space.sm).roundToPx()
        val width =
            if (constraints.hasBoundedWidth) {
                constraints.maxWidth
            } else {
                constraints.constrainWidth(text.maxIntrinsicWidth(Constraints.Infinity) + gap + switchPlaceable.width)
            }
        val besideWidth = (width - gap - switchPlaceable.width).coerceAtLeast(0)
        // A text's min intrinsic width is its longest word.
        val beside = text.minIntrinsicWidth(Constraints.Infinity) <= besideWidth
        val textPlaceable = text.measure(Constraints(maxWidth = if (beside) besideWidth else width))
        val under = Space.xs.roundToPx()
        val contentHeight =
            if (beside) {
                maxOf(textPlaceable.height, switchPlaceable.height)
            } else {
                textPlaceable.height + under + switchPlaceable.height
            }
        val height = constraints.constrainHeight(contentHeight)
        layout(width, height) {
            if (beside) {
                textPlaceable.placeRelative(0, Alignment.CenterVertically.align(textPlaceable.height, height))
                switchPlaceable.placeRelative(
                    width - switchPlaceable.width,
                    Alignment.CenterVertically.align(switchPlaceable.height, height),
                )
            } else {
                textPlaceable.placeRelative(0, 0)
                switchPlaceable.placeRelative(width - switchPlaceable.width, textPlaceable.height + under)
            }
        }
    }
}

@Composable
internal fun EditDone(
    title: String,
    text: String,
    onDone: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(Space.sm),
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

internal enum class SeenEditSend { MaybeSent, Sent, Waiting }

internal fun OsmEditSend.seen(): SeenEditSend? =
    when (this) {
        OsmEditSend.Sending -> SeenEditSend.MaybeSent
        OsmEditSend.Sent -> SeenEditSend.Sent
        OsmEditSend.Waiting -> SeenEditSend.Waiting
        is OsmEditSend.NotSent -> SeenEditSend.MaybeSent.takeIf { answer == OsmEditAnswer.NoAnswer || answer == OsmEditAnswer.MaybeSent }
    }

internal fun shownEditSend(
    live: OsmEditSend?,
    seen: SeenEditSend?,
): OsmEditSend? =
    live ?: when (seen) {
        SeenEditSend.Sent -> OsmEditSend.Sent
        SeenEditSend.Waiting -> OsmEditSend.Waiting
        SeenEditSend.MaybeSent -> OsmEditSend.NotSent(OsmEditAnswer.NoAnswer)
        null -> null
    }

private inline fun <E : Enum<E>> restoreOptionalEnum(
    raw: Any?,
    entries: List<E>,
    onInvalid: () -> Nothing,
): E? =
    when (raw) {
        null -> null
        is String -> entries.firstOrNull { it.name == raw } ?: onInvalid()
        else -> onInvalid()
    }

internal fun <E : Enum<E>> encodeYesNoMap(values: Map<E, Boolean?>): String =
    values.entries
        .mapNotNull { (k, v) -> v?.let { "${k.name}=$it" } }
        .joinToString(",")

internal inline fun <E : Enum<E>> decodeYesNoMap(
    raw: String,
    entries: List<E>,
    onInvalid: () -> Nothing,
): Map<E, Boolean> {
    if (raw.isEmpty()) return emptyMap()
    return buildMap {
        for (entry in raw.split(',')) {
            val parts = entry.split('=')
            if (parts.size != 2) onInvalid()
            val key = entries.firstOrNull { it.name == parts[0] } ?: onInvalid()
            val value = parts[1].toBooleanStrictOrNull() ?: onInvalid()
            put(key, value)
        }
    }
}

internal val OsmPlaceFormSaver: Saver<OsmPlaceFormState, Any> =
    listSaver<OsmPlaceFormState, Any?>(
        save = { form ->
            listOf(
                form.openingHours,
                form.phone,
                form.website,
                form.wheelchair?.name,
                form.vegan?.name,
                form.vegetarian?.name,
                form.closedForGood,
                form.surveyed,
                encodeYesNoMap(form.payments),
                encodeYesNoMap(form.services),
            )
        },
        restore = { saved ->
            // 9 items: saved before services were asked on edit forms, or passed by OsmAddPlaceFormSaver.
            if (saved.size != 9 && saved.size != 10) return@listSaver null
            val openingHours = saved[0] as? String ?: return@listSaver null
            val phone = saved[1] as? String ?: return@listSaver null
            val website = saved[2] as? String ?: return@listSaver null
            val wheelchair = restoreOptionalEnum(saved[3], Wheelchair.entries) { return@listSaver null }
            val vegan = restoreOptionalEnum(saved[4], OsmDietChoice.entries) { return@listSaver null }
            val vegetarian = restoreOptionalEnum(saved[5], OsmDietChoice.entries) { return@listSaver null }
            val closedForGood = saved[6] as? Boolean ?: return@listSaver null
            val surveyed = saved[7] as? Boolean ?: return@listSaver null
            val paymentsRaw = saved[8] as? String ?: return@listSaver null
            val payments = decodeYesNoMap(paymentsRaw, OsmPaymentKind.entries) { return@listSaver null }
            val services =
                if (saved.size == 9) {
                    emptyMap()
                } else {
                    val servicesRaw = saved[9] as? String ?: return@listSaver null
                    decodeYesNoMap(servicesRaw, OsmSiteService.entries) { return@listSaver null }
                }
            OsmPlaceFormState(
                openingHours = openingHours,
                phone = phone,
                website = website,
                wheelchair = wheelchair,
                vegan = vegan,
                vegetarian = vegetarian,
                payments = payments,
                services = services,
                closedForGood = closedForGood,
                surveyed = surveyed,
            )
        },
    )

/** Live OpenStreetMap place-edit screen wired to [osmEdits], [osmAccount], and [onClose]. */
@Composable
fun OsmEditRoute(
    osmEdits: OsmEditController,
    target: OsmEditTarget,
    onClose: () -> Unit,
    onOpenOsmAccount: () -> Unit,
    osmAccount: OsmAccountUi? = null,
    activeServerName: String = "OpenStreetMap",
    activeServerUrl: String = "",
    waitingEditId: String? = null,
) {
    val waitingEdit = remember(waitingEditId) { waitingEditId?.let { osmEdits.waitingEdit(it) } }
    val effectiveTarget =
        if (target.siteKind == null && waitingEdit?.target?.siteKind != null) {
            target.copy(siteKind = waitingEdit.target.siteKind)
        } else {
            target
        }
    val pageId = rememberSaveable(waitingEditId) { waitingEditId ?: Random.nextLong().toULong().toString(36) }
    var form by rememberSaveable(stateSaver = OsmPlaceFormSaver) {
        mutableStateOf(
            if (waitingEdit != null) {
                val base = waitingEdit.conflict?.liveTags.orEmpty()
                val patched =
                    if (waitingEdit.patch.closedForGood) base else waitingEdit.patch.applyTo(base)
                OsmPlaceFormState
                    .fromOsmTags(patched)
                    .copy(closedForGood = waitingEdit.patch.closedForGood, surveyed = waitingEdit.surveyed)
            } else {
                OsmPlaceFormState()
            },
        )
    }
    var formInitialized by rememberSaveable { mutableStateOf(waitingEdit != null) }
    var baseTagsLoaded by rememberSaveable {
        mutableStateOf(
            waitingEdit != null &&
                (waitingEdit.status == WaitingOsmEditStatus.Deleted || waitingEdit.conflict?.liveTags != null),
        )
    }
    var baseTags by rememberSaveable { mutableStateOf<Map<String, String>?>(waitingEdit?.conflict?.liveTags) }
    var fetching by remember { mutableStateOf(!baseTagsLoaded && (waitingEdit != null || !formInitialized)) }
    var fetchError by remember {
        mutableStateOf<OsmEditFetchResult?>(
            if (waitingEdit?.status == WaitingOsmEditStatus.Deleted) OsmEditFetchResult.Deleted else null,
        )
    }
    var reviewing by rememberSaveable {
        mutableStateOf(
            waitingEdit != null &&
                waitingEdit.status != WaitingOsmEditStatus.Waiting &&
                waitingEdit.status != WaitingOsmEditStatus.Deleted,
        )
    }
    var comment by rememberSaveable { mutableStateOf(waitingEdit?.comment.orEmpty()) }
    var seen by rememberSaveable { mutableStateOf<SeenEditSend?>(null) }
    var clearedWaitingSend by rememberSaveable { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }

    val sends by osmEdits.sends.collectAsStateWithLifecycle()
    val live = sends[pageId]
    LaunchedEffect(live, attempt) {
        when {
            live == null -> Unit
            live is OsmEditSend.NotSent && live.answer != OsmEditAnswer.NoAnswer && live.answer != OsmEditAnswer.MaybeSent -> seen = null
            else -> seen = live.seen()
        }
    }

    val accountState =
        osmAccount
            ?.controller
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val signedIn = (accountState as? OsmAccountState.SignedIn)?.takeUnless { it.signingOut }
    val wrongServerNote =
        signedIn?.takeIf { activeServerUrl.isNotEmpty() && ServerUrl.parse(it.serverUrl) != ServerUrl.parse(activeServerUrl) }?.let {
            "Your OpenStreetMap sign-in is on ${it.serverName}, while Settings uses $activeServerName."
        }

    fun pruneHiddenServices(
        current: OsmPlaceFormState,
        liveTags: Map<String, String>?,
    ): OsmPlaceFormState {
        liveTags ?: return current
        val allowed = osmSiteServicesForEdit(liveTags, effectiveTarget.siteKind).toSet()
        val liveServices = OsmPlaceFormState.fromOsmTags(liveTags).services
        val prunedServices =
            current.services.filterKeys { it in allowed } +
                liveServices.filterKeys { it !in allowed }
        return if (prunedServices == current.services) current else current.copy(services = prunedServices)
    }

    val scope = rememberCoroutineScope()
    LaunchedEffect(effectiveTarget.osm, waitingEditId) {
        if (baseTagsLoaded || (waitingEdit == null && formInitialized)) {
            fetching = false
            return@LaunchedEffect
        }
        fetching = true
        fetchError = null
        when (val result = osmEdits.fetchLive(effectiveTarget.osm)) {
            is OsmEditFetchResult.Loaded -> {
                baseTags = result.element.tags
                baseTagsLoaded = true
                form =
                    if (waitingEdit != null) {
                        val patched =
                            if (waitingEdit.patch.closedForGood) {
                                result.element.tags
                            } else {
                                waitingEdit.patch.applyTo(result.element.tags)
                            }
                        val restored =
                            OsmPlaceFormState
                                .fromOsmTags(patched)
                                .copy(closedForGood = waitingEdit.patch.closedForGood, surveyed = waitingEdit.surveyed)
                        if (reviewing) restored else pruneHiddenServices(restored, result.element.tags)
                    } else {
                        OsmPlaceFormState.fromOsmTags(result.element.tags)
                    }
                formInitialized = true
            }

            OsmEditFetchResult.Deleted -> {
                fetchError = OsmEditFetchResult.Deleted
            }

            OsmEditFetchResult.Unreachable, OsmEditFetchResult.Failed -> {
                fetchError = result
            }
        }
        fetching = false
    }

    val close = {
        osmEdits.forget(pageId)
        onClose()
    }
    val restoredWaitingSend =
        if (!clearedWaitingSend) {
            waitingEdit?.takeIf { it.status != WaitingOsmEditStatus.Waiting }?.let { OsmEditSend.NotSent(it.toAnswer()) }
        } else {
            null
        }
    val shownSend = shownEditSend(live, seen) ?: restoredWaitingSend
    val backToFormOnSystemBack =
        reviewing &&
            shownSend != OsmEditSend.Sent &&
            shownSend != OsmEditSend.Waiting &&
            fetchError != OsmEditFetchResult.Deleted &&
            (shownSend as? OsmEditSend.NotSent)?.answer != OsmEditAnswer.NoAnswer &&
            (shownSend as? OsmEditSend.NotSent)?.answer != OsmEditAnswer.Deleted
    val backToForm: () -> Unit = {
        osmEdits.clearSend(pageId)
        seen = null
        clearedWaitingSend = true
        form = pruneHiddenServices(form, baseTags)
        reviewing = false
    }
    SystemBack(onBack = if (backToFormOnSystemBack) backToForm else close)

    OsmEditPage(
        target = effectiveTarget,
        form = form,
        onFormChange = {
            form = it
            formInitialized = true
        },
        baseTags = baseTags,
        fetching = fetching,
        fetchError = fetchError,
        reviewing = reviewing,
        onReview = {
            val (_, changes) = buildOsmPlaceDiff(baseTags, form)
            if (comment.isBlank()) {
                comment = buildOsmChangesetComment(effectiveTarget.name, changes, form.closedForGood)
            }
            reviewing = true
        },
        onBackToForm = backToForm,
        comment = comment,
        onCommentChange = { comment = it },
        send = shownSend,
        onSend = {
            val (patch, changes) = buildOsmPlaceDiff(baseTags, form)
            val sendComment =
                comment.trim().ifEmpty { buildOsmChangesetComment(effectiveTarget.name, changes, form.closedForGood) }
            clearedWaitingSend = true
            osmEdits.send(pageId, effectiveTarget, patch, sendComment, form.surveyed)
            osmEdits.sends.value[pageId]?.let { s ->
                seen = if (s is OsmEditSend.NotSent && s.answer != OsmEditAnswer.NoAnswer) null else s.seen()
            }
            attempt++
        },
        onAcceptRemote = { remote ->
            osmEdits.clearSend(pageId)
            if (waitingEditId != null) osmEdits.withdraw(waitingEditId)
            seen = null
            clearedWaitingSend = true
            fetchError = null
            baseTags = remote.tags
            baseTagsLoaded = true
            form = OsmPlaceFormState.fromOsmTags(remote.tags).copy(surveyed = form.surveyed)
            formInitialized = true
            comment = ""
            reviewing = false
        },
        onClose = close,
        osmUser = signedIn?.user,
        wrongServerNote = wrongServerNote,
        onSignIn = osmAccount?.let { { scope.launch { onOpenOsmAccount() } } },
        onOpenOsmAccount = onOpenOsmAccount,
        onDeleteWaiting =
            waitingEditId?.let { id ->
                {
                    osmEdits.withdraw(id)
                    close()
                }
            },
    )
}
