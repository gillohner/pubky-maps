package to.pubky.maps.android

import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.RemoteImageContent
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.CollectionRevision
import to.pubky.maps.write.Kept
import to.pubky.maps.write.LocalBytesImage
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.PhotoInput
import to.pubky.maps.write.PhotoLaunchers
import to.pubky.maps.write.PhotoResult
import to.pubky.maps.write.PreparedPhoto
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState
import to.pubky.maps.you.YouScreen
import to.pubky.maps.you.YouUiState

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CollectionCoverAndShareTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val me = "8pinxsr5ctu1ou5ruzomw4fiz4fe1jybsr6o9dnb8jxcc7bpc3wo"
    private val schober = "https://www.openstreetmap.org/node/270803095"
    private val lindenhof = "https://www.openstreetmap.org/way/4"
    private val coverUri = "pubky://$me/pub/social/v1/files/cover1.jpg"
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
    private val samplePhoto = PreparedPhoto(jpeg, "image/jpeg", 1600, 900, keptLocation = false, removedLocation = false)

    private val publicWithCover =
        OwnList(
            uri = "pubky://$me/pub/social/v1/posts/0034A0000001",
            kept = Kept.Public,
            name = "Coffee in Zürich",
            items = listOf(schober, lindenhof),
            description = "Morning spots in the old town",
            coverImage = coverUri,
        )

    private val phoneNoCover =
        OwnList(
            uri = "phone:1",
            kept = Kept.Phone,
            name = "Sunday walk",
            items = listOf(lindenhof),
        )

    private fun screenState(lists: List<OwnList> = listOf(publicWithCover, phoneNoCover)) =
        SavedScreenState(
            places = emptyList(),
            lists = lists,
            names = mapOf(schober to "Conditorei Schober", lindenhof to "Lindenhof"),
            summaries = mapOf(schober to "Café · Napfgasse 4, 8001 Zürich", lindenhof to "Park · Altstadt, Zürich"),
            points = mapOf(schober to GeoPoint(47.37171, 8.54513), lindenhof to GeoPoint(47.3730, 8.5408)),
            signedIn = true,
            coverFiles = mapOf(coverUri to "file:///cover1.img"),
        )

    @Test
    fun editCollectionAddsCoverShowsPreviewAndSavesWithCover() {
        var report: ((PhotoResult) -> Unit)? = null
        val saved = mutableListOf<Pair<CollectionRevision, PreparedPhoto?>>()
        val photos =
            PhotoInput { onResult ->
                report = onResult
                PhotoLaunchers(
                    choose = { _, _ -> onResult(PhotoResult.Ready(samplePhoto)) },
                    take = { _ -> onResult(PhotoResult.Ready(samplePhoto)) },
                )
            }
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(
                    LocalBytesImage provides { _, desc, modifier, _, _ ->
                        Box(modifier.background(Brush.verticalGradient(listOf(Color(0xFF8DB6D9), Color(0xFF7A6A5A)))))
                    },
                ) {
                    SavedScreen(
                        state = screenState(listOf(phoneNoCover)),
                        onOpen = { _, _ -> },
                        onBack = {},
                        onUpdateListWithCover = { _, rev, cover -> saved += rev to cover },
                        photos = photos,
                        initialCollection = phoneNoCover.uri,
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Add cover photo").performClick()
        compose.onNodeWithText("Choose photo").performClick()

        compose.onNodeWithText("Change photo").assertExists()
        compose.onNodeWithText("Remove cover").assertExists()
        compose.onNodeWithText("Save").assertIsEnabled().performClick()

        assertEquals(1, saved.size)
        assertEquals(samplePhoto, saved.single().second)
        assertTrue(report != null)
    }

    @Test
    fun editCollectionRemovesExistingCoverAndPromptsDiscardOnClose() {
        val saved = mutableListOf<Pair<CollectionRevision, PreparedPhoto?>>()
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(LocalRemoteImage provides StandInImage) {
                    SavedScreen(
                        state = screenState(),
                        onOpen = { _, _ -> },
                        onBack = {},
                        onUpdateListWithCover = { _, rev, cover -> saved += rev to cover },
                        initialCollection = publicWithCover.uri,
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.onNodeWithText("Remove cover").performClick()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithText("Discard changes?").assertExists()
        compose.onNodeWithText("Keep editing").performClick()

        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        assertEquals(1, saved.size)
        assertTrue(saved.single().first.setCoverImage)
        assertNull(saved.single().first.coverImage)
        assertNull(saved.single().second)
    }

    @Test
    fun shareButtonShowsOnPhoneCollectionsAsPlainTextWithoutPubkyUriAndHidesWhenEmpty() {
        val shared = mutableListOf<String>()
        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    state = screenState(),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onShareText = { shared += it },
                    onShowOnMap = {},
                    onUpdateListWithCover = { _, _, _ -> },
                    initialCollection = phoneNoCover.uri,
                )
            }
        }
        compose.onNodeWithText("Show on map").assertExists()
        compose.onNodeWithText("Share").assertExists().performClick()
        assertEquals(
            listOf("Sunday walk\n\nLindenhof\nhttps://www.openstreetmap.org/way/4"),
            shared,
        )
    }

    @Test
    fun shareButtonIsHiddenOnEmptyCollections() {
        val empty = phoneNoCover.copy(uri = "phone:empty", items = emptyList())
        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    state = screenState(listOf(empty)),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onShareText = {},
                    initialCollection = empty.uri,
                )
            }
        }
        compose.onNodeWithText("Share").assertDoesNotExist()
    }

    @Test
    fun collectionCoverAppearsOnCollectionPageOverviewAndYouScreen() {
        val requestedUrls = mutableListOf<String>()
        val recorder: RemoteImageContent = { url, desc, modifier, placeholder, scale, onError ->
            requestedUrls += url
            StandInImage(url, desc, modifier, placeholder, scale, onError)
        }
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(LocalRemoteImage provides recorder) {
                    YouScreen(
                        state =
                            YouUiState(
                                account =
                                    AccountState.SignedIn(
                                        AccountUser(me, "Ada"),
                                        CachedAccount(me, "Ada", 1, emptyList(), emptyList()),
                                        Connection.Online,
                                    ),
                                collections = listOf(publicWithCover),
                                coverFiles = mapOf(coverUri to "file:///cover1.img"),
                            ),
                        onBack = {},
                        onOpenSettings = {},
                        onOpenCollection = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        assertTrue("expected cached cover file URL, got $requestedUrls", "file:///cover1.img" in requestedUrls)
    }

    @Test
    fun editCollectionShowsPublicCoverRetentionHelpOnlyForPublicCollectionsWithCover() {
        val publicNoCover =
            publicWithCover.copy(
                uri = "pubky://$me/pub/social/v1/posts/0034A0000002",
                name = "Public without cover",
                coverImage = null,
            )
        val privateWithCover =
            phoneNoCover.copy(
                uri = "pubky://$me/priv/social/v1/posts/L2",
                kept = Kept.Private,
                name = "Private walk",
                coverImage = "pubky://$me/priv/pubky.maps/covers/cover2.jpg",
            )
        val phoneWithCover =
            phoneNoCover.copy(
                name = "Sunday walk",
                coverImage = "file:///phone-cover.jpg",
            )
        val note = "Stays on your homeserver when removed"
        val photos =
            PhotoInput { onResult ->
                PhotoLaunchers(
                    choose = { _, _ -> onResult(PhotoResult.Ready(samplePhoto)) },
                    take = { _ -> onResult(PhotoResult.Ready(samplePhoto)) },
                )
            }
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(
                    LocalRemoteImage provides StandInImage,
                    LocalBytesImage provides { _, _, modifier, _, _ ->
                        Box(modifier.background(Brush.verticalGradient(listOf(Color(0xFF8DB6D9), Color(0xFF7A6A5A)))))
                    },
                ) {
                    SavedScreen(
                        state = screenState(listOf(publicWithCover, publicNoCover, privateWithCover, phoneWithCover)),
                        onOpen = { _, _ -> },
                        onBack = {},
                        onUpdateListWithCover = { _, _, _ -> },
                        photos = photos,
                    )
                }
            }
        }
        compose.onNodeWithText("Coffee in Zürich").performClick()
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.onNodeWithText(note).assertExists()

        compose.onNodeWithText("Remove cover").performClick()
        compose.onNodeWithText(note).assertDoesNotExist()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithText("Discard").performClick()
        compose.onNodeWithContentDescription("Back").performClick()

        compose.onNodeWithText("Public without cover").performClick()
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.onNodeWithText(note).assertDoesNotExist()
        compose.onNodeWithText("Add cover photo").performClick()
        compose.onNodeWithText("Choose photo").performClick()
        compose.onNodeWithText(note).assertExists()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithText("Discard").performClick()
        compose.onNodeWithContentDescription("Back").performClick()

        compose.onNodeWithText("Private walk").performClick()
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.onNodeWithText(note).assertDoesNotExist()

        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithContentDescription("Back").performClick()
        compose.onNodeWithText("Sunday walk").performClick()
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.onNodeWithText(note).assertDoesNotExist()
    }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun captureEditCover(
        file: String,
        dark: Boolean = false,
        largeFont: Boolean = false,
        tablet: Boolean = false,
    ) {
        val theme = if (dark) "dark" else "light"
        val variant = if (largeFont) "-large-font" else ""
        val dev = if (tablet) "tablet" else "phone"
        compose.setContent {
            ScreenshotTheme {
                CompositionLocalProvider(LocalRemoteImage provides StandInImage) {
                    SavedScreen(
                        state = screenState(),
                        onOpen = { _, _ -> },
                        onBack = {},
                        onUpdateListWithCover = { _, _, _ -> },
                        photos = PhotoInput { PhotoLaunchers(choose = { _, _ -> }, take = { _ -> }) },
                        initialCollection = publicWithCover.uri,
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/$file$variant-$dev-$theme.png")
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun editCoverPhoneLight() = captureEditCover("write-saved-edit-collection-cover", dark = false)

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-mdpi")
    fun editCoverPhoneDark() = captureEditCover("write-saved-edit-collection-cover", dark = true)

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun editCoverTabletLight() = captureEditCover("write-saved-edit-collection-cover", tablet = true, dark = false)

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun editCoverTabletDark() = captureEditCover("write-saved-edit-collection-cover", tablet = true, dark = true)

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi", fontScale = 2f)
    fun editCoverLargeFont() = captureEditCover("write-saved-edit-collection-cover", largeFont = true)
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CollectionCoverScreenshotTest {
    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        Tablet(1280, 800),
    }

    private val me = "8pinxsr5ctu1ou5ruzomw4fiz4fe1jybsr6o9dnb8jxcc7bpc3wo"
    private val schober = "https://www.openstreetmap.org/node/270803095"
    private val lindenhof = "https://www.openstreetmap.org/way/4"
    private val coverUri = "pubky://$me/pub/social/v1/files/cover1.jpg"

    private val publicWithCover =
        OwnList(
            uri = "pubky://$me/pub/social/v1/posts/0034A0000001",
            kept = Kept.Public,
            name = "Coffee in Zürich",
            items = listOf(schober, lindenhof),
            description = "Morning spots in the old town",
            coverImage = coverUri,
        )

    private val phoneNoCover =
        OwnList(
            uri = "phone:1",
            kept = Kept.Phone,
            name = "Sunday walk",
            items = listOf(lindenhof),
        )

    private val state =
        SavedScreenState(
            places = emptyList(),
            lists = listOf(publicWithCover, phoneNoCover),
            names = mapOf(schober to "Conditorei Schober", lindenhof to "Lindenhof"),
            summaries = mapOf(schober to "Café · Napfgasse 4, 8001 Zürich", lindenhof to "Park · Altstadt, Zürich"),
            points = mapOf(schober to GeoPoint(47.37171, 8.54513)),
            signedIn = true,
            coverFiles = mapOf(coverUri to "file:///cover1.img"),
        )

    @OptIn(ExperimentalRoborazziApi::class)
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

    @Composable
    private fun OpenCollectionWithCover() {
        SavedScreen(
            state = state,
            onOpen = { _, _ -> },
            onBack = {},
            onShareFile = {},
            onShareText = {},
            onRemoveFromList = { _, _, _ -> },
            onDeleteList = {},
            onShowOnMap = {},
            onUpdateListWithCover = { _, _, _ -> },
            initialCollection = publicWithCover.uri,
        )
    }

    @Test
    fun openCoverPhoneLight() = capture("write-saved-collection-cover", Device.Phone, dark = false) { OpenCollectionWithCover() }

    @Test
    fun openCoverPhoneDark() = capture("write-saved-collection-cover", Device.Phone, dark = true) { OpenCollectionWithCover() }

    @Test
    fun openCoverTabletLight() = capture("write-saved-collection-cover", Device.Tablet, dark = false) { OpenCollectionWithCover() }

    @Test
    fun openCoverTabletDark() = capture("write-saved-collection-cover", Device.Tablet, dark = true) { OpenCollectionWithCover() }

    @Test
    fun openCoverLargeFont() =
        capture("write-saved-collection-cover", Device.Phone, dark = false, largeFont = true) { OpenCollectionWithCover() }

    @Test
    fun overviewWithCoverPhoneLight() =
        capture("write-saved-cover-overview", Device.Phone, dark = false) {
            SavedScreen(
                state = state,
                onOpen = { _, _ -> },
                onBack = {},
                onCreateList = { _, _, _ -> },
            )
        }

    @Test
    fun youWithCoverPhoneLight() =
        capture("you-collection-cover", Device.Phone, dark = false) {
            YouScreen(
                state =
                    YouUiState(
                        account =
                            AccountState.SignedIn(
                                AccountUser(me, "Ada"),
                                CachedAccount(me, "Ada", 1, emptyList(), emptyList()),
                                Connection.Online,
                            ),
                        collections = listOf(publicWithCover, phoneNoCover),
                        coverFiles = mapOf(coverUri to "file:///cover1.img"),
                    ),
                onBack = {},
                onOpenSettings = {},
                onOpenCollection = {},
            )
        }
}
