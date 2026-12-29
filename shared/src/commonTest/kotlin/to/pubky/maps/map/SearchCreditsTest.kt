package to.pubky.maps.map

import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.search.PhotonPlace
import to.pubky.maps.search.PinakesPlace
import to.pubky.maps.search.SearchRanking
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.search.parseOverpassCategory
import to.pubky.maps.search.searchCategoryOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The credits under the results and in Map data name the sources of the rows that are listed. */
class SearchCreditsTest {
    private val servers = ServerDefaults.lists
    private val photonCredits = servers.searchAttribution()
    private val mapCredits = servers.mapAttribution()
    private val photonOnly = photonCredits - ServerDefaults.openStreetMap.let(::setOf)
    private val tilesOnly = mapCredits - ServerDefaults.openStreetMap.let(::setOf)

    private val berlin = GeoPoint(52.5200, 13.4050)
    private val tokyo = GeoPoint(35.6762, 139.6503)
    private val saoPaulo = GeoPoint(-23.5505, -46.6333)

    private fun downloaded(
        name: String,
        id: Long,
        point: GeoPoint,
    ) = OfflinePlace(
        name = name,
        osm = OsmId(OsmType.Node, id),
        key = "amenity",
        value = "pharmacy",
        category = "Pharmacy",
        point = point,
    )

    private fun photon(
        name: String,
        id: Long,
        point: GeoPoint,
        rank: Int = 0,
    ) = PhotonPlace(
        osm = OsmId(OsmType.Node, id),
        name = name,
        point = point,
        osmKey = "amenity",
        osmValue = "pharmacy",
        type = "house",
        street = null,
        houseNumber = null,
        postcode = null,
        city = null,
        state = null,
        country = null,
        rank = rank,
    )

    private fun listing(
        rows: List<SearchResult>,
        photonState: SourceState = SourceState.Answered,
        offlineState: SourceState = SourceState.Idle,
    ) = SearchState(results = rows, photon = photonState, offlineMaps = offlineState)

    @Test
    fun rowsFromADownloadedRegionListedWhilePhotonLoadsCreditTheMap() {
        val rows = SearchRanking.merge(emptyList(), emptyList(), listOf(downloaded("Löwen Apotheke", 1, berlin)))
        assertTrue(rows.single().fromMapData)

        val credits = searchCredits(servers, listing(rows, photonState = SourceState.Loading, offlineState = SourceState.Answered))

        assertEquals(mapCredits, credits)
        assertTrue(photonOnly.none { it in credits }, "Photon has listed nothing yet: $credits")
    }

    @Test
    fun photonAndDownloadedRowsTogetherCreditBoth() {
        val rows =
            SearchRanking.merge(
                listOf(photon("サンドラッグ", 10, tokyo)),
                emptyList(),
                listOf(downloaded("マツモトキヨシ", 11, tokyo)),
            )

        val credits = searchCredits(servers, listing(rows, offlineState = SourceState.Answered))

        assertTrue(photonCredits.all { it in credits }, "$credits")
        assertTrue(tilesOnly.all { it in credits }, "$credits")
        assertEquals(credits.distinct(), credits)
    }

    @Test
    fun photonRowsAloneCreditOnlyTheSearchServer() {
        val rows = SearchRanking.merge(listOf(photon("Drogaria São Paulo", 20, saoPaulo)), emptyList())

        assertEquals(photonCredits, searchCredits(servers, listing(rows, offlineState = SourceState.Answered)))
    }

    @Test
    fun overpassRowsCreditOpenStreetMapNotTheSearchServerOrTheMapTiles() {
        val pharmacy = assertNotNull(searchCategoryOf("pharmacy"))
        val body =
            listOf(
                "node\t101\t52.5205\t13.4060\tLöwen Apotheke\t\t\tTorstraße\t99\t10119\tBerlin\tMo-Fr 08:00-19:00\tpharmacy",
                "probe\t\t\t\t42\t\t\t\t\t\t\t\t",
                "end\t\t\t\t\t\t\t\t\t\t\t\t",
            ).joinToString("\n")
        val fromOverpass = assertNotNull(parseOverpassCategory(body, pharmacy, berlin)).places
        assertTrue(fromOverpass.single().fromOverpass)
        val rows = SearchRanking.merge(emptyList(), emptyList(), fromOverpass)
        assertFalse(rows.single().fromMapData)

        // Photon answered, but none of its places is listed.
        val credits = searchCredits(servers, listing(rows))

        assertEquals(listOf(ServerDefaults.openStreetMap), credits)
    }

    @Test
    fun anElementBothOverpassAndADownloadedRegionHoldCreditsTheMap() {
        val point = GeoPoint(52.5205, 13.4060)
        val rows =
            SearchRanking.merge(
                emptyList(),
                emptyList(),
                listOf(downloaded("Löwen Apotheke", 101, point).copy(fromOverpass = true), downloaded("Löwen Apotheke", 101, point)),
            )

        assertTrue(rows.single().fromMapData)
        assertEquals(mapCredits, searchCredits(servers, listing(rows)))
    }

    @Test
    fun aPhotonRowWithDetailsFromADownloadedRegionCreditsBoth() {
        val rows =
            SearchRanking.merge(
                listOf(photon("Löwen Apotheke", 101, berlin)),
                emptyList(),
                listOf(downloaded("Löwen Apotheke", 101, berlin).copy(openingHours = "Mo-Fr 08:00-19:00")),
            )

        val row = rows.single()
        assertEquals("Mo-Fr 08:00-19:00", row.openingHours)
        assertTrue(row.fromMapData)
        val credits = searchCredits(servers, listing(rows))
        assertTrue(photonCredits.all { it in credits } && tilesOnly.all { it in credits }, "$credits")
    }

    @Test
    fun pinakesRowsCreditOpenStreetMapForTheirElementOnly() {
        val card =
            PinakesPlace(
                uri = OsmId(OsmType.Node, 30).url,
                name = "Pharmacy people bookmarked",
                point = berlin,
                type = null,
                osm = OsmId(OsmType.Node, 30),
                collections = 2,
                rank = 0,
            )
        val webPage = card.copy(uri = "https://example.org/a-page", osm = null, rank = 1)

        assertEquals(listOf(ServerDefaults.openStreetMap), searchCredits(servers, listing(SearchRanking.merge(emptyList(), listOf(card)))))
        assertEquals(emptyList(), searchCredits(servers, listing(SearchRanking.merge(emptyList(), listOf(webPage)))))
    }

    @Test
    fun theMapsMarksOfAKindCreditTheMap() {
        val marked =
            assertNotNull(
                categoryPinResult(420L, mapOf("name" to "Apotheke am Platz", "amenity" to "pharmacy"), berlin.lat, berlin.lon),
            )
        assertTrue(marked.fromMapData)

        val credits = searchCredits(servers, SearchState(marked = listOf(marked), photon = SourceState.Answered))

        assertEquals(mapCredits, credits)
    }

    @Test
    fun withNoRowYetTheSearchServerIsNamedUnlessOnlyTheDownloadedMapsAnswered() {
        assertEquals(photonCredits, searchCredits(servers, listing(emptyList(), SourceState.Loading, SourceState.Answered)))
        assertEquals(mapCredits, searchCredits(servers, listing(emptyList(), SourceState.Unreachable, SourceState.Answered)))
    }
}
