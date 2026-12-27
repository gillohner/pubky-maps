package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toOkioPath
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.Service
import to.pubky.maps.net.ResponseSizeLimit
import to.pubky.maps.search.SourceAnswer
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class AndroidChargerStatusTest {
    private val sampleGeoJson =
        """
        {
          "type": "FeatureCollection",
          "features": [
            {
              "id": "NL-EFL-1",
              "type": "Feature",
              "geometry": { "type": "Point", "coordinates": [4.949918, 52.65649] },
              "properties": {
                "operator_name": "E-Flux by Road",
                "address": "Noordspierdijkerweg 179",
                "last_updated": "2026-12-26T04:07:01Z",
                "availabilities": [
                  {
                    "total": 4,
                    "available": 3,
                    "power_max": 22080.0,
                    "connector_type": "IEC_62196_T2",
                    "connector_format": "SOCKET"
                  }
                ]
              }
            }
          ]
        }
        """.trimIndent()

    private fun gzip(text: String): ByteArray =
        ByteArrayOutputStream()
            .also { out ->
                GZIPOutputStream(out).use { it.write(text.encodeToByteArray()) }
            }.toByteArray()

    @Test
    fun openChargerFeedSourceDecompressesRealGzipAndDiskCachePersistsAtomically() {
        val gz = gzip(sampleGeoJson)
        val dir = Files.createTempDirectory("charger-status-test").toFile()
        try {
            val cache = FileChargerStatusDiskCache(FileSystem.SYSTEM, dir.toOkioPath())
            val meta =
                ChargerStatusCacheMeta(
                    fetchedAtMs = 123_456L,
                    serverUrl = "https://opendata.ndw.nu/charging_point_locations.geojson.gz",
                    sourceName = "NDW Open Data",
                    sourceUrl = "https://opendata.ndw.nu",
                    etag = "\"etag-1\"",
                )
            cache.write(gz, meta)
            assertEquals(meta, cache.readMeta())
            val loaded = cache.readFeedBytes()
            assertNotNull(loaded)
            val index = openChargerFeedSource(loaded).use { parseNdwChargerGeoJsonStream(it, fetchedAtMs = 123_456L) }
            assertEquals(1, index.stations.size)
            assertEquals("E-Flux by Road", index.stations.single().operator)
            assertEquals(3, index.stations.single().availableCount)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun httpChargerStatusSourceHandlesGzip200Conditional304And429() =
        runTest {
            val gz = gzip(sampleGeoJson)
            var call = 0
            val seenIfNoneMatch = mutableListOf<String?>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        call++
                        seenIfNoneMatch += request.headers[HttpHeaders.IfNoneMatch]
                        when (call) {
                            1 -> {
                                respond(
                                    content = gz,
                                    status = HttpStatusCode.OK,
                                    headers = headersOf(HttpHeaders.ETag, "\"v1\""),
                                )
                            }

                            2 -> {
                                respond(
                                    content = ByteArray(0),
                                    status = HttpStatusCode.NotModified,
                                    headers = headersOf(HttpHeaders.ETag, "\"v2\""),
                                )
                            }

                            else -> {
                                respond(
                                    content = "Too Many Requests",
                                    status = HttpStatusCode.TooManyRequests,
                                    headers = headersOf(HttpHeaders.RetryAfter, "120"),
                                )
                            }
                        }
                    },
                ) {
                    install(ResponseSizeLimit)
                }
            val source = HttpChargerStatusSource(client)
            val servers = ServerDefaults.lists[Service.ChargerStatus]

            val first = source.fetchFeed(servers)
            val body = assertIs<ChargerFeedResponse.Body>(assertIs<SourceAnswer.Answered<ChargerFeedResponse>>(first).value)
            assertEquals("\"v1\"", body.etag)
            assertTrue(body.bytes.contentEquals(gz))

            val second = source.fetchFeed(servers, etag = body.etag)
            val notMod = assertIs<ChargerFeedResponse.NotModified>(assertIs<SourceAnswer.Answered<ChargerFeedResponse>>(second).value)
            assertEquals("\"v2\"", notMod.etag)
            assertEquals(listOf(null, "\"v1\""), seenIfNoneMatch)

            val third = source.fetchFeed(servers)
            assertEquals(SourceAnswer.Unreachable, third)
            assertEquals(3, call)
            // Retry-After cooldown skips the rate-limited server on immediate subsequent calls.
            val fourth = source.fetchFeed(servers)
            assertEquals(SourceAnswer.Unreachable, fourth)
            assertEquals(3, call)
        }

    @Test
    fun invalidJsonFailsOpenChargerFeedParseCleanly() {
        assertFailsWith<IOException> {
            openChargerFeedSource(gzip("not json")).use { parseNdwChargerGeoJsonStream(it, fetchedAtMs = 1L) }
        }
    }
}
