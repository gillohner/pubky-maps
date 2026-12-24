package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.style.TransitionOptions
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.ui.MapColors
import kotlin.time.Duration.Companion.milliseconds

/** How long the open place's pin takes to grow from nothing to its size, while its sheet opens. */
internal val PinGrowTime = 250.milliseconds
internal const val LINKED_PLACE_LAYER_ID = "linked-place"

/**
 * The pin on the open place (a tapped, picked or linked place, a dropped pin). MapLibre draws it, so
 * it cannot share bounds with the sheet: it grows in by the layer's own transition, from nothing to
 * its size in [PinGrowTime]. With Android's animations removed MapLibre ends the transition at once.
 * A pin that had [grown] before (the map came back from another page, the phone was turned) stands at
 * its size at once; [onGrown] is told when a new one has been given its size.
 */
@Composable
internal fun PlacePin(
    point: GeoPoint,
    grown: Boolean = false,
    onGrown: () -> Unit = {},
) {
    key(point) {
        val source = rememberGeoJsonSource(GeoJsonData.Features(Point(Position(longitude = point.lon, latitude = point.lat))))
        // Drawn first at no size, then given its size: a transition runs only from a value the layer had.
        var grown by remember { mutableStateOf(grown) }
        val currentOnGrown by rememberUpdatedState(onGrown)
        LaunchedEffect(Unit) {
            if (grown) return@LaunchedEffect
            withFrameNanos {}
            withFrameNanos {}
            grown = true
            currentOnGrown()
        }
        val grow = TransitionOptions(duration = PinGrowTime)
        CircleLayer(
            id = LINKED_PLACE_LAYER_ID,
            source = source,
            radius = const(if (grown) 9.dp else 0.dp),
            radiusTransition = grow,
            color = const(MapColors.Pin),
            strokeColor = const(Color.White),
            strokeWidth = const(if (grown) 3.dp else 0.dp),
            strokeWidthTransition = grow,
        )
    }
}
