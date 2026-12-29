package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.appendPathSegments
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.net.ResponseLimits
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.getSearchText
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** A street-level photo that shows a place, from a Panoramax instance. */
data class StreetPhoto(
    val id: String,
    /** A small copy (500 px wide) for the place page. */
    val thumbnailUrl: String,
    /** Where the photo opens: the Panoramax viewer of the instance that holds it. */
    val viewerUrl: String,
    /** Who took it, as Panoramax names them; null when it names nobody. */
    val author: String?,
    /** When it was taken, as "Apr 2024"; null when the answer has no date. */
    val taken: String?,
    /** Its licence as Panoramax names it ("CC-BY-SA-4.0", "etalab-2.0"); null when none is given. */
    val licence: String?,
    /** The licence's text. */
    val licenceUrl: String?,
    /** The copy the app's viewer shows: the instance's standard one (2048 px wide), else the thumbnail. */
    val photoUrl: String = thumbnailUrl,
    /**
     * A 360° photo (equirectangular, twice as wide as high) with a larger copy, which the viewer turns
     * around; one with only a thumbnail (Panoramax crops a 360° one's to its front) is shown flat.
     */
    val panorama: Boolean = false,
    /** Where it was taken; null when the answer does not say. */
    val point: GeoPoint? = null,
    /** Where the camera looked (a 360° photo's middle), in degrees from north; null when the answer does not say. */
    val heading: Double? = null,
    /** The sequence (one walk or drive) the photo is part of; null when the answer does not say. */
    val sequence: String? = null,
    /** The photos before and after it in its sequence, with where they were taken: the street view's steps. */
    val links: List<StreetLink> = emptyList(),
    /** How wide a flat photo sees, in degrees; null when the answer does not say. */
    val fieldOfView: Double? = null,
    /** Its width over its height, from the camera's sensor; null when the answer does not say. */
    val aspect: Double? = null,
    /** Origin of a non-public Panoramax server that returned this photo (`null` for public HTTPS servers). */
    val sourceOrigin: String? = null,
)

/** A photo one step away from the one shown: before or after it in its sequence, or on another sequence close by. */
data class StreetLink(
    val id: String,
    val point: GeoPoint,
    val kind: StreetLinkKind,
)

enum class StreetLinkKind { Next, Previous, Other }

/** What the Panoramax servers answered for one place. */
sealed interface StreetPhotosAnswer {
    /** A server answered; [photos] is empty when it holds none that show the place. */
    data class Found(
        val photos: List<StreetPhoto>,
    ) : StreetPhotosAnswer

    /** No server of the list answered. */
    data object Unreachable : StreetPhotosAnswer
}

/** Street-level photos that show a place. */
fun interface StreetPhotos {
    suspend fun near(point: GeoPoint): StreetPhotosAnswer
}

/**
 * Panoramax over HTTP: asks the servers of the list in order ([servers] is read at every question, so
 * a settings change applies to the next place) for the photos that look at [GeoPoint] or are 360°
 * around it, and moves to the next server when one fails (no connection, timeout, error status, an
 * answer it cannot read; a 429 is skipped until its Retry-After). An answer with no photos is an
 * answer: the next server is not asked.
 */
class HttpPanoramax(
    private val client: HttpClient,
    private val servers: () -> List<String>,
) : StreetPhotos {
    private val fallback = ServerFallback()

    override suspend fun near(point: GeoPoint): StreetPhotosAnswer =
        when (
            val answer =
                fallback.first(servers()) { server ->
                    val text =
                        client.getSearchText(
                            panoramaxSearchUrl(server, point),
                            ResponseLimits.SMALL_API_BYTES,
                            accept = "application/geo+json",
                        )
                    withContext(Dispatchers.Default) { parsePanoramaxSearch(text, server) }
                }
        ) {
            is SourceAnswer.Answered -> StreetPhotosAnswer.Found(answer.value)
            SourceAnswer.Unreachable -> StreetPhotosAnswer.Unreachable
        }
}

/**
 * Panoramax' search for photos of the place at [point] on [server]: from 3 to [PHOTO_DISTANCE_M] metres
 * away (a shop front seen from across the street; closer, the camera stood on the place), with the
 * place within 60° of where the camera looked ("recognisable in a human field of view", the API's
 * documentation says; its default 30° leaves out most photos taken along a street), nearest first.
 */
fun panoramaxSearchUrl(
    server: String,
    point: GeoPoint,
): String =
    URLBuilder(server)
        .apply {
            appendPathSegments("api", "search")
            parameters.append("place_position", "${point.lon},${point.lat}")
            parameters.append("place_distance", "3-$PHOTO_DISTANCE_M")
            parameters.append("place_fov_tolerance", "60")
            parameters.append("limit", "$PHOTOS_ASKED")
        }.buildString()

/**
 * Reads Panoramax' search answer from [server]: at most [MAX_STREET_PHOTOS] photos in the server's
 * order, one per sequence (the frames of one walk or drive past the place look nearly the same),
 * leaving out a photo without an id or a web address for its thumbnail ([parsePanoramaxFeature]).
 */
fun parsePanoramaxSearch(
    json: String,
    server: String,
): List<StreetPhoto> {
    val root = PanoramaxJson.parseToJsonElement(json).jsonObject
    val features = root["features"]?.jsonArray ?: throw IllegalArgumentException("Not a Panoramax search answer")
    val origin = originOf(server)
    val sequences = HashSet<String>()
    val photos = ArrayList<StreetPhoto>()
    for (element in features) {
        if (photos.size == MAX_STREET_PHOTOS) break
        val photo = parsePanoramaxFeature(element as? JsonObject ?: continue, origin) ?: continue
        if (photo.sequence != null && !sequences.add(photo.sequence)) continue
        photos += photo
    }
    return photos
}

/**
 * Every photo of a Panoramax answer from [server] (a search by ids, or around a point), in the
 * server's order, each with its sequence's steps; a photo without an id or a thumbnail is left out.
 */
fun parsePanoramaxPhotos(
    json: String,
    server: String,
): List<StreetPhoto> {
    val root = PanoramaxJson.parseToJsonElement(json).jsonObject
    val features = root["features"]?.jsonArray ?: throw IllegalArgumentException("Not a Panoramax search answer")
    val origin = originOf(server)
    return features.mapNotNull { (it as? JsonObject)?.let { feature -> parsePanoramaxFeature(feature, origin) } }
}

/**
 * One photo of a Panoramax answer, from the server at [origin]; null without a safe id or a web
 * address for its thumbnail. A photo opens in the viewer of the instance that holds it (the
 * federation's answer names it as `via`; an instance holds its own photos).
 */
private fun parsePanoramaxFeature(
    feature: JsonObject,
    origin: String?,
): StreetPhoto? {
    // Ids are UUIDs; anything else would not be safe in an address.
    val id = feature.string("id")?.takeIf { PhotoId.matches(it) } ?: return null
    val properties = feature["properties"] as? JsonObject ?: JsonObject(emptyMap())
    val assets = feature["assets"] as? JsonObject
    val thumbnail =
        ((assets?.get("thumb") as? JsonObject)?.string("href") ?: properties.string("geovisio:thumbnail"))
            ?.let { photoLink(it, origin) }
            ?: return null
    val photo = (assets?.get("sd") as? JsonObject)?.string("href")?.let { photoLink(it, origin) } ?: thumbnail
    val links = (feature["links"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    val via = links.firstOrNull { it.string("rel") == "via" }?.string("href")?.let(::originOf)
    val viewer = via ?: origin ?: return null
    val producer =
        (feature["providers"] as? JsonArray)
            .orEmpty()
            .mapNotNull { it as? JsonObject }
            .firstOrNull { provider ->
                (provider["roles"] as? JsonArray).orEmpty().any {
                    (it as? JsonPrimitive)?.contentOrNull ==
                        "producer"
                }
            }?.string("name")
    val orientation = properties["pers:interior_orientation"] as? JsonObject
    val steps =
        links.mapNotNull { link ->
            val kind =
                when (link.string("rel")) {
                    "next" -> StreetLinkKind.Next
                    "prev" -> StreetLinkKind.Previous
                    else -> return@mapNotNull null
                }
            val stepId = link.string("id")?.takeIf { PhotoId.matches(it) } ?: return@mapNotNull null
            val at = pointOf(link["geometry"]) ?: return@mapNotNull null
            StreetLink(stepId, at, kind)
        }
    return StreetPhoto(
        id = id,
        thumbnailUrl = thumbnail,
        viewerUrl = "$viewer/#focus=pic&pic=$id",
        author = (producer ?: properties.string("geovisio:producer"))?.trim()?.takeIf { it.isNotEmpty() },
        taken = properties.string("datetime")?.let(::monthOf),
        licence = properties.string("license")?.trim()?.takeIf { it.isNotEmpty() },
        licenceUrl = links.firstOrNull { it.string("rel") == "license" }?.string("href")?.let(::httpLink),
        photoUrl = photo,
        // Without its larger copy a 360° photo has only its thumbnail, a crop of its front: shown flat.
        panorama = photo != thumbnail && orientation?.number("field_of_view") == 360.0,
        point = pointOf(feature["geometry"]),
        heading = properties.number("view:azimuth")?.takeIf { it.isFinite() },
        sequence = feature.string("collection")?.takeIf { PhotoId.matches(it) },
        links = steps,
        fieldOfView = orientation?.number("field_of_view")?.takeIf { it > 0 && it < 360 },
        aspect = aspectOf(orientation?.get("sensor_array_dimensions")),
        sourceOrigin = origin?.takeIf { photoLink(it) == null },
    )
}

/** The initial great-circle bearing from [from] to [to], in degrees from north (0 to 360). */
internal fun bearingOf(
    from: GeoPoint,
    to: GeoPoint,
): Double {
    val radians = PI / 180
    val lat1 = from.lat * radians
    val lat2 = to.lat * radians
    val dLon = (to.lon - from.lon) * radians
    val y = sin(dLon) * cos(lat2)
    val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
    return (atan2(y, x) / radians + 360) % 360
}

/**
 * A licence as its authors write it: "CC-BY-SA-4.0" as "CC BY-SA 4.0", the French state's
 * "etalab-2.0" (Licence Ouverte) as "Etalab 2.0"; other names as given.
 */
fun licenceName(licence: String): String {
    Regex("""etalab-(\d+(?:\.\d+)?)""", RegexOption.IGNORE_CASE).matchEntire(licence)?.let { return "Etalab ${it.groupValues[1]}" }
    val cc = Regex("""CC-([A-Z-]+)-(\d+(?:\.\d+)?)""").matchEntire(licence) ?: return licence
    return "CC ${cc.groupValues[1]} ${cc.groupValues[2]}"
}

/** Formatted [licenceName] for non-blank [licence] tags, or null when absent or blank. */
internal fun licenceLabel(licence: String?): String? = licence?.trim()?.takeIf { it.isNotEmpty() }?.let(::licenceName)

/** The place whose street-level photos are shown, and what Panoramax answered for it. */
data class StreetPhotosState(
    val point: GeoPoint,
    val photos: List<StreetPhoto> = emptyList(),
    /** No server has answered yet. */
    val loading: Boolean = true,
    /** No server of the list answered. */
    val failed: Boolean = false,
)

/**
 * The street-level photos of the open place, for the life of the process (a rotation keeps them):
 * [open] asks [source] for a place's point once, and keeps the answers of the last
 * [KEPT_ANSWERS] places, so going back to one does not ask again; an outage is not kept, the next
 * opening asks again. Every server failing marks [ServicePart.StreetPhotos] in [health] for this
 * page, and an answer or closing the place takes back this page's outage only: the map's photo layer
 * reports its own.
 */
class StreetPhotosController(
    private val source: StreetPhotos,
    private val scope: CoroutineScope,
    private val health: ServiceHealth? = null,
) {
    private val mutableState = MutableStateFlow<StreetPhotosState?>(null)
    val state: StateFlow<StreetPhotosState?> = mutableState.asStateFlow()

    private val kept = LinkedHashMap<GeoPoint, List<StreetPhoto>>()
    private var job: Job? = null

    init {
        // The map's Try again asks for the open place's photos again.
        health?.whenTriedAgain(ServicePart.StreetPhotos) {
            val failed = mutableState.value?.takeIf { it.failed } ?: return@whenTriedAgain false
            open(failed.point)
            true
        }
    }

    /** Shows the photos of the place at [point]; null closes them. */
    fun open(point: GeoPoint?) {
        if (point == null) return close()
        val current = mutableState.value
        if (current?.point == point && !current.failed) return
        job?.cancel()
        kept.remove(point)?.let { photos ->
            // Put back last: the answers kept are those of the places opened last.
            kept[point] = photos
            mutableState.value = StreetPhotosState(point, photos, loading = false)
            return
        }
        mutableState.value = StreetPhotosState(point)
        job =
            scope.launch {
                val answer =
                    try {
                        source.near(point)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Not a server's failure (the fallback takes those, e.g. the list could not be
                        // read): no photos, asked again at the next opening, the app goes on.
                        mutableState.value = StreetPhotosState(point, loading = false, failed = true)
                        return@launch
                    }
                when (answer) {
                    is StreetPhotosAnswer.Found -> {
                        kept.remove(point)
                        kept[point] = answer.photos
                        if (kept.size > KEPT_ANSWERS) kept.remove(kept.keys.first())
                        mutableState.value = StreetPhotosState(point, answer.photos, loading = false)
                        health?.recovered(ServicePart.StreetPhotos, reporter = this@StreetPhotosController)
                    }

                    StreetPhotosAnswer.Unreachable -> {
                        mutableState.value = StreetPhotosState(point, loading = false, failed = true)
                        health?.failed(ServicePart.StreetPhotos, reporter = this@StreetPhotosController)
                    }
                }
            }
    }

    fun close() {
        job?.cancel()
        job = null
        mutableState.value = null
        // Takes back only this page's outage: the map's photo layer may still find no server.
        health?.recovered(ServicePart.StreetPhotos, reporter = this)
    }
}

/** At most this many photos of one place: a row of them on the page. */
const val MAX_STREET_PHOTOS = 6

/** Asked for more than shown, since frames of one sequence are left out but the first. */
private const val PHOTOS_ASKED = 30

/** How far from the place a photo may be taken, in metres. */
private const val PHOTO_DISTANCE_M = 40

private const val KEPT_ANSWERS = 32

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** "2024-04-29T16:54:30+00:00" as "Apr 2024"; null when it is no such date. */
internal fun monthOf(datetime: String): String? {
    val match = Regex("""(\d{4})-(\d{2})-.*""").matchEntire(datetime) ?: return null
    val month = MONTHS.getOrNull(match.groupValues[2].toInt() - 1) ?: return null
    return "$month ${match.groupValues[1]}"
}

/**
 * [href] when the app may load it as a photo by itself, else null: an HTTPS address of a server with
 * a public name, so that an answer cannot make the phone ask itself or its network (`localhost`, an
 * IP address, a name of the local network). What the server at [origin] names on itself is taken as
 * it is: the user may list one of their own.
 */
internal fun photoLink(
    href: String,
    origin: String? = null,
): String? {
    val link = httpLink(href) ?: return null
    if (origin != null && originOf(link) == origin) return link
    if (!link.startsWith("https://")) return null
    val host = runCatching { Url(link).host }.getOrNull()?.removeSuffix(".")?.lowercase() ?: return null
    // Written in plain ASCII: a browser reads other dots ("a。localhost") and letters as these.
    if (!host.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '.' }) return null
    if (host.split('.').any { it.isEmpty() }) return null
    val end = host.substringAfterLast('.', "")
    // The end of a public name is never a number; that of an IPv4 address always is, however it is written.
    return link.takeIf { end.firstOrNull()?.isLetter() == true && end !in LOCAL_NAMES }
}

/** What names of the phone itself and of its network end in. */
private val LOCAL_NAMES = setOf("localhost", "local", "internal", "lan", "home", "arpa")

/** The scheme, host and port of a valid web address; null for anything else. */
internal fun originOf(url: String): String? {
    val clean = httpLink(url) ?: return null
    return runCatching { Url(clean) }
        .getOrNull()
        ?.takeIf { it.host.isNotEmpty() }
        ?.let { URLBuilder(protocol = it.protocol, host = it.host.lowercase(), port = it.specifiedPort).buildString().trimEnd('/') }
}

private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull

private fun JsonObject.number(key: String): Double? = (get(key) as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull

/** A GeoJSON point's place; null for anything else. */
internal fun pointOf(geometry: JsonElement?): GeoPoint? {
    val point = geometry as? JsonObject ?: return null
    if (point.string("type") != "Point") return null
    val coordinates = (point["coordinates"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull } ?: return null
    if (coordinates.size < 2) return null
    val (lon, lat) = coordinates
    if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
    return GeoPoint(lat, lon)
}

private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()

/** A photo's width over its height from its sensor's `[width, height]` in pixels; null for anything else. */
private fun aspectOf(dimensions: JsonElement?): Double? {
    val sizes = (dimensions as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.doubleOrNull } ?: return null
    if (sizes.size != 2 || sizes.any { it <= 0 || !it.isFinite() }) return null
    return sizes[0] / sizes[1]
}

private val PhotoId = Regex("[A-Za-z0-9-]{1,64}")

private val PanoramaxJson = Json { ignoreUnknownKeys = true }
