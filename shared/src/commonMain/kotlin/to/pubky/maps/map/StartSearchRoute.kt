package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.datetime.TimeZone
import org.maplibre.compose.map.MapState
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlaceTimeZones
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.RouteStart
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.chooseEndText
import to.pubky.maps.search.RecentSearchStore
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchController
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.plannedEveningWindow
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

/** Which end or stop of a route the route panel's search is open for. */
sealed interface RouteEndChoice {
    /** The route's other end than the place: the user's position or a chosen start. */
    data object Other : RouteEndChoice

    /** The place the directions were opened on: a pick routes to (from, swapped) another place in its stead. */
    data object Place : RouteEndChoice

    /** Adding a new intermediate stop before the destination. */
    data object AddStop : RouteEndChoice

    /** Replacing the intermediate stop at [index]. */
    data class ReplaceStop(
        val index: Int,
    ) : RouteEndChoice
}

internal val RouteEndChoiceSaver: Saver<RouteEndChoice?, String> =
    Saver(
        save = { choice ->
            when (choice) {
                null -> ""
                RouteEndChoice.Other -> "other"
                RouteEndChoice.Place -> "place"
                RouteEndChoice.AddStop -> "add"
                is RouteEndChoice.ReplaceStop -> "stop:${choice.index}"
            }
        },
        restore = { raw ->
            when {
                raw.isEmpty() -> {
                    null
                }

                raw == "other" -> {
                    RouteEndChoice.Other
                }

                raw == "place" -> {
                    RouteEndChoice.Place
                }

                raw == "add" -> {
                    RouteEndChoice.AddStop
                }

                raw.startsWith("stop:") -> {
                    raw
                        .removePrefix("stop:")
                        .toIntOrNull()
                        ?.takeIf { it >= 0 }
                        ?.let { RouteEndChoice.ReplaceStop(it) }
                }

                else -> {
                    null
                }
            }
        },
    )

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
 * applies to [directions] according to [choice] (start/other end, new stop, replaced stop, or
 * place end via [asPlace]) and closes the search: true. A pick with no point goes back to the list,
 * to pick another; with no pick nothing happens: false, the page stays.
 */
internal fun takeStartPick(
    controller: SearchController,
    directions: DirectionsController,
    choice: RouteEndChoice = RouteEndChoice.Other,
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
    when {
        asPlace != null -> {
            asPlace(picked)
        }

        choice == RouteEndChoice.AddStop -> {
            directions.addStop(RouteStop(start.placeUri, start.point, start.name, start.osm))
        }

        choice is RouteEndChoice.ReplaceStop -> {
            directions.replaceStop(
                choice.index,
                RouteStop(start.placeUri, start.point, start.name, start.osm),
            )
        }

        else -> {
            directions.routeFrom(start)
        }
    }
    return true
}

/**
 * What the search for an end or stop of [open] says in its empty bar: "Choose start" for the end
 * the route starts at, "Choose destination" for the one it ends at, "Add stop" when adding a stop,
 * or "Choose stop" when replacing one.
 */
internal fun endSearchHint(
    choice: RouteEndChoice,
    open: Directions,
): String =
    when (choice) {
        RouteEndChoice.Other -> chooseEndText(start = !open.reversed)
        RouteEndChoice.Place -> chooseEndText(start = open.reversed)
        RouteEndChoice.AddStop -> "Add stop"
        is RouteEndChoice.ReplaceStop -> "Choose stop"
    }

/** Whether **Add stop** search offers **Overnight near 20:00** for [open] at [clock]. */
internal fun shouldOfferOvernightNearEvening(
    choosing: RouteEndChoice?,
    open: Directions?,
    clock: PlaceClock,
): Boolean {
    if (choosing != RouteEndChoice.AddStop || open == null || open.guiding || open.mode == TravelMode.Transit || !open.canAddStop) {
        return false
    }
    val route = (open.status as? RouteStatus.Found)?.route ?: return false
    return plannedEveningWindow(route, clock) != null
}

/**
 * The route panel's search for one of the route's ends or stops ([choosing]; null while closed)
 * while the directions it is for ([open]) are shown and not guiding: its own [controller], asked for
 * the map in view as the map's search is, with the recent searches, Bookmarks ([onOpenBookmarks]),
 * and map picking ([onChooseOnMap]).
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
    onOpenBookmarks: ((RouteEndChoice) -> Unit)? = null,
    onChooseOnMap: ((RouteEndChoice) -> Unit)? = null,
    onOvernightNearEvening: ((Directions) -> Unit)? = null,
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
        val currentChoice = choosing ?: return@LaunchedEffect
        val asPlace = if (currentChoice == RouteEndChoice.Place) ({ picked: SearchResult -> pickPlace(picked) }) else null
        if (shown && takeStartPick(controller, directions, currentChoice, asPlace)) done()
    }
    if (!shown || open == null || choosing == null) return null
    SystemBack {
        controller.close()
        done()
    }
    val actions =
        remember(controller, recents, mapState, onOpenBookmarks, choosing) {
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
                onChargerPlugChange = controller::setChargerPlug,
                onMinPowerKwChange = controller::setMinPowerKw,
                onAvailableOnlyChange = controller::setAvailableOnly,
                onShowUnknownChargers = controller::showUnknownChargers,
                onToggleOvernightFilter = controller::toggleOvernightFilter,
                onToggleTagFilter = controller::toggleTagFilter,
                onOpenSaved = onOpenBookmarks?.let { openBookmarks -> { openBookmarks(choosing) } },
            )
        }
    // The clock ticks while a row tells the time, or when planning Add stop to check whether 20:00 falls on the route.
    val plannedRoute =
        if (choosing == RouteEndChoice.AddStop &&
            !open.guiding &&
            open.mode != TravelMode.Transit &&
            open.canAddStop &&
            onOvernightNearEvening != null
        ) {
            (open.status as? RouteStatus.Found)?.route
        } else {
            null
        }
    val needClock = rowsTellTime(state.listed) || plannedRoute != null
    val instant =
        if (needClock) {
            remember { minuteClock() }.collectAsStateWithLifecycle(Clock.System.now()).value
        } else {
            null
        }
    val tzVersion =
        if (needClock) {
            rememberRouteTimeZoneVersion(active = true)
        } else {
            0
        }
    val clockNow = instant?.let { PlaceClock(it, TimeZone.currentSystemDefault(), tzVersion) }
    val now = if (rowsTellTime(state.listed)) clockNow else null
    val offerEvening =
        remember(choosing, open, clockNow, onOvernightNearEvening != null) {
            onOvernightNearEvening != null && clockNow != null && shouldOfferOvernightNearEvening(choosing, open, clockNow)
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
        onChooseOnMap =
            onChooseOnMap?.let { pickOnMap ->
                {
                    controller.close()
                    done()
                    pickOnMap(choosing)
                }
            },
        onOvernightNearEvening =
            if (offerEvening && onOvernightNearEvening != null) {
                {
                    controller.close()
                    done()
                    onOvernightNearEvening(open)
                }
            } else {
                null
            },
    )
}
