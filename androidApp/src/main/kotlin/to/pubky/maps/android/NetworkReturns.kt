package to.pubky.maps.android

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/**
 * Calls [onBack] when the phone's default network may reach the internet again: when a network
 * becomes the default ([onAvailable]), and when Android has checked that one reaches the internet
 * ([NetworkCapabilities.NET_CAPABILITY_VALIDATED], which often comes a moment after it is the
 * default, so a send tried at [onAvailable] can still fail).
 *
 * The network that was already the default when the callback was registered ([initialNetwork], with
 * [initialValidated]) is not counted as a return: Android reports it right after registration, and
 * counting it at start would double the start-up restore when the homeserver is unreachable. It
 * still fires if it was not yet validated and gains validation later, or if it is lost and
 * reconnects later.
 *
 * Only the change to validated counts: Android reports the capabilities again on every change of
 * signal strength or bandwidth, and each report must not send the writes again.
 */
internal class NetworkReturns(
    initialNetwork: Network? = null,
    initialValidated: Boolean = false,
    private val onBack: () -> Unit,
) : ConnectivityManager.NetworkCallback() {
    // The initial default network before its first report; cleared once seen, replaced or lost.
    private var initialDefault: Network? = initialNetwork

    // The default network as last validated. A default-network callback hears only about the
    // current default (Android calls it on one thread, in order), so a new default starts over.
    private var validated: Network? = if (initialValidated) initialNetwork else null

    override fun onAvailable(network: Network) {
        if (network == initialDefault) {
            initialDefault = null
            return
        }
        initialDefault = null
        validated = null
        onBack()
    }

    override fun onCapabilitiesChanged(
        network: Network,
        networkCapabilities: NetworkCapabilities,
    ) {
        if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
            if (network == validated) return
            validated = network
            onBack()
        } else if (network == validated) {
            validated = null
        }
    }

    override fun onLost(network: Network) {
        if (network == initialDefault) initialDefault = null
        if (network == validated) validated = null
    }
}

/**
 * Registers a [NetworkReturns] callback for the default network, skipping the initial report for
 * the network that is already active (and already validated, if it is) at registration time.
 */
internal fun registerNetworkReturns(
    connectivity: ConnectivityManager,
    onBack: () -> Unit,
): NetworkReturns {
    val active = connectivity.activeNetwork
    val validated =
        active
            ?.let(connectivity::getNetworkCapabilities)
            ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    return NetworkReturns(initialNetwork = active, initialValidated = validated, onBack = onBack).also {
        connectivity.registerDefaultNetworkCallback(it)
    }
}
