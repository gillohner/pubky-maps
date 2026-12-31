package to.pubky.maps.account

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import to.pubky.maps.cache.AccountCache
import to.pubky.maps.cache.CachedAccount
import kotlin.coroutines.CoroutineContext

const val USER = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
const val OTHER_USER = "o1gg96ewuojmopcjbz8895478wdtxtzzuxnfjjz8o8e77csa1ngo"

/** A [PubkyCore] whose answers the test gives. */
class FakePubkyCore : PubkyCore {
    private var flows = 0
    var current: SignInLink? = null
        private set
    val cancelled = mutableListOf<String>()

    /** What the next [awaitSignIn] returns or throws; awaited calls queue here. */
    val signInSteps = Channel<Result<SignInStep>>(Channel.UNLIMITED)
    var awaiting = 0
        private set
    var installed: SignInStep.SignedIn? = null

    var restore: suspend (String) -> AccountSession = { throw CoreFailure.Network("unreachable") }
    val restored = mutableListOf<String>()
    var signOutResult: suspend () -> Boolean = { true }
    var forgotten = 0
    val files = mutableMapOf<String, ByteArray>()
    var tagPaths = listOf<String>()

    /** How many paths a page of [list] holds. */
    var listPageSize = 2

    /** The files [get] was asked for, in order. */
    val gets = mutableListOf<String>()
    var bookmarks = listOf<SavedPlace>()

    /** When set, saved places are listed in these pages instead of [bookmarks] in one. */
    var bookmarkPages: List<List<SavedPlace>>? = null

    /** How many pages of [bookmarkPages] were asked for. */
    var bookmarkReads = 0

    /** How often the bookmarks were listed from their first page: once per read of the user's data. */
    var loads = 0
    var failReads: CoreFailure? = null

    /** When set, listing waits for it (a slow homeserver). */
    var listGate: CompletableDeferred<Unit>? = null

    /** Thrown by the next listing (after [listGate]), then cleared: one read that fails. */
    var listFailure: CoreFailure? = null

    /**
     * When set, the next listing (after [listGate]) keeps the job that runs it from counting as ended
     * until [JobEndHold.release] completes, then it is cleared: that job's result runs on the account
     * queue while the job is still active, as it can in the app, where the queue and the refresh run
     * on different threads.
     */
    internal var jobEndHold: JobEndHold? = null

    /** Flow [n]'s link; a Passport flow's state says so, as the core's saved state does. */
    fun link(
        n: Int,
        signer: Signer = Signer.PubkyRing,
    ) = SignInLink(
        url = "pubkyauth://signin_grant?flow=$n&secret=s$n",
        nonce = "nonce$n",
        pendingState = if (signer == Signer.PubkyPassport) "state$n-passport" else "state$n",
        signer = signer,
    )

    /** What each sign-in was started with: typed posts' folder asked for or not. */
    val signInsTypedPosts = mutableListOf<Boolean>()

    /** What approves each sign-in started. */
    val signInsSigners = mutableListOf<Signer>()

    /** Thrown by [startSignIn] when set, before minting a flow. */
    var startSignInFailure: CoreFailure? = null

    override fun startSignIn(
        typedPosts: Boolean,
        signer: Signer,
    ): SignInLink {
        signInsTypedPosts += typedPosts
        signInsSigners += signer
        startSignInFailure?.let { throw it }
        return link(++flows, signer).also { current = it }
    }

    override fun resumeSignIn(pendingState: String): SignInLink {
        val n = pendingState.removePrefix("state").substringBefore("-").toIntOrNull() ?: throw CoreFailure.Other("bad state")
        val signer = if (pendingState.endsWith("-passport")) Signer.PubkyPassport else Signer.PubkyRing
        return link(n, signer).also { current = it }
    }

    /**
     * When set, an approval [awaitSignIn] received is handed out only once this completes, and the
     * session is installed in the core first, as the core's hand-out does: a wait cancelled meanwhile
     * still installs it, and its result never arrives.
     */
    var handOut: CompletableDeferred<Unit>? = null

    override suspend fun awaitSignIn(): SignInStep {
        awaiting++
        try {
            val step = signInSteps.receive().getOrThrow()
            handOut?.let { gate ->
                withContext(NonCancellable) {
                    gate.await()
                    installed = step as? SignInStep.SignedIn
                }
                // A cancelled wait never gets the result.
                currentCoroutineContext().ensureActive()
            }
            return step
        } finally {
            awaiting--
        }
    }

    override fun cancelSignIn() {
        current?.let { cancelled += it.nonce }
        current = null
    }

    override fun ringCallback(
        url: String,
        nonce: String,
    ): RingCallback? {
        val prefix = "pubkymaps://auth/"
        if (!url.startsWith(prefix) || !url.endsWith("?nonce=$nonce")) return null
        return when (url.removePrefix(prefix).substringBefore("?")) {
            "success" -> RingCallback.Success
            "error" -> RingCallback.Error
            "cancel" -> RingCallback.Cancel
            else -> null
        }
    }

    override suspend fun installedSession(): SignInStep.SignedIn? = installed

    override suspend fun restoreSession(secret: String): AccountSession {
        restored += secret
        return restore(secret)
    }

    override suspend fun signOut(): Boolean = signOutResult()

    override fun forgetSession() {
        forgotten++
        installed = null
    }

    override suspend fun publicGet(uri: String): ByteArray {
        failReads?.let { throw it }
        return files[uri] ?: throw CoreFailure.NotFound(uri)
    }

    override suspend fun publicGetBounded(
        uri: String,
        maxBytes: Int,
    ): ByteArray {
        val bytes = publicGet(uri)
        if (bytes.size > maxBytes) throw CoreFailure.Other("the file is larger than allowed")
        return bytes
    }

    override suspend fun get(path: String): ByteArray {
        gets += path
        failReads?.let { throw it }
        return files[path] ?: throw CoreFailure.NotFound(path)
    }

    override suspend fun list(
        dir: String,
        cursor: String?,
    ): Page<String> {
        listGate?.await()
        jobEndHold?.let {
            jobEndHold = null
            it.hold()
        }
        listFailure?.let {
            listFailure = null
            throw it
        }
        failReads?.let { throw it }
        // Pages of [listPageSize], the cursor being the index of the next item. Like the homeserver, a folder
        // with nothing in it does not exist.
        val inDir = tagPaths.filter { it.startsWith(dir) }
        if (inDir.isEmpty()) throw CoreFailure.NotFound(dir)
        val from = cursor?.toInt() ?: 0
        val page = inDir.drop(from).take(listPageSize)
        return Page(page, if (page.isEmpty()) null else (from + page.size).toString())
    }

    override suspend fun listBookmarks(cursor: String?): Page<SavedPlace> {
        if (cursor == null) loads++
        failReads?.let { throw it }
        bookmarkPages?.let { pages ->
            // The cursor is the index of the next page; a page can be empty and not be the last.
            val at = cursor?.toInt() ?: 0
            bookmarkReads++
            return Page(pages.getOrElse(at) { emptyList() }, if (at + 1 < pages.size) (at + 1).toString() else null)
        }
        if (bookmarks.isEmpty()) throw CoreFailure.NotFound("/priv/social/v1/bookmarks/")
        return Page(if (cursor == null) bookmarks else emptyList(), if (cursor == null) "end" else null)
    }

    /** The core's rule, roughly: map links and web pages, not other apps' `pubky://` objects (host tests use the real one). */
    override fun mayBeMapPlace(target: String): Boolean =
        target.startsWith("geo:") || target.startsWith("https://") || target.startsWith("http://")
}

class MemorySecretStore : SecretStore {
    val values = mutableMapOf<String, String>()

    /** Thrown by [write], as by a broken Keystore. */
    var writeFailure: Exception? = null

    /** Thrown by [mark], as by a disk failure when no Keystore is needed. */
    var markFailure: Exception? = null

    /** Thrown by [read], as by a Keystore that does not answer. */
    var readFailure: Exception? = null

    /** Thrown by [delete], as by a file the system does not delete. */
    var deleteFailure: Exception? = null

    /** Called before each delete, with the name (a test takes what was stored as a process died there). */
    var beforeDelete: (String) -> Unit = {}

    /** When set, the failures above hit only these secrets. */
    var failOnly: Set<String>? = null

    private fun fails(name: String) = failOnly?.contains(name) ?: true

    override suspend fun read(name: String): String? {
        readFailure?.takeIf { fails(name) }?.let { throw it }
        return values[name]
    }

    override suspend fun write(
        name: String,
        value: String,
    ) {
        writeFailure?.takeIf { fails(name) }?.let { throw it }
        values[name] = value
    }

    override suspend fun mark(name: String) {
        markFailure?.takeIf { fails(name) }?.let { throw it }
        values[name] = ""
    }

    override suspend fun has(name: String): Boolean = name in values

    override suspend fun delete(name: String) {
        beforeDelete(name)
        deleteFailure?.takeIf { fails(name) }?.let { throw it }
        values.remove(name)
    }
}

class MemoryAccountCache : AccountCache {
    var stored: CachedAccount? = null

    override fun read(): CachedAccount? = stored

    /** Thrown by [begin], as by a full or locked database. */
    var beginFailure: Exception? = null

    override fun begin(publicKey: String) {
        beginFailure?.let { throw it }
        if (stored?.publicKey != publicKey) stored = CachedAccount(publicKey, null, null, emptyList(), emptyList())
    }

    /** Thrown by [replace], as by a full or locked database. */
    var replaceFailure: Exception? = null

    override fun replace(account: CachedAccount) {
        replaceFailure?.let { throw it }
        stored = account
    }

    /** Thrown by [clear]. */
    var clearFailure: Exception? = null

    override fun clear() {
        clearFailure?.let { throw it }
        stored = null
    }
}

/**
 * Keeps the job that a call runs in and that was launched directly in the scope whose job is
 * [scopeJob] (the controller's refresh, whose reads run in child coroutines) active until [release]
 * completes, by giving it a child that waits for it.
 */
internal class JobEndHold(
    private val scopeJob: Job,
) {
    val release = CompletableDeferred<Unit>()

    /** The job kept active. */
    var held: Job? = null
        private set

    @OptIn(ExperimentalCoroutinesApi::class) // Job.parent
    suspend fun hold() {
        var job = currentCoroutineContext().job
        while (job.parent !== scopeJob) job = checkNotNull(job.parent) { "the call does not run in the scope" }
        held = job
        CoroutineScope(currentCoroutineContext() + job).launch { release.await() }
    }
}

/** Hands what is sent to it to [inner], except while [holding]: then it keeps it until [release]. */
internal class HoldingDispatcher(
    private val inner: CoroutineDispatcher,
) : CoroutineDispatcher() {
    var holding = false
    private val kept = ArrayDeque<Pair<CoroutineContext, Runnable>>()

    val held: Int get() = kept.size

    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        if (holding) kept += context to block else inner.dispatch(context, block)
    }

    fun release() {
        holding = false
        while (kept.isNotEmpty()) kept.removeFirst().let { (context, block) -> inner.dispatch(context, block) }
    }
}
