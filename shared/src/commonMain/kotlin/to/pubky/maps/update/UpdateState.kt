package to.pubky.maps.update

import kotlinx.coroutines.flow.StateFlow

/** An update the user can install. */
data class AvailableUpdate(
    val versionCode: Long,
    val versionName: String,
    val sizeBytes: Long,
) {
    companion object {
        fun of(feed: UpdateFeed) = AvailableUpdate(feed.versionCode, feed.versionName, feed.apk.size)
    }
}

/** The last check's outcome, shown under "Check for updates". */
sealed interface UpdateStatus {
    data object NotChecked : UpdateStatus

    data object Checking : UpdateStatus

    data class UpToDate(
        val newestVersionName: String,
    ) : UpdateStatus

    data class Available(
        val update: AvailableUpdate,
    ) : UpdateStatus

    data class Failed(
        val message: String,
    ) : UpdateStatus
}

/** The update dialog, when one is open. */
sealed interface UpdateDialog {
    /** "Update available": version and download size; Install or Later. */
    data class Offer(
        val update: AvailableUpdate,
        val installedVersionName: String,
    ) : UpdateDialog

    data class Downloading(
        val update: AvailableUpdate,
        val downloadedBytes: Long,
    ) : UpdateDialog

    /** Android needs "Install unknown apps" turned on for Pubky Maps first. */
    data class NeedsPermission(
        val update: AvailableUpdate,
    ) : UpdateDialog

    /** Nothing was installed, and why; [next] is what the dialog offers besides closing it. */
    data class NotInstalled(
        val message: String,
        val next: Next = Next.Close,
    ) : UpdateDialog {
        enum class Next {
            /**
             * Nothing the dialog could do next would help (the same download would fail the same way, or
             * nothing newer is there): only OK.
             */
            Close,

            /** Another download may work (it broke off, the server had a problem, the file arrived damaged). */
            TryAgain,

            /** The update is gone from the update server (a newer build replaced it): a check may find what to install. */
            CheckForUpdates,

            /** No update server answered the check: another check may reach one. */
            CheckAgain,
        }
    }

    /**
     * The check the user started from an "Update not installed" dialog: it answers in a dialog, an
     * offer or why there is none.
     */
    data object Checking : UpdateDialog
}

/**
 * Everything the update UI shows. [prompt] is an update the automatic check found that the map offers
 * in its notice chip ("Update ready"): null once it was installed from there or offered in a dialog,
 * so the map does not offer a version again after that (a swipe on the chip puts it away only until
 * the app starts again). [ready] is the update found before (also before a restart) while a check runs
 * or after a check that got no valid answer (no server reached, every answer refused): it stays ready,
 * and [status] says what the check itself found.
 */
data class UpdatesUiState(
    val channel: UpdateChannel,
    val autoCheck: Boolean,
    val status: UpdateStatus,
    val dialog: UpdateDialog?,
    val prompt: AvailableUpdate? = null,
    val ready: AvailableUpdate? = null,
)

/** The update the user can install now; null while there is none. */
val UpdatesUiState.readyToInstall: AvailableUpdate?
    get() =
        when (status) {
            is UpdateStatus.Available -> status.update
            UpdateStatus.Checking, is UpdateStatus.Failed -> ready
            else -> null
        }

/** The in-app updater, for builds that update themselves (the APK published on GitHub). */
interface UpdateController {
    val state: StateFlow<UpdatesUiState>

    fun checkNow()

    /** Checks as [checkNow] does, showing [UpdateDialog.Checking] and then the answer in a dialog. */
    fun checkNowInDialog()

    fun setAutoCheck(enabled: Boolean)

    /**
     * Downloads the offered update, checks it and hands it to Android's installer; with none offered
     * any more (a check since found nothing to install), checks in a dialog as [checkNowInDialog].
     */
    fun install()

    fun openInstallPermissionSettings()

    fun cancelDownload()

    fun dismissDialog()

    /** The user installs [UpdatesUiState.prompt] from the map's chip: the map does not offer that version again. */
    fun promptShown()
}

/** The words for a check's result, as shown under "Check for updates". */
fun CheckResult.toStatus(): UpdateStatus =
    when (this) {
        is CheckResult.Available -> {
            UpdateStatus.Available(AvailableUpdate.of(feed))
        }

        is CheckResult.UpToDate -> {
            UpdateStatus.UpToDate(newestVersionName)
        }

        is CheckResult.NeedsNewerAndroid -> {
            UpdateStatus.Failed("Version ${feed.versionName} needs a newer Android (API ${feed.minSdk} or later).")
        }

        is CheckResult.Refused -> {
            UpdateStatus.Failed(problem.message)
        }

        CheckResult.Unreachable -> {
            UpdateStatus.Failed("The update server could not be reached. Try again later.")
        }
    }

/** "14.2 MB": one decimal, decimal megabytes like Android's own storage screens. */
fun formatMegabytes(bytes: Long): String {
    val tenths = (bytes + 50_000) / 100_000
    return "${tenths / 10}.${tenths % 10} MB"
}

/** "12.3 GB" from a gigabyte on, else as [formatMegabytes]: decimal units, like Android's storage screens. */
fun formatStorage(bytes: Long): String {
    if (bytes < 999_950_000) return formatMegabytes(bytes)
    val tenths = (bytes + 50_000_000) / 100_000_000
    return "${tenths / 10}.${tenths % 10} GB"
}
