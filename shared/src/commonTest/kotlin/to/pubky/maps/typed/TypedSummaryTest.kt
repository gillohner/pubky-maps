package to.pubky.maps.typed

import to.pubky.maps.write.ConditionIs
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
                    post(ME, "1", TypedContent.Condition("amenity=drinking_water", ConditionIs.Dry, null, expiresAt = 20_000), at = 5_000),
                    post(
                        FRIEND,
                        "2",
                        TypedContent.Condition("amenity=drinking_water", ConditionIs.Ok, null, expiresAt = 30_000),
                        at = 4_000,
                    ),
                    post(
                        FRIEND,
                        "3",
                        TypedContent.Condition("amenity=toilets", ConditionIs.Closed, "Locked", expiresAt = 9_000),
                        at = 8_000,
                    ),
                ),
                now,
            )

        assertEquals(listOf("amenity=drinking_water", "amenity=toilets"), summary.conditions.map { it.about })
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
                    post(ME, "1", TypedContent.Paid(accepted = true, methods = listOf(PaidHow.Lightning), at = 2_000)),
                    post(
                        FRIEND,
                        "2",
                        TypedContent.Paid(accepted = false, methods = listOf(PaidHow.Onchain, PaidHow.LightningContactless), at = 7_000),
                    ),
                ),
                now,
                counts = mapOf(TypedKind.Paid to 9),
            )
        val paid = summary.paid!!
        assertFalse(paid.accepted)
        assertEquals(listOf(PaidHow.Onchain, PaidHow.LightningContactless), paid.methods)
        assertEquals(7_000, paid.at)
        assertEquals(9, paid.count, "Nexus knows of more than were read")
    }

    @Test
    fun eachPersonsNewestHalfStarRatingCountsOnce() {
        val summary =
            summarize(
                listOf(
                    post(ME, "1", TypedContent.Rating(2, null), at = 1_000),
                    post(ME, "2", TypedContent.Rating(9, null), at = 2_000),
                    post(FRIEND, "3", TypedContent.Rating(8, "Nice"), at = 3_000),
                ),
                now,
            )
        assertEquals(4.25, summary.rating?.average)
        assertEquals(2, summary.rating?.count)
    }

    @Test
    fun factsTakeTheNewestPerPersonAndMergeKeysWithNewestPerKey() {
        val summary =
            summarize(
                listOf(
                    post(ME, "1", TypedContent.Facts(mapOf("wheelchair" to "no"), "Old note"), at = 1_000),
                    post(ME, "2", TypedContent.Facts(mapOf("wheelchair" to "yes", "toilets" to "yes"), "Clean"), at = 2_000),
                    post(FRIEND, "3", TypedContent.Facts(mapOf("wheelchair" to "limited"), "Step at back"), at = 3_000),
                ),
                now,
            )
        val facts = summary.facts!!
        assertEquals("limited", facts.tags["wheelchair"])
        assertEquals("yes", facts.tags["toilets"])
        assertEquals(listOf("Step at back", "Clean"), facts.notes)
    }

    @Test
    fun speciesGroupByEmbedThenScientificNameAndCountFinds() {
        val qid = "https://www.wikidata.org/wiki/Q14056"
        val summary =
            summarize(
                listOf(
                    post(ME, "1", TypedContent.Found("Bufo bufo", "Common toad", count = 3), embed = qid, at = 1_000),
                    post(FRIEND, "2", TypedContent.Found("Epidalea", null, count = null), embed = qid, at = 2_000),
                    post(FRIEND, "3", TypedContent.Found("Morchella esculenta", null, count = 1), at = 500),
                ),
                now,
            )
        assertEquals(listOf("Epidalea", "Morchella esculenta"), summary.found.map { it.scientificName })
        assertEquals("Common toad", summary.found[0].vernacularName, "an older find names it")
        assertEquals(qid, summary.found[0].embed)
        assertEquals(2, summary.found[0].finds)
    }

    @Test
    fun nothingIsEmpty() {
        val summary = summarize(emptyList(), now)
        assertTrue(summary.isEmpty)
        assertNull(summary.paid)
    }
}
