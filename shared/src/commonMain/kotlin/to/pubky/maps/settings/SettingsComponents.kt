package to.pubky.maps.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.PageBar

/** Settings lists stop growing wider than this on tablets, so rows and their switches stay together. */
private val MaxContentWidth = 720.dp

/** A settings page: a top bar with a back arrow and a list, both centred on wide screens. */
@Composable
internal fun SettingsPage(
    title: String,
    onBack: () -> Unit,
    content: LazyListScope.() -> Unit,
) {
    SettingsScaffold(title, onBack) { barsPadding -> SettingsList(barsPadding, rememberLazyListState(), content) }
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
    body: @Composable (barsPadding: PaddingValues) -> Unit,
) {
    Scaffold(
        topBar = {
            PageBar(
                maxWidth = MaxContentWidth,
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            state = state,
            contentPadding = barsPadding,
            modifier = Modifier.widthIn(max = MaxContentWidth).fillMaxWidth(),
            content = content,
        )
    }
}

/** A group title; TalkBack announces it as a heading. */
@Composable
internal fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier =
            Modifier
                .padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp)
                .semantics { heading() },
    )
}

/** A line of explanation at the top of a settings page. */
@Composable
internal fun PageIntro(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
    )
}

/** A row that opens another settings page. */
@Composable
internal fun LinkRow(
    title: String,
    summary: String,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = { Text(summary) },
        modifier = Modifier.clickable(onClickLabel = "Open", onClick = onClick),
    )
}

/** A row with a switch. The whole row is one control, so TalkBack reads title, summary and state together. */
@Composable
internal fun SwitchRow(
    title: String,
    summary: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    ListItem(
        headlineContent = { Text(title) },
        supportingContent = if (summary != null) ({ Text(summary) }) else null,
        trailingContent = { Switch(checked = checked, onCheckedChange = null) },
        modifier = Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
    )
}

/** A small label next to a server or a kind of data: "Synonym", "Public". */
@Composable
internal fun Badge(
    text: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = MaterialTheme.shapes.small,
        modifier = modifier,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

/**
 * A row's [title] with its [badge] ("Public", "Synonym") at the end of the title's line while the
 * title fits beside it on one line, else under the title. A list row takes it as its headline, not
 * the badge as trailing content, so the row's supporting text keeps the row's full width: a trailing
 * badge would take its width from every line of that text, at a large font most of each line.
 */
@Composable
internal fun TitleWithBadge(
    title: String,
    badge: String,
    modifier: Modifier = Modifier,
) {
    Layout(
        content = {
            Text(title)
            Badge(badge)
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val (titleText, badgeBox) = measurables
        val badgePlaceable = badgeBox.measure(constraints.copy(minWidth = 0, minHeight = 0))
        val titleWidth = titleText.maxIntrinsicWidth(constraints.maxHeight)
        val gap = BadgeGap.roundToPx()
        val width =
            if (constraints.hasBoundedWidth) constraints.maxWidth else titleWidth + gap + badgePlaceable.width
        val room = width - gap - badgePlaceable.width
        if (titleWidth <= room) {
            val titlePlaceable = titleText.measure(Constraints(maxWidth = room))
            val height = maxOf(titlePlaceable.height, badgePlaceable.height)
            layout(width, height) {
                titlePlaceable.placeRelative(0, Alignment.CenterVertically.align(titlePlaceable.height, height))
                badgePlaceable.placeRelative(
                    width - badgePlaceable.width,
                    Alignment.CenterVertically.align(badgePlaceable.height, height),
                )
            }
        } else {
            val titlePlaceable = titleText.measure(Constraints(maxWidth = width))
            val under = BadgeUnderTitle.roundToPx()
            layout(width, titlePlaceable.height + under + badgePlaceable.height) {
                titlePlaceable.placeRelative(0, 0)
                badgePlaceable.placeRelative(0, titlePlaceable.height + under)
            }
        }
    }
}

/** The least room between a title and the badge on its line. */
private val BadgeGap = 8.dp

/** The room between a title and the badge under it, as a server row's badge under its address. */
private val BadgeUnderTitle = 4.dp
