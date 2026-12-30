package to.pubky.maps.map

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import to.pubky.maps.config.MapDetail
import to.pubky.maps.offline.regions.RegionNotice
import to.pubky.maps.offline.regions.text
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.NoteWithAction
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.update.AvailableUpdate

/**
 * What the map says in its one chip under the search bar, by priority (1 first). One shows at a
 * time; only [SearchThisArea], an action, also shows under a priority 1 chip ([shownNotices]).
 */
sealed interface MapNotice {
    val priority: Int

    /**
     * No style of the list could load. [connected]: "The map could not load"; without a connection and
     * without the regions to say "No map of this area on this phone", today's sentence with the
     * connection in it. Retry asks the list again.
     */
    data class MapFailed(
        val connected: Boolean,
    ) : MapNotice {
        override val priority = 1
    }

    /** In Offline mode or without a connection the phone has no map of the view, and no download chip applies. */
    data object NoMap : MapNotice {
        override val priority = 1
    }

    /** While a route guides the user: why the map cannot follow them. [fixable]: a tap opens the setting that helps. */
    data class NoPosition(
        val trouble: PositionTrouble,
        val fixable: Boolean,
    ) : MapNotice {
        override val priority = 1
    }

    /** The region of the view: its download chip, its progress, "is ready". */
    data class Region(
        val notice: RegionNotice,
    ) : MapNotice {
        override val priority = 2
    }

    /** Results are open and the user moved the map. */
    data object SearchThisArea : MapNotice {
        override val priority = 3
    }

    /** Status of the map detail switched on last when it is on and draws nothing. */
    data class LayerStatus(
        val detail: MapDetail,
        val status: MapDetailStatus,
    ) : MapNotice {
        override val priority = 4
    }

    /** Parts of the app whose every server failed ([partsOnTheChip]). */
    data class Missing(
        val parts: Set<ServicePart>,
    ) : MapNotice {
        override val priority = 4
    }

    /** An update waits to be installed. */
    data object UpdateReady : MapNotice {
        override val priority = 5
    }
}

/** An update the map offers in its chip: a tap installs it, a swipe puts the chip away until the app starts again. */
class UpdateNotice(
    val onInstall: () -> Unit,
    val onDismiss: () -> Unit,
)

/**
 * The update chip for [prompt] (the update the map offers), unless a swipe put that version away
 * ([dismissedVersion], until the app starts again). Install marks the version as offered
 * ([onShown], so the map does not offer it again) and starts it; a swipe hands [onDismiss] its versionCode.
 */
fun updateNotice(
    prompt: AvailableUpdate?,
    dismissedVersion: Long,
    onShown: () -> Unit,
    onInstall: () -> Unit,
    onDismiss: (versionCode: Long) -> Unit,
): UpdateNotice? =
    prompt?.takeIf { it.versionCode != dismissedVersion }?.let { offered ->
        UpdateNotice(
            onInstall = {
                onShown()
                onInstall()
            },
            onDismiss = { onDismiss(offered.versionCode) },
        )
    }

/** The chip, and "Search this area" under it while the chip is of priority 1 (an action is not held back by a notice). */
data class ShownNotices(
    val chip: MapNotice? = null,
    val searchThisAreaUnder: Boolean = false,
)

/**
 * Which notice the map shows. [offline]: Offline mode is on or the phone has no connection.
 * [regions]: the app has downloaded regions to offer (so a blank map without a connection says "No
 * map of this area on this phone", where a tap leads to Offline maps). [region] is what the regions
 * say about the view ([to.pubky.maps.offline.regions.regionNotice]); [missing] the parts of
 * [partsOnTheChip] and [dismissedParts] those a swipe put away; [update] an update offered on the map
 * and not put away.
 *
 * The two priority 1 notices never meet: where the map cannot load without a connection, the region's
 * chip says why when it applies, else "No map of this area on this phone".
 */
fun shownNotices(
    mapUnavailable: Boolean,
    offline: Boolean,
    connected: Boolean,
    regions: Boolean,
    region: RegionNotice?,
    searchThisArea: Boolean,
    missing: Set<ServicePart>,
    dismissedParts: Set<ServicePart>,
    update: Boolean,
    layerStatus: MapNotice.LayerStatus? = null,
): ShownNotices {
    val regionChip = region?.takeUnless { it == RegionNotice.NoMap }?.let { MapNotice.Region(it) }
    val urgent =
        when {
            mapUnavailable && !offline -> MapNotice.MapFailed(connected = true)
            mapUnavailable && regionChip != null -> null
            mapUnavailable && regions -> MapNotice.NoMap
            mapUnavailable -> MapNotice.MapFailed(connected = connected)
            region == RegionNotice.NoMap -> MapNotice.NoMap
            else -> null
        }
    if (urgent != null) return ShownNotices(urgent, searchThisAreaUnder = searchThisArea)
    // If the active layer's outage is the only missing service, let Missing show it with the missing-services sheet.
    val effectiveLayerStatus =
        layerStatus?.takeUnless { notice ->
            val part = notice.detail.servicePart
            notice.status == MapDetailStatus.Unreachable &&
                part != null &&
                !offline &&
                part in missing &&
                ((missing - dismissedParts) == setOf(part) || part in dismissedParts)
        }
    val chip =
        regionChip
            ?: MapNotice.SearchThisArea.takeIf { searchThisArea }
            ?: effectiveLayerStatus
            // In Offline mode or without a connection the offline icon in the bar says it once.
            ?: MapNotice.Missing(missing).takeIf { !offline && (missing - dismissedParts).isNotEmpty() }
            ?: MapNotice.UpdateReady.takeIf { update }
    return ShownNotices(chip)
}

/** Guidance's one notice, under its banner: why the map cannot follow the user ([trouble]), else what is missing, as on the map. */
fun guidanceNotice(
    offline: Boolean,
    missing: Set<ServicePart>,
    dismissedParts: Set<ServicePart>,
    trouble: PositionTrouble? = null,
    troubleFixable: Boolean = false,
): MapNotice? =
    trouble?.let { MapNotice.NoPosition(it, troubleFixable) } ?: shownNotices(
        mapUnavailable = false,
        offline = offline,
        connected = true,
        regions = false,
        region = null,
        searchThisArea = false,
        missing = missing,
        dismissedParts = dismissedParts,
        update = false,
    ).chip

/** Keeps the parts a swipe put away across a rotation and a trip to Settings. */
internal val PartsSaver: Saver<MutableState<Set<ServicePart>>, List<String>> =
    Saver(
        save = { state -> state.value.map { it.name } },
        restore = { names -> mutableStateOf(names.mapNotNull { name -> ServicePart.entries.find { it.name == name } }.toSet()) },
    )

/**
 * The missing parts the chip names: those about the app at large (and the map layers the user chose). A search that fails says so in its
 * results, a route in its sheet, a stop's departures on its page, and each only there; so does Pubky
 * places while the open results say it ([resultsSayPubkyPlaces]).
 */
fun partsOnTheChip(
    missing: Set<ServicePart>,
    resultsSayPubkyPlaces: Boolean = false,
): Set<ServicePart> = missing.filterTo(mutableSetOf()) { it in ChipParts && !(it == ServicePart.Pinakes && resultsSayPubkyPlaces) }

// The map layers too: a layer the user chose stays chosen after the Layers panel closed.
private val ChipParts =
    setOf(
        ServicePart.Homeserver,
        ServicePart.Pinakes,
        ServicePart.StreetPhotos,
        ServicePart.MapLayers,
        ServicePart.Bitcoin,
        ServicePart.Wheelchair,
        ServicePart.Vegan,
        ServicePart.Motorhomes,
        ServicePart.TrailConditions,
        ServicePart.Foraging,
    )

/** The chip's text for [parts]: one part's own, else one line for all (a tap lists them). */
fun missingChipText(parts: Set<ServicePart>): String = parts.singleOrNull()?.missingText ?: SOME_SERVICES

/** The chip's words for several missing parts, and the title of their list. */
const val SOME_SERVICES = "Some services can't be reached"

/** The text of [notice] on the map. */
fun MapNotice.text(): String =
    when (this) {
        is MapNotice.MapFailed -> if (connected) "The map could not load" else "The map could not load. Check your connection."
        MapNotice.NoMap -> RegionNotice.NoMap.text()
        is MapNotice.NoPosition -> trouble.text
        is MapNotice.Region -> notice.text()
        MapNotice.SearchThisArea -> SEARCH_THIS_AREA
        is MapNotice.LayerStatus -> layerStatusMessage(detail, status).orEmpty()
        is MapNotice.Missing -> missingChipText(parts)
        MapNotice.UpdateReady -> "Update ready"
    }

private val PositionTrouble.text: String
    get() =
        when (this) {
            PositionTrouble.Approximate -> "The map can't follow you: only approximate location is allowed"
            PositionTrouble.AccessOff -> "The map can't follow you: location access is off"
            PositionTrouble.LocationOff -> "The map can't follow you: location is off"
            PositionTrouble.TunnelEstimated -> "In a tunnel, position estimated"
            PositionTrouble.NoSignal -> "Waiting for a GPS signal"
        }

/** The words for the tap that helps: "Allow" opens the app's settings, "Turn on" the phone's location setting; null when only waiting does. */
private val PositionTrouble.fix: String?
    get() =
        when (this) {
            PositionTrouble.Approximate, PositionTrouble.AccessOff -> "Allow"
            PositionTrouble.LocationOff -> "Turn on"
            PositionTrouble.TunnelEstimated, PositionTrouble.NoSignal -> null
        }

private val MapNotice.NoPosition.fix: String? get() = trouble.fix?.takeIf { fixable }

/** "Search this area", as Google Maps says it. */
internal const val SEARCH_THIS_AREA = "Search this area"

/** What a tap or a swipe on each notice does. */
class NoticeActions(
    val onRetryMap: () -> Unit = {},
    val onOpenOfflineMaps: () -> Unit = {},
    val onFixPosition: () -> Unit = {},
    val onRegionTap: () -> Unit = {},
    val onDismissRegion: () -> Unit = {},
    val onSearchThisArea: () -> Unit = {},
    val onTapLayerStatus: () -> Unit = {},
    val onDismissLayerStatus: () -> Unit = {},
    val onOpenMissing: () -> Unit = {},
    val onDismissMissing: () -> Unit = {},
    val onInstallUpdate: () -> Unit = {},
    val onDismissUpdate: () -> Unit = {},
)

/**
 * The notice place: [notice] comes in with a fade and a slide down by 8 dp and leaves with a quick
 * fade; one that takes another's place cross-fades with it while the chip takes its new size. What
 * left is drawn as it was while it fades. [modifier] goes on the chip itself, not on the room above it.
 */
@Composable
internal fun NoticePlace(
    notice: MapNotice?,
    actions: NoticeActions,
    modifier: Modifier = Modifier,
    /** Room above the chip while it shows (none while it does not): a second chip stands 8 under the first. */
    gapAbove: Dp = 0.dp,
) {
    var kept by remember { mutableStateOf(notice) }
    if (notice != null) kept = notice
    val slide = with(LocalDensity.current) { NoticeSlide.roundToPx() }
    AnimatedVisibility(
        visible = notice != null,
        enter = fadeIn(Motion.effects()) + slideInVertically(Motion.effects()) { -slide },
        exit = fadeOut(Motion.effectsFast()),
    ) {
        AnimatedContent(
            targetState = notice ?: kept ?: return@AnimatedVisibility,
            contentKey = { it.contentKey() },
            transitionSpec = {
                (fadeIn(Motion.effects()) togetherWith fadeOut(Motion.effectsFast()))
                    .using(SizeTransform(clip = false) { _, _ -> Motion.spatialFast() })
            },
            contentAlignment = Alignment.TopCenter,
            label = "notice",
        ) { shown -> NoticeChip(shown, actions, Modifier.padding(top = gapAbove).then(modifier), present = notice != null) }
    }
}

/** The chip's test tag, for tests that measure it as drawn. */
const val NOTICE_CHIP_TAG = "notice chip"

/** How far a chip slides down as it comes in. */
private val NoticeSlide = 8.dp

/**
 * What tells one chip from another for the cross-fade: a download's percent changes in place, every
 * other change of words is another chip.
 */
private fun MapNotice.contentKey(): Any =
    when (this) {
        is MapNotice.Region -> {
            when (val n = notice) {
                is RegionNotice.Downloading -> "downloading ${n.id}"
                else -> n
            }
        }

        is MapNotice.LayerStatus -> {
            "layer ${detail.key} ${status.kind}"
        }

        else -> {
            text()
        }
    }

/**
 * One notice: an icon, its text (wrapped, never cut, at a large font) and at most one action. A chip
 * of priority 2, 4 or 5 goes with a swipe to the side (TalkBack: the action Dismiss); a priority 1
 * chip cannot be put away. A new chip is a polite live region; a download's percent is not said.
 */
@Composable
internal fun NoticeChip(
    notice: MapNotice,
    actions: NoticeActions,
    modifier: Modifier = Modifier,
    /** False while the chip fades out; true again when the same notice comes back before it is gone. */
    present: Boolean = true,
) {
    val dismiss: (() -> Unit)? =
        when (notice) {
            is MapNotice.Region -> actions.onDismissRegion.takeIf { notice.notice is RegionNotice.Download }
            is MapNotice.LayerStatus -> actions.onDismissLayerStatus
            is MapNotice.Missing -> actions.onDismissMissing
            MapNotice.UpdateReady -> actions.onDismissUpdate
            else -> null
        }
    if (dismiss == null) {
        ChipSurface(notice, actions, dismiss = null, modifier)
        return
    }
    // A chip that comes back after a swipe starts settled.
    key(notice.contentKey()) {
        val onDismiss by rememberUpdatedState(dismiss)
        val state = rememberSwipeToDismissBoxState()
        LaunchedEffect(state.currentValue) { if (state.currentValue != SwipeToDismissBoxValue.Settled) onDismiss() }
        // The same notice back while the swiped chip still fades out (a part that answered and failed
        // again): it comes back in its place, not swiped aside.
        LaunchedEffect(present) {
            if (present &&
                state.currentValue != SwipeToDismissBoxValue.Settled
            ) {
                state.snapTo(SwipeToDismissBoxValue.Settled)
            }
        }
        SwipeToDismissBox(state, backgroundContent = {}, modifier = modifier) { ChipSurface(notice, actions, dismiss, Modifier) }
    }
}

@Composable
private fun ChipSurface(
    notice: MapNotice,
    actions: NoticeActions,
    dismiss: (() -> Unit)?,
    modifier: Modifier,
) {
    val (container, content) =
        when (notice) {
            is MapNotice.MapFailed -> MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
            is MapNotice.Region -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
            MapNotice.SearchThisArea -> MapSurfaces.notice to MaterialTheme.colorScheme.primary
            else -> MapSurfaces.notice to MaterialTheme.colorScheme.onSurface
        }
    // What a tap on the chip does, with the words TalkBack says for it ("Double-tap to install").
    val tap: Pair<String?, () -> Unit>? =
        when (notice) {
            is MapNotice.MapFailed -> null
            MapNotice.NoMap -> "Open offline maps" to actions.onOpenOfflineMaps
            is MapNotice.NoPosition -> notice.fix?.let { it to actions.onFixPosition }
            is MapNotice.Region -> (if (notice.notice is RegionNotice.Download) "Download" else "Open offline maps") to actions.onRegionTap
            MapNotice.SearchThisArea -> null to actions.onSearchThisArea
            is MapNotice.LayerStatus -> layerNoticeTap(notice.status, actions.onTapLayerStatus)
            is MapNotice.Missing -> "Show what is missing" to actions.onOpenMissing
            MapNotice.UpdateReady -> "Install" to actions.onInstallUpdate
        }
    // A download's percent changes every few seconds: its state is said, each percent is not.
    val polite = !(notice is MapNotice.Region && notice.notice is RegionNotice.Downloading)
    Surface(
        modifier =
            modifier
                .then(
                    tap?.let { (label, onTap) ->
                        Modifier.clickable(
                            onClickLabel = label,
                            role =
                                if (notice ==
                                    MapNotice.SearchThisArea
                                ) {
                                    Role.Button
                                } else {
                                    null
                                },
                            onClick = onTap,
                        )
                    } ?: Modifier,
                ).testTag(NOTICE_CHIP_TAG)
                .semantics(mergeDescendants = true) {
                    if (polite) liveRegion = LiveRegionMode.Polite
                    if (dismiss != null) customActions = listOf(CustomAccessibilityAction("Dismiss") { dismiss().let { true } })
                },
        shape = MaterialTheme.shapes.large,
        color = container,
        contentColor = content,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        if (notice is MapNotice.MapFailed) {
            MapFailedContent(notice, actions.onRetryMap)
            return@Surface
        }
        val actionLabel = noticeActionText(notice)
        if (actionLabel != null) {
            NoteWithAction(
                note = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Space.sm),
                    ) {
                        NoticeIcon(notice)
                        Text(notice.text(), style = MaterialTheme.typography.bodyMedium)
                    }
                },
                action = {
                    Text(
                        actionLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = Space.sm),
                    )
                },
                modifier = Modifier.heightIn(min = TouchTarget).padding(horizontal = Space.md, vertical = Space.sm),
                hug = true,
                verticalGap = Space.xs,
            )
            return@Surface
        }
        Row(
            modifier = Modifier.heightIn(min = TouchTarget).padding(horizontal = Space.md, vertical = Space.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            NoticeIcon(notice)
            Text(
                notice.text(),
                style =
                    if (notice ==
                        MapNotice.SearchThisArea
                    ) {
                        MaterialTheme.typography.labelLarge
                    } else {
                        MaterialTheme.typography.bodyMedium
                    },
                // Wraps beside the cue at the end, which keeps its place on the first line's side.
                modifier = Modifier.weight(1f, fill = false),
            )
            if (opensNoticeSheet(notice)) LabelIcon(AppIcons.ChevronRight)
        }
    }
}

private fun layerNoticeTap(
    status: MapDetailStatus,
    onTap: () -> Unit,
): Pair<String?, () -> Unit>? =
    when (status) {
        is MapDetailStatus.TooFarOut -> "Zoom in" to onTap
        is MapDetailStatus.Empty -> status.nearest?.let { "Go to nearest" to onTap }
        MapDetailStatus.Unreachable -> "Try again" to onTap
        MapDetailStatus.Loading, MapDetailStatus.NeedsConnection, MapDetailStatus.Drawn, MapDetailStatus.Offline -> null
    }

/**
 * Action label shown at the end of a chip (or underneath via [NoteWithAction] when the message
 * wraps) for notices whose tap performs a named action instead of opening a sheet.
 */
private fun noticeActionText(notice: MapNotice): String? =
    when (notice) {
        MapNotice.UpdateReady -> "Install"
        is MapNotice.NoPosition -> notice.fix
        is MapNotice.LayerStatus -> "Try again".takeIf { notice.status == MapDetailStatus.Unreachable }
        else -> null
    }

/** Whether [notice] opens another sheet or moves the map, shown with a trailing chevron. */
private fun opensNoticeSheet(notice: MapNotice): Boolean =
    notice is MapNotice.Missing ||
        notice == MapNotice.NoMap ||
        (notice is MapNotice.Region && notice.notice !is RegionNotice.Download && notice.notice !is RegionNotice.Ready) ||
        (
            notice is MapNotice.LayerStatus &&
                (notice.status is MapDetailStatus.TooFarOut || (notice.status as? MapDetailStatus.Empty)?.nearest != null)
        )

@Composable
private fun NoticeIcon(notice: MapNotice) {
    when (notice) {
        is MapNotice.Region -> {
            when (notice.notice) {
                is RegionNotice.Downloading -> {
                    CircularProgressIndicator(
                        progress = { notice.notice.percent / 100f },
                        modifier = Modifier.size(18.dp).clearAndSetSemantics { },
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        strokeWidth = 2.dp,
                    )
                }

                is RegionNotice.Download -> {
                    LabelIcon(AppIcons.Download)
                }

                is RegionNotice.Ready -> {
                    LabelIcon(AppIcons.Check)
                }

                else -> {
                    LabelIcon(AppIcons.CloudOff)
                }
            }
        }

        is MapNotice.NoPosition -> {
            LabelIcon(
                if (notice.trouble == PositionTrouble.TunnelEstimated) AppIcons.Navigation else AppIcons.WrongLocation,
            )
        }

        MapNotice.SearchThisArea -> {
            LabelIcon(AppIcons.Search)
        }

        MapNotice.UpdateReady -> {
            LabelIcon(AppIcons.SystemUpdate)
        }

        is MapNotice.LayerStatus -> {
            when (notice.status) {
                MapDetailStatus.Unreachable, MapDetailStatus.NeedsConnection, MapDetailStatus.Offline -> LabelIcon(AppIcons.CloudOff)
                else -> LabelIcon(notice.detail.look.icon)
            }
        }

        else -> {
            LabelIcon(AppIcons.CloudOff)
        }
    }
}

/**
 * "The map could not load" with Retry beside the text when both fit on one line, else Retry under it
 * at the end ([NoteWithAction]): beside a wrapped text, one word would go alone on a second line.
 */
@Composable
private fun MapFailedContent(
    notice: MapNotice.MapFailed,
    onRetry: () -> Unit,
) {
    NoteWithAction(
        note = {
            Row(
                // The end padding keeps the text 16 dp from the chip's end when it takes the whole width;
                // beside Retry it is the gap between them.
                modifier = Modifier.padding(top = Space.sm, bottom = Space.sm, end = Space.sm),
                horizontalArrangement = Arrangement.spacedBy(Space.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LabelIcon(AppIcons.CloudOff)
                Text(notice.text(), style = MaterialTheme.typography.bodyMedium)
            }
        },
        action = {
            TextButton(onClick = onRetry) {
                Text("Retry", color = MaterialTheme.colorScheme.onErrorContainer)
            }
        },
        // No padding above and below: Retry's 48 dp touch target makes the chip as high as the others.
        modifier = Modifier.padding(start = Space.md, end = Space.sm),
        hug = true,
    )
}

/**
 * The list a tap on the missing-services chip opens: each missing part in its own words, and Try
 * again, which asks each one's servers again ([to.pubky.maps.status.ServiceHealth.tryAgain]). While
 * the parts asked are [retrying] (at most [TRY_AGAIN_WAIT_MS]) the button says "Trying again…"; a part
 * that answers leaves the list, once none is left the sheet closes, and when some are still missing
 * after their answer the list says "Still no answer". A [MapPanel], as Layers.
 */
@Composable
internal fun MissingServicesPanel(
    visible: Boolean,
    parts: Set<ServicePart>,
    retrying: Set<ServicePart>,
    onTryAgain: () -> Unit,
    onClose: () -> Unit,
    busy: Set<ServicePart> = emptySet(),
    pinakesFallback: MapPlacesFallback? = null,
    snackbars: @Composable () -> Unit = {},
) {
    // What it last listed, while it slides out after the last part came back.
    var kept by remember { mutableStateOf(parts) }
    if (parts.isNotEmpty()) kept = parts
    val close by rememberUpdatedState(onClose)
    LaunchedEffect(visible, parts.isEmpty()) { if (visible && parts.isEmpty()) close() }
    // The parts the last Try again asked, and whether their answers are still awaited.
    var tried by remember { mutableStateOf<Set<ServicePart>?>(null) }
    var waiting by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val asking by rememberUpdatedState(retrying)
    LaunchedEffect(attempt) {
        val asked = tried ?: return@LaunchedEffect
        // A frame first: the parts asked show in [retrying] from the next composition.
        withFrameNanos { }
        withTimeoutOrNull(TRY_AGAIN_WAIT_MS) { snapshotFlow { asking intersect asked }.first { it.isEmpty() } }
        waiting = false
    }
    LaunchedEffect(visible) { if (!visible) tried = null }
    val remainingTried = if (waiting) emptySet() else (tried ?: emptySet()) intersect parts
    val statusMessage =
        when {
            remainingTried.isEmpty() -> null
            remainingTried.all { it in busy } -> BUSY_TRYING_SHORTLY
            else -> STILL_NO_ANSWER
        }
    // One title for one part or more: a part's own words as the title would repeat its row under it.
    MapPanel(visible = visible, title = SOME_SERVICES, onClose = onClose, snackbars = snackbars) {
        kept.sortedBy { it.ordinal }.forEach { part ->
            val detail = if (part == ServicePart.Pinakes) pinakesFallbackDetail(pinakesFallback) else null
            ListItem(
                leadingContent = { Icon(AppIcons.CloudOff, contentDescription = null) },
                headlineContent = { Text(part.missingText) },
                supportingContent = detail?.let { text -> { Text(text) } },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.padding(horizontal = Space.sm),
            )
        }
        // The line under the button: beside it, it would be squeezed at a large font.
        Column(
            modifier = Modifier.padding(start = Space.xl, end = Space.xl, top = Space.sm, bottom = Space.lg),
            verticalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            FilledTonalButton(
                onClick = {
                    tried = parts
                    waiting = true
                    attempt++
                    onTryAgain()
                },
                enabled = !waiting,
            ) { Text(if (waiting) "Trying again…" else "Try again") }
            if (statusMessage != null) {
                Text(
                    statusMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}

/** What the list of missing parts says when a part asked again is still missing after its answer. */
const val STILL_NO_ANSWER = "Still no answer"

/** What the list of missing parts says when Try again is tapped while waiting on a `429 Retry-After`. */
const val BUSY_TRYING_SHORTLY = "Busy, trying again shortly"

/** Supporting line under [ServicePart.Pinakes] in [MissingServicesPanel] explaining the active fallback. */
internal fun pinakesFallbackDetail(fallback: MapPlacesFallback?): String? =
    when (fallback) {
        MapPlacesFallback.Followed -> "Showing places from people you follow (no cards or other users' places)"
        MapPlacesFallback.OfflineAreas -> "Showing places from your offline areas"
        MapPlacesFallback.FollowedAndOffline -> "Showing places from people you follow and your offline areas"
        null -> null
    }

/** How long Try again waits for the parts' answers at most before it can be tapped again. */
const val TRY_AGAIN_WAIT_MS = 30_000L
