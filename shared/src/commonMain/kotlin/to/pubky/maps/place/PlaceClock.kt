package to.pubky.maps.place

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.links.GeoPoint
import kotlin.time.Instant

/**
 * The time [now], told where a place is: a place's opening hours are its own local times, so a
 * phone set to another zone (or a user looking at another city from abroad) is told whether the
 * place is open there now, as Google Maps tells it. A place whose zone the app does not know
 * (such as open ocean) is judged in [phoneZone], as is a place with no point. [zonesVersion]
 * increments once bundled time zone polygons finish loading so open views re-evaluate.
 */
data class PlaceClock(
    val now: Instant,
    val phoneZone: TimeZone,
    val zonesVersion: Int = 0,
) {
    /** The local time at [point]. */
    fun at(point: GeoPoint?): LocalDateTime = now.toLocalDateTime(zoneAt(point))

    /** The zone of [point]'s clock: its own where the app knows it, else the phone's. */
    fun zoneAt(point: GeoPoint?): TimeZone = point?.let(::placeTimeZone) ?: phoneZone
}

/**
 * The IANA time zone a place at [point] keeps its clock in, or null where the app does not know it
 * (open ocean, or outside Central Europe while the bundled boundaries are still loading).
 */
fun placeTimeZone(point: GeoPoint): TimeZone? = PlaceTimeZones.timeZoneAt(point)
