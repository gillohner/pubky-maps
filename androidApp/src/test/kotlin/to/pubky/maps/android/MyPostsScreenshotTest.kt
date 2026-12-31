package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import kotlinx.datetime.TimeZone
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.account.AccountState
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.Connection
import to.pubky.maps.account.accountPlaceLabel
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.config.AppSettings
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.write.ConditionIs
import to.pubky.maps.write.FoundWhere
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.OwnPost
import to.pubky.maps.write.OwnTypedPost
import to.pubky.maps.write.PaidHow
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.you.MyPostsScreen
import to.pubky.maps.you.YouUiState
import to.pubky.maps.you.youUiState

/**
 * Screenshots of [MyPostsScreen] (phone 412x915 dp, tablet 1280x800 dp, light/dark, and 200 % font).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class MyPostsScreenshotTest {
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
    private val park = "https://www.openstreetmap.org/way/555"
    private val bench = "geo:47.37689,8.54169"
    private val now = 1_795_600_000_000L

    private fun sampleState(
        withMapsKinds: Boolean = false,
        typedNotAllowed: Boolean = false,
    ): YouUiState {
        val typed =
            buildList {
                if (withMapsKinds) {
                    add(
                        OwnTypedPost(
                            cafe,
                            TypedDraft.Paid(accepted = true, methods = listOf(PaidHow.Lightning), note = "Fast"),
                            at = now - 30 * 60_000L,
                            uri = "t-paid",
                        ),
                    )
                    add(
                        OwnTypedPost(
                            park,
                            TypedDraft.Condition("amenity=drinking_water", ConditionIs.Ok),
                            at = now - 45 * 60_000L,
                            uri = "t-cond",
                        ),
                    )
                    add(
                        OwnTypedPost(
                            bench,
                            TypedDraft.Found("Cantharellus cibarius", "Chanterelle", count = 3, where = FoundWhere.Place),
                            at = now - 90 * 60_000L,
                            uri = "t-found",
                        ),
                    )
                }
                add(
                    OwnTypedPost(
                        cafe,
                        TypedDraft.Rating(rating = 10, text = "Friendly staff"),
                        at = now - 2 * 86_400_000L,
                        uri = "t1",
                    ),
                )
            }
        return youUiState(
            account =
                AccountState.SignedIn(user, cached, Connection.Online, typedPostsGranted = if (typedNotAllowed) false else null),
            own =
                OwnData(
                    viewer = pk,
                    known = true,
                    postsKnown = true,
                    offline = !withMapsKinds,
                    posts =
                        listOf(
                            OwnPost(
                                place = bench,
                                text = "Quiet spot at sunset.",
                                at = now - 15 * 60_000L,
                                uri = if (withMapsKinds) "pubky://$pk/pub/social/v1/posts/p3" else null,
                                photoFiles = listOf("/tmp/sunset.jpg"),
                                attachments =
                                    if (withMapsKinds) {
                                        listOf("pubky://$pk/pub/social/v1/files/0035A0.jpg")
                                    } else {
                                        emptyList()
                                    },
                                localFiles =
                                    if (withMapsKinds) {
                                        mapOf("pubky://$pk/pub/social/v1/files/0035A0.jpg" to "/tmp/sunset.jpg")
                                    } else {
                                        emptyMap()
                                    },
                            ),
                            OwnPost(
                                place = park,
                                text = "",
                                at = now - 3 * 3_600_000L,
                                uri = "pubky://$pk/pub/social/v1/posts/p2",
                                attachments =
                                    listOf(
                                        "pubky://$pk/pub/social/v1/files/0035A1.jpg",
                                        "pubky://$pk/pub/social/v1/files/0035A2.jpg",
                                    ),
                                kind = "image",
                            ),
                            OwnPost(
                                place = cafe,
                                text = "Sunny terrace and great flat white. Plenty of outdoor tables.",
                                at = now - 12 * 86_400_000L,
                                uri = "pubky://$pk/pub/social/v1/posts/p1",
                            ),
                        ),
                    typedPosts = typed,
                    names = mapOf(cafe to "Café Henrici", park to "Lindenhof", bench to "Lindenhof bench"),
                ),
            placeLabel = { place ->
                accountPlaceLabel(place, mapOf(cafe to "Café Henrici", park to "Lindenhof", bench to "Lindenhof bench")) { it }
            },
            settings = AppSettings(typedPosts = withMapsKinds),
        )
    }

    private fun capture(
        name: String,
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
        withMapsKinds: Boolean = false,
        typedNotAllowed: Boolean = false,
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
        ) {
            ScreenshotTheme {
                CompositionLocalProvider(
                    LocalRemoteImage provides { _, _, modifier, _, _, _ ->
                        Canvas(modifier) { drawRect(Color(0xFF4D7C8A)) }
                    },
                ) {
                    MyPostsScreen(
                        state = sampleState(withMapsKinds = withMapsKinds, typedNotAllowed = typedNotAllowed),
                        onBack = {},
                        onOpenPlace = {},
                        onRetryWrites = {},
                        onOpenLink = {},
                        onEditPost = { _, _ -> },
                        onDeletePost = {},
                        nowMillis = now,
                        timeZone = TimeZone.UTC,
                    )
                }
            }
        }
    }

    @Test
    fun myPostsPhoneLight() = capture("my-posts", Device.Phone, dark = false)

    @Test
    fun myPostsPhoneDark() = capture("my-posts", Device.Phone, dark = true)

    @Test
    fun myPostsTabletLight() = capture("my-posts", Device.Tablet, dark = false)

    @Test
    fun myPostsTabletDark() = capture("my-posts", Device.Tablet, dark = true)

    @Test
    fun myPostsLargeFontPhoneLight() = capture("my-posts", Device.Phone, dark = false, largeFont = true)

    @Test
    fun myPostsKindsPhoneLight() = capture("my-posts-kinds", Device.Phone, dark = false, withMapsKinds = true)

    @Test
    fun myPostsKindsPhoneDark() = capture("my-posts-kinds", Device.Phone, dark = true, withMapsKinds = true)

    @Test
    fun myPostsKindsTabletLight() = capture("my-posts-kinds", Device.Tablet, dark = false, withMapsKinds = true)

    @Test
    fun myPostsKindsTabletDark() = capture("my-posts-kinds", Device.Tablet, dark = true, withMapsKinds = true)

    @Test
    fun myPostsKindsLargeFontPhoneLight() = capture("my-posts-kinds", Device.Phone, dark = false, largeFont = true, withMapsKinds = true)

    @Test
    fun myPostsTypedNotAllowedPhoneLight() =
        capture("my-posts-typed-not-allowed", Device.Phone, dark = false, withMapsKinds = true, typedNotAllowed = true)

    @Test
    fun myPostsTypedNotAllowedPhoneDark() =
        capture("my-posts-typed-not-allowed", Device.Phone, dark = true, withMapsKinds = true, typedNotAllowed = true)

    @Test
    fun myPostsTypedNotAllowedTabletLight() =
        capture("my-posts-typed-not-allowed", Device.Tablet, dark = false, withMapsKinds = true, typedNotAllowed = true)

    @Test
    fun myPostsTypedNotAllowedTabletDark() =
        capture("my-posts-typed-not-allowed", Device.Tablet, dark = true, withMapsKinds = true, typedNotAllowed = true)
}
