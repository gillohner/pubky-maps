package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.RemoteImageContent
import to.pubky.maps.place.StreetPhoto
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * The place page's street-level photos: each photo one TalkBack stop that names who took it and when
 * and opens it in the app's photo viewer, the licences under them opening their text, and no section when
 * there are no photos or none of them loads.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class StreetPhotosSectionTest {
    @get:Rule
    val compose = createComposeRule()

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = null,
        )

    private val page =
        PlacePageState(
            place = PlaceRef("https://www.openstreetmap.org/node/1", "Kunsthaus", GeoPoint(47.3701, 8.5481), null, PlaceSource.Map),
            loading = emptySet(),
        )

    private val koreller =
        StreetPhoto(
            id = "88949d59-c992-4016-ac51-5b983e8f5426",
            thumbnailUrl = "https://panoramax.openstreetmap.fr/derivates/88/94/9d/59/c992-4016-ac51-5b983e8f5426/thumb.jpg",
            viewerUrl = "https://panoramax.openstreetmap.fr/#focus=pic&pic=88949d59-c992-4016-ac51-5b983e8f5426",
            author = "Koreller",
            taken = "Jul 2025",
            licence = "CC-BY-SA-4.0",
            licenceUrl = "https://creativecommons.org/licenses/by-sa/4.0/",
        )
    private val ign =
        StreetPhoto(
            id = "a1effd71-9b92-4149-b2a7-2a7042f65cfa",
            thumbnailUrl = "https://panoramax.ign.fr/derivates/a1/ef/fd/71/9b92-4149-b2a7-2a7042f65cfa/thumb.jpg",
            viewerUrl = "https://panoramax.ign.fr/#focus=pic&pic=a1effd71-9b92-4149-b2a7-2a7042f65cfa",
            author = "immergis",
            taken = "Apr 2026",
            licence = "etalab-2.0",
            licenceUrl = "https://alliance.numerique.gouv.fr/licence-ouverte-open-licence/",
        )
    private val unnamed =
        StreetPhoto("00000000-0000-4000-8000-000000000001", "https://x.test/t.jpg", "https://x.test/#p", null, null, null, null)

    private val opened = ArrayList<String>()
    private val openedPhotos = ArrayList<StreetPhoto>()

    private val drawn: RemoteImageContent = { _, _, modifier, _, _, _ -> Box(modifier) }
    private val failing: RemoteImageContent = { _, _, _, _, _, onError -> SideEffect { onError() } }

    private fun show(
        photos: List<StreetPhoto>,
        images: RemoteImageContent = drawn,
    ) {
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = { opened += it },
                onLoadMorePosts = {},
                streetPhotos = photos,
                onOpenStreetPhoto = { openedPhotos += it },
            )
        compose.setContent {
            PubkyMapsTheme {
                CompositionLocalProvider(LocalRemoteImage provides images) {
                    Column(Modifier.verticalScroll(rememberScrollState())) { PlaceSections(page, context, actions) }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun aPhotoIsOneStopNamingWhoTookItAndWhenAndOpensInTheViewer() {
        show(listOf(koreller, ign))
        val tile = compose.onNodeWithContentDescription("Street-level photo by Koreller taken Jul 2025")
        val node = tile.performScrollTo().fetchSemanticsNode()
        assertEquals(Role.Button, node.config.getOrNull(SemanticsProperties.Role))
        assertEquals("Open the photo", node.config.getOrNull(SemanticsActions.OnClick)?.label)
        // Its caption lines are part of that one stop, not stops of their own.
        compose.onAllNodesWithText("Koreller").assertCountEquals(0)
        tile.performClick()
        assertEquals(listOf(koreller), openedPhotos)
        assertEquals(emptyList<String>(), opened)
        compose.onNodeWithContentDescription("Street-level photo by immergis taken Apr 2026").assertExists()
    }

    @Test
    fun eachLicenceOfThePhotosShownIsCreditedAndOpensItsText() {
        show(listOf(koreller, ign, koreller.copy(id = "00000000-0000-4000-8000-000000000002")))
        compose.onNodeWithText("Street-level photos").assertExists()
        compose.onAllNodesWithText("Photos: Panoramax, CC BY-SA 4.0").assertCountEquals(1)
        compose.onNodeWithText("Photos: Panoramax, Etalab 2.0").performScrollTo().performClick()
        assertEquals(listOf(ign.licenceUrl), opened)
    }

    @Test
    fun aLaterPhotosLicenceLinkStillMakesTheCreditClickable() {
        val withoutLink = koreller.copy(id = "00000000-0000-4000-8000-000000000002", licenceUrl = null)
        val sameDisplayLicence = koreller.copy(id = "00000000-0000-4000-8000-000000000003", licence = "CC BY-SA 4.0")
        show(listOf(withoutLink, sameDisplayLicence))
        compose.onAllNodesWithText("Photos: Panoramax, CC BY-SA 4.0").assertCountEquals(1)
        compose.onNodeWithText("Photos: Panoramax, CC BY-SA 4.0").performScrollTo().performClick()
        assertEquals(listOf(koreller.licenceUrl), opened)
    }

    @Test
    fun aBlankLicenceFallsBackToPanoramaxCredit() {
        show(listOf(unnamed.copy(licence = "   ")))
        compose.onNodeWithText("Photos: Panoramax").assertExists()
        compose.onAllNodesWithText("Photos: Panoramax,    ").assertCountEquals(0)
    }

    @Test
    fun aPhotoWithoutAuthorDateOrLicenceStillCreditsPanoramax() {
        show(listOf(unnamed))
        compose.onNodeWithContentDescription("Street-level photo").assertExists()
        compose.onNodeWithText("Photos: Panoramax").assertExists()
    }

    @Test
    fun noPhotosNoSection() {
        show(emptyList())
        compose.onAllNodesWithText("Street-level photos").assertCountEquals(0)
    }

    @Test
    fun photosThatDoNotLoadTakeTheSectionWithThem() {
        show(listOf(koreller, ign), images = failing)
        compose.onAllNodesWithText("Street-level photos").assertCountEquals(0)
        compose.onAllNodesWithText("Photos: Panoramax, CC BY-SA 4.0").assertCountEquals(0)
    }
}

/**
 * Long photographer names under place-page street photo tiles wrap onto additional lines inside the
 * real [PlaceSections] tile row at 200 % font while keeping single-TalkBack-stop semantics and
 * pushing the licence line cleanly below.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class StreetPhotosLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun longPhotographerNameWrapsOntoExtraLineInsidePlaceSectionsTileAtLargeFont() {
        val longAuthor = "Marie-Claire Dupont"
        val shortAuthor = "Koreller"
        val longPhoto =
            StreetPhoto(
                id = "00000000-0000-4000-8000-000000000099",
                thumbnailUrl = "https://panoramax.openstreetmap.fr/derivates/00/99/thumb.jpg",
                viewerUrl = "https://panoramax.openstreetmap.fr/#focus=pic&pic=99",
                author = longAuthor,
                taken = "Apr 2024",
                licence = "CC-BY-SA-4.0",
                licenceUrl = "https://creativecommons.org/licenses/by-sa/4.0/",
            )
        val shortPhoto =
            longPhoto.copy(
                id = "00000000-0000-4000-8000-000000000100",
                author = shortAuthor,
                taken = "Jul 2025",
            )
        val page =
            PlacePageState(
                place = PlaceRef("https://www.openstreetmap.org/node/1", "Kunsthaus", GeoPoint(47.3701, 8.5481), null, PlaceSource.Map),
                loading = emptySet(),
            )
        val context =
            PlacePageContext(
                now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
                nowMillis = 1_795_608_000_000,
                timeZone = TimeZone.UTC,
                language = "en",
                distance = null,
            )
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                streetPhotos = listOf(longPhoto, shortPhoto),
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f),
                LocalRemoteImage provides { _, _, modifier, _, _, _ -> Box(modifier) },
            ) {
                PubkyMapsTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        PlaceSections(page, context, actions)
                    }
                }
            }
        }
        compose.waitForIdle()
        // Single-TalkBack-stop semantics stays intact: child captions are not separate stops.
        compose.onAllNodesWithText(longAuthor).assertCountEquals(0)
        val longTileBounds =
            compose
                .onNodeWithContentDescription("Street-level photo by $longAuthor taken Apr 2024")
                .performScrollTo()
                .getUnclippedBoundsInRoot()
        val shortTileBounds =
            compose
                .onNodeWithContentDescription("Street-level photo by $shortAuthor taken Jul 2025")
                .getUnclippedBoundsInRoot()
        val longHeight = longTileBounds.bottom - longTileBounds.top
        val shortHeight = shortTileBounds.bottom - shortTileBounds.top
        assertTrue(
            "Long author tile ($longHeight) should grow taller than single-line tile ($shortHeight) when wrapping",
            longHeight > shortHeight,
        )
        val licenceBounds =
            compose
                .onNodeWithText("Photos: Panoramax, CC BY-SA 4.0")
                .performScrollTo()
                .getUnclippedBoundsInRoot()
        assertTrue(
            "Licence line ($licenceBounds) should sit below wrapped tile ($longTileBounds)",
            licenceBounds.top >= longTileBounds.bottom,
        )
    }

    @Test
    fun veryLongPhotographerNameCapsAtFourLinesWithoutGrowingTileAtLargeFont() = assertVeryLongAuthorCappedAtFourLines(fontScale = 2f)

    @Test
    fun veryLongPhotographerNameCapsAtFourLinesAtNormalFont() = assertVeryLongAuthorCappedAtFourLines(fontScale = 1f)

    private fun assertVeryLongAuthorCappedAtFourLines(fontScale: Float) {
        val veryLongAuthor =
            "Association de cartographie libre du Grand Est (France) — Section Nord-Est et Alsace-Moselle"
        val fourLineAuthor = "One\nTwo\nThree\nFour"
        val shortAuthor = "Koreller"
        val basePhoto =
            StreetPhoto(
                id = "00000000-0000-4000-8000-000000000101",
                thumbnailUrl = "https://panoramax.openstreetmap.fr/derivates/01/01/thumb.jpg",
                viewerUrl = "https://panoramax.openstreetmap.fr/#focus=pic&pic=101",
                author = veryLongAuthor,
                taken = "Apr 2024",
                licence = "CC-BY-SA-4.0",
                licenceUrl = "https://creativecommons.org/licenses/by-sa/4.0/",
            )
        val fourLinePhoto = basePhoto.copy(id = "00000000-0000-4000-8000-000000000102", author = fourLineAuthor)
        val shortPhoto = basePhoto.copy(id = "00000000-0000-4000-8000-000000000103", author = shortAuthor)
        val page =
            PlacePageState(
                place = PlaceRef("https://www.openstreetmap.org/node/1", "Kunsthaus", GeoPoint(47.3701, 8.5481), null, PlaceSource.Map),
                loading = emptySet(),
            )
        val context =
            PlacePageContext(
                now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
                nowMillis = 1_795_608_000_000,
                timeZone = TimeZone.UTC,
                language = "en",
                distance = null,
            )
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                streetPhotos = listOf(basePhoto, fourLinePhoto, shortPhoto),
            )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale),
                LocalRemoteImage provides { _, _, modifier, _, _, _ -> Box(modifier) },
            ) {
                PubkyMapsTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        PlaceSections(page, context, actions)
                    }
                }
            }
        }
        compose.waitForIdle()
        // TalkBack keeps the complete photographer name even when visually capped.
        compose.onAllNodesWithText(veryLongAuthor).assertCountEquals(0)
        val veryLongBounds =
            compose
                .onNodeWithContentDescription("Street-level photo by $veryLongAuthor taken Apr 2024")
                .performScrollTo()
                .getUnclippedBoundsInRoot()
        val fourLineBounds =
            compose
                .onNodeWithContentDescription("Street-level photo by $fourLineAuthor taken Apr 2024")
                .performScrollTo()
                .getUnclippedBoundsInRoot()
        val shortBounds =
            compose
                .onNodeWithContentDescription("Street-level photo by $shortAuthor taken Apr 2024")
                .performScrollTo()
                .getUnclippedBoundsInRoot()
        val veryLongHeight = veryLongBounds.bottom - veryLongBounds.top
        val fourLineHeight = fourLineBounds.bottom - fourLineBounds.top
        val shortHeight = shortBounds.bottom - shortBounds.top
        assertTrue("Four-line tile ($fourLineHeight) should be taller than single-line tile ($shortHeight)", fourLineHeight > shortHeight)
        assertEquals(
            "Very long author tile ($veryLongHeight) should be capped at 4 lines ($fourLineHeight) at fontScale=$fontScale",
            fourLineHeight,
            veryLongHeight,
        )
        val licenceBounds =
            compose
                .onNodeWithText("Photos: Panoramax, CC BY-SA 4.0")
                .performScrollTo()
                .getUnclippedBoundsInRoot()
        assertTrue(
            "Licence line ($licenceBounds) should sit below capped tile ($veryLongBounds)",
            licenceBounds.top >= veryLongBounds.bottom,
        )
    }
}
