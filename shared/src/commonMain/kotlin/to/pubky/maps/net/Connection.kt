package to.pubky.maps.net

import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the phone has a connection. "Without a connection" means one thing everywhere: Android
 * has no default network, or its default network has no internet capability
 * (`NET_CAPABILITY_INTERNET`). It is not whether Android validated that network: behind a captive
 * portal, or with every server of a list failing, the phone counts as connected, and a list whose
 * servers all fail is a missing part of the app (`ServiceHealth`), not "no connection". This one
 * state drives the offline icon in the search bar, the map's notices, the region download chip
 * and the region downloads ([NetworkKind], from the same callback).
 */
@Composable
expect fun rememberConnected(): Boolean

/**
 * What the phone's default network is: none (no connection, as above), one Android counts as
 * metered (mobile data, a hotspot), or one without a data cap. The map reads only whether there is
 * a connection; the region downloads read whether it is metered too, from the same network.
 */
enum class NetworkKind {
    None,

    /** A network Android counts as metered: mobile data, a hotspot. */
    Metered,

    /** Wi-Fi or another network without a data cap. */
    Unmetered,
}

/**
 * Follows the reports of a default-network callback: the latest default network's capabilities
 * say whether there is a connection and whether it is metered, and only the loss of that network
 * takes it away (a late loss of the network before must not say "no connection"). [network] is the
 * platform's network handle. [kind] and [connected] are one state: [connected] is [kind] not
 * [NetworkKind.None].
 */
class DefaultNetworkTracker(
    kind: NetworkKind,
) {
    private val kindState = MutableStateFlow(kind)
    private val connectedState = MutableStateFlow(kind != NetworkKind.None)
    private var current: Any? = null

    val kind: StateFlow<NetworkKind> = kindState.asStateFlow()
    val connected: StateFlow<Boolean> = connectedState.asStateFlow()

    /** The default network's capabilities: with or without the internet capability, without a data cap or not. */
    fun capabilities(
        network: Any,
        internet: Boolean,
        unmetered: Boolean = false,
    ) {
        current = network
        set(
            when {
                !internet -> NetworkKind.None
                unmetered -> NetworkKind.Unmetered
                else -> NetworkKind.Metered
            },
        )
    }

    fun lost(network: Any) {
        if (network != current) return
        current = null
        set(NetworkKind.None)
    }

    private fun set(kind: NetworkKind) {
        kindState.value = kind
        connectedState.value = kind != NetworkKind.None
    }
}
