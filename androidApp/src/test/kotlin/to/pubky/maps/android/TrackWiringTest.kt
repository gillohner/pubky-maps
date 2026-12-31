package to.pubky.maps.android

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.AppInfo
import to.pubky.maps.AppMapScreenUi
import to.pubky.maps.AppNavigation
import to.pubky.maps.IncomingActivityIntent
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.PageAnswer
import to.pubky.maps.account.WebPagePlaces
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.cache.db.CacheDatabase
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.SettingsRepository
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.InstalledApps
import to.pubky.maps.links.LinkFormat
import to.pubky.maps.links.LinkTarget
import to.pubky.maps.links.LinkedPlaces
import to.pubky.maps.links.MapLinks
import to.pubky.maps.links.OpenedLink
import to.pubky.maps.map.CardLaidOut
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.TRACK_START
import to.pubky.maps.map.TrackFitEffect
import to.pubky.maps.map.TrackMarkAt
import to.pubky.maps.map.rememberOpenTrackSlot
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routes.SavedRoute
import to.pubky.maps.routes.SavedRouteKind
import to.pubky.maps.routes.SavedRoutesController
import to.pubky.maps.routes.SavedRoutesStore
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.search.InMemoryRecentSearchStore
import to.pubky.maps.search.PinakesAnswer
import to.pubky.maps.search.PlaceSearch
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchController
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchServices
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.tracks.AppTracks
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
import to.pubky.maps.tracks.TrackFile
import to.pubky.maps.tracks.TrackFiles
import to.pubky.maps.tracks.TrackReader
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.BuiltPhotoSet
import to.pubky.maps.write.BuiltWrite
import to.pubky.maps.write.CollectionRevision
import to.pubky.maps.write.Kept
import to.pubky.maps.write.ListScan
import to.pubky.maps.write.OutboxFiles
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.PhoneSaved
import to.pubky.maps.write.PhotoAttachmentInput
import to.pubky.maps.write.PubkyWrites
import to.pubky.maps.write.SqlPhoneStore
import to.pubky.maps.write.SqlWriteStore
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.write.WriteController
import to.pubky.maps.write.WriteUi
import to.pubky.maps.write.db.PhoneDataDatabase
import to.pubky.maps.links.TravelMode as LinkTravelMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class TrackWiringTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val gpx =
        """
        <gpx version="1.1">
          <trk><name>Uetliberg</name><trkseg>
            <trkpt lat="47.3779" lon="8.5403"/>
            <trkpt lat="47.3497" lon="8.4914"/>
          </trkseg></trk>
        </gpx>
        """.trimIndent()

    private val hike =
        OpenTrack(
            track = Track("Uetliberg", listOf(listOf(GeoPoint(47.3779, 8.5403), GeoPoint(47.3497, 8.4914)))),
            title = "Uetliberg",
            openedAt = 100L,
        )

    private class FakeSettingsRepository : SettingsRepository {
        private val state = MutableStateFlow<AppSettings?>(AppSettings())
        override val settings: StateFlow<AppSettings?> = state
        override val stored = MutableStateFlow(AppSettings())
        override val storedState: StateFlow<AppSettings?> = stored

        override fun update(transform: (AppSettings) -> AppSettings) =
            kotlinx.coroutines.Job().apply { complete() }.also {
                val next = transform(stored.value)
                stored.value = next
                state.value = next
            }
    }

    private class MemorySavedRoutesStore(
        private val initial: List<SavedRoute> = emptyList(),
        private val gpxById: Map<String, String> = emptyMap(),
        private val readGate: CompletableDeferred<Unit>? = null,
    ) : SavedRoutesStore {
        private val routes = initial.toMutableList()
        private val files = gpxById.toMutableMap()

        override suspend fun list(): List<SavedRoute> = routes.toList()

        override suspend fun readGpx(id: String): String? {
            readGate?.await()
            return files[id]
        }

        override suspend fun save(
            route: SavedRoute,
            gpxText: String,
        ) {
            routes.removeAll { it.id == route.id }
            routes.add(0, route)
            files[route.id] = gpxText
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
            files.remove(id)
        }
    }

    private fun testAppDeps(
        reader: TrackReader = TrackReader { TrackFile.Read("hike.gpx", gpx) },
        routesStore: SavedRoutesStore? = null,
    ): AppDeps {
        val context: Application = RuntimeEnvironment.getApplication()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main.immediate)
        val accountDriver = AndroidSqliteDriver(CacheDatabase.Schema, context, null)
        val phoneDriver = AndroidSqliteDriver(PhoneDataDatabase.Schema, context, null)
        val phoneStore = SqlPhoneStore(phoneDriver)
        runBlocking {
            phoneStore.save(
                PhoneSaved(
                    place = "https://www.openstreetmap.org/node/270803095",
                    name = "Conditorei Schober",
                    savedAt = 1_000L,
                    point = GeoPoint(47.3722, 8.5446),
                ),
            )
        }
        val emptySearch =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ) = SourceAnswer.Answered(emptyList<to.pubky.maps.search.PhotonPlace>(), "https://photon.test")

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ) = SourceAnswer.Answered(PinakesAnswer(emptyList()), "https://pinakes.test")
            }
        val recents = InMemoryRecentSearchStore()
        val searchController = SearchController(emptySearch, recents, scope)
        val search = SearchServices(searchController, recents)
        val writesCore =
            object : PubkyWrites {
                override suspend fun tag(
                    place: String,
                    label: String,
                ) = CachedTag("/pub/social/v1/tags/t.json", place, label, 1_000L)

                override suspend fun untag(
                    place: String,
                    label: String,
                ) = Unit

                override fun buildPost(
                    author: String,
                    place: String,
                    text: String,
                ) = BuiltWrite("", "", "")

                override val maxPhotoAttachments: Int = 10

                override fun buildPhotos(
                    author: String,
                    place: String,
                    photos: List<PhotoAttachmentInput>,
                    caption: String?,
                ) = BuiltPhotoSet(emptyList(), BuiltWrite("", "", ""))

                override fun buildList(
                    author: String,
                    name: String,
                    description: String?,
                    places: List<String>,
                    private: Boolean,
                ) = BuiltWrite("", "", "")

                override fun buildTypedPost(
                    author: String,
                    place: String,
                    draft: TypedDraft,
                ) = BuiltWrite("", "", "")

                override suspend fun putTypedPost(
                    path: String,
                    json: String,
                ) = Unit

                override suspend fun deleteTypedPost(uri: String) = Unit

                override suspend fun put(
                    path: String,
                    json: String,
                ) = Unit

                override suspend fun putFile(
                    path: String,
                    bytes: ByteArray,
                ) = Unit

                override suspend fun editList(
                    listUri: String,
                    place: String,
                    remove: Boolean,
                ) = OwnList("", Kept.Private, "", emptyList(), true)

                override suspend fun editListMany(
                    listUri: String,
                    places: List<String>,
                    remove: Boolean,
                ) = OwnList("", Kept.Private, "", emptyList(), true)

                override suspend fun reviseList(
                    listUri: String,
                    revision: CollectionRevision,
                ) = OwnList("", Kept.Private, "", emptyList(), true)

                override suspend fun deleteList(listUri: String) = Unit

                override suspend fun lists(
                    private: Boolean,
                    skip: List<String>,
                ) = ListScan(emptyList(), emptyList())

                override suspend fun save(place: String) = CachedBookmark("", place)

                override suspend fun unsave(place: String) = Unit

                override fun normalize(place: String): String = place
            }
        val files =
            object : OutboxFiles {
                override fun write(bytes: ByteArray): String = ""

                override fun read(path: String): ByteArray? = null

                override fun delete(path: String) = Unit

                override fun deleteAllBut(keep: Set<String>) = Unit
            }
        val webPages =
            object : WebPagePlaces {
                override fun needsCard(target: String): Boolean = false

                override suspend fun known(uri: String): PageAnswer? = null

                override suspend fun forget() = Unit

                override suspend fun askAgain() = Unit

                override suspend fun isPlace(uri: String): Boolean? = null

                override suspend fun save() = Unit
            }
        val writeController =
            WriteController(
                writes = { writesCore },
                store = SqlWriteStore(accountDriver),
                phone = phoneStore,
                files = files,
                account = MutableStateFlow(AccountState.SignedOut()),
                updateAccount = {},
                refreshAccount = {},
                settings = { AppSettings() },
                scope = scope,
                io = Dispatchers.Main.immediate,
                now = { 1_000L },
                webPages = webPages,
            )
        val mapLinks =
            object : MapLinks {
                override fun read(text: String): OpenedLink? = null

                override suspend fun open(
                    text: String,
                    pinakesServers: List<String>,
                ): OpenedLink? = null

                override fun placeLink(
                    format: LinkFormat,
                    place: LinkTarget,
                ): String? = null

                override fun directionsLink(
                    format: LinkFormat,
                    place: LinkTarget,
                    mode: LinkTravelMode,
                ): String? = null
            }
        val linkedPlaces = LinkedPlaces(mapLinks, scope)
        val incomingIntents = Channel<IncomingActivityIntent>(Channel.BUFFERED)
        // Reads the GPX and builds saved routes on the test's main thread: waitForIdle() covers it, as it cannot cover Dispatchers.Default.
        val trackFiles = TrackFiles(reader, scope, parsing = Dispatchers.Main.immediate)
        val savedController =
            routesStore?.let { SavedRoutesController(it, scope, processing = Dispatchers.Main.immediate).also { ctrl -> ctrl.load() } }
        val appLinks =
            to.pubky.maps.links.AppLinks(
                mapLinks = mapLinks,
                linkedPlaces = linkedPlaces,
                share = {},
                installedApps =
                    object : InstalledApps {
                        override fun isInstalled(packageName: String) = false

                        override fun canOpenGeo() = false
                    },
                openApp = {},
            )
        return AppDeps(
            settings = FakeSettingsRepository(),
            links = appLinks,
            search = search,
            writes = WriteUi(writeController, null),
            tracks = AppTracks(trackFiles, savedController),
            incomingIntents = incomingIntents,
            trackFiles = trackFiles,
            saved = savedController,
        )
    }

    private class AppDeps(
        val settings: FakeSettingsRepository,
        val links: to.pubky.maps.links.AppLinks,
        val search: SearchServices,
        val writes: WriteUi,
        val tracks: AppTracks,
        val incomingIntents: Channel<IncomingActivityIntent>,
        val trackFiles: TrackFiles,
        val saved: SavedRoutesController?,
    )

    @Composable
    private fun Harness(
        deps: AppDeps,
        onMapUi: (AppMapScreenUi) -> Unit,
    ) {
        PubkyMapsTheme {
            AppNavigation(
                appInfo = AppInfo("0.4.0", 1),
                settings = AppSettings(),
                settingsRepository = deps.settings,
                loadLicences = { "[]" },
                updates = null,
                updatesState = null,
                account = null,
                links = deps.links,
                search = deps.search,
                places = null,
                writes = deps.writes,
                offline = null,
                regions = null,
                onMapDrawn = {},
                lastMapView = null,
                lastRoute = null,
                tracks = deps.tracks,
                onMapRenderStats = null,
                incomingIntents = deps.incomingIntents.receiveAsFlow(),
                mapContent = { ui ->
                    onMapUi(ui)
                    Text("Test map")
                },
            )
        }
    }

    private fun openBookmarksMap(ui: () -> AppMapScreenUi?) {
        compose.runOnUiThread { ui()?.writes?.onOpenSaved?.invoke() }
        compose.waitForIdle()
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Show on map").performClick()
        compose.waitForIdle()
        assertTrue(ui()?.writes?.collectionMap?.isActive == true)
    }

    @Test
    fun incomingGpxFilePopsToMapClearsCollectionAndOpensTrack() {
        val deps = testAppDeps()
        var latestUi: AppMapScreenUi? = null
        compose.setContent { Harness(deps) { latestUi = it } }
        compose.waitForIdle()

        // Open Bookmarks -> Show on map so collectionMap becomes active, then navigate to You.
        openBookmarksMap { latestUi }

        compose.runOnUiThread { latestUi?.onOpenYou?.invoke() }
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Test map").fetchSemanticsNodes().isEmpty())

        // Incoming GPX pops back to the map, clears the shown collection/bookmarks map, and opens the track.
        deps.incomingIntents.trySend(IncomingActivityIntent.Track("content://files.example/hike.gpx"))
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Test map").fetchSemanticsNodes().isNotEmpty() &&
                deps.trackFiles.state.value != null
        }
        compose.onNodeWithText("Test map").assertIsDisplayed()
        assertFalse(latestUi?.writes?.collectionMap?.isActive == true)
        assertEquals("Uetliberg", latestUi?.tracks?.track?.title)
    }

    @Test
    fun incomingUnreadableGpxPopsToMapWithoutClosingSearch() {
        val deps = testAppDeps(reader = TrackReader { TrackFile.Unreadable })
        var latestUi: AppMapScreenUi? = null
        compose.setContent { Harness(deps) { latestUi = it } }
        compose.waitForIdle()

        compose.runOnUiThread {
            deps.search.controller.startEditing()
            latestUi?.onOpenYou?.invoke()
        }
        compose.waitForIdle()

        deps.incomingIntents.trySend(IncomingActivityIntent.Track("content://files.example/missing.gpx"))
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Test map").fetchSemanticsNodes().isNotEmpty()
        }
        assertNull(deps.trackFiles.state.value)
        assertEquals(SearchMode.Editing, deps.search.controller.state.value.mode)
    }

    @Test
    fun openingSavedRouteFromYouAndAllRoutesPopsToMapClosesSearchAndClearsCollectionMap() {
        val route =
            SavedRoute(
                id = "r-1",
                name = "Saved Hike",
                kind = SavedRouteKind.Track,
                mode = TravelMode.Walk,
                meters = 3_800.0,
                seconds = 2_400.0,
                previewLines = listOf(listOf(GeoPoint(47.3779, 8.5403), GeoPoint(47.3497, 8.4914))),
                savedAt = 10_000L,
            )
        val deps = testAppDeps(routesStore = MemorySavedRoutesStore(listOf(route), mapOf("r-1" to gpx)))
        var latestUi: AppMapScreenUi? = null
        compose.setContent { Harness(deps) { latestUi = it } }
        compose.waitForIdle()

        // Open Bookmarks -> Show on map so collectionMap is active, and open Search.
        openBookmarksMap { latestUi }

        compose.runOnUiThread {
            deps.search.controller.startEditing()
            latestUi?.onOpenYou?.invoke()
        }
        compose.waitForIdle()
        assertEquals(SearchMode.Editing, deps.search.controller.state.value.mode)

        // Tap the saved route directly on You.
        compose.onNodeWithText("Saved Hike").performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Test map").fetchSemanticsNodes().isNotEmpty() &&
                deps.trackFiles.state.value != null
        }
        assertEquals(SearchMode.Idle, deps.search.controller.state.value.mode)
        assertEquals(
            "Saved Hike",
            deps.trackFiles.state.value
                ?.title,
        )
        assertFalse("opening a saved route from You must clear collectionMap", latestUi?.writes?.collectionMap?.isActive == true)

        // Also test opening from All routes (SavedRoutesDestination) with an active collection map.
        compose.runOnUiThread { latestUi?.tracks?.onClose?.invoke() }
        compose.waitForIdle()
        openBookmarksMap { latestUi }

        compose.runOnUiThread { latestUi?.onOpenYou?.invoke() }
        compose.waitForIdle()
        compose.onNodeWithText("All routes").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Saved Hike").performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Test map").fetchSemanticsNodes().isNotEmpty() &&
                deps.trackFiles.state.value != null
        }
        assertFalse("opening a saved route from All routes must clear collectionMap", latestUi?.writes?.collectionMap?.isActive == true)
        assertEquals(
            "Saved Hike",
            deps.trackFiles.state.value
                ?.title,
        )
    }

    @Test
    fun openingSavedRouteWithMissingGpxStaysOnRoutesAndKeepsCollectionAndSearch() {
        val route =
            SavedRoute(
                id = "r-1",
                name = "Saved Hike",
                kind = SavedRouteKind.Track,
                mode = TravelMode.Walk,
                meters = 3_800.0,
                seconds = 2_400.0,
                previewLines = listOf(listOf(GeoPoint(47.3779, 8.5403), GeoPoint(47.3497, 8.4914))),
                savedAt = 10_000L,
            )
        val deps = testAppDeps(routesStore = MemorySavedRoutesStore(listOf(route), emptyMap()))
        var latestUi: AppMapScreenUi? = null
        compose.setContent { Harness(deps) { latestUi = it } }
        compose.waitForIdle()

        openBookmarksMap { latestUi }
        compose.runOnUiThread {
            deps.search.controller.startEditing()
            latestUi?.onOpenYou?.invoke()
        }
        compose.waitForIdle()
        compose.onNodeWithText("All routes").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Saved Hike").performClick()
        compose.waitForIdle()

        assertTrue(compose.onAllNodesWithText("Test map").fetchSemanticsNodes().isEmpty())
        assertTrue(latestUi?.writes?.collectionMap?.isActive == true)
        assertEquals(SearchMode.Editing, deps.search.controller.state.value.mode)
        assertNull(deps.trackFiles.state.value)
    }

    @Test
    fun openingSavedRouteIsIgnoredIfUserLeftScreenBeforeReadFinished() {
        val gate = CompletableDeferred<Unit>()
        val route =
            SavedRoute(
                id = "r-1",
                name = "Saved Hike",
                kind = SavedRouteKind.Track,
                mode = TravelMode.Walk,
                meters = 3_800.0,
                seconds = 2_400.0,
                previewLines = listOf(listOf(GeoPoint(47.3779, 8.5403), GeoPoint(47.3497, 8.4914))),
                savedAt = 10_000L,
            )
        val deps = testAppDeps(routesStore = MemorySavedRoutesStore(listOf(route), mapOf("r-1" to gpx), readGate = gate))
        var latestUi: AppMapScreenUi? = null
        compose.setContent { Harness(deps) { latestUi = it } }
        compose.waitForIdle()

        compose.runOnUiThread { latestUi?.onOpenYou?.invoke() }
        compose.waitForIdle()
        compose.onNodeWithText("All routes").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Saved Hike").performClick()
        compose.waitForIdle()

        // Navigate back to You before readGpx returns.
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        gate.complete(Unit)
        compose.waitForIdle()

        // Should remain on You (not pop to Map) and not open the track.
        assertTrue(compose.onAllNodesWithText("Test map").fetchSemanticsNodes().isEmpty())
        assertNull(deps.trackFiles.state.value)
    }

    @Test
    fun trackFitEffectClosesSearchAndPlacesFitsOnceAndDefersWhileMapTaken() {
        val restoration = StateRestorationTester(compose)
        var track by mutableStateOf<OpenTrack?>(null)
        var mapTaken by mutableStateOf(false)
        var linkedGen by mutableIntStateOf(0)
        var cardLaidOut by mutableStateOf(CardLaidOut(0L, null))
        var searchCloses = 0
        var linkedCloses = 0
        var tappedClears = 0
        val fitted = mutableListOf<Pair<Long, Dp?>>()

        restoration.setContent {
            TrackFitEffect(
                track = track,
                mapTaken = mapTaken,
                linkedPlaceGeneration = linkedGen,
                closeSearch = { searchCloses++ },
                closeLinkedPlace = { linkedCloses++ },
                clearTapped = {
                    tappedClears++
                    // Simulate the TrackSheet/Panel placing for the current opening within the 500 ms wait.
                    val openedAt = track?.openedAt ?: 0L
                    cardLaidOut = CardLaidOut(openedAt, if (openedAt == 200L) 190.dp else 180.dp)
                },
                cardLaidOut = { cardLaidOut },
                fitTrack = { opened, cover -> fitted += opened.openedAt to cover },
            )
        }
        compose.waitForIdle()

        track = hike
        compose.waitForIdle()
        compose.waitUntil(timeoutMillis = 5_000) { fitted.size == 1 }
        assertEquals(1, searchCloses)
        assertEquals(1, linkedCloses)
        assertEquals(1, tappedClears)
        assertEquals(listOf(hike.openedAt to 180.dp), fitted)

        // Recreating the activity must not re-fit the already fitted track.
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertEquals(1, fitted.size)

        // Opening while mapTaken is true waits without closing search or places.
        mapTaken = true
        val second = hike.copy(openedAt = 200L)
        track = second
        compose.waitForIdle()
        assertEquals(1, searchCloses)
        assertEquals(1, fitted.size)

        // Freeing the map lets the waiting fit run.
        mapTaken = false
        compose.waitForIdle()
        compose.waitUntil(timeoutMillis = 5_000) { fitted.size == 2 }
        assertEquals(200L to 190.dp, fitted.last())
        assertEquals(2, searchCloses)
        assertEquals(2, linkedCloses)
        assertEquals(2, tappedClears)

        // Opening a linked place while a third track is waiting suppresses its fit when mapTaken clears.
        mapTaken = true
        val third = hike.copy(openedAt = 300L)
        track = third
        compose.waitForIdle()
        linkedGen++
        compose.waitForIdle()
        mapTaken = false
        compose.waitForIdle()
        assertEquals(2, fitted.size)
        assertEquals(2, searchCloses)

        // A kept track (OpenTrack.KEPT) never fits or closes search/places, and resets trackFittedAt
        // so a later opened track still fits.
        track = hike.copy(openedAt = OpenTrack.KEPT)
        compose.waitForIdle()
        assertEquals(2, fitted.size)
        assertEquals(2, searchCloses)
        assertEquals(2, linkedCloses)
        assertEquals(2, tappedClears)

        track = hike.copy(openedAt = 400L)
        compose.waitForIdle()
        compose.waitUntil(timeoutMillis = 5_000) { fitted.size == 3 }
        assertEquals(400L to 180.dp, fitted.last())
    }

    @Test
    fun rememberOpenTrackSlotShowsCardOnlyWhenMapFreeClearsMarkAndClosesOnBack() {
        var placeOpen by mutableStateOf(false)
        var searchOpen by mutableStateOf(false)
        var mapTaken by mutableStateOf(false)
        var trackMark by mutableStateOf<TrackMarkAt?>(TrackMarkAt(hike.openedAt, 0.5))
        var closes = 0
        val tappedOpened = mutableListOf<PlaceRef>()
        val started = mutableListOf<PlaceRef>()

        compose.setContent {
            PubkyMapsTheme {
                val slot =
                    rememberOpenTrackSlot(
                        track = hike,
                        onCloseTrack = { closes++ },
                        onShareTrack = null,
                        trackSaved = false,
                        onSaveTrack = null,
                        placeOpen = placeOpen,
                        searchOpen = searchOpen,
                        mapTaken = mapTaken,
                        hasPlacePage = placeOpen,
                        trackMark = trackMark,
                        onTrackMarkChange = { trackMark = it },
                        onCardPlacedFor = {},
                        startDirections = { uri, point, osm, _, _, _, _, _ ->
                            started += PlaceRef(uri, name = null, point = point, osm = osm, source = PlaceSource.Coordinates)
                        },
                        openTapped = { tappedOpened += it },
                    )
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    layers =
                        MapLayersUi(
                            to.pubky.maps.config.MapLayerChoice
                                .atStart(),
                        ),
                    track = slot,
                ) { Box(Modifier.fillMaxSize()) }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Uetliberg").assertIsDisplayed()
        assertNotNull(trackMark)

        // Opening a place over the track hides its card, clears the mark, and prevents Back from closing the track.
        placeOpen = true
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Uetliberg").fetchSemanticsNodes().isEmpty())
        assertNull(trackMark)
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(0, closes)

        // Search or mapTaken also keeps Back from closing the track.
        placeOpen = false
        searchOpen = true
        compose.waitForIdle()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(0, closes)

        searchOpen = false
        mapTaken = true
        compose.waitForIdle()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(0, closes)

        // With the map free again, a flat track opens at Half so Start and Directions to start show at once.
        mapTaken = false
        compose.waitForIdle()
        compose.onNodeWithText("Directions to start").assertIsDisplayed()
        compose.onNodeWithText("Directions to start").performClick()
        compose.waitForIdle()
        assertEquals(1, tappedOpened.size)
        assertEquals(TRACK_START, tappedOpened.single().category)
        assertEquals(1, started.size)

        // Pressing Back while the track card shows lowers its sheet to Hidden and closes the track.
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, closes)
    }

    @Test
    fun trackWithHeightsOpensAtLowestUntilHandleIsTapped() {
        val withHeights =
            OpenTrack(
                track =
                    Track(
                        name = "Climb",
                        lines = listOf(listOf(GeoPoint(47.3779, 8.5403), GeoPoint(47.3497, 8.4914))),
                        climb =
                            to.pubky.maps.tracks
                                .Climb(up = 400.0, down = 20.0),
                        profile =
                            to.pubky.maps.tracks
                                .ElevationProfile(List(10) { 400.0 + it * 40.0 }, 400.0, 760.0),
                    ),
                title = "Climb",
                openedAt = 101L,
            )
        compose.setContent {
            PubkyMapsTheme {
                val slot =
                    rememberOpenTrackSlot(
                        track = withHeights,
                        onCloseTrack = {},
                        onShareTrack = null,
                        trackSaved = false,
                        onSaveTrack = null,
                        placeOpen = false,
                        searchOpen = false,
                        mapTaken = false,
                        hasPlacePage = false,
                        trackMark = null,
                        onTrackMarkChange = {},
                        onCardPlacedFor = {},
                        startDirections = { _, _, _, _, _, _, _, _ -> },
                        openTapped = {},
                        onStartTrack = { _, _ -> },
                    )
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    layers =
                        MapLayersUi(
                            to.pubky.maps.config.MapLayerChoice
                                .atStart(),
                        ),
                    track = slot,
                ) { Box(Modifier.fillMaxSize()) }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Start").assertIsNotDisplayed()
        // At Lowest the body is faded out until the handle raises it to Half.
        compose.onNodeWithContentDescription("Drag handle").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Start").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun rememberOpenTrackSlotOnTabletClosesTrackDirectlyOnBack() {
        var closes = 0
        compose.setContent {
            PubkyMapsTheme {
                val slot =
                    rememberOpenTrackSlot(
                        track = hike,
                        onCloseTrack = { closes++ },
                        onShareTrack = null,
                        trackSaved = false,
                        onSaveTrack = null,
                        placeOpen = false,
                        searchOpen = false,
                        mapTaken = false,
                        hasPlacePage = false,
                        trackMark = null,
                        onTrackMarkChange = {},
                        onCardPlacedFor = {},
                        startDirections = null,
                        openTapped = {},
                    )
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    layers =
                        MapLayersUi(
                            to.pubky.maps.config.MapLayerChoice
                                .atStart(),
                        ),
                    track = slot,
                ) { Box(Modifier.fillMaxSize()) }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Uetliberg").assertIsDisplayed()

        // Tablet renders TrackPanel (trackSheetShown = false), so Back closes the track immediately.
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, closes)
    }
}
