package to.pubky.maps.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.EmissionClass
import to.pubky.maps.config.ParseDimensionResult
import to.pubky.maps.config.VehicleDimension
import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.config.VehicleSticker
import to.pubky.maps.config.editVehicleDimensionText
import to.pubky.maps.config.formatVehicleDimension
import to.pubky.maps.config.parseVehicleDimension
import to.pubky.maps.config.vehicleDimensionRangeHint
import to.pubky.maps.config.vehicleDimensionUnitSuffix
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.ListRow
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.RadioRow
import to.pubky.maps.ui.RowEnd
import to.pubky.maps.ui.SectionHeader
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget

/**
 * Settings → My vehicle: vehicle type, physical dimensions/weight, fuel or EV plug, and road avoid
 * options, stored on this phone only. Car routing checks sizes against mapped OpenStreetMap limits
 * and avoids selected road kinds; EV plug and fuel guide station searches.
 */
@Composable
fun MyVehicleScreen(
    vehicle: VehicleProfile,
    distanceUnit: DistanceUnit,
    onVehicleChange: (VehicleProfile) -> Unit,
    onBack: () -> Unit,
) {
    var editingDimension by rememberSaveable { mutableStateOf<VehicleDimension?>(null) }
    var choosingFuelOrPlug by rememberSaveable { mutableStateOf(false) }
    var choosingEmissionClass by rememberSaveable { mutableStateOf(false) }
    var choosingStickers by rememberSaveable { mutableStateOf(false) }

    SettingsPage(title = "My vehicle", onBack = onBack) {
        item {
            PageIntro(
                "Kept on this phone only. Car routing sends your vehicle sizes and avoid choices to the routing " +
                    "server; low emission zones are checked offline on this phone. Not every limit or zone is in " +
                    "OpenStreetMap — always follow road signs.",
            )
        }
        item { SectionHeader("Vehicle") }
        item {
            Column(Modifier.selectableGroup().padding(horizontal = Space.lg)) {
                for (kind in VehicleKind.entries) {
                    RadioRow(
                        selected = vehicle.kind == kind,
                        title = kind.title,
                        onSelect = {
                            if (vehicle.kind != kind) onVehicleChange(vehicle.copy(kind = kind))
                        },
                    )
                }
            }
        }
        item { SectionHeader("Size and weight") }
        for (dimension in VehicleDimension.entries) {
            item(key = "dim:${dimension.name}") {
                val summary =
                    vehicle.valueOf(dimension)?.let { formatVehicleDimension(it, dimension, distanceUnit) } ?: "Not set"
                ListRow(
                    title = dimension.title,
                    summary = summary,
                    end = RowEnd.None,
                    onClick = { editingDimension = dimension },
                    onClickLabel = "Change",
                )
            }
        }
        item { SectionHeader("Fuel, emissions and stickers") }
        item {
            ListRow(
                title = "Fuel or EV plug",
                summary = VehicleProfile.labelForFuelOrPlug(vehicle.fuelOrPlug) ?: "Not set",
                end = RowEnd.None,
                onClick = { choosingFuelOrPlug = true },
                onClickLabel = "Change",
            )
        }
        item {
            ListRow(
                title = "Emission class",
                summary = vehicle.emissionClass?.label ?: "Not known",
                end = RowEnd.None,
                onClick = { choosingEmissionClass = true },
                onClickLabel = "Change",
            )
        }
        item {
            val stickerSummary =
                VehicleSticker.entries
                    .filter { it in vehicle.stickers }
                    .joinToString(", ") { it.shortLabel }
                    .ifEmpty { "None" }
            ListRow(
                title = "Stickers",
                summary = stickerSummary,
                end = RowEnd.None,
                onClick = { choosingStickers = true },
                onClickLabel = "Change",
            )
        }
        item { SectionHeader("Avoid on routes") }
        item {
            SwitchRow(
                title = "Avoid tolls",
                summary = "Prefer routes without toll roads or vignettes",
                checked = vehicle.avoidTolls,
                onCheckedChange = { on -> onVehicleChange(vehicle.copy(avoidTolls = on)) },
            )
        }
        item {
            SwitchRow(
                title = "Avoid ferries",
                summary = "Prefer bridges and tunnels over car ferries",
                checked = vehicle.avoidFerries,
                onCheckedChange = { on -> onVehicleChange(vehicle.copy(avoidFerries = on)) },
            )
        }
        item {
            SwitchRow(
                title = "Avoid motorways",
                summary = "Prefer regional and local roads over motorways",
                checked = vehicle.avoidMotorways,
                onCheckedChange = { on -> onVehicleChange(vehicle.copy(avoidMotorways = on)) },
            )
        }
        if (!vehicle.isDefault) {
            item {
                ListRow(
                    title = "Reset vehicle",
                    summary = "Put type, sizes, fuel, emissions and avoid choices back to defaults",
                    end = RowEnd.None,
                    icon = AppIcons.RestartAlt,
                    onClick = { onVehicleChange(VehicleProfile.Default) },
                    onClickLabel = "Reset",
                )
            }
        }
    }

    editingDimension?.let { dimension ->
        VehicleDimensionDialog(
            dimension = dimension,
            initialCanonical = vehicle.valueOf(dimension),
            distanceUnit = distanceUnit,
            onSave = { canonical ->
                editingDimension = null
                onVehicleChange(vehicle.withDimension(dimension, canonical))
            },
            onDismiss = { editingDimension = null },
        )
    }

    if (choosingFuelOrPlug) {
        FuelOrPlugDialog(
            selected = vehicle.fuelOrPlug,
            onSelect = { chosen ->
                choosingFuelOrPlug = false
                onVehicleChange(vehicle.copy(fuelOrPlug = chosen))
            },
            onDismiss = { choosingFuelOrPlug = false },
        )
    }

    if (choosingEmissionClass) {
        EmissionClassDialog(
            selected = vehicle.emissionClass,
            onSelect = { chosen ->
                choosingEmissionClass = false
                onVehicleChange(vehicle.copy(emissionClass = chosen))
            },
            onDismiss = { choosingEmissionClass = false },
        )
    }

    if (choosingStickers) {
        VehicleStickersDialog(
            selected = vehicle.stickers,
            onSave = { nextStickers ->
                choosingStickers = false
                onVehicleChange(vehicle.copy(stickers = nextStickers))
            },
            onDismiss = { choosingStickers = false },
        )
    }
}

/** Dialog to enter or clear one vehicle dimension or weight in the active [distanceUnit]. */
@Composable
fun VehicleDimensionDialog(
    dimension: VehicleDimension,
    initialCanonical: Double?,
    distanceUnit: DistanceUnit,
    onSave: (Double?) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable(dimension, distanceUnit, initialCanonical) {
        mutableStateOf(initialCanonical?.let { editVehicleDimensionText(it, dimension, distanceUnit) }.orEmpty())
    }
    var edited by rememberSaveable(dimension, distanceUnit, initialCanonical) { mutableStateOf(false) }
    var error by rememberSaveable(dimension, distanceUnit, initialCanonical) { mutableStateOf<String?>(null) }

    fun submit() {
        // Keep sub-display precision intact when the user opens a size and saves without changing it.
        if (!edited && initialCanonical != null) {
            onSave(initialCanonical)
            return
        }
        when (val result = parseVehicleDimension(text, dimension, distanceUnit)) {
            ParseDimensionResult.Cleared -> onSave(null)
            is ParseDimensionResult.Valid -> onSave(result.canonicalValue)
            is ParseDimensionResult.Invalid -> error = result.reason
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(dimension.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    vehicleDimensionRangeHint(dimension, distanceUnit),
                    modifier = Modifier.padding(bottom = Space.sm),
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        if (it != text) {
                            text = it
                            edited = true
                            error = null
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    suffix = { Text(vehicleDimensionUnitSuffix(dimension, distanceUnit)) },
                    trailingIcon =
                        if (text.isNotEmpty()) {
                            {
                                IconButton(onClick = {
                                    text = ""
                                    edited = true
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
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
            }
        },
        confirmButton = { TextButton(onClick = ::submit) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun FuelOrPlugDialog(
    selected: String?,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Fuel or EV plug") },
        text = {
            Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                RadioRow(selected = selected == null, title = "Not set", onSelect = { onSelect(null) })
                SectionHeader("EV plugs")
                for ((key, label) in VehicleProfile.PLUG_OPTIONS) {
                    RadioRow(selected = selected == key, title = label, onSelect = { onSelect(key) })
                }
                SectionHeader("Fuels")
                for ((key, label) in VehicleProfile.FUEL_OPTIONS) {
                    RadioRow(selected = selected == key, title = label, onSelect = { onSelect(key) })
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun EmissionClassDialog(
    selected: EmissionClass?,
    onSelect: (EmissionClass?) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Emission class") },
        text = {
            Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                RadioRow(selected = selected == null, title = "Not known", onSelect = { onSelect(null) })
                for (entry in EmissionClass.entries) {
                    RadioRow(selected = selected == entry, title = entry.label, onSelect = { onSelect(entry) })
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun VehicleStickersDialog(
    selected: Set<VehicleSticker>,
    onSave: (Set<VehicleSticker>) -> Unit,
    onDismiss: () -> Unit,
) {
    var current by rememberSaveable { mutableStateOf(selected.map { it.key }.toSet()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Stickers") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (sticker in VehicleSticker.entries) {
                    val checked = sticker.key in current
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = TouchTarget)
                                .toggleable(
                                    value = checked,
                                    role = Role.Checkbox,
                                    onValueChange = { next ->
                                        current =
                                            if (sticker.critAirLevel != null) {
                                                val withoutCritAir =
                                                    current.filterNot { VehicleSticker.fromKey(it)?.critAirLevel != null }.toSet()
                                                if (next) withoutCritAir + sticker.key else withoutCritAir
                                            } else if (next) {
                                                current + sticker.key
                                            } else {
                                                current - sticker.key
                                            }
                                    },
                                ).padding(vertical = Space.md),
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null)
                        Text(
                            sticker.title,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(start = Space.lg),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(current.mapNotNull(VehicleSticker::fromKey).toSet()) }) {
                Text("Save")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
