package to.pubky.maps.place

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import to.pubky.maps.routing.DepartureRunBody
import to.pubky.maps.routing.DepartureRunHeader
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.routing.RouteHeader
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStepList
import to.pubky.maps.routing.RouteStepsLoading
import to.pubky.maps.routing.TransitTripDetailView
import to.pubky.maps.routing.TransitTripList
import to.pubky.maps.routing.TransitTripRunView
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.routeTitle
import to.pubky.maps.ui.LOADING
import to.pubky.maps.ui.MapSheet
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.SheetFrame
import to.pubky.maps.ui.SheetHeights
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.SidePanel
import to.pubky.maps.ui.SkeletonBar
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.pillShape
import to.pubky.maps.ui.placeBoundsKey
import to.pubky.maps.ui.sharedBoundsOf
import kotlin.time.Clock
import kotlin.time.Instant

/** What TalkBack names the sheet while a link's place is being read. */
const val OPENING_LINK = "Opening the link…"

/**
 * The place page on a phone: a [MapSheet] whose lowest stop shows the name, one line and the two
 * main actions ([PlaceHeader]); half and full add Share, More and the page ([PlaceSections]). [page]
 * null is a link still being read: the same sheet with grey bars where the name, the line and the
 * actions come ("Opening the link…"), so the sheet that opens is the one the place then fills.
 *
 * While directions to the place are open ([PlacePageActions.directions]) the same sheet is the route
 * sheet: the route's time, **Start** and **More** at its lowest stop ([RouteHeader]), its steps at
 * half and full ([RouteStepList]). The place's parts and the route's cross-fade, and the sheet moves
 * to the stop and the height of what it now shows. While another route is asked for with the sheet
 * above its lowest stop, grey rows hold the steps' place ([RouteStepsLoading]) and the sheet stays; a
 * route that cannot come lowers it. A step tapped in the list lowers the sheet to its
 * lowest stop, as Google Maps' steps give way to the map, and shows there with the way to the
 * previous and the next one. A drag down from the lowest stop leaves the route for the place.
 *
 * [onClosed] is told once a drag down from the lowest stop, or a [stop] of [SheetStop.Hidden] (Back),
 * has taken the place's sheet off the screen. [modifier] is the room it moves in, [sheetModifier] goes
 * on the sheet itself.
 */
@Composable
fun PlaceSheet(
    page: PlacePageState?,
    context: PlacePageContext,
    actions: PlacePageActions,
    stop: SheetStop,
    onStopChange: (SheetStop) -> Unit,
    frame: SheetFrame,
    modifier: Modifier = Modifier,
    sheetModifier: Modifier = Modifier,
    onClosed: () -> Unit = {},
    onDragStart: () -> Unit = {},
    initialTagEditing: Boolean = false,
    inlineTagTrigger: Int = 0,
) {
    val currentStop by rememberUpdatedState(stop)
    // Where the sheet rests, which can be another stop than the one asked for (left out on a short page).
    var rest by remember { mutableStateOf(stop) }
    // The page under the header is out of TalkBack's reach (the sheet at its lowest height): the name says what loads.
    var pageHidden by remember { mutableStateOf(false) }
    val currentOnStopChange by rememberUpdatedState(onStopChange)
    // Remembered: the sheet recomposes on every frame of a drag, and new actions would recompose the page.
    val route =
        remember(actions.directions) {
            actions.directions?.let { ui ->
                ui.copy(
                    onStep = { index ->
                        ui.onStep(index)
                        if (currentStop != SheetStop.Lowest) currentOnStopChange(SheetStop.Lowest)
                    },
                    onOpenTransitTrip = { index ->
                        ui.onOpenTransitTrip(index)
                        if (currentStop == SheetStop.Lowest) currentOnStopChange(SheetStop.Half)
                    },
                    onOpenTransitLegRun = { leg ->
                        ui.onOpenTransitLegRun(leg)
                        if (currentStop == SheetStop.Full) currentOnStopChange(SheetStop.Half)
                    },
                    onFocusTransitStop = { stopPoint ->
                        ui.onFocusTransitStop(stopPoint)
                        if (currentStop == SheetStop.Full) currentOnStopChange(SheetStop.Half)
                    },
                    onFocusTransitLeg = { leg ->
                        ui.onFocusTransitLeg(leg)
                        if (currentStop == SheetStop.Full) currentOnStopChange(SheetStop.Half)
                    },
                )
            }
        }
    // The directions last shown, for their parts while they fade out.
    var keptRoute by remember { mutableStateOf(route) }
    if (route != null) keptRoute = route
    val routeShown = route != null && page != null
    val depRun = actions.departureRun
    val departureRunShown = depRun != null && route == null && page != null
    var keptDepartureRun by remember { mutableStateOf(depRun) }
    if (depRun != null) keptDepartureRun = depRun
    val scrolls = rememberPlaceAndRunScrolls(page, actions, depRun?.run?.mapKey, departureRunShown)
    val placeScroll = scrolls.placeScroll
    val runScroll = scrolls.runScroll
    var tagEditing by rememberSaveable(page?.place?.uri) { mutableStateOf(initialTagEditing) }
    var handledTrigger by rememberSaveable(page?.place?.uri) { mutableIntStateOf(0) }
    // MapSheet starts at Hidden before moving to its initial stop; only clear editing once the sheet has opened above Lowest.
    var sheetWasAboveLowest by remember { mutableStateOf(false) }
    LaunchedEffect(inlineTagTrigger) {
        if (inlineTagTrigger > handledTrigger) {
            handledTrigger = inlineTagTrigger
            if (!routeShown) tagEditing = true
        }
    }
    LaunchedEffect(routeShown, rest, stop) {
        if (routeShown || stop == SheetStop.Lowest || stop == SheetStop.Hidden || (sheetWasAboveLowest && !rest.aboveLowest)) {
            tagEditing = false
            if (!rest.aboveLowest) sheetWasAboveLowest = false
        }
    }
    val openTag: () -> Unit = {
        val writes = actions.writes
        if (writes != null) {
            writes.onTag()
            if (!writes.signInToTag) {
                tagEditing = true
                if (currentStop != SheetStop.Full) currentOnStopChange(SheetStop.Full)
            }
        }
    }
    val steps = route?.directions?.steps.orEmpty()
    val transitFound = route?.directions?.status as? RouteStatus.TransitFound
    val hasTransitTrips = transitFound != null && transitFound.plan.itineraries.isNotEmpty()
    // The steps of the route found last, for the grey rows that hold their place while another is asked for.
    var lastSteps by remember { mutableStateOf(steps) }
    if (steps.isNotEmpty()) lastSteps = steps
    if ((route == null || route.directions.mode == TravelMode.Transit) && lastSteps.isNotEmpty()) lastSteps = emptyList()
    val noSteps = routeShown && steps.isEmpty() && !hasTransitTrips
    // The stop the sheet has arrived at: on its way down it is still the one it left.
    var settled by remember { mutableStateOf(stop) }
    // A route without steps keeps the sheet's stops, with grey rows as its page, while the sheet is
    // asked to be, is going to or has not yet left a stop above its lowest: another route asked for
    // there (a mode's tab with the list open) leaves the sheet where it is. A route that cannot come
    // lowers the sheet, with its spring; the rows stay until it has arrived at its lowest stop, fading
    // over the last of the way as every page does.
    val keepsPage = noSteps && (stop.aboveLowest || rest.aboveLowest || settled.aboveLowest)
    val pending = routeMayCome(route?.directions)
    LaunchedEffect(noSteps, pending, stop) {
        if (noSteps && !pending && stop.aboveLowest) currentOnStopChange(SheetStop.Lowest)
    }
    // At its lowest stop a route without steps (asked for, or not found) is a sheet of one height, its
    // header's: the route's lowest stop when the steps come, so the sheet does not move then.
    val routeAlone = noSteps && !keepsPage
    MapSheet(
        stop = stop,
        onStopChange = onStopChange,
        paneTitle =
            when {
                page == null -> OPENING_LINK
                route != null -> routeTitle(route.directions, page.title)
                departureRunShown -> departureRunTitle(depRun.run)
                else -> page.title
            },
        modifier = modifier,
        topSpace = frame.topSpace,
        bottomInset = frame.bottomInset,
        heights = if (page == null || routeAlone) SheetHeights.One else SheetHeights.Three,
        scrollState = if (departureRunShown) runScroll else placeScroll,
        // A link being read is no place yet: it leaves when the place comes, or the link fails. A route's
        // sheet dragged off the screen leaves the route, and the place's comes back.
        onClosed =
            when {
                routeShown -> route.onClose
                departureRunShown -> depRun.onBack
                else -> onClosed.takeIf { page != null }
            },
        // While the card loads, the page's length is not known yet: half stays half of the room instead of
        // growing by the card when it arrives, and the map left in view, where a picked place is centred,
        // does not change under it. A short page shrinks once its card is in or has failed. A route's
        // list is as long as its steps.
        lengthUnknown = !routeShown && !departureRunShown && (page?.cardLoading ?: true),
        sheetModifier = frame.sheetModifier.then(sheetModifier),
        above = frame.above,
        ride = frame.ride,
        snackbars = frame.snackbars,
        snackbarSpace = frame.snackbarSpace,
        onMapBottom = frame.onMapBottom,
        onDragStart = onDragStart,
        onRestStop = { rest = it },
        onSettledStop = {
            settled = it
            if (it.aboveLowest) sheetWasAboveLowest = true
        },
        opensAtOnce = frame.opensAtOnce,
        onPageHidden = { pageHidden = it },
        header = {
            if (page == null) {
                PlaceHeaderLoading()
            } else {
                PlaceOrRoute(routeShown to departureRunShown) { (showsRoute, showsDepRun) ->
                    val ui = route ?: keptRoute
                    val activeDepRun = depRun ?: keptDepartureRun
                    when {
                        showsRoute && ui != null -> {
                            // Keep Lowest preview active from frame 1 and when a tall large-font preview folds Lowest into Half.
                            RouteHeader(
                                ui,
                                page.title,
                                stepShown =
                                    stop != SheetStop.Hidden && (stop == SheetStop.Lowest || rest == SheetStop.Lowest),
                            )
                        }

                        showsDepRun && activeDepRun != null -> {
                            DepartureRunHeader(
                                run = activeDepRun.run,
                                onBack = activeDepRun.onBack,
                            )
                        }

                        else -> {
                            PlaceHeader(
                                page,
                                context,
                                actions,
                                // A result's row grows into the header; a sheet on its way out shares nothing, so the
                                // row it goes back to does not come flying up from the bottom edge.
                                modifier = Modifier.sharedBoundsOf(placeBoundsKey(page.place.uri).takeIf { rest != SheetStop.Hidden }),
                                expanded = rest == SheetStop.Half || rest == SheetStop.Full,
                                pageHidden = pageHidden,
                                onOpenTag = openTag,
                            )
                        }
                    }
                }
            }
        },
        body =
            page?.takeUnless { routeAlone }?.let {
                {
                    PlaceOrRoute(routeShown to departureRunShown) { (showsRoute, showsDepRun) ->
                        val ui = route ?: keptRoute
                        val activeDepRun = depRun ?: keptDepartureRun
                        when {
                            showsRoute && keepsPage -> {
                                RouteStepsLoading(lastSteps)
                            }

                            showsRoute && ui?.directions?.status is RouteStatus.TransitFound -> {
                                TransitRouteBody(ui.directions.status, ui)
                            }

                            showsRoute && ui != null -> {
                                RouteStepList(
                                    ui.directions,
                                    ui.onStep,
                                    legArrivals = ui.legArrivals,
                                    placeName = it.title,
                                )
                            }

                            showsDepRun && activeDepRun != null -> {
                                DepartureRunBody(
                                    run = activeDepRun.run,
                                    now = Instant.fromEpochMilliseconds(context.nowMillis),
                                    onFocusStop = { stopPoint ->
                                        activeDepRun.onFocusStop(stopPoint)
                                        if (currentStop == SheetStop.Full) currentOnStopChange(SheetStop.Half)
                                    },
                                    onOpenStopPlace = activeDepRun.onOpenStopPlace,
                                    onOpenLink = activeDepRun.onOpenLink,
                                )
                            }

                            else -> {
                                PlaceSections(
                                    it,
                                    context,
                                    actions,
                                    tagEditing = tagEditing,
                                    onTagEditingChange = { editing ->
                                        tagEditing = editing
                                        if (editing && currentStop != SheetStop.Full) currentOnStopChange(SheetStop.Full)
                                    },
                                )
                            }
                        }
                    }
                }
            },
    )
}

/** Half or full: a stop above a sheet's lowest. */
private val SheetStop.aboveLowest: Boolean get() = this == SheetStop.Half || this == SheetStop.Full

/** Whether [directions] may still get a route: the position is awaited, or the route asked for. */
private fun routeMayCome(directions: Directions?): Boolean =
    directions?.status == RouteStatus.Locating || directions?.status == RouteStatus.Finding

/**
 * The place's part or its route's ([route] true), one cross-fading to the other. The container's
 * size is not animated here: the sheet or the panel around it moves to the new part's size.
 */
@Composable
private fun <T> PlaceOrRoute(
    route: T,
    content: @Composable (route: T) -> Unit,
) {
    AnimatedContent(
        targetState = route,
        transitionSpec = { (fadeIn(Motion.effects()) togetherWith fadeOut(Motion.effectsFast())).using(null) },
        label = "place or route",
    ) { showsRoute -> content(showsRoute) }
}

private data class PlaceScrolls(
    val placeScroll: ScrollState,
    val runScroll: ScrollState,
)

@Composable
private fun rememberPlaceAndRunScrolls(
    page: PlacePageState?,
    actions: PlacePageActions,
    runMapKey: String?,
    departureRunShown: Boolean,
): PlaceScrolls {
    val placeScroll = rememberSaveable(page?.place?.uri, saver = ScrollState.Saver) { ScrollState(actions.initialPlaceScroll) }
    val runScroll = rememberSaveable(runMapKey, saver = ScrollState.Saver) { ScrollState(0) }
    val currentOnScrollChanged by rememberUpdatedState(actions.onPlaceScrollChanged)
    val currentOnScrollRestored by rememberUpdatedState(actions.onPlaceScrollRestored)
    LaunchedEffect(placeScroll, page?.place?.uri) {
        snapshotFlow { placeScroll.value }.collect { currentOnScrollChanged?.invoke(it) }
    }
    LaunchedEffect(
        actions.initialPlaceScroll,
        page?.place?.uri,
        departureRunShown,
        actions.departures?.loading == true,
        placeScroll.maxValue,
    ) {
        val target = actions.initialPlaceScroll
        if (target <= 0 || departureRunShown || page == null) return@LaunchedEffect
        if (placeScroll.maxValue >= target) {
            if (placeScroll.value != target) placeScroll.scrollTo(target)
            currentOnScrollRestored?.invoke()
        } else if (placeScroll.maxValue > 0 && actions.departures?.loading != true) {
            withFrameNanos {}
            if (placeScroll.maxValue > 0) {
                val clamped = target.coerceAtMost(placeScroll.maxValue)
                if (placeScroll.value != clamped) placeScroll.scrollTo(clamped)
                currentOnScrollRestored?.invoke()
            }
        }
    }
    return PlaceScrolls(placeScroll, runScroll)
}

private fun departureRunTitle(run: DepartureRunState): String {
    val line = run.leg.badgeLabel
    val to = run.leg.headsign ?: run.departure.to
    return if (to.isNotBlank()) "$line to $to" else line
}

/**
 * The name, the line and the actions as grey bars, while a link's place is read. TalkBack says
 * "Loading…" once, on the bars' container; the sheet's title is "Opening the link…".
 */
@Composable
private fun PlaceHeaderLoading() {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = Space.lg, end = Space.lg, top = Space.sm, bottom = Space.md)
            .clearAndSetSemantics { contentDescription = LOADING },
        verticalArrangement = Arrangement.spacedBy(Space.md),
    ) {
        SkeletonBar(Modifier.fillMaxWidth(0.6f), height = 24.dp)
        SkeletonBar(Modifier.fillMaxWidth(0.4f))
        Row(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .width(128.dp)
                    .height(40.dp)
                    .clip(pillShape(40.dp))
                    .background(MapSurfaces.skeleton),
            )
            Box(Modifier.size(40.dp).clip(CircleShape).background(MapSurfaces.skeleton))
        }
    }
}

/**
 * The place page on a wide screen: one [SidePanel] beside the map. The header with Close stays at the
 * panel's top while the page under it scrolls; every action shows. While directions to the place are
 * open the panel shows the route instead, under the route panel: its time, **Start** and **More** at
 * the top, its steps under them.
 */
@Composable
fun PlacePanel(
    page: PlacePageState?,
    context: PlacePageContext,
    actions: PlacePageActions,
    modifier: Modifier = Modifier,
    initialTagEditing: Boolean = false,
    inlineTagTrigger: Int = 0,
) {
    val route = actions.directions
    var keptRoute by remember { mutableStateOf(route) }
    if (route != null) keptRoute = route
    val routeShown = route != null && page != null
    val depRun = actions.departureRun
    val departureRunShown = depRun != null && route == null && page != null
    var keptDepartureRun by remember { mutableStateOf(depRun) }
    if (depRun != null) keptDepartureRun = depRun
    val scrolls = rememberPlaceAndRunScrolls(page, actions, depRun?.run?.mapKey, departureRunShown)
    val placeScroll = scrolls.placeScroll
    val runScroll = scrolls.runScroll
    var tagEditing by rememberSaveable(page?.place?.uri) { mutableStateOf(initialTagEditing) }
    var handledTrigger by rememberSaveable(page?.place?.uri) { mutableIntStateOf(0) }
    LaunchedEffect(inlineTagTrigger) {
        if (inlineTagTrigger > handledTrigger) {
            handledTrigger = inlineTagTrigger
            if (!routeShown) tagEditing = true
        }
    }
    LaunchedEffect(routeShown) { if (routeShown) tagEditing = false }
    val openTag: () -> Unit = {
        val writes = actions.writes
        if (writes != null) {
            writes.onTag()
            if (!writes.signInToTag) tagEditing = true
        }
    }
    val steps = route?.directions?.steps.orEmpty()
    val transitFound = route?.directions?.status as? RouteStatus.TransitFound
    val hasTransitTrips = transitFound != null && transitFound.plan.itineraries.isNotEmpty()
    // While another route is asked for, grey rows hold the place of the last route's steps, so the
    // panel keeps its height.
    var lastSteps by remember { mutableStateOf(steps) }
    if (steps.isNotEmpty()) lastSteps = steps
    if ((route == null || route.directions.mode == TravelMode.Transit) && lastSteps.isNotEmpty()) lastSteps = emptyList()
    val stepsLoading = routeShown && steps.isEmpty() && !hasTransitTrips && lastSteps.isNotEmpty() && routeMayCome(route.directions)
    SidePanel(
        title =
            when {
                page == null -> OPENING_LINK
                route != null -> routeTitle(route.directions, page.title)
                departureRunShown -> departureRunTitle(depRun.run)
                else -> page.title
            },
        modifier = modifier,
        scrollState = if (departureRunShown) runScroll else placeScroll,
        header = {
            if (page == null) {
                PlaceHeaderLoading()
            } else {
                PlaceOrRoute(routeShown to departureRunShown) { (showsRoute, showsDepRun) ->
                    val ui = route ?: keptRoute
                    val activeDepRun = depRun ?: keptDepartureRun
                    when {
                        showsRoute && ui != null -> {
                            // As far from the panel's top as the content under it leaves it from the bottom.
                            RouteHeader(ui, page.title, Modifier.padding(top = Space.xl))
                        }

                        showsDepRun && activeDepRun != null -> {
                            DepartureRunHeader(
                                run = activeDepRun.run,
                                onBack = activeDepRun.onBack,
                                onClose = actions.onClose,
                                modifier = Modifier.padding(top = Space.sm),
                            )
                        }

                        else -> {
                            PlaceHeader(
                                page,
                                context,
                                actions,
                                modifier = Modifier.sharedBoundsOf(placeBoundsKey(page.place.uri)).padding(top = Space.sm),
                                onClose = actions.onClose,
                                onOpenTag = openTag,
                            )
                        }
                    }
                }
            }
        },
    ) {
        if (page != null) {
            PlaceOrRoute(routeShown to departureRunShown) { (showsRoute, showsDepRun) ->
                val ui = route ?: keptRoute
                val activeDepRun = depRun ?: keptDepartureRun
                when {
                    showsRoute && stepsLoading -> {
                        RouteStepsLoading(lastSteps)
                    }

                    showsRoute && ui?.directions?.status is RouteStatus.TransitFound -> {
                        TransitRouteBody(ui.directions.status, ui)
                    }

                    showsRoute && ui != null -> {
                        RouteStepList(
                            ui.directions,
                            ui.onStep,
                            legArrivals = ui.legArrivals,
                            placeName = page.title,
                        )
                    }

                    showsDepRun && activeDepRun != null -> {
                        DepartureRunBody(
                            run = activeDepRun.run,
                            now = Instant.fromEpochMilliseconds(context.nowMillis),
                            onFocusStop = activeDepRun.onFocusStop,
                            onOpenStopPlace = activeDepRun.onOpenStopPlace,
                            onOpenLink = activeDepRun.onOpenLink,
                        )
                    }

                    else -> {
                        PlaceSections(page, context, actions, tagEditing = tagEditing, onTagEditingChange = { tagEditing = it })
                    }
                }
            }
        }
    }
}

@Composable
private fun TransitRouteBody(
    found: RouteStatus.TransitFound,
    ui: DirectionsUi,
) {
    val now = ui.transitNow ?: Clock.System.now()
    val run = found.tripRun
    when {
        run != null -> {
            TransitTripRunView(run = run, found = found, ui = ui, now = now)
        }

        found.tripPageOpen -> {
            TransitTripDetailView(found = found, ui = ui, now = now)
        }

        else -> {
            TransitTripList(
                found = found,
                now = now,
                onSelectTrip = ui.onSelectTransitTrip,
                onOpenTrip = ui.onOpenTransitTrip,
                onEarlier = ui.onEarlierTransit,
                onLater = ui.onLaterTransit,
                explicitTime = ui.directions.transitTime.at != null,
            )
        }
    }
}
