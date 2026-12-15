package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.search.SearchHttpException
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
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
        return PlaceRef(uri = element.url, name = name, point = GeoPoint(lat, lon), osm = element, source = PlaceSource.Map)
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
                val response = client.get(btcMapPlacesUrl(server, since)) { timeout { requestTimeoutMillis = timeoutMillis } }
                if (!response.status.isSuccess()) {
                    val retryAfter = response.headers[HttpHeaders.RetryAfter]?.trim()?.toLongOrNull()
                    throw SearchHttpException(response.status.value, retryAfter?.seconds)
                }
                parseBtcMapPlaces(response.bodyAsText())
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

/** The map's Bitcoin layer, as the user switched it and as the phone and the servers have it. */
sealed interface BitcoinLayerState {
    /** Switched off: nothing is read or asked. */
    data object Off : BitcoinLayerState

    /** Switched on, with no places on the phone yet: they are being read or asked for. */
    data object Loading : BitcoinLayerState

    /** The map draws [places], the copy on the phone. */
    data class Shown(
        val places: List<BitcoinPlace>,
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
 * Offline mode too. When no server answers and the phone has no places, the layer names the outage
 * in [health] (the map's one line) and is asked again at the next [show] or Try again; with places
 * on the phone it keeps drawing them. Call it on the main thread.
 */
class BitcoinLayer(
    private val source: BitcoinPlacesSource,
    private val file: BitcoinPlacesFile,
    private val scope: CoroutineScope,
    private val health: ServiceHealth? = null,
    private val clock: Clock = Clock.System,
    private val refreshEvery: Duration = 1.days,
    private val work: CoroutineDispatcher = Dispatchers.Default,
) {
    private val mutableState = MutableStateFlow<BitcoinLayerState>(BitcoinLayerState.Off)
    val state: StateFlow<BitcoinLayerState> = mutableState.asStateFlow()

    private var job: Job? = null

    /** The copy on the phone, once read; kept while the app runs, also while the layer is off. */
    private var kept: KeptBitcoinPlaces? = null
    private var read = false

    /** What the last [show] asked for, for Try again, and what the running job was started for. */
    private var askedFor: List<String> = emptyList()
    private var lastOnline = false
    private var runningFor: Pair<List<String>, Boolean>? = null

    /** Whether this layer named the outage in [health], so only it takes the line back. */
    private var reportedOutage = false

    init {
        health?.whenTriedAgain(ServicePart.Bitcoin) {
            if (mutableState.value != BitcoinLayerState.Unreachable) return@whenTriedAgain false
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
        askedFor = servers
        lastOnline = online
        // The same question already running goes on; another (Offline mode turned on, another list) replaces it.
        if (job?.isActive == true && runningFor == (servers to online)) return
        job?.cancel()
        runningFor = servers to online
        if (read) kept?.let { mutableState.value = BitcoinLayerState.Shown(it.places) }
        job =
            scope.launch {
                if (!read) {
                    mutableState.value = BitcoinLayerState.Loading
                    kept = readKept()
                    read = true
                }
                val onPhone = kept
                mutableState.value = onPhone?.let { BitcoinLayerState.Shown(it.places) } ?: BitcoinLayerState.Loading
                val due = onPhone == null || clock.now() - Instant.fromEpochMilliseconds(onPhone.fetchedAt) >= refreshEvery
                if (!due) return@launch
                if (!online || servers.isEmpty()) {
                    if (onPhone == null) mutableState.value = BitcoinLayerState.NeedsConnection
                    // Without a connection nothing is missing from a server: the offline icon says it.
                    recoverOutage()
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
                        kept = updated
                        mutableState.value = BitcoinLayerState.Shown(updated.places)
                        recoverOutage()
                        writeKept(updated)
                    }

                    SourceAnswer.Unreachable -> {
                        if (onPhone == null) {
                            mutableState.value = BitcoinLayerState.Unreachable
                            reportedOutage = true
                            health?.failed(ServicePart.Bitcoin)
                        }
                    }
                }
            }
    }

    /** Stops drawing the layer; an outage it named leaves the map's line. */
    fun hide() {
        job?.cancel()
        job = null
        mutableState.value = BitcoinLayerState.Off
        recoverOutage()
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
        // An unreadable copy is fetched again.
        return withContext(work) { runCatching { BtcMapJson.decodeFromString<KeptBitcoinPlaces>(text) }.getOrNull() }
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
