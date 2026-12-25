package to.pubky.maps.android

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlacePart
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSocial
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.RouteStartChoice
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop

private const val PHONE_LIGHT = "w412dp-h915dp-notnight-mdpi"
private const val PHONE_DARK = "w412dp-h915dp-night-mdpi"
private const val TABLET_LIGHT = "w1280dp-h800dp-notnight-mdpi"
private const val TABLET_DARK = "w1280dp-h800dp-night-mdpi"

/**
 * Overture Maps place pages: disclaimer, "Not here?" action, website/phone details, no OSM
 * "Report a map problem" button, Overture/Foursquare/AllThePlaces attribution, and Roborazzi shots.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OverturePlaceTest {
    @get:Rule
    val compose = createComposeRule()

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-12-24"), LocalTime(12, 0)),
            nowMillis = 1_798_113_600_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = "420 m",
        )

    private val overtureRef =
        PlaceRef(
            uri = "https://baeckerei-muster.ch",
            name = "Bäckerei Muster",
            point = GeoPoint(47.3724, 8.5442),
            osm = null,
            source = PlaceSource.Overture,
            address = "Marktgasse 5",
            category = "Bakery",
            locality = "8001 Zürich",
            overtureId = "ov-1",
        )

    private val overturePage =
        PlacePageState(
            place = overtureRef,
            social = PlaceSocial(emptyList(), emptyList(), 0, 0),
            keptDetails =
                KeptDetails(
                    mapOf("website" to "https://baeckerei-muster.ch", "phone" to "+41 44 111 22 33"),
                    fetchedAt = 1_797_379_200_000,
                ),
            loading = emptySet(),
            failed = setOf(PlacePart.Card),
        )

    @Test
    fun overturePageShowsDisclaimerCreditsAndNotHereAndNeverShowsReportProblem() {
        var hidden = false
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = {},
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                onDirections = {},
                onReportProblem = {},
                onNotHere = { hidden = true },
            )
        compose.setContent {
            PubkyMapsTheme {
                PlacePanel(overturePage, context, actions)
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("From Overture, may be out of date").assertExists()
        compose.onNodeWithText("baeckerei-muster.ch").assertExists()
        compose.onNodeWithText("+41 44 111 22 33").assertExists()
        compose.onNodeWithText("Report a map problem").assertDoesNotExist()
        compose.onNodeWithText("Overture Maps Foundation (CDLA-Permissive-2.0)").assertExists()
        compose.onNodeWithText("Foursquare OS Places (Apache-2.0; Copyright 2024 Foursquare Labs, Inc.)").assertExists()
        compose.onNodeWithText("AllThePlaces (CC0-1.0)").assertExists()
        compose.onNodeWithText("© OpenStreetMap contributors (ODbL)").assertDoesNotExist()

        val notHere = compose.onNodeWithText("Not here?")
        notHere.performScrollTo()
        notHere.assertHeightIsAtLeast(48.dp)
        notHere.performClick()
        assertTrue(hidden)
    }

    @Test
    fun overturePageWithoutPubkyUriShowsFactsDirectionsShareAndNotHereWithoutWriteActions() {
        val readOnlyPage =
            PlacePageState(
                place = overtureRef.copy(uri = "overture:ov-coloc-1", overtureId = "ov-coloc-1", hasPubkyUri = false),
                social = null,
                keptDetails =
                    KeptDetails(
                        mapOf("website" to "https://www.uni.ch/", "phone" to "+41 44 100 00 01"),
                        fetchedAt = 1_797_379_200_000,
                    ),
                loading = emptySet(),
                failed = emptySet(),
            )
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = {},
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                writes = null,
                onDirections = {},
                routeStart = RouteStartChoice(chosen = false, onToggle = {}),
                onNotHere = {},
            )
        compose.setContent {
            PubkyMapsTheme {
                PlacePanel(readOnlyPage, context, actions)
            }
        }
        compose.waitForIdle()

        compose.onNodeWithText("Directions").assertExists()
        compose.onNodeWithContentDescription("Share").assertExists()
        compose.onNodeWithContentDescription("Bookmark").assertDoesNotExist()
        compose.onNodeWithContentDescription("Bookmarked").assertDoesNotExist()
        compose.onNodeWithText("From Overture, may be out of date").assertExists()
        compose.onNodeWithText("www.uni.ch").assertExists()
        compose.onNodeWithText("+41 44 100 00 01").assertExists()
        compose.onNodeWithText("Not here?").assertExists()
        compose.onNodeWithContentDescription("Add tag").assertDoesNotExist()
        compose.onNodeWithText("Share your experience").assertDoesNotExist()
        compose.onNodeWithText("Nobody on Pubky has tagged or written about this place yet.").assertDoesNotExist()
        compose.onNodeWithText("Report a map problem").assertDoesNotExist()

        compose.onNodeWithContentDescription("More").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Start here").assertExists()
        compose.onNodeWithText("Tag").assertDoesNotExist()
        compose.onNodeWithText("Post").assertDoesNotExist()
        compose.onNodeWithText("Add to collection").assertDoesNotExist()
    }

    @Composable
    private fun Placeholder() {
        val dark = isSystemInDarkTheme()
        Box(Modifier.fillMaxSize().background(placeholderMapColor(dark)), contentAlignment = Alignment.Center) {
            Text("Map", color = if (dark) Color(0xFF8A8D93) else Color(0xFF9A968E))
        }
    }

    @OptIn(ExperimentalRoborazziApi::class)
    private fun captureOverturePlace(file: String) {
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = {},
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                onDirections = {},
                onNotHere = {},
            )
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = isSystemInDarkTheme())
                            .first()
                            .attribution + ServerDefaults.overtureAttribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenSettings = {},
                    placePage =
                        PlacePageSlot(
                            full = false,
                            sheet = { frame -> PlaceSheet(overturePage, context, actions, SheetStop.Full, {}, frame) },
                            panel = { modifier -> PlacePanel(overturePage, context, actions, modifier) },
                        ),
                ) { Placeholder() }
            }
        }
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/$file.png")
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun overturePlacePhoneLight() = captureOverturePlace("place-overture-phone-light")

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun overturePlacePhoneDark() = captureOverturePlace("place-overture-phone-dark")

    @Test
    @Config(qualifiers = TABLET_LIGHT)
    fun overturePlaceTabletLight() = captureOverturePlace("place-overture-tablet-light")

    @Test
    @Config(qualifiers = TABLET_DARK)
    fun overturePlaceTabletDark() = captureOverturePlace("place-overture-tablet-dark")
}
