package to.pubky.maps.android.update

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import to.pubky.maps.config.InMemoryServerConfigRepository
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.update.FeedProblem
import to.pubky.maps.update.InstalledBuild
import to.pubky.maps.update.SignatureVerifier
import to.pubky.maps.update.UpdateChannel
import to.pubky.maps.update.UpdateChecker
import to.pubky.maps.update.UpdateDialog
import to.pubky.maps.update.UpdateStatus
import to.pubky.maps.update.readyToInstall
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.CoroutineContext

/**
 * The updater's flow on Robolectric with a fake network and installer: when it checks, what it
 * offers, and that only the file the feed names reaches the installer. The Ed25519 check itself is
 * SignedFeedTest's; here a feed counts as signed when its signature is [fakeSign] of its exact text.
 */
@RunWith(RobolectricTestRunner::class)
@OptIn(ExperimentalCoroutinesApi::class)
class ApkUpdaterTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val apk = "the APK of version 1001".encodeToByteArray()
    private val installedBuild = InstalledBuild("to.pubky.maps", 1000, "0.0.1-probe.1", 35, UpdateChannel.Edge)
    private val day = 24L * 60 * 60 * 1000

    private class FakePlatform(
        var served: ByteArray,
    ) : UpdatePlatform {
        var canInstall = false
        var archive: ArchiveFacts? = ArchiveFacts("to.pubky.maps", 1001)
        var installerMissing = false
        val handedToInstaller = mutableListOf<ByteArray>()
        var settingsOpened = 0
        var clock = 100 * 24L * 60 * 60 * 1000

        override fun download(
            url: String,
            target: File,
            expectedSize: Long,
            onProgress: (Long) -> Unit,
        ): Long {
            target.writeBytes(served)
            onProgress(served.size.toLong())
            return served.size.toLong()
        }

        override fun readArchive(file: File) = archive

        override fun canInstallPackages() = canInstall

        override fun installerUri(file: File): Uri = Uri.fromFile(file)

        override fun launchInstaller(
            activity: Activity,
            uri: Uri,
        ) {
            if (installerMissing) throw ActivityNotFoundException("no installer")
            handedToInstaller += File(requireNotNull(uri.path)).readBytes()
        }

        override fun openInstallPermissionSettings(activity: Activity) {
            settingsOpened++
        }

        override fun now() = clock
    }

    private var fetches = 0
    private var serverDown = false
    private var tampered = false
    private var answerGate: CompletableDeferred<Unit>? = null

    private fun fakeSign(message: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(message) + ByteArray(32)

    private var feedVersionCode = 1001L
    private var feedVersionName = "0.0.1-probe.2"

    private fun feedFile(): ByteArray {
        val sha = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
        val feed =
            """{"format":1,"app":"to.pubky.maps","channel":"edge","versionCode":$feedVersionCode,"versionName":"$feedVersionName",""" +
                """"minSdk":26,"apk":{"url":"https://example.org/pubky-maps.apk","size":${apk.size},"sha256":"$sha"}}"""
        val signed = fakeSign(feed.encodeToByteArray()).also { if (tampered) it[0] = (it[0].toInt() xor 1).toByte() }
        val signature =
            java.util.Base64
                .getEncoder()
                .encodeToString(signed)
        return """{"feed":"${feed.replace("\"", "\\\"")}","signature":"$signature"}""".encodeToByteArray()
    }

    private class HoldableIoDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        var held = false
        var runningOnIo = false
            private set
        private val pending = ArrayDeque<Pair<CoroutineContext, Runnable>>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            val wrapped =
                Runnable {
                    runningOnIo = true
                    try {
                        block.run()
                    } finally {
                        runningOnIo = false
                    }
                }
            if (held) {
                pending.addLast(context to wrapped)
            } else {
                delegate.dispatch(context, wrapped)
            }
        }

        fun release() {
            held = false
            while (pending.isNotEmpty()) {
                val (context, block) = pending.removeFirst()
                delegate.dispatch(context, block)
            }
        }
    }

    private fun TestScope.updater(
        platform: UpdatePlatform,
        installed: InstalledBuild = installedBuild,
        io: CoroutineDispatcher = StandardTestDispatcher(testScheduler),
        application: Application = app,
    ): ApkUpdater {
        val main = StandardTestDispatcher(testScheduler)
        val checker =
            UpdateChecker(
                fetch = {
                    fetches++
                    answerGate?.await()
                    if (serverDown) error("unreachable") else feedFile()
                },
                trustedKeys = listOf(ByteArray(32)),
                verifier = SignatureVerifier { _, message, signature -> signature.contentEquals(fakeSign(message)) },
            )
        return ApkUpdater(
            application,
            installed,
            InMemoryServerConfigRepository(ServerDefaults.config),
            checker,
            platform,
            main,
            io,
        )
    }

    private fun prefs() = app.getSharedPreferences("updates", Context.MODE_PRIVATE)

    private fun updatesDir() = File(app.cacheDir, "updates")

    @Test
    fun checksAtStartAndOffersTheNewerBuildOnTheMap() =
        runTest {
            val updater = updater(FakePlatform(apk))
            updater.onAppStart()
            advanceUntilIdle()
            assertEquals(1, fetches)
            // No dialog over the map at start: the map offers it in its notice chip.
            assertNull(updater.state.value.dialog)
            val prompt = updater.state.value.prompt!!
            assertEquals("0.0.1-probe.2", prompt.versionName)
            assertEquals(apk.size.toLong(), prompt.sizeBytes)
            assertTrue(updater.state.value.status is UpdateStatus.Available)
        }

    @Test
    fun aVersionIsOfferedOnTheMapOnlyOnce() =
        runTest {
            val platform = FakePlatform(apk)
            val first = updater(platform)
            first.onAppStart()
            advanceUntilIdle()
            first.promptShown()
            advanceUntilIdle()
            assertNull(first.state.value.prompt)
            assertTrue("still ready in Settings", first.state.value.status is UpdateStatus.Available)
            assertEquals(1001L, prefs().getLong("prompted_version_code", 0L))

            // The next day's check finds the same version: ready in Settings, not offered on the map.
            platform.clock += day
            val next = updater(platform)
            next.onAppStart()
            advanceUntilIdle()
            assertEquals(2, fetches)
            assertTrue(next.state.value.status is UpdateStatus.Available)
            assertNull(next.state.value.prompt)
            assertNull(next.state.value.dialog)

            // A newer one is offered again.
            feedVersionCode = 1002
            feedVersionName = "0.0.1-probe.3"
            platform.clock += day
            val newer = updater(platform)
            newer.onAppStart()
            advanceUntilIdle()
            assertEquals(
                "0.0.1-probe.3",
                newer.state.value.prompt
                    ?.versionName,
            )
        }

    @Test
    fun aCheckTheUserAsksForAnswersInADialog() =
        runTest {
            val platform = FakePlatform(apk)
            val updater = updater(platform)
            updater.checkNow()
            advanceUntilIdle()
            val offer = updater.state.value.dialog as UpdateDialog.Offer
            assertEquals("0.0.1-probe.2", offer.update.versionName)
            assertEquals(apk.size.toLong(), offer.update.sizeBytes)
            assertEquals("0.0.1-probe.1", offer.installedVersionName)
            assertNull(updater.state.value.prompt)
            // Seen in the dialog: the map does not offer it again after Later.
            updater.dismissDialog()
            platform.clock += day
            val next = updater(platform)
            next.onAppStart()
            advanceUntilIdle()
            assertEquals(2, fetches)
            assertNull(next.state.value.prompt)
        }

    @Test
    fun installingTheUpdateEndsItsOfferOnTheMap() =
        runTest {
            val updater = updater(FakePlatform(apk))
            Robolectric.buildActivity(Activity::class.java).setup()
            updater.onAppStart()
            advanceUntilIdle()
            updater.install()
            advanceUntilIdle()
            assertNull(updater.state.value.prompt)
            assertTrue(updater.state.value.dialog is UpdateDialog.NeedsPermission)
            assertEquals(1001L, prefs().getLong("prompted_version_code", 0L))
        }

    @Test
    fun noOfferWhenTheNextCheckFindsNothing() =
        runTest {
            val platform = FakePlatform(apk)
            val updater = updater(platform)
            updater.onAppStart()
            advanceUntilIdle()
            // The release was taken back: the feed names the installed build again.
            feedVersionCode = 1000
            feedVersionName = "0.0.1-probe.1"
            updater.checkNow()
            advanceUntilIdle()
            assertTrue(updater.state.value.status is UpdateStatus.UpToDate)
            assertNull(updater.state.value.prompt)
            assertNull(updater.state.value.dialog)
            // Not offered after a restart either.
            assertNull(prefs().getString("found_feed", null))
            platform.clock += 60_000
            val restarted = updater(platform)
            restarted.onAppStart()
            advanceUntilIdle()
            assertEquals(UpdateStatus.NotChecked, restarted.state.value.status)
        }

    @Test
    fun aFoundUpdateIsStillReadyAfterARestartThatDay() =
        runTest {
            val platform = FakePlatform(apk)
            val first = updater(platform)
            first.onAppStart()
            advanceUntilIdle()
            first.promptShown()
            advanceUntilIdle()
            assertTrue(prefs().getString("found_feed", null)!!.contains("0.0.1-probe.2"))

            // The daily check is not due again, but the update stays ready in Settings (and on the map's
            // button) while the check that confirms it runs, and is not offered on the map again.
            platform.clock += 60 * 60 * 1000
            val gate = CompletableDeferred<Unit>()
            answerGate = gate
            val restarted = updater(platform)
            Robolectric.buildActivity(Activity::class.java).setup()
            restarted.onAppStart()
            advanceUntilIdle()
            assertEquals(UpdateStatus.Checking, restarted.state.value.status)
            assertEquals(
                "0.0.1-probe.2",
                restarted.state.value.readyToInstall
                    ?.versionName,
            )
            assertNull(restarted.state.value.prompt)
            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(2, fetches)
            val ready = restarted.state.value.status as UpdateStatus.Available
            assertEquals("0.0.1-probe.2", ready.update.versionName)
            assertEquals(apk.size.toLong(), ready.update.sizeBytes)
            assertNull(restarted.state.value.prompt)
            assertNull(restarted.state.value.dialog)
            // Install works from the kept feed: the same download and checks.
            platform.canInstall = true
            restarted.install()
            advanceUntilIdle()
            assertEquals(1, platform.handedToInstaller.size)
            assertTrue(platform.handedToInstaller.single().contentEquals(apk))
        }

    @Test
    fun aFoundUpdateNeverOfferedOnTheMapIsOfferedAfterARestart() =
        runTest {
            val platform = FakePlatform(apk)
            updater(platform).onAppStart()
            advanceUntilIdle()
            // The app stopped before the map could offer it.
            platform.clock += 60_000
            val restarted = updater(platform)
            restarted.onAppStart()
            advanceUntilIdle()
            assertEquals(2, fetches)
            assertEquals(
                "0.0.1-probe.2",
                restarted.state.value.prompt
                    ?.versionName,
            )
        }

    @Test
    fun aFoundUpdateStaysReadyWhenNoServerCanBeReached() =
        runTest {
            val platform = FakePlatform(apk)
            val first = updater(platform)
            first.onAppStart()
            advanceUntilIdle()
            first.promptShown()
            advanceUntilIdle()

            // The next start's check reaches no server: still ready, not offered on the map again; the
            // status says the server could not be reached.
            serverDown = true
            platform.clock += day
            val offline = updater(platform)
            offline.onAppStart()
            advanceUntilIdle()
            assertEquals(2, fetches)
            assertTrue(offline.state.value.status is UpdateStatus.Failed)
            assertEquals(
                "0.0.1-probe.2",
                offline.state.value.readyToInstall
                    ?.versionName,
            )
            assertNull(offline.state.value.prompt)
            // "Check for updates" without a connection: no dialog, the update stays ready.
            offline.checkNow()
            advanceUntilIdle()
            assertEquals(3, fetches)
            assertTrue(offline.state.value.status is UpdateStatus.Failed)
            assertEquals(
                "0.0.1-probe.2",
                offline.state.value.readyToInstall
                    ?.versionName,
            )
            assertNull(offline.state.value.dialog)
            assertTrue(prefs().getString("found_feed", null) != null)
        }

    @Test
    fun aFoundUpdateIsForgottenOnceInstalled() =
        runTest {
            val platform = FakePlatform(apk)
            updater(platform).onAppStart()
            advanceUntilIdle()
            platform.clock += 60_000
            val newer = updater(platform, installedBuild.copy(versionCode = 1001, versionName = "0.0.1-probe.2"))
            newer.onAppStart()
            advanceUntilIdle()
            assertEquals(1, fetches)
            assertEquals(UpdateStatus.NotChecked, newer.state.value.status)
            assertNull(newer.state.value.prompt)
            assertNull(prefs().getString("found_feed", null))
        }

    @Test
    fun aKeptFeedThatNoLongerReadsIsForgotten() =
        runTest {
            val platform = FakePlatform(apk)
            updater(platform).onAppStart()
            advanceUntilIdle()
            val kept = prefs().getString("found_feed", null)!!
            // Changed on the phone after it was kept (a higher version than the one signed), or unreadable.
            for (changed in listOf(kept.replace("1001", "1009"), "{\"feed\":\"changed\"}")) {
                prefs().edit().putString("found_feed", changed).commit()
                platform.clock += 60_000
                val restarted = updater(platform)
                restarted.onAppStart()
                advanceUntilIdle()
                assertEquals(changed, UpdateStatus.NotChecked, restarted.state.value.status)
                assertNull(restarted.state.value.readyToInstall)
                assertNull(restarted.state.value.prompt)
                assertNull(prefs().getString("found_feed", null))
            }
            // Forgotten, not confirmed: the daily check was not due.
            assertEquals(1, fetches)
        }

    @Test
    fun aRefusedAnswerLeavesTheUpdateFoundBeforeReady() =
        runTest {
            val platform = FakePlatform(apk)
            val updater = updater(platform)
            updater.onAppStart()
            advanceUntilIdle()
            val kept = prefs().getString("found_feed", null)
            tampered = true
            updater.checkNow()
            advanceUntilIdle()
            assertEquals(UpdateStatus.Failed(FeedProblem.BadSignature.message), updater.state.value.status)
            assertEquals(
                "0.0.1-probe.2",
                updater.state.value.readyToInstall
                    ?.versionName,
            )
            assertNull(updater.state.value.dialog)
            assertEquals(kept, prefs().getString("found_feed", null))
        }

    @Test
    fun aNewerUpdateReplacesTheKeptOne() =
        runTest {
            val updater = updater(FakePlatform(apk))
            updater.onAppStart()
            advanceUntilIdle()
            feedVersionCode = 1002
            feedVersionName = "0.0.1-probe.3"
            updater.checkNow()
            advanceUntilIdle()
            val kept = prefs().getString("found_feed", null)!!
            assertTrue(kept.contains("0.0.1-probe.3"))
            assertFalse(kept.contains("0.0.1-probe.2"))
        }

    /** A platform whose download of the update finds it gone from the server (HTTP 404). */
    private fun goneFromTheServer() =
        object : UpdatePlatform by FakePlatform(apk) {
            override fun download(
                url: String,
                target: File,
                expectedSize: Long,
                onProgress: (Long) -> Unit,
            ): Long = throw HttpStatusException(404, "example.org")
        }

    /** Checks, taps Install on the offer and gets the update's download refused as gone from the server. */
    private fun TestScope.refusedAsGone(updater: ApkUpdater): UpdateDialog.NotInstalled {
        updater.checkNow()
        advanceUntilIdle()
        updater.install()
        advanceUntilIdle()
        return updater.state.value.dialog as UpdateDialog.NotInstalled
    }

    @Test
    fun aDownloadGoneFromTheServerOffersToCheckForUpdates() =
        runTest {
            val refused = refusedAsGone(updater(goneFromTheServer()))
            assertTrue(refused.message, refused.message.contains("no longer on the update server"))
            // The same download would fail the same way: Check for updates, not Try again.
            assertEquals(UpdateDialog.NotInstalled.Next.CheckForUpdates, refused.next)
        }

    @Test
    fun checkForUpdatesInTheDialogOffersTheBuildThatReplacedTheGoneOne() =
        runTest {
            val updater = updater(goneFromTheServer())
            refusedAsGone(updater)
            feedVersionCode = 1002
            feedVersionName = "0.0.1-probe.3"
            answerGate = CompletableDeferred()
            updater.checkNowInDialog()
            advanceUntilIdle()
            assertEquals(UpdateDialog.Checking, updater.state.value.dialog)
            answerGate!!.complete(Unit)
            advanceUntilIdle()
            val offer = updater.state.value.dialog as UpdateDialog.Offer
            assertEquals("0.0.1-probe.3", offer.update.versionName)
            assertEquals(2, fetches)
        }

    @Test
    fun checkForUpdatesInTheDialogSaysWhenNothingNewerIsThere() =
        runTest {
            val updater = updater(goneFromTheServer())
            refusedAsGone(updater)
            // The release was taken back: the feed names the installed build again.
            feedVersionCode = 1000
            feedVersionName = "0.0.1-probe.1"
            updater.checkNowInDialog()
            advanceUntilIdle()
            val answer = updater.state.value.dialog as UpdateDialog.NotInstalled
            assertTrue(answer.message, answer.message.contains("0.0.1-probe.1 is up to date"))
            assertEquals(UpdateDialog.NotInstalled.Next.Close, answer.next)
        }

    @Test
    fun checkForUpdatesInTheDialogCanBeAskedAgainWhenNoServerAnswers() =
        runTest {
            val updater = updater(goneFromTheServer())
            refusedAsGone(updater)
            serverDown = true
            updater.checkNowInDialog()
            advanceUntilIdle()
            val answer = updater.state.value.dialog as UpdateDialog.NotInstalled
            assertTrue(answer.message, answer.message.contains("could not be reached"))
            assertEquals(UpdateDialog.NotInstalled.Next.CheckAgain, answer.next)
            serverDown = false
            feedVersionCode = 1002
            updater.checkNowInDialog()
            advanceUntilIdle()
            assertTrue(updater.state.value.dialog is UpdateDialog.Offer)
        }

    @Test
    fun checkForUpdatesInTheDialogSaysWhyARefusedAnswerOffersNothing() =
        runTest {
            val updater = updater(goneFromTheServer())
            refusedAsGone(updater)
            tampered = true
            updater.checkNowInDialog()
            advanceUntilIdle()
            val answer = updater.state.value.dialog as UpdateDialog.NotInstalled
            assertEquals(FeedProblem.BadSignature.message, answer.message)
            assertEquals(UpdateDialog.NotInstalled.Next.Close, answer.next)
        }

    @Test
    fun aCheckAlreadyRunningAnswersInTheDialog() =
        runTest {
            val updater = updater(goneFromTheServer())
            refusedAsGone(updater)
            // The automatic check at the next start, still waiting for its answer.
            feedVersionCode = 1002
            answerGate = CompletableDeferred()
            updater.onAppStart()
            advanceUntilIdle()
            assertEquals(2, fetches)
            updater.checkNowInDialog()
            advanceUntilIdle()
            assertEquals(UpdateDialog.Checking, updater.state.value.dialog)
            answerGate!!.complete(Unit)
            advanceUntilIdle()
            assertEquals(2, fetches)
            assertEquals(1002L, (updater.state.value.dialog as UpdateDialog.Offer).update.versionCode)
            // Offered in the dialog: not again on the map.
            assertNull(updater.state.value.prompt)
        }

    @Test
    fun aClosedCheckingDialogOverTheCheckAtStartOpensNoAnswer() =
        runTest {
            val updater = updater(goneFromTheServer())
            refusedAsGone(updater)
            // The automatic check at the next start, still waiting for its answer, answers in the dialog.
            feedVersionCode = 1002
            answerGate = CompletableDeferred()
            updater.onAppStart()
            advanceUntilIdle()
            updater.checkNowInDialog()
            advanceUntilIdle()
            updater.dismissDialog()
            answerGate!!.complete(Unit)
            advanceUntilIdle()
            assertNull(updater.state.value.dialog)
            // Cancelled: not offered on the map either, but ready in Settings.
            assertNull(updater.state.value.prompt)
            assertEquals(
                1002L,
                updater.state.value.ready
                    ?.versionCode,
            )
        }

    @Test
    fun aClosedCheckingDialogOpensNoAnswer() =
        runTest {
            val updater = updater(goneFromTheServer())
            refusedAsGone(updater)
            feedVersionCode = 1002
            answerGate = CompletableDeferred()
            updater.checkNowInDialog()
            advanceUntilIdle()
            updater.dismissDialog()
            answerGate!!.complete(Unit)
            advanceUntilIdle()
            assertNull(updater.state.value.dialog)
            // The answer still shows under "Check for updates".
            assertEquals(1002L, (updater.state.value.status as UpdateStatus.Available).update.versionCode)
        }

    @Test
    fun aServerProblemCanBeTriedAgain() =
        runTest {
            val platform =
                object : UpdatePlatform by FakePlatform(apk) {
                    override fun download(
                        url: String,
                        target: File,
                        expectedSize: Long,
                        onProgress: (Long) -> Unit,
                    ): Long = throw HttpStatusException(503, "example.org")
                }
            val updater = updater(platform)
            updater.checkNow()
            advanceUntilIdle()
            updater.install()
            advanceUntilIdle()
            val refused = updater.state.value.dialog as UpdateDialog.NotInstalled
            assertTrue(refused.message, refused.message.contains("server had a problem"))
            assertEquals(UpdateDialog.NotInstalled.Next.TryAgain, refused.next)
        }

    @Test
    fun tryAgainAfterACheckFoundNothingToInstallSaysWhyInTheDialog() =
        runTest {
            val platform =
                object : UpdatePlatform by FakePlatform(apk) {
                    override fun download(
                        url: String,
                        target: File,
                        expectedSize: Long,
                        onProgress: (Long) -> Unit,
                    ): Long = throw IOException("connection reset")
                }
            val updater = updater(platform)
            updater.checkNow()
            advanceUntilIdle()
            updater.install()
            advanceUntilIdle()
            assertEquals(UpdateDialog.NotInstalled.Next.TryAgain, (updater.state.value.dialog as UpdateDialog.NotInstalled).next)
            // A check meanwhile finds the update taken back: nothing newer than the installed build.
            feedVersionCode = 1000
            feedVersionName = "0.0.1-probe.1"
            updater.checkNow()
            advanceUntilIdle()
            answerGate = CompletableDeferred()
            updater.install()
            advanceUntilIdle()
            assertEquals(UpdateDialog.Checking, updater.state.value.dialog)
            answerGate!!.complete(Unit)
            advanceUntilIdle()
            val answer = updater.state.value.dialog as UpdateDialog.NotInstalled
            assertTrue(answer.message, answer.message.contains("0.0.1-probe.1 is up to date"))
            assertEquals(3, fetches)
        }

    @Test
    fun aDownloadThatBrokeOffCanBeTriedAgain() =
        runTest {
            var broken = true
            val fake = FakePlatform(apk).apply { canInstall = true }
            val platform =
                object : UpdatePlatform by fake {
                    override fun download(
                        url: String,
                        target: File,
                        expectedSize: Long,
                        onProgress: (Long) -> Unit,
                    ): Long = if (broken) throw IOException("connection reset") else fake.download(url, target, expectedSize, onProgress)
                }
            val updater = updater(platform)
            Robolectric.buildActivity(Activity::class.java).setup()
            updater.checkNow()
            advanceUntilIdle()
            updater.install()
            advanceUntilIdle()
            val refused = updater.state.value.dialog as UpdateDialog.NotInstalled
            assertTrue(refused.message, refused.message.contains("broke off"))
            assertEquals(UpdateDialog.NotInstalled.Next.TryAgain, refused.next)
            broken = false
            updater.install()
            advanceUntilIdle()
            assertNull(updater.state.value.dialog)
            assertTrue(fake.handedToInstaller.single().contentEquals(apk))
        }

    @Test
    fun checksAutomaticallyAtMostOnceADay() =
        runTest {
            // Nothing newer: no kept update to confirm at the next start.
            feedVersionCode = 1000
            val platform = FakePlatform(apk)
            updater(platform).onAppStart()
            advanceUntilIdle()
            platform.clock += day - 1
            updater(platform).onAppStart()
            advanceUntilIdle()
            assertEquals(1, fetches)
            platform.clock += 1
            updater(platform).onAppStart()
            advanceUntilIdle()
            assertEquals(2, fetches)
        }

    @Test
    fun noAutomaticCheckWhenTurnedOff() =
        runTest {
            val platform = FakePlatform(apk)
            val first = updater(platform)
            first.onAppStart()
            advanceUntilIdle()
            first.setAutoCheck(false)
            advanceUntilIdle()
            platform.clock += 2 * day
            val next = updater(platform)
            next.onAppStart()
            advanceUntilIdle()
            assertEquals(1, fetches)
            assertFalse(next.state.value.autoCheck)
            assertNull(next.state.value.dialog)
            // "Check for updates" still works.
            next.checkNow()
            advanceUntilIdle()
            assertEquals(2, fetches)
        }

    @Test
    fun anUnreachableServerIsNotACheck() =
        runTest {
            serverDown = true
            val platform = FakePlatform(apk)
            val updater = updater(platform)
            updater.onAppStart()
            advanceUntilIdle()
            assertTrue(updater.state.value.status is UpdateStatus.Failed)
            assertNull(updater.state.value.dialog)
            assertEquals(0L, prefs().getLong("last_check_ms", 0L))
            updater(platform).onAppStart()
            advanceUntilIdle()
            assertEquals(2, fetches)
        }

    @Test
    fun installsAfterTheUserAllowsUpdates() =
        runTest {
            val platform = FakePlatform(apk)
            val updater = updater(platform)
            val activity = Robolectric.buildActivity(Activity::class.java).setup()
            updater.onAppStart()
            advanceUntilIdle()
            updater.install()
            advanceUntilIdle()
            assertTrue(updater.state.value.dialog is UpdateDialog.NeedsPermission)
            assertTrue(platform.handedToInstaller.isEmpty())

            updater.openInstallPermissionSettings()
            advanceUntilIdle()
            assertEquals(1, platform.settingsOpened)
            assertEquals(1001L, prefs().getLong("pending_version_code", 0L))
            platform.canInstall = true
            activity.pause().resume()
            advanceUntilIdle()
            assertEquals(1, platform.handedToInstaller.size)
            assertTrue(platform.handedToInstaller.single().contentEquals(apk))
            assertEquals(0L, prefs().getLong("pending_version_code", 0L))
            assertEquals(listOf("pubky-maps-1001.apk"), updatesDir().list()!!.toList())
        }

    @Test
    fun refusesATamperedDownload() =
        runTest {
            val tampered = apk.copyOf().also { it[3] = (it[3].toInt() xor 0xFF).toByte() }
            val platform = FakePlatform(tampered).apply { canInstall = true }
            val updater = updater(platform)
            Robolectric.buildActivity(Activity::class.java).setup()
            updater.onAppStart()
            advanceUntilIdle()
            updater.install()
            advanceUntilIdle()
            val refused = updater.state.value.dialog as UpdateDialog.NotInstalled
            // In the user's words; the SHA-256 is for the log.
            assertEquals("The downloaded file arrived damaged or changed on its way, so nothing was installed.", refused.message)
            assertEquals(UpdateDialog.NotInstalled.Next.TryAgain, refused.next)
            assertTrue(platform.handedToInstaller.isEmpty())
            assertTrue(updatesDir().list()!!.isEmpty())

            // Try again: the server now serves the right file, which goes to the installer.
            platform.served = apk
            updater.install()
            advanceUntilIdle()
            assertNull(updater.state.value.dialog)
            assertTrue(platform.handedToInstaller.single().contentEquals(apk))
        }

    @Test
    fun refusesAnotherPackageOrVersion() =
        runTest {
            val platform = FakePlatform(apk).apply { canInstall = true }
            platform.archive = ArchiveFacts("to.pubky.other", 1001)
            val updater = updater(platform)
            Robolectric.buildActivity(Activity::class.java).setup()
            updater.onAppStart()
            advanceUntilIdle()
            updater.install()
            advanceUntilIdle()
            val refused = updater.state.value.dialog as UpdateDialog.NotInstalled
            assertTrue(refused.message.contains("not Pubky Maps"))
            // The signed feed names this very file: another download brings the same.
            assertEquals(UpdateDialog.NotInstalled.Next.Close, refused.next)
            assertTrue(platform.handedToInstaller.isEmpty())
        }

    @Test
    fun checksTheFileAgainBeforeTheInstaller() =
        runTest {
            val platform = FakePlatform(apk)
            val updater = updater(platform)
            val activity = Robolectric.buildActivity(Activity::class.java).setup()
            updater.onAppStart()
            advanceUntilIdle()
            updater.install()
            advanceUntilIdle()
            updater.openInstallPermissionSettings()
            advanceUntilIdle()
            // The checked file changes while the user is in Android's settings.
            File(updatesDir(), "pubky-maps-1001.apk").writeBytes("something else entirely".encodeToByteArray())
            platform.canInstall = true
            activity.pause().resume()
            advanceUntilIdle()
            val refused = updater.state.value.dialog as UpdateDialog.NotInstalled
            assertEquals(UpdateDialog.NotInstalled.Next.TryAgain, refused.next)
            assertTrue(platform.handedToInstaller.isEmpty())

            // Try again downloads the file anew instead of handing over the changed one.
            updater.install()
            advanceUntilIdle()
            assertNull(updater.state.value.dialog)
            assertTrue(platform.handedToInstaller.single().contentEquals(apk))
        }

    @Test
    fun offersThePendingUpdateAgainAfterARestart() =
        runTest {
            val platform = FakePlatform(apk)
            val updater = updater(platform)
            Robolectric.buildActivity(Activity::class.java).setup()
            updater.onAppStart()
            advanceUntilIdle()
            updater.install()
            advanceUntilIdle()
            updater.openInstallPermissionSettings()
            advanceUntilIdle()
            // Android stops the app; the next start is within the day, but the update is offered again.
            platform.clock += 60_000
            val restarted = updater(platform)
            restarted.onAppStart()
            advanceUntilIdle()
            assertEquals(2, fetches)
            assertTrue(restarted.state.value.dialog is UpdateDialog.Offer)
            assertTrue(updatesDir().list()!!.isEmpty())
        }

    @Test
    fun aMissingInstallerIsReportedNotCrashed() =
        runTest {
            val platform = FakePlatform(apk).apply { canInstall = true }
            platform.installerMissing = true
            val updater = updater(platform)
            Robolectric.buildActivity(Activity::class.java).setup()
            updater.onAppStart()
            advanceUntilIdle()
            updater.install()
            advanceUntilIdle()
            val refused = updater.state.value.dialog as UpdateDialog.NotInstalled
            assertTrue(refused.message, refused.message.contains("no app installer"))
            // Another download would meet the same phone: only OK.
            assertEquals(UpdateDialog.NotInstalled.Next.Close, refused.next)
            assertTrue(platform.handedToInstaller.isEmpty())
        }

    @Test
    fun aDownloadThatCannotBeKeptCanBeTriedAgain() =
        runTest {
            // A folder holds the APK's name, so the checked download cannot be renamed to it.
            val inTheWay = File(updatesDir(), "pubky-maps-1001.apk")
            File(inTheWay, "something").apply { parentFile!!.mkdirs() }.writeText("kept")
            val platform = FakePlatform(apk).apply { canInstall = true }
            val updater = updater(platform)
            Robolectric.buildActivity(Activity::class.java).setup()
            updater.checkNow()
            advanceUntilIdle()
            updater.install()
            advanceUntilIdle()
            val refused = updater.state.value.dialog as UpdateDialog.NotInstalled
            assertEquals("The download could not be kept on this phone, so nothing was installed.", refused.message)
            assertEquals(UpdateDialog.NotInstalled.Next.TryAgain, refused.next)
            assertTrue(platform.handedToInstaller.isEmpty())
            // The checked part file does not stay behind.
            assertEquals(listOf("pubky-maps-1001.apk"), updatesDir().list()!!.toList())

            // Try again, with the name free: the download goes to the installer.
            inTheWay.deleteRecursively()
            updater.install()
            advanceUntilIdle()
            assertNull(updater.state.value.dialog)
            assertTrue(platform.handedToInstaller.single().contentEquals(apk))
        }

    @Test
    fun aCheckedFileGoneBeforeTheInstallerIsDownloadedAgain() =
        runTest {
            var downloads = 0
            val fake = FakePlatform(apk)
            val platform =
                object : UpdatePlatform by fake {
                    override fun download(
                        url: String,
                        target: File,
                        expectedSize: Long,
                        onProgress: (Long) -> Unit,
                    ): Long {
                        downloads++
                        return fake.download(url, target, expectedSize, onProgress)
                    }
                }
            val updater = updater(platform)
            val activity = Robolectric.buildActivity(Activity::class.java).setup()
            updater.onAppStart()
            advanceUntilIdle()
            updater.install()
            advanceUntilIdle()
            updater.openInstallPermissionSettings()
            advanceUntilIdle()
            // Android may clear the app's cache (low storage) while the user is in its settings.
            assertTrue(updatesDir().deleteRecursively())
            fake.canInstall = true
            activity.pause().resume()
            advanceUntilIdle()
            val refused = updater.state.value.dialog as UpdateDialog.NotInstalled
            assertEquals("The download could not be kept on this phone, so nothing was installed.", refused.message)
            assertEquals(UpdateDialog.NotInstalled.Next.TryAgain, refused.next)
            assertTrue(fake.handedToInstaller.isEmpty())
            assertEquals(1, downloads)

            // Try again downloads it anew, into a new updates folder, and hands it over.
            updater.install()
            advanceUntilIdle()
            assertNull(updater.state.value.dialog)
            assertEquals(2, downloads)
            assertTrue(fake.handedToInstaller.single().contentEquals(apk))
        }

    @Test
    fun laterClosesTheOfferAndForgetsAPendingInstall() =
        runTest {
            val updater = updater(FakePlatform(apk))
            updater.checkNow()
            advanceUntilIdle()
            assertTrue(updater.state.value.dialog is UpdateDialog.Offer)
            updater.dismissDialog()
            advanceUntilIdle()
            assertNull(updater.state.value.dialog)
            assertTrue(updater.state.value.status is UpdateStatus.Available)
        }

    @Test
    fun verifiedInstallChecksMissingFileOnIoBeforeEnteringDownload() =
        runTest {
            var downloads = 0
            val fake = FakePlatform(apk)
            val platform =
                object : UpdatePlatform by fake {
                    override fun download(
                        url: String,
                        target: File,
                        expectedSize: Long,
                        onProgress: (Long) -> Unit,
                    ): Long {
                        downloads++
                        return fake.download(url, target, expectedSize, onProgress)
                    }
                }
            val io = HoldableIoDispatcher(StandardTestDispatcher(testScheduler))
            val updater = updater(platform, io = io)
            Robolectric.buildActivity(Activity::class.java).setup()
            updater.checkNow()
            advanceUntilIdle()
            updater.install()
            advanceUntilIdle()
            assertTrue(updater.state.value.dialog is UpdateDialog.NeedsPermission)
            assertEquals(1, downloads)

            // Re-open the offer with the verified file still registered, then evict it from disk.
            updater.checkNow()
            advanceUntilIdle()
            assertTrue(updater.state.value.dialog is UpdateDialog.Offer)
            assertTrue(File(updatesDir(), "pubky-maps-1001.apk").delete())

            // Calling install() on main must not probe File.exists() synchronously on main.
            fake.canInstall = true
            io.held = true
            updater.install()
            runCurrent()
            assertTrue("dialog switched to Downloading synchronously on main", updater.state.value.dialog is UpdateDialog.Offer)
            // A second rapid tap while the IO check is in flight is ignored.
            updater.install()
            runCurrent()

            io.release()
            advanceUntilIdle()
            assertNull(updater.state.value.dialog)
            assertEquals(2, downloads)
            assertTrue(fake.handedToInstaller.single().contentEquals(apk))
        }

    @Test
    fun verifiedInstallChecksExistingFileOnIoBeforeHandOff() =
        runTest {
            var permissionChecks = 0
            val fake = FakePlatform(apk)
            val platform =
                object : UpdatePlatform by fake {
                    override fun canInstallPackages(): Boolean {
                        permissionChecks++
                        return fake.canInstallPackages()
                    }
                }
            val io = HoldableIoDispatcher(StandardTestDispatcher(testScheduler))
            val updater = updater(platform, io = io)
            Robolectric.buildActivity(Activity::class.java).setup()
            updater.checkNow()
            advanceUntilIdle()
            updater.install()
            advanceUntilIdle()
            assertEquals(1, permissionChecks)

            updater.checkNow()
            advanceUntilIdle()
            assertTrue(updater.state.value.dialog is UpdateDialog.Offer)

            fake.canInstall = true
            io.held = true
            updater.install()
            runCurrent()
            assertTrue("dialog cleared synchronously on main before IO check", updater.state.value.dialog is UpdateDialog.Offer)
            assertEquals(1, permissionChecks)

            io.release()
            advanceUntilIdle()
            assertNull(updater.state.value.dialog)
            assertEquals(2, permissionChecks)
            assertTrue(fake.handedToInstaller.single().contentEquals(apk))
        }

    @Test
    fun installerUriRunsOnIoAndLaunchInstallerRunsOnMain() =
        runTest {
            val io = HoldableIoDispatcher(StandardTestDispatcher(testScheduler))
            val fake = FakePlatform(apk).apply { canInstall = true }
            var uriOnIo: Boolean? = null
            var launchOnIo: Boolean? = null
            val expectedUri = Uri.parse("content://to.pubky.maps.updates/updates/pubky-maps-1001.apk")
            var receivedUri: Uri? = null
            val platform =
                object : UpdatePlatform by fake {
                    override fun installerUri(file: File): Uri {
                        uriOnIo = io.runningOnIo
                        return expectedUri
                    }

                    override fun launchInstaller(
                        activity: Activity,
                        uri: Uri,
                    ) {
                        launchOnIo = io.runningOnIo
                        receivedUri = uri
                    }
                }
            val updater = updater(platform, io = io)
            Robolectric.buildActivity(Activity::class.java).setup()
            updater.checkNow()
            advanceUntilIdle()
            updater.install()
            advanceUntilIdle()

            assertEquals(true, uriOnIo)
            assertEquals(false, launchOnIo)
            assertEquals(expectedUri, receivedUri)
        }

    @Test
    fun androidUpdatePlatformResolvesUpdatesFileProviderUriAndLaunchesViewIntent() {
        val dir = updatesDir().apply { mkdirs() }
        val file = File(dir, "pubky-maps-1001.apk").apply { writeBytes(apk) }
        val platform = AndroidUpdatePlatform(app)

        val uri = platform.installerUri(file)
        assertEquals("content", uri.scheme)
        assertEquals("${app.packageName}.updates", uri.authority)
        assertTrue(uri.toString(), uri.toString().endsWith("/pubky-maps-1001.apk"))

        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        platform.launchInstaller(activity, uri)
        val launched = shadowOf(activity).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, launched.action)
        assertEquals(uri, launched.data)
        assertEquals("application/vnd.android.package-archive", launched.type)
        assertTrue((launched.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
    }

    @Test
    fun constructingUpdaterDefersCacheDirLookupToIo() =
        runTest {
            val io = HoldableIoDispatcher(StandardTestDispatcher(testScheduler))
            val cacheDirOnIo = mutableListOf<Boolean>()
            val wrappedApp =
                object : Application() {
                    init {
                        attachBaseContext(app)
                    }

                    override fun getCacheDir(): File {
                        cacheDirOnIo += io.runningOnIo
                        return app.cacheDir
                    }

                    override fun registerActivityLifecycleCallbacks(callback: ActivityLifecycleCallbacks?) =
                        app.registerActivityLifecycleCallbacks(callback)
                }
            val updater = updater(FakePlatform(apk), io = io, application = wrappedApp)
            assertTrue("cacheDir read during ApkUpdater construction", cacheDirOnIo.isEmpty())

            updater.onAppStart()
            advanceUntilIdle()
            assertEquals(listOf(true), cacheDirOnIo)
        }

    @Test
    fun dismissDialogIsIgnoredWhileVerifiedInstallChecksIo() =
        runTest {
            val io = HoldableIoDispatcher(StandardTestDispatcher(testScheduler))
            val fake = FakePlatform(apk)
            val updater = updater(fake, io = io)
            Robolectric.buildActivity(Activity::class.java).setup()
            updater.checkNow()
            advanceUntilIdle()
            updater.install()
            advanceUntilIdle()

            updater.checkNow()
            advanceUntilIdle()
            assertTrue(updater.state.value.dialog is UpdateDialog.Offer)

            fake.canInstall = true
            io.held = true
            updater.install()
            runCurrent()
            // Tapping Back / Later while the verified file check is in flight must not dismiss over install().
            updater.dismissDialog()
            assertTrue(updater.state.value.dialog is UpdateDialog.Offer)

            io.release()
            advanceUntilIdle()
            assertNull(updater.state.value.dialog)
            assertTrue(fake.handedToInstaller.single().contentEquals(apk))
        }

    @Test
    fun unsharableInstallerUriTurnsIntoRetryableNotInstalledAndCleansVerifiedFile() =
        runTest {
            val fake = FakePlatform(apk).apply { canInstall = true }
            var failUri = true
            val platform =
                object : UpdatePlatform by fake {
                    override fun installerUri(file: File): Uri {
                        if (failUri) throw IllegalArgumentException("outside configured roots")
                        return fake.installerUri(file)
                    }
                }
            val updater = updater(platform)
            Robolectric.buildActivity(Activity::class.java).setup()
            updater.checkNow()
            advanceUntilIdle()
            updater.install()
            advanceUntilIdle()

            val refused = updater.state.value.dialog as UpdateDialog.NotInstalled
            assertEquals("The download could not be kept on this phone, so nothing was installed.", refused.message)
            assertEquals(UpdateDialog.NotInstalled.Next.TryAgain, refused.next)
            assertTrue(updatesDir().list()!!.isEmpty())

            failUri = false
            updater.install()
            advanceUntilIdle()
            assertNull(updater.state.value.dialog)
            assertTrue(fake.handedToInstaller.single().contentEquals(apk))
        }

    @Test
    fun activityPausedMidHandOffQueuesHandOffUntilResumed() =
        runTest {
            val io = HoldableIoDispatcher(StandardTestDispatcher(testScheduler))
            val fake = FakePlatform(apk)
            val updater = updater(fake, io = io)
            val activity = Robolectric.buildActivity(Activity::class.java).setup()
            updater.checkNow()
            advanceUntilIdle()
            updater.install()
            advanceUntilIdle()
            assertTrue(updater.state.value.dialog is UpdateDialog.NeedsPermission)

            updater.openInstallPermissionSettings()
            advanceUntilIdle()
            fake.canInstall = true
            io.held = true
            activity.pause().resume()
            runCurrent()
            // Activity pauses again while handOff() is checking the APK and building its URI on IO.
            activity.pause()

            io.release()
            advanceUntilIdle()
            assertTrue(fake.handedToInstaller.isEmpty())

            activity.resume()
            advanceUntilIdle()
            assertNull(updater.state.value.dialog)
            assertTrue(fake.handedToInstaller.single().contentEquals(apk))
        }
}
