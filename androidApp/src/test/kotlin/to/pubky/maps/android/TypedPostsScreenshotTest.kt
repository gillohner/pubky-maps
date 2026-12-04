package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.AppSettings
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.settings.ExperimentalScreen
import to.pubky.maps.settings.SignInAgainDialog
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.write.ConditionAbout
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.EntranceIs
import to.pubky.maps.write.FoundChoice
import to.pubky.maps.write.FoundChoices
import to.pubky.maps.write.OwnPlace
import to.pubky.maps.write.OwnTypedPost
import to.pubky.maps.write.TypedForm
import to.pubky.maps.write.TypedKind
import to.pubky.maps.write.TypedPostPage

/**
 * Screenshots of typed posts (experimental): Settings > Experimental, the typed post page for each
 * kind, and a place page's Typed posts section. Phone 412x915 dp and tablet 1280x800 dp, light and dark.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class TypedPostsScreenshotTest {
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
            ScreenshotTheme { content() }
        }
    }

    private val osm = "https://www.openstreetmap.org/node/270803095"

    // A park (a way): the place itself is offered for a find; a node, such as the café, is a point.
    private val mapped = FoundChoices.of("https://www.openstreetmap.org/way/26286213", GeoPoint(47.3722, 8.5446))
    private val pin = FoundChoices.of("geo:47.37689,8.54169", null)

    @Composable
    private fun Experimental(
        on: Boolean,
        grant: TypedPostsGrant = TypedPostsGrant.Unknown,
        dialog: SignInAgainDialog? = null,
    ) = ExperimentalScreen(
        settings = AppSettings(typedPosts = on),
        grant = grant,
        onTypedPostsChange = {},
        onSignInAgain = {},
        onBack = {},
        dialog = dialog,
    )

    @Composable
    private fun Page(
        form: TypedForm,
        choices: FoundChoices = mapped,
        grant: TypedPostsGrant = TypedPostsGrant.Allowed,
    ) = TypedPostPage(
        placeName = "Conditorei Schober",
        form = form,
        onFormChange = {},
        choices = choices,
        grant = grant,
        onPost = {},
        onSignInAgain = {},
        onClose = {},
    )

    private val condition =
        TypedForm(
            kind = TypedKind.Condition,
            about = ConditionAbout.Toilet,
            state = ConditionIs.Closed,
            conditionNote = "Locked after 22:00",
        )
    private val review = TypedForm(kind = TypedKind.Review, rating = 4, reviewText = "Good coffee, they take Lightning.")
    private val access = TypedForm(kind = TypedKind.Access, entrance = EntranceIs.Ramp, toilet = true)
    private val found = TypedForm(kind = TypedKind.Found, taxon = "Cantharellus cibarius", common = "Chanterelle", count = "12")

    @Composable
    private fun Section() {
        val place =
            PlaceRef(
                uri = osm,
                name = "Conditorei Schober",
                point = GeoPoint(47.3722, 8.5446),
                osm = OsmId(OsmType.Node, 270803095),
                source = PlaceSource.Map,
            )
        val own =
            OwnPlace.None.copy(
                tags = emptyList(),
                typedPosts =
                    listOf(
                        OwnTypedPost(osm, TypedKind.Paid, "Paid with Lightning", 1_795_607_000_000, uri = null),
                        OwnTypedPost(
                            osm,
                            TypedKind.Review,
                            "★★★★☆ · Good coffee",
                            1_795_600_000_000,
                            uri = "pubky://me/pub/maps/v1/posts/A",
                        ),
                    ),
            )
        val actions =
            PlacePageActions(
                onClose = {},
                onShare = {},
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
                writes =
                    PlaceWriteActions(
                        own = own,
                        viewer = "me",
                        onToggleSave = {},
                        onTag = {},
                        onToggleTag = {},
                        onPost = {},
                        onPhoto = {},
                        onAddToList = {},
                        waiting = true,
                        onTypedPost = {},
                    ),
            )
        Surface(Modifier.fillMaxSize()) {
            PlaceSections(
                page = PlacePageState(place, loading = emptySet()),
                context =
                    PlacePageContext(
                        now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
                        nowMillis = 1_795_608_000_000,
                        timeZone = TimeZone.UTC,
                        language = "en",
                        distance = null,
                    ),
                actions = actions,
                modifier = Modifier.verticalScroll(rememberScrollState()),
            )
        }
    }

    @Test fun experimentalPhoneLight() = capture("typed-experimental", Device.Phone, dark = false) { Experimental(on = false) }

    @Test fun experimentalPhoneDark() = capture("typed-experimental", Device.Phone, dark = true) { Experimental(on = false) }

    @Test fun experimentalTabletLight() = capture("typed-experimental", Device.Tablet, dark = false) { Experimental(on = false) }

    @Test fun experimentalTabletDark() = capture("typed-experimental", Device.Tablet, dark = true) { Experimental(on = false) }

    @Test
    fun experimentalLargeFontPhoneLight() =
        capture("typed-experimental", Device.Phone, dark = false, largeFont = true) { Experimental(on = true, TypedPostsGrant.NotAllowed) }

    @Test
    fun experimentalSignInAgainPhoneLight() =
        capture("typed-experimental-sign-in", Device.Phone, dark = false) {
            Experimental(on = true, TypedPostsGrant.NotAllowed, SignInAgainDialog.Offer)
        }

    @Test
    fun experimentalSignInAgainPhoneDark() =
        capture("typed-experimental-sign-in", Device.Phone, dark = true) {
            Experimental(on = true, TypedPostsGrant.NotAllowed, SignInAgainDialog.Offer)
        }

    @Test
    fun experimentalSignInLaterPhoneLight() =
        capture("typed-experimental-sign-in-later", Device.Phone, dark = false) {
            Experimental(on = true, TypedPostsGrant.NotAllowed, SignInAgainDialog.AfterWaiting(2))
        }

    @Test fun paidPhoneLight() = capture("typed-post-paid", Device.Phone, dark = false) { Page(TypedForm()) }

    @Test fun paidPhoneDark() = capture("typed-post-paid", Device.Phone, dark = true) { Page(TypedForm()) }

    @Test fun paidTabletLight() = capture("typed-post-paid", Device.Tablet, dark = false) { Page(TypedForm()) }

    @Test fun paidTabletDark() = capture("typed-post-paid", Device.Tablet, dark = true) { Page(TypedForm()) }

    @Test
    fun paidNotAllowedPhoneLight() =
        capture("typed-post-not-allowed", Device.Phone, dark = false) { Page(TypedForm(), grant = TypedPostsGrant.NotAllowed) }

    @Test fun conditionPhoneLight() = capture("typed-post-condition", Device.Phone, dark = false) { Page(condition) }

    @Test fun conditionPhoneDark() = capture("typed-post-condition", Device.Phone, dark = true) { Page(condition) }

    @Test
    fun conditionLargeFontPhoneLight() = capture("typed-post-condition", Device.Phone, dark = false, largeFont = true) { Page(condition) }

    @Test fun reviewPhoneLight() = capture("typed-post-review", Device.Phone, dark = false) { Page(review) }

    @Test fun reviewPhoneDark() = capture("typed-post-review", Device.Phone, dark = true) { Page(review) }

    @Test fun accessPhoneLight() = capture("typed-post-access", Device.Phone, dark = false) { Page(access) }

    @Test fun accessPhoneDark() = capture("typed-post-access", Device.Phone, dark = true) { Page(access) }

    @Test fun foundPhoneLight() = capture("typed-post-found", Device.Phone, dark = false) { Page(found) }

    @Test fun foundPhoneDark() = capture("typed-post-found", Device.Phone, dark = true) { Page(found) }

    @Test fun foundTabletLight() = capture("typed-post-found", Device.Tablet, dark = false) { Page(found) }

    @Test
    fun foundAtAPinPhoneLight() = capture("typed-post-found-pin", Device.Phone, dark = false) { Page(found, choices = pin) }

    @Test
    fun foundExactPhoneLight() =
        capture("typed-post-found-exact", Device.Phone, dark = false) { Page(found.copy(found = FoundChoice.Exact), choices = pin) }

    @Test fun sectionPhoneLight() = capture("typed-place-section", Device.Phone, dark = false) { Section() }

    @Test fun sectionPhoneDark() = capture("typed-place-section", Device.Phone, dark = true) { Section() }

    @Test fun sectionTabletLight() = capture("typed-place-section", Device.Tablet, dark = false) { Section() }
}
