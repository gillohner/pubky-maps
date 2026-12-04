package to.pubky.maps.typed

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.write.ConditionAbout
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.OwnTypedPost
import to.pubky.maps.write.PaidHow
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.write.TypedKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TypedPlaceTest {
    private val now = 100_000L

    private fun condition(
        author: String,
        id: String,
        state: ConditionIs,
        parent: String,
        at: Long,
        expiresAt: Long = now + 1,
        about: ConditionAbout = ConditionAbout.Water,
    ) = post(author, id, TypedContent.Condition(about, state, null, expiresAt), parent, at)

    @Test
    fun theMapShowsTheNewestCurrentConditionWhereItsPlaceIsKnown() {
        val pin = "geo:47.1,8.5"
        val posts =
            listOf(
                condition(ME, "1", ConditionIs.Dry, NODE, at = 10).copy(point = null),
                condition(FRIEND, "2", ConditionIs.Ok, NODE, at = 20),
                condition(FRIEND, "3", ConditionIs.Broken, pin, at = 5).copy(point = GeoPoint(47.1, 8.5)),
                condition(
                    FRIEND,
                    "4",
                    ConditionIs.Closed,
                    pin,
                    at = 6,
                    expiresAt = now - 1,
                    about = ConditionAbout.Toilet,
                ).copy(point = GeoPoint(47.1, 8.5)),
                condition(FRIEND, "5", ConditionIs.Dirty, "https://www.openstreetmap.org/node/2", at = 7),
            )
        val dots = conditionDots(posts, now, points = mapOf(NODE to GeoPoint(47.0, 8.0))) { it }

        assertEquals(
            listOf(
                ConditionDot(NODE, GeoPoint(47.0, 8.0), ConditionAbout.Water, ConditionIs.Ok),
                ConditionDot(pin, GeoPoint(47.1, 8.5), ConditionAbout.Water, ConditionIs.Broken),
            ),
            dots,
            "the newest per place and subject; an expired one and a place with no known point get none",
        )
    }

    @Test
    fun aPlacesTypedPostsComeFromEverySourceOnceAndNexusOnlyForItsLinks() {
        val mine = post(ME, "M", TypedContent.Review(2, null), at = 50)
        val friends = post(FRIEND, "F", TypedContent.Review(4, null), at = 40)
        val nexusOnly = post(OTHER, "N", TypedContent.Paid(PaidHow.Both, 30), at = 30)
        val sent = OwnTypedPost(NODE, TypedDraft.Paid(PaidHow.Lightning), 60, uri = "pubky://$ME/pub/maps/v1/posts/S")
        val waiting = OwnTypedPost(NODE, TypedDraft.Paid(PaidHow.Lightning), 70, uri = null)

        val ui =
            typedPlaceUi(
                links = setOf(NODE),
                normalize = { it },
                index = listOf(mine, friends, post(FRIEND, "elsewhere", parent = "geo:1,1")),
                own = listOf(sent, waiting),
                deleted = emptySet(),
                nexus =
                    NexusTypedState(
                        setOf(NODE),
                        posts = listOf(nexusOnly, friends),
                        counts = mapOf(TypedKind.Paid to 7),
                        loading = false,
                    ),
                viewer = ME,
                now = now,
                onDelete = {},
            )

        assertEquals(3.0, ui.summary.rating!!.average, "each person's newest rating once")
        assertEquals(PaidHow.Lightning, ui.summary.paid!!.how, "the sent one is the newest payment")
        assertEquals(7, ui.summary.paid!!.count)
        assertEquals(listOf(sent.uri, mine.uri), ui.mine.map { it.uri }, "the user's own, newest first; the waiting one is not sent yet")
        assertFalse(ui.loading)

        val otherPlace =
            typedPlaceUi(setOf("https://www.openstreetmap.org/node/2"), {
                it
            }, emptyList(), emptyList(), emptySet(), NexusTypedState(setOf(NODE), posts = listOf(nexusOnly)), ME, now) {}
        assertTrue(otherPlace.summary.isEmpty, "Nexus' answer for another place is not shown")
    }

    @Test
    fun aDeletedPostIsShownByNoSource() {
        val mine = post(ME, "M", TypedContent.Review(2, null))
        val ui =
            typedPlaceUi(setOf(NODE), {
                it
            }, listOf(mine), emptyList(), setOf(mine.uri), NexusTypedState(setOf(NODE), posts = listOf(mine)), ME, now) {}
        assertTrue(ui.summary.isEmpty)
        assertTrue(ui.mine.isEmpty())
    }
}
