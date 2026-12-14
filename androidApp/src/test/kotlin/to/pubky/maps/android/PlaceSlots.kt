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

/** Actions that do nothing, with Share: a place page as a signed-out phone shows it without routing. */
internal val shareOnlyActions =
    PlacePageActions(onClose = {}, onShare = {}, openIn = emptyList(), onOpenIn = {}, onOpenLink = {}, onLoadMorePosts = {})

/** The place page of [page] (null: a link still being read) as the map screen shows it, the sheet at [stop]. */
internal fun placeSlot(
    page: PlacePageState?,
    context: PlacePageContext = fixedPlaceContext(),
    actions: PlacePageActions = shareOnlyActions,
    stop: SheetStop = SheetStop.Half,
) = PlacePageSlot(
    full = stop == SheetStop.Full,
    sheet = { frame -> PlaceSheet(page, context, actions, stop, {}, frame) },
    panel = { modifier -> PlacePanel(page, context, actions, modifier) },
)
