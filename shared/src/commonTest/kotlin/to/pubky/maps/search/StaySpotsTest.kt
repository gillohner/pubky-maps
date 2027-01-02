package to.pubky.maps.search

import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.place.FakePlaceData
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.MapPlace
import to.pubky.maps.place.MapPlacesPage
import to.pubky.maps.place.PlaceData
import to.pubky.maps.place.PlacePhoto
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.ResourceView
import to.pubky.maps.write.SleptLevel
import to.pubky.maps.write.SleptQuiet
import to.pubky.maps.write.SleptSurroundings
import to.pubky.maps.write.formatSleptHerePost
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StaySpotsTest {
    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    private fun stay(
        uri: String,
        night: String = "2026-12-30",
        rating: Int = 8,
        indexedAt: Long = 1_798_000_000_000,
        photo: String? = null,
        quiet: SleptQuiet? = SleptQuiet.Quiet,
        level: SleptLevel? = null,
    ) = PlacePost(
        uri = uri,
        author = "author1",
        kind = "short",
        content = formatSleptHerePost(kotlinx.datetime.LocalDate.parse(night), rating = rating, quiet = quiet, level = level),
        indexedAt = indexedAt,
        images = listOfNotNull(photo?.let { PlacePhoto("author1", url = "$it/main", thumbnailUrl = "$it/feed") }),
    )

    private fun note(
        uri: String,
        text: String,
    ) = PlacePost(uri = uri, author = "author2", kind = "short", content = text, indexedAt = 1_798_000_000_000, images = emptyList())

    /** Pubky place data with [places] in every box, Nexus views of them and their [replies] and [embeds]. */
    private class SpotData(
        val places: List<MapPlace>,
        val replies: Map<String, List<PlacePost>> = emptyMap(),
        val embeds: Map<String, List<PlacePost>> = emptyMap(),
        val pinakesDown: Boolean = false,
        val nexusDown: Boolean = false,
    ) : PlaceData by FakePlaceData() {
        val askedViews = ArrayList<List<String>>()
        val askedPosts = ArrayList<Pair<String, Boolean>>()

        override suspend fun placesIn(
            bbox: GeoBox,
            cursor: String?,
        ): SourceAnswer<MapPlacesPage> =
            if (pinakesDown) SourceAnswer.Unreachable else SourceAnswer.Answered(MapPlacesPage(places, null), "p")

        override suspend fun views(
            uris: List<String>,
            viewer: String?,
        ): SourceAnswer<List<ResourceView>> {
            askedViews += uris
            if (nexusDown) return SourceAnswer.Unreachable
            return SourceAnswer.Answered(
                uris.map { uri ->
                    ResourceView(
                        id = "id-$uri",
                        uri = uri,
                        tags = emptyList(),
                        replies = replies[uri].orEmpty().size,
                        embeds = embeds[uri].orEmpty().size,
                    )
                },
                "n",
            )
        }

        override suspend fun posts(
            resourceId: String,
            embeds: Boolean,
            skip: Int,
            limit: Int,
        ): SourceAnswer<List<PlacePost>> {
            askedPosts += resourceId to embeds
            val uri = resourceId.removePrefix("id-")
            val all = if (embeds) this.embeds[uri] else replies[uri]
            return SourceAnswer.Answered(all.orEmpty().take(limit), "n")
        }
    }

    private fun geoPlace(
        uri: String,
        lat: Double,
        lon: Double,
    ) = MapPlace(uri, name = "$lat, $lon", lat = lat, lon = lon, type = "Place", category = null, typePath = listOf("Thing", "Place"))

    @Test
    fun onlyBareGeoSpotsWithAStayAsTheAppWritesItAreStaySpots() =
        runTest {
            // A box in the Blue Mountains, west of Sydney.
            val box = GeoBox(west = 150.2, south = -33.8, east = 150.4, north = -33.6)
            val staySpot = "geo:-33.711,150.312"
            val noteSpot = "geo:-33.72,150.3"
            val silentSpot = "geo:-33.7,150.35"
            val named = "geo:-33.71,150.31?q=Cafe"
            val outside = "geo:-33.9,151.2"
            val cafe = "https://www.openstreetmap.org/node/1"
            val data =
                SpotData(
                    places =
                        listOf(
                            geoPlace(cafe, -33.71, 150.31),
                            geoPlace(staySpot, -33.711, 150.312),
                            geoPlace(noteSpot, -33.72, 150.3),
                            geoPlace(silentSpot, -33.7, 150.35),
                            geoPlace(named, -33.71, 150.31),
                            geoPlace(outside, -33.9, 151.2),
                        ),
                    replies =
                        mapOf(
                            staySpot to listOf(stay("pubky://a/1"), note("pubky://b/2", "Nice view"), stay("pubky://c/3", "2026-11-02")),
                            noteSpot to listOf(note("pubky://d/4", "Slept here, quiet night")),
                            named to listOf(stay("pubky://e/5")),
                        ),
                    embeds = mapOf(staySpot to listOf(stay("pubky://a/1"), stay("pubky://f/6"))),
                )

            val spots = assertNotNull(PubkyStaySpots { data }.spotsIn(box))

            assertEquals(listOf(staySpot), spots.map { it.uri })
            val spot = spots.single()
            assertEquals(STAY_SPOT_NAME, spot.name)
            // Three stays: one reply, one more reply and a photo post; the reply that is also an embed once.
            assertEquals(3, spot.stay?.count)
            assertEquals(GeoPoint(-33.711, 150.312), spot.point)
            // Only the bare `geo:` points inside the box are asked of Nexus; a silent spot's streams are not read.
            assertEquals(listOf(listOf(staySpot, noteSpot, silentSpot)), data.askedViews)
            assertTrue(data.askedPosts.none { it.first == "id-$silentSpot" })
        }

    @Test
    fun atMostTenSpotsAreReadAndServersThatDoNotAnswerLeaveSpotsOut() =
        runTest {
            // Around Tokyo: twelve spots with a stay each.
            val box = GeoBox(west = 139.0, south = 35.0, east = 140.0, north = 36.0)
            val uris = (0 until 12).map { "geo:35.${10 + it},139.7" }
            val places = uris.mapIndexed { i, uri -> geoPlace(uri, 35.0 + (10 + i) / 100.0, 139.7) }
            val replies = uris.associateWith { listOf(stay("pubky://x/$it")) }

            val data = SpotData(places, replies)
            val spots = assertNotNull(PubkyStaySpots { data }.spotsIn(box))
            assertEquals(STAY_SPOTS_CHECKED, spots.size)
            assertEquals(uris.take(STAY_SPOTS_CHECKED), spots.map { it.uri })
            assertEquals(spots.map { it.rank }.sorted(), spots.map { it.rank })

            // Not read is not "none there": a filter only stays can pass says so.
            assertNull(PubkyStaySpots { SpotData(places, replies, pinakesDown = true) }.spotsIn(box))
            assertNull(PubkyStaySpots { SpotData(places, replies, nexusDown = true) }.spotsIn(box))
            assertEquals(emptyList(), PubkyStaySpots { SpotData(emptyList(), replies) }.spotsIn(box))
            val failing =
                object : PlaceData by FakePlaceData() {
                    override suspend fun placesIn(
                        bbox: GeoBox,
                        cursor: String?,
                    ): SourceAnswer<MapPlacesPage> = throw IllegalStateException("broken answer")
                }
            assertNull(PubkyStaySpots { failing }.spotsIn(box))
        }

    /** Pinakes with one campsite card in São Paulo's view, Photon with none. */
    private class OvernightSearch : PlaceSearch {
        val campsite =
            PinakesPlace(
                uri = "https://www.openstreetmap.org/node/77",
                name = "Camping Represa",
                point = GeoPoint(-23.55, -46.64),
                type = "Campground",
                osm = null,
                collections = 0,
                rank = 0,
                typePath = listOf("Thing", "Place", "CivicStructure", "Campground"),
            )

        override suspend fun photon(
            query: String,
            area: SearchArea,
            within: GeoBox?,
        ): SourceAnswer<List<PhotonPlace>> = SourceAnswer.Answered(emptyList(), "p")

        override suspend fun pinakes(
            query: String,
            area: SearchArea,
            viewer: String?,
            within: GeoBox?,
            filters: SearchFilters,
        ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(listOf(campsite)), "k")
    }

    @Test
    fun anOvernightSearchListsTheStaySpotsInViewAndACafeSearchAsksNone() =
        runTest {
            val view = GeoBox(west = -46.7, south = -23.6, east = -46.6, north = -23.5)
            val area = SearchArea(centre = GeoPoint(-23.55, -46.65), zoom = 13.0, halfDiagonalMeters = 7_000.0, view = view)
            val spot =
                PinakesPlace(
                    uri = "geo:-23.561,-46.655",
                    name = STAY_SPOT_NAME,
                    point = GeoPoint(-23.561, -46.655),
                    type = null,
                    osm = null,
                    collections = 0,
                    rank = 10_000,
                    stay = StaySummary(count = 2, lastNight = kotlinx.datetime.LocalDate(2026, 12, 30)),
                )
            val asked = ArrayList<GeoBox>()
            val c =
                SearchController(
                    OvernightSearch(),
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                    staySpots = { box -> listOf(spot).also { asked += box } },
                )
            c.startEditing()
            c.onQueryChange("overnight", area)
            c.submit(area)
            advanceUntilIdle()

            assertEquals(listOf(view), asked)
            val row =
                c.state.value.listed
                    .single { it.place.uri == spot.uri }
            assertEquals(STAY_SPOT_NAME, row.place.title)
            assertEquals("2 stays", row.place.category)
            assertEquals(PlaceKind.StaySpot, row.kind)
            assertEquals(PlaceSource.Pinakes, row.place.source)
            assertTrue(
                c.state.value.listed
                    .any { it.place.title == "Camping Represa" },
            )

            // A stay spot says nothing of fees: Free leaves it out, as any site that does not say.
            c.toggleOvernightFilter(OvernightFilter.Free)
            assertTrue(
                c.state.value.listed
                    .none { it.place.uri == spot.uri },
            )

            c.onQueryChange("cafe", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(1, asked.size)
        }

    @Test
    fun aSlowNexusHoldsBackNoPinakesRowAndASpotPinakesListedStaysOneRow() =
        runTest {
            val view = GeoBox(west = 36.7, south = -1.4, east = 36.9, north = -1.2)
            val area = SearchArea(centre = GeoPoint(-1.29, 36.82), zoom = 13.0, halfDiagonalMeters = 7_000.0, view = view)
            val listedSpot = "geo:-1.3,36.8"
            val newSpot = "geo:-1.31,36.79"

            fun spot(uri: String) =
                PinakesPlace(
                    uri = uri,
                    name = STAY_SPOT_NAME,
                    point =
                        requireNotNull(
                            to.pubky.maps.write
                                .geoLinkPoint(uri),
                        ),
                    type = null,
                    osm = null,
                    collections = 0,
                    rank = 10_000,
                    stay = StaySummary(count = 1, lastNight = kotlinx.datetime.LocalDate(2026, 12, 30)),
                )
            val search =
                object : PlaceSearch by OvernightSearch() {
                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> {
                        // Pinakes already lists one spot, under the name its card has.
                        val card = spot(listedSpot).copy(name = "-1.3, 36.8", stay = null, rank = 0)
                        return SourceAnswer.Answered(PinakesAnswer(listOf(card)), "k")
                    }
                }
            val release = kotlinx.coroutines.CompletableDeferred<Unit>()
            val c =
                SearchController(
                    search,
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                    staySpots = {
                        release.await()
                        listOf(spot(listedSpot), spot(newSpot))
                    },
                )
            c.startEditing()
            c.onQueryChange("overnight", area)
            c.submit(area)
            // Less than the spots' budget: they are still being read.
            advanceTimeBy(2_000)
            assertEquals(
                listOf(listedSpot),
                c.state.value.listed
                    .map { it.place.uri },
            )

            release.complete(Unit)
            advanceUntilIdle()
            val uris =
                c.state.value.listed
                    .map { it.place.uri }
            assertEquals(setOf(listedSpot, newSpot), uris.toSet())
            assertEquals(uris.distinct(), uris)
        }

    @Test
    fun aSpotPinakesListsItselfIsOneRowWithItsStaysAndQuietKeepsIt() =
        runTest {
            // Around Nairobi: Pinakes lists one of the two spots itself, in view or only near the centre.
            val view = GeoBox(west = 36.7, south = -1.4, east = 36.9, north = -1.2)
            val area = SearchArea(centre = GeoPoint(-1.29, 36.82), zoom = 13.0, halfDiagonalMeters = 7_000.0, view = view)
            val listedSpot = "geo:-1.3,36.8"
            val noisySpot = "geo:-1.31,36.79"

            fun spot(
                uri: String,
                quiet: SleptQuiet,
            ) = staySpot(
                requireNotNull(
                    to.pubky.maps.write
                        .geoLinkPoint(uri),
                ),
            ).copy(uri = uri, stay = StaySummary(count = 2, lastNight = kotlinx.datetime.LocalDate(2026, 12, 30), quiet = quiet))
            // A card Pinakes gave no name keeps the stays' one.
            for ((nearOnly, name) in listOf(false to "Lay-by Ngong", true to "Lay-by Ngong", true to null)) {
                val search =
                    object : PlaceSearch by OvernightSearch() {
                        override suspend fun pinakes(
                            query: String,
                            area: SearchArea,
                            viewer: String?,
                            within: GeoBox?,
                            filters: SearchFilters,
                        ): SourceAnswer<PinakesAnswer> {
                            val card = spot(listedSpot, SleptQuiet.Quiet).copy(name = name, stay = null, rank = 0)
                            val listed = if (nearOnly && within != null) emptyList() else listOf(card)
                            return SourceAnswer.Answered(PinakesAnswer(listed), "k")
                        }
                    }
                val c =
                    SearchController(
                        search,
                        InMemoryRecentSearchStore(),
                        this,
                        io = UnconfinedTestDispatcher(testScheduler),
                        staySpots = { listOf(spot(listedSpot, SleptQuiet.Quiet), spot(noisySpot, SleptQuiet.Noisy)) },
                    )
                c.startEditing()
                c.onQueryChange("overnight", area)
                c.submit(area)
                advanceUntilIdle()
                val uris =
                    c.state.value.listed
                        .map { it.place.uri }
                assertEquals(setOf(listedSpot, noisySpot), uris.toSet(), "near only: $nearOnly")
                assertEquals(uris.distinct(), uris)
                val listed =
                    c.state.value.listed
                        .single { it.place.uri == listedSpot }
                // Pinakes' own card, with what its stays say: its name, the stays' kind, count and quiet.
                assertEquals(name ?: STAY_SPOT_NAME, listed.place.name, "near only: $nearOnly")
                assertEquals(PlaceKind.StaySpot, listed.kind)
                assertEquals("2 stays", listed.place.category)
                assertEquals(SleptQuiet.Quiet, listed.stay?.quiet)

                c.toggleOvernightFilter(OvernightFilter.Quiet)
                assertEquals(
                    listOf(listedSpot),
                    c.state.value.listed
                        .map { it.place.uri },
                    "near only: $nearOnly",
                )
                c.toggleOvernightFilter(OvernightFilter.Quiet)
                assertEquals(
                    setOf(listedSpot, noisySpot),
                    c.state.value.listed
                        .map { it.place.uri }
                        .toSet(),
                )
            }
        }

    @Test
    fun quietWithStaysNotReadSaysItNeedsAConnectionAlsoOverCachedOverpassRows() =
        runTest {
            // Around Bangkok, no connection: Photon and Pinakes fail, Overpass answers from its cache.
            val view = GeoBox(west = 100.4, south = 13.6, east = 100.7, north = 13.9)
            val area = SearchArea(centre = GeoPoint(13.75, 100.5), zoom = 13.0, halfDiagonalMeters = 7_000.0, view = view)
            val site =
                OfflinePlace(
                    name = "ลานกางเต็นท์ริมน้ำ",
                    osm =
                        to.pubky.maps.links
                            .OsmId(to.pubky.maps.links.OsmType.Node, 41),
                    key = "tourism",
                    value = "camp_site",
                    category = "Campsite",
                    point = GeoPoint(13.76, 100.51),
                    facts = mapOf("tourism" to "camp_site"),
                )
            val cached =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ): SourceAnswer<List<PhotonPlace>> = SourceAnswer.Unreachable

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> = SourceAnswer.Unreachable

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Answered(listOf(site), "o")
                }

            fun quietLine(spots: StaySpotSource): String? {
                val c =
                    SearchController(
                        cached,
                        InMemoryRecentSearchStore(),
                        this,
                        io = UnconfinedTestDispatcher(testScheduler),
                        staySpots = spots,
                    )
                c.startEditing()
                c.onQueryChange("overnight", area)
                c.submit(area)
                testScheduler.advanceUntilIdle()
                assertFalse(c.state.value.offline)
                assertEquals(
                    listOf(site.name),
                    c.state.value.listed
                        .map { it.place.name },
                )
                c.toggleOvernightFilter(OvernightFilter.Quiet)
                testScheduler.advanceUntilIdle()
                assertEquals(emptyList(), c.state.value.listed)
                return statusLine(c.state.value)
            }
            assertEquals("Quiet comes from stays on Pubky, which need a connection", quietLine { null })
            // Stays read, none of them quiet: then nothing here matches.
            assertEquals("No overnight places match Quiet", quietLine { emptyList() })
        }

    @Test
    fun staySpotCountsReadInWords() {
        assertEquals("1 stay", staySpotCountLabel(1))
        assertEquals("4 stays", staySpotCountLabel(4))
    }

    /** Pinakes, Photon and Overpass answer nothing in view: a place without any campsite, where a stay spot matters. */
    private class EmptySearch : PlaceSearch {
        override suspend fun photon(
            query: String,
            area: SearchArea,
            within: GeoBox?,
        ): SourceAnswer<List<PhotonPlace>> = SourceAnswer.Answered(emptyList(), "p")

        override suspend fun pinakes(
            query: String,
            area: SearchArea,
            viewer: String?,
            within: GeoBox?,
            filters: SearchFilters,
        ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(emptyList()), "k")

        override suspend fun overpassCategory(
            category: SearchCategory,
            area: SearchArea,
        ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Answered(emptyList(), "o")
    }

    private fun staySpot(point: GeoPoint) =
        PinakesPlace(
            uri = "geo:${point.lat},${point.lon}",
            name = STAY_SPOT_NAME,
            point = point,
            type = null,
            osm = null,
            collections = 0,
            rank = 10_000,
            stay = StaySummary(count = 1, lastNight = kotlinx.datetime.LocalDate(2026, 12, 30)),
        )

    // Around Berlin and, for a second view, Dubai.
    private val berlinView = GeoBox(west = 13.3, south = 52.45, east = 13.5, north = 52.55)
    private val berlin = SearchArea(centre = GeoPoint(52.5, 13.4), zoom = 13.0, halfDiagonalMeters = 7_000.0, view = berlinView)
    private val dubaiView = GeoBox(west = 55.2, south = 25.1, east = 55.4, north = 25.3)
    private val dubai = SearchArea(centre = GeoPoint(25.2, 55.3), zoom = 13.0, halfDiagonalMeters = 7_000.0, view = dubaiView)

    @Test
    fun anEmptyViewSaysNothingFoundOnlyOnceTheSpotsAreReadAndThenListsTheSpot() =
        runTest {
            val gate = kotlinx.coroutines.CompletableDeferred<List<PinakesPlace>>()
            val c =
                SearchController(
                    EmptySearch(),
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                    staySpots = { gate.await() },
                )
            c.startEditing()
            c.onQueryChange("overnight", berlin)
            c.submit(berlin)
            advanceTimeBy(2_000)
            val reading = c.state.value
            assertTrue(reading.listed.isEmpty())
            assertTrue(reading.searching)
            assertTrue(reading.sourcesSettled)
            assertNull(statusLine(reading))

            gate.complete(listOf(staySpot(GeoPoint(52.51, 13.41))))
            advanceTimeBy(1)
            val read = c.state.value
            assertFalse(read.searching)
            assertEquals(listOf("geo:52.51,13.41"), read.listed.map { it.place.uri })
        }

    @Test
    fun spotsThatCannotBeReadEndTheSearchWithNothingFoundAndNoLineOfTheirOwn() =
        runTest {
            lateinit var failedSearch: SearchController

            fun searchWith(source: StaySpotSource) {
                val c =
                    SearchController(
                        EmptySearch(),
                        InMemoryRecentSearchStore(),
                        this,
                        io = UnconfinedTestDispatcher(testScheduler),
                        staySpots = source,
                    )
                c.startEditing()
                c.onQueryChange("overnight", berlin)
                c.submit(berlin)
                failedSearch = c
            }
            searchWith { throw IllegalStateException("Nexus down") }
            advanceUntilIdle()
            val failed = failedSearch.state.value
            // A server that never answers: the search ends by itself within the spots' budget.
            val start = testScheduler.currentTime
            val hanging =
                SearchController(
                    EmptySearch(),
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                    staySpots = { kotlinx.coroutines.awaitCancellation() },
                )
            hanging.startEditing()
            hanging.onQueryChange("overnight", berlin)
            hanging.submit(berlin)
            advanceTimeBy(SearchController.STAY_SPOTS_BUDGET.inWholeMilliseconds - 1_000)
            assertTrue(hanging.state.value.searching)
            advanceUntilIdle()
            assertTrue(testScheduler.currentTime - start <= SearchController.STAY_SPOTS_BUDGET.inWholeMilliseconds + 1_000)
            for (state in listOf(failed, hanging.state.value)) {
                assertFalse(state.searching)
                assertTrue(state.listed.isEmpty())
                // The same line as with no spot source at all.
                assertEquals(statusLine(state.copy(staySpots = SourceState.Idle)), assertNotNull(statusLine(state)))
            }
        }

    @Test
    fun aNewSearchWhileTheSpotsAreReadGetsNoneOfTheOldOnes() =
        runTest {
            val berlinGate = kotlinx.coroutines.CompletableDeferred<Unit>()
            val c =
                SearchController(
                    EmptySearch(),
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                    staySpots = { box ->
                        if (box == berlinView) {
                            berlinGate.await()
                            listOf(staySpot(GeoPoint(52.51, 13.41)))
                        } else {
                            listOf(staySpot(GeoPoint(25.21, 55.31)))
                        }
                    },
                )
            c.startEditing()
            c.onQueryChange("overnight", berlin)
            c.submit(berlin)
            advanceTimeBy(2_000)
            c.mapMovedByUser()
            c.searchThisArea(dubai)
            advanceTimeBy(2_000)
            berlinGate.complete(Unit)
            advanceUntilIdle()
            assertEquals(
                listOf("geo:25.21,55.31"),
                c.state.value.listed
                    .map { it.place.uri },
            )
            assertFalse(c.state.value.searching)
        }

    @Test
    fun aFilterThatLeavesEverySpotOutAsksNoneUntilTheLastSuchFilterComesOff() =
        runTest {
            val asked = ArrayList<GeoBox>()
            val c =
                SearchController(
                    EmptySearch(),
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                    staySpots = { box -> listOf(staySpot(GeoPoint(52.51, 13.41))).also { asked += box } },
                )
            c.startEditing()
            c.onQueryChange("overnight", berlin)
            c.toggleOvernightFilter(OvernightFilter.Free)
            c.toggleOvernightFilter(OvernightFilter.Showers)
            c.submit(berlin)
            advanceUntilIdle()
            assertTrue(c.state.value.filters.overnight.free)
            assertEquals(emptyList(), asked)
            assertFalse(c.state.value.searching)

            // No campsites keeps a stay spot: taking Free off still leaves Showers, which leaves it out.
            c.toggleOvernightFilter(OvernightFilter.NoCampsites)
            c.toggleOvernightFilter(OvernightFilter.Free)
            advanceUntilIdle()
            assertEquals(emptyList(), asked)

            c.toggleOvernightFilter(OvernightFilter.Showers)
            advanceUntilIdle()
            assertEquals(listOf(berlinView), asked)
            assertEquals(
                listOf("geo:52.51,13.41"),
                c.state.value.listed
                    .map { it.place.uri },
            )
            assertFalse(c.state.value.searching)

            // Asked once per search: a filter on and off again lists the spots already read.
            c.toggleOvernightFilter(OvernightFilter.Dogs)
            c.toggleOvernightFilter(OvernightFilter.Dogs)
            advanceUntilIdle()
            assertEquals(1, asked.size)

            // Clearing every filter asks as well.
            c.onQueryChange("campsite", berlin)
            c.toggleOvernightFilter(OvernightFilter.OpenNow)
            c.submit(berlin)
            advanceUntilIdle()
            assertEquals(1, asked.size)
            c.clearOvernightFilters()
            advanceUntilIdle()
            assertEquals(2, asked.size)
        }

    @Test
    fun aCardTheUserChoseStaysWhenTheSpotsCome() =
        runTest {
            val gate = kotlinx.coroutines.CompletableDeferred<List<PinakesPlace>>()
            val search = OvernightSearch()
            val c =
                SearchController(
                    search,
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                    staySpots = { gate.await() },
                )
            val view = GeoBox(west = -46.7, south = -23.6, east = -46.6, north = -23.5)
            val area = SearchArea(centre = GeoPoint(-23.55, -46.65), zoom = 13.0, halfDiagonalMeters = 7_000.0, view = view)
            c.searchOvernight(area)
            advanceTimeBy(2_000)
            val campsite =
                c.state.value.listed
                    .single { it.place.title == "Camping Represa" }
            c.focusOvernightResult(campsite)
            // A spot nearer the centre than the campsite.
            gate.complete(listOf(staySpot(GeoPoint(-23.5501, -46.6501))))
            advanceUntilIdle()
            assertEquals(2, c.state.value.listed.size)
            assertEquals(
                campsite.place.uri,
                c.state.value.chosenOvernightResult
                    ?.place
                    ?.uri,
            )
            assertEquals(
                campsite.place.uri,
                c.state.value.focusedOvernightResult
                    ?.place
                    ?.uri,
            )
        }

    @Test
    fun unchosenFirstCardStaysShownWhenALateNearerStaySpotArrives() =
        runTest {
            val gate = kotlinx.coroutines.CompletableDeferred<List<PinakesPlace>>()
            val search = OvernightSearch()
            val c =
                SearchController(
                    search,
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                    staySpots = { gate.await() },
                )
            val view = GeoBox(west = -46.7, south = -23.6, east = -46.6, north = -23.5)
            val area = SearchArea(centre = GeoPoint(-23.55, -46.65), zoom = 13.0, halfDiagonalMeters = 7_000.0, view = view)
            c.searchOvernight(area)
            advanceTimeBy(2_000)
            val campsite =
                c.state.value.listed
                    .single { it.place.title == "Camping Represa" }
            assertNull(c.state.value.chosenOvernightResult)
            assertEquals(
                campsite.place.uri,
                c.state.value.focusedOvernightResult
                    ?.place
                    ?.uri,
            )

            // A stay spot nearer the centre arrives later and moves to index 0 of the list.
            val nearerStay = staySpot(GeoPoint(-23.5501, -46.6501))
            gate.complete(listOf(nearerStay))
            advanceUntilIdle()
            assertEquals(2, c.state.value.listed.size)
            assertEquals(
                nearerStay.uri,
                c.state.value.listed
                    .first()
                    .place.uri,
            )
            assertEquals(
                campsite.place.uri,
                c.state.value.focusedOvernightResult
                    ?.place
                    ?.uri,
            )
            assertNull(c.state.value.chosenOvernightResult)
            assertNull(c.state.value.overnightFocusToMove)
        }

    @Test
    fun spotsAskedWhenAFilterComesOffSearchFromTheTapAndAddNothingToTheNextSearch() =
        runTest {
            val berlinGate = kotlinx.coroutines.CompletableDeferred<Unit>()
            val c =
                SearchController(
                    EmptySearch(),
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                    staySpots = { box ->
                        if (box == berlinView) {
                            berlinGate.await()
                            listOf(staySpot(GeoPoint(52.51, 13.41)))
                        } else {
                            listOf(staySpot(GeoPoint(25.21, 55.31)))
                        }
                    },
                )
            c.startEditing()
            c.onQueryChange("overnight", berlin)
            c.toggleOvernightFilter(OvernightFilter.Water)
            c.submit(berlin)
            advanceUntilIdle()
            assertNotNull(statusLine(c.state.value))

            c.toggleOvernightFilter(OvernightFilter.Water)
            // At once, before the spots are read: no "nothing found" in between.
            assertTrue(c.state.value.searching)
            assertNull(statusLine(c.state.value))

            c.mapMovedByUser()
            c.searchThisArea(dubai)
            advanceTimeBy(2_000)
            berlinGate.complete(Unit)
            advanceUntilIdle()
            assertEquals(
                listOf("geo:25.21,55.31"),
                c.state.value.listed
                    .map { it.place.uri },
            )
            assertFalse(c.state.value.searching)
        }

    @Test
    fun aStaySpotCarriesItsStaysStarsNewestNightAndNewestPhoto() =
        runTest {
            // A lay-by near Nikko, north of Tokyo: three stays, one unrated, the newest night with no photo.
            val box = GeoBox(west = 139.5, south = 36.7, east = 139.7, north = 36.8)
            val spot = "geo:36.75,139.6"
            val data =
                SpotData(
                    places = listOf(geoPlace(spot, 36.75, 139.6)),
                    replies =
                        mapOf(
                            spot to
                                listOf(
                                    stay(
                                        "pubky://a/1",
                                        night = "2026-12-29",
                                        rating = 10,
                                        photo = "https://nexus.example/static/files/a/1",
                                    ),
                                    stay("pubky://b/2", night = "2026-12-31", rating = 0),
                                    note("pubky://c/3", "Nice view"),
                                ),
                        ),
                    embeds =
                        mapOf(
                            spot to
                                listOf(
                                    stay("pubky://d/4", night = "2026-11-02", rating = 7, photo = "https://nexus.example/static/files/d/4"),
                                ),
                        ),
                )

            val summary = assertNotNull(PubkyStaySpots { data }.spotsIn(box)?.single()?.stay)

            assertEquals(3, summary.count)
            // The mean of 5 and 3.5 stars; the unrated stay gives none.
            assertEquals(4.25, summary.stars)
            assertEquals(2, summary.rated)
            assertEquals(kotlinx.datetime.LocalDate(2026, 12, 31), summary.lastNight)
            // The newest stay with a photo, as the small file Nexus serves.
            assertEquals("https://nexus.example/static/files/a/1/feed", summary.photoUrl)
            assertEquals("Last stay 31\u00A0Dec\u00A02026", summary.lastStayText())
            val extras = assertNotNull(summary.overnightExtras())
            assertEquals(
                OvernightSpotExtras(photoUrl = "https://nexus.example/static/files/a/1/feed", stars = 4.25, reviewCount = 2),
                extras,
            )
        }

    @Test
    fun unratedStaysWithoutPhotosGiveTheCardOnlyTheirLastNight() {
        val summary =
            assertNotNull(
                staySummaryOf(
                    listOf(
                        stay("pubky://a/1", night = "2026-12-20", rating = 0, indexedAt = 2),
                        // The same Post read twice (a reply and a photo post) counts once.
                        stay("pubky://a/1", night = "2026-12-20", rating = 0, indexedAt = 2),
                        stay("pubky://b/2", night = "2026-12-20", rating = 0, indexedAt = 1),
                    ),
                ),
            )
        assertEquals(2, summary.count)
        assertNull(summary.stars)
        assertEquals(0, summary.rated)
        assertNull(summary.photoUrl)
        assertNull(summary.overnightExtras())
        assertEquals("Last stay 20\u00A0Dec\u00A02026", summary.lastStayText())
        assertNull(staySummaryOf(listOf(note("pubky://c/3", "Slept here, quiet night"))))
    }

    @Test
    fun ofTwoStaysOfOneNightTheNewerPostGivesThePhoto() {
        val summary =
            assertNotNull(
                staySummaryOf(
                    listOf(
                        stay("pubky://a/1", night = "2026-12-20", indexedAt = 1, photo = "https://n.example/old"),
                        stay("pubky://b/2", night = "2026-12-20", indexedAt = 5, photo = "https://n.example/new"),
                    ),
                ),
            )
        assertEquals("https://n.example/new/feed", summary.photoUrl)
    }

    @Test
    fun aSpotIsAsQuietAndAsLevelAsMostOfItsStaysSay() {
        val summary =
            assertNotNull(
                staySummaryOf(
                    listOf(
                        stay("pubky://a/1", night = "2026-12-31", quiet = SleptQuiet.Quiet, level = SleptLevel.Sloped),
                        stay("pubky://b/2", night = "2026-12-30", quiet = SleptQuiet.Noisy, level = null),
                        stay("pubky://c/3", night = "2026-12-29", quiet = SleptQuiet.Noisy, level = SleptLevel.Level),
                        // A stay that does not say counts for neither.
                        stay("pubky://d/4", night = "2026-12-28", quiet = null, level = null),
                    ),
                ),
            )
        assertEquals(SleptQuiet.Noisy, summary.quiet)
        // One Sloped, one Level: the newest of the two answers.
        assertEquals(SleptLevel.Sloped, summary.level)
        assertEquals(listOf("Noisy", "Sloped"), summary.groundTexts())

        val tie =
            assertNotNull(
                staySummaryOf(
                    listOf(
                        // Older Post, newer night: the night decides what is newest.
                        stay("pubky://e/5", night = "2026-12-31", quiet = SleptQuiet.Moderate, level = SleptLevel.Level, indexedAt = 1),
                        stay("pubky://f/6", night = "2026-12-20", quiet = SleptQuiet.Quiet, level = SleptLevel.Level, indexedAt = 2),
                    ),
                ),
            )
        assertEquals(SleptQuiet.Moderate, tie.quiet)
        assertEquals(listOf("Some\u00A0noise", "Level\u00A0ground"), tie.groundTexts())

        val silent = assertNotNull(staySummaryOf(listOf(stay("pubky://g/7", quiet = null))))
        assertNull(silent.quiet)
        assertNull(silent.level)
        assertEquals(emptyList(), silent.groundTexts())
    }

    @Test
    fun quietKeepsTheSpotsMostStaysCallQuietAndNoSiteTheMapsSayNothingOf() =
        runTest {
            // Around São Paulo: a quiet lay-by, a noisy one, and a campsite that says nothing of noise.
            val view = GeoBox(west = -46.7, south = -23.6, east = -46.6, north = -23.5)
            val area = SearchArea(centre = GeoPoint(-23.55, -46.65), zoom = 13.0, halfDiagonalMeters = 7_000.0, view = view)

            fun spot(
                point: GeoPoint,
                quiet: SleptQuiet,
            ) = staySpot(point).copy(stay = StaySummary(count = 1, lastNight = kotlinx.datetime.LocalDate(2026, 12, 30), quiet = quiet))
            val quietSpot = spot(GeoPoint(-23.561, -46.655), SleptQuiet.Quiet)
            val noisySpot = spot(GeoPoint(-23.571, -46.665), SleptQuiet.Noisy)
            val asked = ArrayList<GeoBox>()
            val c =
                SearchController(
                    OvernightSearch(),
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                    staySpots = { box -> listOf(quietSpot, noisySpot).also { asked += box } },
                )
            c.startEditing()
            c.onQueryChange("overnight", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(3, c.state.value.listed.size)
            assertTrue(
                c.state.value.listed
                    .any { it.place.title == "Camping Represa" },
            )

            c.toggleOvernightFilter(OvernightFilter.Quiet)
            assertEquals(
                listOf(quietSpot.uri),
                c.state.value.listed
                    .map { it.place.uri },
            )
            assertEquals(1, asked.size)

            // Quiet and a service no stay spot tells of: nothing can pass, and a new search asks no spots.
            c.toggleOvernightFilter(OvernightFilter.Laundry)
            assertFalse(c.state.value.filters.overnight.canListStaySpot)
            assertEquals(emptyList(), c.state.value.listed)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(1, asked.size)

            // Quiet alone again: the spots are asked, as Quiet can keep them.
            c.toggleOvernightFilter(OvernightFilter.Laundry)
            advanceUntilIdle()
            assertTrue(OvernightFilters(quiet = true).canListStaySpot)
            assertEquals(2, asked.size)
            assertEquals(
                listOf(quietSpot.uri),
                c.state.value.listed
                    .map { it.place.uri },
            )
            assertEquals(
                "Quiet",
                c.state.value.filters.overnight
                    .summaryLabel(),
            )
        }

    @Test
    fun aSpotIsInNatureOrTownAsMostOfItsStaysSay() {
        fun stayWithSurroundings(
            uri: String,
            night: String,
            surroundings: SleptSurroundings?,
            indexedAt: Long = 1_798_000_000_000,
        ) = PlacePost(
            uri = uri,
            author = "author1",
            kind = "short",
            content =
                formatSleptHerePost(
                    kotlinx.datetime.LocalDate.parse(night),
                    quiet = SleptQuiet.Quiet,
                    surroundings = surroundings,
                ),
            indexedAt = indexedAt,
            images = emptyList(),
        )

        val summary =
            assertNotNull(
                staySummaryOf(
                    listOf(
                        stayWithSurroundings("pubky://a/1", "2026-12-31", SleptSurroundings.TownOrRoad),
                        stayWithSurroundings("pubky://b/2", "2026-12-30", SleptSurroundings.InNature),
                        stayWithSurroundings("pubky://c/3", "2026-12-29", SleptSurroundings.InNature),
                        stayWithSurroundings("pubky://d/4", "2026-12-28", null),
                    ),
                ),
            )
        assertEquals(SleptSurroundings.InNature, summary.surroundings)
        assertEquals(listOf("Quiet", "In\u00A0nature"), summary.groundTexts())

        val tie =
            assertNotNull(
                staySummaryOf(
                    listOf(
                        stayWithSurroundings("pubky://e/5", "2026-12-31", SleptSurroundings.TownOrRoad),
                        stayWithSurroundings("pubky://f/6", "2026-12-20", SleptSurroundings.InNature),
                    ),
                ),
            )
        assertEquals(SleptSurroundings.TownOrRoad, tie.surroundings)
        assertEquals(listOf("Quiet", "Town\u00A0or\u00A0road"), tie.groundTexts())
    }

    @Test
    fun natureKeepsInNatureStaySpotsAndBackcountrySites() =
        runTest {
            val view = GeoBox(west = -46.7, south = -23.6, east = -46.6, north = -23.5)
            val area = SearchArea(centre = GeoPoint(-23.55, -46.65), zoom = 13.0, halfDiagonalMeters = 7_000.0, view = view)

            fun spot(
                point: GeoPoint,
                surroundings: SleptSurroundings?,
            ) = staySpot(point).copy(
                stay =
                    StaySummary(
                        count = 1,
                        lastNight = kotlinx.datetime.LocalDate(2026, 12, 30),
                        surroundings = surroundings,
                    ),
            )
            val natureSpot = spot(GeoPoint(-23.561, -46.655), SleptSurroundings.InNature)
            val townSpot = spot(GeoPoint(-23.571, -46.665), SleptSurroundings.TownOrRoad)
            val silentSpot = spot(GeoPoint(-23.581, -46.675), null)
            val backcountryOsm =
                to.pubky.maps.links
                    .OsmId(to.pubky.maps.links.OsmType.Node, 78)
            val backcountrySite =
                OfflinePlace(
                    name = "Camping da Serra",
                    osm = backcountryOsm,
                    key = "tourism",
                    value = "camp_site",
                    category = "Campsite",
                    point = GeoPoint(-23.54, -46.63),
                    facts = mapOf("tourism" to "camp_site", "backcountry" to "yes"),
                )
            val search =
                object : PlaceSearch by OvernightSearch() {
                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Answered(listOf(backcountrySite), "o")
                }
            val c =
                SearchController(
                    search,
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                    staySpots = { listOf(natureSpot, townSpot, silentSpot) },
                )
            c.startEditing()
            c.onQueryChange("overnight", area)
            c.submit(area)
            advanceUntilIdle()
            assertEquals(5, c.state.value.listed.size)

            assertTrue(OvernightFilters(nature = true).canListStaySpot)
            c.toggleOvernightFilter(OvernightFilter.Nature)
            assertEquals(
                setOf(backcountryOsm.url, natureSpot.uri),
                c.state.value.listed
                    .map { it.place.uri }
                    .toSet(),
            )
            assertEquals(
                "Nature",
                c.state.value.filters.overnight
                    .summaryLabel(),
            )

            // Combining Nature + No campsites keeps the stay spot and excludes the backcountry campsite.
            c.toggleOvernightFilter(OvernightFilter.NoCampsites)
            assertEquals(
                listOf(natureSpot.uri),
                c.state.value.listed
                    .map { it.place.uri },
            )

            // When stay spots cannot be read while online, Nature says so instead of claiming none match.
            val unreachableController =
                SearchController(
                    OvernightSearch(),
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                    staySpots = { null },
                )
            unreachableController.startEditing()
            unreachableController.onQueryChange("overnight", area)
            unreachableController.submit(area)
            advanceUntilIdle()
            unreachableController.toggleOvernightFilter(OvernightFilter.Nature)
            assertEquals("Can't reach stays on Pubky for Nature", statusLine(unreachableController.state.value))

            // Adding a non-stay filter (Power) must not blame Pubky stays since no stay spot can pass it.
            unreachableController.toggleOvernightFilter(OvernightFilter.Power)
            assertEquals("No overnight places match Power\u00A0· Nature", statusLine(unreachableController.state.value))

            // Offline without backcountry in offline maps reports the missing-tags line; with it kept, matches or reports empty.
            val offlineUnreachable =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ) = SourceAnswer.Unreachable

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ) = SourceAnswer.Unreachable
                }
            val plainSite =
                OfflinePlace(
                    name = "Camping Centro",
                    osm =
                        to.pubky.maps.links
                            .OsmId(to.pubky.maps.links.OsmType.Node, 79),
                    key = "tourism",
                    value = "camp_site",
                    category = "Campsite",
                    point = GeoPoint(-23.55, -46.65),
                    facts = mapOf("tourism" to "camp_site"),
                )

            fun offlineNature(hasBackcountryKey: Boolean): SearchController =
                SearchController(
                    offlineUnreachable,
                    InMemoryRecentSearchStore(),
                    this,
                    io = UnconfinedTestDispatcher(testScheduler),
                    offline =
                        object : to.pubky.maps.offline.OfflinePlaceSearch {
                            override suspend fun search(
                                query: String,
                                area: SearchArea,
                            ) = listOf(plainSite)

                            override suspend fun searchCategory(
                                tags: List<OsmTag>,
                                area: SearchArea,
                                requiredFacts: Map<String, Set<String>>,
                            ) = listOf(plainSite)

                            override suspend fun hasFactKeys(
                                keys: Set<String>,
                                area: SearchArea,
                            ) = if ("backcountry" in keys) hasBackcountryKey else true
                        },
                    staySpots = { null },
                )

            val offlineMissing = offlineNature(hasBackcountryKey = false)
            offlineMissing.startEditing()
            offlineMissing.onQueryChange("overnight", area)
            offlineMissing.submit(area)
            advanceUntilIdle()
            offlineMissing.toggleOvernightFilter(OvernightFilter.Nature)
            assertEquals("Your offline maps don't say which sites are in nature", statusLine(offlineMissing.state.value))

            val offlinePresent = offlineNature(hasBackcountryKey = true)
            offlinePresent.startEditing()
            offlinePresent.onQueryChange("overnight", area)
            offlinePresent.submit(area)
            advanceUntilIdle()
            offlinePresent.toggleOvernightFilter(OvernightFilter.Nature)
            assertEquals("Nothing in your offline maps matches Nature", statusLine(offlinePresent.state.value))
        }
}
