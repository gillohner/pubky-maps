package to.pubky.maps.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The app's Baseline Profile and startup profile: the classes and methods a cold start runs until
 * the map has drawn its first whole view, then opening Settings and going back to the map. Android
 * compiles them ahead of time, so a start after an install or an update does not run them
 * interpreted; R8 puts the startup classes first in the APK's dex files.
 *
 * Run on a connected emulator by `.github/workflows/baseline-profile.yml`
 * (`./gradlew :androidApp:generateDirectReleaseBaselineProfile`), which writes
 * `androidApp/src/directRelease/generated/baselineProfiles/`.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun start() =
        rule.collect(packageName = PACKAGE, includeInStartupProfile = true) {
            pressHome()
            // Only this start's "map drawn" line counts.
            device.executeShellCommand("logcat -c")
            startActivityAndWait()
            waitForMapDrawn()
            // "Settings" or "Settings, update ready".
            waitFor(By.descStartsWith("Settings"), "no Settings button").click()
            waitFor(By.text("What is stored online"), "Settings did not open")
            device.pressBack()
            waitFor(By.desc("Show my location"), "back from Settings did not return to the map")
        }

    private fun MacrobenchmarkScope.waitFor(
        selector: BySelector,
        failure: String,
    ): UiObject2 = checkNotNull(device.wait(Until.findObject(selector), WAIT_MS)) { failure }

    /**
     * Waits for the app's "map drawn" line (`MapDrawnReport.kt`), logged when the map has drawn its
     * first whole view: the style, the tiles and the labels, the whole of the start.
     */
    private fun MacrobenchmarkScope.waitForMapDrawn() {
        val deadline = System.currentTimeMillis() + MAP_DRAWN_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            if (device.executeShellCommand("logcat -d -s $MAP_LOG_TAG:I").contains(MAP_DRAWN)) return
            Thread.sleep(POLL_MS)
        }
        error("the map did not draw within ${MAP_DRAWN_WAIT_MS / 1000} s (no \"$MAP_DRAWN\" line from $MAP_LOG_TAG)")
    }

    private companion object {
        const val PACKAGE = "to.pubky.maps"

        // MapDrawnReport.kt: MAP_LOG_TAG and the start of MAP_DRAWN_LINE.
        const val MAP_LOG_TAG = "PubkyMapsMap"
        const val MAP_DRAWN = "map drawn"

        // The CI emulator draws with a software GPU and fetches the style and tiles over the network.
        const val MAP_DRAWN_WAIT_MS = 60_000L
        const val WAIT_MS = 15_000L
        const val POLL_MS = 500L
    }
}
