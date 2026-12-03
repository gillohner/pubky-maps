package to.pubky.maps.tracks

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import to.pubky.maps.routing.RoutingIcons
import to.pubky.maps.search.formatDistance
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.MapSurfaces

/** The widest the card gets; on a tablet it stays a card instead of a banner, as the place card. */
private val MaxCardWidth = 560.dp

/**
 * The card of a track opened from a GPX file, at the bottom of the map as a place's card: its name,
 * how long it is, where it came from, Close, and Directions to start when [onDirectionsToStart] is
 * given (a track with a line, and routing in the app).
 */
@Composable
fun TrackCard(
    track: OpenTrack,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onDirectionsToStart: (() -> Unit)? = null,
) {
    Surface(
        modifier = modifier.widthIn(max = MaxCardWidth).fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MapSurfaces.card,
        border = MapSurfaces.edge,
        shadowElevation = 3.dp,
    ) {
        Column(Modifier.padding(start = 16.dp, top = 8.dp, end = 8.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier
                            .weight(1f)
                            .padding(top = 8.dp)
                            .semantics { heading() },
                )
                IconButton(onClick = onClose) { Icon(AppIcons.Close, contentDescription = closeLabel(track.track)) }
            }
            Text(
                text = trackFacts(track.track),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(end = 8.dp),
            )
            Text(
                text = "From a GPX file",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 8.dp),
            )
            // Filled, as Directions is on a place's card: the one thing to do with a hike from a file
            // is to get to where it starts.
            if (onDirectionsToStart != null) {
                Button(onClick = onDirectionsToStart, modifier = Modifier.padding(top = 8.dp)) {
                    LabelIcon(RoutingIcons.Directions)
                    Spacer(Modifier.width(8.dp))
                    Text(DIRECTIONS_TO_START)
                }
            }
        }
    }
}

/** The track card's button that routes to the track's first point. */
internal const val DIRECTIONS_TO_START = "Directions to start"

/** What Close says to TalkBack: "Close track", or "Close waypoints" for a file of waypoints only. */
internal fun closeLabel(track: Track): String = if (track.lines.isEmpty()) "Close waypoints" else "Close track"

/**
 * "Track · 12 km", how many parts when it has more than one ("in 3 parts"), and its waypoints
 * ("· 4 waypoints"); a file of waypoints only says how many ("4 waypoints").
 */
internal fun trackFacts(track: Track): String {
    val parts = track.lines.size
    val waypoints =
        when (val count = track.waypoints.size) {
            0 -> null
            1 -> "1 waypoint"
            else -> "$count waypoints"
        }
    if (parts == 0) return waypoints.orEmpty()
    val length = "Track · ${formatDistance(track.length)}"
    val line = if (parts > 1) "$length in $parts parts" else length
    return if (waypoints != null) "$line · $waypoints" else line
}
