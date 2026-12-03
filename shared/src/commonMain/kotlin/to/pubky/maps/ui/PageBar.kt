package to.pubky.maps.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

/**
 * A page's top bar for a page whose content is a column capped at [maxWidth] and centred: the bar's
 * colour and the system bars' top and side insets span the screen, while its back or close button,
 * title and [actions] are capped and centred with the column. On a wide screen (a tablet, a phone in
 * landscape) the button's icon then starts where the content does and the actions end where it ends,
 * not at the screen's edges, 300 dp and more away from them; on a screen narrower than [maxWidth]
 * it is a plain [TopAppBar].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageBar(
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
