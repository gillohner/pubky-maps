package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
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
import to.pubky.maps.config.AppSettings
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.osm.NoteTarget
import to.pubky.maps.osm.NotesWaiting
import to.pubky.maps.osm.NotesWaitingScreen
import to.pubky.maps.osm.OsmEditPatch
import to.pubky.maps.osm.OsmEditTarget
import to.pubky.maps.osm.OsmEditsWaiting
import to.pubky.maps.osm.WaitingNote
import to.pubky.maps.osm.WaitingNoteStatus
import to.pubky.maps.osm.WaitingOsmEdit
import to.pubky.maps.osm.WaitingOsmEditStatus
import to.pubky.maps.osm.notesAndEditsWaitingSummary
import to.pubky.maps.osm.notesWaitingSummary
import to.pubky.maps.settings.SettingsScreen
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.TouchTarget

/** 27 Nov 2026, 14:02 and 14:20 in Zürich (UTC+1). */
private const val FIRST_AT = 1_795_784_520_000L
private const val SECOND_AT = 1_795_785_600_000L

private val zurich = TimeZone.of("Europe/Zurich")

private val schober =
    WaitingNote(
        "a",
        NoteTarget(GeoPoint(47.3722, 8.5446), "Conditorei Schober", OsmId(OsmType.Node, 270803095)),
        "Closed for good since October, the shop is empty.",
        FIRST_AT,
    )
private val pin =
    WaitingNote(
        "b",
        NoteTarget(GeoPoint(47.37689, 8.54169)),
        "A new footpath goes from here down to the river; the map has none. It is signposted and paved, open day and night.",
        SECOND_AT,
    )

/**
 * The Notes waiting page in Settings: the notes to OpenStreetMap that wait on the phone, each deleted
 * only after asking and never while it is on its way, Try now, and the Settings row that opens it
 * (shown only while notes wait). Screenshots on a phone (412x915 dp) and a tablet (1280x800 dp), light
 * and dark.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class NotesWaitingTest {
    @get:Rule
    val compose = createComposeRule()

    private val deleted = mutableListOf<String>()
    private var tries = 0

    private fun show(waiting: NotesWaiting?) {
        compose.setContent {
            PubkyMapsTheme {
                NotesWaitingScreen(waiting, onTryNow = { tries++ }, onDelete = { deleted += it }, onBack = {}, zone = zurich)
            }
        }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun aNoteIsDeletedOnlyAfterTheUserSaysSo() {
        show(NotesWaiting(listOf(schober, pin)))
        compose.onNodeWithContentDescription("Delete the note about Conditorei Schober").performClick()
        compose.onNodeWithText("Your note about Conditorei Schober", substring = true).assertExists()
        captureScreenRoboImage("screenshots/notes-waiting-delete-phone-light.png")
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(emptyList<String>(), deleted)
        compose.onNodeWithContentDescription("Delete the note about Conditorei Schober").performClick()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(listOf("a"), deleted)
    }

    @Test
    fun theQuestionGoesWhenItsNoteGoesOnItsWayAndDoesNotComeBack() {
        var waiting by mutableStateOf(NotesWaiting(listOf(schober, pin)))
        compose.setContent {
            PubkyMapsTheme {
                NotesWaitingScreen(waiting, onTryNow = {}, onDelete = { deleted += it }, onBack = {}, zone = zurich)
            }
        }
        compose.onNodeWithContentDescription("Delete the note about Conditorei Schober").performClick()
        compose.onNodeWithText("Delete this note?").assertExists()
        waiting = waiting.copy(sending = "a")
        compose.waitForIdle()
        compose.onNodeWithText("Delete this note?").assertDoesNotExist()
        // Its try reached no server: it waits again, and nobody asked to delete it.
        waiting = waiting.copy(sending = null)
        compose.waitForIdle()
        compose.onNodeWithText("Delete this note?").assertDoesNotExist()
        assertEquals(emptyList<String>(), deleted)
    }

    @Test
    fun thePageSaysWhileTheNotesAreReadAndWhenNoneWaits() {
        var waiting by mutableStateOf<NotesWaiting?>(null)
        compose.setContent {
            PubkyMapsTheme { NotesWaitingScreen(waiting, onTryNow = {}, onDelete = {}, onBack = {}, zone = zurich) }
        }
        compose.onNodeWithText("Reading the notes on this phone…").assertExists()
        compose.onNodeWithText("Try now").assertDoesNotExist()
        waiting = NotesWaiting(emptyList())
        compose.onNodeWithText("No notes wait on this phone.", substring = true).assertExists()
    }

    @Test
    fun tryNowSendsTheNotesNow() {
        show(NotesWaiting(listOf(schober)))
        compose.onNodeWithText("Try now").performClick()
        assertEquals(1, tries)
        compose.onNodeWithText("Written 27 Nov, 14:02 · waits for a connection").assertExists()
    }

    @Test
    fun signedInWaitingNoteSaysItUsesTheUsersAccount() {
        show(NotesWaiting(listOf(schober.copy(signedIn = true))))
        compose.onNodeWithText("Written 27 Nov, 14:02 · under your OpenStreetMap account · waits for a connection").assertExists()
    }

    @Test
    fun heldSignedInNoteShowsReasonHidesTryNowOpensAccountAndCanBeDeleted() {
        val heldExpired =
            schober.copy(
                signedIn = true,
                status = WaitingNoteStatus.NeedsSignIn,
                errorReason = "Your OpenStreetMap sign-in ended. Sign in again to send.",
            )
        val heldWrongAccount =
            pin.copy(
                signedIn = true,
                status = WaitingNoteStatus.NeedsSignIn,
                errorReason = "Waiting for the OpenStreetMap account that wrote it.",
            )
        assertEquals("2 notes need attention", notesWaitingSummary(NotesWaiting(listOf(heldExpired, heldWrongAccount))))
        assertEquals(
            "1 waiting, 1 need attention",
            notesWaitingSummary(NotesWaiting(listOf(schober, heldExpired))),
        )
        assertEquals(
            "1 note needs attention",
            notesAndEditsWaitingSummary(NotesWaiting(listOf(heldExpired)), null),
        )

        var openedAccount = 0
        compose.setContent {
            PubkyMapsTheme {
                NotesWaitingScreen(
                    NotesWaiting(listOf(heldExpired, heldWrongAccount)),
                    onTryNow = {},
                    onDelete = { deleted += it },
                    onBack = {},
                    zone = zurich,
                    onOpenAccount = { openedAccount++ },
                )
            }
        }
        compose.onNodeWithText("Try now").assertDoesNotExist()
        compose.onNodeWithText("Your OpenStreetMap sign-in ended. Sign in again to send.").assertExists()
        compose.onNodeWithText("Waiting for the OpenStreetMap account that wrote it.").assertExists()
        compose.onNodeWithText("Your OpenStreetMap sign-in ended. Sign in again to send.").performClick()
        assertEquals(1, openedAccount)

        compose.onNodeWithContentDescription("Delete the note about Conditorei Schober").performClick()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(listOf("a"), deleted)
    }

    @Test
    fun aNoteOnItsWayCannotBeDeleted() {
        show(NotesWaiting(listOf(schober, pin), sending = "a"))
        compose.onNodeWithContentDescription("Delete the note about Conditorei Schober").assertDoesNotExist()
        // The row and the button, which waits for the round.
        compose.onAllNodesWithText("Sending…").assertCountEquals(2)
        compose.onNodeWithText("Try now").assertDoesNotExist()
        compose.onNodeWithContentDescription("Delete the note about 47.37689, 8.54169").assertExists()
    }

    @Test
    fun settingsListsWaitingNotesUnderPrivacyAlsoWithoutOfflineMaps() {
        var notes by mutableStateOf<String?>(null)
        compose.setContent {
            PubkyMapsTheme { Settings(notes, offlineMaps = null) }
        }
        compose.onNodeWithText("Notes waiting").assertDoesNotExist()
        notes = notesWaitingSummary(NotesWaiting(listOf(schober)))
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Notes waiting"))
        val privacy = compose.onNodeWithText("Privacy").getUnclippedBoundsInRoot()
        val row = compose.onNodeWithText("Notes waiting").getUnclippedBoundsInRoot()
        assertTrue("Notes waiting is in the Privacy group", row.top > privacy.bottom)
    }

    @Test
    fun settingsListsTheWaitingNotesOnlyWhileSomeWait() {
        assertEquals(null, notesWaitingSummary(null))
        assertEquals(null, notesWaitingSummary(NotesWaiting(emptyList())))
        assertEquals("1 note waits for a connection", notesWaitingSummary(NotesWaiting(listOf(schober))))
        var opened = 0
        compose.setContent {
            PubkyMapsTheme { Settings(notesWaitingSummary(NotesWaiting(listOf(schober, pin))), onOpen = { opened++ }) }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Notes waiting"))
        compose.onNodeWithText("2 notes wait for a connection").performClick()
        assertEquals(1, opened)
    }

    @Composable
    private fun Settings(
        notesWaiting: String?,
        onOpen: () -> Unit = {},
        offlineMaps: String? = "2 areas on this phone",
    ) = SettingsScreen(
        appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
        settings = AppSettings(),
        onOpenServers = {},
        onOpenStoredOnline = {},
        onOpenOpenIn = {},
        onThemeChange = {},
        onOpenLicences = {},
        onBack = {},
        offlineMaps = offlineMaps,
        notesWaiting = notesWaiting,
        onOpenNotesWaiting = onOpen,
    )

    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
        val label: String = "",
    ) {
        Phone(412, 915, "phone"),
        SplitPhone(280, 915, "splitphone"),
        Tablet(1280, 800, "tablet"),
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
            filePath = "screenshots/$name$variant-${device.label}-$theme.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = device.widthDp, heightDp = device.heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) {
            PubkyMapsTheme { content() }
        }
    }

    @Composable
    private fun Page(waiting: NotesWaiting? = NotesWaiting(listOf(schober, pin))) =
        NotesWaitingScreen(waiting, onTryNow = {}, onDelete = {}, onBack = {}, zone = zurich)

    @Test
    fun notesWaitingPhoneLight() = capture("notes-waiting", Device.Phone, dark = false) { Page() }

    @Test
    fun notesWaitingPhoneDark() = capture("notes-waiting", Device.Phone, dark = true) { Page() }

    @Test
    fun notesWaitingTabletLight() = capture("notes-waiting", Device.Tablet, dark = false) { Page() }

    @Test
    fun notesWaitingTabletDark() = capture("notes-waiting", Device.Tablet, dark = true) { Page() }

    @Test
    fun notesWaitingLargeFontPhoneLight() = capture("notes-waiting", Device.Phone, dark = false, largeFont = true) { Page() }

    @Test
    fun notesWaitingLargeFontSplitPhoneLight() =
        capture("notes-waiting", Device.SplitPhone, dark = false, largeFont = true) {
            val conflictEdit =
                WaitingOsmEdit(
                    id = "e1",
                    target = OsmEditTarget(OsmId(OsmType.Node, 270803095), "Conditorei Schober", GeoPoint(47.3722, 8.5446)),
                    patch = OsmEditPatch(setTags = mapOf("phone" to "+41 44 251 51 50")),
                    comment = "Updated opening hours and phone number after checking the door sign.",
                    surveyed = true,
                    writtenAt = SECOND_AT,
                    status = WaitingOsmEditStatus.Conflict,
                )
            NotesWaitingScreen(
                waiting = NotesWaiting(listOf(schober)),
                onTryNow = {},
                onDelete = {},
                onBack = {},
                zone = zurich,
                waitingEdits = OsmEditsWaiting(listOf(conflictEdit)),
            )
        }

    @Test
    fun notesWaitingSendingPhoneLight() =
        capture("notes-waiting-sending", Device.Phone, dark = false) { Page(NotesWaiting(listOf(schober, pin), sending = "a")) }

    @Test
    fun notesWaitingEmptyPhoneLight() = capture("notes-waiting-empty", Device.Phone, dark = false) { Page(NotesWaiting(emptyList())) }

    @Test
    fun settingsNotesWaitingPhoneLight() =
        capture("settings-notes-waiting", Device.Phone, dark = false) {
            Settings(notesWaitingSummary(NotesWaiting(listOf(schober, pin))))
        }

    @Test
    fun settingsNotesWaitingPhoneDark() =
        capture("settings-notes-waiting", Device.Phone, dark = true) {
            Settings(notesWaitingSummary(NotesWaiting(listOf(schober, pin))))
        }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun largeFontPhoneShowsFullWaitingNoteAndEditTextWithoutEllipsis() {
        val longEdit =
            WaitingOsmEdit(
                id = "e1",
                target =
                    OsmEditTarget(
                        OsmId(OsmType.Node, 270803095),
                        "Bäckerei & Konditorei zum goldenen Hirschen am Oberen Graben in Zürich",
                        GeoPoint(47.3722, 8.5446),
                    ),
                patch = OsmEditPatch(setTags = mapOf("opening_hours" to "Mo-Fr 07:00-18:00")),
                comment =
                    "Updated summer opening hours, added phone number, added official website, " +
                        "and marked step-free entrance details for visitors.",
                surveyed = true,
                writtenAt = SECOND_AT,
                status = WaitingOsmEditStatus.Conflict,
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    NotesWaitingScreen(
                        waiting = NotesWaiting(listOf(pin)),
                        onTryNow = {},
                        onDelete = {},
                        onBack = {},
                        zone = zurich,
                        waitingEdits = OsmEditsWaiting(listOf(longEdit)),
                    )
                }
            }
        }
        compose.waitForIdle()
        listOf(pin.text, longEdit.placeLabel, longEdit.comment).forEach { expected ->
            compose.onNode(hasScrollAction()).performScrollToNode(hasText(expected))
            val node = compose.onNode(hasText(expected), useUnmergedTree = true)
            val layouts = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertTrue(
                "Expected full text without ellipsis for: $expected",
                !layout.isLineEllipsized(layout.lineCount - 1),
            )
        }
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-notnight-mdpi")
    fun largeFontNarrowSplitPhoneStacksDeleteBesideTitleAndGivesTextFullWidth() {
        val heldNote =
            schober.copy(
                signedIn = true,
                status = WaitingNoteStatus.NeedsSignIn,
                errorReason = "Your OpenStreetMap sign-in ended. Sign in again to send.",
            )
        val edit =
            WaitingOsmEdit(
                id = "e1",
                target = OsmEditTarget(OsmId(OsmType.Node, 270803095), "Conditorei Schober", GeoPoint(47.3722, 8.5446)),
                patch = OsmEditPatch(setTags = mapOf("phone" to "+41 44 251 51 50")),
                comment = "Updated phone number and afternoon hours after checking the door sign.",
                surveyed = true,
                writtenAt = SECOND_AT,
                status = WaitingOsmEditStatus.Conflict,
            )
        var openedAccount = 0
        var openedEdit = 0
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    NotesWaitingScreen(
                        waiting = NotesWaiting(listOf(heldNote)),
                        onTryNow = {},
                        onDelete = {},
                        onBack = {},
                        zone = zurich,
                        waitingEdits = OsmEditsWaiting(listOf(edit)),
                        onOpenEdit = { openedEdit++ },
                        onOpenAccount = { openedAccount++ },
                    )
                }
            }
        }
        compose.waitForIdle()

        val noteDeleteNode = compose.onNodeWithContentDescription("Delete the note about Conditorei Schober")
        val noteDeleteBounds = noteDeleteNode.getUnclippedBoundsInRoot()
        val noteDeleteTouch = noteDeleteNode.fetchSemanticsNode().touchBoundsInRoot
        with(compose.density) {
            assertTrue("width=${noteDeleteTouch.width.toDp()}", noteDeleteTouch.width.toDp() >= TouchTarget - 0.5.dp)
            assertTrue("height=${noteDeleteTouch.height.toDp()}", noteDeleteTouch.height.toDp() >= TouchTarget - 0.5.dp)
        }
        assertTrue("right=${noteDeleteBounds.right} bounds=$noteDeleteBounds", noteDeleteBounds.right <= 280.dp)

        compose.onNode(hasScrollAction()).performScrollToNode(hasText(heldNote.text))
        val noteBodyNode = compose.onNode(hasText(heldNote.text), useUnmergedTree = true)
        val noteBodyBounds = noteBodyNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected stacked note text to use full width past Delete button start (${noteBodyBounds.right} > ${noteDeleteBounds.left})",
            noteBodyBounds.right > noteDeleteBounds.left,
        )

        compose.onNode(hasScrollAction()).performScrollToNode(hasText(edit.comment))
        val editDeleteNode = compose.onNodeWithContentDescription("Delete the edit for Conditorei Schober")
        val editDeleteBounds = editDeleteNode.getUnclippedBoundsInRoot()
        val editCommentNode = compose.onNode(hasText(edit.comment), useUnmergedTree = true)
        val editCommentBounds = editCommentNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected stacked edit comment to use full width past Delete button start (${editCommentBounds.right} > ${editDeleteBounds.left})",
            editCommentBounds.right > editDeleteBounds.left,
        )

        val noteClickLabel =
            compose
                .onNodeWithText(heldNote.text)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.OnClick)
                ?.label
        assertEquals(
            "14.sp expected for stacked body",
            14.sp,
            run {
                val bodyLayouts = mutableListOf<TextLayoutResult>()
                noteBodyNode.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(bodyLayouts) }
                bodyLayouts
                    .single()
                    .layoutInput.style.fontSize
            },
        )
        assertEquals("Open OpenStreetMap account", noteClickLabel)
        compose.onNodeWithText(heldNote.text).performClick()
        assertEquals(1, openedAccount)

        val editClickLabel =
            compose
                .onNodeWithText(edit.comment)
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.OnClick)
                ?.label
        assertEquals("Review", editClickLabel)
        compose.onNodeWithText(edit.comment).performClick()
        assertEquals(1, openedEdit)
    }

    @Test
    @Config(qualifiers = "w280dp-h915dp-notnight-mdpi")
    fun largeFontNarrowSplitPhoneMirrorsStackedDeleteInRtl() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                PubkyMapsTheme {
                    NotesWaitingScreen(
                        waiting = NotesWaiting(listOf(schober)),
                        onTryNow = {},
                        onDelete = {},
                        onBack = {},
                        zone = zurich,
                    )
                }
            }
        }
        compose.waitForIdle()
        val titleBounds = compose.onNodeWithText("Conditorei Schober", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val deleteBounds = compose.onNodeWithContentDescription("Delete the note about Conditorei Schober").getUnclippedBoundsInRoot()
        val bodyBounds = compose.onNodeWithText(schober.text, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "Expected RTL delete button at start (${deleteBounds.right} <= ${titleBounds.left})",
            deleteBounds.right <= titleBounds.left,
        )
        assertTrue(
            "Expected RTL body text to span full width (${bodyBounds.left} < ${deleteBounds.right})",
            bodyBounds.left < deleteBounds.right,
        )
    }

    @Test
    @Config(qualifiers = "w640dp-h360dp-notnight-mdpi")
    fun largeFontShortLandscapeDeleteNoteAndEditDialogsScrollToActionButtons() {
        val longName = "Alpenblick Panorama Restaurant & Berghotel am Vierwaldstättersee"
        val note =
            WaitingNote(
                id = "n_long",
                target = NoteTarget(GeoPoint(47.0, 8.3), longName, OsmId(OsmType.Node, 10)),
                text = "Entrance moved.",
                writtenAt = FIRST_AT,
            )
        val edit =
            WaitingOsmEdit(
                id = "e_long",
                target = OsmEditTarget(OsmId(OsmType.Node, 11), longName, GeoPoint(47.0, 8.3)),
                patch = OsmEditPatch(setTags = mapOf("phone" to "+41 41 111 22 33")),
                comment = "Update phone",
                surveyed = false,
                writtenAt = SECOND_AT,
            )
        val deletedNotes = mutableListOf<String>()
        val deletedEdits = mutableListOf<String>()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    NotesWaitingScreen(
                        waiting = NotesWaiting(listOf(note)),
                        onTryNow = {},
                        onDelete = { deletedNotes += it },
                        onBack = {},
                        zone = zurich,
                        waitingEdits = OsmEditsWaiting(listOf(edit)),
                        onDeleteEdit = { deletedEdits += it },
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Delete the note about $longName").performClick()
        compose.onNode(hasScrollAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("Your note about", substring = true))
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNodeWithText("Delete").assertIsDisplayed().performClick()
        assertEquals(listOf("n_long"), deletedNotes)

        compose.onNode(hasScrollAction()).performScrollToNode(hasText(edit.comment))
        compose.onNodeWithContentDescription("Delete the edit for $longName").performClick()
        compose.onNode(hasScrollAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("Your edit for", substring = true))
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNodeWithText("Delete").assertIsDisplayed().performClick()
        assertEquals(listOf("e_long"), deletedEdits)
    }

    @Test
    fun normalFontWaitingNoteStillCapsLongBodyAtFourLines() {
        val veryLongNote =
            WaitingNote(
                id = "n_norm",
                target = NoteTarget(GeoPoint(47.37689, 8.54169)),
                text =
                    "Line one of a very detailed note about the footpath along the river bank. " +
                        "Line two adds details about the bridge, signage, steps, lighting, bicycle access, " +
                        "seasonal closures, and winter maintenance along the entire length of the path.",
                writtenAt = SECOND_AT,
            )
        show(NotesWaiting(listOf(veryLongNote)))
        compose.waitForIdle()
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNode(hasText(veryLongNote.text), useUnmergedTree = true).performSemanticsAction(
            SemanticsActions.GetTextLayoutResult,
        ) { it(layouts) }
        assertEquals(4, layouts.single().lineCount)
    }
}
