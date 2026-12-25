package to.pubky.maps.search

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.formatCoordinate
import kotlin.math.min

/**
 * How much a kind of place stands out, as map apps weigh it: a mountain or a stadium is what most
 * people mean by its name; a bus stop is named after the place it serves.
 */
enum class Prominence(
    val factor: Double,
) {
    /** Transit stops, platforms, signposts, information boards: named after something else. */
    Minor(0.5),
    Ordinary(1.0),

    /** Towns and districts, peaks, museums, stadiums, zoos, universities, monuments. */
    Landmark(1.15),
}

/**
 * Which places a search lists, once the map's view is known ([SearchArea.view]); the user picks it
 * with the chips over the results ([SearchState.scope]).
 */
enum class SearchScope {
    /** The places in view first, then up to [SearchRanking.MIN_ELSEWHERE] kept for places elsewhere. */
    AreaFirst,

    /** Only the places in view, as many as [SearchRanking.MAX_RESULTS]. */
    ThisArea,

    /** The best matches wherever they are, in score order, as one list. */
    Everywhere,
}

/** One row of the results: the place, and what the ranking knew about it. */
data class SearchResult(
    val place: PlaceRef,
    /** Position in Photon's answer (0 first), null when Photon did not list it. */
    val photonRank: Int? = null,
    /** Position in Pinakes' answer (0 first), null when Pinakes did not list it. */
    val pinakesRank: Int? = null,
    /** Public Pubky collections holding the place (Pinakes). */
    val collections: Int = 0,
    /** How prominent this kind of place is, see [Prominence]. */
    val prominence: Prominence = Prominence.Ordinary,
    /** What kind of place it is, for its icon. */
    val kind: PlaceKind = PlaceKind.Other,
    val score: Double = 0.0,
    /**
     * The place's OSM `opening_hours` as an offline area keeps them for its element, for the row's
     * "Open · Closes 18:00"; null when no downloaded area keeps hours for it. A place page whose Pinakes
     * card has OSM details shows the card's hours instead, which may be newer than the area's last fetch.
     */
    val openingHours: String? = null,
    /**
     * Whether the place lies inside the map in view when it was searched ([SearchArea.view]); null
     * when the view was not known, and then the results are one list.
     */
    val inView: Boolean? = null,
    /**
     * The words of the place's other names (its name in other languages, its short name), as
     * [normalizeForMatch] writes them, when a downloaded region's search file gave them: "geneva
     * genf" for Genève, which a search for "geneva" then matches as it would the name.
     */
    val otherWords: String? = null,
    /** When it takes place, for an event Pinakes listed: its row says it instead of its kind. */
    val event: EventTime? = null,
) {
    /** True when people referenced the place on Pubky (Pinakes knows it). */
    val onPubky: Boolean get() = pinakesRank != null
}

/**
 * Merges Photon's and Pinakes' answers (and the offline maps' places, asked when Photon cannot be
 * reached) and orders them.
 *
 * Merge: a Pinakes card and a Photon result that are the same OpenStreetMap element become one row
 * that keeps the Pinakes card (its link, name and point) and Photon's address and category; an
 * offline place adds its category to the Pinakes card of its element the same way.
 *
 * Ranking, every part from 0 to 1:
 * - text: how the title matches the query: equal 1.0, starts with it as whole words 0.9, holds
 *   every query word as a whole word 0.8, starts with it inside a word 0.75, every query word starts
 *   a word of the title 0.7, the title holds it 0.5, title and address together hold every word 0.4,
 *   anything else a source returned 0.2 (accents and case ignored);
 * - near: 1 / (1 + distance / scale), scale = the map's centre-to-corner distance (1 km to 1000 km),
 *   so a place one screen away counts half;
 * - order: 1 / (1 + position) in the source's own answer, the better of the two sources;
 * - social: 0 for places nobody referenced on Pubky, else 0.5 plus up to 0.5 for public collections
 *   holding it (full at 5).
 *
 * score = (0.55 text + 0.25 near + 0.20 order) x prominence + 0.15 social, prominence from
 * [Prominence] (0.5, 1 or 1.15). Text leads because a search names what it wants; a nearby, socially
 * known or prominent place wins among similar matches; a far exact match ("lugano" seen from Zürich)
 * still beats a near weak one.
 *
 * With the map's view known, the places inside it come first, each part in score order (so the far
 * exact match beats a near weak one among the places elsewhere, and any place in view lists above
 * both): at most
 * [MAX_RESULTS] rows, of which up to [MIN_ELSEWHERE] stay for places elsewhere, so a search shows
 * what is on screen and still what it may have meant further away ([SearchScope.AreaFirst]). The
 * user can narrow that to the places in view ([SearchScope.ThisArea]: up to [MAX_RESULTS] of them,
 * none elsewhere) or widen it to the best matches wherever they are ([SearchScope.Everywhere]: score
 * order alone, each row still marked in view or not).
 *
 * A search for events ([isEventSearch]) has no score: Pinakes' events alone, soonest first, then by
 * name, split by the view as above.
 */
object SearchRanking {
    const val TEXT_WEIGHT = 0.55
    const val NEAR_WEIGHT = 0.25
    const val ORDER_WEIGHT = 0.20
    const val SOCIAL_WEIGHT = 0.15
    const val COLLECTIONS_FOR_FULL_SOCIAL = 5

    /** At most this many rows are shown. */
    const val MAX_RESULTS = 15

    /** Rows kept for places outside the view when there are that many, however many are inside. */
    const val MIN_ELSEWHERE = 5

    fun rank(
        query: String,
        area: SearchArea,
        photon: List<PhotonPlace>,
        pinakes: List<PinakesPlace>,
        offline: List<OfflinePlace> = emptyList(),
        scope: SearchScope = SearchScope.AreaFirst,
        filters: SearchFilters = SearchFilters(),
    ): List<SearchResult> {
        val tagSearch = parseTagSearch(query)
        val ranked =
            when {
                isEventSearch(query) || tagSearch?.eventsOnly == true || filters.type == SearchTypeFilter.Events -> {
                    // What a search for events asks is when: soonest first, and only events, each its own
                    // row with its own link, never merged into its venue's OSM element.
                    merge(emptyList(), pinakes.filter { it.event != null }.map { it.copy(osm = null) }.distinctBy { it.uri })
                        .sortedWith(compareBy<SearchResult> { it.event?.start }.thenBy { it.place.title })
                }

                tagSearch != null || filters.tags.isNotEmpty() -> {
                    val q = normalizeForMatch(tagSearch?.text ?: if (tagSearch == null) query else "")
                    val byType = if (filters.type == SearchTypeFilter.Places) pinakes.filter { it.event == null } else pinakes
                    // Events tagged on Pubky keep their own row and never merge into their venue's OSM element.
                    val cards = byType.map { if (it.event != null) it.copy(osm = null) else it }.distinctBy { it.uri }
                    merge(photon, cards, offline)
                        .map { it.copy(score = score(q, area, it)) }
                        .sortedWith(
                            compareBy<SearchResult> { it.place.source == PlaceSource.Overture }
                                .thenByDescending { it.score }
                                .thenBy { it.place.title },
                        ).withoutRepeatedStops()
                }

                else -> {
                    val q = normalizeForMatch(query)
                    val byType = if (filters.type == SearchTypeFilter.Places) pinakes.filter { it.event == null } else pinakes
                    merge(photon, byType, offline)
                        .map { it.copy(score = score(q, area, it)) }
                        .sortedWith(
                            compareBy<SearchResult> { it.place.source == PlaceSource.Overture }
                                .thenByDescending { it.score }
                                .thenBy { it.place.title },
                        ).withoutRepeatedStops()
                }
            }
        val view = area.view ?: return ranked.take(MAX_RESULTS)
        val marked = ranked.map { row -> row.copy(inView = row.place.point?.let(view::contains) == true) }
        when (scope) {
            SearchScope.ThisArea -> {
                return marked.filter { it.inView == true }.take(MAX_RESULTS)
            }

            SearchScope.Everywhere -> {
                return marked.take(MAX_RESULTS)
            }

            SearchScope.AreaFirst -> {}
        }
        val (inside, outside) = marked.partition { it.inView == true }
        val shownInside = inside.take(MAX_RESULTS - min(outside.size, MIN_ELSEWHERE))
        return shownInside + outside.take(MAX_RESULTS - shownInside.size)
    }

    internal fun merge(
        photon: List<PhotonPlace>,
        pinakes: List<PinakesPlace>,
        offline: List<OfflinePlace> = emptyList(),
    ): List<SearchResult> {
        // Several Pinakes cards can be one OSM element (its OSM card and its Wikidata card): the OSM
        // card speaks for it, else the better ranked one.
        val pinakesByOsm = LinkedHashMap<OsmId, PinakesPlace>()
        val pinakesOther = ArrayList<PinakesPlace>()
        for (card in pinakes) {
            val osm = card.osm
            if (osm == null) {
                pinakesOther += card
                continue
            }
            val held = pinakesByOsm[osm]
            pinakesByOsm[osm] =
                when {
                    held == null -> {
                        card
                    }

                    held.uri != osm.url && card.uri == osm.url -> {
                        card.copy(
                            rank = held.rank,
                            collections = maxOf(card.collections, held.collections),
                        )
                    }

                    else -> {
                        held.copy(collections = maxOf(card.collections, held.collections))
                    }
                }
        }
        val rows = ArrayList<SearchResult>()
        val photonOsm = photon.mapNotNull { it.osm }.toSet()
        for (place in photon) {
            val card = place.osm?.let { pinakesByOsm[it] }
            rows += if (card != null) merged(place, card) else fromPhoton(place)
        }
        val offlineOsm = HashSet<OsmId>()
        val pinakesOtherByUri = pinakesOther.associateBy { it.uri }
        val handledPinakesUris = HashSet<String>()
        for (place in offline) {
            if (place.overtureId != null) {
                val ovUri = place.uri
                val card = ovUri?.let { pinakesOtherByUri[it] }
                if (card != null && handledPinakesUris.add(ovUri)) {
                    rows +=
                        fromOverture(place).copy(
                            pinakesRank = card.rank,
                            collections = card.collections,
                        )
                } else {
                    rows += fromOverture(place)
                }
                continue
            }
            val osm = place.osm
            if (osm != null && (osm in photonOsm || !offlineOsm.add(osm))) continue
            val card = osm?.let { pinakesByOsm[it] }
            rows += if (card != null) merged(place, card) else fromOffline(place)
        }
        for ((osm, card) in pinakesByOsm) if (osm !in photonOsm && osm !in offlineOsm) rows += fromPinakes(card)
        for (card in pinakesOther) if (card.uri !in handledPinakesUris) rows += fromPinakes(card)
        return rows
    }

    private fun fromOverture(place: OfflinePlace): SearchResult {
        val target = place.uri
        val key = target ?: place.overtureId?.let { "overture:$it" } ?: geoUri(place.point)
        return SearchResult(
            place =
                PlaceRef(
                    uri = key,
                    name = place.name,
                    point = place.point,
                    osm = null,
                    source = PlaceSource.Overture,
                    zoom = PLACE_ZOOM,
                    address = place.address,
                    locality = place.locality,
                    category = place.category,
                    overtureId = place.overtureId,
                    hasPubkyUri = target != null,
                ),
            prominence = Prominence.Ordinary,
            kind = overturePlaceKindOf(place.value),
            otherWords = place.otherWords,
        )
    }

    private fun fromPhoton(place: PhotonPlace) =
        SearchResult(
            place =
                PlaceRef(
                    uri = place.osm?.url ?: geoUri(place.point),
                    name = place.title,
                    point = place.point,
                    osm = place.osm,
                    source = PlaceSource.Photon,
                    zoom = zoomFor(place.type),
                    address = place.address,
                    category = categoryOf(place.osmKey, place.osmValue, place.type),
                ),
            photonRank = place.rank,
            prominence = prominenceOf(place.osmKey, place.osmValue),
            kind = placeKindOf(place.osmKey, place.osmValue, place.type),
        )

    private fun fromPinakes(card: PinakesPlace) =
        SearchResult(
            place =
                PlaceRef(
                    uri = card.osm?.url ?: card.uri,
                    name = card.name,
                    point = card.point,
                    osm = card.osm,
                    source = PlaceSource.Pinakes,
                    zoom = PLACE_ZOOM,
                    category = card.type?.let(::schemaTypeLabel),
                ),
            pinakesRank = card.rank,
            collections = card.collections,
            prominence = prominenceOf(card.type),
            kind = placeKindOf(card.typePath),
            event = card.event,
        )

    private fun fromOffline(place: OfflinePlace) =
        SearchResult(
            place =
                PlaceRef(
                    uri = place.osm?.url ?: geoUri(place.point),
                    name = place.name,
                    point = place.point,
                    osm = place.osm,
                    source = PlaceSource.Map,
                    zoom = zoomFor(place.photonType),
                    address = place.address,
                    locality = place.locality,
                    category = place.category,
                ),
            prominence = prominenceOf(place.key, place.value),
            kind = placeKindOf(place.key, place.value, place.photonType),
            otherWords = place.otherWords,
        )

    /** A Pinakes card with the category and kind the offline map gives its element. */
    private fun merged(
        place: OfflinePlace,
        card: PinakesPlace,
    ): SearchResult {
        val row = fromPinakes(card)
        return row.copy(
            place =
                row.place.copy(
                    zoom = zoomFor(place.photonType),
                    address = row.place.address ?: place.address,
                    locality = place.locality,
                    category = place.category ?: row.place.category,
                ),
            prominence = prominenceOf(place.key, place.value),
            kind = placeKindOf(place.key, place.value, place.photonType).takeIf { it != PlaceKind.Other } ?: row.kind,
            otherWords = place.otherWords,
        )
    }

    private fun merged(
        place: PhotonPlace,
        card: PinakesPlace,
    ) = SearchResult(
        place =
            PlaceRef(
                // The OSM link: a place picked on our map is tagged on its OSM link.
                uri = card.osm?.url ?: card.uri,
                name = card.name ?: place.title,
                point = card.point,
                osm = card.osm,
                source = PlaceSource.Pinakes,
                zoom = zoomFor(place.type),
                address = place.address,
                category = categoryOf(place.osmKey, place.osmValue, place.type) ?: card.type?.let(::schemaTypeLabel),
            ),
        photonRank = place.rank,
        pinakesRank = card.rank,
        collections = card.collections,
        prominence = prominenceOf(place.osmKey, place.osmValue),
        kind = placeKindOf(place.osmKey, place.osmValue, place.type).takeIf { it != PlaceKind.Other } ?: placeKindOf(card.typePath),
    )

    internal fun score(
        normalizedQuery: String,
        area: SearchArea,
        result: SearchResult,
    ): Double {
        val place = result.place
        val text = maxOf(textMatch(normalizedQuery, place.title, place.address ?: place.locality), otherNameMatch(normalizedQuery, result))
        val near = place.point?.let { 1.0 / (1.0 + distanceMeters(area.centre, it) / area.proximityScaleMeters) } ?: 0.0
        val order = listOfNotNull(result.photonRank, result.pinakesRank).maxOfOrNull { 1.0 / (1.0 + it) } ?: 0.0
        val social =
            if (result.onPubky) {
                0.5 + 0.5 * min(1.0, result.collections.toDouble() / COLLECTIONS_FOR_FULL_SOCIAL)
            } else {
                0.0
            }
        return (TEXT_WEIGHT * text + NEAR_WEIGHT * near + ORDER_WEIGHT * order) * result.prominence.factor + SOCIAL_WEIGHT * social
    }

    /**
     * How well the query matches [result] by the words of its other names together with its name's:
     * as [textMatch] grades whole words and starts of words of a name (0.8 and 0.7), 0 when it does
     * not or the result has no other names.
     */
    private fun otherNameMatch(
        normalizedQuery: String,
        result: SearchResult,
    ): Double {
        val other =
            result.otherWords
                ?.split(' ')
                ?.filter { it.isNotEmpty() }
                .orEmpty()
        if (other.isEmpty() || normalizedQuery.isEmpty()) return 0.0
        val queryWords = normalizedQuery.split(' ')
        val words = other + normalizeForMatch(result.place.title).split(' ')
        return when {
            queryWords.all { it in words } -> 0.8
            queryWords.all { w -> words.any { it.startsWith(w) } } -> 0.7
            else -> 0.0
        }
    }

    /** How well [title] (and [address]) match the normalized query, 0.2 to 1. */
    internal fun textMatch(
        normalizedQuery: String,
        title: String,
        address: String?,
    ): Double {
        if (normalizedQuery.isEmpty()) return 0.0
        val t = normalizeForMatch(title)
        val queryWords = normalizedQuery.split(' ')
        val titleWords = t.split(' ')
        return when {
            t == normalizedQuery -> 1.0

            t.startsWith("$normalizedQuery ") -> 0.9

            queryWords.all { it in titleWords } -> 0.8

            t.startsWith(normalizedQuery) -> 0.75

            queryWords.all { w -> titleWords.any { it.startsWith(w) } } -> 0.7

            normalizedQuery in t -> 0.5

            address != null &&
                normalizeForMatch("$title $address").split(' ').let { words ->
                    queryWords.all { w -> words.any { it.startsWith(w) } }
                }
            -> 0.4

            else -> 0.2
        }
    }
}

/** The category of a platform: a platform repeats any stop of its name. */
private const val PLATFORM = "Platform"

/** Stops of one name and kind closer than this are one stop (its platforms and poles). */
private const val SAME_STOP_METERS = 150.0

/**
 * Drops a transit stop, platform or signpost that repeats a better ranked one of the same name and
 * category (a platform repeats any stop of its name) within [SAME_STOP_METERS]: OSM maps one stop as
 * several platforms and poles, map apps show the stop once. Places people use on Pubky always stay.
 */
internal fun List<SearchResult>.withoutRepeatedStops(): List<SearchResult> {
    val kept = ArrayList<SearchResult>(size)
    for (row in this) {
        val point = row.place.point
        val repeat =
            row.prominence == Prominence.Minor &&
                !row.onPubky &&
                point != null &&
                kept.any { k ->
                    k.prominence == Prominence.Minor &&
                        (k.place.category == row.place.category || PLATFORM in setOf(k.place.category, row.place.category)) &&
                        normalizeForMatch(k.place.title) == normalizeForMatch(row.place.title) &&
                        k.place.point?.let { distanceMeters(it, point) <= SAME_STOP_METERS } == true
                }
        if (!repeat) kept += row
    }
    return kept
}

/** The zoom a place is shown at, from Photon's kind: a country whole, a street, a building close. */
internal fun zoomFor(photonType: String?): Double =
    when (photonType) {
        "country" -> 5.0
        "state" -> 8.0
        "county" -> 10.0
        "city" -> 12.0
        "district", "locality" -> 14.0
        "street" -> 16.0
        else -> PLACE_ZOOM
    }

internal const val PLACE_ZOOM = 17.0

private fun geoUri(point: GeoPoint): String = "geo:${formatCoordinate(point.lat)},${formatCoordinate(point.lon)}"

/** OSM tags of things named after the place they serve: a "Zoo" bus stop is not the zoo. */
private val MINOR_TAGS: Map<String, Set<String>?> =
    mapOf(
        "highway" to setOf("bus_stop", "platform", "stop", "street_lamp", "milestone"),
        "railway" to setOf("platform", "tram_stop", "stop", "subway_entrance", "platform_edge"),
        "public_transport" to setOf("platform", "stop_position", "stop_area", "pole"),
        "information" to null,
        "amenity" to setOf("bicycle_rental", "parking_entrance", "taxi", "car_sharing", "vending_machine"),
        "tourism" to setOf("information"),
        "entrance" to null,
    )

/** OSM tags of landmarks: what a name alone usually means. */
private val LANDMARK_TAGS: Map<String, Set<String>?> =
    mapOf(
        "place" to setOf("city", "town", "village", "suburb", "quarter", "borough", "island"),
        "natural" to setOf("peak", "volcano", "glacier", "bay", "beach"),
        "tourism" to setOf("attraction", "museum", "zoo", "theme_park", "aquarium", "gallery"),
        "historic" to setOf("castle", "monument", "memorial", "ruins", "archaeological_site"),
        "leisure" to setOf("stadium", "park", "nature_reserve"),
        "amenity" to setOf("university", "theatre"),
        "aeroway" to setOf("aerodrome"),
        "waterway" to setOf("river", "waterfall"),
    )

private fun Map<String, Set<String>?>.has(
    key: String,
    value: String?,
): Boolean = containsKey(key) && (this[key] == null || value in this[key].orEmpty())

internal fun prominenceOf(
    key: String?,
    value: String?,
): Prominence =
    when {
        key == null -> Prominence.Ordinary
        MINOR_TAGS.has(key, value) -> Prominence.Minor
        LANDMARK_TAGS.has(key, value) -> Prominence.Landmark
        else -> Prominence.Ordinary
    }

/** The same for a Pinakes card's schema.org type. */
internal fun prominenceOf(schemaType: String?): Prominence =
    when (schemaType) {
        in MINOR_SCHEMA_TYPES -> Prominence.Minor
        in LANDMARK_SCHEMA_TYPES -> Prominence.Landmark
        else -> Prominence.Ordinary
    }

private val MINOR_SCHEMA_TYPES = setOf("BusStop", "BusStation")
private val LANDMARK_SCHEMA_TYPES =
    setOf(
        "City",
        "Museum",
        "Zoo",
        "StadiumOrArena",
        "Mountain",
        "LandmarksOrHistoricalBuildings",
        "TouristAttraction",
        "CollegeOrUniversity",
    )

/** A short label for a place's OSM tag ("Museum", "Bus stop", "Street", "Bakery"; see [TAG_LABELS]). */
internal fun categoryOf(
    key: String?,
    value: String?,
    photonType: String?,
): String? {
    if (key == null || value == null) return null
    return when {
        key == "highway" && photonType == "street" -> "Street"
        key == "place" -> humanize(value)
        "$key/$value" in TAG_LABELS -> TAG_LABELS.getValue("$key/$value")
        key == "building" && value == "yes" -> "Building"
        key == "shop" && value == "yes" -> "Shop"
        key == "shop" -> "${humanize(value)} shop"
        key == "boundary" -> null
        value == "yes" -> humanize(key)
        else -> humanize(value)
    }
}

/** "bus_stop" -> "Bus stop". */
private fun humanize(tag: String): String = tag.replace('_', ' ').trim().replaceFirstChar { it.uppercaseChar() }

/** "CafeOrCoffeeShop" -> "Cafe or coffee shop", "Museum" -> "Museum". */
internal fun schemaTypeLabel(type: String): String? {
    if (type == "Place" || type == "Thing") return null
    val words = type.split(Regex("(?<=[a-z])(?=[A-Z])")).filter { it.isNotEmpty() }
    return words.mapIndexed { i, w -> if (i == 0) w else w.lowercase() }.joinToString(" ")
}

/**
 * Text as the ranking compares it: lower case, accents removed (ü as u, ß as ss), punctuation as
 * spaces, single spaces.
 */
fun normalizeForMatch(text: String): String {
    if (text.isEmpty()) return ""
    val out = StringBuilder(text.length)
    var needSpace = false
    var hasWord = false

    fun beforeWordChar() {
        if (needSpace && hasWord) out.append(' ')
        needSpace = false
        hasWord = true
    }

    fun appendAsciiOrSpace(c: Char): Boolean {
        val lower = if (c in 'A'..'Z') (c + 32) else c
        if (lower in 'a'..'z' || lower in '0'..'9') {
            beforeWordChar()
            out.append(lower)
            return true
        }
        return false
    }

    var allAscii = true
    for (i in text.indices) {
        val c = text[i]
        if (c >= '\u0080') {
            allAscii = false
            break
        }
        if (!appendAsciiOrSpace(c)) needSpace = true
    }
    if (!allAscii) {
        out.setLength(0)
        needSpace = false
        hasWord = false
        for (c in text.lowercase()) {
            if (c < '\u0080') {
                if (!appendAsciiOrSpace(c)) needSpace = true
                continue
            }
            val folded = FOLDS[c]
            when {
                folded != null -> {
                    beforeWordChar()
                    out.append(folded)
                }

                c.isLetterOrDigit() -> {
                    beforeWordChar()
                    out.append(c)
                }

                else -> {
                    needSpace = true
                }
            }
        }
    }
    return out.toString()
}

/**
 * Whether [normalized] (already passed through [normalizeForMatch]) has a word starting with
 * [prefix], where [prefix] is a single non-empty normalized word (no spaces).
 */
internal fun hasNormalizedWordStartingWith(
    normalized: String,
    prefix: String,
): Boolean {
    if (normalized.isEmpty() || prefix.isEmpty()) return false
    if (normalized.startsWith(prefix)) return true
    var i = 0
    while (true) {
        val space = normalized.indexOf(' ', i)
        if (space < 0) return false
        val start = space + 1
        if (normalized.startsWith(prefix, startIndex = start)) return true
        i = start
    }
}

private val FOLDS: Map<Char, String> =
    buildMap {
        fun fold(
            chars: String,
            to: String,
        ) = chars.forEach { put(it, to) }
        fold("àáâãäåāăą", "a")
        fold("çćĉċč", "c")
        fold("ďđ", "d")
        fold("èéêëēĕėęě", "e")
        fold("ĝğġģ", "g")
        fold("ìíîïĩīĭįı", "i")
        fold("ñńņňŉ", "n")
        fold("òóôõöøōŏő", "o")
        fold("ŕŗř", "r")
        fold("śŝşšș", "s")
        fold("ţťŧț", "t")
        fold("ùúûüũūŭůűų", "u")
        fold("ýÿŷ", "y")
        fold("źżž", "z")
        put('ß', "ss")
        put('æ', "ae")
        put('œ', "oe")
        put('ł', "l")
    }
