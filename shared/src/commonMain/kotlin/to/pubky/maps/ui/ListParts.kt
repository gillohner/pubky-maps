package to.pubky.maps.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/*
 * The parts every list page is made of (Settings and its pages, Offline maps, Bookmarks, Account and
 * the write pages; Search shares SectionHeader): one group title, one intro paragraph, one badge,
 * one radio row and one row family. A page takes these instead of drawing its own, so a title, a
 * paragraph or a row looks the same on every page.
 */

/** The room around a group title on a list page: [Space.xl] over it, [Space.sm] under it. */
internal val SectionHeaderPadding = PaddingValues(start = Space.lg, end = Space.lg, top = Space.xl, bottom = Space.sm)

/** The room around an intro paragraph on a list page. */
internal val PageIntroPadding = PaddingValues(horizontal = Space.lg, vertical = Space.sm)

/**
 * A group's title on a list page, `titleSmall` in `primary`; TalkBack announces it as a heading. A
 * page whose column already has its margins (a write page) passes [padding] `PaddingValues(0.dp)`.
 * A sheet's or a place page's section titles are `titleMedium` (`place/PlacePage.kt`): they head a
 * part of one thing, not a group of rows.
 */
@Composable
fun SectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    padding: PaddingValues = SectionHeaderPadding,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(padding).semantics { heading() },
    )
}

/**
 * A paragraph that explains a page or stands in for its empty list: `bodyMedium` in
 * `onSurfaceVariant` (AA on every surface of both themes). [padding] as [SectionHeader]'s.
 */
@Composable
fun PageIntro(
    text: String,
    modifier: Modifier = Modifier,
    padding: PaddingValues = PageIntroPadding,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.padding(padding),
    )
}

/** How a [Badge] stands out: [Neutral] for a fact ("Synonym", "On this phone"), [Public] for what anyone can read. */
enum class BadgeTone { Neutral, Public }

/**
 * A small label beside or under a row's text: "Synonym", "Public", "On this phone". `labelMedium` on
 * `secondaryContainer`, or `tertiaryContainer` for [BadgeTone.Public], with an optional [icon] before
 * its word, sized with the text so it grows with the font.
 */
@Composable
fun Badge(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tone: BadgeTone = BadgeTone.Neutral,
) {
    val public = tone == BadgeTone.Public
    Surface(
        color = if (public) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer,
        contentColor = if (public) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSecondaryContainer,
        shape = MaterialTheme.shapes.small,
        modifier = modifier,
    ) {
        Row(Modifier.padding(horizontal = Space.sm, vertical = BadgeVerticalPadding), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                TextIcon(icon, contentDescription = null, size = BadgeIconSize)
                Spacer(Modifier.width(Space.xs))
            }
            Text(text, style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** A badge's room above and below its word: off the spacing steps, as Material's own badge, to keep it one line of small text high. */
private val BadgeVerticalPadding = 2.dp

/** The icon in a badge, in sp so it grows with the word beside it. */
private val BadgeIconSize = 14.sp

/**
 * One choice of a radio group (a dialog's or a form's): the button, then [title] in `bodyLarge` and
 * an optional [summary] under it. The whole row is the one control TalkBack reads.
 */
@Composable
fun RadioRow(
    selected: Boolean,
    title: String,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
) {
    Row(
        verticalAlignment = if (summary == null) Alignment.CenterVertically else Alignment.Top,
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = TouchTarget)
                .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
                .padding(vertical = Space.md),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.padding(start = Space.lg)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (summary != null) {
                Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** What a [ListRow] ends in, which says what a tap on it does. */
sealed interface RowEnd {
    /** Opens a page: a chevron. */
    data object Page : RowEnd

    /** Opens a link in the browser: `open_in_new`. */
    data object Link : RowEnd

    /** A switch; the whole row toggles it. */
    data class Toggle(
        val checked: Boolean,
    ) : RowEnd

    /** Nothing: the row only informs, or opens a dialog whose value its summary shows. */
    data object None : RowEnd
}

/**
 * The one row of a list page: a 24 dp [icon] in `onSurfaceVariant` (text then starts at 56 dp; a
 * page of one kind of item, as the regions or the servers, has none and its text starts at 16 dp),
 * the [title] in `bodyLarge`, one [summary] line, and [end]. [onClick] null with [RowEnd.None] makes
 * a row that only informs: TalkBack reads it as one, and it takes no tap. A [RowEnd.Toggle] row calls
 * [onCheckedChange]. [leading] replaces the icon (the Account row's avatar), [trailing] the end's
 * mark (a ring while the row's action runs), [headline] the title's text (a title with a badge) and
 * [supporting] the summary's (a line with a badge).
 */
@Composable
fun ListRow(
    title: String,
    summary: String?,
    end: RowEnd,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    leading: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    onClickLabel: String? = null,
    onCheckedChange: (Boolean) -> Unit = {},
    titleMaxLines: Int = Int.MAX_VALUE,
    trailing: (@Composable () -> Unit)? = null,
    headline: (@Composable () -> Unit)? = null,
    supporting: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
) {
    val action =
        when {
            !enabled -> {
                Modifier.semantics(mergeDescendants = true) { disabled() }
            }

            end is RowEnd.Toggle -> {
                Modifier.toggleable(value = end.checked, role = Role.Switch, onValueChange = onCheckedChange)
            }

            onClick != null -> {
                Modifier.clickable(
                    onClickLabel = onClickLabel ?: if (end == RowEnd.Link) "Open in the browser" else null,
                    role = if (end == RowEnd.Link) Role.Button else null,
                    onClick = onClick,
                )
            }

            else -> {
                Modifier.semantics(mergeDescendants = true) {}
            }
        }
    val look = if (enabled) modifier else modifier.alpha(DISABLED_ROW_ALPHA)
    ListItem(
        headlineContent = headline ?: { Text(title, maxLines = titleMaxLines, overflow = TextOverflow.Ellipsis) },
        supportingContent = supporting ?: summary?.let { { Text(it) } },
        leadingContent =
            leading ?: icon?.let {
                { Icon(it, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            },
        trailingContent =
            trailing ?: when (end) {
                RowEnd.Page -> {
                    { EndMark(AppIcons.ChevronRight) }
                }

                RowEnd.Link -> {
                    { EndMark(AppIcons.OpenInNew) }
                }

                is RowEnd.Toggle -> {
                    { Switch(checked = end.checked, onCheckedChange = null) }
                }

                RowEnd.None -> {
                    null
                }
            },
        modifier = look.then(action),
    )
}

private const val DISABLED_ROW_ALPHA = 0.38f

/** A row's chevron or link mark: it shows what the row's tap does, which the row's own label says to TalkBack. */
@Composable
private fun EndMark(icon: ImageVector) {
    Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.clearAndSetSemantics { })
}

/**
 * TalkBack custom actions for a reorderable row (Move up, Move down, and optionally Remove), used
 * where a drag handle cannot be dragged by TalkBack (WCAG 2.5.7).
 */
internal fun reorderAccessibilityActions(
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRemove: (() -> Unit)? = null,
): List<CustomAccessibilityAction> =
    buildList {
        if (canMoveUp) {
            add(
                CustomAccessibilityAction("Move up") {
                    onMoveUp()
                    true
                },
            )
        }
        if (canMoveDown) {
            add(
                CustomAccessibilityAction("Move down") {
                    onMoveDown()
                    true
                },
            )
        }
        if (onRemove != null) {
            add(
                CustomAccessibilityAction("Remove") {
                    onRemove()
                    true
                },
            )
        }
    }

/** The 48 dp drag handle box at the end of a reorderable row; TalkBack uses [reorderAccessibilityActions] instead. */
@Composable
internal fun DragHandleBox(
    handleModifier: Modifier,
    tag: String,
) {
    Box(handleModifier.size(TouchTarget).testTag(tag), contentAlignment = Alignment.Center) {
        Icon(AppIcons.DragHandle, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
