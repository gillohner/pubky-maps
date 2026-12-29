package to.pubky.maps.routes

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import okio.buffer
import okio.fakefilesystem.FakeFileSystem
import okio.use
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
import to.pubky.maps.write.QueuedOp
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
                                keepOriginal: (suspend (account: String, routeId: String) -> Boolean)?,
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
                                keepOriginal: (suspend (account: String, routeId: String) -> Boolean)?,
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
    fun keptTrackKeepsItsOriginalByRouteIdThroughRenamesDeleteUndoAndSignOut() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fs = FakeFileSystem()
            val cache = FilePrivateRouteCache(fs, { "/cache/private-routes.json".toPath() })
            val phoneStore = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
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
            val writeStore = MemoryWriteStore()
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
                    markPrivateRouteDeleted = phoneStore::markOriginalDeleted,
                )

            fun makeController(
                store: SavedRoutesStore,
                w: WriteController = writes,
            ) = SavedRoutesController(
                store = store,
                scope = backgroundScope,
                clock = FixedClock(1_795_608_000_000L),
                processing = dispatcher,
                privateRoutes =
                    writeControllerPrivateRoutesBridge(
                        writes = { w },
                        accountState = { accountState.value },
                        settings = { AppSettings(typedPosts = typedPostsOn) },
                    ),
            )

            val savedController = makeController(phoneStore)
            savedController.load()
            runCurrent()

            val waypointsXml =
                (1..105).joinToString("\n") { i ->
                    """  <wpt lat="47.37${(10 + i % 80).toString().padStart(
                        2,
                        '0',
                    )}" lon="8.5400"><name>Spot $i</name><desc>Desc $i</desc></wpt>"""
                }
            val rawGpx =
                """
                <?xml version="1.0" encoding="UTF-8"?>
                <gpx version="1.1" creator="Recorder" xmlns="http://www.topografix.com/GPX/1/1">
                $waypointsXml
                  <trk><name>Two Stage Hike</name>
                    <trkseg>
                      <trkpt lat="47.3700" lon="8.5400"><ele>410</ele><time>2026-12-27T08:00:00Z</time></trkpt>
                      <trkpt lat="47.3750" lon="8.5400"><ele>520</ele><time>2026-12-27T08:20:00Z</time></trkpt>
                    </trkseg>
                    <trkseg>
                      <trkpt lat="47.3800" lon="8.5400"><ele>530</ele><time>2026-12-27T08:40:00Z</time></trkpt>
                      <trkpt lat="47.3850" lon="8.5400"><ele>640</ele><time>2026-12-27T09:00:00Z</time></trkpt>
                    </trkseg>
                  </trk>
                </gpx>
                """.trimIndent()
            val parsedOriginal = assertNotNull(Gpx.read(rawGpx))
            val openTrack =
                OpenTrack(
                    track = parsedOriginal,
                    title = "Two Stage Hike",
                    openedAt = 10L,
                    gpxHash = gpxSha256(rawGpx),
                )
            savedController.toggleSaveTrack(openTrack) { rawGpx }
            runCurrent()

            val row =
                savedController.state.value.routes
                    .single()
            assertEquals(Kept.Private, row.kept)
            assertEquals(2, row.previewLines.size, "the original keeps separate segments in preview")
            assertEquals(105, row.waypointsCount, "the original keeps all > 98 waypoints count")

            // Open on the same phone preserves both segments, heights, times, waypoint descriptions and all 105 waypoints.
            var openedPair: Pair<String, String>? = null
            savedController.open(row.id) { name, gpxText -> openedPair = name to gpxText }
            runCurrent()
            assertEquals(rawGpx, openedPair?.second)
            val reopened = assertNotNull(Gpx.read(openedPair!!.second))
            assertEquals(2, reopened.lines.size)
            assertNotNull(reopened.climb)
            assertNotNull(reopened.duration)
            assertEquals(105, reopened.waypoints.size)
            assertEquals("Desc 105", reopened.waypoints.last().description)

            // Share uncut returns the exact same bytes.
            val sharedUncut = mutableListOf<SharedFile>()
            savedController.share(row.id, trimEnds = false) { sharedUncut += it }
            runCurrent()
            assertEquals(rawGpx, sharedUncut.single().text)

            // Another phone without the original falls back to the homeserver route line.
            val otherPhoneStore = InMemoryRoutesStore()
            val otherPhoneController = makeController(otherPhoneStore)
            otherPhoneController.load()
            runCurrent()
            var otherOpened: Pair<String, String>? = null
            otherPhoneController.open(row.id) { name, text -> otherOpened = name to text }
            runCurrent()
            val otherParsed = assertNotNull(Gpx.read(otherOpened!!.second))
            assertEquals(1, otherParsed.lines.size)
            assertEquals(98, otherParsed.waypoints.size)

            // The original lies in the account's folder, named by the route's id.
            val routeId = row.id.removePrefix(PRIVATE_ROUTE_ID_PREFIX)
            assertEquals(rawGpx, fs.read("/saved-routes/originals/$me/$routeId.gpx".toPath()) { readUtf8() })

            // A rename here changes the homeserver post; the original keeps its bytes, the cut file only the new name.
            savedController.rename(row.id, "Ridge Traverse")
            runCurrent()
            assertEquals(
                "Ridge Traverse",
                fakeWrites.stored.values
                    .single()
                    .draft.name,
            )
            var renamedOpen: Pair<String, String>? = null
            savedController.open(row.id) { name, text -> renamedOpen = name to text }
            runCurrent()
            assertEquals("Ridge Traverse", renamedOpen?.first)
            assertEquals(rawGpx, renamedOpen?.second)
            testScheduler.advanceTimeBy(2_000L)
            val sharedCut = mutableListOf<SharedFile>()
            savedController.share(row.id, trimEnds = true) { sharedCut += it }
            runCurrent()
            assertTrue("Ridge Traverse" in sharedCut.single().text)
            assertFalse("Two Stage Hike" in sharedCut.single().text, "the old name stays out of the cut file")

            // Experimental off clears the route cache; a rename on another phone meanwhile keeps the link by id.
            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            runCurrent()
            assertTrue(
                savedController.state.value.routes
                    .isEmpty(),
            )
            assertTrue(savedController.state.value.privateRoutesHidden)
            fakeWrites.renamePrivateRoute(fakeWrites.stored.keys.single(), "Renamed elsewhere")
            typedPostsOn = true
            writes.setTypedPostsEnabled(true)
            runCurrent()
            val restoredRow =
                savedController.state.value.routes
                    .single()
            assertEquals("Renamed elsewhere", restoredRow.name)
            assertEquals(openTrack.gpxHash, restoredRow.gpxHash)
            assertEquals(2, restoredRow.previewLines.size)
            assertTrue(savedController.isTrackSaved(openTrack))
            var openedElsewhere: String? = null
            savedController.open(restoredRow.id) { _, text -> openedElsewhere = text }
            runCurrent()
            assertEquals(rawGpx, openedElsewhere)

            // Delete leaves the original GPX untouched; Undo copies it to the new route's id, with its hash.
            val delMsg = async { savedController.screenMessages.first() }
            savedController.delete(restoredRow.id)
            runCurrent()
            assertTrue(fakeWrites.stored.isEmpty())
            assertEquals(rawGpx, phoneStore.readOriginalGpx(me, routeId))
            assertNotNull(delMsg.await().undo).invoke()
            runCurrent()
            val afterUndo =
                savedController.state.value.routes
                    .single()
            val undoneId = afterUndo.id.removePrefix(PRIVATE_ROUTE_ID_PREFIX)
            assertTrue(undoneId != routeId)
            assertEquals(1, fakeWrites.stored.size)
            assertEquals(openTrack.gpxHash, afterUndo.gpxHash)
            var openedAfterUndo: String? = null
            savedController.open(afterUndo.id) { _, text -> openedAfterUndo = text }
            runCurrent()
            assertEquals(rawGpx, openedAfterUndo)
            assertEquals(rawGpx, phoneStore.readOriginalGpx(me, undoneId))
            assertTrue(
                savedController.screenMessages
                    .first()
                    .text
                    .startsWith("Kept"),
            )

            // A later start's mark cleanup removes the old deleted route's original while keeping active ones.
            val restartedWrites =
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
                    markPrivateRouteDeleted = phoneStore::markOriginalDeleted,
                )
            val restarted = makeController(phoneStore, restartedWrites)
            restarted.load()
            runCurrent()
            restarted.refreshPrivate()
            runCurrent()
            assertNull(phoneStore.readOriginalGpx(me, routeId))
            assertEquals(rawGpx, phoneStore.readOriginalGpx(me, undoneId))

            // Keep another track, then sign out: no original is left on the phone.
            restarted.delete(afterUndo.id)
            runCurrent()
            restarted.toggleSaveTrack(openTrack) { rawGpx }
            runCurrent()
            assertEquals(
                Kept.Private,
                restarted.state.value.routes
                    .single()
                    .kept,
            )
            accountState.value = AccountState.SignedOut()
            runCurrent()
            assertTrue(fs.listOrNull("/saved-routes/originals".toPath()).isNullOrEmpty())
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
                                keepOriginal: (suspend (account: String, routeId: String) -> Boolean)?,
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
                    decodePrivate = { rec, comp ->
                        decodeCalls++
                        decodePrivateGeometry(rec, comp)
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

            // Renaming r1 or clearing pending triggers zero polyline re-decodes.
            val r1Renamed = r1.copy(draft = r1.draft.copy(name = "Renamed Walk 1"))
            remoteFlow.value = listOf(OwnPrivateRoute(r1Renamed, false), OwnPrivateRoute(r2, false), OwnPrivateRoute(r3, false))
            runCurrent()
            assertEquals(3, decodeCalls, "name/pending changes must not re-decode geometries")
            assertEquals(
                "Renamed Walk 1",
                checkCtrl.state.value.routes
                    .first { it.uri == r1.uri }
                    .name,
            )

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
    fun signInAgainConflationClearsPrivateRoutesAndOriginalsAndOfflineDeleteKeepsHiddenFlag() =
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
            val originalStore = InMemoryRoutesStore()
            val controller =
                SavedRoutesController(
                    store = originalStore,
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
            writes.savePrivateRoute(
                firstDraft,
                me,
                gpxHash = "hash-first",
                keepOriginal = { account, routeId ->
                    originalStore.saveOriginal(account, routeId, HIKE_GPX)
                    true
                },
            ) { queuedSummary = it }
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
            assertEquals(HIKE_GPX, originalStore.readOriginalGpx(me, firstRec.id))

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

            // Conflated SignedOut -> SigningIn transition (e.g. signInAgain) must still clear caches and originals.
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
            assertTrue(originalStore.originals.isEmpty(), "originals must clear on SigningIn after SignedIn")
        }

    @Test
    fun signedOutClearsOriginalsAndPhoneDoubleTapSavesOnce() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val signedOutFlow = MutableStateFlow(false)
            val accountFlow = MutableStateFlow<String?>(me)
            val routesFlow = MutableStateFlow<List<OwnPrivateRoute>>(emptyList())
            val store = InMemoryRoutesStore()
            val wptsXml = (1..7).joinToString("") { """<wpt lat="47.37$it" lon="8.54"><name>W$it</name></wpt>""" }
            val sevenWptGpx =
                "<gpx version=\"1.1\">$wptsXml<trk><name>Probe</name><trkseg>" +
                    "<trkpt lat=\"47.3700\" lon=\"8.5400\"/><trkpt lat=\"47.3800\" lon=\"8.5500\"/>" +
                    "</trkseg></trk></gpx>"
            store.saveOriginal(me, "r1", sevenWptGpx)

            val controller =
                SavedRoutesController(
                    store = store,
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = dispatcher,
                    privateRoutes =
                        object : PrivateRoutesBridge {
                            override val routes: StateFlow<List<OwnPrivateRoute>> = routesFlow
                            override val signedOut: StateFlow<Boolean> = signedOutFlow
                            override val account: StateFlow<String?> = accountFlow

                            override fun canSavePrivate(): Boolean = false

                            override fun save(
                                draft: PrivateRouteDraft,
                                expectedAccount: String,
                                routeSignature: String?,
                                gpxHash: String?,
                                keepOriginal: (suspend (account: String, routeId: String) -> Boolean)?,
                                onQueued: (SavedRoute?) -> Unit,
                            ) = onQueued(null)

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
            accountFlow.value = null
            signedOutFlow.value = true
            runCurrent()
            assertTrue(store.originals.isEmpty())
            signedOutFlow.value = false
            accountFlow.value = me
            runCurrent()
            val matching =
                PrivateRouteRecord(
                    uri = "pubky://$me/priv/maps/v1/posts/r1",
                    path = "/priv/maps/v1/posts/r1/r1.json",
                    id = "r1",
                    editId = "r1",
                    createdAtMs = 1L,
                    draft =
                        PrivateRouteDraft(
                            name = "Probe",
                            activity = PrivateRouteActivity.Hiking,
                            waypoints = listOf(PrivateRouteWaypoint("geo:47.37,8.54"), PrivateRouteWaypoint("geo:47.38,8.55")),
                            line = Polyline5.encode(listOf(GeoPoint(47.37, 8.54), GeoPoint(47.38, 8.55))),
                            recorded = true,
                        ),
                    gpxHash = "stale-hash",
                )
            routesFlow.value = listOf(OwnPrivateRoute(matching))
            runCurrent()
            // A route listed later shows its own line, not the cleared original.
            assertEquals(
                0,
                controller.state.value.routes
                    .single()
                    .waypointsCount,
            )

            // Rapid double-tap on phone-only planned route keeps it saved instead of deleting.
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
    fun keepWithAnOriginalThatCannotBeReadOrStoredSaysSoAndQueuesNothing() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fakeWrites = FakePrivateRouteWrites(me)
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val writes = privateWriteController(fakeWrites, accountState, dispatcher)
            val store = InMemoryRoutesStore().apply { failOriginals = true }
            val controller = privateSavedRoutes(store, writes, accountState, dispatcher)
            controller.load()
            runCurrent()
            val messages = mutableListOf<String>()
            backgroundScope.launch { controller.mapMessages.collect { messages += it.text } }

            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            assertEquals(listOf(SavedRoutesController.SAVE_FAILED), messages)
            assertTrue(writes.privateRoutes.value.isEmpty(), "nothing is queued when the original cannot be kept")
            assertTrue(
                controller.state.value.routes
                    .isEmpty(),
            )

            store.failOriginals = false
            controller.toggleSaveTrack(hikeTrack()) { null }
            runCurrent()
            assertEquals(listOf(SavedRoutesController.SAVE_FAILED, SavedRoutesController.SAVE_FAILED), messages)
            assertTrue(writes.privateRoutes.value.isEmpty(), "nothing is queued when the original cannot be read")
            assertTrue(store.originals.isEmpty())

            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            assertEquals("Kept “Hike”", messages.last())
            assertEquals(1, store.originals.size)
            assertEquals(1, fakeWrites.stored.size)

            // Delete touches no file even when original storage is failing; Undo refuses when original cannot be copied.
            store.failOriginals = true
            val routeId =
                controller.state.value.routes
                    .single()
                    .id
            val delMsg = async { controller.screenMessages.first() }
            controller.delete(routeId)
            runCurrent()
            val deleted = delMsg.await()
            assertTrue(deleted.text.startsWith("Removed"))
            assertEquals(1, store.originals.size)
            assertNotNull(deleted.undo).invoke()
            runCurrent()
            assertEquals(SavedRoutesController.SAVE_FAILED, controller.screenMessages.first().text)
            assertTrue(fakeWrites.stored.isEmpty())
            assertEquals(1, store.originals.size)
        }

    @Test
    fun switchingStraightFromOneAccountToAnotherLeavesNothingOfTheFirst() =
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
            val routeId =
                controller.state.value.routes
                    .single()
                    .id
                    .removePrefix(PRIVATE_ROUTE_ID_PREFIX)
            assertEquals(HIKE_GPX, store.readOriginalGpx(me, routeId))

            val other = "o3fmowhpmn7nifmt6cfaebex3nmuirmhf7smbzwfmbqrhbmy8hgy"
            accountState.value = signedInAs(other)
            runCurrent()
            assertNull(store.readOriginalGpx(me, routeId))
            assertTrue(fs.listOrNull("/saved-routes/originals".toPath()).orEmpty().none { it.name == me }, "no folder of the first account")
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
                                keepOriginal: (suspend (account: String, routeId: String) -> Boolean)?,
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
            queued(privateRouteQueuedSummary(rec))
            runCurrent()
            // The list has the route, but its decoding waits: the second tap must not keep it again.
            hold = true
            remoteFlow.value = listOf(OwnPrivateRoute(rec, pending = true))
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
    fun aPrivateRouteWithItsOriginalOnThisPhoneIsATrackEvenWithoutTimes() {
        val rec =
            PrivateRouteRecord(
                uri = "pubky://$me/priv/maps/v1/posts/r1",
                path = "/priv/maps/v1/posts/r1/e1.json",
                id = "r1",
                editId = "e1",
                createdAtMs = 1L,
                draft =
                    PrivateRouteDraft(
                        name = "Hike",
                        activity = PrivateRouteActivity.Hiking,
                        waypoints = listOf(PrivateRouteWaypoint("geo:47.37,8.54"), PrivateRouteWaypoint("geo:47.382,8.54")),
                        line = Polyline5.encode(listOf(GeoPoint(47.37, 8.54), GeoPoint(47.382, 8.54))),
                        recorded = false,
                    ),
            )
        assertEquals(SavedRouteKind.Planned, privateRouteToSavedRoute(rec).kind)
        val withOriginal = privateRouteToSavedRoute(rec, decoded = decodePrivateGeometry(rec, OriginalGpx(gpxHash = "h")))
        assertEquals(SavedRouteKind.Track, withOriginal.kind)
        assertNull(withOriginal.mode)
        assertEquals("pubky-owner", privateRouteOwner("pubky://pubky-owner/priv/maps/v1/posts/r1"))
        assertNull(privateRouteOwner("https://example.com/r1"))
    }

    @Test
    fun deleteTwiceQuicklyUndoOpenPreservesOriginalBytes() =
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
            assertEquals(HIKE_GPX, reopened)
        }

    @Test
    fun undoWithPrivateSavingOffAndFailingPhoneStoreKeepsOriginal() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fs = FakeFileSystem()
            val cache = FilePrivateRouteCache(fs, { "/cache/private-routes.json".toPath() })
            val store = FailingPhoneSaveStore(fs, { "/saved-routes".toPath() }, dispatcher)
            val fakeWrites = FakePrivateRouteWrites(me)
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

            val messages = mutableListOf<SavedRouteMessage>()
            backgroundScope.launch { controller.screenMessages.collect { messages += it } }

            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            val row =
                controller.state.value.routes
                    .single()
            val oldRouteId = row.id.removePrefix(PRIVATE_ROUTE_ID_PREFIX)

            controller.delete(row.id)
            runCurrent()
            val undo = assertNotNull(messages.last().undo)

            // Switch Experimental off and fail the phone save during Undo.
            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            runCurrent()
            store.failPhoneSave = true
            undo.invoke()
            runCurrent()

            assertEquals(SavedRoutesController.SAVE_FAILED, messages.last().text)
            assertEquals(
                HIKE_GPX,
                store.readOriginalGpx(me, oldRouteId),
                "the original GPX must stay readable when Undo's phone save fails",
            )

            // Retrying Undo once the phone store succeeds restores the exact original GPX to phone storage.
            store.failPhoneSave = false
            undo.invoke()
            runCurrent()
            val phoneRow =
                controller.state.value.routes
                    .single()
            var reopened: String? = null
            controller.open(phoneRow.id) { _, text -> reopened = text }
            runCurrent()
            assertEquals(HIKE_GPX, reopened)
        }

    @Test
    fun undoWhoseSaveCannotBeQueuedKeepsOriginalForSecondTry() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fs = FakeFileSystem()
            val store = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
            val writeStore =
                object : MemoryWriteStore() {
                    var failNextEnqueue = false

                    override fun enqueue(op: WriteOp): QueuedOp {
                        if (failNextEnqueue) error("outbox full")
                        return super.enqueue(op)
                    }
                }
            val fakeWrites = FakePrivateRouteWrites(me)
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val writes =
                WriteController(
                    writes = { fakeWrites },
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
                    privateRouteCache = FilePrivateRouteCache(fs, { "/cache/private-routes.json".toPath() }),
                    privateRoutesEnabled = { true },
                )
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
            val oldRouteId = row.id.removePrefix(PRIVATE_ROUTE_ID_PREFIX)

            controller.delete(row.id)
            runCurrent()
            val undo = assertNotNull(messages.last().undo)

            // Fail outbox enqueue during Undo.
            writeStore.failNextEnqueue = true
            undo.invoke()
            runCurrent()
            assertEquals(SavedRoutesController.SAVE_FAILED, messages.last().text)
            assertTrue(
                controller.state.value.routes
                    .isEmpty(),
            )
            assertEquals(
                HIKE_GPX,
                store.readOriginalGpx(me, oldRouteId),
            )

            // Second Undo attempt succeeds and restores the exact original GPX.
            writeStore.failNextEnqueue = false
            undo.invoke()
            runCurrent()
            val restored =
                controller.state.value.routes
                    .single()
            var reopened: String? = null
            controller.open(restored.id) { _, text -> reopened = text }
            runCurrent()
            assertEquals(HIKE_GPX, reopened)
        }

    @Test
    fun switchingStraightFromAccountAToAccountBNeverPublishesAccountARoutes() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fs = FakeFileSystem()
            val delegate = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
            val cleanupGate = CompletableDeferred<Unit>()
            val gatedStore =
                object : SavedRoutesStore by delegate {
                    override suspend fun keepOriginalsOnlyOf(account: String?) {
                        if (account != null && account != me) cleanupGate.await()
                        delegate.keepOriginalsOnlyOf(account)
                    }
                }
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val writes = privateWriteController(FakePrivateRouteWrites(me), accountState, dispatcher)
            val controller = privateSavedRoutes(gatedStore, writes, accountState, dispatcher)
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

            assertFalse(statesAfterSwitch.isEmpty(), "switching account must publish cleared state before disk cleanup completes")
            for (st in statesAfterSwitch) {
                assertTrue(
                    st.routes.none { it.uri?.startsWith("pubky://$me/") == true },
                    "no route of account A may appear in any published state after switching to B: ${st.routes}",
                )
            }
            cleanupGate.complete(Unit)
            runCurrent()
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
                                keepOriginal: (suspend (account: String, routeId: String) -> Boolean)?,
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
    fun storeFailureAtEachStepOfDeleteAndUndoLeavesOriginalReadable() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fs = FakeFileSystem()
            val delegate = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
            var failReadOriginal = false
            var failHasOriginal = false
            var failCopyOriginal = false
            val flakyStore =
                object : SavedRoutesStore by delegate {
                    override suspend fun readOriginalGpx(
                        account: String,
                        routeId: String,
                    ): String? {
                        if (failReadOriginal) error("original decode read error")
                        return delegate.readOriginalGpx(account, routeId)
                    }

                    override suspend fun hasOriginal(
                        account: String,
                        routeId: String,
                    ): Boolean {
                        if (failHasOriginal) error("read error")
                        return delegate.hasOriginal(account, routeId)
                    }

                    override suspend fun copyOriginal(
                        account: String,
                        fromRouteId: String,
                        toRouteId: String,
                    ) {
                        if (failCopyOriginal) error("copy error")
                        delegate.copyOriginal(account, fromRouteId, toRouteId)
                    }
                }
            val fakeWrites = FakePrivateRouteWrites(me)
            var typedPostsOn = true
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val writeStore = MemoryWriteStore()
            val phoneStore = MemoryPhoneStore()
            val outboxFiles = MemoryOutboxFiles()
            val routeCache = FilePrivateRouteCache(fs, { "/cache/private-routes.json".toPath() })
            val writes =
                WriteController(
                    writes = { fakeWrites },
                    store = writeStore,
                    phone = phoneStore,
                    files = outboxFiles,
                    account = accountState,
                    updateAccount = {},
                    refreshAccount = {},
                    settings = { AppSettings(typedPosts = typedPostsOn) },
                    scope = backgroundScope,
                    io = dispatcher,
                    now = { 1_795_608_000_000L },
                    webPages = NoWebPages,
                    privateRouteCache = routeCache,
                    privateRoutesEnabled = { typedPostsOn },
                )
            val controller =
                SavedRoutesController(
                    store = flakyStore,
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

            val messages = mutableListOf<SavedRouteMessage>()
            backgroundScope.launch { controller.screenMessages.collect { messages += it } }

            // Save while initial readOriginalGpx fails so the route is published undecoded (`decodedByUri` has no entry).
            failReadOriginal = true
            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            failReadOriginal = false
            val row =
                controller.state.value.routes
                    .single()
            val oldId = row.id.removePrefix(PRIVATE_ROUTE_ID_PREFIX)

            // 1a. Delete while undecoded calls hasOriginal; when that fails, DELETE_FAILED and original intact.
            failHasOriginal = true
            controller.delete(row.id)
            runCurrent()
            assertEquals(SavedRoutesController.DELETE_FAILED, messages.last().text)
            assertEquals(1, controller.state.value.routes.size)
            assertEquals(HIKE_GPX, delegate.readOriginalGpx(me, oldId))

            // 1b. Rename so decode completes (cachedDecode now populated), then delete with hasOriginal failing:
            //     delete no longer needs hasOriginal and touches no file.
            controller.rename(row.id, "Hike decoded")
            runCurrent()
            controller.delete(row.id)
            runCurrent()
            assertEquals(HIKE_GPX, delegate.readOriginalGpx(me, oldId))
            failHasOriginal = false

            val undo = assertNotNull(messages.last().undo)
            assertEquals(HIKE_GPX, delegate.readOriginalGpx(me, oldId))

            // 2. Undo fails during copyOriginal -> queues nothing, says SAVE_FAILED, original still readable.
            failCopyOriginal = true
            undo.invoke()
            runCurrent()
            assertEquals(SavedRoutesController.SAVE_FAILED, messages.last().text)
            assertTrue(
                controller.state.value.routes
                    .isEmpty(),
            )
            assertTrue(fakeWrites.stored.isEmpty())
            assertEquals(HIKE_GPX, delegate.readOriginalGpx(me, oldId))

            // 2b. Atomic move failure during copyOriginal cleans up temp .new and leaves oldId untouched.
            var failAtomicMove = false
            val guardedFs =
                object : okio.ForwardingFileSystem(fs) {
                    override fun atomicMove(
                        source: okio.Path,
                        target: okio.Path,
                    ) {
                        if (failAtomicMove && target.name.endsWith(".gpx")) {
                            error("atomicMove interrupted")
                        }
                        super.atomicMove(source, target)
                    }
                }
            val moveFailStore = FileSavedRoutesStore(guardedFs, { "/saved-routes".toPath() }, dispatcher)
            failAtomicMove = true
            val failedCopy =
                runCatching {
                    moveFailStore.copyOriginal(me, oldId, "newRouteId")
                }
            assertTrue(failedCopy.isFailure)
            failAtomicMove = false
            assertEquals(HIKE_GPX, delegate.readOriginalGpx(me, oldId))
            assertNull(delegate.readOriginalGpx(me, "newRouteId"))
            assertFalse(fs.exists("/saved-routes/originals/$me/newRouteId.gpx.new".toPath()))

            // 3. Missing original file on disk when route had one -> Undo refuses and queues nothing.
            failCopyOriginal = false
            fs.delete("/saved-routes/originals/$me/$oldId.gpx".toPath(), mustExist = false)
            undo.invoke()
            runCurrent()
            assertEquals(SavedRoutesController.SAVE_FAILED, messages.last().text)
            assertTrue(
                controller.state.value.routes
                    .isEmpty(),
            )
            assertTrue(fakeWrites.stored.isEmpty())

            // Same missing-original check when Experimental / private saving is switched off.
            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            runCurrent()
            undo.invoke()
            runCurrent()
            assertEquals(SavedRoutesController.SAVE_FAILED, messages.last().text)
            assertTrue(
                controller.state.value.routes
                    .isEmpty(),
            )

            // 4. Delete while a later processRemoteRoutes decode is mid-flight on processing must never
            //    resurrect the deleted route when the decode finishes.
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
                    settings = { AppSettings(typedPosts = typedPostsOn) },
                )
            val heldRoutes = MutableStateFlow(baseBridge.routes.value)
            val raceController =
                SavedRoutesController(
                    store = delegate,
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
            typedPostsOn = true
            writes.setTypedPostsEnabled(true)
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

    @Test
    fun deleteMarksCleanUpOnlyAtNextStartAndKeepWaitingOrFailedDeletesAndOtherPhoneOriginals() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fs = FakeFileSystem()
            val cache = FilePrivateRouteCache(fs, { "/cache/private-routes.json".toPath() })
            val store = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
            val fakeWrites =
                object : FakePrivateRouteWrites(me) {
                    var failDelete = false

                    override suspend fun deletePrivateRoute(uri: String) {
                        if (failDelete) throw CoreFailure.Other("server refused delete")
                        super.deletePrivateRoute(uri)
                    }
                }
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val writeStore = MemoryWriteStore()
            val phoneStore = MemoryPhoneStore()
            val outboxFiles = MemoryOutboxFiles()

            fun makeWrites() =
                WriteController(
                    writes = { fakeWrites },
                    store = writeStore,
                    phone = phoneStore,
                    files = outboxFiles,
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
                    markPrivateRouteDeleted = store::markOriginalDeleted,
                )

            fun makeController(w: WriteController) =
                SavedRoutesController(
                    store = store,
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = dispatcher,
                    privateRoutes =
                        writeControllerPrivateRoutesBridge(
                            writes = { w },
                            accountState = { accountState.value },
                            settings = { AppSettings(typedPosts = true) },
                        ),
                )

            val writes1 = makeWrites()
            val run1 = makeController(writes1)
            run1.load()
            runCurrent()
            val msgs1 = mutableListOf<SavedRouteMessage>()
            backgroundScope.launch { run1.screenMessages.collect { msgs1 += it } }

            // Save 5 tracks: rGone (deleted online), rUndone (deleted + Undo -> rRestored),
            // rWaiting (deleted offline), rFailed (delete refused), rOtherPhone (vanished on server).
            listOf("Gone", "Undone", "Waiting", "Failed", "OtherPhone").forEachIndexed { idx, label ->
                val gpx = HIKE_GPX.replace("Hike", label)
                run1.toggleSaveTrack(OpenTrack(assertNotNull(Gpx.read(gpx)), label, idx + 1L, gpxSha256(gpx))) { gpx }
                runCurrent()
            }
            val idOf = { name: String ->
                fakeWrites.stored.values
                    .first { it.draft.name == name }
                    .id
            }
            val goneId = idOf("Gone")
            val undoneId = idOf("Undone")
            val waitingId = idOf("Waiting")
            val failedId = idOf("Failed")
            val otherPhoneId = idOf("OtherPhone")
            val otherPhoneUri =
                fakeWrites.stored.values
                    .first { it.id == otherPhoneId }
                    .uri

            // 1. Delete rGone online -> mark written, original stays until next start.
            run1.delete(PRIVATE_ROUTE_ID_PREFIX + goneId)
            runCurrent()
            assertTrue(fs.exists("/saved-routes/originals/$me/$goneId.gpx".toPath()))
            assertTrue(fs.exists("/saved-routes/originals/$me/$goneId.del".toPath()))

            // 2. Delete rUndone online and tap Undo -> new route gets copy, old id keeps its mark for next start.
            run1.delete(PRIVATE_ROUTE_ID_PREFIX + undoneId)
            runCurrent()
            assertNotNull(msgs1.removeLast().undo).invoke()
            runCurrent()
            val restoredId =
                run1.state.value.routes
                    .first { it.name == "Undone" }
                    .id
                    .removePrefix(PRIVATE_ROUTE_ID_PREFIX)
            assertTrue(restoredId != undoneId)
            assertTrue(fs.exists("/saved-routes/originals/$me/$undoneId.del".toPath()))
            assertNotNull(store.readOriginalGpx(me, restoredId))

            // 3. Delete rFailed while server refuses delete -> NO mark written, route stays.
            fakeWrites.failDelete = true
            run1.delete(PRIVATE_ROUTE_ID_PREFIX + failedId)
            runCurrent()
            fakeWrites.failDelete = false
            assertFalse(fs.exists("/saved-routes/originals/$me/$failedId.del".toPath()))

            // 4. Delete rWaiting offline -> write still waits in outbox, NO mark yet.
            accountState.value =
                (accountState.value as AccountState.SignedIn).copy(connection = Connection.Offline)
            runCurrent()
            run1.delete(PRIVATE_ROUTE_ID_PREFIX + waitingId)
            runCurrent()
            assertFalse(fs.exists("/saved-routes/originals/$me/$waitingId.del".toPath()))

            // 5. Simulate rOtherPhone deleted from another phone (absent from server, no mark on this phone).
            fakeWrites.stored.remove(otherPhoneUri)

            // Next start (offline so waitingId's delete stays queued):
            val writes2 = makeWrites()
            val run2 = makeController(writes2)
            run2.load()
            runCurrent()

            // rGone and rUndone originals + marks are gone; rRestored opens exact original bytes.
            assertFalse(fs.exists("/saved-routes/originals/$me/$goneId.gpx".toPath()), "deleted route original must go at next start")
            assertFalse(fs.exists("/saved-routes/originals/$me/$goneId.del".toPath()))
            assertFalse(fs.exists("/saved-routes/originals/$me/$undoneId.gpx".toPath()), "old undone id original must go at next start")
            assertFalse(fs.exists("/saved-routes/originals/$me/$undoneId.del".toPath()))
            var openedRestored: String? = null
            run2.open(PRIVATE_ROUTE_ID_PREFIX + restoredId) { _, gpx -> openedRestored = gpx }
            runCurrent()
            assertEquals(HIKE_GPX.replace("Hike", "Undone"), openedRestored)

            // rWaiting (waiting write) keeps original without mark; rFailed (never confirmed) keeps original without mark.
            assertTrue(fs.exists("/saved-routes/originals/$me/$waitingId.gpx".toPath()), "waiting delete must keep original")
            assertFalse(fs.exists("/saved-routes/originals/$me/$waitingId.del".toPath()), "waiting delete must have no mark")
            assertTrue(fs.exists("/saved-routes/originals/$me/$failedId.gpx".toPath()), "failed delete must keep original")
            assertFalse(fs.exists("/saved-routes/originals/$me/$failedId.del".toPath()), "failed delete must have no mark")

            // rOtherPhone stays across restart (even after going online) until sign-out;
            // going online confirms rWaiting's delete and writes its mark for the following start.
            accountState.value =
                (accountState.value as AccountState.SignedIn).copy(connection = Connection.Online)
            runCurrent()
            assertTrue(fs.exists("/saved-routes/originals/$me/$otherPhoneId.gpx".toPath()), "other-phone delete stays until sign-out")
            assertTrue(fs.exists("/saved-routes/originals/$me/$waitingId.del".toPath()), "confirmed waiting delete writes mark")
            assertTrue(
                fs.exists("/saved-routes/originals/$me/$waitingId.gpx".toPath()),
                "same-run confirmed original stays until next start",
            )

            makeController(makeWrites()).also {
                it.load()
                runCurrent()
            }
            assertFalse(fs.exists("/saved-routes/originals/$me/$waitingId.gpx".toPath()), "confirmed delete gone at next start")
            assertFalse(fs.exists("/saved-routes/originals/$me/$waitingId.del".toPath()))
        }

    @Test
    fun deleteWithUnwritableMarkKeepsOriginalAndOfflineFailedDeleteWritesNoMark() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val baseFs = FakeFileSystem()
            var failMarkWrite = false
            val fs =
                object : okio.ForwardingFileSystem(baseFs) {
                    override fun atomicMove(
                        source: okio.Path,
                        target: okio.Path,
                    ) {
                        if (failMarkWrite && target.name.endsWith(".del")) error("disk full on mark")
                        super.atomicMove(source, target)
                    }
                }
            val cache = FilePrivateRouteCache(fs, { "/cache/private-routes.json".toPath() })
            val store = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
            val fakeWrites =
                object : FakePrivateRouteWrites(me) {
                    var failDelete = false

                    override suspend fun deletePrivateRoute(uri: String) {
                        if (failDelete) throw CoreFailure.Other("refused")
                        super.deletePrivateRoute(uri)
                    }
                }
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val writeStore = MemoryWriteStore()
            val phoneStore = MemoryPhoneStore()
            val outboxFiles = MemoryOutboxFiles()

            fun makeWrites() =
                WriteController(
                    writes = { fakeWrites },
                    store = writeStore,
                    phone = phoneStore,
                    files = outboxFiles,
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
                    markPrivateRouteDeleted = store::markOriginalDeleted,
                )

            fun makeController(w: WriteController) =
                SavedRoutesController(
                    store = store,
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = dispatcher,
                    privateRoutes =
                        writeControllerPrivateRoutesBridge(
                            writes = { w },
                            accountState = { accountState.value },
                            settings = { AppSettings(typedPosts = true) },
                        ),
                )

            val w1 = makeWrites()
            val c1 = makeController(w1)
            c1.load()
            runCurrent()
            c1.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            val id1 =
                c1.state.value.routes
                    .single()
                    .id
                    .removePrefix(PRIVATE_ROUTE_ID_PREFIX)

            // Mark write fails -> Delete still succeeds and original stays on disk even after restart.
            failMarkWrite = true
            c1.delete(PRIVATE_ROUTE_ID_PREFIX + id1)
            runCurrent()
            failMarkWrite = false
            assertTrue(
                c1.state.value.routes
                    .isEmpty(),
            )
            assertFalse(baseFs.exists("/saved-routes/originals/$me/$id1.del".toPath()))
            assertTrue(baseFs.exists("/saved-routes/originals/$me/$id1.gpx".toPath()))

            // Second track deleted offline, restarted offline, then fails online and clears mark when listed again.
            val gpx2 = HIKE_GPX.replace("Hike", "Second")
            c1.toggleSaveTrack(OpenTrack(assertNotNull(Gpx.read(gpx2)), "Second", 2L, gpxSha256(gpx2))) { gpx2 }
            runCurrent()
            val id2 =
                fakeWrites.stored.values
                    .single()
                    .id
            accountState.value = (accountState.value as AccountState.SignedIn).copy(connection = Connection.Offline)
            runCurrent()
            c1.delete(PRIVATE_ROUTE_ID_PREFIX + id2)
            runCurrent()

            cache.clear()
            val w2 = makeWrites()
            val c2 = makeController(w2)
            c2.load()
            runCurrent()
            assertTrue(baseFs.exists("/saved-routes/originals/$me/$id1.gpx".toPath()))
            assertTrue(baseFs.exists("/saved-routes/originals/$me/$id2.gpx".toPath()))
            assertFalse(baseFs.exists("/saved-routes/originals/$me/$id2.del".toPath()))

            fakeWrites.failDelete = true
            accountState.value = (accountState.value as AccountState.SignedIn).copy(connection = Connection.Online)
            runCurrent()
            assertTrue(baseFs.exists("/saved-routes/originals/$me/$id2.gpx".toPath()), "file kept when queued delete fails")
            assertFalse(baseFs.exists("/saved-routes/originals/$me/$id2.del".toPath()), "failed delete writes no mark")
        }

    private class FailingPhoneSaveStore(
        fileSystem: okio.FileSystem,
        directory: () -> okio.Path,
        io: CoroutineDispatcher,
    ) : SavedRoutesStore {
        private val delegate = FileSavedRoutesStore(fileSystem, directory, io)
        var failPhoneSave = false

        override suspend fun list() = delegate.list()

        override suspend fun readGpx(id: String) = delegate.readGpx(id)

        override suspend fun save(
            route: SavedRoute,
            gpxText: String,
        ) {
            if (failPhoneSave) error("phone store full")
            delegate.save(route, gpxText)
        }

        override suspend fun rename(
            id: String,
            name: String,
        ) = delegate.rename(id, name)

        override suspend fun delete(id: String) = delegate.delete(id)

        override suspend fun saveOriginal(
            account: String,
            routeId: String,
            gpxText: String,
        ) = delegate.saveOriginal(account, routeId, gpxText)

        override suspend fun hasOriginal(
            account: String,
            routeId: String,
        ) = delegate.hasOriginal(account, routeId)

        override suspend fun readOriginalGpx(
            account: String,
            routeId: String,
        ) = delegate.readOriginalGpx(account, routeId)

        override suspend fun copyOriginal(
            account: String,
            fromRouteId: String,
            toRouteId: String,
        ) = delegate.copyOriginal(account, fromRouteId, toRouteId)

        override suspend fun markOriginalDeleted(
            account: String,
            routeId: String,
        ) = delegate.markOriginalDeleted(account, routeId)

        override suspend fun deleteMarkedOriginals(account: String) = delegate.deleteMarkedOriginals(account)

        override suspend fun keepOriginalsOnlyOf(account: String?) = delegate.keepOriginalsOnlyOf(account)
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
    fun experimentalOffAndOnWithQueuedScanKeepsOriginalsAndRoutes() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fs = FakeFileSystem()
            val cache = FilePrivateRouteCache(fs, { "/cache/private-routes.json".toPath() })
            val store = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
            val scanGate = CompletableDeferred<Unit>()
            val actionGate = CompletableDeferred<Unit>()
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
            assertEquals(HIKE_GPX, store.readOriginalGpx(me, savedId))

            // Start a scan, block WriteController.actions, toggle Experimental off/on ahead of stale privateRoutesLoaded.
            pauseNextScan = true
            controller.refreshPrivate()
            runCurrent()
            val holdDraft =
                PrivateRouteDraft(
                    name = "Hold",
                    activity = PrivateRouteActivity.Hiking,
                    waypoints =
                        listOf(
                            PrivateRouteWaypoint("geo:47.37,8.54"),
                            PrivateRouteWaypoint("geo:47.38,8.54"),
                        ),
                    recorded = false,
                    line = Polyline5.encode(listOf(GeoPoint(47.37, 8.54), GeoPoint(47.38, 8.54))),
                )
            writes.savePrivateRoute(holdDraft, expectedAccount = me, keepOriginal = { _, _ ->
                actionGate.await()
                false
            })
            runCurrent()
            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            typedPostsOn = true
            writes.setTypedPostsEnabled(true)
            scanGate.complete(Unit)
            runCurrent()
            actionGate.complete(Unit)
            runCurrent()

            assertEquals(HIKE_GPX, store.readOriginalGpx(me, savedId), "original GPX must never be deleted when Experimental toggles")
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
    fun aToBInMiddleOfOpenShareAndUndoWithPrivateSavingOffDropsOutput() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val accountB = "o3fmowhpmn7nifmt6cfaebex3nmuirmhf7smbzwfmbqrhbmy8hgy"
            val fs = FakeFileSystem()
            val delegate = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
            var readGate: CompletableDeferred<Unit>? = null
            val gatedStore =
                object : SavedRoutesStore by delegate {
                    override suspend fun readOriginalGpx(
                        account: String,
                        routeId: String,
                    ): String? {
                        readGate?.await()
                        return delegate.readOriginalGpx(account, routeId)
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
                    store = gatedStore,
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
            val messages = mutableListOf<SavedRouteMessage>()
            backgroundScope.launch { controller.screenMessages.collect { messages += it } }

            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            val route =
                controller.state.value.routes
                    .single()

            // 1. A -> B during open() must not invoke openTrack or emit a message.
            val openGate = CompletableDeferred<Unit>()
            readGate = openGate
            var openedTrack = false
            controller.open(route.id) { _, _ -> openedTrack = true }
            runCurrent()
            accountState.value = signedInAs(accountB)
            openGate.complete(Unit)
            runCurrent()
            assertFalse(openedTrack, "open() must not hand out A's track after switching to B")
            assertTrue(messages.isEmpty())

            // Switch back to A (resetting A's stored routes since B cleared A's originals) for share() test.
            readGate = null
            fakeWrites.stored.clear()
            accountState.value = signedInAs(me)
            runCurrent()
            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            val route2 =
                controller.state.value.routes
                    .single()

            // 2. A -> B during share() must not invoke to(file) or emit a message.
            val shareGate = CompletableDeferred<Unit>()
            readGate = shareGate
            var sharedFile = false
            controller.share(route2.id) { sharedFile = true }
            runCurrent()
            accountState.value = signedInAs(accountB)
            shareGate.complete(Unit)
            runCurrent()
            assertFalse(sharedFile, "share() must not hand out A's file after switching to B")
            assertTrue(messages.isEmpty())

            // Switch back to A, save again, delete, turn private saving off, then switch A -> B mid-Undo.
            readGate = null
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
            val undo = assertNotNull(messages.removeLast().undo)
            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            runCurrent()

            val undoGate = CompletableDeferred<Unit>()
            readGate = undoGate
            undo.invoke()
            runCurrent()
            accountState.value = signedInAs(accountB)
            undoGate.complete(Unit)
            runCurrent()
            assertTrue(
                controller.state.value.routes
                    .isEmpty(),
                "Undo with private saving off must not save A's track into phone routes visible under B",
            )
            assertTrue(messages.isEmpty())
        }

    @Test
    fun aToBInMiddleOfUndoWithoutOriginalRefusesBeforeBuild() =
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
    fun aToBInMiddleOfSavePrivateSuspensionDropsBeforeOriginalAndBOutbox() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val accountB = "o3fmowhpmn7nifmt6cfaebex3nmuirmhf7smbzwfmbqrhbmy8hgy"
            val fs = FakeFileSystem()
            val fakeWrites = FakePrivateRouteWrites(me)
            val store = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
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

            // 1. A -> B while coreWrites() suspends inside savePrivateRoute drops before keepOriginal and outbox.
            var keepCalledDuringCoreSuspend = false
            var queued1: SavedRoute? = hikeSavedPlaceholder()
            blockCoreWrites = true
            writes.savePrivateRoute(
                draft,
                expectedAccount = me,
                keepOriginal = { _, _ ->
                    keepCalledDuringCoreSuspend = true
                    true
                },
                onQueued = { queued1 = it },
            )
            runCurrent()
            assertTrue(coreWritesPaused, "savePrivateRoute must suspend in coreWrites()")
            accountState.value = signedInAs(accountB)
            writesGate.complete(Unit)
            runCurrent()

            assertFalse(keepCalledDuringCoreSuspend, "A -> B during coreWrites() must abort before keepOriginal")
            assertNull(queued1)
            assertTrue(fakeWrites.stored.isEmpty(), "A's route must never upload under B")
            assertEquals(0, writes.waiting.value?.let { if (it) 1 else 0 } ?: 0)

            // 2. B -> me while keepOriginal suspends drops before enqueueing into me's outbox or emitting a message.
            val keepGate = CompletableDeferred<Unit>()
            var queued2: SavedRoute? = hikeSavedPlaceholder()
            val notices = mutableListOf<WriteMessage>()
            backgroundScope.launch { writes.messages.collect { notices += it } }
            writes.savePrivateRoute(
                draft,
                expectedAccount = accountB,
                keepOriginal = { acc, id ->
                    store.saveOriginal(acc, id, HIKE_GPX)
                    keepGate.await()
                    true
                },
                onQueued = { queued2 = it },
            )
            runCurrent()
            accountState.value = signedInAs(me)
            keepGate.complete(Unit)
            runCurrent()

            assertNull(queued2, "B -> me during keepOriginal must refuse before enqueue")
            assertTrue(fakeWrites.stored.isEmpty(), "B's route must never upload under me")
            assertFalse(writes.waiting.value == true, "no waiting write must stay in me's outbox")
            assertTrue(notices.isEmpty(), "dropped cross-account save must emit no notice")

            // 3. Stale-account rename/delete must also refuse without queueing under me.
            writes.renamePrivateRoute("pubky://$accountB/priv/maps/v1/posts/r9", "Hijack")
            writes.deletePrivateRoute("pubky://$accountB/priv/maps/v1/posts/r9", "Hijack")
            runCurrent()
            assertFalse(writes.waiting.value == true)
            assertTrue(notices.isEmpty())

            // 4. Right after sign-in (before WriteController catches up) and during SignedOut -> SignedIn readKeptGpx,
            // toggleSaveTrack never falls back to saving a phone-only copy.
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
    fun failedDeleteWithStaleOrCorruptOrOversizedCacheNeverDeletesOriginalAtRestart() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fs = FakeFileSystem()
            val cachePath = "/cache/private-routes.json".toPath()
            val cache = FilePrivateRouteCache(fs, { cachePath })
            val store = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
            val fakeWrites =
                object : FakePrivateRouteWrites(me) {
                    var failDelete = false

                    override suspend fun deletePrivateRoute(uri: String) {
                        if (failDelete) throw CoreFailure.Other("server refused delete")
                        super.deletePrivateRoute(uri)
                    }
                }
            val accountState = MutableStateFlow<AccountState>(signedInAs(me))
            val writeStore = MemoryWriteStore()
            val phoneStore = MemoryPhoneStore()
            val outboxFiles = MemoryOutboxFiles()

            fun makeWrites() =
                WriteController(
                    writes = { fakeWrites },
                    store = writeStore,
                    phone = phoneStore,
                    files = outboxFiles,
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
                    markPrivateRouteDeleted = store::markOriginalDeleted,
                )

            fun makeController(w: WriteController) =
                SavedRoutesController(
                    store = store,
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = dispatcher,
                    privateRoutes =
                        writeControllerPrivateRoutesBridge(
                            writes = { w },
                            accountState = { accountState.value },
                            settings = { AppSettings(typedPosts = true) },
                        ),
                )

            val w1 = makeWrites()
            val c1 = makeController(w1)
            c1.load()
            runCurrent()
            c1.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            val routeId =
                c1.state.value.routes
                    .single()
                    .id
                    .removePrefix(PRIVATE_ROUTE_ID_PREFIX)

            // Homeserver refuses delete -> original must never be marked or deleted across any cache anomaly.
            fakeWrites.failDelete = true
            c1.delete(PRIVATE_ROUTE_ID_PREFIX + routeId)
            runCurrent()
            fakeWrites.failDelete = false
            assertFalse(fs.exists("/saved-routes/originals/$me/$routeId.del".toPath()), "failed delete must write no mark")

            // 1. Stale single-route cache created after Experimental toggle/clear (missing live routeId).
            cache.clear()
            cache.put(
                PrivateRouteRecord(
                    uri = "pubky://$me/priv/maps/v1/posts/other",
                    path = "/priv/maps/v1/posts/other/e1.json",
                    id = "other",
                    editId = "e1",
                    createdAtMs = 1L,
                    draft =
                        PrivateRouteDraft(
                            name = "Other",
                            activity = PrivateRouteActivity.Foot,
                            waypoints = listOf(PrivateRouteWaypoint("geo:47.37,8.54"), PrivateRouteWaypoint("geo:47.38,8.54")),
                            line = Polyline5.encode(listOf(GeoPoint(47.37, 8.54), GeoPoint(47.38, 8.54))),
                        ),
                ),
            )
            accountState.value = (accountState.value as AccountState.SignedIn).copy(connection = Connection.Offline)
            runCurrent()
            makeController(makeWrites()).also {
                it.load()
                runCurrent()
            }
            assertEquals(HIKE_GPX, store.readOriginalGpx(me, routeId), "stale partial cache must not delete original")

            // 2. Missing cache.
            cache.clear()
            makeController(makeWrites()).also {
                it.load()
                runCurrent()
            }
            assertEquals(HIKE_GPX, store.readOriginalGpx(me, routeId), "missing cache must not delete original")

            // 3. Cut-off / corrupt JSON cache.
            fs.createDirectories(cachePath.parent!!)
            fs.sink(cachePath).buffer().use { it.writeUtf8("{\"version\":1,\"routes\":[{\"uri\":") }
            makeController(makeWrites()).also {
                it.load()
                runCurrent()
            }
            assertEquals(HIKE_GPX, store.readOriginalGpx(me, routeId), "cut-off cache must not delete original")

            // 4. Oversized (> 8 MB) cache.
            val chunk = "x".repeat(64 * 1024)
            fs.sink(cachePath).buffer().use { sink ->
                repeat(130) { sink.writeUtf8(chunk) }
            }
            makeController(makeWrites()).also {
                it.load()
                runCurrent()
            }
            assertEquals(HIKE_GPX, store.readOriginalGpx(me, routeId), "oversized cache must not delete original")
        }

    @Test
    fun offlineDeleteSurvivesTwoStartsAndNotFoundOrConfirmedDeletesAtNextStart() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val fs = FakeFileSystem()
            val cache = FilePrivateRouteCache(fs, { "/cache/private-routes.json".toPath() })
            val store = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
            val fakeWrites =
                object : FakePrivateRouteWrites(me) {
                    var throwNotFoundOnDelete = false

                    override suspend fun deletePrivateRoute(uri: String) {
                        if (throwNotFoundOnDelete) {
                            stored.remove(uri)
                            throw CoreFailure.NotFound("already gone")
                        }
                        super.deletePrivateRoute(uri)
                    }
                }
            val accountState = MutableStateFlow<AccountState>(signedInAs(me, Connection.Offline))
            val writeStore = MemoryWriteStore()
            val phoneStore = MemoryPhoneStore()
            val outboxFiles = MemoryOutboxFiles()

            fun makeWrites() =
                WriteController(
                    writes = { fakeWrites },
                    store = writeStore,
                    phone = phoneStore,
                    files = outboxFiles,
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
                    markPrivateRouteDeleted = store::markOriginalDeleted,
                )

            fun makeController(w: WriteController) =
                SavedRoutesController(
                    store = store,
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = dispatcher,
                    privateRoutes =
                        writeControllerPrivateRoutesBridge(
                            writes = { w },
                            accountState = { accountState.value },
                            settings = { AppSettings(typedPosts = true) },
                        ),
                )

            val w1 = makeWrites()
            val c1 = makeController(w1)
            c1.load()
            runCurrent()
            accountState.value = signedInAs(me, Connection.Online)
            runCurrent()
            c1.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            val gpx2 = HIKE_GPX.replace("Hike", "GoneAlready")
            c1.toggleSaveTrack(OpenTrack(assertNotNull(Gpx.read(gpx2)), "GoneAlready", 2L, gpxSha256(gpx2))) { gpx2 }
            runCurrent()
            val waitId =
                fakeWrites.stored.values
                    .first { it.draft.name == "Hike" }
                    .id
            val goneId =
                fakeWrites.stored.values
                    .first { it.draft.name == "GoneAlready" }
                    .id

            // Delete waitId while offline -> unconfirmed, so NO mark yet.
            accountState.value = signedInAs(me, Connection.Offline)
            runCurrent()
            c1.delete(PRIVATE_ROUTE_ID_PREFIX + waitId)
            runCurrent()
            assertFalse(fs.exists("/saved-routes/originals/$me/$waitId.del".toPath()), "offline unconfirmed delete writes no mark")

            // Start 2 (still offline): waitId stays; go online in Start 2 -> confirmed, mark written (still on disk in Start 2).
            val w2 = makeWrites()
            val c2 = makeController(w2)
            c2.load()
            runCurrent()
            assertTrue(fs.exists("/saved-routes/originals/$me/$waitId.gpx".toPath()), "file stays over offline start")
            accountState.value = signedInAs(me, Connection.Online)
            runCurrent()
            assertTrue(fs.exists("/saved-routes/originals/$me/$waitId.del".toPath()), "confirmation writes delete mark")

            // NotFound counts as confirmed too -> no failure notice, mark written.
            val writeNotices = mutableListOf<WriteMessage>()
            backgroundScope.launch { w2.messages.collect { writeNotices += it } }
            fakeWrites.throwNotFoundOnDelete = true
            c2.delete(PRIVATE_ROUTE_ID_PREFIX + goneId)
            runCurrent()
            fakeWrites.throwNotFoundOnDelete = false
            assertTrue(writeNotices.isEmpty(), "NotFound on delete must count as confirmed without error notice: $writeNotices")
            assertTrue(fs.exists("/saved-routes/originals/$me/$goneId.del".toPath()), "NotFound delete writes delete mark")

            // Start 3: both marked originals and marks are deleted.
            val w3 = makeWrites()
            val c3 = makeController(w3)
            c3.load()
            runCurrent()
            assertFalse(fs.exists("/saved-routes/originals/$me/$waitId.gpx".toPath()), "confirmed waitId gone at next start")
            assertFalse(fs.exists("/saved-routes/originals/$me/$waitId.del".toPath()))
            assertFalse(fs.exists("/saved-routes/originals/$me/$goneId.gpx".toPath()), "NotFound goneId gone at next start")
            assertFalse(fs.exists("/saved-routes/originals/$me/$goneId.del".toPath()))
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
    fun aToBOrDisabledDuringPrivateSaveNeverFallsBackToPhoneAndKeepOriginalFailureEmitsSingleMessage() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val accountB = "o3fmowhpmn7nifmt6cfaebex3nmuirmhf7smbzwfmbqrhbmy8hgy"
            val fs = FakeFileSystem()
            val delegate = FileSavedRoutesStore(fs, { "/saved-routes".toPath() }, dispatcher)
            var failOriginals = false
            var failReadOriginal = false
            var hasOriginalGate: CompletableDeferred<Unit>? = null
            val gatedStore =
                object : SavedRoutesStore by delegate {
                    override suspend fun saveOriginal(
                        account: String,
                        routeId: String,
                        gpxText: String,
                    ) {
                        if (failOriginals) error("disk full")
                        delegate.saveOriginal(account, routeId, gpxText)
                    }

                    override suspend fun readOriginalGpx(
                        account: String,
                        routeId: String,
                    ): String? {
                        if (failReadOriginal) error("read error")
                        return delegate.readOriginalGpx(account, routeId)
                    }

                    override suspend fun hasOriginal(
                        account: String,
                        routeId: String,
                    ): Boolean {
                        hasOriginalGate?.await()
                        return delegate.hasOriginal(account, routeId)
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
                    store = gatedStore,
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
            val writeMsgs = mutableListOf<WriteMessage>()
            backgroundScope.launch { controller.mapMessages.collect { mapMsgs += it } }
            backgroundScope.launch { controller.screenMessages.collect { screenMsgs += it } }
            backgroundScope.launch { writes.messages.collect { writeMsgs += it } }

            // 1. A -> B mid-readKeptGpx during private track save: nothing in phone routes, no message of A on B's screen.
            val gate1 = CompletableDeferred<Unit>()
            controller.toggleSaveTrack(hikeTrack()) {
                gate1.await()
                HIKE_GPX
            }
            runCurrent()
            accountState.value = signedInAs(accountB)
            gate1.complete(Unit)
            runCurrent()
            assertTrue(delegate.list().isEmpty(), "A -> B during private track save must never save into phone routes")
            assertTrue(mapMsgs.isEmpty(), "A -> B during private track save must emit no message on B's screen")

            // 2. Experimental turned off mid-readKeptGpx while same account stays: stops without falling back to phone, says SAVE_FAILED.
            accountState.value = signedInAs(me)
            runCurrent()
            val gate2 = CompletableDeferred<Unit>()
            controller.toggleSaveTrack(hikeTrack()) {
                gate2.await()
                HIKE_GPX
            }
            runCurrent()
            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            gate2.complete(Unit)
            runCurrent()
            assertTrue(delegate.list().isEmpty(), "disabling Experimental mid-private-save must not fall through to phone routes")
            assertEquals(listOf(SavedRoutesController.SAVE_FAILED), mapMsgs.map { it.text })

            // 3. A -> B while hasOriginal suspends inside removeWithUndoLocked: no "Removed ..." message on B's screen.
            mapMsgs.clear()
            screenMsgs.clear()
            typedPostsOn = true
            writes.setTypedPostsEnabled(true)
            accountState.value = signedInAs(me)
            runCurrent()
            failReadOriginal = true
            controller.toggleSaveTrack(hikeTrack()) { HIKE_GPX }
            runCurrent()
            failReadOriginal = false
            val rowToDelete =
                controller.state.value.routes
                    .single()
            val delGate = CompletableDeferred<Unit>()
            hasOriginalGate = delGate
            controller.delete(rowToDelete.id)
            runCurrent()
            accountState.value = signedInAs(accountB)
            delGate.complete(Unit)
            runCurrent()
            hasOriginalGate = null
            assertTrue(screenMsgs.isEmpty(), "A -> B during removeWithUndoLocked hasOriginal must emit no message on B's screen")
            assertEquals(1, fakeWrites.stored.size, "A -> B during removeWithUndoLocked must not queue delete")

            // 4. keepOriginal disk error emits ONLY SAVE_FAILED (never a second generic WriteController exception notice).
            mapMsgs.clear()
            writeMsgs.clear()
            accountState.value = signedInAs(me)
            runCurrent()
            val gpx3 = HIKE_GPX.replace("Hike", "FailOriginal")
            failOriginals = true
            controller.toggleSaveTrack(OpenTrack(assertNotNull(Gpx.read(gpx3)), "FailOriginal", 3L, gpxSha256(gpx3))) { gpx3 }
            runCurrent()
            failOriginals = false
            assertEquals(listOf(SavedRoutesController.SAVE_FAILED), mapMsgs.map { it.text })
            assertTrue(writeMsgs.isEmpty(), "keepOriginal disk error must not emit duplicate WriteMessage: $writeMsgs")
        }

    private fun hikeSavedPlaceholder(): SavedRoute =
        SavedRoute("tmp", "Tmp", SavedRouteKind.Track, null, 1.0, null, null, null, 0, emptyList(), emptyList(), 0L)

    private class FixedClock(
        private val millis: Long,
    ) : Clock {
        override fun now(): Instant = Instant.fromEpochMilliseconds(millis)
    }

    private class InMemoryRoutesStore : SavedRoutesStore {
        private val routes = mutableListOf<SavedRoute>()
        private val gpx = mutableMapOf<String, String>()
        val originals = mutableMapOf<String, String>()
        var failOriginals = false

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

        override suspend fun saveOriginal(
            account: String,
            routeId: String,
            gpxText: String,
        ) {
            if (failOriginals) error("disk full")
            originals["$account/$routeId"] = gpxText
        }

        override suspend fun hasOriginal(
            account: String,
            routeId: String,
        ): Boolean {
            if (failOriginals) error("disk error")
            return "$account/$routeId" in originals
        }

        override suspend fun readOriginalGpx(
            account: String,
            routeId: String,
        ): String? = originals["$account/$routeId"]

        override suspend fun copyOriginal(
            account: String,
            fromRouteId: String,
            toRouteId: String,
        ) {
            if (failOriginals) error("disk full")
            val raw = checkNotNull(originals["$account/$fromRouteId"]) { "missing original" }
            originals["$account/$toRouteId"] = raw
        }

        override suspend fun markOriginalDeleted(
            account: String,
            routeId: String,
        ) {}

        override suspend fun deleteMarkedOriginals(account: String) {}

        override suspend fun keepOriginalsOnlyOf(account: String?) {
            originals.keys.removeAll { account == null || !it.startsWith("$account/") }
        }
    }

    private open class FakePrivateRouteWrites(
        private val author: String,
    ) : PubkyWrites {
        val stored = linkedMapOf<String, PrivateRouteRecord>()
        var failNextPut = false
        var listCalls = 0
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
            return BuiltWrite(path = path, uri = uri, json = "{\"name\":\"${draft.name}\"}")
        }

        override suspend fun putPrivateRoute(
            path: String,
            json: String,
        ) {
            if (failNextPut) {
                failNextPut = false
                throw CoreFailure.Network("offline")
            }
            val id = path.trimEnd('/').split('/').let { it[it.lastIndex - 1] }
            val editId = path.substringAfterLast('/').removeSuffix(".json")
            val uri = "pubky://$author/priv/maps/v1/posts/$id"
            val name = Regex("\"name\":\"([^\"]+)\"").find(json)?.groupValues?.get(1) ?: "Route"
            // Preserve draft fields from last built op or minimal round-trip.
            stored[uri] =
                PrivateRouteRecord(
                    uri = uri,
                    path = path,
                    id = id,
                    editId = editId,
                    createdAtMs = 1_795_608_000_000L + seq,
                    draft =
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
                        ),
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
