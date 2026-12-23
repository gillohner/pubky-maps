package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziComposeOptions
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.fontScale
import com.github.takahirom.roborazzi.size
import com.github.takahirom.roborazzi.uiMode
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.RemoteImageContent
import to.pubky.maps.place.StreetViewer
import to.pubky.maps.place.StreetWalkState

/**
 * Screenshots of street view (phone, tablet, a phone on its side, light and dark, a 200 % font): a
 * 360° photo looking north up the street with its arrows (the next photo ahead, the side street to
 * the right, the previous photo behind), a flat photo, and the first photo loading and failing.
 * Photos are drawn stand-ins, since they load over the network; the minimap is a plain surface, as
 * MapLibre cannot draw on the JVM.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class StreetViewerScreenshotTest {
    private fun capture(
        name: String,
        widthDp: Int,
        heightDp: Int,
        dark: Boolean,
        state: StreetWalkState? = Street.state(),
        yaw: Double = 0.0,
        largeFont: Boolean = false,
    ) {
        captureRoboImage(
            filePath = "screenshots/$name-${if (dark) "dark" else "light"}.png",
            roborazziComposeOptions =
                RoborazziComposeOptions {
                    size(widthDp = widthDp, heightDp = heightDp)
                    uiMode(if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
                    if (largeFont) fontScale(2f)
                },
        ) {
            ScreenshotTheme {
                CompositionLocalProvider(LocalRemoteImage provides StandInStreet) {
                    StreetViewer(state, { yaw }, {}, {}, {}, {}, onBack = {})
                }
            }
        }
    }

    @Test
    fun phoneLight() = capture("street-view-phone", 412, 915, dark = false)

    @Test
    fun phoneDark() = capture("street-view-phone", 412, 915, dark = true)

    @Test
    fun tabletLight() = capture("street-view-tablet", 1280, 800, dark = false)

    @Test
    fun tabletDark() = capture("street-view-tablet", 1280, 800, dark = true)

    @Test
    fun landscapePhoneLight() = capture("street-view-landscape-phone", 915, 412, dark = false)

    @Test
    fun landscapePhoneDark() = capture("street-view-landscape-phone", 915, 412, dark = true)

    @Test
    fun largeFontPhoneLight() = capture("street-view-large-font-phone", 412, 915, dark = false, largeFont = true)

    /** A flat photo: it looks where its camera looked; the steps out of its view stand at its edges. */
    @Test
    fun flatPhoneLight() = capture("street-view-flat-phone", 412, 915, dark = false, state = Street.state(panorama = false))

    @Test
    fun flatPhoneDark() = capture("street-view-flat-phone", 412, 915, dark = true, state = Street.state(panorama = false))

    @Test
    fun flatTabletLight() = capture("street-view-flat-tablet", 1280, 800, dark = false, state = Street.state(panorama = false))

    @Test
    fun flatTabletDark() = capture("street-view-flat-tablet", 1280, 800, dark = true, state = Street.state(panorama = false))

    /** No server answered for the first photo: what failed and Try again on the dark stage. */
    @Test
    fun failedPhoneLight() = capture("street-view-failed-phone", 412, 915, dark = false, state = StreetWalkState(failed = true))

    @Test
    fun failedPhoneDark() = capture("street-view-failed-phone", 412, 915, dark = true, state = StreetWalkState(failed = true))

    /** A step whose server failed: the photo stays, with one line and Try again. */
    @Test
    fun stepFailedPhoneLight() =
        capture("street-view-step-failed-phone", 412, 915, dark = false, state = Street.state().copy(failed = true))

    @Test
    fun stepFailedPhoneDark() = capture("street-view-step-failed-phone", 412, 915, dark = true, state = Street.state().copy(failed = true))

    @Test
    fun stepFailedTabletLight() =
        capture("street-view-step-failed-tablet", 1280, 800, dark = false, state = Street.state().copy(failed = true))

    @Test
    fun stepFailedTabletDark() =
        capture("street-view-step-failed-tablet", 1280, 800, dark = true, state = Street.state().copy(failed = true))

    @Test
    fun stepFailedLargeFontPhoneLight() =
        capture(
            "street-view-step-failed-large-font-phone",
            412,
            915,
            dark = false,
            state = Street.state().copy(failed = true),
            largeFont = true,
        )
}

/**
 * A drawn stand-in for a photo: fitted, a 4:3 street (sky, house fronts, the street) in the middle of
 * its bounds; filling them, a panorama of sky over house fronts in bands over the road, so its turn
 * and the arrows on the road show.
 */
private val StandInStreet: RemoteImageContent = { _, _, modifier, _, scale, _ ->
    if (scale == ContentScale.Fit) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .aspectRatio(4f / 3f)
                    .background(Brush.verticalGradient(listOf(Color(0xFF9CC3E4), Color(0xFFB9A58E), Color(0xFF6E6A66)))),
            )
        }
    } else {
        val bands = listOf(Color(0xFF6E8FB0), Color(0xFFB9A58E), Color(0xFF7FA36B), Color(0xFFC48B6B), Color(0xFF6E8FB0))
        Box(
            modifier
                .background(Brush.horizontalGradient(bands))
                .background(
                    Brush.verticalGradient(
                        0f to Color(0xCC9CC3E4),
                        0.4f to Color.Transparent,
                        0.55f to Color.Transparent,
                        0.6f to Color(0xFF77736E),
                        1f to Color(0xFF55524E),
                    ),
                ),
        )
    }
}
