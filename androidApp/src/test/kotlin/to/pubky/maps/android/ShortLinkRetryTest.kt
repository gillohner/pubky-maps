package to.pubky.maps.android

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.Service
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkFormat
import to.pubky.maps.links.LinkProvider
import to.pubky.maps.links.LinkTarget
import to.pubky.maps.links.LinkedPlaces
import to.pubky.maps.links.MapLinks
import to.pubky.maps.links.OpenedLink
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.links.TravelMode
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.KeptPlaceDetails
import to.pubky.maps.place.MapPlacesPage
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceData
import to.pubky.maps.place.PlaceHeader
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageController
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.ResourceView
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.ui.PubkyMapsTheme

/** Process-level Offline mode retry wiring and Compose sheet updates for unresolved short map links. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w412dp-h915dp-notnight-mdpi")
class ShortLinkRetryTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Application = RuntimeEnvironment.getApplication()
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)!!

    @Suppress("DEPRECATION")
    private val wifi = ShadowNetwork.newInstance(ConnectivityManager.TYPE_WIFI)

    @After
    fun resetOfflineMode() {
        OfflineMode.set(false)
    }

    private fun capabilities(internet: Boolean = true): NetworkCapabilities =
        ShadowNetworkCapabilities.newInstance().also { caps ->
            if (internet) shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }

    @Suppress("DEPRECATION")
    private fun setActiveNetwork(
        network: Network?,
        internet: Boolean = true,
    ) {
        val shadow = shadowOf(connectivity)
        shadow.clearAllNetworks()
        if (network == null) return
        val info = ShadowNetworkInfo.newInstance(NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, true)
        shadow.setDefaultNetworkActive(true)
        shadow.addNetwork(network, info)
        shadow.setActiveNetworkInfo(info)
        shadow.setNetworkCapabilities(network, capabilities(internet = internet))
    }

    private class RecordingMapLinks(
        private val onOpen: (String) -> OpenedLink,
    ) : MapLinks {
        val asked = mutableListOf<Pair<String, List<String>>>()

        override fun read(text: String) =
            OpenedLink(
                sourceUri = "https://maps.app.goo.gl/abc",
                provider = LinkProvider.Google,
                name = "Café Aurora",
                point = null,
                pointIsView = false,
                osm = null,
                zoom = null,
                query = null,
                fromPinakes = false,
            )

        override suspend fun open(
            text: String,
            pinakesServers: List<String>,
        ): OpenedLink {
            asked += text to pinakesServers
            return onOpen(text)
        }

        override fun placeLink(
            format: LinkFormat,
            place: LinkTarget,
        ): String? = null

        override fun directionsLink(
            format: LinkFormat,
            place: LinkTarget,
            mode: TravelMode,
        ): String? = null
    }

    @Test
    fun hasInternetCapabilityMatchesConnectivityState() {
        assertTrue(hasInternetCapability(null))
        setActiveNetwork(null)
        assertFalse(hasInternetCapability(connectivity))
        setActiveNetwork(wifi, internet = false)
        assertFalse(hasInternetCapability(connectivity))
        setActiveNetwork(wifi, internet = true)
        assertTrue(hasInternetCapability(connectivity))
    }

    @Test
    fun collectSettingsForProcessRetriesShortLinkOnlyWhenOfflineModeTurnsOff() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            var offline = true
            val links =
                RecordingMapLinks {
                    if (offline) {
                        OpenedLink(
                            sourceUri = "https://maps.app.goo.gl/abc",
                            provider = LinkProvider.Google,
                            name = "Café Aurora",
                            point = null,
                            pointIsView = false,
                            osm = null,
                            zoom = null,
                            query = null,
                            fromPinakes = false,
                            shortLinkUnfollowed = true,
                        )
                    } else {
                        OpenedLink(
                            sourceUri = "https://maps.app.goo.gl/abc",
                            provider = LinkProvider.Google,
                            name = "Café Aurora",
                            point = GeoPoint(47.37786, 8.54032),
                            pointIsView = false,
                            osm = OsmId(OsmType.Node, 42),
                            zoom = null,
                            query = null,
                            fromPinakes = false,
                            shortLinkUnfollowed = false,
                        )
                    }
                }
            val places =
                LinkedPlaces(
                    links = links,
                    scope = backgroundScope,
                    offlineMode = { offline },
                )
            val stored = MutableStateFlow(AppSettings(offlineMode = true))
            val collector =
                backgroundScope.launch(dispatcher) {
                    collectSettingsForProcess(stored, places) { on ->
                        offline = on
                        OfflineMode.set(on)
                    }
                }
            runCurrent()
            assertTrue(OfflineMode.on)

            places.open("Café Aurora\nhttps://maps.app.goo.gl/abc", listOf("https://p1"))
            runCurrent()
            val initialPlace = places.state.value.place
            assertNotNull(initialPlace)
            assertTrue(initialPlace!!.shortLinkUnfollowed)
            assertEquals(1, links.asked.size)

            val customPinakes = listOf("https://pinakes.custom.test")
            stored.value =
                AppSettings(
                    offlineMode = false,
                    serverOverrides = mapOf(Service.Pinakes to listOf(ServerEntry("Custom", customPinakes.single()))),
                )
            runCurrent()
            assertFalse(OfflineMode.on)
            val retriedPlace = places.state.value.place
            assertNotNull(retriedPlace)
            assertFalse(retriedPlace!!.shortLinkUnfollowed)
            assertEquals(GeoPoint(47.37786, 8.54032), retriedPlace.point)
            assertEquals(customPinakes, links.asked.last().second)

            // Toggling back and forth without an open unfollowed link asks nothing.
            stored.value = stored.value.copy(offlineMode = true)
            runCurrent()
            stored.value = stored.value.copy(offlineMode = false)
            runCurrent()
            assertEquals(2, links.asked.size)
            collector.cancel()
        }

    @Test
    fun placeSheetUpdatesFromShortLinksNeedAConnectionToResolvedPlaceOnRetry() {
        var offline = true
        val links =
            RecordingMapLinks {
                if (offline) {
                    OpenedLink(
                        sourceUri = "https://maps.app.goo.gl/AbCdEf123",
                        provider = LinkProvider.Google,
                        name = "Conditorei schober",
                        point = null,
                        pointIsView = false,
                        osm = null,
                        zoom = null,
                        query = null,
                        fromPinakes = false,
                        shortLinkUnfollowed = true,
                    )
                } else {
                    OpenedLink(
                        sourceUri = "https://maps.app.goo.gl/AbCdEf123",
                        provider = LinkProvider.Google,
                        name = "Conditorei schober",
                        point = GeoPoint(47.3722, 8.5446),
                        pointIsView = false,
                        osm = OsmId(OsmType.Node, 270803095),
                        zoom = null,
                        query = null,
                        fromPinakes = false,
                        shortLinkUnfollowed = false,
                    )
                }
            }
        val data =
            object : PlaceData {
                override suspend fun cards(uris: List<String>) = SourceAnswer.Answered(emptyList<PlaceCardInfo>(), "p")

                override suspend fun card(uris: List<String>) =
                    if (offline) {
                        SourceAnswer.Unreachable
                    } else {
                        SourceAnswer.Answered(
                            PlaceCardInfo(
                                id = "card-schober",
                                uri = "https://www.openstreetmap.org/node/270803095",
                                name = "Conditorei schober",
                                type = "CafeOrTeaShop",
                                category = "cafe",
                                address = "Napfgasse 4, 8001 Zürich",
                                lat = 47.3722,
                                lon = 8.5446,
                                description = null,
                                image = null,
                                credits = emptyList(),
                                attribution = null,
                                alsoOn = emptyList(),
                                refs = emptyList(),
                                collections = 0,
                                facts = emptyMap(),
                            ),
                            "p",
                        )
                    }

                override suspend fun resolve(uri: String) = SourceAnswer.Answered(null as PlaceCardInfo?, "p")

                override suspend fun placesIn(
                    bbox: GeoBox,
                    cursor: String?,
                ) = SourceAnswer.Answered(MapPlacesPage(emptyList(), cursor = null), "p")

                override suspend fun views(
                    uris: List<String>,
                    viewer: String?,
                ) = SourceAnswer.Answered(emptyList<ResourceView>(), "n")

                override suspend fun posts(
                    resourceId: String,
                    embeds: Boolean,
                    skip: Int,
                    limit: Int,
                ) = SourceAnswer.Answered(emptyList<PlacePost>(), "n")

                override suspend fun people(
                    ids: List<String>,
                    viewer: String?,
                ) = SourceAnswer.Answered(emptyList<PlacePerson>(), "n")
            }
        val kept =
            KeptPlaceDetails { osm ->
                if (osm == OsmId(OsmType.Node, 270803095)) {
                    KeptDetails(mapOf("phone" to "+41 44 251 51 50"), fetchedAt = 1_000L)
                } else {
                    null
                }
            }
        lateinit var linkedPlaces: LinkedPlaces
        val actions =
            PlacePageActions(onClose = {}, onShare = null, openIn = emptyList(), onOpenIn = {}, onOpenLink = {}, onLoadMorePosts = {})
        val contextModel =
            PlacePageContext(
                now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
                nowMillis = 1_795_608_000_000,
                timeZone = TimeZone.UTC,
                language = "en",
                distance = null,
                provider = LinkProvider.Google,
            )

        compose.setContent {
            val scope = rememberCoroutineScope()
            linkedPlaces =
                remember {
                    LinkedPlaces(links, scope, offlineMode = { offline })
                }
            val pages =
                remember {
                    PlacePageController(data, cache = null, scope = scope, details = kept)
                }
            val linked by linkedPlaces.state.collectAsState()
            val page by pages.state.collectAsState()
            LaunchedEffect(linked.place) {
                val p = linked.place
                if (p != null) pages.open(p) else pages.close()
            }
            PubkyMapsTheme {
                page?.let { current ->
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        PlaceHeader(current, contextModel, actions)
                        PlaceSections(current, contextModel, actions)
                    }
                }
            }
        }

        compose.runOnUiThread {
            linkedPlaces.open("Conditorei schober\nhttps://maps.app.goo.gl/AbCdEf123", listOf("https://p1"))
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Short links need a connection").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Conditorei schober").assertExists()

        compose.runOnUiThread {
            offline = false
            linkedPlaces.retryUnfollowed()
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Napfgasse 4, 8001 Zürich", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onAllNodesWithText("Short links need a connection").assertCountEquals(0)
        compose.onNodeWithText("+41 44 251 51 50", substring = true).assertExists()
    }
}
