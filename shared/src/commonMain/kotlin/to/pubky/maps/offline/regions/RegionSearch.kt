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
import to.pubky.maps.offline.isNamed
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.KeptPlaceDetails
import to.pubky.maps.place.OfflineLocality
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.TimedBitcoin
import to.pubky.maps.place.TimedBitcoinPlaces
import to.pubky.maps.place.TimedMotorhome
import to.pubky.maps.place.TimedMotorhomePlaces
import to.pubky.maps.place.TimedVegan
import to.pubky.maps.place.TimedVeganPlaces
import to.pubky.maps.place.TimedWheelchair
import to.pubky.maps.place.TimedWheelchairPlaces
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.normalizeForMatch
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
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
 * region is deleted or an update replaced it ([closeGone] closes those at once). A file in a format
 * this app does not read, or one SQLite finds damaged, is left out and not tried again until its
 * region changes: the region then draws but is not searched. A file that could not be opened or
 * read for another reason (its SD card is out of the phone) is tried again at a question
 * [retryAfter] later. [detailsOf], [localityOf], [timedWheelchairIn], [timedBitcoinIn] and
 * [timedVeganIn] block on disk.
 */
class RegionSearch(
    private val phone: StateFlow<RegionsState>,
    private val pathOf: (RegionPack, PackFile) -> Path?,
    private val open: (Path) -> SqliteReader,
    private val lock: Lock,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /** Told how long a search of the regions took and how many places it found (for the logs of debug builds); never the text. */
    private val searched: ((millis: Long, places: Int) -> Unit)? = null,
    /** How long a file that could not be opened is left alone: a result row asks for its details as it draws. */
    private val retryAfter: Duration = 10.seconds,
) : OfflinePlaceSearch,
    KeptPlaceDetails,
    OfflineLocality,
    TimedWheelchairPlaces,
    TimedBitcoinPlaces,
    TimedVeganPlaces,
    TimedMotorhomePlaces {
    /** A region's search file as opened: [file] is null when it is in a format this app does not read. */
    private class Opened(
        val pack: RegionPack,
        val source: PackFile,
        val file: RegionSearchFile?,
    )

    @Volatile
    private var opened: Map<String, Opened> = emptyMap()

    /** The files that could not be opened, by region, with when they were tried last; read and written under [lock]. */
    private val failed = HashMap<String, Pair<PackFile, TimeMark>>()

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
            var current = withoutGone(wanted.mapValues { it.value.second })
            for ((id, region) in wanted) {
                if (id in current) continue
                val (pack, source) = region
                if (failed[id]?.let { (file, at) -> file == source && at.elapsedNow() < retryAfter } == true) continue
                val path = pathOf(pack, source) ?: continue
                val file =
                    try {
                        RegionSearchFile.open(open(path))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: RegionSearchFormatException) {
                        null
                    } catch (e: SqliteDamagedException) {
                        null
                    } catch (e: Exception) {
                        // Not readable now (the storage went, the disk failed): a later question tries again.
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

    /** [opened] without the files of regions that are no longer [wanted] (by id, each with its search file), which are closed. */
    private fun withoutGone(wanted: Map<String, PackFile>): Map<String, Opened> {
        val gone = opened.filter { (id, open) -> wanted[id] != open.source }
        gone.values.forEach { open -> runCatching { open.file?.close() } }
        return opened - gone.keys
    }

    /**
     * Closes the search files of regions that left the phone or were updated since they were opened,
     * so a deleted region's file is freed when it is deleted, not at the next search. Opens nothing.
     */
    fun closeGone() {
        lock.withLock {
            val wanted =
                phone.value.installed
                    .mapNotNull { pack -> pack.file(RegionFileKind.Search)?.let { pack.id to it } }
                    .toMap()
            opened = withoutGone(wanted)
        }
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
            // Every word, a repeated one too: "1.1" is a house number typed as "1 1".
            val words = typed.split(' ').filter { it.isNotEmpty() }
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

    /** Places matching any OSM tag in [tags] across the downloaded regions, nearest first. */
    override suspend fun searchCategory(
        tags: List<OsmTag>,
        area: SearchArea,
        requiredFacts: Map<String, Set<String>>,
    ): List<OfflinePlace>? =
        withContext(io) {
            val files = files()
            if (files.isEmpty()) return@withContext null
            if (tags.isEmpty()) return@withContext emptyList()
            val found =
                coroutineScope {
                    files
                        .map { open ->
                            async {
                                val file = open.file ?: return@async emptyList()
                                try {
                                    file.placesByTags(tags, area, requiredFacts)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    emptyList()
                                }
                            }
                        }.awaitAll()
                        .flatten()
                }
            ordered(found, typed = "", area = area)
        }

    override suspend fun hasFactKeys(
        keys: Set<String>,
        area: SearchArea,
    ): Boolean? =
        withContext(io) {
            val files = files()
            if (files.isEmpty()) return@withContext null
            if (keys.isEmpty()) return@withContext true
            val covering = files.filter { it.file?.covers(area.centre) == true }.ifEmpty { files }
            covering.any { open ->
                val file = open.file ?: return@any false
                try {
                    keys.any { key -> file.hasDetailKey(key) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    false
                }
            }
        }

    /** The details of [osm] from the region with the newest data that has any. */
    override fun detailsOf(osm: OsmId): KeptDetails? =
        files()
            .sortedByDescending { it.pack.mapData ?: it.pack.built }
            .firstNotNullOfOrNull { open ->
                val facts = runCatching { open.file?.detailsOf(osm) }.getOrNull() ?: return@firstNotNullOfOrNull null
                KeptDetails(
                    facts,
                    fetchedAt = open.pack.mapData ?: open.pack.built,
                    askedPlugs = facts.keys.any { it.startsWith("socket:") },
                )
            }

    private inline fun <T> timedFromRegions(crossinline read: (RegionSearchFile, Long) -> List<T>): List<T> =
        files()
            .sortedByDescending { it.pack.mapData ?: it.pack.built }
            .flatMap { open ->
                val at = open.pack.mapData ?: open.pack.built
                runCatching { open.file?.let { read(it, at) } }.getOrNull().orEmpty()
            }

    /**
     * The qualifying elements in [box] whose details the regions keep, paired with each region's
     * data time (`place = null` when `wheelchair` is absent).
     */
    override fun timedWheelchairIn(box: GeoBox): List<TimedWheelchair> = timedFromRegions { file, at -> file.timedWheelchairIn(box, at) }

    /**
     * The qualifying elements in [box] whose details the regions keep, paired with each region's
     * data time (`place = null` when bitcoin tags are absent).
     */
    override fun timedBitcoinIn(box: GeoBox): List<TimedBitcoin> = timedFromRegions { file, at -> file.timedBitcoinIn(box, at) }

    /**
     * The qualifying elements in [box] whose details the regions keep, paired with each region's
     * data time (`place = null` when `diet:vegan` is absent).
     */
    override fun timedVeganIn(box: GeoBox): List<TimedVegan> = timedFromRegions { file, at -> file.timedVeganIn(box, at) }

    override fun timedMotorhomeIn(box: GeoBox): List<TimedMotorhome> = timedFromRegions { file, at -> file.timedMotorhomeIn(box, at) }

    /** The district and town of [point] by the labels of the first region that has places around it; null when none has. */
    override fun localityOf(
        osm: OsmId?,
        point: GeoPoint,
        name: String?,
    ): String? = located(point, name)?.name

    /**
     * What the first region with places around [point] says of where it lies; null when no region
     * on the phone has places there.
     */
    internal fun located(
        point: GeoPoint,
        name: String?,
    ): Located? = files().firstNotNullOfOrNull { open -> runCatching { open.file?.localityOf(point, name) }.getOrNull() }

    companion object {
        /** Houses one region hands in for a query that names a street and a number, besides the places at their address and their street. */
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
    val (exact, others) = once.partition { it.isNamed(typed) }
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
 * - **District and town:** where a region has places around the point, the region's, whose labels
 *   are all of OpenStreetMap's (also when no label reaches the point); elsewhere an area's, whose
 *   labels are those its map tiles draw. A region's box reaches over its neighbours, where it has no
 *   places: a custom area there still names its own.
 */
class OfflineSources(
    private val regions: RegionSearch,
    private val areas: OfflinePlaceSearch,
    private val areaDetails: KeptPlaceDetails,
    private val areaLocalities: OfflineLocality,
    private val areaWheelchair: TimedWheelchairPlaces =
        object : TimedWheelchairPlaces {
            override fun timedWheelchairIn(box: GeoBox): List<TimedWheelchair> = emptyList()
        },
    private val areaBitcoin: TimedBitcoinPlaces =
        object : TimedBitcoinPlaces {
            override fun timedBitcoinIn(box: GeoBox): List<TimedBitcoin> = emptyList()
        },
    private val areaVegan: TimedVeganPlaces =
        object : TimedVeganPlaces {
            override fun timedVeganIn(box: GeoBox): List<TimedVegan> = emptyList()
        },
    private val areaMotorhome: TimedMotorhomePlaces =
        object : TimedMotorhomePlaces {
            override fun timedMotorhomeIn(box: GeoBox): List<TimedMotorhome> = emptyList()
        },
    private val overture: RegionOverture? = null,
    private val hiddenOverture: () -> Set<String> = { emptySet() },
) : OfflinePlaceSearch,
    KeptPlaceDetails,
    OfflineLocality,
    TimedWheelchairPlaces,
    TimedBitcoinPlaces,
    TimedVeganPlaces,
    TimedMotorhomePlaces {
    override suspend fun search(
        query: String,
        area: SearchArea,
    ): List<OfflinePlace>? {
        val fromRegions = regions.search(query, area)
        val fromAreas =
            try {
                areas.search(query, area)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The areas' index cannot be read: a region's answer is the answer; without one the failure is the caller's.
                if (fromRegions == null) throw e
                null
            }
        val fromOverture = overture?.search(query, area, hiddenOverture())
        if (fromRegions == null && fromAreas == null && fromOverture == null) return null
        val osmPlaces =
            when {
                fromRegions == null || fromAreas == null -> {
                    (fromRegions ?: fromAreas).orEmpty()
                }

                else -> {
                    val streets = fromRegions.filter { it.key == "highway" }
                    val others =
                        fromAreas.filterNot { place ->
                            place.osm == null &&
                                streets.any { it.name == place.name && distanceMeters(it.point, place.point) <= SAME_STREET_METERS }
                        }
                    ordered(fromRegions + others, normalizeForMatch(query), area)
                }
            }
        if (fromOverture.isNullOrEmpty()) return osmPlaces
        return osmPlaces + fromOverture
    }

    override suspend fun searchCategory(
        tags: List<OsmTag>,
        area: SearchArea,
        requiredFacts: Map<String, Set<String>>,
    ): List<OfflinePlace>? {
        val fromRegions = regions.searchCategory(tags, area, requiredFacts)
        val fromAreas =
            try {
                areas.searchCategory(tags, area, requiredFacts)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (fromRegions == null) throw e
                null
            }
        if (fromRegions == null && fromAreas == null) return null
        return ordered((fromRegions.orEmpty() + fromAreas.orEmpty()), typed = "", area = area)
    }

    override suspend fun hasFactKeys(
        keys: Set<String>,
        area: SearchArea,
    ): Boolean? {
        val fromRegions = regions.hasFactKeys(keys, area)
        val fromAreas =
            try {
                areas.hasFactKeys(keys, area)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        if (fromRegions == null && fromAreas == null) return null
        return fromRegions == true || fromAreas == true
    }

    override fun detailsOf(osm: OsmId): KeptDetails? {
        val region = regions.detailsOf(osm)
        val area = areaDetails.detailsOf(osm)
        return listOfNotNull(area, region).maxByOrNull { it.fetchedAt }
    }

    override fun detailsOfOverture(
        overtureId: String,
        point: GeoPoint?,
    ): KeptDetails? = overture?.detailsOfOverture(overtureId, point)

    /** Looks up a bookmarked or collected Overture place by its target [uri]. */
    suspend fun overturePlace(uri: String): PlaceRef? {
        val ov = overture?.findPlace(uri) ?: return null
        val target = ov.uri ?: return null
        return PlaceRef(
            uri = target,
            name = ov.name,
            point = ov.point,
            osm = null,
            source = PlaceSource.Overture,
            address = ov.address,
            category = ov.category,
            locality = ov.locality,
            overtureId = ov.overtureId,
            hasPubkyUri = true,
        )
    }

    override fun timedWheelchairIn(box: GeoBox): List<TimedWheelchair> =
        regions.timedWheelchairIn(box) + areaWheelchair.timedWheelchairIn(box)

    override fun timedBitcoinIn(box: GeoBox): List<TimedBitcoin> = regions.timedBitcoinIn(box) + areaBitcoin.timedBitcoinIn(box)

    override fun timedVeganIn(box: GeoBox): List<TimedVegan> = regions.timedVeganIn(box) + areaVegan.timedVeganIn(box)

    override fun timedMotorhomeIn(box: GeoBox): List<TimedMotorhome> =
        (regions.timedMotorhomeIn(box) + areaMotorhome.timedMotorhomeIn(box))
            .groupBy { it.osm }
            .values
            .map { candidates -> candidates.maxBy { it.fetchedAt } }

    override fun localityOf(
        osm: OsmId?,
        point: GeoPoint,
        name: String?,
    ): String? {
        val located = regions.located(point, name) ?: return areaLocalities.localityOf(osm, point, name)
        return located.name
    }

    private companion object {
        /** As the pieces of one street in an area's index: nearer than this, two streets of one name are one. */
        const val SAME_STREET_METERS = 1_500.0
    }
}
