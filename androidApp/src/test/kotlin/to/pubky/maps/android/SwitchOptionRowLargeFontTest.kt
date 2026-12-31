package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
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
import to.pubky.maps.osm.NotePage
import to.pubky.maps.osm.NoteTarget
import to.pubky.maps.osm.OsmEditPage
import to.pubky.maps.osm.OsmEditTarget
import to.pubky.maps.osm.OsmPlaceFormState
import to.pubky.maps.osm.OsmUser
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * The switch rows of the OpenStreetMap pages (the note's Stay anonymous, the edit's Verification)
 * keep every word whole: at 200 % font on a 280 dp split screen the switch moves under the text,
 * at the normal font it stays beside it.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w280dp-h780dp-notnight-mdpi")
class SwitchOptionRowLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private val pin = GeoPoint(47.3722, 8.5446)
    private val target = NoteTarget(pin, "Conditorei Schober", OsmId(OsmType.Node, 270803095))
    private val user = OsmUser(1L, "AdaMapper")
    private val subtitle = "Send without your OpenStreetMap account"

    private fun textLayout(node: SemanticsNodeInteraction): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        node
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(results)
        return results.single()
    }

    private fun assertWordsWhole(text: String) {
        val layout = textLayout(compose.onNodeWithText(text, useUnmergedTree = true))
        for (line in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(line)
            val atSpace = text[end - 1].isWhitespace() || (end < text.length && text[end].isWhitespace())
            assertTrue(
                "\"$text\" broke mid-word after \"${text.substring(0, end)}\" (${layout.lineCount} lines)",
                atSpace,
            )
        }
    }

    private fun setNotePage(fontScale: Float) {
        compose.setContent {
            val density = LocalDensity.current
            var anonymous by remember { mutableStateOf(false) }
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                PubkyMapsTheme {
                    NotePage(
                        target = target,
                        text = "Closed for good.",
                        onTextChange = {},
                        send = null,
                        onSend = {},
                        onClose = {},
                        osmUser = user,
                        stayAnonymous = anonymous,
                        onStayAnonymousChange = { anonymous = it },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun rowState(): ToggleableState? =
        compose
            .onNodeWithText("Stay anonymous")
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.ToggleableState)

    @Test
    fun stayAnonymousKeepsOpenStreetMapWholeAndPutsTheSwitchUnderItAtLargeFontOnSplitScreen() {
        setNotePage(fontScale = 2f)
        val row = compose.onNodeWithText("Stay anonymous").performScrollTo()

        assertWordsWhole(subtitle)
        val rowBounds = row.getUnclippedBoundsInRoot()
        val subtitleBounds = compose.onNodeWithText(subtitle, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "the switch (at least 32 dp tall) sits under the subtitle: row $rowBounds, subtitle $subtitleBounds",
            rowBounds.bottom - subtitleBounds.bottom >= 32.dp,
        )

        assertEquals(ToggleableState.Off, rowState())
        row.performClick()
        compose.waitForIdle()
        assertEquals(ToggleableState.On, rowState())
        compose.onNodeWithText("It goes without your name", substring = true).assertExists()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun stayAnonymousKeepsTheSwitchBesideTheTextAtNormalFont() {
        setNotePage(fontScale = 1f)
        val rowBounds = compose.onNodeWithText("Stay anonymous").getUnclippedBoundsInRoot()
        val subtitleBounds = compose.onNodeWithText(subtitle, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "the switch (52 dp wide) sits beside the subtitle: row $rowBounds, subtitle $subtitleBounds",
            rowBounds.right - subtitleBounds.right >= 52.dp,
        )
        assertTrue("no line under the text for the switch", rowBounds.bottom - subtitleBounds.bottom < 16.dp)
    }

    @Test
    fun editVerificationKeepsOpenStreetMapWholeAtLargeFontOnSplitScreen() {
        val editTarget = OsmEditTarget(OsmId(OsmType.Node, 270803095), "Conditorei Schober", pin)
        val tags = mapOf("name" to "Conditorei Schober", "shop" to "bakery")
        compose.setContent {
            val density = LocalDensity.current
            var form by remember { mutableStateOf(OsmPlaceFormState.fromOsmTags(tags)) }
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    OsmEditPage(
                        target = editTarget,
                        form = form,
                        onFormChange = { form = it },
                        baseTags = tags,
                        fetching = false,
                        fetchError = null,
                        reviewing = false,
                        onReview = {},
                        onBackToForm = {},
                        comment = "",
                        onCommentChange = {},
                        send = null,
                        onSend = {},
                        onAcceptRemote = {},
                        onClose = {},
                        osmUser = user,
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("I checked this in person").performScrollTo()
        assertWordsWhole("Adds source=survey to your OpenStreetMap edit")
    }
}
