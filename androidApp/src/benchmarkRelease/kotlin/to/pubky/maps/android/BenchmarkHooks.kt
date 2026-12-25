package to.pubky.maps.android

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import to.pubky.maps.config.rewriteBuiltInSatelliteUrl
import to.pubky.maps.map.MapRenderStats
import java.io.File

internal const val BENCHMARK_STATS_FILE = "benchmark-stats.flag"
internal const val BENCHMARK_SATELLITE_FILE = "benchmark-satellite.json"

private fun readSatelliteOrigin(context: Context): String? {
    val file = File(context.noBackupFilesDir, BENCHMARK_SATELLITE_FILE)
    if (!file.isFile) return null
    val json = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return null
    return json.optString("origin").takeIf { it.isNotEmpty() }
}

internal fun benchmarkSatelliteRewrite(context: Context): ((String) -> String?)? {
    val origin = lazy { readSatelliteOrigin(context) }
    // Only intercept when BenchmarkSetupReceiver armed the Satellite fixture; StartupBenchmark stays untouched.
    return { url -> origin.value?.let { rewriteBuiltInSatelliteUrl(url, it) } }
}

internal fun benchmarkMapRenderStats(context: Context): ((MapRenderStats) -> Unit)? {
    if (!File(context.noBackupFilesDir, BENCHMARK_STATS_FILE).isFile) return null
    return BenchmarkRenderTracker::record
}

/** Collects MapLibre frame stats and live raster layer counts per measured benchmark iteration. */
internal object BenchmarkRenderTracker {
    private val lock = Any()
    private var rasterLayers = 0
    private var maxRasterLayers = 0
    private val encodingMicros = ArrayList<Long>()
    private val renderingMicros = ArrayList<Long>()
    private val drawCalls = ArrayList<Long>()
    private val totalDrawCalls = ArrayList<Long>()

    fun record(stats: MapRenderStats) {
        synchronized(lock) {
            rasterLayers = stats.rasterLayers
            if (stats.rasterLayers > maxRasterLayers) maxRasterLayers = stats.rasterLayers
            if (stats.renderingMicros >= 0L) {
                encodingMicros.add(stats.encodingMicros)
                renderingMicros.add(stats.renderingMicros)
                drawCalls.add(stats.drawCalls)
                totalDrawCalls.add(stats.totalDrawCalls)
            }
        }
    }

    fun mark(): String =
        synchronized(lock) {
            encodingMicros.clear()
            renderingMicros.clear()
            drawCalls.clear()
            totalDrawCalls.clear()
            maxRasterLayers = rasterLayers
            JSONObject().put("rasterLayers", rasterLayers).toString()
        }

    fun dumpJson(): String =
        synchronized(lock) {
            val payload =
                JSONObject()
                    .put("rasterLayers", rasterLayers)
                    .put("maxRasterLayers", maxRasterLayers)
                    .put("frames", renderingMicros.size)
                    .put("renderMs", JSONArray(renderingMicros.map { it / 1000.0 }))
                    .put("encodeMs", JSONArray(encodingMicros.map { it / 1000.0 }))
                    .put("drawCalls", JSONArray(drawCalls))
                    .put("totalDrawCalls", JSONArray(totalDrawCalls))
            encodingMicros.clear()
            renderingMicros.clear()
            drawCalls.clear()
            totalDrawCalls.clear()
            payload.toString()
        }
}
