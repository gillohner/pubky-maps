package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.toPlaceRef
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.net.OfflineModeGate
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.write.Kept
import to.pubky.maps.write.SavedEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MangroveReviewsTest {
    @Test
    fun parsesRecordedFixtureFromApi() {
        val json = PlaceFixtures.read("mangrove-reviews-tremonte.json")
        val reviews = parseMangroveReviews(json, OsmId(OsmType.Node, 1924110438))
        assertEquals(1, reviews.size)
        val review = reviews.single()
        assertEquals("mokeol", review.author)
        assertEquals(80, review.rating)
        assertEquals("Gute Sandwiches", review.opinion)
        assertEquals(1_797_968_920_000L, review.writtenAtMillis)
        assertEquals("CC-BY-4.0", review.license)
        assertEquals("geo:47.369829,8.5207027?q=Famiglia%20Tremonte&u=30", review.subject)
    }

    @Test
    fun filtersDeletedAbuseEmptyAndMismatchedOsmReviewsAndSortsNewestFirst() {
        val json =
            """
            {
              "reviews": [
                {
                  "signature": "sig-old",
                  "payload": {
                    "iat": 1700000000,
                    "sub": "geo:47.37,8.54?q=Cafe&u=30",
                    "rating": 60,
                    "opinion": "Good coffee",
                    "metadata": { "given_name": "Ada", "family_name": "Lovelace", "license": "CC-BY-SA-4.0", "osm_id": "node/100/2" },
                    "images": [
                      { "src": "https://files.mangrove.reviews/pic.jpg", "label": "Espresso" },
                      { "src": "http://insecure.example/pic.jpg", "label": "Dropped" }
                    ]
                  }
                },
                {
                  "signature": "sig-new",
                  "payload": {
                    "iat": 1750000000,
                    "sub": "geo:47.37,8.54?q=Cafe&u=30",
                    "rating": 100,
                    "action": "edit",
                    "metadata": { "preferred_username": "bob", "is_affiliated": true }
                  }
                },
                {
                  "signature": "sig-del",
                  "payload": { "iat": 1760000000, "sub": "urn:maresi:x", "action": "delete" }
                },
                {
                  "signature": "sig-abuse",
                  "payload": { "iat": 1760000000, "sub": "urn:maresi:x", "rating": 1, "opinion": "Spam", "action": "report_abuse" }
                },
                {
                  "signature": "sig-other-osm",
                  "payload": {
                    "iat": 1760000000,
                    "sub": "geo:47.37,8.54?q=Cafe&u=30",
                    "rating": 20,
                    "metadata": { "osm_id": "node/999" }
                  }
                },
                {
                  "signature": "sig-empty",
                  "payload": { "iat": 1760000000, "sub": "geo:47.37,8.54?q=Cafe&u=30", "opinion": "   " }
                }
              ]
            }
            """.trimIndent()
        val parsed = parseMangroveReviews(json, OsmId(OsmType.Node, 100))
        assertEquals(listOf("sig-new", "sig-old"), parsed.map { it.signature })
        assertEquals("bob", parsed[0].author)
        assertTrue(parsed[0].affiliated)
        assertEquals("Ada Lovelace", parsed[1].author)
        assertEquals("CC-BY-SA-4.0", parsed[1].license)
        assertEquals(listOf(MangroveReviewImage("https://files.mangrove.reviews/pic.jpg", "Espresso")), parsed[1].images)
    }

    @Test
    fun skipsMalformedReviewElementsWithoutFailingOtherReviews() {
        val json =
            """
            {
              "reviews": [
                {
                  "signature": "sig-quoted-rating",
                  "payload": {
                    "iat": 1700000000,
                    "sub": "geo:47.37,8.54?q=Cafe&u=30",
                    "rating": "80"
                  }
                },
                {
                  "signature": "sig-bad-rating",
                  "payload": {
                    "iat": 1700000000,
                    "sub": "geo:47.37,8.54?q=Cafe&u=30",
                    "rating": "bad"
                  }
                },
                {
                  "signature": "sig-quoted-iat",
                  "payload": {
                    "iat": "1700000000",
                    "sub": "geo:47.37,8.54?q=Cafe&u=30",
                    "rating": 75
                  }
                },
                {
                  "signature": "sig-missing-payload"
                },
                {
                  "signature": "sig-good",
                  "payload": {
                    "iat": 1750000000,
                    "sub": "geo:47.37,8.54?q=Cafe&u=30",
                    "rating": 75,
                    "opinion": "Still parsed"
                  }
                }
              ]
            }
            """.trimIndent()
        val parsed = parseMangroveReviews(json)
        assertEquals(listOf("sig-good"), parsed.map { it.signature })
        assertEquals(75, parsed.single().rating)
        assertEquals("Still parsed", parsed.single().opinion)
    }

    @Test
    fun mangroveSubjectForBuildsGeoWithNameAndSkipsCoordinatesAndUnnamedOsm() {
        val tremonte =
            PlaceRef(
                uri = "https://www.openstreetmap.org/node/1924110438",
                name = "Famiglia Tremonte",
                point = GeoPoint(47.369829, 8.5207027),
                osm = OsmId(OsmType.Node, 1924110438),
                source = PlaceSource.Map,
            )
        assertEquals("geo:47.36983,8.5207?q=Famiglia%20Tremonte&u=50", mangroveSubjectFor(tremonte, null))

        val coords = tremonte.copy(source = PlaceSource.Coordinates, osm = null)
        assertNull(mangroveSubjectFor(coords, null))

        val viewOnly = tremonte.copy(pointIsView = true)
        assertNull(mangroveSubjectFor(viewOnly, null))

        val unnamedOsm = tremonte.copy(name = null)
        assertNull(mangroveSubjectFor(unnamedOsm, null))

        val osmBookmarkWithCard =
            PlaceRef(
                uri = "https://www.openstreetmap.org/node/1924110438",
                name = null,
                point = null,
                osm = OsmId(OsmType.Node, 1924110438),
                source = PlaceSource.LinkText,
            )
        val card =
            PlaceCardInfo(
                id = "card-tremonte",
                uri = osmBookmarkWithCard.uri,
                name = "Famiglia Tremonte",
                type = "CafeOrCoffeeShop",
                category = "amenity/cafe",
                address = null,
                lat = 47.369829,
                lon = 8.5207027,
                description = null,
                image = null,
                credits = emptyList(),
                attribution = null,
                alsoOn = emptyList(),
                refs = emptyList(),
                collections = 0,
                facts = emptyMap(),
            )
        assertEquals("geo:47.36983,8.5207?q=Famiglia%20Tremonte&u=50", mangroveSubjectFor(osmBookmarkWithCard, card))

        val webView =
            PlaceRef(
                uri = "https://www.openstreetmap.org/#map=16/47.37/8.52",
                name = null,
                point = GeoPoint(47.37, 8.52),
                osm = null,
                source = PlaceSource.LinkText,
                pointIsView = true,
            )
        assertNull(mangroveSubjectFor(webView, null))

        val shortLink =
            PlaceRef(
                uri = "https://maps.app.goo.gl/abc",
                name = null,
                point = null,
                osm = null,
                source = PlaceSource.LinkText,
                shortLinkUnfollowed = true,
            )
        assertNull(mangroveSubjectFor(shortLink, null))

        val webPlace =
            PlaceRef(
                uri = "https://example.org/cafe",
                name = null,
                point = null,
                osm = null,
                source = PlaceSource.Pinakes,
            )
        assertNull(mangroveSubjectFor(webPlace, null))

        val webPlaceCard =
            PlaceCardInfo(
                id = "card-web",
                uri = "https://example.org/cafe",
                name = "Example Café",
                type = "CafeOrCoffeeShop",
                category = "amenity/cafe",
                address = null,
                lat = null,
                lon = null,
                description = null,
                image = null,
                credits = emptyList(),
                attribution = null,
                alsoOn = emptyList(),
                refs = emptyList(),
                collections = 0,
                facts = emptyMap(),
            )
        assertEquals("https://example.org/cafe", mangroveSubjectFor(webPlace, webPlaceCard))

        val foragingCell = ForagingFindCell(4738, 854).toPlaceRef()
        assertNull(mangroveSubjectFor(foragingCell, null))

        val labelledGeoLink =
            PlaceRef(
                uri = "geo:47.3,8.5?q=47.3,8.5(Home)",
                name = "Home",
                point = GeoPoint(47.3, 8.5),
                osm = null,
                source = PlaceSource.LinkText,
            )
        assertNull(mangroveSubjectFor(labelledGeoLink, null))

        val bookmarkedGeoLink =
            SavedEntry(
                place = "geo:47.3,8.5?q=47.3,8.5(Home)",
                kept = Kept.Private,
                name = "Home",
                point = GeoPoint(47.3, 8.5),
            ).toPlaceRef()
        assertNull(mangroveSubjectFor(bookmarkedGeoLink, null))

        val photonAddress =
            PlaceRef(
                uri = "geo:47.376,8.539",
                name = "Bahnhofstrasse 1",
                point = GeoPoint(47.376, 8.539),
                osm = null,
                source = PlaceSource.Photon,
            )
        assertEquals("geo:47.376,8.539?q=Bahnhofstrasse%201&u=50", mangroveSubjectFor(photonAddress, null))

        val overtureWithUri =
            PlaceRef(
                uri = "https://baeckerei-muster.ch",
                name = "Bäckerei Muster",
                point = GeoPoint(47.37, 8.54),
                osm = null,
                source = PlaceSource.Overture,
                overtureId = "ov-1",
                hasPubkyUri = true,
            )
        assertEquals("geo:47.37,8.54?q=B%C3%A4ckerei%20Muster&u=50", mangroveSubjectFor(overtureWithUri, null))

        val overtureWithoutUri =
            PlaceRef(
                uri = "overture:ov-2",
                name = "Institute A",
                point = GeoPoint(47.37, 8.54),
                osm = null,
                source = PlaceSource.Overture,
                overtureId = "ov-2",
                hasPubkyUri = false,
            )
        assertNull(mangroveSubjectFor(overtureWithoutUri, null))
        assertNull(mangroveSubjectFor(overtureWithoutUri, card))
    }

    @Test
    fun httpMangroveFallsBackAcrossServersAndRespectsOfflineMode() =
        runTest {
            val asked = mutableListOf<String>()
            val client =
                HttpClient(
                    MockEngine { request ->
                        asked += request.url.toString()
                        when (request.url.host) {
                            "down.example" -> {
                                respondError(HttpStatusCode.ServiceUnavailable)
                            }

                            else -> {
                                respond(
                                    PlaceFixtures.read("mangrove-reviews-tremonte.json"),
                                    HttpStatusCode.OK,
                                    headersOf(HttpHeaders.ContentType, "application/json"),
                                )
                            }
                        }
                    },
                ) {
                    install(OfflineModeGate)
                }
            val source = HttpMangrove(client) { listOf("https://down.example", ServerDefaults.MANGROVE_DEFAULT_URL) }
            val subject = "geo:47.36983,8.5207?q=Famiglia%20Tremonte&u=50"
            val answer = source.reviews(subject, OsmId(OsmType.Node, 1924110438))
            assertTrue(answer is SourceAnswer.Answered)
            assertEquals(1, answer.value.size)
            assertEquals(2, asked.size)
            assertTrue(asked[1].startsWith("https://api.mangrove.reviews/reviews?"))

            OfflineMode.set(true)
            try {
                assertEquals(SourceAnswer.Unreachable, source.reviews(subject, null))
            } finally {
                OfflineMode.set(false)
            }
        }

    @Test
    fun formatsRatingsWebUrlsAndCredits() {
        assertEquals("4.2", formatMangroveRating(80))
        assertEquals("4.0", formatMangroveRating(75))
        assertEquals("3.0", formatMangroveRating(50))
        assertEquals("2.0", formatMangroveRating(25))
        assertEquals("5.0", formatMangroveRating(100))
        assertEquals("1.0", formatMangroveRating(0))
        assertEquals(
            "https://mangrove.reviews/list?sub=geo%3A47.37%2C8.52%3Fq%3DFamiglia%2520Tremonte%26u%3D30",
            mangroveSubjectWebUrl("geo:47.37,8.52?q=Famiglia%20Tremonte&u=30"),
        )
        assertEquals(ServerDefaults.CC_BY_4_URL, mangroveLicenseUrl("CC-BY-4.0"))
        assertEquals(ServerDefaults.CC_BY_SA_4_URL, mangroveLicenseUrl("CC-BY-SA-4.0"))
        assertEquals(
            listOf(
                "Mangrove, CC BY 4.0" to ServerDefaults.CC_BY_4_URL,
                "Mangrove, CC BY-SA 4.0" to ServerDefaults.CC_BY_SA_4_URL,
            ),
            mangroveCreditEntries(
                listOf(
                    MangroveReview("1", "geo:1,2", rating = 80, writtenAtMillis = 1000L, license = "CC-BY-4.0"),
                    MangroveReview("2", "geo:1,2", rating = 90, writtenAtMillis = 2000L, license = "CC-BY-SA-4.0"),
                    MangroveReview("3", "geo:1,2", rating = 70, writtenAtMillis = 3000L, license = "CC-BY-4.0"),
                ),
            ),
        )
    }

    @Test
    fun autoLoadOnlyAppliesToFilesMangroveReviewsHost() {
        assertTrue(isAutoLoadedMangrovePhotoUrl("https://files.mangrove.reviews/hash.jpg"))
        assertTrue(isAutoLoadedMangrovePhotoUrl("HTTPS://FILES.MANGROVE.REVIEWS/hash.jpg#view"))
        assertFalse(isAutoLoadedMangrovePhotoUrl("https://files.mangrove.reviews:8443/hash.jpg"))
        assertFalse(isAutoLoadedMangrovePhotoUrl("http://files.mangrove.reviews/hash.jpg"))
        assertFalse(isAutoLoadedMangrovePhotoUrl("https://tracker.example/photo.jpg"))
        assertFalse(isAutoLoadedMangrovePhotoUrl("https://user:pass@files.mangrove.reviews/hash.jpg"))
        assertEquals("files.mangrove.reviews", mangrovePhotoHost("https://files.mangrove.reviews/hash.jpg"))
        assertEquals("tracker.example", mangrovePhotoHost("https://tracker.example:8443/photo.jpg"))
        assertEquals("sub_host.example", mangrovePhotoHost("https://sub_host.example/photo.jpg"))
    }
}
