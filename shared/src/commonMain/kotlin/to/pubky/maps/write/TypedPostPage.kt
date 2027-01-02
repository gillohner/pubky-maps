package to.pubky.maps.write

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmType
import to.pubky.maps.search.osmIdFromUrl
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.OutlinedSingleLineField
import to.pubky.maps.ui.RadioRow
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.floatingLabelClearance
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlin.time.Clock

/** Where a `found` post may say the species was, as the page offers it ([FoundWhere]). */
@Serializable
enum class FoundChoice { Place, Coarse, Exact }

/**
 * What the typed post page holds, for every kind at once, so switching kinds keeps what was typed.
 * [draft] makes the post of the chosen [kind].
 */
@Serializable
data class TypedForm(
    val kind: TypedKind = TypedKind.Paid,
    val paidAccepted: Boolean = true,
    val paidMethods: List<PaidHow> = listOf(PaidHow.Lightning),
    val paidNote: String = "",
    val about: String = "",
    val state: ConditionIs = ConditionIs.Ok,
    val conditionNote: String = "",
    val hazardType: HazardKind = HazardKind.Accident,
    val hazardHeading: String = "",
    val hazardNote: String = "",
    /** 0 = none, 1..10 = half stars (`0.5`..`5.0` stars). */
    val rating: Int = 0,
    val ratingText: String = "",
    val factTags: Map<String, String> = emptyMap(),
    val factLinkKind: FactLinkKind = FactLinkKind.Website,
    val factLinkValue: String = "",
    val factsNote: String = "",
    val scientificName: String = "",
    val vernacularName: String = "",
    val speciesEmbed: String = "",
    val count: String = "",
    val eventDate: String = "",
    val foundNote: String = "",
    /** Null: the place's default ([FoundChoices.default]). */
    val found: FoundChoice? = null,
) {
    /** The post of [kind], or null while a numeric field, place choice or disallowed hazard type is invalid. */
    fun draft(
        choices: FoundChoices,
        allowSpeedCameraHazards: Boolean = false,
        allowPoliceHazards: Boolean = false,
    ): TypedDraft? =
        when (kind) {
            TypedKind.Paid -> {
                TypedDraft.Paid(
                    accepted = paidAccepted,
                    methods = paidMethods,
                    note = paidNote.takeIf { it.isNotBlank() },
                )
            }

            TypedKind.Condition -> {
                TypedDraft.Condition(
                    about = about,
                    state = state,
                    note = conditionNote.takeIf { it.isNotBlank() },
                )
            }

            TypedKind.Hazard -> {
                if (!hazardType.isAllowed(allowSpeedCameraHazards, allowPoliceHazards)) return null
                val trimmedHeading = hazardHeading.trim()
                val parsedHeading =
                    if (trimmedHeading.isEmpty()) {
                        null
                    } else {
                        val value = trimmedHeading.toIntOrNull()
                        if (value == null || value !in TypedLimits.HAZARD_HEADING_MIN..TypedLimits.HAZARD_HEADING_MAX) {
                            return null
                        }
                        value
                    }
                TypedDraft.Hazard(
                    type = hazardType,
                    heading = parsedHeading,
                    note = hazardNote.takeIf { it.isNotBlank() },
                )
            }

            TypedKind.Rating -> {
                TypedDraft.Rating(
                    rating = rating,
                    text = ratingText.takeIf { it.isNotBlank() },
                )
            }

            TypedKind.Facts -> {
                val linkTrimmed = frozenTrim(factLinkValue)
                val tags =
                    if (linkTrimmed.isNotEmpty()) {
                        val normalized = normalizeFactLink(factLinkKind, linkTrimmed) ?: return null
                        factTags + (factLinkKind.osmKey to normalized)
                    } else {
                        factTags
                    }
                TypedDraft.Facts(
                    tags = tags,
                    note = factsNote.takeIf { it.isNotBlank() },
                )
            }

            TypedKind.Found -> {
                val trimmedCount = count.trim().takeIf { it.isNotEmpty() }
                val number = trimmedCount?.toIntOrNull()
                val where = choices.chosen(found)?.let(choices::where)
                if ((trimmedCount != null && number == null) || where == null) {
                    null
                } else {
                    TypedDraft.Found(
                        scientificName = scientificName,
                        vernacularName = vernacularName.takeIf { it.isNotBlank() },
                        count = number,
                        eventDate = eventDate.takeIf { it.isNotBlank() },
                        embed = speciesEmbed.takeIf { it.isNotBlank() },
                        note = foundNote.takeIf { it.isNotBlank() },
                        where = where,
                    )
                }
            }
        }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Keeps the page's form over a rotation or a process restore. */
        val saver: Saver<TypedForm, String> =
            Saver(
                save = { json.encodeToString(serializer(), it) },
                restore = { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() },
            )
    }
}

/**
 * Where a `found` post about a place may say the species was: the place's link when it is an
 * OpenStreetMap area (a way or relation: a park, a forest, public already), the place's point rounded
 * to 2 decimals (~1 km), or the point itself. [default] is the area when there is one, else the
 * rounded point; the exact point is published only when the user picks it. Any other link may name
 * a point exactly, so it is never offered as the place: a `geo:` point, a map app's link, and an
 * OpenStreetMap node (a tree, a spring: its link is its exact point).
 */
data class FoundChoices(
    val osmArea: Boolean,
    val point: GeoPoint?,
) {
    val offered: List<FoundChoice> =
        listOfNotNull(
            FoundChoice.Place.takeIf { osmArea },
            FoundChoice.Coarse.takeIf { point != null },
            FoundChoice.Exact.takeIf { point != null },
        )

    val default: FoundChoice? get() = offered.firstOrNull()

    /** [choice] when it is offered, else the default. */
    fun chosen(choice: FoundChoice?): FoundChoice? = choice?.takeIf { it in offered } ?: default

    fun where(choice: FoundChoice): FoundWhere {
        val point = point
        return when {
            choice == FoundChoice.Coarse && point != null -> FoundWhere.Coarse(point)
            choice == FoundChoice.Exact && point != null -> FoundWhere.Exact(point)
            else -> FoundWhere.Place
        }
    }

    companion object {
        /** For the place [uri] at [point] (a `geo:` link's own point when the page did not say). */
        fun of(
            uri: String,
            point: GeoPoint?,
        ): FoundChoices =
            FoundChoices(
                osmArea = osmIdFromUrl(uri)?.let { it.type != OsmType.Node } == true,
                point = point ?: geoLinkPoint(uri),
            )
    }
}

/**
 * [value] with two decimals, matching `pubky_social_specs::places::geo_uri` (`floor(x * 100 + 0.5)`),
 * so the page shows the rounded point that is published.
 */
internal fun twoDecimals(value: Double): String {
    val hundredths = floor(value * 100.0 + 0.5).roundToLong()
    val minus = if (hundredths < 0) "-" else ""
    val units = abs(hundredths) / 100
    val rest = (abs(hundredths) % 100).toString().padStart(2, '0')
    return "$minus$units.$rest"
}

/**
 * Add a typed post (experimental) about a place: pick a kind (Paid here, Condition, Hazard, Rating,
 * Facts, Found) and fill in its fields. Public, as a reply to the place. With [grant]
 * [TypedPostsGrant.NotAllowed], the `maps` kinds (`/pub/maps/v1/posts/`) ask for a new
 * sign-in ([onSignInAgain]); social `Rating` posts (`/pub/social/v1/posts/`) stay available.
 */
@Composable
fun TypedPostPage(
    placeName: String?,
    form: TypedForm,
    onFormChange: (TypedForm) -> Unit,
    choices: FoundChoices,
    grant: TypedPostsGrant,
    onPost: () -> Unit,
    onSignInAgain: () -> Unit,
    onClose: () -> Unit,
    publicExplained: Boolean = false,
    factQuestions: List<FactQuestion> = factQuestionsFor(category = null),
    snackbarHostState: SnackbarHostState? = null,
    posting: Boolean = false,
    focusLink: Boolean = false,
    allowSpeedCameraHazards: Boolean = false,
    allowPoliceHazards: Boolean = false,
) {
    val allowedHazardType = form.hazardType.takeIf { it.isAllowed(allowSpeedCameraHazards, allowPoliceHazards) }
    val effectiveForm =
        if (form.kind == TypedKind.Hazard &&
            allowedHazardType == null
        ) {
            form.copy(hazardType = HazardKind.Accident)
        } else {
            form
        }
    val draft = effectiveForm.draft(choices, allowSpeedCameraHazards, allowPoliceHazards)
    val needsMapsGrant = form.kind != TypedKind.Rating && grant == TypedPostsGrant.NotAllowed
    WritePage(title = "Add a typed post", place = placeName, onClose = onClose, snackbarHostState = snackbarHostState, action = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PublicPostIcon()
            Spacer(Modifier.width(Space.sm))
            Button(onClick = onPost, enabled = !posting && draft?.canPost() == true && !needsMapsGrant) { Text("Post") }
        }
    }) {
        if (needsMapsGrant) {
            Column {
                NoteText("Your sign-in does not allow typed posts yet. Sign in again with Pubky Ring to allow them.")
                TextButton(onClick = onSignInAgain) { Text("Sign in again") }
            }
        }
        if (!publicExplained) KeptNote(Kept.Public)
        WriteSection("What") {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (kind in TypedKind.entries) {
                    FilterChip(
                        selected = form.kind == kind,
                        onClick = { onFormChange(form.copy(kind = kind)) },
                        label = { Text(kind.title) },
                    )
                }
            }
        }
        when (effectiveForm.kind) {
            TypedKind.Paid -> PaidFields(effectiveForm, onFormChange)
            TypedKind.Condition -> ConditionFields(effectiveForm, onFormChange)
            TypedKind.Hazard -> HazardFields(effectiveForm, onFormChange, allowSpeedCameraHazards, allowPoliceHazards)
            TypedKind.Rating -> RatingFields(effectiveForm, onFormChange)
            TypedKind.Facts -> FactsFields(effectiveForm, onFormChange, factQuestions, focusLink = focusLink)
            TypedKind.Found -> FoundFields(effectiveForm, onFormChange, choices)
        }
        NoteText("Experimental: a typed post is public on your homeserver, as a reply to this place. Its format may change.")
    }
}

@Composable
private fun PaidFields(
    form: TypedForm,
    onFormChange: (TypedForm) -> Unit,
) {
    WriteSection("Bitcoin payment") {
        ChipRow(listOf(true, false), form.paidAccepted, { if (it) "Worked" else "Refused" }) {
            onFormChange(form.copy(paidAccepted = it))
        }
    }
    WriteSection("How") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (method in PaidHow.entries) {
                val selected = method in form.paidMethods
                FilterChip(
                    selected = selected,
                    onClick = {
                        val next =
                            if (selected) {
                                if (form.paidMethods.size > 1) form.paidMethods - method else form.paidMethods
                            } else {
                                form.paidMethods + method
                            }
                        onFormChange(form.copy(paidMethods = next))
                    },
                    label = { Text(method.title) },
                )
            }
        }
    }
    LimitedField(form.paidNote, { onFormChange(form.copy(paidNote = it)) }, "Note (optional)", TypedLimits.NOTE)
    NoteText("Pick at least one method. Never include amounts or invoices.")
}

@Composable
private fun ConditionFields(
    form: TypedForm,
    onFormChange: (TypedForm) -> Unit,
) {
    val presetTags = ConditionPresets.map { it.tag }
    val options =
        if (form.about.isBlank() || form.about in presetTags) {
            ConditionPresets
        } else {
            listOf(ConditionPreset(form.about, conditionAboutTitle(form.about))) + ConditionPresets
        }
    WriteSection("About") {
        ChipRow(
            options.map { it.tag },
            form.about.takeIf { it.isNotBlank() },
            { tag -> options.firstOrNull { it.tag == tag }?.title ?: conditionAboutTitle(tag) },
        ) {
            onFormChange(form.copy(about = it))
        }
    }
    WriteSection("State") {
        ChipRow(ConditionIs.entries, form.state, { it.title }) { onFormChange(form.copy(state = it)) }
    }
    LimitedField(form.conditionNote, { onFormChange(form.copy(conditionNote = it)) }, "Note (optional)", TypedLimits.NOTE)
    NoteText(
        if (form.about.isNotBlank()) {
            val days = conditionLifetimeDays(form.about)
            "Shown as current for $days days, then as past."
        } else {
            "Pick what to report; shown as current for 3 to 30 days, then as past."
        },
    )
}

@Composable
private fun HazardFields(
    form: TypedForm,
    onFormChange: (TypedForm) -> Unit,
    allowSpeedCameraHazards: Boolean,
    allowPoliceHazards: Boolean,
) {
    val options = HazardKind.visibleFor(allowSpeedCameraHazards, allowPoliceHazards)
    val selected = form.hazardType.takeIf { it in options } ?: HazardKind.Accident
    WriteSection("Hazard") {
        ChipRow(options, selected, { it.title }) { onFormChange(form.copy(hazardType = it)) }
    }
    val trimmedHeading = form.hazardHeading.trim()
    val parsedHeading = trimmedHeading.toIntOrNull()
    val headingError =
        trimmedHeading.isNotEmpty() &&
            (parsedHeading == null || parsedHeading !in TypedLimits.HAZARD_HEADING_MIN..TypedLimits.HAZARD_HEADING_MAX)
    OutlinedSingleLineField(
        value = form.hazardHeading,
        onValueChange = { next -> onFormChange(form.copy(hazardHeading = next.filter(Char::isDigit).take(3))) },
        label = { Text("Heading (0–359°, optional)") },
        supportingText = { Text(if (headingError) "Enter 0 to 359 degrees." else "Leave blank for both directions.") },
        isError = headingError,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth().floatingLabelClearance("Heading (0–359°, optional)"),
    )
    LimitedField(
        form.hazardNote,
        { onFormChange(form.copy(hazardNote = it)) },
        if (selected == HazardKind.Other) "Note (required for Other)" else "Note (optional)",
        TypedLimits.NOTE,
    )
    NoteText("Active on the map for ${hazardLifetimeText(selected)}, then expires.")
}

@Composable
private fun RatingFields(
    form: TypedForm,
    onFormChange: (TypedForm) -> Unit,
) {
    WriteSection("Rating") {
        HalfStarPickerRow(
            rating = form.rating,
            enabled = true,
            onRatingChange = { onFormChange(form.copy(rating = it)) },
        )
        NoteText(
            if (form.rating in TypedLimits.RATING_MIN_HALF_STARS..TypedLimits.RATING_MAX_HALF_STARS) {
                "${ratingStarsText(form.rating)} · tap a star again for a half star"
            } else {
                "Tap a star; tap again for a half star"
            },
        )
    }
    LimitedField(
        form.ratingText,
        { onFormChange(form.copy(ratingText = it)) },
        "What is it like? (optional)",
        TypedLimits.RATING_TEXT,
        lines = 4,
    )
}

@Composable
private fun FactsFields(
    form: TypedForm,
    onFormChange: (TypedForm) -> Unit,
    questions: List<FactQuestion>,
    focusLink: Boolean = false,
) {
    val linkFocusRequester = remember { FocusRequester() }
    LaunchedEffect(focusLink) {
        if (focusLink) linkFocusRequester.requestFocus()
    }
    if (focusLink) {
        FactLinkSection(form, onFormChange, linkFocusRequester)
    }
    for (question in questions) {
        val currentValue = form.factTags[question.key]
        WriteSection(question.title) {
            ChipRow(
                values = question.options.map { it.value },
                selected = currentValue,
                label = { value -> question.options.first { it.value == value }.label },
            ) { picked ->
                val next =
                    if (picked == currentValue) {
                        form.factTags - question.key
                    } else {
                        form.factTags + (question.key to picked)
                    }
                onFormChange(form.copy(factTags = next))
            }
        }
    }
    if (!focusLink) {
        FactLinkSection(form, onFormChange, linkFocusRequester)
    }
    LimitedField(form.factsNote, { onFormChange(form.copy(factsNote = it)) }, "Note (optional)", TypedLimits.NOTE)
    NoteText("Answer a question or enter a link. A second tap on a choice clears it.")
}

@Composable
private fun FactLinkSection(
    form: TypedForm,
    onFormChange: (TypedForm) -> Unit,
    focusRequester: FocusRequester,
) {
    val normalized = normalizeFactLink(form.factLinkKind, form.factLinkValue)
    val error = factLinkError(form.factLinkKind, form.factLinkValue)
    val preview = normalized?.takeIf { error == null && it != frozenTrim(form.factLinkValue) }
    WriteSection("Link") {
        ChipRow(
            values = FactLinkKind.entries,
            selected = form.factLinkKind,
            label = { it.title },
        ) { picked ->
            onFormChange(form.copy(factLinkKind = picked))
        }
        OutlinedTextField(
            value = form.factLinkValue,
            onValueChange = { onFormChange(form.copy(factLinkValue = it)) },
            label = { Text(form.factLinkKind.fieldLabel) },
            supportingText =
                when {
                    error != null -> ({ Text(error) })
                    preview != null -> ({ Text(preview) })
                    else -> null
                },
            trailingIcon =
                if (form.factLinkValue.isNotEmpty()) {
                    {
                        IconButton(onClick = { onFormChange(form.copy(factLinkValue = "")) }) {
                            Icon(AppIcons.Cancel, contentDescription = "Clear link")
                        }
                    }
                } else {
                    null
                },
            isError = error != null,
            singleLine = true,
            keyboardOptions =
                KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    capitalization = KeyboardCapitalization.None,
                ),
            modifier = Modifier.fillMaxWidth().floatingLabelClearance(form.factLinkKind.fieldLabel).focusRequester(focusRequester),
        )
    }
}

@Composable
private fun FoundFields(
    form: TypedForm,
    onFormChange: (TypedForm) -> Unit,
    choices: FoundChoices,
) {
    WriteSection("Species") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (species in BuiltInSpecies) {
                val selected = form.speciesEmbed == species.wikidataUrl
                FilterChip(
                    selected = selected,
                    onClick = {
                        if (selected) {
                            onFormChange(form.copy(speciesEmbed = ""))
                        } else {
                            onFormChange(
                                form.copy(
                                    scientificName = species.scientificName,
                                    vernacularName = species.commonName,
                                    speciesEmbed = species.wikidataUrl,
                                ),
                            )
                        }
                    },
                    label = { Text(species.commonName) },
                )
            }
        }
    }
    LimitedField(
        form.scientificName,
        { next ->
            val keepEmbed =
                if (BuiltInSpecies.any { it.wikidataUrl == form.speciesEmbed && it.scientificName != next }) {
                    ""
                } else {
                    form.speciesEmbed
                }
            onFormChange(form.copy(scientificName = next, speciesEmbed = keepEmbed))
        },
        "Scientific name",
        TypedLimits.NAME,
        capitalization = KeyboardCapitalization.Sentences,
    )
    LimitedField(form.vernacularName, { onFormChange(form.copy(vernacularName = it)) }, "Common name (optional)", TypedLimits.NAME)
    val cleanEmbed = frozenTrim(form.speciesEmbed)
    val validEmbed = cleanEmbed.isEmpty() || normalizeWikidataUrl(cleanEmbed) != null || isValidHttpUrl(cleanEmbed)
    OutlinedSingleLineField(
        value = form.speciesEmbed,
        onValueChange = { onFormChange(form.copy(speciesEmbed = it)) },
        label = { Text("Wikidata page (optional)") },
        placeholder = { Text("https://www.wikidata.org/wiki/Q188749") },
        supportingText = { Text("Links this find to its Wikidata species page; leave blank offline.") },
        isError = !validEmbed,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth().floatingLabelClearance("Wikidata page (optional)"),
    )
    val count = form.count.trim()
    val number = count.toIntOrNull()
    OutlinedTextField(
        value = form.count,
        onValueChange = { onFormChange(form.copy(count = it.filter(Char::isDigit).take(5))) },
        label = { Text("How many (optional)") },
        isError = count.isNotEmpty() && (number == null || number !in 1..TypedLimits.COUNT_MAX),
        supportingText = { Text("1 to ${TypedLimits.COUNT_MAX}") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth().floatingLabelClearance("How many (optional)"),
    )
    val trimmedDate = form.eventDate.trim()
    OutlinedSingleLineField(
        value = form.eventDate,
        onValueChange = { onFormChange(form.copy(eventDate = it.take(10))) },
        label = { Text("Date (optional)") },
        placeholder = { Text("YYYY-MM-DD") },
        isError = trimmedDate.isNotEmpty() && !isValidEventDate(trimmedDate),
        modifier = Modifier.fillMaxWidth().floatingLabelClearance("Date (optional)"),
    )
    LimitedField(form.foundNote, { onFormChange(form.copy(foundNote = it)) }, "Note (optional)", TypedLimits.NOTE)
    WriteSection("Where") {
        val chosen = choices.chosen(form.found)
        if (chosen == null) {
            NoteText("This place has no point and no OpenStreetMap link to place a find at.")
        } else {
            RadioRows(choices.offered, chosen, { choice -> foundChoiceText(choice, choices.point) }) { onFormChange(form.copy(found = it)) }
            NoteText(
                if (chosen == FoundChoice.Exact) {
                    "Anyone can see the exact spot. Pick it only for a find that is fine to share."
                } else {
                    "Typed posts are public: by default a find is placed only roughly, so its spot stays yours."
                },
            )
        }
    }
}

/**
 * Interactive 5-star row supporting half stars (`1..10` half-stars):
 * tapping star `s` selects `s * 2` (full `s` stars); tapping it again drops to `s * 2 - 1` (half
 * star); tapping a third time clears to `0`.
 *
 * Keeps [Space.xs] between stars whenever all five fit (`>= 256 dp`), compresses inter-star spacing
 * down to `0 dp` on narrow split screens (`240..255 dp`) so the fifth star is not clipped, and
 * wraps onto another row only if the container is narrower than all five touch targets combined.
 */
@Composable
internal fun HalfStarPickerRow(
    rating: Int,
    enabled: Boolean,
    onRatingChange: (Int) -> Unit,
) {
    Layout(
        content = {
            for (star in 1..5) {
                val fullValue = star * 2
                val halfValue = fullValue - 1
                val icon =
                    when {
                        rating >= fullValue -> AppIcons.Star
                        rating == halfValue -> AppIcons.StarHalf
                        else -> AppIcons.StarBorder
                    }
                val tinted = rating >= halfValue
                val nextValue =
                    when (rating) {
                        fullValue -> halfValue
                        halfValue -> 0
                        else -> fullValue
                    }
                IconButton(
                    onClick = { if (enabled) onRatingChange(nextValue) },
                    enabled = enabled,
                    modifier =
                        Modifier.size(TouchTarget).semantics {
                            stateDescription =
                                when (rating) {
                                    fullValue -> "Selected ${ratingStarsText(fullValue)}"
                                    halfValue -> "Selected ${ratingStarsText(halfValue)}"
                                    else -> "Not selected"
                                }
                        },
                ) {
                    Icon(
                        icon,
                        contentDescription = if (star == 1) "1 star" else "$star stars",
                        tint = if (tinted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placeables = measurables.map { it.measure(loose) }
        val desiredGap = Space.xs.roundToPx()
        val totalChildWidth = placeables.sumOf { it.width }
        val singleRow = !constraints.hasBoundedWidth || constraints.maxWidth >= totalChildWidth
        if (singleRow) {
            val gap =
                if (!constraints.hasBoundedWidth || placeables.size <= 1) {
                    desiredGap
                } else {
                    minOf(desiredGap, ((constraints.maxWidth - totalChildWidth) / (placeables.size - 1)).coerceAtLeast(0))
                }
            val rowWidth = constraints.constrainWidth(totalChildWidth + gap * (placeables.size - 1).coerceAtLeast(0))
            val rowHeight = constraints.constrainHeight(placeables.maxOfOrNull { it.height } ?: 0)
            layout(rowWidth, rowHeight) {
                var x = 0
                for (placeable in placeables) {
                    placeable.placeRelative(x, (rowHeight - placeable.height) / 2)
                    x += placeable.width + gap
                }
            }
        } else {
            val maxRowWidth = constraints.maxWidth
            val rows = mutableListOf<List<Placeable>>()
            var currentRow = mutableListOf<Placeable>()
            var currentWidth = 0
            for (placeable in placeables) {
                val needed = if (currentRow.isEmpty()) placeable.width else currentWidth + desiredGap + placeable.width
                if (currentRow.isNotEmpty() && needed > maxRowWidth) {
                    rows += currentRow
                    currentRow = mutableListOf(placeable)
                    currentWidth = placeable.width
                } else {
                    currentRow += placeable
                    currentWidth = needed
                }
            }
            if (currentRow.isNotEmpty()) rows += currentRow
            val rowHeights = rows.map { row -> row.maxOf { it.height } }
            val totalHeight = rowHeights.sum() + desiredGap * (rows.size - 1).coerceAtLeast(0)
            val width =
                constraints.constrainWidth(
                    rows.maxOfOrNull { row ->
                        row.sumOf { it.width } + desiredGap * (row.size - 1).coerceAtLeast(0)
                    } ?: 0,
                )
            val height = constraints.constrainHeight(totalHeight)
            layout(width, height) {
                var y = 0
                for ((rowIndex, row) in rows.withIndex()) {
                    val rowH = rowHeights[rowIndex]
                    var x = 0
                    for (placeable in row) {
                        placeable.placeRelative(x, y + (rowH - placeable.height) / 2)
                        x += placeable.width + desiredGap
                    }
                    y += rowH + desiredGap
                }
            }
        }
    }
}

/** A `found` post's place as the page offers it, with the point it publishes. */
internal fun foundChoiceText(
    choice: FoundChoice,
    point: GeoPoint?,
): String =
    when (choice) {
        FoundChoice.Place -> "This place"
        FoundChoice.Coarse -> "About 1 km around it" + (point?.let { " (${twoDecimals(it.lat)}, ${twoDecimals(it.lon)})" } ?: "")
        FoundChoice.Exact -> "The exact point"
    }

@Composable
private fun <T> ChipRow(
    values: List<T>,
    selected: T?,
    label: (T) -> String,
    onSelect: (T) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (value in values) {
            FilterChip(selected = value == selected, onClick = { onSelect(value) }, label = { Text(label(value)) })
        }
    }
}

@Composable
private fun <T> RadioRows(
    values: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
) {
    Column(Modifier.selectableGroup()) {
        for (value in values) {
            RadioRow(selected = value == selected, title = label(value), onSelect = { onSelect(value) })
        }
    }
}

@Composable
private fun LimitedField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    max: Int,
    lines: Int = 1,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.Sentences,
) {
    val length = codePointCount(frozenTrim(value))
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        supportingText = { Text(countText(length, max)) },
        isError = length > max,
        singleLine = lines == 1,
        minLines = lines,
        keyboardOptions = KeyboardOptions(capitalization = capitalization),
        modifier = Modifier.fillMaxWidth().floatingLabelClearance(label),
    )
}

/** The typed post page on the live [writes], prefilling `condition.about` and `facts` questions from the place. */
@Composable
fun TypedPostRoute(
    writes: WriteController,
    target: WriteTarget,
    grant: TypedPostsGrant,
    onSignInAgain: () -> Unit,
    onClose: () -> Unit,
    placeCategory: String? = null,
    placeFacts: Map<String, String> = emptyMap(),
    initialKind: TypedKind = TypedKind.Paid,
    focusLink: Boolean = false,
    allowSpeedCameraHazards: Boolean = false,
    allowPoliceHazards: Boolean = false,
) {
    val today =
        Clock.System
            .now()
            .toLocalDateTime(TimeZone.currentSystemDefault())
            .date
            .toString()
    var form by rememberSaveable(target.uri, initialKind, stateSaver = TypedForm.saver) {
        mutableStateOf(
            TypedForm(
                kind = initialKind,
                about = prefillConditionAbout(placeCategory, placeFacts).orEmpty(),
                eventDate = today,
            ),
        )
    }
    LaunchedEffect(allowSpeedCameraHazards, allowPoliceHazards, form.hazardType) {
        if (!form.hazardType.isAllowed(allowSpeedCameraHazards, allowPoliceHazards)) {
            form = form.copy(hazardType = HazardKind.Accident)
        }
    }
    var posting by remember { mutableStateOf(false) }
    val currentOnClose by rememberUpdatedState(onClose)
    val snackbars = remember { SnackbarHostState() }
    WriteMessages(writes, snackbars)
    val publicExplained by writes.publicWritesExplained.collectAsStateWithLifecycle()
    val choices = FoundChoices.of(target.uri, target.point)
    val questions = factQuestionsFor(placeCategory, placeFacts)
    TypedPostPage(
        placeName = target.name,
        form = form,
        onFormChange = { form = it },
        choices = choices,
        grant = grant,
        onPost = {
            if (posting) return@TypedPostPage
            val draft = form.draft(choices, allowSpeedCameraHazards, allowPoliceHazards)
            val needsMapsGrant = form.kind != TypedKind.Rating && grant == TypedPostsGrant.NotAllowed
            if (draft != null && draft.canPost() && !needsMapsGrant) {
                posting = true
                writes.typedPost(target, draft) { built ->
                    posting = false
                    if (built) currentOnClose()
                }
            }
        },
        onSignInAgain = onSignInAgain,
        onClose = onClose,
        publicExplained = publicExplained,
        factQuestions = questions,
        snackbarHostState = snackbars,
        posting = posting,
        focusLink = focusLink,
        allowSpeedCameraHazards = allowSpeedCameraHazards,
        allowPoliceHazards = allowPoliceHazards,
    )
}
