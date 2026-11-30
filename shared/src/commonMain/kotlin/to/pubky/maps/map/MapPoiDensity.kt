package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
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
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.StyleLoadState
import org.maplibre.compose.sources.VectorSource
import org.maplibre.compose.sources.getBaseSource

/**
 * Draws the base map's points of interest from lower zooms ([poiDensityEdits], [shortbreadPoiEdits]) each time a style is in
 * place: the edits last as long as that style, so the other theme or the next server of the list
 * gets its own. A style the edits do not fit (another schema, a filter the map cannot read) is left
 * as it is.
 */
@Composable
internal fun DensePois(mapState: MapState) {
    LaunchedEffect(mapState) {
        snapshotFlow { (mapState.style.loadState is StyleLoadState.Ready) to mapState.style.baseStyle }
            .collectLatest { (ready, _) -> if (ready) mapState.drawPoisSooner() }
    }
}

private suspend fun MapState.drawPoisSooner() {
    try {
        // The handles of this style: one of a style replaced meanwhile writes nothing.
        val layers =
            style.layers
                .filter { it.type == "symbol" && (it.sourceLayer == OMT_POI_LAYER || it.sourceLayer == SHORTBREAD_POI_LAYER) }
                .associateBy { it.id }
        val specs =
            layers.values.map { layer ->
                PoiLayerSpec(
                    id = layer.id,
                    type = layer.type,
                    sourceLayer = layer.sourceLayer,
                    minZoom = (layer.getProperty("minzoom") as? JsonPrimitive)?.doubleOrNull,
                    filter = layer.getProperty("filter"),
                    iconSize = layer.getProperty("icon-size"),
                )
            }
        for (edit in poiDensityEdits(specs) + shortbreadPoiEdits(specs)) {
            val layer = layers[edit.id]?.asMutable ?: continue
            layer.setRootProperty("filter", edit.filter)
            layer.setRootProperty("minzoom", JsonPrimitive(edit.minZoom))
            for ((name, value) in edit.layout) layer.setLayoutProperty(name, value)
            for ((name, value) in edit.paint) layer.setPaintProperty(name, value)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // A style changing under the read: it keeps its own zooms, the next one is edited when ready.
    }
}

/** The names of the points of interest the map adds ([AddedBasePois]): Liberty's grey and blue on a light map, lighter ones on a dark one. */
private val AddedPoiName = Color(0xFF666666)
private val AddedPoiNameDark = Color(0xFF9E9E9E)
private val AddedStationName = Color(0xFF2E5A80)
private val AddedStationNameDark = Color(0xFF8AB4D8)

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
) {
    val added = base.addedPois ?: return
    // Keyed: another style has its road names in another layer.
    key(added) {
        // Null when the style has no such source (it changed under the read).
        val source = getBaseSource(added.source) as? VectorSource
        val under = added.under
        if (source != null && under != null) {
            Anchor.Below(under) { AddedPoiLayers(source, base.font, dark) }
        } else if (source != null) {
            AddedPoiLayers(source, base.font, dark)
        }
    }
}

@Composable
private fun AddedPoiLayers(
    source: VectorSource,
    font: List<String>?,
    dark: Boolean,
) {
    for (layer in addedPoiLayers) {
        val nameColor =
            when {
                layer.beside && dark -> AddedStationNameDark
                layer.beside -> AddedStationName
                dark -> AddedPoiNameDark
                else -> AddedPoiName
            }
        SymbolLayer(
            id = layer.id,
            source = source,
            sourceLayer = OMT_POI_LAYER,
            minZoom = layer.minZoom.toFloat(),
            filter = expressionOf(layer.filter),
            sortKey = expressionOf(layer.sortKey),
            iconImage = image(expressionOf<StringValue>(layer.iconImage)),
            iconSize = expressionOf(layer.iconSize),
            textField = format(span(if (font != null) expressionOf<StringValue>(layer.textField) else const(""))),
            // Asked of the glyph server only for a name to draw.
            textFont = const(font ?: listOf("Noto Sans Regular")),
            textSize = const(12.sp),
            textMaxWidth = const(9.em),
            textColor = const(nameColor),
            textHaloColor = const(if (dark) Color(0xFF0C0C0C) else Color.White),
            textHaloWidth = const(1.dp),
            textHaloBlur = const(0.5.dp),
            textAnchor = const(if (layer.beside) SymbolAnchor.Left else SymbolAnchor.Top),
            textOffset = if (layer.beside) textOffset(0.9.em, 0.em) else textOffset(0.em, 0.6.em),
            // A name with no room leaves its icon on the map, as on the light map ([poiDensityEdits]);
            // a station shows both or neither, as Liberty's `poi_transit`.
            textOptional = const(!layer.beside),
        )
    }
}
