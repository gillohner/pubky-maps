package to.pubky.maps.offline.regions

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import to.pubky.maps.net.NetworkKind
import kotlin.test.Test
import kotlin.test.assertNotNull

/**
 * The download engine on real threads while the network comes and goes and the user pauses and
 * resumes: every stop lands somewhere in a try, also between a file's check and its record. Each
 * round must end with the region on the phone; a deadlock between the engine's two locks would
 * leave it waiting (the round's timeout fails the test).
 */
class RegionDownloadsStressTest {
    @Test
    fun stopsAtAnyMomentNeverHangTheEngine() =
        runBlocking {
            repeat(40) { round ->
                // A real folder: the fake file system is not made for several threads at once.
                val fileSystem = FileSystem.SYSTEM
                val folder = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "region-stress-${System.nanoTime()}"
                val network = MutableStateFlow(NetworkKind.Unmetered)
                val files = mutableMapOf<String, ByteArray>()
                val job = SupervisorJob()
                val scope = CoroutineScope(job + Dispatchers.Default)
                val fetch =
                    RegionFetch { url, offset, size, sink ->
                        val bytes = files[url] ?: return@RegionFetch FetchResult.Unavailable("gone", gone = true)
                        var at = offset.toInt()
                        while (at < size) {
                            val count = minOf(64, size.toInt() - at)
                            sink.write(bytes.copyOfRange(at, at + count), count)
                            at += count
                            yield()
                        }
                        FetchResult.Done
                    }
                val downloads =
                    RegionDownloads(fileSystem, { folder }, { null }, scope, fetch, network, MutableStateFlow(false))
                downloads.start()
                val packFiles =
                    (1..6).map { i ->
                        val bytes = ByteArray(256 + i) { (it * i + round).toByte() }
                        val name = "r$round-$i.pmtiles"
                        files["https://p/$name"] = bytes
                        PackFile("tiles", name, "https://p/$name", bytes.size.toLong(), bytes.toByteString().sha256().hex())
                    }
                val pack = RegionPack("r$round", "R", emptyList(), 0.0, 0.0, 1.0, 1.0, packFiles, built = 1)
                downloads.download(pack, null, anyNetwork = true)
                // The network and the user stop and start it, at random moments, while files finish.
                val noise =
                    scope.launch {
                        val random = kotlin.random.Random(round)
                        while (true) {
                            when (random.nextInt(3)) {
                                0 -> network.value = NetworkKind.None
                                1 -> network.value = NetworkKind.Unmetered
                                else -> downloads.pause(pack.id).join().also { downloads.resume(pack.id).join() }
                            }
                            delay(random.nextLong(0, 3))
                        }
                    }
                delay(150)
                noise.cancel()
                network.value = NetworkKind.Unmetered
                downloads.resume(pack.id)
                val done = withTimeoutOrNull(20_000) { downloads.state.first { it.installed(pack.id) != null } }
                job.cancelAndJoin()
                fileSystem.deleteRecursively(folder)
                assertNotNull(done, "round $round: the engine stopped answering (${downloads.state.value.downloads})")
            }
        }
}
