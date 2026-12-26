package to.pubky.maps.search

import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.CardEvent
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.clock
import to.pubky.maps.place.eventTimeZone
import to.pubky.maps.place.formatCoordinate
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * When an event Pinakes knows takes place: its [start] and, when its page says, its [end]; and the
 * service it is listed on ([site]: "Meetup", "Luma"), which is where its page and its tickets are.
 * An [allDay] event (only a card read says so) has days, not times: it starts at its first day's
 * midnight and ends at the midnight after its last ([allDayDays]).
 */
data class EventTime(
    val start: Instant,
    val end: Instant?,
    val site: String?,
    val allDay: Boolean = false,
    /** IANA time zone id when Pinakes' search card names one (`Europe/Zurich`), else null. */
    val zone: String? = null,
) {
    /** The zone this event tells its times in: its card's [zone], else [point]'s own clock, else [phoneZone]. */
    fun zoneOf(
        point: GeoPoint?,
        phoneZone: TimeZone,
    ): TimeZone = eventTimeZone(zone, point, phoneZone)

    /** Converts this search timing into the [CardEvent] carried by [to.pubky.maps.place.PlaceRef]. */
    fun toCardEvent(): CardEvent =
        CardEvent(
            startMillis = start.toEpochMilliseconds(),
            endMillis = end?.toEpochMilliseconds(),
            allDay = allDay,
            zone = zone,
        )

    /** Explicit end time when present and strictly after [start], else null. */
    internal fun explicitEnd(): Instant? = end?.takeIf { it > start }

    /**
     * Effective end instant for a timed event: [explicitEnd] if present, otherwise [start] plus
     * [START_ONLY_EVENT_DURATION].
     */
    internal fun timedEnd(): Instant = explicitEnd() ?: (start + START_ONLY_EVENT_DURATION)

    /**
     * Not over at [now]: before its explicit end, or when none is given (or not after [start]),
     * within [START_ONLY_EVENT_DURATION] of [start].
     * Search's cards are never [allDay]; the page tells an all-day one by its days ([overAt]).
     */
    fun upcomingAt(now: Instant): Boolean = timedEnd() > now

    /**
     * Over at [now] in [zone]: past its end (or [START_ONLY_EVENT_DURATION] without one), or for an
     * all-day one, past its last day.
     */
    fun overAt(
        now: Instant,
        zone: TimeZone,
    ): Boolean = if (allDay) now.toLocalDateTime(zone).date > allDayDays(zone).endInclusive else !upcomingAt(now)

    /** Begun at [now] in [zone]: past its start, or for an all-day one, on or past its first day. */
    fun startedAt(
        now: Instant,
        zone: TimeZone,
    ): Boolean = if (allDay) now.toLocalDateTime(zone).date >= allDayDays(zone).start else start <= now

    /**
     * The first and last day of an all-day event in [zone]. Its start is that day's midnight and its
     * end the midnight after its last day, written in the event's zone or in UTC (a date alone, as
     * `2026-12-19T00:00:00Z`): each is read as the day of the midnight nearest to it, which is right
     * for both within 12 hours of UTC and needs no day length (a day of summer time's change has 23 or
     * 25 hours). With no end, or one not after its start, it is one day.
     */
    fun allDayDays(zone: TimeZone): ClosedRange<LocalDate> {
        val first = (start + HALF_DAY).toLocalDateTime(zone).date
        val last = explicitEnd()?.let { (it - HALF_DAY).toLocalDateTime(zone).date }
        return first..(last?.takeIf { it >= first } ?: first)
    }
}

private val HALF_DAY = 12.hours

/**
 * How long a timed event with no end time stays under way ("Now") after [EventTime.start]:
 * sources often omit the end time, so treating the event as over at its start minute would drop it
 * from search and show "Ended" in red just as it begins.
 */
private val START_ONLY_EVENT_DURATION = 3.hours

/**
 * True when [text] as a whole asks for events ("events", "Event", accents, case and spaces around it
 * ignored): search then lists the events Pinakes knows in the area, soonest first
 * ([pinakesEventsUrl]), in place of places named so. Only the word, as a kind of place is only its
 * word ([searchCategoryOf]): "events zürich" or a place named "Event Hall" is a search for a place.
 */
fun isEventSearch(text: String): Boolean = normalizeForMatch(text) in EVENT_WORDS

/** What the search page's Events entry calls itself and searches when tapped ([isEventSearch]). */
internal const val EVENTS_QUERY = "Events"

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
    tags: List<String> = emptyList(),
    query: String? = null,
    facet: String? = null,
): String =
    URLBuilder(server)
        .apply {
            appendPathSegments("v1", "search")
            query?.trim()?.takeIf { it.isNotEmpty() }?.let { parameters.append("q", it) }
            parameters.append("type", "Event")
            parameters.append("from", "now-1d")
            parameters.append("sort", "start")
            if (tags.isNotEmpty()) {
                parameters.append("tags", tags.joinToString(","))
                if (tags.size > 1) parameters.append("match", "all")
            }
            if (facet != null) parameters.append("facet", facet)
            if (within != null) {
                parameters.append("bbox", within.parameter())
            } else {
                parameters.append("near", "${formatCoordinate(area.centre.lat)},${formatCoordinate(area.centre.lon)}")
                parameters.append("radius", area.pinakesRadiusMeters.toString())
            }
            parameters.append("limit", EVENTS_PER_ASK.toString())
        }.buildString()

/**
 * When [event] is, as its row and its page say it in [zone] (the place's own clock): "Today, 19:00–22:00",
 * "Tomorrow, 19:00", "Wed 6 Jan, 19:00–22:00", the year added when it is 300 days or more away
 * ("Wed 6 Jan 2027, 19:00"); one within its day ends with its end time, as does one ending before 06:00 the next day
 * ("Today, 22:00–02:00"), any other ends with its last day ("Sat 19 Dec, 10:00 – Sun 20 Dec"); one
 * that has begun says until when: its time within a day, else its day ("Now, until 22:00", "Now,
 * until Sun 20 Dec"), or "Now" for three hours when no end is given; one over says "Ended" (the list
 * stays open past its end). An all-day event says only its days ([allDayText]).
 */
fun eventTimeText(
    event: EventTime,
    now: Instant,
    zone: TimeZone,
): String {
    if (event.allDay) return allDayText(event, now, zone)
    val today = now.toLocalDateTime(zone).date
    val start = event.start.toLocalDateTime(zone)
    val endsAt = event.explicitEnd()
    val end = endsAt?.toLocalDateTime(zone)
    // The list stays open past an event's end: its row says so rather than "Now, until".
    if (event.timedEnd() <= now) return "Ended"
    if (event.start <= now) {
        if (endsAt != null && end != null) {
            val until = if (endsAt - now < 1.days) timeOf(end) else dayText(end, today, withYear = false).lowercaseDayWord()
            return "Now, until $until"
        }
        return "Now"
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

/**
 * When an all-day [event] is, by its days alone ([EventTime.allDayDays]): "Today", "Tomorrow", "Sat 19
 * Dec", "Sat 19 Dec – Sun 20 Dec"; under way, "Today" on its last day, else "Now, until Sun 20 Dec";
 * "Ended" once its last day is over.
 */
private fun allDayText(
    event: EventTime,
    now: Instant,
    zone: TimeZone,
): String {
    val today = now.toLocalDateTime(zone).date
    val days = event.allDayDays(zone)
    if (today > days.endInclusive) return "Ended"
    if (today >= days.start) {
        return if (days.endInclusive ==
            today
        ) {
            "Today"
        } else {
            "Now, until ${dayText(days.endInclusive, today, withYear = false).lowercaseDayWord()}"
        }
    }
    val far = event.start - now >= FAR_AHEAD
    val begins = dayText(days.start, today, withYear = far)
    return if (days.endInclusive ==
        days.start
    ) {
        begins
    } else {
        "$begins – ${dayText(days.endInclusive, today, withYear = far).lowercaseDayWord()}"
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
    today: LocalDate,
    withYear: Boolean,
): String = dayText(at.date, today, withYear)

private fun dayText(
    date: LocalDate,
    today: LocalDate,
    withYear: Boolean,
): String =
    when (date) {
        today -> {
            "Today"
        }

        today.plus(DatePeriod(days = 1)) -> {
            "Tomorrow"
        }

        else -> {
            val day = "${WEEKDAYS_SHORT[date.dayOfWeek.ordinal]} ${date.day} ${MONTHS_SHORT[date.month.ordinal]}"
            if (withYear) "$day ${date.year}" else day
        }
    }

private val WEEKDAYS_SHORT = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

private val MONTHS_SHORT = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
