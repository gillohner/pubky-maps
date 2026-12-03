package to.pubky.maps.account

import kotlinx.coroutines.Dispatchers
import to.pubky.maps.cache.NotPlacePages
import to.pubky.maps.core.needsPlaceCard
import to.pubky.maps.place.PlaceData

/**
 * The bookmarked or tagged web pages that are places, by the core's `needsPlaceCard` rule and the
 * Pinakes cards of [data] (also the names round's, [PinakesWebPagePlaces.card]); the not-a-place
 * answers are kept in [remembered] (null: in memory only).
 */
fun androidWebPagePlaces(
    remembered: NotPlacePages?,
    data: () -> PlaceData,
): PinakesWebPagePlaces =
    PinakesWebPagePlaces(::needsPlaceCard, data, now = System::currentTimeMillis, remembered = remembered, io = Dispatchers.IO)
