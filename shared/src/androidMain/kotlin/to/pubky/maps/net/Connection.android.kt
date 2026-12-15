package to.pubky.maps.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.StateFlow

@Composable
actual fun rememberConnected(): Boolean {
    val context = LocalContext.current
    val connected = remember(context) { PhoneConnection.connected(context) }
    return connected.collectAsState().value
}

/**
 * The phone's connection for the whole process: one default-network callback, registered the first
 * time anything asks, kept for the process's life (as the app's other network callbacks are).
 */
object PhoneConnection {
    @Volatile
    private var tracker: DefaultNetworkTracker? = null

    /** Whether the phone has a connection. */
    fun connected(context: Context): StateFlow<Boolean> = tracker(context).connected

    /** The same default network as [connected], with whether it is metered: for the region downloads. */
    fun kind(context: Context): StateFlow<NetworkKind> = tracker(context).kind

    private fun tracker(context: Context): DefaultNetworkTracker =
        tracker ?: synchronized(this) {
            tracker ?: follow(context.applicationContext).also { tracker = it }
        }

    private fun follow(context: Context): DefaultNetworkTracker {
        // Without the service nothing can say "no connection": the map then never claims it.
        val connectivity =
            context.getSystemService(ConnectivityManager::class.java)
                ?: return DefaultNetworkTracker(NetworkKind.Unmetered)
        val now = connectivity.activeNetwork?.let(connectivity::getNetworkCapabilities)?.kind() ?: NetworkKind.None
        val tracker = DefaultNetworkTracker(now)
        connectivity.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities,
                ) = tracker.capabilities(
                    network,
                    internet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                    unmetered = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
                )

                override fun onLost(network: Network) = tracker.lost(network)
            },
        )
        return tracker
    }

    private fun NetworkCapabilities.kind(): NetworkKind =
        when {
            !hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) -> NetworkKind.None
            hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) -> NetworkKind.Unmetered
            else -> NetworkKind.Metered
        }
}
