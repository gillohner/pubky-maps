package to.pubky.maps.net

import io.ktor.client.plugins.api.createClientPlugin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import okio.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Offline mode for the whole process: while [on], the app asks no server for the map, search,
 * places, routes, notes or place details; it uses what is on the phone. (The Rust core, which signs
 * in, writes and reads homeservers, is not held back.) Until the setting is read at the start the
 * gate is open; the map waits for the settings anyway. The app sets it from the user's setting
 * (`AppSettings.offlineMode`) as soon as the settings are read, and every HTTP client of those
 * services carries [OfflineModeGate], which refuses a request before it leaves the phone. The map's
 * own requests are refused by its resource provider ([to.pubky.maps.offline.OfflineMapResources]).
 *
 * Region downloads, which the user starts, and the region list's updates on Wi-Fi are not gated:
 * keeping the regions current is what makes the mode usable.
 */
object OfflineMode {
    private val state = MutableStateFlow(false)
    private val known = MutableStateFlow(false)

    /** Whether Offline mode is on; read on any thread, for every request. */
    val on: Boolean get() = state.value

    fun set(on: Boolean) {
        state.value = on
        known.value = true
    }

    /**
     * Waits until the setting was read from the phone ([set]), at most [timeout]; for what runs by
     * itself at the start, such as the update check, which must not go out before it is known.
     */
    suspend fun awaitKnown(timeout: Duration = 5.seconds) {
        withTimeoutOrNull(timeout) { known.first { it } }
    }

    /**
     * Waits until Offline mode is off, at most [timeout]: the user's switch reaches the gate a moment
     * after it is stored, and what is asked again because of it must not be refused once more.
     */
    suspend fun awaitOff(timeout: Duration = 2.seconds) {
        withTimeoutOrNull(timeout) { state.first { !it } }
    }
}

/** A request refused because Offline mode is on: a connection failure to the code that made it. */
class OfflineModeException(
    host: String,
) : IOException("Offline mode is on: no request to $host")

/** Whether [this] or what caused it is Offline mode's refusal: the request never left the phone. */
fun Throwable.isOfflineMode(): Boolean = generateSequence(this) { it.cause }.take(8).any { it is OfflineModeException }

/** The phone itself: a server there (a test's fixtures, a developer's) is not "a server" for Offline mode. */
private val PHONE_HOSTS = setOf("localhost", "127.0.0.1")

/** Refuses every request to a host off the phone while [OfflineMode] is on. */
val OfflineModeGate =
    createClientPlugin("OfflineModeGate") {
        onRequest { request, _ ->
            val host = request.url.host
            if (OfflineMode.on && host !in PHONE_HOSTS) throw OfflineModeException(host)
        }
    }
