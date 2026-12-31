package to.pubky.maps.routing

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.config.avoidPhrase
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget

/** The vehicle choices offered while planning a car route. */
class RouteOptions(
    val vehicle: VehicleProfile,
    /** Changes the stored vehicle, not the [vehicle] shown, so two quick switches both stay. */
    val onVehicleChange: (change: (VehicleProfile) -> VehicleProfile) -> Unit,
    val onOpenMyVehicle: () -> Unit,
)

/** Null where route options are not offered. */
val LocalRouteOptions = compositionLocalOf<RouteOptions?> { null }

internal fun routeOptionsLabel(vehicle: VehicleProfile): String = if (vehicle.hasAvoids) avoidPhrase(vehicle) else "Route options"

/** Opens the car route's avoid switches and its link to My vehicle. */
@Composable
internal fun RouteOptionsRow(
    options: RouteOptions,
    modifier: Modifier = Modifier,
) {
    var dialogOpen by rememberSaveable { mutableStateOf(false) }
    TextButton(
        onClick = { dialogOpen = true },
        modifier = modifier.fillMaxWidth().heightIn(min = TouchTarget),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            LabelIcon(AppIcons.Tune)
            Spacer(Modifier.width(Space.sm))
            Text(routeOptionsLabel(options.vehicle))
        }
    }
    if (dialogOpen) RouteOptionsDialog(options, onDismiss = { dialogOpen = false })
}

/** The car route's avoid switches, applied as soon as one changes. */
@Composable
internal fun RouteOptionsDialog(
    options: RouteOptions,
    onDismiss: () -> Unit,
) {
    val vehicle = options.vehicle
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Route options") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                RouteOptionToggle("Avoid motorways", vehicle.avoidMotorways) { on ->
                    options.onVehicleChange { it.copy(avoidMotorways = on) }
                }
                RouteOptionToggle("Avoid tolls", vehicle.avoidTolls) { on ->
                    options.onVehicleChange { it.copy(avoidTolls = on) }
                }
                RouteOptionToggle("Avoid ferries", vehicle.avoidFerries) { on ->
                    options.onVehicleChange { it.copy(avoidFerries = on) }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = TouchTarget)
                            .clickable(onClickLabel = "Open") {
                                onDismiss()
                                options.onOpenMyVehicle()
                            }.padding(vertical = Space.xs),
                ) {
                    Column(Modifier.weight(1f).padding(end = Space.md)) {
                        Text("My vehicle", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Size, weight, fuel and emissions",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(
                        AppIcons.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clearAndSetSemantics { },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
    )
}

/** A switch row without ListRow's page padding and surface, for the dialog's own padded surface. */
@Composable
private fun RouteOptionToggle(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = TouchTarget)
                .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
    ) {
        Text(
            title,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f).padding(end = Space.md),
        )
        Switch(checked = checked, onCheckedChange = null)
    }
}
