package to.pubky.maps.map

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import to.pubky.maps.ui.MapSheet
import to.pubky.maps.ui.SheetFrame
import to.pubky.maps.ui.SheetHeights
import to.pubky.maps.ui.SheetStop

/** What TalkBack calls the results' sheet and panel. */
const val SEARCH_RESULTS = "Search results"

/**
 * The results over the map on a phone: a [MapSheet] whose lowest stop shows the handle and the whole
 * first result, half the screen, and the whole height under the search bar. It does not close by a
 * drag: the search bar's Back closes search. [content] is the list, which scrolls by the given state
 * and reports how far its first row reaches from its top (it grows with the font size and a long
 * name), so the lowest stop follows it. At the lowest stop the list is put back at its start, so a
 * sheet lowered from a scrolled list, or given new rows above the one it shows, shows the whole first
 * row and not a part of a later one.
 *
 * [rest] is the stop the list asks for: [SheetStop.Lowest] while it holds only a line on why nothing
 * is listed ("No results for …"; a kind of place's marks are on the map above it), so the sheet does
 * not hide half the map behind an empty list; [SheetStop.Half] once it holds results; null to stay
 * where it is (a search still running). The sheet opens there (at half when it is null) and follows
 * it until the user moves the sheet (a drag of the handle or the list, a tap on the handle,
 * TalkBack's Expand or Collapse): from then on it stays where they put it.
 */
@Composable
internal fun ResultsSheet(
    rest: SheetStop?,
    frame: SheetFrame,
    modifier: Modifier = Modifier,
    content: @Composable (list: LazyListState, onFirstRowEnd: (Int) -> Unit) -> Unit,
) {
    var stop by remember { mutableStateOf(rest ?: SheetStop.Half) }
    var movedByUser by remember { mutableStateOf(false) }
    var firstRowEnd by remember { mutableIntStateOf(0) }
    // Where the sheet rests or is going, which is another stop than the one asked for when the screen
    // has no room for that one (a lowest stop that would be as high as half).
    var restsAt by remember { mutableStateOf(SheetStop.Hidden) }
    // Each stop the list asks for is taken until the user has moved the sheet. While it asks for
    // nothing (a search running again), the sheet stays at the stop it rests at or is going to: a
    // lowest stop that the shorter rows of a running search make room for does not pull it down.
    LaunchedEffect(rest) {
        if (movedByUser) return@LaunchedEffect
        if (rest != null) {
            stop = rest
        } else if (restsAt != SheetStop.Hidden) {
            stop = restsAt
        }
    }
    val list = rememberLazyListState()
    LaunchedEffect(list) { keepListStartAtLowest(list) { restsAt == SheetStop.Lowest } }
    MapSheet(
        stop = stop,
        onStopChange = {
            stop = it
            movedByUser = true
        },
        paneTitle = SEARCH_RESULTS,
        topSpace = frame.topSpace,
        bottomInset = frame.bottomInset,
        modifier = modifier,
        heights = SheetHeights.Three,
        sheetModifier = frame.sheetModifier,
        above = frame.above,
        ride = frame.ride,
        snackbars = frame.snackbars,
        snackbarSpace = frame.snackbarSpace,
        onRestStop = { restsAt = it },
        onMapBottom = frame.onMapBottom,
        listBody = true,
        lowestBody = firstRowEnd,
        header = {},
        body = { content(list) { firstRowEnd = it } },
    )
}

/**
 * Puts [list] back at its start when the sheet comes to rest at its lowest stop with the list
 * scrolled (it was scrolled at a higher one), and when, at the lowest stop, new rows came in above the
 * row it showed, which the list keeps in view: there the first row is measured and shown whole. A
 * scroll at that stop that shows other rows (TalkBack moving on to the next result) stays.
 */
internal suspend fun keepListStartAtLowest(
    list: LazyListState,
    atLowest: () -> Boolean,
) {
    var wasAtLowest = false
    var shownIndex = 0
    var shownKey: Any? = null
    val shown =
        snapshotFlow {
            val rows = list.layoutInfo.visibleItemsInfo
            Triple(atLowest(), list.firstVisibleItemIndex, rows.firstOrNull()?.key)
        }
    shown.collect { (lowest, index, key) ->
        val scrolled = index != 0 || list.firstVisibleItemScrollOffset != 0
        val pushedDown = key != null && key == shownKey && index > shownIndex
        if (lowest && scrolled && (!wasAtLowest || pushedDown)) list.requestScrollToItem(0)
        wasAtLowest = lowest
        shownIndex = index
        shownKey = key
    }
}
