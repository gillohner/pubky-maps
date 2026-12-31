package to.pubky.maps.place

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DeparturesApi
import to.pubky.maps.config.Service
import to.pubky.maps.config.SettingsRepository
import to.pubky.maps.config.phoneDistanceUnit
import to.pubky.maps.fuel.FuelPriceLookup
import to.pubky.maps.map.HttpTileProbe
import to.pubky.maps.map.MapPlacesLayer
import to.pubky.maps.map.StyleIcons
import to.pubky.maps.map.TileLayers
import to.pubky.maps.offline.KeptPubkyPlaces
import to.pubky.maps.offline.LocalMapFiles
import to.pubky.maps.osm.OsmNoteAuth
import to.pubky.maps.osm.SqlNoteOutbox
import to.pubky.maps.osm.SqlOsmEditOutbox
import to.pubky.maps.osm.db.NoteOutboxDatabase
import to.pubky.maps.osm.osmHttpClient
import to.pubky.maps.osm.settingsNoteController
import to.pubky.maps.osm.settingsOsmEditController
import to.pubky.maps.place.db.OverpassCacheDatabase
import to.pubky.maps.place.db.PlaceCacheDatabase
import to.pubky.maps.routing.BootTime
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.HttpRouting
import to.pubky.maps.routing.HttpTransitRouting
import to.pubky.maps.routing.routingHttpClient
import to.pubky.maps.routing.transitHttpClient
import to.pubky.maps.search.CountryLanguages
import to.pubky.maps.search.PinakesLimits
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.searchHttpClient
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.typed.androidTypedServices
import java.io.File
import java.util.Locale

/** What typed posts' reads need beyond the place services: the Rust core and the account. */
class TypedPostsInputs(
    val core: suspend () -> to.pubky.maps.core.PubkyMapsCore,
    val account: kotlinx.coroutines.flow.Flow<to.pubky.maps.account.AccountState>,
    /** The user's typed posts whose delete the homeserver confirmed. */
    val deleted: kotlinx.coroutines.flow.Flow<Set<String>>,
)

/**
 * Place pages for the app process: Pinakes and Nexus through the user's server lists in [settings],
 * the place cache in the no-backup folder (never in an Android backup), and the Pubky places layer.
 * [viewer] is the signed-in user's pubky id, null when signed out; [health] gets the layer's Pinakes
 * outages for the map's notice; the layer shows the Pubky places of the offline areas
 * ([offline]) when Pinakes cannot be reached, and a page their tags when Nexus cannot; a page with
 * no address names its district and town from the offline areas' labels ([localities]), a page
 * with no card shows the OSM details the offline areas keep ([details]), and directions to a place
 * come from the Valhalla servers of the list, and notes about a place go to the OpenStreetMap API
 * servers of the list (a note no server could be reached for waits in the no-backup folder until the
 * phone is online, and goes only to the list read from the phone, never the built-in one used while
 * the settings file cannot be opened); the Pubky places the base map has as points of interest take its own icons from
 * the map style's files, and a page shows the street-level photos of its place from the Panoramax
 * servers of the list, which also draw where they have photos on the map when the user turns that
 * layer on, and a public transport stop's page its next departures from the timetable servers of the
 * list, and the Bitcoin layer BTC Map's places from the servers of its list, kept in the no-backup
 * folder, and the wheelchair access and vegan layers the places in view from the Overpass list. Create it once per process.
 */
fun androidPlaceServices(
    context: Context,
    scope: CoroutineScope,
    settings: SettingsRepository,
    appVersion: String,
    viewer: () -> String?,
    health: ServiceHealth,
    offline: KeptPubkyPlaces,
    localities: OfflineLocality,
    details: KeptPlaceDetails,
    /**
     * Typed posts (experimental): the Rust core that reads homeservers and the account it reads for;
     * null where there are none. They ask nothing while their switch is off.
     */
    typed: TypedPostsInputs? = null,
    /** The map files on the phone (the downloaded regions' style), read for their icons instead of a server. */
    localMapFiles: () -> LocalMapFiles? = { null },
    /** The Pinakes servers of a list the app can read (see [to.pubky.maps.search.PinakesCardShapes]). */
    readablePinakes: (List<String>) -> List<String> = { it },
    /** What each Pinakes said it takes in one request (see [to.pubky.maps.search.PinakesCardShapes.limitsOf]). */
    pinakesLimits: (server: String) -> PinakesLimits? = { null },
    /** The kinds of link each Pinakes said it reads on demand (see [to.pubky.maps.search.PinakesCardShapes.resolvesOf]). */
    pinakesResolves: (server: String) -> Set<String>? = { null },
    /** Kept wheelchair places of the downloaded regions and custom areas, drawn without a connection. */
    wheelchairOffline: KeptWheelchairPlaces? = null,
    /** Kept OpenStreetMap bitcoin places of the downloaded regions and custom areas, drawn without a connection. */
    bitcoinOffline: KeptBitcoinOsmPlaces? = null,
    /** Kept vegan places of the downloaded regions and custom areas, drawn without a connection. */
    veganOffline: KeptVeganPlaces? = null,
    /** Kept motorhome places of the downloaded regions and custom areas, drawn without a connection. */
    motorhomeOffline: KeptMotorhomePlaces? = null,
    /** Rust core for direct followed-homeserver fallback when Pinakes and Nexus are unreachable. */
    core: (suspend () -> to.pubky.maps.core.PubkyMapsCore)? = typed?.core,
    /** Looks up a bookmarked or collected Overture place in downloaded regions by target URI. */
    findOverturePlace: (suspend (uri: String) -> PlaceRef?)? = null,
    /** Optional URL rewrite used only by benchmark builds to probe fixture tiles behind built-in entries. */
    tileUrlRewrite: ((String) -> String?)? = null,
    /** Current OpenStreetMap OAuth 2 bearer credentials for signed-in notes, if any. */
    osmAuth: suspend () -> OsmNoteAuth? = { null },
    /** Notifies the OpenStreetMap account controller when a token is rejected with 401. */
    onOsmUnauthorized: (String) -> Unit = {},
    /** Shared Overpass fallback across map layers, category search and offline details. */
    overpassFallback: ServerFallback = ServerFallback(backOffOnFailure = true),
    /** Shared European fuel-price repository across place pages and search. */
    fuelPrices: FuelPriceLookup? = null,
    /** Shared live EV charger availability lookup (NDW Netherlands). */
    chargerStatus: ChargerStatusLookup? = null,
): PlaceServices {
    fun servers(service: Service): List<String> = (settings.settings.value ?: AppSettings()).servers[service].map { it.url }
    scope.launch { CountryLanguages.ensureLoaded() }
    val client = searchHttpClient(appVersion)
    val data =
        HttpPlaceData(
            client = client,
            pinakesServers = { readablePinakes(servers(Service.Pinakes)) },
            nexusServers = { servers(Service.Nexus) },
            pinakesLimits = pinakesLimits,
            pinakesResolves = pinakesResolves,
        )
    val driver = AndroidSqliteDriver(PlaceCacheDatabase.Schema, context, File(context.noBackupFilesDir, "place-cache.db").path)
    val placeCache = SqlPlaceCache(driver)
    // State lives on the main thread; requests run on Ktor's own threads, the cache on IO.
    val main = CoroutineScope(scope.coroutineContext + Dispatchers.Main.immediate)
    val followed =
        core?.let { coreProvider ->
            FollowedPlaceIndex(
                reader = { UniffiFollowedPlaceReader(coreProvider) },
                scope = main,
                io = Dispatchers.IO,
                knownPoint = { uri ->
                    runCatching {
                        val snap = placeCache.read(uri) ?: return@runCatching null
                        val point = snap.card?.point ?: return@runCatching null
                        KnownPlacePoint(point = point, name = snap.card.name, type = snap.card.type, category = snap.card.category)
                    }.getOrNull()
                },
            )
        }
    val overpassMutex = Mutex()
    val overpassCache =
        SqlOverpassCellStore(
            AndroidSqliteDriver(
                schema = OverpassCacheDatabase.Schema,
                context = context,
                name = File(context.noBackupFilesDir, "overpass-cache.db").path,
                callback =
                    object : AndroidSqliteDriver.Callback(OverpassCacheDatabase.Schema) {
                        override fun onConfigure(db: SupportSQLiteDatabase) {
                            db.enableWriteAheadLogging()
                        }
                    },
            ),
        )
    val wheelchair =
        WheelchairLayer(
            OverpassWheelchair(client, fallback = overpassFallback),
            main,
            health,
            offline = wheelchairOffline,
            diskCache = overpassCache.wheelchair(),
            requestMutex = overpassMutex,
            onTryAgain = overpassFallback::clearErrorCooldowns,
        )
    val vegan =
        VeganLayer(
            OverpassVegan(client, fallback = overpassFallback),
            main,
            health,
            offline = veganOffline,
            diskCache = overpassCache.vegan(),
            requestMutex = overpassMutex,
            onTryAgain = overpassFallback::clearErrorCooldowns,
        )
    val motorhomes =
        MotorhomeLayer(
            OverpassMotorhomes(client, fallback = overpassFallback),
            main,
            health,
            offline = motorhomeOffline,
            diskCache = overpassCache.motorhomes(),
            requestMutex = overpassMutex,
            onTryAgain = overpassFallback::clearErrorCooldowns,
        )
    val trailConditions =
        TrailConditionsLayer(
            OverpassTrailConditions(client, fallback = overpassFallback),
            main,
            health,
            diskCache = overpassCache.trailConditions(),
            requestMutex = overpassMutex,
            onTryAgain = overpassFallback::clearErrorCooldowns,
        )
    val transitOverpass =
        TransitOverpassLayer(
            OverpassTransit(client, fallback = overpassFallback),
            main,
            health,
            diskCache = overpassCache.transit(),
            routeDiskCache = overpassCache.transitRoutes(),
            requestMutex = overpassMutex,
            onTryAgain = overpassFallback::clearErrorCooldowns,
        )
    val foraging = ForagingLayer(HttpOpenMeteo(client), main, health, regionSource = HttpForagingRegionSource(client))
    val foragingForests =
        ForagingForestLayer(
            OverpassForagingForests(client, fallback = overpassFallback),
            main,
            health,
            diskCache = overpassCache.foragingForests(),
            requestMutex = overpassMutex,
            onTryAgain = overpassFallback::clearErrorCooldowns,
        )
    val foragingFinds =
        ForagingFindLayer(
            HttpForagingFindSource(client, { readablePinakes(servers(Service.Pinakes)) }, pinakesLimits),
            main,
            viewsSource = { uris -> data.views(uris, viewer = null) },
        )
    val transitRouting =
        HttpTransitRouting(
            transitHttpClient(appVersion),
            servers = { servers(Service.PublicTransport) },
            swissServers = {
                (settings.settings.value ?: AppSettings())
                    .servers[Service.Departures]
                    .filter { it.departuresApi == DeparturesApi.TransportApi }
                    .map { it.url }
            },
            extraTripServers = {
                (settings.settings.value ?: AppSettings())
                    .servers[Service.Departures]
                    .filter { (it.departuresApi ?: DeparturesApi.Motis) == DeparturesApi.Motis }
                    .map { it.url }
            },
        )
    val departuresSource =
        HttpDepartures.withExtraMotisServers(
            departuresHttpClient(appVersion),
            servers = { (settings.settings.value ?: AppSettings()).servers[Service.Departures] },
            extraMotisServers = { servers(Service.PublicTransport) },
        )
    val osmHttp = osmHttpClient(appVersion)
    val noteDriver = AndroidSqliteDriver(NoteOutboxDatabase.Schema, context, File(context.noBackupFilesDir, "note-outbox.db").path)
    val osmEdits =
        settingsOsmEditController(
            osmHttp,
            appVersion,
            settings,
            main,
            outbox = SqlOsmEditOutbox(noteDriver),
            io = Dispatchers.IO,
            osmAuth = osmAuth,
            onOsmUnauthorized = onOsmUnauthorized,
        )
    return PlaceServices(
        pages =
            PlacePageController(
                data,
                placeCache,
                main,
                kept = offline,
                viewer = viewer,
                localities = localities,
                // A place the wheelchair access, vegan or trail conditions layer drew says so when its card has no OSM details.
                details =
                    object : KeptPlaceDetails {
                        override fun detailsOf(osm: to.pubky.maps.links.OsmId): KeptDetails? =
                            mergeKeptDetails(
                                details.detailsOf(osm),
                                wheelchair.detailsOf(osm),
                                vegan.detailsOf(osm),
                                trailConditions.detailsOf(osm),
                                motorhomes.detailsOf(osm),
                            )

                        override fun detailsOfOverture(
                            overtureId: String,
                            point: to.pubky.maps.links.GeoPoint?,
                        ): KeptDetails? = details.detailsOfOverture(overtureId, point)
                    },
                wikipedia = HttpWikipedia(client, { servers(Service.Wikipedia) }),
                wikivoyage = HttpWikipedia(client, { servers(Service.Wikivoyage) }, site = WikiSite.Wikivoyage),
                mangrove = HttpMangrove(client, { servers(Service.Mangrove) }),
                language = { Locale.getDefault().language },
                followed = followed,
                localOsmEdits = osmEdits.localEdits,
                onLocalOsmEditCheck = osmEdits::reconcileWithCard,
                localCreatedOsmPlaces = osmEdits.localCreatedPlaces,
                fuelPrices = fuelPrices,
                chargerStatus = chargerStatus,
            ),
        layer = MapPlacesLayer(data, main, health = health, offline = offline, followed = followed, viewer = viewer),
        data = data,
        directions =
            DirectionsController(
                HttpRouting(
                    routingHttpClient(appVersion),
                    servers = { servers(Service.Valhalla) },
                    units = { (settings.settings.value ?: AppSettings()).distance.resolve(phoneDistanceUnit()) },
                    vehicle = { (settings.settings.value ?: AppSettings()).vehicle },
                ),
                main,
                health = health,
                transit = transitRouting,
                vehicle = { (settings.settings.value ?: AppSettings()).vehicle },
                cameraRulesByCountry = { (settings.settings.value ?: AppSettings()).cameraRulesByCountry },
                bootTime = BootTime,
                cameraWarnings = { (settings.settings.value ?: AppSettings()).cameraWarnings },
            ),
        notes =
            settingsNoteController(
                osmHttp,
                settings,
                main,
                outbox = SqlNoteOutbox(noteDriver),
                io = Dispatchers.IO,
                osmAuth = osmAuth,
                onOsmUnauthorized = onOsmUnauthorized,
            ),
        osmEdits = osmEdits,
        styleIcons = StyleIcons(client, localMapFiles),
        streetPhotos = StreetPhotosController(HttpPanoramax(client, servers = { servers(Service.Panoramax) }), main, health),
        streetPhotoLayer = StreetPhotoLayer(HttpStreetPhotoTiles(client), main, health),
        streetWalk = StreetWalk(HttpStreetWalk(client, servers = { servers(Service.Panoramax) }), main),
        tileLayers = TileLayers(HttpTileProbe(client, tileUrlRewrite), main, health),
        departures =
            DeparturesController(
                departuresSource,
                main,
                health,
                cacheKey = { (settings.settings.value ?: AppSettings()).servers[Service.Departures] },
                transit = transitRouting,
                findMotisTrip = departuresSource::findMotisTrip,
            ),
        bitcoin =
            BitcoinLayer(
                HttpBtcMap(client),
                FileBitcoinPlaces(File(context.noBackupFilesDir, "bitcoin-places.json")),
                main,
                health,
                offline = bitcoinOffline,
            ),
        wheelchair = wheelchair,
        vegan = vegan,
        motorhomes = motorhomes,
        trailConditions = trailConditions,
        transitOverpass = transitOverpass,
        foraging = foraging,
        foragingForests = foragingForests,
        foragingFinds = foragingFinds,
        typed =
            typed?.let {
                androidTypedServices(
                    context = context,
                    main = main,
                    core = it.core,
                    account = it.account,
                    deleted = it.deleted,
                    settings = settings,
                    client = client,
                    followed = followed,
                    people = data::people,
                )
            },
        findOverturePlace = findOverturePlace,
        health = health,
        fuelPrices = fuelPrices,
    )
}
