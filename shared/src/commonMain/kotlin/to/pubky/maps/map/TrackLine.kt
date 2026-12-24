package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.compose.util.DpPadding
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.LineString
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
import to.pubky.maps.tracks.profileMarkPoint
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.SidePanelMinWidth
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.sidePanelWidth

internal const val TRACK_CASING_LAYER_ID = "track-casing"
internal const val TRACK_LAYER_ID = "track"
internal const val TRACK_MARK_LAYER_ID = "track-mark"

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
        id = TRACK_CASING_LAYER_ID,
        source = source,
        color = const(MapColors.TrackCasing),
        width = const(7.dp),
        cap = const(LineCap.Round),
        join = const(LineJoin.Round),
    )
    LineLayer(
        id = TRACK_LAYER_ID,
        source = source,
        color = const(MapColors.Track),
        width = const(4.dp),
        cap = const(LineCap.Round),
        join = const(LineJoin.Round),
    )
}

/**
 * The point marked on the track's elevation profile: white with the track's purple around it, as the
 * chart's dot, over the track's line.
 */
@Composable
internal fun TrackProfileMark(point: GeoPoint) {
    // A drag along the chart moves the mark: the source takes each new point.
    val source = rememberGeoJsonSource(GeoJsonData.Features(Point(Position(longitude = point.lon, latitude = point.lat))))
    CircleLayer(
        id = TRACK_MARK_LAYER_ID,
        source = source,
        radius = const(7.dp),
        color = const(Color.White),
        strokeColor = const(MapColors.Track),
        strokeWidth = const(4.dp),
    )
}

/** A point marked on the profile of the track opened as [openedAt]: [fraction] of the way along it (0 to 1). */
internal data class TrackMarkAt(
    val openedAt: Long,
    val fraction: Double,
)

/**
 * Where the map marks [mark] on [track]: the point that far along it, when the mark is of this opening
 * of it (a mark on an earlier file, or an earlier opening of the same file, is not), else null.
 */
internal fun trackMarkPoint(
    track: OpenTrack?,
    mark: TrackMarkAt?,
): GeoPoint? {
    if (track == null || mark == null || mark.openedAt != track.openedAt) return null
    return profileMarkPoint(track.track, mark.fraction)
}

/**
 * Where on the screen the camera's centre goes so that the profile's mark at [point] on a map of
 * [size] shows in the map the track's card leaves in view (the room the track's fit leaves, see
 * [trackFitPadding]): in its middle once the mark has left that room, under the search bar, the card
 * ([cardCover] high) or off the screen; null while it is in the room or cannot be projected.
 */
internal fun trackMarkCentre(
    point: DpOffset?,
    size: DpSize,
    cardCover: Dp?,
): DpOffset? {
    val padding = trackFitPadding(size, cardCover)
    val room =
        DpRect(
            left = padding.left,
            top = padding.top,
            right = size.width - padding.right,
            bottom = size.height - padding.bottom,
        )
    // No margin inside it: the fit's padding already keeps the dot (22 dp across) off the controls and the screen's edges.
    return keepInViewCentre(point, room, size, margin = 0.dp)
}

/**
 * Keeps the profile's mark in view: each time [marks] moves it (a touch or a drag along the chart,
 * TalkBack's swipe) out of the map the track's card leaves in view, the map pans (its zoom kept) so it
 * is in the middle of that room again. A mark already set when this starts (kept over a rotation)
 * moves nothing, so a map the user panned away from it stays where it is. While the camera moves
 * (a track's fit, a fling, this pan) the mark waits, then only its last place is judged ([marks]
 * gives the latest when asked, as a snapshot flow or a state flow does). A pan the user's finger or
 * another camera move takes over ends there, and the next move of the mark is judged again.
 */
internal suspend fun keepTrackMarkInView(
    marks: Flow<GeoPoint?>,
    map: KeepInViewMap,
    cardCover: () -> Dp?,
) {
    marks.drop(1).filterNotNull().collect { point ->
        map.moving.first { !it }
        val size = map.size ?: return@collect
        val centre = trackMarkCentre(map.screenPoint(point), size, cardCover()) ?: return@collect
        try {
            map.centreOn(centre)
        } catch (taken: CancellationException) {
            // MapLibre cancels an animation that a gesture or a newer camera move takes over: only
            // this pan ends, unless the map itself is going.
            currentCoroutineContext().ensureActive()
        }
    }
}

/** The mark kept while the track's card shows ([cardShown]); a place, a search or directions over the track take it away. */
internal fun keptTrackMark(
    mark: TrackMarkAt?,
    cardShown: Boolean,
): TrackMarkAt? = mark.takeIf { cardShown }

/** [TrackMarkAt] in saved state, so a turned phone or a theme change keeps it: not saved when null. */
internal val TrackMarkAtSaver =
    Saver<TrackMarkAt?, DoubleArray>(
        save = { mark -> mark?.let { doubleArrayOf(it.openedAt.toDouble(), it.fraction) } },
        restore = { TrackMarkAt(it[0].toLong(), it[1]) },
    )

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
    val fittedAt: Long,
)

/**
 * Fits the track opened as [openedAt] (null: none open) once: not again while [fittedAt] (kept over a
 * return from Settings or a recreated activity, also after the process was stopped) is that opening.
 * No two openings share an [OpenTrack.openedAt], in one run or across runs, so a track opened in a new
 * process is fitted even when the map first composes with it open. With no track open, or the track
 * kept from an earlier run ([OpenTrack.KEPT], shown where the user left the map), nothing is fitted.
 * While guidance or the area picker has the map ([mapTaken]), an opening waits, not yet fitted: guidance
 * moves the camera back to the user and the picker frames its own area, so the track is fitted when the
 * map is free again and its card shows.
 */
internal fun trackFit(
    openedAt: Long?,
    fittedAt: Long,
    mapTaken: Boolean = false,
): TrackFit =
    when (openedAt) {
        null, OpenTrack.KEPT -> TrackFit(now = false, fittedAt = 0)
        fittedAt -> TrackFit(now = false, fittedAt = fittedAt)
        else -> if (mapTaken) TrackFit(now = false, fittedAt = fittedAt) else TrackFit(now = true, fittedAt = openedAt)
    }

/**
 * The opening [trackFit] counts as fitted once the user opens a place or an area on the map (a link, a
 * Bookmarks place, a search pick, an Offline maps area) while the fit of the track opened as [openedAt]
 * waits for the map ([mapTaken]): that place takes the map, so the fit, and the closing of search and
 * the open place that comes with it, is dropped; the track's card shows once the map is free. On a free
 * map the fit is not waiting, and [fittedAt] stays.
 */
internal fun fittedAtAfterOpening(
    openedAt: Long?,
    fittedAt: Long,
    mapTaken: Boolean,
): Long = if (mapTaken && openedAt != null && openedAt != OpenTrack.KEPT) openedAt else fittedAt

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

/** The place card last laid out: the opening of the track it is the card of ([placedFor]), and the [cover] the map screen measured with it. */
internal data class CardLaidOut(
    val placedFor: Long,
    val cover: Dp?,
)

/**
 * How high the card of the track opened as [openedAt], with the controls over it, covers the map: the
 * first cover of [laidOut] measured once that card was laid out (one measured with an earlier card is
 * not its), or null when none comes within [TRACK_CARD_WAIT_MILLIS] (the card does not show).
 */
internal suspend fun trackCardCover(
    openedAt: Long,
    laidOut: Flow<CardLaidOut>,
): Dp? =
    withTimeoutOrNull(TRACK_CARD_WAIT_MILLIS) {
        laidOut.first { it.placedFor == openedAt && it.cover != null }.cover
    }

/** How long a track's fit waits for its card to be laid out: a few frames, never long enough to see. */
internal const val TRACK_CARD_WAIT_MILLIS = 500L

/** About 200 m: a street's worth. */
private const val TRACK_MIN_SPAN_DEGREES = 0.002

/**
 * The padding that fits a track into the map left in view on a map of [size]: under the search bar,
 * beside a wide screen's panel, above a phone's track sheet with Layers, my location and the credits over it ([cardCover] high from the map's
 * bottom edge as laid out, so a card at a large font keeps the track's end in view; when not known,
 * as high as they are at the usual font size), a margin at the sides. On a map too low for both (a
 * phone on its side, a small phone at a large font), each shrinks so the track keeps
 * [TRACK_MIN_ROOM], or half the height on a map lower than twice that.
 */
internal fun trackFitPadding(
    size: DpSize?,
    cardCover: Dp? = null,
): DpPadding {
    val side = TRACK_FIT_SIDE
    // On a wide screen the track's panel is beside the map at the start, and only the credits and my
    // location are under the map: the fit leaves the panel's side and their line.
    if (size != null && size.width >= SidePanelMinWidth) {
        val start = MapControlMargin + sidePanelWidth(size.width) + side
        return DpPadding(left = start, top = TRACK_FIT_TOP, right = side, bottom = MapControlMargin + TouchTarget + TRACK_FIT_MARGIN)
    }
    val bottom = cardCover?.let { it + TRACK_FIT_MARGIN } ?: TRACK_FIT_BOTTOM
    val height = size?.height ?: return DpPadding(left = side, top = TRACK_FIT_TOP, right = side, bottom = bottom)
    val wanted = TRACK_FIT_TOP + bottom
    val room = height - minOf(height / 2, TRACK_MIN_ROOM)
    val scale = if (wanted > room) room / wanted else 1f
    val across = if (size.width < side * 4) size.width / 4 else side
    return DpPadding(left = across, top = TRACK_FIT_TOP * scale, right = across, bottom = bottom * scale)
}

/** Under the search bar and the map's notice under it. */
private val TRACK_FIT_TOP: Dp = 112.dp

/**
 * The track's sheet at its lowest stop (about 160 dp with the navigation bar), Layers, my location
 * and the credits above it, and a margin, at the usual font size: for a fit before the sheet was laid out.
 */
private val TRACK_FIT_BOTTOM: Dp = 304.dp

/** Between the track's lowest point and my location above its card: the line's width and a waypoint's badge. */
private val TRACK_FIT_MARGIN: Dp = 24.dp

private val TRACK_FIT_SIDE: Dp = Space.xxl

/** The least height the fit keeps for the track itself, where the map is high enough: about 4 cm. */
private val TRACK_MIN_ROOM: Dp = 240.dp
