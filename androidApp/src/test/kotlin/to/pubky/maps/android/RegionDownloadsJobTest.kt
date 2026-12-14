package to.pubky.maps.android

import android.app.Application
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.Context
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

    @Test
    fun asksForWifiUnlessADownloadMayUseMobileData() {
        assertNull(networkFor(RegionsState()))
        assertNull(networkFor(state()))
        // Paused or failed downloads wait for the user, not for a network.
        assertNull(networkFor(state(download("austria", DownloadPhase.Paused), download("belgium", DownloadPhase.Failed("x")))))
        assertEquals(JobInfo.NETWORK_TYPE_UNMETERED, networkFor(state(download("austria", DownloadPhase.Waiting(WaitReason.WiFi)))))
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
        val job = jobs.getPendingJob(REGION_DOWNLOADS_JOB_ID)!!
        assertTrue(job.isPersisted)
        assertEquals(RegionDownloadsJobService::class.java.name, job.service.className)
        @Suppress("DEPRECATION")
        assertEquals(JobInfo.NETWORK_TYPE_UNMETERED, job.networkType)
        // "Download now": any network.
        downloads.value = state(download("austria", DownloadPhase.Downloading, metered = true))
        ShadowLooper.idleMainLooper()
        @Suppress("DEPRECATION")
        assertEquals(JobInfo.NETWORK_TYPE_ANY, jobs.getPendingJob(REGION_DOWNLOADS_JOB_ID)!!.networkType)
        downloads.value = state()
        ShadowLooper.idleMainLooper()
        assertNull(jobs.getPendingJob(REGION_DOWNLOADS_JOB_ID))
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
    fun aRunLastsWhileADownloadRunsAndSaysWhetherAnyStillWaits() =
        runTest {
            val downloads = MutableStateFlow(state(download("austria", DownloadPhase.Downloading)))
            val result = MutableStateFlow<Boolean?>(null)
            val run = launch { result.value = runRegionDownloads(downloads, idle = 50.milliseconds) }
            testScheduler.advanceTimeBy(1_000)
            assertNull(result.value)
            // Done, and another one waits for Wi-Fi: the run ends and asks to run again.
            downloads.value = state(download("belgium", DownloadPhase.Waiting(WaitReason.WiFi)))
            testScheduler.advanceUntilIdle()
            run.join()
            assertEquals(true, result.value)
            // Nothing left.
            val nothing = MutableStateFlow(state())
            assertFalse(runRegionDownloads(nothing, idle = 50.milliseconds))
        }
}
