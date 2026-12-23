package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.decodeURLPart
import io.ktor.http.isSuccess
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerUrl
import to.pubky.maps.search.BAKERY_SHOPS
import to.pubky.maps.search.BAR_AMENITIES
import to.pubky.maps.search.EDUCATION_AMENITIES
import to.pubky.maps.search.FOOD_AMENITIES
import to.pubky.maps.search.FOOD_SHOPS
import to.pubky.maps.search.HOTEL_TOURISM
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchHttpException
import to.pubky.maps.search.SearchJson
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.TAG_LABELS
import to.pubky.maps.search.categoryOf
import to.pubky.maps.search.isEventType
import to.pubky.maps.search.placeKindOf
import kotlin.time.Duration.Companion.seconds

/** Which Wikimedia wiki a MediaWiki extracts reader fetches from. */
enum class WikiSite(
    internal val hostSuffix: String,
    internal val sitelinkSuffix: String,
    internal val alsoOnPrefix: String,
    internal val defaultHosts: Set<String>,
    internal val osmTagKey: String,
) {
    Wikipedia(
        hostSuffix = "wikipedia.org",
        sitelinkSuffix = "wiki",
        alsoOnPrefix = "Wikipedia (",
        defaultHosts = setOf("wikipedia.org", "www.wikipedia.org"),
        osmTagKey = "wikipedia",
    ),
    Wikivoyage(
        hostSuffix = "wikivoyage.org",
        sitelinkSuffix = "wikivoyage",
        alsoOnPrefix = "Wikivoyage (",
        defaultHosts = setOf("wikivoyage.org", "www.wikivoyage.org"),
        osmTagKey = "wikivoyage",
    ),
}

/** An article introduction from Wikipedia's or Wikivoyage's extracts API, kept in the place cache. */
@Serializable
data class WikipediaSummary(
    /** Plain-text introduction (`extract`), never blank. */
    val extract: String,
    /** Web URL of the article ("Read on Wikipedia" / "Read on Wikivoyage"), always http(s). */
    val url: String,
    /** ISO 639-1 / edition language code of the article (`"de"`, `"en"`). */
    val lang: String,
    /** Article title as returned by Wikipedia or Wikivoyage. */
    val title: String,
    /** Wikidata entity id (`Q...`) from Wikipedia `pageprops.wikibase_item`, when returned. */
    val wikibaseItem: String? = null,
    /** True when an earlier preferred-language request failed before falling back to English. */
    @Transient
    val partialFallback: Boolean = false,
)

/** How a place points to an explicit Wikipedia or Wikidata article (never guessed by name). */
sealed interface WikipediaTarget {
    data class Article(
        val lang: String,
        val title: String,
        val url: String? = null,
        val checkLangLinks: Boolean = false,
    ) : WikipediaTarget

    data class Wikidata(
        val id: String,
    ) : WikipediaTarget
}

/** Fetches Wikipedia article introductions from the user's Wikipedia server list. */
fun interface WikipediaSource {
    /**
     * Fetches the introduction in [language] (else English) from [targets] in order, returning
     * `SourceAnswer.Answered(null)` when no article exists or the page is a disambiguation page,
     * and [SourceAnswer.Unreachable] when a needed request failed without finding an article.
     */
    suspend fun summary(
        targets: List<WikipediaTarget>,
        language: String,
    ): SourceAnswer<WikipediaSummary?>
}

/**
 * [WikipediaSource] over HTTP using MediaWiki's query extracts API (`w/api.php` with
 * `prop=extracts|pageprops|info` and `exintro=1`) on the user's Wikipedia or Wikivoyage server list.
 */
class HttpWikipedia(
    private val client: HttpClient,
    private val servers: () -> List<String>,
    private val site: WikiSite = WikiSite.Wikipedia,
) : WikipediaSource {
    private val fallback = ServerFallback()

    override suspend fun summary(
        targets: List<WikipediaTarget>,
        language: String,
    ): SourceAnswer<WikipediaSummary?> {
        if (targets.isEmpty()) return SourceAnswer.Answered(null, "")
        val preferred = normalizePhoneLanguage(language)
        val candidates = listOf(preferred, "en").distinct()
        var lastAnsweredServer: String? = null
        var anyUnreachable = false

        for (target in targets) {
            when (target) {
                is WikipediaTarget.Article -> {
                    when (val resolved = resolveArticle(target, candidates)) {
                        is SourceAnswer.Answered -> {
                            lastAnsweredServer = resolved.server
                            resolved.value?.let {
                                return SourceAnswer.Answered(
                                    it.withFallbackFlag(anyUnreachable, preferred),
                                    resolved.server,
                                )
                            }
                        }

                        SourceAnswer.Unreachable -> {
                            anyUnreachable = true
                        }
                    }
                }

                is WikipediaTarget.Wikidata -> {
                    val sitelinks =
                        when (val links = fetchWikidataSitelinks(target.id, candidates)) {
                            is SourceAnswer.Answered -> {
                                lastAnsweredServer = links.server
                                links.value
                            }

                            SourceAnswer.Unreachable -> {
                                anyUnreachable = true
                                continue
                            }
                        }
                    for (lang in candidates) {
                        val title = sitelinks[lang] ?: continue
                        when (val answer = fetchPage(lang, title, langLinkFor = null, fallbackUrl = null)) {
                            is SourceAnswer.Answered -> {
                                lastAnsweredServer = answer.server
                                answer.value.summary?.let {
                                    return SourceAnswer.Answered(it.withFallbackFlag(anyUnreachable, preferred), answer.server)
                                }
                            }

                            SourceAnswer.Unreachable -> {
                                anyUnreachable = true
                            }
                        }
                    }
                }
            }
        }
        if (anyUnreachable) return SourceAnswer.Unreachable
        return lastAnsweredServer?.let { SourceAnswer.Answered(null, it) } ?: SourceAnswer.Unreachable
    }

    private fun WikipediaSummary.withFallbackFlag(
        hadUnreachable: Boolean,
        preferred: String,
    ): WikipediaSummary = if (hadUnreachable && lang != preferred) copy(partialFallback = true) else this

    private suspend fun resolveArticle(
        target: WikipediaTarget.Article,
        candidates: List<String>,
    ): SourceAnswer<WikipediaSummary?> {
        val tagLang = normalizeWikiEdition(target.lang)
        if (!isValidWikiEdition(tagLang)) return SourceAnswer.Answered(null, "")
        val preferred = candidates.first()
        if (tagLang in candidates) {
            if (target.checkLangLinks && tagLang != preferred) {
                when (val sourceAnswer = fetchPage(tagLang, target.title, langLinkFor = preferred, fallbackUrl = target.url)) {
                    SourceAnswer.Unreachable -> {
                        return SourceAnswer.Unreachable
                    }

                    is SourceAnswer.Answered -> {
                        val page = sourceAnswer.value
                        val targetTitle = page.langLinkTitle
                        if (targetTitle != null) {
                            when (val prefAnswer = fetchPage(preferred, targetTitle, langLinkFor = null, fallbackUrl = null)) {
                                SourceAnswer.Unreachable -> {
                                    // We already have the English article: return it marked as partialFallback
                                    // so cached preferred-language text stays while a fresh page still gets English.
                                    return page.summary?.let {
                                        SourceAnswer.Answered(
                                            it.withFallbackFlag(hadUnreachable = true, preferred = preferred),
                                            sourceAnswer.server,
                                        )
                                    } ?: SourceAnswer.Unreachable
                                }

                                is SourceAnswer.Answered -> {
                                    prefAnswer.value.summary?.let { return SourceAnswer.Answered(it, prefAnswer.server) }
                                }
                            }
                        }
                        return SourceAnswer.Answered(page.summary, sourceAnswer.server)
                    }
                }
            }
            return when (val answer = fetchPage(tagLang, target.title, langLinkFor = null, fallbackUrl = target.url)) {
                SourceAnswer.Unreachable -> SourceAnswer.Unreachable
                is SourceAnswer.Answered -> SourceAnswer.Answered(answer.value.summary, answer.server)
            }
        }

        // Tag is in another language (e.g. "de:..." on a "fr" phone): check phone's language then "en".
        var lastServer: String? = null
        var anyUnreachable = false
        for (lang in candidates) {
            when (val sourceAnswer = fetchPage(tagLang, target.title, langLinkFor = lang, fallbackUrl = null)) {
                SourceAnswer.Unreachable -> {
                    anyUnreachable = true
                }

                is SourceAnswer.Answered -> {
                    lastServer = sourceAnswer.server
                    val targetTitle = sourceAnswer.value.langLinkTitle ?: continue
                    when (val linked = fetchPage(lang, targetTitle, langLinkFor = null, fallbackUrl = null)) {
                        SourceAnswer.Unreachable -> {
                            anyUnreachable = true
                        }

                        is SourceAnswer.Answered -> {
                            lastServer = linked.server
                            linked.value.summary?.let {
                                return SourceAnswer.Answered(it.withFallbackFlag(anyUnreachable, preferred), linked.server)
                            }
                        }
                    }
                }
            }
        }
        if (anyUnreachable) return SourceAnswer.Unreachable
        return lastServer?.let { SourceAnswer.Answered(null, it) } ?: SourceAnswer.Unreachable
    }

    private suspend fun fetchWikidataSitelinks(
        qid: String,
        languages: List<String>,
    ): SourceAnswer<Map<String, String>> =
        fallback.first(servers()) { server ->
            val url =
                wikidataSitelinksUrl(server, qid, languages, site)
                    ?: return@first emptyMap()
            val response = client.get(url) { header(HttpHeaders.Accept, "application/json") }
            if (response.status == HttpStatusCode.NotFound) return@first emptyMap()
            if (!response.status.isSuccess()) throw httpError(response)
            parseWikidataSitelinks(response.bodyAsText(), qid, languages, site)
        }

    private suspend fun fetchPage(
        lang: String,
        title: String,
        langLinkFor: String?,
        fallbackUrl: String?,
    ): SourceAnswer<WikipediaQueryResult> =
        fallback.first(servers()) { server ->
            val url =
                wikipediaApiUrl(server, lang, title, langLinkFor, site)
                    ?: return@first WikipediaQueryResult(summary = null, langLinkTitle = null)
            val response = client.get(url) { header(HttpHeaders.Accept, "application/json") }
            if (response.status == HttpStatusCode.NotFound) {
                return@first WikipediaQueryResult(summary = null, langLinkTitle = null)
            }
            if (!response.status.isSuccess()) throw httpError(response)
            val articleFallback = fallbackUrl ?: defaultWikipediaArticleUrl(server, lang, title, site)
            parseWikipediaQuery(response.bodyAsText(), lang, articleFallback, langLinkFor)
        }

    private fun httpError(response: io.ktor.client.statement.HttpResponse): SearchHttpException {
        val retryAfter =
            response.headers[HttpHeaders.RetryAfter]
                ?.trim()
                ?.toLongOrNull()
                ?.seconds
        return SearchHttpException(response.status.value, retryAfter)
    }
}

/**
 * Picks the ordered [WikipediaTarget]s for a place in [language] (else English) from Pinakes'
 * `alsoOn` links, card facts, and/or kept OSM details (`facts["wikipedia"]` / `facts["wikidata"]`).
 * Never guesses an article from the place's name.
 */
fun wikipediaTargets(
    card: PlaceCardInfo?,
    facts: Map<String, String>?,
    language: String,
): List<WikipediaTarget> = wikiTargets(WikiSite.Wikipedia, card, facts, language)

/**
 * Picks the ordered [WikipediaTarget]s for a Wikivoyage travel guide in [language] (else English)
 * from Pinakes' `alsoOn` links, explicit `wikivoyage`/`wikidata` tags, and/or Wikipedia's
 * [wikibaseItem]. Never guesses an article from the place's name.
 */
fun wikivoyageTargets(
    card: PlaceCardInfo?,
    facts: Map<String, String>?,
    language: String,
    wikibaseItem: String? = null,
): List<WikipediaTarget> = wikiTargets(WikiSite.Wikivoyage, card, facts, language, wikibaseItem)

/**
 * Whether [place] / [card] has an explicit Wikivoyage link or tag, or belongs to a kind that has
 * travel guides (towns, districts, sights, airports, and unclassified places; not shops, cafés or
 * events).
 */
fun isTravelGuidePlace(
    place: PlaceRef,
    card: PlaceCardInfo?,
    facts: Map<String, String>? = null,
): Boolean {
    if (card?.event != null || isEventType(card?.type, card?.typePath.orEmpty())) return false
    if (hasExplicitWikivoyage(card, facts)) return true
    val cardCategory = card?.category
    val cardKey = cardCategory?.substringBefore('/')?.ifEmpty { null }
    val cardValue = cardCategory?.substringAfter('/', "")?.ifEmpty { null }
    val cardCategoryKind = if (cardKey != null && cardValue != null) placeKindOf(cardKey, cardValue, photonType = null) else PlaceKind.Other
    val typePath = card?.typePath?.ifEmpty { listOfNotNull(card.type) }.orEmpty()
    val typeKind = if (typePath.isNotEmpty()) placeKindOf(typePath) else PlaceKind.Other
    val cardKind = if (cardCategoryKind != PlaceKind.Other) cardCategoryKind else typeKind
    if (cardKind != PlaceKind.Other) return isGuideKind(cardKind, cardKey, typePath)

    val placeCategory = place.category ?: return true
    if ('/' in placeCategory) {
        val key = placeCategory.substringBefore('/').ifEmpty { null }
        val value = placeCategory.substringAfter('/', "").ifEmpty { null }
        return isGuideKind(placeKindOf(key, value, photonType = null), key, typePath)
    }
    if (isTransitStop(cardCategory = null, cardTypes = emptyList(), category = placeCategory)) return false
    return placeCategory !in NON_GUIDE_LABELS && !placeCategory.endsWith(" shop")
}

private fun isGuideKind(
    kind: PlaceKind,
    key: String?,
    typePath: List<String>,
): Boolean =
    when (kind) {
        PlaceKind.Area, PlaceKind.Culture, PlaceKind.Nature, PlaceKind.Other -> true
        PlaceKind.Transit -> key == "aeroway" || "Airport" in typePath
        else -> false
    }

/** Human-readable category labels ([categoryOf]) for non-guide places (food, shops, hotels, schools, streets). */
private val NON_GUIDE_LABELS: Set<String> =
    (
        FOOD_AMENITIES.mapNotNull { categoryOf("amenity", it, photonType = null) } +
            BAR_AMENITIES.mapNotNull { categoryOf("amenity", it, photonType = null) } +
            BAKERY_SHOPS.mapNotNull { categoryOf("shop", it, photonType = null) } +
            FOOD_SHOPS.mapNotNull { categoryOf("shop", it, photonType = null) } +
            HOTEL_TOURISM.mapNotNull { categoryOf("tourism", it, photonType = null) } +
            EDUCATION_AMENITIES.mapNotNull { categoryOf("amenity", it, photonType = null) } +
            TAG_LABELS.entries.filter { (tag, _) -> tag.startsWith("shop/") }.map { it.value } +
            listOfNotNull(
                categoryOf("amenity", "cafe", photonType = null),
                categoryOf("shop", "coffee", photonType = null),
                categoryOf("amenity", "pharmacy", photonType = null),
                categoryOf("amenity", "fuel", photonType = null),
                categoryOf("amenity", "atm", photonType = null),
                categoryOf("amenity", "doctors", photonType = null),
                categoryOf("amenity", "veterinary", photonType = null),
                categoryOf("amenity", "bureau_de_change", photonType = null),
                categoryOf("shop", "yes", photonType = null),
                categoryOf("highway", "residential", photonType = "street"),
            )
    ).toSet()

private fun hasExplicitWikivoyage(
    card: PlaceCardInfo?,
    facts: Map<String, String>?,
): Boolean {
    if (card?.facts?.get("wikivoyage")?.isNotBlank() == true) return true
    if (facts?.get("wikivoyage")?.isNotBlank() == true) return true
    return card?.alsoOn.orEmpty().any { link ->
        httpLink(link.uri)?.let { parseWikipediaUrl(it, WikiSite.Wikivoyage) } != null
    }
}

private fun wikiTargets(
    site: WikiSite,
    card: PlaceCardInfo?,
    facts: Map<String, String>?,
    language: String,
    extraWikidataId: String? = null,
): List<WikipediaTarget> {
    val preferred = normalizePhoneLanguage(language)
    val targets = mutableListOf<WikipediaTarget>()
    val seen = mutableSetOf<String>()

    fun addArticle(
        lang: String,
        title: String,
        url: String? = null,
        checkLangLinks: Boolean = false,
    ) {
        val normLang = normalizeWikiEdition(lang)
        if (!isValidWikiEdition(normLang)) return
        val cleanTitle = title.trim().replace(' ', '_')
        if (cleanTitle.isEmpty()) return
        val key = "article:$normLang:$cleanTitle"
        if (seen.add(key)) targets += WikipediaTarget.Article(normLang, cleanTitle, url, checkLangLinks)
    }

    fun addWikidata(raw: String?) {
        val qid = parseWikidataId(raw) ?: return
        val key = "wikidata:$qid"
        if (seen.add(key)) targets += WikipediaTarget.Wikidata(qid)
    }

    val alsoOn = card?.alsoOn.orEmpty()
    // Prefer Pinakes' exact link in the phone's language, then explicit OSM tags (which resolve to
    // the phone's language via langlinks before falling back), then Pinakes' English link.
    val parsedAlsoOn =
        alsoOn.mapNotNull { link ->
            val safe = httpLink(link.uri) ?: return@mapNotNull null
            parseWikipediaUrl(safe, site)?.let { (lang, title) -> Triple(lang, title, safe) }
        }
    parsedAlsoOn.firstOrNull { it.first == preferred }?.let { (l, title, url) -> addArticle(l, title, url) }

    // Explicit OSM tags (card facts first, then kept offline area/region facts).
    listOfNotNull(card?.facts?.get(site.osmTagKey), facts?.get(site.osmTagKey)).forEach { raw ->
        parseWikipediaTag(raw, preferred, site)?.let { (lang, title, url) -> addArticle(lang, title, url, checkLangLinks = true) }
    }

    if (preferred != "en") {
        parsedAlsoOn.firstOrNull { it.first == "en" }?.let { (l, title, url) -> addArticle(l, title, url) }
    }

    // Fallback to Wikidata sitelinks only when no preferred-language article was directly known.
    alsoOn.firstOrNull { it.site == "Wikidata" }?.let { addWikidata(it.uri) }
    addWikidata(card?.facts?.get("wikidata"))
    addWikidata(facts?.get("wikidata"))
    addWikidata(extraWikidataId)

    return targets
}

/**
 * The Wikipedia or Wikivoyage URL from `alsoOn` matching [language] (else English) for
 * "Read on Wikipedia" / "Read on Wikivoyage" while the introduction loads or when the service
 * cannot be reached.
 */
fun alsoOnWikipediaUrl(
    links: List<AlsoOnLink>,
    language: String,
    site: WikiSite = WikiSite.Wikipedia,
): String? = alsoOnWikiLink(links, language, site)?.uri

/** The single `alsoOn` entry for [site] in [language] (else English), validated as http(s). */
internal fun alsoOnWikiLink(
    links: List<AlsoOnLink>,
    language: String,
    site: WikiSite,
): AlsoOnLink? {
    val preferred = normalizePhoneLanguage(language)
    val safeLinks = links.mapNotNull { link -> httpLink(link.uri)?.let { link.copy(uri = it) } }
    return safeLinks.firstOrNull { it.site == "${site.alsoOnPrefix}$preferred)" }
        ?: safeLinks.firstOrNull { it.site == "${site.alsoOnPrefix}en)" }
}

private val wikiEditionPattern = Regex("^[a-z]{2,12}(-[a-z0-9]{1,12})*$")

/** True when [lang] is a valid Wikipedia edition subdomain label (and never `"www"` or `"m"`). */
internal fun isValidWikiEdition(lang: String): Boolean {
    val norm = lang.trim().lowercase()
    return norm != "www" && norm != "m" && wikiEditionPattern.matches(norm)
}

/** Normalizes a phone locale language tag (`"de-CH"` -> `"de"`, legacy Java `"iw"` -> `"he"`). */
internal fun normalizePhoneLanguage(language: String): String {
    val base =
        language
            .trim()
            .lowercase()
            .substringBefore('-')
            .substringBefore('_')
    val mapped =
        when (base) {
            "iw" -> "he"
            "in" -> "id"
            "ji" -> "yi"
            else -> base
        }
    return mapped.takeIf(::isValidWikiEdition) ?: "en"
}

/** Normalizes a Wikipedia edition subdomain (`"BE-TARASK"` -> `"be-tarask"`), preserving hyphens. */
internal fun normalizeWikiEdition(lang: String): String = lang.trim().lowercase()

/**
 * Parses an OSM `wikipedia` / `wikivoyage` tag (`"de:Kunsthaus Zürich"`,
 * `"https://de.wikipedia.org/wiki/..."`, or `"Kunsthaus Zürich"` using [defaultLang]) into
 * `(lang, title, url)`.
 */
internal fun parseWikipediaTag(
    raw: String?,
    defaultLang: String = "en",
    site: WikiSite = WikiSite.Wikipedia,
): Triple<String, String, String?>? {
    val trimmed = raw?.trim()?.ifEmpty { null } ?: return null
    httpLink(trimmed)?.let { url ->
        return parseWikipediaUrl(url, site)?.let { (lang, title) -> Triple(lang, title, url) }
    }
    val withoutFragment = trimmed.substringBefore('#').trim().ifEmpty { return null }
    val colon = withoutFragment.indexOf(':')
    if (colon in 1..12) {
        val prefix = withoutFragment.substring(0, colon).lowercase()
        val rest = withoutFragment.substring(colon + 1).trim()
        if (prefix.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }) {
            if (!isValidWikiEdition(prefix) || rest.isEmpty()) return null
            return Triple(prefix, rest.replace(' ', '_'), null)
        }
    }
    val normDefault = normalizePhoneLanguage(defaultLang)
    if (!isValidWikiEdition(normDefault)) return null
    return Triple(normDefault, withoutFragment.replace(' ', '_'), null)
}

/** Parses `https://<lang>.(wikipedia|wikivoyage).org/wiki/<title>` into `(lang, title)`. */
internal fun parseWikipediaUrl(
    url: String,
    site: WikiSite = WikiSite.Wikipedia,
): Pair<String, String>? {
    val trimmed = url.trim()
    val withoutFragment = trimmed.substringBefore('#')
    val host = ServerUrl.hostOf(withoutFragment) ?: return null
    val afterScheme = withoutFragment.substringAfter("://", "")
    val authority = afterScheme.substringBefore('/').substringBefore('?')
    if (':' in authority) return null
    val mobileSuffix = ".m.${site.hostSuffix}"
    val desktopSuffix = ".${site.hostSuffix}"
    val lang =
        when {
            host.endsWith(mobileSuffix) -> host.removeSuffix(mobileSuffix)
            host.endsWith(desktopSuffix) -> host.removeSuffix(desktopSuffix)
            else -> return null
        }
    if (!isValidWikiEdition(lang)) return null
    val beforeQuery = afterScheme.substringBefore('?')
    val path = beforeQuery.substringAfter('/', "")
    if (!path.startsWith("wiki/")) return null
    val rawTitle = path.removePrefix("wiki/")
    if (rawTitle.isEmpty()) return null
    val decoded =
        try {
            rawTitle.decodeURLPart()
        } catch (_: Exception) {
            return null
        }
    val clean = decoded.replace(' ', '_').trim()
    if (clean.isEmpty()) return null
    return lang to clean
}

private val wikidataPattern = Regex("Q[1-9][0-9]*")

/** Parses `"Q685038"` or `"https://www.wikidata.org/wiki/Q685038"` into `"Q685038"`. */
internal fun parseWikidataId(raw: String?): String? {
    val trimmed = raw?.trim()?.ifEmpty { null } ?: return null
    if (wikidataPattern.matches(trimmed)) return trimmed
    val url = httpLink(trimmed) ?: return null
    val host = ServerUrl.hostOf(url) ?: return null
    if (host != "wikidata.org" && !host.endsWith(".wikidata.org")) return null
    val last =
        url
            .substringBefore('#')
            .substringBefore('?')
            .trimEnd('/')
            .substringAfterLast('/')
    return last.takeIf { wikidataPattern.matches(it) }
}

private fun isWikimediaHost(
    server: String,
    site: WikiSite = WikiSite.Wikipedia,
): Boolean {
    val host = ServerUrl.hostOf(server) ?: return false
    return host in site.defaultHosts
}

private fun wikiOrigin(
    server: String,
    lang: String,
    site: WikiSite = WikiSite.Wikipedia,
): String? {
    val norm = normalizeWikiEdition(lang)
    if (!isValidWikiEdition(norm)) return null
    return if (isWikimediaHost(server, site)) "https://$norm.${site.hostSuffix}" else server
}

internal fun wikipediaApiUrl(
    server: String,
    lang: String,
    title: String,
    langLinkFor: String? = null,
    site: WikiSite = WikiSite.Wikipedia,
): String? {
    val origin = wikiOrigin(server, lang, site) ?: return null
    val targetLang =
        langLinkFor?.let {
            normalizeWikiEdition(it).takeIf(::isValidWikiEdition) ?: return null
        }
    val prop = if (targetLang != null) "extracts|pageprops|info|langlinks" else "extracts|pageprops|info"
    val ppprop = if (site == WikiSite.Wikipedia) "disambiguation|wikibase_item" else "disambiguation"
    return URLBuilder(origin)
        .apply {
            appendPathSegments("w", "api.php")
            parameters.append("action", "query")
            parameters.append("prop", prop)
            parameters.append("exintro", "1")
            parameters.append("explaintext", "1")
            parameters.append("ppprop", ppprop)
            parameters.append("inprop", "url")
            if (targetLang != null) parameters.append("lllang", targetLang)
            parameters.append("redirects", "1")
            parameters.append("format", "json")
            parameters.append("formatversion", "2")
            parameters.append("titles", title.replace(' ', '_'))
        }.buildString()
}

/**
 * Wikidata `wbgetentities` URL when the active server is Wikimedia's default host (or a local test
 * server), else null so a user's custom mirror never leaks to Wikidata.
 */
internal fun wikidataSitelinksUrl(
    server: String,
    qid: String,
    languages: List<String>,
    site: WikiSite = WikiSite.Wikipedia,
): String? {
    val validLanguages = languages.map(::normalizeWikiEdition).filter(::isValidWikiEdition)
    if (validLanguages.isEmpty()) return null
    val base =
        when {
            isWikimediaHost(server, site) -> ServerDefaults.WIKIDATA_COMPANION_URL
            ServerUrl.hostOf(server) in ServerUrl.cleartextHosts -> server
            else -> return null
        }
    return URLBuilder(base)
        .apply {
            appendPathSegments("w", "api.php")
            parameters.append("action", "wbgetentities")
            parameters.append("ids", qid)
            parameters.append("props", "sitelinks")
            parameters.append("sitefilter", validLanguages.joinToString("|") { "$it${site.sitelinkSuffix}" })
            parameters.append("format", "json")
        }.buildString()
}

private fun defaultWikipediaArticleUrl(
    server: String,
    lang: String,
    title: String,
    site: WikiSite = WikiSite.Wikipedia,
): String? {
    val origin = wikiOrigin(server, lang, site) ?: return null
    return URLBuilder(origin)
        .apply {
            appendPathSegments(listOf("wiki", title.replace(' ', '_')), encodeSlash = true)
        }.buildString()
}

internal data class WikipediaQueryResult(
    val summary: WikipediaSummary?,
    val langLinkTitle: String?,
)

private val multiSpacePattern = Regex("[ \\t]+")
private val openParenSepPattern = Regex("\\(\\s*[;,]\\s*")
private val closeParenSepPattern = Regex("\\s*[;,]\\s*\\)")
private val openParenSpacePattern = Regex("\\(\\s+")
private val spaceCloseParenPattern = Regex("\\s+\\)")
private val emptyParenPattern = Regex("\\(\\s*\\)")

/** Formats a plain-text `exintro` extract with blank lines between paragraphs and clean parentheses. */
internal fun formatWikipediaExtract(raw: String): String? {
    val paragraphs =
        raw
            .replace("\r\n", "\n")
            .split('\n')
            .mapNotNull { line ->
                var clean = line.trim().replace(multiSpacePattern, " ")
                if (clean.isEmpty()) return@mapNotNull null
                // MediaWiki strips audio/IPA templates inside parentheses, leaving "(  ; ...)" or "( )".
                clean = clean.replace(openParenSepPattern, "(")
                clean = clean.replace(closeParenSepPattern, ")")
                clean = clean.replace(openParenSpacePattern, "(")
                clean = clean.replace(spaceCloseParenPattern, ")")
                clean = clean.replace(emptyParenPattern, "")
                clean = clean.replace(multiSpacePattern, " ").trim()
                clean.ifEmpty { null }
            }
    return paragraphs.joinToString("\n\n").ifEmpty { null }
}

/**
 * Reads a MediaWiki `w/api.php?action=query&prop=extracts|pageprops|info...&formatversion=2` JSON
 * response; `summary` is null for missing or disambiguation pages or blank extracts. Throws on
 * unreadable JSON or responses missing `query.pages` so [ServerFallback] tries the next server.
 */
internal fun parseWikipediaQuery(
    json: String,
    requestedLang: String,
    fallbackUrl: String?,
    targetLangLink: String? = null,
): WikipediaQueryResult {
    val dto = SearchJson.decodeFromString(WikipediaQueryEnvelopeDto.serializer(), json)
    val pages = dto.query?.pages ?: throw IllegalStateException("Missing query.pages in Wikipedia response")
    val page = pages.firstOrNull() ?: return WikipediaQueryResult(summary = null, langLinkTitle = null)
    val langLinkTitle =
        targetLangLink?.let { target ->
            val normTarget = normalizeWikiEdition(target)
            page.langlinks
                ?.firstOrNull { it.lang?.let(::normalizeWikiEdition) == normTarget }
                ?.title
                ?.trim()
                ?.ifEmpty { null }
        }
    if (page.missing == true || page.pageprops?.containsKey("disambiguation") == true) {
        return WikipediaQueryResult(summary = null, langLinkTitle = langLinkTitle)
    }
    val extract =
        page.extract?.let(::formatWikipediaExtract)
            ?: return WikipediaQueryResult(summary = null, langLinkTitle = langLinkTitle)
    val url =
        httpLink(page.fullurl)
            ?: httpLink(page.canonicalurl)
            ?: httpLink(fallbackUrl)
            ?: return WikipediaQueryResult(summary = null, langLinkTitle = langLinkTitle)
    val lang =
        page.pagelanguage
            ?.let(::normalizeWikiEdition)
            ?.takeIf(::isValidWikiEdition)
            ?: normalizeWikiEdition(requestedLang)
    if (!isValidWikiEdition(lang)) return WikipediaQueryResult(summary = null, langLinkTitle = langLinkTitle)
    val title =
        page.title?.trim()?.ifEmpty { null }
            ?: return WikipediaQueryResult(summary = null, langLinkTitle = langLinkTitle)
    val wikibaseItem =
        page.pageprops
            ?.get("wikibase_item")
            ?.jsonPrimitive
            ?.contentOrNull
            ?.let(::parseWikidataId)
    return WikipediaQueryResult(
        summary = WikipediaSummary(extract = extract, url = url, lang = lang, title = title, wikibaseItem = wikibaseItem),
        langLinkTitle = langLinkTitle,
    )
}

internal fun parseWikidataSitelinks(
    json: String,
    qid: String,
    languages: List<String>,
    site: WikiSite = WikiSite.Wikipedia,
): Map<String, String> {
    val root = SearchJson.parseToJsonElement(json).jsonObject
    val entities =
        root["entities"] as? JsonObject
            ?: throw IllegalStateException("Missing entities in Wikidata response")
    val sitelinks =
        entities[qid]
            ?.jsonObject
            ?.get("sitelinks")
            ?.jsonObject
            ?: return emptyMap()
    return buildMap {
        for (lang in languages) {
            val title =
                sitelinks["$lang${site.sitelinkSuffix}"]
                    ?.jsonObject
                    ?.get("title")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.trim()
                    ?.ifEmpty { null }
            if (title != null) put(lang, title)
        }
    }
}

@Serializable
private data class WikipediaQueryEnvelopeDto(
    val query: WikipediaQueryDto? = null,
)

@Serializable
private data class WikipediaQueryDto(
    val pages: List<WikipediaQueryPageDto>? = null,
)

@Serializable
private data class WikipediaQueryPageDto(
    val title: String? = null,
    val extract: String? = null,
    val missing: Boolean? = null,
    val pageprops: JsonObject? = null,
    val pagelanguage: String? = null,
    val fullurl: String? = null,
    val canonicalurl: String? = null,
    val langlinks: List<WikipediaLangLinkDto>? = null,
)

@Serializable
private data class WikipediaLangLinkDto(
    val lang: String? = null,
    @SerialName("title") val title: String? = null,
)
