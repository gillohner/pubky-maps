package to.pubky.maps.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Base64
import java.io.File

/**
 * The frame timing build only (`benchmarkRelease`, never published). The benchmark
 * (`:baselineprofile`, `FrameTimingBenchmark`) sends one broadcast before it starts the app, with
 * the files the emulator tests push into the debug build with `run-as`, each as an intent extra in
 * URL-safe Base64:
 *
 * - `settings`: `files/datastore/settings.json`, the server lists that point at the fixture servers;
 * - `mapView`: `no_backup/map-view.json`, where the map opens.
 *
 * The benchmark then stops the process, so the next start reads them. The result code tells the
 * sender that both were written.
 */
class BenchmarkSetupReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        val settings = intent.getStringExtra(EXTRA_SETTINGS)
        val mapView = intent.getStringExtra(EXTRA_MAP_VIEW)
        if (settings == null || mapView == null) {
            resultCode = RESULT_MISSING_EXTRA
            return
        }
        write(File(context.filesDir, "datastore/settings.json"), settings)
        write(File(context.noBackupFilesDir, "map-view.json"), mapView)
        // What an earlier run looked up: every run starts with the same empty lists.
        File(context.noBackupFilesDir, "recent-searches.json").delete()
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
        const val EXTRA_SETTINGS = "settings"
        const val EXTRA_MAP_VIEW = "mapView"
        const val RESULT_WRITTEN = 1
        const val RESULT_MISSING_EXTRA = 2
    }
}
