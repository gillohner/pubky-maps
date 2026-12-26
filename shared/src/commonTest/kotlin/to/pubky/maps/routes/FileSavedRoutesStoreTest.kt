package to.pubky.maps.routes

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.TravelMode
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FileSavedRoutesStoreTest {
    private val fileSystem = FakeFileSystem()
    private val dir = "/data/no_backup/saved-routes".toPath()

    private fun TestScope.store(fs: okio.FileSystem = fileSystem) = FileSavedRoutesStore(fs, { dir }, StandardTestDispatcher(testScheduler))

    @AfterTest
    fun noOpenFiles() {
        fileSystem.checkNoOpenFiles()
    }

    private fun sample(
        id: String,
        name: String,
        savedAt: Long,
    ) = SavedRoute(
        id = id,
        name = name,
        kind = SavedRouteKind.Planned,
        mode = TravelMode.Bike,
        meters = 3200.0,
        seconds = 600.0,
        previewLines = listOf(listOf(GeoPoint(47.37, 8.54), GeoPoint(47.38, 8.55))),
        savedAt = savedAt,
        gpxHash = "hash-$id",
        routeSignature = "sig-$id",
    )

    @Test
    fun savesListsReadsRenamesAndDeletesNewestFirst() =
        runTest {
            val s = store()
            assertEquals(emptyList(), s.list())

            val older = sample("r1", "Older ride", 100L)
            val newer = sample("r2", "Newer ride", 200L)
            s.save(older, "<gpx>1</gpx>")
            s.save(newer, "<gpx>2</gpx>")

            assertEquals(listOf("r2", "r1"), s.list().map { it.id })
            assertEquals("<gpx>2</gpx>", s.readGpx("r2"))
            assertFalse(fileSystem.exists(dir / "index.json.new"))

            s.rename("r1", "Morning bike")
            assertEquals("Morning bike", s.list().last().name)

            s.delete("r2")
            assertEquals(listOf("r1"), s.list().map { it.id })
            assertNull(s.readGpx("r2"))
        }

    @Test
    fun rejectsUnsafeIdsWithoutTouchingFilesystem() =
        runTest {
            val s = store()
            assertNull(s.readGpx("../secret"))
            s.rename("../secret", "hack")
            s.delete("../secret")
            assertFailsWith<IllegalArgumentException> {
                s.save(sample("../bad", "Bad", 1L), "<gpx/>")
            }
            assertTrue(s.list().isEmpty())
        }

    @Test
    fun interruptedAtomicMovePreservesPreviousIndex() =
        runTest {
            val s = store()
            s.save(sample("r1", "First", 100L), "<gpx>1</gpx>")

            val failing =
                object : ForwardingFileSystem(fileSystem) {
                    override fun atomicMove(
                        source: Path,
                        target: Path,
                    ) {
                        if (target.name == "index.json") throw IOException("killed")
                        super.atomicMove(source, target)
                    }
                }
            assertFailsWith<IOException> {
                store(failing).save(sample("r2", "Second", 200L), "<gpx>2</gpx>")
            }
            assertEquals(listOf("r1"), s.list().map { it.id })
        }

    @Test
    fun corruptIndexIsRejectedWithoutOverwritingOnSave() =
        runTest {
            val s = store()
            s.save(sample("r1", "First", 100L), "<gpx>1</gpx>")
            val indexPath = dir / "index.json"
            fileSystem.write(indexPath) { writeUtf8("{not-valid-json") }

            assertFailsWith<Exception> { s.list() }
            assertFailsWith<Exception> { s.save(sample("r2", "Second", 200L), "<gpx>2</gpx>") }
            assertEquals("{not-valid-json", fileSystem.read(indexPath) { readUtf8() })
            assertEquals("<gpx>1</gpx>", s.readGpx("r1"))
        }
}
