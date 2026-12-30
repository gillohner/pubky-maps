@file:OptIn(TestOnlyReset::class)

package to.pubky.maps.android

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import to.pubky.maps.config.TestOnlyReset
import to.pubky.maps.config.registerBundledAssets
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.CATEGORY_MARKS_WAIT_LIMIT
import to.pubky.maps.map.ListCategoryMarksEffect
import to.pubky.maps.map.SearchResultsFitEffect
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.OfflinePlaceSearch
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.CategoryPresets
import to.pubky.maps.search.CountryLanguages
import to.pubky.maps.search.InMemoryRecentSearchStore
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.PhotonPlace
import to.pubky.maps.search.PinakesAnswer
import to.pubky.maps.search.PinakesPlace
import to.pubky.maps.search.PlaceSearch
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchCategory
import to.pubky.maps.search.SearchController
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchScope
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.SourceState
import kotlin.time.Duration.Companion.ZERO

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class SearchResultsFitEffectTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Before
    @After
    fun resetBundledLookups() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        registerBundledAssets { path -> app.assets.open(path).use { it.readBytes() } }
        CategoryPresets.clearLoadedForTest()
        CountryLanguages.clearLoadedForTest()
    }

    private val oldTown =
        SearchArea(
            centre = GeoPoint(47.372, 8.544),
            zoom = 14.0,
            halfDiagonalMeters = 1_500.0,
            view = GeoBox(west = 8.52, south = 47.36, east = 8.56, north = 47.38),
        )

    private val bern =
        SearchArea(
            centre = GeoPoint(46.948, 7.447),
            zoom = 14.0,
            halfDiagonalMeters = 1_500.0,
            view = GeoBox(west = 7.42, south = 46.93, east = 7.47, north = 46.96),
        )

    private val pinakesPlace =
        PinakesPlace(
            uri = "https://www.openstreetmap.org/node/101",
            name = "Kunsthaus Café",
            point = GeoPoint(47.3702, 8.5486),
            type = "CafeOrCoffeeShop",
            osm = OsmId(OsmType.Node, 101),
            collections = 1,
            rank = 0,
        )

    private fun photonPlace(
        osm: OsmId,
        name: String,
        point: GeoPoint,
        street: String,
        city: String,
        osmKey: String = "amenity",
        osmValue: String = "cafe",
    ) = PhotonPlace(
        osm = osm,
        name = name,
        point = point,
        osmKey = osmKey,
        osmValue = osmValue,
        type = null,
        street = street,
        houseNumber = null,
        postcode = null,
        city = city,
        state = null,
        country = "Switzerland",
        rank = 0,
    )

    private val photonPlaces =
        listOf(
            photonPlace(
                osm = OsmId(OsmType.Way, 202),
                name = "Kunsthaus Zürich",
                point = GeoPoint(47.3705, 8.5482),
                street = "Heimplatz 1",
                city = "Zürich",
                osmKey = "tourism",
                osmValue = "museum",
            ),
            photonPlace(
                osm = OsmId(OsmType.Node, 203),
                name = "Kunsthaus Bar",
                point = GeoPoint(47.3712, 8.5470),
                street = "Rämistrasse 10",
                city = "Zürich",
            ),
        )

    private val offscreenCafe =
        photonPlace(
            osm = OsmId(OsmType.Node, 301),
            name = "Café Bern",
            point = GeoPoint(46.9482, 7.4475),
            street = "Marktgasse 1",
            city = "Bern",
        )

    private val bernPlaces =
        listOf(
            offscreenCafe,
            photonPlace(
                osm = OsmId(OsmType.Node, 302),
                name = "Bärengraben",
                point = GeoPoint(46.9485, 7.4590),
                street = "Grosser Muristalden 4",
                city = "Bern",
                osmKey = "tourism",
                osmValue = "attraction",
            ),
        )

    private class RecordedFit(
        val box: GeoBox,
        val viewportSize: DpSize?,
        var completed: Boolean = false,
        var cancelled: Boolean = false,
    )

    @Test
    fun slowerSourceAddingResultsDoesNotCancelRunningFitAnimation() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val photonGate = CompletableDeferred<SourceAnswer<List<PhotonPlace>>>()
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ): SourceAnswer<List<PhotonPlace>> = photonGate.await()

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ): SourceAnswer<PinakesAnswer> =
                    SourceAnswer.Answered(PinakesAnswer(items = if (within != null) listOf(pinakesPlace) else emptyList()), "p")
            }
        val controller =
            SearchController(
                search,
                InMemoryRecentSearchStore(),
                scope,
                debounce = ZERO,
                io = UnconfinedTestDispatcher(dispatcher.scheduler),
            )
        val fitStarted = CompletableDeferred<Unit>()
        val fitRelease = CompletableDeferred<Unit>()
        val fits = mutableListOf<RecordedFit>()
        val phoneSize = DpSize(412.dp, 915.dp)

        compose.setContent {
            val state by controller.state.collectAsState()
            SearchResultsFitEffect(
                state = state,
                onFitted = controller::resultsFitted,
                searchArea = { oldTown },
                viewportSize = { phoneSize },
                fitBounds = { box, size ->
                    val entry = RecordedFit(box, size)
                    fits += entry
                    fitStarted.complete(Unit)
                    try {
                        fitRelease.await()
                        entry.completed = true
                    } catch (e: CancellationException) {
                        entry.cancelled = true
                        throw e
                    }
                },
            )
        }
        compose.waitForIdle()

        controller.onQueryChange("kunsthaus", oldTown)
        controller.submit(oldTown)
        scope.advanceUntilIdle()
        compose.waitUntil(5_000L) { fitStarted.isCompleted }

        assertEquals(1, fits.size)
        assertEquals(phoneSize, fits.single().viewportSize)
        assertTrue(fits.single().box.south < pinakesPlace.point.lat && fits.single().box.north > pinakesPlace.point.lat)
        assertEquals("kunsthaus", controller.state.value.fittedQuery)
        assertNull(controller.state.value.resultsToFit)

        // Slower Photon source adds more results while the fit animation is still running.
        photonGate.complete(SourceAnswer.Answered(photonPlaces, "ph"))
        scope.advanceUntilIdle()
        compose.waitForIdle()

        assertTrue(controller.state.value.results.size >= 2)
        assertFalse(
            "Adding slower results must not cancel the running fit animation",
            fits.single().cancelled,
        )

        fitRelease.complete(Unit)
        compose.waitUntil(5_000L) { fits.single().completed }
        assertEquals(1, fits.size)
        assertTrue(fits.single().completed)
    }

    @Test
    fun slowerResultsArrivingBeforeFittedRecompositionDoNotCancelOrRefit() {
        val firstResult =
            SearchResult(
                PlaceRef("osm:node/1", "First Café", GeoPoint(47.3702, 8.5486), OsmId(OsmType.Node, 1), PlaceSource.Pinakes),
                inView = true,
            )
        val secondResult =
            SearchResult(
                PlaceRef("osm:node/2", "Second Café", GeoPoint(47.3712, 8.5470), OsmId(OsmType.Node, 2), PlaceSource.Photon),
                inView = true,
            )
        var state by mutableStateOf(
            SearchState(
                mode = SearchMode.Results,
                query = "cafe",
                resultsQuery = "cafe",
                results = listOf(firstResult),
                photon = SourceState.Loading,
                pinakes = SourceState.Answered,
            ),
        )
        val fittedCalls = mutableListOf<String>()
        val fitStarted = CompletableDeferred<Unit>()
        val fitRelease = CompletableDeferred<Unit>()
        val fits = mutableListOf<RecordedFit>()

        compose.setContent {
            SearchResultsFitEffect(
                state = state,
                onFitted = { fittedCalls += it },
                searchArea = { oldTown },
                viewportSize = { DpSize(412.dp, 915.dp) },
                fitBounds = { box, size ->
                    val entry = RecordedFit(box, size)
                    fits += entry
                    fitStarted.complete(Unit)
                    try {
                        fitRelease.await()
                        entry.completed = true
                    } catch (e: CancellationException) {
                        entry.cancelled = true
                        throw e
                    }
                },
            )
        }
        compose.waitUntil(5_000L) { fitStarted.isCompleted }
        assertEquals(listOf("cafe"), fittedCalls)

        // Simulate another source delivering results before the onFitted state recomposes into SearchResultsFitEffect.
        state = state.copy(results = listOf(firstResult, secondResult), photon = SourceState.Answered)
        compose.waitForIdle()
        assertFalse(fits.single().cancelled)
        assertEquals(1, fits.size)

        // Once fittedQuery recomposes, it also stays uncancelled and does not refit.
        state = state.copy(fittedQuery = "cafe")
        compose.waitForIdle()
        assertFalse(fits.single().cancelled)

        fitRelease.complete(Unit)
        compose.waitUntil(5_000L) { fits.single().completed }
        assertEquals(1, fits.size)
    }

    @Test
    fun categorySearchWaitingOnOverpassFitsOnceOverpassFinishesWithoutChangingResults() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val overpassGate = CompletableDeferred<SourceAnswer<List<OfflinePlace>>>()
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ): SourceAnswer<List<PhotonPlace>> =
                    SourceAnswer.Answered(
                        if (within == null) listOf(offscreenCafe) else emptyList(),
                        "ph",
                    )

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(items = emptyList()), "p")

                override suspend fun overpassCategory(
                    category: SearchCategory,
                    area: SearchArea,
                ): SourceAnswer<List<OfflinePlace>> = overpassGate.await()
            }
        val controller =
            SearchController(
                search,
                InMemoryRecentSearchStore(),
                scope,
                debounce = ZERO,
                io = UnconfinedTestDispatcher(dispatcher.scheduler),
            )
        val fits = mutableListOf<RecordedFit>()

        compose.setContent {
            val state by controller.state.collectAsState()
            SearchResultsFitEffect(
                state = state,
                onFitted = controller::resultsFitted,
                searchArea = { oldTown },
                viewportSize = { DpSize(412.dp, 915.dp) },
                fitBounds = { box, size ->
                    fits += RecordedFit(box, size, completed = true)
                },
            )
        }
        compose.waitForIdle()

        controller.onQueryChange("cafe", oldTown)
        controller.submit(oldTown)
        scope.advanceUntilIdle()
        compose.waitForIdle()

        // Off-screen result arrived, but Overpass is still loading, so resultsToFit is held back.
        assertTrue(
            controller.state.value.results
                .isNotEmpty(),
        )
        assertNull(controller.state.value.resultsToFit)
        assertEquals(0, fits.size)

        // Overpass finishes empty: still waits for marksRead before fitting Elsewhere, then fits once empty marks arrive.
        overpassGate.complete(SourceAnswer.Answered(emptyList(), "o"))
        scope.advanceUntilIdle()
        compose.waitForIdle()
        assertEquals(0, fits.size)

        scope.launch { controller.mapMarked("cafe", emptyList()) }
        scope.advanceUntilIdle()
        compose.waitUntil(5_000L) { fits.size == 1 }

        assertEquals(1, fits.size)
        assertEquals("cafe", controller.state.value.fittedQuery)
        assertTrue(fits.single().box.south <= offscreenCafe.point.lat && fits.single().box.north >= offscreenCafe.point.lat)
    }

    @Test
    fun leavingResultsCancelsInFlightFitAndNewSearchReplacesIt() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ): SourceAnswer<List<PhotonPlace>> =
                    SourceAnswer.Answered(
                        if (query == "bern") bernPlaces else photonPlaces,
                        "ph",
                    )

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(items = emptyList()), "p")
            }
        val controller =
            SearchController(
                search,
                InMemoryRecentSearchStore(),
                scope,
                debounce = ZERO,
                io = UnconfinedTestDispatcher(dispatcher.scheduler),
            )
        val firstFitStarted = CompletableDeferred<Unit>()
        val firstFitRelease = CompletableDeferred<Unit>()
        val secondFitStarted = CompletableDeferred<Unit>()
        val secondFitRelease = CompletableDeferred<Unit>()
        val fits = mutableListOf<RecordedFit>()
        val tabletSize = DpSize(1280.dp, 800.dp)

        compose.setContent {
            val state by controller.state.collectAsState()
            SearchResultsFitEffect(
                state = state,
                onFitted = controller::resultsFitted,
                searchArea = { if (controller.state.value.resultsQuery == "bern") bern else oldTown },
                viewportSize = { tabletSize },
                fitBounds = { box, size ->
                    val entry = RecordedFit(box, size)
                    fits += entry
                    val callIndex = fits.size
                    if (callIndex == 1) {
                        firstFitStarted.complete(Unit)
                        try {
                            firstFitRelease.await()
                            entry.completed = true
                        } catch (e: CancellationException) {
                            entry.cancelled = true
                            throw e
                        }
                    } else {
                        secondFitStarted.complete(Unit)
                        try {
                            secondFitRelease.await()
                            entry.completed = true
                        } catch (e: CancellationException) {
                            entry.cancelled = true
                            throw e
                        }
                    }
                },
            )
        }
        compose.waitForIdle()

        // First search starts fitting.
        controller.onQueryChange("kunsthaus", oldTown)
        controller.submit(oldTown)
        scope.advanceUntilIdle()
        compose.waitUntil(5_000L) { firstFitStarted.isCompleted }
        assertEquals(1, fits.size)
        assertEquals(tabletSize, fits.first().viewportSize)
        assertTrue(fits.first().box.west > 8.5 && fits.first().box.east < 8.6)

        // Leaving Results via Editing cancels the in-flight fit, and returning via Back does not re-fit.
        controller.startEditing()
        compose.waitUntil(5_000L) { fits.first().cancelled }
        assertTrue(controller.back())
        compose.waitForIdle()
        assertEquals(SearchMode.Results, controller.state.value.mode)
        assertNull(controller.state.value.resultsToFit)
        assertEquals(1, fits.size)

        // Starting another search fits the new results cleanly in Bern.
        controller.startEditing()
        controller.onQueryChange("bern", bern)
        controller.submit(bern)
        scope.advanceUntilIdle()
        compose.waitUntil(5_000L) { secondFitStarted.isCompleted }
        assertEquals(2, fits.size)
        assertNotNull(controller.state.value.fittedQuery)
        assertTrue(fits[1].box.west < 7.45 && fits[1].box.east > 7.45)
        assertEquals(tabletSize, fits[1].viewportSize)
        secondFitRelease.complete(Unit)
        compose.waitUntil(5_000L) { fits[1].completed }

        // Picking a place and returning via Back does not fit again.
        controller.select(
            controller.state.value.results
                .first(),
        )
        compose.waitForIdle()
        assertTrue(controller.back())
        compose.waitForIdle()
        assertNull(controller.state.value.resultsToFit)
        assertEquals(2, fits.size)
    }

    @Test
    fun selectingPlaceCancelsInFlightFitAndNewInResultsSearchReplacesItAcrossAntimeridian() {
        val westFiji =
            SearchResult(
                PlaceRef("osm:node/401", "West Fiji", GeoPoint(-16.75, 179.95), OsmId(OsmType.Node, 401), PlaceSource.Photon),
                inView = true,
            )
        val eastFiji =
            SearchResult(
                PlaceRef("osm:node/402", "East Fiji", GeoPoint(-16.76, -179.95), OsmId(OsmType.Node, 402), PlaceSource.Photon),
                inView = true,
            )
        val secondPlaceA =
            SearchResult(
                PlaceRef("osm:node/403", "Suva A", GeoPoint(-18.14, 178.44), OsmId(OsmType.Node, 403), PlaceSource.Photon),
                inView = true,
            )
        val secondPlaceB =
            SearchResult(
                PlaceRef("osm:node/404", "Suva B", GeoPoint(-18.15, 178.45), OsmId(OsmType.Node, 404), PlaceSource.Photon),
                inView = true,
            )
        val fijiArea = SearchArea(GeoPoint(-16.75, 179.99), zoom = 12.0, halfDiagonalMeters = 20_000.0)
        var state by mutableStateOf(
            SearchState(
                mode = SearchMode.Results,
                query = "fiji",
                resultsQuery = "fiji",
                results = listOf(westFiji, eastFiji),
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
            ),
        )
        val firstFitStarted = CompletableDeferred<Unit>()
        val firstFitRelease = CompletableDeferred<Unit>()
        val secondFitStarted = CompletableDeferred<Unit>()
        val secondFitRelease = CompletableDeferred<Unit>()
        val thirdFitStarted = CompletableDeferred<Unit>()
        val thirdFitRelease = CompletableDeferred<Unit>()
        val fits = mutableListOf<RecordedFit>()

        compose.setContent {
            SearchResultsFitEffect(
                state = state,
                onFitted = { q -> state = state.copy(fittedQuery = q.trim()) },
                searchArea = { fijiArea },
                viewportSize = { DpSize(412.dp, 915.dp) },
                fitBounds = { box, size ->
                    val entry = RecordedFit(box, size)
                    fits += entry
                    when (fits.size) {
                        1 -> {
                            firstFitStarted.complete(Unit)
                            try {
                                firstFitRelease.await()
                                entry.completed = true
                            } catch (e: CancellationException) {
                                entry.cancelled = true
                                throw e
                            }
                        }

                        2 -> {
                            secondFitStarted.complete(Unit)
                            try {
                                secondFitRelease.await()
                                entry.completed = true
                            } catch (e: CancellationException) {
                                entry.cancelled = true
                                throw e
                            }
                        }

                        else -> {
                            thirdFitStarted.complete(Unit)
                            try {
                                thirdFitRelease.await()
                                entry.completed = true
                            } catch (e: CancellationException) {
                                entry.cancelled = true
                                throw e
                            }
                        }
                    }
                },
            )
        }
        compose.waitUntil(5_000L) { firstFitStarted.isCompleted }
        // Antimeridian crossing passes east > 180° through GeoBox intact.
        assertEquals(179.95, fits[0].box.west, 1e-6)
        assertEquals(180.05, fits[0].box.east, 1e-6)

        // Selecting a place (SearchMode.Selected) cancels the running fit.
        state = state.copy(mode = SearchMode.Selected, selected = westFiji)
        compose.waitForIdle()
        compose.waitUntil(5_000L) { fits[0].cancelled }

        // A new query while staying in SearchMode.Results starts a fit, and a subsequent new query
        // while staying in SearchMode.Results replaces it via collectLatest.
        state =
            SearchState(
                mode = SearchMode.Results,
                query = "suva",
                resultsQuery = "suva",
                results = listOf(secondPlaceA, secondPlaceB),
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
            )
        compose.waitForIdle()
        compose.waitUntil(5_000L) { secondFitStarted.isCompleted }
        state =
            SearchState(
                mode = SearchMode.Results,
                query = "fiji2",
                resultsQuery = "fiji2",
                results = listOf(westFiji, eastFiji),
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
            )
        compose.waitForIdle()
        compose.waitUntil(5_000L) { fits[1].cancelled && thirdFitStarted.isCompleted }
        thirdFitRelease.complete(Unit)
        compose.waitUntil(5_000L) { fits[2].completed }
        assertEquals(3, fits.size)
    }

    @Test
    fun switchingScopeChipWhileFitAnimatesDoesNotCancelRunningFit() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ): SourceAnswer<List<PhotonPlace>> =
                    SourceAnswer.Answered(if (within != null) photonPlaces else listOf(offscreenCafe), "ph")

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(items = emptyList()), "p")
            }
        val controller =
            SearchController(
                search,
                InMemoryRecentSearchStore(),
                scope,
                debounce = ZERO,
                io = UnconfinedTestDispatcher(dispatcher.scheduler),
            )
        val fitStarted = CompletableDeferred<Unit>()
        val fitRelease = CompletableDeferred<Unit>()
        val fits = mutableListOf<RecordedFit>()

        compose.setContent {
            val state by controller.state.collectAsState()
            SearchResultsFitEffect(
                state = state,
                onFitted = controller::resultsFitted,
                searchArea = { oldTown },
                viewportSize = { DpSize(412.dp, 915.dp) },
                fitBounds = { box, size ->
                    val entry = RecordedFit(box, size)
                    fits += entry
                    fitStarted.complete(Unit)
                    try {
                        fitRelease.await()
                        entry.completed = true
                    } catch (e: CancellationException) {
                        entry.cancelled = true
                        throw e
                    }
                },
            )
        }
        compose.waitForIdle()

        controller.onQueryChange("kunsthaus", oldTown)
        controller.submit(oldTown)
        scope.advanceUntilIdle()
        compose.waitUntil(5_000L) { fitStarted.isCompleted }

        // Switching scope changes the listed results while keeping mode == Results and fittedQuery set.
        controller.setScope(SearchScope.Everywhere)
        compose.waitForIdle()
        assertFalse(fits.single().cancelled)

        fitRelease.complete(Unit)
        compose.waitUntil(5_000L) { fits.single().completed }
        assertEquals(1, fits.size)
    }

    @Test
    fun categorySearchWithOverpassDownWaitsForMarksReadAndNeverFitsElsewhereWhenMarksAreInView() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ): SourceAnswer<List<PhotonPlace>> =
                    SourceAnswer.Answered(
                        if (within == null) listOf(offscreenCafe) else emptyList(),
                        "ph",
                    )

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(items = emptyList()), "p")

                override suspend fun overpassCategory(
                    category: SearchCategory,
                    area: SearchArea,
                ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Unreachable
            }
        val controller =
            SearchController(
                search,
                InMemoryRecentSearchStore(),
                scope,
                debounce = ZERO,
                io = UnconfinedTestDispatcher(dispatcher.scheduler),
            )
        val fits = mutableListOf<RecordedFit>()

        compose.setContent {
            val state by controller.state.collectAsState()
            SearchResultsFitEffect(
                state = state,
                onFitted = controller::resultsFitted,
                searchArea = { oldTown },
                viewportSize = { DpSize(412.dp, 915.dp) },
                fitBounds = { box, size ->
                    fits += RecordedFit(box, size, completed = true)
                },
            )
        }
        compose.waitForIdle()

        controller.onQueryChange("cafe", oldTown)
        controller.submit(oldTown)
        scope.advanceUntilIdle()
        compose.waitForIdle()

        // Overpass failed and Photon returned off-screen results, but marksRead is still false.
        assertFalse(controller.state.value.marksRead)
        assertEquals(0, fits.size)

        // mapMarked finds a tile badge in view -> listedScope becomes ThisArea, never zooms out to Elsewhere.
        val inViewMark =
            SearchResult(
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/9901",
                    name = "Tile Café",
                    point = GeoPoint(47.3721, 8.5441),
                    osm = OsmId(OsmType.Node, 9901),
                    source = PlaceSource.Map,
                ),
                inView = true,
            )
        scope.launch { controller.mapMarked("cafe", listOf(inViewMark)) }
        scope.advanceUntilIdle()
        compose.waitForIdle()
        assertEquals(SearchScope.ThisArea, controller.state.value.listedScope)
        assertNull(controller.state.value.resultsToFit)
        assertEquals(0, fits.size)

        // A second category search with empty marks in view fits Elsewhere once marksRead becomes true.
        controller.startEditing()
        controller.onQueryChange("bakery", oldTown)
        controller.submit(oldTown)
        scope.advanceUntilIdle()
        compose.waitForIdle()
        assertEquals(0, fits.size)

        scope.launch { controller.mapMarked("bakery", emptyList()) }
        scope.advanceUntilIdle()
        compose.waitUntil(5_000L) { fits.size == 1 }
        assertEquals("bakery", controller.state.value.fittedQuery)
    }

    @Test
    fun noIdleEverFitsElsewhereAfterMarksWaitLimit() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val overpassGate = CompletableDeferred<SourceAnswer<List<OfflinePlace>>>()
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ): SourceAnswer<List<PhotonPlace>> =
                    SourceAnswer.Answered(
                        if (within == null) listOf(offscreenCafe) else emptyList(),
                        "ph",
                    )

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(items = emptyList()), "p")

                override suspend fun overpassCategory(
                    category: SearchCategory,
                    area: SearchArea,
                ): SourceAnswer<List<OfflinePlace>> = overpassGate.await()
            }
        val controller =
            SearchController(
                search,
                InMemoryRecentSearchStore(),
                scope,
                debounce = ZERO,
                io = UnconfinedTestDispatcher(dispatcher.scheduler),
            )
        val idle = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        val fits = mutableListOf<RecordedFit>()

        compose.setContent {
            val state by controller.state.collectAsState()
            ListCategoryMarksEffect(
                controller = controller,
                state = state,
                idle = idle,
                hasPoiSources = true,
                wait = { withContext(dispatcher) { delay(it) } },
                readMarks = { null },
            )
            SearchResultsFitEffect(
                state = state,
                onFitted = controller::resultsFitted,
                searchArea = { oldTown },
                viewportSize = { DpSize(412.dp, 915.dp) },
                fitBounds = { box, size ->
                    fits += RecordedFit(box, size, completed = true)
                },
            )
        }
        compose.waitForIdle()

        controller.onQueryChange("cafe", oldTown)
        controller.submit(oldTown)
        scope.runCurrent()
        compose.waitForIdle()

        // While Overpass is still running, waiting beyond 3 s must not start the marks timeout yet.
        scope.advanceTimeBy(5_000L)
        scope.runCurrent()
        compose.waitForIdle()
        assertFalse(controller.state.value.marksRead)
        assertEquals(0, fits.size)

        // Last source finishes: countdown starts now, so before the 3 s limit it still waits.
        overpassGate.complete(SourceAnswer.Answered(emptyList(), "o"))
        scope.runCurrent()
        compose.waitForIdle()

        val limitMs = CATEGORY_MARKS_WAIT_LIMIT.inWholeMilliseconds
        scope.advanceTimeBy(limitMs - 100L)
        scope.runCurrent()
        compose.waitForIdle()
        assertFalse(controller.state.value.marksRead)
        assertEquals(0, fits.size)

        // Past the 3 s limit with no Idle ever: marksRead settles and the map fits Elsewhere.
        scope.advanceTimeBy(200L)
        scope.runCurrent()
        compose.waitUntil(5_000L) { fits.size == 1 }
        assertTrue(controller.state.value.marksRead)
        assertEquals("cafe", controller.state.value.fittedQuery)
    }

    @Test
    fun marksAfterOneSecondStopElsewhereFit() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ): SourceAnswer<List<PhotonPlace>> =
                    SourceAnswer.Answered(
                        if (within == null) listOf(offscreenCafe) else emptyList(),
                        "ph",
                    )

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(items = emptyList()), "p")

                override suspend fun overpassCategory(
                    category: SearchCategory,
                    area: SearchArea,
                ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Unreachable
            }
        val controller =
            SearchController(
                search,
                InMemoryRecentSearchStore(),
                scope,
                debounce = ZERO,
                io = UnconfinedTestDispatcher(dispatcher.scheduler),
            )
        val idle = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        var marks: List<SearchResult>? = null
        val fits = mutableListOf<RecordedFit>()

        compose.setContent {
            val state by controller.state.collectAsState()
            ListCategoryMarksEffect(
                controller = controller,
                state = state,
                idle = idle,
                hasPoiSources = true,
                wait = { withContext(dispatcher) { delay(it) } },
                readMarks = { marks },
            )
            SearchResultsFitEffect(
                state = state,
                onFitted = controller::resultsFitted,
                searchArea = { oldTown },
                viewportSize = { DpSize(412.dp, 915.dp) },
                fitBounds = { box, size ->
                    fits += RecordedFit(box, size, completed = true)
                },
            )
        }
        compose.waitForIdle()

        controller.onQueryChange("cafe", oldTown)
        controller.submit(oldTown)
        scope.runCurrent()
        compose.waitForIdle()

        scope.advanceTimeBy(1_000L)
        scope.runCurrent()
        compose.waitForIdle()
        assertEquals(0, fits.size)

        val inViewMark =
            SearchResult(
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/9902",
                    name = "Tile Café",
                    point = GeoPoint(47.3721, 8.5441),
                    osm = OsmId(OsmType.Node, 9902),
                    source = PlaceSource.Map,
                ),
                inView = true,
            )
        marks = listOf(inViewMark)
        assertTrue(idle.tryEmit(Unit))
        compose.waitUntil(5_000L) { controller.state.value.marksRead }
        compose.waitForIdle()

        assertEquals(SearchScope.ThisArea, controller.state.value.listedScope)
        assertEquals(0, fits.size)

        // Advancing past the 3 s limit must not fit Elsewhere once marks arrived at 1 s.
        scope.advanceTimeBy(CATEGORY_MARKS_WAIT_LIMIT.inWholeMilliseconds + 1_000L)
        scope.runCurrent()
        compose.waitForIdle()
        assertEquals(0, fits.size)
        assertEquals(SearchScope.ThisArea, controller.state.value.listedScope)
    }

    @Test
    fun marksAfterLimitUpdateListWithoutMovingCamera() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ): SourceAnswer<List<PhotonPlace>> =
                    SourceAnswer.Answered(
                        if (within == null) listOf(offscreenCafe) else emptyList(),
                        "ph",
                    )

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(items = emptyList()), "p")

                override suspend fun overpassCategory(
                    category: SearchCategory,
                    area: SearchArea,
                ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Unreachable
            }
        val controller =
            SearchController(
                search,
                InMemoryRecentSearchStore(),
                scope,
                debounce = ZERO,
                io = UnconfinedTestDispatcher(dispatcher.scheduler),
            )
        val idle = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        var marks: List<SearchResult>? = null
        val fits = mutableListOf<RecordedFit>()

        compose.setContent {
            val state by controller.state.collectAsState()
            ListCategoryMarksEffect(
                controller = controller,
                state = state,
                idle = idle,
                hasPoiSources = true,
                wait = { withContext(dispatcher) { delay(it) } },
                readMarks = { marks },
            )
            SearchResultsFitEffect(
                state = state,
                onFitted = controller::resultsFitted,
                searchArea = { oldTown },
                viewportSize = { DpSize(412.dp, 915.dp) },
                fitBounds = { box, size ->
                    fits += RecordedFit(box, size, completed = true)
                },
            )
        }
        compose.waitForIdle()

        controller.onQueryChange("cafe", oldTown)
        controller.submit(oldTown)
        scope.runCurrent()
        compose.waitForIdle()

        // Timeout expires at 3 s and fits Elsewhere once.
        scope.advanceTimeBy(CATEGORY_MARKS_WAIT_LIMIT.inWholeMilliseconds + 100L)
        scope.runCurrent()
        compose.waitUntil(5_000L) { fits.size == 1 }
        assertTrue(controller.state.value.marksRead)
        assertTrue(controller.state.value.fittedElsewhere)
        assertEquals(
            listOf("Café Bern"),
            controller.state.value.listed
                .map { it.place.title },
        )

        // Marks arriving after the limit still enter the list, while the camera stays where it fitted.
        val lateMark =
            SearchResult(
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/9903",
                    name = "Spätes Café",
                    point = GeoPoint(47.3721, 8.5441),
                    osm = OsmId(OsmType.Node, 9903),
                    source = PlaceSource.Map,
                ),
                inView = true,
            )
        marks = listOf(lateMark)
        assertTrue(idle.tryEmit(Unit))
        compose.waitUntil(5_000L) {
            controller.state.value.marked
                .isNotEmpty()
        }
        compose.waitForIdle()

        assertEquals(
            listOf("Café Bern", "Spätes Café"),
            controller.state.value.listed
                .map { it.place.title },
        )
        assertEquals(SearchScope.AreaFirst, controller.state.value.listedScope)
        assertEquals(1, fits.size)
    }

    @Test
    fun hangingMarkReadFitsElsewhereAfterLimitAndLateReadUpdatesListWithoutMovingCamera() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ): SourceAnswer<List<PhotonPlace>> =
                    SourceAnswer.Answered(
                        if (within == null) listOf(offscreenCafe) else emptyList(),
                        "ph",
                    )

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(items = emptyList()), "p")

                override suspend fun overpassCategory(
                    category: SearchCategory,
                    area: SearchArea,
                ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Unreachable
            }
        val controller =
            SearchController(
                search,
                InMemoryRecentSearchStore(),
                scope,
                debounce = ZERO,
                io = UnconfinedTestDispatcher(dispatcher.scheduler),
            )
        val idle = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        val readGate = CompletableDeferred<List<SearchResult>?>()
        val fits = mutableListOf<RecordedFit>()

        compose.setContent {
            val state by controller.state.collectAsState()
            ListCategoryMarksEffect(
                controller = controller,
                state = state,
                idle = idle,
                hasPoiSources = true,
                wait = { withContext(dispatcher) { delay(it) } },
                readMarks = { readGate.await() },
            )
            SearchResultsFitEffect(
                state = state,
                onFitted = controller::resultsFitted,
                searchArea = { oldTown },
                viewportSize = { DpSize(412.dp, 915.dp) },
                fitBounds = { box, size ->
                    fits += RecordedFit(box, size, completed = true)
                },
            )
        }
        compose.waitForIdle()

        controller.onQueryChange("cafe", oldTown)
        controller.submit(oldTown)
        scope.runCurrent()
        compose.waitForIdle()

        // Even while readMarks() hangs indefinitely, the 3 s limit runs once sources settle and fits Elsewhere.
        scope.advanceTimeBy(CATEGORY_MARKS_WAIT_LIMIT.inWholeMilliseconds + 100L)
        scope.runCurrent()
        compose.waitUntil(5_000L) { fits.size == 1 }
        assertTrue(controller.state.value.marksRead)
        assertTrue(controller.state.value.fittedElsewhere)

        // If the hanging read completes after the limit with in-view marks, they join the list without moving the camera.
        val lateMark =
            SearchResult(
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/9904",
                    name = "Hung Café",
                    point = GeoPoint(47.3721, 8.5441),
                    osm = OsmId(OsmType.Node, 9904),
                    source = PlaceSource.Map,
                ),
                inView = true,
            )
        readGate.complete(listOf(lateMark))
        scope.runCurrent()
        compose.waitUntil(5_000L) {
            controller.state.value.marked
                .isNotEmpty()
        }
        compose.waitForIdle()

        assertEquals(
            listOf("Café Bern", "Hung Café"),
            controller.state.value.listed
                .map { it.place.title },
        )
        assertEquals(SearchScope.AreaFirst, controller.state.value.listedScope)
        assertEquals(1, fits.size)
    }

    @Test
    fun slowOfflineCategoryPlacesAfterServersAndLimitFitInViewInsteadOfFarResults() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val offlineGate = CompletableDeferred<List<OfflinePlace>?>()
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ): SourceAnswer<List<PhotonPlace>> =
                    SourceAnswer.Answered(
                        if (within == null) listOf(offscreenCafe) else emptyList(),
                        "ph",
                    )

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(items = emptyList()), "p")

                override suspend fun overpassCategory(
                    category: SearchCategory,
                    area: SearchArea,
                ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Unreachable
            }
        val offline =
            object : OfflinePlaceSearch {
                override suspend fun search(
                    query: String,
                    area: SearchArea,
                ): List<OfflinePlace>? = null

                override suspend fun searchCategory(
                    tags: List<OsmTag>,
                    area: SearchArea,
                    requiredFacts: Map<String, Set<String>>,
                ): List<OfflinePlace>? = offlineGate.await()
            }
        val controller =
            SearchController(
                search,
                InMemoryRecentSearchStore(),
                scope,
                debounce = ZERO,
                offline = offline,
                io = UnconfinedTestDispatcher(dispatcher.scheduler),
            )
        val idle = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        val fits = mutableListOf<RecordedFit>()

        compose.setContent {
            val state by controller.state.collectAsState()
            ListCategoryMarksEffect(
                controller = controller,
                state = state,
                idle = idle,
                hasPoiSources = true,
                wait = { withContext(dispatcher) { delay(it) } },
                readMarks = { null },
            )
            SearchResultsFitEffect(
                state = state,
                onFitted = controller::resultsFitted,
                searchArea = { oldTown },
                viewportSize = { DpSize(412.dp, 915.dp) },
                fitBounds = { box, size ->
                    fits += RecordedFit(box, size, completed = true)
                },
            )
        }
        compose.waitForIdle()

        controller.onQueryChange("cafe", oldTown)
        controller.submit(oldTown)
        scope.runCurrent()
        compose.waitForIdle()

        // Servers have finished, but downloaded regions are still searching past the 3 s limit.
        // Neither marksRead nor the Elsewhere fit may fire yet.
        scope.advanceTimeBy(CATEGORY_MARKS_WAIT_LIMIT.inWholeMilliseconds + 1_000L)
        scope.runCurrent()
        compose.waitForIdle()
        assertEquals(SourceState.Loading, controller.state.value.offlineMaps)
        assertFalse(controller.state.value.marksRead)
        assertEquals(0, fits.size)

        // Offline region places arrive after the 3 s limit -> listed in This area and fitted in view, not Bern.
        val localCafe =
            OfflinePlace(
                name = "Region Café",
                osm = OsmId(OsmType.Node, 9910),
                key = "amenity",
                value = "cafe",
                category = "Café",
                point = GeoPoint(47.3720, 8.5440),
            )
        offlineGate.complete(listOf(localCafe))
        scope.runCurrent()
        compose.waitUntil(5_000L) { fits.size == 1 }
        assertEquals(SourceState.Answered, controller.state.value.offlineMaps)
        assertEquals(SearchScope.ThisArea, controller.state.value.listedScope)
        assertEquals(
            listOf("Region Café"),
            controller.state.value.listed
                .map { it.place.title },
        )
        assertTrue(fits.single().box.north > 47.3 && fits.single().box.east > 8.5)
    }

    @Test
    fun slowOfflineCategoryPlacesWithNoPoiSourcesStillWaitToFitInView() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val offlineGate = CompletableDeferred<List<OfflinePlace>?>()
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ): SourceAnswer<List<PhotonPlace>> =
                    SourceAnswer.Answered(
                        if (within == null) listOf(offscreenCafe) else emptyList(),
                        "ph",
                    )

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(items = emptyList()), "p")

                override suspend fun overpassCategory(
                    category: SearchCategory,
                    area: SearchArea,
                ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Unreachable
            }
        val offline =
            object : OfflinePlaceSearch {
                override suspend fun search(
                    query: String,
                    area: SearchArea,
                ): List<OfflinePlace>? = null

                override suspend fun searchCategory(
                    tags: List<OsmTag>,
                    area: SearchArea,
                    requiredFacts: Map<String, Set<String>>,
                ): List<OfflinePlace>? = offlineGate.await()
            }
        val controller =
            SearchController(
                search,
                InMemoryRecentSearchStore(),
                scope,
                debounce = ZERO,
                offline = offline,
                io = UnconfinedTestDispatcher(dispatcher.scheduler),
            )
        val idle = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        val fits = mutableListOf<RecordedFit>()

        compose.setContent {
            val state by controller.state.collectAsState()
            ListCategoryMarksEffect(
                controller = controller,
                state = state,
                idle = idle,
                hasPoiSources = false,
                wait = { withContext(dispatcher) { delay(it) } },
                readMarks = { null },
            )
            SearchResultsFitEffect(
                state = state,
                onFitted = controller::resultsFitted,
                searchArea = { oldTown },
                viewportSize = { DpSize(412.dp, 915.dp) },
                fitBounds = { box, size ->
                    fits += RecordedFit(box, size, completed = true)
                },
            )
        }
        compose.waitForIdle()

        controller.onQueryChange("cafe", oldTown)
        controller.submit(oldTown)
        scope.runCurrent()
        compose.waitForIdle()

        // Even when marksRead settles immediately (hasPoiSources = false), waitingOnCategory waits for offlineMaps.
        scope.advanceTimeBy(CATEGORY_MARKS_WAIT_LIMIT.inWholeMilliseconds + 1_000L)
        scope.runCurrent()
        compose.waitForIdle()
        assertEquals(0, fits.size)

        val localCafe =
            OfflinePlace(
                name = "Region Café",
                osm = OsmId(OsmType.Node, 9911),
                key = "amenity",
                value = "cafe",
                category = "Café",
                point = GeoPoint(47.3720, 8.5440),
            )
        offlineGate.complete(listOf(localCafe))
        scope.runCurrent()
        compose.waitUntil(5_000L) { fits.size == 1 }
        assertEquals(SearchScope.ThisArea, controller.state.value.listedScope)
        assertTrue(fits.single().box.north > 47.3 && fits.single().box.east > 8.5)
    }

    @Test
    fun emptyOfflineCategoryPlacesPastLimitStartMarksTimerAndFitElsewhere() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val emptyOfflineGate = CompletableDeferred<List<OfflinePlace>?>()
        val search =
            object : PlaceSearch {
                override suspend fun photon(
                    query: String,
                    area: SearchArea,
                    within: GeoBox?,
                ): SourceAnswer<List<PhotonPlace>> =
                    SourceAnswer.Answered(
                        if (within == null) listOf(offscreenCafe) else emptyList(),
                        "ph",
                    )

                override suspend fun pinakes(
                    query: String,
                    area: SearchArea,
                    viewer: String?,
                    within: GeoBox?,
                    filters: SearchFilters,
                ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(items = emptyList()), "p")

                override suspend fun overpassCategory(
                    category: SearchCategory,
                    area: SearchArea,
                ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Unreachable
            }
        val offlineEmptySearch =
            object : OfflinePlaceSearch {
                override suspend fun search(
                    query: String,
                    area: SearchArea,
                ): List<OfflinePlace>? = null

                override suspend fun searchCategory(
                    tags: List<OsmTag>,
                    area: SearchArea,
                    requiredFacts: Map<String, Set<String>>,
                ): List<OfflinePlace>? = emptyOfflineGate.await()
            }
        val controller =
            SearchController(
                search,
                InMemoryRecentSearchStore(),
                scope,
                debounce = ZERO,
                offline = offlineEmptySearch,
                io = UnconfinedTestDispatcher(dispatcher.scheduler),
            )
        val idle = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
        val fits = mutableListOf<RecordedFit>()
        compose.setContent {
            val state by controller.state.collectAsState()
            ListCategoryMarksEffect(
                controller = controller,
                state = state,
                idle = idle,
                hasPoiSources = true,
                wait = { withContext(dispatcher) { delay(it) } },
                readMarks = { null },
            )
            SearchResultsFitEffect(
                state = state,
                onFitted = controller::resultsFitted,
                searchArea = { oldTown },
                viewportSize = { DpSize(412.dp, 915.dp) },
                fitBounds = { box, size ->
                    fits += RecordedFit(box, size, completed = true)
                },
            )
        }
        compose.waitForIdle()
        controller.onQueryChange("bakery", oldTown)
        controller.submit(oldTown)
        scope.runCurrent()
        compose.waitForIdle()
        scope.advanceTimeBy(CATEGORY_MARKS_WAIT_LIMIT.inWholeMilliseconds + 1_000L)
        scope.runCurrent()
        assertEquals(0, fits.size)

        emptyOfflineGate.complete(emptyList())
        scope.runCurrent()
        compose.waitForIdle()
        assertEquals(SourceState.Answered, controller.state.value.offlineMaps)
        assertEquals(0, fits.size)
        scope.advanceTimeBy(CATEGORY_MARKS_WAIT_LIMIT.inWholeMilliseconds + 100L)
        scope.runCurrent()
        compose.waitUntil(5_000L) { fits.size == 1 }
        assertTrue(controller.state.value.marksRead)
        assertTrue(fits.single().box.south < 47.0)
    }
}
