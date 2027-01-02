package to.pubky.maps.place

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.formatPlatformLabel
import to.pubky.maps.routing.spokenPlatformLabel
import to.pubky.maps.search.normalizeForMatch
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TextIcon
import to.pubky.maps.ui.longestWordWidthPx
import to.pubky.maps.ui.successColor
import kotlin.time.Instant

/**
 * The next departures from a public transport stop, as Google Maps lists them on a stop's page: each
 * with its line, where it goes, when it leaves (late in red, as the SBB app shows it; "Live" in
 * green only when real-time data is present) and from which platform, and in how many minutes.
 * Times are shown in the stop's own time zone. Under the title, the timetable's name of the stop
 * when the page calls it otherwise (a big station's tram stop is a stop of its own); under the
 * list, the timetable's credit. While the first answer is awaited, a placeholder row per departure it
 * will list holds the list's room, so the sections under it do not jump when the answer comes; with
 * no stop that is the place, or no answer, there is no section.
 */
@Composable
internal fun DeparturesSection(
    state: DeparturesState,
    placeName: String?,
    context: PlacePageContext,
    onOpenLink: (String) -> Unit,
    onSelectDeparture: ((Departure) -> Unit)? = null,
    rowNotice: DepartureRowNotice? = null,
) {
    val board = state.board
    if (board == null && !state.loading) return
    Column {
        SectionTitle("Departures")
        if (board == null) {
            repeat(MAX_DEPARTURES_SHOWN) { PlaceholderRow() }
            return@Column
        }
        if (placeName == null || normalizeForMatch(placeName) != normalizeForMatch(board.stop)) {
            SmallText("From ${board.stop}", Modifier.padding(horizontal = Space.lg))
        }
        val zone =
            board.timeZoneId?.let { id -> runCatching { TimeZone.of(id) }.getOrNull() }
                ?: placeTimeZone(state.stop.point)
                ?: context.timeZone
        val nowSeconds = context.nowMillis / 1000
        val departures = shownDepartures(board, nowSeconds)
        if (departures.isEmpty()) {
            Text(
                "No departures soon",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.sm),
            )
        }
        val activeNotice = rowNotice?.takeIf { it.stop.samePlace(state.stop) }
        if (departures.isNotEmpty()) {
            DeparturesList(
                departures = departures,
                nowSeconds = nowSeconds,
                zone = zone,
                activeNotice = activeNotice,
                onSelectDeparture = onSelectDeparture,
            )
        }
        Column(Modifier.padding(horizontal = Space.lg)) {
            when (state.notUpdated) {
                NotUpdated.Unreachable -> {
                    SmallText("Not updated: can't reach the timetable")
                }

                // A server answered, only not with this stop: nothing is out of reach.
                NotUpdated.NoStop -> {
                    SmallText("Not updated")
                }

                null -> {}
            }
            val credit = board.credit ?: ServerDefaults.opendataChTimetable
            LicenceLine(credit.label, credit.url, onOpenLink)
        }
    }
}

@Composable
private fun DeparturesList(
    departures: List<Departure>,
    nowSeconds: Long,
    zone: TimeZone,
    activeNotice: DepartureRowNotice?,
    onSelectDeparture: ((Departure) -> Unit)?,
) {
    val measurer = rememberTextMeasurer(cacheSize = 0)
    val badgeStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold)
    val destinationStyle = MaterialTheme.typography.bodyLarge
    val minutesStyle = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold)
    val subStyle = MaterialTheme.typography.bodySmall
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val availableWidthPx = if (constraints.hasBoundedWidth) constraints.maxWidth else Int.MAX_VALUE
        val (inlineBadgeWidth, inline) =
            remember(
                departures,
                zone,
                availableWidthPx,
                density,
                layoutDirection,
                measurer,
                badgeStyle,
                destinationStyle,
                minutesStyle,
                subStyle,
            ) {
                departuresFitInline(
                    departures = departures,
                    zone = zone,
                    availableWidthPx = availableWidthPx,
                    density = density,
                    measurer = measurer,
                    badgeStyle = badgeStyle,
                    destinationStyle = destinationStyle,
                    minutesStyle = minutesStyle,
                    subStyle = subStyle,
                )
            }
        Column(Modifier.fillMaxWidth()) {
            departures.forEach { departure ->
                val notice = activeNotice?.takeIf { it.key == DepartureTapKey.of(departure) }
                DepartureRow(
                    departure = departure,
                    nowSeconds = nowSeconds,
                    zone = zone,
                    badgeStyle = badgeStyle,
                    minutesStyle = minutesStyle,
                    inline = inline,
                    inlineBadgeWidth = inlineBadgeWidth,
                    onClick = onSelectDeparture?.let { select -> { select(departure) } },
                    loading = notice?.loading == true,
                    failureText = notice?.failure?.let(::departureFailureText),
                )
            }
        }
    }
}

/**
 * Decides whether the whole board keeps the compact 3-column layout (`badge | destination | minutes`)
 * or switches uniformly to stacked rows (`badge` + `minutes` over full-width destination/details):
 * stacked whenever a line badge needs more than the capped inline width on one line or any row's
 * middle column would squeeze a destination word, time, or platform label mid-word. Uses a fixed
 * worst-case width for the minutes column and ignores row status notices so the layout never
 * jumps as minutes pass or a row is tapped.
 */
private fun departuresFitInline(
    departures: List<Departure>,
    zone: TimeZone,
    availableWidthPx: Int,
    density: Density,
    measurer: TextMeasurer,
    badgeStyle: TextStyle,
    destinationStyle: TextStyle,
    minutesStyle: TextStyle,
    subStyle: TextStyle,
): Pair<Dp, Boolean> =
    with(density) {
        val badgeIconDp = BadgeIconSize.toDp()
        val maxBadgeWidth = MaxBadgeWidth + (badgeIconDp - BaseBadgeIconSize).coerceAtLeast(0.dp)
        val badgeIconPx = badgeIconDp.roundToPx()
        val badgeGapPx = BadgeIconGap.roundToPx()
        val badgePaddingPx = BadgePadding.roundToPx()
        val maxBadgeWidthPx = maxBadgeWidth.roundToPx()
        val minBadgeWidthPx = MinBadgeWidth.roundToPx()
        val badgeWidthsPx =
            departures.map { departure ->
                val textPx = measurer.measure(departure.line, badgeStyle, softWrap = false, maxLines = 1).size.width
                val iconPx = if (departureVehicleIcon(departure.mode) != null) badgeIconPx + badgeGapPx else 0
                textPx + iconPx + badgePaddingPx * 2
            }
        val allBadgesFit = badgeWidthsPx.all { it <= maxBadgeWidthPx }
        val badgePx = (badgeWidthsPx.maxOrNull() ?: minBadgeWidthPx).coerceIn(minBadgeWidthPx, maxBadgeWidthPx)
        val inlineBadgeWidth = badgePx.toDp()
        if (!allBadgesFit) return inlineBadgeWidth to false
        if (availableWidthPx == Int.MAX_VALUE) return inlineBadgeWidth to true

        val hPadPx = Space.lg.roundToPx()
        val gapPx = Space.md.roundToPx()
        val worstMinutesPx =
            listOf("59 min", "Now").maxOf { label ->
                measurer.measure(label, minutesStyle, softWrap = false, maxLines = 1).size.width
            } + gapPx
        val middleWidthPx = (availableWidthPx - 2 * hPadPx - badgePx - gapPx - worstMinutesPx).coerceAtLeast(0)
        val subMediumStyle = subStyle.copy(fontWeight = FontWeight.Medium)
        val fitsEveryRow =
            departures.all { departure ->
                val late = departure.delay?.takeIf { it > 0 }
                val clockText = clockTime(departure.planned, zone) + if (late != null) "\u00A0+$late" else ""
                val platformText = departure.platform?.let { formatPlatformLabel(it, departure.mode ?: TransitLegMode.Rail) }
                val widestWordPx =
                    maxOf(
                        longestWordWidthPx(departure.to, destinationStyle, measurer),
                        longestWordWidthPx(clockText, if (late != null) subMediumStyle else subStyle, measurer),
                        if (departure.live) longestWordWidthPx("Live", subMediumStyle, measurer) else 0,
                        platformText?.let { longestWordWidthPx(it, subStyle, measurer) } ?: 0,
                    )
                widestWordPx <= middleWidthPx
            }
        inlineBadgeWidth to fitsEveryRow
    }

/** One departure: its line's badge, where it goes, its time, live mark and platform, and the minutes until it leaves; one TalkBack stop. */
@Composable
private fun DepartureRow(
    departure: Departure,
    nowSeconds: Long,
    zone: TimeZone,
    badgeStyle: TextStyle,
    minutesStyle: TextStyle,
    inline: Boolean,
    inlineBadgeWidth: Dp,
    onClick: (() -> Unit)? = null,
    loading: Boolean = false,
    failureText: String? = null,
) {
    val statusText = failureText ?: if (loading) "Loading route" else null
    val description = departureDescription(departure, nowSeconds, zone, showRoute = onClick != null, statusText = statusText)
    val late = departure.delay?.takeIf { it > 0 }
    val lateColour = MaterialTheme.colorScheme.error
    val minutesText = minutesUntil(departure, nowSeconds)
    val rowModifier =
        Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(
                if (onClick != null) {
                    Modifier.clickable(role = Role.Button, onClickLabel = "Show route", onClick = onClick)
                } else {
                    Modifier
                },
            ).padding(horizontal = Space.lg, vertical = 6.dp)
            .clearAndSetSemantics { contentDescription = description }

    if (inline) {
        Column(
            rowModifier,
            verticalArrangement = Arrangement.spacedBy(Space.xs, Alignment.CenterVertically),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Space.md),
            ) {
                DepartureLineBadge(departure, badgeStyle, Modifier.width(inlineBadgeWidth))
                Column(Modifier.weight(1f)) {
                    DepartureDetails(departure, nowSeconds, zone, late, lateColour)
                }
                if (minutesText != null) {
                    MinutesUntilText(minutesText, minutesStyle, late != null, lateColour)
                }
            }
            if (loading || failureText != null) {
                DepartureRowStatus(loading, failureText, lateColour)
            }
        }
    } else {
        Column(
            rowModifier,
            verticalArrangement = Arrangement.spacedBy(Space.xs),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                DepartureLineBadge(
                    departure = departure,
                    badgeStyle = badgeStyle,
                    modifier =
                        Modifier
                            .weight(1f, fill = false)
                            .widthIn(min = MinBadgeWidth),
                )
                if (minutesText != null) {
                    Spacer(Modifier.width(Space.md))
                    MinutesUntilText(minutesText, minutesStyle, late != null, lateColour)
                }
            }
            DepartureDetails(departure, nowSeconds, zone, late, lateColour)
            if (loading || failureText != null) {
                DepartureRowStatus(loading, failureText, lateColour)
            }
        }
    }
}

@Composable
private fun DepartureLineBadge(
    departure: Departure,
    badgeStyle: TextStyle,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .background(MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.shapes.small)
            .padding(horizontal = BadgePadding, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        val vehicleIcon = departureVehicleIcon(departure.mode)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BadgeIconGap, Alignment.CenterHorizontally),
        ) {
            if (vehicleIcon != null) {
                TextIcon(
                    icon = vehicleIcon,
                    contentDescription = null,
                    size = BadgeIconSize,
                    modifier = Modifier.testTag("departures-badge-icon"),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Text(
                departure.line,
                style = badgeStyle,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun DepartureDetails(
    departure: Departure,
    nowSeconds: Long,
    zone: TimeZone,
    late: Int?,
    lateColour: Color,
) {
    val maxDestinationLines = if (LocalDensity.current.fontScale >= 1.3f) 3 else 2
    Text(
        departure.to,
        style = MaterialTheme.typography.bodyLarge,
        maxLines = maxDestinationLines,
        overflow = TextOverflow.Ellipsis,
    )
    // The time, live mark and platform side by side, wrapping cleanly at large font sizes.
    FlowRow(horizontalArrangement = Arrangement.spacedBy(Space.md)) {
        Text(
            buildAnnotatedString {
                append(clockTime(departure.planned, zone, nowSeconds))
                if (late != null) {
                    withStyle(SpanStyle(color = lateColour, fontWeight = FontWeight.Medium)) { append("\u00A0+$late") }
                }
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (departure.live) {
            Text(
                "Live",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = successColor,
            )
        }
        departure.platform?.let { SmallText(formatPlatformLabel(it, departure.mode ?: TransitLegMode.Rail)) }
    }
}

@Composable
private fun DepartureRowStatus(
    loading: Boolean,
    failureText: String?,
    lateColour: Color,
) {
    if (loading) {
        SmallText("Loading route…")
    } else if (failureText != null) {
        Text(
            failureText,
            style = MaterialTheme.typography.bodySmall,
            color = lateColour,
        )
    }
}

@Composable
private fun MinutesUntilText(
    minutesText: String,
    minutesStyle: TextStyle,
    isLate: Boolean,
    lateColour: Color,
) {
    Text(
        minutesText,
        style = minutesStyle,
        color = if (isLate) lateColour else MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        softWrap = false,
    )
}

private fun departureFailureText(failure: DepartureRunFailure): String =
    when (failure) {
        DepartureRunFailure.Offline -> "Needs a connection"
        DepartureRunFailure.Unreachable -> "Can't reach the timetable"
        DepartureRunFailure.NotFound -> "Route not available"
    }

/** A departure row's shape while the departures are asked: its badge and two lines, static so the page does not flicker. */
@Composable
private fun PlaceholderRow() {
    val shade = MapSurfaces.skeleton
    Row(
        Modifier.heightIn(min = 56.dp).padding(horizontal = Space.lg, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.md),
    ) {
        Box(Modifier.width(MinBadgeWidth).height(20.dp).background(shade, MaterialTheme.shapes.small))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.width(160.dp).height(14.dp).background(shade, CircleShape))
            Box(Modifier.width(96.dp).height(10.dp).background(shade, CircleShape))
        }
    }
}

/**
 * When a departure leaves, as "Now" (in the minute it leaves) or "7 min"; null an hour or more ahead,
 * where its time says it. The minutes are those between the clock times, as the stop's signs count
 * them: at 14:05:40 the 14:07 tram leaves in 2 min, as it does at 14:05:00.
 */
internal fun minutesUntil(
    departure: Departure,
    nowSeconds: Long,
): String? {
    val minutes = departure.expected.floorDiv(60) - nowSeconds.floorDiv(60)
    return when {
        minutes <= 0 -> "Now"
        minutes < 60 -> "$minutes min"
        else -> null
    }
}

/** Small vehicle icon for a departure badge, or null when the departure has no vehicle mode. */
internal fun departureVehicleIcon(mode: TransitLegMode?): ImageVector? =
    when (mode) {
        TransitLegMode.Rail, TransitLegMode.HighSpeedRail, TransitLegMode.RegionalRail -> AppIcons.Train
        TransitLegMode.Subway -> AppIcons.Subway
        TransitLegMode.Tram -> AppIcons.Tram
        TransitLegMode.Bus -> AppIcons.Bus
        TransitLegMode.Ferry -> AppIcons.Ferry
        TransitLegMode.CableCar -> AppIcons.Train
        TransitLegMode.Walk, TransitLegMode.Other, null -> null
    }

private fun departureLineSpeech(
    line: String,
    mode: TransitLegMode?,
): String {
    val prefixes =
        when (mode) {
            TransitLegMode.Rail, TransitLegMode.HighSpeedRail, TransitLegMode.RegionalRail -> listOf("Train", "Monorail")
            TransitLegMode.Subway -> listOf("Subway", "Metro")
            TransitLegMode.Tram -> listOf("Tram")
            TransitLegMode.Bus -> listOf("Bus")
            TransitLegMode.Ferry -> listOf("Ferry")
            TransitLegMode.CableCar -> listOf("Cable car", "Funicular")
            TransitLegMode.Walk, TransitLegMode.Other, null -> return line
        }
    val alreadyNamed =
        prefixes.any { prefix ->
            line.startsWith(prefix, ignoreCase = true) && (line.length == prefix.length || !line[prefix.length].isLetter())
        }
    return if (alreadyNamed) line else "${prefixes.first()} $line"
}

/** What TalkBack says of a departure: "S2 to Ziegelbrücke at 14:47, 2 minutes late, live, platform 32, in 5 min, show route" (or "stop B" for street-level modes). */
internal fun departureDescription(
    departure: Departure,
    nowSeconds: Long,
    zone: TimeZone,
    showRoute: Boolean = false,
    statusText: String? = null,
): String =
    listOfNotNull(
        "${departureLineSpeech(departure.line, departure.mode)} to ${departure.to} at ${clockTime(departure.planned, zone, nowSeconds)}",
        departure.delay?.takeIf { it > 0 }?.let { if (it == 1) "1 minute late" else "$it minutes late" },
        if (departure.live) "live" else null,
        departure.platform?.let { spokenPlatformLabel(it, departure.mode ?: TransitLegMode.Rail) },
        minutesUntil(departure, nowSeconds)?.let { if (it == "Now") "leaving now" else "in $it" },
        statusText,
        if (showRoute) "show route" else null,
    ).joinToString(", ")

/** "14:07", or "Sat 08:18" when on another calendar day than [nowSeconds] in [zone]. */
internal fun clockTime(
    epochSeconds: Long,
    zone: TimeZone,
    nowSeconds: Long? = null,
): String {
    val time = Instant.fromEpochSeconds(epochSeconds).toLocalDateTime(zone)
    val hhMm = "${time.hour.toString().padStart(2, '0')}:${time.minute.toString().padStart(2, '0')}"
    val today = nowSeconds?.let { Instant.fromEpochSeconds(it).toLocalDateTime(zone).date }
    return if (today != null && time.date != today) "${weekdayShort(time.date)} $hhMm" else hhMm
}

/**
 * The zone the departures' times are told in when a Swiss Transport API board has no explicit zone ID.
 * The minutes until a departure do not depend on it.
 */
internal val TIMETABLE_ZONE: TimeZone = TimeZone.of("Europe/Zurich")

private val BadgePadding = 6.dp
private val BaseBadgeIconSize = 14.dp
private val BadgeIconSize = 14.sp
private val BadgeIconGap = 4.dp

/** A short line's badge ("S2") as wide as a thumb's tap, so a list of them reads as one column. */
private val MinBadgeWidth = 48.dp

/** Upper bound on a line badge width so long line names never squeeze destination text at 200 % font. */
private val MaxBadgeWidth = 116.dp
