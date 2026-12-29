package to.pubky.maps.links

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.TestClock
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.formatCoordinate
import to.pubky.maps.place.toPlaceRef
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock

class LinkedPlacesTest {
    private fun TestScope.linkedPlaces(
        links: MapLinks,
        clock: Clock = TestClock(),
    ) = LinkedPlaces(links, backgroundScope, clock = clock)

    @Test
    fun aPlaceShownInANewRunIsNotTakenForTheOneTheMapMovedToInTheLastRun() =
        runTest(StandardTestDispatcher()) {
            // The last run: a link opened and the map moved to it; the activity keeps that placedAt in
            // saved state.
            val clock = TestClock()
            val lastRun = linkedPlaces(FakeMapLinks { openedLink(source = it) }, clock)
            lastRun.open("geo:47.37,8.54", emptyList())
            runCurrent()
            val centredAt = lastRun.state.value.placedAt

            // The process was stopped. In the new one a link (or a saved point) is shown before the map
            // first composes, so the map sees this placedAt first, with the last run's still saved.
            clock.millis += 30_000
            val newRun = linkedPlaces(FakeMapLinks { openedLink(source = it) }, clock)
            newRun.open("geo:46.0,7.0", emptyList())
            runCurrent()
            assertNotEquals(centredAt, newRun.state.value.placedAt, "the map moves to the new link's place")
            val shownRun = linkedPlaces(FakeMapLinks(), clock)
            shownRun.show(PlaceRef("geo:46,7", "Home", GeoPoint(46.0, 7.0), null, PlaceSource.Coordinates))
            assertNotEquals(centredAt, shownRun.state.value.placedAt, "the map moves to the saved point")
        }

    @Test
    fun placesStillMoveTheMapWhenThePhonesClockGoesBack() =
        runTest(StandardTestDispatcher()) {
            val clock = TestClock()
            val links = FakeMapLinks { openedLink(source = it, point = GeoPoint(52.5163, 13.3777)) }
            links.fromText = { openedLink(source = it, point = GeoPoint(52.51, 13.39)) }
            links.gate = CompletableDeferred()
            val places = linkedPlaces(links, clock)
            places.open("geo:52.51,13.39", emptyList())
            runCurrent()
            val shown = places.state.value.placedAt
            assertEquals(TestClock.START, shown)
            // The clock goes back before the core's answer moves the point, and before the next link.
            clock.millis -= 60_000
            links.gate!!.complete(Unit)
            runCurrent()
            assertEquals(shown + 1, places.state.value.placedAt)
            places.close()
            assertEquals(shown + 1, places.state.value.placedAt, "a close moves the map nowhere")
            links.gate = null
            places.open("geo:52.51,13.39", emptyList())
            runCurrent()
            assertEquals(shown + 3, places.state.value.placedAt, "shown from the text, then refined")
        }

    @Test
    fun aLinkOpensAsThePlaceOnTheMap() =
        runTest(StandardTestDispatcher()) {
            val links = FakeMapLinks { openedLink(name = "Test") }
            links.gate = CompletableDeferred()
            val places = linkedPlaces(links)
            places.open("geo:47.37,8.54?q=Test", listOf("https://p1", "https://p2"))
            runCurrent()
            // Shown from the link text while the core still works on it.
            assertFalse(places.state.value.opening)
            assertEquals(
                "Test",
                places.state.value.place
                    ?.name,
            )
            links.gate!!.complete(Unit)
            runCurrent()
            val state = places.state.value
            assertFalse(state.opening)
            assertEquals("Test", state.place?.name)
            assertEquals(LinkProvider.Geo, state.provider)
            assertEquals(listOf("https://p1", "https://p2"), links.asked.single().second)
            places.close()
            assertNull(places.state.value.place)
        }

    @Test
    fun aShownPlaceAsksTheCoreNothingAndReplacesALinkStillOpening() =
        runTest(StandardTestDispatcher()) {
            val links = FakeMapLinks { text -> openedLink(source = text, name = text) }
            links.gate = CompletableDeferred()
            val places = linkedPlaces(links)
            places.open("geo:1,1", listOf("https://p1"))
            runCurrent()
            val before = places.state.value.placedAt
            val home = PlaceRef("geo:47.37031,8.55601", "Home", GeoPoint(47.37031, 8.55601), null, PlaceSource.Coordinates)
            places.show(home)
            links.gate!!.complete(Unit)
            runCurrent()
            val state = places.state.value
            assertEquals(home, state.place)
            assertNull(state.provider)
            assertFalse(state.opening)
            assertTrue(state.placedAt != before, "the map moves to the shown place")
            assertEquals(listOf("geo:1,1"), links.asked.map { it.first }, "the saved point went to no core and no Pinakes")
        }

    @Test
    fun aNewerLinkReplacesOneStillOpening() =
        runTest(StandardTestDispatcher()) {
            val links = FakeMapLinks { text -> openedLink(source = text, name = text) }
            links.gate = CompletableDeferred()
            val places = linkedPlaces(links)
            places.open("geo:1,1", emptyList())
            runCurrent()
            links.gate = null
            places.open("geo:2,2", emptyList())
            runCurrent()
            assertEquals(
                "geo:2,2",
                places.state.value.place
                    ?.uri,
            )
        }

    @Test
    fun textWithoutAPlaceSaysSoAndKeepsTheCurrentPlace() =
        runTest(StandardTestDispatcher()) {
            val links = FakeMapLinks { text -> if (text.startsWith("geo:")) openedLink(source = text) else null }
            val places = linkedPlaces(links)
            places.open("geo:47.37,8.54", emptyList())
            runCurrent()
            val message = async { places.messages.first() }
            runCurrent()
            places.open("hello", emptyList())
            runCurrent()
            assertEquals(LinkedPlaces.NOT_A_MAP_LINK, message.await())
            assertEquals(
                "geo:47.37,8.54",
                places.state.value.place
                    ?.uri,
            )
            assertFalse(places.state.value.opening)
            // The map does not move again to the place it already showed.
            val placedAt = places.state.value.placedAt
            places.open("hello again", emptyList())
            runCurrent()
            assertEquals(placedAt, places.state.value.placedAt)
        }

    @Test
    fun aNoteSentBeforeTheMapListensStillArrives() =
        runTest(StandardTestDispatcher()) {
            val places = linkedPlaces(FakeMapLinks())
            places.open("hello", emptyList())
            runCurrent()
            assertEquals(LinkedPlaces.NOT_A_MAP_LINK, places.messages.first())
        }

    @Test
    fun aResultAfterCloseIsDropped() =
        runTest(StandardTestDispatcher()) {
            val links = FakeMapLinks { text -> openedLink(source = text) }
            links.gate = CompletableDeferred()
            val places = linkedPlaces(links)
            places.open("geo:1,1", emptyList())
            runCurrent()
            places.close()
            links.gate!!.complete(Unit)
            runCurrent()
            assertNull(places.state.value.place)
            assertFalse(places.state.value.opening)
        }

    @Test
    fun theSameLinkOpenedAgainMovesTheMapAgain() =
        runTest(StandardTestDispatcher()) {
            val places = linkedPlaces(FakeMapLinks { text -> openedLink(source = text) })
            places.open("geo:1,1", emptyList())
            runCurrent()
            val first = places.state.value.placedAt
            places.open("geo:1,1", emptyList())
            runCurrent()
            assertEquals(
                "geo:1,1",
                places.state.value.place
                    ?.uri,
            )
            assertTrue(places.state.value.placedAt > first)
        }

    @Test
    fun aPointFromTheTextShowsBeforeTheCoreAnswersAndTheCoreRefinesIt() =
        runTest(StandardTestDispatcher()) {
            val link = "https://osmand.net/map?pin=52.51,13.39"
            val links =
                FakeMapLinks { openedLink(source = it, name = "Brandenburger Tor", point = GeoPoint(52.5163, 13.3777), fromPinakes = true) }
            links.fromText = { openedLink(source = it, name = null, point = GeoPoint(52.51, 13.39)) }
            links.gate = CompletableDeferred()
            val places = linkedPlaces(links)
            places.open(link, listOf("https://pinakes.example"))
            runCurrent()
            // Pinakes has not answered (a silent server can take its whole deadline): the place is
            // already on the map, from the link text.
            val early = places.state.value
            assertFalse(early.opening)
            assertEquals(GeoPoint(52.51, 13.39), early.place?.point)
            assertEquals(link, early.place?.uri)
            assertEquals(PlaceSource.LinkText, early.place?.source)
            links.gate!!.complete(Unit)
            runCurrent()
            val late = places.state.value
            assertEquals("Brandenburger Tor", late.place?.name)
            assertEquals(PlaceSource.Pinakes, late.place?.source)
            assertEquals(link, late.place?.uri, "the link the user had stays the place's URI")
            // The card's point moved, so the map moves once more.
            assertTrue(late.placedAt > early.placedAt)
        }

    @Test
    fun aShortLinkWaitsForItsRedirectAndAnUnmovedPointDoesNotMoveTheMapAgain() =
        runTest(StandardTestDispatcher()) {
            val links = FakeMapLinks { openedLink(source = it, point = GeoPoint(47.37786, 8.54032), provider = LinkProvider.Google) }
            links.fromText = { openedLink(source = it, name = "Zürich HB", point = null, provider = LinkProvider.Google) }
            links.gate = CompletableDeferred()
            val places = linkedPlaces(links)
            places.open("Zürich HB\nhttps://maps.app.goo.gl/abc", emptyList())
            runCurrent()
            assertTrue(places.state.value.opening)
            assertNull(places.state.value.place)
            links.gate!!.complete(Unit)
            runCurrent()
            assertEquals(
                GeoPoint(47.37786, 8.54032),
                places.state.value.place
                    ?.point,
            )

            // A geo: link that Pinakes does not know: same point before and after, one move.
            val same = FakeMapLinks { openedLink(source = it) }
            same.gate = CompletableDeferred()
            val other = linkedPlaces(same)
            other.open("geo:47.37,8.54", emptyList())
            runCurrent()
            val first = other.state.value.placedAt
            same.gate!!.complete(Unit)
            runCurrent()
            assertEquals(first, other.state.value.placedAt)
        }

    @Test
    fun withoutACoreTheLinkTextStillShowsMarkedOffline() =
        runTest(StandardTestDispatcher()) {
            val links = FakeMapLinks { openedLink(source = it, name = "Test") }
            links.coreFails = true
            val reported = mutableListOf<Boolean>()
            val places = LinkedPlaces(links, backgroundScope) { reported += it }
            places.open("geo:47.37,8.54?q=47.37,8.54(Test)", listOf("https://pinakes.example"))
            runCurrent()
            val place = places.state.value.place!!
            assertEquals("Test", place.name)
            assertTrue(place.offline)
            // Nothing was asked, so nothing is said about Pinakes.
            assertTrue(reported.isEmpty())
        }

    @Test
    fun pinakesReachabilityGoesToServiceHealth() =
        runTest(StandardTestDispatcher()) {
            var unreachable = true
            val links = FakeMapLinks { openedLink(source = it, pinakesUnreachable = unreachable) }
            val reported = mutableListOf<Boolean>()
            val places = LinkedPlaces(links, backgroundScope) { reported += it }
            places.open("geo:1,1", listOf("https://pinakes.example"))
            runCurrent()
            assertTrue(
                places.state.value.place!!
                    .offline,
            )
            unreachable = false
            places.open("geo:2,2", listOf("https://pinakes.example"))
            runCurrent()
            // No servers: Pinakes is not asked, so nothing is reported.
            places.open("geo:3,3", emptyList())
            runCurrent()
            assertEquals(listOf(false, true), reported)
        }

    @Test
    fun aLinkIsReadOnlyWithThePinakesServersTheAppCanRead() =
        runTest(StandardTestDispatcher()) {
            val links = FakeMapLinks { openedLink(source = it, pinakesUnreachable = true) }
            val reported = mutableListOf<Boolean>()
            val places =
                LinkedPlaces(
                    links,
                    backgroundScope,
                    readablePinakes = { list -> list - "https://newer.test" },
                ) { reported += it }
            places.open("geo:1,1", listOf("https://newer.test", "https://pinakes.example"))
            runCurrent()
            assertEquals(listOf("geo:1,1" to listOf("https://pinakes.example")), links.asked)
            assertEquals(listOf(false), reported)

            // Every server of the list in another card shape: Pinakes is not asked, so nothing is said
            // about it.
            places.open("geo:2,2", listOf("https://newer.test"))
            runCurrent()
            assertEquals(listOf("geo:2,2" to emptyList<String>()), links.asked.drop(1))
            assertEquals(listOf(false), reported)
        }

    @Test
    fun aPlaceFromPinakesIsNotOfflineEvenWhenTheShortLinkFailed() =
        runTest(StandardTestDispatcher()) {
            val links = FakeMapLinks { openedLink(source = it, fromPinakes = true, shortLinkUnfollowed = true) }
            val places = linkedPlaces(links)
            places.open("https://maps.app.goo.gl/abc", emptyList())
            runCurrent()
            val place = places.state.value.place!!
            assertFalse(place.offline)
            assertFalse(place.shortLinkUnfollowed)

            val failed = linkedPlaces(FakeMapLinks { openedLink(source = it, point = null, shortLinkUnfollowed = true) })
            failed.open("https://maps.app.goo.gl/abc", emptyList())
            runCurrent()
            assertTrue(
                failed.state.value.place!!
                    .shortLinkUnfollowed,
            )
        }

    @Test
    fun mapViewsAndSearchesAreNotPinned() {
        val view = openedLink(name = null, pointIsView = true).toPlaceRef()
        assertFalse(view.pinned)
        assertTrue(view.viewOnly)
        val search = openedLink(name = null, query = "restaurants").toPlaceRef()
        assertFalse(search.pinned)
        assertFalse(search.viewOnly)
        val place = openedLink().toPlaceRef()
        assertTrue(place.pinned)
        assertFalse(place.viewOnly)
    }

    @Test
    fun placeTitles() {
        fun ref(
            name: String? = null,
            query: String? = null,
            point: GeoPoint? = null,
        ) = PlaceRef(uri = "geo:0,0?q=x", name = name, point = point, osm = null, source = PlaceSource.LinkText, query = query)

        assertEquals("Café", ref(name = "Café", point = GeoPoint(1.0, 2.0)).title)
        assertEquals("Bahnhofstrasse 1", ref(query = "Bahnhofstrasse 1").title)
        assertEquals("47.37687, -8.5", ref(point = GeoPoint(47.376871, -8.5)).title)
        assertEquals("geo:0,0?q=x", ref().title)
        assertEquals("0", formatCoordinate(-0.000001))
        assertEquals("-0.00001", formatCoordinate(-0.00001))
        assertEquals("180", formatCoordinate(180.0))
    }

    @Test
    fun routeLinksIgnoreViewportDestinationPointAndOpenOriginRoutes() =
        runTest(StandardTestDispatcher()) {
            val dirUrl = "https://www.google.com/maps/dir/Home/Kunsthaus/Bellevue/@47.373,8.545,14z"
            val links =
                FakeMapLinks {
                    OpenedLink(
                        sourceUri = "geo:47.37,8.54",
                        provider = LinkProvider.Google,
                        name = "Bellevue",
                        point = GeoPoint(47.373, 8.545),
                        pointIsView = true,
                        osm = null,
                        zoom = 14.0,
                        query = null,
                        fromPinakes = false,
                        origin = LinkStop(null, null, "Home"),
                        waypoints = listOf(LinkStop(null, null, "Kunsthaus")),
                        travelMode = TravelMode.Driving,
                    )
                }
            val places = linkedPlaces(links)
            places.open(dirUrl, emptyList())
            runCurrent()
            val route = places.state.value.route!!
            assertNull(route.destination.point, "viewport center must not become route destination")
            assertEquals("Bellevue", route.destination.name)

            val twoStopLinks =
                FakeMapLinks {
                    OpenedLink(
                        sourceUri = "geo:47.3702,8.5486",
                        provider = LinkProvider.Google,
                        name = "Kunsthaus",
                        point = GeoPoint(47.3702, 8.5486),
                        pointIsView = false,
                        osm = null,
                        zoom = null,
                        query = null,
                        fromPinakes = false,
                        origin = LinkStop(null, null, "Home"),
                        waypoints = emptyList(),
                        travelMode = TravelMode.Walking,
                    )
                }
            val twoStopPlaces = linkedPlaces(twoStopLinks)
            twoStopPlaces.open("https://www.google.com/maps/dir/Home/47.3702,8.5486", emptyList())
            runCurrent()
            assertEquals(
                LinkStop(null, null, "Home"),
                twoStopPlaces.state.value.route
                    ?.origin,
            )
        }

    @Test
    fun offlineModeSkipsPinakesReachabilityReport() =
        runTest(StandardTestDispatcher()) {
            val reported = mutableListOf<Boolean>()
            val links = FakeMapLinks { openedLink(source = it, shortLinkUnfollowed = true) }
            val places =
                LinkedPlaces(
                    links,
                    backgroundScope,
                    clock = TestClock(),
                    onPinakesReachable = { reported += it },
                )
            OfflineMode.set(true)
            try {
                places.open("https://maps.app.goo.gl/abc", listOf("https://pinakes.example"))
                runCurrent()
                assertTrue(reported.isEmpty())
            } finally {
                OfflineMode.set(false)
            }
        }

    @Test
    fun unfollowedShortLinkKeepsItsTextAndRetriesWhenOfflineModeTurnsOff() =
        runTest(StandardTestDispatcher()) {
            var offline = true
            val connected = true
            val resolvedPoint = GeoPoint(47.37786, 8.54032)
            val resolvedOsm = OsmId(OsmType.Node, 42)
            val links =
                FakeMapLinks { text ->
                    if (offline) {
                        openedLink(
                            source = "https://maps.app.goo.gl/abc",
                            name = "Café Aurora",
                            point = null,
                            provider = LinkProvider.Google,
                            shortLinkUnfollowed = true,
                        )
                    } else {
                        openedLink(
                            source = "https://maps.app.goo.gl/abc",
                            name = "Café Aurora",
                            point = resolvedPoint,
                            osm = resolvedOsm,
                            fromPinakes = true,
                            provider = LinkProvider.Google,
                            shortLinkUnfollowed = false,
                        )
                    }
                }
            links.fromText = {
                openedLink(
                    source = "https://maps.app.goo.gl/abc",
                    name = "Café Aurora",
                    point = null,
                    provider = LinkProvider.Google,
                )
            }
            val clock = TestClock()
            val reported = mutableListOf<Boolean>()
            val places =
                LinkedPlaces(
                    links = links,
                    scope = backgroundScope,
                    clock = clock,
                    offlineMode = { offline },
                    connected = { connected },
                    onPinakesReachable = { reported += it },
                )
            val rawText = "Café Aurora\nhttps://maps.app.goo.gl/abc"
            val generation = places.open(rawText, listOf("https://p1"))
            runCurrent()
            val initial = places.state.value
            assertFalse(initial.opening)
            assertTrue(initial.place!!.shortLinkUnfollowed)
            assertEquals("Café Aurora", initial.place?.name)
            assertNull(initial.place?.point)
            assertEquals(listOf(rawText to emptyList<String>()), links.asked)
            assertTrue(reported.isEmpty())

            // Turning Offline mode off re-asks with the full shared text while keeping the place open.
            offline = false
            clock.millis += 5_000
            links.gate = CompletableDeferred()
            places.retryUnfollowed(listOf("https://p2"))
            runCurrent()
            val whileRetrying = places.state.value
            assertFalse(whileRetrying.opening, "open sheet must stay visible while retrying")
            assertEquals("Café Aurora", whileRetrying.place?.name)
            assertTrue(whileRetrying.place!!.shortLinkUnfollowed)

            links.gate!!.complete(Unit)
            runCurrent()
            val after = places.state.value
            assertEquals(generation, after.generation)
            assertFalse(after.opening)
            assertFalse(after.place!!.shortLinkUnfollowed)
            assertEquals(resolvedPoint, after.place?.point)
            assertEquals(resolvedOsm, after.place?.osm)
            assertTrue(after.placedAt > initial.placedAt, "resolved point moves the map")
            assertEquals(listOf(rawText to emptyList<String>(), rawText to listOf("https://p2")), links.asked)
            assertEquals(listOf(true), reported)

            // Already resolved: another retry asks nothing.
            places.retryUnfollowed(listOf("https://p2"))
            runCurrent()
            assertEquals(2, links.asked.size)
        }

    @Test
    fun unfollowedShortLinkWaitsForNetworkReturnAndStopsOnceClosedOrReplaced() =
        runTest(StandardTestDispatcher()) {
            var connected = false
            val links =
                FakeMapLinks {
                    if (!connected) {
                        openedLink(
                            source = "https://maps.app.goo.gl/abc",
                            name = null,
                            point = null,
                            provider = LinkProvider.Google,
                            shortLinkUnfollowed = true,
                        )
                    } else {
                        openedLink(
                            source = "https://maps.app.goo.gl/abc",
                            name = "Kunsthaus",
                            point = GeoPoint(47.3702, 8.5486),
                            provider = LinkProvider.Google,
                            shortLinkUnfollowed = false,
                        )
                    }
                }
            links.fromText = {
                openedLink(source = "https://maps.app.goo.gl/abc", name = null, point = null, provider = LinkProvider.Google)
            }

            // While disconnected, retryUnfollowed is a no-op; once network returns it resolves.
            val places = LinkedPlaces(links, backgroundScope, clock = TestClock(), connected = { connected })
            places.open("https://maps.app.goo.gl/abc", listOf("https://p1"))
            runCurrent()
            assertTrue(
                places.state.value.place!!
                    .shortLinkUnfollowed,
            )
            places.retryUnfollowed()
            runCurrent()
            assertEquals(1, links.asked.size, "must not ask while still disconnected")
            connected = true
            places.retryUnfollowed()
            runCurrent()
            assertEquals(2, links.asked.size)
            assertFalse(
                places.state.value.place!!
                    .shortLinkUnfollowed,
            )
            assertEquals(
                "Kunsthaus",
                places.state.value.place
                    ?.name,
            )

            // Closing the sheet prevents any later retry.
            connected = false
            places.open("https://maps.app.goo.gl/abc", listOf("https://p1"))
            runCurrent()
            assertTrue(
                places.state.value.place!!
                    .shortLinkUnfollowed,
            )
            places.close()
            connected = true
            places.retryUnfollowed()
            runCurrent()
            assertEquals(3, links.asked.size, "closed sheet must never retry")
            assertNull(places.state.value.place)

            // Showing another place prevents any later retry, and closing mid-retry drops late results.
            connected = false
            places.open("https://maps.app.goo.gl/abc", listOf("https://p1"))
            runCurrent()
            places.show(PlaceRef("geo:1,1", "Pin", GeoPoint(1.0, 1.0), null, PlaceSource.Coordinates))
            connected = true
            places.retryUnfollowed()
            runCurrent()
            assertEquals(4, links.asked.size, "replaced sheet must never retry")

            connected = false
            places.open("https://maps.app.goo.gl/abc", listOf("https://p1"))
            runCurrent()
            connected = true
            links.gate = CompletableDeferred()
            places.retryUnfollowed()
            runCurrent()
            places.close()
            links.gate!!.complete(Unit)
            runCurrent()
            assertNull(places.state.value.place, "in-flight retry result after close must be dropped")
        }

    @Test
    fun turningOfflineModeOffWithoutNetworkKeepsPendingShortLinkUntilNetworkReturns() =
        runTest(StandardTestDispatcher()) {
            var offline = true
            var connected = false
            val links =
                FakeMapLinks {
                    if (offline || !connected) {
                        openedLink(
                            source = "https://maps.app.goo.gl/xyz",
                            name = null,
                            point = null,
                            provider = LinkProvider.Google,
                            shortLinkUnfollowed = true,
                        )
                    } else {
                        openedLink(
                            source = "https://maps.app.goo.gl/xyz",
                            name = "Bellevue",
                            point = GeoPoint(47.3671, 8.5451),
                            provider = LinkProvider.Google,
                            shortLinkUnfollowed = false,
                        )
                    }
                }
            links.fromText = {
                openedLink(source = "https://maps.app.goo.gl/xyz", name = null, point = null, provider = LinkProvider.Google)
            }
            val places =
                LinkedPlaces(
                    links = links,
                    scope = backgroundScope,
                    clock = TestClock(),
                    offlineMode = { offline },
                    connected = { connected },
                )
            places.open("https://maps.app.goo.gl/xyz", listOf("https://p1"))
            runCurrent()
            assertEquals(1, links.asked.size)

            offline = false
            places.retryUnfollowed()
            runCurrent()
            assertEquals(1, links.asked.size, "must wait for network when offline mode turns off while disconnected")

            connected = true
            places.retryUnfollowed()
            runCurrent()
            assertEquals(2, links.asked.size)
            assertFalse(
                places.state.value.place!!
                    .shortLinkUnfollowed,
            )
            assertEquals(
                "Bellevue",
                places.state.value.place
                    ?.name,
            )
        }

    @Test
    fun retriedShortLinkResolvingToRoutePublishesRouteAndAdvancesPlacedAt() =
        runTest(StandardTestDispatcher()) {
            var offline = true
            val links =
                FakeMapLinks {
                    if (offline) {
                        openedLink(
                            source = "https://maps.app.goo.gl/dir",
                            name = null,
                            point = null,
                            provider = LinkProvider.Google,
                            shortLinkUnfollowed = true,
                        )
                    } else {
                        OpenedLink(
                            sourceUri = "geo:47.3702,8.5486",
                            provider = LinkProvider.Google,
                            name = "Kunsthaus",
                            point = GeoPoint(47.3702, 8.5486),
                            pointIsView = false,
                            osm = null,
                            zoom = null,
                            query = null,
                            fromPinakes = false,
                            shortLinkUnfollowed = false,
                            origin = LinkStop(GeoPoint(47.3779, 8.5403), "Zürich HB", null),
                            waypoints = emptyList(),
                            travelMode = TravelMode.Driving,
                        )
                    }
                }
            links.fromText = {
                openedLink(source = "https://maps.app.goo.gl/dir", name = null, point = null, provider = LinkProvider.Google)
            }
            val places =
                LinkedPlaces(
                    links = links,
                    scope = backgroundScope,
                    clock = TestClock(),
                    offlineMode = { offline },
                )
            places.open("https://maps.app.goo.gl/dir", emptyList())
            runCurrent()
            val before = places.state.value
            assertTrue(before.place!!.shortLinkUnfollowed)
            assertNull(before.route)

            offline = false
            places.retryUnfollowed()
            runCurrent()
            val after = places.state.value
            assertNotNull(after.route)
            assertEquals("Kunsthaus", after.route?.destination?.name)
            assertTrue(after.placedAt > before.placedAt)
            assertFalse(after.place!!.shortLinkUnfollowed)
        }

    @Test
    fun nonLinkSharedTextKeepsPendingRetryAndResumesInterruptedOrMissedRetry() =
        runTest(StandardTestDispatcher()) {
            // Part A: sharing plain text while a retry is already in flight keeps the card, emits
            // the non-link message, and restarts the interrupted retry once the non-link open finishes.
            var offline = true
            val links =
                FakeMapLinks { text ->
                    when {
                        text == "hello" -> {
                            null
                        }

                        offline -> {
                            openedLink(
                                source = "https://maps.app.goo.gl/abc",
                                name = "Café Aurora",
                                point = null,
                                provider = LinkProvider.Google,
                                shortLinkUnfollowed = true,
                            )
                        }

                        else -> {
                            openedLink(
                                source = "https://maps.app.goo.gl/abc",
                                name = "Café Aurora",
                                point = GeoPoint(47.37786, 8.54032),
                                provider = LinkProvider.Google,
                                shortLinkUnfollowed = false,
                            )
                        }
                    }
                }
            links.fromText = { text ->
                if (text == "hello") {
                    null
                } else {
                    openedLink(source = text, name = "Café Aurora", point = null, provider = LinkProvider.Google)
                }
            }
            val holdableIo =
                object : CoroutineDispatcher() {
                    private val queue = ArrayDeque<Runnable>()

                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        queue += block
                    }

                    fun runAll() {
                        while (queue.isNotEmpty()) queue.removeFirst().run()
                    }
                }
            val places =
                LinkedPlaces(
                    links = links,
                    scope = backgroundScope,
                    clock = TestClock(),
                    offlineMode = { offline },
                    io = holdableIo,
                )

            places.open("Café Aurora\nhttps://maps.app.goo.gl/abc", listOf("https://p1"))
            runCurrent()
            holdableIo.runAll()
            runCurrent()
            assertTrue(
                places.state.value.place!!
                    .shortLinkUnfollowed,
            )

            // Start an active retry, then interrupt it with plain text "hello".
            offline = false
            val gate = CompletableDeferred<Unit>()
            links.gate = gate
            places.retryUnfollowed(listOf("https://p2"))
            runCurrent()
            assertEquals(2, links.asked.size)

            links.gate = null
            places.open("hello", listOf("https://p2"))
            runCurrent()
            // Wait for the offloaded non-link read to complete.
            holdableIo.runAll()
            runCurrent()
            gate.complete(Unit)
            runCurrent()

            assertEquals(LinkedPlaces.NOT_A_MAP_LINK, places.messages.first())
            assertFalse(
                places.state.value.place!!
                    .shortLinkUnfollowed,
            )
            assertEquals(
                GeoPoint(47.37786, 8.54032),
                places.state.value.place
                    ?.point,
            )
            assertEquals(3, links.asked.size)
            assertEquals(listOf("https://p2"), links.asked.last().second)

            // Part B: network/connection signal arrives while links.read("not a link") is suspended on io.
            offline = true
            places.close()
            places.open("Café Aurora\nhttps://maps.app.goo.gl/abc", listOf("https://p1"))
            runCurrent()
            holdableIo.runAll()
            runCurrent()
            assertTrue(
                places.state.value.place!!
                    .shortLinkUnfollowed,
            )

            places.open("hello", listOf("https://p3"))
            runCurrent()
            // Hold links.read("hello") on holdableIo while retryUnfollowed arrives.
            offline = false
            places.retryUnfollowed(listOf("https://p3"))
            runCurrent()
            assertEquals(4, links.asked.size, "missed retry must wait until non-link read finishes")

            holdableIo.runAll()
            runCurrent()
            assertEquals(LinkedPlaces.NOT_A_MAP_LINK, places.messages.first())
            assertEquals(5, links.asked.size)
            assertEquals(listOf("https://p3"), links.asked.last().second)
            assertFalse(
                places.state.value.place!!
                    .shortLinkUnfollowed,
            )
            assertEquals(
                GeoPoint(47.37786, 8.54032),
                places.state.value.place
                    ?.point,
            )
        }

    @Test
    fun overlappingRetriesRunFollowUpOnlyWhenInFlightAttemptStillLeftShortLinkUnfollowed() =
        runTest(StandardTestDispatcher()) {
            // Case 1: onAvailable fails while VALIDATED arrives mid-flight -> queued retry runs once.
            var failFirstRetry = true
            val links =
                FakeMapLinks {
                    if (failFirstRetry) {
                        openedLink(
                            source = "https://maps.app.goo.gl/abc",
                            name = "Café Aurora",
                            point = null,
                            provider = LinkProvider.Google,
                            shortLinkUnfollowed = true,
                        )
                    } else {
                        openedLink(
                            source = "https://maps.app.goo.gl/abc",
                            name = "Café Aurora",
                            point = GeoPoint(47.37786, 8.54032),
                            provider = LinkProvider.Google,
                            shortLinkUnfollowed = false,
                        )
                    }
                }
            links.fromText = {
                openedLink(source = "https://maps.app.goo.gl/abc", name = "Café Aurora", point = null, provider = LinkProvider.Google)
            }
            var offline = true
            val places = LinkedPlaces(links, backgroundScope, clock = TestClock(), offlineMode = { offline })
            places.open("Café Aurora\nhttps://maps.app.goo.gl/abc", listOf("https://p1"))
            runCurrent()

            offline = false
            val gate1 = CompletableDeferred<Unit>()
            links.gate = gate1
            places.retryUnfollowed(listOf("https://p1"))
            runCurrent()
            // VALIDATED arrives before onAvailable completes.
            places.retryUnfollowed(listOf("https://p2"))
            runCurrent()
            assertEquals(2, links.asked.size)

            // Hold the queued retry so the first retry can still observe failFirstRetry == true.
            val gate2 = CompletableDeferred<Unit>()
            links.gate = gate2
            gate1.complete(Unit)
            runCurrent()
            // Now first retry failed (unfollowed=true), and queued retry started and hit gate2!
            assertEquals(3, links.asked.size)
            assertEquals(listOf("https://p2"), links.asked.last().second)
            assertTrue(
                places.state.value.place!!
                    .shortLinkUnfollowed,
            )

            failFirstRetry = false
            links.gate = null
            gate2.complete(Unit)
            runCurrent()
            assertFalse(
                places.state.value.place!!
                    .shortLinkUnfollowed,
            )
            assertEquals(
                GeoPoint(47.37786, 8.54032),
                places.state.value.place
                    ?.point,
            )
            assertEquals(3, links.asked.size)

            // Case 2: onAvailable already succeeds -> queued VALIDATED does not make a duplicate ask.
            offline = true
            failFirstRetry = true
            places.open("https://maps.app.goo.gl/def", listOf("https://p1"))
            runCurrent()
            offline = false
            failFirstRetry = false
            val gate3 = CompletableDeferred<Unit>()
            links.gate = gate3
            places.retryUnfollowed(listOf("https://p1"))
            runCurrent()
            places.retryUnfollowed(listOf("https://p2"))
            runCurrent()
            links.gate = null
            gate3.complete(Unit)
            runCurrent()
            assertFalse(
                places.state.value.place!!
                    .shortLinkUnfollowed,
            )
            assertEquals(5, links.asked.size, "resolved first attempt must drop redundant queued retry")
        }

    @Test
    fun failedRetryAndExceptionDuringRetryPreserveUnfollowedShortLinkUntilLaterSuccess() =
        runTest(StandardTestDispatcher()) {
            var resolved = false
            val links =
                FakeMapLinks {
                    if (!resolved) {
                        openedLink(
                            source = "https://maps.app.goo.gl/abc",
                            name = "Café Aurora",
                            point = null,
                            provider = LinkProvider.Google,
                            shortLinkUnfollowed = true,
                        )
                    } else {
                        openedLink(
                            source = "https://maps.app.goo.gl/abc",
                            name = "Café Aurora",
                            point = GeoPoint(47.37786, 8.54032),
                            provider = LinkProvider.Google,
                            shortLinkUnfollowed = false,
                        )
                    }
                }
            links.fromText = {
                openedLink(source = "https://maps.app.goo.gl/abc", name = "Café Aurora", point = null, provider = LinkProvider.Google)
            }
            val clock = TestClock()
            val places = LinkedPlaces(links, backgroundScope, clock = clock, offlineMode = { false })
            places.open("Café Aurora\nhttps://maps.app.goo.gl/abc", listOf("https://p1"))
            runCurrent()
            val initial = places.state.value
            assertTrue(initial.place!!.shortLinkUnfollowed)
            assertEquals("Café Aurora", initial.place?.name)

            // Retry 1 returns still-unfollowed: placedAt stays put so the map does not jump.
            clock.millis += 2_000
            places.retryUnfollowed()
            runCurrent()
            assertTrue(
                places.state.value.place!!
                    .shortLinkUnfollowed,
            )
            assertEquals(initial.placedAt, places.state.value.placedAt)

            // Retry 2 throws an exception: still keeps shortLinkUnfollowed and armed pending retry.
            clock.millis += 2_000
            links.coreFails = true
            places.retryUnfollowed()
            runCurrent()
            assertTrue(
                places.state.value.place!!
                    .shortLinkUnfollowed,
            )
            assertEquals(
                "Café Aurora",
                places.state.value.place
                    ?.name,
            )
            assertEquals(initial.placedAt, places.state.value.placedAt)

            // Retry 3 succeeds once the core/network recovers.
            clock.millis += 2_000
            links.coreFails = false
            resolved = true
            places.retryUnfollowed()
            runCurrent()
            assertFalse(
                places.state.value.place!!
                    .shortLinkUnfollowed,
            )
            assertEquals(
                GeoPoint(47.37786, 8.54032),
                places.state.value.place
                    ?.point,
            )
            assertTrue(places.state.value.placedAt > initial.placedAt)
        }

    @Test
    fun retriedShortLinkResolvingToViewOnlyLinkClearsUnfollowedAndMovesMap() =
        runTest(StandardTestDispatcher()) {
            var offline = true
            val links =
                FakeMapLinks {
                    if (offline) {
                        openedLink(
                            source = "https://maps.app.goo.gl/view",
                            name = null,
                            point = null,
                            provider = LinkProvider.Google,
                            shortLinkUnfollowed = true,
                        )
                    } else {
                        openedLink(
                            source = "https://maps.app.goo.gl/view",
                            name = "Zürich",
                            point = GeoPoint(47.37, 8.54),
                            pointIsView = true,
                            provider = LinkProvider.Google,
                            shortLinkUnfollowed = false,
                        )
                    }
                }
            links.fromText = {
                openedLink(source = "https://maps.app.goo.gl/view", name = null, point = null, provider = LinkProvider.Google)
            }
            val places = LinkedPlaces(links, backgroundScope, clock = TestClock(), offlineMode = { offline })
            places.open("https://maps.app.goo.gl/view", emptyList())
            runCurrent()
            val before = places.state.value
            assertTrue(before.place!!.shortLinkUnfollowed)

            offline = false
            places.retryUnfollowed()
            runCurrent()
            val after = places.state.value
            assertFalse(after.place!!.shortLinkUnfollowed)
            assertTrue(after.place!!.pointIsView)
            assertEquals("Zürich", after.place?.name)
            assertEquals(GeoPoint(47.37, 8.54), after.place?.point)
            assertTrue(after.placedAt > before.placedAt)
        }

    @Test
    fun openingAnotherValidLinkReplacesActiveRetryAndIgnoresStaleCompletion() =
        runTest(StandardTestDispatcher()) {
            var offline = true
            val links =
                FakeMapLinks { text ->
                    when {
                        text.contains("bern") -> {
                            openedLink(
                                source = text,
                                name = "Bern",
                                point = GeoPoint(46.948, 7.447),
                                provider = LinkProvider.Google,
                            )
                        }

                        offline -> {
                            openedLink(
                                source = text,
                                name = "Old short",
                                point = null,
                                provider = LinkProvider.Google,
                                shortLinkUnfollowed = true,
                            )
                        }

                        else -> {
                            openedLink(
                                source = text,
                                name = "Old short resolved",
                                point = GeoPoint(47.37, 8.54),
                                provider = LinkProvider.Google,
                                shortLinkUnfollowed = false,
                            )
                        }
                    }
                }
            links.fromText = { text ->
                if (text.contains("bern")) {
                    openedLink(source = text, name = "Bern", point = GeoPoint(46.948, 7.447), provider = LinkProvider.Google)
                } else {
                    openedLink(source = text, name = "Old short", point = null, provider = LinkProvider.Google)
                }
            }
            val places = LinkedPlaces(links, backgroundScope, clock = TestClock(), offlineMode = { offline })
            places.open("https://maps.app.goo.gl/old", emptyList())
            runCurrent()

            offline = false
            val gate = CompletableDeferred<Unit>()
            links.gate = gate
            places.retryUnfollowed()
            runCurrent()

            links.gate = null
            places.open("https://maps.google.com/?q=bern", emptyList())
            runCurrent()
            gate.complete(Unit)
            runCurrent()

            assertEquals(
                "Bern",
                places.state.value.place
                    ?.name,
            )
            assertFalse(
                places.state.value.place!!
                    .shortLinkUnfollowed,
            )
            places.retryUnfollowed()
            runCurrent()
            assertEquals(
                "Bern",
                places.state.value.place
                    ?.name,
            )
        }

    /** A short link whose redirect is followed from the [resolvesAt]th request on; its text names no place. */
    private fun shortLink(resolvesAt: Int): FakeMapLinks {
        val links = FakeMapLinks()
        links.opened = {
            if (links.asked.size >= resolvesAt) {
                openedLink(source = SHORT_LINK, name = "東京タワー", point = TOKYO_TOWER, provider = LinkProvider.Google)
            } else {
                openedLink(source = SHORT_LINK, name = null, point = null, provider = LinkProvider.Google, shortLinkUnfollowed = true)
            }
        }
        links.fromText = { openedLink(source = SHORT_LINK, name = null, point = null, provider = LinkProvider.Google) }
        return links
    }

    @Test
    fun aConnectionThatComesWhileTheLinkIsStillOpeningAsksOnceMore() =
        runTest(StandardTestDispatcher()) {
            val links = shortLink(resolvesAt = 2)
            val places = LinkedPlaces(links, backgroundScope, clock = TestClock())
            val slow = CompletableDeferred<Unit>()
            links.gate = slow
            places.open(SHORT_LINK, listOf("https://p1"))
            runCurrent()
            places.retryUnfollowed(listOf("https://p2"))
            runCurrent()
            assertEquals(1, links.asked.size, "nothing is asked twice at the same time")
            links.gate = null
            slow.complete(Unit)
            runCurrent()
            assertEquals(listOf(SHORT_LINK to listOf("https://p2")), links.asked.drop(1), "asked once more, with the signal's servers")
            val place = places.state.value.place!!
            assertFalse(place.shortLinkUnfollowed)
            assertEquals("東京タワー", place.name)
            assertEquals(TOKYO_TOWER, place.point)
        }

    @Test
    fun twoSignalsWhileTheLinkIsStillOpeningAskOnceMoreNotTwice() =
        runTest(StandardTestDispatcher()) {
            val links = shortLink(resolvesAt = Int.MAX_VALUE)
            val places = LinkedPlaces(links, backgroundScope, clock = TestClock())
            val slow = CompletableDeferred<Unit>()
            links.gate = slow
            places.open(SHORT_LINK, listOf("https://p1"))
            runCurrent()
            // onAvailable, then VALIDATED, while the first request still runs.
            places.retryUnfollowed()
            places.retryUnfollowed()
            links.gate = null
            slow.complete(Unit)
            runCurrent()
            assertEquals(2, links.asked.size, "one more request, not one per signal")
            assertTrue(
                places.state.value.place!!
                    .shortLinkUnfollowed,
                "still unfollowed: it waits for the next signal",
            )
        }

    @Test
    fun signalsWhileARetryRunsAskExactlyOnceMore() =
        runTest(StandardTestDispatcher()) {
            val links = shortLink(resolvesAt = Int.MAX_VALUE)
            val places = LinkedPlaces(links, backgroundScope, clock = TestClock())
            places.open(SHORT_LINK, listOf("https://p1"))
            runCurrent()
            val retry = CompletableDeferred<Unit>()
            links.gate = retry
            places.retryUnfollowed()
            runCurrent()
            assertEquals(2, links.asked.size)
            places.retryUnfollowed()
            places.retryUnfollowed()
            runCurrent()
            links.gate = null
            retry.complete(Unit)
            runCurrent()
            assertEquals(3, links.asked.size, "the retry ended unfollowed: one more, then it waits")
            assertTrue(
                places.state.value.place!!
                    .shortLinkUnfollowed,
            )
        }

    @Test
    fun offlineModeOrNoConnectionWhenTheRequestWouldStartAsksNothing() =
        runTest(StandardTestDispatcher()) {
            var offline = false
            var connected = true
            val links = shortLink(resolvesAt = Int.MAX_VALUE)
            val places =
                LinkedPlaces(links, backgroundScope, clock = TestClock(), offlineMode = { offline }, connected = { connected })

            fun signalWhileOpening(change: () -> Unit) {
                val slow = CompletableDeferred<Unit>()
                links.gate = slow
                places.open(SHORT_LINK, listOf("https://p1"))
                testScheduler.runCurrent()
                places.retryUnfollowed()
                // The signal came while the phone was online; then the state changed before the request.
                change()
                links.gate = null
                slow.complete(Unit)
                testScheduler.runCurrent()
            }
            signalWhileOpening { connected = false }
            assertEquals(1, links.asked.size, "no connection at the time of the request")

            connected = true
            signalWhileOpening { offline = true }
            assertEquals(2, links.asked.size, "Offline mode on at the time of the request")

            offline = false
            places.retryUnfollowed()
            runCurrent()
            assertEquals(3, links.asked.size, "the next signal asks")
        }

    @Test
    fun aClosedOrReplacedSheetIsNeverAskedAgain() =
        runTest(StandardTestDispatcher()) {
            val links = shortLink(resolvesAt = 2)
            val places = LinkedPlaces(links, backgroundScope, clock = TestClock())
            val slow = CompletableDeferred<Unit>()
            links.gate = slow
            places.open(SHORT_LINK, listOf("https://p1"))
            runCurrent()
            places.retryUnfollowed()
            places.close()
            links.gate = null
            slow.complete(Unit)
            runCurrent()
            assertEquals(1, links.asked.size, "a closed sheet asks nothing")
            assertNull(places.state.value.place)

            val other = "geo:-33.8568,151.2153?q=Sydney%20Opera%20House"
            val opera = GeoPoint(-33.8568, 151.2153)
            links.opened = { text ->
                if (text == other) {
                    openedLink(source = other, name = "Sydney Opera House", point = opera)
                } else {
                    openedLink(source = SHORT_LINK, name = null, point = null, provider = LinkProvider.Google, shortLinkUnfollowed = true)
                }
            }
            links.fromText = { text -> links.opened(text)?.copy(shortLinkUnfollowed = false) }
            val slowAgain = CompletableDeferred<Unit>()
            links.gate = slowAgain
            places.open(SHORT_LINK, listOf("https://p1"))
            runCurrent()
            places.retryUnfollowed()
            links.gate = null
            places.open(other, listOf("https://p1"))
            slowAgain.complete(Unit)
            runCurrent()
            places.retryUnfollowed()
            runCurrent()
            assertEquals(listOf(SHORT_LINK, other), links.asked.drop(1).map { it.first }, "the replaced short link is not asked again")
            assertEquals(
                "Sydney Opera House",
                places.state.value.place
                    ?.name,
            )
            assertEquals(
                opera,
                places.state.value.place
                    ?.point,
            )
        }

    private companion object {
        const val SHORT_LINK = "https://maps.app.goo.gl/tokyo"
        val TOKYO_TOWER = GeoPoint(35.6586, 139.7454)
    }
}
