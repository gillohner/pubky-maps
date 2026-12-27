package to.pubky.maps.routing

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.formatFuelUnavailableMessage
import to.pubky.maps.fuel.fuelSummaryText
import to.pubky.maps.place.OpeningSchedule
import to.pubky.maps.place.openingLine
import to.pubky.maps.search.AlongRoutePlace
import to.pubky.maps.search.AlongRouteTile
import to.pubky.maps.search.formatDistance
import to.pubky.maps.search.icon
import to.pubky.maps.search.rowDetailsSummary
import to.pubky.maps.ui.AppDropdownMenu
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.NoteWithAction
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.TextIcon
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.currentDistanceUnit
import to.pubky.maps.ui.isAppDark
import to.pubky.maps.ui.successColor
import kotlin.math.roundToInt

/** Formats extra detour travel time in minutes (`"+4 min"`), or null when unknown. */
internal fun detourMinutesLabel(detourSeconds: Double?): String? = detourSeconds?.let { "+${(it / 60.0).roundToInt()} min" }

/**
 * Along-route stop search shown during guidance: opens on big one-tap category tiles (never
 * auto-focusing a keyboard), with voice or typed search and detour-ordered results along the route ahead.
 */
@Composable
fun GuidanceSearchOverlay(
    ui: GuidanceSearchUi,
    modifier: Modifier = Modifier,
) {
    val state = ui.state
    val showingResults = state.activeTile != null || state.query.isNotEmpty()
    var typed by rememberSaveable { mutableStateOf(state.query) }
    LaunchedEffect(state.query, state.loading) {
        if ((state.loading || state.query.isEmpty()) && state.query != typed) {
            typed = state.query
        }
    }
    SystemBack {
        if (showingResults) ui.onBackToTiles() else ui.onClose()
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MapSurfaces.control,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        val listMaxHeight = ALONG_ROUTE_MAX_HEIGHT * LocalDensity.current.fontScale.coerceIn(1f, 1.3f)
        Column(Modifier.fillMaxWidth().padding(Space.md)) {
            GuidanceSearchBar(
                typed = typed,
                onTypedChange = { typed = it },
                onBack = { if (showingResults) ui.onBackToTiles() else ui.onClose() },
                onClear = {
                    typed = ""
                    ui.onBackToTiles()
                },
                onSubmit = { if (typed.isNotBlank()) ui.onSubmitQuery(typed) },
                onVoiceSearch = ui.onVoiceSearch,
            )
            Spacer(Modifier.height(Space.sm))
            if (!showingResults) {
                Text(
                    "Add a stop along your route",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = Space.xs).semantics { heading() },
                )
                Spacer(Modifier.height(Space.sm))
                BoxWithConstraints(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .heightIn(max = listMaxHeight)
                        .verticalScroll(rememberScrollState()),
                ) {
                    val columns =
                        when {
                            maxWidth >= 560.dp -> 4
                            LocalDensity.current.fontScale >= 1.5f -> 1
                            else -> 2
                        }
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(Space.sm),
                    ) {
                        for (rowTiles in AlongRouteTile.entries.chunked(columns)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(Space.sm),
                            ) {
                                for (tile in rowTiles) {
                                    AlongRouteCategoryTile(
                                        tile = tile,
                                        modifier = Modifier.weight(1f),
                                        onClick = { ui.onPickTile(tile) },
                                    )
                                }
                                repeat(columns - rowTiles.size) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            } else {
                Column(Modifier.fillMaxWidth().padding(horizontal = Space.xs)) {
                    Text(
                        "${state.query} along route",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (state.computingDetours) {
                        Text(
                            "Checking detour times…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    val fuelNotice =
                        if (!state.loading && (state.results.isNotEmpty() || !state.unreachable)) {
                            formatFuelUnavailableMessage(state.fuelUnavailableCountries)
                                ?: if (state.fuelPricesFailed && state.availableFuelGrades.isEmpty()) {
                                    "Fuel prices are not answering"
                                } else {
                                    null
                                }
                        } else {
                            null
                        }
                    if (fuelNotice != null) {
                        Text(
                            fuelNotice,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (state.loading) {
                    Spacer(Modifier.height(Space.sm))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else if (state.results.isEmpty()) {
                    Spacer(Modifier.height(Space.md))
                    Text(
                        if (state.unreachable) "Can't reach search right now" else "Nothing found along your route",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = Space.xs, vertical = Space.sm),
                    )
                } else {
                    if (state.availableFuelGrades.isNotEmpty()) {
                        var gradeMenuOpen by remember { mutableStateOf(false) }
                        Spacer(Modifier.height(Space.xs))
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            contentPadding = PaddingValues(horizontal = Space.xs),
                            horizontalArrangement = Arrangement.spacedBy(Space.sm),
                        ) {
                            item(key = "along-fuel:cheapest") {
                                FilterChip(
                                    selected = state.sortByCheapest,
                                    onClick = ui.onToggleCheapestFuel,
                                    label = { Text("Cheapest") },
                                    leadingIcon = if (state.sortByCheapest) ({ LabelIcon(AppIcons.Check) }) else null,
                                )
                            }
                            if (state.availableFuelGrades.size > 1) {
                                item(key = "along-fuel:grade") {
                                    Box {
                                        FilterChip(
                                            selected = false,
                                            onClick = { gradeMenuOpen = true },
                                            label = { Text(state.activeFuelGrade?.label ?: "Fuel") },
                                            trailingIcon = { LabelIcon(AppIcons.ExpandMore) },
                                        )
                                        AppDropdownMenu(expanded = gradeMenuOpen, onDismissRequest = { gradeMenuOpen = false }) {
                                            for (grade in state.availableFuelGrades) {
                                                val selected = grade == state.activeFuelGrade
                                                DropdownMenuItem(
                                                    text = { Text(grade.label) },
                                                    leadingIcon = if (selected) ({ LabelIcon(AppIcons.Check) }) else null,
                                                    onClick = {
                                                        gradeMenuOpen = false
                                                        ui.onFuelGradeChange(grade)
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(Space.sm))
                    LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = listMaxHeight)) {
                        items(state.results, key = { it.result.place.uri }) { item ->
                            AlongRouteResultRow(item, ui.now, state.activeFuelGrade) { ui.onPickPlace(item) }
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GuidanceSearchBar(
    typed: String,
    onTypedChange: (String) -> Unit,
    onBack: () -> Unit,
    onClear: () -> Unit,
    onSubmit: () -> Unit,
    onVoiceSearch: (() -> Unit)?,
) {
    val bodyLarge = MaterialTheme.typography.bodyLarge
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val hideKeyboard = {
        focusManager.clearFocus()
        keyboard?.hide()
    }
    Row(Modifier.fillMaxWidth().heightIn(min = TouchTarget), verticalAlignment = Alignment.CenterVertically) {
        IconButton(
            onClick = {
                hideKeyboard()
                onBack()
            },
        ) {
            Icon(AppIcons.ArrowBack, contentDescription = "Back")
        }
        BasicTextField(
            value = typed,
            onValueChange = onTypedChange,
            singleLine = true,
            textStyle = bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface),
            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions =
                KeyboardActions(
                    onSearch = {
                        hideKeyboard()
                        onSubmit()
                    },
                ),
            modifier =
                Modifier
                    .weight(1f)
                    .semantics { contentDescription = "Search or speak along route" },
            decorationBox = { innerTextField ->
                Box(Modifier.fillMaxWidth().heightIn(min = TouchTarget), contentAlignment = Alignment.CenterStart) {
                    if (typed.isEmpty()) {
                        Text(
                            "Search or speak along route",
                            style = bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    }
                    innerTextField()
                }
            },
        )
        if (typed.isNotEmpty()) {
            IconButton(
                onClick = {
                    hideKeyboard()
                    onClear()
                },
            ) {
                Icon(AppIcons.Cancel, contentDescription = "Clear search")
            }
            if (typed.isNotBlank()) {
                IconButton(
                    onClick = {
                        hideKeyboard()
                        onSubmit()
                    },
                ) {
                    Icon(AppIcons.Search, contentDescription = "Search")
                }
            }
        } else if (onVoiceSearch != null) {
            IconButton(onClick = onVoiceSearch) {
                Icon(AppIcons.Mic, contentDescription = "Voice search")
            }
        }
    }
}

@Composable
private fun AlongRouteCategoryTile(
    tile: AlongRouteTile,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = 64.dp),
        shape = MaterialTheme.shapes.large,
        color = if (isAppDark) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Space.md, vertical = Space.md),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextIcon(
                tile.icon(),
                contentDescription = null,
                size = TILE_ICON_SIZE,
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(Space.sm))
            Text(
                tile.label,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AlongRouteResultRow(
    item: AlongRoutePlace,
    now: to.pubky.maps.place.PlaceClock?,
    preferredFuelGrade: FuelGrade? = null,
    onClick: () -> Unit,
) {
    val place = item.result.place
    val schedule = remember(item.result.openingHours) { item.result.openingHours?.let(OpeningSchedule::parse) }
    val opening =
        remember(schedule, now, place.point) {
            schedule?.let { s -> now?.at(place.point)?.let { local -> openingLine(s.status(local), local) } }
        }
    val unit = currentDistanceUnit
    val offsetLabel =
        if (item.detourMeters < 50.0) {
            "On route"
        } else {
            "${formatDistance(item.detourMeters, unit)} off route"
        }
    val aheadLabel = "${formatDistance(item.alongMeters, unit)} ahead"
    val rowFuelPrices = item.fuelPrices ?: item.result.fuelPrices
    val nowEpochSec = now?.now?.epochSeconds ?: rowFuelPrices?.meta?.fetchedAt ?: 0L
    val fuelSummary =
        remember(rowFuelPrices, preferredFuelGrade, nowEpochSec) {
            rowFuelPrices?.let { fuelSummaryText(it, preferredFuelGrade, nowEpochSec) }
        }
    val includeMissingPlug = place.askedPlugs || place.facts.keys.any { it == "amenity" || it.startsWith("socket:") }
    val detailText =
        listOfNotNull(
            place.category?.takeIf { it.isNotBlank() && it != place.title },
            item.result.rowDetailsSummary(includeMissingPlug, includeFuels = fuelSummary == null),
            place.address?.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
    val chargerStatus = item.result.chargerStatus
    val nowMillis = now?.now?.toEpochMilliseconds()
    val statusOld = chargerStatus != null && nowMillis != null && chargerStatus.isOld(nowMillis)
    val statusTime =
        if (chargerStatus != null && now != null) {
            chargerStatus.rowCheckTimeText(place.point, nowMillis, now.phoneZone)
        } else {
            null
        }
    val badge = detourMinutesLabel(item.detourSeconds)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = TouchTarget)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = Space.xs, vertical = Space.sm)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            item.result.kind.icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(24.dp),
        )
        Spacer(Modifier.width(Space.md))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            NoteWithAction(
                note = {
                    Text(
                        place.title,
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                action =
                    badge?.let {
                        {
                            Box(Modifier.padding(start = Space.sm)) {
                                DetourMinutesBadge(it)
                            }
                        }
                    },
                modifier = Modifier.fillMaxWidth(),
            )
            if (fuelSummary != null) {
                Text(
                    fuelSummary,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                "$aheadLabel · $offsetLabel",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (detailText.isNotEmpty() || opening != null || chargerStatus != null) {
                val line =
                    buildAnnotatedString {
                        append(detailText)
                        if (opening != null) {
                            if (detailText.isNotEmpty()) append(" · ")
                            val color = if (opening.open) successColor else MaterialTheme.colorScheme.error
                            withStyle(SpanStyle(color = color)) { append(opening.text) }
                        }
                        if (chargerStatus != null) {
                            if (detailText.isNotEmpty() || opening != null) append(" · ")
                            val color = if (chargerStatus.hasAvailable) successColor else MaterialTheme.colorScheme.error
                            withStyle(SpanStyle(color = color)) { append(chargerStatus.availabilitySummaryText()) }
                            if (statusOld) {
                                append(" · ")
                                withStyle(SpanStyle(color = MaterialTheme.colorScheme.error)) { append("Old") }
                            } else if (statusTime != null) {
                                append(" · ")
                                append(statusTime)
                            }
                        }
                    }
                Text(
                    line,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private val ALONG_ROUTE_MAX_HEIGHT = 360.dp
private val TILE_ICON_SIZE = 24.sp

@Composable
private fun DetourMinutesBadge(badge: String) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Text(
            badge,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = Space.sm, vertical = 2.dp),
        )
    }
}
