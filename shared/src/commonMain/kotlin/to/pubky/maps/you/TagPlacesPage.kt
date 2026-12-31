package to.pubky.maps.you

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.PageBar
import to.pubky.maps.ui.PageBarTitle
import to.pubky.maps.ui.PageColumnBox
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.PageWidth
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.factsLine
import to.pubky.maps.write.ROW_LINES
import to.pubky.maps.write.RowFacts

/**
 * Wrapping cloud of the user's tags on the You page: each distinct tag appears once with its place
 * count, ordered by how many places carry it, and opens that tag's places when tapped.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TagCloud(
    groups: List<YouTagGroup>,
    maxCount: Int,
    onSelectTag: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        groups.forEach { group ->
            TagCloudChip(
                group = group,
                maxCount = maxCount,
                onClick = { onSelectTag(group.label) },
            )
        }
    }
}

@Composable
private fun TagCloudChip(
    group: YouTagGroup,
    maxCount: Int,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val isTop = maxCount >= 3 && group.count >= 3
    val isMulti = !isTop && maxCount >= 2 && group.count >= 2
    val container =
        when {
            isTop -> colors.primaryContainer
            isMulti -> colors.secondaryContainer
            else -> colors.surfaceContainerHigh
        }
    val content =
        when {
            isTop -> colors.onPrimaryContainer
            isMulti -> colors.onSecondaryContainer
            else -> colors.onSurface
        }
    val textStyle = if (isTop) MaterialTheme.typography.titleMedium else MaterialTheme.typography.labelLarge
    val placesCountText = tagPlaceCountText(group.count)
    val spoken =
        buildString {
            append("${group.label}, $placesCountText")
            if (group.hasPending) append(", not sent yet")
        }
    Box(
        Modifier
            .widthIn(min = TouchTarget)
            .heightIn(min = TouchTarget)
            .clip(MaterialTheme.shapes.small)
            .clickable(onClickLabel = "Open $placesCountText", role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = spoken },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = container,
            contentColor = content,
        ) {
            Row(
                Modifier
                    .heightIn(min = TouchTarget - Space.md)
                    .padding(
                        start = if (group.hasPending) Space.sm else Space.md,
                        end = Space.md,
                        top = Space.xs,
                        bottom = Space.xs,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (group.hasPending) {
                    LabelIcon(AppIcons.Schedule, contentDescription = null)
                    Spacer(Modifier.width(Space.sm))
                }
                Text(
                    text = group.label,
                    style = textStyle,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(Space.sm))
                Text(
                    text = group.count.toString(),
                    style = textStyle,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }
}

/**
 * Full-page list of every map place carrying one selected tag from the You tag cloud, with Back
 * returning to You at its previous scroll position and each place row opening that place on the map.
 */
@Composable
internal fun TagPlacesPage(
    group: YouTagGroup,
    onOpenPlace: ((place: String) -> Unit)?,
    onBack: () -> Unit,
) {
    SystemBack(enabled = true, onBack = onBack)
    Scaffold(
        topBar = {
            PageBar(
                maxWidth = PageWidth,
                title = { PageBarTitle(group.label, modifier = Modifier.semantics { heading() }) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(AppIcons.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        },
    ) { barsPadding ->
        PageColumnBox(barsPadding) { columnPadding ->
            LazyColumn(
                contentPadding = columnPadding,
                modifier = Modifier.widthIn(max = PageWidth).fillMaxWidth(),
            ) {
                item(key = "summary") { PageIntro(tagPlacesSummary(group)) }
                items(group.places, key = { it.place }) { place ->
                    ListItem(
                        headlineContent = { Text(place.placeName, maxLines = ROW_LINES, overflow = TextOverflow.Ellipsis) },
                        supportingContent =
                            if (place.supporting != null || place.pending) {
                                {
                                    Column {
                                        place.supporting?.let {
                                            Text(it, maxLines = SUPPORTING_MAX_LINES, overflow = TextOverflow.Ellipsis)
                                        }
                                        if (place.pending) RowFacts(facts = null, kept = null, pending = true)
                                    }
                                }
                            } else {
                                null
                            },
                        leadingContent = {
                            Icon(
                                AppIcons.Place,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        modifier =
                            if (onOpenPlace != null) {
                                Modifier.clickable(onClickLabel = "Open place") { onOpenPlace(place.place) }
                            } else {
                                Modifier
                            },
                    )
                }
            }
        }
    }
}

internal fun tagPlaceCountText(count: Int): String = if (count == 1) "1 place" else "$count places"

internal fun tagPlacesSummary(group: YouTagGroup): String {
    val countText = tagPlaceCountText(group.count)
    val pending = group.places.count { it.pending }
    return if (pending > 0) factsLine(countText, "$pending not sent yet") else countText
}
