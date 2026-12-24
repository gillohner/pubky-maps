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
    private val milan = GeoPoint(45.4642, 9.1900)
    private val paris = GeoPoint(48.8566, 2.3522)
    private val strasbourg = GeoPoint(48.5734, 7.7521)
    private val nice = GeoPoint(43.7102, 7.2620)
    private val corsica = GeoPoint(42.0, 9.0)
    private val vienna = GeoPoint(48.2082, 16.3738)
    private val amsterdam = GeoPoint(52.3676, 4.9041)
    private val madrid = GeoPoint(40.4168, -3.7038)
    private val vigo = GeoPoint(42.2406, -8.7207)
    private val lisbon = GeoPoint(38.7223, -9.1393)
    private val canary = GeoPoint(28.1235, -15.4363)
    private val morocco = GeoPoint(34.0331, -5.0003)
    private val nyc = GeoPoint(40.7128, -74.0060)
    private val anch = GeoPoint(61.2181, -149.9003)
    private val honolulu = GeoPoint(21.3069, -157.8583)
    private val mexicoCity = GeoPoint(19.4326, -99.1332)
    private val berlin = GeoPoint(52.5200, 13.4050)
    private val tokyo = GeoPoint(35.6762, 139.6503)

    @Test
    fun swisstopoIsFirstAndSentinel2IsLastFallback() {
        assertEquals(ServerDefaults.SWISSTOPO_URL, defaultList.first().url)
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
        assertFalse(swisstopo.covers(milan))
        assertFalse(swisstopo.covers(berlin))
        assertEquals(12, swisstopo.minZoom)
        assertEquals(20, swisstopo.maxZoom)

        val ign = satelliteSpecOf(ServerDefaults.IGN_FRANCE_URL)
        assertTrue(ign.covers(paris))
        assertTrue(ign.covers(strasbourg))
        assertTrue(ign.covers(nice))
        assertTrue(ign.covers(corsica))
        assertFalse(ign.covers(geneva))
        assertFalse(ign.covers(lausanne))
        assertFalse(ign.covers(bern))
        assertFalse(ign.covers(basel))
        assertFalse(ign.covers(lucerne))
        assertFalse(ign.covers(zurich))
        assertEquals(19, ign.maxZoom)

        val basemapAt = satelliteSpecOf(ServerDefaults.BASEMAP_AT_URL)
        assertTrue(basemapAt.covers(vienna))
        assertFalse(basemapAt.covers(zurich))
        assertFalse(basemapAt.covers(berlin))
        assertEquals(19, basemapAt.maxZoom)

        val pdok = satelliteSpecOf(ServerDefaults.PDOK_NL_URL)
        assertTrue(pdok.covers(amsterdam))
        assertFalse(pdok.covers(paris))
        assertFalse(pdok.covers(berlin))
        assertEquals(19, pdok.maxZoom)

        val pnoa = satelliteSpecOf(ServerDefaults.PNOA_SPAIN_URL)
        assertTrue(pnoa.covers(madrid))
        assertTrue(pnoa.covers(vigo))
        assertTrue(pnoa.covers(canary))
        assertFalse(pnoa.covers(lisbon))
        assertFalse(pnoa.covers(morocco))
        assertEquals(19, pnoa.maxZoom)

        val usgs = satelliteSpecOf(ServerDefaults.USGS_URL)
        assertTrue(usgs.covers(nyc))
        assertTrue(usgs.covers(anch))
        assertTrue(usgs.covers(honolulu))
        assertFalse(usgs.covers(mexicoCity))
        assertFalse(usgs.covers(zurich))
        assertEquals(16, usgs.maxZoom)

        val s2 = satelliteSpecOf(ServerDefaults.SENTINEL2_URL)
        assertFalse(s2.isRegional)
        assertEquals(0, s2.minZoom)
        assertEquals(15, s2.maxZoom)
    }

    @Test
    fun layersDrawBottomToTopSoSwisstopoSitsOnTopOfSentinel2AndOtherCountries() {
        val drawn = satelliteLayersToDraw(defaultList, sentinel2)
        // Sentinel-2 is drawn first (bottom) with no bounding box; swisstopo is drawn last (top).
        assertEquals(ServerDefaults.SENTINEL2_URL, drawn.first().url)
        assertNull(drawn.first().boundingBox)
        assertEquals("satellite", drawn.first().idSuffix)
        assertEquals(ServerDefaults.SWISSTOPO_URL, drawn.last().url)
        assertNotNull(drawn.last().boundingBox)
        assertEquals(12, drawn.last().minZoom)
        assertEquals(20, drawn.last().maxZoom)
        // Every box of multi-box sources (swisstopo: 1, IGN: 4, basemap: 1, PDOK: 1, PNOA: 3, USGS: 4, S2: 1) produces a layer.
        assertEquals(1 + 4 + 1 + 1 + 3 + 4 + 1, drawn.size)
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
        assertEquals(ServerDefaults.SWISSTOPO_URL, drawnFallback.last().url)
        assertTrue(drawnFallback.none { it.url == ServerDefaults.SENTINEL2_URL })
    }

    @Test
    fun regionalProbeTileTargetsInsideSwitzerlandAtMinZoom() {
        val swisstopo = defaultList.first()
        val probe = regionalProbeTile(swisstopo)
        assertNotNull(probe)
        assertEquals(12, probe.first)
        assertNull(regionalProbeTile(sentinel2))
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

        val genevaZ15 = satelliteCreditsOf(defaultList, sentinel2, geneva, zoom = 15.0)
        assertEquals(listOf("© swisstopo", sentinel2.attribution.single().label), genevaZ15.map { it.label })

        val parisZ15 = satelliteCreditsOf(defaultList, sentinel2, paris, zoom = 15.0)
        assertEquals(listOf("© IGN", sentinel2.attribution.single().label), parisZ15.map { it.label })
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
        assertFalse(showNoSharperImageryNote(true, defaultList, sentinel2, lucerne, 16.0))
        assertFalse(showNoSharperImageryNote(true, defaultList, sentinel2, paris, 16.0))
        assertFalse(showNoSharperImageryNote(true, defaultList, sentinel2, vienna, 16.0))
        assertFalse(showNoSharperImageryNote(true, defaultList, sentinel2, amsterdam, 16.0))
        assertFalse(showNoSharperImageryNote(true, defaultList, sentinel2, madrid, 16.0))
        assertFalse(showNoSharperImageryNote(true, defaultList, sentinel2, nyc, 16.0))

        // If user removed swisstopo from Satellite list, Lucerne has only Sentinel-2 -> shows past z14.
        val withoutSwisstopo = defaultList.drop(1)
        assertTrue(showNoSharperImageryNote(true, withoutSwisstopo, sentinel2, lucerne, 15.0))

        // If user replaced Sentinel-2 with a custom global imagery server -> never shows.
        val custom = ServerEntry("Custom global", "https://custom.example.org/{z}/{x}/{y}.jpg")
        assertFalse(showNoSharperImageryNote(true, listOf(custom), custom, berlin, 16.0))
    }
}
