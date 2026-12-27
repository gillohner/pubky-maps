package to.pubky.maps.fuel

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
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
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.CountryLanguages
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.geoPointOrNull
import kotlin.concurrent.Volatile

private const val MANIFEST_FILE = "fuel-manifest.json"
private const val MANIFEST_TTL_MS = 30L * 60L * 1000L
private const val MAX_COUNTRY_UNCOMPRESSED_BYTES = 16 * 1024 * 1024
private const val FETCH_TIMEOUT_MS = 25_000L

/** Result of loading fuel price data for one or more countries. */
data class FuelCountriesAnswer(
    val countries: Map<String, LoadedFuelCountry> = emptyMap(),
    /** True when at least one requested country had no cached data and the server list failed online. */
    val failed: Boolean = false,
    /** Requested supported countries whose manifest has no entry for them online and no cached data exists. */
    val unavailableCountries: Set<String> = emptySet(),
)

/** Outcome of looking up official fuel prices for a single opened place. */
sealed interface FuelPlaceLookupResult {
    data class Found(
        val prices: FuelStationPrices,
    ) : FuelPlaceLookupResult

    data class CountryUnavailable(
        val country: String,
    ) : FuelPlaceLookupResult

    data object NotFound : FuelPlaceLookupResult
}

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

/** Lookup surface used by Search, AlongRouteSearch, and PlacePageController. */
interface FuelPriceLookup {
    /** Supported country codes (`fr`, `es`, `it`, `at`, `pt`, `si`, `hr`) touching [area]. */
    suspend fun countriesForArea(area: SearchArea): List<String>

    /** Supported country codes touching [points]. */
    suspend fun countriesForPoints(points: List<GeoPoint>): List<String>

    /** Loads country datasets for [countries], fetching only missing/newer country files without sending coordinates. */
    suspend fun loadCountries(countries: List<String>): FuelCountriesAnswer

    /** Looks up prices for an opened [place] (direct ID for [PlaceSource.FuelPrice] or distance/brand match). */
    suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices?

    /** Looks up prices for an opened [place], distinguishing a manifest-omitted supported country from an unmatched station. */
    suspend fun lookupForPlaceResult(place: PlaceRef): FuelPlaceLookupResult =
        lookupForPlace(place)?.let(FuelPlaceLookupResult::Found) ?: FuelPlaceLookupResult.NotFound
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
    private val fallback: ServerFallback = ServerFallback(),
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
                    if (!response.status.isSuccess()) throw IOException("HTTP ${response.status.value}")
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
                        if (response.status == HttpStatusCode.NotFound) {
                            sawNotFound = true
                            throw IOException("HTTP 404")
                        }
                        if (!response.status.isSuccess()) throw IOException("HTTP ${response.status.value}")
                        response.readLimitedBytes(ResponseLimits.BULK_FEED_BYTES)
                    }
                }
            if (attempt is to.pubky.maps.search.ServerAttempt.Answered) {
                val bytes = attempt.value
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
 * Fetches, caches, and serves official European fuel-price datasets per country without ever sending
 * the user's coordinates to a server.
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
) : FuelPriceLookup {
    private val mutex = Mutex()
    private val diskMutex = Mutex()
    private var cachedManifest: FuelManifest? = null
    private var previousDiskManifest: FuelManifest? = null
    private var manifestFetchedAtMs: Long = 0L
    private val inMemory = HashMap<String, LoadedFuelCountry>()

    override suspend fun countriesForArea(area: SearchArea): List<String> {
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
        return samplePoints
            .mapNotNull { CountryLanguages.countryCodeOf(it)?.lowercase() }
            .filter { it in SUPPORTED_FUEL_COUNTRIES }
            .distinct()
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
        return sampled
            .mapNotNull { CountryLanguages.countryCodeOf(it)?.lowercase() }
            .filter { it in SUPPORTED_FUEL_COUNTRIES }
            .distinct()
    }

    override suspend fun loadCountries(countries: List<String>): FuelCountriesAnswer {
        val wanted = countries.map { it.lowercase() }.filter { it in SUPPORTED_FUEL_COUNTRIES }.distinct()
        if (wanted.isEmpty()) return FuelCountriesAnswer()
        val offline = offlineMode()
        val manifestResult = loadManifest(offline, forceRefresh = false)
        val manifest = manifestResult.first
        val manifestFetchFailed = manifestResult.second
        var anyFailed = manifestFetchFailed && manifest == null
        val unavailable = LinkedHashSet<String>()
        val out = LinkedHashMap<String, LoadedFuelCountry>()

        for (cc in wanted) {
            val currentManifest = mutex.withLock { cachedManifest } ?: manifest
            val meta = currentManifest?.countries?.firstOrNull { it.country.equals(cc, ignoreCase = true) }
            val loaded = loadOneCountry(cc, meta, offline)
            if (loaded != null) {
                out[cc] = loaded
            } else if (!offline) {
                val latestManifest = mutex.withLock { cachedManifest } ?: currentManifest
                val latestMeta = latestManifest?.countries?.firstOrNull { it.country.equals(cc, ignoreCase = true) }
                if (latestMeta != null || manifestFetchFailed || latestManifest == null) {
                    anyFailed = true
                } else {
                    unavailable += cc
                }
            }
        }
        return FuelCountriesAnswer(out, anyFailed && out.isEmpty(), unavailable)
    }

    override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? =
        (lookupForPlaceResult(place) as? FuelPlaceLookupResult.Found)?.prices

    override suspend fun lookupForPlaceResult(place: PlaceRef): FuelPlaceLookupResult {
        val point = place.point ?: return FuelPlaceLookupResult.NotFound
        val parsedDirect = parseFuelStationUri(place.uri)
        val country =
            parsedDirect?.first
                ?: run {
                    withContext(io) { CountryLanguages.ensureLoaded(io) }
                    CountryLanguages.countryCodeOf(point)?.lowercase()?.takeIf { it in SUPPORTED_FUEL_COUNTRIES }
                }
                ?: return FuelPlaceLookupResult.NotFound
        val answer = loadCountries(listOf(country))
        val loaded =
            answer.countries[country]
                ?: return if (country in answer.unavailableCountries) {
                    FuelPlaceLookupResult.CountryUnavailable(country)
                } else {
                    FuelPlaceLookupResult.NotFound
                }
        if (parsedDirect != null) {
            val directStation = loaded.stations.firstOrNull { it.id == parsedDirect.second } ?: return FuelPlaceLookupResult.NotFound
            return FuelPlaceLookupResult.Found(FuelStationPrices(directStation, loaded.meta))
        }
        val nearby = runCatching { nearbyOsmFuelStations(point) }.getOrDefault(emptyList())
        val matched =
            matchSingleFuelStation(
                point = point,
                name = place.name,
                brand = place.facts["brand"],
                operator = place.facts["operator"],
                loaded = loaded,
                nearbyOsmCandidates = nearby,
                targetKey = place.osm?.url ?: place.uri,
            ) ?: return FuelPlaceLookupResult.NotFound
        return FuelPlaceLookupResult.Found(matched)
    }

    private suspend fun loadManifest(
        offline: Boolean,
        forceRefresh: Boolean,
    ): Pair<FuelManifest?, Boolean> {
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
                return current to false
            }
        }
        val activeServers = servers()
        if (activeServers.isEmpty()) {
            return mutex.withLock { cachedManifest to true }
        }
        return when (val ans = source.manifest(activeServers)) {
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
                manifest to false
            }

            SourceAnswer.Unreachable -> {
                mutex.withLock { cachedManifest to true }
            }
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
                if (parsed != null) {
                    mutex.withLock { inMemory[country] = parsed }
                    return parsed
                }
            }
        }
        val fallbackDisk = readAnyKeptCountryFromDisk(country, fallbackMeta = meta)
        val kept = current ?: fallbackDisk
        if (offline || meta == null) return kept

        val activeServers = servers()
        if (activeServers.isEmpty()) return kept
        if (!isValidFuelBundleFilename(country, meta.file)) return kept

        when (val firstFetch = source.fetchCountryFile(activeServers, meta.file, meta.sha256)) {
            is FuelFileFetch.Downloaded -> {
                return saveAndDecodeCountry(country, meta, firstFetch.bytes) ?: kept
            }

            FuelFileFetch.ChecksumMismatch, FuelFileFetch.NotFound -> {
                // Re-read the manifest once before counting a sha mismatch or missing file as a failure.
                val refreshed = loadManifest(offline = false, forceRefresh = true).first
                val newMeta = refreshed?.countries?.firstOrNull { it.country.equals(country, ignoreCase = true) }
                if (newMeta != null && (newMeta.file != meta.file || !newMeta.sha256.equals(meta.sha256, ignoreCase = true))) {
                    val cachedNew = diskMutex.withLock { withContext(io) { cache?.readCountryGz(country, newMeta.sha256) } }
                    if (cachedNew != null) {
                        decodeCountryBytes(country, newMeta, cachedNew)?.let {
                            mutex.withLock { inMemory[country] = it }
                            return it
                        }
                    }
                    if (isValidFuelBundleFilename(country, newMeta.file)) {
                        val retry = source.fetchCountryFile(activeServers, newMeta.file, newMeta.sha256)
                        if (retry is FuelFileFetch.Downloaded) {
                            return saveAndDecodeCountry(country, newMeta, retry.bytes) ?: kept
                        }
                    }
                }
                return kept
            }

            FuelFileFetch.Unreachable -> {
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

    private suspend fun readAnyKeptCountryFromDisk(
        country: String,
        fallbackMeta: FuelCountryMeta?,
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
        return decodeCountryBytes(country, diskMeta, bytes)?.also {
            mutex.withLock { inMemory[country] = it }
        }
    }

    private suspend fun decodeCountryBytes(
        country: String,
        meta: FuelCountryMeta,
        gzBytes: ByteArray,
    ): LoadedFuelCountry? =
        try {
            withContext(io) {
                val rawJson = gunzip(gzBytes, MAX_COUNTRY_UNCOMPRESSED_BYTES).decodeToString()
                val stations = parseFuelCountryJson(rawJson, expectedCountry = country)
                LoadedFuelCountry(meta, stations, FuelStationGrid.build(stations))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
}
