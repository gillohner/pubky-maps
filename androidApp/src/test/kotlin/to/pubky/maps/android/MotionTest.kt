package to.pubky.maps.android

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAccessibilityManager
import org.robolectric.util.ReflectionHelpers
import to.pubky.maps.ui.assistiveServiceOn
import to.pubky.maps.ui.reducedMotion
import to.pubky.maps.ui.rememberAssistiveService

/** `reducedMotion()` with the animator duration scale Compose hands down, as Android's "Remove animations" sets it. */
@RunWith(RobolectricTestRunner::class)
class ReducedMotionTest {
    private class Scale(
        override val scaleFactor: Float,
    ) : MotionDurationScale

    @get:Rule
    val removed = createComposeRule(effectContext = Scale(0f))

    @Test
    fun animationsRemovedIsReducedMotion() {
        var reduced: Boolean? = null
        removed.setContent { reduced = reducedMotion() }
        removed.waitForIdle()
        assertEquals(true, reduced)
    }
}

@RunWith(RobolectricTestRunner::class)
class FullMotionTest {
    private class Scale(
        override val scaleFactor: Float,
    ) : MotionDurationScale

    // Half speed, as a developer option sets it: slower, but not removed.
    @get:Rule
    val slowed = createComposeRule(effectContext = Scale(0.5f))

    @Test
    fun aSlowerScaleIsNotReducedMotion() {
        var reduced: Boolean? = null
        slowed.setContent { reduced = reducedMotion() }
        slowed.waitForIdle()
        assertEquals(false, reduced)
    }
}

/** Animations run unless Android removed them, and the map's controls know when an assistive service drives the phone. */
@RunWith(RobolectricTestRunner::class)
class MotionTest {
    @get:Rule
    val compose = createComposeRule()

    private val manager: AccessibilityManager =
        ApplicationProvider.getApplicationContext<Context>().getSystemService(AccessibilityManager::class.java)

    @Test
    fun withoutASettingAnimationsRun() {
        var reduced: Boolean? = null
        compose.setContent { reduced = reducedMotion() }
        compose.waitForIdle()
        assertEquals(false, reduced)
    }

    private fun service(capabilities: Int): AccessibilityServiceInfo =
        AccessibilityServiceInfo().also {
            ReflectionHelpers.callInstanceMethod<Unit>(
                it,
                "setCapabilities",
                ReflectionHelpers.ClassParameter.from(Int::class.java, capabilities),
            )
        }

    @Test
    fun noServiceIsNoAssistiveService() {
        assertFalse(manager.assistiveServiceOn())
    }

    @Test
    fun touchExplorationIsAnAssistiveService() {
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        assertTrue(manager.assistiveServiceOn())
    }

    @Test
    fun aServiceThatPerformsGesturesIsAnAssistiveService() {
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setEnabledAccessibilityServiceList(
            listOf(service(AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES)),
        )
        assertTrue(manager.assistiveServiceOn())
    }

    /** A password manager reads the window's content and performs no gestures. */
    @Test
    fun aServiceThatOnlyReadsTheScreenIsNot() {
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setEnabledAccessibilityServiceList(
            listOf(service(AccessibilityServiceInfo.CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT)),
        )
        assertFalse(manager.assistiveServiceOn())
    }

    @Test
    fun theScreenFollowsTalkBackGoingOn() {
        var assistive: Boolean? = null
        compose.setContent { assistive = rememberAssistiveService() }
        compose.waitForIdle()
        assertEquals(false, assistive)
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        compose.waitForIdle()
        assertEquals(true, assistive)
    }
}

/**
 * Switch Access switched on in Android's settings while a password manager's service is already
 * enabled changes neither touch exploration nor accessibility as a whole; before Android 13 nothing
 * tells the app, so the screen reads the services again when it comes back. The list is changed
 * without telling the app's listeners (the shadow's own list, set directly), as on Android 12, so
 * that read is the only way the change is seen.
 */
@RunWith(RobolectricTestRunner::class)
class AssistiveServiceOnReturnTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val manager: AccessibilityManager =
        ApplicationProvider.getApplicationContext<Context>().getSystemService(AccessibilityManager::class.java)

    private fun service(capabilities: Int): AccessibilityServiceInfo =
        AccessibilityServiceInfo().also {
            ReflectionHelpers.callInstanceMethod<Unit>(
                it,
                "setCapabilities",
                ReflectionHelpers.ClassParameter.from(Int::class.java, capabilities),
            )
        }

    @Test
    fun aServiceSwitchedOnInSettingsIsSeenWhenTheScreenComesBack() {
        val passwords = service(AccessibilityServiceInfo.CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT)
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setEnabledAccessibilityServiceList(listOf(passwords))
        var assistive: Boolean? = null
        compose.setContent { assistive = rememberAssistiveService() }
        compose.waitForIdle()
        assertEquals(false, assistive)

        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        ReflectionHelpers.setStaticField(
            ShadowAccessibilityManager::class.java,
            "enabledAccessibilityServiceList",
            // Mutable: Robolectric clears the list after the test.
            mutableListOf(passwords, service(AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES)),
        )
        compose.waitForIdle()
        assertEquals(false, assistive)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        assertEquals(true, assistive)
    }
}
