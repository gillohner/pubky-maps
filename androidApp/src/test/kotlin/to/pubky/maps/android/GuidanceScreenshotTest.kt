package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.fuel.FuelCountryMeta
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelPriceEntry
import to.pubky.maps.fuel.FuelStation
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.LockedGuidanceContent
import to.pubky.maps.map.MapNotice
import to.pubky.maps.map.PositionTrouble
import to.pubky.maps.map.guidanceNotice
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.CameraKind
import to.pubky.maps.routing.CameraWarning
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.GuidanceHazardReportUi
import to.pubky.maps.routing.GuidanceSearchUi
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.GuidedPlaceCardUi
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteProgress
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStep
import to.pubky.maps.routing.SavedRouteTarget
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.Turn
import to.pubky.maps.search.AlongRoutePlace
import to.pubky.maps.search.AlongRouteState
import to.pubky.maps.search.AlongRouteTile
import to.pubky.maps.search.EveningWindow
import to.pubky.maps.search.OvernightFilters
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchResult
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.isAppDark
import to.pubky.maps.write.HazardKind

/**
 * Screenshots of the map while a route guides the user (phone 412x915 dp, tablet 1280x800 dp, light
 * and dark): the next step's banner on top, the time left and End at the bottom; off the route with a
 * new route to ask for and Re-centre after the user moved the map; arrived; at the largest font (the
 * next step, off the route with Re-centre, and arrived); the voice's switch on, off, and missing where the
 * phone cannot speak.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class GuidanceScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        PhoneLandscape(915, 412),
        Tablet(1280, 800),
    }

    private fun capture(
        name: String,
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        val theme = if (dark) "dark" else "light"
        val variant = if (largeFont) "-large-font" else ""
        val deviceName =
            when (device) {
                Device.Phone -> "phone"
                Device.PhoneLandscape -> "landscape-phone"
                Device.Tablet -> "tablet"
            }
        captureRoboImage(
            filePath = "screenshots/$name$variant-$deviceName-$theme.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = device.widthDp, heightDp = device.heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) {
            ScreenshotTheme { content() }
        }
    }

    private val hb = GeoPoint(47.3779, 8.5403)
    private val kunsthaus = GeoPoint(47.3702, 8.5486)

    // FOSSGIS' route by car from Zürich HB to the Kunsthaus, its steps where they are on the line.
    private val route =
        Route(
            listOf(hb, kunsthaus),
            seconds = 289.373,
            meters = 1401.0,
            steps =
                listOf(
                    RouteStep("Drive north.", Turn.Depart, 35.0, hb, 0),
                    RouteStep("Turn right onto Museumstrasse.", Turn.Right, 52.0, hb, 0),
                    RouteStep("Bear right onto Bahnhofquai.", Turn.SlightRight, 30.0, hb, 0),
                    RouteStep("Keep left to stay on Bahnhofquai.", Turn.KeepLeft, 406.0, hb, 0),
                    RouteStep("Turn left onto Rudolf-Brun-Brücke.", Turn.Left, 329.0, hb, 1),
                    RouteStep("Your destination is on the right.", Turn.Arrive, 0.0, kunsthaus, 1),
                ),
        )

    /** On Bahnhofquai, 150 m before the bridge. */
    private val onTheWay =
        RouteProgress(
            segment = 0,
            along = 530.0,
            offBy = 3.0,
            offRoute = false,
            arrived = false,
            nextStep = 4,
            toNextStep = 150.0,
            metersLeft = 870.0,
            secondsLeft = 180.0,
            ahead = 180.0,
        )

    private fun guidance(
        progress: RouteProgress?,
        following: Boolean = true,
        status: RouteStatus = RouteStatus.Found(route, "https://valhalla1.openstreetmap.de"),
        // On a phone that can speak, the voice's switch is over the bar.
        voice: Boolean? = true,
    ) = GuidanceUi(
        directions = Directions("osm:relation/3768127", kunsthaus, TravelMode.Car, hb, status, guiding = true, progress = progress),
        placeName = "Kunsthaus Zürich",
        arrival = "12:03",
        following = following,
        onRecenter = {},
        onRouteAgain = {},
        onEnd = {},
        voice = voice,
    )

    /** 120 m off the route, the map following the user, the directions [changed]. */
    private fun offRoute(changed: (Directions) -> Directions) =
        guidance(onTheWay.copy(offRoute = true, offBy = 120.0)).let { it.copy(directions = changed(it.directions)) }

    private fun offSavedRoute() = offRoute { it.copy(savedRoute = SavedRouteTarget("Rigi loop", emptyList(), reachedLine = true)) }

    @Composable
    private fun Guiding(
        ui: GuidanceUi,
        missing: Set<ServicePart> = emptySet(),
    ) {
        PlaceholderMap(
            missing = missing,
            guidance = ui,
        )
    }

    @Test
    fun nextStepPhoneLight() = capture("guidance", Device.Phone, dark = false) { Guiding(guidance(onTheWay)) }

    @Test
    fun nextStepPhoneDark() = capture("guidance", Device.Phone, dark = true) { Guiding(guidance(onTheWay)) }

    @Test
    fun nextStepTabletLight() = capture("guidance", Device.Tablet, dark = false) { Guiding(guidance(onTheWay)) }

    @Test
    fun nextStepTabletDark() = capture("guidance", Device.Tablet, dark = true) { Guiding(guidance(onTheWay)) }

    @Test
    fun nextStepLargeFontPhoneLight() = capture("guidance", Device.Phone, dark = false, largeFont = true) { Guiding(guidance(onTheWay)) }

    @Test
    fun nextStepLargeFontPhoneDark() = capture("guidance", Device.Phone, dark = true, largeFont = true) { Guiding(guidance(onTheWay)) }

    /** At the largest font, off the route with the map moved: Re-centre's and End's icons beside their large words. */
    @Test
    fun offRouteLargeFontPhoneLight() =
        capture("guidance-off-route", Device.Phone, dark = false, largeFont = true) {
            Guiding(guidance(onTheWay.copy(offRoute = true, offBy = 120.0), following = false))
        }

    @Test
    fun offRouteLargeFontPhoneDark() =
        capture("guidance-off-route", Device.Phone, dark = true, largeFont = true) {
            Guiding(guidance(onTheWay.copy(offRoute = true, offBy = 120.0), following = false))
        }

    /** The voice switched off: the speaker crossed out, in the control colour instead of the app's. */
    @Test
    fun voiceOffPhoneLight() = capture("guidance-voice-off", Device.Phone, dark = false) { Guiding(guidance(onTheWay, voice = false)) }

    @Test
    fun voiceOffPhoneDark() = capture("guidance-voice-off", Device.Phone, dark = true) { Guiding(guidance(onTheWay, voice = false)) }

    /** A phone without a speech engine or an English voice: no voice switch. */
    @Test
    fun noVoicePhoneLight() = capture("guidance-no-voice", Device.Phone, dark = false) { Guiding(guidance(onTheWay, voice = null)) }

    /** Off the route, the map moved by the user: Find a new route in the banner, Re-centre over the bar. */
    @Test
    fun offRoutePhoneLight() =
        capture("guidance-off-route", Device.Phone, dark = false) {
            Guiding(guidance(onTheWay.copy(offRoute = true, offBy = 120.0), following = false))
        }

    @Test
    fun offRoutePhoneDark() =
        capture("guidance-off-route", Device.Phone, dark = true) {
            Guiding(guidance(onTheWay.copy(offRoute = true, offBy = 120.0), following = false))
        }

    @Test
    fun offRouteTabletLight() =
        capture("guidance-off-route", Device.Tablet, dark = false) {
            Guiding(guidance(onTheWay.copy(offRoute = true, offBy = 120.0), following = false))
        }

    /** Off a saved route: nothing asked by itself, Continue from here takes the route up from the user's place. */
    @Test
    fun savedRouteOffRoutePhoneLight() = capture("guidance-saved-route-off", Device.Phone, dark = false) { Guiding(offSavedRoute()) }

    @Test
    fun savedRouteOffRoutePhoneDark() = capture("guidance-saved-route-off", Device.Phone, dark = true) { Guiding(offSavedRoute()) }

    @Test
    fun savedRouteOffRouteTabletLight() = capture("guidance-saved-route-off", Device.Tablet, dark = false) { Guiding(offSavedRoute()) }

    @Test
    fun savedRouteOffRouteLargeFontPhoneLight() =
        capture("guidance-saved-route-off", Device.Phone, dark = false, largeFont = true) { Guiding(offSavedRoute()) }

    @Test
    fun savedRouteOffRouteLargeFontPhoneDark() =
        capture("guidance-saved-route-off", Device.Phone, dark = true, largeFont = true) { Guiding(offSavedRoute()) }

    /** Only approximate location is allowed: why the map stands still, under the turn, with Allow. */
    @Test
    fun approximateLocationPhoneLight() =
        capture("guidance-approximate-location", Device.Phone, dark = false) {
            Guiding(guidance(onTheWay).copy(positionTrouble = PositionTrouble.Approximate, onFixPosition = {}))
        }

    @Test
    fun approximateLocationLargeFontPhoneDark() =
        capture("guidance-approximate-location", Device.Phone, dark = true, largeFont = true) {
            Guiding(guidance(onTheWay).copy(positionTrouble = PositionTrouble.Approximate, onFixPosition = {}))
        }

    /** In a tunnel, or before the phone has found the satellites. */
    @Test
    fun noSignalPhoneDark() =
        capture("guidance-no-signal", Device.Phone, dark = true) {
            Guiding(guidance(onTheWay).copy(positionTrouble = PositionTrouble.NoSignal))
        }

    /** Estimating position while driving through a tunnel without GPS. */
    @Test
    fun tunnelEstimatedPhoneLight() =
        capture("guidance-tunnel-estimated", Device.Phone, dark = false) {
            Guiding(guidance(onTheWay).copy(positionTrouble = PositionTrouble.TunnelEstimated))
        }

    /** Estimating position while driving through a tunnel in dark theme. */
    @Test
    fun tunnelEstimatedPhoneDark() =
        capture("guidance-tunnel-estimated", Device.Phone, dark = true) {
            Guiding(guidance(onTheWay).copy(positionTrouble = PositionTrouble.TunnelEstimated))
        }

    /** No new route came: why, with Find a new route again, the route still guiding; routing named as missing. */
    @Test
    fun newRouteUnreachablePhoneDark() =
        capture("guidance-unreachable", Device.Phone, dark = true) {
            Guiding(offRoute { it.copy(noNewRoute = RouteStatus.Unreachable) }, missing = setOf(ServicePart.Routing))
        }

    /** Off the route, a new route asked for by itself: the route on the map and what is left of it stay meanwhile. */
    @Test
    fun reroutingPhoneLight() =
        capture("guidance-rerouting", Device.Phone, dark = false) {
            Guiding(offRoute { it.copy(rerouting = true) })
        }

    @Test
    fun reroutingPhoneDark() =
        capture("guidance-rerouting", Device.Phone, dark = true) {
            Guiding(offRoute { it.copy(rerouting = true) })
        }

    @Test
    fun reroutingTabletLight() =
        capture("guidance-rerouting", Device.Tablet, dark = false) {
            Guiding(offRoute { it.copy(rerouting = true) })
        }

    @Test
    fun reroutingTabletDark() =
        capture("guidance-rerouting", Device.Tablet, dark = true) {
            Guiding(offRoute { it.copy(rerouting = true) })
        }

    private val arrived = onTheWay.copy(arrived = true, nextStep = 5, toNextStep = 10.0, metersLeft = 10.0, secondsLeft = 3.0)

    @Test
    fun arrivedPhoneLight() = capture("guidance-arrived", Device.Phone, dark = false) { Guiding(guidance(arrived)) }

    @Test
    fun arrivedPhoneDark() = capture("guidance-arrived", Device.Phone, dark = true) { Guiding(guidance(arrived)) }

    @Test
    fun arrivedTabletLight() = capture("guidance-arrived", Device.Tablet, dark = false) { Guiding(guidance(arrived)) }

    @Test
    fun arrivedTabletDark() = capture("guidance-arrived", Device.Tablet, dark = true) { Guiding(guidance(arrived)) }

    @Test
    fun arrivedLargeFontPhoneLight() =
        capture("guidance-arrived", Device.Phone, dark = false, largeFont = true) { Guiding(guidance(arrived)) }

    @Test
    fun arrivedLargeFontPhoneDark() =
        capture("guidance-arrived", Device.Phone, dark = true, largeFont = true) { Guiding(guidance(arrived)) }

    private val stopArrived =
        GuidanceUi(
            directions =
                Directions(
                    "osm:relation/3768127",
                    kunsthaus,
                    TravelMode.Car,
                    hb,
                    RouteFixtures.multiStopFound,
                    stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2),
                    guiding = true,
                    progress = onTheWay.copy(arrived = false, nextStep = 2, toNextStep = 10.0, metersLeft = 1_630.0, secondsLeft = 360.0),
                ),
            placeName = RouteFixtures.PLACE_NAME,
            arrival = "12:09",
            following = true,
            onRecenter = {},
            onRouteAgain = {},
            onEnd = {},
            voice = true,
        )

    @Test
    fun stopArrivedPhoneLight() = capture("guidance-stop-arrived", Device.Phone, dark = false) { Guiding(stopArrived) }

    @Test
    fun stopArrivedPhoneDark() = capture("guidance-stop-arrived", Device.Phone, dark = true) { Guiding(stopArrived) }

    @Test
    fun stopArrivedTabletLight() = capture("guidance-stop-arrived", Device.Tablet, dark = false) { Guiding(stopArrived) }

    @Test
    fun stopArrivedTabletDark() = capture("guidance-stop-arrived", Device.Tablet, dark = true) { Guiding(stopArrived) }

    private val withStops =
        guidance(onTheWay).let {
            it.copy(
                directions = it.directions.copy(stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2)),
                onSearchAlongRoute = {},
                onSkipNextStop = {},
                onRemoveStop = {},
            )
        }

    @Test
    fun guidanceWithStopsPhoneLight() = capture("guidance-stops", Device.Phone, dark = false) { Guiding(withStops) }

    @Test
    fun guidanceWithStopsPhoneDark() = capture("guidance-stops", Device.Phone, dark = true) { Guiding(withStops) }

    @Test
    fun guidanceWithStopsTabletLight() = capture("guidance-stops", Device.Tablet, dark = false) { Guiding(withStops) }

    @Test
    fun guidanceWithStopsTabletDark() = capture("guidance-stops", Device.Tablet, dark = true) { Guiding(withStops) }

    @Test
    fun guidanceWithStopsLargeFontPhoneLight() =
        capture("guidance-stops", Device.Phone, dark = false, largeFont = true) { Guiding(withStops) }

    private val searchTilesUi =
        guidance(onTheWay).copy(
            onSearchAlongRoute = {},
            alongRouteSearch =
                GuidanceSearchUi(
                    state = AlongRouteState(open = true),
                    onClose = {},
                    onBackToTiles = {},
                    onPickTile = {},
                    onSubmitQuery = {},
                    onPickPlace = {},
                    onVoiceSearch = {},
                ),
        )

    @Test
    fun guidanceSearchTilesPhoneLight() = capture("guidance-search-tiles", Device.Phone, dark = false) { Guiding(searchTilesUi) }

    @Test
    fun guidanceSearchTilesPhoneDark() = capture("guidance-search-tiles", Device.Phone, dark = true) { Guiding(searchTilesUi) }

    @Test
    fun guidanceSearchTilesTabletLight() = capture("guidance-search-tiles", Device.Tablet, dark = false) { Guiding(searchTilesUi) }

    @Test
    fun guidanceSearchTilesTabletDark() = capture("guidance-search-tiles", Device.Tablet, dark = true) { Guiding(searchTilesUi) }

    @Test
    fun guidanceSearchTilesLargeFontPhoneLight() =
        capture("guidance-search-tiles", Device.Phone, dark = false, largeFont = true) { Guiding(searchTilesUi) }

    private val searchResultsUi =
        guidance(onTheWay).copy(
            onSearchAlongRoute = {},
            alongRouteSearch =
                GuidanceSearchUi(
                    state =
                        AlongRouteState(
                            open = true,
                            query = "Coffee",
                            activeTile = AlongRouteTile.Coffee,
                            results =
                                listOf(
                                    AlongRoutePlace(
                                        result =
                                            SearchResult(
                                                place =
                                                    PlaceRef(
                                                        uri = "osm:node/201",
                                                        name = "Café Odeon",
                                                        point = GeoPoint(47.3720, 8.5450),
                                                        osm = OsmId(OsmType.Node, 201),
                                                        source = PlaceSource.Photon,
                                                        category = "Café",
                                                        address = "Limmatquai 2",
                                                    ),
                                                kind = PlaceKind.Cafe,
                                            ),
                                        detourMeters = 180.0,
                                        alongMeters = 600.0,
                                        detourSeconds = 240.0,
                                    ),
                                    AlongRoutePlace(
                                        result =
                                            SearchResult(
                                                place =
                                                    PlaceRef(
                                                        uri = "osm:node/202",
                                                        name = "Balthazar Café",
                                                        point = GeoPoint(47.3730, 8.5460),
                                                        osm = OsmId(OsmType.Node, 202),
                                                        source = PlaceSource.Photon,
                                                        category = "Café",
                                                        address = "Niederdorfstrasse 14",
                                                    ),
                                                kind = PlaceKind.Cafe,
                                            ),
                                        detourMeters = 420.0,
                                        alongMeters = 900.0,
                                        detourSeconds = 360.0,
                                    ),
                                ),
                        ),
                    onClose = {},
                    onBackToTiles = {},
                    onPickTile = {},
                    onSubmitQuery = {},
                    onPickPlace = {},
                ),
        )

    @Test
    fun guidanceSearchResultsPhoneLight() = capture("guidance-search-results", Device.Phone, dark = false) { Guiding(searchResultsUi) }

    @Test
    fun guidanceSearchResultsPhoneDark() = capture("guidance-search-results", Device.Phone, dark = true) { Guiding(searchResultsUi) }

    @Test
    fun guidanceSearchResultsTabletLight() = capture("guidance-search-results", Device.Tablet, dark = false) { Guiding(searchResultsUi) }

    @Test
    fun guidanceSearchResultsTabletDark() = capture("guidance-search-results", Device.Tablet, dark = true) { Guiding(searchResultsUi) }

    private val overnightAlongResultsUi =
        guidance(onTheWay).copy(
            onSearchAlongRoute = {},
            alongRouteSearch =
                GuidanceSearchUi(
                    state =
                        AlongRouteState(
                            open = true,
                            query = "Overnight",
                            activeTile = AlongRouteTile.Overnight,
                            overnightFilters = OvernightFilters(free = true, noCampsites = true),
                            offersOvernightFilter = true,
                            offersNoCampsitesFilter = true,
                            results =
                                listOf(
                                    AlongRoutePlace(
                                        result =
                                            SearchResult(
                                                place =
                                                    PlaceRef(
                                                        uri = "osm:node/501",
                                                        name = "Stellplatz Donaubad",
                                                        point = GeoPoint(47.3720, 8.5450),
                                                        osm = OsmId(OsmType.Node, 501),
                                                        source = PlaceSource.Map,
                                                        category = "Caravan site",
                                                        facts =
                                                            mapOf(
                                                                "tourism" to "caravan_site",
                                                                "fee" to "no",
                                                                "power_supply" to "yes",
                                                                "water_point" to "yes",
                                                                "sanitary_dump_station" to "yes",
                                                            ),
                                                    ),
                                                osmDetails =
                                                    OsmDetails.from(
                                                        mapOf(
                                                            "tourism" to "caravan_site",
                                                            "fee" to "no",
                                                            "power_supply" to "yes",
                                                            "water_point" to "yes",
                                                            "sanitary_dump_station" to "yes",
                                                        ),
                                                    ),
                                                kind = PlaceKind.CaravanSite,
                                            ),
                                        detourMeters = 180.0,
                                        alongMeters = 2_400.0,
                                        detourSeconds = 120.0,
                                    ),
                                ),
                        ),
                    onClose = {},
                    onBackToTiles = {},
                    onPickTile = {},
                    onSubmitQuery = {},
                    onPickPlace = {},
                ),
        )

    @Test
    fun guidanceAlongRouteOvernightPhoneLight() =
        capture("guidance-along-route-overnight", Device.Phone, dark = false) { Guiding(overnightAlongResultsUi) }

    @Test
    fun guidanceAlongRouteOvernightPhoneDark() =
        capture("guidance-along-route-overnight", Device.Phone, dark = true) { Guiding(overnightAlongResultsUi) }

    @Test
    fun guidanceAlongRouteOvernightTabletLight() =
        capture("guidance-along-route-overnight", Device.Tablet, dark = false) { Guiding(overnightAlongResultsUi) }

    @Test
    fun guidanceAlongRouteOvernightTabletDark() =
        capture("guidance-along-route-overnight", Device.Tablet, dark = true) { Guiding(overnightAlongResultsUi) }

    // "Near 20:00" picked: the campsites around where the route is at 20:00, told from the driver.
    private val overnightEveningUi =
        overnightAlongResultsUi.copy(
            alongRouteSearch =
                overnightAlongResultsUi.alongRouteSearch!!.let { search ->
                    search.copy(
                        state =
                            search.state.copy(
                                overnightFilters = OvernightFilters(free = true),
                                eveningWindow =
                                    EveningWindow(
                                        hour = 20,
                                        targetAlong = 318_000.0,
                                        startAlong = 303_000.0,
                                        endAlong = 333_000.0,
                                        aheadMeters = 318_000.0,
                                    ),
                                nearEvening = true,
                                results =
                                    search.state.results.map { place ->
                                        place.copy(alongMeters = 316_400.0, detourSeconds = 240.0)
                                    },
                            ),
                    )
                },
        )

    @Test
    fun guidanceAlongRouteOvernightEveningPhoneLight() =
        capture("guidance-along-route-overnight-evening", Device.Phone, dark = false) { Guiding(overnightEveningUi) }

    @Test
    fun guidanceAlongRouteOvernightEveningPhoneDark() =
        capture("guidance-along-route-overnight-evening", Device.Phone, dark = true) { Guiding(overnightEveningUi) }

    @Test
    fun guidanceAlongRouteOvernightEveningTabletLight() =
        capture("guidance-along-route-overnight-evening", Device.Tablet, dark = false) { Guiding(overnightEveningUi) }

    @Test
    fun guidanceAlongRouteOvernightEveningTabletDark() =
        capture("guidance-along-route-overnight-evening", Device.Tablet, dark = true) { Guiding(overnightEveningUi) }

    private val plannedOvernightEveningUi =
        overnightEveningUi.alongRouteSearch!!.copy(hasTileSheet = false)

    @Test
    fun plannedAlongRouteOvernightEveningPhoneLight() =
        capture("route-planned-overnight-evening", Device.Phone, dark = false) {
            RouteScreen(RouteFixtures.ui(), plannedAlongSearch = plannedOvernightEveningUi)
        }

    @Test
    fun plannedAlongRouteOvernightEveningPhoneDark() =
        capture("route-planned-overnight-evening", Device.Phone, dark = true) {
            RouteScreen(RouteFixtures.ui(), plannedAlongSearch = plannedOvernightEveningUi)
        }

    @Test
    fun plannedAlongRouteOvernightEveningTabletLight() =
        capture("route-planned-overnight-evening", Device.Tablet, dark = false) {
            RouteScreen(RouteFixtures.ui(), plannedAlongSearch = plannedOvernightEveningUi)
        }

    @Test
    fun plannedAlongRouteOvernightEveningTabletDark() =
        capture("route-planned-overnight-evening", Device.Tablet, dark = true) {
            RouteScreen(RouteFixtures.ui(), plannedAlongSearch = plannedOvernightEveningUi)
        }

    @Test
    fun guidanceSearchTilesLandscapePhoneLight() =
        capture("guidance-search-tiles", Device.PhoneLandscape, dark = false) {
            Guiding(
                searchTilesUi.copy(
                    directions = searchTilesUi.directions.copy(stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2)),
                    onSkipNextStop = {},
                    onRemoveStop = {},
                    guidedPlace =
                        GuidedPlaceCardUi(
                            name = "Migros Central",
                            detail = "Supermarket · 180 m",
                            canAddStop = true,
                            onAddStop = {},
                            onClose = {},
                        ),
                ),
            )
        }

    private val tappedPlaceUi =
        guidance(onTheWay).copy(
            onSearchAlongRoute = {},
            guidedPlace =
                GuidedPlaceCardUi(
                    name = "Migros Central",
                    detail = "Supermarket · 180 m",
                    canAddStop = true,
                    onAddStop = {},
                    onClose = {},
                ),
        )

    @Test
    fun guidanceTappedPlacePhoneLight() = capture("guidance-tapped-place", Device.Phone, dark = false) { Guiding(tappedPlaceUi) }

    @Test
    fun guidanceTappedPlacePhoneDark() = capture("guidance-tapped-place", Device.Phone, dark = true) { Guiding(tappedPlaceUi) }

    @Test
    fun guidanceTappedPlaceTabletLight() = capture("guidance-tapped-place", Device.Tablet, dark = false) { Guiding(tappedPlaceUi) }

    @Test
    fun guidanceTappedPlaceTabletDark() = capture("guidance-tapped-place", Device.Tablet, dark = true) { Guiding(tappedPlaceUi) }

    @Test
    fun guidanceTappedPlaceLargeFontPhoneLight() =
        capture("guidance-tapped-place", Device.Phone, dark = false, largeFont = true) { Guiding(tappedPlaceUi) }

    @Test
    fun guidanceTappedPlaceLargeFontPhoneDark() =
        capture("guidance-tapped-place", Device.Phone, dark = true, largeFont = true) { Guiding(tappedPlaceUi) }

    private val searchFuelUi =
        guidance(onTheWay).copy(
            onSearchAlongRoute = {},
            alongRouteSearch =
                GuidanceSearchUi(
                    state =
                        AlongRouteState(
                            open = true,
                            query = "Fuel",
                            activeTile = AlongRouteTile.Fuel,
                            sortByCheapest = true,
                            availableFuelGrades = listOf(FuelGrade.Diesel, FuelGrade.Petrol95),
                            activeFuelGrade = FuelGrade.Diesel,
                            results =
                                listOf(
                                    AlongRoutePlace(
                                        result =
                                            SearchResult(
                                                place =
                                                    PlaceRef(
                                                        uri = "osm:node/301",
                                                        name = "Eni Station",
                                                        point = GeoPoint(45.464, 9.190),
                                                        osm = OsmId(OsmType.Node, 301),
                                                        source = PlaceSource.Map,
                                                        category = "Petrol station",
                                                        address = "Corso Buenos Aires 14",
                                                    ),
                                                kind = PlaceKind.Fuel,
                                                fuelPrices =
                                                    FuelStationPrices(
                                                        FuelStation(
                                                            "it301",
                                                            "it",
                                                            45.464,
                                                            9.190,
                                                            brand = "Eni",
                                                            prices =
                                                                listOf(
                                                                    FuelPriceEntry(FuelGrade.Diesel, 1.679, selfServe = true),
                                                                    FuelPriceEntry(FuelGrade.Petrol95, 1.789, selfServe = true),
                                                                ),
                                                        ),
                                                        FuelCountryMeta(
                                                            country = "it",
                                                            sourceName = "MIMIT Osservaprezzi Carburanti",
                                                            sourceUrl = "https://carburanti.mise.gov.it/",
                                                            rhythmHours = 36,
                                                            priceRhythmHours = 168,
                                                            fetchedAt = 1_796_996_400L,
                                                            file = "it.json.gz",
                                                        ),
                                                    ),
                                            ),
                                        detourMeters = 120.0,
                                        alongMeters = 850.0,
                                        detourSeconds = 180.0,
                                        fuelPrices =
                                            FuelStationPrices(
                                                FuelStation(
                                                    "it301",
                                                    "it",
                                                    45.464,
                                                    9.190,
                                                    brand = "Eni",
                                                    prices =
                                                        listOf(
                                                            FuelPriceEntry(FuelGrade.Diesel, 1.679, selfServe = true),
                                                            FuelPriceEntry(FuelGrade.Petrol95, 1.789, selfServe = true),
                                                        ),
                                                ),
                                                FuelCountryMeta(
                                                    country = "it",
                                                    sourceName = "MIMIT Osservaprezzi Carburanti",
                                                    sourceUrl = "https://carburanti.mise.gov.it/",
                                                    rhythmHours = 36,
                                                    priceRhythmHours = 168,
                                                    fetchedAt = 1_796_996_400L,
                                                    file = "it.json.gz",
                                                ),
                                            ),
                                    ),
                                    AlongRoutePlace(
                                        result =
                                            SearchResult(
                                                place =
                                                    PlaceRef(
                                                        uri = "fuel:it:it302",
                                                        name = "Q8 Easy",
                                                        point = GeoPoint(45.470, 9.200),
                                                        osm = null,
                                                        source = PlaceSource.FuelPrice,
                                                        category = "Petrol station",
                                                        address = "Via Padova 82",
                                                    ),
                                                kind = PlaceKind.Fuel,
                                                fuelPrices =
                                                    FuelStationPrices(
                                                        FuelStation(
                                                            "it302",
                                                            "it",
                                                            45.470,
                                                            9.200,
                                                            brand = "Q8",
                                                            prices =
                                                                listOf(
                                                                    FuelPriceEntry(FuelGrade.Diesel, 1.729, selfServe = true),
                                                                ),
                                                        ),
                                                        FuelCountryMeta(
                                                            country = "it",
                                                            sourceName = "MIMIT Osservaprezzi Carburanti",
                                                            sourceUrl = "https://carburanti.mise.gov.it/",
                                                            rhythmHours = 36,
                                                            priceRhythmHours = 168,
                                                            fetchedAt = 1_796_996_400L,
                                                            file = "it.json.gz",
                                                        ),
                                                    ),
                                            ),
                                        detourMeters = 280.0,
                                        alongMeters = 1_400.0,
                                        detourSeconds = 240.0,
                                        fuelPrices =
                                            FuelStationPrices(
                                                FuelStation(
                                                    "it302",
                                                    "it",
                                                    45.470,
                                                    9.200,
                                                    brand = "Q8",
                                                    prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 1.729, selfServe = true)),
                                                ),
                                                FuelCountryMeta(
                                                    country = "it",
                                                    sourceName = "MIMIT Osservaprezzi Carburanti",
                                                    sourceUrl = "https://carburanti.mise.gov.it/",
                                                    rhythmHours = 36,
                                                    priceRhythmHours = 168,
                                                    fetchedAt = 1_796_996_400L,
                                                    file = "it.json.gz",
                                                ),
                                            ),
                                    ),
                                ),
                        ),
                    onClose = {},
                    onBackToTiles = {},
                    onPickTile = {},
                    onSubmitQuery = {},
                    onPickPlace = {},
                ),
        )

    @Test
    fun guidanceSearchFuelPhoneLight() = capture("guidance-search-fuel", Device.Phone, dark = false) { Guiding(searchFuelUi) }

    @Test
    fun guidanceSearchFuelPhoneDark() = capture("guidance-search-fuel", Device.Phone, dark = true) { Guiding(searchFuelUi) }

    @Test
    fun guidanceSearchFuelTabletLight() = capture("guidance-search-fuel", Device.Tablet, dark = false) { Guiding(searchFuelUi) }

    @Test
    fun guidanceSearchFuelTabletDark() = capture("guidance-search-fuel", Device.Tablet, dark = true) { Guiding(searchFuelUi) }

    @Test
    fun guidanceSearchFuelLargeFontPhoneLight() =
        capture("guidance-search-fuel", Device.Phone, dark = false, largeFont = true) { Guiding(searchFuelUi) }

    @Test
    fun guidanceSearchFuelLandscapePhoneLight() =
        capture("guidance-search-fuel", Device.PhoneLandscape, dark = false) { Guiding(searchFuelUi) }

    private val searchPickedUi =
        searchFuelUi.copy(
            alongRouteSearch =
                searchFuelUi.alongRouteSearch!!.let { search ->
                    search.copy(state = search.state.copy(selectedUri = "osm:node/301"))
                },
        )

    @Test
    fun guidanceSearchPickedPhoneLight() = capture("guidance-search-picked", Device.Phone, dark = false) { Guiding(searchPickedUi) }

    @Test
    fun guidanceSearchPickedPhoneDark() = capture("guidance-search-picked", Device.Phone, dark = true) { Guiding(searchPickedUi) }

    @Test
    fun guidanceSearchPickedTabletLight() = capture("guidance-search-picked", Device.Tablet, dark = false) { Guiding(searchPickedUi) }

    @Test
    fun guidanceSearchPickedTabletDark() = capture("guidance-search-picked", Device.Tablet, dark = true) { Guiding(searchPickedUi) }

    @Test
    fun guidanceSearchPickedLargeFontPhoneLight() =
        capture("guidance-search-picked", Device.Phone, dark = false, largeFont = true) { Guiding(searchPickedUi) }

    private val lockedUi =
        GuidanceUi(
            directions =
                Directions(
                    "osm:relation/3768127",
                    kunsthaus,
                    TravelMode.Car,
                    hb,
                    RouteFixtures.multiStopFound,
                    stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2),
                    guiding = true,
                    progress = onTheWay,
                ),
            placeName = RouteFixtures.PLACE_NAME,
            arrival = "12:05",
            following = false,
            onRecenter = {},
            onRouteAgain = {},
            onEnd = {},
            voice = true,
        )

    @Composable
    private fun LockedGuidance(
        ui: GuidanceUi,
        notice: MapNotice? = null,
    ) {
        LockedGuidanceContent(
            guidance = ui,
            attribution =
                ServerDefaults.lists
                    .mapStyles(darkTheme = isAppDark)
                    .first()
                    .attribution,
            notice = notice,
        ) {
            PlaceholderMapBox()
        }
    }

    @Test
    fun lockedPhoneLight() = capture("guidance-locked", Device.Phone, dark = false) { LockedGuidance(lockedUi) }

    @Test
    fun lockedPhoneDark() = capture("guidance-locked", Device.Phone, dark = true) { LockedGuidance(lockedUi) }

    private val lockedTunnelNotice =
        guidanceNotice(
            offline = false,
            missing = emptySet(),
            dismissedParts = emptySet(),
            trouble = PositionTrouble.TunnelEstimated,
            troubleFixable = false,
        )

    @Test
    fun lockedTunnelEstimatedPhoneLight() =
        capture("guidance-locked-tunnel-estimated", Device.Phone, dark = false) {
            LockedGuidance(
                lockedUi.copy(
                    directions = lockedUi.directions.copy(tunnelEstimated = true, positionEstimated = true),
                    following = true,
                    positionTrouble = PositionTrouble.TunnelEstimated,
                ),
                notice = lockedTunnelNotice,
            )
        }

    @Test
    fun lockedTunnelEstimatedPhoneDark() =
        capture("guidance-locked-tunnel-estimated", Device.Phone, dark = true) {
            LockedGuidance(
                lockedUi.copy(
                    directions = lockedUi.directions.copy(tunnelEstimated = true, positionEstimated = true),
                    following = true,
                    positionTrouble = PositionTrouble.TunnelEstimated,
                ),
                notice = lockedTunnelNotice,
            )
        }

    @Test
    fun lockedLandscapePhoneLight() = capture("guidance-locked", Device.PhoneLandscape, dark = false) { LockedGuidance(lockedUi) }

    @Test
    fun lockedLandscapePhoneDark() = capture("guidance-locked", Device.PhoneLandscape, dark = true) { LockedGuidance(lockedUi) }

    @Test
    fun lockedTabletLight() = capture("guidance-locked", Device.Tablet, dark = false) { LockedGuidance(lockedUi) }

    @Test
    fun lockedTabletDark() = capture("guidance-locked", Device.Tablet, dark = true) { LockedGuidance(lockedUi) }

    private fun cameraWarningGuidance(warning: CameraWarning): GuidanceUi =
        guidance(onTheWay).let {
            it.copy(directions = it.directions.copy(cameraWarning = warning))
        }

    private val speedCamWarning =
        CameraWarning(
            key = "cam:Speed:800",
            kind = CameraKind.Speed,
            metersAhead = 250.0,
            maxSpeed = 50,
        )

    private val avgSpeedZoneWarning =
        CameraWarning(
            key = "cam:AverageSpeed:900",
            kind = CameraKind.AverageSpeed,
            metersAhead = 1_400.0,
            maxSpeed = 80,
            inZone = true,
        )

    @Test
    fun cameraWarningPhoneLight() =
        capture("guidance-camera-warning", Device.Phone, dark = false) {
            Guiding(cameraWarningGuidance(speedCamWarning))
        }

    @Test
    fun cameraWarningPhoneDark() =
        capture("guidance-camera-warning", Device.Phone, dark = true) {
            Guiding(cameraWarningGuidance(speedCamWarning))
        }

    @Test
    fun cameraWarningLargeFontPhoneLight() =
        capture("guidance-camera-warning", Device.Phone, dark = false, largeFont = true) {
            Guiding(cameraWarningGuidance(speedCamWarning))
        }

    @Test
    fun cameraWarningTabletLight() =
        capture("guidance-camera-warning", Device.Tablet, dark = false) {
            Guiding(cameraWarningGuidance(speedCamWarning))
        }

    @Test
    fun cameraWarningTabletDark() =
        capture("guidance-camera-warning", Device.Tablet, dark = true) {
            Guiding(cameraWarningGuidance(speedCamWarning))
        }

    @Test
    fun averageSpeedZonePhoneLight() =
        capture("guidance-average-speed", Device.Phone, dark = false) {
            Guiding(cameraWarningGuidance(avgSpeedZoneWarning))
        }

    @Test
    fun averageSpeedZonePhoneDark() =
        capture("guidance-average-speed", Device.Phone, dark = true) {
            Guiding(cameraWarningGuidance(avgSpeedZoneWarning))
        }

    // Report hazard: the button on top of the map buttons, its card in the bar's place under the banner.
    private fun reportCard(
        picked: HazardKind? = null,
        unavailable: String? = null,
    ) = GuidanceHazardReportUi(
        point = if (unavailable == null) GeoPoint(47.37689, 8.54169) else null,
        unavailable = unavailable,
        heading = 180,
        allowedKinds = HazardKind.visibleFor(allowSpeedCameras = true, allowPolice = true),
        picked = picked,
        canPost = true,
        onPickKind = {},
        onNoteChange = {},
        onConfirmOther = {},
        onBackToPicker = {},
        onPost = {},
        onDismiss = {},
    )

    private fun reporting(card: GuidanceHazardReportUi?) =
        guidance(onTheWay).copy(
            onSearchAlongRoute = {},
            onReportHazard = if (card == null) ({}) else null,
            reportHazard = card,
        )

    @Test
    fun reportButtonPhoneLight() = capture("guidance-hazard-button", Device.Phone, dark = false) { Guiding(reporting(null)) }

    @Test
    fun reportButtonPhoneDark() = capture("guidance-hazard-button", Device.Phone, dark = true) { Guiding(reporting(null)) }

    // At 200 % with the banner and the stops card: Report stays on top of the buttons, clear of End.
    @Test
    fun reportButtonLargeFontPhoneLight() =
        capture("guidance-hazard-button", Device.Phone, dark = false, largeFont = true) { Guiding(withStops.copy(onReportHazard = {})) }

    @Test
    fun reportButtonLargeFontPhoneDark() =
        capture("guidance-hazard-button", Device.Phone, dark = true, largeFont = true) { Guiding(withStops.copy(onReportHazard = {})) }

    @Test
    fun reportButtonTabletLight() = capture("guidance-hazard-button", Device.Tablet, dark = false) { Guiding(reporting(null)) }

    @Test
    fun hazardPickerPhoneLight() = capture("guidance-hazard-picker", Device.Phone, dark = false) { Guiding(reporting(reportCard())) }

    @Test
    fun hazardPickerPhoneDark() = capture("guidance-hazard-picker", Device.Phone, dark = true) { Guiding(reporting(reportCard())) }

    @Test
    fun hazardPickerTabletLight() = capture("guidance-hazard-picker", Device.Tablet, dark = false) { Guiding(reporting(reportCard())) }

    @Test
    fun hazardPickerTabletDark() = capture("guidance-hazard-picker", Device.Tablet, dark = true) { Guiding(reporting(reportCard())) }

    @Test
    fun hazardPickerLargeFontPhoneLight() =
        capture("guidance-hazard-picker", Device.Phone, dark = false, largeFont = true) { Guiding(reporting(reportCard())) }

    @Test
    fun hazardPickerLargeFontPhoneDark() =
        capture("guidance-hazard-picker", Device.Phone, dark = true, largeFont = true) { Guiding(reporting(reportCard())) }

    @Test
    fun hazardConfirmPhoneLight() =
        capture("guidance-hazard-confirm", Device.Phone, dark = false) { Guiding(reporting(reportCard(HazardKind.Obstacle))) }

    @Test
    fun hazardConfirmPhoneDark() =
        capture("guidance-hazard-confirm", Device.Phone, dark = true) { Guiding(reporting(reportCard(HazardKind.Obstacle))) }

    @Test
    fun hazardConfirmTabletLight() =
        capture("guidance-hazard-confirm", Device.Tablet, dark = false) { Guiding(reporting(reportCard(HazardKind.Obstacle))) }

    @Test
    fun hazardConfirmTabletDark() =
        capture("guidance-hazard-confirm", Device.Tablet, dark = true) { Guiding(reporting(reportCard(HazardKind.Obstacle))) }

    @Test
    fun hazardConfirmLargeFontPhoneLight() =
        capture("guidance-hazard-confirm", Device.Phone, dark = false, largeFont = true) {
            Guiding(reporting(reportCard(HazardKind.Obstacle)))
        }

    @Test
    fun hazardUnavailablePhoneLight() =
        capture("guidance-hazard-unavailable", Device.Phone, dark = false) {
            Guiding(
                reporting(reportCard(unavailable = "Your position is estimated right now. Report the hazard once GPS finds you again.")),
            )
        }

    @Test
    fun hazardUnavailablePhoneDark() =
        capture("guidance-hazard-unavailable", Device.Phone, dark = true) {
            Guiding(
                reporting(reportCard(unavailable = "Your position is estimated right now. Report the hazard once GPS finds you again.")),
            )
        }

    @Test
    fun reportButtonTabletDark() = capture("guidance-hazard-button", Device.Tablet, dark = true) { Guiding(reporting(null)) }

    @Test
    fun hazardUnavailableTabletLight() =
        capture("guidance-hazard-unavailable", Device.Tablet, dark = false) {
            Guiding(reporting(reportCard(unavailable = "No fresh GPS position yet. Try again once GPS finds you.")))
        }

    @Test
    fun hazardUnavailableTabletDark() =
        capture("guidance-hazard-unavailable", Device.Tablet, dark = true) {
            Guiding(reporting(reportCard(unavailable = "No fresh GPS position yet. Try again once GPS finds you.")))
        }
}
