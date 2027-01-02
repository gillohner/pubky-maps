package to.pubky.maps.search

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelPriceLookup
import to.pubky.maps.fuel.LoadedFuelCountry
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.OfflinePlaceSearch
import to.pubky.maps.place.ChargerStatusIndex
import to.pubky.maps.place.ChargerStatusLookup
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.OsmChargerCandidate
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceTimeZones
import to.pubky.maps.place.defaultPlaceClock
import to.pubky.maps.place.formatCoordinate
import to.pubky.maps.place.osmTagValues
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import to.pubky.maps.write.LabelResult
import to.pubky.maps.write.tagLabel
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** What the search page's Overnight entry calls itself and opens the Overnight view for. */
const val OVERNIGHT_QUERY = "Overnight"

/** What the search shows. */
enum class SearchMode {
    /** The bar on the map, empty. */
    Idle,

    /** Typing: the keyboard is up, the list shows recent searches or results as they come. */
    Editing,

    /** The results of a search on the map, and their list. */
    Results,

    /** One result picked: the map is on it and its card shows. */
    Selected,
}

/** Where one source stands for the current text. */
enum class SourceState { Idle, Loading, Answered, Unreachable }

data class SearchState(
    val mode: SearchMode = SearchMode.Idle,
    /** The text in the bar. */
    val query: String = "",
    /** The text [results] answer (results stay shown while the next text is asked). */
    val resultsQuery: String = "",
    val results: List<SearchResult> = emptyList(),
    val photon: SourceState = SourceState.Idle,
    val pinakes: SourceState = SourceState.Idle,
    val overpass: SourceState = SourceState.Idle,
    /** The offline maps' places: asked on failure or category search; Idle when unused. */
    val offlineMaps: SourceState = SourceState.Idle,
    /**
     * The stay spots people logged on Pubky in view ([StaySpotSource]), for an Overnight search whose
     * filters can list one; Idle when not asked. Loading counts as [searching], but holds back no framing or
     * map marks ([sourcesSettled]): the rows already in stay, and a spot found later is added to them.
     */
    val staySpots: SourceState = SourceState.Idle,
    /**
     * The results are an Overnight search of the map in view, which asks for the stay spots in it
     * (under a filter that leaves them all out, once it comes off): **Quiet** and **Nature**, which
     * keep only stay spots, are offered ([offersStaySpotFilters]).
     */
    val listsStaySpots: Boolean = false,
    /** Offline maps were searched for a category with required facts (such as `"fuel:lpg"`) that their details lack. */
    val offlineMissingFactKeys: Boolean = false,
    /** The overnight filters whose tags the offline maps searched for an overnight category lack (see [overnightFiltersWithoutFacts]). */
    val offlineOvernightWithoutFacts: Set<OvernightFilter> = emptySet(),
    /** The category resolved for [resultsCategoryQuery] (using phone, English, or local country languages). */
    val resultsCategory: SearchCategory? = null,
    val resultsCategoryQuery: String = "",
    val farLeftOut: Boolean = false,
    val selected: SearchResult? = null,
    /** Counts the times search itself set [query] (not typing), so the bar takes the new text. */
    val textSetBySearch: Int = 0,
    /** Counts the picks (the same place picked again counts again); never goes back, also not on [SearchController.close]. */
    val picks: Int = 0,
    /** The last pick the map has moved for ([SearchController.mapMoved]). */
    val mapMovedFor: Int = 0,
    /**
     * The map in view is further out than [CATEGORY_MARKS_MIN_ZOOM], where the base map's tiles hold
     * few or no places of a kind to mark ([SearchController.mapZoomed]). It is the map's, not a
     * search's, so it stays across searches and [SearchController.close].
     */
    val mapTooFarForMarks: Boolean = false,
    /**
     * The text whose results the map has been fitted to ([SearchController.resultsFitted]), or must
     * not be fitted to (the map stays where it is: [SearchController.searchThisArea], a chip tapped
     * over its results on the map, [SearchController.setScope]), trimmed; kept while search is open
     * (also when the bar is cleared), gone once search closes.
     */
    val fittedQuery: String? = null,
    /**
     * The user has moved the map (a pan, a zoom) since its results were asked for, so the map in view
     * is no longer the area they answer ([SearchController.mapMovedByUser]).
     */
    val mapMovedSinceAsked: Boolean = false,
    /**
     * The user's pick of which places the results list ([SearchRanking]); it stays while search is
     * open, for every text searched, and goes back to [SearchScope.AreaFirst] once search closes. A
     * kind of place may list another scope than the one picked: [listedScope].
     */
    val scope: SearchScope = SearchScope.AreaFirst,
    /** The [results] were ranked knowing the map's view, so each is marked in view or not. */
    val resultsViewKnown: Boolean = false,
    /**
     * The text (trimmed) whose answers the user has listed again with a chip ([SearchController.setScope]):
     * its chips stay, also unpicked, so a tap can be taken back, until its text is searched again
     * (another text, the same one again, "Search this area") or search closes.
     */
    val scopePickedFor: String? = null,
    /**
     * The places of a kind of place ([categoryOnMap]) the map marks in the area searched, beyond
     * [results] ([SearchController.mapMarked]), nearest its centre first. The list shows them after
     * the results in view ([listed]); the map keeps them as its marks, with no pin of their own.
     */
    val marked: List<SearchResult> = emptyList(),
    /**
     * The area searched while the map is still on it, so its marks may be listed ([marked]): from the
     * time the sources are asked until the user moves the map or picks a place (the map then moves to
     * it); null otherwise.
     */
    val markedArea: SearchArea? = null,
    /**
     * Centre of [markedArea] when [marked] was listed, kept after a pan or pick drops [markedArea]
     * so distance-ordering far Photon results against [marked] does not shift when the map moves.
     */
    val markedCentre: GeoPoint? = null,
    /**
     * The map's marks in [markedArea] have been read for the results ([SearchController.mapMarked]),
     * whether it marks some there or none: until then a kind of place with nothing listed may still
     * list the places the map marks.
     */
    val marksRead: Boolean = false,
    /**
     * The answers hold places elsewhere that the [results], ranked for This area as a kind of place
     * lists by default ([listedScope]), leave out: the chips offer them.
     */
    val elsewhereLeftOut: Boolean = false,
    /**
     * The map was fitted to these results while a kind of place listed those elsewhere (nothing in
     * the area searched, [listedScope]): an answer or a mark in the area coming later lists them
     * still, as This area would leave the map on pins it no longer draws. Until the text is searched again.
     */
    val fittedElsewhere: Boolean = false,
    /**
     * The text in the bar may be the start of coordinates or a plus code ([mayBePointBeingTyped]), so
     * it is not searched as you type, and the typing pause has passed: the list says that Search looks
     * it up (statusLine) rather than staying empty.
     */
    val waitsForSearch: Boolean = false,
    /** Active filter chips picked over the results (`type=` and `tags=`). */
    val filters: SearchFilters = SearchFilters(),
    /** Whether stations missing plug or kW data are included after matching results under a charger filter. */
    val showUnknownChargers: Boolean = false,
    /** Number of stations omitted by the active charger filter solely for lacking plug or kW/live status data. */
    val unknownChargerCount: Int = 0,
    /** True when any omitted station in [unknownChargerCount] also lacks plug/kW details for the active filter. */
    val unknownHasMissingPlugPower: Boolean = false,
    /** Distinct fuel grades available across the current results' matched/standalone fuel stations. */
    val availableFuelGrades: List<FuelGrade> = emptyList(),
    /** Active fuel grade used for sorting by cheapest and headline row pricing. */
    val activeFuelGrade: FuelGrade? = null,
    /** True when the live charger status feed could not be reached for an EV search in a covered country. */
    val chargerStatusFailed: Boolean = false,
    /** Tag facets Pinakes returned for the current results ([PinakesAnswer.tagFacets]). */
    val tagFacets: List<PinakesTagFacet> = emptyList(),
    /** How many Pinakes items were returned before [SearchRanking.MAX_RESULTS] capped the list. */
    val pinakesItemCount: Int = 0,
    /** Sites hidden in this search because their `maxlength` or `maxheight` is below the user's vehicle. */
    val hiddenTooShortCount: Int = 0,
    /** OSM elements hidden by the vehicle size filter so base-map marks do not re-add them. */
    val hiddenTooShortOsmIds: Set<OsmId> = emptySet(),
    internal val rankedHiddenTooShortCount: Int = 0,
    internal val rankedHiddenTooShortOsmIds: Set<OsmId> = emptySet(),
    internal val markedTooShort: List<SearchResult> = emptyList(),
    /** Dedicated park4night-style Overnight map view (price/kind pins, icon filter bar, swipeable bottom card). */
    val overnightView: Boolean = false,
    /** URI of the spot currently focused in the Overnight view's swipeable card. */
    val focusedOvernightUri: String? = null,
    /**
     * URI of the unchosen first Overnight spot already drawn for the user, held so a slower source
     * delivering a nearer spot does not replace the card under the finger until they swipe, tap a
     * pin, filter it out, or start another search. Does not set [chosenOvernightResult].
     */
    val heldOvernightUri: String? = null,
    /**
     * True after **Search this area** dropped the previously held card while leftover rows or marks
     * remain in view, until the new area's first result or settled search publishes.
     */
    internal val overnightAwaitingAreaAnswer: Boolean = false,
    /**
     * Counts explicit Overnight focus actions (swiping cards, tapping a pin, or Show nearest) so
     * the Overnight focus camera effect moves the map only for user actions, never after Search this
     * area, filter changes, slower source updates, or returning from Add a spot.
     */
    val overnightFocusPicks: Int = 0,
    /** Last [overnightFocusPicks] the map has moved for. */
    val overnightFocusMovedFor: Int = 0,
    /**
     * This search came from **Search this area** on a kind of place (including the Overnight view),
     * so [listedScope] stays [SearchScope.ThisArea] even when nothing is in view or slower sources
     * are still answering, until the user unpicks it, picks Everywhere, or taps Show nearest.
     */
    val searchedThisArea: Boolean = false,
    /**
     * Nearest matching overnight spot outside the searched area when **Search this area** in the
     * Overnight view leaves nothing in view, offered on the empty card's **Show nearest** button.
     */
    val nearestOvernightElsewhere: SearchResult? = null,
) {
    /**
     * Which places the results list: the user's pick ([scope]), but a search for a kind of place
     * ("cafe": [searchCategoryOf]) that knew the map's view lists [SearchScope.ThisArea] while the
     * user picked no scope and either **Search this area** asked for this view ([searchedThisArea])
     * or the area searched has a place to list (a result in view, or a place the map [marked]). Its
     * answer is the area, as the map marks every such place in view; with none there on an initial
     * search, the list has those elsewhere, and once the map was fitted to them ([fittedElsewhere])
     * it keeps them. A chip tapped for its results ([scopePickedFor]) is the user's pick for them,
     * also unpicked, but no pick of This area for the texts searched next.
     */
    val listedScope: SearchScope
        get() =
            if (resultsViewKnown && !asksPinakesOnly(searchQueryText(resultsQuery)) &&
                scope == SearchScope.AreaFirst && !fittedElsewhere &&
                (
                    searchedThisArea ||
                        (
                            listsAreaByDefault(
                                resultsQuery,
                                resultsViewKnown,
                                scopePickedFor,
                                effectiveResultsCategory(),
                            ) &&
                                (
                                    results.any {
                                        it.inView == true &&
                                            (!filters.hasChargerFilter || it.matchesChargerFilter(filters))
                                    } || (!filters.hasChargerFilter && !filters.hasOvernightFilter && marked.any { it.liesIn(markedArea) })
                                )
                        )
                )
            ) {
                SearchScope.ThisArea
            } else {
                scope
            }

    /**
     * The rows of the list: the [results] ([listedScope]: those in view for This area), then the
     * places the map [marked] beyond them. Non-Pubky Photon results farther than
     * [SearchController.FAR_PHOTON_BEFORE_MARKS_METERS] from the searched centre are sorted by
     * distance together with [marked] so closer tile POIs appear above far Photon name matches.
     * Not for [SearchScope.Everywhere] or while an EV charger filter or cheapest-fuel sort is active.
     */
    val listed: List<SearchResult>
        get() {
            val scope = listedScope
            // This area only once the marks came: the results were ranked for both, all elsewhere.
            val shown = if (scope == SearchScope.ThisArea) results.filter { it.inView != false } else results
            if (marked.isEmpty() || scope == SearchScope.Everywhere || filters.hasChargerFilter || filters.cheapestFuel ||
                filters.hasOvernightFilter
            ) {
                return shown
            }
            val dedupedMarked =
                marked.filter { m ->
                    shown.none { it.place.uri == m.place.uri || (m.place.osm != null && it.place.osm == m.place.osm) }
                }
            if (dedupedMarked.isEmpty()) return shown
            val centre = markedArea?.centre ?: markedCentre ?: return shown + dedupedMarked
            val (shownInView, shownElsewhere) = shown.partition { it.inView != false }
            val (farPhoton, nearShown) =
                shownInView.partition { r ->
                    !r.onPubky &&
                        r.place.source == PlaceSource.Photon &&
                        r.fuelPrices == null &&
                        r.chargerStatus == null &&
                        r.place.point?.let { distanceMeters(centre, it) > SearchController.FAR_PHOTON_BEFORE_MARKS_METERS } == true
                }
            if (farPhoton.isEmpty()) return shown + dedupedMarked
            val tail =
                (farPhoton + dedupedMarked).sortedBy { r ->
                    r.place.point?.let { distanceMeters(centre, it) } ?: Double.POSITIVE_INFINITY
                }
            return nearShown + tail + shownElsewhere
        }

    /**
     * The pick the map still has to move to, once: the shown place's, until the map has moved for it.
     * Showing the same pick's card again (Back from the bar) is no new pick.
     */
    val pickToMoveTo: Int? get() = picks.takeIf { mode == SearchMode.Selected && selected != null && it != mapMovedFor }

    /**
     * The explicit Overnight focus change (card swipe, pin tap, or Show nearest) that the map still
     * has to move into view once the initial results fit has finished.
     */
    val overnightFocusToMove: Int?
        get() =
            overnightFocusPicks.takeIf {
                overnightView &&
                    mode == SearchMode.Results &&
                    resultsToFit == null &&
                    focusedOvernightResult?.place?.point != null &&
                    it != overnightFocusMovedFor
            }

    /**
     * True when a category search has no in-view results yet and is still waiting on Overpass,
     * offline category search, or the map's tile badges ([marksRead]) for [targetScope] before
     * framing places elsewhere.
     */
    internal fun waitingOnCategory(
        targetScope: SearchScope = scope,
        includeDefaultArea: Boolean = false,
    ): Boolean =
        resolvedCategory() != null &&
            results.none { it.inView == true } &&
            (
                overpass == SourceState.Loading ||
                    offlineMaps == SourceState.Loading ||
                    (includeDefaultArea && listedScope == SearchScope.ThisArea) ||
                    (
                        targetScope == SearchScope.AreaFirst &&
                            categoryOnMap != null &&
                            !marksRead &&
                            (markedArea != null || mapMovedSinceAsked)
                    )
            )

    /**
     * The results the map still has to fit, once per search: shown on the map, answering the text in
     * the bar, some with a point, for a text the map has not been fitted to. A slower source adding
     * results, a place's card and back, or coming back from Settings fit nothing again. A category
     * search with only Elsewhere results waits for Overpass and the map's marks ([marksRead]) and
     * never zooms out when [listedScope] is already [SearchScope.ThisArea] from [marked].
     */
    val resultsToFit: List<SearchResult>?
        get() =
            results.takeIf { r ->
                mode == SearchMode.Results &&
                    resultsAreCurrent &&
                    resultsQuery.trim() != fittedQuery &&
                    r.any { it.place.point != null } &&
                    !waitingOnCategory(includeDefaultArea = true)
            }

    /** The spot currently focused in the Overnight view's bottom card, defaulting to the held or first listed spot. */
    val focusedOvernightResult: SearchResult?
        get() {
            if (!overnightView || mode != SearchMode.Results || listed.isEmpty()) return null
            return focusedOvernightUri?.let { uri -> listed.firstOrNull { it.place.uri == uri } }
                ?: heldOvernightUri?.let { uri -> listed.firstOrNull { it.place.uri == uri } }
                ?: listed.firstOrNull()
        }

    internal fun reconciledHeldOvernightUri(focusedUri: String? = focusedOvernightUri): String? {
        if (!overnightView || focusedUri != null || !resultsAreCurrent) return null
        val currentListed = listed
        return when (mode) {
            SearchMode.Results -> {
                heldOvernightUri?.takeIf { uri -> currentListed.any { it.place.uri == uri } }
                    ?: currentListed
                        .firstOrNull()
                        ?.place
                        ?.uri
                        ?.takeIf { !overnightAwaitingAreaAnswer }
            }

            // Preserve an already-held card while temporarily in Editing or Selected (e.g. Add a spot)
            // so a late source arriving before returning to Results does not drop it.
            SearchMode.Selected, SearchMode.Editing -> {
                heldOvernightUri?.takeIf { uri -> currentListed.any { it.place.uri == uri } }
            }

            SearchMode.Idle -> {
                null
            }
        }
    }

    /**
     * The Overnight spot explicitly swiped or tapped to by the user, or null while showing the
     * initial unchosen first card.
     */
    val chosenOvernightResult: SearchResult?
        get() {
            if (!overnightView || mode != SearchMode.Results) return null
            val uri = focusedOvernightUri ?: return null
            return listed.firstOrNull { it.place.uri == uri }
        }

    val searching: Boolean
        get() = !sourcesSettled || staySpots == SourceState.Loading

    /**
     * True once every active search source (online and offline) has finished for this query; the stay
     * spots, read after them and only added to their rows, are not waited for.
     */
    internal val sourcesSettled: Boolean
        get() =
            photon != SourceState.Loading &&
                pinakes != SourceState.Loading &&
                overpass != SourceState.Loading &&
                offlineMaps != SourceState.Loading

    /**
     * "Search this area" ([SearchController.searchThisArea]) is offered: the results of a text search
     * are on the map and the user has moved it since they were asked for. Not for typed coordinates or
     * a recent place opened again (no source was asked: there is no text to search the area for).
     */
    val canSearchThisArea: Boolean
        get() =
            mode == SearchMode.Results &&
                mapMovedSinceAsked &&
                resultsAreCurrent &&
                resultsQuery.isNotBlank() &&
                (photon != SourceState.Idle || pinakes != SourceState.Idle || overpass != SourceState.Idle)

    /**
     * The chips This area / Everywhere are shown over the results: their search knew the map's view,
     * and picking one changes the list, as it does while some results are in view and some elsewhere
     * (all elsewhere, the map's fit has moved to them and "This area" would list none of the places
     * on screen), or while This area, listed by default for a kind of place ([listedScope]), leaves
     * places elsewhere out. Once one is picked they stay, so it can be unpicked also when nothing is
     * in the area, and once one was tapped for this search's results they stay too, so the tap can be
     * taken back.
     */
    val offersScope: Boolean
        get() =
            resultsViewKnown &&
                (
                    scope != SearchScope.AreaFirst ||
                        (listedScope == SearchScope.ThisArea && (elsewhereLeftOut || results.any { it.inView == false })) ||
                        (resultsAreCurrent && farLeftOut) ||
                        (resultsAreCurrent && scopePickedFor == resultsQuery.trim()) ||
                        (listed.any { it.inView == true } && listed.any { it.inView == false })
                )

    /**
     * The type filter chips (Places / Events) show when the current results hold both places and
     * upcoming events, or when one of them is picked so it can be switched or unpicked.
     */
    val offersTypeFilter: Boolean
        get() {
            if (!resultsAreCurrent) return false
            val queryText = searchQueryText(resultsQuery)
            if (isEventSearch(queryText) || parseTagSearch(queryText)?.eventsOnly == true) return false
            if (photon == SourceState.Idle && pinakes == SourceState.Idle) return false
            return filters.type != null || (listed.any { it.event == null } && listed.any { it.event != null })
        }

    /**
     * Tag filter chips shown over results: any currently picked tag chips first, then the top tag
     * facets from Pinakes that are not already typed in the query, while under [MAX_TAG_FILTERS].
     */
    val offeredTags: List<String>
        get() {
            if (!resultsAreCurrent) return emptyList()
            if (photon == SourceState.Idle && pinakes == SourceState.Idle) return emptyList()
            val queryText = searchQueryText(resultsQuery)
            val typed = parseTagSearch(queryText)?.tags.orEmpty()
            val picked = filters.tags
            val room = (MAX_TAG_FILTERS - typed.size - picked.size).coerceAtLeast(0)
            if (room == 0 || listed.size <= 1) return picked
            val hasNonPinakes = listed.any { it.place.source != PlaceSource.Pinakes }
            val totalItems = maxOf(listed.size, pinakesItemCount)
            val suggestions =
                tagFacets
                    .asSequence()
                    .filter { it.label !in typed && it.label !in picked }
                    .filter { hasNonPinakes || it.count < totalItems }
                    .map { it.label }
                    .take(MAX_TAG_CHIPS)
                    .toList()
            return picked + suggestions
        }

    /** True when the EV plug and minimum kW filter chips should show over the current results. */
    val offersChargerFilter: Boolean
        get() {
            if (filters.hasChargerFilter) return true
            if (!resultsAreCurrent || asksPinakesOnly(searchQueryText(resultsQuery))) return false
            if (resolvedCategory()?.tags?.any { it.key == "amenity" && it.value == "charging_station" } == true) return true
            return listed.any { it.isChargingStation && (it.osmDetails?.sockets?.isNotEmpty() == true || it.chargerStatus != null) }
        }

    /** True when the "Available now" EV charger chip should show alongside Plug / Min kW. */
    val offersAvailableChargerFilter: Boolean
        get() =
            offersChargerFilter &&
                (filters.availableOnly || results.any { it.chargerStatus != null } || listed.any { it.chargerStatus != null })

    /** True when the fuel-price sort or grade picker chips should show over the current results. */
    val offersFuelFilter: Boolean
        get() = filters.hasFuelFilter || (resultsAreCurrent && availableFuelGrades.isNotEmpty())

    /** True when the overnight/motorhome/camping filter chips should show over the current results. */
    val offersOvernightFilter: Boolean
        get() {
            if (filters.hasOvernightFilter) return true
            if (!resultsAreCurrent || asksPinakesOnly(searchQueryText(resultsQuery))) return false
            val category = resolvedCategory()
            if (category != null) return category.isOvernightCategory()
            return listed.isNotEmpty() && listed.all { it.isOvernightSiteKind }
        }

    /** True when the **No campsites** chip should be shown alongside the other overnight chips. */
    val offersNoCampsitesFilter: Boolean
        get() = filters.overnight.noCampsites || (offersOvernightFilter && resolvedCategory()?.isCampsiteOnlyCategory() != true)

    /**
     * True when stay-spot-only overnight chips (**Quiet**, **Nature**) should be shown alongside
     * the other overnight chips: only where the search lists stay spots ([listsStaySpots]), as maps
     * say nothing of noise or natural surroundings; not along a route, not for a text whose
     * results are all overnight sites, nor a view too large to ask.
     */
    val offersStaySpotFilters: Boolean
        get() = offersOvernightFilter && listsStaySpots

    /** True when any chip row (scope, type, EV charger, fuel, overnight or tag filter) is shown over the results. */
    val offersChips: Boolean
        get() =
            offersScope || offersTypeFilter || offersChargerFilter || offersFuelFilter ||
                offersOvernightFilter || offeredTags.isNotEmpty()

    /** Neither source could be reached: search is offline. */
    val offline: Boolean
        get() =
            photon == SourceState.Unreachable &&
                pinakes == SourceState.Unreachable &&
                (overpass == SourceState.Unreachable || overpass == SourceState.Idle)

    /** True when [text] combined with [filters] asks Pinakes alone (no Photon or offline places). */
    internal fun asksPinakesOnly(text: String): Boolean = isEventSearch(text) || parseTagSearch(text) != null || filters.pinakesOnly

    /** The list says it reached no server: search offline, or a Pinakes-only search (events, `#tag`, or filtered) unanswered. */
    val linesOffline: Boolean
        get() = offline || (asksPinakesOnly(searchQueryText(query)) && pinakes == SourceState.Unreachable)

    /** True when [results] answer the text in the bar (spaces around it do not count). */
    val resultsAreCurrent: Boolean get() = resultsQuery.trim() == query.trim()
}

/**
 * Search as the user types. Text of [MIN_QUERY_LENGTH] or more characters is searched once the user
 * pauses for [debounce] (300 ms: Photon's public server asks for fair use, and a request per
 * keystroke would also flood the list); pressing Search asks at once, whatever the length.
 * Coordinates never go to the network, nor does text that may be a point still being typed
 * ([mayBePointBeingTyped]) until Search is pressed; of a short plus code with its town
 * ([PlusCodeNearTown]) only the town is looked up. Photon and Pinakes are asked together and the
 * list updates as each answers, so a slow or failing source never holds back the other. Each source is also asked for
 * the map in view ([SearchArea.viewToAsk], two requests at once, each shown as it comes), and the
 * places in view list first ([SearchRanking]). With a [viewer] (the
 * signed-in user's pubky id), Pinakes ranks places the people they follow referenced higher. When
 * Photon cannot be reached, the places of the offline maps ([offline]) answer in its place, so search
 * still finds places, towns and streets in the downloaded areas without a connection. When neither
 * online source answers (or Photon, the only one asked for a plus code's town), [health] names search
 * as missing in [ServiceHealth] until one does (search outages are shown in the results, not on the map's notice).
 * A result whose OSM element has opening hours kept by an offline area ([hours]) carries them, online
 * too: Photon and Pinakes' search answers have none.
 * A search for events ([isEventSearch]) or for Pubky tags ([parseTagSearch]) asks Pinakes alone:
 * events for the area not over yet, listed soonest first ([SearchRanking]); `#tag` searches with
 * `tags=` and `type=Place,Event` (or `type=Event` with `events #tag`). Search leaves a lone event
 * in the list, whose row says when it is.
 */
class SearchController(
    private val search: PlaceSearch,
    private val recents: RecentSearchStore,
    private val scope: CoroutineScope,
    private val viewer: () -> String? = { null },
    private val health: ServiceHealth? = null,
    private val debounce: Duration = DEBOUNCE,
    private val offline: OfflinePlaceSearch? = null,
    private val hours: KeptOpeningHours? = null,
    private val languagesFor: (SearchArea) -> List<String> = { area -> CountryLanguages.languagesForIfLoaded(area.centre, "en") },
    private val defaultChargerPlug: () -> String? = { null },
    private val preferredFuel: () -> String? = { null },
    private val fuelPrices: FuelPriceLookup? = null,
    private val chargerStatus: ChargerStatusLookup? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val onFuelMatch: (stationsExamined: Int) -> Unit = {},
    private val onChargerMatch: (stationsExamined: Int) -> Unit = {},
    private val vehicleLengthMeters: () -> Double? = { null },
    private val vehicleHeightMeters: () -> Double? = { null },
    private val staySpots: StaySpotSource? = null,
    private val clock: () -> PlaceClock = ::defaultPlaceClock,
    private val zonesVersion: StateFlow<Int> = PlaceTimeZones.version,
    private val ensureTimeZonesLoaded: suspend () -> Unit = { PlaceTimeZones.ensureLoaded(io) },
) {
    private val _state = MutableStateFlow(SearchState())
    val state: StateFlow<SearchState> = _state.asStateFlow()

    /** The search asking the sources (after the typing pause, or at once for Search). */
    private var searchJob: Job? = null

    /** The text [searchJob] asks for. */
    private var searchText: String? = null

    /** What Search does after the answers: open a lone result. Waits for [searchJob]. */
    private var submitJob: Job? = null

    /** Deferred time-zone load triggered when **Open now** is tapped before boundaries finish loading. */
    private var timeZoneLoadJob: Job? = null

    /** The answers behind the results shown, so another [SearchScope] lists them without asking again. */
    private var shown: Shown? = null

    /** Last Overture search state snapshotted by [hideOverture] so Undo can restore it cleanly. */
    private var hiddenOverture: HiddenOverture? = null

    /**
     * The area the [SearchState.marked] rows were listed for ([mapMarked]). Rows of another area
     * ("Search this area" keeps the text's rows until its view's marks come) are no rows to keep: they
     * compete with the new view's marks for its nearest [MAX_MARKED_ROWS].
     */
    private var marksListedFor: SearchArea? = null

    /**
     * The query whose plus code [placeNearTown] placed near a town from the offline maps, Photon not
     * answering: the point is shown, but Photon's answer is a failure, so Search asks it again.
     */
    private var placedWithoutPhoton: String? = null
    private var plugFilterTouched: Boolean = false
    private var excludedGeoFilter: ((GeoPoint) -> Boolean)? = null

    /**
     * The stay spots of the shown Overnight search, asked once a filter that leaves every spot out comes
     * off ([OvernightFilters.canListStaySpot]); null when they were asked or cannot be.
     */
    private var laterStaySpots: (() -> Unit)? = null
    private var staySpotsJob: Job? = null

    /** No results are shown any more: nothing asked for them may still add to them. */
    private fun forgetShown() {
        shown = null
        dropStaySpotAsk()
    }

    private fun dropStaySpotAsk() {
        staySpotsJob?.cancel()
        staySpotsJob = null
        laterStaySpots = null
    }

    private fun askLaterStaySpots() {
        val ask = laterStaySpots ?: return
        laterStaySpots = null
        ask()
    }

    /**
     * The stay spots in [box], within [STAY_SPOTS_BUDGET], as [Answers] keep them: none and
     * [SourceState.Unreachable] when the source fails or is too slow.
     */
    private suspend fun readStaySpots(box: GeoBox): Pair<List<PinakesPlace>, SourceState> {
        val source = staySpots ?: return emptyList<PinakesPlace>() to SourceState.Idle
        val spots =
            try {
                withTimeoutOrNull(STAY_SPOTS_BUDGET) { source.spotsIn(box) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        return if (spots == null) emptyList<PinakesPlace>() to SourceState.Unreachable else spots to SourceState.Answered
    }

    private fun cancelSearch() {
        submitJob?.cancel()
        searchJob?.cancel()
        dropStaySpotAsk()
        timeZoneLoadJob?.cancel()
        timeZoneLoadJob = null
        searchText = null
    }

    /** The bar was tapped. */
    fun startEditing() = _state.update { it.copy(mode = SearchMode.Editing) }

    fun onQueryChange(
        text: String,
        area: SearchArea,
    ) {
        val trimmed = text.trim()
        // Spaces around the text ask nothing new; the running search goes on.
        if (trimmed == state.value.query.trim() && trimmed.isNotEmpty()) {
            _state.update { it.copy(query = text, mode = SearchMode.Editing) }
            return
        }
        cancelSearch()
        plugFilterTouched = false
        excludedGeoFilter = null
        _state.update {
            it.copy(
                query = text,
                mode = SearchMode.Editing,
                selected = null,
                waitsForSearch = false,
                filters = SearchFilters(),
                showUnknownChargers = false,
                unknownChargerCount = 0,
                hiddenTooShortCount = 0,
                hiddenTooShortOsmIds = emptySet(),
                rankedHiddenTooShortCount = 0,
                rankedHiddenTooShortOsmIds = emptySet(),
                markedTooShort = emptyList(),
                tagFacets = emptyList(),
                pinakesItemCount = 0,
                overnightView = false,
                focusedOvernightUri = null,
                heldOvernightUri = null,
                overnightAwaitingAreaAnswer = false,
                overnightFocusMovedFor = it.overnightFocusPicks,
                searchedThisArea = false,
                nearestOvernightElsewhere = null,
            )
        }
        val geoLink = trimmed.startsWith("geo:", ignoreCase = true)
        when (val geo = parseGeoInput(trimmed, area.centre)) {
            is GeoInput.Point -> {
                // "40.446 N 79.982" is east of Greenwich until its " W": no pin across the world on the way.
                if (mayBeLongitudeBeforeItsLetter(trimmed)) clearResults() else showOnly(coordinateResult(geo), text)
            }

            is GeoInput.Query -> {
                // "geo:0,0?q=47.37,", "geo:0,0?q=47.37%2" and "geo:0,0?q=8FVC9G8F+6" are the first part of a point too.
                val near = plusCodeNearTown(geo.text)
                val held = near == null && geo.text.length >= MIN_QUERY_LENGTH && mayBePointBeingTyped(trimmed)
                val asks = near?.let { it.town.length >= MIN_QUERY_LENGTH } ?: (geo.text.length >= MIN_QUERY_LENGTH && !held)
                when {
                    asks -> searchLater(geo.text, area)
                    held -> holdForSearch(trimmed)
                    else -> clearResults()
                }
            }

            null -> {
                // A geo: URI this app cannot read is no search text either. Nor is the first part of a
                // point ("47.37, 8.", "8FVC9G"): a pause while typing it would send it; Search still asks.
                // A plus code's town is looked up once 3 of its letters are typed ("9G8F+6X Zür").
                // Search reads no geo: URI this app cannot read, so only other text waits for it.
                val near = if (geoLink) null else plusCodeNearTown(trimmed)
                val held = !geoLink && near == null && trimmed.length >= MIN_QUERY_LENGTH && mayBePointBeingTyped(trimmed)
                val asks = !geoLink && (near?.let { it.town.length >= MIN_QUERY_LENGTH } ?: (trimmed.length >= MIN_QUERY_LENGTH && !held))
                when {
                    asks -> searchLater(trimmed, area)
                    held -> holdForSearch(trimmed)
                    else -> clearResults()
                }
            }
        }
    }

    /**
     * The Search key: show the results on the map; a single result opens at once, but for a kind of
     * place ([categoryOnMap]: its list and the map's marks are the answer) or in "This area".
     */
    fun submit(area: SearchArea) = submit(area, remember = true)

    /**
     * A tile of the search page's grid ([SEARCH_GRID]) was tapped: its word goes into the bar and is
     * searched at once, as if typed and Search pressed. It is no recent search: the grid is always there.
     */
    fun searchKind(
        kind: SearchGridKind,
        area: SearchArea,
    ) = searchPreset(kind.label, area)

    /**
     * The search page's Events entry was tapped: "Events" goes into the bar and is searched at
     * once, as if typed and Search pressed. It is no recent search: the entry is always there.
     */
    fun searchEvents(area: SearchArea) = searchPreset(EVENTS_QUERY, area)

    /**
     * Searches [query] around [area] while excluding results whose coordinates match [isExcluded]
     * (used to offer Park & Ride parking outside a blocked low emission zone).
     */
    fun searchOutsideZones(
        query: String,
        area: SearchArea,
        isExcluded: (GeoPoint) -> Boolean,
    ) = searchPreset(query, area, isExcluded = isExcluded)

    /**
     * The search page's Overnight entry was tapped: opens the dedicated Overnight map view with
     * price/kind pins, icon filters, and a swipeable bottom card. It is no recent search.
     */
    fun searchOvernight(area: SearchArea) = searchPreset(OVERNIGHT_QUERY, area, overnightView = true)

    /** Focuses [result] in the Overnight view's swipeable card and map pin without leaving the Overnight view. */
    fun focusOvernightResult(result: SearchResult) {
        _state.update {
            if (it.overnightView && it.mode == SearchMode.Results) {
                it.copy(
                    focusedOvernightUri = result.place.uri,
                    heldOvernightUri = null,
                    overnightAwaitingAreaAnswer = false,
                    overnightFocusPicks = it.overnightFocusPicks + 1,
                )
            } else {
                it
            }
        }
    }

    /** Records that the map has moved into view for Overnight focus action [pick]. */
    fun overnightFocusMoved(pick: Int) = _state.update { it.copy(overnightFocusMovedFor = maxOf(it.overnightFocusMovedFor, pick)) }

    private fun searchPreset(
        query: String,
        area: SearchArea,
        isExcluded: ((GeoPoint) -> Boolean)? = null,
        overnightView: Boolean = false,
    ) {
        cancelSearch()
        plugFilterTouched = false
        excludedGeoFilter = isExcluded
        _state.update {
            it.copy(
                query = query,
                mode = SearchMode.Editing,
                selected = null,
                textSetBySearch = it.textSetBySearch + 1,
                filters = SearchFilters(),
                showUnknownChargers = false,
                unknownChargerCount = 0,
                hiddenTooShortCount = 0,
                hiddenTooShortOsmIds = emptySet(),
                rankedHiddenTooShortCount = 0,
                rankedHiddenTooShortOsmIds = emptySet(),
                markedTooShort = emptyList(),
                tagFacets = emptyList(),
                pinakesItemCount = 0,
                overnightView = overnightView,
                scope = if (overnightView) SearchScope.AreaFirst else it.scope,
                scopePickedFor = if (overnightView) null else it.scopePickedFor,
                focusedOvernightUri = null,
                heldOvernightUri = null,
                overnightAwaitingAreaAnswer = false,
                overnightFocusMovedFor = it.overnightFocusPicks,
                searchedThisArea = false,
                nearestOvernightElsewhere = null,
            )
        }
        submit(area, remember = false)
    }

    private fun submit(
        area: SearchArea,
        remember: Boolean,
    ) {
        val text = state.value.query.trim()
        if (text.isEmpty()) return
        val geo = parseGeoInput(text, area.centre)
        // A geo: URI this app cannot read is no search, and no history entry either.
        if (geo == null && text.startsWith("geo:", ignoreCase = true)) return
        if (remember) recents.add(RecentSearch(text))
        if (geo is GeoInput.Point) {
            cancelSearch()
            // The typed text is the history entry; the point adds nothing to it.
            showOnly(coordinateResult(geo), state.value.query)
            select(state.value.results.single(), remember = false)
            return
        }
        val searchText = (geo as? GeoInput.Query)?.text ?: text
        _state.update {
            val next = it.copy(mode = SearchMode.Results, waitsForSearch = false)
            next.copy(heldOvernightUri = next.reconciledHeldOvernightUri())
        }
        val current = state.value
        // Only a full answer counts: Search asks a source again that failed (the connection may be back).
        // A plus code's town is answered once its point is shown, but not one placed by the offline maps
        // while Photon failed.
        val haveAnswer =
            current.resultsAreCurrent &&
                if (plusCodeNearTown(searchText) != null) {
                    current.results.isNotEmpty() && placedWithoutPhoton != current.resultsQuery
                } else {
                    // A search for events, Pubky `#tag`s, or tag/event filter chips asks Pinakes alone.
                    val pinakesOnly = current.asksPinakesOnly(searchText)
                    val photonDone =
                        current.photon == SourceState.Answered || (pinakesOnly && current.photon == SourceState.Idle)
                    val overpassDone =
                        current.overpass == SourceState.Answered || current.overpass == SourceState.Idle
                    val offlineDone = current.offlineMaps != SourceState.Loading
                    // Stay spots still being read, or not asked under a filter that is now off, are asked again.
                    val staySpotsDone =
                        current.staySpots != SourceState.Loading &&
                            !(laterStaySpots != null && current.filters.overnight.canListStaySpot)
                    photonDone && current.pinakes == SourceState.Answered && overpassDone && offlineDone && staySpotsDone
                }
        // A search for this very text that is already on its way is awaited, not asked again; but not
        // a plus code's town looked up as typed, which takes only a town of that very name.
        val running = searchJob?.takeIf { it.isActive && this.searchText == searchText && plusCodeNearTown(searchText) == null }
        if (running == null) {
            cancelSearch()
            if (!haveAnswer) startSearch(searchText, area, wait = false)
        } else {
            submitJob?.cancel()
        }
        val asking = searchJob?.takeIf { it.isActive }
        submitJob =
            scope.launch {
                asking?.join()
                val now = state.value
                // A lone place in "This area" is one of many elsewhere: the list stays, with its chips. A
                // kind of place is marked all over the map ([categoryOnMap]): the list stays with its marks.
                // A lone event or active filter chips stay a row so the user can see or adjust the chips.
                val lone = now.results.size == 1 && now.mode == SearchMode.Results
                val loneEvent = lone && now.results.single().event != null
                if (lone && now.listedScope != SearchScope.ThisArea && now.categoryOnMap == null && !isEventSearch(now.resultsQuery) &&
                    !loneEvent && !now.filters.active
                ) {
                    select(now.results.single())
                }
            }
    }

    /** A result was picked from the list or the map. */
    fun select(result: SearchResult) = select(result, remember = true)

    private fun select(
        result: SearchResult,
        remember: Boolean,
    ) {
        if (remember) {
            recents.add(
                RecentSearch(
                    query =
                        state.value.query
                            .trim()
                            .ifEmpty { result.place.title },
                    place = result.place.withoutTransientFacts(),
                ),
            )
        }
        // The map moves to the pick: its marks are no longer those of the area searched.
        _state.update {
            it.copy(
                mode = SearchMode.Selected,
                selected = result,
                picks = it.picks + 1,
                markedArea = null,
                marksRead = false,
                focusedOvernightUri = if (it.overnightView) result.place.uri else it.focusedOvernightUri,
                heldOvernightUri = if (it.overnightView) null else it.heldOvernightUri,
                overnightAwaitingAreaAnswer = if (it.overnightView) false else it.overnightAwaitingAreaAnswer,
            )
        }
    }

    /**
     * The Overnight view's **Add a spot** picked [place], a point no search listed: its page opens over the
     * view as a result's does, so closing it ([closeCard]) brings the view back with its card and marks.
     * No recent search. False, with nothing changed, when the Overnight view's results are not shown.
     */
    fun selectSpot(place: PlaceRef): Boolean {
        var taken = false
        _state.update {
            if (!it.overnightView || it.mode != SearchMode.Results) {
                it
            } else {
                taken = true
                // The map stays where the user put the pin, so the marks of the area searched stay too.
                it.copy(
                    mode = SearchMode.Selected,
                    selected = SearchResult(place, kind = PlaceKind.Point),
                    picks = it.picks + 1,
                    overnightFocusMovedFor = it.overnightFocusPicks,
                )
            }
        }
        return taken
    }

    /**
     * The map has moved for [pick] (or will not: the user moved it first, or the move was given up).
     * Called by the map, so a later look at the same pick does not move it again.
     */
    fun mapMoved(pick: Int) = _state.update { it.copy(mapMovedFor = maxOf(it.mapMovedFor, pick)) }

    /**
     * The map has fitted the results for [query] (or started to: a fit cut short counts too). Called
     * by the map, so the same search is not fitted again while it stays open.
     */
    fun resultsFitted(query: String) =
        _state.update {
            val elsewhere =
                it.scope == SearchScope.AreaFirst && it.listedScope == SearchScope.AreaFirst &&
                    !it.asksPinakesOnly(searchQueryText(query)) &&
                    it.resultsQuery.trim() == query.trim() &&
                    listsAreaByDefault(query, it.resultsViewKnown, it.scopePickedFor, it.effectiveResultsCategory())
            it.copy(fittedQuery = query.trim(), fittedElsewhere = it.fittedElsewhere || elsewhere)
        }

    /** The map's zoom changed to [zoom], by the user or by search: see [SearchState.mapTooFarForMarks]. */
    fun mapZoomed(zoom: Double) =
        _state.update {
            val tooFar = marksTooFarForZoom(zoom)
            if (it.mapTooFarForMarks == tooFar) it else it.copy(mapTooFarForMarks = tooFar)
        }

    /**
     * The user moved the map (a gesture: the map's own moves to a pick or to fit the results do not
     * count). Called by the map; while search is open, the map in view is then no longer the area
     * searched, and the results offer to search it ([SearchState.canSearchThisArea]).
     */
    fun mapMovedByUser() =
        _state.update {
            if (it.mode == SearchMode.Idle) {
                it
            } else if (it.mapMovedSinceAsked && it.overnightFocusMovedFor == it.overnightFocusPicks) {
                it
            } else {
                it.copy(
                    mapMovedSinceAsked = true,
                    markedArea = null,
                    marksRead = false,
                    overnightFocusMovedFor = it.overnightFocusPicks,
                )
            }
        }

    /**
     * The places a search for a kind of place ([SearchState.categoryOnMap]) marks on the map now
     * ([places], from its tiles: CategoryPins), for the results of [query]. Called by the map each
     * time it has drawn them while its results are listed; taken only while the map is still on the
     * area searched ([SearchState.markedArea]), so the list stays as it is once the user moves the
     * map ("Search this area" lists the new view's) or picks a place. The list gets those inside the
     * view searched that it does not list yet, added to those listed before for it (the map's own
     * fit to the results draws other marks, and must not take rows away), the nearest its centre
     * while fewer than [MAX_MARKED_ROWS] are listed, each with the opening hours an offline area
     * keeps for it.
     */
    suspend fun mapMarked(
        query: String,
        places: List<SearchResult>,
    ) {
        val s = state.value
        val area = s.markedArea?.takeIf { s.takesMarksFor(query) } ?: return

        // The rows the area keeps, and the marks that may join them.
        val keepsRows = marksListedFor == area

        fun rowsFor(
            now: SearchState,
            drawn: List<SearchResult>,
        ) = if (keepsRows) {
            markedRows(now.marked, drawn, area, now.results)
        } else {
            markedRows(emptyList(), now.marked + drawn, area, now.results)
        }
        val hidesShort = s.resolvedCategory()?.hidesTooShortForVehicle() == true
        val vehicleSize = if (hidesShort) currentVehicleSize() else null
        val knownShortUris = s.markedTooShort.mapTo(HashSet()) { it.place.uri }
        val visiblePlaces =
            places.filter {
                it.place.uri !in knownShortUris && (it.place.osm == null || it.place.osm !in s.hiddenTooShortOsmIds)
            }
        val rows = rowsFor(s, visiblePlaces)
        // Drawn again with nothing new (the map is idle after every frame): no look-up, no change.
        if (rows.map { it.place.uri } == s.marked.map { it.place.uri }) {
            marksListedFor = area
            if (!s.marksRead) {
                _state.update { now ->
                    if (now.takesMarksFor(query) &&
                        now.markedArea == area
                    ) {
                        now.copy(marksRead = true)
                    } else {
                        now
                    }
                }
            }
            return
        }
        val listedBefore = s.marked.map { it.place.uri }.toSet()
        val fetchedFacts = HashMap<OsmId, Map<String, String>>()
        val fetchedHours = HashMap<OsmId, String>()
        val fetchedPlugs = HashSet<OsmId>()
        val checkedUris = listedBefore.toMutableSet()
        val newlyTooShort = ArrayList<SearchResult>()
        val rejectedUris = HashSet<String>()
        val rejectedOsmIds = HashSet<OsmId>()
        var candidates = visiblePlaces
        while (true) {
            val candidateRows = rowsFor(s, candidates)
            val toFetch = candidateRows.filter { it.place.uri !in checkedUris }
            if (toFetch.isEmpty()) break
            checkedUris += toFetch.map { it.place.uri }
            val kept = keptDetails(toFetch.map { it.place.osm })
            fetchedFacts += kept.facts
            fetchedHours += kept.hours
            fetchedPlugs += kept.askedPlugs
            if (!hidesShort || vehicleSize == null) break
            val shortNow =
                toFetch
                    .map { it.withFacts(fetchedFacts, fetchedHours, fetchedPlugs) }
                    .filter { it.tooSmallForVehicle(vehicleSize) }
            if (shortNow.isEmpty()) break
            newlyTooShort += shortNow
            rejectedUris += shortNow.map { it.place.uri }
            rejectedOsmIds += shortNow.mapNotNull { it.place.osm }
            candidates =
                candidates.filter { p ->
                    p.place.uri !in rejectedUris && (p.place.osm == null || p.place.osm !in rejectedOsmIds)
                }
        }
        val found = visiblePlaces.map { it.withFacts(fetchedFacts, fetchedHours, fetchedPlugs) }
        var listed = false
        _state.update { now ->
            // Another search, or its results changed meanwhile: these rows are of the state now.
            listed = now.takesMarksFor(query) && now.markedArea == area
            if (listed) {
                val nowHidesShort = now.resolvedCategory()?.hidesTooShortForVehicle() == true
                val nowSize = if (nowHidesShort) currentVehicleSize() else null
                val rankedDummy =
                    RankedFor(
                        results = now.results,
                        elsewhereLeftOut = now.elsewhereLeftOut,
                        farLeftOut = now.farLeftOut,
                        unknownChargerCount = now.unknownChargerCount,
                        hiddenTooShortCount = now.rankedHiddenTooShortCount,
                        hiddenTooShortOsmIds = now.rankedHiddenTooShortOsmIds,
                    )
                val (extraFoundShort, foundOk) =
                    if (nowSize != null) {
                        found.partition { it.tooSmallForVehicle(nowSize) }
                    } else {
                        emptyList<SearchResult>() to found
                    }
                val mergedShort =
                    if (nowSize != null) {
                        (now.markedTooShort + newlyTooShort + extraFoundShort).distinctBy { it.place.uri }
                    } else {
                        now.markedTooShort
                    }
                val candidateArea = if (keepsRows) area else (now.markedArea ?: area)
                val nowShortUris = now.markedTooShort.mapTo(HashSet()) { it.place.uri }
                val filteredFound =
                    foundOk.filter {
                        it.place.uri !in nowShortUris &&
                            (it.place.osm == null || it.place.osm !in now.hiddenTooShortOsmIds)
                    }
                val reconciled =
                    reconcileMarks(
                        currentMarked = rowsFor(now, filteredFound),
                        currentMarkedTooShort = mergedShort,
                        ranked = rankedDummy,
                        area = candidateArea,
                        scope = now.scope,
                        hidesTooShort = nowHidesShort,
                        vehicleSize = nowSize,
                    )
                val updated =
                    now.copy(
                        marked = reconciled.marked,
                        markedTooShort = reconciled.markedTooShort,
                        hiddenTooShortCount = reconciled.hiddenTooShortCount,
                        hiddenTooShortOsmIds = reconciled.hiddenTooShortOsmIds,
                        marksRead = true,
                    )
                updated.copy(heldOvernightUri = updated.reconciledHeldOvernightUri())
            } else {
                now
            }
        }
        if (listed) marksListedFor = area
    }

    /** The map's marks are listed for the results of [query] ([mapMarked]). */
    private fun SearchState.takesMarksFor(query: String) =
        markedArea != null && mode == SearchMode.Results && resultsAreCurrent && resultsQuery.trim() == query.trim() &&
            categoryOnMap != null

    /**
     * "Search this area": the results' text asked again, at once, for [area] (the map the user moved
     * to). The results stay shown until the new answers come, and the map stays where the user put
     * it: the text counts as fitted ([SearchState.resultsToFit]), also when its first results had no
     * point to fit. Asks nothing unless
     * [SearchState.canSearchThisArea].
     */
    fun searchThisArea(area: SearchArea) {
        val s = state.value
        if (!s.canSearchThisArea) return
        val text = s.resultsQuery.trim()
        val searchText = (parseGeoInput(text, area.centre) as? GeoInput.Query)?.text ?: text
        cancelSearch()
        // Decided as [run] will decide it, with the new area's languages: a word can be a kind of
        // place in one region and a name in another.
        val isCategory =
            s.overnightView || (!s.asksPinakesOnly(searchText) && categoryAskedFor(searchText, area, s.filters) != null)
        val staysInArea = isCategory && area.view != null
        _state.update {
            val view = area.view
            val focusedPoint =
                it.focusedOvernightUri?.let { uri ->
                    it.results
                        .firstOrNull { r -> r.place.uri == uri }
                        ?.place
                        ?.point
                        ?: it.marked
                            .firstOrNull { m -> m.place.uri == uri }
                            ?.place
                            ?.point
                }
            val keepFocusedUri =
                if (it.overnightView && it.focusedOvernightUri != null) {
                    if (view == null || (focusedPoint != null && view.contains(focusedPoint))) {
                        it.focusedOvernightUri
                    } else {
                        null
                    }
                } else {
                    null
                }
            val updatedResults =
                if (view != null && (staysInArea || it.scope == SearchScope.ThisArea)) {
                    it.results
                        .filter { r -> r.place.point?.let(view::contains) == true }
                        .map { r -> r.copy(inView = true) }
                } else {
                    it.results
                }
            val updatedMarked =
                when {
                    !isCategory -> {
                        emptyList()
                    }

                    view != null && (staysInArea || it.scope == SearchScope.ThisArea) -> {
                        it.marked.filter { m -> m.place.point?.let(view::contains) == true }
                    }

                    else -> {
                        it.marked
                    }
                }
            val loadingNow = staysInArea && updatedResults.isEmpty()
            val updated =
                it.copy(
                    mapMovedSinceAsked = false,
                    fittedQuery = text,
                    fittedElsewhere = false,
                    scope = if (staysInArea && it.scope == SearchScope.Everywhere) SearchScope.AreaFirst else it.scope,
                    scopePickedFor = if (staysInArea) null else it.scopePickedFor,
                    searchedThisArea = staysInArea,
                    nearestOvernightElsewhere = null,
                    focusedOvernightUri = keepFocusedUri,
                    overnightFocusMovedFor = it.overnightFocusPicks,
                    results = updatedResults,
                    marked = updatedMarked,
                    markedArea = if (isCategory) it.markedArea else null,
                    markedCentre = if (isCategory) it.markedCentre else null,
                    marksRead = if (isCategory) it.marksRead else false,
                    resultsCategory = if (isCategory) it.resultsCategory else null,
                    resultsCategoryQuery = if (isCategory) it.resultsCategoryQuery else text,
                    photon = if (loadingNow && it.photon != SourceState.Idle) SourceState.Loading else it.photon,
                    pinakes = if (loadingNow && it.pinakes != SourceState.Idle) SourceState.Loading else it.pinakes,
                    overpass = if (loadingNow && it.overpass != SourceState.Idle) SourceState.Loading else it.overpass,
                    showUnknownChargers = false,
                    unknownChargerCount = 0,
                    hiddenTooShortCount = 0,
                    hiddenTooShortOsmIds = emptySet(),
                    rankedHiddenTooShortCount = 0,
                    rankedHiddenTooShortOsmIds = emptySet(),
                    markedTooShort = emptyList(),
                )
            val keepHeldUri =
                it.heldOvernightUri?.takeIf { uri ->
                    updated.overnightView && keepFocusedUri == null && updated.listed.any { r -> r.place.uri == uri }
                }
            updated.copy(
                heldOvernightUri = keepHeldUri,
                overnightAwaitingAreaAnswer = updated.overnightView && keepFocusedUri == null && keepHeldUri == null,
            )
        }
        // The answers in hand, ranked for the new area until its own come: a filter or scope tapped
        // meanwhile lists them again for it (inView against the new view) instead of keeping rows
        // that do not match.
        shown =
            shown
                ?.takeIf { it.results === s.results }
                ?.let { prev ->
                    prev.copy(
                        area = area,
                        results = state.value.results,
                        category = if (isCategory) prev.category else null,
                    )
                }
        startSearch(searchText, area, wait = false)
    }

    /**
     * After **Search this area** found nothing in the Overnight view, switches to the nearest
     * place(s) outside the searched area and moves the map to them.
     */
    fun showNearestOvernight() {
        val current = state.value
        if (!current.overnightView || current.mode != SearchMode.Results) return
        val nearest = current.nearestOvernightElsewhere ?: return
        var listed: Shown? = null
        _state.update { s ->
            val from = shown?.takeIf { it.results === s.results }
            if (from == null) {
                listed = null
                s
            } else {
                val base =
                    s.copy(
                        searchedThisArea = false,
                        scope = SearchScope.AreaFirst,
                        scopePickedFor = null,
                        fittedElsewhere = false,
                        fittedQuery = null,
                        mapMovedSinceAsked = false,
                        markedArea = null,
                        marksRead = false,
                        nearestOvernightElsewhere = null,
                    )
                val hidesTooShort = from.category?.hidesTooShortForVehicle() == true
                val vehicleSize = if (hidesTooShort) currentVehicleSize() else null
                val outcome =
                    rankAndReconcile(
                        state = base,
                        prevResults = s.results,
                        currentMarked = base.marked,
                        currentMarkedTooShort = base.markedTooShort,
                        markedArea = base.markedArea ?: from.area,
                        query = s.resultsQuery,
                        text = from.text,
                        area = from.area,
                        answers = from.answers,
                        category = from.category,
                        precomputedFuel = from.precomputedFuel,
                        precomputedCharger = from.precomputedCharger,
                        vehicleSize = vehicleSize,
                    )
                val ranked = outcome.ranked
                val reconciled = outcome.reconciled
                val again = from.copy(results = outcome.stableResults)
                listed = again
                val nextFocusUri =
                    if (again.results.any { it.place.uri == nearest.place.uri }) {
                        nearest.place.uri
                    } else {
                        again.results
                            .firstOrNull()
                            ?.place
                            ?.uri
                    }
                base.copy(
                    results = again.results,
                    marked = reconciled.marked,
                    markedTooShort = reconciled.markedTooShort,
                    elsewhereLeftOut = ranked.elsewhereLeftOut,
                    farLeftOut = ranked.farLeftOut,
                    availableFuelGrades = ranked.availableFuelGrades,
                    activeFuelGrade = ranked.activeFuelGrade,
                    hiddenTooShortCount = reconciled.hiddenTooShortCount,
                    hiddenTooShortOsmIds = reconciled.hiddenTooShortOsmIds,
                    rankedHiddenTooShortCount = ranked.hiddenTooShortCount,
                    rankedHiddenTooShortOsmIds = ranked.hiddenTooShortOsmIds,
                    focusedOvernightUri = nextFocusUri,
                    heldOvernightUri = null,
                    overnightAwaitingAreaAnswer = false,
                    overnightFocusPicks = s.overnightFocusPicks + 1,
                    tagFacets = activeFacets(from.answers, SearchScope.AreaFirst),
                    pinakesItemCount = activePinakesCount(from.answers, SearchScope.AreaFirst),
                )
            }
        }
        listed?.let { shown = it }
    }

    /**
     * The user picked which places the results list ([SearchScope]): the answers already in are
     * listed again for it at once, nothing is asked again, and the map stays where it is. With the
     * results on the map, their text counts as fitted ([SearchState.resultsToFit]) once every
     * source has finished or the list already held a place with a point: "This area" may
     * have listed nothing to fit, and the places listed now must not fly the map away from the area
     * the chips are about (while a slower source still loads with no point shown yet, its first
     * points still frame the map; a tap while typing leaves the fit to Search). The pick
     * also holds for the texts searched next, until search closes; unpicking the This area a kind
     * of place lists by default ([SearchState.listedScope]) lists both for its results only.
     */
    fun setScope(scope: SearchScope) {
        // This area listed by default is no pick yet: picked, it holds for the texts searched next.
        if (state.value.scope == scope && state.value.listedScope == scope) return
        updateLocalView(
            nextScope = scope,
            nextFilters = state.value.filters,
            pickedScope = true,
            nextShowUnknown = state.value.showUnknownChargers,
        )
    }

    /** Filters the current EV charging results by plug key (e.g. `"type2_combo"`) without re-asking servers. */
    fun setChargerPlug(plug: String?) {
        plugFilterTouched = true
        val current = state.value
        val next = current.filters.copy(chargerPlug = plug)
        if (next == current.filters) return
        updateLocalView(nextScope = current.scope, nextFilters = next, pickedScope = false, nextShowUnknown = false)
    }

    /** Filters the current EV charging results by minimum output in kW (e.g. `50`) without re-asking servers. */
    fun setMinPowerKw(kw: Int?) {
        val current = state.value
        val next = current.filters.copy(minPowerKw = kw)
        if (next == current.filters) return
        updateLocalView(nextScope = current.scope, nextFilters = next, pickedScope = false, nextShowUnknown = false)
    }

    /** Toggles sorting fuel results by cheapest price for the active fuel grade without re-asking servers. */
    fun toggleCheapestFuel() {
        val current = state.value
        if (!current.filters.cheapestFuel && current.availableFuelGrades.isEmpty()) return
        val next = current.filters.copy(cheapestFuel = !current.filters.cheapestFuel)
        updateLocalView(nextScope = current.scope, nextFilters = next, pickedScope = false, nextShowUnknown = current.showUnknownChargers)
    }

    /** Picks the fuel grade for cheapest sorting and headline pricing without re-asking servers. */
    fun setFuelGrade(grade: FuelGrade?) {
        if (grade != null) {
            fuelPrices?.rememberLastFuelGrade(grade)
            scope.launch { fuelPrices?.saveLastFuelGrade(grade) }
        }
        val current = state.value
        val next = current.filters.copy(fuelGrade = grade)
        if (next == current.filters) return
        updateLocalView(nextScope = current.scope, nextFilters = next, pickedScope = false, nextShowUnknown = current.showUnknownChargers)
    }

    /** Filters the current EV charging results to stations with at least one connector available now. */
    fun setAvailableOnly(availableOnly: Boolean) {
        val current = state.value
        val next = current.filters.copy(availableOnly = availableOnly)
        if (next == current.filters) return
        updateLocalView(nextScope = current.scope, nextFilters = next, pickedScope = false, nextShowUnknown = false)
    }

    /** Clears all active overnight/motorhome/camping filters without re-asking servers. */
    fun clearOvernightFilters() {
        val current = state.value
        if (!current.filters.hasOvernightFilter) return
        val next = current.filters.copy(overnight = OvernightFilters())
        updateLocalView(nextScope = current.scope, nextFilters = next, pickedScope = false, nextShowUnknown = current.showUnknownChargers)
        askLaterStaySpots()
    }

    /** Toggles an overnight/motorhome/camping filter chip without re-asking servers. */
    fun toggleOvernightFilter(filter: OvernightFilter) {
        val current = state.value
        val next = current.filters.copy(overnight = current.filters.overnight.toggle(filter))
        val versionBefore = zonesVersion.value
        updateLocalView(nextScope = current.scope, nextFilters = next, pickedScope = false, nextShowUnknown = current.showUnknownChargers)
        if (next.overnight.canListStaySpot) askLaterStaySpots()
        if (next.overnight.openNow) {
            refreshOpenNowWhenTimeZonesLoad(versionBefore)
        }
    }

    private fun refreshOpenNowWhenTimeZonesLoad(versionAtTap: Int) {
        if (zonesVersion.value != versionAtTap) {
            val updated = state.value
            if (updated.mode != SearchMode.Idle && updated.filters.overnight.openNow) {
                updateLocalView(
                    nextScope = updated.scope,
                    nextFilters = updated.filters,
                    pickedScope = false,
                    nextShowUnknown = updated.showUnknownChargers,
                    preserveFitted = true,
                )
            }
            return
        }
        if (zonesVersion.value > 0 || timeZoneLoadJob?.isActive == true) return
        timeZoneLoadJob =
            scope.launch {
                ensureTimeZonesLoaded()
                val current = state.value
                if (current.mode != SearchMode.Idle && current.filters.overnight.openNow && zonesVersion.value != versionAtTap) {
                    updateLocalView(
                        nextScope = current.scope,
                        nextFilters = current.filters,
                        pickedScope = false,
                        nextShowUnknown = current.showUnknownChargers,
                        preserveFitted = true,
                    )
                }
            }
    }

    /** Re-ranks active results when Settings -> My vehicle changes. */
    fun onVehicleChanged() {
        val current = state.value
        if (shown == null || current.mode == SearchMode.Idle) return
        updateLocalView(
            nextScope = current.scope,
            nextFilters = current.filters,
            pickedScope = false,
            nextShowUnknown = current.showUnknownChargers,
            preserveFitted = true,
        )
    }

    /** Reveals charging stations omitted by the active charger filter for lacking plug or kW data. */
    fun showUnknownChargers() {
        val current = state.value
        if (!current.filters.hasChargerFilter || current.showUnknownChargers) return
        updateLocalView(nextScope = current.scope, nextFilters = current.filters, pickedScope = false, nextShowUnknown = true)
    }

    private fun updateLocalView(
        nextScope: SearchScope,
        nextFilters: SearchFilters,
        pickedScope: Boolean,
        nextShowUnknown: Boolean,
        preserveFitted: Boolean = false,
    ) {
        var listed: Shown? = null
        _state.update { s ->
            val from = shown?.takeIf { it.results === s.results }
            if (from == null) {
                listed = null
                s.copy(scope = nextScope, filters = nextFilters, showUnknownChargers = nextShowUnknown, unknownChargerCount = 0)
            } else {
                val candidate =
                    s.copy(
                        scope = nextScope,
                        filters = nextFilters,
                        showUnknownChargers = nextShowUnknown,
                        searchedThisArea = if (pickedScope) false else s.searchedThisArea,
                    )
                val hidesTooShort = from.category?.hidesTooShortForVehicle() == true
                val vehicleSize = if (hidesTooShort) currentVehicleSize() else null
                val outcome =
                    rankAndReconcile(
                        state = candidate,
                        prevResults = s.results,
                        currentMarked = candidate.marked,
                        currentMarkedTooShort = candidate.markedTooShort,
                        markedArea = candidate.markedArea ?: from.area,
                        query = s.resultsQuery,
                        text = from.text,
                        area = from.area,
                        answers = from.answers,
                        category = from.category,
                        precomputedFuel = from.precomputedFuel,
                        precomputedCharger = from.precomputedCharger,
                        vehicleSize = vehicleSize,
                        pickedScope = pickedScope,
                    )
                val ranked = outcome.ranked
                val reconciled = outcome.reconciled
                val again = from.copy(results = outcome.stableResults)
                listed = again
                val stableMarked = if (reconciled.marked == candidate.marked) candidate.marked else reconciled.marked
                val stableMarkedTooShort =
                    if (reconciled.markedTooShort == candidate.markedTooShort) {
                        candidate.markedTooShort
                    } else {
                        reconciled.markedTooShort
                    }
                val stableHiddenOsmIds =
                    if (reconciled.hiddenTooShortOsmIds == candidate.hiddenTooShortOsmIds) {
                        candidate.hiddenTooShortOsmIds
                    } else {
                        reconciled.hiddenTooShortOsmIds
                    }
                // The bar's text, as fitting and the chips compare it (a source may be asked a text parsed from it).
                val text = s.resultsQuery.trim().takeIf { s.resultsAreCurrent }
                val waitingOnCategory = s.waitingOnCategory(targetScope = nextScope)
                val settledOrHasPoint =
                    s.sourcesSettled ||
                        (!waitingOnCategory && s.results.any { it.place.point != null })
                val next =
                    candidate.copy(
                        results = again.results,
                        selected = s.selected?.let { sel -> again.results.firstOrNull { it.place.uri == sel.place.uri } ?: sel },
                        marked = stableMarked,
                        markedTooShort = stableMarkedTooShort,
                        elsewhereLeftOut = ranked.elsewhereLeftOut,
                        farLeftOut = ranked.farLeftOut,
                        unknownChargerCount = ranked.unknownChargerCount,
                        unknownHasMissingPlugPower = ranked.unknownHasMissingPlugPower,
                        availableFuelGrades = ranked.availableFuelGrades,
                        activeFuelGrade = ranked.activeFuelGrade,
                        hiddenTooShortCount = reconciled.hiddenTooShortCount,
                        hiddenTooShortOsmIds = stableHiddenOsmIds,
                        rankedHiddenTooShortCount = ranked.hiddenTooShortCount,
                        rankedHiddenTooShortOsmIds = ranked.hiddenTooShortOsmIds,
                        // Only results on the map: a tap while typing moved nothing, and Search then still fits them.
                        fittedQuery =
                            if (preserveFitted) {
                                s.fittedQuery
                            } else {
                                text?.takeIf { s.mode == SearchMode.Results && settledOrHasPoint } ?: s.fittedQuery
                            },
                        // Also for a tap while typing: these answers list the scope tapped, not This area by default.
                        scopePickedFor = if (pickedScope) s.resultsQuery.trim() else s.scopePickedFor,
                    )
                val focusedUri =
                    if (next.overnightView) {
                        s.focusedOvernightUri?.takeIf { uri -> next.listed.any { it.place.uri == uri } }
                    } else {
                        null
                    }
                next.copy(
                    tagFacets = activeFacets(from.answers, next.listedScope),
                    pinakesItemCount = activePinakesCount(from.answers, next.listedScope),
                    nearestOvernightElsewhere = if (pickedScope) null else ranked.nearestElsewhere,
                    focusedOvernightUri = focusedUri,
                    heldOvernightUri = next.reconciledHeldOvernightUri(focusedUri),
                )
            }
        }
        listed?.let { shown = it }
    }

    /** Filters the current search by resource [type] (Places, Events, or null for all) without moving the map. */
    fun setTypeFilter(type: SearchTypeFilter?) {
        val current = state.value
        val next = current.filters.copy(type = type)
        if (next == current.filters) return
        applyFilters(next)
    }

    /** Toggles a Pubky [tag] filter chip over the current results without moving the map. */
    fun toggleTagFilter(tag: String) {
        val normalized = (tagLabel(tag) as? LabelResult.Valid)?.label ?: return
        val current = state.value
        val typed = parseTagSearch(searchQueryText(current.resultsQuery))?.tags.orEmpty()
        val picked = current.filters.tags
        if (normalized in typed && normalized !in picked) return
        val nextTags =
            if (normalized in picked) {
                picked - normalized
            } else if (typed.size + picked.size < MAX_TAG_FILTERS) {
                picked + normalized
            } else {
                return
            }
        applyFilters(current.filters.copy(tags = nextTags))
    }

    private fun applyFilters(next: SearchFilters) {
        val current = state.value
        val area = shown?.area ?: current.markedArea ?: return
        val text = current.resultsQuery.trim().ifEmpty { current.query.trim() }
        if (text.isEmpty()) return
        val searchText = (parseGeoInput(text, area.centre) as? GeoInput.Query)?.text ?: text
        cancelSearch()
        val nextWithFilters = current.copy(filters = next)
        val pinakesOnly = nextWithFilters.asksPinakesOnly(searchText)
        val effectiveFilters =
            if (pinakesOnly && next.hasOvernightFilter) {
                next.copy(overnight = OvernightFilters())
            } else {
                next
            }
        _state.update {
            it.copy(
                filters = effectiveFilters,
                showUnknownChargers = false,
                unknownChargerCount = 0,
                hiddenTooShortCount = 0,
                hiddenTooShortOsmIds = emptySet(),
                rankedHiddenTooShortCount = 0,
                rankedHiddenTooShortOsmIds = emptySet(),
                fittedQuery = if (current.mode == SearchMode.Results) text else it.fittedQuery,
                marked = if (pinakesOnly) emptyList() else it.marked,
                markedArea = if (pinakesOnly) null else it.markedArea,
                markedCentre = if (pinakesOnly) null else it.markedCentre,
                marksRead = if (pinakesOnly) false else it.marksRead,
                markedTooShort = if (pinakesOnly) emptyList() else it.markedTooShort,
            )
        }
        startSearch(searchText, area, wait = false, keepUserMoved = true)
    }

    /** A recent search was picked: a place opens again, a text is searched again. */
    fun selectRecent(
        entry: RecentSearch,
        area: SearchArea,
    ) {
        val place = entry.place?.withoutTransientFacts()
        if (place == null) {
            // Searched at once, like pressing Search: no typing pause to wait for.
            cancelSearch()
            plugFilterTouched = false
            _state.update {
                it.copy(
                    query = entry.query,
                    mode = SearchMode.Editing,
                    selected = null,
                    overnightView = false,
                    focusedOvernightUri = null,
                    heldOvernightUri = null,
                    overnightAwaitingAreaAnswer = false,
                    overnightFocusMovedFor = it.overnightFocusPicks,
                    searchedThisArea = false,
                    nearestOvernightElsewhere = null,
                    textSetBySearch = it.textSetBySearch + 1,
                    filters = SearchFilters(),
                    showUnknownChargers = false,
                    unknownChargerCount = 0,
                    unknownHasMissingPlugPower = false,
                    hiddenTooShortCount = 0,
                    hiddenTooShortOsmIds = emptySet(),
                    rankedHiddenTooShortCount = 0,
                    rankedHiddenTooShortOsmIds = emptySet(),
                    markedTooShort = emptyList(),
                    tagFacets = emptyList(),
                    pinakesItemCount = 0,
                )
            }
            submit(area)
            return
        }
        cancelSearch()
        forgetShown()
        val result = SearchResult(place = place)
        _state.update {
            SearchState(
                mode = SearchMode.Results,
                query = place.title,
                resultsQuery = place.title,
                results = listOf(result),
                textSetBySearch = it.textSetBySearch + 1,
                picks = it.picks,
                mapMovedFor = it.mapMovedFor,
                mapTooFarForMarks = it.mapTooFarForMarks,
                fittedQuery = it.fittedQuery,
                scope = it.scope,
            )
        }
        select(result)
        val osm = place.osm
        if (hours != null && osm != null) {
            searchJob =
                scope.launch {
                    val found = keptDetails(listOf(osm))
                    if (found.hours.isEmpty() && found.facts.isEmpty()) return@launch
                    var updatedPlace: PlaceRef? = null
                    _state.update { s ->
                        updatedPlace = null
                        if (s.mode != SearchMode.Idle && s.results.size == 1 && s.results.single().place == place) {
                            val updated = s.results.single().withFacts(found.facts, found.hours, found.askedPlugs)
                            val stored = updated.place.withoutTransientFacts()
                            if (stored != place) updatedPlace = stored
                            s.copy(
                                results = listOf(updated),
                                selected = s.selected?.takeIf { it.place == place }?.withFacts(found.facts, found.hours, found.askedPlugs),
                            )
                        } else {
                            s
                        }
                    }
                    updatedPlace?.let { recents.add(RecentSearch(entry.query, it)) }
                }
        }
    }

    /** Empties the bar and keeps typing. */
    fun clearQuery() {
        cancelSearch()
        plugFilterTouched = false
        excludedGeoFilter = null
        forgetShown()
        _state.update {
            SearchState(
                mode = SearchMode.Editing,
                textSetBySearch = it.textSetBySearch + 1,
                picks = it.picks,
                mapMovedFor = it.mapMovedFor,
                overnightFocusPicks = it.overnightFocusPicks,
                overnightFocusMovedFor = it.overnightFocusPicks,
                mapTooFarForMarks = it.mapTooFarForMarks,
                fittedQuery = it.fittedQuery,
                scope = it.scope,
            )
        }
    }

    /** Leaves search: the map as it was, the bar empty, and no search outage named on the map. */
    fun close() {
        cancelSearch()
        plugFilterTouched = false
        excludedGeoFilter = null
        forgetShown()
        health?.recovered(ServicePart.Search)
        _state.update {
            SearchState(
                textSetBySearch = it.textSetBySearch + 1,
                picks = it.picks,
                mapMovedFor = it.mapMovedFor,
                overnightFocusPicks = it.overnightFocusPicks,
                overnightFocusMovedFor = it.overnightFocusPicks,
                mapTooFarForMarks = it.mapTooFarForMarks,
            )
        }
    }

    /**
     * The place card's close button: back to the results, or out of search for a lone result. A
     * search for a kind of place goes back to its results and their marks ([categoryOnMap]) however
     * few rows they have, whether the place was a row or a mark (no row of the list, [select]); so
     * does a search for events, whose row says when the event is.
     */
    fun closeCard() {
        val s = state.value
        // The chips stay to go back to while a scope or active filter lists a lone place of the search.
        if (
            s.overnightView || s.listed.size > 1 || s.offersScope || s.filters.active ||
            s.categoryOnMap != null || isEventSearch(s.resultsQuery) || s.selected?.event != null
        ) {
            _state.update {
                val next = it.copy(mode = SearchMode.Results, selected = null)
                next.copy(heldOvernightUri = next.reconciledHeldOvernightUri())
            }
        } else {
            close()
        }
    }

    /** Hides an Overture place marked "Not here?" from the current results and closes its card if open. */
    fun hideOverture(ovId: String) {
        val prevShown = shown
        val prevState = _state.value
        hiddenOverture =
            if (prevShown != null && prevShown.answers.offline.any { it.overtureId == ovId }) {
                HiddenOverture(ovId, prevShown, prevState)
            } else {
                null
            }
        val updated =
            _state.updateAndGet { s ->
                val remaining =
                    if (s.results.any { it.place.overtureId == ovId }) {
                        s.results.filterNot { it.place.overtureId == ovId }
                    } else {
                        s.results
                    }
                val clearedSelection = s.selected?.takeUnless { it.place.overtureId == ovId }
                val nextMode =
                    when {
                        s.mode == SearchMode.Selected && clearedSelection == null && remaining.isEmpty() -> SearchMode.Idle
                        s.mode == SearchMode.Selected && clearedSelection == null -> SearchMode.Results
                        else -> s.mode
                    }
                if (nextMode == SearchMode.Idle) {
                    SearchState(
                        textSetBySearch = s.textSetBySearch + 1,
                        picks = s.picks,
                        mapMovedFor = s.mapMovedFor,
                        mapTooFarForMarks = s.mapTooFarForMarks,
                    )
                } else {
                    val next =
                        s.copy(
                            results = remaining,
                            selected = clearedSelection,
                            mode = nextMode,
                        )
                    val clearedFocusedUri = s.focusedOvernightUri?.takeIf { uri -> next.listed.any { it.place.uri == uri } }
                    next.copy(
                        focusedOvernightUri = clearedFocusedUri,
                        heldOvernightUri = next.reconciledHeldOvernightUri(clearedFocusedUri),
                    )
                }
            }
        shown =
            if (updated.mode == SearchMode.Idle) {
                null
            } else {
                prevShown?.let { prev ->
                    prev.copy(
                        results = updated.results,
                        answers = prev.answers.copy(offline = prev.answers.offline.filterNot { it.overtureId == ovId }),
                    )
                }
            }
    }

    /** Restores an Overture place hidden in this search when the user taps Undo on the snackbar. */
    fun unhideOverture(ovId: String) {
        val snapshot = hiddenOverture?.takeIf { it.ovId == ovId } ?: return
        hiddenOverture = null
        val currentShown = shown
        val currentState = _state.value
        val sameIdle =
            currentShown == null &&
                currentState.mode == SearchMode.Idle &&
                currentState.query.isBlank() &&
                currentState.textSetBySearch == snapshot.state.textSetBySearch + 1
        val sameSearch = currentShown != null && currentShown.text == snapshot.shown.text
        if (!sameIdle && !sameSearch) return
        val scope = if (sameIdle) snapshot.state.scope else currentState.scope
        val filters = if (sameIdle) snapshot.state.filters else currentState.filters
        val restored =
            ranked(
                snapshot.shown.text,
                snapshot.shown.area,
                snapshot.shown.answers,
                scope,
                filters,
                snapshot.shown.category,
                showUnknownChargers = if (sameIdle) snapshot.state.showUnknownChargers else currentState.showUnknownChargers,
                precomputedFuel = snapshot.shown.precomputedFuel,
                precomputedCharger = snapshot.shown.precomputedCharger,
            )
        shown = snapshot.shown.copy(results = restored.results)
        _state.update { s ->
            val base = if (s.mode == SearchMode.Idle) snapshot.state else s
            val next =
                base.copy(
                    results = restored.results,
                    selected = null,
                    mode = if (base.mode == SearchMode.Selected) SearchMode.Results else base.mode,
                    unknownChargerCount = restored.unknownChargerCount,
                    unknownHasMissingPlugPower = restored.unknownHasMissingPlugPower,
                    hiddenTooShortCount = restored.hiddenTooShortCount,
                    hiddenTooShortOsmIds = restored.hiddenTooShortOsmIds,
                    tagFacets = activeFacets(snapshot.shown.answers, base.listedScope),
                    pinakesItemCount = activePinakesCount(snapshot.shown.answers, base.listedScope),
                    mapTooFarForMarks = s.mapTooFarForMarks,
                )
            next.copy(heldOvernightUri = next.reconciledHeldOvernightUri())
        }
    }

    /**
     * The system back action. Returns false when search has nothing to go back from (the map then
     * handles it). Typing goes back to the results on the map when the text has some, else out of
     * search; a picked place goes back to its results.
     */
    fun back(): Boolean {
        val s = state.value
        when (s.mode) {
            SearchMode.Idle -> {
                return false
            }

            SearchMode.Editing -> {
                when {
                    s.selected != null -> {
                        _state.update { it.copy(mode = SearchMode.Selected) }
                    }

                    (s.listed.isNotEmpty() || s.offersScope || s.filters.active) && s.resultsAreCurrent -> {
                        _state.update {
                            val next = it.copy(mode = SearchMode.Results)
                            next.copy(heldOvernightUri = next.reconciledHeldOvernightUri())
                        }
                    }

                    else -> {
                        close()
                    }
                }
            }

            SearchMode.Results -> {
                close()
            }

            SearchMode.Selected -> {
                closeCard()
            }
        }
        return true
    }

    private fun searchLater(
        text: String,
        area: SearchArea,
    ) = startSearch(text, area, wait = true)

    private fun startSearch(
        text: String,
        area: SearchArea,
        wait: Boolean,
        keepUserMoved: Boolean = false,
    ) {
        searchText = text
        searchJob =
            scope.launch {
                if (wait) delay(debounce)
                run(text, area, typing = wait, keepUserMoved = keepUserMoved)
            }
    }

    /** True while [query] is still the text in the bar (spaces around it do not count). */
    private fun SearchState.stillFor(query: String) = this.query.trim() == query.trim()

    private fun clearResults() {
        forgetShown()
        _state.update { it.cleared() }
    }

    /**
     * [text], which may be the start of a point, is not searched as you type: no results, and once
     * the user pauses as long as a search would wait ([debounce]), the list says Search looks it up
     * ([SearchState.waitsForSearch]). Not at once: typing on through coordinates shows no line coming
     * and going between the pins on the way.
     */
    private fun holdForSearch(text: String) {
        clearResults()
        searchText = null
        searchJob =
            scope.launch {
                delay(debounce)
                _state.update { if (it.stillFor(text)) it.copy(waitsForSearch = true) else it }
            }
    }

    /** The state with no results, no source asked. */
    private fun SearchState.cleared() =
        copy(
            results = emptyList(),
            resultsQuery = "",
            photon = SourceState.Idle,
            pinakes = SourceState.Idle,
            overpass = SourceState.Idle,
            offlineMaps = SourceState.Idle,
            staySpots = SourceState.Idle,
            listsStaySpots = false,
            offlineMissingFactKeys = false,
            offlineOvernightWithoutFacts = emptySet(),
            resultsCategory = null,
            resultsCategoryQuery = "",
            farLeftOut = false,
            resultsViewKnown = false,
            marked = emptyList(),
            markedCentre = null,
            elsewhereLeftOut = false,
            fittedElsewhere = false,
            unknownChargerCount = 0,
            unknownHasMissingPlugPower = false,
            availableFuelGrades = emptyList(),
            activeFuelGrade = null,
            tagFacets = emptyList(),
            pinakesItemCount = 0,
            hiddenTooShortCount = 0,
            hiddenTooShortOsmIds = emptySet(),
            rankedHiddenTooShortCount = 0,
            rankedHiddenTooShortOsmIds = emptySet(),
            markedTooShort = emptyList(),
        )

    private fun showOnly(
        result: SearchResult,
        query: String,
    ) {
        forgetShown()
        _state.update { it.only(result, query) }
    }

    /** The state with [result] as its only result, for [query], no source asked. */
    private fun SearchState.only(
        result: SearchResult,
        query: String,
    ) = copy(
        results = listOf(result),
        resultsQuery = query,
        waitsForSearch = false,
        photon = SourceState.Idle,
        pinakes = SourceState.Idle,
        overpass = SourceState.Idle,
        offlineMaps = SourceState.Idle,
        staySpots = SourceState.Idle,
        listsStaySpots = false,
        offlineMissingFactKeys = false,
        offlineOvernightWithoutFacts = emptySet(),
        resultsCategory = null,
        resultsCategoryQuery = "",
        farLeftOut = false,
        resultsViewKnown = false,
        marked = emptyList(),
        markedCentre = null,
        elsewhereLeftOut = false,
        fittedElsewhere = false,
        unknownChargerCount = 0,
        unknownHasMissingPlugPower = false,
        availableFuelGrades = emptyList(),
        activeFuelGrade = null,
        tagFacets = emptyList(),
        pinakesItemCount = 0,
        hiddenTooShortCount = 0,
        hiddenTooShortOsmIds = emptySet(),
        rankedHiddenTooShortCount = 0,
        rankedHiddenTooShortOsmIds = emptySet(),
        markedTooShort = emptyList(),
    )

    private fun currentVehicleSize(): VehicleSize? = VehicleSize.of(vehicleLengthMeters(), vehicleHeightMeters())

    private fun preMarksForRanking(
        marked: List<SearchResult>,
        markedTooShort: List<SearchResult>,
        hidesTooShort: Boolean,
        vehicleSize: VehicleSize?,
    ): List<SearchResult> =
        (markedTooShort + marked)
            .distinctBy { it.place.uri }
            .filter { m -> !hidesTooShort || vehicleSize == null || !m.tooSmallForVehicle(vehicleSize) }

    private class RankedAndReconciled(
        val ranked: RankedFor,
        val reconciled: ReconciledMarks,
        val stableResults: List<SearchResult>,
    )

    private class PublishCandidate(
        val state: SearchState,
        val vehicleSize: VehicleSize?,
        val preferredFuel: String?,
        val marked: List<SearchResult>,
        val markedTooShort: List<SearchResult>,
        val preFuel: SearchRanking.PrecomputedFuelMatches?,
        val preCharger: SearchRanking.PrecomputedChargerMatches?,
        val outcome: RankedAndReconciled,
        val shown: Shown,
        val next: SearchState,
    )

    private fun marksForPublish(
        state: SearchState,
        query: String,
        askCategorySources: Boolean,
    ): Pair<List<SearchResult>, List<SearchResult>> =
        if (askCategorySources && state.resultsQuery.trim() == query.trim()) {
            state.marked to state.markedTooShort
        } else {
            emptyList<SearchResult>() to emptyList()
        }

    private fun publishedState(
        base: SearchState,
        answers: Answers,
        outcome: RankedAndReconciled,
        now: Shown,
        query: String,
        area: SearchArea,
        category: SearchCategory?,
        pinakesOnly: Boolean,
    ): SearchState {
        val ranked = outcome.ranked
        val reconciled = outcome.reconciled
        val next =
            base.copy(
                results = now.results,
                marked = reconciled.marked,
                markedTooShort = reconciled.markedTooShort,
                markedCentre = if (reconciled.marked.isEmpty() && base.markedArea == null) null else base.markedCentre,
                elsewhereLeftOut = ranked.elsewhereLeftOut,
                farLeftOut = ranked.farLeftOut,
                unknownChargerCount = ranked.unknownChargerCount,
                unknownHasMissingPlugPower = ranked.unknownHasMissingPlugPower,
                availableFuelGrades = ranked.availableFuelGrades,
                activeFuelGrade = ranked.activeFuelGrade,
                hiddenTooShortCount = reconciled.hiddenTooShortCount,
                hiddenTooShortOsmIds = reconciled.hiddenTooShortOsmIds,
                rankedHiddenTooShortCount = ranked.hiddenTooShortCount,
                rankedHiddenTooShortOsmIds = ranked.hiddenTooShortOsmIds,
                chargerStatusFailed = answers.chargerStatusFailed,
                resultsCategory = category.takeIf { !pinakesOnly },
                resultsCategoryQuery = query,
                resultsQuery = query,
                photon = answers.photon.state,
                pinakes = answers.pinakes.state,
                overpass = answers.overpassState,
                offlineMaps = answers.offlineState,
                staySpots = answers.staySpotsState,
                offlineMissingFactKeys = answers.offlineMissingFactKeys,
                offlineOvernightWithoutFacts = answers.offlineOvernightWithoutFacts,
                resultsViewKnown = area.view != null,
                nearestOvernightElsewhere = ranked.nearestElsewhere,
            )
        val settledAwaiting =
            if (next.overnightAwaitingAreaAnswer && (next.results.isNotEmpty() || next.sourcesSettled)) {
                next.copy(overnightAwaitingAreaAnswer = false)
            } else {
                next
            }
        val settledFocusUri =
            if (!settledAwaiting.searching && settledAwaiting.overnightView && settledAwaiting.focusedOvernightUri != null &&
                settledAwaiting.listed.none { it.place.uri == settledAwaiting.focusedOvernightUri }
            ) {
                null
            } else {
                settledAwaiting.focusedOvernightUri
            }
        val withFocus = settledAwaiting.copy(focusedOvernightUri = settledFocusUri)
        return withFocus.copy(
            heldOvernightUri = withFocus.reconciledHeldOvernightUri(settledFocusUri),
            tagFacets = activeFacets(answers, withFocus.listedScope),
            pinakesItemCount = activePinakesCount(answers, withFocus.listedScope),
        )
    }

    private fun rankAndReconcile(
        state: SearchState,
        prevResults: List<SearchResult>,
        currentMarked: List<SearchResult>,
        currentMarkedTooShort: List<SearchResult>,
        markedArea: SearchArea?,
        query: String,
        text: String,
        area: SearchArea,
        answers: Answers,
        category: SearchCategory?,
        precomputedFuel: SearchRanking.PrecomputedFuelMatches?,
        precomputedCharger: SearchRanking.PrecomputedChargerMatches?,
        vehicleSize: VehicleSize?,
        pickedScope: Boolean = false,
        cachedRanked: RankedFor? = null,
    ): RankedAndReconciled {
        val hidesTooShort = category?.hidesTooShortForVehicle() == true
        val ranked =
            cachedRanked
                ?: if (pickedScope) {
                    val r =
                        ranked(
                            text,
                            area,
                            answers,
                            state.scope,
                            state.filters,
                            category,
                            state.showUnknownChargers,
                            precomputedFuel,
                            precomputedCharger,
                            vehicleSize,
                        )
                    RankedFor(
                        r.results,
                        false,
                        r.farLeftOut,
                        r.unknownChargerCount,
                        r.unknownHasMissingPlugPower,
                        r.availableFuelGrades,
                        r.activeFuelGrade,
                        r.hiddenTooShortCount,
                        r.hiddenTooShortOsmIds,
                    )
                } else {
                    val preMarks = preMarksForRanking(currentMarked, currentMarkedTooShort, hidesTooShort, vehicleSize)
                    rankedFor(
                        state,
                        query,
                        text,
                        area,
                        answers,
                        preMarks,
                        category,
                        precomputedFuel,
                        precomputedCharger,
                        vehicleSize,
                    )
                }
        val reconciled =
            reconcileMarks(
                currentMarked = currentMarked,
                currentMarkedTooShort = currentMarkedTooShort,
                ranked = ranked,
                area = markedArea,
                scope = state.scope,
                hidesTooShort = hidesTooShort,
                vehicleSize = vehicleSize,
            )
        // Keep the existing List reference when equal so StateFlow coalescing never desyncs shown.results.
        val stableResults = if (ranked.results == prevResults) prevResults else ranked.results
        return RankedAndReconciled(ranked, reconciled, stableResults)
    }

    /** The results [a] give for [text] searched in [area], listed for [scope]. */
    private fun ranked(
        text: String,
        area: SearchArea,
        a: Answers,
        scope: SearchScope,
        filters: SearchFilters,
        category: SearchCategory?,
        showUnknownChargers: Boolean = false,
        precomputedFuel: SearchRanking.PrecomputedFuelMatches? = null,
        precomputedCharger: SearchRanking.PrecomputedChargerMatches? = null,
        vehicle: VehicleSize? = currentVehicleSize(),
    ): SearchRanking.RankedResults {
        val exclude = excludedGeoFilter
        val filtered =
            if (exclude == null) {
                a
            } else {
                a.copy(
                    photon =
                        a.photon.copy(
                            near = a.photon.near.filter { !exclude(it.point) },
                            inView = a.photon.inView.filter { !exclude(it.point) },
                        ),
                    pinakes =
                        a.pinakes.copy(
                            near = a.pinakes.near.filter { p -> !exclude(p.point) },
                            inView = a.pinakes.inView.filter { p -> !exclude(p.point) },
                        ),
                    staySpots = a.staySpots.filter { p -> !exclude(p.point) },
                    overpass = a.overpass.filter { !exclude(it.point) },
                    offline = a.offline.filter { !exclude(it.point) },
                )
            }
        val resolvedFuel =
            precomputedFuel
                ?: if (filtered.fuelCountries.isNotEmpty()) precomputeFuelForAnswers(filtered, filters, area, category) else null
        val resolvedCharger =
            precomputedCharger
                ?: if (filtered.chargerIndex != null) precomputeChargerForAnswers(filtered, filters, area, category) else null
        val rankedResults =
            SearchRanking.rankWithMeta(
                text,
                area,
                mergePhotonAnswers(filtered.photon.inView, filtered.photon.near),
                mergePinakesAnswers(filtered.pinakesInView, filtered.pinakes.near),
                filtered.offline,
                scope,
                filters,
                category = category,
                overpass = filtered.overpass,
                keptFacts = filtered.facts,
                keptHours = filtered.hours,
                keptAskedPlugs = filtered.askedPlugs,
                showUnknownChargers = showUnknownChargers,
                preferredFuel = preferredFuel(),
                fuelCountries = filtered.fuelCountries,
                precomputedFuel = resolvedFuel,
                chargerIndex = filtered.chargerIndex,
                precomputedCharger = resolvedCharger,
                vehicleLengthMeters = vehicle?.lengthMeters,
                vehicleHeightMeters = vehicle?.heightMeters,
                clock = clock(),
            )
        if (!isParkAndRideQuery(text) || rankedResults.results.size <= 1) return rankedResults
        val prioritized =
            rankedResults.results.sortedWith(
                compareBy<SearchResult> { it.inView == false }.thenBy { !isParkAndRideResult(it) },
            )
        return rankedResults.copy(results = prioritized)
    }

    private fun isParkAndRideQuery(text: String): Boolean {
        val norm = normalizeForMatch(text)
        return norm == "park and ride" || norm == "park ride" || norm == "p r"
    }

    private fun isParkAndRideResult(result: SearchResult): Boolean {
        val pr =
            result.place.facts["park_ride"]
                ?.trim()
                ?.lowercase()
        if (pr != null && pr != "no") return true
        val title = result.place.title.lowercase()
        return "p+r" in title || "park & ride" in title || "park and ride" in title || "park+ride" in title
    }

    private class ReconciledMarks(
        val marked: List<SearchResult>,
        val markedTooShort: List<SearchResult>,
        val hiddenTooShortCount: Int,
        val hiddenTooShortOsmIds: Set<OsmId>,
    )

    private fun reconcileMarks(
        currentMarked: List<SearchResult>,
        currentMarkedTooShort: List<SearchResult>,
        ranked: RankedFor,
        area: SearchArea?,
        scope: SearchScope,
        hidesTooShort: Boolean,
        vehicleSize: VehicleSize?,
    ): ReconciledMarks {
        val exclude = excludedGeoFilter
        val visibleCurrentMarked =
            if (exclude == null) currentMarked else currentMarked.filter { m -> m.place.point?.let(exclude) != true }
        val visibleTooShort =
            if (exclude == null) currentMarkedTooShort else currentMarkedTooShort.filter { m -> m.place.point?.let(exclude) != true }
        val rankedUris = ranked.results.map { it.place.uri }.toSet()
        val rankedOsmIds = ranked.results.mapNotNull { it.place.osm }.toSet()
        val allMarks =
            (visibleTooShort + visibleCurrentMarked)
                .distinctBy { it.place.uri }
                .filter { it.place.uri !in rankedUris && (it.place.osm == null || it.place.osm !in rankedOsmIds) }
        val shortMarks =
            if (hidesTooShort && vehicleSize != null) {
                allMarks.filter { it.tooSmallForVehicle(vehicleSize) }
            } else {
                emptyList()
            }
        val shortUris = shortMarks.map { it.place.uri }.toSet()
        val fittingMarked =
            currentMarked.filter { m ->
                m.place.uri !in shortUris && (m.place.osm == null || m.place.osm !in ranked.hiddenTooShortOsmIds)
            }
        val restored =
            currentMarkedTooShort.filter { m ->
                m.place.uri !in shortUris &&
                    m.place.uri !in rankedUris &&
                    (m.place.osm == null || (m.place.osm !in rankedOsmIds && m.place.osm !in ranked.hiddenTooShortOsmIds))
            }
        val nextMarked =
            if (restored.isNotEmpty() && area != null) {
                markedRows(fittingMarked, restored, area, ranked.results)
            } else {
                fittingMarked
            }
        val extraShort = shortMarks.filter { it.place.osm == null || it.place.osm !in ranked.hiddenTooShortOsmIds }
        val combinedOsmIds = ranked.hiddenTooShortOsmIds + extraShort.mapNotNull { it.place.osm }
        val combinedCount =
            if (scope == SearchScope.Everywhere) {
                ranked.hiddenTooShortCount
            } else {
                ranked.hiddenTooShortCount + extraShort.size
            }
        return ReconciledMarks(
            marked = nextMarked,
            markedTooShort = shortMarks,
            hiddenTooShortCount = combinedCount,
            hiddenTooShortOsmIds = combinedOsmIds,
        )
    }

    private class RankedFor(
        val results: List<SearchResult>,
        val elsewhereLeftOut: Boolean,
        val farLeftOut: Boolean,
        val unknownChargerCount: Int,
        val unknownHasMissingPlugPower: Boolean = false,
        val availableFuelGrades: List<FuelGrade> = emptyList(),
        val activeFuelGrade: FuelGrade? = null,
        val hiddenTooShortCount: Int = 0,
        val hiddenTooShortOsmIds: Set<OsmId> = emptySet(),
        val nearestElsewhere: SearchResult? = null,
    )

    private data class FuelCandidateKey(
        val candidate: to.pubky.maps.fuel.OsmFuelCandidate,
        val fuelTagSignature: String,
        val addrCountry: String,
    )

    private data class FuelPrecomputeKey(
        val countries: Map<String, LoadedFuelCountry>,
        val typeFilter: SearchTypeFilter?,
        val candidates: List<FuelCandidateKey>,
        val category: SearchCategory?,
    )

    private data class ChargerPrecomputeKey(
        val index: ChargerStatusIndex,
        val typeFilter: SearchTypeFilter?,
        val candidates: List<OsmChargerCandidate>,
        val appendUnmatched: Boolean,
        val view: GeoBox?,
    )

    private fun chargerCandidatesForAnswers(
        a: Answers,
        filters: SearchFilters,
    ): List<OsmChargerCandidate> {
        val photon = mergePhotonAnswers(a.photon.inView, a.photon.near)
        val pinakes = mergePinakesAnswers(a.pinakes.inView, a.pinakes.near)
        val byType = if (filters.type == SearchTypeFilter.Places) pinakes.filter { it.event == null } else pinakes
        val combinedOffline = if (a.overpass.isEmpty()) a.offline else a.overpass + a.offline
        return SearchRanking
            .merge(photon, byType, combinedOffline)
            .map { it.withFacts(a.facts, a.hours, a.askedPlugs) }
            .mapNotNull { row ->
                val point = row.place.point ?: return@mapNotNull null
                if (!row.isChargingStation && row.place.source != PlaceSource.ChargerStatus) return@mapNotNull null
                OsmChargerCandidate(
                    key = row.place.uri,
                    point = point,
                    name = row.place.name,
                    operator = row.place.facts["operator"] ?: row.osmDetails?.operator,
                    brand = row.place.facts["brand"],
                )
            }
    }

    private fun precomputeChargerForAnswers(
        a: Answers,
        filters: SearchFilters,
        area: SearchArea,
        category: SearchCategory?,
    ): SearchRanking.PrecomputedChargerMatches? {
        val index = a.chargerIndex ?: return null
        val photon = mergePhotonAnswers(a.photon.inView, a.photon.near)
        val pinakes = mergePinakesAnswers(a.pinakes.inView, a.pinakes.near)
        val byType = if (filters.type == SearchTypeFilter.Places) pinakes.filter { it.event == null } else pinakes
        val combinedOffline = if (a.overpass.isEmpty()) a.offline else a.overpass + a.offline
        val rows = SearchRanking.merge(photon, byType, combinedOffline).map { it.withFacts(a.facts, a.hours, a.askedPlugs) }
        val isChargingCategory = category?.tags?.any { it.key == "amenity" && it.value == "charging_station" } == true
        val appendUnmatched = isChargingCategory && category.requiredFacts.isEmpty()
        val pre = SearchRanking.precomputeChargerMatches(rows, index, area.view, appendUnmatched)
        if (pre != null && (pre.matchedByOsmKey.isNotEmpty() || pre.unmatchedChargerRows.isNotEmpty() || pre.stationsExamined > 0)) {
            onChargerMatch(pre.stationsExamined)
        }
        return pre
    }

    private fun fuelCandidatesForAnswers(
        a: Answers,
        filters: SearchFilters,
    ): List<FuelCandidateKey> {
        val photon = mergePhotonAnswers(a.photon.inView, a.photon.near)
        val pinakes = mergePinakesAnswers(a.pinakes.inView, a.pinakes.near)
        val byType = if (filters.type == SearchTypeFilter.Places) pinakes.filter { it.event == null } else pinakes
        val combinedOffline = if (a.overpass.isEmpty()) a.offline else a.overpass + a.offline
        return SearchRanking
            .merge(photon, byType, combinedOffline)
            .map { it.withFacts(a.facts, a.hours, a.askedPlugs) }
            .mapNotNull { row ->
                val point = row.place.point ?: return@mapNotNull null
                if (!row.isFuelStation) return@mapNotNull null
                FuelCandidateKey(
                    candidate =
                        to.pubky.maps.fuel.OsmFuelCandidate(
                            key = row.place.uri,
                            point = point,
                            name = row.place.name,
                            brand = row.place.facts["brand"],
                            operator = row.place.facts["operator"],
                        ),
                    fuelTagSignature =
                        to.pubky.maps.fuel
                            .fuelTagSignature(row.place.facts),
                    addrCountry =
                        to.pubky.maps.fuel
                            .explicitFuelCountryCode(row.place.facts)
                            .orEmpty(),
                )
            }
    }

    private fun precomputeFuelForAnswers(
        a: Answers,
        filters: SearchFilters,
        area: SearchArea,
        category: SearchCategory?,
    ): SearchRanking.PrecomputedFuelMatches? {
        if (a.fuelCountries.isEmpty()) return null
        val photon = mergePhotonAnswers(a.photon.inView, a.photon.near)
        val pinakes = mergePinakesAnswers(a.pinakes.inView, a.pinakes.near)
        val byType = if (filters.type == SearchTypeFilter.Places) pinakes.filter { it.event == null } else pinakes
        val combinedOffline = if (a.overpass.isEmpty()) a.offline else a.overpass + a.offline
        val rows = SearchRanking.merge(photon, byType, combinedOffline).map { it.withFacts(a.facts, a.hours, a.askedPlugs) }
        val pre = SearchRanking.precomputeFuelMatches(rows, a.fuelCountries, area, category)
        if (pre != null && (pre.matchedByOsmKey.isNotEmpty() || pre.unmatchedFuelRows.isNotEmpty() || pre.stationsExamined > 0)) {
            onFuelMatch(pre.stationsExamined)
        }
        return pre
    }

    private fun rankedFor(
        s: SearchState,
        query: String,
        text: String,
        area: SearchArea,
        a: Answers,
        marked: List<SearchResult>,
        category: SearchCategory?,
        precomputedFuel: SearchRanking.PrecomputedFuelMatches? = null,
        precomputedCharger: SearchRanking.PrecomputedChargerMatches? = null,
        vehicle: VehicleSize? = currentVehicleSize(),
    ): RankedFor {
        val fuelMatch = precomputedFuel ?: precomputeFuelForAnswers(a, s.filters, area, category)
        val chargerMatch = precomputedCharger ?: precomputeChargerForAnswers(a, s.filters, area, category)
        val byDefault =
            !s.asksPinakesOnly(searchQueryText(query)) && s.scope == SearchScope.AreaFirst && !s.fittedElsewhere &&
                (s.searchedThisArea || listsAreaByDefault(query, area.view != null, s.scopePickedFor, category))
        if (!byDefault) {
            val res =
                ranked(
                    text,
                    area,
                    a,
                    s.scope,
                    s.filters,
                    category,
                    s.showUnknownChargers,
                    fuelMatch,
                    chargerMatch,
                    vehicle,
                )
            return RankedFor(
                res.results,
                false,
                res.farLeftOut,
                res.unknownChargerCount,
                res.unknownHasMissingPlugPower,
                res.availableFuelGrades,
                res.activeFuelGrade,
                res.hiddenTooShortCount,
                res.hiddenTooShortOsmIds,
            )
        }
        val both =
            ranked(
                text,
                area,
                a,
                SearchScope.AreaFirst,
                s.filters,
                category,
                s.showUnknownChargers,
                fuelMatch,
                chargerMatch,
                vehicle,
            )
        val inArea =
            ranked(
                text,
                area,
                a,
                SearchScope.ThisArea,
                s.filters,
                category,
                s.showUnknownChargers,
                fuelMatch,
                chargerMatch,
                vehicle,
            )
        // The rows "Search this area" keeps of the area before are no place in this one; ignore
        // untagged tile badges once an EV plug/power filter is active, or when Overpass already hid them.
        val survivingMarked = marked.filter { m -> m.place.osm == null || m.place.osm !in inArea.hiddenTooShortOsmIds }
        if (!s.searchedThisArea &&
            inArea.matchingCount == 0 &&
            (s.filters.hasChargerFilter || s.filters.hasOvernightFilter || survivingMarked.none { it.liesIn(area) })
        ) {
            return RankedFor(
                both.results,
                false,
                both.farLeftOut,
                both.unknownChargerCount,
                both.unknownHasMissingPlugPower,
                both.availableFuelGrades,
                both.activeFuelGrade,
                maxOf(inArea.hiddenTooShortCount, both.hiddenTooShortCount),
                inArea.hiddenTooShortOsmIds + both.hiddenTooShortOsmIds,
            )
        }
        val nearestElsewhere =
            if (inArea.matchingCount == 0 && s.overnightView) {
                nearestElsewhereResult(both.results, area)
            } else {
                null
            }
        return RankedFor(
            inArea.results,
            both.results.any { it.inView == false },
            inArea.farLeftOut || both.farLeftOut,
            inArea.unknownChargerCount,
            inArea.unknownHasMissingPlugPower,
            inArea.availableFuelGrades,
            inArea.activeFuelGrade,
            inArea.hiddenTooShortCount,
            inArea.hiddenTooShortOsmIds,
            nearestElsewhere,
        )
    }

    private fun nearestElsewhereResult(
        bothResults: List<SearchResult>,
        area: SearchArea,
    ): SearchResult? =
        bothResults
            .asSequence()
            .filter { it.inView == false && it.place.point != null }
            .minByOrNull { distanceMeters(area.centre, checkNotNull(it.place.point)) }

    /**
     * The kind of place [text] asks for in [area] (its country's languages, then English); null for
     * a search for events. [run] and [searchThisArea] decide it the same way.
     */
    private fun categoryAskedFor(
        text: String,
        area: SearchArea,
        filters: SearchFilters,
    ): SearchCategory? {
        val tagSearch = parseTagSearch(text)
        if (isEventSearch(text) || tagSearch?.eventsOnly == true || filters.type == SearchTypeFilter.Events) return null
        val categoryText = tagSearch?.text ?: if (tagSearch == null) text else ""
        return searchCategoryIfLoaded(categoryText, languagesFor(area))
    }

    /** Asks both sources; the list updates as each answers. */
    private suspend fun run(
        text: String,
        area: SearchArea,
        typing: Boolean,
        keepUserMoved: Boolean = false,
    ) {
        // What the search shown before asked no longer adds to the results.
        dropStaySpotAsk()
        plusCodeNearTown(text)?.let { return placeNearTown(it, area, typing) }
        CategoryPresets.ensureLoaded(io)
        CountryLanguages.ensureLoaded(io)
        val current = state.value
        val query = current.query
        val filters = current.filters
        // Events, Pubky `#tag` searches and active tag/event filter chips ask Pinakes alone,
        // while keeping any category extracted from the non-tag query words for rule/length filtering.
        val pinakesOnly = current.asksPinakesOnly(text)
        val category = categoryAskedFor(text, area, filters)
        val askCategorySources = !pinakesOnly && category != null
        if ((askCategorySources && category.isOvernightCategory()) || filters.overnight.openNow) {
            ensureTimeZonesLoaded()
        }
        val isChargingCategory = askCategorySources && category.tags.any { it.key == "amenity" && it.value == "charging_station" }
        val nextFilters =
            when {
                isChargingCategory && !plugFilterTouched && filters.chargerPlug == null -> {
                    defaultChargerPlug()?.let { filters.copy(chargerPlug = it) } ?: filters
                }

                !pinakesOnly && !isChargingCategory && !plugFilterTouched && filters.chargerPlug != null -> {
                    filters.copy(chargerPlug = null)
                }

                else -> {
                    filters
                }
            }
        if (askCategorySources) search.resetOverpassErrors()
        val viewState = if (area.viewToAsk != null) SourceState.Loading else SourceState.Idle
        val photonAnswers =
            SourceAnswers<PhotonPlace>(
                nearState = if (pinakesOnly) SourceState.Idle else SourceState.Loading,
                inViewState = if (pinakesOnly) SourceState.Idle else viewState,
            )
        val overpassState = if (askCategorySources) SourceState.Loading else SourceState.Idle
        val offlineState = if (askCategorySources && offline != null) SourceState.Loading else SourceState.Idle
        // Overnight: the spots in view people logged stays on, unless a filter is on that leaves them all out;
        // then they are asked once it comes off.
        val staySpotView = area.viewToAsk?.takeIf { staySpots != null && askCategorySources && category.isOvernightCategory() }
        val asksStaySpots = staySpotView != null && nextFilters.overnight.canListStaySpot
        val staySpotsState = if (asksStaySpots) SourceState.Loading else SourceState.Idle
        val answers =
            MutableStateFlow(
                Answers(
                    photonAnswers,
                    SourceAnswers<PinakesPlace>(inViewState = viewState),
                    overpassState = overpassState,
                    offlineState = offlineState,
                    staySpotsState = staySpotsState,
                ),
            )
        // Only if the text is still the same: a search cancelled in between must not leave a spinner.
        // From here the results answer the map as it is now, until the user moves it.
        _state.update {
            if (it.stillFor(query)) {
                it.copy(
                    photon = if (pinakesOnly) SourceState.Idle else SourceState.Loading,
                    pinakes = SourceState.Loading,
                    overpass = overpassState,
                    offlineMaps = offlineState,
                    staySpots = staySpotsState,
                    listsStaySpots = staySpotView != null,
                    filters = nextFilters,
                    offlineMissingFactKeys = false,
                    offlineOvernightWithoutFacts = emptySet(),
                    chargerStatusFailed = false,
                    mapMovedSinceAsked = if (keepUserMoved) it.mapMovedSinceAsked else false,
                    scopePickedFor = null,
                    marked = if (!askCategorySources) emptyList() else it.marked,
                    markedArea = if (!askCategorySources || (keepUserMoved && it.mapMovedSinceAsked)) null else area,
                    markedCentre =
                        when {
                            !askCategorySources -> null
                            keepUserMoved && it.mapMovedSinceAsked -> it.markedCentre
                            else -> area.centre
                        },
                    marksRead = false,
                    markedTooShort = if (!askCategorySources || it.resultsQuery.trim() != query.trim()) emptyList() else it.markedTooShort,
                    fittedElsewhere = false,
                )
            } else {
                it
            }
        }

        val publishMutex = Mutex()
        var lastFuelKey: FuelPrecomputeKey? = null
        var lastPreFuel: SearchRanking.PrecomputedFuelMatches? = null
        var lastChargerKey: ChargerPrecomputeKey? = null
        var lastPreCharger: SearchRanking.PrecomputedChargerMatches? = null
        val isFuelSearch = !pinakesOnly && category?.tags?.any { it.key == "amenity" && it.value == "fuel" } == true
        val isChargingSearch = !pinakesOnly && category?.tags?.any { it.key == "amenity" && it.value == "charging_station" } == true

        fun precomputeFuelIfNeeded(
            a: Answers,
            filters: SearchFilters,
        ): SearchRanking.PrecomputedFuelMatches? {
            val cands = if (a.fuelCountries.isEmpty()) emptyList() else fuelCandidatesForAnswers(a, filters)
            val waitingForInitialOverpass =
                isFuelSearch && a.overpassState == SourceState.Loading && cands.isEmpty()
            val key =
                if (a.fuelCountries.isEmpty() || waitingForInitialOverpass) {
                    null
                } else {
                    FuelPrecomputeKey(a.fuelCountries, filters.type, cands, category)
                }
            return when {
                a.fuelCountries.isEmpty() -> {
                    null
                }

                waitingForInitialOverpass -> {
                    SearchRanking.PrecomputedFuelMatches.EMPTY
                }

                key == lastFuelKey -> {
                    lastPreFuel
                }

                else -> {
                    precomputeFuelForAnswers(a, filters, area, category).also {
                        lastFuelKey = key
                        lastPreFuel = it
                    }
                }
            }
        }

        fun precomputeChargerIfNeeded(
            a: Answers,
            filters: SearchFilters,
        ): SearchRanking.PrecomputedChargerMatches? {
            val index = a.chargerIndex ?: return null
            if (isChargingSearch && a.overpassState == SourceState.Loading &&
                chargerCandidatesForAnswers(a, filters).isEmpty()
            ) {
                return SearchRanking.PrecomputedChargerMatches.EMPTY
            }
            val chargerCands = chargerCandidatesForAnswers(a, filters)
            val appendUnmatchedChargers = isChargingSearch && category.requiredFacts.isEmpty()
            val chargerKey =
                ChargerPrecomputeKey(
                    index,
                    filters.type,
                    chargerCands,
                    appendUnmatchedChargers,
                    area.view,
                )
            return if (chargerKey == lastChargerKey) {
                lastPreCharger
            } else {
                precomputeChargerForAnswers(a, filters, area, category).also {
                    lastChargerKey = chargerKey
                    lastPreCharger = it
                }
            }
        }

        fun syncShown(candidateShown: Shown): Shown {
            val liveResults = _state.value.results
            return if (candidateShown.results !== liveResults && candidateShown.results == liveResults) {
                candidateShown.copy(results = liveResults)
            } else {
                candidateShown
            }
        }

        suspend fun publish(a: Answers) {
            publishMutex.withLock {
                val hidesTooShort = category?.hidesTooShortForVehicle() == true
                val tracksPreferredFuel =
                    category?.tags?.any { it.key == "amenity" && it.value == "fuel" } == true ||
                        a.fuelCountries.isNotEmpty()

                fun buildCandidate(
                    base: SearchState,
                    vehicleSize: VehicleSize?,
                    prefFuel: String?,
                    baseMarked: List<SearchResult>,
                    baseMarkedTooShort: List<SearchResult>,
                    prev: PublishCandidate?,
                ): PublishCandidate {
                    val samePrecomputeType = prev != null && base.filters.type == prev.state.filters.type
                    val preFuel = if (samePrecomputeType) prev.preFuel else precomputeFuelIfNeeded(a, base.filters)
                    val preCharger =
                        if (samePrecomputeType) prev.preCharger else precomputeChargerIfNeeded(a, base.filters)
                    val cachedRanked =
                        if (prev != null &&
                            base.filters == prev.state.filters &&
                            base.scope == prev.state.scope &&
                            base.showUnknownChargers == prev.state.showUnknownChargers &&
                            base.fittedElsewhere == prev.state.fittedElsewhere &&
                            base.searchedThisArea == prev.state.searchedThisArea &&
                            base.overnightView == prev.state.overnightView &&
                            base.scopePickedFor == prev.state.scopePickedFor &&
                            baseMarked == prev.marked &&
                            baseMarkedTooShort == prev.markedTooShort &&
                            vehicleSize == prev.vehicleSize &&
                            prefFuel == prev.preferredFuel
                        ) {
                            prev.outcome.ranked
                        } else {
                            null
                        }
                    val outcome =
                        rankAndReconcile(
                            state = base,
                            prevResults = base.results,
                            currentMarked = baseMarked,
                            currentMarkedTooShort = baseMarkedTooShort,
                            markedArea = base.markedArea ?: area,
                            query = query,
                            text = text,
                            area = area,
                            answers = a,
                            category = category,
                            precomputedFuel = preFuel,
                            precomputedCharger = preCharger,
                            vehicleSize = vehicleSize,
                            cachedRanked = cachedRanked,
                        )
                    val now = Shown(text, area, a, outcome.stableResults, category, preFuel, preCharger)
                    val next = publishedState(base, a, outcome, now, query, area, category, pinakesOnly)
                    return PublishCandidate(
                        state = base,
                        vehicleSize = vehicleSize,
                        preferredFuel = prefFuel,
                        marked = baseMarked,
                        markedTooShort = baseMarkedTooShort,
                        preFuel = preFuel,
                        preCharger = preCharger,
                        outcome = outcome,
                        shown = now,
                        next = next,
                    )
                }

                var lastCandidate: PublishCandidate? = null
                var committed = false

                for (attempt in 0 until MAX_PUBLISH_ATTEMPTS) {
                    val snapshotState = state.value
                    if (!snapshotState.stillFor(query)) return@withLock
                    val snapshotSize = if (hidesTooShort) currentVehicleSize() else null
                    val snapshotPreferredFuel = if (tracksPreferredFuel) preferredFuel() else null
                    val (snapshotMarked, snapshotMarkedTooShort) = marksForPublish(snapshotState, query, askCategorySources)
                    val prev = lastCandidate
                    val candidate =
                        withContext(io) {
                            buildCandidate(
                                snapshotState,
                                snapshotSize,
                                snapshotPreferredFuel,
                                snapshotMarked,
                                snapshotMarkedTooShort,
                                prev,
                            )
                        }
                    lastCandidate = candidate
                    if (hidesTooShort && currentVehicleSize() != snapshotSize) continue
                    if (tracksPreferredFuel && preferredFuel() != snapshotPreferredFuel) continue
                    if (_state.value !== snapshotState) continue
                    if (_state.compareAndSet(snapshotState, candidate.next)) {
                        shown = syncShown(candidate.shown)
                        committed = true
                        break
                    }
                }

                if (!committed) {
                    var listed: Shown? = null
                    _state.update {
                        if (!it.stillFor(query)) {
                            listed = null
                            return@update it
                        }
                        val currentSize = if (hidesTooShort) currentVehicleSize() else null
                        val currentPreferredFuel = if (tracksPreferredFuel) preferredFuel() else null
                        val (baseMarked, baseMarkedTooShort) = marksForPublish(it, query, askCategorySources)
                        val candidate =
                            buildCandidate(
                                it,
                                currentSize,
                                currentPreferredFuel,
                                baseMarked,
                                baseMarkedTooShort,
                                lastCandidate,
                            )
                        listed = candidate.shown
                        candidate.next
                    }
                    val committedShown = listed ?: return@withLock
                    shown = syncShown(committedShown)
                }
                val allOnlineDown =
                    a.photon.state == SourceState.Unreachable &&
                        a.pinakes.state == SourceState.Unreachable &&
                        (a.overpassState == SourceState.Unreachable || a.overpassState == SourceState.Idle)
                val anyAnswered =
                    a.photon.state == SourceState.Answered ||
                        a.pinakes.state == SourceState.Answered ||
                        a.overpassState == SourceState.Answered
                when {
                    allOnlineDown -> {
                        health?.failed(ServicePart.Search)
                    }

                    anyAnswered -> {
                        health?.recovered(ServicePart.Search)
                    }

                    else -> {}
                }
            }
        }
        if (staySpotView != null && !asksStaySpots) {
            laterStaySpots = {
                // Searching from the tap on: the chip's empty list must not say "nothing found" first.
                answers.update { it.copy(staySpotsState = SourceState.Loading) }
                _state.update { if (it.stillFor(query)) it.copy(staySpots = SourceState.Loading) else it }
                staySpotsJob =
                    scope.launch {
                        val (spots, read) = readStaySpots(staySpotView)
                        publish(answers.updateAndGet { it.copy(staySpots = spots, staySpotsState = read) })
                    }
            }
            // A filter taken off while this search started.
            if (state.value.filters.overnight.canListStaySpot) askLaterStaySpots()
        }
        searchBoth(
            text,
            area,
            nextFilters,
            category,
            answers,
            ::publish,
            askPhoton = !pinakesOnly,
            askCategorySources = askCategorySources,
            staySpotView = staySpotView.takeIf { asksStaySpots },
        )
    }

    /**
     * A short plus code with its town ([PlusCodeNearTown]): only the town is asked, of Photon, or of the
     * offline maps when Photon cannot be reached (the code stays on the phone, and Pinakes lists no
     * towns); the code is placed near the town found ([townPoint]) and is the only result, as a plain
     * plus code is. With no town found the list is empty and its line says why (`statusLine`).
     * While the town is being typed ([typing]) only a place named exactly as it is counts, and with
     * none the list stays empty with no line until Search: `Lug` of `Lugano` must not show a pin in Lugo.
     */
    private suspend fun placeNearTown(
        near: PlusCodeNearTown,
        area: SearchArea,
        typing: Boolean,
    ) {
        val query = state.value.query
        _state.update {
            if (it.stillFor(query)) {
                it.copy(
                    photon = SourceState.Loading,
                    pinakes = SourceState.Idle,
                    offlineMaps = SourceState.Idle,
                    staySpots = SourceState.Idle,
                    listsStaySpots = false,
                    mapMovedSinceAsked = false,
                )
            } else {
                it
            }
        }
        val answer = search.photon(near.town, area)
        // Photon is the only server this search asks (Pinakes lists no towns), so it alone being
        // unreachable is search offline, as both sources unreachable is for a text ([run]).
        when (answer) {
            is SourceAnswer.Answered -> health?.recovered(ServicePart.Search)
            is SourceAnswer.Unreachable -> health?.failed(ServicePart.Search)
        }
        val places = if (answer is SourceAnswer.Unreachable) searchOffline(near.town, area) else null
        val named = if (typing) near.town.substringBefore(',').trim() else null
        val point = townPoint(answer.valueOrEmpty(), places.orEmpty(), named)?.let(near::placedNear)
        if (point != null && state.value.stillFor(query)) {
            placedWithoutPhoton = query.takeIf { answer is SourceAnswer.Unreachable }
        }
        _state.update {
            when {
                !it.stillFor(query) -> {
                    it
                }

                point != null -> {
                    it.only(coordinateResult(point), query)
                }

                // Typed so far, the town may be the start of another: held, as a point being typed is,
                // and Search says why it shows no point.
                typing -> {
                    it.cleared()
                }

                else -> {
                    it.copy(
                        results = emptyList(),
                        resultsQuery = query,
                        photon = answer.state(),
                        pinakes = SourceState.Idle,
                        offlineMaps = if (places != null) SourceState.Answered else SourceState.Idle,
                        resultsViewKnown = false,
                        marked = emptyList(),
                        markedCentre = null,
                        elsewhereLeftOut = false,
                        fittedElsewhere = false,
                    )
                }
            }
        }
    }

    private suspend fun searchBoth(
        text: String,
        area: SearchArea,
        filters: SearchFilters,
        category: SearchCategory?,
        answers: MutableStateFlow<Answers>,
        publish: suspend (Answers) -> Unit,
        askPhoton: Boolean,
        askCategorySources: Boolean,
        staySpotView: GeoBox?,
    ) {
        val view = area.viewToAsk
        val isFuelSearch = category?.tags?.any { it.key == "amenity" && it.value == "fuel" } == true
        val fuelLoadMutex = Mutex()
        val requestedFuelCountries = mutableSetOf<String>()

        suspend fun loadFuelCountries(countries: List<String>) {
            if (fuelPrices == null) return
            val fresh =
                fuelLoadMutex.withLock {
                    countries.filter { requestedFuelCountries.add(it) }
                }
            if (fresh.isEmpty()) return
            val loaded = fuelPrices.loadCountries(fresh)
            if (loaded.countries.isEmpty()) return
            publish(
                answers.updateAndGet {
                    it.copy(
                        fuelCountries = it.fuelCountries + loaded.countries,
                    )
                },
            )
        }
        coroutineScope {
            if (fuelPrices != null && askPhoton && isFuelSearch) {
                launch {
                    loadFuelCountries(fuelPrices.countriesForArea(area))
                }
            }
            val isChargingCategory =
                askCategorySources && category?.tags?.any { it.key == "amenity" && it.value == "charging_station" } == true
            if (isChargingCategory && chargerStatus != null) {
                launch {
                    val res = chargerStatus.loadIndexForArea(area)
                    if (res.index != null || res.failed) {
                        publish(answers.updateAndGet { it.copy(chargerIndex = res.index, chargerStatusFailed = res.failed) })
                    }
                }
            }
            val offlineCategoryJob =
                if (askCategorySources && category != null && offline != null) {
                    launch {
                        val places = searchOfflineCategory(category, area)
                        if (places != null) {
                            val missingFactKeys =
                                places.isEmpty() &&
                                    category.requiredFacts.isNotEmpty() &&
                                    hasOfflineFactKeys(category.requiredFacts.keys, area) == false
                            val kept = if (places.isNotEmpty()) keptDetails(places.map { it.osm }) else KeptData()
                            publish(
                                answers.updateAndGet {
                                    it.copy(
                                        offline = if (places.isNotEmpty()) mergeOfflinePlaces(it.offline, places) else it.offline,
                                        offlineState = SourceState.Answered,
                                        offlineMissingFactKeys = it.offlineMissingFactKeys || missingFactKeys,
                                        hours = it.hours + kept.hours,
                                        facts = it.facts + kept.facts,
                                        askedPlugs = it.askedPlugs + kept.askedPlugs,
                                    )
                                },
                            )
                            // After the places are shown: which overnight filters these maps cannot answer, for the
                            // empty list's line once a chip leaves nothing (the chips re-filter without asking again).
                            if (category.isOvernightCategory()) {
                                val overnightWithoutFacts = offline.overnightFiltersWithoutFacts(area)
                                if (overnightWithoutFacts.isNotEmpty()) {
                                    publish(answers.updateAndGet { it.copy(offlineOvernightWithoutFacts = overnightWithoutFacts) })
                                }
                            }
                        } else {
                            publish(
                                answers.updateAndGet {
                                    it.copy(
                                        offlineState =
                                            if (it.offlineState == SourceState.Answered) {
                                                SourceState.Answered
                                            } else {
                                                SourceState.Idle
                                            },
                                    )
                                },
                            )
                        }
                    }
                } else {
                    null
                }
            if (askPhoton) {
                launch {
                    val answer = search.photon(text, area)
                    // Asked before Photon's failure shows, so the list goes straight to the offline places.
                    // Even for a category word, text search still runs so places named after the word are listed too.
                    val places =
                        if (answer is SourceAnswer.Unreachable) {
                            offlineCategoryJob?.join()
                            searchOffline(text, area)
                        } else {
                            null
                        }
                    // Read before the rows show, so a row does not grow a line under the finger.
                    val kept = keptDetails(answer.valueOrEmpty().map { it.osm } + places.orEmpty().map { it.osm })
                    publish(
                        answers.updateAndGet {
                            val mergedOffline =
                                if (places != null) {
                                    mergeOfflinePlaces(it.offline, places)
                                } else {
                                    it.offline
                                }
                            it.copy(
                                photon = it.photon.copy(near = answer.valueOrEmpty(), nearState = answer.state()),
                                offline = mergedOffline,
                                offlineState = if (places != null) SourceState.Answered else it.offlineState,
                                hours = it.hours + kept.hours,
                                facts = it.facts + kept.facts,
                                askedPlugs = it.askedPlugs + kept.askedPlugs,
                            )
                        },
                    )
                    if (fuelPrices != null && !isFuelSearch) {
                        val fuelPoints =
                            answer
                                .valueOrEmpty()
                                .filter { it.osmKey == "amenity" && "fuel" in it.osmValue.osmTagValues() }
                                .map { it.point } +
                                places
                                    .orEmpty()
                                    .filter { it.key == "amenity" && "fuel" in it.value.osmTagValues() }
                                    .map { it.point }
                        if (fuelPoints.isNotEmpty()) {
                            loadFuelCountries(fuelPrices.countriesForPoints(fuelPoints))
                        }
                    }
                }
            }
            if (askCategorySources && category != null) {
                launch {
                    val answer = search.overpassCategory(category, area)
                    val places = answer.valueOrEmpty()
                    val kept = keptDetails(places.map { it.osm })
                    publish(
                        answers.updateAndGet {
                            it.copy(
                                overpass = places,
                                overpassState = answer.state(),
                                hours = it.hours + kept.hours,
                                facts = it.facts + kept.facts,
                                askedPlugs = it.askedPlugs + kept.askedPlugs,
                            )
                        },
                    )
                }
            }
            launch {
                val answer = search.pinakes(text, area, viewer(), filters = filters)
                val items = answer.pinakesItems()
                val facets = answer.pinakesFacets()
                val kept = keptDetails(items.map { it.osm })
                publish(
                    answers.updateAndGet {
                        it.copy(
                            pinakes = it.pinakes.copy(near = items, nearFacets = facets, nearState = answer.state()),
                            hours = it.hours + kept.hours,
                            facts = it.facts + kept.facts,
                            askedPlugs = it.askedPlugs + kept.askedPlugs,
                        )
                    },
                )
            }
            if (view == null) return@coroutineScope
            // The map in view, asked beside the near answers and shown as each comes: a slow view
            // request holds back nothing.
            if (askPhoton) {
                launch {
                    val answer = search.photon(text, area, within = view)
                    val kept = keptDetails(answer.valueOrEmpty().map { it.osm })
                    publish(
                        answers.updateAndGet {
                            it.copy(
                                photon = it.photon.copy(inView = answer.valueOrEmpty(), inViewState = answer.state()),
                                hours = it.hours + kept.hours,
                                facts = it.facts + kept.facts,
                                askedPlugs = it.askedPlugs + kept.askedPlugs,
                            )
                        },
                    )
                    if (fuelPrices != null && !isFuelSearch) {
                        val fuelPoints =
                            answer
                                .valueOrEmpty()
                                .filter { it.osmKey == "amenity" && "fuel" in it.osmValue.osmTagValues() }
                                .map { it.point }
                        if (fuelPoints.isNotEmpty()) {
                            loadFuelCountries(fuelPrices.countriesForPoints(fuelPoints))
                        }
                    }
                }
            }
            launch {
                // Overnight: the spots in view people logged stays on, asked beside Pinakes' cards and
                // added once those are shown, so a slow Nexus holds back none of them.
                val stays = staySpotView?.let { box -> async { readStaySpots(box) } }
                val answer = search.pinakes(text, area, viewer(), within = view, filters = filters)
                val items = answer.pinakesItems()
                val facets = answer.pinakesFacets()
                val kept = keptDetails(items.map { it.osm })
                publish(
                    answers.updateAndGet {
                        it.copy(
                            pinakes = it.pinakes.copy(inView = items, inViewFacets = facets, inViewState = answer.state()),
                            hours = it.hours + kept.hours,
                            facts = it.facts + kept.facts,
                            askedPlugs = it.askedPlugs + kept.askedPlugs,
                        )
                    },
                )
                if (stays != null) {
                    val (spots, read) = stays.await()
                    publish(answers.updateAndGet { it.copy(staySpots = spots, staySpotsState = read) })
                }
            }
        }
        val settled = state.value
        val dropCheapest = settled.filters.cheapestFuel && settled.availableFuelGrades.isEmpty()
        val dropFuelGrade = settled.filters.fuelGrade != null && settled.filters.fuelGrade !in settled.availableFuelGrades
        if (dropCheapest || dropFuelGrade) {
            updateLocalView(
                nextScope = settled.scope,
                nextFilters =
                    settled.filters.copy(
                        cheapestFuel = if (dropCheapest) false else settled.filters.cheapestFuel,
                        fuelGrade = if (dropFuelGrade) null else settled.filters.fuelGrade,
                    ),
                pickedScope = false,
                nextShowUnknown = settled.showUnknownChargers,
                preserveFitted = true,
            )
        }
    }

    /** The offline maps' places of [category]; null when there are none to search or they cannot be read. */
    private suspend fun searchOfflineCategory(
        category: SearchCategory,
        area: SearchArea,
    ): List<OfflinePlace>? =
        try {
            offline?.searchCategoryByRules(category, area)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    /** Whether offline maps hold any row for [keys]; false when they exist but lack all of [keys]. */
    private suspend fun hasOfflineFactKeys(
        keys: Set<String>,
        area: SearchArea,
    ): Boolean? =
        try {
            offline?.hasFactKeys(keys, area)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    /** The offline maps' places for [text]; null when there are none to search or they cannot be read. */
    private suspend fun searchOffline(
        text: String,
        area: SearchArea,
    ): List<OfflinePlace>? =
        try {
            offline?.search(text, area)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    /** The opening hours and OSM tags the offline areas keep for [elements]; empty when they cannot be read. */
    private suspend fun keptDetails(elements: List<OsmId?>): KeptData = hours.readDetails(elements)

    /** Results shown, and what they were ranked from. */
    private data class Shown(
        val text: String,
        val area: SearchArea,
        val answers: Answers,
        val results: List<SearchResult>,
        val category: SearchCategory? = null,
        val precomputedFuel: SearchRanking.PrecomputedFuelMatches? = null,
        val precomputedCharger: SearchRanking.PrecomputedChargerMatches? = null,
    )

    private class HiddenOverture(
        val ovId: String,
        val shown: Shown,
        val state: SearchState,
    )

    private data class Answers(
        val photon: SourceAnswers<PhotonPlace>,
        val pinakes: SourceAnswers<PinakesPlace>,
        val overpass: List<OfflinePlace> = emptyList(),
        val overpassState: SourceState = SourceState.Idle,
        val offline: List<OfflinePlace> = emptyList(),
        val offlineState: SourceState = SourceState.Idle,
        val offlineMissingFactKeys: Boolean = false,
        val offlineOvernightWithoutFacts: Set<OvernightFilter> = emptySet(),
        /** The stay spots in view ([StaySpotSource]), kept apart so a later Pinakes answer does not drop them. */
        val staySpots: List<PinakesPlace> = emptyList(),
        val staySpotsState: SourceState = SourceState.Idle,
        /** The opening hours kept for the answers' elements. */
        val hours: Map<OsmId, String> = emptyMap(),
        /** The full OSM tags kept for the answers' elements. */
        val facts: Map<OsmId, Map<String, String>> = emptyMap(),
        /** The elements whose kept tags came from an area saved with plug columns. */
        val askedPlugs: Set<OsmId> = emptySet(),
        /** Loaded fuel-price country datasets for matching fuel stations in this search. */
        val fuelCountries: Map<String, LoadedFuelCountry> = emptyMap(),
        /** Live EV charger availability index for supported countries (e.g. NL). */
        val chargerIndex: ChargerStatusIndex? = null,
        /** True when live EV charger status could not be loaded for a covered area. */
        val chargerStatusFailed: Boolean = false,
    ) {
        /**
         * Pinakes' cards in view, a stay spot's with what its stays say, and after them the other
         * stay spots: Pinakes' card near the centre with the stays, where it listed one there, so a
         * spot is one row with its own name and rank whichever answer came, and Quiet keeps it.
         */
        val pinakesInView: List<PinakesPlace>
            get() {
                if (staySpots.isEmpty()) return pinakes.inView
                val stays = staySpots.associateBy { it.uri }
                val listed = pinakes.inView.map { card -> stays[card.uri]?.let { card.withStays(it) } ?: card }
                val listedUris = pinakes.inView.mapTo(HashSet()) { it.uri }
                val near = pinakes.near.associateBy { it.uri }
                return listed +
                    staySpots
                        .filter { it.uri !in listedUris }
                        .map { spot -> near[spot.uri]?.withStays(spot) ?: spot }
            }

        /** Pinakes' card with [spot]'s stays, and "Stay spot" where Pinakes gave it no name. */
        private fun PinakesPlace.withStays(spot: PinakesPlace) = copy(stay = spot.stay, name = name ?: spot.name)
    }

    private fun activeFacets(
        a: Answers,
        scope: SearchScope,
    ): List<PinakesTagFacet> =
        if (scope == SearchScope.ThisArea && a.pinakes.inViewState == SourceState.Answered) {
            a.pinakes.inViewFacets
        } else {
            mergeTagFacets(listOf(a.pinakes.inViewFacets, a.pinakes.nearFacets))
        }

    private fun activePinakesCount(
        a: Answers,
        scope: SearchScope,
    ): Int =
        if (scope == SearchScope.ThisArea && a.pinakes.inViewState == SourceState.Answered) {
            a.pinakesInView.size
        } else {
            mergePinakesAnswers(a.pinakesInView, a.pinakes.near).size
        }

    /**
     * One source's two answers: near the centre, and for the map in view ([inViewState] Idle when the
     * view is not asked). The source is loading while either is, answered once either answered, and
     * Idle when neither is asked (Photon for a search for events).
     */
    private data class SourceAnswers<T>(
        val near: List<T> = emptyList(),
        val nearState: SourceState = SourceState.Loading,
        val inView: List<T> = emptyList(),
        val inViewState: SourceState = SourceState.Idle,
        val nearFacets: List<PinakesTagFacet> = emptyList(),
        val inViewFacets: List<PinakesTagFacet> = emptyList(),
    ) {
        val state: SourceState
            get() =
                when {
                    // Not asked at all: a search for events asks no Photon.
                    nearState == SourceState.Idle && inViewState == SourceState.Idle -> SourceState.Idle

                    nearState == SourceState.Loading || inViewState == SourceState.Loading -> SourceState.Loading

                    nearState == SourceState.Answered || inViewState == SourceState.Answered -> SourceState.Answered

                    else -> SourceState.Unreachable
                }
    }

    companion object {
        /** Shorter text is not searched while typing (Photon fair use); Search still asks. */
        const val MIN_QUERY_LENGTH = 3
        val DEBOUNCE: Duration = 300.milliseconds

        /**
         * The most places the map marks that the list adds ([SearchController.mapMarked]), as many as
         * the offline maps hand in view: a list for a few screens, not every café of a city.
         */
        const val MAX_MARKED_ROWS = 30

        /**
         * Non-Pubky Photon results farther than this from the searched centre are sorted by
         * distance alongside [SearchState.marked] tile POIs so closer map badges beat far matches.
         */
        const val FAR_PHOTON_BEFORE_MARKS_METERS = 500.0

        /** The zoom a typed point is shown at. */
        const val COORDINATE_ZOOM = 16.0

        /** Bounded off-main re-rank attempts before `publish` falls back to `_state.update`. */
        internal const val MAX_PUBLISH_ATTEMPTS = 8

        /**
         * The longest the stay spots are waited for: one Pinakes page, one Nexus views request and a few rounds of
         * Posts. A search never spins on past it, and a spot that comes later is not added under the finger.
         */
        val STAY_SPOTS_BUDGET: Duration = 8.seconds
    }
}

private fun mergeOfflinePlaces(
    first: List<OfflinePlace>,
    second: List<OfflinePlace>,
): List<OfflinePlace> {
    if (first.isEmpty()) return second
    if (second.isEmpty()) return first
    val merged = ArrayList<OfflinePlace>(first.size + second.size)
    val osmIndex = HashMap<OsmId, Int>(first.size + second.size)
    val nonOsm = HashSet<OfflinePlace>()

    fun add(place: OfflinePlace) {
        val osm = place.osm
        if (osm != null) {
            val existing = osmIndex[osm]
            if (existing == null) {
                osmIndex[osm] = merged.size
                merged += place
            } else {
                val prev = merged[existing]
                merged[existing] =
                    prev.copy(
                        address = prev.address ?: place.address,
                        locality = prev.locality ?: place.locality,
                        category = prev.category ?: place.category,
                        otherWords = prev.otherWords ?: place.otherWords,
                        openingHours = prev.openingHours ?: place.openingHours,
                        facts =
                            when {
                                prev.facts.isEmpty() -> place.facts
                                place.facts.isEmpty() -> prev.facts
                                else -> place.facts + prev.facts
                            },
                        askedPlugs = prev.askedPlugs || place.askedPlugs,
                    )
            }
        } else if (nonOsm.add(place)) {
            merged += place
        }
    }
    first.forEach(::add)
    second.forEach(::add)
    return merged
}

private fun <T> MutableStateFlow<T>.updateAndGet(transform: (T) -> T): T {
    while (true) {
        val prev = value
        val next = transform(prev)
        if (compareAndSet(prev, next)) return next
    }
}

private fun <T> SourceAnswer<List<T>>.valueOrEmpty(): List<T> = (this as? SourceAnswer.Answered)?.value.orEmpty()

private fun SourceAnswer<PinakesAnswer>.pinakesItems(): List<PinakesPlace> = (this as? SourceAnswer.Answered)?.value?.items.orEmpty()

private fun SourceAnswer<PinakesAnswer>.pinakesFacets(): List<PinakesTagFacet> =
    (this as? SourceAnswer.Answered)?.value?.tagFacets.orEmpty()

private fun SourceAnswer<*>.state(): SourceState =
    when (this) {
        is SourceAnswer.Answered -> SourceState.Answered
        SourceAnswer.Unreachable -> SourceState.Unreachable
    }

/**
 * Where the town of a plus code ([PlusCodeNearTown]) lies: Photon's first place or boundary (a town,
 * a region), else its first answer; with no answer from Photon, the offline maps' first place, else
 * their first. Any of them is near enough: a short code is placed within about 50 km of it. With a
 * town [named], only answers of that very name count (accents and case aside).
 */
internal fun townPoint(
    photon: List<PhotonPlace>,
    offline: List<OfflinePlace>,
    named: String? = null,
): GeoPoint? {
    val key = named?.let(::normalizeForMatch)
    val photonTowns = if (key == null) photon else photon.filter { p -> p.name?.let(::normalizeForMatch) == key }
    val offlineTowns = if (key == null) offline else offline.filter { normalizeForMatch(it.name) == key }
    return (photonTowns.firstOrNull { it.osmKey == "place" || it.osmKey == "boundary" } ?: photonTowns.firstOrNull())?.point
        ?: (offlineTowns.firstOrNull { it.key == "place" } ?: offlineTowns.firstOrNull())?.point
}

/** The result for typed coordinates: a pin at the point, named by its label or its coordinates. */
internal fun coordinateResult(geo: GeoInput.Point): SearchResult =
    SearchResult(
        place =
            PlaceRef(
                uri = "geo:${formatCoordinate(geo.point.lat)},${formatCoordinate(geo.point.lon)}",
                name = geo.label,
                point = geo.point,
                osm = null,
                source = PlaceSource.Coordinates,
                zoom = geo.zoom ?: SearchController.COORDINATE_ZOOM,
                category = "Coordinates",
            ),
        kind = PlaceKind.Point,
    )

/**
 * The rows the map's marks of a kind of place add to [results] ([SearchController.mapMarked]): the
 * rows [listed] before, then the [places] they and the [results] do not hold yet (the same element
 * or page), the nearest the centre of [area] first, until [SearchController.MAX_MARKED_ROWS] are
 * listed; all of them nearest the centre first. A row listed stays while it is inside the view of
 * [area] and none of the [results]: a full list gains no row, so none goes from under the user's
 * finger. Only places inside the view count (all of them when it is not known); each is in the area
 * ([SearchResult.inView]), as the view is known.
 */
internal fun markedRows(
    listed: List<SearchResult>,
    places: List<SearchResult>,
    area: SearchArea,
    results: List<SearchResult>,
): List<SearchResult> {
    val listedUris = results.map { it.place.uri }.toSet()
    val listedElements = results.mapNotNull { it.place.osm }.toSet()

    fun inArea(rows: List<SearchResult>) =
        rows
            .mapNotNull { p -> p.place.point?.let { p to it } }
            .filter { (p, at) -> (area.view?.contains(at) ?: true) && p.place.uri !in listedUris && p.place.osm !in listedElements }
            .distinctBy { (p, _) -> p.place.uri }
    val kept = inArea(listed)
    val keptUris = kept.map { (p, _) -> p.place.uri }.toSet()
    val added =
        inArea(places)
            .filter { (p, _) -> p.place.uri !in keptUris }
            .sortedBy { (_, at) -> distanceMeters(area.centre, at) }
            .take((SearchController.MAX_MARKED_ROWS - kept.size).coerceAtLeast(0))
    return (kept + added)
        .sortedBy { (_, at) -> distanceMeters(area.centre, at) }
        .map { (p, _) -> p.copy(inView = if (area.view != null) true else null) }
}

/**
 * A search for [query] lists This area while the user picked no scope ([SearchState.listedScope]):
 * a kind of place, searched knowing the map's view ([viewKnown]), with no chip tapped for its
 * answers ([scopePickedFor]).
 */
internal fun listsAreaByDefault(
    query: String,
    viewKnown: Boolean,
    scopePickedFor: String?,
    category: SearchCategory? = searchCategoryIfLoaded(query),
): Boolean = viewKnown && scopePickedFor != query.trim() && category != null

/** True when the place lies in the view of [area], or [area] is not known (a mark listed before the map moved). */
private fun SearchResult.liesIn(area: SearchArea?): Boolean {
    val view = area?.view ?: return true
    return place.point?.let(view::contains) == true
}
