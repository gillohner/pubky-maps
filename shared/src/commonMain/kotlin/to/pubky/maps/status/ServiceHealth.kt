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

    /** No server of the list of a map type or overlay the user chose answered (Terrain, Satellite, Transit, Cycling, Hiking). */
    MapLayers("Can't reach map layers"),

    /** The Bitcoin layer is on, the phone has none of its places yet, and no BTC Map server answered. */
    Bitcoin("Can't reach the Bitcoin layer"),

    /** The wheelchair access layer is on and no Overpass server answered for a part of the map in view. */
    Wheelchair("Can't reach wheelchair access"),

    /** The vegan layer is on and no Overpass server answered for a part of the map in view. */
    Vegan("Can't reach the vegan layer"),

    /** The motorhomes layer is on and no Overpass server answered for a part of the map in view. */
    Motorhomes("Can't reach the motorhomes layer"),

    /** The trail conditions layer is on and no Overpass server answered for a part of the map in view. */
    TrailConditions("Can't reach trail conditions"),

    /** The foraging layer is on and no Open-Meteo server answered for a part of the map in view. */
    Foraging("Can't reach the foraging forecast"),
}

/**
 * Which parts are missing because every server of their list failed. The map names them in its
 * notice and keeps working. [tryAgain] asks each missing part's owner to ask its servers again now:
 * the owners say how ([whenTriedAgain]), and their answer marks the part as it does at any time.
 * [retrying] holds the parts asked again that have not answered since, so the list can say it waits.
 *
 * A part can have more than one reporter (street-level photos: the place page and the map's photo
 * layer). Each reports with its own `reporter` key, and the part is missing while any reporter still
 * has an outage: one that recovers or closes takes back only its own.
 */
class ServiceHealth {
    private data class PartReport(
        val reporters: Set<Any> = emptySet(),
        val busyReporters: Set<Any> = emptySet(),
    )

    private val state = MutableStateFlow<Set<ServicePart>>(emptySet())
    private val asking = MutableStateFlow<Set<ServicePart>>(emptySet())
    private val cooling = MutableStateFlow<Set<ServicePart>>(emptySet())

    // Who reports each missing part and who marked it busy; [state] mirrors its keys and [cooling] those with busy reporters.
    // Updated atomically: owners report from any thread.
    private val statuses = MutableStateFlow<Map<ServicePart, PartReport>>(emptyMap())

    // A flow only for its atomic update: owners may register from any thread.
    private val retries = MutableStateFlow<Map<ServicePart, List<() -> Boolean>>>(emptyMap())

    val missing: StateFlow<Set<ServicePart>> = state.asStateFlow()

    /** The parts [tryAgain] asked again that have not answered (failed or recovered) since. */
    val retrying: StateFlow<Set<ServicePart>> = asking.asStateFlow()

    /** The missing parts currently waiting out a `429 Retry-After` cooldown before they can ask again. */
    val busy: StateFlow<Set<ServicePart>> = cooling.asStateFlow()

    /** [reporter] found no server of [part]'s list; a part's only reporter can leave the key out. */
    fun failed(
        part: ServicePart,
        reporter: Any = part,
    ) {
        statuses.update { all ->
            val current = all[part] ?: PartReport()
            all + (part to PartReport(reporters = current.reporters + reporter, busyReporters = current.busyReporters - reporter))
        }
        settle()
        asking.update { it - part }
    }

    /**
     * Marks a currently missing [part] as waiting on a `Retry-After` cooldown for [reporter] and
     * ends [retrying] so Try again can say it is waiting instead of claiming "Still no answer".
     */
    fun busy(
        part: ServicePart,
        reporter: Any = part,
    ) {
        statuses.update { all ->
            val current = all[part]?.takeIf { it.reporters.isNotEmpty() } ?: return@update all
            all + (part to current.copy(busyReporters = current.busyReporters + reporter))
        }
        settle()
        asking.update { it - part }
    }

    /**
     * [reporter] reached [part]'s servers again, or no longer needs them; other reporters' outages
     * stay while [reporter]'s own busy state clears. The part waits for a Try again's answer until it
     * leaves: another reporter may still be asking.
     */
    fun recovered(
        part: ServicePart,
        reporter: Any = part,
    ) {
        statuses.update { all ->
            val current = all[part] ?: return@update all
            val left = current.reporters - reporter
            if (left.isEmpty()) {
                all - part
            } else {
                all + (part to PartReport(reporters = left, busyReporters = current.busyReporters - reporter))
            }
        }
        settle()
        if (part !in statuses.value) {
            asking.update { it - part }
        }
    }

    /**
     * Stops waiting for [part]'s current retry attempt without changing [missing] or [busy], when
     * the owner ended its retry early without reaching a server answer.
     */
    fun cancelRetry(part: ServicePart) {
        asking.update { it - part }
    }

    /**
     * Sets [missing] and [busy] from [statuses]. Each caller checks after its own write, so a write
     * from a stale read (another thread reported in between) is set right by whichever thread wrote
     * last.
     */
    private fun settle() {
        while (true) {
            val current = statuses.value
            state.value = current.keys
            cooling.value = current.filterValues { it.busyReporters.isNotEmpty() }.keys
            if (statuses.value == current) return
        }
    }

    /**
     * [retry] asks [part]'s servers again when the user taps Try again while the part is missing, and
     * says whether it asked (false: this owner has nothing to ask now). For owners that live as long
     * as the process (each registers once); it runs on the caller's thread, the main thread, so it
     * only starts the request, whose answer calls [failed] or [recovered].
     */
    fun whenTriedAgain(
        part: ServicePart,
        retry: () -> Boolean,
    ) {
        retries.update { it + (part to (it[part].orEmpty() + retry)) }
    }

    /**
     * Asks every part missing now again, through each owner's [whenTriedAgain]. A part none of whose
     * owners has anything to ask now (the page it failed for has closed) is taken back: nothing on
     * screen needs it, and the next use asks its servers anyway.
     */
    fun tryAgain() {
        val owners = retries.value
        for (part in state.value) {
            // Waiting from before the first ask: an answer can come before the owners return.
            statuses.update { all ->
                val current = all[part] ?: return@update all
                all + (part to current.copy(busyReporters = emptySet()))
            }
            settle()
            asking.update { it + part }
            // Every owner asks: one that has something to ask does not stop the next.
            val asked = owners[part].orEmpty().map { it() }.any { it }
            if (!asked) {
                statuses.update { it - part }
                settle()
                asking.update { it - part }
            }
        }
    }
}
