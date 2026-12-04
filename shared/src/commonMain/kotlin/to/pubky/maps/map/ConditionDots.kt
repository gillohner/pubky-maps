package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import to.pubky.maps.typed.TypedServices
import to.pubky.maps.typed.conditionDots
import to.pubky.maps.typed.mergeTypedPosts
import to.pubky.maps.typed.sentViews
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.WriteController
import kotlin.time.Clock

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

/**
 * The dots of the app index's current conditions and the user's own sent ones, minus the posts being
 * deleted; a condition that expires takes its dot away within a minute. The caller composes it only
 * while typed posts are on, so with them off nothing here runs, not even the minute clock.
 */
@Composable
internal fun TypedConditionDots(
    typed: TypedServices,
    writes: WriteController?,
    onSelect: (ConditionDot) -> Unit,
) {
    val index by typed.index.state.collectAsStateWithLifecycle()
    val own = writes?.own?.collectAsStateWithLifecycle()?.value
    val minute by remember { minuteClock() }.collectAsStateWithLifecycle(Clock.System.now())
    val dots =
        remember(index.posts, own?.points, own?.typedPosts, own?.deletedTypedPosts, own?.viewer, minute) {
            val sent = own?.viewer?.let { viewer -> sentViews(own.typedPosts, viewer) }.orEmpty()
            conditionDots(
                posts = mergeTypedPosts(index.posts, sent, emptyList(), own?.deletedTypedPosts.orEmpty()),
                now = minute.toEpochMilliseconds(),
                points = own?.points.orEmpty(),
            ) { link -> writes?.normalize(link) ?: link }
        }
    if (dots.isNotEmpty()) ConditionDots(dots, onSelect)
}
