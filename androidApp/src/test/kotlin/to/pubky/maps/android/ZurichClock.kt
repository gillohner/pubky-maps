package to.pubky.maps.android

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import to.pubky.maps.place.PlaceClock

/** A clock at [time] on a phone set to Zürich's zone, so every place in a test is told [time]. */
fun zurichClock(time: LocalDateTime): PlaceClock = TimeZone.of("Europe/Zurich").let { PlaceClock(time.toInstant(it), it) }
