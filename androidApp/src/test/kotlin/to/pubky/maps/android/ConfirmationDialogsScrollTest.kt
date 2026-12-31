package to.pubky.maps.android

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.LayoutDirection
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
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
import to.pubky.maps.AppInfo
import to.pubky.maps.account.AccountScreen
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.account.accountPlaceLabel
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.Service
import to.pubky.maps.config.VehicleDimension
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.settings.ExperimentalScreen
import to.pubky.maps.settings.ServerListScreen
import to.pubky.maps.settings.SettingsScreen
import to.pubky.maps.settings.SignInAgainDialog
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.settings.VehicleDimensionDialog
import to.pubky.maps.typed.TypedContent
import to.pubky.maps.typed.TypedPlaceUi
import to.pubky.maps.typed.TypedPostView
import to.pubky.maps.typed.summarize
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.OwnPlace
import to.pubky.maps.write.OwnPost
import to.pubky.maps.write.OwnTypedPost
import to.pubky.maps.write.PaidHow
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.you.EditPostPage
import to.pubky.maps.you.YouPostItem
import to.pubky.maps.you.YouScreen
import to.pubky.maps.you.youUiState

/**
 * Verifies that all confirmation, settings, and editor-discard [androidx.compose.material3.AlertDialog]s
 * scroll cleanly on short landscape and narrow 200 %-font screens so their message, error hints, and
 * action buttons stay reachable without clipping.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class ConfirmationDialogsScrollTest {
    @get:Rule
    val compose = createComposeRule()

    private val pk = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
    private val user = AccountUser(pk, "Ada Lovelace")

    private fun assertDialogScrollsTo(substring: String) {
        val scrollNode = compose.onNode(hasScrollAction() and hasAnyAncestor(isDialog()))
        val axis = scrollNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        val maxScroll = axis?.maxValue() ?: 0f
        assertTrue(
            "Expected scrollable dialog overflow for '$substring' (axis=$axis)",
            maxScroll > 0f,
        )
        scrollNode.performScrollToNode(hasText(substring, substring = true))
        scrollNode.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, maxScroll) }
        val afterAxis = scrollNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        assertTrue(
            "Expected dialog scroll offset > 0 after scrolling to '$substring' (afterAxis=$afterAxis)",
            afterAxis != null && afterAxis.value() > 0f,
        )
        compose.onNode(hasText(substring, substring = true) and hasAnyAncestor(isDialog())).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w280dp-h290dp-notnight-mdpi", fontScale = 2f)
    fun accountSignOutDialogScrollsOnShortLargeFontScreen() {
        var signedOut = 0
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        compose.setContent {
            PubkyMapsTheme {
                AccountScreen(
                    state = AccountState.SignedIn(user, cached, Connection.Online),
                    ringOnThisPhone = false,
                    onSignIn = {},
                    onOpenRing = {},
                    onCancelSignIn = {},
                    onRefresh = {},
                    onSignOut = { signedOut++ },
                    onBack = {},
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Sign out"))
        compose.onNodeWithText("Sign out").performClick()
        assertDialogScrollsTo("homeserver")
        compose.onNodeWithText("Keep signed in").assertIsDisplayed()
        compose
            .onAllNodesWithText("Sign out")
            .onLast()
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, signedOut)
    }

    @Test
    @Config(qualifiers = "w480dp-h320dp-notnight-mdpi", fontScale = 2f)
    fun experimentalSignInAgainOfferDialogScrollsOnShortLandscapeLargeFontScreen() {
        var signIns = 0
        compose.setContent {
            PubkyMapsTheme {
                ExperimentalScreen(
                    settings = AppSettings(typedPosts = true),
                    grant = TypedPostsGrant.NotAllowed,
                    onTypedPostsChange = {},
                    onOpenService = {},
                    onSignInAgain = { signIns++ },
                    onBack = {},
                    dialog = SignInAgainDialog.Offer,
                    onDialogDone = {},
                )
            }
        }
        assertDialogScrollsTo("allow it")
        captureScreenRoboImage("screenshots/experimental-sign-in-again-large-font-landscape-light.png")
        compose.onNodeWithText("Not now").assertIsDisplayed()
        compose
            .onAllNodesWithText("Sign in again")
            .onLast()
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, signIns)
    }

    @Test
    @Config(qualifiers = "w280dp-h280dp-notnight-mdpi", fontScale = 2f)
    fun experimentalSignInAgainAfterWaitingDialogScrollsInRtl() {
        var closed = 0
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                PubkyMapsTheme {
                    ExperimentalScreen(
                        settings = AppSettings(typedPosts = true),
                        grant = TypedPostsGrant.NotAllowed,
                        onTypedPostsChange = {},
                        onOpenService = {},
                        onSignInAgain = {},
                        onBack = {},
                        dialog = SignInAgainDialog.AfterWaiting(waiting = 2),
                        onDialogDone = { closed++ },
                    )
                }
            }
        }
        assertDialogScrollsTo("they are sent")
        compose.onNodeWithText("OK").assertIsDisplayed().performClick()
        assertEquals(1, closed)
    }

    @Test
    @Config(qualifiers = "w280dp-h320dp-notnight-mdpi", fontScale = 2f)
    fun serverListResetDialogScrollsOnShortLargeFontScreen() {
        var updated: AppSettings? = null
        val custom =
            (
                AppSettings().withServerAdded(
                    Service.Valhalla,
                    "https://route.example.org",
                    "Example",
                ) as AppSettings.AddServerResult.Added
            ).settings
        compose.setContent {
            PubkyMapsTheme {
                ServerListScreen(
                    service = Service.Valhalla,
                    settings = custom,
                    onUpdate = { transform -> updated = transform(custom) },
                    onAddServer = {},
                    onBack = {},
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Reset to defaults"))
        compose.onNodeWithText("Reset to defaults").performClick()
        assertDialogScrollsTo("back to the start")
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNodeWithText("Reset").assertIsDisplayed().performClick()
        assertTrue(updated?.isDefaultServerList(Service.Valhalla) == true)
    }

    @Test
    @Config(qualifiers = "w280dp-h250dp-notnight-mdpi", fontScale = 2f)
    fun settingsClearSearchHistoryDialogScrollsOnShortLargeFontScreen() {
        var cleared = 0
        compose.setContent {
            PubkyMapsTheme {
                SettingsScreen(
                    appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
                    settings = AppSettings(),
                    onOpenServers = {},
                    onOpenStoredOnline = {},
                    onOpenOpenIn = {},
                    onThemeChange = {},
                    onOpenLicences = {},
                    onBack = {},
                    recentSearchCount = 3,
                    onClearRecentSearches = { cleared++ },
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Clear search history"))
        compose.onNodeWithText("Clear search history").performClick()
        assertDialogScrollsTo("from this phone")
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNodeWithText("Clear").assertIsDisplayed().performClick()
        assertEquals(1, cleared)
    }

    @Test
    @Config(qualifiers = "w280dp-h230dp-notnight-mdpi", fontScale = 1f)
    fun vehicleDimensionDialogScrollsWithErrorWhenShort() {
        var saved: Double? = -1.0
        compose.setContent {
            PubkyMapsTheme {
                VehicleDimensionDialog(
                    dimension = VehicleDimension.Height,
                    initialCanonical = 2.4,
                    distanceUnit = DistanceUnit.Kilometres,
                    onSave = { saved = it },
                    onDismiss = {},
                )
            }
        }
        compose.onNode(hasSetTextAction()).performTextInput("99")
        compose.onNodeWithText("Save").performClick()
        assertDialogScrollsTo("between")
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear").performClick()
        compose.onNodeWithText("Save").performClick()
        assertEquals(null, saved)
    }

    @Test
    fun vehicleDimensionDialogScrollsOnShortLandscapeLargeFontScreen() {
        // OutlinedTextField inside AlertDialog at 200 % font triggers Robolectric's dialog relayout loop under
        // Espresso waitForIdle, so captureRoboImage verifies the 480x320 large-font layout directly; interaction
        // and validation stay covered in MyVehicleInteractionTest.
        captureRoboImage(
            filePath = "screenshots/my-vehicle-dimension-large-font-landscape-light.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = 480, heightDp = 320)
                    fontScale(2f)
                },
        ) {
            ScreenshotTheme {
                VehicleDimensionDialog(
                    dimension = VehicleDimension.Height,
                    initialCanonical = 2.4,
                    distanceUnit = DistanceUnit.Kilometres,
                    onSave = {},
                    onDismiss = {},
                )
            }
        }
    }

    @Test
    @Config(qualifiers = "w280dp-h320dp-notnight-mdpi", fontScale = 2f)
    fun editCollectionDiscardDialogScrollsOnShortLargeFontScreen() {
        var closed = 0
        val list = OwnList("pubky://$pk/pub/social/v1/posts/1", Kept.Public, "Coffee", items = emptyList())
        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    state = SavedScreenState(places = emptyList(), lists = listOf(list), signedIn = true),
                    onOpen = { _, _ -> },
                    onBack = { closed++ },
                    onUpdateList = { _, _ -> },
                    initialCollection = list.uri,
                )
            }
        }
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.onNode(hasSetTextAction() and hasText("Coffee")).performTextInput(" spots")
        compose.onNodeWithContentDescription("Close").performClick()
        assertDialogScrollsTo("not been saved")
        compose.onNodeWithText("Keep editing").assertIsDisplayed()
        compose.onNodeWithText("Discard").assertIsDisplayed().performClick()
        assertEquals(0, compose.onAllNodesWithText("Discard changes?").fetchSemanticsNodes().size)
        compose.onNodeWithContentDescription("Edit collection").assertIsDisplayed()
        assertEquals(0, closed)
    }

    @Test
    @Config(qualifiers = "w280dp-h280dp-notnight-mdpi", fontScale = 2f)
    fun savedDeleteCollectionDialogScrollsOnShortLargeFontScreen() {
        var deleted = 0
        val place = "https://www.openstreetmap.org/node/270803095"
        val list =
            OwnList(
                uri = "pubky://$pk/pub/social/v1/posts/1",
                kept = Kept.Public,
                name = "Coffee in Zürich",
                items = listOf(place),
                otherItems = 2,
            )
        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    state =
                        SavedScreenState(
                            places = emptyList(),
                            lists = listOf(list),
                            names = mapOf(place to "Conditorei Schober"),
                            points = mapOf(place to GeoPoint(47.37171, 8.54513)),
                            signedIn = true,
                        ),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onDeleteList = { deleted++ },
                    initialCollection = list.uri,
                )
            }
        }
        compose.onNodeWithContentDescription("Delete collection").performClick()
        assertDialogScrollsTo("removed too")
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNodeWithText("Delete").assertIsDisplayed().performClick()
        assertEquals(1, deleted)
    }

    @Test
    @Config(qualifiers = "w280dp-h320dp-notnight-mdpi", fontScale = 2f)
    fun editPostDiscardDialogScrollsOnShortLargeFontScreen() {
        var closed = 0
        val cafe = "https://www.openstreetmap.org/node/270803095"
        val item =
            YouPostItem(
                place = cafe,
                placeName = "Conditorei Schober",
                text = "Best espresso",
                at = 1_795_560_000_000L,
                photo = false,
                pending = false,
                uri = "pubky://$pk/pub/social/v1/posts/n1",
                rawPost = OwnPost(cafe, "Best espresso", 1_795_560_000_000L, uri = "pubky://$pk/pub/social/v1/posts/n1", kind = "note"),
                hasText = true,
                canEdit = true,
                canDelete = true,
            )
        compose.setContent {
            PubkyMapsTheme {
                EditPostPage(
                    item = item,
                    nexusServers = emptyList(),
                    onSave = {},
                    onClose = { closed++ },
                )
            }
        }
        compose.onNode(hasSetTextAction() and hasText("Best espresso")).performTextInput(" in town")
        compose.onNodeWithContentDescription("Close").performClick()
        assertDialogScrollsTo("not been saved")
        compose.onNodeWithText("Keep editing").assertIsDisplayed()
        compose.onNodeWithText("Discard").assertIsDisplayed().performClick()
        assertEquals(1, closed)
    }

    @Test
    @Config(qualifiers = "w280dp-h280dp-notnight-mdpi", fontScale = 2f)
    fun youDeletePostDialogWithPhotosScrollsOnShortLargeFontScreen() {
        val deleted = mutableListOf<YouPostItem>()
        val cafe = "https://www.openstreetmap.org/node/270803095"
        val postUri = "pubky://$pk/pub/social/v1/posts/p1"
        val post =
            OwnPost(
                place = cafe,
                text = "Sunny courtyard",
                at = 1_795_560_000_000L,
                uri = postUri,
                kind = "image",
                attachments = listOf("pubky://$pk/pub/social/v1/files/img1.jpg"),
            )
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        val own = OwnData(posts = listOf(post), names = mapOf(cafe to "Conditorei Schober"))
        compose.setContent {
            PubkyMapsTheme {
                YouScreen(
                    state =
                        youUiState(
                            account = AccountState.SignedIn(user, cached, Connection.Online),
                            own = own,
                            placeLabel = { place -> accountPlaceLabel(place, own.names, normalize = { it }) },
                            settings = AppSettings(typedPosts = false),
                        ),
                    onBack = {},
                    onOpenSettings = {},
                    onOpenAccount = {},
                    onOpenPlace = {},
                    onOpenAllBookmarks = {},
                    onOpenCollection = {},
                    onOpenAllCollections = {},
                    onEditPost = { _, _ -> },
                    onDeletePost = { deleted += it },
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Sunny courtyard", substring = true))
        compose.onNodeWithContentDescription("Post options").performClick()
        compose.onNodeWithText("Delete").performClick()
        assertDialogScrollsTo("for a while")
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNodeWithText("Delete").assertIsDisplayed().performClick()
        assertEquals(listOf(postUri), deleted.map { it.uri })
    }

    @Test
    @Config(qualifiers = "w280dp-h300dp-notnight-mdpi", fontScale = 2f)
    fun youDeleteRatingDialogScrollsInRtl() {
        val cafe = "https://www.openstreetmap.org/node/270803095"
        val ratingUri = "pubky://$pk/pub/maps/v1/posts/r1"
        val rating =
            OwnTypedPost(
                place = cafe,
                draft = TypedDraft.Rating(9, "Great coffee"),
                at = 1_795_560_000_000L,
                uri = ratingUri,
            )
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        val own = OwnData(typedPosts = listOf(rating), names = mapOf(cafe to "Conditorei Schober"))
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                PubkyMapsTheme {
                    YouScreen(
                        state =
                            youUiState(
                                account = AccountState.SignedIn(user, cached, Connection.Online),
                                own = own,
                                placeLabel = { place -> accountPlaceLabel(place, own.names, normalize = { it }) },
                                settings = AppSettings(typedPosts = false),
                            ),
                        onBack = {},
                        onOpenSettings = {},
                        onOpenAccount = {},
                        onOpenPlace = {},
                        onOpenAllBookmarks = {},
                        onOpenCollection = {},
                        onOpenAllCollections = {},
                        onDeletePost = {},
                    )
                }
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Great coffee", substring = true))
        compose.onNodeWithContentDescription("Delete rating").performClick()
        assertDialogScrollsTo("for a while")
        compose.onNodeWithText("Delete").assertIsDisplayed()
        compose.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        compose.onAllNodesWithText("Delete this rating?").let { assertEquals(0, it.fetchSemanticsNodes().size) }
    }

    @Test
    @Config(qualifiers = "w280dp-h340dp-notnight-mdpi", fontScale = 2f)
    fun typedPostDeleteDialogScrollsOnShortLargeFontScreen() {
        var deletedUri: String? = null
        val cafe = "https://www.openstreetmap.org/node/270803095"
        val postUri = "pubky://$pk/pub/maps/v1/posts/p1"
        val posts =
            listOf(
                TypedPostView(
                    uri = postUri,
                    author = pk,
                    createdAt = 1_795_600_000_000,
                    parent = cafe,
                    content = TypedContent.Paid(true, listOf(PaidHow.Lightning), at = 1_795_600_000_000),
                ),
            )
        compose.setContent {
            PubkyMapsTheme {
                PlaceSections(
                    page =
                        PlacePageState(
                            PlaceRef(
                                uri = cafe,
                                name = "Conditorei Schober",
                                point = GeoPoint(47.37171, 8.54513),
                                osm = null,
                                source = PlaceSource.Map,
                            ),
                            loading = emptySet(),
                        ),
                    context =
                        PlacePageContext(
                            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
                            nowMillis = 1_795_608_000_000,
                            timeZone = TimeZone.UTC,
                            language = "en",
                            distance = null,
                        ),
                    actions =
                        PlacePageActions(
                            onClose = {},
                            onShare = {},
                            openIn = emptyList(),
                            onOpenIn = {},
                            onOpenLink = {},
                            onLoadMorePosts = {},
                            writes =
                                PlaceWriteActions(
                                    own = OwnPlace.None,
                                    viewer = pk,
                                    onToggleSave = {},
                                    onTag = {},
                                    onToggleTag = {},
                                    onPost = {},
                                    onPhoto = {},
                                    onAddToList = {},
                                    onTypedPost = {},
                                ),
                            typed =
                                TypedPlaceUi(
                                    summary = summarize(posts, 1_795_608_000_000),
                                    mine = posts,
                                    loading = false,
                                    unreachable = false,
                                    canDelete = true,
                                    onDelete = { deletedUri = it },
                                ),
                        ),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            }
        }
        compose.onNodeWithContentDescription("Delete typed post").performScrollTo().performClick()
        compose.onNodeWithText("Delete this typed post?").assertExists()
        assertDialogScrollsTo("for a while")
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNodeWithText("Delete").assertIsDisplayed().performClick()
        assertEquals(postUri, deletedUri)
    }
}
