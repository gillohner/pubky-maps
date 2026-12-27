package to.pubky.maps.fuel

import android.content.Context
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeoutOrNull
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.Service
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.offline.OfflinePlaceSearch
import to.pubky.maps.offline.inflateZlibOrGzip
import to.pubky.maps.place.GeoBox
import to.pubky.maps.search.NearbyOsmFuelLookup
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.searchHttpClient
import kotlin.math.PI
import kotlin.math.cos
import kotlin.time.Clock

private const val NEARBY_FUEL_METERS = 350.0
private const val NEARBY_OVERPASS_TIMEOUT_MS = 3_000L

/** Creates the shared Android fuel-price repository cached under `noBackupFilesDir/fuel-prices`. */
fun androidFuelPriceRepository(
    context: Context,
    appVersion: String,
    settings: StateFlow<AppSettings?>,
    offline: OfflinePlaceSearch? = null,
    overpassFallback: ServerFallback? = null,
): FuelPriceRepository {
    val client = searchHttpClient(appVersion)
    val overpassLookup =
        overpassFallback?.let { fb ->
            NearbyOsmFuelLookup(
                client = client,
                fallback = fb,
                servers = { (settings.value ?: AppSettings()).servers[Service.Overpass].map { it.url } },
            )
        }
    val fuelTags = listOf(OsmTag("amenity", "fuel"))
    return FuelPriceRepository(
        source = HttpFuelPriceSource(client),
        cache = FileFuelPriceDiskCache(FileSystem.SYSTEM, context.noBackupFilesDir.toOkioPath() / "fuel-prices"),
        servers = { (settings.value ?: AppSettings()).servers[Service.FuelPrices].map { it.url } },
        gunzip = ::inflateZlibOrGzip,
        nowMillis = { Clock.System.now().toEpochMilliseconds() },
        nearbyOsmFuelStations = { point ->
            val dLat = NEARBY_FUEL_METERS / 111_320.0
            val dLon = NEARBY_FUEL_METERS / (111_320.0 * cos(point.lat * PI / 180.0).coerceAtLeast(0.1))
            val box =
                GeoBox(
                    west = (point.lon - dLon).coerceAtLeast(-180.0),
                    south = (point.lat - dLat).coerceAtLeast(-89.9),
                    east = (point.lon + dLon).coerceAtMost(180.0),
                    north = (point.lat + dLat).coerceAtMost(89.9),
                )
            val area = SearchArea(centre = point, zoom = 16.0, halfDiagonalMeters = NEARBY_FUEL_METERS, view = box)
            val offlineHits =
                offline?.searchCategory(fuelTags, area).orEmpty().map {
                    OsmFuelCandidate(
                        key = it.osm?.url ?: "pt:${it.point.lat},${it.point.lon}",
                        point = it.point,
                        name = it.name,
                        brand = it.facts["brand"],
                        operator = it.facts["operator"],
                    )
                }
            val onlineHits =
                if (!OfflineMode.on && overpassLookup != null) {
                    withTimeoutOrNull(NEARBY_OVERPASS_TIMEOUT_MS) {
                        runCatching { overpassLookup.findNear(point) }.getOrDefault(emptyList())
                    }.orEmpty()
                } else {
                    emptyList()
                }
            (onlineHits + offlineHits).distinctBy { it.key }
        },
    )
}
