package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkFormat
import to.pubky.maps.links.LinkProvider
import to.pubky.maps.links.LinkTarget
import to.pubky.maps.links.LinkedPlaceState
import to.pubky.maps.links.LinkedPlaces
import to.pubky.maps.links.MapLinks
import to.pubky.maps.links.OpenedLink
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.links.TravelMode
import to.pubky.maps.map.CollectionMapConfig
import to.pubky.maps.map.CollectionMapPlace
import to.pubky.maps.map.CollectionPanel
import to.pubky.maps.map.CollectionSheet
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.NO_COLLECTION_LOCATION_TEXT
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.map.ShownCollection
import to.pubky.maps.map.numberedPinTextStyle
import to.pubky.maps.map.rememberCollectionMapSlot
import to.pubky.maps.map.resolvedPinnedPoint
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.MapPlacesPage
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceData
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageController
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.ResourceView
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetFrame
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class CollectionMapUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val schober = "https://www.openstreetmap.org/node/270803095"
    private val lindenhof = "https://www.openstreetmap.org/way/4"

    private val listWithPoints =
        OwnList(
            uri = "pubky://me/pub/social/v1/posts/L1",
            kept = Kept.Public,
            name = "Reading and coffee",
            items = listOf(schober, lindenhof),
            description = "Quiet tables to read at",
            otherItems = 2,
        )

    private val shown =
        ShownCollection(
            list = listWithPoints,
            places =
                listOf(
                    CollectionMapPlace(
                        schober,
                        "Conditorei Schober",
                        "Café · Napfgasse 4, 8001 Zürich",
                        GeoPoint(47.3722, 8.5446),
                        1,
                        false,
                    ),
                    CollectionMapPlace(lindenhof, "Lindenhof", NO_COLLECTION_LOCATION_TEXT, null, null, false),
                ),
            placedCount = 1,
        )

    @Test
    fun showOnMapButtonAppearsOnlyWhenAtLeastOnePlaceHasALocation() {
        var shownList: OwnList? = null
        val noPointList = OwnList("phone:1", Kept.Phone, "No locations", listOf(schober))
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    state = SavedScreenState(places = emptyList(), lists = listOf(noPointList), signedIn = false),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onShowOnMap = { shownList = it },
                    initialCollection = noPointList.uri,
                )
            }
        }
        compose.onAllNodesWithText("Show on map").assertCountEquals(0)
        assertEquals(null, shownList)
    }

    @Test
    fun showOnMapButtonInvokesCallbackWhenCollectionHasLocation() {
        var shownList: OwnList? = null
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    state =
                        SavedScreenState(
                            places = emptyList(),
                            lists = listOf(listWithPoints),
                            names = mapOf(schober to "Conditorei Schober", lindenhof to "Lindenhof"),
                            points = mapOf(schober to GeoPoint(47.3722, 8.5446)),
                            signedIn = true,
                        ),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onShowOnMap = { shownList = it },
                    initialCollection = listWithPoints.uri,
                )
            }
        }
        compose.onNodeWithText("Show on map").assertIsDisplayed().performClick()
        assertEquals(listWithPoints.uri, shownList?.uri)
    }

    @Test
    fun phoneSheetShowsNumberedPlacesNoCloseButtonAndOpensTappedPlace() {
        var picked: CollectionMapPlace? = null
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                CollectionSheet(
                    shown = shown,
                    stop = SheetStop.Half,
                    onStopChange = {},
                    onClosed = {},
                    onSelectPlace = { picked = it },
                    frame = SheetFrame(topSpace = 72.dp, bottomInset = 0.dp),
                )
            }
        }
        compose.onNodeWithText("Reading and coffee").assertIsDisplayed()
        compose.onNodeWithText("1\u00A0of\u00A02 places on map").assertIsDisplayed()
        compose.onNodeWithText("Quiet tables to read at").assertIsDisplayed()
        compose.onNodeWithText("1").assertIsDisplayed()
        compose.onNodeWithText("Conditorei Schober").assertIsDisplayed()
        compose.onNodeWithText("Lindenhof").assertIsDisplayed()
        compose.onNodeWithText(NO_COLLECTION_LOCATION_TEXT).assertIsDisplayed()
        compose.onNodeWithText("2 other links not shown: they are not places.").assertIsDisplayed()
        // Phone sheets have no Close button (Back or drag down closes).
        compose.onAllNodesWithContentDescription("Close collection").assertCountEquals(0)

        compose.onNodeWithText("Conditorei Schober").performClick()
        assertEquals(schober, picked?.place)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun tabletPanelShowsCloseButtonAndOpensPlaces() {
        var closed = false
        var picked: CollectionMapPlace? = null
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                CollectionPanel(
                    shown = shown,
                    onClose = { closed = true },
                    onSelectPlace = { picked = it },
                )
            }
        }
        compose.onNodeWithText("Reading and coffee").assertIsDisplayed()
        compose.onNodeWithText("Conditorei Schober").performClick()
        assertEquals(schober, picked?.place)
        compose.onNodeWithContentDescription("Close collection").assertIsDisplayed().performClick()
        assertEquals(true, closed)
    }

    @Test
    fun showOnMapButtonHiddenWhenCallbackIsNull() {
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                SavedScreen(
                    state =
                        SavedScreenState(
                            places = emptyList(),
                            lists = listOf(listWithPoints),
                            names = mapOf(schober to "Conditorei Schober"),
                            points = mapOf(schober to GeoPoint(47.3722, 8.5446)),
                            signedIn = true,
                        ),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onShowOnMap = null,
                    initialCollection = listWithPoints.uri,
                )
            }
        }
        compose.onAllNodesWithText("Show on map").assertCountEquals(0)
    }

    @Test
    fun phoneSheetAtLowestShowsTitleDescriptionAndFirstRow() {
        var picked: CollectionMapPlace? = null
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                CollectionSheet(
                    shown = shown,
                    stop = SheetStop.Lowest,
                    onStopChange = {},
                    onClosed = {},
                    onSelectPlace = { picked = it },
                    frame = SheetFrame(topSpace = 72.dp, bottomInset = 0.dp),
                )
            }
        }
        compose.onNodeWithText("Reading and coffee").assertIsDisplayed()
        compose.onNodeWithText("Quiet tables to read at").assertIsDisplayed()
        compose.onNodeWithText("Conditorei Schober").assertIsDisplayed().performClick()
        assertEquals(schober, picked?.place)
    }

    @Test
    fun tappingUnplacedRowAtHalfStopOpensPlace() {
        var picked: CollectionMapPlace? = null
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                CollectionSheet(
                    shown = shown,
                    stop = SheetStop.Half,
                    onStopChange = {},
                    onClosed = {},
                    onSelectPlace = { picked = it },
                    frame = SheetFrame(topSpace = 72.dp, bottomInset = 0.dp),
                )
            }
        }
        compose.onNodeWithText("Lindenhof").performClick()
        assertEquals(lindenhof, picked?.place)
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp", fontScale = 2f)
    fun collectionSheetAtLargeFontKeepsThreeDigitNumberAndNameReadable() {
        val threeDigit =
            ShownCollection(
                list = listWithPoints.copy(description = null),
                places =
                    listOf(
                        CollectionMapPlace(
                            schober,
                            "Conditorei Schober",
                            "Café · Napfgasse 4, 8001 Zürich",
                            GeoPoint(47.3722, 8.5446),
                            100,
                            false,
                        ),
                    ),
                placedCount = 1,
            )
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                CollectionSheet(
                    shown = threeDigit,
                    stop = SheetStop.Half,
                    onStopChange = {},
                    onClosed = {},
                    onSelectPlace = {},
                    frame = SheetFrame(topSpace = 72.dp, bottomInset = 0.dp),
                )
            }
        }
        compose.onNodeWithText("Reading and coffee").assertIsDisplayed()
        compose.onNodeWithText("100").assertIsDisplayed()
        compose.onNodeWithText("Conditorei Schober").assertIsDisplayed()
    }

    @Test
    fun tappingUnplacedOsmItemOpensLinkedPlacePinsMovesCameraAndRestoresCollectionOnClose() {
        val gate = CompletableDeferred<Unit>()
        val targetPoint = GeoPoint(47.3730, 8.5410)
        val links =
            TestMapLinks(
                gate = gate,
                onRead = { text ->
                    if (text == lindenhof) {
                        OpenedLink(text, LinkProvider.OpenStreetMap, null, null, false, OsmId(OsmType.Way, 4), null, null, false)
                    } else {
                        null
                    }
                },
                onOpen = { text ->
                    OpenedLink(text, LinkProvider.OpenStreetMap, "Lindenhof", targetPoint, false, OsmId(OsmType.Way, 4), null, null, true)
                },
            )
        val harness = setUpCollectionMapHarness(shown, links, TestPlaceData(card = cardInfo(lindenhof, "Lindenhof", targetPoint)))
        compose.onNodeWithText("Lindenhof").performClick()
        compose.waitForIdle()
        // While resolving, the collection stays open behind the opening place and does not close.
        assertEquals(0, harness.closeCount)
        assertTrue(
            harness.linkedPlaces!!
                .state.value.opening,
        )

        gate.complete(Unit)
        compose.waitUntil(3_000) { harness.pinnedPoint == targetPoint }
        assertEquals(0, harness.closeCount)
        assertTrue(harness.movedToPoints.contains(targetPoint))
        compose.onNodeWithText("Lindenhof").assertIsDisplayed()

        // Closing the opened place returns to the collection sheet.
        pressBack()
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Reading and coffee").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, harness.closeCount)
        assertNull(harness.pinnedPoint)
        compose.onNodeWithText("Reading and coffee").assertIsDisplayed()
        compose.onNodeWithText("Conditorei Schober").assertIsDisplayed()
    }

    @Test
    fun tappingUnplacedGoogleMapsLinkOpensThroughLinkedPlacesAndRestoresCollectionOnClose() {
        val googleLink = "https://maps.app.goo.gl/abc"
        val targetPoint = GeoPoint(51.5074, -0.1278)
        val googleList =
            ShownCollection(
                list = OwnList("phone:1", Kept.Phone, "London trip", listOf(schober, googleLink)),
                places =
                    listOf(
                        CollectionMapPlace(schober, "Conditorei Schober", "Café", GeoPoint(47.3722, 8.5446), 1, false),
                        CollectionMapPlace(googleLink, "Tate Modern", NO_COLLECTION_LOCATION_TEXT, null, null, false),
                    ),
                placedCount = 1,
            )
        val links =
            TestMapLinks(
                onRead = { text ->
                    if (text == googleLink) {
                        OpenedLink(text, LinkProvider.Google, null, null, false, null, null, null, false)
                    } else {
                        null
                    }
                },
                onOpen = { text ->
                    OpenedLink(text, LinkProvider.Google, "Tate Modern", targetPoint, false, null, null, null, true)
                },
            )
        val harness =
            setUpCollectionMapHarness(
                collection = googleList,
                links = links,
                placeData = TestPlaceData(card = cardInfo(googleLink, "Tate Modern", targetPoint)),
                findOverturePlace = { null },
            )
        compose.onNodeWithText("Tate Modern").performClick()
        compose.waitUntil(3_000) { harness.pinnedPoint == targetPoint }
        assertEquals(0, harness.closeCount)
        assertTrue(harness.movedToPoints.contains(targetPoint))
        compose.onNodeWithText("Tate Modern").assertIsDisplayed()

        pressBack()
        compose.waitUntil(3_000) { compose.onAllNodesWithText("London trip").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, harness.closeCount)
        compose.onNodeWithText("London trip").assertIsDisplayed()
    }

    @Test
    fun incomingLinkFromAnotherAppStillClosesCollection() {
        val incoming = "geo:52.5163,13.3777"
        val links =
            TestMapLinks(
                onRead = { text ->
                    if (text == incoming) {
                        OpenedLink(text, LinkProvider.Geo, "Brandenburg Gate", GeoPoint(52.5163, 13.3777), false, null, null, null, false)
                    } else {
                        null
                    }
                },
                onOpen = { text ->
                    OpenedLink(text, LinkProvider.Geo, "Brandenburg Gate", GeoPoint(52.5163, 13.3777), false, null, null, null, false)
                },
            )
        val harness = setUpCollectionMapHarness(shown, links, TestPlaceData())
        assertEquals(0, harness.closeCount)
        harness.linkedPlaces!!.open(incoming, listOf("https://pinakes.example"))
        compose.waitUntil(3_000) { harness.closeCount == 1 }
        assertFalse(harness.collectionShown)
    }

    @Test
    fun incomingLinkClosesCollectionEvenWhileCollectionPlaceIsOpen() {
        val incoming = "geo:52.5163,13.3777"
        val targetPoint = GeoPoint(47.3730, 8.5410)
        val links =
            TestMapLinks(
                onRead = { text ->
                    when (text) {
                        lindenhof -> {
                            OpenedLink(
                                text,
                                LinkProvider.OpenStreetMap,
                                null,
                                null,
                                false,
                                OsmId(OsmType.Way, 4),
                                null,
                                null,
                                false,
                            )
                        }

                        incoming -> {
                            OpenedLink(
                                text,
                                LinkProvider.Geo,
                                "Brandenburg Gate",
                                GeoPoint(52.5163, 13.3777),
                                false,
                                null,
                                null,
                                null,
                                false,
                            )
                        }

                        else -> {
                            null
                        }
                    }
                },
                onOpen = { text ->
                    when (text) {
                        lindenhof -> {
                            OpenedLink(
                                text,
                                LinkProvider.OpenStreetMap,
                                "Lindenhof",
                                targetPoint,
                                false,
                                OsmId(OsmType.Way, 4),
                                null,
                                null,
                                true,
                            )
                        }

                        incoming -> {
                            OpenedLink(
                                text,
                                LinkProvider.Geo,
                                "Brandenburg Gate",
                                GeoPoint(52.5163, 13.3777),
                                false,
                                null,
                                null,
                                null,
                                false,
                            )
                        }

                        else -> {
                            null
                        }
                    }
                },
            )
        val harness = setUpCollectionMapHarness(shown, links, TestPlaceData(card = cardInfo(lindenhof, "Lindenhof", targetPoint)))
        compose.onNodeWithText("Lindenhof").performClick()
        compose.waitUntil(3_000) { harness.pinnedPoint == targetPoint }
        assertEquals(0, harness.closeCount)

        harness.linkedPlaces!!.open(incoming, listOf("https://pinakes.example"))
        compose.waitUntil(3_000) { harness.closeCount == 1 }
        assertFalse(harness.collectionShown)
    }

    @Test
    fun tappingUnplacedItemOfflineOpensPlacePageWithOfflineNoticeAndRestoresCollectionOnClose() {
        val links =
            TestMapLinks(
                onRead = { text ->
                    if (text == lindenhof) {
                        OpenedLink(text, LinkProvider.OpenStreetMap, null, null, false, OsmId(OsmType.Way, 4), null, null, false)
                    } else {
                        null
                    }
                },
                onOpen = { text ->
                    OpenedLink(
                        text,
                        LinkProvider.OpenStreetMap,
                        null,
                        null,
                        false,
                        OsmId(OsmType.Way, 4),
                        null,
                        null,
                        fromPinakes = false,
                        pinakesUnreachable = true,
                    )
                },
            )
        val harness = setUpCollectionMapHarness(shown, links, TestPlaceData(card = null, failAll = true))
        compose.onNodeWithText("Lindenhof").performClick()
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Offline: Pubky details could not load.").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, harness.closeCount)
        assertNull(harness.pinnedPoint)
        assertTrue(
            harness.linkedPlaces!!
                .state.value.place
                ?.offline == true,
        )
        compose.onNodeWithText("Offline: Pubky details could not load.").assertIsDisplayed()

        pressBack()
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Reading and coffee").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, harness.closeCount)
        compose.onNodeWithText("Reading and coffee").assertIsDisplayed()
    }

    @Test
    fun tappingUnplacedOsmItemResolvedViaCardPinsMovesCameraAndRestoresCollection() {
        val targetPoint = GeoPoint(47.3730, 8.5410)
        val links =
            TestMapLinks(
                onRead = { text ->
                    if (text == lindenhof) {
                        OpenedLink(text, LinkProvider.OpenStreetMap, null, null, false, OsmId(OsmType.Way, 4), null, null, false)
                    } else {
                        null
                    }
                },
                onOpen = { text ->
                    OpenedLink(text, LinkProvider.OpenStreetMap, null, null, false, OsmId(OsmType.Way, 4), null, null, false)
                },
            )
        val harness = setUpCollectionMapHarness(shown, links, TestPlaceData(card = cardInfo(lindenhof, "Lindenhof", targetPoint)))
        compose.onNodeWithText("Lindenhof").performClick()
        compose.waitUntil(3_000) { harness.pinnedPoint == targetPoint }
        assertEquals(0, harness.closeCount)
        assertTrue(harness.movedToPoints.contains(targetPoint))

        pressBack()
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Reading and coffee").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, harness.closeCount)
    }

    @Test
    fun tappingUnplacedOvertureItemUsesShowLinkedPlaceToMoveCameraAndKeepCollection() {
        val ovUri = "https://places.example/ov-1"
        val targetPoint = GeoPoint(35.6762, 139.6503)
        val ovList =
            ShownCollection(
                list = OwnList("phone:1", Kept.Phone, "Tokyo", listOf(schober, ovUri)),
                places =
                    listOf(
                        CollectionMapPlace(schober, "Conditorei Schober", "Café", GeoPoint(47.3722, 8.5446), 1, false),
                        CollectionMapPlace(ovUri, "Meiji Shrine", NO_COLLECTION_LOCATION_TEXT, null, null, false),
                    ),
                placedCount = 1,
            )
        val links = TestMapLinks(onRead = { null }, onOpen = { null })
        val harness =
            setUpCollectionMapHarness(
                collection = ovList,
                links = links,
                placeData = TestPlaceData(),
                findOverturePlace = { uri ->
                    if (uri == ovUri) PlaceRef(uri, "Meiji Shrine", targetPoint, null, to.pubky.maps.place.PlaceSource.Overture) else null
                },
            )
        compose.onNodeWithText("Meiji Shrine").performClick()
        compose.waitUntil(3_000) { harness.pinnedPoint == targetPoint }
        assertEquals(0, harness.closeCount)
        assertTrue(harness.movedToPoints.contains(targetPoint))

        pressBack()
        compose.waitUntil(3_000) { compose.onAllNodesWithText("Tokyo").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, harness.closeCount)
    }

    @Test
    fun pinNumbersKeepExactPixelSizeAt200PercentFontScale() {
        lateinit var normalSizes: List<IntSize>
        lateinit var largeSizes: List<IntSize>
        var pinSizePx = 0
        compose.setContent {
            val base = LocalDensity.current
            pinSizePx = with(base) { 28.dp.roundToPx() }
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 1f)) {
                normalSizes = measurePinLabels(rememberTextMeasurer())
            }
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2f)) {
                largeSizes = measurePinLabels(rememberTextMeasurer())
            }
        }
        compose.waitForIdle()
        assertEquals(normalSizes, largeSizes)
        normalSizes.forEach { size ->
            assertTrue("pin label $size exceeds 28.dp ($pinSizePx px)", size.width < pinSizePx && size.height < pinSizePx)
        }
    }

    @Test
    fun processDeathTokenResetsSavedCollectionLinkedGenerationSoExternalLinkAtGenerationOneClosesCollection() {
        val restoration = StateRestorationTester(compose)
        val external =
            PlaceRef("geo:52.5163,13.3777", "Brandenburg Gate", GeoPoint(52.5163, 13.3777), null, PlaceSource.LinkText)
        val ovUri = "https://places.example/ov-1"
        val ovRef = PlaceRef(ovUri, "Meiji Shrine", GeoPoint(35.6762, 139.6503), null, PlaceSource.Overture)
        val ovList =
            ShownCollection(
                list = OwnList("phone:1", Kept.Phone, "Places", listOf(schober, ovUri)),
                places =
                    listOf(
                        CollectionMapPlace(schober, "Conditorei Schober", "Café", GeoPoint(47.3722, 8.5446), 1, false),
                        CollectionMapPlace(ovUri, "Meiji Shrine", NO_COLLECTION_LOCATION_TEXT, null, null, false),
                    ),
                placedCount = 1,
            )
        var linkedState by mutableStateOf(LinkedPlaceState())
        var processToken by mutableStateOf(100L)
        var collectionShown by mutableStateOf(true)
        var selectPlace: ((CollectionMapPlace) -> Unit)? = null

        restoration.setContent {
            rememberCollectionMapSlot(
                config =
                    if (collectionShown) {
                        CollectionMapConfig(
                            shownUri = ovList.list.uri,
                            requestId = 1L,
                            onClose = { collectionShown = false },
                        )
                    } else {
                        null
                    },
                own = OwnData(lists = listOf(ovList.list), listsKnown = true),
                shown = if (collectionShown) ovList else null,
                findOverturePlace = null,
                searchOpen = false,
                linkedPlaceOpening = linkedState.opening || (linkedState.place != null && !linkedState.place!!.viewOnly),
                linkedPlaceGeneration = linkedState.generation,
                latestLinkedPlaceGeneration = { linkedState.generation },
                trackOpenedAt = null,
                mapTaken = false,
                hasPlacePage = false,
                onPrepareFit = {},
                openTapped = {},
                openLinkedPlace = { _ ->
                    linkedState = LinkedPlaceState(place = ovRef, generation = 1, placedAt = 100L)
                    1
                },
                onPinSelect = { selectPlace = it },
                awaitViewportSize = { DpSize(412.dp, 915.dp) },
                fitCollection = { _, _ -> },
                linkedGenerationToken = processToken,
            )
        }
        compose.waitForIdle()

        selectPlace!!(ovList.places[1])
        compose.waitForIdle()
        assertTrue(collectionShown)

        // Activity recreation in the same process keeps the collection open for its own linked place.
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertTrue(collectionShown)

        // A new process token + an external link at generation = 1 closes the collection.
        processToken = 200L
        linkedState = LinkedPlaceState(place = external, generation = 1, placedAt = 200L)
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertFalse(collectionShown)
    }

    private fun pressBack() {
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
    }

    @androidx.compose.runtime.Composable
    private fun measurePinLabels(measurer: TextMeasurer): List<IntSize> {
        val s1: TextStyle = numberedPinTextStyle(13.dp)
        val s2: TextStyle = numberedPinTextStyle(12.dp)
        val s3: TextStyle = numberedPinTextStyle(10.dp)
        return listOf(
            measurer.measure("1", s1).size,
            measurer.measure("12", s2).size,
            measurer.measure("100", s3).size,
        )
    }

    private fun cardInfo(
        uri: String,
        name: String,
        point: GeoPoint,
    ) = PlaceCardInfo(
        id = "card-1",
        uri = uri,
        name = name,
        type = null,
        category = null,
        address = null,
        lat = point.lat,
        lon = point.lon,
        description = null,
        image = null,
        credits = emptyList(),
        attribution = null,
        alsoOn = emptyList(),
        refs = emptyList(),
        collections = 0,
        facts = emptyMap(),
    )

    private class HarnessState(
        val movedToPoints: MutableList<GeoPoint> = mutableListOf(),
    ) {
        var linkedPlaces: LinkedPlaces? = null
        var closeCount: Int = 0
        var collectionShown by mutableStateOf(true)
        var pinnedPoint by mutableStateOf<GeoPoint?>(null)
    }

    private fun setUpCollectionMapHarness(
        collection: ShownCollection,
        links: MapLinks,
        placeData: PlaceData,
        findOverturePlace: (suspend (String) -> PlaceRef?)? = null,
    ): HarnessState {
        val harness = HarnessState()
        val placeContext =
            PlacePageContext(
                now = LocalDateTime(LocalDate.parse("2026-12-26"), LocalTime(12, 0)),
                nowMillis = 1_798_286_400_000,
                timeZone = TimeZone.UTC,
                language = "en",
                distance = null,
            )
        compose.setContent {
            val scope = rememberCoroutineScope()
            val linked = remember(scope, links) { LinkedPlaces(links, scope).also { harness.linkedPlaces = it } }
            val pages = remember(scope, placeData) { PlacePageController(placeData, cache = null, scope = scope) }
            val linkedState by linked.state.collectAsState()
            val pageState by pages.state.collectAsState()
            var tapped by remember { mutableStateOf<PlaceRef?>(null) }
            var centredAt by remember { mutableStateOf(0L) }
            val place = linkedState.place
            LaunchedEffect(linkedState.placedAt) {
                if (linkedState.placedAt != centredAt) {
                    centredAt = linkedState.placedAt
                    place?.point?.let { harness.movedToPoints += it }
                }
            }
            val shownPlace =
                when {
                    linkedState.opening -> null
                    place != null && !place.viewOnly -> place
                    else -> tapped
                }
            LaunchedEffect(shownPlace) {
                if (shownPlace != null) pages.open(shownPlace) else pages.close()
            }
            val openCardPoint = pageState?.let { p -> p.card?.point?.let { pt -> p.place.uri to pt } }
            var centredCardUri by remember { mutableStateOf<String?>(null) }
            val shownCardPoint =
                shownPlace
                    ?.takeIf { it.point == null && !it.pointIsView && it.query == null }
                    ?.let { current -> openCardPoint?.takeIf { it.first == current.uri }?.second }
            LaunchedEffect(shownPlace?.uri) {
                if (shownPlace == null) centredCardUri = null
            }
            LaunchedEffect(shownPlace?.uri, shownCardPoint) {
                val current = shownPlace ?: return@LaunchedEffect
                val point = shownCardPoint ?: return@LaunchedEffect
                if (centredCardUri == current.uri) return@LaunchedEffect
                centredCardUri = current.uri
                harness.movedToPoints += point
            }
            harness.pinnedPoint =
                resolvedPinnedPoint(
                    pickingMapEnd = false,
                    linkedPlace = linkedState,
                    tapped = tapped,
                    shownPlace = shownPlace,
                    openCardPoint = openCardPoint,
                )
            val collectionSlot =
                rememberCollectionMapSlot(
                    config =
                        if (harness.collectionShown) {
                            CollectionMapConfig(
                                shownUri = collection.list.uri,
                                requestId = 1L,
                                onClose = {
                                    harness.closeCount += 1
                                    harness.collectionShown = false
                                },
                            )
                        } else {
                            null
                        },
                    own = OwnData(lists = listOf(collection.list), listsKnown = true),
                    shown = if (harness.collectionShown) collection else null,
                    findOverturePlace = findOverturePlace,
                    searchOpen = false,
                    linkedPlaceOpening = linkedState.opening || (place != null && !place.viewOnly),
                    linkedPlaceGeneration = linkedState.generation,
                    latestLinkedPlaceGeneration = { linkedState.generation },
                    trackOpenedAt = null,
                    mapTaken = false,
                    hasPlacePage = shownPlace != null || linkedState.opening,
                    onPrepareFit = {},
                    openTapped = {
                        linked.close()
                        tapped = it
                    },
                    openLinkedPlace = { uri -> linked.open(uri, listOf("https://pinakes.example")) },
                    onPinSelect = {},
                    awaitViewportSize = { DpSize(412.dp, 915.dp) },
                    fitCollection = { _, _ -> },
                    showLinkedPlace = { ref -> linked.show(ref) },
                )
            val placeSlot =
                if (shownPlace != null) {
                    val closePlace = {
                        if (place != null && !place.viewOnly) linked.close() else tapped = null
                    }
                    var placeStop by remember(shownPlace.uri) { mutableStateOf(SheetStop.Half) }
                    SystemBack { placeStop = SheetStop.Hidden }
                    val currentPage = pageState?.takeIf { it.place.uri == shownPlace.uri } ?: PlacePageState(shownPlace)
                    val actions =
                        PlacePageActions(
                            onClose = closePlace,
                            onShare = null,
                            openIn = emptyList(),
                            onOpenIn = {},
                            onOpenLink = {},
                            onLoadMorePosts = {},
                        )
                    PlacePageSlot(
                        full = false,
                        sheet = { frame ->
                            PlaceSheet(
                                page = currentPage,
                                context = placeContext,
                                actions = actions,
                                stop = placeStop,
                                onStopChange = { placeStop = it },
                                frame = frame,
                                onClosed = closePlace,
                            )
                        },
                        panel = { _ -> },
                    )
                } else {
                    null
                }
            PubkyMapsTheme(darkTheme = false) {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    layers = MapLayersUi(MapLayerChoice.atStart()),
                    placePage = placeSlot ?: collectionSlot,
                ) { Box(Modifier.fillMaxSize()) }
            }
        }
        compose.waitForIdle()
        assertNotNull(harness.linkedPlaces)
        return harness
    }

    private class TestMapLinks(
        private val gate: CompletableDeferred<Unit>? = null,
        private val onRead: (String) -> OpenedLink?,
        private val onOpen: (String) -> OpenedLink?,
    ) : MapLinks {
        override fun read(text: String): OpenedLink? = onRead(text)

        override suspend fun open(
            text: String,
            pinakesServers: List<String>,
        ): OpenedLink? {
            gate?.await()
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

    private class TestPlaceData(
        private val card: PlaceCardInfo? = null,
        private val failAll: Boolean = false,
    ) : PlaceData {
        override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> =
            if (failAll) SourceAnswer.Unreachable else SourceAnswer.Answered(card, "https://pinakes.example")

        override suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>> =
            if (failAll) SourceAnswer.Unreachable else SourceAnswer.Answered(listOfNotNull(card), "https://pinakes.example")

        override suspend fun resolve(uri: String): SourceAnswer<PlaceCardInfo?> =
            if (failAll) SourceAnswer.Unreachable else SourceAnswer.Answered(card, "https://pinakes.example")

        override suspend fun placesIn(
            bbox: GeoBox,
            cursor: String?,
        ): SourceAnswer<MapPlacesPage> = SourceAnswer.Unreachable

        override suspend fun views(
            uris: List<String>,
            viewer: String?,
        ): SourceAnswer<List<ResourceView>> =
            if (failAll) SourceAnswer.Unreachable else SourceAnswer.Answered(emptyList(), "https://nexus.example")

        override suspend fun posts(
            resourceId: String,
            embeds: Boolean,
            skip: Int,
            limit: Int,
        ): SourceAnswer<List<PlacePost>> =
            if (failAll) SourceAnswer.Unreachable else SourceAnswer.Answered(emptyList(), "https://nexus.example")

        override suspend fun people(
            ids: List<String>,
            viewer: String?,
        ): SourceAnswer<List<PlacePerson>> =
            if (failAll) SourceAnswer.Unreachable else SourceAnswer.Answered(emptyList(), "https://nexus.example")
    }
}
