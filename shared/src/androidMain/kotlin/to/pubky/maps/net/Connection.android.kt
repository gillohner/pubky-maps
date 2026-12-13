package to.pubky.maps.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow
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
    private var state: StateFlow<Boolean>? = null

    fun connected(context: Context): StateFlow<Boolean> =
        state ?: synchronized(this) {
            state ?: follow(context.applicationContext).also { state = it }
        }

    private fun follow(context: Context): StateFlow<Boolean> {
        // Without the service nothing can say "no connection": the map then never claims it.
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return MutableStateFlow(true)
        val now = connectivity.activeNetwork?.let(connectivity::getNetworkCapabilities)?.hasInternet() ?: false
        val tracker = DefaultNetworkTracker(now)
        connectivity.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(
                    network: Network,
                    networkCapabilities: NetworkCapabilities,
                ) = tracker.capabilities(network, networkCapabilities.hasInternet())

                override fun onLost(network: Network) = tracker.lost(network)
            },
        )
        return tracker.connected
    }

    private fun NetworkCapabilities.hasInternet(): Boolean = hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}
