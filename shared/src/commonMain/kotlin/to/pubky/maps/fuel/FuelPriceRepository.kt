package to.pubky.maps.fuel

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.net.ResponseLimits
import to.pubky.maps.net.getLimited
import to.pubky.maps.net.readLimitedBytes
import to.pubky.maps.net.readLimitedText
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.CountryLanguages
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.ServerAttempt
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.search.throwIfNotSuccess
import kotlin.concurrent.Volatile

/** Geographic bounds for sub-national feeds until the rest of a country has a source. */
private val WESTERN_AUSTRALIA_BOUNDS = GeoBox(west = 112.0, south = -36.0, east = 129.5, north = -13.0)

private fun isFuelCountryCoveredAt(
    country: String,
    point: GeoPoint,
): Boolean =
    when (country.lowercase()) {
        "au" -> WESTERN_AUSTRALIA_BOUNDS.contains(point)
        else -> true
    }

private fun fuelCountriesAtPoints(points: List<GeoPoint>): List<String> {
    val out = LinkedHashSet<String>()
    for (pt in points) {
        for (rawCode in CountryLanguages.nearbyCountryCodesIfLoaded(pt, COUNTRY_MAX_BORDER_MARGIN_METERS)) {
            val cc = rawCode.lowercase()
            if (cc in SUPPORTED_FUEL_COUNTRIES && isFuelCountryCoveredAt(cc, pt)) {
                out += cc
            }
        }
    }
    return out.toList()
}

private const val MANIFEST_FILE = "fuel-manifest.json"
private const val LAST_GRADE_FILE = "last-fuel-grade.txt"
private const val MANIFEST_TTL_MS = 30L * 60L * 1000L
private const val MAX_COUNTRY_UNCOMPRESSED_BYTES = 16 * 1024 * 1024
private const val FETCH_TIMEOUT_MS = 25_000L

/** How long a country file that could not be fetched (or failed its checksum) is not asked for again. */
internal const val FAILED_COUNTRY_FILE_RETRY_MS = 5L * 60L * 1000L

/** Result of loading fuel price data for one or more countries. */
data class FuelCountriesAnswer(
    val countries: Map<String, LoadedFuelCountry> = emptyMap(),
)

/** Outcome of fetching a country bundle from [FuelPriceSource]. */
sealed interface FuelFileFetch {
    data class Downloaded(
        val bytes: ByteArray,
        val server: String,
    ) : FuelFileFetch

    data object ChecksumMismatch : FuelFileFetch

    data object NotFound : FuelFileFetch

    data object Unreachable : FuelFileFetch
}

private val EmptyLastFuelGrade: StateFlow<FuelGrade?> = MutableStateFlow(null)

/** Lookup surface used by Search, AlongRouteSearch, and PlacePageController. */
interface FuelPriceLookup {
    /** Most recent explicit fuel grade picked in Search or Along-route search, remembered across searches. */
    val lastFuelGrade: StateFlow<FuelGrade?> get() = EmptyLastFuelGrade

    /** Updates [lastFuelGrade] in memory immediately without performing disk I/O on the caller thread. */
    fun rememberLastFuelGrade(grade: FuelGrade?) {}

    /** Updates [lastFuelGrade] and persists it off the main thread. */
    suspend fun saveLastFuelGrade(grade: FuelGrade) {
        rememberLastFuelGrade(grade)
    }

    /** Supported country codes (`fr`, `es`, `it`, `at`, `pt`, `si`, `hr`, `dk`, `lu`, `be`, `is`, `au`, `mx`, `tw`) touching [area]. */
    suspend fun countriesForArea(area: SearchArea): List<String>

    /** Supported country codes touching [points]. */
    suspend fun countriesForPoints(points: List<GeoPoint>): List<String>

    /** Loads country datasets for [countries], fetching only missing/newer country files without sending coordinates. */
    suspend fun loadCountries(countries: List<String>): FuelCountriesAnswer

    /** Looks up prices for an opened [place] (direct ID for [PlaceSource.FuelPrice] or distance/brand match). */
    suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices?
}

/** Network source for `fuel-manifest.json` and `<cc>-<sha8>.json.gz`. */
interface FuelPriceSource {
    suspend fun manifest(servers: List<String>): SourceAnswer<FuelManifest>

    suspend fun countryFile(
        servers: List<String>,
        file: String,
        expectedSha256: String,
    ): SourceAnswer<ByteArray>

    suspend fun fetchCountryFile(
        servers: List<String>,
        file: String,
        expectedSha256: String,
    ): FuelFileFetch =
        when (val ans = countryFile(servers, file, expectedSha256)) {
            is SourceAnswer.Answered -> {
                if (expectedSha256.isNotEmpty() &&
                    !ans.value
                        .toByteString()
                        .sha256()
                        .hex()
                        .equals(expectedSha256, ignoreCase = true)
                ) {
                    FuelFileFetch.ChecksumMismatch
                } else {
                    FuelFileFetch.Downloaded(ans.value, ans.server)
                }
            }

            SourceAnswer.Unreachable -> {
                FuelFileFetch.Unreachable
            }
        }
}

/** Disk cache under `noBackupFilesDir/fuel-prices/` keeping `fuel-manifest.json`, `<cc>.json.gz`, and `<cc>.meta.json`. */
interface FuelPriceDiskCache {
    fun readManifest(): FuelManifest?

    fun writeManifest(manifestJson: String)

    fun readCountryGz(
        country: String,
        expectedSha256: String,
    ): ByteArray?

    fun writeCountryGz(
        country: String,
        bytes: ByteArray,
    )

    fun readCountryMeta(country: String): FuelCountryMeta? = null

    fun writeCountryMeta(
        country: String,
        meta: FuelCountryMeta,
    ) {}

    fun readLastFuelGrade(): FuelGrade? = null

    fun writeLastFuelGrade(grade: FuelGrade) {}
}

/** Validates that [file] matches the exact filename pattern produced by `build-fuel-prices.py` for [country]. */
internal fun isValidFuelBundleFilename(
    country: String,
    file: String,
): Boolean {
    val cc = country.lowercase()
    if (cc !in SUPPORTED_FUEL_COUNTRIES) return false
    return Regex("^${Regex.escape(cc)}(?:-[0-9a-f]{8})?\\.json\\.gz$").matches(file)
}

/** [FuelPriceSource] over HTTP using [ServerFallback] across the user's `Service.FuelPrices` list. */
class HttpFuelPriceSource(
    private val client: HttpClient,
    // Backs off after an error (and honours a 429's Retry-After), so map moves do not ask a failing server again.
    private val fallback: ServerFallback = ServerFallback(backOffOnFailure = true),
) : FuelPriceSource {
    override suspend fun manifest(servers: List<String>): SourceAnswer<FuelManifest> =
        fallback.first(servers) { server ->
            val url =
                URLBuilder(server)
                    .apply { appendPathSegments(MANIFEST_FILE) }
                    .buildString()
            val text =
                client.getLimited(url, ResponseLimits.SMALL_JSON_BYTES, {
                    timeout { requestTimeoutMillis = FETCH_TIMEOUT_MS }
                }) { response ->
                    response.throwIfNotSuccess()
                    response.readLimitedText(ResponseLimits.SMALL_JSON_BYTES)
                }
            parseFuelManifest(text)
        }

    override suspend fun countryFile(
        servers: List<String>,
        file: String,
        expectedSha256: String,
    ): SourceAnswer<ByteArray> =
        when (val res = fetchCountryFile(servers, file, expectedSha256)) {
            is FuelFileFetch.Downloaded -> SourceAnswer.Answered(res.bytes, res.server)
            FuelFileFetch.ChecksumMismatch, FuelFileFetch.NotFound, FuelFileFetch.Unreachable -> SourceAnswer.Unreachable
        }

    override suspend fun fetchCountryFile(
        servers: List<String>,
        file: String,
        expectedSha256: String,
    ): FuelFileFetch {
        var sawChecksumMismatch = false
        var sawNotFound = false
        for (server in servers) {
            val attempt =
                fallback.attempt(server) {
                    val url =
                        URLBuilder(server)
                            .apply { appendPathSegments(file) }
                            .buildString()
                    client.getLimited(url, ResponseLimits.BULK_FEED_BYTES, {
                        timeout { requestTimeoutMillis = FETCH_TIMEOUT_MS }
                    }) { response ->
                        // A missing file is an old manifest, not a failing server: no backoff for it.
                        if (response.status == HttpStatusCode.NotFound) return@getLimited null
                        response.throwIfNotSuccess()
                        response.readLimitedBytes(ResponseLimits.BULK_FEED_BYTES)
                    }
                }
            if (attempt is ServerAttempt.Answered) {
                val bytes = attempt.value
                if (bytes == null) {
                    sawNotFound = true
                    continue
                }
                if (expectedSha256.isEmpty() ||
                    bytes
                        .toByteString()
                        .sha256()
                        .hex()
                        .equals(expectedSha256, ignoreCase = true)
                ) {
                    return FuelFileFetch.Downloaded(bytes, server)
                }
                sawChecksumMismatch = true
            }
        }
        return when {
            sawChecksumMismatch -> FuelFileFetch.ChecksumMismatch
            sawNotFound -> FuelFileFetch.NotFound
            else -> FuelFileFetch.Unreachable
        }
    }
}

/** Okio [FuelPriceDiskCache] writing atomically inside [dir]. */
class FileFuelPriceDiskCache(
    private val fileSystem: FileSystem,
    private val dir: Path,
) : FuelPriceDiskCache {
    @Volatile
    private var tempSeq = 0L

    override fun readManifest(): FuelManifest? =
        try {
            val path = dir / MANIFEST_FILE
            if (!fileSystem.exists(path)) return null
            parseFuelManifest(fileSystem.read(path) { readUtf8() })
        } catch (_: Exception) {
            null
        }

    override fun writeManifest(manifestJson: String) {
        writeAtomic(dir / MANIFEST_FILE, manifestJson.encodeToByteArray())
    }

    override fun readCountryGz(
        country: String,
        expectedSha256: String,
    ): ByteArray? =
        try {
            val path = dir / "${country.lowercase()}.json.gz"
            if (!fileSystem.exists(path)) return null
            val bytes = fileSystem.read(path) { readByteArray() }
            if (expectedSha256.isNotEmpty()) {
                val actual = bytes.toByteString().sha256().hex()
                if (!actual.equals(expectedSha256, ignoreCase = true)) return null
            }
            bytes
        } catch (_: Exception) {
            null
        }

    override fun writeCountryGz(
        country: String,
        bytes: ByteArray,
    ) {
        writeAtomic(dir / "${country.lowercase()}.json.gz", bytes)
    }

    override fun readCountryMeta(country: String): FuelCountryMeta? =
        try {
            val path = dir / "${country.lowercase()}.meta.json"
            if (!fileSystem.exists(path)) return null
            Json
                .decodeFromString(FuelCountryMeta.serializer(), fileSystem.read(path) { readUtf8() })
                .takeIf { it.country.equals(country, ignoreCase = true) && it.file.isNotBlank() }
        } catch (_: Exception) {
            null
        }

    override fun writeCountryMeta(
        country: String,
        meta: FuelCountryMeta,
    ) {
        writeAtomic(
            dir / "${country.lowercase()}.meta.json",
            Json.encodeToString(FuelCountryMeta.serializer(), meta).encodeToByteArray(),
        )
    }

    override fun readLastFuelGrade(): FuelGrade? =
        try {
            val path = dir / LAST_GRADE_FILE
            if (!fileSystem.exists(path)) return null
            FuelGrade.fromKey(fileSystem.read(path) { readUtf8() }.trim())
        } catch (_: Exception) {
            null
        }

    override fun writeLastFuelGrade(grade: FuelGrade) {
        writeAtomic(dir / LAST_GRADE_FILE, grade.key.encodeToByteArray())
    }

    private fun writeAtomic(
        target: Path,
        bytes: ByteArray,
    ) {
        try {
            target.parent?.let(fileSystem::createDirectories)
            val seq = tempSeq++
            val tmp = target.parent?.let { it / "${target.name}.$seq.new" } ?: "${target.name}.$seq.new".toPath()
            fileSystem.write(tmp) { write(bytes) }
            fileSystem.atomicMove(tmp, target)
        } catch (_: IOException) {
            // Disk-full fallback: keep in memory for this run.
        }
    }
}

/**
 * Fetches, caches, and serves official fuel-price datasets per country without ever sending the
 * user's coordinates to a server.
 */
class FuelPriceRepository(
    private val source: FuelPriceSource,
    private val cache: FuelPriceDiskCache?,
    private val servers: () -> List<String>,
    private val gunzip: (ByteArray, Int) -> ByteArray,
    private val nowMillis: () -> Long,
    private val offlineMode: () -> Boolean = { OfflineMode.on },
    private val nearbyOsmFuelStations: suspend (GeoPoint) -> List<OsmFuelCandidate> = { emptyList() },
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val hasNetwork: () -> Boolean = { true },
) : FuelPriceLookup {
    private val mutex = Mutex()
    private val diskMutex = Mutex()
    private val manifestFetchMutex = Mutex()

    // Downloads run here, not in the caller: a map move that cancels its caller does not end a download.
    private val downloads = CoroutineScope(SupervisorJob() + io)

    // The running load per country and way of reading (true: only the phone).
    private val countryJobs = HashMap<Pair<String, Boolean>, Deferred<LoadedFuelCountry?>>()
    private val failedFileUntilMs = HashMap<String, Long>()
    private var cachedManifest: FuelManifest? = null
    private var previousDiskManifest: FuelManifest? = null
    private var manifestFetchedAtMs: Long = 0L
    private val inMemory = HashMap<String, LoadedFuelCountry>()
    private val _lastFuelGrade = MutableStateFlow<FuelGrade?>(null)
    override val lastFuelGrade: StateFlow<FuelGrade?> = _lastFuelGrade.asStateFlow()

    @Volatile
    private var lastGradeLoaded = false

    override fun rememberLastFuelGrade(grade: FuelGrade?) {
        if (grade == null) return
        _lastFuelGrade.value = grade
        lastGradeLoaded = true
    }

    override suspend fun saveLastFuelGrade(grade: FuelGrade) {
        rememberLastFuelGrade(grade)
        diskMutex.withLock {
            val latest = _lastFuelGrade.value ?: grade
            withContext(io) { cache?.writeLastFuelGrade(latest) }
        }
    }

    private suspend fun ensureLastFuelGradeLoaded() {
        if (lastGradeLoaded || cache == null) return
        val fromDisk = diskMutex.withLock { withContext(io) { cache.readLastFuelGrade() } }
        if (fromDisk != null) _lastFuelGrade.compareAndSet(null, fromDisk)
        lastGradeLoaded = true
    }

    override suspend fun countriesForArea(area: SearchArea): List<String> {
        ensureLastFuelGradeLoaded()
        withContext(io) { CountryLanguages.ensureLoaded(io) }
        val samplePoints =
            buildList {
                add(area.centre)
                area.view?.let { box ->
                    geoPointOrNull(box.north, box.west)?.let(::add)
                    geoPointOrNull(box.north, box.east)?.let(::add)
                    geoPointOrNull(box.south, box.west)?.let(::add)
                    geoPointOrNull(box.south, box.east)?.let(::add)
                    geoPointOrNull((box.north + box.south) / 2.0, box.west)?.let(::add)
                    geoPointOrNull((box.north + box.south) / 2.0, box.east)?.let(::add)
                }
            }
        return fuelCountriesAtPoints(samplePoints)
    }

    override suspend fun countriesForPoints(points: List<GeoPoint>): List<String> {
        if (points.isEmpty()) return emptyList()
        withContext(io) { CountryLanguages.ensureLoaded(io) }
        val sampled =
            if (points.size <= 16) {
                points
            } else {
                val step = (points.size - 1) / 15
                points.filterIndexed { idx, _ -> idx == 0 || idx == points.lastIndex || idx % step == 0 }
            }
        return fuelCountriesAtPoints(sampled)
    }

    override suspend fun loadCountries(countries: List<String>): FuelCountriesAnswer {
        ensureLastFuelGradeLoaded()
        val wanted = countries.map { it.lowercase() }.filter { it in SUPPORTED_FUEL_COUNTRIES }.distinct()
        if (wanted.isEmpty()) return FuelCountriesAnswer()
        // Without a connection nothing is asked: kept files answer.
        val offline = offlineMode() || !hasNetwork()
        val out = LinkedHashMap<String, LoadedFuelCountry>()
        // One country after the other: a manifest the one before re-read names the next one's file.
        for (cc in wanted) {
            sharedCountryJob(cc, offline).await()?.let { out[cc] = it }
        }
        return FuelCountriesAnswer(out)
    }

    /**
     * The one running load of [country], shared by every caller that reads the same way ([offline]:
     * only the phone). An offline caller never waits for a running download: it reads the phone's copy
     * at once, beside the download.
     */
    private suspend fun sharedCountryJob(
        country: String,
        offline: Boolean,
    ): Deferred<LoadedFuelCountry?> {
        val key = country to offline
        val job =
            mutex.withLock {
                // Not yet started (LAZY) counts as running too.
                countryJobs[key]?.takeIf { !it.isCompleted }
                    ?: downloads
                        .async(start = CoroutineStart.LAZY) {
                            val manifest = loadManifest(offline, forceRefresh = false)
                            val currentManifest = mutex.withLock { cachedManifest } ?: manifest
                            val meta = currentManifest?.countries?.firstOrNull { it.country.equals(country, ignoreCase = true) }
                            loadOneCountry(country, meta, offline)
                        }.also { countryJobs[key] = it }
            }
        // Started outside the lock, so a dispatcher that runs it at once does not wait for the lock.
        job.start()
        return job
    }

    private suspend fun fileFailing(file: String): Boolean =
        mutex.withLock {
            val until = failedFileUntilMs[file] ?: return@withLock false
            if (nowMillis() < until) return@withLock true
            failedFileUntilMs.remove(file)
            false
        }

    private suspend fun rememberFailedFile(file: String) =
        mutex.withLock { failedFileUntilMs[file] = nowMillis() + FAILED_COUNTRY_FILE_RETRY_MS }

    override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? {
        val point = place.point ?: return null
        val parsedDirect = parseFuelStationUri(place.uri)
        if (parsedDirect != null) {
            val cc = parsedDirect.first
            val loaded = loadCountries(listOf(cc)).countries[cc] ?: return null
            val directStation = loaded.stations.firstOrNull { it.id == parsedDirect.second } ?: return null
            return FuelStationPrices(directStation, loaded.meta)
        }
        withContext(io) { CountryLanguages.ensureLoaded(io) }
        val explicitCc = explicitFuelCountryCode(place.facts)
        if (explicitCc != null) {
            if (explicitCc !in SUPPORTED_FUEL_COUNTRIES || !isFuelCountryCoveredAt(explicitCc, point)) return null
            val loaded = loadCountries(listOf(explicitCc)).countries[explicitCc] ?: return null
            matchStationInCountry(place, point, loaded)?.let { return it }
            if (loaded.hasCountryWidePrices) {
                return countryWidePricesForStation(
                    loaded = loaded,
                    point = point,
                    name = place.name,
                    brand = place.facts["brand"],
                    address = place.address,
                    facts = place.facts,
                    operator = place.facts["operator"],
                )
            }
            return null
        }
        val polyCc = CountryLanguages.countryCodeOf(point)?.lowercase()
        val polyLoaded =
            polyCc?.takeIf { it in SUPPORTED_FUEL_COUNTRIES && isFuelCountryCoveredAt(it, point) }?.let { cc ->
                loadCountries(listOf(cc)).countries[cc]
            }
        if (polyLoaded != null) {
            matchStationInCountry(place, point, polyLoaded)?.let { return it }
        }
        val nearbySupported =
            CountryLanguages
                .nearbyCountryCodesIfLoaded(point, COUNTRY_MAX_BORDER_MARGIN_METERS)
                .map { it.lowercase() }
                .filter { it in SUPPORTED_FUEL_COUNTRIES && it != polyCc && isFuelCountryCoveredAt(it, point) }
        if (nearbySupported.isNotEmpty()) {
            val nearbyLoaded = loadCountries(nearbySupported).countries
            for (cc in nearbySupported) {
                val loaded = nearbyLoaded[cc] ?: continue
                matchStationInCountry(place, point, loaded)?.let { return it }
            }
        }
        if (polyCc != null &&
            polyLoaded != null &&
            polyLoaded.hasCountryWidePrices &&
            !CountryLanguages.isNearAnotherCountryIfLoaded(point, polyCc, COUNTRY_MAX_BORDER_MARGIN_METERS)
        ) {
            return countryWidePricesForStation(
                loaded = polyLoaded,
                point = point,
                name = place.name,
                brand = place.facts["brand"],
                address = place.address,
                facts = place.facts,
                operator = place.facts["operator"],
            )
        }
        return null
    }

    private suspend fun matchStationInCountry(
        place: PlaceRef,
        point: GeoPoint,
        loaded: LoadedFuelCountry,
    ): FuelStationPrices? {
        if (loaded.stations.isEmpty()) return null
        val nearby = runCatching { nearbyOsmFuelStations(point) }.getOrDefault(emptyList())
        return matchSingleFuelStation(
            point = point,
            name = place.name,
            brand = place.facts["brand"],
            operator = place.facts["operator"],
            loaded = loaded,
            nearbyOsmCandidates = nearby,
            targetKey = place.osm?.url ?: place.uri,
        )
    }

    private suspend fun loadManifest(
        offline: Boolean,
        forceRefresh: Boolean,
    ): FuelManifest? {
        val now = nowMillis()
        mutex.withLock {
            if (cachedManifest == null) {
                val disk = diskMutex.withLock { withContext(io) { cache?.readManifest() } }
                cachedManifest = disk
                if (previousDiskManifest == null) previousDiskManifest = disk
            }
            val current = cachedManifest
            if (offline ||
                (!forceRefresh && current != null && manifestFetchedAtMs != 0L && now - manifestFetchedAtMs in 0L until MANIFEST_TTL_MS)
            ) {
                return current
            }
        }
        val activeServers = servers()
        if (activeServers.isEmpty()) {
            return mutex.withLock { cachedManifest }
        }
        // One manifest request at a time: a caller that waited takes the answer the one before it got.
        return manifestFetchMutex.withLock {
            if (!forceRefresh) {
                mutex
                    .withLock {
                        val current = cachedManifest
                        if (current != null && manifestFetchedAtMs != 0L && nowMillis() - manifestFetchedAtMs in 0L until MANIFEST_TTL_MS) {
                            return@withLock current
                        }
                        null
                    }?.let { return@withLock it }
            }
            fetchManifest(activeServers)
        }
    }

    private suspend fun fetchManifest(activeServers: List<String>): FuelManifest? =
        when (val ans = source.manifest(activeServers)) {
            is SourceAnswer.Answered -> {
                val manifest = ans.value
                diskMutex.withLock {
                    withContext(io) {
                        cache?.writeManifest(Json.encodeToString(FuelManifest.serializer(), manifest))
                    }
                }
                mutex.withLock {
                    if (cachedManifest != null) previousDiskManifest = cachedManifest
                    cachedManifest = manifest
                    manifestFetchedAtMs = nowMillis()
                }
                manifest
            }

            SourceAnswer.Unreachable -> {
                mutex.withLock { cachedManifest }
            }
        }

    private suspend fun loadOneCountry(
        country: String,
        meta: FuelCountryMeta?,
        offline: Boolean,
    ): LoadedFuelCountry? {
        val current = mutex.withLock { inMemory[country] }
        if (current != null &&
            (
                offline || meta == null ||
                    (current.meta.sha256.equals(meta.sha256, ignoreCase = true) && current.meta.fetchedAt == meta.fetchedAt)
            )
        ) {
            return current
        }
        if (meta != null) {
            val cachedBytes = diskMutex.withLock { withContext(io) { cache?.readCountryGz(country, meta.sha256) } }
            if (cachedBytes != null) {
                val parsed = decodeCountryBytes(country, meta, cachedBytes)
                if (parsed != null) return keepInMemory(country, parsed, replace = !offline)
            }
        }
        val fallbackDisk = readAnyKeptCountryFromDisk(country, fallbackMeta = meta, replace = !offline)
        val kept = current ?: fallbackDisk
        if (offline || meta == null) return kept

        val activeServers = servers()
        if (activeServers.isEmpty()) return kept
        if (!isValidFuelBundleFilename(country, meta.file)) return kept
        // A file that just failed is not asked for again (nor a new manifest forced) for a while.
        if (fileFailing(meta.file)) return kept

        when (val firstFetch = source.fetchCountryFile(activeServers, meta.file, meta.sha256)) {
            is FuelFileFetch.Downloaded -> {
                return saveAndDecodeCountry(country, meta, firstFetch.bytes) ?: kept.also { rememberFailedFile(meta.file) }
            }

            FuelFileFetch.ChecksumMismatch, FuelFileFetch.NotFound -> {
                // Re-read the manifest once before giving up on a sha mismatch or a missing file.
                val refreshed = loadManifest(offline = false, forceRefresh = true)
                val newMeta = refreshed?.countries?.firstOrNull { it.country.equals(country, ignoreCase = true) }
                if (newMeta != null && (newMeta.file != meta.file || !newMeta.sha256.equals(meta.sha256, ignoreCase = true))) {
                    val cachedNew = diskMutex.withLock { withContext(io) { cache?.readCountryGz(country, newMeta.sha256) } }
                    if (cachedNew != null) {
                        decodeCountryBytes(country, newMeta, cachedNew)?.let {
                            mutex.withLock { inMemory[country] = it }
                            return it
                        }
                    }
                    if (isValidFuelBundleFilename(country, newMeta.file) && !fileFailing(newMeta.file)) {
                        val retry = source.fetchCountryFile(activeServers, newMeta.file, newMeta.sha256)
                        if (retry is FuelFileFetch.Downloaded) {
                            saveAndDecodeCountry(country, newMeta, retry.bytes)?.let { return it }
                        }
                        // An unreachable server is no fault of the file: the server's own pause covers it.
                        if (retry != FuelFileFetch.Unreachable) rememberFailedFile(newMeta.file)
                    }
                }
                rememberFailedFile(meta.file)
                return kept
            }

            FuelFileFetch.Unreachable -> {
                // No fault of the file (an error, a 429, no connection): the server's own pause, which
                // keeps a 429's Retry-After and clears when the connection returns, decides when to ask again.
                return kept
            }
        }
    }

    private suspend fun saveAndDecodeCountry(
        country: String,
        meta: FuelCountryMeta,
        bytes: ByteArray,
    ): LoadedFuelCountry? {
        val parsed = decodeCountryBytes(country, meta, bytes) ?: return null
        diskMutex.withLock {
            withContext(io) {
                cache?.writeCountryGz(country, bytes)
                cache?.writeCountryMeta(country, meta)
            }
        }
        mutex.withLock { inMemory[country] = parsed }
        return parsed
    }

    /**
     * Keeps [loaded] as the country's copy in memory; without [replace] (a read of the phone's copy
     * only, which may run beside a download) a copy already there, perhaps just downloaded, stays.
     */
    private suspend fun keepInMemory(
        country: String,
        loaded: LoadedFuelCountry,
        replace: Boolean,
    ): LoadedFuelCountry =
        mutex.withLock {
            if (replace) loaded.also { inMemory[country] = it } else inMemory.getOrPut(country) { loaded }
        }

    private suspend fun readAnyKeptCountryFromDisk(
        country: String,
        fallbackMeta: FuelCountryMeta?,
        replace: Boolean,
    ): LoadedFuelCountry? {
        val (bytes, diskMeta) =
            diskMutex.withLock {
                withContext(io) {
                    val activeCache = cache ?: return@withContext null to null
                    val countryMeta = activeCache.readCountryMeta(country)
                    if (countryMeta != null) {
                        val gz = activeCache.readCountryGz(country, expectedSha256 = countryMeta.sha256)
                        return@withContext gz to countryMeta
                    }
                    val gz = activeCache.readCountryGz(country, expectedSha256 = "") ?: return@withContext null to null
                    val meta =
                        previousDiskManifest?.countries?.firstOrNull { it.country.equals(country, ignoreCase = true) }
                            ?: activeCache.readManifest()?.countries?.firstOrNull { it.country.equals(country, ignoreCase = true) }
                            ?: fallbackMeta
                    gz to meta
                }
            }
        if (bytes == null || diskMeta == null) return null
        return decodeCountryBytes(country, diskMeta, bytes)?.let { keepInMemory(country, it, replace) }
    }

    private suspend fun decodeCountryBytes(
        country: String,
        meta: FuelCountryMeta,
        gzBytes: ByteArray,
    ): LoadedFuelCountry? =
        try {
            withContext(io) {
                val rawJson = gunzip(gzBytes, MAX_COUNTRY_UNCOMPRESSED_BYTES).decodeToString()
                val parsed = parseFuelCountryBundle(rawJson, expectedCountry = country)
                LoadedFuelCountry(
                    meta = meta,
                    stations = parsed.stations,
                    grid = FuelStationGrid.build(parsed.stations),
                    maxPrices = parsed.maxPrices,
                    listPrices = parsed.listPrices,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
}
