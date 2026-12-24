package to.pubky.maps.android

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSocial
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceTag
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.write.OwnPlace
import to.pubky.maps.write.OwnTag

private const val PHONE = "w412dp-h915dp"
private const val SMALL_PHONE = "w360dp-h640dp"
private const val LANDSCAPE_PHONE = "w800dp-h412dp"
private const val TABLET = "w1280dp-h800dp"

/**
 * Inline tagging on the place page: one tap on a tag adds or removes it without a confirmation
 * dialog (Undo in a snackbar), `+ Tag` turns into an inline text field with suggestion chips under
 * it while focused, space/comma/Done adds and keeps the field open, labels normalise silently, and
 * the counter shows only from 16 of 20.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class WriteInteractionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val osm = "https://www.openstreetmap.org/node/270803095"
    private val anna = "w36y3s9xx5s37y6xn3hkam6pz66wui8cwek6swg3x13c6bc1nu8y"
    private val toggled = mutableListOf<String>()
    private var tagCalls = 0
    private var mine by mutableStateOf(emptyList<OwnTag>())
    private var signInToTag by mutableStateOf(false)
    private var stop by mutableStateOf(SheetStop.Half)
    private var inlineTagTrigger by mutableStateOf(0)

    private val page =
        PlacePageState(
            place = PlaceRef(osm, "Conditorei Schober", GeoPoint(47.3722, 8.5446), null, PlaceSource.Map, category = "Café"),
            card =
                PlaceCardInfo(
                    id = "schober",
                    uri = osm,
                    name = "Conditorei Schober",
                    type = "Café",
                    category = "amenity/cafe",
                    address = "Napfgasse 4, 8001 Zürich",
                    lat = 47.3722,
                    lon = 8.5446,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = listOf(osm),
                    collections = 0,
                    facts = mapOf("cuisine" to "coffee_shop;cake"),
                ),
            social =
                PlaceSocial(
                    tags =
                        listOf(
                            PlaceTag("hot-chocolate", 5, listOf(anna), mine = false),
                            PlaceTag("cozy", 2, listOf(anna), mine = false),
                        ),
                    resourceIds = emptyList(),
                    replyCount = 0,
                    embedCount = 0,
                ),
            people = mapOf(anna to PlacePerson(anna, "Anna", null, followed = true)),
            loading = emptySet(),
        )

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = null,
        )

    private fun showPlace(
        initialStop: SheetStop = SheetStop.Half,
        snackbarText: String? = null,
        initialTagEditing: Boolean = false,
        fontScale: Float? = null,
        imeHeight: Dp = 0.dp,
        shownPage: PlacePageState = page,
        withWrites: Boolean = true,
    ) {
        stop = initialStop
        inlineTagTrigger = 0
        compose.setContent {
            val density = LocalDensity.current
            val scaledDensity = fontScale?.let { Density(density.density, fontScale = it) } ?: density
            val host = remember { SnackbarHostState() }
            if (snackbarText != null) {
                LaunchedEffect(snackbarText) { host.showSnackbar(snackbarText, "Undo") }
            }
            val dark = isSystemInDarkTheme()
            val actions =
                PlacePageActions(
                    onClose = {},
                    onShare = null,
                    openIn = emptyList(),
                    onOpenIn = {},
                    onOpenLink = {},
                    onLoadMorePosts = {},
                    writes =
                        if (withWrites) {
                            PlaceWriteActions(
                                own = OwnPlace.None.copy(tags = mine),
                                viewer = "8pinxsr5ctu1ou5ruzomw4fiz4fe1jybsr6o9dnb8jxcc7bpc3wo",
                                onToggleSave = {},
                                onTag = { tagCalls++ },
                                signInToTag = signInToTag,
                                onToggleTag = { label ->
                                    toggled += label
                                    mine =
                                        if (mine.any { it.label == label }) {
                                            mine.filterNot { it.label == label }
                                        } else {
                                            mine + OwnTag(osm, label, pending = true)
                                        }
                                },
                                onPost = {},
                                onPhoto = {},
                                onAddToList = {},
                            )
                        } else {
                            null
                        },
                )
            CompositionLocalProvider(LocalDensity provides scaledDensity) {
                PubkyMapsTheme {
                    MapScreen(
                        attribution =
                            ServerDefaults.lists
                                .mapStyles(darkTheme = dark)
                                .first()
                                .attribution,
                        mapUnavailable = false,
                        onRetryMap = {},
                        onMyLocation = {},
                        onOpenSettings = {},
                        snackbarHostState = host,
                        placePage =
                            PlacePageSlot(
                                full = stop == SheetStop.Full,
                                sheet = { frame ->
                                    PlaceSheet(
                                        shownPage,
                                        context,
                                        actions,
                                        stop,
                                        { stop = it },
                                        frame,
                                        initialTagEditing = initialTagEditing,
                                        inlineTagTrigger = inlineTagTrigger,
                                    )
                                },
                                panel = { modifier ->
                                    PlacePanel(
                                        shownPage,
                                        context,
                                        actions,
                                        modifier,
                                        initialTagEditing = initialTagEditing,
                                        inlineTagTrigger = inlineTagTrigger,
                                    )
                                },
                            ),
                    ) {
                        Box(Modifier.fillMaxSize().background(placeholderMapColor(dark)))
                    }
                }
            }
        }
        dispatchIme(imeHeight)
    }

    private fun dispatchIme(imeHeight: Dp) {
        if (imeHeight > 0.dp) {
            val px = (imeHeight.value * compose.activity.resources.displayMetrics.density).toInt()
            val insets = WindowInsetsCompat.Builder().setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, px)).build()
            ViewCompat.dispatchApplyWindowInsets(compose.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0), insets)
        }
        compose.waitForIdle()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun oneTapAddsAndSecondTapRemovesWithoutAConfirmDialog() {
        showPlace()
        compose.onNodeWithText("hot-chocolate").performClick()
        compose.onNodeWithText("Tags are public").assertDoesNotExist()
        assertEquals(listOf("hot-chocolate"), toggled)

        compose.onNodeWithText("hot-chocolate").performClick()
        assertEquals(listOf("hot-chocolate", "hot-chocolate"), toggled)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun plusTagOpensFieldInPlaceWithSuggestionsAndStaysOpenOnSubmit() {
        showPlace(initialStop = SheetStop.Half)
        compose.onNodeWithContentDescription("Add tag").performClick()
        compose.waitForIdle()

        // Raises the phone sheet above the keyboard and focuses the inline field.
        assertEquals(SheetStop.Full, stop)
        compose.onNodeWithContentDescription("Add tag").assert(isFocused())
        // Suggestion chips appear while focused (3-6 suggestions: hot-chocolate, cozy, cafe, coffee-shop, cake).
        compose.onNodeWithText("cafe").assertExists()
        compose.onNodeWithText("coffee-shop").assertExists()

        // One tap on a suggestion tags it and keeps the field open & focused.
        compose.onNodeWithText("cafe").performClick()
        compose.waitForIdle()
        assertEquals(listOf("cafe"), toggled)
        compose.onNodeWithContentDescription("Add tag").assert(isFocused())

        // Typing normalises silently on space/comma/Done; no "Tagged as" or counter under 16 chars.
        compose.onNodeWithContentDescription("Add tag").performTextInput("Café crème")
        compose.onNodeWithText("Tagged as", substring = true).assertDoesNotExist()
        compose.onNodeWithText("/ 20", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Add tag").performImeAction()
        compose.waitForIdle()
        assertEquals(listOf("cafe", "cafe-creme"), toggled)
        compose.onNodeWithContentDescription("Add tag").assert(isFocused())

        // Space submits and keeps the field open.
        compose.onNodeWithContentDescription("Add tag").performTextInput("terrace ")
        compose.waitForIdle()
        assertEquals(listOf("cafe", "cafe-creme", "terrace"), toggled)
        compose.onNodeWithContentDescription("Add tag").assert(isFocused())

        // Counter appears from 16 of 20.
        compose.onNodeWithContentDescription("Add tag").performTextInput("1234567890123456")
        compose.onNodeWithText("16\u00A0/\u00A020").assertExists()
        compose.onNodeWithContentDescription("Close tag input", substring = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Clear tag").performClick()

        // Error shows only when nothing usable is left.
        compose.onNodeWithContentDescription("Add tag").performTextInput(":,")
        compose.onNodeWithText("Type a word for the tag.").assertExists()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun signedOutPlusTagAsksForSignInWithoutOpeningTheField() {
        signInToTag = true
        showPlace()
        compose.onNodeWithContentDescription("Add tag").performClick()
        assertEquals(1, tagCalls)
        compose.onAllNodesWithText("cafe").assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun loweringSheetToLowestClearsInlineTagEditing() {
        showPlace(initialStop = SheetStop.Half)
        compose.onNodeWithContentDescription("Add tag").performClick()
        compose.waitForIdle()
        assertEquals(SheetStop.Full, stop)
        compose.onNodeWithText("cafe").assertExists()

        // Lowering the sheet back to Lowest clears inline editing so it does not stay active while hidden.
        stop = SheetStop.Lowest
        compose.waitForIdle()
        stop = SheetStop.Half
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Add tag").assertExists()
        compose.onAllNodesWithText("cafe").assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun shortTagAndSuggestionChipsKeepAtLeast48DpTouchTargets() {
        mine = listOf(OwnTag(osm, "a", pending = false))
        showPlace(initialStop = SheetStop.Half)
        val shortChip = compose.onNodeWithText("a").fetchSemanticsNode().touchBoundsInRoot
        assertEquals(true, shortChip.width >= 48f && shortChip.height >= 48f)

        compose.onNodeWithContentDescription("Add tag").performClick()
        compose.waitForIdle()
        val suggestion = compose.onNodeWithText("cafe").fetchSemanticsNode().touchBoundsInRoot
        assertEquals(true, suggestion.width >= 48f && suggestion.height >= 48f)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun initialTagEditingAndPostSignInTriggerKeepTheInlineFieldOpen() {
        showPlace(initialStop = SheetStop.Full, initialTagEditing = true)
        compose.waitForIdle()
        compose.onNodeWithText("cafe").assertExists()

        // Field itself spans at least 48 dp vertically for touch.
        val fieldBounds = compose.onNodeWithContentDescription("Add tag").fetchSemanticsNode().touchBoundsInRoot
        assertEquals(true, fieldBounds.height >= 48f)

        compose.onNodeWithContentDescription("Close tag input").performClick()
        compose.waitForIdle()
        compose.onAllNodesWithText("cafe").assertCountEquals(0)

        inlineTagTrigger++
        compose.waitForIdle()
        compose.onNodeWithText("cafe").assertExists()

        // Closing after the trigger must not re-open if the sheet is lowered or recomposed with the same trigger.
        compose.onNodeWithContentDescription("Close tag input").performClick()
        compose.waitForIdle()
        stop = SheetStop.Half
        compose.waitForIdle()
        compose.onAllNodesWithText("cafe").assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun longPressingATagChipShowsWhoTaggedIt() {
        mine = listOf(OwnTag(osm, "terrace", pending = true))
        showPlace()
        compose.onNodeWithText("hot-chocolate").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText("Anna").assertExists()
        compose.onNodeWithText("and 4 others").assertExists()
        compose.onNodeWithText("hot-chocolate").performClick()

        compose.onNodeWithText("terrace").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText("You").assertExists()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun signedOutTagChipLongPressShowsWhoTaggedItAndKeepsTalkBackAction() {
        showPlace(withWrites = false)
        val node = compose.onNodeWithText("hot-chocolate").fetchSemanticsNode()
        assertEquals("See who tagged", node.config.getOrNull(SemanticsActions.OnLongClick)?.label)
        assertEquals(listOf("See who tagged"), node.config.getOrNull(SemanticsActions.CustomActions)?.map { it.label })

        compose.onNodeWithText("hot-chocolate").performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText("Anna").assertExists()
        compose.onNodeWithText("and 4 others").assertExists()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun shortPlacePhoneImeRisesAboveKeyboard() {
        val shortPage = page.copy(card = null)
        val imeHeight = 300.dp
        showPlace(
            initialStop = SheetStop.Half,
            shownPage = shortPage,
        )
        compose.onNodeWithContentDescription("Add tag").performClick()
        compose.waitForIdle()
        dispatchIme(imeHeight)
        compose.onNodeWithContentDescription("Add tag").performTextInput("1234567890123456")
        compose.waitForIdle()

        val keyboardTop = compose.onRoot().getUnclippedBoundsInRoot().bottom - imeHeight
        val field = compose.onNodeWithContentDescription("Add tag").getBoundsInRoot()
        assertTrue("Short place tag field bottom ${field.bottom} <= keyboard top $keyboardTop", field.bottom <= keyboardTop)
        val counter = compose.onNodeWithText("16\u00A0/\u00A020").getBoundsInRoot()
        assertTrue("Short place counter bottom ${counter.bottom} <= keyboard top $keyboardTop", counter.bottom <= keyboardTop)
        val suggestion = compose.onNodeWithText("cafe").getBoundsInRoot()
        assertTrue("Short place suggestion bottom ${suggestion.bottom} <= keyboard top $keyboardTop", suggestion.bottom <= keyboardTop)
    }

    private fun assertAboveKeyboard(
        imeHeight: Dp,
        snackbarText: String = "Tagged “cozy”.",
        checkSuggestionsAndCounter: Boolean = true,
    ) {
        val keyboardTop = compose.onRoot().getUnclippedBoundsInRoot().bottom - imeHeight
        val undo = compose.onNodeWithText("Undo").getBoundsInRoot()
        assertTrue("Undo snackbar bottom ${undo.bottom} <= keyboard top $keyboardTop", undo.bottom <= keyboardTop)
        val snackbar = compose.onNodeWithText(snackbarText).getBoundsInRoot()
        assertTrue("Snackbar bottom ${snackbar.bottom} <= keyboard top $keyboardTop", snackbar.bottom <= keyboardTop)

        if (checkSuggestionsAndCounter) {
            val field = compose.onNodeWithContentDescription("Add tag").getBoundsInRoot()
            assertTrue("Tag field bottom ${field.bottom} <= keyboard top $keyboardTop", field.bottom <= keyboardTop)
            val counter = compose.onNodeWithText("16\u00A0/\u00A020").getBoundsInRoot()
            assertTrue("Counter bottom ${counter.bottom} <= keyboard top $keyboardTop", counter.bottom <= keyboardTop)
            val suggestion = compose.onNodeWithText("cake").getBoundsInRoot()
            assertTrue("Last suggestion bottom ${suggestion.bottom} <= keyboard top $keyboardTop", suggestion.bottom <= keyboardTop)
        }
    }

    @Test
    @Config(qualifiers = "$SMALL_PHONE-notnight-mdpi")
    fun phoneImeKeepsSnackbarFieldCounterAndSuggestionsAboveKeyboard() {
        val imeHeight = 280.dp
        mine = listOf(OwnTag(osm, "cozy", pending = true))
        showPlace(
            initialStop = SheetStop.Full,
            snackbarText = "Tagged “cozy”.",
            initialTagEditing = true,
            imeHeight = imeHeight,
        )
        compose.onNodeWithContentDescription("Add tag").performTextInput("1234567890123456")
        compose.waitForIdle()
        assertAboveKeyboard(imeHeight)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun largeFontPhoneImeKeepsSnackbarFieldCounterAndSuggestionsAboveKeyboard() {
        val imeHeight = 280.dp
        mine = listOf(OwnTag(osm, "cozy", pending = true))
        val firstTag = "Tagged “cozy”. Public: anyone can read it and see that it is yours."
        showPlace(
            initialStop = SheetStop.Full,
            snackbarText = firstTag,
            initialTagEditing = true,
            fontScale = 2f,
            imeHeight = imeHeight,
        )
        compose.onNodeWithContentDescription("Add tag").performTextInput("1234567890123456")
        compose.waitForIdle()
        assertAboveKeyboard(imeHeight, snackbarText = firstTag)
    }

    @Test
    @Config(qualifiers = "$TABLET-notnight-mdpi")
    fun tabletPanelImeKeepsSnackbarFieldCounterAndSuggestionsAboveKeyboard() {
        val imeHeight = 300.dp
        mine = listOf(OwnTag(osm, "cozy", pending = true))
        showPlace(
            initialStop = SheetStop.Full,
            snackbarText = "Tagged “cozy”.",
            initialTagEditing = true,
            fontScale = 2f,
            imeHeight = imeHeight,
        )
        compose.onNodeWithContentDescription("Add tag").performTextInput("1234567890123456")
        compose.waitForIdle()
        assertAboveKeyboard(imeHeight)
    }

    @Test
    @Config(qualifiers = "$LANDSCAPE_PHONE-notnight-mdpi")
    fun landscapePanelImeKeepsFieldAndSnackbarAboveKeyboard() {
        val imeHeight = 180.dp
        mine = listOf(OwnTag(osm, "cozy", pending = true))
        showPlace(
            initialStop = SheetStop.Full,
            snackbarText = "Tagged “cozy”.",
            initialTagEditing = true,
            imeHeight = imeHeight,
        )
        compose.waitForIdle()
        val keyboardTop = compose.onRoot().getUnclippedBoundsInRoot().bottom - imeHeight
        val snackbar = compose.onNodeWithText("Tagged “cozy”.").getBoundsInRoot()
        assertTrue("Snackbar bottom ${snackbar.bottom} <= keyboard top $keyboardTop", snackbar.bottom <= keyboardTop)
        val field = compose.onNodeWithContentDescription("Add tag").getBoundsInRoot()
        assertTrue("Tag field bottom ${field.bottom} <= keyboard top $keyboardTop", field.bottom <= keyboardTop)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun halfSheetSnackbarStaysAboveKeyboard() {
        val imeHeight = 320.dp
        mine = listOf(OwnTag(osm, "cozy", pending = true))
        showPlace(
            initialStop = SheetStop.Half,
            snackbarText = "Tagged “cozy”.",
            imeHeight = imeHeight,
        )
        assertAboveKeyboard(imeHeight, checkSuggestionsAndCounter = false)
    }

    @Test
    @Config(qualifiers = "$SMALL_PHONE-notnight-mdpi")
    fun tappingPlusTagThenOpeningKeyboardScrollsFieldAndSuggestionsIntoView() {
        showPlace(initialStop = SheetStop.Half)
        compose.onNodeWithContentDescription("Add tag").performClick()
        compose.waitForIdle()
        assertEquals(SheetStop.Full, stop)

        val imeHeight = 280.dp
        dispatchIme(imeHeight)
        compose.onNodeWithContentDescription("Add tag").performTextInput("1234567890123456")
        compose.waitForIdle()

        val keyboardTop = compose.onRoot().getUnclippedBoundsInRoot().bottom - imeHeight
        val field = compose.onNodeWithContentDescription("Add tag").getBoundsInRoot()
        assertTrue("Tag field bottom ${field.bottom} <= keyboard top $keyboardTop", field.bottom <= keyboardTop)
        val counter = compose.onNodeWithText("16\u00A0/\u00A020").getBoundsInRoot()
        assertTrue("Counter bottom ${counter.bottom} <= keyboard top $keyboardTop", counter.bottom <= keyboardTop)
        val suggestion = compose.onNodeWithText("cake").getBoundsInRoot()
        assertTrue("Last suggestion bottom ${suggestion.bottom} <= keyboard top $keyboardTop", suggestion.bottom <= keyboardTop)
    }

    private fun placeTagUndo(
        name: String,
        snackbarText: String = "Tagged “cozy”.",
        fontScale: Float? = null,
        aboveHeader: Boolean = true,
    ) {
        mine = listOf(OwnTag(osm, "cozy", pending = true))
        showPlace(initialStop = SheetStop.Half, snackbarText = snackbarText, fontScale = fontScale)
        compose.onNodeWithText(snackbarText).assertExists()
        val root = compose.onRoot().getUnclippedBoundsInRoot()
        val undo = compose.onNodeWithText("Undo").getBoundsInRoot()
        assertTrue("Undo stays inside width (${undo.right} <= ${root.right})", undo.right <= root.right)
        if (aboveHeader) {
            val headerTop = compose.onNodeWithText("Conditorei Schober").getBoundsInRoot().top
            assertTrue("Snackbar (${undo.bottom}) stays above the place name ($headerTop)", undo.bottom <= headerTop)
        }
        captureScreenRoboImage("screenshots/$name.png")
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun tagUndoPhoneLight() = placeTagUndo("write-place-tag-undo-phone-light")

    @Test
    @Config(qualifiers = "$PHONE-night-mdpi")
    fun tagUndoPhoneDark() = placeTagUndo("write-place-tag-undo-phone-dark")

    @Test
    @Config(qualifiers = "$TABLET-notnight-mdpi")
    fun tagUndoTabletLight() = placeTagUndo("write-place-tag-undo-tablet-light", aboveHeader = false)

    @Test
    @Config(qualifiers = "$TABLET-night-mdpi")
    fun tagUndoTabletDark() = placeTagUndo("write-place-tag-undo-tablet-dark", aboveHeader = false)

    @Test
    @Config(qualifiers = "$SMALL_PHONE-notnight-mdpi")
    fun tagUndoFirstLargeFontSmallPhoneLight() =
        placeTagUndo(
            "write-place-tag-undo-first-large-font-smallphone-light",
            snackbarText = "Tagged “cozy”. Public: anyone can read it and see that it is yours.",
            fontScale = 2f,
        )

    @Test
    @Config(qualifiers = "$SMALL_PHONE-night-mdpi")
    fun tagUndoFirstLargeFontSmallPhoneDark() =
        placeTagUndo(
            "write-place-tag-undo-first-large-font-smallphone-dark",
            snackbarText = "Tagged “cozy”. Public: anyone can read it and see that it is yours.",
            fontScale = 2f,
        )
}
