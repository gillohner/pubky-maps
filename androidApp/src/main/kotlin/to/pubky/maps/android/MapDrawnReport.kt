package to.pubky.maps.android

import android.app.Activity
import android.util.Log

/**
 * The map's first whole view is the start's "fully drawn" time (logcat "Fully drawn"), which the
 * emulator smoke test holds to a budget. The app's own line comes first, so a start whose "Fully
 * drawn" never comes says whether the app reported its map (`scripts/ci/start_time.py` reads it).
 * Then the window draws one more frame, which ends the fully drawn time in a startup trace.
 */
internal fun Activity.reportMapDrawn() {
    Log.i(MAP_LOG_TAG, MAP_DRAWN_LINE)
    reportFullyDrawn()
    // Startup tracing (the startup benchmark's StartupTimingMetric) ends the fully drawn time with
    // the window's next frame after the report. MapLibre draws the map on its own thread, so a
    // window with the map at rest draws no frame and the time could not be read; this asks for one.
    window.decorView.invalidate()
}

internal const val MAP_LOG_TAG = "PubkyMapsMap"

// scripts/ci/start_time.py matches "I PubkyMapsMap: map drawn" (info, this tag, this start).
internal const val MAP_DRAWN_LINE = "map drawn: its first whole view, reporting it fully drawn"
