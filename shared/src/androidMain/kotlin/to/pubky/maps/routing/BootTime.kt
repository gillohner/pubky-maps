package to.pubky.maps.routing

import android.os.SystemClock
import kotlin.time.AbstractLongTimeSource
import kotlin.time.DurationUnit

/**
 * The time since boot with sleep included (`SystemClock.elapsedRealtimeNanos`, as a fix's own age is
 * measured): the seconds between two positions on a saved route, also while the phone slept in a
 * pocket through a tunnel. `System.nanoTime`, Kotlin's monotonic time, stops in deep sleep.
 */
internal object BootTime : AbstractLongTimeSource(DurationUnit.NANOSECONDS) {
    override fun read(): Long = SystemClock.elapsedRealtimeNanos()
}
