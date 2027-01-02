package to.pubky.maps.typed

import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.ViewTag
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.HazardKind
import to.pubky.maps.write.OwnPostTag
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

    @Test
    fun conditionConfirmationsMergeNexusFollowsAndOwnPuttingFollowsFirst() {
        val cond = post(OTHER, "0034GTJ9NFM00", TypedContent.Condition("amenity=drinking_water", ConditionIs.Dry, null, 20_000), at = 5_000)
        val stranger = "aaaaaaaaaabbbbbbbbbbccccccccccddddddddddeeeeeeeeeeff"
        val summary =
            summarize(
                posts = listOf(cond),
                now = now,
                confirmationsByPost =
                    mapOf(
                        cond.uri to
                            listOf(
                                ViewTag("still-there", listOf(stranger, FRIEND), count = 4, tagUri = null),
                                ViewTag("gone", listOf(stranger), count = 1, tagUri = null),
                            ),
                    ),
                ownPostTags = listOf(OwnPostTag(cond.uri, "still-there", pending = true)),
                ownKnown = true,
                follows = setOf(FRIEND),
                viewer = ME,
            )
        val line = summary.conditions.single()
        assertEquals(cond.uri, line.postUri)
        assertEquals(5, line.confirmations.stillThereCount, "viewer added optimistically on top of Nexus count")
        assertTrue(line.confirmations.mineStillThere)
        assertTrue(line.confirmations.pending)
        assertEquals(listOf(ME, FRIEND, stranger), line.confirmations.stillThereTaggers, "viewer then followed then strangers")
        assertEquals(1, line.confirmations.goneCount)
        assertFalse(line.confirmations.mineGone)

        val people =
            mapOf(
                FRIEND to PlacePerson(FRIEND, "Anna", avatarUrl = null, followed = true),
                stranger to PlacePerson(stranger, "Bob", avatarUrl = null, followed = false),
            )
        assertEquals(
            "Still there: You, Anna (you follow) and 3 others",
            formatConfirmationsPeopleLine(
                "Still there",
                line.confirmations.stillThereCount,
                line.confirmations.stillThereTaggers,
                line.confirmations.mineStillThere,
                people,
                setOf(FRIEND),
                ME,
            ) { id, p -> p?.name ?: id },
        )
    }

    @Test
    fun conditionConfirmationsRemoveViewerWhenUnconfirmedLocallyBeforeNexusCatchesUp() {
        val cond = post(OTHER, "0034GTJ9NFM00", TypedContent.Condition("amenity=bench", ConditionIs.Broken, null, 20_000), at = 5_000)
        val summary =
            summarize(
                posts = listOf(cond),
                now = now,
                confirmationsByPost =
                    mapOf(
                        cond.uri to
                            listOf(
                                ViewTag("still-there", listOf(ME, FRIEND), count = 2, tagUri = "pubky://$ME/pub/social/v1/tags/x.json"),
                            ),
                    ),
                ownPostTags = emptyList(),
                ownKnown = true,
                follows = setOf(FRIEND),
                viewer = ME,
            )
        val conf = summary.conditions.single().confirmations
        assertFalse(conf.mineStillThere)
        assertEquals(1, conf.stillThereCount)
        assertEquals(listOf(FRIEND), conf.stillThereTaggers)
    }

    @Test
    fun viewerInFollowedTaggersWithoutNexusDoesNotDoubleCount() {
        val cond = post(OTHER, "0034GTJ9NFM00", TypedContent.Condition("amenity=bench", ConditionIs.Broken, null, 20_000), at = 5_000)
        val summary =
            summarize(
                posts = listOf(cond),
                now = now,
                followedByPost = mapOf(cond.uri to listOf(ViewTag("still-there", listOf(ME), count = 1, tagUri = null))),
                ownPostTags = listOf(OwnPostTag(cond.uri, "still-there", pending = false)),
                ownKnown = true,
                follows = setOf(ME),
                viewer = ME,
            )
        val conf = summary.conditions.single().confirmations
        assertEquals(1, conf.stillThereCount)
        assertEquals(listOf(ME), conf.stillThereTaggers)
    }

    @Test
    fun removedPostTagsUnhighlightNexusConfirmationEvenBeforeAccountKnown() {
        val cond = post(OTHER, "0034GTJ9NFM00", TypedContent.Condition("amenity=bench", ConditionIs.Broken, null, 20_000), at = 5_000)
        val summary =
            summarize(
                posts = listOf(cond),
                now = now,
                confirmationsByPost =
                    mapOf(
                        cond.uri to
                            listOf(
                                ViewTag("still-there", listOf(ME, FRIEND), count = 2, tagUri = "pubky://$ME/pub/social/v1/tags/x.json"),
                            ),
                    ),
                ownPostTags = null,
                ownKnown = false,
                removedPostTags = setOf(cond.uri to "still-there"),
                follows = setOf(FRIEND),
                viewer = ME,
            )
        val conf = summary.conditions.single().confirmations
        assertFalse(conf.mineStillThere)
        assertEquals(1, conf.stillThereCount)
        assertEquals(listOf(FRIEND), conf.stillThereTaggers)
    }

    @Test
    fun activeHazardsKeepAllNonExpiredAndRespectSeparateLocalRules() {
        val posts =
            listOf(
                post(ME, "1", TypedContent.Hazard(HazardKind.Obstacle, 120, "Tree", expiresAt = 20_000), at = 5_000),
                post(FRIEND, "2", TypedContent.Hazard(HazardKind.Obstacle, null, "Second report", expiresAt = 25_000), at = 6_000),
                post(FRIEND, "3", TypedContent.Hazard(HazardKind.Ice, null, null, expiresAt = 9_000), at = 4_000),
                post(FRIEND, "4", TypedContent.Hazard(HazardKind.SpeedCamera, 90, null, expiresAt = 20_000), at = 7_000),
                post(OTHER, "5", TypedContent.Hazard(HazardKind.Police, null, null, expiresAt = 20_000), at = 8_000),
            )
        val none = summarize(posts, now, allowSpeedCameraHazards = false, allowPoliceHazards = false)
        assertEquals(listOf("6000", "5000"), none.hazards.map { it.at.toString() })

        val camOnly = summarize(posts, now, allowSpeedCameraHazards = true, allowPoliceHazards = false)
        assertEquals(listOf(HazardKind.SpeedCamera, HazardKind.Obstacle, HazardKind.Obstacle), camOnly.hazards.map { it.type })

        val policeOnly = summarize(posts, now, allowSpeedCameraHazards = false, allowPoliceHazards = true)
        assertEquals(listOf(HazardKind.Police, HazardKind.Obstacle, HazardKind.Obstacle), policeOnly.hazards.map { it.type })

        // The switches govern other people's reports: the viewer's own speed camera stays with both off.
        val own = posts + post(ME, "6", TypedContent.Hazard(HazardKind.SpeedCamera, null, null, expiresAt = 20_000), at = 9_000)
        assertEquals(
            listOf(HazardKind.SpeedCamera, HazardKind.Obstacle, HazardKind.Obstacle),
            summarize(own, now, viewer = ME, allowSpeedCameraHazards = false, allowPoliceHazards = false).hazards.map { it.type },
        )
    }
}
