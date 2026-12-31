package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.config.layerMinZoom
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.RouteCamera
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TravelMode

const val ROUTE_CAMERA_LAYER_ID = "route-cameras"

/** Below this zoom a planned route's camera marks are left out: the route panel's line counts them. */
internal const val ROUTE_CAMERA_MIN_ZOOM = 10f

private val CAMERA_MARK_SIZE = DpSize(22.dp, 22.dp)

/** Dark grey of the camera marks, as maps draw a speed camera on a route (Google Maps' grey 800). */
private val RouteCameraFill = Color(0xFF3C4043)

/**
 * The fixed cameras whose exact spots the map marks on a planned Car route: the route panel's
 * [Directions.cameras] after the country rules, while its found route is shown and not while guiding
 * (nothing is checked or shown then). France's danger zones have no spot, so they get no mark.
 */
internal fun routeCameraMarks(directions: Directions?): List<RouteCamera> {
    if (directions == null || directions.mode != TravelMode.Car || directions.guiding) return emptyList()
    if (directions.status !is RouteStatus.Found) return emptyList()
    return directions.cameras?.cameras.orEmpty()
}

internal fun routeCameraFeatures(cameras: List<RouteCamera>): FeatureCollection<Point, JsonObject?> =
    FeatureCollection(
        cameras.map { camera ->
            Feature(geometry = Point(Position(longitude = camera.point.lon, latitude = camera.point.lat)), properties = null)
        },
    )

/**
 * The marks of the fixed cameras on a planned Car route: a small dark disc ringed in white with a
 * white camera, centred on the camera's own spot (up to 25 m beside the line for a roadside one),
 * from [ROUTE_CAMERA_MIN_ZOOM]. Of marks that would overlap one is left out, and the base map's labels
 * (placed after this layer, which lies above them) make room; the route panel's line gives the count.
 * They are not tapped: a camera has no page.
 */
@Composable
internal fun RouteCameraMarks(cameras: List<RouteCamera>) {
    if (cameras.isEmpty()) return
    val features = remember(cameras) { routeCameraFeatures(cameras) }
    val source = rememberGeoJsonSource(GeoJsonData.Features(features))
    val painter = rememberVectorPainter(routeCameraMarkIcon)
    SymbolLayer(
        id = ROUTE_CAMERA_LAYER_ID,
        source = source,
        minZoom = layerMinZoom(ROUTE_CAMERA_MIN_ZOOM),
        iconImage = image(painter, CAMERA_MARK_SIZE),
        iconAllowOverlap = const(false),
        iconIgnorePlacement = const(false),
    )
}

/** Material Symbols "photo_camera" (Rounded, weight 400; Apache-2.0) as one filled shape: the body with the lens cut out. */
private const val CAMERA_GLYPH =
    "M160-120q-33 0-56.5-23.5T80-200v-480q0-33 23.5-56.5T160-760h126l50-54q11-12 26.5-19t32.5-7h170q17 0 32.5 7t26.5 19" +
        "l50 54h126q33 0 56.5 23.5T880-680v480q0 33-23.5 56.5T800-120H160ZM480-260q75 0 127.5-52.5T660-440q0-75-52.5-127.5" +
        "T480-620q-75 0-127.5 52.5T300-440q0 75 52.5 127.5T480-260Zm0-80q-42 0-71-29t-29-71q0-42 29-71t71-29q42 0 71 29t29 71" +
        "q0 42-29 71t-71 29Z"

private const val GLYPH_GRID = 960f

/** The glyph's share of the 24-unit mark. */
private const val CAMERA_GLYPH_SHARE = 0.56f

private val routeCameraMarkIcon: ImageVector by lazy {
    val scale = CAMERA_GLYPH_SHARE * 24f / GLYPH_GRID
    ImageVector
        .Builder(
            name = "RouteCameraMark",
            defaultWidth = CAMERA_MARK_SIZE.width,
            defaultHeight = CAMERA_MARK_SIZE.height,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).addPath(
            PathParser().parsePathString("M12,1.5a10.5,10.5 0 1,1 0,21a10.5,10.5 0 1,1 0,-21Z").toNodes(),
            fill = SolidColor(RouteCameraFill),
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.5f,
        ).addGroup(
            scaleX = scale,
            scaleY = scale,
            translationX = 12f - GLYPH_GRID / 2 * scale,
            translationY = 12f + GLYPH_GRID / 2 * scale,
        ).addPath(
            PathParser().parsePathString(CAMERA_GLYPH).toNodes(),
            fill = SolidColor(Color.White),
            pathFillType = PathFillType.EvenOdd,
        ).clearGroup()
        .build()
}
