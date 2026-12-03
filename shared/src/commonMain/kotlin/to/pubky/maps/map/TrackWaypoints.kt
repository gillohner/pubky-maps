package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.format
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.span
import org.maplibre.compose.expressions.dsl.textOffset
import org.maplibre.compose.expressions.value.SymbolAnchor
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.formatCoordinate
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Waypoint

/** What the page of a GPX file's waypoint says the place is, where a place's kind goes. */
const val WAYPOINT = "Waypoint"

/** The track's purple ([TrackLine]), so a waypoint reads as part of its file. */
private val WaypointColor = Color(0xFF8E24AA)

/** A waypoint's name: the track's purple, darker on a light map and lighter on a dark one (both above 4.5:1 on their halo). */
private val WaypointNameLight = Color(0xFF6A1B9A)
private val WaypointNameDark = Color(0xFFE1BEE7)

private val WaypointPinSize = DpSize(20.dp, 20.dp)

private const val INDEX = "i"
private const val NAME = "name"

/** The Material "flag" glyph (Apache-2.0, google/material-design-icons), as OsmAnd and Garmin mark waypoints. */
private const val FLAG = "M14.4 6L14 4H5v17h2v-7h5.6l.4 2h7V6z"
private const val CIRCLE = "M12 1a11 11 0 1 0 0 22a11 11 0 1 0 0-22z"
private const val GLYPH_SCALE = 0.55f

/**
 * The page a waypoint's pin opens: a point of the file, named as the file names it, else by its
 * coordinates, with the file's description of it; [PlaceSource.Coordinates] as a dropped pin, so it
 * is asked of no server (a file can mark someone's home), and Directions route to it.
 *
 * A waypoint whose link names an OpenStreetMap place ([Waypoint.osm], as a Collection Pubky Maps
 * shared writes each place) is that place instead, as a tap on it on the map opens it: its details,
 * Tags and Posts are asked for, a Bookmark is of the place, and the file's name, point and
 * description show until its card answers.
 */
fun waypointPlace(waypoint: Waypoint): PlaceRef {
    val osm = waypoint.osm
    return PlaceRef(
        uri = osm?.url ?: "geo:${formatCoordinate(waypoint.point.lat)},${formatCoordinate(waypoint.point.lon)}",
        name = waypoint.name,
        point = waypoint.point,
        osm = osm,
        source = if (osm != null) PlaceSource.Map else PlaceSource.Coordinates,
        category = WAYPOINT.takeIf { osm == null },
        description = waypoint.description,
    )
}

/** What the page of a track's start says the place is, where a place's kind goes. */
const val TRACK_START = "Track start"

/**
 * The page Directions to start opens: the first point of [track]'s first line, named as the track
 * ("Uetliberg & Felsenegg", so the route reads "To Uetliberg & Felsenegg on foot"), a point of the
 * file as a waypoint's page is ([waypointPlace]). Null for a file of waypoints only: it has no start.
 */
fun trackStartPlace(track: OpenTrack): PlaceRef? {
    val start =
        track.track.lines
            .firstOrNull()
            ?.firstOrNull() ?: return null
    return PlaceRef(
        uri = "geo:${formatCoordinate(start.lat)},${formatCoordinate(start.lon)}",
        name = track.title,
        point = start,
        osm = null,
        source = PlaceSource.Coordinates,
        category = TRACK_START,
    )
}

/**
 * Directions to start on [track]'s card: opens its start's page ([trackStartPlace]) with [open] and
 * asks [start] for a route there, as Directions on that page would, in one tap. None for a file of
 * waypoints only, or without routing ([start] null).
 */
internal fun trackStartDirections(
    track: OpenTrack,
    start: StartDirections?,
    open: (PlaceRef) -> Unit,
): (() -> Unit)? {
    if (start == null) return null
    val place = trackStartPlace(track) ?: return null
    val point = place.point ?: return null
    return {
        open(place)
        start(place.uri, point, place.osm, false)
    }
}

/** The map's points of [waypoints], each with its index (for [waypointOf]) and its name ("" for none). */
internal fun waypointFeatures(waypoints: List<Waypoint>): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        waypoints.mapIndexed { i, waypoint ->
            Feature(
                geometry = Point(Position(longitude = waypoint.point.lon, latitude = waypoint.point.lat)),
                properties = JsonObject(mapOf(INDEX to JsonPrimitive(i), NAME to JsonPrimitive(waypoint.name.orEmpty()))),
            )
        },
    )

/** The waypoint of the badge a tap hit, by the [properties] of its point ([waypointFeatures]); null for none. */
internal fun waypointOf(
    properties: JsonObject?,
    waypoints: List<Waypoint>,
): Waypoint? =
    properties
        ?.get(INDEX)
        ?.jsonPrimitive
        ?.intOrNull
        ?.let(waypoints::getOrNull)

/**
 * The waypoints of the track open: round purple badges with a flag, their names under them in the
 * style's [font] (none without one, and a name with no room is left out, the badge kept), as OsmAnd
 * and Google My Maps show a file's points. Every badge is drawn, also over another. Tapping one
 * opens [onSelect] with it.
 */
@Composable
internal fun TrackWaypoints(
    waypoints: List<Waypoint>,
    font: List<String>?,
    dark: Boolean,
    onSelect: (Waypoint) -> Unit,
) {
    val features = remember(waypoints) { waypointFeatures(waypoints) }
    val source = rememberGeoJsonSource(GeoJsonData.Features(features))
    val painter = rememberVectorPainter(remember { waypointPinIcon() })
    SymbolLayer(
        id = "track-waypoints",
        source = source,
        iconImage = image(painter, WaypointPinSize),
        iconAllowOverlap = const(true),
        // Without a font of the style's, the badge draws no name and leaves the map's own labels in place.
        iconIgnorePlacement = const(font == null),
        textField = format(span(if (font != null) feature[NAME].asString(const("")) else const(""))),
        // Asked of the glyph server only for a name to draw.
        textFont = const(font ?: listOf("Noto Sans Regular")),
        textSize = const(13.sp),
        textColor = const(if (dark) WaypointNameDark else WaypointNameLight),
        textHaloColor = const(if (dark) Color(0xFF121212) else Color.White),
        textHaloWidth = const(1.5.dp),
        textAnchor = const(SymbolAnchor.Top),
        textOffset = textOffset(0.em, 1.0.em),
        textOptional = const(true),
        onClick = { clicked ->
            val waypoint = waypointOf(clicked.firstOrNull()?.properties, waypoints)
            if (waypoint != null) {
                onSelect(waypoint)
                ClickResult.Consume
            } else {
                ClickResult.Pass
            }
        },
    )
}

private fun waypointPinIcon(): ImageVector =
    ImageVector
        .Builder(name = "WaypointPin", defaultWidth = 20.dp, defaultHeight = 20.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            PathParser().parsePathString(CIRCLE).toNodes(),
            fill = SolidColor(WaypointColor),
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2f,
        ).addGroup(
            scaleX = GLYPH_SCALE,
            scaleY = GLYPH_SCALE,
            translationX = 12f - 12f * GLYPH_SCALE,
            translationY = 12f - 12f * GLYPH_SCALE,
        ).addPath(PathParser().parsePathString(FLAG).toNodes(), fill = SolidColor(Color.White))
        .clearGroup()
        .build()
