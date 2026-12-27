package to.pubky.maps.fuel

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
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

private const val MANIFEST_FILE = "fuel-manifest.json"
private const val MANIFEST_TTL_MS = 30L * 60L * 1000L
private const val MAX_COUNTRY_UNCOMPRESSED_BYTES = 16 * 1024 * 1024
private const val FETCH_TIMEOUT_MS = 25_000L

/** Result of loading fuel price data for one or more countries. */
data class FuelCountriesAnswer(
    val countries: Map<String, LoadedFuelCountry> = emptyMap(),
    /** True when at least one requested country had no cached data and the server list failed online. */
    val failed: Boolean = false,
)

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
}

/** Network source for `fuel-manifest.json` and `<cc>.json.gz`. */
interface FuelPriceSource {
    suspend fun manifest(servers: List<String>): SourceAnswer<FuelManifest>

    suspend fun countryFile(
        servers: List<String>,
        file: String,
        expectedSha256: String,
    ): SourceAnswer<ByteArray>
}

/** Disk cache under `noBackupFilesDir/fuel-prices/` keeping `manifest.json` and `<cc>.json.gz`. */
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
        fallback.first(servers) { server ->
            val url =
                URLBuilder(server)
                    .apply { appendPathSegments(file) }
                    .buildString()
            val bytes =
                client.getLimited(url, ResponseLimits.BULK_FEED_BYTES, {
                    timeout { requestTimeoutMillis = FETCH_TIMEOUT_MS }
                }) { response ->
                    if (!response.status.isSuccess()) throw IOException("HTTP ${response.status.value}")
                    response.readLimitedBytes(ResponseLimits.BULK_FEED_BYTES)
                }
            if (expectedSha256.isNotEmpty()) {
                val actual = bytes.toByteString().sha256().hex()
                if (!actual.equals(expectedSha256, ignoreCase = true)) {
                    throw IOException("Fuel file $file checksum mismatch")
                }
            }
            bytes
        }
}

/** Okio [FuelPriceDiskCache] writing atomically inside [dir]. */
class FileFuelPriceDiskCache(
    private val fileSystem: FileSystem,
    private val dir: Path,
) : FuelPriceDiskCache {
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

    private fun writeAtomic(
        target: Path,
        bytes: ByteArray,
    ) {
        try {
            target.parent?.let(fileSystem::createDirectories)
            val tmp = target.parent?.let { it / "${target.name}.new" } ?: "${target.name}.new".toPath()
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
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : FuelPriceLookup {
    private val mutex = Mutex()
    private var cachedManifest: FuelManifest? = null
    private var manifestFetchedAtMs: Long = 0L
    private val inMemory = HashMap<String, LoadedFuelCountry>()

    override suspend fun countriesForArea(area: SearchArea): List<String> {
        withContext(io) { CountryLanguages.ensureLoaded(io) }
        val samplePoints =
            buildList {
                add(area.centre)
                area.view?.let { box ->
                    add(GeoPoint(box.north, box.west))
                    add(GeoPoint(box.north, box.east))
                    add(GeoPoint(box.south, box.west))
                    add(GeoPoint(box.south, box.east))
                    add(GeoPoint((box.north + box.south) / 2.0, box.west))
                    add(GeoPoint((box.north + box.south) / 2.0, box.east))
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
        val manifestResult = loadManifest(offline)
        val manifest = manifestResult.first
        var anyFailed = manifestResult.second && manifest == null
        val out = LinkedHashMap<String, LoadedFuelCountry>()

        for (cc in wanted) {
            val meta = manifest?.countries?.firstOrNull { it.country.equals(cc, ignoreCase = true) }
            val loaded = loadOneCountry(cc, meta, offline)
            if (loaded != null) {
                out[cc] = loaded
            } else if (!offline && meta != null) {
                anyFailed = true
            }
        }
        return FuelCountriesAnswer(out, anyFailed && out.isEmpty())
    }

    override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? {
        val point = place.point ?: return null
        val parsedDirect = parseFuelStationUri(place.uri)
        val country =
            parsedDirect?.first
                ?: run {
                    withContext(io) { CountryLanguages.ensureLoaded(io) }
                    CountryLanguages.countryCodeOf(point)?.lowercase()?.takeIf { it in SUPPORTED_FUEL_COUNTRIES }
                }
                ?: return null
        val loaded = loadCountries(listOf(country)).countries[country] ?: return null
        if (parsedDirect != null) {
            val directStation = loaded.stations.firstOrNull { it.id == parsedDirect.second } ?: return null
            return FuelStationPrices(directStation, loaded.meta)
        }
        return matchSingleFuelStation(
            point = point,
            name = place.name,
            brand = place.facts["brand"],
            operator = place.facts["operator"],
            loaded = loaded,
        )
    }

    private suspend fun loadManifest(offline: Boolean): Pair<FuelManifest?, Boolean> {
        val now = nowMillis()
        mutex.withLock {
            if (cachedManifest == null) {
                cachedManifest = withContext(io) { cache?.readManifest() }
            }
            val current = cachedManifest
            if (offline || (current != null && now - manifestFetchedAtMs in 0L until MANIFEST_TTL_MS)) {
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
                withContext(io) {
                    cache?.writeManifest(
                        kotlinx.serialization.json.Json
                            .encodeToString(FuelManifest.serializer(), manifest),
                    )
                }
                mutex.withLock {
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
            (offline || meta == null || (current.meta.sha256 == meta.sha256 && current.meta.fetchedAt == meta.fetchedAt))
        ) {
            return current
        }
        if (meta != null) {
            val cachedBytes = withContext(io) { cache?.readCountryGz(country, meta.sha256) }
            if (cachedBytes != null) {
                val parsed = decodeCountryBytes(country, meta, cachedBytes)
                if (parsed != null) {
                    mutex.withLock { inMemory[country] = parsed }
                    return parsed
                }
            }
        } else {
            val cachedBytes = withContext(io) { cache?.readCountryGz(country, expectedSha256 = "") }
            if (cachedBytes != null && current != null) return current
            // When manifest failed, decode cached gz with synthetic metadata from disk if manifest was cached.
            if (cachedBytes != null) {
                val diskMeta = withContext(io) { cache?.readManifest()?.countries?.firstOrNull { it.country == country } }
                if (diskMeta != null) {
                    val parsed = decodeCountryBytes(country, diskMeta, cachedBytes)
                    if (parsed != null) {
                        mutex.withLock { inMemory[country] = parsed }
                        return parsed
                    }
                }
            }
        }
        if (offline || meta == null) return current
        val activeServers = servers()
        if (activeServers.isEmpty()) return current
        return when (val ans = source.countryFile(activeServers, meta.file, meta.sha256)) {
            is SourceAnswer.Answered -> {
                withContext(io) { cache?.writeCountryGz(country, ans.value) }
                val parsed = decodeCountryBytes(country, meta, ans.value)
                if (parsed != null) {
                    mutex.withLock { inMemory[country] = parsed }
                    parsed
                } else {
                    current
                }
            }

            SourceAnswer.Unreachable -> {
                current
            }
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
                LoadedFuelCountry(meta, stations)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
}
