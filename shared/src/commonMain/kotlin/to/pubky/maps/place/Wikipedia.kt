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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerUrl
import to.pubky.maps.search.SearchHttpException
import to.pubky.maps.search.SearchJson
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import kotlin.time.Duration.Companion.seconds

/** An article introduction from Wikipedia's REST summary API, kept in the place cache. */
@Serializable
data class WikipediaSummary(
    /** Plain-text introduction (`extract`), never blank. */
    val extract: String,
    /** Web URL of the article ("Read on Wikipedia"), always http(s). */
    val url: String,
    /** ISO 639-1 language code of the article (`"de"`, `"en"`). */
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
     * and [SourceAnswer.Unreachable] when no server could be reached.
     */
    suspend fun summary(
        targets: List<WikipediaTarget>,
        language: String,
    ): SourceAnswer<WikipediaSummary?>
}

/**
 * [WikipediaSource] over HTTP using Wikimedia's REST summary endpoint
 * (`/api/rest_v1/page/summary/{title}`) on the user's Wikipedia server list.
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

        for (target in targets) {
            when (target) {
                is WikipediaTarget.Article -> {
                    val resolved = resolveArticle(target, candidates)
                    val summary =
                        when (resolved) {
                            is SourceAnswer.Answered -> {
                                lastAnsweredServer = resolved.server
                                resolved.value
                            }

                            SourceAnswer.Unreachable -> {
                                continue
                            }
                        }
                    if (summary != null) return SourceAnswer.Answered(summary, lastAnsweredServer)
                }

                is WikipediaTarget.Wikidata -> {
                    val sitelinks =
                        when (val links = fetchWikidataSitelinks(target.id, candidates)) {
                            is SourceAnswer.Answered -> {
                                lastAnsweredServer = links.server
                                links.value
                            }

                            SourceAnswer.Unreachable -> {
                                continue
                            }
                        }
                    for (lang in candidates) {
                        val title = sitelinks[lang] ?: continue
                        when (val answer = fetchSummary(lang, title, fallbackUrl = null)) {
                            is SourceAnswer.Answered -> {
                                lastAnsweredServer = answer.server
                                if (answer.value != null) return answer
                            }

                            SourceAnswer.Unreachable -> {}
                        }
                    }
                }
            }
        }
        return lastAnsweredServer?.let { SourceAnswer.Answered(null, it) } ?: SourceAnswer.Unreachable
    }

    private suspend fun resolveArticle(
        target: WikipediaTarget.Article,
        candidates: List<String>,
    ): SourceAnswer<WikipediaSummary?> {
        val tagLang = normalizeWikiEdition(target.lang)
        if (tagLang in candidates) {
            if (target.checkLangLinks && tagLang != candidates.first()) {
                val langLinked = fetchViaLangLinks(tagLang, target.title, candidates.first())
                if (langLinked is SourceAnswer.Answered && langLinked.value != null) return langLinked
            }
            return fetchSummary(tagLang, target.title, target.url)
        }
        // Tag is in another language (e.g. "de:..." on a "fr" phone): check phone's language then "en".
        var lastServer: String? = null
        for (lang in candidates) {
            when (val linked = fetchViaLangLinks(tagLang, target.title, lang)) {
                is SourceAnswer.Answered -> {
                    lastServer = linked.server
                    if (linked.value != null) return linked
                }

                SourceAnswer.Unreachable -> {}
            }
        }
        return lastServer?.let { SourceAnswer.Answered(null, it) } ?: SourceAnswer.Unreachable
    }

    private suspend fun fetchViaLangLinks(
        sourceLang: String,
        sourceTitle: String,
        targetLang: String,
    ): SourceAnswer<WikipediaSummary?> {
        val titleAnswer =
            fallback.first(servers()) { server ->
                val url = wikipediaLangLinksUrl(server, sourceLang, sourceTitle, targetLang)
                val response = client.get(url) { header(HttpHeaders.Accept, "application/json") }
                if (response.status == HttpStatusCode.NotFound) return@first null
                if (!response.status.isSuccess()) throw httpError(response)
                parseWikipediaLangLink(response.bodyAsText(), targetLang)
            }
        return when (titleAnswer) {
            is SourceAnswer.Answered -> {
                val targetTitle = titleAnswer.value ?: return SourceAnswer.Answered(null, titleAnswer.server)
                fetchSummary(targetLang, targetTitle, fallbackUrl = null)
            }

            SourceAnswer.Unreachable -> {
                SourceAnswer.Unreachable
            }
        }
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

    private suspend fun fetchSummary(
        lang: String,
        title: String,
        fallbackUrl: String?,
    ): SourceAnswer<WikipediaSummary?> =
        fallback.first(servers()) { server ->
            val url = wikipediaSummaryUrl(server, lang, title)
            val response = client.get(url) { header(HttpHeaders.Accept, "application/json") }
            if (response.status == HttpStatusCode.NotFound) return@first null
            if (!response.status.isSuccess()) throw httpError(response)
            val articleFallback = fallbackUrl ?: defaultWikipediaArticleUrl(server, lang, title)
            parseWikipediaSummary(response.bodyAsText(), lang, articleFallback)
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
 * the full summary loads or when Wikipedia cannot be reached.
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

/** Normalizes a phone locale language tag (`"de-CH"` -> `"de"`, legacy Java `"iw"` -> `"he"`). */
internal fun normalizePhoneLanguage(language: String): String {
    val base =
        language
            .trim()
            .lowercase()
            .substringBefore('-')
            .substringBefore('_')
    return when (base) {
        "iw" -> "he"
        "in" -> "id"
        "ji" -> "yi"
        "" -> "en"
        else -> base
    }
}

/** Normalizes a Wikipedia edition subdomain (`"BE-TARASK"` -> `"be-tarask"`), preserving hyphens. */
internal fun normalizeWikiEdition(lang: String): String = lang.trim().lowercase().ifEmpty { "en" }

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
    if (colon in 2..12) {
        val prefix = withoutFragment.substring(0, colon).lowercase()
        val rest = withoutFragment.substring(colon + 1).trim()
        if (prefix.all { it in 'a'..'z' || it == '-' } && rest.isNotEmpty()) {
            return Triple(normalizeWikiEdition(prefix), rest.replace(' ', '_'), null)
        }
    }
    return Triple(normalizePhoneLanguage(defaultLang), withoutFragment.replace(' ', '_'), null)
}

/** Parses `https://<lang>.wikipedia.org/wiki/<title>` into `(lang, title)`. */
internal fun parseWikipediaUrl(url: String): Pair<String, String>? {
    val trimmed = url.trim()
    val afterScheme =
        when {
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed.drop(8)
            trimmed.startsWith("http://", ignoreCase = true) -> trimmed.drop(7)
            else -> return null
        }
    val host = afterScheme.substringBefore('/').substringBefore(':').lowercase()
    val lang =
        when {
            host.endsWith(".m.wikipedia.org") -> host.removeSuffix(".m.wikipedia.org")
            host.endsWith(".wikipedia.org") -> host.removeSuffix(".wikipedia.org")
            else -> return null
        }
    if (lang.isEmpty() || lang == "www") return null
    val path = afterScheme.substringAfter('/', "")
    if (!path.startsWith("wiki/")) return null
    val rawTitle = path.removePrefix("wiki/").substringBefore('#').substringBefore('?')
    if (rawTitle.isEmpty()) return null
    val decoded = rawTitle.decodeURLPart().replace(' ', '_')
    return normalizeWikiEdition(lang) to decoded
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
): String = if (isWikimediaHost(server)) "https://$lang.wikipedia.org" else server

internal fun wikipediaSummaryUrl(
    server: String,
    lang: String,
    title: String,
): String =
    URLBuilder(wikiOrigin(server, lang))
        .apply {
            appendPathSegments(listOf("api", "rest_v1", "page", "summary", title.replace(' ', '_')), encodeSlash = true)
        }.buildString()

internal fun wikipediaLangLinksUrl(
    server: String,
    sourceLang: String,
    sourceTitle: String,
    targetLang: String,
): String =
    URLBuilder(wikiOrigin(server, sourceLang))
        .apply {
            appendPathSegments("w", "api.php")
            parameters.append("action", "query")
            parameters.append("titles", sourceTitle.replace(' ', '_'))
            parameters.append("prop", "langlinks")
            parameters.append("lllang", targetLang)
            parameters.append("redirects", "1")
            parameters.append("format", "json")
        }.buildString()

/**
 * Wikidata `wbgetentities` URL when the active server is Wikimedia's default Wikipedia host (or a
 * local test server), else null so a user's custom Wikipedia mirror never leaks to Wikidata.
 */
internal fun wikidataSitelinksUrl(
    server: String,
    qid: String,
    languages: List<String>,
): String? {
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
            parameters.append("sitefilter", languages.joinToString("|") { "${it}wiki" })
            parameters.append("format", "json")
        }.buildString()
}

private fun defaultWikipediaArticleUrl(
    server: String,
    lang: String,
    title: String,
): String =
    URLBuilder(if (isWikimediaHost(server)) "https://$lang.wikipedia.org" else server)
        .apply {
            appendPathSegments(listOf("wiki", title.replace(' ', '_')), encodeSlash = true)
        }.buildString()

/**
 * Reads a Wikipedia REST summary JSON response; null for disambiguation pages, non-article pages,
 * or answers with blank text.
 */
internal fun parseWikipediaSummary(
    json: String,
    requestedLang: String,
    fallbackUrl: String,
): WikipediaSummary? {
    val dto =
        try {
            SearchJson.decodeFromString(WikipediaSummaryDto.serializer(), json)
        } catch (_: Exception) {
            return null
        }
    if (dto.type != "standard") return null
    val extract = dto.extract?.trim()?.ifEmpty { null } ?: return null
    val url =
        httpLink(dto.contentUrls?.desktop?.page)
            ?: httpLink(dto.contentUrls?.mobile?.page)
            ?: httpLink(fallbackUrl)
            ?: return null
    val lang = dto.lang?.let(::normalizeWikiEdition) ?: normalizeWikiEdition(requestedLang)
    val title = dto.title?.trim()?.ifEmpty { null } ?: return null
    return WikipediaSummary(extract = extract, url = url, lang = lang, title = title)
}

internal fun parseWikipediaLangLink(
    json: String,
    targetLang: String,
): String? {
    val root =
        try {
            SearchJson.parseToJsonElement(json).jsonObject
        } catch (_: Exception) {
            return null
        }
    val pages = root["query"]?.jsonObject?.get("pages")?.jsonObject ?: return null
    for ((_, page) in pages) {
        val links = page.jsonObject["langlinks"]?.jsonArray ?: continue
        for (item in links) {
            val obj = item.jsonObject
            if (obj["lang"]?.jsonPrimitive?.contentOrNull == targetLang) {
                return obj["*"]
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.trim()
                    ?.ifEmpty { null }
            }
        }
    }
    return null
}

internal fun parseWikidataSitelinks(
    json: String,
    qid: String,
    languages: List<String>,
): Map<String, String> {
    val root =
        try {
            SearchJson.parseToJsonElement(json).jsonObject
        } catch (_: Exception) {
            return emptyMap()
        }
    val sitelinks =
        (root["entities"] as? JsonObject)
            ?.get(qid)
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
private data class WikipediaSummaryDto(
    val type: String? = null,
    val title: String? = null,
    val extract: String? = null,
    val lang: String? = null,
    @SerialName("content_urls") val contentUrls: WikipediaContentUrls? = null,
)

@Serializable
private data class WikipediaContentUrls(
    val desktop: WikipediaPageUrl? = null,
    val mobile: WikipediaPageUrl? = null,
)

@Serializable
private data class WikipediaPageUrl(
    val page: String? = null,
)
