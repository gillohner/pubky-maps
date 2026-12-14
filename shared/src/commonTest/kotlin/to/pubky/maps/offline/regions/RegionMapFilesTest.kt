package to.pubky.maps.offline.regions

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import okio.Path
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.offline.LocalMapFile
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class RegionMapFilesTest {
    private val fileSystem = FakeFileSystem()
    private val folder = "/app/regions".toPath()

    // Vaduz at zoom 14, and the tile one to the east, which both Liechtenstein's and Switzerland's packs hold.
    private val vaduz = Zxy(14, 8625, 5753)
    private val border = Zxy(14, 8626, 5753)

    private fun pack(
        id: String,
        tiles: Map<Zxy, String>,
        west: Double,
        south: Double,
        east: Double,
        north: Double,
        schema: String = "openmaptiles@3.16.0",
    ): RegionPack {
        val name = "$id.openmaptiles.pmtiles"
        fileSystem.createDirectories(folder)
        fileSystem.write(folder / name) { write(pmtilesOf(tiles.mapValues { it.value.encodeToByteArray() })) }
        return RegionPack(
            id,
            id,
            emptyList(),
            west,
            south,
            east,
            north,
            listOf(PackFile("tiles", name, "https://x/$name", 1, "0".repeat(64))),
            1,
            schema = schema,
        )
    }

    private val liechtenstein = pack("liechtenstein", mapOf(vaduz to "li vaduz", border to "li border"), 9.47, 47.04, 9.64, 47.28)
    private val switzerland = pack("switzerland", mapOf(border to "ch border", Zxy(14, 8600, 5760) to "ch"), 5.95, 45.81, 10.49, 47.81)
    private val phone = MutableStateFlow(RegionsState(loaded = true, installed = listOf(switzerland, liechtenstein)))
    private val opened = mutableListOf<Path>()

    private val files =
        RegionMapFiles(
            phone = phone,
            pathOf = { _, file -> folder / file.name },
            asset = { path ->
                if (path == "fonts/Noto Sans Regular/0-255.pbf" ||
                    path == "style/liberty.json"
                ) {
                    path.encodeToByteArray()
                } else {
                    null
                }
            },
            open = { path ->
                opened += path
                PmtilesArchive.open(fileSystem, path) { bytes, _ -> bytes }
            },
        )

    private suspend fun text(url: String): String? = (files.read(REGIONS_ORIGIN + url) as? LocalMapFile.Bytes)?.bytes?.decodeToString()

    @Test
    fun holdsOnlyItsOwnAddressWithoutTouchingTheDisk() {
        assertTrue(files.holds(REGIONS_ORIGIN + "tiles/14/8625/5753"))
        assertFalse(files.holds("https://tiles.openfreemap.org/planet/14/8625/5753.pbf"))
        assertTrue(opened.isEmpty())
    }

    @Test
    fun answersATileFromTheRegionThatHoldsItsCentre() =
        runTest {
            assertEquals("li vaduz", text("tiles/14/8625/5753"))
            // At the border both packs hold the tile; the smaller box that holds its centre answers.
            assertEquals("li border", text("tiles/14/8626/5753"))
            assertEquals("ch", text("tiles/14/8600/5760"))
            // No pack holds it: empty, not missing, so the map draws nothing there and reports no error.
            assertEquals(LocalMapFile.Empty, files.read(REGIONS_ORIGIN + "tiles/14/1/1"))
        }

    @Test
    fun aPackInAnotherSchemaIsNotDrawn() =
        runTest {
            val shortbread = pack("vaduz-shortbread", mapOf(vaduz to "shortbread"), 9.5, 47.1, 9.6, 47.2, schema = "shortbread@1.1")
            phone.value = RegionsState(loaded = true, installed = listOf(shortbread))
            assertEquals(LocalMapFile.Empty, files.read(REGIONS_ORIGIN + "tiles/14/8625/5753"))
        }

    @Test
    fun answersTheWorldPackForTheLowZooms() =
        runTest {
            val world = pack("~world", mapOf(Zxy(2, 2, 1) to "world"), -180.0, -90.0, 180.0, 90.0, schema = "shortbread@1.1")
            phone.value = phone.value.copy(world = world)
            assertEquals("world", text("world/2/2/1"))
            assertEquals(LocalMapFile.Empty, files.read(REGIONS_ORIGIN + "world/3/2/1"))
        }

    @Test
    fun opensAPackOnceAndAgainAfterItChanged() =
        runTest {
            text("tiles/14/8625/5753")
            text("tiles/14/8625/5753")
            assertEquals(1, opened.count { it.name == "liechtenstein.openmaptiles.pmtiles" })
            // Deleted: its file is closed; updated: the new file is opened.
            phone.value = RegionsState(loaded = true, installed = listOf(switzerland))
            assertEquals(LocalMapFile.Empty, files.read(REGIONS_ORIGIN + "tiles/14/8625/5753"))
        }

    @Test
    fun answersTheStyleAndItsFilesFromTheAppAndAnUnbundledGlyphRangeEmpty() =
        runTest {
            assertEquals("style/liberty.json", text("style/liberty.json"))
            assertEquals("fonts/Noto Sans Regular/0-255.pbf", text("fonts/Noto%20Sans%20Regular/0-255.pbf"))
            // Chinese is not bundled: the labels in it are left out, the others draw.
            assertEquals(LocalMapFile.Empty, files.read(REGIONS_ORIGIN + "fonts/Noto%20Sans%20Regular/19968-20223.pbf"))
            assertEquals(LocalMapFile.Missing, files.read(REGIONS_ORIGIN + "style/other.json"))
            assertEquals(LocalMapFile.Missing, files.read(REGIONS_ORIGIN + "style/../../secrets"))
        }

    @Test
    fun theStylesEntryIsCreditedAndOnThePhone() {
        val light = regionsStyle(dark = false)
        assertEquals(REGIONS_ORIGIN + "style/liberty.json", light.url)
        assertEquals(REGIONS_ORIGIN + "style/dark.json", regionsStyle(dark = true).url)
        assertEquals(ServerDefaults.regionsAttribution, light.attribution)
    }

    @Test
    fun aBorderTileBelongsToTheRegionWhosePolygonHoldsItsCentre() {
        // Liechtenstein's box holds the border tile's centre, but its polygon does not: Switzerland's does.
        val shapes =
            RegionBoundaries.parse(
                """{"type":"FeatureCollection","features":[
                {"type":"Feature","id":"liechtenstein","geometry":{"type":"Polygon","coordinates":[[[9.47,47.04],[9.50,47.04],[9.50,47.28],[9.47,47.28],[9.47,47.04]]]}},
                {"type":"Feature","id":"switzerland","geometry":{"type":"Polygon","coordinates":[[[5.95,45.81],[10.49,45.81],[10.49,47.81],[5.95,47.81],[5.95,45.81]]]}}
                ]}""",
            )
        assertEquals(
            listOf(
                "switzerland",
                "liechtenstein",
            ),
            packsFor(listOf(switzerland, liechtenstein), border.z, border.x, border.y, shapes).map {
                it.id
            },
        )
    }

    @Test
    fun ordersTheCandidatePacks() {
        assertEquals(
            listOf(
                "liechtenstein",
                "switzerland",
            ),
            packsFor(listOf(switzerland, liechtenstein), border.z, border.x, border.y).map {
                it.id
            },
        )
        assertEquals(listOf("switzerland"), packsFor(listOf(switzerland, liechtenstein), 14, 8600, 5760).map { it.id })
        assertTrue(packsFor(listOf(switzerland, liechtenstein), 14, 1, 1).isEmpty())
    }
}
