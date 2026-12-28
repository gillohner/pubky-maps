package to.pubky.maps.map

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapType
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.Service
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Layers panel's tile layers: each from the first server of its list that serves a tile. */
class TileLayersTest {
    private val aws = ServerEntry("AWS", "https://aws.test/terrarium/{z}/{x}/{y}.png")
    private val mapterhorn = ServerEntry("Mapterhorn", "https://mapterhorn.test/{z}/{x}/{y}.webp")
    private val terrain = listOf(aws, mapterhorn)

    @Test
    fun aTileAddressIsFilledInWhereverItsPlaceholdersAre() {
        assertEquals("https://t.test/2/2/1.png", tileUrl("https://t.test/{z}/{x}/{y}.png", 2, 2, 1))
        // EOX's address has y before x.
        assertEquals("https://eox.test/g/5/7/3.jpg", tileUrl("https://eox.test/g/{z}/{y}/{x}.jpg", 5, 3, 7))
        // WMS {bbox-epsg-3857} fills in Web Mercator metre bounds.
        val wms = tileUrl("https://wms.test/map?BBOX={bbox-epsg-3857}", 0, 0, 0)
        assertEquals(
            "https://wms.test/map?BBOX=-20037508.342789,-20037508.342789,20037508.342789,20037508.342789",
            wms,
        )
        assertTrue(isValidTileTemplate("https://t.test/{z}/{x}/{y}.png"))
        assertTrue(isValidTileTemplate("https://wms.test/map?BBOX={bbox-epsg-3857}"))
        assertFalse(isValidTileTemplate("https://t.test/tiles.png"))
        assertFalse(isValidTileTemplate("https://t.test/{z}/{x}.png"))
    }

    @Test
    fun theFirstServerThatServesATileIsDrawnAndKept() =
        runTest {
            val asked = mutableListOf<String>()
            val layers =
                TileLayers({ template ->
                    asked += template
                    if ("aws" in template) error("down")
                }, backgroundScope)
            layers.show(Service.Terrain, terrain)
            assertEquals(TileLayerState.Finding, layers.state.value[Service.Terrain])
            runCurrent()
            assertEquals(TileLayerState.Shown(mapterhorn), layers.state.value[Service.Terrain])
            assertEquals(listOf(aws.url, mapterhorn.url), asked)
            // Off and on again: the answer is kept, nothing is asked.
            layers.hide(Service.Terrain)
            assertFalse(Service.Terrain in layers.state.value)
            layers.show(Service.Terrain, terrain)
            assertEquals(TileLayerState.Shown(mapterhorn), layers.state.value[Service.Terrain])
            assertEquals(2, asked.size)
            // An edited list is asked again.
            layers.show(Service.Terrain, listOf(mapterhorn))
            runCurrent()
            assertEquals(3, asked.size)
        }

    @Test
    fun noServerAnsweringIsSaidUntilTryAgain() =
        runTest {
            var up = false
            var asked = 0
            val layers =
                TileLayers({
                    asked++
                    check(up)
                }, backgroundScope)
            layers.show(Service.Hiking, terrain)
            runCurrent()
            assertEquals(TileLayerState.Unreachable, layers.state.value[Service.Hiking])
            // Shown again (a recomposition) does not ask again by itself.
            layers.show(Service.Hiking, terrain)
            runCurrent()
            assertEquals(2, asked)
            up = true
            layers.retry(Service.Hiking, terrain)
            runCurrent()
            assertEquals(TileLayerState.Shown(aws), layers.state.value[Service.Hiking])
        }

    @Test
    fun aLayerNoServerAnswersForIsNamedOnTheMapUntilShownOrOff() =
        runTest {
            val health = ServiceHealth()
            var up = false
            val layers = TileLayers({ check(up) }, backgroundScope, health)
            layers.show(Service.Satellite, terrain)
            layers.show(Service.Hiking, terrain)
            runCurrent()
            assertEquals(setOf(ServicePart.MapLayers), health.missing.value)
            // One layer back: the other still misses its servers.
            up = true
            layers.retry(Service.Satellite, terrain)
            runCurrent()
            assertEquals(setOf(ServicePart.MapLayers), health.missing.value)
            // The other switched off: nothing is missing.
            layers.hide(Service.Hiking)
            assertEquals(emptySet(), health.missing.value)
            // A line another part named stays.
            health.failed(ServicePart.Routing)
            layers.hide(Service.Satellite)
            assertEquals(setOf(ServicePart.Routing), health.missing.value)
        }

    @Test
    fun theNoticesTryAgainAsksTheListsNoServerAnsweredForAndTheLineWaitsForTheAnswer() =
        runTest {
            val health = ServiceHealth()
            var up = false
            val asked = mutableListOf<String>()
            val layers =
                TileLayers({ template ->
                    asked += template
                    check(up)
                }, backgroundScope, health)
            up = true
            layers.show(Service.Cycling, listOf(aws))
            runCurrent()
            up = false
            layers.show(Service.Hiking, terrain)
            layers.show(Service.Transit, listOf(mapterhorn))
            runCurrent()
            assertEquals(setOf(ServicePart.MapLayers), health.missing.value)
            asked.clear()
            up = true
            health.tryAgain()
            // Asked again: only the lists that had no answer (not Cycling); the part stays missing while they are asked.
            assertEquals(setOf(ServicePart.MapLayers), health.missing.value)
            assertEquals(setOf(ServicePart.MapLayers), health.retrying.value)
            runCurrent()
            assertEquals(listOf(aws.url, mapterhorn.url), asked)
            assertEquals(emptySet(), health.missing.value)
            assertEquals(emptySet(), health.retrying.value)
            assertEquals(TileLayerState.Shown(aws), layers.state.value[Service.Hiking])
        }

    @Test
    fun aTryAgainWhoseListsAreStillDownIsAnsweredAtOnce() =
        runTest {
            val health = ServiceHealth()
            val layers = TileLayers({ error("down") }, backgroundScope, health)
            layers.show(Service.Hiking, terrain)
            runCurrent()
            health.tryAgain()
            assertEquals(setOf(ServicePart.MapLayers), health.retrying.value)
            runCurrent()
            // Answered: still missing, no longer waiting (the list says "Still no answer" now, not in 30 s).
            assertEquals(setOf(ServicePart.MapLayers), health.missing.value)
            assertEquals(emptySet(), health.retrying.value)
            assertEquals(TileLayerState.Unreachable, layers.state.value[Service.Hiking])
        }

    @Test
    fun aTryAgainThatOneListAnswersWaitsForTheOtherThenSaysTheRestIsDown() =
        runTest {
            val health = ServiceHealth()
            // One gate per question: the test says when each server answers, and how.
            val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
            val layers =
                TileLayers({ template -> CompletableDeferred<Unit>().also { gates[template] = it }.await() }, backgroundScope, health)
            layers.show(Service.Hiking, listOf(aws))
            layers.show(Service.Transit, listOf(mapterhorn))
            runCurrent()
            gates.getValue(aws.url).completeExceptionally(IllegalStateException("down"))
            gates.getValue(mapterhorn.url).completeExceptionally(IllegalStateException("down"))
            runCurrent()
            assertEquals(setOf(ServicePart.MapLayers), health.missing.value)
            health.tryAgain()
            runCurrent()
            // Transit answers first: the part waits for Hiking.
            gates.getValue(mapterhorn.url).complete(Unit)
            runCurrent()
            assertEquals(TileLayerState.Shown(mapterhorn), layers.state.value[Service.Transit])
            assertEquals(setOf(ServicePart.MapLayers), health.retrying.value)
            // Hiking still down: the part stays missing and the wait ends.
            gates.getValue(aws.url).completeExceptionally(IllegalStateException("down"))
            runCurrent()
            assertEquals(setOf(ServicePart.MapLayers), health.missing.value)
            assertEquals(emptySet(), health.retrying.value)
        }

    @Test
    fun aTryAgainWithNothingToAskTakesTheLineBack() =
        runTest {
            val health = ServiceHealth()
            TileLayers({ }, backgroundScope, health)
            // Missing from an earlier run of the layers, none of them unreachable now.
            health.failed(ServicePart.MapLayers)
            health.tryAgain()
            assertEquals(emptySet(), health.missing.value)
        }

    @Test
    fun aLayerThatIsOffAsksNothing() =
        runTest {
            var asked = 0
            val layers = TileLayers({ asked++ }, backgroundScope)
            val choice = MapLayerChoice(MapType.Default, MapLayerChoice.DEFAULT_DETAILS + MapDetail.StreetPhotos, usable = true)
            // Street-level photos have their own layer; the base map, Pubky places and bookmarks need no tiles.
            assertEquals(emptySet(), choice.tileServices())
            for (service in TILE_LAYER_SERVICES) layers.hide(service)
            runCurrent()
            assertEquals(0, asked)
            assertTrue(layers.state.value.isEmpty())
        }

    @Test
    fun withoutAConnectionNoTileListIsAsked() {
        val chosen = MapLayerChoice(MapType.Terrain, setOf(MapDetail.Hiking, MapDetail.Transit), usable = true)
        assertEquals(setOf(Service.Terrain, Service.Hiking, Service.Transit), chosen.tileServices())
        assertEquals(emptySet(), chosen.copy(usable = false).tileServices())
    }

    @Test
    fun theLayersButtonCountsALayerOnlyOnceItsTilesAreOnTheMap() {
        val chosen = MapLayerChoice(MapType.Terrain, setOf(MapDetail.Hiking, MapDetail.Transit, MapDetail.StreetPhotos), usable = true)
        val shown = TileLayerState.Shown(aws)
        val states =
            mapOf(
                Service.Terrain to TileLayerState.Finding,
                Service.Hiking to TileLayerState.Unreachable,
                Service.Transit to shown,
            )
        // Being asked and no server answering are not drawn; street photos without tiles neither.
        val waitingPhotos = chosen.withNotDrawn(states, streetPhotosDrawn = false)
        assertEquals(setOf(MapType.Terrain), waitingPhotos.notDrawnTypes)
        assertEquals(setOf(MapDetail.Hiking, MapDetail.StreetPhotos), waitingPhotos.notDrawnDetails)
        assertEquals("Transit on", waitingPhotos.changedFromDefault)
        val withPhotos = chosen.withNotDrawn(states, streetPhotosDrawn = true)
        assertEquals(setOf(MapType.Terrain), withPhotos.notDrawnTypes)
        assertEquals(setOf(MapDetail.Hiking), withPhotos.notDrawnDetails)
        assertEquals("Street view, Transit on", withPhotos.changedFromDefault)
        // A list with no state yet (its question not started) is not drawn either.
        val notStarted = chosen.withNotDrawn(emptyMap(), streetPhotosDrawn = true)
        assertEquals(setOf(MapType.Terrain), notStarted.notDrawnTypes)
        assertEquals(setOf(MapDetail.Transit, MapDetail.Hiking), notStarted.notDrawnDetails)
        // Everything shown: the button names it all.
        val all = chosen.withNotDrawn(states.mapValues { shown }, streetPhotosDrawn = true)
        assertEquals(emptySet(), all.notDrawnTypes)
        assertEquals(emptySet(), all.notDrawnDetails)
        assertEquals("Terrain, Street view, Transit, Hiking on", all.changedFromDefault)
        // Layers that need a connection are not in shownDetails when unusable; Transit stays enabled
        // with needsConnection = false and sits in notDrawnDetails offline until a pack draws it.
        val unusable = chosen.copy(usable = false).withNotDrawn(emptyMap(), streetPhotosDrawn = false)
        assertEquals(emptySet(), unusable.notDrawnTypes)
        assertEquals(setOf(MapDetail.Transit), unusable.notDrawnDetails)
        assertNull(unusable.changedFromDefault)
    }

    @Test
    fun theLayersNoServerAnsweredForAreNamedInThePanelsOrder() {
        val chosen = MapLayerChoice(MapType.Satellite, setOf(MapDetail.Hiking, MapDetail.StreetPhotos), usable = true)
        val states = mapOf(Service.Satellite to TileLayerState.Unreachable, Service.Hiking to TileLayerState.Unreachable)
        assertEquals(
            listOf("the satellite map", "street-level photos", "the hiking layer"),
            unreachableLayers(chosen, streetPhotosUnreachable = true, tileStates = states),
        )
        assertEquals(listOf("the hiking layer"), unreachableLayers(chosen, false, states - Service.Satellite))
        assertEquals(
            "Can't reach the satellite map, street-level photos and the hiking layer",
            cantReachLine(unreachableLayers(chosen, true, states)),
        )
        assertEquals("Can't reach street-level photos", cantReachLine(listOf("street-level photos")))
    }

    @Test
    fun bitcoinIsDrawnFromThePhoneNotAskedAsTiles() {
        // Its list is BTC Map's places API, never a tile address the tile layers would ask.
        assertEquals(false, Service.BtcMap in TILE_LAYER_SERVICES)
        // Offline mode or no connection: the places on the phone are still drawn.
        val offline = MapLayerChoice(MapType.Default, setOf(MapDetail.Bitcoin), usable = false)
        assertEquals(listOf(MapDetail.Bitcoin), offline.shownDetails)
        assertEquals(emptySet(), offline.tileServices())
        // The button counts it once its places are on the map.
        val notDrawn = offline.withNotDrawn(emptyMap(), streetPhotosDrawn = false, bitcoinDrawn = false)
        assertEquals(setOf(MapDetail.Bitcoin), notDrawn.notDrawnDetails)
        assertEquals(null, notDrawn.changedFromDefault)
        val drawn = offline.withNotDrawn(emptyMap(), streetPhotosDrawn = false, bitcoinDrawn = true)
        assertEquals(emptySet(), drawn.notDrawnDetails)
        assertEquals("Bitcoin on", drawn.changedFromDefault)
        assertEquals(
            "Can't reach the Bitcoin layer",
            cantReachLine(unreachableLayers(offline, streetPhotosUnreachable = false, tileStates = emptyMap(), bitcoinUnreachable = true)),
        )
        assertEquals(emptyList(), unreachableLayers(offline, streetPhotosUnreachable = false, tileStates = emptyMap()))
        // With no list on the phone and no connection, the panel says why the map shows none.
        assertEquals(true, bitcoinNeedsList(offline, needsConnection = true))
        assertEquals(false, bitcoinNeedsList(offline, needsConnection = false))
        // Online (an empty server list also leaves the phone without places), or with the layer off: no line.
        assertEquals(false, bitcoinNeedsList(offline.copy(usable = true), needsConnection = true))
        assertEquals(false, bitcoinNeedsList(offline.copy(details = emptySet()), needsConnection = true))
    }

    @Test
    fun wheelchairAccessIsAskedForTheViewNotAsTilesAndStaysDrawnOffline() {
        // Its list is Overpass, never a tile address the tile layers would ask.
        assertEquals(false, Service.Overpass in TILE_LAYER_SERVICES)
        val online = MapLayerChoice(MapType.Default, setOf(MapDetail.Wheelchair), usable = true)
        assertEquals(listOf(MapDetail.Wheelchair), online.shownDetails)
        assertEquals(emptySet(), online.tileServices())
        // Offline mode or no connection: still shown (drawn from kept regions and areas).
        val offline = online.copy(usable = false)
        assertEquals(listOf(MapDetail.Wheelchair), offline.shownDetails)
        assertEquals("Wheelchair access on", offline.changedFromDefault)
        assertEquals(emptySet(), offline.withNotDrawn(emptyMap(), streetPhotosDrawn = false).notDrawnDetails)
        // Online, the button counts it unless no server answered for the view.
        assertEquals(emptySet(), online.withNotDrawn(emptyMap(), streetPhotosDrawn = false).notDrawnDetails)
        assertEquals("Wheelchair access on", online.changedFromDefault)
        val failed = online.withNotDrawn(emptyMap(), streetPhotosDrawn = false, wheelchairUnreachable = true)
        assertEquals(setOf(MapDetail.Wheelchair), failed.notDrawnDetails)
        assertEquals(null, failed.changedFromDefault)
        assertEquals(
            "Can't reach the wheelchair access layer",
            cantReachLine(
                unreachableLayers(online, streetPhotosUnreachable = false, tileStates = emptyMap(), wheelchairUnreachable = true),
            ),
        )
        assertEquals(emptyList(), unreachableLayers(online, streetPhotosUnreachable = false, tileStates = emptyMap()))
        // Switched off, a failure it had is not named.
        assertEquals(
            emptySet(),
            online.copy(details = emptySet()).withNotDrawn(emptyMap(), false, wheelchairUnreachable = true).notDrawnDetails,
        )
    }

    @Test
    fun veganIsAskedForTheViewNotAsTilesAndStaysDrawnOffline() {
        val online = MapLayerChoice(MapType.Default, setOf(MapDetail.Vegan), usable = true)
        assertEquals(listOf(MapDetail.Vegan), online.shownDetails)
        assertEquals(emptySet(), online.tileServices())
        val offline = online.copy(usable = false)
        assertEquals(listOf(MapDetail.Vegan), offline.shownDetails)
        assertEquals("Vegan on", offline.changedFromDefault)
        assertEquals(emptySet(), offline.withNotDrawn(emptyMap(), streetPhotosDrawn = false).notDrawnDetails)
        assertEquals("Vegan on", online.changedFromDefault)
        val failed = online.withNotDrawn(emptyMap(), streetPhotosDrawn = false, veganUnreachable = true)
        assertEquals(setOf(MapDetail.Vegan), failed.notDrawnDetails)
        assertEquals(null, failed.changedFromDefault)
        assertEquals(
            "Can't reach the vegan layer",
            cantReachLine(
                unreachableLayers(online, streetPhotosUnreachable = false, tileStates = emptyMap(), veganUnreachable = true),
            ),
        )
        // With two Overpass layers on, each is counted or omitted independently.
        val both = MapLayerChoice(MapType.Default, setOf(MapDetail.Wheelchair, MapDetail.Vegan), usable = true)
        val onlyVeganFailed = both.withNotDrawn(emptyMap(), streetPhotosDrawn = false, veganUnreachable = true)
        assertEquals(setOf(MapDetail.Vegan), onlyVeganFailed.notDrawnDetails)
        assertEquals("Wheelchair access on", onlyVeganFailed.changedFromDefault)
        val bothFailed = both.withNotDrawn(emptyMap(), false, wheelchairUnreachable = true, veganUnreachable = true)
        assertEquals(setOf(MapDetail.Wheelchair, MapDetail.Vegan), bothFailed.notDrawnDetails)
        assertEquals(null, bothFailed.changedFromDefault)
    }

    @Test
    fun motorhomesIsAskedForTheViewNotAsTilesAndStaysDrawnOffline() {
        val online = MapLayerChoice(MapType.Default, setOf(MapDetail.Motorhomes), usable = true)
        assertEquals(listOf(MapDetail.Motorhomes), online.shownDetails)
        assertEquals(emptySet(), online.tileServices())
        val offline = online.copy(usable = false)
        assertEquals(listOf(MapDetail.Motorhomes), offline.shownDetails)
        assertEquals("Motorhomes on", offline.changedFromDefault)
        assertEquals(emptySet(), offline.withNotDrawn(emptyMap(), streetPhotosDrawn = false).notDrawnDetails)
        val failed = online.withNotDrawn(emptyMap(), streetPhotosDrawn = false, motorhomesUnreachable = true)
        assertEquals(setOf(MapDetail.Motorhomes), failed.notDrawnDetails)
        assertEquals(null, failed.changedFromDefault)
        assertEquals(
            "Can't reach the motorhomes layer",
            cantReachLine(
                unreachableLayers(online, streetPhotosUnreachable = false, tileStates = emptyMap(), motorhomesUnreachable = true),
            ),
        )
    }

    @Test
    fun foragingIsAskedOnlineOnlyAndNamedWhenUnreachable() {
        assertEquals(false, Service.OpenMeteo in TILE_LAYER_SERVICES)
        val online = MapLayerChoice(MapType.Default, setOf(MapDetail.Foraging), usable = true)
        assertEquals(listOf(MapDetail.Foraging), online.shownDetails)
        assertEquals("Foraging on", online.changedFromDefault)
        assertEquals(emptySet(), online.withNotDrawn(emptyMap(), streetPhotosDrawn = false).notDrawnDetails)
        val failed = online.withNotDrawn(emptyMap(), streetPhotosDrawn = false, foragingUnreachable = true)
        assertEquals(setOf(MapDetail.Foraging), failed.notDrawnDetails)
        assertEquals(null, failed.changedFromDefault)
        assertEquals(
            "Can't reach the foraging forecast",
            cantReachLine(
                unreachableLayers(online, streetPhotosUnreachable = false, tileStates = emptyMap(), foragingUnreachable = true),
            ),
        )
        // Offline mode greys out Foraging and leaves it out of shownDetails and outages.
        val offline = online.copy(usable = false)
        assertEquals(emptyList(), offline.shownDetails)
        assertEquals(null, offline.changedFromDefault)
        assertEquals(emptyList(), unreachableLayers(offline, false, emptyMap(), foragingUnreachable = true))
    }

    @Test
    fun hikingIncludesTrailConditionsWhenShownAndNamesOutage() {
        val online = MapLayerChoice(MapType.Default, setOf(MapDetail.Hiking), usable = true)
        assertEquals(listOf(MapDetail.Hiking), online.shownDetails)
        assertEquals("Hiking on", online.changedFromDefault)
        val hikingTile = ServerDefaults.lists[Service.Hiking].first()

        // Waymarked Trails shown -> Hiking is drawn even without Overpass trail conditions.
        val withTiles = online.withNotDrawn(mapOf(Service.Hiking to TileLayerState.Shown(hikingTile)), streetPhotosDrawn = false)
        assertEquals(emptySet(), withTiles.notDrawnDetails)
        assertEquals("Hiking on", withTiles.changedFromDefault)

        // Waymarked Trails not shown yet, but Overpass sac_scale trails drawn -> Hiking is still drawn.
        val withSacTrailsOnly = online.withNotDrawn(emptyMap(), streetPhotosDrawn = false, hikingTrailsDrawn = true)
        assertEquals(emptySet(), withSacTrailsOnly.notDrawnDetails)
        assertEquals("Hiking on", withSacTrailsOnly.changedFromDefault)

        // Neither drawn -> Hiking is not drawn yet.
        val neitherDrawn = online.withNotDrawn(emptyMap(), streetPhotosDrawn = false, hikingTrailsDrawn = false)
        assertEquals(setOf(MapDetail.Hiking), neitherDrawn.notDrawnDetails)
        assertNull(neitherDrawn.changedFromDefault)

        // When Waymarked Trails works and Overpass trail conditions fail, the panel still names "trail conditions".
        assertEquals(
            "Can't reach trail conditions",
            cantReachLine(
                unreachableLayers(
                    online,
                    streetPhotosUnreachable = false,
                    tileStates = mapOf(Service.Hiking to TileLayerState.Shown(hikingTile)),
                    trailConditionsUnreachable = true,
                ),
            ),
        )
        // When Waymarked Trails itself fails, it names "the hiking layer" once without repeating "trail conditions".
        assertEquals(
            "Can't reach the hiking layer",
            cantReachLine(
                unreachableLayers(
                    online,
                    streetPhotosUnreachable = false,
                    tileStates = mapOf(Service.Hiking to TileLayerState.Unreachable),
                    trailConditionsUnreachable = true,
                ),
            ),
        )

        val offline = online.copy(usable = false)
        assertEquals(emptyList(), offline.shownDetails)
        assertEquals(null, offline.changedFromDefault)
        assertEquals(emptyList(), unreachableLayers(offline, false, emptyMap(), trailConditionsUnreachable = true))
    }

    @Test
    fun satelliteProbesOnlyGlobalFallbackAndNeverSendsOutOfCountryProbes() =
        runTest {
            val asked = mutableListOf<String>()
            val layers = TileLayers({ template -> asked += template }, backgroundScope)
            val defaults = ServerDefaults.lists[Service.Satellite]
            layers.show(Service.Satellite, defaults)
            runCurrent()
            assertEquals(listOf(ServerDefaults.SENTINEL2_URL), asked)
            assertEquals(TileLayerState.Shown(defaults.last()), layers.state.value[Service.Satellite])

            // When the user removes Sentinel-2 and leaves only national sources, the probe uses a national tile at z12.
            asked.clear()
            layers.show(Service.Satellite, listOf(defaults.first()))
            runCurrent()
            assertEquals(1, asked.size)
            assertTrue("TILEMATRIX=12" in asked.single(), asked.single())
            assertEquals(TileLayerState.Shown(defaults.first()), layers.state.value[Service.Satellite])

            // Swisstopo alone also probes inside Switzerland at z12.
            val swisstopo = defaults.first { it.url == ServerDefaults.SWISSTOPO_URL }
            asked.clear()
            layers.show(Service.Satellite, listOf(swisstopo))
            runCurrent()
            assertEquals(1, asked.size)
            assertTrue("/3857/12/" in asked.single(), asked.single())
            assertEquals(TileLayerState.Shown(swisstopo), layers.state.value[Service.Satellite])

            // A WMS {bbox-epsg-3857} entry alone probes inside its first coverage box with EPSG:3857 bounds.
            val berlin = defaults.first { it.url == ServerDefaults.BERLIN_URL }
            asked.clear()
            layers.show(Service.Satellite, listOf(berlin))
            runCurrent()
            assertEquals(1, asked.size)
            assertFalse("{bbox-epsg-3857}" in asked.single(), asked.single())
            assertTrue("BBOX=" in asked.single(), asked.single())
            assertEquals(TileLayerState.Shown(berlin), layers.state.value[Service.Satellite])
        }

    @Test
    fun nationalAerialSourcesStillDrawWhenSentinel2IsUnreachable() =
        runTest {
            val defaults = ServerDefaults.lists[Service.Satellite]
            val asked = mutableListOf<String>()
            val layers =
                TileLayers({ template ->
                    asked += template
                    if ("s2cloudless_3857" in template) error("eox down")
                }, backgroundScope)
            layers.show(Service.Satellite, defaults)
            runCurrent()
            assertEquals(ServerDefaults.SENTINEL2_URL, asked.first())
            assertTrue("TILEMATRIX=12" in asked[1], asked[1])
            assertEquals(TileLayerState.Shown(defaults.first()), layers.state.value[Service.Satellite])
        }

    @Test
    fun httpTileProbeRewritesTargetUrlWhenConfigured() =
        runTest {
            val requested = mutableListOf<String>()
            val client =
                HttpClient(MockEngine) {
                    engine {
                        addHandler { request ->
                            requested += request.url.toString()
                            respond(
                                content = byteArrayOf(1, 2, 3),
                                status = HttpStatusCode.OK,
                                headers = headersOf(HttpHeaders.ContentType, "image/png"),
                            )
                        }
                    }
                }
            val probe =
                HttpTileProbe(client) { url ->
                    if (url.startsWith("https://tiles.maps.eox.at/")) "http://127.0.0.1:18493/sat/probe.png" else null
                }
            probe.probe(ServerDefaults.SENTINEL2_URL)
            assertEquals(listOf("http://127.0.0.1:18493/sat/probe.png"), requested)
        }

    @Test
    fun transitVectorReplacesRasterTileServiceInChoiceHelpersWhenActive() {
        val choice = MapLayerChoice(MapType.Default, setOf(MapDetail.Transit, MapDetail.Hiking), usable = true)
        assertEquals(setOf(Service.Transit, Service.Hiking), choice.tileServices(transitVectorActive = false))
        assertEquals(setOf(Service.Hiking), choice.tileServices(transitVectorActive = true))

        val unreachableOnline =
            unreachableLayers(
                choice = choice,
                streetPhotosUnreachable = false,
                tileStates = mapOf(Service.Transit to TileLayerState.Unreachable),
                transitVectorActive = true,
                transitVectorUnreachable = true,
            )
        assertEquals(listOf("the transit layer"), unreachableOnline)

        val drawnChoice =
            choice.withNotDrawn(
                mapOf(Service.Hiking to TileLayerState.Shown(ServerDefaults.lists[Service.Hiking].first())),
                streetPhotosDrawn = false,
                transitVectorActive = true,
                transitVectorDrawn = false,
            )
        assertEquals(setOf(MapDetail.Transit), drawnChoice.notDrawnDetails)
        val drawnOk =
            choice.withNotDrawn(
                mapOf(Service.Hiking to TileLayerState.Shown(ServerDefaults.lists[Service.Hiking].first())),
                streetPhotosDrawn = false,
                transitVectorActive = true,
                transitVectorDrawn = true,
            )
        assertEquals(emptySet(), drawnOk.notDrawnDetails)

        // With default Service.Transit outside published packs, Overpass replaces OpenRailwayMap without tile requests.
        assertEquals(setOf(Service.Hiking), choice.tileServices(transitVectorActive = false, customTransitServer = false))
        assertEquals(setOf(Service.Transit, Service.Hiking), choice.tileServices(transitVectorActive = false, customTransitServer = true))
        val overpassUnreachable =
            unreachableLayers(
                choice = choice,
                streetPhotosUnreachable = false,
                tileStates = emptyMap(),
                transitVectorActive = false,
                customTransitServer = false,
                transitOverpassUnreachable = true,
            )
        assertEquals(listOf("the transit layer"), overpassUnreachable)
        val overpassWaiting =
            choice.withNotDrawn(
                mapOf(Service.Hiking to TileLayerState.Shown(ServerDefaults.lists[Service.Hiking].first())),
                streetPhotosDrawn = false,
                transitVectorActive = false,
                customTransitServer = false,
                transitOverpassDrawn = false,
            )
        assertEquals(setOf(MapDetail.Transit), overpassWaiting.notDrawnDetails)
        val overpassDrawn =
            choice.withNotDrawn(
                mapOf(Service.Hiking to TileLayerState.Shown(ServerDefaults.lists[Service.Hiking].first())),
                streetPhotosDrawn = false,
                transitVectorActive = false,
                customTransitServer = false,
                transitOverpassDrawn = true,
            )
        assertEquals(emptySet(), overpassDrawn.notDrawnDetails)
    }
}
