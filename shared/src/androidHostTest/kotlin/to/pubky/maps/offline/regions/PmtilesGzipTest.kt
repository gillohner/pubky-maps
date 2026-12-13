package to.pubky.maps.offline.regions

import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import to.pubky.maps.offline.inflateZlibOrGzip
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** A pack as the pipeline writes it, gzip for directories and tiles, read with the phone's own gunzip. */
class PmtilesGzipTest {
    private fun gzip(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()

    @Test
    fun readsAGzipPackWithLeafDirectories() {
        // 32 x 32 tiles of zoom 14 around Vaduz and the tiles above them, 50 entries to a leaf directory.
        val tiles =
            (0 until 32)
                .flatMap { dx -> (0 until 32).map { dy -> Zxy(14, 8610 + dx, 5740 + dy) } }
                .flatMap { tile -> (0..14).map { z -> Zxy(z, tile.x shr (14 - z), tile.y shr (14 - z)) } }
                .distinct()
                .associateWith { "tile ${it.z}/${it.x}/${it.y} ".repeat(40).encodeToByteArray() }
        val fileSystem = FakeFileSystem()
        val path = "/regions/liechtenstein.pmtiles".toPath()
        fileSystem.createDirectories(path.parent!!)
        fileSystem.write(path) {
            write(
                pmtilesOf(
                    tiles,
                    PmtilesHeader.COMPRESSION_GZIP,
                    ::gzip,
                    leafEntries = 50,
                    metadata = """{"tile_schema":"shortbread@1.1"}""",
                ),
            )
        }
        PmtilesArchive.open(fileSystem, path, ::inflateZlibOrGzip).use { archive ->
            for ((place, bytes) in tiles) assertContentEquals(bytes, archive.tile(place.z, place.x, place.y))
            assertNull(archive.tile(14, 8609, 5740))
            assertNull(archive.tile(14, 8642, 5771))
            assertEquals("""{"tile_schema":"shortbread@1.1"}""", archive.metadata())
            assertEquals(tiles.size.toLong(), archive.header.addressedTiles)
        }
        fileSystem.checkNoOpenFiles()
    }

    @Test
    fun manyThreadsReadTheSamePackAtOnce() {
        // 64 x 64 tiles, 20 entries to a leaf directory: far more leaves than the reader keeps.
        val tiles =
            (0 until 64)
                .flatMap { dx -> (0 until 64).map { dy -> Zxy(14, 8600 + dx, 5720 + dy) } }
                .associateWith { "tile ${it.x}/${it.y} ".repeat(30).encodeToByteArray() }
        val fileSystem = FakeFileSystem()
        val path = "/regions/block.pmtiles".toPath()
        fileSystem.createDirectories(path.parent!!)
        fileSystem.write(path) { write(pmtilesOf(tiles, PmtilesHeader.COMPRESSION_GZIP, ::gzip, leafEntries = 20)) }
        val wrong = AtomicInteger()
        PmtilesArchive.open(fileSystem, path, ::inflateZlibOrGzip).use { archive ->
            val places = tiles.keys.toList()
            val threads =
                (0 until 8).map { thread ->
                    thread(start = true) {
                        val random = Random(thread)
                        repeat(4000) {
                            val place = places[random.nextInt(places.size)]
                            if (!archive.tile(place.z, place.x, place.y).contentEquals(tiles[place])) wrong.incrementAndGet()
                        }
                    }
                }
            threads.forEach { it.join() }
        }
        assertEquals(0, wrong.get())
        fileSystem.checkNoOpenFiles()
    }

    @Test
    fun unpackingStopsAtTheLimit() {
        val megabyte = gzip(ByteArray(1 shl 20))
        assertEquals(1 shl 20, inflateZlibOrGzip(megabyte, 1 shl 20).size)
        assertFailsWith<IOException> { inflateZlibOrGzip(megabyte, (1 shl 20) - 1) }
        // In a pack: a tile that unpacks past the reader's limit fails, and the next tile still reads.
        val bomb = Zxy(1, 0, 0)
        val fine = Zxy(1, 1, 1)
        val marker = "65 MB of zeros".encodeToByteArray()
        val file =
            pmtilesOf(
                mapOf(bomb to marker, fine to "fine".encodeToByteArray()),
                PmtilesHeader.COMPRESSION_GZIP,
                pack = { if (it.contentEquals(marker)) gzip(ByteArray(65 shl 20)) else gzip(it) },
            )
        val fileSystem = FakeFileSystem()
        val path = "/regions/bomb.pmtiles".toPath()
        fileSystem.createDirectories(path.parent!!)
        fileSystem.write(path) { write(file) }
        PmtilesArchive.open(fileSystem, path, ::inflateZlibOrGzip).use { archive ->
            assertFailsWith<PmtilesFormatException> { archive.tile(bomb.z, bomb.x, bomb.y) }
            assertContentEquals("fine".encodeToByteArray(), archive.tile(fine.z, fine.x, fine.y))
        }
        fileSystem.checkNoOpenFiles()
    }
}
