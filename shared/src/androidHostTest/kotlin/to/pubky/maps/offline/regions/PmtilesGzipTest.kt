package to.pubky.maps.offline.regions

import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import to.pubky.maps.offline.inflateZlibOrGzip
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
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
}
