package to.pubky.maps.routes

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.account.CoreFailure
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.config.AppSettings
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.tracks.Gpx
import to.pubky.maps.tracks.GpxWaypoint
import to.pubky.maps.tracks.GpxWriter
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.tracks.Track
import to.pubky.maps.tracks.Waypoint
import to.pubky.maps.tracks.canTrimGpxEnds
import to.pubky.maps.tracks.filterWaypointsOutsideTrimmedEnds
import to.pubky.maps.tracks.trimGpxForShare
import to.pubky.maps.tracks.trimLineEnds
import to.pubky.maps.tracks.trimPlannedRouteForShare
import to.pubky.maps.write.BuiltPhotoSet
import to.pubky.maps.write.BuiltWrite
import to.pubky.maps.write.CollectionRevision
import to.pubky.maps.write.Kept
import to.pubky.maps.write.ListScan
import to.pubky.maps.write.MemoryOutboxFiles
import to.pubky.maps.write.MemoryPhoneStore
import to.pubky.maps.write.MemoryWriteStore
import to.pubky.maps.write.NoWebPages
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.PhotoAttachmentInput
import to.pubky.maps.write.PrivateRouteScanResult
import to.pubky.maps.write.PubkyWrites
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.write.WriteController
import to.pubky.maps.write.WriteMessage
import to.pubky.maps.write.WriteOp
import to.pubky.maps.write.decodeOutboxOp
import to.pubky.maps.write.encodeOutboxOp
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class PrivateRoutesTest {
    private val me = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"

    @Test
    fun polyline5RoundTripsKnownExampleAndRejectsInvalidStrings() {
        val encoded = "_p~iF~ps|U_ulLnnqC_mqNvxq`@"
        val decoded = assertNotNull(Polyline5.decodeOrNull(encoded))
        assertEquals(
            listOf(
                GeoPoint(38.5, -120.2),
                GeoPoint(40.7, -120.95),
                GeoPoint(43.252, -126.453),
            ),
            decoded,
        )
        assertEquals(encoded, Polyline5.encode(decoded))
        assertNull(Polyline5.decodeOrNull(""))
        assertNull(Polyline5.decodeOrNull("_p~iF~ps|U"))
        assertNull(Polyline5.decodeOrNull("abc!def"))
        val three = Polyline5.encode(listOf(GeoPoint(47.0, 8.0), GeoPoint(47.1, 8.1), GeoPoint(47.2, 8.2)))
        assertEquals(3, Polyline5.decodeOrNull(three)?.size)
        assertNull(Polyline5.decodeOrNull(three, maxPoints = 2), "a line past the point limit is refused")
    }

    @Test
    fun trimLineEndsAndGpxCut200mFromBothEndsAndRemoveEndpointWaypoints() {
        // ~1.0 km line going north along 8.5400 (0.009 deg ~ 1000 m).
        val start = GeoPoint(47.3700, 8.5400)
        val mid = GeoPoint(47.3745, 8.5400)
        val end = GeoPoint(47.3790, 8.5400)
        assertTrue(canTrimGpxEnds(listOf(listOf(start, mid, end))))

        val trimmed = trimLineEnds(listOf(listOf(start, mid, end)))
        assertEquals(1, trimmed.size)
        val origLen = distanceMeters(start, end)
        val newLen = distanceMeters(trimmed[0].first(), trimmed[0].last())
        assertEquals(origLen - 400.0, newLen, 2.0)

        val rawGpx =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1" creator="Recorder">
              <wpt lat="47.3701" lon="8.5400"><name>Home</name></wpt>
              <wpt lat="47.3745" lon="8.5400"><name>Viewpoint</name></wpt>
              <wpt lat="47.3789" lon="8.5400"><name>Work</name></wpt>
              <trk><name>Commute</name><trkseg>
                <trkpt lat="47.3700" lon="8.5400"><time>2026-12-27T08:00:00Z</time></trkpt>
                <trkpt lat="47.3745" lon="8.5400"><time>2026-12-27T08:05:00Z</time></trkpt>
                <trkpt lat="47.3790" lon="8.5400"><time>2026-12-27T08:10:00Z</time></trkpt>
              </trkseg></trk>
            </gpx>
            """.trimIndent()

        // Untrimmed keeps raw GPX untouched (including timestamps and Home/Work waypoints).
        assertEquals(rawGpx, trimGpxForShare(rawGpx, "Commute", trimEnds = false))

        // Trimmed drops Home/Work within 200 m of endpoints, keeps Viewpoint, and shortens line by ~400 m.
        val cutGpx = assertNotNull(trimGpxForShare(rawGpx, "Commute", trimEnds = true))
        val parsedCut = assertNotNull(Gpx.read(cutGpx))
        assertEquals(listOf("Viewpoint"), parsedCut.waypoints.map { it.name })
        assertEquals(origLen - 400.0, parsedCut.length, 3.0)
        assertFalse("<copyright" in cutGpx)

        // Passing OpenStreetMap's copyright keeps the ODbL credit on cut planned routes.
        val cutPlannedGpx =
            assertNotNull(trimGpxForShare(rawGpx, "Commute", trimEnds = true, copyright = GpxWriter.OpenStreetMap))
        assertTrue("<copyright author=\"OpenStreetMap contributors\">" in cutPlannedGpx)
        assertTrue("<license>https://opendatacommons.org/licenses/odbl/</license>" in cutPlannedGpx)

        // Too-short track cannot trim 200 m from both ends and refuses to fall back to untrimmed coordinates.
        val shortA = GeoPoint(47.3700, 8.5400)
        val shortB = GeoPoint(47.3720, 8.5400) // ~222 m
        assertFalse(canTrimGpxEnds(listOf(listOf(shortA, shortB))))
        assertTrue(trimLineEnds(listOf(listOf(shortA, shortB))).isEmpty())
        val shortGpx =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <gpx version="1.1"><trk><name>Short</name><trkseg>
              <trkpt lat="47.3700" lon="8.5400"/><trkpt lat="47.3720" lon="8.5400"/>
            </trkseg></trk></gpx>
            """.trimIndent()
        assertNull(trimGpxForShare(shortGpx, "Short", trimEnds = true))
        assertNull(trimPlannedRouteForShare(listOf(shortA, shortB), emptyList(), trimEnds = true))
    }

    @Test
    fun privateRoutesSyncThroughOutboxSupportRenameShareTrimDeleteUndoAndClearWhenOff() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fs = FakeFileSystem()
            val cache = FilePrivateRouteCache(fs, { "/cache/private-routes.json".toPath() })
            val phoneRoutes = InMemoryRoutesStore()
            val fakeWrites = FakePrivateRouteWrites(me)
            var typedPostsOn = true
            val accountState =
                MutableStateFlow<AccountState>(
                    AccountState.SignedIn(
                        user = AccountUser(me, "Ada", null),
                        cached = CachedAccount(me, "Ada", null, emptyList(), emptyList()),
                        connection = Connection.Offline,
                        typedPostsGranted = true,
                        privateRoutesGranted = true,
                    ),
                )
            val writes =
                WriteController(
                    writes = { fakeWrites },
                    store = MemoryWriteStore(),
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = accountState,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = typedPostsOn) },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_795_608_000_000L },
                    webPages = NoWebPages,
                    privateRouteCache = cache,
                    privateRoutesEnabled = { typedPostsOn },
                )
            val savedController =
                SavedRoutesController(
                    store = phoneRoutes,
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = dispatcher,
                    privateRoutes =
                        writeControllerPrivateRoutesBridge(
                            writes = { writes },
                            accountState = { accountState.value },
                            settings = { AppSettings(typedPosts = typedPostsOn) },
                        ),
                )
            savedController.load()
            runCurrent()

            // Saving a planned route while offline queues privately with pending = true.
            val dir =
                Directions(
                    placeUri = "https://www.openstreetmap.org/node/42",
                    place = GeoPoint(47.3820, 8.5400),
                    mode = TravelMode.Bike,
                    position = GeoPoint(47.3700, 8.5400),
                    status =
                        RouteStatus.Found(
                            Route(
                                points =
                                    listOf(
                                        GeoPoint(47.3700, 8.5400),
                                        GeoPoint(47.3760, 8.5400),
                                        GeoPoint(47.3820, 8.5400),
                                    ),
                                seconds = 300.0,
                                meters = 1_400.0,
                            ),
                            server = "s",
                        ),
                )
            savedController.toggleSavePlannedRoute("Kunsthaus", dir)
            runCurrent()

            val pending = savedController.state.value.routes
            assertEquals(1, pending.size)
            assertEquals(Kept.Private, pending[0].kept)
            assertTrue(pending[0].pending)
            // Start and destination endpoints do not count as intermediate stops on A->B routes.
            assertEquals(0, pending[0].waypointsCount)
            assertTrue(savedController.isPlannedRouteSaved("Kunsthaus", dir))

            // Coming online sends to /priv/maps/v1/posts/, caches, and clears pending.
            accountState.value =
                (accountState.value as AccountState.SignedIn).copy(connection = Connection.Online)
            writes.flush()
            runCurrent()

            val synced = savedController.state.value.routes
            assertEquals(1, synced.size)
            assertFalse(synced[0].pending)
            assertEquals(1, fakeWrites.stored.size)
            assertEquals(1, cache.read().size)

            // Renaming writes a new version on the homeserver.
            savedController.rename(synced[0].id, "Sunday cycle")
            runCurrent()
            assertEquals(
                "Sunday cycle",
                savedController.state.value.routes[0]
                    .name,
            )
            assertEquals(
                "Sunday cycle",
                fakeWrites.stored.values
                    .single()
                    .draft.name,
            )

            // Sharing with trimEnds = true cuts 200 m from both ends of the reconstructed GPX.
            val sharedFiles = mutableListOf<SharedFile>()
            savedController.share(synced[0].id, trimEnds = true) { sharedFiles += it }
            runCurrent()
            assertEquals(1, sharedFiles.size)
            val cutTrack = assertNotNull(Gpx.read(sharedFiles[0].text))
            assertEquals(distanceMeters(GeoPoint(47.3700, 8.5400), GeoPoint(47.3820, 8.5400)) - 400.0, cutTrack.length, 3.0)

            // Turning Experimental off hides private routes and clears the disk cache, while phone-only stays.
            savedController.toggleSaveTrack(
                OpenTrack(Track("Local wpts", emptyList(), waypoints = listOf(Waypoint("A", GeoPoint(47.37, 8.54)))), "Local wpts", 1L),
            ) { null }
            runCurrent()
            assertEquals(2, savedController.state.value.routes.size)

            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            runCurrent()
            assertEquals(1, savedController.state.value.routes.size)
            assertEquals(
                Kept.Phone,
                savedController.state.value.routes[0]
                    .kept,
            )
            assertTrue(cache.read().isEmpty())

            // Turning Experimental back on refreshes from the homeserver, and deleting + Undo restores it.
            typedPostsOn = true
            writes.setTypedPostsEnabled(true)
            runCurrent()
            assertEquals(2, savedController.state.value.routes.size)

            val privateId =
                savedController.state.value.routes
                    .first { it.kept == Kept.Private }
                    .id
            val deleteMsg = async { savedController.screenMessages.first() }
            savedController.delete(privateId)
            runCurrent()
            assertEquals(1, savedController.state.value.routes.size)
            assertTrue(fakeWrites.stored.isEmpty())

            val undoAction = assertNotNull(deleteMsg.await().undo)
            undoAction.invoke()
            runCurrent()
            assertEquals(2, savedController.state.value.routes.size)
            assertEquals(1, fakeWrites.stored.size)
        }

    @Test
    fun signedOutOrTypedPostsOffStoresRoutesOnPhoneOnly() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val phoneRoutes = InMemoryRoutesStore()
            var saveCalled = 0
            val emptyRemote = MutableStateFlow<List<OwnPrivateRoute>>(emptyList())
            var allowPrivate = false
            val savedController =
                SavedRoutesController(
                    store = phoneRoutes,
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = dispatcher,
                    privateRoutes =
                        object : PrivateRoutesBridge {
                            override val routes: StateFlow<List<OwnPrivateRoute>> = emptyRemote
                            override val account: StateFlow<String?> = MutableStateFlow(me)

                            override fun canSavePrivate(): Boolean = allowPrivate

                            override fun save(
                                draft: PrivateRouteDraft,
                                expectedAccount: String,
                                routeSignature: String?,
                                gpxHash: String?,
                                onQueued: (SavedRoute?) -> Unit,
                            ) {
                                saveCalled++
                                onQueued(null)
                            }

                            override fun rename(
                                uri: String,
                                name: String,
                            ) {}

                            override fun delete(
                                uri: String,
                                name: String,
                            ) {}

                            override fun refresh() {}
                        },
                )
            savedController.load()
            runCurrent()

            val dir =
                Directions(
                    placeUri = "https://www.openstreetmap.org/node/42",
                    place = GeoPoint(47.3820, 8.5400),
                    mode = TravelMode.Walk,
                    position = GeoPoint(47.3700, 8.5400),
                    status =
                        RouteStatus.Found(
                            Route(listOf(GeoPoint(47.3700, 8.5400), GeoPoint(47.3820, 8.5400)), seconds = 600.0, meters = 1_300.0),
                            server = "s",
                        ),
                )
            savedController.toggleSavePlannedRoute("Kunsthaus", dir)
            runCurrent()

            assertEquals(0, saveCalled)
            assertEquals(1, savedController.state.value.routes.size)
            assertEquals(
                Kept.Phone,
                savedController.state.value.routes[0]
                    .kept,
            )
        }

    @Test
    fun writeOpPrivateRouteVariantsRoundTripThroughOutboxJson() {
        val draft =
            PrivateRouteDraft(
                name = "Loop",
                activity = PrivateRouteActivity.Hiking,
                waypoints = listOf(PrivateRouteWaypoint("geo:47.37,8.54", "Start"), PrivateRouteWaypoint("geo:47.38,8.54", "End")),
                line = Polyline5.encode(listOf(GeoPoint(47.37, 8.54), GeoPoint(47.38, 8.54))),
                distanceMeters = 1_100L,
                ascentMeters = 45L,
                descentMeters = 10L,
                durationSeconds = 900L,
                recorded = true,
            )
        val ops =
            listOf(
                WriteOp.SavePrivateRoute(
                    draft = draft,
                    at = 1_795_608_000_000L,
                    path = "/priv/maps/v1/posts/001/002.json",
                    uri = "pubky://$me/priv/maps/v1/posts/001",
                    json = "{\"name\":\"Loop\"}",
                    routeSignature = "sig",
                    gpxHash = "hash",
                ),
                WriteOp.RenamePrivateRoute(uri = "pubky://$me/priv/maps/v1/posts/001", name = "Renamed Loop"),
                WriteOp.DeletePrivateRoute(uri = "pubky://$me/priv/maps/v1/posts/001", name = "Renamed Loop"),
            )
        ops.forEach { op ->
            assertEquals(op, decodeOutboxOp(encodeOutboxOp(op)))
        }
    }

    @Test
    fun intermediateOsmStopSurvivesDraftAndGpxAndColdStartSettingsEnableLoadsCache() =
        runTest(StandardTestDispatcher()) {
            val stopDir =
                Directions(
                    placeUri = "https://www.openstreetmap.org/node/42",
                    place = GeoPoint(47.3820, 8.5400),
                    mode = TravelMode.Bike,
                    position = GeoPoint(47.3700, 8.5400),
                    stops =
                        listOf(
                            RouteStop(
                                placeUri = "https://www.openstreetmap.org/node/99",
                                name = "Bakery",
                                point = GeoPoint(47.3760, 8.5400),
                            ),
                        ),
                    status =
                        RouteStatus.Found(
                            Route(
                                points =
                                    listOf(
                                        GeoPoint(47.3700, 8.5400),
                                        GeoPoint(47.3760, 8.5400),
                                        GeoPoint(47.3820, 8.5400),
                                    ),
                                seconds = 420.0,
                                meters = 1_500.0,
                            ),
                            server = "s",
                        ),
                )
            val draft = assertNotNull(toPrivateRouteDraft("Kunsthaus", stopDir))
            val rec =
                PrivateRouteRecord(
                    uri = "pubky://$me/priv/maps/v1/posts/r9",
                    path = "/priv/maps/v1/posts/r9/e1.json",
                    id = "r9",
                    editId = "e1",
                    createdAtMs = 1_795_608_000_000L,
                    draft = draft,
                )
            val row = privateRouteToSavedRoute(rec, pending = false)
            assertEquals(1, row.waypointsCount)
            val gpxText = assertNotNull(privateRouteToGpx(rec, trimEnds = false))
            val parsedGpx = assertNotNull(Gpx.read(gpxText))
            assertEquals(listOf("Bakery"), parsedGpx.waypoints.map { it.name })

            // Simulate DataStore initially unset/false when SignedIn arrives offline, then DataStore emits true.
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fs = FakeFileSystem()
            val cache = FilePrivateRouteCache(fs, { "/cache/private-routes.json".toPath() })
            cache.replace(listOf(rec))
            var enabled = false
            val accountState =
                MutableStateFlow<AccountState>(
                    AccountState.SignedIn(
                        user = AccountUser(me, "Ada", null),
                        cached = CachedAccount(me, "Ada", null, emptyList(), emptyList()),
                        connection = Connection.Offline,
                        typedPostsGranted = true,
                        privateRoutesGranted = true,
                    ),
                )
            val writes =
                WriteController(
                    writes = { FakePrivateRouteWrites(me) },
                    store = MemoryWriteStore(),
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = accountState,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = enabled) },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_795_608_000_000L },
                    webPages = NoWebPages,
                    privateRouteCache = cache,
                    privateRoutesEnabled = { enabled },
                )
            runCurrent()
            assertTrue(writes.privateRoutes.value.isEmpty())

            // Direct savePrivateRoute refuses while Experimental is off.
            var rejected: SavedRoute? = row
            writes.savePrivateRoute(draft, me) { rejected = it }
            runCurrent()
            assertNull(rejected)

            // Once DataStore emits typedPosts = true, cached private routes load even while offline.
            enabled = true
            writes.setTypedPostsEnabled(true)
            runCurrent()
            assertEquals(listOf(rec.uri), writes.privateRoutes.value.map { it.record.uri })
        }

    @Test
    fun trimLineEndsHandlesStartJitterLoopsAndMiddlePasses() {
        val door = GeoPoint(47.3700, 8.5400)
        // 1) 300 m of GPS jitter within 30 m of the start, then 1 km straight north.
        val jitter =
            List(16) { idx ->
                val latOffset = if (idx % 2 == 0) 0.0 else 0.00020 // ~22 m
                GeoPoint(door.lat + latOffset, door.lon)
            }
        val northEnd = GeoPoint(47.3790, 8.5400) // ~1001 m north
        val jitterTrack = jitter + listOf(GeoPoint(47.3745, 8.5400), northEnd)
        val trimmedJitter = trimLineEnds(listOf(jitterTrack))
        assertEquals(1, trimmedJitter.size)
        for (pt in trimmedJitter.flatten()) {
            assertTrue(distanceMeters(pt, door) > 200.0, "dist from start=${distanceMeters(pt, door)}")
            assertTrue(distanceMeters(pt, northEnd) > 200.0, "dist from end=${distanceMeters(pt, northEnd)}")
        }

        // 2a) Loop staying within 150 m of the door (> 400 m long total) leaves nothing outside the 200 m circle.
        val loopCornerA = GeoPoint(47.3712, 8.5400) // ~133 m N
        val loopCornerB = GeoPoint(47.3712, 8.5415) // ~174 m NE
        val loopCornerC = GeoPoint(47.3700, 8.5415) // ~113 m E
        val smallLoop = listOf(door, loopCornerA, loopCornerB, loopCornerC, door)
        assertFalse(canTrimGpxEnds(listOf(smallLoop)))
        assertTrue(trimLineEnds(listOf(smallLoop)).isEmpty())

        // 2b) Large loop starting and ending at the exact same door keeps middle outside 200 m from door.
        val northPeak = GeoPoint(47.3780, 8.5400) // ~890 m N
        val eastPeak = GeoPoint(47.3780, 8.5450)
        val largeLoop = listOf(door, northPeak, eastPeak, door)
        assertTrue(canTrimGpxEnds(listOf(largeLoop)))
        val trimmedLargeLoop = trimLineEnds(listOf(largeLoop))
        assertEquals(1, trimmedLargeLoop.size)
        for (pt in trimmedLargeLoop.flatten()) {
            assertTrue(distanceMeters(pt, door) > 200.0, "loop pt too close to door: ${distanceMeters(pt, door)}")
        }

        // 3) Track passing the start again in the middle splits into two segments with a gap across the 200 m circle.
        val farNorth = GeoPoint(47.3770, 8.5400) // ~778 m N
        val farSouth = GeoPoint(47.3630, 8.5400) // ~778 m S
        val figureTrack = listOf(door, farNorth, door, farSouth)
        val trimmedMiddle = trimLineEnds(listOf(figureTrack))
        assertEquals(2, trimmedMiddle.size, "expected 2 segments with a gap around the start circle")
        for (seg in trimmedMiddle) {
            for (pt in seg) {
                assertTrue(distanceMeters(pt, door) > 200.0, "point inside start circle: ${distanceMeters(pt, door)}")
                assertTrue(distanceMeters(pt, farSouth) > 200.0, "point inside end circle: ${distanceMeters(pt, farSouth)}")
            }
            seg.zipWithNext { a, b ->
                val mid = GeoPoint((a.lat + b.lat) / 2.0, (a.lon + b.lon) / 2.0)
                assertTrue(distanceMeters(mid, door) > 200.0, "chord crosses inside start circle")
            }
        }
        // Multi-segment GPX reconstruction from a stored polyline also preserves the gap across the start circle.
        val polyRec =
            PrivateRouteRecord(
                uri = "pubky://$me/priv/maps/v1/posts/r_mid",
                path = "/priv/maps/v1/posts/r_mid/e1.json",
                id = "r_mid",
                editId = "e1",
                createdAtMs = 1L,
                draft =
                    PrivateRouteDraft(
                        name = "Figure pass",
                        activity = PrivateRouteActivity.Hiking,
                        waypoints =
                            listOf(
                                PrivateRouteWaypoint("geo:47.37,8.54", "Start"),
                                PrivateRouteWaypoint("geo:47.363,8.54", "End"),
                            ),
                        line = Polyline5.encode(figureTrack),
                        recorded = true,
                    ),
            )
        val gpxCut = assertNotNull(privateRouteToGpx(polyRec, trimEnds = true))
        val parsedCut = assertNotNull(Gpx.read(gpxCut))
        assertEquals(2, parsedCut.lines.size)
        for (pt in parsedCut.lines.flatten()) {
            assertTrue(distanceMeters(pt, door) > 200.0)
            assertTrue(distanceMeters(pt, farSouth) > 200.0)
        }
    }

    @Test
    fun canTrimEndsOnRowIsComputedOnFullGeometryAndBackfilledOnDisk() =
        runTest(StandardTestDispatcher()) {
            val door = GeoPoint(47.3700, 8.5400)
            val far = GeoPoint(47.3745, 8.5400) // ~500 m N
            // 100 points: 49 near door, index 49 jumps 500 m N (skipped by 48-point downsample), 50 back at door.
            val points =
                List(100) { idx ->
                    when {
                        idx == 49 -> far
                        else -> GeoPoint(door.lat + (idx % 2) * 0.00002, door.lon)
                    }
                }
            val openTrack =
                OpenTrack(
                    track = Track(name = "Hidden spike", lines = listOf(points)),
                    title = "Hidden spike",
                    openedAt = 1L,
                )
            val gpxText = fallbackGpxForTrack(openTrack)
            val row = savedRouteFromTrack("r_spike", openTrack, gpxText, 100L)
            assertFalse(canTrimGpxEnds(row.previewLines), "48-point preview misses the 500 m excursion")
            assertEquals(true, row.canTrimEnds, "full geometry recognizes trim eligibility")

            val rec =
                PrivateRouteRecord(
                    uri = "pubky://$me/priv/maps/v1/posts/r_spike",
                    path = "/priv/maps/v1/posts/r_spike/e1.json",
                    id = "r_spike",
                    editId = "e1",
                    createdAtMs = 100L,
                    draft = assertNotNull(toPrivateRouteDraft(openTrack)),
                )
            assertEquals(true, privateRouteToSavedRoute(rec).canTrimEnds)

            // Legacy index.json without canTrimEnds backfills on load from <id>.gpx on io dispatcher.
            val fs = FakeFileSystem()
            val dir = "/legacy-routes".toPath()
            fs.createDirectories(dir)
            fs.write(dir / "legacy1.gpx") { writeUtf8(gpxText) }
            fs.write(dir / "index.json") {
                writeUtf8(
                    """{"version":1,"routes":[{"id":"legacy1","name":"Legacy","kind":"Track","meters":1000.0,"savedAt":50}]}""",
                )
            }
            val store = FileSavedRoutesStore(fs, { dir }, StandardTestDispatcher(testScheduler))
            val loaded = store.list().single()
            assertEquals(true, loaded.canTrimEnds)
        }

    @Test
    fun rapidDoubleTapOnKeepRouteOrTrackCreatesOnlyOnePrivateRoute() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val store = InMemoryRoutesStore()
            val remoteFlow = MutableStateFlow<List<OwnPrivateRoute>>(emptyList())
            val pendingCallbacks = mutableListOf<Pair<PrivateRouteDraft, (SavedRoute?) -> Unit>>()
            var saveCalls = 0
            val ctrl =
                SavedRoutesController(
                    store = store,
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = dispatcher,
                    privateRoutes =
                        object : PrivateRoutesBridge {
                            override val routes: StateFlow<List<OwnPrivateRoute>> = remoteFlow
                            override val account: StateFlow<String?> = MutableStateFlow(me)

                            override fun canSavePrivate(): Boolean = true

                            override fun save(
                                draft: PrivateRouteDraft,
                                expectedAccount: String,
                                routeSignature: String?,
                                gpxHash: String?,
                                onQueued: (SavedRoute?) -> Unit,
                            ) {
                                saveCalls++
                                pendingCallbacks += draft to onQueued
                            }

                            override fun rename(
                                uri: String,
                                name: String,
                            ) {}

                            override fun delete(
                                uri: String,
                                name: String,
                            ) {}

                            override fun refresh() {}
                        },
                )
            ctrl.load()
            runCurrent()

            val dir =
                Directions(
                    placeUri = "https://www.openstreetmap.org/node/42",
                    place = GeoPoint(47.3820, 8.5400),
                    mode = TravelMode.Bike,
                    position = GeoPoint(47.3700, 8.5400),
                    status =
                        RouteStatus.Found(
                            Route(listOf(GeoPoint(47.3700, 8.5400), GeoPoint(47.3820, 8.5400)), 300.0, 1400.0),
                            "s",
                        ),
                )
            ctrl.toggleSavePlannedRoute("Kunsthaus", dir)
            ctrl.toggleSavePlannedRoute("Kunsthaus", dir)
            runCurrent()
            assertEquals(1, saveCalls, "rapid second tap on Keep route must not queue twice")

            val (savedDraft, cb) = pendingCallbacks.single()
            val rec =
                PrivateRouteRecord(
                    uri = "pubky://$me/priv/maps/v1/posts/r_1",
                    path = "/priv/maps/v1/posts/r_1/e1.json",
                    id = "r_1",
                    editId = "e1",
                    createdAtMs = 1L,
                    draft = savedDraft,
                    routeSignature = plannedRouteSignature("Kunsthaus", dir),
                )
            remoteFlow.value = listOf(OwnPrivateRoute(rec, pending = true))
            cb(privateRouteToSavedRoute(rec, pending = true))
            runCurrent()
            assertEquals(1, ctrl.state.value.routes.size)

            pendingCallbacks.clear()
            saveCalls = 0
            val trackGpx =
                "<gpx><trk><name>Hike</name><trkseg>" +
                    "<trkpt lat=\"47.3700\" lon=\"8.5400\"/><trkpt lat=\"47.3820\" lon=\"8.5400\"/>" +
                    "</trkseg></trk></gpx>"
            val openTrack =
                OpenTrack(
                    track = assertNotNull(Gpx.read(trackGpx)),
                    title = "Hike",
                    openedAt = 5L,
                    gpxHash = gpxSha256(trackGpx),
                )
            ctrl.toggleSaveTrack(openTrack) { trackGpx }
            ctrl.toggleSaveTrack(openTrack) { trackGpx }
            runCurrent()
            assertEquals(1, saveCalls, "rapid second tap on Keep track must not queue twice")
        }

    @Test
    fun privateRouteDecodingRunsOnProcessingDispatcherAndSkipsUnchangedRecords() =
        runTest(StandardTestDispatcher()) {
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val processingDispatcher = StandardTestDispatcher(testScheduler)
            val remoteFlow = MutableStateFlow<List<OwnPrivateRoute>>(emptyList())
            var decodeCalls = 0
            val observedInterceptors = mutableListOf<ContinuationInterceptor?>()

            fun routeRecord(
                id: String,
                name: String,
                latShift: Double = 0.0,
            ) = PrivateRouteRecord(
                uri = "pubky://$me/priv/maps/v1/posts/$id",
                path = "/priv/maps/v1/posts/$id/e1.json",
                id = id,
                editId = "e1",
                createdAtMs = 1_000L,
                draft =
                    PrivateRouteDraft(
                        name = name,
                        activity = PrivateRouteActivity.Foot,
                        waypoints =
                            listOf(
                                PrivateRouteWaypoint("geo:47.37,8.54"),
                                PrivateRouteWaypoint("geo:47.38,8.54"),
                            ),
                        line =
                            Polyline5.encode(
                                listOf(
                                    GeoPoint(47.3700 + latShift, 8.5400),
                                    GeoPoint(47.3800 + latShift, 8.5400),
                                ),
                            ),
                        distanceMeters = 1100L,
                        recorded = false,
                    ),
            )

            // Confirm a custom processing dispatcher runs decode off main.
            val checkCtrl =
                SavedRoutesController(
                    store = InMemoryRoutesStore(),
                    scope = kotlinx.coroutines.CoroutineScope(backgroundScope.coroutineContext + mainDispatcher),
                    processing =
                        object : kotlinx.coroutines.CoroutineDispatcher() {
                            override fun dispatch(
                                context: kotlin.coroutines.CoroutineContext,
                                block: kotlinx.coroutines.Runnable,
                            ) {
                                observedInterceptors += this
                                processingDispatcher.dispatch(context, block)
                            }
                        },
                    privateRoutes =
                        object : PrivateRoutesBridge {
                            override val routes: StateFlow<List<OwnPrivateRoute>> = remoteFlow
                            override val account: StateFlow<String?> = MutableStateFlow(me)

                            override fun canSavePrivate(): Boolean = true

                            override fun save(
                                draft: PrivateRouteDraft,
                                expectedAccount: String,
                                routeSignature: String?,
                                gpxHash: String?,
                                onQueued: (SavedRoute?) -> Unit,
                            ) {}

                            override fun rename(
                                uri: String,
                                name: String,
                            ) {}

                            override fun delete(
                                uri: String,
                                name: String,
                            ) {}

                            override fun refresh() {}
                        },
                    decodePrivate = { rec ->
                        decodeCalls++
                        decodePrivateGeometry(rec)
                    },
                )
            checkCtrl.load()
            runCurrent()

            val r1 = routeRecord("r1", "Walk 1")
            val r2 = routeRecord("r2", "Walk 2")
            val r3 = routeRecord("r3", "Walk 3")
            remoteFlow.value = listOf(OwnPrivateRoute(r1, true), OwnPrivateRoute(r2, false), OwnPrivateRoute(r3, false))
            runCurrent()
            assertEquals(3, decodeCalls)
            assertFalse(observedInterceptors.isEmpty())

            // Clearing pending triggers zero re-decodes.
            remoteFlow.value = listOf(OwnPrivateRoute(r1, false), OwnPrivateRoute(r2, false), OwnPrivateRoute(r3, false))
            runCurrent()
            assertEquals(3, decodeCalls, "pending changes must not re-decode geometries")

            // Renaming r1 triggers zero re-decodes: the GPX text opening it hands over has no name.
            val r1Renamed = r1.copy(draft = r1.draft.copy(name = "Renamed Walk 1"))
            remoteFlow.value = listOf(OwnPrivateRoute(r1Renamed, false), OwnPrivateRoute(r2, false), OwnPrivateRoute(r3, false))
            runCurrent()
            assertEquals(3, decodeCalls, "name changes must not re-decode geometries")
            val renamedRow =
                checkCtrl.state.value.routes
                    .first { it.uri == r1.uri }
            assertEquals("Renamed Walk 1", renamedRow.name)
            assertEquals(privateRouteOpenedGpx(r1Renamed)?.let(::gpxSha256), renamedRow.openedGpxHash)
            assertEquals(privateRouteOpenedGpx(r1), privateRouteOpenedGpx(r1Renamed))

            // Editing r2's geometry decodes ONLY r2.
            val r2Edited = routeRecord("r2", "Walk 2", latShift = 0.002)
            remoteFlow.value = listOf(OwnPrivateRoute(r1Renamed, false), OwnPrivateRoute(r2Edited, false), OwnPrivateRoute(r3, false))
            runCurrent()
            assertEquals(4, decodeCalls, "only changed geometry is re-decoded")
        }

    @Test
    fun hidingExperimentalPersistsAccountFlagWithoutRequestsAndRefreshSkipsCachedEditIds() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fs = FakeFileSystem()
            val cache = FilePrivateRouteCache(fs, { "/cache/private-routes.json".toPath() })
            val writeStore = MemoryWriteStore()
            val fakeWrites = FakePrivateRouteWrites(me)
            var typedPostsOn = true
            val accountState =
                MutableStateFlow<AccountState>(
                    AccountState.SignedIn(
                        user = AccountUser(me, "Ada", null),
                        cached = CachedAccount(me, "Ada", null, emptyList(), emptyList()),
                        connection = Connection.Online,
                        typedPostsGranted = true,
                        privateRoutesGranted = true,
                    ),
                )

            fun makeWriteController() =
                WriteController(
                    writes = { fakeWrites },
                    store = writeStore,
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = accountState,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = typedPostsOn) },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_795_608_000_000L },
                    webPages = NoWebPages,
                    privateRouteCache = cache,
                    privateRoutesEnabled = { typedPostsOn },
                )

            val writes1 = makeWriteController()
            runCurrent()
            assertFalse(writes1.privateRoutesHidden.value)

            val draft =
                PrivateRouteDraft(
                    name = "Lake route",
                    activity = PrivateRouteActivity.Road,
                    waypoints = listOf(PrivateRouteWaypoint("geo:47.37,8.54"), PrivateRouteWaypoint("geo:47.39,8.56")),
                    line = Polyline5.encode(listOf(GeoPoint(47.37, 8.54), GeoPoint(47.39, 8.56))),
                )
            writes1.savePrivateRoute(draft, me)
            runCurrent()
            assertTrue(writeStore.hasPrivateRoutes())

            // Switching Experimental off keeps the persistent flag and surfaces privateRoutesHidden = true.
            typedPostsOn = false
            writes1.setTypedPostsEnabled(false)
            runCurrent()
            assertTrue(writes1.privateRoutesHidden.value)
            assertTrue(writes1.privateRoutes.value.isEmpty())

            // Restarting while Experimental is off shows the hidden notice without querying /priv/maps/.
            val scansBeforeRestart = fakeWrites.listCalls
            val writes2 = makeWriteController()
            runCurrent()
            assertTrue(writes2.privateRoutesHidden.value)
            assertEquals(scansBeforeRestart, fakeWrites.listCalls, "must not query homeserver while Experimental is off")

            // Switching Experimental back on refreshes, then a second refresh skips reading unchanged editIds.
            typedPostsOn = true
            writes2.setTypedPostsEnabled(true)
            runCurrent()
            assertFalse(writes2.privateRoutesHidden.value)
            val savedRec =
                writes2.privateRoutes.value
                    .single()
                    .record
            assertEquals(listOf(savedRec.id), fakeWrites.lastReturnedIds)

            fakeWrites.lastReturnedIds = emptyList()
            writes2.refreshPrivateRoutes()
            runCurrent()
            assertEquals(emptyList(), fakeWrites.lastReturnedIds, "unchanged editId is skipped without re-reading")
            assertEquals(listOf(savedRec.id), fakeWrites.lastUnchangedIds)

            // Deleting the last route clears the persistent hidden flag when Experimental turns off again.
            writes2.deletePrivateRoute(savedRec.uri, savedRec.draft.name)
            runCurrent()
            assertFalse(writeStore.hasPrivateRoutes())
            typedPostsOn = false
            writes2.setTypedPostsEnabled(false)
            runCurrent()
            assertFalse(writes2.privateRoutesHidden.value)
        }

    @Test
    fun signInAgainConflationClearsPrivateRoutesAndOfflineDeleteKeepsHiddenFlag() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val user = AccountUser(me, "Alice", null)
            val cachedUser = CachedAccount(me, "Alice", null, emptyList(), emptyList())
            val accountState =
                MutableStateFlow<AccountState>(
                    AccountState.SignedIn(
                        user = user,
                        cached = cachedUser,
                        connection = Connection.Online,
                        typedPostsGranted = true,
                        privateRoutesGranted = true,
                    ),
                )
            val writeStore = MemoryWriteStore()
            val fakeWrites = FakePrivateRouteWrites(me)
            var typedPostsOn = true
            val fs = FakeFileSystem()
            val cache = FilePrivateRouteCache(fs) { "/cache/private-routes.json".toPath() }
            val writes =
                WriteController(
                    writes = { fakeWrites },
                    store = writeStore,
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = accountState,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = typedPostsOn) },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_795_608_000_000L },
                    webPages = NoWebPages,
                    privateRouteCache = cache,
                    privateRoutesEnabled = { typedPostsOn },
                )
            val controller =
                SavedRoutesController(
                    store = InMemoryRoutesStore(),
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = dispatcher,
                    privateRoutes =
                        writeControllerPrivateRoutesBridge(
                            writes = { writes },
                            accountState = { accountState.value },
                            settings = { AppSettings(typedPosts = typedPostsOn) },
                        ),
                )
            val firstDraft =
                PrivateRouteDraft(
                    name = "First",
                    activity = PrivateRouteActivity.Hiking,
                    waypoints = listOf(PrivateRouteWaypoint("geo:47.37,8.54"), PrivateRouteWaypoint("geo:47.39,8.56")),
                    line = Polyline5.encode(listOf(GeoPoint(47.37, 8.54), GeoPoint(47.39, 8.56))),
                    recorded = true,
                )
            val secondDraft = firstDraft.copy(name = "Second")
            controller.load()
            runCurrent()
            var queuedSummary: SavedRoute? = null
            writes.savePrivateRoute(firstDraft, me, gpxHash = "hash-first") { queuedSummary = it }
            writes.savePrivateRoute(secondDraft, me)
            runCurrent()
            // Queued summary stays lightweight without decoding polyline on caller's thread.
            val summary = assertNotNull(queuedSummary)
            assertTrue(summary.previewLines.isEmpty())
            assertFalse(summary.canTrimEnds == true)

            val firstRec =
                writes.privateRoutes.value
                    .first { it.record.draft.name == "First" }
                    .record

            // Deleting 1 of 2 offline then turning Experimental off preserves hasPrivateRoutes.
            accountState.value =
                AccountState.SignedIn(
                    user = user,
                    cached = cachedUser,
                    connection = Connection.Offline,
                    typedPostsGranted = true,
                    privateRoutesGranted = true,
                )
            runCurrent()
            writes.deletePrivateRoute(firstRec.uri, firstRec.draft.name)
            runCurrent()
            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            runCurrent()
            accountState.value =
                AccountState.SignedIn(
                    user = user,
                    cached = cachedUser,
                    connection = Connection.Online,
                    typedPostsGranted = true,
                    privateRoutesGranted = true,
                )
            runCurrent()
            assertTrue(writeStore.hasPrivateRoutes())
            assertTrue(writes.privateRoutesHidden.value)

            // Conflated SignedOut -> SigningIn transition (e.g. signInAgain) must still clear caches.
            typedPostsOn = true
            writes.setTypedPostsEnabled(true)
            runCurrent()
            assertFalse(cache.read().isEmpty())
            accountState.value = AccountState.SignedOut()
            accountState.value = AccountState.SigningIn(link = "pubkyauth://next")
            runCurrent()

            assertTrue(writes.accountSignedOut.value)
            assertFalse(writes.privateRoutesHidden.value)
            assertTrue(cache.read().isEmpty(), "private-routes.json must clear even when SignedOut conflates into SigningIn")
        }

    @Test
    fun phoneDoubleTapSavesOnceAndOwnerHelperParsesPubkyUris() =
        runTest {
            assertEquals("pubky-owner", privateRouteOwner("pubky://pubky-owner/priv/maps/v1/posts/r1"))
            assertNull(privateRouteOwner("https://example.com/r1"))
            val dispatcher = StandardTestDispatcher(testScheduler)
            val phoneController =
                SavedRoutesController(
                    store = InMemoryRoutesStore(),
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = dispatcher,
                )
            phoneController.load()
            runCurrent()
            val directions =
                Directions(
                    placeUri = "https://www.openstreetmap.org/node/42",
                    place = GeoPoint(47.38, 8.55),
                    mode = TravelMode.Walk,
                    position = GeoPoint(47.37, 8.54),
                    status =
                        RouteStatus.Found(
                            Route(
                                points = listOf(GeoPoint(47.37, 8.54), GeoPoint(47.375, 8.545), GeoPoint(47.38, 8.55)),
                                seconds = 1_000.0,
                                meters = 1_500.0,
                            ),
                            server = "s",
                        ),
                )
            phoneController.toggleSavePlannedRoute("End", directions)
            phoneController.toggleSavePlannedRoute("End", directions)
            runCurrent()
            assertEquals(1, phoneController.state.value.routes.size)
        }

    @Test
    fun aSecondTapOnKeepWhileTheListDecodesKeepsTheRouteOnce() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val held = mutableListOf<Runnable>()
            var hold = false
            val processing =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        if (hold) held += block else dispatcher.dispatch(context, block)
                    }
                }
            val remoteFlow = MutableStateFlow<List<OwnPrivateRoute>>(emptyList())
            val callbacks = mutableListOf<Pair<PrivateRouteDraft, (SavedRoute?) -> Unit>>()
            val ctrl =
                SavedRoutesController(
                    store = InMemoryRoutesStore(),
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = processing,
                    privateRoutes =
                        object : PrivateRoutesBridge {
                            override val routes: StateFlow<List<OwnPrivateRoute>> = remoteFlow
                            override val account: StateFlow<String?> = MutableStateFlow(me)

                            override fun canSavePrivate(): Boolean = true

                            override fun save(
                                draft: PrivateRouteDraft,
                                expectedAccount: String,
                                routeSignature: String?,
                                gpxHash: String?,
                                onQueued: (SavedRoute?) -> Unit,
                            ) {
                                callbacks += draft to onQueued
                            }

                            override fun rename(
                                uri: String,
                                name: String,
                            ) {}

                            override fun delete(
                                uri: String,
                                name: String,
                            ) {}

                            override fun refresh() {}
                        },
                )
            ctrl.load()
            runCurrent()
            val dir =
                Directions(
                    placeUri = "https://www.openstreetmap.org/node/42",
                    place = GeoPoint(47.3820, 8.5400),
                    mode = TravelMode.Bike,
                    position = GeoPoint(47.3700, 8.5400),
                    status = RouteStatus.Found(Route(listOf(GeoPoint(47.3700, 8.5400), GeoPoint(47.3820, 8.5400)), 300.0, 1400.0), "s"),
                )
            ctrl.toggleSavePlannedRoute("Kunsthaus", dir)
            runCurrent()
            val (draft, queued) = callbacks.single()
            val rec =
                PrivateRouteRecord(
                    uri = "pubky://$me/priv/maps/v1/posts/r_1",
                    path = "/priv/maps/v1/posts/r_1/e1.json",
                    id = "r_1",
                    editId = "e1",
                    createdAtMs = 1L,
                    draft = draft,
                    routeSignature = plannedRouteSignature("Kunsthaus", dir),
                )
            // As the outbox does: the list has the route before the save is answered, but its decoding
            // waits, so the second tap must not keep it again.
            hold = true
            remoteFlow.value = listOf(OwnPrivateRoute(rec, pending = true))
            queued(privateRouteQueuedSummary(rec))
            runCurrent()
            ctrl.toggleSavePlannedRoute("Kunsthaus", dir)
            runCurrent()
            hold = false
            held.forEach { dispatcher.dispatch(EmptyCoroutineContext, it) }
            held.clear()
            runCurrent()
            assertEquals(1, callbacks.size, "a second tap while the list decodes must not queue the route twice")
            assertEquals(1, ctrl.state.value.routes.size)
        }

    @Test
    fun deleteTwiceQuicklyUndoRestoresRoute() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fs = FakeFileSystem()
            val store = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
            val fakeWrites = FakePrivateRouteWrites(me)
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val writes = privateWriteController(fakeWrites, accountState, dispatcher)
            val controller = privateSavedRoutes(store, writes, accountState, dispatcher)
            controller.load()
            runCurrent()

            val messages = mutableListOf<SavedRouteMessage>()
            backgroundScope.launch { controller.screenMessages.collect { messages += it } }

            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            val row =
                controller.state.value.routes
                    .single()

            // Delete tapped twice before WriteController emits the updated list.
            controller.delete(row.id)
            controller.delete(row.id)
            runCurrent()

            assertEquals(1, messages.size, "second tap while delete is pending must not emit a second Undo notice")
            assertTrue(
                controller.state.value.routes
                    .isEmpty(),
            )
            // Simulate SnackbarHostState collectLatest behaviour if a second message had arrived, then tap Undo.
            assertNotNull(messages.last().undo).invoke()
            runCurrent()

            val restored =
                controller.state.value.routes
                    .single()
            var reopened: String? = null
            controller.open(restored.id) { _, gpxText -> reopened = gpxText }
            runCurrent()
            assertEquals(
                listOf(GeoPoint(47.37, 8.54), GeoPoint(47.382, 8.54)),
                assertNotNull(Gpx.read(assertNotNull(reopened))).lines.single(),
            )
        }

    @Test
    fun switchingStraightFromAccountAToAccountBNeverPublishesAccountARoutes() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fs = FakeFileSystem()
            val store = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val writes = privateWriteController(FakePrivateRouteWrites(me), accountState, dispatcher)
            val controller = privateSavedRoutes(store, writes, accountState, dispatcher)
            controller.load()
            runCurrent()
            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            assertEquals(1, controller.state.value.routes.size)

            val statesAfterSwitch = mutableListOf<SavedRoutesState>()
            var switched = false
            backgroundScope.launch {
                controller.state.collect { st ->
                    if (switched) statesAfterSwitch += st
                }
            }
            runCurrent()

            val other = "o3fmowhpmn7nifmt6cfaebex3nmuirmhf7smbzwfmbqrhbmy8hgy"
            switched = true
            accountState.value = signedInAs(other)
            runCurrent()

            assertFalse(statesAfterSwitch.isEmpty())
            for (st in statesAfterSwitch) {
                assertTrue(
                    st.routes.none { it.uri?.startsWith("pubky://$me/") == true },
                    "no route of account A may appear in any published state after switching to B: ${st.routes}",
                )
            }
            assertTrue(
                controller.state.value.routes
                    .isEmpty(),
            )

            // Also verify mid-flight decode for account A cannot publish after switching A -> B.
            val heldDecode = mutableListOf<Runnable>()
            var holdDecode = true
            val pausingProcessing =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        if (holdDecode) heldDecode += block else dispatcher.dispatch(context, block)
                    }
                }
            val accountFlow = MutableStateFlow<String?>(me)
            val routesFlow = MutableStateFlow<List<OwnPrivateRoute>>(emptyList())
            val midDecodeController =
                SavedRoutesController(
                    store = InMemoryRoutesStore(),
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = pausingProcessing,
                    privateRoutes =
                        object : PrivateRoutesBridge {
                            override val routes: StateFlow<List<OwnPrivateRoute>> = routesFlow
                            override val account: StateFlow<String?> = accountFlow

                            override fun canSavePrivate(): Boolean = true

                            override fun save(
                                draft: PrivateRouteDraft,
                                expectedAccount: String,
                                routeSignature: String?,
                                gpxHash: String?,
                                onQueued: (SavedRoute?) -> Unit,
                            ) {}

                            override fun rename(
                                uri: String,
                                name: String,
                            ) {}

                            override fun delete(
                                uri: String,
                                name: String,
                            ) {}

                            override fun refresh() {}
                        },
                )
            midDecodeController.load()
            runCurrent()
            val recA =
                PrivateRouteRecord(
                    uri = "pubky://$me/priv/maps/v1/posts/rA",
                    path = "/priv/maps/v1/posts/rA/e1.json",
                    id = "rA",
                    editId = "e1",
                    createdAtMs = 1L,
                    draft =
                        PrivateRouteDraft(
                            name = "A Route",
                            activity = PrivateRouteActivity.Hiking,
                            waypoints = listOf(PrivateRouteWaypoint("geo:47.37,8.54"), PrivateRouteWaypoint("geo:47.38,8.54")),
                            line = Polyline5.encode(listOf(GeoPoint(47.37, 8.54), GeoPoint(47.38, 8.54))),
                            recorded = true,
                        ),
                )
            routesFlow.value = listOf(OwnPrivateRoute(recA))
            runCurrent()
            assertFalse(heldDecode.isEmpty(), "decode should be suspended on processing")
            accountFlow.value = other
            holdDecode = false
            heldDecode.forEach { dispatcher.dispatch(EmptyCoroutineContext, it) }
            heldDecode.clear()
            runCurrent()
            assertTrue(
                midDecodeController.state.value.routes
                    .isEmpty(),
                "stale route of A must never publish once account switched to B",
            )
        }

    @Test
    fun deleteDuringSuspendedRemoteDecodeNeverRestoresDeletedRoute() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fs = FakeFileSystem()
            val store = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
            val fakeWrites = FakePrivateRouteWrites(me)
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val writes = privateWriteController(fakeWrites, accountState, dispatcher)
            val controller = privateSavedRoutes(store, writes, accountState, dispatcher)
            controller.load()
            runCurrent()

            var pauseDecode = false
            val heldDecodes = ArrayDeque<Runnable>()
            val raceProcessing =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        if (pauseDecode) {
                            heldDecodes += Runnable { dispatcher.dispatch(context, block) }
                        } else {
                            dispatcher.dispatch(context, block)
                        }
                    }
                }
            val baseBridge =
                writeControllerPrivateRoutesBridge(
                    writes = { writes },
                    accountState = { accountState.value },
                    settings = { AppSettings(typedPosts = true) },
                )
            val heldRoutes = MutableStateFlow(baseBridge.routes.value)
            val raceController =
                SavedRoutesController(
                    store = store,
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = raceProcessing,
                    privateRoutes =
                        object : PrivateRoutesBridge by baseBridge {
                            override val routes: StateFlow<List<OwnPrivateRoute>> = heldRoutes

                            override fun delete(
                                uri: String,
                                name: String,
                            ) {
                                // Leave heldRoutes unchanged so the in-flight snapshot stays stale until decode finishes.
                            }
                        },
                )
            raceController.load()
            runCurrent()
            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            val row2 =
                controller.state.value.routes
                    .single()
            assertEquals(Kept.Private, row2.kept, "row2 must be private")
            heldRoutes.value = baseBridge.routes.value
            assertEquals(1, heldRoutes.value.size, "baseBridge must emit row2")
            runCurrent()
            assertEquals(1, raceController.state.value.routes.size)
            val updatedRec =
                OwnPrivateRoute(
                    record =
                        fakeWrites.stored.values.single().let {
                            it.copy(
                                editId = it.editId + "_2",
                                draft = it.draft.copy(name = "Edited mid-decode", line = "_p~iF~ps|U_ulLnnqC"),
                            )
                        },
                )
            pauseDecode = true
            heldRoutes.value = listOf(updatedRec)
            runCurrent()
            assertTrue(heldDecodes.isNotEmpty(), "decode must be suspended mid-flight")
            raceController.delete(row2.id)
            runCurrent()
            assertTrue(
                raceController.state.value.routes
                    .isEmpty(),
            )
            pauseDecode = false
            while (heldDecodes.isNotEmpty()) {
                heldDecodes.removeFirst().run()
            }
            runCurrent()
            assertTrue(
                raceController.state.value.routes
                    .isEmpty(),
            )
        }

    private fun signedInAs(
        user: String,
        connection: Connection = Connection.Online,
    ): AccountState =
        AccountState.SignedIn(
            user = AccountUser(user, "Ada", null),
            cached = CachedAccount(user, "Ada", null, emptyList(), emptyList()),
            connection = connection,
            typedPostsGranted = true,
            privateRoutesGranted = true,
        )

    private fun kotlinx.coroutines.test.TestScope.privateWriteController(
        fakeWrites: FakePrivateRouteWrites,
        accountState: MutableStateFlow<AccountState>,
        dispatcher: CoroutineDispatcher,
    ): WriteController =
        WriteController(
            writes = { fakeWrites },
            store = MemoryWriteStore(),
            phone = MemoryPhoneStore(),
            files = MemoryOutboxFiles(),
            account = accountState,
            updateAccount = {},
            refreshAccount = {},
            settings = { AppSettings(typedPosts = true) },
            scope = backgroundScope,
            io = dispatcher,
            now = { 1_795_608_000_000L },
            webPages = NoWebPages,
            privateRouteCache = FilePrivateRouteCache(FakeFileSystem(), { "/cache/private-routes.json".toPath() }),
            privateRoutesEnabled = { true },
        )

    private fun kotlinx.coroutines.test.TestScope.privateSavedRoutes(
        store: SavedRoutesStore,
        writes: WriteController,
        accountState: MutableStateFlow<AccountState>,
        dispatcher: CoroutineDispatcher,
    ): SavedRoutesController =
        SavedRoutesController(
            store = store,
            scope = backgroundScope,
            clock = FixedClock(1_795_608_000_000L),
            processing = dispatcher,
            privateRoutes =
                writeControllerPrivateRoutesBridge(
                    writes = { writes },
                    accountState = { accountState.value },
                    settings = { AppSettings(typedPosts = true) },
                ),
        )

    private fun hikeTrack(): OpenTrack = OpenTrack(assertNotNull(Gpx.read(HIKE_GPX)), "Hike", 5L, gpxHash = gpxSha256(HIKE_GPX))

    @Test
    fun filterWaypointsOutsideTrimmedEndsIncludesSixDecimalRoundingMargin() {
        val door = GeoPoint(47.3700, 8.5400)
        val end = GeoPoint(47.3900, 8.5600)
        // ~200.05 m north of door: inside the 200.15 m rounding margin, must be removed.
        val borderline = GeoPoint(door.lat + 200.05 / 111_194.9, door.lon)
        // ~200.5 m north of door: outside 200.15 m, kept.
        val outside = GeoPoint(door.lat + 200.5 / 111_194.9, door.lon)
        val filtered =
            filterWaypointsOutsideTrimmedEnds(
                waypoints =
                    listOf(
                        GpxWaypoint(point = borderline, name = "Borderline"),
                        GpxWaypoint(point = outside, name = "Safe"),
                    ),
                start = door,
                end = end,
            )
        assertEquals(listOf("Safe"), filtered.map { it.name })
    }

    @Test
    fun experimentalOffAndOnWithQueuedScanKeepsRoutesAndRescansUnknownUnchangedIds() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fs = FakeFileSystem()
            val cache = FilePrivateRouteCache(fs, { "/cache/private-routes.json".toPath() })
            val store = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
            val scanGate = CompletableDeferred<Unit>()
            var pauseNextScan = false
            val fakeWrites =
                object : FakePrivateRouteWrites(me) {
                    override suspend fun privateRoutes(
                        limit: Int,
                        knownEditIds: Map<String, String>,
                    ): PrivateRouteScanResult {
                        if (pauseNextScan) {
                            pauseNextScan = false
                            scanGate.await()
                            // Stale result that would wipe routes if scanGen did not reject it after toggle.
                            return PrivateRouteScanResult(emptyList())
                        }
                        return super.privateRoutes(limit, knownEditIds)
                    }
                }
            var typedPostsOn = true
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val writes =
                WriteController(
                    writes = { fakeWrites },
                    store = MemoryWriteStore(),
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = accountState,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = typedPostsOn) },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_795_608_000_000L },
                    webPages = NoWebPages,
                    privateRouteCache = cache,
                    privateRoutesEnabled = { typedPostsOn },
                )
            val controller =
                SavedRoutesController(
                    store = store,
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = dispatcher,
                    privateRoutes =
                        writeControllerPrivateRoutesBridge(
                            writes = { writes },
                            accountState = { accountState.value },
                            settings = { AppSettings(typedPosts = typedPostsOn) },
                        ),
                )
            controller.load()
            runCurrent()

            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            val savedId =
                controller.state.value.routes
                    .single()
                    .id
                    .removePrefix(PRIVATE_ROUTE_ID_PREFIX)

            // Start a scan, toggle Experimental off/on ahead of stale privateRoutesLoaded.
            pauseNextScan = true
            controller.refreshPrivate()
            runCurrent()
            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            typedPostsOn = true
            writes.setTypedPostsEnabled(true)
            scanGate.complete(Unit)
            runCurrent()

            assertEquals(
                listOf(PRIVATE_ROUTE_ID_PREFIX + savedId),
                controller.state.value.routes
                    .map { it.id },
            )

            // An unchangedId unknown to cache must trigger a rescan without knownEditIds instead of vanishing.
            val staleRec =
                fakeWrites.stored.values
                    .single()
                    .copy(id = "r_other", uri = "pubky://$me/priv/maps/v1/posts/r_other")
            cache.replace(listOf(staleRec))
            var sawNonEmptyKnown = false
            var rescannedWithEmptyKnown = false
            val wFresh =
                WriteController(
                    writes = {
                        object : PubkyWrites by fakeWrites {
                            override suspend fun privateRoutes(
                                limit: Int,
                                knownEditIds: Map<String, String>,
                            ): PrivateRouteScanResult =
                                if (knownEditIds.isNotEmpty()) {
                                    sawNonEmptyKnown = true
                                    PrivateRouteScanResult(emptyList(), unchangedIds = setOf(savedId))
                                } else {
                                    rescannedWithEmptyKnown = true
                                    fakeWrites.privateRoutes(limit, knownEditIds)
                                }
                        }
                    },
                    store = MemoryWriteStore(),
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = accountState,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = true) },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_795_608_000_000L },
                    webPages = NoWebPages,
                    privateRouteCache = cache,
                    privateRoutesEnabled = { true },
                )
            runCurrent()
            assertTrue(sawNonEmptyKnown)
            assertTrue(rescannedWithEmptyKnown, "unknown unchangedId must trigger a rescan without knownEditIds")
            assertEquals(
                listOf(
                    fakeWrites.stored.values
                        .single()
                        .uri,
                ),
                wFresh.privateRoutes.value.map { it.record.uri },
            )
        }

    @Test
    fun aToBInMiddleOfOpenOrShareDropsOutputAndUndoWithPrivateSavingOffWritesThePostAgain() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val accountB = "o3fmowhpmn7nifmt6cfaebex3nmuirmhf7smbzwfmbqrhbmy8hgy"
            val fs = FakeFileSystem()
            val store = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
            var pauseProcessing = false
            val heldBlocks = ArrayDeque<Runnable>()
            val gatedProcessing =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        if (pauseProcessing) {
                            heldBlocks += Runnable { dispatcher.dispatch(context, block) }
                        } else {
                            dispatcher.dispatch(context, block)
                        }
                    }
                }
            var typedPostsOn = true
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val fakeWrites = FakePrivateRouteWrites(me)
            val writes =
                WriteController(
                    writes = { fakeWrites },
                    store = MemoryWriteStore(),
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = accountState,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = typedPostsOn) },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_795_608_000_000L },
                    webPages = NoWebPages,
                    privateRouteCache = FilePrivateRouteCache(fs, { "/cache/private-routes.json".toPath() }),
                    privateRoutesEnabled = { typedPostsOn },
                )
            val controller =
                SavedRoutesController(
                    store = store,
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = gatedProcessing,
                    privateRoutes =
                        writeControllerPrivateRoutesBridge(
                            writes = { writes },
                            accountState = { accountState.value },
                            settings = { AppSettings(typedPosts = typedPostsOn) },
                        ),
                )
            controller.load()
            runCurrent()
            val messages = mutableListOf<SavedRouteMessage>()
            backgroundScope.launch { controller.screenMessages.collect { messages += it } }

            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            val route =
                controller.state.value.routes
                    .single()

            // 1. A -> B during open() must not invoke openTrack or emit a message.
            pauseProcessing = true
            var openedTrack = false
            controller.open(route.id) { _, _ -> openedTrack = true }
            runCurrent()
            assertFalse(heldBlocks.isEmpty())
            accountState.value = signedInAs(accountB)
            pauseProcessing = false
            while (heldBlocks.isNotEmpty()) heldBlocks.removeFirst().run()
            runCurrent()
            assertFalse(openedTrack, "open() must not hand out A's track after switching to B")
            assertTrue(messages.isEmpty())

            // Switch back to A for share() test.
            fakeWrites.stored.clear()
            accountState.value = signedInAs(me)
            runCurrent()
            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            val route2 =
                controller.state.value.routes
                    .single()

            // 2. A -> B during share() must not invoke to(file) or emit a message.
            pauseProcessing = true
            var sharedFile = false
            controller.share(route2.id) { sharedFile = true }
            runCurrent()
            assertFalse(heldBlocks.isEmpty())
            accountState.value = signedInAs(accountB)
            pauseProcessing = false
            while (heldBlocks.isNotEmpty()) heldBlocks.removeFirst().run()
            runCurrent()
            assertFalse(sharedFile, "share() must not hand out A's file after switching to B")
            assertTrue(messages.isEmpty())

            // Switch back to A, save again, delete, turn private saving off, then Undo and switch to B.
            fakeWrites.stored.clear()
            accountState.value = signedInAs(me)
            runCurrent()
            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            val route3 =
                controller.state.value.routes
                    .single()
            controller.delete(route3.id)
            runCurrent()
            assertTrue(fakeWrites.stored.isEmpty())
            val undo = assertNotNull(messages.removeLast().undo)
            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            runCurrent()

            undo.invoke()
            runCurrent()
            assertEquals(
                "Hike",
                fakeWrites.stored.values
                    .single()
                    .draft.name,
                "Undo writes A's post again with Experimental off",
            )
            assertEquals("Kept “Hike”", messages.removeLast().text)
            assertTrue(store.list().isEmpty(), "Undo with Experimental off must not turn A's private route into a phone route")
            accountState.value = signedInAs(accountB)
            runCurrent()
            assertTrue(
                controller.state.value.routes
                    .isEmpty(),
                "account B sees nothing of A's route",
            )
            assertTrue(store.list().isEmpty())
        }

    @Test
    fun aToBInMiddleOfUndoRefusesBeforeBuild() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val accountB = "o3fmowhpmn7nifmt6cfaebex3nmuirmhf7smbzwfmbqrhbmy8hgy"
            val fs = FakeFileSystem()
            val fakeWrites =
                object : FakePrivateRouteWrites(me) {
                    var builtForAuthor: String? = null

                    override fun buildPrivateRoute(
                        author: String,
                        draft: PrivateRouteDraft,
                    ): BuiltWrite {
                        builtForAuthor = author
                        return super.buildPrivateRoute(author, draft)
                    }
                }
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val writes =
                WriteController(
                    writes = { fakeWrites },
                    store = MemoryWriteStore(),
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = accountState,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = true) },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_795_608_000_000L },
                    webPages = NoWebPages,
                    privateRouteCache = FilePrivateRouteCache(fs, { "/cache/private-routes.json".toPath() }),
                    privateRoutesEnabled = { true },
                )
            val controller = privateSavedRoutes(InMemoryRoutesStore(), writes, accountState, dispatcher)
            controller.load()
            runCurrent()
            val messages = mutableListOf<SavedRouteMessage>()
            backgroundScope.launch { controller.screenMessages.collect { messages += it } }

            val dir =
                Directions(
                    placeUri = "https://www.openstreetmap.org/node/42",
                    place = GeoPoint(47.3820, 8.5400),
                    mode = TravelMode.Bike,
                    position = GeoPoint(47.3700, 8.5400),
                    status =
                        RouteStatus.Found(
                            Route(listOf(GeoPoint(47.3700, 8.5400), GeoPoint(47.3820, 8.5400)), 300.0, 1400.0),
                            "s",
                        ),
                )
            controller.toggleSavePlannedRoute("Kunsthaus", dir)
            runCurrent()
            val row =
                controller.state.value.routes
                    .single()
            controller.delete(row.id)
            runCurrent()
            val undo = assertNotNull(messages.removeLast().undo)

            // Queue account B switch ahead of savePrivateRoute before WriteController processes undo.
            fakeWrites.builtForAuthor = null
            accountState.value = signedInAs(accountB)
            undo.invoke()
            runCurrent()

            assertNull(fakeWrites.builtForAuthor, "savePrivateRoute must refuse before build when account switched to B")
            assertTrue(
                controller.state.value.routes
                    .isEmpty(),
            )
            assertTrue(messages.isEmpty())
        }

    @Test
    fun aToBInMiddleOfSavePrivateAndSignedOutSaveNeverTouchesPrivateRoutes() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val accountB = "o3fmowhpmn7nifmt6cfaebex3nmuirmhf7smbzwfmbqrhbmy8hgy"
            val fs = FakeFileSystem()
            val fakeWrites = FakePrivateRouteWrites(me)
            val cache = FilePrivateRouteCache(fs, { "/cache/private-routes.json".toPath() })
            val writesGate = CompletableDeferred<Unit>()
            var failInitWarmup = true
            var blockCoreWrites = false
            var coreWritesPaused = false
            val accountState = MutableStateFlow(signedInAs(me, Connection.Offline))
            val writeStore = MemoryWriteStore()
            val writes =
                WriteController(
                    writes = {
                        if (failInitWarmup) {
                            failInitWarmup = false
                            throw CoreFailure.Network("init skipped")
                        }
                        if (blockCoreWrites) {
                            blockCoreWrites = false
                            coreWritesPaused = true
                            writesGate.await()
                        }
                        fakeWrites
                    },
                    store = writeStore,
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = accountState,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = true) },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_795_608_000_000L },
                    webPages = NoWebPages,
                    privateRouteCache = cache,
                    privateRoutesEnabled = { true },
                )
            runCurrent()
            val draft =
                PrivateRouteDraft(
                    name = "Race",
                    activity = PrivateRouteActivity.Hiking,
                    waypoints =
                        listOf(
                            PrivateRouteWaypoint("geo:47.37,8.54"),
                            PrivateRouteWaypoint("geo:47.38,8.54"),
                        ),
                    recorded = true,
                    line = Polyline5.encode(listOf(GeoPoint(47.37, 8.54), GeoPoint(47.38, 8.54))),
                )

            // 1. A -> B while coreWrites() suspends inside savePrivateRoute drops before enqueue and B's outbox.
            var queued1: SavedRoute? = hikeSavedPlaceholder()
            blockCoreWrites = true
            writes.savePrivateRoute(draft, expectedAccount = me, onQueued = { queued1 = it })
            runCurrent()
            assertTrue(coreWritesPaused, "savePrivateRoute must suspend in coreWrites()")
            accountState.value = signedInAs(accountB)
            writesGate.complete(Unit)
            runCurrent()

            assertNull(queued1)
            assertTrue(fakeWrites.stored.isEmpty(), "A's route must never upload under B")
            assertFalse(writes.waiting.value == true)

            // 2. Stale-account rename/delete must also refuse without queueing under me.
            val notices = mutableListOf<WriteMessage>()
            backgroundScope.launch { writes.messages.collect { notices += it } }
            accountState.value = signedInAs(me, Connection.Offline)
            runCurrent()
            writes.renamePrivateRoute("pubky://$accountB/priv/maps/v1/posts/r9", "Hijack")
            writes.deletePrivateRoute("pubky://$accountB/priv/maps/v1/posts/r9", "Hijack")
            runCurrent()
            assertFalse(writes.waiting.value == true)
            assertTrue(notices.isEmpty())

            // 3. Right after sign-in (before WriteController catches up) toggleSaveTrack never falls back to
            // phone storage, while a phone-only save started while signed out still saves on phone after sign-in.
            val phoneAndPrivateStore = FileSavedRoutesStore(fs, { "/controller-race".toPath() }, dispatcher)
            val controller = privateSavedRoutes(phoneAndPrivateStore, writes, accountState, dispatcher)
            controller.load()
            runCurrent()
            accountState.value = AccountState.SignedOut()
            runCurrent()
            accountState.value = signedInAs(me) // live account is me before WriteController processes accountChanged(me)
            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            assertTrue(phoneAndPrivateStore.list().isEmpty(), "post-sign-in handoff must not fall back to phone storage")

            accountState.value = AccountState.SignedOut()
            runCurrent()
            val gpxGate = CompletableDeferred<Unit>()
            controller.toggleSaveTrack(hikeTrack()) {
                gpxGate.await()
                HIKE_GPX
            }
            runCurrent()
            accountState.value = signedInAs(me)
            gpxGate.complete(Unit)
            runCurrent()
            assertEquals(1, phoneAndPrivateStore.list().size, "phone-only save started while signed out must still save on phone")
        }

    @Test
    fun keepTappedWhileAccountSyncLagsEmitsMessageAndPhoneOnlySaveOpenShareSurviveAccountLoad() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fs = FakeFileSystem()
            val store = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
            val accountState = MutableStateFlow<AccountState>(AccountState.Loading)
            val fakeWrites = FakePrivateRouteWrites(me)
            var typedPostsOn = true
            val writes =
                WriteController(
                    writes = { fakeWrites },
                    store = MemoryWriteStore(),
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = accountState,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = typedPostsOn) },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_795_608_000_000L },
                    webPages = NoWebPages,
                    privateRouteCache = FilePrivateRouteCache(fs, { "/cache/private-routes.json".toPath() }),
                    privateRoutesEnabled = { typedPostsOn },
                )
            val controller =
                SavedRoutesController(
                    store = store,
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = dispatcher,
                    privateRoutes =
                        writeControllerPrivateRoutesBridge(
                            writes = { writes },
                            accountState = { accountState.value },
                            settings = { AppSettings(typedPosts = typedPostsOn) },
                        ),
                )
            controller.load()
            runCurrent()
            val mapMsgs = mutableListOf<SavedRouteMessage>()
            val screenMsgs = mutableListOf<SavedRouteMessage>()
            backgroundScope.launch { controller.mapMessages.collect { mapMsgs += it } }
            backgroundScope.launch { controller.screenMessages.collect { screenMsgs += it } }

            // 1. Phone-only save while AccountState.Loading finishes signing in mid-readKeptGpx -> still saved on phone!
            val trackGate = CompletableDeferred<Unit>()
            controller.toggleSaveTrack(hikeTrack()) {
                trackGate.await()
                HIKE_GPX
            }
            runCurrent()
            accountState.value = signedInAs(me)
            trackGate.complete(Unit)
            runCurrent()
            assertEquals("Kept “Hike”", mapMsgs.removeLastOrNull()?.text, "phone-only save during Loading must save")
            val phoneTrack =
                controller.state.value.routes
                    .single { it.kept == Kept.Phone }

            // 2. Phone-only open & share while account loads/switches -> still open & share!
            val accountB = "o3fmowhpmn7nifmt6cfaebex3nmuirmhf7smbzwfmbqrhbmy8hgy"
            var readGate: CompletableDeferred<Unit>? = null
            val gatedStore =
                object : SavedRoutesStore by store {
                    override suspend fun readGpx(id: String): String? {
                        readGate?.await()
                        return store.readGpx(id)
                    }
                }
            val phoneCtrl = privateSavedRoutes(gatedStore, writes, accountState, dispatcher)
            phoneCtrl.load()
            runCurrent()
            accountState.value = AccountState.Loading
            runCurrent()
            val openGate = CompletableDeferred<Unit>()
            readGate = openGate
            var openedPhone: String? = null
            phoneCtrl.open(phoneTrack.id) { _, gpx -> openedPhone = gpx }
            runCurrent()
            accountState.value = signedInAs(accountB)
            openGate.complete(Unit)
            runCurrent()
            assertEquals(HIKE_GPX, openedPhone, "phone-only open must ignore account changes")

            val shareGate = CompletableDeferred<Unit>()
            readGate = shareGate
            var sharedPhone: SharedFile? = null
            phoneCtrl.share(phoneTrack.id) { sharedPhone = it }
            runCurrent()
            accountState.value = signedInAs(me)
            shareGate.complete(Unit)
            runCurrent()
            assertNotNull(sharedPhone, "phone-only share must ignore account changes")

            // 3. Keep tapped when live account is SignedIn(me) before WriteController catches up -> emits SAVE_FAILED (never nothing).
            mapMsgs.clear()
            accountState.value = AccountState.SignedOut()
            runCurrent()
            accountState.value = signedInAs(me) // liveAccount is me while WriteController.privateRoutesAccount is still null
            val dir =
                Directions(
                    placeUri = "https://www.openstreetmap.org/node/42",
                    place = GeoPoint(47.3820, 8.5400),
                    mode = TravelMode.Bike,
                    position = GeoPoint(47.3700, 8.5400),
                    status = RouteStatus.Found(Route(listOf(GeoPoint(47.3700, 8.5400), GeoPoint(47.3820, 8.5400)), 300.0, 1400.0), "s"),
                )
            controller.toggleSavePlannedRoute("Kunsthaus", dir)
            runCurrent()
            assertEquals(listOf(SavedRoutesController.SAVE_FAILED), mapMsgs.map { it.text }, "lagging planned save must emit SAVE_FAILED")

            mapMsgs.clear()
            accountState.value = AccountState.SignedOut()
            runCurrent()
            accountState.value = signedInAs(me)
            val lagGpx = HIKE_GPX.replace("Hike", "Lag")
            controller.toggleSaveTrack(OpenTrack(assertNotNull(Gpx.read(lagGpx)), "Lag", 2L, gpxSha256(lagGpx))) { lagGpx }
            runCurrent()
            assertEquals(listOf(SavedRoutesController.SAVE_FAILED), mapMsgs.map { it.text }, "lagging track save must emit SAVE_FAILED")
        }

    @Test
    fun aToBOrDisabledDuringPrivateSaveNeverFallsBackToPhone() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val accountB = "o3fmowhpmn7nifmt6cfaebex3nmuirmhf7smbzwfmbqrhbmy8hgy"
            val fs = FakeFileSystem()
            val store = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
            var pauseProcessing = false
            val heldBlocks = ArrayDeque<Runnable>()
            val gatedProcessing =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        if (pauseProcessing) {
                            heldBlocks += Runnable { dispatcher.dispatch(context, block) }
                        } else {
                            dispatcher.dispatch(context, block)
                        }
                    }
                }
            var typedPostsOn = true
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val fakeWrites = FakePrivateRouteWrites(me)
            val writes =
                WriteController(
                    writes = { fakeWrites },
                    store = MemoryWriteStore(),
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = accountState,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = typedPostsOn) },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_795_608_000_000L },
                    webPages = NoWebPages,
                    privateRouteCache = FilePrivateRouteCache(fs, { "/cache/private-routes.json".toPath() }),
                    privateRoutesEnabled = { typedPostsOn },
                )
            val controller =
                SavedRoutesController(
                    store = store,
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = gatedProcessing,
                    privateRoutes =
                        writeControllerPrivateRoutesBridge(
                            writes = { writes },
                            accountState = { accountState.value },
                            settings = { AppSettings(typedPosts = typedPostsOn) },
                        ),
                )
            controller.load()
            runCurrent()
            val mapMsgs = mutableListOf<SavedRouteMessage>()
            backgroundScope.launch { controller.mapMessages.collect { mapMsgs += it } }

            // 1. A -> B mid-processing during private track save: nothing in phone routes, no message of A on B's screen.
            pauseProcessing = true
            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            assertFalse(heldBlocks.isEmpty())
            accountState.value = signedInAs(accountB)
            pauseProcessing = false
            while (heldBlocks.isNotEmpty()) heldBlocks.removeFirst().run()
            runCurrent()
            assertTrue(store.list().isEmpty(), "A -> B during private track save must never save into phone routes")
            assertTrue(mapMsgs.isEmpty(), "A -> B during private track save must emit no message on B's screen")

            // 2. Experimental turned off mid-processing while same account stays: stops without falling back to phone, says SAVE_FAILED.
            accountState.value = signedInAs(me)
            runCurrent()
            pauseProcessing = true
            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            assertFalse(heldBlocks.isEmpty())
            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            pauseProcessing = false
            while (heldBlocks.isNotEmpty()) heldBlocks.removeFirst().run()
            runCurrent()
            assertTrue(store.list().isEmpty(), "disabling Experimental mid-private-save must not fall through to phone routes")
            assertEquals(listOf(SavedRoutesController.SAVE_FAILED), mapMsgs.map { it.text })
        }

    @Test
    fun deleteConfirmedThenUndoRestoresRouteWithSameLineAndWaypoints() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fs = FakeFileSystem()
            val store = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
            val fakeWrites = FakePrivateRouteWrites(me)
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val writes = privateWriteController(fakeWrites, accountState, dispatcher)
            val controller = privateSavedRoutes(store, writes, accountState, dispatcher)
            controller.load()
            runCurrent()

            val screenMsgs = mutableListOf<SavedRouteMessage>()
            backgroundScope.launch { controller.screenMessages.collect { screenMsgs += it } }

            val dir =
                Directions(
                    placeUri = "https://www.openstreetmap.org/node/42",
                    place = GeoPoint(47.3820, 8.5400),
                    mode = TravelMode.Bike,
                    position = GeoPoint(47.3700, 8.5400),
                    stops =
                        listOf(
                            RouteStop("https://www.openstreetmap.org/node/7", GeoPoint(47.3740, 8.5410), "Coffee"),
                            RouteStop("https://www.openstreetmap.org/node/8", GeoPoint(47.3780, 8.5420), "Park"),
                        ),
                    status =
                        RouteStatus.Found(
                            Route(
                                listOf(
                                    GeoPoint(47.3700, 8.5400),
                                    GeoPoint(47.3740, 8.5410),
                                    GeoPoint(47.3780, 8.5420),
                                    GeoPoint(47.3820, 8.5400),
                                ),
                                420.0,
                                1800.0,
                            ),
                            "s",
                        ),
                )
            controller.toggleSavePlannedRoute("Kunsthaus", dir)
            runCurrent()
            val initialStored = fakeWrites.stored.values.single()
            val initialRow =
                controller.state.value.routes
                    .single()
            assertEquals(2, initialRow.waypointsCount)

            controller.delete(initialRow.id)
            runCurrent()
            assertTrue(fakeWrites.stored.isEmpty(), "delete must be confirmed on homeserver")
            assertTrue(
                controller.state.value.routes
                    .isEmpty(),
            )

            val undo = assertNotNull(screenMsgs.last().undo)
            undo.invoke()
            runCurrent()

            val restoredStored = fakeWrites.stored.values.single()
            assertEquals(initialStored.draft.line, restoredStored.draft.line)
            assertEquals(initialStored.draft.waypoints, restoredStored.draft.waypoints)
            val restoredRow =
                controller.state.value.routes
                    .single()
            assertEquals(initialRow.previewLines, restoredRow.previewLines)
            assertEquals(initialRow.previewWaypoints, restoredRow.previewWaypoints)
            assertEquals(2, restoredRow.waypointsCount)
        }

    @Test
    fun phoneSaveWhileAccountLoadsLeavesExistingPrivateRouteUntouched() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fs = FakeFileSystem()
            val store = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
            val fakeWrites = FakePrivateRouteWrites(me)
            val track = hikeTrack()
            val draft = assertNotNull(toPrivateRouteDraft(track))
            val existingRec =
                PrivateRouteRecord(
                    uri = "pubky://$me/priv/maps/v1/posts/r_existing",
                    path = "/priv/maps/v1/posts/r_existing/e1.json",
                    id = "r_existing",
                    editId = "e1",
                    createdAtMs = 1_795_608_000_000L,
                    draft = draft,
                    gpxHash = track.gpxHash,
                )
            fakeWrites.stored[existingRec.uri] = existingRec

            val accountState = MutableStateFlow<AccountState>(AccountState.Loading)
            val writes =
                WriteController(
                    writes = { fakeWrites },
                    store = MemoryWriteStore(),
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = accountState,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = true) },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_795_608_000_000L },
                    webPages = NoWebPages,
                    privateRouteCache = FilePrivateRouteCache(fs, { "/cache/private-routes.json".toPath() }),
                    privateRoutesEnabled = { true },
                )
            val controller = privateSavedRoutes(store, writes, accountState, dispatcher)
            controller.load()
            runCurrent()

            // User taps Keep while AccountState.Loading (starts phone save). While readKeptGpx suspends,
            // the account finishes loading and surfaces the already-saved private route with the same hash.
            val gpxGate = CompletableDeferred<Unit>()
            controller.toggleSaveTrack(track) {
                gpxGate.await()
                HIKE_GPX
            }
            runCurrent()
            accountState.value = signedInAs(me)
            runCurrent()
            assertEquals(1, controller.state.value.routes.size)

            gpxGate.complete(Unit)
            runCurrent()

            assertEquals(1, fakeWrites.stored.size, "private route on homeserver must stay untouched")
            assertFalse(writes.waiting.value == true, "no DeletePrivateRoute may be queued")
            assertTrue(
                controller.state.value.routes
                    .any { it.uri == existingRec.uri && it.kept == Kept.Private },
            )

            // A phone save whose tap was "keep" leaves a duplicate phone route that appeared later alone instead of deleting it.
            val phoneOnlyStore = InMemoryRoutesStore()
            val phoneOnlyCtrl =
                SavedRoutesController(
                    store = phoneOnlyStore,
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = dispatcher,
                )
            phoneOnlyCtrl.load()
            runCurrent()
            val dupGate = CompletableDeferred<Unit>()
            val unhashed = OpenTrack(assertNotNull(Gpx.read(HIKE_GPX)), "Hike", 9L, gpxHash = null)
            phoneOnlyCtrl.toggleSaveTrack(unhashed) {
                dupGate.await()
                HIKE_GPX
            }
            runCurrent()
            phoneOnlyCtrl.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            assertEquals(1, phoneOnlyCtrl.state.value.routes.size)
            dupGate.complete(Unit)
            runCurrent()
            assertEquals(1, phoneOnlyCtrl.state.value.routes.size, "late duplicate phone save must neither duplicate nor delete")
        }

    @Test
    fun lateOnQueuedFromAccountALeavesAccountBPendingSavesUntouched() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val accountB = "o3fmowhpmn7nifmt6cfaebex3nmuirmhf7smbzwfmbqrhbmy8hgy"
            val accountFlow = MutableStateFlow<String?>(me)
            val remoteFlow = MutableStateFlow<List<OwnPrivateRoute>>(emptyList())
            val queuedByAccount = mutableMapOf<String, MutableList<(SavedRoute?) -> Unit>>()
            val controller =
                SavedRoutesController(
                    store = InMemoryRoutesStore(),
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = dispatcher,
                    privateRoutes =
                        object : PrivateRoutesBridge {
                            override val routes: StateFlow<List<OwnPrivateRoute>> = remoteFlow
                            override val account: StateFlow<String?> = accountFlow

                            override fun canSavePrivate(): Boolean = true

                            override fun save(
                                draft: PrivateRouteDraft,
                                expectedAccount: String,
                                routeSignature: String?,
                                gpxHash: String?,
                                onQueued: (SavedRoute?) -> Unit,
                            ) {
                                queuedByAccount.getOrPut(expectedAccount) { mutableListOf() }.add(onQueued)
                            }

                            override fun rename(
                                uri: String,
                                name: String,
                            ) {}

                            override fun delete(
                                uri: String,
                                name: String,
                            ) {}

                            override fun refresh() {}
                        },
                )
            controller.load()
            runCurrent()
            val dir =
                Directions(
                    placeUri = "https://www.openstreetmap.org/node/42",
                    place = GeoPoint(47.3820, 8.5400),
                    mode = TravelMode.Bike,
                    position = GeoPoint(47.3700, 8.5400),
                    status = RouteStatus.Found(Route(listOf(GeoPoint(47.3700, 8.5400), GeoPoint(47.3820, 8.5400)), 300.0, 1400.0), "s"),
                )
            controller.toggleSavePlannedRoute("Kunsthaus", dir)
            runCurrent()
            val onQueuedA = queuedByAccount[me]!!.single()

            // Switch to B and tap Keep on the same route (same saveKey).
            accountFlow.value = accountB
            runCurrent()
            controller.toggleSavePlannedRoute("Kunsthaus", dir)
            runCurrent()
            assertEquals(1, queuedByAccount[accountB]?.size)

            // A's late onQueued(null) arrives after switching to B: must NOT clear B's pending reservation!
            onQueuedA(null)
            runCurrent()
            controller.toggleSavePlannedRoute("Kunsthaus", dir)
            runCurrent()
            assertEquals(1, queuedByAccount[accountB]?.size, "A's late onQueued must not clear B's pending save")
        }

    @Test
    fun aPrivateTrackOpenedFromRoutesIsKeptAndATapRemovesItAlsoOnAPhoneWithOnlyThePost() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fakeWrites = FakePrivateRouteWrites(me)
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val controller =
                privateSavedRoutes(
                    InMemoryRoutesStore(),
                    privateWriteController(fakeWrites, accountState, dispatcher),
                    accountState,
                    dispatcher,
                )
            controller.load()
            runCurrent()

            fun openFromRoutes(routes: SavedRoutesController): OpenTrack {
                var opened: OpenTrack? = null
                routes.open(
                    routes.state.value.routes
                        .single()
                        .id,
                ) { name, text ->
                    opened = OpenTrack(assertNotNull(Gpx.read(text)), name, 6L, gpxHash = gpxSha256(text))
                }
                runCurrent()
                return assertNotNull(opened)
            }

            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            assertEquals(1, fakeWrites.stored.size)
            val opened = openFromRoutes(controller)
            assertNotEquals(hikeTrack().gpxHash, opened.gpxHash, "the opened text is built from the post, not the kept file")
            assertTrue(controller.isTrackSaved(opened))
            // A rename in Routes keeps the track on the map matched.
            controller.rename(
                controller.state.value.routes
                    .single()
                    .id,
                "Morning hike",
            )
            runCurrent()
            assertEquals(
                "Morning hike",
                fakeWrites.stored.values
                    .single()
                    .draft.name,
            )
            assertTrue(controller.isTrackSaved(opened), "a renamed private track still shows as kept")
            controller.toggleSaveTrack(opened) { null }
            runCurrent()
            assertTrue(fakeWrites.stored.isEmpty(), "Keep on a kept track removes it and writes no second post")
            assertTrue(
                controller.state.value.routes
                    .isEmpty(),
            )

            // A second phone only has the post, so no hash of the kept file.
            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            val otherPhone =
                privateSavedRoutes(
                    InMemoryRoutesStore(),
                    privateWriteController(fakeWrites, accountState, dispatcher),
                    accountState,
                    dispatcher,
                )
            otherPhone.load()
            otherPhone.refreshPrivate()
            runCurrent()
            assertNull(
                otherPhone.state.value.routes
                    .single()
                    .gpxHash,
            )
            val openedThere = openFromRoutes(otherPhone)
            assertTrue(otherPhone.isTrackSaved(openedThere))
            otherPhone.toggleSaveTrack(openedThere) { null }
            runCurrent()
            assertTrue(fakeWrites.stored.isEmpty(), "Keep on the other phone removes the post and writes no second one")
        }

    @Test
    fun keepTapWhilePrivateTrackDecodesDoesNotSaveTwiceOrDelete() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            var holdDecode = true
            val heldDecode = ArrayDeque<Runnable>()
            val gatedProcessing =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        if (holdDecode) {
                            heldDecode += Runnable { dispatcher.dispatch(context, block) }
                        } else {
                            dispatcher.dispatch(context, block)
                        }
                    }
                }
            val draft =
                assertNotNull(
                    toPrivateRouteDraft(hikeTrack()) { it },
                )
            val rec =
                PrivateRouteRecord(
                    uri = "pubky://$me/priv/maps/v1/posts/r_decode_1",
                    path = "/priv/maps/v1/posts/r_decode_1/e1.json",
                    id = "r_decode_1",
                    editId = "e1",
                    createdAtMs = 1L,
                    draft = draft,
                    // Saved on another phone, so no local original file hash is known.
                    gpxHash = null,
                )
            val openedText = assertNotNull(privateRouteOpenedGpx(rec))
            val openedThere =
                OpenTrack(
                    track = assertNotNull(Gpx.read(openedText)),
                    title = "Hike",
                    openedAt = 2L,
                    gpxHash = gpxSha256(openedText),
                )
            val remoteFlow = MutableStateFlow(listOf(OwnPrivateRoute(rec)))
            val saves = mutableListOf<PrivateRouteDraft>()
            val deletes = mutableListOf<String>()
            val controller =
                SavedRoutesController(
                    store = InMemoryRoutesStore(),
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = gatedProcessing,
                    privateRoutes =
                        object : PrivateRoutesBridge {
                            override val routes: StateFlow<List<OwnPrivateRoute>> = remoteFlow
                            override val account: StateFlow<String?> = MutableStateFlow(me)

                            override fun canSavePrivate(): Boolean = true

                            override fun save(
                                draft: PrivateRouteDraft,
                                expectedAccount: String,
                                routeSignature: String?,
                                gpxHash: String?,
                                onQueued: (SavedRoute?) -> Unit,
                            ) {
                                saves += draft
                            }

                            override fun rename(
                                uri: String,
                                name: String,
                            ) {}

                            override fun delete(
                                uri: String,
                                name: String,
                            ) {
                                deletes += uri
                            }

                            override fun refresh() {}
                        },
                )
            val mapMsgs = mutableListOf<SavedRouteMessage>()
            backgroundScope.launch { controller.mapMessages.collect { mapMsgs += it } }

            controller.load()
            runCurrent()
            assertFalse(heldDecode.isEmpty(), "remote decode should be suspended on processing")
            assertFalse(controller.isTrackSaved(openedThere))

            // Keep tapped in the start-up decode window while the track still looks unkept.
            controller.toggleSaveTrack(openedThere) { openedText }
            runCurrent()
            assertEquals(1, heldDecode.size, "Keep tap must wait for remote decode before dispatching save prep")
            assertTrue(saves.isEmpty(), "Keep tap must wait for remote decode before writing")

            holdDecode = false
            while (heldDecode.isNotEmpty()) heldDecode.removeLast().run()
            runCurrent()

            assertTrue(saves.isEmpty(), "Keep tap while decoding must not write a duplicate post")
            assertTrue(deletes.isEmpty(), "Keep tap while the track looked unkept must not delete it")
            assertTrue(controller.isTrackSaved(openedThere))
            assertEquals(1, controller.state.value.routes.size)
            assertEquals(listOf("Kept “Hike”"), mapMsgs.map { it.text })

            // Tapping Keep again once it shows as kept removes it normally.
            controller.toggleSaveTrack(openedThere) { openedText }
            runCurrent()
            assertEquals(listOf(rec.uri), deletes)
        }

    @Test
    fun keepTapOnPlannedRouteWhileRemoteListDecodesDoesNotSaveTwiceOrDelete() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            var holdDecode = true
            val heldDecode = ArrayDeque<Runnable>()
            val gatedProcessing =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        if (holdDecode) {
                            heldDecode += Runnable { dispatcher.dispatch(context, block) }
                        } else {
                            dispatcher.dispatch(context, block)
                        }
                    }
                }
            val dir =
                Directions(
                    placeUri = "https://www.openstreetmap.org/node/42",
                    place = GeoPoint(47.3820, 8.5400),
                    mode = TravelMode.Bike,
                    position = GeoPoint(47.3700, 8.5400),
                    status = RouteStatus.Found(Route(listOf(GeoPoint(47.3700, 8.5400), GeoPoint(47.3820, 8.5400)), 300.0, 1400.0), "s"),
                )
            val draft = assertNotNull(toPrivateRouteDraft("Kunsthaus", dir) { it })
            val rec =
                PrivateRouteRecord(
                    uri = "pubky://$me/priv/maps/v1/posts/r_decode_plan",
                    path = "/priv/maps/v1/posts/r_decode_plan/e1.json",
                    id = "r_decode_plan",
                    editId = "e1",
                    createdAtMs = 1L,
                    draft = draft,
                    routeSignature = plannedRouteSignature("Kunsthaus", dir),
                )
            val remoteFlow = MutableStateFlow(listOf(OwnPrivateRoute(rec)))
            val saves = mutableListOf<PrivateRouteDraft>()
            val deletes = mutableListOf<String>()
            val controller =
                SavedRoutesController(
                    store = InMemoryRoutesStore(),
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = gatedProcessing,
                    privateRoutes =
                        object : PrivateRoutesBridge {
                            override val routes: StateFlow<List<OwnPrivateRoute>> = remoteFlow
                            override val account: StateFlow<String?> = MutableStateFlow(me)

                            override fun canSavePrivate(): Boolean = true

                            override fun save(
                                draft: PrivateRouteDraft,
                                expectedAccount: String,
                                routeSignature: String?,
                                gpxHash: String?,
                                onQueued: (SavedRoute?) -> Unit,
                            ) {
                                saves += draft
                            }

                            override fun rename(
                                uri: String,
                                name: String,
                            ) {}

                            override fun delete(
                                uri: String,
                                name: String,
                            ) {
                                deletes += uri
                            }

                            override fun refresh() {}
                        },
                )
            val mapMsgs = mutableListOf<SavedRouteMessage>()
            backgroundScope.launch { controller.mapMessages.collect { mapMsgs += it } }

            controller.load()
            runCurrent()
            assertFalse(heldDecode.isEmpty())
            assertFalse(controller.isPlannedRouteSaved("Kunsthaus", dir))

            controller.toggleSavePlannedRoute("Kunsthaus", dir)
            runCurrent()
            assertEquals(1, heldDecode.size, "Keep tap must wait for remote decode before dispatching save prep")
            assertTrue(saves.isEmpty())

            holdDecode = false
            while (heldDecode.isNotEmpty()) heldDecode.removeLast().run()
            runCurrent()

            assertTrue(saves.isEmpty(), "Keep tap while decoding planned route must not save twice")
            assertTrue(deletes.isEmpty(), "Keep tap while planned route looked unkept must not delete it")
            assertTrue(controller.isPlannedRouteSaved("Kunsthaus", dir))
            assertEquals(listOf("Kept “To Kunsthaus by bike”"), mapMsgs.map { it.text })

            controller.toggleSavePlannedRoute("Kunsthaus", dir)
            runCurrent()
            assertEquals(listOf(rec.uri), deletes)
        }

    @Test
    fun keepTapOnNewTrackWhileOtherRemoteRouteDecodesSavesOnceAndMidPrepareSyncDedupes() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            var holdProcessing = true
            val held = ArrayDeque<Runnable>()
            val gatedProcessing =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        if (holdProcessing) {
                            held += Runnable { dispatcher.dispatch(context, block) }
                        } else {
                            dispatcher.dispatch(context, block)
                        }
                    }
                }
            val otherDraft =
                PrivateRouteDraft(
                    name = "Other trail",
                    activity = PrivateRouteActivity.Hiking,
                    waypoints = listOf(PrivateRouteWaypoint("geo:47.10,8.10"), PrivateRouteWaypoint("geo:47.11,8.10")),
                    line = Polyline5.encode(listOf(GeoPoint(47.10, 8.10), GeoPoint(47.11, 8.10))),
                    recorded = true,
                )
            val otherRec =
                PrivateRouteRecord(
                    uri = "pubky://$me/priv/maps/v1/posts/r_other",
                    path = "/priv/maps/v1/posts/r_other/e1.json",
                    id = "r_other",
                    editId = "e1",
                    createdAtMs = 1L,
                    draft = otherDraft,
                )
            val remoteFlow = MutableStateFlow(listOf(OwnPrivateRoute(otherRec)))
            val saves = mutableListOf<PrivateRouteDraft>()
            val controller =
                SavedRoutesController(
                    store = InMemoryRoutesStore(),
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = gatedProcessing,
                    privateRoutes =
                        object : PrivateRoutesBridge {
                            override val routes: StateFlow<List<OwnPrivateRoute>> = remoteFlow
                            override val account: StateFlow<String?> = MutableStateFlow(me)

                            override fun canSavePrivate(): Boolean = true

                            override fun save(
                                draft: PrivateRouteDraft,
                                expectedAccount: String,
                                routeSignature: String?,
                                gpxHash: String?,
                                onQueued: (SavedRoute?) -> Unit,
                            ) {
                                saves += draft
                            }

                            override fun rename(
                                uri: String,
                                name: String,
                            ) {}

                            override fun delete(
                                uri: String,
                                name: String,
                            ) {}

                            override fun refresh() {}
                        },
                )
            controller.load()
            runCurrent()
            assertFalse(held.isEmpty())

            // Two quick Keep taps while another remote route decodes must still save the new track once.
            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()

            holdProcessing = false
            while (held.isNotEmpty()) held.removeFirst().run()
            runCurrent()
            assertEquals(1, saves.size)

            // Also verify a matching route arriving mid-prepare (while toggleSaveTrack prepares draft) dedupes.
            val hikeDraft = assertNotNull(toPrivateRouteDraft(hikeTrack()) { it })
            val hikeRec =
                PrivateRouteRecord(
                    uri = "pubky://$me/priv/maps/v1/posts/r_hike_sync",
                    path = "/priv/maps/v1/posts/r_hike_sync/e1.json",
                    id = "r_hike_sync",
                    editId = "e1",
                    createdAtMs = 2L,
                    draft = hikeDraft,
                    gpxHash = null,
                )
            val openedHikeText = assertNotNull(privateRouteOpenedGpx(hikeRec))
            val openedHikeTrack =
                OpenTrack(
                    track = assertNotNull(Gpx.read(openedHikeText)),
                    title = "Hike",
                    openedAt = 3L,
                    gpxHash = gpxSha256(openedHikeText),
                )
            holdProcessing = true
            controller.toggleSaveTrack(openedHikeTrack) { openedHikeText }
            runCurrent()
            assertEquals(1, held.size, "toggleSaveTrack should be suspended preparing its draft")
            remoteFlow.value = listOf(OwnPrivateRoute(otherRec), OwnPrivateRoute(hikeRec))
            runCurrent()
            assertEquals(2, held.size, "remote decode for hikeRec should also be suspended")
            // Run toggleSaveTrack's prepare block FIRST (held[0]) before remote decode finishes (held[1]).
            holdProcessing = false
            held.removeFirst().run()
            runCurrent()
            assertEquals(1, saves.size, "toggleSaveTrack must wait for mid-prepare remote decode before saving")
            while (held.isNotEmpty()) held.removeFirst().run()
            runCurrent()
            assertEquals(1, saves.size, "mid-prepare synced route must prevent duplicate save")
            assertTrue(controller.isTrackSaved(openedHikeTrack))
        }

    @Test
    fun accountSwitchOrExperimentalOffDuringSuspendedDecodeAbortsKeepTapWithoutDeletingOrPhoneFallback() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            var holdDecode = false
            val heldDecode = ArrayDeque<Runnable>()
            val gatedProcessing =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        if (holdDecode) {
                            heldDecode += Runnable { dispatcher.dispatch(context, block) }
                        } else {
                            dispatcher.dispatch(context, block)
                        }
                    }
                }
            val accountB = "o3fmowhpmn7nifmt6cfaebex3nmuirmhf7smbzwfmbqrhbmy8hgy"
            val accountFlow = MutableStateFlow<String?>(me)
            var experimentalOn = true
            val draft = assertNotNull(toPrivateRouteDraft(hikeTrack()) { it })
            val recA =
                PrivateRouteRecord(
                    uri = "pubky://$me/priv/maps/v1/posts/r_sw_a",
                    path = "/priv/maps/v1/posts/r_sw_a/e1.json",
                    id = "r_sw_a",
                    editId = "e1",
                    createdAtMs = 1L,
                    draft = draft,
                )
            val recB =
                PrivateRouteRecord(
                    uri = "pubky://$accountB/priv/maps/v1/posts/r_sw_b",
                    path = "/priv/maps/v1/posts/r_sw_b/e1.json",
                    id = "r_sw_b",
                    editId = "e1",
                    createdAtMs = 2L,
                    draft = draft,
                )
            val otherDraft = draft.copy(name = "Other trail")
            val otherRecB =
                PrivateRouteRecord(
                    uri = "pubky://$accountB/priv/maps/v1/posts/r_sw_other",
                    path = "/priv/maps/v1/posts/r_sw_other/e1.json",
                    id = "r_sw_other",
                    editId = "e1",
                    createdAtMs = 3L,
                    draft = otherDraft,
                )
            val openedText = assertNotNull(privateRouteOpenedGpx(recA))
            val openedTrack =
                OpenTrack(
                    track = assertNotNull(Gpx.read(openedText)),
                    title = "Hike",
                    openedAt = 4L,
                    gpxHash = gpxSha256(openedText),
                )
            val remoteFlow = MutableStateFlow(listOf(OwnPrivateRoute(recA), OwnPrivateRoute(recB)))
            val store = InMemoryRoutesStore()
            val saves = mutableListOf<Pair<String, PrivateRouteDraft>>()
            val deletes = mutableListOf<String>()
            val controller =
                SavedRoutesController(
                    store = store,
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = gatedProcessing,
                    privateRoutes =
                        object : PrivateRoutesBridge {
                            override val routes: StateFlow<List<OwnPrivateRoute>> = remoteFlow
                            override val account: StateFlow<String?> = accountFlow

                            override fun canSavePrivate(): Boolean = experimentalOn

                            override fun save(
                                draft: PrivateRouteDraft,
                                expectedAccount: String,
                                routeSignature: String?,
                                gpxHash: String?,
                                onQueued: (SavedRoute?) -> Unit,
                            ) {
                                saves += expectedAccount to draft
                            }

                            override fun rename(
                                uri: String,
                                name: String,
                            ) {}

                            override fun delete(
                                uri: String,
                                name: String,
                            ) {
                                deletes += uri
                            }

                            override fun refresh() {}
                        },
                )
            val mapMsgs = mutableListOf<SavedRouteMessage>()
            backgroundScope.launch { controller.mapMessages.collect { mapMsgs += it } }

            controller.load()
            runCurrent()
            assertTrue(controller.isTrackSaved(openedTrack), "account A initially shows recA as kept")

            // 1. Tap Keep on A's shown route while a new decode for A is suspended, then switch A -> B
            // before handling runs. B also owns recB with the same track, so neither A's nor B's route may
            // be deleted, nothing is saved into B, and B sees no message.
            val otherRecA =
                PrivateRouteRecord(
                    uri = "pubky://$me/priv/maps/v1/posts/r_sw_a2",
                    path = "/priv/maps/v1/posts/r_sw_a2/e1.json",
                    id = "r_sw_a2",
                    editId = "e1",
                    createdAtMs = 4L,
                    draft = otherDraft,
                )
            holdDecode = true
            remoteFlow.value = listOf(OwnPrivateRoute(recA), OwnPrivateRoute(otherRecA), OwnPrivateRoute(recB))
            runCurrent()
            assertFalse(heldDecode.isEmpty())

            controller.toggleSaveTrack(openedTrack) { openedText }
            accountFlow.value = accountB
            holdDecode = false
            while (heldDecode.isNotEmpty()) heldDecode.removeFirst().run()
            runCurrent()

            assertTrue(deletes.isEmpty(), "A -> B between tap and handling must not delete A's or B's route")
            assertTrue(saves.isEmpty(), "A -> B between tap and handling must never save A's route into B")
            assertTrue(store.list().isEmpty(), "A -> B between tap and handling must never fall back to phone routes")
            assertTrue(mapMsgs.isEmpty(), "A -> B between tap and handling must emit no message on B")

            // 2. Experimental turned off while remote decode for B is suspended: aborts with SAVE_FAILED, no phone fallback.
            holdDecode = true
            remoteFlow.value = listOf(OwnPrivateRoute(otherRecB))
            runCurrent()
            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            experimentalOn = false
            holdDecode = false
            while (heldDecode.isNotEmpty()) heldDecode.removeFirst().run()
            runCurrent()

            assertTrue(saves.isEmpty())
            assertTrue(store.list().isEmpty(), "Experimental turned off during Keep wait must not fall back to phone")
            assertEquals(listOf(SavedRoutesController.SAVE_FAILED), mapMsgs.map { it.text })
        }

    @Test
    fun twoPrivateRoutesWithSameLineAndDifferentNamesMatchByTitleAndRemoveOlderWhenOpened() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fakeWrites = FakePrivateRouteWrites(me)
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val controller =
                privateSavedRoutes(
                    InMemoryRoutesStore(),
                    privateWriteController(fakeWrites, accountState, dispatcher),
                    accountState,
                    dispatcher,
                )
            controller.load()
            runCurrent()

            val walkGpx =
                "<gpx><trk><name>Walk route</name><trkseg>" +
                    "<trkpt lat=\"47.3700\" lon=\"8.5400\"/><trkpt lat=\"47.3820\" lon=\"8.5400\"/>" +
                    "</trkseg></trk></gpx>"
            val bikeGpx =
                "<gpx><trk><name>Bike route</name><trkseg>" +
                    "<trkpt lat=\"47.3700\" lon=\"8.5400\"/><trkpt lat=\"47.3820\" lon=\"8.5400\"/>" +
                    "</trkseg></trk></gpx>"
            controller.toggleSaveTrack(OpenTrack(assertNotNull(Gpx.read(walkGpx)), "Walk route", 1L, gpxSha256(walkGpx))) { walkGpx }
            runCurrent()
            controller.toggleSaveTrack(OpenTrack(assertNotNull(Gpx.read(bikeGpx)), "Bike route", 2L, gpxSha256(bikeGpx))) { bikeGpx }
            runCurrent()
            assertEquals(
                listOf("Bike route", "Walk route"),
                controller.state.value.routes
                    .map { it.name },
            )

            // On a second phone without local original gpxHash values, both share the same openedGpxHash.
            val otherPhone =
                privateSavedRoutes(
                    InMemoryRoutesStore(),
                    privateWriteController(fakeWrites, accountState, dispatcher),
                    accountState,
                    dispatcher,
                )
            otherPhone.load()
            otherPhone.refreshPrivate()
            runCurrent()
            val olderOnOther =
                otherPhone.state.value.routes
                    .first { it.name == "Walk route" }
            assertEquals(
                otherPhone.state.value.routes[0]
                    .openedGpxHash,
                otherPhone.state.value.routes[1]
                    .openedGpxHash,
            )

            var openedOlder: OpenTrack? = null
            otherPhone.open(olderOnOther.id) { name, text ->
                openedOlder = OpenTrack(assertNotNull(Gpx.read(text)), name, 3L, gpxHash = gpxSha256(text))
            }
            runCurrent()
            val track = assertNotNull(openedOlder)
            assertTrue(otherPhone.isTrackSaved(track))

            otherPhone.toggleSaveTrack(track) { null }
            runCurrent()
            assertEquals(
                listOf("Bike route"),
                otherPhone.state.value.routes
                    .map { it.name },
            )
            assertEquals(listOf("Bike route"), fakeWrites.stored.values.map { it.draft.name })
        }

    @Test
    fun twoPrivateRoutesWithSameLineAndSameNameNeverDeleteOnKeepTap() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fakeWrites = FakePrivateRouteWrites(me)
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val controller =
                privateSavedRoutes(
                    InMemoryRoutesStore(),
                    privateWriteController(fakeWrites, accountState, dispatcher),
                    accountState,
                    dispatcher,
                )
            controller.load()
            runCurrent()

            val morningGpx =
                "<gpx><trk><name>Loop</name><desc>Morning</desc><trkseg>" +
                    "<trkpt lat=\"47.3700\" lon=\"8.5400\"/><trkpt lat=\"47.3820\" lon=\"8.5400\"/>" +
                    "</trkseg></trk></gpx>"
            val eveningGpx =
                "<gpx><trk><name>Loop</name><desc>Evening</desc><trkseg>" +
                    "<trkpt lat=\"47.3700\" lon=\"8.5400\"/><trkpt lat=\"47.3820\" lon=\"8.5400\"/>" +
                    "</trkseg></trk></gpx>"
            controller.toggleSaveTrack(OpenTrack(assertNotNull(Gpx.read(morningGpx)), "Loop", 1L, gpxSha256(morningGpx))) { morningGpx }
            runCurrent()
            controller.toggleSaveTrack(OpenTrack(assertNotNull(Gpx.read(eveningGpx)), "Loop", 2L, gpxSha256(eveningGpx))) { eveningGpx }
            runCurrent()
            assertEquals(2, controller.state.value.routes.size)

            val olderId =
                controller.state.value.routes
                    .last()
                    .id
            var opened: OpenTrack? = null
            controller.open(olderId) { name, text ->
                opened = OpenTrack(assertNotNull(Gpx.read(text)), name, 3L, gpxHash = gpxSha256(text))
            }
            runCurrent()
            val track = assertNotNull(opened)
            assertFalse(controller.isTrackSaved(track), "ambiguous same-name routes must not pick one to remove")

            controller.toggleSaveTrack(track) { null }
            runCurrent()
            assertEquals(2, controller.state.value.routes.size, "neither same-name route may be deleted")
            assertEquals(2, fakeWrites.stored.size)
        }

    @Test
    fun deleteOneOfTwoSameLinePrivateRoutesAndUndoRestoresIt() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fakeWrites = FakePrivateRouteWrites(me)
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val controller =
                privateSavedRoutes(
                    InMemoryRoutesStore(),
                    privateWriteController(fakeWrites, accountState, dispatcher),
                    accountState,
                    dispatcher,
                )
            controller.load()
            runCurrent()

            val screenMsgs = mutableListOf<SavedRouteMessage>()
            backgroundScope.launch { controller.screenMessages.collect { screenMsgs += it } }

            // Route 2 is saved from Route 1's nameless opened GPX text (so its gpxHash == Route 1's openedGpxHash),
            // then Route 1 is saved from HIKE_GPX.
            val dummyRecord =
                PrivateRouteRecord(
                    uri = "pubky://$me/priv/maps/v1/posts/dummy",
                    path = "/priv/maps/v1/posts/dummy/edit.json",
                    id = "dummy",
                    editId = "edit",
                    createdAtMs = 1L,
                    draft = assertNotNull(toPrivateRouteDraft(hikeTrack())),
                )
            val openedText = assertNotNull(privateRouteOpenedGpx(dummyRecord))
            val openedHash = gpxSha256(openedText)
            controller.toggleSaveTrack(
                OpenTrack(assertNotNull(Gpx.read(openedText)), "Second loop", 8L, gpxHash = openedHash),
            ) { openedText }
            runCurrent()
            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            assertEquals(2, controller.state.value.routes.size)

            val secondRow =
                controller.state.value.routes
                    .first { it.name == "Second loop" }
            controller.delete(secondRow.id)
            runCurrent()
            assertEquals(
                listOf("Hike"),
                controller.state.value.routes
                    .map { it.name },
            )

            val undo = assertNotNull(screenMsgs.last().undo)
            undo.invoke()
            runCurrent()
            assertEquals(
                setOf("Hike", "Second loop"),
                controller.state.value.routes
                    .map { it.name }
                    .toSet(),
            )
            assertEquals(2, fakeWrites.stored.size)
        }

    @Test
    fun renameAfterOpeningStaysKeptOnlyWhileOneRouteMatches() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fakeWrites = FakePrivateRouteWrites(me)
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val controller =
                privateSavedRoutes(
                    InMemoryRoutesStore(),
                    privateWriteController(fakeWrites, accountState, dispatcher),
                    accountState,
                    dispatcher,
                )
            controller.load()
            runCurrent()

            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            var opened: OpenTrack? = null
            controller.open(
                controller.state.value.routes
                    .single()
                    .id,
            ) { name, text ->
                opened = OpenTrack(assertNotNull(Gpx.read(text)), name, 9L, gpxHash = gpxSha256(text))
            }
            runCurrent()
            val track = assertNotNull(opened)

            controller.rename(
                controller.state.value.routes
                    .single()
                    .id,
                "Morning hike",
            )
            runCurrent()
            assertTrue(controller.isTrackSaved(track), "a rename after opening still matches when only one route matches")

            val otherGpx =
                "<gpx><trk><name>Evening hike</name><trkseg>" +
                    "<trkpt lat=\"47.3700\" lon=\"8.5400\"/><trkpt lat=\"47.3820\" lon=\"8.5400\"/>" +
                    "</trkseg></trk></gpx>"
            controller.toggleSaveTrack(OpenTrack(assertNotNull(Gpx.read(otherGpx)), "Evening hike", 10L, gpxSha256(otherGpx))) { otherGpx }
            runCurrent()
            assertFalse(
                controller.isTrackSaved(track),
                "once two routes match the opened hash and neither has the old title, it is ambiguous",
            )
            controller.toggleSaveTrack(track) { null }
            runCurrent()
            assertEquals(
                setOf("Morning hike", "Evening hike"),
                controller.state.value.routes
                    .map { it.name }
                    .toSet(),
            )
        }

    @Test
    fun exactGpxHashMatchWinsOverOpenedGpxHashMatches() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fakeWrites = FakePrivateRouteWrites(me)
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val controller =
                privateSavedRoutes(
                    InMemoryRoutesStore(),
                    privateWriteController(fakeWrites, accountState, dispatcher),
                    accountState,
                    dispatcher,
                )
            controller.load()
            runCurrent()

            // Route 2 is saved from Route 1's nameless opened GPX text (whose hash == Route 1's openedGpxHash),
            // then Route 1 is saved from HIKE_GPX, both given the same title "Hike" so openedGpxHash alone would be ambiguous.
            val dummyRecord =
                PrivateRouteRecord(
                    uri = "pubky://$me/priv/maps/v1/posts/dummy",
                    path = "/priv/maps/v1/posts/dummy/edit.json",
                    id = "dummy",
                    editId = "edit",
                    createdAtMs = 1L,
                    draft = assertNotNull(toPrivateRouteDraft(hikeTrack())),
                )
            val openedText = assertNotNull(privateRouteOpenedGpx(dummyRecord))
            val openedHash = gpxSha256(openedText)
            controller.toggleSaveTrack(
                OpenTrack(assertNotNull(Gpx.read(openedText)), "Hike", 8L, gpxHash = openedHash),
            ) { openedText }
            runCurrent()
            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            assertEquals(2, controller.state.value.routes.size)

            // Opening a track whose own gpxHash equals openedHash matches Route 2 (its exact gpxHash)
            // even though two routes share openedGpxHash and name.
            val exactTrack = OpenTrack(assertNotNull(Gpx.read(openedText)), "Hike", 9L, gpxHash = openedHash)
            assertTrue(controller.isTrackSaved(exactTrack))
            controller.toggleSaveTrack(exactTrack) { null }
            runCurrent()
            val remaining =
                controller.state.value.routes
                    .single()
            assertEquals(gpxSha256(HIKE_GPX), remaining.gpxHash, "the route matching by its own gpxHash must be the one removed")
        }

    @Test
    fun aSaveDroppedBeforeItsRouteWasDecodedLetsTheNextKeepTapSave() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            var holdProcessing = false
            val held = ArrayDeque<Runnable>()
            val gatedProcessing =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        if (holdProcessing) {
                            held +=
                                Runnable {
                                    dispatcher.dispatch(
                                        context,
                                        block,
                                    )
                                }
                        } else {
                            dispatcher.dispatch(context, block)
                        }
                    }
                }
            val remoteFlow = MutableStateFlow<List<OwnPrivateRoute>>(emptyList())
            val saves = mutableListOf<Pair<PrivateRouteDraft, (SavedRoute?) -> Unit>>()
            val controller =
                SavedRoutesController(
                    store = InMemoryRoutesStore(),
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = gatedProcessing,
                    privateRoutes =
                        object : PrivateRoutesBridge {
                            override val routes: StateFlow<List<OwnPrivateRoute>> = remoteFlow
                            override val account: StateFlow<String?> = MutableStateFlow(me)

                            override fun canSavePrivate(): Boolean = true

                            override fun save(
                                draft: PrivateRouteDraft,
                                expectedAccount: String,
                                routeSignature: String?,
                                gpxHash: String?,
                                onQueued: (SavedRoute?) -> Unit,
                            ) {
                                saves += draft to onQueued
                            }

                            override fun rename(
                                uri: String,
                                name: String,
                            ) {}

                            override fun delete(
                                uri: String,
                                name: String,
                            ) {}

                            override fun refresh() {}
                        },
                )
            controller.load()
            runCurrent()

            fun queued(draft: PrivateRouteDraft): PrivateRouteRecord {
                val id = "0032SSN7Q4EV${saves.size}"
                return PrivateRouteRecord(
                    "pubky://$me/priv/maps/v1/posts/$id",
                    "/priv/maps/v1/posts/$id/0032SSN7Q4EW.json",
                    id,
                    "0032SSN7Q4EW",
                    1L,
                    draft,
                )
            }

            // The outbox lists the queued route, then drops its write while the list still decodes.
            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            val (draft, onQueued) = saves.single()
            val record = queued(draft)
            holdProcessing = true
            remoteFlow.value = listOf(OwnPrivateRoute(record, pending = true))
            onQueued(privateRouteQueuedSummary(record))
            runCurrent()
            remoteFlow.value = emptyList()
            runCurrent()
            holdProcessing = false
            while (held.isNotEmpty()) held.removeFirst().run()
            runCurrent()
            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            assertEquals(2, saves.size, "a Keep tap after a dropped save saves again")

            // The write was already dropped when the outbox answered.
            saves.last().second(privateRouteQueuedSummary(queued(saves.last().first)))
            runCurrent()
            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            assertEquals(3, saves.size, "a Keep tap after a save the outbox no longer lists saves again")
        }

    @Test
    fun doubleKeepTapOnKeptPrivateRouteWhileListDecodesRemovesItOnceAndNeverSavesItAgain() =
        runTest(StandardTestDispatcher()) {
            val rig = KeepTapRig(this, me)
            val rec = rig.record(me, "r_tap_1")
            val opened = rig.openedFrom(rec)
            rig.remote.value = listOf(OwnPrivateRoute(rec))
            rig.controller.load()
            runCurrent()
            assertTrue(rig.controller.isTrackSaved(opened))

            // A sync brings another route whose decode is still running while Keep is tapped twice.
            rig.hold = true
            rig.remote.value = listOf(OwnPrivateRoute(rec), OwnPrivateRoute(rig.record(me, "r_tap_2", "Other trail")))
            runCurrent()
            rig.controller.toggleSaveTrack(opened) { null }
            rig.controller.toggleSaveTrack(opened) { null }
            runCurrent()
            rig.release()
            runCurrent()

            assertEquals(listOf(rec.uri), rig.deletes, "both taps were made on a kept route: one removal")
            assertTrue(rig.saves.isEmpty(), "a tap on a route shown as kept never saves it again")
            assertEquals(listOf("Removed “Hike”"), rig.messages.map { it.text }, "the first removal's Undo stays on screen")
            assertNotNull(rig.messages.single().undo)
            assertTrue(
                rig.controller.state.value.routes
                    .none { it.uri == rec.uri },
            )
        }

    @Test
    fun keepTapOnCachedPrivateRouteRemovesThatOwnersRouteAndNeverTheNextAccounts() =
        runTest(StandardTestDispatcher()) {
            val accountB = "o3fmowhpmn7nifmt6cfaebex3nmuirmhf7smbzwfmbqrhbmy8hgy"
            val rig = KeepTapRig(this, me)
            // Cached private routes show while the restored grant is still unknown (no private saves yet).
            rig.canSave = false
            val recA = rig.record(me, "r_own_a")
            val recB = rig.record(accountB, "r_own_b")
            val opened = rig.openedFrom(recA)
            rig.remote.value = listOf(OwnPrivateRoute(recA), OwnPrivateRoute(recB))
            rig.controller.load()
            runCurrent()
            assertTrue(rig.controller.isTrackSaved(opened))

            rig.hold = true
            rig.remote.value =
                listOf(OwnPrivateRoute(recA), OwnPrivateRoute(recB), OwnPrivateRoute(rig.record(me, "r_own_a2", "Other trail")))
            runCurrent()
            rig.controller.toggleSaveTrack(opened) { null }
            runCurrent()
            rig.account.value = accountB
            rig.release()
            runCurrent()

            assertEquals(listOf(recA.uri), rig.deletes, "the tap removes A's route, never B's route of the same track")
            assertTrue(rig.controller.isTrackSaved(opened), "B's route stays kept")

            // A tap on B's route, and A is back before it runs: nothing is removed, nothing said on A's screen.
            rig.messages.clear()
            rig.controller.toggleSaveTrack(opened) { null }
            rig.account.value = me
            runCurrent()
            assertEquals(listOf(recA.uri), rig.deletes)
            assertTrue(rig.messages.isEmpty())
        }

    @Test
    fun keepTapBeforeThePrivateRouteListKnowsTheSignedInAccountSavesForThatAccount() =
        runTest(StandardTestDispatcher()) {
            // Signed in with private saves on, while the private route list has not read its account yet.
            val rig = KeepTapRig(this, null, live = me)
            rig.controller.load()
            runCurrent()

            rig.controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            assertTrue(rig.saves.isEmpty(), "waits for the account")
            assertTrue(rig.messages.isEmpty())

            rig.account.value = me
            runCurrent()
            assertEquals(listOf(me), rig.saves, "the same account arrived: the tap saves for it")
            assertTrue(rig.messages.isEmpty())
            assertTrue(rig.store.list().isEmpty())
        }

    @Test
    fun keepTapOnPhoneRouteRemovesItWhenExperimentalTurnsOffDuringTheDecode() =
        runTest(StandardTestDispatcher()) {
            val rig = KeepTapRig(this, me)
            rig.canSave = false
            rig.remote.value = listOf(OwnPrivateRoute(rig.record(me, "r_phone_1", "Other trail")))
            rig.controller.load()
            runCurrent()
            rig.controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            assertEquals(1, rig.store.list().size, "kept on the phone while private saves are off")

            rig.canSave = true
            rig.hold = true
            rig.remote.value = rig.remote.value + OwnPrivateRoute(rig.record(me, "r_phone_2", "Third trail"))
            runCurrent()
            rig.controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            rig.canSave = false
            rig.release()
            runCurrent()

            assertTrue(rig.store.list().isEmpty(), "a phone route is removed whatever Experimental says")
            assertEquals("Removed “Hike”", rig.messages.last().text)
            assertTrue(rig.deletes.isEmpty() && rig.saves.isEmpty())
        }

    @Test
    fun accountSwitchDuringSuspendedInitialDecodeAbortsKeepSaveWithoutSavingOrMessage() =
        runTest(StandardTestDispatcher()) {
            val accountB = "o3fmowhpmn7nifmt6cfaebex3nmuirmhf7smbzwfmbqrhbmy8hgy"
            val rig = KeepTapRig(this, me)
            val recA = rig.record(me, "r_init_a")
            val recB = rig.record(accountB, "r_init_b")
            rig.hold = true
            rig.remote.value = listOf(OwnPrivateRoute(recA), OwnPrivateRoute(recB))
            rig.controller.load()
            runCurrent()
            assertFalse(rig.controller.isTrackSaved(hikeTrack()), "undecoded recA is not shown as kept yet")

            rig.controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            rig.account.value = accountB
            rig.release()
            runCurrent()

            assertTrue(rig.saves.isEmpty(), "A -> B during suspended initial decode must not save into B")
            assertTrue(rig.deletes.isEmpty(), "A -> B during suspended initial decode must not delete B's route")
            assertTrue(rig.store.list().isEmpty(), "A -> B during suspended initial decode must not fall back to phone")
            assertTrue(rig.messages.isEmpty(), "A -> B during suspended initial decode must emit no message on B")
        }

    /** A private-route bridge with a held decode, a switchable account and Experimental, recording what it is asked. */
    private class KeepTapRig(
        scope: kotlinx.coroutines.test.TestScope,
        account: String?,
        private val live: String? = null,
    ) {
        private val dispatcher = StandardTestDispatcher(scope.testScheduler)
        private val held = ArrayDeque<Runnable>()
        var hold = false
        var canSave = true
        val account = MutableStateFlow(account)
        val remote = MutableStateFlow<List<OwnPrivateRoute>>(emptyList())
        val store = InMemoryRoutesStore()
        val saves = mutableListOf<String>()
        val deletes = mutableListOf<String>()
        val messages = mutableListOf<SavedRouteMessage>()
        private val processing =
            object : CoroutineDispatcher() {
                override fun dispatch(
                    context: CoroutineContext,
                    block: Runnable,
                ) {
                    if (hold) held += Runnable { dispatcher.dispatch(context, block) } else dispatcher.dispatch(context, block)
                }
            }
        val controller =
            SavedRoutesController(
                store = store,
                scope = scope.backgroundScope,
                clock = FixedClock(1_795_608_000_000L),
                processing = processing,
                privateRoutes =
                    object : PrivateRoutesBridge {
                        override val routes: StateFlow<List<OwnPrivateRoute>> = remote
                        override val account: StateFlow<String?> = this@KeepTapRig.account

                        override fun canSavePrivate(): Boolean = canSave

                        override fun liveAccount(): String? = live ?: this@KeepTapRig.account.value

                        override fun save(
                            draft: PrivateRouteDraft,
                            expectedAccount: String,
                            routeSignature: String?,
                            gpxHash: String?,
                            onQueued: (SavedRoute?) -> Unit,
                        ) {
                            saves += expectedAccount
                        }

                        override fun rename(
                            uri: String,
                            name: String,
                        ) {}

                        override fun delete(
                            uri: String,
                            name: String,
                        ) {
                            deletes += uri
                        }

                        override fun refresh() {}
                    },
            )

        init {
            scope.backgroundScope.launch { controller.mapMessages.collect { messages += it } }
        }

        fun release() {
            hold = false
            while (held.isNotEmpty()) held.removeFirst().run()
        }

        fun record(
            owner: String,
            id: String,
            name: String = "Hike",
        ): PrivateRouteRecord =
            PrivateRouteRecord(
                uri = "pubky://$owner/priv/maps/v1/posts/$id",
                path = "/priv/maps/v1/posts/$id/e1.json",
                id = id,
                editId = "e1",
                createdAtMs = 1L,
                draft =
                    assertNotNull(
                        toPrivateRouteDraft(OpenTrack(assertNotNull(Gpx.read(HIKE_GPX)), name, 5L, gpxSha256(HIKE_GPX))) { it },
                    ),
            )

        fun openedFrom(rec: PrivateRouteRecord): OpenTrack {
            val text = assertNotNull(privateRouteOpenedGpx(rec))
            return OpenTrack(assertNotNull(Gpx.read(text)), rec.draft.name, 4L, gpxSha256(text))
        }
    }

    private fun hikeSavedPlaceholder(): SavedRoute =
        SavedRoute("tmp", "Tmp", SavedRouteKind.Track, null, 1.0, null, null, null, 0, emptyList(), emptyList(), 0L)

    private class FixedClock(
        private val millis: Long,
    ) : Clock {
        override fun now(): Instant = Instant.fromEpochMilliseconds(millis)
    }

    @Test
    fun queuedDeleteCompletingWhileExperimentalOffClearsHiddenFlagWhenLastRouteGone() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val user = AccountUser(me, "Alice", null)
            val cachedUser = CachedAccount(me, "Alice", null, emptyList(), emptyList())
            val accountState =
                MutableStateFlow<AccountState>(
                    AccountState.SignedIn(
                        user = user,
                        cached = cachedUser,
                        connection = Connection.Online,
                        typedPostsGranted = true,
                        privateRoutesGranted = true,
                    ),
                )
            val writeStore = MemoryWriteStore()
            val fakeWrites = FakePrivateRouteWrites(me)
            var typedPostsOn = true
            val fs = FakeFileSystem()
            val cache = FilePrivateRouteCache(fs) { "/cache/private-routes.json".toPath() }

            fun makeWrites() =
                WriteController(
                    writes = { fakeWrites },
                    store = writeStore,
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = accountState,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = typedPostsOn) },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_795_608_000_000L },
                    webPages = NoWebPages,
                    privateRouteCache = cache,
                    privateRoutesEnabled = { typedPostsOn },
                )

            val writes1 = makeWrites()
            runCurrent()
            val draft =
                PrivateRouteDraft(
                    name = "Solo",
                    activity = PrivateRouteActivity.Hiking,
                    waypoints = listOf(PrivateRouteWaypoint("geo:47.37,8.54"), PrivateRouteWaypoint("geo:47.39,8.56")),
                    line = Polyline5.encode(listOf(GeoPoint(47.37, 8.54), GeoPoint(47.39, 8.56))),
                )
            writes1.savePrivateRoute(draft, me)
            runCurrent()
            val saved =
                writes1.privateRoutes.value
                    .single()
                    .record

            // Queue delete while offline, switch Experimental off, then come online while still off.
            accountState.value =
                AccountState.SignedIn(
                    user = user,
                    cached = cachedUser,
                    connection = Connection.Offline,
                    typedPostsGranted = true,
                    privateRoutesGranted = true,
                )
            runCurrent()
            writes1.deletePrivateRoute(saved.uri, saved.draft.name)
            runCurrent()
            typedPostsOn = false
            writes1.setTypedPostsEnabled(false)
            runCurrent()
            assertTrue(writes1.privateRoutesHidden.value)

            val callsBeforeOnline = fakeWrites.listCalls
            accountState.value =
                AccountState.SignedIn(
                    user = user,
                    cached = cachedUser,
                    connection = Connection.Online,
                    typedPostsGranted = true,
                    privateRoutesGranted = true,
                )
            runCurrent()

            assertTrue(fakeWrites.stored.isEmpty(), "queued delete must execute on homeserver")
            assertEquals(callsBeforeOnline + 1, fakeWrites.listCalls, "reconcile must check /priv/maps/v1/posts/ once")
            assertEquals(1, fakeWrites.lastLimit, "reconcile must use a 1-item check")
            assertFalse(writeStore.hasPrivateRoutes(), "last route gone while Experimental is off clears persisted flag")
            assertFalse(writes1.privateRoutesHidden.value, "hidden banner must clear once the last route is deleted")

            // Restarting with Experimental still off sees no hidden-routes notice and scans nothing.
            val callsAfterDelete = fakeWrites.listCalls
            val writes2 = makeWrites()
            runCurrent()
            assertFalse(writes2.privateRoutesHidden.value)
            assertEquals(callsAfterDelete, fakeWrites.listCalls)
        }

    @Test
    fun queuedDeleteWhileExperimentalOffRespectsUndoAndRetriesFailedReconcileOrScan() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val user = AccountUser(me, "Alice", null)
            val cachedUser = CachedAccount(me, "Alice", null, emptyList(), emptyList())
            val accountState =
                MutableStateFlow<AccountState>(
                    AccountState.SignedIn(
                        user = user,
                        cached = cachedUser,
                        connection = Connection.Online,
                        typedPostsGranted = true,
                        privateRoutesGranted = true,
                    ),
                )
            val writeStore = MemoryWriteStore()
            val fs = FakeFileSystem()
            val cache = FilePrivateRouteCache(fs) { "/cache/private-routes.json".toPath() }
            var reconcileGate: CompletableDeferred<Unit>? = null
            var failScans = 0
            val fakeWrites =
                object : FakePrivateRouteWrites(me) {
                    override suspend fun privateRoutes(
                        limit: Int,
                        knownEditIds: Map<String, String>,
                    ): PrivateRouteScanResult {
                        val gate = reconcileGate
                        if (failScans > 0) {
                            gate?.await()
                            failScans--
                            listCalls++
                            throw CoreFailure.Network("transient")
                        }
                        // Capture the scan before suspending so tests can prove stale empty results
                        // read before an Undo/toggle do not overwrite newer state.
                        val result = super.privateRoutes(limit, knownEditIds)
                        gate?.await()
                        return result
                    }
                }
            var typedPostsOn = true
            val writes =
                WriteController(
                    writes = { fakeWrites },
                    store = writeStore,
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = accountState,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = typedPostsOn) },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_795_608_000_000L },
                    webPages = NoWebPages,
                    privateRouteCache = cache,
                    privateRoutesEnabled = { typedPostsOn },
                )
            runCurrent()
            val draft =
                PrivateRouteDraft(
                    name = "Solo",
                    activity = PrivateRouteActivity.Hiking,
                    waypoints = listOf(PrivateRouteWaypoint("geo:47.37,8.54"), PrivateRouteWaypoint("geo:47.39,8.56")),
                    line = Polyline5.encode(listOf(GeoPoint(47.37, 8.54), GeoPoint(47.39, 8.56))),
                )
            writes.savePrivateRoute(draft, me)
            runCurrent()
            val saved =
                writes.privateRoutes.value
                    .single()
                    .record

            // 1. Failed reconcile stays safe, then flush() retries while Experimental is still off.
            accountState.value =
                AccountState.SignedIn(user, cachedUser, Connection.Offline, typedPostsGranted = true, privateRoutesGranted = true)
            runCurrent()
            writes.deletePrivateRoute(saved.uri, saved.draft.name)
            runCurrent()
            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            runCurrent()

            failScans = 1
            accountState.value =
                AccountState.SignedIn(user, cachedUser, Connection.Online, typedPostsGranted = true, privateRoutesGranted = true)
            runCurrent()
            assertTrue(writeStore.hasPrivateRoutes(), "failed reconcile must keep hidden flag")
            assertTrue(writes.privateRoutesHidden.value)

            writes.flush()
            runCurrent()
            assertFalse(writeStore.hasPrivateRoutes(), "flush retries pending reconcile while Experimental is off")
            assertFalse(writes.privateRoutesHidden.value)

            // 2. If Undo queues SavePrivateRoute while an empty reconcile is in flight, the stale empty scan must not clear the flag.
            typedPostsOn = true
            writes.setTypedPostsEnabled(true)
            runCurrent()
            writes.savePrivateRoute(draft, me)
            runCurrent()
            val saved2 =
                writes.privateRoutes.value
                    .single()
                    .record
            accountState.value =
                AccountState.SignedIn(user, cachedUser, Connection.Offline, typedPostsGranted = true, privateRoutesGranted = true)
            runCurrent()
            writes.deletePrivateRoute(saved2.uri, saved2.draft.name)
            runCurrent()
            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            runCurrent()

            val gate = CompletableDeferred<Unit>()
            reconcileGate = gate
            accountState.value =
                AccountState.SignedIn(user, cachedUser, Connection.Online, typedPostsGranted = true, privateRoutesGranted = true)
            runCurrent()
            writes.savePrivateRoute(draft, me, undoDelete = true)
            runCurrent()
            gate.complete(Unit)
            reconcileGate = null
            runCurrent()
            assertTrue(writeStore.hasPrivateRoutes(), "stale empty reconcile must not overwrite Undo")
            assertTrue(writes.privateRoutesHidden.value)

            // 3. Toggling Experimental on while a reconcile is in flight cancels the reconcile
            // without dropping the pending-reconcile state if the full scan fails; toggling back
            // off and flushing still reconciles and clears the hidden flag.
            val saved3 = fakeWrites.stored.values.single()
            typedPostsOn = true
            writes.setTypedPostsEnabled(true)
            runCurrent()
            accountState.value =
                AccountState.SignedIn(user, cachedUser, Connection.Offline, typedPostsGranted = true, privateRoutesGranted = true)
            runCurrent()
            writes.deletePrivateRoute(saved3.uri, saved3.draft.name)
            runCurrent()
            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            runCurrent()

            val gate2 = CompletableDeferred<Unit>()
            reconcileGate = gate2
            accountState.value =
                AccountState.SignedIn(user, cachedUser, Connection.Online, typedPostsGranted = true, privateRoutesGranted = true)
            runCurrent()
            assertTrue(fakeWrites.stored.isEmpty(), "queued delete must execute on homeserver")
            failScans = 1
            typedPostsOn = true
            writes.setTypedPostsEnabled(true)
            runCurrent()
            gate2.complete(Unit)
            reconcileGate = null
            runCurrent()
            assertTrue(writeStore.hasPrivateRoutes(), "failed Experimental-on scan leaves flag intact")
            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            runCurrent()
            writes.flush()
            runCurrent()
            assertFalse(writeStore.hasPrivateRoutes(), "flush after Experimental-off still reconciles when prior toggle-on scan failed")
            assertFalse(writes.privateRoutesHidden.value)

            // 4. When Experimental turns back on and the initial homeserver scan fails, a later reconnect retries and reconciles.
            typedPostsOn = true
            writes.setTypedPostsEnabled(true)
            runCurrent()
            writes.savePrivateRoute(draft, me)
            runCurrent()
            val saved4 =
                writes.privateRoutes.value
                    .single()
                    .record
            accountState.value =
                AccountState.SignedIn(user, cachedUser, Connection.Offline, typedPostsGranted = true, privateRoutesGranted = true)
            runCurrent()
            writes.deletePrivateRoute(saved4.uri, saved4.draft.name)
            runCurrent()
            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            runCurrent()
            failScans = 1
            accountState.value =
                AccountState.SignedIn(user, cachedUser, Connection.Online, typedPostsGranted = true, privateRoutesGranted = true)
            runCurrent()
            assertTrue(fakeWrites.stored.isEmpty(), "queued delete must execute on homeserver")
            assertTrue(writeStore.hasPrivateRoutes(), "failed reconcile stays true until Experimental scan succeeds")

            failScans = 1
            typedPostsOn = true
            writes.setTypedPostsEnabled(true)
            runCurrent()
            assertTrue(writeStore.hasPrivateRoutes(), "failed scan leaves flag intact")

            accountState.value =
                AccountState.SignedIn(
                    user,
                    cachedUser,
                    Connection.Online,
                    refreshing = true,
                    typedPostsGranted = true,
                    privateRoutesGranted = true,
                )
            runCurrent()
            accountState.value =
                AccountState.SignedIn(
                    user,
                    cachedUser,
                    Connection.Online,
                    refreshing = false,
                    typedPostsGranted = true,
                    privateRoutesGranted = true,
                )
            runCurrent()
            assertTrue(writeStore.hasPrivateRoutes(), "online refresh emissions do not retry failed scan")

            accountState.value =
                AccountState.SignedIn(
                    user,
                    cachedUser,
                    Connection.Offline,
                    typedPostsGranted = true,
                    privateRoutesGranted = true,
                )
            runCurrent()
            accountState.value =
                AccountState.SignedIn(
                    user,
                    cachedUser,
                    Connection.Online,
                    typedPostsGranted = true,
                    privateRoutesGranted = true,
                )
            runCurrent()
            assertFalse(writeStore.hasPrivateRoutes(), "reconnect after failed scan retries loadPrivateRoutes and clears flag")
            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            runCurrent()
            assertFalse(writes.privateRoutesHidden.value)
        }

    @Test
    fun unreadablePrivateRouteOnHomeserverKeepsHiddenFlagAcrossExperimentalToggle() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val user = AccountUser(me, "Alice", null)
            val cachedUser = CachedAccount(me, "Alice", null, emptyList(), emptyList())
            val accountState =
                MutableStateFlow<AccountState>(
                    AccountState.SignedIn(
                        user = user,
                        cached = cachedUser,
                        connection = Connection.Online,
                        typedPostsGranted = true,
                        privateRoutesGranted = true,
                    ),
                )
            val writeStore = MemoryWriteStore()
            val fakeWrites =
                object : FakePrivateRouteWrites(me) {
                    override suspend fun privateRoutes(
                        limit: Int,
                        knownEditIds: Map<String, String>,
                    ): PrivateRouteScanResult {
                        listCalls++
                        lastLimit = limit
                        return PrivateRouteScanResult(routes = emptyList(), unreadable = 1)
                    }
                }
            var typedPostsOn = true
            val writes =
                WriteController(
                    writes = { fakeWrites },
                    store = writeStore,
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = accountState,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = typedPostsOn) },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_795_608_000_000L },
                    webPages = NoWebPages,
                    privateRouteCache = FilePrivateRouteCache(FakeFileSystem()) { "/cache/private-routes.json".toPath() },
                    privateRoutesEnabled = { typedPostsOn },
                )
            runCurrent()

            assertTrue(writeStore.hasPrivateRoutes(), "unreadable private route on homeserver must keep stored flag")
            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            runCurrent()
            assertTrue(writes.privateRoutesHidden.value)

            // Also when DeletePrivateRoute finishes while Experimental is off and an unreadable
            // newer-version route still remains on the homeserver, reconcile keeps the flag.
            val writeStore2 = MemoryWriteStore()
            var returnUnreadable = false
            val fakeWrites2 =
                object : FakePrivateRouteWrites(me) {
                    override suspend fun privateRoutes(
                        limit: Int,
                        knownEditIds: Map<String, String>,
                    ): PrivateRouteScanResult =
                        if (returnUnreadable) {
                            listCalls++
                            lastLimit = limit
                            PrivateRouteScanResult(routes = emptyList(), unreadable = 1)
                        } else {
                            super.privateRoutes(limit, knownEditIds)
                        }
                }
            var typedPosts2 = true
            val account2 =
                MutableStateFlow<AccountState>(
                    AccountState.SignedIn(user, cachedUser, Connection.Online, typedPostsGranted = true, privateRoutesGranted = true),
                )
            val writes2 =
                WriteController(
                    writes = { fakeWrites2 },
                    store = writeStore2,
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = account2,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = typedPosts2) },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_795_608_000_000L },
                    webPages = NoWebPages,
                    privateRouteCache = FilePrivateRouteCache(FakeFileSystem()) { "/cache/private-routes-2.json".toPath() },
                    privateRoutesEnabled = { typedPosts2 },
                )
            runCurrent()
            val draft =
                PrivateRouteDraft(
                    name = "Readable",
                    activity = PrivateRouteActivity.Hiking,
                    waypoints = listOf(PrivateRouteWaypoint("geo:47.37,8.54"), PrivateRouteWaypoint("geo:47.39,8.56")),
                    line = Polyline5.encode(listOf(GeoPoint(47.37, 8.54), GeoPoint(47.39, 8.56))),
                )
            writes2.savePrivateRoute(draft, me)
            runCurrent()
            val readable =
                writes2.privateRoutes.value
                    .single()
                    .record
            account2.value =
                AccountState.SignedIn(user, cachedUser, Connection.Offline, typedPostsGranted = true, privateRoutesGranted = true)
            runCurrent()
            writes2.deletePrivateRoute(readable.uri, readable.draft.name)
            runCurrent()
            typedPosts2 = false
            writes2.setTypedPostsEnabled(false)
            runCurrent()
            returnUnreadable = true
            account2.value =
                AccountState.SignedIn(user, cachedUser, Connection.Online, typedPostsGranted = true, privateRoutesGranted = true)
            runCurrent()
            assertTrue(writeStore2.hasPrivateRoutes(), "reconcile must keep stored flag when an unreadable route remains")
            assertTrue(writes2.privateRoutesHidden.value)
        }

    private class InMemoryRoutesStore : SavedRoutesStore {
        private val routes = mutableListOf<SavedRoute>()
        private val gpx = mutableMapOf<String, String>()

        override suspend fun list(): List<SavedRoute> = routes.toList()

        override suspend fun readGpx(id: String): String? = gpx[id]

        override suspend fun save(
            route: SavedRoute,
            gpxText: String,
        ) {
            routes.removeAll { it.id == route.id }
            routes += route
            gpx[route.id] = gpxText
        }

        override suspend fun rename(
            id: String,
            name: String,
        ) {
            val idx = routes.indexOfFirst { it.id == id }
            if (idx >= 0) routes[idx] = routes[idx].copy(name = name)
        }

        override suspend fun delete(id: String) {
            routes.removeAll { it.id == id }
            gpx.remove(id)
        }
    }

    /** A controller whose first `/priv` scan fails, with [onHomeserver] stored and only [cached] in the phone's cache. */
    private class FailedScanSetup(
        me: String,
        scope: CoroutineScope,
        private val io: CoroutineDispatcher,
        onHomeserver: List<String>,
        cached: List<String>,
    ) {
        var failScans = 1
        var scanFailure: CoreFailure = CoreFailure.Network("offline")
        var unreadableScans = 0
        var typedPostsOn = true

        /** The controller's clock ([WriteController]'s `now`). */
        var clock = 1_795_608_000_000L

        /** When set, the next scan waits for it, so a test can act while that scan runs. */
        var scanGate: CompletableDeferred<Unit>? = null

        /** Scans asked of the homeserver, counted as they start (a cancelled one too). */
        var scansAsked = 0
        var onDelete: () -> Unit = {}
        val account =
            MutableStateFlow<AccountState>(
                AccountState.SignedIn(
                    AccountUser(me, "Alice", null),
                    CachedAccount(me, "Alice", null, emptyList(), emptyList()),
                    Connection.Online,
                    typedPostsGranted = true,
                    privateRoutesGranted = true,
                ),
            )
        val fakeWrites: FakePrivateRouteWrites =
            object : FakePrivateRouteWrites(me) {
                override suspend fun privateRoutes(
                    limit: Int,
                    knownEditIds: Map<String, String>,
                ): PrivateRouteScanResult {
                    scansAsked++
                    scanGate?.let {
                        scanGate = null
                        it.await()
                    }
                    if (failScans > 0) {
                        failScans--
                        listCalls++
                        lastLimit = limit
                        throw scanFailure
                    }
                    val scan = super.privateRoutes(limit, knownEditIds)
                    if (unreadableScans > 0) {
                        unreadableScans--
                        return scan.copy(unreadable = 1)
                    }
                    return scan
                }

                override suspend fun deletePrivateRoute(uri: String) {
                    super.deletePrivateRoute(uri)
                    onDelete()
                }
            }
        val uris: Map<String, String> =
            onHomeserver.associateWith { name ->
                val built =
                    fakeWrites.buildPrivateRoute(
                        me,
                        PrivateRouteDraft(
                            name = name,
                            activity = PrivateRouteActivity.Hiking,
                            waypoints = listOf(PrivateRouteWaypoint("geo:-33.86,151.21"), PrivateRouteWaypoint("geo:-33.87,151.22")),
                            line = Polyline5.encode(listOf(GeoPoint(-33.86, 151.21), GeoPoint(-33.87, 151.22))),
                        ),
                    )
                fakeWrites.storeNow(built.path, built.json)
                built.uri
            }
        val writeStore = MemoryWriteStore().also { it.setHasPrivateRoutes(true) }
        val cache =
            FilePrivateRouteCache(FakeFileSystem()) { "/cache/private-routes.json".toPath() }.also { cache ->
                cached.forEach { cache.put(fakeWrites.stored.getValue(uris.getValue(it))) }
            }

        /** A controller on this phone's disk and homeserver: [writes] at the start, another one after a restart. */
        fun start(scope: CoroutineScope): WriteController =
            WriteController(
                writes = { fakeWrites },
                store = writeStore,
                phone = MemoryPhoneStore(),
                files = MemoryOutboxFiles(),
                account = account,
                updateAccount = {},
                refreshAccount = {},
                settings = { AppSettings(typedPosts = typedPostsOn) },
                scope = scope,
                io = io,
                now = { clock },
                webPages = NoWebPages,
                privateRouteCache = cache,
                privateRoutesEnabled = { typedPostsOn },
            )

        val writes = start(scope)

        fun names() = writes.privateRoutes.value.map { it.record.draft.name }
    }

    @Test
    fun deletingTheLastCachedRouteAfterAFailedScanKeepsTheStoredFlagAndScansAgain() =
        runTest {
            // Two routes on the homeserver; the phone's cache knows only the older one (the newer one was
            // saved from another phone), and the account's flag says routes are stored.
            val setup =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge", "Harbour"), listOf("Ridge"))
            val writes = setup.writes
            runCurrent()
            assertEquals(1, setup.fakeWrites.listCalls, "the first scan failed")
            assertEquals(listOf("Ridge"), setup.names())

            writes.deletePrivateRoute(setup.uris.getValue("Ridge"), "Ridge")
            runCurrent()
            assertFalse(setup.uris.getValue("Ridge") in setup.fakeWrites.stored)
            assertEquals(2, setup.fakeWrites.listCalls, "the phone did not know every route: it scans again")
            assertEquals(listOf("Harbour"), setup.names(), "the new scan lists the route left")
            assertTrue(setup.writeStore.hasPrivateRoutes(), "the newer route is still stored: the flag stays")
            setup.typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            runCurrent()
            assertTrue(writes.privateRoutesHidden.value, "the note about hidden routes stays")

            setup.typedPostsOn = true
            writes.setTypedPostsEnabled(true)
            runCurrent()
            assertEquals(listOf("Harbour"), setup.names())
            val calls = setup.fakeWrites.listCalls
            writes.deletePrivateRoute(setup.uris.getValue("Harbour"), "Harbour")
            runCurrent()
            assertEquals(calls, setup.fakeWrites.listCalls, "after a whole scan the last delete needs no other")
            assertFalse(setup.writeStore.hasPrivateRoutes(), "the scan read every route: deleting the last one clears the flag")
        }

    @Test
    fun deletingTheLastCachedRouteLongAfterAWholeScanScansAgainForRoutesSavedElsewhere() =
        runTest {
            // A scan lists the account's only route; later another phone saves one more.
            val setup =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), listOf("Ridge"))
            setup.failScans = 0
            val writes = setup.writes
            runCurrent()
            assertEquals(1, setup.fakeWrites.listCalls, "the scan at start read every route")
            assertEquals(listOf("Ridge"), setup.names())
            val harbour =
                setup.fakeWrites.buildPrivateRoute(
                    me,
                    PrivateRouteDraft(
                        name = "Harbour",
                        activity = PrivateRouteActivity.Hiking,
                        waypoints = listOf(PrivateRouteWaypoint("geo:-33.85,151.24"), PrivateRouteWaypoint("geo:-33.86,151.25")),
                        line = Polyline5.encode(listOf(GeoPoint(-33.85, 151.24), GeoPoint(-33.86, 151.25))),
                    ),
                )
            setup.fakeWrites.storeNow(harbour.path, harbour.json)
            setup.clock += 10 * 60_000L

            writes.deletePrivateRoute(setup.uris.getValue("Ridge"), "Ridge")
            runCurrent()
            assertFalse(setup.uris.getValue("Ridge") in setup.fakeWrites.stored)
            assertEquals(2, setup.fakeWrites.listCalls, "the whole scan is ten minutes old: the delete scans again")
            assertEquals(listOf("Harbour"), setup.names(), "the route saved on the other phone is listed")
            assertTrue(setup.writeStore.hasPrivateRoutes(), "a route is still stored: the flag stays")
            setup.typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            runCurrent()
            assertTrue(writes.privateRoutesHidden.value, "the note about hidden routes stays")
        }

    @Test
    fun deletingTheLastCachedRouteSoonAfterAWholeScanClearsTheStoredFlagWithoutAnother() =
        runTest {
            val setup =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), listOf("Ridge"))
            setup.failScans = 0
            runCurrent()
            // Four minutes later the scan still answers.
            setup.clock += 4 * 60_000L
            setup.writes.deletePrivateRoute(setup.uris.getValue("Ridge"), "Ridge")
            runCurrent()
            assertEquals(1, setup.fakeWrites.listCalls, "a recent whole scan needs no other")
            assertFalse(setup.writeStore.hasPrivateRoutes())
        }

    @Test
    fun aWholeScanTheClockWasSetBackFromIsNotTrusted() =
        runTest {
            val setup =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), listOf("Ridge"))
            setup.failScans = 0
            runCurrent()
            setup.clock -= 10 * 60_000L
            setup.writes.deletePrivateRoute(setup.uris.getValue("Ridge"), "Ridge")
            runCurrent()
            assertEquals(2, setup.fakeWrites.listCalls, "the clock went back ten minutes: the scan's age is unknown")
            assertFalse(setup.writeStore.hasPrivateRoutes(), "the new scan found no route: the flag clears")
        }

    @Test
    fun deletingTheLastCachedRouteAfterAFailedScanFailingAgainKeepsTheStoredFlag() =
        runTest {
            val setup =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge", "Harbour"), listOf("Ridge"))
            setup.failScans = 2
            runCurrent()
            setup.writes.deletePrivateRoute(setup.uris.getValue("Ridge"), "Ridge")
            runCurrent()
            assertEquals(2, setup.fakeWrites.listCalls)
            assertTrue(setup.names().isEmpty())
            assertTrue(setup.writeStore.hasPrivateRoutes(), "no scan read every route: the flag stays")
        }

    @Test
    fun deletingTheOnlyRouteAfterAFailedScanClearsTheStoredFlagOnceAScanFindsNone() =
        runTest {
            val setup =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), listOf("Ridge"))
            runCurrent()
            setup.writes.deletePrivateRoute(setup.uris.getValue("Ridge"), "Ridge")
            runCurrent()
            assertTrue(setup.fakeWrites.stored.isEmpty())
            assertEquals(2, setup.fakeWrites.listCalls, "the delete scans again")
            assertFalse(setup.writeStore.hasPrivateRoutes(), "the new scan found no route: the flag clears")
            setup.typedPostsOn = false
            setup.writes.setTypedPostsEnabled(false)
            runCurrent()
            assertFalse(setup.writes.privateRoutesHidden.value)
        }

    @Test
    fun aFailedFollowUpScanLeavesTheOneItemCheckForWhenExperimentalIsOff() =
        runTest {
            // The only route on the homeserver is the one cached; the first scan and the scan after
            // the delete both fail, so the phone cannot tell whether any route is left.
            val setup =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), listOf("Ridge"))
            setup.failScans = 2
            runCurrent()
            setup.writes.deletePrivateRoute(setup.uris.getValue("Ridge"), "Ridge")
            runCurrent()
            assertEquals(2, setup.fakeWrites.listCalls)
            assertTrue(setup.writeStore.hasPrivateRoutes(), "no scan read every route: the flag stays")

            setup.typedPostsOn = false
            setup.writes.setTypedPostsEnabled(false)
            runCurrent()
            assertEquals(3, setup.fakeWrites.listCalls, "Experimental off: the 1-item check asks the homeserver")
            assertEquals(1, setup.fakeWrites.lastLimit)
            assertFalse(setup.writeStore.hasPrivateRoutes(), "the check found no route: the flag clears")
            assertFalse(setup.writes.privateRoutesHidden.value, "the note about hidden routes goes")
        }

    @Test
    fun experimentalOffReportedTwiceAsksTheOneItemCheckOnce() =
        runTest {
            // As above; the 1-item check is still waiting for the homeserver when the second "off"
            // arrives (App and the Application both report the setting).
            val setup =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), listOf("Ridge"))
            setup.failScans = 2
            runCurrent()
            setup.writes.deletePrivateRoute(setup.uris.getValue("Ridge"), "Ridge")
            runCurrent()
            assertEquals(2, setup.fakeWrites.listCalls)
            val asked = setup.scansAsked

            val gate = CompletableDeferred<Unit>()
            setup.scanGate = gate
            setup.typedPostsOn = false
            setup.writes.setTypedPostsEnabled(false)
            runCurrent()
            setup.writes.setTypedPostsEnabled(false)
            runCurrent()
            assertEquals(asked + 1, setup.scansAsked, "the second off keeps the running check: one request")

            gate.complete(Unit)
            runCurrent()
            assertEquals(asked + 1, setup.scansAsked)
            assertEquals(1, setup.fakeWrites.lastLimit)
            assertFalse(setup.writeStore.hasPrivateRoutes(), "the check found no route: the flag clears")
            assertFalse(setup.writes.privateRoutesHidden.value, "the note about hidden routes goes")
            assertFalse(setup.writeStore.privateRoutesCheckDue())
        }

    @Test
    fun aOneItemCheckLeftDueWhenTheAppStopsRunsAtTheNextStart() =
        runTest {
            // As above, but the 1-item check fails too, and then the app stops with Experimental off.
            val firstRun = Job(backgroundScope.coroutineContext[Job])
            val setup =
                FailedScanSetup(
                    me,
                    CoroutineScope(backgroundScope.coroutineContext + firstRun),
                    StandardTestDispatcher(testScheduler),
                    listOf("Ridge"),
                    listOf("Ridge"),
                )
            setup.failScans = 3
            runCurrent()
            setup.writes.deletePrivateRoute(setup.uris.getValue("Ridge"), "Ridge")
            runCurrent()
            setup.typedPostsOn = false
            setup.writes.setTypedPostsEnabled(false)
            runCurrent()
            assertEquals(3, setup.fakeWrites.listCalls, "the scan after the delete and the 1-item check failed")
            assertTrue(setup.writes.privateRoutesHidden.value, "unsure whether a route is left: the note stays for now")
            firstRun.cancel()

            val afterRestart = setup.start(backgroundScope)
            runCurrent()
            assertEquals(4, setup.fakeWrites.listCalls, "the next start runs the check that was still due")
            assertEquals(1, setup.fakeWrites.lastLimit)
            assertFalse(setup.writeStore.hasPrivateRoutes(), "the check found no route: the flag clears")
            assertFalse(afterRestart.privateRoutesHidden.value, "the note about hidden routes goes")
            assertFalse(setup.writeStore.privateRoutesCheckDue(), "nothing is due any more")

            // And no start after that asks again.
            val again = setup.start(backgroundScope)
            runCurrent()
            assertEquals(4, setup.fakeWrites.listCalls)
            assertFalse(again.privateRoutesHidden.value)
        }

    @Test
    fun aCheckDueWithNoRoutesStoredIsDroppedAtTheStart() =
        runTest {
            // A write between the two flags failed: the disk says no routes, but a check still due.
            val setup =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), emptyList())
            setup.typedPostsOn = false
            setup.writeStore.setHasPrivateRoutes(false)
            setup.writeStore.setPrivateRoutesCheckDue(true)
            runCurrent()
            assertEquals(0, setup.fakeWrites.listCalls, "no routes stored: nothing to check")
            assertFalse(setup.writeStore.privateRoutesCheckDue(), "so a route saved later does not find it due")
        }

    @Test
    fun aFollowUpScanCancelledByExperimentalOffLeavesTheOneItemCheck() =
        runTest {
            val setup =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), listOf("Ridge"))
            runCurrent()
            val gate = CompletableDeferred<Unit>()
            setup.scanGate = gate
            setup.writes.deletePrivateRoute(setup.uris.getValue("Ridge"), "Ridge")
            runCurrent()
            assertTrue(setup.writeStore.hasPrivateRoutes(), "the follow-up scan is still running")

            // Experimental goes off while that scan runs: it is cancelled and cannot decide.
            setup.typedPostsOn = false
            setup.writes.setTypedPostsEnabled(false)
            runCurrent()
            assertEquals(2, setup.fakeWrites.listCalls, "the 1-item check ran instead of the cancelled scan")
            assertEquals(1, setup.fakeWrites.lastLimit)
            assertFalse(setup.writeStore.hasPrivateRoutes())
            assertFalse(setup.writes.privateRoutesHidden.value)
        }

    @Test
    fun deletingTheLastCachedRouteDuringARefreshThatExperimentalOffCancelsLeavesTheOneItemCheck() =
        runTest {
            val setup =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), listOf("Ridge"))
            setup.failScans = 0
            runCurrent()
            assertEquals(1, setup.fakeWrites.listCalls, "a whole scan")
            // A refresh is still running when the delete of the last cached route is confirmed: that scan decides.
            setup.scanGate = CompletableDeferred()
            setup.writes.refreshPrivateRoutes()
            runCurrent()
            setup.writes.deletePrivateRoute(setup.uris.getValue("Ridge"), "Ridge")
            runCurrent()
            assertTrue(setup.fakeWrites.stored.isEmpty())
            assertTrue(setup.writeStore.hasPrivateRoutes(), "the running scan decides, not the delete")

            setup.typedPostsOn = false
            setup.writes.setTypedPostsEnabled(false)
            runCurrent()
            assertEquals(2, setup.fakeWrites.listCalls, "the refresh was cancelled: the 1-item check ran")
            assertEquals(1, setup.fakeWrites.lastLimit)
            assertFalse(setup.writeStore.hasPrivateRoutes())
            assertFalse(setup.writes.privateRoutesHidden.value)
        }

    @Test
    fun deletingTheLastCachedRouteAsTheConnectionDropsScansOnReturn() =
        runTest {
            // The last scan was not whole (it met a route it could not read), then that route went away
            // and the phone's cache holds Ridge only.
            val setup =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), listOf("Ridge"))
            setup.failScans = 0
            setup.unreadableScans = 1
            runCurrent()
            assertEquals(1, setup.fakeWrites.listCalls)
            assertEquals(listOf("Ridge"), setup.names())

            // The delete is confirmed just as the connection drops: no scan can go out then.
            setup.onDelete = {
                setup.account.value = (setup.account.value as AccountState.SignedIn).copy(connection = Connection.Offline)
            }
            setup.writes.deletePrivateRoute(setup.uris.getValue("Ridge"), "Ridge")
            runCurrent()
            assertTrue(setup.fakeWrites.stored.isEmpty())
            assertEquals(1, setup.fakeWrites.listCalls, "offline: nothing was asked")
            assertTrue(setup.writeStore.hasPrivateRoutes())

            setup.account.value = (setup.account.value as AccountState.SignedIn).copy(connection = Connection.Online)
            runCurrent()
            assertEquals(2, setup.fakeWrites.listCalls, "back online: the scan the delete needed goes out")
            assertFalse(setup.writeStore.hasPrivateRoutes(), "that scan found no route: the flag clears")
        }

    @Test
    fun turningExperimentalOnAgainKeepsAWholeScan() =
        runTest {
            val setup =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), listOf("Ridge"))
            setup.failScans = 0
            runCurrent()
            assertEquals(1, setup.fakeWrites.listCalls, "a whole scan")
            // App and Application both report Experimental on at start.
            setup.writes.setTypedPostsEnabled(true)
            runCurrent()
            setup.writes.deletePrivateRoute(setup.uris.getValue("Ridge"), "Ridge")
            runCurrent()
            assertEquals(1, setup.fakeWrites.listCalls, "the whole scan still counts: no new scan")
            assertFalse(setup.writeStore.hasPrivateRoutes())
        }

    @Test
    fun deletingTheLastReadableRouteKeepsTheStoredFlagWhileAnUnreadableOneRemains() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val user = AccountUser(me, "Alice", null)
            val cachedUser = CachedAccount(me, "Alice", null, emptyList(), emptyList())
            val accountState =
                MutableStateFlow<AccountState>(
                    AccountState.SignedIn(user, cachedUser, Connection.Online, typedPostsGranted = true, privateRoutesGranted = true),
                )
            val fakeWrites =
                object : FakePrivateRouteWrites(me) {
                    override suspend fun privateRoutes(
                        limit: Int,
                        knownEditIds: Map<String, String>,
                    ): PrivateRouteScanResult = super.privateRoutes(limit, knownEditIds).copy(unreadable = 1)
                }
            val draft =
                PrivateRouteDraft(
                    name = "Canal",
                    activity = PrivateRouteActivity.Bicycle,
                    waypoints = listOf(PrivateRouteWaypoint("geo:52.52,13.40"), PrivateRouteWaypoint("geo:52.53,13.41")),
                    line = Polyline5.encode(listOf(GeoPoint(52.52, 13.40), GeoPoint(52.53, 13.41))),
                )
            val built = fakeWrites.buildPrivateRoute(me, draft)
            fakeWrites.putPrivateRoute(built.path, built.json)
            val writeStore = MemoryWriteStore()
            var typedPostsOn = true
            val writes =
                WriteController(
                    writes = { fakeWrites },
                    store = writeStore,
                    phone = MemoryPhoneStore(),
                    files = MemoryOutboxFiles(),
                    account = accountState,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = typedPostsOn) },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_795_608_000_000L },
                    webPages = NoWebPages,
                    privateRouteCache = FilePrivateRouteCache(FakeFileSystem()) { "/cache/private-routes.json".toPath() },
                    privateRoutesEnabled = { typedPostsOn },
                )
            runCurrent()
            assertEquals(listOf("Canal"), writes.privateRoutes.value.map { it.record.draft.name })
            assertTrue(writeStore.hasPrivateRoutes())

            writes.deletePrivateRoute(built.uri, "Canal")
            runCurrent()
            assertTrue(fakeWrites.stored.isEmpty())
            assertTrue(writes.privateRoutes.value.isEmpty())
            assertTrue(writeStore.hasPrivateRoutes(), "a route this version cannot read is still stored: the flag stays")
            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            runCurrent()
            assertTrue(writes.privateRoutesHidden.value, "the note about hidden routes stays")
        }

    @Test
    fun failedPrivateRouteScanRetriesOnlyOnNetworkFailureWhenOnlineAgainOrRefreshed() =
        runTest {
            val setup =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), emptyList())
            val baseSignedIn = setup.account.value as AccountState.SignedIn

            // 1. Non-network failure (e.g. alpha homeserver refusing /priv): does not repeat on
            // account updates, reconnects, or flush; only explicit refresh asks again.
            setup.scanFailure = CoreFailure.Other("alpha homeserver refuses /priv")
            setup.failScans = 2
            runCurrent()
            assertEquals(1, setup.fakeWrites.listCalls)
            assertTrue(setup.names().isEmpty())

            setup.account.value = baseSignedIn.copy(refreshing = true)
            runCurrent()
            setup.account.value = baseSignedIn.copy(refreshing = false)
            runCurrent()
            val bookmark = CachedBookmark("/pub/pubky.app/bookmarks/1", "geo:47.37,8.54", 1L)
            setup.account.value = baseSignedIn.copy(cached = baseSignedIn.cached.copy(bookmarks = listOf(bookmark)))
            runCurrent()
            assertEquals(1, setup.fakeWrites.listCalls, "non-network /priv error must not repeat on account changes")

            setup.account.value = baseSignedIn.copy(connection = Connection.Offline)
            runCurrent()
            setup.account.value = baseSignedIn.copy(connection = Connection.Online)
            runCurrent()
            assertEquals(1, setup.fakeWrites.listCalls, "non-network /priv error must not repeat on reconnect")

            setup.writes.flush()
            runCurrent()
            assertEquals(1, setup.fakeWrites.listCalls, "non-network /priv error must not repeat on flush")

            setup.failScans = 0
            setup.writes.refreshPrivateRoutes()
            runCurrent()
            assertEquals(2, setup.fakeWrites.listCalls, "explicit refresh retries after a non-network failure")
            assertEquals(listOf("Ridge"), setup.names())

            // 2. Network failure: stays quiet across online account changes, retries on reconnect or flush.
            val setupNet =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), emptyList())
            val netSignedIn = setupNet.account.value as AccountState.SignedIn
            setupNet.failScans = 1
            runCurrent()
            assertEquals(1, setupNet.fakeWrites.listCalls)

            setupNet.account.value = netSignedIn.copy(refreshing = true)
            runCurrent()
            setupNet.account.value = netSignedIn.copy(refreshing = false)
            runCurrent()
            val netBookmark = CachedBookmark("/pub/pubky.app/bookmarks/1", "geo:47.37,8.54", 1L)
            setupNet.account.value = netSignedIn.copy(cached = netSignedIn.cached.copy(bookmarks = listOf(netBookmark)))
            runCurrent()
            assertEquals(1, setupNet.fakeWrites.listCalls, "network /priv error must not repeat on online account changes")

            setupNet.account.value = netSignedIn.copy(connection = Connection.Offline)
            runCurrent()
            setupNet.account.value = netSignedIn.copy(connection = Connection.Online)
            runCurrent()
            assertEquals(2, setupNet.fakeWrites.listCalls, "reconnect after network failure retries /priv scan")
            assertEquals(listOf("Ridge"), setupNet.names())

            // Network failure while already online also retries on flush().
            val setupFlush =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), emptyList())
            setupFlush.failScans = 1
            runCurrent()
            assertEquals(1, setupFlush.fakeWrites.listCalls)
            setupFlush.writes.flush()
            runCurrent()
            assertEquals(2, setupFlush.fakeWrites.listCalls, "flush retries /priv scan after a network failure")
            assertEquals(listOf("Ridge"), setupFlush.names())
        }

    @Test
    fun failedOneItemCheckRetriesOnlyForNetworkErrorsAndNotOnOnlineAccountUpdates() =
        runTest {
            // 1. Non-network error on the 1-item check keeps it due but never hammers /priv: only the next start asks again.
            val firstRun = Job(backgroundScope.coroutineContext[Job])
            val setup =
                FailedScanSetup(
                    me,
                    CoroutineScope(backgroundScope.coroutineContext + firstRun),
                    StandardTestDispatcher(testScheduler),
                    listOf("Ridge"),
                    listOf("Ridge"),
                )
            val baseSignedIn = setup.account.value as AccountState.SignedIn
            setup.failScans = 2
            runCurrent()
            setup.writes.deletePrivateRoute(setup.uris.getValue("Ridge"), "Ridge")
            runCurrent()
            setup.scanFailure = CoreFailure.Other("alpha homeserver refuses /priv")
            setup.failScans = 5
            setup.typedPostsOn = false
            setup.writes.setTypedPostsEnabled(false)
            runCurrent()
            assertEquals(3, setup.fakeWrites.listCalls, "the 1-item check ran once after Experimental turned off")
            assertTrue(setup.writeStore.hasPrivateRoutes(), "flag stays safe when check fails")
            assertTrue(setup.writeStore.privateRoutesCheckDue(), "a refused check stays due, so the note can still go")
            assertTrue(setup.writes.privateRoutesHidden.value)

            setup.failScans = 0
            setup.account.value = baseSignedIn.copy(refreshing = true)
            runCurrent()
            setup.account.value = baseSignedIn.copy(refreshing = false)
            runCurrent()
            setup.writes.flush()
            runCurrent()
            setup.account.value = baseSignedIn.copy(connection = Connection.Offline)
            runCurrent()
            setup.account.value = baseSignedIn.copy(connection = Connection.Online)
            runCurrent()
            // Settings reports a switch twice (the Experimental screen, then the settings watcher).
            setup.writes.setTypedPostsEnabled(false)
            runCurrent()
            assertEquals(
                3,
                setup.fakeWrites.listCalls,
                "non-network error does not repeat on account refresh, flush, reconnect or a second off",
            )
            assertTrue(setup.writeStore.privateRoutesCheckDue())
            firstRun.cancel()

            val restarted = setup.start(backgroundScope)
            runCurrent()
            assertEquals(4, setup.fakeWrites.listCalls, "the next start asks once more")
            assertFalse(setup.writeStore.hasPrivateRoutes(), "no route is left: the flag goes")
            assertFalse(setup.writeStore.privateRoutesCheckDue())
            assertFalse(restarted.privateRoutesHidden.value, "the hidden-routes note goes")

            // 2. Network error on the 1-item check stays quiet on online account updates and retries on reconnect.
            val setupNet =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), listOf("Ridge"))
            val netSignedIn = setupNet.account.value as AccountState.SignedIn
            setupNet.failScans = 3
            runCurrent()
            setupNet.writes.deletePrivateRoute(setupNet.uris.getValue("Ridge"), "Ridge")
            runCurrent()
            setupNet.typedPostsOn = false
            setupNet.writes.setTypedPostsEnabled(false)
            runCurrent()
            assertEquals(3, setupNet.fakeWrites.listCalls)
            assertTrue(setupNet.writeStore.privateRoutesCheckDue(), "network error keeps due check")

            setupNet.account.value = netSignedIn.copy(refreshing = true)
            runCurrent()
            setupNet.account.value = netSignedIn.copy(refreshing = false)
            runCurrent()
            assertEquals(3, setupNet.fakeWrites.listCalls, "online account changes do not retry 1-item check")

            setupNet.account.value = netSignedIn.copy(connection = Connection.Offline)
            runCurrent()
            setupNet.account.value = netSignedIn.copy(connection = Connection.Online)
            runCurrent()
            assertEquals(4, setupNet.fakeWrites.listCalls, "reconnect retries network-failed 1-item check")
            assertFalse(setupNet.writeStore.hasPrivateRoutes())
            assertFalse(setupNet.writeStore.privateRoutesCheckDue())

            // Network failure on the 1-item check also retries on flush().
            val setupNetFlush =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), listOf("Ridge"))
            setupNetFlush.failScans = 3
            runCurrent()
            setupNetFlush.writes.deletePrivateRoute(setupNetFlush.uris.getValue("Ridge"), "Ridge")
            runCurrent()
            setupNetFlush.typedPostsOn = false
            setupNetFlush.writes.setTypedPostsEnabled(false)
            runCurrent()
            assertEquals(3, setupNetFlush.fakeWrites.listCalls)
            assertTrue(setupNetFlush.writeStore.privateRoutesCheckDue())
            setupNetFlush.writes.flush()
            runCurrent()
            assertEquals(4, setupNetFlush.fakeWrites.listCalls, "flush retries network-failed 1-item check")
            assertFalse(setupNetFlush.writeStore.hasPrivateRoutes())
            assertFalse(setupNetFlush.writeStore.privateRoutesCheckDue())
        }

    @Test
    fun refusedOneItemCheckIsAskedAgainWhenRoutesOpenWithExperimentalOff() =
        runTest {
            val setup =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), listOf("Ridge"))
            setup.failScans = 2
            runCurrent()
            setup.writes.deletePrivateRoute(setup.uris.getValue("Ridge"), "Ridge")
            runCurrent()
            setup.scanFailure = CoreFailure.Other("alpha homeserver refuses /priv")
            setup.failScans = 2
            setup.typedPostsOn = false
            setup.writes.setTypedPostsEnabled(false)
            runCurrent()
            assertEquals(3, setup.fakeWrites.listCalls, "the 1-item check was refused")
            assertTrue(setup.writes.privateRoutesHidden.value)

            // Opening Routes or You asks again; refused again, returning to the app still does not.
            setup.writes.refreshPrivateRoutes()
            runCurrent()
            assertEquals(4, setup.fakeWrites.listCalls, "opening Routes asks again with Experimental off")
            assertTrue(setup.writeStore.privateRoutesCheckDue(), "refused again: still due")
            setup.writes.flush()
            runCurrent()
            assertEquals(4, setup.fakeWrites.listCalls, "returning to the app does not ask after a refusal")

            setup.writes.refreshPrivateRoutes()
            runCurrent()
            assertEquals(5, setup.fakeWrites.listCalls)
            assertFalse(setup.writeStore.hasPrivateRoutes(), "the homeserver answered with no route left")
            assertFalse(setup.writeStore.privateRoutesCheckDue())
            assertFalse(setup.writes.privateRoutesHidden.value, "the hidden-routes note goes")

            // Routes stored and nothing deleted: with Experimental off, opening Routes asks nothing.
            val quiet =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), listOf("Ridge"))
            quiet.failScans = 0
            quiet.typedPostsOn = false
            quiet.writes.setTypedPostsEnabled(false)
            runCurrent()
            assertTrue(quiet.writes.privateRoutesHidden.value)
            val calls = quiet.fakeWrites.listCalls
            quiet.writes.refreshPrivateRoutes()
            runCurrent()
            assertEquals(calls, quiet.fakeWrites.listCalls, "nothing due: opening Routes asks nothing with Experimental off")
            assertTrue(quiet.writes.privateRoutesHidden.value)
        }

    @Test
    fun refusedOneItemCheckStaysRefusedWhenRoutesOpenOffline() =
        runTest {
            val setup =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), listOf("Ridge"))
            setup.failScans = 2
            runCurrent()
            setup.writes.deletePrivateRoute(setup.uris.getValue("Ridge"), "Ridge")
            runCurrent()
            setup.scanFailure = CoreFailure.Other("alpha homeserver refuses /priv")
            setup.failScans = 1
            setup.typedPostsOn = false
            setup.writes.setTypedPostsEnabled(false)
            runCurrent()
            assertEquals(3, setup.fakeWrites.listCalls, "the 1-item check was refused")
            val online = setup.account.value as AccountState.SignedIn

            // Opening Routes while offline sends nothing, so the refusal still holds when the phone is back online.
            setup.account.value = online.copy(connection = Connection.Offline)
            runCurrent()
            setup.writes.refreshPrivateRoutes()
            runCurrent()
            assertEquals(3, setup.fakeWrites.listCalls, "offline: opening Routes sends nothing")
            setup.account.value = online.copy(connection = Connection.Online)
            runCurrent()
            setup.writes.flush()
            runCurrent()
            assertEquals(3, setup.fakeWrites.listCalls, "back online and back in the app: the refused check is not asked again")
            assertTrue(setup.writeStore.privateRoutesCheckDue(), "still due")

            // Opening Routes online asks it; that check forgets the refusal, so its network error retries on reconnect.
            setup.scanFailure = CoreFailure.Network("connection dropped")
            setup.failScans = 1
            setup.writes.refreshPrivateRoutes()
            runCurrent()
            assertEquals(4, setup.fakeWrites.listCalls, "opening Routes online asks again")
            assertTrue(setup.writeStore.privateRoutesCheckDue(), "a network error keeps it due")
            setup.account.value = online.copy(connection = Connection.Offline)
            runCurrent()
            setup.account.value = online.copy(connection = Connection.Online)
            runCurrent()
            assertEquals(5, setup.fakeWrites.listCalls, "after a network error, coming back online asks again")
            assertFalse(setup.writeStore.privateRoutesCheckDue())
            assertFalse(setup.writes.privateRoutesHidden.value, "the hidden-routes note goes")
        }

    @Test
    fun deletingAnotherRouteClearsRefusedOneItemCheckForReconnectAndRetry() =
        runTest {
            val setup =
                FailedScanSetup(
                    me,
                    backgroundScope,
                    StandardTestDispatcher(testScheduler),
                    listOf("Ridge", "Pass"),
                    listOf("Ridge"),
                )
            setup.failScans = 2
            runCurrent()
            setup.writes.deletePrivateRoute(setup.uris.getValue("Ridge"), "Ridge")
            runCurrent()
            assertEquals(2, setup.fakeWrites.listCalls)

            // Turn Experimental off: the 1-item check is refused and stays quiet on reconnect.
            setup.scanFailure = CoreFailure.Other("alpha homeserver refuses /priv")
            setup.failScans = 1
            setup.typedPostsOn = false
            setup.writes.setTypedPostsEnabled(false)
            runCurrent()
            assertEquals(3, setup.fakeWrites.listCalls, "the 1-item check was refused")
            assertEquals(1, setup.fakeWrites.lastLimit)
            assertTrue(setup.writeStore.privateRoutesCheckDue())
            assertTrue(setup.writes.privateRoutesHidden.value)

            val online = setup.account.value as AccountState.SignedIn
            setup.account.value = online.copy(connection = Connection.Offline)
            runCurrent()
            setup.account.value = online.copy(connection = Connection.Online)
            runCurrent()
            assertEquals(3, setup.fakeWrites.listCalls, "refused check stays quiet on reconnect")

            // Deleting a second route clears the refusal even before setTypedPostsEnabled(true) runs:
            // with Experimental already enabled in settings, deleting Pass resets the refusal, and a
            // network failure on the resulting 1-item check retries on reconnect.
            setup.failScans = 1
            setup.typedPostsOn = true
            setup.writes.deletePrivateRoute(setup.uris.getValue("Pass"), "Pass")
            runCurrent()
            assertTrue(setup.fakeWrites.stored.isEmpty())
            assertEquals(4, setup.fakeWrites.listCalls, "follow-up scan fails after deleting the second route")
            assertTrue(setup.writeStore.privateRoutesCheckDue())

            setup.scanFailure = CoreFailure.Network("transient")
            setup.failScans = 1
            setup.typedPostsOn = false
            setup.writes.setTypedPostsEnabled(false)
            runCurrent()
            assertEquals(5, setup.fakeWrites.listCalls, "Experimental off after second delete: refusal cleared, 1-item check runs")
            assertEquals(1, setup.fakeWrites.lastLimit)
            assertTrue(setup.writeStore.privateRoutesCheckDue(), "network error keeps check due")

            setup.account.value = online.copy(connection = Connection.Offline)
            runCurrent()
            setup.account.value = online.copy(connection = Connection.Online)
            runCurrent()
            assertEquals(6, setup.fakeWrites.listCalls, "reconnect retries the network-failed 1-item check")
            assertEquals(1, setup.fakeWrites.lastLimit)
            assertFalse(setup.writeStore.hasPrivateRoutes())
            assertFalse(setup.writeStore.privateRoutesCheckDue())
            assertFalse(setup.writes.privateRoutesHidden.value, "the hidden-routes note goes")
        }

    @Test
    fun switchingExperimentalOnThenOffClearsRefusedOneItemCheck() =
        runTest {
            // 1. Online toggle on then off clears the refusal so the 1-item check runs and retries on flush.
            val setup =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), listOf("Ridge"))
            setup.failScans = 2
            runCurrent()
            setup.writes.deletePrivateRoute(setup.uris.getValue("Ridge"), "Ridge")
            runCurrent()

            setup.scanFailure = CoreFailure.Other("alpha homeserver refuses /priv")
            setup.failScans = 1
            setup.typedPostsOn = false
            setup.writes.setTypedPostsEnabled(false)
            runCurrent()
            assertEquals(3, setup.fakeWrites.listCalls, "the 1-item check was refused")
            assertTrue(setup.writeStore.privateRoutesCheckDue())

            // Switching Experimental on and back off clears the refusal while keeping the due check.
            setup.failScans = 1
            setup.typedPostsOn = true
            setup.writes.setTypedPostsEnabled(true)
            runCurrent()
            assertEquals(4, setup.fakeWrites.listCalls, "switching Experimental on starts a full scan")

            setup.scanFailure = CoreFailure.Network("transient")
            setup.failScans = 1
            setup.typedPostsOn = false
            setup.writes.setTypedPostsEnabled(false)
            runCurrent()
            assertEquals(5, setup.fakeWrites.listCalls, "switching Experimental off runs the 1-item check again")
            assertEquals(1, setup.fakeWrites.lastLimit)
            assertTrue(setup.writeStore.privateRoutesCheckDue())

            setup.writes.flush()
            runCurrent()
            assertEquals(6, setup.fakeWrites.listCalls, "flush retries after the new network failure")
            assertEquals(1, setup.fakeWrites.lastLimit)
            assertFalse(setup.writeStore.hasPrivateRoutes())
            assertFalse(setup.writeStore.privateRoutesCheckDue())
            assertFalse(setup.writes.privateRoutesHidden.value, "the hidden-routes note goes")

            // 2. Toggling Experimental on then off while offline also clears the refusal for when the phone returns online.
            val offlineSetup =
                FailedScanSetup(me, backgroundScope, StandardTestDispatcher(testScheduler), listOf("Ridge"), listOf("Ridge"))
            offlineSetup.failScans = 2
            runCurrent()
            offlineSetup.writes.deletePrivateRoute(offlineSetup.uris.getValue("Ridge"), "Ridge")
            runCurrent()

            offlineSetup.scanFailure = CoreFailure.Other("alpha homeserver refuses /priv")
            offlineSetup.failScans = 1
            offlineSetup.typedPostsOn = false
            offlineSetup.writes.setTypedPostsEnabled(false)
            runCurrent()
            assertEquals(3, offlineSetup.fakeWrites.listCalls, "the 1-item check was refused")

            val online = offlineSetup.account.value as AccountState.SignedIn
            offlineSetup.account.value = online.copy(connection = Connection.Offline)
            runCurrent()
            offlineSetup.typedPostsOn = true
            offlineSetup.writes.setTypedPostsEnabled(true)
            runCurrent()
            offlineSetup.typedPostsOn = false
            offlineSetup.writes.setTypedPostsEnabled(false)
            runCurrent()
            assertEquals(3, offlineSetup.fakeWrites.listCalls, "offline toggles send nothing")

            offlineSetup.scanFailure = CoreFailure.Network("transient")
            offlineSetup.failScans = 1
            offlineSetup.account.value = online.copy(connection = Connection.Online)
            runCurrent()
            assertEquals(4, offlineSetup.fakeWrites.listCalls, "returning online after offline toggle runs the 1-item check")
            assertEquals(1, offlineSetup.fakeWrites.lastLimit)
            assertTrue(offlineSetup.writeStore.privateRoutesCheckDue())

            offlineSetup.writes.flush()
            runCurrent()
            assertEquals(5, offlineSetup.fakeWrites.listCalls, "flush retries after the network failure")
            assertEquals(1, offlineSetup.fakeWrites.lastLimit)
            assertFalse(offlineSetup.writeStore.hasPrivateRoutes())
            assertFalse(offlineSetup.writeStore.privateRoutesCheckDue())
            assertFalse(offlineSetup.writes.privateRoutesHidden.value, "the hidden-routes note goes")
        }

    private open class FakePrivateRouteWrites(
        private val author: String,
    ) : PubkyWrites {
        val stored = linkedMapOf<String, PrivateRouteRecord>()
        var failNextPut = false
        var listCalls = 0
        var lastLimit: Int? = null
        var lastReturnedIds: List<String> = emptyList()
        var lastUnchangedIds: List<String> = emptyList()
        private var seq = 0

        override val maxPhotoAttachments: Int = 4

        override fun buildPrivateRoute(
            author: String,
            draft: PrivateRouteDraft,
        ): BuiltWrite {
            seq++
            val id = "0032SSN7Q4EV$seq"
            val editId = "0032SSN7Q4EW$seq"
            val path = "/priv/maps/v1/posts/$id/$editId.json"
            val uri = "pubky://$author$path".substringBeforeLast('/')
            return BuiltWrite(path = path, uri = uri, json = Json.encodeToString(draft))
        }

        override suspend fun putPrivateRoute(
            path: String,
            json: String,
        ) {
            if (failNextPut) {
                failNextPut = false
                throw CoreFailure.Network("offline")
            }
            storeNow(path, json)
        }

        /** Stores the route at once, as a finished [putPrivateRoute] does. */
        fun storeNow(
            path: String,
            json: String,
        ) {
            val id = path.trimEnd('/').split('/').let { it[it.lastIndex - 1] }
            val editId = path.substringAfterLast('/').removeSuffix(".json")
            val uri = "pubky://$author/priv/maps/v1/posts/$id"
            val draft =
                runCatching { Json.decodeFromString<PrivateRouteDraft>(json) }.getOrElse {
                    val name = Regex("\"name\":\"([^\"]+)\"").find(json)?.groupValues?.get(1) ?: "Route"
                    PrivateRouteDraft(
                        name = name,
                        activity = PrivateRouteActivity.Bicycle,
                        waypoints =
                            listOf(
                                PrivateRouteWaypoint("geo:47.37,8.54"),
                                PrivateRouteWaypoint("geo:47.382,8.54"),
                            ),
                        line = Polyline5.encode(listOf(GeoPoint(47.3700, 8.5400), GeoPoint(47.3820, 8.5400))),
                        distanceMeters = 1400L,
                        durationSeconds = 300L,
                        recorded = false,
                    )
                }
            stored[uri] =
                PrivateRouteRecord(
                    uri = uri,
                    path = path,
                    id = id,
                    editId = editId,
                    createdAtMs = 1_795_608_000_000L + seq,
                    draft = draft,
                )
        }

        override suspend fun renamePrivateRoute(
            uri: String,
            name: String,
        ): PrivateRouteRecord {
            val existing = stored[uri] ?: throw CoreFailure.NotFound("gone")
            val updated = existing.copy(draft = existing.draft.copy(name = name), editId = existing.editId + "r")
            stored[uri] = updated
            return updated
        }

        override suspend fun deletePrivateRoute(uri: String) {
            stored.remove(uri)
        }

        override suspend fun privateRoutes(
            limit: Int,
            knownEditIds: Map<String, String>,
        ): PrivateRouteScanResult {
            listCalls++
            lastLimit = limit
            val all =
                stored.values
                    .toList()
                    .sortedByDescending { it.createdAtMs }
                    .take(limit)
            val unchanged = mutableSetOf<String>()
            val returned = mutableListOf<PrivateRouteRecord>()
            for (rec in all) {
                if (knownEditIds[rec.id] == rec.editId) {
                    unchanged += rec.id
                } else {
                    returned += rec
                }
            }
            lastReturnedIds = returned.map { it.id }
            lastUnchangedIds = unchanged.toList()
            return PrivateRouteScanResult(routes = returned, unchangedIds = unchanged)
        }

        override suspend fun tag(
            place: String,
            label: String,
        ): CachedTag = throw UnsupportedOperationException()

        override suspend fun untag(
            place: String,
            label: String,
        ) {}

        override fun buildPost(
            author: String,
            place: String,
            text: String,
        ): BuiltWrite = throw UnsupportedOperationException()

        override fun buildPhotos(
            author: String,
            place: String,
            photos: List<PhotoAttachmentInput>,
            caption: String?,
        ): BuiltPhotoSet = throw UnsupportedOperationException()

        override fun buildList(
            author: String,
            name: String,
            description: String?,
            places: List<String>,
            private: Boolean,
        ): BuiltWrite = throw UnsupportedOperationException()

        override fun buildTypedPost(
            author: String,
            place: String,
            draft: TypedDraft,
        ): BuiltWrite = throw UnsupportedOperationException()

        override suspend fun putTypedPost(
            path: String,
            json: String,
        ) {}

        override suspend fun deleteTypedPost(uri: String) {}

        override suspend fun put(
            path: String,
            json: String,
        ) {}

        override suspend fun putFile(
            path: String,
            bytes: ByteArray,
        ) {}

        override suspend fun editList(
            listUri: String,
            place: String,
            remove: Boolean,
        ): OwnList = throw UnsupportedOperationException()

        override suspend fun editListMany(
            listUri: String,
            places: List<String>,
            remove: Boolean,
        ): OwnList = throw UnsupportedOperationException()

        override suspend fun reviseList(
            listUri: String,
            revision: CollectionRevision,
        ): OwnList = throw UnsupportedOperationException()

        override suspend fun deleteList(listUri: String) {}

        override suspend fun lists(
            private: Boolean,
            skip: List<String>,
        ): ListScan = ListScan(emptyList(), emptyList())

        override suspend fun save(place: String): CachedBookmark = throw UnsupportedOperationException()

        override suspend fun unsave(place: String) {}

        override fun normalize(place: String): String = place
    }

    private companion object {
        const val HIKE_GPX =
            "<gpx><trk><name>Hike</name><trkseg>" +
                "<trkpt lat=\"47.3700\" lon=\"8.5400\"/><trkpt lat=\"47.3820\" lon=\"8.5400\"/>" +
                "</trkseg></trk></gpx>"
    }
}
