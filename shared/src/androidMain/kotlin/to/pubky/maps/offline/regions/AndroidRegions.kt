package to.pubky.maps.offline.regions

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Environment
import android.os.StatFs
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import to.pubky.maps.config.Service
import to.pubky.maps.config.SettingsRepository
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
): Regions {
    val internal = { File(context.noBackupFilesDir, "regions").toOkioPath() }
    val removable = { removableFolder(context) }
    val network = androidNetworkKind(context)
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
    return Regions(catalog, downloads, scope, settings.stored, network, removable, ::freeBytes, internal)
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

/**
 * What the phone's default network is for a download, followed for the life of the process: none,
 * one Android counts as metered (mobile data, a hotspot), or one without a data cap.
 */
fun androidNetworkKind(context: Context): StateFlow<NetworkKind> {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val state = MutableStateFlow(currentKind(connectivity))
    connectivity?.registerDefaultNetworkCallback(
        object : ConnectivityManager.NetworkCallback() {
            // The default network as last heard of; Android calls a default-network callback on one thread, in order.
            private var current: Network? = null

            override fun onAvailable(network: Network) {
                current = network
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities,
            ) {
                current = network
                state.value = kindOf(networkCapabilities)
            }

            // Only the default's loss: a late report of the one before must not say "no connection".
            override fun onLost(network: Network) {
                if (network != current) return
                current = null
                state.value = NetworkKind.None
            }
        },
    )
    return state
}

private fun currentKind(connectivity: ConnectivityManager?): NetworkKind {
    val capabilities = connectivity?.activeNetwork?.let(connectivity::getNetworkCapabilities) ?: return NetworkKind.None
    return kindOf(capabilities)
}

internal fun kindOf(capabilities: NetworkCapabilities): NetworkKind =
    when {
        !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> NetworkKind.None
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> NetworkKind.Unmetered
        else -> NetworkKind.Metered
    }
