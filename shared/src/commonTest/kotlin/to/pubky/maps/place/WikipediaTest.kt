package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.net.OfflineModeGate
import to.pubky.maps.search.SourceAnswer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WikipediaTest {
    @AfterTest
    fun resetOfflineMode() {
        OfflineMode.set(false)
    }

    private fun client(
        handler: suspend io.ktor.client.engine.mock.MockRequestHandleScope.(
            io.ktor.client.request.HttpRequestData,
        ) -> io.ktor.client.request.HttpResponseData,
    ): HttpClient =
        HttpClient(MockEngine(handler)) {
            expectSuccess = false
            install(OfflineModeGate)
        }

    private val jsonHeader = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    @Test
    fun recordedGermanAndEnglishIntrosParseFullTextParagraphsUrlAndLanguage() =
        runTest {
            val de =
                assertIs<WikipediaSummary>(
                    parseWikipediaQuery(
                        PlaceFixtures.read("wikipedia-summary-kunsthaus-de.json"),
                        requestedLang = "de",
                        fallbackUrl = "https://de.wikipedia.org/wiki/Kunsthaus_Z%C3%BCrich",
                    ).summary,
                )
            assertEquals("de", de.lang)
            assertEquals("Kunsthaus Zürich", de.title)
            assertEquals("https://de.wikipedia.org/wiki/Kunsthaus_Z%C3%BCrich", de.url)
            assertTrue(de.extract.length > 2000, "full introduction, not just the first paragraph")
            assertTrue("\n\n" in de.extract, "blank line between paragraphs")
            assertTrue(de.extract.contains("Kunstmuseum der Schweiz"))
            assertTrue(de.extract.contains("Verein Zürcher Kunstgesellschaft"))

            val en =
                assertIs<WikipediaSummary>(
                    parseWikipediaQuery(
                        PlaceFixtures.read("wikipedia-summary-kunsthaus-en.json"),
                        requestedLang = "en",
                        fallbackUrl = "https://en.wikipedia.org/wiki/Kunsthaus_Z%C3%BCrich",
                    ).summary,
                )
            assertEquals("en", en.lang)
            assertEquals("Kunsthaus Zürich", en.title)
            assertTrue(en.extract.contains("biggest art museum in Switzerland"))
        }

    @Test
    fun disambiguationAndMissingArticleReturnNull() =
        runTest {
            assertNull(
                parseWikipediaQuery(
                    PlaceFixtures.read("wikipedia-summary-disambiguation.json"),
                    requestedLang = "en",
                    fallbackUrl = "https://en.wikipedia.org/wiki/Mercury",
                ).summary,
            )
            assertNull(
                parseWikipediaQuery(
                    PlaceFixtures.read("wikipedia-summary-missing.json"),
                    requestedLang = "en",
                    fallbackUrl = "https://en.wikipedia.org/wiki/No_Such_Article_12345",
                ).summary,
            )

            val http =
                HttpWikipedia(
                    client { respond(PlaceFixtures.read("wikipedia-summary-missing.json"), HttpStatusCode.OK, jsonHeader) },
                    servers = { listOf(ServerDefaults.WIKIPEDIA_DEFAULT_URL) },
                )
            val targets = listOf(WikipediaTarget.Article("en", "No_Such_Article_12345"))
            val answer = assertIs<SourceAnswer.Answered<WikipediaSummary?>>(http.summary(targets, "en"))
            assertNull(answer.value)
        }

    @Test
    fun languageFallbackTriesPhoneLanguageThenEnglish() =
        runTest {
            val hosts = mutableListOf<String>()
            val http =
                HttpWikipedia(
                    client { request ->
                        hosts += request.url.host
                        when (request.url.host) {
                            "fr.wikipedia.org" -> {
                                respond(PlaceFixtures.read("wikipedia-summary-disambiguation.json"), HttpStatusCode.OK, jsonHeader)
                            }

                            "en.wikipedia.org" -> {
                                respond(PlaceFixtures.read("wikipedia-summary-kunsthaus-en.json"), HttpStatusCode.OK, jsonHeader)
                            }

                            "de.wikipedia.org" -> {
                                respond(PlaceFixtures.read("wikipedia-summary-kunsthaus-de.json"), HttpStatusCode.OK, jsonHeader)
                            }

                            else -> {
                                respondError(HttpStatusCode.NotFound)
                            }
                        }
                    },
                    servers = { listOf(ServerDefaults.WIKIPEDIA_DEFAULT_URL) },
                )

            val card = parsePinakesCard(PlaceFixtures.read("pinakes-card-kunsthaus.json"))
            val frTargets = wikipediaTargets(card, facts = null, language = "fr-CH")
            val frAnswer = assertIs<SourceAnswer.Answered<WikipediaSummary?>>(http.summary(frTargets, "fr-CH"))
            assertEquals("en", frAnswer.value?.lang)
            assertEquals(listOf("fr.wikipedia.org", "en.wikipedia.org"), hosts)

            hosts.clear()
            val deTargets = wikipediaTargets(card, facts = null, language = "de")
            val deAnswer = assertIs<SourceAnswer.Answered<WikipediaSummary?>>(http.summary(deTargets, "de"))
            assertEquals("de", deAnswer.value?.lang)
            assertEquals(listOf("de.wikipedia.org"), hosts)
        }

    @Test
    fun osmWikipediaTagResolvesPhoneLanguageAndLangLinksInSingleSourceRequest() =
        runTest {
            val urls = mutableListOf<String>()
            val http =
                HttpWikipedia(
                    client { request ->
                        urls += request.url.toString()
                        when {
                            request.url.host == "de.wikipedia.org" && request.url.parameters["lllang"] == "fr" -> {
                                respond(PlaceFixtures.read("wikipedia-langlinks-kunsthaus-de-fr.json"), HttpStatusCode.OK, jsonHeader)
                            }

                            request.url.host == "fr.wikipedia.org" -> {
                                respond(
                                    """{"query":{"pages":[{"title":"Kunsthaus de Zurich","pagelanguage":"fr","fullurl":"https://fr.wikipedia.org/wiki/Kunsthaus_de_Zurich","extract":"Le Kunsthaus de Zurich est un musée."}]}}""",
                                    HttpStatusCode.OK,
                                    jsonHeader,
                                )
                            }

                            request.url.host == "en.wikipedia.org" && request.url.parameters["lllang"] == "de" -> {
                                respond(
                                    """{"query":{"pages":[{"title":"Kunsthaus Zürich","pagelanguage":"en","fullurl":"https://en.wikipedia.org/wiki/Kunsthaus_Z%C3%BCrich","extract":"English intro."}]}}""",
                                    HttpStatusCode.OK,
                                    jsonHeader,
                                )
                            }

                            else -> {
                                respondError(HttpStatusCode.NotFound)
                            }
                        }
                    },
                    servers = { listOf(ServerDefaults.WIKIPEDIA_DEFAULT_URL) },
                )

            val frTargets = wikipediaTargets(card = null, facts = mapOf("wikipedia" to "de:Kunsthaus Zürich"), language = "fr")
            val frAnswer = assertIs<SourceAnswer.Answered<WikipediaSummary?>>(http.summary(frTargets, "fr"))
            assertEquals("fr", frAnswer.value?.lang)
            assertEquals("Le Kunsthaus de Zurich est un musée.", frAnswer.value?.extract)
            assertEquals(2, urls.size)
            assertTrue(urls[0].contains("de.wikipedia.org/w/api.php") && "lllang=fr" in urls[0])
            assertTrue(urls[1].contains("fr.wikipedia.org/w/api.php"))

            // When the tag is English on a German phone and no German langlink exists, the same
            // response already carries the English introduction without a second request.
            urls.clear()
            val deTargets = wikipediaTargets(card = null, facts = mapOf("wikipedia" to "en:Kunsthaus Zürich"), language = "de")
            val deAnswer = assertIs<SourceAnswer.Answered<WikipediaSummary?>>(http.summary(deTargets, "de"))
            assertEquals("en", deAnswer.value?.lang)
            assertEquals("English intro.", deAnswer.value?.extract)
            assertEquals(1, urls.size)
        }

    @Test
    fun osmWikidataTagUsesWikidataCompanionOnlyForDefaultWikimediaServer() =
        runTest {
            val hosts = mutableListOf<String>()
            val http =
                HttpWikipedia(
                    client { request ->
                        hosts += request.url.host
                        when {
                            request.url.host == "www.wikidata.org" -> {
                                respond(
                                    """{"entities":{"Q685038":{"sitelinks":{"dewiki":{"title":"Kunsthaus Zürich"},"enwiki":{"title":"Kunsthaus Zürich"}}}}}""",
                                    HttpStatusCode.OK,
                                    jsonHeader,
                                )
                            }

                            request.url.host == "de.wikipedia.org" -> {
                                respond(PlaceFixtures.read("wikipedia-summary-kunsthaus-de.json"), HttpStatusCode.OK, jsonHeader)
                            }

                            else -> {
                                respondError(HttpStatusCode.NotFound)
                            }
                        }
                    },
                    servers = { listOf(ServerDefaults.WIKIPEDIA_DEFAULT_URL) },
                )
            val targets = wikipediaTargets(card = null, facts = mapOf("wikidata" to "Q685038"), language = "de")
            val answer = assertIs<SourceAnswer.Answered<WikipediaSummary?>>(http.summary(targets, "de"))
            assertEquals("de", answer.value?.lang)
            assertEquals(listOf("www.wikidata.org", "de.wikipedia.org"), hosts)

            // A custom mirror server must never contact wikidata.org.
            hosts.clear()
            val customHttp =
                HttpWikipedia(
                    client { request ->
                        hosts += request.url.host
                        respondError(HttpStatusCode.NotFound)
                    },
                    servers = { listOf("https://wiki.example.org") },
                )
            val customAnswer = assertIs<SourceAnswer.Answered<WikipediaSummary?>>(customHttp.summary(targets, "de"))
            assertNull(customAnswer.value)
            assertEquals(emptyList(), hosts)
        }

    @Test
    fun neverGuessesAnArticleFromNameAlone() =
        runTest {
            var asked = 0
            val http =
                HttpWikipedia(
                    client {
                        asked++
                        respondError(HttpStatusCode.InternalServerError)
                    },
                    servers = { listOf(ServerDefaults.WIKIPEDIA_DEFAULT_URL) },
                )
            val targets = wikipediaTargets(card = null, facts = mapOf("opening_hours" to "24/7"), language = "en")
            assertEquals(emptyList(), targets)
            val answer = assertIs<SourceAnswer.Answered<WikipediaSummary?>>(http.summary(targets, "en"))
            assertNull(answer.value)
            assertEquals(0, asked)
        }

    @Test
    fun serverFallbackAndOfflineMode() =
        runTest {
            val hosts = mutableListOf<String>()
            val http =
                HttpWikipedia(
                    client { request ->
                        hosts += request.url.host
                        if (request.url.host == "down.example") {
                            respondError(HttpStatusCode.ServiceUnavailable)
                        } else {
                            respond(PlaceFixtures.read("wikipedia-summary-kunsthaus-en.json"), HttpStatusCode.OK, jsonHeader)
                        }
                    },
                    servers = { listOf("https://down.example", "https://mirror.example") },
                )
            val targets = listOf(WikipediaTarget.Article("en", "Kunsthaus_Zürich"))
            val answer = assertIs<SourceAnswer.Answered<WikipediaSummary?>>(http.summary(targets, "en"))
            assertEquals("https://mirror.example", answer.server)
            assertEquals(listOf("down.example", "mirror.example"), hosts)

            OfflineMode.set(true)
            hosts.clear()
            assertEquals(SourceAnswer.Unreachable, http.summary(targets, "en"))
            assertEquals(emptyList(), hosts)
        }

    @Test
    fun rejectsUntrustedHostsInvalidEditionsUserinfoPortsAndFragments() =
        runTest {
            val badUrls =
                listOf(
                    "https://evil.example?.wikipedia.org/wiki/X",
                    "https://evil.example#@en.wikipedia.org/wiki/X",
                    "https://en.wikipedia.org?.evil.example/wiki/X",
                    "https://www.wikipedia.org/wiki/X",
                    "https://m.wikipedia.org/wiki/X",
                    "https://user:pass@en.wikipedia.org/wiki/X",
                    "https://en.wikipedia.org:8443/wiki/X",
                    "https://en.wikipedia.org:443/wiki/X",
                    "https://--.wikipedia.org/wiki/X",
                )
            for (bad in badUrls) {
                assertNull(parseWikipediaUrl(bad), bad)
                assertNull(parseWikipediaTag(bad), bad)
            }
            assertNull(parseWikipediaTag("--:X"))
            assertNull(parseWikipediaTag("www:X"))
            assertNull(parseWikipediaTag("m:X"))
            assertNull(wikipediaApiUrl(ServerDefaults.WIKIPEDIA_DEFAULT_URL, "--", "X"))
            assertNull(wikipediaApiUrl(ServerDefaults.WIKIPEDIA_DEFAULT_URL, "www", "X"))

            var asked = 0
            val http =
                HttpWikipedia(
                    client {
                        asked++
                        respondError(HttpStatusCode.InternalServerError)
                    },
                    servers = { listOf(ServerDefaults.WIKIPEDIA_DEFAULT_URL) },
                )
            val card =
                PlaceCardInfo(
                    id = "1",
                    uri = "https://www.openstreetmap.org/node/1",
                    name = "Test",
                    type = null,
                    category = null,
                    address = null,
                    lat = 47.0,
                    lon = 8.0,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = badUrls.mapIndexed { i, u -> AlsoOnLink("Wikipedia ($i)", u, derived = true) },
                    refs = emptyList(),
                    collections = 0,
                    facts = mapOf("wikipedia" to "--:X"),
                )
            val targets =
                wikipediaTargets(card, facts = mapOf("wikipedia" to "https://evil.example?.wikipedia.org/wiki/X"), language = "en")
            assertEquals(emptyList(), targets)
            assertIs<SourceAnswer.Answered<WikipediaSummary?>>(http.summary(targets, "en"))
            assertEquals(0, asked)
        }

    @Test
    fun badPercentEncodingInWikipediaUrlDoesNotCrash() =
        runTest {
            assertNull(parseWikipediaUrl("https://en.wikipedia.org/wiki/100%_Caf%C3%A9"))
            assertNull(parseWikipediaUrl("https://en.wikipedia.org/wiki/Caf%C3%A9%"))
            assertEquals("en" to "100%_Café", parseWikipediaUrl("https://en.wikipedia.org/wiki/100%25_Caf%C3%A9"))
        }

    @Test
    fun formatsExtractParagraphsAndCleansEmptyParentheses() =
        runTest {
            val raw = "Eiffel Tower (  EYE-fəl; French: Tour Eiffel [tuʁ ɛfɛl] ) is a tower.\nSecond paragraph (  ; ) here.\n\n"
            assertEquals(
                "Eiffel Tower (EYE-fəl; French: Tour Eiffel [tuʁ ɛfɛl]) is a tower.\n\nSecond paragraph here.",
                formatWikipediaExtract(raw),
            )
            assertNull(formatWikipediaExtract("   \n  "))
        }

    @Test
    fun returnsUnreachableWhenAnyNeededRequestFailsWithoutAnArticle() =
        runTest {
            // Case 1: langlinks for de found fr title, fr fetch failed, en has no langlink -> Unreachable.
            val httpLangLinkTimeout =
                HttpWikipedia(
                    client { request ->
                        when {
                            request.url.host == "de.wikipedia.org" && request.url.parameters["lllang"] == "fr" -> {
                                respond(PlaceFixtures.read("wikipedia-langlinks-kunsthaus-de-fr.json"), HttpStatusCode.OK, jsonHeader)
                            }

                            request.url.host == "fr.wikipedia.org" -> {
                                respondError(HttpStatusCode.ServiceUnavailable)
                            }

                            request.url.host == "de.wikipedia.org" && request.url.parameters["lllang"] == "en" -> {
                                respond(PlaceFixtures.read("wikipedia-summary-kunsthaus-de.json"), HttpStatusCode.OK, jsonHeader)
                            }

                            else -> {
                                respondError(HttpStatusCode.NotFound)
                            }
                        }
                    },
                    servers = { listOf(ServerDefaults.WIKIPEDIA_DEFAULT_URL) },
                )
            val targets1 = wikipediaTargets(card = null, facts = mapOf("wikipedia" to "de:Kunsthaus Zürich"), language = "fr")
            assertEquals(SourceAnswer.Unreachable, httpLangLinkTimeout.summary(targets1, "fr"))

            // Case 2: first target missing (200 missing), Wikidata target timed out -> Unreachable.
            val httpWikidataTimeout =
                HttpWikipedia(
                    client { request ->
                        when (request.url.host) {
                            "en.wikipedia.org" -> {
                                respond(PlaceFixtures.read("wikipedia-summary-missing.json"), HttpStatusCode.OK, jsonHeader)
                            }

                            "www.wikidata.org" -> {
                                respondError(HttpStatusCode.GatewayTimeout)
                            }

                            else -> {
                                respondError(HttpStatusCode.NotFound)
                            }
                        }
                    },
                    servers = { listOf(ServerDefaults.WIKIPEDIA_DEFAULT_URL) },
                )
            val targets2 =
                listOf(
                    WikipediaTarget.Article("en", "No_Such_Article_12345"),
                    WikipediaTarget.Wikidata("Q685038"),
                )
            assertEquals(SourceAnswer.Unreachable, httpWikidataTimeout.summary(targets2, "en"))
        }

    @Test
    fun htmlOrMalformed200ResponseThrowsSoServerFallbackTriesNextServer() =
        runTest {
            assertFailsWith<SerializationException> {
                parseWikipediaQuery("<html>Captive portal</html>", "en", "https://en.wikipedia.org/wiki/X")
            }
            assertFailsWith<IllegalStateException> {
                parseWikipediaQuery("""{"error":{"code":"readonly"}}""", "en", "https://en.wikipedia.org/wiki/X")
            }
            assertFailsWith<SerializationException> {
                parseWikidataSitelinks("<html>Captive portal</html>", "Q1", listOf("en"))
            }

            val hosts = mutableListOf<String>()
            val http =
                HttpWikipedia(
                    client { request ->
                        hosts += request.url.host
                        when (request.url.host) {
                            "portal.example" -> {
                                respond("<html><body>Sign in</body></html>", HttpStatusCode.OK)
                            }

                            else -> {
                                respond(PlaceFixtures.read("wikipedia-summary-kunsthaus-en.json"), HttpStatusCode.OK, jsonHeader)
                            }
                        }
                    },
                    servers = { listOf("https://portal.example", "https://mirror.example") },
                )
            val targets = listOf(WikipediaTarget.Article("en", "Kunsthaus_Zürich"))
            val answer = assertIs<SourceAnswer.Answered<WikipediaSummary?>>(http.summary(targets, "en"))
            assertEquals("https://mirror.example", answer.server)
            assertEquals(listOf("portal.example", "mirror.example"), hosts)
            assertTrue(answer.value?.extract?.contains("Kunsthaus Zürich") == true)
        }

    @Test
    fun hyphenatedEditionsLegacyLocalesFragmentsSlashesAndPreferredTagPriority() =
        runTest {
            assertEquals("he", normalizePhoneLanguage("iw-IL"))
            assertEquals("id", normalizePhoneLanguage("in"))
            assertEquals("yi", normalizePhoneLanguage("ji"))
            assertEquals("be-tarask", parseWikipediaTag("be-tarask:Мінск")?.first)
            assertEquals("Zürich", parseWikipediaTag("de:Zürich#Klima")?.second)
            val apiUrl = wikipediaApiUrl(ServerDefaults.WIKIPEDIA_DEFAULT_URL, "en", "AC/DC")
            assertTrue(apiUrl != null && "titles=AC%2FDC" in apiUrl)

            // Preferred-language OSM wikipedia tag takes priority over English alsoOn link.
            val cardWithEnglishOnly =
                parsePinakesCard(PlaceFixtures.read("pinakes-card-kunsthaus.json")).let { card ->
                    card.copy(alsoOn = card.alsoOn.filter { it.site == "Wikipedia (en)" })
                }
            val targets = wikipediaTargets(cardWithEnglishOnly, facts = mapOf("wikipedia" to "de:Kunsthaus Zürich"), language = "de")
            assertEquals("de", (targets.first() as WikipediaTarget.Article).lang)
        }
}
