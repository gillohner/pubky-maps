package to.pubky.maps.offline

import app.cash.sqldelight.db.SqlDriver
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.http.parameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.net.OfflineModeGate
import to.pubky.maps.net.ResponseLimits
import to.pubky.maps.net.ResponseSizeLimit
import to.pubky.maps.net.submitFormLimited
import to.pubky.maps.offline.db.DetailsInBox
import to.pubky.maps.offline.db.OfflinePlacesDatabase
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.KeptPlaceDetails
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.StopVehicle
import to.pubky.maps.place.TimedBitcoin
import to.pubky.maps.place.TimedBitcoinPlaces
import to.pubky.maps.place.TimedMotorhome
import to.pubky.maps.place.TimedMotorhomePlaces
import to.pubky.maps.place.TimedVegan
import to.pubky.maps.place.TimedVeganPlaces
import to.pubky.maps.place.TimedWheelchair
import to.pubky.maps.place.TimedWheelchairPlaces
import to.pubky.maps.place.VeganPlace
import to.pubky.maps.place.WheelchairPlace
import to.pubky.maps.place.expandedForSiteProximity
import to.pubky.maps.place.filterTimedMotorhomes
import to.pubky.maps.place.hasBitcoinFromFacts
import to.pubky.maps.place.isPoiDetailsKind
import to.pubky.maps.place.isWheelchairPlaceKind
import to.pubky.maps.place.motorhomePlaceFromFacts
import to.pubky.maps.place.osmBitcoinPlace
import to.pubky.maps.place.veganFromFacts
import to.pubky.maps.place.wheelchairFromFacts
import to.pubky.maps.search.CountryLanguages
import to.pubky.maps.search.SearchJson
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.UnmappedRegionException
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.search.readSearchTextOrThrow
import to.pubky.maps.search.searchHttpEngine
import to.pubky.maps.search.searchUserAgent
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * OpenStreetMap link tags fetched alongside [OsmDetails.KEYS] for offline custom areas so place
 * pages without a Pinakes card still discover Wikipedia introductions and Wikivoyage travel guides.
 */
internal val WIKI_DETAIL_KEYS: List<String> = listOf("wikipedia", "wikidata", "wikivoyage")

/**
 * OpenStreetMap transit vehicle tags fetched alongside [OsmDetails.KEYS] for offline custom areas
 * so street-level stops show the modes they serve ("Tram and bus stop") even without Pinakes.
 */
internal val TRANSIT_MODE_KEYS: List<String> = StopVehicle.entries.map { it.osmKey }

/** Every OpenStreetMap tag [OverpassPlaceDetails] asks Overpass for and keeps per named element. */
internal val OVERPASS_DETAIL_KEYS: List<String> =
    OsmDetails.KEYS + WIKI_DETAIL_KEYS + TRANSIT_MODE_KEYS + OsmDetails.CHARGER_OUTPUT_KEYS + OsmDetails.MOTORHOME_EXTRA_KEYS

/** The OpenStreetMap details of the element [osm]: its tags of [OVERPASS_DETAIL_KEYS] that have a value. */
data class ElementDetails(
    val osm: OsmId,
    val facts: Map<String, String>,
)

/** Where the details of an area's places come from. */
fun interface PlaceDetailsSource {
    /**
     * The details of the named elements in the zoom-14 tiles of [bounds] ([tileBounds]: what the area's
     * map and place index hold) that have any; unreachable when no server gave them whole.
     */
    suspend fun detailsIn(bounds: AreaBounds): SourceAnswer<List<ElementDetails>>
}

/** Where the details of the offline areas are kept. Calls block on disk. */
interface OfflineDetailsStore : KeptPlaceDetails {
    /** The areas kept here, each with when its details were fetched (epoch ms). */
    fun areas(): Map<String, Long>

    /** Keeps [details], fetched at [fetchedAt], as those of [area], in place of those it had. */
    fun replace(
        area: String,
        fetchedAt: Long,
        details: List<ElementDetails>,
    )

    fun delete(area: String)
}

/**
 * Keeps the OpenStreetMap details (opening hours, phone, website, ...) of the places in the offline
 * areas ([maps]) in [store], so a place page shows them without a connection when it has no Pinakes
 * card. An area's details are fetched from [source] once it is listed (the map tiles do not need to
 * be there), then again after [refresh] on a network Android does not count as metered
 * ([unmetered]), and deleted with the area; an area deleted while it is asked about is neither asked
 * about further nor kept. One request goes out at a time, at least [requestGap] after the one before
 * ended (also across syncs), as public Overpass servers ask. An area that fails is tried again after
 * [retry], then after twice as long at each failure up to [MAX_BACKOFF], so an area no server can
 * answer does not load the shared servers every half hour; it goes after the others, and a sync
 * stops at the second failure (no connection fails every area alike).
 */
class OfflinePlaceDetails(
    private val maps: StateFlow<OfflineMapsState>,
    private val source: PlaceDetailsSource,
    private val store: OfflineDetailsStore,
    private val scope: CoroutineScope,
    private val unmetered: () -> Boolean,
    private val clock: Clock = Clock.System,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val refresh: Duration = REFRESH,
    private val retry: Duration = RETRY,
    private val requestGap: Duration = REQUEST_GAP,
) {
    /** Counts the ticks of [retry], so the same list of areas is looked at again. */
    private val ticks = MutableStateFlow(0)

    /**
     * Areas whose last fetch in this process failed: how many times in a row, the count of failures
     * when it last did (they go after the others, the one that failed longest ago first), and when
     * (epoch ms).
     */
    private class Failure(
        val times: Int,
        val order: Int,
        val at: Long,
    )

    private val failing = mutableMapOf<String, Failure>()
    private var failureCount = 0

    /** When the last request ended (epoch ms); the next waits [requestGap] after it. */
    private var lastRequestAt: Long? = null

    fun start() {
        scope.launch {
            val lists =
                maps
                    .filterIsInstance<OfflineMapsState.Ready>()
                    .map { ready -> ready.maps.mapNotNull { map -> map.bounds?.let { map.id to it } } }
                    .distinctUntilChanged()
            combine(lists, ticks) { list, _ -> list }
                .conflate()
                .collect { sync(it) }
        }
        scope.launch {
            while (true) {
                delay(retry)
                ticks.update { it + 1 }
            }
        }
    }

    private suspend fun sync(areas: List<Pair<String, AreaBounds>>) {
        val kept = onDisk { store.areas() } ?: return
        val listed = areas.map { it.first }.toSet()
        (kept.keys - listed).forEach { area -> onDisk { store.delete(area) } }
        failing.keys.retainAll(listed)
        var failures = 0
        for ((area, bounds) in areas.sortedBy { failing[it.first]?.order ?: -1 }) {
            val fetchedAt = kept[area]
            val now = clock.now().toEpochMilliseconds()
            val due = fetchedAt == null || ((now - fetchedAt) >= refresh.inWholeMilliseconds && unmetered())
            if (!due || backingOff(area, now)) continue
            lastRequestAt?.let { last -> delay((last + requestGap.inWholeMilliseconds - clock.now().toEpochMilliseconds()).milliseconds) }
            if (!stillListed(area)) continue
            val answer = source.detailsIn(bounds)
            lastRequestAt = clock.now().toEpochMilliseconds()
            when (answer) {
                is SourceAnswer.Answered -> {
                    if (stillListed(area)) onDisk { store.replace(area, now, answer.value) }
                    failing -= area
                }

                SourceAnswer.Unreachable -> {
                    failing[area] = Failure(times = (failing[area]?.times ?: 0) + 1, order = failureCount++, at = lastRequestAt ?: now)
                    if (++failures >= 2) return
                }
            }
        }
    }

    /** [area] failed less than its backoff ago: [retry] after one failure, twice as long after each next one, at most [MAX_BACKOFF]. */
    private fun backingOff(
        area: String,
        now: Long,
    ): Boolean {
        val failure = failing[area] ?: return false
        val backoff = (retry * (1 shl (failure.times - 1).coerceIn(0, 20)).toDouble()).coerceAtMost(MAX_BACKOFF)
        // A tick may come a moment early: a minute's slack keeps the first retry at the first tick.
        return now - failure.at < (backoff - 1.minutes).inWholeMilliseconds
    }

    /** [area] is in the offline maps' list now (the user did not delete it since the sync began). */
    private fun stillListed(area: String): Boolean = (maps.value as? OfflineMapsState.Ready)?.maps?.any { it.id == area } == true

    /** Runs [block] on [io]; null when the disk failed (the next tick tries again). */
    private suspend fun <T> onDisk(block: () -> T): T? =
        withContext(io) {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }

    companion object {
        /** Opening hours and phone numbers change slowly; a week keeps them close with one request an area. */
        val REFRESH = 7.days

        val RETRY = 30.minutes

        /** The longest wait before an area that keeps failing is asked about again. */
        val MAX_BACKOFF = 1.days

        /** Public Overpass servers are shared by everyone; areas are asked about one at a time, slowly. */
        val REQUEST_GAP = 10.seconds
    }
}

/**
 * The details of an area's places from Overpass, through its server list ([servers], read at every
 * request, so a settings change applies to the next one): one query for the named elements in the
 * area with any of [OVERPASS_DETAIL_KEYS], as tab-separated lines of only those tags (up to 32 MiB; the
 * largest 46×46 z14 area measured 16,515,295 B in Paris, where JSON of all tags is several times more). An answer
 * that does not end with the query's end line was cut off (a timeout or memory limit on the server)
 * and moves on to the next server, as does an error status; a 429 skips the server for a while
 * ([ServerFallback]). An empty answer moves on too, as a server may hold one region only
 * (dresel.systems' default endpoint has Europe): an area with no details is taken as such only when
 * every server of the list answered it empty.
 */
class OverpassPlaceDetails(
    private val client: HttpClient,
    private val servers: () -> List<String>,
    clock: Clock = Clock.System,
    private val fallback: ServerFallback = ServerFallback(clock, backOffOnFailure = true),
) : PlaceDetailsSource {
    override suspend fun detailsIn(bounds: AreaBounds): SourceAnswer<List<ElementDetails>> {
        val tileBox = tileBounds(bounds)
        CountryLanguages.ensureLoaded()
        val orderedServers =
            ServerDefaults.overpassServersForBox(
                servers(),
                GeoBox(tileBox.west, tileBox.south, tileBox.east, tileBox.north),
            )
        var empty = 0
        val answer =
            fallback.first(orderedServers) { server ->
                val text =
                    client.submitFormLimited(
                        server,
                        parameters { append("data", overpassDetailsQuery(tileBox)) },
                        ResponseLimits.OVERPASS_AREA_BYTES,
                    ) { response ->
                        response.readSearchTextOrThrow(ResponseLimits.OVERPASS_AREA_BYTES)
                    }
                val details = withContext(Dispatchers.Default) { parseOverpassDetails(text) } ?: throw OverpassCutOff()
                if (details.isEmpty()) {
                    empty++
                    throw OverpassEmpty()
                }
                details
            }
        // Every server answered, none with an element: the area has no details.
        if (answer == SourceAnswer.Unreachable && orderedServers.isNotEmpty() && empty == orderedServers.size) {
            return SourceAnswer.Answered(emptyList(), orderedServers.last())
        }
        return answer
    }
}

/** An Overpass answer that ended before the query's end line. */
private class OverpassCutOff : Exception("The Overpass answer was cut off")

/** A whole Overpass answer with no element: the next server may cover the area. */
private class OverpassEmpty : UnmappedRegionException("The Overpass answer has no element")

/** The first cell of the line the query ends with: a complete answer has it last. */
private const val END_LINE = "end"

/** The server-side limit of one query; the client waits a little longer for the answer to arrive. */
private const val QUERY_TIMEOUT_S = 180

/**
 * The Overpass query for the details of the named elements in [bounds]: nodes, ways and relations
 * with a name and one of [OVERPASS_DETAIL_KEYS], as CSV of type, id and those tags, then a line [END_LINE].
 */
internal fun overpassDetailsQuery(bounds: AreaBounds): String {
    val columns = OVERPASS_DETAIL_KEYS.joinToString(",") { "\"$it\"" }
    val keys = OVERPASS_DETAIL_KEYS.joinToString("|")
    val box =
        listOf(
            degrees(bounds.south, up = false),
            degrees(bounds.west, up = false),
            degrees(bounds.north, up = true),
            degrees(bounds.east, up = true),
        ).joinToString(",")
    return "[out:csv(::type,::id,$columns;false)][timeout:$QUERY_TIMEOUT_S][bbox:$box];" +
        "nwr[name][~\"^($keys)$\"~\".\"];out qt;make $END_LINE;out;"
}

/**
 * [value] with six decimals, rounded [up] or down (so a box is never cut inward), and never in
 * exponent notation ("8.000010", "-0.000100"). A value that already has six decimals keeps them,
 * whatever the binary noise of its product.
 */
internal fun degrees(
    value: Double,
    up: Boolean,
): String {
    val scaled = value * 1_000_000
    val micro = (if (up) ceil(scaled - ROUNDING_SLACK) else floor(scaled + ROUNDING_SLACK)).toLong()
    val sign = if (micro < 0) "-" else ""
    val whole = abs(micro)
    return "$sign${whole / 1_000_000}.${(whole % 1_000_000).toString().padStart(6, '0')}"
}

/** A thousandth of the last decimal (0.1 mm): below it a product's binary noise is not rounded outward. */
private const val ROUNDING_SLACK = 0.001

/**
 * The elements of an answer to [overpassDetailsQuery], each with the tags it has a value for; null
 * when the answer does not end with the end line (cut off). A record with another number of cells
 * than the query's columns is left out.
 */
internal fun parseOverpassDetails(text: String): List<ElementDetails>? {
    val columns = 2 + OVERPASS_DETAIL_KEYS.size
    val details = ArrayList<ElementDetails>()
    var complete = false
    for (cells in overpassRecords(text)) {
        if (cells.size == 1 && cells[0].isBlank()) continue
        complete = cells.size == columns && cells[0] == END_LINE
        if (complete || cells.size != columns) continue
        val type =
            when (cells[0]) {
                "node" -> OsmType.Node
                "way" -> OsmType.Way
                "relation" -> OsmType.Relation
                else -> continue
            }
        val id = cells[1].toLongOrNull() ?: continue
        val facts =
            OVERPASS_DETAIL_KEYS
                .zip(cells.subList(2, columns))
                .mapNotNull { (key, cell) -> cell.trim().takeIf { it.isNotEmpty() }?.let { key to it } }
                .toMap()
        if (facts.isNotEmpty()) details += ElementDetails(OsmId(type, id), facts)
    }
    return details.takeIf { complete }
}

/**
 * The records of Overpass' CSV output with tabs between cells. Overpass puts a value with a comma,
 * a quote or a line break in it in quotes, doubling the quotes inside, so a quoted cell can go on
 * over lines.
 */
internal fun overpassRecords(text: String): Sequence<List<String>> =
    sequence {
        var cells = ArrayList<String>()
        val cell = StringBuilder()
        var quoted = false
        // Nothing of the cell read yet: a quote here opens a quoted cell.
        var fresh = true
        var i = 0
        while (i < text.length) {
            val c = text[i++]
            if (quoted) {
                when {
                    c != '"' -> {
                        cell.append(c)
                    }

                    i < text.length && text[i] == '"' -> {
                        cell.append('"')
                        i++
                    }

                    else -> {
                        quoted = false
                    }
                }
                continue
            }
            when {
                c == '"' && fresh -> {
                    quoted = true
                    fresh = false
                }

                c == '\t' -> {
                    cells += cell.toString()
                    cell.clear()
                    fresh = true
                }

                c == '\n' -> {
                    cells += cell.toString()
                    cell.clear()
                    fresh = true
                    yield(cells)
                    cells = ArrayList()
                }

                c == '\r' -> {}

                else -> {
                    cell.append(c)
                    fresh = false
                }
            }
        }
        if (cells.isNotEmpty() || cell.isNotEmpty()) {
            cells += cell.toString()
            yield(cells)
        }
    }

/**
 * The HTTP client for Overpass: the platform engine and the app's User-Agent (`PubkyMaps/<version>`,
 * as the public Overpass servers ask apps to identify themselves), with room for a query of up to
 * [QUERY_TIMEOUT_S] seconds and its answer up to [ResponseLimits.OVERPASS_AREA_BYTES].
 */
fun overpassHttpClient(appVersion: String): HttpClient =
    HttpClient(searchHttpEngine()) {
        expectSuccess = false
        install(OfflineModeGate)
        install(ResponseSizeLimit) { maxBytes = ResponseLimits.OVERPASS_AREA_BYTES }
        install(UserAgent) { agent = searchUserAgent(appVersion) }
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            // Overpass sends nothing while the query runs; the Android engine's own 100 s read timeout would cut it.
            socketTimeoutMillis = (QUERY_TIMEOUT_S + 60) * 1_000L
            requestTimeoutMillis = (QUERY_TIMEOUT_S + 60) * 1_000L
        }
    }

private val factsSerializer = MapSerializer(String.serializer(), String.serializer())

/** [OfflineDetailsStore] in the offline places' SQLite ([OfflinePlacesDatabase]). */
class SqlOfflineDetails(
    driver: SqlDriver,
) : OfflineDetailsStore,
    TimedWheelchairPlaces,
    TimedBitcoinPlaces,
    TimedVeganPlaces,
    TimedMotorhomePlaces {
    private val queries = OfflinePlacesDatabase(driver).offlinePlacesQueries

    override fun areas(): Map<String, Long> = queries.detailsAreas().executeAsList().associate { it.id to it.fetched_at }

    override fun replace(
        area: String,
        fetchedAt: Long,
        details: List<ElementDetails>,
    ) = queries.transaction {
        queries.deleteDetails(area)
        details.forEach { queries.insertDetails(area, it.osm.type.name, it.osm.id, SearchJson.encodeToString(factsSerializer, it.facts)) }
        queries.putDetailsArea(area, fetchedAt, 1L)
    }

    override fun delete(area: String) =
        queries.transaction {
            queries.deleteDetails(area)
            queries.deleteDetailsArea(area)
        }

    override fun detailsOf(osm: OsmId): KeptDetails? {
        val row = queries.detailsOf(osm.id, osm.type.name).executeAsOneOrNull() ?: return null
        val facts =
            try {
                SearchJson.decodeFromString(factsSerializer, row.facts)
            } catch (e: SerializationException) {
                // Written by another app version in a shape this one cannot read: as if not kept.
                return null
            } catch (e: IllegalArgumentException) {
                return null
            }
        return KeptDetails(facts, fetchedAt = row.fetched_at, askedPlugs = row.asked_plugs != 0L)
    }

    override fun timedWheelchairIn(box: GeoBox): List<TimedWheelchair> =
        newestDetailsIn(box) { osm, row ->
            if (!isWheelchairPlaceKind(row.tag_key, row.tag_value)) return@newestDetailsIn null
            val place =
                wheelchairFromFacts(row.facts)?.let { access ->
                    WheelchairPlace(
                        osm = osm,
                        lat = row.lat,
                        lon = row.lon,
                        name = row.name.trim().ifEmpty { null },
                        access = access,
                        toilets = row.tag_key == "amenity" && row.tag_value == "toilets",
                    )
                }
            TimedWheelchair(osm, place, row.fetched_at)
        }

    override fun timedBitcoinIn(box: GeoBox): List<TimedBitcoin> =
        newestDetailsIn(box) { osm, row ->
            if (row.tag_key == "route") return@newestDetailsIn null
            val place =
                if (hasBitcoinFromFacts(row.facts)) {
                    osmBitcoinPlace(osm, row.lat, row.lon, row.name.trim().ifEmpty { null })
                } else {
                    null
                }
            TimedBitcoin(osm, place, row.fetched_at)
        }

    override fun timedVeganIn(box: GeoBox): List<TimedVegan> =
        newestDetailsIn(box) { osm, row ->
            if (!isPoiDetailsKind(row.tag_key, row.tag_value)) return@newestDetailsIn null
            val place =
                veganFromFacts(row.facts)?.let { vegan ->
                    VeganPlace(
                        osm = osm,
                        lat = row.lat,
                        lon = row.lon,
                        name = row.name.trim().ifEmpty { null },
                        vegan = vegan,
                    )
                }
            TimedVegan(osm, place, row.fetched_at)
        }

    override fun timedMotorhomeIn(box: GeoBox): List<TimedMotorhome> {
        val expanded = box.expandedForSiteProximity()
        val seen = HashSet<OsmId>()
        val candidates = ArrayList<Pair<TimedMotorhome, to.pubky.maps.place.MotorhomePlace>>()
        for (row in queries.motorhomePlacesInBox(expanded.south, expanded.north, expanded.west, expanded.east).executeAsList()) {
            val type = OsmType.entries.firstOrNull { it.name == row.osm_type } ?: continue
            if (row.osm_id <= 0L) continue
            val osm = OsmId(type, row.osm_id)
            val place =
                motorhomePlaceFromFacts(
                    osm = osm,
                    lat = row.lat,
                    lon = row.lon,
                    name = row.name.trim().ifEmpty { null },
                    tagKey = row.tag_key,
                    tagValue = row.tag_value,
                    factsJson = row.facts,
                ) ?: continue
            if (!seen.add(osm)) continue
            candidates += TimedMotorhome(osm, place, row.fetched_at) to place
        }
        return filterTimedMotorhomes(candidates, box)
    }

    private inline fun <T> newestDetailsIn(
        box: GeoBox,
        crossinline build: (osm: OsmId, row: DetailsInBox) -> T?,
    ): List<T> {
        val seen = HashSet<OsmId>()
        val found = ArrayList<T>()
        for (row in queries.detailsInBox(box.south, box.north, box.west, box.east).executeAsList()) {
            val type = OsmType.entries.firstOrNull { it.name == row.osm_type } ?: continue
            if (row.osm_id <= 0L) continue
            geoPointOrNull(row.lat, row.lon) ?: continue
            val osm = OsmId(type, row.osm_id)
            // Rows come newest fetch first: keep the newest area's decision even if it dropped the tag.
            if (!seen.add(osm)) continue
            build(osm, row)?.let(found::add)
        }
        return found
    }
}
