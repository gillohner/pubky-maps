package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.account.accountPlaceLabel
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.OwnTag
import to.pubky.maps.you.YouScreen
import to.pubky.maps.you.youUiState

/**
 * Screenshots of the You page's tag cloud (across counts 1..4, pending clock, and >12 tags
 * expansion prompt) and the opened TagPlacesPage (duplicate place disambiguation and pending row),
 * across phone/tablet, light/dark, and 200 % font.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class YouTagsScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        Tablet(1280, 800),
    }

    private val pk = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
    private val user = AccountUser(pk, "Ada Lovelace")
    private val cached = CachedAccount(pk, user.name, refreshedAt = 1L, tags = emptyList(), bookmarks = emptyList())

    private val cafe = "https://www.openstreetmap.org/node/2405123"
    private val coop1 = "https://www.openstreetmap.org/node/2405124"
    private val coop2 = "https://www.openstreetmap.org/node/2405125"
    private val park = "https://www.openstreetmap.org/node/2405126"
    private val bakery = "https://www.openstreetmap.org/node/2405127"

    private val own =
        OwnData(
            viewer = pk,
            known = true,
            tags =
                listOf(
                    OwnTag(cafe, "great coffee"),
                    OwnTag(coop1, "great coffee"),
                    OwnTag(coop2, "great coffee"),
                    OwnTag(bakery, "great coffee", pending = true),
                    OwnTag(cafe, "quiet"),
                    OwnTag(park, "quiet"),
                    OwnTag(park, "views"),
                    OwnTag(bakery, "views"),
                    OwnTag(cafe, "terrace"),
                    OwnTag(park, "bench"),
                    OwnTag(bakery, "pastry", pending = true),
                    OwnTag(coop1, "groceries"),
                    OwnTag(coop2, "central"),
                    OwnTag(cafe, "espresso"),
                    OwnTag(park, "shade"),
                    OwnTag(bakery, "sourdough"),
                    OwnTag(coop1, "open late"),
                    OwnTag(coop2, "snacks"),
                    OwnTag(cafe, "wifi"),
                    OwnTag(park, "water"),
                ),
            names =
                mapOf(
                    cafe to "Café Henrici",
                    coop1 to "Coop",
                    coop2 to "Coop",
                    park to "Lindenhof",
                    bakery to "Bäckerei Stocker",
                ),
            summaries =
                mapOf(
                    cafe to "Café · Niederdorfstrasse 1, Zürich",
                    park to "Park · Pfalzgasse, Zürich",
                    bakery to "Bakery · Stockerstrasse 12, Zürich",
                ),
            points =
                mapOf(
                    coop1 to GeoPoint(47.3711, 8.5411),
                    coop2 to GeoPoint(47.3822, 8.5522),
                ),
        )

    @Composable
    private fun YouWithTags(dark: Boolean) {
        PubkyMapsTheme(darkTheme = dark) {
            YouScreen(
                state =
                    youUiState(
                        account = AccountState.SignedIn(user, cached, Connection.Online),
                        own = own,
                        placeLabel = { place -> accountPlaceLabel(place, own.names) { it } },
                    ),
                onBack = {},
                onOpenSettings = {},
                onOpenAccount = {},
                onOpenPlace = {},
            )
        }
    }

    private fun capture(
        name: String,
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        val theme = if (dark) "dark" else "light"
        val font = if (largeFont) "-large-font" else ""
        captureRoboImage(
            filePath = "screenshots/$name$font-${device.name.lowercase()}-$theme.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = device.widthDp, heightDp = device.heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) { content() }
    }

    @Test
    fun youTagsCloudPhoneLight() = capture("you-tags-cloud", Device.Phone, dark = false) { YouWithTags(false) }

    @Test
    fun youTagsCloudPhoneDark() = capture("you-tags-cloud", Device.Phone, dark = true) { YouWithTags(true) }

    @Test
    fun youTagsCloudTabletLight() = capture("you-tags-cloud", Device.Tablet, dark = false) { YouWithTags(false) }

    @Test
    fun youTagsCloudTabletDark() = capture("you-tags-cloud", Device.Tablet, dark = true) { YouWithTags(true) }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi", fontScale = 2f)
    fun youTagsCloudLargeFontPhoneLight() {
        compose.setContent { YouWithTags(dark = false) }
        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 1800f) }
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/you-tags-cloud-large-font-phone-light.png")
    }

    @Test
    fun youTagPlacesPhoneLight() {
        compose.setContent { YouWithTags(dark = false) }
        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 1200f) }
        compose.onNodeWithContentDescription("great coffee, 4 places, not sent yet").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/you-tag-places-phone-light.png")
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-mdpi")
    fun youTagPlacesPhoneDark() {
        compose.setContent { YouWithTags(dark = true) }
        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 1200f) }
        compose.onNodeWithContentDescription("great coffee, 4 places, not sent yet").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/you-tag-places-phone-dark.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun youTagPlacesTabletLight() {
        compose.setContent { YouWithTags(dark = false) }
        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 1200f) }
        compose.onNodeWithContentDescription("great coffee, 4 places, not sent yet").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/you-tag-places-tablet-light.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun youTagPlacesTabletDark() {
        compose.setContent { YouWithTags(dark = true) }
        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 1200f) }
        compose.onNodeWithContentDescription("great coffee, 4 places, not sent yet").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/you-tag-places-tablet-dark.png")
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi", fontScale = 2f)
    fun youTagPlacesLargeFontPhoneLight() {
        compose.setContent { YouWithTags(dark = false) }
        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 1800f) }
        compose.onNodeWithContentDescription("great coffee, 4 places, not sent yet").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/you-tag-places-large-font-phone-light.png")
    }
}
