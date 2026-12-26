package to.pubky.maps.config

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.mapPoint
import to.pubky.maps.map.tileUrl
import to.pubky.maps.place.GeoBox
import kotlin.math.abs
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
    private val potsdam = GeoPoint(52.3906, 13.0645)
    private val oranienburg = GeoPoint(52.7540, 13.2370)
    private val cologne = GeoPoint(50.9375, 6.9603)
    private val dortmund = GeoPoint(51.5136, 7.4653)
    private val muenster = GeoPoint(51.9607, 7.6261)
    private val nuremberg = GeoPoint(49.4521, 11.0767)
    private val passau = GeoPoint(48.5667, 13.4319)
    private val lindau = GeoPoint(47.5461, 9.6844)
    private val garmisch = GeoPoint(47.4917, 11.0955)
    private val berchtesgaden = GeoPoint(47.6305, 13.0017)
    private val stuttgart = GeoPoint(48.7758, 9.1829)
    private val frankfurt = GeoPoint(50.1109, 8.6821)
    private val antwerp = GeoPoint(51.2194, 4.4025)
    private val ghent = GeoPoint(51.0543, 3.7174)
    private val bruges = GeoPoint(51.2093, 3.2247)
    private val leuven = GeoPoint(50.8798, 4.7005)
    private val voeren = GeoPoint(50.7580, 5.7640)
    private val lille = GeoPoint(50.6292, 3.0573)
    private val eindhoven = GeoPoint(51.4416, 5.4697)
    private val liege = GeoPoint(50.6326, 5.5797)
    private val warsaw = GeoPoint(52.2297, 21.0122)
    private val krakow = GeoPoint(50.0647, 19.9450)
    private val gdansk = GeoPoint(54.3520, 18.6466)
    private val wroclaw = GeoPoint(51.1079, 17.0385)
    private val szczecin = GeoPoint(53.4285, 14.5528)
    private val slubice = GeoPoint(52.3480, 14.5550)
    private val dresden = GeoPoint(51.0504, 13.7373)
    private val kaliningrad = GeoPoint(54.7104, 20.4522)
    private val tokyo = GeoPoint(35.6762, 139.6503)
    private val osaka = GeoPoint(34.6937, 135.5023)
    private val sapporo = GeoPoint(43.0618, 141.3545)
    private val fukuoka = GeoPoint(33.5902, 130.4017)
    private val naha = GeoPoint(26.2124, 127.6809)
    private val busan = GeoPoint(35.1796, 129.0756)
    private val seoul = GeoPoint(37.5665, 126.9780)
    private val shanghai = GeoPoint(31.2304, 121.4737)
    private val taipei = GeoPoint(25.0330, 121.5654)
    private val vladivostok = GeoPoint(43.1155, 131.8855)
    private val sydney = GeoPoint(-33.8688, 151.2093)
    private val canberra = GeoPoint(-35.2809, 149.1300)
    private val brokenHill = GeoPoint(-31.9539, 141.4539)
    private val tweedHeads = GeoPoint(-28.1800, 153.5400)
    private val albury = GeoPoint(-36.0737, 146.9135)
    private val moama = GeoPoint(-36.10, 144.76)
    private val barooga = GeoPoint(-35.91, 145.69)
    private val barham = GeoPoint(-35.63, 144.13)
    private val golGol = GeoPoint(-34.18, 142.22)
    private val shepparton = GeoPoint(-36.38, 145.40)
    private val wangaratta = GeoPoint(-36.36, 146.31)
    private val kerang = GeoPoint(-35.73, 143.92)
    private val brisbane = GeoPoint(-27.4698, 153.0251)
    private val goldCoast = GeoPoint(-28.0167, 153.4000)
    private val melbourne = GeoPoint(-37.8136, 144.9631)
    private val nairobi = GeoPoint(-1.2921, 36.8219)
    private val saoPaulo = GeoPoint(-23.5505, -46.6333)
    private val rio = GeoPoint(-22.9068, -43.1729)
    private val curitiba = GeoPoint(-25.4284, -49.2733)
    private val hamburg = GeoPoint(53.5511, 9.9937)
    private val bremen = GeoPoint(53.0793, 8.8017)
    private val hannover = GeoPoint(52.3759, 9.7320)
    private val kiel = GeoPoint(54.3233, 10.1228)
    private val luebeck = GeoPoint(53.8655, 10.6866)
    private val leipzig = GeoPoint(51.3397, 12.3731)
    private val magdeburg = GeoPoint(52.1205, 11.6276)
    private val rostock = GeoPoint(54.0924, 12.0991)
    private val schwerin = GeoPoint(53.6355, 11.4012)
    private val mainz = GeoPoint(49.9929, 8.2473)
    private val erfurt = GeoPoint(50.9848, 11.0299)
    private val karlsruhe = GeoPoint(49.0069, 8.4037)
    private val rome = GeoPoint(41.9028, 12.4964)
    private val venice = GeoPoint(45.4408, 12.3155)
    private val padua = GeoPoint(45.4064, 11.8768)
    private val bolzano = GeoPoint(46.4983, 11.3548)
    private val bergamo = GeoPoint(45.6983, 9.6773)
    private val naples = GeoPoint(40.8518, 14.2681)
    private val bari = GeoPoint(41.1171, 16.8719)
    private val palermo = GeoPoint(38.1157, 13.3615)
    private val cagliari = GeoPoint(39.2238, 9.1217)
    private val helsinki = GeoPoint(60.1699, 24.9384)
    private val tampere = GeoPoint(61.4978, 23.7610)
    private val oulu = GeoPoint(65.0121, 25.4651)
    private val stockholm = GeoPoint(59.3293, 18.0686)
    private val gothenburg = GeoPoint(57.7089, 11.9746)
    private val hobart = GeoPoint(-42.8821, 147.3272)
    private val townsville = GeoPoint(-19.2590, 146.8169)
    private val copenhagen = GeoPoint(55.6761, 12.5683)
    private val oslo = GeoPoint(59.9139, 10.7522)
    private val malmo = GeoPoint(55.6050, 13.0038)
    private val perth = GeoPoint(-31.9505, 115.8605)
    private val adelaide = GeoPoint(-34.9285, 138.6007)
    private val montreal = GeoPoint(45.5017, -73.5673)
    private val ottawa = GeoPoint(45.4215, -75.6972)
    private val vancouver = GeoPoint(49.2827, -123.1207)
    private val brasilia = GeoPoint(-15.7975, -47.8919)
    private val beloHorizonte = GeoPoint(-19.9167, -43.9345)
    private val dubai = GeoPoint(25.2048, 55.2708)
    private val bangkok = GeoPoint(13.7563, 100.5018)
    private val london = GeoPoint(51.5072, -0.1276)

    @Test
    fun ignAndBasemapSitAboveSwisstopoAndSentinel2IsLastFallback() {
        val urls = defaultList.map { it.url }
        val ignIdx = urls.indexOf(ServerDefaults.IGN_FRANCE_URL)
        val basemapIdx = urls.indexOf(ServerDefaults.BASEMAP_AT_URL)
        val bavariaIdx = urls.indexOf(ServerDefaults.BAVARIA_URL)
        val flandersIdx = urls.indexOf(ServerDefaults.FLANDERS_URL)
        val nrwIdx = urls.indexOf(ServerDefaults.NRW_URL)
        val pdokIdx = urls.indexOf(ServerDefaults.PDOK_NL_URL)
        val swissIdx = urls.indexOf(ServerDefaults.SWISSTOPO_URL)
        val berlinIdx = urls.indexOf(ServerDefaults.BERLIN_URL)
        val brandenburgIdx = urls.indexOf(ServerDefaults.BRANDENBURG_URL)
        val hamburgIdx = urls.indexOf(ServerDefaults.HAMBURG_URL)
        val bremenIdx = urls.indexOf(ServerDefaults.BREMEN_URL)
        val lowerSaxonyIdx = urls.indexOf(ServerDefaults.LOWER_SAXONY_URL)
        val shIdx = urls.indexOf(ServerDefaults.SCHLESWIG_HOLSTEIN_URL)
        val venetoIdx = urls.indexOf(ServerDefaults.VENETO_URL)
        val southTyrolIdx = urls.indexOf(ServerDefaults.SOUTH_TYROL_URL)
        val lombardyIdx = urls.indexOf(ServerDefaults.LOMBARDY_URL)
        val italyPcnIdx = urls.indexOf(ServerDefaults.ITALY_PCN_URL)
        val actIdx = urls.indexOf(ServerDefaults.ACT_URL)
        val nswIdx = urls.indexOf(ServerDefaults.NSW_URL)
        val qldIdx = urls.indexOf(ServerDefaults.QUEENSLAND_URL)
        assertTrue(ignIdx >= 0 && basemapIdx >= 0 && swissIdx >= 0)
        assertTrue(ignIdx < swissIdx, "IGN France must sit above swisstopo")
        assertTrue(basemapIdx < swissIdx, "basemap.at must sit above swisstopo")
        assertTrue(bavariaIdx < basemapIdx && bavariaIdx < swissIdx, "Bavaria must sit above basemap.at and swisstopo")
        assertTrue(flandersIdx < pdokIdx && nrwIdx < pdokIdx, "Flanders and NRW must sit above PDOK")
        assertTrue(berlinIdx < brandenburgIdx, "Berlin must sit above Brandenburg")
        assertTrue(hamburgIdx < lowerSaxonyIdx && hamburgIdx < shIdx, "Hamburg must sit above Lower Saxony and SH")
        assertTrue(bremenIdx < lowerSaxonyIdx, "Bremen must sit above Lower Saxony")
        assertTrue(
            venetoIdx < italyPcnIdx && southTyrolIdx < italyPcnIdx && lombardyIdx < italyPcnIdx,
            "Italian regional sources must sit above Italy PCN",
        )
        assertTrue(actIdx < nswIdx, "ACT must sit above NSW for Canberra")
        assertTrue(nswIdx < qldIdx, "NSW must sit above Queensland so border towns keep NSW")
        assertEquals(ServerDefaults.SENTINEL2_URL, defaultList.last().url)
        assertEquals(42, defaultList.size)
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

        val berlinSpec = satelliteSpecOf(ServerDefaults.BERLIN_URL)
        assertTrue(berlinSpec.covers(berlin))
        assertFalse(berlinSpec.covers(potsdam))
        assertFalse(berlinSpec.covers(oranienburg))
        assertFalse(berlinSpec.covers(munich))
        assertEquals(19, berlinSpec.maxZoom)

        val nrwSpec = satelliteSpecOf(ServerDefaults.NRW_URL)
        assertTrue(nrwSpec.covers(cologne))
        assertTrue(nrwSpec.covers(dortmund))
        assertTrue(nrwSpec.covers(muenster))
        assertTrue(nrwSpec.covers(aachen))
        assertTrue(nrwSpec.covers(kleve))
        assertFalse(nrwSpec.covers(berlin))
        assertFalse(nrwSpec.covers(munich))
        assertFalse(nrwSpec.covers(frankfurt))
        assertFalse(nrwSpec.covers(amsterdam))
        assertFalse(nrwSpec.covers(brussels))
        assertEquals(19, nrwSpec.maxZoom)

        val bavariaSpec = satelliteSpecOf(ServerDefaults.BAVARIA_URL)
        assertTrue(bavariaSpec.covers(munich))
        assertTrue(bavariaSpec.covers(nuremberg))
        assertTrue(bavariaSpec.covers(passau))
        assertTrue(bavariaSpec.covers(lindau))
        assertTrue(bavariaSpec.covers(garmisch))
        assertTrue(bavariaSpec.covers(berchtesgaden))
        assertFalse(bavariaSpec.covers(stuttgart))
        assertFalse(bavariaSpec.covers(frankfurt))
        assertFalse(bavariaSpec.covers(konstanz))
        assertFalse(bavariaSpec.covers(zurich))
        assertFalse(bavariaSpec.covers(vienna))
        assertEquals(19, bavariaSpec.maxZoom)

        val flandersSpec = satelliteSpecOf(ServerDefaults.FLANDERS_URL)
        assertTrue(flandersSpec.covers(brussels))
        assertTrue(flandersSpec.covers(antwerp))
        assertTrue(flandersSpec.covers(ghent))
        assertTrue(flandersSpec.covers(bruges))
        assertTrue(flandersSpec.covers(leuven))
        assertTrue(flandersSpec.covers(voeren))
        assertFalse(flandersSpec.covers(lille))
        assertFalse(flandersSpec.covers(eindhoven))
        assertFalse(flandersSpec.covers(liege))
        assertFalse(flandersSpec.covers(paris))
        assertFalse(flandersSpec.covers(amsterdam))
        assertEquals(20, flandersSpec.maxZoom)

        val polandSpec = satelliteSpecOf(ServerDefaults.POLAND_URL)
        assertTrue(polandSpec.covers(warsaw))
        assertTrue(polandSpec.covers(krakow))
        assertTrue(polandSpec.covers(gdansk))
        assertTrue(polandSpec.covers(wroclaw))
        assertTrue(polandSpec.covers(szczecin))
        assertTrue(polandSpec.covers(slubice))
        assertFalse(polandSpec.covers(berlin))
        assertFalse(polandSpec.covers(dresden))
        assertFalse(polandSpec.covers(kaliningrad))
        assertFalse(polandSpec.covers(vienna))
        assertEquals(19, polandSpec.maxZoom)

        val japanSpec = satelliteSpecOf(ServerDefaults.JAPAN_GSI_URL)
        assertTrue(japanSpec.covers(tokyo))
        assertTrue(japanSpec.covers(osaka))
        assertTrue(japanSpec.covers(sapporo))
        assertTrue(japanSpec.covers(fukuoka))
        assertTrue(japanSpec.covers(naha))
        assertFalse(japanSpec.covers(busan))
        assertFalse(japanSpec.covers(seoul))
        assertFalse(japanSpec.covers(shanghai))
        assertFalse(japanSpec.covers(taipei))
        assertFalse(japanSpec.covers(vladivostok))
        assertEquals(18, japanSpec.maxZoom)

        val nswSpec = satelliteSpecOf(ServerDefaults.NSW_URL)
        assertTrue(nswSpec.covers(sydney))
        assertTrue(nswSpec.covers(canberra))
        assertTrue(nswSpec.covers(brokenHill))
        assertTrue(nswSpec.covers(tweedHeads))
        assertTrue(nswSpec.covers(albury))
        assertTrue(nswSpec.covers(moama))
        assertTrue(nswSpec.covers(barooga))
        assertTrue(nswSpec.covers(barham))
        assertTrue(nswSpec.covers(golGol))
        assertFalse(nswSpec.covers(shepparton))
        assertFalse(nswSpec.covers(wangaratta))
        assertFalse(nswSpec.covers(kerang))
        assertFalse(nswSpec.covers(brisbane))
        assertFalse(nswSpec.covers(goldCoast))
        assertFalse(nswSpec.covers(melbourne))
        assertEquals(20, nswSpec.maxZoom)

        val hamburgSpec = satelliteSpecOf(ServerDefaults.HAMBURG_URL)
        assertTrue(hamburgSpec.covers(hamburg))
        assertFalse(hamburgSpec.covers(berlin))
        assertEquals(12, hamburgSpec.minZoom)
        assertEquals(19, hamburgSpec.maxZoom)

        val bremenSpec = satelliteSpecOf(ServerDefaults.BREMEN_URL)
        assertTrue(bremenSpec.covers(bremen))
        assertFalse(bremenSpec.covers(hamburg))
        assertEquals(19, bremenSpec.maxZoom)

        val bwSpec = satelliteSpecOf(ServerDefaults.BADEN_WUERTTEMBERG_URL)
        assertTrue(bwSpec.covers(stuttgart))
        assertTrue(bwSpec.covers(freiburg))
        assertTrue(bwSpec.covers(karlsruhe))
        assertTrue(bwSpec.covers(konstanz))
        assertFalse(bwSpec.covers(frankfurt))
        assertFalse(bwSpec.covers(munich))
        assertEquals(19, bwSpec.maxZoom)

        val hesseSpec = satelliteSpecOf(ServerDefaults.HESSE_URL)
        assertTrue(hesseSpec.covers(frankfurt))
        assertFalse(hesseSpec.covers(stuttgart))
        assertEquals(16, hesseSpec.minZoom)
        assertEquals(19, hesseSpec.maxZoom)

        val lowerSaxonySpec = satelliteSpecOf(ServerDefaults.LOWER_SAXONY_URL)
        assertTrue(lowerSaxonySpec.covers(hannover))
        assertFalse(lowerSaxonySpec.covers(berlin))
        assertEquals(19, lowerSaxonySpec.maxZoom)

        val shSpec = satelliteSpecOf(ServerDefaults.SCHLESWIG_HOLSTEIN_URL)
        assertTrue(shSpec.covers(kiel))
        assertTrue(shSpec.covers(luebeck))
        assertFalse(shSpec.covers(hannover))
        assertEquals(19, shSpec.maxZoom)

        val brandenburgSpec = satelliteSpecOf(ServerDefaults.BRANDENBURG_URL)
        assertTrue(brandenburgSpec.covers(potsdam))
        assertTrue(brandenburgSpec.covers(oranienburg))
        assertFalse(brandenburgSpec.covers(dresden))
        assertEquals(19, brandenburgSpec.maxZoom)

        val saxonySpec = satelliteSpecOf(ServerDefaults.SAXONY_URL)
        assertTrue(saxonySpec.covers(dresden))
        assertTrue(saxonySpec.covers(leipzig))
        assertFalse(saxonySpec.covers(berlin))
        assertEquals(19, saxonySpec.maxZoom)

        val saxonyAnhaltSpec = satelliteSpecOf(ServerDefaults.SAXONY_ANHALT_URL)
        assertTrue(saxonyAnhaltSpec.covers(magdeburg))
        assertFalse(saxonyAnhaltSpec.covers(berlin))
        assertEquals(19, saxonyAnhaltSpec.maxZoom)

        val mvSpec = satelliteSpecOf(ServerDefaults.MECKLENBURG_URL)
        assertTrue(mvSpec.covers(rostock))
        assertTrue(mvSpec.covers(schwerin))
        assertFalse(mvSpec.covers(berlin))
        assertEquals(19, mvSpec.maxZoom)

        val rlpSpec = satelliteSpecOf(ServerDefaults.RLP_URL)
        assertTrue(rlpSpec.covers(mainz))
        assertFalse(rlpSpec.covers(munich))
        assertEquals(19, rlpSpec.maxZoom)

        val saarlandSpec = satelliteSpecOf(ServerDefaults.SAARLAND_URL)
        assertTrue(saarlandSpec.covers(saarbruecken))
        assertFalse(saarlandSpec.covers(munich))
        assertEquals(19, saarlandSpec.maxZoom)

        val thuringiaSpec = satelliteSpecOf(ServerDefaults.THURINGIA_URL)
        assertTrue(thuringiaSpec.covers(erfurt))
        assertFalse(thuringiaSpec.covers(munich))
        assertEquals(19, thuringiaSpec.maxZoom)

        val venetoSpec = satelliteSpecOf(ServerDefaults.VENETO_URL)
        assertTrue(venetoSpec.covers(venice))
        assertTrue(venetoSpec.covers(padua))
        assertFalse(venetoSpec.covers(rome))
        assertEquals(14, venetoSpec.minZoom)
        assertEquals(20, venetoSpec.maxZoom)

        val southTyrolSpec = satelliteSpecOf(ServerDefaults.SOUTH_TYROL_URL)
        assertTrue(southTyrolSpec.covers(bolzano))
        assertFalse(southTyrolSpec.covers(rome))
        assertEquals(19, southTyrolSpec.maxZoom)

        val lombardySpec = satelliteSpecOf(ServerDefaults.LOMBARDY_URL)
        assertTrue(lombardySpec.covers(milan))
        assertTrue(lombardySpec.covers(bergamo))
        assertFalse(lombardySpec.covers(rome))
        assertEquals(20, lombardySpec.maxZoom)

        val italyPcnSpec = satelliteSpecOf(ServerDefaults.ITALY_PCN_URL)
        assertTrue(italyPcnSpec.covers(rome))
        assertTrue(italyPcnSpec.covers(turin))
        assertTrue(italyPcnSpec.covers(naples))
        assertTrue(italyPcnSpec.covers(bari))
        assertTrue(italyPcnSpec.covers(palermo))
        assertTrue(italyPcnSpec.covers(cagliari))
        assertFalse(italyPcnSpec.covers(nice))
        assertFalse(italyPcnSpec.covers(maribor))
        assertEquals(19, italyPcnSpec.maxZoom)

        val finlandSpec = satelliteSpecOf(ServerDefaults.FINLAND_MML_URL)
        assertTrue(finlandSpec.covers(helsinki))
        assertTrue(finlandSpec.covers(tampere))
        assertTrue(finlandSpec.covers(oulu))
        assertFalse(finlandSpec.covers(stockholm))
        assertFalse(finlandSpec.covers(oslo))
        assertEquals(18, finlandSpec.maxZoom)

        val stockholmSpec = satelliteSpecOf(ServerDefaults.STOCKHOLM_URL)
        assertTrue(stockholmSpec.covers(stockholm))
        assertFalse(stockholmSpec.covers(gothenburg))
        assertEquals(19, stockholmSpec.maxZoom)

        val gothenburgSpec = satelliteSpecOf(ServerDefaults.GOTHENBURG_URL)
        assertTrue(gothenburgSpec.covers(gothenburg))
        assertFalse(gothenburgSpec.covers(stockholm))
        assertEquals(20, gothenburgSpec.maxZoom)

        val actSpec = satelliteSpecOf(ServerDefaults.ACT_URL)
        assertTrue(actSpec.covers(canberra))
        assertFalse(actSpec.covers(sydney))
        assertEquals(20, actSpec.maxZoom)

        val qldSpec = satelliteSpecOf(ServerDefaults.QUEENSLAND_URL)
        assertTrue(qldSpec.covers(brisbane))
        assertTrue(qldSpec.covers(goldCoast))
        assertTrue(qldSpec.covers(townsville))
        assertFalse(qldSpec.covers(sydney))
        assertEquals(20, qldSpec.maxZoom)

        val melbourneSpec = satelliteSpecOf(ServerDefaults.MELBOURNE_URL)
        assertTrue(melbourneSpec.covers(melbourne))
        assertFalse(melbourneSpec.covers(sydney))
        assertEquals(20, melbourneSpec.maxZoom)

        val tasSpec = satelliteSpecOf(ServerDefaults.TASMANIA_URL)
        assertTrue(tasSpec.covers(hobart))
        assertFalse(tasSpec.covers(melbourne))
        assertEquals(19, tasSpec.maxZoom)

        val torontoSpec = satelliteSpecOf(ServerDefaults.TORONTO_URL)
        assertTrue(torontoSpec.covers(toronto))
        assertFalse(torontoSpec.covers(ottawa))
        assertEquals(20, torontoSpec.maxZoom)

        val saoPauloSpec = satelliteSpecOf(ServerDefaults.SAO_PAULO_URL)
        assertTrue(saoPauloSpec.covers(saoPaulo))
        assertFalse(saoPauloSpec.covers(rio))
        assertEquals(20, saoPauloSpec.maxZoom)

        val rioSpec = satelliteSpecOf(ServerDefaults.RIO_URL)
        assertTrue(rioSpec.covers(rio))
        assertFalse(rioSpec.covers(saoPaulo))
        assertEquals(20, rioSpec.maxZoom)

        val curitibaSpec = satelliteSpecOf(ServerDefaults.CURITIBA_URL)
        assertTrue(curitibaSpec.covers(curitiba))
        assertFalse(curitibaSpec.covers(saoPaulo))
        assertEquals(20, curitibaSpec.maxZoom)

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
        assertTrue(urls.indexOfLast { it == ServerDefaults.BERLIN_URL } > urls.indexOfLast { it == ServerDefaults.BRANDENBURG_URL })
        assertTrue(urls.indexOfLast { it == ServerDefaults.ACT_URL } > urls.indexOfLast { it == ServerDefaults.NSW_URL })
        assertTrue(urls.indexOfLast { it == ServerDefaults.NSW_URL } > urls.indexOfLast { it == ServerDefaults.QUEENSLAND_URL })
        assertTrue(urls.indexOfLast { it == ServerDefaults.VENETO_URL } > urls.indexOfLast { it == ServerDefaults.ITALY_PCN_URL })
        assertEquals(
            1 + defaultList.filter(::isRegionalSatellite).sumOf { satelliteSpecOf(it).boxes.size },
            drawn.size,
        )
        assertTrue(drawn.all { it.idSuffix.startsWith("satellite") })
    }

    @Test
    fun viewBoxAndZoomDeclareOnlyTouchedRegionalBoxesInsteadOfAllSeventyOneLayers() {
        val lucerneBoxes = listOf(fallbackSatelliteViewBox(lucerne))
        val lucerneDrawn = satelliteLayersToDraw(defaultList, sentinel2, viewBoxes = lucerneBoxes, includeRegional = true)
        assertEquals(
            listOf(ServerDefaults.SENTINEL2_URL, ServerDefaults.LOMBARDY_URL, ServerDefaults.SWISSTOPO_URL),
            lucerneDrawn.map { it.url },
        )

        val kansas = GeoPoint(38.5, -98.0)
        val kansasBoxes = listOf(fallbackSatelliteViewBox(kansas))
        val kansasDrawn = satelliteLayersToDraw(defaultList, sentinel2, viewBoxes = kansasBoxes, includeRegional = true)
        assertEquals(listOf(ServerDefaults.SENTINEL2_URL, ServerDefaults.USGS_URL), kansasDrawn.map { it.url })

        val berlinBoxes = listOf(fallbackSatelliteViewBox(berlin))
        val berlinDrawn = satelliteLayersToDraw(defaultList, sentinel2, viewBoxes = berlinBoxes, includeRegional = true)
        assertEquals(
            listOf(
                ServerDefaults.SENTINEL2_URL,
                ServerDefaults.BRANDENBURG_URL,
                ServerDefaults.BERLIN_URL,
            ),
            berlinDrawn.map { it.url }.distinct(),
        )

        val tokyoDrawn =
            satelliteLayersToDraw(
                defaultList,
                sentinel2,
                viewBoxes = listOf(fallbackSatelliteViewBox(tokyo)),
                includeRegional = true,
            )
        assertEquals(listOf(ServerDefaults.SENTINEL2_URL, ServerDefaults.JAPAN_GSI_URL), tokyoDrawn.map { it.url }.distinct())

        val sydneyDrawn =
            satelliteLayersToDraw(
                defaultList,
                sentinel2,
                viewBoxes = listOf(fallbackSatelliteViewBox(sydney)),
                includeRegional = true,
            )
        assertEquals(listOf(ServerDefaults.SENTINEL2_URL, ServerDefaults.NSW_URL), sydneyDrawn.map { it.url }.distinct())

        val nairobiDrawn =
            satelliteLayersToDraw(
                defaultList,
                sentinel2,
                viewBoxes = listOf(fallbackSatelliteViewBox(nairobi)),
                includeRegional = true,
            )
        assertEquals(listOf(ServerDefaults.SENTINEL2_URL), nairobiDrawn.map { it.url })

        // Border area (Basel) still declares IGN and Baden-Württemberg alongside swisstopo over Sentinel-2 while staying small.
        val baselBoxes = listOf(fallbackSatelliteViewBox(basel))
        val baselDrawn = satelliteLayersToDraw(defaultList, sentinel2, viewBoxes = baselBoxes, includeRegional = true)
        val baselUrls = baselDrawn.map { it.url }
        assertTrue(baselDrawn.size in 4..8, "Expected only local Basel boxes (was ${baselDrawn.size})")
        assertTrue(
            baselUrls.indexOfLast { it == ServerDefaults.IGN_FRANCE_URL } > baselUrls.indexOfLast { it == ServerDefaults.SWISSTOPO_URL },
        )

        // Below regional declare zoom (world/country zooms), only the global base layer is declared.
        val lowZoomDrawn = satelliteLayersToDraw(defaultList, sentinel2, viewBoxes = lucerneBoxes, includeRegional = false)
        assertEquals(listOf(ServerDefaults.SENTINEL2_URL), lowZoomDrawn.map { it.url })

        // Buffered box guarantees at least SATELLITE_MIN_VIEW_PAD_DEG margin around small views.
        val tinyView = GeoBox(west = 8.30, south = 47.04, east = 8.32, north = 47.06)
        val buffered = bufferedSatelliteBox(tinyView)
        assertTrue(tinyView.west - buffered.west >= SATELLITE_MIN_VIEW_PAD_DEG - 1e-9)
        assertTrue(buffered.east - tinyView.east >= SATELLITE_MIN_VIEW_PAD_DEG - 1e-9)
        assertTrue(tinyView.south - buffered.south >= SATELLITE_MIN_VIEW_PAD_DEG - 1e-9)
        assertTrue(buffered.north - tinyView.north >= SATELLITE_MIN_VIEW_PAD_DEG - 1e-9)
    }

    @Test
    fun satelliteLayerWindowHandlesInitialSeedPanHysteresisZoomAndAntimeridian() {
        // Initial seed ignores moving = true so switching from Default never starts with stale boxes.
        val seeded =
            nextSatelliteLayerWindow(
                current = null,
                moving = true,
                zoom = 14.0,
                bounds = SatelliteViewBounds(8.29, 47.04, 8.32, 47.06),
                center = lucerne,
            )
        assertTrue(seeded.includeRegional)
        assertEquals(1, seeded.boxes.size)

        // Panning within the buffered box keeps the exact same window (no layer churn).
        val pannedInside =
            nextSatelliteLayerWindow(
                current = seeded,
                moving = false,
                zoom = 14.0,
                bounds = SatelliteViewBounds(8.35, 47.07, 8.38, 47.09),
                center = lucerne,
            )
        assertEquals(seeded, pannedInside)

        // Panning outside waits for camera rest before updating boxes.
        val farBounds = SatelliteViewBounds(9.50, 47.40, 9.55, 47.45)
        val stillMoving =
            nextSatelliteLayerWindow(
                current = seeded,
                moving = true,
                zoom = 14.0,
                bounds = farBounds,
                center = stGallen,
            )
        assertEquals(seeded, stillMoving)
        val settledOutside =
            nextSatelliteLayerWindow(
                current = seeded,
                moving = false,
                zoom = 14.0,
                bounds = farBounds,
                center = stGallen,
            )
        assertTrue(settledOutside.boxes.single().contains(GeoBox(9.50, 47.40, 9.55, 47.45)))

        // Zooming in past SATELLITE_REGIONAL_DECLARE_MIN_ZOOM turns regional on immediately; zooming out waits for rest.
        val low =
            nextSatelliteLayerWindow(
                current = null,
                moving = false,
                zoom = 9.0,
                bounds = SatelliteViewBounds(8.29, 47.04, 8.32, 47.06),
                center = lucerne,
            )
        assertFalse(low.includeRegional)
        val zoomedInMoving =
            nextSatelliteLayerWindow(
                current = low,
                moving = true,
                zoom = SATELLITE_REGIONAL_DECLARE_MIN_ZOOM,
                bounds = SatelliteViewBounds(8.29, 47.04, 8.32, 47.06),
                center = lucerne,
            )
        assertTrue(zoomedInMoving.includeRegional)

        // Antimeridian view splits into two edge boxes and only includes western Alaska USGS, never all 71 layers.
        val antimeridian =
            nextSatelliteLayerWindow(
                current = null,
                moving = false,
                zoom = 13.0,
                bounds = SatelliteViewBounds(west = 179.5, south = 51.5, east = -179.5, north = 52.5),
                center = GeoPoint(52.0, 180.0),
            )
        assertEquals(2, antimeridian.boxes.size)
        val antimeridianDrawn =
            satelliteLayersToDraw(defaultList, sentinel2, viewBoxes = antimeridian.boxes, includeRegional = true)
        assertEquals(listOf(ServerDefaults.SENTINEL2_URL, ServerDefaults.USGS_URL), antimeridianDrawn.map { it.url })
    }

    @Test
    fun satelliteLayerWindowShrinksFromWorldOrContinentToLocalCityAndKeepsWindowOnPanOrOneStep() {
        val worldBounds = SatelliteViewBounds(-180.0, -85.0, 180.0, 85.0)
        val worldAtRest =
            nextSatelliteLayerWindow(
                current = null,
                moving = false,
                zoom = 1.0,
                bounds = worldBounds,
                center = GeoPoint(0.0, 0.0),
            )
        assertFalse(worldAtRest.includeRegional)
        assertEquals(1, satelliteLayersToDraw(defaultList, sentinel2, worldAtRest.boxes, worldAtRest.includeRegional).size)

        fun assertCityFromWindow(
            start: SatelliteLayerWindow,
            cityBounds: SatelliteViewBounds,
            cityCenter: GeoPoint,
            expectedCountRange: IntRange,
            expectedUrls: List<String>? = null,
        ): SatelliteLayerWindow {
            val movingIn =
                nextSatelliteLayerWindow(
                    current = start,
                    moving = true,
                    zoom = 14.0,
                    bounds = cityBounds,
                    center = cityCenter,
                )
            val movingLayers = satelliteLayersToDraw(defaultList, sentinel2, movingIn.boxes, movingIn.includeRegional)
            assertTrue(
                movingLayers.size in expectedCountRange,
                "Expected $expectedCountRange layers while zooming in (was ${movingLayers.size}: ${movingLayers.map { it.url }})",
            )
            if (expectedUrls != null) assertEquals(expectedUrls, movingLayers.map { it.url }.distinct())

            val settled =
                nextSatelliteLayerWindow(
                    current = movingIn,
                    moving = false,
                    zoom = 14.0,
                    bounds = cityBounds,
                    center = cityCenter,
                )
            val settledLayers = satelliteLayersToDraw(defaultList, sentinel2, settled.boxes, settled.includeRegional)
            assertTrue(
                settledLayers.size in expectedCountRange,
                "Expected $expectedCountRange layers at rest (was ${settledLayers.size}: ${settledLayers.map { it.url }})",
            )
            if (expectedUrls != null) assertEquals(expectedUrls, settledLayers.map { it.url }.distinct())
            return settled
        }

        val lucerneBounds = SatelliteViewBounds(8.29, 47.04, 8.32, 47.06)
        val lucerneSettled =
            assertCityFromWindow(
                worldAtRest,
                lucerneBounds,
                lucerne,
                2..2,
                listOf(ServerDefaults.SENTINEL2_URL, ServerDefaults.SWISSTOPO_URL),
            )

        // Even when zoom crosses 10.5 with a wide view while moving, settling on the city shrinks the box.
        val passingThreshold =
            nextSatelliteLayerWindow(
                current = worldAtRest,
                moving = true,
                zoom = 10.6,
                bounds = SatelliteViewBounds(6.5, 45.5, 10.5, 48.5),
                center = lucerne,
            )
        assertTrue(passingThreshold.includeRegional)
        val shrunkAtRest =
            nextSatelliteLayerWindow(
                current = passingThreshold,
                moving = false,
                zoom = 14.0,
                bounds = lucerneBounds,
                center = lucerne,
            )
        assertEquals(
            listOf(ServerDefaults.SENTINEL2_URL, ServerDefaults.SWISSTOPO_URL),
            satelliteLayersToDraw(defaultList, sentinel2, shrunkAtRest.boxes, shrunkAtRest.includeRegional).map { it.url },
        )

        val kansasCenter = GeoPoint(38.5, -98.0)
        assertCityFromWindow(
            worldAtRest,
            SatelliteViewBounds(-98.02, 38.49, -97.98, 38.51),
            kansasCenter,
            2..2,
            listOf(ServerDefaults.SENTINEL2_URL, ServerDefaults.USGS_URL),
        )
        val nairobiCenter = nairobi
        assertCityFromWindow(
            worldAtRest,
            SatelliteViewBounds(36.81, -1.30, 36.83, -1.28),
            nairobiCenter,
            1..1,
            listOf(ServerDefaults.SENTINEL2_URL),
        )
        assertCityFromWindow(
            worldAtRest,
            SatelliteViewBounds(13.39, 52.51, 13.42, 52.53),
            berlin,
            3..8,
            listOf(
                ServerDefaults.SENTINEL2_URL,
                ServerDefaults.BRANDENBURG_URL,
                ServerDefaults.BERLIN_URL,
            ),
        )

        val europeZoom5 =
            nextSatelliteLayerWindow(
                current = null,
                moving = false,
                zoom = 5.0,
                bounds = SatelliteViewBounds(-10.0, 35.0, 25.0, 60.0),
                center = GeoPoint(48.0, 8.0),
            )
        assertFalse(europeZoom5.includeRegional)
        assertCityFromWindow(
            europeZoom5,
            SatelliteViewBounds(7.57, 47.55, 7.60, 47.57),
            basel,
            4..8,
        )

        // Pan inside the buffered box keeps the exact same window.
        val pannedInside =
            nextSatelliteLayerWindow(
                current = lucerneSettled,
                moving = false,
                zoom = 14.0,
                bounds = SatelliteViewBounds(8.34, 47.06, 8.37, 47.08),
                center = GeoPoint(47.07, 8.355),
            )
        assertEquals(lucerneSettled, pannedInside)

        // One zoom step in (halving view span, even at a regional zoom where view span > SATELLITE_MIN_VIEW_PAD_DEG) keeps the same window.
        val wideRegional =
            nextSatelliteLayerWindow(
                current = null,
                moving = false,
                zoom = 11.0,
                bounds = SatelliteViewBounds(7.90, 46.70, 8.70, 47.30),
                center = lucerne,
            )
        val oneZoomStep =
            nextSatelliteLayerWindow(
                current = wideRegional,
                moving = false,
                zoom = 12.0,
                bounds = SatelliteViewBounds(8.10, 46.85, 8.50, 47.15),
                center = lucerne,
            )
        assertEquals(wideRegional, oneZoomStep)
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
            assertEquals(satelliteSpecOf(entry).minZoom, tile.first)
        }
        assertEquals(16, assertNotNull(regionalProbeTile(defaultList.first { it.url == ServerDefaults.HESSE_URL })).first)
        assertEquals(14, assertNotNull(regionalProbeTile(defaultList.first { it.url == ServerDefaults.VENETO_URL })).first)
        assertNull(regionalProbeTile(sentinel2))
    }

    @Test
    fun nonCoveredBorderCitiesAndSentinel2CitiesCreditSentinel2OnlyAndShowNotePastZ14() {
        val sentinelLabel = sentinel2.attribution.single().label
        val outsideCities =
            listOf(
                nairobi,
                london,
                brighton,
                braganca,
                lisbon,
                algiers,
                mostaganem,
                tangier,
                monterrey,
                chihuahua,
                whitehorse,
                bratislava,
                maribor,
                seoul,
                shanghai,
                copenhagen,
                oslo,
                malmo,
                perth,
                adelaide,
                montreal,
                ottawa,
                vancouver,
                brasilia,
                beloHorizonte,
                dubai,
                bangkok,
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
        val sentinelLabel = sentinel2.attribution.single().label
        val lucerneZ15 = satelliteCreditsOf(defaultList, sentinel2, lucerne, zoom = 15.0)
        assertEquals(listOf("© swisstopo", sentinelLabel), lucerneZ15.map { it.label })

        // Below minZoom (12), swisstopo is not drawn so only Sentinel-2 is credited.
        val lucerneZ10 = satelliteCreditsOf(defaultList, sentinel2, lucerne, zoom = 10.0)
        assertEquals(listOf(sentinelLabel), lucerneZ10.map { it.label })

        val berlinZ15 = satelliteCreditsOf(defaultList, sentinel2, berlin, zoom = 15.0)
        assertEquals(listOf("© Geoportal Berlin", "© GeoBasis-DE/LGB (dl-de/by-2-0)", sentinelLabel), berlinZ15.map { it.label })

        val tokyoZ15 = satelliteCreditsOf(defaultList, sentinel2, tokyo, zoom = 15.0)
        assertEquals(listOf("Geospatial Information Authority of Japan (GSI)", sentinelLabel), tokyoZ15.map { it.label })

        val sydneyZ15 = satelliteCreditsOf(defaultList, sentinel2, sydney, zoom = 15.0)
        assertEquals(listOf("© NSW Spatial Services (CC BY 4.0)", sentinelLabel), sydneyZ15.map { it.label })

        val canberraZ15 = satelliteCreditsOf(defaultList, sentinel2, canberra, zoom = 15.0)
        assertEquals(
            listOf("© ACT Government / Aerometrex", "© NSW Spatial Services (CC BY 4.0)", sentinelLabel),
            canberraZ15.map { it.label },
        )

        val romeZ15 = satelliteCreditsOf(defaultList, sentinel2, rome, zoom = 15.0)
        assertEquals(listOf("© Ministero dell'Ambiente (Geoportale Nazionale)", sentinelLabel), romeZ15.map { it.label })

        val nairobiZ15 = satelliteCreditsOf(defaultList, sentinel2, nairobi, zoom = 15.0)
        assertEquals(listOf(sentinelLabel), nairobiZ15.map { it.label })

        val parisZ15 = satelliteCreditsOf(defaultList, sentinel2, paris, zoom = 15.0)
        assertEquals(listOf("© IGN", sentinel2.attribution.single().label), parisZ15.map { it.label })

        assertTrue("© IGN" in satelliteCreditsOf(defaultList, sentinel2, mulhouse, zoom = 16.0).map { it.label })
        assertTrue("© basemap.at" in satelliteCreditsOf(defaultList, sentinel2, bregenz, zoom = 16.0).map { it.label })
        assertTrue("© swisstopo" in satelliteCreditsOf(defaultList, sentinel2, konstanz, zoom = 16.0).map { it.label })
    }

    @Test
    fun creditsAndSharpNoteFollowTileZoomAndScreenDensity() {
        val sentinelLabel = sentinel2.attribution.single().label

        // Swisstopo starts at tile zoom 12. At map zoom 11.0 (above 10.5 regional declare threshold),
        // 256 dp tiles (1f) fetch z12 and 128 dp tiles (2.625f) fetch z13, so swisstopo is drawn and credited on both.
        assertEquals(
            listOf("© swisstopo", sentinelLabel),
            satelliteCreditsOf(defaultList, sentinel2, lucerne, zoom = 11.0, density = 1f).map { it.label },
        )
        assertEquals(
            listOf("© swisstopo", sentinelLabel),
            satelliteCreditsOf(defaultList, sentinel2, lucerne, zoom = 11.0, density = 2.625f).map { it.label },
        )
        assertFalse(showNoSharperImageryNote(true, defaultList, sentinel2, lucerne, zoom = 11.0, density = 1f))
        assertFalse(showNoSharperImageryNote(true, defaultList, sentinel2, lucerne, zoom = 11.0, density = 2.625f))

        // At map zoom 10.0 (below 10.5), regional sources are not declared regardless of density.
        assertEquals(
            listOf(sentinelLabel),
            satelliteCreditsOf(defaultList, sentinel2, lucerne, zoom = 10.0, density = 2.625f).map { it.label },
        )

        // Hesse starts at tile zoom 16. At map zoom 14.1, 1f uses tile z15 (Sentinel-2 only + note) while 2.625f fetches tile z16.
        assertEquals(
            listOf(sentinelLabel),
            satelliteCreditsOf(defaultList, sentinel2, frankfurt, zoom = 14.1, density = 1f).map { it.label },
        )
        assertTrue(showNoSharperImageryNote(true, defaultList, sentinel2, frankfurt, zoom = 14.1, density = 1f))
        assertEquals(
            listOf("© HVBG Hessen (dl-de/zero-2-0)", sentinelLabel),
            satelliteCreditsOf(defaultList, sentinel2, frankfurt, zoom = 14.1, density = 2.625f).map { it.label },
        )
        assertFalse(showNoSharperImageryNote(true, defaultList, sentinel2, frankfurt, zoom = 14.1, density = 2.625f))
    }

    @Test
    fun noSharperImageryNoteShowsOnlyPastZoom14WhereOnlySentinel2Exists() {
        assertFalse(showNoSharperImageryNote(false, defaultList, sentinel2, nairobi, 16.0))
        assertFalse(showNoSharperImageryNote(true, defaultList, sentinel2, nairobi, 14.0))
        assertTrue(showNoSharperImageryNote(true, defaultList, sentinel2, nairobi, 14.1))
        assertTrue(showNoSharperImageryNote(true, defaultList, sentinel2, copenhagen, 15.0))
        assertTrue(showNoSharperImageryNote(true, defaultList, sentinel2, lisbon, 15.0))
        assertTrue(showNoSharperImageryNote(true, defaultList, sentinel2, london, 18.0))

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
                berlin,
                cologne,
                aachen,
                munich,
                nuremberg,
                brussels,
                antwerp,
                warsaw,
                krakow,
                tokyo,
                osaka,
                sydney,
                canberra,
                hamburg,
                bremen,
                stuttgart,
                frankfurt,
                hannover,
                kiel,
                potsdam,
                dresden,
                magdeburg,
                rostock,
                mainz,
                saarbruecken,
                erfurt,
                milan,
                rome,
                venice,
                bolzano,
                helsinki,
                stockholm,
                gothenburg,
                brisbane,
                melbourne,
                hobart,
                toronto,
                saoPaulo,
                rio,
                curitiba,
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
        assertEquals(AerialBorderColor.Black, aerialBorderColorOf(ServerDefaults.POLAND_URL))
        assertEquals(AerialBorderColor.Black, aerialBorderColorOf(ServerDefaults.VENETO_URL))
        assertEquals(AerialBorderColor.White, aerialBorderColorOf(ServerDefaults.USGS_URL))
        assertEquals(AerialBorderColor.White, aerialBorderColorOf(ServerDefaults.FINLAND_MML_URL))
        assertEquals(AerialBorderColor.White, aerialBorderColorOf(ServerDefaults.STOCKHOLM_URL))
        assertEquals(AerialBorderColor.Black, aerialBorderColorOf(ServerDefaults.ACT_URL))
        assertEquals(AerialBorderColor.White, aerialBorderColorOf(ServerDefaults.MELBOURNE_URL))
        assertEquals(AerialBorderColor.White, aerialBorderColorOf(ServerDefaults.SAO_PAULO_URL))
        assertEquals(AerialBorderColor.White, aerialBorderColorOf(ServerDefaults.RIO_URL))
        assertNull(aerialBorderColorOf(ServerDefaults.BERLIN_URL))
        assertNull(aerialBorderColorOf(ServerDefaults.NRW_URL))
        assertNull(aerialBorderColorOf(ServerDefaults.BAVARIA_URL))
        assertNull(aerialBorderColorOf(ServerDefaults.HAMBURG_URL))
        assertNull(aerialBorderColorOf(ServerDefaults.LOMBARDY_URL))
        assertNull(aerialBorderColorOf(ServerDefaults.ITALY_PCN_URL))
        assertNull(aerialBorderColorOf(ServerDefaults.GOTHENBURG_URL))
        assertNull(aerialBorderColorOf(ServerDefaults.QUEENSLAND_URL))
        assertNull(aerialBorderColorOf(ServerDefaults.TASMANIA_URL))
        assertNull(aerialBorderColorOf(ServerDefaults.TORONTO_URL))
        assertNull(aerialBorderColorOf(ServerDefaults.CURITIBA_URL))
        assertNull(aerialBorderColorOf(ServerDefaults.FLANDERS_URL))
        assertNull(aerialBorderColorOf(ServerDefaults.JAPAN_GSI_URL))
        assertNull(aerialBorderColorOf(ServerDefaults.NSW_URL))
        assertNull(aerialBorderColorOf(ServerDefaults.SENTINEL2_URL))
    }

    @Test
    fun satelliteViewBoxesAndFallbackWrapWorldCopyLongitudesAndWideViews() {
        val wrappedAntimeridian = satelliteViewBoxes(SatelliteViewBounds(179.5, 51.5, -179.5, 52.5))
        val unwrappedAntimeridian = satelliteViewBoxes(SatelliteViewBounds(179.5, 51.5, 180.5, 52.5))
        assertEquals(2, unwrappedAntimeridian.size)
        assertEquals(wrappedAntimeridian, unwrappedAntimeridian)
        assertEquals(
            satelliteLayersToDraw(defaultList, sentinel2, wrappedAntimeridian, includeRegional = true),
            satelliteLayersToDraw(defaultList, sentinel2, unwrappedAntimeridian, includeRegional = true),
        )

        val canonicalLucerne = satelliteViewBoxes(SatelliteViewBounds(8.5, 47.0, 8.75, 47.2))
        val eastCopyLucerne = satelliteViewBoxes(SatelliteViewBounds(368.5, 47.0, 368.75, 47.2))
        val westCopyLucerne = satelliteViewBoxes(SatelliteViewBounds(-351.5, 47.0, -351.25, 47.2))
        assertEquals(canonicalLucerne, eastCopyLucerne)
        assertEquals(canonicalLucerne, westCopyLucerne)
        val canonicalLayers = satelliteLayersToDraw(defaultList, sentinel2, canonicalLucerne, includeRegional = true)
        assertEquals(listOf(ServerDefaults.SENTINEL2_URL, ServerDefaults.SWISSTOPO_URL), canonicalLayers.map { it.url })
        assertEquals(canonicalLayers, satelliteLayersToDraw(defaultList, sentinel2, eastCopyLucerne, includeRegional = true))
        assertEquals(canonicalLayers, satelliteLayersToDraw(defaultList, sentinel2, westCopyLucerne, includeRegional = true))

        val wide400 = satelliteViewBoxes(SatelliteViewBounds(-200.0, -85.0, 200.0, 85.0))
        assertEquals(listOf(GeoBox(-180.0, -85.0, 180.0, 85.0)), wide400)

        val canonicalFallback = fallbackSatelliteViewBox(GeoPoint(47.05, 8.3))
        val wrappedFallback = fallbackSatelliteViewBox(47.05, 368.3)
        val negativeWrappedFallback = fallbackSatelliteViewBox(47.05, -351.7)
        assertTrue(abs(wrappedFallback.west - canonicalFallback.west) < 1e-9)
        assertTrue(abs(wrappedFallback.south - canonicalFallback.south) < 1e-9)
        assertTrue(abs(wrappedFallback.east - canonicalFallback.east) < 1e-9)
        assertTrue(abs(wrappedFallback.north - canonicalFallback.north) < 1e-9)
        assertTrue(abs(negativeWrappedFallback.west - canonicalFallback.west) < 1e-9)
        assertTrue(abs(negativeWrappedFallback.south - canonicalFallback.south) < 1e-9)
        assertTrue(abs(negativeWrappedFallback.east - canonicalFallback.east) < 1e-9)
        assertTrue(abs(negativeWrappedFallback.north - canonicalFallback.north) < 1e-9)
        assertEquals(
            satelliteLayersToDraw(defaultList, sentinel2, listOf(canonicalFallback), includeRegional = true),
            satelliteLayersToDraw(defaultList, sentinel2, listOf(wrappedFallback), includeRegional = true),
        )

        val shiftedLucerne = mapPoint(lucerne.lat, lucerne.lon + 360.0)
        assertEquals(
            satelliteCreditsOf(defaultList, sentinel2, lucerne, zoom = 15.0),
            satelliteCreditsOf(defaultList, sentinel2, shiftedLucerne, zoom = 15.0),
        )
        assertFalse(showNoSharperImageryNote(true, defaultList, sentinel2, shiftedLucerne, zoom = 16.0))
    }

    @Test
    fun satelliteDrawLayersDeclareHighDpiTileSizesAndHonorCustomSpecs() {
        val switzerlandView = satelliteViewBoxes(SatelliteViewBounds(8.2, 47.0, 8.4, 47.1))
        val drawn = satelliteLayersToDraw(defaultList, sentinel2, switzerlandView, includeRegional = true)
        assertEquals(2, drawn.size)
        for (layer in drawn) {
            assertEquals(256, layer.declaredTileSize(1f))
            assertEquals(256, layer.declaredTileSize(1.5f))
            assertEquals(128, layer.declaredTileSize(2f))
            assertEquals(128, layer.declaredTileSize(2.625f))
            assertEquals(128, layer.declaredTileSize(3f))
        }
        val customBox = GeoBox(west = 0.0, south = 0.0, east = 1.0, north = 1.0)
        val customRegional =
            ServerEntry(
                "Custom 512px",
                "https://custom.example.org/{z}/{x}/{y}.jpg",
                tile = RasterTileSpec(imageSizePx = 512, minZoom = 11, maxZoom = 17, boxes = listOf(customBox)),
            )
        assertTrue(isRegionalSatellite(customRegional))
        assertEquals(11, satelliteSpecOf(customRegional).minZoom)
        assertEquals(256, satelliteSpecOf(customRegional).declaredTileSize(3f))
    }

    @Test
    fun regionalBoxesCoverEveryRegionalTownFromFiveThousandPeople() {
        val tables =
            listOf(
                ServerDefaults.FLANDERS_URL to
                    listOf(
                        "Maasmechelen" to GeoPoint(50.97, 5.69),
                        "Halle" to GeoPoint(50.73, 4.23),
                        "Lommel" to GeoPoint(51.23, 5.31),
                        "Maaseik" to GeoPoint(51.10, 5.78),
                        "Lanaken" to GeoPoint(50.89, 5.65),
                        "Sint-Genesius-Rode" to GeoPoint(50.75, 4.36),
                        "Sint-Gillis-Waas" to GeoPoint(51.22, 4.12),
                        "Neerpelt" to GeoPoint(51.23, 5.44),
                        "Mechelen-aan-de-Maas" to GeoPoint(50.97, 5.69),
                        "Landen" to GeoPoint(50.75, 5.08),
                        "Assenede" to GeoPoint(51.23, 3.75),
                        "Kinrooi" to GeoPoint(51.15, 5.74),
                        "Eisden" to GeoPoint(50.98, 5.71),
                        "Neeroeteren" to GeoPoint(51.09, 5.70),
                        "Hamont" to GeoPoint(51.25, 5.55),
                        "Galmaarden" to GeoPoint(50.75, 3.97),
                        "Gingelom" to GeoPoint(50.75, 5.13),
                        "Lembeek" to GeoPoint(50.72, 4.22),
                        "Heers" to GeoPoint(50.75, 5.30),
                        "Sint-Laureins" to GeoPoint(51.24, 3.52),
                        "Herne" to GeoPoint(50.72, 4.03),
                        "Buizingen" to GeoPoint(50.74, 4.25),
                        "Kaprijke" to GeoPoint(51.22, 3.62),
                        "Dilsen" to GeoPoint(51.04, 5.72),
                        "Alsemberg" to GeoPoint(50.74, 4.34),
                        "Dworp" to GeoPoint(50.73, 4.30),
                        "Achel" to GeoPoint(51.25, 5.48),
                    ),
                ServerDefaults.BERLIN_URL to
                    listOf(
                        "Heiligensee" to GeoPoint(52.61, 13.25),
                        "Konradshöhe" to GeoPoint(52.59, 13.23),
                    ),
                ServerDefaults.NRW_URL to
                    listOf(
                        "Herzogenrath" to GeoPoint(50.87, 6.09),
                        "Heinsberg" to GeoPoint(51.06, 6.10),
                        "Goch" to GeoPoint(51.68, 6.16),
                        "Geilenkirchen" to GeoPoint(50.97, 6.12),
                        "Übach-Palenberg" to GeoPoint(50.92, 6.12),
                        "Lotte" to GeoPoint(52.28, 7.92),
                        "Monschau" to GeoPoint(50.55, 6.24),
                        "Gangelt" to GeoPoint(50.99, 6.00),
                        "Weeze" to GeoPoint(51.63, 6.20),
                        "Kaldenkirchen" to GeoPoint(51.32, 6.20),
                        "Waldfeucht" to GeoPoint(51.07, 5.99),
                        "Lienen" to GeoPoint(52.15, 7.98),
                        "Blankenheim" to GeoPoint(50.43, 6.65),
                        "Borgholzhausen" to GeoPoint(52.10, 8.30),
                        "Hellenthal" to GeoPoint(50.48, 6.43),
                        "Nettersheim" to GeoPoint(50.49, 6.63),
                        "Simmerath" to GeoPoint(50.60, 6.30),
                        "Pfalzdorf" to GeoPoint(51.71, 6.16),
                        "Kranenburg" to GeoPoint(51.78, 6.02),
                    ),
                ServerDefaults.BAVARIA_URL to
                    listOf(
                        "Neu-Ulm" to GeoPoint(48.39, 10.01),
                        "Memmingen" to GeoPoint(47.98, 10.19),
                        "Senden" to GeoPoint(48.32, 10.04),
                        "Illertissen" to GeoPoint(48.22, 10.10),
                        "Freilassing" to GeoPoint(47.84, 12.98),
                        "Weißenhorn" to GeoPoint(48.31, 10.16),
                        "Vöhringen" to GeoPoint(48.28, 10.08),
                        "Rothenburg ob der Tauber" to GeoPoint(49.38, 10.19),
                        "Ainring" to GeoPoint(47.81, 12.94),
                        "Oberstdorf" to GeoPoint(47.41, 10.28),
                        "Nersingen" to GeoPoint(48.43, 10.12),
                        "Burkardroth" to GeoPoint(50.27, 9.99),
                        "Bad Brückenau" to GeoPoint(50.31, 9.79),
                        "Kahl am Main" to GeoPoint(50.07, 9.01),
                        "Pfaffenhofen an der Roth" to GeoPoint(48.35, 10.16),
                        "Piding" to GeoPoint(47.77, 12.92),
                        "Bischofsheim in der Rhön" to GeoPoint(50.40, 10.01),
                    ),
                ServerDefaults.POLAND_URL to
                    listOf(
                        "Jelenia Góra" to GeoPoint(50.90, 15.73),
                        "Kołobrzeg" to GeoPoint(54.18, 15.58),
                        "Bartoszyce" to GeoPoint(54.25, 20.81),
                        "Hrubieszów" to GeoPoint(50.81, 23.89),
                        "Braniewo" to GeoPoint(54.38, 19.82),
                        "Lidzbark Warmiński" to GeoPoint(54.13, 20.58),
                        "Bogatynia" to GeoPoint(50.91, 14.96),
                        "Cieplice Śląskie Zdrój" to GeoPoint(50.87, 15.68),
                        "Morąg" to GeoPoint(53.92, 19.93),
                        "Pasłęk" to GeoPoint(54.06, 19.66),
                        "Kowary" to GeoPoint(50.79, 15.84),
                        "Dobre Miasto" to GeoPoint(53.99, 20.40),
                        "Trzebiatów" to GeoPoint(54.06, 15.26),
                        "Orneta" to GeoPoint(54.11, 20.13),
                        "Barczewo" to GeoPoint(53.83, 20.69),
                        "Szklarska Poręba" to GeoPoint(50.83, 15.52),
                        "Gryfów Śląski" to GeoPoint(51.03, 15.42),
                        "Piechowice" to GeoPoint(50.85, 15.60),
                        "Terespol" to GeoPoint(52.08, 23.62),
                        "Mysłakowice" to GeoPoint(50.84, 15.78),
                    ),
                ServerDefaults.JAPAN_GSI_URL to
                    listOf(
                        "Ishinomaki" to GeoPoint(38.42, 141.30),
                        "Shiogama" to GeoPoint(38.32, 141.03),
                        "Masuda" to GeoPoint(34.67, 131.85),
                        "Amami" to GeoPoint(28.38, 129.49),
                        "Naze" to GeoPoint(28.37, 129.48),
                        "Higashimatsushima" to GeoPoint(38.41, 141.18),
                        "Nakamura" to GeoPoint(32.98, 132.93),
                        "Gotō" to GeoPoint(32.68, 128.81),
                        "Shimoda" to GeoPoint(32.95, 132.99),
                        "Yamoto" to GeoPoint(38.43, 141.21),
                        "Tsushima" to GeoPoint(34.21, 129.29),
                        "Fukuechō" to GeoPoint(32.70, 128.85),
                        "Mishōhirajō" to GeoPoint(32.96, 132.57),
                        "Sukumo" to GeoPoint(32.93, 132.73),
                        "Shōbudahama" to GeoPoint(38.28, 141.06),
                        "Nishinoomote" to GeoPoint(30.73, 131.00),
                        "Kamigotō" to GeoPoint(32.98, 129.08),
                        "Matsushima" to GeoPoint(38.37, 141.06),
                        "Tosashimizu" to GeoPoint(32.78, 132.96),
                        "Koseda" to GeoPoint(30.39, 130.65),
                        "Tokuwase" to GeoPoint(27.76, 129.03),
                        "Seisui" to GeoPoint(28.14, 129.33),
                        "Satohata" to GeoPoint(38.43, 141.02),
                        "Nōkan" to GeoPoint(30.57, 130.96),
                        "Wadomari" to GeoPoint(27.38, 128.65),
                        "Tsuwano" to GeoPoint(34.47, 131.77),
                        "Akaren" to GeoPoint(28.32, 129.93),
                        "Isen" to GeoPoint(27.68, 128.94),
                        "Miyanoura" to GeoPoint(30.43, 130.57),
                        "Onagawa Chō" to GeoPoint(38.45, 141.45),
                        "Amagi" to GeoPoint(27.82, 128.90),
                        "Okugano" to GeoPoint(34.42, 131.83),
                        "Tatsugō" to GeoPoint(28.45, 129.60),
                        "China" to GeoPoint(27.33, 128.57),
                        "Nakanokami" to GeoPoint(30.41, 130.91),
                        "Chabana" to GeoPoint(27.05, 128.42),
                    ),
                ServerDefaults.NSW_URL to
                    listOf(
                        "Kosciuszko National Park" to GeoPoint(-36.26, 148.48),
                        "Deniliquin" to GeoPoint(-35.53, 144.95),
                        "Moama" to moama,
                        "Barooga" to barooga,
                        "Barham" to barham,
                        "Gol Gol" to golGol,
                        "East Albury" to GeoPoint(-36.08, 146.93),
                        "Corowa" to GeoPoint(-36.00, 146.39),
                    ),
                ServerDefaults.ITALY_PCN_URL to
                    listOf(
                        "Gorizia" to GeoPoint(45.94088, 13.62167),
                        "Monfalcone" to GeoPoint(45.80463, 13.53292),
                        "Domodossola" to GeoPoint(46.11650, 8.29313),
                        "Luino" to GeoPoint(46.00185, 8.74512),
                        "Pantelleria" to GeoPoint(36.82836, 11.94611),
                        "Lampedusa" to GeoPoint(35.50142, 12.60964),
                        "Barletta" to GeoPoint(41.31429, 16.28165),
                        "Livigno" to GeoPoint(46.53630, 10.13350),
                        "Curon Venosta" to GeoPoint(46.80830, 10.54270),
                        "Vipiteno" to GeoPoint(46.89313, 11.42961),
                        "Dumenza" to GeoPoint(46.02088, 8.78674),
                    ),
                ServerDefaults.QUEENSLAND_URL to
                    listOf(
                        "Warwick" to GeoPoint(-28.21901, 152.03438),
                        "Rosenthal Heights" to GeoPoint(-28.24013, 152.01327),
                        "Currumbin Valley" to GeoPoint(-28.20805, 153.39424),
                        "Tallebudgera Valley" to GeoPoint(-28.19270, 153.35489),
                    ),
                ServerDefaults.BADEN_WUERTTEMBERG_URL to
                    listOf(
                        "Weil am Rhein" to GeoPoint(47.59331, 7.62082),
                        "Langenargen" to GeoPoint(47.59858, 9.54163),
                        "Kressbronn am Bodensee" to GeoPoint(47.59760, 9.59707),
                    ),
                ServerDefaults.SCHLESWIG_HOLSTEIN_URL to
                    listOf(
                        "Süderlügum" to GeoPoint(54.87391, 8.91111),
                        "Neukirchen" to GeoPoint(54.86667, 8.73333),
                        "Helgoland" to GeoPoint(54.18143, 7.88630),
                    ),
            )
        for ((url, towns) in tables) {
            val spec = satelliteSpecOf(url)
            for ((name, point) in towns) {
                assertTrue(spec.covers(point), "$url must cover $name ($point)")
                assertFalse(
                    showNoSharperImageryNote(true, defaultList, sentinel2, point, 16.0),
                    "Did not expect 'No sharper imagery here' at $name ($point)",
                )
            }
        }
        // Neighbouring border cities stay outside the widened boxes, and swisstopo/basemap.at stay on top.
        val bwSpec = satelliteSpecOf(ServerDefaults.BADEN_WUERTTEMBERG_URL)
        assertFalse(bwSpec.covers(basel))
        assertFalse(bwSpec.covers(bregenz))
        assertFalse(bwSpec.covers(GeoPoint(47.5656, 9.3787))) // Romanshorn
        val shSpec = satelliteSpecOf(ServerDefaults.SCHLESWIG_HOLSTEIN_URL)
        assertFalse(shSpec.covers(GeoPoint(54.9333, 8.8667))) // Toender
        assertFalse(shSpec.covers(GeoPoint(55.044, 9.417))) // Aabenraa
        assertFalse(shSpec.covers(GeoPoint(54.830, 11.136))) // Nakskov (Lolland, DK)
        val italySpec = satelliteSpecOf(ServerDefaults.ITALY_PCN_URL)
        assertFalse(italySpec.covers(GeoPoint(46.0037, 8.9511))) // Lugano
        assertFalse(italySpec.covers(GeoPoint(46.8499, 9.5329))) // Chur
        assertFalse(italySpec.covers(GeoPoint(43.5081, 16.4402))) // Split
        assertFalse(italySpec.covers(GeoPoint(43.3438, 17.8078))) // Mostar
        assertFalse(italySpec.covers(GeoPoint(42.6507, 18.0944))) // Dubrovnik
        assertFalse(italySpec.covers(GeoPoint(36.8065, 10.1815))) // Tunis

        // Stepped German state boxes exclude neighbouring state metropolises while covering own border towns.
        val lowerSaxony = satelliteSpecOf(ServerDefaults.LOWER_SAXONY_URL)
        assertTrue(lowerSaxony.covers(GeoPoint(51.534, 9.932))) // Goettingen
        assertFalse(lowerSaxony.covers(GeoPoint(51.457, 7.012))) // Essen
        assertFalse(lowerSaxony.covers(dortmund))
        assertFalse(lowerSaxony.covers(muenster))
        assertFalse(lowerSaxony.covers(luebeck))
        val brandenburg = satelliteSpecOf(ServerDefaults.BRANDENBURG_URL)
        assertFalse(brandenburg.covers(magdeburg))
        assertFalse(brandenburg.covers(GeoPoint(51.482, 11.979))) // Halle (Saale)
        val saxonyAnhalt = satelliteSpecOf(ServerDefaults.SAXONY_ANHALT_URL)
        assertTrue(saxonyAnhalt.covers(GeoPoint(51.0, 12.01667))) // Wetterzeube
        assertFalse(saxonyAnhalt.covers(berlin))
        assertFalse(saxonyAnhalt.covers(potsdam))
        assertFalse(saxonyAnhalt.covers(leipzig))
        assertFalse(saxonyAnhalt.covers(erfurt))
        val rlp = satelliteSpecOf(ServerDefaults.RLP_URL)
        assertFalse(rlp.covers(cologne))
        assertFalse(rlp.covers(GeoPoint(50.734, 7.095))) // Bonn
        assertFalse(rlp.covers(GeoPoint(50.875, 8.024))) // Siegen
        assertFalse(rlp.covers(karlsruhe))
        val thuringia = satelliteSpecOf(ServerDefaults.THURINGIA_URL)
        assertFalse(thuringia.covers(leipzig))
        assertFalse(thuringia.covers(GeoPoint(51.482, 11.979))) // Halle (Saale)
        assertFalse(thuringia.covers(GeoPoint(51.534, 9.932))) // Goettingen
    }

    @Test
    fun rewriteBuiltInSatelliteUrlMatchesAllDefaultServersAndIgnoresOthers() {
        val origin = "http://127.0.0.1:18493/sat"
        for (entry in defaultList) {
            val concrete = tileUrl(entry.url, 15, 17142, 11507)
            val rewritten = rewriteBuiltInSatelliteUrl(concrete, "$origin/")
            assertNotNull(rewritten, "expected rewrite for ${entry.name}: $concrete")
            assertTrue(rewritten.startsWith("$origin/"), rewritten)
            assertFalse(rewritten.contains("https://"), rewritten)
        }
        assertNull(rewriteBuiltInSatelliteUrl("https://tiles.openfreemap.org/styles/liberty", origin))
        assertNull(rewriteBuiltInSatelliteUrl("http://127.0.0.1:18493/tiles/1/15/17142/11507.pbf", origin))
        assertNull(rewriteBuiltInSatelliteUrl("https://custom.example.org/sat/15/17142/11507.png", origin))
    }
}
