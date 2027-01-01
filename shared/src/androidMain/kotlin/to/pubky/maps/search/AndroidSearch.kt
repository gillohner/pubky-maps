package to.pubky.maps.search

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.ServerChecker
import to.pubky.maps.config.Service
import to.pubky.maps.fuel.FuelPriceLookup
import to.pubky.maps.offline.OfflinePlaceSearch
import to.pubky.maps.place.ChargerStatusLookup
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.geoUri
import to.pubky.maps.status.ServiceHealth
import java.util.Locale

/**
 * Search for the app process: Photon and Pinakes through the user's server lists in [settings], and
 * the recent searches in the app's no-backup folder, so they never leave the phone, not even in an
 * Android backup. [viewer] is the signed-in user's pubky id (null when signed out), for Pinakes'
 * friends ranking; [health] tracks search's outages in [ServiceHealth] (held apart from the map's
 * notice, since search says outages in its results); [offline] answers
 * from the offline maps' places when Photon cannot be reached; [hours] gives results the opening
 * hours the offline areas keep. The route panel's search for an end asks the same sources. Each Pinakes
 * of the list is asked for its `/v1/info` once in the run ([pinakesShapes]), and one that sends
 * cards in another shape is left out. An Overnight search in view also lists the spots people logged
 * stays on ([staySpots]). Create it once per process.
 */
fun androidSearchServices(
    context: Context,
    scope: CoroutineScope,
    settings: StateFlow<AppSettings?>,
    appVersion: String,
    viewer: () -> String?,
    health: ServiceHealth,
    offline: OfflinePlaceSearch,
    hours: KeptOpeningHours,
    pinakesShapes: PinakesCardShapes,
    overpassFallback: ServerFallback = ServerFallback(backOffOnFailure = true),
    fuelPrices: FuelPriceLookup? = null,
    chargerStatus: ChargerStatusLookup? = null,
    staySpots: StaySpotSource? = null,
): SearchServices {
    val recents =
        DataStoreRecentSearchStore(
            fileSystem = FileSystem.SYSTEM,
            path = context.noBackupFilesDir.toOkioPath() / "recent-searches.json",
            scope = scope,
        )

    fun servers(service: Service): List<String> = (settings.value ?: AppSettings()).servers[service].map { it.url }
    val client = searchHttpClient(appVersion)
    registerSearchAssets { path -> context.assets.open(path).use { it.readBytes() } }
    // At start and when the list changes, off the main thread; nothing waits for it.
    scope.launch {
        CategoryPresets.ensureLoaded()
        CountryLanguages.ensureLoaded()
    }
    scope.launch {
        // The list search uses: the built-in one while the settings file cannot be read.
        pinakesShapes.follow(settings.map { (it ?: AppSettings()).servers[Service.Pinakes].map { entry -> entry.url } }) { server ->
            readPinakesInfo(client, server)
        }
    }
    val phoneLanguages: (SearchArea) -> List<String> = { area ->
        CountryLanguages.languagesForIfLoaded(area.centre, Locale.getDefault().toLanguageTag())
    }
    val search =
        HttpPlaceSearch(
            client = client,
            photonServers = { servers(Service.Photon) },
            pinakesServers = { pinakesShapes.readable(servers(Service.Pinakes)) },
            language = { Locale.getDefault().language },
            overpassServers = { servers(Service.Overpass) },
            overpassFallback = overpassFallback,
            languagesFor = phoneLanguages,
        )
    // The controller's state lives on the main thread; requests run on Ktor's own IO threads.
    val controllerScope = CoroutineScope(scope.coroutineContext + Dispatchers.Main.immediate)

    fun controller(health: ServiceHealth?) =
        SearchController(
            search,
            recents,
            controllerScope,
            viewer = viewer,
            health = health,
            offline = offline,
            hours = hours,
            languagesFor = phoneLanguages,
            defaultChargerPlug = { (settings.value ?: AppSettings()).vehicle.plugKey() },
            preferredFuel = { (settings.value ?: AppSettings()).vehicle.fuelKey() },
            fuelPrices = fuelPrices,
            chargerStatus = chargerStatus,
            vehicleLengthMeters = { (settings.value ?: AppSettings()).vehicle.lengthMeters },
            vehicleHeightMeters = { (settings.value ?: AppSettings()).vehicle.heightMeters },
            staySpots = staySpots,
        )
    // The start search's page covers the map and says itself when search is offline; closing it would
    // also mark search recovered in [health] while the map's own search still fails.
    return SearchServices(
        controller(health),
        recents,
        start = controller(health = null),
        checkPinakes = ServerChecker("Pinakes") { url -> checkPinakesServer(client, url) },
        pinakesShapes = pinakesShapes,
        alongRoute =
            AlongRouteSearch(
                search,
                offline,
                hours,
                viewer,
                phoneLanguages,
                fuelPrices = fuelPrices,
                chargerStatus = chargerStatus,
                vehicleLengthMeters = { (settings.value ?: AppSettings()).vehicle.lengthMeters },
                vehicleHeightMeters = { (settings.value ?: AppSettings()).vehicle.heightMeters },
                preferredFuel = { (settings.value ?: AppSettings()).vehicle.fuelKey() },
            ),
        geocodeStop = { query, area ->
            val top = (search.photon(query, area) as? SourceAnswer.Answered)?.value?.firstOrNull()
            top?.let {
                PlaceRef(
                    uri = it.osm?.url ?: geoUri(it.point),
                    name = it.title,
                    point = it.point,
                    osm = it.osm,
                    source = PlaceSource.Photon,
                    address = it.address,
                )
            }
        },
    )
}
