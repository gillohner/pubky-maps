package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.encodeURLParameter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerUrl
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.net.ResponseLimits
import to.pubky.maps.net.getLimited
import to.pubky.maps.search.SearchJson
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.readSearchTextOrThrow
import kotlin.math.roundToInt

/** Fetches open reviews for a place from the user's Mangrove server list (`mangrove.reviews`). */
fun interface MangroveSource {
    /**
     * Fetches open reviews for [subject], filtering out reviews whose OSM id conflicts with
     * [osm]. Returns `SourceAnswer.Answered(emptyList())` when none exist, and
     * [SourceAnswer.Unreachable] when every server of the list failed.
     */
    suspend fun reviews(
        subject: String,
        osm: OsmId?,
    ): SourceAnswer<List<MangroveReview>>
}

/**
 * [MangroveSource] over HTTP using Mangrove's `GET /reviews` endpoint on the user's Mangrove
 * server list.
 */
class HttpMangrove(
    private val client: HttpClient,
    private val servers: () -> List<String>,
) : MangroveSource {
    private val fallback = ServerFallback()

    override suspend fun reviews(
        subject: String,
        osm: OsmId?,
    ): SourceAnswer<List<MangroveReview>> =
        fallback.first(servers()) { server ->
            val url = mangroveReviewsUrl(server, subject)
            val body =
                client.getLimited(url, ResponseLimits.SMALL_API_BYTES, block = {
                    header(HttpHeaders.Accept, "application/json")
                }) { response ->
                    if (response.status == HttpStatusCode.NotFound) null else response.readSearchTextOrThrow(ResponseLimits.SMALL_API_BYTES)
                } ?: return@first emptyList()
            withContext(Dispatchers.Default) { parseMangroveReviews(body, osm) }
        }
}

private const val MANGROVE_GEO_UNCERTAINTY_METERS = 50
private const val MANGROVE_REVIEWS_LIMIT = 50

/**
 * Builds the Mangrove `sub` query URI for [place] and [card], or null when the place must not be
 * sent off the phone (private/meaningless points such as [PlaceSource.Coordinates], foraging cells,
 * uncarded `geo:` links, uncarded web links, Overture places without a stored `place.uri`,
 * non-pinned views, search queries, unfollowed short links) or lacks an identifiable target.
 */
fun mangroveSubjectFor(
    place: PlaceRef,
    card: PlaceCardInfo?,
): String? {
    if (place.source == PlaceSource.Coordinates || place.source == PlaceSource.FuelPrice) return null
    if (place.source == PlaceSource.Overture && !place.hasPubkyUri) return null
    if (place.pointIsView || place.query != null || place.shortLinkUnfollowed) return null
    val isPubliclyKnown =
        place.osm != null ||
            card != null ||
            place.source == PlaceSource.Photon ||
            place.source == PlaceSource.Pinakes ||
            place.source == PlaceSource.Overture
    if (!isPubliclyKnown) return null
    val point = place.point ?: card?.point
    val name =
        (card?.name ?: place.name)
            ?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("Dropped pin", ignoreCase = true) }
    if (point != null && name != null) {
        val lat = formatCoordinate(point.lat)
        val lon = formatCoordinate(point.lon)
        val encodedName = name.encodeURLParameter(spaceToPlus = false)
        return "geo:$lat,$lon?q=$encodedName&u=$MANGROVE_GEO_UNCERTAINTY_METERS"
    }
    if (place.osm == null && point == null && card != null) {
        return httpLink(place.uri)
    }
    return null
}

/** Builds the `GET /reviews` request URL on [server] for [subject]. */
internal fun mangroveReviewsUrl(
    server: String,
    subject: String,
): String =
    URLBuilder(server)
        .apply {
            appendPathSegments("reviews")
            parameters.append("sub", subject)
            parameters.append("limit", MANGROVE_REVIEWS_LIMIT.toString())
            parameters.append("latest_edits_only", "true")
        }.buildString()

/** Web page URL showing the reviews of [subject] on Mangrove. */
fun mangroveSubjectWebUrl(subject: String): String =
    "${ServerDefaults.MANGROVE_WEB_URL}/list?sub=${subject.encodeURLParameter(spaceToPlus = false)}"

/** Licence page URL for a Mangrove review's SPDX [license] identifier. */
fun mangroveLicenseUrl(license: String): String =
    when (license.uppercase()) {
        "CC-BY-4.0" -> ServerDefaults.CC_BY_4_URL
        "CC-BY-SA-4.0" -> ServerDefaults.CC_BY_SA_4_URL
        "CC-BY-SA-3.0" -> ServerDefaults.CC_BY_SA_3_URL
        else -> "${ServerDefaults.MANGROVE_WEB_URL}/terms"
    }

/**
 * Formats Mangrove's 0–100 rating on a 1–5 star scale (`rating / 25 + 1`, per the Mangrove Review
 * Standard and `mangrove-reviews-js` `ratingToStars`) to one decimal place (e.g. `0` -> `"1.0"`,
 * `75` -> `"4.0"`, `80` -> `"4.2"`).
 */
fun formatMangroveRating(ratingOutOf100: Double): String {
    val stars = ratingOutOf100.coerceIn(0.0, 100.0) / 25.0 + 1.0
    val tenths = (stars * 10.0).roundToInt()
    return "${tenths / 10}.${tenths % 10}"
}

/** Formats Mangrove's 0–100 integer rating on a 1–5 star scale (e.g. `0` -> `"1.0"`, `75` -> `"4.0"`). */
fun formatMangroveRating(ratingOutOf100: Int): String = formatMangroveRating(ratingOutOf100.toDouble())

/** Distinct credit lines (`"Mangrove, CC BY 4.0"` -> licence URL) for [reviews], preserving order. */
fun mangroveCreditEntries(reviews: List<MangroveReview>): List<Pair<String, String>> =
    reviews
        .map { it.license }
        .distinct()
        .map { license -> "Mangrove, ${licenceText(license)}" to mangroveLicenseUrl(license) }

/** Parses an OSM tag value in Mangrove metadata (`"node/1924110438/8"` or `"way/123"`) into [OsmId]. */
internal fun parseMangroveOsmId(raw: String?): OsmId? {
    val parts = raw?.trim()?.split('/')?.takeIf { it.size in 2..3 } ?: return null
    val type =
        when (parts[0]) {
            "node" -> OsmType.Node
            "way" -> OsmType.Way
            "relation" -> OsmType.Relation
            else -> return null
        }
    val id = parts[1].toLongOrNull()?.takeIf { it > 0L } ?: return null
    return OsmId(type, id)
}

/** Parses Mangrove's `GET /reviews` JSON response, keeping only active, valid reviews matching [placeOsm]. */
fun parseMangroveReviews(
    json: String,
    placeOsm: OsmId? = null,
): List<MangroveReview> {
    val dto = SearchJson.decodeFromString(MangroveReviewsDto.serializer(), json)
    return dto.reviews
        .mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val payload = obj["payload"] as? JsonObject ?: return@mapNotNull null
            if ((payload["rating"] as? JsonPrimitive)?.isString == true) return@mapNotNull null
            if ((payload["iat"] as? JsonPrimitive)?.isString == true) return@mapNotNull null
            val item =
                try {
                    SearchJson.decodeFromJsonElement(MangroveReviewItemDto.serializer(), obj)
                } catch (_: SerializationException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
            item?.toReview(placeOsm)
        }.distinctBy { it.signature }
        .sortedByDescending { it.writtenAtMillis }
}

private fun MangroveReviewItemDto.toReview(placeOsm: OsmId?): MangroveReview? {
    val sig = signature.trim().ifEmpty { return null }
    val action = payload.action?.trim()?.lowercase()
    if (action != null && action != "edit") return null
    if (payload.iat <= 0L) return null
    val sub = payload.sub.trim().ifEmpty { return null }
    val meta = payload.metadata
    if (placeOsm != null) {
        val reviewOsm = parseMangroveOsmId(meta?.osmId)
        if (reviewOsm != null && reviewOsm != placeOsm) return null
    }
    val rating = payload.rating?.coerceIn(0, 100)
    val opinion = payload.opinion?.trim()?.ifEmpty { null }
    if (rating == null && opinion == null) return null
    val author =
        meta?.nickname?.trim()?.ifEmpty { null }
            ?: meta?.preferredUsername?.trim()?.ifEmpty { null }
            ?: listOfNotNull(
                meta?.givenName?.trim()?.ifEmpty { null },
                meta?.familyName?.trim()?.ifEmpty { null },
            ).joinToString(" ").ifEmpty { null }
    val license =
        meta?.license?.trim()?.takeIf { it.isNotEmpty() }?.let {
            if (it.startsWith("cc-", ignoreCase = true)) it.uppercase() else it
        } ?: "CC-BY-4.0"
    val images =
        payload.images.orEmpty().mapNotNull { image ->
            val src = httpLink(image.src)?.takeIf { it.startsWith("https://", ignoreCase = true) } ?: return@mapNotNull null
            MangroveReviewImage(url = src, label = image.label?.trim()?.ifEmpty { null })
        }
    return MangroveReview(
        signature = sig,
        subject = sub,
        author = author,
        rating = rating,
        opinion = opinion,
        writtenAtMillis = payload.iat * 1000L,
        license = license,
        images = images,
        affiliated = meta?.isAffiliated == true,
        generated = meta?.isGenerated == true,
    )
}

/** Host used by Mangrove's own uploaded review photos; only photos here auto-load without a tap. */
internal const val MANGROVE_PHOTO_HOST = "files.mangrove.reviews"

/** Host of [url] when it is a valid `https://` address; null otherwise. */
internal fun mangrovePhotoHost(url: String): String? {
    if (!url.startsWith("https://", ignoreCase = true)) return null
    val parsed = ServerUrl.parse(url.substringBefore('#')) as? ServerUrl.Valid
    if (parsed != null) return parsed.host
    val authority =
        url
            .substringAfter("://", "")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
    if ('@' in authority || '\\' in authority) return null
    val host =
        if (authority.startsWith('[')) {
            authority.substringBefore(']') + ']'
        } else {
            authority.substringBefore(':')
        }
    return host.lowercase().ifEmpty { null }
}

/** Whether [url] is hosted by Mangrove itself on standard HTTPS and may auto-load without user tap. */
internal fun isAutoLoadedMangrovePhotoUrl(url: String): Boolean {
    val parsed = ServerUrl.parse(url.substringBefore('#')) as? ServerUrl.Valid ?: return false
    return parsed.origin == "https://$MANGROVE_PHOTO_HOST"
}

@Serializable
private data class MangroveReviewsDto(
    val reviews: List<JsonElement> = emptyList(),
)

@Serializable
private data class MangroveReviewItemDto(
    val signature: String = "",
    val payload: MangrovePayloadDto,
)

@Serializable
private data class MangrovePayloadDto(
    val iat: Long = 0,
    val sub: String = "",
    val rating: Int? = null,
    val opinion: String? = null,
    val action: String? = null,
    val metadata: MangroveMetadataDto? = null,
    val images: List<MangroveImageDto>? = null,
)

@Serializable
private data class MangroveMetadataDto(
    val nickname: String? = null,
    @SerialName("preferred_username") val preferredUsername: String? = null,
    @SerialName("given_name") val givenName: String? = null,
    @SerialName("family_name") val familyName: String? = null,
    val license: String? = null,
    @SerialName("osm_id") val osmId: String? = null,
    @SerialName("is_affiliated") val isAffiliated: Boolean? = null,
    @SerialName("is_generated") val isGenerated: Boolean? = null,
)

@Serializable
private data class MangroveImageDto(
    val src: String? = null,
    val label: String? = null,
)
