package to.pubky.maps.place

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.StateFlow
import to.pubky.maps.config.BundledAssetLoader
import to.pubky.maps.config.TestOnlyReset
import to.pubky.maps.links.GeoPoint

/**
 * Looks up the two-letter Swiss canton code (`"ZH"`, `"LU"`, ...) for any point inside
 * Switzerland from the bundled simplified `swissBOUNDARIES3D` polygons (`place/ch-cantons.tsv.gz`),
 * loaded off the main thread.
 */
object SwissCantons {
    private const val ASSET_PATH = "place/ch-cantons.tsv.gz"
    private const val MIN_CH_LAT = 45.7
    private const val MAX_CH_LAT = 47.9
    private const val MIN_CH_LON = 5.8
    private const val MAX_CH_LON = 10.6

    internal class CantonPolygon(
        val code: String,
        val polygons: List<BoundaryPolygon>,
        val bboxArea: Float,
    )

    private val loader = BundledAssetLoader(ASSET_PATH, ::parse)

    /** Increments once bundled Swiss canton polygons finish loading so open car park rules refresh. */
    val version: StateFlow<Int> get() = loader.version

    val isLoaded: Boolean get() = loader.isLoaded

    suspend fun ensureLoaded(io: CoroutineDispatcher = Dispatchers.IO) = loader.ensureLoaded(io)

    @TestOnlyReset
    fun clearLoadedForTest() = loader.clearForTest()

    /**
     * Returns true when [point] lies within the generous bounding box of Switzerland (so callers can
     * load canton polygons in parallel with country polygons when a point might be Swiss).
     */
    internal fun isNearSwitzerland(point: GeoPoint): Boolean =
        point.lat.isFinite() &&
            point.lon.isFinite() &&
            point.lat in MIN_CH_LAT..MAX_CH_LAT &&
            point.lon in MIN_CH_LON..MAX_CH_LON

    /**
     * Returns the two-letter Swiss canton code strictly containing [point] when polygons are already
     * loaded, or null before loading or outside all cantons (including foreign enclaves and lakes).
     */
    fun cantonCodeIfLoaded(point: GeoPoint): String? {
        if (!isNearSwitzerland(point)) return null
        val all = loader.current() ?: return null
        return all.firstOrNull { canton -> canton.polygons.any { it.contains(point.lon, point.lat) } }?.code
    }

    /**
     * Returns distinct two-letter Swiss canton codes whose polygon lies within [radiusMeters] of
     * [point] when polygons are already loaded.
     */
    internal fun nearbyCantonCodesIfLoaded(
        point: GeoPoint,
        radiusMeters: Double,
    ): List<String> {
        if (!isNearSwitzerland(point)) return emptyList()
        val all = loader.current() ?: return emptyList()
        val seen = LinkedHashSet<String>(4)
        for (canton in all) {
            if (canton.code in seen) continue
            if (canton.polygons.any { it.isWithinMeters(point.lon, point.lat, radiusMeters) }) {
                seen += canton.code
            }
        }
        return seen.toList()
    }

    internal fun parse(text: String): List<CantonPolygon>? {
        val result = ArrayList<CantonPolygon>(64)
        val seenCantons = HashSet<String>(SWISS_CANTON_NAMES.size)
        var code: String? = null
        var curOuter: BoundaryRing? = null
        var curBounds: FloatArray? = null
        var curHoles = ArrayList<BoundaryRing>()

        fun flushPolygon(): Boolean {
            val canton = code
            val outer = curOuter
            val bounds = curBounds
            val holes = curHoles
            curOuter = null
            curBounds = null
            curHoles = ArrayList()
            if (outer == null && bounds == null) return holes.isEmpty()
            if (canton == null || outer == null || bounds == null) return false
            val area = (bounds[2] - bounds[0]) * (bounds[3] - bounds[1])
            if (!area.isFinite()) return false
            seenCantons += canton
            result += CantonPolygon(canton, listOf(BoundaryPolygon(bounds[0], bounds[1], bounds[2], bounds[3], outer, holes)), area)
            return true
        }

        for (line in text.lineSequence()) {
            if (line.isEmpty()) continue
            when {
                line.startsWith("C\t") -> {
                    if (!flushPolygon()) return null
                    val parsedCode = line.substring(2).trim().uppercase()
                    if (parsedCode !in SWISS_CANTON_NAMES) return null
                    code = parsedCode
                }

                line.startsWith("P\t") -> {
                    if (!flushPolygon()) return null
                    if (code == null) return null
                    val secondTab = line.indexOf('\t', 2)
                    if (secondTab <= 2) return null
                    val b = parseBoundaryBounds(line.substring(2, secondTab)) ?: return null
                    val ring = parseBoundaryRing(line.substring(secondTab + 1)) ?: return null
                    curBounds = b
                    curOuter = ring
                }

                line.startsWith("H\t") -> {
                    if (curOuter == null) return null
                    curHoles += parseBoundaryRing(line.substring(2)) ?: return null
                }

                else -> {
                    return null
                }
            }
        }
        if (!flushPolygon()) return null
        if (seenCantons != SWISS_CANTON_NAMES.keys) return null
        // Smallest polygons first so enclaves/exclaves (such as Basel-Stadt or Engelberg) match before surrounding cantons.
        result.sortBy { it.bboxArea }
        return result
    }
}
