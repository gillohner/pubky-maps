package to.pubky.maps.offline.regions

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull

/**
 * The regions' polygons (the manifest's `boundaries` file, Geofabrik's polygons), to find the region
 * a point of the map is in. A polygon is a list of rings, the first its outline and the others its
 * holes, each a flat list of longitude, latitude pairs.
 */
class RegionBoundaries(
    private val shapes: Map<String, Shape>,
) {
    class Shape(
        val polygons: List<List<DoubleArray>>,
    ) {
        val west = polygons.minOf { ring -> ring.first().lonMin() }
        val east = polygons.maxOf { ring -> ring.first().lonMax() }
        val south = polygons.minOf { ring -> ring.first().latMin() }
        val north = polygons.maxOf { ring -> ring.first().latMax() }
        val area: Double get() = (east - west) * (north - south)

        fun contains(
            lon: Double,
            lat: Double,
        ): Boolean {
            if (lon < west || lon > east || lat < south || lat > north) return false
            return polygons.any { rings -> inside(rings.first(), lon, lat) && rings.drop(1).none { inside(it, lon, lat) } }
        }
    }

    /**
     * The smallest of the regions [candidates] (ids) whose polygon holds the point, by the box around
     * it; null when none does. Geofabrik's polygons overlap at borders, so a point there may be in two.
     */
    fun smallestAt(
        lon: Double,
        lat: Double,
        candidates: Collection<String>,
    ): String? =
        candidates
            .mapNotNull { id ->
                shapes[id]?.takeIf { it.contains(lon, lat) }?.let { id to it.area }
            }.minByOrNull { it.second }
            ?.first

    /** Whether [id] has a loaded boundary polygon in this table. */
    fun hasShape(id: String): Boolean = id in shapes

    companion object {
        /** Reads a GeoJSON FeatureCollection of Polygons and MultiPolygons with the regions' ids; null when it is not one. */
        fun parse(text: String): RegionBoundaries? {
            val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
            val features = root["features"] as? JsonArray ?: return null
            val shapes = HashMap<String, Shape>()
            for (feature in features) {
                feature as? JsonObject ?: continue
                val id =
                    (feature["id"] as? JsonPrimitive)?.content
                        ?: ((feature["properties"] as? JsonObject)?.get("id") as? JsonPrimitive)?.content
                val geometry = feature["geometry"] as? JsonObject ?: continue
                val coordinates = geometry["coordinates"] as? JsonArray ?: continue
                val polygons =
                    when ((geometry["type"] as? JsonPrimitive)?.content) {
                        "Polygon" -> listOfNotNull(polygonOf(coordinates))
                        "MultiPolygon" -> coordinates.mapNotNull { (it as? JsonArray)?.let(::polygonOf) }
                        else -> emptyList()
                    }
                if (id != null && polygons.isNotEmpty()) shapes[id] = Shape(polygons)
            }
            return RegionBoundaries(shapes)
        }

        /** A polygon's rings, its outline first; null when the outline cannot be read (a hole must not take its place). */
        private fun polygonOf(rings: JsonArray): List<DoubleArray>? =
            rings
                .map { ring ->
                    val points = (ring as? JsonArray) ?: return@map null
                    val flat = DoubleArray(points.size * 2)
                    points.forEachIndexed { i, point ->
                        val pair = point as? JsonArray ?: return@map null
                        flat[2 * i] = (pair.getOrNull(0) as? JsonPrimitive)?.doubleOrNull ?: return@map null
                        flat[2 * i + 1] = (pair.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return@map null
                    }
                    flat.takeIf { it.size >= 6 }
                }.takeIf { it.isNotEmpty() && it.first() != null }
                ?.filterNotNull()
    }
}

/** Whether the ring (flat longitude, latitude pairs) holds the point: the crossings of a ray to the east. */
private fun inside(
    ring: DoubleArray,
    lon: Double,
    lat: Double,
): Boolean {
    var inside = false
    var j = ring.size - 2
    var i = 0
    while (i < ring.size) {
        val xi = ring[i]
        val yi = ring[i + 1]
        val xj = ring[j]
        val yj = ring[j + 1]
        if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) inside = !inside
        j = i
        i += 2
    }
    return inside
}

private fun DoubleArray.lonMin() = indices.step(2).minOf { this[it] }

private fun DoubleArray.lonMax() = indices.step(2).maxOf { this[it] }

private fun DoubleArray.latMin() = (1 until size step 2).minOf { this[it] }

private fun DoubleArray.latMax() = (1 until size step 2).maxOf { this[it] }

private fun IntRange.step(n: Int) = this step n
