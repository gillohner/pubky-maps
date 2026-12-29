package to.pubky.maps.links

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import to.pubky.maps.account.SharedCore
import to.pubky.maps.core.PubkyMapsCore
import to.pubky.maps.core.defaultCoreConfig
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.toPlaceRef
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [CoreMapLinks] on the real Rust core (a build for this machine, loaded through JNA), with no
 * network: Pinakes on a port that refuses, so a link opens from its text.
 */
class RealCoreMapLinksTest {
    private val core =
        SharedCore {
            val config = defaultCoreConfig()
            config.dhtEnabled = false
            config.pkarrRelays = listOf("http://127.0.0.1:9")
            config.authRelayUrls = listOf("http://127.0.0.1:9/inbox")
            PubkyMapsCore.create(config)
        }
    private val links = CoreMapLinks(core::get)
    private val noPinakes = listOf("http://127.0.0.1:9")

    @Test
    fun aGoogleLinkOpensAtItsPlaceFromTheLinkTextWhenPinakesIsUnreachable() =
        runBlocking {
            val link =
                "https://www.google.com/maps/place/Z%C3%BCrich+HB/@47.3721439,8.5351212,17z/data=!3m1!4b1!8m2!3d47.3778579!4d8.5403226"
            val opened = links.open("Zürich HB\n$link", noPinakes)!!
            assertEquals(link, opened.sourceUri, "the link the user had, without the shared text")
            assertEquals(LinkProvider.Google, opened.provider)
            assertEquals("Zürich HB", opened.name)
            assertEquals(GeoPoint(47.3778579, 8.5403226), opened.point)
            assertTrue(opened.offline)
            assertTrue(opened.pinakesUnreachable)
            assertFalse(opened.shortLinkUnfollowed)
            assertFalse(opened.fromPinakes)
            assertEquals(PlaceSource.LinkText, opened.toPlaceRef().source)
        }

    @Test
    fun anOsmLinkKeepsItsElementAndAGeoSearchItsQuery() =
        runBlocking {
            val osm = links.open("https://www.openstreetmap.org/way/50637691", noPinakes)!!
            assertEquals(OsmId(OsmType.Way, 50637691), osm.osm)
            val search = links.open("geo:0,0?q=Bahnhofstrasse+1+Z%C3%BCrich", noPinakes)!!
            assertNull(search.point)
            assertEquals("Bahnhofstrasse 1 Zürich", search.query)
        }

    @Test
    fun textWithoutAMapLinkOpensNothing() =
        runBlocking {
            assertNull(links.read("hello https://example.com"))
            assertNull(links.open("hello https://example.com", noPinakes))
        }

    @Test
    fun theTextAloneIsReadWithoutTheCoreInstance() {
        // A core that cannot be built: read never asks for it.
        val noCore = CoreMapLinks { error("no core") }
        val view = noCore.read("https://www.google.com/maps/@47.37,8.54,15z")!!
        assertTrue(view.pointIsView)
        assertEquals(GeoPoint(47.37, 8.54), view.point)
        val pin = noCore.read("geo:0,0?q=47.37,8.54(Test)")!!
        assertEquals("Test", pin.name)
        assertFalse(pin.pointIsView)
        assertFalse(pin.offline)
    }

    @Test
    fun sharedTextThatKotlinPassesTheCoreReads() {
        // Just under the byte limit both sides share, with two-byte characters.
        val text = "${"ü".repeat((IncomingLinks.MAX_TEXT_BYTES - 40) / 2)}\ngeo:47.37,8.54"
        val passed = IncomingLinks.textOf(IncomingLinks.ACTION_SEND, null, text, null)!!
        assertEquals(GeoPoint(47.37, 8.54), links.read(passed)?.point)
    }

    @Test
    fun linksAreBuiltByTheCore() {
        val place = LinkTarget(GeoPoint(47.37, 8.54), "Café & Bar")
        assertEquals("geo:47.37,8.54?z=16&q=47.37,8.54(Caf%C3%A9%20%26%20Bar)", links.placeLink(LinkFormat.Geo, place))
        assertEquals(
            "https://www.openstreetmap.org/way/4",
            links.placeLink(LinkFormat.OpenStreetMap, place.copy(osm = OsmId(OsmType.Way, 4))),
        )
        assertEquals(
            "https://waze.com/ul?ll=47.37,8.54&navigate=yes",
            links.directionsLink(LinkFormat.Waze, place, TravelMode.Driving),
        )
        assertNull(links.directionsLink(LinkFormat.OrganicMaps, place, TravelMode.Driving))
        // Every format the Open in list uses builds a place link.
        for (format in LinkFormat.entries - LinkFormat.GoogleNavigation) {
            assertTrue(links.placeLink(format, place) != null, "$format")
        }
    }

    @Test
    fun multiStopRouteLinksRoundTripThroughTheRealCore() {
        val origin = LinkTarget(GeoPoint(47.3779, 8.5403), "Zürich HB")
        val stop1 = LinkTarget(GeoPoint(47.3748, 8.5435), "Central")
        val stop2 = LinkTarget(GeoPoint(47.3722, 8.5446), "Schober")
        val dest = LinkTarget(GeoPoint(47.3702, 8.5486), "Kunsthaus")
        val google =
            links.routeLink(LinkFormat.GoogleMaps, origin, listOf(stop1, stop2), dest, TravelMode.Cycling)!!
        val readGoogle = links.read(google)!!
        assertEquals(LinkProvider.Google, readGoogle.provider)
        assertEquals(TravelMode.Cycling, readGoogle.travelMode)
        assertEquals(GeoPoint(47.3779, 8.5403), readGoogle.origin?.point)
        assertEquals(listOf(GeoPoint(47.3748, 8.5435), GeoPoint(47.3722, 8.5446)), readGoogle.waypoints.map { it.point })
        assertEquals(GeoPoint(47.3702, 8.5486), readGoogle.point)

        val apple = links.routeLink(LinkFormat.AppleMaps, null, listOf(stop1), dest, TravelMode.Walking)!!
        val readApple = links.read(apple)!!
        assertEquals(LinkProvider.Apple, readApple.provider)
        assertEquals(TravelMode.Walking, readApple.travelMode)
        assertNull(readApple.origin)
        assertEquals(listOf(GeoPoint(47.3748, 8.5435)), readApple.waypoints.map { it.point })
        assertEquals(GeoPoint(47.3702, 8.5486), readApple.point)

        assertNull(links.routeLink(LinkFormat.Waze, origin, listOf(stop1), dest, TravelMode.Driving))
        assertNull(links.routeLink(LinkFormat.OrganicMaps, origin, listOf(stop1), dest, TravelMode.Driving))
    }

    @Test
    fun googleDirLinksWithAndWithoutDataRoundTripWithoutLeakingOrigin() =
        runBlocking {
            val noData =
                "https://www.google.com/maps/dir/42+Private+Lane/Kunsthaus/Bellevue/@47.373,8.545,14z"
            val openedNoData = links.open(noData, noPinakes)!!
            assertTrue(openedNoData.pointIsView)
            assertFalse(openedNoData.sourceUri.contains("Private"))
            assertEquals("42 Private Lane", openedNoData.origin?.query)
            assertEquals(listOf("Kunsthaus"), openedNoData.waypoints.map { it.query })
            assertEquals("Bellevue", openedNoData.query)

            val withData =
                "https://www.google.com/maps/dir/42+Private+Lane/Kunsthaus/Bellevue/@47.373,8.545,14z/data=!4m20!4m19!1m5!1m1!1s0x47900a00aa:0x111!2m2!1d8.540192!2d47.377847!1m5!1m1!1s0x47900a00bb:0x222!2m2!1d8.548155!2d47.370216!1m5!1m1!1s0x47900a00cc:0x333!2m2!1d8.545096!2d47.367093!3e2"
            val openedWithData = links.open(withData, noPinakes)!!
            assertFalse(openedWithData.pointIsView)
            assertEquals("geo:47.36709,8.5451", openedWithData.sourceUri)
            assertEquals(TravelMode.Walking, openedWithData.travelMode)
            assertEquals(GeoPoint(47.377847, 8.540192), openedWithData.origin?.point)
            assertEquals(listOf(GeoPoint(47.370216, 8.548155)), openedWithData.waypoints.map { it.point })
            assertEquals(GeoPoint(47.367093, 8.545096), openedWithData.point)
            assertEquals("Bellevue", openedWithData.name)
        }

    @Test
    fun offlineModeSkipsCoreAndMarksShortLinksUnfollowed() =
        runBlocking {
            val noCore = CoreMapLinks { error("offline mode must not build core or reach network") }
            OfflineMode.set(true)
            try {
                val short = noCore.open("https://maps.app.goo.gl/AbCdEf123", noPinakes)!!
                assertTrue(short.shortLinkUnfollowed)
                assertTrue(short.offline)
                assertNull(short.point)

                val link =
                    "https://www.google.com/maps/place/Z%C3%BCrich+HB/@47.3721439,8.5351212,17z/data=!3m1!4b1!8m2!3d47.3778579!4d8.5403226"
                val opened = noCore.open("Zürich HB\n$link", noPinakes)!!
                assertFalse(opened.shortLinkUnfollowed)
                assertFalse(opened.fromPinakes)
                assertEquals(GeoPoint(47.3778579, 8.5403226), opened.point)
            } finally {
                OfflineMode.set(false)
            }
        }

    @Test
    fun openDispatchesParsingAndExpansionOntoIoEvenInOfflineMode() =
        runBlocking {
            val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "test-core-links-io") }
            val workerDispatcher = worker.asCoroutineDispatcher()
            val executionThreads = mutableListOf<String>()
            val trackingIo =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        workerDispatcher.dispatch(context) {
                            executionThreads += Thread.currentThread().name
                            block.run()
                        }
                    }
                }
            var offline = true
            var coreThread: String? = null
            val ioLinks =
                CoreMapLinks(
                    core = {
                        coreThread = Thread.currentThread().name
                        core.get()
                    },
                    offlineMode = { offline },
                    io = trackingIo,
                )
            val callerBase = Thread.currentThread().name.substringBefore(" @")
            try {
                val short = ioLinks.open("https://maps.app.goo.gl/AbCdEf123", noPinakes)!!
                assertTrue(short.shortLinkUnfollowed)
                assertTrue(executionThreads.isNotEmpty())
                assertTrue(executionThreads.all { it.startsWith("test-core-links-io") && !it.startsWith(callerBase) })
                assertNull(coreThread, "offline mode must still not touch core")

                offline = false
                executionThreads.clear()
                val link =
                    "https://www.google.com/maps/place/Z%C3%BCrich+HB/@47.3721439,8.5351212,17z/data=!3m1!4b1!8m2!3d47.3778579!4d8.5403226"
                val opened = ioLinks.open("Zürich HB\n$link", noPinakes)!!
                assertFalse(opened.shortLinkUnfollowed)
                assertTrue(executionThreads.isNotEmpty())
                assertTrue(executionThreads.all { it.startsWith("test-core-links-io") && !it.startsWith(callerBase) })
                assertTrue(coreThread?.startsWith("test-core-links-io") == true)
            } finally {
                worker.shutdownNow()
            }
        }
}
