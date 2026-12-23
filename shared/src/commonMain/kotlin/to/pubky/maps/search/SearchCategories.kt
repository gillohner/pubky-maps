package to.pubky.maps.search

/** One OpenStreetMap tag, as `key=value` (`amenity=cafe`). */
data class OsmTag(
    val key: String,
    val value: String,
)

/**
 * A kind of place typed in place of a name ("cafe", "restaurants", "bakery"): the OSM tags of the
 * places it stands for, and the [kind] of their icon.
 */
data class SearchCategory(
    val tags: List<OsmTag>,
    val kind: PlaceKind,
)

/** One tile of the search page's grid: the word it shows, which is also the text its tap searches. */
data class SearchGridKind(
    val label: String,
) {
    /** The kind of place the tile's search marks on the map: its [label] is a category's word ([searchCategoryOf]). */
    val category: SearchCategory get() = checkNotNull(searchCategoryOf(label)) { "$label names no category" }
}

/**
 * The kinds of place the search page opens on, four in a row: what people most often look for
 * around them. Each label is a word [searchCategoryOf] knows, so a tile runs the search that typing
 * its label runs.
 */
val SEARCH_GRID: List<SearchGridKind> =
    listOf("Restaurants", "Cafés", "Bars", "Supermarkets", "Bakeries", "Hotels", "Pharmacies", "Petrol stations").map(::SearchGridKind)

/**
 * The category [text] names as a whole, or null: its words, accents and case ignored, are the label
 * the app gives the tag ([categoryOf]: "Café", "Petrol station", "Bookshop"), the tag's value
 * ("fast_food" as "fast food"), the plural of either ("cafes", "bakeries"), or one of a few other
 * English words for it ("coffee shop", "gas station"). Text with more than the category ("cafe
 * odeon", "bakery wollishofen") names no category: it is a search for a place.
 *
 * Only the kinds of place people look for around them and the base map's tiles hold with a name
 * ([CATEGORY_TAGS]); kinds mostly without a name (toilets, parking, ATMs) are left out, as their
 * points open no place page.
 */
fun searchCategoryOf(text: String): SearchCategory? = CATEGORIES_BY_WORDS[normalizeForMatch(text)]

/**
 * The tags a typed category can stand for. Each is its own category, except where one word names
 * several tags (pubs and bars are both "bar" to many).
 */
internal val CATEGORY_TAGS: List<OsmTag> =
    listOf(
        "amenity" to "restaurant",
        "amenity" to "cafe",
        "amenity" to "bar",
        "amenity" to "pub",
        "amenity" to "fast_food",
        "amenity" to "ice_cream",
        "amenity" to "biergarten",
        "amenity" to "nightclub",
        "amenity" to "bank",
        "amenity" to "pharmacy",
        "amenity" to "hospital",
        "amenity" to "clinic",
        "amenity" to "doctors",
        "amenity" to "dentist",
        "amenity" to "veterinary",
        "amenity" to "post_office",
        "amenity" to "library",
        "amenity" to "cinema",
        "amenity" to "theatre",
        "amenity" to "fuel",
        "amenity" to "kindergarten",
        "amenity" to "school",
        "amenity" to "place_of_worship",
        "amenity" to "marketplace",
        "shop" to "supermarket",
        "shop" to "bakery",
        "shop" to "convenience",
        "shop" to "butcher",
        "shop" to "greengrocer",
        "shop" to "deli",
        "shop" to "chocolate",
        "shop" to "confectionery",
        "shop" to "kiosk",
        "shop" to "florist",
        "shop" to "hairdresser",
        "shop" to "books",
        "shop" to "clothes",
        "shop" to "shoes",
        "shop" to "chemist",
        "shop" to "optician",
        "shop" to "bicycle",
        "shop" to "electronics",
        "shop" to "hardware",
        "shop" to "doityourself",
        "shop" to "toys",
        "shop" to "jewelry",
        "shop" to "gift",
        "shop" to "beverages",
        "shop" to "alcohol",
        "shop" to "department_store",
        "shop" to "mall",
        "shop" to "sports",
        "shop" to "outdoor",
        "shop" to "furniture",
        "shop" to "pet",
        "shop" to "laundry",
        "tourism" to "hotel",
        "tourism" to "hostel",
        "tourism" to "guest_house",
        "tourism" to "museum",
        "tourism" to "gallery",
        "tourism" to "camp_site",
        "leisure" to "fitness_centre",
        "leisure" to "swimming_pool",
        "leisure" to "playground",
    ).map { (key, value) -> OsmTag(key, value) }

/** Other words people type for a category, with the tags they mean. */
private val OTHER_WORDS: Map<String, List<OsmTag>> =
    mapOf(
        "coffee" to listOf(OsmTag("amenity", "cafe")),
        "coffee shop" to listOf(OsmTag("amenity", "cafe")),
        "bar" to listOf(OsmTag("amenity", "bar"), OsmTag("amenity", "pub")),
        "gas station" to listOf(OsmTag("amenity", "fuel")),
        "gym" to listOf(OsmTag("leisure", "fitness_centre")),
        "grocery store" to listOf(OsmTag("shop", "supermarket"), OsmTag("shop", "convenience")),
        "groceries" to listOf(OsmTag("shop", "supermarket"), OsmTag("shop", "convenience")),
        "church" to listOf(OsmTag("amenity", "place_of_worship")),
        "takeaway" to listOf(OsmTag("amenity", "fast_food")),
        "campsite" to listOf(OsmTag("tourism", "camp_site")),
        "bike shop" to listOf(OsmTag("shop", "bicycle")),
        // A chemist sells medicine in British English, toiletries elsewhere (shop=chemist, "Drugstore").
        "chemist" to listOf(OsmTag("amenity", "pharmacy"), OsmTag("shop", "chemist")),
    )

/**
 * A category's words and their plural: "bakery" and "bakeries", "cafe" and "cafes", "fast food" and
 * "fast foods". Words that end in "s" are taken as they are ("books", "clothes", "doctors").
 */
internal fun withPlural(words: String): Set<String> {
    val plural =
        when {
            words.endsWith("s") -> return setOf(words)
            words.endsWith("y") && words.length > 2 && words[words.length - 2] !in "aeiou" -> words.dropLast(1) + "ies"
            words.endsWith("sh") || words.endsWith("ch") || words.endsWith("x") -> words + "es"
            else -> words + "s"
        }
    return setOf(words, plural)
}

private val CATEGORIES_BY_WORDS: Map<String, SearchCategory> =
    buildMap {
        for (tag in CATEGORY_TAGS) {
            val label = categoryOf(tag.key, tag.value, photonType = null) ?: continue
            val words = withPlural(normalizeForMatch(label)) + withPlural(normalizeForMatch(tag.value))
            for (word in words) {
                // A word two tags give keeps the first: the list is in order of interest.
                if (word !in this) put(word, listOf(tag))
            }
        }
        // The other words name their tags whatever the labels say ("bar" also finds pubs).
        for ((words, tags) in OTHER_WORDS) withPlural(normalizeForMatch(words)).forEach { put(it, tags) }
    }.mapValues { (_, tags) -> SearchCategory(tags, placeKindOf(tags.first().key, tags.first().value, photonType = null)) }

/**
 * The category a search shows on the map: that of the text the results answer, while they are on the
 * map (their list, one of them picked, or while the text that found them is edited and still the
 * same, as the results' pins stay). Null otherwise, for text that names no category, and when no
 * source was asked: a recent place opened again ("Kiosk") or typed coordinates are no search for a kind.
 */
val SearchState.categoryOnMap: SearchCategory?
    get() {
        val shown =
            when (mode) {
                SearchMode.Results, SearchMode.Selected -> true
                SearchMode.Editing -> resultsAreCurrent
                SearchMode.Idle -> false
            }
        if (!shown || filters.pinakesOnly || (photon == SourceState.Idle && pinakes == SourceState.Idle)) return null
        return searchCategoryOf(resultsQuery)
    }

/** Whether [selected] is a place picked on the map that is no row of [results] (a category's mark). */
fun notListed(
    selected: SearchResult?,
    results: List<SearchResult>,
): Boolean = selected != null && results.none { it.place.uri == selected.place.uri }
