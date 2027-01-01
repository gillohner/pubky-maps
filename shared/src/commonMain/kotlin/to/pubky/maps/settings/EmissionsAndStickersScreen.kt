package to.pubky.maps.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import to.pubky.maps.config.CritAirSticker
import to.pubky.maps.config.EmissionClass
import to.pubky.maps.config.GermanPlate
import to.pubky.maps.config.GermanSticker
import to.pubky.maps.config.MAX_REGISTRATION_YEAR
import to.pubky.maps.config.MIN_REGISTRATION_YEAR
import to.pubky.maps.config.ParseYearResult
import to.pubky.maps.config.RegisteredCityZone
import to.pubky.maps.config.SpanishDgtLabel
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.config.parseFirstRegistrationYear
import to.pubky.maps.config.registrationCountryName
import to.pubky.maps.config.sortedRegistrationCountries
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.ListRow
import to.pubky.maps.ui.NoteWithAction
import to.pubky.maps.ui.OutlinedSingleLineField
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.RadioRow
import to.pubky.maps.ui.RowEnd
import to.pubky.maps.ui.ScrollableDialogBody
import to.pubky.maps.ui.SectionHeader
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.factsLine

private enum class EmissionsDialog {
    EmissionClass,
    FirstRegistration,
    Country,
    GermanSticker,
    CritAir,
    SpanishDgt,
}

/**
 * Settings → My vehicle → Emissions and stickers: Euro emission class, first registration year,
 * particle filter, registration country, German E/H plates and 35. BImSchV Annex 3 exemption,
 * German / Crit'Air / Spanish DGT stickers, and Brussels / Antwerp / Ghent / London registrations.
 */
@Composable
fun EmissionsAndStickersScreen(
    vehicle: VehicleProfile,
    onVehicleChange: (VehicleProfile) -> Unit,
    onBack: () -> Unit,
) {
    var openDialog by rememberSaveable { mutableStateOf<EmissionsDialog?>(null) }

    val suggestedEuro = if (vehicle.emissionClass == null) vehicle.suggestedEmissionClass() else null
    val suggestedCountry = if (vehicle.registrationCountry == null) vehicle.suggestedRegistrationCountry() else null
    val suggestedGerman =
        if (vehicle.germanSticker == null && !vehicle.hasGermanStickerExemption()) vehicle.suggestedGermanSticker() else null
    val suggestedCritAir = if (vehicle.critAirSticker == null) vehicle.suggestedCritAirSticker() else null
    val suggestedDgt = if (vehicle.spanishDgtLabel == null) vehicle.suggestedSpanishDgtLabel() else null

    SettingsPage(title = "Emissions and stickers", onBack = onBack) {
        item {
            PageIntro(
                "Kept on this phone only for offline low emission zone checks. Nothing is set until you " +
                    "pick it — any suggestion shown is worked out from your vehicle details, and your vehicle papers count.",
            )
        }
        item { SectionHeader("Vehicle details") }
        item {
            PickOrSuggestRow(
                title = "Emission class",
                currentLabel = vehicle.emissionClass?.label,
                unsetLabel = "Not known",
                suggestedLabel = suggestedEuro?.label,
                onAdoptSuggestion = suggestedEuro?.let { euro -> { onVehicleChange(vehicle.copy(emissionClass = euro)) } },
                onOpen = { openDialog = EmissionsDialog.EmissionClass },
            )
        }
        item {
            ListRow(
                title = "First registration",
                summary = vehicle.firstRegistrationYear?.toString() ?: "Not set",
                end = RowEnd.None,
                onClick = { openDialog = EmissionsDialog.FirstRegistration },
                onClickLabel = "Change",
            )
        }
        item {
            SwitchRow(
                title = "Particle filter",
                summary = "Fitted from factory or retrofitted (PMK)",
                checked = vehicle.particleFilter,
                onCheckedChange = { on -> onVehicleChange(vehicle.copy(particleFilter = on)) },
            )
        }
        item {
            val currentCountryLabel =
                vehicle.registrationCountry?.let { code ->
                    val name = registrationCountryName(code) ?: code
                    "$name ($code)"
                }
            val suggestedCountryLabel =
                suggestedCountry?.let { code ->
                    val name = registrationCountryName(code) ?: code
                    "$name ($code)"
                }
            PickOrSuggestRow(
                title = "Country of registration",
                currentLabel = currentCountryLabel,
                unsetLabel = "Not set",
                suggestedLabel = suggestedCountryLabel,
                onAdoptSuggestion =
                    suggestedCountry?.let { code ->
                        { onVehicleChange(vehicle.copy(registrationCountry = code).sanitized()) }
                    },
                onOpen = { openDialog = EmissionsDialog.Country },
            )
        }
        item {
            SwitchRow(
                title = "German E plate",
                summary = "E-Kennzeichen (electric or plug-in hybrid); no German sticker needed since 1 Oct 2026",
                checked = vehicle.germanPlate == GermanPlate.Electric,
                onCheckedChange = { on ->
                    onVehicleChange(vehicle.copy(germanPlate = if (on) GermanPlate.Electric else null))
                },
            )
        }
        item {
            SwitchRow(
                title = "Historic H plate",
                summary = "H-Kennzeichen (30+ years); exempt from German Umweltzonen under 35. BImSchV Annex 3",
                checked = vehicle.germanPlate == GermanPlate.Historic,
                onCheckedChange = { on ->
                    onVehicleChange(vehicle.copy(germanPlate = if (on) GermanPlate.Historic else null))
                },
            )
        }
        item {
            SwitchRow(
                title = "Exempt under 35. BImSchV Annex 3",
                summary = "Mobility pass (aG, H, Bl) or other exempt vehicle in Germany",
                checked = vehicle.germanAnnex3Exempt,
                onCheckedChange = { on -> onVehicleChange(vehicle.copy(germanAnnex3Exempt = on)) },
            )
        }

        item { SectionHeader("Stickers and labels") }
        item {
            val exemptSummary =
                when {
                    vehicle.germanPlate == GermanPlate.Electric && vehicle.germanSticker == null -> {
                        "Not needed in Germany (E plate since 1 Oct 2026)"
                    }

                    vehicle.hasGermanStickerExemption() && vehicle.germanSticker == null -> {
                        "Exempt (35. BImSchV Annex 3)"
                    }

                    else -> {
                        null
                    }
                }
            if (exemptSummary != null) {
                ListRow(
                    title = "German sticker",
                    summary = exemptSummary,
                    end = RowEnd.None,
                    onClick = { openDialog = EmissionsDialog.GermanSticker },
                    onClickLabel = "Change",
                )
            } else {
                PickOrSuggestRow(
                    title = "German sticker",
                    currentLabel = vehicle.germanSticker?.title,
                    unsetLabel = "Not set",
                    suggestedLabel = suggestedGerman?.title,
                    onAdoptSuggestion =
                        suggestedGerman?.let { sticker -> { onVehicleChange(vehicle.copy(germanSticker = sticker)) } },
                    onOpen = { openDialog = EmissionsDialog.GermanSticker },
                )
            }
        }
        item {
            PickOrSuggestRow(
                title = "French Crit'Air",
                currentLabel = vehicle.critAirSticker?.title,
                unsetLabel = "Not set",
                suggestedLabel = suggestedCritAir?.title,
                onAdoptSuggestion =
                    suggestedCritAir?.let { sticker -> { onVehicleChange(vehicle.copy(critAirSticker = sticker)) } },
                onOpen = { openDialog = EmissionsDialog.CritAir },
            )
        }
        item {
            PickOrSuggestRow(
                title = "Spanish DGT label",
                currentLabel = vehicle.spanishDgtLabel?.title,
                unsetLabel = "Not set",
                suggestedLabel = suggestedDgt?.title,
                onAdoptSuggestion =
                    suggestedDgt?.let { label -> { onVehicleChange(vehicle.copy(spanishDgtLabel = label)) } },
                onOpen = { openDialog = EmissionsDialog.SpanishDgt },
            )
        }

        item { SectionHeader("Registered for city zones") }
        for (zone in RegisteredCityZone.entries) {
            item(key = "reg:${zone.key}") {
                val regCountry = vehicle.registrationCountry
                val exemptByCountry = regCountry != null && regCountry in zone.exemptCountries
                val summary =
                    if (exemptByCountry) {
                        "${registrationCountryName(regCountry) ?: regCountry} plates do not need separate registration"
                    } else {
                        "Registered or exempt for ${zone.title} (required for foreign plates)"
                    }
                SwitchRow(
                    title = zone.title,
                    summary = summary,
                    checked = zone in vehicle.registeredZones,
                    onCheckedChange = { on ->
                        val next = if (on) vehicle.registeredZones + zone else vehicle.registeredZones - zone
                        onVehicleChange(vehicle.copy(registeredZones = next))
                    },
                )
            }
        }
    }

    when (openDialog) {
        EmissionsDialog.EmissionClass -> {
            SuggestedOptionDialog(
                title = "Emission class",
                unsetLabel = "Not known",
                selected = vehicle.emissionClass,
                options = EmissionClass.entries,
                labelOf = EmissionClass::label,
                suggestionNote = suggestedEuro?.let { "Probably ${it.label} from registration year — your vehicle papers count." },
                onSelect = { chosen ->
                    openDialog = null
                    onVehicleChange(vehicle.copy(emissionClass = chosen))
                },
                onDismiss = { openDialog = null },
            )
        }

        EmissionsDialog.FirstRegistration -> {
            FirstRegistrationDialog(
                initialYear = vehicle.firstRegistrationYear,
                onSave = { nextYear ->
                    openDialog = null
                    onVehicleChange(vehicle.copy(firstRegistrationYear = nextYear).sanitized())
                },
                onDismiss = { openDialog = null },
            )
        }

        EmissionsDialog.Country -> {
            RegistrationCountryDialog(
                selectedCode = vehicle.registrationCountry,
                suggestedCode = suggestedCountry,
                onSelect = { code ->
                    openDialog = null
                    onVehicleChange(vehicle.copy(registrationCountry = code).sanitized())
                },
                onDismiss = { openDialog = null },
            )
        }

        EmissionsDialog.GermanSticker -> {
            val note =
                when {
                    vehicle.germanPlate == GermanPlate.Electric -> {
                        "German E plates need no sticker in Germany since 1 Oct 2026."
                    }

                    vehicle.hasGermanStickerExemption() -> {
                        "Exempt under 35. BImSchV Annex 3 — no sticker needed in Germany."
                    }

                    else -> {
                        suggestedGerman?.let { "Probably ${it.title} from your vehicle details — your vehicle papers count." }
                    }
                }
            SuggestedOptionDialog(
                title = "German sticker",
                unsetLabel = "Not set",
                selected = vehicle.germanSticker,
                options = GermanSticker.entries,
                labelOf = GermanSticker::title,
                suggestionNote = note,
                onSelect = { chosen ->
                    openDialog = null
                    onVehicleChange(vehicle.copy(germanSticker = chosen))
                },
                onDismiss = { openDialog = null },
            )
        }

        EmissionsDialog.CritAir -> {
            SuggestedOptionDialog(
                title = "French Crit'Air",
                unsetLabel = "Not set",
                selected = vehicle.critAirSticker,
                options = CritAirSticker.entries,
                labelOf = CritAirSticker::title,
                suggestionNote = suggestedCritAir?.let { "Probably ${it.title} from your vehicle details — your vehicle papers count." },
                onSelect = { chosen ->
                    openDialog = null
                    onVehicleChange(vehicle.copy(critAirSticker = chosen))
                },
                onDismiss = { openDialog = null },
            )
        }

        EmissionsDialog.SpanishDgt -> {
            SuggestedOptionDialog(
                title = "Spanish DGT label",
                unsetLabel = "Not set",
                selected = vehicle.spanishDgtLabel,
                options = SpanishDgtLabel.entries,
                labelOf = SpanishDgtLabel::title,
                suggestionNote = suggestedDgt?.let { "Probably ${it.title} from your vehicle details — your vehicle papers count." },
                onSelect = { chosen ->
                    openDialog = null
                    onVehicleChange(vehicle.copy(spanishDgtLabel = chosen))
                },
                onDismiss = { openDialog = null },
            )
        }

        null -> {
        }
    }
}

@Composable
private fun PickOrSuggestRow(
    title: String,
    currentLabel: String?,
    unsetLabel: String,
    suggestedLabel: String?,
    onAdoptSuggestion: (() -> Unit)?,
    onOpen: () -> Unit,
) {
    if (currentLabel == null && suggestedLabel != null && onAdoptSuggestion != null) {
        ListRow(
            title = title,
            summary = null,
            supporting = {
                NoteWithAction(
                    note = { Text(factsLine(unsetLabel, "Probably $suggestedLabel")) },
                    action = {
                        TextButton(
                            onClick = onAdoptSuggestion,
                            modifier = Modifier.semantics { contentDescription = "Use $suggestedLabel for $title" },
                        ) {
                            Text("Use")
                        }
                    },
                )
            },
            end = RowEnd.None,
            onClick = onOpen,
            onClickLabel = "Change",
        )
    } else {
        ListRow(
            title = title,
            summary = currentLabel ?: unsetLabel,
            end = RowEnd.None,
            onClick = onOpen,
            onClickLabel = "Change",
        )
    }
}

@Composable
private fun <T> SuggestedOptionDialog(
    title: String,
    unsetLabel: String,
    selected: T?,
    options: List<T>,
    labelOf: (T) -> String,
    suggestionNote: String?,
    onSelect: (T?) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                if (suggestionNote != null) {
                    Text(
                        suggestionNote,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = Space.sm),
                    )
                }
                RadioRow(selected = selected == null, title = unsetLabel, onSelect = { onSelect(null) })
                for (option in options) {
                    RadioRow(selected = selected == option, title = labelOf(option), onSelect = { onSelect(option) })
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Dialog to enter or clear the vehicle's first registration year ([MIN_REGISTRATION_YEAR]–[MAX_REGISTRATION_YEAR]). */
@Composable
fun FirstRegistrationDialog(
    initialYear: Int?,
    onSave: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable(initialYear) { mutableStateOf(initialYear?.toString().orEmpty()) }
    var error by rememberSaveable(initialYear) { mutableStateOf<String?>(null) }

    fun submit() {
        when (val result = parseFirstRegistrationYear(text)) {
            ParseYearResult.Cleared -> onSave(null)
            is ParseYearResult.Valid -> onSave(result.year)
            is ParseYearResult.Invalid -> error = result.reason
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("First registration") },
        text = {
            ScrollableDialogBody {
                Text(
                    "Year of first registration ($MIN_REGISTRATION_YEAR–$MAX_REGISTRATION_YEAR). Leave blank to clear.",
                    modifier = Modifier.padding(bottom = Space.sm),
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon =
                        if (text.isNotEmpty()) {
                            {
                                IconButton(onClick = {
                                    text = ""
                                    error = null
                                }) {
                                    Icon(AppIcons.Cancel, contentDescription = "Clear")
                                }
                            }
                        } else {
                            null
                        },
                    isError = error != null,
                    supportingText = error?.let { msg -> { Text(msg) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
            }
        },
        confirmButton = { TextButton(onClick = ::submit) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Dialog to search and pick the vehicle's country of registration (ISO 3166-1 alpha-2). */
@Composable
fun RegistrationCountryDialog(
    selectedCode: String?,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
    suggestedCode: String? = null,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val allCountries = remember { sortedRegistrationCountries() }
    val filtered =
        remember(query, allCountries) {
            val q = query.trim().lowercase()
            if (q.isEmpty()) {
                allCountries
            } else {
                allCountries.filter {
                    it.name.lowercase().contains(q) ||
                        it.code.lowercase() == q ||
                        (q == "uk" && it.code == "GB")
                }
            }
        }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Country of registration") },
        text = {
            ScrollableDialogBody {
                if (selectedCode == null && suggestedCode != null) {
                    val suggestedName = registrationCountryName(suggestedCode) ?: suggestedCode
                    Text(
                        "Probably $suggestedName ($suggestedCode) from your German plate — your vehicle papers count.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = Space.sm),
                    )
                }
                OutlinedSingleLineField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Search country or code") },
                    modifier = Modifier.fillMaxWidth().padding(bottom = Space.sm),
                    trailingIcon =
                        if (query.isNotEmpty()) {
                            {
                                IconButton(onClick = { query = "" }) {
                                    Icon(AppIcons.Cancel, contentDescription = "Clear")
                                }
                            }
                        } else {
                            null
                        },
                )
                LazyColumn(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .selectableGroup(),
                ) {
                    if (query.isBlank()) {
                        item(key = "__unset__") {
                            RadioRow(selected = selectedCode == null, title = "Not set", onSelect = { onSelect(null) })
                        }
                    }
                    items(filtered, key = { it.code }) { country ->
                        RadioRow(
                            selected = selectedCode == country.code,
                            title = "${country.name} (${country.code})",
                            onSelect = { onSelect(country.code) },
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
