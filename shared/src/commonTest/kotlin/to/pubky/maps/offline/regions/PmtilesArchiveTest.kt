package to.pubky.maps.offline.regions

import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PmtilesArchiveTest {
    private val fileSystem = FakeFileSystem()
    private val path = "/data/files/regions/liechtenstein.pmtiles".toPath()

    /** Stands in for gzip, which common tests have none of: gzip's two first bytes, then the bytes turned round. */
    private val pack: (ByteArray) -> ByteArray = { byteArrayOf(0x1f, 0x8b.toByte()) + it.reversedArray() }
    private val unpacked = ArrayList<Int>()
    private val limits = ArrayList<Int>()
    private val unpack: (ByteArray, Int) -> ByteArray = { bytes, limit ->
        unpacked += bytes.size
        limits += limit
        bytes.copyOfRange(2, bytes.size).reversedArray()
    }

    private val vaduz = Zxy(14, 8625, 5753)

    /** The tiles over Vaduz from the whole world down to zoom 14, each with bytes of its own. */
    private val pyramid = (0..14).associate { z -> Zxy(z, vaduz.x shr (14 - z), vaduz.y shr (14 - z)) to "tile $z".encodeToByteArray() }

    @AfterTest
    fun noFileLeftOpen() {
        fileSystem.checkNoOpenFiles()
    }

    private fun open(
        bytes: ByteArray,
        gunzip: (ByteArray, Int) -> ByteArray = unpack,
    ): PmtilesArchive {
        fileSystem.createDirectories(path.parent!!)
        fileSystem.write(path) { write(bytes) }
        return PmtilesArchive.open(fileSystem, path, gunzip)
    }

    @Test
    fun tileIdsCountTheLowerZoomsThenFollowTheHilbertCurve() {
        assertEquals(0L, PmtilesArchive.tileId(0, 0, 0))
        // Zoom 1 starts after zoom 0's one tile and walks top left, bottom left, bottom right, top right.
        assertEquals(1L, PmtilesArchive.tileId(1, 0, 0))
        assertEquals(2L, PmtilesArchive.tileId(1, 0, 1))
        assertEquals(3L, PmtilesArchive.tileId(1, 1, 1))
        assertEquals(4L, PmtilesArchive.tileId(1, 1, 0))
        assertEquals(5L, PmtilesArchive.tileId(2, 0, 0))
        // The PMTiles specification's own example.
        assertEquals(19_078_479L, PmtilesArchive.tileId(12, 3423, 1763))
        // Vaduz' tile, as a pack of Liechtenstein cut with go-pmtiles holds it.
        assertEquals(VADUZ_TILE_ID, PmtilesArchive.tileId(vaduz.z, vaduz.x, vaduz.y))
    }

    @Test
    fun tileIdsOfOneZoomAreAllDifferentAndFillItsRange() {
        val ids = (0 until 8).flatMap { x -> (0 until 8).map { y -> PmtilesArchive.tileId(3, x, y)!! } }
        // Zoom 3 comes after 1 + 4 + 16 tiles and has 64.
        assertEquals((21L until 85L).toList(), ids.sorted())
    }

    @Test
    fun noTileIdOutsideTheGridOrTheZooms() {
        assertNull(PmtilesArchive.tileId(-1, 0, 0))
        assertNull(PmtilesArchive.tileId(27, 0, 0))
        assertNull(PmtilesArchive.tileId(2, 4, 0))
        assertNull(PmtilesArchive.tileId(2, 0, -1))
        assertEquals((((1L shl 52) - 1) / 3), PmtilesArchive.tileId(26, 0, 0))
    }

    @Test
    fun readsEachTileOfThePack() {
        open(pmtilesOf(pyramid)).use { archive ->
            for ((place, bytes) in pyramid) assertContentEquals(bytes, archive.tile(place.z, place.x, place.y))
            assertEquals(0, archive.header.minZoom)
            assertEquals(14, archive.header.maxZoom)
            assertEquals(15L, archive.header.addressedTiles)
            assertEquals(9.4711, archive.header.west)
            assertEquals(47.2713, archive.header.north)
        }
    }

    @Test
    fun aTileThePackDoesNotHoldIsNull() {
        open(pmtilesOf(pyramid)).use { archive ->
            // Beside Vaduz, before the first tile of zoom 14, a zoom below and above the pack's, outside the grid.
            assertNull(archive.tile(14, vaduz.x + 1, vaduz.y))
            assertNull(archive.tile(14, 0, 0))
            assertNull(archive.tile(15, vaduz.x * 2, vaduz.y * 2))
            assertNull(archive.tile(14, 1 shl 14, 0))
        }
        open(pmtilesOf(pyramid.filterKeys { it.z >= 5 })).use { archive ->
            assertNull(archive.tile(4, vaduz.x shr 10, vaduz.y shr 10))
            assertNull(archive.tile(0, 0, 0))
        }
    }

    @Test
    fun readsThroughLeafDirectories() {
        // A block of 16 x 16 tiles at zoom 14, four entries to a leaf directory.
        val block =
            (0 until 16)
                .flatMap { dx -> (0 until 16).map { dy -> Zxy(14, vaduz.x + dx, vaduz.y + dy) } }
                .associateWith { "tile ${it.x} ${it.y}".encodeToByteArray() }
        open(pmtilesOf(block, leafEntries = 4)).use { archive ->
            for ((place, bytes) in block) assertContentEquals(bytes, archive.tile(place.z, place.x, place.y))
            assertNull(archive.tile(14, vaduz.x - 1, vaduz.y))
            assertNull(archive.tile(14, vaduz.x + 16, vaduz.y + 16))
        }
    }

    @Test
    fun tilesInARowWithTheSameBytesAreOneEntry() {
        val sea = "sea".encodeToByteArray()
        // Tiles 1 to 4 of zoom 1 are one run; the land tile after the gap is its own entry.
        val tiles =
            mapOf(
                Zxy(1, 0, 0) to sea,
                Zxy(1, 0, 1) to sea,
                Zxy(1, 1, 1) to sea,
                Zxy(2, 0, 1) to "land".encodeToByteArray(),
                Zxy(2, 1, 1) to sea,
            )
        val file = pmtilesOf(tiles)
        // The sea's three bytes are stored once.
        assertEquals(PmtilesArchive.HEADER_LENGTH + "sealand".length, file.size - directoryAndMetadataBytes(file))
        open(file).use { archive ->
            for ((place, bytes) in tiles) assertContentEquals(bytes, archive.tile(place.z, place.x, place.y))
            // Right after the run of three.
            assertNull(archive.tile(1, 1, 0))
            assertNull(archive.tile(2, 0, 0))
        }
    }

    @Test
    fun aGzipPackUnpacksItsDirectoriesAndTiles() {
        val file = pmtilesOf(pyramid, PmtilesHeader.COMPRESSION_GZIP, pack, leafEntries = 4, metadata = """{"name":"Liechtenstein"}""")
        open(file).use { archive ->
            // The root directory, read as the pack opens.
            assertEquals(1, unpacked.size)
            assertContentEquals("tile 14".encodeToByteArray(), archive.tile(vaduz.z, vaduz.x, vaduz.y))
            // Its leaf directory and the tile.
            assertEquals(3, unpacked.size)
            // The neighbour is not in the same leaf's entries: nothing more is unpacked, the leaf is kept.
            assertNull(archive.tile(vaduz.z, vaduz.x + 1, vaduz.y))
            assertContentEquals("tile 13".encodeToByteArray(), archive.tile(13, vaduz.x shr 1, vaduz.y shr 1))
            assertEquals(4, unpacked.size)
            assertEquals("""{"name":"Liechtenstein"}""", archive.metadata())
            // Each part is unpacked with a limit, the same one: 64 MB.
            assertEquals(listOf(64 shl 20), limits.distinct())
        }
    }

    @Test
    fun aPartThatUnpacksPastItsLimitFailsTheTile() {
        val file = pmtilesOf(pyramid, PmtilesHeader.COMPRESSION_GZIP, pack)
        // A gunzip that keeps to no limit: the reader still refuses what is over it.
        var calls = 0
        val archive = open(file, gunzip = { bytes, limit -> if (calls++ == 0) unpack(bytes, limit) else ByteArray(limit + 1) })
        archive.use { assertTrue(assertFailsWith<PmtilesFormatException> { it.tile(0, 0, 0) }.message!!.contains("more than")) }
        // One that throws at its limit, as the phone's does.
        calls = 0
        open(file, gunzip = { bytes, limit -> if (calls++ == 0) unpack(bytes, limit) else throw IllegalStateException("too large") }).use {
            assertTrue(assertFailsWith<PmtilesFormatException> { it.tile(0, 0, 0) }.message!!.contains("could not be unpacked"))
        }
    }

    @Test
    fun aTileStoredUnpackedInAGzipPackIsGivenAsItIs() {
        val file = pmtilesOf(mapOf(Zxy(0, 0, 0) to "plain".encodeToByteArray()), PmtilesHeader.COMPRESSION_GZIP)
        // The header says gzip, the tile's bytes do not start as gzip does: MapLibre's reader gives
        // such a tile as it is, and so does this one. (The directories go through gunzip, here a no-op.)
        open(file, gunzip = { bytes, _ -> bytes }).use { assertContentEquals("plain".encodeToByteArray(), it.tile(0, 0, 0)) }
    }

    @Test
    fun refusesAFileThatIsNotAPack() {
        val file = pmtilesOf(pyramid)
        val notPmtiles = file.copyOf().also { it[0] = 'X'.code.toByte() }
        assertTrue(assertFailsWith<PmtilesFormatException> { open(notPmtiles) }.message!!.contains("not a PMTiles file"))
        val version2 = file.copyOf().also { it[7] = 2 }
        assertTrue(assertFailsWith<PmtilesFormatException> { open(version2) }.message!!.contains("version 2"))
        assertFailsWith<PmtilesFormatException> { open(file.copyOf(100)) }
        assertFailsWith<PmtilesFormatException> { open(ByteArray(0)) }
    }

    @Test
    fun refusesCompressionOtherThanGzip() {
        // 3 is brotli, which the planet file's tiles come in, and 4 zstd.
        for ((field, method) in listOf(97 to 3, 98 to 3, 98 to 4, 97 to 0)) {
            val file = pmtilesOf(pyramid).also { it[field] = method.toByte() }
            assertTrue(assertFailsWith<PmtilesFormatException> { open(file) }.message!!.contains("only gzip or none"))
        }
    }

    @Test
    fun aPackCutShortFailsInsteadOfGivingHalfATile() {
        val file = pmtilesOf(pyramid)
        // The root directory is whole, the last tiles' bytes are missing.
        open(file.copyOf(file.size - 4)).use { archive ->
            assertContentEquals("tile 0".encodeToByteArray(), archive.tile(0, 0, 0))
            assertFailsWith<PmtilesFormatException> { archive.tile(vaduz.z, vaduz.x, vaduz.y) }
        }
        // A root directory that ends in the middle.
        val shortRoot = file.copyOf().also { it.long(16, 3) }
        assertFailsWith<PmtilesFormatException> { open(shortRoot) }
    }

    @Test
    fun aDirectoryThatNamesItselfFailsAtTheDeepestLevel() {
        // One leaf entry (run length 0) for every tile, and the leaf directories' part set to the root
        // directory's own bytes: each level reads the same directory again.
        val file = pmtilesOf(pyramid, leafEntries = 100)
        val looping =
            file.copyOf().also {
                it.long(40, PmtilesArchive.HEADER_LENGTH.toLong())
                it.long(48, rootLength(file))
            }
        // The root's one entry names offset 0 of that part with the leaf's length; give it the root's.
        val root = singleEntryDirectory(tileId = 0, length = rootLength(file).toInt())
        assertEquals(rootLength(file).toInt(), root.size)
        root.copyInto(looping, PmtilesArchive.HEADER_LENGTH)
        open(looping).use { archive ->
            assertTrue(assertFailsWith<PmtilesFormatException> { archive.tile(0, 0, 0) }.message!!.contains("nested deeper"))
        }
    }

    @Test
    fun aDamagedDirectoryIsRefused() {
        // More entries claimed than the directory has bytes for.
        assertFailsWith<PmtilesFormatException> { parseDirectory(byteArrayOf(0x7f, 1, 1, 1, 1)) }
        // A number that never ends.
        assertFailsWith<PmtilesFormatException> { parseDirectory(ByteArray(12) { 0x80.toByte() }) }
        // An entry of no bytes.
        assertFailsWith<PmtilesFormatException> { parseDirectory(byteArrayOf(1, 0, 1, 0, 1)) }
        // Two entries with the same tile id: the ids must rise, or the search goes wrong.
        assertFailsWith<PmtilesFormatException> { parseDirectory(byteArrayOf(2, 5, 0, 1, 1, 3, 3, 1, 0)) }
        // A step so large that the id would wrap round.
        val wrapping =
            byteArrayOf(2) + ByteArray(8) { 0xff.toByte() } + byteArrayOf(0x7f) + ByteArray(8) { 0xff.toByte() } +
                byteArrayOf(0x7f, 1, 1, 3, 3, 1, 0)
        assertFailsWith<PmtilesFormatException> { parseDirectory(wrapping) }
        assertEquals(0, parseDirectory(byteArrayOf(0)).tileIds.size)
    }

    @Test
    fun aDirectorysOffsetsAreStoredPlusOneAndZeroMeansRightAfterTheEntryBefore() {
        // Three entries: ids 7, 8, 12; one tile each; lengths 10, 20, 30; offsets stored as 1, 0, 101.
        val directory = parseDirectory(byteArrayOf(3, 7, 1, 4, 1, 1, 1, 10, 20, 30, 1, 0, 101))
        assertContentEquals(longArrayOf(7, 8, 12), directory.tileIds)
        // The first is at 0 (1 less than stored), the second right after it, the third at 100.
        assertContentEquals(longArrayOf(0, 10, 100), directory.offsets)
        assertContentEquals(intArrayOf(10, 20, 30), directory.lengths)
        // A first entry stored as 0 has no entry before it: 0 is not an offset plus one.
        assertFailsWith<PmtilesFormatException> { parseDirectory(byteArrayOf(1, 7, 1, 10, 0)) }
        assertEquals(1, directory.find(8))
        assertEquals(1, directory.find(11))
        assertEquals(-1, directory.find(6))
    }

    private fun rootLength(file: ByteArray): Long =
        (0 until 8).fold(0L) { value, i ->
            value or
                ((file[16 + i].toLong() and 0xff) shl (8 * i))
        }

    private fun directoryAndMetadataBytes(file: ByteArray): Int =
        listOf(16, 32, 48).sumOf { at ->
            (0 until 8).fold(0L) { value, i -> value or ((file[at + i].toLong() and 0xff) shl (8 * i)) }.toInt()
        }

    /** A directory of one leaf entry at offset 0 of [length] bytes. */
    private fun singleEntryDirectory(
        tileId: Int,
        length: Int,
    ): ByteArray = byteArrayOf(1, tileId.toByte(), 0, length.toByte(), 1)

    private companion object {
        const val VADUZ_TILE_ID = 317_531_581L
    }
}
