package to.pubky.maps.android.update

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.Log
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import to.pubky.maps.config.ServerConfigRepository
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.update.AvailableUpdate
import to.pubky.maps.update.CheckResult
import to.pubky.maps.update.InstalledBuild
import to.pubky.maps.update.UpdateChecker
import to.pubky.maps.update.UpdateController
import to.pubky.maps.update.UpdateDialog
import to.pubky.maps.update.UpdateFeed
import to.pubky.maps.update.UpdateStatus
import to.pubky.maps.update.UpdatesUiState
import to.pubky.maps.update.isAutoCheckDue
import to.pubky.maps.update.toStatus
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference

private const val TAG = "PubkyMapsUpdates"
private const val PREFS = "updates"
private const val KEY_AUTO_CHECK = "auto_check"
private const val KEY_LAST_CHECK = "last_check_ms"
private const val KEY_PENDING = "pending_version_code"
private const val KEY_PROMPTED = "prompted_version_code"
private const val KEY_FOUND = "found_feed"

private const val DAMAGED = "The downloaded file arrived damaged or changed on its way, so nothing was installed."
private const val NOT_SAVED = "The download could not be kept on this phone, so nothing was installed."

/**
 * Why an update was not installed: [reason] for the log (sizes, SHA-256, HTTP status), [dialog] in
 * the user's words.
 */
private class Refusal(
    val reason: String,
    val dialog: UpdateDialog.NotInstalled,
) {
    companion object {
        /** A refusal another download may avoid (it broke off, arrived damaged): the dialog offers Try again. */
        fun retry(
            reason: String,
            message: String,
        ) = Refusal(reason, UpdateDialog.NotInstalled(message, UpdateDialog.NotInstalled.Next.TryAgain))
    }
}

/** What Android reads from an APK file: its package and versionCode. */
data class ArchiveFacts(
    val packageName: String,
    val versionCode: Long,
)

/** What the updater needs from Android, replaceable in tests. */
interface UpdatePlatform {
    /** Downloads [url] to [target] (blocking, interruptible); see [downloadTo]. */
    fun download(
        url: String,
        target: File,
        expectedSize: Long,
        onProgress: (Long) -> Unit,
    ): Long

    fun readArchive(file: File): ArchiveFacts?

    /** Whether "Install unknown apps" is allowed for the app. */
    fun canInstallPackages(): Boolean

    /** Builds the shareable `content://` URI for [file]; blocking disk lookup, call off the main thread. */
    fun installerUri(file: File): Uri

    /** Opens Android's installer for [uri] from [activity]. */
    fun launchInstaller(
        activity: Activity,
        uri: Uri,
    )

    /** Opens the "Install unknown apps" setting of the app. */
    fun openInstallPermissionSettings(activity: Activity)

    fun now(): Long
}

/**
 * The in-app updater of the APK published on GitHub. It checks the signed feed of the build's channel
 * (at start at most once a day, and on request), offers a newer build (in a dialog after a check the
 * user asked for or one interrupted by "Install unknown apps"; after the daily check in the map's
 * notice chip until installed from there, see [UpdatesUiState.prompt], unless the user joined that
 * check from a dialog and cancelled it), keeps the signed feed of a found update so it stays
 * ready after a restart (read again with [UpdateChecker.reread] at start, then confirmed by a check) and
 * while no server gives a valid answer ([UpdatesUiState.ready]), downloads it into the app's
 * cache, checks its size and SHA-256 against the signed feed and its package and versionCode, checks
 * the file again right before, and hands it to Android's installer. Android then installs it only
 * when it is signed with the same key as the installed app.
 *
 * Runs on [main]; network, file and preference work go to [io]. Every failure ends in a state the
 * user can see; nothing here can crash the app.
 */
class ApkUpdater(
    private val app: Application,
    private val installed: InstalledBuild,
    private val servers: ServerConfigRepository,
    private val checker: UpdateChecker,
    private val platform: UpdatePlatform,
    private val main: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : UpdateController {
    private val failures =
        CoroutineExceptionHandler { _, e ->
            Log.e(TAG, "updates: failed", e)
            mutableState.update {
                it.copy(status = UpdateStatus.Failed("Something went wrong. Try again later."), dialog = null)
            }
        }
    private val scope = CoroutineScope(SupervisorJob() + main + failures)
    private val prefs by lazy { app.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    private val updatesDir by lazy { File(app.cacheDir, "updates") }

    private val mutableState =
        MutableStateFlow(
            UpdatesUiState(channel = installed.channel, autoCheck = true, status = UpdateStatus.NotChecked, dialog = null),
        )
    override val state: StateFlow<UpdatesUiState> = mutableState.asStateFlow()

    private var offered: UpdateFeed? = null

    /** The update the last check that reached a server found (or one kept from before a restart). */
    private var found: CheckResult.Available? = null

    /** The versionCode the map last offered; read at app start. */
    private var prompted = 0L
    private var verified: Pair<File, UpdateFeed>? = null
    private var checkJob: Job? = null

    /** The running check answers in a dialog ([checkNowInDialog]) while [UpdateDialog.Checking] shows. */
    private var answerInDialog = false
    private var downloadJob: Job? = null
    private var handOffJob: Job? = null
    private var awaitingPermission = false
    private var handOffPending = false
    private var resumed: WeakReference<Activity> = WeakReference(null)

    init {
        app.registerActivityLifecycleCallbacks(ResumedActivityTracker())
    }

    /**
     * At app start: removes old downloads, offers the update a check found before while its kept feed is
     * still valid for this build, then checks when the daily check is due, when such a kept update waits
     * (and automatic checks are on), or when the app was stopped while the user was allowing "Install
     * unknown apps" for an update (offered again).
     */
    fun onAppStart() {
        scope.launch {
            val stored =
                withContext(io) {
                    updatesDir.listFiles()?.forEach { it.delete() }
                    Stored(
                        autoCheck = prefs.getBoolean(KEY_AUTO_CHECK, true),
                        lastCheck = prefs.getLong(KEY_LAST_CHECK, 0L).takeIf { it > 0 },
                        pending = prefs.getLong(KEY_PENDING, 0L),
                        prompted = prefs.getLong(KEY_PROMPTED, 0L),
                        kept = prefs.getString(KEY_FOUND, null)?.let { checker.reread(it, installed) },
                    )
                }
            prompted = maxOf(prompted, stored.prompted)
            mutableState.update { it.copy(autoCheck = stored.autoCheck) }
            offerKept(stored.kept)
            val auto = if (stored.autoCheck) "on" else "off"
            Log.i(TAG, "updates: ${installed.versionName} (${installed.versionCode}) on ${installed.channel.id}; automatic checks $auto")
            val pending = stored.pending > installed.versionCode
            if (!pending && stored.pending != 0L) setPending(null)
            // While a kept update waits, the check runs at every start, even when the daily one is not
            // due: a newer build can have replaced it (edge removes the APKs of older builds).
            val confirm = stored.autoCheck && found != null
            // In Offline mode the app looks for no update by itself.
            OfflineMode.awaitKnown()
            if (OfflineMode.on) return@launch
            if (pending || confirm || isAutoCheckDue(stored.autoCheck, stored.lastCheck, platform.now())) {
                check(automatic = !pending)
            }
        }
    }

    override fun checkNow() = check(automatic = false)

    /**
     * From "Update not installed": shows [UpdateDialog.Checking], then the check's answer in a dialog.
     * A check already running (the one at start) answers there too.
     */
    override fun checkNowInDialog() {
        if (downloadJob?.isActive == true || handOffJob?.isActive == true) return
        answerInDialog = true
        mutableState.update { it.copy(dialog = UpdateDialog.Checking) }
        check(automatic = false)
    }

    override fun setAutoCheck(enabled: Boolean) {
        mutableState.update { it.copy(autoCheck = enabled) }
        scope.launch { withContext(io) { prefs.edit().putBoolean(KEY_AUTO_CHECK, enabled).apply() } }
    }

    private fun check(automatic: Boolean) {
        if (checkJob?.isActive == true || downloadJob?.isActive == true || handOffJob?.isActive == true) return
        // The update found before stays ready (dot, card) while the check runs.
        mutableState.update { it.copy(status = UpdateStatus.Checking, ready = foundUpdate()) }
        checkJob =
            scope.launch {
                try {
                    val urls =
                        servers.config.value.updateFeeds
                            .forChannel(installed.channel)
                    val answer = withContext(io) { checker.check(urls, installed) }
                    if (answer != CheckResult.Unreachable) {
                        withContext(io) { prefs.edit().putLong(KEY_LAST_CHECK, platform.now()).apply() }
                    }
                    // A valid feed decides: it replaces or ends the update found before. No server reached
                    // or every answer refused is no news about it: its kept feed is still validly signed,
                    // so it stays ready, and the status says what the check found.
                    val decided = answer !is CheckResult.Unreachable && answer !is CheckResult.Refused
                    if (decided) keep(answer as? CheckResult.Available)
                    val stillReady = if (decided || found == null) "" else "; the update found before stays ready"
                    Log.i(TAG, "updates: ${if (automatic) "automatic" else "manual"} check: ${describe(answer)}$stillReady")
                    offered = found?.feed
                    val update = foundUpdate()
                    // Asked for in the dialog, and the user has not closed it (Cancel) meanwhile.
                    val inDialog = answerInDialog && state.value.dialog == UpdateDialog.Checking
                    // A check the user asked for answers in a dialog when it found an update; one asked for
                    // in the dialog only while that dialog shows. The automatic one at start does not open a
                    // dialog over the map: the map offers it in its notice chip.
                    val answers = if (answerInDialog) inDialog else !automatic
                    val offer =
                        update?.takeIf { answers && answer is CheckResult.Available }?.let {
                            UpdateDialog.Offer(
                                it,
                                installed.versionName,
                            )
                        }
                    // The user asked for this check in the dialog: it answers there or, cancelled, nowhere
                    // (the update stays ready in Settings, and the map offers it at a later start).
                    val prompt = update?.takeIf { automatic && !answerInDialog && offer == null && it.versionCode != prompted }
                    if (offer != null) markSeen(offer.update)
                    mutableState.update {
                        it.copy(
                            status = answer.toStatus(),
                            ready = update,
                            dialog = offer ?: if (inDialog) noOffer(answer) else it.dialog,
                            prompt = prompt,
                        )
                    }
                } finally {
                    answerInDialog = false
                    // Cancelled or failed: never left showing "Checking…".
                    mutableState.update {
                        if (it.status != UpdateStatus.Checking) {
                            it
                        } else {
                            it.copy(status = foundUpdate()?.let { update -> UpdateStatus.Available(update) } ?: UpdateStatus.NotChecked)
                        }
                    }
                }
            }
    }

    /** Why a check asked for in the dialog offers nothing to install, in that dialog. */
    private fun noOffer(answer: CheckResult): UpdateDialog.NotInstalled? =
        when (answer) {
            // Offered instead.
            is CheckResult.Available -> {
                null
            }

            is CheckResult.UpToDate -> {
                UpdateDialog.NotInstalled("No newer version is on the update server. Pubky Maps ${installed.versionName} is up to date.")
            }

            // Another check may reach a server.
            CheckResult.Unreachable -> {
                UpdateDialog.NotInstalled(
                    "The update server could not be reached. Check your connection.",
                    UpdateDialog.NotInstalled.Next.CheckAgain,
                )
            }

            // As under "Check for updates" (toStatus makes both a Failed status).
            is CheckResult.NeedsNewerAndroid, is CheckResult.Refused -> {
                UpdateDialog.NotInstalled((answer.toStatus() as UpdateStatus.Failed).message)
            }
        }

    private fun foundUpdate(): AvailableUpdate? = found?.let { AvailableUpdate.of(it.feed) }

    /**
     * Offers the update kept from before the restart while it is still valid for this build, as its
     * check did (in Settings, and on the map if it was never offered there); forgets one that is not
     * (installed meanwhile, or refused now).
     */
    private fun offerKept(kept: CheckResult?) {
        if (kept == null) return
        if (kept !is CheckResult.Available) {
            Log.i(TAG, "updates: the update found before is no longer offered: ${describe(kept)}")
            keep(null)
            return
        }
        // A check the user started meanwhile and that already answered decides instead.
        val status = state.value.status
        if (status != UpdateStatus.NotChecked && status != UpdateStatus.Checking) return
        found = kept
        offered = kept.feed
        val update = AvailableUpdate.of(kept.feed)
        Log.i(TAG, "updates: ${update.versionName} (${update.versionCode}), found before, is still ready")
        mutableState.update {
            if (it.status == UpdateStatus.Checking) {
                it.copy(ready = update)
            } else {
                it.copy(status = UpdateStatus.Available(update), prompt = update.takeIf { update.versionCode != prompted })
            }
        }
    }

    /** Keeps the signed feed of [update] for the next start, or forgets the kept one when null. */
    private fun keep(update: CheckResult.Available?) {
        found = update
        scope.launch {
            withContext(io) {
                prefs.edit().apply { if (update == null) remove(KEY_FOUND) else putString(KEY_FOUND, update.signedFile) }.apply()
            }
        }
    }

    override fun install() {
        // A check since the dialog showed found nothing to install (nothing newer, or a build that
        // needs a newer Android): Install or Try again then checks in the dialog, which says why,
        // instead of doing nothing.
        val feed = offered ?: return checkNowInDialog()
        if (downloadJob?.isActive == true || handOffJob?.isActive == true) return
        val update = AvailableUpdate.of(feed)
        markSeen(update)
        val ready = verified
        if (ready == null || ready.second != feed) {
            mutableState.update { it.copy(dialog = UpdateDialog.Downloading(update, 0)) }
        }
        // A cancelled download can still be winding down (a blocked read ends only at the read
        // timeout) and its clean-up deletes the part file, so the new one starts after it ended.
        val previous = downloadJob
        downloadJob =
            scope.launch {
                previous?.join()
                val currentReady = verified
                if (currentReady != null && currentReady.second == feed && withContext(io) { currentReady.first.exists() }) {
                    mutableState.update { it.copy(dialog = null) }
                    handOff()
                    return@launch
                }
                mutableState.update { it.copy(dialog = UpdateDialog.Downloading(update, 0)) }
                val refusal = download(feed, update)
                if (refusal != null) {
                    Log.w(TAG, "updates: not installed: ${refusal.reason}")
                    mutableState.update { it.copy(dialog = refusal.dialog) }
                } else {
                    mutableState.update { it.copy(dialog = null) }
                    handOff()
                }
            }
    }

    /** Downloads and checks [feed]'s APK; null when it is ready for the installer, else why not. */
    private suspend fun download(
        feed: UpdateFeed,
        update: AvailableUpdate,
    ): Refusal? {
        val dir = withContext(io) { updatesDir }
        val file = File(dir, "pubky-maps-${feed.versionCode}.apk")
        val part = File(dir, "${file.name}.part")
        verified = null
        var keep = false
        try {
            withContext(io) {
                dir.mkdirs()
                dir.listFiles()?.forEach { it.delete() }
            }
            runInterruptible(io) {
                platform.download(feed.apk.url, part, feed.apk.size) { bytes ->
                    mutableState.update { state ->
                        val dialog = state.dialog
                        if (dialog is UpdateDialog.Downloading) state.copy(dialog = dialog.copy(downloadedBytes = bytes)) else state
                    }
                }
            }
            val problem =
                withContext(io) {
                    checkApk(part, feed) ?: if (part.renameTo(file)) null else Refusal.retry("could not rename ${part.name}", NOT_SAVED)
                }
            if (problem == null) {
                keep = true
                verified = file to feed
                Log.i(TAG, "updates: ${file.name} matches the signed feed (size, SHA-256, package, versionCode)")
            }
            return problem
        } catch (e: HttpStatusException) {
            Log.w(TAG, "updates: download failed", e)
            // A newer build replaced it (edge removes the APKs of older builds): only a new check helps,
            // and the dialog runs it.
            if (e.code == 404 || e.code == 410) {
                return Refusal(
                    "HTTP ${e.code}",
                    UpdateDialog.NotInstalled(
                        "Pubky Maps ${update.versionName} is no longer on the update server. A newer version may have replaced it.",
                        UpdateDialog.NotInstalled.Next.CheckForUpdates,
                    ),
                )
            }
            return Refusal.retry("HTTP ${e.code}", "The update server had a problem with the download of ${update.versionName}.")
        } catch (e: IOException) {
            Log.w(TAG, "updates: download failed", e)
            return Refusal.retry(e.javaClass.simpleName, "The download of ${update.versionName} broke off. Check your connection.")
        } finally {
            // Also when cancelled: no partial or refused file stays in the cache.
            withContext(NonCancellable + io) {
                part.delete()
                if (!keep) file.delete()
            }
        }
    }

    /**
     * Null when the file is the one the signed feed names and Android reads it as the right package and
     * version. A file that is not the one named arrived damaged or changed on its way: another download may
     * bring the right one. A named file that is another app or version will be the same next time.
     */
    private fun checkApk(
        file: File,
        feed: UpdateFeed,
    ): Refusal? {
        checkDownload(file, feed.apk.size, feed.apk.sha256)?.let { return Refusal.retry(it, DAMAGED) }
        val facts = platform.readArchive(file)
        if (facts?.packageName != installed.appId || facts.versionCode != feed.versionCode) {
            return Refusal(
                "the file reads as ${facts?.packageName} ${facts?.versionCode}",
                UpdateDialog.NotInstalled("The downloaded file is not Pubky Maps ${feed.versionName}. Nothing was installed."),
            )
        }
        return null
    }

    /**
     * Hands the checked APK to Android's installer, from the activity in front. Asks for "Install unknown
     * apps" first when it is off, and checks the file once more right before.
     */
    private fun handOff() {
        val (file, feed) = verified ?: return
        if (handOffJob?.isActive == true) return
        if (resumed.get() == null) {
            // The app is in the background: the installer opens when it comes back.
            handOffPending = true
            return
        }
        if (!platform.canInstallPackages()) {
            mutableState.update { it.copy(dialog = UpdateDialog.NeedsPermission(AvailableUpdate.of(feed))) }
            return
        }
        handOffJob =
            scope.launch {
                val target =
                    withContext(io) {
                        if (!file.exists()) {
                            HandOffTarget.Refused(Refusal.retry("${file.name} is gone", NOT_SAVED))
                        } else {
                            val check = checkApk(file, feed)
                            if (check != null) {
                                HandOffTarget.Refused(check)
                            } else {
                                try {
                                    HandOffTarget.Ready(platform.installerUri(file))
                                } catch (e: IllegalArgumentException) {
                                    HandOffTarget.Refused(Refusal.retry(e.message ?: "no installer uri", NOT_SAVED))
                                }
                            }
                        }
                    }
                val installerUri =
                    when (target) {
                        is HandOffTarget.Refused -> {
                            verified = null
                            withContext(io) { file.delete() }
                            Log.w(TAG, "updates: not installed: ${target.refusal.reason}")
                            mutableState.update { it.copy(dialog = target.refusal.dialog) }
                            return@launch
                        }

                        is HandOffTarget.Ready -> {
                            target.uri
                        }
                    }
                val activity = resumed.get()
                if (activity == null) {
                    handOffPending = true
                    return@launch
                }
                try {
                    platform.launchInstaller(activity, installerUri)
                    setPending(null)
                    Log.i(TAG, "updates: ${file.name} checked again; handed to the installer")
                } catch (e: ActivityNotFoundException) {
                    Log.w(TAG, "updates: no installer", e)
                    mutableState.update { it.copy(dialog = UpdateDialog.NotInstalled("This phone has no app installer for updates.")) }
                }
            }
    }

    override fun openInstallPermissionSettings() {
        val activity = resumed.get() ?: return
        val feed = verified?.second ?: return
        mutableState.update { it.copy(dialog = null) }
        try {
            platform.openInstallPermissionSettings(activity)
            awaitingPermission = true
            // If Android stops the app meanwhile, the next start offers this update again.
            setPending(feed.versionCode)
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "updates: no settings page for Install unknown apps", e)
            mutableState.update {
                it.copy(dialog = UpdateDialog.NotInstalled("Android has no setting to allow updates here. Install the update by hand."))
            }
        }
    }

    override fun cancelDownload() {
        downloadJob?.cancel()
        mutableState.update { it.copy(dialog = null) }
    }

    override fun dismissDialog() {
        if (state.value.dialog is UpdateDialog.Downloading || downloadJob?.isActive == true || handOffJob?.isActive == true) return
        awaitingPermission = false
        setPending(null)
        mutableState.update { it.copy(dialog = null) }
    }

    override fun promptShown() {
        markSeen(state.value.prompt ?: return)
    }

    /** The user has seen [update] offered: the map does not offer that version again. */
    private fun markSeen(update: AvailableUpdate) {
        mutableState.update { it.copy(prompt = null) }
        if (update.versionCode == prompted) return
        prompted = update.versionCode
        scope.launch { withContext(io) { prefs.edit().putLong(KEY_PROMPTED, update.versionCode).apply() } }
    }

    private fun setPending(versionCode: Long?) {
        scope.launch {
            withContext(io) {
                prefs.edit().apply { if (versionCode == null) remove(KEY_PENDING) else putLong(KEY_PENDING, versionCode) }.apply()
            }
        }
    }

    private fun onResumed(activity: Activity) {
        resumed = WeakReference(activity)
        if (awaitingPermission || handOffPending) {
            awaitingPermission = false
            handOffPending = false
            handOff()
        }
    }

    private sealed interface HandOffTarget {
        class Ready(
            val uri: Uri,
        ) : HandOffTarget

        class Refused(
            val refusal: Refusal,
        ) : HandOffTarget
    }

    private data class Stored(
        val autoCheck: Boolean,
        val lastCheck: Long?,
        val pending: Long,
        val prompted: Long,
        /** The kept feed of the update found before, read again; null when none is kept. */
        val kept: CheckResult?,
    )

    private inner class ResumedActivityTracker : Application.ActivityLifecycleCallbacks {
        override fun onActivityResumed(activity: Activity) = onResumed(activity)

        override fun onActivityPaused(activity: Activity) {
            if (resumed.get() === activity) resumed = WeakReference(null)
        }

        override fun onActivityCreated(
            activity: Activity,
            savedInstanceState: Bundle?,
        ) = Unit

        override fun onActivityStarted(activity: Activity) = Unit

        override fun onActivityStopped(activity: Activity) = Unit

        override fun onActivitySaveInstanceState(
            activity: Activity,
            outState: Bundle,
        ) = Unit

        override fun onActivityDestroyed(activity: Activity) = Unit
    }

    private fun describe(result: CheckResult): String =
        when (result) {
            is CheckResult.Available -> "${result.feed.versionName} (${result.feed.versionCode}) is available"
            is CheckResult.UpToDate -> "this is the newest version (feed: ${result.newestVersionName})"
            is CheckResult.NeedsNewerAndroid -> "${result.feed.versionName} needs API ${result.feed.minSdk}"
            is CheckResult.Refused -> "refused: ${result.problem.name}"
            CheckResult.Unreachable -> "no feed server could be reached"
        }
}
