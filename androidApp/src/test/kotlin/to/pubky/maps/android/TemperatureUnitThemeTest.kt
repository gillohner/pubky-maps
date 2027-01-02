package to.pubky.maps.android

import android.content.res.Configuration
import android.os.LocaleList
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.AppTheme
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.TemperatureUnit
import to.pubky.maps.ui.currentTemperatureUnit
import java.util.Locale

/**
 * The app's theme gives every screen the phone's temperature unit (the Foraging sheet's weather reads
 * it): these fail when `AppTheme` stops passing it and every phone gets °C.
 */
@RunWith(RobolectricTestRunner::class)
class TemperatureUnitThemeTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    @Config(qualifiers = "en-rUS")
    fun aPhoneInTheUsGetsFahrenheit() {
        var active: TemperatureUnit? = null
        compose.setContent {
            AppTheme(AppSettings(), onDarkChange = {}) { active = currentTemperatureUnit }
        }
        compose.waitForIdle()
        assertEquals(TemperatureUnit.Fahrenheit, active)
    }

    @Test
    fun theTemperaturePreferenceInTheLocaleWinsOverTheRegion() {
        var locale by mutableStateOf(Locale.GERMANY)
        var active: TemperatureUnit? = null
        compose.setContent {
            val configuration = Configuration(LocalConfiguration.current).apply { setLocales(LocaleList(locale)) }
            CompositionLocalProvider(LocalConfiguration provides configuration) {
                AppTheme(AppSettings(), onDarkChange = {}) { active = currentTemperatureUnit }
            }
        }
        compose.waitForIdle()
        assertEquals(TemperatureUnit.Celsius, active)

        // Android 14's Regional preferences > Temperature, as it writes °F into the locale. The app
        // recreates its Activity then; changing the locale in place checks that `remember(locale)` follows.
        locale = Locale.forLanguageTag("de-DE-u-mu-fahrenhe")
        compose.waitForIdle()
        assertEquals(TemperatureUnit.Fahrenheit, active)
    }
}
