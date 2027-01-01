package to.pubky.maps.osm

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import to.pubky.maps.config.ServerUrl
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.formatCoordinate
import to.pubky.maps.search.CategoryPresets
import to.pubky.maps.search.CountryLanguages
import to.pubky.maps.search.OsmPlaceCategory
import to.pubky.maps.search.filterOsmPlaceCategories
import to.pubky.maps.search.osmPlaceCategories
import to.pubky.maps.ui.NoteWithAction
import to.pubky.maps.ui.OutlinedSingleLineField
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.factsLine
import to.pubky.maps.ui.floatingLabelClearance
import to.pubky.maps.ui.unbrokenFact
import to.pubky.maps.write.WritePage
import to.pubky.maps.write.WriteSection
import kotlin.math.roundToInt
import kotlin.random.Random

private const val NEARBY_UNMATCHED_LIMIT_METERS = 45.0
private const val NEARBY_UNMATCHED_MAX_ROWS = 3
private const val CATEGORY_CHIPS_LIMIT = 10

/**
 * Full-screen "Add a missing place" flow at a pin: checks nearby existing OpenStreetMap places,
 * lets the user switch to updating an existing one or add a new node with category, name and
 * optional details, then previews before sending to OpenStreetMap API v0.6.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OsmAddPlacePage(
    point: GeoPoint,
    form: OsmAddPlaceFormState,
    onFormChange: (OsmAddPlaceFormState) -> Unit,
    categoryQuery: String,
    onCategoryQueryChange: (String) -> Unit,
    categories: List<OsmPlaceCategory>,
    nearbyPlaces: List<OsmNearbyPlace>,
    fetchingNearby: Boolean,
    nearbyError: OsmNearbyFetchResult?,
    reviewing: Boolean,
    onReview: () -> Unit,
    onBackToForm: () -> Unit,
    comment: String,
    onCommentChange: (String) -> Unit,
    send: OsmEditSend?,
    onSend: () -> Unit,
    onConfirmNearbyAndSend: (List<OsmNearbyPlace>) -> Unit,
    onSwitchToEdit: (OsmEditTarget) -> Unit,
    onClose: () -> Unit,
    osmUser: OsmUser?,
    wrongServerNote: String? = null,
    onSignIn: (() -> Unit)? = null,
    onOpenOsmAccount: (() -> Unit)? = null,
    onDeleteWaiting: (() -> Unit)? = null,
) {
    val validation = validateOsmAddPlaceForm(form)
    val matches = remember(nearbyPlaces, form.category, form.name) { findNearbyPlaceMatches(nearbyPlaces, form.category, form.name) }
    val likelyMatches = remember(matches) { matches.filter { it.isLikelySame } }
    val shownNearby =
        remember(matches, likelyMatches) {
            if (likelyMatches.isNotEmpty()) {
                likelyMatches
            } else {
                matches.filter { it.place.distanceMeters <= NEARBY_UNMATCHED_LIMIT_METERS }.take(NEARBY_UNMATCHED_MAX_ROWS)
            }
        }
    val confirmedForLikely =
        form.nearbyConfirmed &&
            likelyMatches.all { it.place.osm.routeText in form.confirmedOsmIds }
    val blockedByNearby = !fetchingNearby && likelyMatches.isNotEmpty() && !confirmedForLikely
    val duplicate = (send as? OsmEditSend.NotSent)?.answer as? OsmEditAnswer.NearbyDuplicate
    val sending = send == OsmEditSend.Sending
    val canReview = !fetchingNearby && validation.valid && !blockedByNearby
    val canSend =
        !sending &&
            !fetchingNearby &&
            osmUser != null &&
            wrongServerNote == null &&
            validation.valid &&
            duplicate == null
    val placeLabel = "${formatCoordinate(point.lat)}, ${formatCoordinate(point.lon)}"

    val isHeldMaybeSent =
        onDeleteWaiting != null &&
            send is OsmEditSend.NotSent &&
            (send.answer == OsmEditAnswer.MaybeSent || send.answer == OsmEditAnswer.NoAnswer)
    val isLiveMaybeSent =
        onDeleteWaiting == null &&
            send is OsmEditSend.NotSent &&
            (send.answer == OsmEditAnswer.NoAnswer || send.answer == OsmEditAnswer.MaybeSent)
    val barAction: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? =
        when {
            send == OsmEditSend.Sent || send == OsmEditSend.Waiting -> {
                null
            }

            isLiveMaybeSent -> {
                null
            }

            reviewing -> {
                {
                    Button(onClick = onSend, enabled = canSend) {
                        Text(
                            when {
                                sending -> "Sending"
                                isHeldMaybeSent -> "Send again"
                                else -> "Send"
                            },
                        )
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
            !isLiveMaybeSent

    WritePage(
        title = "Add a missing place",
        place = placeLabel,
        onClose = if (backToFormOnClose) onBackToForm else onClose,
        action = barAction,
        navigationBack = backToFormOnClose,
    ) {
        when {
            send == OsmEditSend.Sent -> {
                EditDone(
                    title = "Thank you, your place is on OpenStreetMap",
                    text = "The place page shows your place now. The map updates later.",
                    onDone = onClose,
                )
            }

            send == OsmEditSend.Waiting -> {
                EditDone(
                    title = "Your new place waits on this phone",
                    text =
                        "No OpenStreetMap server could be reached. The app checks nearby places and adds it as soon as " +
                            "one can be, also when it is closed. The place page shows your place now.",
                    onDone = onClose,
                )
            }

            isLiveMaybeSent -> {
                EditDone(
                    title = if (send.answer == OsmEditAnswer.MaybeSent) "Maybe already on the map" else "No answer in time",
                    text = editNotSentText(send.answer),
                    onDone = onClose,
                )
            }

            reviewing -> {
                if (isHeldMaybeSent) {
                    if (fetchingNearby) {
                        Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text(
                                "Checking nearby places on OpenStreetMap…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else if (shownNearby.isNotEmpty()) {
                        WriteSection("Already on OpenStreetMap nearby") {
                            NearbyPlacesList(
                                places = shownNearby.map { it.place },
                                onSwitchToEdit = onSwitchToEdit,
                            )
                        }
                    }
                }
                val changes = buildOsmCreateChanges(form)
                ReviewSection(
                    changes = changes,
                    comment = comment,
                    onCommentChange = onCommentChange,
                    surveyed = form.details.surveyed,
                    osmUser = osmUser,
                    wrongServerNote = wrongServerNote,
                    sending = sending,
                    send = send,
                    onSignIn = onSignIn,
                    onOpenOsmAccount = onOpenOsmAccount,
                    onBackToForm = onBackToForm,
                    onAcceptRemote = {},
                )
                if (duplicate != null) {
                    NearbyDuplicateReviewCard(
                        matches = duplicate.matches,
                        sending = sending,
                        onSwitchToEdit = onSwitchToEdit,
                        onCreateAnyway = { onConfirmNearbyAndSend(duplicate.matches) },
                    )
                }
                if (onDeleteWaiting != null && !sending) {
                    OutlinedButton(onClick = onDeleteWaiting) { Text("Delete waiting place") }
                }
            }

            else -> {
                EditAccountBanner(
                    osmUser = osmUser,
                    wrongServerNote = wrongServerNote,
                    onSignIn = onSignIn,
                    onOpenOsmAccount = onOpenOsmAccount,
                )

                if (fetchingNearby) {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text(
                            "Checking nearby places on OpenStreetMap…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else if (nearbyError != null) {
                    Text(
                        "Could not check nearby OpenStreetMap places offline. The app checks OpenStreetMap before creating.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (shownNearby.isNotEmpty()) {
                    WriteSection("Already on OpenStreetMap nearby") {
                        NearbyPlacesList(
                            places = shownNearby.map { it.place },
                            onSwitchToEdit = onSwitchToEdit,
                        )
                        if (likelyMatches.isNotEmpty()) {
                            SwitchOptionRow(
                                title = "This is a different place",
                                summary = "Confirm this is not one of the places listed above",
                                checked = confirmedForLikely,
                                enabled = true,
                                onCheckedChange = { checked ->
                                    val ids =
                                        if (checked) {
                                            nearbyPlaces.mapTo(linkedSetOf()) { it.osm.routeText }
                                        } else {
                                            emptySet()
                                        }
                                    onFormChange(form.copy(nearbyConfirmed = checked, confirmedOsmIds = ids))
                                },
                            )
                        }
                    }
                } else {
                    Text(
                        "No matching place found nearby on OpenStreetMap.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                WriteSection("Place type") {
                    OutlinedSingleLineField(
                        value = categoryQuery,
                        onValueChange = onCategoryQueryChange,
                        enabled = !fetchingNearby,
                        label = { Text("Search place type") },
                        placeholder = { Text("e.g. café, bakery, toilets") },
                        modifier = Modifier.fillMaxWidth().floatingLabelClearance("Search place type"),
                    )
                    val shownCategories =
                        remember(form.category, categories) {
                            val selected = form.category
                            val base = categories.take(CATEGORY_CHIPS_LIMIT)
                            if (selected != null && base.none { it.tag == selected.tag }) {
                                listOf(selected) + base.take(CATEGORY_CHIPS_LIMIT - 1)
                            } else {
                                base
                            }
                        }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                        shownCategories.forEach { category ->
                            val selected = form.category?.tag == category.tag
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    onFormChange(
                                        form.copy(
                                            category = if (selected) null else category,
                                            nearbyConfirmed = false,
                                            confirmedOsmIds = emptySet(),
                                        ),
                                    )
                                },
                                enabled = !fetchingNearby,
                                label = { Text(category.label) },
                            )
                        }
                    }
                    if (form.category == null) {
                        Text(
                            "Choose what kind of place this is.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                WriteSection("Name") {
                    val selectedCategory = form.category
                    val allowsUnnamed = selectedCategory?.allowsUnnamed == true
                    val showNameError = form.name.isNotEmpty() && validation.nameError != null
                    val categoryLabel =
                        selectedCategory?.label?.let { label ->
                            if (label.any(Char::isLowerCase)) label.lowercase() else label
                        }
                    val nameHint =
                        when {
                            validation.nameError != null && form.name.isNotEmpty() -> validation.nameError
                            selectedCategory != null && allowsUnnamed -> "Optional for $categoryLabel"
                            selectedCategory != null -> "Required for $categoryLabel"
                            else -> "Enter the name shown on the sign"
                        }
                    val nameLabel = if (allowsUnnamed) "Name (optional)" else "Name"
                    OutlinedTextField(
                        value = form.name,
                        onValueChange = {
                            onFormChange(
                                form.copy(
                                    name = it,
                                    nearbyConfirmed = false,
                                    confirmedOsmIds = emptySet(),
                                ),
                            )
                        },
                        enabled = !fetchingNearby,
                        label = { Text(nameLabel) },
                        supportingText = { Text(nameHint) },
                        isError = showNameError,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                        modifier = Modifier.fillMaxWidth().floatingLabelClearance(nameLabel),
                    )
                }

                val services = osmSiteServicesFor(form.category)
                if (services.isNotEmpty()) {
                    WriteSection("Services") {
                        Text(
                            "Answer what you saw and leave the rest open. Overnight searches filter by these.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        services.forEach { service ->
                            YesNoRow(
                                label = service.label,
                                answer = form.services[service],
                                enabled = !fetchingNearby,
                                onAnswer = { answer ->
                                    onFormChange(
                                        form.copy(
                                            services = if (answer == null) form.services - service else form.services + (service to answer),
                                        ),
                                    )
                                },
                            )
                        }
                    }
                }

                OsmPlaceDetailSections(
                    form = form.details,
                    onFormChange = { onFormChange(form.copy(details = it)) },
                    baseTags = null,
                    validation = validation.details,
                    fieldsEnabled = !fetchingNearby,
                    verificationEnabled = !fetchingNearby,
                    showClosedOption = false,
                )
            }
        }
    }
}

@Composable
private fun NearbyPlacesList(
    places: List<OsmNearbyPlace>,
    onSwitchToEdit: (OsmEditTarget) -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(Space.md),
            verticalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            places.forEach { place ->
                val canUpdate = place.osm.id > 0L
                NoteWithAction(
                    modifier = Modifier.fillMaxWidth(),
                    note = {
                        Column(
                            Modifier.padding(end = if (canUpdate) Space.sm else 0.dp),
                            verticalArrangement = Arrangement.spacedBy(Space.xs),
                        ) {
                            Text(place.displayTitle, style = MaterialTheme.typography.bodyLarge)
                            val dist = "${unbrokenFact("${place.distanceMeters.roundToInt()} m")} away"
                            val subtitle = factsLine(place.categoryLabel, dist)
                            Text(
                                subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    action =
                        if (canUpdate) {
                            {
                                OutlinedButton(
                                    onClick = { onSwitchToEdit(OsmEditTarget(place.osm, place.name, place.point)) },
                                ) {
                                    Text("Update instead")
                                }
                            }
                        } else {
                            null
                        },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NearbyDuplicateReviewCard(
    matches: List<OsmNearbyPlace>,
    sending: Boolean,
    onSwitchToEdit: (OsmEditTarget) -> Unit,
    onCreateAnyway: () -> Unit,
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(Space.sm),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Text(
            "Nearby matches on OpenStreetMap",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() },
        )
        NearbyPlacesList(places = matches, onSwitchToEdit = onSwitchToEdit)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            Button(onClick = onCreateAnyway, enabled = !sending) {
                Text("Create new place anyway")
            }
        }
    }
}

internal fun encodeOsmSiteServices(services: Map<OsmSiteService, Boolean>): String =
    services.entries.joinToString(",") { (service, yes) -> "${service.name}=$yes" }

/** The answers [encodeOsmSiteServices] wrote, or null when [raw] is not such a text. */
internal fun decodeOsmSiteServices(raw: String): Map<OsmSiteService, Boolean>? {
    if (raw.isEmpty()) return emptyMap()
    return raw.split(',').associate { entry ->
        val parts = entry.split('=')
        if (parts.size != 2) return null
        val service = OsmSiteService.entries.firstOrNull { it.name == parts[0] } ?: return null
        service to (parts[1].toBooleanStrictOrNull() ?: return null)
    }
}

internal val OsmAddPlaceFormSaver: Saver<OsmAddPlaceFormState, Any> =
    listSaver<OsmAddPlaceFormState, Any?>(
        save = { form ->
            listOf(
                form.category?.tag?.key,
                form.category?.tag?.value,
                form.name,
                form.nearbyConfirmed,
                form.confirmedOsmIds.joinToString(","),
                form.details.openingHours,
                form.details.phone,
                form.details.website,
                form.details.wheelchair?.name,
                form.details.vegan?.name,
                form.details.vegetarian?.name,
                form.details.surveyed,
                encodeOsmPayments(form.details.payments),
                encodeOsmSiteServices(form.services),
            )
        },
        restore = { saved ->
            // 13 items: saved before the services were asked, so none answered.
            if (saved.size != 13 && saved.size != 14) return@listSaver null
            val key =
                when (val raw = saved[0]) {
                    null -> null
                    is String -> raw
                    else -> return@listSaver null
                }
            val value =
                when (val raw = saved[1]) {
                    null -> null
                    is String -> raw
                    else -> return@listSaver null
                }
            if ((key == null) != (value == null)) return@listSaver null
            val category =
                if (key != null && value != null) {
                    osmPlaceCategories().firstOrNull { it.tag.key == key && it.tag.value == value }
                        ?: return@listSaver null
                } else {
                    null
                }
            val name = saved[2] as? String ?: return@listSaver null
            val nearbyConfirmed = saved[3] as? Boolean ?: return@listSaver null
            val confirmedRaw = saved[4] as? String ?: return@listSaver null
            val confirmedIds =
                confirmedRaw
                    .split(',')
                    .filter { it.isNotEmpty() }
                    .toSet()
            val detailsSaved =
                listOf(
                    saved[5],
                    saved[6],
                    saved[7],
                    saved[8],
                    saved[9],
                    saved[10],
                    false,
                    saved[11],
                    saved[12],
                )
            val details = OsmPlaceFormSaver.restore(detailsSaved) ?: return@listSaver null
            val services =
                if (saved.size == 13) {
                    emptyMap()
                } else {
                    decodeOsmSiteServices(saved[13] as? String ?: return@listSaver null) ?: return@listSaver null
                }
            OsmAddPlaceFormState(
                category = category,
                name = name,
                nearbyConfirmed = nearbyConfirmed,
                confirmedOsmIds = confirmedIds,
                details = details,
                services = services,
            )
        },
    )

/**
 * Live OpenStreetMap missing-place screen wired to [osmEdits], [osmAccount], and [onClose].
 * When [languages] is null, category matching uses the phone's locale and the pin country's
 * languages as loaded asynchronously by [CountryLanguages]. [overnight] (opened from the Overnight view)
 * lists the campsite, caravan site and car park first and answers Motorhomes allowed Yes on a car park
 * ([overnightCategoriesFirst], [OvernightAddPlaceForm]).
 */
@Composable
fun OsmAddPlaceRoute(
    osmEdits: OsmEditController,
    point: GeoPoint,
    onClose: () -> Unit,
    onSwitchToEdit: (OsmEditTarget) -> Unit,
    onOpenOsmAccount: () -> Unit,
    osmAccount: OsmAccountUi? = null,
    activeServerName: String = "OpenStreetMap",
    activeServerUrl: String = "",
    waitingEditId: String? = null,
    languages: (() -> List<String>)? = null,
    overnight: Boolean = false,
) {
    val allCategories = remember { osmPlaceCategories() }
    val waitingEdit = remember(waitingEditId) { waitingEditId?.let { osmEdits.waitingEdit(it) } }
    val pageId = rememberSaveable(waitingEditId) { waitingEditId ?: Random.nextLong().toULong().toString(36) }
    var form by rememberSaveable(stateSaver = OsmAddPlaceFormSaver) {
        mutableStateOf(
            if (waitingEdit?.createTarget != null) {
                val create = waitingEdit.createTarget
                val cat = allCategories.firstOrNull { it.tag.key == create.primaryKey && it.tag.value == create.primaryValue }
                OsmAddPlaceFormState.fromTags(
                    tags = waitingEdit.patch.setTags,
                    category = cat,
                    surveyed = waitingEdit.surveyed,
                    nearbyConfirmed = create.nearbyConfirmed,
                    confirmedOsmIds = create.confirmedOsmIds,
                )
            } else {
                OsmAddPlaceFormState()
            },
        )
    }
    var motorhomesPreset by rememberSaveable { mutableStateOf(false) }
    val changeForm: (OsmAddPlaceFormState) -> Unit = { next ->
        if (overnight) {
            val changed = OvernightAddPlaceForm(form, motorhomesPreset).changedTo(next)
            form = changed.form
            motorhomesPreset = changed.motorhomesPreset
        } else {
            form = next
        }
    }
    var categoryQuery by rememberSaveable { mutableStateOf("") }
    var nearbyChecked by remember { mutableStateOf(waitingEdit?.status == WaitingOsmEditStatus.DuplicateNearby) }
    var nearbyPlaces by remember {
        mutableStateOf(
            waitingEdit
                ?.conflict
                ?.nearbyPlaces
                ?.mapNotNull { it.toNearbyPlace() }
                .orEmpty(),
        )
    }
    var fetchingNearby by remember { mutableStateOf(!nearbyChecked) }
    var nearbyError by remember { mutableStateOf<OsmNearbyFetchResult?>(null) }
    var reviewing by rememberSaveable {
        mutableStateOf(waitingEdit != null && waitingEdit.status != WaitingOsmEditStatus.Waiting)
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

            waitingEditId != null &&
                (
                    (live as? OsmEditSend.NotSent)?.answer == OsmEditAnswer.MaybeSent ||
                        (live as? OsmEditSend.NotSent)?.answer == OsmEditAnswer.NoAnswer
                ) -> seen = null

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

    val scope = rememberCoroutineScope()
    LaunchedEffect(point, waitingEditId) {
        if (nearbyChecked) {
            fetchingNearby = false
            return@LaunchedEffect
        }
        fetchingNearby = true
        nearbyError = null
        when (val result = osmEdits.fetchNearby(point)) {
            is OsmNearbyFetchResult.Loaded -> {
                nearbyPlaces = result.places
                nearbyChecked = true
            }

            OsmNearbyFetchResult.Unreachable, OsmNearbyFetchResult.Failed -> {
                nearbyError = result
                nearbyChecked = true
            }
        }
        fetchingNearby = false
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
    val returnToForm: () -> Unit = {
        val dupMatches = ((shownSend as? OsmEditSend.NotSent)?.answer as? OsmEditAnswer.NearbyDuplicate)?.matches
        if (!dupMatches.isNullOrEmpty()) {
            val knownIds = nearbyPlaces.mapTo(mutableSetOf()) { it.osm }
            if (dupMatches.any { it.osm !in knownIds }) {
                nearbyPlaces = (nearbyPlaces + dupMatches).distinctBy { it.osm }.sortedBy { it.distanceMeters }
                form = form.copy(nearbyConfirmed = false, confirmedOsmIds = emptySet())
            }
        }
        osmEdits.clearSend(pageId)
        seen = null
        clearedWaitingSend = true
        reviewing = false
    }
    val backToFormOnSystemBack =
        reviewing &&
            shownSend != OsmEditSend.Sent &&
            shownSend != OsmEditSend.Waiting &&
            (
                waitingEditId != null ||
                    (
                        (shownSend as? OsmEditSend.NotSent)?.answer != OsmEditAnswer.NoAnswer &&
                            (shownSend as? OsmEditSend.NotSent)?.answer != OsmEditAnswer.MaybeSent
                    )
            )
    SystemBack(onBack = if (backToFormOnSystemBack) returnToForm else close)

    val presetsVersion by CategoryPresets.version.collectAsStateWithLifecycle()
    val countriesVersion by CountryLanguages.version.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { CategoryPresets.ensureLoaded() }
    LaunchedEffect(Unit) { CountryLanguages.ensureLoaded() }
    val phoneLanguageTag = Locale.current.toLanguageTag()
    val activeLanguages =
        languages?.invoke()
            ?: remember(point, phoneLanguageTag, countriesVersion) {
                CountryLanguages.languagesForIfLoaded(point, phoneLanguageTag)
            }

    val filteredCategories =
        remember(categoryQuery, allCategories, presetsVersion, countriesVersion, activeLanguages, overnight) {
            val matching = filterOsmPlaceCategories(categoryQuery, allCategories, activeLanguages, onlyIfLoaded = true)
            if (overnight && categoryQuery.isBlank()) overnightCategoriesFirst(matching) else matching
        }

    val switchToEdit: (OsmEditTarget) -> Unit = { editTarget ->
        if (waitingEditId != null) osmEdits.withdraw(waitingEditId)
        osmEdits.forget(pageId)
        onSwitchToEdit(editTarget)
    }

    val sendForm: (OsmAddPlaceFormState) -> Unit = { activeForm ->
        val category = activeForm.category
        if (category != null) {
            val tags = buildOsmCreateTags(activeForm)
            val sendComment =
                comment.trim().ifEmpty { buildOsmCreateChangesetComment(category.label, activeForm.name) }
            val confirmedAllSeen =
                nearbyError == null &&
                    (
                        activeForm.nearbyConfirmed ||
                            findNearbyPlaceMatches(nearbyPlaces, category, activeForm.name).none { it.isLikelySame }
                    )
            val confirmedIds =
                if (confirmedAllSeen) {
                    (activeForm.confirmedOsmIds + nearbyPlaces.map { it.osm.routeText }).toSet()
                } else {
                    emptySet()
                }
            val target =
                OsmCreateTarget(
                    point = point,
                    name = activeForm.name.trim().ifEmpty { null },
                    categoryLabel = category.label,
                    primaryKey = category.tag.key,
                    primaryValue = category.tag.value,
                    nearbyConfirmed = confirmedAllSeen,
                    confirmedOsmIds = confirmedIds,
                )
            clearedWaitingSend = true
            osmEdits.sendCreate(pageId, target, tags, sendComment, activeForm.details.surveyed)
            osmEdits.sends.value[pageId]?.let { s ->
                seen =
                    if (s is OsmEditSend.NotSent &&
                        (waitingEditId != null || (s.answer != OsmEditAnswer.NoAnswer && s.answer != OsmEditAnswer.MaybeSent))
                    ) {
                        null
                    } else {
                        s.seen()
                    }
            }
            attempt++
        }
    }

    OsmAddPlacePage(
        point = point,
        form = form,
        onFormChange = changeForm,
        categoryQuery = categoryQuery,
        onCategoryQueryChange = { categoryQuery = it },
        categories = filteredCategories,
        nearbyPlaces = nearbyPlaces,
        fetchingNearby = fetchingNearby,
        nearbyError = nearbyError,
        reviewing = reviewing,
        onReview = {
            val category = form.category
            if (category != null && comment.isBlank()) {
                comment = buildOsmCreateChangesetComment(category.label, form.name)
            }
            reviewing = true
        },
        onBackToForm = returnToForm,
        comment = comment,
        onCommentChange = { comment = it },
        send = shownSend,
        onSend = { sendForm(form) },
        onConfirmNearbyAndSend = { matches ->
            val updatedForm =
                form.copy(
                    nearbyConfirmed = true,
                    confirmedOsmIds = (form.confirmedOsmIds + matches.map { it.osm.routeText }).toSet(),
                )
            form = updatedForm
            osmEdits.clearSend(pageId)
            seen = null
            sendForm(updatedForm)
        },
        onSwitchToEdit = switchToEdit,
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
