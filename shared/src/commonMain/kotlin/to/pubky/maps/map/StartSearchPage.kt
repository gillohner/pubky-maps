package to.pubky.maps.map

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import to.pubky.maps.routing.YOUR_LOCATION
import to.pubky.maps.search.AlongRouteTile
import to.pubky.maps.search.SearchBar
import to.pubky.maps.search.SearchBarHeight
import to.pubky.maps.search.SearchList
import to.pubky.maps.search.SearchReach
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget

/**
 * The search for one end of a route, opened from the route panel ([startSearch]; null while closed):
 * over the whole screen on a phone, in the side panel's place on a wide screen, the route still on
 * the map beside it. Its bar says which end it picks ("Choose start"); with
 * [StartSearch.onYourLocation] its first row is **Your location**. It fades in and rises a little as
 * it opens, and fades out with what it last showed. It has the search page's look (its fill on a
 * phone, no divider, rows under the field's text) without the grid of kinds of place or Events: an
 * end of a route is a place. [reach] is for the list's line when no server answers ([SearchList]).
 */
@Composable
internal fun StartSearchOverlay(
    startSearch: StartSearch?,
    wide: Boolean,
    panelWidth: Dp,
    reach: SearchReach = SearchReach.Online,
    snackbars: @Composable () -> Unit = {},
) {
    var kept by remember { mutableStateOf(startSearch) }
    if (startSearch != null) kept = startSearch
    AnimatedVisibility(
        visible = startSearch != null,
        enter = fadeIn(Motion.effects()) + slideInVertically(Motion.spatial()) { it / 10 },
        exit = fadeOut(Motion.effectsFast()),
    ) {
        val shown = startSearch ?: kept ?: return@AnimatedVisibility
        if (wide) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))
                    // Far from the screen's end edge: a navigation bar or cutout there pads nothing.
                    .consumeWindowInsets(WindowInsets.safeDrawing)
                    .padding(MapControlMargin)
                    .width(panelWidth),
            ) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    shape = MaterialTheme.shapes.extraLarge,
                    color = MapSurfaces.sheet,
                    border = MapSurfaces.edge,
                    shadowElevation = Elevation.raised,
                ) { StartSearchContent(shown, reach) }
            }
        } else {
            // The bar has no container of its own on a page: the page has the bar's fill, as the search page.
            Surface(Modifier.fillMaxSize(), color = MapSurfaces.control) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) { StartSearchContent(shown, reach) }
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .windowInsetsPadding(
                                WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom),
                            ),
                    ) { snackbars() }
                }
            }
        }
    }
}

/** The bar, the row for the user's own position, then the list: recent searches, or the results of what is typed. */
@Composable
private fun StartSearchContent(
    startSearch: StartSearch,
    reach: SearchReach,
) {
    val search = startSearch.search
    Column {
        SearchBar(
            state = search.state,
            actions = search.actions,
            container = false,
            modifier = Modifier.padding(MapControlMargin),
            hint = startSearch.hint,
        )
        startSearch.onYourLocation?.let { pick ->
            StartSearchOptionRow(
                icon = AppIcons.MyLocation,
                label = YOUR_LOCATION,
                onClick = pick,
            )
        }
        startSearch.onChooseOnMap?.let { pickOnMap ->
            StartSearchOptionRow(
                icon = AppIcons.Place,
                label = "Choose on map",
                onClick = pickOnMap,
            )
        }
        startSearch.onOvernightNearEvening?.let { openOvernight ->
            StartSearchOptionRow(
                icon = AlongRouteTile.Overnight.icon(),
                label = "Overnight near 20:00",
                onClick = openOvernight,
            )
        }
        SearchList(
            search.state,
            search.recents,
            search.userLocation,
            search.actions,
            modifier = Modifier.weight(1f).imePadding(),
            credits = search.credits,
            now = search.now,
            grid = false,
            reach = reach,
        )
    }
}

@Composable
private fun StartSearchOptionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = SearchBarHeight)
            .padding(horizontal = Space.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Where the list's rows have their icon and their text: under the bar's Back arrow and its field.
        Box(Modifier.width(TouchTarget), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        }
        Spacer(Modifier.width(Space.sm))
        Text(
            label,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(vertical = Space.xs),
        )
    }
}
