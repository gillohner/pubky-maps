package to.pubky.maps.search

import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.formatCoordinate
import to.pubky.maps.place.validTimeZoneId
import to.pubky.maps.write.LabelResult
import to.pubky.maps.write.tagLabel
import kotlin.time.Instant

/**
 * A place card Pinakes found: a place someone referenced on Pubky. [rank] is its position in Pinakes'
 * answer, 0 first; Pinakes ranks by how well the name matches, then by how much people use the place
 * (and, with a viewer, by what the people they follow referenced). A search for a kind of place
 * matches no name ([pinakesSearchUrl]'s category), so its cards rank by use alone.
 */
data class PinakesPlace(
    val uri: String,
    val name: String?,
    val point: GeoPoint,
    /** The schema.org type, e.g. `Museum`, `CafeOrCoffeeShop`. */
    val type: String?,
    /** The OpenStreetMap element this card is, from its link, its other spellings or an exact "also on" link. */
    val osm: OsmId?,
    /** How many public Pubky collections hold the place. */
    val collections: Int,
    val rank: Int,
    /** The type and its ancestors, root first (`Thing`, `Place`, `CivicStructure`, `Museum`). */
    val typePath: List<String> = emptyList(),
    /** When it takes place, for a card of an event (its type an `Event`) whose start Pinakes knows. */
    val event: EventTime? = null,
    /** What the stays in a bare `geo:` spot's Posts say, for a spot an Overnight search found ([StaySpotSource]). */
    val stay: StaySummary? = null,
)

/** One tag facet Pinakes returned for a search (`facets.tags`), with how many matching cards carry it. */
data class PinakesTagFacet(
    val label: String,
    val count: Int,
)

/** Pinakes' decoded search response: the matching cards with points, and the tag facets over the matching set. */
data class PinakesAnswer(
    val items: List<PinakesPlace> = emptyList(),
    val tagFacets: List<PinakesTagFacet> = emptyList(),
)

/** Shared by the search parsers: unknown fields are expected, both APIs grow. */
internal val SearchJson = Json { ignoreUnknownKeys = true }

/**
 * Pinakes' search URL on [server]: places matching [query] within the area's radius, or with
 * [within] inside that box (Pinakes takes `bbox` or `near`, not both). With a [category] (one tag of
 * a kind of place the query names, [searchCategoryOf]) it asks for the places of that OSM tag
 * (`category=amenity/cafe`) in place of the text: Pinakes' text search reads names and
 * descriptions, so "cafes" finds no café whose name lacks the word. With [tags] (`#tag` search) it
 * filters to cards tagged with all of them (`tags=`, `match=all` when several) across [type]
 * (default `Place`, `Place,Event` for `#tag` searches). With a [viewer] (the signed-in user's pubky
 * id), places the people they follow referenced rank higher (`boost=following`, which leaves nothing
 * out).
 */
fun pinakesSearchUrl(
    server: String,
    query: String,
    area: SearchArea,
    viewer: String?,
    limit: Int = RESULTS_PER_SOURCE,
    within: GeoBox? = null,
    category: OsmTag? = null,
    tags: List<String> = emptyList(),
    type: String = PLACE_TYPE,
    facet: String? = null,
): String =
    URLBuilder(server)
        .apply {
            appendPathSegments("v1", "search")
            if (category != null) {
                parameters.append("category", "${category.key}/${category.value}")
            } else if (query.isNotEmpty() || tags.isEmpty()) {
                parameters.append("q", query)
            }
            if (tags.isNotEmpty()) {
                parameters.append("tags", tags.joinToString(","))
                if (tags.size > 1) parameters.append("match", "all")
            }
            parameters.append("type", type)
            if (facet != null) parameters.append("facet", facet)
            if (within != null) {
                parameters.append("bbox", within.parameter())
            } else {
                parameters.append("near", "${formatCoordinate(area.centre.lat)},${formatCoordinate(area.centre.lon)}")
                parameters.append("radius", area.pinakesRadiusMeters.toString())
            }
            parameters.append("limit", limit.toString())
            if (viewer != null) {
                parameters.append("boost", "following")
                parameters.append("viewer", viewer)
            }
        }.buildString()

private const val PLACE_TYPE = "Place"

/** Reads Pinakes' search answer (cards with points and valid tag facets). */
fun parsePinakesAnswer(json: String): PinakesAnswer {
    val decoded = SearchJson.decodeFromString(PinakesResponse.serializer(), json)
    val items =
        decoded.items.mapIndexedNotNull { index, card ->
            val point = card.point?.let { geoPointOrNull(it.lat, it.lon) } ?: return@mapIndexedNotNull null
            PinakesPlace(
                uri = card.uri,
                name = card.name?.trim()?.ifEmpty { null },
                point = point,
                type = card.type,
                osm = card.osmId(),
                collections = card.collections,
                rank = index,
                typePath = card.typePath,
                event = card.eventTime(),
            )
        }
    val tagFacets =
        mergeTagFacets(
            listOf(
                decoded.facets?.tags.orEmpty().mapNotNull { entry ->
                    if (entry.count <= 0) return@mapNotNull null
                    val label = (tagLabel(entry.label) as? LabelResult.Valid)?.label ?: return@mapNotNull null
                    if ('#' in label) return@mapNotNull null
                    PinakesTagFacet(label, entry.count)
                },
            ),
        )
    return PinakesAnswer(items, tagFacets)
}

/** Reads Pinakes' search answer. Cards without a point cannot be shown on the map and are dropped. */
fun parsePinakes(json: String): List<PinakesPlace> = parsePinakesAnswer(json).items

/** The card's [EventTime]: only an event's, and only with a start Pinakes could read (RFC 3339). */
private fun PinakesCard.eventTime(): EventTime? {
    if (!isEventType(type, typePath)) return null
    val start = start?.let(Instant::parseOrNull) ?: return null
    return EventTime(start, end?.let(Instant::parseOrNull), site?.trim()?.ifEmpty { null }, zone = validTimeZoneId(tz))
}

/** Whether a Pinakes card of [type] (with its ancestors [typePath]) is an event: schema.org's `Event` or a kind of it. */
internal fun isEventType(
    type: String?,
    typePath: List<String>,
): Boolean = EVENT_TYPE in typePath || type == EVENT_TYPE

private const val EVENT_TYPE = "Event"

/**
 * The answers for each tag of a kind of place ([pinakesSearchUrl]'s category) as one list: each card
 * once at its best position, the cards in order of their position in their own answer, so the first
 * of every tag come before the second of any.
 */
internal fun mergeCategoryAnswers(answers: List<List<PinakesPlace>>): List<PinakesPlace> {
    if (answers.size == 1) return answers.single()
    val best = LinkedHashMap<String, PinakesPlace>()
    for (card in answers.flatten()) {
        val held = best[card.uri]
        if (held == null || card.rank < held.rank) best[card.uri] = card
    }
    return best.values.sortedBy { it.rank }
}

/** Merges tag facet lists by keeping the highest count per label, ordered most common then alphabetically. */
internal fun mergeTagFacets(lists: List<List<PinakesTagFacet>>): List<PinakesTagFacet> {
    val merged = LinkedHashMap<String, Int>()
    for (list in lists) {
        for (facet in list) {
            if (facet.count <= 0) continue
            val held = merged[facet.label]
            if (held == null || facet.count > held) merged[facet.label] = facet.count
        }
    }
    return merged.entries
        .map { PinakesTagFacet(it.key, it.value) }
        .sortedWith(compareByDescending<PinakesTagFacet> { it.count }.thenBy { it.label })
}

private val OSM_ELEMENT_URL = Regex("^https?://(?:www\\.)?openstreetmap\\.org/(node|way|relation)/([0-9]{1,18})/?$")

/** The OpenStreetMap element an `https://www.openstreetmap.org/{type}/{id}` link names (any spelling). */
fun osmIdFromUrl(url: String): OsmId? {
    val match = OSM_ELEMENT_URL.matchEntire(url.trim()) ?: return null
    val id = match.groupValues[2].toLongOrNull()?.takeIf { it > 0 } ?: return null
    val type =
        when (match.groupValues[1]) {
            "node" -> OsmType.Node
            "way" -> OsmType.Way
            else -> OsmType.Relation
        }
    return OsmId(type, id)
}

/**
 * The OSM element of a card: its own link, then the links people used for it, then an exact "also on"
 * link (a Wikidata card whose item names the element). A "maybe" link is a hint, never an identity.
 */
private fun PinakesCard.osmId(): OsmId? =
    osmIdFromUrl(uri)
        ?: refs.firstNotNullOfOrNull { osmIdFromUrl(it) }
        ?: alsoOn.filter { it.kind != "maybe" }.firstNotNullOfOrNull { osmIdFromUrl(it.uri) }

@Serializable
private data class PinakesResponse(
    val items: List<PinakesCard> = emptyList(),
    val facets: PinakesFacets? = null,
)

@Serializable
private data class PinakesFacets(
    val tags: List<PinakesTagFacetJson> = emptyList(),
)

@Serializable
private data class PinakesTagFacetJson(
    val label: String,
    val count: Int = 0,
)

@Serializable
private data class PinakesCard(
    val uri: String,
    val type: String? = null,
    @SerialName("type_path") val typePath: List<String> = emptyList(),
    val name: String? = null,
    val point: PinakesPoint? = null,
    val refs: List<String> = emptyList(),
    @SerialName("also_on") val alsoOn: List<PinakesAlsoOn> = emptyList(),
    val collections: Int = 0,
    /** An event's start, end and IANA time zone (RFC 3339 / tzdb), null on other cards. */
    val start: String? = null,
    val end: String? = null,
    val tz: String? = null,
    /** The service the link is on ("Meetup", "OpenStreetMap"). */
    val site: String? = null,
)

@Serializable
private data class PinakesPoint(
    val lat: Double,
    val lon: Double,
)

@Serializable
private data class PinakesAlsoOn(
    val uri: String,
    val kind: String? = null,
)
