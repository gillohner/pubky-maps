package to.pubky.maps.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until

/** The app's package, as the release build installs it. */
internal const val PACKAGE = "to.pubky.maps"

/** How long a wait for a control or a page takes at most. */
internal const val WAIT_MS = 15_000L

/**
 * The latest "map drawn" line already in logcat before a cold start, so [waitForMapDrawn] matches
 * only a newer start without clearing logcat (`logcat -c` would erase an earlier test's ANR or
 * app logs before the end-of-run check reads them). The app writes "map drawn" and reports itself
 * fully drawn in one step, so Android's "Fully drawn" line says the same: either counts, because
 * logcat drops single lines while the emulator's GPS service floods it.
 */
internal fun MacrobenchmarkScope.lastMapDrawnLine(): String? =
    device
        .executeShellCommand("logcat -d -s $MAP_LOG_TAG:I $FULLY_DRAWN_LOG_TAG:I")
        .lineSequence()
        .lastOrNull { MAP_DRAWN in it || FULLY_DRAWN in it }

/** Starts the app cold from the launcher until the map has drawn its first whole view. */
internal fun MacrobenchmarkScope.startUntilMapDrawn() {
    pressHome()
    val before = lastMapDrawnLine()
    startActivityAndWait()
    waitForMapDrawn(afterLine = before)
}

/** The node [selector] finds within [timeoutMs]; fails with [failure] when none shows. */
internal fun MacrobenchmarkScope.waitFor(
    selector: BySelector,
    failure: String,
    timeoutMs: Long = WAIT_MS,
): UiObject2 = checkNotNull(device.wait(Until.findObject(selector), timeoutMs)) { failure }

/**
 * The control or text labelled [label] (its text, or the label a screen reader says) within
 * [timeoutMs]; fails with [failure] when none shows. Icon buttons and the search bar have only the
 * label, buttons with words only the text.
 */
internal fun MacrobenchmarkScope.waitForLabel(
    label: String,
    failure: String,
    timeoutMs: Long = WAIT_MS,
): UiObject2 {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (true) {
        (device.findObject(By.desc(label)) ?: device.findObject(By.text(label)))?.let { return it }
        check(System.currentTimeMillis() < deadline) { failure }
        Thread.sleep(LABEL_POLL_MS)
    }
}

/**
 * Taps the control labelled [label] once it shows within [timeoutMs]; fails with [failure] when none
 * shows. A control found and then redrawn before the tap (the route sheet recomposes as its route
 * comes in) is found again and tapped.
 */
internal fun MacrobenchmarkScope.tapLabel(
    label: String,
    failure: String,
    timeoutMs: Long = WAIT_MS,
) {
    repeat(STALE_TRIES) {
        try {
            waitForLabel(label, failure, timeoutMs).click()
            return
        } catch (_: StaleObjectException) {
            Thread.sleep(LABEL_POLL_MS)
        }
    }
    error("\"$label\" was redrawn under each of $STALE_TRIES taps")
}

/**
 * Waits for a "map drawn" line (`MapDrawnReport.kt`) newer than [afterLine], logged when the map
 * has drawn its first whole view: the style, the tiles and the labels, the whole of the start. The
 * app reports itself fully drawn right after it.
 */
internal fun MacrobenchmarkScope.waitForMapDrawn(afterLine: String? = null) {
    val deadline = System.currentTimeMillis() + MAP_DRAWN_WAIT_MS
    while (System.currentTimeMillis() < deadline) {
        val last = lastMapDrawnLine()
        if (last != null && last != afterLine) return
        Thread.sleep(POLL_MS)
    }
    error("the map did not draw within ${MAP_DRAWN_WAIT_MS / 1000} s (no \"$MAP_DRAWN\" or \"$FULLY_DRAWN\" line)")
}

// MapDrawnReport.kt: MAP_LOG_TAG and the start of MAP_DRAWN_LINE.
private const val MAP_LOG_TAG = "PubkyMapsMap"
private const val MAP_DRAWN = "map drawn"

// Android's own line for Activity.reportFullyDrawn, which only MapDrawnReport.kt calls.
private const val FULLY_DRAWN_LOG_TAG = "ActivityTaskManager"
private const val FULLY_DRAWN = "Fully drawn $PACKAGE/"

// The CI emulator draws with a software GPU (SwiftShader can stall nearly 30 s on a frame) and
// fetches the style and tiles over adb reverse.
private const val MAP_DRAWN_WAIT_MS = 90_000L
private const val POLL_MS = 500L
private const val LABEL_POLL_MS = 250L
private const val STALE_TRIES = 3
