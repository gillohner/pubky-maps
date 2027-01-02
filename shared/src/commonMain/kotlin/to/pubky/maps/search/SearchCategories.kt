package to.pubky.maps.search

import kotlinx.coroutines.CancellationException
import to.pubky.maps.config.reaches
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.OfflinePlaceSearch
import to.pubky.maps.offline.WordSearch
import to.pubky.maps.place.normalizedOsmKey
import to.pubky.maps.place.osmTagValues

/** One OpenStreetMap tag, as `key=value` (`amenity=cafe`). */
data class OsmTag(
    val key: String,
    val value: String,
) {
    internal fun normalized(): OsmTag = OsmTag(key.normalizedOsmKey(), value.trim().lowercase())

    internal fun normalizedPair(): Pair<String, String> = key.normalizedOsmKey() to value.trim().lowercase()
}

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
    /**
     * What a place of one of [tags] must or must not carry beyond [requiredFacts]: "Overnight" lists a
     * car park only when it allows motorhomes, and a campsite unless it turns them away.
     */
    val tagFacts: Map<OsmTag, TagFacts> = emptyMap(),
) {
    private val normalizedTagFacts: Map<OsmTag, List<TagFacts>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (tagFacts.isEmpty()) {
            emptyMap()
        } else {
            val grouped = LinkedHashMap<OsmTag, MutableList<TagFacts>>(tagFacts.size)
            for ((tag, rules) in tagFacts) {
                grouped.getOrPut(tag.normalized()) { ArrayList(1) }.add(rules)
            }
            grouped
        }
    }

    internal val normalizedRequiredFacts: Map<String, Set<String>>? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        normalizeRequiredFacts(requiredFacts)
    }

    internal fun admitsRequiredFacts(facts: Map<String, String>): Boolean {
        val req = normalizedRequiredFacts ?: return false
        return req.isEmpty() || facts.matchesNormalizedRequiredFacts(req)
    }

    internal fun rulesFor(tag: OsmTag): List<TagFacts> =
        if (tagFacts.isEmpty()) emptyList() else normalizedTagFacts[tag.normalized()].orEmpty()

    internal fun mergedRequiredFor(tag: OsmTag): Map<String, Set<String>>? {
        var merged: Map<String, Set<String>>? = normalizedRequiredFacts ?: return null
        for (rule in rulesFor(tag)) {
            val req = rule.normalizedRequired ?: return null
            if (req.isEmpty()) continue
            merged = mergeRequiredFacts(merged!!, req) ?: return null
        }
        return merged
    }

    internal val normalizedRuleTags: List<OsmTag> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        if (tagFacts.isEmpty()) {
            tags.map { it.normalized() }.distinct()
        } else {
            buildList(tags.size + tagFacts.size) {
                val seen = HashSet<OsmTag>(tags.size + tagFacts.size)
                for (tag in tags) {
                    val norm = tag.normalized()
                    if (seen.add(norm)) add(norm)
                }
                for (tag in tagFacts.keys) {
                    val norm = tag.normalized()
                    if (seen.add(norm)) add(norm)
                }
            }
        }
    }

    internal val normalizedRulePairs: Set<Pair<String, String>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        normalizedRuleTags.mapTo(HashSet(normalizedRuleTags.size)) { it.key to it.value }
    }

    /**
     * Whether a place tagged [key]=[value] (splitting `;`-delimited OSM tag values) with [facts]
     * belongs to the category by [tagFacts]: a tag without a rule (or a place of no tag of the
     * category) always does, and every listed tag value's rules must admit [facts].
     */
    fun admits(
        key: String?,
        value: String?,
        facts: Map<String, String>,
    ): Boolean {
        if (tagFacts.isEmpty() || key == null || value == null) return true
        val normalizedKey = key.trim().lowercase()
        return value.osmTagValues().all { token ->
            normalizedTagFacts[OsmTag(normalizedKey, token)]?.all { it.admits(facts) } ?: true
        }
    }

    /**
     * The category as a source without facts can ask it (the map's base tiles, Pinakes): only its
     * tags without a rule; null when none is left or when [requiredFacts] apply to every place.
     */
    internal fun withoutFactRules(): SearchCategory? {
        if (requiredFacts.isNotEmpty()) return null
        if (tagFacts.isEmpty()) return this
        val plain = tags.filter { it.normalized() !in normalizedTagFacts }
        return if (plain.isEmpty()) null else copy(tags = plain, tagFacts = emptyMap())
    }

    /** True when this category searches motorhome, caravan, or camping overnight sites. */
    internal fun isOvernightCategory(): Boolean =
        this == OVERNIGHT_CATEGORY || tags.any { it.normalized().let { n -> n == CARAVAN_SITE_TAG || n == CAMP_SITE_TAG } }

    /** True when this category strictly asks for campsites (`tourism=camp_site` alone). */
    internal fun isCampsiteOnlyCategory(): Boolean = tags.size == 1 && tags[0].normalized() == CAMP_SITE_TAG

    /**
     * Whether sites in this category carry `maxlength` or `maxheight` limits that should hide places
     * shorter or lower than Settings → My vehicle.
     */
    internal fun hidesTooShortForVehicle(): Boolean = tagFacts.isNotEmpty() || tags.any { it.normalizedPair() in MOTORHOME_SEARCH_TAGS }
}

internal val MOTORHOME_SEARCH_TAGS: Set<Pair<String, String>> =
    setOf(
        "tourism" to "caravan_site",
        "tourism" to "camp_site",
        "amenity" to "sanitary_dump_station",
        "amenity" to "water_point",
    )

/**
 * The offline maps' places of [category]. A tag whose rule requires facts ("Overnight"'s car parks)
 * is asked on its own with them, as LPG is: the offline answers are capped nearest first, and the
 * many car parks that say nothing about motorhomes would otherwise crowd out the campsites and the
 * few car parks that do. Null when no ask could be answered.
 */
internal suspend fun OfflinePlaceSearch.searchCategoryByRules(
    category: SearchCategory,
    area: SearchArea,
): List<OfflinePlace>? {
    suspend fun safeAsk(
        tags: List<OsmTag>,
        facts: Map<String, Set<String>>,
    ): List<OfflinePlace>? =
        try {
            searchCategory(tags, area, facts)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    val normalizedTags = category.tags.map { it.normalized() }.distinct()
    val baseRequired = category.normalizedRequiredFacts ?: return emptyList()
    val ruled = normalizedTags.filter { category.rulesFor(it).any { rule -> rule.required.isNotEmpty() } }
    if (ruled.isEmpty()) return safeAsk(normalizedTags, baseRequired)
    val plainTags = normalizedTags - ruled.toSet()
    val asks =
        buildList {
            if (plainTags.isNotEmpty()) add(plainTags to baseRequired)
            for (tag in ruled) {
                val merged = category.mergedRequiredFor(tag)
                if (merged != null) add(listOf(tag) to merged)
            }
        }
    if (asks.isEmpty()) return emptyList()
    val answers = asks.map { (tags, facts) -> safeAsk(tags, facts) }
    if (answers.all { it == null }) return null
    val mergedByKey = LinkedHashMap<Any, OfflinePlace>()
    for (place in answers.asSequence().filterNotNull().flatten()) {
        val key: Any = place.osm ?: place
        val prev = mergedByKey[key]
        mergedByKey[key] =
            if (prev == null) {
                place
            } else {
                prev.copy(
                    address = prev.address ?: place.address,
                    openingHours = prev.openingHours ?: place.openingHours,
                    locality = prev.locality ?: place.locality,
                    facts = prev.facts + place.facts,
                )
            }
    }
    val view = area.viewToAsk
    val sorted = mergedByKey.values.sortedBy { distanceMeters(it.point, area.centre) }
    if (view == null) return sorted.take(WordSearch.RESULTS)
    val (inside, outside) = sorted.partition { view.contains(it.point) }
    return inside.take(WordSearch.RESULTS) + outside.take(WordSearch.RESULTS)
}

internal fun normalizeFactValues(values: Set<String>): Set<String> {
    if (values.isEmpty()) return emptySet()
    val out = LinkedHashSet<String>(values.size)
    for (raw in values) {
        val normalized = raw.trim().lowercase()
        if (normalized.isNotEmpty()) out.add(normalized)
    }
    return out
}

internal fun normalizeRequiredFacts(required: Map<String, Set<String>>): Map<String, Set<String>>? =
    if (required.isEmpty()) emptyMap() else mergeRequiredFacts(required, emptyMap())

private fun normalizeRefusedFacts(refused: Map<String, Set<String>>): Map<String, Set<String>> {
    if (refused.isEmpty()) return emptyMap()
    val out = LinkedHashMap<String, MutableSet<String>>(refused.size)
    for ((rawKey, rawValues) in refused) {
        val values = normalizeFactValues(rawValues)
        if (values.isEmpty()) continue
        out.getOrPut(rawKey.normalizedOsmKey()) { LinkedHashSet() }.addAll(values)
    }
    return out
}

private fun mergeRequiredFacts(
    base: Map<String, Set<String>>,
    extra: Map<String, Set<String>>,
): Map<String, Set<String>>? {
    val out = LinkedHashMap<String, Set<String>>(base.size + extra.size)

    fun addConstraint(
        rawKey: String,
        rawValues: Set<String>,
    ): Boolean {
        val key = rawKey.normalizedOsmKey()
        val values = normalizeFactValues(rawValues)
        // A non-empty value set containing only blanks can never match any non-empty OSM value.
        if (rawValues.isNotEmpty() && values.isEmpty()) return false
        val prev = out[key]
        out[key] =
            when {
                prev == null -> values
                prev.isEmpty() -> values
                values.isEmpty() -> prev
                else -> (prev intersect values).also { if (it.isEmpty()) return false }
            }
        return true
    }

    for ((key, values) in base) {
        if (!addConstraint(key, values)) return null
    }
    for ((key, values) in extra) {
        if (!addConstraint(key, values)) return null
    }
    return out
}

/**
 * The facts a place of one tag of a category must carry ([required]: each key with one of its
 * values and no `no` in its `;` list unless `no` is one of them, or an empty set when the key only
 * needs a value; see [matchesRequiredFacts]) and must not carry ([refused]: no key with one of its
 * values). A fact the place does not state, or states blank, fails [required] and passes [refused]:
 * unknown stays in.
 */
data class TagFacts(
    val required: Map<String, Set<String>> = emptyMap(),
    val refused: Map<String, Set<String>> = emptyMap(),
) {
    internal val normalizedRequired: Map<String, Set<String>>? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        normalizeRequiredFacts(required)
    }

    internal val normalizedRefused: Map<String, Set<String>> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        normalizeRefusedFacts(refused)
    }

    fun admits(facts: Map<String, String>): Boolean {
        val req = normalizedRequired ?: return false
        return facts.matchesNormalizedRequiredFacts(req) &&
            normalizedRefused.none { (key, values) ->
                val factValues = facts.osmTagValues(key)
                factValues.isNotEmpty() && values.any { it in factValues }
            }
    }

    /** The keys the rule reads, which a source must fetch to apply it. */
    val keys: Set<String> get() = required.keys + refused.keys
}

/** One tile of the search page's grid: the word it shows, which is also the text its tap searches. */
data class SearchGridKind(
    val label: String,
) {
    /** The kind of place the tile's search marks on the map: its [label] is a category's word ([searchCategoryOf]). */
    val category: SearchCategory get() = checkNotNull(searchCategoryIfLoaded(label)) { "$label names no category" }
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
): SearchCategory? = searchCategoryOf(text, languages, onlyIfLoaded = false)

/**
 * Same as [searchCategoryOf], consulting [CategoryPresets] only when already loaded in memory so
 * Compose UI and main-thread state getters never trigger synchronous bundled-asset disk reads.
 */
fun searchCategoryIfLoaded(
    text: String,
    languages: List<String> = listOf("en"),
): SearchCategory? = searchCategoryOf(text, languages, onlyIfLoaded = true)

private fun searchCategoryOf(
    text: String,
    languages: List<String>,
    onlyIfLoaded: Boolean,
): SearchCategory? {
    val norm = normalizeForMatch(text)
    if (norm.length < 2) return null
    for (lang in languages) {
        val base = lang.substringBefore('-').lowercase()
        LANGUAGE_EXTRA_CATEGORIES[base]?.get(norm)?.let { return it }
        if (base == "en") {
            CATEGORIES_BY_WORDS[norm]?.let { return it }
        }
        val tags =
            if (onlyIfLoaded) {
                CategoryPresets.lookupIfLoaded(norm, listOf(lang))
            } else {
                CategoryPresets.lookup(norm, listOf(lang))
            }
        tags?.let { return searchCategoryForTags(it) }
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

private val PARKING_TAG = OsmTag("amenity", "parking")

/**
 * Motorhome sites, open campsites that do not turn motorhomes or caravans away, and car parks that
 * allow motorhomes to park (`motorhome=yes|designated`) unless private, closed, customer-only, or
 * refusing overnight stays or camping.
 */
internal val OVERNIGHT_CATEGORY: SearchCategory =
    searchCategoryForTags(listOf(CARAVAN_SITE_TAG, CAMP_SITE_TAG, PARKING_TAG)).copy(
        tagFacts =
            mapOf(
                CAMP_SITE_TAG to
                    TagFacts(
                        refused =
                            mapOf(
                                "access" to setOf("private", "no"),
                                "motorhome" to setOf("no"),
                                "caravans" to setOf("no"),
                                "caravan" to setOf("no"),
                            ),
                    ),
                PARKING_TAG to
                    TagFacts(
                        required = mapOf("motorhome" to setOf("yes", "designated")),
                        refused =
                            mapOf(
                                "access" to setOf("private", "no", "customers"),
                                "overnight" to setOf("no"),
                                "camping" to setOf("no"),
                            ),
                    ),
            ),
    )

/**
 * The English words that ask for [OVERNIGHT_CATEGORY], whatever language is in view. Bare "aire"
 * stays French only ([LANGUAGE_EXTRA_CATEGORIES]): elsewhere it is the start of town and brand names.
 */
private val OVERNIGHT_WORDS: List<String> =
    listOf("overnight", "overnight stay", "overnight parking", "overnight stop")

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
        "campervan" to listOf(CARAVAN_SITE_TAG),
        "camper stop" to listOf(CARAVAN_SITE_TAG),
        "camperstop" to listOf(CARAVAN_SITE_TAG),
        "rv park" to listOf(CARAVAN_SITE_TAG),
        "rv site" to listOf(CARAVAN_SITE_TAG),
        "stellplatz" to listOf(CARAVAN_SITE_TAG),
        "stellplatze" to listOf(CARAVAN_SITE_TAG),
        "wohnmobilstellplatz" to listOf(CARAVAN_SITE_TAG),
        "aire de camping car" to listOf(CARAVAN_SITE_TAG),
        "aire camping car" to listOf(CARAVAN_SITE_TAG),
        "aire de service" to listOf(CARAVAN_SITE_TAG, DUMP_STATION_TAG),
        "area sosta" to listOf(CARAVAN_SITE_TAG),
        "area di sosta" to listOf(CARAVAN_SITE_TAG),
        "area sosta camper" to listOf(CARAVAN_SITE_TAG),
        "area autocaravanas" to listOf(CARAVAN_SITE_TAG),
        "dump station" to listOf(DUMP_STATION_TAG),
        "camper service" to listOf(DUMP_STATION_TAG),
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
        "park and ride" to listOf(PARKING_TAG),
        "park & ride" to listOf(PARKING_TAG),
        "park+ride" to listOf(PARKING_TAG),
        "p+r" to listOf(PARKING_TAG),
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
                "ubernachten" to OVERNIGHT_CATEGORY,
                "autogas" to LPG_CATEGORY,
                "lpg" to LPG_CATEGORY,
            ),
        "fr" to
            mapOf(
                "aire" to OVERNIGHT_CATEGORY,
                "aires" to OVERNIGHT_CATEGORY,
                "aire de camping car" to searchCategoryForTags(listOf(CARAVAN_SITE_TAG)),
                "aire de service" to searchCategoryForTags(listOf(CARAVAN_SITE_TAG, DUMP_STATION_TAG)),
                "gpl" to LPG_CATEGORY,
                "lpg" to LPG_CATEGORY,
            ),
        "it" to
            mapOf(
                "area sosta" to searchCategoryForTags(listOf(CARAVAN_SITE_TAG)),
                "area di sosta" to searchCategoryForTags(listOf(CARAVAN_SITE_TAG)),
                "area sosta camper" to searchCategoryForTags(listOf(CARAVAN_SITE_TAG)),
                "gpl" to LPG_CATEGORY,
                "lpg" to LPG_CATEGORY,
            ),
        "es" to
            mapOf(
                "area autocaravanas" to searchCategoryForTags(listOf(CARAVAN_SITE_TAG)),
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
        for (word in OVERNIGHT_WORDS) put(normalizeForMatch(word), OVERNIGHT_CATEGORY)
    }

private val FUEL_TAG = OsmTag("amenity", "fuel")

/**
 * Whether [text] as a whole names petrol stations: the app's English words ("fuel", "petrol station",
 * "gas station") or, once loaded, a preset name in any language ("Tankstelle", "gasolinera"). Never
 * reads the bundled presets, so it is safe on the main thread.
 */
internal fun namesFuelStations(text: String): Boolean {
    val norm = normalizeForMatch(text)
    val english = CATEGORIES_BY_WORDS[norm]
    return (english != null && english.tags == listOf(FUEL_TAG) && english.requiredFacts.isEmpty()) ||
        CategoryPresets.namesTagInAnyLanguageIfLoaded(norm, FUEL_TAG)
}

internal fun SearchState.effectiveResultsCategory(): SearchCategory? =
    if (resultsCategoryQuery.isNotEmpty() && resultsCategoryQuery.trim() == resultsQuery.trim()) {
        resultsCategory
    } else {
        searchCategoryIfLoaded(resultsQuery)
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
    if (!shown || asksPinakesOnly(searchQueryText(resultsQuery)) ||
        (photon == SourceState.Idle && pinakes == SourceState.Idle && overpass == SourceState.Idle)
    ) {
        return null
    }
    return effectiveResultsCategory()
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
        if (filters.hasChargerFilter || filters.hasOvernightFilter) {
            null
        } else {
            resolvedCategory()?.withoutFactRules()
        }

/**
 * The map zoom from which the base map's tiles hold every point of interest (OpenMapTiles' `poi`,
 * Shortbread's `pois`), so a search for a kind of place marks all of them in view ([categoryOnMap]).
 * Further out the tiles hold few or none.
 */
const val CATEGORY_MARKS_MIN_ZOOM = 14.0

/**
 * Whether [zoom] is further out than [CATEGORY_MARKS_MIN_ZOOM], using [reaches] so a camera
 * animation settled a rounding error under 14.0 still counts as having reached the tiles' places.
 */
internal fun marksTooFarForZoom(zoom: Double): Boolean = !(zoom reaches CATEGORY_MARKS_MIN_ZOOM)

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
    onlyIfLoaded: Boolean = false,
): List<OsmPlaceCategory> {
    val norm = normalizeForMatch(query)
    if (norm.isEmpty()) {
        val quickSet = QUICK_OSM_PLACE_TAGS.toSet()
        val quick = QUICK_OSM_PLACE_TAGS.mapNotNull { tag -> categories.firstOrNull { it.tag == tag } }
        return quick + categories.filterNot { it.tag in quickSet }
    }
    val presetTags = searchCategoryOf(query, languages, onlyIfLoaded)?.tags?.toSet().orEmpty()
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
