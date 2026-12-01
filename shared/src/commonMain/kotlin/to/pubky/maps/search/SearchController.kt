package to.pubky.maps.search

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import to.pubky.maps.links.OsmId
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.OfflinePlaceSearch
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.formatCoordinate
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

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
    /** The offline maps' places: asked when Photon cannot be reached; Idle when not asked or none can be searched. */
    val offlineMaps: SourceState = SourceState.Idle,
    val selected: SearchResult? = null,
    /** Counts the times search itself set [query] (not typing), so the bar takes the new text. */
    val textSetBySearch: Int = 0,
    /** Counts the picks (the same place picked again counts again); never goes back, also not on [SearchController.close]. */
    val picks: Int = 0,
    /** The last pick the map has moved for ([SearchController.mapMoved]). */
    val mapMovedFor: Int = 0,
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
     * Which places the results list ([SearchRanking]); the user's pick stays while search is open,
     * for every text searched, and goes back to [SearchScope.AreaFirst] once search closes.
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
) {
    /**
     * The rows of the list: the [results], then the places the map [marked] beyond them. Not for
     * [SearchScope.Everywhere], the best matches wherever they are: the marks are only those near.
     */
    val listed: List<SearchResult>
        get() =
            if (marked.isEmpty() || scope == SearchScope.Everywhere) {
                results
            } else {
                results + marked.filter { m -> results.none { it.place.uri == m.place.uri } }
            }

    /**
     * The pick the map still has to move to, once: the shown place's, until the map has moved for it.
     * Showing the same pick's card again (Back from the bar) is no new pick.
     */
    val pickToMoveTo: Int? get() = picks.takeIf { mode == SearchMode.Selected && selected != null && it != mapMovedFor }

    /**
     * The results the map still has to fit, once per search: shown on the map, answering the text in
     * the bar, some with a point, for a text the map has not been fitted to. A slower source adding
     * results, a place's card and back, or coming back from Settings fit nothing again.
     */
    val resultsToFit: List<SearchResult>?
        get() =
            results.takeIf { r ->
                mode == SearchMode.Results &&
                    resultsAreCurrent &&
                    resultsQuery.trim() != fittedQuery &&
                    r.any { it.place.point != null }
            }

    val searching: Boolean get() = photon == SourceState.Loading || pinakes == SourceState.Loading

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
                (photon != SourceState.Idle || pinakes != SourceState.Idle)

    /**
     * The chips This area / Everywhere are shown over the results: their search knew the map's view,
     * and picking one changes the list, as it does while some results are in view and some elsewhere
     * (all elsewhere, the map's fit has moved to them and "This area" would list none of the places
     * on screen). Once one is picked they stay, so it can be unpicked also when nothing is in the area,
     * and once one was tapped for this search's results they stay too, so the tap can be taken back.
     */
    val offersScope: Boolean
        get() =
            resultsViewKnown &&
                (
                    scope != SearchScope.AreaFirst ||
                        (resultsAreCurrent && scopePickedFor == resultsQuery.trim()) ||
                        (listed.any { it.inView == true } && listed.any { it.inView == false })
                )

    /** Neither source could be reached: search is offline. */
    val offline: Boolean get() = photon == SourceState.Unreachable && pinakes == SourceState.Unreachable

    /** True when [results] answer the text in the bar (spaces around it do not count). */
    val resultsAreCurrent: Boolean get() = resultsQuery.trim() == query.trim()
}

/**
 * Search as the user types. Text of [MIN_QUERY_LENGTH] or more characters is searched once the user
 * pauses for [debounce] (300 ms: Photon's public server asks for fair use, and a request per
 * keystroke would also flood the list); pressing Search asks at once, whatever the length.
 * Coordinates never go to the network. Photon and Pinakes are asked together and the list updates as
 * each answers, so a slow or failing source never holds back the other. Each source is also asked for
 * the map in view ([SearchArea.viewToAsk], two requests at once, each shown as it comes), and the
 * places in view list first ([SearchRanking]). With a [viewer] (the
 * signed-in user's pubky id), Pinakes ranks places the people they follow referenced higher. When
 * Photon cannot be reached, the places of the offline maps ([offline]) answer in its place, so search
 * still finds places, towns and streets in the downloaded areas without a connection. When neither
 * online source answers, [health] names search as missing (the map's degraded line) until one does.
 * A result whose OSM element has opening hours kept by an offline area ([hours]) carries them, online
 * too: Photon and Pinakes' search answers have none.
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
) {
    private val _state = MutableStateFlow(SearchState())
    val state: StateFlow<SearchState> = _state.asStateFlow()

    /** The search asking the sources (after the typing pause, or at once for Search). */
    private var searchJob: Job? = null

    /** The text [searchJob] asks for. */
    private var searchText: String? = null

    /** What Search does after the answers: open a lone result. Waits for [searchJob]. */
    private var submitJob: Job? = null

    /** The answers behind the results shown, so another [SearchScope] lists them without asking again. */
    private var shown: Shown? = null

    /**
     * The area the [SearchState.marked] rows were listed for ([mapMarked]). Rows of another area
     * ("Search this area" keeps the text's rows until its view's marks come) are no rows to keep: they
     * compete with the new view's marks for its nearest [MAX_MARKED_ROWS].
     */
    private var marksListedFor: SearchArea? = null

    private fun cancelSearch() {
        submitJob?.cancel()
        searchJob?.cancel()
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
        _state.update { it.copy(query = text, mode = SearchMode.Editing, selected = null) }
        val geoLink = trimmed.startsWith("geo:", ignoreCase = true)
        when (val geo = parseGeoInput(trimmed, area.centre)) {
            is GeoInput.Point -> {
                showOnly(coordinateResult(geo), text)
            }

            is GeoInput.Query -> {
                if (geo.text.length >= MIN_QUERY_LENGTH) searchLater(geo.text, area) else clearResults()
            }

            null -> {
                // A geo: URI this app cannot read is no search text either.
                if (trimmed.length >= MIN_QUERY_LENGTH && !geoLink) searchLater(trimmed, area) else clearResults()
            }
        }
    }

    /**
     * The Search key: show the results on the map; a single result opens at once, but for a kind of
     * place ([categoryOnMap]: its list and the map's marks are the answer) or in "This area".
     */
    fun submit(area: SearchArea) {
        val text = state.value.query.trim()
        if (text.isEmpty()) return
        val geo = parseGeoInput(text, area.centre)
        // A geo: URI this app cannot read is no search, and no history entry either.
        if (geo == null && text.startsWith("geo:", ignoreCase = true)) return
        recents.add(RecentSearch(text))
        if (geo is GeoInput.Point) {
            cancelSearch()
            // The typed text is the history entry; the point adds nothing to it.
            showOnly(coordinateResult(geo), state.value.query)
            select(state.value.results.single(), remember = false)
            return
        }
        val searchText = (geo as? GeoInput.Query)?.text ?: text
        _state.update { it.copy(mode = SearchMode.Results) }
        val current = state.value
        // Only a full answer counts: Search asks a source again that failed (the connection may be back).
        val haveAnswer =
            current.resultsAreCurrent && current.photon == SourceState.Answered && current.pinakes == SourceState.Answered
        // A search for this very text that is already on its way is awaited, not asked again.
        val running = searchJob?.takeIf { it.isActive && this.searchText == searchText }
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
                val lone = now.results.size == 1 && now.mode == SearchMode.Results
                if (lone && now.scope != SearchScope.ThisArea && now.categoryOnMap == null) {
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
                    place = result.place,
                ),
            )
        }
        // The map moves to the pick: its marks are no longer those of the area searched.
        _state.update { it.copy(mode = SearchMode.Selected, selected = result, picks = it.picks + 1, markedArea = null) }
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
    fun resultsFitted(query: String) = _state.update { it.copy(fittedQuery = query.trim()) }

    /**
     * The user moved the map (a gesture: the map's own moves to a pick or to fit the results do not
     * count). Called by the map; while search is open, the map in view is then no longer the area
     * searched, and the results offer to search it ([SearchState.canSearchThisArea]).
     */
    fun mapMovedByUser() =
        _state.update {
            if (it.mode == SearchMode.Idle || it.mapMovedSinceAsked) it else it.copy(mapMovedSinceAsked = true, markedArea = null)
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
        val rows = rowsFor(s, places)
        // Drawn again with nothing new (the map is idle after every frame): no look-up, no change.
        if (rows.map { it.place.uri } == s.marked.map { it.place.uri }) {
            marksListedFor = area
            return
        }
        val listedBefore = s.marked.map { it.place.uri }.toSet()
        val kept = keptHours(rows.filter { it.place.uri !in listedBefore }.map { it.place.osm })
        val found = places.map { it.withHours(kept) }
        var listed = false
        _state.update { now ->
            // Another search, or its results changed meanwhile: these rows are of the state now.
            listed = now.takesMarksFor(query) && now.markedArea == area
            if (listed) now.copy(marked = rowsFor(now, found)) else now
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
        _state.update { it.copy(mapMovedSinceAsked = false, fittedQuery = text) }
        startSearch(searchText, area, wait = false)
    }

    /**
     * The user picked which places the results list ([SearchScope]): the answers already in are
     * listed again for it at once, nothing is asked again, and the map stays where it is. With the
     * results on the map, their text counts as fitted ([SearchState.resultsToFit]): "This area" may
     * have listed nothing to fit, and the places listed now must not fly the map away from the area
     * the chips are about (a tap while typing leaves the fit to Search). The pick
     * also holds for the texts searched next, until search closes.
     */
    fun setScope(scope: SearchScope) {
        if (state.value.scope == scope) return
        var listed: Shown? = null
        _state.update { s ->
            val from = shown?.takeIf { it.results === s.results }
            if (from == null) {
                s.copy(scope = scope)
            } else {
                val again = from.copy(results = ranked(from.text, from.area, from.answers, scope))
                listed = again
                // The bar's text, as fitting and the chips compare it (a source may be asked a text parsed from it).
                val text = s.resultsQuery.trim().takeIf { s.resultsAreCurrent }
                s.copy(
                    scope = scope,
                    results = again.results,
                    // Only results on the map: a tap while typing moved nothing, and Search then still fits them.
                    fittedQuery = text?.takeIf { s.mode == SearchMode.Results } ?: s.fittedQuery,
                    scopePickedFor = text ?: s.scopePickedFor,
                )
            }
        }
        listed?.let { shown = it }
    }

    /** A recent search was picked: a place opens again, a text is searched again. */
    fun selectRecent(
        entry: RecentSearch,
        area: SearchArea,
    ) {
        val place = entry.place
        if (place == null) {
            // Searched at once, like pressing Search: no typing pause to wait for.
            cancelSearch()
            _state.update {
                it.copy(query = entry.query, mode = SearchMode.Editing, selected = null, textSetBySearch = it.textSetBySearch + 1)
            }
            submit(area)
            return
        }
        cancelSearch()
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
                fittedQuery = it.fittedQuery,
                scope = it.scope,
            )
        }
        select(result)
    }

    /** Empties the bar and keeps typing. */
    fun clearQuery() {
        cancelSearch()
        _state.update {
            SearchState(
                mode = SearchMode.Editing,
                textSetBySearch = it.textSetBySearch + 1,
                picks = it.picks,
                mapMovedFor = it.mapMovedFor,
                fittedQuery = it.fittedQuery,
                scope = it.scope,
            )
        }
    }

    /** Leaves search: the map as it was, the bar empty, and no search outage named on the map. */
    fun close() {
        cancelSearch()
        health?.recovered(ServicePart.Search)
        _state.update { SearchState(textSetBySearch = it.textSetBySearch + 1, picks = it.picks, mapMovedFor = it.mapMovedFor) }
    }

    /**
     * The place card's close button: back to the results, or out of search for a lone result. A
     * search for a kind of place goes back to its results and their marks ([categoryOnMap]) however
     * few rows they have, whether the place was a row or a mark (no row of the list, [select]).
     */
    fun closeCard() {
        val s = state.value
        // The chips stay to go back to while a scope lists a lone place of the search.
        if (s.listed.size > 1 || s.offersScope || s.categoryOnMap != null) {
            _state.update { it.copy(mode = SearchMode.Results, selected = null) }
        } else {
            close()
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
                    s.selected != null -> _state.update { it.copy(mode = SearchMode.Selected) }
                    (s.listed.isNotEmpty() || s.offersScope) && s.resultsAreCurrent -> _state.update { it.copy(mode = SearchMode.Results) }
                    else -> close()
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
    ) {
        searchText = text
        searchJob =
            scope.launch {
                if (wait) delay(debounce)
                run(text, area)
            }
    }

    /** True while [query] is still the text in the bar (spaces around it do not count). */
    private fun SearchState.stillFor(query: String) = this.query.trim() == query.trim()

    private fun clearResults() =
        _state.update {
            it.copy(
                results = emptyList(),
                resultsQuery = "",
                photon = SourceState.Idle,
                pinakes = SourceState.Idle,
                offlineMaps = SourceState.Idle,
                resultsViewKnown = false,
                marked = emptyList(),
            )
        }

    private fun showOnly(
        result: SearchResult,
        query: String,
    ) = _state.update {
        it.copy(
            results = listOf(result),
            resultsQuery = query,
            photon = SourceState.Idle,
            pinakes = SourceState.Idle,
            offlineMaps = SourceState.Idle,
            resultsViewKnown = false,
            marked = emptyList(),
        )
    }

    /** The results [a] give for [text] searched in [area], listed for [scope]. */
    private fun ranked(
        text: String,
        area: SearchArea,
        a: Answers,
        scope: SearchScope,
    ): List<SearchResult> =
        SearchRanking
            .rank(
                text,
                area,
                mergePhotonAnswers(a.photon.inView, a.photon.near),
                mergePinakesAnswers(a.pinakes.inView, a.pinakes.near),
                a.offline,
                scope,
            ).map { r -> r.withHours(a.hours) }

    /** Asks both sources; the list updates as each answers. */
    private suspend fun run(
        text: String,
        area: SearchArea,
    ) {
        val query = state.value.query
        val viewState = if (area.viewToAsk != null) SourceState.Loading else SourceState.Idle
        val answers = MutableStateFlow(Answers(SourceAnswers(inViewState = viewState), SourceAnswers(inViewState = viewState)))
        // Only if the text is still the same: a search cancelled in between must not leave a spinner.
        // From here the results answer the map as it is now, until the user moves it.
        _state.update {
            if (it.stillFor(query)) {
                it.copy(
                    photon = SourceState.Loading,
                    pinakes = SourceState.Loading,
                    mapMovedSinceAsked = false,
                    scopePickedFor = null,
                    markedArea = area,
                )
            } else {
                it
            }
        }

        fun publish(a: Answers) {
            var listed: Shown? = null
            _state.update {
                if (!it.stillFor(query)) return@update it
                val now = Shown(text, area, a, ranked(text, area, a, it.scope))
                listed = now
                it.copy(
                    results = now.results,
                    // The marks of another text's search are no places of this one.
                    marked = if (it.resultsQuery.trim() == query.trim()) it.marked else emptyList(),
                    resultsQuery = query,
                    photon = a.photon.state,
                    pinakes = a.pinakes.state,
                    offlineMaps = a.offlineState,
                    resultsViewKnown = area.view != null,
                )
            }
            listed?.let { shown = it }
            when {
                a.photon.state == SourceState.Unreachable && a.pinakes.state == SourceState.Unreachable -> {
                    health?.failed(ServicePart.Search)
                }

                a.photon.state == SourceState.Answered || a.pinakes.state == SourceState.Answered -> {
                    health?.recovered(ServicePart.Search)
                }

                else -> {}
            }
        }
        searchBoth(text, area, answers, ::publish)
    }

    private suspend fun searchBoth(
        text: String,
        area: SearchArea,
        answers: MutableStateFlow<Answers>,
        publish: (Answers) -> Unit,
    ) {
        val view = area.viewToAsk
        coroutineScope {
            launch {
                val answer = search.photon(text, area)
                // Asked before Photon's failure shows, so the list goes straight to the offline places.
                val places = if (answer is SourceAnswer.Unreachable) searchOffline(text, area) else null
                // Read before the rows show, so a row does not grow a line under the finger.
                val kept = keptHours(answer.valueOrEmpty().map { it.osm } + places.orEmpty().map { it.osm })
                publish(
                    answers.updateAndGet {
                        it.copy(
                            photon = it.photon.copy(near = answer.valueOrEmpty(), nearState = answer.state()),
                            offline = places.orEmpty(),
                            offlineState = if (places != null) SourceState.Answered else SourceState.Idle,
                            hours = it.hours + kept,
                        )
                    },
                )
            }
            launch {
                val answer = search.pinakes(text, area, viewer())
                val kept = keptHours(answer.valueOrEmpty().map { it.osm })
                publish(
                    answers.updateAndGet {
                        it.copy(
                            pinakes = it.pinakes.copy(near = answer.valueOrEmpty(), nearState = answer.state()),
                            hours = it.hours + kept,
                        )
                    },
                )
            }
            if (view == null) return@coroutineScope
            // The map in view, asked beside the near answers and shown as each comes: a slow view
            // request holds back nothing.
            launch {
                val answer = search.photon(text, area, within = view)
                val kept = keptHours(answer.valueOrEmpty().map { it.osm })
                publish(
                    answers.updateAndGet {
                        it.copy(
                            photon = it.photon.copy(inView = answer.valueOrEmpty(), inViewState = answer.state()),
                            hours =
                                it.hours + kept,
                        )
                    },
                )
            }
            launch {
                val answer = search.pinakes(text, area, viewer(), within = view)
                val kept = keptHours(answer.valueOrEmpty().map { it.osm })
                publish(
                    answers.updateAndGet {
                        it.copy(
                            pinakes = it.pinakes.copy(inView = answer.valueOrEmpty(), inViewState = answer.state()),
                            hours = it.hours + kept,
                        )
                    },
                )
            }
        }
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

    /** The opening hours the offline areas keep for [elements]; none when they cannot be read. */
    private suspend fun keptHours(elements: List<OsmId?>): Map<OsmId, String> {
        val ids = elements.filterNotNull()
        if (ids.isEmpty()) return emptyMap()
        return try {
            hours?.hoursOf(ids).orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyMap()
        }
    }

    /** Results shown, and what they were ranked from. */
    private data class Shown(
        val text: String,
        val area: SearchArea,
        val answers: Answers,
        val results: List<SearchResult>,
    )

    private data class Answers(
        val photon: SourceAnswers<PhotonPlace>,
        val pinakes: SourceAnswers<PinakesPlace>,
        val offline: List<OfflinePlace> = emptyList(),
        val offlineState: SourceState = SourceState.Idle,
        /** The opening hours kept for the answers' elements. */
        val hours: Map<OsmId, String> = emptyMap(),
    )

    /**
     * One source's two answers: near the centre, and for the map in view ([inViewState] Idle when the
     * view is not asked). The source is loading while either is, answered once either answered.
     */
    private data class SourceAnswers<T>(
        val near: List<T> = emptyList(),
        val nearState: SourceState = SourceState.Loading,
        val inView: List<T> = emptyList(),
        val inViewState: SourceState = SourceState.Idle,
    ) {
        val state: SourceState
            get() =
                when {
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

        /** The zoom a typed point is shown at. */
        const val COORDINATE_ZOOM = 16.0
    }
}

private fun <T> MutableStateFlow<T>.updateAndGet(transform: (T) -> T): T {
    while (true) {
        val prev = value
        val next = transform(prev)
        if (compareAndSet(prev, next)) return next
    }
}

private fun SearchResult.withHours(hours: Map<OsmId, String>): SearchResult =
    place.osm?.let(hours::get)?.let { copy(openingHours = it) } ?: this

private fun <T> SourceAnswer<List<T>>.valueOrEmpty(): List<T> = (this as? SourceAnswer.Answered)?.value.orEmpty()

private fun SourceAnswer<*>.state(): SourceState =
    when (this) {
        is SourceAnswer.Answered -> SourceState.Answered
        SourceAnswer.Unreachable -> SourceState.Unreachable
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
