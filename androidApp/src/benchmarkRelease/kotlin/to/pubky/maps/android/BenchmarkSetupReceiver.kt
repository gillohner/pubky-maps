package to.pubky.maps.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Base64
import org.json.JSONObject
import java.io.File

/**
 * The frame timing build only (`benchmarkRelease`, never published). The benchmark
 * (`:baselineprofile`, `FrameTimingBenchmark`) sends one broadcast before it starts the app, with
 * the files the emulator tests push into the debug build with `run-as`, each as an intent extra in
 * URL-safe Base64:
 *
 * - `settings`: `files/datastore/settings.json`, the server lists that point at the fixture servers;
 * - `mapView`: `no_backup/map-view.json`, where the map opens.
 * - `satelliteOrigin` (optional): local fixture URL prefix behind built-in Satellite entries;
 *
 * Also handles `BENCHMARK_MARK` and `BENCHMARK_DUMP` broadcasts to read MapLibre render statistics
 * for each measured benchmark iteration.
 *
 * The benchmark then stops the process, so the next start reads them. The result code tells the
 * sender that both were written.
 */
class BenchmarkSetupReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        when (intent.action) {
            ACTION_MARK -> {
                resultCode = RESULT_WRITTEN
                resultData = Base64.encodeToString(BenchmarkRenderTracker.mark().toByteArray(), Base64.NO_WRAP)
                return
            }

            ACTION_DUMP -> {
                resultCode = RESULT_WRITTEN
                resultData = Base64.encodeToString(BenchmarkRenderTracker.dumpJson().toByteArray(), Base64.NO_WRAP)
                return
            }
        }
        val settings = intent.getStringExtra(EXTRA_SETTINGS)
        val mapView = intent.getStringExtra(EXTRA_MAP_VIEW)
        if (settings == null || mapView == null) {
            resultCode = RESULT_MISSING_EXTRA
            return
        }
        write(File(context.filesDir, "datastore/settings.json"), settings)
        write(File(context.noBackupFilesDir, "map-view.json"), mapView)
        // What an earlier run looked up, and the route it left open: every run starts with the same empty map.
        File(context.noBackupFilesDir, "recent-searches.json").delete()
        File(context.noBackupFilesDir, "last-route.json").delete()
        val statsFlag = File(context.noBackupFilesDir, BENCHMARK_STATS_FILE)
        statsFlag.parentFile?.mkdirs()
        statsFlag.writeText("1")
        val satelliteFile = File(context.noBackupFilesDir, BENCHMARK_SATELLITE_FILE)
        val satelliteOrigin = intent.getStringExtra(EXTRA_SATELLITE_ORIGIN)
        if (satelliteOrigin.isNullOrEmpty()) {
            satelliteFile.delete()
        } else {
            satelliteFile.writeText(JSONObject().put("origin", satelliteOrigin).toString())
        }
        resultCode = RESULT_WRITTEN
    }

    private fun write(
        file: File,
        base64: String,
    ) {
        file.parentFile?.mkdirs()
        file.writeBytes(Base64.decode(base64, Base64.URL_SAFE))
    }

    private companion object {
        const val ACTION_MARK = "to.pubky.maps.BENCHMARK_MARK"
        const val ACTION_DUMP = "to.pubky.maps.BENCHMARK_DUMP"
        const val EXTRA_SETTINGS = "settings"
        const val EXTRA_MAP_VIEW = "mapView"
        const val EXTRA_SATELLITE_ORIGIN = "satelliteOrigin"
        const val RESULT_WRITTEN = 1
        const val RESULT_MISSING_EXTRA = 2
    }
}
