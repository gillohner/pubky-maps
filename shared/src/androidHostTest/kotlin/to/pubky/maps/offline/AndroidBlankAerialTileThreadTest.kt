package to.pubky.maps.offline

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.maplibre.compose.resource.MapResourceLoad
import java.util.concurrent.Executors
import kotlin.test.Test
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class AndroidBlankAerialTileThreadTest {
    @Test
    fun aerialTileFilteringRunsOffTheCallersMainThread() {
        val ignUrl =
            "https://data.geopf.fr/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=ORTHOIMAGERY.ORTHOPHOTOS" +
                "&STYLE=normal&FORMAT=image/jpeg&TILEMATRIXSET=PM&TILEMATRIX=13&TILEROW=2862&TILECOL=4268"
        var filterThreadName = ""
        val engine = MockEngine { respond(byteArrayOf(1, 2, 3), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/jpeg")) }
        val resources =
            OfflineMapResources(
                { HttpClient(engine) { expectSuccess = false } },
                downloading = { false },
                offlineMode = { false },
                aerialTileFilter = { _, _ ->
                    filterThreadName = Thread.currentThread().name
                    AerialTileFilter.TransparentPng(byteArrayOf(4, 5, 6))
                },
            )
        val mainExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "main-test-thread") }
        try {
            val loaded =
                runBlocking(mainExecutor.asCoroutineDispatcher()) {
                    resources.load(offline = false, url = ignUrl, style = false)
                }
            assertTrue(loaded is MapResourceLoad.Bytes)
            assertTrue(filterThreadName.isNotEmpty())
            assertNotEquals("main-test-thread", filterThreadName)
        } finally {
            mainExecutor.shutdown()
        }
    }
}
