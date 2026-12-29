package to.pubky.maps.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import coil3.disk.DiskCache
import coil3.imageDecoderEnabled
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper
import to.pubky.maps.net.CrossOriginRedirectException
import to.pubky.maps.net.SameOriginImageRedirectsKey
import to.pubky.maps.net.appImageLoader

@RunWith(RobolectricTestRunner::class)
class AppImageLoaderTest {
    @get:Rule
    val cacheFolder = TemporaryFolder()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun unrestrictedImagesFollowCrossHostRedirectWhileSameOriginRequestsRefuseAndIsolateCache() =
        runTest {
            val visited = mutableListOf<String>()
            val engine =
                MockEngine { request ->
                    visited += request.url.toString()
                    when (request.url.toString()) {
                        "https://commons.example/redirect.png" -> {
                            respond(
                                "",
                                HttpStatusCode.Found,
                                headersOf(HttpHeaders.Location, "https://upload.example/final.png"),
                            )
                        }

                        "https://upload.example/final.png" -> {
                            respond(PNG_1X1, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
                        }

                        "https://files.mangrove.reviews/same.png" -> {
                            respond(
                                "",
                                HttpStatusCode.Found,
                                headersOf(HttpHeaders.Location, "https://files.mangrove.reviews/same-target.png"),
                            )
                        }

                        "https://files.mangrove.reviews/same-target.png" -> {
                            respond(PNG_1X1, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
                        }

                        else -> {
                            respond(PNG_1X1, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
                        }
                    }
                }
            val diskCache = DiskCache.Builder().directory(cacheFolder.newFolder("coil").toOkioPath()).build()
            val loader =
                appImageLoader(context, "1.0-test", engine)
                    .newBuilder()
                    .diskCache { diskCache }
                    .imageDecoderEnabled(false)
                    .build()
            try {
                // Default image loads (place hero, Panoramax, website previews) continue following CDN redirects.
                val unrestricted =
                    loader.execute(
                        ImageRequest.Builder(context).data("https://commons.example/redirect.png").build(),
                    )
                assertTrue(unrestricted is SuccessResult)

                // A same-origin-marked load for the same URL must NOT reuse the unrestricted cache entry
                // and must refuse the cross-host redirect before touching upload.example again.
                val visitsBeforeIsolated = visited.size
                val isolatedCrossOrigin =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://commons.example/redirect.png")
                            .apply {
                                extras.set(SameOriginImageRedirectsKey, true)
                                memoryCacheKey("same-origin:https://commons.example/redirect.png")
                                diskCacheKey("same-origin:https://commons.example/redirect.png")
                            }.build(),
                    )
                assertTrue(
                    "Expected isolated cross-origin request to fail, got $isolatedCrossOrigin",
                    isolatedCrossOrigin is ErrorResult,
                )
                assertTrue((isolatedCrossOrigin as ErrorResult).throwable is CrossOriginRedirectException)
                assertEquals(
                    listOf("https://commons.example/redirect.png"),
                    visited.drop(visitsBeforeIsolated),
                )

                // Same-origin redirect on a marked review photo still works.
                val sameOriginResult =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://files.mangrove.reviews/same.png")
                            .apply {
                                extras.set(SameOriginImageRedirectsKey, true)
                                memoryCacheKey("same-origin:https://files.mangrove.reviews/same.png")
                                diskCacheKey("same-origin:https://files.mangrove.reviews/same.png")
                            }.build(),
                    )
                assertTrue(sameOriginResult is SuccessResult)

                // Local file/content URIs marked for same-origin loading are rejected before Coil's local fetchers.
                val fileResult =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("file:///data/local/tmp/secret.png")
                            .apply { extras.set(SameOriginImageRedirectsKey, true) }
                            .build(),
                    )
                assertTrue(fileResult is ErrorResult)
                assertTrue((fileResult as ErrorResult).throwable is CrossOriginRedirectException)
            } finally {
                loader.shutdown()
                diskCache.shutdown()
                ShadowLooper.idleMainLooper()
            }
        }

    private companion object {
        val PNG_1X1 =
            byteArrayOf(
                137.toByte(),
                80,
                78,
                71,
                13,
                10,
                26,
                10,
                0,
                0,
                0,
                13,
                73,
                72,
                68,
                82,
                0,
                0,
                0,
                1,
                0,
                0,
                0,
                1,
                8,
                6,
                0,
                0,
                0,
                31,
                21,
                196.toByte(),
                137.toByte(),
                0,
                0,
                0,
                13,
                73,
                68,
                65,
                84,
                120,
                156.toByte(),
                99,
                248.toByte(),
                207.toByte(),
                192.toByte(),
                240.toByte(),
                31,
                0,
                5,
                0,
                1,
                255.toByte(),
                137.toByte(),
                153.toByte(),
                61,
                29,
                0,
                0,
                0,
                0,
                73,
                69,
                78,
                68,
                174.toByte(),
                66,
                96,
                130.toByte(),
            )
    }
}
