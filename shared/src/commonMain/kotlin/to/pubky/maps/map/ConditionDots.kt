package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.typed.ConditionDot
import to.pubky.maps.write.ConditionIs

/** OK: green, as a working tap or toilet; white rings keep both readable on light and dark maps. */
private val ConditionOkColor = Color(0xFF188038)

/** Closed, dirty, broken or dry: red, as a warning. */
private val ConditionProblemColor = Color(0xFFD93025)

/** The key a dot's feature carries: its place and subject (a place can have a dot per subject). */
private fun ConditionDot.key(): String = "$place|${about.name}"

internal fun conditionDotFeatures(dots: List<ConditionDot>): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        dots.map { dot ->
            Feature(
                geometry = Point(Position(longitude = dot.point.lon, latitude = dot.point.lat)),
                properties = JsonObject(mapOf(tapKeyProperty(dot.key()))),
            )
        },
    )

/**
 * Typed posts' current conditions (experimental) on the map: a small green dot where the newest says
 * OK, a red one where it says closed, dirty, broken or dry, as Google Maps marks a reported problem.
 * A tap opens the place. Drawn only while Settings > Experimental's switch is on.
 */
@Composable
internal fun ConditionDots(
    dots: List<ConditionDot>,
    onSelect: (ConditionDot) -> Unit,
) {
    val ok = remember(dots) { dots.filter { it.state == ConditionIs.Ok } }
    val problems = remember(dots) { dots.filter { it.state != ConditionIs.Ok } }
    ConditionLayer("typed-conditions-ok", ok, ConditionOkColor, onSelect)
    ConditionLayer("typed-conditions-problem", problems, ConditionProblemColor, onSelect)
}

@Composable
private fun ConditionLayer(
    id: String,
    dots: List<ConditionDot>,
    color: Color,
    onSelect: (ConditionDot) -> Unit,
) {
    val features = remember(dots) { conditionDotFeatures(dots) }
    val source = rememberGeoJsonSource(GeoJsonData.Features(features))
    CircleLayer(
        id = id,
        source = source,
        radius = const(6.dp),
        color = const(color),
        strokeColor = const(Color.White),
        strokeWidth = const(2.dp),
        onClick = { clicked ->
            val dot = tappedItem(clicked.map { it.properties }, dots) { it.key() }
            if (dot != null) {
                onSelect(dot)
                ClickResult.Consume
            } else {
                ClickResult.Pass
            }
        },
    )
}
