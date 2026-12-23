package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.datetime.TimeZone
import org.maplibre.compose.map.MapState
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.RouteStart
import to.pubky.maps.routing.chooseEndText
import to.pubky.maps.search.RecentSearchStore
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchController
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.rowsTellTime
import to.pubky.maps.ui.SystemBack
import kotlin.time.Clock

/**
 * The start a search result is for directions: the place at its point, named as the list names it;
 * null for a result without a point (a web page no source placed), which no route can start at.
 */
internal fun routeStartOf(result: SearchResult): RouteStart? {
    val place = result.place
    val point = place.point ?: return null
    return RouteStart(place.uri, point, place.title, place.osm)
}

/** Which end of a route the route panel's search is open for. */
enum class RouteEndChoice {
    /** The route's other end than the place: the user's position or a chosen start. */
    Other,

    /** The place the directions were opened on: a pick routes to (from, swapped) another place in its stead. */
    Place,
}

/** The start search's page shows: opened ([choosing]) for directions on the place page ([open]) that do not guide. */
internal fun startSearchShown(
    choosing: Boolean,
    open: Directions?,
): Boolean = choosing && open != null && !open.guiding

/**
 * A start search still open ([choosing]) for directions that closed, went to another place or
 * started guiding ([open]) closes its [controller]: true, the caller forgets it was open.
 */
internal fun closeLeftStartSearch(
    choosing: Boolean,
    open: Directions?,
    controller: SearchController,
): Boolean {
    if (!choosing || startSearchShown(choosing, open)) return false
    controller.close()
    return true
}

/**
 * A place picked in the start search [controller] (a row, a recent place, a lone result of Search)
 * becomes the start of the open [directions] ([DirectionsController.routeFrom]), or, when the search
 * is for the place's own end, goes to [asPlace] (the directions then go to it instead), and the
 * search closes: true. A pick with no point goes back to the list, to pick another; with no pick
 * nothing happens: false, the page stays.
 */
internal fun takeStartPick(
    controller: SearchController,
    directions: DirectionsController,
    asPlace: ((SearchResult) -> Unit)? = null,
): Boolean {
    val state = controller.state.value
    val picked = state.selected?.takeIf { state.mode == SearchMode.Selected } ?: return false
    val start = routeStartOf(picked)
    if (start == null) {
        controller.startEditing()
        return false
    }
    // Closed first: the place's own search closes with a place opened in its stead.
    controller.close()
    if (asPlace != null) asPlace(picked) else directions.routeFrom(start)
    return true
}

/**
 * What the search for an end of [open] says in its empty bar: "Choose start" for the end the route
 * starts at, "Choose destination" for the one it ends at; the place is the end until the user swaps them.
 */
internal fun endSearchHint(
    choice: RouteEndChoice,
    open: Directions,
): String = chooseEndText(start = (choice == RouteEndChoice.Place) == open.reversed)

/**
 * The route panel's search for one of the route's ends ([choosing]; null while closed) while the
 * directions it is for ([open]) are shown and not guiding: its own [controller], asked for the map in
 * view as the map's search is, with the recent searches, its results credited by [creditsFor]. A
 * picked result (a row, a recent place, a lone result of Search) becomes the directions' start
 * ([DirectionsController.routeFrom]), or the place they go to when the search is for the place's end
 * ([onPickPlace]), and the page closes ([onDone]); its **Your location** row ([onYourLocation], for a
 * route from a chosen start) routes from the user's position again. Back or the bar's arrow closes it
 * with the route as it was. Directions that close or start guiding close it too. Null while it is not shown.
 */
@Composable
internal fun rememberStartSearch(
    controller: SearchController,
    recents: RecentSearchStore,
    directions: DirectionsController,
    open: Directions?,
    choosing: RouteEndChoice?,
    onDone: () -> Unit,
    mapState: MapState,
    userLocation: GeoPoint?,
    creditsFor: (SearchState) -> List<AttributionLink>,
    onPickPlace: (SearchResult) -> Unit,
    onYourLocation: () -> Unit,
): StartSearch? {
    val state by controller.state.collectAsStateWithLifecycle()
    val entries by recents.entries.collectAsStateWithLifecycle()
    val done by rememberUpdatedState(onDone)
    val pickPlace by rememberUpdatedState(onPickPlace)
    val shown = startSearchShown(choosing != null, open)
    LaunchedEffect(choosing, shown) {
        if (closeLeftStartSearch(choosing != null, open, controller)) done()
    }
    LaunchedEffect(state.picks, shown) {
        val asPlace = if (choosing == RouteEndChoice.Place) ({ picked: SearchResult -> pickPlace(picked) }) else null
        if (shown && takeStartPick(controller, directions, asPlace)) done()
    }
    if (!shown || open == null || choosing == null) return null
    SystemBack {
        controller.close()
        done()
    }
    val actions =
        remember(controller, recents, mapState) {
            SearchActions(
                onRemoveRecent = recents::remove,
                onStartEditing = controller::startEditing,
                onQueryChange = { controller.onQueryChange(it, mapState.searchArea()) },
                onSubmit = { controller.submit(mapState.searchArea()) },
                onSelect = controller::select,
                onSelectRecent = { controller.selectRecent(it, mapState.searchArea()) },
                onClearQuery = controller::clearQuery,
                onBack = {
                    controller.close()
                    done()
                },
                onSearchThisArea = { controller.searchThisArea(mapState.searchArea()) },
                onScopeChange = controller::setScope,
                onTypeFilterChange = controller::setTypeFilter,
                onToggleTagFilter = controller::toggleTagFilter,
            )
        }
    // The clock ticks only while a row tells the time: open or closed by its hours, or when an event is.
    val now =
        if (rowsTellTime(state.listed)) {
            val instant by remember { minuteClock() }.collectAsStateWithLifecycle(Clock.System.now())
            PlaceClock(instant, TimeZone.currentSystemDefault())
        } else {
            null
        }
    return StartSearch(
        MapSearch(state = state, recents = entries, userLocation = userLocation, actions = actions, credits = creditsFor(state), now = now),
        hint = endSearchHint(choosing, open),
        // The way back from a chosen start, as Google Maps' "Your location" row.
        onYourLocation =
            if (choosing == RouteEndChoice.Other && open.from != null) {
                {
                    controller.close()
                    done()
                    onYourLocation()
                }
            } else {
                null
            },
    )
}
