package to.pubky.maps.search

import to.pubky.maps.config.ServerChecker
import to.pubky.maps.place.PlaceRef

/**
 * Search as the app runs it, for the life of the process: the map's search bar ([controller]), the
 * search for an end of the directions in the route panel ([start]: its own text and results, so
 * choosing a start leaves the map's search as it was), and the recent searches both share.
 * [checkPinakes] asks an address the user adds to the Pinakes list whether it is a Pinakes the app
 * can read ([checkPinakesServer]); [pinakesShapes] says which servers of the list the app leaves out.
 */
class SearchServices(
    val controller: SearchController,
    val recents: RecentSearchStore,
    val start: SearchController? = null,
    val checkPinakes: ServerChecker? = null,
    val pinakesShapes: PinakesCardShapes? = null,
    val alongRoute: AlongRouteSearch? = null,
    /** Resolves a text-only stop from an incoming multi-stop map link near [SearchArea]. */
    val geocodeStop: (suspend (query: String, near: SearchArea) -> PlaceRef?)? = null,
)
