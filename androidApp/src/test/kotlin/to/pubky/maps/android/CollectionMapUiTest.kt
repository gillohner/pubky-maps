package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.CollectionMapPlace
import to.pubky.maps.map.CollectionPanel
import to.pubky.maps.map.CollectionSheet
import to.pubky.maps.map.NO_COLLECTION_LOCATION_TEXT
import to.pubky.maps.map.ShownCollection
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetFrame
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.write.Kept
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
}
