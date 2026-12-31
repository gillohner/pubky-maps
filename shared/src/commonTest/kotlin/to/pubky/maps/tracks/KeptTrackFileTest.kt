package to.pubky.maps.tracks

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import to.pubky.maps.routing.TravelMode
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class KeptTrackFileTest {
    private val fileSystem = FakeFileSystem().apply { createDirectories("/data/no_backup".toPath()) }
    private val path = "/data/no_backup/open-track.txt".toPath()
    private val gpx = "<gpx>\n<trk><name>Ride</name></trk>\n</gpx>\n"

    private fun TestScope.store() = KeptTrackFile(fileSystem, { path }, StandardTestDispatcher(testScheduler))

    @AfterTest
    fun noFileLeftOpen() {
        fileSystem.checkNoOpenFiles()
    }

    @Test
    fun aKeptFileIsReadBackAsItCame() =
        runTest {
            val store = store()
            assertNull(store.read())
            store.keep(TrackFile.Read("Uetliberg.gpx", gpx))
            assertEquals(TrackFile.Read("Uetliberg.gpx", gpx), store.read())
            store.keep(TrackFile.Read(null, "<gpx/>"))
            assertEquals(TrackFile.Read(null, "<gpx/>"), store.read())
            assertFalse(fileSystem.exists("/data/no_backup/open-track.txt.new".toPath()))
        }

    @Test
    fun aNameWithALineBreakStaysOnItsLine() =
        runTest {
            val store = store()
            store.keep(TrackFile.Read("Day 1\nUetliberg.gpx", gpx))
            assertEquals(TrackFile.Read("Day 1 Uetliberg.gpx", gpx), store.read())
        }

    @Test
    fun forgettingDeletesTheFile() =
        runTest {
            val store = store()
            store.keep(TrackFile.Read("a.gpx", gpx))
            store.forget()
            assertFalse(fileSystem.exists(path))
            assertNull(store.read())
            // Nothing kept: forgetting again is no failure.
            store.forget()
        }

    @Test
    fun aWriteThatDoesNotEndLeavesTheFileBefore() =
        runTest {
            store().keep(TrackFile.Read("a.gpx", gpx))
            // The app killed before the new file was moved into place: the move never happens.
            val stopped =
                object : ForwardingFileSystem(fileSystem) {
                    override fun atomicMove(
                        source: Path,
                        target: Path,
                    ): Unit = throw IOException("killed")
                }
            assertFailsWith<IOException> {
                KeptTrackFile(stopped, { path }, StandardTestDispatcher(testScheduler)).keep(TrackFile.Read("b.gpx", "<gpx/>"))
            }
            assertEquals(TrackFile.Read("a.gpx", gpx), store().read())
        }

    @Test
    fun aFileLargerThanAnyKeptOneIsNotRead() =
        runTest {
            fileSystem.write(path) {
                writeUtf8("big.gpx\n")
                writeUtf8("x".repeat((3 * TrackFiles.MAX_BYTES + 8 * 1024).toInt()))
            }
            assertNull(store().read())
        }

    @Test
    fun savedModeAndReversedFlagRoundTripWithoutChangingPlainTrackFormat() =
        runTest {
            val store = store()
            val plain = TrackFile.Read("plain.gpx", gpx)
            store.keep(plain)
            assertFalse('\u0000' in fileSystem.read(path) { readUtf8() })
            assertEquals(plain, store.read())

            val withMeta = TrackFile.Read("Saved Route", gpx, savedMode = TravelMode.Bike, reversed = true)
            store.keep(withMeta)
            assertEquals(withMeta, store.read())

            val reversedOnly = TrackFile.Read(null, gpx, savedMode = null, reversed = true)
            store.keep(reversedOnly)
            assertEquals(reversedOnly, store.read())
        }
}
