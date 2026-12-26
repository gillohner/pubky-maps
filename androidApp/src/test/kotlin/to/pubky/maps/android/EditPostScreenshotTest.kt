package to.pubky.maps.android

import android.content.res.Configuration
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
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
import to.pubky.maps.write.OwnPost
import to.pubky.maps.write.PhotoInput
import to.pubky.maps.write.PhotoLaunchers
import to.pubky.maps.you.EditPostPage
import to.pubky.maps.you.YouPostItem

/**
 * Reference screenshots of the Edit post page on phone and tablet (light and dark) plus large font.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class EditPostScreenshotTest {
    private val pk = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
    private val cafe = "https://www.openstreetmap.org/node/270803095"
    private val file1 = "pubky://$pk/pub/social/v1/files/0035B1.jpg"
    private val file2 = "pubky://$pk/pub/social/v1/files/0035B2.jpg"

    private enum class Device(
        val widthDp: Int,
        val heightDp: Int,
    ) {
        Phone(412, 915),
        Tablet(1280, 800),
    }

    private fun samplePhotoPost(): YouPostItem =
        YouPostItem(
            place = cafe,
            placeName = "Conditorei Schober",
            text = "Sunny courtyard table with cortado.",
            at = 1_795_560_000_000L,
            photo = true,
            pending = false,
            uri = "pubky://$pk/pub/social/v1/posts/i1",
            photoAttachments = listOf(file1, file2),
            attachmentAlts = listOf("Courtyard fountain", null),
            rawPost =
                OwnPost(
                    place = cafe,
                    text = "Sunny courtyard table with cortado.",
                    at = 1_795_560_000_000L,
                    uri = "pubky://$pk/pub/social/v1/posts/i1",
                    attachments = listOf(file1, file2),
                    attachmentAlts = listOf("Courtyard fountain", null),
                    kind = "image",
                ),
            hasText = true,
            canEdit = true,
            canDelete = true,
        )

    private fun capture(
        name: String,
        device: Device,
        dark: Boolean,
        largeFont: Boolean = false,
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
                    EditPostPage(
                        item = samplePhotoPost(),
                        nexusServers = listOf("https://nexus.example.org"),
                        onSave = {},
                        onClose = {},
                        photos = PhotoInput { PhotoLaunchers(choose = { _, _ -> }, take = {}) },
                        maxPhotoAttachments = 4,
                    )
                }
            }
        }
    }

    @Test
    fun editPostPhoneLight() = capture("edit-post", Device.Phone, dark = false)

    @Test
    fun editPostPhoneDark() = capture("edit-post", Device.Phone, dark = true)

    @Test
    fun editPostTabletLight() = capture("edit-post", Device.Tablet, dark = false)

    @Test
    fun editPostTabletDark() = capture("edit-post", Device.Tablet, dark = true)

    @Test
    fun editPostLargeFontPhoneLight() = capture("edit-post", Device.Phone, dark = false, largeFont = true)
}
