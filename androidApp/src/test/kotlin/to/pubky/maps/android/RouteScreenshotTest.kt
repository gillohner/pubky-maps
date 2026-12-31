package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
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
import to.pubky.maps.config.EmissionClass
import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.StartSearch
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.CameraKind
import to.pubky.maps.routing.EmissionZone
import to.pubky.maps.routing.EmissionZoneSeverity
import to.pubky.maps.routing.NoLocationReason
import to.pubky.maps.routing.NoRouteReason
import to.pubky.maps.routing.RouteCamera
import to.pubky.maps.routing.RouteCameras
import to.pubky.maps.routing.RouteEmissionBypass
import to.pubky.maps.routing.RouteEmissionZoneDetail
import to.pubky.maps.routing.RouteEmissionZoneWarning
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.ZoneCrossing
import to.pubky.maps.search.RecentSearch
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.SheetStop

/**
 * Screenshots of route planning (phone 412x915 dp, tablet 1280x800 dp, light and dark, and the
 * largest font): the route panel in the search bar's place and the route in the sheet (the side
 * panel on a tablet) for a found route, its steps, a step shown on the map, a route back and one from
 * a chosen start, a route being asked for, and each thing that can stand in a route's way; the search
 * for one of the route's ends.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class RouteScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        SplitPhone(280, 640),
        SmallPhone(360, 780),
        Phone(412, 915),
        LandscapePhone(800, 360),
        Tablet(1280, 800),
    }

    private fun capture(
        name: String,
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
        rtl: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        val theme = if (dark) "dark" else "light"
        val variant = (if (largeFont) "-large-font" else "") + (if (rtl) "-rtl" else "")
        captureRoboImage(
            filePath = "screenshots/$name$variant-${device.name.lowercase()}-$theme.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = device.widthDp, heightDp = device.heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) {
            CompositionLocalProvider(LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                ScreenshotTheme { content() }
            }
        }
    }

    private val found = RouteFixtures.ui()
    private val back = RouteFixtures.ui(RouteFixtures.directions(mode = TravelMode.Walk, reversed = true))
    private val fromStart = RouteFixtures.ui(RouteFixtures.directions(mode = TravelMode.Bike, from = RouteFixtures.hotel))
    private val stepShown = RouteFixtures.ui(RouteFixtures.directions(shownStep = 4))
    private val finding = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.Finding, TravelMode.Walk))
    private val locating = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.Locating))
    private val locationOff = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.NoLocation(NoLocationReason.LocationOff)))
    private val accessOff = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.NoLocation(NoLocationReason.AccessOff)))
    private val unreachable = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.Unreachable))
    private val offlineMode = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.Unreachable), offlineMode = true)
    private val tooFar = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.NoRoute(NoRouteReason.TooFar), TravelMode.Walk))

    /** A destination whose name does not fit beside "Your location": the ends go on two lines. */
    private val longName =
        RouteFixtures.page.copy(
            place = RouteFixtures.place.copy(name = "Schweizerisches Nationalmuseum, Landesmuseum Zürich"),
        )

    @Test
    fun foundPhoneLight() = capture("route-plan", Device.Phone, dark = false) { RouteScreen(found) }

    @Test
    fun foundPhoneDark() = capture("route-plan", Device.Phone, dark = true) { RouteScreen(found) }

    @Test
    fun foundTabletLight() = capture("route-plan", Device.Tablet, dark = false) { RouteScreen(found) }

    @Test
    fun foundTabletDark() = capture("route-plan", Device.Tablet, dark = true) { RouteScreen(found) }

    @Test
    fun foundLargeFontPhoneLight() = capture("route-plan", Device.Phone, dark = false, largeFont = true) { RouteScreen(found) }

    @Test
    fun foundLargeFontPhoneDark() = capture("route-plan", Device.Phone, dark = true, largeFont = true) { RouteScreen(found) }

    private val transitSelected = RouteFixtures.ui(RouteFixtures.directions(RouteStatus.Finding, TravelMode.Transit))

    @Test
    fun transitModeSplitPhoneLight() = capture("route-plan-transit", Device.SplitPhone, dark = false) { RouteScreen(transitSelected) }

    @Test
    fun transitModeLargeFontSplitPhoneLight() =
        capture("route-plan-transit", Device.SplitPhone, dark = false, largeFont = true) { RouteScreen(transitSelected) }

    @Test
    fun transitModeLargeFontSmallPhoneLight() =
        capture("route-plan-transit", Device.SmallPhone, dark = false, largeFont = true) { RouteScreen(transitSelected) }

    @Test
    fun longNamePhoneLight() = capture("route-plan-long-name", Device.Phone, dark = false) { RouteScreen(found, page = longName) }

    @Test
    fun stepsPhoneLight() = capture("route-plan-steps", Device.Phone, dark = false) { RouteScreen(found, SheetStop.Half) }

    @Test
    fun stepsPhoneDark() = capture("route-plan-steps", Device.Phone, dark = true) { RouteScreen(found, SheetStop.Half) }

    @Test
    fun stepsFullPhoneLight() = capture("route-plan-steps-full", Device.Phone, dark = false) { RouteScreen(found, SheetStop.Full) }

    @Test
    fun stepsFullLargeFontPhoneLight() =
        capture("route-plan-steps-full", Device.Phone, dark = false, largeFont = true) { RouteScreen(found, SheetStop.Full) }

    @Test
    fun stepShownPhoneLight() = capture("route-plan-step", Device.Phone, dark = false) { RouteScreen(stepShown) }

    @Test
    fun stepShownPhoneDark() = capture("route-plan-step", Device.Phone, dark = true) { RouteScreen(stepShown) }

    @Test
    fun stepShownLargeFontPhoneLight() = capture("route-plan-step", Device.Phone, dark = false, largeFont = true) { RouteScreen(stepShown) }

    @Test
    fun stepShownTabletLight() = capture("route-plan-step", Device.Tablet, dark = false) { RouteScreen(stepShown) }

    @Test
    fun stepShownTabletDark() = capture("route-plan-step", Device.Tablet, dark = true) { RouteScreen(stepShown) }

    @Test
    fun backPhoneLight() = capture("route-plan-back", Device.Phone, dark = false) { RouteScreen(back) }

    @Test
    fun backPhoneDark() = capture("route-plan-back", Device.Phone, dark = true) { RouteScreen(back) }

    @Test
    fun backTabletLight() = capture("route-plan-back", Device.Tablet, dark = false) { RouteScreen(back) }

    /** Right to left the tabs run Walk, Bike, Car from the left: the line is under Walk, the left-hand tab. */
    @Test
    fun backRtlPhoneLight() = capture("route-plan-back", Device.Phone, dark = false, rtl = true) { RouteScreen(back) }

    @Test
    fun fromStartPhoneLight() = capture("route-plan-from-start", Device.Phone, dark = false) { RouteScreen(fromStart) }

    @Test
    fun fromStartPhoneDark() = capture("route-plan-from-start", Device.Phone, dark = true) { RouteScreen(fromStart) }

    @Test
    fun fromStartTabletDark() = capture("route-plan-from-start", Device.Tablet, dark = true) { RouteScreen(fromStart) }

    @Test
    fun findingPhoneLight() = capture("route-plan-finding", Device.Phone, dark = false) { RouteScreen(finding) }

    @Test
    fun findingPhoneDark() = capture("route-plan-finding", Device.Phone, dark = true) { RouteScreen(finding) }

    @Test
    fun findingTabletLight() = capture("route-plan-finding", Device.Tablet, dark = false) { RouteScreen(finding) }

    /** Asked for with the sheet raised: grey rows hold the steps' place, so the sheet keeps its stops. */
    @Test
    fun findingStepsPhoneLight() = capture("route-plan-finding-steps", Device.Phone, dark = false) { RouteScreen(finding, SheetStop.Half) }

    @Test
    fun findingStepsPhoneDark() = capture("route-plan-finding-steps", Device.Phone, dark = true) { RouteScreen(finding, SheetStop.Half) }

    @Test
    fun locatingPhoneLight() = capture("route-plan-locating", Device.Phone, dark = false) { RouteScreen(locating) }

    @Test
    fun locationOffPhoneLight() = capture("route-plan-location-off", Device.Phone, dark = false) { RouteScreen(locationOff) }

    @Test
    fun locationOffPhoneDark() = capture("route-plan-location-off", Device.Phone, dark = true) { RouteScreen(locationOff) }

    @Test
    fun locationOffTabletLight() = capture("route-plan-location-off", Device.Tablet, dark = false) { RouteScreen(locationOff) }

    @Test
    fun locationOffLargeFontPhoneLight() =
        capture("route-plan-location-off", Device.Phone, dark = false, largeFont = true) { RouteScreen(locationOff) }

    @Test
    fun accessOffPhoneLight() = capture("route-plan-access-off", Device.Phone, dark = false) { RouteScreen(accessOff) }

    @Test
    fun unreachablePhoneLight() = capture("route-plan-unreachable", Device.Phone, dark = false) { RouteScreen(unreachable) }

    @Test
    fun unreachablePhoneDark() = capture("route-plan-unreachable", Device.Phone, dark = true) { RouteScreen(unreachable) }

    @Test
    fun unreachableTabletDark() = capture("route-plan-unreachable", Device.Tablet, dark = true) { RouteScreen(unreachable) }

    @Test
    fun offlineModePhoneLight() = capture("route-plan-offline-mode", Device.Phone, dark = false) { RouteScreen(offlineMode) }

    @Test
    fun offlineModePhoneDark() = capture("route-plan-offline-mode", Device.Phone, dark = true) { RouteScreen(offlineMode) }

    @Test
    fun offlineModeLargeFontPhoneLight() =
        capture("route-plan-offline-mode", Device.Phone, dark = false, largeFont = true) { RouteScreen(offlineMode) }

    @Test
    fun tooFarPhoneLight() = capture("route-plan-too-far", Device.Phone, dark = false) { RouteScreen(tooFar) }

    /** The search for the start of a route from a chosen start: the bar says what it picks, Your location is the way back. */
    private val startSearch =
        StartSearch(
            MapSearch(
                SearchState(mode = SearchMode.Editing),
                recents =
                    listOf(
                        RecentSearch(
                            "hb",
                            PlaceRef(
                                "osm:node/7",
                                "Zürich HB",
                                RouteFixtures.hb,
                                osm = null,
                                source = PlaceSource.Photon,
                                address = "Bahnhofplatz, 8001 Zürich",
                                category = "Railway station",
                            ),
                        ),
                        RecentSearch("cafe schober", null),
                    ),
                userLocation = null,
                actions = SearchActions(onOpenSaved = {}),
            ),
            hint = "Choose start",
            onYourLocation = {},
            onChooseOnMap = {},
        )

    @Test
    fun startSearchPhoneLight() =
        capture("route-start-search", Device.Phone, dark = false) { RouteScreen(fromStart, startSearch = startSearch) }

    @Test
    fun startSearchPhoneDark() =
        capture("route-start-search", Device.Phone, dark = true) { RouteScreen(fromStart, startSearch = startSearch) }

    @Test
    fun startSearchTabletLight() =
        capture("route-start-search", Device.Tablet, dark = false) { RouteScreen(fromStart, startSearch = startSearch) }

    @Test
    fun startSearchTabletDark() =
        capture("route-start-search", Device.Tablet, dark = true) { RouteScreen(fromStart, startSearch = startSearch) }

    @Test
    fun startSearchLargeFontPhoneLight() =
        capture("route-start-search", Device.Phone, dark = false, largeFont = true) { RouteScreen(fromStart, startSearch = startSearch) }

    private val addStopOvernightSearch =
        startSearch.copy(
            hint = "Add stop",
            onYourLocation = null,
            onOvernightNearEvening = {},
        )

    @Test
    fun addStopOvernightPhoneLight() =
        capture("route-add-stop-overnight", Device.Phone, dark = false) { RouteScreen(found, startSearch = addStopOvernightSearch) }

    @Test
    fun addStopOvernightPhoneDark() =
        capture("route-add-stop-overnight", Device.Phone, dark = true) { RouteScreen(found, startSearch = addStopOvernightSearch) }

    @Test
    fun addStopOvernightTabletLight() =
        capture("route-add-stop-overnight", Device.Tablet, dark = false) { RouteScreen(found, startSearch = addStopOvernightSearch) }

    @Test
    fun addStopOvernightTabletDark() =
        capture("route-add-stop-overnight", Device.Tablet, dark = true) { RouteScreen(found, startSearch = addStopOvernightSearch) }

    @Test
    fun addStopOvernightLargeFontPhoneLight() =
        capture("route-add-stop-overnight", Device.Phone, dark = false, largeFont = true) {
            RouteScreen(found, startSearch = addStopOvernightSearch)
        }

    private val withStops =
        RouteFixtures.ui(
            RouteFixtures.directions(
                status = RouteFixtures.multiStopFound,
                stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2),
            ),
            arrival = "12:09",
            legArrivals = listOf("12:03", "12:07", "12:09"),
        )

    @Test
    fun withStopsPhoneLight() = capture("route-plan-stops", Device.Phone, dark = false) { RouteScreen(withStops) }

    @Test
    fun withStopsPhoneDark() = capture("route-plan-stops", Device.Phone, dark = true) { RouteScreen(withStops) }

    @Test
    fun withStopsTabletLight() = capture("route-plan-stops", Device.Tablet, dark = false) { RouteScreen(withStops) }

    @Test
    fun withStopsTabletDark() = capture("route-plan-stops", Device.Tablet, dark = true) { RouteScreen(withStops) }

    @Test
    fun withStopsStepsPhoneLight() =
        capture("route-plan-stops-steps", Device.Phone, dark = false) { RouteScreen(withStops, SheetStop.Half) }

    @Test
    fun withStopsStepsLargeFontPhoneLight() =
        capture("route-plan-stops-steps", Device.Phone, dark = false, largeFont = true) { RouteScreen(withStops, SheetStop.Full) }

    @Test
    fun withStopsLargeFontPhoneLight() =
        capture("route-plan-stops", Device.Phone, dark = false, largeFont = true) { RouteScreen(withStops) }

    @Test
    fun withStopsLargeFontPhoneDark() = capture("route-plan-stops", Device.Phone, dark = true, largeFont = true) { RouteScreen(withStops) }

    @Test
    fun withStopsLandscapePhoneLight() = capture("route-plan-stops", Device.LandscapePhone, dark = false) { RouteScreen(withStops) }

    private val withThreeStops =
        RouteFixtures.ui(
            RouteFixtures.directions(
                status = RouteFixtures.multiStopFound,
                stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2, RouteFixtures.stop3),
            ),
            arrival = "12:09",
            legArrivals = listOf("12:03", "12:07", "12:09"),
        )

    @Test
    fun withThreeStopsPhoneLight() = capture("route-plan-best-order", Device.Phone, dark = false) { RouteScreen(withThreeStops) }

    @Test
    fun withThreeStopsPhoneDark() = capture("route-plan-best-order", Device.Phone, dark = true) { RouteScreen(withThreeStops) }

    @Test
    fun withThreeStopsTabletLight() = capture("route-plan-best-order", Device.Tablet, dark = false) { RouteScreen(withThreeStops) }

    @Test
    fun withThreeStopsTabletDark() = capture("route-plan-best-order", Device.Tablet, dark = true) { RouteScreen(withThreeStops) }

    @Test
    fun withThreeStopsLargeFontPhoneLight() =
        capture("route-plan-best-order", Device.Phone, dark = false, largeFont = true) { RouteScreen(withThreeStops) }

    @Test
    fun placeAddStopPhoneLight() =
        capture("place-add-stop", Device.Phone, dark = false) { RouteScreen(route = null, onAddStopToRoute = {}) }

    @Test
    fun placeAddStopPhoneDark() = capture("place-add-stop", Device.Phone, dark = true) { RouteScreen(route = null, onAddStopToRoute = {}) }

    @Test
    fun placeAddStopTabletLight() =
        capture("place-add-stop", Device.Tablet, dark = false) { RouteScreen(route = null, onAddStopToRoute = {}) }

    @Test
    fun placeAddStopTabletDark() =
        capture("place-add-stop", Device.Tablet, dark = true) { RouteScreen(route = null, onAddStopToRoute = {}) }

    @Test
    fun placeAddStopLargeFontPhoneLight() =
        capture("place-add-stop", Device.Phone, dark = false, largeFont = true) {
            RouteScreen(route = null, onAddStopToRoute = {})
        }

    private val tallVehicleRoute =
        RouteFixtures.ui(
            RouteFixtures
                .directions(mode = TravelMode.Car)
                .copy(vehicle = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 3.2)),
        )

    @Test
    fun vehicleLimitsPhoneLight() = capture("route-plan-vehicle", Device.Phone, dark = false) { RouteScreen(tallVehicleRoute) }

    @Test
    fun vehicleLimitsPhoneDark() = capture("route-plan-vehicle", Device.Phone, dark = true) { RouteScreen(tallVehicleRoute) }

    @Test
    fun vehicleLimitsTabletLight() = capture("route-plan-vehicle", Device.Tablet, dark = false) { RouteScreen(tallVehicleRoute) }

    @Test
    fun vehicleLimitsTabletDark() = capture("route-plan-vehicle", Device.Tablet, dark = true) { RouteScreen(tallVehicleRoute) }

    @Test
    fun vehicleLimitsLargeFontPhoneLight() =
        capture("route-plan-vehicle", Device.Phone, dark = false, largeFont = true) { RouteScreen(tallVehicleRoute) }

    private val vignetteCarRoute =
        RouteFixtures.ui(
            RouteFixtures
                .directions(
                    status =
                        RouteStatus.Found(
                            RouteFixtures.route.copy(
                                steps =
                                    RouteFixtures.steps.mapIndexed { index, step ->
                                        if (index == 1) step.copy(toll = true) else step
                                    },
                                hasToll = true,
                            ),
                            "https://valhalla1.openstreetmap.de",
                        ),
                    mode = TravelMode.Car,
                ).copy(
                    routeCountries = setOf("CH"),
                    tolledCountries = setOf("CH"),
                    nonVignetteTollSteps = emptySet(),
                ),
        )

    @Test
    fun vignetteCarPhoneLight() = capture("route-plan-vignette", Device.Phone, dark = false) { RouteScreen(vignetteCarRoute) }

    @Test
    fun vignetteCarPhoneDark() = capture("route-plan-vignette", Device.Phone, dark = true) { RouteScreen(vignetteCarRoute) }

    @Test
    fun vignetteCarTabletLight() = capture("route-plan-vignette", Device.Tablet, dark = false) { RouteScreen(vignetteCarRoute) }

    @Test
    fun vignetteCarTabletDark() = capture("route-plan-vignette", Device.Tablet, dark = true) { RouteScreen(vignetteCarRoute) }

    private val tolledVehicleRoute =
        RouteFixtures.ui(
            RouteFixtures
                .directions(
                    status =
                        RouteStatus.Found(
                            RouteFixtures.route.copy(
                                steps =
                                    RouteFixtures.steps.mapIndexed { index, step ->
                                        if (index == 1) step.copy(toll = true) else step
                                    },
                                hasToll = true,
                            ),
                            "https://valhalla1.openstreetmap.de",
                        ),
                    mode = TravelMode.Car,
                ).copy(
                    vehicle = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 3.2, weightTonnes = 4.2, avoidTolls = true),
                    routeCountries = setOf("CH"),
                    tolledCountries = setOf("CH"),
                    nonVignetteTollSteps = emptySet(),
                ),
        )

    @Test
    fun vehicleTollPhoneLight() = capture("route-plan-toll", Device.Phone, dark = false) { RouteScreen(tolledVehicleRoute) }

    @Test
    fun vehicleTollPhoneDark() = capture("route-plan-toll", Device.Phone, dark = true) { RouteScreen(tolledVehicleRoute) }

    @Test
    fun vehicleTollTabletLight() = capture("route-plan-toll", Device.Tablet, dark = false) { RouteScreen(tolledVehicleRoute) }

    @Test
    fun vehicleTollTabletDark() = capture("route-plan-toll", Device.Tablet, dark = true) { RouteScreen(tolledVehicleRoute) }

    @Test
    fun vehicleTollLargeFontPhoneLight() =
        capture("route-plan-toll", Device.Phone, dark = false, largeFont = true) { RouteScreen(tolledVehicleRoute) }

    private val avoidCostRoute =
        RouteFixtures.ui(
            RouteFixtures
                .directions(
                    status =
                        RouteStatus.Found(
                            RouteFixtures.route.copy(seconds = 21_486.0, meters = 426_000.0),
                            "https://valhalla1.openstreetmap.de",
                        ),
                    mode = TravelMode.Car,
                ).copy(
                    vehicle = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 3.2, avoidTolls = true),
                    avoidBaselineSeconds = 12_276.0,
                ),
        )

    @Test
    fun avoidCostPhoneLight() = capture("route-plan-avoid-cost", Device.Phone, dark = false) { RouteScreen(avoidCostRoute) }

    @Test
    fun avoidCostPhoneDark() = capture("route-plan-avoid-cost", Device.Phone, dark = true) { RouteScreen(avoidCostRoute) }

    @Test
    fun avoidCostTabletLight() = capture("route-plan-avoid-cost", Device.Tablet, dark = false) { RouteScreen(avoidCostRoute) }

    @Test
    fun avoidCostTabletDark() = capture("route-plan-avoid-cost", Device.Tablet, dark = true) { RouteScreen(avoidCostRoute) }

    @Test
    fun avoidCostLargeFontPhoneLight() =
        capture("route-plan-avoid-cost", Device.Phone, dark = false, largeFont = true) { RouteScreen(avoidCostRoute) }

    private val lezRoute =
        RouteFixtures.ui(
            RouteFixtures
                .directions(mode = TravelMode.Car)
                .copy(
                    vehicle = VehicleProfile(fuelOrPlug = "fuel:diesel", emissionClass = EmissionClass.Euro4),
                    emissionZones =
                        listOf(
                            RouteEmissionZoneWarning(
                                severity = EmissionZoneSeverity.Blocked,
                                line = "Munich: diesel below Euro 5 not allowed",
                                details =
                                    listOf(
                                        RouteEmissionZoneDetail(
                                            zone =
                                                EmissionZone(
                                                    id = "osm:r4016166",
                                                    country = "DE",
                                                    name = "Umweltzone München",
                                                    isToll = false,
                                                    unknownRule = false,
                                                    vanOnly = false,
                                                    zeroEmissionOnly = false,
                                                    chargeNonCompliantOnly = false,
                                                    dieselMinEuro = 5,
                                                    petrolMinEuro = null,
                                                    otherMinEuro = null,
                                                    sticker = "de_green",
                                                    weightMinTonnes = null,
                                                    charge = "",
                                                    hours = "24/7",
                                                    validFrom = "",
                                                    validTo = "",
                                                    source = "Umweltbundesamt + OpenStreetMap",
                                                    checkedDate = "2026-12-29",
                                                    url = "https://stadt.muenchen.de/infos/umweltzone-muenchen.html",
                                                    ruleNote = "Green sticker required; diesel Euro 5 or better",
                                                ),
                                            shortName = "Munich",
                                            crossing = ZoneCrossing.EndsInZone,
                                            severity = EmissionZoneSeverity.Blocked,
                                            ruleText = "Green sticker required; diesel Euro 5 or better",
                                            hoursText = "24/7",
                                            outOfHours = false,
                                            needsEmissionClassAction = false,
                                        ),
                                    ),
                                needsEmissionClassAction = false,
                            ),
                        ),
                ),
        )

    @Test
    fun lezPhoneLight() = capture("route-plan-lez", Device.Phone, dark = false) { RouteScreen(lezRoute) }

    @Test
    fun lezPhoneDark() = capture("route-plan-lez", Device.Phone, dark = true) { RouteScreen(lezRoute) }

    @Test
    fun lezTabletLight() = capture("route-plan-lez", Device.Tablet, dark = false) { RouteScreen(lezRoute) }

    @Test
    fun lezTabletDark() = capture("route-plan-lez", Device.Tablet, dark = true) { RouteScreen(lezRoute) }

    @Test
    fun lezLargeFontPhoneLight() = capture("route-plan-lez", Device.Phone, dark = false, largeFont = true) { RouteScreen(lezRoute) }

    private val lezBypassRoute =
        RouteFixtures
            .ui(
                RouteFixtures.directions(mode = TravelMode.Car).copy(
                    emissionBypass =
                        RouteEmissionBypass(
                            avoidedZoneNames = listOf("Berlin"),
                            extraSeconds = 900.0,
                            taken = true,
                            directRouteIndex = 0,
                            bypassRouteIndex = 1,
                        ),
                ),
            ).copy(onUseDirectRoute = {})

    @Test
    fun lezBypassPhoneLight() = capture("route-plan-lez-bypass", Device.Phone, dark = false) { RouteScreen(lezBypassRoute) }

    @Test
    fun lezBypassPhoneDark() = capture("route-plan-lez-bypass", Device.Phone, dark = true) { RouteScreen(lezBypassRoute) }

    @Test
    fun lezBypassTabletLight() = capture("route-plan-lez-bypass", Device.Tablet, dark = false) { RouteScreen(lezBypassRoute) }

    @Test
    fun lezBypassLargeFontPhoneLight() =
        capture("route-plan-lez-bypass", Device.Phone, dark = false, largeFont = true) {
            RouteScreen(lezBypassRoute)
        }

    private val lezDetourOfferedRoute =
        lezRoute.copy(
            directions =
                lezRoute.directions.copy(
                    emissionBypass =
                        RouteEmissionBypass(
                            avoidedZoneNames = listOf("Munich"),
                            extraSeconds = 2_100.0,
                            taken = false,
                            directRouteIndex = 0,
                            bypassRouteIndex = 1,
                        ),
                ),
            onUseEmissionBypass = {},
            onParkAndRide = {},
        )

    @Test
    fun lezDetourOfferedPhoneLight() =
        capture("route-plan-lez-detour-offered", Device.Phone, dark = false) {
            RouteScreen(lezDetourOfferedRoute)
        }

    @Test
    fun lezDetourOfferedPhoneDark() =
        capture("route-plan-lez-detour-offered", Device.Phone, dark = true) { RouteScreen(lezDetourOfferedRoute) }

    // The route panel's camera line; which cameras a route gets and the country rules are RouteCamerasTest's.
    private val camerasRoute =
        RouteFixtures.ui(
            RouteFixtures
                .directions(mode = TravelMode.Car)
                .copy(
                    cameras =
                        RouteCameras(
                            cameras =
                                listOf(
                                    RouteCamera(CameraKind.Speed, GeoPoint(52.52, 13.40), 1_200.0),
                                    RouteCamera(CameraKind.Speed, GeoPoint(52.51, 13.38), 3_400.0),
                                    RouteCamera(CameraKind.RedLight, GeoPoint(52.50, 13.36), 5_100.0),
                                ),
                            dangerZones = 0,
                        ),
                ),
        )

    @Test
    fun camerasPhoneLight() = capture("route-plan-cameras", Device.Phone, dark = false) { RouteScreen(camerasRoute) }

    @Test
    fun camerasPhoneDark() = capture("route-plan-cameras", Device.Phone, dark = true) { RouteScreen(camerasRoute) }

    @Test
    fun camerasTabletLight() = capture("route-plan-cameras", Device.Tablet, dark = false) { RouteScreen(camerasRoute) }

    @Test
    fun camerasTabletDark() = capture("route-plan-cameras", Device.Tablet, dark = true) { RouteScreen(camerasRoute) }
}
