package to.pubky.maps.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The width a page's column is capped at and centred in on a wide screen (a tablet, a phone in
 * landscape), the same for Settings and each of its pages, Bookmarks and Account, so moving between
 * them keeps the back arrow and the rows where they were; rows and their switches stay together. A
 * write page's fields keep a narrower column of their own.
 */
internal val PageWidth = 720.dp

/**
 * A page's top bar for a page whose content is a column capped at [maxWidth] and centred: the bar's
 * colour and the system bars' top and side insets span the screen, while its back or close button,
 * title and [actions] are capped and centred with the column. On a wide screen (a tablet, a phone in
 * landscape) the button's icon then starts where the content does and the actions end where it ends,
 * not at the screen's edges, 280 dp and more away from them on a tablet; on a screen narrower than
 * [maxWidth] it is a plain [TopAppBar]. The column goes in a [PageColumnBox], so both share a centre.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PageBar(
    maxWidth: Dp,
    title: @Composable () -> Unit,
    navigationIcon: @Composable () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Box(
        Modifier
            .fillMaxWidth()
            .background(TopAppBarDefaults.topAppBarColors().containerColor)
            .windowInsetsPadding(TopAppBarDefaults.windowInsets),
        contentAlignment = Alignment.TopCenter,
    ) {
        TopAppBar(
            title = title,
            navigationIcon = navigationIcon,
            actions = actions,
            windowInsets = WindowInsets(0),
            modifier = Modifier.widthIn(max = maxWidth).fillMaxWidth(),
        )
    }
}

/**
 * The box a capped column under a [PageBar] is centred in, for a Scaffold's [barsPadding]: its side
 * insets (a navigation bar at the screen's side) pad the box as they pad the bar, so the column's
 * centre stays the bar's; [content] gets the top and bottom ones as the column's padding, so a list
 * scrolls under the bars.
 */
@Composable
internal fun PageColumnBox(
    barsPadding: PaddingValues,
    content: @Composable BoxScope.(columnPadding: PaddingValues) -> Unit,
) {
    val direction = LocalLayoutDirection.current
    Box(
        Modifier
            .fillMaxSize()
            .padding(start = barsPadding.calculateStartPadding(direction), end = barsPadding.calculateEndPadding(direction)),
        contentAlignment = Alignment.TopCenter,
    ) {
        content(PaddingValues(top = barsPadding.calculateTopPadding(), bottom = barsPadding.calculateBottomPadding()))
    }
}
