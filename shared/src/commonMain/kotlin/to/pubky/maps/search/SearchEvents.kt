package to.pubky.maps.search

import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.clock
import to.pubky.maps.place.formatCoordinate
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * When an event Pinakes knows takes place: its [start] and, when its page says, its [end]; and the
 * service it is listed on ([site]: "Meetup", "Luma"), which is where its page and its tickets are.
 */
data class EventTime(
    val start: Instant,
    val end: Instant?,
    val site: String?,
) {
    /** Not over at [now]: it ends later, or it has no end and starts later. */
    fun upcomingAt(now: Instant): Boolean = (end ?: start) > now
}

/**
 * True when [text] as a whole asks for events ("events", "Event", accents, case and spaces around it
 * ignored): search then lists the events Pinakes knows in the area, soonest first
 * ([pinakesEventsUrl]), in place of places named so. Only the word, as a kind of place is only its
 * word ([searchCategoryOf]): "events zürich" or a place named "Event Hall" is a search for a place.
 */
fun isEventSearch(text: String): Boolean = normalizeForMatch(text) in EVENT_WORDS

private val EVENT_WORDS = setOf("event", "events", "upcoming events")

/**
 * How many events one ask reads: more than the list shows ([SearchRanking.MAX_RESULTS]), as some may
 * already be over ([EventTime.upcomingAt]): Pinakes is asked from a day back, so one that began last
 * night and runs on is listed too.
 */
internal const val EVENTS_PER_ASK = 30

/**
 * Pinakes' search URL on [server] for the events of the area ([SearchArea.pinakesRadiusMeters] around
 * its centre, or with [within] those inside that box) that start from a day ago on, in the order they
 * start (`type=Event&from=now-1d&sort=start`). Pinakes matches `Event` with its subtypes
 * (`MusicEvent`); an event without a point is not in a box or a radius, so a calendar's holidays are
 * left out. No viewer: the boost Pinakes gives the places the people one follows referenced works with
 * its own ranking, not with `sort=start`.
 */
fun pinakesEventsUrl(
    server: String,
    area: SearchArea,
    within: GeoBox? = null,
): String =
    URLBuilder(server)
        .apply {
            appendPathSegments("v1", "search")
            parameters.append("type", "Event")
            parameters.append("from", "now-1d")
            parameters.append("sort", "start")
            if (within != null) {
                parameters.append("bbox", within.parameter())
            } else {
                parameters.append("near", "${formatCoordinate(area.centre.lat)},${formatCoordinate(area.centre.lon)}")
                parameters.append("radius", area.pinakesRadiusMeters.toString())
            }
            parameters.append("limit", EVENTS_PER_ASK.toString())
        }.buildString()

/**
 * When [event] is, as its row says it in [zone] (the place's own clock): "Today, 19:00–22:00",
 * "Tomorrow, 19:00", "Wed 6 Jan, 19:00–22:00", the year added when it is 300 days or more away
 * ("Wed 6 Jan 2027, 19:00"); one within its day ends with its end time, as does one ending before 06:00 the next day
 * ("Today, 22:00–02:00"), any other ends with its last day ("Sat 19 Dec, 10:00 – Sun 20 Dec"); one
 * that has begun says until when: its time within a day, else its day ("Now, until 22:00", "Now,
 * until Sun 20 Dec"); one over says "Ended" (the list stays open past its end).
 */
fun eventTimeText(
    event: EventTime,
    now: Instant,
    zone: TimeZone,
): String {
    val today = now.toLocalDateTime(zone).date
    val start = event.start.toLocalDateTime(zone)
    val endsAt = event.end?.takeIf { it > event.start }
    val end = endsAt?.toLocalDateTime(zone)
    // The list stays open past an event's end: its row says so rather than "Now, until".
    if ((endsAt ?: event.start) <= now) return "Ended"
    if (event.start <= now && endsAt != null && end != null) {
        val until = if (endsAt - now < 1.days) timeOf(end) else dayText(end, today, withYear = false).lowercaseDayWord()
        return "Now, until $until"
    }
    val far = event.start - now >= FAR_AHEAD
    val begins = "${dayText(start, today, withYear = far)}, ${timeOf(start)}"
    return when {
        endsAt == null || end == null -> begins

        end.date == start.date -> "$begins–${timeOf(end)}"

        // An evening that runs past midnight still reads as an evening: "Today, 22:00–02:00".
        endsAt - event.start < 1.days && end.date ==
            start.date.plus(
                DatePeriod(days = 1),
            ) && end.hour < NIGHT_ENDS -> "$begins–${timeOf(end)}"

        else -> "$begins – ${dayText(end, today, withYear = far).lowercaseDayWord()}"
    }
}

/** An event that ends the next day before this hour is an evening that ran late, not two days. */
private const val NIGHT_ENDS = 6

/** "tomorrow" inside a line, as "Today" and "Tomorrow" start one. */
private fun String.lowercaseDayWord() = if (this == "Tomorrow") "tomorrow" else this

/** From this far ahead an event's day names its year: a row for a date next year must not read as this year's. */
private val FAR_AHEAD = 300.days

private fun timeOf(at: LocalDateTime) = clock(at.hour * 60 + at.minute)

private fun dayText(
    at: LocalDateTime,
    today: kotlinx.datetime.LocalDate,
    withYear: Boolean,
): String =
    when (at.date) {
        today -> {
            "Today"
        }

        today.plus(DatePeriod(days = 1)) -> {
            "Tomorrow"
        }

        else -> {
            val day = "${WEEKDAYS_SHORT[at.date.dayOfWeek.ordinal]} ${at.date.day} ${MONTHS_SHORT[at.date.month.ordinal]}"
            if (withYear) "$day ${at.date.year}" else day
        }
    }

private val WEEKDAYS_SHORT = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

private val MONTHS_SHORT = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
