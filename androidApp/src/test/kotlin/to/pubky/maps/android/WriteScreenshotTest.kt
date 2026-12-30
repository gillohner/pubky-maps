package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.account.AccountScreen
import to.pubky.maps.account.AccountState
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlacePart
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePhoto
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSocial
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceTag
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.write.ComposerPhoto
import to.pubky.maps.write.Kept
import to.pubky.maps.write.ListChoice
import to.pubky.maps.write.ListPage
import to.pubky.maps.write.ListPageState
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.OwnPlace
import to.pubky.maps.write.OwnPost
import to.pubky.maps.write.OwnTag
import to.pubky.maps.write.PlaceComposerDraft
import to.pubky.maps.write.PlaceComposerSheet
import to.pubky.maps.write.PreparedPhoto
import to.pubky.maps.write.SavedEntry
import to.pubky.maps.write.SavedRow
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState
import to.pubky.maps.write.WriteIntent
import to.pubky.maps.write.signInReason

/**
 * Screenshots of the writes (phone 412x915 dp, tablet 1280x800 dp, light and dark): the place page
 * with its inline tags and write actions, the composer bottom sheet over the place page, the list
 * page, the Saved screen, and the sign-in a write asks for first.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class WriteScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        SmallPhone(360, 780),
        SplitPhone(280, 780),
        Tablet(1280, 800),

        /** A phone as tall as the whole page, to see every section at once. */
        TallPhone(412, 1900),
    }

    private fun capture(
        name: String,
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        val theme = if (dark) "dark" else "light"
        val variant = if (largeFont) "-large-font" else ""
        captureRoboImage(
            filePath = "screenshots/$name$variant-${device.name.lowercase()}-$theme.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = device.widthDp, heightDp = device.heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) {
            ScreenshotTheme {
                CompositionLocalProvider(LocalRemoteImage provides StandInImage) { content() }
            }
        }
    }

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = "850 m",
        )

    private val me = "8pinxsr5ctu1ou5ruzomw4fiz4fe1jybsr6o9dnb8jxcc7bpc3wo"
    private val anna = "w36y3s9xx5s37y6xn3hkam6pz66wui8cwek6swg3x13c6bc1nu8y"
    private val osm = "https://www.openstreetmap.org/node/270803095"

    private val place =
        PlaceRef(
            uri = osm,
            name = "Conditorei Schober",
            point = GeoPoint(47.3722, 8.5446),
            osm = OsmId(OsmType.Node, 270803095),
            source = PlaceSource.Map,
            address = "Napfgasse 4, 8001 Zürich",
            category = "Café",
        )

    private val page =
        PlacePageState(
            place = place,
            social =
                PlaceSocial(
                    tags =
                        listOf(
                            PlaceTag("hot-chocolate", 5, listOf(anna), mine = false),
                            PlaceTag("cozy", 2, listOf(anna), mine = false),
                        ),
                    resourceIds = emptyList(),
                    replyCount = 1,
                    embedCount = 0,
                ),
            people = mapOf(anna to PlacePerson(anna, "Anna", null, followed = true), me to PlacePerson(me, "Gil", null, followed = false)),
            posts =
                listOf(
                    PlacePost(
                        "pubky://$anna/pub/social/v1/posts/A",
                        anna,
                        "note",
                        "The best hot chocolate in the old town.",
                        1_795_545_000_000,
                        listOf(
                            PlacePhoto(anna, "https://example.invalid/post1.jpg", "https://example.invalid/post1-feed.jpg"),
                            PlacePhoto(anna, "https://example.invalid/post2.jpg", "https://example.invalid/post2-feed.jpg"),
                        ),
                    ),
                ),
            photos =
                listOf(
                    PlacePhoto(anna, "https://example.invalid/post1.jpg", "https://example.invalid/post1-feed.jpg"),
                    PlacePhoto(anna, "https://example.invalid/post2.jpg", "https://example.invalid/post2-feed.jpg"),
                ),
            viewer = me,
            loading = emptySet(),
        )

    private val emptyPage = page.copy(social = PlaceSocial(emptyList(), emptyList(), 0, 0), posts = emptyList(), people = emptyMap())

    private val coffee =
        OwnList(
            "pubky://$me/pub/social/v1/posts/L1",
            Kept.Public,
            "Coffee in Zürich",
            listOf(osm, "geo:47.37,8.54"),
            description = "Quiet cafés with a seat by the window, good for an hour with a book or a laptop on a rainy afternoon.",
        )

    private fun writes(own: OwnPlace) =
        PlaceWriteActions(
            own = own,
            viewer = me,
            onToggleSave = {},
            onTag = {},
            onToggleTag = {},
            onPost = {},
            onPhoto = {},
            onAddToList = {},
        )

    private val ownPlace =
        OwnPlace(
            tags = listOf(OwnTag(osm, "cake", pending = true)),
            saved = listOf(SavedEntry(osm, Kept.Private, "Conditorei Schober")),
            lists = listOf(coffee),
            posts = listOf(OwnPost(osm, "Lovely terrace in summer, cosy inside in winter.", 1_795_600_000_000, uri = null)),
            photos = emptyList(),
            allLists = setOf(coffee.uri),
        )

    private fun actions(own: OwnPlace) =
        PlacePageActions(
            onClose = {},
            onShare = {},
            openIn = emptyList(),
            onOpenIn = {},
            onOpenLink = {},
            onLoadMorePosts = {},
            writes = writes(own),
        )

    @Composable
    private fun Page(
        page: PlacePageState,
        own: OwnPlace,
        stop: SheetStop = SheetStop.Half,
        initialTagEditing: Boolean = false,
        composerOpen: Boolean = false,
        composerDraft: PlaceComposerDraft = PlaceComposerDraft(),
        typedPosts: Boolean = false,
        publicExplained: Boolean = true,
    ) {
        val actions = actions(own)
        PlaceholderMap(
            placePage =
                PlacePageSlot(
                    full = stop == SheetStop.Full,
                    sheet = { frame ->
                        PlaceSheet(page, context, actions, stop, {}, frame, initialTagEditing = initialTagEditing)
                    },
                    panel = { modifier -> PlacePanel(page, context, actions, modifier, initialTagEditing = initialTagEditing) },
                    composerOpen = composerOpen,
                    composer = { snackbars ->
                        PlaceComposerSheet(
                            visible = composerOpen,
                            placeName = page.place.name,
                            draft = composerDraft,
                            onTextChange = {},
                            onRatingChange = {},
                            onChoosePhotos = {},
                            onTakePhoto = {},
                            onRemovePhoto = {},
                            onAltChange = { _, _ -> },
                            onPost = {},
                            onClose = {},
                            typedPosts = typedPosts,
                            focusOnOpen = false,
                            publicExplained = publicExplained,
                            snackbars = snackbars,
                        )
                    },
                ),
        )
    }

    @Composable
    private fun PlaceWithWritesShot() {
        Page(page, ownPlace)
    }

    @Test
    fun placeWithWritesPhoneLight() = capture("write-place", Device.Phone, dark = false) { PlaceWithWritesShot() }

    @Test
    fun placeWithWritesPhoneDark() = capture("write-place", Device.Phone, dark = true) { PlaceWithWritesShot() }

    @Test
    fun placeWithWritesTabletLight() = capture("write-place", Device.Tablet, dark = false) { PlaceWithWritesShot() }

    @Test
    fun placeWithWritesTabletDark() = capture("write-place", Device.Tablet, dark = true) { PlaceWithWritesShot() }

    @Test
    fun placeWithWritesSmallPhoneLight() = capture("write-place", Device.SmallPhone, dark = false) { PlaceWithWritesShot() }

    @Test
    fun placeWithWritesSmallPhoneDark() = capture("write-place", Device.SmallPhone, dark = true) { PlaceWithWritesShot() }

    @Test
    fun placeWithWritesLargeFontPhoneLight() =
        capture(
            "write-place",
            Device.Phone,
            dark = false,
            largeFont = true,
        ) { PlaceWithWritesShot() }

    @Test
    fun placeWithWritesLargeFontPhoneDark() = capture("write-place", Device.Phone, dark = true, largeFont = true) { PlaceWithWritesShot() }

    @Composable
    private fun PlaceWithWritesEverySectionShot() {
        // The page alone: the sheet's full stop sizes itself to the content after the first frame, so
        // on a tall phone where it was captured varied between runs.
        PlacePanel(page, context, actions(ownPlace), Modifier.fillMaxSize())
    }

    @Test
    fun placeWithWritesEverySectionTallPhoneLight() =
        capture("write-place-sections", Device.TallPhone, dark = false) {
            PlaceWithWritesEverySectionShot()
        }

    @Test
    fun placeWithWritesEverySectionTallPhoneDark() =
        capture("write-place-sections", Device.TallPhone, dark = true) {
            PlaceWithWritesEverySectionShot()
        }

    /**
     * Every section at the largest font size (200 %), offline with a tag waiting to be sent: the
     * offline note, the tag's clock and `+ Tag`, whose icons grow with their text.
     */
    @Composable
    private fun PlaceWaitingLargeFontShot() {
        // As the app shows a page opened before: tags and posts from the phone's copy of the day before.
        val offline =
            page.copy(
                failed = setOf(PlacePart.Card, PlacePart.Social, PlacePart.Posts),
                socialAt = 1_795_510_000_000,
            )
        val waiting = actions(ownPlace).let { it.copy(writes = it.writes?.copy(waiting = true)) }
        PlacePanel(offline, context, waiting, Modifier.fillMaxSize())
    }

    @Test
    fun placeWaitingLargeFontTallPhoneLight() =
        capture("write-place-waiting", Device.TallPhone, dark = false, largeFont = true) { PlaceWaitingLargeFontShot() }

    @Test
    fun placeWaitingLargeFontTallPhoneDark() =
        capture("write-place-waiting", Device.TallPhone, dark = true, largeFont = true) { PlaceWaitingLargeFontShot() }

    @Composable
    private fun PlaceNothingYetShot() {
        PlacePanel(emptyPage, context, actions(OwnPlace.None), Modifier.fillMaxSize())
    }

    @Test
    fun placeNothingYetTallPhoneLight() = capture("write-place-empty", Device.TallPhone, dark = false) { PlaceNothingYetShot() }

    @Test
    fun placeNothingYetTallPhoneDark() = capture("write-place-empty", Device.TallPhone, dark = true) { PlaceNothingYetShot() }

    @Composable
    private fun InlineTagShot() {
        Page(page, ownPlace, stop = SheetStop.Full, initialTagEditing = true)
    }

    @Test
    fun inlineTagPhoneLight() = capture("write-inline-tag", Device.Phone, dark = false) { InlineTagShot() }

    @Test
    fun inlineTagPhoneDark() = capture("write-inline-tag", Device.Phone, dark = true) { InlineTagShot() }

    @Test
    fun inlineTagTabletLight() = capture("write-inline-tag", Device.Tablet, dark = false) { InlineTagShot() }

    @Test
    fun inlineTagTabletDark() = capture("write-inline-tag", Device.Tablet, dark = true) { InlineTagShot() }

    @Test
    fun inlineTagSmallPhoneLight() = capture("write-inline-tag", Device.SmallPhone, dark = false) { InlineTagShot() }

    @Test
    fun inlineTagSmallPhoneDark() = capture("write-inline-tag", Device.SmallPhone, dark = true) { InlineTagShot() }

    @Test
    fun inlineTagLargeFontPhoneLight() = capture("write-inline-tag", Device.Phone, dark = false, largeFont = true) { InlineTagShot() }

    @Test
    fun inlineTagLargeFontPhoneDark() = capture("write-inline-tag", Device.Phone, dark = true, largeFont = true) { InlineTagShot() }

    private val sampleComposerDraft =
        PlaceComposerDraft(
            text = "Lovely terrace in summer, cosy inside in winter. The hot chocolate is thick and not too sweet.",
            photos =
                listOf(
                    ComposerPhoto(
                        id = 1,
                        photo = PreparedPhoto(ByteArray(0), "image/jpeg", 4, 3, keptLocation = false, removedLocation = true),
                        alt = "Two cups of hot chocolate",
                    ),
                    ComposerPhoto(
                        id = 2,
                        photo = PreparedPhoto(ByteArray(0), "image/jpeg", 4, 3, keptLocation = false, removedLocation = false),
                    ),
                ),
            nextPhotoId = 3,
        )

    @Composable
    private fun ComposerShot(
        typedPosts: Boolean = false,
        publicExplained: Boolean = true,
    ) {
        Page(
            page,
            ownPlace,
            stop = SheetStop.Full,
            composerOpen = true,
            composerDraft = if (typedPosts) sampleComposerDraft.copy(rating = 4) else sampleComposerDraft,
            typedPosts = typedPosts,
            publicExplained = publicExplained,
        )
    }

    @Test
    fun composerFirstWritePhoneLight() =
        capture(
            "write-composer-first",
            Device.Phone,
            dark = false,
        ) { ComposerShot(publicExplained = false) }

    @Test
    fun composerFirstWritePhoneDark() = capture("write-composer-first", Device.Phone, dark = true) { ComposerShot(publicExplained = false) }

    @Test
    fun composerPhoneLight() = capture("write-composer", Device.Phone, dark = false) { ComposerShot() }

    @Test
    fun composerPhoneDark() = capture("write-composer", Device.Phone, dark = true) { ComposerShot() }

    @Test
    fun composerSmallPhoneLight() = capture("write-composer", Device.SmallPhone, dark = false) { ComposerShot() }

    @Test
    fun composerSmallPhoneDark() = capture("write-composer", Device.SmallPhone, dark = true) { ComposerShot() }

    @Test
    fun composerTabletLight() = capture("write-composer", Device.Tablet, dark = false) { ComposerShot() }

    @Test
    fun composerTabletDark() = capture("write-composer", Device.Tablet, dark = true) { ComposerShot() }

    @Test
    fun composerLargeFontPhoneLight() = capture("write-composer", Device.Phone, dark = false, largeFont = true) { ComposerShot() }

    @Test
    fun composerLargeFontPhoneDark() = capture("write-composer", Device.Phone, dark = true, largeFont = true) { ComposerShot() }

    @Test
    fun composerStarsPhoneLight() = capture("write-composer-stars", Device.Phone, dark = false) { ComposerShot(typedPosts = true) }

    @Test
    fun composerStarsPhoneDark() = capture("write-composer-stars", Device.Phone, dark = true) { ComposerShot(typedPosts = true) }

    @Test
    fun composerStarsTabletLight() = capture("write-composer-stars", Device.Tablet, dark = false) { ComposerShot(typedPosts = true) }

    @Test
    fun composerStarsTabletDark() = capture("write-composer-stars", Device.Tablet, dark = true) { ComposerShot(typedPosts = true) }

    @Test
    fun composerStarsLargeFontPhoneLight() =
        capture("write-composer-stars", Device.Phone, dark = false, largeFont = true) { ComposerShot(typedPosts = true) }

    @Test
    fun composerStarsLargeFontPhoneDark() =
        capture("write-composer-stars", Device.Phone, dark = true, largeFont = true) { ComposerShot(typedPosts = true) }

    @Composable
    private fun ListPageShot(newOpen: Boolean = false) {
        ListPage(
            state =
                ListPageState(
                    placeName = "Conditorei Schober",
                    lists =
                        listOf(
                            ListChoice(coffee, holds = true),
                            ListChoice(
                                OwnList("pubky://$me/priv/social/v1/posts/L2", Kept.Private, "Date ideas", listOf("geo:1,2")),
                                holds = false,
                            ),
                            ListChoice(OwnList("phone:1", Kept.Phone, "Sunday walks", emptyList()), holds = false),
                            ListChoice(
                                OwnList("pubky://$me/pub/social/v1/posts/L3", Kept.Public, "Old town", (1..100).map { "geo:$it,1" }),
                                holds = false,
                            ),
                        ),
                    newOpen = newOpen,
                    newName = if (newOpen) "Cake" else "",
                    newDescription = if (newOpen) "Worth the walk" else "",
                    newKept = Kept.Public,
                ),
            onToggle = {},
            onNewOpenChange = {},
            onNewNameChange = {},
            onNewDescriptionChange = {},
            onNewKeptChange = {},
            onCreate = {},
            onClose = {},
        )
    }

    @Test
    fun listPagePhoneLight() = capture("write-lists", Device.Phone, dark = false) { ListPageShot() }

    @Test
    fun listPagePhoneDark() = capture("write-lists", Device.Phone, dark = true) { ListPageShot() }

    @Test
    fun listPageTabletLight() = capture("write-lists", Device.Tablet, dark = false) { ListPageShot() }

    @Test
    fun listPageTabletDark() = capture("write-lists", Device.Tablet, dark = true) { ListPageShot() }

    /** At 200 % font a count that does not fit beside its badge goes under it ("0 places", "Full: ..."). */
    @Test
    fun listPageLargeFontPhoneLight() = capture("write-lists", Device.Phone, dark = false, largeFont = true) { ListPageShot() }

    @Test
    fun listPageLargeFontPhoneDark() = capture("write-lists", Device.Phone, dark = true, largeFont = true) { ListPageShot() }

    @Composable
    private fun ListPageEmptyShot() {
        ListPage(
            state = ListPageState(placeName = "Conditorei Schober", lists = emptyList(), newKept = Kept.Private),
            onToggle = {},
            onNewOpenChange = {},
            onNewNameChange = {},
            onNewDescriptionChange = {},
            onNewKeptChange = {},
            onCreate = {},
            onClose = {},
        )
    }

    @Test
    fun listPageEmptyPhoneLight() = capture("write-lists-empty", Device.Phone, dark = false) { ListPageEmptyShot() }

    @Test
    fun listPageEmptyPhoneDark() = capture("write-lists-empty", Device.Phone, dark = true) { ListPageEmptyShot() }

    @Test
    fun listPageEmptyTabletLight() = capture("write-lists-empty", Device.Tablet, dark = false) { ListPageEmptyShot() }

    @Test
    fun listPageEmptyTabletDark() = capture("write-lists-empty", Device.Tablet, dark = true) { ListPageEmptyShot() }

    @Test
    fun listPageNewPhoneLight() = capture("write-lists-new", Device.Phone, dark = false) { ListPageShot(newOpen = true) }

    @Test
    fun listPageNewPhoneDark() = capture("write-lists-new", Device.Phone, dark = true) { ListPageShot(newOpen = true) }

    @Test
    fun listPageNewTabletLight() = capture("write-lists-new", Device.Tablet, dark = false) { ListPageShot(newOpen = true) }

    @Test
    fun listPageNewTabletDark() = capture("write-lists-new", Device.Tablet, dark = true) { ListPageShot(newOpen = true) }

    @Test
    fun listPageNewLargeFontPhoneLight() =
        capture("write-lists-new", Device.Phone, dark = false, largeFont = true) { ListPageShot(newOpen = true) }

    @Test
    fun listPageNewLargeFontSmallPhoneLight() =
        capture("write-lists-new", Device.SmallPhone, dark = false, largeFont = true) { ListPageShot(newOpen = true) }

    @Test
    fun listPageNewLargeFontSplitPhoneLight() =
        capture("write-lists-new", Device.SplitPhone, dark = false, largeFont = true) { ListPageShot(newOpen = true) }

    @Composable
    private fun SavedScreenShot() {
        SavedScreen(
            state =
                SavedScreenState(
                    places =
                        listOf(
                            SavedRow(osm, "Conditorei Schober", Kept.Private, summary = "Café · Napfgasse 4, 8001 Zürich"),
                            SavedRow(
                                "https://maps.app.goo.gl/x1",
                                "Lindenhof",
                                Kept.Private,
                                pending = true,
                                summary = "Park · Altstadt, Zürich",
                            ),
                            SavedRow("geo:47.36667,8.55", null, Kept.Phone),
                            SavedRow(
                                "https://www.openstreetmap.org/node/1",
                                "Coop",
                                Kept.Private,
                                point = GeoPoint(47.37586, 8.54253),
                                summary = "Supermarket · Bahnhofbrücke 1, 8001 Zürich",
                            ),
                            // Saved on another device, before summaries: told from the other Coop by its point.
                            SavedRow("https://www.openstreetmap.org/node/2", "Coop", Kept.Phone, point = GeoPoint(47.36722, 8.54493)),
                        ),
                    lists = listOf(coffee, OwnList("phone:1", Kept.Phone, "Sunday walks", emptyList())),
                    signedIn = true,
                ),
            onOpen = { _, _ -> },
            onBack = {},
            onCreateList = { _, _, _ -> },
            onRemoveFromList = { _, _, _ -> },
            onDeleteList = {},
        )
    }

    @Test
    fun savedScreenPhoneLight() = capture("write-saved", Device.Phone, dark = false) { SavedScreenShot() }

    @Test
    fun savedScreenPhoneDark() = capture("write-saved", Device.Phone, dark = true) { SavedScreenShot() }

    @Test
    fun savedScreenTabletLight() = capture("write-saved", Device.Tablet, dark = false) { SavedScreenShot() }

    @Test
    fun savedScreenTabletDark() = capture("write-saved", Device.Tablet, dark = true) { SavedScreenShot() }

    @Test
    fun savedScreenLargeFontPhoneLight() = capture("write-saved", Device.Phone, dark = false, largeFont = true) { SavedScreenShot() }

    @Test
    fun savedScreenLargeFontPhoneDark() = capture("write-saved", Device.Phone, dark = true, largeFont = true) { SavedScreenShot() }

    @Test
    fun savedScreenLargeFontSmallPhoneLight() =
        capture("write-saved", Device.SmallPhone, dark = false, largeFont = true) { SavedScreenShot() }

    @Composable
    private fun SavedScreenEmptyShot() {
        SavedScreen(
            SavedScreenState(places = emptyList(), lists = emptyList(), signedIn = false, keptChoices = listOf(Kept.Phone)),
            onOpen = { _, _ -> },
            onBack = {},
            onCreateList = { _, _, _ -> },
        )
    }

    @Test
    fun savedScreenEmptyPhoneLight() = capture("write-saved-empty", Device.Phone, dark = false) { SavedScreenEmptyShot() }

    @Test
    fun savedScreenEmptyPhoneDark() = capture("write-saved-empty", Device.Phone, dark = true) { SavedScreenEmptyShot() }

    @Test
    fun savedScreenEmptyTabletLight() = capture("write-saved-empty", Device.Tablet, dark = false) { SavedScreenEmptyShot() }

    @Test
    fun savedScreenEmptyTabletDark() = capture("write-saved-empty", Device.Tablet, dark = true) { SavedScreenEmptyShot() }

    @Test
    fun savedScreenEmptyLargeFontPhoneLight() =
        capture("write-saved-empty", Device.Phone, dark = false, largeFont = true) { SavedScreenEmptyShot() }

    @Composable
    private fun SignInFirstShot() {
        AccountScreen(
            state = AccountState.SignedOut(),
            ringOnThisPhone = true,
            onSignIn = {},
            onOpenRing = {},
            onCancelSignIn = {},
            onRefresh = {},
            onSignOut = {},
            onBack = {},
            reason = WriteIntent.Tag.signInReason,
        )
    }

    @Test
    fun signInFirstPhoneLight() = capture("write-sign-in-first", Device.Phone, dark = false) { SignInFirstShot() }

    @Test
    fun signInFirstPhoneDark() = capture("write-sign-in-first", Device.Phone, dark = true) { SignInFirstShot() }

    @Test
    fun signInFirstTabletLight() = capture("write-sign-in-first", Device.Tablet, dark = false) { SignInFirstShot() }

    @Test
    fun signInFirstTabletDark() = capture("write-sign-in-first", Device.Tablet, dark = true) { SignInFirstShot() }
}
