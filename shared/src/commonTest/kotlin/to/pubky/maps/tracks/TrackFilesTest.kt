package to.pubky.maps.tracks

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class TrackFilesTest {
    private val gpx =
        """<gpx><trk><name>Ride</name><trkseg><trkpt lat="1" lon="1"/><trkpt lat="1.01" lon="1"/></trkseg></trk></gpx>"""

    private val unnamed =
        """<gpx><trk><trkseg><trkpt lat="1" lon="1"/><trkpt lat="1.01" lon="1"/></trkseg></trk></gpx>"""

    private fun TestScope.files(reader: TrackReader) = TrackFiles(reader, backgroundScope, parsing = StandardTestDispatcher(testScheduler))

    @Test
    fun anOpenedFileShowsItsTrackUntilClosed() =
        runTest(StandardTestDispatcher()) {
            val asked = mutableListOf<String>()
            val files =
                files { uri ->
                    asked += uri
                    TrackFile.Read("ride.gpx", gpx)
                }
            files.open("content://downloads/1")
            runCurrent()
            val open = assertNotNull(files.state.value)
            assertEquals("Ride", open.title)
            assertEquals(1, open.track.lines.size)
            assertEquals(listOf("content://downloads/1"), asked)
            files.close()
            assertNull(files.state.value)
        }

    @Test
    fun theSameFileOpenedAgainIsFittedAgain() =
        runTest(StandardTestDispatcher()) {
            val files = files { TrackFile.Read(null, gpx) }
            files.open("content://a")
            runCurrent()
            val first = assertNotNull(files.state.value).openedAt
            files.open("content://a")
            runCurrent()
            assertEquals(first + 1, files.state.value?.openedAt)
        }

    @Test
    fun anUnnamedTrackIsNamedAfterItsFile() {
        val track = assertNotNull(Gpx.read(unnamed))
        assertEquals("Zürichsee Runde", TrackFiles.titleOf(track, "Zürichsee Runde.GPX"))
        assertEquals("export.xml", TrackFiles.titleOf(track, "export.xml"))
        assertEquals("Track", TrackFiles.titleOf(track, ".gpx"))
        assertEquals("Track", TrackFiles.titleOf(track, null))
    }

    @Test
    fun aFileOfWaypointsOnlyOpens() =
        runTest(StandardTestDispatcher()) {
            val files = files { TrackFile.Read(null, """<gpx><wpt lat="47.37" lon="8.54"><name>Bellevue</name></wpt></gpx>""") }
            files.open("content://points")
            runCurrent()
            val open = assertNotNull(files.state.value)
            assertEquals("Waypoints", open.title)
            assertEquals(listOf(Waypoint("Bellevue", GeoPoint(47.37, 8.54))), open.track.waypoints)
        }

    @Test
    fun aFileWithNoTrackSaysSoAndKeepsTheTrackShown() =
        runTest(StandardTestDispatcher()) {
            var text = gpx
            val files = files { TrackFile.Read("a.gpx", text) }
            files.open("content://a")
            runCurrent()
            val shown = files.state.value
            text = "<html></html>"
            val message = async { files.messages.first() }
            files.open("content://b")
            runCurrent()
            assertEquals(TrackFiles.NO_TRACK, message.await())
            assertEquals(shown, files.state.value)
        }

    @Test
    fun aLargeOrUnreadableFileSaysWhy() =
        runTest(StandardTestDispatcher()) {
            var answer: () -> TrackFile = { TrackFile.TooLarge }
            val files = files { answer() }
            files.open("content://big")
            runCurrent()
            assertEquals(TrackFiles.TOO_LARGE, files.messages.first())
            answer = { TrackFile.Unreadable }
            files.open("content://gone")
            runCurrent()
            assertEquals(TrackFiles.UNREADABLE, files.messages.first())
            answer = { throw IllegalStateException("permission withdrawn") }
            files.open("content://withdrawn")
            runCurrent()
            assertEquals(TrackFiles.UNREADABLE, files.messages.first())
            assertNull(files.state.value)
        }

    @Test
    fun aNewerFileReplacesOneStillBeingRead() =
        runTest(StandardTestDispatcher()) {
            val slow = CompletableDeferred<Unit>()
            val files =
                files { uri ->
                    if (uri == "content://slow") {
                        slow.await()
                        TrackFile.Read("slow.gpx", unnamed)
                    } else {
                        TrackFile.Read("fast.gpx", unnamed)
                    }
                }
            files.open("content://slow")
            runCurrent()
            files.open("content://fast")
            runCurrent()
            slow.complete(Unit)
            runCurrent()
            assertEquals("fast", files.state.value?.title)
        }

    @Test
    fun closingStopsAFileStillBeingRead() =
        runTest(StandardTestDispatcher()) {
            val gate = CompletableDeferred<Unit>()
            val files =
                files {
                    gate.await()
                    TrackFile.Read(null, gpx)
                }
            files.open("content://a")
            runCurrent()
            files.close()
            gate.complete(Unit)
            runCurrent()
            assertNull(files.state.value)
        }

    @Test
    fun onlyAFileWithATrackTellsItWasShown() =
        runTest(StandardTestDispatcher()) {
            var text = gpx
            val files = files { TrackFile.Read("a.gpx", text) }
            var shown = 0
            files.open("content://a") { shown++ }
            runCurrent()
            assertEquals(1, shown)
            text = "<html></html>"
            files.open("content://b") { shown++ }
            runCurrent()
            assertEquals(1, shown)
        }
}
