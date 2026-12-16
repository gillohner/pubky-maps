package to.pubky.maps.place

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.links.GeoPoint
import kotlin.time.Instant

/**
 * The time [now], told where a place is: a place's opening hours are its own local times, so a
 * phone set to another zone (or a user looking at Zürich from abroad) is told whether the place is
 * open there now, as Google Maps tells it. A place whose zone the app does not know is judged in
 * [phoneZone], as is a place with no point.
 */
data class PlaceClock(
    val now: Instant,
    val phoneZone: TimeZone,
) {
    /** The local time at [point]. */
    fun at(point: GeoPoint?): LocalDateTime = now.toLocalDateTime(zoneAt(point))

    /** The zone of [point]'s clock: its own where the app knows it, else the phone's. */
    fun zoneAt(point: GeoPoint?): TimeZone = point?.let(::placeTimeZone) ?: phoneZone
}

/**
 * The zone a place at [point] keeps its clock in, null where the app does not know it. Known: the
 * boxes of [CENTRAL_EUROPE], which hold only land on Central European Time with the EU's summer
 * time (Switzerland, Germany, Austria, Italy, France, Spain, the Benelux, Poland, Czechia, Hungary and
 * their neighbours), told as Europe/Zurich, whose rules they all share.
 */
fun placeTimeZone(point: GeoPoint): TimeZone? = CENTRAL_EUROPEAN_TIME.takeIf { CENTRAL_EUROPE.any { it.holds(point) } }

private val CENTRAL_EUROPEAN_TIME: TimeZone = TimeZone.of("Europe/Zurich")

private class Box(
    val south: Double,
    val north: Double,
    val west: Double,
    val east: Double,
) {
    fun holds(point: GeoPoint): Boolean = point.lat in south..north && point.lon in west..east
}

/**
 * Boxes drawn to leave out every place on another clock: Great Britain (Kent reaches 1.45° E, the
 * Isle of Wight 50.57° N), the Channel Islands (to 1.93° W), Portugal (to 6.19° W), Morocco,
 * Algeria and Tunisia (which keep no summer time; to 37.35° N), Kaliningrad (from 19.63° E),
 * Greece's Ionian islands (from 19.37° E), Romania, Ukraine, Belarus, Lithuania and everything
 * further east. A Central European place outside them (Galicia, Denmark, Sweden, eastern Poland and Hungary,
 * Belgrade, Sicily's south-east) is judged in the phone's zone, as before.
 */
private val CENTRAL_EUROPE =
    listOf(
        // Germany, Switzerland, Austria, Italy, Czechia, Poland, the Netherlands' east, Croatia, Slovenia.
        Box(south = 37.6, north = 55.1, west = 5.8, east = 19.0),
        // France and eastern Spain, with the Balearics.
        Box(south = 37.2, north = 50.5, west = -1.8, east = 5.8),
        // Spain's interior: Madrid, Seville, Bilbao.
        Box(south = 37.2, north = 43.8, west = -6.1, east = -1.8),
        // Andalusia's coast (Málaga, Cádiz), short of Portugal (from 7.4° W here) and Morocco (to 35.92° N).
        Box(south = 36.0, north = 37.2, west = -7.0, east = -1.8),
        // Western France: Brittany, Nantes, Bordeaux.
        Box(south = 43.8, north = 48.9, west = -5.2, east = -1.8),
        // Northern France, Belgium and the Netherlands.
        Box(south = 50.5, north = 53.7, west = 1.8, east = 5.8),
        // Eastern Poland (Warsaw, Kraków) and Slovakia's north, short of Kaliningrad, Belarus and Ukraine.
        Box(south = 49.1, north = 54.2, west = 19.0, east = 22.5),
        // Hungary's middle (Budapest) and Serbia's north, short of Romania (from 20.26° E).
        Box(south = 45.0, north = 48.5, west = 19.0, east = 20.2),
    )
