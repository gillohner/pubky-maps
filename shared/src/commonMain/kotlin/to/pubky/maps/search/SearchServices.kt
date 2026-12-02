package to.pubky.maps.search

/**
 * Search as the app runs it, for the life of the process: the map's search bar ([controller]), the
 * search for the start of directions in the route card ([start]: its own text and results, so
 * choosing a start leaves the map's search as it was), and the recent searches both share.
 */
class SearchServices(
    val controller: SearchController,
    val recents: RecentSearchStore,
    val start: SearchController? = null,
)
