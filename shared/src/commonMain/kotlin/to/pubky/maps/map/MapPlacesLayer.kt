package to.pubky.maps.map

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import to.pubky.maps.config.reaches
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.KeptPubkyPlaces
import to.pubky.maps.place.FollowedPlaceSource
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.MapPlace
import to.pubky.maps.place.PlaceData
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.areaPlaces
import to.pubky.maps.place.resolveAddressPlaceName
import to.pubky.maps.place.splitViewBoxes
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.TAG_LABELS_BY_VALUE
import to.pubky.maps.search.categoryOf
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.search.osmIdFromUrl
import to.pubky.maps.search.schemaTypeLabel
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Which fallback source supplied the map's Pubky places while Pinakes could not be reached. */
enum class MapPlacesFallback {
    Followed,
    OfflineAreas,
    FollowedAndOffline,
}

/** The places Pinakes holds in the area last asked for. */
data class MapPlacesState(
    val places: List<MapPlace> = emptyList(),
    /** The area they are for; null before the first answer. */
    val area: GeoBox? = null,
    /** Pinakes had more places in the area than the cap. */
    val truncated: Boolean = false,
    /** The map is zoomed out too far to show them. */
    val hidden: Boolean = true,
    /** Non-null when Pinakes failed and a fallback source answered for the view. */
    val fallback: MapPlacesFallback? = null,
    /** True while asking Pinakes or fallback sources for the current view. */
    val loading: Boolean = false,
    /** True when the last fetch failed and no places (including fallbacks) could be shown. */
    val unreachable: Boolean = false,
)

/**
 * The map's Pubky places layer: the places people referenced on Pubky in view, from Pinakes'
 * `search?bbox=&type=Place&referenced=true`, until Pinakes has a cluster endpoint. Asked when the
 * camera stops, from zoom [MIN_ZOOM] in, for the view grown by half on each side (so small pans need
 * no request), at most [MAX_PAGES] pages of up to 500 (a Pinakes' own `search_page` when smaller),
 * the most active first ([areaPlaces]: a page whose cursor fails asks the area again from its first
 * page, once). Asked again when the view leaves that area, when it was cut at the cap and the user
 * zoomed in two levels, or after [maxAge].
 * When every Pinakes server fails, the places kept for the offline areas ([offline]) are shown where
 * one overlaps the asked area, and elsewhere what is shown stays.
 */
class MapPlacesLayer(
    private val data: PlaceData,
    private val scope: CoroutineScope,
    private val clock: Clock = Clock.System,
    private val maxAge: Duration = 5.minutes,
    /** Told when every Pinakes server failed (the map names it) and when one answers again. */
    private val health: ServiceHealth? = null,
    /** The Pubky places of the offline areas, read on [io]. */
    private val offline: KeptPubkyPlaces? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Direct homeserver reader for places of people the user follows when Pinakes fails. */
    private val followed: FollowedPlaceSource? = null,
    private val viewer: () -> String? = { null },
) {
    private val _state = MutableStateFlow(MapPlacesState())
    val state: StateFlow<MapPlacesState> = _state.asStateFlow()

    private val _pinakesMissing = MutableStateFlow(false)

    /** True after repeated Pinakes failures while this layer is active and online, until Pinakes answers again. */
    val pinakesMissing: StateFlow<Boolean> = _pinakesMissing.asStateFlow()

    private var job: Job? = null
    private var askToken = 0L
    private var askingArea: GeoBox? = null
    private val cachedAreas = ArrayList<Asked>(MAX_CACHED_AREAS)
    private var shownFollowed: List<MapPlace> = emptyList()
    private var online = true
    private var active = true
    private var onScreen = true
    private var pendingRefreshOnReturn = false
    private var serversKey: List<String>? = null
    private var rateLimitedUntil: Instant? = null

    /** The view the camera last stopped on, asked again by the map's Try again. */
    private var lastView: Pair<GeoBox, Double>? = null

    init {
        // The map's Try again: the last view's places again where the layer shows; further out than
        // [MIN_ZOOM], or before the map has rested anywhere (Pinakes missing from a link's card), one
        // page of a grid cell at the view's centre, drawn nowhere, only to hear whether Pinakes answers.
        health?.whenTriedAgain(ServicePart.Pinakes) { retry() }
    }

    /** Re-asks the last resting view (or probes Pinakes when zoomed out / hidden / before first view). */
    fun retry(): Boolean {
        if (!online) return false
        return startRetry(fromUser = true)
    }

    /** Background outage recovery ask invoked by [retryUnavailablePinakes]; leaves an active request alone. */
    internal fun retryInBackground() {
        if (!online || !active || !onScreen || job?.isActive == true) return
        startRetry(fromUser = false)
    }

    /** Waits until any in-flight fetch/retry attempt settles. */
    internal suspend fun awaitIdleRetry() {
        job?.join()
    }

    private fun reportOutage(rateLimited: Boolean) {
        _pinakesMissing.value = true
        health?.failed(ServicePart.Pinakes, reporter = this)
        if (rateLimited) health?.busy(ServicePart.Pinakes, reporter = this)
    }

    private fun cancelPendingAsk(
        clearLoading: Boolean = false,
        stopRetry: Boolean = false,
    ) {
        job?.cancel()
        job = null
        askToken++
        askingArea = null
        if (clearLoading && _state.value.loading) {
            _state.value = _state.value.copy(loading = false)
        }
        if (stopRetry) {
            health?.cancelRetry(ServicePart.Pinakes)
        }
    }

    private fun startRetry(fromUser: Boolean): Boolean {
        val last = lastView
        val now = clock.now()
        val until = rateLimitedUntil
        if (until != null) {
            if (now < until) {
                if (fromUser) {
                    if (active) reportOutage(rateLimited = true) else health?.failed(ServicePart.Pinakes)
                }
                return true
            }
            rateLimitedUntil = null
        }
        pendingRefreshOnReturn = false
        if (active && last != null && last.second reaches MIN_ZOOM) {
            val area = last.first.expandedBy(0.5).snappedOutward(GRID_DEGREES)
            startAsk(area, last.second, forceFollowed = fromUser, immediateRetry = true, fromUser = fromUser)
        } else {
            askWhetherPinakesAnswers(last?.first, fromUser = fromUser)
        }
        return true
    }

    private fun needsAreaRefresh(
        view: GeoBox,
        zoom: Double,
    ): Boolean =
        _state.value.fallback != null ||
            (job?.isActive == true && askingArea == null) ||
            freshCacheFor(view, zoom, clock.now()) == null

    /** Updates whether the map is on screen, cancelling pending waits off-screen and resuming on return. */
    fun setOnScreen(onScreen: Boolean) {
        if (this.onScreen == onScreen) return
        this.onScreen = onScreen
        if (!onScreen) {
            cancelPendingAsk(clearLoading = true, stopRetry = true)
            return
        }
        val refreshServers = pendingRefreshOnReturn
        pendingRefreshOnReturn = false
        if (!active) return
        val last = lastView ?: return
        if (!online) {
            if (last.second reaches MIN_ZOOM && _state.value.area != last.first.expandedBy(0.5).snappedOutward(GRID_DEGREES)) {
                goOffline()
            }
            return
        }
        if (last.second reaches MIN_ZOOM) {
            if (refreshServers || (!_pinakesMissing.value && needsAreaRefresh(last.first, last.second))) {
                onCameraIdle(last.first, last.second, online = true)
            }
        } else if (refreshServers && (_pinakesMissing.value || health?.missing?.value?.contains(ServicePart.Pinakes) == true)) {
            askWhetherPinakesAnswers(last.first, fromUser = false)
        }
    }

    /** Updates online/usable status (connected and not in Offline mode). */
    fun setOnline(online: Boolean) {
        if (this.online == online) return
        this.online = online
        if (!online) {
            goOffline()
            return
        }
        if (!active || !onScreen) return
        val last = lastView ?: return
        if (last.second reaches MIN_ZOOM) {
            if (_pinakesMissing.value || needsAreaRefresh(last.first, last.second)) {
                onCameraIdle(last.first, last.second, online = true)
            }
        }
    }

    /** Updates the Pinakes server list, clearing stale cache/rate-limits and re-asking when active. */
    fun setServers(servers: List<String>) {
        val previous = this.serversKey
        this.serversKey = servers
        if (previous == null || previous == servers) return
        cachedAreas.clear()
        rateLimitedUntil = null
        pendingRefreshOnReturn = false
        cancelPendingAsk(clearLoading = true, stopRetry = true)
        if (!online || !active) return
        val last = lastView ?: return
        if (!onScreen) {
            pendingRefreshOnReturn = true
            return
        }
        if (last.second reaches MIN_ZOOM) {
            onCameraIdle(last.first, last.second, online = true, servers = servers)
        } else if (_pinakesMissing.value || health?.missing?.value?.contains(ServicePart.Pinakes) == true) {
            askWhetherPinakesAnswers(last.first, fromUser = false)
        }
    }

    /** Stops asking and cancels pending retries when the Pubky places layer is switched off. */
    fun hide() {
        active = false
        pendingRefreshOnReturn = false
        cancelPendingAsk(stopRetry = true)
        rateLimitedUntil = null
        _pinakesMissing.value = false
        // Only withdraw this layer's outage so an open link's Pinakes outage remains reported.
        health?.recovered(ServicePart.Pinakes, reporter = this)
        _state.value = _state.value.copy(hidden = true, loading = false, unreachable = false)
    }

    private data class Asked(
        val area: GeoBox,
        val zoom: Double,
        val at: Instant,
        val truncated: Boolean,
        val places: List<MapPlace>,
    )

    private fun freshCacheFor(
        view: GeoBox,
        zoom: Double,
        now: Instant,
    ): Asked? {
        cachedAreas.removeAll { now - it.at >= maxAge }
        val index =
            cachedAreas.indexOfLast { entry ->
                entry.area.contains(view) && !(entry.truncated && zoom >= entry.zoom + 2)
            }
        if (index < 0) return null
        val match = cachedAreas.removeAt(index)
        cachedAreas += match
        return match
    }

    private fun rememberArea(entry: Asked) {
        cachedAreas.removeAll { it.area == entry.area }
        if (cachedAreas.size >= MAX_CACHED_AREAS) cachedAreas.removeAt(0)
        cachedAreas += entry
    }

    private suspend fun activeRateLimit(): Instant? {
        val now = clock.now()
        val serverWait = data.pinakesRetryAt()?.takeIf { now < it }
        if (serverWait != null) {
            rateLimitedUntil = serverWait
            return serverWait
        }
        val local = rateLimitedUntil?.takeIf { now < it }
        if (local == null) rateLimitedUntil = null
        return local
    }

    private fun goOffline() {
        cancelPendingAsk(stopRetry = true)
        rateLimitedUntil = null
        _pinakesMissing.value = false
        health?.recovered(ServicePart.Pinakes, reporter = this)
        val last = lastView
        if (last == null || !(last.second reaches MIN_ZOOM)) {
            _state.value = _state.value.copy(loading = false, unreachable = false)
            return
        }
        val area = last.first.expandedBy(0.5).snappedOutward(GRID_DEGREES)
        val token = ++askToken
        job =
            scope.launch {
                applyFallbackPlaces(area, token, forceFollowed = false, reportOutage = false, useFollowed = false)
            }
    }

    private fun askWhetherPinakesAnswers(
        view: GeoBox?,
        fromUser: Boolean = true,
    ) {
        val lon = view?.let { (it.west + it.east) / 2 } ?: 0.0
        val lat = view?.let { (it.south + it.north) / 2 } ?: 0.0
        val cell =
            GeoBox(
                west = lon,
                south = lat,
                east = minOf(lon + GRID_DEGREES, 180.0),
                north = minOf(lat + GRID_DEGREES, 90.0),
            ).snappedOutward(GRID_DEGREES)
        val reportingActive = active
        val probeToken = ++askToken
        job?.cancel()
        job =
            scope.launch {
                var settled = false
                try {
                    if (askToken != probeToken || !this@MapPlacesLayer.online || (!fromUser && reportingActive && !onScreen)) {
                        return@launch
                    }
                    if (activeRateLimit() != null) {
                        if (askToken != probeToken || !this@MapPlacesLayer.online || (!fromUser && reportingActive && !onScreen)) {
                            return@launch
                        }
                        if (fromUser) {
                            if (reportingActive) reportOutage(rateLimited = true) else health?.failed(ServicePart.Pinakes)
                            settled = true
                        }
                        return@launch
                    }
                    if (askToken != probeToken || !this@MapPlacesLayer.online || (!fromUser && reportingActive && !onScreen)) {
                        return@launch
                    }
                    val answer = data.placesIn(cell, cursor = null)
                    if (askToken != probeToken || !this@MapPlacesLayer.online || (!fromUser && reportingActive && !onScreen)) {
                        return@launch
                    }
                    when (answer) {
                        is SourceAnswer.Answered -> {
                            rateLimitedUntil = null
                            _pinakesMissing.value = false
                            health?.recovered(ServicePart.Pinakes, reporter = this@MapPlacesLayer)
                            health?.recovered(ServicePart.Pinakes)
                            settled = true
                        }

                        SourceAnswer.Unreachable -> {
                            val retryAt = activeRateLimit()
                            if (reportingActive) {
                                reportOutage(rateLimited = retryAt != null)
                            } else {
                                health?.failed(ServicePart.Pinakes)
                            }
                            settled = true
                        }
                    }
                } finally {
                    if (askToken == probeToken) {
                        if (_state.value.loading) {
                            _state.value = _state.value.copy(loading = false)
                        }
                        if (!settled) {
                            health?.cancelRetry(ServicePart.Pinakes)
                        }
                    }
                }
            }
    }

    /** The camera stopped on [view] at [zoom]. */
    fun onCameraIdle(
        view: GeoBox,
        zoom: Double,
        forceFollowed: Boolean = false,
        online: Boolean = this.online,
        servers: List<String>? = this.serversKey,
    ) {
        active = true
        val serverListChanged = servers != null && this.serversKey != null && servers != this.serversKey
        if (servers != null) this.serversKey = servers
        if (serverListChanged) {
            cachedAreas.clear()
            rateLimitedUntil = null
            pendingRefreshOnReturn = false
            cancelPendingAsk(stopRetry = true)
        }
        val wasOnline = this.online
        this.online = online
        lastView = view to zoom
        if (!(zoom reaches MIN_ZOOM)) {
            if (wasOnline && !online) {
                goOffline()
            } else {
                cancelPendingAsk(stopRetry = true)
                _state.value = _state.value.copy(hidden = true, loading = false, unreachable = false)
            }
            return
        }
        if (!online) {
            goOffline()
            return
        }
        if (!forceFollowed) {
            val cached = freshCacheFor(view, zoom, clock.now())
            if (cached != null) {
                cancelPendingAsk(stopRetry = true)
                _state.value = MapPlacesState(cached.places, cached.area, cached.truncated, hidden = false)
                return
            }
        }
        if (!onScreen) {
            if (serverListChanged) pendingRefreshOnReturn = true
            _state.value = _state.value.copy(hidden = false, loading = askingArea != null && job?.isActive == true)
            return
        }
        pendingRefreshOnReturn = false
        val area = view.expandedBy(0.5).snappedOutward(GRID_DEGREES)
        val sameAreaRunning = !forceFollowed && !serverListChanged && job?.isActive == true && askingArea == area
        if (sameAreaRunning) {
            _state.value = _state.value.copy(hidden = false, loading = true)
            return
        }
        startAsk(area, zoom, forceFollowed = forceFollowed, immediateRetry = false, fromUser = false)
    }

    private fun startAsk(
        area: GeoBox,
        zoom: Double,
        forceFollowed: Boolean,
        immediateRetry: Boolean,
        fromUser: Boolean,
    ) {
        askingArea = area
        val token = ++askToken
        job?.cancel()
        _state.value = _state.value.copy(hidden = false, loading = true)
        job =
            scope.launch {
                var settled = false
                try {
                    if (askToken != token || !this@MapPlacesLayer.online || !active || (!fromUser && !onScreen)) {
                        return@launch
                    }
                    val coolingUntil = activeRateLimit()
                    if (askToken != token || !this@MapPlacesLayer.online || !active || (!fromUser && !onScreen)) {
                        return@launch
                    }
                    var waitedCooling = false
                    if (coolingUntil != null) {
                        if (immediateRetry) {
                            if (fromUser) {
                                reportOutage(rateLimited = true)
                                settled = true
                            }
                            return@launch
                        }
                        if (_pinakesMissing.value) {
                            askingArea = null
                            applyFallbackPlaces(
                                area,
                                token,
                                forceFollowed,
                                reportOutage = true,
                                useFollowed = this@MapPlacesLayer.online,
                            )
                            settled = true
                            return@launch
                        }
                        if (!onScreen) return@launch
                        val waitMs = (coolingUntil - clock.now()).inWholeMilliseconds.coerceAtLeast(1L)
                        delay(waitMs)
                        if (askToken != token || !this@MapPlacesLayer.online || !active || !onScreen) {
                            return@launch
                        }
                        waitedCooling = true
                    }

                    val firstAt = clock.now()
                    val first = fetchPinakesArea(area)
                    if (askToken != token || !this@MapPlacesLayer.online || !active || (!fromUser && !onScreen)) {
                        return@launch
                    }
                    if (first != null) {
                        onPinakesSuccess(area, zoom, firstAt, first)
                        settled = true
                        return@launch
                    }

                    val rateRetryAt = activeRateLimit()
                    if (!immediateRetry && !waitedCooling && !_pinakesMissing.value) {
                        if (!onScreen) return@launch
                        val waitMs =
                            rateRetryAt
                                ?.let { (it - clock.now()).inWholeMilliseconds.coerceAtLeast(1L) }
                                ?: GRACE_RETRY_MS
                        delay(waitMs)
                        if (askToken != token || !this@MapPlacesLayer.online || !active || !onScreen) {
                            return@launch
                        }

                        val retryAt = clock.now()
                        val second = fetchPinakesArea(area)
                        if (askToken != token || !this@MapPlacesLayer.online || !active || !onScreen) {
                            return@launch
                        }
                        if (second != null) {
                            onPinakesSuccess(area, zoom, retryAt, second)
                            settled = true
                            return@launch
                        }
                        activeRateLimit()
                    }

                    askingArea = null
                    applyFallbackPlaces(
                        area,
                        token,
                        forceFollowed,
                        reportOutage = true,
                        useFollowed = this@MapPlacesLayer.online,
                    )
                    settled = true
                } finally {
                    if (askToken == token) {
                        askingArea = null
                        if (_state.value.loading) {
                            _state.value = _state.value.copy(loading = false)
                        }
                        if (!settled) {
                            health?.cancelRetry(ServicePart.Pinakes)
                        }
                    }
                }
            }
    }

    private suspend fun fetchPinakesArea(area: GeoBox): to.pubky.maps.place.AreaPlaces? = data.areaPlaces(area, MAX_PAGES)

    private fun onPinakesSuccess(
        area: GeoBox,
        zoom: Double,
        at: Instant,
        fetched: to.pubky.maps.place.AreaPlaces,
    ) {
        askingArea = null
        rateLimitedUntil = null
        shownFollowed = emptyList()
        _pinakesMissing.value = false
        health?.recovered(ServicePart.Pinakes, reporter = this)
        health?.recovered(ServicePart.Pinakes)
        rememberArea(Asked(area, zoom, at, fetched.more, fetched.places))
        _state.value = MapPlacesState(fetched.places, area, fetched.more, hidden = _state.value.hidden)
    }

    private suspend fun applyFallbackPlaces(
        area: GeoBox,
        token: Long,
        forceFollowed: Boolean,
        reportOutage: Boolean,
        useFollowed: Boolean,
    ) {
        if (reportOutage) reportOutage(rateLimited = activeRateLimit() != null)
        val kept = keptIn(area)
        if (askToken != token) return
        val carriedFollowed = if (useFollowed) shownFollowed.filter { area.contains(it.lat, it.lon) } else emptyList()
        val nonEmptyKept = kept?.takeIf { it.isNotEmpty() }
        if (nonEmptyKept != null || carriedFollowed.isNotEmpty()) {
            val initial = (kept.orEmpty() + carriedFollowed).distinctBy { it.uri }
            val initialFallback =
                when {
                    nonEmptyKept != null && carriedFollowed.isNotEmpty() -> MapPlacesFallback.FollowedAndOffline
                    nonEmptyKept != null -> MapPlacesFallback.OfflineAreas
                    else -> MapPlacesFallback.Followed
                }
            _state.value =
                MapPlacesState(
                    initial,
                    area,
                    initial.size >= MAX_PLACES,
                    hidden = _state.value.hidden,
                    fallback = initialFallback,
                    loading = useFollowed && activeViewerLoading(viewer(), followed),
                    unreachable = false,
                )
        }
        val activeViewer = if (useFollowed) viewer() else null
        val followedPlaces =
            if (activeViewer != null && followed != null) {
                (followed.placesIn(area, activeViewer, force = forceFollowed) as? SourceAnswer.Answered)?.value.orEmpty()
            } else {
                emptyList()
            }
        if (askToken != token) return
        if (useFollowed) shownFollowed = followedPlaces
        if (kept == null && followedPlaces.isEmpty()) {
            if (carriedFollowed.isNotEmpty() && _state.value.places == carriedFollowed) {
                _state.value = _state.value.copy(places = emptyList(), fallback = null, loading = false, unreachable = reportOutage)
            } else {
                _state.value = _state.value.copy(fallback = null, loading = false, unreachable = reportOutage)
            }
            return
        }
        val merged = (kept.orEmpty() + followedPlaces).distinctBy { it.uri }
        if (merged.isEmpty() && _state.value.places.isNotEmpty()) {
            _state.value = _state.value.copy(fallback = null, loading = false, unreachable = reportOutage)
            return
        }
        val fallback =
            when {
                followedPlaces.isNotEmpty() && !kept.isNullOrEmpty() -> MapPlacesFallback.FollowedAndOffline
                followedPlaces.isNotEmpty() -> MapPlacesFallback.Followed
                !kept.isNullOrEmpty() -> MapPlacesFallback.OfflineAreas
                else -> null
            }
        _state.value =
            MapPlacesState(
                merged,
                area,
                merged.size >= MAX_PLACES,
                hidden = _state.value.hidden,
                fallback = fallback,
                loading = false,
                unreachable = false,
            )
    }

    private fun activeViewerLoading(
        viewer: String?,
        followed: FollowedPlaceSource?,
    ): Boolean = viewer != null && followed != null

    /** The kept places in [area]; null without an offline area there, or when they cannot be read. */
    private suspend fun keptIn(area: GeoBox): List<MapPlace>? {
        val kept = offline ?: return null
        return withContext(io) {
            try {
                kept.placesIn(area, MAX_PLACES)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }
    }

    companion object {
        /** Below this zoom an area holds too many places for a request; a cluster endpoint will lift it. */
        const val MIN_ZOOM = 12.0

        /**
         * Up to 1,000 places (fewer from a Pinakes with pages under 500): enough for a city centre,
         * cheap for Pinakes' 120 requests a minute.
         */
        const val MAX_PAGES = 2

        /** As many places as [MAX_PAGES] pages of Pinakes hold. */
        private const val MAX_PLACES = MAX_PAGES * 500L

        /**
         * Asked areas are widened to a 1/16° grid (about 7 km), so a request never says where exactly the
         * user looks, and nearby views ask for the same area.
         */
        const val GRID_DEGREES = 0.0625

        private const val GRACE_RETRY_MS = 2_000L
        private const val MAX_CACHED_AREAS = 16
    }
}

internal val PINAKES_OUTAGE_RETRY_DELAYS = listOf(5.seconds, 15.seconds, 30.seconds, 60.seconds)

/**
 * Retries Pinakes automatically while [MapPlacesLayer.pinakesMissing] is true, the phone is
 * [online] (connected and not in Offline mode), and the map is on screen ([started]), honoring any
 * active `429 Retry-After` deadline so the notice clears by itself once Pinakes answers again.
 */
internal suspend fun retryUnavailablePinakes(
    layer: MapPlacesLayer,
    online: Flow<Boolean>,
    started: Flow<Boolean>,
    pinakesRetryAt: suspend () -> Instant?,
    clock: Clock = Clock.System,
    delays: List<Duration> = PINAKES_OUTAGE_RETRY_DELAYS,
) {
    var attempt = 0
    try {
        combine(layer.pinakesMissing, online, started, ::Triple)
            .distinctUntilChanged()
            .collectLatest { (missing, isOnline, onScreen) ->
                layer.setOnScreen(onScreen)
                if (!missing || !isOnline || !onScreen) {
                    attempt = 0
                    return@collectLatest
                }
                while (true) {
                    val backoff = delays[attempt.coerceAtMost(delays.lastIndex)]
                    val rateWait =
                        pinakesRetryAt()?.let { until ->
                            (until - clock.now()).takeIf { it > Duration.ZERO }
                        }
                    val wait = rateWait ?: backoff
                    delay(wait)
                    attempt++
                    layer.retryInBackground()
                    layer.awaitIdleRetry()
                }
            }
    } finally {
        layer.setOnScreen(false)
    }
}

/**
 * The map's view as a box on the globe. MapLibre gives longitudes of the world copy in view (they can
 * pass ±180); they are wrapped back. A view of the whole width is the whole width; a view across the
 * antimeridian has no single box and is null.
 */
fun viewBox(
    west: Double,
    south: Double,
    east: Double,
    north: Double,
): GeoBox? = splitViewBoxes(west, south, east, north).singleOrNull()

/**
 * Whether the layer may ask for the area in view. Not while a [PlaceSource.Coordinates] page is open
 * (typed coordinates, a dropped pin, a point saved from its own page and reopened) and the user has
 * not moved the map since: the view is around the point, which never leaves the phone.
 */
fun layerMayAsk(
    shownSource: PlaceSource?,
    movedByUserSinceShown: Boolean,
): Boolean = shownSource != PlaceSource.Coordinates || movedByUserSinceShown

/** The place page reference of a Pubky places layer pin. */
fun MapPlace.toPlaceRef(): PlaceRef =
    PlaceRef(
        uri = uri,
        name = name,
        point = geoPointOrNull(lat, lon),
        osm = osmIdFromUrl(uri),
        source = PlaceSource.Pinakes,
        category =
            category?.let { categoryOf(it.substringBefore('/'), it.substringAfter('/', "").ifEmpty { null }, photonType = null) }
                ?: type?.let(::schemaTypeLabel),
    )

/**
 * The OpenStreetMap element of a base map feature. OpenFreeMap's OpenMapTiles and VersaTiles'
 * Shortbread tiles (both built with Planetiler) give a feature the id `osm id × 10 + kind`: 1 node,
 * 2 way, 3 relation; 0 on aggregated transit stops, which are nodes. Checked against OpenStreetMap
 * on Zürich's tiles.
 */
fun osmIdOfTileFeature(id: Long): OsmId? {
    if (id < 10) return null
    val osm = id / 10
    val type =
        when (id % 10) {
            0L, 1L -> OsmType.Node
            2L -> OsmType.Way
            3L -> OsmType.Relation
            else -> return null
        }
    return OsmId(type, osm)
}

/** The source layers of points of interest in the base map schemas the app's styles use. */
val PoiSourceLayers = setOf("poi", "pois", "public_transport")

/**
 * The place page reference of a tapped base map point of interest: its OSM element, the name it
 * shows on the map, and its kind from the tile's `class`/`subclass` (OpenMapTiles) or tag keys
 * (Shortbread). Null without an OSM id or a name.
 */
fun tappedPlace(
    id: Long?,
    properties: Map<String, String>,
    point: GeoPoint,
): PlaceRef? {
    val osm = id?.let(::osmIdOfTileFeature) ?: return null
    val rawName = (properties["name"] ?: properties["name_int"])?.trim()?.ifEmpty { null } ?: return null
    val street = (properties["addr:street"] ?: properties["street"])?.trim()?.ifEmpty { null }
    val houseNumber = (properties["addr:housenumber"] ?: properties["housenumber"])?.trim()?.ifEmpty { null }
    val category =
        properties["subclass"]?.let { TAG_LABELS_BY_VALUE[it] ?: categoryOf(omtKeyOf(properties["class"], it), it, photonType = null) }
            ?: listOf("amenity", "shop", "tourism", "leisure", "historic", "office", "man_made")
                .firstNotNullOfOrNull { key -> properties[key]?.let { categoryOf(key, it, photonType = null) } }
            ?: properties["kind"]?.let { categoryOf("place", it, photonType = null) }
    val name =
        resolveAddressPlaceName(
            name = rawName,
            street = street,
            houseNumber = houseNumber,
            facts = properties,
            osmKey = properties["subclass"]?.let { omtKeyOf(properties["class"], it) } ?: properties["class"],
            osmValue = properties["subclass"],
            category = category,
        ) ?: rawName
    return PlaceRef(uri = osm.url, name = name, point = point, osm = osm, source = PlaceSource.Map, category = category)
}

/**
 * The OSM key of an OpenMapTiles subclass. OpenMapTiles groups many shop values under classes of
 * their own (`class=clothing_store`, `subclass=clothes`; `class=bicycle`, `subclass=bicycle`), so a
 * subclass that OpenMapTiles takes only from `shop` is a shop ("Clothes shop", as search says), and
 * any other subclass is named by its value under its class.
 */
private fun omtKeyOf(
    omtClass: String?,
    subclass: String,
): String = if (subclass in OMT_SHOP_VALUES) "shop" else omtClass ?: "amenity"

// The shop values of OpenMapTiles' POI layer (layers/poi/mapping.yaml, `def_poi_mapping_shop`),
// without `charity` and `ice_cream`, which it also takes from `office` and `amenity`. `charity` goes
// by its class (`class=office`, `subclass=charity` is a charity's office, not a shop); `ice_cream`
// is named by [TAG_LABELS_BY_VALUE] before its key is asked for.
internal val OMT_SHOP_VALUES =
    setOf(
        "accessories",
        "alcohol",
        "antiques",
        "art",
        "bag",
        "bakery",
        "beauty",
        "bed",
        "beverages",
        "bicycle",
        "books",
        "boutique",
        "butcher",
        "camera",
        "car",
        "car_repair",
        "car_parts",
        "carpet",
        "chemist",
        "chocolate",
        "clothes",
        "coffee",
        "computer",
        "confectionery",
        "convenience",
        "copyshop",
        "cosmetics",
        "deli",
        "delicatessen",
        "department_store",
        "doityourself",
        "dry_cleaning",
        "electronics",
        "erotic",
        "fabric",
        "farm",
        "florist",
        "frozen_food",
        "furniture",
        "garden_centre",
        "general",
        "gift",
        "greengrocer",
        "hairdresser",
        "hardware",
        "hearing_aids",
        "hifi",
        "interior_decoration",
        "jewelry",
        "kiosk",
        "lamps",
        "laundry",
        "locksmith",
        "mall",
        "massage",
        "mobile_phone",
        "motorcycle",
        "music",
        "musical_instrument",
        "newsagent",
        "optician",
        "outdoor",
        "paint",
        "perfume",
        "perfumery",
        "pet",
        "photo",
        "second_hand",
        "shoes",
        "sports",
        "stationery",
        "supermarket",
        "tailor",
        "tattoo",
        "ticket",
        "tobacco",
        "toys",
        "travel_agency",
        "video",
        "video_games",
        "watches",
        "weapons",
        "wholesale",
        "wine",
    )
