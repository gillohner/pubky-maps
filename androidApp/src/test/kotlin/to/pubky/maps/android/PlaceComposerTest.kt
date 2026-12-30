package to.pubky.maps.android

import android.view.ViewGroup
import androidx.activity.ComponentActivity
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSocial
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceTag
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.Space
import to.pubky.maps.write.ALT_MAX
import to.pubky.maps.write.FoundChoices
import to.pubky.maps.write.OwnPlace
import to.pubky.maps.write.POST_COUNT_FROM
import to.pubky.maps.write.POST_MAX
import to.pubky.maps.write.PhotoInput
import to.pubky.maps.write.PhotoLaunchers
import to.pubky.maps.write.PhotoResult
import to.pubky.maps.write.PlaceComposerDraft
import to.pubky.maps.write.PlaceComposerSheet
import to.pubky.maps.write.PlaceComposerState
import to.pubky.maps.write.PreparedPhoto
import to.pubky.maps.write.TypedForm
import to.pubky.maps.write.TypedKind
import to.pubky.maps.write.TypedPostPage
import to.pubky.maps.write.WriteTarget
import to.pubky.maps.write.rememberPlaceComposerState

private const val COMPOSER_PHONE = "w412dp-h915dp"
private const val COMPOSER_SMALL_PHONE = "w360dp-h640dp"
private const val COMPOSER_SPLIT_PHONE = "w280dp-h780dp"
private const val COMPOSER_TABLET = "w1280dp-h800dp"

/**
 * The unified composer bottom sheet over the place page: one text field, `Add photos` with
 * multi-photo thumbnails (`X` and optional `Alt` badges), star ratings shown only when
 * experimental typed posts are on, draft preserved when swiped away, TalkBack labels & 48 dp touch
 * targets, and keyboard-open (`WindowInsets.ime`) layout keeping the composer usable and the place
 * visible behind the scrim.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class PlaceComposerTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val osm = "https://www.openstreetmap.org/node/270803095"
    private val anna = "w36y3s9xx5s37y6xn3hkam6pz66wui8cwek6swg3x13c6bc1nu8y"
    private val samplePhoto =
        PreparedPhoto(
            bytes = ByteArray(0),
            mimeType = "image/jpeg",
            width = 4,
            height = 3,
            keptLocation = false,
            removedLocation = false,
        )

    private var visible by mutableStateOf(true)
    private var draft by mutableStateOf(PlaceComposerDraft())
    private var typedPostsState by mutableStateOf(false)
    private var grantState by mutableStateOf(TypedPostsGrant.Allowed)
    private var maxPhotosState by mutableStateOf<Int?>(null)
    private var publicExplainedState by mutableStateOf(true)
    private var fontScaleState by mutableStateOf<Float?>(null)
    private var postQueued by mutableStateOf(true)
    private var hasCameraState by mutableStateOf(true)
    private var stop by mutableStateOf(SheetStop.Full)
    private var postedCount = 0
    private var chosenCalls = 0
    private var takeCalls = 0
    private var signInAgainCalls = 0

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
                    description = "Historic café in Zürich's old town.",
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = listOf(osm),
                    collections = 1,
                    facts = emptyMap(),
                ),
            social =
                PlaceSocial(
                    tags = listOf(PlaceTag("hot-chocolate", 5, listOf(anna), mine = false)),
                    resourceIds = emptyList(),
                    replyCount = 1,
                    embedCount = 0,
                ),
            people = mapOf(anna to PlacePerson(anna, "Anna", null, followed = true)),
            posts =
                listOf(
                    PlacePost(
                        "pubky://$anna/pub/social/v1/posts/A",
                        anna,
                        "note",
                        "The best hot chocolate in the old town.",
                        1_795_545_000_000,
                        emptyList(),
                    ),
                ),
            loading = emptySet(),
        )

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = "850 m",
        )

    private val postButton = hasText("Post") and hasClickAction()
    private val inError = SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)

    private fun showComposer(
        initialVisible: Boolean = true,
        initialDraft: PlaceComposerDraft = PlaceComposerDraft(),
        typedPosts: Boolean = false,
        grant: TypedPostsGrant = TypedPostsGrant.Allowed,
        maxPhotos: Int? = null,
        hasCamera: Boolean = true,
        focusOnOpen: Boolean = true,
        fontScale: Float? = null,
        imeHeight: Dp = 0.dp,
        snackbarText: String? = null,
        publicExplained: Boolean = true,
    ) {
        visible = initialVisible
        draft = initialDraft
        typedPostsState = typedPosts
        grantState = grant
        maxPhotosState = maxPhotos
        publicExplainedState = publicExplained
        fontScaleState = fontScale
        postQueued = true
        hasCameraState = hasCamera
        stop = SheetStop.Full
        postedCount = 0
        chosenCalls = 0
        takeCalls = 0
        signInAgainCalls = 0
        compose.setContent {
            val density = LocalDensity.current
            val scaledDensity = fontScaleState?.let { Density(density.density, fontScale = it) } ?: density
            val host = remember { SnackbarHostState() }
            if (snackbarText != null) {
                LaunchedEffect(snackbarText) { host.showSnackbar(snackbarText) }
            }
            val actions =
                PlacePageActions(
                    onClose = {},
                    onShare = null,
                    openIn = emptyList(),
                    onOpenIn = {},
                    onOpenLink = {},
                    onLoadMorePosts = {},
                    writes =
                        PlaceWriteActions(
                            own = OwnPlace.None,
                            viewer = "8pinxsr5ctu1ou5ruzomw4fiz4fe1jybsr6o9dnb8jxcc7bpc3wo",
                            onToggleSave = {},
                            onTag = {},
                            onToggleTag = {},
                            onPost = { visible = true },
                            onPhoto = { visible = true },
                            onAddToList = {},
                        ),
                )
            CompositionLocalProvider(LocalDensity provides scaledDensity) {
                PubkyMapsTheme {
                    PlaceholderMap(
                        snackbarHostState = host,
                        placePage =
                            PlacePageSlot(
                                full = stop == SheetStop.Full,
                                sheet = { frame -> PlaceSheet(page, context, actions, stop, { stop = it }, frame) },
                                panel = { modifier -> PlacePanel(page, context, actions, modifier) },
                                composerOpen = visible,
                                composer = { snackbars ->
                                    PlaceComposerSheet(
                                        visible = visible,
                                        placeName = page.place.name,
                                        draft = draft,
                                        onTextChange = { draft = draft.copy(text = it, error = null) },
                                        onRatingChange = { draft = draft.copy(rating = it) },
                                        onChoosePhotos = { chosenCalls++ },
                                        onTakePhoto = if (hasCameraState) ({ takeCalls++ }) else null,
                                        onRemovePhoto = { id -> draft = draft.withoutPhoto(id) },
                                        onAltChange = { id, alt -> draft = draft.withAlt(id, alt) },
                                        onPost = {
                                            postedCount++
                                            visible = false
                                            if (postQueued) {
                                                draft = PlaceComposerDraft()
                                            } else {
                                                visible = true
                                            }
                                        },
                                        onClose = { visible = false },
                                        typedPosts = typedPostsState,
                                        grant = grantState,
                                        maxPhotos = maxPhotosState,
                                        onSignInAgain = { signInAgainCalls++ },
                                        focusOnOpen = focusOnOpen,
                                        publicExplained = publicExplainedState,
                                        snackbars = snackbars,
                                    )
                                },
                            ),
                        showMapLabel = false,
                    )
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
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun starsShowOnlyWhenTypedPostsOnAndTapTogglesSelection() {
        showComposer(typedPosts = false)
        compose.onNodeWithContentDescription("1 star").assertDoesNotExist()
        compose.onNodeWithContentDescription("5 stars").assertDoesNotExist()

        typedPostsState = true
        compose.waitForIdle()
        compose.onNodeWithContentDescription("1 star").assertExists()
        compose.onNodeWithContentDescription("5 stars").assertExists()
        compose.onNode(postButton).assertIsNotEnabled()

        compose.onNodeWithContentDescription("4 stars").performClick()
        compose.waitForIdle()
        assertEquals(8, draft.rating)
        compose.onNode(postButton).assertIsEnabled()

        // Second tap sets the half star; third tap clears the rating.
        compose.onNodeWithContentDescription("4 stars").performClick()
        compose.waitForIdle()
        assertEquals(7, draft.rating)
        compose.onNode(postButton).assertIsEnabled()

        compose.onNodeWithContentDescription("4 stars").performClick()
        compose.waitForIdle()
        assertEquals(0, draft.rating)
        compose.onNode(postButton).assertIsNotEnabled()
    }

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun socialRatingsStayEnabledWhenMapsFolderIsNotGranted() {
        showComposer(typedPosts = true, grant = TypedPostsGrant.NotAllowed)
        compose.onNodeWithContentDescription("3 stars").performClick()
        compose.waitForIdle()
        assertEquals(6, draft.rating)
        compose.onNode(postButton).assertIsEnabled()
    }

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun textCounterStaysHiddenUntilNearLimitThenTurnsErrorPastLimit() {
        val threshold = POST_MAX - POST_COUNT_FROM
        showComposer(initialDraft = PlaceComposerDraft(text = "a".repeat(threshold - 1)))
        compose.onNodeWithText("${threshold - 1}\u00A0/\u00A0$POST_MAX").assertDoesNotExist()
        compose.onNode(postButton).assertIsEnabled()

        compose.onNode(hasSetTextAction()).performTextInput("b")
        compose.onNodeWithText("$threshold\u00A0/\u00A0$POST_MAX").assertExists()
        compose.onNode(hasSetTextAction() and inError.not()).assertExists()

        draft = PlaceComposerDraft(text = "a".repeat(POST_MAX))
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput("!")
        compose.onNodeWithText("${POST_MAX + 1}\u00A0/\u00A0$POST_MAX").assertExists()
        compose.onNode(hasSetTextAction() and inError).assertExists()
        compose.onNode(postButton).assertIsNotEnabled()
    }

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun addPhotosMenuOffersGalleryAndCameraOrDirectlyChoosesWithoutCamera() {
        showComposer(hasCamera = true)
        compose.onNodeWithText("Add photos").performClick()
        compose.onNodeWithText("Choose photos").performClick()
        assertEquals(1, chosenCalls)
        compose.onNodeWithText("Add photos").performClick()
        compose.onNodeWithText("Take a photo").performClick()
        assertEquals(1, takeCalls)

        hasCameraState = false
        compose.waitForIdle()
        compose.onNodeWithText("Add photos").performClick()
        assertEquals(2, chosenCalls)
        compose.onNodeWithText("Choose photos").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun thumbnailsSupportRemoveAndOptionalAltWithoutRequiredField() {
        val twoPhotos = PlaceComposerDraft().withPhotos(listOf(samplePhoto, samplePhoto))
        showComposer(initialDraft = twoPhotos)

        // Alt field is not shown until the user taps Alt on a thumbnail.
        compose.onNodeWithText("Alt text for photo 1 (optional)").assertDoesNotExist()
        compose.onAllNodesWithText("Alt").assertCountEquals(2)
        compose.onNode(postButton).assertIsEnabled()

        // Tap Alt on photo 2 to open optional alt text field.
        compose.onAllNodesWithText("Alt")[1].performClick()
        compose.onNodeWithText("Alt text for photo 2 (optional)").assertExists()
        compose.onNodeWithText("Alt text for photo 2 (optional)").performTextInput("Hot chocolate")
        assertEquals("Hot chocolate", draft.photos[1].alt)
        compose.onNodeWithContentDescription("Done").performClick()
        compose.onNodeWithText("Alt text for photo 2 (optional)").assertDoesNotExist()

        // Remove photo 1 via its X button.
        compose.onNodeWithContentDescription("Remove photo 1").performClick()
        assertEquals(1, draft.photos.size)
        assertEquals("Hot chocolate", draft.photos.single().alt)

        // Alt past ALT_MAX shows error and disables Post.
        draft = draft.withAlt(draft.photos.single().id, "x".repeat(ALT_MAX + 1))
        compose.waitForIdle()
        compose.onNode(postButton).assertIsNotEnabled()
        compose.onNodeWithText("${ALT_MAX + 1}\u00A0/\u00A0$ALT_MAX").assertExists()
    }

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun swipingSheetAwayKeepsDraftAndReopeningRestoresIt() {
        showComposer(
            initialDraft = PlaceComposerDraft(text = "Great cake").withPhotos(listOf(samplePhoto)),
            typedPosts = true,
            focusOnOpen = false,
        )
        compose.onNodeWithContentDescription("5 stars").performClick()
        compose.waitForIdle()

        compose.onNodeWithContentDescription("Drag handle").performTouchInput { swipeDown(centerY, centerY + 300f, durationMillis = 200) }
        compose.waitForIdle()
        assertFalse("sheet closed after swipe down", visible)
        assertEquals("Great cake", draft.text)
        assertEquals(10, draft.rating)
        assertEquals(1, draft.photos.size)

        // Reopen composer: draft is still there.
        visible = true
        compose.waitForIdle()
        compose.onNodeWithText("Great cake").assertExists()
        compose.onNode(postButton).performClick()
        assertEquals(1, postedCount)
        assertFalse(visible)
        assertTrue(draft.text.isEmpty())
        assertTrue(draft.photos.isEmpty())
        assertEquals(0, draft.rating)
    }

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun allTargetsAreAtLeast48DpAndMeetTalkBack() {
        val withPhoto = PlaceComposerDraft(text = "Nice").withPhotos(listOf(samplePhoto))
        showComposer(initialDraft = withPhoto, typedPosts = true)

        val iconTargets =
            listOf(
                compose.onNodeWithContentDescription("1 star"),
                compose.onNodeWithContentDescription("5 stars"),
                compose.onNodeWithContentDescription("Remove photo 1"),
                compose.onNodeWithText("Alt"),
            )
        iconTargets.forEach { node ->
            val bounds = node.getUnclippedBoundsInRoot()
            assertTrue("width ${bounds.right - bounds.left} >= 48.dp", bounds.right - bounds.left >= 47.5.dp)
            assertTrue("height ${bounds.bottom - bounds.top} >= 48.dp", bounds.bottom - bounds.top >= 47.5.dp)
        }
        val addPhotos = compose.onNodeWithText("Add photos").getUnclippedBoundsInRoot()
        assertTrue("Add photos width ${addPhotos.right - addPhotos.left} >= 48.dp", addPhotos.right - addPhotos.left >= 47.5.dp)
        val post = compose.onNode(postButton).getUnclippedBoundsInRoot()
        assertTrue("Post width ${post.right - post.left} >= 48.dp", post.right - post.left >= 47.5.dp)
        compose.onNodeWithContentDescription("Posts are public").assertExists()
        assertTrue(
            compose
                .onNode(hasSetTextAction())
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.Focused) == true ||
                runCatching {
                    compose.onNode(isFocused()).fetchSemanticsNode()
                    true
                }.getOrDefault(false),
        )
    }

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun addPhotosStaysOnOneLineAt200PercentFont() {
        showComposer(fontScale = 2f)
        val layouts = mutableListOf<TextLayoutResult>()
        compose
            .onNodeWithText("Add photos", useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        assertEquals(1, layouts.single().lineCount)
    }

    @Test
    @Config(qualifiers = "$COMPOSER_SMALL_PHONE-notnight-mdpi")
    fun smallPhoneImeKeepsFieldAddPhotosAndPostAboveKeyboard() {
        val imeHeight = 260.dp
        val withPhoto = PlaceComposerDraft(text = "Cosy").withPhotos(listOf(samplePhoto))
        showComposer(initialDraft = withPhoto, typedPosts = false, imeHeight = imeHeight)

        val keyboardTop = compose.onRoot().getUnclippedBoundsInRoot().bottom - imeHeight
        val postBounds = compose.onNode(postButton).getBoundsInRoot()
        val fieldBounds = compose.onNode(hasSetTextAction()).getBoundsInRoot()
        val addPhotosBounds = compose.onNodeWithText("Add photos").getBoundsInRoot()
        assertTrue("Post bottom ${postBounds.bottom} <= keyboard top $keyboardTop", postBounds.bottom <= keyboardTop)
        assertTrue("Field bottom ${fieldBounds.bottom} <= keyboard top $keyboardTop", fieldBounds.bottom <= keyboardTop)
        assertTrue("Add photos bottom ${addPhotosBounds.bottom} <= keyboard top $keyboardTop", addPhotosBounds.bottom <= keyboardTop)
    }

    /**
     * The keyboard slides in while the sheet still rises, 10 frames after it opened, as on a phone with animations
     * on: the field is then scrolled into view on a sheet that is not at its stop yet.
     */
    private fun slideKeyboardInUnder(
        draft: PlaceComposerDraft,
        fontScale: Float? = null,
    ) {
        val imeHeight = 280
        compose.mainClock.autoAdvance = false
        showComposer(initialDraft = draft, typedPosts = true, fontScale = fontScale)
        repeat(10) { compose.mainClock.advanceTimeByFrame() }
        for (shown in 0..imeHeight step 20) {
            dispatchIme(shown.dp)
            compose.mainClock.advanceTimeByFrame()
        }
        compose.mainClock.advanceTimeBy(3_000)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val keyboardTop = compose.onRoot().getUnclippedBoundsInRoot().bottom - imeHeight.dp
        val field = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        assertTrue("Field $field over the keyboard's top $keyboardTop", field.bottom <= keyboardTop)
        val post = compose.onNode(postButton).getUnclippedBoundsInRoot()
        assertTrue("Post $post over the field $field", post.bottom <= field.top)
        val star = compose.onNodeWithContentDescription("5 stars").getUnclippedBoundsInRoot()
        assertTrue("Stars $star over the field $field", star.bottom <= field.top)
    }

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun aKeyboardThatSlidesInLiftsTheComposerOverIt() = slideKeyboardInUnder(PlaceComposerDraft())

    @Test
    @Config(qualifiers = "$COMPOSER_SMALL_PHONE-notnight-mdpi")
    fun onASmallPhoneAKeyboardThatSlidesInLiftsTheComposerOverIt() = slideKeyboardInUnder(PlaceComposerDraft(text = "Cosy"))

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun atTheLargestFontAKeyboardThatSlidesInLiftsTheComposerOverIt() = slideKeyboardInUnder(PlaceComposerDraft(), fontScale = 2f)

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun phoneImeKeepsPlaceHeaderVisibleAboveComposer() {
        val imeHeight = 280.dp
        val twoPhotos = PlaceComposerDraft(text = "Cosy").withPhotos(listOf(samplePhoto, samplePhoto))
        showComposer(initialDraft = twoPhotos, typedPosts = true, imeHeight = imeHeight)

        val keyboardTop = compose.onRoot().getUnclippedBoundsInRoot().bottom - imeHeight
        val postBounds = compose.onNode(postButton).getBoundsInRoot()
        val addPhotosBounds = compose.onNodeWithText("Add photos").getBoundsInRoot()
        assertTrue("Post bottom ${postBounds.bottom} <= keyboard top $keyboardTop", postBounds.bottom <= keyboardTop)
        assertTrue("Add photos bottom ${addPhotosBounds.bottom} <= keyboard top $keyboardTop", addPhotosBounds.bottom <= keyboardTop)
        val handleTop = compose.onNodeWithContentDescription("Drag handle").getBoundsInRoot().top
        assertTrue("Composer sheet top $handleTop > 100.dp so place remains visible above", handleTop > 100.dp)
    }

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun largeFontPhoneImeKeepsComposerAboveKeyboardAndAltScrollsIntoView() {
        val imeHeight = 280.dp
        val withPhoto = PlaceComposerDraft(text = "Nice").withPhotos(listOf(samplePhoto))
        showComposer(initialDraft = withPhoto, typedPosts = true, fontScale = 2f, imeHeight = imeHeight)

        compose.onNodeWithText("Alt").performClick()
        compose.waitForIdle()
        val keyboardTop = compose.onRoot().getUnclippedBoundsInRoot().bottom - imeHeight
        val altField = compose.onNodeWithText("Alt text for photo 1 (optional)").getBoundsInRoot()
        assertTrue("Alt field bottom ${altField.bottom} <= keyboard top $keyboardTop", altField.bottom <= keyboardTop)
    }

    @Test
    @Config(qualifiers = "$COMPOSER_TABLET-notnight-mdpi")
    fun tabletImeKeepsComposerCentredAndPanelVisible() {
        val imeHeight = 280.dp
        val withPhoto = PlaceComposerDraft(text = "Nice").withPhotos(listOf(samplePhoto))
        showComposer(initialDraft = withPhoto, typedPosts = true, imeHeight = imeHeight)

        val keyboardTop = compose.onRoot().getUnclippedBoundsInRoot().bottom - imeHeight
        val addPhotosBounds = compose.onNodeWithText("Add photos").getBoundsInRoot()
        assertTrue("Tablet Add photos bottom ${addPhotosBounds.bottom} <= keyboard top $keyboardTop", addPhotosBounds.bottom <= keyboardTop)
        val handleBounds = compose.onNodeWithContentDescription("Drag handle").getBoundsInRoot()
        assertTrue("Tablet composer width <= 640.dp", handleBounds.right - handleBounds.left <= 640.5.dp)
    }

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun snackbarShowsOnceWhileComposerIsOpen() {
        showComposer(snackbarText = "You're offline. Your changes will be sent when you're back online.")
        compose.onAllNodesWithText("You're offline. Your changes will be sent when you're back online.").assertCountEquals(1)
    }

    private fun captureComposerIme(
        fileName: String,
        openAlt: Boolean = false,
    ) {
        val twoPhotos =
            PlaceComposerDraft(
                text = "Warm chocolate and friendly staff.",
                rating = 9,
            ).withPhotos(listOf(samplePhoto, samplePhoto))
        showComposer(initialDraft = twoPhotos, typedPosts = true, imeHeight = 280.dp)
        if (openAlt) {
            compose.onAllNodesWithText("Alt")[0].performClick()
            compose.onNodeWithText("Alt text for photo 1 (optional)").performTextInput("Two cups on marble table")
            compose.waitForIdle()
        }
        captureScreenRoboImage("screenshots/$fileName.png")
    }

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun addPhotosDisablesAtLimitAndShowsShortLine() {
        val atLimit = PlaceComposerDraft(text = "Two views").withPhotos(listOf(samplePhoto, samplePhoto), maxPhotos = 2)
        showComposer(initialDraft = atLimit, maxPhotos = 2)

        compose.onNodeWithText("Add photos").assertIsNotEnabled()
        compose.onNodeWithText("Up to 2 photos per post.").assertExists()
    }

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun failedPostKeepsDraftAndReopensComposer() {
        val initial = PlaceComposerDraft(text = "Kept text", rating = 8).withPhotos(listOf(samplePhoto))
        showComposer(initialDraft = initial, typedPosts = true)
        postQueued = false

        compose.onNode(postButton).performClick()
        compose.waitForIdle()

        assertEquals(1, postedCount)
        assertTrue(visible)
        assertEquals("Kept text", draft.text)
        assertEquals(8, draft.rating)
        assertEquals(1, draft.photos.size)
        compose.onNodeWithText("Kept text").assertExists()
        compose.onNodeWithContentDescription("4 stars").assertExists()
    }

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun cameraPhotoDeliveredAfterRestartStillLandsInOpenComposer() {
        val restoration = StateRestorationTester(compose)
        var deliverResult: ((PhotoResult) -> Unit)? = null
        var takeLaunched = 0
        val photoInput =
            PhotoInput(
                rememberLaunchers = { onResult ->
                    deliverResult = onResult
                    PhotoLaunchers(choose = { _, _ -> }, take = { _ -> takeLaunched++ })
                },
            )
        var observedDraft = PlaceComposerDraft()
        restoration.setContent {
            val composer =
                rememberPlaceComposerState(osm) {
                    PlaceComposerState(
                        placeUri = osm,
                        open = true,
                        text = "Still here after restart",
                        rating = 10,
                        maxPhotos = 10,
                    )
                }
            val launchers =
                photoInput.rememberLaunchers { result ->
                    if (composer.pickingPlaceUri != osm) return@rememberLaunchers
                    composer.onPhotoResult(result)
                }
            val active = composer.activeDraft()
            observedDraft = active
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    PlaceComposerSheet(
                        visible = composer.open,
                        placeName = "Conditorei Schober",
                        draft = active,
                        onTextChange = composer::updateText,
                        onRatingChange = composer::updateRating,
                        onChoosePhotos = {
                            composer.pickingPlaceUri = osm
                            launchers.choose(false, 10)
                        },
                        onTakePhoto = {
                            composer.pickingPlaceUri = osm
                            launchers.take?.invoke(false)
                        },
                        onRemovePhoto = composer::removePhoto,
                        onAltChange = composer::updateAlt,
                        onPost = {},
                        onClose = composer::close,
                        typedPosts = true,
                        maxPhotos = composer.maxPhotos,
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Add photos").performClick()
        compose.onNodeWithText("Take a photo").performClick()
        assertEquals(1, takeLaunched)

        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        deliverResult!!.invoke(PhotoResult.Ready(samplePhoto))
        compose.waitForIdle()

        assertEquals("Still here after restart", observedDraft.text)
        assertEquals(10, observedDraft.rating)
        assertEquals(1, observedDraft.photos.size)
        compose.onNodeWithText("Still here after restart").assertExists()
        compose.onNodeWithContentDescription("Photo 1").assertExists()
    }

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun mapComposerWiringBlocksDoublePostLocksDraftOnReopenAndClearsAcrossPlaces() {
        var placeUri by mutableStateOf(osm)
        var composeCalls = 0
        var lastComposedText: String? = null
        var pendingOnQueued: ((Boolean) -> Unit)? = null
        lateinit var stateRef: PlaceComposerState
        compose.setContent {
            val composer = rememberPlaceComposerState(placeUri)
            stateRef = composer
            val active = composer.activeDraft()
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    PlaceComposerSheet(
                        visible = composer.open,
                        placeName = "Conditorei Schober",
                        draft = active,
                        onTextChange = composer::updateText,
                        onRatingChange = composer::updateRating,
                        onChoosePhotos = {},
                        onTakePhoto = {},
                        onRemovePhoto = composer::removePhoto,
                        onAltChange = composer::updateAlt,
                        onPost = {
                            composer.submit(
                                target = WriteTarget(placeUri, "Conditorei Schober"),
                                targetUri = placeUri,
                                typedPosts = true,
                                grant = TypedPostsGrant.Allowed,
                                visible = composer.open,
                            ) { _, text, _, _, onQueued ->
                                composeCalls++
                                lastComposedText = text
                                pendingOnQueued = onQueued
                            }
                        },
                        onClose = composer::close,
                        typedPosts = true,
                        focusOnOpen = false,
                    )
                }
            }
        }

        stateRef.open()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput("Sunny terrace")
        compose.onNodeWithContentDescription("4 stars").performClick()
        compose.waitForIdle()

        // First tap starts compose and closes the sheet; a second direct onPost before onQueued does nothing.
        compose.onNode(postButton).performClick()
        compose.waitForIdle()
        assertEquals(1, composeCalls)
        assertEquals("Sunny terrace", lastComposedText)
        assertFalse(stateRef.open)
        stateRef.submit(
            target = WriteTarget(osm, "Conditorei Schober"),
            targetUri = osm,
            typedPosts = true,
            visible = true,
        ) { _, _, _, _, _ -> composeCalls++ }
        assertEquals(1, composeCalls)

        // Reopen while posting: Post stays disabled and draft cannot be edited.
        stateRef.open()
        compose.waitForIdle()
        compose.onNode(postButton).assertIsNotEnabled()
        compose.onNodeWithText("Sunny terrace").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithContentDescription("4 stars").assertIsNotEnabled()
        compose.onNodeWithText("Add photos").assertIsNotEnabled()

        // Failure reopens the composer with the draft intact and Post enabled again.
        pendingOnQueued!!(false)
        compose.waitForIdle()
        assertTrue(stateRef.open)
        compose.onNode(postButton).assertIsEnabled()
        compose.onNode(hasSetTextAction()).assertIsEnabled()
        compose.onNodeWithText("Sunny terrace").assertExists()

        // Post again, switch to another place before onQueued finishes, then come back: Post is enabled.
        compose.onNode(postButton).performClick()
        compose.waitForIdle()
        assertEquals(2, composeCalls)
        placeUri = "https://www.openstreetmap.org/node/2"
        compose.waitForIdle()
        pendingOnQueued(true)
        compose.waitForIdle()
        placeUri = osm
        compose.waitForIdle()
        stateRef.open()
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).performTextInput("Second visit")
        compose.waitForIdle()
        compose.onNode(postButton).assertIsEnabled()
    }

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun sheetIgnoresPostWhileSlidingOutAndDisablesPhotoControlsWhilePosting() {
        val withPhoto = PlaceComposerDraft(text = "Nice").withPhotos(listOf(samplePhoto))
        showComposer(initialDraft = withPhoto, typedPosts = true)

        compose.mainClock.autoAdvance = false
        visible = false
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(50)
        compose.onNode(postButton).assertIsNotEnabled()
        compose.onNode(postButton).performClick()
        assertEquals(0, postedCount)
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        visible = true
        draft = withPhoto.copy(posting = true)
        compose.waitForIdle()
        compose.onNode(postButton).assertIsNotEnabled()
        compose.onNodeWithText("Nice").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).assertDoesNotExist()
        compose.onNodeWithContentDescription("Remove photo 1").assertIsNotEnabled()
        compose.onNodeWithText("Alt").assertIsNotEnabled()
        compose.onNodeWithText("Add photos").assertIsNotEnabled()
        assertEquals(0, postedCount)
    }

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun composerImePhoneLight() = captureComposerIme("write-composer-ime-phone-light")

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-night-mdpi")
    fun composerImePhoneDark() = captureComposerIme("write-composer-ime-phone-dark")

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun composerAltImePhoneLight() = captureComposerIme("write-composer-alt-ime-phone-light", openAlt = true)

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun publicIsExplainedOnlyBeforeFirstWriteThenOnlyGlobeIconShows() {
        showComposer(publicExplained = false)
        compose.onNodeWithText("Public").assertExists()
        compose.onNodeWithText("Anyone can read it and see that it is yours.").assertExists()
        compose.onNodeWithContentDescription("Posts are public").assertExists()

        publicExplainedState = true
        compose.waitForIdle()
        compose.onNodeWithText("Public").assertDoesNotExist()
        compose.onNodeWithText("Anyone can read it and see that it is yours.").assertDoesNotExist()
        compose.onNodeWithContentDescription("Posts are public").assertExists()
    }

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun publicIconAndAltCheckScaleWithFontSizeWithoutClippingAtLargeFont() {
        val photoWithAlt =
            PlaceComposerDraft(text = "Nice").withPhotos(listOf(samplePhoto)).let {
                it.withAlt(it.photos.single().id, "Counter")
            }
        showComposer(initialDraft = photoWithAlt, fontScale = 1f)
        val normalPublic = compose.onNodeWithContentDescription("Posts are public").getUnclippedBoundsInRoot()
        assertEquals(18f, (normalPublic.right - normalPublic.left).value, 0.5f)
        assertEquals(18f, (normalPublic.bottom - normalPublic.top).value, 0.5f)
        val normalAltText = compose.onNodeWithText("Alt", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val normalAltBox = compose.onNodeWithText("Alt", useUnmergedTree = true).onParent().getUnclippedBoundsInRoot()
        val normalAltCheckWidth = normalAltBox.right - normalAltText.right - Space.sm - Space.xs
        assertEquals(12f, normalAltCheckWidth.value, 0.8f)

        compose.runOnUiThread { fontScaleState = 2f }
        compose.waitForIdle()
        val largePublic = compose.onNodeWithContentDescription("Posts are public").getUnclippedBoundsInRoot()
        assertEquals(30f, (largePublic.right - largePublic.left).value, 1f)
        assertEquals(30f, (largePublic.bottom - largePublic.top).value, 1f)
        val largePost = compose.onNode(postButton).getBoundsInRoot()
        assertTrue("expected public icon left of Post ($largePublic vs $largePost)", largePublic.right <= largePost.left + 0.5.dp)

        val largeAltText = compose.onNodeWithText("Alt", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val largeAltBox = compose.onNodeWithText("Alt", useUnmergedTree = true).onParent().getUnclippedBoundsInRoot()
        val largeAltCheckWidth = largeAltBox.right - largeAltText.right - Space.sm - Space.xs
        assertTrue("expected Alt check icon to scale at 200% font, was $largeAltCheckWidth", largeAltCheckWidth >= 18.dp)
        val thumbBounds = compose.onNodeWithContentDescription("Remove photo 1").getBoundsInRoot()
        assertTrue(
            "expected Alt pill ($largeAltBox) to stay within thumbnail ($thumbBounds)",
            largeAltBox.right <= thumbBounds.right + 0.5.dp,
        )
    }

    @Test
    @Config(qualifiers = "$COMPOSER_SMALL_PHONE-notnight-mdpi")
    fun publicIconAndPostButtonStayClearOfTitleOnNarrowPhoneAt200PercentFont() {
        showComposer(fontScale = 2f)
        val title = compose.onNodeWithText("Conditorei Schober").getBoundsInRoot()
        val publicIcon = compose.onNodeWithContentDescription("Posts are public").getBoundsInRoot()
        val post = compose.onNode(postButton).getBoundsInRoot()
        assertTrue("expected title ($title) left of public icon ($publicIcon)", title.right <= publicIcon.left + 0.5.dp)
        assertTrue("expected public icon ($publicIcon) left of Post ($post)", publicIcon.right <= post.left + 0.5.dp)
    }

    @Test
    @Config(qualifiers = "$COMPOSER_SPLIT_PHONE-notnight-mdpi")
    fun placeComposerHeaderStacksBelowActionsOnNarrowSplitPhoneAt200PercentFont() {
        showComposer(fontScale = 2f)
        val titleNode = compose.onNodeWithText("Conditorei Schober")
        val title = titleNode.getBoundsInRoot()
        val post = compose.onNode(postButton).getBoundsInRoot()
        assertTrue("expected stacked header title ($title) below Post ($post)", title.top >= post.bottom - 0.5.dp)

        val layouts = mutableListOf<TextLayoutResult>()
        titleNode
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        val layout = layouts.single()
        assertTrue(
            "expected first word Conditorei unbroken on line 0 (lineEnd=${layout.getLineEnd(0)})",
            layout.getLineEnd(0) >= "Conditorei".length,
        )
    }

    @Test
    @Config(qualifiers = "$COMPOSER_SMALL_PHONE-notnight-mdpi")
    fun starsRowWrapsLabelCleanlyOnSmallPhoneAt200PercentFont() {
        showComposer(initialDraft = PlaceComposerDraft(rating = 9), typedPosts = true, fontScale = 2f)
        val star5 = compose.onNodeWithContentDescription("5 stars").getBoundsInRoot()
        val labelNode = compose.onNodeWithText("4.5 stars")
        val labelBounds = labelNode.getBoundsInRoot()
        assertTrue("expected 4.5 stars ($labelBounds) below 5th star ($star5)", labelBounds.top >= star5.bottom - 0.5.dp)

        val layouts = mutableListOf<TextLayoutResult>()
        labelNode
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        assertEquals("expected 4.5 stars on a single line", 1, layouts.single().lineCount)
    }

    @Test
    @Config(qualifiers = "$COMPOSER_SPLIT_PHONE-notnight-mdpi")
    fun starsRowAndFiveStarsFitWithoutClippingOnSplitPhoneAt200PercentFont() {
        showComposer(initialDraft = PlaceComposerDraft(rating = 9), typedPosts = true, fontScale = 2f)
        val rootRight = compose.onRoot().getBoundsInRoot().right
        val stars =
            (1..5).map { i ->
                compose
                    .onNodeWithContentDescription(
                        if (i ==
                            1
                        ) {
                            "1 star"
                        } else {
                            "$i stars"
                        },
                    ).getUnclippedBoundsInRoot()
            }
        for (i in 0 until 4) {
            assertTrue(
                "expected star ${i + 1} (${stars[i]}) left of star ${i + 2} (${stars[i + 1]})",
                stars[i].right <= stars[i + 1].left + 0.5.dp,
            )
        }
        assertTrue(
            "expected 5th star (${stars.last()}) inside padded margin ($rootRight)",
            stars.last().right <= rootRight - Space.lg + 0.5.dp,
        )
        val labelNode = compose.onNodeWithText("4.5 stars")
        val labelBounds = labelNode.getBoundsInRoot()
        assertTrue("expected 4.5 stars ($labelBounds) below 5th star (${stars.last()})", labelBounds.top >= stars.last().bottom - 0.5.dp)
        val layouts = mutableListOf<TextLayoutResult>()
        labelNode
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        assertEquals("expected 4.5 stars on a single line", 1, layouts.single().lineCount)
    }

    @Test
    @Config(qualifiers = "$COMPOSER_SPLIT_PHONE-notnight-mdpi")
    fun postAltFieldLabelClearsThumbnailsAt200PercentFont() {
        showComposer(initialDraft = PlaceComposerDraft(text = "Nice").withPhotos(listOf(samplePhoto)), fontScale = 2f)
        compose.onNodeWithText("Alt").performClick()
        compose.waitForIdle()
        val thumb = compose.onNodeWithContentDescription("Photo 1").getBoundsInRoot()
        val altLabel = compose.onNodeWithText("Alt text for photo 1 (optional)", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("expected alt label ($altLabel) below photo thumbnail ($thumb)", altLabel.top >= thumb.bottom + Space.xs)
    }

    @Test
    @Config(qualifiers = "$COMPOSER_PHONE-notnight-mdpi")
    fun normalFontKeepsSingleRowHeaderAndStars() {
        showComposer(initialDraft = PlaceComposerDraft(rating = 9), typedPosts = true, fontScale = 1f)
        val title = compose.onNodeWithText("Conditorei Schober").getBoundsInRoot()
        val post = compose.onNode(postButton).getBoundsInRoot()
        val star5 = compose.onNodeWithContentDescription("5 stars").getBoundsInRoot()
        val label = compose.onNodeWithText("4.5 stars").getBoundsInRoot()
        assertTrue("expected single-row title ($title) beside Post ($post) at 1x font", title.right <= post.left + 0.5.dp)
        assertTrue(
            "expected 4.5 stars ($label) beside 5th star ($star5) at 1x font",
            label.left >= star5.right - 0.5.dp && label.top < star5.bottom,
        )
    }

    @Test
    @Config(qualifiers = "$COMPOSER_SPLIT_PHONE-notnight-mdpi")
    fun rtlMirrorsHeaderAndHalfStarPickerAt200PercentFont() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                PubkyMapsTheme {
                    PlaceComposerSheet(
                        visible = true,
                        placeName = "Conditorei Schober",
                        draft = PlaceComposerDraft(rating = 9),
                        onTextChange = {},
                        onRatingChange = {},
                        onChoosePhotos = {},
                        onTakePhoto = {},
                        onRemovePhoto = {},
                        onAltChange = { _, _ -> },
                        onPost = {},
                        onClose = {},
                        typedPosts = true,
                        focusOnOpen = false,
                        publicExplained = true,
                    )
                }
            }
        }
        compose.waitForIdle()
        val title = compose.onNodeWithText("Conditorei Schober").getBoundsInRoot()
        val post = compose.onNode(postButton).getBoundsInRoot()
        assertTrue("expected RTL stacked title ($title) below Post ($post)", title.top >= post.bottom - 0.5.dp)
        assertTrue("expected RTL Post ($post) on the start/left half", post.left <= Space.lg + 0.5.dp)
        val star1Rtl = compose.onNodeWithContentDescription("1 star").getBoundsInRoot()
        val star5Rtl = compose.onNodeWithContentDescription("5 stars").getBoundsInRoot()
        assertTrue("expected RTL star 1 ($star1Rtl) to the right of star 5 ($star5Rtl)", star1Rtl.left >= star5Rtl.right - 0.5.dp)
    }

    @Test
    @Config(qualifiers = "$COMPOSER_SPLIT_PHONE-notnight-mdpi")
    fun postAltFieldAddsZeroClearanceAtNormalFontAndClearsThumbnailsInRtl() {
        var fontScale by mutableStateOf(1f)
        var layoutDirection by mutableStateOf(LayoutDirection.Ltr)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale),
                LocalLayoutDirection provides layoutDirection,
            ) {
                PubkyMapsTheme {
                    PlaceComposerSheet(
                        visible = true,
                        placeName = "Conditorei Schober",
                        draft = PlaceComposerDraft(text = "Nice").withPhotos(listOf(samplePhoto)),
                        onTextChange = {},
                        onRatingChange = {},
                        onChoosePhotos = {},
                        onTakePhoto = {},
                        onRemovePhoto = {},
                        onAltChange = { _, _ -> },
                        onPost = {},
                        onClose = {},
                        typedPosts = false,
                        focusOnOpen = false,
                        publicExplained = true,
                    )
                }
            }
        }
        compose.onNodeWithText("Alt").performClick()
        compose.waitForIdle()
        val normalThumb = compose.onNodeWithContentDescription("Photo 1").getBoundsInRoot()
        val normalAltField = compose.onAllNodes(hasSetTextAction())[1].getUnclippedBoundsInRoot()
        assertEquals(
            "expected zero extra top clearance below thumbnails at 1x font",
            Space.md.value,
            (normalAltField.top - normalThumb.bottom).value,
            0.5f,
        )

        fontScale = 2f
        layoutDirection = LayoutDirection.Rtl
        compose.waitForIdle()
        val rtlThumb = compose.onNodeWithContentDescription("Photo 1").getBoundsInRoot()
        val rtlAltLabel = compose.onNodeWithText("Alt text for photo 1 (optional)", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("expected RTL alt label ($rtlAltLabel) below thumbnail ($rtlThumb)", rtlAltLabel.top >= rtlThumb.bottom + Space.xs)
    }

    @Test
    @Config(qualifiers = "$COMPOSER_SPLIT_PHONE-notnight-mdpi")
    fun typedPostPageRatingStarsFitWithoutClippingOnSplitPhoneAt200PercentFont() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    TypedPostPage(
                        placeName = "Conditorei Schober",
                        form = TypedForm(kind = TypedKind.Rating, rating = 9),
                        onFormChange = {},
                        choices = FoundChoices.of(osm, GeoPoint(47.3722, 8.5446)),
                        grant = TypedPostsGrant.Allowed,
                        onPost = {},
                        onSignInAgain = {},
                        onClose = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        val rootRight = compose.onRoot().getBoundsInRoot().right
        val stars =
            (1..5).map { i ->
                compose
                    .onNodeWithContentDescription(
                        if (i ==
                            1
                        ) {
                            "1 star"
                        } else {
                            "$i stars"
                        },
                    ).getUnclippedBoundsInRoot()
            }
        for (i in 0 until 4) {
            assertTrue(
                "expected star ${i + 1} (${stars[i]}) left of star ${i + 2} (${stars[i + 1]})",
                stars[i].right <= stars[i + 1].left + 0.5.dp,
            )
        }
        assertTrue(
            "expected 5th star (${stars.last()}) inside padded margin ($rootRight)",
            stars.last().right <= rootRight - Space.lg + 0.5.dp,
        )
    }
}
