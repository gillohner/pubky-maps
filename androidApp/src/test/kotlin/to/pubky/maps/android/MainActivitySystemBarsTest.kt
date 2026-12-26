package to.pubky.maps.android

import android.app.Application
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.view.WindowInsetsControllerCompat
import androidx.test.core.app.ActivityScenario
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import to.pubky.maps.AppTheme
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.ThemeChoice

/**
 * System bar icon contrast follows Settings > Theme through [AppTheme]'s `onDarkChange` ->
 * [applyAppSystemBars] (`enableEdgeToEdge`), even when the app's theme differs from the phone's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class MainActivitySystemBarsTest {
    private fun controllerOf(activity: ComponentActivity) = WindowInsetsControllerCompat(activity.window, activity.window.decorView)

    @Test
    @Config(qualifiers = "night")
    fun pickingLightOnANightPhoneTurnsStatusAndNavigationBarIconsDarkAndDarkRestoresLight() {
        var settings by mutableStateOf(AppSettings(theme = ThemeChoice.System))
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    AppTheme(settings, onDarkChange = { activity.applyAppSystemBars(it) }) {
                        Spacer(Modifier.fillMaxSize())
                    }
                }
            }
            shadowOf(Looper.getMainLooper()).idle()
            scenario.onActivity { activity ->
                val controller = controllerOf(activity)
                assertFalse("System theme on a night phone uses light status icons", controller.isAppearanceLightStatusBars)
                assertFalse("System theme on a night phone uses light nav icons", controller.isAppearanceLightNavigationBars)
            }

            settings = AppSettings(theme = ThemeChoice.Light)
            shadowOf(Looper.getMainLooper()).idle()
            scenario.onActivity { activity ->
                val controller = controllerOf(activity)
                assertTrue("Light theme on a night phone must set dark status icons", controller.isAppearanceLightStatusBars)
                assertTrue("Light theme on a night phone must set dark nav icons", controller.isAppearanceLightNavigationBars)
            }

            settings = AppSettings(theme = ThemeChoice.Dark)
            shadowOf(Looper.getMainLooper()).idle()
            scenario.onActivity { activity ->
                val controller = controllerOf(activity)
                assertFalse("Dark theme restores light status icons", controller.isAppearanceLightStatusBars)
                assertFalse("Dark theme restores light nav icons", controller.isAppearanceLightNavigationBars)
            }
        }
    }

    @Test
    @Config(qualifiers = "notnight")
    fun pickingDarkOnALightPhoneTurnsStatusAndNavigationBarIconsLightAndLightRestoresDark() {
        var settings by mutableStateOf(AppSettings(theme = ThemeChoice.System))
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    AppTheme(settings, onDarkChange = { activity.applyAppSystemBars(it) }) {
                        Spacer(Modifier.fillMaxSize())
                    }
                }
            }
            shadowOf(Looper.getMainLooper()).idle()
            scenario.onActivity { activity ->
                val controller = controllerOf(activity)
                assertTrue("System theme on a light phone uses dark status icons", controller.isAppearanceLightStatusBars)
                assertTrue("System theme on a light phone uses dark nav icons", controller.isAppearanceLightNavigationBars)
            }

            settings = AppSettings(theme = ThemeChoice.Dark)
            shadowOf(Looper.getMainLooper()).idle()
            scenario.onActivity { activity ->
                val controller = controllerOf(activity)
                assertFalse("Dark theme on a light phone must set light status icons", controller.isAppearanceLightStatusBars)
                assertFalse("Dark theme on a light phone must set light nav icons", controller.isAppearanceLightNavigationBars)
            }

            settings = AppSettings(theme = ThemeChoice.Light)
            shadowOf(Looper.getMainLooper()).idle()
            scenario.onActivity { activity ->
                val controller = controllerOf(activity)
                assertTrue("Light theme restores dark status icons", controller.isAppearanceLightStatusBars)
                assertTrue("Light theme restores dark nav icons", controller.isAppearanceLightNavigationBars)
            }
        }
    }

    @Test
    @Config(qualifiers = "night")
    fun startupEnableEdgeToEdgeFollowsPhoneUntilLoadedSettingsOverrideToLight() {
        var settings by mutableStateOf<AppSettings?>(null)
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.enableEdgeToEdge()
                activity.setContent {
                    AppTheme(settings, onDarkChange = { activity.applyAppSystemBars(it) }) {
                        Spacer(Modifier.fillMaxSize())
                    }
                }
            }
            shadowOf(Looper.getMainLooper()).idle()
            scenario.onActivity { activity ->
                val controller = controllerOf(activity)
                assertFalse("Unloaded settings on a night phone keep light status icons", controller.isAppearanceLightStatusBars)
                assertFalse("Unloaded settings on a night phone keep light nav icons", controller.isAppearanceLightNavigationBars)
            }

            settings = AppSettings(theme = ThemeChoice.Light)
            shadowOf(Looper.getMainLooper()).idle()
            scenario.onActivity { activity ->
                val controller = controllerOf(activity)
                assertTrue("Loaded Light settings turn status icons dark", controller.isAppearanceLightStatusBars)
                assertTrue("Loaded Light settings turn nav icons dark", controller.isAppearanceLightNavigationBars)
            }
        }
    }
}
