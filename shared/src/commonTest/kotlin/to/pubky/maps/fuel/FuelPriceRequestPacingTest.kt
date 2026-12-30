package to.pubky.maps.fuel

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.toByteString
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

/** How often the fuel price repository asks its servers when the map asks on every move. */
class FuelPriceRequestPacingTest {
    private val now = 1_800_000_000L
    private val server = "https://fuel.example"

    private val itBundle =
        """
        {"country":"it","fetchedAt":$now,"stations":[
          {"id":"1","lat":45.4642,"lon":9.1900,"brand":"Eni","prices":[{"grade":"diesel","price":1.7}]}
        ]}
        """.trimIndent().encodeToByteArray()

    private val itMeta =
        FuelCountryMeta(
            country = "it",
            sourceName = "Test",
            sourceUrl = "https://fuel.example/",
            rhythmHours = 6,
            priceRhythmHours = 24,
            fetchedAt = now,
            file = "it-11111111.json.gz",
            sha256 = itBundle.toByteString().sha256().hex(),
        )

    private val manifestJson =
        Json.encodeToString(FuelManifest.serializer(), FuelManifest(version = 1, builtAt = now, countries = listOf(itMeta)))

    private fun TestScope.repo(
        engine: MockEngine,
        clockMs: () -> Long = { now * 1000L },
        hasNetwork: () -> Boolean = { true },
    ) = FuelPriceRepository(
        // The server's pauses run on the same clock as the repository's.
        source =
            HttpFuelPriceSource(
                HttpClient(engine),
                ServerFallback(
                    clock =
                        object : Clock {
                            override fun now(): Instant = Instant.fromEpochMilliseconds(clockMs())
                        },
                    backOffOnFailure = true,
                    hasNetwork = hasNetwork,
                ),
            ),
        cache = null,
        servers = { listOf(server) },
        gunzip = { b, _ -> b },
        nowMillis = clockMs,
        offlineMode = { false },
        io = StandardTestDispatcher(testScheduler),
        hasNetwork = hasNetwork,
    )

    @Test
    fun aFailingManifestServerIsNotAskedAgainOnTheNextMapMove() =
        runTest {
            var asks = 0
            val engine =
                MockEngine {
                    asks++
                    respond("", HttpStatusCode.ServiceUnavailable)
                }
            val repo = repo(engine)
            assertTrue(repo.loadCountries(listOf("it")).countries.isEmpty())
            assertTrue(repo.loadCountries(listOf("it")).countries.isEmpty())
            assertEquals(1, asks)
        }

    @Test
    fun aRateLimitedCountryFileWaitsForItsRetryAfter() =
        runTest {
            val asked = ArrayList<String>()
            val engine =
                MockEngine { request ->
                    val path = request.url.encodedPath.trimStart('/')
                    asked += path
                    if (path == "fuel-manifest.json") {
                        respond(manifestJson, HttpStatusCode.OK)
                    } else {
                        respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "120"))
                    }
                }
            var clockMs = now * 1000L
            val repo = repo(engine, clockMs = { clockMs })
            repo.loadCountries(listOf("it"))
            assertEquals(1, asked.count { it == itMeta.file })
            // Past the 60 s a 429 without Retry-After would wait, not past the 120 s it asked for.
            clockMs += 90_000L
            repo.loadCountries(listOf("it"))
            assertEquals(1, asked.count { it == itMeta.file })
            // After its Retry-After the file is asked again, long before the 5 minutes a bad file waits.
            clockMs += 31_000L
            repo.loadCountries(listOf("it"))
            assertEquals(2, asked.count { it == itMeta.file })
            assertEquals(1, asked.count { it == "fuel-manifest.json" })
        }

    @Test
    fun aServerErrorOnTheCountryFileWaitsOnlyForTheServersPause() =
        runTest {
            val asked = ArrayList<String>()
            var fileUp = false
            val engine =
                MockEngine { request ->
                    val path = request.url.encodedPath.trimStart('/')
                    asked += path
                    when {
                        path == "fuel-manifest.json" -> respond(manifestJson, HttpStatusCode.OK)
                        fileUp -> respond(itBundle, HttpStatusCode.OK)
                        else -> respond("", HttpStatusCode.ServiceUnavailable)
                    }
                }
            var clockMs = now * 1000L
            val repo = repo(engine, clockMs = { clockMs })
            assertTrue(repo.loadCountries(listOf("it")).countries.isEmpty())
            // Within the server's first 30 s pause nothing is asked.
            clockMs += 10_000L
            assertTrue(repo.loadCountries(listOf("it")).countries.isEmpty())
            assertEquals(1, asked.count { it == itMeta.file })
            // The server is back: the prices are there after its pause, not 5 minutes later.
            fileUp = true
            clockMs += 21_000L
            assertNotNull(repo.loadCountries(listOf("it")).countries["it"])
            assertEquals(2, asked.count { it == itMeta.file })
        }

    @Test
    fun aRenamedFileTheServerCouldNotSendIsAskedAgainAfterTheServersPause() =
        runTest {
            val renamed = itMeta.copy(file = "it-22222222.json.gz")
            val renamedManifest =
                Json.encodeToString(FuelManifest.serializer(), FuelManifest(version = 1, builtAt = now, countries = listOf(renamed)))
            val asked = ArrayList<String>()
            var manifests = 0
            var serverUp = false
            val engine =
                MockEngine { request ->
                    val path = request.url.encodedPath.trimStart('/')
                    asked += path
                    when {
                        path == "fuel-manifest.json" -> respond(if (manifests++ == 0) manifestJson else renamedManifest, HttpStatusCode.OK)
                        path == itMeta.file -> respond("", HttpStatusCode.NotFound)
                        serverUp -> respond(itBundle, HttpStatusCode.OK)
                        else -> respond("", HttpStatusCode.ServiceUnavailable)
                    }
                }
            var clockMs = now * 1000L
            val repo = repo(engine, clockMs = { clockMs })
            // The old file is gone, the re-read manifest names a new one, and the server fails to send it.
            assertTrue(repo.loadCountries(listOf("it")).countries.isEmpty())
            assertEquals(1, asked.count { it == renamed.file })
            serverUp = true
            clockMs += 31_000L
            assertNotNull(repo.loadCountries(listOf("it")).countries["it"])
            assertEquals(2, asked.count { it == renamed.file })
        }

    @Test
    fun nothingIsAskedWithoutAConnection() =
        runTest {
            var asks = 0
            val engine =
                MockEngine {
                    asks++
                    respond(manifestJson, HttpStatusCode.OK)
                }
            val repo = repo(engine, hasNetwork = { false })
            assertTrue(repo.loadCountries(listOf("it")).countries.isEmpty())
            assertEquals(0, asks)
        }

    @Test
    fun aMissingCountryFileIsRememberedSoTheManifestIsNotForcedOnEveryMove() =
        runTest {
            val asked = ArrayList<String>()
            var clockMs = now * 1000L
            val engine =
                MockEngine { request ->
                    val path = request.url.encodedPath.trimStart('/')
                    asked += path
                    if (path == "fuel-manifest.json") {
                        respond(manifestJson, HttpStatusCode.OK)
                    } else {
                        respond("", HttpStatusCode.NotFound)
                    }
                }
            val repo = repo(engine, clockMs = { clockMs })
            repo.loadCountries(listOf("it"))
            // The 404 re-read the manifest once (it still names the same file).
            assertEquals(2, asked.count { it == "fuel-manifest.json" })
            assertEquals(1, asked.count { it == itMeta.file })

            clockMs += 60_000L
            repo.loadCountries(listOf("it"))
            assertEquals(2, asked.count { it == "fuel-manifest.json" })
            assertEquals(1, asked.count { it == itMeta.file })

            // After the pause the file is asked for again; a 404 is no reason to back off the server.
            clockMs += FAILED_COUNTRY_FILE_RETRY_MS
            repo.loadCountries(listOf("it"))
            assertEquals(2, asked.count { it == itMeta.file })
        }

    @Test
    fun aMapMoveDoesNotRestartADownloadAndEveryCallerSharesIt() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            var fileAsks = 0
            val source =
                object : FuelPriceSource {
                    override suspend fun manifest(servers: List<String>): SourceAnswer<FuelManifest> =
                        SourceAnswer.Answered(FuelManifest(version = 1, builtAt = now, countries = listOf(itMeta)), server)

                    override suspend fun countryFile(
                        servers: List<String>,
                        file: String,
                        expectedSha256: String,
                    ): SourceAnswer<ByteArray> {
                        fileAsks++
                        gate.await()
                        return SourceAnswer.Answered(itBundle, server)
                    }
                }
            val io: CoroutineDispatcher = StandardTestDispatcher(testScheduler)
            val repo =
                FuelPriceRepository(
                    source = source,
                    cache = null,
                    servers = { listOf(server) },
                    gunzip = { b, _ -> b },
                    nowMillis = { now * 1000L },
                    offlineMode = { false },
                    io = io,
                )
            // The first view asks, then the map moves on before the file is in.
            val firstView = launch { repo.loadCountries(listOf("it")) }
            advanceUntilIdle()
            assertEquals(1, fileAsks)
            firstView.cancel()
            val secondView = async { repo.loadCountries(listOf("it")) }
            advanceUntilIdle()
            gate.complete(Unit)
            val answer = secondView.await()
            assertNotNull(answer.countries["it"])
            assertEquals(1, fileAsks)
        }

    @Test
    fun aDownloadCutByALostConnectionIsAskedAgainOnceTheConnectionIsBack() =
        runTest {
            var connected = true
            var fileAsks = 0
            val source =
                object : FuelPriceSource {
                    override suspend fun manifest(servers: List<String>): SourceAnswer<FuelManifest> =
                        SourceAnswer.Answered(FuelManifest(version = 1, builtAt = now, countries = listOf(itMeta)), server)

                    override suspend fun countryFile(
                        servers: List<String>,
                        file: String,
                        expectedSha256: String,
                    ): SourceAnswer<ByteArray> {
                        fileAsks++
                        if (fileAsks == 1) {
                            connected = false
                            return SourceAnswer.Unreachable
                        }
                        return SourceAnswer.Answered(itBundle, server)
                    }
                }
            val repo =
                FuelPriceRepository(
                    source = source,
                    cache = null,
                    servers = { listOf(server) },
                    gunzip = { b, _ -> b },
                    nowMillis = { now * 1000L },
                    offlineMode = { false },
                    io = StandardTestDispatcher(testScheduler),
                    hasNetwork = { connected },
                )
            assertTrue(repo.loadCountries(listOf("it")).countries.isEmpty())
            connected = true
            assertNotNull(repo.loadCountries(listOf("it")).countries["it"])
            assertEquals(2, fileAsks)
        }

    @Test
    fun anOfflineCallerReadsThePhonesCopyWithoutWaitingForARunningDownload() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            var offline = false
            var fileAsks = 0
            val older = itMeta.copy(fetchedAt = now - 3600, file = "it-00000000.json.gz")
            var meta = older
            val source =
                object : FuelPriceSource {
                    override suspend fun manifest(servers: List<String>): SourceAnswer<FuelManifest> =
                        SourceAnswer.Answered(FuelManifest(version = 1, builtAt = now, countries = listOf(meta)), server)

                    override suspend fun countryFile(
                        servers: List<String>,
                        file: String,
                        expectedSha256: String,
                    ): SourceAnswer<ByteArray> {
                        fileAsks++
                        if (fileAsks > 1) gate.await()
                        return SourceAnswer.Answered(itBundle, server)
                    }
                }
            var clockMs = now * 1000L
            val repo =
                FuelPriceRepository(
                    source = source,
                    cache = null,
                    servers = { listOf(server) },
                    gunzip = { b, _ -> b },
                    nowMillis = { clockMs },
                    offlineMode = { offline },
                    io = StandardTestDispatcher(testScheduler),
                )
            // The phone keeps the older file; a newer one is out and its download stalls.
            assertNotNull(repo.loadCountries(listOf("it")).countries["it"])
            meta = itMeta
            clockMs += 31L * 60L * 1000L
            val download = async { repo.loadCountries(listOf("it")) }
            advanceUntilIdle()
            assertEquals(2, fileAsks)

            // Offline mode goes on: the kept prices answer at once, not after the download.
            offline = true
            val offlineAnswer = async { repo.loadCountries(listOf("it")) }
            advanceUntilIdle()
            assertTrue(offlineAnswer.isCompleted)
            assertEquals(
                older.fetchedAt,
                offlineAnswer
                    .await()
                    .countries["it"]
                    ?.meta
                    ?.fetchedAt,
            )

            // The download is not ended by the offline read, and its newer copy answers from then on.
            gate.complete(Unit)
            assertEquals(
                itMeta.fetchedAt,
                download
                    .await()
                    .countries["it"]
                    ?.meta
                    ?.fetchedAt,
            )
            assertEquals(
                itMeta.fetchedAt,
                repo
                    .loadCountries(listOf("it"))
                    .countries["it"]
                    ?.meta
                    ?.fetchedAt,
            )
        }
}
