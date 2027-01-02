package to.pubky.maps.place

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OpenedLink
import to.pubky.maps.links.OsmId

/** Where a place shown on the map came from. */
enum class PlaceSource {
    /** A Pinakes card (from a link Pinakes knows). */
    Pinakes,

    /** The text of a map link alone: Pinakes did not know it or could not be reached. */
    LinkText,

    /** A Photon search result (an OpenStreetMap place or address) that Pinakes does not know. */
    Photon,

    /**
     * A point of the user's own, asked of no server: coordinates they typed or pasted, a pin they
     * dropped on the map, a waypoint of a GPX file they opened (one linked to an OpenStreetMap place
     * is [Map]), or such a point they saved, reopened from its badge or the Saved page.
     */
    Coordinates,

    /**
     * A place tapped on the map: on the base map (its OpenStreetMap element), one of the user's
     * saved places other than a point saved from its own page (that one is [Coordinates]), or a GPX
     * waypoint linked to an OpenStreetMap place.
     */
    Map,

    /** An offline place from a region's Overture Maps places file (`<region>.overture.db`). */
    Overture,

    /** An official fuel-price station that did not match an OpenStreetMap fuel station. */
    FuelPrice,

    /** An unmatched EV charging location from a live national charger status feed (e.g. NDW Netherlands). */
    ChargerStatus,
}

/**
 * A place the map shows, as the rest of the app refers to it. [uri] is the place's URI in Pubky data:
 * for a place opened from a link, the link as the user had it.
 */
data class PlaceRef(
    val uri: String,
    val name: String?,
    val point: GeoPoint?,
    val osm: OsmId?,
    val source: PlaceSource,
    /** The zoom the place should be shown at, when its link asked for one. */
    val zoom: Double? = null,
    /** Search text, for a link that searches instead of naming a point. */
    val query: String? = null,
    /** True when the place is shown from its link alone because a network step failed. */
    val offline: Boolean = false,
    /** The link was a short link that could not be followed (the network failed). */
    val shortLinkUnfollowed: Boolean = false,
    /** [point] is only the centre of a map view or of a search, not the place itself. */
    val pointIsView: Boolean = false,
    /** The postal address, one line ("Heimplatz 1, 8001 Zürich"), when a source knows it. */
    val address: String? = null,
    /** What kind of place it is, in words ("Museum", "Street"), when a source says. */
    val category: String? = null,
    /**
     * The district and town it lies in ("Hottingen, Zürich"), from the offline map's labels, shown
     * where an [address] is when there is none.
     */
    val locality: String? = null,
    /**
     * What the file the place came from says of it (a GPX waypoint's description), shown on its page
     * where a card's text goes; null for a place from anywhere else.
     */
    val description: String? = null,
    /** Overture Maps GERS id when [source] is [PlaceSource.Overture], for loading details and hiding stale places. */
    val overtureId: String? = null,
    /**
     * Whether [uri] is a real Pubky / Pinakes target URI. False for an Overture place whose file
     * holds `NULL` `uri` (shares both website and point with another place): [uri] is its local
     * Overture key, Pinakes and Nexus are not asked, and write actions stay hidden.
     */
    val hasPubkyUri: Boolean = true,
    /**
     * When and where the event takes place, from a search result before its card loads (or when the
     * card cannot be read); null for places.
     */
    val event: CardEvent? = null,
    /** OpenStreetMap tags carried from Overpass or offline search until a Pinakes card loads. */
    val facts: Map<String, String> = emptyMap(),
    /** True when [facts] came from a source that queried EV charger `socket:*` tags. */
    val askedPlugs: Boolean = false,
) {
    /** True when [point] is the place, so the map pins it: not a map view, not a search near it. */
    val pinned: Boolean get() = point != null && !pointIsView && query == null

    /** True when the link only shows part of the map (no name, no search): the map moves, no card. */
    val viewOnly: Boolean get() = pointIsView && name == null && query == null

    /**
     * True when a missing plug may be said ("Plug not known"): [facts] came from a source that asked for
     * `socket:*` tags, or hold one. An `amenity` alone is no proof: the Motorhomes layer keeps `amenity` but
     * never asks for plugs, so its `sanitary_dump_station;charging_station` has no plugs to miss.
     */
    internal val plugsAsked: Boolean get() = askedPlugs || facts.keys.any { it.startsWith("socket:") }

    /** What the place is called on screen: its name, else the search text, else its coordinates. */
    val title: String
        get() {
            val named = resolveAddressPlaceName(name = name, address = address, category = category)
            return named ?: query ?: point?.let { "${formatCoordinate(it.lat)}, ${formatCoordinate(it.lon)}" } ?: uri
        }
}

private val BARE_HOUSE_NUMBER = Regex("""^\d{1,5}(?:\s?[a-zA-Z]|[-/]\d{1,5}[a-zA-Z]?)?$""")

private val POI_OR_TRANSIT_OSM_KEYS =
    setOf(
        "amenity",
        "shop",
        "tourism",
        "leisure",
        "office",
        "craft",
        "historic",
        "railway",
        "public_transport",
    )

private val NON_ADDRESS_EXTRA_KEYS = setOf("highway", "man_made", "aeroway", "natural", "waterway")

private val ADDRESS_PLACE_VALUES = setOf("house", "plot", "postcode")

private val BUILDING_OR_ADDRESS_CATEGORIES =
    setOf("house", "building", "address", "apartments", "residential", "detached", "terrace", "semi-detached house")

private val BUILDING_OR_ADDRESS_SCHEMA_TYPES =
    setOf("Place", "Thing", "Residence", "House", "SingleFamilyResidence", "Apartment")

/** True when [name] is only a house number such as `"22"`, `"22a"`, `"22/1"` or `"22-24"`. */
internal fun isBareHouseNumber(name: String?): Boolean {
    val trimmed = name?.trim()?.ifEmpty { null } ?: return false
    return BARE_HOUSE_NUMBER.matches(trimmed)
}

/**
 * True when a feature's OSM/schema metadata describes an address or building rather than a named
 * POI or transit feature (`amenity`, `shop`, `tourism`, `leisure`, `office`, `craft`, `historic`,
 * `railway`, `public_transport`, or transit/road `highway`).
 */
internal fun isAddressOrBuildingPlace(
    facts: Map<String, String> = emptyMap(),
    osmKey: String? = null,
    osmValue: String? = null,
    category: String? = null,
    schemaType: String? = null,
): Boolean {
    if (facts.keys.any { it in POI_OR_TRANSIT_OSM_KEYS || it in NON_ADDRESS_EXTRA_KEYS }) return false
    val factClass = facts["class"]?.trim()?.lowercase()
    val factSubclass = facts["subclass"]?.trim()?.lowercase()
    if (factClass != null && factClass !in BUILDING_OR_ADDRESS_CATEGORIES) return false
    if (factSubclass != null && factClass != "building" && factSubclass !in BUILDING_OR_ADDRESS_CATEGORIES) return false
    if (schemaType != null && schemaType.trim() !in BUILDING_OR_ADDRESS_SCHEMA_TYPES) return false
    val effectiveKey: String?
    val effectiveValue: String?
    if (osmKey != null) {
        effectiveKey = osmKey.trim().lowercase().ifEmpty { null }
        effectiveValue = osmValue?.trim()?.lowercase()?.ifEmpty { null }
    } else if (category != null && '/' in category) {
        effectiveKey =
            category
                .substringBefore('/')
                .trim()
                .lowercase()
                .ifEmpty { null }
        effectiveValue =
            category
                .substringAfter('/')
                .trim()
                .lowercase()
                .ifEmpty { null }
    } else {
        effectiveKey = null
        effectiveValue = null
    }
    if (effectiveKey != null) {
        return effectiveKey == "building" ||
            (effectiveKey == "place" && (effectiveValue == null || effectiveValue in ADDRESS_PLACE_VALUES))
    }
    if (category != null && '/' !in category) {
        return category.trim().lowercase() in BUILDING_OR_ADDRESS_CATEGORIES
    }
    return true
}

/**
 * Replaces a bare house number [name] (such as `"22"`) with `"Street 22"` only when the feature is
 * an address or a building ([isAddressOrBuildingPlace]) and its house number is missing or equals
 * [name].
 */
internal fun resolveAddressPlaceName(
    name: String?,
    street: String? = null,
    houseNumber: String? = null,
    address: String? = null,
    facts: Map<String, String> = emptyMap(),
    osmKey: String? = null,
    osmValue: String? = null,
    category: String? = null,
    schemaType: String? = null,
): String? {
    val raw = name?.trim()?.ifEmpty { null } ?: return null
    if (!isBareHouseNumber(raw)) return name
    if (!isAddressOrBuildingPlace(facts = facts, osmKey = osmKey, osmValue = osmValue, category = category, schemaType = schemaType)) {
        return name
    }
    val explicitNumber = (houseNumber ?: facts["addr:housenumber"])?.trim()?.ifEmpty { null }
    if (explicitNumber != null && !explicitNumber.equals(raw, ignoreCase = true)) return name
    val resolvedStreet = (street ?: facts["addr:street"])?.trim()?.ifEmpty { null }
    if (resolvedStreet != null) {
        return "$resolvedStreet ${explicitNumber ?: raw}"
    }
    return streetFromAddress(address, raw) ?: name
}

/**
 * Extracts `"Street 22"` (or `"22 Street"`) from a comma-separated [address] when [bareNumber] is a
 * bare house number and the first address segment contains [bareNumber] alongside a street name.
 */
internal fun streetFromAddress(
    address: String?,
    bareNumber: String?,
): String? {
    val bare = bareNumber?.trim()?.ifEmpty { null } ?: return null
    val first = address?.substringBefore(',')?.trim()?.ifEmpty { null } ?: return null
    if (first.equals(bare, ignoreCase = true) || isBareHouseNumber(first)) return null
    return first.takeIf { containsTokenIgnoreCase(it, bare) }
}

private fun containsTokenIgnoreCase(
    text: String,
    token: String,
): Boolean {
    var start = 0
    while (start <= text.length) {
        val idx = text.indexOf(token, startIndex = start, ignoreCase = true)
        if (idx < 0) return false
        val beforeOk = idx == 0 || text[idx - 1].isWhitespace()
        val end = idx + token.length
        val afterOk = end == text.length || text[end].isWhitespace()
        if (beforeOk && afterOk) return true
        start = idx + 1
    }
    return false
}

fun OpenedLink.toPlaceRef(): PlaceRef =
    PlaceRef(
        uri = sourceUri,
        name = name,
        point = point,
        osm = osm,
        source = if (fromPinakes) PlaceSource.Pinakes else PlaceSource.LinkText,
        zoom = zoom,
        query = query,
        offline = offline,
        shortLinkUnfollowed = shortLinkUnfollowed && !fromPinakes,
        pointIsView = pointIsView,
    )

/** Canonical `geo:<lat>,<lon>` URI with at most 5 fraction digits. */
internal fun geoUri(point: GeoPoint): String = "geo:${formatCoordinate(point.lat)},${formatCoordinate(point.lon)}"

/** At most 5 fraction digits (about 1 m), trailing zeros dropped. */
internal fun formatCoordinate(value: Double): String {
    val scaled = kotlin.math.round(value * 100_000).toLong()
    val negative = scaled < 0
    val abs = kotlin.math.abs(scaled)
    val whole = abs / 100_000
    val fraction = (abs % 100_000).toString().padStart(5, '0').trimEnd('0')
    val sign = if (negative && (whole != 0L || fraction.isNotEmpty())) "-" else ""
    return if (fraction.isEmpty()) "$sign$whole" else "$sign$whole.$fraction"
}

/** Up to 7 fraction digits (OpenStreetMap coordinate precision), without scientific notation. */
internal fun formatOsmCoordinate(value: Double): String {
    val scaled = kotlin.math.round(value * 10_000_000.0).toLong()
    val negative = scaled < 0
    val abs = kotlin.math.abs(scaled)
    val whole = abs / 10_000_000L
    val fraction = (abs % 10_000_000L).toString().padStart(7, '0')
    val sign = if (negative && (whole != 0L || fraction.any { it != '0' })) "-" else ""
    return "$sign$whole.$fraction"
}
