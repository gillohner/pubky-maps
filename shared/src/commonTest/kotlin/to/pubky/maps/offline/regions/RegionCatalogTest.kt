package to.pubky.maps.offline.regions

import kotlinx.coroutines.test.runTest
import okio.IOException
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

class RegionCatalogTest {
    private val fileSystem = FakeFileSystem()
    private val kept = "/app/regions/manifest.json".toPath()
    private val servers = mutableMapOf<String, ByteArray>()
    private val asked = mutableListOf<String>()
    private var now = Instant.parse("2026-12-14T08:00:00Z")
    private val clock =
        object : Clock {
            override fun now(): Instant = now
        }

    private fun catalog(keys: List<ByteArray> = listOf(TestSignatures.key)) =
        RegionCatalog(
            fileSystem = fileSystem,
            keptFile = { kept },
            fetch = { url ->
                asked += url
                servers[url] ?: throw IOException("unreachable")
            },
            trustedKeys = { keys },
            verifier = TestSignatures,
            clock = clock,
        )

    private val december = signedFile(manifestJson(built = "2026-12-13T18:56:05Z"))
    private val january = signedFile(manifestJson(built = "2027-01-03T04:30:00Z"))

    @Test
    fun fetchesVerifiesAndKeepsTheList() =
        runTest {
            servers["https://a.example/regions.json"] = december
            val catalog = catalog()
            assertFalse(catalog.state.value.loaded)
            assertTrue(catalog.refresh(listOf("https://a.example/regions.json")))
            val state = catalog.state.value
            assertTrue(state.loaded && !state.refreshing)
            assertNull(state.problem)
            assertEquals(Instant.parse("2026-12-13T18:56:05Z"), state.tree?.manifest?.built)
            // The file is kept as it was fetched, and a new start reads it without a server.
            assertEquals(december.decodeToString(), fileSystem.read(kept) { readUtf8() })
            val again = catalog()
            again.load()
            assertNotNull(again.state.value.tree)
            assertEquals(1, asked.size)
        }

    @Test
    fun takesTheNewestListOfAllServers() =
        runTest {
            // A stale mirror first in the list does not hide the newer build.
            servers["https://mirror.example/regions.json"] = december
            servers["https://b.example/regions.json"] = january
            val catalog = catalog()
            catalog.refresh(
                listOf("https://mirror.example/regions.json", "https://down.example/regions.json", "https://b.example/regions.json"),
            )
            assertEquals(
                Instant.parse("2027-01-03T04:30:00Z"),
                catalog.state.value.tree
                    ?.manifest
                    ?.built,
            )
            assertEquals(3, asked.size)
        }

    @Test
    fun aListOlderThanTheOneKeptIsNotTaken() =
        runTest {
            servers["https://a.example/regions.json"] = january
            val catalog = catalog()
            catalog.refresh(listOf("https://a.example/regions.json"))
            // The server now serves an older, correctly signed list.
            servers["https://a.example/regions.json"] = december
            assertTrue(catalog.refresh(listOf("https://a.example/regions.json")))
            assertEquals(
                Instant.parse("2027-01-03T04:30:00Z"),
                catalog.state.value.tree
                    ?.manifest
                    ?.built,
            )
            assertNull(catalog.state.value.problem)
            assertEquals(january.decodeToString(), fileSystem.read(kept) { readUtf8() })
            // Also after a restart.
            val again = catalog()
            again.refresh(listOf("https://a.example/regions.json"))
            assertEquals(
                Instant.parse("2027-01-03T04:30:00Z"),
                again.state.value.tree
                    ?.manifest
                    ?.built,
            )
        }

    @Test
    fun aListThatIsNotAcceptedKeepsTheOneKeptAndSaysWhy() =
        runTest {
            servers["https://a.example/regions.json"] = december
            val catalog = catalog()
            catalog.refresh(listOf("https://a.example/regions.json"))
            servers["https://a.example/regions.json"] =
                signedFile(manifestJson(built = "2027-02-01T00:00:00Z"), key = TestSignatures.otherKey)
            assertFalse(catalog.refresh(listOf("https://a.example/regions.json")))
            assertEquals(ManifestProblem.BadSignature.message, catalog.state.value.problem)
            assertEquals(
                Instant.parse("2026-12-13T18:56:05Z"),
                catalog.state.value.tree
                    ?.manifest
                    ?.built,
            )
            assertEquals(december.decodeToString(), fileSystem.read(kept) { readUtf8() })
        }

    @Test
    fun saysWhenNoServerAnswers() =
        runTest {
            val catalog = catalog()
            assertFalse(catalog.refresh(listOf("https://down.example/regions.json")))
            assertEquals("The list of regions could not be fetched. Check your connection.", catalog.state.value.problem)
            assertNull(catalog.state.value.tree)
            // A later answer clears it.
            servers["https://down.example/regions.json"] = december
            assertTrue(catalog.refresh(listOf("https://down.example/regions.json")))
            assertNull(catalog.state.value.problem)
        }

    @Test
    fun aKeptFileThatNoLongerVerifiesIsIgnored() =
        runTest {
            servers["https://a.example/regions.json"] = december
            catalog().refresh(listOf("https://a.example/regions.json"))
            // The build's key changed, or the file was edited on the phone.
            val other = catalog(keys = listOf(TestSignatures.otherKey))
            other.load()
            assertTrue(other.state.value.loaded)
            assertNull(other.state.value.tree)
            fileSystem.write(kept) { writeUtf8(december.decodeToString().replace("Liechtenstein", "Lichtenstein")) }
            val edited = catalog()
            edited.load()
            assertNull(edited.state.value.tree)
        }

    @Test
    fun knowsWhenItLastAsked() =
        runTest {
            servers["https://a.example/regions.json"] = december
            val catalog = catalog()
            assertTrue(catalog.isOlderThan())
            catalog.refresh(listOf("https://a.example/regions.json"))
            assertFalse(catalog.isOlderThan())
            now += 23.hours
            assertFalse(catalog().isOlderThan())
            now += 2.hours
            assertTrue(catalog().isOlderThan())
            // A check that found no server does not count.
            servers.clear()
            catalog.refresh(listOf("https://a.example/regions.json"))
            assertTrue(catalog.isOlderThan())
            // A clock moved back asks again.
            servers["https://a.example/regions.json"] = december
            catalog.refresh(listOf("https://a.example/regions.json"))
            now -= 48.hours
            assertTrue(catalog.isOlderThan())
        }
}

class RegionTreeTest {
    private val tree = treeOf()

    @Test
    fun listsEachRegionsPartsByName() {
        assertEquals(listOf("europe"), tree.roots.map { it.id })
        assertEquals(listOf("Germany", "Liechtenstein", "Switzerland"), tree.partsOf("europe").map { it.name })
        assertEquals(listOf("Bayern", "Berlin"), tree.partsOf("germany").map { it.name })
        assertTrue(tree.partsOf("berlin").isEmpty())
        assertEquals("Berlin", tree["berlin"]?.name)
        assertNull(tree["atlantis"])
    }

    @Test
    fun findsEveryDownloadUnderAHeading() {
        assertEquals(setOf("bayern", "berlin"), tree.downloadableUnder("germany").map { it.id }.toSet())
        assertEquals(4, tree.downloadableUnder("europe").size)
        assertEquals(listOf("berlin"), tree.downloadableUnder("berlin").map { it.id })
        assertTrue(tree.downloadableUnder("atlantis").isEmpty())
    }

    @Test
    fun namesWhatARegionIsPartOf() {
        assertEquals(listOf("Germany", "Europe"), tree.ancestors("berlin"))
        assertEquals(listOf("Europe"), tree.ancestors("switzerland"))
        assertTrue(tree.ancestors("europe").isEmpty())
    }

    @Test
    fun searchesByNameWithoutAccentsOrCase() {
        assertEquals(listOf("Bayern", "Berlin"), tree.search("b").map { it.name })
        assertEquals(listOf("Berlin"), tree.search("  BERL ").map { it.name })
        assertEquals(listOf("Germany"), tree.search("germ").map { it.name })
        // A match at the start comes before one inside the name.
        assertEquals(listOf("Liechtenstein"), tree.search("li").map { it.name })
        // Only words that start so: "er" is inside Berlin and Germany, at the start of none.
        assertTrue(tree.search("er").isEmpty())
        assertTrue(tree.search("").isEmpty())
        assertTrue(tree.search("   ").isEmpty())
        assertTrue(tree.search("zzz").isEmpty())
        val accents =
            treeOf(
                manifestJson(
                    regions =
                        listOf(
                            regionJson("europe", "Europe", null, files = false),
                            regionJson("a", "Zürich", "europe", seed = 1),
                            regionJson("b", "Île-de-France", "europe", seed = 2),
                            regionJson("c", "Jihočeský kraj", "europe", seed = 3),
                            regionJson("d", "Sørlandet<br />(Southern Norway)", "europe", seed = 4),
                        ).joinToString(","),
                ),
            )
        assertEquals(listOf("Zürich"), accents.search("zurich").map { it.name })
        assertEquals(listOf("Île-de-France"), accents.search("ile de").map { it.name })
        assertEquals(listOf("Île-de-France"), accents.search("fran").map { it.name })
        assertEquals(listOf("Jihočeský kraj"), accents.search("JIHOCESKY").map { it.name })
        assertEquals(listOf("Sørlandet (Southern Norway)"), accents.search("norway sor").map { it.name })
        // Accented names sort with their plain letters, not after z.
        assertEquals(
            listOf("Île-de-France", "Jihočeský kraj", "Sørlandet (Southern Norway)", "Zürich"),
            accents.partsOf("europe").map { it.name },
        )
    }

    @Test
    fun makesThePackADownloadFetches() {
        val pack = tree.packOf(tree["berlin"]!!, external = false)
        assertEquals("berlin", pack.id)
        assertEquals(listOf("Germany", "Europe"), pack.ancestors)
        assertEquals(listOf("tiles", "landcover"), pack.files.map { it.kind })
        assertEquals("berlin.osm-vector.pmtiles", pack.files.first().name)
        assertEquals(66_000, pack.bytes)
        assertEquals("shortbread@1.1", pack.schema)
        assertEquals(Instant.parse("2026-10-19T00:00:04Z").toEpochMilliseconds(), pack.mapData)
        assertEquals(13.08, pack.bounds.west)
        // The world pack is the map only.
        val world = tree.worldPack()!!
        assertEquals(WORLD_ID, world.id)
        assertEquals(listOf("world.osm-vector.pmtiles"), world.files.map { it.name })
        assertNull(treeOf(manifestJson(world = null)).worldPack())
    }
}
