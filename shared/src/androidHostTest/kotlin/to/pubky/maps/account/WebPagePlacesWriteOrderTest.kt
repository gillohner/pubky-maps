package to.pubky.maps.account

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import to.pubky.maps.cache.NotPlacePages
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** [PinakesWebPagePlaces] writing to the phone on a real thread, as on Android. */
class WebPagePlacesWriteOrderTest {
    @Test
    fun aSignOutDuringAWriteClearsThePhoneAfterIt() =
        runBlocking {
            val stored = BlockingNotPlacePages()
            val places =
                PinakesWebPagePlaces(rule = { true }, data = { CardData() }, now = { 0L }, remembered = stored, io = Dispatchers.IO)
            places.isPlace(ARTICLE)

            val saving = async(Dispatchers.Default) { places.save() }
            assertTrue(stored.writing.await(5, TimeUnit.SECONDS), "the write started")
            val forgetting = async(Dispatchers.Default) { places.forget() }
            // Time for the sign-out to clear the phone under the write, would it not wait for it.
            Thread.sleep(300)
            stored.gate.countDown()
            listOf(saving, forgetting).awaitAll()

            assertEquals(emptyMap(), stored.pages, "the earlier account's answer is not left on the phone")
        }
}

/** [NotPlacePages] in memory whose [write] waits for [gate], as a slow disk. */
private class BlockingNotPlacePages : NotPlacePages {
    val pages = ConcurrentHashMap<String, Long>()
    val writing = CountDownLatch(1)
    val gate = CountDownLatch(1)

    override fun read(since: Long): Map<String, Long> = pages.toMap()

    override fun write(
        notPlaces: Map<String, Long>,
        places: Set<String>,
    ) {
        writing.countDown()
        check(gate.await(5, TimeUnit.SECONDS)) { "gate never opened" }
        pages += notPlaces
        places.forEach { pages.remove(it) }
    }

    override fun clear() = pages.clear()
}
