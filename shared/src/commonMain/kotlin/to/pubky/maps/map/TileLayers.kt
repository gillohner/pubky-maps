package to.pubky.maps.map

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapType
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.Service
import to.pubky.maps.config.isRegionalSatellite
import to.pubky.maps.config.regionalProbeTile
import to.pubky.maps.search.SearchHttpException
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.time.Duration.Companion.seconds

/** A tile address of a layer's list, with `{z}`, `{x}` and `{y}` filled in. */
fun tileUrl(
    template: String,
    z: Int,
    x: Int,
    y: Int,
): String = template.replace("{z}", "$z").replace("{x}", "$x").replace("{y}", "$y")

/** The tile asked to find out whether a server of a layer's list answers: zoom 2 over Europe and Africa. */
internal const val PROBE_Z = 2
internal const val PROBE_X = 2
internal const val PROBE_Y = 1

/** The state of one tile layer the user switched on. */
sealed interface TileLayerState {
    /** Its servers are being asked. */
    data object Finding : TileLayerState

    /** The map draws the tiles of [server], the first of the list that answered. */
    data class Shown(
        val server: ServerEntry,
    ) : TileLayerState

    /** No server of its list answered: nothing is drawn until [TileLayers.retry]. */
    data object Unreachable : TileLayerState
}

/** Whether a tile address answers with a tile; throws when it does not, so the next server is asked. */
fun interface TileProbe {
    suspend fun probe(template: String)
}

/**
 * Asks a server of a layer's list for one tile ([PROBE_Z]/[PROBE_X]/[PROBE_Y]) and takes any image
 * as an answer: a tile in view may still be empty, but a server that serves this one is up.
 */
class HttpTileProbe(
    private val client: HttpClient,
) : TileProbe {
    override suspend fun probe(template: String) {
        val response = client.get(tileUrl(template, PROBE_Z, PROBE_X, PROBE_Y))
        if (!response.status.isSuccess()) {
            val retryAfter = response.headers[HttpHeaders.RetryAfter]?.trim()?.toLongOrNull()
            throw SearchHttpException(response.status.value, retryAfter?.seconds)
        }
        val type = response.headers[HttpHeaders.ContentType].orEmpty()
        require(type.startsWith("image/") || type.startsWith("application/octet-stream")) { "Not a tile: $type" }
    }
}

/**
 * The tile layers of the Layers panel (a map type's tiles and the overlays), each from the first server
 * of its list that serves a tile. [show] asks the list once and keeps the answer while the list stays
 * the same, also while the layer is off; [hide] forgets only the state. MapLibre loads the tiles and
 * does not tell when one fails, so a server that answered keeps the layer while the app runs. While a
 * layer that is on has no server answering, [health] names [ServicePart.MapLayers] (the map's
 * notice), until it is shown or switched off; the notice's Try again asks those lists again
 * ([ServiceHealth.whenTriedAgain]), and the part stays missing until they answer. Call it on the main
 * thread.
 */
class TileLayers(
    private val probe: TileProbe,
    private val scope: CoroutineScope,
    private val health: ServiceHealth? = null,
) {
    private val mutableState = MutableStateFlow<Map<Service, TileLayerState>>(emptyMap())

    /** The state of each layer switched on; a layer that is off has none. */
    val state: StateFlow<Map<Service, TileLayerState>> = mutableState.asStateFlow()

    private val fallback = ServerFallback()
    private val jobs = HashMap<Service, Job>()
    private val asked = HashMap<Service, List<ServerEntry>>()
    private val found = HashMap<Service, Pair<List<ServerEntry>, ServerEntry>>()

    /** The lists asked again after none answered, until they answer: the outage stands meanwhile. */
    private val askedAgain = HashSet<Service>()

    init {
        health?.whenTriedAgain(ServicePart.MapLayers) { retryUnreachable() }
    }

    /** Asks every list no server answered for again; false when there was none. */
    private fun retryUnreachable(): Boolean {
        val lists = mutableState.value.filterValues { it == TileLayerState.Unreachable }.keys
        for (service in lists) asked[service]?.let { servers -> ask(service, servers, again = true) }
        return lists.isNotEmpty()
    }

    /** Draws [service]'s layer from the first server of [servers] that answers. */
    fun show(
        service: Service,
        servers: List<ServerEntry>,
    ) {
        found[service]?.takeIf { it.first == servers }?.let { (_, server) ->
            jobs.remove(service)?.cancel()
            set(service, TileLayerState.Shown(server))
            return
        }
        if (mutableState.value[service] == TileLayerState.Finding && jobs[service]?.isActive == true && asked[service] == servers) return
        if (mutableState.value[service] == TileLayerState.Unreachable && asked[service] == servers) return
        ask(service, servers)
    }

    /** Asks [service]'s list again after no server answered. */
    fun retry(
        service: Service,
        servers: List<ServerEntry>,
    ) {
        if (mutableState.value[service] == TileLayerState.Unreachable) ask(service, servers, again = true)
    }

    /** Stops drawing [service]'s layer. */
    fun hide(service: Service) {
        jobs.remove(service)?.cancel()
        asked.remove(service)
        askedAgain.remove(service)
        mutableState.update { it - service }
        reportHealth()
    }

    private fun ask(
        service: Service,
        servers: List<ServerEntry>,
        again: Boolean = false,
    ) {
        jobs.remove(service)?.cancel()
        asked[service] = servers
        if (again) askedAgain += service else askedAgain -= service
        set(service, TileLayerState.Finding)
        jobs[service] =
            scope.launch {
                val targets = satelliteProbeTargets(service, servers)
                val answer =
                    try {
                        fallback.first(targets.map { it.first }) { probeTarget -> probe.probe(probeTarget) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        SourceAnswer.Unreachable
                    }
                val server =
                    (answer as? SourceAnswer.Answered)?.let { a ->
                        targets.firstOrNull { it.first == a.server }?.second
                    }
                askedAgain -= service
                if (server != null) {
                    found[service] = servers to server
                    set(service, TileLayerState.Shown(server), answered = true)
                } else {
                    set(service, TileLayerState.Unreachable, answered = true)
                }
            }
    }

    private fun set(
        service: Service,
        value: TileLayerState,
        answered: Boolean = false,
    ) {
        mutableState.update { it + (service to value) }
        reportHealth(answered)
    }

    /** Whether this runner named the outage in [health], so it takes back only its own outage. */
    private var reportedOutage = false

    /**
     * Names the outage while a layer has no server answering, and takes it back when none is left.
     * Once the last list asked again has [answered] and one is still unreachable, it says so again, so
     * the notice's Try again hears its answer at once ([ServiceHealth.retrying]), as for every part.
     */
    private fun reportHealth(answered: Boolean = false) {
        val outage = askedAgain.isNotEmpty() || mutableState.value.values.any { it == TileLayerState.Unreachable }
        if (outage && (!reportedOutage || (answered && askedAgain.isEmpty()))) {
            reportedOutage = true
            health?.failed(ServicePart.MapLayers)
        } else if (!outage && reportedOutage) {
            reportedOutage = false
            health?.recovered(ServicePart.MapLayers)
        }
    }
}

/**
 * Probe targets for [service]: for [Service.Satellite], global servers are tried first on `(2, 2, 1)`
 * so bounded national aerial servers receive zero requests while a global layer answers; if every
 * global server is unreachable or removed, regional servers are probed inside their own boxes so
 * national aerial layers keep working inside their countries.
 */
internal fun satelliteProbeTargets(
    service: Service,
    servers: List<ServerEntry>,
): List<Pair<String, ServerEntry>> {
    if (service != Service.Satellite) return servers.map { it.url to it }
    val global = servers.filterNot(::isRegionalSatellite).map { it.url to it }
    val regional =
        servers.filter(::isRegionalSatellite).mapNotNull { entry ->
            regionalProbeTile(entry)?.let { (z, x, y) -> tileUrl(entry.url, z, x, y) to entry }
        }
    return global + regional
}

/**
 * The lists whose layers [TileLayers] runs: street-level photos have their own
 * ([to.pubky.maps.place.StreetPhotoLayer]), and so has Bitcoin ([to.pubky.maps.place.BitcoinLayer]).
 */
val TILE_LAYER_SERVICES: List<Service> =
    (MapType.entries.mapNotNull { it.service } + MapDetail.entries.mapNotNull { it.service }).filter { it.isTileTemplate }

/** The tile lists the map asks now: the map type's and the overlays' that are shown. */
fun MapLayerChoice.tileServices(): Set<Service> =
    (listOfNotNull(shownType.service) + shownDetails.mapNotNull { it.service }).filter { it in TILE_LAYER_SERVICES }.toSet()

/**
 * The lists of the layers shown whose tiles are not on the map, which the Layers button does not
 * count ([MapLayerChoice.notDrawn]): a tile list until it is [TileLayerState.Shown] (asked, or no
 * server answered), Panoramax while street-level photos are on without tiles ([streetPhotosDrawn]), and
 * BTC Map while Bitcoin is on with no places on the map ([bitcoinDrawn]), and Overpass while
 * wheelchair access is on and no server answered for the view ([wheelchairUnreachable]).
 */
fun notDrawnLists(
    choice: MapLayerChoice,
    tileStates: Map<Service, TileLayerState>,
    streetPhotosDrawn: Boolean,
    bitcoinDrawn: Boolean = false,
    wheelchairUnreachable: Boolean = false,
    veganUnreachable: Boolean = false,
    trailConditionsUnreachable: Boolean = false,
    foragingUnreachable: Boolean = false,
): Set<Service> {
    val overpassDetails = choice.shownDetails.filter { it.service == Service.Overpass }
    val overpassNotDrawn =
        overpassDetails.isNotEmpty() &&
            overpassDetails.all { detail ->
                when (detail) {
                    MapDetail.Wheelchair -> wheelchairUnreachable
                    MapDetail.Vegan -> veganUnreachable
                    MapDetail.TrailConditions -> trailConditionsUnreachable
                    else -> false
                }
            }
    return choice.tileServices().filter { tileStates[it] !is TileLayerState.Shown }.toSet() +
        listOfNotNull(
            Service.Panoramax.takeIf { MapDetail.StreetPhotos in choice.shownDetails && !streetPhotosDrawn },
            Service.BtcMap.takeIf { MapDetail.Bitcoin in choice.shownDetails && !bitcoinDrawn },
            Service.Overpass.takeIf { overpassNotDrawn },
            Service.OpenMeteo.takeIf { MapDetail.Foraging in choice.shownDetails && foragingUnreachable },
        )
}

/** The names of the layers shown whose servers did not answer, in the panel's order, for its one line. */
fun unreachableLayers(
    choice: MapLayerChoice,
    streetPhotosUnreachable: Boolean,
    tileStates: Map<Service, TileLayerState>,
    /** Bitcoin is on, the phone has none of its places, and no BTC Map server answered. */
    bitcoinUnreachable: Boolean = false,
    /** Wheelchair access is on and no Overpass server answered for a part of the view. */
    wheelchairUnreachable: Boolean = false,
    /** Vegan is on and no Overpass server answered for a part of the view. */
    veganUnreachable: Boolean = false,
    /** Trail conditions is on and no Overpass server answered for a part of the view. */
    trailConditionsUnreachable: Boolean = false,
    /** Foraging is on and no Open-Meteo server answered for a part of the view. */
    foragingUnreachable: Boolean = false,
): List<String> {
    fun unreachable(service: Service?) = service != null && tileStates[service] == TileLayerState.Unreachable
    val type = choice.shownType.takeIf { unreachable(it.service) }?.let { "the ${it.title.lowercase()} map" }
    val details =
        choice.shownDetails.filter { detail ->
            when (detail) {
                MapDetail.StreetPhotos -> streetPhotosUnreachable
                MapDetail.Bitcoin -> bitcoinUnreachable
                MapDetail.Wheelchair -> wheelchairUnreachable
                MapDetail.Vegan -> veganUnreachable
                MapDetail.TrailConditions -> trailConditionsUnreachable
                MapDetail.Foraging -> foragingUnreachable
                else -> unreachable(detail.service)
            }
        }
    return listOfNotNull(type) + details.map { it.reachName }
}

/**
 * Whether the Layers panel says the Bitcoin layer needs a connection once: it is on, the phone has none
 * of its places ([needsConnection], BTC Map's state) and there is no connection or Offline mode is on.
 */
fun bitcoinNeedsList(
    choice: MapLayerChoice,
    needsConnection: Boolean,
): Boolean = needsConnection && !choice.usable && MapDetail.Bitcoin in choice.shownDetails

/** A detail's name in "Can't reach …". */
internal val MapDetail.reachName: String
    get() =
        when (this) {
            MapDetail.StreetPhotos -> "street-level photos"
            MapDetail.Bitcoin -> "the Bitcoin layer"
            MapDetail.TrailConditions -> "trail conditions"
            MapDetail.Foraging -> "the foraging forecast"
            else -> "the ${title.lowercase()} layer"
        }
