package to.pubky.maps

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.links.FakeMapLinks
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkedPlaces
import to.pubky.maps.links.openedLink
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OwnPlaceOpenerTest {
    @Test
    fun openStreetMapLinksSkipOvertureLookup() =
        runTest(StandardTestDispatcher()) {
            val links = FakeMapLinks { openedLink(source = it, name = "Café") }
            val linkedPlaces = LinkedPlaces(links, backgroundScope, clock = TestClock())
            val lookedUp = mutableListOf<String>()
            val opener =
                OwnPlaceOpener(backgroundScope, linkedPlaces, links) { uri ->
                    lookedUp += uri
                    null
                }

            val osm = "https://www.openstreetmap.org/node/270803095"
            opener.open(osm, point = null, own = null, pinakes = listOf("https://pinakes.example"))
            runCurrent()

            assertTrue(lookedUp.isEmpty(), "OSM links must not look up Overture files")
            assertEquals(
                osm,
                linkedPlaces.state.value.place
                    ?.uri,
            )
        }

    @Test
    fun lateOvertureLookupAnswerIsDroppedWhenAnotherPlaceOpenedMeanwhile() =
        runTest(StandardTestDispatcher()) {
            val links = FakeMapLinks { openedLink(source = it, name = "Later") }
            val linkedPlaces = LinkedPlaces(links, backgroundScope, clock = TestClock())
            val gate = CompletableDeferred<PlaceRef?>()
            val opener =
                OwnPlaceOpener(backgroundScope, linkedPlaces, links) { _ ->
                    gate.await()
                }

            opener.open("http://www.x.ch/a?id=3", point = null, own = null, pinakes = emptyList())
            runCurrent()

            val newer = PlaceRef("geo:47.37,8.54", "Newer place", GeoPoint(47.37, 8.54), osm = null, source = PlaceSource.Coordinates)
            linkedPlaces.show(newer)

            gate.complete(
                PlaceRef(
                    "http://www.x.ch/a?id=3",
                    "Stale Overture",
                    GeoPoint(47.0, 8.0),
                    osm = null,
                    source = PlaceSource.Overture,
                    overtureId = "ov-1",
                ),
            )
            runCurrent()

            assertEquals(newer, linkedPlaces.state.value.place)
        }
}
