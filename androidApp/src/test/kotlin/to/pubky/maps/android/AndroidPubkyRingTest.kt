package to.pubky.maps.android

import android.content.ComponentName
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import to.pubky.maps.account.AccountController
import to.pubky.maps.account.AccountRoute
import to.pubky.maps.account.AccountSession
import to.pubky.maps.account.AccountUi
import to.pubky.maps.account.AndroidPubkyRing
import to.pubky.maps.account.Page
import to.pubky.maps.account.PageAnswer
import to.pubky.maps.account.PubkyCore
import to.pubky.maps.account.RingCallback
import to.pubky.maps.account.SavedPlace
import to.pubky.maps.account.SecretStore
import to.pubky.maps.account.SignInLink
import to.pubky.maps.account.SignInStep
import to.pubky.maps.account.Signer
import to.pubky.maps.account.WebPagePlaces
import to.pubky.maps.cache.AccountCache
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.ui.PubkyMapsTheme
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pubky Ring integration targets only `to.pubky.ring`: manifest visibility names its package
 * instead of the bare scheme, `isInstalled` and `open` match only `to.pubky.ring`, and `AccountRoute`
 * falls back to the QR code when only another app handles `pubkyauth://`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class AndroidPubkyRingTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @After
    fun stop() = scope.cancel()

    @Test
    fun manifestQueriesDeclarePubkyRingPackageOnly() {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/AndroidManifest.xml"))
        val queries = doc.getElementsByTagName("queries").item(0)
        assertNotNull(queries)
        val children =
            (0 until queries.childNodes.length)
                .map { queries.childNodes.item(it) }
                .filterIsInstance<Element>()
        val packages = children.filter { it.tagName == "package" }.map { it.getAttribute("android:name") }
        assertTrue("to.pubky.ring" in packages)
        val schemes =
            children
                .filter { it.tagName == "intent" }
                .flatMap { intent ->
                    val data = intent.getElementsByTagName("data")
                    (0 until data.length).map { (data.item(it) as Element).getAttribute("android:scheme") }
                }
        assertFalse("pubkyauth" in schemes)
    }

    @Test
    fun isInstalledAndOpenTargetOnlyPubkyRingPackage() {
        val app = compose.activity.application
        shadowOf(app).checkActivities(true)
        val pm = shadowOf(app.packageManager)
        val ring = AndroidPubkyRing(app)

        assertFalse(ring.isInstalled())
        assertFalse(ring.open(RING_LINK))

        // Another app claiming pubkyauth:// is neither detected nor launched.
        installPubkyAuthHandler(pm, "com.example.other", "com.example.other.AuthActivity")
        assertFalse(ring.isInstalled())
        assertFalse(ring.open(RING_LINK))
        assertNull(shadowOf(app).nextStartedActivity)

        // to.pubky.ring installed without a matching pubkyauth:// handler stays false.
        pm.installPackage(PackageInfo().apply { packageName = "to.pubky.ring" })
        assertFalse(ring.isInstalled())
        assertFalse(ring.open(RING_LINK))

        // Once to.pubky.ring handles pubkyauth://, it wins even alongside the other app.
        installPubkyAuthHandler(pm, "to.pubky.ring", "to.pubky.ring.MainActivity")
        assertTrue(ring.isInstalled())
        assertTrue(ring.open(RING_LINK))
        val started = checkNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals(RING_LINK, started.dataString)
        assertEquals("to.pubky.ring", started.`package`)
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun openRefusesLinksWithoutPubkyAuthSchemeAndAuthority() {
        val app = compose.activity.application
        shadowOf(app).checkActivities(true)
        installPubkyAuthHandler(shadowOf(app.packageManager), "to.pubky.ring", "to.pubky.ring.MainActivity")
        val ring = AndroidPubkyRing(app)

        for (bad in listOf("", "https://example.com", "intent://signin_grant", "pubkyauth://", "pubkyauth:///", "pubkyauth:signin_grant")) {
            assertFalse("must reject $bad", ring.open(bad))
        }
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun openReturnsFalseWhenSystemRefusesLaunchWithSecurityException() {
        val app = compose.activity.application
        val blockedContext =
            object : ContextWrapper(app) {
                override fun startActivity(intent: Intent?): Unit = throw SecurityException("not exported")
            }
        assertFalse(AndroidPubkyRing(blockedContext).open(RING_LINK))
    }

    @Test
    fun accountRouteShowsQrWhenOnlyAnotherAppClaimsPubkyAuth() {
        val app = compose.activity.application
        shadowOf(app).checkActivities(true)
        val pm = shadowOf(app.packageManager)
        installPubkyAuthHandler(pm, "com.example.other", "com.example.other.AuthActivity")

        val controller = controller(RingStubCore())
        controller.start()
        compose.setContent {
            PubkyMapsTheme {
                AccountRoute(
                    account = AccountUi(controller, AndroidPubkyRing(app), ServiceHealth()),
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("Sign in with Pubky Ring").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("QR code of the sign-in link").assertExists()
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun accountRouteOpensPubkyRingPackageAlongsideOtherHandler() {
        val app = compose.activity.application
        shadowOf(app).checkActivities(true)
        val pm = shadowOf(app.packageManager)
        installPubkyAuthHandler(pm, "com.example.other", "com.example.other.AuthActivity")
        installPubkyAuthHandler(pm, "to.pubky.ring", "to.pubky.ring.MainActivity")

        val controller = controller(RingStubCore())
        controller.start()
        compose.setContent {
            PubkyMapsTheme {
                AccountRoute(
                    account = AccountUi(controller, AndroidPubkyRing(app), ServiceHealth()),
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("Sign in with Pubky Ring").performClick()
        compose.waitForIdle()
        val launched = checkNotNull(shadowOf(app).nextStartedActivity)
        assertEquals("to.pubky.ring", launched.`package`)
        assertEquals(RING_LINK, launched.dataString)
    }

    @Test
    fun accountRouteFallsBackToQrWhenRingCannotOpenOnTap() {
        val app = compose.activity.application
        installPubkyAuthHandler(shadowOf(app.packageManager), "to.pubky.ring", "to.pubky.ring.MainActivity")
        var ringAvailable = true
        val context =
            object : ContextWrapper(app) {
                override fun startActivity(intent: Intent?) {
                    if (!ringAvailable) throw android.content.ActivityNotFoundException("uninstalled")
                    super.startActivity(intent)
                }
            }

        val controller = controller(RingStubCore())
        controller.start()
        compose.setContent {
            PubkyMapsTheme {
                AccountRoute(
                    account = AccountUi(controller, AndroidPubkyRing(context), ServiceHealth()),
                    onBack = {},
                )
            }
        }
        compose.waitForIdle()
        // Ring disappears before the user taps Sign in; open() returns false and falls back to QR.
        ringAvailable = false
        compose.onNodeWithText("Sign in with Pubky Ring").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("QR code of the sign-in link").assertExists()
        assertNull(shadowOf(app).nextStartedActivity)
    }

    private fun installPubkyAuthHandler(
        pm: org.robolectric.shadows.ShadowPackageManager,
        packageName: String,
        activityName: String,
    ) {
        pm.installPackage(PackageInfo().apply { this.packageName = packageName })
        val component = ComponentName(packageName, activityName)
        pm.addActivityIfNotPresent(component)
        pm.addIntentFilterForActivity(
            component,
            IntentFilter(Intent.ACTION_VIEW).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addDataScheme("pubkyauth")
            },
        )
    }

    private fun controller(core: PubkyCore): AccountController =
        AccountController(
            createCore = { core },
            secrets = RingMemorySecrets(),
            cache = RingEmptyCache,
            health = ServiceHealth(),
            scope = scope,
            io = Dispatchers.Main,
            now = { 0L },
            webPages = RingNoPages,
        )

    private companion object {
        const val RING_LINK =
            "pubkyauth://signin_grant?caps=/pub/social/v1/tags/:rw&relay=https://httprelay.pubky.app/inbox&secret=NOT-A-SECRET"
    }

    private class RingStubCore : PubkyCore {
        override fun startSignIn(
            typedPosts: Boolean,
            signer: Signer,
        ): SignInLink = SignInLink(RING_LINK, "nonce", "state", signer)

        override fun resumeSignIn(pendingState: String): SignInLink = error("not resumed")

        override suspend fun awaitSignIn(): SignInStep = awaitCancellation()

        override fun cancelSignIn() = Unit

        override fun ringCallback(
            url: String,
            nonce: String,
        ): RingCallback? = null

        override suspend fun installedSession(): SignInStep.SignedIn? = null

        override suspend fun restoreSession(secret: String): AccountSession = error("no session")

        override suspend fun signOut(): Boolean = false

        override fun forgetSession() = Unit

        override suspend fun publicGet(uri: String): ByteArray = error("no reads")

        override suspend fun get(path: String): ByteArray = error("no reads")

        override suspend fun list(
            dir: String,
            cursor: String?,
        ): Page<String> = error("no reads")

        override suspend fun listBookmarks(cursor: String?): Page<SavedPlace> = error("no reads")

        override fun mayBeMapPlace(target: String): Boolean = false
    }

    private class RingMemorySecrets : SecretStore {
        private val values = mutableMapOf<String, String>()

        override suspend fun read(name: String): String? = values[name]

        override suspend fun write(
            name: String,
            value: String,
        ) {
            values[name] = value
        }

        override suspend fun delete(name: String) {
            values -= name
        }
    }

    private object RingEmptyCache : AccountCache {
        override fun read(): CachedAccount? = null

        override fun begin(publicKey: String) = Unit

        override fun replace(account: CachedAccount) = Unit

        override fun clear() = Unit
    }

    private object RingNoPages : WebPagePlaces {
        override fun needsCard(target: String) = false

        override suspend fun known(uri: String): PageAnswer? = null

        override suspend fun forget() = Unit

        override suspend fun askAgain() = Unit

        override suspend fun isPlace(uri: String): Boolean? = null

        override suspend fun save() = Unit
    }
}
