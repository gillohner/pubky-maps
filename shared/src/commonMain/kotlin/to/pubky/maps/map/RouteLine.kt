package to.pubky.maps.map

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import org.maplibre.compose.expressions.ast.Expression
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.nil
import org.maplibre.compose.expressions.dsl.step
import org.maplibre.compose.expressions.value.ColorValue
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.GeoJsonOptions
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.LineString
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.Motion
import kotlin.time.Duration.Companion.milliseconds

/**
 * Which route's line the map shows, for whether it has drawn in already: another for each request
 * for a route, and for a new route found while the same one guides the user.
 */
internal fun routeLineKey(directions: Directions): String? =
    (directions.status as? RouteStatus.Found)?.route?.let { "${directions.opening}/${directions.request}/${it.points.size}/${it.meters}" }

/**
 * How far along a route's line is drawn, as its gradient's stop: [progress] of the way (0 to 1), or
 * null once the whole line shows and needs no gradient. Never at the very start or end, where a
 * gradient's step is not told from its neighbour.
 */
internal fun routeLineStop(progress: Float): Float? = if (progress >= 1f) null else progress.coerceIn(0.001f, 0.999f)

/** Whether the line of the route [key] ([routeLineKey]) has drawn in before: [drawnKey] is the route whose line last did. */
internal fun routeLineDrawn(
    drawnKey: String?,
    key: String?,
): Boolean = key != null && drawnKey == key

/**
 * Where the line through [points] is cut while it draws in ([routeLineStop]): from its start to its
 * end with [Motion.routeLine], once for these points; null from the first frame on for a line that
 * had [drawn] before, and as soon as the animation ends (at once with Android's animations removed).
 * [onDrawn] is told when the line shows whole. Apart from the map's layers, so a test can watch it.
 */
@Composable
fun rememberRouteLineStop(
    points: List<GeoPoint>,
    drawn: Boolean,
    onDrawn: () -> Unit,
): Float? {
    val progress = remember(points) { Animatable(if (drawn) 1f else 0f) }
    val currentOnDrawn by rememberUpdatedState(onDrawn)
    LaunchedEffect(progress) {
        if (progress.value < 1f) progress.animateTo(1f, Motion.routeLine)
        currentOnDrawn()
    }
    return routeLineStop(progress.value)
}

/**
 * The line of a route on the map: a blue line with a darker edge, rounded at its ends and turns. A
 * new route's line draws in from its start to its end ([Motion.routeLine]): MapLibre draws it, and a
 * gradient has no transition of its own, so the line is cut by a gradient along its length whose stop
 * an animation moves ([routeLineStop]); with Android's animations removed it shows whole at once. A
 * line that had [drawn] before (the map came back from another page, the phone was turned) stands
 * whole at once; [onDrawn] is told when a new one has drawn in.
 */
internal const val ROUTE_CASING_LAYER_ID = "route-casing"
internal const val ROUTE_LAYER_ID = "route"
internal const val ROUTE_STEP_LAYER_ID = "route-step"
internal const val ROUTE_START_LAYER_ID = "route-start"
internal const val ROUTE_STOP_LAYER_PREFIX = "route-stop-"

private val STOP_PIN_SIZE = DpSize(28.dp, 28.dp)

@Composable
internal fun RouteLine(
    points: List<GeoPoint>,
    drawn: Boolean = true,
    onDrawn: () -> Unit = {},
) {
    val features =
        remember(points) {
            FeatureCollection(
                listOf(
                    Feature(
                        geometry = LineString(points.map { Position(longitude = it.lon, latitude = it.lat) }),
                        properties = null,
                    ),
                ),
            )
        }
    // Line metrics give each point of the line its share of the way, which the gradient cuts at.
    val source = rememberGeoJsonSource(GeoJsonData.Features(features), GeoJsonOptions { lineMetrics = true })
    val stop = rememberRouteLineStop(points, drawn, onDrawn)
    LineLayer(
        id = ROUTE_CASING_LAYER_ID,
        source = source,
        color = const(MapColors.RouteCasing),
        gradient = drawnTo(stop, MapColors.RouteCasing),
        width = const(9.dp),
        cap = const(LineCap.Round),
        join = const(LineJoin.Round),
    )
    LineLayer(
        id = ROUTE_LAYER_ID,
        source = source,
        color = const(MapColors.Route),
        gradient = drawnTo(stop, MapColors.Route),
        width = const(6.dp),
        cap = const(LineCap.Round),
        join = const(LineJoin.Round),
    )
}

/** [color] up to [stop] of the line's length and nothing after it; no gradient (the layer's own colour) for a whole line. */
private fun drawnTo(
    stop: Float?,
    color: Color,
): Expression<ColorValue> = if (stop == null) nil().cast() else step(feature.lineProgress(), const(color), stop to const(Color.Transparent))

/**
 * The route step the user tapped in the list: a white dot ringed in the route's blue on the line,
 * as Google Maps marks a step; apart from the red pin of the place at one of the route's ends.
 */
@Composable
internal fun RouteStepMark(point: GeoPoint) {
    key(point) {
        val source = rememberGeoJsonSource(GeoJsonData.Features(Point(Position(longitude = point.lon, latitude = point.lat))))
        CircleLayer(
            id = ROUTE_STEP_LAYER_ID,
            source = source,
            radius = const(7.dp),
            color = const(Color.White),
            strokeColor = const(MapColors.RouteCasing),
            strokeWidth = const(3.dp),
        )
    }
}

/**
 * The start the user chose for directions ([to.pubky.maps.routing.Directions.from]): a white dot in a
 * dark ring where the route's line begins (ends, swapped), as Google Maps marks a start other than the
 * user's position; apart from the blue location dot and the place's red pin.
 */
@Composable
internal fun RouteStartMark(point: GeoPoint) {
    key(point) {
        val source = rememberGeoJsonSource(GeoJsonData.Features(Point(Position(longitude = point.lon, latitude = point.lat))))
        CircleLayer(
            id = ROUTE_START_LAYER_ID,
            source = source,
            radius = const(6.dp),
            color = const(Color.White),
            strokeColor = const(MapColors.RouteStartRing),
            strokeWidth = const(3.dp),
        )
    }
}

/**
 * The stops whose numbered pins the map draws and their starting number: during guidance only the
 * stops still ahead are shown (keeping their numbers on the active route), while planning shows all
 * stops from 1.
 */
internal fun visibleRouteStops(directions: Directions?): Pair<List<RouteStop>, Int> {
    if (directions == null || directions.mode == TravelMode.Transit) return emptyList<RouteStop>() to 1
    return if (directions.guiding) {
        directions.stopsAhead to (directions.reachedStops + 1)
    } else {
        directions.stops to 1
    }
}

/**
 * Style for the bold number inside a fixed-size map pin ([RouteStopPins] and [CollectionPins]),
 * converted from [dpSize] so system font scaling never clips digits inside the pin circle.
 */
@Composable
fun numberedPinTextStyle(dpSize: Dp): TextStyle {
    val fontSize = with(LocalDensity.current) { dpSize.toSp() }
    return remember(fontSize) {
        TextStyle(
            color = Color.White,
            fontSize = fontSize,
            fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * Numbered pins `1`..`8` for the intermediate stops of a planned or guided route, drawn above the
 * route line in [MapColors.Route] with a white border so each stop matches its row in the route
 * panel.
 */
@Composable
internal fun RouteStopPins(
    stops: List<RouteStop>,
    firstNumber: Int = 1,
    onSelect: ((PlaceRef) -> Unit)? = null,
) {
    if (stops.isEmpty()) return
    val textMeasurer = rememberTextMeasurer()
    val textStyle = numberedPinTextStyle(13.dp)
    stops.forEachIndexed { index, stop ->
        val number = firstNumber + index
        key(number, stop.placeUri, stop.point) {
            val source =
                rememberGeoJsonSource(
                    GeoJsonData.Features(Point(Position(longitude = stop.point.lon, latitude = stop.point.lat))),
                )
            val painter =
                remember(number, textMeasurer, textStyle) {
                    NumberedPinPainter(
                        label = "$number",
                        textMeasurer = textMeasurer,
                        textStyle = textStyle,
                        fillColor = MapColors.Route,
                        borderColor = Color.White,
                    )
                }
            SymbolLayer(
                id = "$ROUTE_STOP_LAYER_PREFIX$number",
                source = source,
                iconImage = image(painter, STOP_PIN_SIZE),
                iconAllowOverlap = const(true),
                iconIgnorePlacement = const(true),
                onClick = {
                    if (onSelect != null) {
                        onSelect(PlaceRef(stop.placeUri, stop.name, stop.point, stop.osm, PlaceSource.Map))
                        ClickResult.Consume
                    } else {
                        ClickResult.Pass
                    }
                },
            )
        }
    }
}

/** Circle-and-border pin painter with a centred bold number, shared by route stops and collection pins. */
internal class NumberedPinPainter(
    private val label: String,
    private val textMeasurer: TextMeasurer,
    private val textStyle: TextStyle,
    private val fillColor: Color,
    private val borderColor: Color,
) : Painter() {
    override val intrinsicSize get() = androidx.compose.ui.geometry.Size.Unspecified

    override fun DrawScope.onDraw() {
        val stroke = size.minDimension * 0.1f
        val radius = (size.minDimension - stroke) / 2f
        val center = Offset(size.width / 2f, size.height / 2f)
        drawCircle(color = fillColor, radius = radius, center = center)
        drawCircle(color = borderColor, radius = radius, center = center, style = Stroke(width = stroke))
        val layout = textMeasurer.measure(label, textStyle)
        drawText(
            layout,
            topLeft = Offset((size.width - layout.size.width) / 2f, (size.height - layout.size.height) / 2f),
        )
    }
}
