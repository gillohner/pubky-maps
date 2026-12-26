package to.pubky.maps.account

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import to.pubky.maps.cache.NotPlacePages
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** [PinakesWebPagePlaces] writing to the phone on a real thread, as on Android. */
class WebPagePlacesWriteOrderTest {
    @Test
    fun aSignOutDuringAWriteClearsThePhoneAfterIt() =
        runBlocking {
            val stored = BlockingNotPlacePages()
            val places =
                PinakesWebPagePlaces(
                    rule = { true },
                    data = { CardData() },
                    now = { 0L },
                    remembered = stored,
                    io = Dispatchers.Unconfined,
                )
            places.isPlace(ARTICLE)

            val saving = async(Dispatchers.IO) { places.save() }
            val forgetting =
                try {
                    assertTrue(stored.writing.await(5, TimeUnit.SECONDS), "the write started")
                    // UNDISPATCHED + Unconfined io runs forget() synchronously up to writing.withLock (so it
                    // is parked on the mutex if guarded, or runs clear() immediately before gate opens if not).
                    val started = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { places.forget() }
                    assertEquals(1L, stored.cleared.count, "sign-out waits for the in-flight write before clearing")
                    assertTrue(started.isActive, "sign-out is still waiting on the write")
                    started
                } finally {
                    stored.gate.countDown()
                }
            listOf(saving, forgetting).awaitAll()

            assertEquals(0L, stored.cleared.count, "sign-out cleared the phone after the write ended")
            assertEquals(emptyMap(), stored.pages, "the earlier account's answer is not left on the phone")
        }

    @Test
    fun answersAndNewReadsDoNotWaitForAWrite() =
        runBlocking {
            val stored = BlockingNotPlacePages()
            val places =
                PinakesWebPagePlaces(rule = { true }, data = { CardData() }, now = { 0L }, remembered = stored, io = Dispatchers.IO)
            places.isPlace(ARTICLE)

            val saving = async(Dispatchers.Default) { places.save() }
            try {
                assertTrue(stored.writing.await(5, TimeUnit.SECONDS), "the write started")
                // The write is held by the gate: a look at the answers or a new card read that waited
                // for the write would time out.
                val known = withTimeoutOrNull(1.seconds) { places.known(ARTICLE) }
                assertEquals(PageAnswer.NotPlace, known, "the kept answer is read while the phone is written")
                val read = withTimeoutOrNull(1.seconds) { places.isPlace(MUSEUM) }
                assertEquals(true, read, "a page's card is read while the phone is written")
                assertTrue(saving.isActive, "the write was still held")
            } finally {
                stored.gate.countDown()
            }
            saving.await()

            assertEquals(setOf(ARTICLE), stored.pages.keys, "the held write ended")
        }
}

/** [NotPlacePages] in memory whose [write] waits for [gate], as a slow disk. */
private class BlockingNotPlacePages : NotPlacePages {
    val pages = ConcurrentHashMap<String, Long>()
    val writing = CountDownLatch(1)
    val gate = CountDownLatch(1)
    val cleared = CountDownLatch(1)

    override fun read(since: Long): Map<String, Long> = pages.toMap()

    override fun write(
        notPlaces: Map<String, Long>,
        places: Set<String>,
    ) {
        writing.countDown()
        check(gate.await(10, TimeUnit.SECONDS)) { "gate never opened" }
        pages += notPlaces
        places.forEach { pages.remove(it) }
    }

    override fun clear() {
        pages.clear()
        cleared.countDown()
    }
}
