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
 * state drives the offline icon in the search bar, the map's notices and the region download chip.
 */
@Composable
expect fun rememberConnected(): Boolean

/**
 * Follows the reports of a default-network callback: the latest default network's capabilities
 * say whether there is a connection, and only the loss of that network takes it away (a late loss
 * of the network before must not say "no connection"). [network] is the platform's network handle.
 */
class DefaultNetworkTracker(
    connected: Boolean,
) {
    private val state = MutableStateFlow(connected)
    private var current: Any? = null

    val connected: StateFlow<Boolean> = state.asStateFlow()

    /** The default network's capabilities, with or without the internet capability. */
    fun capabilities(
        network: Any,
        internet: Boolean,
    ) {
        current = network
        state.value = internet
    }

    fun lost(network: Any) {
        if (network != current) return
        current = null
        state.value = false
    }
}
