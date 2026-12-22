package to.pubky.maps.baselineprofile

import androidx.benchmark.ExperimentalBenchmarkConfigApi
import androidx.benchmark.ExperimentalConfig
import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.benchmark.perfetto.ExperimentalPerfettoCaptureApi
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * How long a cold start of the release app takes, without and with its Baseline Profile: the time
 * to its first frame (`timeToInitialDisplayMs`) and until the map has drawn its first whole view
 * (`timeToFullDisplayMs`, the app reports itself fully drawn then).
 *
 * [startWithoutProfile] runs the app's code interpreted and compiled just in time, as the first
 * starts after an install from GitHub do before Android has compiled the profile;
 * [startWithBaselineProfile] has the profile compiled ahead of time, as after an app store install
 * or once ProfileInstaller's profile was compiled. It fails when the APK ships no profile.
 *
 * Run on the CI emulator by `.github/workflows/baseline-profile.yml`
 * (`./gradlew :baselineprofile:connectedDirectBenchmarkReleaseAndroidTest`), on the `benchmarkRelease`
 * build: shrunk as the release, signed with the debug key. The tiles come over the network, so the
 * fully drawn time also holds the servers' answers. Each start is traced in [startupTraceConfig],
 * so every start is read.
 */
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun startWithoutProfile() = start(CompilationMode.None())

    @Test
    fun startWithBaselineProfile() = start(CompilationMode.Partial(BaselineProfileMode.Require))

    // Macrobenchmark marks a trace config of the test's own as experimental.
    @OptIn(ExperimentalBenchmarkConfigApi::class, ExperimentalPerfettoCaptureApi::class)
    private fun start(compilation: CompilationMode) {
        var beforeStart: String? = null
        rule.measureRepeated(
            packageName = PACKAGE,
            metrics = listOf(StartupTimingMetric()),
            compilationMode = compilation,
            startupMode = StartupMode.COLD,
            iterations = ITERATIONS,
            experimentalConfig = ExperimentalConfig(perfettoConfig = startupTraceConfig),
            setupBlock = {
                pressHome()
                beforeStart = lastMapDrawnLine()
            },
        ) {
            startActivityAndWait()
            waitForMapDrawn(afterLine = beforeStart)
            // The fully drawn time ends with the frame the app's window draws after its report
            // (MapDrawnReport.kt), which has to be in the trace; the line can be read before it.
            Thread.sleep(FRAME_AFTER_REPORT_MS)
        }
    }

    private companion object {
        // Ten cold starts each, about four minutes a test on the CI emulator (run 49154274941).
        const val ITERATIONS = 10
        const val FRAME_AFTER_REPORT_MS = 1_000L
    }
}
