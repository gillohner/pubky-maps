package to.pubky.maps.search

import kotlinx.coroutines.CancellationException
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.offline.OfflinePlaceSearch
import to.pubky.maps.write.LabelResult
import to.pubky.maps.write.tagLabel

/**
 * A search narrowed by one or more Pubky `#tag` tokens in the bar (`#coffee`, `#coffee #cake`,
 * `schober #coffee`, `events #meetup`): asks Pinakes with `tags=` (and `match=all` when several),
 * optional [text] (as `q=` or an OSM `category=`), and `type=Place,Event` (or `type=Event` when
 * [eventsOnly]).
 */
data class TagSearch(
    /** Valid normalized tag labels, at most [MAX_TAG_FILTERS]. */
    val tags: List<String>,
    /** Remaining non-tag words beside the tags, or null when only tags (and maybe "events") were typed. */
    val text: String?,
    /** True when the remaining text is "events" as a whole (`events #meetup`): asks `type=Event` alone. */
    val eventsOnly: Boolean = false,
)

/**
 * Filter chips the user can pick over search results to narrow Pinakes by resource [type] (`type=`)
 * and Pubky [tags] (`tags=`).
 */
enum class SearchTypeFilter {
    Places,
    Events,
}

/**
 * Filter chips offered on overnight, motorhome, and camping search results. A filter with [factKeys]
 * reads only those OpenStreetMap tags; when offline maps hold none of them, [offlineLine] says so
 * instead of "nothing matches" ([overnightFiltersWithoutFacts]).
 */
enum class OvernightFilter(
    val label: String,
    val factKeys: Set<String> = emptySet(),
    val offlineLine: String? = null,
) {
    Free("Free"),
    Power("Power", setOf("power_supply"), "Your offline maps don't say which sites have power"),
    Water("Water", setOf("water_point", "drinking_water"), "Your offline maps don't say which sites have water"),
    Dump(
        "Dump",
        setOf("sanitary_dump_station", "sanitary_dump_station:grey_water", "sanitary_dump_station:chemical_toilet"),
        "Your offline maps don't say which sites have a dump station",
    ),
    Toilets("Toilets", setOf("toilets"), "Your offline maps don't say which sites have toilets"),
    Showers("Showers", setOf("shower"), "Your offline maps don't say which sites have showers"),
    Dogs("Dogs allowed", setOf("dog"), "Your offline maps don't say which sites allow dogs"),
    Laundry("Laundry", setOf("washing_machine", "laundry"), "Your offline maps don't say which sites have a laundry"),

    /**
     * Spots most of whose stays that answered said "Quiet" ([StaySummary.quiet]) or "In nature"
     * ([StaySummary.surroundings]). Maps say nothing of noise or surroundings, so they keep stay
     * spots alone, and are offered only where a search lists them ([overnightFilterChips]'s
     * `includeStaySpotFilters`): not along a route, zoomed out, or on a plain-text search.
     */
    Quiet("Quiet"),
    Nature("Nature"),
    OpenNow("Open now"),
    AllYear("Open all year"),
    NoCampsites("No campsites"),
    ;

    /** True when this filter reads only Pubky stay posts (`Slept here`), never OpenStreetMap tags. */
    val isStaySpotFilter: Boolean
        get() = this == Quiet || this == Nature
}

/**
 * Visible [OvernightFilter]s for chip rows and icon bars: omits `No campsites` unless
 * [includeNoCampsites] or selected, and omits stay-spot-only filters (`Quiet`, `Nature`) unless
 * [includeStaySpotFilters] or that filter is already selected.
 */
internal fun visibleOvernightFilters(
    filters: OvernightFilters,
    includeNoCampsites: Boolean,
    includeStaySpotFilters: Boolean,
): List<OvernightFilter> =
    OvernightFilter.entries.filter { filter ->
        when {
            filter == OvernightFilter.NoCampsites -> includeNoCampsites || filters.noCampsites
            filter.isStaySpotFilter -> includeStaySpotFilters || filters.isSelected(filter)
            else -> true
        }
    }

/**
 * The [OvernightFilter]s whose [OvernightFilter.factKeys] no offline map around [area] holds: areas saved
 * and region search files built before those tags were kept. Empty when the maps cannot be read.
 */
internal suspend fun OfflinePlaceSearch.overnightFiltersWithoutFacts(area: SearchArea): Set<OvernightFilter> =
    OvernightFilter.entries
        .filter { filter ->
            filter.factKeys.isNotEmpty() &&
                try {
                    hasFactKeys(filter.factKeys, area) == false
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
        }.toSet()

/** Active overnight/motorhome/camping filter flags shared between main search and along-route search. */
data class OvernightFilters(
    val free: Boolean = false,
    val power: Boolean = false,
    val water: Boolean = false,
    val dump: Boolean = false,
    val toilets: Boolean = false,
    val showers: Boolean = false,
    val dogs: Boolean = false,
    val laundry: Boolean = false,
    val quiet: Boolean = false,
    val nature: Boolean = false,
    val openNow: Boolean = false,
    val allYear: Boolean = false,
    val noCampsites: Boolean = false,
) {
    val active: Boolean
        get() =
            free || power || water || dump || toilets || showers || dogs || laundry || quiet || nature || openNow || allYear ||
                noCampsites

    /**
     * Whether a stay spot ([StaySpotSource]) can pass: it says nothing of fees, services or hours, so any
     * filter but Quiet, Nature and No campsites leaves every spot out, and then none is asked.
     */
    val canListStaySpot: Boolean
        get() = !(free || power || water || dump || toilets || showers || dogs || laundry || openNow || allYear)

    fun isSelected(filter: OvernightFilter): Boolean =
        when (filter) {
            OvernightFilter.Free -> free
            OvernightFilter.Power -> power
            OvernightFilter.Water -> water
            OvernightFilter.Dump -> dump
            OvernightFilter.Toilets -> toilets
            OvernightFilter.Showers -> showers
            OvernightFilter.Dogs -> dogs
            OvernightFilter.Laundry -> laundry
            OvernightFilter.Quiet -> quiet
            OvernightFilter.Nature -> nature
            OvernightFilter.OpenNow -> openNow
            OvernightFilter.AllYear -> allYear
            OvernightFilter.NoCampsites -> noCampsites
        }

    fun toggle(filter: OvernightFilter): OvernightFilters =
        when (filter) {
            OvernightFilter.Free -> copy(free = !free)
            OvernightFilter.Power -> copy(power = !power)
            OvernightFilter.Water -> copy(water = !water)
            OvernightFilter.Dump -> copy(dump = !dump)
            OvernightFilter.Toilets -> copy(toilets = !toilets)
            OvernightFilter.Showers -> copy(showers = !showers)
            OvernightFilter.Dogs -> copy(dogs = !dogs)
            OvernightFilter.Laundry -> copy(laundry = !laundry)
            OvernightFilter.Quiet -> copy(quiet = !quiet)
            OvernightFilter.Nature -> copy(nature = !nature)
            OvernightFilter.OpenNow -> copy(openNow = !openNow)
            OvernightFilter.AllYear -> copy(allYear = !allYear)
            OvernightFilter.NoCampsites -> copy(noCampsites = !noCampsites)
        }

    fun summaryLabel(): String =
        OvernightFilter.entries
            .filter(::isSelected)
            .joinToString(" · ") { it.label }

    /** The line for an empty list when a chosen filter reads tags that offline maps lack ([without]); null otherwise. */
    fun offlineMissingLine(without: Set<OvernightFilter>): String? =
        OvernightFilter.entries.firstOrNull { isSelected(it) && it in without }?.offlineLine

    /** Active stay-spot-only filters (`Quiet`, `Nature`), in display order. */
    fun selectedStaySpotFilters(): List<OvernightFilter> = OvernightFilter.entries.filter { it.isStaySpotFilter && isSelected(it) }
}

/** Active filter chips over the current results ([SearchState.filters]). */
data class SearchFilters(
    val type: SearchTypeFilter? = null,
    val tags: List<String> = emptyList(),
    /** Selected OSM `socket:<key>` plug filter for EV charging results (e.g. `"type2_combo"`). */
    val chargerPlug: String? = null,
    /** Selected minimum charger power output in kW (e.g. `50` for `50+ kW`). */
    val minPowerKw: Int? = null,
    /** Sort fuel station results by cheapest price for [fuelGrade] (or the active default grade). */
    val cheapestFuel: Boolean = false,
    /** Selected fuel grade used for sorting by cheapest and highlighting prices on rows. */
    val fuelGrade: FuelGrade? = null,
    /** When true, keeps only EV charging stations with at least one connector currently available. */
    val availableOnly: Boolean = false,
    /** Active overnight/motorhome/camping filters ([OvernightFilter]: `Free`, `Power`, … `No campsites`). */
    val overnight: OvernightFilters = OvernightFilters(),
) {
    val active: Boolean get() = type != null || tags.isNotEmpty() || hasChargerFilter || hasFuelFilter || hasOvernightFilter

    /** True when the filter narrows to Pubky tags or events, so Photon and unmarked OSM tile badges are omitted. */
    val pinakesOnly: Boolean get() = tags.isNotEmpty() || type == SearchTypeFilter.Events

    /** True when an EV charging plug, minimum power, or availability filter is active. */
    val hasChargerFilter: Boolean get() = chargerPlug != null || minPowerKw != null || availableOnly

    /** True when a fuel-price sort or fuel grade chip is active. */
    val hasFuelFilter: Boolean get() = cheapestFuel || fuelGrade != null

    /** True when any overnight/motorhome/camping filter chip is active. */
    val hasOvernightFilter: Boolean get() = overnight.active
}

/** Standard minimum kW thresholds offered in the EV charger filter chip. */
internal val CHARGER_POWER_OPTIONS: List<Int> = listOf(11, 22, 50, 100, 150, 300)

/**
 * Pinakes caps `tags` at 5 labels, or 3 with `match=all` (HTTP 400 past that): keeping up to 3 lets
 * every multi-tag search ask `match=all` without failing.
 */
internal const val MAX_TAG_FILTERS = 3

/** At most this many unpicked tag facet chips are offered over results so the strip stays scannable. */
internal const val MAX_TAG_CHIPS = 5

/**
 * How many items one `#tag` search asks from Pinakes: larger than [SearchRanking.MAX_RESULTS] because
 * `type=Place,Event` can return past events that are filtered out client-side.
 */
internal const val TAG_SEARCH_PER_ASK = 30

/**
 * Reads `#tag` tokens out of [text] (`#coffee`, `schober #coffee`, `events #meetup`). A `#` token
 * needs at least one letter (`Apt #4` stays plain text), no extra `#`, and must become a valid
 * Pubky tag label via [tagLabel]; a lone `#` after an existing tag is dropped so typing `#coffee #`
 * keeps `#coffee` results until the next tag starts. Null when there are no valid `#tag` tokens.
 */
fun parseTagSearch(text: String): TagSearch? {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return null
    val tags = ArrayList<String>()
    val words = ArrayList<String>()
    for (token in trimmed.split(WHITESPACE)) {
        if (token == "#") continue
        if (token.startsWith("#") && token.length > 1) {
            val raw = token.substring(1)
            val parsed = if ('#' !in raw && raw.any { it.isLetter() }) tagLabel(raw) as? LabelResult.Valid else null
            if (parsed != null) {
                tags += parsed.label
                continue
            }
        }
        words += token
    }
    if (tags.isEmpty()) return null
    val deduped = tags.distinct().take(MAX_TAG_FILTERS)
    val remaining = words.joinToString(" ").trim()
    if (remaining.isEmpty()) return TagSearch(deduped, text = null)
    val eventsOnly = isEventSearch(remaining)
    return TagSearch(
        tags = deduped,
        text = if (eventsOnly) null else remaining,
        eventsOnly = eventsOnly,
    )
}

/** Unwraps `geo:0,0?q=...` to its query text when [query] is a `geo:` search URI. */
internal fun searchQueryText(query: String): String {
    val trimmed = query.trim()
    if (!trimmed.startsWith("geo:", ignoreCase = true)) return trimmed
    return (parseGeoInput(trimmed) as? GeoInput.Query)?.text ?: trimmed
}

private val WHITESPACE = Regex("\\s+")
