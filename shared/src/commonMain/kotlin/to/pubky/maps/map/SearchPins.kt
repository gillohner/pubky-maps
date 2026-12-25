package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expressions.dsl.and
import org.maplibre.compose.expressions.dsl.asBoolean
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.not
import org.maplibre.compose.expressions.value.SymbolAnchor
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.overturePinIcon
import to.pubky.maps.search.pinIcon
import to.pubky.maps.ui.MapColors
import kotlin.time.Duration.Companion.milliseconds

/** Size of a pin on the map; the picked one is drawn [SELECTED_SCALE] times as large. */
private val PinSize = DpSize(24.dp, 30.dp)
private val OverturePinSize = DpSize(18.dp, 22.dp)
private const val SELECTED_SCALE = 1.4f

/** How long the results' pins take to fade in and settle into place. */
internal val PinFadeTime = 200.milliseconds

/** How far over its place a pin starts before it settles. */
private val PinDrop = 8.dp

/** The ring under the picked result's pin, grown in [PinGrowTime] as the open place's pin is. */
private val PickedRingRadius = 12.dp

private const val KIND = "k"
private const val SELECTED = "s"
private const val OVERTURE = "o"

/** Prefix of the kind-grouped search result pin layers on the map. */
internal const val SEARCH_RESULTS_LAYER_PREFIX = "search-results-"
internal const val SEARCH_OVERTURE_LAYER_ID = "search-overture"
internal const val SEARCH_SELECTED_LAYER_ID = "search-selected"
internal const val SEARCH_SELECTED_RING_LAYER_ID = "search-selected-ring"

/**
 * The map's pins of [results] that have a point, each with its result's place (for [resultOfPin]),
 * its kind (for its icon) and whether it is the [selected] one.
 */
internal fun searchPinFeatures(
    results: List<SearchResult>,
    selected: SearchResult?,
): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        results.mapNotNull { result ->
            val point = result.place.point ?: return@mapNotNull null
            Feature(
                geometry = Point(Position(longitude = point.lon, latitude = point.lat)),
                properties =
                    JsonObject(
                        mapOf(
                            tapKeyProperty(result.place.uri),
                            KIND to JsonPrimitive(result.kind.name),
                            SELECTED to JsonPrimitive(result == selected),
                            OVERTURE to JsonPrimitive(result.place.source == PlaceSource.Overture),
                        ),
                    ),
            )
        },
    )

/**
 * The result of [results] whose pin a tap hit, by the [properties] of the points the tap hit ([searchPinFeatures]);
 * null when it is no longer one of them (the results were read again).
 */
internal fun resultOfPin(
    properties: List<JsonObject?>,
    results: List<SearchResult>,
): SearchResult? = tappedItem(properties, results) { it.place.uri }

/**
 * The search results as pins, one per row of the list, each with its kind's icon; the picked result's
 * pin is larger and on top, on a ring that grows in under it. A pin stands above its point (anchored
 * at its tip) and never pushes the map's own labels away, so the place's name stays readable under
 * it; the pins carry no text of their own, which also keeps them independent of the fonts a map style
 * serves. Tapping a pin picks its result.
 *
 * The pins come in with a fade, settling [PinDrop] down into place, when the map gets pins after
 * having none and each time [shownKey] changes (the results come on the map from the search page).
 * MapLibre draws them, so the layers' own transitions move them: with Android's animations removed
 * it ends them at once. Rows added to pins already on the map show at once.
 */
@Composable
internal fun SearchPins(
    results: List<SearchResult>,
    selected: SearchResult?,
    shownKey: Any?,
    onSelect: (SearchResult) -> Unit,
) {
    val features = remember(results, selected) { searchPinFeatures(results, selected) }
    val source = rememberGeoJsonSource(GeoJsonData.Features(features))
    val onClick: ClickEvent.(List<Feature<*, JsonObject?>>) -> ClickResult = { clicked ->
        val result = resultOfPin(clicked.map { it.properties }, results)
        if (result != null) {
            onSelect(result)
            ClickResult.Consume
        } else {
            ClickResult.Pass
        }
    }
    // The picked result's ring, under every pin. Drawn first at no size, then given its size: a
    // transition runs only from a value the layer had ([PlacePin]).
    val picked = selected?.takeIf { it.place.point != null }
    if (picked != null) {
        val pickedColor = if (picked.place.source == PlaceSource.Overture) MapColors.OverturePin else MapColors.Pin
        key(picked.place.uri) {
            var grown by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                withFrameNanos {}
                withFrameNanos {}
                grown = true
            }
            val grow = TransitionOptions(duration = PinGrowTime)
            CircleLayer(
                id = SEARCH_SELECTED_RING_LAYER_ID,
                source = source,
                filter = feature[SELECTED].asBoolean(),
                radius = const(if (grown) PickedRingRadius else 0.dp),
                radiusTransition = grow,
                color = const(pickedColor.copy(alpha = 0.2f)),
                strokeColor = const(pickedColor),
                strokeWidth = const(if (grown) 1.5.dp else 0.dp),
                strokeWidthTransition = grow,
            )
        }
    }
    // New layers for each time the pins come in: clear and above their place at first, then shown in place.
    key(results.isNotEmpty(), shownKey) {
        var settled by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            withFrameNanos {}
            withFrameNanos {}
            settled = true
        }
        val fade = TransitionOptions(duration = PinFadeTime)
        val opacity = const(if (settled) 1f else 0f)
        val translate = const(if (settled) DpOffset.Zero else DpOffset(0.dp, -PinDrop))
        // Overture results draw first as smaller, plainer pins under OpenStreetMap results.
        if (results.any { it.place.source == PlaceSource.Overture && it != picked }) {
            val painter = rememberVectorPainter(remember { overturePinIcon(MapColors.OverturePin) })
            SymbolLayer(
                id = SEARCH_OVERTURE_LAYER_ID,
                source = source,
                filter = feature[OVERTURE].asBoolean() and !feature[SELECTED].asBoolean(),
                iconImage = image(painter, OverturePinSize),
                iconOpacity = opacity,
                iconOpacityTransition = fade,
                iconAnchor = const(SymbolAnchor.Bottom),
                iconAllowOverlap = const(true),
                iconIgnorePlacement = const(true),
                iconTranslate = translate,
                iconTranslateTransition = fade,
                onClick = onClick,
            )
        }
        // One layer per kind shown, each with its own icon; the picked pin last, so it is drawn on top.
        val kinds = remember(results) { results.filter { it.place.source != PlaceSource.Overture }.map { it.kind }.distinct() }
        for (kind in kinds) {
            key(kind) {
                val painter = rememberVectorPainter(remember(kind) { pinIcon(kind, MapColors.Pin) })
                SymbolLayer(
                    id = "$SEARCH_RESULTS_LAYER_PREFIX${kind.name.lowercase()}",
                    source = source,
                    filter =
                        (feature[KIND].asString() eq const(kind.name)) and
                            !feature[OVERTURE].asBoolean() and
                            !feature[SELECTED].asBoolean(),
                    iconImage = image(painter, PinSize),
                    iconOpacity = opacity,
                    iconOpacityTransition = fade,
                    iconAnchor = const(SymbolAnchor.Bottom),
                    iconAllowOverlap = const(true),
                    // The map's own labels (the place's name among them) are placed as if the pins were not there.
                    iconIgnorePlacement = const(true),
                    iconTranslate = translate,
                    iconTranslateTransition = fade,
                    onClick = onClick,
                )
            }
        }
        val pickedKind = picked?.kind
        if (pickedKind != null) {
            val isOverture = picked.place.source == PlaceSource.Overture
            key(pickedKind, isOverture) {
                val painter =
                    rememberVectorPainter(
                        remember(pickedKind, isOverture) {
                            if (isOverture) overturePinIcon(MapColors.OverturePin) else pinIcon(pickedKind, MapColors.Pin)
                        },
                    )
                SymbolLayer(
                    id = SEARCH_SELECTED_LAYER_ID,
                    source = source,
                    filter = feature[SELECTED].asBoolean(),
                    iconImage = image(painter, if (isOverture) OverturePinSize else PinSize),
                    iconOpacity = opacity,
                    iconOpacityTransition = fade,
                    iconSize = const(SELECTED_SCALE),
                    iconAnchor = const(SymbolAnchor.Bottom),
                    iconAllowOverlap = const(true),
                    // The map's own labels (the place's name among them) are placed as if the pins were not there.
                    iconIgnorePlacement = const(true),
                    iconTranslate = translate,
                    iconTranslateTransition = fade,
                    onClick = onClick,
                )
            }
        }
    }
}
