package to.pubky.maps.search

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
 * Pinakes caps `tags` at 5 labels, or 3 with `match=all` (HTTP 400 past that): keeping up to 3 lets
 * every multi-tag search ask `match=all` without failing.
 */
internal const val MAX_TAG_FILTERS = 3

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
