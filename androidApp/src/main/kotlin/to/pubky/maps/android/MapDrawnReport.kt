package to.pubky.maps.android

import android.app.Activity
import android.util.Log

/**
 * The map's first whole view is the start's "fully drawn" time (logcat "Fully drawn"), which the
 * emulator smoke test holds to a budget. The app's own line comes first, so a start whose "Fully
 * drawn" never comes says whether the app reported its map (`scripts/ci/start_time.py` reads it).
 */
internal fun Activity.reportMapDrawn() {
    Log.i(MAP_LOG_TAG, MAP_DRAWN_LINE)
    reportFullyDrawn()
}

internal const val MAP_LOG_TAG = "PubkyMapsMap"

// scripts/ci/start_time.py matches "I PubkyMapsMap: map drawn" (info, this tag, this start).
internal const val MAP_DRAWN_LINE = "map drawn: its first whole view, reporting it fully drawn"
