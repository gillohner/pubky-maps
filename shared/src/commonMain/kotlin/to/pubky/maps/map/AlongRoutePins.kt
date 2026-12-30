package to.pubky.maps.map

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.rememberTextMeasurer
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
import to.pubky.maps.fuel.euroPriceForSort
import to.pubky.maps.search.AlongRoutePlace
import to.pubky.maps.search.AlongRouteState
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.alongRoutePinLabel
import to.pubky.maps.search.icon
import to.pubky.maps.search.pinIcon
import to.pubky.maps.ui.MapColors
import kotlin.time.Clock
import kotlin.time.Instant

const val ALONG_ROUTE_PIN_PREFIX = "along-route-pin-"
const val ALONG_ROUTE_SELECTED_LAYER_ID = "along-route-selected"
const val ALONG_ROUTE_SELECTED_RING_LAYER_ID = "along-route-selected-ring"

private const val SELECTED = "s"

/** Narrow pin-only slice of along-route search so map layers never recompose on GPS fixes or clock ticks. */
data class AlongRoutePinsState(
    val state: AlongRouteState,
    val onSelectPlace: (String?) -> Unit,
)

private val IconPinSize = DpSize(24.dp, 30.dp)
private val SelectedIconPinSize = DpSize(30.dp, 37.dp)
private val PickedRingRadius = 12.dp

/**
 * GeoJSON features for along-route [results] that have a coordinate, tagging each with its tap key
 * and [SELECTED] flag so unpicked and picked pins render in separate layers.
 */
internal fun alongRoutePinFeatures(
    results: List<AlongRoutePlace>,
    selectedUri: String?,
): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        results.mapNotNull { item ->
            val point = item.result.place.point ?: return@mapNotNull null
            Feature(
                geometry = Point(Position(longitude = point.lon, latitude = point.lat)),
                properties =
                    JsonObject(
                        mapOf(
                            tapKeyProperty(item.result.place.uri),
                            SELECTED to JsonPrimitive(item.result.place.uri == selectedUri),
                        ),
                    ),
            )
        },
    )

/** Maps a click on along-route map features to [onSelect] and [ClickResult.Consume], or [ClickResult.Pass] when stale. */
internal fun alongRoutePinClickResult(
    clicked: List<Feature<*, JsonObject?>>,
    placed: List<AlongRoutePlace>,
    onSelect: (String) -> Unit,
): ClickResult {
    val tapped = tappedItem(clicked.map { it.properties }, placed) { it.result.place.uri } ?: return ClickResult.Pass
    onSelect(tapped.result.place.uri)
    return ClickResult.Consume
}

/**
 * Draws the along-route stop pins on the live map while results are shown: each pin shows one
 * value (fresh active-grade fuel price, else `On route` or `+N min`) inside a high-contrast pill
 * scaled up to 1.3x font scale, or a clean icon pin before detour times are known. The cheapest
 * fresh fuel station uses the app's primary colour and wins symbol placement over pricier and
 * unpriced stations; the picked pin renders larger on top with a halo ring. Tapping any pin
 * selects it in the bottom sheet.
 */
@Composable
fun AlongRoutePins(
    pinsState: State<AlongRoutePinsState?>,
    dark: Boolean,
    satellite: Boolean,
    nowEpochSec: Long? = null,
    nowClock: () -> Instant = { Clock.System.now() },
) {
    val pins = pinsState.value ?: return
    val state = pins.state
    if (!state.open || !state.showingResults) return
    val placed = remember(state.results) { state.results.filter { it.result.place.point != null }.distinctBy { it.result.place.uri } }
    if (placed.isEmpty()) return

    val hasFuelPrices =
        remember(placed, state.activeFuelGrade) {
            state.activeFuelGrade != null && placed.any { (it.fuelPrices ?: it.result.fuelPrices) != null }
        }
    val resolvedNow = rememberFuelPinsEpochSec(hasFuelPrices, nowEpochSec, nowClock)
    val fuelPins =
        remember(placed, state.activeFuelGrade, resolvedNow) {
            resolveFuelPricePins(
                items = placed,
                preferredGrade = state.activeFuelGrade,
                nowEpochSec = resolvedNow,
                pricesOf = { it.fuelPrices ?: it.result.fuelPrices },
            )
        }
    val fuelPinByUri = remember(fuelPins) { fuelPins.associateBy { it.item.result.place.uri } }
    val hasPricePins = fuelPins.isNotEmpty()

    val selectedUri = state.selectedUri
    val features = remember(placed, selectedUri) { alongRoutePinFeatures(placed, selectedUri) }
    val source = rememberGeoJsonSource(GeoJsonData.Features(features))
    val onClick: ClickEvent.(List<Feature<*, JsonObject?>>) -> ClickResult = { clicked ->
        alongRoutePinClickResult(clicked, placed, pins.onSelectPlace)
    }

    val picked = placed.firstOrNull { it.result.place.uri == selectedUri }
    if (picked != null) {
        key(picked.result.place.uri) {
            var grown by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                withFrameNanos {}
                withFrameNanos {}
                grown = true
            }
            val grow = TransitionOptions(duration = PinGrowTime)
            CircleLayer(
                id = ALONG_ROUTE_SELECTED_RING_LAYER_ID,
                source = source,
                filter = feature[SELECTED].asBoolean(),
                radius = const(if (grown) PickedRingRadius else 0.dp),
                radiusTransition = grow,
                color = const(MapColors.Pin.copy(alpha = 0.22f)),
                strokeColor = const(MapColors.Pin),
                strokeWidth = const(if (grown) 1.5.dp else 0.dp),
                strokeWidthTransition = grow,
            )
        }
    }

    val darkSurface = dark || satellite
    val fontScale = cappedSearchPinFontScale(LocalDensity.current.fontScale)
    val layoutDirection = LocalLayoutDirection.current
    val textMeasurer = rememberTextMeasurer()
    val primaryColor = MaterialTheme.colorScheme.primary
    val onPrimaryColor = MaterialTheme.colorScheme.onPrimary

    // Compose unpriced/detour pins in reverse rank order (worse first, best last), then priced
    // pins in descending price order so higher-ranked unpriced stops beat lower-ranked ones and
    // the cheapest fresh station renders on top with highest placement priority.
    val unpickedOrdered =
        remember(placed, selectedUri, fuelPinByUri) {
            val unpicked = placed.filter { it.result.place.uri != selectedUri }
            val (priced, unpriced) = unpicked.partition { it.result.place.uri in fuelPinByUri }
            val pricedDescending =
                priced.sortedWith(
                    compareByDescending<AlongRoutePlace> { fuelPinByUri[it.result.place.uri]!!.entry.euroPriceForSort() }
                        .thenByDescending { fuelPinByUri[it.result.place.uri]!!.entry.price }
                        .thenByDescending { it.result.place.uri },
                )
            unpriced.asReversed() + pricedDescending
        }

    unpickedOrdered.forEach { item ->
        val uri = item.result.place.uri
        val fuelPin = fuelPinByUri[uri]
        val label = fuelPin?.label ?: alongRoutePinLabel(item, preferredGrade = null)
        val isCheapest = fuelPin?.isCheapest == true
        val pinKind = if (fuelPin != null) PlaceKind.Fuel else item.result.kind
        key(uri, label, isCheapest, pinKind, darkSurface, primaryColor, onPrimaryColor, fontScale, layoutDirection) {
            val layerFilter = (feature[TAP_KEY].asString() eq const(uri)) and !feature[SELECTED].asBoolean()
            val layerId = "$ALONG_ROUTE_PIN_PREFIX$uri"
            if (label == null) {
                val fillColor = if (darkSurface) MapColors.TransitDarkSurface else MapColors.Pin
                val painter = rememberVectorPainter(remember(pinKind, fillColor) { pinIcon(pinKind, fillColor) })
                SymbolLayer(
                    id = layerId,
                    source = source,
                    filter = layerFilter,
                    iconImage = image(painter, IconPinSize),
                    iconAnchor = const(SymbolAnchor.Bottom),
                    iconAllowOverlap = const(!hasPricePins),
                    iconIgnorePlacement = const(!hasPricePins),
                    onClick = onClick,
                )
            } else {
                val kindIconPainter = rememberVectorPainter(pinKind.icon)
                val (painter, pillSize) =
                    rememberMeasuredPinPill(
                        label = label,
                        kindIconPainter = kindIconPainter,
                        selected = false,
                        isCheapest = isCheapest,
                        darkSurface = darkSurface,
                        primaryColor = primaryColor,
                        onPrimaryColor = onPrimaryColor,
                        textMeasurer = textMeasurer,
                    )
                SymbolLayer(
                    id = layerId,
                    source = source,
                    filter = layerFilter,
                    iconImage = image(painter, pillSize),
                    iconAnchor = const(SymbolAnchor.Bottom),
                    iconAllowOverlap = const(false),
                    iconIgnorePlacement = const(false),
                    onClick = onClick,
                )
            }
        }
    }

    if (picked != null) {
        val pickedFuelPin = fuelPinByUri[picked.result.place.uri]
        val label = pickedFuelPin?.label ?: alongRoutePinLabel(picked, preferredGrade = null)
        val pickedKind = if (pickedFuelPin != null) PlaceKind.Fuel else picked.result.kind
        key("selected", picked.result.place.uri, label, pickedKind, fontScale, layoutDirection) {
            if (label == null) {
                val painter = rememberVectorPainter(remember(pickedKind) { pinIcon(pickedKind, MapColors.Pin) })
                SymbolLayer(
                    id = ALONG_ROUTE_SELECTED_LAYER_ID,
                    source = source,
                    filter = feature[SELECTED].asBoolean(),
                    iconImage = image(painter, SelectedIconPinSize),
                    iconAnchor = const(SymbolAnchor.Bottom),
                    iconAllowOverlap = const(true),
                    iconIgnorePlacement = const(false),
                    onClick = onClick,
                )
            } else {
                val kindIconPainter = rememberVectorPainter(pickedKind.icon)
                val (painter, pillSize) =
                    rememberMeasuredPinPill(
                        label = label,
                        kindIconPainter = kindIconPainter,
                        selected = true,
                        isCheapest = false,
                        darkSurface = darkSurface,
                        primaryColor = primaryColor,
                        onPrimaryColor = onPrimaryColor,
                        textMeasurer = textMeasurer,
                    )
                SymbolLayer(
                    id = ALONG_ROUTE_SELECTED_LAYER_ID,
                    source = source,
                    filter = feature[SELECTED].asBoolean(),
                    iconImage = image(painter, pillSize),
                    iconAnchor = const(SymbolAnchor.Bottom),
                    iconAllowOverlap = const(true),
                    iconIgnorePlacement = const(false),
                    onClick = onClick,
                )
            }
        }
    }
}
