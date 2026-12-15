package to.pubky.maps.place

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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import to.pubky.maps.ui.LOADING
import to.pubky.maps.ui.MapSheet
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.SheetFrame
import to.pubky.maps.ui.SheetHeights
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.SidePanel
import to.pubky.maps.ui.SkeletonBar
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.pillShape

/** What TalkBack names the sheet while a link's place is being read. */
const val OPENING_LINK = "Opening the link…"

/**
 * The place page on a phone: a [MapSheet] whose lowest stop shows the name, one line and the two
 * main actions ([PlaceHeader]); half and full add Share, More and the page ([PlaceSections]). [page]
 * null is a link still being read: the same sheet with grey bars where the name, the line and the
 * actions come ("Opening the link…"), so the sheet that opens is the one the place then fills.
 *
 * Opening the route's steps raises the sheet to its top, where they are listed under the header; a
 * step tapped there lowers it to its lowest stop, as Google Maps' steps give way to the map.
 * [onClosed] is told once a drag down from the lowest stop, or a [stop] of [SheetStop.Hidden] (Back),
 * has taken the sheet off the screen. [modifier] is the room it moves in, [sheetModifier] goes on the
 * sheet itself.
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
) {
    val currentStop by rememberUpdatedState(stop)
    // Where the sheet rests, which can be another stop than the one asked for (left out on a short page).
    var rest by remember { mutableStateOf(stop) }
    val currentOnStopChange by rememberUpdatedState(onStopChange)
    // Remembered: the sheet recomposes on every frame of a drag, and new actions would recompose the page.
    val sheetActions =
        remember(actions) {
            val ui = actions.directions ?: return@remember actions
            actions.copy(
                directions =
                    ui.copy(
                        onSteps = { shown ->
                            ui.onSteps(shown)
                            if (shown && currentStop != SheetStop.Full) currentOnStopChange(SheetStop.Full)
                        },
                        onStep = { index ->
                            ui.onStep(index)
                            if (currentStop == SheetStop.Full) currentOnStopChange(SheetStop.Lowest)
                        },
                    ),
            )
        }
    MapSheet(
        stop = stop,
        onStopChange = onStopChange,
        paneTitle = page?.title ?: OPENING_LINK,
        modifier = modifier,
        topSpace = frame.topSpace,
        bottomInset = frame.bottomInset,
        heights = if (page == null) SheetHeights.One else SheetHeights.Three,
        // A link being read is no place yet: it leaves when the place comes, or the link fails.
        onClosed = onClosed.takeIf { page != null },
        // While the card loads, the page's length is not known yet: half stays half of the room instead of
        // growing by the card when it arrives, and the map left in view, where a picked place is centred,
        // does not change under it. A short page shrinks once its card is in or has failed.
        lengthUnknown = page?.cardLoading ?: true,
        sheetModifier = frame.sheetModifier.then(sheetModifier),
        above = frame.above,
        ride = frame.ride,
        snackbars = frame.snackbars,
        snackbarSpace = frame.snackbarSpace,
        onMapBottom = frame.onMapBottom,
        onDragStart = onDragStart,
        onRestStop = { rest = it },
        header = {
            if (page == null) {
                PlaceHeaderLoading()
            } else {
                PlaceHeader(page, context, sheetActions, expanded = rest == SheetStop.Half || rest == SheetStop.Full)
            }
        },
        body = page?.let { { PlaceSections(it, context, sheetActions) } },
    )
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
 * panel's top while the page under it scrolls; every action shows.
 */
@Composable
fun PlacePanel(
    page: PlacePageState?,
    context: PlacePageContext,
    actions: PlacePageActions,
    modifier: Modifier = Modifier,
) {
    SidePanel(
        title = page?.title ?: OPENING_LINK,
        modifier = modifier,
        header = {
            if (page == null) {
                PlaceHeaderLoading()
            } else {
                PlaceHeader(page, context, actions, modifier = Modifier.padding(top = Space.sm), onClose = actions.onClose)
            }
        },
    ) {
        if (page != null) PlaceSections(page, context, actions)
    }
}
