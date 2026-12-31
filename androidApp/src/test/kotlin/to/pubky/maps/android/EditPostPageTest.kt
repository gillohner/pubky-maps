package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.datetime.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.RemoteImageContent
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.write.EditPostAttachment
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.OwnPost
import to.pubky.maps.write.PhotoInput
import to.pubky.maps.write.PhotoLaunchers
import to.pubky.maps.write.PhotoResult
import to.pubky.maps.write.PreparedPhoto
import to.pubky.maps.write.formatSleptHerePost
import to.pubky.maps.you.EditPostPage
import to.pubky.maps.you.EditPostSubmission
import to.pubky.maps.you.MyPostsScreen
import to.pubky.maps.you.YouPostItem
import to.pubky.maps.you.youUiState

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EditPostPageTest {
    @get:Rule
    val compose = createComposeRule()

    private val pk = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
    private val user = AccountUser(pk, "Ada")
    private val cafe = "https://www.openstreetmap.org/node/270803095"
    private val file1 = "pubky://$pk/pub/social/v1/files/0035B1.jpg"
    private val file2 = "pubky://$pk/pub/social/v1/files/0035B2.jpg"
    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x01, 0x02)

    private val fakeImages: RemoteImageContent = { _, description, modifier, _, _, _ ->
        Box(modifier.semantics { description?.let { contentDescription = it } })
    }

    private fun noteItem(text: String = "Best espresso in town") =
        YouPostItem(
            place = cafe,
            placeName = "Conditorei Schober",
            text = text,
            at = 1_795_560_000_000L,
            photo = false,
            pending = false,
            uri = "pubky://$pk/pub/social/v1/posts/n1",
            rawPost = OwnPost(cafe, text, 1_795_560_000_000L, uri = "pubky://$pk/pub/social/v1/posts/n1", kind = "note"),
            hasText = text.isNotBlank(),
            canEdit = true,
            canDelete = true,
        )

    private fun photoItem(
        caption: String = "",
        attachments: List<String> = listOf(file1, file2),
        alts: List<String?> = listOf("Counter", null),
    ) = YouPostItem(
        place = cafe,
        placeName = "Conditorei Schober",
        text = caption.ifBlank { "${attachments.size} photos" },
        at = 1_795_560_000_000L,
        photo = true,
        pending = false,
        uri = "pubky://$pk/pub/social/v1/posts/i1",
        photoAttachments = attachments,
        attachmentAlts = alts,
        rawPost =
            OwnPost(
                cafe,
                caption,
                1_795_560_000_000L,
                uri = "pubky://$pk/pub/social/v1/posts/i1",
                attachments = attachments,
                attachmentAlts = alts,
                kind = "image",
            ),
        hasText = caption.isNotBlank(),
        canEdit = true,
        canDelete = true,
    )

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun noteValidationSaveDisableAndDiscardDialogOnClose() {
        var saved: EditPostSubmission? = null
        var closed = 0
        compose.setContent {
            PubkyMapsTheme {
                EditPostPage(
                    item = noteItem("Original review"),
                    nexusServers = emptyList(),
                    onSave = { saved = it },
                    onClose = { closed++ },
                )
            }
        }

        // Heading and touch target check.
        compose.onNode(isHeading() and hasText("Edit post")).assertIsDisplayed()
        val closeTouch = compose.onNodeWithContentDescription("Close").fetchSemanticsNode().touchBoundsInRoot
        with(compose.density) {
            assertTrue(closeTouch.width.toDp() >= TouchTarget - 0.5.dp)
            assertTrue(closeTouch.height.toDp() >= TouchTarget - 0.5.dp)
        }

        // Unchanged text keeps Save disabled; closing with no edits does not ask for confirmation.
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithText("Best espresso in town").assertDoesNotExist()
        compose.onNodeWithText("Original review").assertIsDisplayed()

        // Blank text disables Save.
        compose.onNode(hasSetTextAction()).performTextClearance()
        compose.onNode(hasSetTextAction()).performTextInput("   ")
        compose.onNodeWithText("Save").assertIsNotEnabled()

        // Back/Close with unsaved edit shows Discard dialog; Keep editing preserves text.
        Espresso.pressBack()
        compose.onNodeWithText("Discard changes?").assertIsDisplayed()
        compose.onNodeWithText("Keep editing").performClick()
        compose.onNodeWithText("Save").assertIsNotEnabled()

        // Valid edit enables Save and returns updated text with null keepAttachments on note.
        compose.onNode(hasSetTextAction()).performTextReplacement("Quiet courtyard seating")
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        assertEquals("Quiet courtyard seating", saved?.text)
        assertEquals(null, saved?.keptAttachments)
        assertEquals(0, closed)

        // Unsaved edit -> Discard calls onClose.
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithText("Discard changes?").assertIsDisplayed()
        compose.onNodeWithText("Discard").performClick()
        assertEquals(1, closed)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun captionlessPhotoEditOpensEmptyEditsAltAddsAndGuardsSolePhoto() {
        var deliverResult: ((PhotoResult) -> Unit)? = null
        val photoInput =
            PhotoInput(
                rememberLaunchers = { onResult ->
                    deliverResult = onResult
                    PhotoLaunchers(choose = { _, _ -> }, take = null)
                },
            )
        var saved: EditPostSubmission? = null
        compose.setContent {
            CompositionLocalProvider(LocalRemoteImage provides fakeImages) {
                PubkyMapsTheme {
                    EditPostPage(
                        item = photoItem(caption = "", attachments = listOf(file1, file2), alts = listOf("Counter", null)),
                        nexusServers = listOf("https://nexus.example.org"),
                        onSave = { saved = it },
                        onClose = {},
                        photos = photoInput,
                        maxPhotoAttachments = 4,
                    )
                }
            }
        }

        // Caption-less photo opens with empty input, never "2 photos" summary.
        compose.onAllNodesWithText("2 photos").assertCountEquals(0)
        compose.onNodeWithText("Caption (optional)").assertIsDisplayed()
        compose.onNode(hasSetTextAction() and hasText("")).assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsNotEnabled()

        // Both photos have remove badges while count > 1, and badges meet 48dp touch target.
        val removeFirst = compose.onNodeWithContentDescription("Remove photo 1")
        val removeBounds = removeFirst.getUnclippedBoundsInRoot()
        assertTrue(removeBounds.right - removeBounds.left >= TouchTarget - 0.5.dp)
        assertTrue(removeBounds.bottom - removeBounds.top >= TouchTarget - 0.5.dp)

        // Remove photo 2 -> only photo 1 remains and sole-photo remove badge disappears.
        compose.onNodeWithContentDescription("Remove photo 2").performClick()
        compose.onAllNodesWithContentDescription("Remove photo 1").assertCountEquals(0)
        compose.onNodeWithText("Save").assertIsEnabled()

        // Edit alt text on kept photo 1.
        compose
            .onNode(
                SemanticsMatcher("edit alt 1") {
                    it.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)?.label == "Edit alt text for photo 1"
                },
            ).performClick()
        compose.onNodeWithText("Alt text for photo 1 (optional)").assertIsDisplayed()
        compose.onNode(hasText("Counter") and hasSetTextAction()).performTextReplacement("Marble counter")
        compose.onNodeWithContentDescription("Done").performClick()

        // Add a new photo with alt text.
        compose.onNodeWithText("Add photos").performClick()
        compose.runOnUiThread {
            deliverResult?.invoke(
                PhotoResult.Ready(
                    listOf(PreparedPhoto(jpeg, "image/jpeg", 4, 3, keptLocation = false, removedLocation = false)),
                ),
            )
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Remove photo 2").assertExists()

        // Save produces 1 kept attachment with updated alt + 1 added photo + empty caption.
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        val result = requireNotNull(saved)
        assertEquals("", result.text)
        assertEquals(listOf(EditPostAttachment(file1, "Marble counter")), result.keptAttachments)
        assertEquals(1, result.addedPhotos.size)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun signingOutWhileEditingPostClosesEditor() {
        val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())
        var account by mutableStateOf<AccountState>(AccountState.SignedIn(user, cached, Connection.Online))
        val own =
            OwnData(
                viewer = pk,
                known = true,
                postsKnown = true,
                posts = listOf(OwnPost(cafe, "Original text", at = 200L, uri = "pubky://$pk/pub/social/v1/posts/p1")),
                names = mapOf(cafe to "Conditorei Schober"),
            )
        compose.setContent {
            PubkyMapsTheme {
                MyPostsScreen(
                    state = youUiState(account, own, placeLabel = { own.names[it] ?: it }),
                    onBack = {},
                    onEditPost = { _, _ -> },
                    onDeletePost = {},
                )
            }
        }

        compose.onNodeWithContentDescription("Post options").performClick()
        compose.onNodeWithText("Edit").performClick()
        compose.onNodeWithText("Edit post").assertIsDisplayed()

        compose.runOnUiThread { account = AccountState.SignedOut() }
        compose.waitForIdle()
        compose.onAllNodesWithText("Edit post").assertCountEquals(0)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun removingEarlierKeptPhotoKeepsAltEditorFocusedOnRemainingSecondPhoto() {
        var saved: EditPostSubmission? = null
        compose.setContent {
            CompositionLocalProvider(LocalRemoteImage provides fakeImages) {
                PubkyMapsTheme {
                    EditPostPage(
                        item = photoItem(caption = "Test", attachments = listOf(file1, file2), alts = listOf("First", "Second")),
                        nexusServers = listOf("https://nexus.example.org"),
                        onSave = { saved = it },
                        onClose = {},
                    )
                }
            }
        }

        // Open Alt editor on photo 2 ("kept:1").
        compose
            .onNode(
                SemanticsMatcher("edit alt 2") {
                    it.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)?.label == "Edit alt text for photo 2"
                },
            ).performClick()
        compose.onNodeWithText("Alt text for photo 2 (optional)").assertIsDisplayed()

        // Remove photo 1: photo 2 becomes photo 1, and its Alt editor stays open on "Second" instead of closing or shifting.
        compose.onNodeWithContentDescription("Remove photo 1").performClick()
        compose.onNodeWithText("Alt text for photo 1 (optional)").assertIsDisplayed()
        compose.onNode(hasText("Second") and hasSetTextAction()).performTextReplacement("Kept second")
        compose.onNodeWithContentDescription("Done").performClick()

        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        assertEquals(listOf(EditPostAttachment(file2, "Kept second")), saved?.keptAttachments)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun savingStateDisablesControlsAndPhotoLocationsSettingIsForwarded() {
        var chooseKeepLocation: Boolean? = null
        var takeKeepLocation: Boolean? = null
        var saving by mutableStateOf(false)
        val photoInput =
            PhotoInput(
                rememberLaunchers = { _ ->
                    PhotoLaunchers(
                        choose = { keepLocation, _ -> chooseKeepLocation = keepLocation },
                        take = { keepLocation -> takeKeepLocation = keepLocation },
                    )
                },
            )
        var saveCalls = 0
        val snackbars = SnackbarHostState()
        compose.setContent {
            CompositionLocalProvider(LocalRemoteImage provides fakeImages) {
                PubkyMapsTheme {
                    EditPostPage(
                        item = photoItem(caption = "Original", attachments = listOf(file1, file2)),
                        nexusServers = emptyList(),
                        onSave = { saveCalls++ },
                        onClose = {},
                        photos = photoInput,
                        maxPhotoAttachments = 4,
                        saving = saving,
                        snackbars = snackbars,
                        photoLocationsPublic = true,
                    )
                }
            }
        }

        // Photo locations setting is forwarded to picker and camera launchers.
        compose.onNodeWithText("Add photos").performClick()
        compose.onNodeWithText("Choose photos").performClick()
        assertEquals(true, chooseKeepLocation)
        compose.onNodeWithText("Add photos").performClick()
        compose.onNodeWithText("Take a photo").performClick()
        assertEquals(true, takeKeepLocation)

        // Making an edit enables Save; entering saving disables Save, Close, text field, and photo controls.
        compose.onNode(hasSetTextAction()).performTextReplacement("Updated caption")
        compose.onNodeWithText("Save").assertIsEnabled()

        compose.runOnUiThread { saving = true }
        compose.waitForIdle()
        val barBottom = compose.onNodeWithText("Edit post").getBoundsInRoot().bottom
        val progressBounds =
            compose
                .onNode(
                    SemanticsMatcher("indeterminate progress") {
                        it.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo) == ProgressBarRangeInfo.Indeterminate
                    },
                ).assertIsDisplayed()
                .getBoundsInRoot()
        assertTrue("expected progress bar below top bar ($barBottom), got $progressBounds", progressBounds.top >= barBottom - 0.5.dp)
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Close").assertIsNotEnabled()
        compose.onNodeWithText("Updated caption").assertIsNotEnabled()
        compose.onNodeWithText("Add photos").assertIsNotEnabled()
        assertEquals(0, saveCalls)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun keptPhotoRemovalsAndAltEditsSurviveStateRestoration() {
        var saved: EditPostSubmission? = null
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            CompositionLocalProvider(LocalRemoteImage provides fakeImages) {
                PubkyMapsTheme {
                    EditPostPage(
                        item = photoItem(caption = "Original", attachments = listOf(file1, file2), alts = listOf("First", "Second")),
                        nexusServers = emptyList(),
                        onSave = { saved = it },
                        onClose = {},
                    )
                }
            }
        }

        compose.onNodeWithContentDescription("Remove photo 1").performClick()
        compose
            .onNode(
                SemanticsMatcher("edit alt 1") {
                    it.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick)?.label == "Edit alt text for photo 1"
                },
            ).performClick()
        compose.onNode(hasText("Second") and hasSetTextAction()).performTextReplacement("Restored alt")
        compose.onNodeWithContentDescription("Done").performClick()

        restoration.emulateSavedInstanceStateRestore()

        compose.onNodeWithContentDescription("Restored alt").assertIsDisplayed()
        compose.onNodeWithText("Save").assertIsEnabled().performClick()
        assertEquals(listOf(EditPostAttachment(file2, "Restored alt")), saved?.keptAttachments)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun publicIconAndAltCheckScaleWithFontSizeInEditPost() {
        var fontScale by mutableStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale),
                LocalRemoteImage provides fakeImages,
            ) {
                PubkyMapsTheme {
                    EditPostPage(
                        item = photoItem(caption = "Original", attachments = listOf(file1), alts = listOf("Counter")),
                        nexusServers = emptyList(),
                        onSave = {},
                        onClose = {},
                    )
                }
            }
        }

        val normalPublic = compose.onNodeWithContentDescription("Posts are public").getUnclippedBoundsInRoot()
        assertEquals(18f, (normalPublic.right - normalPublic.left).value, 0.5f)
        val normalAltText = compose.onNodeWithText("Alt", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val normalAltBox = compose.onNodeWithText("Alt", useUnmergedTree = true).onParent().getUnclippedBoundsInRoot()
        val normalAltCheckWidth = normalAltBox.right - normalAltText.right - Space.sm - Space.xs
        assertEquals(12f, normalAltCheckWidth.value, 0.8f)

        compose.runOnUiThread { fontScale = 2f }
        compose.waitForIdle()
        val largePublic = compose.onNodeWithContentDescription("Posts are public").getUnclippedBoundsInRoot()
        assertEquals(30f, (largePublic.right - largePublic.left).value, 1f)
        assertEquals(30f, (largePublic.bottom - largePublic.top).value, 1f)
        val titleBounds = compose.onNodeWithText("Edit post").getBoundsInRoot()
        val saveBounds = compose.onNodeWithText("Save").getBoundsInRoot()
        assertTrue("expected title ($titleBounds) left of public icon ($largePublic)", titleBounds.right <= largePublic.left + 0.5.dp)
        assertTrue("expected public icon ($largePublic) left of Save ($saveBounds)", largePublic.right <= saveBounds.left + 0.5.dp)

        val largeAltText = compose.onNodeWithText("Alt", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val largeAltBox = compose.onNodeWithText("Alt", useUnmergedTree = true).onParent().getUnclippedBoundsInRoot()
        val largeAltCheckWidth = largeAltBox.right - largeAltText.right - Space.sm - Space.xs
        assertTrue("expected Alt check icon to scale at 200% font, was $largeAltCheckWidth", largeAltCheckWidth >= 18.dp)
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-notnight-mdpi")
    fun editPostTopBarPublicIconAndSaveKeepClearanceOnNarrowPhoneAt200PercentFont() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f),
                LocalRemoteImage provides fakeImages,
            ) {
                PubkyMapsTheme {
                    EditPostPage(
                        item = noteItem("Original review"),
                        nexusServers = emptyList(),
                        onSave = {},
                        onClose = {},
                    )
                }
            }
        }
        val titleBounds = compose.onNodeWithText("Edit post").getBoundsInRoot()
        val largePublic = compose.onNodeWithContentDescription("Posts are public").getBoundsInRoot()
        val saveBounds = compose.onNodeWithText("Save").getBoundsInRoot()
        assertEquals(30f, (largePublic.right - largePublic.left).value, 1f)
        assertTrue("expected title ($titleBounds) left of public icon ($largePublic)", titleBounds.right <= largePublic.left + 0.5.dp)
        assertTrue("expected public icon ($largePublic) left of Save ($saveBounds)", largePublic.right <= saveBounds.left + 0.5.dp)
    }

    @Test
    @Config(qualifiers = "w280dp-h780dp-notnight-mdpi")
    fun captionAndAltLabelsKeepClearanceOnSplitPhoneAt200PercentFont() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f),
                LocalRemoteImage provides fakeImages,
            ) {
                PubkyMapsTheme {
                    EditPostPage(
                        item = photoItem(caption = "Original", attachments = listOf(file1), alts = listOf(null)),
                        nexusServers = emptyList(),
                        onSave = {},
                        onClose = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        val placeBottom = compose.onNodeWithText("Conditorei Schober").getBoundsInRoot().bottom
        val captionLabelTop = compose.onNodeWithText("Caption (optional)", useUnmergedTree = true).getUnclippedBoundsInRoot().top
        assertTrue(
            "expected Caption (optional) label ($captionLabelTop) below place title ($placeBottom)",
            captionLabelTop >= placeBottom + Space.xs,
        )

        compose.onNodeWithText("Alt").performClick()
        compose.waitForIdle()
        val thumbBottom = compose.onNodeWithContentDescription("Photo 1").getBoundsInRoot().bottom
        val altLabelTop = compose.onNodeWithText("Alt text for photo 1 (optional)", useUnmergedTree = true).getUnclippedBoundsInRoot().top
        assertTrue(
            "expected Alt label ($altLabelTop) below thumbnail ($thumbBottom)",
            altLabelTop >= thumbBottom + Space.xs,
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun aPhotoAddedToAStayOnAPointNeverKeepsItsSpot() {
        val pin = "geo:13.756,100.502"
        val stay = formatSleptHerePost(LocalDate(2026, 12, 31), rating = 8)
        val base = photoItem(caption = stay, attachments = listOf(file1), alts = listOf(null))
        val stayItem = base.copy(place = pin, rawPost = base.rawPost?.copy(place = pin))

        fun keptWhenAdding(item: YouPostItem): List<Boolean> {
            val kept = mutableListOf<Boolean>()
            val photoInput =
                PhotoInput(
                    rememberLaunchers = { _ ->
                        PhotoLaunchers(choose = { keep, _ -> kept += keep }, take = { keep -> kept += keep })
                    },
                )
            compose.setContent {
                CompositionLocalProvider(LocalRemoteImage provides fakeImages) {
                    PubkyMapsTheme {
                        EditPostPage(
                            item = item,
                            nexusServers = emptyList(),
                            onSave = {},
                            onClose = {},
                            photos = photoInput,
                            maxPhotoAttachments = 4,
                            photoLocationsPublic = true,
                        )
                    }
                }
            }
            compose.onNodeWithText("Add photos").performClick()
            compose.onNodeWithText("Choose photos").performClick()
            compose.onNodeWithText("Add photos").performClick()
            compose.onNodeWithText("Take a photo").performClick()
            return kept
        }

        // Photo locations is Public, but the stay may be rounded to about 100 m.
        assertEquals(listOf(false, false), keptWhenAdding(stayItem))
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun aPhotoAddedToAnOrdinaryPostKeepsItsSpotWhenPhotoLocationsIsPublic() {
        val kept = mutableListOf<Boolean>()
        val photoInput =
            PhotoInput(rememberLaunchers = { _ -> PhotoLaunchers(choose = { keep, _ -> kept += keep }, take = null) })
        compose.setContent {
            CompositionLocalProvider(LocalRemoteImage provides fakeImages) {
                PubkyMapsTheme {
                    EditPostPage(
                        item = photoItem(caption = "Counter", attachments = listOf(file1), alts = listOf(null)),
                        nexusServers = emptyList(),
                        onSave = {},
                        onClose = {},
                        photos = photoInput,
                        maxPhotoAttachments = 4,
                        photoLocationsPublic = true,
                    )
                }
            }
        }
        compose.onNodeWithText("Add photos").performClick()
        assertEquals(listOf(true), kept)
    }
}
