package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.settings.LicencesScreen
import to.pubky.maps.settings.parseLicences
import to.pubky.maps.ui.PubkyMapsTheme

private const val PHONE_LIGHT = "w412dp-h915dp-notnight-mdpi"
private const val PHONE_DARK = "w412dp-h915dp-night-mdpi"

private const val LONG_NAME = "SQLDelight Multiplatform Runtime (Experimental)"
private const val LONG_AUTHOR = "Square, Inc. and the SQLDelight contributors"

/** Real long entries of the shipped list (names up to 47 characters), and a licence that has only its text. */
private const val LONG_LICENCES_JSON = """
    {
      "libraries": [
        {
          "uniqueId": "app.cash.sqldelight:runtime",
          "artifactVersion": "2.1.0-alpha",
          "name": "$LONG_NAME",
          "developers": [{ "name": "$LONG_AUTHOR" }],
          "licenses": ["Apache-2.0"],
          "website": "https://sqldelight.example.org",
          "scm": { "url": "https://sqldelight.example.org/source" },
          "funding": [{ "platform": "GitHub", "url": "https://sqldelight.example.org/sponsor" }]
        },
        {
          "uniqueId": "org.maplibre.compose:maplibre-compose",
          "artifactVersion": "0.20.0",
          "name": "MapLibre Compose",
          "developers": [{ "name": "MapLibre" }],
          "licenses": ["BSD-3-Clause"]
        },
        {
          "uniqueId": "crates.io:pubky",
          "artifactVersion": "0.5.0",
          "name": "pubky",
          "licenses": ["rust-mit"]
        }
      ],
      "licenses": {
        "Apache-2.0": { "name": "Apache License 2.0", "url": "https://spdx.org/licenses/Apache-2.0.html", "spdxId": "Apache-2.0" },
        "BSD-3-Clause": { "name": "BSD 3-Clause License", "url": "https://spdx.org/licenses/BSD-3-Clause.html", "spdxId": "BSD-3-Clause" },
        "rust-mit": { "name": "MIT License", "hash": "rust-mit", "content": "Copyright the pubky authors" }
      }
    }
"""

/**
 * The licence list's rows: nothing is cut at Android's largest font (name, author, licence and the
 * links of a tapped row), the version stays beside a short name, and the links open what they name.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE_LIGHT)
class LicenceRowTest {
    @get:Rule
    val compose = createComposeRule()

    private val opened = mutableListOf<String>()

    private fun show(
        fontScale: Float = 1f,
        direction: LayoutDirection = LayoutDirection.Ltr,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale),
                LocalLayoutDirection provides direction,
                LocalUriHandler provides
                    object : UriHandler {
                        override fun openUri(uri: String) {
                            opened += uri
                        }
                    },
            ) {
                PubkyMapsTheme { LicencesScreen(libraries = parseLicences(LONG_LICENCES_JSON), onBack = {}) }
            }
        }
        compose.waitForIdle()
    }

    private fun tap(name: String) {
        compose.onNodeWithText(name, useUnmergedTree = true).performClick()
        compose.waitForIdle()
    }

    private fun node(text: String): SemanticsNode = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()

    private fun layoutOf(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node(text).config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single()
    }

    /** [text] is drawn whole: no line ends in "…" and it lies inside the screen's width. */
    private fun assertWhole(text: String) {
        // Not hasVisualOverflow: the layout this node hands out has its paragraph at the room's
        // width and its size at the text's, so a text narrower than its room reads as overflowing.
        val layout = layoutOf(text)
        assertFalse("$text is cut", layout.didOverflowHeight || (0 until layout.lineCount).any(layout::isLineEllipsized))
        // Unclipped: boundsInRoot is cut to the list, so it never reaches past the screen.
        val shown = node(text)
        val right = shown.positionInRoot.x + shown.size.width
        assertTrue(
            "$text runs out of the screen",
            right <=
                compose
                    .onRoot()
                    .fetchSemanticsNode()
                    .size.width,
        )
    }

    @Test
    fun atTheLargestFontNoNameAuthorLicenceOrLinkIsCut() {
        show(fontScale = 2f)
        tap(LONG_NAME)

        assertWhole(LONG_NAME)
        assertTrue("the long name wraps", layoutOf(LONG_NAME).lineCount > 1)
        assertWhole(LONG_AUTHOR)
        assertWhole("Apache License 2.0")
        assertWhole("2.1.0-alpha")
        for (link in listOf("Source code", "Website", "Sponsor", "Licence")) assertWhole(link)
    }

    @Test
    fun aLongNameOfTheShippedListIsWholeAtTheNormalFontToo() {
        show()

        assertWhole(LONG_NAME)
    }

    @Test
    fun theVersionStaysBesideANameThatFitsAndGoesUnderOneThatDoesNot() {
        show(fontScale = 2f)

        val shortName = node("MapLibre Compose").boundsInRoot
        val shortVersion = node("0.20.0").boundsInRoot
        assertEquals("beside the short name", shortName.top, shortVersion.top, 0.5f)
        assertTrue("at the row's end", shortVersion.left > shortName.right)

        val longName = node(LONG_NAME).boundsInRoot
        val longVersion = node("2.1.0-alpha").boundsInRoot
        assertTrue("under the long name", longVersion.top >= longName.bottom)
        assertEquals("at the name's start", longName.left, longVersion.left, 0.5f)
    }

    @Test
    fun rightToLeftTheNameStartsAtTheRightAndTheVersionEndsAtTheLeft() {
        show(fontScale = 2f, direction = LayoutDirection.Rtl)

        val shortName = node("MapLibre Compose").boundsInRoot
        val shortVersion = node("0.20.0").boundsInRoot
        assertEquals("beside the short name", shortName.top, shortVersion.top, 0.5f)
        assertTrue("at the row's end, on the left", shortVersion.right < shortName.left)

        val longName = node(LONG_NAME).boundsInRoot
        val longVersion = node("2.1.0-alpha").boundsInRoot
        assertTrue("under the long name", longVersion.top >= longName.bottom)
        assertEquals("at the name's start, on the right", longName.right, longVersion.right, 0.5f)
    }

    @Test
    fun aTapShowsTheLinksAndASecondHidesThem() {
        show()
        val row = compose.onNodeWithText("MapLibre Compose")
        row.assert(onClickLabel("Show links"))
        compose.onNodeWithText("Licence").assertDoesNotExist()

        tap("MapLibre Compose")
        row.assert(onClickLabel("Hide links"))
        // MapLibre Compose has no source code, website or sponsor page in the list, so only its licence shows.
        compose.onNodeWithText("Licence").assertExists()
        compose.onNodeWithText("Source code").assertDoesNotExist()
        compose.onNodeWithText("Website").assertDoesNotExist()
        compose.onNodeWithText("Sponsor").assertDoesNotExist()

        tap("MapLibre Compose")
        compose.onNodeWithText("Licence").assertDoesNotExist()
    }

    @Test
    fun theLinksOpenTheSourceTheWebsiteAndTheLicencePage() {
        show()
        tap(LONG_NAME)

        compose.onNodeWithText("Source code").performClick()
        compose.onNodeWithText("Website").performClick()
        compose.onNodeWithText("Sponsor").performClick()
        compose.onNodeWithText("Licence").performClick()

        assertEquals(
            listOf(
                "https://sqldelight.example.org/source",
                "https://sqldelight.example.org",
                "https://sqldelight.example.org/sponsor",
                "https://spdx.org/licenses/Apache-2.0.html",
            ),
            opened,
        )
    }

    @Test
    fun aLicenceWithoutAPageShowsItsTextInADialog() {
        show()
        tap("pubky")

        compose.onNodeWithText("Licence").performClick()
        compose.waitForIdle()

        compose.onNodeWithText("Copyright the pubky authors", substring = true).assertExists()
        assertTrue(opened.isEmpty())
    }

    private fun onClickLabel(label: String) =
        SemanticsMatcher("on click label $label") { it.config.getOrNull(SemanticsActions.OnClick)?.label == label }

    private fun capture(
        file: String,
        fontScale: Float = 1f,
    ) {
        show(fontScale)
        tap(LONG_NAME)
        compose.onRoot().captureRoboImage("screenshots/$file.png")
    }

    @Test
    fun tappedPhoneLight() = capture("licences-tapped-phone-light")

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun tappedPhoneDark() = capture("licences-tapped-phone-dark")

    @Test
    fun tappedLargeFontPhoneLight() = capture("licences-tapped-large-font-phone-light", fontScale = 2f)

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun tappedLargeFontPhoneDark() = capture("licences-tapped-large-font-phone-dark", fontScale = 2f)
}
