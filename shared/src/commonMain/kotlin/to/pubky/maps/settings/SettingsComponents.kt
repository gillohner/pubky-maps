package to.pubky.maps.settings

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Badge
import to.pubky.maps.ui.BadgeTone
import to.pubky.maps.ui.ListRow
import to.pubky.maps.ui.PageBar
import to.pubky.maps.ui.PageBarTitle
import to.pubky.maps.ui.PageColumnBox
import to.pubky.maps.ui.PageWidth
import to.pubky.maps.ui.RowEnd
import to.pubky.maps.ui.Space

/** A settings page: a top bar with a back arrow and a list, both centred on wide screens. */
@Composable
internal fun SettingsPage(
    title: String,
    onBack: () -> Unit,
    snackbarHost: @Composable () -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    SettingsScaffold(title, onBack, snackbarHost) { barsPadding -> SettingsList(barsPadding, rememberLazyListState(), content) }
}

/**
 * A settings page's top bar with a back arrow over [body], which gets the room the bars take; for a page
 * whose list needs that room before it is laid out (a drag scrolls the list when it nears the bars).
 * The bar is capped and centred with the list ([PageBar]), so on a tablet the arrow sits over the
 * rows' start and the title over their text, not at the screen's edge.
 */
@Composable
internal fun SettingsScaffold(
    title: String,
    onBack: () -> Unit,
    snackbarHost: @Composable () -> Unit = {},
    body: @Composable (barsPadding: PaddingValues) -> Unit,
) {
    Scaffold(
        snackbarHost = snackbarHost,
        topBar = {
            PageBar(
                maxWidth = PageWidth,
                title = { PageBarTitle(title) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(AppIcons.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { padding -> body(padding) }
}

/** A settings page's list under its bars, centred on wide screens. */
@Composable
internal fun SettingsList(
    barsPadding: PaddingValues,
    state: LazyListState,
    content: LazyListScope.() -> Unit,
) {
    PageColumnBox(barsPadding) { columnPadding ->
        LazyColumn(
            state = state,
            contentPadding = columnPadding,
            modifier = Modifier.widthIn(max = PageWidth).fillMaxWidth(),
            content = content,
        )
    }
}

/** A row that opens another settings page: [icon], title, one line, and a chevron. */
@Composable
internal fun LinkRow(
    title: String,
    summary: String,
    onClick: () -> Unit,
    icon: ImageVector? = null,
) {
    ListRow(title = title, summary = summary, end = RowEnd.Page, icon = icon, onClick = onClick, onClickLabel = "Open")
}

/** A row with a switch. The whole row is one control, so TalkBack reads title, summary and state together. */
@Composable
internal fun SwitchRow(
    title: String,
    summary: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    icon: ImageVector? = null,
) {
    ListRow(title = title, summary = summary, end = RowEnd.Toggle(checked), icon = icon, onCheckedChange = onCheckedChange)
}

/**
 * A row's [title] with its [badge] ("Public", "Synonym") right after the title on its line while the
 * title fits beside it on one line, else under the title. A list row takes it as its headline, not
 * the badge as trailing content, so the row's supporting text keeps the row's full width: a trailing
 * badge would take its width from every line of that text, at a large font most of each line.
 */
@Composable
fun TitleWithBadge(
    title: String,
    badge: String,
    modifier: Modifier = Modifier,
    badgeIcon: ImageVector? = null,
    badgeTone: BadgeTone = BadgeTone.Neutral,
) {
    Layout(
        content = {
            Text(title)
            Badge(badge, icon = badgeIcon, tone = badgeTone)
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val (titleText, badgeBox) = measurables
        // The badge's own width from its intrinsics, not from its placeable: when a parent asks this
        // layout for its intrinsic height, Compose measures stand-ins as wide as the constraints.
        val badgeWidth = badgeBox.maxIntrinsicWidth(Constraints.Infinity)
        val titleWidth = titleText.maxIntrinsicWidth(Constraints.Infinity)
        val gap = BadgeGap.roundToPx()
        val width =
            if (constraints.hasBoundedWidth) {
                constraints.maxWidth
            } else {
                constraints.constrainWidth(titleWidth + gap + badgeWidth)
            }
        val badgePlaceable = badgeBox.measure(Constraints(maxWidth = width))
        val room = width - gap - badgeWidth
        if (titleWidth <= room) {
            val titlePlaceable = titleText.measure(Constraints(maxWidth = room))
            val height = constraints.constrainHeight(maxOf(titlePlaceable.height, badgePlaceable.height))
            layout(width, height) {
                titlePlaceable.placeRelative(0, Alignment.CenterVertically.align(titlePlaceable.height, height))
                // Right after the title, not at the line's end: beside a chevron or across a tablet's
                // column it read as a mark of its own.
                badgePlaceable.placeRelative(
                    titlePlaceable.width + gap,
                    Alignment.CenterVertically.align(badgePlaceable.height, height),
                )
            }
        } else {
            val titlePlaceable = titleText.measure(Constraints(maxWidth = width))
            val under = BadgeUnderTitle.roundToPx()
            val height = constraints.constrainHeight(titlePlaceable.height + under + badgePlaceable.height)
            layout(width, height) {
                titlePlaceable.placeRelative(0, 0)
                badgePlaceable.placeRelative(0, titlePlaceable.height + under)
            }
        }
    }
}

/** The least room between a title and the badge on its line. */
private val BadgeGap = Space.sm

/** The room between a title and the badge under it, as a server row's badge under its address. */
private val BadgeUnderTitle = Space.xs
