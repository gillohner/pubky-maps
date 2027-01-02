package to.pubky.maps.search

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.FakePlaceData
import to.pubky.maps.place.MangroveReview
import to.pubky.maps.place.MangroveSource
import to.pubky.maps.place.PlacePageController
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class OvernightExtrasTest {
    private val ulm = GeoPoint(48.401, 9.987)

    private fun spot(
        id: Long,
        name: String,
    ): SearchResult {
        val osm = OsmId(OsmType.Node, id)
        return SearchResult(
            place =
                PlaceRef(
                    uri = osm.url,
                    name = name,
                    point = GeoPoint(ulm.lat + id * 0.0001, ulm.lon),
                    osm = osm,
                    source = PlaceSource.Map,
                    category = "Caravan site",
                ),
            kind = PlaceKind.CaravanSite,
        )
    }

    private fun controllerWithMangrove(
        scope: kotlinx.coroutines.CoroutineScope,
        scheduler: kotlinx.coroutines.test.TestCoroutineScheduler,
        mangrove: MangroveSource,
    ): PlacePageController =
        PlacePageController(
            data = FakePlaceData(),
            cache = null,
            scope = scope,
            io = UnconfinedTestDispatcher(scheduler),
            mangrove = mangrove,
        )

    @Test
    fun chosenOvernightResultIsNullForInitialCardAndSetWhenFocused() {
        val first = spot(1L, "First")
        val second = spot(2L, "Second")
        val initial =
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                overnightView = true,
                focusedOvernightUri = null,
                results = listOf(first, second),
            )
        assertEquals(first, initial.focusedOvernightResult)
        assertNull(initial.chosenOvernightResult)

        val swiped = initial.copy(focusedOvernightUri = second.place.uri)
        assertEquals(second, swiped.focusedOvernightResult)
        assertEquals(second, swiped.chosenOvernightResult)
    }

    @Test
    fun mangroveWaitsOneSecondRestCancelsFastSwipeAndRemembersNoReviews() =
        runTest {
            val spot1 = spot(101L, "Spot_1")
            val spot2 = spot(102L, "Spot_2")
            val spot3 = spot(103L, "Spot_3")
            val askedSubjects = mutableListOf<String>()
            val answersByTitle =
                mutableMapOf(
                    "Spot_2" to SourceAnswer.Answered(emptyList<MangroveReview>(), "https://api.mangrove.reviews"),
                    "Spot_3" to
                        SourceAnswer.Answered(
                            listOf(
                                MangroveReview(
                                    signature = "sig",
                                    subject = "geo:0,0",
                                    rating = 100,
                                    writtenAtMillis = 1_000L,
                                ),
                            ),
                            "https://api.mangrove.reviews",
                        ),
                )
            val pages =
                controllerWithMangrove(
                    scope = backgroundScope,
                    scheduler = testScheduler,
                    mangrove =
                        MangroveSource { subject, _ ->
                            askedSubjects += subject
                            val key = answersByTitle.keys.firstOrNull { subject.contains(it) }
                            answersByTitle[key] ?: SourceAnswer.Unreachable
                        },
                )
            val session = OvernightSpotExtrasSession()

            // Initial unchosen first card: chosenOvernightResult is null, so Mangrove is never asked.
            val unchosen =
                SearchState(
                    mode = SearchMode.Results,
                    query = OVERNIGHT_QUERY,
                    resultsQuery = OVERNIGHT_QUERY,
                    overnightView = true,
                    results = listOf(spot1, spot2, spot3),
                )
            assertNull(unchosen.chosenOvernightResult)
            advanceTimeBy(5_000)
            runCurrent()
            assertTrue(askedSubjects.isEmpty())

            // Swipe to spot 2, leave after 900 ms (< 1 s): cancelled, never asks Mangrove.
            val fastJob =
                launch {
                    session.loadMangroveAfterRest(spot2, localHasStars = false) { place, card ->
                        pages.fetchMangroveRating(place, card)
                    }
                }
            advanceTimeBy(900)
            runCurrent()
            assertTrue(askedSubjects.isEmpty())
            fastJob.cancel()

            // Swipe to spot 3, check just before 1 s (999 ms -> 0 calls), then at 1000 ms -> 1 call.
            val restSpot3 =
                launch {
                    session.loadMangroveAfterRest(spot3, localHasStars = false) { place, card ->
                        pages.fetchMangroveRating(place, card)
                    }
                }
            advanceTimeBy(999)
            runCurrent()
            assertTrue(askedSubjects.isEmpty())
            advanceTimeBy(1)
            runCurrent()
            restSpot3.join()
            assertEquals(1, askedSubjects.size)
            assertEquals(5.0, session.extrasFor(listOf(spot3), emptyMap())[spot3.place.uri]?.stars)

            // Swipe to spot 2 (empty reviews = "no reviews"): asks once after 1 s and remembers null.
            val restSpot2 =
                launch {
                    session.loadMangroveAfterRest(spot2, localHasStars = false) { place, card ->
                        pages.fetchMangroveRating(place, card)
                    }
                }
            advanceTimeBy(1_000)
            runCurrent()
            restSpot2.join()
            assertEquals(2, askedSubjects.size)
            assertTrue(spot2.place.uri in session.mangroveRatings)
            assertNull(session.mangroveRatings[spot2.place.uri])

            // Revisiting spot 2 and spot 3 later never asks Mangrove again.
            session.loadMangroveAfterRest(spot2, localHasStars = false) { place, card ->
                pages.fetchMangroveRating(place, card)
            }
            session.loadMangroveAfterRest(spot3, localHasStars = false) { place, card ->
                pages.fetchMangroveRating(place, card)
            }
            advanceTimeBy(2_000)
            runCurrent()
            assertEquals(2, askedSubjects.size)

            // Unreachable answer is not remembered as "no reviews".
            val spot4 = spot(104L, "Spot_4")
            val unreachableJob =
                launch {
                    session.loadMangroveAfterRest(spot4, localHasStars = false) { place, card ->
                        pages.fetchMangroveRating(place, card)
                    }
                }
            advanceTimeBy(1_000)
            runCurrent()
            unreachableJob.join()
            assertEquals(3, askedSubjects.size)
            assertTrue(spot4.place.uri !in session.mangroveRatings)

            // Spots with local stars, opened place page, or cached stars never ask Mangrove.
            val spot5 = spot(105L, "Spot_5")
            val spot6 = spot(106L, "Spot_6")
            val spot7 = spot(107L, "Spot_7")
            session.markOpenedPlace(spot6.place.uri)
            session.loadCachedPreviews(listOf(spot7.place.uri), listOf(spot7)) {
                OvernightSpotExtras(stars = 4.0, reviewCount = 2)
            }
            session.loadMangroveAfterRest(spot5, localHasStars = true) { place, card ->
                pages.fetchMangroveRating(place, card)
            }
            session.loadMangroveAfterRest(spot6, localHasStars = false) { place, card ->
                pages.fetchMangroveRating(place, card)
            }
            session.loadMangroveAfterRest(spot7, localHasStars = false) { place, card ->
                pages.fetchMangroveRating(place, card)
            }
            advanceTimeBy(2_000)
            runCurrent()
            assertEquals(3, askedSubjects.size)
        }

    @Test
    fun overnightStatusLineReportsFailingSourcesAndIsNullWhenAllAnswered() {
        val base =
            SearchState(
                mode = SearchMode.Results,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                overnightView = true,
                results = listOf(spot(1L, "Spot 1")),
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
                overpass = SourceState.Answered,
            )
        assertNull(overnightStatusLine(base, SearchReach.Online))
        assertEquals("Pubky places are not answering", overnightStatusLine(base.copy(pinakes = SourceState.Unreachable)))
        assertEquals("Map places are not answering", overnightStatusLine(base.copy(overpass = SourceState.Unreachable)))
        assertEquals(
            "Search is not answering: no addresses or streets",
            overnightStatusLine(base.copy(photon = SourceState.Unreachable, overpass = SourceState.Unreachable)),
        )
        assertNull(overnightStatusLine(base.copy(overpass = SourceState.Unreachable, offlineMaps = SourceState.Loading)))
        val emptyArea = base.copy(results = emptyList(), resultsViewKnown = true, searchedThisArea = true)
        assertNull(overnightStatusLine(emptyArea, SearchReach.Online))
        assertEquals("Pubky places are not answering", overnightStatusLine(emptyArea.copy(pinakes = SourceState.Unreachable)))
        assertEquals(
            "Search is offline: places from your offline maps",
            overnightStatusLine(
                emptyArea.copy(
                    photon = SourceState.Unreachable,
                    pinakes = SourceState.Unreachable,
                    overpass = SourceState.Unreachable,
                    offlineMaps = SourceState.Answered,
                ),
            ),
        )
    }

    /** A stay spot in the hills above São Paulo, as an Overnight search lists it with its stays. */
    private val staySpot =
        SearchResult(
            place =
                PlaceRef(
                    uri = "geo:-23.4,-46.6",
                    name = STAY_SPOT_NAME,
                    point = GeoPoint(-23.4, -46.6),
                    osm = null,
                    source = PlaceSource.Pinakes,
                    category = staySpotCountLabel(3),
                ),
            kind = PlaceKind.StaySpot,
            pinakesRank = 10_000,
            stay =
                StaySummary(
                    count = 3,
                    stars = 4.25,
                    rated = 2,
                    lastNight = kotlinx.datetime.LocalDate(2026, 12, 30),
                    photoUrl = "https://nexus.example/static/files/a/1/feed",
                ),
        )

    @Test
    fun aStaySpotsCardShowsItsStaysPhotoAndStarsBeforeTheCachedPage() =
        runTest {
            val session = OvernightSpotExtrasSession()
            // The spot's page was opened before: its cached page has another photo and Mangrove's stars.
            session.loadCachedPreviews(listOf(staySpot.place.uri), listOf(staySpot)) {
                OvernightSpotExtras(photoUrl = "https://nexus.example/static/files/b/2/main", stars = 2.0, reviewCount = 5)
            }

            val extras = session.extrasFor(listOf(staySpot), localExtras = emptyMap())[staySpot.place.uri]

            assertEquals(
                OvernightSpotExtras(photoUrl = "https://nexus.example/static/files/a/1/feed", stars = 4.25, reviewCount = 2),
                extras,
            )
        }

    @Test
    fun staysWithoutStarsOrPhotoLeaveTheCardToItsOtherSources() {
        val stay = StaySummary(count = 1, lastNight = kotlinx.datetime.LocalDate(2026, 12, 30)).overnightExtras()
        assertNull(stay)
        val photoOnly = OvernightSpotExtras(photoUrl = "https://nexus.example/p/feed")
        // Photo from the stays, stars from Mangrove.
        assertEquals(
            OvernightSpotExtras(photoUrl = "https://nexus.example/p/feed", stars = 3.0, reviewCount = 4),
            mergeOvernightExtras(
                local = null,
                cached = null,
                cardImage = "https://c.example/i.jpg",
                mangroveRating = 4 to 3.0,
                stay = photoOnly,
            ),
        )
        // No stays: as before, the card's image and Mangrove.
        assertEquals(
            OvernightSpotExtras(photoUrl = "https://c.example/i.jpg", stars = 3.0, reviewCount = 4),
            mergeOvernightExtras(
                local = null,
                cached = null,
                cardImage = "https://c.example/i.jpg",
                mangroveRating = 4 to 3.0,
                stay = null,
            ),
        )
    }

    @Test
    fun aStaySpotWithRatedStaysNeverAsksMangrove() =
        runTest {
            val session = OvernightSpotExtrasSession()
            var asked = 0
            session.loadMangroveAfterRest(staySpot, localHasStars = false) { _, _ ->
                asked++
                SourceAnswer.Answered(1 to 2.0, "https://api.mangrove.reviews")
            }
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(0, asked)
            assertEquals(4.25, session.extrasFor(listOf(staySpot), emptyMap())[staySpot.place.uri]?.stars)

            // Unrated stays: Mangrove is asked after the rest, as for any spot.
            val unrated = staySpot.copy(stay = staySpot.stay?.copy(stars = null, rated = 0))
            session.loadMangroveAfterRest(unrated, localHasStars = false) { _, _ ->
                asked++
                SourceAnswer.Answered(1 to 2.0, "https://api.mangrove.reviews")
            }
            assertEquals(1, asked)
        }

    @Test
    fun halfAStarReadsAsHalfAStar() {
        assertEquals("0.5", formatOvernightRating(0.5))
        assertEquals("4.3", formatOvernightRating(4.25))
        assertEquals("5.0", formatOvernightRating(7.0))
    }
}
