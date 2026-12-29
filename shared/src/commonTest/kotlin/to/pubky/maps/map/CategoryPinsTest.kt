package to.pubky.maps.map

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.MapPlace
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.registerTestSearchAssets
import to.pubky.maps.search.searchCategoryOf
import to.pubky.maps.write.Kept
import to.pubky.maps.write.SavedEntry
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class CategoryPinsTest {
    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    private val cafes = assertNotNull(searchCategoryOf("cafe"))
    private val bars = assertNotNull(searchCategoryOf("bars"))

    @Test
    fun openMapTilesPointsGoByTheirSubclass() {
        assertEquals(
            """["all",["has","name"],["match",["get","subclass"],["cafe"],true,false]]""",
            categoryFilterOf(cafes, "poi", without = emptyList()).toString(),
        )
        assertEquals(
            """["all",["has","name"],["match",["get","subclass"],["bar","pub"],true,false]]""",
            categoryFilterOf(bars, "poi", without = emptyList()).toString(),
        )
    }

    @Test
    fun shortbreadPointsGoByTheirKey() {
        assertEquals(
            """["all",["has","name"],["any",["==",["get","amenity"],"bar"],["==",["get","amenity"],"pub"]]]""",
            categoryFilterOf(bars, "pois", without = emptyList()).toString(),
        )
        val chemists = assertNotNull(searchCategoryOf("chemist"))
        assertEquals(
            """["all",["has","name"],["any",["==",["get","amenity"],"pharmacy"],["==",["get","shop"],"chemist"]]]""",
            categoryFilterOf(chemists, "pois", without = emptyList()).toString(),
        )
    }

    @Test
    fun thePlacesSearchPinsAlreadyGetNoMark() {
        assertEquals(
            """["all",["has","name"],["match",["get","subclass"],["cafe"],true,false],["!",["match",["id"],[8932932431,8932932430],true,false]]]""",
            categoryFilterOf(cafes, "poi", without = listOf(8932932431, 8932932430, 8932932431)).toString(),
        )
    }

    @Test
    fun transitStopsAreOfNoCategory() {
        assertNull(categoryFilterOf(cafes, "public_transport", without = emptyList()))
    }

    @Test
    fun theTileIdsOfThePinnedPlaces() {
        fun result(osm: OsmId?) =
            SearchResult(
                PlaceRef(uri = osm?.url ?: "geo:1,2", name = "x", point = GeoPoint(1.0, 2.0), osm = osm, source = PlaceSource.Photon),
            )
        val node = result(OsmId(OsmType.Node, 893293243))
        val way = result(OsmId(OsmType.Way, 36916418))
        assertEquals(listOf(8932932431, 8932932430, 369164182), pinnedTileIds(listOf(node, result(null)), selected = way))
        assertEquals(listOf(8932932431, 8932932430), pinnedTileIds(listOf(node), selected = node))
        assertEquals(emptyList(), pinnedTileIds(emptyList(), selected = null))
    }

    @Test
    fun thePubkyPlacesHighlightedGetNoMarkEither() {
        val node =
            SearchResult(
                PlaceRef(
                    uri = OsmId(OsmType.Node, 893293243).url,
                    name = "x",
                    point = GeoPoint(1.0, 2.0),
                    osm = OsmId(OsmType.Node, 893293243),
                    source = PlaceSource.Photon,
                ),
            )
        val pubky = MapPlace("https://www.openstreetmap.org/node/5", "Kafi", 1.0, 2.0, "CafeOrCoffeeShop", "amenity/cafe")
        val highlights = listOf(PoiHighlight(pubky, tileIds = listOf(51, 8932932431), kind = PlaceKind.Food))
        assertEquals(
            listOf(8932932431, 8932932430, 51),
            categoryUnmarkedIds(listOf(node), selected = null, highlights, saved = emptyList()),
        )
        assertEquals(listOf(51, 8932932431), categoryUnmarkedIds(emptyList(), selected = null, highlights, saved = emptyList()))
        assertEquals(emptyList(), categoryUnmarkedIds(emptyList(), selected = null, emptyList(), saved = emptyList()))
    }

    @Test
    fun theUsersSavedPlacesGetNoMarkEither() {
        val cafe = SavedEntry(place = OsmId(OsmType.Node, 893293243).url, kept = Kept.Public, name = "Kafi", point = GeoPoint(1.0, 2.0))
        val bar = SavedEntry(place = OsmId(OsmType.Way, 7).url, kept = Kept.Public, name = "Bar", point = GeoPoint(1.0, 2.0))
        val point = SavedEntry(place = "geo:1.0,2.0", kept = Kept.Public, name = "Home", point = GeoPoint(1.0, 2.0))
        assertEquals(
            listOf(8932932431, 8932932430, 72),
            categoryUnmarkedIds(emptyList(), selected = null, emptyList(), saved = listOf(cafe, bar, point)),
        )
        assertEquals(
            listOf(8932932431, 8932932430, 72),
            categoryUnmarkedIds(
                emptyList(),
                selected = null,
                emptyList(),
                saved = emptyList(),
                hiddenOsmIds = setOf(OsmId(OsmType.Node, 893293243), OsmId(OsmType.Way, 7)),
            ),
        )
    }

    @Test
    fun aTapBesideAMarkReadsNoMark() {
        assertTrue(isTappablePoiLayer("poi_r1", "poi"))
        assertTrue(isTappablePoiLayer("pois", "pois"))
        assertFalse(isTappablePoiLayer("${CATEGORY_LAYER_PREFIX}0", "poi"))
        // The Outdoor essentials badges open their own place, named by its kind.
        assertFalse(isTappablePoiLayer("${OUTDOOR_LAYER_PREFIX}0-toilets", "poi"))
        assertFalse(isTappablePoiLayer("${CATEGORY_LAYER_PREFIX}1", "pois"))
        assertFalse(isTappablePoiLayer("road_label", "transportation_name"))
        assertFalse(isTappablePoiLayer("background", null))
    }

    @Test
    fun aMarkPicksItsPointOfInterestAsAResult() {
        val result =
            assertNotNull(
                categoryPinResult(
                    id = 8932932431,
                    properties = mapOf("name" to "Cafe Neumärt", "class" to "cafe", "subclass" to "cafe"),
                    lat = 47.372784,
                    lon = 8.546731,
                ),
            )
        assertEquals("Cafe Neumärt", result.place.name)
        assertEquals(OsmId(OsmType.Node, 893293243), result.place.osm)
        assertEquals("Café", result.place.category)
        assertEquals(GeoPoint(47.372784, 8.546731), result.place.point)
        assertEquals(PlaceSource.Map, result.place.source)
        assertEquals(PlaceKind.Cafe, result.kind)
        assertEquals(true, result.inView)
        // Shortbread's point names its kind by its key.
        val shop = assertNotNull(categoryPinResult(369164182, mapOf("name" to "Orell Füssli", "shop" to "books"), 47.37, 8.54))
        assertEquals("Bookshop", shop.place.category)
        assertEquals(PlaceKind.Shop, shop.kind)
        val toiletsCat = assertNotNull(searchCategoryOf("toilet"))
        // Unnamed points stay hidden for named categories (cafe) but open by category label for toilets/ATMs.
        assertNull(categoryPinResult(8932932431, mapOf("subclass" to "cafe"), 47.37, 8.54))
        val toilet =
            assertNotNull(
                categoryPinResult(
                    id = 8932932431,
                    properties = mapOf("class" to "toilets", "subclass" to "toilets"),
                    lat = 47.37,
                    lon = 8.54,
                    category = toiletsCat,
                ),
            )
        assertEquals("Toilets", toilet.place.name)
        assertNull(categoryPinResult(null, mapOf("name" to "Cafe", "subclass" to "cafe"), 47.37, 8.54))
        assertEquals(listOf(OsmTag("amenity", "cafe")), cafes.tags)

        assertEquals(
            """["match",["get","subclass"],["toilets"],true,false]""",
            categoryFilterOf(toiletsCat, "poi", without = emptyList()).toString(),
        )
        assertEquals(
            """["any",["==",["get","amenity"],"toilets"]]""",
            categoryFilterOf(toiletsCat, "pois", without = emptyList()).toString(),
        )
    }

    @Test
    fun theMarksAreReadAtOnceAndEachTimeTheMapIsIdleLeavingOutReadsThatCannotTell() =
        runTest {
            val idle = Channel<Unit>(Channel.UNLIMITED)
            val cafe =
                categoryPinResult(893293243L * 10 + 1, mapOf("name" to "Cafe Neumärt", "subclass" to "cafe"), 47.372784, 8.546731)!!
            // At once: no layer of the marks yet; then idle with one mark, then the style changing.
            val reads = ArrayDeque(listOf(null, listOf(cafe), null))
            repeat(2) { idle.send(Unit) }
            idle.close()
            val got = categoryMarkReads(idle.receiveAsFlow()) { reads.removeFirst() }.toList()
            assertEquals(listOf(listOf(cafe)), got)
            assertTrue(reads.isEmpty())
        }

    @Test
    fun aStyleWithoutPoiSourcesEmitsEmptyMarksAtOnceWithoutQueryingTheMap() =
        runTest {
            val idle = Channel<Unit>(Channel.UNLIMITED)
            var readCalls = 0
            val got =
                categoryMarkReads(idle.receiveAsFlow(), hasPoiSources = false) {
                    readCalls += 1
                    emptyList()
                }.toList()
            assertEquals(listOf(emptyList<SearchResult>()), got)
            assertEquals(0, readCalls)

            val transportOnly =
                PoiBase(
                    sources = listOf(PoiSource(source = "openmaptiles", sourceLayer = "public_transport")),
                    font = null,
                    styleUrl = null,
                    placeNames = null,
                )
            assertFalse(transportOnly.hasCategorySources())
            val withPoi =
                transportOnly.copy(
                    sources = transportOnly.sources + PoiSource(source = "openmaptiles", sourceLayer = "poi"),
                )
            assertTrue(withPoi.hasCategorySources())
        }

    @Test
    fun initialEmptyReadBeforeIdleDoesNotSettleUntilIdleConfirms() =
        runTest {
            val idle = Channel<Unit>(Channel.UNLIMITED)
            val cafe =
                categoryPinResult(893293243L * 10 + 1, mapOf("name" to "Cafe Neumärt", "subclass" to "cafe"), 47.372784, 8.546731)!!
            // Initial onStart read returns empty before the newly mounted layer rendered a frame -> ignored.
            // First idle returns the rendered cafe; second idle confirms empty.
            val reads = ArrayDeque(listOf(emptyList(), listOf(cafe), emptyList()))
            repeat(2) { idle.send(Unit) }
            idle.close()
            val got = categoryMarkReads(idle.receiveAsFlow()) { reads.removeFirst() }.toList()
            assertEquals(listOf(listOf(cafe), emptyList()), got)
            assertTrue(reads.isEmpty())
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun settledTimeoutSettlesEmptyWhenNoIdleArrivesAndKeepsReadingLaterMarks() =
        runTest {
            val idle = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
            val settled = MutableStateFlow(false)
            val cafe =
                categoryPinResult(893293243L * 10 + 1, mapOf("name" to "Cafe Neumärt", "subclass" to "cafe"), 47.372784, 8.546731)!!
            var nextRead: List<SearchResult>? = null
            val got = mutableListOf<List<SearchResult>>()
            val job =
                launch {
                    categoryMarkReads(
                        idle = idle,
                        settled = settled,
                        waitLimit = 3.seconds,
                    ) { nextRead }.collect { got += it }
                }
            runCurrent()
            // While sources are still searching, no timeout fires even after 5 s and failing Idle reads.
            idle.tryEmit(Unit)
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(emptyList(), got)

            // Once sources settle, wait up to 3 s, then settle empty without Idle.
            settled.value = true
            runCurrent()
            advanceTimeBy(2_900)
            runCurrent()
            assertEquals(emptyList(), got)

            advanceTimeBy(200)
            runCurrent()
            assertEquals(listOf(emptyList()), got)

            // Later marks arriving after the limit still emit to update the list.
            nextRead = listOf(cafe)
            idle.tryEmit(Unit)
            runCurrent()
            assertEquals(listOf(emptyList(), listOf(cafe)), got)
            job.cancel()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun settledTimeoutCancelsWhenMarksArriveBeforeLimit() =
        runTest {
            val idle = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
            val settled = MutableStateFlow(true)
            val cafe =
                categoryPinResult(893293243L * 10 + 1, mapOf("name" to "Cafe Neumärt", "subclass" to "cafe"), 47.372784, 8.546731)!!
            var nextRead: List<SearchResult>? = null
            val got = mutableListOf<List<SearchResult>>()
            val job =
                launch {
                    categoryMarkReads(
                        idle = idle,
                        settled = settled,
                        waitLimit = 3.seconds,
                    ) { nextRead }.collect { got += it }
                }
            runCurrent()
            advanceTimeBy(1_000)
            runCurrent()
            assertEquals(emptyList(), got)

            nextRead = listOf(cafe)
            idle.tryEmit(Unit)
            runCurrent()
            assertEquals(listOf(listOf(cafe)), got)

            advanceTimeBy(5_000)
            runCurrent()
            assertEquals(listOf(listOf(cafe)), got)
            job.cancel()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun refreshDoesNotResetSettledTimeoutAndEmptyRefreshStillWaitsForIdleOrLimit() =
        runTest {
            val idle = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
            val settled = MutableStateFlow(true)
            val refresh = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
            var nextRead: List<SearchResult>? = emptyList()
            val got = mutableListOf<List<SearchResult>>()
            val job =
                launch {
                    categoryMarkReads(
                        idle = idle,
                        settled = settled,
                        refresh = refresh,
                        waitLimit = 3.seconds,
                    ) { nextRead }.collect { got += it }
                }
            runCurrent()
            advanceTimeBy(2_000)
            runCurrent()
            // Refresh returning emptyList does not satisfy marksRead or reset the remaining 1 s wait.
            refresh.tryEmit(Unit)
            runCurrent()
            assertEquals(emptyList(), got)

            advanceTimeBy(1_050)
            runCurrent()
            assertEquals(listOf(emptyList()), got)
            job.cancel()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun hangingInitialReadDoesNotBlockSettledLimitAndLateCompletionUpdatesMarks() =
        runTest {
            val idle = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
            val settled = MutableStateFlow(false)
            val readGate = CompletableDeferred<List<SearchResult>?>()
            val cafe =
                categoryPinResult(893293243L * 10 + 1, mapOf("name" to "Cafe Neumärt", "subclass" to "cafe"), 47.372784, 8.546731)!!
            val got = mutableListOf<List<SearchResult>>()
            val job =
                launch {
                    categoryMarkReads(
                        idle = idle,
                        settled = settled,
                        waitLimit = 3.seconds,
                    ) { readGate.await() }.collect { got += it }
                }
            runCurrent()

            // Initial read() is suspended forever; sources settle now and the 3 s timer must still run.
            settled.value = true
            runCurrent()
            advanceTimeBy(2_900)
            runCurrent()
            assertEquals(emptyList(), got)

            advanceTimeBy(200)
            runCurrent()
            assertEquals(listOf(emptyList()), got)

            // If the stalled read eventually completes with marks, it still updates the list.
            readGate.complete(listOf(cafe))
            runCurrent()
            assertEquals(listOf(emptyList(), listOf(cafe)), got)
            job.cancel()
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun hangingIdleReadDoesNotBlockSettledLimit() =
        runTest {
            val idle = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
            val settled = MutableStateFlow(false)
            val cafe =
                categoryPinResult(893293243L * 10 + 1, mapOf("name" to "Cafe Neumärt", "subclass" to "cafe"), 47.372784, 8.546731)!!
            val idleGate = CompletableDeferred<List<SearchResult>?>()
            var calls = 0
            val got = mutableListOf<List<SearchResult>>()
            val job =
                launch {
                    categoryMarkReads(
                        idle = idle,
                        settled = settled,
                        waitLimit = 3.seconds,
                    ) {
                        calls += 1
                        when (calls) {
                            1 -> null
                            2 -> idleGate.await()
                            else -> listOf(cafe)
                        }
                    }.collect { got += it }
                }
            runCurrent()

            // An idle read hangs before settled flips to true; timer still starts and fires at 3 s.
            idle.tryEmit(Unit)
            runCurrent()
            settled.value = true
            runCurrent()
            advanceTimeBy(3_100)
            runCurrent()
            assertEquals(listOf(emptyList()), got)

            idleGate.complete(listOf(cafe))
            runCurrent()
            assertEquals(listOf(emptyList(), listOf(cafe)), got)
            job.cancel()
        }
}
