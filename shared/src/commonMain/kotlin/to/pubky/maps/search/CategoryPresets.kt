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
import kotlin.concurrent.Volatile

/**
 * Multilingual category lookup from OpenStreetMap's `@openstreetmap/id-tagging-schema` preset
 * translations (`id-presets.tsv.gz`). Maps normalized preset names and aliases per language to the
 * matching OSM tags, without a hand-made translation table.
 */
object CategoryPresets {
    private const val ASSET_NAME = "id-presets.tsv.gz"
    private val loadMutex = Mutex()

    /** Language -> (normalized phrase -> matching OSM tags). */
    @Volatile
    private var byLang: Map<String, Map<String, List<OsmTag>>>? = null

    private val _version = MutableStateFlow(0)

    /** Increments once preset translations finish loading, so open UI category filters re-evaluate. */
    val version: StateFlow<Int> = _version.asStateFlow()

    private fun index(): Map<String, Map<String, List<OsmTag>>> {
        byLang?.let { return it }
        val text = readSearchAssetText(ASSET_NAME) ?: return emptyMap()
        return parse(text).also {
            byLang = it
            _version.update { v -> v + 1 }
        }
    }

    suspend fun ensureLoaded(io: CoroutineDispatcher = Dispatchers.IO) {
        if (byLang != null) return
        loadMutex.withLock {
            if (byLang != null) return
            val parsed = withContext(io) { readSearchAssetText(ASSET_NAME)?.let(::parse) }
            if (parsed != null) {
                byLang = parsed
                _version.update { v -> v + 1 }
            }
        }
    }

    internal fun isLoaded(): Boolean = byLang != null

    /** Clears cached preset translations; intended for tests verifying lazy/off-main loading. */
    fun clearLoadedForTest() {
        byLang = null
    }

    /**
     * Looks up [normalized] across [languages] in order, returning the matching [OsmTag] list for
     * the first language that knows it (regional subtag like `pt-BR` falls back to `pt`).
     */
    internal fun lookup(
        normalized: String,
        languages: List<String>,
    ): List<OsmTag>? {
        if (normalized.isEmpty()) return null
        return lookupIn(index(), normalized, languages)
    }

    /**
     * Looks up [normalized] across [languages] only when presets are already in memory, returning
     * null without reading bundled assets synchronously when not yet loaded.
     */
    internal fun lookupIfLoaded(
        normalized: String,
        languages: List<String>,
    ): List<OsmTag>? {
        if (normalized.isEmpty()) return null
        val map = byLang ?: return null
        return lookupIn(map, normalized, languages)
    }

    private fun lookupIn(
        map: Map<String, Map<String, List<OsmTag>>>,
        normalized: String,
        languages: List<String>,
    ): List<OsmTag>? {
        for (lang in languages) {
            val exact = map[lang]?.get(normalized)
            if (exact != null) return exact
            val dash = lang.indexOf('-')
            if (dash > 0) {
                val base = map[lang.substring(0, dash)]?.get(normalized)
                if (base != null) return base
            }
        }
        return null
    }

    private fun parse(text: String): Map<String, Map<String, List<OsmTag>>> {
        val out = HashMap<String, HashMap<String, ArrayList<OsmTag>>>()
        for (line in text.lineSequence()) {
            if (line.isEmpty()) continue
            val t1 = line.indexOf('\t')
            val t2 = if (t1 >= 0) line.indexOf('\t', t1 + 1) else -1
            if (t1 <= 0 || t2 <= t1 + 1) continue
            val lang = line.substring(0, t1)
            val tagStr = line.substring(t1 + 1, t2)
            val slash = tagStr.indexOf('/')
            if (slash <= 0) continue
            val tag = OsmTag(tagStr.substring(0, slash), tagStr.substring(slash + 1))
            val phrases = line.substring(t2 + 1).split('|')
            val langMap = out.getOrPut(lang) { HashMap() }
            for (phrase in phrases) {
                val norm = normalizeForMatch(phrase)
                if (norm.isEmpty()) continue
                for (form in pluralVariants(norm, lang)) {
                    val existing = langMap.getOrPut(form) { ArrayList(1) }
                    if (existing.isEmpty() || allowsAdditionalTag(existing, tag)) {
                        if (tag !in existing) existing += tag
                    }
                }
            }
        }
        return out
    }

    /**
     * Pairs like `bar` + `pub` or `pharmacy` + `chemist` genuinely belong to one phrase in some
     * languages; unrelated collisions (e.g. `shop=fuel` vs `amenity=fuel`) keep the first tag
     * in priority order.
     */
    private fun allowsAdditionalTag(
        existing: List<OsmTag>,
        candidate: OsmTag,
    ): Boolean {
        val first = existing.first()
        return (first == OsmTag("amenity", "bar") && candidate == OsmTag("amenity", "pub")) ||
            (first == OsmTag("amenity", "pub") && candidate == OsmTag("amenity", "bar")) ||
            (first == OsmTag("amenity", "pharmacy") && candidate == OsmTag("shop", "chemist"))
    }

    /** Regular plural forms for common languages whose preset names are singular. */
    private fun pluralVariants(
        norm: String,
        lang: String,
    ): Set<String> {
        val baseLang = lang.substringBefore('-')
        return when (baseLang) {
            "en" -> {
                withSingularAndPlural(norm)
            }

            "fr", "pt", "es", "ca", "gl" -> {
                when {
                    norm.length > 3 && norm.endsWith("s") -> setOf(norm, norm.dropLast(1))
                    !norm.endsWith("s") && !norm.endsWith("x") && !norm.endsWith("z") -> setOf(norm, "${norm}s")
                    else -> setOf(norm)
                }
            }

            "nl" -> {
                if (!norm.endsWith("s") && !norm.endsWith("x") && !norm.endsWith("z")) {
                    setOf(norm, "${norm}s")
                } else {
                    setOf(norm)
                }
            }

            "de" -> {
                when {
                    norm.endsWith("e") -> setOf(norm, "${norm}n")
                    norm.endsWith("ei") || norm.endsWith("at") -> setOf(norm, "${norm}en")
                    else -> setOf(norm)
                }
            }

            else -> {
                setOf(norm)
            }
        }
    }
}
