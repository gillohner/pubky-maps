package to.pubky.maps.map

import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.ServerLists
import to.pubky.maps.config.Service
import to.pubky.maps.fuel.FuelCountryMeta
import to.pubky.maps.fuel.FuelStation
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.place.ChargerConnectorAvailability
import to.pubky.maps.place.LiveChargerStatus
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.AlongRoutePlace
import to.pubky.maps.search.AlongRouteState
import to.pubky.maps.search.AlongRouteTile
import to.pubky.maps.search.GeoInput
import to.pubky.maps.search.PhotonPlace
import to.pubky.maps.search.PinakesPlace
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchRanking
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.search.coordinateResult
import to.pubky.maps.search.parseOverpassCategory
import to.pubky.maps.search.searchCategoryOf
import to.pubky.maps.search.withFacts
import to.pubky.maps.search.withoutTransientFacts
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
    private val photonOnly = photonCredits - ServerDefaults.openStreetMap
    private val tilesOnly = mapCredits - ServerDefaults.openStreetMap

    private val berlin = GeoPoint(52.5200, 13.4050)
    private val tokyo = GeoPoint(35.6762, 139.6503)
    private val saoPaulo = GeoPoint(-23.5505, -46.6333)
    private val london = GeoPoint(51.5072, -0.1276)
    private val nairobi = GeoPoint(-1.2864, 36.8172)
    private val bangkok = GeoPoint(13.7563, 100.5018)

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

    @Test
    fun aRecentPlaceIsCreditedByWhereItCameFrom() {
        // A recent search reopened is a row of its place alone (SearchController.selectRecent).
        val recentPhoton = SearchResult(PlaceRef("geo:-23.5505,-46.6333", "Avenida Paulista", saoPaulo, null, PlaceSource.Photon))
        val recentMapPlace = SearchResult(PlaceRef("geo:35.6762,139.6503", "交番", tokyo, null, PlaceSource.Map))

        assertEquals(photonCredits, searchCredits(servers, listing(listOf(recentPhoton))))
        assertEquals(listOf(ServerDefaults.openStreetMap), searchCredits(servers, listing(listOf(recentMapPlace))))
        assertEquals(emptyList(), searchCredits(servers, listing(listOf(coordinateResult(GeoInput.Point(tokyo))))))
    }

    @Test
    fun aPhotonRowGivenADownloadedRegionsKeptDetailsLaterCreditsTheMapToo() {
        // Search reads a downloaded region's kept tags for Photon's rows after merging (SearchController, AlongRouteSearch).
        val row = SearchRanking.merge(listOf(photon("Boots", 40, london)), emptyList()).single()
        assertFalse(row.fromMapData)
        val kept = mapOf(OsmId(OsmType.Node, 40) to mapOf("opening_hours" to "Mo-Sa 08:00-20:00", "wheelchair" to "yes"))

        val withKept = row.withFacts(keptFacts = kept)

        assertEquals("Mo-Sa 08:00-20:00", withKept.openingHours)
        assertTrue(withKept.fromMapData)
        val credits = searchCredits(servers, listing(listOf(withKept)))
        assertTrue(photonCredits.all { it in credits } && tilesOnly.all { it in credits }, "$credits")
    }

    @Test
    fun aPhotonRowGivenOnlyKeptOpeningHoursCreditsTheMap() {
        val row = SearchRanking.merge(listOf(photon("Goodlife Pharmacy", 41, nairobi)), emptyList()).single()

        val withKept = row.withFacts(keptHours = mapOf(OsmId(OsmType.Node, 41) to "Mo-Su 07:00-22:00"))

        assertEquals("Mo-Su 07:00-22:00", withKept.openingHours)
        assertTrue(withKept.fromMapData)
    }

    @Test
    fun keptDetailsTheRowDoesNotShowLeaveItToPhoton() {
        val hours = "Mo-Su 09:00-21:00"
        val row =
            SearchRanking
                .merge(listOf(photon("ร้านขายยา", 42, bangkok)), emptyList())
                .single()
                .let { it.copy(place = it.place.copy(facts = mapOf("opening_hours" to hours)), openingHours = hours) }
        val osm = OsmId(OsmType.Node, 42)

        // Details of another element, tags the row has already and hours it has already: nothing of the region is shown.
        val unchanged =
            row
                .withFacts(keptFacts = mapOf(OsmId(OsmType.Node, 43) to mapOf("wheelchair" to "yes")))
                .withFacts(keptFacts = mapOf(osm to mapOf("opening_hours" to hours)))
                .withFacts(keptHours = mapOf(osm to "24/7"))

        assertEquals(hours, unchanged.openingHours)
        assertFalse(unchanged.fromMapData)
        assertEquals(photonCredits, searchCredits(servers, listing(listOf(unchanged))))
    }

    @Test
    fun aFuelStationFromAPriceFeedCreditsItsCountrysFeed() {
        val row = SearchResult(place = madridStation.toPlaceRef(), fuelPrices = FuelStationPrices(madridStation, spainFeed()))

        assertEquals(
            listOf(AttributionLink("Ministerio para la Transición Ecológica", "https://geoportalgasolineras.es/")),
            searchCredits(servers, listing(listOf(row))),
        )
    }

    private fun spainFeed(
        name: String = "Ministerio para la Transición Ecológica",
        url: String = "https://geoportalgasolineras.es/",
    ) = FuelCountryMeta(
        country = "es",
        sourceName = name,
        sourceUrl = url,
        rhythmHours = 24,
        priceRhythmHours = 24,
        fetchedAt = 1_798_326_000L,
        file = "es.json.gz",
    )

    private val madridStation =
        FuelStation(id = "es-1", country = "es", lat = 40.4168, lon = -3.7038, brand = "Repsol", prices = emptyList())
    private val fuelServerCredits = servers[Service.FuelPrices].flatMap { it.attribution }

    private fun amsterdamCharger(
        name: String,
        url: String,
    ) = LiveChargerStatus(
        stationId = "NL-1",
        point = GeoPoint(52.3676, 4.9041),
        operator = "Vattenfall",
        connectors = listOf(ChargerConnectorAvailability(plugKey = "type2", label = "Type 2", total = 2, available = 1)),
        fetchedAtMs = 1_798_326_000_000L,
        sourceName = name,
        sourceUrl = url,
    )

    /** The default lists with a charger status server that names no credit, so the feed's own one counts. */
    private val serversWithoutChargerCredits =
        ServerLists(
            Service.entries.associateWith { servers[it] } +
                (Service.ChargerStatus to listOf(ServerEntry("Own charger feed", "https://chargers.example/feed.geojson"))),
        )

    @Test
    fun aFuelFeedWithNoNameOrAnAddressThatIsNoWebLinkGivesNoLinkButTheConfiguredCredits() {
        for (meta in listOf(spainFeed(url = "intent://scan/#Intent;scheme=zxing;end"), spainFeed(name = "  "))) {
            val row = SearchResult(place = madridStation.toPlaceRef(), fuelPrices = FuelStationPrices(madridStation, meta))

            val credits = searchCredits(servers, listing(listOf(row)))

            assertTrue(credits.none { it.url.startsWith("intent:") || it.label.isBlank() }, "$credits")
            assertEquals(fuelServerCredits, credits)
        }
    }

    @Test
    fun aChargerFeedWithNoNameOrAnAddressThatIsNoWebLinkGivesNoLink() {
        val good = amsterdamCharger("NDW Open Data", "https://opendata.ndw.nu")
        val rows =
            listOf(
                SearchResult(place = good.toStandalonePlaceRef(), chargerStatus = good),
                SearchResult(
                    place = good.toStandalonePlaceRef(),
                    chargerStatus = amsterdamCharger("Evil feed", "intent://open#Intent;end"),
                ),
                SearchResult(place = good.toStandalonePlaceRef(), chargerStatus = amsterdamCharger(" ", "https://blank.example")),
            )

        val credits = searchCredits(serversWithoutChargerCredits, listing(rows))

        assertEquals(listOf(AttributionLink("NDW Open Data", "https://opendata.ndw.nu", chipLabel = "NDW Open Data")), credits)
    }

    @Test
    fun feedCreditKeepsOnlyNamedWebLinks() {
        assertEquals(AttributionLink("goriva.si", "https://goriva.si/"), feedCredit(" goriva.si ", " https://goriva.si/ "))
        assertEquals(null, feedCredit("goriva.si", "content://com.example/feed"))
        assertEquals(null, feedCredit("goriva.si", "javascript:alert(1)"))
        assertEquals(null, feedCredit("", "https://goriva.si/"))
    }

    @Test
    fun aRecentFuelStationOrLiveChargerWithoutPricesOrStatusIsStillCredited() {
        // A recent search reopened is a row of its place alone (SearchController.selectRecent).
        val recentStation = SearchResult(place = madridStation.toPlaceRef())
        val recentCharger = SearchResult(place = amsterdamCharger("NDW Open Data", "https://opendata.ndw.nu").toStandalonePlaceRef())

        assertEquals(fuelServerCredits, searchCredits(servers, listing(listOf(recentStation))))
        assertEquals(servers.chargerStatusAttribution(), searchCredits(servers, listing(listOf(recentCharger))))
        assertTrue(servers.chargerStatusAttribution().isNotEmpty())
    }

    @Test
    fun aRecentPhotonPlaceStoredWithoutTransientFactsStillCreditsTheMapWhenReopened() {
        val row = SearchRanking.merge(listOf(photon("Boots", 40, london)), emptyList()).single()
        val kept = mapOf(OsmId(OsmType.Node, 40) to mapOf("opening_hours" to "Mo-Sa 08:00-20:00", "wheelchair" to "yes"))
        val picked = row.withFacts(keptFacts = kept)
        assertTrue(picked.fromMapData)

        val stored = picked.place.withoutTransientFacts()
        assertEquals(emptyMap(), stored.facts)
        val reopened = SearchResult(place = stored).withFacts(keptFacts = kept)
        assertTrue(reopened.fromMapData)
        val credits = searchCredits(servers, listing(listOf(reopened)))
        assertTrue(photonCredits.all { it in credits } && tilesOnly.all { it in credits }, "$credits")
    }

    @Test
    fun mapSearchCreditsKeepFuelFeedWhenSelectedEditingOrOutsideListed() {
        val esCredit = AttributionLink("Ministerio para la Transición Ecológica", "https://geoportalgasolineras.es/")
        val pricedInView =
            SearchResult(
                place = madridStation.toPlaceRef(),
                inView = true,
                fuelPrices = FuelStationPrices(madridStation, spainFeed()),
            )
        val elsewhereStation =
            FuelStation(id = "es-2", country = "es", lat = 41.3851, lon = 2.1734, brand = "Cepsa", prices = emptyList())
        val pricedElsewhere =
            SearchResult(
                place = elsewhereStation.toPlaceRef(),
                inView = false,
                fuelPrices = FuelStationPrices(elsewhereStation, spainFeed()),
            )
        val plainOsm =
            SearchResult(
                place = PlaceRef(OsmId(OsmType.Node, 99).url, "Plain station", berlin, OsmId(OsmType.Node, 99), PlaceSource.Map),
                inView = true,
            )

        assertEquals(emptyList(), mapSearchCredits(servers, SearchState(mode = SearchMode.Idle, results = listOf(pricedInView))))
        assertEquals(
            listOf(esCredit),
            mapSearchCredits(servers, SearchState(mode = SearchMode.Selected, results = listOf(pricedInView), selected = pricedInView)),
        )
        assertEquals(
            listOf(esCredit),
            mapSearchCredits(servers, SearchState(mode = SearchMode.Editing, results = listOf(pricedInView))),
        )
        // A non-fuel Selected state keeps Map data free of search credits as before.
        assertEquals(
            emptyList(),
            mapSearchCredits(servers, SearchState(mode = SearchMode.Selected, results = listOf(plainOsm), selected = plainOsm)),
        )
        // In Results with ThisArea active (only plainOsm listed), a priced pin still in results credits its feed.
        val resultsWithElsewhereFuel =
            SearchState(
                mode = SearchMode.Results,
                resultsQuery = "petrol station",
                resultsViewKnown = true,
                results = listOf(plainOsm, pricedElsewhere),
                photon = SourceState.Answered,
            )
        assertTrue(esCredit in mapSearchCredits(servers, resultsWithElsewhereFuel))
    }

    @Test
    fun alongRouteCreditsIncludeFuelFeedAndOsmWhileResultsShow() {
        val esCredit = AttributionLink("Ministerio para la Transición Ecológica", "https://geoportalgasolineras.es/")
        val priced =
            AlongRoutePlace(
                result =
                    SearchResult(
                        place = PlaceRef(OsmId(OsmType.Node, 88).url, "Repsol", berlin, OsmId(OsmType.Node, 88), PlaceSource.Map),
                        fuelPrices = FuelStationPrices(madridStation, spainFeed()),
                    ),
                detourMeters = 40.0,
                alongMeters = 500.0,
                detourSeconds = 60.0,
                fuelPrices = FuelStationPrices(madridStation, spainFeed()),
            )
        assertEquals(emptyList(), alongRouteCredits(servers, AlongRouteState(open = true)))
        assertEquals(
            listOf(ServerDefaults.openStreetMap, esCredit),
            alongRouteCredits(
                servers,
                AlongRouteState(
                    open = true,
                    query = "Fuel",
                    activeTile = AlongRouteTile.Fuel,
                    results = listOf(priced),
                ),
            ),
        )
    }
}
