package to.pubky.maps.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DeparturesApi
import to.pubky.maps.config.ServerCheck
import to.pubky.maps.config.ServerChecker
import to.pubky.maps.config.Service
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.RadioRow
import to.pubky.maps.ui.SectionHeader
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.floatingLabelClearance

/**
 * Adds a server at the end of [service]'s list: its address and an optional name. An address that
 * is refused says why under the field; an accepted one is stored and [onDone] goes back to the list.
 * With a [check] (Pinakes), the address is first asked whether it is that service: one that answers
 * otherwise is refused, and one that does not answer can be added anyway, as the phone may be offline.
 * A page of its own rather than a dialog, so the keyboard and large fonts never squeeze the fields.
 */
@Composable
fun AddServerScreen(
    service: Service,
    settings: AppSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    onDone: () -> Unit,
    check: ServerChecker? = null,
) {
    var url by rememberSaveable { mutableStateOf("https://") }
    var name by rememberSaveable { mutableStateOf("") }
    var clientId by rememberSaveable { mutableStateOf("") }
    var departuresApi by rememberSaveable { mutableStateOf(DeparturesApi.Motis) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    // The address did not answer its check: it may still be added, by the user's choice.
    var mayAddAnyway by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf<Job?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val selectedApi = departuresApi.takeIf { service == Service.Departures }
    val enteredClientId = clientId.takeIf { service == Service.OsmApi }
    val add: () -> Unit = {
        checking?.cancel()
        checking = null
        val (address, label) = url to name
        onUpdate { current ->
            (current.withServerAdded(service, address, label, selectedApi, enteredClientId) as? AppSettings.AddServerResult.Added)
                ?.settings ?: current
        }
        onDone()
    }
    val submit: () -> Unit = submit@{
        if (checking != null) return@submit
        when (val result = settings.withServerAdded(service, url, name, selectedApi, enteredClientId)) {
            is AppSettings.AddServerResult.Refused -> {
                error = result.reason
            }

            is AppSettings.AddServerResult.Added -> {
                if (check == null) {
                    add()
                    return@submit
                }
                val address =
                    result.settings.servers[service]
                        .last()
                        .url
                // Started once [checking] holds it: a check that answers at once must still clear it.
                val job =
                    scope.launch(start = CoroutineStart.LAZY) {
                        val answer = check.check(address)
                        checking = null
                        // A page being left (back during the check) is no longer started: its answer adds nothing.
                        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
                        when (answer) {
                            ServerCheck.Accepted -> {
                                add()
                            }

                            is ServerCheck.Refused -> {
                                error = answer.reason
                                mayAddAnyway = false
                            }

                            is ServerCheck.Unreachable -> {
                                error = answer.reason
                                mayAddAnyway = true
                            }
                        }
                    }
                // Asked again: what the last check said no longer holds.
                error = null
                mayAddAnyway = false
                checking = job
                job.start()
            }
        }
    }
    val edited: () -> Unit = {
        checking?.cancel()
        checking = null
        error = null
        mayAddAnyway = false
    }
    SettingsPage(title = "Add server", onBack = onDone) {
        item {
            val checked = if (check != null) " Pubky Maps first asks the address whether it is a ${check.kind} server." else ""
            PageIntro("Added at the end of ${service.title}. Move it to the top to use it first.$checked")
        }
        item {
            OutlinedTextField(
                value = url,
                onValueChange = {
                    url = it
                    edited()
                },
                label = { Text("Address") },
                isError = error != null,
                supportingText = { Text(error ?: "https:// only. http:// works for localhost and 127.0.0.1.") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).floatingLabelClearance("Address"),
            )
        }
        item {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Name (optional)") },
                supportingText = { Text("Shown in the list. Without one, the server's host is shown.") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = if (service == Service.OsmApi) ImeAction.Next else ImeAction.Done),
                keyboardActions = if (service == Service.OsmApi) KeyboardActions.Default else KeyboardActions(onDone = { submit() }),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .floatingLabelClearance("Name (optional)"),
            )
        }
        if (service == Service.OsmApi) {
            item {
                OutlinedTextField(
                    value = clientId,
                    onValueChange = { clientId = it },
                    label = { Text("OAuth client ID (optional)") },
                    supportingText = { Text("Built-in OpenStreetMap servers use their own ID.") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .floatingLabelClearance("OAuth client ID (optional)"),
                )
            }
        }
        if (service == Service.Departures) {
            item {
                SectionHeader("Server type")
            }
            item {
                Column(Modifier.selectableGroup().padding(horizontal = 16.dp)) {
                    for (option in DeparturesApi.entries) {
                        RadioRow(
                            selected = departuresApi == option,
                            title = option.title,
                            summary = option.summary,
                            onSelect = { departuresApi = option },
                        )
                    }
                }
            }
        }
        item {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Space.sm),
                verticalArrangement = Arrangement.spacedBy(Space.sm),
                itemVerticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(16.dp),
            ) {
                // While the address is asked, the button says so instead of a spinner: the check takes
                // at most the search timeouts, and a second tap would only ask again.
                Button(onClick = submit, enabled = checking == null) { Text(if (checking != null) "Checking…" else "Add") }
                if (mayAddAnyway) TextButton(onClick = add) { Text("Add anyway") }
            }
        }
    }
}
