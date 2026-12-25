package to.pubky.maps.search

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import to.pubky.maps.links.GeoPoint
import kotlin.concurrent.Volatile

/**
 * Looks up the country code and official languages of any coordinate on Earth from the bundled
 * Natural Earth 50m country polygons and CLDR territory languages (`countries.tsv.gz`).
 */
internal object CountryLanguages {
    private const val ASSET_NAME = "countries.tsv.gz"

    /** Coastal fallback radius (~33 km) when simplified 50m shorelines place a coastal city slightly offshore. */
    private const val COASTAL_TOLERANCE_DEG_SQ = 0.3 * 0.3

    private class Ring(
        val coords: FloatArray,
    ) {
        val count: Int get() = coords.size / 2

        fun contains(
            lon: Double,
            lat: Double,
        ): Boolean {
            var inside = false
            val n = count
            var j = n - 1
            for (i in 0 until n) {
                val xi = coords[2 * i].toDouble()
                val yi = coords[2 * i + 1].toDouble()
                val xj = coords[2 * j].toDouble()
                val yj = coords[2 * j + 1].toDouble()
                if ((yi > lat) != (yj > lat) && lon < (xj - xi) * (lat - yi) / (yj - yi) + xi) {
                    inside = !inside
                }
                j = i
            }
            return inside
        }

        fun distanceSqTo(
            lon: Double,
            lat: Double,
        ): Double {
            var best = Double.POSITIVE_INFINITY
            val n = count
            for (i in 0 until n) {
                val next = if (i + 1 < n) i + 1 else 0
                val ax = coords[2 * i].toDouble()
                val ay = coords[2 * i + 1].toDouble()
                val bx = coords[2 * next].toDouble()
                val by = coords[2 * next + 1].toDouble()
                val dx = bx - ax
                val dy = by - ay
                val len2 = dx * dx + dy * dy
                val d =
                    if (len2 == 0.0) {
                        (lon - ax) * (lon - ax) + (lat - ay) * (lat - ay)
                    } else {
                        val t = (((lon - ax) * dx + (lat - ay) * dy) / len2).coerceIn(0.0, 1.0)
                        val cx = ax + t * dx
                        val cy = ay + t * dy
                        (lon - cx) * (lon - cx) + (lat - cy) * (lat - cy)
                    }
                if (d < best) best = d
            }
            return best
        }
    }

    private class Polygon(
        val west: Float,
        val south: Float,
        val east: Float,
        val north: Float,
        val outer: Ring,
        val holes: List<Ring>,
    ) {
        fun mayContain(
            lon: Double,
            lat: Double,
            pad: Double = 0.0,
        ): Boolean = lon in (west - pad)..(east + pad) && lat in (south - pad)..(north + pad)

        fun contains(
            lon: Double,
            lat: Double,
        ): Boolean {
            if (!mayContain(lon, lat)) return false
            if (!outer.contains(lon, lat)) return false
            return holes.none { it.contains(lon, lat) }
        }
    }

    private class Country(
        val code: String,
        val languages: List<String>,
        val polygons: List<Polygon>,
    )

    @Volatile
    private var loaded: List<Country>? = null

    private fun countries(): List<Country> {
        loaded?.let { return it }
        val text = readSearchAssetText(ASSET_NAME) ?: return emptyList()
        return parse(text).also { loaded = it }
    }

    suspend fun ensureLoaded(io: CoroutineDispatcher = Dispatchers.IO) {
        if (loaded != null) return
        withContext(io) { countries() }
    }

    /** ISO 3166-1 alpha-2 country code for [point], or null over open ocean. */
    fun countryCodeOf(point: GeoPoint): String? = findCountry(point)?.code

    /**
     * Ordered language codes to match category words in:
     * 1. the phone's [phoneLanguage] (regional tag + base language),
     * 2. the official languages of the country at [centre] (regional dialect first),
     * 3. English (`"en"`).
     */
    fun languagesFor(
        centre: GeoPoint,
        phoneLanguage: String,
    ): List<String> {
        val out = LinkedHashSet<String>()
        addLanguageVariants(out, phoneLanguage)
        findCountry(centre)?.let { country ->
            // Prefer regional variant (e.g. pt-BR over pt, en-GB over en) before base code.
            val ordered =
                country.languages.sortedBy { lang ->
                    if (lang.contains('-')) 0 else 1
                }
            for (lang in ordered) addLanguageVariants(out, lang)
        }
        out.add("en")
        return out.toList()
    }

    private fun findCountry(point: GeoPoint): Country? {
        val all = countries()
        if (all.isEmpty()) return null
        val lon = point.lon
        val lat = point.lat
        all.firstOrNull { country -> country.polygons.any { it.contains(lon, lat) } }?.let { return it }
        // Coastal fallback when simplified 50m coastline puts a harbour/island slightly offshore.
        var best: Country? = null
        var bestDist = COASTAL_TOLERANCE_DEG_SQ
        for (country in all) {
            for (poly in country.polygons) {
                if (!poly.mayContain(lon, lat, pad = 0.35)) continue
                val d = poly.outer.distanceSqTo(lon, lat)
                if (d < bestDist) {
                    bestDist = d
                    best = country
                }
            }
        }
        return best
    }

    private fun addLanguageVariants(
        out: MutableSet<String>,
        raw: String,
    ) {
        val parts =
            raw
                .trim()
                .replace('_', '-')
                .split('-')
                .filter { it.isNotEmpty() }
        if (parts.isEmpty()) return
        val lang = parts.first().lowercase()
        val region = parts.drop(1).firstOrNull { it.length == 2 && it.all(Char::isLetter) }?.uppercase()
        if (region != null) out.add("$lang-$region")
        out.add(lang)
    }

    private fun parse(text: String): List<Country> {
        val result = ArrayList<Country>(250)
        var code: String? = null
        var langs: List<String> = emptyList()
        var polygons = ArrayList<Polygon>()
        var curOuter: Ring? = null
        var curBounds: FloatArray? = null
        var curHoles = ArrayList<Ring>()

        fun flushPolygon() {
            val outer = curOuter ?: return
            val b = curBounds ?: return
            polygons += Polygon(b[0], b[1], b[2], b[3], outer, curHoles)
            curOuter = null
            curBounds = null
            curHoles = ArrayList()
        }

        fun flushCountry() {
            flushPolygon()
            val c = code ?: return
            if (polygons.isNotEmpty()) result += Country(c, langs, polygons)
            code = null
            langs = emptyList()
            polygons = ArrayList()
        }

        for (line in text.lineSequence()) {
            if (line.isEmpty()) continue
            when {
                line.startsWith("C\t") -> {
                    flushCountry()
                    val firstTab = 2
                    val secondTab = line.indexOf('\t', firstTab)
                    if (secondTab > firstTab) {
                        code = line.substring(firstTab, secondTab)
                        langs = line.substring(secondTab + 1).split(',').filter { it.isNotEmpty() }
                    }
                }

                line.startsWith("P\t") -> {
                    flushPolygon()
                    val secondTab = line.indexOf('\t', 2)
                    if (secondTab > 2) {
                        val bParts = line.substring(2, secondTab).split(',')
                        if (bParts.size == 4) {
                            val ring = parseRing(line.substring(secondTab + 1))
                            if (ring != null) {
                                curBounds =
                                    floatArrayOf(
                                        bParts[0].toFloat(),
                                        bParts[1].toFloat(),
                                        bParts[2].toFloat(),
                                        bParts[3].toFloat(),
                                    )
                                curOuter = ring
                            }
                        }
                    }
                }

                line.startsWith("H\t") -> {
                    parseRing(line.substring(2))?.let { curHoles += it }
                }
            }
        }
        flushCountry()
        return result
    }

    private fun parseRing(encoded: String): Ring? {
        if (encoded.isEmpty()) return null
        val pairs = encoded.split(';')
        if (pairs.size < 3) return null
        val coords = FloatArray(pairs.size * 2)
        var i = 0
        for (pair in pairs) {
            val comma = pair.indexOf(',')
            if (comma <= 0) return null
            coords[i++] = pair.substring(0, comma).toFloat()
            coords[i++] = pair.substring(comma + 1).toFloat()
        }
        return Ring(coords)
    }
}
