package to.pubky.maps.offline.regions

import to.pubky.maps.config.ServerEntry
import to.pubky.maps.map.MapRestView
import to.pubky.maps.map.customAreaInView
import to.pubky.maps.map.mapRegionNotice
import to.pubky.maps.map.mapStyleList
import to.pubky.maps.offline.AreaBounds
import to.pubky.maps.offline.OfflineMap
import to.pubky.maps.offline.OfflineMapStatus
import to.pubky.maps.offline.OfflineMapsState
import to.pubky.maps.offline.complete
import to.pubky.maps.offline.holds
import to.pubky.maps.offline.tileBounds
import to.pubky.maps.offline.wholeAreaBounds
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RegionNoticeTest {
    // Two squares side by side, and a small one inside the first, with a hole.
    private val boundaries =
        RegionBoundaries.parse(
            """{"type":"FeatureCollection","features":[
            {"type":"Feature","id":"west","properties":{"id":"west"},"geometry":{"type":"Polygon","coordinates":[[[0,0],[10,0],[10,10],[0,10],[0,0]]]}},
            {"type":"Feature","id":"east","properties":{"id":"east"},"geometry":{"type":"MultiPolygon","coordinates":[[[[10,0],[20,0],[20,10],[10,10],[10,0]]]]}},
            {"type":"Feature","id":"city","properties":{"id":"city"},"geometry":{"type":"Polygon","coordinates":[[[2,2],[6,2],[6,6],[2,6],[2,2]],[[3,3],[4,3],[4,4],[3,4],[3,3]]]}}
            ]}""",
        )!!

    private val tree =
        treeOf(
            manifestJson(
                regions =
                    listOf(
                        regionJson("europe", "Europe", null, files = false, bbox = "[0,0,20,10]"),
                        regionJson("west", "West", "europe", size = 1_000_000, seed = 1, bbox = "[0,0,10,10]"),
                        regionJson("east", "East", "europe", size = 2_000_000, seed = 2, bbox = "[10,0,20,10]"),
                        regionJson("city", "City", "europe", size = 500_000, seed = 3, bbox = "[2,2,6,6]"),
                    ).joinToString(","),
            ),
        )

    // The regions' style draws OpenMapTiles packs only.
    private fun packOf(id: String) = tree.packOf(tree[id]!!, external = false).copy(schema = "openmaptiles@3.16.0")

    private val lightStyle = "https://a/liberty"
    private val darkStyle = "https://a/dark"
    private val activeStyles = setOf(lightStyle)
    private val empty = RegionsState(loaded = true)

    private fun notice(
        lon: Double,
        lat: Double,
        phone: RegionsState = empty,
        zoom: Double = 10.0,
        offline: Boolean = true,
        dismissed: Set<String> = emptySet(),
        ready: String? = null,
        areas: List<to.pubky.maps.offline.AreaBounds> = emptyList(),
    ) = regionNotice(offline, zoom, lon, lat, tree, boundaries, phone, dismissed, ready, areas)

    @Test
    fun findsTheSmallestRegionAroundAPoint() {
        assertEquals("city", boundaries.smallestAt(5.0, 5.0, listOf("west", "east", "city")))
        // In the city's hole: only the country.
        assertEquals("west", boundaries.smallestAt(3.5, 3.5, listOf("west", "east", "city")))
        assertEquals("east", boundaries.smallestAt(15.0, 5.0, listOf("west", "east", "city")))
        assertNull(boundaries.smallestAt(25.0, 5.0, listOf("west", "east", "city")))
        assertNull(RegionBoundaries.parse("not json"))
    }

    @Test
    fun offersTheRegionOnlyOfflineAndFromZoom7() {
        assertEquals(RegionNotice.Download("city", "City", 550_000), notice(5.0, 5.0))
        assertEquals("Download City\u00A0· 0.6 MB", notice(5.0, 5.0)!!.text())
        // Online with Offline mode off: never.
        assertNull(notice(5.0, 5.0, offline = false))
        // Further out than zoom 7, with nothing on the phone: no map at all.
        assertEquals(RegionNotice.NoMap, notice(5.0, 5.0, zoom = 6.0))
        // With the world map it draws there.
        assertNull(notice(5.0, 5.0, zoom = 6.0, phone = empty.copy(world = tree.worldPack())))
    }

    @Test
    fun saysNothingWhereARegionOnThePhoneDraws() {
        val phone = empty.copy(installed = listOf(packOf("west")))
        // The city lies in West, which is on the phone.
        assertNull(notice(5.0, 5.0, phone))
        assertEquals(RegionNotice.Download("east", "East", 2_200_000), notice(15.0, 5.0, phone))
    }

    @Test
    fun followsTheRegionsDownload() {
        fun with(
            phase: DownloadPhase,
            done: Long = 0,
        ) = empty.copy(downloads = listOf(RegionDownload(packOf("city"), phase, done, auto = false)))
        assertEquals(RegionNotice.Waiting("city", "City", WaitReason.WiFi), notice(5.0, 5.0, with(DownloadPhase.Waiting(WaitReason.WiFi))))
        assertEquals("City waits for Wi-Fi", notice(5.0, 5.0, with(DownloadPhase.Waiting(WaitReason.WiFi)))!!.text())
        assertEquals("City waits for a connection", notice(5.0, 5.0, with(DownloadPhase.Waiting(WaitReason.Connection)))!!.text())
        assertEquals(RegionNotice.Downloading("city", "City", 42), notice(5.0, 5.0, with(DownloadPhase.Downloading, done = 231_000)))
        assertEquals("City\u00A0· 42 %", notice(5.0, 5.0, with(DownloadPhase.Downloading, done = 231_000))!!.text())
        assertEquals(RegionNotice.Failed("city", "City"), notice(5.0, 5.0, with(DownloadPhase.Failed("x"))))
        val done = empty.copy(installed = listOf(packOf("city")))
        assertEquals(RegionNotice.Ready("City"), notice(5.0, 5.0, done, ready = "city"))
        assertEquals("City is ready", RegionNotice.Ready("City").text())
        assertNull(notice(5.0, 5.0, done))
    }

    @Test
    fun aPackTheStyleDoesNotDrawLeavesNoMap() {
        val shortbread = tree.packOf(tree["city"]!!, external = false).copy(schema = "shortbread@1.1")
        assertEquals(RegionNotice.NoMap, notice(5.0, 5.0, empty.copy(installed = listOf(shortbread))))
    }

    @Test
    fun aCustomAreaThatHoldsTheCentreDrawsTheMapThere() {
        val area =
            to.pubky.maps.offline
                .AreaBounds(4.5, 4.5, 5.5, 5.5)
        // Without it the city would be offered; with it, nothing is said there.
        assertNull(notice(5.0, 5.0, areas = listOf(area)))
        // No list on the phone, no region: no "No map" over the area either.
        assertNull(regionNotice(true, 10.0, 5.0, 5.0, null, null, empty, areas = listOf(area)))
        assertEquals(RegionNotice.NoMap, regionNotice(true, 10.0, 8.0, 8.0, null, null, empty, areas = listOf(area)))
    }

    @Test
    fun onlyAnAreaWhoseMapIsWholeCounts() {
        fun area(status: to.pubky.maps.offline.OfflineMapStatus) =
            to.pubky.maps.offline
                .OfflineMap(
                    "a",
                    "Lugano",
                    1,
                    status,
                    1,
                    bounds =
                        to.pubky.maps.offline
                            .AreaBounds(4.5, 4.5, 5.5, 5.5),
                    styles = activeStyles,
                )
        val paused =
            area(
                to.pubky.maps.offline.OfflineMapStatus
                    .Paused(64),
            )
        val pausedUpdate =
            area(
                to.pubky.maps.offline.OfflineMapStatus
                    .Paused(99, update = true),
            )
        val downloading =
            area(
                to.pubky.maps.offline.OfflineMapStatus
                    .Downloading(5),
            )
        val tooLarge = area(to.pubky.maps.offline.OfflineMapStatus.TooLarge)
        val updating =
            area(
                to.pubky.maps.offline.OfflineMapStatus
                    .Downloading(40, update = true),
            )
        val ready = area(to.pubky.maps.offline.OfflineMapStatus.Ready)
        assertEquals(
            listOf(false, true, false, false, true, true),
            listOf(paused, pausedUpdate, downloading, tooLarge, updating, ready).map { it.complete },
        )

        // What the map counts (MapRoute reads wholeAreaBounds): a paused area leaves the city's chip
        // in place; a ready one, or one whose update is running or paused, draws the map there.
        fun counted(vararg maps: to.pubky.maps.offline.OfflineMap) =
            to.pubky.maps.offline
                .wholeAreaBounds(
                    to.pubky.maps.offline.OfflineMapsState
                        .Ready(maps.toList()),
                    activeStyles,
                )
        assertEquals(
            RegionNotice.Download("city", "City", 550_000),
            notice(5.0, 5.0, areas = counted(paused, downloading, tooLarge)),
        )
        assertNull(notice(5.0, 5.0, areas = counted(pausedUpdate)))
        assertNull(notice(5.0, 5.0, areas = counted(paused, ready)))
        assertNull(notice(5.0, 5.0, areas = counted(updating)))
        assertEquals(
            emptyList(),
            to.pubky.maps.offline
                .wholeAreaBounds(null, activeStyles),
        )
    }

    @Test
    fun aDismissedChipLeavesNoMapBehind() {
        assertEquals(RegionNotice.NoMap, notice(5.0, 5.0, dismissed = setOf("city")))
        assertEquals("No map of this area on this phone", RegionNotice.NoMap.text())
    }

    @Test
    fun withoutAListOrBoundariesItSaysTheMapIsMissing() {
        assertEquals(RegionNotice.NoMap, regionNotice(true, 10.0, 5.0, 5.0, null, null, empty))
        val phone = empty.copy(installed = listOf(packOf("west")))
        assertNull(regionNotice(true, 10.0, 5.0, 5.0, null, null, phone))
    }

    @Test
    fun theMapTriesTheRegionsStyleWhereItShould() {
        val online = listOf(ServerEntry("Liberty", "https://a/liberty"), ServerEntry("Colorful", "https://b/colorful"))
        val regions = regionsStyle(dark = false)
        assertEquals(listOf(regions), mapStyleList(online, regions, offlineMode = true, hasRegions = false, connected = true))
        assertEquals(online, mapStyleList(online, regions, offlineMode = false, hasRegions = false, connected = false))
        assertEquals(online + regions, mapStyleList(online, regions, offlineMode = false, hasRegions = true, connected = true))
        assertEquals(listOf(regions) + online, mapStyleList(online, regions, offlineMode = false, hasRegions = true, connected = false))
        assertTrue(mapStyleList(online, regions, offlineMode = true, hasRegions = true, connected = true).single() == regions)
        // Over a custom area the online styles come first, their kept copy draws it; in Offline mode too.
        assertEquals(
            online + regions,
            mapStyleList(online, regions, offlineMode = true, hasRegions = true, connected = true, areaInView = true),
        )
        assertEquals(
            online + regions,
            mapStyleList(online, regions, offlineMode = false, hasRegions = true, connected = false, areaInView = true),
        )
        assertEquals(
            online + regions,
            mapStyleList(online, regions, offlineMode = true, hasRegions = false, connected = false, areaInView = true),
        )
        // Online with Offline mode off and no regions, an area changes nothing.
        assertEquals(online, mapStyleList(online, regions, offlineMode = false, hasRegions = false, connected = true, areaInView = true))
        assertEquals(online, mapStyleList(online, regions, offlineMode = false, hasRegions = false, connected = false, areaInView = true))
    }

    @Test
    fun wholeAreaBoundsCoversTheZoom14TilesAndSilencesTheNoticeAroundTheEdge() {
        val zurichFrame = AreaBounds(west = 8.5398, south = 47.3741, east = 8.5436, north = 47.3779)
        val area = OfflineMap("z", "Fixture Town", 1, OfflineMapStatus.Ready, 1, bounds = zurichFrame, styles = activeStyles)
        val whole = wholeAreaBounds(OfflineMapsState.Ready(listOf(area)), activeStyles)
        // (8.5405, 47.3785) lies just north of the picker's frame yet inside its downloaded z14 tile.
        assertFalse(zurichFrame.holds(8.5405, 47.3785))
        assertTrue(tileBounds(zurichFrame).holds(8.5405, 47.3785))
        assertEquals(listOf(tileBounds(zurichFrame)), whole)

        // When that point falls inside a region, the custom area's z14 tile still silences the chip.
        val boxInCity = AreaBounds(west = 4.99, south = 4.99, east = 5.01, north = 5.01)
        val edgePointLon = 5.0
        val edgePointLat = tileBounds(boxInCity).north - 0.0005
        assertFalse(boxInCity.holds(edgePointLon, edgePointLat))
        val cityArea = OfflineMap("c", "City Area", 1, OfflineMapStatus.Ready, 1, bounds = boxInCity, styles = activeStyles)
        assertNull(notice(edgePointLon, edgePointLat, areas = wholeAreaBounds(OfflineMapsState.Ready(listOf(cityArea)), activeStyles)))
    }

    @Test
    fun customAreaInViewChecksOverlapOnlyWithoutRegionsAndFromZoom7() {
        val frame = AreaBounds(west = 8.5398, south = 47.3741, east = 8.5436, north = 47.3779)
        val areas =
            wholeAreaBounds(
                OfflineMapsState.Ready(
                    listOf(OfflineMap("z", "Zurich", 1, OfflineMapStatus.Ready, 1, bounds = frame, styles = activeStyles)),
                ),
                activeStyles,
            )
        val tiles = areas.single()
        // Inside the z14 tile box: active both with and without regions.
        val inside = MapRestView(8.5405, 47.3785, zoom = 14.8)
        assertTrue(customAreaInView(inside, areas, hasRegions = false))
        assertTrue(customAreaInView(inside, areas, hasRegions = true))

        // Just outside the z14 tile box, with the area still touching the visible map.
        val nearby = AreaBounds(west = tiles.east - 0.001, south = tiles.south, east = tiles.east + 0.02, north = tiles.north)
        val nearbyRest = MapRestView(tiles.east + 0.01, tiles.centerLat, zoom = 14.0, view = nearby)
        assertTrue(customAreaInView(nearbyRest, areas, hasRegions = false))
        assertTrue(customAreaInView(nearbyRest.copy(zoom = RegionNotice.MIN_ZOOM), areas, hasRegions = false))
        assertFalse(customAreaInView(nearbyRest, areas, hasRegions = true))
        // Further out than zoom 7, or without visible bounds outside the box: false.
        assertFalse(customAreaInView(nearbyRest.copy(zoom = 6.5), areas, hasRegions = false))
        assertFalse(customAreaInView(nearbyRest.copy(view = null), areas, hasRegions = false))
        // Disjoint view or missing rest/areas: false.
        val farView = AreaBounds(west = 9.0, south = 47.0, east = 9.1, north = 47.1)
        assertFalse(customAreaInView(MapRestView(9.05, 47.05, zoom = 14.0, view = farView), areas, hasRegions = false))
        assertFalse(customAreaInView(null, areas, hasRegions = false))
        assertFalse(customAreaInView(inside, emptyList(), hasRegions = false))
    }

    // What the map shows at a resting view: whether a custom area keeps its map drawn, and the notice.
    // [connected]: Offline mode on with a connection; else no connection with Offline mode off.
    private fun shownAt(
        rest: MapRestView,
        areas: List<AreaBounds>,
        phone: RegionsState = empty,
        connected: Boolean = true,
    ): Pair<Boolean, RegionNotice?> =
        customAreaInView(rest, areas, phone.hasRegionsOrWorld()) to
            mapRegionNotice(
                offlineMode = connected,
                connected = connected,
                rest = rest,
                tree = tree,
                boundaries = boundaries,
                phone = phone,
                dismissed = emptySet(),
                ready = null,
                areas = areas,
            )

    private fun RegionsState.hasRegionsOrWorld() = installed.isNotEmpty() || world != null

    private fun readyAreas(vararg frames: AreaBounds) =
        wholeAreaBounds(
            OfflineMapsState.Ready(
                frames.mapIndexed { i, frame ->
                    OfflineMap("a$i", "Area $i", 1, OfflineMapStatus.Ready, 1, bounds = frame, styles = activeStyles)
                },
            ),
            activeStyles,
        )

    @Test
    fun anAreaTouchingOneCornerOfTheViewKeepsItsMapButNotTheNotice() {
        // Nairobi, where the fixture list has no region: the phone holds no map at the centre.
        val area = readyAreas(AreaBounds(west = 36.81, south = -1.29, east = 36.82, north = -1.28)).single()
        // The view's south-west corner is the area's north-east corner.
        val touching = AreaBounds(west = area.east, south = area.north, east = area.east + 0.02, north = area.north + 0.04)
        val rest = MapRestView(touching.centerLon, touching.centerLat, zoom = 14.0, view = touching)
        assertEquals(true to RegionNotice.NoMap, shownAt(rest, listOf(area)))
        // A sliver of the area in the corner: the same.
        val sliver = touching.copy(west = area.east - 0.001, south = area.north - 0.001)
        assertEquals(true to RegionNotice.NoMap, shownAt(rest.copy(view = sliver), listOf(area)))
        // Without a connection, Offline mode off: the same.
        assertEquals(true to RegionNotice.NoMap, shownAt(rest, listOf(area), connected = false))
    }

    @Test
    fun twoAreasWithAGapAtTheCentreKeepTheNotice() {
        val areas =
            readyAreas(
                AreaBounds(west = 100.49, south = 13.74, east = 100.495, north = 13.745),
                AreaBounds(west = 100.56, south = 13.74, east = 100.565, north = 13.745),
            )
        val (left, right) = areas
        assertTrue(left.east < right.west)
        // Bangkok, the view from inside one area to inside the other, its centre in the gap between them.
        val view = AreaBounds(west = left.east - 0.005, south = left.south, east = right.west + 0.005, north = left.north)
        val gap = MapRestView((left.east + right.west) / 2, left.centerLat, zoom = 13.0, view = view)
        assertFalse(areas.any { it.holds(gap.lon, gap.lat) })
        assertEquals(true to RegionNotice.NoMap, shownAt(gap, areas))
        // Panned into one of them: its map, no notice.
        assertEquals(true to null, shownAt(gap.copy(lon = left.east - 0.001), areas))

        // Two areas in neighbouring tiles that cover the view between them: the seam at the centre is in both.
        val next = readyAreas(AreaBounds(west = left.east + 0.001, south = 13.74, east = left.east + 0.002, north = 13.745)).single()
        assertEquals(left.east, next.west)
        val seam = MapRestView(left.east, left.centerLat, zoom = 15.0, view = view.copy(west = left.east - 0.005, east = left.east + 0.005))
        assertEquals(true to null, shownAt(seam, listOf(left, next)))
    }

    @Test
    fun anAreaAtTheEdgeLeavesTheRegionAtTheCentreItsChipAndDownload() {
        // An area next to the centre, inside the city region: the centre is not in its tile box.
        val area = readyAreas(AreaBounds(west = 4.95, south = 4.99, east = 4.96, north = 5.0)).single()
        val view = AreaBounds(west = area.east - 0.003, south = area.south, east = area.east + 0.03, north = area.north)
        val rest = MapRestView(area.east + 0.012, area.centerLat, zoom = 14.0, view = view)
        assertFalse(area.holds(rest.lon, rest.lat))

        fun with(
            phase: DownloadPhase,
            done: Long = 0,
        ) = empty.copy(downloads = listOf(RegionDownload(packOf("city"), phase, done, auto = false)))
        assertEquals(true to RegionNotice.Download("city", "City", 550_000), shownAt(rest, listOf(area)))
        assertEquals(
            true to RegionNotice.Downloading("city", "City", 42),
            shownAt(rest, listOf(area), with(DownloadPhase.Downloading, 231_000)),
        )
        assertEquals(true to RegionNotice.Failed("city", "City"), shownAt(rest, listOf(area), with(DownloadPhase.Failed("x"))))
        assertEquals(
            true to RegionNotice.Waiting("city", "City", WaitReason.Connection),
            shownAt(rest, listOf(area), with(DownloadPhase.Waiting(WaitReason.Connection)), connected = false),
        )
        // At the area's centre: its map, nothing said.
        assertEquals(true to null, shownAt(rest.copy(lon = area.centerLon), listOf(area), with(DownloadPhase.Downloading, 231_000)))
    }

    @Test
    fun shibuyaFromTheEmulatorRunSaysWhatThePhoneHoldsAtTheCentre() {
        // The custom area framed around Shibuya station; MapLibre keeps its whole zoom-14 tile.
        val area = readyAreas(AreaBounds(west = 139.698, south = 35.658, east = 139.702, north = 35.662)).single()
        assertEquals(35.6573, area.south, 0.0001)
        // About the emulator's view at zoom 16.2 on a 412 x 915 dp phone: its centre near Dogenzaka-ue,
        // 55 m south of the tile, its lower part outside the area.
        val centreLat = area.south - 0.0005
        val view = AreaBounds(west = 139.6976, south = centreLat - 0.0035, east = 139.7014, north = centreLat + 0.0035)
        val rest = MapRestView(139.6995, centreLat, zoom = 16.2, view = view)
        // The style keeps the area's map; the notice says the phone holds no map at the centre.
        assertEquals(true to RegionNotice.NoMap, shownAt(rest, listOf(area)))
        assertEquals(true to RegionNotice.NoMap, shownAt(rest, listOf(area), connected = false))
        // Moved 66 m north, the centre is in the tile: no notice.
        assertEquals(true to null, shownAt(rest.copy(lat = area.south + 0.0001), listOf(area)))
    }

    @Test
    fun aPausedUpdateKeepsItsAreasMapInOfflineMode() {
        // An update that stopped off Wi-Fi or with the app still has its tiles on the phone: without a
        // region there, dropping the area would leave the map empty in Offline mode.
        val frame = AreaBounds(west = 4.95, south = 4.95, east = 5.05, north = 5.05)
        val pausedUpdate =
            OfflineMap(
                id = "u",
                name = "City Area",
                createdAt = 1,
                status = OfflineMapStatus.Paused(99, update = true),
                bytes = 1,
                bounds = frame,
                styles = activeStyles,
            )
        val counted = wholeAreaBounds(OfflineMapsState.Ready(listOf(pausedUpdate)), activeStyles)
        assertEquals(listOf(tileBounds(frame)), counted)

        val online = listOf(ServerEntry("Liberty", lightStyle))
        val regions = regionsStyle(dark = false)
        val insideCity = MapRestView(5.0, 5.0, zoom = 14.0, view = frame)
        val (picksStyle, cityNotice) = shownAt(insideCity, counted)
        assertTrue(picksStyle)
        assertEquals(
            online + regions,
            mapStyleList(
                online,
                regions,
                offlineMode = true,
                hasRegions = false,
                connected = true,
                areaInView = picksStyle,
            ),
        )
        assertNull(cityNotice)
    }

    @Test
    fun anAreaWhoseStyleWasRemovedFromSettingsNeitherPicksTheStyleNorHidesTheNotice() {
        val frame = AreaBounds(west = 4.95, south = 4.95, east = 5.05, north = 5.05)
        val area =
            OfflineMap(
                id = "a",
                name = "City Area",
                createdAt = 1,
                status = OfflineMapStatus.Ready,
                bytes = 1,
                bounds = frame,
                styles = setOf(lightStyle, darkStyle),
            )
        val state = OfflineMapsState.Ready(listOf(area))
        val insideCity = MapRestView(5.0, 5.0, zoom = 14.0, view = frame)
        val regions = regionsStyle(dark = false)

        // While the light style is configured, the area picks it and silences the notice.
        val lightCounted = wholeAreaBounds(state, activeStyles)
        assertEquals(true to null, shownAt(insideCity, lightCounted))

        // Once the light style is removed from Settings, light theme ignores the area.
        val otherLight = setOf("https://b/colorful")
        val afterRemoval = wholeAreaBounds(state, otherLight)
        assertEquals(emptyList(), afterRemoval)
        val (picksAfterRemoval, noticeAfterRemoval) = shownAt(insideCity, afterRemoval)
        assertFalse(picksAfterRemoval)
        assertEquals(
            listOf(regions),
            mapStyleList(
                listOf(ServerEntry("Colorful", "https://b/colorful")),
                regions,
                offlineMode = true,
                hasRegions = false,
                connected = true,
                areaInView = picksAfterRemoval,
            ),
        )
        assertEquals(RegionNotice.Download("city", "City", 550_000), noticeAfterRemoval)

        // Switching to dark theme where its dark style stays configured still keeps the area active.
        val darkCounted = wholeAreaBounds(state, setOf(darkStyle))
        assertEquals(true to null, shownAt(insideCity, darkCounted))

        // An area with no known pack styles is also excluded.
        assertEquals(emptyList(), wholeAreaBounds(OfflineMapsState.Ready(listOf(area.copy(styles = emptySet()))), activeStyles))
    }
}
