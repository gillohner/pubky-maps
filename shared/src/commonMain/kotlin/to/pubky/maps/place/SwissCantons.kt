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
     * Returns the two-letter Swiss canton code at [point] when polygons are already loaded, or
     * null before loading or outside Switzerland.
     */
    fun cantonCodeIfLoaded(point: GeoPoint): String? {
        if (!point.lat.isFinite() || !point.lon.isFinite()) return null
        if (point.lat !in MIN_CH_LAT..MAX_CH_LAT || point.lon !in MIN_CH_LON..MAX_CH_LON) return null
        val all = loader.current() ?: return null
        return findContainingOrNearest(all, point.lon, point.lat) { it.polygons }?.code
    }

    internal fun parse(text: String): List<CantonPolygon> {
        val result = ArrayList<CantonPolygon>(64)
        var code: String? = null
        var curOuter: BoundaryRing? = null
        var curBounds: FloatArray? = null
        var curHoles = ArrayList<BoundaryRing>()

        fun flushPolygon() {
            val canton = code
            val outer = curOuter
            val bounds = curBounds
            val holes = curHoles
            curOuter = null
            curBounds = null
            curHoles = ArrayList()
            if (canton == null || outer == null || bounds == null) return
            val area = (bounds[2] - bounds[0]) * (bounds[3] - bounds[1])
            result += CantonPolygon(canton, listOf(BoundaryPolygon(bounds[0], bounds[1], bounds[2], bounds[3], outer, holes)), area)
        }

        for (line in text.lineSequence()) {
            if (line.isEmpty()) continue
            when {
                line.startsWith("C\t") -> {
                    flushPolygon()
                    code =
                        line
                            .substring(2)
                            .trim()
                            .uppercase()
                            .takeIf { it.length == 2 }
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
        // Smallest polygons first so enclaves/exclaves (such as Basel-Stadt or Engelberg) match before surrounding cantons.
        result.sortBy { it.bboxArea }
        return result
    }
}
