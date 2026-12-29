package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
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
import to.pubky.maps.search.AlongRoutePlace
import to.pubky.maps.search.AlongRouteState
import to.pubky.maps.search.alongRoutePinLabel
import to.pubky.maps.search.icon
import to.pubky.maps.search.pinIcon
import to.pubky.maps.ui.MapColors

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
 * value (fuel price, else `On route` or `+N min`) inside a high-contrast pill, or a clean icon pin
 * before detour times are known. The picked pin renders larger on top with a halo ring. Tapping
 * any pin selects it in the bottom sheet.
 */
@Composable
fun AlongRoutePins(
    pinsState: State<AlongRoutePinsState?>,
    dark: Boolean,
    satellite: Boolean,
) {
    val pins = pinsState.value ?: return
    val state = pins.state
    if (!state.open || !state.showingResults) return
    val placed = remember(state.results) { state.results.filter { it.result.place.point != null }.distinctBy { it.result.place.uri } }
    if (placed.isEmpty()) return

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
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val unpickedStyle =
        with(density) {
            TextStyle(
                color = if (darkSurface) Color.White else MapColors.TransitBadgeDarkText,
                fontSize = 12.dp.toSp(),
                fontWeight = FontWeight.Bold,
            )
        }
    val pickedStyle =
        with(density) {
            TextStyle(
                color = Color.White,
                fontSize = 14.dp.toSp(),
                fontWeight = FontWeight.Bold,
            )
        }

    placed.forEach { item ->
        val uri = item.result.place.uri
        val label = alongRoutePinLabel(item, state.activeFuelGrade)
        key(uri, label, item.result.kind, darkSurface) {
            val layerFilter = (feature[TAP_KEY].asString() eq const(uri)) and !feature[SELECTED].asBoolean()
            val layerId = "$ALONG_ROUTE_PIN_PREFIX$uri"
            if (label == null) {
                val fillColor = if (darkSurface) MapColors.TransitDarkSurface else MapColors.Pin
                val painter = rememberVectorPainter(remember(item.result.kind, fillColor) { pinIcon(item.result.kind, fillColor) })
                SymbolLayer(
                    id = layerId,
                    source = source,
                    filter = layerFilter,
                    iconImage = image(painter, IconPinSize),
                    iconAnchor = const(SymbolAnchor.Bottom),
                    iconAllowOverlap = const(true),
                    iconIgnorePlacement = const(true),
                    onClick = onClick,
                )
            } else {
                val kindIconPainter = rememberVectorPainter(item.result.kind.icon)
                val measured = remember(label, unpickedStyle, textMeasurer) { textMeasurer.measure(label, unpickedStyle) }
                val textWidthDp = with(density) { measured.size.width.toDp() }
                val pillSize =
                    remember(textWidthDp) {
                        DpSize((12.dp + 14.dp + 4.dp + textWidthDp).coerceAtLeast(48.dp), 32.dp)
                    }
                val painter =
                    remember(label, darkSurface, measured, kindIconPainter) {
                        AlongRoutePillPainter(
                            textLayout = measured,
                            iconPainter = kindIconPainter,
                            iconTint = if (darkSurface) Color.White else MapColors.Pin,
                            fillColor = if (darkSurface) MapColors.TransitDarkSurface else Color.White,
                            borderColor = if (darkSurface) Color.White.copy(alpha = 0.85f) else MapColors.Pin,
                            selected = false,
                        )
                    }
                SymbolLayer(
                    id = layerId,
                    source = source,
                    filter = layerFilter,
                    iconImage = image(painter, pillSize),
                    iconAnchor = const(SymbolAnchor.Bottom),
                    iconAllowOverlap = const(true),
                    iconIgnorePlacement = const(true),
                    onClick = onClick,
                )
            }
        }
    }

    if (picked != null) {
        val label = alongRoutePinLabel(picked, state.activeFuelGrade)
        key("selected", picked.result.place.uri, label, picked.result.kind) {
            if (label == null) {
                val painter = rememberVectorPainter(remember(picked.result.kind) { pinIcon(picked.result.kind, MapColors.Pin) })
                SymbolLayer(
                    id = ALONG_ROUTE_SELECTED_LAYER_ID,
                    source = source,
                    filter = feature[SELECTED].asBoolean(),
                    iconImage = image(painter, SelectedIconPinSize),
                    iconAnchor = const(SymbolAnchor.Bottom),
                    iconAllowOverlap = const(true),
                    iconIgnorePlacement = const(true),
                    onClick = onClick,
                )
            } else {
                val kindIconPainter = rememberVectorPainter(picked.result.kind.icon)
                val measured = remember(label, pickedStyle, textMeasurer) { textMeasurer.measure(label, pickedStyle) }
                val textWidthDp = with(density) { measured.size.width.toDp() }
                val pillSize =
                    remember(textWidthDp) {
                        DpSize((16.dp + 16.dp + 4.dp + textWidthDp).coerceAtLeast(58.dp), 38.dp)
                    }
                val painter =
                    remember(label, measured, kindIconPainter) {
                        AlongRoutePillPainter(
                            textLayout = measured,
                            iconPainter = kindIconPainter,
                            iconTint = Color.White,
                            fillColor = MapColors.Pin,
                            borderColor = Color.White,
                            selected = true,
                        )
                    }
                SymbolLayer(
                    id = ALONG_ROUTE_SELECTED_LAYER_ID,
                    source = source,
                    filter = feature[SELECTED].asBoolean(),
                    iconImage = image(painter, pillSize),
                    iconAnchor = const(SymbolAnchor.Bottom),
                    iconAllowOverlap = const(true),
                    iconIgnorePlacement = const(true),
                    onClick = onClick,
                )
            }
        }
    }
}

private class AlongRoutePillPainter(
    private val textLayout: TextLayoutResult,
    private val iconPainter: Painter,
    private val iconTint: Color,
    private val fillColor: Color,
    private val borderColor: Color,
    private val selected: Boolean,
) : Painter() {
    override val intrinsicSize get() = Size.Unspecified

    override fun DrawScope.onDraw() {
        val strokePx = (if (selected) 2.dp else 1.5.dp).toPx()
        val inset = strokePx / 2f
        val stemHeight = (if (selected) 7.dp else 6.dp).toPx()
        val pillBottom = size.height - stemHeight
        val radius = (pillBottom - inset) / 2f
        val cx = size.width / 2f
        val stemHalfWidth = (if (selected) 5.dp else 4.dp).toPx()

        val pillPath =
            Path().apply {
                addRoundRect(
                    RoundRect(
                        left = inset,
                        top = inset,
                        right = size.width - inset,
                        bottom = pillBottom,
                        cornerRadius = CornerRadius(radius, radius),
                    ),
                )
            }
        val stemPath =
            Path().apply {
                moveTo(cx - stemHalfWidth, pillBottom - strokePx * 1.5f)
                lineTo(cx, size.height - inset)
                lineTo(cx + stemHalfWidth, pillBottom - strokePx * 1.5f)
                close()
            }
        val outline = Path.combine(PathOperation.Union, pillPath, stemPath)
        drawPath(outline, color = fillColor)
        drawPath(outline, color = borderColor, style = Stroke(width = strokePx))

        val iconSize = (if (selected) 16.dp else 14.dp).toPx()
        val padH = (if (selected) 8.dp else 6.dp).toPx()
        val gap = 4.dp.toPx()
        val contentWidth = iconSize + gap + textLayout.size.width
        val contentStart = ((size.width - contentWidth) / 2f).coerceAtLeast(padH)
        val pillCenterY = inset + (pillBottom - inset) / 2f

        translate(left = contentStart, top = pillCenterY - iconSize / 2f) {
            with(iconPainter) {
                draw(Size(iconSize, iconSize), colorFilter = ColorFilter.tint(iconTint))
            }
        }
        drawText(
            textLayoutResult = textLayout,
            topLeft = Offset(contentStart + iconSize + gap, pillCenterY - textLayout.size.height / 2f),
        )
    }
}
