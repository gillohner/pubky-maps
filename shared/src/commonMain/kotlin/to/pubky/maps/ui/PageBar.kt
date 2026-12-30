package to.pubky.maps.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp

/** Most lines a [PageBarTitle] wraps across at large fonts before cutting with an ellipsis. */
private const val PAGE_BAR_TITLE_MAX_LINES = 3

/** Horizontal inset inside Material 3's `TopAppBar`, matching its 16 dp edge alignment. */
private val TopAppBarHorizontalPadding = 4.dp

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
 * on a screen narrower than [maxWidth] it spans the full width. The column goes in a [PageColumnBox],
 * so both share a centre.
 *
 * The [title] gets [Space.sm] above and below so multi-line titles (wrapped titles or [WriteBar]
 * subtitles at 200 % font) keep breathing room instead of meeting the top edge and the page below
 * when they grow past `TopAppBar`'s 64 dp minimum height; single-line titles at normal font keep
 * their height inside 64 dp unchanged. When [stackOverflowingTitle] is true (the default) and
 * [navigationIcon] and [actions] leave less room than the title's longest word (for example
 * `"Edit collection"` beside `Save` on a 280 dp split screen at 200 % font), [title] moves onto
 * its own full-width row below them so words never break in half; interactive inputs such as a
 * search field pass `false` so they stay beside the buttons.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PageBar(
    maxWidth: Dp,
    title: @Composable () -> Unit,
    navigationIcon: @Composable () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    stackOverflowingTitle: Boolean = true,
) {
    val colors = TopAppBarDefaults.topAppBarColors()
    val titleStyle = MaterialTheme.typography.titleLarge
    val minRowHeight = TopAppBarDefaults.TopAppBarExpandedHeight
    Surface(
        color = colors.containerColor,
        modifier = Modifier.fillMaxWidth().semantics { isTraversalGroup = true },
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .windowInsetsPadding(TopAppBarDefaults.windowInsets),
            contentAlignment = Alignment.TopCenter,
        ) {
            Layout(
                contents =
                    listOf(
                        {
                            CompositionLocalProvider(LocalContentColor provides colors.navigationIconContentColor) {
                                Box { navigationIcon() }
                            }
                        },
                        {
                            CompositionLocalProvider(LocalContentColor provides colors.titleContentColor) {
                                ProvideTextStyle(titleStyle) {
                                    Box(Modifier.padding(vertical = Space.sm)) { title() }
                                }
                            }
                        },
                        {
                            CompositionLocalProvider(LocalContentColor provides colors.actionIconContentColor) {
                                Row(
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically,
                                    content = actions,
                                )
                            }
                        },
                    ),
                modifier = Modifier.widthIn(max = maxWidth).fillMaxWidth(),
            ) { (navParts, titleParts, actionParts), constraints ->
                val loose = constraints.copy(minWidth = 0, minHeight = 0)
                val navPlaceable = navParts.firstOrNull()?.measure(loose)
                val actPlaceable = actionParts.firstOrNull()?.measure(loose)
                val navW = navPlaceable?.width ?: 0
                val actW = actPlaceable?.width ?: 0
                val navH = navPlaceable?.height ?: 0
                val actH = actPlaceable?.height ?: 0
                val hPad = TopAppBarHorizontalPadding.roundToPx()
                val pagePad = Space.lg.roundToPx()
                val minRowH = minRowHeight.roundToPx()
                val titleStart = if (navW > 0) maxOf(hPad + navW + hPad, pagePad) else pagePad
                val titlePart = titleParts.single()
                val barWidth =
                    if (constraints.hasBoundedWidth) {
                        constraints.maxWidth
                    } else {
                        val actEnd = if (actW > 0) actW + hPad * 2 else pagePad
                        constraints.constrainWidth(
                            maxOf(
                                navW + actW + pagePad * 2,
                                titleStart + titlePart.maxIntrinsicWidth(Constraints.Infinity) + actEnd,
                            ),
                        )
                    }
                val titleEndBeside = if (actW > 0) minOf(barWidth - hPad - actW - hPad, barWidth - pagePad) else barWidth - pagePad
                val middleWidth = (titleEndBeside - titleStart).coerceAtLeast(0)
                val fullWidth = (barWidth - pagePad * 2).coerceAtLeast(0)
                val beside =
                    !stackOverflowingTitle ||
                        fullWidth <= middleWidth ||
                        titlePart.minIntrinsicWidth(Constraints.Infinity) <= middleWidth
                val titleMaxWidth = if (beside) middleWidth else fullWidth
                val topRowMinH = maxOf(minRowH, navH, actH)
                val titleMaxHeight =
                    if (beside) {
                        constraints.maxHeight
                    } else if (constraints.hasBoundedHeight) {
                        (constraints.maxHeight - topRowMinH).coerceAtLeast(0)
                    } else {
                        Constraints.Infinity
                    }
                val titlePlaceable =
                    titlePart.measure(
                        Constraints(
                            minWidth = 0,
                            maxWidth = titleMaxWidth,
                            minHeight = 0,
                            maxHeight = titleMaxHeight,
                        ),
                    )
                val topRowH = if (beside) maxOf(topRowMinH, titlePlaceable.height) else topRowMinH
                val totalHeight = constraints.constrainHeight(if (beside) topRowH else topRowH + titlePlaceable.height)
                layout(barWidth, totalHeight) {
                    navPlaceable?.placeRelative(hPad, (topRowH - navH) / 2)
                    actPlaceable?.placeRelative(barWidth - hPad - actW, (topRowH - actH) / 2)
                    if (beside) {
                        titlePlaceable.placeRelative(titleStart, (topRowH - titlePlaceable.height) / 2)
                    } else {
                        titlePlaceable.placeRelative(pagePad, topRowH)
                    }
                }
            }
        }
    }
}

/** A [PageBar] title that wraps across lines at large fonts instead of cutting on one line. */
@Composable
internal fun PageBarTitle(
    text: String,
    modifier: Modifier = Modifier,
    maxLines: Int = PAGE_BAR_TITLE_MAX_LINES,
) {
    Text(
        text = text,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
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
