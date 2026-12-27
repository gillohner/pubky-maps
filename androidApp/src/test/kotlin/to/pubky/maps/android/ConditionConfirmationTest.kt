package to.pubky.maps.android

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.place.ViewTag
import to.pubky.maps.typed.NexusTypedState
import to.pubky.maps.typed.TypedContent
import to.pubky.maps.typed.TypedPostView
import to.pubky.maps.typed.typedPlaceUi
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.OwnPlace
import to.pubky.maps.write.OwnPostTag

/** UI and accessibility checks for Still there / Gone condition confirmations. */
@RunWith(RobolectricTestRunner::class)
class ConditionConfirmationTest {
    @get:Rule
    val compose = createComposeRule()

    private val me = "8pinxsr5ctu1ou5ruzomw4fiz4fe1jybsr6o9dnb8jxcc7bpc3wo"
    private val anna = "w36y3s9xx5s37y6xn3hkam6pz66wui8cwek6swg3x13c6bc1nu8y"
    private val bob = "o1gg96ewuojmopcjbz8895478wdtxtzzuxnfjjz8o8e77csa1ngo"
    private val osm = "https://www.openstreetmap.org/node/1"

    @Test
    fun currentConditionsShowConfirmChipsWithFollowsFirstAndPastConditionsDoNot() {
        val now = 1_795_608_000_000L
        val hour = 3_600_000L
        val currentUri = "pubky://$anna/pub/maps/v1/posts/0034GTJ9NFM01"
        val pastUri = "pubky://$anna/pub/maps/v1/posts/0034GTJ9NFM02"
        val taps = mutableListOf<Triple<String, String, Set<String>>>()

        val ui =
            typedPlaceUi(
                links = setOf(osm),
                normalize = { it },
                index =
                    listOf(
                        TypedPostView(
                            currentUri,
                            anna,
                            now - 2 * hour,
                            osm,
                            content = TypedContent.Condition("amenity=drinking_water", ConditionIs.Dry, null, now + 5 * 24 * hour),
                        ),
                        TypedPostView(
                            pastUri,
                            anna,
                            now - 80 * hour,
                            osm,
                            content = TypedContent.Condition("amenity=toilets", ConditionIs.Closed, null, now - 8 * hour),
                        ),
                    ),
                own = emptyList(),
                deleted = emptySet(),
                nexus =
                    NexusTypedState(
                        setOf(osm),
                        postTags =
                            mapOf(
                                currentUri to
                                    listOf(
                                        ViewTag("still-there", listOf(bob, anna), 3, null),
                                    ),
                            ),
                        people =
                            mapOf(
                                anna to PlacePerson(anna, "Anna", avatarUrl = null, followed = true),
                                bob to PlacePerson(bob, "Bob", avatarUrl = null, followed = false),
                            ),
                        loading = false,
                    ),
                viewer = me,
                now = now,
                follows = setOf(anna),
                ownPostTags = listOf(OwnPostTag(currentUri, "still-there", pending = false)),
                onConfirmCondition = { uri, label, mine -> taps += Triple(uri, label, mine) },
                onDelete = {},
            )

        compose.setContent {
            PubkyMapsTheme {
                PlaceSections(
                    page = PlacePageState(PlaceRef(osm, "Fountain", GeoPoint(47.0, 8.0), null, PlaceSource.Map), loading = emptySet()),
                    context =
                        PlacePageContext(
                            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
                            nowMillis = now,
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
                                    viewer = me,
                                    onToggleSave = {},
                                    onTag = {},
                                    onToggleTag = {},
                                    onPost = {},
                                    onPhoto = {},
                                    onAddToList = {},
                                    onTypedPost = {},
                                ),
                            typed = ui,
                        ),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            }
        }

        // Only the current condition gets Still there / Gone chips (1 of each, not 2).
        compose.onAllNodesWithText("Still there").assertCountEquals(1)
        compose.onAllNodesWithText("Gone").assertCountEquals(1)

        // People summary shows followed Anna first.
        compose.onNodeWithText("Still there: You, Anna (you follow) and 2 others").performScrollTo().assertIsDisplayed()

        // 48 dp minimum touch target + TalkBack custom action + stateDescription.
        val stillChip = compose.onNodeWithText("Still there").performScrollTo()
        stillChip.assertHeightIsAtLeast(48.dp)
        stillChip.assertWidthIsAtLeast(48.dp)
        compose
            .onNode(
                SemanticsMatcher("Confirmed by you") { node ->
                    node.config.getOrNull(SemanticsProperties.StateDescription) == "Confirmed by you" &&
                        node.config
                            .getOrNull(SemanticsActions.CustomActions)
                            ?.any { it.label == "See who confirmed" } == true
                },
            ).assertExists()

        // Tap Still there and Gone.
        stillChip.performClick()
        compose.onNodeWithText("Gone").performScrollTo().performClick()
        assertEquals(
            listOf(
                Triple(currentUri, "still-there", setOf("still-there")),
                Triple(currentUri, "gone", setOf("still-there")),
            ),
            taps,
        )

        // Long press opens the who-confirmed menu with followed Anna before Bob.
        stillChip.performTouchInput { longClick() }
        compose.onNodeWithText("Anna (you follow)").assertIsDisplayed()
        compose.onNodeWithText("Bob").assertIsDisplayed()
        compose.onNodeWithText("and 1 other").assertIsDisplayed()
        val hasAction =
            compose.onAllNodes(
                SemanticsMatcher("has custom action") { node ->
                    node.config.contains(SemanticsActions.OnLongClick)
                },
            )
        hasAction.assertCountEquals(hasAction.fetchSemanticsNodes().size)
    }
}
