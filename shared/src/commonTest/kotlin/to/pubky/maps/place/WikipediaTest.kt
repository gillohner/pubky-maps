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
                    "https:///",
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

    @Test
    fun wikivoyageRecordedSummariesParseDisambiguationMissingAndWikidataFallback() =
        runTest {
            val de =
                assertIs<WikipediaSummary>(
                    parseWikipediaQuery(
                        PlaceFixtures.read("wikivoyage-summary-zurich-de.json"),
                        requestedLang = "de",
                        fallbackUrl = "https://de.wikivoyage.org/wiki/Z%C3%BCrich",
                    ).summary,
                )
            assertEquals("de", de.lang)
            assertEquals("Zürich", de.title)
            assertEquals("https://de.wikivoyage.org/wiki/Z%C3%BCrich", de.url)
            assertTrue(de.extract.contains("Hauptstadt des gleichnamigen Kantons"))

            val en =
                assertIs<WikipediaSummary>(
                    parseWikipediaQuery(
                        PlaceFixtures.read("wikivoyage-summary-zurich-en.json"),
                        requestedLang = "en",
                        fallbackUrl = "https://en.wikivoyage.org/wiki/Zurich",
                    ).summary,
                )
            assertEquals("en", en.lang)
            assertEquals("Zurich", en.title)
            assertTrue(en.extract.contains("largest city in Switzerland"))

            assertNull(
                parseWikipediaQuery(
                    PlaceFixtures.read("wikivoyage-summary-disambiguation.json"),
                    requestedLang = "en",
                    fallbackUrl = "https://en.wikivoyage.org/wiki/Springfield",
                ).summary,
            )
            assertNull(
                parseWikipediaQuery(
                    PlaceFixtures.read("wikivoyage-summary-missing.json"),
                    requestedLang = "en",
                    fallbackUrl = "https://en.wikivoyage.org/wiki/No_Such_Article_12345",
                ).summary,
            )

            // Recorded Wikidata sitelinks give both Wikipedia and Wikivoyage titles from one fixture.
            val sitelinks =
                parseWikidataSitelinks(
                    PlaceFixtures.read("wikidata-sitelinks-zurich.json"),
                    "Q72",
                    listOf("fr", "en", "de"),
                    site = WikiSite.Wikivoyage,
                )
            assertEquals(mapOf("en" to "Zurich", "de" to "Zürich"), sitelinks)

            // Language fallback: French phone has no frwikivoyage sitelink -> falls back to English.
            val urls = mutableListOf<String>()
            val http =
                HttpWikipedia(
                    client { request ->
                        urls += request.url.toString()
                        when (request.url.host) {
                            "www.wikidata.org" -> {
                                respond(
                                    PlaceFixtures.read("wikidata-sitelinks-zurich.json"),
                                    HttpStatusCode.OK,
                                    jsonHeader,
                                )
                            }

                            "en.wikivoyage.org" -> {
                                respond(
                                    PlaceFixtures.read("wikivoyage-summary-zurich-en.json"),
                                    HttpStatusCode.OK,
                                    jsonHeader,
                                )
                            }

                            "de.wikivoyage.org" -> {
                                respond(
                                    PlaceFixtures.read("wikivoyage-summary-zurich-de.json"),
                                    HttpStatusCode.OK,
                                    jsonHeader,
                                )
                            }

                            else -> {
                                respondError(HttpStatusCode.NotFound)
                            }
                        }
                    },
                    servers = { listOf(ServerDefaults.WIKIVOYAGE_DEFAULT_URL) },
                    site = WikiSite.Wikivoyage,
                )
            val targets = wikivoyageTargets(card = null, facts = mapOf("wikidata" to "Q72"), language = "fr-CH")
            val frAnswer = assertIs<SourceAnswer.Answered<WikipediaSummary?>>(http.summary(targets, "fr-CH"))
            assertEquals("en", frAnswer.value?.lang)
            assertEquals("https://en.wikivoyage.org/wiki/Zurich", frAnswer.value?.url)
            assertTrue(urls.any { "sitefilter=frwikivoyage%7Cenwikivoyage" in it || "sitefilter=frwikivoyage|enwikivoyage" in it })

            // German phone uses dewikivoyage directly.
            val deTargets = wikivoyageTargets(card = null, facts = mapOf("wikidata" to "Q72"), language = "de")
            val deAnswer = assertIs<SourceAnswer.Answered<WikipediaSummary?>>(http.summary(deTargets, "de"))
            assertEquals("de", deAnswer.value?.lang)
            assertEquals("https://de.wikivoyage.org/wiki/Z%C3%BCrich", deAnswer.value?.url)
        }

    @Test
    fun wikipediaExtractsWikibaseItemAndWikivoyageRespectsOfflineAndCustomMirrors() =
        runTest {
            val wiki =
                assertIs<WikipediaSummary>(
                    parseWikipediaQuery(
                        PlaceFixtures.read("wikipedia-summary-zurich-de.json"),
                        requestedLang = "de",
                        fallbackUrl = "https://de.wikipedia.org/wiki/Z%C3%BCrich",
                    ).summary,
                )
            assertEquals("Q72", wiki.wikibaseItem)

            val voyageTargetsFromWikibase =
                wikivoyageTargets(
                    card = null,
                    facts = null,
                    language = "de",
                    wikibaseItem = wiki.wikibaseItem,
                )
            assertEquals(listOf(WikipediaTarget.Wikidata("Q72")), voyageTargetsFromWikibase)

            // Custom Wikivoyage mirror never leaks to www.wikidata.org.
            assertNull(wikidataSitelinksUrl("https://voyage-mirror.example", "Q72", listOf("de", "en"), WikiSite.Wikivoyage))
            assertTrue(
                wikidataSitelinksUrl(ServerDefaults.WIKIVOYAGE_DEFAULT_URL, "Q72", listOf("de", "en"), WikiSite.Wikivoyage)
                    ?.startsWith("https://www.wikidata.org/") == true,
            )

            // Offline mode skips Wikivoyage requests completely.
            OfflineMode.set(true)
            var asked = 0
            val offlineVoyage =
                HttpWikipedia(
                    client {
                        asked++
                        respondError(HttpStatusCode.ServiceUnavailable)
                    },
                    servers = { listOf(ServerDefaults.WIKIVOYAGE_DEFAULT_URL) },
                    site = WikiSite.Wikivoyage,
                )
            assertEquals(SourceAnswer.Unreachable, offlineVoyage.summary(voyageTargetsFromWikibase, "de"))
            assertEquals(0, asked)
        }

    @Test
    fun travelGuideKindFilterCoversTownsDistrictsSightsAirportsAndExplicitTags() =
        runTest {
            fun place(category: String?) =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/1",
                    name = "Test",
                    point = null,
                    osm = null,
                    source = PlaceSource.Pinakes,
                    category = category,
                )

            fun card(
                type: String = "Place",
                typePath: List<String> = listOf("Thing", "Place"),
                category: String? = null,
                alsoOn: List<AlsoOnLink> = emptyList(),
                facts: Map<String, String> = emptyMap(),
                event: CardEvent? = null,
            ) = PlaceCardInfo(
                id = "id",
                uri = "https://www.openstreetmap.org/node/1",
                name = "Test",
                type = type,
                category = category,
                address = null,
                lat = null,
                lon = null,
                description = null,
                image = null,
                credits = emptyList(),
                attribution = null,
                alsoOn = alsoOn,
                refs = emptyList(),
                collections = 0,
                facts = facts,
                typePath = typePath,
                event = event,
            )

            assertTrue(isTravelGuidePlace(place("place/city"), card(type = "City", typePath = listOf("Thing", "Place", "City"))))
            assertTrue(isTravelGuidePlace(place("place/suburb"), card(category = "place/suburb")))
            assertTrue(isTravelGuidePlace(place("tourism/museum"), card(type = "Museum", typePath = listOf("Thing", "Place", "Museum"))))
            assertTrue(isTravelGuidePlace(place("natural/peak"), card(category = "natural/peak")))
            assertTrue(
                isTravelGuidePlace(place("aeroway/aerodrome"), card(type = "Airport", typePath = listOf("Thing", "Place", "Airport"))),
            )
            // Unclassified Place (like Grossmünster's Wikidata card).
            assertTrue(isTravelGuidePlace(place(null), card()))

            // Cafés, shops, bus/tram stops and events are excluded unless explicitly tagged for Wikivoyage.
            assertTrue(!isTravelGuidePlace(place("amenity/cafe"), card(type = "CafeOrCoffeeShop", category = "amenity/cafe")))
            assertTrue(!isTravelGuidePlace(place("railway/tram_stop"), card(category = "railway/tram_stop")))
            assertTrue(!isTravelGuidePlace(place(null), card(type = "Event", typePath = listOf("Thing", "Event"), event = CardEvent(0))))
            assertTrue(!isTravelGuidePlace(place("Event").copy(event = CardEvent(0)), null))
            assertTrue(
                isTravelGuidePlace(
                    place("Event").copy(event = CardEvent(0)),
                    card(type = "Museum", typePath = listOf("Thing", "Place", "Museum")),
                ),
            )
            // Realistic human-readable PlaceRef.category labels when card is null or unclassified:
            val nonGuideLabels =
                listOf(
                    "Café",
                    "Bakery",
                    "Restaurant",
                    "Bookshop",
                    "Gift shop",
                    "Hotel",
                    "Pharmacy",
                    "School",
                    "Tram stop",
                    "Bus stop",
                    "Station",
                    "Street",
                )
            for (nonGuide in nonGuideLabels) {
                assertTrue(!isTravelGuidePlace(place(nonGuide), card = null), nonGuide)
                assertTrue(!isTravelGuidePlace(place(nonGuide), card()), "unclassified card with $nonGuide")
            }
            for (guide in listOf("City", "Suburb", "Museum", "Park", "Airport", null)) {
                assertTrue(isTravelGuidePlace(place(guide), card = null), guide.toString())
            }
            assertTrue(
                isTravelGuidePlace(
                    place("amenity/cafe"),
                    card(category = "amenity/cafe", facts = mapOf("wikivoyage" to "de:Zürich")),
                ),
            )
            assertTrue(
                isTravelGuidePlace(
                    place("amenity/cafe"),
                    card(
                        category = "amenity/cafe",
                        alsoOn = listOf(AlsoOnLink("Wikivoyage (en)", "https://en.wikivoyage.org/wiki/Zurich", derived = true)),
                    ),
                ),
            )
        }

    @Test
    fun partialFallbackFlagsWhenPreferredLanguageWasUnreachableBeforeEnglishAnswered() =
        runTest {
            val http =
                HttpWikipedia(
                    client { request ->
                        when (request.url.host) {
                            "de.wikipedia.org" -> {
                                respondError(HttpStatusCode.ServiceUnavailable)
                            }

                            "en.wikipedia.org" -> {
                                respond(
                                    PlaceFixtures.read("wikipedia-summary-kunsthaus-en.json"),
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
            val card = parsePinakesCard(PlaceFixtures.read("pinakes-card-kunsthaus.json"))
            val answer = assertIs<SourceAnswer.Answered<WikipediaSummary?>>(http.summary(wikipediaTargets(card, null, "de"), "de"))
            assertEquals("en", answer.value?.lang)
            assertTrue(answer.value?.partialFallback == true)

            // Same when an English OSM tag's preferred-language langlink fetch is unreachable.
            val langLinkHttp =
                HttpWikipedia(
                    client { request ->
                        when {
                            request.url.host == "en.wikipedia.org" -> {
                                respond(
                                    """{"query":{"pages":[{"title":"Zurich","pagelanguage":"en","fullurl":"https://en.wikipedia.org/wiki/Zurich","extract":"Zurich is a city.","langlinks":[{"lang":"de","title":"Zürich"}]}]}}""",
                                    HttpStatusCode.OK,
                                    jsonHeader,
                                )
                            }

                            request.url.host == "de.wikipedia.org" -> {
                                respondError(HttpStatusCode.ServiceUnavailable)
                            }

                            else -> {
                                respondError(HttpStatusCode.NotFound)
                            }
                        }
                    },
                    servers = { listOf(ServerDefaults.WIKIPEDIA_DEFAULT_URL) },
                )
            val tagAnswer =
                assertIs<SourceAnswer.Answered<WikipediaSummary?>>(
                    langLinkHttp.summary(wikipediaTargets(null, mapOf("wikipedia" to "en:Zurich"), "de"), "de"),
                )
            assertEquals("en", tagAnswer.value?.lang)
            assertTrue(tagAnswer.value?.partialFallback == true)
        }

    @Test
    fun malformedPagepropsAndSitelinkFieldsDoNotAbortValidSummariesOrLanguages() {
        val wikiJson =
            """
            {
              "query": {
                "pages": [
                  {
                    "title": "Kunsthaus Zürich",
                    "pagelanguage": "en",
                    "fullurl": "https://en.wikipedia.org/wiki/Kunsthaus_Z%C3%BCrich",
                    "extract": "Art museum in Zurich.",
                    "pageprops": {"wikibase_item": {"unexpected": true}}
                  }
                ]
              }
            }
            """.trimIndent()
        val parsed = parseWikipediaQuery(wikiJson, "en", fallbackUrl = null)
        assertEquals("Kunsthaus Zürich", parsed.summary?.title)
        assertNull(parsed.summary?.wikibaseItem)

        assertEquals(emptyMap(), parseWikidataSitelinks("""{"entities":{"Q1":null}}""", "Q1", listOf("en")))
        assertEquals(emptyMap(), parseWikidataSitelinks("""{"entities":{"Q1":{"sitelinks":null}}}""", "Q1", listOf("en")))
        val partialSitelinks =
            """
            {
              "entities": {
                "Q1": {
                  "sitelinks": {
                    "frwiki": null,
                    "dewiki": {"title": {"bad": 1}},
                    "enwiki": {"title": "Zurich"}
                  }
                }
              }
            }
            """.trimIndent()
        assertEquals(
            mapOf("en" to "Zurich"),
            parseWikidataSitelinks(partialSitelinks, "Q1", listOf("fr", "de", "en")),
        )
    }
}
