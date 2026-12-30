package to.pubky.maps.fuel

import android.content.Context
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.Service
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.OfflinePlaceSearch
import to.pubky.maps.offline.inflateZlibOrGzip
import to.pubky.maps.place.spatialExpandBox
import to.pubky.maps.search.NEARBY_OSM_STATION_METERS
import to.pubky.maps.search.NearbyOsmCategoryLookup
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchCategory
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.searchHttpClient
import kotlin.time.Clock

private const val NEARBY_OVERPASS_TIMEOUT_MS = 3_000L

/** Queries offline maps + Overpass (with 3 s timeout) for OpenStreetMap places near [point] for 1-to-1 matching. */
internal suspend fun findNearbyOsmPlaces(
    point: GeoPoint,
    category: SearchCategory,
    offline: OfflinePlaceSearch?,
    overpassLookup: NearbyOsmCategoryLookup?,
): List<OfflinePlace> {
    val box = spatialExpandBox(point, NEARBY_OSM_STATION_METERS)
    val area = SearchArea(centre = point, zoom = 16.0, halfDiagonalMeters = NEARBY_OSM_STATION_METERS, view = box)
    val offlineHits = offline?.searchCategory(category.tags, area).orEmpty()
    val onlineHits =
        if (!OfflineMode.on && overpassLookup != null) {
            withTimeoutOrNull(NEARBY_OVERPASS_TIMEOUT_MS) {
                runCatching { overpassLookup.findNear(point) }.getOrDefault(emptyList())
            }.orEmpty()
        } else {
            emptyList()
        }
    return (onlineHits + offlineHits).distinctBy { it.osm?.url ?: "pt:${it.point.lat},${it.point.lon}" }
}

/** Creates the shared Android fuel-price repository cached under `noBackupFilesDir/fuel-prices`. */
fun androidFuelPriceRepository(
    context: Context,
    appVersion: String,
    settings: StateFlow<AppSettings?>,
    // The fuel-price servers' pauses; the caller clears their error pauses when the connection returns.
    fuelPriceFallback: ServerFallback,
    offline: OfflinePlaceSearch? = null,
    overpassFallback: ServerFallback? = null,
    hasNetwork: () -> Boolean = { true },
): FuelPriceRepository {
    val client = searchHttpClient(appVersion)
    val fuelCategory = SearchCategory(tags = listOf(OsmTag("amenity", "fuel")), kind = PlaceKind.Fuel, allowsUnnamed = true)
    val overpassLookup =
        overpassFallback?.let { fb ->
            NearbyOsmCategoryLookup(
                client = client,
                fallback = fb,
                servers = { (settings.value ?: AppSettings()).servers[Service.Overpass].map { it.url } },
                category = fuelCategory,
            )
        }
    return FuelPriceRepository(
        source = HttpFuelPriceSource(client, fuelPriceFallback),
        cache = FileFuelPriceDiskCache(FileSystem.SYSTEM, context.noBackupFilesDir.toOkioPath() / "fuel-prices"),
        servers = { (settings.value ?: AppSettings()).servers[Service.FuelPrices].map { it.url } },
        gunzip = ::inflateZlibOrGzip,
        nowMillis = { Clock.System.now().toEpochMilliseconds() },
        hasNetwork = hasNetwork,
        nearbyOsmFuelStations = { point ->
            findNearbyOsmPlaces(point, fuelCategory, offline, overpassLookup).map {
                OsmFuelCandidate(
                    key = it.osm?.url ?: "pt:${it.point.lat},${it.point.lon}",
                    point = it.point,
                    name = it.name,
                    brand = it.facts["brand"],
                    operator = it.facts["operator"],
                )
            }
        },
    )
}
