package to.pubky.maps.offline.regions

import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import to.pubky.maps.config.Service
import to.pubky.maps.config.SettingsRepository
import to.pubky.maps.net.NetworkKind
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.net.PhoneConnection
import to.pubky.maps.offline.inflateZlibOrGzip
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import to.pubky.maps.update.SignatureVerifier
import java.io.File

private const val TAG = "PubkyMapsRegions"

/**
 * The offline regions of the process; create them once.
 *
 * The packs and the list of them are kept in `regions/` of the app's no-backup folder (they are
 * large and can be downloaded again), or, for a region the user chose to keep there, in the app's
 * own folder on the phone's removable storage. Both are the app's own storage: no permission is
 * needed, and Android removes them with the app. The list of regions is taken only when signed
 * with one of [trustedKeys] (Ed25519 public keys), checked by [verifier]. [allowLocalHttp] (debug
 * builds) also takes a list and files from a server on the phone itself, for the emulator test.
 */
fun androidRegions(
    context: Context,
    scope: CoroutineScope,
    settings: SettingsRepository,
    appVersion: String,
    trustedKeys: () -> List<ByteArray>,
    verifier: SignatureVerifier,
    allowLocalHttp: Boolean = false,
    health: ServiceHealth? = null,
): Regions {
    val internal = { File(context.noBackupFilesDir, "regions").toOkioPath() }
    val removable = { removableFolder(context) }
    // The one connection state of the app (net/Connection.kt), with whether the network is metered.
    val network = PhoneConnection.kind(context)
    val client by lazy { regionHttpClient(appVersion) }
    val wifiOnly = settings.stored.map { it.regionsWifiOnly }.stateIn(scope, SharingStarted.Eagerly, true)
    // The addresses of the list as the user has them: a region's files are asked for beside each.
    val mirrors =
        settings.stored
            .map { stored -> stored.servers[Service.Regions].map { it.url } }
            .stateIn(scope, SharingStarted.Eagerly, emptyList())
    val catalog =
        RegionCatalog(
            fileSystem = FileSystem.SYSTEM,
            keptFile = { internal() / "manifest.json" },
            fetch = { url -> fetchManifest(client, url) },
            trustedKeys = trustedKeys,
            verifier = verifier,
            allowLocalHttp = allowLocalHttp,
        )
    val downloads =
        RegionDownloads(
            fileSystem = FileSystem.SYSTEM,
            internalFolder = internal,
            external = removable,
            scope = scope,
            fetch = HttpRegionFetch { client },
            network = network,
            wifiOnly = wifiOnly,
            freeSpace = ::freeBytes,
            mirrors = { mirrors.value },
        )
    // Made below; the map files read its boundaries once they are there.
    var regions: Regions? = null
    val rangeFetch = HttpRegionRangeFetch { client }
    val mapFiles =
        RegionMapFiles(
            phone = downloads.state,
            pathOf = downloads::pathOf,
            asset = { path -> runCatching { context.assets.open("regions/$path").use { it.readBytes() } }.getOrNull() },
            open = { path -> PmtilesArchive.open(FileSystem.SYSTEM, path, ::inflateZlibOrGzip) },
            boundaries = { regions?.boundaries?.value },
            catalog = catalog.state,
            canFetchOnline = { network.value != NetworkKind.None && !OfflineMode.on },
            fetchRemoteRange = { file, offset, length -> rangeFetch.readRange(file, mirrors.value, offset, length) },
            fetchRemoteRangeWithSource = { file, offset, length -> rangeFetch.readRangeWithSource(file, mirrors.value, offset, length) },
            inflate = ::inflateZlibOrGzip,
            onClearTransitFailures = { rangeFetch.clearFailures() },
            onTransitFormatError = { file, url -> if (url != null) rangeFetch.rejectMirror(file, url) },
        )
    health?.whenTriedAgain(ServicePart.MapLayers) {
        if (!mapFiles.transitRemoteFailed.value) {
            false
        } else {
            mapFiles.requestTransitRetry()
            true
        }
    }
    // The boundaries file is a few MB at most unpacked (Europe's: 1.7 MB).
    val boundaries = Regions.BoundariesFile(FileSystem.SYSTEM, { url -> fetchManifest(client, url) }, { inflateZlibOrGzip(it, 64 shl 20) })
    return Regions(
        catalog,
        downloads,
        scope,
        settings.stored,
        network,
        removable,
        ::freeBytes,
        internal,
        mapFiles = mapFiles,
        boundariesFile = boundaries,
    ).also { regions = it }
}

/**
 * The app's folder for regions on removable storage (an SD card), or null when the phone has none
 * or it is not in. The phone's built-in "external" storage is the same disk as the internal one,
 * so it is not offered. Reads the disk.
 */
private fun removableFolder(context: Context): Path? =
    runCatching {
        context
            .getExternalFilesDirs(null)
            .filterNotNull()
            .firstOrNull {
                Environment.isExternalStorageRemovable(it) &&
                    Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED
            }?.let { File(it, "regions").toOkioPath() }
    }.getOrNull()

/** The bytes free for the app on the volume of [folder] (or of the nearest folder above it that exists). */
private suspend fun freeBytes(folder: Path): Long? =
    withContext(Dispatchers.IO) {
        var existing: File? = folder.toFile()
        while (existing != null && !existing.exists()) existing = existing.parentFile
        runCatching { existing?.let { StatFs(it.path).availableBytes } }
            .onFailure { Log.w(TAG, "The free space for regions could not be read", it) }
            .getOrNull()
    }
