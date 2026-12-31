package to.pubky.maps.routing

import com.sun.management.ThreadMXBean
import to.pubky.maps.links.GeoPoint
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class SavedLineLocatorAllocationTest {
    private fun at(
        north: Double,
        east: Double = 0.0,
    ) = GeoPoint(47.0 + north / 111_195.0, 8.0 + east / 75_836.0)

    @Test
    fun locateDoesNotAllocatePerWindowSegment() {
        val bean = ManagementFactory.getThreadMXBean() as? ThreadMXBean
        assertTrue(bean != null && bean.isThreadAllocatedMemorySupported, "JVM ThreadMXBean allocation tracking required")
        bean.isThreadAllocatedMemoryEnabled = true

        // 15,000 points spaced ~0.2 m apart (3,000 m total) so a 230 m window inspects ~1,150 segments.
        val line = List(15_000) { i -> at(i * 0.2, (i % 2) * 0.1) }
        val route = buildLineOnlyRoute(line, TravelMode.Car)
        val time = TestTimeSource()
        val locator = SavedLineLocator(route, startMark = time.markNow())

        var north = 0.0
        repeat(5) {
            time += 20.seconds
            north += 50.0
            assertTrue(assertNotNull(locator.locate(at(north, 2.0), 5.0, time.markNow())).onLine)
        }
        val warmup = bean.currentThreadAllocatedBytes
        assertTrue(warmup >= 0L, "currentThreadAllocatedBytes unsupported on this thread: $warmup")

        val fixes = 20
        val segmentsBefore = locator.segmentsLooked
        val before = bean.currentThreadAllocatedBytes
        repeat(fixes) {
            time += 20.seconds
            north += 100.0
            val fix = assertNotNull(locator.locate(at(north, 2.0), 5.0, time.markNow()))
            assertTrue(fix.onLine)
        }
        val allocated = bean.currentThreadAllocatedBytes - before
        val segments = locator.segmentsLooked - segmentsBefore
        assertTrue(segments > fixes * 500L, "Expected >500 segments/fix in wide window, saw $segments")
        // Fixed per-fix return objects only (SavedLineFix + RouteProgress + ~3 small helpers); ArrayList/WindowPlace used ~3.8 MB.
        assertTrue(
            allocated <= fixes * 1_024L,
            "locate should not allocate per segment ($segments segments); allocated $allocated bytes",
        )
    }
}
