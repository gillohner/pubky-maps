package to.pubky.maps.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The app's Baseline Profile and startup profile. Android compiles the classes and methods in the
 * Baseline Profile ahead of time, so the first starts after an install or an update do not run them
 * interpreted; R8 puts the classes of the startup profile first in the APK's dex files, so a start
 * reads fewer pages of them.
 *
 * Run on a connected emulator by `.github/workflows/baseline-profile.yml`
 * (`./gradlew :androidApp:generateDirectReleaseBaselineProfile`), which writes both into
 * `androidApp/src/directRelease/generated/baselineProfiles/`.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    /** A cold start until the map has drawn its first whole view: both profiles. */
    @Test
    fun start() =
        rule.collect(packageName = PACKAGE, includeInStartupProfile = true) {
            startUntilMapDrawn()
        }

    /**
     * The same start, then Settings opened and closed: the Baseline Profile only, as the startup
     * profile should hold only what runs before the map has drawn.
     */
    @Test
    fun settings() =
        rule.collect(packageName = PACKAGE) {
            startUntilMapDrawn()
            // "Settings" or "Settings, update ready".
            waitFor(By.descStartsWith("Settings"), "no Settings button").click()
            waitFor(By.text("What is stored online"), "Settings did not open")
            device.pressBack()
            waitFor(By.desc("Show my location"), "back from Settings did not return to the map")
        }

    private fun MacrobenchmarkScope.startUntilMapDrawn() {
        pressHome()
        clearLog()
        startActivityAndWait()
        waitForMapDrawn()
    }
}
