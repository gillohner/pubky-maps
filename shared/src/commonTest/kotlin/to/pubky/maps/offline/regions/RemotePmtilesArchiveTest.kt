package to.pubky.maps.offline.regions

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import okio.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RemotePmtilesArchiveTest {
    @Test
    fun readsSmallRootDirectoryInSingleInitialRangeAndCachesDecodedTiles() =
        runTest {
            val z10a = Zxy(10, 537, 360)
            val z10b = Zxy(10, 537, 361)
            val raw =
                pmtilesOf(
                    mapOf(
                        z10a to "tile-a".encodeToByteArray(),
                        z10b to "tile-b".encodeToByteArray(),
                    ),
                )
            val reads = mutableListOf<Pair<Long, Int>>()
            val archive =
                RemotePmtilesArchive(
                    size = raw.size.toLong(),
                    readRange = { offset, length ->
                        reads += offset to length
                        val end = (offset + length).toInt().coerceAtMost(raw.size)
                        raw.copyOfRange(offset.toInt(), end)
                    },
                    gunzip = { bytes, _ -> bytes },
                )

            assertContentEquals("tile-a".encodeToByteArray(), archive.tile(z10a.z, z10a.x, z10a.y))
            // Header + root + data both live inside the first 16 KB read.
            assertEquals(2, reads.size)
            assertEquals(0L to raw.size, reads.first())

            // Second tile in the same root reads only tile bytes (root directory cached).
            assertContentEquals("tile-b".encodeToByteArray(), archive.tile(z10b.z, z10b.x, z10b.y))
            assertEquals(3, reads.size)

            // Repeat tile hits 64-tile LRU cache with zero extra reads.
            assertContentEquals("tile-a".encodeToByteArray(), archive.tile(z10a.z, z10a.x, z10a.y))
            assertEquals(3, reads.size)

            // Missing zoom or missing tile returns null cleanly.
            assertNull(archive.tile(10, 1, 1))
            assertNull(archive.tile(3, 1, 1))
        }

    @Test
    fun fetchesAndCachesLeafDirectoriesAndUnpacksGzipData() =
        runTest {
            val tiles =
                (0 until 6).associate { idx ->
                    Zxy(10, 500 + idx, 360) to "leaf-$idx".encodeToByteArray()
                }
            val gzipMagic = byteArrayOf(0x1f.toByte(), 0x8b.toByte())
            val raw =
                pmtilesOf(
                    tiles = tiles,
                    compression = PmtilesHeader.COMPRESSION_GZIP,
                    pack = { bytes -> gzipMagic + bytes },
                    leafEntries = 2,
                )
            val reads = mutableListOf<Pair<Long, Int>>()
            val unpacked = mutableListOf<Int>()
            val archive =
                RemotePmtilesArchive(
                    size = raw.size.toLong(),
                    readRange = { offset, length ->
                        reads += offset to length
                        val end = (offset + length).toInt().coerceAtMost(raw.size)
                        raw.copyOfRange(offset.toInt(), end)
                    },
                    gunzip = { bytes, _ ->
                        unpacked += bytes.size
                        bytes.copyOfRange(gzipMagic.size, bytes.size)
                    },
                )

            assertContentEquals("leaf-4".encodeToByteArray(), archive.tile(10, 504, 360))
            assertTrue(unpacked.isNotEmpty())
            val readsBeforeCacheHit = reads.size
            // Second entry in the exact same leaf directory hits LeafCache (only reads tile data, not the leaf again).
            assertContentEquals("leaf-5".encodeToByteArray(), archive.tile(10, 505, 360))
            assertEquals(readsBeforeCacheHit + 1, reads.size)
        }

    @Test
    fun rejectsCorruptHeaderBytes() =
        runTest {
            val corrupt = ByteArray(PmtilesArchive.HEADER_LENGTH) { 0x42 }
            val archive =
                RemotePmtilesArchive(
                    size = corrupt.size.toLong(),
                    readRange = { _, _ -> corrupt },
                    gunzip = { bytes, _ -> bytes },
                )
            assertFailsWith<PmtilesFormatException> {
                archive.tile(10, 537, 360)
            }
        }

    @Test
    fun httpRegionRangeFetchVerifiesContentRangeAndFailsOverFromBadMirror() =
        runTest {
            val payload = ByteArray(200) { (it and 0xff).toByte() }
            val file =
                RegionFile(
                    url = "https://origin.example/2026-12-26/ch.transit.pmtiles",
                    size = payload.size.toLong(),
                    sha256 = "a".repeat(64),
                )
            val requests = mutableListOf<Pair<String, String?>>()
            val client =
                HttpClient(MockEngine) {
                    engine {
                        addHandler { req ->
                            val url = req.url.toString()
                            val rangeHeader = req.headers[HttpHeaders.Range]
                            requests += url to rangeHeader
                            assertEquals("identity", req.headers[HttpHeaders.AcceptEncoding])
                            when {
                                url.startsWith("https://bad-mirror.example/") -> {
                                    // Wrong total size in Content-Range forces failover and rejects bad mirror.
                                    respond(
                                        content = payload.copyOfRange(0, 10),
                                        status = HttpStatusCode.PartialContent,
                                        headers = headersOf(HttpHeaders.ContentRange, "bytes 0-9/999"),
                                    )
                                }

                                url.startsWith("https://origin.example/") -> {
                                    val bounds = rangeHeader!!.removePrefix("bytes=").split('-').map { it.toInt() }
                                    val slice = payload.copyOfRange(bounds[0], bounds[1] + 1)
                                    respond(
                                        content = slice,
                                        status = HttpStatusCode.PartialContent,
                                        headers =
                                            headersOf(
                                                HttpHeaders.ContentRange,
                                                "bytes ${bounds[0]}-${bounds[1]}/${payload.size}",
                                            ),
                                    )
                                }

                                else -> {
                                    respond(content = "", status = HttpStatusCode.NotFound)
                                }
                            }
                        }
                    }
                }
            val fetcher = HttpRegionRangeFetch { client }
            val first = fetcher.readRange(file, mirrors = listOf("https://bad-mirror.example/"), offset = 0, length = 10)
            assertContentEquals(payload.copyOfRange(0, 10), first)
            assertEquals("https://bad-mirror.example/ch.transit.pmtiles", requests[0].first)
            assertEquals("bytes=0-9", requests[0].second)
            assertEquals("https://origin.example/2026-12-26/ch.transit.pmtiles", requests[1].first)

            // Subsequent call remembers origin as preferred and skips the rejected bad mirror completely.
            val second = fetcher.readRange(file, mirrors = listOf("https://bad-mirror.example/"), offset = 20, length = 15)
            assertContentEquals(payload.copyOfRange(20, 35), second)
            assertEquals(3, requests.size)
            assertEquals("https://origin.example/2026-12-26/ch.transit.pmtiles", requests[2].first)
            assertEquals("bytes=20-34", requests[2].second)
        }

    @Test
    fun httpRegionRangeFetchAcceptsExact200ForSmallFileAndThrowsOnServerErrors() =
        runTest {
            val payload = "pmtiles-small".encodeToByteArray()
            val file =
                RegionFile(
                    url = "https://origin.example/li.transit.pmtiles",
                    size = payload.size.toLong(),
                    sha256 = "b".repeat(64),
                )
            var failWith503 = false
            val client =
                HttpClient(MockEngine) {
                    engine {
                        addHandler {
                            if (failWith503) {
                                respond(content = "", status = HttpStatusCode.ServiceUnavailable)
                            } else {
                                respond(
                                    content = payload,
                                    status = HttpStatusCode.OK,
                                    headers = headersOf(HttpHeaders.ContentLength, payload.size.toString()),
                                )
                            }
                        }
                    }
                }
            val fetcher = HttpRegionRangeFetch { client }
            assertContentEquals(payload, fetcher.readRange(file, mirrors = emptyList(), offset = 0, length = payload.size))

            failWith503 = true
            assertFailsWith<IOException> {
                fetcher.readRange(file, mirrors = emptyList(), offset = 0, length = payload.size)
            }
        }

    @Test
    fun httpRegionRangeFetchDemotesMirrorOnETagMismatchAndOnRejectLastMirror() =
        runTest {
            val payload = ByteArray(200) { (it and 0xff).toByte() }
            val file =
                RegionFile(
                    url = "https://origin.example/2026-12-26/ch.transit.pmtiles",
                    size = payload.size.toLong(),
                    sha256 = "c".repeat(64),
                )
            var mirrorEtag = "\"v1\""
            val requests = mutableListOf<String>()
            val client =
                HttpClient(MockEngine) {
                    engine {
                        addHandler { req ->
                            val url = req.url.toString()
                            requests += url
                            val bounds =
                                req.headers[HttpHeaders.Range]!!
                                    .removePrefix("bytes=")
                                    .split('-')
                                    .map { it.toInt() }
                            val slice = payload.copyOfRange(bounds[0], bounds[1] + 1)
                            val etag = if (url.startsWith("https://mirror.example/")) mirrorEtag else "\"origin\""
                            respond(
                                content = slice,
                                status = HttpStatusCode.PartialContent,
                                headers =
                                    headersOf(
                                        HttpHeaders.ContentRange to listOf("bytes ${bounds[0]}-${bounds[1]}/${payload.size}"),
                                        HttpHeaders.ETag to listOf(etag),
                                    ),
                            )
                        }
                    }
                }
            val fetcher = HttpRegionRangeFetch { client }
            assertContentEquals(payload.copyOfRange(0, 10), fetcher.readRange(file, listOf("https://mirror.example/"), 0, 10))
            assertEquals("https://mirror.example/ch.transit.pmtiles", requests.last())

            // Mirror changes ETag mid-stream -> rejected and immediately fails over to origin.
            mirrorEtag = "\"v2\""
            assertContentEquals(payload.copyOfRange(10, 20), fetcher.readRange(file, listOf("https://mirror.example/"), 10, 10))
            assertEquals("https://origin.example/2026-12-26/ch.transit.pmtiles", requests.last())

            // Clearing failures lets the mirror back in, and rejectMirror(file, badUrl) demotes only the bad mirror.
            fetcher.clearFailures()
            val (_, mirrorUrl) = fetcher.readRangeWithSource(file, listOf("https://mirror.example/"), 20, 10)
            assertEquals("https://mirror.example/ch.transit.pmtiles", mirrorUrl)
            fetcher.rejectMirror(file, mirrorUrl)
            val (slice, fallbackUrl) = fetcher.readRangeWithSource(file, listOf("https://mirror.example/"), 30, 10)
            assertContentEquals(payload.copyOfRange(30, 40), slice)
            assertEquals("https://origin.example/2026-12-26/ch.transit.pmtiles", fallbackUrl)
        }
}
