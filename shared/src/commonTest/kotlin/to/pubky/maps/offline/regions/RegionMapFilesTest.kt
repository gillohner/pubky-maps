package to.pubky.maps.offline.regions

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.offline.AreaBounds
import to.pubky.maps.offline.LocalMapFile
import to.pubky.maps.place.GeoBox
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

    @Test
    fun answersTransitFromLocalPackOfflineAndRespectsBoundaryOwnershipBeforeStreamingRemote() =
        runTest {
            val transitTile = Zxy(10, 537, 360) // Central Switzerland
            val borderTransitTile = Zxy(10, 539, 359) // East border near Liechtenstein
            val localPackName = "switzerland.transit.pmtiles"
            val remotePackName = "liechtenstein.transit.pmtiles"
            fileSystem.createDirectories(folder)
            fileSystem.write(folder / localPackName) {
                write(pmtilesOf(mapOf(transitTile to "local ch transit".encodeToByteArray())))
            }
            val remoteBytes = pmtilesOf(mapOf(borderTransitTile to "remote li transit".encodeToByteArray()))
            val chWithTransit =
                switzerland.copy(
                    files =
                        switzerland.files +
                            PackFile(RegionFileKind.Transit.key, localPackName, "https://x/$localPackName", 1, "0".repeat(64)),
                )
            val phoneFlow = MutableStateFlow(RegionsState(loaded = true, installed = listOf(chWithTransit)))
            val manifest =
                RegionManifest(
                    built = kotlin.time.Instant.parse("2026-12-26T00:00:00Z"),
                    schema = "openmaptiles@3.16.0",
                    mapData = null,
                    world = null,
                    boundaries = null,
                    regions =
                        listOf(
                            ManifestRegion(
                                id = "switzerland",
                                name = "Switzerland",
                                parent = null,
                                bounds = AreaBounds(5.95, 45.81, 10.49, 47.81),
                                files =
                                    mapOf(
                                        RegionFileKind.Transit to
                                            RegionFile(
                                                "https://cdn.example/$localPackName",
                                                1L,
                                                "0".repeat(64),
                                            ),
                                    ),
                            ),
                            ManifestRegion(
                                id = "liechtenstein",
                                name = "Liechtenstein",
                                parent = null,
                                bounds = AreaBounds(9.47, 47.04, 9.64, 47.28),
                                files =
                                    mapOf(
                                        RegionFileKind.Transit to
                                            RegionFile(
                                                "https://cdn.example/$remotePackName",
                                                remoteBytes.size.toLong(),
                                                "1".repeat(64),
                                            ),
                                    ),
                            ),
                        ),
                )
            val catalogFlow = MutableStateFlow(CatalogState(loaded = true, tree = RegionTree(manifest)))
            val shapes =
                RegionBoundaries.parse(
                    """{"type":"FeatureCollection","features":[
                    {"type":"Feature","id":"switzerland","geometry":{"type":"Polygon","coordinates":[[[5.95,45.81],[10.49,45.81],[10.49,47.81],[5.95,47.81],[5.95,45.81]]]}}
                    ]}""",
                )
            var online = false
            var failRemote = false
            val remoteCalls = mutableListOf<String>()
            val mapFiles =
                RegionMapFiles(
                    phone = phoneFlow,
                    pathOf = { _, file -> folder / file.name },
                    asset = { null },
                    open = { path -> PmtilesArchive.open(fileSystem, path) { bytes, _ -> bytes } },
                    boundaries = { shapes },
                    catalog = catalogFlow,
                    canFetchOnline = { online },
                    fetchRemoteRange = { file, offset, length ->
                        remoteCalls += file.name
                        if (failRemote) throw IOException("range down")
                        remoteBytes.copyOfRange(offset.toInt(), (offset + length).toInt().coerceAtMost(remoteBytes.size))
                    },
                )

            assertTrue(mapFiles.holds(REGIONS_ORIGIN + "transit/10/537/360"))
            // Offline: serves local Switzerland pack; border tile outside Liechtenstein pack stays Empty with zero network.
            assertEquals(
                "local ch transit",
                (mapFiles.read(REGIONS_ORIGIN + "transit/10/537/360") as? LocalMapFile.Bytes)?.bytes?.decodeToString(),
            )
            assertEquals(LocalMapFile.Empty, mapFiles.read(REGIONS_ORIGIN + "transit/10/539/359"))
            assertTrue(remoteCalls.isEmpty())

            // Online: streams remote Liechtenstein pack cleanly and clears/tracks remote failures per region.
            val liOnlyShapes =
                RegionBoundaries.parse(
                    """{"type":"FeatureCollection","features":[
                    {"type":"Feature","id":"liechtenstein","geometry":{"type":"Polygon","coordinates":[[[9.40,47.00],[9.70,47.00],[9.70,47.30],[9.40,47.30],[9.40,47.00]]]}}
                    ]}""",
                )
            phoneFlow.value = RegionsState(loaded = true, installed = emptyList())
            val remoteOnlyFiles =
                RegionMapFiles(
                    phone = phoneFlow,
                    pathOf = { _, file -> folder / file.name },
                    asset = { null },
                    open = { path -> PmtilesArchive.open(fileSystem, path) { bytes, _ -> bytes } },
                    boundaries = { liOnlyShapes },
                    catalog = catalogFlow,
                    canFetchOnline = { online },
                    fetchRemoteRange = { file, offset, length ->
                        remoteCalls += file.name
                        if (failRemote) throw IOException("range down")
                        remoteBytes.copyOfRange(offset.toInt(), (offset + length).toInt().coerceAtMost(remoteBytes.size))
                    },
                )
            online = true
            assertEquals(
                "remote li transit",
                (remoteOnlyFiles.read(REGIONS_ORIGIN + "transit/10/539/359") as? LocalMapFile.Bytes)?.bytes?.decodeToString(),
            )
            assertEquals(listOf(remotePackName), remoteCalls.distinct())
            assertEquals(2, remoteCalls.size)
            assertFalse(remoteOnlyFiles.transitRemoteFailed.value)

            failRemote = true
            assertEquals(LocalMapFile.Missing, remoteOnlyFiles.read(REGIONS_ORIGIN + "transit/10/537/360"))
            assertTrue(remoteOnlyFiles.transitRemoteFailed.value)
            remoteOnlyFiles.clearTransitFailures()
            assertFalse(remoteOnlyFiles.transitRemoteFailed.value)

            // Border tile owned by remote Liechtenstein polygon skips overlapping local Switzerland pack and streams remote.
            val liBorderTile = Zxy(10, 539, 359)
            val mixedPackName = "switzerland-mixed.transit.pmtiles"
            fileSystem.write(folder / mixedPackName) {
                write(
                    pmtilesOf(
                        mapOf(
                            transitTile to "local ch transit".encodeToByteArray(),
                            liBorderTile to "partial ch edge".encodeToByteArray(),
                        ),
                    ),
                )
            }
            val chMixed =
                switzerland.copy(
                    files =
                        switzerland.files +
                            PackFile(RegionFileKind.Transit.key, mixedPackName, "https://x/$mixedPackName", 1, "2".repeat(64)),
                )
            val bothShapes =
                RegionBoundaries.parse(
                    """{"type":"FeatureCollection","features":[
                    {"type":"Feature","id":"switzerland","geometry":{"type":"Polygon","coordinates":[[[5.95,45.81],[9.45,45.81],[9.45,47.81],[5.95,47.81],[5.95,45.81]]]}},
                    {"type":"Feature","id":"liechtenstein","geometry":{"type":"Polygon","coordinates":[[[9.45,47.00],[9.85,47.00],[9.85,47.30],[9.45,47.30],[9.45,47.00]]]}}
                    ]}""",
                )
            var cleared = 0
            val mixedFiles =
                RegionMapFiles(
                    phone = MutableStateFlow(RegionsState(loaded = true, installed = listOf(chMixed))),
                    pathOf = { _, file -> folder / file.name },
                    asset = { null },
                    open = { path -> PmtilesArchive.open(fileSystem, path) { bytes, _ -> bytes } },
                    boundaries = { bothShapes },
                    catalog = catalogFlow,
                    canFetchOnline = { true },
                    fetchRemoteRange = { _, offset, length ->
                        remoteBytes.copyOfRange(offset.toInt(), (offset + length).toInt().coerceAtMost(remoteBytes.size))
                    },
                    onClearTransitFailures = { cleared++ },
                )
            assertEquals(
                "remote li transit",
                (mixedFiles.read(REGIONS_ORIGIN + "transit/10/539/359") as? LocalMapFile.Bytes)?.bytes?.decodeToString(),
            )
            mixedFiles.clearTransitFailures()
            assertEquals(1, cleared)
            val prevToken = mixedFiles.transitRetryToken.value
            mixedFiles.requestTransitRetry()
            assertEquals(prevToken + 1, mixedFiles.transitRetryToken.value)

            // View coverage check respects local packs offline and catalog online.
            val zurichView = GeoBox(8.45, 47.30, 8.65, 47.45)
            val oceanView = GeoBox(-30.0, 0.0, -25.0, 5.0)
            assertTrue(
                hasTransitPackForView(RegionsState(loaded = true, installed = listOf(chWithTransit)), null, zurichView, online = false),
            )
            assertFalse(
                hasTransitPackForView(
                    RegionsState(loaded = true, installed = emptyList()),
                    RegionTree(manifest),
                    zurichView,
                    online = false,
                ),
            )
            assertTrue(
                hasTransitPackForView(
                    RegionsState(loaded = true, installed = emptyList()),
                    RegionTree(manifest),
                    zurichView,
                    online = true,
                ),
            )
            assertFalse(
                hasTransitPackForView(RegionsState(loaded = true, installed = emptyList()), RegionTree(manifest), oceanView, online = true),
            )
        }
}
