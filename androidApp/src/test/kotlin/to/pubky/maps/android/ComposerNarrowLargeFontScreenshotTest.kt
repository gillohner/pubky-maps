package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.account.AccountScreen
import to.pubky.maps.account.AccountState
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.ComposerPhoto
import to.pubky.maps.write.PlaceComposerDraft
import to.pubky.maps.write.PlaceComposerSheet
import to.pubky.maps.write.PreparedPhoto

private const val PHONE = "w412dp-h915dp-notnight-mdpi"
private const val SMALL_PHONE = "w360dp-h780dp-notnight-mdpi"
private const val SPLIT_PHONE = "w280dp-h780dp-notnight-mdpi"
private const val SPLIT_PHONE_TALL = "w280dp-h1400dp-notnight-mdpi"

/**
 * Narrow-phone and 200 %-font reference screenshots for the place composer header/stars/alt field
 * and the Get Pubky Ring buttons on the signed-out Account screen.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComposerNarrowLargeFontScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val samplePhoto = PreparedPhoto(ByteArray(0), "image/jpeg", 4, 3, keptLocation = false, removedLocation = true)

    private fun showComposer(
        draft: PlaceComposerDraft,
        typedPosts: Boolean = false,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    PlaceComposerSheet(
                        visible = true,
                        placeName = "Conditorei Schober",
                        draft = draft,
                        onTextChange = {},
                        onRatingChange = {},
                        onChoosePhotos = {},
                        onTakePhoto = {},
                        onRemovePhoto = {},
                        onAltChange = { _, _ -> },
                        onPost = {},
                        onClose = {},
                        typedPosts = typedPosts,
                        focusOnOpen = false,
                        publicExplained = true,
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    @Config(qualifiers = SMALL_PHONE)
    fun composerStarsLargeFontSmallPhoneLight() {
        showComposer(
            draft = PlaceComposerDraft(text = "Warm terrace.", rating = 9),
            typedPosts = true,
        )
        compose.onRoot().captureRoboImage("screenshots/write-composer-stars-large-font-smallphone-light.png")
    }

    @Test
    @Config(qualifiers = SPLIT_PHONE)
    fun composerStarsLargeFontSplitPhoneLight() {
        showComposer(
            draft = PlaceComposerDraft(text = "Warm terrace.", rating = 9),
            typedPosts = true,
        )
        compose.onRoot().captureRoboImage("screenshots/write-composer-stars-large-font-splitphone-light.png")
    }

    @Test
    @Config(qualifiers = PHONE)
    fun composerAltLargeFontPhoneLight() {
        showComposer(
            draft = PlaceComposerDraft(text = "Nice", photos = listOf(ComposerPhoto(1, samplePhoto)), nextPhotoId = 2),
        )
        compose.onNodeWithText("Alt").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/write-composer-alt-large-font-phone-light.png")
    }

    @Test
    @Config(qualifiers = SPLIT_PHONE)
    fun composerAltLargeFontSplitPhoneLight() {
        showComposer(
            draft = PlaceComposerDraft(text = "Nice", photos = listOf(ComposerPhoto(1, samplePhoto)), nextPhotoId = 2),
        )
        compose.onNodeWithText("Alt").performClick()
        compose.waitForIdle()
        compose.onRoot().captureRoboImage("screenshots/write-composer-alt-large-font-splitphone-light.png")
    }

    @Test
    @Config(qualifiers = SPLIT_PHONE_TALL)
    fun accountGetRingLargeFontSplitPhoneLight() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    AccountScreen(
                        state = AccountState.SigningIn("pubkyauth://signin_grant?relay=https://relay.example/inbox&secret=NOT-A-SECRET"),
                        ringOnThisPhone = false,
                        onSignIn = {},
                        onOpenRing = {},
                        onCancelSignIn = {},
                        onRefresh = {},
                        onSignOut = {},
                        onBack = {},
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onRoot().captureRoboImage("screenshots/account-get-ring-large-font-splitphone-light.png")
    }
}
