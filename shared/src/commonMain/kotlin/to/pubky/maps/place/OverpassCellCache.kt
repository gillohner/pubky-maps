package to.pubky.maps.place

import app.cash.sqldelight.db.SqlDriver
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.db.OverpassCacheDatabase
import to.pubky.maps.search.SearchJson
import to.pubky.maps.search.geoPointOrNull
import kotlin.time.Instant

/** A cached Overpass grid cell read from disk. */
internal data class CachedCell<P>(
    val places: List<P>,
    val fetchedAt: Instant,
)

/** Persistent disk cache for [OverpassCellLayer]. Calls may block on disk. */
internal interface OverpassCellCache<P> {
    fun read(cell: GridCell): CachedCell<P>?

    fun write(
        cell: GridCell,
        places: List<P>,
        fetchedAt: Instant,
        cutoff: Instant,
    )
}

/**
 * Stores Overpass 1/64° grid-cell answers across app restarts in [OverpassCacheDatabase], keeping
 * at most [maxCells] cells across all layers and pruning entries older than `cutoff`.
 */
internal class SqlOverpassCellStore(
    driver: SqlDriver,
    private val maxCells: Long = DEFAULT_MAX_DISK_CELLS,
) {
    private val queries = OverpassCacheDatabase(driver).overpassCacheQueries

    fun wheelchair(): OverpassCellCache<WheelchairPlace> =
        forLayer(
            layer = "wheelchair",
            serializer = ListSerializer(CachedWheelchairDto.serializer()),
            toDto = { place ->
                CachedWheelchairDto(
                    type = place.osm.type.name,
                    id = place.osm.id,
                    lat = place.lat,
                    lon = place.lon,
                    name = place.name,
                    access = place.access.name,
                    toilets = place.toilets,
                )
            },
            fromDto = { dto ->
                if (dto.id <= 0L) return@forLayer null
                geoPointOrNull(dto.lat, dto.lon) ?: return@forLayer null
                val type = OsmType.entries.firstOrNull { it.name == dto.type } ?: return@forLayer null
                val access = Wheelchair.entries.firstOrNull { it.name == dto.access } ?: return@forLayer null
                WheelchairPlace(OsmId(type, dto.id), dto.lat, dto.lon, dto.name, access, dto.toilets)
            },
        )

    fun vegan(): OverpassCellCache<VeganPlace> =
        forLayer(
            layer = "vegan",
            serializer = ListSerializer(CachedVeganDto.serializer()),
            toDto = { place ->
                CachedVeganDto(
                    type = place.osm.type.name,
                    id = place.osm.id,
                    lat = place.lat,
                    lon = place.lon,
                    name = place.name,
                    vegan = place.vegan.name,
                )
            },
            fromDto = { dto ->
                if (dto.id <= 0L) return@forLayer null
                geoPointOrNull(dto.lat, dto.lon) ?: return@forLayer null
                val type = OsmType.entries.firstOrNull { it.name == dto.type } ?: return@forLayer null
                val vegan = Vegan.entries.firstOrNull { it.name == dto.vegan } ?: return@forLayer null
                VeganPlace(OsmId(type, dto.id), dto.lat, dto.lon, dto.name, vegan)
            },
        )

    fun trailConditions(): OverpassCellCache<TrailWay> =
        forLayer(
            layer = "trail_conditions",
            serializer = ListSerializer(CachedTrailDto.serializer()),
            toDto = { way ->
                val coords = ArrayList<Double>(way.points.size * 2)
                for (pt in way.points) {
                    coords += pt.lat
                    coords += pt.lon
                }
                CachedTrailDto(
                    id = way.osm.id,
                    points = coords,
                    name = way.name,
                    sacScale = way.sacScale.name,
                    visibility = way.trailVisibility,
                    surface = way.surface,
                )
            },
            fromDto = { dto ->
                if (dto.id <= 0L) return@forLayer null
                val sac = SacScale.entries.firstOrNull { it.name == dto.sacScale } ?: return@forLayer null
                if (dto.points.size < 4 || dto.points.size % 2 != 0) return@forLayer null
                val pts =
                    buildList(dto.points.size / 2) {
                        var i = 0
                        while (i + 1 < dto.points.size) {
                            add(geoPointOrNull(dto.points[i], dto.points[i + 1]) ?: return@forLayer null)
                            i += 2
                        }
                    }
                TrailWay(OsmId(OsmType.Way, dto.id), pts, dto.name, sac, dto.visibility, dto.surface)
            },
        )

    fun foragingForests(): OverpassCellCache<ForagingForest> =
        forLayer(
            layer = "foraging_forests",
            serializer = ListSerializer(CachedForestDto.serializer()),
            toDto = { forest ->
                CachedForestDto(
                    type = forest.osm.type.name,
                    id = forest.osm.id,
                    lat = forest.lat,
                    lon = forest.lon,
                    name = forest.name,
                    leafType = forest.leafType.name,
                )
            },
            fromDto = { dto ->
                if (dto.id <= 0L) return@forLayer null
                geoPointOrNull(dto.lat, dto.lon) ?: return@forLayer null
                val type = OsmType.entries.firstOrNull { it.name == dto.type } ?: return@forLayer null
                val leaf = ForestType.entries.firstOrNull { it.name == dto.leafType } ?: return@forLayer null
                ForagingForest(OsmId(type, dto.id), dto.lat, dto.lon, dto.name, leaf)
            },
        )

    fun motorhomes(): OverpassCellCache<MotorhomePlace> =
        forLayer(
            layer = "motorhomes",
            serializer = ListSerializer(CachedMotorhomeDto.serializer()),
            toDto = { place ->
                CachedMotorhomeDto(
                    type = place.osm.type.name,
                    id = place.osm.id,
                    lat = place.lat,
                    lon = place.lon,
                    name = place.name,
                    kind = place.kind.name,
                    facts = place.facts,
                )
            },
            fromDto = { dto ->
                if (dto.id <= 0L) return@forLayer null
                geoPointOrNull(dto.lat, dto.lon) ?: return@forLayer null
                val type = OsmType.entries.firstOrNull { it.name == dto.type } ?: return@forLayer null
                val kind = MotorhomeKind.entries.firstOrNull { it.name == dto.kind } ?: return@forLayer null
                MotorhomePlace(OsmId(type, dto.id), dto.lat, dto.lon, dto.name, kind, dto.facts)
            },
        )

    fun transit(): OverpassCellCache<TransitOverpassCell> =
        forLayer(
            layer = "transit",
            serializer = ListSerializer(CachedTransitCellDto.serializer()),
            toDto = { cell ->
                CachedTransitCellDto(
                    x = cell.cell.x,
                    y = cell.cell.y,
                    routes =
                        cell.routes.map { route ->
                            CachedTransitRouteDto(
                                relId = route.relId,
                                mode = route.mode,
                                ref = route.ref,
                                colourHex = route.colourHex,
                                name = route.name,
                                from = route.from,
                                to = route.to,
                                operatorName = route.operatorName,
                                wayIds = route.wayIds,
                                nodeIds = route.nodeIds,
                            )
                        },
                    ways =
                        cell.ways.entries.map { (id, pts) ->
                            val coords = ArrayList<Double>(pts.size * 2)
                            for (pt in pts) {
                                coords += pt.lat
                                coords += pt.lon
                            }
                            CachedTransitWayDto(id = id, points = coords)
                        },
                    stops =
                        cell.stops.map { stop ->
                            CachedTransitStopDto(
                                type = stop.osm.type.name,
                                id = stop.osm.id,
                                lat = stop.point.lat,
                                lon = stop.point.lon,
                                name = stop.name,
                                mode = stop.mode,
                                rank = stop.rank,
                            )
                        },
                )
            },
            fromDto = { dto ->
                if (dto.x !in -12_000..12_000 || dto.y !in -6_000..6_000) return@forLayer null
                val ways =
                    buildMap(dto.ways.size) {
                        for (w in dto.ways) {
                            if (w.id <= 0L || w.points.size < 4 || w.points.size % 2 != 0) continue
                            val pts = ArrayList<to.pubky.maps.links.GeoPoint>(w.points.size / 2)
                            var valid = true
                            var i = 0
                            while (i + 1 < w.points.size) {
                                val pt = geoPointOrNull(w.points[i], w.points[i + 1])
                                if (pt == null) {
                                    valid = false
                                    break
                                }
                                pts += pt
                                i += 2
                            }
                            if (valid && pts.size >= 2) put(w.id, pts)
                        }
                    }
                val routes =
                    dto.routes.mapNotNull { r ->
                        if (r.relId <= 0L) return@mapNotNull null
                        val mode = normalizedTransitRouteMode(r.mode) ?: return@mapNotNull null
                        val wids = r.wayIds.filter { it in ways }.distinct()
                        if (wids.isEmpty()) return@mapNotNull null
                        TransitOverpassRoute(
                            relId = r.relId,
                            mode = mode,
                            ref = cleanTransitTag(r.ref, MAX_TRANSIT_REF_LEN),
                            colourHex = normalizeOsmColourHex(r.colourHex),
                            name = cleanTransitTag(r.name, MAX_TRANSIT_TAG_LEN),
                            from = cleanTransitTag(r.from, MAX_TRANSIT_TAG_LEN),
                            to = cleanTransitTag(r.to, MAX_TRANSIT_TAG_LEN),
                            operatorName = cleanTransitTag(r.operatorName, MAX_TRANSIT_TAG_LEN),
                            wayIds = wids,
                            nodeIds = r.nodeIds.filter { it > 0L }.distinct(),
                        )
                    }
                val stops =
                    dto.stops.mapNotNull { s ->
                        if (s.id <= 0L || s.rank !in 1..3) return@mapNotNull null
                        val pt = geoPointOrNull(s.lat, s.lon) ?: return@mapNotNull null
                        val type = OsmType.entries.firstOrNull { it.name == s.type } ?: return@mapNotNull null
                        val mode = normalizedTransitRouteMode(s.mode) ?: return@mapNotNull null
                        val cleanName = cleanTransitTag(s.name, MAX_TRANSIT_TAG_LEN) ?: return@mapNotNull null
                        TransitOverpassStop(
                            osm = OsmId(type, s.id),
                            name = cleanName,
                            point = pt,
                            mode = mode,
                            rank = s.rank,
                        )
                    }
                if ((dto.routes.isNotEmpty() || dto.stops.isNotEmpty()) && routes.isEmpty() && stops.isEmpty()) {
                    return@forLayer null
                }
                TransitOverpassCell(
                    cell = GridCell(dto.x, dto.y),
                    routes = routes,
                    ways = ways,
                    stops = stops,
                )
            },
        )

    private fun <P, D> forLayer(
        layer: String,
        serializer: kotlinx.serialization.KSerializer<List<D>>,
        toDto: (P) -> D,
        fromDto: (D) -> P?,
    ): OverpassCellCache<P> =
        object : OverpassCellCache<P> {
            override fun read(cell: GridCell): CachedCell<P>? {
                val row = queries.readCell(layer, cell.x.toLong(), cell.y.toLong()).executeAsOneOrNull() ?: return null
                val decoded =
                    try {
                        SearchJson.decodeFromString(serializer, row.payload)
                    } catch (_: SerializationException) {
                        return null
                    } catch (_: IllegalArgumentException) {
                        return null
                    }
                val places = decoded.mapNotNull(fromDto)
                // A non-empty payload whose every entry failed validation is treated as corrupt so it is re-fetched.
                if (decoded.isNotEmpty() && places.isEmpty()) return null
                return CachedCell(
                    places = places,
                    fetchedAt = Instant.fromEpochMilliseconds(row.fetched_at),
                )
            }

            override fun write(
                cell: GridCell,
                places: List<P>,
                fetchedAt: Instant,
                cutoff: Instant,
            ) {
                val encoded = SearchJson.encodeToString(serializer, places.map(toDto))
                queries.transaction {
                    queries.upsertCell(layer, cell.x.toLong(), cell.y.toLong(), fetchedAt.toEpochMilliseconds(), encoded)
                    queries.deleteExpired(cutoff.toEpochMilliseconds())
                    queries.keepNewest(maxCells)
                }
            }
        }

    companion object {
        const val DEFAULT_MAX_DISK_CELLS = 256L
    }
}

@Serializable
private data class CachedWheelchairDto(
    val type: String,
    val id: Long,
    val lat: Double,
    val lon: Double,
    val name: String? = null,
    val access: String,
    val toilets: Boolean = false,
)

@Serializable
private data class CachedVeganDto(
    val type: String,
    val id: Long,
    val lat: Double,
    val lon: Double,
    val name: String? = null,
    val vegan: String,
)

@Serializable
private data class CachedTrailDto(
    val id: Long,
    val points: List<Double>,
    val name: String? = null,
    val sacScale: String,
    val visibility: String? = null,
    val surface: String? = null,
)

@Serializable
private data class CachedForestDto(
    val type: String,
    val id: Long,
    val lat: Double,
    val lon: Double,
    val name: String? = null,
    val leafType: String,
)

@Serializable
private data class CachedMotorhomeDto(
    val type: String,
    val id: Long,
    val lat: Double,
    val lon: Double,
    val name: String? = null,
    val kind: String,
    val facts: Map<String, String> = emptyMap(),
)

@Serializable
private data class CachedTransitCellDto(
    val x: Int,
    val y: Int,
    val routes: List<CachedTransitRouteDto> = emptyList(),
    val ways: List<CachedTransitWayDto> = emptyList(),
    val stops: List<CachedTransitStopDto> = emptyList(),
)

@Serializable
private data class CachedTransitRouteDto(
    val relId: Long,
    val mode: String,
    val ref: String? = null,
    val colourHex: String? = null,
    val name: String? = null,
    val from: String? = null,
    val to: String? = null,
    val operatorName: String? = null,
    val wayIds: List<Long> = emptyList(),
    val nodeIds: List<Long> = emptyList(),
)

@Serializable
private data class CachedTransitWayDto(
    val id: Long,
    val points: List<Double>,
)

@Serializable
private data class CachedTransitStopDto(
    val type: String,
    val id: Long,
    val lat: Double,
    val lon: Double,
    val name: String,
    val mode: String,
    val rank: Int,
)
