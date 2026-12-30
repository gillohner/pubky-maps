package to.pubky.maps.android

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.PersistableBundle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import to.pubky.maps.offline.regions.DownloadPhase
import to.pubky.maps.offline.regions.RegionsState
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The job that goes on with region downloads when the app's process is gone. */
internal const val REGION_DOWNLOADS_JOB_ID = 3

/** The wait before a run that ended with downloads still waiting is tried again; it doubles each time. */
private const val BACKOFF_MS = 60_000L

private const val NETWORK_EXTRA = "network"

/** How long a run waits for a download to begin before it ends: the engine starts one within moments when it can. */
internal val IDLE_WINDOW: Duration = 15.seconds

/**
 * What the job needs of the network for the downloads that wait in [state]: null when none waits
 * (no job), any network when one of them may use mobile data, else a network without a data cap.
 */
internal fun networkFor(state: RegionsState): Int? {
    val pending = state.downloads.filter { it.phase !is DownloadPhase.Paused && it.phase !is DownloadPhase.Failed }
    return when {
        !state.loaded || pending.isEmpty() -> null
        pending.any { it.meteredAllowed } -> JobInfo.NETWORK_TYPE_ANY
        else -> JobInfo.NETWORK_TYPE_UNMETERED
    }
}

/**
 * While region downloads wait or run ([downloads]), a JobScheduler job is kept that Android runs when
 * the phone has the network they need, also with the app closed and after a restart of the phone. It
 * starts the app's process, which goes on with the downloads from the bytes already on the phone
 * ([RegionDownloadsJobService]). With nothing left to download the job is cancelled.
 *
 * JobScheduler, as for the outbox ([followOutbox]): the app has no WorkManager, and a download needs
 * no more than "start me when there is Wi-Fi". Android may stop a run after some minutes; the next
 * run goes on where it stopped.
 */
internal fun followRegionDownloads(
    context: Context,
    downloads: StateFlow<RegionsState>,
    scope: CoroutineScope,
): Job =
    scope.launch {
        val jobs = context.getSystemService(JobScheduler::class.java) ?: return@launch
        // Not before what the phone kept was read: that would cancel the run that started this process.
        downloads.filter { it.loaded }.map(::networkFor).distinctUntilChanged().collectLatest { network ->
            val scheduled = jobs.getPendingJob(REGION_DOWNLOADS_JOB_ID)
            when {
                network == null -> {
                    jobs.cancel(REGION_DOWNLOADS_JOB_ID)
                }

                // Scheduling the job again stops a run of it, so only when what it needs changed.
                scheduled == null || scheduled.extras.getInt(NETWORK_EXTRA, -1) != network -> {
                    jobs.schedule(regionDownloadsJob(context, network))
                }
            }
        }
    }

internal fun regionDownloadsJob(
    context: Context,
    network: Int,
): JobInfo =
    JobInfo
        .Builder(REGION_DOWNLOADS_JOB_ID, ComponentName(context, RegionDownloadsJobService::class.java))
        .setRequiredNetworkType(network)
        // Read back to see whether a scheduled job still asks for the right network.
        .setExtras(PersistableBundle().apply { putInt(NETWORK_EXTRA, network) })
        // A download begun before the phone was switched off goes on after it starts again.
        .setPersisted(true)
        .setBackoffCriteria(BACKOFF_MS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
        .build()

/**
 * One run of the job: waits while a download runs, and ends once none has for [idle] (all are done,
 * or the ones left wait for another network, a pause's end or the user). True when downloads still
 * wait, so Android runs the job again after its backoff.
 */
internal suspend fun runRegionDownloads(
    downloads: StateFlow<RegionsState>,
    idle: Duration = IDLE_WINDOW,
): Boolean {
    downloads.first { it.loaded }
    while (true) {
        val running = withTimeoutOrNull(idle) { downloads.first { it.transferring } } != null
        if (!running) break
        downloads.first { !it.transferring }
    }
    return networkFor(downloads.value) != null
}

/**
 * Whether Android should run the job again after stopping it: true while what the phone kept is
 * still being read (so an early stop does not drop waiting downloads) or while downloads wait.
 */
internal fun rescheduleRegionDownloadsOnStop(state: RegionsState): Boolean = !state.loaded || networkFor(state) != null

/**
 * Runs when the phone has the network the waiting region downloads need. Starting the process
 * starts the downloads ([PubkyMapsApplication.onCreate]); the run lasts while one of them runs.
 */
class RegionDownloadsJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var run: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val downloads = (application as PubkyMapsApplication).regions.downloads
        run?.cancel()
        run = scope.launch { jobFinished(params, runRegionDownloads(downloads.state)) }
        return true
    }

    /** Android stopped the run (the network went, or its time was up): again later when downloads still wait. */
    override fun onStopJob(params: JobParameters): Boolean {
        run?.cancel()
        return rescheduleRegionDownloadsOnStop(
            (application as PubkyMapsApplication)
                .regions.downloads.state.value,
        )
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
