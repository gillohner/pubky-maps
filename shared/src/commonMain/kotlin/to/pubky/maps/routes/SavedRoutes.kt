package to.pubky.maps.routes

import okio.ByteString.Companion.encodeUtf8
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.elevationValueAndUnit
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.durationText
import to.pubky.maps.routing.hasGpxLine
import to.pubky.maps.routing.lengthFact
import to.pubky.maps.routing.routeGpxName
import to.pubky.maps.routing.routeGpxWaypoints
import to.pubky.maps.search.formatDistance
import to.pubky.maps.tracks.GPX_MIME_TYPE
import to.pubky.maps.tracks.GpxWaypoint
import to.pubky.maps.tracks.GpxWriter
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.tracks.Track
import to.pubky.maps.tracks.cutEnd
import to.pubky.maps.tracks.gpxFileName
import to.pubky.maps.tracks.showsClimb
import to.pubky.maps.tracks.spokenDuration
import to.pubky.maps.ui.FACT_SEPARATOR
import to.pubky.maps.ui.numberedFact
import to.pubky.maps.ui.unbrokenFact
import to.pubky.maps.write.Kept
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.seconds

/** Maximum characters allowed in a saved route's name. */
const val MAX_SAVED_ROUTE_NAME = 100

/** Maximum routes kept on the phone in the local saved-routes store. */
const val MAX_SAVED_ROUTES = 500

/** Maximum geometry points kept per route in the saved-routes index for fast mini-map drawing. */
internal const val MAX_PREVIEW_POINTS = 48

/** Notice shown on You and Routes when private homeserver routes exist but Experimental is switched off. */
const val HIDDEN_PRIVATE_ROUTES_LINE = "Routes on your homeserver are hidden while Experimental is off."

/** Where a saved route came from. */
enum class SavedRouteKind {
    Planned,
    Track,
}

/**
 * A route or GPX track kept on this phone for quick reopening, renaming, sharing or deleting
 * from the You page and Saved routes screen.
 */
data class SavedRoute(
    val id: String,
    val name: String,
    val kind: SavedRouteKind,
    val mode: TravelMode? = null,
    val meters: Double,
    val seconds: Double? = null,
    val climbUpMeters: Double? = null,
    val climbDownMeters: Double? = null,
    val waypointsCount: Int = 0,
    val previewLines: List<List<GeoPoint>> = emptyList(),
    val previewWaypoints: List<GeoPoint> = emptyList(),
    val savedAt: Long = 0L,
    val gpxHash: String? = null,
    val routeSignature: String? = null,
    val uri: String? = null,
    val kept: Kept = Kept.Phone,
    val pending: Boolean = false,
    val canTrimEnds: Boolean? = null,
    /** For a private route: SHA-256 of the GPX text opening it hands over, which differs from the file it was kept from. */
    val openedGpxHash: String? = null,
) {
    /** True when an opened GPX file with SHA-256 [hash] is this route: the file it was kept from, or the text it opens as. */
    fun hasGpxHash(hash: String?): Boolean = hash != null && (gpxHash == hash || openedGpxHash == hash)
}

/** Normalizes a route name by collapsing whitespace/newlines and trimming safely to [MAX_SAVED_ROUTE_NAME]. */
fun normalizeSavedRouteName(raw: String): String {
    val clean =
        buildString(raw.length) {
            var lastSpace = true
            for (c in raw) {
                val space = c == '\n' || c == '\r' || c == '\t' || c == ' '
                if (space) {
                    if (!lastSpace) append(' ')
                    lastSpace = true
                } else if (c >= ' ') {
                    append(c)
                    lastSpace = false
                }
            }
        }.trim()
    return clean.take(cutEnd(clean, MAX_SAVED_ROUTE_NAME)).trim()
}

/** Computes a stable SHA-256 hex digest of [text] for deduplication without keeping GPX bodies in RAM. */
fun gpxSha256(text: String): String = text.encodeUtf8().sha256().hex()

/** Builds a lightweight, deterministic key for a found planned route so [isRouteSaved] never builds full GPX on UI recomposition. */
fun plannedRouteSignature(
    placeName: String,
    directions: Directions,
): String? {
    val route = (directions.status as? RouteStatus.Found)?.route ?: return null
    if (!directions.hasGpxLine) return null
    val start = route.points.firstOrNull()
    val end = route.points.lastOrNull()
    val stops = directions.stops.joinToString(",") { it.placeUri }
    val through =
        if (directions.throughPoints.isEmpty()) {
            ""
        } else {
            "|through:" + directions.throughPoints.joinToString(",") { "${it.legIndex}:${it.point.lat},${it.point.lon}" }
        }
    return "${directions.mode.name}|$placeName|${directions.from?.placeUri.orEmpty()}|${directions.reversed}|$stops$through|" +
        "${route.meters}|${route.seconds}|${route.points.size}|${start?.lat},${start?.lon}|${end?.lat},${end?.lon}"
}

/** Builds GPX 1.1 text and metadata for a found planned route ([directions]). Returns null when no route line is present. */
fun savedRouteGpxForDirections(
    placeName: String,
    directions: Directions,
): SharedFile? {
    if (!directions.hasGpxLine) return null
    val route = (directions.status as? RouteStatus.Found)?.route ?: return null
    val name = normalizeSavedRouteName(routeGpxName(placeName, directions)).ifEmpty { "Route" }
    val text = GpxWriter.track(name, route.points, GpxWriter.OpenStreetMap, waypoints = routeGpxWaypoints(directions))
    return SharedFile(name = gpxFileName(name), mimeType = GPX_MIME_TYPE, text = text)
}

/** Builds fallback GPX 1.1 text for an [OpenTrack] when the original file bytes are unavailable, keeping its file's copyright. */
fun fallbackGpxForTrack(track: OpenTrack): String {
    val t = track.track
    val waypoints =
        t.waypoints.map {
            GpxWaypoint(name = it.name ?: "Waypoint", point = it.point, description = it.description, link = it.osm?.url)
        }
    return if (t.lines.isEmpty()) {
        GpxWriter.waypoints(track.title, waypoints, t.copyright)
    } else {
        GpxWriter.multiSegmentTrack(track.title, t.lines, t.copyright, waypoints)
    }
}

private fun GeoPoint.isValidPreviewPoint(): Boolean = lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0

/** Downsamples [points] to at most [maxPoints] finite coordinates while always preserving the start and end. */
fun downsamplePreviewPoints(
    points: List<GeoPoint>,
    maxPoints: Int = MAX_PREVIEW_POINTS,
): List<GeoPoint> {
    val valid = points.filter { it.isValidPreviewPoint() }
    if (maxPoints <= 0) return emptyList()
    if (valid.size <= maxPoints) return valid
    if (maxPoints == 1) return listOf(valid.first())
    val last = valid.lastIndex
    return List(maxPoints) { i ->
        val index = (i.toLong() * last / (maxPoints - 1)).toInt()
        valid[index]
    }
}

/**
 * Builds proportional preview polylines for the non-empty segments of [track] while keeping the
 * combined vertex count across all segments at or below [maxPoints].
 */
fun trackPreviewLines(
    track: Track,
    maxPoints: Int = MAX_PREVIEW_POINTS,
): List<List<GeoPoint>> {
    if (maxPoints < 2) return emptyList()
    val segments =
        track.lines
            .map { seg -> seg.filter { it.isValidPreviewPoint() } }
            .filter { it.size >= 2 }
    if (segments.isEmpty()) return emptyList()
    val total = segments.sumOf { it.size }
    if (total <= maxPoints) return segments

    val maxSegments = maxPoints / 2
    val chosen =
        if (segments.size <= maxSegments) {
            segments
        } else if (maxSegments == 1) {
            listOf(segments.first())
        } else {
            val last = segments.lastIndex
            List(maxSegments) { i ->
                val index = (i.toLong() * last / (maxSegments - 1)).toInt()
                segments[index]
            }
        }

    val shares = IntArray(chosen.size) { 2 }
    var remaining = maxPoints - 2 * chosen.size
    val extraNeeded = chosen.sumOf { it.size - 2 }
    if (remaining > 0 && extraNeeded > 0) {
        if (extraNeeded <= remaining) {
            for (i in chosen.indices) shares[i] = chosen[i].size
        } else {
            val budget = remaining
            for (i in chosen.indices) {
                val extra = ((chosen[i].size - 2).toLong() * budget / extraNeeded).toInt().coerceAtMost(chosen[i].size - 2)
                shares[i] += extra
                remaining -= extra
            }
            for (i in chosen.indices) {
                if (remaining == 0) break
                if (shares[i] < chosen[i].size) {
                    shares[i] += 1
                    remaining -= 1
                }
            }
        }
    }
    return chosen.mapIndexed { i, seg -> downsamplePreviewPoints(seg, shares[i]) }
}

/** Builds a [SavedRoute] metadata record from a found planned route ([directions]). Returns null when no route line exists. */
fun savedRouteFromDirections(
    id: String,
    placeName: String,
    directions: Directions,
    gpxText: String,
    savedAt: Long,
): SavedRoute? {
    val route = (directions.status as? RouteStatus.Found)?.route ?: return null
    if (!directions.hasGpxLine) return null
    val name = normalizeSavedRouteName(routeGpxName(placeName, directions)).ifEmpty { "Route" }
    val preview = downsamplePreviewPoints(route.points)
    return SavedRoute(
        id = id,
        name = name,
        kind = SavedRouteKind.Planned,
        mode = directions.mode,
        meters = route.meters,
        seconds = route.seconds.takeIf { it > 0.0 },
        waypointsCount = directions.stops.size,
        previewLines = if (preview.size >= 2) listOf(preview) else emptyList(),
        previewWaypoints = directions.stops.map { it.point }.take(MAX_PREVIEW_POINTS),
        savedAt = savedAt,
        gpxHash = gpxSha256(gpxText),
        routeSignature = plannedRouteSignature(placeName, directions),
        canTrimEnds = route.canTrimEnds,
    )
}

/** Builds a [SavedRoute] metadata record from an opened [OpenTrack] and its GPX [gpxText]. */
fun savedRouteFromTrack(
    id: String,
    track: OpenTrack,
    gpxText: String,
    savedAt: Long,
): SavedRoute {
    val t = track.track
    val name = normalizeSavedRouteName(track.title).ifEmpty { if (t.lines.isEmpty()) "Waypoints" else "Track" }
    val hasClimb = showsClimb(t)
    return SavedRoute(
        id = id,
        name = name,
        kind = SavedRouteKind.Track,
        mode = null,
        meters = t.length,
        seconds =
            t.duration
                ?.inWholeSeconds
                ?.takeIf { it > 0L }
                ?.toDouble(),
        climbUpMeters = if (hasClimb) t.climb?.up else null,
        climbDownMeters = if (hasClimb) t.climb?.down else null,
        waypointsCount = t.waypoints.size,
        previewLines = trackPreviewLines(t),
        previewWaypoints = downsamplePreviewPoints(t.waypoints.map { it.point }, MAX_PREVIEW_POINTS),
        savedAt = savedAt,
        gpxHash = track.gpxHash ?: gpxSha256(gpxText),
        canTrimEnds = t.canTrimEnds,
    )
}

/** Formats the summary line for a [SavedRoute] ("Car · 1.4 km · 5 min", "Track · 4.3 km · 1 h 35 min · ↑ 468 m ↓ 7 m"). */
fun savedRouteFactsText(
    route: SavedRoute,
    unit: DistanceUnit = DistanceUnit.Kilometres,
    spoken: Boolean = false,
): String {
    val sep = if (spoken) ", " else FACT_SEPARATOR
    val parts = mutableListOf<String>()
    when (route.kind) {
        SavedRouteKind.Planned -> {
            parts += modeLabel(route.mode)
            parts += distanceFact(route.meters, unit, spoken)
            route.seconds?.takeIf { it > 0.0 }?.let { parts += formatDuration(it, spoken) }
            appendClimb(parts, route.climbUpMeters, route.climbDownMeters, unit, spoken)
            if (route.waypointsCount > 0) {
                parts += countFact(if (route.waypointsCount == 1) "1 stop" else "${route.waypointsCount} stops", spoken)
            }
        }

        SavedRouteKind.Track -> {
            if (route.previewLines.isEmpty() && route.meters <= 0.0 && route.waypointsCount > 0) {
                parts += countFact(if (route.waypointsCount == 1) "1 waypoint" else "${route.waypointsCount} waypoints", spoken)
            } else {
                parts += "Track"
                parts += distanceFact(route.meters, unit, spoken)
                route.seconds?.takeIf { it > 0.0 }?.let { parts += formatDuration(it, spoken) }
                appendClimb(parts, route.climbUpMeters, route.climbDownMeters, unit, spoken)
                if (route.waypointsCount > 0) {
                    parts += countFact(if (route.waypointsCount == 1) "1 waypoint" else "${route.waypointsCount} waypoints", spoken)
                }
            }
        }
    }
    return parts.joinToString(sep)
}

private fun appendClimb(
    parts: MutableList<String>,
    up: Double?,
    down: Double?,
    unit: DistanceUnit,
    spoken: Boolean,
) {
    val validUp = up?.takeIf { it.isFinite() && it >= 0.0 }
    val validDown = down?.takeIf { it.isFinite() && it >= 0.0 }
    if (validUp == null && validDown == null) return
    val upMeters = validUp ?: 0.0
    val downMeters = validDown ?: 0.0
    if (upMeters.roundToInt() == 0 && downMeters.roundToInt() == 0) return
    val (upVal, heightUnit) = elevationValueAndUnit(upMeters, unit)
    val (downVal, _) = elevationValueAndUnit(downMeters, unit)
    parts +=
        if (spoken) {
            "$upVal $heightUnit up, $downVal $heightUnit down"
        } else {
            "↑\u00A0$upVal\u00A0$heightUnit ↓\u00A0$downVal\u00A0$heightUnit"
        }
}

private fun formatDuration(
    seconds: Double,
    spoken: Boolean,
): String = if (spoken) spokenDuration(seconds.seconds) else unbrokenFact(durationText(seconds))

// Shown facts hold each number to its unit or word ("1.4 km", "3 stops") and a time stays whole
// ("1 h 35 min", which reads worse split over two lines); TalkBack reads them plain.
private fun distanceFact(
    meters: Double,
    unit: DistanceUnit,
    spoken: Boolean,
): String = if (spoken) formatDistance(meters, unit) else lengthFact(meters, unit)

private fun countFact(
    count: String,
    spoken: Boolean,
): String = if (spoken) count else numberedFact(count)

private fun modeLabel(mode: TravelMode?): String =
    when (mode) {
        TravelMode.Car -> "Car"
        TravelMode.Bike -> "Bike"
        TravelMode.Walk -> "On foot"
        TravelMode.Transit -> "Transit"
        null -> "Route"
    }
