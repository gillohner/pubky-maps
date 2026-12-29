package to.pubky.maps.account

import to.pubky.maps.config.RUN_SETTINGS_WAIT
import to.pubky.maps.config.Service
import to.pubky.maps.config.SettingsRepository
import to.pubky.maps.config.settingsForTheRun
import to.pubky.maps.core.AuthCallback
import to.pubky.maps.core.AuthRequest
import to.pubky.maps.core.CoreConfig
import to.pubky.maps.core.CoreException
import to.pubky.maps.core.ListOptions
import to.pubky.maps.core.PubkyMapsCore
import to.pubky.maps.core.SecretValue
import to.pubky.maps.core.SessionInfo
import to.pubky.maps.core.SignInEvent
import to.pubky.maps.core.defaultCoreConfig
import to.pubky.maps.core.grantsPrivateRoutes
import to.pubky.maps.core.grantsTypedPosts
import to.pubky.maps.core.parseAuthCallback
import to.pubky.maps.core.use
import kotlin.time.Duration
import to.pubky.maps.core.mayBeMapPlace as coreMayBeMapPlace

/** Which servers the core uses, each list in the order to try (the user's server lists). */
data class CoreServers(
    val pkarrRelays: List<String>,
    val authRelays: List<String>,
)

/**
 * The Pkarr relays and sign-in relays of the user's server lists, for the core of this run: the
 * lists read from the phone, or the built-in ones when the settings file still cannot be opened
 * after [wait] ([settingsForTheRun]). A change in Settings applies from the next start.
 */
suspend fun SettingsRepository.coreServersForTheRun(wait: Duration = RUN_SETTINGS_WAIT): CoreServers {
    val servers = settingsForTheRun(wait).servers
    return CoreServers(
        pkarrRelays = servers[Service.PkarrRelay].map { it.url },
        authRelays = servers[Service.AuthRelay].map { it.url },
    )
}

/** The core's defaults with the relays of [servers]. */
internal fun coreConfig(servers: CoreServers): CoreConfig =
    defaultCoreConfig().apply {
        pkarrRelays = servers.pkarrRelays
        authRelayUrls = servers.authRelays
    }

/** Builds the Rust core (its client is built on the core's own thread). Throws [CoreException]. */
suspend fun createPubkyMapsCore(servers: CoreServers): PubkyMapsCore = PubkyMapsCore.create(coreConfig(servers))

/** [PubkyCore] on the core [core] returns (for example the process's [SharedCore]). Throws [CoreFailure]. */
suspend fun createUniffiPubkyCore(core: suspend () -> PubkyMapsCore): PubkyCore = UniffiPubkyCore(mapped { core() })

/** [PubkyCore] on the Rust core's UniFFI bindings. */
class UniffiPubkyCore(
    private val core: PubkyMapsCore,
) : PubkyCore {
    override fun startSignIn(
        typedPosts: Boolean,
        signer: Signer,
    ): SignInLink =
        mapped {
            when (signer) {
                // Off: the call of before typed posts existed, so the request is the same as then.
                Signer.PubkyRing -> if (typedPosts) core.startSignInFor(true) else core.startSignIn()

                Signer.PubkyPassport -> core.startPassportSignIn(typedPosts)
            }.toLink()
        }

    override fun resumeSignIn(pendingState: String): SignInLink =
        mapped { SecretValue(pendingState).use { core.resumeSignIn(it).toLink() } }

    override suspend fun awaitSignIn(): SignInStep =
        mapped {
            when (val event = core.awaitSignIn()) {
                is SignInEvent.SignedIn -> {
                    event.result.use { SignInStep.SignedIn(it.info.toSession(), it.secret.expose()) }
                }

                is SignInEvent.RelayChanged -> {
                    SignInStep.RelayChanged(event.request.toLink())
                }

                // Only pollSignIn reports Waiting.
                SignInEvent.Waiting -> {
                    throw CoreFailure.Other("the core reported Waiting from awaitSignIn")
                }
            }
        }

    override fun cancelSignIn() = core.cancelSignIn()

    override fun ringCallback(
        url: String,
        nonce: String,
    ): RingCallback? =
        try {
            when (parseAuthCallback(url, nonce)) {
                AuthCallback.SUCCESS -> RingCallback.Success
                AuthCallback.ERROR -> RingCallback.Error
                AuthCallback.CANCEL -> RingCallback.Cancel
            }
        } catch (_: CoreException) {
            null
        }

    override suspend fun installedSession(): SignInStep.SignedIn? =
        mapped {
            val info = core.currentSession() ?: return@mapped null
            val secret = core.currentSessionSecret() ?: return@mapped null
            SignInStep.SignedIn(info.toSession(), secret.use { it.expose() })
        }

    override suspend fun restoreSession(secret: String): AccountSession =
        mapped { SecretValue(secret).use { core.restoreSession(it).toSession() } }

    override suspend fun signOut(): Boolean =
        mapped {
            val hadSession = core.currentSession() != null
            core.signOut()
            hadSession
        }

    override fun forgetSession() = core.forgetSession()

    override suspend fun publicGet(uri: String): ByteArray = mapped { core.publicGet(uri) }

    override suspend fun publicGetBounded(
        uri: String,
        maxBytes: Int,
    ): ByteArray = mapped { core.publicGetBounded(uri, maxBytes.coerceAtLeast(0).toULong()) }

    override suspend fun get(path: String): ByteArray = mapped { core.get(path) }

    override suspend fun list(
        dir: String,
        cursor: String?,
    ): Page<String> =
        mapped {
            val page = core.list(dir, ListOptions(cursor = cursor))
            Page(page.entries.map { it.path }, page.nextCursor)
        }

    override suspend fun listBookmarks(cursor: String?): Page<SavedPlace> =
        mapped {
            val page = core.listBookmarks(ListOptions(cursor = cursor))
            Page(page.places.map { SavedPlace(place = it.place, path = it.path) }, page.nextCursor)
        }

    override fun mayBeMapPlace(target: String): Boolean = coreMayBeMapPlace(target)
}

private fun AuthRequest.toLink(): SignInLink =
    use { request ->
        SignInLink(
            url = request.authorizationUrl(),
            nonce = request.callbackNonce(),
            pendingState = request.pendingState().use { it.expose() },
            signer = if (request.forPassport()) Signer.PubkyPassport else Signer.PubkyRing,
        )
    }

private fun SessionInfo.toSession() =
    AccountSession(
        publicKey = publicKey,
        homeserver = homeserver,
        typedPosts = grantsTypedPosts(capabilities),
        privateRoutes = grantsPrivateRoutes(capabilities),
    )

/** Runs a core call with its errors as [CoreFailure]. */
internal inline fun <T> mapped(call: () -> T): T =
    try {
        call()
    } catch (e: CoreException) {
        throw e.toFailure()
    }

internal fun CoreException.toFailure(): CoreFailure =
    when (this) {
        is CoreException.Network -> CoreFailure.Network(reason)
        is CoreException.RateLimited -> CoreFailure.Network(reason, busy = true)
        is CoreException.Server -> if (status.toInt() >= 500) CoreFailure.Network(reason, busy = true) else CoreFailure.Other(reason)
        is CoreException.Auth -> CoreFailure.Auth(reason)
        is CoreException.NotSignedIn -> CoreFailure.Auth("not signed in")
        is CoreException.NotFound -> CoreFailure.NotFound(reason)
        is CoreException.Cancelled -> CoreFailure.Cancelled("cancelled")
        is CoreException.Validation -> CoreFailure.Other(reason)
        is CoreException.Internal -> CoreFailure.Other(reason)
    }
