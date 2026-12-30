package to.pubky.maps.place

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.links.GeoPoint
import kotlin.time.Clock
import kotlin.time.Instant

/** Builds a [PlaceClock] for the current instant in [clock] and the phone's current time zone. */
internal fun defaultPlaceClock(clock: Clock = Clock.System): PlaceClock =
    PlaceClock(clock.now(), TimeZone.currentSystemDefault(), PlaceTimeZones.version.value)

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
    /** Optional test-only time-zone lookup override, outside primary constructor so equality stays intact. */
    internal var zoneLookup: ((GeoPoint) -> TimeZone?)? = null

    /** The local time at [point]. */
    fun at(point: GeoPoint?): LocalDateTime = now.toLocalDateTime(zoneAt(point))

    /** The zone of [point]'s clock: its own where the app knows it, else the phone's. */
    fun zoneAt(point: GeoPoint?): TimeZone =
        point?.let { p ->
            val lookup = zoneLookup
            if (lookup != null) lookup(p) else placeTimeZone(p)
        } ?: phoneZone
}

/**
 * The IANA time zone a place at [point] keeps its clock in, or null where the app does not know it
 * (open ocean, or outside Central Europe while the bundled boundaries are still loading).
 */
fun placeTimeZone(point: GeoPoint): TimeZone? = PlaceTimeZones.timeZoneAt(point)

/** [zone] trimmed when it names a known IANA time zone, else null. */
internal fun validTimeZoneId(zone: String?): String? =
    zone?.trim()?.takeIf { id -> id.isNotEmpty() && runCatching { TimeZone.of(id) }.isSuccess }

/** The zone an event tells its times in: its card's [zone], else [point]'s own clock, else [phoneZone]. */
internal fun eventTimeZone(
    zone: String?,
    point: GeoPoint?,
    phoneZone: TimeZone,
): TimeZone = validTimeZoneId(zone)?.let(TimeZone::of) ?: point?.let(::placeTimeZone) ?: phoneZone

/**
 * The strict coordinates a place page keeps or draws as the place itself (pin, saved point, notes,
 * street-level photos, departures): [place]'s own point when pinned ([PlaceRef.pinned], never a map
 * view or search centre), else its loaded [card]'s point.
 */
fun placePagePoint(
    place: PlaceRef?,
    card: PlaceCardInfo? = null,
): GeoPoint? = place?.point?.takeIf { place.pinned } ?: card?.point

/**
 * The coordinates a place page uses for its actions (Directions, Add stop, Start here, Open in),
 * distance and local clock: [placePagePoint] first (pinned point, else loaded [card]'s point),
 * falling back to [place]'s own point when it is a map view or search centre.
 */
fun placeActionPoint(
    place: PlaceRef?,
    card: PlaceCardInfo? = null,
): GeoPoint? = placePagePoint(place, card) ?: place?.point

/**
 * The local date and time at a place page ([placeActionPoint]), or [clock]'s phone time when neither
 * [place] nor [card] has a point (or its time zone is unknown).
 */
fun placePageNow(
    clock: PlaceClock,
    place: PlaceRef?,
    card: PlaceCardInfo? = null,
): LocalDateTime = clock.at(placeActionPoint(place, card))
