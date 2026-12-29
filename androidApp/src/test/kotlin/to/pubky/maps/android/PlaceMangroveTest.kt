package to.pubky.maps.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.MangroveReview
import to.pubky.maps.place.MangroveReviewImage
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.mangroveSubjectWebUrl
import to.pubky.maps.ui.PubkyMapsTheme

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaceMangroveTest {
    @get:Rule
    val compose = createComposeRule()

    private val ref =
        PlaceRef(
            uri = "https://www.openstreetmap.org/node/1924110438",
            name = "Famiglia Tremonte",
            point = GeoPoint(47.369829, 8.5207027),
            osm = OsmId(OsmType.Node, 1924110438),
            source = PlaceSource.Map,
            address = "Schöneggstrasse 14, 8004 Zürich",
            category = "Café",
        )

    private val context =
        PlacePageContext(
            now = LocalDateTime(2026, 12, 24, 13, 0),
            nowMillis = 1_798_117_200_000L,
            timeZone = TimeZone.of("Europe/Zurich"),
            language = "en",
            distance = "790 m",
        )

    private fun sampleReview(
        n: Int,
        rating: Int? = 80,
        license: String = "CC-BY-4.0",
        affiliated: Boolean = false,
        generated: Boolean = false,
        subject: String = "geo:47.36983,8.5207?q=Famiglia%20Tremonte&u=50",
    ) = MangroveReview(
        signature = "sig-$n",
        subject = subject,
        author = if (n == 4) null else "Reviewer $n",
        rating = rating,
        opinion = "Review opinion $n",
        writtenAtMillis = context.nowMillis - n * 3_600_000L,
        license = license,
        affiliated = affiliated,
        generated = generated,
    )

    @Test
    fun mangroveReviewsSectionShowsSummaryCardsLinksAndExpandsMoreThanThree() {
        val opened = mutableListOf<String>()
        val reviews =
            listOf(
                sampleReview(1, rating = 100, affiliated = true, subject = "urn:maresi:edited"),
                sampleReview(2, rating = 80, license = "CC-BY-SA-4.0"),
                sampleReview(3, rating = 60),
                sampleReview(4, rating = null),
            )
        val page = PlacePageState(place = ref, mangroveReviews = reviews, loading = emptySet())
        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.width(360.dp).verticalScroll(rememberScrollState())) {
                    PlaceSections(
                        page,
                        context,
                        PlacePageActions(
                            onClose = {},
                            onShare = null,
                            openIn = emptyList(),
                            onOpenIn = {},
                            onOpenLink = { opened += it },
                            onLoadMorePosts = {},
                        ),
                    )
                }
            }
        }

        compose.onNodeWithText("Reviews from Mangrove").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("4.2 / 5 · 4 reviews").performScrollTo().assertIsDisplayed()
        compose
            .onNode(
                SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("4.2 out of 5, 4 reviews")),
            ).assertExists()
        compose.onNodeWithText("Reviewer 1").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Affiliated with this place").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("CC BY-SA 4.0").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("Anonymous").assertCountEquals(0)

        compose.onNodeWithText("Show all 4 reviews").performScrollTo().performClick()
        compose.onNodeWithText("Anonymous").performScrollTo().assertIsDisplayed()
        compose.onAllNodesWithText("Show all 4 reviews").assertCountEquals(0)

        compose.onNodeWithText("Read on Mangrove").performScrollTo().performClick()
        compose.onNodeWithText("Mangrove, CC BY 4.0").performScrollTo().performClick()
        compose.onNodeWithText("Mangrove, CC BY-SA 4.0").performScrollTo().performClick()
        compose.onNodeWithText("Reviews: Mangrove").performScrollTo().assertIsDisplayed()

        assertEquals(
            listOf(
                mangroveSubjectWebUrl("geo:47.36983,8.5207?q=Famiglia%20Tremonte&u=50"),
                ServerDefaults.CC_BY_4_URL,
                ServerDefaults.CC_BY_SA_4_URL,
            ),
            opened,
        )
    }

    @Test
    fun noMangroveSectionWhenReviewsAreEmpty() {
        val page = PlacePageState(place = ref, mangroveReviews = emptyList(), loading = emptySet())
        compose.setContent {
            PubkyMapsTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    PlaceSections(
                        page,
                        context,
                        PlacePageActions(
                            onClose = {},
                            onShare = null,
                            openIn = emptyList(),
                            onOpenIn = {},
                            onOpenLink = {},
                            onLoadMorePosts = {},
                        ),
                    )
                }
            }
        }
        compose.onAllNodesWithText("Reviews from Mangrove").assertCountEquals(0)
        compose.onAllNodesWithText("Read on Mangrove").assertCountEquals(0)
        compose.onAllNodesWithText("Reviews: Mangrove").assertCountEquals(0)
    }

    @Test
    fun onlyFilesMangroveReviewsAutoLoadsWhileExternalHostsWaitForTap() {
        val loadedUrls = mutableListOf<String>()
        val mangrovePhoto = "https://files.mangrove.reviews/abc123.jpg"
        val externalPhoto = "https://tracker.example/photo.jpg"
        val reviews =
            listOf(
                sampleReview(1).copy(
                    images =
                        listOf(
                            MangroveReviewImage(url = mangrovePhoto, label = "Espresso"),
                            MangroveReviewImage(url = externalPhoto, label = "Patio"),
                        ),
                ),
            )
        val page = PlacePageState(place = ref, mangroveReviews = reviews, loading = emptySet())
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(
                    LocalRemoteImage provides { url, _, _, _, _, _ -> loadedUrls += url },
                ) {
                    Column(Modifier.width(360.dp).verticalScroll(rememberScrollState())) {
                        PlaceSections(
                            page,
                            context,
                            PlacePageActions(
                                onClose = {},
                                onShare = null,
                                openIn = emptyList(),
                                onOpenIn = {},
                                onOpenLink = {},
                                onLoadMorePosts = {},
                            ),
                        )
                    }
                }
            }
        }

        compose.onNodeWithText("Load photo").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("tracker.example").assertIsDisplayed()
        assertEquals(listOf(mangrovePhoto), loadedUrls)

        compose.onNodeWithText("Load photo").performClick()
        compose.onAllNodesWithText("Load photo").assertCountEquals(0)
        assertEquals(listOf(mangrovePhoto, externalPhoto), loadedUrls)
    }
}
