package to.pubky.maps.offline.regions

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import okio.Path
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.OfflinePlaceSearch
import to.pubky.maps.offline.WordSearch
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.KeptPlaceDetails
import to.pubky.maps.place.OfflineLocality
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.normalizeForMatch
import kotlin.concurrent.Volatile
import kotlin.time.TimeSource

/** Runs a block while no other thread runs one: the platform's lock, as common code has none. */
interface Lock {
    fun <T> withLock(block: () -> T): T
}

/**
 * Search, place details and district and town from the search files of the regions on the phone
 * ([phone], each region's file of kind [RegionFileKind.Search] at [pathOf]): without a connection,
 * and in Offline mode, they answer for a whole region what the offline areas' own index and their
 * Overpass details answer for a custom area.
 *
 * A file is opened read-only ([open]) at the first question that needs it and kept open until its
 * region is deleted or an update replaced it. A file that is missing, damaged or in a format this
 * app does not read is left out (and not tried again until its region changes): the region then
 * draws but is not searched. [detailsOf] and [localityOf] block on disk.
 */
class RegionSearch(
    private val phone: StateFlow<RegionsState>,
    private val pathOf: (RegionPack, PackFile) -> Path?,
    private val open: (Path) -> SqliteReader,
    private val lock: Lock,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Told how long a search of the regions took and how many places it found (for the logs of debug builds); never the text. */
    private val searched: ((millis: Long, places: Int) -> Unit)? = null,
) : OfflinePlaceSearch,
    KeptPlaceDetails,
    OfflineLocality {
    /** A region's search file as opened: [file] is null when it could not be read. */
    private class Opened(
        val pack: RegionPack,
        val source: PackFile,
        val file: RegionSearchFile?,
    )

    @Volatile
    private var opened: Map<String, Opened> = emptyMap()

    /**
     * The search files of the regions on the phone now, opening those not open yet and closing those
     * of regions that left or whose file an update replaced.
     */
    private fun files(): List<Opened> =
        lock.withLock {
            val wanted =
                phone.value.installed
                    .mapNotNull { pack -> pack.file(RegionFileKind.Search)?.let { pack to it } }
                    .associateBy { it.first.id }
            val gone = opened.filter { (id, open) -> wanted[id]?.second != open.source }
            gone.values.forEach { open -> runCatching { open.file?.close() } }
            var current = opened - gone.keys
            for ((id, region) in wanted) {
                if (id in current) continue
                val (pack, source) = region
                val file =
                    try {
                        pathOf(pack, source)?.let { RegionSearchFile.open(open(it)) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                current = current + (id to Opened(pack, source, file))
            }
            opened = current
            current.values.filter { it.file != null }
        }

    /**
     * The places and houses of the regions that match [query], as [OfflinePlaceSearch.search] orders
     * them; null when no region on the phone can be searched.
     */
    override suspend fun search(
        query: String,
        area: SearchArea,
    ): List<OfflinePlace>? =
        withContext(io) {
            val files = files()
            if (files.isEmpty()) return@withContext null
            val started = TimeSource.Monotonic.markNow()
            val typed = normalizeForMatch(query)
            val words = typed.split(' ').filter { it.isNotEmpty() }.distinct()
            if (words.isEmpty()) return@withContext emptyList()
            val found =
                coroutineScope {
                    files
                        .map { open ->
                            async {
                                val file = open.file ?: return@async emptyList()
                                try {
                                    file.houses(words, area.centre, HOUSES) + WordSearch(file).search(query, area)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    // Closed by an update or a delete while this read ran, or a damaged file: the others answer.
                                    emptyList()
                                }
                            }
                        }.awaitAll()
                        .flatten()
                }
            ordered(found, typed, area).also { searched?.invoke(started.elapsedNow().inWholeMilliseconds, it.size) }
        }

    /** The details of [osm] from the region with the newest data that has any. */
    override fun detailsOf(osm: OsmId): KeptDetails? =
        files()
            .sortedByDescending { it.pack.mapData ?: it.pack.built }
            .firstNotNullOfOrNull { open ->
                val facts = runCatching { open.file?.detailsOf(osm) }.getOrNull() ?: return@firstNotNullOfOrNull null
                KeptDetails(facts, fetchedAt = open.pack.mapData ?: open.pack.built)
            }

    /** The district and town of [point] by the labels of the first region whose places reach it. */
    override fun localityOf(
        osm: OsmId?,
        point: GeoPoint,
        name: String?,
    ): String? = files().firstNotNullOfOrNull { open -> runCatching { open.file?.localityOf(point, name) }.getOrNull() }

    /** A region's search file holds its addresses: true once one is open. */
    override val hasAddresses: Boolean get() = opened.values.any { it.file != null }

    /** Whether the search file of a region on the phone has places around [point]. */
    internal fun covers(point: GeoPoint): Boolean = files().any { it.file?.covers(point) == true }

    companion object {
        /** Houses one region hands in for a query that names a street and a number. */
        const val HOUSES = 10
    }
}

/**
 * [places] of several sources as one answer of [OfflinePlaceSearch.search]: one element once (the
 * first source's), those in the map's view first, each part with the places named exactly as
 * [typed] ([normalizeForMatch]) first and the others nearest the map's centre first, up to
 * [WordSearch.RESULTS] in view and as many elsewhere.
 */
internal fun ordered(
    places: List<OfflinePlace>,
    typed: String,
    area: SearchArea,
): List<OfflinePlace> {
    val view = area.viewToAsk
    val once = places.distinctBy { it.osm ?: it }
    val (exact, others) = once.partition { normalizeForMatch(it.name) == typed }
    val nearest = compareBy<OfflinePlace> { distanceMeters(it.point, area.centre) }
    val (inside, outside) = (exact.sortedWith(nearest) + others.sortedWith(nearest)).partition { view?.contains(it.point) == true }
    return inside.take(WordSearch.RESULTS) + outside.take(WordSearch.RESULTS)
}

/**
 * The phone's offline places as search, place pages and result rows ask for them: the downloaded
 * [regions] and the custom [areas] together.
 *
 * - **Search:** both answer. A place both have is the region's (it has the address); a street of
 *   an area, which has no OpenStreetMap element, gives way to the region's street of the same name
 *   within [SAME_STREET_METERS].
 * - **Details:** of the two, the ones fetched last: an area's Overpass answer of this week before
 *   a region's file of last month, and the other way round.
 * - **District and town:** a region's, whose labels are all of OpenStreetMap's, before an area's,
 *   whose labels are those its map tiles draw.
 */
class OfflineSources(
    private val regions: RegionSearch,
    private val areas: OfflinePlaceSearch,
    private val areaDetails: KeptPlaceDetails,
    private val areaLocalities: OfflineLocality,
) : OfflinePlaceSearch,
    KeptPlaceDetails,
    OfflineLocality {
    override suspend fun search(
        query: String,
        area: SearchArea,
    ): List<OfflinePlace>? {
        val fromRegions = regions.search(query, area)
        val fromAreas = areas.search(query, area)
        if (fromRegions == null || fromAreas == null) return fromRegions ?: fromAreas
        val streets = fromRegions.filter { it.key == "highway" }
        val others =
            fromAreas.filterNot { place ->
                place.osm == null &&
                    streets.any { it.name == place.name && distanceMeters(it.point, place.point) <= SAME_STREET_METERS }
            }
        return ordered(fromRegions + others, normalizeForMatch(query), area)
    }

    override val hasAddresses: Boolean get() = regions.hasAddresses

    override fun detailsOf(osm: OsmId): KeptDetails? {
        val region = regions.detailsOf(osm)
        val area = areaDetails.detailsOf(osm)
        return listOfNotNull(area, region).maxByOrNull { it.fetchedAt }
    }

    override fun localityOf(
        osm: OsmId?,
        point: GeoPoint,
        name: String?,
    ): String? = if (regions.covers(point)) regions.localityOf(osm, point, name) else areaLocalities.localityOf(osm, point, name)

    private companion object {
        /** As the pieces of one street in an area's index: nearer than this, two streets of one name are one. */
        const val SAME_STREET_METERS = 1_500.0
    }
}
