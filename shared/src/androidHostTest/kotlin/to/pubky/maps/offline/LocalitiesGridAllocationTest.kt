package to.pubky.maps.offline

import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertTrue

class LocalitiesGridAllocationTest {
    @Test
    fun iteratingGridCellsAllocatesNothingPerLabel() {
        val bean = ManagementFactory.getThreadMXBean() as? ThreadMXBean
        assertTrue(bean != null && bean.isThreadAllocatedMemorySupported, "JVM ThreadMXBean allocation tracking required")
        bean.isThreadAllocatedMemoryEnabled = true

        // Warm up JIT/classloading and allocation tracking before measuring.
        var sink = 0
        repeat(20) {
            Localities.forEachCell(47.37, 8.54, 12_000.0) { row, column ->
                sink += row + column
            }
            Localities.forEachCell(89.5, 179.99, 12_000.0) { row, column ->
                sink += row + column
            }
        }
        val warmup = bean.currentThreadAllocatedBytes
        assertTrue(warmup >= 0L, "currentThreadAllocatedBytes unsupported on this thread: $warmup")

        val before = bean.currentThreadAllocatedBytes
        repeat(100) {
            Localities.forEachCell(47.37, 8.54, 12_000.0) { row, column ->
                sink += row + column
            }
            Localities.forEachCell(89.5, 179.99, 12_000.0) { row, column ->
                sink += row + column
            }
        }
        val allocated = bean.currentThreadAllocatedBytes - before
        assertTrue(sink != 0)
        // Tolerate at most tiny one-off measurement noise; per-label list/set allocations use ~9 MB here.
        assertTrue(allocated <= 1_024L, "forEachCell should not allocate lists/sets per label; allocated $allocated bytes")
    }
}
