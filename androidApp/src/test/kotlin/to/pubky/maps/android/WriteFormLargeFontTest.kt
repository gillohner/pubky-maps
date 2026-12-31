package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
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
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.osm.NotePage
import to.pubky.maps.osm.NoteTarget
import to.pubky.maps.osm.OsmUser
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.FactLinkKind
import to.pubky.maps.write.FoundChoices
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState
import to.pubky.maps.write.TypedForm
import to.pubky.maps.write.TypedKind
import to.pubky.maps.write.TypedPostPage

/**
 * Verifies that wrapped floating labels on [NotePage], [TypedPostPage], and [EditCollectionPage]'s
 * place-note editor reserve extra top clearance via [to.pubky.maps.ui.floatingLabelClearance] at
 * 200 % font and narrow widths (280 dp) without changing 100 %-font layouts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w280dp-h780dp-notnight-mdpi")
class WriteFormLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private val pin = GeoPoint(47.3722, 8.5446)
    private val schoberTarget = NoteTarget(pin, "Conditorei Schober", OsmId(OsmType.Node, 270803095))
    private val choices = FoundChoices.of("https://www.openstreetmap.org/way/26286213", pin)

    private fun textLayout(node: SemanticsNodeInteraction): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val action = node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
        action?.invoke(results)
        return results.single()
    }

    @Test
    fun notePageLabelClearsSwitchSubtitleAtLargeFontSplitPhone() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    NotePage(
                        target = schoberTarget,
                        text = "Closed for good.",
                        onTextChange = {},
                        send = null,
                        onSend = {},
                        onClose = {},
                        osmUser = OsmUser(1L, "AdaMapper"),
                    )
                }
            }
        }
        compose.onNodeWithText("What is wrong or missing?", useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/note-signed-in-large-font-split-phone-light.png")

        val subtitleBounds =
            compose.onNodeWithText("Send without your OpenStreetMap account", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val labelNode = compose.onNodeWithText("What is wrong or missing?", useUnmergedTree = true)
        val labelBounds = labelNode.getUnclippedBoundsInRoot()
        assertFalse("What is wrong or missing? should not overflow", textLayout(labelNode).didOverflowHeight)
        val gap = labelBounds.top - subtitleBounds.bottom
        assertTrue("Switch subtitle -> Note label gap ($gap) >= 12.dp", gap >= 12.dp)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun notePageKeepsNormalFontSpacingUnchanged() {
        compose.setContent {
            PubkyMapsTheme {
                NotePage(
                    target = schoberTarget,
                    text = "Closed for good.",
                    onTextChange = {},
                    send = null,
                    onSend = {},
                    onClose = {},
                    osmUser = OsmUser(1L, "AdaMapper"),
                )
            }
        }
        compose.waitForIdle()
        val subtitleBounds =
            compose.onNodeWithText("Send without your OpenStreetMap account", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val labelBounds = compose.onNodeWithText("What is wrong or missing?", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(18.dp, labelBounds.top - subtitleBounds.bottom)
    }

    @Test
    fun typedPostFoundFieldsClearSupportingTextAtLargeFontSplitPhone() {
        val foundForm =
            TypedForm(
                kind = TypedKind.Found,
                scientificName = "Cantharellus cibarius",
                vernacularName = "Chanterelle",
                speciesEmbed = "https://www.wikidata.org/wiki/Q188749",
                count = "12",
                eventDate = "2026-09-12",
                foundNote = "Under spruce",
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    TypedPostPage(
                        placeName = "Uetliberg",
                        form = foundForm,
                        onFormChange = {},
                        choices = choices,
                        grant = TypedPostsGrant.Allowed,
                        onPost = {},
                        onSignInAgain = {},
                        onClose = {},
                        publicExplained = true,
                    )
                }
            }
        }
        compose.onNodeWithText("Common name (optional)", useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
        val sciCounter = compose.onNodeWithText("21\u00A0/\u00A0100", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val commonNode = compose.onNodeWithText("Common name (optional)", useUnmergedTree = true)
        val commonBounds = commonNode.getUnclippedBoundsInRoot()
        assertFalse("Common name (optional) should not overflow", textLayout(commonNode).didOverflowHeight)

        compose.onNodeWithText("Wikidata page (optional)", useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
        val commonCounter = compose.onNodeWithText("11\u00A0/\u00A0100", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val wikidataNode = compose.onNodeWithText("Wikidata page (optional)", useUnmergedTree = true)
        val wikidataBounds = wikidataNode.getUnclippedBoundsInRoot()
        assertFalse("Wikidata page (optional) should not overflow", textLayout(wikidataNode).didOverflowHeight)

        compose.onNodeWithText("How many (optional)", useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/typed-post-found-large-font-split-phone-light.png")
        val wikidataHint =
            compose
                .onNodeWithText("Links this find to its Wikidata species page; leave blank offline.", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
        val countNode = compose.onNodeWithText("How many (optional)", useUnmergedTree = true)
        val countBounds = countNode.getUnclippedBoundsInRoot()
        assertFalse("How many (optional) should not overflow", textLayout(countNode).didOverflowHeight)

        compose.onNodeWithText("Date (optional)", useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
        val countHint = compose.onNodeWithText("1 to 10000", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val dateNode = compose.onNodeWithText("Date (optional)", useUnmergedTree = true)
        val dateBounds = dateNode.getUnclippedBoundsInRoot()
        assertFalse("Date (optional) should not overflow", textLayout(dateNode).didOverflowHeight)

        assertTrue("Scientific counter -> Common name gap >= 12.dp", commonBounds.top - sciCounter.bottom >= 12.dp)
        assertTrue("Common counter -> Wikidata gap >= 12.dp", wikidataBounds.top - commonCounter.bottom >= 12.dp)
        assertTrue("Wikidata hint -> How many gap >= 12.dp", countBounds.top - wikidataHint.bottom >= 12.dp)
        assertTrue("How many hint -> Date gap >= 12.dp", dateBounds.top - countHint.bottom >= 12.dp)
    }

    @Test
    fun typedPostFoundFieldsClearSupportingTextInRtlAtLargeFontSplitPhone() {
        val foundForm =
            TypedForm(
                kind = TypedKind.Found,
                scientificName = "Cantharellus cibarius",
                vernacularName = "Chanterelle",
                speciesEmbed = "https://www.wikidata.org/wiki/Q188749",
                count = "12",
                eventDate = "2026-09-12",
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                PubkyMapsTheme {
                    TypedPostPage(
                        placeName = "Uetliberg",
                        form = foundForm,
                        onFormChange = {},
                        choices = choices,
                        grant = TypedPostsGrant.Allowed,
                        onPost = {},
                        onSignInAgain = {},
                        onClose = {},
                        publicExplained = true,
                    )
                }
            }
        }
        compose.onNodeWithText("Common name (optional)", useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
        val sciCounter = compose.onNodeWithText("21\u00A0/\u00A0100", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val commonNode = compose.onNodeWithText("Common name (optional)", useUnmergedTree = true)
        val commonBounds = commonNode.getUnclippedBoundsInRoot()
        assertFalse("RTL Common name (optional) should not overflow", textLayout(commonNode).didOverflowHeight)

        compose.onNodeWithText("Wikidata page (optional)", useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
        val commonCounter = compose.onNodeWithText("11\u00A0/\u00A0100", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val wikidataNode = compose.onNodeWithText("Wikidata page (optional)", useUnmergedTree = true)
        val wikidataBounds = wikidataNode.getUnclippedBoundsInRoot()
        assertFalse("RTL Wikidata page (optional) should not overflow", textLayout(wikidataNode).didOverflowHeight)

        compose.onNodeWithText("How many (optional)", useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
        val wikidataHint =
            compose
                .onNodeWithText("Links this find to its Wikidata species page; leave blank offline.", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
        val countNode = compose.onNodeWithText("How many (optional)", useUnmergedTree = true)
        val countBounds = countNode.getUnclippedBoundsInRoot()
        assertFalse("RTL How many (optional) should not overflow", textLayout(countNode).didOverflowHeight)

        compose.onNodeWithText("Date (optional)", useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
        val countHint = compose.onNodeWithText("1 to 10000", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val dateNode = compose.onNodeWithText("Date (optional)", useUnmergedTree = true)
        val dateBounds = dateNode.getUnclippedBoundsInRoot()
        assertFalse("RTL Date (optional) should not overflow", textLayout(dateNode).didOverflowHeight)

        assertTrue("RTL Scientific counter -> Common name gap >= 12.dp", commonBounds.top - sciCounter.bottom >= 12.dp)
        assertTrue("RTL Common counter -> Wikidata gap >= 12.dp", wikidataBounds.top - commonCounter.bottom >= 12.dp)
        assertTrue("RTL Wikidata hint -> How many gap >= 12.dp", countBounds.top - wikidataHint.bottom >= 12.dp)
        assertTrue("RTL How many hint -> Date gap >= 12.dp", dateBounds.top - countHint.bottom >= 12.dp)
    }

    @Test
    fun typedPostFactsLinkClearsChipRowAtLargeFontSplitPhone() {
        val factsForm =
            TypedForm(
                kind = TypedKind.Facts,
                factLinkKind = FactLinkKind.Instagram,
                factLinkValue = "@conditoreischober",
                factsNote = "Step-free back entrance",
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    TypedPostPage(
                        placeName = "Conditorei Schober",
                        form = factsForm,
                        onFormChange = {},
                        choices = choices,
                        grant = TypedPostsGrant.Allowed,
                        onPost = {},
                        onSignInAgain = {},
                        onClose = {},
                        publicExplained = true,
                        focusLink = true,
                    )
                }
            }
        }
        compose.onNodeWithText("Instagram link or @handle", useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
        val chipBounds = compose.onNodeWithText("Tripadvisor", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val linkNode = compose.onNodeWithText("Instagram link or @handle", useUnmergedTree = true)
        val linkBounds = linkNode.getUnclippedBoundsInRoot()
        assertFalse("Instagram link or @handle should not overflow", textLayout(linkNode).didOverflowHeight)
        val gap = linkBounds.top - chipBounds.bottom
        assertTrue("Tripadvisor chip -> Instagram link label gap ($gap) >= 12.dp", gap >= 12.dp)
    }

    @Test
    fun typedPostRatingPromptClearsHelperTextAtLargeFontSplitPhone() {
        val ratingForm = TypedForm(kind = TypedKind.Rating, rating = 8, ratingText = "Great coffee")
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    TypedPostPage(
                        placeName = "Conditorei Schober",
                        form = ratingForm,
                        onFormChange = {},
                        choices = choices,
                        grant = TypedPostsGrant.Allowed,
                        onPost = {},
                        onSignInAgain = {},
                        onClose = {},
                        publicExplained = true,
                    )
                }
            }
        }
        compose.onNodeWithText("What is it like? (optional)", useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
        val helperBounds =
            compose.onNodeWithText("4 stars · tap a star again for a half star", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val labelNode = compose.onNodeWithText("What is it like? (optional)", useUnmergedTree = true)
        val labelBounds = labelNode.getUnclippedBoundsInRoot()
        assertFalse("What is it like? (optional) should not overflow", textLayout(labelNode).didOverflowHeight)
        val gap = labelBounds.top - helperBounds.bottom
        assertTrue("Rating helper -> prompt label gap ($gap) >= 12.dp", gap >= 12.dp)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun typedPostFoundKeepsNormalFontSpacingUnchanged() {
        val foundForm =
            TypedForm(
                kind = TypedKind.Found,
                scientificName = "Cantharellus cibarius",
                vernacularName = "Chanterelle",
                speciesEmbed = "https://www.wikidata.org/wiki/Q188749",
            )
        compose.setContent {
            PubkyMapsTheme {
                TypedPostPage(
                    placeName = "Uetliberg",
                    form = foundForm,
                    onFormChange = {},
                    choices = choices,
                    grant = TypedPostsGrant.Allowed,
                    onPost = {},
                    onSignInAgain = {},
                    onClose = {},
                    publicExplained = true,
                )
            }
        }
        compose.onNodeWithText("Wikidata page (optional)", useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()
        val sciCounter = compose.onNodeWithText("21\u00A0/\u00A0100", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val commonBounds = compose.onNodeWithText("Common name (optional)", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val commonCounter = compose.onNodeWithText("11\u00A0/\u00A0100", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val wikidataBounds = compose.onNodeWithText("Wikidata page (optional)", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(16.dp, commonBounds.top - sciCounter.bottom)
        assertEquals(16.dp, wikidataBounds.top - commonCounter.bottom)
    }

    @Test
    fun editPlaceNotePageClearsTopBarAtLargeFontSplitPhone() {
        val uri = "https://www.openstreetmap.org/node/270803095"
        val list =
            OwnList(
                uri = "phone:1",
                kept = Kept.Phone,
                name = "Coffee",
                items = listOf(uri),
                notes = mapOf(uri to "Great terrace"),
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    SavedScreen(
                        state =
                            SavedScreenState(
                                places = emptyList(),
                                lists = listOf(list),
                                signedIn = false,
                                names = mapOf(uri to "Conditorei Schober"),
                            ),
                        onOpen = { _, _ -> },
                        onBack = {},
                        onUpdateList = { _, _ -> },
                        initialCollection = list.uri,
                    )
                }
            }
        }
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Conditorei Schober"))
        compose.onNode(hasText("Conditorei Schober") and hasClickAction()).performClick()
        compose.waitForIdle()
        val barSubtitleBounds = compose.onNodeWithText("Conditorei Schober", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val noteLabelNode = compose.onNodeWithText("Note (optional)", useUnmergedTree = true)
        val noteBounds = noteLabelNode.getUnclippedBoundsInRoot()
        assertFalse("Note (optional) should not overflow", textLayout(noteLabelNode).didOverflowHeight)
        val gap = noteBounds.top - barSubtitleBounds.bottom
        assertTrue("Place note bar -> Note (optional) label gap ($gap) >= 12.dp", gap >= 12.dp)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun editPlaceNotePageKeepsNormalFontSpacingUnchanged() {
        val uri = "https://www.openstreetmap.org/node/270803095"
        val list =
            OwnList(
                uri = "phone:1",
                kept = Kept.Phone,
                name = "Coffee",
                items = listOf(uri),
                notes = mapOf(uri to "Great terrace"),
            )
        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    state =
                        SavedScreenState(
                            places = emptyList(),
                            lists = listOf(list),
                            signedIn = false,
                            names = mapOf(uri to "Conditorei Schober"),
                        ),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onUpdateList = { _, _ -> },
                    initialCollection = list.uri,
                )
            }
        }
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Conditorei Schober"))
        compose.onNode(hasText("Conditorei Schober") and hasClickAction()).performClick()
        compose.waitForIdle()
        val barSubtitleBounds = compose.onNodeWithText("Conditorei Schober", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val noteBounds = compose.onNodeWithText("Note (optional)", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(16.dp, noteBounds.top - barSubtitleBounds.bottom)
    }
}
