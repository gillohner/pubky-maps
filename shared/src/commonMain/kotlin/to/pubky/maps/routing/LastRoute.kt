package to.pubky.maps.routing

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.core.okio.OkioSerializer
import androidx.datastore.core.okio.OkioStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okio.BufferedSink
import okio.BufferedSource
import okio.FileSystem
import okio.Path
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource

/** The route the user left open when the app closed, kept so the next start restores it. */
data class KeptRoute(
    val place: PlaceRef,
    val mode: TravelMode,
    val reversed: Boolean = false,
    val from: RouteStart? = null,
    val stops: List<RouteStop> = emptyList(),
    val throughPoints: List<RouteThroughPoint> = emptyList(),
)

/** What the store read on start-up. */
sealed interface KeptRouteState {
    data object Reading : KeptRouteState

    data class Read(
        val route: KeptRoute?,
    ) : KeptRouteState
}

/** Keeps the last planned route with its chosen start and intermediate stops across app restarts. */
interface LastRouteStore {
    val state: StateFlow<KeptRouteState>

    fun save(route: KeptRoute?)
}

/** In-memory [LastRouteStore] for previews and unit tests. */
class InMemoryLastRouteStore(
    initial: KeptRoute? = null,
) : LastRouteStore {
    private val _state = MutableStateFlow<KeptRouteState>(KeptRouteState.Read(initial))
    override val state: StateFlow<KeptRouteState> = _state.asStateFlow()

    override fun save(route: KeptRoute?) {
        _state.value = KeptRouteState.Read(route)
    }
}

private sealed interface PendingRouteWrite {
    data object Idle : PendingRouteWrite

    data class Save(
        val route: KeptRoute?,
    ) : PendingRouteWrite
}

/**
 * Keeps the last route with its stops in one JSON file at [producePath] via AndroidX DataStore.
 * Disk access stays off the main thread; an unreadable or out-of-range file yields null.
 */
class DataStoreLastRouteStore(
    fileSystem: FileSystem,
    producePath: () -> Path,
    scope: CoroutineScope,
) : LastRouteStore {
    private val store: DataStore<StoredRouteFile> =
        DataStoreFactory.create(
            storage = OkioStorage(fileSystem, StoredRouteSerializer, producePath = producePath),
            corruptionHandler = ReplaceFileCorruptionHandler { StoredRouteFile() },
            scope = scope,
        )

    private val _state = MutableStateFlow<KeptRouteState>(KeptRouteState.Reading)
    override val state: StateFlow<KeptRouteState> = _state.asStateFlow()

    private val pending = MutableStateFlow<PendingRouteWrite>(PendingRouteWrite.Idle)

    init {
        scope.launch {
            val fromFile =
                try {
                    store.data.first().toKeptRoute()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            _state.compareAndSet(KeptRouteState.Reading, KeptRouteState.Read(fromFile))
            pending.collect { next ->
                if (next is PendingRouteWrite.Save) {
                    pending.compareAndSet(next, PendingRouteWrite.Idle)
                    try {
                        store.updateData { storedRouteFileOf(next.route) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Full or read-only storage: keep the in-memory state.
                    }
                }
            }
        }
    }

    override fun save(route: KeptRoute?) {
        if (_state.value == KeptRouteState.Read(route)) return
        _state.value = KeptRouteState.Read(route)
        pending.value = PendingRouteWrite.Save(route)
    }
}

private val RouteJson =
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

@Serializable
internal data class StoredOsmId(
    val type: String,
    val id: Long,
) {
    fun toOsmId(): OsmId? {
        val parsed = OsmType.entries.firstOrNull { it.name == type } ?: return null
        return if (id > 0L) OsmId(parsed, id) else null
    }
}

@Serializable
internal data class StoredRouteWaypoint(
    val placeUri: String,
    val lat: Double,
    val lon: Double,
    val name: String,
    val osm: StoredOsmId? = null,
)

@Serializable
internal data class StoredPlaceRef(
    val uri: String,
    val name: String? = null,
    val lat: Double,
    val lon: Double,
    val osm: StoredOsmId? = null,
    val source: String = PlaceSource.Map.name,
    val address: String? = null,
    val category: String? = null,
    val locality: String? = null,
    val overtureId: String? = null,
    val hasPubkyUri: Boolean = true,
)

@Serializable
internal data class StoredRouteFile(
    val version: Int = 1,
    val route: StoredKeptRoute? = null,
)

@Serializable
internal data class StoredThroughPoint(
    val lat: Double,
    val lon: Double,
    val legIndex: Int = 0,
) {
    fun toRouteThroughPoint(maxLegIndex: Int): RouteThroughPoint? {
        val point = runCatching { GeoPoint(lat, lon) }.getOrNull() ?: return null
        return RouteThroughPoint(point, legIndex.coerceIn(0, maxLegIndex))
    }
}

@Serializable
internal data class StoredKeptRoute(
    val place: StoredPlaceRef,
    val mode: String,
    val reversed: Boolean = false,
    val from: StoredRouteWaypoint? = null,
    val stops: List<StoredRouteWaypoint> = emptyList(),
    val throughPoints: List<StoredThroughPoint> = emptyList(),
)

private fun OsmId.toStored(): StoredOsmId = StoredOsmId(type.name, id)

private fun StoredRouteWaypoint.toRouteStart(): RouteStart? {
    if (placeUri.isBlank() || name.isBlank()) return null
    val point = runCatching { GeoPoint(lat, lon) }.getOrNull() ?: return null
    return RouteStart(placeUri, point, name, osm?.toOsmId())
}

private fun StoredRouteWaypoint.toRouteStop(): RouteStop? {
    if (placeUri.isBlank() || name.isBlank()) return null
    val point = runCatching { GeoPoint(lat, lon) }.getOrNull() ?: return null
    return RouteStop(placeUri, point, name, osm?.toOsmId())
}

private fun StoredPlaceRef.toPlaceRef(): PlaceRef? {
    if (uri.isBlank()) return null
    val point = runCatching { GeoPoint(lat, lon) }.getOrNull() ?: return null
    val parsedSource = PlaceSource.entries.firstOrNull { it.name == source } ?: PlaceSource.Map
    return PlaceRef(
        uri = uri,
        name = name,
        point = point,
        osm = osm?.toOsmId(),
        source = parsedSource,
        address = address,
        category = category,
        locality = locality,
        overtureId = overtureId,
        hasPubkyUri = hasPubkyUri,
    )
}

internal fun StoredRouteFile.toKeptRoute(): KeptRoute? {
    val stored = route ?: return null
    val place = stored.place.toPlaceRef() ?: return null
    val mode = TravelMode.entries.firstOrNull { it.name == stored.mode } ?: return null
    val from = stored.from?.let { it.toRouteStart() ?: return null }
    val stops =
        if (mode == TravelMode.Transit) {
            emptyList()
        } else {
            stored.stops.take(MAX_ROUTE_STOPS).map { it.toRouteStop() ?: return null }
        }
    val throughPoints =
        if (mode == TravelMode.Transit) {
            emptyList()
        } else {
            stored.throughPoints.take(MAX_ROUTE_THROUGH_POINTS).map { it.toRouteThroughPoint(stops.size) ?: return null }
        }
    return KeptRoute(place = place, mode = mode, reversed = stored.reversed, from = from, stops = stops, throughPoints = throughPoints)
}

internal fun storedRouteFileOf(kept: KeptRoute?): StoredRouteFile {
    if (kept == null) return StoredRouteFile()
    val point = kept.place.point ?: return StoredRouteFile()
    val stops =
        if (kept.mode == TravelMode.Transit) {
            emptyList()
        } else {
            kept.stops.take(MAX_ROUTE_STOPS).map {
                StoredRouteWaypoint(it.placeUri, it.point.lat, it.point.lon, it.name, it.osm?.toStored())
            }
        }
    val throughPoints =
        if (kept.mode == TravelMode.Transit) {
            emptyList()
        } else {
            kept.throughPoints.take(MAX_ROUTE_THROUGH_POINTS).map {
                StoredThroughPoint(it.point.lat, it.point.lon, it.legIndex.coerceIn(0, stops.size))
            }
        }
    return StoredRouteFile(
        route =
            StoredKeptRoute(
                place =
                    StoredPlaceRef(
                        uri = kept.place.uri,
                        name = kept.place.name,
                        lat = point.lat,
                        lon = point.lon,
                        osm = kept.place.osm?.toStored(),
                        source = kept.place.source.name,
                        address = kept.place.address,
                        category = kept.place.category,
                        locality = kept.place.locality,
                        overtureId = kept.place.overtureId,
                        hasPubkyUri = kept.place.hasPubkyUri,
                    ),
                mode = kept.mode.name,
                reversed = kept.reversed,
                from =
                    kept.from?.let {
                        StoredRouteWaypoint(it.placeUri, it.point.lat, it.point.lon, it.name, it.osm?.toStored())
                    },
                stops = stops,
                throughPoints = throughPoints,
            ),
    )
}

internal fun encodeStoredRoute(file: StoredRouteFile): String = RouteJson.encodeToString(StoredRouteFile.serializer(), file)

internal fun decodeStoredRoute(json: String): StoredRouteFile = RouteJson.decodeFromString(StoredRouteFile.serializer(), json)

private object StoredRouteSerializer : OkioSerializer<StoredRouteFile> {
    override val defaultValue: StoredRouteFile = StoredRouteFile()

    override suspend fun readFrom(source: BufferedSource): StoredRouteFile =
        try {
            decodeStoredRoute(source.readUtf8())
        } catch (_: SerializationException) {
            throw CorruptionException("Unreadable last route")
        } catch (_: IllegalArgumentException) {
            throw CorruptionException("Unreadable last route")
        }

    override suspend fun writeTo(
        t: StoredRouteFile,
        sink: BufferedSink,
    ) {
        sink.writeUtf8(encodeStoredRoute(t))
    }
}
