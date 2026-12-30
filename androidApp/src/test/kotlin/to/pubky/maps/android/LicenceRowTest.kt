package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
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
private const val APACHE_TEXT = "Apache License, Version 2.0, January 2004"
private const val PUBKY_TEXT = "Copyright the pubky authors"

/**
 * Real long entries of the shipped list (names up to 47 characters), and a crate under two licences
 * as most of the core's are: its own licence text without a page, and Apache-2.0 with its text and a
 * page. BSD-3-Clause has a page and no text.
 */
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
          "licenses": ["rust-mit", "Apache-2.0"]
        }
      ],
      "licenses": {
        "Apache-2.0": { "name": "Apache License 2.0", "url": "https://spdx.org/licenses/Apache-2.0.html", "spdxId": "Apache-2.0", "content": "$APACHE_TEXT" },
        "BSD-3-Clause": { "name": "BSD 3-Clause License", "url": "https://spdx.org/licenses/BSD-3-Clause.html", "spdxId": "BSD-3-Clause" },
        "rust-mit": { "name": "MIT License", "hash": "rust-mit", "content": "$PUBKY_TEXT" }
      }
    }
"""

/**
 * The longest licence names of the core's Rust crates: aws-lc-sys's expression, its only licence
 * (its own file holds every text), and rustix's choice, whose own files hold the LLVM exception,
 * besides the shared Apache-2.0.
 */
private const val LONG_LICENCE =
    "ISC AND (Apache-2.0 OR ISC) AND Apache-2.0 AND MIT AND BSD-3-Clause AND (Apache-2.0 OR ISC OR MIT) AND (Apache-2.0 OR ISC OR MIT-0)"
private const val LLVM_CHOICE = "Apache-2.0 WITH LLVM-exception OR Apache-2.0 OR MIT"

private const val LONG_LICENCE_JSON = """
    {
      "libraries": [
        {
          "uniqueId": "crates.io:aws-lc-sys",
          "artifactVersion": "0.47.0",
          "name": "aws-lc-sys",
          "licenses": ["rust-long"]
        },
        {
          "uniqueId": "crates.io:rustix",
          "artifactVersion": "1.1.6",
          "name": "rustix",
          "licenses": ["rust-llvm", "Apache-2.0"]
        }
      ],
      "licenses": {
        "Apache-2.0": { "name": "Apache License 2.0", "url": "https://spdx.org/licenses/Apache-2.0.html", "spdxId": "Apache-2.0", "content": "$APACHE_TEXT" },
        "rust-long": { "name": "$LONG_LICENCE", "hash": "rust-long", "content": "$PUBKY_TEXT" },
        "rust-llvm": { "name": "$LLVM_CHOICE", "hash": "rust-llvm", "content": "$PUBKY_TEXT" }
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
        json: String = LONG_LICENCES_JSON,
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
                PubkyMapsTheme { LicencesScreen(libraries = parseLicences(json), onBack = {}) }
            }
        }
        compose.waitForIdle()
    }

    private fun tap(name: String) {
        compose.onNodeWithText(name, useUnmergedTree = true).performClick()
        compose.waitForIdle()
    }

    /** The first [text] on the screen, from the top (two libraries share the Apache-2.0 badge). */
    private fun node(text: String): SemanticsNode = compose.onAllNodesWithText(text, useUnmergedTree = true).onFirst().fetchSemanticsNode()

    private fun layoutOf(text: String): TextLayoutResult = layoutOf(node(text))

    private fun layoutOf(node: SemanticsNode): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(results)
        return results.single()
    }

    /** [text] is drawn whole: no line ends in "…" and it lies inside the screen's width. */
    private fun assertWhole(text: String) = assertWhole(node(text))

    private fun assertWhole(shown: SemanticsNode) {
        val text =
            shown.config
                .getOrNull(SemanticsProperties.Text)
                ?.joinToString()
                .orEmpty()
        // Not hasVisualOverflow: the layout this node hands out has its paragraph at the room's
        // width and its size at the text's, so a text narrower than its room reads as overflowing.
        val layout = layoutOf(shown)
        assertFalse("$text is cut", layout.didOverflowHeight || (0 until layout.lineCount).any(layout::isLineEllipsized))
        // Unclipped: boundsInRoot is cut to the list, so it never reaches past the screen.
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
    fun atTheLargestFontALongLicenceNameIsWholeInItsBadgeAndItsButton() {
        show(fontScale = 2f, json = LONG_LICENCE_JSON)
        tap("aws-lc-sys")

        assertWhole(LONG_LICENCE)
        assertTrue("the long licence wraps", layoutOf(LONG_LICENCE).lineCount > 1)
        assertWhole("Licence")

        tap("rustix")
        // rustix's licences show as a badge and as a button each.
        for (licence in listOf(LLVM_CHOICE, "Apache License 2.0")) {
            val shown = compose.onAllNodesWithText(licence, useUnmergedTree = true).fetchSemanticsNodes()
            assertEquals("$licence as badge and button", 2, shown.size)
            for (node in shown) assertWhole(node)
        }
        compose.onNode(hasContentDescription("$LLVM_CHOICE, licence of rustix") and hasClickAction()).assertExists()
    }

    @Test
    fun aWrappedLicenceBadgeKeepsAOneLinePillsCornersSoItsFirstLineIsNotCut() {
        show(fontScale = 2f, json = LONG_LICENCE_JSON)
        assertFirstLineInsideTheBadge()
    }

    @Test
    fun aWrappedLicenceBadgeHasAOneLinePillsCornersOnItsFirstFrame() {
        // The clock stopped: what the badge draws before any state set while laying it out lands.
        compose.mainClock.autoAdvance = false
        show(fontScale = 2f, json = LONG_LICENCE_JSON)
        assertFirstLineInsideTheBadge()
    }

    private fun assertFirstLineInsideTheBadge() {
        val text = node(LONG_LICENCE)
        val firstLine = layoutOf(text).run { (getLineTop(0) + getLineBottom(0)) / 2 }
        val image = compose.onRoot().captureToImage().toPixelMap()
        // In the badge's padding, just left of the name: beside its first line and halfway down it
        // is the badge's own colour. Rounded as a whole, the 5-line badge's corner cut the first
        // line's start ("SC AND" for "ISC AND") and showed the row's colour there.
        val x = (text.positionInRoot.x - 2 * text.layoutInfo.density.density).toInt()
        val besideFirstLine = image[x, (text.positionInRoot.y + firstLine).toInt()]
        val besideMiddle = image[x, (text.positionInRoot.y + text.size.height / 2f).toInt()]
        assertEquals(besideMiddle, besideFirstLine)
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
    fun theLinksOpenTheSourceTheWebsiteTheSponsorAndTheLicencesText() {
        show()
        tap(LONG_NAME)

        compose.onNodeWithText("Source code").performClick()
        compose.onNodeWithText("Website").performClick()
        compose.onNodeWithText("Sponsor").performClick()
        assertEquals(
            listOf(
                "https://sqldelight.example.org/source",
                "https://sqldelight.example.org",
                "https://sqldelight.example.org/sponsor",
            ),
            opened,
        )

        // The list carries Apache-2.0's text, so it shows in the app, also offline.
        compose.onNodeWithText("Licence").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(APACHE_TEXT, substring = true).assertExists()
        assertEquals(3, opened.size)
    }

    @Test
    fun aLicenceWithoutItsTextOpensItsPage() {
        show()
        tap("MapLibre Compose")

        compose.onNodeWithText("Licence").performClick()

        assertEquals(listOf("https://spdx.org/licenses/BSD-3-Clause.html"), opened)
    }

    @Test
    fun aLibraryUnderSeveralLicencesHasAButtonForEachThatOpensItsOwn() {
        show()
        tap("pubky")
        compose.onNode(hasText("Licence") and hasClickAction()).assertDoesNotExist()

        compose.onNode(hasContentDescription("MIT License, licence of pubky") and hasText("MIT License")).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(PUBKY_TEXT, substring = true).assertExists()
        compose.onNodeWithText(APACHE_TEXT, substring = true).assertDoesNotExist()
        compose.onNodeWithText("OK").performClick()
        compose.waitForIdle()

        compose.onNode(hasContentDescription("Apache License 2.0, licence of pubky") and hasClickAction()).performClick()
        compose.waitForIdle()
        compose.onNodeWithText(APACHE_TEXT, substring = true).assertExists()
        compose.onNodeWithText(PUBKY_TEXT, substring = true).assertDoesNotExist()
        assertTrue(opened.isEmpty())
    }

    @Test
    fun talkBackHearsEachLinkWithTheLibrarysName() {
        show()
        tap(LONG_NAME)

        for ((shown, spoken) in listOf(
            "Source code" to "Source code of $LONG_NAME",
            "Website" to "Website of $LONG_NAME",
            "Sponsor" to "Sponsor $LONG_NAME",
            "Licence" to "Licence of $LONG_NAME",
        )) {
            compose.onNode(hasText(shown) and hasClickAction()).assert(hasContentDescription(spoken))
        }
    }

    @Test
    fun talkBackHearsWhetherARowsLinksAreShown() {
        show()
        val row = compose.onNodeWithText("MapLibre Compose")
        row.assert(stateDescription("Collapsed"))

        tap("MapLibre Compose")
        row.assert(stateDescription("Expanded"))

        tap("MapLibre Compose")
        row.assert(stateDescription("Collapsed"))
    }

    private fun stateDescription(state: String) =
        SemanticsMatcher("state description $state") { it.config.getOrNull(SemanticsProperties.StateDescription) == state }

    private fun onClickLabel(label: String) =
        SemanticsMatcher("on click label $label") { it.config.getOrNull(SemanticsActions.OnClick)?.label == label }

    private fun capture(
        file: String,
        fontScale: Float = 1f,
        tapped: String = LONG_NAME,
        json: String = LONG_LICENCES_JSON,
    ) {
        show(fontScale, json = json)
        tap(tapped)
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

    @Test
    fun tappedSeveralLicencesPhoneLight() = capture("licences-tapped-several-licences-phone-light", tapped = "pubky")

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun tappedSeveralLicencesPhoneDark() = capture("licences-tapped-several-licences-phone-dark", tapped = "pubky")

    @Test
    fun tappedLongLicenceLargeFontPhoneLight() =
        capture("licences-tapped-long-licence-large-font-phone-light", fontScale = 2f, tapped = "rustix", json = LONG_LICENCE_JSON)

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun tappedLongLicenceLargeFontPhoneDark() =
        capture("licences-tapped-long-licence-large-font-phone-dark", fontScale = 2f, tapped = "rustix", json = LONG_LICENCE_JSON)
}
