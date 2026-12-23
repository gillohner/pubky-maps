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
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.net.OfflineModeGate
import to.pubky.maps.search.SourceAnswer
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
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

    @Test
    fun recordedGermanAndEnglishSummariesParseTitleExtractUrlAndLanguage() =
        runTest {
            val de =
                assertIs<WikipediaSummary>(
                    parseWikipediaSummary(
                        PlaceFixtures.read("wikipedia-summary-kunsthaus-de.json"),
                        requestedLang = "de",
                        fallbackUrl = "https://de.wikipedia.org/wiki/Kunsthaus_Z%C3%BCrich",
                    ),
                )
            assertEquals("de", de.lang)
            assertEquals("Kunsthaus Zürich", de.title)
            assertEquals("https://de.wikipedia.org/wiki/Kunsthaus_Z%C3%BCrich", de.url)
            assertTrue(de.extract.contains("Kunstmuseum der Schweiz"))

            val en =
                assertIs<WikipediaSummary>(
                    parseWikipediaSummary(
                        PlaceFixtures.read("wikipedia-summary-kunsthaus-en.json"),
                        requestedLang = "en",
                        fallbackUrl = "https://en.wikipedia.org/wiki/Kunsthaus_Z%C3%BCrich",
                    ),
                )
            assertEquals("en", en.lang)
            assertEquals("Kunsthaus Zürich", en.title)
            assertTrue(en.extract.contains("biggest art museum in Switzerland"))
        }

    @Test
    fun disambiguationAndMissingArticleReturnNull() =
        runTest {
            assertNull(
                parseWikipediaSummary(
                    PlaceFixtures.read("wikipedia-summary-disambiguation.json"),
                    requestedLang = "en",
                    fallbackUrl = "https://en.wikipedia.org/wiki/Mercury",
                ),
            )

            val http =
                HttpWikipedia(
                    client { respond("Not found", HttpStatusCode.NotFound) },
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
                                respond(PlaceFixtures.read("wikipedia-summary-disambiguation.json"), HttpStatusCode.OK)
                            }

                            "en.wikipedia.org" -> {
                                respond(PlaceFixtures.read("wikipedia-summary-kunsthaus-en.json"), HttpStatusCode.OK)
                            }

                            "de.wikipedia.org" -> {
                                respond(PlaceFixtures.read("wikipedia-summary-kunsthaus-de.json"), HttpStatusCode.OK)
                            }

                            else -> {
                                respondError(HttpStatusCode.NotFound)
                            }
                        }
                    },
                    servers = { listOf(ServerDefaults.WIKIPEDIA_DEFAULT_URL) },
                )

            val card =
                parsePinakesCard(PlaceFixtures.read("pinakes-card-kunsthaus.json"))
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
    fun osmWikipediaTagResolvesPhoneLanguageViaLangLinksThenEnglish() =
        runTest {
            val urls = mutableListOf<String>()
            val http =
                HttpWikipedia(
                    client { request ->
                        urls += request.url.toString()
                        when {
                            request.url.host == "de.wikipedia.org" && request.url.encodedPath.endsWith("/w/api.php") -> {
                                respond(
                                    """{"query":{"pages":{"1":{"title":"Kunsthaus Zürich","langlinks":[{"lang":"fr","*":"Kunsthaus de Zurich"}]}}}}""",
                                    HttpStatusCode.OK,
                                    headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString()),
                                )
                            }

                            request.url.host == "fr.wikipedia.org" -> {
                                respond(
                                    """{"type":"standard","title":"Kunsthaus de Zurich","lang":"fr","extract":"Le Kunsthaus de Zurich est un musée.","content_urls":{"desktop":{"page":"https://fr.wikipedia.org/wiki/Kunsthaus_de_Zurich"}}}""",
                                    HttpStatusCode.OK,
                                )
                            }

                            else -> {
                                respondError(HttpStatusCode.NotFound)
                            }
                        }
                    },
                    servers = { listOf(ServerDefaults.WIKIPEDIA_DEFAULT_URL) },
                )

            val targets = wikipediaTargets(card = null, facts = mapOf("wikipedia" to "de:Kunsthaus Zürich"), language = "fr")
            val answer = assertIs<SourceAnswer.Answered<WikipediaSummary?>>(http.summary(targets, "fr"))
            assertEquals("fr", answer.value?.lang)
            assertEquals("Le Kunsthaus de Zurich est un musée.", answer.value?.extract)
            assertTrue(urls.first().contains("de.wikipedia.org/w/api.php"))
            assertTrue(urls.last().contains("fr.wikipedia.org/api/rest_v1/page/summary/Kunsthaus_de_Zurich"))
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
                                )
                            }

                            request.url.host == "de.wikipedia.org" -> {
                                respond(PlaceFixtures.read("wikipedia-summary-kunsthaus-de.json"), HttpStatusCode.OK)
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
                            respond(PlaceFixtures.read("wikipedia-summary-kunsthaus-en.json"), HttpStatusCode.OK)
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
    fun hyphenatedEditionsLegacyLocalesFragmentsSlashesAndPreferredTagPriority() =
        runTest {
            assertEquals("he", normalizePhoneLanguage("iw-IL"))
            assertEquals("id", normalizePhoneLanguage("in"))
            assertEquals("yi", normalizePhoneLanguage("ji"))
            assertEquals("be-tarask", parseWikipediaTag("be-tarask:Мінск")?.first)
            assertEquals("Zürich", parseWikipediaTag("de:Zürich#Klima")?.second)
            assertEquals(
                "https://en.wikipedia.org/api/rest_v1/page/summary/AC%2FDC",
                wikipediaSummaryUrl(ServerDefaults.WIKIPEDIA_DEFAULT_URL, "en", "AC/DC"),
            )

            // Preferred-language OSM wikipedia tag takes priority over English alsoOn link.
            val cardWithEnglishOnly =
                parsePinakesCard(PlaceFixtures.read("pinakes-card-kunsthaus.json")).let { card ->
                    card.copy(alsoOn = card.alsoOn.filter { it.site == "Wikipedia (en)" })
                }
            val targets = wikipediaTargets(cardWithEnglishOnly, facts = mapOf("wikipedia" to "de:Kunsthaus Zürich"), language = "de")
            assertEquals("de", (targets.first() as WikipediaTarget.Article).lang)
        }
}
