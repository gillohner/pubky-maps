package to.pubky.maps.android

import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import to.pubky.maps.links.LinkProvider
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.RouteStartChoice
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.TrackPanel
import to.pubky.maps.tracks.TrackSheet
import to.pubky.maps.ui.SheetStop

/** A fixed clock and language for place pages in screenshots: Wednesday 10 December 2026, 10:00 in Zürich. */
internal fun fixedPlaceContext(
    distance: String? = null,
    provider: LinkProvider? = null,
) = PlacePageContext(
    now = LocalDateTime(LocalDate(2026, 12, 10), LocalTime(10, 0)),
    nowMillis = 1_797_000_000_000,
    timeZone = TimeZone.of("Europe/Zurich"),
    language = "en",
    distance = distance,
    provider = provider,
)

/** Actions that do nothing: a place page as a signed-out phone shows it, with Directions, Start here and Share. */
internal val signedOutActions =
    PlacePageActions(
        onClose = {},
        onShare = {},
        openIn = emptyList(),
        onOpenIn = {},
        onOpenLink = {},
        onLoadMorePosts = {},
        onDirections = {},
        routeStart = RouteStartChoice(chosen = false, onToggle = {}),
    )

/** The place page of [page] (null: a link still being read) as the map screen shows it, the sheet at [stop]. */
internal fun placeSlot(
    page: PlacePageState?,
    context: PlacePageContext = fixedPlaceContext(),
    actions: PlacePageActions = signedOutActions,
    stop: SheetStop = SheetStop.Half,
) = PlacePageSlot(
    full = stop == SheetStop.Full,
    sheet = { frame -> PlaceSheet(page, context, actions, stop, {}, frame) },
    panel = { modifier -> PlacePanel(page, context, actions, modifier) },
)

/** An open track as the map screen shows it: its sheet on a phone at [stop], its panel on a wide screen. */
internal fun trackSlot(
    track: OpenTrack,
    stop: SheetStop = SheetStop.Lowest,
    mark: Double? = null,
    directions: Boolean = track.track.lines.isNotEmpty(),
    saved: Boolean = false,
) = PlacePageSlot(
    full = false,
    sheet = { frame ->
        TrackSheet(
            track,
            stop = stop,
            onStopChange = {},
            onClosed = {},
            frame = frame,
            onShare = {},
            saved = saved,
            onSave = {},
            onDirectionsToStart = if (directions) ({}) else null,
            profileMark = mark,
            onProfileMark = {},
            // Fixed, so the start reads the same on every machine.
            zone = TimeZone.of("Europe/Zurich"),
        )
    },
    panel = { modifier ->
        TrackPanel(
            track,
            onClose = {},
            modifier = modifier,
            onShare = {},
            saved = saved,
            onSave = {},
            onDirectionsToStart = if (directions) ({}) else null,
            profileMark = mark,
            onProfileMark = {},
            zone = TimeZone.of("Europe/Zurich"),
        )
    },
)
