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
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.WordSearch
import to.pubky.maps.offline.isNamed
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.normalizeForMatch
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Search and place details from the Overture Maps places files of the downloaded regions
 * ([phone], each region's file of kind [RegionFileKind.Overture] at [pathOf]): queried offline
 * alongside [RegionSearch], with results ranked below OpenStreetMap results.
 */
class RegionOverture(
    private val phone: StateFlow<RegionsState>,
    private val pathOf: (RegionPack, PackFile) -> Path?,
    private val open: (Path) -> SqliteReader,
    private val lock: Lock,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val searched: ((millis: Long, places: Int) -> Unit)? = null,
    private val retryAfter: Duration = 10.seconds,
) {
    private class Opened(
        val pack: RegionPack,
        val source: PackFile,
        val file: RegionOvertureFile?,
    )

    @Volatile
    private var opened: Map<String, Opened> = emptyMap()

    private val failed = HashMap<String, Pair<PackFile, TimeMark>>()

    private fun files(): List<Opened> =
        lock.withLock {
            val wanted =
                phone.value.installed
                    .mapNotNull { pack -> pack.file(RegionFileKind.Overture)?.let { pack to it } }
                    .associateBy { it.first.id }
            var current = withoutGone(wanted.mapValues { it.value.second })
            for ((id, region) in wanted) {
                if (id in current) continue
                val (pack, source) = region
                if (failed[id]?.let { (file, at) -> file == source && at.elapsedNow() < retryAfter } == true) continue
                val path = pathOf(pack, source) ?: continue
                val file =
                    try {
                        RegionOvertureFile.open(open(path))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: RegionSearchFormatException) {
                        null
                    } catch (_: SqliteDamagedException) {
                        null
                    } catch (_: Exception) {
                        failed[id] = source to TimeSource.Monotonic.markNow()
                        continue
                    }
                failed -= id
                current = current + (id to Opened(pack, source, file))
            }
            failed.keys.retainAll(wanted.keys)
            opened = current
            current.values.filter { it.file != null }
        }

    private fun withoutGone(wanted: Map<String, PackFile>): Map<String, Opened> {
        val gone = opened.filter { (id, open) -> wanted[id] != open.source }
        gone.values.forEach { open -> runCatching { open.file?.close() } }
        return opened - gone.keys
    }

    /** Closes the Overture files of regions that left the phone or were updated since they were opened. */
    fun closeGone() {
        lock.withLock {
            val wanted =
                phone.value.installed
                    .mapNotNull { pack -> pack.file(RegionFileKind.Overture)?.let { pack.id to it } }
                    .toMap()
            opened = withoutGone(wanted)
        }
    }

    /**
     * Overture places in the downloaded regions matching [query], excluding any [hiddenIds] the user
     * marked "Not here?"; null when no region on the phone holds an Overture file.
     */
    suspend fun search(
        query: String,
        area: SearchArea,
        hiddenIds: Set<String> = emptySet(),
    ): List<OfflinePlace>? =
        withContext(io) {
            val files = files()
            if (files.isEmpty()) return@withContext null
            val started = TimeSource.Monotonic.markNow()
            val typed = normalizeForMatch(query)
            if (typed.isBlank()) return@withContext emptyList()
            val found =
                coroutineScope {
                    files
                        .map { open ->
                            async {
                                val file = open.file ?: return@async emptyList()
                                try {
                                    WordSearch(file).search(query, area)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    emptyList()
                                }
                            }
                        }.awaitAll()
                        .flatten()
                }.filterNot { it.overtureId != null && it.overtureId in hiddenIds }
            orderedOverture(found, typed, area).also { searched?.invoke(started.elapsedNow().inWholeMilliseconds, it.size) }
        }

    /** Looks up a bookmarked or collected Overture place by its target [uri] across downloaded regions. */
    suspend fun findPlace(uri: String): OfflinePlace? =
        withContext(io) {
            val files = files()
            if (files.isEmpty()) return@withContext null
            files
                .sortedByDescending { it.pack.mapData ?: it.pack.built }
                .firstNotNullOfOrNull { open ->
                    val file = open.file ?: return@firstNotNullOfOrNull null
                    runCatching { file.findPlace(uri) }.getOrNull()
                }
        }

    /** The Overture details (website, phone, email) kept for [ovId], from the newest region that has them. */
    fun detailsOfOverture(
        ovId: String,
        point: GeoPoint?,
    ): KeptDetails? =
        files()
            .sortedByDescending { it.pack.mapData ?: it.pack.built }
            .firstNotNullOfOrNull { open ->
                val file = open.file ?: return@firstNotNullOfOrNull null
                if (point != null && !file.covers(point)) return@firstNotNullOfOrNull null
                val facts = runCatching { file.detailsOf(ovId, point) }.getOrNull() ?: return@firstNotNullOfOrNull null
                KeptDetails(facts, fetchedAt = open.pack.mapData ?: open.pack.built)
            }
}

private fun orderedOverture(
    places: List<OfflinePlace>,
    typed: String,
    area: SearchArea,
): List<OfflinePlace> {
    val view = area.viewToAsk
    val once = places.distinctBy { it.overtureId ?: it }
    val (exact, others) = once.partition { it.isNamed(typed) }
    val nearest = compareBy<OfflinePlace> { distanceMeters(it.point, area.centre) }
    val (inside, outside) = (exact.sortedWith(nearest) + others.sortedWith(nearest)).partition { view?.contains(it.point) == true }
    return inside.take(WordSearch.RESULTS) + outside.take(WordSearch.RESULTS)
}
