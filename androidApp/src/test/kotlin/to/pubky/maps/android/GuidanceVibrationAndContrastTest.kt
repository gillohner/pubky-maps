package to.pubky.maps.android

import android.app.UiModeManager
import android.content.Context
import android.media.AudioManager
import android.os.VibrationAttributes
import android.os.Vibrator
import android.os.VibratorManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowUIModeManager
import org.robolectric.shadows.ShadowVibrator
import to.pubky.maps.routing.AndroidGuidanceVibrator
import to.pubky.maps.routing.GuidanceCue
import to.pubky.maps.ui.rememberObservedHighContrast
import to.pubky.maps.ui.rememberPhoneHighContrast
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Guidance's vibration on the phone (as a notification vibrates, none in silent mode) and the phone's
 * contrast setting reaching the app's theme.
 */
@RunWith(RobolectricTestRunner::class)
class GuidanceVibrationAndContrastTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val vibrator: Vibrator = context.getSystemService(VibratorManager::class.java).defaultVibrator
    private val audio: AudioManager = context.getSystemService(AudioManager::class.java)

    private fun shadowVibrator(): ShadowVibrator = Shadow.extract(vibrator)

    @Test
    fun aTurnIsAShortVibrationAndArrivalALongerOneAsANotification() {
        audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
        val guidance = checkNotNull(AndroidGuidanceVibrator.of(context))
        guidance.vibrate(GuidanceCue.Turn)
        assertEquals(80L, shadowVibrator().milliseconds)
        val attributes = shadowVibrator().vibrationAttributesFromLastVibration as VibrationAttributes
        assertEquals(VibrationAttributes.USAGE_NOTIFICATION, attributes.usage)
        guidance.vibrate(GuidanceCue.Arrival)
        assertEquals(250L, shadowVibrator().milliseconds)
    }

    @Test
    fun aPhoneSetToSilentDoesNotVibrateAndOneSetToVibrateDoes() {
        val guidance = checkNotNull(AndroidGuidanceVibrator.of(context))
        audio.ringerMode = AudioManager.RINGER_MODE_SILENT
        guidance.vibrate(GuidanceCue.Turn)
        assertFalse(shadowVibrator().isVibrating)
        audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE
        guidance.vibrate(GuidanceCue.Turn)
        assertTrue(shadowVibrator().isVibrating)
    }

    @Test
    fun aPhoneWithoutAVibratorHasNoGuidanceVibrator() {
        shadowVibrator().setHasVibrator(false)
        assertNull(AndroidGuidanceVibrator.of(context))
    }

    @Test
    fun theAppAsksForTheVibratePermission() {
        val manifest = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val permissions = manifest.getElementsByTagName("uses-permission")
        val names =
            (0 until permissions.length).map {
                permissions
                    .item(it)
                    .attributes
                    .getNamedItem("android:name")
                    .nodeValue
            }
        assertTrue(names.toString(), "android.permission.VIBRATE" in names)
    }

    @Test
    fun thePhonesHighContrastSettingReachesTheTheme() {
        val shadowUiMode: ShadowUIModeManager = shadowOf(context.getSystemService(UiModeManager::class.java))
        shadowUiMode.setContrast(1f)
        var high: Boolean? = null
        compose.setContent { high = rememberPhoneHighContrast() }
        compose.waitForIdle()
        assertEquals(true, high)
    }

    @Test
    fun standardContrastKeepsTheStandardColours() {
        val shadowUiMode: ShadowUIModeManager = shadowOf(context.getSystemService(UiModeManager::class.java))
        shadowUiMode.setContrast(0f)
        var high: Boolean? = null
        compose.setContent { high = rememberPhoneHighContrast() }
        compose.waitForIdle()
        assertEquals(false, high)
    }

    @Test
    fun aLiveContrastChangeUpdatesTheComposedTheme() {
        val shadowUiMode: ShadowUIModeManager = shadowOf(context.getSystemService(UiModeManager::class.java))
        shadowUiMode.setContrast(0f)
        var high: Boolean? = null
        compose.setContent { high = rememberPhoneHighContrast() }
        compose.waitForIdle()
        assertEquals(false, high)

        shadowUiMode.setContrast(1f)
        compose.waitForIdle()
        assertEquals(true, high)

        shadowUiMode.setContrast(0f)
        compose.waitForIdle()
        assertEquals(false, high)
    }

    @Test
    fun unmountingPhoneHighContrastDisposesListenersCleanly() {
        val uiModeManager = context.getSystemService(UiModeManager::class.java)
        val shadowUiMode: ShadowUIModeManager = shadowOf(uiModeManager)
        val globals =
            UiModeManager::class.java
                .getDeclaredField("sGlobals")
                .apply { isAccessible = true }
                .get(uiModeManager)
        val listeners =
            globals.javaClass
                .getDeclaredField("mContrastChangeListeners")
                .apply { isAccessible = true }
                .get(globals) as Map<*, *>
        val beforeCount = listeners.size
        shadowUiMode.setContrast(0f)
        var mounted by mutableStateOf(true)
        var high: Boolean? = null
        compose.setContent {
            if (mounted) {
                high = rememberPhoneHighContrast()
            }
        }
        compose.waitForIdle()
        assertEquals(false, high)
        assertEquals(beforeCount + 1, listeners.size)

        mounted = false
        compose.waitForIdle()
        assertEquals(beforeCount, listeners.size)
        shadowUiMode.setContrast(1f)
        compose.waitForIdle()
        assertEquals(false, high)
    }

    @Test
    fun contrastObserverUpdatesComposedValueAndUnregistersOnDispose() {
        var enabled = false
        var notify: (() -> Unit)? = null
        var unregistered = false
        var mounted by mutableStateOf(true)
        var high: Boolean? = null
        compose.setContent {
            if (mounted) {
                high =
                    rememberObservedHighContrast(
                        key = "test",
                        readHighContrast = { enabled },
                        observeHighContrast = { onChange ->
                            notify = onChange
                            { unregistered = true }
                        },
                    )
            }
        }
        compose.waitForIdle()
        assertEquals(false, high)

        enabled = true
        notify?.invoke()
        compose.waitForIdle()
        assertEquals(true, high)

        enabled = false
        notify?.invoke()
        compose.waitForIdle()
        assertEquals(false, high)

        assertFalse(unregistered)
        mounted = false
        compose.waitForIdle()
        assertTrue(unregistered)
    }
}

/**
 * When the phone's contrast setting changes while the app is paused without firing a listener,
 * returning to the screen reads it again on `ON_RESUME`.
 */
@RunWith(RobolectricTestRunner::class)
class HighContrastOnReturnTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun contrastChangedWhilePausedWithoutListenerIsSeenWhenTheScreenComesBack() {
        var enabled = false
        var high: Boolean? = null
        compose.setContent {
            high =
                rememberObservedHighContrast(
                    key = "test",
                    readHighContrast = { enabled },
                    observeHighContrast = { {} },
                )
        }
        compose.waitForIdle()
        assertEquals(false, high)

        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        enabled = true
        compose.waitForIdle()
        assertEquals(false, high)

        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        assertEquals(true, high)

        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        enabled = false
        compose.waitForIdle()
        assertEquals(true, high)

        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        assertEquals(false, high)
    }
}
