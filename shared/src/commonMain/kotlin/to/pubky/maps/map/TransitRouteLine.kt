package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.LineString
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.TransitItinerary
import to.pubky.maps.routing.transitLegColor
import to.pubky.maps.routing.transitLegColorKey
import to.pubky.maps.ui.MapColors

internal const val TRANSIT_WALK_LAYER_ID = "transit-walk"
internal const val TRANSIT_CASING_LAYER_ID = "transit-casing"
internal const val TRANSIT_LEG_LAYER_PREFIX = "transit-leg-"
internal const val TRANSIT_INTERMEDIATE_STOPS_ID = "transit-stops-mid"
internal const val TRANSIT_STOPS_ID = "transit-stops"
internal const val TRANSIT_FOCUSED_STOP_ID = "transit-stop-focused"

private const val LEG_COLOR_KEY = "color"

/**
 * Draws the selected public transport [itinerary] on the map:
 * - dashed grey walking legs ([MapColors.TransitWalk]);
 * - transit legs in each line's own colour over a light/dark casing;
 * - intermediate stops as small white circles;
 * - boarding, alighting and transfer stops as larger white circles with a dark ring;
 * - [focusedStop] highlighted with a prominent primary-blue ring when tapped from the trip page.
 */
@Composable
internal fun TransitRouteLine(
    itinerary: TransitItinerary,
    dark: Boolean,
    focusedStop: GeoPoint? = null,
) {
    val walkFeatures = remember(itinerary) { transitWalkFeatures(itinerary) }
    val transitFeatures = remember(itinerary) { transitLegFeatures(itinerary) }
    val colorGroups =
        remember(itinerary) {
            itinerary.transitLegs
                .map { transitLegColorKey(it) to transitLegColor(it) }
                .distinctBy { it.first }
        }
    val midStops = remember(itinerary) { transitIntermediateStopFeatures(itinerary) }
    val majorStops = remember(itinerary) { transitMajorStopFeatures(itinerary) }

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

    if (midStops.features.isNotEmpty()) {
        val midSource = rememberGeoJsonSource(GeoJsonData.Features(midStops))
        CircleLayer(
            id = TRANSIT_INTERMEDIATE_STOPS_ID,
            source = midSource,
            radius = const(3.5.dp),
            color = const(Color.White),
            strokeColor = const(MapColors.TransitStopStroke),
            strokeWidth = const(1.5.dp),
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
