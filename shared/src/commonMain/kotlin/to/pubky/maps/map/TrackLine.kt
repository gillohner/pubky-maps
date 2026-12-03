package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.util.DpPadding
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.LineString
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track

/** A track's purple: apart from a route's blue, the red pins and the teal Pubky places. */
private val TrackColor = Color(0xFF8E24AA)

/** The track's darker edge, so the line stands out on light and dark maps alike. */
private val TrackCasing = Color(0xFF4A148C)

/** The lines of a track opened from a file: purple with a darker edge, thinner than a route's line. */
@Composable
internal fun TrackLine(track: Track) {
    val features =
        remember(track) {
            FeatureCollection(
                track.lines.map { line ->
                    Feature(
                        geometry = LineString(line.map { Position(longitude = it.lon, latitude = it.lat) }),
                        properties = null,
                    )
                },
            )
        }
    val source = rememberGeoJsonSource(GeoJsonData.Features(features))
    LineLayer(
        id = "track-casing",
        source = source,
        color = const(TrackCasing),
        width = const(7.dp),
        cap = const(LineCap.Round),
        join = const(LineJoin.Round),
    )
    LineLayer(
        id = "track",
        source = source,
        color = const(TrackColor),
        width = const(4.dp),
        cap = const(LineCap.Round),
        join = const(LineJoin.Round),
    )
}

/**
 * The box around every point of [track], for the map to fit it; at least [TRACK_MIN_SPAN_DEGREES]
 * across each way, so a track of a few metres shows in its street, not at the map's closest zoom.
 */
internal fun trackBounds(track: Track): BoundingBox {
    val points = track.points
    val west = points.minOf { it.lon }
    val south = points.minOf { it.lat }
    val east = points.maxOf { it.lon }
    val north = points.maxOf { it.lat }
    val padLon = ((TRACK_MIN_SPAN_DEGREES - (east - west)) / 2).coerceAtLeast(0.0)
    val padLat = ((TRACK_MIN_SPAN_DEGREES - (north - south)) / 2).coerceAtLeast(0.0)
    return BoundingBox(
        west = (west - padLon).coerceAtLeast(-180.0),
        south = (south - padLat).coerceAtLeast(-90.0),
        east = (east + padLon).coerceAtMost(180.0),
        north = (north + padLat).coerceAtMost(90.0),
    )
}

/** Whether the map fits the track open now, and the opening it then counts as fitted. */
internal data class TrackFit(
    val now: Boolean,
    val fittedAt: Int,
)

/**
 * Fits the track opened as [openedAt] (null: none open) once: not again while [fittedAt] (kept over a
 * return from Settings or a recreated activity) is that opening. With no track open, or the track
 * kept from an earlier run ([OpenTrack.KEPT], shown where the user left the map), the count starts
 * over, so a track opened after the process was stopped (its openings count from 1 again, the
 * activity keeps the old count) is fitted.
 */
internal fun trackFit(
    openedAt: Int?,
    fittedAt: Int,
): TrackFit =
    when (openedAt) {
        null, OpenTrack.KEPT -> TrackFit(now = false, fittedAt = 0)
        fittedAt -> TrackFit(now = false, fittedAt = fittedAt)
        else -> TrackFit(now = true, fittedAt = openedAt)
    }

/**
 * Whether the track's card shows: on a map with no place open on it ([placeOpen]: its page, a search
 * pick's or a link's card, a link being read), no search open, and no guidance or area picker taking
 * the map ([mapTaken]). Back closes the track only while it shows.
 */
internal fun showsTrackCard(
    placeOpen: Boolean,
    searchOpen: Boolean,
    mapTaken: Boolean,
): Boolean = !placeOpen && !searchOpen && !mapTaken

/** About 200 m: a street's worth. */
private const val TRACK_MIN_SPAN_DEGREES = 0.002

/**
 * The padding that fits a track into the map left in view on a map of [size]: under the search bar,
 * above the track's card with my location and the credits over it, a margin at the sides. On a map
 * too low for both (a phone on its side), each shrinks so half the height stays for the track.
 */
internal fun trackFitPadding(size: DpSize?): DpPadding {
    val side = TRACK_FIT_SIDE
    val height = size?.height ?: return DpPadding(left = side, top = TRACK_FIT_TOP, right = side, bottom = TRACK_FIT_BOTTOM)
    val wanted = TRACK_FIT_TOP + TRACK_FIT_BOTTOM
    val scale = if (wanted > height / 2) (height / 2) / wanted else 1f
    val across = if (size.width < side * 4) size.width / 4 else side
    return DpPadding(left = across, top = TRACK_FIT_TOP * scale, right = across, bottom = TRACK_FIT_BOTTOM * scale)
}

/** Under the search bar and the line of missing parts under it. */
private val TRACK_FIT_TOP: Dp = 112.dp

/**
 * The track's card (about 170 dp with Directions to start), my location and the credits above it, and
 * a margin. A file of waypoints only has a lower card, without the button, and gets a wider margin.
 */
private val TRACK_FIT_BOTTOM: Dp = 304.dp

private val TRACK_FIT_SIDE: Dp = 32.dp
