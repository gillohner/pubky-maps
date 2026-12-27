package to.pubky.maps.routes

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.Buffer
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.Sink
import okio.fakefilesystem.FakeFileSystem
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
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
            assertFailsWith<Exception> { s.rename("r1", "Renamed") }
            assertFailsWith<Exception> { s.delete("r1") }
            assertEquals("{not-valid-json", fileSystem.read(indexPath) { readUtf8() })
            assertEquals("<gpx>1</gpx>", s.readGpx("r1"))
            assertFalse(fileSystem.exists(dir / "r2.gpx"))
            assertFalse(fileSystem.exists(dir / "r2.gpx.new"))
        }

    @Test
    fun fiveThousandSegmentTrackPreviewCapsAt48PointsAndReloadsAfterRestart() =
        runTest {
            val s = store()
            s.save(sample("r1", "First", 100L), "<gpx>1</gpx>")

            val segments =
                List(5_000) { i ->
                    val lat = 47.0 + i * 0.0001
                    val lon = 8.0 + i * 0.0001
                    listOf(GeoPoint(lat, lon), GeoPoint(lat + 0.00005, lon + 0.00005))
                }
            val open =
                OpenTrack(
                    track = Track(name = "Segmented", lines = segments),
                    title = "Segmented",
                    openedAt = 200L,
                )
            val route = savedRouteFromTrack("r-many", open, "<gpx>many</gpx>", 200L)
            assertTrue(route.previewLines.sumOf { it.size } <= MAX_PREVIEW_POINTS)

            s.save(route, "<gpx>many</gpx>")

            // Simulate an app restart with a fresh store reading from disk.
            val reloaded = store().list()
            assertEquals(listOf("r-many", "r1"), reloaded.map { it.id })
            val loadedMany = reloaded.first()
            assertTrue(loadedMany.previewLines.sumOf { it.size } <= MAX_PREVIEW_POINTS)
            assertTrue(loadedMany.previewLines.all { it.size >= 2 })
        }

    @Test
    fun refusesSaveWhenIndexExceedsFourMegabytesKeepingOldIndex() =
        runTest {
            val s = store()
            s.save(sample("r1", "First", 100L), "<gpx>1</gpx>")

            val hugePreview = List(160_000) { i -> GeoPoint(47.0 + i * 0.00001, 8.0 + i * 0.00001) }
            val hugeRoute =
                sample("r-huge", "Huge", 200L).copy(
                    previewLines = listOf(hugePreview),
                )

            assertFailsWith<IllegalStateException> {
                s.save(hugeRoute, "<gpx>huge</gpx>")
            }
            assertEquals(listOf("r1"), store().list().map { it.id })
            assertEquals("<gpx>1</gpx>", store().readGpx("r1"))
            assertFalse(fileSystem.exists(dir / "r-huge.gpx"))
            assertFalse(fileSystem.exists(dir / "r-huge.gpx.new"))
            assertFalse(fileSystem.exists(dir / "index.json.new"))
        }

    @Test
    fun fullDiskWriteFailureDeletesTempNewAndOrphanGpxFiles() =
        runTest {
            val s = store()
            s.save(sample("r1", "First", 100L), "<gpx>1</gpx>")

            val failOnGpxWrite =
                object : ForwardingFileSystem(fileSystem) {
                    override fun sink(
                        file: Path,
                        mustCreate: Boolean,
                    ): Sink {
                        val delegate = super.sink(file, mustCreate)
                        if (file.name == "r2.gpx.new") {
                            return object : Sink {
                                override fun write(
                                    source: Buffer,
                                    byteCount: Long,
                                ) = throw IOException("No space left on device")

                                override fun flush() = delegate.flush()

                                override fun timeout() = delegate.timeout()

                                override fun close() = delegate.close()
                            }
                        }
                        return delegate
                    }
                }
            assertFailsWith<IOException> {
                store(failOnGpxWrite).save(sample("r2", "Second", 200L), "<gpx>2</gpx>")
            }
            assertFalse(fileSystem.exists(dir / "r2.gpx"))
            assertFalse(fileSystem.exists(dir / "r2.gpx.new"))
            assertEquals(listOf("r1"), s.list().map { it.id })

            val failOnIndexWrite =
                object : ForwardingFileSystem(fileSystem) {
                    override fun sink(
                        file: Path,
                        mustCreate: Boolean,
                    ): Sink {
                        val delegate = super.sink(file, mustCreate)
                        if (file.name == "index.json.new") {
                            return object : Sink {
                                override fun write(
                                    source: Buffer,
                                    byteCount: Long,
                                ) = throw IOException("No space left on device")

                                override fun flush() = delegate.flush()

                                override fun timeout() = delegate.timeout()

                                override fun close() = delegate.close()
                            }
                        }
                        return delegate
                    }
                }
            assertFailsWith<IOException> {
                store(failOnIndexWrite).save(sample("r3", "Third", 300L), "<gpx>3</gpx>")
            }
            assertFalse(fileSystem.exists(dir / "r3.gpx"))
            assertFalse(fileSystem.exists(dir / "r3.gpx.new"))
            assertFalse(fileSystem.exists(dir / "index.json.new"))
            assertEquals(listOf("r1"), s.list().map { it.id })
        }

    @Test
    fun listSkipsCorruptEntriesAndOutOfRangePreviewPointsWithoutLosingValidRoutes() =
        runTest {
            val s = store()
            s.save(sample("r1", "First", 100L), "<gpx>1</gpx>")
            s.save(sample("r2", "Second", 200L), "<gpx>2</gpx>")

            val raw =
                """
                {
                  "version": 1,
                  "routes": [
                    null,
                    {
                      "id": "r-missing-meters",
                      "name": "Missing meters",
                      "kind": "Track"
                    },
                    {
                      "id": "r-bad-type",
                      "name": "Wrong type",
                      "kind": "Track",
                      "meters": "not-a-number"
                    },
                    {
                      "id": "../escape",
                      "name": "Bad path",
                      "kind": "Track",
                      "meters": 100.0,
                      "savedAt": 300
                    },
                    {
                      "id": "r-neg",
                      "name": "Negative",
                      "kind": "Track",
                      "meters": -5.0,
                      "savedAt": 250
                    },
                    {
                      "id": "r-blank",
                      "name": "   ",
                      "kind": "Track",
                      "meters": 50.0,
                      "savedAt": 240
                    },
                    {
                      "id": "r2",
                      "name": "Second",
                      "kind": "Planned",
                      "mode": "Bike",
                      "meters": 3200.0,
                      "seconds": 600.0,
                      "waypointsCount": -3,
                      "previewLines": [
                        [{"lat": 47.37, "lon": 8.54}, {"lat": 95.0, "lon": 8.55}, {"lat": 47.38, "lon": 8.55}],
                        [{"lat": 47.37, "lon": 8.54}, {"lat": 95.0, "lon": 8.55}]
                      ],
                      "previewWaypoints": [
                        {"lat": 47.375, "lon": 190.0},
                        {"lat": 47.375, "lon": 8.545}
                      ],
                      "savedAt": 200
                    },
                    {
                      "id": "r1",
                      "name": "First",
                      "kind": "Planned",
                      "mode": "Bike",
                      "meters": 3200.0,
                      "seconds": 600.0,
                      "previewLines": [
                        [{"lat": 47.37, "lon": 8.54}, {"lat": 47.38, "lon": 8.55}]
                      ],
                      "savedAt": 100
                    }
                  ]
                }
                """.trimIndent()
            fileSystem.write(dir / "index.json") { writeUtf8(raw) }

            val listed = s.list()
            assertEquals(listOf("r2", "r1"), listed.map { it.id })
            val loadedR2 = listed.first()
            assertEquals(0, loadedR2.waypointsCount)
            assertEquals(
                listOf(listOf(GeoPoint(47.37, 8.54), GeoPoint(47.38, 8.55))),
                loadedR2.previewLines,
            )
            assertEquals(listOf(GeoPoint(47.375, 8.545)), loadedR2.previewWaypoints)

            // Subsequent rename and delete keep working and drop the unrecoverable entries from index.json.
            s.rename("r1", "First renamed")
            s.delete("r2")
            val after = s.list()
            assertEquals(listOf("r1"), after.map { it.id })
            assertEquals("First renamed", after.single().name)
            val rewritten = fileSystem.read(dir / "index.json") { readUtf8() }
            assertFalse(rewritten.contains("../escape"))
            assertFalse(rewritten.contains("r-missing-meters"))
            assertFalse(rewritten.contains("r-bad-type"))
            assertFalse(rewritten.contains("r-neg"))
            assertFalse(rewritten.contains("r-blank"))
        }

    @Test
    fun saveAndRenameRejectInvalidInputsWithoutTouchingDisk() =
        runTest {
            val s = store()
            s.save(sample("r1", "First", 100L), "<gpx>1</gpx>")

            assertFailsWith<IllegalArgumentException> { s.save(sample("r2", "   ", 200L), "<gpx>2</gpx>") }
            assertFailsWith<IllegalArgumentException> {
                s.save(sample("r2", "Neg", 200L).copy(meters = -1.0), "<gpx>2</gpx>")
            }
            assertFailsWith<IllegalArgumentException> {
                s.save(sample("r2", "Bad duration", 200L).copy(seconds = Double.NaN), "<gpx>2</gpx>")
            }
            assertFailsWith<IllegalArgumentException> { s.rename("r1", "   ") }

            val routes = s.list()
            assertEquals(listOf("r1"), routes.map { it.id })
            assertEquals("First", routes.single().name)
            assertFalse(fileSystem.exists(dir / "r2.gpx"))
        }

    @Test
    fun saveRejectsOversizedGpxWithoutWritingFileOrIndex() =
        runTest {
            val s = store()
            s.save(sample("r1", "First", 100L), "<gpx>1</gpx>")

            // Multi-byte UTF-8 boundary: character count is half the byte limit, UTF-8 bytes exceed it.
            val oversizedUtf8Gpx = "é".repeat(15_730_689)
            assertFailsWith<IllegalArgumentException> {
                s.save(sample("r-big", "Too big", 200L), oversizedUtf8Gpx)
            }
            assertEquals(listOf("r1"), s.list().map { it.id })
            assertFalse(fileSystem.exists(dir / "r-big.gpx"))
            assertFalse(fileSystem.exists(dir / "r-big.gpx.new"))
            assertFalse(fileSystem.exists(dir / "index.json.new"))
        }
}
