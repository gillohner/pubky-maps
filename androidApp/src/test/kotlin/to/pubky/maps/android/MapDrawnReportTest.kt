package to.pubky.maps.android

import android.app.Activity
import android.util.Log
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLog

/**
 * The map's first whole view logs the app's own line, which the emulator smoke test reads when
 * Android's "Fully drawn" line does not come (`scripts/ci/start_time.py`), and reports the activity
 * fully drawn, then asks the window for the frame that ends the fully drawn time in a startup trace.
 */
@RunWith(RobolectricTestRunner::class)
class MapDrawnReportTest {
    @Test
    fun theMapDrawnLogsTheAppsLineAndReportsFullyDrawn() {
        ShadowLog.clear()
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val window = shadowOf(activity.window.decorView)
        window.clearWasInvalidated()

        activity.reportMapDrawn()

        val lines = ShadowLog.getLogsForTag(MAP_LOG_TAG).map { "${it.type} ${it.msg}" }
        assertEquals(listOf("${Log.INFO} $MAP_DRAWN_LINE"), lines)
        // start_time.py matches "I PubkyMapsMap: map drawn": info, this tag, this start.
        assertEquals("PubkyMapsMap", MAP_LOG_TAG)
        assertTrue("$MAP_DRAWN_LINE does not start as start_time.py reads it", MAP_DRAWN_LINE.startsWith("map drawn"))
        assertTrue("not reported fully drawn", shadowOf(activity).reportFullyDrawn)
        // A startup trace ends the fully drawn time with the window's next frame.
        assertTrue("the window was not asked for a frame after the report", window.wasInvalidated())
    }
}
