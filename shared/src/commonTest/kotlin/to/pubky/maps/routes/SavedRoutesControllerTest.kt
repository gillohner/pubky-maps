package to.pubky.maps.routes

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import to.pubky.maps.TestClock
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.tracks.Gpx
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.tracks.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class SavedRoutesControllerTest {
    private val zurich = GeoPoint(47.3769, 8.5417)
    private val uetliberg = GeoPoint(47.3497, 8.4914)

    private class MemoryStore : SavedRoutesStore {
        val entries = linkedMapOf<String, Pair<SavedRoute, String>>()
        var gate: CompletableDeferred<Unit>? = null
        var failSaves = false
        var failRenames = false
        var failDeletes = false
        var missingRead = false

        override suspend fun list(): List<SavedRoute> {
            gate?.await()
            return entries.values.map { it.first }.sortedByDescending { it.savedAt }
        }

        override suspend fun readGpx(id: String): String? = if (missingRead) null else entries[id]?.second

        override suspend fun save(
            route: SavedRoute,
            gpxText: String,
        ) {
            if (failSaves) error("disk full")
            entries[route.id] = route to gpxText
        }

        override suspend fun rename(
            id: String,
            name: String,
        ) {
            if (failRenames) error("rename failed")
            val existing = entries[id] ?: return
            entries[id] = existing.first.copy(name = name) to existing.second
        }

        override suspend fun delete(id: String) {
            if (failDeletes) error("delete failed")
            entries.remove(id)
        }
    }

    private fun TestScope.controller(
        store: SavedRoutesStore = MemoryStore(),
        clock: TestClock = TestClock(),
    ) = SavedRoutesController(
        store = store,
        scope = backgroundScope,
        clock = clock,
        processing = StandardTestDispatcher(testScheduler),
    )

    private fun planned(): Directions =
        Directions(
            placeUri = "osm:node/1",
            place = uetliberg,
            mode = TravelMode.Walk,
            position = zurich,
            status = RouteStatus.Found(Route(listOf(zurich, uetliberg), seconds = 3600.0, meters = 5000.0), "s"),
        )

    @Test
    fun togglesPlannedRouteSavesRemovesAndRestoresViaUndo() =
        runTest(StandardTestDispatcher()) {
            val store = MemoryStore()
            val ctrl = controller(store)
            ctrl.load()
            runCurrent()

            val dir = planned()
            assertFalse(ctrl.isPlannedRouteSaved("Uetliberg", dir))

            val firstMsg = async { ctrl.mapMessages.first() }
            ctrl.toggleSavePlannedRoute("Uetliberg", dir)
            runCurrent()
            assertEquals("Kept “To Uetliberg on foot”", firstMsg.await().text)
            assertTrue(ctrl.isPlannedRouteSaved("Uetliberg", dir))
            assertEquals(1, ctrl.state.value.routes.size)

            // Second tap removes and provides Undo.
            val removeMsg = async { ctrl.mapMessages.first() }
            ctrl.toggleSavePlannedRoute("Uetliberg", dir)
            runCurrent()
            val msg = removeMsg.await()
            assertEquals("Removed “To Uetliberg on foot”", msg.text)
            assertFalse(ctrl.isPlannedRouteSaved("Uetliberg", dir))
            assertTrue(
                ctrl.state.value.routes
                    .isEmpty(),
            )

            msg.undo!!.invoke()
            runCurrent()
            assertTrue(ctrl.isPlannedRouteSaved("Uetliberg", dir))
            assertEquals(1, ctrl.state.value.routes.size)
        }

    @Test
    fun saveTrackUsesKeptGpxAndDedupesByHash() =
        runTest(StandardTestDispatcher()) {
            val fs = FakeFileSystem()
            val store = FileSavedRoutesStore(fs, { "/routes".toPath() }, StandardTestDispatcher(testScheduler))
            val ctrl = controller(store)
            ctrl.load()
            runCurrent()

            val rawGpx =
                "<gpx><trk><name>Ride</name><trkseg>" +
                    "<trkpt lat=\"47.37\" lon=\"8.54\"/><trkpt lat=\"47.35\" lon=\"8.49\"/>" +
                    "</trkseg></trk></gpx>"
            val open =
                OpenTrack(
                    track = Track(name = "Ride", lines = listOf(listOf(zurich, uetliberg))),
                    title = "Ride",
                    openedAt = 1L,
                    gpxHash = gpxSha256(rawGpx),
                )

            assertFalse(ctrl.isTrackSaved(open))
            ctrl.toggleSaveTrack(open) { rawGpx }
            runCurrent()
            assertTrue(ctrl.isTrackSaved(open))
            val savedId =
                ctrl.state.value.routes
                    .single()
                    .id
            assertEquals(rawGpx, store.readGpx(savedId))
        }

    @Test
    fun renameDeleteUndoShareWithCooldownAndOpenFromDisk() =
        runTest(StandardTestDispatcher()) {
            val store = MemoryStore()
            val ctrl = controller(store)
            ctrl.load()
            runCurrent()

            ctrl.toggleSavePlannedRoute("Uetliberg", planned())
            runCurrent()
            val id =
                ctrl.state.value.routes
                    .single()
                    .id

            ctrl.rename(id, "Sunday ridge walk")
            runCurrent()
            assertEquals(
                "Sunday ridge walk",
                ctrl.state.value.routes
                    .single()
                    .name,
            )

            // Share ignores a second tap during the 1 s cooldown.
            val shared = mutableListOf<SharedFile>()
            ctrl.share(id) { shared += it }
            runCurrent()
            ctrl.share(id) { shared += it }
            runCurrent()
            assertEquals(1, shared.size)
            assertEquals("Sunday ridge walk.gpx", shared.single().name)
            advanceTimeBy(1_100L)
            ctrl.share(id) { shared += it }
            runCurrent()
            assertEquals(2, shared.size)

            // Open hands renamed title + GPX text.
            var opened: Pair<String, String>? = null
            ctrl.open(id) { name, text -> opened = name to text }
            runCurrent()
            assertEquals("Sunday ridge walk", opened?.first)
            assertTrue(opened?.second?.contains("<trk>") == true)

            // Delete + Undo on screenMessages.
            val delMsg = async { ctrl.screenMessages.first() }
            ctrl.delete(id)
            runCurrent()
            val m = delMsg.await()
            assertEquals("Removed “Sunday ridge walk”", m.text)
            assertTrue(
                ctrl.state.value.routes
                    .isEmpty(),
            )
            m.undo!!.invoke()
            runCurrent()
            assertEquals(1, ctrl.state.value.routes.size)
        }

    @Test
    fun optimisticSaveWhileLoadIsPendingSurvivesMerge() =
        runTest(StandardTestDispatcher()) {
            val gate = CompletableDeferred<Unit>()
            val existing =
                SavedRoute(
                    id = "old",
                    name = "Old route",
                    kind = SavedRouteKind.Track,
                    meters = 1000.0,
                    savedAt = 5L,
                )
            val store =
                MemoryStore().apply {
                    entries["old"] = existing to "<gpx/>"
                    this.gate = gate
                }
            val ctrl = controller(store)
            ctrl.load()
            ctrl.toggleSavePlannedRoute("Uetliberg", planned())
            runCurrent()
            gate.complete(Unit)
            runCurrent()
            assertEquals(2, ctrl.state.value.routes.size)
            assertTrue(ctrl.state.value.loaded)
        }

    @Test
    fun enforcesMaxSavedRoutesLimit() =
        runTest(StandardTestDispatcher()) {
            val store = MemoryStore()
            for (i in 1..MAX_SAVED_ROUTES) {
                val id = "r$i"
                store.entries[id] =
                    SavedRoute(
                        id = id,
                        name = "Route $i",
                        kind = SavedRouteKind.Track,
                        meters = 1000.0,
                        savedAt = i.toLong(),
                    ) to "<gpx/>"
            }
            val ctrl = controller(store)
            ctrl.load()
            runCurrent()

            val msg = async { ctrl.mapMessages.first() }
            ctrl.toggleSavePlannedRoute("Uetliberg", planned())
            runCurrent()
            assertEquals(SavedRoutesController.LIMIT_REACHED, msg.await().text)
            assertEquals(MAX_SAVED_ROUTES, ctrl.state.value.routes.size)
        }

    @Test
    fun reportsStoreFailuresOnSaveRenameDeleteShareAndOpen() =
        runTest(StandardTestDispatcher()) {
            val store = MemoryStore()
            val existing =
                SavedRoute(
                    id = "r1",
                    name = "Ride",
                    kind = SavedRouteKind.Track,
                    meters = 1200.0,
                    savedAt = 10L,
                )
            store.entries["r1"] = existing to "<gpx/>"
            val ctrl = controller(store)
            ctrl.load()
            runCurrent()

            store.failSaves = true
            val saveErr = async { ctrl.mapMessages.first() }
            ctrl.toggleSavePlannedRoute("Uetliberg", planned())
            runCurrent()
            assertEquals(SavedRoutesController.SAVE_FAILED, saveErr.await().text)

            store.failRenames = true
            val renameErr = async { ctrl.screenMessages.first() }
            ctrl.rename("r1", "New name")
            runCurrent()
            assertEquals(SavedRoutesController.RENAME_FAILED, renameErr.await().text)
            assertEquals(
                "Ride",
                ctrl.state.value.routes
                    .single()
                    .name,
            )

            store.failDeletes = true
            val delErr = async { ctrl.screenMessages.first() }
            ctrl.delete("r1")
            runCurrent()
            assertEquals(SavedRoutesController.DELETE_FAILED, delErr.await().text)
            assertEquals(1, ctrl.state.value.routes.size)

            store.missingRead = true
            val shareErr = async { ctrl.screenMessages.first() }
            ctrl.share("r1") {}
            runCurrent()
            assertEquals(SavedRoutesController.READ_FAILED, shareErr.await().text)

            val openErr = async { ctrl.screenMessages.first() }
            ctrl.open("r1") { _, _ -> error("should not open") }
            runCurrent()
            assertEquals(SavedRoutesController.READ_FAILED, openErr.await().text)
        }

    @Test
    fun toggleSaveTrackUsesFallbackGpxWithoutBreakingDedup() =
        runTest(StandardTestDispatcher()) {
            val store = MemoryStore()
            val ctrl = controller(store)
            ctrl.load()
            runCurrent()

            val open =
                OpenTrack(
                    track = Track(name = "Morning walk", lines = listOf(listOf(zurich, uetliberg))),
                    title = "Morning walk",
                    openedAt = 1L,
                    gpxHash = "original-file-sha256",
                )
            ctrl.toggleSaveTrack(open) { null }
            runCurrent()
            assertTrue(ctrl.isTrackSaved(open))
            assertEquals(1, ctrl.state.value.routes.size)
            assertEquals(
                "original-file-sha256",
                ctrl.state.value.routes
                    .single()
                    .gpxHash,
            )
            val savedId =
                ctrl.state.value.routes
                    .single()
                    .id
            assertTrue(store.entries[savedId]?.second?.contains("Morning walk") == true)

            // Tapping again removes instead of creating a duplicate.
            ctrl.toggleSaveTrack(open) { null }
            runCurrent()
            assertFalse(ctrl.isTrackSaved(open))
            assertTrue(
                ctrl.state.value.routes
                    .isEmpty(),
            )
        }

    @Test
    fun failedUndoReportsErrorOnOriginatingStream() =
        runTest(StandardTestDispatcher()) {
            val store = MemoryStore()
            val ctrl = controller(store)
            ctrl.load()
            runCurrent()

            val mapMsgs = mutableListOf<SavedRouteMessage>()
            val screenMsgs = mutableListOf<SavedRouteMessage>()
            backgroundScope.launch { ctrl.mapMessages.collect { mapMsgs += it } }
            backgroundScope.launch { ctrl.screenMessages.collect { screenMsgs += it } }

            // Undo started from map removal reports failure on mapMessages, not screenMessages.
            val dir = planned()
            ctrl.toggleSavePlannedRoute("Uetliberg", dir)
            runCurrent()
            ctrl.toggleSavePlannedRoute("Uetliberg", dir)
            runCurrent()
            val mapUndo = mapMsgs.last().undo!!
            mapMsgs.clear()
            screenMsgs.clear()

            store.failSaves = true
            mapUndo.invoke()
            runCurrent()
            assertEquals(listOf(SavedRoutesController.SAVE_FAILED), mapMsgs.map { it.text })
            assertTrue(screenMsgs.isEmpty())

            // Undo started from Routes screen deletion reports failure on screenMessages, not mapMessages.
            store.failSaves = false
            ctrl.toggleSavePlannedRoute("Uetliberg", dir)
            runCurrent()
            val id =
                ctrl.state.value.routes
                    .single()
                    .id
            ctrl.delete(id)
            runCurrent()
            val screenUndo = screenMsgs.last().undo!!
            mapMsgs.clear()
            screenMsgs.clear()

            store.failSaves = true
            screenUndo.invoke()
            runCurrent()
            assertEquals(listOf(SavedRoutesController.SAVE_FAILED), screenMsgs.map { it.text })
            assertTrue(mapMsgs.isEmpty())
        }

    @Test
    fun savingAfterRestartNeverReusesExistingRouteIdWhenClockRepeats() =
        runTest(StandardTestDispatcher()) {
            val store = MemoryStore()
            val prior =
                SavedRoute(
                    id = "r-5000_1",
                    name = "Prior ride",
                    kind = SavedRouteKind.Track,
                    meters = 1200.0,
                    savedAt = 5000L,
                )
            val prior2 =
                SavedRoute(
                    id = "r-5000_2",
                    name = "Prior track",
                    kind = SavedRouteKind.Track,
                    meters = 1400.0,
                    savedAt = 5000L,
                )
            store.entries[prior.id] = prior to "<gpx>prior</gpx>"
            store.entries[prior2.id] = prior2 to "<gpx>prior2</gpx>"

            val ctrl = controller(store, TestClock(5000L))
            ctrl.load()
            runCurrent()

            ctrl.toggleSavePlannedRoute("Uetliberg", planned())
            runCurrent()

            val track =
                OpenTrack(
                    track = Track(name = "Morning walk", lines = listOf(listOf(zurich, uetliberg))),
                    title = "Morning walk",
                    openedAt = 1L,
                )
            ctrl.toggleSaveTrack(track) { null }
            runCurrent()

            assertEquals(
                setOf("r-5000_1", "r-5000_2", "r-5000_3", "r-5000_4"),
                ctrl.state.value.routes
                    .map { it.id }
                    .toSet(),
            )
            assertEquals("<gpx>prior</gpx>", store.readGpx("r-5000_1"))
            assertEquals("<gpx>prior2</gpx>", store.readGpx("r-5000_2"))
        }

    @Test
    fun cutShareFromPhoneRoutesKeepsOpenStreetMapCreditForPlannedRouteAndOmitsItForTrack() =
        runTest(StandardTestDispatcher()) {
            val store = MemoryStore()
            val ctrl = controller(store)
            ctrl.load()
            runCurrent()

            ctrl.toggleSavePlannedRoute("Uetliberg", planned())
            runCurrent()
            val plannedId =
                ctrl.state.value.routes
                    .single { it.kind == SavedRouteKind.Planned }
                    .id

            val recordedGpx =
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <gpx version="1.1" creator="Recorder">
                  <trk><name>Morning walk</name><trkseg>
                    <trkpt lat="47.3769" lon="8.5417"><time>2026-12-27T08:00:00Z</time></trkpt>
                    <trkpt lat="47.3497" lon="8.4914"><time>2026-12-27T09:00:00Z</time></trkpt>
                  </trkseg></trk>
                </gpx>
                """.trimIndent()
            val track =
                OpenTrack(
                    track = Track(name = "Morning walk", lines = listOf(listOf(zurich, uetliberg))),
                    title = "Morning walk",
                    openedAt = 1L,
                    gpxHash = gpxSha256(recordedGpx),
                )
            ctrl.toggleSaveTrack(track) { recordedGpx }
            runCurrent()
            val trackId =
                ctrl.state.value.routes
                    .single { it.kind == SavedRouteKind.Track }
                    .id

            val shared = mutableListOf<SharedFile>()
            ctrl.share(plannedId, trimEnds = true) { shared += it }
            runCurrent()
            assertEquals(1, shared.size)
            val cutPlanned = shared.single().text
            val fullMeters = distanceMeters(zurich, uetliberg)
            val parsedPlanned = assertNotNull(Gpx.read(cutPlanned))
            assertEquals(fullMeters - 400.0, parsedPlanned.length, 3.0)
            assertTrue("<copyright author=\"OpenStreetMap contributors\">" in cutPlanned)
            assertTrue("<license>https://opendatacommons.org/licenses/odbl/</license>" in cutPlanned)

            advanceTimeBy(1_100L)
            ctrl.share(trackId, trimEnds = true) { shared += it }
            runCurrent()
            assertEquals(2, shared.size)
            val cutTrack = shared.last().text
            val parsedTrack = assertNotNull(Gpx.read(cutTrack))
            assertEquals(fullMeters - 400.0, parsedTrack.length, 3.0)
            assertFalse("<copyright" in cutTrack)

            advanceTimeBy(1_100L)
            ctrl.share(plannedId, trimEnds = false) { shared += it }
            runCurrent()
            assertEquals(3, shared.size)
            assertTrue("<copyright author=\"OpenStreetMap contributors\">" in shared.last().text)
        }

    @Test
    fun openRouteReturnsSavedTravelModeForPlannedAndNullForTrack() =
        runTest(StandardTestDispatcher()) {
            val ctrl = controller(MemoryStore())
            ctrl.load()
            runCurrent()
            ctrl.toggleSavePlannedRoute("Uetliberg", planned().copy(mode = TravelMode.Bike))
            runCurrent()
            val plannedId =
                ctrl.state.value.routes
                    .single()
                    .id

            var openedPlannedMode: TravelMode? = TravelMode.Car
            var openedPlannedName: String? = null
            ctrl.openRoute(plannedId) { name, _, mode ->
                openedPlannedName = name
                openedPlannedMode = mode
            }
            runCurrent()
            assertEquals("To Uetliberg by bike", openedPlannedName)
            assertEquals(TravelMode.Bike, openedPlannedMode)

            val trackGpx =
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <gpx version="1.1"><trk><name>Trail</name><trkseg>
                  <trkpt lat="47.3769" lon="8.5417" />
                  <trkpt lat="47.3497" lon="8.4914" />
                </trkseg></trk></gpx>
                """.trimIndent()
            val track =
                OpenTrack(
                    track = Track(name = "Trail", lines = listOf(listOf(zurich, uetliberg))),
                    title = "Trail",
                    openedAt = 1L,
                    gpxHash = gpxSha256(trackGpx),
                )
            ctrl.toggleSaveTrack(track) { trackGpx }
            runCurrent()
            val trackId =
                ctrl.state.value.routes
                    .single { it.kind == SavedRouteKind.Track }
                    .id

            var openedTrackMode: TravelMode? = TravelMode.Car
            ctrl.openRoute(trackId) { _, _, mode ->
                openedTrackMode = mode
            }
            runCurrent()
            assertNull(openedTrackMode)
        }
}
