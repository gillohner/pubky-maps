package to.pubky.maps.place

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import to.pubky.maps.config.readBundledAssetText
import to.pubky.maps.links.GeoPoint
import kotlin.concurrent.Volatile

/**
 * Looks up the IANA [TimeZone] of any land or coastal coordinate worldwide from the bundled
 * simplified `timezone-boundary-builder` polygons (`place/timezones.tsv.gz`), loaded off the main
 * thread. While loading (or on targets without bundled assets), falls back in memory to the
 * Central European Time boxes without blocking on disk reads.
 */
object PlaceTimeZones {
    private const val ASSET_PATH = "place/timezones.tsv.gz"

    internal class ZonePolygon(
        val zone: TimeZone,
        val polygons: List<BoundaryPolygon>,
        val bboxArea: Float,
    )

    private val loadMutex = Mutex()

    @Volatile
    private var loaded: List<ZonePolygon>? = null

    private val _version = MutableStateFlow(0)

    /** Increments once bundled time zone polygons finish loading, so open UI clocks re-evaluate. */
    val version: StateFlow<Int> = _version.asStateFlow()

    suspend fun ensureLoaded(io: CoroutineDispatcher = Dispatchers.IO) {
        if (loaded != null) return
        loadMutex.withLock {
            if (loaded != null) return
            val parsed = withContext(io) { readBundledAssetText(ASSET_PATH)?.let(::parse) }
            if (parsed != null) {
                loaded = parsed
                _version.update { it + 1 }
            }
        }
    }

    /**
     * Returns the IANA [TimeZone] at [point], or null over open ocean (or outside known boxes before
     * bundled boundaries finish loading).
     */
    fun timeZoneAt(point: GeoPoint): TimeZone? {
        if (!point.lat.isFinite() || !point.lon.isFinite()) return null
        if (point.lat !in -90.0..90.0 || point.lon !in -180.0..180.0) return null
        val all = loaded ?: return fallbackCentralEuropeTimeZone(point)
        return findContainingOrNearest(all, point.lon, point.lat) { it.polygons }?.zone
    }

    internal fun resolveTimeZone(zoneId: String): TimeZone? {
        val id = CIVIL_TIME_ZONES[zoneId] ?: zoneId
        return runCatching { TimeZone.of(id) }.getOrNull()
            ?: LEGACY_TZ_ALIASES[id]?.firstNotNullOfOrNull { legacy ->
                runCatching { TimeZone.of(legacy) }.getOrNull()
            }
    }

    internal fun parse(text: String): List<ZonePolygon> {
        val result = ArrayList<ZonePolygon>(1100)
        var zone: TimeZone? = null
        var curOuter: BoundaryRing? = null
        var curBounds: FloatArray? = null
        var curHoles = ArrayList<BoundaryRing>()

        fun flushPolygon() {
            val z = zone
            val outer = curOuter
            val b = curBounds
            val holes = curHoles
            // Cleared first: a polygon of a zone this phone does not know must not pass to the next zone.
            curOuter = null
            curBounds = null
            curHoles = ArrayList()
            if (z == null || outer == null || b == null) return
            val area = (b[2] - b[0]) * (b[3] - b[1])
            result += ZonePolygon(z, listOf(BoundaryPolygon(b[0], b[1], b[2], b[3], outer, holes)), area)
        }

        for (line in text.lineSequence()) {
            if (line.isEmpty()) continue
            when {
                line.startsWith("Z\t") -> {
                    flushPolygon()
                    zone = resolveTimeZone(line.substring(2).trim())
                }

                line.startsWith("P\t") -> {
                    flushPolygon()
                    val secondTab = line.indexOf('\t', 2)
                    if (secondTab > 2) {
                        val b = parseBoundaryBounds(line.substring(2, secondTab))
                        val ring = parseBoundaryRing(line.substring(secondTab + 1))
                        if (b != null && ring != null) {
                            curBounds = b
                            curOuter = ring
                        }
                    }
                }

                line.startsWith("H\t") -> {
                    parseBoundaryRing(line.substring(2))?.let { curHoles += it }
                }
            }
        }
        flushPolygon()
        // Check smaller polygons first so enclaves and exclaves match before surrounding zones.
        result.sortBy { it.bboxArea }
        return result
    }
}

/** Zones whose shops post their hours in another zone's time: all of China keeps Beijing time officially. */
private val CIVIL_TIME_ZONES: Map<String, String> = mapOf("Asia/Urumqi" to "Asia/Shanghai")

/** Older Android API levels ship tzdb before recent IANA renames and splits. */
private val LEGACY_TZ_ALIASES: Map<String, List<String>> =
    mapOf(
        "Europe/Kyiv" to listOf("Europe/Kiev"),
        "America/Nuuk" to listOf("America/Godthab"),
        "America/Ciudad_Juarez" to listOf("America/Ojinaga"),
        "Pacific/Kanton" to listOf("Pacific/Enderbury"),
        "Asia/Qostanay" to listOf("Asia/Qyzylorda"),
        "Asia/Atyrau" to listOf("Asia/Aqtau"),
        "Asia/Famagusta" to listOf("Asia/Nicosia"),
        "Asia/Yangon" to listOf("Asia/Rangoon"),
        "Asia/Ho_Chi_Minh" to listOf("Asia/Saigon"),
        "Asia/Kolkata" to listOf("Asia/Calcutta"),
        "Asia/Kathmandu" to listOf("Asia/Katmandu"),
        "Europe/Ulyanovsk" to listOf("Europe/Samara"),
        "Europe/Saratov" to listOf("Europe/Samara"),
        "America/Punta_Arenas" to listOf("America/Santiago"),
        "America/Coyhaique" to listOf("America/Punta_Arenas", "America/Santiago"),
    )

private val CENTRAL_EUROPEAN_TIME: TimeZone = TimeZone.of("Europe/Zurich")

private class Box(
    val south: Double,
    val north: Double,
    val west: Double,
    val east: Double,
) {
    fun holds(point: GeoPoint): Boolean = point.lat in south..north && point.lon in west..east
}

/**
 * In-memory fallback used only before `timezones.tsv.gz` finishes loading (or where assets are
 * absent), avoiding any main-thread disk read.
 */
internal fun fallbackCentralEuropeTimeZone(point: GeoPoint): TimeZone? =
    CENTRAL_EUROPEAN_TIME.takeIf { CENTRAL_EUROPE.any { it.holds(point) } }

private val CENTRAL_EUROPE =
    listOf(
        Box(south = 37.6, north = 55.1, west = 5.8, east = 19.0),
        Box(south = 37.2, north = 50.5, west = -1.8, east = 5.8),
        Box(south = 37.2, north = 43.8, west = -6.1, east = -1.8),
        Box(south = 36.0, north = 37.2, west = -7.0, east = -1.8),
        Box(south = 43.8, north = 48.9, west = -5.2, east = -1.8),
        Box(south = 50.5, north = 53.7, west = 1.8, east = 5.8),
        Box(south = 49.1, north = 54.2, west = 19.0, east = 22.5),
        Box(south = 45.0, north = 48.5, west = 19.0, east = 20.2),
    )
