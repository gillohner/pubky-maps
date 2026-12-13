package to.pubky.maps.baselineprofile

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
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
 * fully drawn time also holds the servers' answers.
 */
@RunWith(AndroidJUnit4::class)
class StartupBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    @Test
    fun startWithoutProfile() = start(CompilationMode.None())

    @Test
    fun startWithBaselineProfile() = start(CompilationMode.Partial(BaselineProfileMode.Require))

    private fun start(compilation: CompilationMode) =
        rule.measureRepeated(
            packageName = PACKAGE,
            metrics = listOf(StartupTimingMetric()),
            compilationMode = compilation,
            startupMode = StartupMode.COLD,
            iterations = ITERATIONS,
            setupBlock = {
                pressHome()
                clearLog()
            },
        ) {
            startActivityAndWait()
            waitForMapDrawn()
            // The fully drawn time ends with the first frame the RenderThread draws after the app's
            // report, which has to be in the trace. The emulator's software GPU had not drawn it
            // 0.2 s after the "map drawn" line, when the iteration ended (baseline-profile run
            // 49145844690: "No RT frame slice ... after reportFullyDrawn").
            Thread.sleep(FRAME_AFTER_REPORT_MS)
        }

    private companion object {
        // Ten cold starts each keep the median steady on the emulator, in about two minutes a test.
        const val ITERATIONS = 10
        const val FRAME_AFTER_REPORT_MS = 2_000L
    }
}
