package to.pubky.maps.status

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** A part of the app that depends on a server and can be missing while the rest works. */
enum class ServicePart(
    /** One short line: the map's notice when this part alone is missing, and its row in the list of missing parts. */
    val missingText: String,
) {
    Homeserver("Can't reach your homeserver"),

    /** Every Pinakes server failed: places from links show from their link text only. */
    Pinakes("Can't reach Pubky places"),

    /** Neither Photon nor Pinakes answered the last search, or Photon the town of a plus code. */
    Search("Search is offline"),

    /** No routing server answered the last route. */
    Routing("Can't reach routing"),

    /** No Panoramax server answered for the last place opened, or for the map's street-level photo layer. */
    StreetPhotos("Can't reach street-level photos"),

    /** No timetable server answered for the public transport stop opened last. */
    Departures("Can't reach departures"),
}

/**
 * Which parts are missing because every server of their list failed. The map names them in its
 * notice and keeps working. [tryAgain] asks each missing part's owner to ask its servers again now:
 * the owners say how ([whenTriedAgain]), and their answer marks the part as it does at any time.
 */
class ServiceHealth {
    private val state = MutableStateFlow<Set<ServicePart>>(emptySet())

    // A flow only for its atomic update: owners may register from any thread.
    private val retries = MutableStateFlow<Map<ServicePart, List<() -> Unit>>>(emptyMap())

    val missing: StateFlow<Set<ServicePart>> = state.asStateFlow()

    fun failed(part: ServicePart) = state.update { it + part }

    fun recovered(part: ServicePart) = state.update { it - part }

    /**
     * [retry] asks [part]'s servers again when the user taps Try again while the part is missing. For
     * owners that live as long as the process (each registers once); it runs on the caller's thread,
     * the main thread, so it only starts the request.
     */
    fun whenTriedAgain(
        part: ServicePart,
        retry: () -> Unit,
    ) {
        retries.update { it + (part to (it[part].orEmpty() + retry)) }
    }

    /** Asks every part missing now again, through each owner's [whenTriedAgain]. */
    fun tryAgain() {
        val owners = retries.value
        for (part in state.value) owners[part]?.forEach { it() }
    }
}
