package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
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
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSocial
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.ComposerMode
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.PhotoResult
import to.pubky.maps.write.PlaceComposerSheet
import to.pubky.maps.write.PlaceComposerState
import to.pubky.maps.write.PreparedPhoto
import to.pubky.maps.write.SleptLegalSigns
import to.pubky.maps.write.SleptLevel
import to.pubky.maps.write.SleptNightChoice
import to.pubky.maps.write.SleptQuiet
import to.pubky.maps.write.SleptSpot
import to.pubky.maps.write.SleptSurroundings
import to.pubky.maps.write.formatSleptHerePost
import to.pubky.maps.write.rememberPlaceComposerState

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h2400dp")
class SleptHereUiTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val me = "8pinxsr5ctu1ou5ruzomw4fiz4fe1jybsr6o9dnb8jxcc7bpc3wo"
    private val anna = "w36y3s9xx5s37y6xn3hkam6pz66wui8cwek6swg3x13c6bc1nu8y"
    private val stranger = "p5onm3q78y8btyjt9ntjcpcj1fq395q8gjuf94k35dz15yxiuy7y"
    private val today = LocalDate.parse("2026-12-31")
    private val context =
        PlacePageContext(
            now = LocalDateTime(today, LocalTime(10, 0)),
            nowMillis = 1_798_711_200_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = "420 m",
        )

    private fun parkingPage(posts: List<PlacePost> = emptyList()): PlacePageState {
        val uri = "https://www.openstreetmap.org/way/12345"
        return PlacePageState(
            place =
                PlaceRef(
                    uri = uri,
                    name = "Lakefront Car Park",
                    point = GeoPoint(47.05, 8.31),
                    osm = OsmId(OsmType.Way, 12345),
                    source = PlaceSource.Map,
                    category = "Parking",
                    facts = mapOf("amenity" to "parking"),
                ),
            card =
                PlaceCardInfo(
                    id = "park1",
                    uri = uri,
                    name = "Lakefront Car Park",
                    type = "Parking",
                    category = "amenity/parking",
                    address = "Seestrasse 12, 6004 Luzern",
                    lat = 47.05,
                    lon = 8.31,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = emptyList(),
                    collections = 0,
                    facts = mapOf("amenity" to "parking"),
                ),
            social = PlaceSocial(emptyList(), emptyList(), posts.size, 0),
            people =
                mapOf(
                    me to PlacePerson(me, "Gil", null, followed = false),
                    anna to PlacePerson(anna, "Anna", null, followed = true),
                    stranger to PlacePerson(stranger, "Stranger", null, followed = false),
                ),
            posts = posts,
            viewer = me,
            loading = emptySet(),
        )
    }

    private fun writes(onSleptHere: () -> Unit): PlaceWriteActions =
        PlaceWriteActions(
            own = OwnData().forPlace(emptySet()),
            viewer = me,
            onToggleSave = {},
            onTag = {},
            onToggleTag = {},
            onPost = {},
            onPhoto = {},
            onAddToList = {},
            onSleptHere = onSleptHere,
        )

    private fun actions(writes: PlaceWriteActions?): PlacePageActions =
        PlacePageActions(
            onClose = {},
            onShare = null,
            openIn = emptyList(),
            onOpenIn = {},
            onOpenLink = {},
            onLoadMorePosts = {},
            writes = writes,
        )

    @Test
    fun sleptHereRowShowsOnCarParkAndNotOnCafe() {
        var isParking by mutableStateOf(true)
        var sleptClicks = 0
        val cafe =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/99",
                        name = "Café",
                        point = GeoPoint(47.37, 8.54),
                        osm = OsmId(OsmType.Node, 99),
                        source = PlaceSource.Map,
                        category = "Café",
                        facts = mapOf("amenity" to "cafe"),
                    ),
                social = PlaceSocial(emptyList(), emptyList(), 0, 0),
                loading = emptySet(),
            )
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.verticalScroll(rememberScrollState())) {
                    PlaceSections(
                        page = if (isParking) parkingPage() else cafe,
                        context = context,
                        actions = actions(writes { sleptClicks++ }),
                    )
                }
            }
        }
        compose.onNodeWithText("Slept here").assertIsDisplayed().performClick()
        assertEquals(1, sleptClicks)
        compose.runOnIdle { isParking = false }
        compose.onAllNodesWithText("Slept here").fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
    }

    @Test
    fun stayPostsShowFollowedPeopleFirstAndAlwaysShowDate() {
        // Stranger posted 5 min ago about last night; followed Anna posted 2 days ago.
        val strangerRecent =
            PlacePost(
                uri = "pubky://$stranger/pub/social/v1/posts/S",
                author = stranger,
                kind = "note",
                content =
                    formatSleptHerePost(
                        nightDate = LocalDate.parse("2026-12-30"),
                        rating = 6,
                        quiet = SleptQuiet.Noisy,
                        legalSigns = SleptLegalSigns.NoOvernight,
                        note = "Police checked in the morning.",
                    ),
                indexedAt = context.nowMillis - 5 * 60_000L,
                images = emptyList(),
            )
        val annaEarlier =
            PlacePost(
                uri = "pubky://$anna/pub/social/v1/posts/A",
                author = anna,
                kind = "note",
                content =
                    formatSleptHerePost(
                        nightDate = LocalDate.parse("2026-12-28"),
                        rating = 9,
                        quiet = SleptQuiet.Quiet,
                        level = SleptLevel.Level,
                        legalSigns = SleptLegalSigns.Allowed,
                        note = "Very peaceful night.",
                    ),
                indexedAt = context.nowMillis - 2 * 86_400_000L,
                images = emptyList(),
            )
        val regularRecent =
            PlacePost(
                uri = "pubky://$stranger/pub/social/v1/posts/R",
                author = stranger,
                kind = "note",
                content = "Height barrier open in winter.",
                indexedAt = context.nowMillis - 5 * 60_000L,
                images = emptyList(),
            )
        compose.setContent {
            PubkyMapsTheme {
                Box(Modifier.verticalScroll(rememberScrollState())) {
                    PlaceSections(
                        page = parkingPage(posts = listOf(strangerRecent, annaEarlier, regularRecent)),
                        context = context,
                        actions = actions(writes {}),
                    )
                }
            }
        }
        val annaTop = compose.onNodeWithText("Anna").getUnclippedBoundsInRoot().top
        val strangerTop =
            compose
                .onNodeWithText(
                    "Night\u00A0of\u00A030\u00A0Dec\u00A02026\u00A0· Posted\u00A031\u00A0Dec\u00A02026",
                ).getUnclippedBoundsInRoot()
                .top
        assertTrue("Followed Anna must appear above newer stranger stay", annaTop < strangerTop)

        // Each date stays on one line: its spaces do not break.
        compose
            .onNodeWithText("Night\u00A0of\u00A028\u00A0Dec\u00A02026\u00A0· Following\u00A0· Posted\u00A029\u00A0Dec\u00A02026")
            .assertIsDisplayed()
        // TalkBack reads the stars once, as a whole sentence.
        compose.onNodeWithContentDescription("Rated 4.5 out of 5").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("4.5").fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Quiet").assertIsDisplayed()
        compose.onNodeWithText("Level").assertIsDisplayed()
        compose.onNodeWithText("Overnight allowed").assertIsDisplayed()
        compose.onNodeWithText("No overnight signs").assertIsDisplayed()
        // Regular post on a car park also shows its calendar date instead of "5 min ago".
        compose.onNodeWithText("31\u00A0Dec\u00A02026").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("5\u00A0min ago").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("5 min ago").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun composerSleptHereValidatesEarlierDateAndSubmitsWithoutTypedPosts() {
        var submittedText: String? = null
        var submittedRating: Int? = null
        compose.setContent {
            val state = rememberPlaceComposerState("https://www.openstreetmap.org/way/12345")
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    if (!state.open) {
                        PlaceSections(
                            page = parkingPage(),
                            context = context,
                            actions = actions(writes { state.openSleptHere() }),
                        )
                    }
                    PlaceComposerSheet(
                        visible = state.open,
                        placeName = "Lakefront Car Park",
                        draft = state.activeDraft(),
                        onTextChange = state::updateText,
                        onRatingChange = state::updateRating,
                        onChoosePhotos = {},
                        onTakePhoto = null,
                        onRemovePhoto = state::removePhoto,
                        onAltChange = state::updateAlt,
                        onPost = {
                            state.submit(
                                target =
                                    to.pubky.maps.write
                                        .WriteTarget("https://www.openstreetmap.org/way/12345", null),
                                targetUri = "https://www.openstreetmap.org/way/12345",
                                typedPosts = false,
                                today = today,
                            ) { _, text, _, rating, onQueued ->
                                submittedText = text
                                submittedRating = rating
                                onQueued(true)
                            }
                        },
                        onClose = state::close,
                        typedPosts = false,
                        today = today,
                        onNightChoiceChange = state::updateNightChoice,
                        onEarlierDateChange = state::updateEarlierDate,
                        onQuietToggle = state::toggleQuiet,
                        onLevelToggle = state::toggleLevel,
                        onSurroundingsToggle = state::toggleSurroundings,
                        onLegalSignsToggle = state::toggleLegalSigns,
                    )
                }
            }
        }
        compose.onNodeWithText("Slept here").performClick()
        compose.onNodeWithText("Night of 30 Dec 2026").assertIsDisplayed()
        compose.onNodeWithText("Post").assertIsEnabled()

        compose.onNodeWithText("Earlier").performClick()
        compose.onNodeWithText("Post").assertIsNotEnabled()
        compose.onNodeWithText("Date").performTextInput("2027-01-05")
        compose.onNodeWithText("Enter YYYY-MM-DD (not in the future)").assertIsDisplayed()
        compose.onNodeWithText("Post").assertIsNotEnabled()

        compose.onNodeWithText("Last night").performClick()
        compose.onNodeWithText("Quiet").performClick()
        compose.onNodeWithText("Level").performClick()
        compose.onNodeWithText("In nature").performClick()
        compose.onNodeWithText("Overnight allowed").performClick()
        compose.onNodeWithContentDescription("4 stars").performClick()
        compose.onNodeWithText("What was the night like? (optional)").performTextInput("Great view.")
        compose.onNodeWithText("Post").assertIsEnabled().performClick()

        assertEquals(
            "Slept here · 2026-12-30\n★ 4 · Quiet · Level · In nature · Overnight allowed\n\nGreat view.",
            submittedText,
        )
        assertEquals(0, submittedRating)
    }

    @Test
    fun composerSleptHereWithTypedPostsAndValidEarlierDateKeepsStarsOnlyInStayText() {
        var submittedText: String? = null
        var submittedRating: Int? = null
        compose.setContent {
            val state = rememberPlaceComposerState("https://www.openstreetmap.org/way/12345")
            PubkyMapsTheme {
                Box(Modifier.fillMaxSize()) {
                    if (!state.open) {
                        PlaceSections(
                            page = parkingPage(),
                            context = context,
                            actions = actions(writes { state.openSleptHere() }),
                        )
                    }
                    PlaceComposerSheet(
                        visible = state.open,
                        placeName = "Lakefront Car Park",
                        draft = state.activeDraft(),
                        onTextChange = state::updateText,
                        onRatingChange = state::updateRating,
                        onChoosePhotos = {},
                        onTakePhoto = null,
                        onRemovePhoto = state::removePhoto,
                        onAltChange = state::updateAlt,
                        onPost = {
                            state.submit(
                                target =
                                    to.pubky.maps.write
                                        .WriteTarget("https://www.openstreetmap.org/way/12345", null),
                                targetUri = "https://www.openstreetmap.org/way/12345",
                                typedPosts = true,
                                today = today,
                            ) { _, text, _, rating, onQueued ->
                                submittedText = text
                                submittedRating = rating
                                onQueued(true)
                            }
                        },
                        onClose = state::close,
                        typedPosts = true,
                        today = today,
                        onNightChoiceChange = state::updateNightChoice,
                        onEarlierDateChange = state::updateEarlierDate,
                        onQuietToggle = state::toggleQuiet,
                        onLevelToggle = state::toggleLevel,
                        onSurroundingsToggle = state::toggleSurroundings,
                        onLegalSignsToggle = state::toggleLegalSigns,
                    )
                }
            }
        }
        compose.onNodeWithText("Slept here").performClick()
        compose.onNodeWithText("Earlier").performClick()
        compose.onNodeWithText("Date").performTextInput("2026-12-25")
        compose.onNodeWithText("Night of 25 Dec 2026").assertIsDisplayed()
        // Tapping the fifth star twice gives 4.5 stars.
        compose.onNodeWithContentDescription("5 stars").performClick()
        compose.onNodeWithContentDescription("5 stars").performClick()
        compose.onNodeWithText("Post").assertIsEnabled().performClick()

        assertEquals("Slept here · 2026-12-25\n★ 4.5", submittedText)
        // The stars are in the stay's text; no separate rating object goes out.
        assertEquals(0, submittedRating)
    }

    @Test
    fun composerSaysWhatAStayMakesPublicEveryTimeAndOnlyInStayMode() {
        var explained by mutableStateOf(true)
        lateinit var state: PlaceComposerState
        compose.setContent {
            state = rememberPlaceComposerState("https://www.openstreetmap.org/way/12345")
            PubkyMapsTheme {
                PlaceComposerSheet(
                    visible = state.open,
                    placeName = "Lakefront Car Park",
                    draft = state.activeDraft(),
                    onTextChange = state::updateText,
                    onRatingChange = state::updateRating,
                    onChoosePhotos = {},
                    onTakePhoto = null,
                    onRemovePhoto = state::removePhoto,
                    onAltChange = state::updateAlt,
                    onPost = {},
                    onClose = state::close,
                    publicExplained = explained,
                    today = today,
                )
            }
        }
        val line = "Public: anyone can see this place and date."
        compose.runOnIdle { state.open() }
        compose.waitForIdle()
        // Post mode: no stay line, the globe says what it says on every post.
        assertTrue(compose.onAllNodesWithText(line).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithContentDescription("Posts are public").assertExists()

        compose.runOnIdle { state.close() }
        compose.runOnIdle { state.openSleptHere() }
        compose.waitForIdle()
        // A public write was made before (publicExplained): the line is still there under the night.
        compose.onNodeWithText(line).assertIsDisplayed()
        // TalkBack hears it on the globe, read before Post, and not a second time on the line.
        compose.onNodeWithContentDescription(line).assertExists()
        assertTrue(compose.onAllNodesWithContentDescription("Posts are public").fetchSemanticsNodes().isEmpty())
        val readable = compose.onNodeWithText(line).fetchSemanticsNode().config
        assertTrue(readable.contains(SemanticsProperties.HideFromAccessibility))

        // The first-time note does not stand beside the line saying the same.
        compose.runOnIdle { explained = false }
        compose.waitForIdle()
        compose.onNodeWithText(line).assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Anyone can read it and see that it is yours.").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun aRoundedStayOnAPinDoesNotSayItsPhotoKeepsItsLocation() {
        lateinit var state: PlaceComposerState
        compose.setContent {
            state = rememberPlaceComposerState("geo:40.71277,-74.00597")
            PubkyMapsTheme {
                PlaceComposerSheet(
                    visible = state.open,
                    placeName = "40.71277, -74.00597",
                    draft = state.activeDraft(),
                    onTextChange = state::updateText,
                    onRatingChange = state::updateRating,
                    onChoosePhotos = {},
                    onTakePhoto = null,
                    onRemovePhoto = state::removePhoto,
                    onAltChange = state::updateAlt,
                    onPost = {},
                    onClose = state::close,
                    today = today,
                    onSpotChange = state::updateSpot,
                    roundedPoint = GeoPoint(40.713, -74.006),
                )
            }
        }
        val kept = "Camera photo keeps its location (Photo locations: Public)."
        val photo = PreparedPhoto(byteArrayOf(1), "image/jpeg", 4, 3, keptLocation = true, removedLocation = false)
        compose.runOnIdle {
            state.openSleptHere()
            state.onPhotoResult(PhotoResult.Ready(photo))
        }
        compose.waitForIdle()
        // Within about 100 m (the default): the photo goes without its spot, so the line would be wrong.
        assertTrue(compose.onAllNodesWithText(kept).fetchSemanticsNodes().isEmpty())

        compose.runOnIdle { state.updateSpot(SleptSpot.Exact) }
        compose.waitForIdle()
        compose.onNodeWithText(kept).assertExists()

        compose.runOnIdle {
            state.updateSpot(SleptSpot.Rounded)
            state.open()
        }
        compose.waitForIdle()
        // An ordinary post on the pin keeps the photo's spot, as before.
        compose.onNodeWithText(kept).assertExists()
    }

    @Test
    fun aStayOnAPointSomeonePutOnPubkyDoesNotSayItsPhotoKeepsItsLocation() {
        lateinit var state: PlaceComposerState
        compose.setContent {
            state = rememberPlaceComposerState("geo:-33.868,151.207")
            PubkyMapsTheme {
                PlaceComposerSheet(
                    visible = state.open,
                    placeName = "-33.868, 151.207",
                    draft = state.activeDraft(),
                    onTextChange = state::updateText,
                    onRatingChange = state::updateRating,
                    onChoosePhotos = {},
                    onTakePhoto = null,
                    onRemovePhoto = state::removePhoto,
                    onAltChange = state::updateAlt,
                    onPost = {},
                    onClose = state::close,
                    today = today,
                    geoPoint = true,
                )
            }
        }
        val kept = "Camera photo keeps its location (Photo locations: Public)."
        val photo = PreparedPhoto(byteArrayOf(1), "image/jpeg", 4, 3, keptLocation = true, removedLocation = false)
        compose.runOnIdle {
            state.openSleptHere()
            state.onPhotoResult(PhotoResult.Ready(photo))
        }
        compose.waitForIdle()
        // No Spot choice there: the stay goes on the spot's link, its photos without their spot.
        assertTrue(compose.onAllNodesWithText("Within about 100 m").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText(kept).fetchSemanticsNodes().isEmpty())

        compose.runOnIdle { state.open() }
        compose.waitForIdle()
        // An ordinary post there keeps the photo's spot, as Photo locations says.
        compose.onNodeWithText(kept).assertExists()
    }

    @Test
    fun composerStateRestoresSleptHereDraftAcrossRecreation() {
        val restoration = StateRestorationTester(compose)
        lateinit var currentMode: ComposerMode
        var currentQuiet: SleptQuiet? = null
        var currentLevel: SleptLevel? = null
        var currentSurroundings: SleptSurroundings? = null
        var currentSigns: SleptLegalSigns? = null
        var currentRating = 0
        restoration.setContent {
            val state = rememberPlaceComposerState("https://www.openstreetmap.org/way/12345")
            val active = state.activeDraft()
            currentMode = active.mode
            currentQuiet = active.quiet
            currentLevel = active.level
            currentSurroundings = active.surroundings
            currentSigns = active.legalSigns
            currentRating = active.rating
            PubkyMapsTheme {
                PlaceComposerSheet(
                    visible = state.open,
                    placeName = "Lakefront Car Park",
                    draft = active,
                    onTextChange = state::updateText,
                    onRatingChange = state::updateRating,
                    onChoosePhotos = null,
                    onTakePhoto = null,
                    onRemovePhoto = state::removePhoto,
                    onAltChange = state::updateAlt,
                    onPost = {},
                    onClose = state::close,
                    today = today,
                    onNightChoiceChange = state::updateNightChoice,
                    onEarlierDateChange = state::updateEarlierDate,
                    onQuietToggle = state::toggleQuiet,
                    onLevelToggle = state::toggleLevel,
                    onSurroundingsToggle = state::toggleSurroundings,
                    onLegalSignsToggle = state::toggleLegalSigns,
                )
                androidx.compose.runtime.LaunchedEffect(Unit) {
                    if (!state.open) {
                        state.openSleptHere()
                        state.toggleQuiet(SleptQuiet.Quiet)
                        state.toggleLevel(SleptLevel.Level)
                        state.toggleSurroundings(SleptSurroundings.InNature)
                        state.toggleLegalSigns(SleptLegalSigns.Allowed)
                        state.updateRating(9)
                    }
                }
            }
        }
        compose.waitForIdle()
        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertEquals(ComposerMode.SleptHere, currentMode)
        assertEquals(SleptQuiet.Quiet, currentQuiet)
        assertEquals(SleptLevel.Level, currentLevel)
        assertEquals(SleptSurroundings.InNature, currentSurroundings)
        assertEquals(SleptLegalSigns.Allowed, currentSigns)
        assertEquals(9, currentRating)
    }

    @Test
    @Config(qualifiers = "w280dp-h780dp")
    fun narrowSplitScreenAtLargeFontShowsAllSleptHereChipsWithoutClipping() {
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    Box(Modifier.fillMaxSize()) {
                        PlaceComposerSheet(
                            visible = true,
                            placeName = "Lakefront Car Park",
                            draft =
                                to.pubky.maps.write.PlaceComposerDraft(
                                    mode = ComposerMode.SleptHere,
                                    nightChoice = SleptNightChoice.LastNight,
                                    quiet = SleptQuiet.Quiet,
                                    level = SleptLevel.Level,
                                    surroundings = SleptSurroundings.InNature,
                                    legalSigns = SleptLegalSigns.Allowed,
                                    rating = 9,
                                ),
                            onTextChange = {},
                            onRatingChange = {},
                            onChoosePhotos = {},
                            onTakePhoto = null,
                            onRemovePhoto = {},
                            onAltChange = { _, _ -> },
                            onPost = {},
                            onClose = {},
                            today = today,
                        )
                    }
                }
            }
        }
        val maxWidth = 280.dp
        val dateBounds = compose.onNodeWithText("Night of 30 Dec 2026").getUnclippedBoundsInRoot()
        assertTrue(dateBounds.right <= maxWidth)
        val signsBounds = compose.onNodeWithText("Overnight allowed").getUnclippedBoundsInRoot()
        assertTrue(signsBounds.right <= maxWidth)
        val natureBounds = compose.onNodeWithText("In nature").getUnclippedBoundsInRoot()
        assertTrue(natureBounds.right <= maxWidth)
        assertFalse(compose.onAllNodesWithText("Night").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun placePageShowsBackcountryDetailAndComposerSaverRestoresAllListLengths() {
        val backcountryUri = "https://www.openstreetmap.org/node/881"
        val backcountryPage =
            parkingPage().let { base ->
                base.copy(
                    place =
                        base.place.copy(
                            uri = backcountryUri,
                            name = "Wild Camp",
                            category = "Campsite",
                            facts = mapOf("tourism" to "camp_site", "backcountry" to "yes"),
                        ),
                    card =
                        base.card?.copy(
                            uri = backcountryUri,
                            name = "Wild Camp",
                            type = "Campground",
                            category = "tourism/camp_site",
                            facts = mapOf("tourism" to "camp_site", "backcountry" to "yes"),
                        ),
                )
            }
        compose.setContent {
            PubkyMapsTheme {
                PlaceSections(
                    page = backcountryPage,
                    context = context,
                    actions = actions(writes {}),
                )
            }
        }
        compose.onNodeWithText("Backcountry").assertIsDisplayed()

        // Saver backward compatibility for 6-, 12-, 13-, and 14-item saved states.
        val saver = PlaceComposerState.Saver
        val s6 = with(saver) { restore(listOf("u1", true, "hi", 4, null, 3)) }
        assertEquals("u1", s6?.placeUri)
        assertEquals(null, s6?.activeDraft()?.surroundings)

        val s12 =
            with(saver) {
                restore(listOf("u2", true, "", 0, null, null, "SleptHere", "LastNight", "", "Quiet", "Level", "Allowed"))
            }
        assertEquals(SleptQuiet.Quiet, s12?.activeDraft()?.quiet)
        assertEquals(null, s12?.activeDraft()?.surroundings)

        val s13 =
            with(saver) {
                restore(listOf("u3", true, "", 0, null, null, "SleptHere", "LastNight", "", "Quiet", "Level", "Allowed", "Exact"))
            }
        assertEquals(to.pubky.maps.write.SleptSpot.Exact, s13?.activeDraft()?.spot)
        assertEquals(null, s13?.activeDraft()?.surroundings)

        val s14 =
            with(saver) {
                restore(
                    listOf(
                        "u4",
                        true,
                        "",
                        0,
                        null,
                        null,
                        "SleptHere",
                        "LastNight",
                        "",
                        "Quiet",
                        "Level",
                        "Allowed",
                        "Exact",
                        "InNature",
                    ),
                )
            }
        assertEquals(SleptSurroundings.InNature, s14?.activeDraft()?.surroundings)
    }
}
