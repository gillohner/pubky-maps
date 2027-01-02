package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import to.pubky.maps.osm.OsmAddPlaceFormState
import to.pubky.maps.osm.OsmAddPlacePage
import to.pubky.maps.osm.OsmEditPage
import to.pubky.maps.osm.OsmEditTarget
import to.pubky.maps.osm.OsmNearbyPlace
import to.pubky.maps.osm.OsmPaymentKind
import to.pubky.maps.osm.OsmPlaceFormState
import to.pubky.maps.osm.OsmSiteKind
import to.pubky.maps.osm.OsmSiteService
import to.pubky.maps.osm.OsmUser
import to.pubky.maps.osm.yesNoChipTag
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.osmPlaceCategories
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * Nearby OpenStreetMap match rows in [OsmAddPlacePage] and payment rows in [OsmEditPage] wrap
 * their actions cleanly below full-width text at 200 % font or narrow widths while staying
 * side-by-side at normal font.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h780dp-notnight-mdpi")
class OsmFormLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private val pin = GeoPoint(47.3722, 8.5446)
    private val user = OsmUser(id = 42, displayName = "mapper42")

    private fun textLayout(node: SemanticsNodeInteraction): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val nodeSemantics = node.fetchSemanticsNode()
        val action = nodeSemantics.config[SemanticsActions.GetTextLayoutResult].action
        action?.invoke(results)
        return results.single()
    }

    private fun assertSingleUnclippedLine(
        node: SemanticsNodeInteraction,
        label: String,
    ) {
        val layout = textLayout(node)
        assertEquals("$label should stay on one line instead of squeezing", 1, layout.lineCount)
        assertFalse("$label should not overflow or ellipsize", layout.didOverflowHeight || layout.isLineEllipsized(0))
    }

    @Test
    fun nearbyPlaceUpdateInsteadWrapsBelowFullWidthDetailsAtLargeFont() {
        val nearby =
            OsmNearbyPlace(
                osm = OsmId(OsmType.Node, 555),
                name = "Bäckerei Konditorei Zum Goldenen Stern",
                categoryLabel = "Bakery",
                primaryKey = "shop",
                primaryValue = "bakery",
                point = pin,
                distanceMeters = 18.0,
                tags = mapOf("shop" to "bakery", "name" to "Bäckerei Konditorei Zum Goldenen Stern"),
            )
        var switchedTo: OsmEditTarget? = null
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    OsmAddPlacePage(
                        point = pin,
                        form = OsmAddPlaceFormState(),
                        onFormChange = {},
                        categoryQuery = "",
                        onCategoryQueryChange = {},
                        categories = osmPlaceCategories(),
                        nearbyPlaces = listOf(nearby),
                        fetchingNearby = false,
                        nearbyError = null,
                        reviewing = false,
                        onReview = {},
                        onBackToForm = {},
                        comment = "",
                        onCommentChange = {},
                        send = null,
                        onSend = {},
                        onConfirmNearbyAndSend = {},
                        onSwitchToEdit = { switchedTo = it },
                        onClose = {},
                        osmUser = user,
                    )
                }
            }
        }
        compose.waitForIdle()

        val titleNode = compose.onNodeWithText("Bäckerei Konditorei Zum Goldenen Stern").performScrollTo()
        val subtitleNode = compose.onNodeWithText("Bakery\u00A0· 18\u00A0m away").performScrollTo()
        val buttonNode = compose.onNodeWithText("Update instead").performScrollTo()
        assertSingleUnclippedLine(compose.onNodeWithText("Update instead", useUnmergedTree = true), "Update instead")

        val titleBounds = titleNode.getUnclippedBoundsInRoot()
        val subtitleBounds = subtitleNode.getUnclippedBoundsInRoot()
        val buttonBounds = buttonNode.getUnclippedBoundsInRoot()

        assertTrue(
            "Update instead ($buttonBounds) should stack below subtitle ($subtitleBounds) at 200 % font",
            buttonBounds.top >= subtitleBounds.bottom,
        )
        assertTrue(
            "Nearby title ($titleBounds) should span past button start (${buttonBounds.left}) when stacked",
            titleBounds.right > buttonBounds.left,
        )
        buttonNode.performClick()
        assertEquals(OsmId(OsmType.Node, 555), switchedTo?.osm)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun nearbyPlaceUpdateInsteadStaysBesideShortPlaceAtNormalFont() {
        val nearby =
            OsmNearbyPlace(
                osm = OsmId(OsmType.Node, 555),
                name = "Café Luna",
                categoryLabel = "Café",
                primaryKey = "amenity",
                primaryValue = "cafe",
                point = pin,
                distanceMeters = 12.0,
                tags = mapOf("amenity" to "cafe", "name" to "Café Luna"),
            )
        compose.setContent {
            PubkyMapsTheme {
                OsmAddPlacePage(
                    point = pin,
                    form = OsmAddPlaceFormState(),
                    onFormChange = {},
                    categoryQuery = "",
                    onCategoryQueryChange = {},
                    categories = osmPlaceCategories(),
                    nearbyPlaces = listOf(nearby),
                    fetchingNearby = false,
                    nearbyError = null,
                    reviewing = false,
                    onReview = {},
                    onBackToForm = {},
                    comment = "",
                    onCommentChange = {},
                    send = null,
                    onSend = {},
                    onConfirmNearbyAndSend = {},
                    onSwitchToEdit = {},
                    onClose = {},
                    osmUser = user,
                )
            }
        }
        compose.waitForIdle()

        val titleBounds = compose.onNodeWithText("Café Luna").performScrollTo().getUnclippedBoundsInRoot()
        val subtitleBounds = compose.onNodeWithText("Café\u00A0· 12\u00A0m away").performScrollTo().getUnclippedBoundsInRoot()
        val buttonBounds = compose.onNodeWithText("Update instead").performScrollTo().getUnclippedBoundsInRoot()

        assertTrue(
            "Update instead ($buttonBounds) should sit beside Café Luna ($titleBounds) at 1x font",
            buttonBounds.left >= titleBounds.right && buttonBounds.top < subtitleBounds.bottom,
        )
    }

    @Test
    fun paymentRowsWrapYesNoChipsBelowFullWidthLabelAtLargeFontOnNarrowPhone() {
        val target = OsmEditTarget(OsmId(OsmType.Node, 270803095), "Conditorei Schober", pin)
        val baseTags =
            mapOf(
                "name" to "Conditorei Schober",
                "shop" to "bakery",
                "payment:contactless" to "only_cards",
            )
        var latestForm = OsmPlaceFormState.fromOsmTags(baseTags)
        compose.setContent {
            val density = LocalDensity.current
            var form by remember { mutableStateOf(latestForm) }
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    OsmEditPage(
                        target = target,
                        form = form,
                        onFormChange = {
                            form = it
                            latestForm = it
                        },
                        baseTags = baseTags,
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

        // 3 Accessibility/diet sections + all OsmPaymentKind rows.
        val expectedCount = 3 + OsmPaymentKind.entries.size
        compose.onAllNodesWithText("Yes").assertCountEquals(expectedCount)
        compose.onAllNodesWithText("No").assertCountEquals(expectedCount)

        val contactlessIndex = 3 + OsmPaymentKind.Contactless.ordinal
        val onchainIndex = 3 + OsmPaymentKind.Onchain.ordinal
        val contactlessLabel = compose.onNodeWithText("Contactless").performScrollTo()
        val contactlessUnknown = compose.onNodeWithText("On OpenStreetMap: only_cards").performScrollTo()
        val contactlessYes = compose.onAllNodesWithText("Yes")[contactlessIndex].performScrollTo()
        val contactlessNo = compose.onAllNodesWithText("No")[contactlessIndex].performScrollTo()

        assertSingleUnclippedLine(contactlessLabel, "Contactless")
        val unknownLayout = textLayout(contactlessUnknown)
        assertTrue(
            "On OpenStreetMap: only_cards should wrap cleanly across at most 2 lines (was ${unknownLayout.lineCount})",
            unknownLayout.lineCount <= 2 && !unknownLayout.didOverflowHeight,
        )
        assertSingleUnclippedLine(compose.onAllNodesWithText("Yes", useUnmergedTree = true)[contactlessIndex], "Yes")
        assertSingleUnclippedLine(compose.onAllNodesWithText("No", useUnmergedTree = true)[contactlessIndex], "No")

        val labelBounds = contactlessLabel.getUnclippedBoundsInRoot()
        val unknownBounds = contactlessUnknown.getUnclippedBoundsInRoot()
        val yesBounds = contactlessYes.getUnclippedBoundsInRoot()
        val noBounds = contactlessNo.getUnclippedBoundsInRoot()

        assertTrue(
            "Contactless Yes ($yesBounds) should stack below OpenStreetMap note ($unknownBounds)",
            yesBounds.top >= unknownBounds.bottom,
        )
        assertTrue(
            "Yes ($yesBounds) and No ($noBounds) should stay on the same row and keep non-overlapping order",
            yesBounds.top == noBounds.top && noBounds.left >= yesBounds.right,
        )
        assertTrue(
            "Contactless ($labelBounds) should extend across width past Yes start (${yesBounds.left})",
            unknownBounds.right > yesBounds.left,
        )

        val onchainLabel = compose.onNodeWithText(OsmPaymentKind.Onchain.label).performScrollTo()
        val onchainYes = compose.onAllNodesWithText("Yes")[onchainIndex].performScrollTo()
        assertSingleUnclippedLine(onchainLabel, OsmPaymentKind.Onchain.label)
        assertTrue(
            "Bitcoin on-chain Yes (${onchainYes.getUnclippedBoundsInRoot()}) should stack below Bitcoin on-chain (${onchainLabel.getUnclippedBoundsInRoot()})",
            onchainYes.getUnclippedBoundsInRoot().top >= onchainLabel.getUnclippedBoundsInRoot().bottom,
        )

        contactlessYes.performClick()
        compose.waitForIdle()
        assertEquals(true, latestForm.payments[OsmPaymentKind.Contactless])
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun paymentRowsStaySideBySideAtNormalFont() {
        val target = OsmEditTarget(OsmId(OsmType.Node, 270803095), "Conditorei Schober", pin)
        val baseTags =
            mapOf(
                "name" to "Conditorei Schober",
                "shop" to "bakery",
                "payment:cash" to "coins_only",
            )
        compose.setContent {
            PubkyMapsTheme {
                OsmEditPage(
                    target = target,
                    form = OsmPlaceFormState.fromOsmTags(baseTags),
                    onFormChange = {},
                    baseTags = baseTags,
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
        compose.waitForIdle()

        val cashBounds = compose.onNodeWithText("Cash").performScrollTo().getUnclippedBoundsInRoot()
        val unknownBounds = compose.onNodeWithText("On OpenStreetMap: coins_only").performScrollTo().getUnclippedBoundsInRoot()
        val cashIndex = 3 + OsmPaymentKind.Cash.ordinal
        val cashYesBounds = compose.onAllNodesWithText("Yes")[cashIndex].performScrollTo().getUnclippedBoundsInRoot()
        val cashNoBounds = compose.onAllNodesWithText("No")[cashIndex].performScrollTo().getUnclippedBoundsInRoot()
        assertTrue(
            "Cash Yes ($cashYesBounds) should sit beside Cash ($cashBounds / $unknownBounds) at 1x font",
            cashYesBounds.left >= unknownBounds.right && cashYesBounds.top < unknownBounds.bottom,
        )
        assertTrue("No ($cashNoBounds) should sit beside Yes ($cashYesBounds)", cashNoBounds.left >= cashYesBounds.right)

        val contactlessIndex = 3 + OsmPaymentKind.Contactless.ordinal
        val contactlessBounds = compose.onNodeWithText("Contactless").performScrollTo().getUnclippedBoundsInRoot()
        val contactlessYesBounds = compose.onAllNodesWithText("Yes")[contactlessIndex].performScrollTo().getUnclippedBoundsInRoot()
        assertTrue(
            "Contactless Yes ($contactlessYesBounds) should sit beside Contactless ($contactlessBounds) at 1x font",
            contactlessYesBounds.left >= contactlessBounds.right &&
                contactlessYesBounds.top < contactlessBounds.bottom &&
                contactlessYesBounds.bottom > contactlessBounds.top,
        )
    }

    @Test
    @Config(qualifiers = "w170dp-h780dp-notnight-mdpi")
    fun paymentChipsWrapCleanlyWhenScreenIsUltraNarrowAtLargeFont() {
        val target = OsmEditTarget(OsmId(OsmType.Node, 270803095), "Conditorei Schober", pin)
        val baseTags = mapOf("name" to "Conditorei Schober", "shop" to "bakery")
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    OsmEditPage(
                        target = target,
                        form = OsmPlaceFormState.fromOsmTags(baseTags),
                        onFormChange = {},
                        baseTags = baseTags,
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

        val cashIndex = 3 + OsmPaymentKind.Cash.ordinal
        val cashLabel = compose.onNodeWithText("Cash")
        val yesNode = compose.onAllNodesWithText("Yes")[cashIndex]
        val noNode = compose.onAllNodesWithText("No")[cashIndex].performScrollTo()
        compose.waitForIdle()
        val cashLabelBounds = cashLabel.getUnclippedBoundsInRoot()
        assertFalse("Cash should not overflow", textLayout(cashLabel).didOverflowHeight)
        assertSingleUnclippedLine(compose.onAllNodesWithText("Yes", useUnmergedTree = true)[cashIndex], "Yes")
        assertSingleUnclippedLine(compose.onAllNodesWithText("No", useUnmergedTree = true)[cashIndex], "No")
        val yesBounds = yesNode.getUnclippedBoundsInRoot()
        val noBounds = noNode.getUnclippedBoundsInRoot()
        assertTrue(
            "On 170 dp at 200 % font, Yes ($yesBounds) should stack below Cash ($cashLabelBounds)",
            yesBounds.top >= cashLabelBounds.bottom,
        )
        assertTrue(
            "On 170 dp at 200 % font, No ($noBounds) should wrap below Yes ($yesBounds) rather than clipping",
            noBounds.top >= yesBounds.bottom,
        )
        val onchainLabel = compose.onNodeWithText(OsmPaymentKind.Onchain.label).performScrollTo()
        assertFalse("Bitcoin on-chain should not overflow", textLayout(onchainLabel).didOverflowHeight)
    }

    @Test
    fun nearbyPlaceWithoutOsmIdShowsFullWidthDetailsWithoutButton() {
        val nearby =
            OsmNearbyPlace(
                osm = OsmId(OsmType.Node, 0L),
                name = "Bäckerei Konditorei Zum Goldenen Stern",
                categoryLabel = "Bakery",
                primaryKey = "shop",
                primaryValue = "bakery",
                point = pin,
                distanceMeters = 18.0,
                tags = mapOf("shop" to "bakery"),
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    OsmAddPlacePage(
                        point = pin,
                        form = OsmAddPlaceFormState(),
                        onFormChange = {},
                        categoryQuery = "",
                        onCategoryQueryChange = {},
                        categories = osmPlaceCategories(),
                        nearbyPlaces = listOf(nearby),
                        fetchingNearby = false,
                        nearbyError = null,
                        reviewing = false,
                        onReview = {},
                        onBackToForm = {},
                        comment = "",
                        onCommentChange = {},
                        send = null,
                        onSend = {},
                        onConfirmNearbyAndSend = {},
                        onSwitchToEdit = {},
                        onClose = {},
                        osmUser = user,
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithText("Update instead").assertCountEquals(0)
        assertFalse(
            "Title should not overflow",
            textLayout(compose.onNodeWithText("Bäckerei Konditorei Zum Goldenen Stern").performScrollTo()).didOverflowHeight,
        )
    }

    @Test
    fun nearbyAndPaymentStackedActionsAlignToStartInRtlAtLargeFont() {
        val nearby =
            OsmNearbyPlace(
                osm = OsmId(OsmType.Node, 555),
                name = "Bäckerei Konditorei Zum Goldenen Stern",
                categoryLabel = "Bakery",
                primaryKey = "shop",
                primaryValue = "bakery",
                point = pin,
                distanceMeters = 18.0,
                tags = mapOf("shop" to "bakery", "name" to "Bäckerei Konditorei Zum Goldenen Stern"),
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                PubkyMapsTheme {
                    OsmAddPlacePage(
                        point = pin,
                        form = OsmAddPlaceFormState(),
                        onFormChange = {},
                        categoryQuery = "",
                        onCategoryQueryChange = {},
                        categories = osmPlaceCategories(),
                        nearbyPlaces = listOf(nearby),
                        fetchingNearby = false,
                        nearbyError = null,
                        reviewing = false,
                        onReview = {},
                        onBackToForm = {},
                        comment = "",
                        onCommentChange = {},
                        send = null,
                        onSend = {},
                        onConfirmNearbyAndSend = {},
                        onSwitchToEdit = {},
                        onClose = {},
                        osmUser = user,
                    )
                }
            }
        }
        compose.waitForIdle()

        val buttonNode = compose.onNodeWithText("Update instead").performScrollTo()
        compose.waitForIdle()
        val subtitleBounds = compose.onNodeWithText("Bakery\u00A0· 18\u00A0m away").getUnclippedBoundsInRoot()
        val buttonBounds = buttonNode.getUnclippedBoundsInRoot()
        assertTrue(
            "In RTL, stacked Update instead ($buttonBounds) should sit below and flush with the RTL end/left (${subtitleBounds.left})",
            buttonBounds.top >= subtitleBounds.bottom && buttonBounds.left <= subtitleBounds.left,
        )

        val onchainIndex = 3 + OsmPaymentKind.Onchain.ordinal
        val onchainNoNode = compose.onAllNodesWithText("No")[onchainIndex].performScrollTo()
        compose.waitForIdle()
        val onchainBounds = compose.onNodeWithText(OsmPaymentKind.Onchain.label).getUnclippedBoundsInRoot()
        val onchainYesBounds = compose.onAllNodesWithText("Yes")[onchainIndex].getUnclippedBoundsInRoot()
        val onchainNoBounds = onchainNoNode.getUnclippedBoundsInRoot()
        assertTrue(
            "In RTL, stacked Yes ($onchainYesBounds) / No ($onchainNoBounds) should align to the RTL end/left below ${OsmPaymentKind.Onchain.label} ($onchainBounds)",
            onchainYesBounds.top >= onchainBounds.bottom &&
                onchainNoBounds.right <= onchainYesBounds.left &&
                onchainNoBounds.left <= onchainBounds.left,
        )
    }

    @Test
    fun editPaymentLargeFontSmallPhoneLight() {
        val target = OsmEditTarget(OsmId(OsmType.Node, 270803095), "Conditorei Schober", pin)
        val baseTags =
            mapOf(
                "name" to "Conditorei Schober",
                "shop" to "bakery",
                "payment:contactless" to "only_cards",
            )
        val form =
            OsmPlaceFormState.fromOsmTags(baseTags).copy(
                payments = mapOf(OsmPaymentKind.Cash to true, OsmPaymentKind.Onchain to false),
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    OsmEditPage(
                        target = target,
                        form = form,
                        onFormChange = {},
                        baseTags = baseTags,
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
        compose.onAllNodesWithText("Yes")[3 + OsmPaymentKind.Onchain.ordinal].performScrollTo()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/osm-edit-payment-large-font-small-phone-light.png")
    }

    @Test
    fun editCampsiteServicesLargeFontSmallPhoneLight() {
        val campsite = OsmEditTarget(OsmId(OsmType.Node, 808111), "Bondi Beach Camp", GeoPoint(-33.8915, 151.2767), OsmSiteKind.CampSite)
        val campTags =
            mapOf(
                "tourism" to "camp_site",
                "name" to "Bondi Beach Camp",
                "fee" to "25 AUD",
                "power_supply" to "yes",
                "water_point" to "yes",
                "toilets" to "yes",
                "shower" to "no",
            )
        val campForm = OsmPlaceFormState.fromOsmTags(campTags)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    OsmEditPage(
                        target = campsite,
                        form = campForm,
                        onFormChange = {},
                        baseTags = campTags,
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
        val waterNo = compose.onNodeWithTag(yesNoChipTag(OsmSiteService.Water.label, false)).performScrollTo()
        compose.waitForIdle()
        val waterLabel = compose.onNodeWithText(OsmSiteService.Water.label)
        val waterYes = compose.onNodeWithTag(yesNoChipTag(OsmSiteService.Water.label, true))
        val waterYesText =
            compose.onNode(
                hasText("Yes") and hasAnyAncestor(hasTestTag(yesNoChipTag(OsmSiteService.Water.label, true))),
                useUnmergedTree = true,
            )
        val waterNoText =
            compose.onNode(
                hasText("No") and hasAnyAncestor(hasTestTag(yesNoChipTag(OsmSiteService.Water.label, false))),
                useUnmergedTree = true,
            )
        val feeNoText =
            compose.onNode(
                hasText("No") and hasAnyAncestor(hasTestTag(yesNoChipTag(OsmSiteService.Fee.label, false))),
                useUnmergedTree = true,
            )
        assertSingleUnclippedLine(waterYesText, "Water Yes")
        assertSingleUnclippedLine(waterNoText, "Water No")
        assertSingleUnclippedLine(feeNoText, "Fee No")
        val labelBounds = waterLabel.getUnclippedBoundsInRoot()
        val yesBounds = waterYes.getUnclippedBoundsInRoot()
        val noBounds = waterNo.getUnclippedBoundsInRoot()
        assertTrue(
            "Stacked Yes ($yesBounds) / No ($noBounds) should sit below ${OsmSiteService.Water.label} ($labelBounds)",
            yesBounds.top >= labelBounds.bottom && yesBounds.top == noBounds.top && noBounds.left >= yesBounds.right,
        )
        compose.onRoot().captureRoboImage("screenshots/osm-edit-campsite-services-large-font-small-phone-light.png")
    }

    @Test
    @Config(qualifiers = "w280dp-h780dp-notnight-mdpi")
    fun editDetailsFieldsClearSupportingTextAndHeadingAtLargeFontSplitPhone() {
        val target = OsmEditTarget(OsmId(OsmType.Node, 270803095), "Conditorei Schober", pin)
        val form =
            OsmPlaceFormState(
                openingHours = "Mo-Fr 08:00-18:30",
                phone = "not-a-phone",
                website = "https://schober.example",
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    OsmEditPage(
                        target = target,
                        form = form,
                        onFormChange = {},
                        baseTags = emptyMap(),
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
        compose.onNodeWithText("Details").performScrollTo()
        compose.onNodeWithText("Website").performScrollTo()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/osm-edit-details-large-font-split-phone-light.png")

        val detailsBounds = compose.onNodeWithText("Details", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val hoursLabelNode = compose.onNodeWithText("Opening hours", useUnmergedTree = true)
        val hoursLabelBounds = hoursLabelNode.getUnclippedBoundsInRoot()
        val hoursHintBounds =
            compose.onNodeWithText("e.g. Mo-Fr 09:00-18:00; Sa 09:00-14:00", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val phoneLabelNode = compose.onNodeWithText("Phone", useUnmergedTree = true)
        val phoneLabelBounds = phoneLabelNode.getUnclippedBoundsInRoot()
        val phoneErrorBounds =
            compose
                .onNodeWithText("Enter a phone number with digits", useUnmergedTree = true)
                .getUnclippedBoundsInRoot()
        val websiteLabelNode = compose.onNodeWithText("Website", useUnmergedTree = true)
        val websiteLabelBounds = websiteLabelNode.getUnclippedBoundsInRoot()

        assertFalse("Opening hours should not overflow", textLayout(hoursLabelNode).didOverflowHeight)
        assertFalse("Phone should not overflow", textLayout(phoneLabelNode).didOverflowHeight)
        assertFalse("Website should not overflow", textLayout(websiteLabelNode).didOverflowHeight)

        val gapDetailsHours = hoursLabelBounds.top - detailsBounds.bottom
        val gapHoursPhone = phoneLabelBounds.top - hoursHintBounds.bottom
        val gapPhoneWebsite = websiteLabelBounds.top - phoneErrorBounds.bottom
        assertTrue("Details -> Opening hours gap ($gapDetailsHours) >= 12.dp", gapDetailsHours >= 12.dp)
        assertTrue("Opening hours hint -> Phone gap ($gapHoursPhone) >= 12.dp", gapHoursPhone >= 12.dp)
        assertTrue("Phone error -> Website gap ($gapPhoneWebsite) >= 12.dp", gapPhoneWebsite >= 12.dp)
    }

    @Test
    @Config(qualifiers = "w280dp-h780dp-notnight-mdpi")
    fun editReviewChangeSummaryClearsCardAtLargeFontSplitPhone() {
        val target = OsmEditTarget(OsmId(OsmType.Node, 270803095), "Conditorei Schober", pin)
        val form = OsmPlaceFormState(openingHours = "Mo-Fr 08:00-18:30")
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    OsmEditPage(
                        target = target,
                        form = form,
                        onFormChange = {},
                        baseTags = emptyMap(),
                        fetching = false,
                        fetchError = null,
                        reviewing = true,
                        onReview = {},
                        onBackToForm = {},
                        comment = "Update opening hours",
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
        compose.onNodeWithText("Change summary").performScrollTo()
        compose.waitForIdle()

        val cardBottom =
            compose.onNodeWithText("Mo-Fr 08:00-18:30", substring = true, useUnmergedTree = true).getUnclippedBoundsInRoot().bottom
        val summaryNode = compose.onNodeWithText("Change summary", useUnmergedTree = true)
        val summaryBounds = summaryNode.getUnclippedBoundsInRoot()
        assertFalse("Change summary should not overflow", textLayout(summaryNode).didOverflowHeight)
        val gap = summaryBounds.top - cardBottom
        assertTrue("Review card -> Change summary gap ($gap) >= 24.dp", gap >= 24.dp)
    }

    @Test
    @Config(qualifiers = "w280dp-h780dp-notnight-mdpi")
    fun addPlaceFieldsClearSectionHeadingsAtLargeFontSplitPhone() {
        val toilet = osmPlaceCategories().first { it.tag == OsmTag("amenity", "toilets") }
        val form = OsmAddPlaceFormState(category = toilet, name = "Public toilets")
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    OsmAddPlacePage(
                        point = pin,
                        form = form,
                        onFormChange = {},
                        categoryQuery = "toilet",
                        onCategoryQueryChange = {},
                        categories = osmPlaceCategories(),
                        nearbyPlaces = emptyList(),
                        fetchingNearby = false,
                        nearbyError = null,
                        reviewing = false,
                        onReview = {},
                        onBackToForm = {},
                        comment = "",
                        onCommentChange = {},
                        send = null,
                        onSend = {},
                        onConfirmNearbyAndSend = {},
                        onSwitchToEdit = {},
                        onClose = {},
                        osmUser = user,
                    )
                }
            }
        }
        compose.onNodeWithText("Name (optional)", useUnmergedTree = true).performScrollTo()
        compose.waitForIdle()

        val placeTypeHeading = compose.onNodeWithText("Place type", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val searchTypeNode = compose.onNodeWithText("Search place type", useUnmergedTree = true)
        val searchTypeLabel = searchTypeNode.getUnclippedBoundsInRoot()
        val nameHeading = compose.onNodeWithText("Name", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val nameOptionalNode = compose.onNodeWithText("Name (optional)", useUnmergedTree = true)
        val nameOptionalLabel = nameOptionalNode.getUnclippedBoundsInRoot()

        assertFalse("Search place type should not overflow", textLayout(searchTypeNode).didOverflowHeight)
        assertFalse("Name (optional) should not overflow", textLayout(nameOptionalNode).didOverflowHeight)

        val gapPlaceType = searchTypeLabel.top - placeTypeHeading.bottom
        val gapName = nameOptionalLabel.top - nameHeading.bottom
        assertTrue("Place type -> Search place type gap ($gapPlaceType) >= 12.dp", gapPlaceType >= 12.dp)
        assertTrue("Name -> Name (optional) gap ($gapName) >= 12.dp", gapName >= 12.dp)
    }

    @Test
    @Config(qualifiers = "w280dp-h780dp-notnight-mdpi")
    fun detailsFieldsClearSupportingTextInRtlAtLargeFontSplitPhone() {
        val target = OsmEditTarget(OsmId(OsmType.Node, 270803095), "Conditorei Schober", pin)
        val form =
            OsmPlaceFormState(
                openingHours = "Mo-Fr 08:00-18:30",
                phone = "not-a-phone",
                website = "https://schober.example",
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                PubkyMapsTheme {
                    OsmEditPage(
                        target = target,
                        form = form,
                        onFormChange = {},
                        baseTags = emptyMap(),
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
        compose.onNodeWithText("Website").performScrollTo()
        compose.waitForIdle()

        val detailsBounds = compose.onNodeWithText("Details", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val hoursLabelBounds = compose.onNodeWithText("Opening hours", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val hoursHintBounds =
            compose.onNodeWithText("e.g. Mo-Fr 09:00-18:00; Sa 09:00-14:00", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val phoneLabelBounds = compose.onNodeWithText("Phone", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val phoneErrorBounds =
            compose.onNodeWithText("Enter a phone number with digits", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val websiteLabelBounds = compose.onNodeWithText("Website", useUnmergedTree = true).getUnclippedBoundsInRoot()

        assertTrue("RTL Details -> Opening hours >= 12.dp", hoursLabelBounds.top - detailsBounds.bottom >= 12.dp)
        assertTrue("RTL Opening hours -> Phone >= 12.dp", phoneLabelBounds.top - hoursHintBounds.bottom >= 12.dp)
        assertTrue("RTL Phone -> Website >= 12.dp", websiteLabelBounds.top - phoneErrorBounds.bottom >= 12.dp)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun osmFormFieldsKeepNormalFontSpacingUnchanged() {
        val target = OsmEditTarget(OsmId(OsmType.Node, 270803095), "Conditorei Schober", pin)
        val form =
            OsmPlaceFormState(
                openingHours = "Mo-Fr 08:00-18:30",
                phone = "+41 44 123 45 67",
                website = "https://schober.example",
            )
        compose.setContent {
            PubkyMapsTheme {
                OsmEditPage(
                    target = target,
                    form = form,
                    onFormChange = {},
                    baseTags = emptyMap(),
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
        compose.onNodeWithText("Website").performScrollTo()
        compose.waitForIdle()

        val detailsBounds = compose.onNodeWithText("Details", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val hoursLabelBounds = compose.onNodeWithText("Opening hours", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val hoursHintBounds =
            compose.onNodeWithText("e.g. Mo-Fr 09:00-18:00; Sa 09:00-14:00", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val phoneLabelBounds = compose.onNodeWithText("Phone", useUnmergedTree = true).getUnclippedBoundsInRoot()

        assertEquals(8.dp, hoursLabelBounds.top - detailsBounds.bottom)
        assertEquals(8.dp, phoneLabelBounds.top - hoursHintBounds.bottom)
    }
}
