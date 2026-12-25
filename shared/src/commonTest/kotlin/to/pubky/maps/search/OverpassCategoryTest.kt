package to.pubky.maps.search

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.OverpassCellAnswer
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

class OverpassCategoryTest {
    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    private val defaultServers =
        listOf(
            "https://ovp.dresel.systems/api/interpreter",
            "https://overpass-api.de/api/interpreter",
            "https://overpass.private.coffee/api/interpreter",
        )

    @Test
    fun europeOnlyServerMovesBehindGlobalServersOutsideEurope() {
        val berlinBox = overpassCategoryBox(SearchArea(GeoPoint(52.52, 13.405), zoom = 14.0, halfDiagonalMeters = 1_500.0))
        assertEquals(defaultServers, serversForBox(defaultServers, berlinBox))

        val nonEuropeanCentres =
            listOf(
                GeoPoint(40.7128, -74.0060),
                GeoPoint(35.6762, 139.6503),
                GeoPoint(-23.5505, -46.6333),
                GeoPoint(-33.8688, 151.2093),
            )
        for (centre in nonEuropeanCentres) {
            val box = overpassCategoryBox(SearchArea(centre, zoom = 14.0, halfDiagonalMeters = 1_500.0))
            val ordered = serversForBox(defaultServers, box)
            assertEquals("https://ovp.dresel.systems/api/interpreter", ordered.last(), centre.toString())
            assertEquals("https://overpass-api.de/api/interpreter", ordered.first(), centre.toString())
        }
    }

    @Test
    fun queryFiltersNameOnlyForNamedCategoriesAndAllowsUnnamedForUtilityKinds() {
        val berlin = GeoPoint(52.52, 13.405)
        val box = GeoBox(13.38, 52.50, 13.43, 52.54)
        val pharmacy = assertNotNull(searchCategoryOf("pharmacy"))
        val pharmacyQuery = overpassCategoryQuery(pharmacy, box, berlin)
        assertTrue("""nwr["amenity"="pharmacy"][name](around:300,52.52,13.405);out center qt 200;""" in pharmacyQuery, pharmacyQuery)
        assertTrue("""nwr["amenity"="pharmacy"][name](around:1000,52.52,13.405);out center qt 200;""" in pharmacyQuery, pharmacyQuery)
        assertTrue("""nwr["amenity"="pharmacy"][name];out center qt 200;""" in pharmacyQuery, pharmacyQuery)

        val bars = assertNotNull(searchCategoryOf("bars"))
        val barsQuery = overpassCategoryQuery(bars, box, berlin)
        assertTrue("""nwr["amenity"="bar"][name](around:300,52.52,13.405);out center qt 200;""" in barsQuery, barsQuery)
        assertTrue("""nwr["amenity"="pub"][name](around:300,52.52,13.405);out center qt 200;""" in barsQuery, barsQuery)
        assertTrue("""nwr["amenity"="pub"][name](around:1000,52.52,13.405);out center qt 200;""" in barsQuery, barsQuery)

        val atm = assertNotNull(searchCategoryOf("ATM"))
        val atmQuery = overpassCategoryQuery(atm, box, berlin)
        assertTrue("""nwr["amenity"="atm"](around:300,52.52,13.405);out center qt 200;""" in atmQuery, atmQuery)
        assertTrue("[name]" !in atmQuery, atmQuery)
    }

    @Test
    fun parsesPharmaciesAndUnnamedAtmsWithBrandAddressAndHours() {
        val berlin = GeoPoint(52.5200, 13.4050)
        val pharmacy = assertNotNull(searchCategoryOf("pharmacy"))
        val pharmacyBody =
            listOf(
                "node\t101\t52.5205\t13.4060\tLöwen Apotheke\t\t\tTorstraße\t99\t10119\tBerlin\tMo-Fr 08:00-19:00\tpharmacy",
                "probe\t\t\t\t42\t\t\t\t\t\t\t\t",
                "end\t\t\t\t\t\t\t\t\t\t\t\t",
            ).joinToString("\n")
        val pharmacyAnswer = assertNotNull(parseOverpassCategory(pharmacyBody, pharmacy, berlin))
        assertTrue(pharmacyAnswer.mapped)
        val p = pharmacyAnswer.places.single()
        assertEquals("Löwen Apotheke", p.name)
        assertEquals(OsmId(OsmType.Node, 101), p.osm)
        assertEquals("Torstraße 99, 10119 Berlin", p.address)
        assertEquals("Mo-Fr 08:00-19:00", p.openingHours)
        assertEquals("Pharmacy", p.category)

        val tokyo = GeoPoint(35.6762, 139.6503)
        val atm = assertNotNull(searchCategoryOf("ATM"))
        val atmBody =
            listOf(
                "node\t201\t35.6765\t139.6505\t\tSeven Bank\t\t\t\t\t\t\tatm",
                "node\t202\t35.6766\t139.6506\t\t\t\t\t\t\t\t24/7\tatm",
                "probe\t\t\t\t12\t\t\t\t\t\t\t\t",
                "end\t\t\t\t\t\t\t\t\t\t\t\t",
            ).joinToString("\n")
        val atmAnswer = assertNotNull(parseOverpassCategory(atmBody, atm, tokyo))
        assertEquals(listOf("Seven Bank", "ATM"), atmAnswer.places.map { it.name })
        assertEquals("24/7", atmAnswer.places[1].openingHours)

        // Incomplete response (truncated before "end") is rejected.
        assertNull(parseOverpassCategory("node\t101\t52.5205\t13.4060\tX\t\t\t\t\t\t\t\tpharmacy", pharmacy, berlin))
        // Empty response in an unmapped Europe area lets fetchOverpassCell hand over to the next server.
        val unmapped =
            assertNotNull(
                parseOverpassCategory("probe\t\t\t\t0\t\t\t\t\t\t\t\t\nend\t\t\t\t\t\t\t\t\t\t\t\t", pharmacy, berlin),
            )
        assertEquals(OverpassCellAnswer(emptyList(), mapped = false), unmapped)

        // Secondary preset tag (shop=chemist on "chemist" = [amenity=pharmacy, shop=chemist]) keeps its matched key/value.
        val chemist = assertNotNull(searchCategoryOf("chemist", listOf("en-GB", "en")))
        val chemistBody =
            listOf(
                "node\t301\t51.5080\t-0.1280\tBoots\t\t\t\t\t\t\t\t\tchemist",
                "probe\t\t\t\t10\t\t\t\t\t\t\t\t\t",
                "end\t\t\t\t\t\t\t\t\t\t\t\t\t",
            ).joinToString("\n")
        val chemistParsed = assertNotNull(parseOverpassCategory(chemistBody, chemist, GeoPoint(51.5072, -0.1276)))
        val boots = chemistParsed.places.single()
        assertEquals("shop", boots.key)
        assertEquals("chemist", boots.value)
    }

    @Test
    fun deduplicatesRepeatedElementsSortsNearestFirstAndCapsAt200() {
        val paris = GeoPoint(48.8566, 2.3522)
        val restaurant = assertNotNull(searchCategoryOf("restaurant"))
        val rows = ArrayList<String>()
        // Put 210 far rows first (1.5 km .. 3 km away), then duplicate IDs, then 2 close rows last.
        for (i in 1..210) {
            val lat = paris.lat + 0.015 + i * 0.0001
            rows += "node\t$i\t$lat\t${paris.lon}\tFar $i\t\t\t\t\t\t\t\trestaurant"
        }
        rows += "node\t900\t${paris.lat + 0.0040}\t${paris.lon}\tMid Bistro\t\t\t\t\t\t\t\trestaurant"
        rows += "node\t901\t${paris.lat + 0.0005}\t${paris.lon}\tNearest Café\t\t\t\t\t\t\t\trestaurant"
        // Repeated element across rings must not duplicate or overtake nearer ones.
        rows += "node\t901\t${paris.lat + 0.0005}\t${paris.lon}\tNearest Café\t\t\t\t\t\t\t\trestaurant"
        rows += "node\t1\t${paris.lat + 0.0151}\t${paris.lon}\tFar 1\t\t\t\t\t\t\t\trestaurant"
        rows += "probe\t\t\t\t50\t\t\t\t\t\t\t\t"
        rows += "end\t\t\t\t\t\t\t\t\t\t\t\t"

        val parsed = assertNotNull(parseOverpassCategory(rows.joinToString("\n"), restaurant, paris))
        assertEquals(OverpassCategorySearch.MAX_PLACES, parsed.places.size)
        assertEquals("Nearest Café", parsed.places[0].name)
        assertEquals("Mid Bistro", parsed.places[1].name)
        assertEquals("Far 1", parsed.places[2].name)
        assertEquals(1, parsed.places.count { it.osm == OsmId(OsmType.Node, 901) })
        assertEquals(1, parsed.places.count { it.osm == OsmId(OsmType.Node, 1) })
    }

    @Test
    fun searchCachesResultsPerBoxAndTagsForFiveMinutes() =
        runTest {
            var hits = 0
            val body =
                "node\t555\t35.6765\t139.6505\tテスト薬局\t\t\t\t\t\t\t\tpharmacy\n" +
                    "probe\t\t\t\t80\t\t\t\t\t\t\t\t\n" +
                    "end\t\t\t\t\t\t\t\t\t\t\t\t"
            val engine =
                MockEngine {
                    hits++
                    respond(
                        content = body,
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, "text/csv; charset=utf-8"),
                    )
                }
            val now = Instant.fromEpochSeconds(1_700_000_000)
            val clock =
                object : Clock {
                    override fun now(): Instant = now
                }
            val search = OverpassCategorySearch(HttpClient(engine), ServerFallback(clock), { defaultServers }, clock)
            val tokyo = SearchArea(GeoPoint(35.6762, 139.6503), zoom = 14.0, halfDiagonalMeters = 1_500.0)
            val pharmacy = assertNotNull(searchCategoryOf("pharmacy"))

            val first = assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(search.search(pharmacy, tokyo))
            val second = assertIs<SourceAnswer.Answered<List<to.pubky.maps.offline.OfflinePlace>>>(search.search(pharmacy, tokyo))
            assertEquals(1, hits)
            assertEquals(first.value, second.value)
            assertEquals("テスト薬局", first.value.single().name)
        }
}
