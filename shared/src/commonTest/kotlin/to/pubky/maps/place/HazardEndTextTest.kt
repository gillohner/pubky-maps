package to.pubky.maps.place

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlin.test.Test
import kotlin.test.assertEquals

/** When a hazard on a place page ends: the time when that is today, else the date. */
class HazardEndTextTest {
    private val tokyo = TimeZone.of("Asia/Tokyo")

    private fun millis(at: LocalDateTime) = at.toInstant(tokyo).toEpochMilliseconds()

    private val now = LocalDateTime(2027, 1, 2, 9, 15)
    private val context = PlacePageContext(now = now, nowMillis = millis(now), timeZone = tokyo, language = "ja", distance = null)

    @Test
    fun aHazardEndingTodayShowsItsTime() {
        assertEquals("13:15", hazardEndText(millis(LocalDateTime(2027, 1, 2, 13, 15)), context))
        assertEquals("23:59", hazardEndText(millis(LocalDateTime(2027, 1, 2, 23, 59)), context))
    }

    @Test
    fun aHazardEndingAnotherDayShowsItsDate() {
        assertEquals("3 Jan 2027", hazardEndText(millis(LocalDateTime(2027, 1, 3, 0, 5)), context))
        assertEquals("9 Jan 2027", hazardEndText(millis(LocalDateTime(2027, 1, 9, 9, 15)), context))
    }
}
