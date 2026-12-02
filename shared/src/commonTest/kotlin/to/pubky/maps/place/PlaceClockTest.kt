package to.pubky.maps.place

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A place's opening hours are judged at the place's own time, not the phone's. */
class PlaceClockTest {
    private val newYork = TimeZone.of("America/New_York")
    private val zurich = TimeZone.of("Europe/Zurich")

    @Test
    fun centralEuropeanPlacesAreOnZurichTime() {
        val places =
            mapOf(
                "Zürich" to GeoPoint(47.3769, 8.5417),
                "Berlin" to GeoPoint(52.5200, 13.4050),
                "Vienna" to GeoPoint(48.2082, 16.3738),
                "Rome" to GeoPoint(41.9028, 12.4964),
                "Palermo" to GeoPoint(38.1157, 13.3615),
                "Warsaw" to GeoPoint(52.2297, 21.0122),
                "Kraków" to GeoPoint(50.0647, 19.9450),
                "Budapest" to GeoPoint(47.4979, 19.0402),
                "Novi Sad" to GeoPoint(45.2671, 19.8335),
                "Paris" to GeoPoint(48.8566, 2.3522),
                "Marseille" to GeoPoint(43.2965, 5.3698),
                "Barcelona" to GeoPoint(41.3874, 2.1686),
                "Palma" to GeoPoint(39.5696, 2.6502),
                "Madrid" to GeoPoint(40.4168, -3.7038),
                "Seville" to GeoPoint(37.3891, -5.9845),
                "Málaga" to GeoPoint(36.7213, -4.4214),
                "Cádiz" to GeoPoint(36.5271, -6.2886),
                "Nantes" to GeoPoint(47.2184, -1.5536),
                "Brest" to GeoPoint(48.3904, -4.4861),
                "Calais" to GeoPoint(50.9513, 1.8587),
                "Brussels" to GeoPoint(50.8503, 4.3517),
                "Amsterdam" to GeoPoint(52.3676, 4.9041),
                "Hamburg" to GeoPoint(53.5511, 9.9937),
            )
        for ((name, point) in places) assertEquals(zurich, placeTimeZone(point), name)
    }

    @Test
    fun placesOnAnotherClockAreNotTakenForCentralEurope() {
        val places =
            mapOf(
                "London" to GeoPoint(51.5072, -0.1276),
                "Ramsgate" to GeoPoint(51.3358, 1.4160),
                "Lowestoft" to GeoPoint(52.4811, 1.7500),
                "Isle of Wight" to GeoPoint(50.5800, -1.2900),
                "Jersey" to GeoPoint(49.1858, -2.1100),
                "Dublin" to GeoPoint(53.3498, -6.2603),
                "Lisbon" to GeoPoint(38.7223, -9.1393),
                "Faro" to GeoPoint(37.0194, -7.9304),
                "Vila Real de Santo António" to GeoPoint(37.1950, -7.4170),
                "Tangier" to GeoPoint(35.7595, -5.8340),
                "Miranda do Douro" to GeoPoint(41.4956, -6.2738),
                "Algiers" to GeoPoint(36.7538, 3.0588),
                "Annaba" to GeoPoint(36.9000, 7.7667),
                "Bizerte" to GeoPoint(37.2744, 9.8739),
                "Kaliningrad" to GeoPoint(54.7104, 20.4522),
                "Corfu" to GeoPoint(39.6243, 19.9217),
                "Timișoara" to GeoPoint(45.7489, 21.2087),
                "Uzhhorod" to GeoPoint(48.6208, 22.2879),
                "Lviv" to GeoPoint(49.8397, 24.0297),
                "Grodno" to GeoPoint(53.6694, 23.8131),
                "Vilnius" to GeoPoint(54.6872, 25.2797),
                "Helsinki" to GeoPoint(60.1699, 24.9384),
                "New York" to GeoPoint(40.7128, -74.0060),
            )
        for ((name, point) in places) assertNull(placeTimeZone(point), name)
    }

    @Test
    fun aZurichPlaceIsToldZurichTimeOnAPhoneSetToNewYork() {
        // 06:00 in New York is 12:00 in Zürich.
        val clock = PlaceClock(LocalDateTime(2026, 11, 25, 6, 0).toInstant(newYork), newYork)
        assertEquals(LocalDateTime(2026, 11, 25, 12, 0), clock.at(GeoPoint(47.3769, 8.5417)))
        // In summer too: both keep summer time, and Zürich stays six hours ahead.
        val summer = PlaceClock(LocalDateTime(2026, 7, 1, 6, 0).toInstant(newYork), newYork)
        assertEquals(LocalDateTime(2026, 7, 1, 12, 0), summer.at(GeoPoint(47.3769, 8.5417)))
    }

    @Test
    fun aPlaceOfUnknownZoneOrWithoutAPointIsToldThePhonesTime() {
        val clock = PlaceClock(LocalDateTime(2026, 11, 25, 6, 0).toInstant(newYork), newYork)
        assertEquals(LocalDateTime(2026, 11, 25, 6, 0), clock.at(GeoPoint(51.5072, -0.1276)))
        assertEquals(LocalDateTime(2026, 11, 25, 6, 0), clock.at(null))
    }
}
