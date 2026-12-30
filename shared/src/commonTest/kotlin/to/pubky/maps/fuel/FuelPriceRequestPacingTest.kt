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
import to.pubky.maps.search.SourceAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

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
        source = HttpFuelPriceSource(HttpClient(engine)),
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
            val repo = repo(engine)
            repo.loadCountries(listOf("it"))
            repo.loadCountries(listOf("it"))
            assertEquals(1, asked.count { it == itMeta.file })
            assertEquals(1, asked.count { it == "fuel-manifest.json" })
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
}
