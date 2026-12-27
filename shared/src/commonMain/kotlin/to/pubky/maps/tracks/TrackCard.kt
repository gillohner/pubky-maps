package to.pubky.maps.tracks

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.elevationValueAndUnit
import to.pubky.maps.place.clock
import to.pubky.maps.place.dateText
import to.pubky.maps.routing.durationText
import to.pubky.maps.search.formatDistance
import to.pubky.maps.ui.ActionTooltip
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.MapSheet
import to.pubky.maps.ui.SheetFrame
import to.pubky.maps.ui.SheetHeights
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.SidePanel
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.currentDistanceUnit
import kotlin.math.roundToInt
import kotlin.time.Duration

/**
 * A track opened from a GPX file, as a phone's [MapSheet] (as a place's page): at its lowest stop the
 * handle, its name and "Track · 4.3 km · 1 h 35 min · ↑ 468 m ↓ 430 m"; at half its elevation
 * profile, where it came from, Directions to start when [onDirectionsToStart] is given (a track with
 * a line, and routing in the app) and Share as GPX file when [onShare] is given (the file kept on the
 * phone). A drag down, Back ([stop] [SheetStop.Hidden]) or TalkBack's Close on the handle close it
 * ([onClosed] once it is off the screen). Its profile shows [profileMark] (how far along it, 0 to 1)
 * and hands [onProfileMark] the point a touch on it, or TalkBack moving it as a slider, marks. A
 * recorded track's start is told in the phone's [zone]. [sheetModifier] goes on the sheet itself.
 */
@Composable
fun TrackSheet(
    track: OpenTrack,
    stop: SheetStop,
    onStopChange: (SheetStop) -> Unit,
    onClosed: () -> Unit,
    frame: SheetFrame,
    sheetModifier: Modifier = Modifier,
    onShare: ((trimEnds: Boolean) -> Unit)? = null,
    saved: Boolean = false,
    onSave: (() -> Unit)? = null,
    onDirectionsToStart: (() -> Unit)? = null,
    profileMark: Double? = null,
    onProfileMark: ((Double) -> Unit)? = null,
    zone: TimeZone = TimeZone.currentSystemDefault(),
) {
    MapSheet(
        stop = stop,
        onStopChange = onStopChange,
        paneTitle = track.title,
        topSpace = frame.topSpace,
        bottomInset = frame.bottomInset,
        heights = SheetHeights.LowestAndHalf,
        onClosed = onClosed,
        sheetModifier = frame.sheetModifier.then(sheetModifier),
        above = frame.above,
        ride = frame.ride,
        snackbars = frame.snackbars,
        snackbarSpace = frame.snackbarSpace,
        onMapBottom = frame.onMapBottom,
        header = { TrackHeader(track, Modifier.padding(start = Space.lg, end = Space.lg, bottom = Space.md)) },
        body = { TrackDetails(track, onShare, saved, onSave, onDirectionsToStart, profileMark, onProfileMark, zone) },
    )
}

/**
 * A track on a wide screen: the [SidePanel] beside the map, its name, facts and Close at the top, the
 * profile, the source and the actions under them.
 */
@Composable
fun TrackPanel(
    track: OpenTrack,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    onShare: ((trimEnds: Boolean) -> Unit)? = null,
    saved: Boolean = false,
    onSave: (() -> Unit)? = null,
    onDirectionsToStart: (() -> Unit)? = null,
    profileMark: Double? = null,
    onProfileMark: ((Double) -> Unit)? = null,
    zone: TimeZone = TimeZone.currentSystemDefault(),
) {
    SidePanel(
        title = track.title,
        modifier = modifier,
        header = {
            Row(Modifier.padding(start = Space.lg, end = Space.xs, top = Space.sm), verticalAlignment = Alignment.Top) {
                TrackHeader(track, Modifier.weight(1f).padding(top = Space.sm, bottom = Space.md))
                IconButton(onClick = onClose) { Icon(AppIcons.Close, contentDescription = closeLabel(track.track)) }
            }
        },
    ) {
        TrackDetails(track, onShare, saved, onSave, onDirectionsToStart, profileMark, onProfileMark, zone)
    }
}

/** The track's name (two lines at most) and its facts; TalkBack reads the arrows as words ("450 m up"). */
@Composable
private fun TrackHeader(
    track: OpenTrack,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Text(
            text = track.title,
            style = MaterialTheme.typography.headlineSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { heading() },
        )
        val unit = currentDistanceUnit
        val spoken = trackFacts(track.track, spoken = true, unit = unit)
        Text(
            text = trackFacts(track.track, unit = unit),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = Space.xs).semantics { contentDescription = spoken },
        )
    }
}

/**
 * Under the header: the elevation profile under the climb line it shows in detail (OsmAnd's and
 * CoMaps' track pages chart it too), where the track came from, then Directions to start (filled: the
 * one thing to do with a hike from a file is to get to where it starts) and Share as GPX file (the
 * file as it came, to a friend or to an app that leads along it).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrackDetails(
    track: OpenTrack,
    onShare: ((trimEnds: Boolean) -> Unit)?,
    saved: Boolean,
    onSave: (() -> Unit)?,
    onDirectionsToStart: (() -> Unit)?,
    profileMark: Double?,
    onProfileMark: ((Double) -> Unit)?,
    zone: TimeZone,
) {
    var askShare by rememberSaveable(track.openedAt) { mutableStateOf(false) }
    val shareCooldown = rememberShareCooldown(track.openedAt)
    // The sheet and the panel end the page with their own margin.
    Column(Modifier.padding(horizontal = Space.lg)) {
        shownProfile(track.track)?.let { profile ->
            ElevationChart(
                profile,
                Modifier.fillMaxWidth().padding(bottom = Space.sm),
                length = track.track.length,
                mark = profileMark,
                onMark = onProfileMark,
            )
        }
        Text(
            text = trackSource(track.track, zone),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (onDirectionsToStart != null || onSave != null || onShare != null) {
            FlowRow(
                Modifier.padding(top = Space.md),
                horizontalArrangement = Arrangement.spacedBy(Space.xs),
                verticalArrangement = Arrangement.spacedBy(Space.xs),
            ) {
                if (onDirectionsToStart != null) {
                    Button(
                        onClick = onDirectionsToStart,
                        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                    ) {
                        LabelIcon(AppIcons.Directions)
                        Spacer(Modifier.width(Space.sm))
                        Text(DIRECTIONS_TO_START)
                    }
                }
                if (onSave != null) {
                    val label = saveTrackLabel(track.track, saved)
                    ActionTooltip(label) {
                        if (saved) {
                            FilledTonalIconButton(onClick = onSave) {
                                Icon(AppIcons.Bookmark, contentDescription = label)
                            }
                        } else {
                            OutlinedIconButton(onClick = onSave, border = ButtonDefaults.outlinedButtonBorder()) {
                                Icon(AppIcons.BookmarkAdd, contentDescription = label)
                            }
                        }
                    }
                }
                if (onShare != null) {
                    val label = shareLabel(track.track)
                    ActionTooltip(label) {
                        OutlinedIconButton(
                            onClick = { askShare = true },
                            border = ButtonDefaults.outlinedButtonBorder(),
                        ) {
                            Icon(AppIcons.ExportFile, contentDescription = label)
                        }
                    }
                }
            }
        }
    }
    if (askShare && onShare != null) {
        val isRecorded = track.track.duration != null || track.track.started != null
        val canTrim = canTrimGpxEnds(track.track.lines)
        ShareGpxDialog(
            defaultTrimEnds = isRecorded,
            canTrimEnds = canTrim,
            onConfirm = { trimEnds ->
                askShare = false
                shareCooldown.runNow {
                    onShare(trimEnds)
                    true
                }
            },
            onDismiss = { askShare = false },
        )
    }
}

internal fun saveTrackLabel(
    track: Track,
    saved: Boolean,
): String =
    when {
        saved -> "Kept in Routes"
        track.lines.isEmpty() -> "Keep waypoints"
        else -> "Keep track"
    }

/** The track card's button that routes to the track's first point. */
internal const val DIRECTIONS_TO_START = "Directions to start"

/**
 * The profile the card draws: the track's, when its card names a climb (a track that neither goes
 * up nor down by a metre has a flat line to show).
 */
internal fun shownProfile(track: Track): ElevationProfile? = track.profile?.takeIf { showsClimb(track) }

/** Whether the card names the track's climb: it has one and goes up or down by a metre or more. */
internal fun showsClimb(track: Track): Boolean =
    track.lines.isNotEmpty() &&
        track.climb.let { it != null && (it.up.roundToInt() != 0 || it.down.roundToInt() != 0) }

/** What Share says to TalkBack: "Share track as GPX file", or "Share waypoints as GPX file" for a file of waypoints only. */
internal fun shareLabel(track: Track): String = if (track.lines.isEmpty()) "Share waypoints as GPX file" else "Share track as GPX file"

/** What Close says to TalkBack: "Close track", or "Close waypoints" for a file of waypoints only. */
internal fun closeLabel(track: Track): String = if (track.lines.isEmpty()) "Close waypoints" else "Close track"

/**
 * "Track · 12 km", how many parts when it has more than one ("in 3 parts"), how long it took when the
 * file has the times ("· 3 h 20 min", from its points' times; [spoken]: "3 hours 20 minutes"), how far it goes up and
 * down when the file has the heights ("· ↑ 450 m ↓ 430 m"; [spoken] for TalkBack: "450 m up, 430 m
 * down") and its waypoints ("· 4 waypoints"; "· 1000 of 1234 waypoints shown" for a file of more than
 * [Gpx.MAX_WAYPOINTS]); a file of waypoints only says how many ("4 waypoints").
 * A track with heights that neither goes up nor down by a metre says nothing of its climb.
 */
internal fun trackFacts(
    track: Track,
    spoken: Boolean = false,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String {
    val separator = if (spoken) ", " else " · "
    val parts = track.lines.size
    val shown = track.waypoints.size
    val waypoints =
        when {
            shown == 0 -> {
                null
            }

            // The map shows the first ones of a larger file: the card says the rest are not on it.
            // No-break spaces: a line that wraps keeps "1000 of 1234" together.
            track.waypointsInFile > shown -> {
                val of = if (spoken) " of " else "\u00A0of\u00A0"
                "$shown$of${track.waypointsInFile} waypoints shown"
            }

            shown == 1 -> {
                "1 waypoint"
            }

            else -> {
                "$shown waypoints"
            }
        }
    if (parts == 0) return waypoints.orEmpty()
    val length = "Track$separator${formatDistance(track.length, unit)}"
    val line = if (parts > 1) "$length in $parts parts" else length
    // No-break spaces: a line that wraps keeps "1 h 35 min" together.
    val took =
        track.duration?.let {
            if (spoken) spokenDuration(it) else durationText(it.inWholeSeconds.toDouble()).replace(' ', '\u00A0')
        }
    val climb =
        track.climb?.takeIf { showsClimb(track) }?.let {
            val (up, heightUnit) = elevationValueAndUnit(it.up, unit)
            val (down, _) = elevationValueAndUnit(it.down, unit)
            // No-break spaces: a line that wraps keeps an arrow with its height.
            if (spoken) "$up $heightUnit up, $down $heightUnit down" else "↑\u00A0$up\u00A0$heightUnit ↓\u00A0$down\u00A0$heightUnit"
        }
    return listOfNotNull(line, took, climb, waypoints).joinToString(separator)
}

/**
 * Where the track came from, after when it started when the file has its times ([Track.started], in
 * [zone]): "30 Nov 2026, 09:12 · From a GPX file", else "From a GPX file". The date first, as Strava
 * and Komoot head a recorded tour with it: which walk of several of the same way this one is.
 */
internal fun trackSource(
    track: Track,
    zone: TimeZone,
): String {
    val started = track.started?.toLocalDateTime(zone) ?: return GPX_SOURCE
    // No-break spaces: a line that wraps (a large font) breaks between the date and time and the source.
    val at = "${dateText(started.date)}, ${clock(started.hour * 60 + started.minute)}"
    return "${at.replace(' ', '\u00A0')} · ${GPX_SOURCE.replace(' ', '\u00A0')}"
}

private const val GPX_SOURCE = "From a GPX file"

/** "3 hours 20 minutes", "1 hour", "45 minutes": [durationText]'s rounding, in words for TalkBack. */
internal fun spokenDuration(duration: Duration): String {
    val minutes = (duration.inWholeSeconds / 60.0).roundToInt().coerceAtLeast(1)
    val hours = minutes / 60
    val rest = minutes % 60
    val hoursText = if (hours == 1) "1 hour" else "$hours hours"
    val minutesText = if (rest == 1) "1 minute" else "$rest minutes"
    return when {
        hours == 0 -> minutesText
        rest == 0 -> hoursText
        else -> "$hoursText $minutesText"
    }
}
