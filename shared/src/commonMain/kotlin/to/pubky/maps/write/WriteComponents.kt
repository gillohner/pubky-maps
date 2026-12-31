package to.pubky.maps.write

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Badge
import to.pubky.maps.ui.BadgeTone
import to.pubky.maps.ui.PageBar
import to.pubky.maps.ui.PageBarTitle
import to.pubky.maps.ui.PageIntro
import to.pubky.maps.ui.SectionHeader
import to.pubky.maps.ui.TextIcon
import to.pubky.maps.ui.factsLine
import to.pubky.maps.ui.keepFactSeparators
import kotlin.math.roundToInt

/**
 * Write pages are capped at this width and centred on wide screens, as the settings pages are;
 * unlike theirs, a write page's bar is capped too, so Close and Post or Send line up with the
 * fields, as in a dialog.
 */
private val MaxWriteWidth = 640.dp

/**
 * The space after a write page's bar action, on top of the bar's own 4 dp: a filled button (Post,
 * Send) has no touch padding around it, as an icon button has, so the bar alone would leave it 4 dp
 * from the bar's end; with this it ends 16 dp from it, in line with the fields' end.
 */
internal val WriteActionEndPadding = 12.dp

/** Most lines a [WriteBar] place subtitle wraps across at large fonts before cutting with an ellipsis. */
internal const val WRITE_BAR_PLACE_MAX_LINES = 2

/** Where a thing of the user's is kept, in two words: "Public", "Private", "On this phone". */
val Kept.badgeText: String
    get() =
        when (this) {
            Kept.Public -> "Public"
            Kept.Private -> "Private"
            Kept.Phone -> "On this phone"
        }

/** What [Kept] means, in one sentence. */
val Kept.explanation: String
    get() =
        when (this) {
            Kept.Public -> "Anyone can read it and see that it is yours."
            Kept.Private -> "On your homeserver, not public. The homeserver's operator can read it."
            Kept.Phone -> "Only on this phone. Pubky Maps never uploads it."
        }

/**
 * A write field's count of what it holds against its limit, "16 / 2000", with no-break spaces: at
 * a large font a note wraps, and a count split over two lines ("16 /" above "2000") misreads.
 */
internal fun countText(
    count: Int,
    max: Int,
): String = "$count\u00A0/\u00A0$max"

/** How a write that is not sent yet is described: on screen beside the clock, and to screen readers. */
internal fun pendingText(
    waiting: Boolean,
    busy: Boolean,
): String =
    when {
        waiting && busy -> "Waiting: your homeserver is busy"
        waiting -> "Waiting for a connection"
        else -> "Sending…"
    }

/**
 * A row's facts in words ([rowFactsText]: "2 places · not sent yet"), with the clock of what waits to
 * be sent ([pending]) before its first word. The clock sits on the first line and the lines after it
 * start under it, on the whole width, as Google Maps draws a fact's icon; a clock beside the text
 * would leave it a column 34 dp narrower at 200 % font. The clock is decoration: the words say it to
 * TalkBack. It is placed in the text's own coordinates, so the text is measured at its content's
 * width: a caller gives it no minimum width.
 */
@Composable
internal fun FactsText(
    facts: String?,
    pending: Boolean,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
) {
    val text = rowFactsText(facts, pending)
    if (!pending) {
        Text(text, modifier = modifier, style = style, color = color)
        return
    }
    val density = LocalDensity.current
    val iconPx = with(density) { PendingIconSize.toPx() }
    val roomPx = with(density) { PendingClockRoom.toPx() }
    // Where the clock goes, from the text's layout and read only while placing it: a new layout moves
    // the clock without composing again. It stands just before the first glyph on the paragraph's own
    // start side: English in a right-to-left layout is a left-to-right paragraph aligned to the right,
    // so the layout's start would put the clock over the words.
    var clockAt by remember { mutableStateOf(IntOffset.Zero) }
    Box(modifier) {
        Text(
            text,
            style = style.merge(TextStyle(textIndent = TextIndent(firstLine = PendingClockRoom))),
            color = color,
            onTextLayout = { layout ->
                val first = layout.getBoundingBox(0)
                val x =
                    if (layout.getParagraphDirection(0) == ResolvedTextDirection.Ltr) {
                        first.left - roomPx
                    } else {
                        first.right + roomPx - iconPx
                    }
                val y = (layout.getLineTop(0) + layout.getLineBottom(0) - iconPx) / 2
                clockAt = IntOffset(x.roundToInt(), y.roundToInt())
            },
        )
        TextIcon(
            AppIcons.Schedule,
            contentDescription = null,
            size = PendingIconSize,
            modifier = Modifier.align(AbsoluteAlignment.TopLeft).absoluteOffset { clockAt }.testTag(PENDING_CLOCK_TAG),
        )
    }
}

/**
 * A row's facts and marks: [facts] ("2 places"), the badge of where it is kept when that differs
 * from the page ([kept] not null), and the clock of what waits to be sent ([pending]), on Bookmarks,
 * You, Routes and a tag's places.
 */
@Composable
internal fun RowFacts(
    facts: String?,
    kept: Kept?,
    pending: Boolean,
) {
    when {
        kept != null && (facts != null || pending) -> KeptLine(kept) { FactsText(facts, pending) }
        kept != null -> KeptBadge(kept)
        else -> FactsText(facts, pending)
    }
}

/** A row's facts in words: "2 places", "2 places · not sent yet", "Not sent yet". */
internal fun rowFactsText(
    facts: String?,
    pending: Boolean,
): String = factsLine(facts?.let(::keepFactSeparators), "not sent yet".takeIf { pending }).replaceFirstChar { it.uppercase() }

/** The test tag of the clock before "Not sent yet" ([FactsText]). */
const val PENDING_CLOCK_TAG = "pending-clock"

/** The clock before "Not sent yet", in sp so it grows with the text. */
private val PendingIconSize = 16.sp

/** The room the clock takes before the first word: the clock and a 4 sp gap, which grow with the text. */
private val PendingClockRoom = 20.sp

/** A small label saying where something is kept, with its icon. Public stands out in the badge's public tone. */
@Composable
fun KeptBadge(
    kept: Kept,
    modifier: Modifier = Modifier,
) {
    Badge(
        text = kept.badgeText,
        modifier = modifier,
        icon =
            when (kept) {
                Kept.Public -> AppIcons.Public
                Kept.Private -> AppIcons.Lock
                Kept.Phone -> AppIcons.PhoneOnly
            },
        tone = if (kept == Kept.Public) BadgeTone.Public else BadgeTone.Neutral,
    )
}

/**
 * The badge and its sentence, shown before a write is sent, at body size in the secondary text
 * colour (WCAG AA in both themes); [more] adds what else the user should know first.
 *
 * The sentence goes beside the badge when it takes no more lines there than on the whole width, else
 * under the badge: at 200 % font the badge takes a third of a phone's width, and beside it the
 * sentence would be a narrow column one line longer or more ("Anyone can read it / and see that it
 * is / yours."). The rule looks at the sentence's own lines, not at the height of the whole note, so
 * the sentence goes under even when the badge's row makes both arrangements about as tall: short
 * ragged lines are what make it hard to read.
 */
@Composable
fun KeptNote(
    kept: Kept,
    modifier: Modifier = Modifier,
    more: String? = null,
) {
    BadgeWithText(
        kept = kept,
        centred = false,
        modifier = modifier,
        text = { NoteText(listOfNotNull(kept.explanation, more).joinToString(" ")) },
    )
}

/**
 * The badge of a collection or bookmark with a short line of facts after it ("2 places", "Full: 100 of
 * 100 places", "Not sent yet"), in the [text]'s own style. By [KeptNote]'s rule the line goes under the
 * badge when beside it would take more lines than on the whole width: at 200 % font the badge takes a
 * third of a phone's row and "0 places" broke into "0 / places" beside it. Beside, the two are centred
 * on each other, as a Row draws them. It takes the whole width it is given, as the Column or list item
 * it sits in does.
 */
@Composable
fun KeptLine(
    kept: Kept,
    modifier: Modifier = Modifier,
    text: @Composable () -> Unit,
) {
    BadgeWithText(kept = kept, centred = true, modifier = modifier, text = text)
}

/**
 * [KeptBadge] with [text] beside it when the text takes no more lines there than on the whole width,
 * else under it on the whole width. Beside, [centred] centres the two on each other; otherwise both
 * start at the top, as a note's first line reads next to the badge.
 */
@Composable
private fun BadgeWithText(
    kept: Kept,
    centred: Boolean,
    modifier: Modifier,
    text: @Composable () -> Unit,
) {
    Layout(
        contents = listOf({ KeptBadge(kept) }, text),
        modifier = modifier,
    ) { (badgeParts, textParts), constraints ->
        val badgePart = badgeParts.single()
        val textPart = textParts.single()
        val sideGap = KeptNoteSideGap.roundToPx()
        // The badge's own width from its intrinsics, not from its placeable: when a parent asks this
        // layout for its intrinsic height, Compose measures stand-ins as wide as the constraints.
        val badgeWidth = badgePart.maxIntrinsicWidth(Constraints.Infinity)
        val width =
            if (constraints.hasBoundedWidth) {
                constraints.maxWidth
            } else {
                constraints.constrainWidth(badgeWidth + sideGap + textPart.maxIntrinsicWidth(Constraints.Infinity))
            }
        val badge = badgePart.measure(Constraints(maxWidth = width))
        val sideWidth = (width - badgeWidth - sideGap).coerceAtLeast(0)
        // Text of the same style grows by whole lines, so the taller one is the one with more lines.
        val beside = sideWidth > 0 && textPart.minIntrinsicHeight(sideWidth) <= textPart.minIntrinsicHeight(width)
        val placed = textPart.measure(Constraints(maxWidth = if (beside) sideWidth else width))
        val underGap = KeptNoteUnderGap.roundToPx()
        val height =
            constraints.constrainHeight(
                if (beside) maxOf(badge.height, placed.height) else badge.height + underGap + placed.height,
            )
        val textTop =
            when {
                !beside -> badge.height + underGap
                centred -> Alignment.CenterVertically.align(placed.height, maxOf(badge.height, placed.height))
                else -> 0
            }
        // The text's baselines are the line's: the badge's smaller type has baselines of its own, and a
        // list item that saw two would take the line for two and grow to three lines' height.
        val baselines =
            listOf<AlignmentLine>(FirstBaseline, LastBaseline)
                .filter { placed[it] != AlignmentLine.Unspecified }
                .associateWith { placed[it] + textTop }
        layout(width, height, baselines) {
            if (!beside) {
                badge.placeRelative(0, 0)
                placed.placeRelative(0, badge.height + underGap)
            } else if (centred) {
                val line = maxOf(badge.height, placed.height)
                // As Row's CenterVertically rounds, so a line beside the badge draws where a Row drew it.
                badge.placeRelative(0, Alignment.CenterVertically.align(badge.height, line))
                placed.placeRelative(badgeWidth + sideGap, Alignment.CenterVertically.align(placed.height, line))
            } else {
                badge.placeRelative(0, 0)
                placed.placeRelative(badgeWidth + sideGap, 0)
            }
        }
    }
}

/** The space between [KeptBadge] and its text beside it, and under it. */
private val KeptNoteSideGap = 8.dp
private val KeptNoteUnderGap = 4.dp

/** A line of explanation on a write page: 14 sp in the secondary text colour, readable in both themes. */
@Composable
fun NoteText(
    text: String,
    modifier: Modifier = Modifier,
) {
    PageIntro(text, modifier, padding = PaddingValues(0.dp))
}

/**
 * A full page for a write: a bar with Close (or Back when [navigationBack] is true), the [title]
 * and the [place] it is about, then [content] (scrolling, above the keyboard). [action] is a
 * filled button at the end of the bar (Post, Send), in line with the fields' end: 16 dp from the
 * screen's edge on a phone in portrait, at the 640 dp column's end on a wider screen, where the
 * navigation button too lines up with the fields' start.
 */
@Composable
fun WritePage(
    title: String,
    place: String?,
    onClose: () -> Unit,
    action: (@Composable RowScope.() -> Unit)? = null,
    snackbarHostState: SnackbarHostState? = null,
    navigationBack: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Scaffold(
        snackbarHost = { snackbarHostState?.let { SnackbarHost(it) } },
        topBar = {
            // Capped with the fields, so on a wide screen the navigation button starts and Post
            // ends where the fields do, not at the screen's edges.
            WriteBar(title, place, onClose, action, navigationBack)
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).imePadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                modifier =
                    Modifier
                        .widthIn(max = MaxWriteWidth)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                content = content,
            )
        }
    }
}

/** [WritePage]'s bar: Close or Back, the title over the place, the action. */
@Composable
private fun WriteBar(
    title: String,
    place: String?,
    onClose: () -> Unit,
    action: (@Composable RowScope.() -> Unit)?,
    navigationBack: Boolean,
) {
    PageBar(
        maxWidth = MaxWriteWidth,
        title = {
            Column {
                PageBarTitle(title)
                place?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = WRITE_BAR_PLACE_MAX_LINES,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        },
        navigationIcon = {
            IconButton(onClick = onClose) {
                Icon(
                    if (navigationBack) AppIcons.ArrowBack else AppIcons.Close,
                    contentDescription = if (navigationBack) "Back" else "Close",
                )
            }
        },
        actions = {
            action?.let {
                Row(Modifier.padding(end = WriteActionEndPadding), verticalAlignment = Alignment.CenterVertically) { it() }
            }
        },
    )
}

/** The globe icon beside **Post** or **Save**, sized in sp so it grows with the button label at 200 % font. */
private val PublicPostIconSize = 18.sp

/** What TalkBack reads on the globe beside **Post** or **Save**. */
internal const val POSTS_ARE_PUBLIC = "Posts are public"

/** Globe icon beside **Post** or **Save** indicating that posts are public; TalkBack reads [description]. */
@Composable
internal fun PublicPostIcon(
    modifier: Modifier = Modifier,
    description: String = POSTS_ARE_PUBLIC,
) {
    TextIcon(
        AppIcons.Public,
        contentDescription = description,
        size = PublicPostIconSize,
        modifier = modifier,
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** A titled group on a write page. */
@Composable
fun WriteSection(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        WriteSectionTitle(title)
        content()
    }
}

/**
 * A write page's group title. It looks like the group titles of Settings, Bookmarks and Offline maps
 * (primary, titleSmall) and TalkBack reads it as a heading, so a screen reader can jump from "Your
 * tags" to "Suggested" as it does between Settings' groups.
 */
@Composable
internal fun WriteSectionTitle(
    title: String,
    modifier: Modifier = Modifier,
) {
    SectionHeader(title, modifier, padding = PaddingValues(0.dp))
}
