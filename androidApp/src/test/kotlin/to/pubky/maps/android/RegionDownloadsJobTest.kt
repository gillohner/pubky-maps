package to.pubky.maps.android

import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.os.PersistableBundle
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import to.pubky.maps.offline.regions.DownloadPhase
import to.pubky.maps.offline.regions.RegionDownload
import to.pubky.maps.offline.regions.RegionsState
import to.pubky.maps.offline.regions.WaitReason
import kotlin.time.Duration.Companion.milliseconds

/**
 * The job that goes on with region downloads with the app closed: kept while downloads wait, for
 * the network they need, and gone when none waits.
 */
@RunWith(RobolectricTestRunner::class)
// A plain application: the app's own (PubkyMapsApplication) follows its own downloads from onCreate,
// on another thread, and would schedule or cancel the same job while a test looks at it.
@Config(application = Application::class)
class RegionDownloadsJobTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val jobs = context.getSystemService(JobScheduler::class.java)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @After
    fun stop() = scope.cancel()

    private fun download(
        id: String,
        phase: DownloadPhase,
        metered: Boolean = false,
    ) = RegionDownload(RegionFixtures.pack(id), phase, 0, auto = false, meteredAllowed = metered)

    private fun state(vararg downloads: RegionDownload) = RegionsState(loaded = true, downloads = downloads.toList())

    private fun assertRequiredNetwork(
        job: JobInfo,
        unmetered: Boolean,
    ) {
        val networkType = if (unmetered) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
        val expected =
            JobInfo
                .Builder(REGION_DOWNLOADS_JOB_ID, ComponentName(context, RegionDownloadsJobService::class.java))
                .setRequiredNetworkType(networkType)
                .build()
                .requiredNetwork
        val network = requireNotNull(job.requiredNetwork)
        assertEquals(expected, network)
        assertTrue(network.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        assertEquals(unmetered, network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
        assertFalse(network.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING))
    }

    @Test
    fun asksForWifiUnlessADownloadMayUseMobileData() {
        assertNull(networkFor(RegionsState()))
        assertNull(networkFor(state()))
        // Paused or failed downloads wait for the user, not for a network.
        assertNull(
            networkFor(
                state(
                    download("austria", DownloadPhase.Paused, metered = true),
                    download("belgium", DownloadPhase.Failed("x"), metered = true),
                ),
            ),
        )
        assertEquals(
            JobInfo.NETWORK_TYPE_UNMETERED,
            networkFor(
                state(
                    download("austria", DownloadPhase.Paused, metered = true),
                    download("belgium", DownloadPhase.Waiting(WaitReason.WiFi)),
                ),
            ),
        )
        assertEquals(
            JobInfo.NETWORK_TYPE_ANY,
            networkFor(state(download("austria", DownloadPhase.Waiting(WaitReason.Connection), metered = true))),
        )
    }

    @Test
    fun keepsTheJobWhileDownloadsWait() {
        val downloads = MutableStateFlow(RegionsState())
        followRegionDownloads(context, downloads, scope)
        ShadowLooper.idleMainLooper()
        assertNull(jobs.getPendingJob(REGION_DOWNLOADS_JOB_ID))
        downloads.value = state(download("austria", DownloadPhase.Waiting(WaitReason.WiFi)))
        ShadowLooper.idleMainLooper()
        val job = requireNotNull(jobs.getPendingJob(REGION_DOWNLOADS_JOB_ID))
        assertTrue(job.isPersisted)
        assertEquals(JobInfo.BACKOFF_POLICY_EXPONENTIAL, job.backoffPolicy)
        assertEquals(60_000L, job.initialBackoffMillis)
        assertEquals(RegionDownloadsJobService::class.java.name, job.service.className)
        assertRequiredNetwork(job, unmetered = true)
        // "Download now": any network.
        downloads.value = state(download("austria", DownloadPhase.Downloading, metered = true))
        ShadowLooper.idleMainLooper()
        val meteredJob = requireNotNull(jobs.getPendingJob(REGION_DOWNLOADS_JOB_ID))
        assertRequiredNetwork(meteredJob, unmetered = false)
        downloads.value = state()
        ShadowLooper.idleMainLooper()
        assertNull(jobs.getPendingJob(REGION_DOWNLOADS_JOB_ID))
    }

    @Test
    fun keepsARunningJobWhenItsNetworkRequirementDidNotChange() {
        val running =
            JobInfo
                .Builder(REGION_DOWNLOADS_JOB_ID, ComponentName(context, RegionDownloadsJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setExtras(
                    PersistableBundle().apply {
                        putInt("network", JobInfo.NETWORK_TYPE_UNMETERED)
                        putString("run", "in-flight")
                    },
                ).build()
        jobs.schedule(running)

        val downloads = MutableStateFlow(state(download("austria", DownloadPhase.Waiting(WaitReason.WiFi))))
        followRegionDownloads(context, downloads, scope)
        ShadowLooper.idleMainLooper()
        assertEquals(
            "in-flight",
            requireNotNull(jobs.getPendingJob(REGION_DOWNLOADS_JOB_ID)).extras.getString("run"),
        )

        downloads.value = state(download("austria", DownloadPhase.Downloading))
        ShadowLooper.idleMainLooper()
        assertEquals(
            "in-flight",
            requireNotNull(jobs.getPendingJob(REGION_DOWNLOADS_JOB_ID)).extras.getString("run"),
        )

        downloads.value = state(download("austria", DownloadPhase.Downloading, metered = true))
        ShadowLooper.idleMainLooper()
        val replaced = requireNotNull(jobs.getPendingJob(REGION_DOWNLOADS_JOB_ID))
        assertNull(replaced.extras.getString("run"))
        assertRequiredNetwork(replaced, unmetered = false)
    }

    @Test
    fun aStartLeavesTheRunningJobAloneUntilWhatThePhoneKeptIsRead() {
        jobs.schedule(regionDownloadsJob(context, JobInfo.NETWORK_TYPE_UNMETERED))
        val downloads = MutableStateFlow(RegionsState(loaded = false))
        followRegionDownloads(context, downloads, scope)
        ShadowLooper.idleMainLooper()
        // Not cancelled while the downloads are not read yet.
        assertTrue(jobs.getPendingJob(REGION_DOWNLOADS_JOB_ID) != null)
        downloads.value = state(download("austria", DownloadPhase.Waiting(WaitReason.WiFi)))
        ShadowLooper.idleMainLooper()
        assertTrue(jobs.getPendingJob(REGION_DOWNLOADS_JOB_ID) != null)
    }

    @Test
    fun stopReschedulesWhileUnloadedOrWaitingAndStopsWhenOnlyPausedOrFailedRemain() {
        assertTrue(
            "unloaded startup state keeps the job until disk load settles",
            rescheduleRegionDownloadsOnStop(RegionsState(loaded = false)),
        )
        assertTrue(rescheduleRegionDownloadsOnStop(state(download("austria", DownloadPhase.Waiting(WaitReason.WiFi)))))
        assertTrue(rescheduleRegionDownloadsOnStop(state(download("austria", DownloadPhase.Checking))))
        assertTrue(rescheduleRegionDownloadsOnStop(state(download("austria", DownloadPhase.Downloading))))
        assertFalse(rescheduleRegionDownloadsOnStop(state()))
        assertFalse(
            rescheduleRegionDownloadsOnStop(
                state(
                    download("austria", DownloadPhase.Paused),
                    download("belgium", DownloadPhase.Failed("x")),
                ),
            ),
        )
    }

    @Test
    fun aRunLastsWhileADownloadRunsAndSaysWhetherAnyStillWaits() =
        runTest {
            val downloads = MutableStateFlow(state(download("austria", DownloadPhase.Downloading)))
            val result = MutableStateFlow<Boolean?>(null)
            val run = launch { result.value = runRegionDownloads(downloads, idle = 50.milliseconds) }
            testScheduler.advanceTimeBy(1_000)
            assertNull(result.value)
            // Brief gap shorter than the idle window between two downloads keeps the run alive.
            downloads.value = state(download("belgium", DownloadPhase.Waiting(WaitReason.Connection)))
            testScheduler.advanceTimeBy(20)
            downloads.value = state(download("belgium", DownloadPhase.Downloading))
            testScheduler.advanceTimeBy(100)
            assertNull(result.value)
            // Done, and another one waits for Wi-Fi: the run ends and asks to run again.
            downloads.value = state(download("belgium", DownloadPhase.Waiting(WaitReason.WiFi)))
            testScheduler.advanceUntilIdle()
            run.join()
            assertEquals(true, result.value)
            // Transitioning to Paused or Failed does not ask Android to run again.
            downloads.value = state(download("austria", DownloadPhase.Downloading))
            val pausedResult = MutableStateFlow<Boolean?>(null)
            val pausedRun = launch { pausedResult.value = runRegionDownloads(downloads, idle = 50.milliseconds) }
            testScheduler.advanceTimeBy(100)
            downloads.value = state(download("austria", DownloadPhase.Paused))
            testScheduler.advanceUntilIdle()
            pausedRun.join()
            assertEquals(false, pausedResult.value)
            // Nothing left.
            val nothing = MutableStateFlow(state())
            assertFalse(runRegionDownloads(nothing, idle = 50.milliseconds))
        }
}
