package to.pubky.maps

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import coil3.compose.setSingletonImageLoaderFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import to.pubky.maps.account.AccountRoute
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUi
import to.pubky.maps.account.SignInAgain
import to.pubky.maps.account.accountRowTarget
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DataKind
import to.pubky.maps.config.DistanceChoice
import to.pubky.maps.config.LookUpSite
import to.pubky.maps.config.Service
import to.pubky.maps.config.SettingsRepository
import to.pubky.maps.config.StorageChoice
import to.pubky.maps.config.ThemeChoice
import to.pubky.maps.config.detailsOn
import to.pubky.maps.config.rememberPhoneDistanceUnit
import to.pubky.maps.config.rememberPhoneTemperatureUnit
import to.pubky.maps.config.withDetail
import to.pubky.maps.links.AppLinks
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkTarget
import to.pubky.maps.links.LinkedPlaceState
import to.pubky.maps.links.LinkedPlaces
import to.pubky.maps.links.MapLinks
import to.pubky.maps.links.OpenIn
import to.pubky.maps.map.BookmarksMapRequest
import to.pubky.maps.map.CollectionMapConfig
import to.pubky.maps.map.LastMapViewStore
import to.pubky.maps.map.MapLayerConfig
import to.pubky.maps.map.MapLinkConfig
import to.pubky.maps.map.MapMissingServices
import to.pubky.maps.map.MapRegionConfig
import to.pubky.maps.map.MapRenderStats
import to.pubky.maps.map.MapRoute
import to.pubky.maps.map.MapTrackConfig
import to.pubky.maps.map.MapUpdateConfig
import to.pubky.maps.map.MapWriteConfig
import to.pubky.maps.map.RouteEndChoice
import to.pubky.maps.map.RouteEndChoiceSaver
import to.pubky.maps.map.StartView
import to.pubky.maps.map.StreetMinimap
import to.pubky.maps.net.appImageLoader
import to.pubky.maps.offline.OfflineMaps
import to.pubky.maps.offline.OfflineMapsScreen
import to.pubky.maps.offline.RegionPageScreen
import to.pubky.maps.offline.offlineMapsSummary
import to.pubky.maps.offline.regions.RegionActions
import to.pubky.maps.offline.regions.Regions
import to.pubky.maps.offline.regions.RegionsUi
import to.pubky.maps.osm.NoteRoute
import to.pubky.maps.osm.NoteTarget
import to.pubky.maps.osm.NotesWaitingRoute
import to.pubky.maps.osm.OsmAccountRoute
import to.pubky.maps.osm.OsmAccountState
import to.pubky.maps.osm.OsmAccountUi
import to.pubky.maps.osm.OsmAddPlaceRoute
import to.pubky.maps.osm.OsmEditRoute
import to.pubky.maps.osm.OsmEditTarget
import to.pubky.maps.osm.OsmSiteKind
import to.pubky.maps.osm.notesAndEditsWaitingSummary
import to.pubky.maps.osm.osmIdOfRouteText
import to.pubky.maps.osm.routeText
import to.pubky.maps.place.OpenInApps
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceServices
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.StreetViewRoute
import to.pubky.maps.place.StreetViewStart
import to.pubky.maps.place.start
import to.pubky.maps.routes.SavedRoutesScreen
import to.pubky.maps.routes.SavedRoutesState
import to.pubky.maps.routing.GuidanceBackground
import to.pubky.maps.routing.LastRouteStore
import to.pubky.maps.routing.LocalRouteOptions
import to.pubky.maps.routing.RouteOptions
import to.pubky.maps.routing.VoiceQueryInput
import to.pubky.maps.search.SearchServices
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.search.osmIdFromUrl
import to.pubky.maps.search.pinakesServerNotes
import to.pubky.maps.settings.AddServerScreen
import to.pubky.maps.settings.CameraRulesScreen
import to.pubky.maps.settings.EmissionsAndStickersScreen
import to.pubky.maps.settings.ExperimentalScreen
import to.pubky.maps.settings.LicencesRoute
import to.pubky.maps.settings.MushroomPickingBansScreen
import to.pubky.maps.settings.MyVehicleScreen
import to.pubky.maps.settings.OpenInAppsScreen
import to.pubky.maps.settings.ServerListScreen
import to.pubky.maps.settings.ServersScreen
import to.pubky.maps.settings.SettingsScreen
import to.pubky.maps.settings.SignInAgainDialog
import to.pubky.maps.settings.StoredOnlineScreen
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.tracks.AppTracks
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.ScreenTransitions
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.currentDistanceUnit
import to.pubky.maps.ui.rememberPhoneHighContrast
import to.pubky.maps.ui.rememberSafeLinkOpener
import to.pubky.maps.update.UpdateController
import to.pubky.maps.update.UpdateDialogHost
import to.pubky.maps.update.UpdatesUiState
import to.pubky.maps.update.readyToInstall
import to.pubky.maps.write.ListRoute
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.SavedRoute
import to.pubky.maps.write.TypedKind
import to.pubky.maps.write.TypedPostRoute
import to.pubky.maps.write.WriteController
import to.pubky.maps.write.WriteIntent
import to.pubky.maps.write.WriteTarget
import to.pubky.maps.write.WriteUi
import to.pubky.maps.write.signInReason
import to.pubky.maps.write.writesWaiting
import to.pubky.maps.you.MyPostsRoute
import to.pubky.maps.you.YouRoute

@Serializable
internal data object MapDestination

@Serializable
internal data object YouDestination

@Serializable
internal data object SettingsDestination

@Serializable
internal data object ServersDestination

@Serializable
internal data class ServerListDestination(
    val serviceKey: String,
)

@Serializable
internal data class AddServerDestination(
    val serviceKey: String,
)

@Serializable
internal data object StoredOnlineDestination

@Serializable
internal data object MushroomPickingBansDestination

@Serializable
internal data object CameraRulesDestination

@Serializable
internal data object OpenInAppsDestination

@Serializable
internal data object MyVehicleDestination

@Serializable
internal data object EmissionsAndStickersDestination

@Serializable
internal data object LicencesDestination

@Serializable
internal data object OfflineMapsDestination

/** The page of the parts of a continent or a country ([id], a region of the list). */
@Serializable
internal data class RegionPageDestination(
    val id: String,
)

@Serializable
internal data object AccountDestination

@Serializable
internal data object OsmAccountDestination

@Serializable
internal data class SavedDestination(
    val pickForRoute: Boolean = false,
    val bookmarks: Boolean = false,
    val collection: String? = null,
)

@Serializable
internal data object SavedRoutesDestination

@Serializable
internal data object MyPostsDestination

@Serializable
internal data object NotesWaitingDestination

@Serializable
internal data object ExperimentalDestination

/**
 * A write page about the place [uri] (named [name]): which page is [intent]'s name. [pointPage]: the
 * place is a point of its own ([WriteTarget.pointPage]).
 */
@Serializable
internal data class WriteDestination(
    val intent: String,
    val uri: String,
    val name: String? = null,
    val pointPage: Boolean = false,
)

private fun WriteDestination(
    intent: WriteIntent,
    target: WriteTarget,
) = WriteDestination(intent.name, target.uri, target.name, target.pointPage)

private fun parseDestinationPoint(
    lat: String?,
    lon: String?,
): GeoPoint? {
    val la = lat?.toDoubleOrNull() ?: return null
    val lo = lon?.toDoubleOrNull() ?: return null
    return geoPointOrNull(la, lo)
}

/**
 * The note page about a place at [lat], [lon] named [name], the OSM element [osm] (`Node/123`) when it
 * is one. Every argument goes as text, a type every version of the navigation library carries.
 */
@Serializable
internal data class NoteDestination(
    val lat: String,
    val lon: String,
    val name: String? = null,
    val osm: String? = null,
) {
    constructor(target: NoteTarget) :
        this(target.point.lat.toString(), target.point.lon.toString(), target.name, target.osm?.routeText)

    fun target(): NoteTarget? {
        val point = parseDestinationPoint(lat, lon) ?: return null
        return NoteTarget(point, name, osm?.let(::osmIdOfRouteText))
    }
}

/**
 * The OpenStreetMap place-correction page for [osm] (`Node/123`), named [name] at [lat], [lon].
 */
@Serializable
internal data class OsmEditDestination(
    val osm: String,
    val name: String? = null,
    val lat: String? = null,
    val lon: String? = null,
    val waitingEditId: String? = null,
    val siteKind: String? = null,
) {
    constructor(
        target: OsmEditTarget,
        waitingEditId: String? = null,
    ) : this(
        osm = target.osm.routeText,
        name = target.name,
        lat = target.point?.lat?.toString(),
        lon = target.point?.lon?.toString(),
        waitingEditId = waitingEditId,
        siteKind = target.siteKind?.name,
    )

    fun target(): OsmEditTarget? {
        val parsedOsm = osmIdOfRouteText(osm) ?: return null
        val parsedSiteKind = siteKind?.let { raw -> OsmSiteKind.entries.firstOrNull { it.name == raw } }
        return OsmEditTarget(osm = parsedOsm, name = name, point = parseDestinationPoint(lat, lon), siteKind = parsedSiteKind)
    }
}

/**
 * The OpenStreetMap missing-place page at [lat], [lon], or opened from a waiting creation [waitingEditId];
 * [overnight] when it is for a place to sleep, picked in the Overnight view.
 */
@Serializable
internal data class OsmAddPlaceDestination(
    val lat: String,
    val lon: String,
    val waitingEditId: String? = null,
    val overnight: Boolean = false,
) {
    fun point(): GeoPoint? = parseDestinationPoint(lat, lon)
}

/**
 * Street view, opened at a photo (its Panoramax id) or at the photo nearest to a point ([lat], [lon],
 * as text like [NoteDestination]'s point; [sequence] when a line of the map was tapped). The walk
 * opens before the page does; the page opens it again only when the app was closed meanwhile.
 */
@Serializable
internal data class StreetViewDestination(
    val photo: String? = null,
    val lat: String? = null,
    val lon: String? = null,
    val sequence: String? = null,
) {
    /** Where the walk opens again after the app was closed: the photo it started at, looking where its camera looked. */
    fun start(): StreetViewStart? {
        if (photo != null) return photo.takeIf { it.isNotBlank() }?.let(StreetViewStart::AtId)
        val point = parseDestinationPoint(lat, lon) ?: return null
        return StreetViewStart.Near(point, sequence)
    }

    companion object {
        fun of(start: StreetViewStart): StreetViewDestination =
            when (start) {
                is StreetViewStart.AtPhoto -> {
                    StreetViewDestination(photo = start.photo.id)
                }

                is StreetViewStart.AtId -> {
                    StreetViewDestination(photo = start.id)
                }

                is StreetViewStart.Near -> {
                    StreetViewDestination(
                        lat = start.point.lat.toString(),
                        lon = start.point.lon.toString(),
                        sequence = start.sequence,
                    )
                }
            }
    }
}

/**
 * The whole app: the map, and the settings pages on top of it. [loadLicences] returns the
 * AboutLibraries JSON of the bundled libraries. [updates] is the in-app updater, null in builds that
 * an app store updates. [account] is the Pubky account (sign-in with Pubky Ring), null where there is
 * none. [links] opens map links other apps send and shares places; null where the core is not
 * available. [search] is the place search; null where it is not available. [places] opens place
 * pages and shows the places people referenced on Pubky on the map; null where it is not available.
 * [offline] downloads areas for use without a connection; null where it is not available.
 * [lastMapView] keeps where the user left the map, so the next start opens there; null opens the
 * whole world. [tracks] shows the tracks of GPX files other apps send.
 */
@Composable
fun App(
    appInfo: AppInfo,
    settingsRepository: SettingsRepository,
    loadLicences: suspend () -> String,
    updates: UpdateController? = null,
    account: AccountUi? = null,
    links: AppLinks? = null,
    search: SearchServices? = null,
    places: PlaceServices? = null,
    writes: WriteUi? = null,
    offline: OfflineMaps? = null,
    /** The regions to download for use without a connection; null where there are none. */
    regions: Regions? = null,
    /** Called once the map has drawn its first whole view; Android reports it as the start's fully drawn time. */
    onMapDrawn: () -> Unit = {},
    lastMapView: LastMapViewStore? = null,
    lastRoute: LastRouteStore? = null,
    /** Tracks of GPX files other apps sent, shown on the map; null where there are none. */
    tracks: AppTracks? = null,
    /**
     * Called with whether the app draws dark (the user's Settings > Theme, the phone's own theme by
     * default) at the start and on each change; Android sets the system bars' icons by it.
     */
    onDarkChange: (Boolean) -> Unit = {},
    onMapRenderStats: ((MapRenderStats) -> Unit)? = null,
    voiceQueryInput: VoiceQueryInput? = null,
    osmAccount: OsmAccountUi? = null,
    guidanceBackground: GuidanceBackground? = null,
    incomingIntents: Flow<IncomingActivityIntent> = emptyFlow(),
    onMapDestinationChange: (Boolean) -> Unit = {},
) {
    val loaded by settingsRepository.settings.collectAsStateWithLifecycle()
    // Place photos and profile pictures, with the app's User-Agent like every other request;
    // review photos additionally refuse redirects to another origin. Coil keeps the first loader
    // for the process, so the clients are made once, inside it.
    setSingletonImageLoaderFactory { context -> appImageLoader(context, appInfo.versionName) }
    val updatesState = updates?.state?.collectAsStateWithLifecycle()?.value
    AppTheme(loaded, onDarkChange) {
        // The settings file is read in a few milliseconds at start-up; until then the window stays
        // blank instead of loading the default map style and switching to the user's own.
        loaded?.let { settings ->
            val update: ((AppSettings) -> AppSettings) -> Unit = remember(settingsRepository) { { settingsRepository.update(it) } }
            val navController = rememberNavController()
            CompositionLocalProvider(
                LocalRouteOptions provides
                    RouteOptions(
                        vehicle = settings.vehicle,
                        onVehicleChange = { change -> update { it.copy(vehicle = change(it.vehicle)) } },
                        onOpenMyVehicle = { navController.open(MyVehicleDestination) },
                    ),
            ) {
                AppNavigation(
                    appInfo,
                    settings,
                    settingsRepository,
                    loadLicences,
                    updates,
                    updatesState,
                    account,
                    links,
                    search,
                    places,
                    writes,
                    offline,
                    regions,
                    onMapDrawn,
                    lastMapView,
                    lastRoute,
                    tracks,
                    onMapRenderStats,
                    voiceQueryInput,
                    osmAccount,
                    guidanceBackground,
                    incomingIntents,
                    onMapDestinationChange = onMapDestinationChange,
                    update = update,
                    navController = navController,
                )
            }
        }
        val dialog = updatesState?.dialog
        if (updates != null && dialog != null) {
            UpdateDialogHost(
                dialog = dialog,
                onInstall = updates::install,
                onOpenSettings = updates::openInstallPermissionSettings,
                onCancelDownload = updates::cancelDownload,
                onDismiss = updates::dismissDialog,
                onCheckForUpdates = updates::checkNowInDialog,
            )
        }
    }
}

/**
 * The app's theme as the user's Settings > Theme ([settings], null until the file is read: the phone's
 * own theme then) picks it, reported to [onDarkChange] at the start and on each change, over the
 * theme's background; in its higher-contrast colours while the phone asks for more contrast.
 */
@Composable
fun AppTheme(
    settings: AppSettings?,
    onDarkChange: (Boolean) -> Unit,
    content: @Composable () -> Unit,
) {
    val dark = (settings?.theme ?: ThemeChoice.System).isDark(phoneDark = isSystemInDarkTheme())
    val distanceUnit = (settings?.distance ?: DistanceChoice.Automatic).resolve(rememberPhoneDistanceUnit())
    val onDark by rememberUpdatedState(onDarkChange)
    LaunchedEffect(dark) { onDark(dark) }
    PubkyMapsTheme(
        darkTheme = dark,
        distanceUnit = distanceUnit,
        highContrast = rememberPhoneHighContrast(),
        temperatureUnit = rememberPhoneTemperatureUnit(),
    ) {
        // The window's own background is the phone's theme (values-night); it would show through
        // while one screen fades into the next.
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { content() }
    }
}

private fun NavController.open(destination: Any) = navigate(destination) { launchSingleTop = true }

/** What the pages of regions show: the list, the phone's regions and downloads, the network and the user's switches. */
@Composable
private fun regionsUi(
    regions: Regions,
    settings: AppSettings,
): RegionsUi {
    val catalog by regions.catalog.state.collectAsStateWithLifecycle()
    val phone by regions.downloads.state.collectAsStateWithLifecycle()
    val network by regions.network.collectAsStateWithLifecycle()
    val hasRemovable by regions.hasRemovable.collectAsStateWithLifecycle()
    return RegionsUi(
        catalog = catalog,
        phone = phone,
        network = network,
        wifiOnly = settings.regionsWifiOnly,
        offlineMode = settings.offlineMode,
        onRemovable = if (hasRemovable) settings.regionsOnRemovable else null,
    )
}

/** Incoming intents that bring the app back to the map, handled in arrival order. */
sealed interface IncomingActivityIntent {
    data class Link(
        val text: String,
    ) : IncomingActivityIntent

    data class Track(
        val uri: String,
    ) : IncomingActivityIntent

    data object OpenMapFromNotification : IncomingActivityIntent
}

/** Map-route inputs exposed to [AppNavigation]'s optional test slot so navigation wiring can be tested without MapLibre. */
data class AppMapScreenUi(
    val onOpenYou: () -> Unit,
    val links: MapLinkConfig,
    val writes: MapWriteConfig,
    val tracks: MapTrackConfig,
    val search: SearchServices?,
)

@Composable
fun AppNavigation(
    appInfo: AppInfo,
    settings: AppSettings,
    settingsRepository: SettingsRepository,
    loadLicences: suspend () -> String,
    updates: UpdateController?,
    updatesState: UpdatesUiState?,
    account: AccountUi?,
    links: AppLinks?,
    search: SearchServices?,
    places: PlaceServices?,
    writes: WriteUi?,
    offline: OfflineMaps?,
    regions: Regions?,
    onMapDrawn: () -> Unit,
    lastMapView: LastMapViewStore?,
    lastRoute: LastRouteStore?,
    tracks: AppTracks?,
    onMapRenderStats: ((MapRenderStats) -> Unit)?,
    voiceQueryInput: VoiceQueryInput? = null,
    osmAccount: OsmAccountUi? = null,
    guidanceBackground: GuidanceBackground? = null,
    incomingIntents: Flow<IncomingActivityIntent> = emptyFlow(),
    onMapDestinationChange: (Boolean) -> Unit = {},
    update: ((AppSettings) -> AppSettings) -> Unit = remember(settingsRepository) { { settingsRepository.update(it) } },
    navController: NavHostController = rememberNavController(),
    mapContent: (@Composable (AppMapScreenUi) -> Unit)? = null,
) {
    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    val onMapDestination = currentBackStackEntry?.destination?.hasRoute<MapDestination>() == true
    var lastReportedOnMap by remember { mutableStateOf<Boolean?>(null) }
    SideEffect {
        if (lastReportedOnMap != onMapDestination) {
            lastReportedOnMap = onMapDestination
            onMapDestinationChange(onMapDestination)
        }
    }
    // Outlives SettingsDestination so an in-flight reset finishes its post-write update even if the user leaves.
    val appScope = rememberCoroutineScope()
    val popBack: () -> Boolean = {
        // Only from a page that is fully shown: a second quick tap would also leave the page below.
        if (navController.currentBackStackEntry?.lifecycle?.currentState == Lifecycle.State.RESUMED) {
            navController.navigateUp()
        } else {
            false
        }
    }
    val back: () -> Unit = { popBack() }
    val accountState: AccountState? =
        account
            ?.controller
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val missing =
        account
            ?.health
            ?.missing
            ?.collectAsStateWithLifecycle()
            ?.value ?: emptySet()
    val retrying =
        account
            ?.health
            ?.retrying
            ?.collectAsStateWithLifecycle()
            ?.value ?: emptySet()
    val busy =
        account
            ?.health
            ?.busy
            ?.collectAsStateWithLifecycle()
            ?.value ?: emptySet()
    if (account != null) {
        // Pubky Ring sent the user back: show the sign-in, also when the app was started by that.
        LaunchedEffect(account) {
            account.showAccount.filter { it }.collect {
                navController.open(AccountDestination)
                account.accountShown()
            }
        }
    }
    val osmAccountState: OsmAccountState? =
        osmAccount
            ?.controller
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    if (osmAccount != null) {
        LaunchedEffect(osmAccount) {
            osmAccount.showAccount.filter { it }.collect {
                navController.open(OsmAccountDestination)
                osmAccount.accountShown()
            }
        }
    }
    LaunchedEffect(settings.vehicle, places?.directions, search) {
        places?.directions?.onVehicleChanged(settings.vehicle)
        search?.controller?.onVehicleChanged()
        search?.start?.onVehicleChanged()
    }
    LaunchedEffect(settings.cameraRulesByCountry, places?.directions) {
        places?.directions?.onCameraRulesChanged(settings.cameraRulesByCountry)
    }
    LaunchedEffect(settings.cameraWarnings, places?.directions) {
        places?.directions?.onCameraWarningsChanged(settings.cameraWarnings)
    }

    var shownCollectionUri by rememberSaveable { mutableStateOf<String?>(null) }
    var shownBookmarksMap by rememberSaveable(stateSaver = BookmarksMapRequest.Saver) { mutableStateOf<BookmarksMapRequest?>(null) }
    var shownCollectionRequestId by rememberSaveable { mutableLongStateOf(0L) }
    val clearShownMapList = {
        shownCollectionUri = null
        shownBookmarksMap = null
    }
    if (writes != null) {
        val controller = writes.controller
        val signInFirst by controller.signInFirst.collectAsStateWithLifecycle()
        // A write that needs the user's homeserver asks them to sign in first...
        LaunchedEffect(signInFirst) { if (signInFirst != null) navController.open(AccountDestination) }
        // ...and continues once they are signed in: back on the place's page, then its write page.
        val signedIn = (accountState as? AccountState.SignedIn)?.takeUnless { it.signingOut } != null
        LaunchedEffect(signedIn) {
            if (!signedIn) return@LaunchedEffect
            resumeWriteAfterSignIn(
                controller = controller,
                clearShownMapList = clearShownMapList,
                popToMap = { navController.popBackStack(MapDestination, inclusive = false) },
                openWriteDestination = { intent, target -> navController.open(WriteDestination(intent, target)) },
            )
        }
        val typedIndex = places?.typed?.index
        if (typedIndex != null) {
            LaunchedEffect(controller, typedIndex, accountState) {
                val viewer = (accountState as? AccountState.SignedIn)?.takeUnless { it.signingOut }?.user?.publicKey
                if (viewer == null) {
                    controller.watchTypedPlaces(emptyList())
                    return@LaunchedEffect
                }
                typedIndex.state.collect { indexState ->
                    controller.watchTypedPlaces(
                        indexState.posts.filter { it.author == viewer }.map { it.parent },
                    )
                }
            }
        }
    }

    // A place of the user's own (a Bookmarks or Account page row) opens on the map. A point saved from
    // its own page stays on the phone; an Overture place resolves from the phone's region files; any
    // other place is read as its link is.
    var pendingRouteBookmarkChoice by rememberSaveable(stateSaver = RouteEndChoiceSaver) {
        mutableStateOf<RouteEndChoice?>(null)
    }
    var pickedRouteBookmark by remember { mutableStateOf<Pair<RouteEndChoice, PlaceRef>?>(null) }
    var lastUserLocation by remember { mutableStateOf<GeoPoint?>(null) }
    var lastMapCenter by remember { mutableStateOf<GeoPoint?>(null) }
    val ownOpener =
        remember(appScope, links, places) {
            OwnPlaceOpener(appScope, links?.linkedPlaces, links?.mapLinks, places?.findOverturePlace)
        }
    val openOwnPlace: (place: String, point: PlaceRef?) -> Unit = { place, point ->
        clearShownMapList()
        navController.popBackStack(MapDestination, inclusive = false)
        search?.controller?.close()
        ownOpener.open(place, point, writes?.controller?.own?.value, settings.servers[Service.Pinakes].map { it.url })
    }
    val openSavedRoute: (id: String) -> Unit = { id ->
        val callerEntry = navController.currentBackStackEntry
        tracks?.saved?.openRoute(id) { name, gpxText, mode ->
            if (navController.currentBackStackEntry == callerEntry) {
                clearShownMapList()
                ownOpener.cancel()
                navController.popBackStack(MapDestination, inclusive = false)
                search?.controller?.close()
                tracks.files.openText(name, gpxText, preferName = true, mode = mode)
            }
        }
    }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val currentLinks by rememberUpdatedState(links)
    val currentTracks by rememberUpdatedState(tracks)
    val pinakes by rememberUpdatedState(settings.servers[Service.Pinakes].map { it.url })

    // Links, GPX files, and guidance notification taps share one arrival-ordered queue and one
    // collector, active only while STARTED so events during stop/recreation wait for the live NavHost.
    LaunchedEffect(incomingIntents, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            incomingIntents.collect { event ->
                when (event) {
                    is IncomingActivityIntent.Link -> {
                        val activeLinks = currentLinks
                        if (activeLinks != null) {
                            clearShownMapList()
                            ownOpener.cancel()
                            navController.popBackStack(MapDestination, inclusive = false)
                            search?.controller?.close()
                            currentTracks?.files?.suppressAutoFit()
                            activeLinks.linkedPlaces.open(event.text, pinakes)
                        }
                    }

                    is IncomingActivityIntent.Track -> {
                        val activeTracks = currentTracks
                        if (activeTracks != null) {
                            clearShownMapList()
                            ownOpener.cancel()
                            navController.popBackStack(MapDestination, inclusive = false)
                            activeTracks.files.open(event.uri)
                        }
                    }

                    IncomingActivityIntent.OpenMapFromNotification -> {
                        navController.popBackStack(MapDestination, inclusive = false)
                    }
                }
            }
        }
    }

    // What a region's rows do, the same on Offline maps and on the pages of its parts.
    val regionActions =
        remember(regions, offline) {
            if (offline == null) return@remember null
            regions?.let {
                RegionActions(
                    onDownload = it::download,
                    onDownloadAll = it::downloadAllUnder,
                    onUpdate = it::update,
                    onUpdateAll = it::updateAll,
                    onPause = { id -> it.downloads.pause(id) },
                    onResume = { id -> it.downloads.resume(id) },
                    onDownloadNow = { id -> it.downloads.downloadNow(id) },
                    onCancel = { id -> it.downloads.cancel(id) },
                    onDelete = { id -> it.downloads.delete(id) },
                    // The map frames the region (MapRoute), as it frames a custom area.
                    onShow = { id ->
                        val pack =
                            it.downloads.state.value
                                .installed(id)
                        if (pack != null) {
                            clearShownMapList()
                            offline.show(pack.bounds)
                            search?.controller?.close()
                            navController.popBackStack(MapDestination, inclusive = false)
                        }
                    },
                    onOpen = { id -> navController.navigate(RegionPageDestination(id)) },
                    onWifiOnlyChange = { on -> update { settings -> settings.copy(regionsWifiOnly = on) } },
                    onOfflineModeChange = { on -> update { settings -> settings.copy(offlineMode = on) } },
                    onRemovableChange = { on -> update { settings -> settings.copy(regionsOnRemovable = on) } },
                    onRetryList = it::refreshNow,
                )
            }
        }

    NavHost(
        navController = navController,
        startDestination = MapDestination,
        enterTransition = ScreenTransitions.enter,
        exitTransition = ScreenTransitions.exit,
        popEnterTransition = ScreenTransitions.popEnter,
        popExitTransition = ScreenTransitions.popExit,
    ) {
        composable<MapDestination> {
            // Read with the settings at start-up (a few milliseconds): the map opens at its view
            // instead of drawing the world first and jumping. Taken once per map, so the saves of
            // the map's own moves do not recompose it.
            val startView by produceState(lastMapView?.startView?.value ?: StartView.Read(null), lastMapView) {
                if (lastMapView != null) value = lastMapView.startView.first { it is StartView.Read }
            }
            val opensAt = startView as? StartView.Read ?: return@composable
            LaunchedEffect(opensAt.view) {
                if (lastMapCenter == null) {
                    opensAt.view?.let { view -> geoPointOrNull(view.lat, view.lon)?.let { lastMapCenter = it } }
                }
            }
            val openTrack =
                tracks
                    ?.files
                    ?.state
                    ?.collectAsStateWithLifecycle()
                    ?.value
            val trackOpening =
                tracks
                    ?.files
                    ?.opening
                    ?.collectAsStateWithLifecycle()
                    ?.value ?: false
            val linkedPlace =
                links
                    ?.linkedPlaces
                    ?.state
                    ?.collectAsStateWithLifecycle()
                    ?.value ?: LinkedPlaceState()
            val updateConfig =
                remember(updatesState?.readyToInstall, updatesState?.prompt, updates) {
                    MapUpdateConfig(
                        ready = updatesState?.readyToInstall != null,
                        prompt = updatesState?.prompt,
                        onInstall = { updates?.install() },
                        onPromptShown = { updates?.promptShown() },
                    )
                }
            val missingServices =
                remember(missing, retrying, busy, account) {
                    MapMissingServices(
                        missing = missing,
                        onTryAgain = { account?.health?.tryAgain() },
                        retrying = retrying,
                        busy = busy,
                    )
                }
            val pinakesState = rememberUpdatedState(settings.servers[Service.Pinakes].map { it.url })
            val mapLinks =
                remember(linkedPlace, links) {
                    MapLinkConfig(
                        linkedPlace = linkedPlace,
                        onSharePlace = links?.let { l -> { place -> l.share(OpenIn.shareText(place, l.mapLinks)) } },
                        onShareFile = links?.shareFile,
                        onOpenPlace = links?.let { l -> { uri -> l.linkedPlaces.open(uri, pinakesState.value) } },
                        onShowPlace = links?.let { l -> { place -> l.linkedPlaces.show(place) } },
                        onClosePlace = { links?.linkedPlaces?.close() },
                        messages = links?.linkedPlaces?.messages ?: emptyFlow(),
                    )
                }
            val photoLocationsPublic = settings.storage(DataKind.PhotoLocations) == StorageChoice.Public
            val grant = typedPostsGrant(accountState)
            val mapWrites =
                remember(
                    writes,
                    photoLocationsPublic,
                    settings.typedPosts,
                    settings.hazardSpeedCameras,
                    settings.hazardPolice,
                    grant,
                    navController,
                    shownCollectionUri,
                    shownBookmarksMap,
                    shownCollectionRequestId,
                ) {
                    MapWriteConfig(
                        controller = writes?.controller,
                        photos = writes?.photos,
                        photoLocationsPublic = photoLocationsPublic,
                        onWrite = { target, intent ->
                            navController.open(WriteDestination(intent, target))
                        },
                        onSignInAgainForTypedPosts = {
                            navController.open(SettingsDestination)
                            navController.open(ExperimentalDestination)
                        },
                        onOpenSaved = writes?.let { { navController.open(SavedDestination()) } },
                        typedPosts = settings.typedPosts,
                        typedPostsGrant = grant,
                        hazardSpeedCameras = settings.hazardSpeedCameras,
                        hazardPolice = settings.hazardPolice,
                        collectionMap =
                            writes?.let {
                                CollectionMapConfig(
                                    shownUri = shownCollectionUri,
                                    bookmarks = shownBookmarksMap,
                                    requestId = shownCollectionRequestId,
                                    onClose = clearShownMapList,
                                )
                            },
                        onUserLocation = { lastUserLocation = it },
                        onEditOsmPlace =
                            places?.osmEdits?.let {
                                { target -> navController.open(OsmEditDestination(target)) }
                            },
                        onAddOsmPlace =
                            places?.osmEdits?.let {
                                { point, overnight ->
                                    navController.open(
                                        OsmAddPlaceDestination(point.lat.toString(), point.lon.toString(), overnight = overnight),
                                    )
                                }
                            },
                    )
                }
            val mapLayers =
                remember(settings.mapType, settings.detailsOn, update, onMapRenderStats) {
                    MapLayerConfig(
                        mapType = settings.mapType,
                        mapDetails = settings.detailsOn,
                        onMapTypeChange = { type -> update { it.copy(mapType = type) } },
                        onMapDetailChange = { detail, on -> update { it.withDetail(detail, on) } },
                        onMapRenderStats = onMapRenderStats,
                    )
                }
            val savedRoutesState =
                tracks
                    ?.saved
                    ?.state
                    ?.collectAsStateWithLifecycle()
                    ?.value
            val mapTracks =
                remember(openTrack, trackOpening, tracks, links, savedRoutesState) {
                    val savedController = tracks?.saved
                    MapTrackConfig(
                        track = openTrack,
                        opening = trackOpening,
                        onClose = { tracks?.files?.close() },
                        onShare =
                            tracks?.files?.takeIf { it.canShare }?.let { files ->
                                links?.shareFile?.let { share -> { trimEnds -> files.share(trimEnds = trimEnds, to = share) } }
                            },
                        saved = savedController?.isTrackSaved(openTrack) == true,
                        onSave =
                            openTrack?.let { open ->
                                savedController?.let { ctrl ->
                                    { ctrl.toggleSaveTrack(open) { tracks.files.currentKeptGpx(open.openedAt) } }
                                }
                            },
                        onSelectMode = tracks?.files?.let { files -> { mode -> files.setMode(mode) } },
                        onReverse = tracks?.files?.let { files -> { files.reverse() } },
                        isRouteSaved = { dir, name -> savedController?.isPlannedRouteSaved(name, dir) == true },
                        onSaveRoute = savedController?.let { ctrl -> { dir, name -> ctrl.toggleSavePlannedRoute(name, dir) } },
                        savedMessages = savedController?.mapMessages ?: emptyFlow(),
                        messages = tracks?.files?.messages ?: emptyFlow(),
                    )
                }
            val mapRegions =
                remember(regions, settings.offlineMode, settings.regionsWifiOnly, update, navController) {
                    MapRegionConfig(
                        regions = regions,
                        offlineMode = settings.offlineMode,
                        onOfflineModeChange = { on -> update { it.copy(offlineMode = on) } },
                        onOpenOfflineMaps = { navController.open(OfflineMapsDestination) },
                        wifiOnly = settings.regionsWifiOnly,
                    )
                }
            if (mapContent != null) {
                mapContent(
                    AppMapScreenUi(
                        onOpenYou = { navController.open(YouDestination) },
                        links = mapLinks,
                        writes = mapWrites,
                        tracks = mapTracks,
                        search = search,
                    ),
                )
            } else {
                MapRoute(
                    servers = settings.servers,
                    onOpenYou = { navController.open(YouDestination) },
                    you = (accountState as? AccountState.SignedIn)?.takeUnless { it.signingOut }?.user,
                    updates = updateConfig,
                    health = missingServices,
                    links = mapLinks,
                    search = search,
                    places = places,
                    openIn =
                        links?.let { l ->
                            OpenInApps(
                                actions = { place ->
                                    place.point
                                        ?.let {
                                            OpenIn.actions(
                                                LinkTarget(it, place.name, place.osm, place.zoom),
                                                settings,
                                                l.installedApps,
                                                l.mapLinks,
                                            )
                                        }.orEmpty()
                                },
                                open = l.openApp,
                                lookUpSites = LookUpSite.entries.filterTo(mutableSetOf()) { settings.isLookUpEnabled(it) },
                                routeActions = { origin, waypoints, destination, mode ->
                                    OpenIn.routeActions(origin, waypoints, destination, mode, settings, l.installedApps, l.mapLinks)
                                },
                            )
                        },
                    writes = mapWrites,
                    onReportProblem = places?.notes?.let { { target -> navController.open(NoteDestination(target)) } },
                    onOpenStreetView = { start ->
                        places?.streetWalk?.let { walk ->
                            walk.start(start)
                            navController.open(StreetViewDestination.of(start))
                        }
                    },
                    offline = offline,
                    onDownloadStarted = { navController.open(OfflineMapsDestination) },
                    onMapDrawn = onMapDrawn,
                    startView = opensAt.view,
                    onViewRested = {
                        geoPointOrNull(it.lat, it.lon)?.let { center -> lastMapCenter = center }
                        lastMapView?.save(it)
                    },
                    voiceGuidance = settings.voiceGuidance,
                    onVoiceGuidanceChange = { on -> update { it.copy(voiceGuidance = on) } },
                    layers = mapLayers,
                    tracks = mapTracks,
                    zoomButtons = settings.zoomButtons,
                    regions = mapRegions,
                    mushroomPickingBans = settings.mushroomPickingBans,
                    onOpenMushroomPickingBans = { navController.open(MushroomPickingBansDestination) },
                    onPickRouteBookmark =
                        writes?.let {
                            { choice ->
                                pendingRouteBookmarkChoice = choice
                                navController.open(SavedDestination(pickForRoute = true))
                            }
                        },
                    pickedRouteBookmark = pickedRouteBookmark,
                    onConsumeRouteBookmark = { pickedRouteBookmark = null },
                    voiceQueryInput = voiceQueryInput,
                    lastRoute = lastRoute,
                    guidanceBackground = guidanceBackground,
                )
            }
        }
        composable<YouDestination> {
            val savedController = tracks?.saved
            YouRoute(
                account = account,
                writes = writes,
                onBack = back,
                onOpenSettings = { navController.open(SettingsDestination) },
                onOpenAccount = account?.let { { navController.open(AccountDestination) } },
                onOpenPlace = accountPlaceOpener(links, writes?.controller, openOwnPlace),
                onOpenAllBookmarks = writes?.let { { navController.open(SavedDestination(bookmarks = true)) } },
                onOpenCollection = writes?.let { { uri -> navController.open(SavedDestination(collection = uri)) } },
                onOpenAllCollections = writes?.let { { navController.open(SavedDestination()) } },
                savedRoutes = savedController,
                onOpenRoute = savedController?.let { { id -> openSavedRoute(id) } },
                onOpenAllRoutes = savedController?.let { { navController.open(SavedRoutesDestination) } },
                onOpenAllPosts = writes?.let { { navController.open(MyPostsDestination) } },
                settings = settings,
                updateReady = updatesState?.readyToInstall != null,
                typedIndex = places?.typed?.index,
            )
        }
        composable<MyPostsDestination> {
            val openLink = rememberSafeLinkOpener()
            MyPostsRoute(
                account = account,
                writes = writes,
                onBack = back,
                onOpenPlace = accountPlaceOpener(links, writes?.controller, openOwnPlace),
                onOpenLink = openLink,
                settings = settings,
                typedIndex = places?.typed?.index,
            )
        }
        composable<SavedRoutesDestination> {
            val savedController = tracks?.saved
            val routesState =
                savedController
                    ?.state
                    ?.collectAsStateWithLifecycle()
                    ?.value ?: SavedRoutesState()
            LaunchedEffect(savedController) {
                savedController?.load()
                savedController?.refreshPrivate()
            }
            val signedInActive = accountState is AccountState.SignedIn && !accountState.signingOut
            SavedRoutesScreen(
                routes = routesState.routes,
                onBack = back,
                onOpen = openSavedRoute,
                onRename = { id, newName -> savedController?.rename(id, newName) },
                onShare =
                    links?.shareFile?.let { share ->
                        savedController?.let { ctrl -> { id, trimEnds -> ctrl.share(id, trimEnds = trimEnds, to = share) } }
                    },
                onDelete = { id -> savedController?.delete(id) },
                messages = savedController?.screenMessages ?: emptyFlow(),
                showStorageBadges = signedInActive && settings.typedPosts,
                privateRoutesHidden = signedInActive && !settings.typedPosts && routesState.privateRoutesHidden,
            )
        }
        composable<SettingsDestination> {
            val recentSearches =
                search
                    ?.recents
                    ?.entries
                    ?.collectAsStateWithLifecycle()
                    ?.value
            val stored by settingsRepository.storedState.collectAsStateWithLifecycle()
            SettingsScreen(
                appInfo = appInfo,
                settings = settings,
                onOpenServers = { navController.open(ServersDestination) },
                onOpenStoredOnline = { navController.open(StoredOnlineDestination) },
                onOpenOpenIn = { navController.open(OpenInAppsDestination) },
                onThemeChange = { choice -> update { it.copy(theme = choice) } },
                onDistanceChange = { choice -> update { it.copy(distance = choice) } },
                phoneDistanceUnit = rememberPhoneDistanceUnit(),
                onOpenLicences = { navController.open(LicencesDestination) },
                onBack = back,
                updates = updatesState,
                onCheckForUpdates = { updates?.checkNow() },
                onAutoCheckUpdatesChange = { updates?.setAutoCheck(it) },
                onInstallUpdate = { updates?.install() },
                account = accountState,
                onOpenAccount = { navController.open(AccountDestination) },
                osmAccount = osmAccountState,
                onOpenOsmAccount = { navController.open(OsmAccountDestination) },
                recentSearchCount = recentSearches?.size,
                onClearRecentSearches = { search?.recents?.clear() },
                offlineMaps =
                    offline
                        ?.state
                        ?.collectAsStateWithLifecycle()
                        ?.value
                        ?.let { areas ->
                            val onPhone =
                                regions
                                    ?.downloads
                                    ?.state
                                    ?.collectAsStateWithLifecycle()
                                    ?.value
                            offlineMapsSummary(areas, onPhone?.installed?.size)
                        },
                onOpenOfflineMaps = { navController.open(OfflineMapsDestination) },
                notesWaiting =
                    notesAndEditsWaitingSummary(
                        places
                            ?.notes
                            ?.notesWaiting
                            ?.collectAsStateWithLifecycle()
                            ?.value,
                        places
                            ?.osmEdits
                            ?.editsWaiting
                            ?.collectAsStateWithLifecycle()
                            ?.value,
                    ),
                onOpenNotesWaiting = { navController.open(NotesWaitingDestination) },
                onOpenExperimental = { navController.open(ExperimentalDestination) },
                onZoomButtonsChange = { on -> update { it.copy(zoomButtons = on) } },
                onOpenMyVehicle = { navController.open(MyVehicleDestination) },
                onCameraWarningsChange = { on -> update { it.copy(cameraWarnings = on) } },
                onOpenMushroomPickingBans = { navController.open(MushroomPickingBansDestination) },
                onOpenCameraRules = { navController.open(CameraRulesDestination) },
                onGuidanceOnLockScreenChange = { on -> update { it.copy(guidanceOnLockScreen = on) } },
                onHazardSpeedCamerasChange = { on -> update { it.copy(hazardSpeedCameras = on) } },
                onHazardPoliceChange = { on -> update { it.copy(hazardPolice = on) } },
                onUpdateSettings = { transform, afterStored ->
                    val result = CompletableDeferred<Boolean>()
                    appScope.launch {
                        val saved = settingsRepository.tryUpdate(transform)
                        if (saved) afterStored()
                        result.complete(saved)
                    }
                    result.await()
                },
                settingsStored = stored != null,
            )
        }
        composable<ExperimentalDestination> {
            val scope = rememberCoroutineScope()
            val waiting =
                writes
                    ?.controller
                    ?.own
                    ?.collectAsStateWithLifecycle()
                    ?.value
                    ?.pending ?: 0
            val grant = experimentalGrant(accountState)
            var dialog by remember { mutableStateOf<SignInAgainDialog?>(null) }
            val signInAgain: () -> Unit = {
                if (waiting > 0) {
                    dialog = SignInAgainDialog.AfterWaiting(waiting)
                } else if (account != null) {
                    scope.launch {
                        // The account queue checks the outbox again: a sign-out drops what waits in it.
                        when (val result = account.controller.signInAgain { writes?.controller.writesWaiting() }) {
                            is SignInAgain.Started -> {
                                navController.open(AccountDestination)
                                if (account.ring.isInstalled()) account.ring.open(result.link)
                            }

                            SignInAgain.SignedOutOnly -> {
                                navController.open(AccountDestination)
                            }

                            SignInAgain.WritesWaiting -> {
                                dialog = SignInAgainDialog.AfterWaiting(maxOf(waiting, 1))
                            }

                            SignInAgain.NotSignedIn -> {}
                        }
                    }
                }
            }
            ExperimentalScreen(
                settings = settings,
                grant = grant,
                onTypedPostsChange = { on ->
                    update { it.copy(typedPosts = on) }
                    writes?.controller?.setTypedPostsEnabled(on)
                    if (on && grant == TypedPostsGrant.NotAllowed) {
                        dialog = if (waiting > 0) SignInAgainDialog.AfterWaiting(waiting) else SignInAgainDialog.Offer
                    }
                },
                onOpenService = { navController.open(ServerListDestination(it.key)) },
                onSignInAgain = signInAgain,
                onBack = back,
                dialog = dialog,
                onDialogDone = { dialog = null },
            )
        }
        if (offline != null) {
            if (regions != null && regionActions != null) {
                composable<RegionPageDestination> { entry ->
                    RegionPageScreen(
                        id = entry.toRoute<RegionPageDestination>().id,
                        regions = regionsUi(regions, settings),
                        actions = regionActions,
                        onBack = back,
                        messages = regions.messages,
                    )
                }
            }
            composable<OfflineMapsDestination> {
                val state by offline.state.collectAsStateWithLifecycle()
                val problem by offline.problem.collectAsStateWithLifecycle()
                if (regions != null) LaunchedEffect(regions) { regions.opened() }
                OfflineMapsScreen(
                    state = state,
                    onDownloadArea = {
                        clearShownMapList()
                        offline.startPicking()
                        navController.popBackStack(MapDestination, inclusive = false)
                    },
                    onResume = offline::resume,
                    onPause = offline::pause,
                    onDelete = offline::delete,
                    onBack = back,
                    problem = problem,
                    // The map frames the area (MapRoute); search closes, as for a place opened from Bookmarks.
                    onShow = { id ->
                        clearShownMapList()
                        offline.show(id)
                        search?.controller?.close()
                        navController.popBackStack(MapDestination, inclusive = false)
                    },
                    regions = regions?.let { regionsUi(it, settings) },
                    regionActions = regionActions ?: RegionActions(),
                    messages = regions?.messages ?: emptyFlow(),
                )
            }
        }
        if (account != null) {
            composable<AccountDestination> {
                val waiting =
                    writes
                        ?.controller
                        ?.signInFirst
                        ?.collectAsStateWithLifecycle()
                        ?.value
                // Going back from the sign-in without signing in drops the write that waited for it; an
                // ignored back press or leaving the screen for other reasons (the activity recreated
                // while the user is in Pubky Ring) keeps it.
                val leave = { leaveAccountSignIn(writes?.controller, popBack) }
                SystemBack(enabled = waiting != null) { leave() }
                AccountRoute(
                    account = account,
                    onBack = leave,
                    reason = waiting?.intent?.signInReason,
                )
            }
        }
        if (osmAccount != null) {
            composable<OsmAccountDestination> {
                OsmAccountRoute(
                    osmAccount = osmAccount,
                    notes = places?.notes,
                    onOpenMapNotesServers = { navController.open(ServerListDestination(Service.OsmApi.key)) },
                    onBack = back,
                    activeServer = settings.servers[Service.OsmApi].firstOrNull() ?: osmAccount.activeServer(),
                    osmEdits = places?.osmEdits,
                )
            }
        }
        if (writes != null) {
            composable<WriteDestination> { entry ->
                val route = entry.toRoute<WriteDestination>()
                val target = WriteTarget(route.uri, route.name, pointPage = route.pointPage)
                val page =
                    places
                        ?.pages
                        ?.state
                        ?.collectAsStateWithLifecycle()
                        ?.value
                val signedIn = (accountState as? AccountState.SignedIn)?.takeUnless { it.signingOut } != null
                when (val intent = WriteIntent.entries.firstOrNull { it.name == route.intent }) {
                    // Switched off meanwhile (a sign-in first that ended after it): no typed post page.
                    WriteIntent.TypedPost, WriteIntent.AddLink -> {
                        if (!settings.typedPosts) {
                            PopInvalidDestination(navController, entry)
                        } else {
                            val shown = page?.takeIf { it.place.uri == target.uri }
                            TypedPostRoute(
                                writes = writes.controller,
                                target = target,
                                grant = typedPostsGrant(accountState),
                                onSignInAgain = {
                                    navController.popBackStack(MapDestination, inclusive = false)
                                    navController.open(SettingsDestination)
                                    navController.open(ExperimentalDestination)
                                },
                                onClose = back,
                                placeCategory = shown?.card?.category,
                                placeFacts = shown?.card?.facts?.takeIf { it.isNotEmpty() } ?: shown?.keptDetails?.facts.orEmpty(),
                                initialKind = if (intent == WriteIntent.AddLink) TypedKind.Facts else TypedKind.Paid,
                                focusLink = intent == WriteIntent.AddLink,
                                allowSpeedCameraHazards = settings.hazardSpeedCameras,
                                allowPoliceHazards = settings.hazardPolice,
                            )
                        }
                    }

                    WriteIntent.AddToList -> {
                        ListRoute(writes.controller, settings, target, page, signedIn, onClose = back)
                    }

                    WriteIntent.Save,
                    WriteIntent.Tag,
                    WriteIntent.ConfirmCondition,
                    WriteIntent.Post,
                    WriteIntent.Photo,
                    WriteIntent.SleptHere,
                    null,
                    -> {
                        PopInvalidDestination(navController, entry)
                    }
                }
            }
            composable<SavedDestination> { entry ->
                val route = entry.toRoute<SavedDestination>()
                val pickForRoute = route.pickForRoute
                val signedIn = accountState as? AccountState.SignedIn
                val savedMessages = remember { MutableSharedFlow<String>(extraBufferCapacity = 1) }
                val savedScope = rememberCoroutineScope()
                var resolvingRouteBookmark by remember { mutableStateOf(false) }
                val showMapList: () -> Unit = {
                    ownOpener.cancel()
                    search?.controller?.close()
                    links?.linkedPlaces?.close()
                    tracks?.files?.close()
                    shownCollectionRequestId += 1L
                    navController.popBackStack(MapDestination, inclusive = false)
                }
                SavedRoute(
                    writes = writes.controller,
                    signedIn = signedIn != null && !signedIn.signingOut,
                    refreshing = signedIn?.refreshing == true,
                    onRefresh = { account?.controller?.refresh() },
                    onOpen = { place, point ->
                        if (!pickForRoute) {
                            openOwnPlace(place, point)
                            return@SavedRoute
                        }
                        if (resolvingRouteBookmark) return@SavedRoute
                        val own = writes.controller.own.value
                        val choice = pendingRouteBookmarkChoice ?: RouteEndChoice.AddStop
                        val directPoint = point?.point ?: own.points[place] ?: links?.mapLinks?.read(place)?.point
                        if (directPoint != null) {
                            val resolved =
                                point ?: PlaceRef(
                                    uri = place,
                                    name = own.names[place],
                                    point = directPoint,
                                    osm = osmIdFromUrl(place),
                                    source = PlaceSource.Pinakes,
                                )
                            pickedRouteBookmark = choice to resolved
                            pendingRouteBookmarkChoice = null
                            back()
                            return@SavedRoute
                        }
                        resolvingRouteBookmark = true
                        savedScope.launch {
                            try {
                                val overture =
                                    if (osmIdFromUrl(place) == null) places?.findOverturePlace?.invoke(place) else null
                                val card =
                                    if (overture != null) {
                                        null
                                    } else {
                                        when (val ans = places?.data?.card(listOf(place))) {
                                            is SourceAnswer.Answered -> {
                                                ans.value ?: if (osmIdFromUrl(place) != null) {
                                                    (places.data.resolve(place) as? SourceAnswer.Answered)?.value
                                                } else {
                                                    null
                                                }
                                            }

                                            else -> {
                                                null
                                            }
                                        }
                                    }
                                val resolved =
                                    overture ?: card?.point?.let { pt ->
                                        val rawName = card.name ?: own.names[place]
                                        val cardCategory =
                                            card.category?.let { cat ->
                                                val key = cat.substringBefore('/', "")
                                                val value = cat.substringAfter('/', "")
                                                to.pubky.maps.search
                                                    .categoryOf(key.ifEmpty { null }, value.ifEmpty { null }, photonType = null)
                                            } ?: card.type?.let {
                                                to.pubky.maps.search
                                                    .schemaTypeLabel(it)
                                            }
                                        PlaceRef(
                                            uri = place,
                                            name =
                                                to.pubky.maps.place
                                                    .resolveAddressPlaceName(
                                                        name = rawName,
                                                        address = card.address,
                                                        facts = card.facts,
                                                        category = card.category,
                                                        schemaType = card.type,
                                                    ),
                                            point = pt,
                                            osm = osmIdFromUrl(place),
                                            source = PlaceSource.Pinakes,
                                            address = card.address,
                                            category = cardCategory,
                                        )
                                    }
                                if (resolved != null) {
                                    pickedRouteBookmark = choice to resolved
                                    pendingRouteBookmarkChoice = null
                                    back()
                                } else {
                                    savedMessages.tryEmit("This place has no location.")
                                }
                            } finally {
                                resolvingRouteBookmark = false
                            }
                        }
                    },
                    onBack = back,
                    onShareFile = links?.shareFile,
                    messages = savedMessages,
                    initialBookmarks = route.bookmarks,
                    initialCollection = route.collection,
                    onMissingCollection = {
                        if (navController.currentBackStackEntry == entry) navController.popBackStack()
                    },
                    settings = settings,
                    allowCollectionEdits = !pickForRoute,
                    onShowCollectionOnMap = { list ->
                        shownBookmarksMap = null
                        shownCollectionUri = list.uri
                        showMapList()
                    },
                    onShowBookmarksOnMap = { request ->
                        shownCollectionUri = null
                        shownBookmarksMap = request
                        showMapList()
                    },
                    referencePoint = lastUserLocation ?: lastMapCenter,
                    photos = writes.photos,
                    onShareText = links?.share,
                )
            }
        }
        places?.notes?.let { notes ->
            composable<NoteDestination> { entry ->
                val target = entry.toRoute<NoteDestination>().target()
                if (target == null) {
                    PopInvalidDestination(navController, entry)
                } else {
                    NoteRoute(
                        notes,
                        target,
                        onClose = back,
                        osmUser = (osmAccountState as? OsmAccountState.SignedIn)?.takeUnless { it.signingOut }?.user,
                    )
                }
            }
            composable<NotesWaitingDestination> {
                NotesWaitingRoute(
                    notes,
                    onBack = back,
                    osmEdits = places.osmEdits,
                    onOpenEdit = { edit ->
                        val create = edit.createTarget
                        val target = edit.target
                        if (create != null) {
                            navController.open(
                                OsmAddPlaceDestination(
                                    lat = create.point.lat.toString(),
                                    lon = create.point.lon.toString(),
                                    waitingEditId = edit.id,
                                ),
                            )
                        } else if (target != null) {
                            navController.open(OsmEditDestination(target, waitingEditId = edit.id))
                        }
                    },
                    onOpenAccount = osmAccount?.let { { navController.open(OsmAccountDestination) } },
                )
            }
        }
        places?.osmEdits?.let { osmEdits ->
            composable<OsmEditDestination> { entry ->
                val route = entry.toRoute<OsmEditDestination>()
                val target = route.target()
                if (target == null) {
                    PopInvalidDestination(navController, entry)
                } else {
                    val activeOsm = settings.servers[Service.OsmApi].firstOrNull() ?: osmAccount?.activeServer()
                    OsmEditRoute(
                        osmEdits = osmEdits,
                        target = target,
                        onClose = back,
                        onOpenOsmAccount = { navController.open(OsmAccountDestination) },
                        osmAccount = osmAccount,
                        activeServerName = activeOsm?.name ?: "OpenStreetMap",
                        activeServerUrl = activeOsm?.url.orEmpty(),
                        waitingEditId = route.waitingEditId,
                    )
                }
            }
            composable<OsmAddPlaceDestination> { entry ->
                val route = entry.toRoute<OsmAddPlaceDestination>()
                val point = route.point()
                if (point == null) {
                    PopInvalidDestination(navController, entry)
                } else {
                    val activeOsm = settings.servers[Service.OsmApi].firstOrNull() ?: osmAccount?.activeServer()
                    OsmAddPlaceRoute(
                        osmEdits = osmEdits,
                        point = point,
                        onClose = back,
                        onSwitchToEdit = { target ->
                            navController.navigate(OsmEditDestination(target)) {
                                popUpTo<OsmAddPlaceDestination> { inclusive = true }
                                launchSingleTop = true
                            }
                        },
                        onOpenOsmAccount = { navController.open(OsmAccountDestination) },
                        osmAccount = osmAccount,
                        activeServerName = activeOsm?.name ?: "OpenStreetMap",
                        activeServerUrl = activeOsm?.url.orEmpty(),
                        waitingEditId = route.waitingEditId,
                        overnight = route.overnight,
                    )
                }
            }
        }
        places?.streetWalk?.let { walk ->
            composable<StreetViewDestination> { entry ->
                val route = entry.toRoute<StreetViewDestination>()
                val start = remember(route) { route.start() }
                val missingStart = remember(entry.id, start) { start == null && walk.state.value == null }
                if (missingStart) {
                    PopInvalidDestination(navController, entry)
                } else {
                    LaunchedEffect(walk, start) { if (walk.state.value == null && start != null) walk.start(start) }
                    StreetViewRoute(
                        walk,
                        onOpenLink = rememberSafeLinkOpener(),
                        onBack = back,
                        minimap = { point, modifier -> StreetMinimap(walk.mapStyle, point, modifier) },
                    )
                }
            }
        }
        composable<ServersDestination> {
            ServersScreen(
                settings = settings,
                onOpenService = { navController.open(ServerListDestination(it.key)) },
                onBack = back,
            )
        }
        composable<ServerListDestination> { entry ->
            val service = Service.fromKey(entry.toRoute<ServerListDestination>().serviceKey)
            if (service == null) {
                PopInvalidDestination(navController, entry)
            } else {
                val shapes = search?.pinakesShapes?.takeIf { service == Service.Pinakes }
                val otherShapes =
                    shapes
                        ?.otherShapes
                        ?.collectAsState()
                        ?.value
                        .orEmpty()
                ServerListScreen(
                    service = service,
                    settings = settings,
                    onUpdate = update,
                    onAddServer = { navController.open(AddServerDestination(service.key)) },
                    onBack = back,
                    notes = pinakesServerNotes(otherShapes),
                )
            }
        }
        composable<AddServerDestination> { entry ->
            val service = Service.fromKey(entry.toRoute<AddServerDestination>().serviceKey)
            if (service == null) {
                PopInvalidDestination(navController, entry)
            } else {
                AddServerScreen(
                    service = service,
                    settings = settings,
                    onUpdate = update,
                    onDone = back,
                    check = search?.checkPinakes?.takeIf { service == Service.Pinakes },
                )
            }
        }
        composable<StoredOnlineDestination> {
            StoredOnlineScreen(settings = settings, onUpdate = update, onBack = back)
        }
        composable<MushroomPickingBansDestination> {
            MushroomPickingBansScreen(
                settings = settings,
                onMushroomPickingBansChange = { on -> update { it.copy(mushroomPickingBans = on) } },
                onBack = back,
            )
        }
        composable<CameraRulesDestination> {
            CameraRulesScreen(
                settings = settings,
                onCameraRulesChange = { on -> update { it.copy(cameraRulesByCountry = on) } },
                onBack = back,
            )
        }
        composable<OpenInAppsDestination> {
            OpenInAppsScreen(settings = settings, onUpdate = update, onBack = back)
        }
        composable<MyVehicleDestination> {
            MyVehicleScreen(
                vehicle = settings.vehicle,
                distanceUnit = currentDistanceUnit,
                onVehicleChange = { next -> update { it.copy(vehicle = next) } },
                onOpenEmissionsAndStickers = { navController.open(EmissionsAndStickersDestination) },
                onBack = back,
            )
        }
        composable<EmissionsAndStickersDestination> {
            EmissionsAndStickersScreen(
                vehicle = settings.vehicle,
                onVehicleChange = { next -> update { it.copy(vehicle = next) } },
                onBack = back,
            )
        }
        composable<LicencesDestination> {
            LicencesRoute(loadLicences = loadLicences, onBack = back)
        }
    }
}

@Composable
private fun PopInvalidDestination(
    navController: NavController,
    entry: NavBackStackEntry,
) {
    LaunchedEffect(entry) {
        if (navController.currentBackStackEntry == entry) navController.popBackStack()
    }
}

/** Whether the signed-in user's sign-in lets the app write typed posts, for the typed post page. */
internal fun typedPostsGrant(state: AccountState?): TypedPostsGrant =
    when ((state as? AccountState.SignedIn)?.takeUnless { it.signingOut }?.typedPostsGranted) {
        true -> TypedPostsGrant.Allowed
        false -> TypedPostsGrant.NotAllowed
        null -> TypedPostsGrant.Unknown
    }

/** Whether the signed-in user's sign-in allows both typed posts and private routes, for Settings → Experimental. */
fun experimentalGrant(state: AccountState?): TypedPostsGrant {
    val signedIn = (state as? AccountState.SignedIn)?.takeUnless { it.signingOut } ?: return TypedPostsGrant.Unknown
    val typed = signedIn.typedPostsGranted
    val routes = signedIn.privateRoutesGranted
    return when {
        typed == false || routes == false -> TypedPostsGrant.NotAllowed
        typed == true && routes == true -> TypedPostsGrant.Allowed
        else -> TypedPostsGrant.Unknown
    }
}

/**
 * Leaves the Account page when [navigateBack] actually pops it, clearing any pending write that
 * waited for sign-in; an ignored back press (still entering or already popping) keeps it.
 */
internal fun leaveAccountSignIn(
    writes: WriteController?,
    navigateBack: () -> Boolean,
) {
    if (navigateBack()) writes?.leftSignIn()
}

/**
 * Opens a place row from You or Posts on the map via [accountRowTarget] when [links] is present,
 * or returns null so rows stay non-clickable when map links are unavailable.
 */
internal fun accountPlaceOpener(
    links: AppLinks?,
    writes: WriteController?,
    openOwnPlace: (place: String, point: PlaceRef?) -> Unit,
): ((place: String) -> Unit)? =
    links?.let {
        { place ->
            val normalize: (String) -> String = { writes?.normalize(it) ?: it }
            val (key, point) = accountRowTarget(place, writes?.own?.value ?: OwnData(), normalize)
            openOwnPlace(key, point)
        }
    }

/**
 * Resumes the write waiting for sign-in once signed in: clears any active collection or bookmarks
 * map, pops back to the map, and executes or opens the pending write.
 */
internal fun resumeWriteAfterSignIn(
    controller: WriteController,
    clearShownMapList: () -> Unit,
    popToMap: () -> Unit,
    openWriteDestination: (WriteIntent, WriteTarget) -> Unit,
) {
    val waiting = controller.takeSignInFirst() ?: return
    clearShownMapList()
    popToMap()
    when (waiting.intent) {
        WriteIntent.Save -> {
            controller.save(waiting.target)
        }

        WriteIntent.Tag -> {
            val label = waiting.tagLabel
            if (label != null) {
                controller.tag(waiting.target, label)
            } else {
                controller.requestInlineTag(waiting.target.uri)
            }
        }

        WriteIntent.ConfirmCondition -> {
            val postUri = waiting.confirmPostUri
            val label = waiting.confirmLabel
            if (postUri != null && label != null) {
                controller.toggleConditionConfirmation(waiting.target, postUri, label, toggle = false)
            }
        }

        WriteIntent.Post, WriteIntent.Photo -> {
            controller.requestComposer(waiting.target.uri)
        }

        WriteIntent.SleptHere -> {
            controller.requestComposer(waiting.target.uri, sleptHere = true)
        }

        else -> {
            openWriteDestination(waiting.intent, waiting.target)
        }
    }
}

/**
 * Opens a place from Bookmarks or Account on the map, resolving non-OSM places against downloaded
 * Overture files first while skipping OpenStreetMap links and dropping any late lookup answer if
 * another place or link opened meanwhile.
 */
internal class OwnPlaceOpener(
    private val scope: CoroutineScope,
    private val linkedPlaces: LinkedPlaces?,
    private val mapLinks: MapLinks?,
    private val findOverturePlace: (suspend (uri: String) -> PlaceRef?)?,
) {
    private var job: Job? = null

    fun cancel() {
        job?.cancel()
        job = null
    }

    fun open(
        place: String,
        point: PlaceRef?,
        own: OwnData?,
        pinakes: List<String>,
    ) {
        cancel()
        if (point != null) {
            linkedPlaces?.show(point)
            return
        }
        val lookup = findOverturePlace?.takeIf { osmIdFromUrl(place) == null }
        if (lookup == null) {
            showOrOpen(place, own, pinakes)
            return
        }
        val generation = linkedPlaces?.state?.value?.generation
        job =
            scope.launch {
                val overtureRef = lookup(place)
                if (linkedPlaces != null && linkedPlaces.state.value.generation != generation) return@launch
                if (overtureRef != null) {
                    linkedPlaces?.show(overtureRef)
                } else {
                    showOrOpen(place, own, pinakes)
                }
            }
    }

    private fun showOrOpen(
        place: String,
        own: OwnData?,
        pinakes: List<String>,
    ) {
        val savedPoint = own?.points?.get(place)
        if (mapLinks?.read(place) != null || savedPoint == null) {
            linkedPlaces?.open(place, pinakes)
        } else {
            linkedPlaces?.show(
                PlaceRef(uri = place, name = own.names[place], point = savedPoint, osm = null, source = PlaceSource.Pinakes),
            )
        }
    }
}
