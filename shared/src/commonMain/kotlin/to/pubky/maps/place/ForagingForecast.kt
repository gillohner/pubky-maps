package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import to.pubky.maps.config.reaches
import to.pubky.maps.net.ResponseLimits
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.getSearchText
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * A cell of the 0.1° grid (~11 km north–south, ~7.6 km in Central Europe) the Foraging layer asks
 * Open-Meteo by: requests carry only cell centres, never the user's exact view or location.
 */
data class ForagingCell(
    val latTenths: Int,
    val lonTenths: Int,
) {
    val centerLat: Double get() = ((latTenths + 0.5) * STEP).coerceIn(-89.95, 89.95)
    val centerLon: Double get() = ((lonTenths + 0.5) * STEP).coerceIn(-179.95, 179.95)

    val box: GeoBox
        get() =
            GeoBox(
                west = (lonTenths * STEP).coerceAtLeast(-180.0),
                south = (latTenths * STEP).coerceAtLeast(-90.0),
                east = ((lonTenths + 1) * STEP).coerceAtMost(180.0),
                north = ((latTenths + 1) * STEP).coerceAtMost(90.0),
            )

    val key: String get() = "$latTenths,$lonTenths"

    companion object {
        const val STEP = 0.1
    }
}

/** The 0.1° [ForagingCell] containing ([lat], [lon]). */
fun foragingCellOf(
    lat: Double,
    lon: Double,
): ForagingCell =
    ForagingCell(
        latTenths = floor(lat / ForagingCell.STEP).toInt().coerceIn(-900, 899),
        lonTenths = floor(lon / ForagingCell.STEP).toInt().coerceIn(-1800, 1799),
    )

/** The 0.1° grid cells [view] touches, nearest its centre first, capped at [maxCells]. */
internal fun foragingCellsOf(
    view: GeoBox,
    maxCells: Int = ForagingLayer.MAX_VIEW_CELLS,
): List<ForagingCell> {
    val step = ForagingCell.STEP
    val centreX = (view.west + view.east) / 2.0 / step
    val centreY = (view.south + view.north) / 2.0 / step
    val maxSpan = maxCells
    val rawWest = floor(view.west / step).toInt()
    val rawEast = (ceil(view.east / step).toInt() - 1).coerceAtLeast(rawWest)
    val rawSouth = floor(view.south / step).toInt()
    val rawNorth = (ceil(view.north / step).toInt() - 1).coerceAtLeast(rawSouth)
    val west = maxOf(rawWest, floor(centreX).toInt() - maxSpan).coerceIn(-1800, 1799)
    val east = minOf(rawEast, floor(centreX).toInt() + maxSpan).coerceIn(west, 1799)
    val south = maxOf(rawSouth, floor(centreY).toInt() - maxSpan).coerceIn(-900, 899)
    val north = minOf(rawNorth, floor(centreY).toInt() + maxSpan).coerceIn(south, 899)
    return (west..east)
        .flatMap { lon -> (south..north).map { lat -> ForagingCell(lat, lon) } }
        .sortedBy { cell ->
            val dx = cell.lonTenths + 0.5 - centreX
            val dy = cell.latTenths + 0.5 - centreY
            dx * dx + dy * dy
        }.take(maxCells)
}

/** Daily weather series for one [ForagingCell], ordered oldest to newest (last 14 days + today). */
data class ForagingWeather(
    val rainMm: List<Double>,
    val tempMeanC: List<Double>,
    val tempMinC: List<Double>,
)

/** Common temperate mushroom groups, their fruiting seasons (Northern Hemisphere months), and preferred temperatures. */
enum class ForagingSpecies(
    val commonName: String,
    val scientificName: String,
    /** Months 1..12 in the Northern Hemisphere (shifted by 6 months in the Southern Hemisphere). */
    val months: Set<Int>,
    val idealTempMinC: Double,
    val idealTempMaxC: Double,
    val coldLimitC: Double,
    val habitat: String,
    val forestTypes: Set<ForestType>,
) {
    Chanterelle(
        commonName = "Chanterelle",
        scientificName = "Cantharellus cibarius",
        months = setOf(6, 7, 8, 9, 10),
        idealTempMinC = 12.0,
        idealTempMaxC = 21.0,
        coldLimitC = 7.0,
        habitat = "Mixed and conifer moss",
        forestTypes = setOf(ForestType.Needleleaved, ForestType.Mixed),
    ),
    Porcini(
        commonName = "Porcini",
        scientificName = "Boletus edulis",
        months = setOf(7, 8, 9, 10, 11),
        idealTempMinC = 10.0,
        idealTempMaxC = 18.0,
        coldLimitC = 5.0,
        habitat = "Spruce, pine and beech",
        forestTypes = setOf(ForestType.Needleleaved, ForestType.Broadleaved, ForestType.Mixed),
    ),
    Morel(
        commonName = "Morel",
        scientificName = "Morchella esculenta",
        months = setOf(3, 4, 5),
        idealTempMinC = 9.0,
        idealTempMaxC = 17.0,
        coldLimitC = 4.0,
        habitat = "Broadleaf woodland and riverbanks",
        forestTypes = setOf(ForestType.Broadleaved, ForestType.Mixed),
    ),
    Oyster(
        commonName = "Oyster mushroom",
        scientificName = "Pleurotus ostreatus",
        months = setOf(10, 11, 12, 1, 2, 3),
        idealTempMinC = 6.0,
        idealTempMaxC = 14.0,
        coldLimitC = -1.0,
        habitat = "Broadleaf deadwood",
        forestTypes = setOf(ForestType.Broadleaved, ForestType.Mixed),
    ),
    ;

    fun matchesForest(type: ForestType): Boolean = type in forestTypes

    fun forestMatchHint(type: ForestType): String =
        if (matchesForest(type)) {
            "Matches ${type.shortLabel.lowercase()} forest"
        } else {
            val preferred =
                when (this) {
                    Chanterelle -> "conifer or mixed"
                    Morel, Oyster -> "broadleaf or mixed"
                    Porcini -> "conifer, broadleaf or mixed"
                }
            "Prefers $preferred"
        }
}

/** How favourable conditions are for fruiting in a cell or for a species. */
enum class ForagingRating(
    val label: String,
) {
    Low("Low"),
    Fair("Fair"),
    Good("Good"),
    Peak("Peak"),
    ;

    companion object {
        fun ofScore(score: Int): ForagingRating =
            when {
                score >= 80 -> Peak
                score >= 55 -> Good
                score >= 30 -> Fair
                else -> Low
            }
    }
}

/** Fruiting forecast for one [species] in a cell. */
data class SpeciesForecast(
    val species: ForagingSpecies,
    val score: Int,
    val rating: ForagingRating,
)

/** Fruiting forecast for one [cell], computed from Open-Meteo's last 14 days of rain and temperature and the season. */
data class ForagingForecast(
    val cell: ForagingCell,
    val score: Int,
    val rating: ForagingRating,
    val rain14dMm: Double,
    val rainRecent5dMm: Double,
    val tempMean7dC: Double,
    val tempMin7dC: Double,
    val inSeason: List<SpeciesForecast>,
    val fetchedAt: Long,
)

/** Main mushroom foraging season months (March–November in the Northern Hemisphere). */
private val FORAGING_SEASON_MONTHS = 3..11

/**
 * Whether mushroom foraging is in its main season (spring through late autumn: March–November in
 * the Northern Hemisphere, shifted by 6 months south of the equator) for [latitude] and calendar
 * [month] (`1..12`).
 */
fun isForagingSeason(
    latitude: Double,
    month: Int,
): Boolean {
    val localMonth = if (latitude >= 0.0) month else ((month + 5) % 12) + 1
    return localMonth in FORAGING_SEASON_MONTHS
}

/** Whether mushroom foraging is currently in its main season at [latitude]. */
fun isForagingSeason(
    latitude: Double,
    clock: Clock = Clock.System,
    timeZone: TimeZone = TimeZone.currentSystemDefault(),
): Boolean =
    isForagingSeason(
        latitude,
        clock
            .now()
            .toLocalDateTime(timeZone)
            .month.number,
    )

/**
 * Computes a fruiting score (0..100) for [cell] from [weather] and the calendar [month] (1..12).
 * Southern Hemisphere cells shift seasons by 6 months. Rain 4–10 days ago weighs most for mycelium
 * flushing, while recent rain keeps surface moisture; frost and temperatures outside a species' range
 * lower its score.
 */
internal fun computeForagingForecast(
    cell: ForagingCell,
    weather: ForagingWeather,
    month: Int,
    fetchedAt: Long = 0L,
): ForagingForecast {
    val rain14 = weather.rainMm.takeLast(14).map { it.coerceAtLeast(0.0) }
    val totalRain14d = rain14.sum()
    val recentRain5d = rain14.takeLast(5).sum()
    val flushRain = rain14.dropLast(4).takeLast(7).sum()
    val moisture =
        if (totalRain14d < 2.0) {
            0.05
        } else {
            val flushFactor = (flushRain / 18.0).coerceIn(0.0, 1.0)
            val recentFactor = (recentRain5d / 12.0).coerceIn(0.0, 1.0)
            val totalFactor = (totalRain14d / 35.0).coerceIn(0.0, 1.0)
            (0.45 * flushFactor + 0.30 * recentFactor + 0.25 * totalFactor).coerceIn(0.05, 1.0)
        }

    val means7 = weather.tempMeanC.takeLast(7)
    val mins7 = weather.tempMinC.takeLast(7)
    val tempMean7d = if (means7.isNotEmpty()) means7.average() else 0.0
    val tempMin7d = mins7.minOrNull() ?: tempMean7d

    val localMonth = if (cell.centerLat >= 0.0) month else ((month + 5) % 12) + 1
    val inSeason =
        ForagingSpecies.entries
            .filter { localMonth in it.months }
            .map { species ->
                val tempFactor =
                    when {
                        tempMean7d in species.idealTempMinC..species.idealTempMaxC -> {
                            1.0
                        }

                        tempMean7d < species.idealTempMinC -> {
                            ((tempMean7d - species.coldLimitC) / (species.idealTempMinC - species.coldLimitC)).coerceIn(0.0, 1.0)
                        }

                        else -> {
                            (1.0 - (tempMean7d - species.idealTempMaxC) / 8.0).coerceIn(0.0, 1.0)
                        }
                    }
                val frostThreshold = if (species == ForagingSpecies.Oyster) -5.0 else -2.0
                val frostFactor = if (tempMin7d < frostThreshold) 0.35 else 1.0
                val combined =
                    if (tempFactor <= 0.0) {
                        0.0
                    } else {
                        moisture.pow(0.55) * tempFactor.pow(0.45) * frostFactor
                    }
                val score = (combined * 100.0).roundToInt().coerceIn(0, 100)
                SpeciesForecast(species, score, ForagingRating.ofScore(score))
            }.sortedByDescending { it.score }

    val bestScore = inSeason.firstOrNull()?.score ?: 0
    return ForagingForecast(
        cell = cell,
        score = bestScore,
        rating = ForagingRating.ofScore(bestScore),
        rain14dMm = totalRain14d,
        rainRecent5dMm = recentRain5d,
        tempMean7dC = tempMean7d,
        tempMin7dC = tempMin7d,
        inSeason = inSeason,
        fetchedAt = fetchedAt,
    )
}

/** Where the Foraging layer gets 14-day weather for a list of grid cells. */
fun interface ForagingWeatherSource {
    suspend fun weatherIn(
        servers: List<String>,
        cells: List<ForagingCell>,
    ): SourceAnswer<Map<ForagingCell, ForagingWeather>>
}

private val openMeteoJson = Json { ignoreUnknownKeys = true }

@Serializable
private data class OpenMeteoResponse(
    val daily: OpenMeteoDaily? = null,
    val error: Boolean = false,
)

@Serializable
private data class OpenMeteoDaily(
    val temperature_2m_mean: List<Double?> = emptyList(),
    val temperature_2m_min: List<Double?> = emptyList(),
    val precipitation_sum: List<Double?> = emptyList(),
)

/** Builds the Open-Meteo `/v1/forecast` URL for [cells] on [server]. */
internal fun openMeteoForecastUrl(
    server: String,
    cells: List<ForagingCell>,
): String {
    val base = server.trimEnd('/')
    val lats = cells.joinToString(",") { formatCoord(it.centerLat) }
    val lons = cells.joinToString(",") { formatCoord(it.centerLon) }
    return "$base/v1/forecast?latitude=$lats&longitude=$lons&past_days=14&forecast_days=1" +
        "&daily=temperature_2m_mean,temperature_2m_min,precipitation_sum&timezone=UTC"
}

private fun formatCoord(value: Double): String {
    val hundredths = (value * 100.0).roundToInt()
    val sign = if (hundredths < 0) "-" else ""
    val abs = kotlin.math.abs(hundredths)
    val whole = abs / 100
    val frac = (abs % 100).toString().padStart(2, '0')
    return "$sign$whole.$frac"
}

/**
 * Parses Open-Meteo's single-object (1 cell) or array (>1 cells) JSON response for [cells].
 * Throws on invalid JSON, error payloads, or mismatched/empty series so [ServerFallback] moves on.
 */
internal fun parseOpenMeteoResponse(
    text: String,
    cells: List<ForagingCell>,
): Map<ForagingCell, ForagingWeather> {
    val root = openMeteoJson.parseToJsonElement(text)
    val items: List<OpenMeteoResponse> =
        when (root) {
            is JsonArray -> root.map { openMeteoJson.decodeFromJsonElement<OpenMeteoResponse>(it) }
            is JsonObject -> listOf(openMeteoJson.decodeFromJsonElement<OpenMeteoResponse>(root))
            else -> error("Unexpected Open-Meteo response")
        }
    require(items.size == cells.size) { "Expected ${cells.size} cells from Open-Meteo, got ${items.size}" }
    return cells
        .mapIndexed { index, cell ->
            val item = items[index]
            require(!item.error) { "Open-Meteo returned an error payload" }
            val daily = requireNotNull(item.daily) { "Missing daily weather in Open-Meteo response" }
            val rain = daily.precipitation_sum.filterNotNull()
            val means = daily.temperature_2m_mean.filterNotNull()
            val mins = daily.temperature_2m_min.filterNotNull()
            require(rain.isNotEmpty() && means.isNotEmpty() && mins.isNotEmpty()) { "Empty daily weather arrays" }
            cell to ForagingWeather(rainMm = rain, tempMeanC = means, tempMinC = mins)
        }.toMap()
}

/** Open-Meteo over HTTP for the Foraging layer: asks [servers] in order per batch of grid cells. */
class HttpOpenMeteo(
    private val client: HttpClient,
    clock: Clock = Clock.System,
) : ForagingWeatherSource {
    private val fallback = ServerFallback(clock)

    override suspend fun weatherIn(
        servers: List<String>,
        cells: List<ForagingCell>,
    ): SourceAnswer<Map<ForagingCell, ForagingWeather>> {
        if (cells.isEmpty()) return SourceAnswer.Answered(emptyMap(), servers.firstOrNull().orEmpty())
        return fallback.first(servers) { server ->
            val text =
                client.getSearchText(openMeteoForecastUrl(server, cells), ResponseLimits.SMALL_API_BYTES, accept = null) {
                    timeout { requestTimeoutMillis = REQUEST_TIMEOUT_MS }
                }
            withContext(Dispatchers.Default) { parseOpenMeteoResponse(text, cells) }
        }
    }

    private companion object {
        const val REQUEST_TIMEOUT_MS = 12_000L
    }
}

/** What the map draws of the Foraging layer. */
data class ForagingLayerState(
    val cells: List<ForagingForecast> = emptyList(),
    val zoomedOut: Boolean = true,
    val unreachable: Boolean = false,
    val loading: Boolean = false,
)

/**
 * Runs the map's Foraging layer: when the camera rests at [minZoom] or closer online, asks
 * Open-Meteo once for every 0.1° grid cell in view that is not yet cached (up to [maxViewCells]),
 * computes each cell's mushroom fruiting score from the last 14 days of rain and temperature and
 * the species season, and publishes the forecasts for the heat overlay and forecast sheet. Call it
 * on the main thread.
 */
class ForagingLayer(
    private val source: ForagingWeatherSource,
    private val scope: CoroutineScope,
    private val health: ServiceHealth? = null,
    private val clock: Clock = Clock.System,
    private val maxAge: Duration = 6.hours,
    private val retryAfter: Duration = 2.minutes,
    private val maxCells: Int = MAX_CELLS,
    private val minZoom: Double = MIN_ZOOM,
    private val maxViewCells: Int = MAX_VIEW_CELLS,
    private val regionSource: ForagingRegionSource? = null,
) {
    private val mutableState = MutableStateFlow(ForagingLayerState())
    val state: StateFlow<ForagingLayerState> = mutableState.asStateFlow()

    private val mutableRegions = MutableStateFlow<Map<ForagingCell, CellRegionLookup>>(emptyMap())

    /** Cached reverse-geocoded region per tapped cell, for showing local picking rules. */
    val regions: StateFlow<Map<ForagingCell, CellRegionLookup>> = mutableRegions.asStateFlow()

    private class Kept(
        val weather: ForagingWeather,
        val at: Instant,
    )

    private val kept = HashMap<ForagingCell, Kept>()
    private val failedAt = HashMap<ForagingCell, Instant>()
    private var inView: List<ForagingCell> = emptyList()
    private var servers: List<String> = emptyList()
    private var regionServers: List<String> = emptyList()
    private var online = true
    private var shown = false
    private var reportedOutage = false
    private var job: Job? = null
    private var askToken = 0L
    private var asking = false
    private val regionJobs = HashMap<ForagingCell, Job>()

    init {
        health?.whenTriedAgain(ServicePart.Foraging) { tryAgain() }
    }

    /** Asks the failed cells in view again now; false when offline or none in view failed. */
    fun tryAgain(): Boolean {
        if (!online) {
            updateOutage(false)
            return false
        }
        val retried = inView.filter { it in failedAt }
        if (retried.isEmpty()) {
            updateOutage(false)
            return false
        }
        for (cell in retried) failedAt.remove(cell)
        askMissing()
        return true
    }

    /** Updates the visible cells when the camera rests at [zoom] over [view]. */
    fun onCameraIdle(
        view: GeoBox,
        zoom: Double,
        servers: List<String>,
        online: Boolean = true,
    ) {
        shown = true
        if (this.servers != servers) {
            this.servers = servers
            failedAt.clear()
        }
        this.online = online
        if (!online || !(zoom reaches minZoom)) {
            askToken++
            job?.cancel()
            job = null
            asking = false
            regionJobs.values.forEach { it.cancel() }
            regionJobs.clear()
            mutableRegions.value = mutableRegions.value.filterValues { it !is CellRegionLookup.Loading }
            inView = emptyList()
            if (!online) failedAt.clear()
            mutableState.value = ForagingLayerState(zoomedOut = true)
            updateOutage(false)
            return
        }
        inView = foragingCellsOf(view, maxViewCells)
        emitState()
        askMissing()
    }

    /**
     * Looks up the country and state/canton for [cell]'s 0.1° centre via [regionSource] (Photon
     * `/reverse`) so the forecast sheet can show local picking rules. Cached per [cell] for the
     * session; a server list change clears cached regions.
     */
    fun lookupRegion(
        cell: ForagingCell,
        photonServers: List<String>,
    ) {
        val source = regionSource ?: return
        if (!online || photonServers.isEmpty()) return
        if (regionServers != photonServers) {
            regionServers = photonServers
            regionJobs.values.forEach { it.cancel() }
            regionJobs.clear()
            mutableRegions.value = emptyMap()
        }
        val current = mutableRegions.value[cell]
        if (current is CellRegionLookup.Ready || current is CellRegionLookup.Loading) return
        mutableRegions.value += (cell to CellRegionLookup.Loading)
        val launched =
            scope.launch(start = CoroutineStart.LAZY) {
                val thisJob = coroutineContext[Job]
                try {
                    val answer =
                        try {
                            source.regionOf(photonServers, cell)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            SourceAnswer.Unreachable
                        }
                    if (!online) {
                        mutableRegions.value -= cell
                        return@launch
                    }
                    val next =
                        when (answer) {
                            is SourceAnswer.Answered -> CellRegionLookup.Ready(answer.value)
                            SourceAnswer.Unreachable -> CellRegionLookup.Unavailable
                        }
                    mutableRegions.value += (cell to next)
                } finally {
                    if (regionJobs[cell] === thisJob) regionJobs.remove(cell)
                    if (mutableRegions.value[cell] is CellRegionLookup.Loading) {
                        mutableRegions.value -= cell
                    }
                }
            }
        regionJobs[cell] = launched
        launched.start()
    }

    /** Returns a fresh cached [ForagingForecast] for [cell] when available, even outside [state]. */
    fun forecastOf(cell: ForagingCell): ForagingForecast? {
        val entry = fresh(cell) ?: return null
        val month =
            clock
                .now()
                .toLocalDateTime(TimeZone.currentSystemDefault())
                .month.number
        return computeForagingForecast(cell, entry.weather, month, entry.at.toEpochMilliseconds())
    }

    /** Stops drawing and asking; keeps cached cells for when the user turns the layer back on. */
    fun hide() {
        shown = false
        askToken++
        job?.cancel()
        job = null
        asking = false
        regionJobs.values.forEach { it.cancel() }
        regionJobs.clear()
        mutableRegions.value = mutableRegions.value.filterValues { it !is CellRegionLookup.Loading }
        inView = emptyList()
        failedAt.clear()
        mutableState.value = ForagingLayerState(zoomedOut = true)
        updateOutage(false)
    }

    private fun fresh(cell: ForagingCell): Kept? {
        val entry = kept[cell] ?: return null
        if (clock.now() - entry.at >= maxAge) {
            kept.remove(cell)
            return null
        }
        return entry
    }

    private fun recentlyFailed(cell: ForagingCell): Boolean {
        val at = failedAt[cell] ?: return false
        if (clock.now() - at >= retryAfter) {
            failedAt.remove(cell)
            return false
        }
        return true
    }

    private fun askMissing() {
        val token = ++askToken
        job?.cancel()
        asking = false
        if (!shown || !online || inView.isEmpty()) {
            updateOutage(false)
            return
        }
        val missing = inView.filter { fresh(it) == null && !recentlyFailed(it) }
        val viewSet = inView
        val askedServers = servers
        if (missing.isEmpty()) {
            val failed = inView.any { fresh(it) == null && it in failedAt }
            updateOutage(failed)
            emitState()
            return
        }
        asking = true
        emitState()
        job =
            scope.launch {
                try {
                    val answer =
                        try {
                            source.weatherIn(askedServers, missing)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            SourceAnswer.Unreachable
                        }
                    if (!shown || !online || askToken != token) return@launch
                    val now = clock.now()
                    when (answer) {
                        is SourceAnswer.Answered -> {
                            for ((cell, weather) in answer.value) {
                                kept[cell] = Kept(weather, now)
                                failedAt.remove(cell)
                            }
                            trimCache()
                        }

                        SourceAnswer.Unreachable -> {
                            for (cell in missing) failedAt[cell] = now
                        }
                    }
                    val stillFailed = viewSet.any { fresh(it) == null && it in failedAt }
                    updateOutage(stillFailed)
                } finally {
                    if (askToken == token) {
                        asking = false
                        if (shown && online && inView.isNotEmpty()) emitState()
                    }
                }
            }
    }

    private fun trimCache() {
        while (kept.size > maxCells) {
            val oldest =
                kept.entries
                    .filter { it.key !in inView }
                    .minByOrNull { it.value.at }
                    ?.key
                    ?: kept.entries.minByOrNull { it.value.at }?.key
                    ?: break
            kept.remove(oldest)
        }
    }

    private fun emitState() {
        if (!shown || !online || inView.isEmpty()) {
            mutableState.value = ForagingLayerState(zoomedOut = true)
            return
        }
        val now = clock.now()
        val month = now.toLocalDateTime(TimeZone.currentSystemDefault()).month.number
        val cells =
            inView.mapNotNull { cell ->
                fresh(cell)?.let { entry ->
                    computeForagingForecast(cell, entry.weather, month, entry.at.toEpochMilliseconds())
                }
            }
        val anyUnreachable = inView.any { fresh(it) == null && it in failedAt }
        mutableState.value = ForagingLayerState(cells = cells, zoomedOut = false, unreachable = anyUnreachable, loading = asking)
    }

    private fun updateOutage(outage: Boolean) {
        if (outage) {
            reportedOutage = true
            health?.failed(ServicePart.Foraging, reporter = this)
        } else if (reportedOutage) {
            reportedOutage = false
            health?.recovered(ServicePart.Foraging, reporter = this)
        }
    }

    companion object {
        const val MIN_ZOOM = 10.0
        const val MAX_CELLS = 256
        const val MAX_VIEW_CELLS = 96
    }
}
