package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.map.droppedPin
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePhoto
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSocial
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.place.RemoteImageContent
import to.pubky.maps.place.SwissCantons
import to.pubky.maps.search.CountryLanguages
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.write.ComposerMode
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.PlaceComposerDraft
import to.pubky.maps.write.PlaceComposerSheet
import to.pubky.maps.write.SleptLegalSigns
import to.pubky.maps.write.SleptLevel
import to.pubky.maps.write.SleptNightChoice
import to.pubky.maps.write.SleptQuiet
import to.pubky.maps.write.SleptSpot
import to.pubky.maps.write.SleptSurroundings
import to.pubky.maps.write.formatSleptHerePost
import to.pubky.maps.write.roundedSpot

/**
 * Screenshots for `"Slept here"` on a site or car park: the Slept here composer sheet and the
 * car park place page with followed-first stay posts, and a stay on a dropped pin with its spot
 * rounded to about 100 m (phone & tablet, light & dark, large font).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class SleptHereScreenshotTest {
    @Before
    fun loadRegionPolygons() {
        runBlocking {
            CountryLanguages.ensureLoaded(Dispatchers.Unconfined)
            SwissCantons.ensureLoaded(Dispatchers.Unconfined)
        }
    }

    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        Tablet(1280, 800),
    }

    private fun capture(
        name: String,
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        val theme = if (dark) "dark" else "light"
        val variant = if (largeFont) "-large-font" else ""
        captureRoboImage(
            filePath = "screenshots/$name$variant-${device.name.lowercase()}-$theme.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = device.widthDp, heightDp = device.heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) {
            ScreenshotTheme {
                CompositionLocalProvider(LocalRemoteImage provides StandInImage) { content() }
            }
        }
    }

    private val today = LocalDate.parse("2026-12-31")
    private val context =
        PlacePageContext(
            now = LocalDateTime(today, LocalTime(10, 0)),
            nowMillis = 1_798_711_200_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = "420 m",
        )

    private val me = "8pinxsr5ctu1ou5ruzomw4fiz4fe1jybsr6o9dnb8jxcc7bpc3wo"
    private val anna = "w36y3s9xx5s37y6xn3hkam6pz66wui8cwek6swg3x13c6bc1nu8y"
    private val ben = "p5onm3q78y8btyjt9ntjcpcj1fq395q8gjuf94k35dz15yxiuy7y"

    private val carParkRef =
        PlaceRef(
            uri = "https://www.openstreetmap.org/way/12345",
            name = "Lakefront Car Park",
            point = GeoPoint(47.05, 8.31),
            osm = OsmId(OsmType.Way, 12345),
            source = PlaceSource.Map,
            address = "Seestrasse 12, 6004 Luzern",
            category = "Parking",
            facts = mapOf("amenity" to "parking", "motorhome" to "yes", "fee" to "no"),
        )

    private val carParkPage =
        PlacePageState(
            place = carParkRef,
            card =
                PlaceCardInfo(
                    id = "park1",
                    uri = carParkRef.uri,
                    name = "Lakefront Car Park",
                    type = "Parking",
                    category = "amenity/parking",
                    address = "Seestrasse 12, 6004 Luzern",
                    lat = 47.05,
                    lon = 8.31,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = emptyList(),
                    collections = 0,
                    facts = mapOf("amenity" to "parking", "motorhome" to "yes", "fee" to "no"),
                ),
            social = PlaceSocial(emptyList(), emptyList(), 2, 1),
            people =
                mapOf(
                    me to PlacePerson(me, "Gil", null, followed = false),
                    anna to PlacePerson(anna, "Anna", null, followed = true),
                    ben to PlacePerson(ben, "Ben", null, followed = false),
                ),
            posts =
                listOf(
                    PlacePost(
                        uri = "pubky://$ben/pub/social/v1/posts/B",
                        author = ben,
                        kind = "note",
                        content =
                            formatSleptHerePost(
                                nightDate = LocalDate.parse("2026-12-30"),
                                rating = 6,
                                quiet = SleptQuiet.Noisy,
                                legalSigns = SleptLegalSigns.NoOvernight,
                                note = "Road noise in the morning.",
                            ),
                        indexedAt = 1_798_700_000_000,
                        images = emptyList(),
                    ),
                    PlacePost(
                        uri = "pubky://$anna/pub/social/v1/posts/A",
                        author = anna,
                        kind = "image",
                        content =
                            formatSleptHerePost(
                                nightDate = LocalDate.parse("2026-12-28"),
                                rating = 9,
                                quiet = SleptQuiet.Quiet,
                                level = SleptLevel.Level,
                                legalSigns = SleptLegalSigns.Allowed,
                                note = "Quiet gravel bays overlooking the lake.",
                            ),
                        indexedAt = 1_798_530_000_000,
                        images = listOf(PlacePhoto(anna, "https://example.invalid/lake.jpg", "https://example.invalid/lake-feed.jpg")),
                    ),
                ),
            viewer = me,
            loading = emptySet(),
        )

    private val actions =
        PlacePageActions(
            onClose = {},
            onShare = {},
            openIn = emptyList(),
            onOpenIn = {},
            onOpenLink = {},
            onLoadMorePosts = {},
            writes =
                PlaceWriteActions(
                    own = OwnData().forPlace(emptySet()),
                    viewer = me,
                    onToggleSave = {},
                    onTag = {},
                    onToggleTag = {},
                    onPost = {},
                    onPhoto = {},
                    onAddToList = {},
                    onSleptHere = {},
                ),
            onDirections = {},
        )

    @Composable
    private fun CarParkScreen() {
        val slot =
            PlacePageSlot(
                full = true,
                sheet = { frame ->
                    PlaceSheet(carParkPage, context, actions, SheetStop.Full, {}, frame)
                },
                panel = { modifier ->
                    PlacePanel(carParkPage, context, actions, modifier)
                },
                composerOpen = false,
            )
        PlaceholderMap(placePage = slot)
    }

    /** Someone's stay spot in the Blue Mountains, opened from the map's Pubky places: its stays and Slept here to add one. */
    private val spotPage =
        PlacePageState(
            place =
                PlaceRef(
                    uri = "geo:-33.711,150.312",
                    name = "-33.711, 150.312",
                    point = GeoPoint(-33.711, 150.312),
                    osm = null,
                    source = PlaceSource.Pinakes,
                ),
            social = PlaceSocial(emptyList(), emptyList(), 1, 0),
            people = carParkPage.people,
            posts =
                listOf(
                    PlacePost(
                        uri = "pubky://$ben/pub/social/v1/posts/C",
                        author = ben,
                        kind = "note",
                        content =
                            formatSleptHerePost(
                                nightDate = LocalDate.parse("2026-12-29"),
                                rating = 8,
                                quiet = SleptQuiet.Quiet,
                                level = SleptLevel.Level,
                                surroundings = SleptSurroundings.InNature,
                                legalSigns = SleptLegalSigns.NoneSeen,
                                note = "Gravel lay-by off the road, room for two vans.",
                            ),
                        indexedAt = 1_798_600_000_000,
                        images = emptyList(),
                    ),
                ),
            viewer = me,
            loading = emptySet(),
        )

    @Composable
    private fun SpotScreen() {
        val slot =
            PlacePageSlot(
                full = true,
                sheet = { frame ->
                    PlaceSheet(spotPage, context, actions, SheetStop.Full, {}, frame)
                },
                panel = { modifier ->
                    PlacePanel(spotPage, context, actions, modifier)
                },
                composerOpen = false,
            )
        PlaceholderMap(placePage = slot)
    }

    @Composable
    private fun SleptHereComposerScreen() {
        val draft =
            PlaceComposerDraft(
                text = "Quiet gravel bays overlooking the lake.",
                rating = 9,
                mode = ComposerMode.SleptHere,
                nightChoice = SleptNightChoice.LastNight,
                quiet = SleptQuiet.Quiet,
                level = SleptLevel.Level,
                surroundings = SleptSurroundings.InNature,
                legalSigns = SleptLegalSigns.Allowed,
            )
        val slot =
            PlacePageSlot(
                full = false,
                sheet = { frame ->
                    PlaceSheet(carParkPage, context, actions, SheetStop.Half, {}, frame)
                },
                panel = { modifier ->
                    PlacePanel(carParkPage, context, actions, modifier)
                },
                composerOpen = true,
                composer = { snackbars ->
                    PlaceComposerSheet(
                        visible = true,
                        placeName = carParkRef.name,
                        draft = draft,
                        onTextChange = {},
                        onRatingChange = {},
                        onChoosePhotos = {},
                        onTakePhoto = {},
                        onRemovePhoto = {},
                        onAltChange = { _, _ -> },
                        onPost = {},
                        onClose = {},
                        publicExplained = true,
                        snackbars = snackbars,
                        today = today,
                    )
                },
            )
        PlaceholderMap(placePage = slot)
    }

    /** A spot no map has, here a dropped pin outside Sydney: the stay sheet offers to round its point. */
    @Composable
    private fun PinStayComposerScreen() {
        val pinPage = PlacePageState(place = droppedPin(-33.71052, 150.31183), viewer = me, loading = emptySet())
        val draft =
            PlaceComposerDraft(
                mode = ComposerMode.SleptHere,
                nightChoice = SleptNightChoice.Tonight,
                quiet = SleptQuiet.Quiet,
                legalSigns = SleptLegalSigns.NoneSeen,
                spot = SleptSpot.Rounded,
            )
        val slot =
            PlacePageSlot(
                full = false,
                sheet = { frame ->
                    PlaceSheet(pinPage, context, actions, SheetStop.Half, {}, frame)
                },
                panel = { modifier ->
                    PlacePanel(pinPage, context, actions, modifier)
                },
                composerOpen = true,
                composer = { snackbars ->
                    PlaceComposerSheet(
                        visible = true,
                        placeName = pinPage.place.title,
                        draft = draft,
                        onTextChange = {},
                        onRatingChange = {},
                        onChoosePhotos = {},
                        onTakePhoto = {},
                        onRemovePhoto = {},
                        onAltChange = { _, _ -> },
                        onPost = {},
                        onClose = {},
                        publicExplained = true,
                        snackbars = snackbars,
                        today = today,
                        onSpotChange = {},
                        roundedPoint = pinPage.place.point?.let(::roundedSpot),
                    )
                },
            )
        PlaceholderMap(placePage = slot)
    }

    @Test
    fun pinStayComposerPhoneLight() = capture("slept-here-pin-composer", Device.Phone, dark = false) { PinStayComposerScreen() }

    @Test
    fun pinStayComposerPhoneDark() = capture("slept-here-pin-composer", Device.Phone, dark = true) { PinStayComposerScreen() }

    @Test
    fun pinStayComposerTabletLight() = capture("slept-here-pin-composer", Device.Tablet, dark = false) { PinStayComposerScreen() }

    @Test
    fun pinStayComposerTabletDark() = capture("slept-here-pin-composer", Device.Tablet, dark = true) { PinStayComposerScreen() }

    @Test
    fun pinStayComposerLargeFontPhoneLight() =
        capture("slept-here-pin-composer", Device.Phone, dark = false, largeFont = true) { PinStayComposerScreen() }

    @Test
    fun spotSleptHerePhoneLight() = capture("slept-here-pubky-spot", Device.Phone, dark = false) { SpotScreen() }

    @Test
    fun spotSleptHerePhoneDark() = capture("slept-here-pubky-spot", Device.Phone, dark = true) { SpotScreen() }

    @Test
    fun spotSleptHereTabletLight() = capture("slept-here-pubky-spot", Device.Tablet, dark = false) { SpotScreen() }

    @Test
    fun spotSleptHereTabletDark() = capture("slept-here-pubky-spot", Device.Tablet, dark = true) { SpotScreen() }

    @Test
    fun placeSleptHerePhoneLight() = capture("place-slept-here", Device.Phone, dark = false) { CarParkScreen() }

    @Test
    fun placeSleptHerePhoneDark() = capture("place-slept-here", Device.Phone, dark = true) { CarParkScreen() }

    @Test
    fun placeSleptHereTabletLight() = capture("place-slept-here", Device.Tablet, dark = false) { CarParkScreen() }

    @Test
    fun placeSleptHereTabletDark() = capture("place-slept-here", Device.Tablet, dark = true) { CarParkScreen() }

    @Test
    fun placeSleptHereLargeFontPhoneLight() = capture("place-slept-here", Device.Phone, dark = false, largeFont = true) { CarParkScreen() }

    @Test
    fun sleptHereComposerPhoneLight() = capture("slept-here-composer", Device.Phone, dark = false) { SleptHereComposerScreen() }

    @Test
    fun sleptHereComposerPhoneDark() = capture("slept-here-composer", Device.Phone, dark = true) { SleptHereComposerScreen() }

    @Test
    fun sleptHereComposerTabletLight() = capture("slept-here-composer", Device.Tablet, dark = false) { SleptHereComposerScreen() }

    @Test
    fun sleptHereComposerTabletDark() = capture("slept-here-composer", Device.Tablet, dark = true) { SleptHereComposerScreen() }

    @Test
    fun sleptHereComposerLargeFontPhoneLight() =
        capture("slept-here-composer", Device.Phone, dark = false, largeFont = true) { SleptHereComposerScreen() }

    private companion object {
        val StandInImage: RemoteImageContent = { _, _, modifier, _, _, _ ->
            Box(modifier.background(Color(0xFFBDBDBD)))
        }
    }
}
