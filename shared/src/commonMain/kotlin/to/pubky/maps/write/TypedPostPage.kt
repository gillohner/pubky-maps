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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmType
import to.pubky.maps.search.osmIdFromUrl
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.RadioRow
import to.pubky.maps.ui.Space
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.truncate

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
    val paid: PaidHow = PaidHow.Lightning,
    val about: ConditionAbout = ConditionAbout.Water,
    val state: ConditionIs = ConditionIs.Ok,
    val conditionNote: String = "",
    val rating: Int = 0,
    val reviewText: String = "",
    val entrance: EntranceIs? = null,
    val toilet: Boolean? = null,
    val accessNote: String = "",
    val taxon: String = "",
    val common: String = "",
    val count: String = "",
    /** Null: the place's default ([FoundChoices.default]). */
    val found: FoundChoice? = null,
) {
    /** The post of [kind], or null while the count is not a whole number. */
    fun draft(choices: FoundChoices): TypedDraft? =
        when (kind) {
            TypedKind.Paid -> {
                TypedDraft.Paid(paid)
            }

            TypedKind.Condition -> {
                TypedDraft.Condition(about, state, conditionNote.takeIf { it.isNotBlank() })
            }

            TypedKind.Review -> {
                TypedDraft.Review(rating, reviewText.takeIf { it.isNotBlank() })
            }

            TypedKind.Access -> {
                TypedDraft.Access(entrance, toilet, accessNote.takeIf { it.isNotBlank() })
            }

            TypedKind.Found -> {
                val count = count.trim().takeIf { it.isNotEmpty() }
                val number = count?.toIntOrNull()
                val where = choices.chosen(found)?.let(choices::where)
                if ((count != null && number == null) || where == null) {
                    null
                } else {
                    TypedDraft.Found(taxon, common.takeIf { it.isNotBlank() }, number, where)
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
 * to about 1 km, or the point itself. [default] is the area when there is one, else the rounded point;
 * the exact point is published only when the user picks it. Any other link may name a point exactly,
 * so it is never offered as the place: a `geo:` point, a map app's link, and an OpenStreetMap node
 * (a tree, a spring: its link is its exact point). A page with neither an area nor a point offers
 * nothing ([offered] empty), and a find cannot be posted there.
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
 * [value] with two decimals, as the core rounds a point to about 1 km ("47.38"): halves away from zero,
 * as Rust's `f64::round`, so the page shows the point that is published.
 */
internal fun twoDecimals(value: Double): String {
    val scaled = value * 100
    val truncated = truncate(scaled)
    val hundredths = (if (abs(scaled - truncated) >= 0.5) truncated + sign(scaled) else truncated).toLong()
    val minus = if (hundredths < 0) "-" else ""
    val units = abs(hundredths) / 100
    val rest = (abs(hundredths) % 100).toString().padStart(2, '0')
    return "$minus$units.$rest"
}

/**
 * Add a typed post (experimental) about a place: pick a kind (Paid here, Condition, Review, Access,
 * Found) and fill in its few fields. Public, as a reply to the place. With [grant]
 * [TypedPostsGrant.NotAllowed] the user's sign-in cannot write it: the page says so and offers a new
 * sign-in ([onSignInAgain]), and **Post** stays off.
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
) {
    val draft = form.draft(choices)
    WritePage(title = "Add a typed post", place = placeName, onClose = onClose, action = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                AppIcons.Public,
                contentDescription = "Posts are public",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(Space.sm))
            Button(onClick = onPost, enabled = draft?.canPost() == true && grant != TypedPostsGrant.NotAllowed) { Text("Post") }
        }
    }) {
        if (grant == TypedPostsGrant.NotAllowed) {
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
        when (form.kind) {
            TypedKind.Paid -> PaidFields(form, onFormChange)
            TypedKind.Condition -> ConditionFields(form, onFormChange)
            TypedKind.Review -> ReviewFields(form, onFormChange)
            TypedKind.Access -> AccessFields(form, onFormChange)
            TypedKind.Found -> FoundFields(form, onFormChange, choices)
        }
        NoteText("Experimental: a typed post is public on your homeserver, as a reply to this place. Its format may change.")
    }
}

@Composable
private fun PaidFields(
    form: TypedForm,
    onFormChange: (TypedForm) -> Unit,
) {
    WriteSection("Paid with Bitcoin") {
        RadioRows(PaidHow.entries, form.paid, { it.title }) { onFormChange(form.copy(paid = it)) }
        NoteText("Says you paid with Bitcoin here today.")
    }
}

@Composable
private fun ConditionFields(
    form: TypedForm,
    onFormChange: (TypedForm) -> Unit,
) {
    WriteSection("About") {
        ChipRow(ConditionAbout.entries, form.about, { it.title }) { onFormChange(form.copy(about = it)) }
    }
    WriteSection("State") {
        ChipRow(ConditionIs.entries, form.state, { it.title }) { onFormChange(form.copy(state = it)) }
    }
    LimitedField(form.conditionNote, { onFormChange(form.copy(conditionNote = it)) }, "Note (optional)", TypedLimits.NOTE)
    val days = conditionLifetimeDays(form.about)
    NoteText("Shown as current for $days days, then as past.")
}

@Composable
private fun ReviewFields(
    form: TypedForm,
    onFormChange: (TypedForm) -> Unit,
) {
    WriteSection("Rating") {
        Row(Modifier.selectableGroup()) {
            for (stars in 1..5) {
                val filled = stars <= form.rating
                IconButton(
                    onClick = { onFormChange(form.copy(rating = stars)) },
                    modifier =
                        Modifier.semantics {
                            contentDescription = if (stars == 1) "1 star" else "$stars stars"
                            stateDescription = if (stars == form.rating) "Selected" else "Not selected"
                        },
                ) {
                    Icon(
                        if (filled) AppIcons.Star else AppIcons.StarBorder,
                        contentDescription = null,
                        tint = if (filled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
    LimitedField(form.reviewText, {
        onFormChange(form.copy(reviewText = it))
    }, "What is it like? (optional)", TypedLimits.REVIEW_TEXT, lines = 4)
}

@Composable
private fun AccessFields(
    form: TypedForm,
    onFormChange: (TypedForm) -> Unit,
) {
    WriteSection("Entrance") {
        ChipRow(EntranceIs.entries, form.entrance, { it.shortTitle }) {
            onFormChange(
                form.copy(
                    entrance =
                        it.takeUnless {
                            it ==
                                form.entrance
                        },
                ),
            )
        }
    }
    WriteSection("Accessible toilet") {
        ChipRow(listOf(true, false), form.toilet, { if (it) "Yes" else "No" }) {
            onFormChange(
                form.copy(
                    toilet =
                        it.takeUnless {
                            it ==
                                form.toilet
                        },
                ),
            )
        }
    }
    LimitedField(form.accessNote, { onFormChange(form.copy(accessNote = it)) }, "Note (optional)", TypedLimits.NOTE)
    NoteText("Give at least one of them. A second tap on a choice clears it.")
}

@Composable
private fun FoundFields(
    form: TypedForm,
    onFormChange: (TypedForm) -> Unit,
    choices: FoundChoices,
) {
    LimitedField(form.taxon, {
        onFormChange(form.copy(taxon = it))
    }, "Scientific name", TypedLimits.NAME, capitalization = KeyboardCapitalization.Sentences)
    LimitedField(form.common, { onFormChange(form.copy(common = it)) }, "Common name (optional)", TypedLimits.NAME)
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
        modifier = Modifier.fillMaxWidth(),
    )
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

private val EntranceIs.shortTitle: String
    get() =
        when (this) {
            EntranceIs.StepFree -> "Step-free"
            EntranceIs.Steps -> "Steps"
            EntranceIs.Ramp -> "Ramp"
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
        modifier = Modifier.fillMaxWidth(),
    )
}

/** The typed post page on the live [writes]. */
@Composable
fun TypedPostRoute(
    writes: WriteController,
    target: WriteTarget,
    grant: TypedPostsGrant,
    onSignInAgain: () -> Unit,
    onClose: () -> Unit,
) {
    var form by rememberSaveable(stateSaver = TypedForm.saver) { androidx.compose.runtime.mutableStateOf(TypedForm()) }
    val publicExplained by writes.publicWritesExplained.collectAsStateWithLifecycle()
    val choices = FoundChoices.of(target.uri, target.point)
    TypedPostPage(
        placeName = target.name,
        form = form,
        onFormChange = { form = it },
        choices = choices,
        grant = grant,
        onPost = {
            val draft = form.draft(choices)
            if (draft != null && draft.canPost() && grant != TypedPostsGrant.NotAllowed) {
                writes.typedPost(target, draft)
                onClose()
            }
        },
        onSignInAgain = onSignInAgain,
        onClose = onClose,
        publicExplained = publicExplained,
    )
}
