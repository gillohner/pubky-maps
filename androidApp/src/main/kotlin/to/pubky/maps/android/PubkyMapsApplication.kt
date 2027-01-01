package to.pubky.maps.android

import android.app.Application
import android.content.ComponentCallbacks2
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import to.pubky.maps.BuildConfig
import to.pubky.maps.account.AccountController
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUi
import to.pubky.maps.account.EncryptedFileSecretStore
import to.pubky.maps.account.SharedCore
import to.pubky.maps.account.androidWebPagePlaces
import to.pubky.maps.account.coreServersForTheRun
import to.pubky.maps.account.createPubkyMapsCore
import to.pubky.maps.account.passportOrigin
import to.pubky.maps.android.crypto.Ed25519Verifier
import to.pubky.maps.android.tracks.AndroidTrackReader
import to.pubky.maps.android.update.startUpdater
import to.pubky.maps.cache.SqlNotPlacePages
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.InMemoryServerConfigRepository
import to.pubky.maps.config.RUN_SETTINGS_WAIT
import to.pubky.maps.config.ServerConfigRepository
import to.pubky.maps.config.Service
import to.pubky.maps.config.SettingsRepository
import to.pubky.maps.config.androidSettingsRepository
import to.pubky.maps.config.registerBundledAssetStreams
import to.pubky.maps.config.registerBundledAssets
import to.pubky.maps.fuel.FuelPriceRepository
import to.pubky.maps.fuel.androidFuelPriceRepository
import to.pubky.maps.links.CoreMapLinks
import to.pubky.maps.links.LinkedPlaces
import to.pubky.maps.links.MapLinks
import to.pubky.maps.map.LastMapViewStore
import to.pubky.maps.map.androidLastMapViewStore
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.net.PhoneConnection
import to.pubky.maps.offline.OfflineMaps
import to.pubky.maps.offline.SqlOfflineDetails
import to.pubky.maps.offline.SqlOfflinePlaceIndex
import to.pubky.maps.offline.SqlOfflinePubkyStore
import to.pubky.maps.offline.androidOfflineMaps
import to.pubky.maps.offline.androidOfflinePlacesDriver
import to.pubky.maps.offline.androidOfflinePubkyStore
import to.pubky.maps.offline.configureMapRuntime
import to.pubky.maps.offline.regions.AllLocalMapFiles
import to.pubky.maps.offline.regions.OfflineSources
import to.pubky.maps.offline.regions.Regions
import to.pubky.maps.offline.regions.androidRegionOverture
import to.pubky.maps.offline.regions.androidRegionSearch
import to.pubky.maps.offline.regions.androidRegions
import to.pubky.maps.offline.startMapRuntime
import to.pubky.maps.offline.startOfflinePlaceDetails
import to.pubky.maps.offline.startOfflinePlaceIndexer
import to.pubky.maps.offline.startOfflinePubkyPlaces
import to.pubky.maps.osm.NoteController
import to.pubky.maps.osm.OsmAccountController
import to.pubky.maps.osm.OsmAccountState
import to.pubky.maps.osm.OsmAccountUi
import to.pubky.maps.osm.OsmEditController
import to.pubky.maps.osm.osmAuthClient
import to.pubky.maps.place.ChargerStatusRepository
import to.pubky.maps.place.PlaceServices
import to.pubky.maps.place.PlaceTimeZones
import to.pubky.maps.place.TypedPostsInputs
import to.pubky.maps.place.androidChargerStatusRepository
import to.pubky.maps.place.androidPlaceServices
import to.pubky.maps.routes.SavedRoutesController
import to.pubky.maps.routes.androidSavedRoutesStore
import to.pubky.maps.routes.writeControllerPrivateRoutesBridge
import to.pubky.maps.routing.EmissionZoneStore
import to.pubky.maps.routing.LastRouteStore
import to.pubky.maps.routing.androidLastRouteStore
import to.pubky.maps.search.PinakesCardShapes
import to.pubky.maps.search.PubkyStaySpots
import to.pubky.maps.search.SearchServices
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.androidSearchServices
import to.pubky.maps.search.openingHours
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import to.pubky.maps.tracks.TrackFiles
import to.pubky.maps.tracks.androidKeptTrackStore
import to.pubky.maps.update.UpdateController
import to.pubky.maps.update.decodePublicKey
import to.pubky.maps.write.WriteController
import to.pubky.maps.write.androidWriteController

/** Holds what lives as long as the process, so it survives Activity recreation. */
class PubkyMapsApplication : Application() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainScope = CoroutineScope(scope.coroutineContext + Dispatchers.Main.immediate)

    /** The one settings store of the process (DataStore allows one per file). */
    val settingsRepository: SettingsRepository by lazy { androidSettingsRepository(this, scope) }

    /** Where the user left the map; read with the settings when the first screen asks for them. */
    val lastMapView: LastMapViewStore by lazy { androidLastMapViewStore(this, scope) }

    /** The last planned route with its stops, kept across restarts. */
    val lastRoute: LastRouteStore by lazy { androidLastRouteStore(this, scope) }

    /** Incoming map links, GPX files, and notification taps kept across MainActivity recreation. */
    internal val pendingActivityIntents = PendingActivityIntents()

    /** The update feeds of this build; not user settings. */
    private val serverConfigRepository: ServerConfigRepository = InMemoryServerConfigRepository()

    /** Which parts of the app are missing because every server of their list failed. */
    val serviceHealth = ServiceHealth()

    /**
     * The places of the offline maps, which search answers from when Photon cannot be reached, and
     * which name the district and town of a place page with no address.
     */
    private val offlinePlaces: SqlOfflinePlaceIndex by lazy { SqlOfflinePlaceIndex(offlinePlacesDriver) }

    /**
     * The OSM details (opening hours, phone, ...) of the offline maps' places, for pages whose card has
     * no OSM details, and the opening hours of search's results.
     */
    private val offlineDetails: SqlOfflineDetails by lazy { SqlOfflineDetails(offlinePlacesDriver) }

    private val offlinePlacesDriver by lazy { androidOfflinePlacesDriver(this) }

    /**
     * What the phone holds to search and to show place pages without a connection: the search files
     * of the downloaded regions together with the offline areas' places and details.
     */
    private val offlineSources: OfflineSources by lazy {
        OfflineSources(
            regions = androidRegionSearch(regions.downloads, scope, log = BuildConfig.DEBUG),
            areas = offlinePlaces,
            areaDetails = offlineDetails,
            areaLocalities = offlinePlaces,
            areaWheelchair = offlineDetails,
            areaBitcoin = offlineDetails,
            areaVegan = offlineDetails,
            areaMotorhome = offlineDetails,
            overture = androidRegionOverture(regions.downloads, scope, log = BuildConfig.DEBUG),
            hiddenOverture = { if (::writes.isInitialized) writes.hiddenOverture.value else emptySet() },
        )
    }

    /**
     * The Pinakes servers of the list that send cards in a shape the app cannot read, which search,
     * place pages and links leave out; search asks the list's servers once it starts.
     */
    private val pinakesShapes = PinakesCardShapes()

    /** Shared Overpass cooldown/backoff across layers, category search and offline area details. */
    private val overpassFallback =
        ServerFallback(
            backOffOnFailure = true,
            hasNetwork = { PhoneConnection.connected(this).value },
        )

    /** The fuel-price servers' pauses after errors, cleared like Overpass's when the connection returns. */
    private val fuelPriceFallback =
        ServerFallback(
            backOffOnFailure = true,
            hasNetwork = { PhoneConnection.connected(this).value },
        )

    /** Official European fuel-price repository shared across search, along-route search, and place pages. */
    private val fuelPrices: FuelPriceRepository by lazy {
        androidFuelPriceRepository(
            context = this,
            appVersion = BuildConfig.VERSION_NAME,
            settings = settingsRepository.settings,
            offline = offlineSources,
            overpassFallback = overpassFallback,
            fuelPriceFallback = fuelPriceFallback,
            hasNetwork = { PhoneConnection.connected(this).value },
        )
    }

    /** Shared live EV charger availability repository (NDW Netherlands), cached in noBackupFilesDir. */
    private val chargerStatusLazy =
        lazy {
            androidChargerStatusRepository(
                context = this,
                appVersion = BuildConfig.VERSION_NAME,
                scope = scope,
                settings = settingsRepository.settings,
                offline = offlineSources,
                overpassFallback = overpassFallback,
                hasNetwork = { PhoneConnection.connected(this).value },
            )
        }
    private val chargerStatusRepository: ChargerStatusRepository by chargerStatusLazy

    /**
     * Search and the recent searches, kept while the process lives (rotation keeps the results).
     * Pinakes ranks what the signed-in user's follows referenced higher.
     */
    val search: SearchServices by lazy {
        androidSearchServices(
            context = this,
            scope = scope,
            settings = settingsRepository.settings,
            appVersion = BuildConfig.VERSION_NAME,
            viewer = { signedInKey() },
            health = serviceHealth,
            offline = offlineSources,
            hours = offlineSources.openingHours(),
            pinakesShapes = pinakesShapes,
            overpassFallback = overpassFallback,
            fuelPrices = fuelPrices,
            chargerStatus = chargerStatusRepository,
            // Read at the first Overnight search, when the place services are made anyway.
            staySpots = PubkyStaySpots { places.data },
        )
    }

    /** The Pubky places of the offline maps, which the map shows when Pinakes cannot be reached. */
    private val offlinePubky: SqlOfflinePubkyStore by lazy { androidOfflinePubkyStore(this) }

    /** Place pages and the map's Pubky places layer, with the place cache in the no-backup folder. */
    private val placesLazy =
        lazy {
            androidPlaceServices(
                context = this,
                scope = scope,
                settings = settingsRepository,
                appVersion = BuildConfig.VERSION_NAME,
                viewer = { signedInKey() },
                health = serviceHealth,
                offline = offlinePubky,
                localities = offlineSources,
                details = offlineSources,
                // The account is made in onCreate; its state is followed from the first collection on.
                typed =
                    TypedPostsInputs(
                        core::get,
                        flow { emitAll(account.controller.state) },
                        flow { emitAll(writes.own.map { it.sentTypedPostDeletes }.distinctUntilChanged()) },
                    ),
                localMapFiles = { regions.mapFiles },
                readablePinakes = pinakesShapes::readable,
                pinakesLimits = pinakesShapes::limitsOf,
                pinakesResolves = pinakesShapes::resolvesOf,
                wheelchairOffline = offlineSources,
                bitcoinOffline = offlineSources,
                veganOffline = offlineSources,
                motorhomeOffline = offlineSources,
                core = core::get,
                findOverturePlace = offlineSources::overturePlace,
                tileUrlRewrite = benchmarkSatelliteRewrite(this),
                osmAuth = { osmAccount.controller.currentAuth() },
                onOsmUnauthorized = { token -> osmAccount.controller.onTokenRejected(token) },
                overpassFallback = overpassFallback,
                fuelPrices = fuelPrices,
                chargerStatus = chargerStatusRepository,
            )
        }

    val places: PlaceServices by placesLazy

    /** Active [DirectionsController] without initializing [placesLazy] during a cold restore. */
    internal val activeDirectionsOrNull
        get() = if (placesLazy.isInitialized()) placesLazy.value.directions else null

    /** Whether an activity is visible; registered first in [onCreate], before any activity starts. */
    private lateinit var appForeground: AppForeground

    private val guidanceRuntimeLazy =
        lazy {
            AndroidGuidanceRuntime(
                application = this,
                directions = checkNotNull(places.directions),
                settings = settingsRepository,
                mainScope = mainScope,
                ioScope = scope,
                isAppForeground = appForeground.inForeground,
            ).also { it.start() }
        }

    /** Keeps guidance location updates, voice prompts, and ongoing notification alive off screen. */
    val guidanceRuntime: AndroidGuidanceRuntime by guidanceRuntimeLazy

    /** Active [AndroidGuidanceRuntime] without initializing [placesLazy] during a cold restore. */
    internal val activeGuidanceRuntimeOrNull
        get() = if (guidanceRuntimeLazy.isInitialized()) guidanceRuntimeLazy.value else null

    /** Launches [LockedGuidanceActivity] when the screen sleeps during active pre-arrival guidance on the map. */
    val lockScreenGuidance: AndroidLockScreenGuidance by lazy {
        AndroidLockScreenGuidance(
            application = this,
            directions = { activeDirectionsOrNull },
            settings = { settingsRepository.settings.value },
            serviceRunning = { activeGuidanceRuntimeOrNull?.speechOwned?.value == true },
        )
    }

    private fun signedInKey(): String? =
        if (::account.isInitialized) (account.controller.state.value as? AccountState.SignedIn)?.user?.publicKey else null

    /** The in-app updater; null in builds an app store updates and in local builds. */
    var updates: UpdateController? = null
        private set

    /**
     * The one Rust core, with the Pkarr relays and sign-in relays of the user's server lists (a change
     * applies from the next start; while the settings file cannot be opened, the built-in lists after
     * [RUN_SETTINGS_WAIT]). Built off the main thread by whoever needs it first.
     */
    private val core = SharedCore { createPubkyMapsCore(settingsRepository.coreServersForTheRun()) }

    private val linkOfflineMode: () -> Boolean = {
        settingsRepository.storedState.value?.offlineMode
            ?: settingsRepository.settings.value?.offlineMode
            ?: OfflineMode.on
    }

    /** Map links, read and built by the core. */
    val mapLinks: MapLinks = CoreMapLinks(core::get, linkOfflineMode)

    /** The place a link from another app opened; kept for the whole process like the map's other state. */
    val linkedPlaces =
        LinkedPlaces(
            mapLinks,
            mainScope,
            onPinakesReachable = { reachable ->
                if (reachable) serviceHealth.recovered(ServicePart.Pinakes) else serviceHealth.failed(ServicePart.Pinakes)
            },
            offlineMode = linkOfflineMode,
            connected = { hasInternetCapability(getSystemService(ConnectivityManager::class.java)) },
            readablePinakes = pinakesShapes::readable,
            io = Dispatchers.IO,
        )

    /**
     * The track of a GPX file another app sent; kept for the whole process like the map's other state,
     * and on the phone until it is closed, so the first use in a run shows it again.
     */
    val tracks: TrackFiles by lazy {
        // Lazy: the content resolver is there only once the application is attached.
        TrackFiles(
            AndroidTrackReader(contentResolver),
            mainScope,
            kept = androidKeptTrackStore(this),
        ).also { it.showKept() }
    }

    /** Routes and GPX tracks kept on this phone and privately on the user's homeserver. */
    val savedRoutes: SavedRoutesController by lazy {
        SavedRoutesController(
            store = androidSavedRoutesStore(this),
            scope = mainScope,
            privateRoutes =
                writeControllerPrivateRoutesBridge(
                    writes = { writes },
                    accountState = { account.controller.state.value },
                    settings = { settingsRepository.settings.value ?: AppSettings() },
                ),
        ).also { it.load() }
    }

    lateinit var account: AccountUi
        private set

    /** Optional OpenStreetMap OAuth 2 sign-in for map notes (and later OSM updates). */
    lateinit var osmAccount: OsmAccountUi
        private set

    private val secrets: EncryptedFileSecretStore by lazy { androidSecretStore(this) }

    /** Set once [offlineMaps] exists; MapLibre's threads read it for every request. */
    @Volatile
    private var offlineStarted: OfflineMaps? = null

    /**
     * The offline maps; made by the first screen that needs them, as MapLibre starts with the map.
     * Their places are read into [offlinePlaces] as areas become ready, the Pubky places of their
     * areas are kept in [offlinePubky] and the OSM details of their places in [offlineDetails].
     */
    val offlineMaps: OfflineMaps by lazy {
        androidOfflineMaps(this, mainScope).also {
            offlineStarted = it
            startOfflinePubkyPlaces(this, scope, it, places.data, offlinePubky)
            startOfflinePlaceIndexer(this, scope, it, offlinePlaces)
            startOfflinePlaceDetails(
                this,
                scope,
                it,
                settingsRepository.settings,
                BuildConfig.VERSION_NAME,
                offlineDetails,
                overpassFallback = overpassFallback,
            )
        }
    }

    /**
     * The regions to download for use without a connection. Their list is taken only when signed with
     * one of the build's keys (the release key; dev and debug builds also the dev key).
     */
    val regions: Regions by lazy {
        androidRegions(
            context = this,
            scope = scope,
            settings = settingsRepository,
            appVersion = BuildConfig.VERSION_NAME,
            trustedKeys = { BuildConfig.REGIONS_PUBLIC_KEYS.split(',').map(::decodePublicKey) + regionsTestKeys(this) },
            verifier = Ed25519Verifier,
            allowLocalHttp = BuildConfig.DEBUG,
            health = serviceHealth,
        )
    }

    /** Makes MapLibre's runtime in the background; MainActivity calls it as it is created. */
    fun prepareMapRuntime() = startMapRuntime(scope)

    /** The user's writes about places (tags, posts, photos, lists, saved places) and their outbox. */
    lateinit var writes: WriteController
        private set

    /**
     * Whether writes or notes to OpenStreetMap wait for a connection, for the outbox job; null until
     * both were read from the phone.
     */
    val outboxWaiting: StateFlow<Boolean?> by lazy {
        combine(
            writes.waiting,
            places.notes?.waiting ?: MutableStateFlow(false),
            places.osmEdits?.waiting ?: MutableStateFlow(false),
            ::anyWaiting,
        ).stateIn(scope, SharingStarted.Eagerly, null)
    }

    /** Asks the account, the outbox, the notes, and pending OSM edits to try now. */
    fun sendWaitingNow() = sendWaitingNow(account.controller, writes, places.notes, places.osmEdits)

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN && chargerStatusLazy.isInitialized()) {
            chargerStatusLazy.value.trimMemory()
        }
    }

    override fun onCreate() {
        super.onCreate()
        appForeground = AppForeground(this)
        registerBundledAssets { path -> assets.open(path).use { it.readBytes() } }
        registerBundledAssetStreams { path -> assets.open(path) }
        scope.launch { PlaceTimeZones.ensureLoaded() }
        scope.launch { EmissionZoneStore.ensureLoaded() }
        configureMapRuntime(
            this,
            BuildConfig.VERSION_NAME,
            scope,
            downloading = { offlineStarted?.downloading == true },
            fetchedNewData = { offlineStarted?.fetchedNewData() },
            keepsCopy = { offlineStarted?.hasStyle(it) == true },
            // The regions' style and tiles, and in debug builds the region-pack test's folder.
            local = AllLocalMapFiles(listOfNotNull(regionPackProbe(this), regions.mapFiles)),
            rewriteUrl = benchmarkSatelliteRewrite(this),
        )
        // Offline mode follows the user's setting for the whole process, from the moment it is read.
        mainScope.launch { collectSettingsForProcess(settingsRepository.stored, linkedPlaces) }
        updates = startUpdater(this, serverConfigRepository)
        // Restores a stored session in the background; the map never waits for it.
        // Bookmarked web pages and those in collections are checked on Pinakes through the place
        // services' client and server list, one set of answers for both, kept with the account cache.
        val cacheDriver = accountCacheDriver(this)
        val webPages = androidWebPagePlaces(SqlNotPlacePages(cacheDriver)) { places.data }
        account =
            startAccount(
                context = this,
                scope = scope,
                health = serviceHealth,
                core = core,
                driver = cacheDriver,
                webPages = webPages,
                // Not read yet: off, so the sign-in asks for what it asked for before typed posts.
                typedPosts = { settingsRepository.settings.value?.typedPosts == true },
                // Read at each tap; settings are read long before anyone reaches the Account page.
                passportOrigin = { passportOrigin(settingsRepository.settings.value) },
                secrets = secrets,
            )
        val osmController =
            OsmAccountController(
                authClient = osmAuthClient(BuildConfig.VERSION_NAME),
                secrets = secrets,
                scope = scope,
                io = Dispatchers.IO,
            ).also { it.start() }
        scope.launch {
            osmController.state.collect { state ->
                if (state is OsmAccountState.SignedIn && !state.signingOut) {
                    places.notes?.onSignedIn()
                    places.osmEdits?.onSignedIn()
                }
            }
        }
        osmAccount =
            OsmAccountUi(
                controller = osmController,
                activeServer = { (settingsRepository.settings.value ?: AppSettings()).servers[Service.OsmApi].first() },
            )
        writes =
            androidWriteController(
                context = this,
                scope = mainScope,
                account = account.controller,
                accountDriver = cacheDriver,
                core = core,
                settings = settingsRepository,
                webPages = webPages,
                // A web page's card is read once for its check and its name ([PinakesWebPagePlaces.card]).
                cards = webPages,
                pinakesShapes = pinakesShapes,
            )
        // Re-sync cached and homeserver private routes once DataStore reads or toggles Experimental.
        scope.launch {
            settingsRepository.stored
                .map { it.typedPosts }
                .distinctUntilChanged()
                .collect { writes.setTypedPostsEnabled(it) }
        }
        // With the app closed too: a job Android runs when the phone has a network starts the process.
        followOutbox(this, outboxWaiting, scope)
        // Region downloads that waited (the app was closed, the phone restarted) go on, and a job
        // starts the process for them when the phone has the network they need.
        regions.start()
        followRegionDownloads(this, regions.downloads.state, scope)
        // Writes and notes that wait for a connection are sent as soon as the phone has one: the
        // homeserver is tried again first (writes wait for it), then the outbox, and the notes;
        // transient Overpass and fuel-price error cooldowns from the outage clear at the same time.
        getSystemService(ConnectivityManager::class.java)?.let {
            registerNetworkReturns(it) {
                onNetworkReturn(
                    scope = mainScope,
                    account = account.controller,
                    writes = writes,
                    notes = places.notes,
                    osmEdits = places.osmEdits,
                    errorCooldowns = listOf(overpassFallback, fuelPriceFallback),
                    linkedPlaces = linkedPlaces,
                    pinakesServers = {
                        (settingsRepository.storedState.value ?: settingsRepository.settings.value)
                            ?.servers
                            ?.get(Service.Pinakes)
                            ?.map { entry -> entry.url }
                    },
                )
            }
        }
    }
}

/** Asks [account], [writes] and [notes] to try again when the phone has a network again. */
internal fun sendWaitingNow(
    account: AccountController,
    writes: WriteController,
    notes: NoteController?,
    osmEdits: OsmEditController? = null,
) {
    account.onNetworkAvailable()
    writes.flush()
    notes?.flush()
    osmEdits?.flush()
}

/** Whether the active default network currently advertises [NetworkCapabilities.NET_CAPABILITY_INTERNET]. */
internal fun hasInternetCapability(connectivity: ConnectivityManager?): Boolean {
    if (connectivity == null) return true
    val active = connectivity.activeNetwork ?: return false
    return connectivity.getNetworkCapabilities(active)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
}

/**
 * Applies [OfflineMode] from [stored] for the whole process and asks any still-open unfollowed
 * short map link once more when Offline mode is switched off.
 */
internal suspend fun collectSettingsForProcess(
    stored: Flow<AppSettings>,
    linkedPlaces: LinkedPlaces,
    onOfflineMode: (Boolean) -> Unit = OfflineMode::set,
) {
    var wasOfflineMode: Boolean? = null
    stored.collect { settings ->
        onOfflineMode(settings.offlineMode)
        if (wasOfflineMode == true && !settings.offlineMode) {
            linkedPlaces.retryUnfollowed(settings.servers[Service.Pinakes].map { it.url })
        }
        wasOfflineMode = settings.offlineMode
    }
}

/**
 * Flushes queued writes/notes/edits, clears the transient error cooldowns of [errorCooldowns] (Overpass,
 * fuel prices; a `429 Retry-After` stays), and retries any
 * still-open unfollowed short map link when a network becomes available or validated.
 */
internal fun onNetworkReturn(
    scope: CoroutineScope,
    account: AccountController,
    writes: WriteController,
    notes: NoteController?,
    osmEdits: OsmEditController?,
    errorCooldowns: List<ServerFallback>,
    linkedPlaces: LinkedPlaces,
    pinakesServers: () -> List<String>?,
) {
    sendWaitingNow(account, writes, notes, osmEdits)
    scope.launch {
        errorCooldowns.forEach { it.clearErrorCooldowns() }
        linkedPlaces.retryUnfollowed(pinakesServers())
    }
}
