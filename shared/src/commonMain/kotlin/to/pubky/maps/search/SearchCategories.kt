package to.pubky.maps.search

/** One OpenStreetMap tag, as `key=value` (`amenity=cafe`). */
data class OsmTag(
    val key: String,
    val value: String,
)

/**
 * A kind of place typed in place of a name ("cafe", "restaurants", "bakery", "apotheke", "薬局"):
 * the OSM tags of the places it stands for, the [kind] of their icon, and whether the category
 * includes points that commonly have no `name` tag in OpenStreetMap (ATMs, toilets, parking).
 */
data class SearchCategory(
    val tags: List<OsmTag>,
    val kind: PlaceKind,
    val allowsUnnamed: Boolean = false,
    val requiredFacts: Map<String, Set<String>> = emptyMap(),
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
 * The category [text] names as a whole in any of [languages] (default English), or null.
 *
 * Checks the app's English category list ([CATEGORY_TAGS], [EXTRA_CATEGORY_TAGS], [OTHER_WORDS])
 * and OpenStreetMap iD preset translations ([CategoryPresets]) in [languages] order (phone language,
 * country in view's official languages, English). Text with more than the category ("cafe odeon",
 * "Tokyo Tower", "10 Downing Street") names no category: it is a search for a place.
 */
fun searchCategoryOf(
    text: String,
    languages: List<String> = listOf("en"),
): SearchCategory? {
    val norm = normalizeForMatch(text)
    if (norm.length < 2) return null
    for (lang in languages) {
        val base = lang.substringBefore('-').lowercase()
        LANGUAGE_EXTRA_CATEGORIES[base]?.get(norm)?.let { return it }
        if (base == "en") {
            CATEGORIES_BY_WORDS[norm]?.let { return it }
        }
        CategoryPresets.lookup(norm, listOf(lang))?.let { tags ->
            return searchCategoryForTags(tags)
        }
    }
    return null
}

/** Category for [text] in [phoneLanguage], English, or the official languages of the country at [area]. */
fun searchCategoryOf(
    text: String,
    area: SearchArea,
    phoneLanguage: String,
): SearchCategory? = searchCategoryOf(text, CountryLanguages.languagesFor(area.centre, phoneLanguage))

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
        "tourism" to "caravan_site",
        "tourism" to "camp_site",
        "leisure" to "fitness_centre",
        "leisure" to "swimming_pool",
        "leisure" to "playground",
    ).map { (key, value) -> OsmTag(key, value) }

/** Additional utility POI tags that are commonly unnamed in OpenStreetMap. */
internal val EXTRA_CATEGORY_TAGS: List<OsmTag> =
    listOf(
        "amenity" to "atm",
        "amenity" to "toilets",
        "amenity" to "parking",
        "amenity" to "drinking_water",
        "amenity" to "charging_station",
        "amenity" to "sanitary_dump_station",
        "amenity" to "water_point",
        "amenity" to "bicycle_parking",
        "amenity" to "shelter",
        "amenity" to "bench",
        "amenity" to "post_box",
        "amenity" to "recycling",
        "tourism" to "picnic_site",
        "tourism" to "information",
        "tourism" to "viewpoint",
    ).map { (key, value) -> OsmTag(key, value) }

private val UNNAMED_TOLERANT_TAGS: Set<OsmTag> =
    (EXTRA_CATEGORY_TAGS + OsmTag("tourism", "caravan_site")).toSet()

internal fun searchCategoryForTags(tags: List<OsmTag>): SearchCategory =
    SearchCategory(
        tags = tags,
        kind = placeKindOf(tags.first().key, tags.first().value, photonType = null),
        allowsUnnamed = tags.any { it in UNNAMED_TOLERANT_TAGS },
    )

private val CARAVAN_SITE_TAG = OsmTag("tourism", "caravan_site")
private val CAMP_SITE_TAG = OsmTag("tourism", "camp_site")
private val DUMP_STATION_TAG = OsmTag("amenity", "sanitary_dump_station")
private val WATER_POINT_TAG = OsmTag("amenity", "water_point")

private val LPG_CATEGORY =
    SearchCategory(
        tags = listOf(OsmTag("amenity", "fuel")),
        kind = PlaceKind.Fuel,
        allowsUnnamed = true,
        requiredFacts = mapOf("fuel:lpg" to setOf("yes", "only")),
    )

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
        "campsite" to listOf(CAMP_SITE_TAG),
        "camping" to listOf(CAMP_SITE_TAG),
        "camp ground" to listOf(CAMP_SITE_TAG),
        "campground" to listOf(CAMP_SITE_TAG),
        "camping ground" to listOf(CAMP_SITE_TAG),
        "motorhome" to listOf(CARAVAN_SITE_TAG),
        "motorhome site" to listOf(CARAVAN_SITE_TAG),
        "camper" to listOf(CARAVAN_SITE_TAG),
        "campervan" to listOf(CARAVAN_SITE_TAG),
        "camper stop" to listOf(CARAVAN_SITE_TAG),
        "camperstop" to listOf(CARAVAN_SITE_TAG),
        "caravan" to listOf(CARAVAN_SITE_TAG),
        "rv" to listOf(CARAVAN_SITE_TAG),
        "rv park" to listOf(CARAVAN_SITE_TAG),
        "rv site" to listOf(CARAVAN_SITE_TAG),
        "stellplatz" to listOf(CARAVAN_SITE_TAG),
        "stellplatze" to listOf(CARAVAN_SITE_TAG),
        "wohnmobil" to listOf(CARAVAN_SITE_TAG),
        "wohnmobile" to listOf(CARAVAN_SITE_TAG),
        "wohnmobilstellplatz" to listOf(CARAVAN_SITE_TAG),
        "aire" to listOf(CARAVAN_SITE_TAG),
        "aire de camping car" to listOf(CARAVAN_SITE_TAG),
        "aire camping car" to listOf(CARAVAN_SITE_TAG),
        "camping car" to listOf(CARAVAN_SITE_TAG),
        "area sosta" to listOf(CARAVAN_SITE_TAG),
        "area di sosta" to listOf(CARAVAN_SITE_TAG),
        "area autocaravanas" to listOf(CARAVAN_SITE_TAG),
        "autocaravana" to listOf(CARAVAN_SITE_TAG),
        "motorhome dump" to listOf(DUMP_STATION_TAG),
        "camper dump" to listOf(DUMP_STATION_TAG),
        "chemical toilet" to listOf(DUMP_STATION_TAG),
        "waste disposal" to listOf(DUMP_STATION_TAG),
        "grey water" to listOf(DUMP_STATION_TAG),
        "black water" to listOf(DUMP_STATION_TAG),
        "camper service" to listOf(DUMP_STATION_TAG),
        "vidange" to listOf(DUMP_STATION_TAG),
        "entsorgung" to listOf(DUMP_STATION_TAG),
        "scarico" to listOf(DUMP_STATION_TAG),
        "motorhome water" to listOf(WATER_POINT_TAG),
        "camper water" to listOf(WATER_POINT_TAG),
        "fresh water" to listOf(WATER_POINT_TAG),
        "water fill" to listOf(WATER_POINT_TAG),
        "point d eau" to listOf(WATER_POINT_TAG),
        "wasserstelle" to listOf(WATER_POINT_TAG),
        "frischwasser" to listOf(WATER_POINT_TAG),
        "bike shop" to listOf(OsmTag("shop", "bicycle")),
        // A chemist sells medicine in British English, toiletries elsewhere (shop=chemist, "Drugstore").
        "chemist" to listOf(OsmTag("amenity", "pharmacy"), OsmTag("shop", "chemist")),
        "toilet" to listOf(OsmTag("amenity", "toilets")),
        "restroom" to listOf(OsmTag("amenity", "toilets")),
        "bathroom" to listOf(OsmTag("amenity", "toilets")),
        "wc" to listOf(OsmTag("amenity", "toilets")),
        "cash machine" to listOf(OsmTag("amenity", "atm")),
        "food" to listOf(OsmTag("amenity", "restaurant"), OsmTag("amenity", "fast_food")),
        "charging" to listOf(OsmTag("amenity", "charging_station")),
        "charging station" to listOf(OsmTag("amenity", "charging_station")),
        "ev charging" to listOf(OsmTag("amenity", "charging_station")),
    )

private val LPG_WORDS: List<String> =
    listOf("lpg", "autogas", "auto gas", "gpl", "glp", "liquefied petroleum gas")

private val LANGUAGE_EXTRA_CATEGORIES: Map<String, Map<String, SearchCategory>> =
    mapOf(
        "de" to
            mapOf(
                "stellplatz" to searchCategoryForTags(listOf(CARAVAN_SITE_TAG)),
                "stellplatze" to searchCategoryForTags(listOf(CARAVAN_SITE_TAG)),
                "wohnmobilstellplatz" to searchCategoryForTags(listOf(CARAVAN_SITE_TAG)),
                "autogas" to LPG_CATEGORY,
                "lpg" to LPG_CATEGORY,
            ),
        "fr" to
            mapOf(
                "aire" to searchCategoryForTags(listOf(CARAVAN_SITE_TAG)),
                "aires" to searchCategoryForTags(listOf(CARAVAN_SITE_TAG)),
                "aire de camping car" to searchCategoryForTags(listOf(CARAVAN_SITE_TAG)),
                "gpl" to LPG_CATEGORY,
                "lpg" to LPG_CATEGORY,
            ),
        "it" to
            mapOf(
                "area sosta" to searchCategoryForTags(listOf(CARAVAN_SITE_TAG)),
                "area di sosta" to searchCategoryForTags(listOf(CARAVAN_SITE_TAG)),
                "gpl" to LPG_CATEGORY,
                "lpg" to LPG_CATEGORY,
            ),
        "es" to
            mapOf(
                "area autocaravanas" to searchCategoryForTags(listOf(CARAVAN_SITE_TAG)),
                "autocaravana" to searchCategoryForTags(listOf(CARAVAN_SITE_TAG)),
                "autocaravanas" to searchCategoryForTags(listOf(CARAVAN_SITE_TAG)),
                "glp" to LPG_CATEGORY,
                "lpg" to LPG_CATEGORY,
            ),
        "nl" to mapOf("lpg" to LPG_CATEGORY, "autogas" to LPG_CATEGORY),
        "pt" to mapOf("gpl" to LPG_CATEGORY, "glp" to LPG_CATEGORY, "lpg" to LPG_CATEGORY),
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

/** English singular + plural forms for iD preset names that may already be plural (e.g. "Toilets"). */
internal fun withSingularAndPlural(words: String): Set<String> {
    val base = withPlural(words)
    if (words.length > 3 && words.endsWith("s") && !words.endsWith("ss") && !words.endsWith("us") && !words.endsWith("is")) {
        return base + words.dropLast(1)
    }
    return base
}

private val CATEGORIES_BY_WORDS: Map<String, SearchCategory> =
    buildMap {
        val tagged = LinkedHashMap<String, List<OsmTag>>()
        for (tag in CATEGORY_TAGS + EXTRA_CATEGORY_TAGS) {
            val label = categoryOf(tag.key, tag.value, photonType = null) ?: continue
            val words = withPlural(normalizeForMatch(label)) + withPlural(normalizeForMatch(tag.value))
            for (word in words) {
                // A word two tags give keeps the first: the list is in order of interest.
                if (word !in tagged) tagged[word] = listOf(tag)
            }
        }
        // The other words name their tags whatever the labels say ("bar" also finds pubs).
        for ((words, tags) in OTHER_WORDS) withPlural(normalizeForMatch(words)).forEach { tagged[it] = tags }
        tagged.forEach { (word, tags) -> put(word, searchCategoryForTags(tags)) }
        for (word in LPG_WORDS) put(normalizeForMatch(word), LPG_CATEGORY)
    }

/**
 * The category a search resolved for the current results, even when active charger filters suppress
 * unmarked base-tile badges on the map ([categoryOnMap]).
 */
internal fun SearchState.resolvedCategory(): SearchCategory? {
    val shown =
        when (mode) {
            SearchMode.Results, SearchMode.Selected -> true
            SearchMode.Editing -> resultsAreCurrent
            SearchMode.Idle -> false
        }
    if (!shown || filters.pinakesOnly || (photon == SourceState.Idle && pinakes == SourceState.Idle && overpass == SourceState.Idle)) {
        return null
    }
    return if (resultsCategoryQuery.isNotEmpty() && resultsCategoryQuery.trim() == resultsQuery.trim()) {
        resultsCategory
    } else {
        searchCategoryOf(resultsQuery)
    }
}

/**
 * The category a search shows on the map: that of the text the results answer, while they are on the
 * map (their list, one of them picked, or while the text that found them is edited and still the
 * same, as the results' pins stay). Null otherwise, for text that names no category, when active
 * filters suppress unmarked tile badges, and when no source was asked: a recent place opened again
 * ("Kiosk") or typed coordinates are no search for a kind.
 */
val SearchState.categoryOnMap: SearchCategory?
    get() =
        if (filters.hasChargerFilter) {
            null
        } else {
            resolvedCategory()?.takeIf { it.requiredFacts.isEmpty() }
        }

/** One selectable OpenStreetMap place kind for adding a missing place. */
data class OsmPlaceCategory(
    val tag: OsmTag,
    val label: String,
    val allowsUnnamed: Boolean,
)

private val QUICK_OSM_PLACE_TAGS: List<OsmTag> =
    listOf(
        OsmTag("amenity", "restaurant"),
        OsmTag("amenity", "cafe"),
        OsmTag("shop", "bakery"),
        OsmTag("shop", "supermarket"),
        OsmTag("amenity", "pharmacy"),
        OsmTag("amenity", "toilets"),
        OsmTag("amenity", "atm"),
        OsmTag("amenity", "drinking_water"),
        OsmTag("amenity", "charging_station"),
        OsmTag("amenity", "bench"),
    )

/** All selectable OpenStreetMap place kinds, quick-pick common categories first, built from [CATEGORY_TAGS] and [EXTRA_CATEGORY_TAGS]. */
fun osmPlaceCategories(): List<OsmPlaceCategory> {
    val all =
        (CATEGORY_TAGS + EXTRA_CATEGORY_TAGS)
            .distinct()
            .mapNotNull { tag ->
                val label = categoryOf(tag.key, tag.value, photonType = null) ?: return@mapNotNull null
                OsmPlaceCategory(tag = tag, label = label, allowsUnnamed = tag in UNNAMED_TOLERANT_TAGS)
            }
    val quickSet = QUICK_OSM_PLACE_TAGS.toSet()
    val quick = QUICK_OSM_PLACE_TAGS.mapNotNull { tag -> all.firstOrNull { it.tag == tag } }
    return quick + all.filterNot { it.tag in quickSet }
}

/**
 * Filters [categories] for [query]: quick-pick common categories first when [query] is blank,
 * otherwise matching labels, OSM tag values, and OpenStreetMap iD preset translations in [languages].
 */
fun filterOsmPlaceCategories(
    query: String,
    categories: List<OsmPlaceCategory> = osmPlaceCategories(),
    languages: List<String> = listOf("en"),
): List<OsmPlaceCategory> {
    val norm = normalizeForMatch(query)
    if (norm.isEmpty()) {
        val quickSet = QUICK_OSM_PLACE_TAGS.toSet()
        val quick = QUICK_OSM_PLACE_TAGS.mapNotNull { tag -> categories.firstOrNull { it.tag == tag } }
        return quick + categories.filterNot { it.tag in quickSet }
    }
    val presetTags = searchCategoryOf(query, languages)?.tags?.toSet().orEmpty()
    return categories
        .mapNotNull { cat ->
            val labelNorm = normalizeForMatch(cat.label)
            val valueNorm = normalizeForMatch(cat.tag.value)
            val score =
                when {
                    labelNorm == norm || valueNorm == norm -> 0
                    labelNorm.startsWith(norm) || valueNorm.startsWith(norm) -> 1
                    cat.tag in presetTags -> 2
                    labelNorm.contains(norm) || valueNorm.contains(norm) -> 3
                    else -> return@mapNotNull null
                }
            score to cat
        }.sortedBy { it.first }
        .map { it.second }
}

/** Whether [selected] is a place picked on the map that is no row of [results] (a category's mark). */
fun notListed(
    selected: SearchResult?,
    results: List<SearchResult>,
): Boolean = selected != null && results.none { it.place.uri == selected.place.uri }
