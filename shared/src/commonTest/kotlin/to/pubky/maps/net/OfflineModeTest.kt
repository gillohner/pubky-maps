package to.pubky.maps.net

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.maplibre.compose.resource.MapResourceError
import org.maplibre.compose.resource.MapResourceKind
import org.maplibre.compose.resource.MapResourceLoad
import to.pubky.maps.offline.OfflineMapResources
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A network spy: with Offline mode on, no request of the map, search, places or routing leaves the phone. */
@OptIn(ExperimentalCoroutinesApi::class)
class OfflineModeTest {
    private val sent = mutableListOf<String>()

    private fun spy(): HttpClient =
        HttpClient(
            MockEngine { request ->
                sent += request.url.toString()
                respond("{}")
            },
        ) { install(OfflineModeGate) }

    @AfterTest
    fun off() = OfflineMode.set(false)

    @Test
    fun theGateRefusesEveryRequestOffThePhoneWhileOn() =
        runTest {
            val client = spy()
            client.get("https://photon.komoot.io/api?q=cafe")
            assertEquals(1, sent.size)
            OfflineMode.set(true)
            for (url in listOf(
                "https://photon.komoot.io/api?q=cafe",
                "https://valhalla1.openstreetmap.de/route",
                "https://ovp.dresel.systems/api/interpreter",
            )) {
                assertFailsWith<OfflineModeException> { client.get(url) }
            }
            // A server on the phone itself (a test's fixtures) still answers.
            client.get("http://127.0.0.1:8765/fixture")
            assertEquals(listOf("https://photon.komoot.io/api?q=cafe", "http://127.0.0.1:8765/fixture"), sent)
            OfflineMode.set(false)
            client.get("https://photon.komoot.io/api?q=cafe")
            assertEquals(3, sent.size)
        }

    @Test
    fun whatIsAskedAgainAfterTheSwitchWaitsForTheGateToOpen() =
        runTest {
            OfflineMode.set(true)
            var asked = false
            val waiting =
                launch {
                    OfflineMode.awaitOff()
                    asked = true
                }
            runCurrent()
            assertEquals(false, asked)
            // The stored setting reaches the gate.
            OfflineMode.set(false)
            runCurrent()
            assertEquals(true, asked)
            waiting.join()
            // Already off: no wait. Still on after the wait: it gives up, and the request is refused as before.
            OfflineMode.awaitOff()
            OfflineMode.set(true)
            OfflineMode.awaitOff()
            assertEquals(true, OfflineMode.on)
        }

    @Test
    fun theMapAsksNoServerWhileOnButACustomAreasDownloadStillGoes() =
        runTest {
            // The map's client as the app makes it for downloads: no gate of its own.
            val plain =
                HttpClient(
                    MockEngine { request ->
                        sent += request.url.toString().also { }
                        respond("{}")
                    },
                )
            val resources = OfflineMapResources({ plain }, downloading = { false }, offlineMode = { OfflineMode.on })
            OfflineMode.set(true)
            // Every request of the map is the provider's, so MapLibre's own client asks nothing either.
            assertTrue(resources.accepts("https://tiles.openfreemap.org/planet/1/0/0.pbf", MapResourceKind.Tile))
            assertTrue(resources.accepts("https://tiles.openfreemap.org/styles/liberty", MapResourceKind.Style))
            val tile = resources.load(offline = false, url = "https://tiles.openfreemap.org/planet/1/0/0.pbf")
            assertEquals(MapResourceError.Connection, assertIs<MapResourceLoad.Failed>(tile).reason)
            val style = resources.load(offline = false, url = "https://tiles.openfreemap.org/styles/liberty")
            assertIs<MapResourceLoad.Failed>(style)
            assertTrue(sent.isEmpty())
            // A custom area's download, which the user started, still fetches.
            resources.load(offline = true, url = "https://tiles.openfreemap.org/planet/1/0/0.pbf")
            assertEquals(1, sent.size)
            // Off again: the map's tiles are MapLibre's own client's, as before.
            OfflineMode.set(false)
            assertTrue(!resources.accepts("https://tiles.openfreemap.org/planet/1/0/0.pbf", MapResourceKind.Tile))
        }

    @Test
    fun inOfflineModeACustomAreasStyleIsAnsweredFromItsKeptCopy() =
        runTest {
            val plain =
                HttpClient(
                    MockEngine { request ->
                        sent += request.url.toString().also { }
                        respond("{}")
                    },
                )
            val area = "https://tiles.openfreemap.org/styles/liberty"
            val resources =
                OfflineMapResources({ plain }, downloading = { false }, keepsCopy = { it == area }, offlineMode = { OfflineMode.on })
            OfflineMode.set(true)
            val copy = "{\"version\":8}".encodeToByteArray()
            val kept = resources.load(offline = false, url = area, priorData = copy)
            assertTrue(copy.contentEquals(assertIs<MapResourceLoad.Bytes>(kept).bytes))
            assertIs<MapResourceLoad.NotModified>(resources.load(offline = false, url = area, priorEtag = "e"))
            // Another style, and the area's style with no copy, fail at once.
            assertIs<MapResourceLoad.Failed>(
                resources.load(offline = false, url = "https://tiles.versatiles.org/style.json", priorData = copy),
            )
            assertIs<MapResourceLoad.Failed>(resources.load(offline = false, url = area))
            assertTrue(sent.isEmpty())
        }

    @Test
    fun theSettingIsKnownOnceSet() =
        runTest {
            OfflineMode.set(true)
            OfflineMode.awaitKnown()
            assertTrue(OfflineMode.on)
        }
}
