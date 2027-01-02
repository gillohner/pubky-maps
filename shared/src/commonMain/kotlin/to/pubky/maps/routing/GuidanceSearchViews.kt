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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.place.LiveChargerStatus
import to.pubky.maps.place.OpeningLine
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.search.AlongRoutePlace
import to.pubky.maps.search.AlongRouteTile
import to.pubky.maps.search.OvernightSummaryLine
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.alongRouteDetourLabel
import to.pubky.maps.search.alongRouteFuelEntry
import to.pubky.maps.search.alongRouteImportantOpeningText
import to.pubky.maps.search.alongRoutePlaceTitle
import to.pubky.maps.search.icon
import to.pubky.maps.search.overnightFilterChips
import to.pubky.maps.search.rememberOvernightSummary
import to.pubky.maps.ui.AppDropdownMenu
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.FACT_SEPARATOR
import to.pubky.maps.ui.KeepFocusClearOfEdgeFade
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.NoteWithAction
import to.pubky.maps.ui.SearchHintInput
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.TextIcon
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.currentDistanceUnit
import to.pubky.maps.ui.factsLine
import to.pubky.maps.ui.isAppDark
import to.pubky.maps.ui.keepFactSeparators
import to.pubky.maps.ui.keepUnitSpaces
import to.pubky.maps.ui.scrollEdgeFade
import to.pubky.maps.ui.successColor

/** Default scrollable list height in [AlongRouteResultsSheet], sized for roughly three rows. */
internal val ALONG_ROUTE_RESULTS_MAX_HEIGHT = 180.dp
private val ALONG_ROUTE_TILES_MAX_HEIGHT = 360.dp
private val TILE_ICON_SIZE = 24.sp

/**
 * Along-route stop search shown during guidance: opens on big one-tap category tiles with typed
 * or voice search, and moves to [AlongRouteResultsSheet] at the bottom once results load.
 */
@Composable
fun GuidanceSearchOverlay(
    ui: GuidanceSearchUi,
    modifier: Modifier = Modifier,
) {
    if (ui.state.showingResults) {
        AlongRouteResultsSheet(ui = ui, modifier = modifier)
    } else {
        AlongRouteTilesSheet(ui = ui, modifier = modifier)
    }
}

@Composable
internal fun AlongRouteTilesSheet(
    ui: GuidanceSearchUi,
    active: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val state = ui.state
    var typed by rememberSaveable { mutableStateOf(state.query) }
    LaunchedEffect(state.query, state.loading) {
        if ((state.loading || state.query.isEmpty()) && state.query != typed) {
            typed = state.query
        }
    }
    if (active) SystemBack { ui.onClose() }
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MapSurfaces.control,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        val listMaxHeight = ALONG_ROUTE_TILES_MAX_HEIGHT * LocalDensity.current.fontScale.coerceIn(1f, 1.3f)
        Column(Modifier.fillMaxWidth().padding(Space.md)) {
            GuidanceSearchBar(
                typed = typed,
                onTypedChange = { typed = it },
                onBack = ui.onClose,
                onClear = {
                    typed = ""
                    ui.onBackToTiles()
                },
                onSubmit = { if (typed.isNotBlank()) ui.onSubmitQuery(typed) },
                onVoiceSearch = ui.onVoiceSearch,
            )
            Spacer(Modifier.height(Space.sm))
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
        }
    }
}

/**
 * Low bottom sheet showing stops found along the route ahead in `GuidanceBar`'s place, or the
 * selected station's confirmation card with one **Add stop** action. Contains no search field or
 * category/payment/address clutter so ~3 rows stay scannable beneath the map pins and turn banner.
 */
@Composable
internal fun AlongRouteResultsSheet(
    ui: GuidanceSearchUi,
    maxListHeight: Dp = ALONG_ROUTE_RESULTS_MAX_HEIGHT,
    active: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val state = ui.state
    val picked = state.selectedPlace
    val backAction: () -> Unit =
        {
            when {
                picked != null -> ui.onSelectPlace(null)
                ui.hasTileSheet -> ui.onBackToTiles()
                else -> ui.onClose()
            }
        }
    if (active) SystemBack(onBack = backAction)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        color = MapSurfaces.control,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.md, vertical = Space.sm)) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = TouchTarget),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (ui.hasTileSheet || picked != null) {
                    IconButton(onClick = backAction, enabled = active) {
                        Icon(AppIcons.ArrowBack, contentDescription = "Back")
                    }
                } else {
                    Spacer(Modifier.width(Space.xs))
                }
                val singleFuelGrade = state.availableFuelGrades.singleOrNull()
                val headerText =
                    when {
                        state.query.isBlank() -> "Stops along route"
                        picked == null && singleFuelGrade != null -> factsLine(state.query, singleFuelGrade.label)
                        else -> state.query
                    }
                Text(
                    headerText,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                IconButton(onClick = ui.onClose, enabled = active) {
                    Icon(AppIcons.Close, contentDescription = "Close")
                }
            }
            when {
                picked != null -> {
                    AlongRoutePickedCard(
                        picked = picked,
                        preferredFuelGrade = state.activeFuelGrade,
                        now = ui.now,
                        enabled = active,
                        onAddStop = { ui.onPickPlace(picked) },
                        modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                    )
                }

                state.loading -> {
                    Spacer(Modifier.height(Space.xs))
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Spacer(Modifier.height(Space.sm))
                }

                else -> {
                    if (state.availableFuelGrades.isNotEmpty() || state.offersOvernightFilter) {
                        var gradeMenuOpen by remember { mutableStateOf(false) }
                        val chipRowState = rememberLazyListState()
                        KeepFocusClearOfEdgeFade {
                            LazyRow(
                                modifier = Modifier.fillMaxWidth().padding(bottom = Space.xs).scrollEdgeFade(chipRowState),
                                state = chipRowState,
                                contentPadding = PaddingValues(horizontal = Space.xs),
                                horizontalArrangement = Arrangement.spacedBy(Space.sm),
                            ) {
                                if (state.availableFuelGrades.isNotEmpty()) {
                                    item(key = "along-fuel:cheapest") {
                                        FilterChip(
                                            selected = state.sortByCheapest,
                                            onClick = ui.onToggleCheapestFuel,
                                            enabled = active,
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
                                                    enabled = active,
                                                    label = { Text(state.activeFuelGrade?.label ?: "Fuel") },
                                                    trailingIcon = { LabelIcon(AppIcons.ExpandMore) },
                                                )
                                                AppDropdownMenu(
                                                    expanded = active && gradeMenuOpen,
                                                    onDismissRequest = { gradeMenuOpen = false },
                                                ) {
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
                                if (state.offersOvernightFilter) {
                                    val evening = state.eveningWindow
                                    if (evening != null) {
                                        item(key = "along-overnight:evening") {
                                            FilterChip(
                                                selected = state.nearEvening,
                                                onClick = ui.onToggleNearEvening,
                                                enabled = active,
                                                label = { Text(evening.label) },
                                                leadingIcon = if (state.nearEvening) ({ LabelIcon(AppIcons.Check) }) else null,
                                            )
                                        }
                                    }
                                    overnightFilterChips(
                                        filters = state.overnightFilters,
                                        includeNoCampsites = state.offersNoCampsitesFilter,
                                        // Along a route no stay spot is listed, and Quiet and Nature keep only those.
                                        includeStaySpotFilters = false,
                                        onToggle = ui.onToggleOvernightFilter,
                                        keyPrefix = "along-overnight",
                                        enabled = active,
                                    )
                                }
                            }
                        }
                    }
                    if (state.results.isEmpty()) {
                        val offlineMissingLine = state.overnightFilters.offlineMissingLine(state.offlineOvernightWithoutFacts)
                        Text(
                            when {
                                state.unreachable -> {
                                    "Can't reach search right now"
                                }

                                offlineMissingLine != null -> {
                                    offlineMissingLine
                                }

                                state.nearEvening && state.overnightFilters.active -> {
                                    val summary = keepFactSeparators(state.overnightFilters.summaryLabel())
                                    "Nothing near ${state.eveningWindow?.clock.orEmpty()} matches $summary"
                                }

                                state.overnightFilters.active -> {
                                    val summary = keepFactSeparators(state.overnightFilters.summaryLabel())
                                    "Nothing along your route matches $summary"
                                }

                                state.hiddenTooShortCount > 0 -> {
                                    if (state.nearEvening) {
                                        val clock = state.eveningWindow?.clock.orEmpty()
                                        if (state.hiddenTooShortCount == 1) {
                                            "1 place near $clock is too small for your vehicle"
                                        } else {
                                            "${state.hiddenTooShortCount} places near $clock are too small for your vehicle"
                                        }
                                    } else if (state.hiddenTooShortCount == 1) {
                                        "1 place along your route is too small for your vehicle"
                                    } else {
                                        "${state.hiddenTooShortCount} places along your route are too small for your vehicle"
                                    }
                                }

                                state.nearEvening -> {
                                    "Nothing found near where you are at ${state.eveningWindow?.clock.orEmpty()}"
                                }

                                else -> {
                                    "Nothing found along your route"
                                }
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = Space.xs, vertical = Space.sm),
                        )
                    } else {
                        val listState = rememberLazyListState()
                        val topUri =
                            state.results
                                .firstOrNull()
                                ?.result
                                ?.place
                                ?.uri
                        LaunchedEffect(
                            state.searchId,
                            state.sortByCheapest,
                            state.activeFuelGrade,
                            state.overnightFilters,
                            topUri,
                        ) {
                            listState.scrollToItem(0)
                        }
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = maxListHeight),
                        ) {
                            items(state.results, key = { it.result.place.uri }) { item ->
                                AlongRouteResultRow(item, ui.now, state.activeFuelGrade, enabled = active) {
                                    ui.onSelectPlace(item.result.place.uri)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlongRoutePickedCard(
    picked: AlongRoutePlace,
    preferredFuelGrade: FuelGrade?,
    now: PlaceClock?,
    enabled: Boolean,
    onAddStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val unit = currentDistanceUnit
    val fuelPrices = picked.fuelPrices ?: picked.result.fuelPrices
    val fuelEntry = alongRouteFuelEntry(picked, preferredFuelGrade)
    val nowEpochSec = now?.now?.epochSeconds ?: fuelPrices?.meta?.fetchedAt ?: 0L
    val fuelStale = fuelPrices != null && fuelEntry != null && fuelEntry.isOld(fuelPrices.meta, nowEpochSec)
    val detourText = alongRouteDetourLabel(picked, unit)
    val importantOpening = rememberImportantOpening(picked.result, now)
    val overnightSummary = rememberOvernightSummary(picked.result)
    val statusLine = alongRouteStatusLine(detourText, importantOpening, picked.result.chargerStatus, now?.now?.toEpochMilliseconds())
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()).padding(horizontal = Space.xs, vertical = Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
            Icon(
                picked.result.kind.icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp),
            )
            Text(
                alongRoutePlaceTitle(picked.result),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        if (fuelEntry != null) {
            val priceLine =
                buildAnnotatedString {
                    if (fuelPrices?.isCountryMax == true) {
                        append("At most: ")
                    } else if (fuelPrices?.isCountryList == true) {
                        append(fuelPrices.effectiveListCompanyLabel?.let { "$it list: " } ?: "List: ")
                    }
                    append("${fuelEntry.grade.label}$FACT_SEPARATOR")
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                        append(keepUnitSpaces(fuelEntry.formattedPrice(includeLiterUnit = true)))
                    }
                    if (fuelStale) {
                        withStyle(SpanStyle(color = MaterialTheme.colorScheme.error)) {
                            append(" (Old)")
                        }
                    }
                }
            Text(
                priceLine,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        overnightSummary?.let { OvernightSummaryLine(it) }
        Text(
            statusLine,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(Space.xs))
        Button(
            onClick = onAddStop,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
        ) {
            Text("Add stop")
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
        SearchHintInput(
            value = typed,
            onValueChange = onTypedChange,
            hint = "Search or speak along route",
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions =
                KeyboardActions(
                    onSearch = {
                        hideKeyboard()
                        onSubmit()
                    },
                ),
            modifier = Modifier.weight(1f),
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
private fun rememberImportantOpening(
    result: SearchResult,
    now: PlaceClock?,
): OpeningLine? =
    remember(result.openingHours, now, result.place.point) {
        alongRouteImportantOpeningText(result.openingHours, now, result.place.point)
    }

@Composable
private fun alongRouteStatusLine(
    detourText: String,
    importantOpening: OpeningLine?,
    chargerStatus: LiveChargerStatus?,
    nowMillis: Long?,
): AnnotatedString {
    val statusOld = chargerStatus != null && nowMillis != null && chargerStatus.isOld(nowMillis)
    val openColor = successColor
    val errorColor = MaterialTheme.colorScheme.error
    return buildAnnotatedString {
        append(detourText)
        if (importantOpening != null) {
            append(FACT_SEPARATOR)
            withStyle(SpanStyle(color = if (importantOpening.open) openColor else errorColor)) {
                append(keepFactSeparators(importantOpening.text))
            }
        }
        if (chargerStatus != null) {
            append(FACT_SEPARATOR)
            withStyle(SpanStyle(color = if (chargerStatus.hasAvailable) openColor else errorColor)) {
                append(chargerStatus.availabilitySummaryText())
            }
            if (statusOld) {
                append(FACT_SEPARATOR)
                withStyle(SpanStyle(color = errorColor)) { append("Old") }
            }
        }
    }
}

@Composable
private fun AlongRouteResultRow(
    item: AlongRoutePlace,
    now: PlaceClock?,
    preferredFuelGrade: FuelGrade? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val unit = currentDistanceUnit
    val title = remember(item.result) { alongRoutePlaceTitle(item.result) }
    val rowFuelPrices = item.fuelPrices ?: item.result.fuelPrices
    val fuelEntry = alongRouteFuelEntry(item, preferredFuelGrade)
    val nowEpochSec = now?.now?.epochSeconds ?: rowFuelPrices?.meta?.fetchedAt ?: 0L
    val fuelStale = rowFuelPrices != null && fuelEntry != null && fuelEntry.isOld(rowFuelPrices.meta, nowEpochSec)
    val detourText = alongRouteDetourLabel(item, unit)
    val importantOpening = rememberImportantOpening(item.result, now)
    val overnightSummary = rememberOvernightSummary(item.result)
    val secondaryLine = alongRouteStatusLine(detourText, importantOpening, item.result.chargerStatus, now?.now?.toEpochMilliseconds())
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = TouchTarget)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = Space.xs, vertical = Space.xs)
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
                        title,
                        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                action =
                    fuelEntry?.let { entry ->
                        {
                            val priceText =
                                buildAnnotatedString {
                                    if (rowFuelPrices?.isCountryMax == true) {
                                        append("At most: ")
                                    } else if (rowFuelPrices?.isCountryList == true) {
                                        append(rowFuelPrices.effectiveListCompanyLabel?.let { "$it list: " } ?: "List: ")
                                    }
                                    if (preferredFuelGrade == null || entry.grade != preferredFuelGrade) {
                                        append("${entry.grade.label} ")
                                    }
                                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                                        append(keepUnitSpaces(entry.formattedPrice(includeLiterUnit = false)))
                                    }
                                    if (fuelStale) {
                                        withStyle(SpanStyle(color = MaterialTheme.colorScheme.error)) {
                                            append(" (Old)")
                                        }
                                    }
                                }
                            Text(
                                priceText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(start = Space.sm),
                            )
                        }
                    },
                modifier = Modifier.fillMaxWidth(),
            )
            if (overnightSummary != null) {
                OvernightSummaryLine(overnightSummary)
            }
            Text(
                secondaryLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
