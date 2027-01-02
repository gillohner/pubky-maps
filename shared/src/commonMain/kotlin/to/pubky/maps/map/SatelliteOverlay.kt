package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import org.maplibre.compose.layers.LayerHandle
import org.maplibre.compose.layers.MutableLayerHandle
import org.maplibre.compose.map.MapEvent
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.StyleLoadState
import org.maplibre.compose.style.BaseStyle

/** Zoom from which small streets (residential, service, track, living street, paths) appear on Satellite. */
internal const val SATELLITE_SMALL_STREET_MIN_ZOOM = 15.0

/** How many tries one layer gets per style pass before [SatelliteOverlaySession] skips it. */
internal const val SATELLITE_EDIT_TRIES = 3

/**
 * A layer of the base style as [satelliteLayerEdits] reads it: its [id], [type], [sourceLayer],
 * [minZoom] (for layers whose zoom rises on Satellite), and whether a street-name layer uses a
 * sprite [hasIconImage] shield (Liberty's highway shields draw black text over a white shield icon).
 */
data class SatelliteLayerSpec(
    val id: String,
    val type: String,
    val sourceLayer: String?,
    val minZoom: Double? = null,
    val hasIconImage: Boolean = false,
)

/**
 * The edits [SatelliteOverlay] applies to one base-style layer when Satellite is active: an optional
 * [minZoom] override, [layout] properties (`visibility`), and [paint] properties.
 */
data class SatelliteLayerEdit(
    val id: String,
    val minZoom: Double? = null,
    val layout: Map<String, JsonElement> = emptyMap(),
    val paint: Map<String, JsonElement> = emptyMap(),
)

/** Whether a layer stays visible over Satellite imagery, is hidden, or is the canvas background. */
private enum class OverlayPresence {
    Background,
    Hidden,
    Visible,
}

private enum class RoadTier {
    Motorway,
    Main,
    Secondary,
    SmallStreet,
    Path,
}

private val APP_LAYER_EXACT_IDS =
    setOf(
        USER_LOCATION_LAYER_ID,
        LINKED_PLACE_LAYER_ID,
        SAVED_PLACES_LAYER_ID,
        BITCOIN_DOTS_LAYER_ID,
        BITCOIN_PLACES_LAYER_ID,
        BITCOIN_CLUSTERS_LAYER_ID,
        BITCOIN_OSM_DOTS_LAYER_ID,
        BITCOIN_OSM_LAYER_ID,
        TRACK_LAYER_ID,
        TRACK_CASING_LAYER_ID,
        TRACK_MARK_LAYER_ID,
        TRACK_WAYPOINTS_LAYER_ID,
        ROUTE_LAYER_ID,
        ROUTE_CASING_LAYER_ID,
        ROUTE_THROUGH_LAYER_ID,
        ROUTE_STEP_LAYER_ID,
        ROUTE_START_LAYER_ID,
        SEARCH_OVERTURE_LAYER_ID,
        SEARCH_SELECTED_LAYER_ID,
        SEARCH_SELECTED_PLAIN_LAYER_ID,
        SEARCH_SELECTED_RING_LAYER_ID,
        HAZARD_LAYER_ID,
    )

private val APP_LAYER_PREFIXES =
    listOf(
        APP_LAYER_PREFIX,
        CATEGORY_LAYER_PREFIX,
        TILE_LAYER_PREFIX,
        SEARCH_RESULTS_LAYER_PREFIX,
        STREET_PHOTOS_LAYER_PREFIX,
        CONDITION_LAYER_PREFIX,
        ROUTE_STOP_LAYER_PREFIX,
        TRANSIT_VECTOR_PREFIX,
    )

/** Whether [id] belongs to an app-composed layer or a style slot placeholder rather than base style content. */
internal fun isAppMapLayer(id: String): Boolean =
    id in APP_LAYER_EXACT_IDS || APP_LAYER_PREFIXES.any { id.startsWith(it) } || id.startsWith("slot-")

private val ROAD_SOURCE_LAYERS = setOf("transportation", "streets")
internal val BOUNDARY_SOURCE_LAYERS = setOf("boundary", "boundaries")
private val STREET_NAME_SOURCE_LAYERS = setOf("transportation_name", "street_labels")
private val HIDDEN_TYPES = setOf("fill", "fill-extrusion", "raster", "hillshade", "heatmap", "color-relief")

/**
 * The id of the first base-style layer (from the bottom up) that stays visible in the Satellite
 * hybrid overlay (roads, borders, labels, POIs), so `layers-satellite` sits above all fills, land
 * cover and buildings and below every visible overlay layer. Null if the style has none.
 */
fun satelliteAnchorOf(layers: List<StyleLayerRef>): String? =
    layers
        .firstOrNull { ref ->
            ref.id.isNotEmpty() &&
                !isAppMapLayer(ref.id) &&
                presenceOf(SatelliteLayerSpec(ref.id, ref.type, ref.sourceLayer)) == OverlayPresence.Visible
        }?.id

/**
 * The Satellite hybrid-overlay edits for every relevant layer of [layers], built purely from each
 * layer's [SatelliteLayerSpec.type], [SatelliteLayerSpec.sourceLayer] and id so OpenMapTiles
 * (Liberty, Dark, region styles) and Shortbread (VersaTiles Colorful, Colorful Dark) produce the same
 * readable overlay in both light and dark themes.
 */
fun satelliteLayerEdits(layers: List<SatelliteLayerSpec>): List<SatelliteLayerEdit> = layers.mapNotNull(::satelliteLayerEditOf)

private fun presenceOf(layer: SatelliteLayerSpec): OverlayPresence =
    when (layer.type) {
        "background" -> {
            OverlayPresence.Background
        }

        in HIDDEN_TYPES -> {
            OverlayPresence.Hidden
        }

        "line" -> {
            when (layer.sourceLayer) {
                in BOUNDARY_SOURCE_LAYERS -> {
                    OverlayPresence.Visible
                }

                in ROAD_SOURCE_LAYERS -> {
                    if (isHiddenTransportLine(layer.id)) OverlayPresence.Hidden else OverlayPresence.Visible
                }

                else -> {
                    OverlayPresence.Hidden
                }
            }
        }

        "symbol" -> {
            if (layer.sourceLayer in ROAD_SOURCE_LAYERS) OverlayPresence.Hidden else OverlayPresence.Visible
        }

        else -> {
            OverlayPresence.Visible
        }
    }

private fun isHiddenTransportLine(id: String): Boolean {
    if ("pier" in id || id.startsWith("airport-") || id.endsWith(":bridge")) return true
    if (isRailId(id) && ("tunnel" in id || "subway" in id)) return true
    return false
}

private fun isRailId(id: String): Boolean = "rail" in id || "subway" in id

private fun satelliteLayerEditOf(layer: SatelliteLayerSpec): SatelliteLayerEdit? {
    if (layer.id.isEmpty() || isAppMapLayer(layer.id)) return null
    return when (presenceOf(layer)) {
        OverlayPresence.Background -> {
            SatelliteLayerEdit(
                id = layer.id,
                paint = mapOf("background-color" to JsonPrimitive(SAT_BG)),
            )
        }

        OverlayPresence.Hidden -> {
            SatelliteLayerEdit(
                id = layer.id,
                layout = mapOf("visibility" to JsonPrimitive("none")),
            )
        }

        OverlayPresence.Visible -> {
            when (layer.type) {
                "line" -> lineEditOf(layer)
                "symbol" -> symbolEditOf(layer)
                else -> null
            }
        }
    }
}

private fun lineEditOf(layer: SatelliteLayerSpec): SatelliteLayerEdit {
    val id = layer.id
    if (layer.sourceLayer in BOUNDARY_SOURCE_LAYERS) {
        val color =
            when {
                id.endsWith(":outline") -> SAT_CASING_MID
                "state" in id || "boundary_3" in id -> SAT_BORDER_MINOR
                else -> SAT_BORDER_MAJOR
            }
        return SatelliteLayerEdit(
            id = id,
            paint = mapOf("line-color" to JsonPrimitive(color), "line-opacity" to JsonPrimitive(1.0)),
        )
    }
    if (isRailId(id)) {
        val color =
            when {
                id.endsWith(":outline") -> SAT_CASING_SUBTLE
                "hatching" in id || "dashline" in id -> SAT_RAIL_DASH
                else -> SAT_RAIL
            }
        val width = if (id.endsWith(":outline")) RAIL_CASING_WIDTH else RAIL_WIDTH
        return SatelliteLayerEdit(
            id = id,
            paint =
                mapOf(
                    "line-color" to JsonPrimitive(color),
                    "line-opacity" to JsonPrimitive(1.0),
                    "line-width" to width,
                ),
        )
    }
    val tier = roadTierOf(id)
    val casing = id.endsWith("_casing") || id.endsWith(":outline")
    val tunnel = id.startsWith("tunnel_") || id.startsWith("tunnel-")
    val minZoom =
        if (tier == RoadTier.SmallStreet || tier == RoadTier.Path) {
            maxOf(layer.minZoom ?: 0.0, SATELLITE_SMALL_STREET_MIN_ZOOM)
        } else {
            null
        }
    val color = roadColor(tier, casing)
    val width = roadWidth(tier, casing)
    val opacity = if (tunnel) SAT_TUNNEL_OPACITY else 1.0
    return SatelliteLayerEdit(
        id = id,
        minZoom = minZoom,
        paint =
            mapOf(
                "line-color" to JsonPrimitive(color),
                "line-opacity" to JsonPrimitive(opacity),
                "line-width" to width,
            ),
    )
}

private fun roadTierOf(id: String): RoadTier =
    when {
        "motorway" in id && "link" !in id -> {
            RoadTier.Motorway
        }

        ("trunk" in id || "primary" in id || "major" in id) && "link" !in id -> {
            RoadTier.Main
        }

        "secondary" in id || "tertiary" in id || "link" in id || "arterial" in id -> {
            RoadTier.Secondary
        }

        "path" in id || "pedestrian" in id || "footway" in id || "steps" in id || "cycleway" in id -> {
            RoadTier.Path
        }

        else -> {
            RoadTier.SmallStreet
        }
    }

private fun roadColor(
    tier: RoadTier,
    casing: Boolean,
): String =
    when (tier) {
        RoadTier.Motorway -> if (casing) SAT_CASING_STRONG else SAT_ROAD_MOTORWAY
        RoadTier.Main -> if (casing) SAT_CASING_MID else SAT_ROAD_MAIN
        RoadTier.Secondary -> if (casing) SAT_CASING_LIGHT else SAT_ROAD_SECONDARY
        RoadTier.SmallStreet -> if (casing) SAT_CASING_SUBTLE else SAT_ROAD_SMALL
        RoadTier.Path -> if (casing) SAT_CASING_SUBTLE else SAT_ROAD_PATH
    }

private fun roadWidth(
    tier: RoadTier,
    casing: Boolean,
): JsonElement =
    when (tier) {
        RoadTier.Motorway -> if (casing) MOTORWAY_CASING_WIDTH else MOTORWAY_WIDTH
        RoadTier.Main -> if (casing) MAIN_CASING_WIDTH else MAIN_WIDTH
        RoadTier.Secondary -> if (casing) SECONDARY_CASING_WIDTH else SECONDARY_WIDTH
        RoadTier.SmallStreet -> if (casing) SMALL_CASING_WIDTH else SMALL_WIDTH
        RoadTier.Path -> if (casing) PATH_CASING_WIDTH else PATH_WIDTH
    }

private fun symbolEditOf(layer: SatelliteLayerSpec): SatelliteLayerEdit? {
    val id = layer.id
    // Liberty's highway shields draw black ref text inside a white shield sprite; keep them readable.
    if (layer.sourceLayer in STREET_NAME_SOURCE_LAYERS && layer.hasIconImage) return null
    val smallStreetLabel =
        layer.sourceLayer in STREET_NAME_SOURCE_LAYERS &&
            listOf("minor", "residential", "livingstreet", "service", "track", "pedestrian", "unclassified", "path")
                .any { it in id }
    val minZoom = if (smallStreetLabel) maxOf(layer.minZoom ?: 0.0, SATELLITE_SMALL_STREET_MIN_ZOOM) else null
    val paint =
        buildMap {
            put("text-color", JsonPrimitive(SAT_LABEL))
            put("text-halo-color", JsonPrimitive(SAT_LABEL_HALO))
            put("text-halo-width", JsonPrimitive(1.5))
            put("text-halo-blur", JsonPrimitive(0.5))
            // Set icon-color and icon-halo-* on every symbol layer, not only SDF POI layers:
            // MapLibre's symbol shader on SwiftShader reads text-color's green channel from
            // icon-color and omits the halo without icon-halo-*; non-SDF sprites ignore them.
            put("icon-color", JsonPrimitive(SAT_LABEL))
            put("icon-halo-color", JsonPrimitive(SAT_LABEL_HALO))
            put("icon-halo-width", JsonPrimitive(1.0))
            put("icon-halo-blur", JsonPrimitive(0.5))
            if (layer.sourceLayer == "public_transport") {
                put("icon-opacity", JsonPrimitive(0.95))
            }
        }
    return SatelliteLayerEdit(id = id, minZoom = minZoom, paint = paint)
}

/** Original property values saved before the first Satellite edit on one layer of a loaded style. */
internal data class SavedLayerValues(
    val minZoom: Double?,
    val layout: Map<String, JsonElement>,
    val paint: Map<String, JsonElement>,
)

/**
 * Applies [satelliteLayerEdits] to a single loaded style and restores every changed property back to
 * its saved original when Satellite turns off. Originals are captured once per layer before the
 * first edit, so repeated toggles or partial-write retries never overwrite the base style's values.
 * A layer that refuses writes [SATELLITE_EDIT_TRIES] times is skipped so retries never spin forever.
 */
internal class SatelliteOverlaySession {
    private var planned: List<SatelliteLayerEdit>? = null
    private val originals = mutableMapOf<String, SavedLayerValues>()
    private val dirty = mutableSetOf<String>()
    private val applied = mutableSetOf<String>()
    private val applyFailed = mutableMapOf<String, Int>()
    private val restoreFailed = mutableMapOf<String, Int>()

    /** Whether any base-style layer currently holds Satellite edits that should be restored when off. */
    fun hasApplied(): Boolean = dirty.isNotEmpty()

    /**
     * Applies all pending Satellite edits to [layers], capturing original property values first via
     * [readProperty] and writing via [write]. Throws on transient failures before [SATELLITE_EDIT_TRIES]
     * so the caller retries on the next map rest; returns true once all layers are done or skipped.
     */
    suspend fun <L> apply(
        layers: Map<String, L>,
        spec: suspend (L) -> SatelliteLayerSpec,
        readProperty: suspend (L, String) -> JsonElement?,
        write: suspend (L, SatelliteLayerEdit) -> Unit,
    ): Boolean {
        restoreFailed.clear()
        val edits =
            planned ?: layers.values
                .map { spec(it) }
                .let(::satelliteLayerEdits)
                .also { planned = it }
        for (edit in edits) {
            if (edit.id in applied) continue
            val layer = layers[edit.id] ?: continue
            try {
                if (edit.id !in originals) {
                    originals[edit.id] = captureOriginals(layer, edit, readProperty)
                }
                dirty += edit.id
                write(layer, edit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val tries = (applyFailed[edit.id] ?: 0) + 1
                applyFailed[edit.id] = tries
                if (tries >= SATELLITE_EDIT_TRIES) {
                    applied += edit.id
                    continue
                }
                throw e
            }
            applied += edit.id
        }
        return true
    }

    /**
     * Restores every layer touched by [apply] back to its saved original values via [write]. Returns
     * true once all dirty layers are restored or skipped after [SATELLITE_EDIT_TRIES] failures.
     */
    suspend fun <L> restore(
        layers: Map<String, L>,
        write: suspend (L, SatelliteLayerEdit) -> Unit,
    ): Boolean {
        applyFailed.clear()
        applied.clear()
        for (id in dirty.toList()) {
            val saved = originals[id]
            val layer = layers[id]
            if (saved == null || layer == null) {
                dirty -= id
                continue
            }
            val restoreEdit =
                SatelliteLayerEdit(
                    id = id,
                    minZoom = saved.minZoom,
                    layout = saved.layout,
                    paint = saved.paint,
                )
            try {
                write(layer, restoreEdit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val tries = (restoreFailed[id] ?: 0) + 1
                restoreFailed[id] = tries
                if (tries >= SATELLITE_EDIT_TRIES) {
                    dirty -= id
                    continue
                }
                throw e
            }
            dirty -= id
        }
        return dirty.isEmpty()
    }

    private suspend fun <L> captureOriginals(
        layer: L,
        edit: SatelliteLayerEdit,
        readProperty: suspend (L, String) -> JsonElement?,
    ): SavedLayerValues {
        val minZoom =
            if (edit.minZoom != null) {
                (readProperty(layer, "minzoom") as? JsonPrimitive)?.doubleOrNull ?: 0.0
            } else {
                null
            }
        val layout =
            buildMap {
                for (name in edit.layout.keys) {
                    val value = readProperty(layer, name)
                    put(
                        name,
                        if (value == null || value is JsonNull) {
                            if (name == "visibility") JsonPrimitive("visible") else JsonNull
                        } else {
                            value
                        },
                    )
                }
            }
        val paint =
            buildMap {
                for (name in edit.paint.keys) {
                    put(name, readProperty(layer, name) ?: JsonNull)
                }
            }
        return SavedLayerValues(minZoom = minZoom, layout = layout, paint = paint)
    }
}

/**
 * Turns the loaded base style into a hybrid overlay whenever [active] is true (Satellite imagery is
 * on and serving tiles) and puts every changed property back when [active] turns false; a style
 * change resets the saved originals for the new style.
 */
@Composable
internal fun SatelliteOverlay(
    mapState: MapState,
    active: Boolean,
) {
    val currentActive by rememberUpdatedState(active)
    LaunchedEffect(mapState) {
        var currentStyle: BaseStyle? = null
        var session = SatelliteOverlaySession()
        combine(
            snapshotFlow { mapState.style.baseStyle.takeIf { mapState.style.loadState is StyleLoadState.Ready } }.distinctUntilChanged(),
            snapshotFlow { currentActive }.distinctUntilChanged(),
            ::Pair,
        ).collectLatest { (readyStyle, isActive) ->
            if (readyStyle == null) {
                currentStyle = null
                session = SatelliteOverlaySession()
                return@collectLatest
            }
            if (readyStyle != currentStyle) {
                currentStyle = readyStyle
                session = SatelliteOverlaySession()
            }
            if (!isActive && !session.hasApplied()) return@collectLatest
            mapState.events
                .filter { it == MapEvent.Idle }
                .map { }
                .nowAndOnEach()
                .first {
                    if (isActive) mapState.applySatelliteOverlay(session) else mapState.restoreSatelliteOverlay(session)
                }
        }
    }
}

private suspend fun MapState.applySatelliteOverlay(session: SatelliteOverlaySession): Boolean =
    try {
        val mutableLayers =
            style.layers
                .mapNotNull { layer -> layer.asMutable?.let { layer.id to it } }
                .toMap()
        session.apply(
            layers = mutableLayers,
            spec = { layer -> layer.toSatelliteSpec() },
            readProperty = { layer, name -> layer.getProperty(name) },
            write = { layer, edit -> layer.applyEdit(edit) },
        )
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

private suspend fun MapState.restoreSatelliteOverlay(session: SatelliteOverlaySession): Boolean =
    try {
        val mutableLayers =
            style.layers
                .mapNotNull { layer -> layer.asMutable?.let { layer.id to it } }
                .toMap()
        session.restore(
            layers = mutableLayers,
            write = { layer, edit -> layer.applyEdit(edit) },
        )
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

private suspend fun LayerHandle.toSatelliteSpec(): SatelliteLayerSpec {
    val minZoom =
        if (type == "line" || type == "symbol") {
            (getProperty("minzoom") as? JsonPrimitive)?.doubleOrNull
        } else {
            null
        }
    val hasIconImage =
        if (type == "symbol" && sourceLayer in STREET_NAME_SOURCE_LAYERS && "shield" in id) {
            hasNonEmptyIconImage(getProperty("icon-image"))
        } else {
            false
        }
    return SatelliteLayerSpec(
        id = id,
        type = type,
        sourceLayer = sourceLayer,
        minZoom = minZoom,
        hasIconImage = hasIconImage,
    )
}

private fun MutableLayerHandle.applyEdit(edit: SatelliteLayerEdit) {
    edit.minZoom?.let { setRootProperty("minzoom", JsonPrimitive(it)) }
    for ((name, value) in edit.layout) setLayoutProperty(name, value)
    for ((name, value) in edit.paint) setPaintProperty(name, value)
}

internal fun hasNonEmptyIconImage(img: JsonElement?): Boolean =
    when (img) {
        null, is JsonNull -> false
        is JsonPrimitive -> img.contentOrNull?.isNotEmpty() == true
        else -> true
    }

private const val SAT_BG = "#0C0C0C"
private const val SAT_ROAD_MOTORWAY = "rgba(255, 255, 255, 0.78)"
private const val SAT_ROAD_MAIN = "rgba(255, 255, 255, 0.68)"
private const val SAT_ROAD_SECONDARY = "rgba(255, 255, 255, 0.56)"
private const val SAT_ROAD_SMALL = "rgba(255, 255, 255, 0.44)"
private const val SAT_ROAD_PATH = "rgba(255, 255, 255, 0.34)"
private const val SAT_CASING_STRONG = "rgba(0, 0, 0, 0.58)"
private const val SAT_CASING_MID = "rgba(0, 0, 0, 0.52)"
private const val SAT_CASING_LIGHT = "rgba(0, 0, 0, 0.45)"
private const val SAT_CASING_SUBTLE = "rgba(0, 0, 0, 0.38)"
private const val SAT_TUNNEL_OPACITY = 0.3
private const val SAT_RAIL = "rgba(255, 255, 255, 0.35)"
private const val SAT_RAIL_DASH = "rgba(0, 0, 0, 0.55)"
private const val SAT_BORDER_MAJOR = "rgba(255, 255, 255, 0.78)"
private const val SAT_BORDER_MINOR = "rgba(255, 255, 255, 0.48)"
private const val SAT_LABEL = "rgba(255, 255, 255, 0.95)"
private const val SAT_LABEL_HALO = "rgba(0, 0, 0, 0.85)"

private fun widthRamp(vararg stops: Number): JsonArray = expr("interpolate", expr("exponential", 1.3), expr("zoom"), *stops)

private val MOTORWAY_WIDTH = widthRamp(5, 0.8, 8, 1.5, 12, 2.5, 16, 4.5, 20, 8.0)
private val MOTORWAY_CASING_WIDTH = widthRamp(5, 1.6, 8, 2.6, 12, 4.0, 16, 6.5, 20, 10.5)
private val MAIN_WIDTH = widthRamp(6, 0.6, 10, 1.4, 14, 2.6, 16, 4.0, 20, 7.0)
private val MAIN_CASING_WIDTH = widthRamp(6, 1.2, 10, 2.4, 14, 4.0, 16, 5.8, 20, 9.2)
private val SECONDARY_WIDTH = widthRamp(9, 0.6, 12, 1.3, 15, 2.2, 18, 3.8, 20, 5.5)
private val SECONDARY_CASING_WIDTH = widthRamp(9, 1.2, 12, 2.3, 15, 3.6, 18, 5.4, 20, 7.5)
private val SMALL_WIDTH = widthRamp(15, 1.4, 17, 2.2, 20, 4.2)
private val SMALL_CASING_WIDTH = widthRamp(15, 2.4, 17, 3.6, 20, 6.0)
private val PATH_WIDTH = widthRamp(15, 1.0, 17, 1.5, 20, 2.8)
private val PATH_CASING_WIDTH = widthRamp(15, 1.8, 17, 2.6, 20, 4.2)
private val RAIL_WIDTH = widthRamp(13, 0.6, 16, 1.2, 20, 2.5)
private val RAIL_CASING_WIDTH = widthRamp(13, 1.4, 16, 2.4, 20, 4.0)
