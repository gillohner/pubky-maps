package to.pubky.maps.place

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import to.pubky.maps.ui.AppDropdownMenu
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget

/**
 * How a place page action stands out: Directions filled, an icon that is on (Bookmarked, Starting
 * here) tonal, the others outlined.
 */
internal enum class ActionLook { Filled, Tonal, Outlined }

/** A choice in an action's menu ("Open in" lists the apps); [overflowLabel] names it alone in the More menu. */
internal class ActionChoice(
    val label: String,
    val overflowLabel: String,
    val onClick: () -> Unit,
)

/**
 * One action of the place page. [label] is what the button says, or, as an icon, what its tooltip and
 * TalkBack say; it is the state where the action toggles one ("Bookmarked", "Starting here"), and
 * [on] is that state being on. With [choices] the action opens a menu of them instead of acting.
 */
internal class PlaceAction(
    val icon: ImageVector,
    val label: String,
    val look: ActionLook,
    val onClick: () -> Unit = {},
    val choices: List<ActionChoice> = emptyList(),
    val on: Boolean = false,
) {
    /** The look as an icon button. */
    val iconLook: ActionLook
        get() =
            when {
                look == ActionLook.Filled -> ActionLook.Filled
                on -> ActionLook.Tonal
                else -> ActionLook.Outlined
            }
}

/** An icon action's width: its 48 dp touch target, so neighbours' 40 dp circles sit 8 dp apart. */
internal val IconActionSize = TouchTarget

/**
 * The place page's actions: Directions, Bookmark, Start here, the place's other own actions, then Share
 * and Open in, as Google Maps puts Directions first and Share last.
 */
internal fun placeActions(actions: PlacePageActions): List<PlaceAction> =
    buildList {
        actions.onDirections?.let { add(PlaceAction(AppIcons.Directions, "Directions", ActionLook.Filled, it)) }
        actions.onAddStop?.let { add(PlaceAction(AppIcons.Add, "Add stop", ActionLook.Tonal, it)) }
        val writes = actions.writes
        // Bookmark right after Directions, before Start here, as CoMaps (Bookmark, Route from, Route to)
        // and OsmAnd (Favourite first) have it: a place is bookmarked far more often than routed from, so
        // it shares the panel's first line with Directions and stays shown at the largest font.
        if (writes != null) {
            val saved = writes.own.isSaved
            add(
                PlaceAction(
                    if (saved) AppIcons.Bookmark else AppIcons.BookmarkBorder,
                    if (saved) "Bookmarked" else "Bookmark",
                    ActionLook.Tonal,
                    writes.onToggleSave,
                    on = saved,
                ),
            )
        }
        // "Start here", as CoMaps' "Route from" beside its "Route to": directions to the places opened
        // next start from this one (a hotel, a station) instead of the user's position.
        actions.routeStart?.let { start ->
            if (start.chosen) {
                add(PlaceAction(AppIcons.TripOrigin, "Starting here", ActionLook.Tonal, start.onToggle, on = true))
            } else {
                add(PlaceAction(AppIcons.TripOrigin, "Start here", ActionLook.Outlined, start.onToggle))
            }
        }
        if (writes != null) {
            add(PlaceAction(AppIcons.Tag, "Tag", ActionLook.Outlined, writes.onTag))
            add(PlaceAction(AppIcons.Post, "Post", ActionLook.Outlined, writes.onPost))
            add(PlaceAction(AppIcons.AddToList, "Add to collection", ActionLook.Outlined, writes.onAddToList))
        }
        // Without writes Share is the place's own action, so it takes the tonal look Bookmark has.
        actions.onShare?.let {
            add(PlaceAction(AppIcons.Share, "Share", if (writes != null) ActionLook.Outlined else ActionLook.Tonal, it))
        }
        if (actions.openIn.isNotEmpty()) {
            val choices =
                actions.openIn.map { app ->
                    val name = if (app.inBrowser) "${app.title} (web)" else app.title
                    ActionChoice(name, "Open in $name") { actions.onOpenIn(app) }
                }
            add(PlaceAction(AppIcons.OpenInNew, "Open in", ActionLook.Outlined, choices = choices))
        }
    }

/**
 * The place page's actions as its header shows them: [primary] always (Directions with its word, and
 * Bookmark), then [share] and More with [more] (every other action) once the sheet is over its
 * lowest stop. A place with neither Directions nor Bookmark (signed out, no routing) has Share first.
 */
internal class PlaceActionBarItems(
    val primary: List<PlaceAction>,
    val share: PlaceAction?,
    val more: List<PlaceAction>,
)

/** Splits [placeActions] into the header's bar: Directions, Add stop (when a route is open) and Bookmark first, Share, the rest under More. */
internal fun placeActionBar(actions: PlacePageActions): PlaceActionBarItems {
    val all = placeActions(actions)
    val main =
        all.filter {
            it.icon == AppIcons.Directions ||
                it.icon == AppIcons.Add ||
                it.icon == AppIcons.Bookmark ||
                it.icon == AppIcons.BookmarkBorder
        }
    val share = all.firstOrNull { it.icon == AppIcons.Share }
    val rest = all - main.toSet() - listOfNotNull(share).toSet()
    return if (main.isEmpty() && share != null) {
        PlaceActionBarItems(primary = listOf(share), share = null, more = rest)
    } else {
        PlaceActionBarItems(primary = main, share = share, more = rest)
    }
}

/** The same actions with Share under More, after the rest. */
internal fun PlaceActionBarItems.withShareUnderMore(): PlaceActionBarItems =
    if (share == null) this else PlaceActionBarItems(primary, share = null, more = more + share)

/** The same actions with Add stop moved first into More when even [withShareUnderMore] overflows. */
internal fun PlaceActionBarItems.withAddStopUnderMore(): PlaceActionBarItems {
    val addStop = primary.firstOrNull { it.icon == AppIcons.Add } ?: return this
    return PlaceActionBarItems(primary.filterNot { it.icon == AppIcons.Add }, share = share, more = listOf(addStop) + more)
}

/**
 * Width of a labelled button (`Directions`, or `Add stop` when [includeAddStopLabelled] is true) plus
 * icon buttons in [items], to decide whether Share stays in the bar and whether `Add stop` fits with
 * its words.
 */
@Composable
private fun fitsInOneLine(
    items: PlaceActionBarItems,
    width: Dp,
    includeAddStopLabelled: Boolean = false,
): Boolean {
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge
    val density = LocalDensity.current
    val labelled =
        items.primary.filter {
            it.look == ActionLook.Filled || (includeAddStopLabelled && it.icon == AppIcons.Add)
        }
    val words =
        labelled.sumOf { action ->
            with(density) {
                measurer
                    .measure(action.label, style)
                    .size.width
                    .toDp()
                    .value
                    .toDouble()
            }
        }
    // Labelled button: 16 + 18 dp icon (in sp) + 8 + words + 24; 4 dp gaps sit between primary items.
    val icon = with(density) { 18.sp.toDp() }
    val buttons = labelled.size * (16.dp + icon + Space.sm + 24.dp).value + words
    val primaryGaps = (items.primary.size - 1).coerceAtLeast(0) * Space.xs.value
    val icons = (items.primary.size - labelled.size) + (if (items.share != null) 1 else 0) + (if (items.more.isNotEmpty()) 1 else 0)
    return buttons + primaryGaps + icons * IconActionSize.value <= width.value
}

/**
 * The header's actions on one line: Directions as a filled button with its word, Add stop beside it
 * while a route is open (labelled when it fits, else an icon), Bookmark as an icon that is filled
 * while the place is bookmarked; while [expanded], Share and More (with the rest, each by its words)
 * fade and grow in beside them. Each icon says its words on a long press and to TalkBack.
 */
@Composable
internal fun PlaceActionBar(
    items: PlaceActionBarItems,
    expanded: Boolean,
    modifier: Modifier = Modifier,
) = BoxWithConstraints(modifier.fillMaxWidth()) {
    val addStopLabelled =
        items.primary.any { it.icon == AppIcons.Add } &&
            fitsInOneLine(items.withShareUnderMore(), maxWidth, includeAddStopLabelled = true)
    // Too narrow for Directions' words and all icons (a small phone at the largest font): first move
    // Share under More, then Add stop into More if Directions + Bookmark + Add stop + More still overflows.
    val withoutShare =
        if (fitsInOneLine(items, maxWidth, includeAddStopLabelled = addStopLabelled)) items else items.withShareUnderMore()
    val bar =
        if (fitsInOneLine(withoutShare, maxWidth, includeAddStopLabelled = addStopLabelled)) {
            withoutShare
        } else {
            withoutShare.withAddStopUnderMore()
        }
    Row(verticalAlignment = Alignment.CenterVertically) {
        bar.primary.forEachIndexed { index, action ->
            if (index > 0) Spacer(Modifier.width(Space.xs))
            if (action.look == ActionLook.Filled) {
                Button(onClick = action.onClick, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
                    LabelIcon(action.icon)
                    Spacer(Modifier.width(Space.sm))
                    Text(action.label)
                }
            } else if (addStopLabelled && action.icon == AppIcons.Add) {
                FilledTonalButton(onClick = action.onClick, contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
                    LabelIcon(action.icon)
                    Spacer(Modifier.width(Space.sm))
                    Text(action.label)
                }
            } else {
                IconAction(action)
            }
        }
        AnimatedVisibility(
            visible = expanded && (bar.share != null || bar.more.isNotEmpty()),
            enter = fadeIn(Motion.effects()) + scaleIn(Motion.spatialFast(), initialScale = 0.8f),
            exit = fadeOut(Motion.effectsFast()) + scaleOut(Motion.effectsFast(), targetScale = 0.8f),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                bar.share?.let { IconAction(it) }
                if (bar.more.isNotEmpty()) MoreAction(bar.more)
            }
        }
    }
}

@Composable
private fun IconAction(action: PlaceAction) {
    var open by remember { mutableStateOf(false) }
    val onClick = if (action.choices.isEmpty()) action.onClick else ({ open = true })
    // A changed icon (Bookmark set) cross-fades and grows in from 0.8.
    val icon: @Composable () -> Unit = {
        AnimatedContent(
            action.icon,
            transitionSpec = {
                (scaleIn(Motion.spatialFast(), initialScale = 0.8f) + fadeIn(Motion.spatialFast())) togetherWith
                    fadeOut(Motion.spatialFast())
            },
            label = "icon",
        ) { shown -> Icon(shown, contentDescription = action.label) }
    }
    ActionTooltip(action.label) {
        Box(Modifier.size(IconActionSize), contentAlignment = Alignment.Center) {
            when (action.iconLook) {
                ActionLook.Filled -> {
                    FilledIconButton(onClick = onClick, content = icon)
                }

                ActionLook.Tonal -> {
                    FilledTonalIconButton(onClick = onClick, content = icon)
                }

                // The labelled buttons' light outline, not the icon button's darker one, so a row
                // reads the same in either form.
                ActionLook.Outlined -> {
                    OutlinedIconButton(onClick = onClick, border = ButtonDefaults.outlinedButtonBorder(), content = icon)
                }
            }
            ChoicesMenu(action.choices, open) { open = false }
        }
    }
}

/** "More" with the actions that did not fit, each by its words; a menu action's choices each by name. */
@Composable
private fun MoreAction(rest: List<PlaceAction>) {
    var open by remember { mutableStateOf(false) }
    ActionTooltip("More") {
        Box(Modifier.size(IconActionSize), contentAlignment = Alignment.Center) {
            IconButton(onClick = { open = true }) { Icon(AppIcons.MoreVert, contentDescription = "More") }
            OverflowMenu(rest, open) { open = false }
        }
    }
}

/** The menu of the actions under More, each by its words; a menu action's choices each by name. */
@Composable
private fun OverflowMenu(
    rest: List<PlaceAction>,
    open: Boolean,
    onDismiss: () -> Unit,
) {
    AppDropdownMenu(expanded = open, onDismissRequest = onDismiss) {
        rest.forEach { action ->
            val icon: @Composable () -> Unit = { Icon(action.icon, contentDescription = null) }
            if (action.choices.isEmpty()) {
                MenuItem(action.label, icon) {
                    onDismiss()
                    action.onClick()
                }
            } else {
                action.choices.forEach { choice ->
                    MenuItem(choice.overflowLabel, icon) {
                        onDismiss()
                        choice.onClick()
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuItem(
    text: String,
    icon: @Composable () -> Unit,
    onClick: () -> Unit,
) {
    DropdownMenuItem(text = { Text(text) }, leadingIcon = icon, onClick = onClick)
}

/** The menu of an action's [choices] ("Open in" with its apps), like Google Maps' and CoMaps' open menus. */
@Composable
private fun ChoicesMenu(
    choices: List<ActionChoice>,
    open: Boolean,
    onDismiss: () -> Unit,
) {
    if (choices.isEmpty()) return
    AppDropdownMenu(expanded = open, onDismissRequest = onDismiss) {
        choices.forEach { choice ->
            DropdownMenuItem(
                text = { Text(choice.label) },
                onClick = {
                    onDismiss()
                    choice.onClick()
                },
            )
        }
    }
}

/** The words of an icon button on a long press, above it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ActionTooltip(
    text: String,
    content: @Composable () -> Unit,
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = { PlainTooltip { Text(text) } },
        state = rememberTooltipState(),
        content = content,
    )
}
