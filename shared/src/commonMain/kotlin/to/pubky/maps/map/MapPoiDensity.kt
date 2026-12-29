package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.format
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.span
import org.maplibre.compose.expressions.dsl.textOffset
import org.maplibre.compose.expressions.value.StringValue
import org.maplibre.compose.expressions.value.SymbolAnchor
import org.maplibre.compose.layers.Anchor
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.map.MapEvent
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.StyleLoadState
import org.maplibre.compose.sources.VectorSource
import org.maplibre.compose.sources.getBaseSource
import to.pubky.maps.config.layerMinZoom
import to.pubky.maps.ui.MapColors

/**
 * Draws the base map's points of interest from lower zooms ([poiDensityEdits], [shortbreadPoiEdits]) each time a style is in
 * place: the edits last as long as that style, so the other theme or the next server of the list
 * gets its own. A style the edits do not fit (another schema, a filter the map cannot read) is left
 * as it is. Edits that fail while the style stays in place (the map could not list its layers or
 * write one) are made again when the map next comes to rest ([densePoiEditsOf]), as that style's
 * first read planned them ([PoiEditsOfStyle]).
 */
@Composable
internal fun DensePois(
    mapState: MapState,
    hideTransit: Boolean = false,
) {
    val hideTransitNow by rememberUpdatedState(hideTransit)
    LaunchedEffect(mapState) {
        densePoiEditsOf(
            styles = snapshotFlow { mapState.style.baseStyle.takeIf { mapState.style.loadState is StyleLoadState.Ready } },
            hideTransit = snapshotFlow { hideTransitNow }.distinctUntilChanged(),
            idle = mapState.events.filter { it == MapEvent.Idle }.map { },
        ) { plan, hide -> mapState.drawPoisSooner(plan, hide) }.collect()
    }
}

/**
 * The edits [edit] makes to each style in place ([styles]: the style once it is ready, null while
 * none is), with one [PoiEditsOfStyle] for each style it brings: made at once, and while they fail
 * (null) again each time the map is next [idle] ([eachStyleRead]), until they are made or another
 * style comes. When [hideTransit] changes on the same style, affected layers update immediately.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun densePoiEditsOf(
    styles: Flow<Any?>,
    idle: Flow<Unit>,
    hideTransit: Flow<Boolean> = kotlinx.coroutines.flow.flowOf(false),
    edit: suspend (PoiEditsOfStyle, Boolean) -> Unit?,
): Flow<Unit?> =
    styles.transformLatest { style ->
        if (style == null) {
            emit(null)
            return@transformLatest
        }
        val plan = PoiEditsOfStyle()
        hideTransit.distinctUntilChanged().collectLatest { hide ->
            eachStyleRead(kotlinx.coroutines.flow.flowOf(style), idle) { edit(plan, hide) }.collect { emit(it) }
        }
    }

/** Backward-compatible overload when transit hiding is not varied. */
internal fun densePoiEditsOf(
    styles: Flow<Any?>,
    idle: Flow<Unit>,
    edit: suspend (PoiEditsOfStyle) -> Unit?,
): Flow<Unit?> = densePoiEditsOf(styles, idle) { plan, _ -> edit(plan) }

/** Makes [edits] on the style in place; null when the map could not list or edit its layers. */
private suspend fun MapState.drawPoisSooner(
    edits: PoiEditsOfStyle,
    hideTransit: Boolean = false,
): Unit? =
    try {
        // The handles of this style: one of a style replaced meanwhile writes nothing.
        val layers =
            style.layers
                .filter {
                    it.type == "symbol" &&
                        (
                            it.sourceLayer == OMT_POI_LAYER ||
                                it.sourceLayer == SHORTBREAD_POI_LAYER ||
                                it.sourceLayer == SHORTBREAD_PUBLIC_TRANSPORT_LAYER
                        )
                }.associateBy { it.id }
        edits.make(
            layers,
            spec = { layer ->
                PoiLayerSpec(
                    id = layer.id,
                    type = layer.type,
                    sourceLayer = layer.sourceLayer,
                    minZoom = (layer.getProperty("minzoom") as? JsonPrimitive)?.doubleOrNull,
                    filter = layer.getProperty("filter"),
                    iconSize = layer.getProperty("icon-size"),
                )
            },
            hideTransit = hideTransit,
        ) { layer, edit ->
            val mutable = layer.asMutable ?: return@make
            mutable.setRootProperty("filter", edit.filter)
            mutable.setRootProperty("minzoom", JsonPrimitive(edit.minZoom))
            for ((name, value) in edit.layout) mutable.setLayoutProperty(name, value)
            for ((name, value) in edit.paint) mutable.setPaintProperty(name, value)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // The map could not list or edit the style's layers: made again on its next rest, or for the next style.
        null
    }

/**
 * The base map's points of interest drawn by the map ([addedPoiLayers]) where its style draws none
 * ([PoiBase.addedPois], OpenFreeMap's dark style), in the style's own font ([PoiBase.font]; no
 * names without one), names in grey on its halo: [dark] for a dark map. A tap on one opens its place
 * as on the style's own (they are on OpenMapTiles' `poi` layer).
 */
@Composable
internal fun AddedBasePois(
    base: PoiBase,
    dark: Boolean,
    satellite: Boolean = false,
    hideTransit: Boolean = false,
) {
    val added = base.addedPois ?: return
    // Keyed: another style has its road names in another layer.
    key(added) {
        // Null when the style has no such source (it changed under the read).
        val source = getBaseSource(added.source) as? VectorSource
        val under = added.under
        if (source != null && under != null) {
            Anchor.Below(under) { AddedPoiLayers(source, base.font, dark, satellite, hideTransit) }
        } else if (source != null) {
            AddedPoiLayers(source, base.font, dark, satellite, hideTransit)
        }
    }
}

@Composable
private fun AddedPoiLayers(
    source: VectorSource,
    font: List<String>?,
    dark: Boolean,
    satellite: Boolean,
    hideTransit: Boolean,
) {
    for (layer in addedPoiLayers) {
        val layerFilter =
            if (hideTransit) {
                kotlinx.serialization.json.JsonArray(
                    listOf(kotlinx.serialization.json.JsonPrimitive("all"), layer.filter, notTransitBaseOmt),
                )
            } else {
                layer.filter
            }
        val nameColor =
            when {
                satellite -> MapColors.SatelliteLabel
                layer.beside && dark -> MapColors.StationNameDark
                layer.beside -> MapColors.StationNameLight
                dark -> MapColors.PoiNameDark
                else -> MapColors.PoiNameLight
            }
        val haloColor =
            when {
                satellite -> MapColors.SatelliteLabelHalo
                dark -> MapColors.PoiNameHaloDark
                else -> MapColors.NameHaloLight
            }
        SymbolLayer(
            id = layer.id,
            source = source,
            sourceLayer = OMT_POI_LAYER,
            minZoom = layerMinZoom(layer.minZoom),
            filter = expressionOf(layerFilter),
            sortKey = expressionOf(layer.sortKey),
            iconImage = image(expressionOf<StringValue>(layer.iconImage)),
            iconSize = expressionOf(layer.iconSize),
            // Keep Satellite white labels with a dark halo on SwiftShader (same symbol shader rule
            // as SatelliteOverlay); normal dark mode keeps defaults so base labels stay unchanged.
            iconColor = const(if (satellite) MapColors.SatelliteLabel else Color.Black),
            iconHaloColor = const(if (satellite) MapColors.SatelliteLabelHalo else Color.Transparent),
            iconHaloWidth = const(if (satellite) 1.dp else 0.dp),
            iconHaloBlur = const(if (satellite) 0.5.dp else 0.dp),
            textField = format(span(if (font != null) expressionOf<StringValue>(layer.textField) else const(""))),
            // Asked of the glyph server only for a name to draw.
            textFont = const(font ?: listOf("Noto Sans Regular")),
            textSize = const(12.sp),
            textMaxWidth = const(9.em),
            textColor = const(nameColor),
            textHaloColor = const(haloColor),
            textHaloWidth = const(if (satellite) 1.5.dp else 1.dp),
            textHaloBlur = const(0.5.dp),
            textAnchor = const(if (layer.beside) SymbolAnchor.Left else SymbolAnchor.Top),
            textOffset = if (layer.beside) textOffset(0.9.em, 0.em) else textOffset(0.em, 0.6.em),
            // A name with no room leaves its icon on the map, as on the light map ([poiDensityEdits]);
            // a station shows both or neither, as Liberty's `poi_transit`.
            textOptional = const(!layer.beside),
        )
    }
}
