package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.PageAnswer
import to.pubky.maps.account.WebPagePlaces
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.cache.db.CacheDatabase
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DataKind
import to.pubky.maps.config.StorageChoice
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.InstalledApps
import to.pubky.maps.links.LinkFormat
import to.pubky.maps.links.LinkTarget
import to.pubky.maps.links.MapLinks
import to.pubky.maps.links.OpenIn
import to.pubky.maps.links.OpenInAction
import to.pubky.maps.links.OpenedLink
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.links.TravelMode
import to.pubky.maps.map.MapPlacesLayer
import to.pubky.maps.map.ShownPlace
import to.pubky.maps.map.StartDirections
import to.pubky.maps.map.rememberPlacePage
import to.pubky.maps.place.Departure
import to.pubky.maps.place.Departures
import to.pubky.maps.place.DeparturesAnswer
import to.pubky.maps.place.DeparturesController
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.MapPlacesPage
import to.pubky.maps.place.OpenInApps
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceData
import to.pubky.maps.place.PlacePageController
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceServices
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.ResourceView
import to.pubky.maps.place.StopBoard
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.Routing
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.write.BuiltPhotoSet
import to.pubky.maps.write.BuiltWrite
import to.pubky.maps.write.CollectionRevision
import to.pubky.maps.write.Kept
import to.pubky.maps.write.ListScan
import to.pubky.maps.write.OutboxFiles
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.PhotoAttachmentInput
import to.pubky.maps.write.PubkyWrites
import to.pubky.maps.write.SqlPhoneStore
import to.pubky.maps.write.SqlWriteStore
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.write.WriteController
import to.pubky.maps.write.db.PhoneDataDatabase
import java.io.Closeable

/**
 * Coordinates on a composed place page: unpinned search and view links without a Pinakes card still
 * drive Directions, Add stop, Start here, Open in, distance and local time from the link's point
 * while keeping strict pin/save/note points null.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
class PlacePagePointTest {
    @get:Rule
    val compose = createComposeRule()

    private val closeables = mutableListOf<Closeable>()

    @After
    fun closeDrivers() {
        closeables.forEach(Closeable::close)
        closeables.clear()
    }

    @Test
    fun searchGeoLinkWithoutCardShowsDirectionsAndOpenInOnComposedPage() {
        val searchLinkPoint = GeoPoint(47.37, 8.54)
        val searchGeoPlace =
            PlaceRef(
                uri = "geo:47.37,8.54?q=Test",
                name = null,
                point = searchLinkPoint,
                osm = null,
                source = PlaceSource.LinkText,
                query = "Test",
            )
        assertFalse(searchGeoPlace.pinned)

        val emptyPlaceData =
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

        val fakeLinks =
            object : MapLinks {
                override fun read(text: String): OpenedLink? = null

                override suspend fun open(
                    text: String,
                    pinakesServers: List<String>,
                ): OpenedLink? = null

                override fun placeLink(
                    format: LinkFormat,
                    place: LinkTarget,
                ): String = "https://example.invalid/${format.name}/${place.point.lat},${place.point.lon}"

                override fun directionsLink(
                    format: LinkFormat,
                    place: LinkTarget,
                    mode: TravelMode,
                ): String? = null
            }

        val fakeInstalled =
            object : InstalledApps {
                override fun isInstalled(packageName: String): Boolean = false

                override fun canOpenGeo(): Boolean = true
            }

        val directedTo = mutableListOf<Pair<String, GeoPoint>>()
        val openedExternal = mutableListOf<OpenInAction>()
        var directionsController: DirectionsController? = null

        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                val scope = rememberCoroutineScope()
                val places =
                    remember(scope) {
                        val dirs =
                            DirectionsController(
                                Routing { _, _ -> RouteAnswer.Unreachable },
                                scope,
                            ).also { directionsController = it }
                        PlaceServices(
                            pages = PlacePageController(emptyPlaceData, cache = null, scope = scope),
                            layer = MapPlacesLayer(emptyPlaceData, scope),
                            data = emptyPlaceData,
                            directions = dirs,
                        )
                    }
                val openIn =
                    remember {
                        OpenInApps(
                            actions = { place ->
                                place.point
                                    ?.let { pt ->
                                        OpenIn.actions(
                                            LinkTarget(pt, place.name, place.osm, place.zoom),
                                            AppSettings(),
                                            fakeInstalled,
                                            fakeLinks,
                                        )
                                    }.orEmpty()
                            },
                            open = { action -> openedExternal += action },
                        )
                    }
                val slot =
                    rememberPlacePage(
                        places = places,
                        shown = ShownPlace(searchGeoPlace, SheetStop.Half, onClose = {}),
                        userLocation = GeoPoint(47.3769, 8.5417),
                        onSharePlace = null,
                        openIn = openIn,
                        writes = null,
                        photos = null,
                        photoLocationsPublic = false,
                        onWrite = { _, _ -> },
                        onSignInAgainForTypedPosts = null,
                        startDirections =
                            StartDirections { uri, to, _, _, _, _, _, _ ->
                                directedTo += uri to to
                            },
                        directions = null,
                        onAddToRoute = null,
                        onReportProblem = {},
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
        compose.waitForIdle()

        // Rule (a) stays strict: a search geo: link without a card has no map note target.
        compose.onNodeWithText("Report a map problem").assertDoesNotExist()

        // Rule (b) keeps Directions, Start here and Open in working from the link's own point.
        compose.onNodeWithText("Directions").assertIsDisplayed().performClick()
        assertEquals(listOf("geo:47.37,8.54?q=Test" to searchLinkPoint), directedTo)

        compose.onNodeWithContentDescription("More").assertIsDisplayed().performClick()
        compose.onNodeWithText("Start here").assertIsDisplayed()
        compose.onNodeWithText("Open in Google Maps (web)").assertIsDisplayed().performClick()
        assertEquals(
            listOf("https://example.invalid/GoogleMaps/47.37,8.54"),
            openedExternal.map { it.uri },
        )
        assertNull(directionsController?.chosenStart?.value)
    }

    @Test
    fun bookmarkingAStopWithTramDeparturesSavesTramStopSummary() {
        val damPoint = GeoPoint(52.3735426, 4.8936043)
        val damUri = "https://www.openstreetmap.org/node/6841654483"
        val damStop =
            PlaceRef(
                uri = damUri,
                name = "Dam",
                point = damPoint,
                osm = OsmId(OsmType.Node, 6841654483),
                source = PlaceSource.Map,
                address = "Dam, Amsterdam",
                category = "Bus stop",
            )
        val emptyPlaceData =
            object : PlaceData {
                override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> = SourceAnswer.Answered(null, "")

                override suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>> = SourceAnswer.Answered(emptyList(), "")

                override suspend fun resolve(uri: String): SourceAnswer<PlaceCardInfo?> = SourceAnswer.Answered(null, "")

                override suspend fun placesIn(
                    bbox: GeoBox,
                    cursor: String?,
                ): SourceAnswer<MapPlacesPage> = SourceAnswer.Answered(MapPlacesPage(emptyList(), null), "")

                override suspend fun views(
                    uris: List<String>,
                    viewer: String?,
                ): SourceAnswer<List<ResourceView>> = SourceAnswer.Answered(emptyList(), "")

                override suspend fun posts(
                    resourceId: String,
                    embeds: Boolean,
                    skip: Int,
                    limit: Int,
                ): SourceAnswer<List<PlacePost>> = SourceAnswer.Answered(emptyList(), "")

                override suspend fun people(
                    ids: List<String>,
                    viewer: String?,
                ): SourceAnswer<List<PlacePerson>> = SourceAnswer.Answered(emptyList(), "")
            }
        var writeController: WriteController? = null

        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                val scope = rememberCoroutineScope()
                val departures =
                    remember(scope) {
                        DeparturesController(
                            Departures { _ ->
                                DeparturesAnswer.Found(
                                    StopBoard(
                                        stop = "Dam",
                                        departures =
                                            listOf(
                                                Departure(
                                                    line = "17",
                                                    to = "Centraal Station",
                                                    planned = (System.currentTimeMillis() / 1000L) + 120L,
                                                    mode = TransitLegMode.Tram,
                                                ),
                                            ),
                                    ),
                                )
                            },
                            scope,
                        )
                    }
                val places =
                    remember(scope, departures) {
                        PlaceServices(
                            pages = PlacePageController(emptyPlaceData, cache = null, scope = scope),
                            layer = MapPlacesLayer(emptyPlaceData, scope),
                            data = emptyPlaceData,
                            departures = departures,
                        )
                    }
                val writes =
                    remember(scope) {
                        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
                        val accountDriver = AndroidSqliteDriver(CacheDatabase.Schema, context, null).also { closeables += it }
                        val phoneDriver = AndroidSqliteDriver(PhoneDataDatabase.Schema, context, null).also { closeables += it }
                        val files =
                            object : OutboxFiles {
                                override fun write(bytes: ByteArray): String = ""

                                override fun read(path: String): ByteArray? = null

                                override fun delete(path: String) = Unit

                                override fun deleteAllBut(keep: Set<String>) = Unit
                            }
                        val stubWrites =
                            object : PubkyWrites {
                                override suspend fun tag(
                                    place: String,
                                    label: String,
                                ) = CachedTag("", place, label, 0L)

                                override suspend fun untag(
                                    place: String,
                                    label: String,
                                ) = Unit

                                override fun buildPost(
                                    author: String,
                                    place: String,
                                    text: String,
                                ) = BuiltWrite("", "", "")

                                override val maxPhotoAttachments: Int = 10

                                override fun buildPhotos(
                                    author: String,
                                    place: String,
                                    photos: List<PhotoAttachmentInput>,
                                    caption: String?,
                                ) = BuiltPhotoSet(emptyList(), BuiltWrite("", "", ""))

                                override fun buildList(
                                    author: String,
                                    name: String,
                                    description: String?,
                                    places: List<String>,
                                    private: Boolean,
                                ) = BuiltWrite("", "", "")

                                override fun buildTypedPost(
                                    author: String,
                                    place: String,
                                    draft: TypedDraft,
                                ) = BuiltWrite("", "", "")

                                override suspend fun putTypedPost(
                                    path: String,
                                    json: String,
                                ) = Unit

                                override suspend fun deleteTypedPost(uri: String) = Unit

                                override suspend fun put(
                                    path: String,
                                    json: String,
                                ) = Unit

                                override suspend fun putFile(
                                    path: String,
                                    bytes: ByteArray,
                                ) = Unit

                                override suspend fun editList(
                                    listUri: String,
                                    place: String,
                                    remove: Boolean,
                                ) = OwnList("", Kept.Private, "", emptyList(), true)

                                override suspend fun editListMany(
                                    listUri: String,
                                    places: List<String>,
                                    remove: Boolean,
                                ) = OwnList("", Kept.Private, "", emptyList(), true)

                                override suspend fun reviseList(
                                    listUri: String,
                                    revision: CollectionRevision,
                                ) = OwnList("", Kept.Private, "", emptyList(), true)

                                override suspend fun deleteList(listUri: String) = Unit

                                override suspend fun lists(
                                    private: Boolean,
                                    skip: List<String>,
                                ) = ListScan(emptyList(), emptyList(), emptyList())

                                override suspend fun save(place: String) = CachedBookmark("", place, 0L)

                                override suspend fun unsave(place: String) = Unit

                                override fun normalize(place: String) = place
                            }
                        WriteController(
                            writes = { stubWrites },
                            store = SqlWriteStore(accountDriver),
                            phone = SqlPhoneStore(phoneDriver),
                            files = files,
                            account = MutableStateFlow<AccountState>(AccountState.SignedOut()),
                            updateAccount = {},
                            refreshAccount = {},
                            settings = { AppSettings(storageChoices = mapOf(DataKind.SavedPlaces to StorageChoice.PhoneOnly)) },
                            scope = scope,
                            io = Dispatchers.Main.immediate,
                            now = { 5_000L },
                            webPages =
                                object : WebPagePlaces {
                                    override fun needsCard(target: String): Boolean = false

                                    override suspend fun known(uri: String): PageAnswer? = null

                                    override suspend fun forget() = Unit

                                    override suspend fun askAgain() = Unit

                                    override suspend fun isPlace(uri: String): Boolean? = null

                                    override suspend fun save() = Unit
                                },
                        ).also { writeController = it }
                    }
                val slot =
                    rememberPlacePage(
                        places = places,
                        shown = ShownPlace(damStop, SheetStop.Half, onClose = {}),
                        userLocation = damPoint,
                        onSharePlace = null,
                        openIn = null,
                        writes = writes,
                        photos = null,
                        photoLocationsPublic = false,
                        onWrite = { _, _ -> },
                        onSignInAgainForTypedPosts = null,
                        startDirections = null,
                        directions = null,
                        onAddToRoute = null,
                        onReportProblem = {},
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
        compose.waitForIdle()
        compose.onNodeWithText("Tram stop", substring = true).assertIsDisplayed()
        compose.onNode(hasContentDescription("Bookmark") and hasClickAction()).assertIsDisplayed().performClick()
        compose.waitForIdle()

        assertEquals(
            "Tram stop · Dam, Amsterdam",
            writeController
                ?.own
                ?.value
                ?.saved
                ?.single()
                ?.summary,
        )
    }
}
