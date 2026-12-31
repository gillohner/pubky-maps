package to.pubky.maps.android

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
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
import to.pubky.maps.account.AccountController
import to.pubky.maps.account.AccountSession
import to.pubky.maps.account.AccountUi
import to.pubky.maps.account.CoreFailure
import to.pubky.maps.account.Page
import to.pubky.maps.account.PageAnswer
import to.pubky.maps.account.PubkyCore
import to.pubky.maps.account.PubkyRing
import to.pubky.maps.account.RingCallback
import to.pubky.maps.account.SavedPlace
import to.pubky.maps.account.SecretStore
import to.pubky.maps.account.SignInLink
import to.pubky.maps.account.SignInStep
import to.pubky.maps.account.Signer
import to.pubky.maps.account.WebPagePlaces
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.cache.SqlAccountCache
import to.pubky.maps.cache.db.CacheDatabase
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.SettingsRepository
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.fuel.FuelCountriesAnswer
import to.pubky.maps.fuel.FuelCountryMeta
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelPriceEntry
import to.pubky.maps.fuel.FuelPriceLookup
import to.pubky.maps.fuel.FuelStation
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.fuel.LoadedFuelCountry
import to.pubky.maps.links.AppLinks
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.InstalledApps
import to.pubky.maps.links.LinkFormat
import to.pubky.maps.links.LinkProvider
import to.pubky.maps.links.LinkTarget
import to.pubky.maps.links.LinkedPlaces
import to.pubky.maps.links.MapLinks
import to.pubky.maps.links.OpenedLink
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.InMemoryRecentSearchStore
import to.pubky.maps.search.PhotonPlace
import to.pubky.maps.search.PinakesAnswer
import to.pubky.maps.search.PlaceSearch
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchCategory
import to.pubky.maps.search.SearchController
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SearchGridKind
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchServices
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.BuiltPhotoSet
import to.pubky.maps.write.BuiltWrite
import to.pubky.maps.write.CachedOwnPost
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
import to.pubky.maps.write.WriteIntent
import to.pubky.maps.write.WriteTarget
import to.pubky.maps.write.WriteUi
import to.pubky.maps.write.db.PhoneDataDatabase
import to.pubky.maps.links.TravelMode as LinkTravelMode
import to.pubky.maps.write.SavedRoute as SavedBookmarksRoute

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class AccountWiringTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val closeables = mutableListOf<AutoCloseable>()

    @After
    fun stop() {
        scope.cancel()
        closeables.forEach { it.close() }
        closeables.clear()
    }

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

    private class MemorySecrets : SecretStore {
        private val values = mutableMapOf<String, String>()

        override suspend fun read(name: String): String? = values[name]

        override suspend fun write(
            name: String,
            value: String,
        ) {
            values[name] = value
        }

        override suspend fun delete(name: String) {
            values -= name
        }
    }

    private class FakeCore(
        private val signInGate: CompletableDeferred<SignInStep>? = null,
        private val startSignInFailure: CoreFailure? = null,
    ) : PubkyCore {
        override fun startSignIn(
            typedPosts: Boolean,
            signer: Signer,
        ): SignInLink {
            startSignInFailure?.let { throw it }
            return SignInLink(SIGN_IN_LINK, "nonce", "state", signer)
        }

        override fun resumeSignIn(pendingState: String): SignInLink = SignInLink(SIGN_IN_LINK, "nonce", pendingState, Signer.PubkyRing)

        override suspend fun awaitSignIn(): SignInStep = signInGate?.await() ?: awaitCancellation()

        override fun cancelSignIn() = Unit

        override fun ringCallback(
            url: String,
            nonce: String,
        ): RingCallback? = null

        override suspend fun installedSession(): SignInStep.SignedIn? = null

        override suspend fun restoreSession(secret: String): AccountSession = AccountSession(PUBLIC_KEY, "homeserver.example")

        override suspend fun signOut(): Boolean = true

        override fun forgetSession() = Unit

        override suspend fun publicGet(uri: String): ByteArray = error("unused")

        override suspend fun get(path: String): ByteArray = error("unused")

        override suspend fun list(
            dir: String,
            cursor: String?,
        ): Page<String> = Page(emptyList(), null)

        override suspend fun listBookmarks(cursor: String?): Page<SavedPlace> = Page(emptyList(), null)

        override fun mayBeMapPlace(target: String): Boolean = true

        companion object {
            const val PUBLIC_KEY = "8pin8pin8pin8pin8pin8pin8pin8pin8pin8pin8pin8pin8pin"
            const val SIGN_IN_LINK =
                "pubkyauth://signin_grant?caps=/pub/social/v1/tags/:rw&relay=https://httprelay.pubky.app/inbox&secret=NOT-A-SECRET"
        }
    }

    private class AppDeps(
        val settings: FakeSettingsRepository,
        val accountController: AccountController,
        val accountUi: AccountUi,
        val links: AppLinks,
        val linkedPlaces: LinkedPlaces,
        val openedLinkTexts: List<String>,
        val search: SearchServices,
        val writes: WriteUi,
        val savedPlaces: List<String>,
    )

    private fun testAppDeps(
        signedIn: Boolean = false,
        signInGate: CompletableDeferred<SignInStep>? = null,
        startSignInFailure: CoreFailure? = null,
        seedAccount: Boolean = false,
        seedPhoneBookmarks: List<Pair<PhoneSaved, Boolean>> = emptyList(),
    ): AppDeps {
        val context: Application = RuntimeEnvironment.getApplication()
        val accountDriver = AndroidSqliteDriver(CacheDatabase.Schema, context, null).also { closeables += it }
        val phoneDriver = AndroidSqliteDriver(PhoneDataDatabase.Schema, context, null).also { closeables += it }
        val accountCache = SqlAccountCache(accountDriver)
        val writeStore = SqlWriteStore(accountDriver)
        val phoneStore = SqlPhoneStore(phoneDriver)
        val seededPosts =
            if (seedAccount) {
                listOf(
                    CachedOwnPost(
                        uri = "pubky://${FakeCore.PUBLIC_KEY}/pub/social/v1/posts/post1",
                        place = "http://openstreetmap.org/node/270803095/",
                        kind = "note",
                        text = "Great pastries",
                        at = 4_000L,
                    ),
                )
            } else {
                emptyList()
            }
        val savedPlaces = mutableListOf<String>()
        val openedLinkTexts = mutableListOf<String>()

        fun normalizeOsm(place: String): String {
            val trimmed = place.trimEnd('/')
            return if (trimmed.startsWith("http://openstreetmap.org/")) {
                "https://www.openstreetmap.org/" + trimmed.removePrefix("http://openstreetmap.org/")
            } else {
                place
            }
        }

        runBlocking {
            seedPhoneBookmarks.forEach { (saved, pointPage) ->
                phoneStore.save(saved)
                if (pointPage) phoneStore.putPointPlace(saved.place)
            }
            if (seedAccount) {
                phoneStore.save(
                    PhoneSaved(
                        place = "geo:47.37031,8.55601",
                        name = "Home",
                        savedAt = 2_000L,
                        point = GeoPoint(47.37031, 8.55601),
                    ),
                )
                phoneStore.putPointPlace("geo:47.37031,8.55601")
                accountCache.begin(FakeCore.PUBLIC_KEY)
                accountCache.replace(
                    CachedAccount(
                        publicKey = FakeCore.PUBLIC_KEY,
                        name = "Ada",
                        refreshedAt = 3_000L,
                        tags = emptyList(),
                        bookmarks = listOf(CachedBookmark("/pub/social/v1/bookmarks/1", "http://openstreetmap.org/node/2405123/", 1_000L)),
                    ),
                )
                writeStore.putLabel("https://www.openstreetmap.org/node/2405123", "Cafe Odeon")
                writeStore.putLabel("https://www.openstreetmap.org/node/270803095", "Conditorei Schober")
                writeStore.replacePosts(seededPosts)
            }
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

        val secrets = MemorySecrets()
        if (signedIn) {
            runBlocking { secrets.write("session", "stored-secret") }
        }
        val health = ServiceHealth()
        val core = FakeCore(signInGate, startSignInFailure)
        val accountController =
            AccountController(
                createCore = { core },
                secrets = secrets,
                cache = accountCache,
                health = health,
                scope = scope,
                io = Dispatchers.Main.immediate,
                now = { 5_000L },
                webPages = webPages,
            )
        accountController.start()
        accountController.onForeground()
        val accountUi =
            AccountUi(
                controller = accountController,
                ring =
                    object : PubkyRing {
                        override fun isInstalled() = false

                        override fun open(link: String) = false
                    },
                health = health,
            )

        val writesCore =
            object : PubkyWrites {
                override suspend fun tag(
                    place: String,
                    label: String,
                ) = CachedTag("/pub/social/v1/tags/t.json", normalizeOsm(place), label, 5_000L)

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
                ) = ListScan(
                    lists = emptyList(),
                    otherPostIds = emptyList(),
                    posts = if (!private) seededPosts else emptyList(),
                )

                override suspend fun save(place: String): CachedBookmark {
                    val normalized = normalizeOsm(place)
                    savedPlaces += normalized
                    return CachedBookmark("/pub/social/v1/bookmarks/new", normalized, 5_000L)
                }

                override suspend fun unsave(place: String) = Unit

                override fun normalize(place: String): String = normalizeOsm(place)
            }
        val files =
            object : OutboxFiles {
                override fun write(bytes: ByteArray): String = ""

                override fun read(path: String): ByteArray? = null

                override fun delete(path: String) = Unit

                override fun deleteAllBut(keep: Set<String>) = Unit
            }
        val writeController =
            WriteController(
                writes = { writesCore },
                store = writeStore,
                phone = phoneStore,
                files = files,
                account = accountController.state,
                updateAccount = {},
                refreshAccount = {},
                settings = { AppSettings() },
                scope = scope,
                io = Dispatchers.Main.immediate,
                now = { 5_000L },
                webPages = webPages,
            )

        val emptySearch =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "https://photon.test")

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

        val mapLinks =
            object : MapLinks {
                override fun read(text: String): OpenedLink? =
                    OpenedLink(
                        sourceUri = text,
                        provider = LinkProvider.OpenStreetMap,
                        name = null,
                        point = GeoPoint(47.3722, 8.5446),
                        pointIsView = false,
                        osm = null,
                        zoom = null,
                        query = null,
                        fromPinakes = false,
                    )

                override suspend fun open(
                    text: String,
                    pinakesServers: List<String>,
                ): OpenedLink? {
                    openedLinkTexts += text
                    return OpenedLink(
                        sourceUri = text,
                        provider = LinkProvider.OpenStreetMap,
                        name = "Opened $text",
                        point = GeoPoint(47.3722, 8.5446),
                        pointIsView = false,
                        osm = null,
                        zoom = null,
                        query = null,
                        fromPinakes = false,
                    )
                }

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
        val appLinks =
            AppLinks(
                mapLinks = mapLinks,
                linkedPlaces = linkedPlaces,
                incoming = emptyFlow(),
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
            accountController = accountController,
            accountUi = accountUi,
            links = appLinks,
            linkedPlaces = linkedPlaces,
            openedLinkTexts = openedLinkTexts,
            search = search,
            writes = WriteUi(writeController, null),
            savedPlaces = savedPlaces,
        )
    }

    @Composable
    private fun Harness(
        deps: AppDeps,
        searchOverride: SearchServices? = null,
        onMapUi: (AppMapScreenUi) -> Unit,
    ) {
        val settings by deps.settings.settings.collectAsState()
        PubkyMapsTheme {
            AppNavigation(
                appInfo = AppInfo("0.4.0", 1),
                settings = settings ?: AppSettings(),
                settingsRepository = deps.settings,
                loadLicences = { "[]" },
                updates = null,
                updatesState = null,
                account = deps.accountUi,
                links = deps.links,
                search = searchOverride ?: deps.search,
                places = null,
                writes = deps.writes,
                offline = null,
                regions = null,
                onMapDrawn = {},
                lastMapView = null,
                lastRoute = null,
                tracks = null,
                onMapRenderStats = null,
                mapContent = { ui ->
                    onMapUi(ui)
                    androidx.compose.material3.Text("Test map")
                },
            )
        }
    }

    private fun showBookmarksOnMap(ui: () -> AppMapScreenUi?) {
        compose.runOnUiThread { ui()?.writes?.onOpenSaved?.invoke() }
        compose.waitForIdle()
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Show on map").performClick()
        compose.waitForIdle()
        assertTrue(ui()?.writes?.collectionMap?.isActive == true)
    }

    @Test
    fun youBookmarksOpenPointPlaceAndNormalizedPlaceClearingCollectionMapAndSearch() {
        val deps = testAppDeps(signedIn = true, seedAccount = true)
        var latestUi: AppMapScreenUi? = null
        compose.setContent { Harness(deps) { latestUi = it } }
        compose.waitForIdle()

        showBookmarksOnMap { latestUi }
        compose.runOnUiThread {
            deps.search.controller.startEditing()
            latestUi?.onOpenYou?.invoke()
        }
        compose.waitForIdle()

        // Tapping a phone point-saved place opens its Coordinates page directly without calling mapLinks.open.
        compose.onNodeWithText("Home").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Test map").assertIsDisplayed()
        assertFalse(latestUi?.writes?.collectionMap?.isActive == true)
        assertEquals(SearchMode.Idle, deps.search.controller.state.value.mode)
        val shownHome = deps.linkedPlaces.state.value.place
        assertNotNull(shownHome)
        assertEquals("geo:47.37031,8.55601", shownHome?.uri)
        assertEquals(PlaceSource.Coordinates, shownHome?.source)
        assertTrue(deps.openedLinkTexts.isEmpty())

        // Tapping a homeserver bookmark with an unnormalized URL normalizes it via accountRowTarget and opens it.
        showBookmarksOnMap { latestUi }
        compose.runOnUiThread { latestUi?.onOpenYou?.invoke() }
        compose.waitForIdle()
        compose.onNodeWithText("Cafe Odeon").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Test map").assertIsDisplayed()
        assertFalse(latestUi?.writes?.collectionMap?.isActive == true)
        assertEquals(listOf("https://www.openstreetmap.org/node/2405123"), deps.openedLinkTexts)
    }

    @Test
    fun myPostsRowOpensNormalizedPlaceAndClearsCollectionMap() {
        val deps = testAppDeps(signedIn = true, seedAccount = true)
        var latestUi: AppMapScreenUi? = null
        compose.setContent { Harness(deps) { latestUi = it } }
        compose.waitForIdle()

        showBookmarksOnMap { latestUi }
        compose.runOnUiThread { latestUi?.onOpenYou?.invoke() }
        compose.waitForIdle()

        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("All posts"))
        compose.onNodeWithText("All posts").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Great pastries").assertIsDisplayed()
        compose.onNodeWithText("Conditorei Schober").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Test map").assertIsDisplayed()
        assertFalse(latestUi?.writes?.collectionMap?.isActive == true)
        assertEquals(listOf("https://www.openstreetmap.org/node/270803095"), deps.openedLinkTexts)
    }

    @Test
    fun backDuringAccountEnterTransitionKeepsSignInFirstUntilResumedBackPopsAndClears() {
        val deps = testAppDeps(signedIn = false, seedAccount = false)
        var latestUi: AppMapScreenUi? = null
        compose.setContent { Harness(deps) { latestUi = it } }
        compose.waitForIdle()
        assertNotNull(latestUi)

        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            deps.writes.controller.signInFirst(
                WriteTarget("https://www.openstreetmap.org/node/270803095", "Conditorei Schober"),
                WriteIntent.Save,
            )
        }
        // Advance frame by frame until AccountDestination composes in its enter transition (STARTED, not RESUMED).
        var entered = false
        for (step in 0 until 10) {
            compose.mainClock.advanceTimeBy(16)
            if (compose.onAllNodesWithText("Sign in to bookmark this place.").fetchSemanticsNodes().isNotEmpty()) {
                entered = true
                break
            }
        }
        assertTrue("AccountDestination did not enter within 160 ms", entered)

        // Pressing system Back while entering cannot pop (AppNavigation's back requires RESUMED), so signInFirst must stay.
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.mainClock.advanceTimeBy(16)
        assertNotNull(deps.writes.controller.signInFirst.value)

        // Once settled in RESUMED, Back pops AccountDestination and clears signInFirst.
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        compose.onNodeWithText("Sign in to bookmark this place.").assertIsDisplayed()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()

        compose.onNodeWithText("Test map").assertIsDisplayed()
        assertNull(deps.writes.controller.signInFirst.value)
        assertEquals(0, compose.onAllNodesWithText("Sign in to bookmark this place.").fetchSemanticsNodes().size)

        // The top-bar Back icon also clears signInFirst and returns to MapDestination.
        compose.runOnUiThread {
            deps.writes.controller.signInFirst(
                WriteTarget("https://www.openstreetmap.org/node/270803095", "Conditorei Schober"),
                WriteIntent.Tag,
            )
        }
        compose.waitForIdle()
        compose.onNodeWithText("Sign in to tag this place.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Test map").assertIsDisplayed()
        assertNull(deps.writes.controller.signInFirst.value)
    }

    @Test
    fun signInFirstSurvivesStateRestorationAndCompletesWriteAfterSignIn() {
        val signInGate = CompletableDeferred<SignInStep>()
        val deps =
            testAppDeps(
                signedIn = false,
                signInGate = signInGate,
                seedAccount = false,
                seedPhoneBookmarks =
                    listOf(
                        PhoneSaved(
                            place = "geo:47.37031,8.55601",
                            name = "Home",
                            savedAt = 2_000L,
                            point = GeoPoint(47.37031, 8.55601),
                        ) to true,
                    ),
            )
        var latestUi: AppMapScreenUi? = null
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Harness(deps) { latestUi = it } }
        compose.waitUntil(timeoutMillis = 5_000) {
            deps.writes.controller.own.value.saved
                .isNotEmpty()
        }
        compose.waitForIdle()
        showBookmarksOnMap { latestUi }
        val target = WriteTarget("https://www.openstreetmap.org/node/270803095", "Conditorei Schober")
        compose.runOnUiThread { deps.writes.controller.signInFirst(target, WriteIntent.Save) }
        compose.waitForIdle()
        compose.onNodeWithText("Sign in to bookmark this place.").assertIsDisplayed()

        // Recreating while away in Pubky Ring disposes and restores AccountDestination without calling leftSignIn.
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertNotNull(deps.writes.controller.signInFirst.value)
        compose.onNodeWithText("Sign in to bookmark this place.").assertIsDisplayed()

        // Completing sign-in resumes the waiting save, clears collectionMap, and returns to MapDestination.
        compose.onNodeWithText("Sign in with Pubky Ring").performClick()
        compose.waitForIdle()
        compose.runOnUiThread {
            signInGate.complete(SignInStep.SignedIn(AccountSession(FakeCore.PUBLIC_KEY, "homeserver.example"), "secret"))
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            deps.writes.controller.signInFirst.value == null &&
                compose.onAllNodesWithText("Test map").fetchSemanticsNodes().any {
                    !it.boundsInRoot.isEmpty && it.layoutInfo.isPlaced
                }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Test map").assertIsDisplayed()
        assertNull(deps.writes.controller.signInFirst.value)
        assertFalse(latestUi?.writes?.collectionMap?.isActive == true)
        assertEquals(listOf("https://www.openstreetmap.org/node/270803095"), deps.savedPlaces)
    }

    @Test
    fun savedRoutePassesPointPageOnlyForPointPlacesBookmarks() {
        val deps =
            testAppDeps(
                signedIn = false,
                seedAccount = false,
                seedPhoneBookmarks =
                    listOf(
                        PhoneSaved("geo:47.37031,8.55601", "Home", 2_000L, GeoPoint(47.37031, 8.55601)) to true,
                        PhoneSaved("geo:47.36,8.55", "Public spot", 1_000L, GeoPoint(47.36, 8.55)) to false,
                    ),
            )
        val opened = mutableListOf<Pair<String, PlaceRef?>>()
        compose.setContent {
            PubkyMapsTheme {
                SavedBookmarksRoute(
                    writes = deps.writes.controller,
                    signedIn = false,
                    refreshing = false,
                    onRefresh = {},
                    onOpen = { place, point -> opened += place to point },
                    onBack = {},
                )
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) { deps.writes.controller.own.value.saved.size == 2 }
        compose.waitForIdle()
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Home").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Public spot").performClick()
        compose.waitForIdle()

        assertEquals(2, opened.size)
        assertEquals("geo:47.37031,8.55601", opened[0].first)
        assertEquals(PlaceSource.Coordinates, opened[0].second?.source)
        assertEquals("geo:47.36,8.55", opened[1].first)
        assertNull(opened[1].second)
    }

    @Test
    fun typedPostDisabledDuringSignInPopsBackToMapDestination() {
        val signInGate = CompletableDeferred<SignInStep>()
        val deps = testAppDeps(signedIn = false, signInGate = signInGate, seedAccount = false)
        deps.settings.update { it.copy(typedPosts = true) }
        var latestUi: AppMapScreenUi? = null
        compose.setContent { Harness(deps) { latestUi = it } }
        compose.waitForIdle()
        assertNotNull(latestUi)

        val target = WriteTarget("https://www.openstreetmap.org/node/270803095", "Conditorei Schober")
        compose.runOnUiThread { deps.writes.controller.signInFirst(target, WriteIntent.TypedPost) }
        compose.waitForIdle()
        compose.onNodeWithText("Sign in to add a typed post about this place.").assertIsDisplayed()

        compose.runOnUiThread { deps.settings.update { it.copy(typedPosts = false) } }
        compose.waitForIdle()
        compose.onNodeWithText("Sign in with Pubky Ring").performClick()
        compose.waitForIdle()
        compose.runOnUiThread {
            signInGate.complete(SignInStep.SignedIn(AccountSession(FakeCore.PUBLIC_KEY, "homeserver.example"), "secret"))
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            deps.writes.controller.signInFirst.value == null &&
                compose.onAllNodesWithText("Test map").fetchSemanticsNodes().any {
                    !it.boundsInRoot.isEmpty && it.layoutInfo.isPlaced
                }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Test map").assertIsDisplayed()
        assertNull(deps.writes.controller.signInFirst.value)
    }

    @Test
    fun changingVehicleFuelUpdatesOpenSearchActiveFuelGrade() {
        val deps = testAppDeps(signedIn = false, seedAccount = false)
        deps.settings.update { it.copy(vehicle = VehicleProfile(fuelOrPlug = "fuel:diesel")) }
        val area = SearchArea(GeoPoint(48.8566, 2.3522), zoom = 14.0, halfDiagonalMeters = 2_000.0, view = GeoBox(2.32, 48.84, 2.39, 48.88))
        val frMeta =
            FuelCountryMeta(
                country = "fr",
                sourceName = "Prix des carburants",
                sourceUrl = "https://www.prix-carburants.gouv.fr/",
                rhythmHours = 24,
                priceRhythmHours = 168,
                fetchedAt = 1_800_000_000L,
                file = "fr.json.gz",
            )
        val feedStation =
            FuelStation(
                id = "st-1",
                country = "fr",
                lat = 48.8566,
                lon = 2.3522,
                brand = "Total",
                prices =
                    listOf(
                        FuelPriceEntry(FuelGrade.Diesel, 1.679),
                        FuelPriceEntry(FuelGrade.Petrol95, 1.829),
                    ),
            )
        val osmPlace =
            OfflinePlace(
                name = "Total",
                osm = OsmId(OsmType.Node, 501),
                key = "amenity",
                value = "fuel",
                category = "Petrol station",
                point = GeoPoint(48.8566, 2.3522),
                facts = mapOf("amenity" to "fuel"),
            )
        val searchImpl =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ) = SourceAnswer.Answered(emptyList<PhotonPlace>(), "https://photon.test")

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ) = SourceAnswer.Answered(PinakesAnswer(emptyList()), "https://pinakes.test")

                override suspend fun overpassCategory(
                    category: SearchCategory,
                    area: SearchArea,
                ) = SourceAnswer.Answered(listOf(osmPlace), "https://ovp.test")
            }
        val fuelLookup =
            object : FuelPriceLookup {
                override suspend fun countriesForArea(area: SearchArea) = listOf("fr")

                override suspend fun countriesForPoints(points: List<GeoPoint>) = listOf("fr")

                override suspend fun loadCountries(countries: List<String>) =
                    FuelCountriesAnswer(mapOf("fr" to LoadedFuelCountry(frMeta, listOf(feedStation))))

                override suspend fun lookupForPlace(place: PlaceRef): FuelStationPrices? = null
            }
        val recents = InMemoryRecentSearchStore()
        val fuelSearch =
            SearchController(
                search = searchImpl,
                recents = recents,
                scope = scope,
                preferredFuel = {
                    deps.settings.settings.value
                        ?.vehicle
                        ?.fuelKey()
                },
                fuelPrices = fuelLookup,
                io = Dispatchers.Unconfined,
            )
        compose.setContent { Harness(deps, searchOverride = SearchServices(fuelSearch, recents)) {} }
        compose.waitForIdle()

        compose.runOnUiThread { fuelSearch.searchKind(SearchGridKind("Petrol stations"), area) }
        compose.waitUntil(5_000) { fuelSearch.state.value.activeFuelGrade == FuelGrade.Diesel }

        compose.runOnUiThread { deps.settings.update { it.copy(vehicle = VehicleProfile(fuelOrPlug = "fuel:octane_95")) } }
        compose.waitUntil(5_000) { fuelSearch.state.value.activeFuelGrade == FuelGrade.Petrol95 }
    }

    @Test
    fun signingInAgainFromExperimentalOpensAccountPageWhenNewSignInCannotStart() {
        val deps =
            testAppDeps(
                signedIn = true,
                startSignInFailure = CoreFailure.Other("core down"),
                seedAccount = true,
            )
        deps.settings.update { it.copy(typedPosts = true) }
        var latestUi: AppMapScreenUi? = null
        compose.setContent { Harness(deps) { latestUi = it } }
        compose.waitForIdle()
        assertNotNull(latestUi)

        compose.runOnUiThread { latestUi?.writes?.onSignInAgainForTypedPosts?.invoke() }
        compose.waitForIdle()

        compose.onNodeWithText("Sign in again").assertIsDisplayed().performClick()
        compose.waitForIdle()

        compose.onNodeWithText("The sign-in could not start: core down").assertIsDisplayed()
        compose.onNodeWithText("Sign in with Pubky Ring").assertIsDisplayed()
    }
}
