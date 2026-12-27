package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okio.FileSystem
import okio.Path.Companion.toPath
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.bitcoinPinFeatures
import to.pubky.maps.map.bitcoinPlaceOfPin
import to.pubky.maps.map.mapCreditsOf
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * The map's Bitcoin layer. `fixtures/btcmap/places-lugano.json` is three places of BTC Map's whole
 * set (api.btcmap.org/v4/places, 2026-12-15, 30,005 places, 241 of them in Lugano's centre), and
 * `changes-since.json` two of its changes since 2026-12-14: one place deleted, one changed.
 */
class BitcoinPlacesTest {
    private val lugano = fixture("places-lugano.json")
    private val changesSince = fixture("changes-since.json")
    private val server = "https://api.btcmap.org"
    private val now = Instant.parse("2026-12-15T18:00:00Z")
    private val pane = BitcoinPlace(6240, 46.0061878, 8.9655999, "Pane e Zucchero", "node:2288142607")

    @Test
    fun theWholeSetIsAskedWithoutAnAreaAndChangesSinceBtcMapsLatest() {
        // The whole set leaves deleted_at out: asked for, it lists BTC Map's deleted places too.
        val fields = "fields=id%2Clat%2Clon%2Cname%2Cosm_id%2Cupdated_at"
        assertEquals("https://api.btcmap.org/v4/places?$fields", btcMapPlacesUrl(server, since = null))
        // The changes ask for it, so the deleted places come and leave the copy on the phone.
        assertEquals(
            "https://api.btcmap.org/v4/places?$fields%2Cdeleted_at&updated_since=2026-12-14T11%3A42%3A12.555Z",
            btcMapPlacesUrl(server, Instant.parse("2026-12-14T11:42:12.555Z")),
        )
        // A mirror behind a path keeps it.
        assertEquals("https://example.org/btcmap/v4/places?$fields", btcMapPlacesUrl("https://example.org/btcmap/", null))
    }

    @Test
    fun aRecordedAnswerGivesEachPlaceWithItsElement() {
        val changes = parseBtcMapPlaces(lugano)
        assertEquals(listOf(1136L, 2045L, 6240L), changes.map { it.id })
        assertEquals(pane, changes.last().place)
        assertEquals(Instant.parse("2025-09-18T05:36:31.104Z"), changes.last().updatedAt)
        assertEquals(
            PlaceRef(
                uri = "https://www.openstreetmap.org/node/2288142607",
                name = "Pane e Zucchero",
                point = GeoPoint(46.0061878, 8.9655999),
                osm = OsmId(OsmType.Node, 2288142607),
                source = PlaceSource.Map,
            ),
            pane.toPlaceRef(),
        )
    }

    @Test
    fun changesSinceATimeHoldDeletedPlacesToo() {
        val changes = parseBtcMapPlaces(changesSince)
        assertEquals(listOf(38717L to null, 36095L to "Acorn Lodge"), changes.map { it.id to it.place?.name })
        assertEquals(OsmId(OsmType.Way, 1427417099), changes.last().place?.osmId)
    }

    @Test
    fun placesWithoutAPointOrAnElementAreToGoAndAnotherAnswerIsRefused() {
        val answer =
            """[{"id":1,"lat":46.0,"lon":8.9,"osm_id":"node:5"},{"id":2,"lon":8.9,"osm_id":"node:6"},""" +
                """{"id":3,"lat":46.0,"lon":8.9,"osm_id":"area:7"},{"id":4,"lat":46.0,"lon":8.9},""" +
                """{"id":5,"lat":95.0,"lon":8.9,"osm_id":"node:8"},{"id":6,"lat":46.0,"lon":8.9,"name":" ","osm_id":"way:9"},""" +
                """{"id":7,"deleted_at":"2026-12-15T01:42:05.472779881Z"}]"""
        val changes = parseBtcMapPlaces(answer)
        assertEquals(listOf(1L, 6L), changes.filter { it.place != null }.map { it.id })
        assertEquals(listOf(2L, 3L, 4L, 5L, 7L), changes.filter { it.place == null }.map { it.id })
        assertNull(changes.single { it.id == 6L }.place?.name)
        for (other in listOf("""{"error":"x"}""", "<html>Welcome</html>")) assertFailsWith<Exception> { parseBtcMapPlaces(other) }
    }

    @Test
    fun theElementOfAnOsmIdIsReadOnlyFromTheThreeKinds() {
        assertEquals(OsmId(OsmType.Relation, 6), osmIdOfBtcMap("relation:6"))
        for (other in listOf("node:", "node:x", "node:-1", "area:1", "1234")) assertNull(osmIdOfBtcMap(other), other)
    }

    @Test
    fun changesReplaceAddAndDeleteByNumber() {
        val kept = parseBtcMapPlaces(lugano).mapNotNull { it.place }
        val moved = pane.copy(lat = 46.0)
        val added = BitcoinPlace(3, 46.1, 8.9, "New", "node:3")
        val merged =
            mergeBtcMap(
                kept,
                listOf(
                    BtcMapChange(moved.id, moved, updatedAt = null),
                    BtcMapChange(kept.first().id, null, updatedAt = null),
                    BtcMapChange(added.id, added, updatedAt = null),
                ),
            )
        assertEquals(listOf(added, kept[1], moved), merged)
    }

    @Test
    fun theLayerAsksNothingWhileItIsNotShown() =
        runTest {
            val run = LayerRun(this)
            runCurrent()
            assertEquals(BitcoinLayerState.Off, run.layer.state.value)
            assertEquals(emptyList(), run.source.asked)
            assertNull(run.file.text)
        }

    @Test
    fun theFirstShowFetchesTheWholeSetAndKeepsItOnThePhone() =
        runTest {
            val run = LayerRun(this)
            run.layer.show(listOf(server), online = true)
            runCurrent()
            assertEquals(listOf<Instant?>(null), run.source.asked)
            assertEquals(BitcoinLayerState.Shown(parseBtcMapPlaces(lugano).mapNotNull { it.place }), run.layer.state.value)
            // A new run reads the copy: drawn at once, nothing asked within the day.
            val next = LayerRun(this, file = run.file, now = now + 23.hours)
            next.layer.show(listOf(server), online = true)
            runCurrent()
            assertEquals(run.layer.state.value, next.layer.state.value)
            assertEquals(emptyList(), next.source.asked)
        }

    @Test
    fun aCopyOlderThanADayAsksWhatChangedSinceBtcMapsLatestChange() =
        runTest {
            val first = LayerRun(this)
            first.layer.show(listOf(server), online = true)
            runCurrent()
            val later =
                LayerRun(
                    this,
                    file = first.file,
                    now = now + 25.hours,
                    answer = SourceAnswer.Answered(parseBtcMapPlaces(changesSince), server),
                )
            later.layer.show(listOf(server), online = true)
            runCurrent()
            // An hour before the latest change of the whole set, by BTC Map's clock, not the phone's.
            assertEquals(listOf<Instant?>(Instant.parse("2025-09-18T04:36:31.104Z")), later.source.asked)
            val shown = assertIs<BitcoinLayerState.Shown>(later.layer.state.value)
            assertEquals(listOf(1136L, 2045L, 6240L, 36095L), shown.places.map { it.id })
            // The next time asks from the latest change of these.
            val after = LayerRun(this, file = first.file, now = now + 50.hours)
            after.layer.show(listOf(server), online = true)
            runCurrent()
            assertEquals(listOf<Instant?>(Instant.parse("2026-12-14T10:42:12.555Z")), after.source.asked)
        }

    @Test
    fun withNothingOnThePhoneAndNoServerTheMapSaysSoUntilTheLayerIsOff() =
        runTest {
            val health = ServiceHealth()
            val run = LayerRun(this, answer = SourceAnswer.Unreachable, health = health)
            run.layer.show(listOf(server), online = true)
            runCurrent()
            assertEquals(BitcoinLayerState.Unreachable, run.layer.state.value)
            assertEquals(setOf(ServicePart.Bitcoin), health.missing.value)
            // Try again asks the list again.
            health.tryAgain()
            runCurrent()
            assertEquals(2, run.source.asked.size)
            run.layer.hide()
            assertEquals(BitcoinLayerState.Off, run.layer.state.value)
            assertEquals(emptySet(), health.missing.value)
        }

    @Test
    fun aCopyOnThePhoneStaysDrawnWhenNoServerAnswers() =
        runTest {
            val first = LayerRun(this)
            first.layer.show(listOf(server), online = true)
            runCurrent()
            val health = ServiceHealth()
            val later = LayerRun(this, file = first.file, now = now + 25.hours, answer = SourceAnswer.Unreachable, health = health)
            later.layer.show(listOf(server), online = true)
            runCurrent()
            assertEquals(first.layer.state.value, later.layer.state.value)
            assertEquals(emptySet(), health.missing.value)
        }

    @Test
    fun withoutAConnectionTheCopyIsDrawnAndNothingIsAsked() =
        runTest {
            val none = LayerRun(this)
            none.layer.show(listOf(server), online = false)
            runCurrent()
            assertEquals(BitcoinLayerState.NeedsConnection, none.layer.state.value)
            assertEquals(emptyList(), none.source.asked)
            // The connection back: the whole set comes.
            none.layer.show(listOf(server), online = true)
            runCurrent()
            assertIs<BitcoinLayerState.Shown>(none.layer.state.value)
            val offline = LayerRun(this, file = none.file, now = now + 30.hours)
            offline.layer.show(listOf(server), online = false)
            runCurrent()
            assertEquals(none.layer.state.value, offline.layer.state.value)
            assertEquals(emptyList(), offline.source.asked)
        }

    @Test
    fun offlineModeTurnedOnDuringTheFirstFetchStopsItWithoutNamingAnOutage() =
        runTest {
            val health = ServiceHealth()
            val waiting = CompletableDeferred<SourceAnswer<List<BtcMapChange>>>()
            val layer =
                BitcoinLayer(
                    { _, _ -> waiting.await() },
                    MemoryFile(),
                    backgroundScope,
                    health = health,
                    clock = FixedClock(now),
                    work = StandardTestDispatcher(testScheduler),
                )
            layer.show(listOf(server), online = true)
            runCurrent()
            assertEquals(BitcoinLayerState.Loading, layer.state.value)
            layer.show(listOf(server), online = false)
            runCurrent()
            waiting.complete(SourceAnswer.Unreachable)
            runCurrent()
            assertEquals(BitcoinLayerState.NeedsConnection, layer.state.value)
            assertEquals(emptySet(), health.missing.value)
        }

    @Test
    fun turnedOffWhileTheCopyIsReadItIsReadAgainNextTime() =
        runTest {
            val first = LayerRun(this)
            first.layer.show(listOf(server), online = true)
            runCurrent()
            val slow = SlowFile(first.file.text)
            val layer =
                BitcoinLayer(
                    FakeSource(SourceAnswer.Unreachable),
                    slow,
                    backgroundScope,
                    work = StandardTestDispatcher(testScheduler),
                    clock = FixedClock(now),
                )
            layer.show(listOf(server), online = false)
            runCurrent()
            layer.hide()
            slow.release.complete(Unit)
            runCurrent()
            assertEquals(BitcoinLayerState.Off, layer.state.value)
            layer.show(listOf(server), online = false)
            runCurrent()
            assertEquals(first.layer.state.value, layer.state.value)
        }

    @Test
    fun aCopyNeverAskedFromATimeIsReplacedByTheWholeSet() =
        runTest {
            val stale = KeptBitcoinPlaces(fetchedAt = 0, since = null, places = listOf(BitcoinPlace(1, 0.0, 0.0, "Gone", "node:1")))
            val file = MemoryFile(Json.encodeToString(KeptBitcoinPlaces.serializer(), stale))
            val run = LayerRun(this, file = file)
            run.layer.show(listOf(server), online = true)
            runCurrent()
            assertEquals(listOf<Instant?>(null), run.source.asked)
            assertEquals(listOf(1136L, 2045L, 6240L), assertIs<BitcoinLayerState.Shown>(run.layer.state.value).places.map { it.id })
        }

    @Test
    fun aBadgeOpensItsPlaceByItsNumberOrOsmElement() {
        val places = parseBtcMapPlaces(lugano).mapNotNull { it.place }
        val osmOnly = osmBitcoinPlace(OsmId(OsmType.Node, 42), 46.005, 8.96, "Lightning Café")
        val all = places + osmOnly
        val features = bitcoinPinFeatures(all)
        assertEquals(4, features.features.size)
        val tappedBtcMap = listOf(features.features[2].properties)
        assertEquals(pane, bitcoinPlaceOfPin(tappedBtcMap, all))
        assertNull(bitcoinPlaceOfPin(tappedBtcMap, places.dropLast(1)))
        val tappedOsm = listOf(features.features.last().properties)
        assertEquals(osmOnly, bitcoinPlaceOfPin(tappedOsm, all))
        assertEquals(
            PlaceRef(
                uri = "https://www.openstreetmap.org/node/42",
                name = "Lightning Café",
                point = GeoPoint(46.005, 8.96),
                osm = OsmId(OsmType.Node, 42),
                source = PlaceSource.Map,
            ),
            osmOnly.toPlaceRef(),
        )
    }

    @Test
    fun keptOsmBitcoinPlacesSupplementBtcMapAndDeduplicateByOsmId() =
        runTest {
            val view = GeoBox(west = 8.94, south = 46.00, east = 8.98, north = 46.02)
            // pane (node:2288142607) is already in BTC Map's lugano list; node:999 is not.
            val extra = osmBitcoinPlace(OsmId(OsmType.Node, 999), 46.008, 8.962, "Café XBT")
            val asked = mutableListOf<GeoBox>()
            val run =
                LayerRun(
                    this,
                    offline =
                        KeptBitcoinOsmPlaces { box ->
                            asked += box
                            listOf(pane.copy(id = 0L), extra)
                        },
                )
            run.layer.show(listOf(server), online = true)
            run.layer.onCameraIdle(view, zoom = 14.0)
            runCurrent()
            assertEquals(listOf(view), asked)
            val shown = assertIs<BitcoinLayerState.Shown>(run.layer.state.value)
            assertEquals(listOf(1136L, 2045L, 6240L), shown.places.map { it.id })
            assertEquals(listOf(extra), shown.osmPlaces)
            // Zoomed out below 14 clears the kept OSM places without asking offline.
            run.layer.onCameraIdle(view, zoom = 13.9)
            runCurrent()
            assertEquals(1, asked.size)
            assertEquals(emptyList(), assertIs<BitcoinLayerState.Shown>(run.layer.state.value).osmPlaces)
        }

    @Test
    fun offlineWithoutBtcMapDrawsKeptOsmPlacesWithNoOutageAndRetriesOnline() =
        runTest {
            val health = ServiceHealth()
            val view = GeoBox(west = 8.94, south = 46.00, east = 8.98, north = 46.02)
            val extra = osmBitcoinPlace(OsmId(OsmType.Node, 999), 46.008, 8.962, "Café XBT")
            val run =
                LayerRun(
                    this,
                    answer = SourceAnswer.Unreachable,
                    health = health,
                    offline = KeptBitcoinOsmPlaces { listOf(extra) },
                )
            // Offline mode with no BTC Map list yet: draws the kept OSM place without naming an outage.
            run.layer.show(listOf(server), online = false)
            run.layer.onCameraIdle(view, zoom = 15.0)
            runCurrent()
            val offlineShown = assertIs<BitcoinLayerState.Shown>(run.layer.state.value)
            assertEquals(emptyList(), offlineShown.places)
            assertEquals(listOf(extra), offlineShown.osmPlaces)
            assertFalse(offlineShown.unreachable)
            assertEquals(emptySet(), health.missing.value)
            // Online with BTC Map failing: still draws the kept OSM place, and names BTC Map's outage.
            run.layer.show(listOf(server), online = true)
            runCurrent()
            val onlineUnreachable = assertIs<BitcoinLayerState.Shown>(run.layer.state.value)
            assertEquals(listOf(extra), onlineUnreachable.osmPlaces)
            assertTrue(onlineUnreachable.unreachable)
            assertEquals(setOf(ServicePart.Bitcoin), health.missing.value)
            // Try again asks BTC Map again.
            health.tryAgain()
            runCurrent()
            assertEquals(2, run.source.asked.size)
        }

    @Test
    fun hidingBeforeOfflineReadFinishesDrawsNothing() =
        runTest {
            val queued = ArrayDeque<Runnable>()
            val heldIo =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        queued += block
                    }
                }
            val view = GeoBox(west = 8.94, south = 46.00, east = 8.98, north = 46.02)
            val run =
                LayerRun(
                    this,
                    offline = KeptBitcoinOsmPlaces { listOf(osmBitcoinPlace(OsmId(OsmType.Node, 999), 46.008, 8.962, "Late")) },
                    io = heldIo,
                )
            run.layer.show(listOf(server), online = false)
            run.layer.onCameraIdle(view, zoom = 15.0)
            runCurrent()
            assertEquals(1, queued.size)
            run.layer.hide()
            while (queued.isNotEmpty()) queued.removeFirst().run()
            runCurrent()
            assertEquals(BitcoinLayerState.Off, run.layer.state.value)
        }

    @Test
    fun offlineOsmBitcoinPlacesCreditOpenStreetMapOnce() {
        val plain = listOf(AttributionLink("My tiles", "https://tiles.example.org"))
        assertEquals(plain, mapCreditsOf(plain, emptyList(), openStreetMap = false))
        assertEquals(plain + ServerDefaults.openStreetMap, mapCreditsOf(plain, emptyList(), openStreetMap = true))
        val style = plain + ServerDefaults.openStreetMap
        assertEquals(style, mapCreditsOf(style, emptyList(), openStreetMap = true))
    }

    @Test
    fun onlineRefreshDeduplicatesAlreadyShownOsmPlaceAndOfflineErrorsStayHarmless() =
        runTest {
            val view = GeoBox(west = 8.94, south = 46.00, east = 8.98, north = 46.02)
            val added = osmBitcoinPlace(OsmId(OsmType.Node, 42), 46.005, 8.96, "Lightning Café")
            val run = LayerRun(this, offline = KeptBitcoinOsmPlaces { listOf(added) })
            run.layer.show(listOf(server), online = false)
            run.layer.onCameraIdle(view, zoom = 15.0)
            runCurrent()
            val offlineShown = assertIs<BitcoinLayerState.Shown>(run.layer.state.value)
            assertEquals(listOf(added), offlineShown.osmPlaces)
            // Online refresh returns node:42 in BTC Map: it moves from osmPlaces to places.
            val refresh =
                listOf(
                    BtcMapChange(
                        id = 999L,
                        place = BitcoinPlace(id = 999, lat = 46.005, lon = 8.96, name = "Lightning Café", osm = "node:42"),
                        updatedAt = Instant.parse("2026-12-20T00:00:00Z"),
                    ),
                )
            run.source.answer = SourceAnswer.Answered(refresh, server)
            run.layer.show(listOf(server), online = true)
            runCurrent()
            val onlineShown = assertIs<BitcoinLayerState.Shown>(run.layer.state.value)
            assertEquals(listOf(999L), onlineShown.places.map { it.id })
            assertEquals(emptyList(), onlineShown.osmPlaces)

            val failingOffline =
                LayerRun(
                    this,
                    offline = KeptBitcoinOsmPlaces { error("disk read failed") },
                )
            failingOffline.layer.show(listOf(server), online = true)
            failingOffline.layer.onCameraIdle(view, zoom = 15.0)
            runCurrent()
            val fallbackShown = assertIs<BitcoinLayerState.Shown>(failingOffline.layer.state.value)
            assertEquals(3, fallbackShown.places.size)
            assertEquals(emptyList(), fallbackShown.osmPlaces)
        }

    @Test
    fun anUnreadableCopyIsFetchedAgain() =
        runTest {
            val run = LayerRun(this, file = MemoryFile("{not json"))
            run.layer.show(listOf(server), online = true)
            runCurrent()
            assertEquals(listOf<Instant?>(null), run.source.asked)
            assertNotNull(run.file.text?.takeIf { it.startsWith("{\"fetchedAt\"") })
        }

    @Test
    fun aFailingServerHandsOverToTheNextOne() =
        runTest {
            val asked = mutableListOf<String>()
            val engine =
                MockEngine { request ->
                    asked += request.url.toString()
                    if (request.url.host == "down.test") {
                        respondError(HttpStatusCode.ServiceUnavailable)
                    } else {
                        respond(lugano, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/json"))
                    }
                }
            val answer = HttpBtcMap(HttpClient(engine)).changes(listOf("https://down.test", server), since = null)
            val answered = assertIs<SourceAnswer.Answered<List<BtcMapChange>>>(answer)
            assertEquals(server, answered.server)
            assertEquals(3, answered.value.size)
            assertEquals(listOf("down.test", "api.btcmap.org"), asked.map { it.substringAfter("://").substringBefore('/') })
        }

    private class FakeSource(
        var answer: SourceAnswer<List<BtcMapChange>>,
    ) : BitcoinPlacesSource {
        val asked = mutableListOf<Instant?>()

        override suspend fun changes(
            servers: List<String>,
            since: Instant?,
        ): SourceAnswer<List<BtcMapChange>> {
            asked += since
            return answer
        }
    }

    private class SlowFile(
        private val text: String?,
    ) : BitcoinPlacesFile {
        val release = CompletableDeferred<Unit>()

        override suspend fun read(): String? {
            release.await()
            return text
        }

        override suspend fun write(text: String) = Unit
    }

    private class MemoryFile(
        var text: String? = null,
    ) : BitcoinPlacesFile {
        override suspend fun read(): String? = text

        override suspend fun write(text: String) {
            this.text = text
        }
    }

    private inner class LayerRun(
        scope: TestScope,
        val file: MemoryFile = MemoryFile(),
        now: Instant = this@BitcoinPlacesTest.now,
        answer: SourceAnswer<List<BtcMapChange>> = SourceAnswer.Answered(parseBtcMapPlaces(lugano), server),
        health: ServiceHealth? = null,
        offline: KeptBitcoinOsmPlaces? = null,
        io: CoroutineDispatcher = Dispatchers.Unconfined,
    ) {
        val source = FakeSource(answer)
        val layer =
            BitcoinLayer(
                source,
                file,
                scope.backgroundScope,
                health = health,
                clock = FixedClock(now),
                work = StandardTestDispatcher(scope.testScheduler),
                offline = offline,
                io = io,
            )
    }

    private class FixedClock(
        private val at: Instant,
    ) : Clock {
        override fun now(): Instant = at
    }

    private fun fixture(name: String): String = FileSystem.SYSTEM.read("src/commonTest/fixtures/btcmap/$name".toPath()) { readUtf8() }

    @Test
    fun corruptCoordinatesAndSavedCacheEntriesAreFilteredWithoutCrashing() =
        runTest {
            assertNull(BitcoinPlace(1L, 95.0, 8.5, "Bad Lat", "node:1").toPlaceRef())
            assertNull(BitcoinPlace(2L, Double.NaN, 8.5, "NaN", "node:2").toPlaceRef())

            val badSaved =
                KeptBitcoinPlaces(
                    fetchedAt = now.toEpochMilliseconds(),
                    since = "2026-12-14T11:42:12.555Z",
                    places =
                        listOf(
                            pane,
                            BitcoinPlace(9L, 95.0, 8.5, "Out of range", "node:9"),
                            BitcoinPlace(10L, 46.0, 8.9, "Bad OSM", "area:10"),
                        ),
                )
            val run = LayerRun(this, file = MemoryFile(Json.encodeToString(KeptBitcoinPlaces.serializer(), badSaved)))
            run.layer.show(listOf(server), online = false)
            run.layer.onCameraIdle(GeoBox(west = 7.0, south = 45.0, east = 8.0, north = 46.0), zoom = 14.0)
            runCurrent()
            val shown = assertIs<BitcoinLayerState.Shown>(run.layer.state.value)
            assertEquals(listOf(pane), shown.places)
            assertEquals(pane.let { GeoPoint(it.lat, it.lon) }, shown.nearestOutOfView)

            val corruptCandidates = listOf(BitcoinPlace(9L, Double.NaN, 8.5, "NaN", "node:9"), pane)
            assertEquals(
                false to GeoPoint(pane.lat, pane.lon),
                computeBitcoinViewMatch(GeoBox(7.0, 45.0, 8.0, 46.0), 14.0, corruptCandidates, emptyList()),
            )
            assertEquals(false to null, computeBitcoinViewMatch(GeoBox(7.0, 95.0, 8.0, 96.0), 14.0, corruptCandidates, emptyList()))
            val badInBox = listOf(BitcoinPlace(9L, 95.5, 8.5, "Out of range in wide box", "node:9"))
            assertEquals(false to null, computeBitcoinViewMatch(GeoBox(7.0, 94.0, 9.0, 96.0), 14.0, badInBox, emptyList()))

            val badEpoch = KeptBitcoinPlaces(fetchedAt = Long.MAX_VALUE, since = "2026-12-14T11:42:12.555Z", places = listOf(pane))
            val refetchRun = LayerRun(this, file = MemoryFile(Json.encodeToString(KeptBitcoinPlaces.serializer(), badEpoch)))
            refetchRun.layer.show(listOf(server), online = true)
            runCurrent()
            assertEquals(listOf<Instant?>(null), refetchRun.source.asked)

            val futureEpoch =
                KeptBitcoinPlaces(
                    fetchedAt = now.toEpochMilliseconds() + 365L * 86_400_000L,
                    since = "2026-12-14T11:42:12.555Z",
                    places = listOf(pane),
                )
            val futureRun = LayerRun(this, file = MemoryFile(Json.encodeToString(KeptBitcoinPlaces.serializer(), futureEpoch)))
            futureRun.layer.show(listOf(server), online = true)
            runCurrent()
            assertEquals(1, futureRun.source.asked.size)
        }
}
