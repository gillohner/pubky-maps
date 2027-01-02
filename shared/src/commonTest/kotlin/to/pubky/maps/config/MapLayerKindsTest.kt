package to.pubky.maps.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Layers panel's choices: what is kept, what the map draws of them, and what each list holds. */
class MapLayerKindsTest {
    private val codec = SettingsCodec()

    @Test
    fun theMapStartsWithTheBaseMapPubkyPlacesAndBookmarks() {
        val settings = AppSettings()
        assertEquals(MapType.Default, settings.mapType)
        assertEquals(setOf(MapDetail.PubkyPlaces, MapDetail.Bookmarks), settings.detailsOn)
        assertEquals(MapLayerChoice.DEFAULT_DETAILS, settings.detailsOn)
        assertNull(MapLayerChoice.atStart().changedFromDefault)
    }

    @Test
    fun aDetailSwitchedBackToItsDefaultIsNotKept() {
        val off = AppSettings().withDetail(MapDetail.PubkyPlaces, false)
        assertEquals(mapOf(MapDetail.PubkyPlaces to false), off.mapDetails)
        assertEquals(AppSettings(), off.withDetail(MapDetail.PubkyPlaces, true))
        val hiking = AppSettings().withDetail(MapDetail.Hiking, true)
        assertTrue(hiking.isDetailOn(MapDetail.Hiking))
        assertEquals(AppSettings(), hiking.withDetail(MapDetail.Hiking, false))
    }

    @Test
    fun streetPhotosKeepTheirOwnSettingSoAnEarlierChoiceStays() {
        val on = AppSettings().withDetail(MapDetail.StreetPhotos, true)
        assertTrue(on.streetPhotosLayer)
        assertTrue(on.mapDetails.isEmpty())
        assertTrue(AppSettings(streetPhotosLayer = true).isDetailOn(MapDetail.StreetPhotos))
    }

    @Test
    fun theChoiceIsRemembered() {
        val chosen =
            AppSettings()
                .copy(
                    mapType = MapType.Terrain,
                ).withDetail(MapDetail.Cycling, true)
                .withDetail(MapDetail.Bookmarks, false)
        val text = codec.encode(chosen)
        assertTrue("\"mapType\": \"terrain\"" in text, text)
        assertEquals(chosen, codec.decode(text))
        // As the map starts, nothing is written.
        val plain = codec.encode(AppSettings())
        assertFalse("mapType" in plain, plain)
        assertFalse("cycling" in plain, plain)
    }

    @Test
    fun anUnknownMapTypeOrDetailReadsAsTheDefault() {
        val read =
            codec.decode(
                """{"schemaVersion": $SETTINGS_SCHEMA_VERSION, "mapType": "hybrid3d", "mapDetails": {"traffic": true, "hiking": true, "transit": false}}""",
            )
        assertEquals(MapType.Default, read.mapType)
        // A known detail at its default ("transit": false) is not kept either.
        assertEquals(mapOf(MapDetail.Hiking to true), read.mapDetails)
    }

    @Test
    fun aSavedTrailConditionsChoiceCarriesOverToHikingAcrossMigrationAndDirectDecode() {
        val migrated =
            codec.decode("""{"schemaVersion": 2, "mapDetails": {"trail_conditions": true}}""")
        assertTrue(migrated.isDetailOn(MapDetail.Hiking))
        assertEquals(mapOf(MapDetail.Hiking to true), migrated.mapDetails)
        val reencoded = codec.encode(migrated)
        assertFalse("trail_conditions" in reencoded, reencoded)
        assertTrue("\"hiking\": true" in reencoded, reencoded)

        val wasOff =
            codec.decode("""{"schemaVersion": 2, "mapDetails": {"trail_conditions": false}}""")
        assertEquals(AppSettings(), wasOff)

        val v1WithTrails =
            codec.decode("""{"schemaVersion": 1, "followLocalRules": false, "mapDetails": {"trail_conditions": true, "hiking": false}}""")
        assertFalse(v1WithTrails.mushroomPickingBans)
        assertTrue(v1WithTrails.isDetailOn(MapDetail.Hiking))

        val unmigrated =
            codec.decode("""{"schemaVersion": $SETTINGS_SCHEMA_VERSION, "mapDetails": {"trail_conditions": true}}""")
        assertTrue(unmigrated.isDetailOn(MapDetail.Hiking))
    }

    @Test
    fun withoutAConnectionTheMapDrawsOnlyWhatThePhoneHolds() {
        val all = MapLayerChoice(MapType.Satellite, MapDetail.entries.toSet(), usable = true)
        assertEquals(MapType.Satellite, all.shownType)
        assertEquals(MapDetail.entries, all.shownDetails)
        val offline = all.copy(usable = false)
        assertEquals(MapType.Default, offline.shownType)
        assertEquals(
            listOf(
                MapDetail.PubkyPlaces,
                MapDetail.Bookmarks,
                MapDetail.Transit,
                MapDetail.Bitcoin,
                MapDetail.Vegan,
                MapDetail.Wheelchair,
                MapDetail.Outdoor,
                MapDetail.Motorhomes,
                MapDetail.EmissionZones,
            ),
            offline.shownDetails,
        )
        assertTrue(offline.available(MapDetail.Transit))
        assertTrue(offline.available(MapDetail.Vegan))
        assertTrue(offline.available(MapDetail.Motorhomes))
        assertTrue(offline.available(MapDetail.EmissionZones))
        assertFalse(offline.available(MapDetail.Hiking))
        assertFalse(offline.available(MapDetail.Foraging))
        assertTrue(offline.available(MapType.Default))
        assertFalse(offline.available(MapType.Terrain))
        assertFalse(offline.available(MapDetail.StreetPhotos))
        // The choice stays: it is drawn again with the connection.
        assertEquals(MapType.Satellite, offline.type)
    }

    @Test
    fun theLayersButtonNamesWhatWasAddedToTheMap() {
        assertEquals("Terrain on", MapLayerChoice(MapType.Terrain, MapLayerChoice.DEFAULT_DETAILS, true).changedFromDefault)
        assertEquals(
            "Satellite, Transit, Hiking on",
            MapLayerChoice(MapType.Satellite, setOf(MapDetail.Hiking, MapDetail.Transit), true).changedFromDefault,
        )
        // Turning off what is on by default adds nothing.
        assertNull(MapLayerChoice(MapType.Default, emptySet(), true).changedFromDefault)
        // A layer whose tiles or data are not on the map yet (asked, or no server answered) is not counted.
        val waiting = MapLayerChoice(MapType.Satellite, setOf(MapDetail.Hiking), usable = true, notDrawnTypes = setOf(MapType.Satellite))
        assertEquals("Hiking on", waiting.changedFromDefault)
        assertNull(waiting.copy(notDrawnDetails = setOf(MapDetail.Hiking)).changedFromDefault)
        // Without a connection the map draws as it starts: the button says nothing was added.
        assertNull(MapLayerChoice(MapType.Terrain, setOf(MapDetail.Hiking), usable = false).changedFromDefault)
    }

    @Test
    fun everyLayerTileListIsAServerListWithCreditsAndTileAddresses() {
        for (service in listOf(Service.Terrain, Service.Satellite, Service.Transit, Service.Cycling, Service.Hiking)) {
            assertTrue(service.isTileTemplate)
            val list = ServerDefaults.lists[service]
            assertTrue(list.isNotEmpty(), "$service")
            for (entry in list) {
                assertTrue(
                    to.pubky.maps.map
                        .isValidTileTemplate(entry.url),
                    entry.url,
                )
                assertTrue(entry.attribution.isNotEmpty(), "${entry.name} has no credit")
                assertIs<ServerUrl.Valid>(ServerUrl.parse(entry.url))
            }
        }
        // Terrain tries Mapterhorn (512 px to z17) first, AWS Open Data (256 px to z15) as fallback.
        val terrainServers = ServerDefaults.lists[Service.Terrain]
        assertEquals(2, terrainServers.size)
        assertEquals("Mapterhorn", terrainServers.first().name)
        assertEquals("Terrain Tiles (AWS Open Data)", terrainServers.last().name)
        val satelliteUrls = ServerDefaults.lists[Service.Satellite].map { it.url }
        assertEquals(ServerDefaults.IGN_FRANCE_URL, satelliteUrls.first())
        assertTrue(ServerDefaults.SWISSTOPO_URL in satelliteUrls)
        assertTrue(ServerDefaults.BERLIN_URL in satelliteUrls)
        assertTrue(ServerDefaults.JAPAN_GSI_URL in satelliteUrls)
        assertTrue(ServerDefaults.NSW_URL in satelliteUrls)
        assertTrue(ServerDefaults.FINLAND_MML_URL in satelliteUrls)
        assertTrue(ServerDefaults.SAO_PAULO_URL in satelliteUrls)
        assertEquals(ServerDefaults.SENTINEL2_URL, satelliteUrls.last())
        assertEquals(41, satelliteUrls.size)
        // Each layer that needs a server names its list; Transit, Bitcoin and Wheelchair access name theirs but draw from the phone too.
        for (type in MapType.entries) assertEquals(type != MapType.Default, type.service != null)
        for (detail in MapDetail.entries - MapDetail.Transit - MapDetail.Bitcoin - MapDetail.Wheelchair - MapDetail.Vegan -
            MapDetail.Motorhomes - MapDetail.EmissionZones) {
            assertEquals(detail.needsConnection, detail.service != null, "$detail")
        }
        assertEquals(Service.Transit, MapDetail.Transit.service)
        assertFalse(MapDetail.Transit.needsConnection)
        assertEquals(Service.BtcMap, MapDetail.Bitcoin.service)
        assertFalse(MapDetail.Bitcoin.needsConnection)
        assertFalse(Service.BtcMap.isTileTemplate)
        assertEquals(Service.Overpass, MapDetail.Wheelchair.service)
        assertFalse(MapDetail.Wheelchair.needsConnection)
        assertEquals(Service.Overpass, MapDetail.Vegan.service)
        assertFalse(MapDetail.Vegan.needsConnection)
        assertEquals(Service.Overpass, MapDetail.Motorhomes.service)
        assertFalse(MapDetail.Motorhomes.needsConnection)
        assertEquals(Service.Hiking, MapDetail.Hiking.service)
        assertTrue(MapDetail.Hiking.needsConnection)
        assertEquals(Service.OpenMeteo, MapDetail.Foraging.service)
        assertTrue(MapDetail.Foraging.needsConnection)
        assertFalse(Service.OpenMeteo.isTileTemplate)
        assertEquals(
            listOf(
                MapDetail.PubkyPlaces,
                MapDetail.Bookmarks,
                MapDetail.StreetPhotos,
                MapDetail.Transit,
                MapDetail.Cycling,
                MapDetail.Hiking,
            ),
            MapDetail.entries.filter { it.section == MapDetailSection.OnTheMap },
        )
        assertEquals(
            listOf(
                MapDetail.Bitcoin,
                MapDetail.Vegan,
                MapDetail.Wheelchair,
                MapDetail.Outdoor,
                MapDetail.Motorhomes,
                MapDetail.EmissionZones,
            ),
            MapDetail.entries.filter { it.section == MapDetailSection.HighlightPlaces && it.inLayersPanel },
        )
        assertEquals(MapDetail.Foraging, MapTheme.Nature.pinnedDetail)
        assertEquals(MapTheme.Nature, MapTheme.fromKey("nature"))
        assertNull(MapTheme.fromKey("unknown"))
    }

    @Test
    fun aTileAddressAddedToALayerListNeedsItsPlaceholders() {
        val refused = AppSettings().withServerAdded(Service.Hiking, "https://tiles.example.org/hiking.png")
        assertEquals(
            "A tile address has {z}, {x} and {y}, or {bbox-epsg-3857}, in it.",
            assertIs<AppSettings.AddServerResult.Refused>(refused).reason,
        )
        val added = AppSettings().withServerAdded(Service.Hiking, "https://tiles.example.org/{z}/{x}/{y}.png", "Mine")
        val list = assertIs<AppSettings.AddServerResult.Added>(added).settings.servers[Service.Hiking]
        assertEquals("https://tiles.example.org/{z}/{x}/{y}.png", list.last().url)
        assertEquals(listOf("Mine", ServerDefaults.openStreetMap.label), list.last().attribution.map { it.label })
        // WMS {bbox-epsg-3857} addresses are accepted on Satellite and other tile lists.
        val wmsUrl = "https://wms.example.org/wms?BBOX={bbox-epsg-3857}&WIDTH=256&HEIGHT=256"
        val wmsAdded = AppSettings().withServerAdded(Service.Satellite, wmsUrl, "WMS")
        assertEquals(
            wmsUrl,
            assertIs<AppSettings.AddServerResult.Added>(wmsAdded)
                .settings.servers[Service.Satellite]
                .last()
                .url,
        )
        // An elevation or imagery source draws no OpenStreetMap data: only its host is credited.
        val terrain = AppSettings().withServerAdded(Service.Terrain, "https://dem.example.org/{z}/{x}/{y}.png", "DEM")
        assertEquals(
            listOf(
                "DEM",
            ),
            assertIs<AppSettings.AddServerResult.Added>(terrain).settings.servers[Service.Terrain].last().attribution.map {
                it.label
            },
        )
    }

    @Test
    fun declaredTileSizesAndZoomCapsFollowServerEntryAndScreenDensity() {
        val mapterhorn = ServerDefaults.lists[Service.Terrain].first()
        val aws = ServerDefaults.lists[Service.Terrain].last()
        val orm = ServerDefaults.lists[Service.Transit].first()
        val wmtCycle = ServerDefaults.lists[Service.Cycling].first()
        val wmtHike = ServerDefaults.lists[Service.Hiking].first()

        // Mapterhorn (512 px DEM to z17): 512 dp below 2x, 256 dp at 2x+.
        val mapterhornSpec = effectiveTileSpec(Service.Terrain, mapterhorn)
        assertEquals(0, mapterhornSpec.minZoom)
        assertEquals(17, mapterhornSpec.maxZoom)
        for (low in listOf(1f, 1.5f)) assertEquals(512, mapterhornSpec.declaredTileSize(low))
        for (high in listOf(2f, 2.625f, 3f, 4f)) assertEquals(256, mapterhornSpec.declaredTileSize(high))

        // AWS Terrain (256 px DEM to z15): 256 dp below 2x, 128 dp at 2x+ (asks one zoom deeper).
        val awsSpec = effectiveTileSpec(Service.Terrain, aws)
        assertEquals(15, awsSpec.maxZoom)
        assertEquals(256, awsSpec.declaredTileSize(1.5f))
        for (high in listOf(2f, 2.625f, 3f)) assertEquals(128, awsSpec.declaredTileSize(high))

        // OpenRailwayMap (512 px to z19, baked labels): capped at 256 dp across densities so labels stay readable and sharp.
        val ormSpec = effectiveTileSpec(Service.Transit, orm)
        assertEquals(19, ormSpec.maxZoom)
        for (d in listOf(1f, 1.5f, 2f, 2.625f, 3f, 4f)) assertEquals(256, ormSpec.declaredTileSize(d))

        // Waymarked Trails (256 px to z18, baked guidepost labels): stays 256 dp so ~2.7 dp labels stay legible until vectors.
        for ((service, entry) in listOf(Service.Cycling to wmtCycle, Service.Hiking to wmtHike)) {
            val spec = effectiveTileSpec(service, entry)
            assertEquals(18, spec.maxZoom)
            for (d in listOf(1f, 1.5f, 2f, 2.625f, 3f)) assertEquals(256, spec.declaredTileSize(d))
        }

        // User-added servers without built-in specs use the service fallback and scale down on 2x+.
        val customOverlay = ServerEntry("Custom overlay", "https://tiles.example.org/{z}/{x}/{y}.png")
        val customSpec = effectiveTileSpec(Service.Cycling, customOverlay)
        assertEquals(18, customSpec.maxZoom)
        assertEquals(256, customSpec.declaredTileSize(1f))
        assertEquals(128, customSpec.declaredTileSize(2.625f))
    }
}
