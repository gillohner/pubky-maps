package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import to.pubky.maps.config.reaches
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.net.ResponseLimits
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.search.getSearchText
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** A place BTC Map lists as taking bitcoin: an OpenStreetMap element tagged for it. */
@Serializable
data class BitcoinPlace(
    /** BTC Map's own number for the place. */
    val id: Long,
    val lat: Double,
    val lon: Double,
    val name: String? = null,
    /** The OpenStreetMap element, as BTC Map writes it: `node:123`, `way:45`, `relation:6`. */
    val osm: String,
) {
    val osmId: OsmId? get() = osmIdOfBtcMap(osm)

    /** The place page of the place: its OpenStreetMap element, as a point of interest tapped on the map. */
    fun toPlaceRef(): PlaceRef? {
        val element = osmId ?: return null
        val point = geoPointOrNull(lat, lon) ?: return null
        return PlaceRef(uri = element.url, name = name, point = point, osm = element, source = PlaceSource.Map)
    }
}

/** One place of a BTC Map answer, changed since the time asked for. */
data class BtcMapChange(
    /** BTC Map's number for the place. */
    val id: Long,
    /** The place as the map draws it; null when it is to go: deleted, or no longer with a point and an element. */
    val place: BitcoinPlace?,
    /** When BTC Map last changed it, by its own clock. */
    val updatedAt: Instant?,
)

/** The element of a BTC Map `osm_id` (`node:123`); null for anything else. */
fun osmIdOfBtcMap(osm: String): OsmId? {
    val type =
        when (osm.substringBefore(':')) {
            "node" -> OsmType.Node
            "way" -> OsmType.Way
            "relation" -> OsmType.Relation
            else -> return null
        }
    val id = osm.substringAfter(':', "").toLongOrNull()?.takeIf { it > 0 } ?: return null
    return OsmId(type, id)
}

/**
 * BTC Map's places API (`/v4/places`), asked for what the map draws only. Without [since] it lists
 * every place it has now; with it, every place changed after it, deleted ones too, so the copy on the
 * phone can be brought up to date. Only the changes ask for `deleted_at`: BTC Map lists its deleted
 * places whenever that field is asked for, which would add 13,776 dead entries (2.5 MB) to the whole set.
 */
fun btcMapPlacesUrl(
    server: String,
    since: Instant?,
): String =
    URLBuilder(server)
        .apply {
            appendPathSegments("v4", "places")
            if (since == null) {
                parameters.append("fields", BTC_MAP_FIELDS)
            } else {
                parameters.append("fields", "$BTC_MAP_FIELDS,deleted_at")
                parameters.append("updated_since", since.toString())
            }
        }.buildString()

/**
 * Each place of a BTC Map answer: drawn when it has a point and an OpenStreetMap element and is not
 * deleted, else to go (a deleted entry may come without either). Throws on an answer that is no list of places.
 */
fun parseBtcMapPlaces(json: String): List<BtcMapChange> =
    BtcMapJson.decodeFromString<List<BtcMapPlaceJson>>(json).map { entry ->
        val lat = entry.lat?.takeIf { it in -90.0..90.0 }
        val lon = entry.lon?.takeIf { it in -180.0..180.0 }
        val osm = entry.osmId?.takeIf { osmIdOfBtcMap(it) != null }
        val place =
            if (entry.deletedAt == null && lat != null && lon != null && osm != null) {
                BitcoinPlace(entry.id, lat, lon, entry.name?.trim()?.takeIf { it.isNotEmpty() }, osm)
            } else {
                null
            }
        BtcMapChange(entry.id, place, entry.updatedAt?.let(::instantOrNull))
    }

/** [kept] with [changes] applied: a changed place replaces the one of its number, one to go goes; ordered by number. */
fun mergeBtcMap(
    kept: List<BitcoinPlace>,
    changes: List<BtcMapChange>,
): List<BitcoinPlace> {
    val byId = kept.associateByTo(LinkedHashMap()) { it.id }
    for (change in changes) {
        val place = change.place
        if (place == null) byId.remove(change.id) else byId[change.id] = place
    }
    return byId.values.sortedBy { it.id }
}

/** The places BTC Map's servers list, the whole set or what changed since a time. */
fun interface BitcoinPlacesSource {
    suspend fun changes(
        servers: List<String>,
        since: Instant?,
    ): SourceAnswer<List<BtcMapChange>>
}

/**
 * BTC Map over HTTP: asks the servers of the list in order; one that fails (no connection, timeout,
 * error status, an answer that is no list of places) hands over to the next, a 429 is skipped until
 * its Retry-After. The whole set is about 4.3 MB (BTC Map compresses only with Brotli, which Android's
 * HTTP client does not ask for), so that request may take minutes; the changes take one.
 */
class HttpBtcMap(
    private val client: HttpClient,
) : BitcoinPlacesSource {
    private val fallback = ServerFallback()

    override suspend fun changes(
        servers: List<String>,
        since: Instant?,
    ): SourceAnswer<List<BtcMapChange>> =
        fallback.first(servers) { server ->
            // Off the caller's thread: the whole set is a 4 MB text before it is read.
            withContext(Dispatchers.Default) {
                val timeoutMillis = if (since == null) WHOLE_SET_TIMEOUT_MS else CHANGES_TIMEOUT_MS
                val text =
                    client.getSearchText(btcMapPlacesUrl(server, since), ResponseLimits.BULK_FEED_BYTES, accept = null) {
                        timeout { requestTimeoutMillis = timeoutMillis }
                    }
                parseBtcMapPlaces(text)
            }
        }
}

/** The copy of BTC Map's places on the phone, as one text. */
interface BitcoinPlacesFile {
    /** The text last written; null when there is none or it cannot be read. */
    suspend fun read(): String?

    suspend fun write(text: String)
}

/** The places on the phone: when they were last brought up to date, and BTC Map's latest change among them. */
@Serializable
data class KeptBitcoinPlaces(
    /** When the phone last had an answer (its own clock, milliseconds since 1970). */
    val fetchedAt: Long,
    /** BTC Map's latest change in the answers so far (its clock), asked from next time. */
    val since: String? = null,
    val places: List<BitcoinPlace>,
)

/** The OpenStreetMap bitcoin place for [osm] at ([lat], [lon]), with [name] when known. */
fun osmBitcoinPlace(
    osm: OsmId,
    lat: Double,
    lon: Double,
    name: String?,
): BitcoinPlace = BitcoinPlace(id = 0L, lat = lat, lon = lon, name = name, osm = "${osm.type.name.lowercase()}:${osm.id}")

/**
 * Places OpenStreetMap says take bitcoin (`currency:XBT=yes`, `payment:lightning=yes`,
 * `payment:lightning_contactless=yes` or `payment:onchain=yes`) held on the phone (downloaded
 * regions and custom offline areas), read without a connection. Calls may block on disk.
 */
fun interface KeptBitcoinOsmPlaces {
    fun bitcoinIn(box: GeoBox): List<BitcoinPlace>
}

/**
 * An element's kept OpenStreetMap bitcoin acceptance paired with when its details were fetched
 * ([fetchedAt], epoch ms). [place] is null when the newest details held for [osm] carry none
 * of the bitcoin tags, so it suppresses older sources' badges for that element too.
 */
data class TimedBitcoin(
    val osm: OsmId,
    val place: BitcoinPlace?,
    val fetchedAt: Long,
)

/**
 * [KeptBitcoinOsmPlaces] that also names when each place's details were fetched, so custom areas
 * and downloaded regions can prefer whichever has newer data for the same element.
 */
interface TimedBitcoinPlaces : KeptBitcoinOsmPlaces {
    fun timedBitcoinIn(box: GeoBox): List<TimedBitcoin>

    override fun bitcoinIn(box: GeoBox): List<BitcoinPlace> =
        timedBitcoinIn(box)
            .sortedByDescending { it.fetchedAt }
            .distinctBy { it.osm }
            .mapNotNull { it.place }
}

/** The map's Bitcoin layer, as the user switched it and as the phone and the servers have it. */
sealed interface BitcoinLayerState {
    /** Switched off: nothing is read or asked. */
    data object Off : BitcoinLayerState

    /** Switched on, with no places on the phone yet: they are being read or asked for. */
    data object Loading : BitcoinLayerState

    /** The map draws [places] from BTC Map, plus any [osmPlaces] BTC Map lacks from kept regions and areas. */
    data class Shown(
        val places: List<BitcoinPlace>,
        val osmPlaces: List<BitcoinPlace> = emptyList(),
        /**
         * Online with no BTC Map list on the phone and no BTC Map server answered, while [osmPlaces]
         * still draw from kept regions and areas.
         */
        val unreachable: Boolean = false,
        /** True when at least one shown place lies inside the current map view (or before a view is known). */
        val hasInView: Boolean = true,
        /** Nearest known Bitcoin place outside the current view when [hasInView] is false. */
        val nearestOutOfView: GeoPoint? = null,
    ) : BitcoinLayerState

    /** Switched on with no places on the phone and no connection, Offline mode or no server in the list: nothing to draw, nobody asked. */
    data object NeedsConnection : BitcoinLayerState

    /** Switched on with no places on the phone, and no server of the list answered. */
    data object Unreachable : BitcoinLayerState
}

/**
 * Runs the map's Bitcoin layer. BTC Map's whole set of places is fetched once and kept on the phone
 * ([file]); from then on only what changed since BTC Map's latest change is asked, at most once a
 * [refreshEvery], checked each time [show] runs with a connection (no timer). The request names no place
 * and no area, so the servers never learn where the user looks; the map draws from the phone, in
 * Offline mode too. From [MIN_OSM_ZOOM], [onCameraIdle] also reads kept regions and custom offline
 * areas ([offline]) for OpenStreetMap bitcoin places (`currency:XBT`, `payment:lightning*`,
 * `payment:onchain`) that BTC Map lacks, with no network request. When no BTC Map server answers and
 * the phone has no BTC Map copy, the layer names the outage in [health] (the map's notice) and is
 * asked again at the next [show] or Try again, while still drawing any [offline] places in view; with
 * BTC Map's copy on the phone it keeps drawing it. Call it on the main thread.
 */
class BitcoinLayer(
    private val source: BitcoinPlacesSource,
    private val file: BitcoinPlacesFile,
    private val scope: CoroutineScope,
    private val health: ServiceHealth? = null,
    private val clock: Clock = Clock.System,
    private val refreshEvery: Duration = 1.days,
    private val work: CoroutineDispatcher = Dispatchers.Default,
    private val offline: KeptBitcoinOsmPlaces? = null,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutableState = MutableStateFlow<BitcoinLayerState>(BitcoinLayerState.Off)
    val state: StateFlow<BitcoinLayerState> = mutableState.asStateFlow()

    private var job: Job? = null
    private var offlineJob: Job? = null
    private var viewMatchJob: Job? = null

    /** The copy on the phone, once read; kept while the app runs, also while the layer is off. */
    private var kept: KeptBitcoinPlaces? = null
    private var btcMapOsmIds: Set<OsmId> = emptySet()
    private var read = false
    private var shown = false

    /** Kept OSM bitcoin places in [lastView], before deduplication against [btcMapOsmIds]. */
    private var offlineInView: List<BitcoinPlace> = emptyList()
    private var lastView: GeoBox? = null
    private var lastZoom: Double = 0.0
    private var viewMatch: Pair<Boolean, GeoPoint?> = true to null

    /** What the last [show] asked for, for Try again, and what the running job was started for. */
    private var askedFor: List<String> = emptyList()
    private var lastOnline = false
    private var runningFor: Pair<List<String>, Boolean>? = null
    private var btcMapFailed = false

    /** Whether this layer named the outage in [health], so only it takes the outage back. */
    private var reportedOutage = false

    init {
        health?.whenTriedAgain(ServicePart.Bitcoin) {
            val current = mutableState.value
            val unreachable =
                current == BitcoinLayerState.Unreachable || (current as? BitcoinLayerState.Shown)?.unreachable == true
            if (!unreachable) return@whenTriedAgain false
            show(askedFor, lastOnline)
            true
        }
    }

    /**
     * Draws the places on the phone, and with [online] brings them up to date from the first server
     * of [servers] that answers when they are older than a day (or there are none).
     */
    fun show(
        servers: List<String>,
        online: Boolean,
    ) {
        val wasShown = shown
        shown = true
        askedFor = servers
        lastOnline = online
        // The same question already running goes on; another (Offline mode turned on, another list) replaces it.
        if (wasShown && job?.isActive == true && runningFor == (servers to online)) return
        job?.cancel()
        runningFor = servers to online
        btcMapFailed = false
        lastView?.let { view ->
            if (lastZoom reaches MIN_OSM_ZOOM && offlineJob?.isActive != true) refreshOffline(view)
        }
        publishState()
        job =
            scope.launch {
                if (!read) {
                    val loaded = readKept()
                    val ids = if (loaded == null) emptySet() else withContext(work) { loaded.places.mapNotNull { it.osmId }.toSet() }
                    kept = loaded
                    btcMapOsmIds = ids
                    read = true
                }
                refreshViewMatch()
                publishState()
                val onPhone = kept
                val nowInstant = clock.now()
                val due =
                    onPhone == null ||
                        onPhone.fetchedAt > nowInstant.toEpochMilliseconds() ||
                        nowInstant - Instant.fromEpochMilliseconds(onPhone.fetchedAt) >= refreshEvery
                if (!due) {
                    recoverOutage()
                    return@launch
                }
                if (!online || servers.isEmpty()) {
                    // Without a connection nothing is missing from a server: the offline icon says it.
                    recoverOutage()
                    publishState()
                    return@launch
                }
                val since = onPhone?.since?.let(::instantOrNull)?.minus(SINCE_OVERLAP)
                val answer =
                    try {
                        source.changes(servers, since)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Not a server's failure (the fallback takes those): nothing new, asked again next time.
                        SourceAnswer.Unreachable
                    }
                when (answer) {
                    is SourceAnswer.Answered -> {
                        val updated = withContext(work) { updatedCopy(onPhone.takeIf { since != null }, answer.value) }
                        val updatedIds = withContext(work) { updated.places.mapNotNull { it.osmId }.toSet() }
                        kept = updated
                        btcMapOsmIds = updatedIds
                        btcMapFailed = false
                        recoverOutage()
                        refreshViewMatch()
                        publishState()
                        writeKept(updated)
                    }

                    SourceAnswer.Unreachable -> {
                        if (onPhone == null) {
                            btcMapFailed = true
                            reportedOutage = true
                            health?.failed(ServicePart.Bitcoin)
                            publishState()
                        }
                    }
                }
            }
    }

    /**
     * The camera rested on [view] at [zoom] with the layer on; reads kept regions and areas for
     * OpenStreetMap bitcoin places from [MIN_OSM_ZOOM].
     */
    fun onCameraIdle(
        view: GeoBox,
        zoom: Double,
    ) {
        lastView = view
        lastZoom = zoom
        if (!(zoom reaches MIN_OSM_ZOOM)) {
            offlineJob?.cancel()
            offlineInView = emptyList()
            if (shown) {
                refreshViewMatch()
                publishState()
            }
            return
        }
        if (shown) {
            refreshOffline(view)
            refreshViewMatch()
        }
    }

    /** Stops drawing the layer; an outage it named leaves the map's notice. */
    fun hide() {
        shown = false
        job?.cancel()
        job = null
        offlineJob?.cancel()
        offlineJob = null
        viewMatchJob?.cancel()
        viewMatchJob = null
        offlineInView = emptyList()
        lastView = null
        viewMatch = true to null
        btcMapFailed = false
        mutableState.value = BitcoinLayerState.Off
        recoverOutage()
    }

    private fun refreshOffline(view: GeoBox) {
        offlineJob?.cancel()
        val keptOffline = offline ?: return
        offlineJob =
            scope.launch {
                val loaded =
                    withContext(io) {
                        try {
                            keptOffline.bitcoinIn(view)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            emptyList()
                        }
                    }
                if (!shown) return@launch
                offlineInView = loaded
                refreshViewMatch()
                publishState()
            }
    }

    private fun refreshViewMatch() {
        val view = lastView
        if (!shown || view == null) {
            viewMatchJob?.cancel()
            viewMatch = true to null
            return
        }
        val places = kept?.places.orEmpty()
        val extra = if (btcMapOsmIds.isEmpty()) offlineInView else offlineInView.filter { it.osmId !in btcMapOsmIds }
        val zoom = lastZoom
        if (places.isEmpty() && extra.isEmpty()) {
            viewMatchJob?.cancel()
            viewMatch = false to null
            publishState()
            return
        }
        viewMatchJob?.cancel()
        viewMatchJob =
            scope.launch {
                val result = withContext(work) { computeBitcoinViewMatch(view, zoom, places, extra) }
                if (!shown || lastView != view || lastZoom != zoom) return@launch
                viewMatch = result
                publishState()
            }
    }

    private fun publishState() {
        if (!shown) {
            mutableState.value = BitcoinLayerState.Off
            return
        }
        if (!read) {
            mutableState.value = BitcoinLayerState.Loading
            return
        }
        val onPhone = kept
        val extra = if (btcMapOsmIds.isEmpty()) offlineInView else offlineInView.filter { it.osmId !in btcMapOsmIds }
        val canAsk = lastOnline && askedFor.isNotEmpty()
        if (onPhone != null) {
            mutableState.value =
                BitcoinLayerState.Shown(
                    places = onPhone.places,
                    osmPlaces = extra,
                    hasInView = viewMatch.first,
                    nearestOutOfView = viewMatch.second,
                )
            return
        }
        if (extra.isNotEmpty()) {
            mutableState.value =
                BitcoinLayerState.Shown(
                    places = emptyList(),
                    osmPlaces = extra,
                    unreachable = canAsk && btcMapFailed,
                    hasInView = viewMatch.first,
                    nearestOutOfView = viewMatch.second,
                )
            return
        }
        mutableState.value =
            when {
                !canAsk -> BitcoinLayerState.NeedsConnection
                btcMapFailed -> BitcoinLayerState.Unreachable
                else -> BitcoinLayerState.Loading
            }
    }

    companion object {
        /** From this zoom kept regions and areas add OpenStreetMap bitcoin places that BTC Map lacks. */
        const val MIN_OSM_ZOOM = 14.0

        /** From this zoom small amber dots switch to full 20 dp Bitcoin badges. */
        const val BADGE_MIN_ZOOM = 16.0
    }

    /** [onPhone] with [changes]; without a copy (or one never asked from a time), [changes] is the whole set. */
    private fun updatedCopy(
        onPhone: KeptBitcoinPlaces?,
        changes: List<BtcMapChange>,
    ): KeptBitcoinPlaces {
        val newest = (listOfNotNull(onPhone?.since?.let(::instantOrNull)) + changes.mapNotNull { it.updatedAt }).maxOrNull()
        return KeptBitcoinPlaces(
            fetchedAt = clock.now().toEpochMilliseconds(),
            since = newest?.toString(),
            places = mergeBtcMap(onPhone?.places.orEmpty(), changes),
        )
    }

    private suspend fun readKept(): KeptBitcoinPlaces? {
        val text =
            try {
                file.read()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } ?: return null
        // An unreadable copy (or corrupt epoch/coordinates) is filtered or fetched again.
        return withContext(work) {
            val decoded = runCatching { BtcMapJson.decodeFromString<KeptBitcoinPlaces>(text) }.getOrNull() ?: return@withContext null
            if (decoded.fetchedAt !in 0L..MAX_BTC_MAP_EPOCH_MS) return@withContext null
            val validPlaces = decoded.places.filter { geoPointOrNull(it.lat, it.lon) != null && it.osmId != null }
            decoded.copy(places = validPlaces)
        }
    }

    private suspend fun writeKept(copy: KeptBitcoinPlaces) {
        val text = withContext(work) { BtcMapJson.encodeToString(KeptBitcoinPlaces.serializer(), copy) }
        try {
            file.write(text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A copy that could not be written is asked for again at the next start.
        }
    }

    private fun recoverOutage() {
        if (!reportedOutage) return
        reportedOutage = false
        health?.recovered(ServicePart.Bitcoin)
    }
}

internal fun computeBitcoinViewMatch(
    view: GeoBox,
    zoom: Double,
    places: List<BitcoinPlace>,
    osmPlaces: List<BitcoinPlace>,
): Pair<Boolean, GeoPoint?> {
    val visibleBtc = places.any { geoPointOrNull(it.lat, it.lon)?.let(view::contains) == true }
    val visibleOsm =
        zoom reaches BitcoinLayer.MIN_OSM_ZOOM &&
            osmPlaces.any { geoPointOrNull(it.lat, it.lon)?.let(view::contains) == true }
    if (visibleBtc || visibleOsm) return true to null
    val candidates = if (zoom reaches BitcoinLayer.MIN_OSM_ZOOM) places + osmPlaces else places
    if (candidates.isEmpty()) return false to null
    val center = view.centerOrNull() ?: return false to null
    val nearest =
        candidates
            .mapNotNull { candidate -> geoPointOrNull(candidate.lat, candidate.lon) }
            .minByOrNull { distanceMeters(center, it) }
    return false to nearest
}

private fun instantOrNull(text: String): Instant? = runCatching { Instant.parse(text) }.getOrNull()

@Serializable
private data class BtcMapPlaceJson(
    val id: Long,
    val lat: Double? = null,
    val lon: Double? = null,
    val name: String? = null,
    @SerialName("osm_id") val osmId: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

/** What the map needs of a place: where it is, its name, and its OpenStreetMap element for the page. */
private const val BTC_MAP_FIELDS = "id,lat,lon,name,osm_id,updated_at"

/**
 * Changes are asked from an hour before BTC Map's latest one: a change saved late with an earlier time
 * is not missed, and one asked twice is applied twice to the same effect.
 */
private val SINCE_OVERLAP = 1.hours

/**
 * The whole set is about 4.3 MB uncompressed (30,005 places, 2026-12-15): three minutes take it in at
 * 0.2 Mbit/s, a slow mobile connection. The changes of a day are some 20 kB, of a week some 130 kB.
 */
private const val WHOLE_SET_TIMEOUT_MS = 180_000L

private const val CHANGES_TIMEOUT_MS = 60_000L

private val BtcMapJson = Json { ignoreUnknownKeys = true }

private const val MAX_BTC_MAP_EPOCH_MS = 253_402_300_799_999L
