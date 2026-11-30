package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.StyleLoadState

/**
 * Draws the base map's points of interest sooner ([poiDensityEdits]) each time a style is in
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
        val specs =
            style.layers
                .filter { it.type == "symbol" && it.sourceLayer == OMT_POI_LAYER }
                .map { layer ->
                    PoiLayerSpec(
                        id = layer.id,
                        type = layer.type,
                        sourceLayer = layer.sourceLayer,
                        minZoom = (layer.getProperty("minzoom") as? JsonPrimitive)?.doubleOrNull,
                        filter = layer.getProperty("filter"),
                        iconSize = layer.getProperty("icon-size"),
                    )
                }
        for (edit in poiDensityEdits(specs)) {
            // Null once the style changed under the read: the next style is edited when it is ready.
            val layer = style.layers[edit.id]?.asMutable ?: continue
            layer.setRootProperty("filter", edit.filter)
            layer.setRootProperty("minzoom", JsonPrimitive(edit.minZoom))
            for ((name, value) in edit.layout) layer.setLayoutProperty(name, value)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // A style changing under the read: it keeps its own zooms, the next one is edited when ready.
    }
}
