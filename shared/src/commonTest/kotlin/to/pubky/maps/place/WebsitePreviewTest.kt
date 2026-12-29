package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import to.pubky.maps.TestClock
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.search.SourceAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WebsitePreviewTest {
    private val json = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())

    private fun card(
        uri: String = "https://www.schweizerhof-luzern.ch/",
        name: String? = "Hotel Schweizerhof Luzern",
        description: String? = "Five-star luxury hotel directly on Lake Lucerne.",
        image: String? = "https://www.schweizerhof-luzern.ch/bilder/seo/socialMediaFallbackImage.jpg",
        site: String? = "Hotel Schweizerhof Luzern",
        facts: Map<String, String> = emptyMap(),
    ) = PlaceCardInfo(
        id = "card-1",
        uri = uri,
        name = name,
        type = "Hotel",
        category = null,
        address = null,
        lat = null,
        lon = null,
        description = description,
        image = image,
        credits = emptyList(),
        attribution = null,
        alsoOn = emptyList(),
        refs = emptyList(),
        collections = 0,
        facts = facts,
        site = site,
    )

    @Test
    fun websitePreviewTargetReadsOsmAndOvertureWebsitesAndSkipsSelfCard() {
        val osmPlace =
            PlaceRef(
                uri = "https://www.openstreetmap.org/node/1",
                name = "Hotel Schweizerhof",
                point = GeoPoint(47.0539, 8.3124),
                osm = OsmId(OsmType.Node, 1),
                source = PlaceSource.Map,
            )
        val osmPage =
            PlacePageState(
                place = osmPlace,
                card = card(uri = osmPlace.uri, facts = mapOf("contact:website" to "schweizerhof-luzern.ch")),
            )
        assertEquals("https://schweizerhof-luzern.ch", websitePreviewTarget(osmPage))

        val overtureWithoutPubkyUri =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "overture:ov-1",
                        name = "Bäckerei",
                        point = GeoPoint(47.37, 8.54),
                        osm = null,
                        source = PlaceSource.Overture,
                        overtureId = "ov-1",
                        hasPubkyUri = false,
                    ),
                keptDetails = KeptDetails(mapOf("website" to "https://baeckerei.example.ch/"), fetchedAt = 1_000),
            )
        assertNull(websitePreviewTarget(overtureWithoutPubkyUri))

        val overtureWithPubkyUri =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://baeckerei.example.ch/",
                        name = "Bäckerei",
                        point = GeoPoint(47.37, 8.54),
                        osm = null,
                        source = PlaceSource.Overture,
                        overtureId = "ov-2",
                        hasPubkyUri = true,
                    ),
                keptDetails = KeptDetails(mapOf("phone" to "+41 44 111 22 33"), fetchedAt = 1_000),
            )
        assertEquals("https://baeckerei.example.ch/", websitePreviewTarget(overtureWithPubkyUri))

        // Already opened as that website's own Pinakes card: no duplicate preview card.
        val selfCard =
            PlacePageState(
                place = osmPlace,
                card = card(uri = "https://schweizerhof-luzern.ch/", facts = mapOf("website" to "https://schweizerhof-luzern.ch")),
            )
        assertNull(websitePreviewTarget(selfCard))
    }

    @Test
    fun websitePreviewFromCardBuildsTextFallbackAndDropsEmptyOrGenericImages() {
        // Real fallback photo is kept; title matching siteName is suppressed in favour of description.
        val preview =
            assertNotNull(
                websitePreviewFromCard(
                    "https://www.schweizerhof-luzern.ch/",
                    card(),
                ),
            )
        assertEquals("Hotel Schweizerhof Luzern", preview.siteName)
        assertEquals("Five-star luxury hotel directly on Lake Lucerne.", preview.text)
        assertEquals("https://www.schweizerhof-luzern.ch/bilder/seo/socialMediaFallbackImage.jpg", preview.imageUrl)

        // When site is absent, clean host name without www. is used; distinct title fills in when description is null.
        val hostFallback =
            assertNotNull(
                websitePreviewFromCard(
                    "https://www.kunsthaus.ch/exhibitions",
                    card(
                        name = "IKONEN",
                        description = null,
                        site = null,
                        image = "https://cdn.example.ch/logo.png",
                    ),
                ),
            )
        assertEquals("kunsthaus.ch", hostFallback.siteName)
        assertEquals("IKONEN", hostFallback.text)
        assertNull(hostFallback.imageUrl, "logo URL should be filtered out")

        val unsafeImageDropped =
            assertNotNull(
                websitePreviewFromCard(
                    "https://www.kunsthaus.ch/",
                    card(
                        name = "Kunsthaus",
                        description = "Art museum",
                        image = "https://127.0.0.1/hero.jpg",
                    ),
                ),
            )
        assertNull(unsafeImageDropped.imageUrl)

        // Neither text nor usable image -> null (no empty card).
        assertNull(
            websitePreviewFromCard(
                "https://example.ch/",
                card(
                    name = "example.ch",
                    description = null,
                    site = "example.ch",
                    image = "https://example.ch/favicon.ico",
                ),
            ),
        )

        // Host-only www. URL keeps non-empty site name; IPv6 host keeps brackets; hostless or non-http URLs are rejected.
        assertEquals("www.", webHostName("https://www./path"))
        assertEquals("[2001:db8::1]", webHostName("https://[2001:db8::1]:8443/path"))
        assertNull(websitePreviewFromCard("https:///", card(name = "Broken", site = null)))
        assertNull(websitePreviewFromCard("https:///", card(name = "Broken", site = "Example")))
        assertNull(websitePreviewFromCard("javascript:alert(1)", card(name = "Broken", site = "Example")))
        assertFalse(sameWebLink("https:///", "http://"))
        assertFalse(sameWebLink("example.com", "https://example.com"))
        assertNull(
            websitePreviewTarget(
                PlacePageState(
                    place =
                        PlaceRef(
                            uri = "https://www.openstreetmap.org/node/2",
                            name = "Broken",
                            point = GeoPoint(47.0, 8.0),
                            osm = OsmId(OsmType.Node, 2),
                            source = PlaceSource.Map,
                        ),
                    keptDetails = KeptDetails(mapOf("website" to "https:///"), fetchedAt = 1_000),
                ),
            ),
        )
    }

    @Test
    fun genericImageUrlAndSizeHeuristicsRejectLogosPixelsAndBanners() {
        assertTrue(isLikelyGenericImageUrl("https://example.com/assets/logo.png"))
        assertTrue(isLikelyGenericImageUrl("https://example.com/site-logo-dark.jpg"))
        assertTrue(isLikelyGenericImageUrl("https://example.com/favicon.ico"))
        assertTrue(isLikelyGenericImageUrl("https://example.com/mark.svg?v=2"))
        assertTrue(isLikelyGenericImageUrl("https://example.com/apple-touch-icon.png"))
        assertTrue(isLikelyGenericImageUrl("https://example.com/1x1.gif"))
        assertTrue(isLikelyGenericImageUrl("https://example.com/tracking/pixel.png"))

        assertFalse(isLikelyGenericImageUrl("https://www.schweizerhof-luzern.ch/bilder/seo/socialMediaFallbackImage.jpg"))
        assertFalse(isLikelyGenericImageUrl("https://osteria-bologna.example/photos/dining-room.jpg"))
        assertFalse(isLikelyGenericImageUrl("https://hotel-loggia.example/hero.webp"))
        assertFalse(isLikelyGenericImageUrl("https://logo-bistro.example/photos/21x120-terrace.jpg"))

        assertTrue(isGenericImageSize(1f, 1f))
        assertTrue(isGenericImageSize(64f, 64f))
        assertTrue(isGenericImageSize(99f, 400f))
        assertTrue(isGenericImageSize(800f, 60f))
        assertTrue(isGenericImageSize(100f, 500f))

        assertFalse(isGenericImageSize(1200f, 630f))
        assertFalse(isGenericImageSize(600f, 400f))
        assertFalse(isGenericImageSize(400f, 600f))
        assertFalse(isGenericImageSize(Float.NaN, 200f))
    }

    @Test
    fun httpPlaceDataResolveWebsiteUsesByUriFirstAndFallsBackToWebResolver() =
        runTest {
            val paths = mutableListOf<String>()
            val existingCardJson =
                """
                {
                  "id": "w1",
                  "uri": "https://www.schweizerhof-luzern.ch/",
                  "status": "ok",
                  "name": "Hotel Schweizerhof Luzern",
                  "site": "Hotel Schweizerhof Luzern",
                  "description": "Five-star hotel on Lake Lucerne.",
                  "image": "https://www.schweizerhof-luzern.ch/hero.jpg"
                }
                """.trimIndent()
            val cachedClient =
                HttpClient(
                    MockEngine { request ->
                        paths += request.url.encodedPath
                        respond(existingCardJson, HttpStatusCode.OK, json)
                    },
                )
            val cachedData = HttpPlaceData(cachedClient, { listOf("https://pinakes.example") }, { emptyList() })
            val hit = cachedData.resolveWebsite("https://www.schweizerhof-luzern.ch/")
            assertEquals(listOf("/v1/resources/by-uri"), paths)
            assertEquals("Hotel Schweizerhof Luzern", (hit as SourceAnswer.Answered).value?.site)

            // Unknown in by-uri (404): skips servers without "web" in resolves and calls POST /v1/resolve on the web-capable server.
            val asked = mutableListOf<Pair<String, String>>()
            val resolveClient =
                HttpClient(
                    MockEngine { request ->
                        asked += request.url.host to request.url.encodedPath
                        when {
                            request.url.encodedPath == "/v1/resources/by-uri" -> {
                                respond("", HttpStatusCode.NotFound, json)
                            }

                            request.url.host == "osm-only.example" -> {
                                respond(
                                    """{"error":"no resolver"}""",
                                    HttpStatusCode.BadRequest,
                                    json,
                                )
                            }

                            else -> {
                                respond(existingCardJson, HttpStatusCode.OK, json)
                            }
                        }
                    },
                )
            val resolves =
                mapOf(
                    "https://osm-only.example" to setOf("osm"),
                    "https://web.example" to setOf("osm", "web"),
                )
            val data =
                HttpPlaceData(
                    resolveClient,
                    { listOf("https://osm-only.example", "https://web.example") },
                    { emptyList() },
                    pinakesResolves = resolves::get,
                )
            val resolved = data.resolveWebsite("https://www.schweizerhof-luzern.ch/")
            assertEquals("Hotel Schweizerhof Luzern", (resolved as SourceAnswer.Answered).value?.site)
            assertEquals(
                listOf(
                    "osm-only.example" to "/v1/resources/by-uri",
                    "web.example" to "/v1/resolve",
                ),
                asked,
            )
        }

    @Test
    fun controllerResolvesWebsiteOnceWhenOnlineRespectsOfflineModeAndCachesSnapshot() =
        runTest {
            val resolvedSites = mutableListOf<String>()
            val siteUrl = "https://www.schweizerhof-luzern.ch/"
            val fakeData =
                object : PlaceData {
                    override suspend fun card(uris: List<String>) = SourceAnswer.Answered(null, "p")

                    override suspend fun cards(uris: List<String>) = SourceAnswer.Answered(emptyList<PlaceCardInfo>(), "p")

                    override suspend fun resolve(uri: String) =
                        SourceAnswer.Answered(
                            card(
                                uri = uri,
                                name = "Hotel Schweizerhof",
                                description = null,
                                image = null,
                                site = null,
                                facts = mapOf("website" to siteUrl),
                            ),
                            "p",
                        )

                    override suspend fun resolveWebsite(uri: String): SourceAnswer<PlaceCardInfo?> {
                        resolvedSites += uri
                        return SourceAnswer.Answered(card(uri = uri), "p")
                    }

                    override suspend fun placesIn(
                        bbox: GeoBox,
                        cursor: String?,
                    ) = SourceAnswer.Answered(MapPlacesPage(emptyList(), null), "p")

                    override suspend fun views(
                        uris: List<String>,
                        viewer: String?,
                    ) = SourceAnswer.Answered(emptyList<ResourceView>(), "n")

                    override suspend fun posts(
                        resourceId: String,
                        embeds: Boolean,
                        skip: Int,
                        limit: Int,
                    ) = SourceAnswer.Answered(emptyList<PlacePost>(), "n")

                    override suspend fun people(
                        ids: List<String>,
                        viewer: String?,
                    ) = SourceAnswer.Answered(emptyList<PlacePerson>(), "n")
                }
            var offline = true
            val snapshots = mutableMapOf<String, PlaceSnapshot>()
            val cache =
                object : PlaceCache {
                    override fun read(uri: String): PlaceSnapshot? = snapshots[uri]

                    override fun write(snapshot: PlaceSnapshot) {
                        snapshots[snapshot.uri] = snapshot
                    }
                }
            val place =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/999",
                    name = "Hotel Schweizerhof",
                    point = GeoPoint(47.0539, 8.3124),
                    osm = OsmId(OsmType.Node, 999),
                    source = PlaceSource.Map,
                )
            val controller =
                PlacePageController(
                    data = fakeData,
                    cache = cache,
                    scope = this,
                    clock = TestClock(10_000),
                    io = StandardTestDispatcher(testScheduler),
                    offlineMode = { offline },
                )
            controller.open(place)
            advanceUntilIdle()
            // Offline mode skips resolving without marking websitePreviewAskedFor.
            controller.loadWebsitePreview(siteUrl)
            advanceUntilIdle()
            assertEquals(emptyList(), resolvedSites)
            assertNull(controller.state.value!!.websitePreviewAskedFor)

            // Turning Offline mode off resolves once and caches the preview.
            offline = false
            controller.loadWebsitePreview(siteUrl)
            controller.loadWebsitePreview(siteUrl)
            advanceUntilIdle()
            assertEquals(listOf(siteUrl), resolvedSites)
            val preview = assertNotNull(controller.state.value?.websitePreview)
            assertEquals("Hotel Schweizerhof Luzern", preview.siteName)
            assertEquals(preview, snapshots[place.uri]?.websitePreview)

            // Reopening restores the cached website preview immediately.
            offline = true
            controller.close()
            controller.open(place)
            advanceUntilIdle()
            assertEquals(preview, controller.state.value?.websitePreview)
        }
}
