@file:OptIn(TestOnlyReset::class)

package to.pubky.maps.search

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath
import to.pubky.maps.config.TestOnlyReset
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.OfflinePlaceSearch
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.osmTagValues
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SearchCategoriesTest {
    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
    }

    private fun tagsOf(text: String) = searchCategoryOf(text)?.tags?.map { "${it.key}=${it.value}" }

    @Test
    fun aTypedCategoryNamesItsTag() {
        for (text in listOf("cafe", "Café", "  CAFÉS ", "cafes", "coffee", "coffee shops")) {
            assertEquals(listOf("amenity=cafe"), tagsOf(text), text)
        }
        assertEquals(listOf("amenity=restaurant"), tagsOf("restaurants"))
        assertEquals(listOf("shop=bakery"), tagsOf("bakeries"))
        assertEquals(listOf("shop=bakery"), tagsOf("Bakery"))
        // The label ("Bookshop") and the tag's value ("books").
        assertEquals(listOf("shop=books"), tagsOf("bookshop"))
        assertEquals(listOf("shop=books"), tagsOf("books"))
        assertEquals(listOf("amenity=fast_food"), tagsOf("fast food"))
        assertEquals(listOf("amenity=fuel"), tagsOf("petrol stations"))
        assertEquals(listOf("amenity=fuel"), tagsOf("gas station"))
        assertEquals(listOf("tourism=hotel"), tagsOf("hotels"))
    }

    /** The search page's grid: eight kinds, four in a row, each a category that typing its word also finds. */
    @Test
    fun theGridsEightKindsAreEachACategoryWithItsOwnIcon() {
        assertEquals(
            listOf("Restaurants", "Cafés", "Bars", "Supermarkets", "Bakeries", "Hotels", "Pharmacies", "Petrol stations"),
            SEARCH_GRID.map { it.label },
        )
        assertEquals(
            listOf(
                listOf("amenity=restaurant"),
                listOf("amenity=cafe"),
                listOf("amenity=bar", "amenity=pub"),
                listOf("shop=supermarket"),
                listOf("shop=bakery"),
                listOf("tourism=hotel"),
                listOf("amenity=pharmacy"),
                listOf("amenity=fuel"),
            ),
            SEARCH_GRID.map { kind -> kind.category.tags.map { "${it.key}=${it.value}" } },
        )
        // A tile's search is the one its word typed runs.
        for (kind in SEARCH_GRID) assertEquals(searchCategoryOf(kind.label), kind.category, kind.label)
        // No two tiles share an icon, and none has the dot of a place of no particular kind.
        val kinds = SEARCH_GRID.map { it.category.kind }
        assertEquals(
            listOf(
                PlaceKind.Food,
                PlaceKind.Cafe,
                PlaceKind.Bar,
                PlaceKind.Supermarket,
                PlaceKind.Bakery,
                PlaceKind.Hotel,
                PlaceKind.Pharmacy,
                PlaceKind.Fuel,
            ),
            kinds,
        )
        assertEquals(kinds.size, kinds.map { it.icon }.distinct().size)
    }

    /** Four tiles in a row where the longest word fits a quarter of the width, else two, else one. */
    @Test
    fun theGridTakesAsManyColumnsAsItsLongestWordFits() {
        // 396 px for the tiles, 4 px between them: four tiles of 96.
        assertEquals(4, gridColumns(width = 396, gap = 4, widestWord = 80))
        assertEquals(4, gridColumns(width = 396, gap = 4, widestWord = 96))
        assertEquals(2, gridColumns(width = 396, gap = 4, widestWord = 97))
        assertEquals(2, gridColumns(width = 396, gap = 4, widestWord = 196))
        assertEquals(1, gridColumns(width = 396, gap = 4, widestWord = 197))
        // A phone 360 dp wide at the normal font still has four.
        assertEquals(4, gridColumns(width = 344, gap = 4, widestWord = 80))
    }

    @Test
    fun aWordOfSeveralTagsNamesThemAll() {
        assertEquals(listOf("amenity=bar", "amenity=pub"), tagsOf("bars"))
        assertEquals(listOf("amenity=pub"), tagsOf("pub"))
        assertEquals(listOf("amenity=pharmacy", "shop=chemist"), tagsOf("chemist"))
        assertEquals(listOf("shop=chemist"), tagsOf("drugstore"))
    }

    @Test
    fun theCategoryGivesTheKindOfItsIcon() {
        assertEquals(PlaceKind.Food, searchCategoryOf("restaurants")?.kind)
        // The places people most often look for to eat or drink have their own: cafés do not read as restaurants.
        assertEquals(PlaceKind.Cafe, searchCategoryOf("cafe")?.kind)
        assertEquals(PlaceKind.Cafe, searchCategoryOf("coffee shop")?.kind)
        assertEquals(PlaceKind.Bar, searchCategoryOf("bars")?.kind)
        assertEquals(PlaceKind.Bar, searchCategoryOf("pub")?.kind)
        assertEquals(PlaceKind.Bakery, searchCategoryOf("bakeries")?.kind)
        assertEquals(PlaceKind.Shop, searchCategoryOf("florist")?.kind)
        assertEquals(PlaceKind.Culture, searchCategoryOf("museums")?.kind)
    }

    @Test
    fun textWithMoreThanACategoryIsASearchForAPlace() {
        assertNull(searchCategoryOf("cafe odeon"))
        assertNull(searchCategoryOf("bakery wollishofen"))
        assertNull(searchCategoryOf("kunsthaus"))
        assertNull(searchCategoryOf("caf"))
        assertNull(searchCategoryOf(""))
        // Unnamed-friendly category queries now resolve so ATMs and toilets work like other categories.
        assertEquals(listOf("amenity=toilets"), tagsOf("toilets"))
        assertEquals(true, searchCategoryOf("toilets")?.allowsUnnamed)
        assertEquals(listOf("amenity=parking"), tagsOf("parking"))
        assertEquals(true, searchCategoryOf("parking")?.allowsUnnamed)
    }

    @Test
    fun everyTagOfTheListIsFoundByItsLabel() {
        for (tag in CATEGORY_TAGS) {
            val label = assertNotNull(categoryOf(tag.key, tag.value, photonType = null), "$tag")
            val tags = assertNotNull(searchCategoryOf(label)?.tags, label)
            assertTrue(tag in tags, "$label finds $tags, not $tag")
        }
    }

    @Test
    fun pluralsOfTheWords() {
        assertEquals(setOf("bakery", "bakeries"), withPlural("bakery"))
        assertEquals(setOf("key", "keys"), withPlural("key"))
        assertEquals(setOf("church", "churches"), withPlural("church"))
        assertEquals(setOf("books"), withPlural("books"))
        assertEquals(setOf("post office", "post offices"), withPlural("post office"))
    }

    @Test
    fun theMapShowsTheCategoryWhileTheResultsAreOnIt() {
        val cafe = listOf(OsmTag("amenity", "cafe"))
        val results =
            SearchState(
                mode = SearchMode.Results,
                query = "cafe",
                resultsQuery = "cafe",
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
            )
        assertEquals(cafe, results.categoryOnMap?.tags)
        assertEquals(cafe, results.copy(mode = SearchMode.Selected).categoryOnMap?.tags)
        // Back in the bar with the same text the marks stay, as the results' pins do; other text drops them.
        assertEquals(cafe, results.copy(mode = SearchMode.Editing).categoryOnMap?.tags)
        assertNull(results.copy(mode = SearchMode.Editing, query = "cafe o").categoryOnMap)
        assertNull(results.copy(mode = SearchMode.Idle).categoryOnMap)
        assertNull(results.copy(resultsQuery = "cafe odeon", query = "cafe odeon").categoryOnMap)
        // Offline, the tiles of a downloaded area still hold the cafés.
        assertEquals(cafe, results.copy(photon = SourceState.Unreachable, pinakes = SourceState.Unreachable).categoryOnMap?.tags)
        // Active filter chips drop unmarked tile badges from the list and map.
        assertNull(results.copy(filters = SearchFilters(tags = listOf("coffee"))).categoryOnMap)
        // A recent place opened again ("Kiosk") asks no source: no search for a kind.
        val recent = SearchState(mode = SearchMode.Selected, query = "Kiosk", resultsQuery = "Kiosk")
        assertNull(recent.categoryOnMap)
    }

    @Test
    fun overnightNamesMotorhomeSitesCampsitesAndCarParksThatAllowMotorhomes() {
        for (word in listOf("overnight", "Overnight", "overnight parking", "overnight stay")) {
            assertEquals(OVERNIGHT_CATEGORY, searchCategoryOf(word), word)
        }
        assertEquals(OVERNIGHT_CATEGORY, searchCategoryOf("Übernachten", listOf("de")))
        assertNull(searchCategoryOf("Übernachtung", listOf("de")))
        assertEquals(OVERNIGHT_CATEGORY, searchCategoryOf("aire", listOf("fr")))
        assertEquals(OVERNIGHT_CATEGORY, searchCategoryOf("Aires", listOf("fr", "en")))
        // Bare "aire" outside French starts town and brand names: no category there.
        assertNull(searchCategoryOf("aire"))
        assertNull(searchCategoryOf("Übernachten"))
        assertNull(searchCategoryOf("Übernachtung"))
        assertEquals(
            listOf("tourism=caravan_site", "tourism=camp_site", "amenity=parking"),
            tagsOf("overnight"),
        )
        // The words that named motorhome sites before still do.
        assertEquals(listOf("tourism=caravan_site"), tagsOf("stellplatz"))
        assertEquals(listOf("amenity=parking"), tagsOf("parking"))

        val overnight = OVERNIGHT_CATEGORY
        // A car park needs its motorhome tag and must not refuse access, overnight stays or camping.
        assertTrue(overnight.admits("amenity", "parking", mapOf("motorhome" to "yes")))
        assertTrue(overnight.admits("amenity", "parking", mapOf("motorhome" to "Designated")))
        assertTrue(overnight.admits("amenity", "parking", mapOf("motorhome" to "yes", "access" to "permissive")))
        assertFalse(overnight.admits("amenity", "parking", emptyMap()))
        assertFalse(overnight.admits("amenity", "parking", mapOf("motorhome" to "no")))
        assertFalse(overnight.admits("amenity", "parking", mapOf("motorhome" to "yes", "access" to "private")))
        assertFalse(overnight.admits("amenity", "parking", mapOf("motorhome" to "yes", "access" to "no")))
        assertFalse(overnight.admits("amenity", "parking", mapOf("motorhome" to "yes", "access" to "customers")))
        assertFalse(overnight.admits("amenity", "parking", mapOf("motorhome" to "yes", "overnight" to "no")))
        assertFalse(overnight.admits("amenity", "parking", mapOf("motorhome" to "yes", "camping" to "no")))
        // A campsite stays in unless it is private/closed or turns motorhomes or caravans away.
        assertTrue(overnight.admits("tourism", "camp_site", emptyMap()))
        assertFalse(overnight.admits("tourism", "camp_site", mapOf("access" to "private")))
        assertFalse(overnight.admits("tourism", "camp_site", mapOf("access" to "no")))
        assertFalse(overnight.admits("tourism", "camp_site", mapOf("caravans" to "no")))
        assertFalse(overnight.admits("tourism", "camp_site", mapOf("caravan" to "no")))
        assertFalse(overnight.admits("tourism", "camp_site", mapOf("motorhome" to "no")))
        assertTrue(overnight.admits("tourism", "caravan_site", mapOf("motorhome" to "no", "caravans" to "yes")))
        // Other categories have no rules.
        assertTrue(searchCategoryOf("parking")!!.admits("amenity", "parking", emptyMap()))
        // Empty required set checks key presence like matchesRequiredFacts; rule values ignore case.
        val keyPresent = TagFacts(required = mapOf("motorhome" to emptySet()), refused = mapOf("access" to setOf("Private")))
        assertTrue(keyPresent.admits(mapOf("motorhome" to "yes")))
        assertFalse(keyPresent.admits(emptyMap()))
        assertFalse(keyPresent.admits(mapOf("motorhome" to "yes", "access" to "private")))
        assertTrue(TagFacts(required = mapOf("motorhome" to setOf("Yes"))).admits(mapOf("motorhome" to "yes")))
        // A blank or `;`-only value is no value where any value would do (as where values are asked).
        assertFalse(keyPresent.admits(mapOf("motorhome" to "")))
        assertFalse(keyPresent.admits(mapOf("motorhome" to " ; ")))
        assertFalse(overnight.admits("amenity", "parking", mapOf("motorhome" to " ; ")))
        // A `no` in a mixed list wins over its `yes`, unless `no` is what the rule asks for.
        assertFalse(overnight.admits("amenity", "parking", mapOf("motorhome" to "yes;no")))
        assertFalse(overnight.admits("amenity", "parking", mapOf("motorhome" to "No; designated")))
        assertTrue(overnight.admits("amenity", "parking", mapOf("motorhome" to "yes;designated")))
        assertFalse(mapOf("fuel:lpg" to "yes;no").matchesRequiredFacts(mapOf("fuel:lpg" to setOf("yes", "only"))))
        assertTrue(mapOf("fuel:lpg" to "only").matchesRequiredFacts(mapOf("fuel:lpg" to setOf("yes", "only"))))
        assertTrue(mapOf("oneway" to "yes;no").matchesRequiredFacts(mapOf("oneway" to setOf("no"))))

        // The map's tiles hold no motorhome tags: it marks only the motorhome sites, the list has the rest.
        val results =
            SearchState(
                mode = SearchMode.Results,
                query = "overnight",
                resultsQuery = "overnight",
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
            )
        assertEquals(listOf(OsmTag("tourism", "caravan_site")), results.categoryOnMap?.tags)
    }

    @Test
    fun searchCategoryByRulesKeepsSurvivingAnswersAndSortsInViewThenNearest() =
        runTest {
            val annecy =
                SearchArea(
                    centre = GeoPoint(45.899, 6.129),
                    zoom = 13.0,
                    halfDiagonalMeters = 3_000.0,
                    view = GeoBox(6.10, 45.85, 6.20, 45.95),
                )
            val camp5kmInView =
                OfflinePlace(
                    name = "Camping Lac",
                    osm = OsmId(OsmType.Node, 1),
                    key = "tourism",
                    value = "camp_site",
                    category = "Campsite",
                    point = GeoPoint(45.855, 6.129),
                )
            val camp1kmOutside =
                OfflinePlace(
                    name = "Camping Col",
                    osm = OsmId(OsmType.Node, 2),
                    key = "tourism",
                    value = "camp_site",
                    category = "Campsite",
                    point = GeoPoint(45.899, 6.090),
                )
            val parking100mInView =
                OfflinePlace(
                    name = "Parking Centre",
                    osm = OsmId(OsmType.Node, 3),
                    key = "amenity",
                    value = "parking",
                    category = "Parking",
                    point = GeoPoint(45.8999, 6.129),
                    facts = mapOf("motorhome" to "yes"),
                )

            fun categorySearch(answer: suspend (List<OsmTag>, Map<String, Set<String>>) -> List<OfflinePlace>?) =
                object : OfflinePlaceSearch {
                    override suspend fun search(
                        query: String,
                        area: SearchArea,
                    ): List<OfflinePlace> = emptyList()

                    override suspend fun searchCategory(
                        tags: List<OsmTag>,
                        area: SearchArea,
                        requiredFacts: Map<String, Set<String>>,
                    ): List<OfflinePlace>? = answer(tags, requiredFacts)
                }
            val secondThrows =
                categorySearch { tags, _ ->
                    if (OsmTag("amenity", "parking") in tags) error("details locked")
                    listOf(camp5kmInView)
                }
            assertEquals(listOf(camp5kmInView), secondThrows.searchCategoryByRules(OVERNIGHT_CATEGORY, annecy))

            val allFail = categorySearch { _, _ -> error("db corrupt") }
            assertNull(allFail.searchCategoryByRules(OVERNIGHT_CATEGORY, annecy))

            val bothAnswer =
                categorySearch { tags, _ ->
                    if (OsmTag("amenity", "parking") in tags) {
                        listOf(parking100mInView)
                    } else {
                        listOf(camp5kmInView, camp1kmOutside)
                    }
                }
            assertEquals(
                listOf("Parking Centre", "Camping Lac", "Camping Col"),
                bothAnswer.searchCategoryByRules(OVERNIGHT_CATEGORY, annecy)?.map { it.name },
            )

            // Shared requiredFacts + tagFacts keys intersect instead of overwriting, and duplicate OSM ids merge facts.
            val sharedKeyCategory =
                SearchCategory(
                    tags = listOf(OsmTag("tourism", "camp_site"), OsmTag("amenity", "parking")),
                    kind = PlaceKind.Hotel,
                    requiredFacts = mapOf("access" to setOf("yes", "permissive")),
                    tagFacts =
                        mapOf(
                            OsmTag("amenity", "parking") to
                                TagFacts(
                                    required =
                                        mapOf(
                                            "access" to setOf("Permissive", "customers"),
                                            "motorhome" to setOf("Yes"),
                                        ),
                                ),
                        ),
                )
            val askedFacts = mutableListOf<Map<String, Set<String>>>()
            val duplicateMerger =
                categorySearch { tags, facts ->
                    askedFacts += facts
                    if (OsmTag("amenity", "parking") in tags) {
                        listOf(parking100mInView.copy(facts = mapOf("motorhome" to "yes")))
                    } else {
                        listOf(parking100mInView.copy(facts = mapOf("access" to "permissive")))
                    }
                }
            val mergedPlaces = duplicateMerger.searchCategoryByRules(sharedKeyCategory, annecy)
            assertEquals(
                listOf(
                    mapOf("access" to setOf("yes", "permissive")),
                    mapOf("access" to setOf("permissive"), "motorhome" to setOf("yes")),
                ),
                askedFacts,
            )
            assertEquals(
                mapOf("access" to "permissive", "motorhome" to "yes"),
                mergedPlaces?.single()?.facts,
            )
        }

    @Test
    fun aPickNotInTheListGoesByItsPlace() {
        fun result(
            uri: String,
            name: String,
        ) = SearchResult(PlaceRef(uri = uri, name = name, point = null, osm = null, source = PlaceSource.Photon))
        val row = result("https://www.openstreetmap.org/node/1", "Odeon")
        // The same place with another source's fields merged in since it was picked is still the row.
        assertEquals(false, notListed(row.copy(collections = 3), listOf(row)))
        assertEquals(true, notListed(result("https://www.openstreetmap.org/node/2", "Schober"), listOf(row)))
        assertEquals(true, notListed(row, emptyList()))
        assertEquals(false, notListed(null, listOf(row)))
    }

    @Test
    fun aCategoryWithNothingListedSaysTheMapMarksThem() {
        val state =
            SearchState(
                mode = SearchMode.Results,
                query = "cafe",
                resultsQuery = "cafe",
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
            )
        assertEquals("Nothing to list for “cafe”: the map marks any in view", statusLine(state))
        assertEquals("No results for “cafe odeon”", statusLine(state.copy(query = "cafe odeon", resultsQuery = "cafe odeon")))
    }

    @Test
    fun aCategoryWithNothingListedFurtherOutThanTheTilesPlacesSaysToZoomIn() {
        val state =
            SearchState(
                mode = SearchMode.Results,
                query = "cafe",
                resultsQuery = "cafe",
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
                mapTooFarForMarks = true,
            )
        // At a city's zoom the tiles hold (almost) no cafés, so the map marks none.
        assertEquals("Nothing to list for “cafe”: zoom in to see any on the map", statusLine(state))
        // Close enough, the map marks them all.
        assertEquals("Nothing to list for “cafe”: the map marks any in view", statusLine(state.copy(mapTooFarForMarks = false)))
        // A name, not a kind: nothing to zoom in for.
        assertEquals("No results for “cafe odeon”", statusLine(state.copy(query = "cafe odeon", resultsQuery = "cafe odeon")))
    }

    @Test
    fun theResultsOfferZoomInOnlyWhileTheLineSaysToZoomIn() {
        val state =
            SearchState(
                mode = SearchMode.Results,
                query = "cafe",
                resultsQuery = "cafe",
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
                mapTooFarForMarks = true,
            )
        assertTrue(offersZoomInForMarks(state))
        // Without chips the line itself is item 0, so the phone sheet's lowest stop shows it whole.
        assertNull(firstRowKey(state, recentsShown = false))
        // With filter chips above it, the lowest stop reaches the clickable status line under the chips.
        assertEquals("status", firstRowKey(state.copy(query = "charging", resultsQuery = "charging"), recentsShown = false))
        // Close enough, a name, or the search page over the map: not clickable.
        assertFalse(offersZoomInForMarks(state.copy(mapTooFarForMarks = false)))
        assertFalse(offersZoomInForMarks(state.copy(query = "cafe odeon", resultsQuery = "cafe odeon")))
        assertFalse(offersZoomInForMarks(state.copy(mode = SearchMode.Editing)))
        // Still searching: the line waits, and so does the action.
        assertFalse(offersZoomInForMarks(state.copy(overpass = SourceState.Loading, photon = SourceState.Loading)))
    }

    @Test
    fun resolvedCategoryAndListedScopeNeverReadPresetAssetsWhenUnloaded() {
        val reads = mutableListOf<String>()
        CategoryPresets.clearLoadedForTest()
        registerSearchAssets { path ->
            reads += path
            null
        }
        try {
            val state =
                SearchState(
                    mode = SearchMode.Results,
                    query = "kunsthaus",
                    resultsQuery = "kunsthaus",
                    resultsViewKnown = true,
                    photon = SourceState.Answered,
                    pinakes = SourceState.Answered,
                )
            assertNull(state.resolvedCategory())
            assertNull(state.categoryOnMap)
            assertEquals(SearchScope.AreaFirst, state.listedScope)
            assertEquals(emptyList(), reads, "Main-thread category getters must not read bundled preset assets synchronously")
        } finally {
            registerTestSearchAssets()
        }
    }

    @Test
    fun ifLoadedHelpersReturnNothingSynchronouslyUntilEnsureLoadedCompletesAndIncrementVersion() =
        runTest {
            val reads = mutableListOf<String>()
            CategoryPresets.clearLoadedForTest()
            CountryLanguages.clearLoadedForTest()
            val berlin = GeoPoint(52.5200, 13.4050)
            registerSearchAssets { path ->
                reads += path
                val file =
                    listOf(
                        "../androidApp/src/main/assets/$path".toPath(),
                        "androidApp/src/main/assets/$path".toPath(),
                        "src/main/assets/$path".toPath(),
                    ).firstOrNull { FileSystem.SYSTEM.exists(it) } ?: return@registerSearchAssets null
                FileSystem.SYSTEM.read(file) { readByteArray() }
            }
            try {
                assertFalse(CategoryPresets.isLoaded())
                assertFalse(CountryLanguages.isLoaded())
                assertNull(CategoryPresets.lookupIfLoaded("apotheke", listOf("de")))
                assertNull(searchCategoryIfLoaded("apotheke", listOf("de")))
                assertEquals(listOf("en"), CountryLanguages.languagesForIfLoaded(berlin, "en"))
                val unloadedCategories = filterOsmPlaceCategories("apotheke", languages = listOf("de", "en"), onlyIfLoaded = true)
                assertFalse(unloadedCategories.any { it.tag == OsmTag("amenity", "pharmacy") })
                assertEquals(emptyList(), reads, "ifLoaded helpers must not read bundled assets before ensureLoaded")

                val presetsVersionBefore = CategoryPresets.version.value
                val countriesVersionBefore = CountryLanguages.version.value
                CategoryPresets.ensureLoaded(Dispatchers.Default)
                CountryLanguages.ensureLoaded(Dispatchers.Default)

                assertTrue(CategoryPresets.isLoaded())
                assertTrue(CountryLanguages.isLoaded())
                assertTrue(CategoryPresets.version.value > presetsVersionBefore)
                assertTrue(CountryLanguages.version.value > countriesVersionBefore)
                assertEquals(listOf(OsmTag("amenity", "pharmacy")), CategoryPresets.lookupIfLoaded("apotheke", listOf("de")))
                assertEquals(listOf(OsmTag("amenity", "pharmacy")), searchCategoryIfLoaded("apotheke", listOf("de"))?.tags)
                assertEquals(listOf("en", "de"), CountryLanguages.languagesForIfLoaded(berlin, "en"))
                val loadedCategories = filterOsmPlaceCategories("apotheke", languages = listOf("de", "en"), onlyIfLoaded = true)
                assertTrue(loadedCategories.any { it.tag == OsmTag("amenity", "pharmacy") })
            } finally {
                registerTestSearchAssets()
            }
        }

    @Test
    fun failedBackgroundAssetLoadNeverFallsBackToSynchronousReadsInIfLoadedSearch() =
        runTest {
            val reads = mutableListOf<String>()
            CategoryPresets.clearLoadedForTest()
            CountryLanguages.clearLoadedForTest()
            registerSearchAssets { path ->
                reads += path
                null
            }
            try {
                CategoryPresets.ensureLoaded(Dispatchers.Default)
                CountryLanguages.ensureLoaded(Dispatchers.Default)
                assertFalse(CategoryPresets.isLoaded())
                assertFalse(CountryLanguages.isLoaded())
                val readsDuringEnsure = reads.size
                assertTrue(readsDuringEnsure > 0)

                val berlin = GeoPoint(52.5200, 13.4050)
                val langs = CountryLanguages.languagesForIfLoaded(berlin, "en")
                assertNull(searchCategoryIfLoaded("apotheke", langs))
                assertEquals(readsDuringEnsure, reads.size, "ifLoaded helpers must not re-read failed assets")
            } finally {
                registerTestSearchAssets()
            }
        }

    @Test
    fun admitsSplitsSemicolonTagValuesAndFactLists() {
        val overnight = OVERNIGHT_CATEGORY
        assertFalse(overnight.admits("tourism", "camp_site;caravan_site", mapOf("caravans" to "no")))
        assertFalse(overnight.admits("tourism", "caravan_site;camp_site", mapOf("caravans" to "no")))
        assertFalse(overnight.admits("tourism", "caravan_site;camp_site", mapOf("access" to "customers;private")))
        assertFalse(overnight.admits(" TOURISM ", "CARAVAN_SITE ; camp_site ", mapOf("caravans" to "no")))
        assertTrue(overnight.admits("tourism", "caravan_site;camp_site", mapOf("fee" to "no")))

        assertFalse(overnight.admits("amenity", "parking;sanitary_dump_station", emptyMap()))
        assertTrue(overnight.admits("amenity", "parking;sanitary_dump_station", mapOf("motorhome" to "yes;designated")))
        assertFalse(
            overnight.admits(
                "amenity",
                "parking;sanitary_dump_station",
                mapOf("motorhome" to "yes", "access" to "private;customers"),
            ),
        )
    }

    @Test
    fun categoryTagKeysNormalizeConsistentlyAcrossAdmitsWithoutFactRulesVehicleAndRulesSearch() =
        runTest {
            val category =
                SearchCategory(
                    tags = listOf(OsmTag("amenity", "parking"), OsmTag("tourism", "camp_site")),
                    kind = PlaceKind.Hotel,
                    tagFacts =
                        mapOf(
                            OsmTag(" Amenity ", "Parking") to TagFacts(required = mapOf("motorhome" to setOf("yes"))),
                        ),
                )
            assertFalse(category.admits("amenity", "parking", emptyMap()))
            assertTrue(category.admits(" AMENITY ", "Parking", mapOf("motorhome" to "yes")))
            assertEquals(listOf(OsmTag("tourism", "camp_site")), category.withoutFactRules()?.tags)

            val asked = mutableListOf<Pair<List<OsmTag>, Map<String, Set<String>>>>()
            val fakeSearch =
                object : OfflinePlaceSearch {
                    override suspend fun search(
                        query: String,
                        area: SearchArea,
                    ): List<OfflinePlace> = emptyList()

                    override suspend fun searchCategory(
                        tags: List<OsmTag>,
                        area: SearchArea,
                        requiredFacts: Map<String, Set<String>>,
                    ): List<OfflinePlace> {
                        asked += tags to requiredFacts
                        return emptyList()
                    }
                }
            val berlin = SearchArea(GeoPoint(52.5200, 13.4050), zoom = 14.0, halfDiagonalMeters = 1_500.0)
            fakeSearch.searchCategoryByRules(category, berlin)
            assertEquals(
                listOf(
                    listOf(OsmTag("tourism", "camp_site")) to emptyMap(),
                    listOf(OsmTag("amenity", "parking")) to mapOf("motorhome" to setOf("yes")),
                ),
                asked,
            )

            val normalizedOvernight =
                SearchCategory(
                    tags = listOf(OsmTag(" Tourism ", "Caravan_Site")),
                    kind = PlaceKind.Hotel,
                )
            assertTrue(normalizedOvernight.hidesTooShortForVehicle())
            assertTrue(normalizedOvernight.isOvernightCategory())
            assertTrue(
                SearchCategory(
                    tags = listOf(OsmTag(" Tourism ", "Camp_Site")),
                    kind = PlaceKind.Hotel,
                ).isCampsiteOnlyCategory(),
            )

            assertTrue(mapOf("motorhome" to "yes").matchesRequiredFacts(mapOf("motorhome" to emptySet())))
            assertTrue(mapOf("motorhome" to "no").matchesRequiredFacts(mapOf("motorhome" to emptySet())))
            assertFalse(mapOf("motorhome" to " ; ").matchesRequiredFacts(mapOf("motorhome" to emptySet())))
            assertFalse(mapOf("motorhome" to "yes").matchesRequiredFacts(mapOf("motorhome" to setOf(" "))))
        }

    @Test
    fun duplicateTagFactsKeysDifferingByCaseOrWhitespaceMergeAllRules() =
        runTest {
            val merged =
                SearchCategory(
                    tags = listOf(OsmTag("amenity", "parking"), OsmTag("tourism", "caravan_site")),
                    kind = PlaceKind.CaravanSite,
                    tagFacts =
                        mapOf(
                            OsmTag("amenity", "parking") to
                                TagFacts(
                                    required = mapOf("Motorhome" to setOf("yes", "designated")),
                                    refused = mapOf("access" to setOf("private")),
                                ),
                            OsmTag(" Amenity ", "Parking") to
                                TagFacts(
                                    required = mapOf(" motorhome " to setOf("designated"), "toilets" to setOf("yes")),
                                    refused = mapOf("fee" to setOf("yes")),
                                ),
                        ),
                )
            assertFalse(merged.admits("amenity", "parking", mapOf("motorhome" to "yes", "toilets" to "yes")))
            assertFalse(merged.admits("amenity", "parking", mapOf("motorhome" to "designated", "toilets" to "yes", "access" to "private")))
            assertFalse(merged.admits("amenity", "parking", mapOf("motorhome" to "designated", "toilets" to "yes", "fee" to "yes")))
            assertTrue(merged.admits("amenity", "parking", mapOf("motorhome" to "designated", "toilets" to "yes")))
            assertTrue(merged.admits("amenity", "parking", mapOf(" Motorhome " to "Designated", "TOILETS" to "YES")))
            assertEquals(listOf(OsmTag("tourism", "caravan_site")), merged.withoutFactRules()?.tags)
            assertEquals(
                listOf(OsmTag("amenity", "parking"), OsmTag("tourism", "caravan_site")),
                merged.normalizedRuleTags,
            )
            assertEquals(
                setOf("amenity" to "parking", "tourism" to "caravan_site"),
                merged.normalizedRulePairs,
            )

            val asked = mutableListOf<Pair<List<OsmTag>, Map<String, Set<String>>>>()
            val fakeSearch =
                object : OfflinePlaceSearch {
                    override suspend fun search(
                        query: String,
                        area: SearchArea,
                    ): List<OfflinePlace> = emptyList()

                    override suspend fun searchCategory(
                        tags: List<OsmTag>,
                        area: SearchArea,
                        requiredFacts: Map<String, Set<String>>,
                    ): List<OfflinePlace> {
                        asked += tags to requiredFacts
                        return emptyList()
                    }
                }
            val berlin = SearchArea(GeoPoint(52.5200, 13.4050), zoom = 14.0, halfDiagonalMeters = 1_500.0)
            fakeSearch.searchCategoryByRules(merged, berlin)
            assertEquals(
                listOf(
                    listOf(OsmTag("tourism", "caravan_site")) to emptyMap(),
                    listOf(OsmTag("amenity", "parking")) to
                        mapOf("motorhome" to setOf("designated"), "toilets" to setOf("yes")),
                ),
                asked,
            )

            val plainUnnormalized =
                SearchCategory(
                    tags = listOf(OsmTag(" Amenity ", "Fuel"), OsmTag("amenity", "fuel")),
                    kind = PlaceKind.Fuel,
                    requiredFacts = mapOf(" Fuel:LPG " to setOf(" YES ", "Only")),
                )
            asked.clear()
            fakeSearch.searchCategoryByRules(plainUnnormalized, berlin)
            assertEquals(
                listOf(listOf(OsmTag("amenity", "fuel")) to mapOf("fuel:lpg" to setOf("yes", "only"))),
                asked,
            )

            val contradictory =
                SearchCategory(
                    tags = listOf(OsmTag("amenity", "parking")),
                    kind = PlaceKind.Parking,
                    tagFacts =
                        mapOf(
                            OsmTag("amenity", "parking") to TagFacts(required = mapOf("motorhome" to setOf("yes"))),
                            OsmTag(" Amenity ", "Parking") to TagFacts(required = mapOf("motorhome" to setOf("no"))),
                        ),
                )
            assertFalse(contradictory.admits("amenity", "parking", mapOf("motorhome" to "yes")))
            asked.clear()
            fakeSearch.searchCategoryByRules(contradictory, berlin)
            assertEquals(emptyList(), asked)
        }

    @Test
    fun osmTagValuesCollectsAllMatchingSpellingsAndRefusesMixedNo() {
        assertEquals(emptyList(), emptyMap<String, String>().osmTagValues("motorhome"))
        assertEquals(emptyList(), mapOf("amenity" to "cafe").osmTagValues("motorhome"))

        val exactAndMixedNo = mapOf("motorhome" to "yes", "Motorhome" to "no")
        assertEquals(listOf("yes", "no"), exactAndMixedNo.osmTagValues("motorhome"))
        assertFalse(exactAndMixedNo.matchesRequiredFacts(mapOf("motorhome" to setOf("yes"))))
        assertFalse(TagFacts(required = mapOf("motorhome" to setOf("yes"))).admits(exactAndMixedNo))
        assertFalse(TagFacts(refused = mapOf("motorhome" to setOf("no"))).admits(exactAndMixedNo))

        val mixedCaseOnly = mapOf("Motorhome" to "yes", "MOTORHOME" to "no")
        assertEquals(listOf("yes", "no"), mixedCaseOnly.osmTagValues(" Motorhome "))
        assertFalse(mixedCaseOnly.matchesRequiredFacts(mapOf("motorhome" to setOf("yes"))))

        val blankExactWithRefused = mapOf("fee" to "", "Fee" to "yes")
        assertEquals(listOf("yes"), blankExactWithRefused.osmTagValues("fee"))
        assertFalse(TagFacts(refused = mapOf("fee" to setOf("yes"))).admits(blankExactWithRefused))

        val unicodeWhitespace =
            mapOf(
                "\u00A0motorhome" to "yes",
                "Motorhome\u2003" to "designated",
                "\u3000MOTORHOME\u00A0" to "no",
            )
        assertEquals(listOf("yes", "designated", "no"), unicodeWhitespace.osmTagValues("motorhome"))
        assertEquals(listOf("yes", "designated", "no"), unicodeWhitespace.osmTagValues("\u00A0Motorhome\u2003"))
        assertEquals(listOf("yes"), mapOf("\u00A0ä" to "yes").osmTagValues(" \u2003Ä\u00A0"))
        assertEquals(emptyList(), mapOf("\u0000motorhome" to "yes").osmTagValues("motorhome"))
        assertEquals(emptyList(), mapOf(" \u0000motorhome" to "yes").osmTagValues("motorhome"))
        assertEquals(listOf("yes"), mapOf("\u0000motorhome" to "yes").osmTagValues("\u0000motorhome"))
    }

    @Test
    fun blankRuleValuesAreDroppedWhenNormalizingOnlineAndOfflineRules() =
        runTest {
            val asked = mutableListOf<Pair<List<OsmTag>, Map<String, Set<String>>>>()
            val fakeSearch =
                object : OfflinePlaceSearch {
                    override suspend fun search(
                        query: String,
                        area: SearchArea,
                    ): List<OfflinePlace> = emptyList()

                    override suspend fun searchCategory(
                        tags: List<OsmTag>,
                        area: SearchArea,
                        requiredFacts: Map<String, Set<String>>,
                    ): List<OfflinePlace> {
                        asked += tags to requiredFacts
                        return emptyList()
                    }
                }
            val berlin = SearchArea(GeoPoint(52.5200, 13.4050), zoom = 14.0, halfDiagonalMeters = 1_500.0)

            val blanksWithValues =
                SearchCategory(
                    tags = listOf(OsmTag("amenity", "parking")),
                    kind = PlaceKind.Parking,
                    requiredFacts = mapOf(" Access " to setOf(" YES ", " ")),
                    tagFacts =
                        mapOf(
                            OsmTag("amenity", "parking") to
                                TagFacts(
                                    required = mapOf(" Motorhome " to setOf(" Yes ", " ")),
                                    refused = mapOf(" Fee " to setOf(" YES ", " "), " Lit " to setOf(" ")),
                                ),
                        ),
                )
            fakeSearch.searchCategoryByRules(blanksWithValues, berlin)
            assertEquals(
                listOf(
                    listOf(OsmTag("amenity", "parking")) to
                        mapOf("access" to setOf("yes"), "motorhome" to setOf("yes")),
                ),
                asked,
            )
            assertTrue(blanksWithValues.admits("amenity", "parking", mapOf("motorhome" to "yes")))
            assertFalse(blanksWithValues.admits("amenity", "parking", mapOf("motorhome" to "")))
            assertFalse(blanksWithValues.admits("amenity", "parking", mapOf("motorhome" to "yes", "fee" to "yes")))

            val onlyBlankRequired =
                SearchCategory(
                    tags = listOf(OsmTag("amenity", "fuel")),
                    kind = PlaceKind.Fuel,
                    requiredFacts = mapOf(" Fuel:LPG " to setOf(" ")),
                )
            asked.clear()
            assertEquals(emptyList(), fakeSearch.searchCategoryByRules(onlyBlankRequired, berlin))
            assertEquals(emptyList(), asked)

            val onlyBlankTagRequired =
                SearchCategory(
                    tags = listOf(OsmTag("tourism", "caravan_site"), OsmTag("amenity", "parking")),
                    kind = PlaceKind.CaravanSite,
                    tagFacts =
                        mapOf(
                            OsmTag("amenity", "parking") to TagFacts(required = mapOf("motorhome" to setOf(" "))),
                        ),
                )
            asked.clear()
            fakeSearch.searchCategoryByRules(onlyBlankTagRequired, berlin)
            assertEquals(
                listOf(listOf(OsmTag("tourism", "caravan_site")) to emptyMap()),
                asked,
            )
        }
}
