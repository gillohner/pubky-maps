package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDateTime
import okio.Path.Companion.toOkioPath
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapControlsUi
import to.pubky.maps.map.MapRegionsUi
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.map.StartSearch
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.regions.AndroidSqliteReader
import to.pubky.maps.offline.regions.Lock
import to.pubky.maps.offline.regions.PackFile
import to.pubky.maps.offline.regions.RegionNotice
import to.pubky.maps.offline.regions.RegionPack
import to.pubky.maps.offline.regions.RegionSearch
import to.pubky.maps.offline.regions.RegionsState
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.EventTime
import to.pubky.maps.search.PinakesPlace
import to.pubky.maps.search.PinakesTagFacet
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.Prominence
import to.pubky.maps.search.RecentSearch
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchRanking
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchScope
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.distanceText
import java.io.File
import java.nio.file.Files

/**
 * Screenshots of search (phone 412x915 dp, tablet 1280x800 dp, light and dark): the empty bar with
 * recent searches, typing with results, the results on the map, a picked place, typed coordinates and
 * search offline. The map is a flat placeholder: MapLibre cannot draw on the JVM, so the pins are not
 * in these pictures (the emulator test sees them).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class SearchScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        SmallPhone(320, 640),
        SplitPhone(280, 640),
        Tablet(1280, 800),
    }

    private fun capture(
        name: String,
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        val theme = if (dark) "dark" else "light"
        val variant = if (largeFont) "-large-font" else ""
        captureRoboImage(
            filePath = "screenshots/$name$variant-${device.name.lowercase()}-$theme.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = device.widthDp, heightDp = device.heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) {
            ScreenshotTheme { content() }
        }
    }

    /** The user stands near Zürich's main station. */
    private val here = GeoPoint(47.3779, 8.5403)

    private fun place(
        name: String?,
        lat: Double,
        lon: Double,
        osm: OsmId?,
        source: PlaceSource,
        category: String?,
        address: String?,
    ) = PlaceRef(
        uri = osm?.url ?: "geo:$lat,$lon",
        name = name,
        point = GeoPoint(lat, lon),
        osm = osm,
        source = source,
        zoom = 17.0,
        address = address,
        category = category,
    )

    private val kunsthaus =
        SearchResult(
            place(
                "Kunsthaus",
                47.3702241,
                8.5479797,
                OsmId(OsmType.Relation, 3768127),
                PlaceSource.Pinakes,
                "Museum",
                "Heimplatz 1, 8001 Zürich",
            ),
            photonRank = 0,
            pinakesRank = 0,
            collections = 2,
            prominence = Prominence.Landmark,
            kind = PlaceKind.Culture,
        )

    private val results =
        listOf(
            kunsthaus,
            SearchResult(
                place(
                    "Kunsthaus",
                    47.3698,
                    8.5483,
                    OsmId(OsmType.Node, 4878436674),
                    PlaceSource.Photon,
                    "Tram stop",
                    "Heimplatz, 8001 Zürich",
                ),
                photonRank = 1,
                prominence = Prominence.Minor,
                kind = PlaceKind.Transit,
            ),
            SearchResult(
                place(
                    "Kunsthaus",
                    47.3699,
                    8.5481,
                    OsmId(OsmType.Node, 1608392108),
                    PlaceSource.Photon,
                    "Bus stop",
                    "Heimplatz, 8001 Zürich",
                ),
                photonRank = 2,
                prominence = Prominence.Minor,
                kind = PlaceKind.Transit,
            ),
            SearchResult(
                place(
                    "Kunsthaus Zürich Shop",
                    47.3701,
                    8.5476,
                    OsmId(OsmType.Node, 7),
                    PlaceSource.Photon,
                    "Bookshop",
                    "Heimplatz 1, 8001 Zürich",
                ),
                photonRank = 3,
                kind = PlaceKind.Shop,
            ),
            SearchResult(
                place("Kunsthaus Aarau", 47.3904, 8.0457, OsmId(OsmType.Way, 8), PlaceSource.Photon, "Museum", "Aargauerplatz, 5000 Aarau"),
                photonRank = 4,
                prominence = Prominence.Landmark,
                kind = PlaceKind.Culture,
            ),
        )

    private val recents =
        listOf(
            RecentSearch(
                "conditorei schober",
                place(
                    "Conditorei schober",
                    47.3708689,
                    8.5418241,
                    OsmId(OsmType.Node, 270803095),
                    PlaceSource.Pinakes,
                    "Café",
                    "Napfgasse 4, 8001 Zürich",
                ),
            ),
            RecentSearch("zoo"),
            RecentSearch(
                "uetliberg",
                place("Uetliberg", 47.3494459, 8.4919649, OsmId(OsmType.Node, 29971007), PlaceSource.Photon, "Peak", "8143 Stallikon"),
            ),
            RecentSearch("47.37, 8.54"),
            RecentSearch("bahnhofstrasse 1"),
        )

    @Composable
    private fun Map(
        state: SearchState,
        credits: List<AttributionLink> = ServerDefaults.lists.searchAttribution(),
        now: PlaceClock? = null,
        userLocation: GeoPoint = here,
        start: SearchState? = null,
        startHint: String = "Choose start",
        placePage: PlacePageSlot? = null,
        controls: MapControlsUi = MapControlsUi(),
        regions: MapRegionsUi? = null,
    ) {
        PlaceholderMap(
            placePage = placePage,
            controls = controls,
            regions = regions,
            startSearch =
                start?.let {
                    StartSearch(
                        MapSearch(it, recents, userLocation = userLocation, actions = SearchActions(), credits = credits),
                        hint = startHint,
                    )
                },
            search =
                MapSearch(
                    state,
                    recents,
                    userLocation = userLocation,
                    // Signed in: the page offers the user's Bookmarks; the live map can zoom in for a kind of place's marks.
                    actions = SearchActions(onOpenSaved = {}, onZoomInForMarks = {}),
                    credits = credits,
                    now = now,
                ),
        )
    }

    private val emptyBar = SearchState(mode = SearchMode.Editing)

    private val typing =
        SearchState(
            mode = SearchMode.Editing,
            query = "kunsthaus",
            resultsQuery = "kunsthaus",
            results = results,
            photon = SourceState.Answered,
            pinakes = SourceState.Answered,
        )

    private val onMap = typing.copy(mode = SearchMode.Results)

    private val coordinates =
        PlaceRef(
            uri = "geo:47.37,8.54",
            name = null,
            point = GeoPoint(47.37, 8.54),
            osm = null,
            source = PlaceSource.Coordinates,
            zoom = 16.0,
            category = "Coordinates",
        )

    @Composable
    private fun Picked(
        place: PlaceRef,
        query: String,
    ) {
        val picked = SearchResult(place)
        Map(
            SearchState(mode = SearchMode.Selected, query = query, resultsQuery = query, results = listOf(picked), selected = picked),
            placePage =
                placeSlot(
                    PlacePageState(place, loading = emptySet()),
                    fixedPlaceContext(distance = distanceText(here, place.point)),
                ),
        )
    }

    // The route panel's search for the start: its own page over route planning, the map's search bar idle under it.
    @Test
    fun startRecentPhoneLight() = capture("search-start", Device.Phone, dark = false) { Map(SearchState(), start = emptyBar) }

    @Test
    fun startRecentPhoneDark() = capture("search-start", Device.Phone, dark = true) { Map(SearchState(), start = emptyBar) }

    @Test
    fun startRecentTabletLight() = capture("search-start", Device.Tablet, dark = false) { Map(SearchState(), start = emptyBar) }

    @Test
    fun startRecentTabletDark() = capture("search-start", Device.Tablet, dark = true) { Map(SearchState(), start = emptyBar) }

    @Test
    fun startDestinationLargeFontSplitPhoneLight() =
        capture("search-start-destination", Device.SplitPhone, dark = false, largeFont = true) {
            Map(SearchState(), start = emptyBar, startHint = "Choose destination")
        }

    @Test
    fun offlineSearchBarLargeFontSmallPhoneLight() =
        capture("search-offline-bar", Device.SmallPhone, dark = false, largeFont = true) {
            Map(
                SearchState(),
                controls = MapControlsUi(connected = false),
                regions =
                    MapRegionsUi(
                        offlineMode = true,
                        notice = RegionNotice.Download("zurich", "Zürich", 180_000_000),
                    ),
            )
        }

    @Test
    fun startTypingPhoneLight() = capture("search-start-typing", Device.Phone, dark = false) { Map(SearchState(), start = typing) }

    @Test
    fun startTypingTabletDark() = capture("search-start-typing", Device.Tablet, dark = true) { Map(SearchState(), start = typing) }

    @Test
    fun recentPhoneLight() = capture("search-recent", Device.Phone, dark = false) { Map(emptyBar) }

    @Test
    fun recentPhoneDark() = capture("search-recent", Device.Phone, dark = true) { Map(emptyBar) }

    @Test
    fun recentTabletLight() = capture("search-recent", Device.Tablet, dark = false) { Map(emptyBar) }

    @Test
    fun recentTabletDark() = capture("search-recent", Device.Tablet, dark = true) { Map(emptyBar) }

    @Test
    fun recentLargeFontPhoneLight() = capture("search-recent", Device.Phone, dark = false, largeFont = true) { Map(emptyBar) }

    @Test
    fun recentLargeFontPhoneDark() = capture("search-recent", Device.Phone, dark = true, largeFont = true) { Map(emptyBar) }

    @Test
    fun typingPhoneLight() = capture("search-typing", Device.Phone, dark = false) { Map(typing) }

    @Test
    fun typingPhoneDark() = capture("search-typing", Device.Phone, dark = true) { Map(typing) }

    @Test
    fun typingTabletLight() = capture("search-typing", Device.Tablet, dark = false) { Map(typing) }

    @Test
    fun typingTabletDark() = capture("search-typing", Device.Tablet, dark = true) { Map(typing) }

    @Test
    fun typingLargeFontPhoneLight() = capture("search-typing", Device.Phone, dark = false, largeFont = true) { Map(typing) }

    @Test
    fun resultsPhoneLight() = capture("search-results", Device.Phone, dark = false) { Map(onMap) }

    @Test
    fun resultsPhoneDark() = capture("search-results", Device.Phone, dark = true) { Map(onMap) }

    @Test
    fun resultsTabletLight() = capture("search-results", Device.Tablet, dark = false) { Map(onMap) }

    @Test
    fun resultsTabletDark() = capture("search-results", Device.Tablet, dark = true) { Map(onMap) }

    @Test
    fun resultsLargeFontPhoneLight() = capture("search-results", Device.Phone, dark = false, largeFont = true) { Map(onMap) }

    /** A search that runs with nothing listed yet: grey rows hold the results' place. */
    private val loading =
        SearchState(mode = SearchMode.Results, query = "kunsthaus", photon = SourceState.Loading, pinakes = SourceState.Loading)

    @Test
    fun loadingPhoneLight() = capture("search-loading", Device.Phone, dark = false) { Map(loading) }

    @Test
    fun loadingPhoneDark() = capture("search-loading", Device.Phone, dark = true) { Map(loading) }

    @Test
    fun loadingTabletLight() = capture("search-loading", Device.Tablet, dark = false) { Map(loading) }

    @Test
    fun loadingTabletDark() = capture("search-loading", Device.Tablet, dark = true) { Map(loading) }

    @Test
    fun placePhoneLight() = capture("search-place", Device.Phone, dark = false) { Picked(kunsthaus.place, "kunsthaus") }

    @Test
    fun placePhoneDark() = capture("search-place", Device.Phone, dark = true) { Picked(kunsthaus.place, "kunsthaus") }

    @Test
    fun placeTabletLight() = capture("search-place", Device.Tablet, dark = false) { Picked(kunsthaus.place, "kunsthaus") }

    @Test
    fun placeTabletDark() = capture("search-place", Device.Tablet, dark = true) { Picked(kunsthaus.place, "kunsthaus") }

    @Test
    fun coordinatesPhoneLight() = capture("search-coordinates", Device.Phone, dark = false) { Picked(coordinates, "47.37, 8.54") }

    @Test
    fun coordinatesPhoneDark() = capture("search-coordinates", Device.Phone, dark = true) { Picked(coordinates, "47.37, 8.54") }

    @Test
    fun coordinatesTabletLight() = capture("search-coordinates", Device.Tablet, dark = false) { Picked(coordinates, "47.37, 8.54") }

    @Test
    fun coordinatesTabletDark() = capture("search-coordinates", Device.Tablet, dark = true) { Picked(coordinates, "47.37, 8.54") }

    /** Typed coordinates before Search is pressed: one row, no network. */
    @Test
    fun coordinatesTypingPhoneLight() =
        capture("search-coordinates-typing", Device.Phone, dark = false) {
            val point = SearchResult(coordinates)
            Map(SearchState(mode = SearchMode.Editing, query = "47.37, 8.54", resultsQuery = "47.37, 8.54", results = listOf(point)))
        }

    /** Text that may be a plus code, after the typing pause: not searched as typed, the line says to press Search. */
    private val waitsForSearch = SearchState(mode = SearchMode.Editing, query = "WC2H", waitsForSearch = true)

    @Test
    fun waitsForSearchPhoneLight() = capture("search-waits-for-search", Device.Phone, dark = false) { Map(waitsForSearch) }

    @Test
    fun waitsForSearchPhoneDark() = capture("search-waits-for-search", Device.Phone, dark = true) { Map(waitsForSearch) }

    @Test
    fun waitsForSearchTabletLight() = capture("search-waits-for-search", Device.Tablet, dark = false) { Map(waitsForSearch) }

    @Test
    fun waitsForSearchTabletDark() = capture("search-waits-for-search", Device.Tablet, dark = true) { Map(waitsForSearch) }

    @Test
    fun waitsForSearchLargeFontPhoneLight() =
        capture("search-waits-for-search", Device.Phone, dark = false, largeFont = true) { Map(waitsForSearch) }

    @Test
    fun offlinePhoneLight() =
        capture("search-offline", Device.Phone, dark = false) {
            Map(
                SearchState(
                    mode = SearchMode.Editing,
                    query = "kunsthaus",
                    resultsQuery = "kunsthaus",
                    photon = SourceState.Unreachable,
                    pinakes = SourceState.Unreachable,
                ),
            )
        }

    @Test
    fun offlineTabletDark() =
        capture("search-offline", Device.Tablet, dark = true) {
            Map(
                SearchState(
                    mode = SearchMode.Editing,
                    query = "kunsthaus",
                    resultsQuery = "kunsthaus",
                    photon = SourceState.Unreachable,
                    pinakes = SourceState.Unreachable,
                ),
            )
        }

    /** Wednesday noon in Zürich: the museum is open, the bar opens in the evening. */
    private val wednesdayNoon = zurichClock(LocalDateTime(2026, 11, 25, 12, 0))

    /**
     * No connection: the places come from an offline area around Zürich's main station, which keeps
     * the opening hours of the museum and the bar.
     */
    private val fromOfflineMaps: SearchState
        get() {
            val offline =
                listOf(
                    OfflinePlace(
                        "Kunsthaus Zürich",
                        OsmId(OsmType.Relation, 3768127),
                        "tourism",
                        "museum",
                        "Museum",
                        GeoPoint(47.3702, 8.5480),
                        locality = "Hottingen, Zürich",
                    ),
                    OfflinePlace(
                        "Kunsthausstrasse",
                        null,
                        "highway",
                        "minor",
                        "Street",
                        GeoPoint(47.3697, 8.5486),
                        locality = "Hottingen, Zürich",
                    ),
                    OfflinePlace(
                        "Kunsthaus Bar",
                        OsmId(OsmType.Node, 4_012_345_678),
                        "amenity",
                        "bar",
                        "Bar",
                        GeoPoint(47.3705, 8.5476),
                        locality = "Altstadt, Zürich",
                    ),
                )
            val area = SearchArea(here, zoom = 15.0, halfDiagonalMeters = 1_500.0)
            return SearchState(
                mode = SearchMode.Editing,
                query = "kunsthaus",
                resultsQuery = "kunsthaus",
                results =
                    SearchRanking.rank("kunsthaus", area, emptyList(), emptyList(), offline).map { result ->
                        when (result.place.title) {
                            "Kunsthaus Zürich" -> result.copy(openingHours = "Tu,Fr-Su 10:00-18:00; We,Th 10:00-20:00")
                            "Kunsthaus Bar" -> result.copy(openingHours = "Mo-Sa 17:00-24:00")
                            else -> result
                        }
                    },
                photon = SourceState.Unreachable,
                pinakes = SourceState.Unreachable,
                offlineMaps = SourceState.Answered,
            )
        }

    @Composable
    private fun OfflineMapsResults() = Map(fromOfflineMaps, credits = ServerDefaults.lists.mapAttribution(), now = wednesdayNoon)

    @Test
    fun offlineMapsPhoneLight() = capture("search-offline-maps", Device.Phone, dark = false) { OfflineMapsResults() }

    @Test
    fun offlineMapsPhoneDark() = capture("search-offline-maps", Device.Phone, dark = true) { OfflineMapsResults() }

    @Test
    fun offlineMapsTabletLight() = capture("search-offline-maps", Device.Tablet, dark = false) { OfflineMapsResults() }

    @Test
    fun offlineMapsTabletDark() = capture("search-offline-maps", Device.Tablet, dark = true) { OfflineMapsResults() }

    @Test
    fun offlineMapsLargeFontPhoneLight() =
        capture("search-offline-maps", Device.Phone, dark = false, largeFont = true) { OfflineMapsResults() }

    /**
     * Without a connection, a street and a number typed in the made-up region of the pipeline's
     * tests: what its search file answers, read with Android's SQLite as on a phone, and ranked as
     * the app ranks it. The rows are the search's own, none written here: the house, the house of
     * the same address in the next town, the café at that address with its hours, and the street.
     */
    private val fromARegion: SearchState
        get() {
            val dir = Files.createTempDirectory("region-shot").toFile()
            val name = "seldwyla.search.db"
            val file = File("../shared/src/commonTest/fixtures/regions-search/$name").copyTo(File(dir, name))
            val pack =
                RegionPack(
                    "seldwyla",
                    "Seldwyla",
                    emptyList(),
                    7.9,
                    46.9,
                    8.2,
                    47.1,
                    listOf(PackFile("search", name, "https://example.org/$name", file.length(), "a".repeat(64))),
                    built = 500,
                    mapData = 1_000,
                    schema = "openmaptiles@3.16.0",
                )
            val phone = MutableStateFlow(RegionsState(loaded = true, installed = listOf(pack)))
            val regions =
                RegionSearch(
                    phone = phone,
                    pathOf = { _, packFile -> File(dir, packFile.name).toOkioPath() },
                    open = ::AndroidSqliteReader,
                    lock =
                        object : Lock {
                            override fun <T> withLock(block: () -> T): T = synchronized(this, block)
                        },
                    io = Dispatchers.Unconfined,
                )
            val area = SearchArea(GeoPoint(47.0005, 8.0005), zoom = 15.0, halfDiagonalMeters = 1_500.0)
            val query = "bahnhofstrasse 12"
            try {
                val found = runBlocking { regions.search(query, area) }.orEmpty()
                return SearchState(
                    mode = SearchMode.Editing,
                    query = query,
                    resultsQuery = query,
                    results =
                        SearchRanking.rank(query, area, emptyList(), emptyList(), found).map { result ->
                            val hours =
                                result.place.osm
                                    ?.let(regions::detailsOf)
                                    ?.facts
                                    ?.get("opening_hours")
                            if (hours == null) result else result.copy(openingHours = hours)
                        },
                    photon = SourceState.Unreachable,
                    pinakes = SourceState.Unreachable,
                    offlineMaps = SourceState.Answered,
                )
            } finally {
                phone.value = RegionsState(loaded = true)
                regions.closeGone()
                dir.deleteRecursively()
            }
        }

    @Composable
    private fun RegionResults() = Map(fromARegion, credits = ServerDefaults.lists.mapAttribution(), now = wednesdayNoon)

    @Test
    fun offlineRegionPhoneLight() = capture("search-offline-region", Device.Phone, dark = false) { RegionResults() }

    @Test
    fun offlineRegionPhoneDark() = capture("search-offline-region", Device.Phone, dark = true) { RegionResults() }

    @Test
    fun offlineRegionTabletLight() = capture("search-offline-region", Device.Tablet, dark = false) { RegionResults() }

    @Test
    fun offlineRegionTabletDark() = capture("search-offline-region", Device.Tablet, dark = true) { RegionResults() }

    @Test
    fun offlineRegionLargeFontPhoneLight() =
        capture("search-offline-region", Device.Phone, dark = false, largeFont = true) { RegionResults() }

    @Test
    fun pinakesMissingPhoneLight() =
        capture("search-pinakes-missing", Device.Phone, dark = false) {
            Map(typing.copy(results = results.drop(1), pinakes = SourceState.Unreachable))
        }

    /** "cafe" over Zürich's old town at zoom 16 (the recorded Photon answers): four cafés on screen, then elsewhere. */
    private val cafes =
        listOf(
            Triple("Café & Conditorei 1842", "Napfgasse 4, 8001 Zürich", GeoPoint(47.3714893, 8.5443699)),
            Triple("Café Zähringer", "Zähringerplatz 11, 8001 Zürich", GeoPoint(47.3735998, 8.5447955)),
            Triple("Café Wühre", "Stegengasse, 8001 Zürich", GeoPoint(47.3707416, 8.5418077)),
            Triple("Café Yucca", "Häringstrasse 20, 8001 Zürich", GeoPoint(47.374934, 8.5451911)),
            Triple("Cafe Neumärt", "Obmannamtsgasse, 8024 Zürich", GeoPoint(47.372784, 8.546731)),
            Triple("CafeBar", "Rämistrasse, 8092 Zürich", GeoPoint(47.3763204, 8.5480366)),
            Triple("Cafe Miyuko", "Bärengasse 20, 8001 Zürich", GeoPoint(47.3697504, 8.536579)),
            Triple("Cafe Oscar", "8001 Zürich", GeoPoint(47.3778329, 8.5396019)),
            Triple("Cafeteria UZH Plattenstrasse", "Plattenstrasse 14, 8032 Zürich", GeoPoint(47.3740968, 8.5526502)),
        ).mapIndexed { i, (name, address, point) ->
            SearchResult(
                place(name, point.lat, point.lon, OsmId(OsmType.Node, 100L + i), PlaceSource.Photon, "Café", address),
                photonRank = i,
                kind = PlaceKind.Cafe,
                inView = i < 4,
            )
        }

    /** Tuesday 8 December 2026, 19:30 in Zürich. */
    private val tuesdayEvening = zurichClock(LocalDateTime(2026, 12, 8, 19, 30))

    /**
     * "events" over Zürich's centre: the events Pinakes knows there, soonest first (ranked as the app
     * ranks them), one under way; the concert in Oerlikon is out of view, so it lists last.
     */
    private val events: SearchState
        get() {
            fun event(
                i: Int,
                name: String,
                point: GeoPoint,
                start: String,
                end: String,
                site: String,
                music: Boolean = false,
            ) = PinakesPlace(
                uri = "https://events.example/$i",
                name = name,
                point = point,
                type = if (music) "MusicEvent" else "Event",
                osm = null,
                collections = 0,
                rank = i,
                typePath = if (music) listOf("Thing", "Event", "MusicEvent") else listOf("Thing", "Event"),
                event = EventTime(kotlin.time.Instant.parse(start), kotlin.time.Instant.parse(end), site),
            )
            val cards =
                listOf(
                    event(
                        0,
                        "Bitcoin Meetup Zürich",
                        GeoPoint(47.376877, 8.538444),
                        "2026-12-09T18:00:00Z",
                        "2026-12-09T21:00:00Z",
                        "Meetup",
                    ),
                    event(
                        1,
                        "Offline Board Game Night",
                        GeoPoint(47.3741449, 8.5212099),
                        "2026-12-08T17:30:00Z",
                        "2026-12-08T21:00:00Z",
                        "Luma",
                    ),
                    event(
                        2,
                        "Annett Louisan @ Volkshaus",
                        GeoPoint(47.37546, 8.52722),
                        "2026-12-16T19:00:00Z",
                        "2026-12-16T23:00:00Z",
                        "Songkick",
                        true,
                    ),
                    event(
                        3,
                        "Noah Kahan @ Hallenstadion",
                        GeoPoint(47.41161, 8.55166),
                        "2026-12-11T18:00:00Z",
                        "2026-12-11T23:00:00Z",
                        "Songkick",
                        true,
                    ),
                    event(
                        4,
                        "Bitcoin Meetup Zürich",
                        GeoPoint(47.376877, 8.538444),
                        "2027-01-06T18:00:00Z",
                        "2027-01-06T21:00:00Z",
                        "Meetup",
                    ),
                )
            val view = GeoBox(west = 8.515, south = 47.365, east = 8.56, north = 47.385)
            val area = SearchArea(centre = GeoPoint(47.375, 8.5375), zoom = 14.0, halfDiagonalMeters = 2500.0, view = view)
            return SearchState(
                mode = SearchMode.Results,
                query = "events",
                resultsQuery = "events",
                results = SearchRanking.rank("events", area, emptyList(), cards),
                pinakes = SourceState.Answered,
                resultsViewKnown = true,
            )
        }

    @Composable
    private fun Events() = Map(events, now = tuesdayEvening)

    @Test
    fun eventsPhoneLight() = capture("search-events", Device.Phone, dark = false) { Events() }

    @Test
    fun eventsPhoneDark() = capture("search-events", Device.Phone, dark = true) { Events() }

    @Test
    fun eventsTabletLight() = capture("search-events", Device.Tablet, dark = false) { Events() }

    @Test
    fun eventsTabletDark() = capture("search-events", Device.Tablet, dark = true) { Events() }

    @Test
    fun eventsLargeFontPhoneLight() = capture("search-events", Device.Phone, dark = false, largeFont = true) { Events() }

    /** `#coffee` over Zürich's old town: tagged places and an upcoming tagged event together. */
    private val tagSearch: SearchState
        get() {
            val view = GeoBox(west = 8.53, south = 47.365, east = 8.55, north = 47.38)
            val area = SearchArea(centre = GeoPoint(47.3725, 8.543), zoom = 14.5, halfDiagonalMeters = 1200.0, view = view)
            val cards =
                listOf(
                    PinakesPlace(
                        uri = "https://www.openstreetmap.org/node/270803095",
                        name = "Conditorei schober",
                        point = GeoPoint(47.3708689, 8.5418241),
                        type = "CafeOrCoffeeShop",
                        osm = OsmId(OsmType.Node, 270803095),
                        collections = 3,
                        rank = 0,
                        typePath = listOf("Thing", "Place", "LocalBusiness", "FoodEstablishment", "CafeOrCoffeeShop"),
                    ),
                    PinakesPlace(
                        uri = "https://www.openstreetmap.org/node/633601362",
                        name = "Henrici",
                        point = GeoPoint(47.3726776, 8.5436817),
                        type = "CafeOrCoffeeShop",
                        osm = OsmId(OsmType.Node, 633601362),
                        collections = 1,
                        rank = 1,
                        typePath = listOf("Thing", "Place", "LocalBusiness", "FoodEstablishment", "CafeOrCoffeeShop"),
                    ),
                    PinakesPlace(
                        uri = "https://events.example/cupping",
                        name = "Coffee Cupping",
                        point = GeoPoint(47.3735, 8.544),
                        type = "Event",
                        osm = null,
                        collections = 1,
                        rank = 2,
                        typePath = listOf("Thing", "Event"),
                        event =
                            EventTime(
                                kotlin.time.Instant.parse("2026-12-16T18:00:00Z"),
                                kotlin.time.Instant.parse("2026-12-16T20:00:00Z"),
                                "Meetup",
                            ),
                    ),
                )
            return SearchState(
                mode = SearchMode.Results,
                query = "#coffee",
                resultsQuery = "#coffee",
                results = SearchRanking.rank("#coffee", area, emptyList(), cards),
                pinakes = SourceState.Answered,
                resultsViewKnown = true,
                tagFacets = listOf(PinakesTagFacet("coffee", 3), PinakesTagFacet("brunch", 1), PinakesTagFacet("cake", 1)),
            )
        }

    @Composable
    private fun TagSearch() = Map(tagSearch, now = tuesdayEvening)

    @Test
    fun tagSearchPhoneLight() = capture("search-tag", Device.Phone, dark = false) { TagSearch() }

    @Test
    fun tagSearchPhoneDark() = capture("search-tag", Device.Phone, dark = true) { TagSearch() }

    @Test
    fun tagSearchTabletLight() = capture("search-tag", Device.Tablet, dark = false) { TagSearch() }

    @Test
    fun tagSearchTabletDark() = capture("search-tag", Device.Tablet, dark = true) { TagSearch() }

    @Test
    fun tagSearchLargeFontPhoneLight() = capture("search-tag", Device.Phone, dark = false, largeFont = true) { TagSearch() }

    /** "cafes" filtered by the picked `#coffee` tag chip, with `#brunch` and `#cake` offered next to it. */
    private val filterChips: SearchState
        get() =
            tagSearch.copy(
                query = "cafes",
                resultsQuery = "cafes",
                results = tagSearch.results.take(2),
                filters = SearchFilters(tags = listOf("coffee")),
                tagFacets = listOf(PinakesTagFacet("coffee", 2), PinakesTagFacet("brunch", 1), PinakesTagFacet("cake", 1)),
            )

    @Test
    fun filterChipsPhoneLight() = capture("search-filter-chips", Device.Phone, dark = false) { Map(filterChips, now = tuesdayEvening) }

    @Test
    fun filterChipsPhoneDark() = capture("search-filter-chips", Device.Phone, dark = true) { Map(filterChips, now = tuesdayEvening) }

    @Test
    fun filterChipsTabletLight() = capture("search-filter-chips", Device.Tablet, dark = false) { Map(filterChips, now = tuesdayEvening) }

    @Test
    fun filterChipsTabletDark() = capture("search-filter-chips", Device.Tablet, dark = true) { Map(filterChips, now = tuesdayEvening) }

    @Test
    fun filterChipsLargeFontPhoneLight() =
        capture("search-filter-chips", Device.Phone, dark = false, largeFont = true) { Map(filterChips, now = tuesdayEvening) }

    /** The user stands in the middle of the old town's view. */
    private val oldTown = GeoPoint(47.3725, 8.544)

    /** A name four places to eat or drink share: each row has its kind's icon, not one fork and knife for all. */
    private val placesToEat =
        SearchState(
            mode = SearchMode.Results,
            query = "niederdorf",
            resultsQuery = "niederdorf",
            results =
                listOf(
                    Triple("Restaurant Niederdorf", "Restaurant", PlaceKind.Food),
                    Triple("Café Niederdorf", "Café", PlaceKind.Cafe),
                    Triple("Bar Niederdorf", "Bar", PlaceKind.Bar),
                    Triple("Bäckerei Niederdorf", "Bakery", PlaceKind.Bakery),
                ).mapIndexed { i, (name, category, kind) ->
                    SearchResult(
                        place(
                            name,
                            47.3725 + i / 2000.0,
                            8.5435,
                            OsmId(OsmType.Node, 200L + i),
                            PlaceSource.Photon,
                            category,
                            "Niederdorfstrasse ${10 + 2 * i}, 8001 Zürich",
                        ),
                        photonRank = i,
                        kind = kind,
                        inView = true,
                    )
                },
            photon = SourceState.Answered,
            pinakes = SourceState.Answered,
            resultsViewKnown = true,
        )

    @Test
    fun placesToEatPhoneLight() = capture("search-places-to-eat", Device.Phone, dark = false) { Map(placesToEat, userLocation = oldTown) }

    @Test
    fun placesToEatPhoneDark() = capture("search-places-to-eat", Device.Phone, dark = true) { Map(placesToEat, userLocation = oldTown) }

    /** "cafe" searched, no chip tapped: a kind of place, so This area once one is in view (SearchState.listedScope). */
    private val cafeSearch =
        SearchState(
            mode = SearchMode.Results,
            query = "cafe",
            resultsQuery = "cafe",
            results = cafes,
            photon = SourceState.Answered,
            pinakes = SourceState.Answered,
            resultsViewKnown = true,
        )

    /** This area unpicked over "cafe": the cafés in view, then those elsewhere, as a search for a name lists them. */
    private val inArea = cafeSearch.copy(scopePickedFor = "cafe")

    @Test
    fun inAreaPhoneLight() = capture("search-in-area", Device.Phone, dark = false) { Map(inArea, userLocation = oldTown) }

    @Test
    fun inAreaPhoneDark() = capture("search-in-area", Device.Phone, dark = true) { Map(inArea, userLocation = oldTown) }

    @Test
    fun inAreaTabletLight() = capture("search-in-area", Device.Tablet, dark = false) { Map(inArea, userLocation = oldTown) }

    @Test
    fun inAreaTabletDark() = capture("search-in-area", Device.Tablet, dark = true) { Map(inArea, userLocation = oldTown) }

    @Test
    fun inAreaTypingPhoneLight() =
        capture("search-in-area-typing", Device.Phone, dark = false) { Map(inArea.copy(mode = SearchMode.Editing), userLocation = oldTown) }

    @Test
    fun inAreaTypingLargeFontPhoneLight() =
        capture("search-in-area-typing", Device.Phone, dark = false, largeFont = true) {
            Map(inArea.copy(mode = SearchMode.Editing), userLocation = oldTown)
        }

    @Test
    fun noneInAreaPhoneLight() =
        capture("search-none-in-area", Device.Phone, dark = false) {
            Map(cafeSearch.copy(mode = SearchMode.Editing, results = cafes.drop(4)), userLocation = oldTown)
        }

    /** The map panned after the old town's cafés came in: "Search this area" under the bar. */
    private val movedFromArea = inArea.copy(mapMovedSinceAsked = true)

    @Test
    fun thisAreaPhoneLight() = capture("search-this-area", Device.Phone, dark = false) { Map(movedFromArea, userLocation = oldTown) }

    @Test
    fun thisAreaPhoneDark() = capture("search-this-area", Device.Phone, dark = true) { Map(movedFromArea, userLocation = oldTown) }

    @Test
    fun thisAreaTabletLight() = capture("search-this-area", Device.Tablet, dark = false) { Map(movedFromArea, userLocation = oldTown) }

    @Test
    fun thisAreaTabletDark() = capture("search-this-area", Device.Tablet, dark = true) { Map(movedFromArea, userLocation = oldTown) }

    @Test
    fun thisAreaLargeFontPhoneLight() =
        capture("search-this-area", Device.Phone, dark = false, largeFont = true) { Map(movedFromArea, userLocation = oldTown) }

    /**
     * "cafe" lists This area, as if picked: only the four cafés in the old town's view, the others
     * elsewhere left out.
     */
    private val onlyInArea = cafeSearch.copy(results = cafes.take(4), elsewhereLeftOut = true)

    @Test
    fun scopeThisAreaPhoneLight() =
        capture("search-scope-this-area", Device.Phone, dark = false) { Map(onlyInArea, userLocation = oldTown) }

    @Test
    fun scopeThisAreaPhoneDark() = capture("search-scope-this-area", Device.Phone, dark = true) { Map(onlyInArea, userLocation = oldTown) }

    @Test
    fun scopeThisAreaTabletLight() =
        capture("search-scope-this-area", Device.Tablet, dark = false) { Map(onlyInArea, userLocation = oldTown) }

    @Test
    fun scopeThisAreaTabletDark() =
        capture("search-scope-this-area", Device.Tablet, dark = true) { Map(onlyInArea, userLocation = oldTown) }

    @Test
    fun scopeThisAreaLargeFontPhoneLight() =
        capture("search-scope-this-area-typing", Device.Phone, dark = false, largeFont = true) {
            Map(onlyInArea.copy(mode = SearchMode.Editing), userLocation = oldTown)
        }

    @Test
    fun scopeNothingInAreaPhoneLight() =
        capture("search-scope-nothing-in-area", Device.Phone, dark = false) {
            Map(
                inArea.copy(scope = SearchScope.ThisArea, results = emptyList(), query = "cafe odeon", resultsQuery = "cafe odeon"),
                userLocation = oldTown,
            )
        }

    /** A kind of place with nothing listed: the line says the map marks them (the live map's badges, CategoryPins). */
    @Test
    fun categoryNothingListedPhoneLight() = categoryNothingListed(Device.Phone, dark = false)

    @Test
    fun categoryNothingListedPhoneDark() = categoryNothingListed(Device.Phone, dark = true)

    @Test
    fun categoryNothingListedTabletLight() = categoryNothingListed(Device.Tablet, dark = false)

    @Test
    fun categoryNothingListedTabletDark() = categoryNothingListed(Device.Tablet, dark = true)

    private fun categoryNothingListed(
        device: Device,
        dark: Boolean,
    ) = capture("search-category-nothing-listed", device, dark) {
        // The map has read its marks in the area: none to list, so the sheet sits low over them.
        Map(cafeSearch.copy(results = emptyList(), marksRead = true), userLocation = oldTown)
    }

    @Test
    fun categoryZoomInPhoneLight() = categoryZoomIn(Device.Phone, dark = false)

    @Test
    fun categoryZoomInPhoneDark() = categoryZoomIn(Device.Phone, dark = true)

    @Test
    fun categoryZoomInTabletLight() = categoryZoomIn(Device.Tablet, dark = false)

    @Test
    fun categoryZoomInTabletDark() = categoryZoomIn(Device.Tablet, dark = true)

    @Test
    fun categoryZoomInLargeFontPhoneLight() = categoryZoomIn(Device.Phone, dark = false, largeFont = true)

    private fun categoryZoomIn(
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
    ) = capture("search-category-zoom-in", device, dark, largeFont = largeFont) {
        // A whole city in view: the tiles hold almost no cafés, so the line says to zoom in and offers it.
        Map(cafeSearch.copy(results = emptyList(), marksRead = true, mapTooFarForMarks = true), userLocation = oldTown)
    }

    /**
     * A kind of place Photon lists one of in view: This area lists it, then the places the map marks
     * there (from its tiles, with no address), nearest the centre first; the cafés elsewhere are left out.
     */
    private val marked =
        cafeSearch.copy(
            results = cafes.drop(1).take(1),
            elsewhereLeftOut = true,
            marked =
                listOf(
                    Triple(901L, "Café Henrici", GeoPoint(47.37275, 8.54405)),
                    Triple(902L, "Café Rathaus", GeoPoint(47.37185, 8.54285)),
                    Triple(903L, "Kafi Schoffel", GeoPoint(47.37085, 8.54235)),
                ).map { (id, name, point) ->
                    SearchResult(
                        place(name, point.lat, point.lon, OsmId(OsmType.Node, id), PlaceSource.Map, "Café", address = null),
                        kind = PlaceKind.Cafe,
                        inView = true,
                    )
                },
        )

    @Test
    fun categoryMarkedPhoneLight() = capture("search-category-marked", Device.Phone, dark = false) { Map(marked, userLocation = oldTown) }

    @Test
    fun categoryMarkedPhoneDark() = capture("search-category-marked", Device.Phone, dark = true) { Map(marked, userLocation = oldTown) }

    @Test
    fun categoryMarkedTabletLight() = capture("search-category-marked", Device.Tablet, dark = false) { Map(marked, userLocation = oldTown) }

    @Test
    fun categoryMarkedTabletDark() = capture("search-category-marked", Device.Tablet, dark = true) { Map(marked, userLocation = oldTown) }

    /** "Everywhere" picked: the best matches in one list, those just outside the view among them. */
    private val everywhere =
        inArea.copy(
            scope = SearchScope.Everywhere,
            results = cafes.sortedBy { distanceMeters(oldTown, it.place.point!!) },
        )

    @Test
    fun scopeEverywherePhoneLight() =
        capture("search-scope-everywhere", Device.Phone, dark = false) { Map(everywhere, userLocation = oldTown) }

    @Test
    fun scopeEverywhereTabletDark() =
        capture("search-scope-everywhere", Device.Tablet, dark = true) { Map(everywhere, userLocation = oldTown) }
}
