package to.pubky.maps.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performCustomAccessibilityActionWithLabel
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DataKind
import to.pubky.maps.config.DeparturesApi
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.ServerCheck
import to.pubky.maps.config.ServerChecker
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.Service
import to.pubky.maps.config.StorageChoice
import to.pubky.maps.settings.AddServerScreen
import to.pubky.maps.settings.DRAG_HANDLE
import to.pubky.maps.settings.ServerListScreen
import to.pubky.maps.settings.StoredOnlineScreen
import to.pubky.maps.ui.PubkyMapsTheme

private const val PHONE = "w412dp-h915dp"
private const val SPLIT_PHONE = "w280dp-h915dp"
private const val TABLET = "w1280dp-h800dp"

/** Share of pixels that may differ: a text cursor is about 60 of 377,000 pixels on a phone. */
private const val CURSOR_TOLERANCE = 0.001f

/** Finger moves per drag: the list moves a row once the dragged one passes its middle. */
private const val STEPS = 20

/**
 * Settings pages driven the way a user drives them: adding a server (a refused address, an accepted
 * one) and choosing where a kind of data is kept (a dialog over its page). Dialogs are windows of
 * their own, so these capture the whole screen.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class, ExperimentalTestApi::class)
class SettingsInteractionTest {
    @get:Rule
    val compose = createComposeRule()

    private var settings by mutableStateOf(AppSettings())

    private fun show(
        fontScale: Float = 1f,
        direction: LayoutDirection = LayoutDirection.Ltr,
        content: @Composable (onUpdate: ((AppSettings) -> AppSettings) -> Unit) -> Unit,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale),
                LocalLayoutDirection provides direction,
            ) {
                PubkyMapsTheme {
                    content { transform -> settings = transform(settings) }
                }
            }
        }
    }

    /** [textCursor]: a text field has focus, and its blinking cursor may differ by a few pixels. */
    private fun capture(
        name: String,
        textCursor: Boolean = false,
    ) {
        val tolerance = if (textCursor) CURSOR_TOLERANCE else 0f
        captureScreenRoboImage(
            "screenshots/$name.png",
            RoborazziOptions(compareOptions = RoborazziOptions.CompareOptions(changeThreshold = tolerance)),
        )
    }

    // Add a server: a refused address shows why, under the field.

    private fun openAddServerAndType(
        address: String,
        service: Service = Service.Photon,
        check: ServerChecker? = null,
        fontScale: Float = 1f,
        direction: LayoutDirection = LayoutDirection.Ltr,
    ) {
        show(fontScale = fontScale, direction = direction) { onUpdate ->
            var adding by remember { mutableStateOf(false) }
            if (adding) {
                AddServerScreen(service, settings, onUpdate, onDone = { adding = false }, check = check)
            } else {
                ServerListScreen(service, settings, onUpdate, onAddServer = { adding = true }, onBack = {})
            }
        }
        compose.onNodeWithText("Add server").performClick()
        compose.onNode(hasSetTextAction() and hasText("https://")).performTextReplacement(address)
        compose.onNodeWithText("Add").performClick()
    }

    private fun addServerWithBadAddress(name: String) {
        openAddServerAndType("http://photon.example.org")
        compose.onNodeWithText("Use https://. Plain http:// works only for localhost and 127.0.0.1.").assertExists()
        capture(name, textCursor = true)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun addServerPhoneLight() = addServerWithBadAddress("add-server-error-phone-light")

    @Test
    @Config(qualifiers = "$PHONE-night-mdpi")
    fun addServerPhoneDark() = addServerWithBadAddress("add-server-error-phone-dark")

    @Test
    @Config(qualifiers = "$TABLET-notnight-mdpi")
    fun addServerTabletLight() = addServerWithBadAddress("add-server-error-tablet-light")

    @Test
    @Config(qualifiers = "$TABLET-night-mdpi")
    fun addServerTabletDark() = addServerWithBadAddress("add-server-error-tablet-dark")

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun aValidServerIsAddedAtTheEnd() {
        openAddServerAndType("https://photon.example.org")

        assertEquals("https://photon.example.org", settings.servers[Service.Photon].last().url)
        compose.onNodeWithText("Reset to defaults").assertExists()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun osmApiServerAssignsDevClientIdByDefault() {
        openAddServerAndType(ServerDefaults.OSM_DEV_SERVER_URL, Service.OsmApi)
        assertEquals(ServerDefaults.OSM_DEV_CLIENT_ID, settings.servers[Service.OsmApi].last().oauthClientId)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun osmApiServerAcceptsExplicitOAuthClientId() {
        show { onUpdate ->
            AddServerScreen(Service.OsmApi, settings, onUpdate, onDone = {})
        }
        compose.onNode(hasSetTextAction() and hasText("https://")).performTextReplacement("https://osm.example.org")
        compose.onNodeWithText("OAuth client ID (optional)").performTextReplacement("my-client-id")
        compose.onNodeWithText("Add").performClick()
        assertEquals("my-client-id", settings.servers[Service.OsmApi].last().oauthClientId)
    }

    // Add a Pinakes server: the address is asked whether it is a Pinakes first.

    private val pinakes = "https://pinakes.example.org"
    private val checked = ArrayList<String>()

    private fun answering(answer: ServerCheck) =
        ServerChecker("Pinakes") { url ->
            checked += url
            answer
        }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun aPinakesThatAnswersAsOneIsAddedAfterItsCheck() {
        openAddServerAndType("$pinakes/", Service.Pinakes, answering(ServerCheck.Accepted))

        assertEquals(listOf(pinakes), checked)
        assertEquals(pinakes, settings.servers[Service.Pinakes].last().url)
        compose.onNodeWithText("Reset to defaults").assertExists()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun aPinakesThatAnswersOtherwiseIsRefusedWithItsReason() {
        val reason = "This address does not answer as a Pinakes server."
        openAddServerAndType("https://photon.komoot.io", Service.Pinakes, answering(ServerCheck.Refused(reason)))

        compose.onNodeWithText(reason).assertExists()
        compose.onNodeWithText("Add anyway").assertDoesNotExist()
        assertEquals(AppSettings().servers[Service.Pinakes], settings.servers[Service.Pinakes])
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun whileTheAddressIsCheckedTheButtonSaysSoAndAnEditStopsTheCheck() {
        val answer = CompletableDeferred<ServerCheck>()
        openAddServerAndType(pinakes, Service.Pinakes, ServerChecker("Pinakes") { answer.await() })

        compose.onNodeWithText("Checking…").assertIsNotEnabled()
        compose.onNode(hasSetTextAction() and hasText(pinakes)).performTextReplacement("$pinakes/other")
        answer.complete(ServerCheck.Accepted)
        compose.waitForIdle()

        // The answer for the old address adds nothing; the page waits for a new tap.
        compose.onNodeWithText("Add").assertIsEnabled()
        assertEquals(AppSettings().servers[Service.Pinakes], settings.servers[Service.Pinakes])
    }

    private fun addUnreachablePinakes(name: String? = null) {
        openAddServerAndType(
            pinakes,
            Service.Pinakes,
            answering(ServerCheck.Unreachable("No answer from this address. Check it, or add it anyway.")),
        )
        compose.onNodeWithText("No answer from this address. Check it, or add it anyway.").assertExists()
        compose.onNodeWithText("Add").assertIsEnabled()
        if (name != null) capture(name, textCursor = true)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun aPinakesThatDoesNotAnswerCanBeAddedAnyway() {
        addUnreachablePinakes()
        assertEquals(AppSettings().servers[Service.Pinakes], settings.servers[Service.Pinakes])

        compose.onNodeWithText("Add anyway").performClick()

        assertEquals(pinakes, settings.servers[Service.Pinakes].last().url)
        compose.onNodeWithText("Reset to defaults").assertExists()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun anEditedAddressIsCheckedAgainBeforeItCanBeAddedAnyway() {
        addUnreachablePinakes()

        compose.onNode(hasSetTextAction() and hasText(pinakes)).performTextReplacement("$pinakes/other")

        compose.onNodeWithText("Add anyway").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun anAnswerThatComesAfterThePageWasLeftAddsNothing() {
        val answer = CompletableDeferred<ServerCheck>()
        // The page's own lifecycle, as NavHost gives each page: a page being left is no longer started.
        val page =
            object : LifecycleOwner {
                val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = Lifecycle.State.RESUMED }
                override val lifecycle: Lifecycle get() = registry
            }
        show { onUpdate ->
            CompositionLocalProvider(LocalLifecycleOwner provides page) {
                AddServerScreen(Service.Pinakes, settings, onUpdate, onDone = {}, check = ServerChecker("Pinakes") { answer.await() })
            }
        }
        compose.onNode(hasSetTextAction() and hasText("https://")).performTextReplacement(pinakes)
        compose.onNodeWithText("Add").performClick()
        compose.onNodeWithText("Checking…").assertExists()

        compose.runOnIdle { page.registry.currentState = Lifecycle.State.CREATED }
        answer.complete(ServerCheck.Accepted)
        compose.waitForIdle()

        assertEquals(AppSettings().servers[Service.Pinakes], settings.servers[Service.Pinakes])
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun aRefusalOnTheNextCheckTakesAddAnywayAway() {
        var answer: ServerCheck = ServerCheck.Unreachable("No answer from this address. Check it, or add it anyway.")
        openAddServerAndType(pinakes, Service.Pinakes, ServerChecker("Pinakes") { answer })
        compose.onNodeWithText("Add anyway").assertExists()

        answer = ServerCheck.Refused("This address does not answer as a Pinakes server.")
        compose.onNodeWithText("Add").performClick()

        compose.onNodeWithText("This address does not answer as a Pinakes server.").assertExists()
        compose.onNodeWithText("Add anyway").assertDoesNotExist()
        assertEquals(AppSettings().servers[Service.Pinakes], settings.servers[Service.Pinakes])
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun addPinakesUnreachablePhoneLight() = addUnreachablePinakes("add-server-unreachable-phone-light")

    @Test
    @Config(qualifiers = "$PHONE-night-mdpi")
    fun addPinakesUnreachablePhoneDark() = addUnreachablePinakes("add-server-unreachable-phone-dark")

    @Test
    @Config(qualifiers = "$TABLET-notnight-mdpi")
    fun addPinakesUnreachableTabletLight() = addUnreachablePinakes("add-server-unreachable-tablet-light")

    @Test
    @Config(qualifiers = "$TABLET-night-mdpi")
    fun addPinakesUnreachableTabletDark() = addUnreachablePinakes("add-server-unreachable-tablet-dark")

    private fun textLayout(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose
            .onNodeWithText(text, useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        return layouts.single()
    }

    @Test
    @Config(qualifiers = "$SPLIT_PHONE-notnight-mdpi")
    fun addPinakesUnreachableLargeFontSplitPhoneLightWrapsButtonsWithoutSqueezing() {
        openAddServerAndType(
            pinakes,
            Service.Pinakes,
            answering(ServerCheck.Unreachable("No answer from this address. Check it, or add it anyway.")),
            fontScale = 2f,
        )
        compose.onNodeWithText("Add anyway").assertExists()
        compose.onNodeWithText("Add anyway").performScrollTo()
        val addButton = compose.onNodeWithText("Add").getUnclippedBoundsInRoot()
        val anywayButton = compose.onNodeWithText("Add anyway").getUnclippedBoundsInRoot()
        val addLayout = textLayout("Add")
        val anywayLayout = textLayout("Add anyway")
        assertEquals(1, addLayout.lineCount)
        assertEquals(1, anywayLayout.lineCount)
        assertFalse(addLayout.didOverflowHeight)
        assertFalse(anywayLayout.didOverflowHeight)
        assertTrue("Add anyway sits in the screen", anywayButton.right <= 280.dp - 16.dp)
        assertTrue("Add anyway stacks cleanly below Add: add=$addButton anyway=$anywayButton", anywayButton.top >= addButton.bottom)
        assertEquals(addButton.left, anywayButton.left)
        capture("add-server-unreachable-large-font-split-phone-light", textCursor = true)
    }

    @Test
    @Config(qualifiers = "$SPLIT_PHONE-notnight-mdpi")
    fun addPinakesUnreachableLargeFontRtlSplitPhoneAlignsButtonsAtStart() {
        openAddServerAndType(
            pinakes,
            Service.Pinakes,
            answering(ServerCheck.Unreachable("No answer from this address. Check it, or add it anyway.")),
            fontScale = 2f,
            direction = LayoutDirection.Rtl,
        )
        compose.onNodeWithText("Add anyway").assertExists()
        val addButton = compose.onNodeWithText("Add").getUnclippedBoundsInRoot()
        val anywayButton = compose.onNodeWithText("Add anyway").getUnclippedBoundsInRoot()
        val addLayout = textLayout("Add")
        val anywayLayout = textLayout("Add anyway")
        assertEquals(1, addLayout.lineCount)
        assertEquals(1, anywayLayout.lineCount)
        assertFalse(addLayout.didOverflowHeight)
        assertFalse(anywayLayout.didOverflowHeight)
        assertTrue("Add sits in the screen", addButton.left >= 16.dp && addButton.right <= 280.dp - 16.dp)
        assertTrue("Add anyway sits in the screen", anywayButton.left >= 16.dp && anywayButton.right <= 280.dp - 16.dp)
        assertTrue("Add anyway stacks cleanly below Add in RTL: add=$addButton anyway=$anywayButton", anywayButton.top >= addButton.bottom)
        assertEquals(addButton.right, anywayButton.right)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun addPinakesUnreachableLargeFontPhoneLight() {
        openAddServerAndType(
            pinakes,
            Service.Pinakes,
            answering(ServerCheck.Unreachable("No answer from this address. Check it, or add it anyway.")),
            fontScale = 2f,
        )
        compose.onNodeWithText("Add anyway").assertExists()
        capture("add-server-unreachable-large-font-phone-light", textCursor = true)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun addPinakesUnreachableNormalFontKeepsButtonsOnOneRow() {
        addUnreachablePinakes()
        val addButton = compose.onNodeWithText("Add").getUnclippedBoundsInRoot()
        val anywayButton = compose.onNodeWithText("Add anyway").getUnclippedBoundsInRoot()
        assertTrue("side by side at normal font: add=$addButton anyway=$anywayButton", anywayButton.left > addButton.right)
    }

    @Test
    @Config(qualifiers = "$SPLIT_PHONE-notnight-mdpi")
    fun addOsmServerFieldsClearSupportingTextAtLargeFontSplitPhone() {
        show(fontScale = 2f) { onUpdate ->
            AddServerScreen(Service.OsmApi, settings, onUpdate, onDone = {})
        }
        compose.onNode(hasSetTextAction() and hasText("Name (optional)")).performScrollTo()
        compose.onNode(hasSetTextAction() and hasText("Name (optional)")).performTextReplacement("My OSM")
        compose.onNode(hasSetTextAction() and hasText("OAuth client ID (optional)")).performScrollTo()
        compose.onNode(hasSetTextAction() and hasText("OAuth client ID (optional)")).performClick()
        compose.waitForIdle()

        val addressHint =
            compose
                .onNodeWithText("https:// only. http:// works for localhost and 127.0.0.1.", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
        val nameLabelBounds =
            compose.onNodeWithText("Name (optional)", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val nameLayout = textLayout("Name (optional)")
        assertFalse("Name (optional) should not overflow", nameLayout.didOverflowHeight)
        val nameGap = nameLabelBounds.top - addressHint.bottom
        assertTrue("Address hint -> Name (optional) gap ($nameGap) >= 12.dp", nameGap >= 12.dp)

        val nameHint =
            compose
                .onNodeWithText("Shown in the list. Without one, the server's host is shown.", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
        val clientIdBounds =
            compose.onNodeWithText("OAuth client ID (optional)", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val clientIdLayout = textLayout("OAuth client ID (optional)")
        assertEquals(2, clientIdLayout.lineCount)
        assertFalse("OAuth client ID (optional) should not overflow", clientIdLayout.didOverflowHeight)
        val clientIdGap = clientIdBounds.top - nameHint.bottom
        assertTrue("Name hint -> OAuth client ID gap ($clientIdGap) >= 12.dp", clientIdGap >= 12.dp)
        capture("add-server-osm-large-font-split-phone-light", textCursor = true)
    }

    @Test
    @Config(qualifiers = "$SPLIT_PHONE-notnight-mdpi")
    fun addOsmServerFieldsClearSupportingTextInRtlAtLargeFontSplitPhone() {
        show(fontScale = 2f, direction = LayoutDirection.Rtl) { onUpdate ->
            AddServerScreen(Service.OsmApi, settings, onUpdate, onDone = {})
        }
        compose.onNode(hasSetTextAction() and hasText("OAuth client ID (optional)")).performScrollTo()
        compose.onNode(hasSetTextAction() and hasText("OAuth client ID (optional)")).performClick()
        compose.waitForIdle()

        val nameHint =
            compose
                .onNodeWithText("Shown in the list. Without one, the server's host is shown.", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
        val clientIdBounds =
            compose.onNodeWithText("OAuth client ID (optional)", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val gap = clientIdBounds.top - nameHint.bottom
        assertTrue("RTL Name hint -> OAuth client ID gap ($gap) >= 12.dp", gap >= 12.dp)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun addOsmServerFieldsKeepNormalFontSpacingUnchanged() {
        show(fontScale = 1f) { onUpdate ->
            AddServerScreen(Service.OsmApi, settings, onUpdate, onDone = {})
        }
        compose.onNode(hasSetTextAction() and hasText("OAuth client ID (optional)")).performScrollTo()
        compose.onNode(hasSetTextAction() and hasText("OAuth client ID (optional)")).performClick()
        compose.waitForIdle()

        val nameHint =
            compose
                .onNodeWithText("Shown in the list. Without one, the server's host is shown.", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
        val clientIdBounds =
            compose.onNodeWithText("OAuth client ID (optional)", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(16.dp, clientIdBounds.top - nameHint.bottom)
    }

    // Reorder a server list: drag a row by its handle or after a long press; TalkBack moves it by actions.

    private val light = Service.MapStyleLight
    private val ownTiles = "https://tiles.example.org/styles/bright.json"

    /** Stored changes of the list, to tell one save on drop from a save per row passed. */
    private var saves = 0

    private fun showLightStylesWithOwnTilesLast() {
        settings = (AppSettings().withServerAdded(light, ownTiles, "My tiles") as AppSettings.AddServerResult.Added).settings
        show { onUpdate ->
            ServerListScreen(light, settings, { transform ->
                saves++
                onUpdate(transform)
            }, onAddServer = {}, onBack = {})
        }
    }

    private fun urls() = settings.servers[light].map { it.url }

    private val defaultLight = AppSettings().servers[Service.MapStyleLight].map { it.url }

    /**
     * Presses My tiles' handle (the [handleIndex]th row's) and moves the finger up by [rows] rows in
     * small steps, without lifting it.
     */
    private fun dragOwnTilesUp(
        rows: Int,
        longPressOnRow: Boolean = false,
        handleIndex: Int = 2,
    ) {
        val rowHeight =
            compose
                .onNodeWithText("My tiles")
                .fetchSemanticsNode()
                .size.height
                .toFloat()
        val target =
            if (longPressOnRow) {
                compose.onNodeWithText("My tiles")
            } else {
                compose.onAllNodesWithTag(DRAG_HANDLE, useUnmergedTree = true)[handleIndex]
            }
        target.performTouchInput {
            down(center)
            if (longPressOnRow) advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
            repeat(STEPS) {
                moveBy(Offset(0f, -rows * rowHeight * 1.2f / STEPS))
                advanceEventTime(16)
            }
        }
        compose.waitForIdle()
    }

    private fun lift() {
        compose.onNodeWithText("My tiles").performTouchInput { up() }
        compose.waitForIdle()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun aServerDraggedByItsHandleIsSavedWhereItIsDropped() {
        showLightStylesWithOwnTilesLast()

        dragOwnTilesUp(rows = 2)
        assertEquals("nothing is saved while the finger is down", 0, saves)
        assertEquals(defaultLight + ownTiles, urls())
        // The rows already make room: My tiles is numbered 1 on screen.
        compose.onNodeWithText("My tiles").assert(hasText("1"))

        lift()
        assertEquals(listOf(ownTiles) + defaultLight, urls())
        assertEquals("one save for the whole drag", 1, saves)
        compose.onNodeWithText("Reset to defaults").assertExists()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun theSameRowDraggedAgainIsSavedWhereItIsDroppedTheSecondTime() {
        showLightStylesWithOwnTilesLast()
        dragOwnTilesUp(rows = 1)
        lift()
        assertEquals(listOf(defaultLight[0], ownTiles, defaultLight[1]), urls())

        dragOwnTilesUp(rows = 1, handleIndex = 1)
        lift()

        assertEquals(listOf(ownTiles) + defaultLight, urls())
        compose.onNodeWithText("My tiles").assert(hasText("1"))
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun aDragCutShortByLeavingThePageIsSavedWhereTheRowWas() {
        settings = (AppSettings().withServerAdded(light, ownTiles, "My tiles") as AppSettings.AddServerResult.Added).settings
        var onPage by mutableStateOf(true)
        show { onUpdate ->
            if (onPage) {
                ServerListScreen(light, settings, { transform ->
                    saves++
                    onUpdate(transform)
                }, onAddServer = {}, onBack = {})
            }
        }

        dragOwnTilesUp(rows = 2)
        assertEquals(0, saves)
        // The page goes away under the finger (Back), so the drag never ends with a lift.
        onPage = false
        compose.waitForIdle()

        assertEquals(listOf(ownTiles) + defaultLight, urls())
        assertEquals("one save for the whole drag", 1, saves)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun aDragAfterARemoveSavesTheOrderOfTheListLeft() {
        showLightStylesWithOwnTilesLast()
        compose.onNodeWithText("OpenFreeMap Liberty").performCustomAccessibilityActionWithLabel("Remove")
        assertEquals(listOf(defaultLight[1], ownTiles), urls())

        dragOwnTilesUp(rows = 1, handleIndex = 1)
        lift()

        assertEquals(listOf(ownTiles, defaultLight[1]), urls())
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun aResetAfterADragShowsTheDefaultOrder() {
        settings = AppSettings()
        show { onUpdate -> ServerListScreen(light, settings, onUpdate, onAddServer = {}, onBack = {}) }
        val rowHeight =
            compose
                .onNodeWithText("VersaTiles Colorful")
                .fetchSemanticsNode()
                .size.height
        compose.onAllNodesWithTag(DRAG_HANDLE, useUnmergedTree = true)[1].performTouchInput {
            down(center)
            repeat(STEPS) {
                moveBy(Offset(0f, -rowHeight * 1.2f / STEPS))
                advanceEventTime(16)
            }
            up()
        }
        compose.waitForIdle()
        assertEquals(defaultLight.reversed(), settings.servers[light].map { it.url })

        compose.onNodeWithText("Reset to defaults").performClick()
        compose.onNodeWithText("Reset").performClick()

        assertEquals(defaultLight, settings.servers[light].map { it.url })
        compose.onNodeWithText("OpenFreeMap Liberty").assert(hasText("1"))
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun aLongPressOnTheRowDragsItToo() {
        showLightStylesWithOwnTilesLast()

        dragOwnTilesUp(rows = 1, longPressOnRow = true)
        lift()

        assertEquals(listOf(defaultLight[0], ownTiles, defaultLight[1]), urls())
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun talkBackMovesAServerUpAndDownByItsActions() {
        showLightStylesWithOwnTilesLast()

        compose.onNodeWithText("My tiles").performCustomAccessibilityActionWithLabel("Move up")
        assertEquals(listOf(defaultLight[0], ownTiles, defaultLight[1]), urls())

        compose.onNodeWithText("My tiles").performCustomAccessibilityActionWithLabel("Move down")
        assertEquals(defaultLight + ownTiles, urls())

        // The last row cannot go further down, the first not further up.
        val last = compose.onNodeWithText("My tiles").fetchSemanticsNode()
        assertEquals(listOf("Move up", "Remove"), last.config[SemanticsActions.CustomActions].map { it.label })
        val first = compose.onNodeWithText("OpenFreeMap Liberty").fetchSemanticsNode()
        assertEquals(listOf("Move down", "Remove"), first.config[SemanticsActions.CustomActions].map { it.label })
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun theOptionsMenuOnlyRemovesTheOrderIsChangedByDragging() {
        showLightStylesWithOwnTilesLast()

        compose.onNodeWithContentDescription("Options for My tiles").performClick()
        compose.onNodeWithText("Move up").assertDoesNotExist()
        compose.onNodeWithText("Move down").assertDoesNotExist()
        compose.onNodeWithText("Remove").performClick()

        assertEquals(defaultLight, urls())
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun aListOfOneServerHasNoHandle() {
        show { onUpdate -> ServerListScreen(Service.AuthRelay, settings, onUpdate, onAddServer = {}, onBack = {}) }
        assertEquals(1, settings.servers[Service.AuthRelay].size)

        compose.onAllNodesWithTag(DRAG_HANDLE, useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithText("Drag a server", substring = true).assertDoesNotExist()
    }

    /** The Nature sheet says "an area about 11 km across"; its server lists say it the same way, in Settings' unit. */
    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun theForagingServerListsSayAreasInTheNatureSheetsWordsAndInSettingsUnit() {
        var unit by mutableStateOf(DistanceUnit.Kilometres)
        var service by mutableStateOf(Service.OpenMeteo)
        compose.setContent {
            PubkyMapsTheme(distanceUnit = unit) {
                ServerListScreen(service, settings, onUpdate = {}, onAddServer = {}, onBack = {})
            }
        }

        fun intro() =
            compose
                .onNodeWithText("servers:", substring = true)
                .fetchSemanticsNode()
                .config[SemanticsProperties.Text]
                .joinToString()

        val metric = intro()
        assertTrue(metric, "Nature's foraging forecast" in metric)
        assertTrue(metric, "areas about 11\u00A0km across, never your exact view" in metric)
        unit = DistanceUnit.MilesFeet
        compose.waitForIdle()
        assertTrue(intro(), "areas about 6.8\u00A0mi across" in intro())
        service = Service.Photon
        compose.waitForIdle()
        assertTrue(intro(), "the country and region of a foraging forecast you open in Nature" in intro())
        for (text in listOf(metric, intro())) {
            for (word in listOf("grid", "cell", "~", "0.1°", "Foraging layer")) assertFalse("$word in $text", word in text)
        }
    }

    private fun draggingShot(name: String) {
        showLightStylesWithOwnTilesLast()
        dragOwnTilesUp(rows = 1)
        capture(name)
        lift()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun serverDraggedPhoneLight() = draggingShot("server-list-dragging-phone-light")

    @Test
    @Config(qualifiers = "$PHONE-night-mdpi")
    fun serverDraggedPhoneDark() = draggingShot("server-list-dragging-phone-dark")

    @Test
    @Config(qualifiers = "$TABLET-notnight-mdpi")
    fun serverDraggedTabletLight() = draggingShot("server-list-dragging-tablet-light")

    @Test
    @Config(qualifiers = "$TABLET-night-mdpi")
    fun serverDraggedTabletDark() = draggingShot("server-list-dragging-tablet-dark")

    // Where new collections are kept: the choices with their one-line explanations.

    private fun chooseCollections(name: String) {
        show { onUpdate -> StoredOnlineScreen(settings, onUpdate, onBack = {}) }
        compose.onNodeWithText("Collections").performClick()
        compose.onNodeWithText("Homeserver, private").assertExists()
        capture(name)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun storageChoicePhoneLight() = chooseCollections("storage-choice-phone-light")

    @Test
    @Config(qualifiers = "$PHONE-night-mdpi")
    fun storageChoicePhoneDark() = chooseCollections("storage-choice-phone-dark")

    @Test
    @Config(qualifiers = "$TABLET-notnight-mdpi")
    fun storageChoiceTabletLight() = chooseCollections("storage-choice-tablet-light")

    @Test
    @Config(qualifiers = "$TABLET-night-mdpi")
    fun storageChoiceTabletDark() = chooseCollections("storage-choice-tablet-dark")

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun choosingAnOptionStoresItAndClosesTheDialog() {
        show { onUpdate -> StoredOnlineScreen(settings, onUpdate, onBack = {}) }
        compose.onNodeWithText("Collections").performClick()
        compose.onNode(hasText("Public") and isSelectable()).performClick()

        assertEquals(StorageChoice.Public, settings.storage(DataKind.Lists))
        compose.onNodeWithText("Cancel").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun theListNamesOnlyTheDataTheAppHas() {
        show { onUpdate -> StoredOnlineScreen(settings, onUpdate, onBack = {}) }

        for (title in listOf("Bookmarks", "Collections", "Photo locations", "Tags", "Posts")) {
            compose.onNodeWithText(title).assertExists()
        }
        for (title in listOf("Home and work", "Check-ins", "Recorded tracks", "Location history")) {
            compose.onNodeWithText(title).assertDoesNotExist()
        }
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun departuresServerListShowsApiTypesAndAddScreenLetsUserPickType() {
        var adding by mutableStateOf(false)
        show { onUpdate ->
            if (adding) {
                AddServerScreen(Service.Departures, settings, onUpdate, onDone = { adding = false })
            } else {
                ServerListScreen(Service.Departures, settings, onUpdate, onAddServer = { adding = true }, onBack = {})
            }
        }
        compose.onNodeWithText("Transport API (Switzerland)").assertExists()
        compose.onNodeWithText("Transitous / MOTIS (worldwide)").assertExists()
        capture("server-list-departures-phone-light")

        compose.onNodeWithText("Add server").performClick()
        compose.onNodeWithText("Server type").assertExists()
        capture("add-server-departures-phone-light", textCursor = true)

        compose.onNode(hasText("Transport API (Switzerland)") and isSelectable()).performClick()
        compose.onNode(hasSetTextAction() and hasText("https://")).performTextReplacement("https://transport.example.ch")
        compose.onNodeWithText("Add").performClick()

        val added = settings.servers[Service.Departures].last()
        assertEquals("https://transport.example.ch", added.url)
        assertEquals(DeparturesApi.TransportApi, added.departuresApi)
        assertEquals(listOf(ServerDefaults.opendataChTimetable), added.attribution)
    }

    @Test
    @Config(qualifiers = "$PHONE-night-mdpi")
    fun departuresAddServerPhoneDark() {
        show { onUpdate -> AddServerScreen(Service.Departures, settings, onUpdate, onDone = {}) }
        compose.onNodeWithText("Server type").assertExists()
        capture("add-server-departures-phone-dark", textCursor = true)
    }
}
