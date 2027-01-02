package to.pubky.maps.typed

import to.pubky.maps.config.LookUpSite
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.exactLookUpUrl
import to.pubky.maps.place.placeQuickLinks
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.HazardKind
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
        about: String = "amenity=drinking_water",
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
                    about = "amenity=toilets",
                ).copy(point = GeoPoint(47.1, 8.5)),
                condition(FRIEND, "5", ConditionIs.Dirty, "https://www.openstreetmap.org/node/2", at = 7),
            )
        val dots = conditionDots(posts, now, points = mapOf(NODE to GeoPoint(47.0, 8.0))) { it }

        assertEquals(
            listOf(
                ConditionDot(NODE, GeoPoint(47.0, 8.0), "amenity=drinking_water", ConditionIs.Ok),
                ConditionDot(pin, GeoPoint(47.1, 8.5), "amenity=drinking_water", ConditionIs.Broken),
            ),
            dots,
            "the newest per place and subject; an expired one and a place with no known point get none",
        )
    }

    @Test
    fun aPlacesTypedPostsComeFromEverySourceOnceAndNexusOnlyForItsLinks() {
        val mine = post(ME, "M", TypedContent.Rating(5, null), at = 50)
        val friends = post(FRIEND, "F", TypedContent.Rating(9, null), at = 40)
        val nexusOnly = post(OTHER, "N", TypedContent.Paid(false, listOf(PaidHow.Onchain), at = 30), at = 30)
        val sent = OwnTypedPost(NODE, TypedDraft.Paid(true, listOf(PaidHow.Lightning)), 60, uri = "pubky://$ME/pub/maps/v1/posts/S")
        val waiting = OwnTypedPost(NODE, TypedDraft.Paid(true, listOf(PaidHow.Lightning)), 70, uri = null)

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

        assertEquals(3.5, ui.summary.rating?.average, "each person's newest half-star rating once (2.5 + 4.5) / 2")
        assertTrue(ui.summary.paid!!.accepted)
        assertEquals(listOf(PaidHow.Lightning), ui.summary.paid.methods)
        assertEquals(7, ui.summary.paid.count)
        assertEquals(listOf(sent.uri, mine.uri), ui.mine.map { it.uri }, "the user's own, newest first; the waiting one is not sent yet")
        assertFalse(ui.loading)

        val otherPlace =
            typedPlaceUi(setOf("https://www.openstreetmap.org/node/2"), {
                it
            }, emptyList(), emptyList(), emptySet(), NexusTypedState(setOf(NODE), posts = listOf(nexusOnly)), ME, now) {}
        assertTrue(otherPlace.summary.isEmpty, "Nexus' answer for another place is not shown")
    }

    @Test
    fun twoFindsSharingAWikidataEmbedMergeIntoOneSpeciesRow() {
        val q = "https://www.wikidata.org/wiki/Q188749"
        val first = post(FRIEND, "F1", TypedContent.Found("Cantharellus cibarius", "Chanterelle", 4, embed = q), at = 10).copy(embed = q)
        val second = post(ME, "F2", TypedContent.Found("Cantharellus cibarius", "Pfifferling", 2, embed = q), at = 20).copy(embed = q)
        val summary = summarize(listOf(first, second), now)
        val row = summary.found.single()
        assertEquals(2, row.finds)
        assertEquals(q, row.embed)
        assertEquals("Pfifferling", row.vernacularName)
    }

    @Test
    fun aDeletedPostIsShownByNoSource() {
        val mine = post(ME, "M", TypedContent.Rating(4, null))
        val ui =
            typedPlaceUi(setOf(NODE), {
                it
            }, listOf(mine), emptyList(), setOf(mine.uri), NexusTypedState(setOf(NODE), posts = listOf(mine)), ME, now) {}
        assertTrue(ui.summary.isEmpty)
        assertTrue(ui.mine.isEmpty())
    }

    @Test
    fun summarizeDropsInvalidFactLinksAndOmitsEmptyFactsLine() {
        val invalidOnly = post(FRIEND, "F1", TypedContent.Facts(mapOf("website" to "javascript:alert(1)"), null))
        val summary = summarize(listOf(invalidOnly), now)
        assertTrue(summary.isEmpty)

        val mixed =
            post(
                FRIEND,
                "F2",
                TypedContent.Facts(mapOf("website" to "javascript:alert(1)", "website:menu" to "https://cafe.example/menu"), null),
            )
        val mixedSummary = summarize(listOf(mixed), now)
        assertEquals(mapOf("website:menu" to "https://cafe.example/menu"), mixedSummary.facts?.tags)
    }

    @Test
    fun strangerFactLinksStayOutOfQuickLinksAndLookUpWhileOwnLinksFillThem() {
        val strangerBooking = "https://www.booking.com/hotel/ch/stranger.html"
        val ownBooking = "https://www.booking.com/hotel/ch/limmat.html"
        val hotel =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = NODE,
                        name = "Hotel Limmat",
                        point = GeoPoint(47.37, 8.54),
                        osm = OsmId(OsmType.Node, 1),
                        source = PlaceSource.Pinakes,
                        category = "Hotel",
                    ),
                loading = emptySet(),
            )
        val strangerOnly =
            typedPlaceUi(
                links = setOf(NODE),
                normalize = { it },
                index = listOf(post(FRIEND, "F1", TypedContent.Facts(mapOf("website:booking" to strangerBooking), null), at = 20)),
                own = emptyList(),
                deleted = emptySet(),
                nexus = null,
                viewer = ME,
                now = now,
                onDelete = {},
            )
        assertEquals(emptyMap<String, String>(), strangerOnly.summary.facts?.ownTags)
        assertEquals(
            listOf(FactLinkLine("website:booking", strangerBooking, FRIEND)),
            strangerOnly.summary.facts?.links,
        )
        assertEquals(emptyList(), placeQuickLinks(osm = null, typedFacts = strangerOnly.summary.facts?.ownTags))
        assertEquals(null, exactLookUpUrl(LookUpSite.BookingCom, hotel, strangerOnly.summary.facts?.ownTags))

        val withOwnEvenOlderThanStranger =
            typedPlaceUi(
                links = setOf(NODE),
                normalize = { it },
                index =
                    listOf(
                        post(FRIEND, "F1", TypedContent.Facts(mapOf("website:booking" to strangerBooking), null), at = 30),
                        post(ME, "M1", TypedContent.Facts(mapOf("website:booking" to ownBooking), null), at = 10),
                    ),
                own = emptyList(),
                deleted = emptySet(),
                nexus = null,
                viewer = ME,
                now = now,
                onDelete = {},
            )
        assertEquals(mapOf("website:booking" to ownBooking), withOwnEvenOlderThanStranger.summary.facts?.ownTags)
        assertEquals(
            listOf("Book" to ownBooking),
            placeQuickLinks(osm = null, typedFacts = withOwnEvenOlderThanStranger.summary.facts?.ownTags).map { it.label to it.url },
        )
        assertEquals(
            ownBooking,
            exactLookUpUrl(LookUpSite.BookingCom, hotel, withOwnEvenOlderThanStranger.summary.facts?.ownTags),
        )
    }

    @Test
    fun aSecondLinkKeepsTheFirstOneAndANewValueReplacesTheOld() {
        val menu = "https://cafe.example/menu"
        val booking = "https://cafe.example/book"
        val summary =
            summarize(
                listOf(
                    post(ME, "M1", TypedContent.Facts(mapOf("website:menu" to "https://cafe.example/old"), null), at = 10),
                    post(ME, "M2", TypedContent.Facts(mapOf("website:menu" to menu), null), at = 20),
                    post(ME, "M3", TypedContent.Facts(mapOf("website:booking" to booking), null), at = 30),
                ),
                now,
                viewer = ME,
            )
        assertEquals(mapOf("website:booking" to booking, "website:menu" to menu), summary.facts?.ownTags)
        assertEquals(
            listOf(FactLinkLine("website:booking", booking, ME), FactLinkLine("website:menu", menu, ME)),
            summary.facts?.links,
        )
    }

    @Test
    fun hazardDotsShowActiveHazardsAndRespectSeparateLocalRules() {
        val pin1 = "geo:47.1,8.5"
        val pin2 = "geo:47.2,8.6"
        val pin3 = "geo:47.3,8.7"
        val posts =
            listOf(
                post(ME, "1", TypedContent.Hazard(HazardKind.Obstacle, 120, "Tree", expiresAt = now + 10_000), pin1, at = 10)
                    .copy(point = GeoPoint(47.1, 8.5)),
                post(FRIEND, "2", TypedContent.Hazard(HazardKind.Ice, null, null, expiresAt = now - 1), pin2, at = 20)
                    .copy(point = GeoPoint(47.2, 8.6)),
                post(FRIEND, "3", TypedContent.Hazard(HazardKind.SpeedCamera, null, null, expiresAt = now + 10_000), pin2, at = 30)
                    .copy(point = GeoPoint(47.2, 8.6)),
                post(OTHER, "4", TypedContent.Hazard(HazardKind.Police, null, null, expiresAt = now + 10_000), pin3, at = 40)
                    .copy(point = GeoPoint(47.3, 8.7)),
            )
        assertEquals(
            listOf(HazardDot(pin1, GeoPoint(47.1, 8.5), HazardKind.Obstacle)),
            hazardDots(posts, now, points = emptyMap(), allowSpeedCameras = false, allowPolice = false) { it },
        )
        assertEquals(
            listOf(HazardKind.SpeedCamera, HazardKind.Obstacle),
            hazardDots(posts, now, points = emptyMap(), allowSpeedCameras = true, allowPolice = false) { it }.map { it.type },
        )
        assertEquals(
            listOf(HazardKind.Police, HazardKind.Obstacle),
            hazardDots(posts, now, points = emptyMap(), allowSpeedCameras = false, allowPolice = true) { it }.map { it.type },
        )
        // Seen by OTHER with both switches off: their own police report stays on the map, FRIEND's speed camera does not.
        assertEquals(
            listOf(HazardKind.Police, HazardKind.Obstacle),
            hazardDots(posts, now, points = emptyMap(), allowSpeedCameras = false, allowPolice = false, viewer = OTHER) { it }
                .map { it.type },
        )
    }
}
