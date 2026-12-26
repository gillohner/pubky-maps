package to.pubky.maps.android

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.DpRect
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OpenInAction
import to.pubky.maps.map.MapDataUi
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.map.StartSearch
import to.pubky.maps.map.routeCredits
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.title
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteLeg
import to.pubky.maps.routing.RoutePanel
import to.pubky.maps.routing.RouteStart
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStep
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.Turn
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.status.ServicePart
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.ui.SheetStop

/** What the route planning tests share: FOSSGIS' route by car from Zürich HB to the Kunsthaus, and the screen around it. */
internal object RouteFixtures {
    val hb = GeoPoint(47.3779, 8.5403)
    val kunsthaus = GeoPoint(47.3702, 8.5486)
    const val PLACE_NAME = "Kunsthaus Zürich"

    val place =
        PlaceRef(
            uri = "osm:relation/3768127",
            name = PLACE_NAME,
            point = kunsthaus,
            osm = null,
            source = PlaceSource.Map,
            category = "Museum",
        )
    val page = PlacePageState(place, loading = emptySet())

    /** Wednesday noon in Zürich, as UTC so the tests do not depend on the machine's zone. */
    val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = "850 m",
        )

    val steps =
        listOf(
            RouteStep("Drive north.", Turn.Depart, 35.0, hb, 0),
            RouteStep("Turn right onto Museumstrasse.", Turn.Right, 52.0, GeoPoint(47.3785, 8.5410), 0),
            RouteStep("Bear right onto Bahnhofquai.", Turn.SlightRight, 30.0, GeoPoint(47.3783, 8.5420), 0),
            RouteStep("Keep left to stay on Bahnhofquai.", Turn.KeepLeft, 406.0, GeoPoint(47.3780, 8.5425), 0),
            RouteStep("Turn left onto Rudolf-Brun-Brücke.", Turn.Left, 329.0, GeoPoint(47.3745, 8.5425), 0),
            RouteStep("Turn right onto Seilergraben.", Turn.Right, 205.0, GeoPoint(47.3745, 8.5460), 0),
            RouteStep("Bear right onto Hirschengraben.", Turn.SlightRight, 262.0, GeoPoint(47.3730, 8.5470), 0),
            RouteStep("Bear right onto Heimplatz.", Turn.SlightRight, 81.0, GeoPoint(47.3708, 8.5480), 0),
            RouteStep("Your destination is on the right.", Turn.Arrive, 0.0, kunsthaus, 1),
        )
    val route = Route(listOf(hb, kunsthaus), seconds = 289.373, meters = 1401.0, steps = steps)
    val found = RouteStatus.Found(route, "https://valhalla1.openstreetmap.de")

    /** The start chosen on another page: Hotel Adler, by the lake. */
    val hotel = RouteStart("osm:node/9", GeoPoint(47.3667, 8.5450), "Hotel Adler")

    /** Two intermediate stops and a two-leg route for multi-stop UI and screenshot tests. */
    val stop1 = RouteStop("osm:node/21", GeoPoint(47.3748, 8.5435), "Central")
    val stop2 = RouteStop("osm:node/22", GeoPoint(47.3722, 8.5446), "Conditorei Schober")
    val stop3 = RouteStop("osm:node/23", GeoPoint(47.3712, 8.5465), "Bellevue")

    val multiStopSteps =
        listOf(
            RouteStep("Drive south onto Bahnhofquai.", Turn.Depart, 240.0, hb, 0),
            RouteStep("Turn left onto Central.", Turn.Left, 180.0, stop1.point, 0),
            RouteStep("Arrive at Central.", Turn.Arrive, 0.0, stop1.point, 0),
            RouteStep("Head east onto Münstergasse.", Turn.Depart, 310.0, stop1.point, 0),
            RouteStep("Turn right onto Napfgasse.", Turn.Right, 95.0, stop2.point, 0),
            RouteStep("Arrive at Conditorei Schober.", Turn.Arrive, 0.0, stop2.point, 0),
            RouteStep("Continue onto Heimplatz.", Turn.Straight, 420.0, stop2.point, 1),
            RouteStep("Your destination is on the right.", Turn.Arrive, 0.0, kunsthaus, 1),
        )

    val multiStopRoute =
        Route(
            points = listOf(hb, stop1.point, stop2.point, kunsthaus),
            seconds = 540.0,
            meters = 2_450.0,
            steps = multiStopSteps,
            legs =
                listOf(
                    RouteLeg(seconds = 180.0, meters = 820.0, stepRange = 0 until 3, endPointIndex = 1),
                    RouteLeg(seconds = 210.0, meters = 950.0, stepRange = 3 until 6, endPointIndex = 2),
                    RouteLeg(seconds = 150.0, meters = 680.0, stepRange = 6 until 8, endPointIndex = 3),
                ),
        )

    val multiStopFound = RouteStatus.Found(multiStopRoute, "https://valhalla1.openstreetmap.de")

    fun directions(
        status: RouteStatus = found,
        mode: TravelMode = TravelMode.Car,
        reversed: Boolean = false,
        from: RouteStart? = null,
        stops: List<RouteStop> = emptyList(),
        shownStep: Int? = null,
    ) = Directions(place.uri, kunsthaus, mode, hb, status, reversed = reversed, from = from, stops = stops, shownStep = shownStep)

    /** Route planning with every action there is; [tapped] hears each by its name. */
    fun ui(
        directions: Directions = directions(),
        arrival: String? = "12:05",
        legArrivals: List<String> = emptyList(),
        offlineMode: Boolean = false,
        tapped: MutableList<String> = mutableListOf(),
        onStep: (Int) -> Unit = { tapped += "step $it" },
        onShareGpx: ((SharedFile) -> Unit)? = { tapped += "gpx ${it.name}" },
        canOpenSettings: Boolean = true,
        canTurnOnLocation: Boolean = true,
        canSearch: Boolean = true,
        onAddStop: (() -> Unit)? = if (canSearch && directions.canAddStop) ({ tapped += "add stop" }) else null,
        onOptimizeStops: (() -> Unit)? = if (directions.canOptimizeStops) ({ tapped += "optimize stops" }) else null,
        openIn: List<OpenInAction> = emptyList(),
        isRouteSaved: (String) -> Boolean = { false },
        onSaveRoute: ((String) -> Unit)? = { tapped += "save $it" },
    ) = DirectionsUi(
        directions = directions,
        onMode = { tapped += "mode $it" },
        onStep = onStep,
        onClose = { tapped += "close" },
        onSwap = { tapped += "swap" },
        onRetry = { tapped += "retry" },
        onOpenSettings = if (canOpenSettings) ({ tapped += "settings" }) else null,
        onTurnOnLocation = if (canTurnOnLocation) ({ tapped += "turn on location" }) else null,
        onStart = { tapped += "start" },
        onChooseOther = if (canSearch) ({ tapped += "choose other" }) else null,
        onChoosePlace = if (canSearch) ({ tapped += "choose place" }) else null,
        onShareGpx = onShareGpx,
        arrival = arrival,
        offlineMode = offlineMode,
        onTurnOffOfflineMode = { tapped += "turn off offline mode" },
        onOpenMapData = { tapped += "map data" },
        onReportMapError = { tapped += "report" },
        onAddStop = onAddStop,
        onReplaceStop = if (canSearch) ({ index -> tapped += "replace stop $index" }) else null,
        onRemoveStop = { index -> tapped += "remove stop $index" },
        onMoveStop = { from, to -> tapped += "move stop $from->$to" },
        onOptimizeStops = onOptimizeStops,
        openIn = openIn,
        onOpenIn = { action -> tapped += "open in ${action.title}" },
        legArrivals = legArrivals,
        isRouteSaved = isRouteSaved,
        onSaveRoute = onSaveRoute,
    )

    fun placeActions(
        route: DirectionsUi?,
        onAddStop: (() -> Unit)? = null,
    ) = PlacePageActions(
        onClose = {},
        onShare = {},
        openIn = emptyList(),
        onOpenIn = {},
        onOpenLink = {},
        onLoadMorePosts = {},
        onDirections = {},
        onAddStop = onAddStop,
        directions = route,
    )
}

/**
 * The map screen with the Kunsthaus open and, with [route], route planning on it: the route panel in
 * the search bar's place and the route in the place's sheet (the panel beside the map on a wide
 * screen), over a grey stand-in for the map; with [guidance] the route guides the user instead. The
 * sheet is tagged "sheet".
 */
@Composable
internal fun RouteScreen(
    route: DirectionsUi?,
    stop: SheetStop = SheetStop.Lowest,
    onStopChange: (SheetStop) -> Unit = {},
    startSearch: StartSearch? = null,
    missing: Set<ServicePart> = emptySet(),
    page: PlacePageState = RouteFixtures.page,
    guidance: GuidanceUi? = null,
    onUncoveredMap: (DpRect?) -> Unit = {},
    onAddStopToRoute: (() -> Unit)? = null,
) {
    val dark = isSystemInDarkTheme()
    val actions = RouteFixtures.placeActions(route, onAddStop = onAddStopToRoute)
    val credits =
        ServerDefaults.lists
            .mapStyles(darkTheme = dark)
            .first()
            .attribution
    MapScreen(
        attribution = credits,
        mapUnavailable = false,
        onRetryMap = {},
        onMyLocation = {},
        onOpenYou = {},
        onUncoveredMap = onUncoveredMap,
        missing = missing,
        search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
        layers = MapLayersUi(MapLayerChoice.atStart()),
        startSearch = startSearch,
        guidance = guidance,
        mapData = MapDataUi(credits, routing = routeCredits(ServerDefaults.lists, RouteFixtures.found.server)),
        placePage =
            PlacePageSlot(
                full = stop == SheetStop.Full,
                sheet = { frame ->
                    PlaceSheet(page, RouteFixtures.context, actions, stop, onStopChange, frame, sheetModifier = Modifier.testTag("sheet"))
                },
                panel = { modifier -> PlacePanel(page, RouteFixtures.context, actions, modifier) },
                bar = route?.let { ui -> { modifier -> RoutePanel(ui, page.title, modifier) } },
            ),
    ) {
        Box(Modifier.fillMaxSize().background(placeholderMapColor(dark)), contentAlignment = Alignment.Center) {
            Text("Map", color = if (dark) Color(0xFF8A8D93) else Color(0xFF9A968E))
        }
    }
}
