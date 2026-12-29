package to.pubky.maps.search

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
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.BoundaryPolygon
import to.pubky.maps.place.BoundaryRing
import to.pubky.maps.place.findContainingOrNearest
import to.pubky.maps.place.parseBoundaryBounds
import to.pubky.maps.place.parseBoundaryRing
import kotlin.concurrent.Volatile

/**
 * Looks up the country code and official languages of any coordinate on Earth from the bundled
 * Natural Earth 50m/10m country polygons and CLDR territory languages (`countries.tsv.gz`).
 */
object CountryLanguages {
    private const val ASSET_NAME = "countries.tsv.gz"

    private class Country(
        val code: String,
        val languages: List<String>,
        val polygons: List<BoundaryPolygon>,
    )

    private val loadMutex = Mutex()

    @Volatile
    private var loaded: List<Country>? = null

    private val _version = MutableStateFlow(0)

    /** Increments once country polygons and languages finish loading, so open UI filters re-evaluate. */
    val version: StateFlow<Int> = _version.asStateFlow()

    private fun countries(): List<Country> {
        loaded?.let { return it }
        val text = readSearchAssetText(ASSET_NAME) ?: return emptyList()
        return parse(text).also {
            loaded = it
            _version.update { v -> v + 1 }
        }
    }

    suspend fun ensureLoaded(io: CoroutineDispatcher = Dispatchers.IO) {
        if (loaded != null) return
        loadMutex.withLock {
            if (loaded != null) return
            val parsed = withContext(io) { readSearchAssetText(ASSET_NAME)?.let(::parse) }
            if (parsed != null) {
                loaded = parsed
                _version.update { v -> v + 1 }
            }
        }
    }

    /** ISO 3166-1 alpha-2 country code for [point], or null over open ocean. */
    internal fun countryCodeOf(point: GeoPoint): String? = findCountry(point)?.code

    /** ISO 3166-1 alpha-2 country code for [point] when polygons are already loaded, or null. */
    internal fun countryCodeIfLoaded(point: GeoPoint): String? = findCountryIfLoaded(point)?.code

    /** True when [point] is closer than [radiusMeters] to any other loaded country's boundary. */
    internal fun isNearAnotherCountryIfLoaded(
        point: GeoPoint,
        countryCode: String,
        radiusMeters: Double,
    ): Boolean {
        val all = loaded ?: return false
        return all.any { other ->
            !other.code.equals(countryCode, ignoreCase = true) &&
                other.polygons.any { it.isWithinMeters(point.lon, point.lat, radiusMeters) }
        }
    }

    /** ISO 3166-1 alpha-2 country codes within [radiusMeters] of [point] when polygons are loaded (primary match first). */
    internal fun nearbyCountryCodesIfLoaded(
        point: GeoPoint,
        radiusMeters: Double,
    ): List<String> {
        val all = loaded ?: return emptyList()
        val primary = findCountryIn(all, point)?.code
        val out = ArrayList<String>(4)
        if (primary != null) out += primary
        for (country in all) {
            if (country.code.equals(primary, ignoreCase = true)) continue
            if (country.polygons.any { it.isWithinMeters(point.lon, point.lat, radiusMeters) }) {
                out += country.code
            }
        }
        return out
    }

    internal fun isLoaded(): Boolean = loaded != null

    /** Clears cached country polygons; intended for tests verifying lazy/off-main loading. */
    fun clearLoadedForTest() {
        loaded = null
    }

    /**
     * Ordered language codes to match category words in:
     * 1. the phone's [phoneLanguage] (regional tag + base language),
     * 2. the official languages of the country at [centre] (regional dialect first),
     * 3. English (`"en"`).
     */
    internal fun languagesFor(
        centre: GeoPoint,
        phoneLanguage: String,
    ): List<String> = languagesFor(phoneLanguage, findCountry(centre))

    /**
     * Ordered language codes to match category words in (1) [phoneLanguage] (regional tag + base
     * language), (2) the official languages of the country at [centre] (regional dialect first),
     * and (3) `"en"`, using country polygons only when already loaded in memory so callers on
     * the main thread or after a failed background load never read bundled assets.
     */
    fun languagesForIfLoaded(
        centre: GeoPoint,
        phoneLanguage: String,
    ): List<String> = languagesFor(phoneLanguage, findCountryIfLoaded(centre))

    private fun languagesFor(
        phoneLanguage: String,
        country: Country?,
    ): List<String> {
        val out = LinkedHashSet<String>()
        addLanguageVariants(out, phoneLanguage)
        country?.let {
            // Prefer regional variant (e.g. pt-BR over pt, en-GB over en) before base code.
            val ordered =
                it.languages.sortedBy { lang ->
                    if (lang.contains('-')) 0 else 1
                }
            for (lang in ordered) addLanguageVariants(out, lang)
        }
        out.add("en")
        return out.toList()
    }

    private fun findCountry(point: GeoPoint): Country? = findCountryIn(countries(), point)

    private fun findCountryIfLoaded(point: GeoPoint): Country? = loaded?.let { findCountryIn(it, point) }

    private fun findCountryIn(
        all: List<Country>,
        point: GeoPoint,
    ): Country? {
        if (all.isEmpty()) return null
        return findContainingOrNearest(all, point.lon, point.lat) { it.polygons }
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
        var polygons = ArrayList<BoundaryPolygon>()
        var curOuter: BoundaryRing? = null
        var curBounds: FloatArray? = null
        var curHoles = ArrayList<BoundaryRing>()

        fun flushPolygon() {
            val outer = curOuter ?: return
            val b = curBounds ?: return
            polygons += BoundaryPolygon(b[0], b[1], b[2], b[3], outer, curHoles)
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
        flushCountry()
        return result
    }
}
