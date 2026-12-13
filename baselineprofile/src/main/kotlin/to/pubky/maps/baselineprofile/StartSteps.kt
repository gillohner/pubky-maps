package to.pubky.maps.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

/** The app's package, as the release build installs it. */
internal const val PACKAGE = "to.pubky.maps"

/** Clears logcat, so only the next start's "map drawn" line counts in [waitForMapDrawn]. */
internal fun MacrobenchmarkScope.clearLog() {
    device.executeShellCommand("logcat -c")
}

internal fun MacrobenchmarkScope.waitFor(
    selector: BySelector,
    failure: String,
): UiObject2 = checkNotNull(device.wait(Until.findObject(selector), WAIT_MS)) { failure }

/**
 * Waits for the app's "map drawn" line (`MapDrawnReport.kt`), logged when the map has drawn its
 * first whole view: the style, the tiles and the labels, the whole of the start. The app reports
 * itself fully drawn right after it.
 */
internal fun MacrobenchmarkScope.waitForMapDrawn() {
    val deadline = System.currentTimeMillis() + MAP_DRAWN_WAIT_MS
    while (System.currentTimeMillis() < deadline) {
        if (device.executeShellCommand("logcat -d -s $MAP_LOG_TAG:I").contains(MAP_DRAWN)) return
        Thread.sleep(POLL_MS)
    }
    error("the map did not draw within ${MAP_DRAWN_WAIT_MS / 1000} s (no \"$MAP_DRAWN\" line from $MAP_LOG_TAG)")
}

// MapDrawnReport.kt: MAP_LOG_TAG and the start of MAP_DRAWN_LINE.
private const val MAP_LOG_TAG = "PubkyMapsMap"
private const val MAP_DRAWN = "map drawn"

// The CI emulator draws with a software GPU and fetches the style and tiles over the network.
private const val MAP_DRAWN_WAIT_MS = 60_000L
private const val WAIT_MS = 15_000L
private const val POLL_MS = 500L
