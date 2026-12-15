package to.pubky.maps.map

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.ui.Motion

/**
 * Street view's minimap: the map's own style ([style], the one the map draws now; a plain surface
 * while there is none) around [point], north up at zoom 17, untouchable. A step moves it along with
 * the camera's ease; with animations removed it jumps. The cone and the dot are drawn over it by
 * street view.
 */
@Composable
fun StreetMinimap(
    style: String?,
    point: GeoPoint,
    modifier: Modifier,
) {
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
        if (style == null) return@Box
        val mapState =
            rememberMapState(
                baseStyle = remember(style) { BaseStyle.Uri(style) },
                initialCameraPosition = remember { CameraPosition(center = point.position(), zoom = MINIMAP_ZOOM) },
            ) {}
        LaunchedEffect(point) { mapState.animateCamera(CameraUpdate(center = point.position()), Motion.cameraToPlace) }
        MaplibreMap(state = mapState, modifier = Modifier.matchParentSize(), interactions = MapInteractions.None) {}
    }
}

private fun GeoPoint.position() = Position(longitude = lon, latitude = lat)

private const val MINIMAP_ZOOM = 17.0
