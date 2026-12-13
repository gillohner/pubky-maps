package to.pubky.maps.android

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import to.pubky.maps.offline.LocalMapFile
import java.io.File

/** The debug build's answers for the region-pack emulator test, from a folder as the test pushes it. */
@RunWith(RobolectricTestRunner::class)
class RegionPackProbeTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val tile = "the world".toByteArray()

    private fun probe(): RegionPackProbe {
        val directory = folder.newFolder("files", "region-probe")
        File(directory, "style").mkdirs()
        File(directory, "style/provider.json").writeText("""{"version":8}""")
        File(directory, "sprites").mkdirs()
        File(directory, "sprites/base@2x.png").writeBytes(byteArrayOf(1, 2, 3))
        File(directory, "world.pmtiles").writeBytes(packOfTheWorldTile(tile))
        File(directory, "broken.pmtiles").writeText("not a pack")
        File(directory.parentFile, "secret.txt").writeText("outside the folder")
        return RegionPackProbe { directory }
    }

    private fun RegionPackProbe.at(path: String): LocalMapFile = runBlocking { read(REGION_PROBE_ORIGIN + path) }

    @Test
    fun holdsOnlyItsOwnAddress() {
        val probe = probe()
        assertTrue(probe.holds("https://region-probe.invalid/style/provider.json"))
        assertFalse(probe.holds("https://tiles.versatiles.org/tiles/osm-vector/0/0/0"))
        assertFalse(probe.holds("https://region-probe.invalid.example.org/style/provider.json"))
    }

    @Test
    fun answersAStyleAndASpriteFromTheirFiles() {
        val probe = probe()
        assertEquals("""{"version":8}""", (probe.at("style/provider.json") as LocalMapFile.Bytes).bytes.decodeToString())
        assertArrayEquals(byteArrayOf(1, 2, 3), (probe.at("sprites/base@2x.png?v=2") as LocalMapFile.Bytes).bytes)
        assertEquals(LocalMapFile.Missing, probe.at("glyphs/noto_sans_regular/0-255.pbf"))
        // A folder is no file.
        assertEquals(LocalMapFile.Missing, probe.at("style"))
    }

    @Test
    fun nothingOutsideTheFolderIsRead() {
        val probe = probe()
        assertEquals(LocalMapFile.Missing, probe.at("../secret.txt"))
        assertEquals(LocalMapFile.Missing, probe.at("style/../../secret.txt"))
        assertEquals(LocalMapFile.Missing, probe.at("style/%2e%2e/%2e%2e/secret.txt"))
        assertEquals(LocalMapFile.Missing, probe.at("style\\..\\..\\secret.txt"))
        assertEquals(LocalMapFile.Missing, probe.at(""))
    }

    @Test
    fun answersATileFromItsPack() {
        val probe = probe()
        assertArrayEquals(tile, (probe.at("tiles/world/0/0/0") as LocalMapFile.Bytes).bytes)
        // A tile the pack does not hold draws nothing; a pack that is not there or not a pack answers no tile.
        assertEquals(LocalMapFile.Empty, probe.at("tiles/world/1/0/0"))
        assertEquals(LocalMapFile.Missing, probe.at("tiles/switzerland/0/0/0"))
        assertEquals(LocalMapFile.Missing, probe.at("tiles/broken/0/0/0"))
        // Not a tile's address: read as a file, which is not there.
        assertEquals(LocalMapFile.Missing, probe.at("tiles/world/0/0"))
    }

    /** A PMTiles file of one tile, 0/0/0, stored without compression. */
    private fun packOfTheWorldTile(bytes: ByteArray): ByteArray {
        // One entry: tile id 0, a run of 1, its length, at offset 0 (stored plus one).
        val root = byteArrayOf(1, 0, 1, bytes.size.toByte(), 1)
        val header = ByteArray(127)
        "PMTiles".toByteArray().copyInto(header)
        header[7] = 3
        var at = 127L
        for ((field, length) in listOf(8 to root.size, 24 to 0, 40 to 0, 56 to bytes.size)) {
            for (i in 0 until 8) {
                header[field + i] = (at ushr (8 * i)).toByte()
                header[field + 8 + i] = (length.toLong() ushr (8 * i)).toByte()
            }
            at += length
        }
        header[72] = 1
        header[96] = 1
        // Directories and tiles without compression, vector tiles, zoom 0 only.
        header[97] = 1
        header[98] = 1
        header[99] = 1
        return header + root + bytes
    }
}
