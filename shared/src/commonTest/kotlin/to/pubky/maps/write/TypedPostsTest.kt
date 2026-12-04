package to.pubky.maps.write

import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TypedPostsTest {
    private val point = GeoPoint(47.376887, 8.541694)

    @Test
    fun aDraftCanBePostedOnlyWithWhatTheSpecRequires() {
        assertTrue(TypedDraft.Paid(PaidHow.Both).canPost())
        assertFalse(TypedDraft.Review(0, null).canPost(), "no stars yet")
        assertTrue(TypedDraft.Review(5, null).canPost())
        assertFalse(TypedDraft.Review(3, "x".repeat(1001)).canPost())
        assertFalse(TypedDraft.Access(null, null, "  ").canPost(), "an access post says something")
        assertTrue(TypedDraft.Access(null, false, null).canPost())
        assertFalse(TypedDraft.Condition(ConditionAbout.Bench, ConditionIs.Broken, "é".repeat(281)).canPost())
        assertTrue(TypedDraft.Condition(ConditionAbout.Bench, ConditionIs.Broken, "é".repeat(280)).canPost())
        assertFalse(TypedDraft.Found(" ", null, null, FoundWhere.Place).canPost(), "a find needs its scientific name")
        assertFalse(TypedDraft.Found("Bufo bufo", null, 0, FoundWhere.Place).canPost())
        assertFalse(TypedDraft.Found("Bufo bufo", null, 10_001, FoundWhere.Place).canPost())
        assertTrue(TypedDraft.Found("Bufo bufo", "Common toad", 10_000, FoundWhere.Place).canPost())
    }

    @Test
    fun aDraftIsSentTrimmedWithBlankTextsAsNone() {
        assertEquals(TypedDraft.Access(EntranceIs.Ramp, null, null), TypedDraft.Access(EntranceIs.Ramp, null, " 　").trimmed())
        assertEquals(
            TypedDraft.Found("Bufo bufo", null, 2, FoundWhere.Place),
            TypedDraft.Found("  Bufo bufo ", "  ", 2, FoundWhere.Place).trimmed(),
        )
    }

    @Test
    fun conditionsLastAsTheSpecSaysForTheirSubject() {
        assertEquals(
            listOf(7, 3, 14, 30, 14, 7),
            ConditionAbout.entries.map { conditionLifetimeDays(it) },
        )
    }

    @Test
    fun aFindOnAMappedPlaceIsAtThatPlaceByDefault() {
        val choices = FoundChoices.of("https://www.openstreetmap.org/way/5", point)
        assertEquals(listOf(FoundChoice.Place, FoundChoice.Coarse, FoundChoice.Exact), choices.offered)
        assertEquals(FoundChoice.Place, choices.default)
        assertEquals(FoundWhere.Place, choices.where(choices.default!!))
    }

    @Test
    fun aFindOnANodesPageIsRoundedTheNodeIsAPoint() {
        val choices = FoundChoices.of("https://www.openstreetmap.org/node/270803095", point)
        assertEquals(listOf(FoundChoice.Coarse, FoundChoice.Exact), choices.offered, "a node's link is its exact point")
        assertEquals(FoundChoice.Coarse, choices.default)
        assertTrue(FoundChoices.of("https://www.openstreetmap.org/node/1", null).offered.isEmpty())
        assertEquals(FoundChoice.Place, FoundChoices.of("https://www.openstreetmap.org/relation/1682248", null).default)
    }

    @Test
    fun aMapAppsLinkIsNeverTheFindsPlaceItMayNameAnExactPoint() {
        val google = "https://www.google.com/maps/@47.376912,8.541694,17z"
        val withPoint = FoundChoices.of(google, point)
        assertEquals(listOf(FoundChoice.Coarse, FoundChoice.Exact), withPoint.offered)
        assertEquals(FoundChoice.Coarse, withPoint.default)
        assertEquals(FoundChoice.Coarse, withPoint.chosen(FoundChoice.Place), "a choice not offered falls back to the default")
        val noPoint = FoundChoices.of(google, null)
        assertTrue(noPoint.offered.isEmpty())
        assertNull(TypedForm(kind = TypedKind.Found, taxon = "Bufo bufo").draft(noPoint), "nowhere to place it")
    }

    @Test
    fun aFindAtAPointIsRoundedToAboutOneKilometreUnlessTheUserPicksTheExactPoint() {
        val choices = FoundChoices.of("geo:47.37689,8.54169", null)
        assertEquals(listOf(FoundChoice.Coarse, FoundChoice.Exact), choices.offered, "never the bare point by itself")
        assertEquals(FoundChoice.Coarse, choices.default)
        val coarse = choices.where(FoundChoice.Coarse) as FoundWhere.Coarse
        assertEquals(47.37689, coarse.point.lat, 1e-9)
        assertEquals("About 1 km around it (47.38, 8.54)", foundChoiceText(FoundChoice.Coarse, choices.point))
        assertEquals(FoundWhere.Exact(choices.point!!), choices.where(FoundChoice.Exact))
    }

    @Test
    fun theFormKeepsEveryKindAndMakesTheChosenOnesDraft() {
        val choices = FoundChoices.of("geo:47.37689,8.54169", null)
        val form = TypedForm(kind = TypedKind.Found, taxon = "Morchella", count = "3", reviewText = "kept")
        assertEquals(TypedDraft.Found("Morchella", null, 3, choices.where(FoundChoice.Coarse)), form.draft(choices))
        assertEquals(TypedDraft.Review(0, "kept"), form.copy(kind = TypedKind.Review).draft(choices))
        assertNull(form.copy(count = "1e3").draft(choices), "a count that is no whole number")
        assertEquals(
            TypedDraft.Found("Morchella", null, 3, FoundWhere.Exact(choices.point!!)),
            form.copy(found = FoundChoice.Exact).draft(choices),
        )
    }

    @Test
    fun twoDecimalsRoundsAsTheCoreDoes() {
        assertEquals("47.38", twoDecimals(47.376887))
        assertEquals("8.50", twoDecimals(8.4999))
        assertEquals("-0.01", twoDecimals(-0.0051))
        assertEquals("0.00", twoDecimals(-0.0049))
        // Halves away from zero, as the core rounds the point it publishes.
        assertEquals("-8.55", twoDecimals(-8.545))
        assertEquals("47.01", twoDecimals(47.005))
    }

    @Test
    fun summariesSayWhatThePostSays() {
        assertEquals("Paid with Lightning and on-chain", TypedDraft.Paid(PaidHow.Both).summary())
        assertEquals(
            "Toilet: closed · Locked at night",
            TypedDraft.Condition(ConditionAbout.Toilet, ConditionIs.Closed, "Locked at night").summary(),
        )
        assertEquals("★★☆☆☆", TypedDraft.Review(2, null).summary())
        assertEquals("Step-free entrance · Accessible toilet", TypedDraft.Access(EntranceIs.StepFree, true, null).summary())
        assertEquals(
            "Chanterelle (Cantharellus cibarius) · 12",
            TypedDraft.Found("Cantharellus cibarius", "Chanterelle", 12, FoundWhere.Place).summary(),
        )
    }
}
