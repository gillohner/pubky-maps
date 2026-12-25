package to.pubky.maps.map

import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import org.maplibre.compose.camera.CameraAnimation
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.net.DefaultNetworkTracker
import to.pubky.maps.net.NetworkKind
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.rideAlpha
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What shows over the map when, how the camera travels, and the credits chip's words. */
class MapChromeTest {
    @Test
    fun emptyMapTapClosesAnOpenPlaceSheetUnlessRoutePlanning() {
        var closed = 0
        assertFalse(closeOnEmptyMapTap(placeOpen = false, routeOpen = false) { closed++ })
        assertEquals(0, closed)

        assertFalse(closeOnEmptyMapTap(placeOpen = true, routeOpen = true) { closed++ })
        assertEquals(0, closed)

        assertTrue(closeOnEmptyMapTap(placeOpen = true, routeOpen = false) { closed++ })
        assertEquals(1, closed)
    }

    @Test
    fun theZoomButtonsShowBySettingAndAlwaysWithAnAssistiveService() {
        assertFalse(zoomButtonsShown(setting = false, assistive = false))
        assertTrue(zoomButtonsShown(setting = true, assistive = false))
        assertTrue(zoomButtonsShown(setting = false, assistive = true))
    }

    @Test
    fun aPlaceInViewIsEasedToANearOneFlownAndAFarOneFlownLonger() {
        val view = DpSize(412.dp, 800.dp)
        assertEquals(CameraTrip.InView, cameraTrip(DpOffset(200.dp, 400.dp), view))
        assertEquals(CameraTrip.InView, cameraTrip(DpOffset(0.dp, 800.dp), view), "on the edge is in view")
        assertEquals(CameraTrip.Near, cameraTrip(DpOffset(-10.dp, 400.dp), view))
        // Three widths from the middle: 206 + 3 x 412.
        assertEquals(CameraTrip.Near, cameraTrip(DpOffset(1442.dp, 400.dp), view))
        assertEquals(CameraTrip.Far, cameraTrip(DpOffset(1443.dp, 400.dp), view))
        assertEquals(CameraTrip.Far, cameraTrip(DpOffset(200.dp, -2801.dp), view))
        assertEquals(CameraTrip.Near, cameraTrip(null, view), "a map that cannot say yet flies the short way")
        assertEquals(CameraTrip.Near, cameraTrip(DpOffset(1.dp, 1.dp), null))
    }

    @Test
    fun eachTripHasItsAnimation() {
        assertEquals(Motion.cameraToPlace, CameraTrip.InView.animation)
        assertEquals(600L, (CameraTrip.Near.animation as CameraAnimation.Fly).duration?.inWholeMilliseconds)
        assertEquals(1200L, (CameraTrip.Far.animation as CameraAnimation.Fly).duration?.inWholeMilliseconds)
    }

    @Test
    fun theChipSaysTheCopyrightCreditsShortAndMapDataSaysEveryCreditOnce() {
        val openFreeMap =
            ServerDefaults.lists
                .mapStyles(darkTheme = false)
                .first()
                .attribution
        assertEquals("©\u00A0OpenMapTiles ©\u00A0OpenStreetMap", creditsChipText(openFreeMap))
        val versaTiles = ServerDefaults.lists.mapStyles(darkTheme = false)[1].attribution
        assertEquals("©\u00A0OpenStreetMap", creditsChipText(versaTiles))
        val own = listOf(AttributionLink("My tiles", "https://tiles.example.org"))
        assertEquals("My tiles", creditsChipText(own), "a style without a © line shows its credits as they are")

        val swisstopo =
            ServerDefaults.lists[to.pubky.maps.config.Service.Satellite]
                .first { it.url == ServerDefaults.SWISSTOPO_URL }
                .attribution
        val usgs =
            ServerDefaults.lists[to.pubky.maps.config.Service.Satellite]
                .first { it.url == ServerDefaults.USGS_URL }
                .attribution
        val sentinel2 =
            ServerDefaults.lists[to.pubky.maps.config.Service.Satellite]
                .last()
                .attribution
        val berlin =
            ServerDefaults.lists[to.pubky.maps.config.Service.Satellite]
                .first { it.url == ServerDefaults.BERLIN_URL }
                .attribution
        val japan =
            ServerDefaults.lists[to.pubky.maps.config.Service.Satellite]
                .first { it.url == ServerDefaults.JAPAN_GSI_URL }
                .attribution
        assertEquals(
            "©\u00A0OpenMapTiles ©\u00A0OpenStreetMap ©\u00A0swisstopo Sentinel-2 by EOX",
            creditsChipText((openFreeMap + swisstopo + sentinel2).distinctBy { it.url }),
        )
        assertEquals(
            "©\u00A0OpenMapTiles ©\u00A0OpenStreetMap ©\u00A0Berlin Sentinel-2 by EOX",
            creditsChipText((openFreeMap + berlin + sentinel2).distinctBy { it.url }),
        )
        assertEquals(
            "©\u00A0OpenMapTiles ©\u00A0OpenStreetMap GSI Japan Sentinel-2 by EOX",
            creditsChipText((openFreeMap + japan + sentinel2).distinctBy { it.url }),
        )
        assertEquals(
            "©\u00A0OpenMapTiles ©\u00A0OpenStreetMap Sentinel-2 by EOX",
            creditsChipText((openFreeMap + sentinel2).distinctBy { it.url }),
        )
        assertEquals(
            "©\u00A0OpenMapTiles ©\u00A0OpenStreetMap USGS Sentinel-2 by EOX",
            creditsChipText((openFreeMap + usgs + sentinel2).distinctBy { it.url }),
        )
        // Every active overlay and terrain fallback shows its short credit on the chip once.
        val mapterhorn = ServerDefaults.lists[to.pubky.maps.config.Service.Terrain][0].attribution
        val awsTerrain = ServerDefaults.lists[to.pubky.maps.config.Service.Terrain][1].attribution
        val transit = ServerDefaults.lists[to.pubky.maps.config.Service.Transit].single().attribution
        val cycling = ServerDefaults.lists[to.pubky.maps.config.Service.Cycling].single().attribution
        val hiking = ServerDefaults.lists[to.pubky.maps.config.Service.Hiking].single().attribution
        val bitcoin = ServerDefaults.lists[to.pubky.maps.config.Service.BtcMap].single().attribution
        val foraging = ServerDefaults.lists[to.pubky.maps.config.Service.OpenMeteo].single().attribution
        val panoramax =
            listOf(
                streetPhotoCredit(
                    to.pubky.maps.place
                        .StreetPhotoTiles("https://panoramax.test/{z}/{x}/{y}.mvt", 15, "https://api.panoramax.xyz"),
                ),
            )
        assertEquals(
            "©\u00A0OpenMapTiles ©\u00A0OpenStreetMap ©\u00A0Mapterhorn",
            creditsChipText(mapCreditsOf(openFreeMap, mapterhorn)),
        )
        assertEquals(
            "©\u00A0OpenMapTiles ©\u00A0OpenStreetMap Terrain Tiles",
            creditsChipText(mapCreditsOf(openFreeMap, awsTerrain)),
        )
        assertEquals(
            "©\u00A0OpenMapTiles ©\u00A0OpenStreetMap OpenRailwayMap",
            creditsChipText(mapCreditsOf(openFreeMap, transit)),
        )
        assertEquals(
            "©\u00A0OpenMapTiles ©\u00A0OpenStreetMap Waymarked Trails",
            creditsChipText(mapCreditsOf(openFreeMap, cycling + hiking)),
        )
        assertEquals(
            "©\u00A0OpenMapTiles ©\u00A0OpenStreetMap Panoramax",
            creditsChipText(mapCreditsOf(openFreeMap, panoramax)),
        )
        assertEquals(
            "©\u00A0OpenMapTiles ©\u00A0OpenStreetMap BTC Map",
            creditsChipText(mapCreditsOf(openFreeMap, bitcoin)),
        )
        assertEquals(
            "©\u00A0OpenMapTiles ©\u00A0OpenStreetMap Open-Meteo",
            creditsChipText(mapCreditsOf(openFreeMap, foraging)),
        )
        assertEquals(
            "©\u00A0OpenStreetMap",
            creditsChipText(mapCreditsOf(own, emptyList(), openStreetMap = true)),
        )
        assertEquals(
            "©\u00A0My tiles ©\u00A0OpenStreetMap",
            creditsChipText(
                mapCreditsOf(
                    listOf(AttributionLink("© My tiles", "https://tiles.example.org")),
                    emptyList(),
                    openStreetMap = true,
                ),
            ),
        )

        val data =
            MapDataUi(
                map = openFreeMap,
                search = listOf(ServerDefaults.photon, ServerDefaults.openStreetMap),
                routing = routeCredits(ServerDefaults.lists, null),
            )
        assertEquals(
            openFreeMap + ServerDefaults.photon + ServerDefaults.fossgisRouting + ServerDefaults.fixTheMap,
            data.links,
        )
        assertEquals(openFreeMap + ServerDefaults.fixTheMap, MapDataUi(openFreeMap).links, "Report a map error is always last")
    }

    @Test
    fun theRidingControlsFadeOverTheSpanBeforeTheSearchBar() {
        assertEquals(1f, rideAlpha(controlsTop = 500, limit = 100, span = 64))
        assertEquals(1f, rideAlpha(controlsTop = 164, limit = 100, span = 64))
        assertEquals(0.5f, rideAlpha(controlsTop = 132, limit = 100, span = 64))
        assertEquals(0f, rideAlpha(controlsTop = 100, limit = 100, span = 64))
        assertEquals(0f, rideAlpha(controlsTop = 40, limit = 100, span = 64))
    }

    @Test
    fun withoutAConnectionIsTheDefaultNetworkLostOrWithoutInternet() {
        val tracker = DefaultNetworkTracker(NetworkKind.None)
        assertFalse(tracker.connected.value)
        tracker.capabilities("wifi", internet = true, unmetered = true)
        assertTrue(tracker.connected.value)
        assertEquals(NetworkKind.Unmetered, tracker.kind.value, "the downloads read the same network")
        tracker.capabilities("wifi", internet = false)
        assertFalse(tracker.connected.value, "a default network that cannot reach the internet")
        assertEquals(NetworkKind.None, tracker.kind.value)
        tracker.capabilities("mobile", internet = true)
        tracker.lost("wifi")
        assertTrue(tracker.connected.value, "the loss of the network before is late news")
        assertEquals(NetworkKind.Metered, tracker.kind.value)
        tracker.lost("mobile")
        assertFalse(tracker.connected.value)
        assertEquals(NetworkKind.None, tracker.kind.value)
    }
}
