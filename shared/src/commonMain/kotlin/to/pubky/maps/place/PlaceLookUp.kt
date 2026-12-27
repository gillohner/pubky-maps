package to.pubky.maps.place

import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import to.pubky.maps.config.LookUpSite
import to.pubky.maps.search.BAKERY_SHOPS
import to.pubky.maps.search.BAR_AMENITIES
import to.pubky.maps.search.FOOD_AMENITIES
import to.pubky.maps.search.FOOD_SHOPS
import to.pubky.maps.search.HOTEL_TOURISM
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.categoryOf
import to.pubky.maps.search.overturePlaceKindOf
import to.pubky.maps.search.placeKindOf
import to.pubky.maps.settings.title

/** Coarse category of a place used to choose which external sites "Look it up on" offers. */
enum class LookUpCategory {
    Hotel,
    Food,
    Sight,
}

/** One row in the place page's "Look it up on" section (Book, Tripadvisor, Google Maps). */
data class LookUpLink(
    val site: LookUpSite,
    val label: String,
    val url: String,
    /** True when [url] opens the place's own page from Pinakes, OSM or the viewer's own `facts` post, false for a name+town search fallback. */
    val isExactMatch: Boolean,
    val clickLabel: String,
)

/** Which [LookUpSite]s apply to [category] in display order. */
internal fun lookUpSitesFor(category: LookUpCategory): List<LookUpSite> =
    when (category) {
        LookUpCategory.Hotel -> listOf(LookUpSite.BookingCom, LookUpSite.Tripadvisor, LookUpSite.GoogleMaps)
        LookUpCategory.Food, LookUpCategory.Sight -> listOf(LookUpSite.Tripadvisor, LookUpSite.GoogleMaps)
    }

/**
 * Classifies [place] / [card] into [LookUpCategory] for "Look it up on": Booking.com covers hotels,
 * and Tripadvisor and Google Maps cover hotels, food and sights. Events, transit stops, towns/areas,
 * streets, shops and utility POIs return null.
 */
internal fun lookUpCategoryOf(
    place: PlaceRef,
    card: PlaceCardInfo?,
): LookUpCategory? {
    if (isEventPlace(place, card)) return null
    if (isTransitStop(card?.category, card?.typePath.orEmpty(), place.category)) return null

    val cardCategory = card?.category
    if (cardCategory != null && '/' in cardCategory) {
        val key = cardCategory.substringBefore('/').ifEmpty { null }
        val value = cardCategory.substringAfter('/', "").ifEmpty { null }
        categoryFromOsmTag(key, value)?.let { return it }
    }

    val typePath = card?.typePath?.ifEmpty { listOfNotNull(card.type) }.orEmpty()
    if (typePath.isNotEmpty()) {
        categoryFromTypePath(typePath)?.let { return it }
    }

    val placeCategory = place.category ?: return null
    if ('/' in placeCategory) {
        val key = placeCategory.substringBefore('/').ifEmpty { null }
        val value = placeCategory.substringAfter('/', "").ifEmpty { null }
        return categoryFromOsmTag(key, value)
    }
    if (place.source == PlaceSource.Overture) {
        val raw = placeCategory.trim().lowercase().replace(' ', '_')
        if (raw == "nightclub") return null
        return when (overturePlaceKindOf(raw)) {
            PlaceKind.Hotel -> LookUpCategory.Hotel
            PlaceKind.Food, PlaceKind.Cafe, PlaceKind.Bar, PlaceKind.Bakery -> LookUpCategory.Food
            PlaceKind.Culture -> LookUpCategory.Sight
            PlaceKind.Nature -> if (raw in SIGHT_LEISURE) LookUpCategory.Sight else null
            else -> null
        }
    }
    return when {
        placeCategory in HOTEL_CATEGORY_LABELS -> LookUpCategory.Hotel
        placeCategory in FOOD_CATEGORY_LABELS -> LookUpCategory.Food
        placeCategory in SIGHT_CATEGORY_LABELS -> LookUpCategory.Sight
        else -> null
    }
}

private fun categoryFromOsmTag(
    key: String?,
    value: String?,
): LookUpCategory? =
    when (placeKindOf(key, value, photonType = null)) {
        PlaceKind.Hotel -> {
            LookUpCategory.Hotel
        }

        PlaceKind.Food, PlaceKind.Cafe, PlaceKind.Bar, PlaceKind.Bakery -> {
            LookUpCategory.Food
        }

        PlaceKind.Culture -> {
            LookUpCategory.Sight
        }

        PlaceKind.Nature -> {
            if ((key == "tourism" && value == "viewpoint") || (key == "leisure" && value in SIGHT_LEISURE)) {
                LookUpCategory.Sight
            } else {
                null
            }
        }

        else -> {
            if (key == "tourism" && value in EXTRA_HOTEL_TOURISM) LookUpCategory.Hotel else null
        }
    }

private fun categoryFromTypePath(typePath: List<String>): LookUpCategory? =
    when (placeKindOf(typePath)) {
        PlaceKind.Hotel -> {
            LookUpCategory.Hotel
        }

        PlaceKind.Food, PlaceKind.Cafe, PlaceKind.Bar, PlaceKind.Bakery -> {
            LookUpCategory.Food
        }

        PlaceKind.Culture -> {
            LookUpCategory.Sight
        }

        PlaceKind.Nature -> {
            if ("Park" in typePath) LookUpCategory.Sight else null
        }

        else -> {
            when {
                typePath.any { it in EXTRA_HOTEL_TYPES } -> LookUpCategory.Hotel
                typePath.any { it in EXTRA_SIGHT_TYPES } -> LookUpCategory.Sight
                else -> null
            }
        }
    }

/**
 * Builds the "Look it up on" rows for [page] that are enabled in [enabledSites]. [typedFacts] must
 * come only from the viewer's own `facts` posts, never from other people's posts.
 */
internal fun placeLookUpLinks(
    page: PlacePageState,
    enabledSites: Set<LookUpSite>,
    typedFacts: Map<String, String>? = null,
): List<LookUpLink> {
    val category = lookUpCategoryOf(page.place, page.card) ?: return emptyList()
    val query = lookUpQuery(page)
    return lookUpSitesFor(category)
        .filter { it in enabledSites }
        .mapNotNull { site ->
            val exact = exactLookUpUrl(site, page, typedFacts)
            if (exact != null) {
                LookUpLink(
                    site = site,
                    label = site.title,
                    url = exact,
                    isExactMatch = true,
                    clickLabel = "Open on ${site.title}",
                )
            } else if (query != null) {
                LookUpLink(
                    site = site,
                    label = "Search on ${site.title}",
                    url = lookUpSearchUrl(site, query),
                    isExactMatch = false,
                    clickLabel = "Search on ${site.title}",
                )
            } else {
                null
            }
        }
}

/** Which [LookUpSite] an [AlsoOnLink] belongs to, by the host of its URI; the site label is not trusted. */
internal fun lookUpSiteOf(link: AlsoOnLink): LookUpSite? {
    val uri = httpLink(link.uri) ?: return null
    return lookUpSiteOfUrl(uri)
}

internal fun lookUpSiteOfUrl(url: String): LookUpSite? {
    val uri = httpLink(url) ?: return null
    val host = urlHost(uri) ?: return null
    return when {
        isBookingComHost(host) -> LookUpSite.BookingCom
        isTripadvisorHost(host) -> LookUpSite.Tripadvisor
        isGoogleMapsUrl(uri) -> LookUpSite.GoogleMaps
        else -> null
    }
}

internal fun exactLookUpUrl(
    site: LookUpSite,
    page: PlacePageState,
    typedFacts: Map<String, String>? = null,
): String? {
    if (lookUpSiteOfUrl(page.place.uri) == site) {
        return httpLink(page.place.uri)
    }

    val alsoOnMatch =
        page.card
            ?.alsoOn
            .orEmpty()
            .firstNotNullOfOrNull { link ->
                val url = httpLink(link.uri) ?: return@firstNotNullOfOrNull null
                url.takeIf { lookUpSiteOf(link) == site }
            }
    if (alsoOnMatch != null) return alsoOnMatch

    val osm = page.osm
    val facts = page.card?.facts ?: page.keptDetails?.facts
    return when (site) {
        LookUpSite.BookingCom -> {
            osm?.bookingUrl?.let(::bookingComLink)
                ?: firstFactUrl(facts, listOf("website:booking", "reservation:website"), ::bookingComLink)
                ?: firstFactUrl(typedFacts, listOf("website:booking", "reservation:website"), ::bookingComLink)
        }

        LookUpSite.Tripadvisor -> {
            osm?.tripadvisorUrl
                ?: firstFactUrl(facts, listOf("contact:tripadvisor", "tripadvisor"), OsmDetails::tripadvisorLink)
                ?: firstFactUrl(typedFacts, listOf("contact:tripadvisor", "tripadvisor"), OsmDetails::tripadvisorLink)
        }

        LookUpSite.GoogleMaps -> {
            null
        }
    }
}

private fun firstFactUrl(
    facts: Map<String, String>?,
    keys: List<String>,
    parser: (String) -> String?,
): String? {
    if (facts == null) return null
    for (key in keys) {
        val raw = facts[key] ?: continue
        val match =
            raw
                .split(';')
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .firstNotNullOfOrNull(parser)
        if (match != null) return match
    }
    return null
}

/** The search query ("<name> <town>" or "<name>") when [page] has a real place name, else null. */
internal fun lookUpQuery(page: PlacePageState): String? {
    val name = searchPlaceName(page) ?: return null
    val town = searchTown(page)
    return if (town != null && !name.contains(town, ignoreCase = true)) "$name $town" else name
}

private fun searchPlaceName(page: PlacePageState): String? {
    if (page.place.source == PlaceSource.Coordinates || !page.place.pinned) return null
    val name = (page.card?.name ?: page.place.name)?.trim()?.ifEmpty { null } ?: return null
    val coords = page.coordinatesText
    if (coords != null && name == coords) return null
    return name
}

internal fun searchTown(page: PlacePageState): String? {
    val streetAddress = page.streetAddress?.trim()?.ifEmpty { null }
    if (streetAddress != null) {
        val parts = streetAddress.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size >= 2) {
            val candidate =
                if (parts.size >= 3 && TRAILING_POSTCODE_OR_REGION_ZIP.matches(parts.last())) {
                    parts[parts.size - 2]
                } else {
                    parts.last()
                }
            stripLeadingPostcode(candidate)?.let { return it }
        }
    }
    val locality = (page.place.locality ?: page.locality)?.trim()?.ifEmpty { null }
    if (locality != null) {
        return locality
            .split(',')
            .map { it.trim() }
            .lastOrNull { it.isNotEmpty() }
    }
    if (streetAddress != null && ',' !in streetAddress && SINGLE_POSTCODE_CITY.matches(streetAddress)) {
        val candidate = stripLeadingPostcode(streetAddress)
        if (candidate != null && candidate.substringAfterLast(' ').lowercase() !in STREET_SUFFIXES) {
            return candidate
        }
    }
    return null
}

private fun stripLeadingPostcode(segment: String): String? {
    val stripped =
        segment
            .replace(UK_POSTCODE_PREFIX, "")
            .replace(NUMERIC_POSTCODE_PREFIX, "")
            .trim()
    return stripped.takeIf { it.isNotEmpty() && it.any(Char::isLetter) } ?: segment.takeIf { it.any(Char::isLetter) }
}

/** Builds a clean search URL (without affiliate parameters) for [site] and [query]. */
internal fun lookUpSearchUrl(
    site: LookUpSite,
    query: String,
): String =
    when (site) {
        LookUpSite.BookingCom -> {
            URLBuilder("https://www.booking.com")
                .apply {
                    appendPathSegments("searchresults.html")
                    parameters.append("ss", query)
                }.buildString()
        }

        LookUpSite.Tripadvisor -> {
            URLBuilder("https://www.tripadvisor.com")
                .apply {
                    appendPathSegments("Search")
                    parameters.append("q", query)
                }.buildString()
        }

        LookUpSite.GoogleMaps -> {
            URLBuilder("https://www.google.com")
                .apply {
                    appendPathSegments("maps", "search", "")
                    parameters.append("api", "1")
                    parameters.append("query", query)
                }.buildString()
        }
    }

internal fun bookingComLink(value: String): String? =
    hostCheckedLink(value) { host, path ->
        path.isNotEmpty() && isBookingComHost(host)
    }

private fun isBookingComHost(host: String): Boolean =
    host == "booking.com" || (host.endsWith(".booking.com") && host.split('.').none { it.isEmpty() })

private fun isGoogleMapsUrl(url: String): Boolean {
    val host = urlHost(url) ?: return false
    val path =
        url
            .substringAfter("://", "")
            .substringAfter('/', "")
            .substringBefore('?')
            .substringBefore('#')
    if (host == "maps.app.goo.gl") return true
    if (host == "goo.gl") return path.startsWith("maps")
    val googleHost =
        when {
            host.startsWith("maps.google.") -> host.removePrefix("maps.")
            host.startsWith("www.google.") -> host.removePrefix("www.")
            host.startsWith("google.") -> host
            else -> return false
        }
    if (!isGoogleHost(googleHost)) return false
    return host.startsWith("maps.google.") || path.startsWith("maps")
}

private fun isGoogleHost(host: String): Boolean {
    val labels = host.split('.')
    if (labels.isEmpty() || labels[0] != "google") return false
    val tldLabels = labels.drop(1)
    return when (tldLabels.size) {
        1 -> tldLabels[0].length in 2..3 && tldLabels[0].all { it in 'a'..'z' }
        2 -> (tldLabels[0] == "co" || tldLabels[0] == "com") && tldLabels[1].length in 2..3 && tldLabels[1].all { it in 'a'..'z' }
        else -> false
    }
}

private fun urlHost(url: String): String? =
    url
        .substringAfter("://", "")
        .substringBefore('/')
        .substringBefore('?')
        .substringBefore('#')
        .substringBefore(':')
        .lowercase()
        .ifEmpty { null }

private val NUMERIC_POSTCODE_PREFIX = Regex("^\\d{3,6}(?:-\\d{3,4})?\\s+")
private val UK_POSTCODE_PREFIX = Regex("^[A-Za-z]{1,2}\\d[A-Z\\da-z]?\\s+\\d[A-Za-z]{2}\\s+")
private val SINGLE_POSTCODE_CITY = Regex("^(?:\\d{4,6}(?:-\\d{3,4})?|[A-Za-z]{1,2}\\d[A-Z\\da-z]?\\s+\\d[A-Za-z]{2})\\s+.+$")
private val TRAILING_POSTCODE_OR_REGION_ZIP =
    Regex(
        "^(?:" +
            "[A-Z]{2,3}\\s+\\d{4,5}(?:-\\d{4})?|" +
            "[A-Z]{2}\\s+[A-Z]\\d[A-Z]\\s+\\d[A-Z]\\d|" +
            "[A-Z]{1,2}\\d[A-Z\\d]?\\s+\\d[A-Z]{2}|" +
            "[A-Z]\\d[A-Z]\\s+\\d[A-Z]\\d|" +
            "\\d{3,6}(?:-\\d{3,4})?" +
            ")$",
        RegexOption.IGNORE_CASE,
    )
private val STREET_SUFFIXES = setOf("street", "st", "avenue", "ave", "road", "rd", "boulevard", "blvd", "drive", "dr", "lane", "ln", "way")

private val EXTRA_HOTEL_TOURISM = setOf("chalet", "apartment", "resort")
private val EXTRA_HOTEL_TYPES = setOf("Hotel", "Hostel", "Motel", "BedAndBreakfast", "Resort", "LodgingBusiness")
private val EXTRA_SIGHT_TYPES = setOf("AmusementPark", "Aquarium", "LandmarksOrHistoricalBuildings", "Park")
private val SIGHT_LEISURE = setOf("park", "garden", "nature_reserve")
private val HISTORIC_VALUES =
    listOf(
        "castle",
        "monument",
        "memorial",
        "ruins",
        "archaeological_site",
        "fort",
        "palace",
        "manor",
        "city_gate",
        "tower",
        "church",
        "monastery",
        "wayside_shrine",
        "heritage",
        "yes",
    )

private val HOTEL_CATEGORY_LABELS: Set<String> =
    (HOTEL_TOURISM + EXTRA_HOTEL_TOURISM)
        .mapNotNull { categoryOf("tourism", it, photonType = null) }
        .toSet() +
        setOf("Lodging business", "Bed and breakfast")

private val FOOD_CATEGORY_LABELS: Set<String> =
    (
        FOOD_AMENITIES.mapNotNull { categoryOf("amenity", it, photonType = null) } +
            BAR_AMENITIES.mapNotNull { categoryOf("amenity", it, photonType = null) } +
            BAKERY_SHOPS.mapNotNull { categoryOf("shop", it, photonType = null) } +
            FOOD_SHOPS.mapNotNull { categoryOf("shop", it, photonType = null) } +
            listOfNotNull(
                categoryOf("amenity", "cafe", photonType = null),
                categoryOf("shop", "coffee", photonType = null),
            ) +
            listOf("Cafe or coffee shop", "Bar or pub", "Food establishment", "Coffee shop")
    ).toSet()

private val SIGHT_CATEGORY_LABELS: Set<String> =
    (
        listOf("theatre", "arts_centre", "cinema", "place_of_worship", "concert_hall")
            .mapNotNull { categoryOf("amenity", it, photonType = null) } +
            listOf("museum", "gallery", "attraction", "artwork", "zoo", "aquarium", "theme_park", "viewpoint")
                .mapNotNull { categoryOf("tourism", it, photonType = null) } +
            SIGHT_LEISURE.mapNotNull { categoryOf("leisure", it, photonType = null) } +
            HISTORIC_VALUES.mapNotNull { categoryOf("historic", it, photonType = null) } +
            listOf("Tourist attraction", "Performing arts theater", "Movie theater", "Place of worship")
    ).toSet()
