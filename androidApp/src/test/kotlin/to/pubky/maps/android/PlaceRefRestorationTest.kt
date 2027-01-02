package to.pubky.maps.android

import android.os.Bundle
import android.os.Parcel
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.core.os.BundleCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapPlacesLayer
import to.pubky.maps.map.ShownPlace
import to.pubky.maps.map.rememberPlacePage
import to.pubky.maps.place.CardEvent
import to.pubky.maps.place.EventOrganizer
import to.pubky.maps.place.EventStatus
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.MapPlacesPage
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceData
import to.pubky.maps.place.PlacePageController
import to.pubky.maps.place.PlacePart
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceRefSaver
import to.pubky.maps.place.PlaceServices
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.ResourceView
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop
import kotlin.time.Instant

/**
 * [PlaceRefSaver] survives Compose `StateRestorationTester` recreation, real Android `Bundle`
 * marshalling, and `PlacePageController.open` across rotation and process death.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
class PlaceRefRestorationTest {
    @get:Rule
    val compose = createComposeRule()

    private val scopes = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        scopes.clear()
    }

    private fun testScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scopes += it }

    private val emptyPlaceData =
        object : PlaceData {
            override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> = SourceAnswer.Unreachable

            override suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>> = SourceAnswer.Unreachable

            override suspend fun resolve(uri: String): SourceAnswer<PlaceCardInfo?> = SourceAnswer.Unreachable

            override suspend fun placesIn(
                bbox: GeoBox,
                cursor: String?,
            ): SourceAnswer<MapPlacesPage> = SourceAnswer.Unreachable

            override suspend fun views(
                uris: List<String>,
                viewer: String?,
            ): SourceAnswer<List<ResourceView>> = SourceAnswer.Unreachable

            override suspend fun posts(
                resourceId: String,
                embeds: Boolean,
                skip: Int,
                limit: Int,
            ): SourceAnswer<List<PlacePost>> = SourceAnswer.Unreachable

            override suspend fun people(
                ids: List<String>,
                viewer: String?,
            ): SourceAnswer<List<PlacePerson>> = SourceAnswer.Unreachable
        }

    private fun newPlaceServices(): PlaceServices {
        val scope = testScope()
        return PlaceServices(
            pages = PlacePageController(emptyPlaceData, cache = null, scope = scope),
            layer = MapPlacesLayer(emptyPlaceData, scope),
            data = emptyPlaceData,
        )
    }

    private fun richEventAndChargerPlace(): PlaceRef =
        PlaceRef(
            uri = "https://www.openstreetmap.org/node/998877",
            name = "Charged Meetup",
            point = GeoPoint(47.376877, 8.538444),
            osm = OsmId(OsmType.Node, 998877L),
            source = PlaceSource.Map,
            zoom = 17.0,
            query = "ev meetup",
            offline = true,
            shortLinkUnfollowed = true,
            pointIsView = true,
            address = "Bahnhofplatz 1, 8001 Zürich",
            category = "Charging station",
            locality = "Kreis 1, Zürich",
            description = "Fast plugs near meetup",
            overtureId = "ov-9988",
            hasPubkyUri = false,
            event =
                CardEvent(
                    startMillis = Instant.parse("2027-01-06T18:00:00Z").toEpochMilliseconds(),
                    endMillis = Instant.parse("2027-01-06T21:00:00Z").toEpochMilliseconds(),
                    allDay = false,
                    zone = "Europe/Zurich",
                    status = EventStatus.Scheduled,
                    venue = "Bahnhofplatz Hall",
                    organizer = EventOrganizer(name = "EV Club", url = "https://example.org/ev"),
                ),
            facts =
                linkedMapOf(
                    "amenity" to "charging_station",
                    "socket:type2" to "4",
                    "socket:type2:output" to "22 kW",
                    "operator" to "Zürich Strom",
                ),
            askedPlugs = true,
        )

    @Test
    fun rememberSaveableWithPlaceRefSaverPreservesEventFactsAndFlagsAcrossRecreation() {
        val restoration = StateRestorationTester(compose)
        val expected = richEventAndChargerPlace()
        var currentRef: PlaceRef? = null

        restoration.setContent {
            val savedState = rememberSaveable(stateSaver = PlaceRefSaver) { mutableStateOf<PlaceRef?>(expected) }
            currentRef = savedState.value
        }
        compose.waitForIdle()
        assertEquals(expected, currentRef)

        currentRef = null
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()

        assertEquals(expected, currentRef)
    }

    @Test
    fun placeRefSaverPayloadMarshalsThroughRealAndroidBundleAndParcel() {
        val expected = richEventAndChargerPlace()
        val saved = with(PlaceRefSaver) { SaverScope { true }.save(expected) }
        val savedList = ArrayList(saved as List<*>)

        val bundle = Bundle()
        bundle.putSerializable("place_ref", savedList)

        val parcel = Parcel.obtain()
        val restoredList =
            try {
                parcel.writeBundle(bundle)
                parcel.setDataPosition(0)
                val readBundle = parcel.readBundle(javaClass.classLoader)
                assertNotNull(readBundle)
                BundleCompat.getSerializable(readBundle!!, "place_ref", ArrayList::class.java)
            } finally {
                parcel.recycle()
            }

        assertNotNull(restoredList)
        assertEquals(expected, PlaceRefSaver.restore(restoredList!!))
    }

    @Test
    fun openPlacePageKeepsEventAndChargerFactsAcrossRotationAndProcessDeath() {
        val restoration = StateRestorationTester(compose)
        val initialPlace =
            PlaceRef(
                uri = "https://www.openstreetmap.org/node/445566",
                name = "Central Event Charger",
                point = GeoPoint(47.376877, 8.538444),
                osm = OsmId(OsmType.Node, 445566L),
                source = PlaceSource.Map,
                category = "Charging station",
                event =
                    CardEvent(
                        startMillis = Instant.parse("2027-01-06T18:00:00Z").toEpochMilliseconds(),
                        endMillis = Instant.parse("2027-01-06T21:00:00Z").toEpochMilliseconds(),
                        zone = "Europe/Zurich",
                        venue = "Bahnhofplatz Hall",
                    ),
                facts =
                    linkedMapOf(
                        "amenity" to "charging_station",
                        "socket:type2" to "4",
                        "socket:type2:output" to "22 kW",
                    ),
                askedPlugs = true,
            )
        val retainedServices = newPlaceServices()
        var activeServices by mutableStateOf(retainedServices)

        restoration.setContent {
            PubkyMapsTheme(darkTheme = false) {
                val tappedState = rememberSaveable(stateSaver = PlaceRefSaver) { mutableStateOf<PlaceRef?>(initialPlace) }
                val shown = tappedState.value?.let { ShownPlace(it, SheetStop.Half, onClose = { tappedState.value = null }) }
                val slot =
                    rememberPlacePage(
                        places = activeServices,
                        shown = shown,
                        userLocation = null,
                        onSharePlace = null,
                        openIn = null,
                        writes = null,
                        photos = null,
                        photoLocationsPublic = false,
                        onWrite = { _, _ -> },
                        onSignInAgainForTypedPosts = null,
                        startDirections = null,
                        directions = null,
                        onAddToRoute = null,
                        onReportProblem = null,
                        onNotHere = null,
                        onOpenStreetView = {},
                        typedPosts = false,
                        typedPostsGrant = TypedPostsGrant.NotAllowed,
                        opening = false,
                        offlineMode = false,
                        onSheetMoved = {},
                    )
                Box(Modifier.fillMaxSize()) {
                    slot?.panel?.invoke(Modifier)
                }
            }
        }
        compose.waitUntil(5_000) {
            PlacePart.Card !in (
                activeServices.pages.state.value
                    ?.loading ?: emptySet()
            )
        }
        compose.waitForIdle()
        assertEquals(
            initialPlace,
            activeServices.pages.state.value
                ?.place,
        )
        compose.onNodeWithText("19:00–22:00", substring = true).assertIsDisplayed()
        compose.onNodeWithText("4× Type 2 22\u00A0kW", substring = true).performScrollTo().assertIsDisplayed()

        // Same-process activity recreation (rotation): the retained PlacePageController stays and
        // PlacePageController.open must keep event, facts, and askedPlugs instead of overwriting them.
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertSame(retainedServices.pages, activeServices.pages)
        assertEquals(
            initialPlace,
            activeServices.pages.state.value
                ?.place,
        )
        compose.onNodeWithText("19:00–22:00", substring = true).assertIsDisplayed()
        compose.onNodeWithText("4× Type 2 22\u00A0kW", substring = true).performScrollTo().assertIsDisplayed()

        // Fresh process recreation: a brand-new PlacePageController still receives all saved fields.
        activeServices = newPlaceServices()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitUntil(5_000) {
            PlacePart.Card !in (
                activeServices.pages.state.value
                    ?.loading ?: emptySet()
            )
        }
        compose.waitForIdle()
        assertEquals(
            initialPlace,
            activeServices.pages.state.value
                ?.place,
        )
        compose.onNodeWithText("19:00–22:00", substring = true).assertIsDisplayed()
        compose.onNodeWithText("4× Type 2 22\u00A0kW", substring = true).performScrollTo().assertIsDisplayed()
    }
}
