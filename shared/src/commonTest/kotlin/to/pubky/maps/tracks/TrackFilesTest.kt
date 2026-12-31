package to.pubky.maps.tracks

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.TestClock
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.trackFit
import to.pubky.maps.routes.PrivateRouteRecord
import to.pubky.maps.routes.gpxSha256
import to.pubky.maps.routes.privateRouteOpenedGpx
import to.pubky.maps.routes.toPrivateRouteDraft
import to.pubky.maps.routing.TravelMode
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock

@OptIn(ExperimentalCoroutinesApi::class)
class TrackFilesTest {
    private val gpx =
        """<gpx><trk><name>Ride</name><trkseg><trkpt lat="1" lon="1"/><trkpt lat="1.01" lon="1"/></trkseg></trk></gpx>"""

    private val unnamed =
        """<gpx><trk><trkseg><trkpt lat="1" lon="1"/><trkpt lat="1.01" lon="1"/></trkseg></trk></gpx>"""

    private fun TestScope.files(
        kept: KeptTrackStore? = null,
        clock: Clock = TestClock(),
        parsing: CoroutineDispatcher = StandardTestDispatcher(testScheduler),
        reader: TrackReader,
    ) = TrackFiles(reader, backgroundScope, parsing = parsing, kept = kept, clock = clock)

    /** Holds dispatches on [delegate] while [paused] is true so tests can interrupt during parsing. */
    private class HeldParsingDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        var paused = false
        private val held = ArrayDeque<Pair<CoroutineContext, Runnable>>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            if (paused) {
                held += context to block
            } else {
                delegate.dispatch(context, block)
            }
        }

        fun release() {
            paused = false
            while (held.isNotEmpty()) {
                val (context, block) = held.removeFirst()
                delegate.dispatch(context, block)
            }
        }
    }

    /**
     * The phone's kept file, in memory; [reading] and [writing] hold a read or a write back until
     * completed. [failingWrites]: a write fails and leaves the file before, as a full disk does.
     */
    private class FakeKept(
        var file: TrackFile.Read? = null,
        var reading: CompletableDeferred<Unit> = CompletableDeferred(Unit),
        val failing: Boolean = false,
        val writing: CompletableDeferred<Unit> = CompletableDeferred(Unit),
        val failingWrites: Boolean = false,
    ) : KeptTrackStore {
        override suspend fun read(): TrackFile.Read? {
            reading.await()
            if (failing) throw IllegalStateException("disk gone")
            return file
        }

        override suspend fun keep(file: TrackFile.Read) {
            writing.await()
            if (failing || failingWrites) throw IllegalStateException("disk full")
            this.file = file
        }

        override suspend fun forget() {
            if (failing) throw IllegalStateException("disk gone")
            file = null
        }
    }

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
    fun suppressAutoFitClearsFitOnOpenForPendingAndLoadedTracks() =
        runTest(StandardTestDispatcher()) {
            val gate1 = CompletableDeferred<TrackFile>()
            val gate2 = CompletableDeferred<TrackFile>()
            var reads = 0
            val files = files { if (reads++ == 0) gate1.await() else gate2.await() }
            files.open("content://downloads/pending")
            runCurrent()
            files.suppressAutoFit()
            gate1.complete(TrackFile.Read("ride.gpx", gpx))
            runCurrent()
            assertEquals(false, files.state.value?.fitOnOpen)

            files.open("content://downloads/second")
            runCurrent()
            gate2.complete(TrackFile.Read("ride.gpx", gpx))
            runCurrent()
            assertEquals(true, files.state.value?.fitOnOpen)

            files.suppressAutoFit()
            assertEquals(false, files.state.value?.fitOnOpen)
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
    fun aTrackOpenedInANewRunIsNotTakenForTheOneFittedInTheLastRun() =
        runTest(StandardTestDispatcher()) {
            // The last run: a file opened and fitted; the activity keeps that opening in saved state.
            val clock = TestClock()
            val lastRun = files(clock = clock) { TrackFile.Read(null, gpx) }
            lastRun.open("content://a")
            runCurrent()
            val fitted = trackFit(assertNotNull(lastRun.state.value).openedAt, fittedAt = 0)
            assertTrue(fitted.now)

            // The process was stopped. In the new one a file is read before the map first composes, so
            // the map sees this opening first, with the last run's still saved as fitted.
            clock.millis += 30_000
            val newRun = files(clock = clock) { TrackFile.Read(null, gpx) }
            newRun.open("content://b")
            runCurrent()
            val opening = assertNotNull(newRun.state.value).openedAt
            assertNotEquals(fitted.fittedAt, opening)
            assertTrue(trackFit(opening, fitted.fittedAt).now)
        }

    @Test
    fun openingsStillChangeWhenThePhonesClockGoesBack() =
        runTest(StandardTestDispatcher()) {
            val clock = TestClock()
            val files = files(clock = clock) { TrackFile.Read(null, gpx) }
            files.open("content://a")
            runCurrent()
            val first = assertNotNull(files.state.value).openedAt
            assertEquals(TestClock.START, first)
            clock.millis -= 60_000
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
    fun aFileWithNoTrackIsNoNewOpening() =
        runTest(StandardTestDispatcher()) {
            var text = gpx
            val files = files { TrackFile.Read("a.gpx", text) }
            files.open("content://a")
            runCurrent()
            val opening = assertNotNull(files.state.value).openedAt
            // The map closes search and the open place once per opening (MapRoute, trackFit): none for this one.
            text = "<html></html>"
            files.open("content://b")
            runCurrent()
            assertEquals(opening, files.state.value?.openedAt)
        }

    @Test
    fun theTrackShownIsKeptAndShownAgainInTheNextRunWithoutAFit() =
        runTest(StandardTestDispatcher()) {
            val kept = FakeKept()
            val first = files(kept) { TrackFile.Read("ride.gpx", unnamed) }
            first.showKept()
            first.open("content://a")
            runCurrent()
            assertEquals(TrackFile.Read("ride.gpx", unnamed), kept.file)

            val next = files(kept) { error("no file opened in this run") }
            next.showKept()
            runCurrent()
            val shown = assertNotNull(next.state.value)
            assertEquals("ride", shown.title)
            assertEquals(1, shown.track.lines.size)
            assertEquals(OpenTrack.KEPT, shown.openedAt)
        }

    @Test
    fun closingTheTrackDeletesTheKeptFile() =
        runTest(StandardTestDispatcher()) {
            val kept = FakeKept(TrackFile.Read(null, gpx))
            val files = files(kept) { TrackFile.Read(null, gpx) }
            files.showKept()
            runCurrent()
            assertNotNull(files.state.value)
            files.close()
            runCurrent()
            assertNull(kept.file)
            assertNull(files.state.value)
        }

    @Test
    fun aFileOpenedWhileTheKeptTrackIsReadIsShownAndKept() =
        runTest(StandardTestDispatcher()) {
            val reading = CompletableDeferred<Unit>()
            val opening = CompletableDeferred<Unit>()
            val kept = FakeKept(TrackFile.Read("old.gpx", unnamed), reading)
            val files =
                files(kept) {
                    opening.await()
                    TrackFile.Read("new.gpx", unnamed)
                }
            files.showKept()
            runCurrent()
            files.open("content://new")
            reading.complete(Unit)
            runCurrent()
            // The kept track does not show while the file the user opened is still being read.
            assertNull(files.state.value)
            opening.complete(Unit)
            runCurrent()
            assertEquals("new", files.state.value?.title)
            assertEquals(TestClock.START, files.state.value?.openedAt)
            assertEquals("new.gpx", kept.file?.name)
        }

    @Test
    fun aFileThatShowsNothingAtTheStartLeavesTheKeptTrack() =
        runTest(StandardTestDispatcher()) {
            val reading = CompletableDeferred<Unit>()
            val kept = FakeKept(TrackFile.Read("old.gpx", unnamed), reading)
            val files = files(kept) { TrackFile.Read("page.html", "<html></html>") }
            files.showKept()
            runCurrent()
            val message = async { files.messages.first() }
            files.open("content://page")
            runCurrent()
            reading.complete(Unit)
            runCurrent()
            assertEquals(TrackFiles.NO_TRACK, message.await())
            assertEquals("old", files.state.value?.title)
            assertEquals(OpenTrack.KEPT, files.state.value?.openedAt)
            assertEquals("old.gpx", kept.file?.name)
        }

    @Test
    fun aTrackClosedThenAFileThatShowsNothingDoesNotBringTheKeptOneBack() =
        runTest(StandardTestDispatcher()) {
            val kept = FakeKept(TrackFile.Read("old.gpx", unnamed))
            val files = files(kept) { TrackFile.Read("page.html", "<html></html>") }
            files.showKept()
            runCurrent()
            files.close()
            files.open("content://page")
            runCurrent()
            assertNull(files.state.value)
            assertNull(kept.file)
        }

    @Test
    fun aStoreThatFailsLeavesTheTrackShownForTheRun() =
        runTest(StandardTestDispatcher()) {
            val files = files(FakeKept(failing = true)) { TrackFile.Read(null, gpx) }
            files.showKept()
            files.open("content://a")
            runCurrent()
            assertEquals("Ride", files.state.value?.title)
            files.close()
            runCurrent()
            // A failure in the background scope would fail the test as it ends.
            assertNull(files.state.value)
        }

    @Test
    fun aNewerFileDoesNotStopTheWriteOfTheTrackShown() =
        runTest(StandardTestDispatcher()) {
            val reading = CompletableDeferred<Unit>()
            val kept = FakeKept(TrackFile.Read("old.gpx", unnamed), reading)
            var answer = TrackFile.Read("new.gpx", unnamed)
            val files = files(kept) { answer }
            // The kept file is still being read, so the write of the file opened waits for it.
            files.showKept()
            runCurrent()
            files.open("content://new")
            runCurrent()
            answer = TrackFile.Read("page.html", "<html></html>")
            files.open("content://page")
            runCurrent()
            reading.complete(Unit)
            runCurrent()
            assertEquals("new", files.state.value?.title)
            assertEquals("new.gpx", kept.file?.name)
        }

    @Test
    fun closingWhileTheTrackIsStillWrittenDeletesItAfterTheWrite() =
        runTest(StandardTestDispatcher()) {
            val writing = CompletableDeferred<Unit>()
            val kept = FakeKept(writing = writing)
            val files = files(kept) { TrackFile.Read("ride.gpx", gpx) }
            files.open("content://a")
            runCurrent()
            files.close()
            runCurrent()
            writing.complete(Unit)
            runCurrent()
            assertNull(kept.file)
        }

    @Test
    fun theTrackShownIsSharedAsItsFileCameNamedAfterItsCard() =
        runTest(StandardTestDispatcher()) {
            val files = files(FakeKept()) { TrackFile.Read("download (3).gpx", gpx) }
            assertTrue(files.canShare)
            files.open("content://a")
            runCurrent()
            val shared = mutableListOf<SharedFile>()
            files.share { shared += it }
            runCurrent()
            assertEquals(listOf(SharedFile("Ride.gpx", GPX_MIME_TYPE, gpx)), shared)
        }

    @Test
    fun theTrackKeptFromTheLastRunIsShared() =
        runTest(StandardTestDispatcher()) {
            val namedFiles = files(FakeKept(TrackFile.Read("other.gpx", gpx))) { error("no file opened in this run") }
            namedFiles.showKept()
            runCurrent()
            val sharedNamed = mutableListOf<SharedFile>()
            namedFiles.share { sharedNamed += it }
            runCurrent()
            assertEquals(listOf(SharedFile("Ride.gpx", GPX_MIME_TYPE, gpx)), sharedNamed)

            val unnamedFiles = files(FakeKept(TrackFile.Read("ride.gpx", unnamed))) { error("no file opened in this run") }
            unnamedFiles.showKept()
            runCurrent()
            val sharedUnnamed = mutableListOf<SharedFile>()
            unnamedFiles.share { sharedUnnamed += it }
            runCurrent()
            val expectedWithName =
                "<gpx><metadata><name>ride</name></metadata>" +
                    "<trk><trkseg><trkpt lat=\"1\" lon=\"1\"/><trkpt lat=\"1.01\" lon=\"1\"/></trkseg></trk></gpx>"
            assertEquals(listOf(SharedFile("ride.gpx", GPX_MIME_TYPE, expectedWithName)), sharedUnnamed)
        }

    @Test
    fun aTrackWhoseFileThePhoneCouldNotKeepSaysItCannotBeShared() =
        runTest(StandardTestDispatcher()) {
            // The phone still holds the track of the last run: that one must not go out for this one.
            val kept = FakeKept(TrackFile.Read("old.gpx", unnamed), failingWrites = true)
            val files = files(kept) { TrackFile.Read("ride.gpx", gpx) }
            files.showKept()
            files.open("content://a")
            runCurrent()
            assertEquals("Ride", files.state.value?.title)
            val message = async { files.messages.first() }
            val shared = mutableListOf<SharedFile>()
            files.share { shared += it }
            runCurrent()
            assertEquals(TrackFiles.NOT_SHARED, message.await())
            assertEquals(emptyList(), shared)
        }

    @Test
    fun aShareRightAfterTheOpeningWaitsForTheFileToBeKept() =
        runTest(StandardTestDispatcher()) {
            val writing = CompletableDeferred<Unit>()
            val kept = FakeKept(TrackFile.Read("old.gpx", unnamed), writing = writing)
            val files = files(kept) { TrackFile.Read("ride.gpx", gpx) }
            files.open("content://a")
            runCurrent()
            val shared = mutableListOf<SharedFile>()
            files.share { shared += it }
            runCurrent()
            assertEquals(emptyList(), shared)
            writing.complete(Unit)
            runCurrent()
            assertEquals(listOf(SharedFile("Ride.gpx", GPX_MIME_TYPE, gpx)), shared)
        }

    @Test
    fun aSecondTapWhileTheFileIsReadSharesItOnce() =
        runTest(StandardTestDispatcher()) {
            val kept = FakeKept()
            val files = files(kept) { TrackFile.Read("ride.gpx", gpx) }
            files.open("content://a")
            runCurrent()
            kept.reading = CompletableDeferred()
            val shared = mutableListOf<SharedFile>()
            files.share { shared += it }
            runCurrent()
            files.share { shared += it }
            kept.reading.complete(Unit)
            runCurrent()
            assertEquals(1, shared.size)
            // Right after handover (within the 1 s cooldown), a second tap is still ignored.
            files.share { shared += it }
            runCurrent()
            assertEquals(1, shared.size)
            // After the cooldown, a tap shares it again.
            advanceTimeBy(SHARE_COOLDOWN_MS)
            runCurrent()
            files.share { shared += it }
            runCurrent()
            assertEquals(2, shared.size)
        }

    @Test
    fun aTrackClosedWhileItsFileIsReadIsNotShared() =
        runTest(StandardTestDispatcher()) {
            val kept = FakeKept()
            val files = files(kept) { TrackFile.Read("ride.gpx", gpx) }
            files.open("content://a")
            runCurrent()
            kept.reading = CompletableDeferred()
            val message = async { files.messages.first() }
            val shared = mutableListOf<SharedFile>()
            files.share { shared += it }
            runCurrent()
            files.close()
            kept.reading.complete(Unit)
            runCurrent()
            assertEquals(emptyList(), shared)
            // Nor does it say it could not be shared: the user closed it.
            assertTrue(message.isActive)
            message.cancel()
        }

    @Test
    fun aTrackClosedWhileItsFileIsParsedForShareIsNotShared() =
        runTest(StandardTestDispatcher()) {
            val parsing = HeldParsingDispatcher(StandardTestDispatcher(testScheduler))
            val files = files(FakeKept(), parsing = parsing) { TrackFile.Read("ride.gpx", unnamed) }
            files.open("content://a")
            runCurrent()
            parsing.paused = true
            val message = async { files.messages.first() }
            val shared = mutableListOf<SharedFile>()
            files.share(trimEnds = false) { shared += it }
            runCurrent()
            files.close()
            parsing.release()
            runCurrent()
            assertEquals(emptyList(), shared)
            assertTrue(message.isActive)
            message.cancel()
        }

    @Test
    fun aShortTrackClosedWhileTrimmedForShareSaysNothing() =
        runTest(StandardTestDispatcher()) {
            val shortGpx =
                """<gpx><trk><name>Short</name><trkseg><trkpt lat="1" lon="1"/><trkpt lat="1.001" lon="1"/></trkseg></trk></gpx>"""
            val parsing = HeldParsingDispatcher(StandardTestDispatcher(testScheduler))
            val files = files(FakeKept(), parsing = parsing) { TrackFile.Read("short.gpx", shortGpx) }
            files.open("content://short")
            runCurrent()
            parsing.paused = true
            val message = async { files.messages.first() }
            val shared = mutableListOf<SharedFile>()
            files.share(trimEnds = true) { shared += it }
            runCurrent()
            files.close()
            parsing.release()
            runCurrent()
            assertEquals(emptyList(), shared)
            assertTrue(message.isActive)
            message.cancel()
        }

    @Test
    fun aTrackReplacedWhileItsFileIsParsedForShareIsNotShared() =
        runTest(StandardTestDispatcher()) {
            val parsing = HeldParsingDispatcher(StandardTestDispatcher(testScheduler))
            var next = TrackFile.Read("first.gpx", unnamed)
            val files = files(FakeKept(), parsing = parsing) { next }
            files.open("content://first")
            runCurrent()
            parsing.paused = true
            val message = async { files.messages.first() }
            val shared = mutableListOf<SharedFile>()
            files.share(trimEnds = false) { shared += it }
            runCurrent()
            // Allow the replacement track to parse while the earlier share's trimGpxForShare stays held.
            parsing.paused = false
            next = TrackFile.Read("second.gpx", gpx)
            files.open("content://second")
            runCurrent()
            parsing.release()
            runCurrent()
            assertEquals("Ride", files.state.value?.title)
            assertEquals(emptyList(), shared)
            assertTrue(message.isActive)
            message.cancel()
        }

    @Test
    fun withoutAKeptFileNothingIsShared() =
        runTest(StandardTestDispatcher()) {
            val files = files { TrackFile.Read("ride.gpx", gpx) }
            assertFalse(files.canShare)
            files.open("content://a")
            runCurrent()
            val shared = mutableListOf<SharedFile>()
            files.share { shared += it }
            runCurrent()
            assertEquals(emptyList(), shared)
        }

    @Test
    fun openTextPrefersGivenNameComputesHashAndKeepsOriginalGpx() =
        runTest(StandardTestDispatcher()) {
            val kept = FakeKept()
            val files = files(kept) { TrackFile.Unreadable }
            files.openText(name = "Custom saved title", text = gpx, preferName = true)
            assertTrue(files.opening.value)
            runCurrent()
            assertFalse(files.opening.value)
            val open = assertNotNull(files.state.value)
            assertEquals("Custom saved title", open.title)
            assertNotNull(open.gpxHash)
            assertEquals(gpx, files.currentKeptGpx(open.openedAt))
        }

    @Test
    fun openingIsTrueWhileReadingTrackAndFalseAfterFinish() =
        runTest(StandardTestDispatcher()) {
            val gate = CompletableDeferred<Unit>()
            val files =
                files {
                    gate.await()
                    TrackFile.Read("ride.gpx", gpx)
                }
            assertFalse(files.opening.value)
            files.open("content://a")
            runCurrent()
            assertTrue(files.opening.value)
            gate.complete(Unit)
            runCurrent()
            assertEquals("Ride" to false, files.state.value?.title to files.opening.value)
        }

    @Test
    fun openedPrivateRouteSharedUncutIncludesTitleInsideGpxWithoutChangingKeptCopy() =
        runTest(StandardTestDispatcher()) {
            val baseTrack =
                OpenTrack(
                    track =
                        Track(
                            name = "Morning walk",
                            lines =
                                listOf(
                                    listOf(
                                        GeoPoint(47.3700, 8.5400),
                                        GeoPoint(47.3745, 8.5400),
                                        GeoPoint(47.3790, 8.5400),
                                    ),
                                ),
                        ),
                    title = "Morning walk",
                    openedAt = 1L,
                )
            val draft = assertNotNull(toPrivateRouteDraft(baseTrack))
            val renamedRecord =
                PrivateRouteRecord(
                    uri = "pubky://8pinbsp3/priv/maps/v1/posts/r1",
                    path = "/priv/maps/v1/posts/r1/e1.json",
                    id = "r1",
                    editId = "e1",
                    createdAtMs = 100L,
                    draft = draft.copy(name = "Renamed Evening Hike"),
                )
            val openedGpx = assertNotNull(privateRouteOpenedGpx(renamedRecord))
            assertNull(Gpx.read(openedGpx)?.name)

            val kept = FakeKept()
            val files = files(kept) { TrackFile.Unreadable }
            files.openText(name = renamedRecord.draft.name, text = openedGpx, preferName = true)
            runCurrent()

            val open = assertNotNull(files.state.value)
            assertEquals("Renamed Evening Hike", open.title)
            assertNull(open.track.name)
            assertEquals(gpxSha256(openedGpx), open.gpxHash)

            val shared = mutableListOf<SharedFile>()
            files.share(trimEnds = false) { shared += it }
            runCurrent()
            val file = shared.single()
            assertEquals("Renamed Evening Hike.gpx", file.name)
            assertEquals(GPX_MIME_TYPE, file.mimeType)
            assertEquals("Renamed Evening Hike", Gpx.read(file.text)?.name)
            assertTrue("<name>Renamed Evening Hike</name>" in file.text)
            assertTrue("<copyright author=\"OpenStreetMap contributors\">" in file.text)
            // Kept file stays unnamed so reopening and rename hash matching keep working.
            assertEquals(openedGpx, files.currentKeptGpx(open.openedAt))
            assertEquals(openedGpx, kept.file?.text)

            // After an app restart, sharing the kept private route uncut still includes the title.
            val restarted = files(FakeKept(kept.file)) { TrackFile.Unreadable }
            restarted.showKept()
            runCurrent()
            val restartedShared = mutableListOf<SharedFile>()
            restarted.share(trimEnds = false) { restartedShared += it }
            runCurrent()
            assertEquals(file, restartedShared.single())
        }

    @Test
    fun openedPlannedRouteSharedCutFromTheMapKeepsOpenStreetMapCreditAndAFileWithoutOneGetsNone() =
        runTest(StandardTestDispatcher()) {
            val line = listOf(GeoPoint(47.3700, 8.5400), GeoPoint(47.3745, 8.5400), GeoPoint(47.3790, 8.5400))
            // Routes opens a planned route kept on the phone with the GPX it was kept as.
            val planned = GpxWriter.track("Kunsthaus by bike", line, GpxWriter.OpenStreetMap)
            val files = files(FakeKept()) { TrackFile.Unreadable }
            files.openText(name = "Kunsthaus by bike", text = planned, preferName = true)
            runCurrent()
            assertEquals(
                GpxWriter.OpenStreetMap,
                files.state.value
                    ?.track
                    ?.copyright,
            )
            val shared = mutableListOf<SharedFile>()
            files.share(trimEnds = true) { shared += it }
            runCurrent()
            val cut = shared.single().text
            assertEquals(GpxWriter.OpenStreetMap, Gpx.read(cut)?.copyright)
            assertTrue("<copyright author=\"OpenStreetMap contributors\">" in cut)
            assertTrue(Gpx.read(cut)!!.length < Gpx.read(planned)!!.length - 300.0)

            // A file without a credit, as a recorded track's, gets none in its cut copy.
            val recorded = GpxWriter.track("Morning walk", line)
            val walk = files(FakeKept()) { TrackFile.Unreadable }
            walk.openText(name = "Morning walk", text = recorded)
            runCurrent()
            val walkShared = mutableListOf<SharedFile>()
            walk.share(trimEnds = true) { walkShared += it }
            runCurrent()
            assertFalse("<copyright" in walkShared.single().text)
        }

    @Test
    fun reverseAndSetModeUpdateTrackAndPersistAcrossRestartWithoutRefitting() =
        runTest(StandardTestDispatcher()) {
            val kept = FakeKept()
            val gpx =
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <gpx version="1.1"><trk><name>Ridge loop</name><trkseg>
                  <trkpt lat="47.00" lon="8.30" />
                  <trkpt lat="47.01" lon="8.31" />
                </trkseg></trk></gpx>
                """.trimIndent()
            val first = files(kept) { TrackFile.Unreadable }
            first.openText(name = "Ridge loop.gpx", text = gpx, mode = TravelMode.Walk)
            runCurrent()
            val opened = assertNotNull(first.state.value)
            assertEquals(TravelMode.Walk, opened.mode)
            assertFalse(opened.reversed)

            first.reverse()
            runCurrent()
            val reversed = assertNotNull(first.state.value)
            assertTrue(reversed.reversed)
            assertEquals(opened.openedAt, reversed.openedAt)
            assertEquals(
                47.01,
                reversed.track.lines
                    .single()
                    .first()
                    .lat,
                1e-6,
            )

            first.setMode(TravelMode.Bike)
            runCurrent()
            val updated = assertNotNull(first.state.value)
            assertEquals(TravelMode.Bike, updated.mode)
            assertTrue(updated.reversed)
            assertEquals(opened.openedAt, updated.openedAt)

            val restarted = files(FakeKept(kept.file)) { TrackFile.Unreadable }
            restarted.showKept()
            runCurrent()
            val restored = assertNotNull(restarted.state.value)
            assertEquals(TravelMode.Bike, restored.mode)
            assertTrue(restored.reversed)
            assertEquals(
                47.01,
                restored.track.lines
                    .single()
                    .first()
                    .lat,
                1e-6,
            )
        }
}
