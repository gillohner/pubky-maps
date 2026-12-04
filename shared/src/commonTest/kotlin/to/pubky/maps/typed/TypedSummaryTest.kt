package to.pubky.maps.typed

import to.pubky.maps.write.ConditionAbout
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.EntranceIs
import to.pubky.maps.write.PaidHow
import to.pubky.maps.write.TypedKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TypedSummaryTest {
    private val now = 10_000L

    @Test
    fun theNewestConditionPerSubjectIsShownCurrentOnesFirstAndAnExpiredOneOnlyAsPast() {
        val summary =
            summarize(
                listOf(
                    post(ME, "1", TypedContent.Condition(ConditionAbout.Water, ConditionIs.Dry, null, expiresAt = 20_000), at = 5_000),
                    post(FRIEND, "2", TypedContent.Condition(ConditionAbout.Water, ConditionIs.Ok, null, expiresAt = 30_000), at = 4_000),
                    post(
                        FRIEND,
                        "3",
                        TypedContent.Condition(ConditionAbout.Toilet, ConditionIs.Closed, "Locked", expiresAt = 9_000),
                        at = 8_000,
                    ),
                ),
                now,
            )

        assertEquals(listOf(ConditionAbout.Water, ConditionAbout.Toilet), summary.conditions.map { it.about })
        val water = summary.conditions[0]
        assertEquals(ConditionIs.Dry, water.state, "the newest post about water wins")
        assertTrue(water.current)
        val toilet = summary.conditions[1]
        assertFalse(toilet.current, "expired: past, never current")
        assertEquals("Locked", toilet.note)
    }

    @Test
    fun paidHereSaysTheNewestPaymentAndHowManySayIt() {
        val summary =
            summarize(
                listOf(
                    post(ME, "1", TypedContent.Paid(PaidHow.Lightning, at = 2_000)),
                    post(FRIEND, "2", TypedContent.Paid(PaidHow.Onchain, at = 7_000)),
                ),
                now,
                counts = mapOf(TypedKind.Paid to 9),
            )
        val paid = summary.paid!!
        assertEquals(PaidHow.Onchain, paid.how)
        assertEquals(7_000, paid.at)
        assertEquals(9, paid.count, "Nexus knows of more than were read")
    }

    @Test
    fun eachPersonsNewestRatingCountsOnce() {
        val summary =
            summarize(
                listOf(
                    post(ME, "1", TypedContent.Review(1, null), at = 1_000),
                    post(ME, "2", TypedContent.Review(5, null), at = 2_000),
                    post(FRIEND, "3", TypedContent.Review(4, "Nice"), at = 3_000),
                ),
                now,
            )
        assertEquals(4.5, summary.rating!!.average)
        assertEquals(2, summary.rating!!.count)
    }

    @Test
    fun accessTakesTheNewestOfEachFact() {
        val summary =
            summarize(
                listOf(
                    post(ME, "1", TypedContent.Access(EntranceIs.Steps, true, "Old note"), at = 1_000),
                    post(FRIEND, "2", TypedContent.Access(EntranceIs.Ramp, null, null), at = 2_000),
                ),
                now,
            )
        assertEquals(AccessLine(EntranceIs.Ramp, true, listOf("Old note")), summary.access)
    }

    @Test
    fun speciesAreOneLineEachWithTheirFinds() {
        val summary =
            summarize(
                listOf(
                    post(ME, "1", TypedContent.Found("Bufo bufo", "Common toad", 3), at = 1_000),
                    post(FRIEND, "2", TypedContent.Found("bufo bufo", null, null), at = 2_000),
                    post(FRIEND, "3", TypedContent.Found("Morchella esculenta", null, 1), at = 500),
                ),
                now,
            )
        assertEquals(listOf("bufo bufo", "Morchella esculenta"), summary.found.map { it.taxon })
        assertEquals("Common toad", summary.found[0].common, "an older find names it")
        assertEquals(2, summary.found[0].finds)
    }

    @Test
    fun nothingIsEmpty() {
        val summary = summarize(emptyList(), now)
        assertTrue(summary.isEmpty)
        assertNull(summary.paid)
    }
}
