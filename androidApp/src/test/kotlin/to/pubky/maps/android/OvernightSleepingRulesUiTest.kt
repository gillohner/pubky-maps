@file:OptIn(TestOnlyReset::class)

package to.pubky.maps.android

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import to.pubky.maps.config.TestOnlyReset
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSocial
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.SwissCantons
import to.pubky.maps.search.CountryLanguages
import to.pubky.maps.ui.PubkyMapsTheme

@RunWith(RobolectricTestRunner::class)
class OvernightSleepingRulesUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2027-01-02"), LocalTime(10, 0)),
            nowMillis = 1_798_884_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = "350 m",
        )

    @Before
    fun loadPolygons() {
        runBlocking {
            CountryLanguages.ensureLoaded(Dispatchers.Unconfined)
            SwissCantons.ensureLoaded(Dispatchers.Unconfined)
        }
    }

    private fun carParkPage(
        point: GeoPoint,
        facts: Map<String, String> = mapOf("amenity" to "parking"),
    ) = PlacePageState(
        place =
            PlaceRef(
                uri = "https://www.openstreetmap.org/way/501",
                name = "Test Car Park",
                point = point,
                osm = OsmId(OsmType.Way, 501),
                source = PlaceSource.Map,
                category = "Parking",
                facts = facts,
            ),
        social = PlaceSocial(emptyList(), emptyList(), 0, 0),
        loading = emptySet(),
    )

    @Test
    fun luzernCarParkShowsConflictingRuleSourceDateAndOpensTcsLink() {
        val opened = mutableListOf<String>()
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = {},
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = { opened += it },
                onLoadMorePosts = {},
            )
        compose.setContent {
            PubkyMapsTheme {
                PlaceSections(
                    page = carParkPage(GeoPoint(47.0502, 8.3093)),
                    context = context,
                    actions = actions,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            }
        }
        compose.onNodeWithText("Sleeping in a vehicle").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Canton Luzern, Switzerland").performScrollTo().assertIsDisplayed()
        compose
            .onNodeWithText("TCS (tcs.ch)", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        assertEquals(
            listOf(
                "https://www.tcs.ch/de/camping-reisen/camping-insider/ratgeber/reisevorbereitung/wild-campen-in-der-schweiz.php",
            ),
            opened,
        )
    }

    @Test
    fun nonCarParkAndFallbackCitiesBehaveCorrectly() {
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = {},
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
            )
        val nairobiPark = carParkPage(GeoPoint(-1.2921, 36.8219))
        val campsite =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/way/502",
                        name = "Alpine Camp",
                        point = GeoPoint(47.0502, 8.3093),
                        osm = OsmId(OsmType.Way, 502),
                        source = PlaceSource.Map,
                        category = "Campsite",
                        facts = mapOf("tourism" to "camp_site"),
                    ),
                social = PlaceSocial(emptyList(), emptyList(), 0, 0),
                loading = emptySet(),
            )
        var showCampsite by mutableStateOf(false)
        compose.setContent {
            PubkyMapsTheme {
                PlaceSections(
                    page = if (showCampsite) campsite else nairobiPark,
                    context = context,
                    actions = actions,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            }
        }
        compose.onNodeWithText("Sleeping in a vehicle").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Posted signs apply first.", substring = true).performScrollTo().assertIsDisplayed()

        compose.runOnIdle { showCampsite = true }
        compose.waitForIdle()
        compose.onNodeWithText("Sleeping in a vehicle").assertDoesNotExist()
    }

    @Test
    fun lazyLoadOffMainThreadRefreshesLuzernRuleWhenPolygonsWereCleared() {
        CountryLanguages.clearLoadedForTest()
        SwissCantons.clearLoadedForTest()
        val countriesVersionBefore = CountryLanguages.version.value
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = {},
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
            )
        compose.setContent {
            PubkyMapsTheme {
                PlaceSections(
                    page = carParkPage(GeoPoint(47.0502, 8.3093)),
                    context = context,
                    actions = actions,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            CountryLanguages.version.value > countriesVersionBefore && SwissCantons.isLoaded
        }
        compose.waitForIdle()
        compose.onNodeWithText("Canton Luzern, Switzerland").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun localTagRestrictionAndNonClickableSourceRenderProperly() {
        val opened = mutableListOf<String>()
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = {},
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = { opened += it },
                onLoadMorePosts = {},
            )
        val restrictedParisPark =
            carParkPage(
                point = GeoPoint(48.8566, 2.3522),
                facts = mapOf("amenity" to "parking", "overnight" to "no"),
            )
        compose.setContent {
            PubkyMapsTheme {
                PlaceSections(
                    page = restrictedParisPark,
                    context = context,
                    actions = actions,
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            }
        }
        compose.onNodeWithText("France").performScrollTo().assertIsDisplayed()
        compose
            .onNodeWithText("OpenStreetMap tags state no overnight stays here.", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        compose
            .onNodeWithText("Source: Code de l'urbanisme Art. R111-32 & local decrees", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHasNoClickAction()
        assertEquals(emptyList<String>(), opened)
    }
}
