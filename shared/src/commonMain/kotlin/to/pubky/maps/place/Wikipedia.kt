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
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerUrl
import to.pubky.maps.search.SearchHttpException
import to.pubky.maps.search.SearchJson
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import kotlin.time.Duration.Companion.seconds

/** An article introduction from Wikipedia's extracts API, kept in the place cache. */
@Serializable
data class WikipediaSummary(
    /** Plain-text introduction (`extract`), never blank. */
    val extract: String,
    /** Web URL of the article ("Read on Wikipedia"), always http(s). */
    val url: String,
    /** ISO 639-1 / edition language code of the article (`"de"`, `"en"`). */
    val lang: String,
    /** Article title as returned by Wikipedia. */
    val title: String,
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
 * `prop=extracts|pageprops|info` and `exintro=1`) on the user's Wikipedia server list.
 */
class HttpWikipedia(
    private val client: HttpClient,
    private val servers: () -> List<String>,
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
                            if (resolved.value != null) return resolved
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
                                if (answer.value.summary != null) {
                                    return SourceAnswer.Answered(answer.value.summary, answer.server)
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
                                    return SourceAnswer.Unreachable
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
                            linked.value.summary?.let { return SourceAnswer.Answered(it, linked.server) }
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
                wikidataSitelinksUrl(server, qid, languages)
                    ?: return@first emptyMap()
            val response = client.get(url) { header(HttpHeaders.Accept, "application/json") }
            if (response.status == HttpStatusCode.NotFound) return@first emptyMap()
            if (!response.status.isSuccess()) throw httpError(response)
            parseWikidataSitelinks(response.bodyAsText(), qid, languages)
        }

    private suspend fun fetchPage(
        lang: String,
        title: String,
        langLinkFor: String?,
        fallbackUrl: String?,
    ): SourceAnswer<WikipediaQueryResult> =
        fallback.first(servers()) { server ->
            val url =
                wikipediaApiUrl(server, lang, title, langLinkFor)
                    ?: return@first WikipediaQueryResult(summary = null, langLinkTitle = null)
            val response = client.get(url) { header(HttpHeaders.Accept, "application/json") }
            if (response.status == HttpStatusCode.NotFound) {
                return@first WikipediaQueryResult(summary = null, langLinkTitle = null)
            }
            if (!response.status.isSuccess()) throw httpError(response)
            val articleFallback = fallbackUrl ?: defaultWikipediaArticleUrl(server, lang, title)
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
    // Prefer Pinakes' exact link in the phone's language, then OSM wikipedia tags (which resolve to
    // the phone's language via langlinks before falling back), then Pinakes' English link.
    val parsedAlsoOn =
        alsoOn.mapNotNull { link ->
            val safe = httpLink(link.uri) ?: return@mapNotNull null
            parseWikipediaUrl(safe)?.let { (lang, title) -> Triple(lang, title, safe) }
        }
    parsedAlsoOn.firstOrNull { it.first == preferred }?.let { (l, title, url) -> addArticle(l, title, url) }

    // Explicit OSM wikipedia tags (card facts first, then kept offline area/region facts).
    listOfNotNull(card?.facts?.get("wikipedia"), facts?.get("wikipedia")).forEach { raw ->
        parseWikipediaTag(raw, preferred)?.let { (lang, title, url) -> addArticle(lang, title, url, checkLangLinks = true) }
    }

    if (preferred != "en") {
        parsedAlsoOn.firstOrNull { it.first == "en" }?.let { (l, title, url) -> addArticle(l, title, url) }
    }

    // Fallback to Wikidata sitelinks only when no preferred-language article was directly known.
    alsoOn.firstOrNull { it.site == "Wikidata" }?.let { addWikidata(it.uri) }
    addWikidata(card?.facts?.get("wikidata"))
    addWikidata(facts?.get("wikidata"))

    return targets
}

/**
 * The Wikipedia URL from `alsoOn` matching [language] (else English) for "Read on Wikipedia" while
 * the introduction loads or when Wikipedia cannot be reached.
 */
fun alsoOnWikipediaUrl(
    links: List<AlsoOnLink>,
    language: String,
): String? {
    val preferred = normalizePhoneLanguage(language)
    val safeLinks = links.mapNotNull { link -> httpLink(link.uri)?.let { link.copy(uri = it) } }
    return safeLinks.firstOrNull { it.site == "Wikipedia ($preferred)" }?.uri
        ?: safeLinks.firstOrNull { it.site == "Wikipedia (en)" }?.uri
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
 * Parses an OSM `wikipedia` tag (`"de:Kunsthaus Zürich"`, `"https://de.wikipedia.org/wiki/..."`,
 * or `"Kunsthaus Zürich"` using [defaultLang]) into `(lang, title, url)`.
 */
internal fun parseWikipediaTag(
    raw: String?,
    defaultLang: String = "en",
): Triple<String, String, String?>? {
    val trimmed = raw?.trim()?.ifEmpty { null } ?: return null
    httpLink(trimmed)?.let { url ->
        return parseWikipediaUrl(url)?.let { (lang, title) -> Triple(lang, title, url) }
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

/** Parses `https://<lang>.wikipedia.org/wiki/<title>` into `(lang, title)`. */
internal fun parseWikipediaUrl(url: String): Pair<String, String>? {
    val trimmed = url.trim()
    val withoutFragment = trimmed.substringBefore('#')
    val host = ServerUrl.hostOf(withoutFragment) ?: return null
    val afterScheme = withoutFragment.substringAfter("://", "")
    val authority = afterScheme.substringBefore('/').substringBefore('?')
    if (':' in authority) return null
    val lang =
        when {
            host.endsWith(".m.wikipedia.org") -> host.removeSuffix(".m.wikipedia.org")
            host.endsWith(".wikipedia.org") -> host.removeSuffix(".wikipedia.org")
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

private fun isWikimediaHost(server: String): Boolean {
    val host = ServerUrl.hostOf(server) ?: return false
    return host == "wikipedia.org" || host == "www.wikipedia.org"
}

private fun wikiOrigin(
    server: String,
    lang: String,
): String? {
    val norm = normalizeWikiEdition(lang)
    if (!isValidWikiEdition(norm)) return null
    return if (isWikimediaHost(server)) "https://$norm.wikipedia.org" else server
}

internal fun wikipediaApiUrl(
    server: String,
    lang: String,
    title: String,
    langLinkFor: String? = null,
): String? {
    val origin = wikiOrigin(server, lang) ?: return null
    val targetLang =
        langLinkFor?.let {
            normalizeWikiEdition(it).takeIf(::isValidWikiEdition) ?: return null
        }
    val prop = if (targetLang != null) "extracts|pageprops|info|langlinks" else "extracts|pageprops|info"
    return URLBuilder(origin)
        .apply {
            appendPathSegments("w", "api.php")
            parameters.append("action", "query")
            parameters.append("prop", prop)
            parameters.append("exintro", "1")
            parameters.append("explaintext", "1")
            parameters.append("ppprop", "disambiguation")
            parameters.append("inprop", "url")
            if (targetLang != null) parameters.append("lllang", targetLang)
            parameters.append("redirects", "1")
            parameters.append("format", "json")
            parameters.append("formatversion", "2")
            parameters.append("titles", title.replace(' ', '_'))
        }.buildString()
}

/**
 * Wikidata `wbgetentities` URL when the active server is Wikimedia's default Wikipedia host (or a
 * local test server), else null so a user's custom Wikipedia mirror never leaks to Wikidata.
 */
internal fun wikidataSitelinksUrl(
    server: String,
    qid: String,
    languages: List<String>,
): String? {
    val validLanguages = languages.map(::normalizeWikiEdition).filter(::isValidWikiEdition)
    if (validLanguages.isEmpty()) return null
    val base =
        when {
            isWikimediaHost(server) -> ServerDefaults.WIKIDATA_COMPANION_URL
            ServerUrl.hostOf(server) in ServerUrl.cleartextHosts -> server
            else -> return null
        }
    return URLBuilder(base)
        .apply {
            appendPathSegments("w", "api.php")
            parameters.append("action", "wbgetentities")
            parameters.append("ids", qid)
            parameters.append("props", "sitelinks")
            parameters.append("sitefilter", validLanguages.joinToString("|") { "${it}wiki" })
            parameters.append("format", "json")
        }.buildString()
}

private fun defaultWikipediaArticleUrl(
    server: String,
    lang: String,
    title: String,
): String? {
    val origin = wikiOrigin(server, lang) ?: return null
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
    return WikipediaQueryResult(
        summary = WikipediaSummary(extract = extract, url = url, lang = lang, title = title),
        langLinkTitle = langLinkTitle,
    )
}

internal fun parseWikidataSitelinks(
    json: String,
    qid: String,
    languages: List<String>,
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
                sitelinks["${lang}wiki"]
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
