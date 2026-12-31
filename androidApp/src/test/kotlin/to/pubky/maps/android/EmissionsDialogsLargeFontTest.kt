package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.GermanPlate
import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.settings.EmissionsAndStickersScreen
import to.pubky.maps.settings.FirstRegistrationDialog
import to.pubky.maps.settings.RegistrationCountryDialog
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * Verifies that [FirstRegistrationDialog] and [RegistrationCountryDialog] in
 * `EmissionsAndStickersScreen.kt` scroll cleanly on short landscape / 200 %-font screens and
 * keep `RegistrationCountryDialog`'s search field properly sized on narrow split screens while
 * preserving 100 %-font layouts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class EmissionsDialogsLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private fun hasNoCollectionInfo(): SemanticsMatcher =
        SemanticsMatcher("no CollectionInfo") { SemanticsProperties.CollectionInfo !in it.config }

    private fun assertDialogScrollsTo(substring: String) {
        val scrollNode = compose.onNode(hasScrollAction() and hasNoCollectionInfo() and hasAnyAncestor(isDialog()))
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

    private fun layoutOf(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose
            .onAllNodesWithText(text, useUnmergedTree = true)[0]
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(results)
        return results.single()
    }

    @Test
    @Config(qualifiers = "w280dp-h220dp-notnight-mdpi", fontScale = 1f)
    fun firstRegistrationDialogScrollsWithErrorWhenShort() {
        var current by mutableStateOf(VehicleProfile(kind = VehicleKind.Car, fuelOrPlug = "fuel:diesel"))
        compose.setContent {
            PubkyMapsTheme {
                EmissionsAndStickersScreen(
                    vehicle = current,
                    onVehicleChange = { current = it },
                    onBack = {},
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("First registration"))
        compose.onNodeWithText("First registration").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("1850")
        compose.onNodeWithText("Save").performClick()
        assertDialogScrollsTo("Enter a 4-digit year")
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextReplacement("2015")
        compose.onNodeWithText("Save").performClick()
        assertEquals(2015, current.firstRegistrationYear)
    }

    @Test
    @Config(qualifiers = "w280dp-h220dp-notnight-mdpi", fontScale = 1f)
    fun firstRegistrationDialogScrollsInRtlWhenShort() {
        var current by mutableStateOf(VehicleProfile(kind = VehicleKind.Car, fuelOrPlug = "fuel:diesel"))
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                PubkyMapsTheme {
                    EmissionsAndStickersScreen(
                        vehicle = current,
                        onVehicleChange = { current = it },
                        onBack = {},
                    )
                }
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("First registration"))
        compose.onNodeWithText("First registration").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("1850")
        compose.onNodeWithText("Save").performClick()
        assertDialogScrollsTo("Enter a 4-digit year")
        compose.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        compose.onNodeWithText("Save").assertDoesNotExist()
        assertNull(current.firstRegistrationYear)
    }

    @Test
    @Config(qualifiers = "w320dp-h240dp-notnight-mdpi", fontScale = 1f)
    fun registrationCountryDialogScrollsWithSuggestionWhenShort() {
        var current by mutableStateOf(
            VehicleProfile(kind = VehicleKind.Car, fuelOrPlug = "fuel:diesel", germanPlate = GermanPlate.Electric),
        )
        compose.setContent {
            PubkyMapsTheme {
                EmissionsAndStickersScreen(
                    vehicle = current,
                    onVehicleChange = { current = it },
                    onBack = {},
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Country of registration"))
        compose.onNodeWithText("Country of registration").performClick()
        val scrollNode = compose.onNode(hasScrollAction() and hasNoCollectionInfo() and hasAnyAncestor(isDialog()))
        val axis = scrollNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        assertTrue("Expected scrollable dialog overflow (axis=$axis)", (axis?.maxValue() ?: 0f) > 0f)
        scrollNode.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 120f) }
        val afterAxis = scrollNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        assertTrue("Expected scroll offset > 0 (afterAxis=$afterAxis)", afterAxis != null && afterAxis.value() > 0f)
        compose.onNode(hasText("Not set") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNodeWithText("Cancel").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("Germany")
        scrollNode.performScrollToNode(hasText("Germany (DE)"))
        compose.onNode(hasText("Germany (DE)") and hasAnyAncestor(isDialog())).assertIsDisplayed().performClick()
        assertEquals("DE", current.registrationCountry)
    }

    @Test
    @Config(qualifiers = "w280dp-h640dp-notnight-mdpi", fontScale = 2f)
    fun registrationCountrySearchWrapsPlaceholderAndShrinksOnTypingAtLargeFont() {
        compose.setContent {
            PubkyMapsTheme {
                RegistrationCountryDialog(
                    selectedCode = null,
                    suggestedCode = null,
                    onSelect = {},
                    onDismiss = {},
                )
            }
        }
        val layout = layoutOf("Search country or code")
        assertTrue("Expected wrapped placeholder >= 2 lines, got ${layout.lineCount}", layout.lineCount >= 2)
        assertFalse("Expected placeholder not to overflow height", layout.didOverflowHeight)

        val field = compose.onNode(hasSetTextAction())
        val emptyBounds = field.getUnclippedBoundsInRoot()
        field.performClick()
        compose.waitForIdle()
        assertTrue(field.fetchSemanticsNode().config.getOrElse(SemanticsProperties.Focused) { false })
        field.performTextReplacement("Germany")
        compose.waitForIdle()
        val typedBounds = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        assertTrue(
            "Expected typed single-line height < wrapped placeholder height ($emptyBounds), got $typedBounds",
            (typedBounds.bottom - typedBounds.top) < (emptyBounds.bottom - emptyBounds.top) - 16.dp,
        )
    }

    @Test
    @Config(qualifiers = "w280dp-h640dp-notnight-mdpi", fontScale = 2f)
    fun registrationCountrySearchWrapsPlaceholderInRtlAtLargeFont() {
        var picked: String? = null
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                PubkyMapsTheme {
                    RegistrationCountryDialog(
                        selectedCode = null,
                        suggestedCode = null,
                        onSelect = { picked = it },
                        onDismiss = {},
                    )
                }
            }
        }
        val layout = layoutOf("Search country or code")
        assertTrue("Expected wrapped RTL placeholder >= 2 lines, got ${layout.lineCount}", layout.lineCount >= 2)
        assertFalse("Expected RTL placeholder not to overflow height", layout.didOverflowHeight)
        compose.onNode(hasSetTextAction()).performTextReplacement("Germany")
        compose.onNode(hasText("Germany (DE)") and hasAnyAncestor(isDialog())).performClick()
        assertEquals("DE", picked)
    }

    @Test
    @Config(qualifiers = "w320dp-h470dp-notnight-mdpi", fontScale = 1f)
    fun registrationCountryNormalFontKeepsSingleLineFieldAndFiftySixDpHeight() {
        var current by mutableStateOf(VehicleProfile(kind = VehicleKind.Car, fuelOrPlug = "fuel:diesel"))
        compose.setContent {
            PubkyMapsTheme {
                EmissionsAndStickersScreen(
                    vehicle = current,
                    onVehicleChange = { current = it },
                    onBack = {},
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Country of registration"))
        compose.onNodeWithText("Country of registration").performClick()
        val placeholderLayout = layoutOf("Search country or code")
        assertEquals(1, placeholderLayout.lineCount)
        val bounds = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        assertEquals(56f, (bounds.bottom - bounds.top).value, 1f)
        compose.onNode(hasSetTextAction()).performTextReplacement("uk")
        compose.onNodeWithText("United Kingdom (GB)").performClick()
        assertEquals("GB", current.registrationCountry)
    }

    @Test
    fun firstRegistrationLargeFontLandscapeLight() {
        captureRoboImage(
            filePath = "screenshots/settings-emissions-first-registration-large-font-landscape-light.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = 480, heightDp = 320)
                    fontScale(2f)
                },
        ) {
            ScreenshotTheme {
                FirstRegistrationDialog(
                    initialYear = 2008,
                    onSave = {},
                    onDismiss = {},
                )
            }
        }
    }

    @Test
    fun countryDialogLargeFontLandscapeLight() {
        captureRoboImage(
            filePath = "screenshots/settings-emissions-country-large-font-landscape-light.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = 480, heightDp = 320)
                    fontScale(2f)
                },
        ) {
            ScreenshotTheme {
                RegistrationCountryDialog(
                    selectedCode = null,
                    suggestedCode = "DE",
                    onSelect = {},
                    onDismiss = {},
                )
            }
        }
    }
}
