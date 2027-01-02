package to.pubky.maps.write

import kotlinx.datetime.LocalDate
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SleptHereTest {
    private val today = LocalDate(2026, 12, 31)
    private val viewer = "8pinxsr5ctu1ou5ruzomw4fiz4fe1jybsr6o9dnb8jxcc7bpc3wo"
    private val followedUser = "w36y3s9xx5s37y6xn3hkam6pz66wui8cwek6swg3x13c6bc1nu8y"
    private val stranger = "p5onm3q78y8btyjt9ntjcpcj1fq395q8gjuf94k35dz15yxiuy7y"

    private fun pageWith(
        category: String? = null,
        cardCategory: String? = null,
        cardType: String? = null,
        facts: Map<String, String> = emptyMap(),
        posts: List<PlacePost> = emptyList(),
    ): PlacePageState =
        PlacePageState(
            place =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/1",
                    name = "Test Spot",
                    point = GeoPoint(47.0, 8.3),
                    osm = OsmId(OsmType.Node, 1),
                    source = PlaceSource.Map,
                    category = category,
                    facts = facts,
                ),
            card =
                if (cardCategory != null || cardType != null) {
                    PlaceCardInfo(
                        id = "c1",
                        uri = "https://www.openstreetmap.org/node/1",
                        name = "Test Spot",
                        type = cardType,
                        category = cardCategory,
                        address = null,
                        lat = 47.0,
                        lon = 8.3,
                        description = null,
                        image = null,
                        credits = emptyList(),
                        attribution = null,
                        alsoOn = emptyList(),
                        refs = emptyList(),
                        collections = 0,
                        facts = emptyMap(),
                    )
                } else {
                    null
                },
            posts = posts,
            loading = emptySet(),
        )

    @Test
    fun isOvernightStayPlaceMatchesSitesAndCarParksOnly() {
        assertTrue(pageWith(facts = mapOf("tourism" to "caravan_site")).isOvernightStayPlace())
        assertTrue(pageWith(facts = mapOf("tourism" to "camp_site")).isOvernightStayPlace())
        assertTrue(pageWith(facts = mapOf("amenity" to "parking")).isOvernightStayPlace())
        assertTrue(pageWith(cardCategory = "amenity/parking").isOvernightStayPlace())
        assertTrue(pageWith(cardType = "RVPark").isOvernightStayPlace())
        assertTrue(pageWith(category = "Car park").isOvernightStayPlace())
        // A stranger's stay post does not turn a café into an overnight place.
        assertFalse(
            pageWith(
                facts = mapOf("amenity" to "cafe"),
                category = "Café",
                posts = listOf(PlacePost("pubky://a/pub/social/v1/posts/1", stranger, "note", "Slept here · 2026-12-30", 1L, emptyList())),
            ).isOvernightStayPlace(),
        )
        assertFalse(pageWith(facts = mapOf("amenity" to "cafe"), category = "Café", cardCategory = "amenity/cafe").isOvernightStayPlace())
        assertFalse(pageWith(facts = mapOf("amenity" to "fuel"), category = "Petrol station").isOvernightStayPlace())
    }

    @Test
    fun aPointOfItsOwnIsAStayPlace() {
        // A dropped pin or typed coordinates: a spot to sleep that no map has, such as a quiet lay-by.
        val pin =
            pageWith().let {
                it.copy(
                    place = it.place.copy(uri = "geo:51.50735,-0.12776", osm = null, source = PlaceSource.Coordinates),
                )
            }
        assertTrue(pin.isOvernightStayPlace())
        // Its posts keep relative times: only a site, or a page with a stay, dates every post.
        assertFalse(pin.isOvernightSite())
        // A geo: link from another app is a point someone put on Pubky ([aBarePointSomeonePutOnPubkyIsAStayPlaceSoStaysGatherOnIt]).
        assertFalse(pin.copy(place = pin.place.copy(source = PlaceSource.LinkText)).isOvernightSite())
    }

    @Test
    fun aBarePointSomeonePutOnPubkyIsAStayPlaceSoStaysGatherOnIt() {
        // Someone's stay spot from the map's Pubky places, a Post or a link: a second stay goes on the same link.
        fun spot(
            uri: String,
            source: PlaceSource = PlaceSource.Pinakes,
        ) = pageWith().let { it.copy(place = it.place.copy(uri = uri, osm = null, source = source)) }
        assertTrue(spot("geo:47.066,8.407").isOvernightStayPlace())
        assertTrue(spot("geo:-1.292,36.822").isOvernightStayPlace())
        assertTrue(spot("geo:35.681,139.767").isOvernightStayPlace())
        assertTrue(spot("GEO:-33.868,151.207").isOvernightStayPlace())
        // A position another app shared, which Pinakes does not know, is not on Pubky: it could be
        // where the user stands, and a stay on it would go out to the metre with no Spot choice.
        assertFalse(spot("geo:47.0661234,8.4074567", PlaceSource.LinkText).isOvernightStayPlace())
        assertFalse(spot("geo:35.681,139.767", PlaceSource.Map).isOvernightStayPlace())
        // Its posts keep relative times until a stay is among them.
        assertFalse(spot("geo:47.066,8.407").isOvernightSite())
        // Another app's link to a café names it: no stay row for all there.
        assertFalse(spot("geo:51.5074,-0.1278?q=Caf%C3%A9%20Nero").isOvernightStayPlace())
        assertFalse(spot("geo:0,0?q=Tokyo%20Tower").isOvernightStayPlace())
        // A geo: search without a point, or no point at all.
        assertFalse(spot("geo:,").isOvernightStayPlace())
        assertFalse(spot("geo:95.0,8.4").isOvernightStayPlace())
        assertFalse(spot("https://www.openstreetmap.org/node/1").isOvernightStayPlace())
    }

    @Test
    fun roundedSpotUriRoundsToThreeDecimalsOnEveryContinent() {
        assertEquals("geo:51.507,-0.128", roundedSpotUri(GeoPoint(51.50735, -0.12776)))
        assertEquals("geo:-33.868,151.207", roundedSpotUri(GeoPoint(-33.86785, 151.20732)))
        assertEquals("geo:35.681,139.767", roundedSpotUri(GeoPoint(35.68123, 139.76712)))
        assertEquals("geo:-23.55,-46.633", roundedSpotUri(GeoPoint(-23.55031, -46.63331)))
        assertEquals("geo:0,0", roundedSpotUri(GeoPoint(-0.0004, 0.0004)))
        // One line, one link: east and west of the antimeridian round to the same point.
        assertEquals("geo:-16.5,-180", roundedSpotUri(GeoPoint(-16.5, 179.9997)))
        assertEquals("geo:-16.5,-180", roundedSpotUri(GeoPoint(-16.5, -179.9997)))
    }

    @Test
    fun formatAndParseRoundTripsStayFieldsAndNotes() {
        val formatted =
            formatSleptHerePost(
                nightDate = LocalDate(2026, 12, 30),
                rating = 9,
                quiet = SleptQuiet.Quiet,
                level = SleptLevel.Level,
                legalSigns = SleptLegalSigns.Allowed,
                note = "Calm spot near the lake.\nWater tap was open.",
            )
        assertEquals(
            "Slept here · 2026-12-30\n★ 4.5 · Quiet · Level · Overnight allowed\n\nCalm spot near the lake.\nWater tap was open.",
            formatted,
        )
        val parsed = parseSleptHerePost(formatted)
        assertEquals(
            SleptHerePost(
                nightDate = LocalDate(2026, 12, 30),
                rating = 9,
                quiet = SleptQuiet.Quiet,
                level = SleptLevel.Level,
                legalSigns = SleptLegalSigns.Allowed,
                note = "Calm spot near the lake.\nWater tap was open.",
            ),
            parsed,
        )
    }

    @Test
    fun parseSleptHereHandlesNightOnlyWholeStarsAndPlainNotes() {
        val nightOnly = formatSleptHerePost(nightDate = LocalDate(2026, 12, 29))
        assertEquals("Slept here · 2026-12-29", nightOnly)
        assertEquals(SleptHerePost(nightDate = LocalDate(2026, 12, 29)), parseSleptHerePost(nightOnly))

        val noteOnly = formatSleptHerePost(nightDate = LocalDate(2026, 12, 28), note = "Free water at entrance.")
        assertEquals("Slept here · 2026-12-28\n\nFree water at entrance.", noteOnly)
        assertEquals(
            SleptHerePost(
                nightDate = LocalDate(2026, 12, 28),
                note = "Free water at entrance.",
            ),
            parseSleptHerePost(noteOnly),
        )

        val wholeStarText = formatSleptHerePost(nightDate = LocalDate(2026, 12, 27), rating = 8, legalSigns = SleptLegalSigns.NoOvernight)
        assertEquals(
            SleptHerePost(
                nightDate = LocalDate(2026, 12, 27),
                rating = 8,
                legalSigns = SleptLegalSigns.NoOvernight,
            ),
            parseSleptHerePost(wholeStarText),
        )

        assertNull(parseSleptHerePost("Nice car park"))
        assertNull(parseSleptHerePost("Slept here · not-a-date"))
    }

    @Test
    fun parseSleptHereAcceptsOnlyWhatTheAppWritesAndLeavesTheRestAnOrdinaryPost() {
        // Each of these is shown as an ordinary post with its full text: nothing rounded or dropped.
        val notStays =
            listOf(
                "Slept here · 2026-12-30\n★ 4.25 · Quiet",
                "Slept here · 2026-12-30\n★ 9",
                "Slept here · 2026-12-30\n★ 0",
                "Slept here · 2026-12-30\n★ 4.0",
                "Slept here · 2026-12-30\nQuiet · Sunny",
                "Slept here · 2026-12-30\nquiet",
                "Slept here · 2026-12-30\nLevel · Quiet",
                "Slept here · 2026-12-30\nQuiet · Quiet",
                "Slept here · 2026-12-30\nFree water at entrance.",
                "Slept here · 2026-12-30\r\n★ 4",
                " Slept here · 2026-12-30",
                "Slept here · 2026-12-30 ",
                "Slept here ·  2026-12-30",
                "Slept here · 2026-12-30\n★ 4\nNo blank line before the note",
                "Slept here · 2026-12-30\n\n Note with a leading space",
            )
        for (text in notStays) assertNull(parseSleptHerePost(text), text)

        assertEquals(
            SleptHerePost(
                nightDate = LocalDate(2026, 12, 30),
                rating = 1,
                legalSigns = SleptLegalSigns.NoneSeen,
                note = "Line one\n\nLine two",
            ),
            parseSleptHerePost("Slept here · 2026-12-30\n★ 0.5 · No signs seen\n\nLine one\n\nLine two"),
        )
        assertEquals(
            SleptHerePost(nightDate = LocalDate(2026, 12, 30), rating = 10),
            parseSleptHerePost("Slept here · 2026-12-30\n★ 5"),
        )
    }

    @Test
    fun parseSleptNightDateAcceptsValidPastDatesAndRejectsFutureOrBadDates() {
        assertEquals(LocalDate(2026, 12, 30), defaultSleptNightDate(today))
        assertEquals(LocalDate(2026, 12, 25), parseSleptNightDate("2026-12-25", today))
        assertEquals(today, parseSleptNightDate("2026-12-31", today))
        assertNull(parseSleptNightDate("2027-01-01", today))
        assertNull(parseSleptNightDate("2019-12-31", today))
        assertNull(parseSleptNightDate("30-12-2026", today))
    }

    @Test
    fun sortPlacePostsOrdersFollowedAndOwnPostsBeforeNewerStrangers() {
        val strangerNew = PlacePost("u1", stranger, "note", "Slept here · 2026-12-30", indexedAt = 300L, images = emptyList())
        val followedOld = PlacePost("u2", followedUser, "note", "Slept here · 2026-12-20", indexedAt = 100L, images = emptyList())
        val ownMid = PlacePost("u3", viewer, "note", "Slept here · 2026-12-25", indexedAt = 200L, images = emptyList())
        val people =
            mapOf(
                viewer to PlacePerson(viewer, "Me", null, followed = false),
                followedUser to PlacePerson(followedUser, "Anna", null, followed = true),
                stranger to PlacePerson(stranger, "Bob", null, followed = false),
            )
        val sorted = sortPlacePosts(listOf(strangerNew, followedOld, ownMid), people, viewer)
        assertEquals(listOf("u3", "u2", "u1"), sorted.map { it.uri })
    }

    @Test
    fun composerStateSleptHereValidatesAndSubmitsFormattedText() {
        val state = PlaceComposerState(placeUri = "https://www.openstreetmap.org/node/1")
        state.openSleptHere()
        assertTrue(state.activeDraft().canPost(typedPosts = false, today = today))

        state.updateNightChoice(SleptNightChoice.Earlier)
        assertFalse(state.activeDraft().canPost(typedPosts = false, today = today))
        state.updateEarlierDate("2027-01-05")
        assertFalse(state.activeDraft().canPost(typedPosts = false, today = today))
        state.updateEarlierDate("2026-12-24")
        assertTrue(state.activeDraft().canPost(typedPosts = false, today = today))

        state.toggleQuiet(SleptQuiet.Quiet)
        state.toggleQuiet(SleptQuiet.Quiet)
        assertNull(state.activeDraft().quiet)
        state.toggleQuiet(SleptQuiet.Moderate)
        state.toggleLevel(SleptLevel.Sloped)
        state.toggleLegalSigns(SleptLegalSigns.NoneSeen)
        state.updateRating(7)
        state.updateText("Quiet after 22:00")

        var sentText: String? = null
        var sentRating: Int? = null
        state.submit(
            target = WriteTarget("https://www.openstreetmap.org/node/1", null),
            targetUri = "https://www.openstreetmap.org/node/1",
            typedPosts = true,
            today = today,
        ) { _, text, _, rating, onQueued ->
            sentText = text
            sentRating = rating
            onQueued(true)
        }
        assertEquals(
            "Slept here · 2026-12-24\n★ 3.5 · Moderate · Sloped · No signs seen\n\nQuiet after 22:00",
            sentText,
        )
        // The stars go out in the stay's text only, never as a second rating object.
        assertEquals(0, sentRating)
        assertEquals(ComposerMode.Post, state.activeDraft().mode)
        assertFalse(state.open)

        state.openSleptHere()
        state.updateRating(8)
        state.submit(
            target = WriteTarget("https://www.openstreetmap.org/node/1", null),
            targetUri = "https://www.openstreetmap.org/node/1",
            typedPosts = false,
            today = today,
        ) { _, text, _, rating, onQueued ->
            sentText = text
            sentRating = rating
            onQueued(true)
        }
        assertEquals("Slept here · 2026-12-30\n★ 4", sentText)
        assertEquals(0, sentRating)
    }

    @Test
    fun surroundingsRoundTripsAndTogglesInComposer() {
        val inNature =
            formatSleptHerePost(
                nightDate = LocalDate(2026, 12, 30),
                rating = 9,
                quiet = SleptQuiet.Quiet,
                level = SleptLevel.Level,
                surroundings = SleptSurroundings.InNature,
                legalSigns = SleptLegalSigns.NoneSeen,
            )
        assertEquals("Slept here · 2026-12-30\n★ 4.5 · Quiet · Level · In nature · No signs seen", inNature)
        assertEquals(
            SleptHerePost(
                nightDate = LocalDate(2026, 12, 30),
                rating = 9,
                quiet = SleptQuiet.Quiet,
                level = SleptLevel.Level,
                surroundings = SleptSurroundings.InNature,
                legalSigns = SleptLegalSigns.NoneSeen,
            ),
            parseSleptHerePost(inNature),
        )

        val town =
            formatSleptHerePost(
                nightDate = LocalDate(2026, 12, 29),
                surroundings = SleptSurroundings.TownOrRoad,
            )
        assertEquals("Slept here · 2026-12-29\nTown or road", town)
        assertEquals(
            SleptHerePost(nightDate = LocalDate(2026, 12, 29), surroundings = SleptSurroundings.TownOrRoad),
            parseSleptHerePost(town),
        )

        // Wrong token order or duplicate surroundings are left ordinary posts.
        assertNull(parseSleptHerePost("Slept here · 2026-12-30\nIn nature · Level"))
        assertNull(parseSleptHerePost("Slept here · 2026-12-30\nIn nature · Town or road"))

        val state = PlaceComposerState(placeUri = "geo:47.066,8.407")
        state.openSleptHere()
        state.toggleSurroundings(SleptSurroundings.InNature)
        assertEquals(SleptSurroundings.InNature, state.activeDraft().surroundings)
        state.toggleSurroundings(SleptSurroundings.InNature)
        assertNull(state.activeDraft().surroundings)
        state.toggleSurroundings(SleptSurroundings.TownOrRoad)
        var sent: String? = null
        state.submit(
            target = WriteTarget("geo:47.066,8.407", null),
            targetUri = "geo:47.066,8.407",
            typedPosts = false,
            today = today,
        ) { _, text, _, _, onQueued ->
            sent = text
            onQueued(true)
        }
        assertEquals("Slept here · 2026-12-30\nTown or road", sent)
    }
}
