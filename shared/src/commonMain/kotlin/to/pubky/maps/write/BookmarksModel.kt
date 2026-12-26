package to.pubky.maps.write

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.normalizeForMatch

/** How the Bookmarked places page orders rows. */
enum class BookmarkSort(
    val label: String,
) {
    Newest("Newest"),
    Nearest("Nearest"),
    Name("Name"),
}

/** Unique key for one bookmark row (a place may be kept both on phone and homeserver). */
data class BookmarkKey(
    val place: String,
    val kept: Kept,
)

/** A bookmark row paired with its resolved point and optional distance from the reference point. */
data class BookmarkRowItem(
    val row: SavedRow,
    val point: GeoPoint?,
    val distanceMeters: Double?,
)

/**
 * Extracts the place's kind label from a kept bookmark [summary] (e.g. `"Café"` from
 * `"Café · Napfgasse 4, 8001 Zürich"`, or `"Park"` when no address is stored). Returns null when the
 * summary looks like an address or locality alone (contains `,` or digits without `" · "`).
 */
fun bookmarkKind(summary: String?): String? {
    val text = summary?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (" · " in text) {
        return text.substringBefore(" · ").trim().takeIf { it.isNotEmpty() }
    }
    return text.takeUnless { ',' in it || it.any(Char::isDigit) }
}

/** Distinct bookmark kinds present in [places], most frequent first (tie-breaking alphabetically). */
fun bookmarkKinds(places: List<SavedRow>): List<String> =
    places
        .mapNotNull { bookmarkKind(it.summary) }
        .groupingBy { it }
        .eachCount()
        .entries
        .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.lowercase() })
        .map { it.key }

/**
 * Filters [places] by [kindFilter] and [query] (accents/case folded via [normalizeForMatch] against
 * name, summary, formatted coordinates and link) and sorts them according to [sort].
 */
fun filterAndSortBookmarks(
    places: List<SavedRow>,
    sort: BookmarkSort,
    kindFilter: String?,
    query: String,
    referencePoint: GeoPoint?,
    points: Map<String, GeoPoint> = emptyMap(),
): List<BookmarkRowItem> {
    val normalizedQuery = normalizeForMatch(query)
    val queryTokens = if (normalizedQuery.isEmpty()) emptyList() else normalizedQuery.split(' ')
    val indexed =
        places.mapIndexedNotNull { index, row ->
            if (kindFilter != null && bookmarkKind(row.summary) != kindFilter) return@mapIndexedNotNull null
            val point = row.point ?: points[row.place] ?: geoLinkPoint(row.place)
            if (queryTokens.isNotEmpty()) {
                val haystack =
                    normalizeForMatch(
                        listOfNotNull(
                            row.name,
                            row.summary,
                            whereText(row.place, point),
                            placeText(row.place),
                            row.place,
                        ).joinToString(" "),
                    )
                if (!queryTokens.all { token -> token in haystack }) return@mapIndexedNotNull null
            }
            val meters = if (referencePoint != null && point != null) distanceMeters(referencePoint, point) else null
            IndexedBookmark(index = index, item = BookmarkRowItem(row = row, point = point, distanceMeters = meters))
        }
    val comparator: Comparator<IndexedBookmark> =
        when (sort) {
            BookmarkSort.Newest -> {
                compareByDescending<IndexedBookmark> { it.item.row.pending }
                    .thenByDescending { it.item.row.savedAt }
                    .thenBy { it.index }
            }

            BookmarkSort.Nearest -> {
                compareBy<IndexedBookmark> { it.item.distanceMeters ?: Double.POSITIVE_INFINITY }
                    .thenBy { bookmarkDisplayName(it.item.row).lowercase() }
                    .thenBy { it.item.row.place }
            }

            BookmarkSort.Name -> {
                compareBy<IndexedBookmark> { bookmarkDisplayName(it.item.row).lowercase() }
                    .thenBy { it.item.row.place }
            }
        }
    return indexed.sortedWith(comparator).map { it.item }
}

private data class IndexedBookmark(
    val index: Int,
    val item: BookmarkRowItem,
)

private fun bookmarkDisplayName(row: SavedRow): String = row.name ?: placeText(row.place)
