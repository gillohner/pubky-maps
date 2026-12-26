package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Geometry
import org.maplibre.spatialk.geojson.LineString
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.TransitItinerary
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.routing.transitLegColor
import to.pubky.maps.routing.transitLegColorKey
import to.pubky.maps.ui.MapColors

internal const val TRANSIT_WALK_LAYER_ID = "transit-walk"
internal const val TRANSIT_CASING_LAYER_ID = "transit-casing"
internal const val TRANSIT_LEG_LAYER_PREFIX = "transit-leg-"
internal const val TRANSIT_DIMMED_STOPS_ID = "transit-stops-dimmed"
internal const val TRANSIT_INTERMEDIATE_STOPS_ID = "transit-stops-mid"
internal const val TRANSIT_STOPS_ID = "transit-stops"
internal const val TRANSIT_BOARD_STOP_ID = "transit-stop-board"
internal const val TRANSIT_FOCUSED_STOP_ID = "transit-stop-focused"

private const val LEG_COLOR_KEY = "color"
private const val STOP_INDEX_KEY = "stopIdx"

/**
 * Draws the selected public transport [itinerary] (or a single departure's vehicle run) on the map:
 * - dashed grey walking legs ([MapColors.TransitWalk]);
 * - transit legs in each line's own colour over a light/dark casing (omitted when a leg has no shape);
 * - when [departureRunMode] is true with optional [boardStopIndex], stops passed before
 *   [boardStopIndex] as dimmed circles, the boarding stop highlighted with the line's colour, and
 *   upcoming stops full-opacity;
 * - otherwise intermediate stops as small white circles and boarding/alighting/transfer stops as
 *   larger white circles with a dark ring;
 * - [focusedStop] highlighted with a prominent primary-blue ring when tapped from the list or map.
 */
@Composable
internal fun TransitRouteLine(
    itinerary: TransitItinerary,
    dark: Boolean,
    focusedStop: GeoPoint? = null,
    departureRunMode: Boolean = false,
    boardStopIndex: Int? = null,
    onSelectStop: ((TransitStopPoint) -> Unit)? = null,
) {
    val walkFeatures = remember(itinerary) { transitWalkFeatures(itinerary) }
    val transitFeatures = remember(itinerary) { transitLegFeatures(itinerary) }
    val colorGroups =
        remember(itinerary, dark) {
            itinerary.transitLegs
                .map { transitLegColorKey(it) to transitLegColor(it, dark) }
                .distinctBy { it.first }
        }
    val runLeg =
        remember(itinerary, departureRunMode) {
            if (departureRunMode) {
                itinerary.transitLegs.firstOrNull()
                    ?: itinerary.legs.firstOrNull()
            } else {
                null
            }
        }
    val runStops = remember(runLeg) { runLeg?.allStops().orEmpty() }
    val runLegColor = remember(runLeg) { runLeg?.let(::transitLegColor) ?: MapColors.TransitLayer }

    val dimmedStops =
        remember(departureRunMode, runStops, boardStopIndex) {
            if (departureRunMode) {
                departureRunStopFeatures(runStops, boardStopIndex, DepartureStopBucket.Dimmed)
            } else {
                FeatureCollection(emptyList())
            }
        }
    val boardStops =
        remember(departureRunMode, runStops, boardStopIndex) {
            if (departureRunMode) {
                departureRunStopFeatures(runStops, boardStopIndex, DepartureStopBucket.Board)
            } else {
                FeatureCollection(emptyList())
            }
        }
    val midStops =
        remember(itinerary, departureRunMode, runStops, boardStopIndex) {
            if (departureRunMode) {
                departureRunStopFeatures(runStops, boardStopIndex, DepartureStopBucket.UpcomingIntermediate)
            } else {
                transitIntermediateStopFeatures(itinerary)
            }
        }
    val majorStops =
        remember(itinerary, departureRunMode, runStops, boardStopIndex) {
            if (departureRunMode) {
                departureRunStopFeatures(runStops, boardStopIndex, DepartureStopBucket.UpcomingMajor)
            } else {
                transitMajorStopFeatures(itinerary)
            }
        }

    fun handleStopClick(clicked: List<Feature<Geometry, JsonObject?>>): ClickResult {
        val handler = onSelectStop ?: return ClickResult.Pass
        val idx =
            clicked
                .firstNotNullOfOrNull { (it.properties?.get(STOP_INDEX_KEY) as? JsonPrimitive)?.intOrNull }
                ?: return ClickResult.Pass
        val stop = runStops.getOrNull(idx) ?: return ClickResult.Pass
        handler(stop)
        return ClickResult.Consume
    }

    if (walkFeatures.features.isNotEmpty()) {
        val walkSource = rememberGeoJsonSource(GeoJsonData.Features(walkFeatures))
        LineLayer(
            id = TRANSIT_WALK_LAYER_ID,
            source = walkSource,
            color = const(MapColors.TransitWalk),
            dasharray = const(listOf(1.5f, 1.5f)),
            width = const(4.dp),
            cap = const(LineCap.Round),
            join = const(LineJoin.Round),
        )
    }

    if (transitFeatures.features.isNotEmpty()) {
        val transitSource = rememberGeoJsonSource(GeoJsonData.Features(transitFeatures))
        val casingColor = if (dark) MapColors.TransitCasingDark else MapColors.TransitCasingLight
        LineLayer(
            id = TRANSIT_CASING_LAYER_ID,
            source = transitSource,
            color = const(casingColor),
            width = const(9.dp),
            cap = const(LineCap.Round),
            join = const(LineJoin.Round),
        )
        colorGroups.forEach { (colorKey, color) ->
            key(colorKey) {
                LineLayer(
                    id = "$TRANSIT_LEG_LAYER_PREFIX${colorKey.removePrefix("#")}",
                    source = transitSource,
                    filter = feature[LEG_COLOR_KEY].asString() eq const(colorKey),
                    color = const(color),
                    width = const(6.dp),
                    cap = const(LineCap.Round),
                    join = const(LineJoin.Round),
                )
            }
        }
    }

    if (dimmedStops.features.isNotEmpty()) {
        val dimmedSource = rememberGeoJsonSource(GeoJsonData.Features(dimmedStops))
        CircleLayer(
            id = TRANSIT_DIMMED_STOPS_ID,
            source = dimmedSource,
            radius = const(3.5.dp),
            color = const(Color.White.copy(alpha = 0.55f)),
            strokeColor = const(MapColors.TransitStopStroke.copy(alpha = 0.40f)),
            strokeWidth = const(1.5.dp),
            onClick = { features -> handleStopClick(features) },
        )
    }

    if (midStops.features.isNotEmpty()) {
        val midSource = rememberGeoJsonSource(GeoJsonData.Features(midStops))
        CircleLayer(
            id = TRANSIT_INTERMEDIATE_STOPS_ID,
            source = midSource,
            radius = const(3.5.dp),
            color = const(Color.White),
            strokeColor = const(MapColors.TransitStopStroke),
            strokeWidth = const(1.5.dp),
            onClick = { features -> handleStopClick(features) },
        )
    }

    if (majorStops.features.isNotEmpty()) {
        val stopSource = rememberGeoJsonSource(GeoJsonData.Features(majorStops))
        CircleLayer(
            id = TRANSIT_STOPS_ID,
            source = stopSource,
            radius = const(6.dp),
            color = const(Color.White),
            strokeColor = const(MapColors.TransitStopStroke),
            strokeWidth = const(3.dp),
            onClick = { features -> handleStopClick(features) },
        )
    }

    if (boardStops.features.isNotEmpty()) {
        val boardSource = rememberGeoJsonSource(GeoJsonData.Features(boardStops))
        CircleLayer(
            id = TRANSIT_BOARD_STOP_ID,
            source = boardSource,
            radius = const(7.5.dp),
            color = const(runLegColor),
            strokeColor = const(Color.White),
            strokeWidth = const(3.dp),
            onClick = { features -> handleStopClick(features) },
        )
    }

    if (focusedStop != null) {
        val focusedFeatures = remember(focusedStop) { transitFocusedStopFeature(focusedStop) }
        val focusedSource = rememberGeoJsonSource(GeoJsonData.Features(focusedFeatures))
        CircleLayer(
            id = TRANSIT_FOCUSED_STOP_ID,
            source = focusedSource,
            radius = const(9.dp),
            color = const(Color.White),
            strokeColor = const(MapColors.TransitLayer),
            strokeWidth = const(4.dp),
        )
    }
}

internal enum class DepartureStopBucket {
    Dimmed,
    Board,
    UpcomingIntermediate,
    UpcomingMajor,
}

internal fun departureRunStopFeatures(
    stops: List<TransitStopPoint>,
    boardStopIndex: Int?,
    bucket: DepartureStopBucket,
): FeatureCollection<Point, JsonObject> {
    if (stops.isEmpty()) return FeatureCollection(emptyList())
    val features =
        stops.mapIndexedNotNull { idx, stop ->
            val pt = stop.point ?: return@mapIndexedNotNull null
            val stopBucket =
                when {
                    boardStopIndex != null && idx < boardStopIndex -> DepartureStopBucket.Dimmed
                    boardStopIndex != null && idx == boardStopIndex -> DepartureStopBucket.Board
                    idx == 0 || idx == stops.lastIndex -> DepartureStopBucket.UpcomingMajor
                    else -> DepartureStopBucket.UpcomingIntermediate
                }
            if (stopBucket != bucket) return@mapIndexedNotNull null
            Feature(
                geometry = Point(Position(longitude = pt.lon, latitude = pt.lat)),
                properties = JsonObject(mapOf(STOP_INDEX_KEY to JsonPrimitive(idx))),
            )
        }
    return FeatureCollection(features)
}

internal fun transitFocusedStopFeature(point: GeoPoint): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        listOf(
            Feature(
                geometry = Point(Position(longitude = point.lon, latitude = point.lat)),
                properties = JsonObject(emptyMap()),
            ),
        ),
    )

internal fun transitWalkFeatures(itinerary: TransitItinerary): FeatureCollection<LineString, JsonObject> =
    FeatureCollection(
        itinerary.legs
            .filter { !it.isTransit && it.points.size >= 2 }
            .map { leg ->
                Feature(
                    geometry = LineString(leg.points.map { Position(longitude = it.lon, latitude = it.lat) }),
                    properties = JsonObject(emptyMap()),
                )
            },
    )

internal fun transitLegFeatures(itinerary: TransitItinerary): FeatureCollection<LineString, JsonObject> =
    FeatureCollection(
        itinerary.transitLegs
            .filter { it.points.size >= 2 }
            .map { leg ->
                Feature(
                    geometry = LineString(leg.points.map { Position(longitude = it.lon, latitude = it.lat) }),
                    properties = JsonObject(mapOf(LEG_COLOR_KEY to JsonPrimitive(transitLegColorKey(leg)))),
                )
            },
    )

internal fun transitIntermediateStopFeatures(itinerary: TransitItinerary): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        itinerary.transitLegs
            .flatMap { it.intermediateStops }
            .mapNotNull { it.point }
            .map { pt ->
                Feature(
                    geometry = Point(Position(longitude = pt.lon, latitude = pt.lat)),
                    properties = JsonObject(emptyMap()),
                )
            },
    )

internal fun transitMajorStopFeatures(itinerary: TransitItinerary): FeatureCollection<Point, JsonObject> {
    val points =
        itinerary.transitLegs
            .flatMap { listOfNotNull(it.from.point, it.to.point) }
            .distinct()
    return FeatureCollection(
        points.map { pt ->
            Feature(
                geometry = Point(Position(longitude = pt.lon, latitude = pt.lat)),
                properties = JsonObject(emptyMap()),
            )
        },
    )
}
