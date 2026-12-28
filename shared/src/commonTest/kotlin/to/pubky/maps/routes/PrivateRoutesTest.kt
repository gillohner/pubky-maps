package to.pubky.maps.routes

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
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
import to.pubky.maps.write.WriteOp
import to.pubky.maps.write.decodeOutboxOp
import to.pubky.maps.write.encodeOutboxOp
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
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
                        object : PrivateRoutesBridge {
                            override val routes: StateFlow<List<OwnPrivateRoute>> get() = writes.privateRoutes

                            override fun canSavePrivate(): Boolean =
                                typedPostsOn &&
                                    (accountState.value as? AccountState.SignedIn)?.privateRoutesGranted == true

                            override fun save(
                                draft: PrivateRouteDraft,
                                routeSignature: String?,
                                gpxHash: String?,
                                onQueued: (SavedRoute?) -> Unit,
                            ) = writes.savePrivateRoute(draft, routeSignature, gpxHash, onQueued)

                            override fun rename(
                                uri: String,
                                name: String,
                            ) = writes.renamePrivateRoute(uri, name)

                            override fun delete(
                                uri: String,
                                name: String,
                            ) = writes.deletePrivateRoute(uri, name)

                            override fun refresh() = writes.refreshPrivateRoutes()
                        },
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

                            override fun canSavePrivate(): Boolean = allowPrivate

                            override fun save(
                                draft: PrivateRouteDraft,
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
            writes.savePrivateRoute(draft) { rejected = it }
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

                            override fun canSavePrivate(): Boolean = true

                            override fun save(
                                draft: PrivateRouteDraft,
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
    fun keptTrackPreservesOriginalTwoSegmentGpxWithHeightsAndTimesAndActsOnBothForRenameAndDelete() =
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

            fun makeController(store: SavedRoutesStore) =
                SavedRoutesController(
                    store = store,
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = dispatcher,
                    privateRoutes =
                        object : PrivateRoutesBridge {
                            override val routes: StateFlow<List<OwnPrivateRoute>> get() = writes.privateRoutes
                            override val privateRoutesHidden: StateFlow<Boolean> get() = writes.privateRoutesHidden
                            override val signedOut: StateFlow<Boolean> get() = writes.accountSignedOut

                            override fun canSavePrivate(): Boolean =
                                typedPostsOn && (accountState.value as? AccountState.SignedIn)?.privateRoutesGranted == true

                            override fun save(
                                draft: PrivateRouteDraft,
                                routeSignature: String?,
                                gpxHash: String?,
                                onQueued: (SavedRoute?) -> Unit,
                            ) = writes.savePrivateRoute(draft, routeSignature, gpxHash, onQueued)

                            override fun rename(
                                uri: String,
                                name: String,
                            ) = writes.renamePrivateRoute(uri, name)

                            override fun delete(
                                uri: String,
                                name: String,
                            ) = writes.deletePrivateRoute(uri, name)

                            override fun refresh() = writes.refreshPrivateRoutes()
                        },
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
            assertEquals(2, row.previewLines.size, "companion keeps separate segments in preview")
            assertEquals(105, row.waypointsCount, "companion keeps all > 98 waypoints count")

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

            // Another phone without companion falls back to the homeserver route line.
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

            // Rename acts on both homeserver post and phone companion.
            savedController.rename(row.id, "Ridge Traverse")
            runCurrent()
            assertEquals(
                "Ridge Traverse",
                fakeWrites.stored.values
                    .single()
                    .draft.name,
            )
            assertEquals("Ridge Traverse", phoneStore.readCompanion(row.uri, row.gpxHash)?.name)
            var renamedOpen: Pair<String, String>? = null
            savedController.open(row.id) { name, text -> renamedOpen = name to text }
            runCurrent()
            assertEquals("Ridge Traverse", renamedOpen?.first)
            assertEquals(rawGpx, renamedOpen?.second)

            // Toggling Experimental off preserves companion for when Experimental comes back on.
            typedPostsOn = false
            writes.setTypedPostsEnabled(false)
            runCurrent()
            assertTrue(
                savedController.state.value.routes
                    .isEmpty(),
            )
            assertTrue(savedController.state.value.privateRoutesHidden)
            assertNotNull(phoneStore.readCompanionGpx(row.uri, row.gpxHash))

            typedPostsOn = true
            writes.setTypedPostsEnabled(true)
            runCurrent()
            val restoredRow =
                savedController.state.value.routes
                    .single()
            assertEquals(rawGpx, phoneStore.readCompanionGpx(restoredRow.uri, restoredRow.gpxHash))
            assertEquals(openTrack.gpxHash, restoredRow.gpxHash)
            assertTrue(savedController.isTrackSaved(openTrack))

            // Delete removes both homeserver post and companion; Undo restores both.
            val delMsg = async { savedController.screenMessages.first() }
            savedController.delete(restoredRow.id)
            runCurrent()
            assertTrue(fakeWrites.stored.isEmpty())
            assertNull(phoneStore.readCompanionGpx(restoredRow.uri, restoredRow.gpxHash))

            val undo = assertNotNull(delMsg.await().undo)
            undo.invoke()
            runCurrent()
            val afterUndo =
                savedController.state.value.routes
                    .single()
            assertEquals(1, fakeWrites.stored.size)
            assertEquals(rawGpx, phoneStore.readCompanionGpx(afterUndo.uri, afterUndo.gpxHash))

            // Signing out clears companion GPX files.
            accountState.value = AccountState.SignedOut()
            runCurrent()
            assertTrue(phoneStore.listCompanions().isEmpty())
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

                            override fun canSavePrivate(): Boolean = true

                            override fun save(
                                draft: PrivateRouteDraft,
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
            writes1.savePrivateRoute(draft)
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
    fun signInAgainConflationClearsPrivateRoutesAndCompanionsAndOfflineDeleteKeepsHiddenFlag() =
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
            val companionStore = InMemoryRoutesStore()
            val controller =
                SavedRoutesController(
                    store = companionStore,
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = dispatcher,
                    privateRoutes =
                        object : PrivateRoutesBridge {
                            override val routes: StateFlow<List<OwnPrivateRoute>> = writes.privateRoutes
                            override val privateRoutesHidden: StateFlow<Boolean> = writes.privateRoutesHidden
                            override val signedOut: StateFlow<Boolean> = writes.accountSignedOut

                            override fun canSavePrivate(): Boolean =
                                typedPostsOn &&
                                    (accountState.value as? AccountState.SignedIn)?.privateRoutesGranted == true

                            override fun normalizeUri(uri: String): String = uri

                            override fun save(
                                draft: PrivateRouteDraft,
                                routeSignature: String?,
                                gpxHash: String?,
                                onQueued: (SavedRoute?) -> Unit,
                            ) = writes.savePrivateRoute(draft, routeSignature, gpxHash, onQueued)

                            override fun rename(
                                uri: String,
                                name: String,
                            ) = writes.renamePrivateRoute(uri, name)

                            override fun delete(
                                uri: String,
                                name: String,
                            ) = writes.deletePrivateRoute(uri, name)

                            override fun refresh() = writes.refreshPrivateRoutes()
                        },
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
            companionStore.saveCompanion(
                CompanionGpx(
                    gpxHash = "hash-first",
                    uri = null,
                    name = "First",
                    canTrimEnds = true,
                ),
                "<gpx/>",
            )
            controller.load()
            runCurrent()
            var queuedSummary: SavedRoute? = null
            writes.savePrivateRoute(firstDraft, gpxHash = "hash-first") { queuedSummary = it }
            writes.savePrivateRoute(secondDraft)
            runCurrent()
            // Queued summary stays lightweight without decoding polyline on caller's thread.
            val summary = assertNotNull(queuedSummary)
            assertTrue(summary.previewLines.isEmpty())
            assertFalse(summary.canTrimEnds == true)

            val firstRec =
                writes.privateRoutes.value
                    .first { it.record.draft.name == "First" }
                    .record
            assertEquals(firstRec.uri, companionStore.readCompanion(firstRec.uri, null)?.uri)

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

            // Conflated SignedOut -> SigningIn transition (e.g. signInAgain) must still clear caches & companions.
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
            assertTrue(companionStore.listCompanions().isEmpty(), "companions must clear on SigningIn after SignedIn")
            assertNull(companionStore.readCompanionGpx(firstRec.uri, "hash-first"))
        }

    @Test
    fun concurrentSignedOutDuringLoadClearsCompanionsAndPhoneDoubleTapSavesOnce() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val listGate = CompletableDeferred<Unit>()
            val signedOutFlow = MutableStateFlow(false)
            val routesFlow = MutableStateFlow<List<OwnPrivateRoute>>(emptyList())
            val delayedStore =
                object : SavedRoutesStore {
                    private val backing = InMemoryRoutesStore()

                    suspend fun seedCompanion() {
                        backing.saveCompanion(
                            CompanionGpx(
                                gpxHash = "stale-hash",
                                uri = "pubky://$me/priv/maps/v1/posts/r1",
                                name = "Leaked route",
                                canTrimEnds = false,
                            ),
                            "<gpx/>",
                        )
                    }

                    override suspend fun list(): List<SavedRoute> = backing.list()

                    override suspend fun readGpx(id: String): String? = backing.readGpx(id)

                    override suspend fun save(
                        route: SavedRoute,
                        gpxText: String,
                    ) = backing.save(route, gpxText)

                    override suspend fun rename(
                        id: String,
                        name: String,
                    ) = backing.rename(id, name)

                    override suspend fun delete(id: String) = backing.delete(id)

                    override suspend fun listCompanions(): List<CompanionGpx> {
                        listGate.await()
                        return backing.listCompanions()
                    }

                    override suspend fun saveCompanion(
                        companion: CompanionGpx,
                        gpxText: String,
                    ) = backing.saveCompanion(companion, gpxText)

                    override suspend fun linkCompanionUri(
                        gpxHash: String,
                        uri: String,
                    ) = backing.linkCompanionUri(gpxHash, uri)

                    override suspend fun readCompanion(
                        uri: String?,
                        gpxHash: String?,
                    ): CompanionGpx? = backing.readCompanion(uri, gpxHash)

                    override suspend fun readCompanionGpx(
                        uri: String?,
                        gpxHash: String?,
                    ): String? = backing.readCompanionGpx(uri, gpxHash)

                    override suspend fun clearCompanions() = backing.clearCompanions()
                }
            delayedStore.seedCompanion()

            val controller =
                SavedRoutesController(
                    store = delayedStore,
                    scope = backgroundScope,
                    clock = FixedClock(1_795_608_000_000L),
                    processing = dispatcher,
                    privateRoutes =
                        object : PrivateRoutesBridge {
                            override val routes: StateFlow<List<OwnPrivateRoute>> = routesFlow
                            override val signedOut: StateFlow<Boolean> = signedOutFlow

                            override fun canSavePrivate(): Boolean = false

                            override fun normalizeUri(uri: String): String = uri

                            override fun save(
                                draft: PrivateRouteDraft,
                                routeSignature: String?,
                                gpxHash: String?,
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
            // Signed-out signal arrives while load() is still waiting on listCompanions().
            signedOutFlow.value = true
            runCurrent()
            listGate.complete(Unit)
            runCurrent()

            assertTrue(delayedStore.listCompanions().isEmpty())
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
            // Must not revive stale companion name/metadata once signedOut cleared it.
            assertEquals(
                "Probe",
                controller.state.value.routes
                    .single()
                    .name,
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

    private class FixedClock(
        private val millis: Long,
    ) : Clock {
        override fun now(): Instant = Instant.fromEpochMilliseconds(millis)
    }

    private class InMemoryRoutesStore : SavedRoutesStore {
        private val routes = mutableListOf<SavedRoute>()
        private val gpx = mutableMapOf<String, String>()
        private val companions = mutableListOf<CompanionGpx>()
        private val companionGpx = mutableMapOf<String, String>()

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

        override suspend fun listCompanions(): List<CompanionGpx> = companions.toList()

        override suspend fun saveCompanion(
            companion: CompanionGpx,
            gpxText: String,
        ) {
            companions.removeAll { it.gpxHash == companion.gpxHash || (companion.uri != null && it.uri == companion.uri) }
            companions.add(0, companion)
            companionGpx[companion.gpxHash] = gpxText
        }

        override suspend fun readCompanion(
            uri: String?,
            gpxHash: String?,
        ): CompanionGpx? =
            companions.firstOrNull { uri != null && it.uri == uri }
                ?: companions.firstOrNull { gpxHash != null && it.gpxHash == gpxHash }

        override suspend fun readCompanionGpx(
            uri: String?,
            gpxHash: String?,
        ): String? = readCompanion(uri, gpxHash)?.let { companionGpx[it.gpxHash] } ?: gpxHash?.let { companionGpx[it] }

        override suspend fun linkCompanionUri(
            gpxHash: String,
            uri: String,
        ) {
            val idx = companions.indexOfFirst { it.gpxHash == gpxHash }
            if (idx >= 0) companions[idx] = companions[idx].copy(uri = uri)
        }

        override suspend fun renameCompanion(
            uri: String?,
            gpxHash: String?,
            name: String,
        ) {
            for (i in companions.indices) {
                val item = companions[i]
                if ((uri != null && item.uri == uri) || (gpxHash != null && item.gpxHash == gpxHash)) {
                    companions[i] = item.copy(name = name)
                }
            }
        }

        override suspend fun deleteCompanion(
            uri: String?,
            gpxHash: String?,
        ) {
            val removed = companions.filter { (uri != null && it.uri == uri) || (gpxHash != null && it.gpxHash == gpxHash) }
            companions.removeAll(removed.toSet())
            removed.forEach { r ->
                if (companions.none { it.gpxHash == r.gpxHash }) companionGpx.remove(r.gpxHash)
            }
        }

        override suspend fun clearCompanions() {
            companions.clear()
            companionGpx.clear()
        }
    }

    private class FakePrivateRouteWrites(
        private val author: String,
    ) : PubkyWrites {
        val stored = linkedMapOf<String, PrivateRouteRecord>()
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
}
