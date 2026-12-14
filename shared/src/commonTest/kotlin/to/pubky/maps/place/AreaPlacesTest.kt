package to.pubky.maps.place

import kotlinx.coroutines.test.runTest
import to.pubky.maps.search.SourceAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Pinakes paging an area: [pages] pages of two places, the cursor "<run>:<page>". A restart
 * ([restartBefore] requests) starts a new run, whose cursors are new; it refuses the cursors of
 * runs before, as Pinakes answers 400 to a cursor from before its restart.
 */
private class PagingPinakes(
    val pages: Int = 3,
    val restartBefore: Set<Int> = emptySet(),
    /** Refuses every request with a cursor, as servers that do not know it. */
    val refusesCursors: Boolean = false,
    var down: Boolean = false,
) : PlaceData {
    val asked = mutableListOf<String?>()
    private var run = 0

    override suspend fun placesIn(
        bbox: GeoBox,
        cursor: String?,
    ): SourceAnswer<MapPlacesPage> {
        if (asked.size in restartBefore) run++
        asked += cursor
        if (down) return SourceAnswer.Unreachable
        val page =
            if (cursor == null) {
                0
            } else {
                val (cursorRun, cursorPage) = cursor.split(':').map(String::toInt)
                if (refusesCursors || cursorRun != run) return SourceAnswer.Unreachable
                cursorPage
            }
        val places =
            (0 until 2).map { i ->
                MapPlace("geo:47.37,8.54;r=$run;p=$page;i=$i", "Place $run.$page.$i", 47.37, 8.54, "Cafe", "amenity/cafe")
            }
        val refs = mapOf(places.first().uri to listOf("https://example.org/r$run/p$page"))
        return SourceAnswer.Answered(MapPlacesPage(places, "$run:${page + 1}".takeIf { page + 1 < pages }, refs), "p")
    }

    override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> = error("not used")

    override suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>> = error("not used")

    override suspend fun resolve(uri: String): SourceAnswer<PlaceCardInfo?> = error("not used")

    override suspend fun collections(
        cardId: String,
        viewer: String?,
    ): SourceAnswer<CollectionRefs> = error("not used")

    override suspend fun views(
        uris: List<String>,
        viewer: String?,
    ): SourceAnswer<List<ResourceView>> = error("not used")

    override suspend fun posts(
        resourceId: String,
        embeds: Boolean,
        skip: Int,
        limit: Int,
    ): SourceAnswer<List<PlacePost>> = error("not used")

    override suspend fun people(
        ids: List<String>,
        viewer: String?,
    ): SourceAnswer<List<PlacePerson>> = error("not used")

    override suspend fun lists(
        postUris: List<String>,
        viewer: String?,
    ): SourceAnswer<List<PlaceList>> = error("not used")
}

class AreaPlacesTest {
    private val box = GeoBox(8.5, 47.3125, 8.5625, 47.4375)

    @Test
    fun everyPageIsReadUpToTheMostAsked() =
        runTest {
            val pinakes = PagingPinakes(pages = 3)
            val all = pinakes.areaPlaces(box, maxPages = 5)!!
            assertEquals(listOf(null, "0:1", "0:2"), pinakes.asked)
            assertEquals(6, all.places.size)
            assertEquals(3, all.refs.size)
            assertFalse(all.more)

            val cut = PagingPinakes(pages = 3)
            val two = cut.areaPlaces(box, maxPages = 2)!!
            assertEquals(listOf(null, "0:1"), cut.asked)
            assertEquals(4, two.places.size)
            assertTrue(two.more)
        }

    @Test
    fun aCursorFromBeforePinakesRestartedStartsTheAreaAgainOnce() =
        runTest {
            // Restarted after the first page: the first page's cursor is refused.
            val pinakes = PagingPinakes(pages = 3, restartBefore = setOf(1))
            val places = pinakes.areaPlaces(box, maxPages = 5)!!
            assertEquals(listOf(null, "0:1", null, "1:1", "1:2"), pinakes.asked)
            // Only the new run's pages: the first one's places and links are dropped.
            assertEquals(6, places.places.size)
            assertTrue(places.places.all { ";r=1;" in it.uri })
            assertTrue(
                places.refs.values
                    .flatten()
                    .all { "/r1/" in it },
            )
            assertFalse(places.more)
        }

    @Test
    fun theRestartHasTheWholeBudgetOfPages() =
        runTest {
            val pinakes = PagingPinakes(pages = 5, restartBefore = setOf(2))
            val places = pinakes.areaPlaces(box, maxPages = 3)!!
            assertEquals(listOf(null, "0:1", "0:2", null, "1:1", "1:2"), pinakes.asked)
            assertEquals(6, places.places.size)
            assertTrue(places.more)
        }

    @Test
    fun aCursorRefusedAgainAfterTheRestartIsNoAnswer() =
        runTest {
            val pinakes = PagingPinakes(pages = 3, refusesCursors = true)
            assertNull(pinakes.areaPlaces(box, maxPages = 5))
            assertEquals(listOf(null, "0:1", null, "0:1"), pinakes.asked)

            // Restarted twice while paging: no third start.
            val twice = PagingPinakes(pages = 3, restartBefore = setOf(1, 3))
            assertNull(twice.areaPlaces(box, maxPages = 5))
            assertEquals(listOf(null, "0:1", null, "1:1"), twice.asked)
        }

    @Test
    fun aFirstPageWithoutAnAnswerIsNotAskedAgain() =
        runTest {
            val pinakes = PagingPinakes(down = true)
            assertNull(pinakes.areaPlaces(box, maxPages = 5))
            assertEquals(listOf<String?>(null), pinakes.asked)
        }

    @Test
    fun eachRequestComesAfterBeforeRequestAlsoTheRestartsOnes() =
        runTest {
            val pinakes = PagingPinakes(pages = 2, restartBefore = setOf(1))
            val before = mutableListOf<Int>()
            pinakes.areaPlaces(box, maxPages = 5) { before += pinakes.asked.size }
            assertEquals(listOf(0, 1, 2, 3), before)
            assertEquals(4, pinakes.asked.size)
        }
}
