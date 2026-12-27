package to.pubky.maps.routes

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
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
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.tracks.Track
import to.pubky.maps.tracks.Waypoint
import to.pubky.maps.tracks.canTrimGpxEnds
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
import to.pubky.maps.write.PubkyWrites
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.write.WriteController
import to.pubky.maps.write.WriteOp
import to.pubky.maps.write.decodeOutboxOp
import to.pubky.maps.write.encodeOutboxOp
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

    private class FixedClock(
        private val millis: Long,
    ) : Clock {
        override fun now(): Instant = Instant.fromEpochMilliseconds(millis)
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

    private class FakePrivateRouteWrites(
        private val author: String,
    ) : PubkyWrites {
        val stored = linkedMapOf<String, PrivateRouteRecord>()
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

        override suspend fun privateRoutes(limit: Int): List<PrivateRouteRecord> =
            stored.values.toList().sortedByDescending { it.createdAtMs }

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
