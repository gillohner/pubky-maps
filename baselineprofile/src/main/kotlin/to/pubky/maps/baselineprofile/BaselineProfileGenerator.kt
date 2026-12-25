package to.pubky.maps.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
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
     * The same start, then You -> Settings opened and closed: the Baseline Profile only, as the
     * startup profile should hold only what runs before the map has drawn.
     */
    @Test
    fun settings() =
        rule.collect(packageName = PACKAGE) {
            startUntilMapDrawn()
            // "You" or "You, update ready".
            waitFor(By.descStartsWith("You"), "no You button").click()
            waitFor(By.descStartsWith("Settings"), "You did not open").click()
            waitFor(By.text("What is stored online"), "Settings did not open")
            device.pressBack()
            waitFor(By.text("You"), "back from Settings did not return to You")
            device.pressBack()
            waitFor(By.desc("Show my location"), "back from You did not return to the map")
        }

    /**
     * The same start, then search opened and closed: the bar growing into the search page, its grid
     * of kinds of place and its list, which every search starts with. Nothing is typed, so no server
     * is asked. The Baseline Profile only.
     */
    @Test
    fun search() =
        rule.collect(packageName = PACKAGE) {
            startUntilMapDrawn()
            waitForLabel("Search", "no search bar").click()
            waitFor(By.text("Restaurants"), "the search page did not open on its grid")
            // The first Back closes the keyboard, the next one search.
            val map = By.desc("Show my location")
            var presses = 0
            do {
                check(presses++ < BACK_PRESSES) { "back from search did not return to the map" }
                device.pressBack()
            } while (!device.wait(Until.hasObject(map), BACK_WAIT_MS))
        }

    private companion object {
        /** One Back for the keyboard, one for search, one to spare. */
        const val BACK_PRESSES = 3
        const val BACK_WAIT_MS = 3_000L
    }
}
