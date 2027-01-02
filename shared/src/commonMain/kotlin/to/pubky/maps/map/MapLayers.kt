package to.pubky.maps.map

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapDetailSection
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapTheme
import to.pubky.maps.config.MapType
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.MapSheet
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.NoteWithAction
import to.pubky.maps.ui.PanelSheetMaxWidth
import to.pubky.maps.ui.SheetHeights
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.Space

/**
 * The Layers panel as plain state, for screenshots: the map type and details the user chose
 * ([choice], which also says whether layers that need a connection can be drawn now), the layers
 * switched on whose servers did not answer, and the open [activeTheme] if any.
 */
data class MapLayersUi(
    val choice: MapLayerChoice,
    val onMapTypeChange: (MapType) -> Unit = {},
    val onDetailChange: (MapDetail, Boolean) -> Unit = { _, _ -> },
    /** Live status per enabled detail; non-drawn states show a short label on that detail's tile. */
    val statuses: Map<MapDetail, MapDetailStatus> = emptyMap(),
    /** The names of the layers switched on that no server of their list answered for, in the panel's order. */
    val unreachable: List<String> = emptyList(),
    /** Asks the servers of [unreachable] again. */
    val onRetry: () -> Unit = {},
    /**
     * The Bitcoin layer is shown with none of its places on the phone and no connection to fetch them:
     * its toggle stays usable (the places on the phone are drawn offline), so one line says why the map shows none.
     */
    val bitcoinNeedsList: Boolean = false,
    /** Whether Settings → My vehicle sets an emission class or electric/hydrogen fuel (gates [MapDetail.EmissionZones] in the panel). */
    val hasEmissionClass: Boolean = false,
    /** Currently open theme on the map, if any. */
    val activeTheme: MapTheme? = null,
    /** Opens a theme from the panel's **Themes** section. */
    val onOpenTheme: (MapTheme) -> Unit = {},
)

/** Whether the **Emission zones** layer toggle should appear in the Layers panel for [vehicle]. */
internal fun showsEmissionZonesToggle(vehicle: to.pubky.maps.config.VehicleProfile): Boolean =
    vehicle.isElectricOrHydrogen() || vehicle.hasEmissionDetails()

/**
 * The map's layers: a panel at the bottom over half the screen, with no shade, so what a switch does
 * shows on the map above it, and the map moves while it is open (a drag up or a scroll shows the rest;
 * a drag down, Back or TalkBack's Close on its handle closes it). **Map type** as three little maps
 * (one picked), **On the map**, and **Highlight places** as toggles, one per [MapDetail], so a new
 * layer needs no work here. What needs a connection is greyed out while there is none or Offline mode
 * is on, with one line why. See [MapPanel].
 */
@Composable
internal fun MapLayersPanel(
    visible: Boolean,
    ui: MapLayersUi,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    /** The map's snackbars, drawn above the panel while it is open so they stay in sight and in TalkBack's reach. */
    snackbars: @Composable () -> Unit = {},
) {
    MapPanel(
        visible = visible,
        title = MAP_LAYERS_TITLE,
        onClose = onClose,
        modifier = modifier,
        keepsMapInSight = true,
        snackbars = snackbars,
    ) {
        if (!ui.choice.usable) {
            Text(
                NEEDS_CONNECTION_LINE,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.xl, vertical = Space.sm),
            )
        }
        SectionTitle("Map type")
        MapTypeRow(ui.choice, ui.onMapTypeChange)
        var keepEmissionZonesWhileOpen by remember { mutableStateOf(false) }
        var wasVisible by remember { mutableStateOf(false) }
        if (visible != wasVisible) {
            if (visible) {
                keepEmissionZonesWhileOpen = MapDetail.EmissionZones in ui.choice.details
            }
            wasVisible = visible
        }
        val onTheMapDetails = MapDetail.entries.filter { it.section == MapDetailSection.OnTheMap && it.inLayersPanel }
        val highlightDetails =
            MapDetail.entries.filter {
                it.section == MapDetailSection.HighlightPlaces &&
                    it.inLayersPanel &&
                    (it != MapDetail.EmissionZones || ui.hasEmissionClass || it in ui.choice.details || keepEmissionZonesWhileOpen)
            }
        SectionTitle(MapDetailSection.OnTheMap.title)
        DetailGrid(onTheMapDetails, ui.choice, ui.statuses, ui.onDetailChange)
        SectionTitle(MapDetailSection.HighlightPlaces.title)
        DetailGrid(highlightDetails, ui.choice, ui.statuses, ui.onDetailChange)
        SectionTitle("Themes")
        ThemeGrid(MapTheme.entries, ui.activeTheme, ui.choice, ui.statuses, ui.onOpenTheme)
        if (ui.bitcoinNeedsList) {
            Text(
                BITCOIN_NEEDS_LIST_LINE,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.xl, vertical = Space.sm).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (MapDetail.Foraging in ui.choice.shownDetails) {
            Text(
                FORAGING_LAYER_NOTE,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.xl, vertical = Space.sm),
            )
        }
        if (ui.unreachable.isNotEmpty()) UnreachableLine(ui.unreachable, ui.onRetry)
        Spacer(Modifier.height(Space.lg))
    }
}

/** The title of the Layers panel, and the Layers button's label. */
internal const val MAP_LAYERS_TITLE = "Map layers"

/** Why a layer is greyed out: the one line over the map types while there is no connection or Offline mode is on. */
internal const val NEEDS_CONNECTION_LINE = "Greyed-out layers need a connection."

/** What TalkBack says for a greyed-out layer: its kept choice ("On", "Selected"), and why it is greyed out. */
internal fun needsConnectionState(choice: String): String = "$choice, needs a connection"

/** "Can't reach street-level photos", or several names joined ("the terrain map and the hiking layer"): one line for every layer no server answered for. */
internal fun cantReachLine(names: List<String>): String {
    val joined = if (names.size <= 1) names.joinToString() else names.dropLast(1).joinToString(", ") + " and " + names.last()
    return "Can't reach $joined"
}

/** Why the map shows no Bitcoin places while the layer is on: see [MapLayersUi.bitcoinNeedsList]. */
internal const val BITCOIN_NEEDS_LIST_LINE = "The Bitcoin layer needs a connection once to get its places."

/** Shown in the Layers panel while Nature's foraging forecast is pinned to the map. */
const val FORAGING_LAYER_NOTE = "Foraging: weather and season forecast, not a guarantee. Check local picking rules."

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(start = Space.xl, end = Space.xl, top = Space.lg, bottom = Space.md).semantics { heading() },
    )
}

/** The map types side by side (3 columns when every word fits, else 2, else 1 horizontal row), one picked: TalkBack reads each as a radio button. */
@Composable
private fun MapTypeRow(
    choice: MapLayerChoice,
    onPick: (MapType) -> Unit,
) {
    val labelStyle = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    val maxWordPx = remember(measurer, labelStyle) { longestWordPx(MapType.entries.map { it.title }, labelStyle, measurer) }
    AdaptiveTileGrid(
        items = MapType.entries,
        maxColumnsFor = { _, _ -> MapType.entries.size },
        maxWordPx = maxWordPx,
        horizontalReservedPx = with(LocalDensity.current) { (DETAIL_ICON_BOX * PREVIEW_ASPECT + Space.md + Space.xs * 2).roundToPx() },
        modifier = Modifier.padding(horizontal = Space.xl).selectableGroup(),
        itemHorizontalPadding = Space.xs,
    ) { type, horizontal, compactVertical, itemModifier ->
        MapTypeTile(
            type = type,
            picked = type == choice.type,
            available = choice.available(type),
            onPick = { onPick(type) },
            modifier = itemModifier,
            horizontal = horizontal,
            compactPreview = compactVertical,
        )
    }
}

@Composable
private fun MapTypeTile(
    type: MapType,
    picked: Boolean,
    available: Boolean,
    onPick: () -> Unit,
    modifier: Modifier = Modifier,
    horizontal: Boolean = false,
    compactPreview: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    // Read while drawing, so a pick's frame animates without composing the little map again.
    val ring = animateColorAsState(if (picked) colors.primary else colors.outlineVariant, Motion.effects(), label = "ring")
    val ringWidth = animateDpAsState(if (picked) 2.dp else 1.dp, Motion.spatialFast(), label = "ringWidth")
    val shape = MaterialTheme.shapes.medium
    val frame =
        remember(ring, ringWidth, shape) {
            Modifier.drawWithContent {
                drawContent()
                // Twice the width, half of it cut off by the clip: the frame lies inside the tile's edge.
                drawOutline(shape.createOutline(size, layoutDirection, this), ring.value, style = Stroke(ringWidth.value.toPx() * 2))
            }
        }
    val label by animateColorAsState(if (picked) colors.primary else colors.onSurface, Motion.effects(), label = "label")
    val tileModifier =
        modifier
            .clip(MaterialTheme.shapes.large)
            .selectable(selected = picked, enabled = available, role = Role.RadioButton, onClick = onPick)
            .semantics { if (!available) stateDescription = needsConnectionState(if (picked) "Selected" else "Not selected") }
            .alpha(if (available) 1f else DISABLED_ALPHA)
            .padding(Space.xs)
    if (horizontal) {
        Row(tileModifier, verticalAlignment = Alignment.CenterVertically) {
            MapTypePreview(
                type,
                Modifier
                    .size(width = DETAIL_ICON_BOX * PREVIEW_ASPECT, height = DETAIL_ICON_BOX)
                    .clip(shape)
                    .then(frame),
            )
            Text(
                type.title,
                style = MaterialTheme.typography.labelLarge,
                color = label,
                modifier = Modifier.weight(1f).padding(start = Space.md),
            )
        }
    } else {
        Column(tileModifier, horizontalAlignment = Alignment.CenterHorizontally) {
            val previewModifier =
                if (compactPreview) {
                    Modifier.size(width = DETAIL_ICON_BOX * PREVIEW_ASPECT, height = DETAIL_ICON_BOX)
                } else {
                    Modifier.fillMaxWidth().aspectRatio(PREVIEW_ASPECT)
                }
            MapTypePreview(
                type,
                previewModifier
                    .clip(shape)
                    .then(frame),
            )
            Text(
                type.title,
                style = MaterialTheme.typography.labelLarge,
                color = label,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = Space.sm),
            )
        }
    }
}

/** Width in pixels of the widest whitespace-separated word across [texts] at [style]. */
private fun longestWordPx(
    texts: List<String>,
    style: TextStyle,
    measurer: TextMeasurer,
): Int {
    var widest = 0
    for (text in texts) {
        for (word in text.trim().split(WORD_SPLIT)) {
            if (word.isEmpty()) continue
            val width = measurer.measure(word, style, maxLines = 1, softWrap = false, constraints = Constraints()).size.width
            if (width > widest) widest = width
        }
    }
    return widest
}

private val WORD_SPLIT = Regex("\\s+")

/**
 * Lays out [items] in weighted rows of up to [maxColumnsFor] columns, shrinking the column count so
 * [maxWordPx] never breaks mid-word; when 2 columns are still too narrow, switches to 1 horizontal row
 * if the text beside the icon/preview fits [maxWordPx], else 1 vertical column across the full width.
 */
@Composable
private fun <T> AdaptiveTileGrid(
    items: List<T>,
    maxColumnsFor: (availableWidth: Dp, fontScale: Float) -> Int,
    maxWordPx: Int,
    horizontalReservedPx: Int,
    modifier: Modifier = Modifier,
    itemHorizontalPadding: Dp = 0.dp,
    tileContent: @Composable (item: T, horizontal: Boolean, compactVertical: Boolean, itemModifier: Modifier) -> Unit,
) {
    val density = LocalDensity.current
    BoxWithConstraints(modifier.widthIn(max = LAYER_ROWS_MAX_WIDTH).fillMaxWidth()) {
        val gapPx = with(density) { Space.md.roundToPx() }
        val innerPadPx = with(density) { itemHorizontalPadding.roundToPx() } * 2
        val maxCols = maxColumnsFor(maxWidth, density.fontScale).coerceAtLeast(1)
        val columns =
            (maxCols downTo 2).firstOrNull { cols ->
                val textWidthPx = ((constraints.maxWidth - gapPx * (cols - 1)) / cols) - innerPadPx
                maxWordPx <= textWidthPx
            } ?: 1
        if (columns == 1) {
            val horizontal = maxWordPx <= constraints.maxWidth - horizontalReservedPx
            Column(verticalArrangement = Arrangement.spacedBy(if (horizontal) Space.xs else Space.md)) {
                for (item in items) {
                    tileContent(item, horizontal, !horizontal, Modifier.fillMaxWidth())
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
                for (row in items.chunked(columns)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(Space.md),
                    ) {
                        for (item in row) {
                            tileContent(item, false, false, Modifier.weight(1f))
                        }
                        repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
}

/** How many detail tiles fit side-by-side inside [availableWidth] at [fontScale]. */
internal fun detailGridColumns(
    availableWidth: Dp,
    fontScale: Float,
): Int {
    val least = DETAIL_TILE_WIDTH * fontScale.coerceIn(1f, 2f)
    return ((availableWidth + Space.md) / (least + Space.md)).toInt().coerceIn(2, 4)
}

/** The map details as toggles, in weighted rows so pixel rounding never wraps a tile off its row (or 1 column when narrow at large fonts): TalkBack reads each as a switch. */
@Composable
private fun DetailGrid(
    details: List<MapDetail>,
    choice: MapLayerChoice,
    statuses: Map<MapDetail, MapDetailStatus>,
    onChange: (MapDetail, Boolean) -> Unit,
) {
    val labelStyle = MaterialTheme.typography.labelMedium
    val statusStyle = MaterialTheme.typography.labelSmall
    val measurer = rememberTextMeasurer()
    val statusKey = details.map { if (it in choice.details && choice.available(it)) statuses[it]?.let(::tileStatusLabel) else null }
    val maxWordPx =
        remember(measurer, details, statusKey, labelStyle, statusStyle) {
            maxOf(
                longestWordPx(details.map { it.title }, labelStyle, measurer),
                longestWordPx(statusKey.filterNotNull(), statusStyle, measurer),
            )
        }
    AdaptiveTileGrid(
        items = details,
        maxColumnsFor = ::detailGridColumns,
        maxWordPx = maxWordPx,
        horizontalReservedPx = with(LocalDensity.current) { (DETAIL_ICON_BOX + Space.md).roundToPx() },
        modifier = Modifier.padding(horizontal = Space.xl),
    ) { detail, horizontal, _, itemModifier ->
        DetailToggle(
            detail = detail,
            on = detail in choice.details,
            available = choice.available(detail),
            status = statuses[detail],
            onChange = { onChange(detail, it) },
            modifier = itemModifier,
            horizontal = horizontal,
        )
    }
}

/** Theme tiles in **Themes**, using the same grid geometry as [DetailGrid]. */
@Composable
private fun ThemeGrid(
    themes: List<MapTheme>,
    activeTheme: MapTheme?,
    choice: MapLayerChoice,
    statuses: Map<MapDetail, MapDetailStatus>,
    onOpen: (MapTheme) -> Unit,
) {
    val labelStyle = MaterialTheme.typography.labelMedium
    val statusStyle = MaterialTheme.typography.labelSmall
    val measurer = rememberTextMeasurer()
    val statusLabels =
        themes.map { theme ->
            themeStatusLabel(theme, activeTheme, choice, statuses)
        }
    val maxWordPx =
        remember(measurer, themes, statusLabels, labelStyle, statusStyle) {
            maxOf(
                longestWordPx(themes.map { it.title }, labelStyle, measurer),
                longestWordPx(statusLabels.filterNotNull(), statusStyle, measurer),
            )
        }
    AdaptiveTileGrid(
        items = themes,
        maxColumnsFor = ::detailGridColumns,
        maxWordPx = maxWordPx,
        horizontalReservedPx = with(LocalDensity.current) { (DETAIL_ICON_BOX + Space.md).roundToPx() },
        modifier = Modifier.padding(horizontal = Space.xl),
    ) { theme, horizontal, _, itemModifier ->
        val active = theme == activeTheme
        val pinned = theme.pinnedDetail in choice.details
        val status = if (pinned && choice.available(theme.pinnedDetail)) statuses[theme.pinnedDetail] else null
        val statusLabel = themeStatusLabel(theme, activeTheme, choice, statuses)
        val look = theme.pinnedDetail.look
        LayerTileContent(
            title = theme.title,
            icon = look.icon,
            activeColor = look.color,
            filled = active || pinned,
            highlighted = active || pinned,
            available = true,
            statusLabel = statusLabel,
            isUnreachable = !active && pinned && status == MapDetailStatus.Unreachable,
            horizontal = horizontal,
            modifier =
                itemModifier
                    .clip(MaterialTheme.shapes.large)
                    .clickable(role = Role.Button, onClick = { onOpen(theme) })
                    .semantics { if (statusLabel != null) stateDescription = statusLabel }
                    .padding(vertical = Space.xs),
        )
    }
}

private fun themeStatusLabel(
    theme: MapTheme,
    activeTheme: MapTheme?,
    choice: MapLayerChoice,
    statuses: Map<MapDetail, MapDetailStatus>,
): String? {
    if (theme == activeTheme) return "Open"
    if (theme.pinnedDetail !in choice.details) return null
    if (!choice.available(theme.pinnedDetail)) return "Needs connection"
    return statuses[theme.pinnedDetail]?.let(::tileStatusLabel) ?: "Pinned"
}

@Composable
private fun DetailToggle(
    detail: MapDetail,
    on: Boolean,
    available: Boolean,
    status: MapDetailStatus?,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    horizontal: Boolean = false,
) {
    val look = detail.look
    val statusLabel = if (on && available) status?.let(::tileStatusLabel) else null
    val statusDescription =
        if (on && available && status != null && status != MapDetailStatus.Drawn && status != MapDetailStatus.Offline) {
            layerStatusMessage(detail, status)?.let { message ->
                val spoken =
                    if (message.startsWith("Bitcoin ") || message.startsWith("Pubky ")) {
                        message
                    } else {
                        message.replaceFirstChar(Char::lowercaseChar)
                    }
                "On, $spoken"
            }
        } else {
            null
        }
    LayerTileContent(
        title = detail.title,
        icon = look.icon,
        activeColor = look.color,
        filled = on,
        highlighted = on,
        available = available,
        statusLabel = statusLabel,
        isUnreachable = status == MapDetailStatus.Unreachable,
        horizontal = horizontal,
        modifier =
            modifier
                .clip(MaterialTheme.shapes.large)
                .toggleable(value = on, enabled = available, role = Role.Switch, onValueChange = onChange)
                .semantics {
                    if (!available) {
                        stateDescription = needsConnectionState(if (on) "On" else "Off")
                    } else if (statusDescription != null) {
                        stateDescription = statusDescription
                    }
                }.alpha(if (available) 1f else DISABLED_ALPHA)
                .padding(vertical = Space.xs),
    )
}

@Composable
private fun LayerTileContent(
    title: String,
    icon: ImageVector,
    activeColor: Color,
    filled: Boolean,
    highlighted: Boolean,
    available: Boolean,
    statusLabel: String?,
    isUnreachable: Boolean,
    horizontal: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val fill by animateColorAsState(if (filled) activeColor else colors.surfaceContainerHighest, Motion.effects(), label = "fill")
    val ring by animateColorAsState(if (highlighted) colors.primary else Color.Transparent, Motion.effects(), label = "ring")
    val label by animateColorAsState(if (highlighted) colors.primary else colors.onSurface, Motion.effects(), label = "label")
    val iconBox: @Composable () -> Unit = {
        Box(
            Modifier
                .size(DETAIL_ICON_BOX)
                .border(2.dp, ring, MaterialTheme.shapes.large)
                .padding(Space.xs)
                .background(fill, MaterialTheme.shapes.medium),
            contentAlignment = Alignment.Center,
        ) {
            // The icon turns white on the layer's colour, scaling in from 0.8 as a value that changes in place.
            AnimatedContent(
                targetState = filled,
                transitionSpec = {
                    (scaleIn(Motion.spatialFast(), initialScale = 0.8f) + fadeIn(Motion.effects())) togetherWith
                        fadeOut(Motion.effectsFast())
                },
                label = "detailIcon",
            ) { shown ->
                Icon(
                    icon,
                    contentDescription = null,
                    tint = if (shown) Color.White else colors.onSurfaceVariant,
                    modifier = Modifier.size(24.dp),
                )
            }
        }
    }
    if (horizontal) {
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            iconBox()
            Column(Modifier.weight(1f).padding(start = Space.md)) {
                DetailLabels(
                    title = title,
                    statusLabel = statusLabel,
                    labelColor = label,
                    isUnreachable = isUnreachable && available,
                    textAlign = TextAlign.Unspecified,
                    titleModifier = Modifier,
                )
            }
        }
    } else {
        Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
            iconBox()
            DetailLabels(
                title = title,
                statusLabel = statusLabel,
                labelColor = label,
                isUnreachable = isUnreachable && available,
                textAlign = TextAlign.Center,
                titleModifier = Modifier.padding(top = Space.xs),
            )
        }
    }
}

@Composable
private fun DetailLabels(
    title: String,
    statusLabel: String?,
    labelColor: Color,
    isUnreachable: Boolean,
    textAlign: TextAlign,
    titleModifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Text(
        title,
        style = MaterialTheme.typography.labelMedium,
        color = labelColor,
        textAlign = textAlign,
        modifier = titleModifier,
    )
    if (statusLabel != null) {
        Text(
            statusLabel,
            style = MaterialTheme.typography.labelSmall,
            color = if (isUnreachable) colors.error else colors.onSurfaceVariant,
            textAlign = textAlign,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

/**
 * One line for every layer that is on but whose servers did not answer, with Try again beside the
 * text when both fit on one line, else under it at the end ([NoteWithAction]).
 */
@Composable
private fun UnreachableLine(
    names: List<String>,
    onRetry: () -> Unit,
) {
    NoteWithAction(
        note = {
            Text(
                cantReachLine(names),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier =
                    Modifier
                        .padding(end = Space.md)
                        .semantics { liveRegion = LiveRegionMode.Polite },
            )
        },
        action = { TextButton(onClick = onRetry) { Text("Try again") } },
        modifier = Modifier.fillMaxWidth().padding(start = Space.xl, end = Space.md, top = Space.sm),
    )
}

/** How a map detail looks in the panel: its icon, and the colour its toggle takes while on. */
internal data class DetailLook(
    val icon: ImageVector,
    val color: Color,
)

internal val MapDetail.look: DetailLook
    get() =
        when (this) {
            MapDetail.PubkyPlaces -> DetailLook(AppIcons.Place, MapColors.PubkyPlace)
            MapDetail.Bookmarks -> DetailLook(AppIcons.Bookmark, MapColors.Bookmark)
            MapDetail.StreetPhotos -> DetailLook(AppIcons.StreetView, MapColors.StreetPhoto)
            MapDetail.Transit -> DetailLook(AppIcons.Train, MapColors.TransitLayer)
            MapDetail.Cycling -> DetailLook(AppIcons.Bike, MapColors.CyclingLayer)
            MapDetail.Hiking -> DetailLook(AppIcons.Hiking, MapColors.HikingLayer)
            MapDetail.Bitcoin -> DetailLook(AppIcons.Bitcoin, MapColors.Bitcoin)
            MapDetail.Outdoor -> DetailLook(AppIcons.WaterDrop, MapColors.OutdoorLayer)
            MapDetail.Wheelchair -> DetailLook(AppIcons.Accessible, MapColors.WheelchairLayer)
            MapDetail.Vegan -> DetailLook(AppIcons.Eco, MapColors.VeganLayer)
            MapDetail.Motorhomes -> DetailLook(AppIcons.RvHookup, MapColors.MotorhomesLayer)
            MapDetail.EmissionZones -> DetailLook(AppIcons.Shield, MapColors.EmissionZonesLayer)
            MapDetail.Foraging -> DetailLook(AppIcons.Forest, MapColors.ForagingLayer)
        }

/**
 * A little map of [type], drawn by the app: streets and a river for Default, shaded hills for
 * Terrain, fields and forest for Satellite. A picture: TalkBack reads the tile's name instead.
 */
@Composable
private fun MapTypePreview(
    type: MapType,
    modifier: Modifier = Modifier,
) {
    // Drawn from a cache: the river's path is made once per size, not per frame.
    Spacer(
        modifier.drawWithCache {
            val w = size.width
            val h = size.height
            val river =
                Path().apply {
                    moveTo(0f, h * 0.72f)
                    cubicTo(w * 0.3f, h * 0.55f, w * 0.55f, h * 0.95f, w, h * 0.78f)
                }
            onDrawBehind { drawPreview(type, river) }
        },
    )
}

private fun DrawScope.drawPreview(
    type: MapType,
    river: Path,
) {
    val w = size.width
    val h = size.height
    when (type) {
        MapType.Default -> {
            drawRect(MapColors.PreviewLand)
            drawOval(MapColors.PreviewPark, topLeft = Offset(w * 0.55f, h * 0.08f), size = Size(w * 0.38f, h * 0.36f))
            drawPath(river, MapColors.PreviewWater, style = Stroke(width = h * 0.12f))
            drawLine(MapColors.PreviewRoad, Offset(w * 0.18f, 0f), Offset(w * 0.42f, h), strokeWidth = h * 0.06f)
            drawLine(MapColors.PreviewRoad, Offset(0f, h * 0.32f), Offset(w, h * 0.5f), strokeWidth = h * 0.06f)
            drawLine(MapColors.PreviewRoadMajor, Offset(w * 0.7f, 0f), Offset(w * 0.6f, h), strokeWidth = h * 0.08f)
        }

        MapType.Terrain -> {
            drawRect(MapColors.PreviewHillLight)
            drawOval(MapColors.PreviewHillMid, topLeft = Offset(-w * 0.1f, h * 0.35f), size = Size(w * 0.75f, h * 0.9f))
            drawOval(MapColors.PreviewHillDark, topLeft = Offset(w * 0.08f, h * 0.55f), size = Size(w * 0.4f, h * 0.6f))
            drawOval(MapColors.PreviewHillMid, topLeft = Offset(w * 0.5f, -h * 0.25f), size = Size(w * 0.6f, h * 0.75f))
            drawOval(MapColors.PreviewHillDark, topLeft = Offset(w * 0.68f, -h * 0.1f), size = Size(w * 0.3f, h * 0.42f))
            drawLine(MapColors.PreviewRoad, Offset(0f, h * 0.2f), Offset(w, h * 0.62f), strokeWidth = h * 0.05f)
        }

        MapType.Satellite -> {
            drawRect(MapColors.PreviewFieldDark)
            drawRect(MapColors.PreviewFieldLight, topLeft = Offset(0f, 0f), size = Size(w * 0.45f, h * 0.4f))
            drawRect(MapColors.PreviewBare, topLeft = Offset(w * 0.5f, h * 0.05f), size = Size(w * 0.5f, h * 0.3f))
            drawOval(MapColors.PreviewForest, topLeft = Offset(w * 0.35f, h * 0.45f), size = Size(w * 0.7f, h * 0.7f))
            drawRect(MapColors.PreviewFieldLight, topLeft = Offset(0f, h * 0.5f), size = Size(w * 0.3f, h * 0.5f))
            drawLine(MapColors.PreviewHillLight, Offset(0f, h * 0.44f), Offset(w, h * 0.38f), strokeWidth = h * 0.04f)
        }
    }
}

private const val DISABLED_ALPHA = 0.38f

/** A map type's little map: wider than high, as Google Maps' tiles. */
private const val PREVIEW_ASPECT = 1.3f

/** A detail toggle's square, and the width its name needs at the normal font. */
private val DETAIL_ICON_BOX = 56.dp

/** The map types' row and the details' grid at most: a phone's width, so on a wide panel they line up. */
private val LAYER_ROWS_MAX_WIDTH = 384.dp
private val DETAIL_TILE_WIDTH = 76.dp

/**
 * A sheet of one height at the bottom of the map over a shaded map, with [title]: Map data, the
 * offline panel, the foraging forecast and the list of missing parts, on [MapSheet]. It slides up from the bottom edge with the sheet spring
 * while the shade fades in, as [visible] says, and back down; a drag down, a tap on the shade or Back
 * closes it, and TalkBack's Close on its handle. With [keepsMapInSight] (Layers) there is no shade and
 * the sheet stops at half the screen ([SheetHeights.HalfAndFull]): the map above shows what the panel
 * changes and takes a finger; a drag up or a scroll shows the rest, and the raised stop stays across
 * recreation and content changes until the panel closes. Its width stops at Material's 640 dp for a bottom sheet, so on a
 * tablet it stays a panel in the middle and the map shows on both sides. It reaches at most under the
 * status bar; its rows scroll under the title when they do not fit (a phone in landscape, the largest
 * font). TalkBack announces it by its title, as a pane. [snackbars] ride on its top edge while it is
 * open, in sight and in TalkBack's reach.
 */
@Composable
internal fun MapPanel(
    visible: Boolean,
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    keepsMapInSight: Boolean = false,
    snackbars: @Composable () -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    // Composed while open, and while it slides out after.
    var composed by remember { mutableStateOf(false) }
    var openStop by rememberSaveable { mutableStateOf(SheetStop.Lowest) }
    if (visible) SideEffect { composed = true }
    if (!visible && openStop != SheetStop.Lowest) SideEffect { openStop = SheetStop.Lowest }
    if (!visible && !composed) return
    val currentOnClose by rememberUpdatedState(onClose)
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    MapSheet(
        stop = if (visible) openStop else SheetStop.Hidden,
        onStopChange = { next ->
            if (next == SheetStop.Hidden) {
                openStop = SheetStop.Lowest
                currentOnClose()
            } else {
                openStop = next
            }
        },
        onClosed = { composed = false },
        paneTitle = title,
        topSpace = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + MapControlMargin,
        bottomInset = navBottom,
        modifier = modifier,
        heights = if (keepsMapInSight) SheetHeights.HalfAndFull else SheetHeights.One,
        scrim = !keepsMapInSight,
        maxSheetWidth = PanelSheetMaxWidth,
        snackbars = { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { snackbars() } },
        snackbarSpace = navBottom,
        snackbarsAboveSheet = true,
        header = {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = Space.xl, end = Space.xl, bottom = Space.sm).semantics { heading() },
            )
        },
        body = { Column(content = content) },
    )
}
