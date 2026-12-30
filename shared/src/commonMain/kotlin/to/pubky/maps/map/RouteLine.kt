package to.pubky.maps.map

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expressions.ast.Expression
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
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
import to.pubky.maps.routing.AlternativeRouteOption
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.label
import to.pubky.maps.routing.pickTappedAlternative
import to.pubky.maps.routing.wrapLongitude
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.Motion

/**
 * Identifies the open road directions whose line the map shows (`opening` and destination
 * `placeUri`), so stop edits, Car/Bike/Walk mode switches, swaps, and reroutes keep the existing
 * drawn state instead of restarting the 600 ms draw-in animation on every recalculation.
 */
internal fun routeLineKey(directions: Directions): String? =
    if (directions.mode != TravelMode.Transit && directions.status is RouteStatus.Found) {
        routeLineSessionKey(directions)
    } else {
        null
    }

private fun routeLineSessionKey(directions: Directions): String = "${directions.opening}/${directions.placeUri}"

/** The road route geometry, session key, and unselected alternative options currently shown on the map. */
internal data class RouteLineDisplay(
    val key: String,
    val points: List<GeoPoint>,
    val alternatives: List<AlternativeRouteOption> = emptyList(),
)

/**
 * Resolves which road route line and alternatives to show for [directions]: keeps [previous] on
 * screen while recalculating ([RouteStatus.Finding]) within the same open route (`opening` and
 * `placeUri`) without stale alternatives, updates on [RouteStatus.Found], and clears on close,
 * Transit mode, or failed routing states.
 */
internal fun routeLineDisplay(
    directions: Directions?,
    previous: RouteLineDisplay?,
): RouteLineDisplay? {
    if (directions == null || directions.mode == TravelMode.Transit) return null
    val sessionKey = routeLineSessionKey(directions)
    return when (val status = directions.status) {
        is RouteStatus.Found -> {
            val alternatives = if (directions.guiding) emptyList() else status.alternativeOptions
            RouteLineDisplay(key = sessionKey, points = status.route.points, alternatives = alternatives)
        }

        RouteStatus.Finding -> {
            previous?.takeIf { it.key == sessionKey }?.copy(alternatives = emptyList())
        }

        else -> {
            null
        }
    }
}

private class RouteLineHolder {
    var current: RouteLineDisplay? = null
}

/** Remembers the road route line across intermediate [RouteStatus.Finding] transitions for the same open route. */
@Composable
internal fun rememberRouteLineDisplay(directions: Directions?): RouteLineDisplay? {
    val holder = remember { RouteLineHolder() }
    val keyFields =
        directions?.let {
            val found = it.status as? RouteStatus.Found
            listOf(
                it.opening,
                it.placeUri,
                it.mode,
                it.guiding,
                found?.route,
                found?.alternativeOptions,
                it.status is RouteStatus.Finding,
                it.status is RouteStatus.Found,
            )
        }
    val display = remember(keyFields) { routeLineDisplay(directions, holder.current) }
    SideEffect { holder.current = display }
    return display
}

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
 * Where the line of the open route [route] ([routeLineKey]) is cut while it draws in
 * ([routeLineStop]): from its start to its end with [Motion.routeLine], once for this route, so a
 * stop edited or a mode switched while the line still draws in goes on from where it was with the
 * new points, never from the start; null from the first frame on for a line that had [drawn]
 * before, and as soon as the animation ends (at once with Android's animations removed). [onDrawn]
 * is told when the line shows whole. Apart from the map's layers, so a test can watch it.
 */
@Composable
fun rememberRouteLineStop(
    route: String,
    drawn: Boolean,
    onDrawn: () -> Unit,
): Float? {
    val progress = remember(route) { Animatable(if (drawn) 1f else 0f) }
    val currentOnDrawn by rememberUpdatedState(onDrawn)
    LaunchedEffect(progress) {
        if (progress.value < 1f) progress.animateTo(1f, Motion.routeLine)
        currentOnDrawn()
    }
    return routeLineStop(progress.value)
}

const val ROUTE_ALT_CASING_LAYER_ID = "route-alt-casing"
const val ROUTE_ALT_LAYER_ID = "route-alt"
const val ROUTE_ALT_LABEL_LAYER_PREFIX = "route-alt-label-"
const val ROUTE_CASING_LAYER_ID = "route-casing"
const val ROUTE_LAYER_ID = "route"
const val ROUTE_THROUGH_LAYER_ID = "route-through"
const val ROUTE_STEP_LAYER_ID = "route-step"
const val ROUTE_START_LAYER_ID = "route-start"
const val ROUTE_STOP_LAYER_PREFIX = "route-stop-"

private const val ALT_INDEX_KEY = "altIdx"
private val STOP_PIN_SIZE = DpSize(28.dp, 28.dp)

/**
 * The line of a route on the map: a blue line with a darker edge, rounded at its ends and turns. A
 * new route's line draws in from its start to its end ([Motion.routeLine]): MapLibre draws it, and a
 * gradient has no transition of its own, so the line is cut by a gradient along its length whose stop
 * an animation moves ([routeLineStop]); with Android's animations removed it shows whole at once. A
 * line that had [drawn] before (the map came back from another page, the phone was turned) stands
 * whole at once; [onDrawn] is told when a new one has drawn in. The drawing belongs to the open
 * route [route] ([routeLineKey]), not to its points.
 */
@Composable
internal fun RouteLine(
    points: List<GeoPoint>,
    route: String,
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
    val stop = rememberRouteLineStop(route, drawn, onDrawn)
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

/** Small white dots with a route-blue ring marking `through` shaping points along the route line. */
@Composable
internal fun RouteThroughDots(points: List<GeoPoint>) {
    if (points.isEmpty()) return
    val features =
        remember(points) {
            FeatureCollection(
                points.map { point ->
                    Feature(geometry = Point(Position(longitude = point.lon, latitude = point.lat)), properties = null)
                },
            )
        }
    val source = rememberGeoJsonSource(GeoJsonData.Features(features))
    CircleLayer(
        id = ROUTE_THROUGH_LAYER_ID,
        source = source,
        radius = const(5.5.dp),
        color = const(Color.White),
        strokeColor = const(MapColors.RouteCasing),
        strokeWidth = const(2.5.dp),
    )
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

private const val ROUTE_STOP_NUMBER = "n"

private fun routeStopTapKey(
    number: Int,
    stop: RouteStop,
): String = "$number:${stop.placeUri}:${stop.point.lat},${stop.point.lon}"

/** GeoJSON features for [stops], numbered from [firstNumber], with stable tap keys for hit testing. */
internal fun routeStopPinFeatures(
    stops: List<RouteStop>,
    firstNumber: Int = 1,
): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        stops.mapIndexed { index, stop ->
            val number = firstNumber + index
            Feature(
                geometry = Point(Position(longitude = stop.point.lon, latitude = stop.point.lat)),
                properties =
                    JsonObject(
                        mapOf(
                            tapKeyProperty(routeStopTapKey(number, stop)),
                            ROUTE_STOP_NUMBER to JsonPrimitive(number.toString()),
                        ),
                    ),
            )
        },
    )

/** Finds the [RouteStop] whose numbered pin was tapped from [properties]. */
internal fun routeStopOfPin(
    properties: List<JsonObject?>,
    stops: List<RouteStop>,
    firstNumber: Int = 1,
): RouteStop? =
    tappedItem(
        properties,
        stops.mapIndexed { index, stop -> (firstNumber + index) to stop },
    ) { (number, stop) -> routeStopTapKey(number, stop) }?.second

/**
 * Numbered pins `1`..`8` for the intermediate stops of a planned or guided route, drawn from one
 * GeoJSON [FeatureCollection] source in [MapColors.Route] circles with white borders so each stop
 * badge stays readable and matches its row in the route panel.
 */
@Composable
fun RouteStopPins(
    stops: List<RouteStop>,
    firstNumber: Int = 1,
    onSelect: ((PlaceRef) -> Unit)? = null,
) {
    if (stops.isEmpty()) return
    val features = remember(stops, firstNumber) { routeStopPinFeatures(stops, firstNumber) }
    val source = rememberGeoJsonSource(GeoJsonData.Features(features))
    val currentStops by rememberUpdatedState(stops)
    val currentFirstNumber by rememberUpdatedState(firstNumber)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val textMeasurer = rememberTextMeasurer()
    val textStyle = numberedPinTextStyle(13.dp)
    stops.indices.forEach { index ->
        val number = firstNumber + index
        val label = number.toString()
        key(number) {
            val painter =
                remember(number, textMeasurer, textStyle) {
                    NumberedPinPainter(
                        label = label,
                        textMeasurer = textMeasurer,
                        textStyle = textStyle,
                        fillColor = MapColors.Route,
                        borderColor = Color.White,
                    )
                }
            SymbolLayer(
                id = "$ROUTE_STOP_LAYER_PREFIX$number",
                source = source,
                filter = feature[ROUTE_STOP_NUMBER].asString() eq const(label),
                iconImage = image(painter, STOP_PIN_SIZE),
                iconAllowOverlap = const(true),
                iconIgnorePlacement = const(true),
                onClick = { clicked ->
                    val select = currentOnSelect ?: return@SymbolLayer ClickResult.Pass
                    val tapped = routeStopOfPin(clicked.map { it.properties }, currentStops, currentFirstNumber)
                    if (tapped != null) {
                        select(PlaceRef(tapped.placeUri, tapped.name, tapped.point, tapped.osm, PlaceSource.Map))
                        ClickResult.Consume
                    } else {
                        ClickResult.Pass
                    }
                },
            )
        }
    }
}

/** GeoJSON lines for all unselected [alternatives], keyed by [AlternativeRouteOption.routeIndex]. */
internal fun alternativeRouteLineFeatures(alternatives: List<AlternativeRouteOption>): FeatureCollection<LineString, JsonObject> =
    FeatureCollection(
        alternatives.map { alt ->
            Feature(
                geometry = LineString(alt.route.points.map { Position(longitude = it.lon, latitude = it.lat) }),
                properties = JsonObject(mapOf(ALT_INDEX_KEY to JsonPrimitive(alt.routeIndex.toString()))),
            )
        },
    )

/** GeoJSON points for [alternatives]' callout labels, keyed by [AlternativeRouteOption.routeIndex]. */
internal fun alternativeRouteLabelFeatures(alternatives: List<AlternativeRouteOption>): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        alternatives.map { alt ->
            Feature(
                geometry = Point(Position(longitude = alt.labelPoint.lon, latitude = alt.labelPoint.lat)),
                properties = JsonObject(mapOf(ALT_INDEX_KEY to JsonPrimitive(alt.routeIndex.toString()))),
            )
        },
    )

/**
 * Thinner grey lines drawn under the chosen route for [alternatives]. Tapping the divergent part of
 * an alternative selects it; taps along the shared trunk pass through so the chosen route stays active.
 */
@Composable
internal fun RouteAlternativeLines(
    alternatives: List<AlternativeRouteOption>,
    selectedPoints: List<GeoPoint>,
    onSelect: ((Int) -> Unit)? = null,
) {
    if (alternatives.isEmpty()) return
    val currentAlternatives by rememberUpdatedState(alternatives)
    val currentSelectedPoints by rememberUpdatedState(selectedPoints)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val features = remember(alternatives) { alternativeRouteLineFeatures(alternatives) }
    val source = rememberGeoJsonSource(GeoJsonData.Features(features))
    LineLayer(
        id = ROUTE_ALT_CASING_LAYER_ID,
        source = source,
        color = const(MapColors.RouteAlternativeCasing),
        width = const(6.5.dp),
        cap = const(LineCap.Round),
        join = const(LineJoin.Round),
    )
    LineLayer(
        id = ROUTE_ALT_LAYER_ID,
        source = source,
        color = const(MapColors.RouteAlternative),
        width = const(4.dp),
        cap = const(LineCap.Round),
        join = const(LineJoin.Round),
        hitPadding = 8.dp,
        onClick = { clicked ->
            val select = currentOnSelect ?: return@LineLayer ClickResult.Pass
            val tapPoint =
                position
                    ?.takeIf { it.latitude in -90.0..90.0 && it.longitude.isFinite() }
                    ?.let { GeoPoint(it.latitude, wrapLongitude(it.longitude)) }
            val candidates =
                clicked
                    .mapNotNull { feat ->
                        val idx =
                            (feat.properties?.get(ALT_INDEX_KEY) as? JsonPrimitive)
                                ?.content
                                ?.toIntOrNull()
                                ?: return@mapNotNull null
                        currentAlternatives.firstOrNull { it.routeIndex == idx }
                    }.distinctBy { it.routeIndex }
            val chosen =
                if (tapPoint != null) {
                    pickTappedAlternative(tapPoint, currentSelectedPoints, candidates)
                } else {
                    candidates.firstOrNull()
                }
            if (chosen != null) {
                select(chosen.routeIndex)
                ClickResult.Consume
            } else {
                ClickResult.Pass
            }
        },
    )
}

/**
 * Compact bitmap callout pills (`"+12 min"`, `"No motorway"`) placed over [alternatives] above the
 * route lines; tapping a label picks that alternative route.
 */
@Composable
internal fun RouteAlternativeLabels(
    alternatives: List<AlternativeRouteOption>,
    dark: Boolean,
    onSelect: ((Int) -> Unit)? = null,
) {
    if (alternatives.isEmpty()) return
    val currentAlternatives by rememberUpdatedState(alternatives)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val features = remember(alternatives) { alternativeRouteLabelFeatures(alternatives) }
    val source = rememberGeoJsonSource(GeoJsonData.Features(features))
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val clampedFontScale = density.fontScale.coerceIn(1f, 1.3f)
    alternatives.forEach { option ->
        key(option.routeIndex) {
            val spec =
                remember(option.timeText, option.noMotorway, option.emissionNote, dark, clampedFontScale, textMeasurer, density) {
                    buildAlternativeLabelSpec(option, dark, textMeasurer, density, clampedFontScale)
                }
            SymbolLayer(
                id = "$ROUTE_ALT_LABEL_LAYER_PREFIX${option.routeIndex}",
                source = source,
                filter = feature[ALT_INDEX_KEY].asString() eq const(option.routeIndex.toString()),
                iconImage = image(spec.painter, spec.size),
                iconAllowOverlap = const(true),
                iconIgnorePlacement = const(true),
                hitPadding = 8.dp,
                onClick = {
                    val select = currentOnSelect ?: return@SymbolLayer ClickResult.Pass
                    if (currentAlternatives.any { it.routeIndex == option.routeIndex }) {
                        select(option.routeIndex)
                        ClickResult.Consume
                    } else {
                        ClickResult.Pass
                    }
                },
            )
        }
    }
}

private data class AlternativeLabelSpec(
    val painter: Painter,
    val size: DpSize,
)

private fun buildAlternativeLabelSpec(
    option: AlternativeRouteOption,
    dark: Boolean,
    textMeasurer: TextMeasurer,
    density: Density,
    fontScale: Float,
): AlternativeLabelSpec {
    val primaryColor = if (dark) MapColors.RouteAlternativeLabelTextDark else MapColors.RouteAlternativeLabelTextLight
    val secondaryColor = if (dark) MapColors.RouteAlternativeLabelSubtextDark else MapColors.RouteAlternativeLabelSubtextLight
    val fillColor = if (dark) MapColors.RouteAlternativeLabelDark else MapColors.RouteAlternativeLabelLight
    val borderColor = if (dark) MapColors.RouteAlternativeLabelBorderDark else MapColors.RouteAlternativeLabelBorderLight
    val secondaryTags =
        listOfNotNull(
            if (option.noMotorway) "No motorway" else null,
            option.emissionNote?.label(),
        ).joinToString(" · ")
    val primaryText = option.timeText.ifEmpty { secondaryTags }
    val secondaryText = if (option.timeText.isNotEmpty() && secondaryTags.isNotEmpty()) secondaryTags else null
    val primarySize = with(density) { (12.dp * fontScale).toSp() }
    val secondarySize = with(density) { (10.5.dp * fontScale).toSp() }
    val line1 =
        primaryText.takeIf { it.isNotEmpty() }?.let { text ->
            textMeasurer.measure(
                text = text,
                style = TextStyle(color = primaryColor, fontSize = primarySize, fontWeight = FontWeight.Bold),
            )
        }
    val line2 =
        secondaryText?.let { text ->
            textMeasurer.measure(
                text = text,
                style = TextStyle(color = secondaryColor, fontSize = secondarySize, fontWeight = FontWeight.Medium),
            )
        }
    val padX = with(density) { (8.dp * fontScale).toPx() }
    val padY = with(density) { (4.dp * fontScale).toPx() }
    val gapY = if (line1 != null && line2 != null) with(density) { (1.dp * fontScale).toPx() } else 0f
    val cornerRadius = with(density) { (8.dp * fontScale).toPx() }
    val strokeWidth = with(density) { 1.dp.toPx() }
    val contentWidth = maxOf(line1?.size?.width ?: 0, line2?.size?.width ?: 0).toFloat()
    val contentHeight = (line1?.size?.height ?: 0) + (line2?.size?.height ?: 0) + gapY
    val totalWidth = contentWidth + padX * 2f + strokeWidth
    val totalHeight = contentHeight + padY * 2f + strokeWidth
    val sizeDp = with(density) { DpSize(totalWidth.toDp(), totalHeight.toDp()) }
    val painter =
        RouteAlternativeLabelPainter(
            line1 = line1,
            line2 = line2,
            padY = padY + strokeWidth * 0.5f,
            gapY = gapY,
            cornerRadius = cornerRadius,
            strokeWidth = strokeWidth,
            fillColor = fillColor,
            borderColor = borderColor,
        )
    return AlternativeLabelSpec(painter = painter, size = sizeDp)
}

private class RouteAlternativeLabelPainter(
    private val line1: TextLayoutResult?,
    private val line2: TextLayoutResult?,
    private val padY: Float,
    private val gapY: Float,
    private val cornerRadius: Float,
    private val strokeWidth: Float,
    private val fillColor: Color,
    private val borderColor: Color,
) : Painter() {
    override val intrinsicSize get() = Size.Unspecified

    override fun DrawScope.onDraw() {
        val inset = strokeWidth / 2f
        val rectSize = Size((size.width - strokeWidth).coerceAtLeast(1f), (size.height - strokeWidth).coerceAtLeast(1f))
        val corner = CornerRadius(cornerRadius, cornerRadius)
        drawRoundRect(
            color = fillColor,
            topLeft = Offset(inset, inset),
            size = rectSize,
            cornerRadius = corner,
        )
        drawRoundRect(
            color = borderColor,
            topLeft = Offset(inset, inset),
            size = rectSize,
            cornerRadius = corner,
            style = Stroke(width = strokeWidth),
        )
        var y = padY
        line1?.let { layout ->
            val x = (size.width - layout.size.width) / 2f
            drawText(layout, topLeft = Offset(x, y))
            y += layout.size.height + gapY
        }
        line2?.let { layout ->
            val x = (size.width - layout.size.width) / 2f
            drawText(layout, topLeft = Offset(x, y))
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
