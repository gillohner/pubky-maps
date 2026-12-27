package to.pubky.maps.fuel

import android.content.Context
import kotlinx.coroutines.flow.StateFlow
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.Service
import to.pubky.maps.offline.inflateZlibOrGzip
import to.pubky.maps.search.searchHttpClient
import kotlin.time.Clock

/** Creates the shared Android fuel-price repository cached under `noBackupFilesDir/fuel-prices`. */
fun androidFuelPriceRepository(
    context: Context,
    appVersion: String,
    settings: StateFlow<AppSettings?>,
): FuelPriceRepository =
    FuelPriceRepository(
        source = HttpFuelPriceSource(searchHttpClient(appVersion)),
        cache = FileFuelPriceDiskCache(FileSystem.SYSTEM, context.noBackupFilesDir.toOkioPath() / "fuel-prices"),
        servers = { (settings.value ?: AppSettings()).servers[Service.FuelPrices].map { it.url } },
        gunzip = ::inflateZlibOrGzip,
        nowMillis = { Clock.System.now().toEpochMilliseconds() },
    )
