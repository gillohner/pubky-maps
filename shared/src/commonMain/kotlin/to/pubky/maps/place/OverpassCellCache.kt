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
