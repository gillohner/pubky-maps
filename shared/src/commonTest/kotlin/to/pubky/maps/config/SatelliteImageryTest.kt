package to.pubky.maps.config

import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SatelliteImageryTest {
    private val defaultList = ServerDefaults.lists[Service.Satellite]
    private val sentinel2 = defaultList.last()

    private val lucerne = GeoPoint(47.0502, 8.3093)
    private val zurich = GeoPoint(47.3769, 8.5417)
    private val geneva = GeoPoint(46.2044, 6.1432)
    private val lausanne = GeoPoint(46.5197, 6.6323)
    private val bern = GeoPoint(46.9480, 7.4474)
    private val basel = GeoPoint(47.5596, 7.5886)
    private val konstanz = GeoPoint(47.6600, 9.1760)
    private val stGallen = GeoPoint(47.4245, 9.3767)
    private val milan = GeoPoint(45.4642, 9.1900)
    private val paris = GeoPoint(48.8566, 2.3522)
    private val strasbourg = GeoPoint(48.5734, 7.7521)
    private val mulhouse = GeoPoint(47.7508, 7.3359)
    private val colmar = GeoPoint(48.0794, 7.3585)
    private val lauterbourg = GeoPoint(48.9750, 8.1750)
    private val forbach = GeoPoint(49.1880, 6.9000)
    private val creutzwald = GeoPoint(49.2053, 6.6967)
    private val stiringWendel = GeoPoint(49.2020, 6.9317)
    private val seltz = GeoPoint(48.8952, 8.1076)
    private val rhinau = GeoPoint(48.3202, 7.7053)
    private val saintLarySoulan = GeoPoint(42.8171, 0.3224)
    private val osseja = GeoPoint(42.4138, 1.9819)
    private val pratsDeMollo = GeoPoint(42.4040, 2.4793)
    private val freiburg = GeoPoint(47.9990, 7.8421)
    private val saarbruecken = GeoPoint(49.2402, 6.9969)
    private val annecy = GeoPoint(45.8992, 6.1294)
    private val chamonix = GeoPoint(45.9237, 6.8694)
    private val nice = GeoPoint(43.7102, 7.2620)
    private val toulon = GeoPoint(43.1242, 5.9280)
    private val saintTropez = GeoPoint(43.2677, 6.6407)
    private val hendaye = GeoPoint(43.3590, -1.7750)
    private val corsica = GeoPoint(42.0, 9.0)
    private val vienna = GeoPoint(48.2082, 16.3738)
    private val bregenz = GeoPoint(47.5031, 9.7471)
    private val feldkirch = GeoPoint(47.2390, 9.5980)
    private val hainburg = GeoPoint(48.1480, 16.9420)
    private val kittsee = GeoPoint(48.0950, 17.0600)
    private val berg = GeoPoint(48.1015, 17.0384)
    private val spielfeld = GeoPoint(46.7100, 15.6300)
    private val bratislava = GeoPoint(48.1486, 17.1077)
    private val maribor = GeoPoint(46.5547, 15.6459)
    private val amsterdam = GeoPoint(52.3676, 4.9041)
    private val sasVanGent = GeoPoint(51.2275, 3.7986)
    private val maastricht = GeoPoint(50.8510, 5.6910)
    private val vaals = GeoPoint(50.7700, 6.0180)
    private val kerkrade = GeoPoint(50.8660, 6.0630)
    private val venlo = GeoPoint(51.3704, 6.1724)
    private val nijmegen = GeoPoint(51.8126, 5.8372)
    private val aachen = GeoPoint(50.7753, 6.0839)
    private val kleve = GeoPoint(51.7893, 6.1355)
    private val madrid = GeoPoint(40.4168, -3.7038)
    private val aviles = GeoPoint(43.5547, -5.9248)
    private val bera = GeoPoint(43.2818, -1.6863)
    private val llivia = GeoPoint(42.4646, 1.9807)
    private val olivenza = GeoPoint(38.6827, -7.1005)
    private val valenciaDeAlcantara = GeoPoint(39.4115, -7.2444)
    private val laCodosera = GeoPoint(39.2088, -7.1733)
    private val alcantara = GeoPoint(39.7190, -6.8838)
    private val cartagena = GeoPoint(37.6000, -0.9860)
    private val ibiza = GeoPoint(38.9067, 1.4206)
    private val menorca = GeoPoint(39.9496, 4.1104)
    private val tarifa = GeoPoint(36.0139, -5.6069)
    private val vigo = GeoPoint(42.2406, -8.7207)
    private val tuy = GeoPoint(42.0460, -8.6450)
    private val pueblaSanabria = GeoPoint(42.0500, -6.6300)
    private val alcanices = GeoPoint(41.6990, -6.3490)
    private val badajoz = GeoPoint(38.8790, -6.9710)
    private val ayamonte = GeoPoint(37.2130, -7.4050)
    private val irun = GeoPoint(43.3380, -1.7890)
    private val pamplona = GeoPoint(42.8130, -1.6460)
    private val valDAran = GeoPoint(42.7000, 0.7900)
    private val puigcerda = GeoPoint(42.4300, 1.9300)
    private val ceuta = GeoPoint(35.8894, -5.3213)
    private val melilla = GeoPoint(35.2923, -2.9381)
    private val canary = GeoPoint(28.1235, -15.4363)
    private val algiers = GeoPoint(36.7550, 3.0600)
    private val mostaganem = GeoPoint(35.9300, 0.0900)
    private val tangier = GeoPoint(35.7595, -5.8340)
    private val braganca = GeoPoint(41.8060, -6.7570)
    private val chaves = GeoPoint(41.7400, -7.4710)
    private val portalegre = GeoPoint(39.2970, -7.4280)
    private val elvas = GeoPoint(38.8810, -7.1630)
    private val mourao = GeoPoint(38.3606, -7.2806)
    private val amareleja = GeoPoint(38.2071, -7.2264)
    private val lisbon = GeoPoint(38.7223, -9.1393)
    private val porto = GeoPoint(41.1580, -8.6290)
    private val andorra = GeoPoint(42.5060, 1.5220)
    private val biarritz = GeoPoint(43.4830, -1.5590)
    private val pau = GeoPoint(43.2950, -0.3710)
    private val foix = GeoPoint(42.9650, 1.6070)
    private val perpignan = GeoPoint(42.6990, 2.8950)
    private val morocco = GeoPoint(34.0331, -5.0003)
    private val nyc = GeoPoint(40.7128, -74.0060)
    private val oswego = GeoPoint(43.4554, -76.5105)
    private val houghton = GeoPoint(47.1219, -88.5690)
    private val buffalo = GeoPoint(42.8860, -78.8780)
    private val detroit = GeoPoint(42.3310, -83.0460)
    private val elPaso = GeoPoint(31.7619, -106.4850)
    private val bigBend = GeoPoint(29.1275, -103.2425)
    private val laredo = GeoPoint(27.5036, -99.5075)
    private val brownsville = GeoPoint(25.9017, -97.4975)
    private val juneau = GeoPoint(58.3019, -134.4197)
    private val anch = GeoPoint(61.2181, -149.9003)
    private val honolulu = GeoPoint(21.3069, -157.8583)
    private val monterrey = GeoPoint(25.6866, -100.3161)
    private val chihuahua = GeoPoint(28.6330, -106.0691)
    private val whitehorse = GeoPoint(60.7212, -135.0568)
    private val mexicoCity = GeoPoint(19.4326, -99.1332)
    private val brussels = GeoPoint(50.8503, 4.3517)
    private val munich = GeoPoint(48.1351, 11.5820)
    private val turin = GeoPoint(45.0703, 7.6869)
    private val brighton = GeoPoint(50.8225, -0.1372)
    private val toronto = GeoPoint(43.6532, -79.3832)
    private val berlin = GeoPoint(52.5200, 13.4050)
    private val tokyo = GeoPoint(35.6762, 139.6503)

    @Test
    fun ignAndBasemapSitAboveSwisstopoAndSentinel2IsLastFallback() {
        val urls = defaultList.map { it.url }
        val ignIdx = urls.indexOf(ServerDefaults.IGN_FRANCE_URL)
        val basemapIdx = urls.indexOf(ServerDefaults.BASEMAP_AT_URL)
        val swissIdx = urls.indexOf(ServerDefaults.SWISSTOPO_URL)
        assertTrue(ignIdx >= 0 && basemapIdx >= 0 && swissIdx >= 0)
        assertTrue(ignIdx < swissIdx, "IGN France must sit above swisstopo")
        assertTrue(basemapIdx < swissIdx, "basemap.at must sit above swisstopo")
        assertEquals(ServerDefaults.SENTINEL2_URL, defaultList.last().url)
        assertEquals(7, defaultList.size)
    }

    @Test
    fun coverageBoxesStayInsideTheirCountriesAndExcludeOutsideCities() {
        val swisstopo = satelliteSpecOf(ServerDefaults.SWISSTOPO_URL)
        assertTrue(swisstopo.covers(lucerne))
        assertTrue(swisstopo.covers(zurich))
        assertTrue(swisstopo.covers(geneva))
        assertTrue(swisstopo.covers(bern))
        assertTrue(swisstopo.covers(basel))
        assertTrue(swisstopo.covers(konstanz))
        assertTrue(swisstopo.covers(stGallen))
        assertFalse(swisstopo.covers(milan))
        assertFalse(swisstopo.covers(berlin))
        assertEquals(12, swisstopo.minZoom)
        assertEquals(20, swisstopo.maxZoom)

        val ign = satelliteSpecOf(ServerDefaults.IGN_FRANCE_URL)
        assertTrue(ign.covers(paris))
        assertTrue(ign.covers(strasbourg))
        assertTrue(ign.covers(mulhouse))
        assertTrue(ign.covers(colmar))
        assertTrue(ign.covers(lauterbourg))
        assertTrue(ign.covers(forbach))
        assertTrue(ign.covers(creutzwald))
        assertTrue(ign.covers(stiringWendel))
        assertTrue(ign.covers(seltz))
        assertTrue(ign.covers(rhinau))
        assertTrue(ign.covers(saintLarySoulan))
        assertTrue(ign.covers(osseja))
        assertTrue(ign.covers(pratsDeMollo))
        assertTrue(ign.covers(annecy))
        assertTrue(ign.covers(chamonix))
        assertTrue(ign.covers(nice))
        assertTrue(ign.covers(toulon))
        assertTrue(ign.covers(saintTropez))
        assertTrue(ign.covers(hendaye))
        assertTrue(ign.covers(corsica))
        assertTrue(ign.covers(biarritz))
        assertTrue(ign.covers(pau))
        assertTrue(ign.covers(foix))
        assertTrue(ign.covers(perpignan))
        assertFalse(ign.covers(freiburg))
        assertFalse(ign.covers(saarbruecken))
        assertFalse(ign.covers(bern))
        assertFalse(ign.covers(lucerne))
        assertFalse(ign.covers(zurich))
        assertFalse(ign.covers(brussels))
        assertFalse(ign.covers(brighton))
        assertFalse(ign.covers(turin))
        assertFalse(ign.covers(andorra))
        assertFalse(ign.covers(irun))
        assertFalse(ign.covers(pamplona))
        assertFalse(ign.covers(valDAran))
        assertFalse(ign.covers(puigcerda))
        assertEquals(19, ign.maxZoom)

        val basemapAt = satelliteSpecOf(ServerDefaults.BASEMAP_AT_URL)
        assertTrue(basemapAt.covers(vienna))
        assertTrue(basemapAt.covers(bregenz))
        assertTrue(basemapAt.covers(feldkirch))
        assertTrue(basemapAt.covers(hainburg))
        assertTrue(basemapAt.covers(kittsee))
        assertTrue(basemapAt.covers(berg))
        assertTrue(basemapAt.covers(spielfeld))
        assertFalse(basemapAt.covers(bratislava))
        assertFalse(basemapAt.covers(maribor))
        assertFalse(basemapAt.covers(zurich))
        assertFalse(basemapAt.covers(stGallen))
        assertFalse(basemapAt.covers(munich))
        assertFalse(basemapAt.covers(berlin))
        assertEquals(19, basemapAt.maxZoom)

        val pdok = satelliteSpecOf(ServerDefaults.PDOK_NL_URL)
        assertTrue(pdok.covers(amsterdam))
        assertTrue(pdok.covers(sasVanGent))
        assertTrue(pdok.covers(maastricht))
        assertTrue(pdok.covers(vaals))
        assertTrue(pdok.covers(kerkrade))
        assertTrue(pdok.covers(venlo))
        assertTrue(pdok.covers(nijmegen))
        assertFalse(pdok.covers(aachen))
        assertFalse(pdok.covers(kleve))
        assertFalse(pdok.covers(brussels))
        assertFalse(pdok.covers(paris))
        assertFalse(pdok.covers(berlin))
        assertEquals(19, pdok.maxZoom)

        val pnoa = satelliteSpecOf(ServerDefaults.PNOA_SPAIN_URL)
        assertTrue(pnoa.covers(madrid))
        assertTrue(pnoa.covers(aviles))
        assertTrue(pnoa.covers(bera))
        assertTrue(pnoa.covers(llivia))
        assertTrue(pnoa.covers(olivenza))
        assertTrue(pnoa.covers(valenciaDeAlcantara))
        assertTrue(pnoa.covers(laCodosera))
        assertTrue(pnoa.covers(alcantara))
        assertTrue(pnoa.covers(cartagena))
        assertTrue(pnoa.covers(ibiza))
        assertTrue(pnoa.covers(menorca))
        assertTrue(pnoa.covers(tarifa))
        assertTrue(pnoa.covers(vigo))
        assertTrue(pnoa.covers(tuy))
        assertTrue(pnoa.covers(pueblaSanabria))
        assertTrue(pnoa.covers(alcanices))
        assertTrue(pnoa.covers(badajoz))
        assertTrue(pnoa.covers(ayamonte))
        assertTrue(pnoa.covers(irun))
        assertTrue(pnoa.covers(pamplona))
        assertTrue(pnoa.covers(valDAran))
        assertTrue(pnoa.covers(puigcerda))
        assertTrue(pnoa.covers(ceuta))
        assertTrue(pnoa.covers(melilla))
        assertTrue(pnoa.covers(canary))
        assertFalse(pnoa.covers(algiers))
        assertFalse(pnoa.covers(mostaganem))
        assertFalse(pnoa.covers(tangier))
        assertFalse(pnoa.covers(braganca))
        assertFalse(pnoa.covers(chaves))
        assertFalse(pnoa.covers(portalegre))
        assertFalse(pnoa.covers(elvas))
        assertFalse(pnoa.covers(mourao))
        assertFalse(pnoa.covers(amareleja))
        assertFalse(pnoa.covers(porto))
        assertFalse(pnoa.covers(lisbon))
        assertFalse(pnoa.covers(andorra))
        assertFalse(pnoa.covers(biarritz))
        assertFalse(pnoa.covers(pau))
        assertFalse(pnoa.covers(foix))
        assertFalse(pnoa.covers(perpignan))
        assertFalse(pnoa.covers(morocco))
        assertEquals(19, pnoa.maxZoom)

        val usgs = satelliteSpecOf(ServerDefaults.USGS_URL)
        assertTrue(usgs.covers(nyc))
        assertTrue(usgs.covers(oswego))
        assertTrue(usgs.covers(houghton))
        assertTrue(usgs.covers(buffalo))
        assertTrue(usgs.covers(detroit))
        assertTrue(usgs.covers(elPaso))
        assertTrue(usgs.covers(bigBend))
        assertTrue(usgs.covers(laredo))
        assertTrue(usgs.covers(brownsville))
        assertTrue(usgs.covers(juneau))
        assertTrue(usgs.covers(anch))
        assertTrue(usgs.covers(honolulu))
        assertFalse(usgs.covers(monterrey))
        assertFalse(usgs.covers(chihuahua))
        assertFalse(usgs.covers(whitehorse))
        assertFalse(usgs.covers(toronto))
        assertFalse(usgs.covers(mexicoCity))
        assertFalse(usgs.covers(zurich))
        assertEquals(16, usgs.maxZoom)

        val s2 = satelliteSpecOf(ServerDefaults.SENTINEL2_URL)
        assertFalse(s2.isRegional)
        assertEquals(0, s2.minZoom)
        assertEquals(15, s2.maxZoom)
    }

    @Test
    fun layersDrawBottomToTopSoIgnAndBasemapSitAboveSwisstopoOverSentinel2() {
        val drawn = satelliteLayersToDraw(defaultList, sentinel2)
        // Sentinel-2 is drawn first (bottom) with no bounding box; IGN France and basemap.at draw last (above swisstopo).
        assertEquals(ServerDefaults.SENTINEL2_URL, drawn.first().url)
        assertNull(drawn.first().boundingBox)
        assertEquals("satellite", drawn.first().idSuffix)
        val urls = drawn.map { it.url }
        assertTrue(urls.indexOfLast { it == ServerDefaults.IGN_FRANCE_URL } > urls.indexOfLast { it == ServerDefaults.SWISSTOPO_URL })
        assertTrue(urls.indexOfLast { it == ServerDefaults.BASEMAP_AT_URL } > urls.indexOfLast { it == ServerDefaults.SWISSTOPO_URL })
        assertEquals(1 + 20 + 4 + 1 + 6 + 20 + 19, drawn.size)
        assertTrue(drawn.all { it.idSuffix.startsWith("satellite") })
    }

    @Test
    fun userCustomServerRespectsListOrderWhenAddedOrMovedToTop() {
        val custom = ServerEntry("My imagery", "https://custom.example.org/{z}/{x}/{y}.jpg")
        // Custom moved to index 0 (top) overrides everything.
        val customFirst = listOf(custom) + defaultList
        val drawnFirst = satelliteLayersToDraw(customFirst, custom)
        assertEquals(custom.url, drawnFirst.last().url)
        assertTrue(drawnFirst.none { it.url == ServerDefaults.SENTINEL2_URL })

        // Custom at bottom as fallback when Sentinel-2 failed: sits under national sources.
        val customFallback = defaultList + custom
        val drawnFallback = satelliteLayersToDraw(customFallback, custom)
        assertEquals(custom.url, drawnFallback.first().url)
        assertEquals(defaultList.first().url, drawnFallback.last().url)
        assertTrue(drawnFallback.none { it.url == ServerDefaults.SENTINEL2_URL })
    }

    @Test
    fun regionalProbeTileTargetsInsideInlandSourceBoxAtMinZoom() {
        val ign = defaultList.first()
        val probe = assertNotNull(regionalProbeTile(ign))
        assertEquals(12, probe.first)
        // Central France strip (lon 1.78..3.70, lat 42.44..51.10) — not the Bay of Biscay.
        val n = 1 shl probe.first
        val lon = probe.second.toDouble() / n * 360.0 - 180.0
        assertTrue(lon in 1.78..3.70, "Expected IGN France probe on inland France (was lon=$lon)")

        for (entry in defaultList.filter(::isRegionalSatellite)) {
            val tile = assertNotNull(regionalProbeTile(entry))
            assertEquals(12, tile.first)
        }
        assertNull(regionalProbeTile(sentinel2))
    }

    @Test
    fun nonCoveredBorderCitiesAndSentinel2CitiesCreditSentinel2OnlyAndShowNotePastZ14() {
        val sentinelLabel = sentinel2.attribution.single().label
        val outsideCities =
            listOf(
                brussels,
                munich,
                turin,
                brighton,
                toronto,
                braganca,
                lisbon,
                berlin,
                milan,
                algiers,
                mostaganem,
                tangier,
                monterrey,
                chihuahua,
                whitehorse,
                freiburg,
                saarbruecken,
                bratislava,
                maribor,
                aachen,
                kleve,
            )
        for (city in outsideCities) {
            assertEquals(
                listOf(sentinelLabel),
                satelliteCreditsOf(defaultList, sentinel2, city, zoom = 16.0).map { it.label },
                "Expected Sentinel-2 credit only at $city",
            )
            assertTrue(
                showNoSharperImageryNote(true, defaultList, sentinel2, city, zoom = 16.0),
                "Expected 'No sharper imagery here' at $city",
            )
        }
    }

    @Test
    fun creditsFollowActiveZoomAndCoverage() {
        val lucerneZ15 = satelliteCreditsOf(defaultList, sentinel2, lucerne, zoom = 15.0)
        assertEquals(listOf("© swisstopo", sentinel2.attribution.single().label), lucerneZ15.map { it.label })

        // Below minZoom (12), swisstopo is not drawn so only Sentinel-2 is credited.
        val lucerneZ10 = satelliteCreditsOf(defaultList, sentinel2, lucerne, zoom = 10.0)
        assertEquals(listOf(sentinel2.attribution.single().label), lucerneZ10.map { it.label })

        val berlinZ15 = satelliteCreditsOf(defaultList, sentinel2, berlin, zoom = 15.0)
        assertEquals(listOf(sentinel2.attribution.single().label), berlinZ15.map { it.label })

        val parisZ15 = satelliteCreditsOf(defaultList, sentinel2, paris, zoom = 15.0)
        assertEquals(listOf("© IGN", sentinel2.attribution.single().label), parisZ15.map { it.label })

        assertTrue("© IGN" in satelliteCreditsOf(defaultList, sentinel2, mulhouse, zoom = 16.0).map { it.label })
        assertTrue("© basemap.at" in satelliteCreditsOf(defaultList, sentinel2, bregenz, zoom = 16.0).map { it.label })
        assertTrue("© swisstopo" in satelliteCreditsOf(defaultList, sentinel2, konstanz, zoom = 16.0).map { it.label })
    }

    @Test
    fun noSharperImageryNoteShowsOnlyPastZoom14WhereOnlySentinel2Exists() {
        assertFalse(showNoSharperImageryNote(false, defaultList, sentinel2, berlin, 16.0))
        assertFalse(showNoSharperImageryNote(true, defaultList, sentinel2, berlin, 14.0))
        assertTrue(showNoSharperImageryNote(true, defaultList, sentinel2, berlin, 14.1))
        assertTrue(showNoSharperImageryNote(true, defaultList, sentinel2, milan, 15.0))
        assertTrue(showNoSharperImageryNote(true, defaultList, sentinel2, lisbon, 15.0))
        assertTrue(showNoSharperImageryNote(true, defaultList, sentinel2, tokyo, 18.0))

        // Inside any national aerial source past z14: never shown.
        val coveredCities =
            listOf(
                lucerne,
                basel,
                geneva,
                mulhouse,
                annecy,
                chamonix,
                paris,
                bregenz,
                vienna,
                amsterdam,
                sasVanGent,
                madrid,
                aviles,
                bera,
                llivia,
                olivenza,
                valenciaDeAlcantara,
                laCodosera,
                alcantara,
                cartagena,
                ibiza,
                menorca,
                ceuta,
                tarifa,
                nyc,
                oswego,
                houghton,
                elPaso,
                bigBend,
                laredo,
                brownsville,
                juneau,
                creutzwald,
                stiringWendel,
                seltz,
                berg,
            )
        for (covered in coveredCities) {
            assertFalse(
                showNoSharperImageryNote(true, defaultList, sentinel2, covered, 16.0),
                "Did not expect note inside national coverage at $covered",
            )
        }

        // If user removed swisstopo from Satellite list, Lucerne has only Sentinel-2 -> shows past z14.
        val withoutSwisstopo = defaultList.filterNot { it.url == ServerDefaults.SWISSTOPO_URL }
        assertTrue(showNoSharperImageryNote(true, withoutSwisstopo, sentinel2, lucerne, 15.0))

        // If user replaced Sentinel-2 with a custom global imagery server -> never shows.
        val custom = ServerEntry("Custom global", "https://custom.example.org/{z}/{x}/{y}.jpg")
        assertFalse(showNoSharperImageryNote(true, listOf(custom), custom, berlin, 16.0))
    }

    @Test
    fun aerialBorderColorsMatchRegionalWmtsProviders() {
        assertEquals(AerialBorderColor.White, aerialBorderColorOf(ServerDefaults.IGN_FRANCE_URL))
        assertEquals(AerialBorderColor.White, aerialBorderColorOf(ServerDefaults.SWISSTOPO_URL))
        assertEquals(AerialBorderColor.White, aerialBorderColorOf(ServerDefaults.BASEMAP_AT_URL))
        assertEquals(AerialBorderColor.White, aerialBorderColorOf(ServerDefaults.PDOK_NL_URL))
        assertEquals(AerialBorderColor.PnoaVoid, aerialBorderColorOf(ServerDefaults.PNOA_SPAIN_URL))
        assertEquals(AerialBorderColor.White, aerialBorderColorOf(ServerDefaults.USGS_URL))
        assertNull(aerialBorderColorOf(ServerDefaults.SENTINEL2_URL))
    }
}
