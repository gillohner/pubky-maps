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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

class OverpassCategoryTest {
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
        assertTrue("""nwr["amenity"="pharmacy"][name];""" in pharmacyQuery, pharmacyQuery)

        val atm = assertNotNull(searchCategoryOf("ATM"))
        val atmQuery = overpassCategoryQuery(atm, box, berlin)
        assertTrue("""nwr["amenity"="atm"];""" in atmQuery, atmQuery)
        assertTrue("[name]" !in atmQuery, atmQuery)
    }

    @Test
    fun parsesPharmaciesAndUnnamedAtmsWithBrandAddressAndHours() {
        val pharmacy = assertNotNull(searchCategoryOf("pharmacy"))
        val pharmacyBody =
            listOf(
                "node\t101\t52.5205\t13.4060\tLöwen Apotheke\t\t\tTorstraße\t99\t10119\tBerlin\tMo-Fr 08:00-19:00\tpharmacy",
                "probe\t\t\t\t42\t\t\t\t\t\t\t\t",
                "end\t\t\t\t\t\t\t\t\t\t\t\t",
            ).joinToString("\n")
        val pharmacyAnswer = assertNotNull(parseOverpassCategory(pharmacyBody, pharmacy))
        assertTrue(pharmacyAnswer.mapped)
        val p = pharmacyAnswer.places.single()
        assertEquals("Löwen Apotheke", p.name)
        assertEquals(OsmId(OsmType.Node, 101), p.osm)
        assertEquals("Torstraße 99, 10119 Berlin", p.address)
        assertEquals("Mo-Fr 08:00-19:00", p.openingHours)
        assertEquals("Pharmacy", p.category)

        val atm = assertNotNull(searchCategoryOf("ATM"))
        val atmBody =
            listOf(
                "node\t201\t35.6765\t139.6505\t\tSeven Bank\t\t\t\t\t\t\tatm",
                "node\t202\t35.6766\t139.6506\t\t\t\t\t\t\t\t24/7\tatm",
                "probe\t\t\t\t12\t\t\t\t\t\t\t\t",
                "end\t\t\t\t\t\t\t\t\t\t\t\t",
            ).joinToString("\n")
        val atmAnswer = assertNotNull(parseOverpassCategory(atmBody, atm))
        assertEquals(listOf("Seven Bank", "ATM"), atmAnswer.places.map { it.name })
        assertEquals("24/7", atmAnswer.places[1].openingHours)

        // Incomplete response (truncated before "end") is rejected.
        assertNull(parseOverpassCategory("node\t101\t52.5205\t13.4060\tX\t\t\t\t\t\t\t\tpharmacy", pharmacy))
        // Empty response in an unmapped Europe area lets fetchOverpassCell hand over to the next server.
        val unmapped = assertNotNull(parseOverpassCategory("probe\t\t\t\t0\t\t\t\t\t\t\t\t\nend\t\t\t\t\t\t\t\t\t\t\t\t", pharmacy))
        assertEquals(OverpassCellAnswer(emptyList(), mapped = false), unmapped)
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
