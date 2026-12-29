package to.pubky.maps.routes

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.Path
import okio.buffer
import okio.use
import okio.utf8Size
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.hasGpxLine
import to.pubky.maps.routing.routeGpxName
import to.pubky.maps.tracks.GPX_MIME_TYPE
import to.pubky.maps.tracks.GpxWaypoint
import to.pubky.maps.tracks.GpxWriter
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.tracks.canTrimGpxEnds
import to.pubky.maps.tracks.cutEnd
import to.pubky.maps.tracks.gpxFileName
import to.pubky.maps.tracks.showsClimb
import to.pubky.maps.tracks.trimPlannedRouteForShare
import to.pubky.maps.write.Kept
import kotlin.math.abs
import kotlin.math.roundToLong

/** Maximum content string length allowed by `pubky-maps-specs` for a `route` post. */
const val MAX_ROUTE_CONTENT_CHARS = 200_000

/** Maximum waypoints in one `route` post (`2..100`). */
const val MAX_ROUTE_WAYPOINTS = 100

/** Prefix for [SavedRoute.id] values backed by a private `route` post under `/priv/maps/v1/posts/`. */
const val PRIVATE_ROUTE_ID_PREFIX = "hs:"

/** Activity of a `route` post, matching OpenStreetMap `route` values. */
@Serializable
enum class PrivateRouteActivity(
    val wireName: String,
) {
    @SerialName("hiking")
    Hiking("hiking"),

    @SerialName("foot")
    Foot("foot"),

    @SerialName("running")
    Running("running"),

    @SerialName("bicycle")
    Bicycle("bicycle"),

    @SerialName("mtb")
    Mtb("mtb"),

    @SerialName("horse")
    Horse("horse"),

    @SerialName("ski")
    Ski("ski"),

    @SerialName("road")
    Road("road"),
}

/** One waypoint inside a private `route` post. */
@Serializable
data class PrivateRouteWaypoint(
    val uri: String,
    val name: String? = null,
)

/** Draft payload of a `route` post stored under `/priv/maps/v1/posts/`. */
@Serializable
data class PrivateRouteDraft(
    val name: String,
    val activity: PrivateRouteActivity,
    val waypoints: List<PrivateRouteWaypoint>,
    val line: String,
    val distanceMeters: Long? = null,
    val ascentMeters: Long? = null,
    val descentMeters: Long? = null,
    val durationSeconds: Long? = null,
    val recorded: Boolean? = null,
    val note: String? = null,
)

/** One private `route` post stored on (or queued for) the user's homeserver under `/priv/maps/v1/posts/`. */
@Serializable
data class PrivateRouteRecord(
    val uri: String,
    val path: String,
    val id: String,
    val editId: String,
    val createdAtMs: Long,
    val draft: PrivateRouteDraft,
    val routeSignature: String? = null,
    val gpxHash: String? = null,
)

/** A private `route` post as surfaced to the UI, including optimistic [pending] outbox status. */
data class OwnPrivateRoute(
    val record: PrivateRouteRecord,
    val pending: Boolean = false,
)

/**
 * Marks a complete, error-free homeserver scan of [account]'s private routes in this run, along
 * with the route IDs held by any waiting outbox write.
 */
data class CompletePrivateRoutesScan(
    val account: String,
    val seq: Long,
    val waitingRouteIds: Set<String> = emptySet(),
)

/** Persistence for the signed-in user's cached private `route` posts in the no-backup folder (calls touch disk). */
interface PrivateRouteCache {
    fun read(): List<PrivateRouteRecord>

    fun replace(routes: List<PrivateRouteRecord>)

    fun put(route: PrivateRouteRecord)

    fun delete(uri: String)

    fun clear()
}

/** Atomic JSON file cache of the signed-in user's private `route` posts (`private-routes.json`). */
class FilePrivateRouteCache(
    private val fileSystem: FileSystem,
    private val file: () -> Path,
) : PrivateRouteCache {
    private val json = Json { ignoreUnknownKeys = true }

    override fun read(): List<PrivateRouteRecord> = readLocked()

    override fun replace(routes: List<PrivateRouteRecord>) {
        writeLocked(routes.sortedByDescending { it.createdAtMs })
    }

    override fun put(route: PrivateRouteRecord) {
        val current = readLocked()
        val next = (listOf(route) + current.filterNot { it.uri == route.uri }).sortedByDescending { it.createdAtMs }
        writeLocked(next)
    }

    override fun delete(uri: String) {
        val current = readLocked()
        val next = current.filterNot { it.uri == uri }
        if (next.size != current.size) writeLocked(next)
    }

    override fun clear() {
        val target = file()
        fileSystem.delete(target, mustExist = false)
        fileSystem.delete(target.parent!! / "${target.name}.new", mustExist = false)
    }

    private fun readLocked(): List<PrivateRouteRecord> {
        val target = file()
        val size = fileSystem.metadataOrNull(target)?.size ?: return emptyList()
        if (size > MAX_CACHE_BYTES) return emptyList()
        val text =
            runCatching { fileSystem.source(target).buffer().use { it.readUtf8() } }.getOrNull()
                ?: return emptyList()
        val decoded =
            runCatching { json.decodeFromString<PrivateRouteIndex>(text) }.getOrNull()
                ?: return emptyList()
        return decoded.routes.sortedByDescending { it.createdAtMs }
    }

    private fun writeLocked(routes: List<PrivateRouteRecord>) {
        val target = file()
        fileSystem.createDirectories(target.parent!!)
        val side = target.parent!! / "${target.name}.new"
        val encoded = json.encodeToString(PrivateRouteIndex(version = 1, routes = routes))
        if (encoded.utf8Size() > MAX_CACHE_BYTES) return
        try {
            fileSystem.sink(side).buffer().use { it.writeUtf8(encoded) }
            fileSystem.atomicMove(side, target)
        } catch (t: Throwable) {
            runCatching { fileSystem.delete(side, mustExist = false) }
            throw t
        }
    }

    @Serializable
    private data class PrivateRouteIndex(
        val version: Int = 1,
        val routes: List<PrivateRouteRecord> = emptyList(),
    )

    private companion object {
        const val MAX_CACHE_BYTES = 8L * 1024 * 1024
    }
}

@Serializable
private data class RouteSpecContent(
    val name: String,
    val activity: String,
    val waypoints: List<PrivateRouteWaypoint>,
    val line: String,
    val distance_m: Long? = null,
    val ascent_m: Long? = null,
    val descent_m: Long? = null,
    val duration_s: Long? = null,
    val recorded: Boolean? = null,
    val note: String? = null,
)

private val specSizeJson = Json { encodeDefaults = false }

/** Canonical `geo:<lat>,<lon>` with at most 5 fraction digits and no `;u=` parameter, matching `pubky-maps-specs`. */
fun formatCanonicalGeoUri(point: GeoPoint): String = "geo:${formatFiveDecimals(point.lat)},${formatFiveDecimals(point.lon)}"

private fun formatFiveDecimals(value: Double): String {
    val scaled = (value * 100_000.0).roundToLong()
    val sign = if (scaled < 0L) "-" else ""
    val mag = abs(scaled)
    val whole = mag / 100_000L
    val frac = (mag % 100_000L).toString().padStart(5, '0').trimEnd('0')
    return if (frac.isEmpty()) "$sign$whole" else "$sign$whole.$frac"
}

private val OSM_ELEMENT_PATTERN = Regex("""^https://www\.openstreetmap\.org/(node|way|relation)/[1-9][0-9]*$""")

/** Returns a spec-valid place reference (`https://www.openstreetmap.org/{node|way|relation}/{id}` or canonical `geo:`). */
fun canonicalRoutePlaceUri(
    rawUri: String?,
    fallbackPoint: GeoPoint,
    normalizeUri: (String) -> String = { it },
): String {
    val normalized = rawUri?.trim()?.takeIf { it.isNotEmpty() }?.let(normalizeUri)
    if (normalized != null && OSM_ELEMENT_PATTERN.matches(normalized)) return normalized
    return formatCanonicalGeoUri(fallbackPoint)
}

internal fun travelModeToActivity(mode: TravelMode): PrivateRouteActivity =
    when (mode) {
        TravelMode.Car -> PrivateRouteActivity.Road
        TravelMode.Bike -> PrivateRouteActivity.Bicycle
        TravelMode.Walk, TravelMode.Transit -> PrivateRouteActivity.Foot
    }

internal fun activityToTravelMode(activity: PrivateRouteActivity): TravelMode =
    when (activity) {
        PrivateRouteActivity.Road -> TravelMode.Car

        PrivateRouteActivity.Bicycle, PrivateRouteActivity.Mtb -> TravelMode.Bike

        PrivateRouteActivity.Hiking,
        PrivateRouteActivity.Foot,
        PrivateRouteActivity.Running,
        PrivateRouteActivity.Horse,
        PrivateRouteActivity.Ski,
        -> TravelMode.Walk
    }

private fun cleanWaypointName(raw: String?): String? =
    raw
        ?.let(::normalizeSavedRouteName)
        ?.takeIf { it.isNotEmpty() }

private fun routeContentJsonLength(
    name: String,
    activity: PrivateRouteActivity,
    waypoints: List<PrivateRouteWaypoint>,
    encodedLine: String,
    distanceMeters: Long?,
    ascentMeters: Long?,
    descentMeters: Long?,
    durationSeconds: Long?,
    recorded: Boolean?,
    note: String?,
): Int =
    specSizeJson
        .encodeToString(
            RouteSpecContent(
                name = name,
                activity = activity.wireName,
                waypoints = waypoints,
                line = encodedLine,
                distance_m = distanceMeters,
                ascent_m = ascentMeters,
                descent_m = descentMeters,
                duration_s = durationSeconds,
                recorded = recorded,
                note = note,
            ),
        ).length

private fun encodeSimplifiedDraft(
    name: String,
    activity: PrivateRouteActivity,
    waypoints: List<PrivateRouteWaypoint>,
    rawPoints: List<GeoPoint>,
    distanceMeters: Long?,
    ascentMeters: Long?,
    descentMeters: Long?,
    durationSeconds: Long?,
    recorded: Boolean?,
): PrivateRouteDraft? {
    if (rawPoints.size < 2 || waypoints.size !in 2..MAX_ROUTE_WAYPOINTS) return null
    val simplified =
        simplifyRoutePoints(rawPoints) { candidate ->
            val encoded = Polyline5.encode(candidate)
            routeContentJsonLength(
                name = name,
                activity = activity,
                waypoints = waypoints,
                encodedLine = encoded,
                distanceMeters = distanceMeters,
                ascentMeters = ascentMeters,
                descentMeters = descentMeters,
                durationSeconds = durationSeconds,
                recorded = recorded,
                note = null,
            ) <= MAX_ROUTE_CONTENT_CHARS
        }
    if (simplified.size < 2) return null
    val line = Polyline5.encode(simplified)
    return PrivateRouteDraft(
        name = name,
        activity = activity,
        waypoints = waypoints,
        line = line,
        distanceMeters = distanceMeters,
        ascentMeters = ascentMeters,
        descentMeters = descentMeters,
        durationSeconds = durationSeconds,
        recorded = recorded,
    )
}

/** Converts a found planned route ([directions]) into a private `route` post draft, simplifying long lines if needed. */
fun toPrivateRouteDraft(
    placeName: String,
    directions: Directions,
    normalizeUri: (String) -> String = { it },
): PrivateRouteDraft? {
    val route = (directions.status as? RouteStatus.Found)?.route ?: return null
    if (!directions.hasGpxLine) return null
    val name = normalizeSavedRouteName(routeGpxName(placeName, directions)).ifEmpty { "Route" }
    val startPoint = route.points.first()
    val endPoint = route.points.last()
    val chosenStartUri = directions.from?.let { canonicalRoutePlaceUri(it.placeUri, it.point, normalizeUri) }
    val chosenStartName = cleanWaypointName(directions.from?.name)
    val destUri = canonicalRoutePlaceUri(directions.placeUri, if (directions.reversed) startPoint else endPoint, normalizeUri)
    val destName = cleanWaypointName(placeName)
    val startWaypoint =
        if (!directions.reversed) {
            PrivateRouteWaypoint(chosenStartUri ?: formatCanonicalGeoUri(startPoint), chosenStartName ?: "Start")
        } else {
            PrivateRouteWaypoint(destUri, destName ?: "Start")
        }
    val endWaypoint =
        if (!directions.reversed) {
            PrivateRouteWaypoint(destUri, destName ?: "End")
        } else {
            PrivateRouteWaypoint(chosenStartUri ?: formatCanonicalGeoUri(endPoint), chosenStartName ?: "End")
        }
    val middleWaypoints =
        directions.stops.take(MAX_ROUTE_WAYPOINTS - 2).map { stop ->
            PrivateRouteWaypoint(
                uri = formatCanonicalGeoUri(stop.point),
                name = cleanWaypointName(stop.name),
            )
        }
    val waypoints = listOf(startWaypoint) + middleWaypoints + endWaypoint
    return encodeSimplifiedDraft(
        name = name,
        activity = travelModeToActivity(directions.mode),
        waypoints = waypoints,
        rawPoints = route.points,
        distanceMeters = route.meters.roundToLong().coerceAtLeast(0L),
        ascentMeters = null,
        descentMeters = null,
        durationSeconds = route.seconds.roundToLong().takeIf { it > 0L },
        recorded = false,
    )
}

/** Converts an opened GPX track ([track]) into a private `route` post draft; returns null for waypoints-only files. */
fun toPrivateRouteDraft(
    track: OpenTrack,
    activity: PrivateRouteActivity = PrivateRouteActivity.Hiking,
    normalizeUri: (String) -> String = { it },
): PrivateRouteDraft? {
    val t = track.track
    val flat = t.lines.flatten()
    if (flat.size < 2) return null
    val name = normalizeSavedRouteName(track.title).ifEmpty { "Track" }
    val startWp = PrivateRouteWaypoint(formatCanonicalGeoUri(flat.first()), "Start")
    val endWp = PrivateRouteWaypoint(formatCanonicalGeoUri(flat.last()), "End")
    val middle =
        t.waypoints.take(MAX_ROUTE_WAYPOINTS - 2).map { wp ->
            PrivateRouteWaypoint(
                uri = formatCanonicalGeoUri(wp.point),
                name = cleanWaypointName(wp.name),
            )
        }
    val climb = if (showsClimb(t)) t.climb else null
    val isRecorded = t.duration != null || t.started != null
    return encodeSimplifiedDraft(
        name = name,
        activity = activity,
        waypoints = listOf(startWp) + middle + endWp,
        rawPoints = flat,
        distanceMeters = t.length.roundToLong().coerceAtLeast(0L),
        ascentMeters = climb?.up?.roundToLong()?.takeIf { it > 0L },
        descentMeters = climb?.down?.roundToLong()?.takeIf { it > 0L },
        durationSeconds = t.duration?.inWholeSeconds?.takeIf { it > 0L },
        recorded = isRecorded,
    )
}

/** Decodes a canonical `geo:<lat>,<lon>` URI to a [GeoPoint], or null when not a `geo:` coordinate URI. */
internal fun parseGeoUriPoint(uri: String): GeoPoint? {
    if (!uri.startsWith("geo:")) return null
    val coords = uri.removePrefix("geo:").substringBefore(';').substringBefore('?')
    val comma = coords.indexOf(',')
    if (comma <= 0) return null
    val lat = coords.substring(0, comma).toDoubleOrNull() ?: return null
    val lon = coords.substring(comma + 1).toDoubleOrNull() ?: return null
    if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
    return GeoPoint(lat, lon)
}

/** Builds GPX 1.1 text from a stored [PrivateRouteRecord], optionally trimming 200 m from both ends. */
fun privateRouteToGpx(
    route: PrivateRouteRecord,
    trimEnds: Boolean = false,
): String? {
    val points = Polyline5.decodeOrNull(route.draft.line) ?: return null
    val middleWaypoints =
        route.draft.waypoints
            .drop(1)
            .dropLast(1)
    val waypoints =
        middleWaypoints.mapNotNull { wp ->
            val point = parseGeoUriPoint(wp.uri) ?: return@mapNotNull null
            GpxWaypoint(
                name = wp.name ?: "Waypoint",
                point = point,
            )
        }
    val trimmed = trimPlannedRouteForShare(points, waypoints, trimEnds) ?: return null
    return GpxWriter.multiSegmentTrack(
        name = route.draft.name,
        lines = trimmed.lines,
        copyright = if (route.draft.recorded == true) null else GpxWriter.OpenStreetMap,
        waypoints = trimmed.waypoints,
    )
}

/** Builds a [SharedFile] for sharing [route] as GPX, optionally trimming 200 m from both ends. */
fun privateRouteShareFile(
    route: PrivateRouteRecord,
    trimEnds: Boolean = false,
): SharedFile? {
    val gpx = privateRouteToGpx(route, trimEnds) ?: return null
    val fallback = if (route.draft.recorded == true) "Track" else "Route"
    return SharedFile(name = gpxFileName(route.draft.name, fallback = fallback), mimeType = GPX_MIME_TYPE, text = gpx)
}

/**
 * Decoded geometry and trim capability derived from a [PrivateRouteRecord] (and the [OriginalGpx] kept
 * on this phone, if any) off the main thread so list publishing stays O(1) for unchanged records.
 */
data class DecodedPrivateGeometry(
    val line: String,
    val waypoints: List<PrivateRouteWaypoint>,
    val originalHash: String?,
    val previewLines: List<List<GeoPoint>>,
    val previewWaypoints: List<GeoPoint>,
    val waypointsCount: Int,
    val canTrimEnds: Boolean,
)

/** Decodes [route]'s polyline (or takes [original]'s) and computes preview points and 200 m end-trim eligibility. */
fun decodePrivateGeometry(
    route: PrivateRouteRecord,
    original: OriginalGpx? = null,
): DecodedPrivateGeometry {
    if (original != null) {
        return DecodedPrivateGeometry(
            line = route.draft.line,
            waypoints = route.draft.waypoints,
            originalHash = original.gpxHash,
            previewLines = original.previewLines,
            previewWaypoints = original.previewWaypoints,
            waypointsCount = original.waypointsCount,
            canTrimEnds = original.canTrimEnds,
        )
    }
    val decoded = Polyline5.decodeOrNull(route.draft.line).orEmpty()
    val preview = downsamplePreviewPoints(decoded)
    val middleWaypoints =
        route.draft.waypoints
            .drop(1)
            .dropLast(1)
    val wpPoints =
        middleWaypoints
            .mapNotNull { wp -> parseGeoUriPoint(wp.uri) }
            .take(MAX_PREVIEW_POINTS)
    return DecodedPrivateGeometry(
        line = route.draft.line,
        waypoints = route.draft.waypoints,
        originalHash = null,
        previewLines = if (preview.size >= 2) listOf(preview) else emptyList(),
        previewWaypoints = wpPoints,
        waypointsCount = middleWaypoints.size,
        canTrimEnds = canTrimGpxEnds(if (decoded.size >= 2) listOf(decoded) else emptyList()),
    )
}

/** Geometry of [route] before it is decoded: no preview and no cut, so no polyline is decoded on the caller's thread. */
fun undecodedPrivateGeometry(route: PrivateRouteRecord): DecodedPrivateGeometry =
    DecodedPrivateGeometry(
        line = route.draft.line,
        waypoints = route.draft.waypoints,
        originalHash = null,
        previewLines = emptyList(),
        previewWaypoints = emptyList(),
        waypointsCount = 0,
        canTrimEnds = false,
    )

/**
 * Converts a [PrivateRouteRecord] (plus [pending] outbox status and its [decoded] geometry) to a
 * [SavedRoute] row. A route whose original GPX file is kept on this phone is a track, like one kept
 * on the phone alone, whether or not the file has times.
 */
fun privateRouteToSavedRoute(
    route: PrivateRouteRecord,
    pending: Boolean = false,
    decoded: DecodedPrivateGeometry = decodePrivateGeometry(route),
): SavedRoute {
    val track = route.draft.recorded == true || decoded.originalHash != null
    return SavedRoute(
        id = PRIVATE_ROUTE_ID_PREFIX + route.id,
        name = route.draft.name,
        kind = if (track) SavedRouteKind.Track else SavedRouteKind.Planned,
        mode = if (track) null else activityToTravelMode(route.draft.activity),
        meters = route.draft.distanceMeters?.toDouble() ?: 0.0,
        seconds = route.draft.durationSeconds?.toDouble(),
        climbUpMeters = route.draft.ascentMeters?.toDouble(),
        climbDownMeters = route.draft.descentMeters?.toDouble(),
        waypointsCount = decoded.waypointsCount,
        previewLines = decoded.previewLines,
        previewWaypoints = decoded.previewWaypoints,
        savedAt = route.createdAtMs,
        gpxHash = route.gpxHash ?: decoded.originalHash,
        routeSignature = route.routeSignature,
        uri = route.uri,
        kept = Kept.Private,
        pending = pending,
        canTrimEnds = decoded.canTrimEnds,
    )
}

/**
 * Converts a queued [PrivateRouteRecord] to a lightweight [SavedRoute] summary without decoding its
 * full polyline or running end-trim checks on the caller's thread.
 */
fun privateRouteQueuedSummary(route: PrivateRouteRecord): SavedRoute =
    privateRouteToSavedRoute(route = route, pending = true, decoded = undecodedPrivateGeometry(route))

/** The pubky that owns the private route at [uri] (`pubky://<pubky>/priv/...`), or null for another address. */
internal fun privateRouteOwner(uri: String): String? =
    uri
        .removePrefix("pubky://")
        .takeIf { it.length < uri.length }
        ?.substringBefore('/')
        ?.takeIf { it.isNotEmpty() }

/** Clips [raw] safely within 1..100 characters for route names. */
internal fun clipRouteName(raw: String): String {
    val clean = normalizeSavedRouteName(raw)
    return clean.take(cutEnd(clean, MAX_SAVED_ROUTE_NAME)).trim()
}
