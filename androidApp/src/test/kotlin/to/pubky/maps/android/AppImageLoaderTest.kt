package to.pubky.maps.android

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import coil3.disk.DiskCache
import coil3.imageDecoderEnabled
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toUri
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
import to.pubky.maps.net.AllowedPhotoOriginKey
import to.pubky.maps.net.CrossOriginRedirectException
import to.pubky.maps.net.PublicPhotoRedirectsKey
import to.pubky.maps.net.SameOriginImageRedirectsKey
import to.pubky.maps.net.UnsafePhotoRedirectException
import to.pubky.maps.net.appImageLoader
import to.pubky.maps.net.publicPhotoImageHttpClient
import to.pubky.maps.net.sameOriginImageHttpClient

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

                // A same-origin-marked load for the same URL must NOT reuse the unrestricted memory or disk cache
                // entries even when the caller sets only SameOriginImageRedirectsKey (no caller cache keys).
                val visitsBeforeMemoryIsolated = visited.size
                val memoryIsolatedCrossOrigin =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://commons.example/redirect.png")
                            .apply { extras.set(SameOriginImageRedirectsKey, true) }
                            .build(),
                    )
                assertTrue(
                    "Expected memory-isolated cross-origin request to fail, got $memoryIsolatedCrossOrigin",
                    memoryIsolatedCrossOrigin is ErrorResult,
                )
                assertTrue((memoryIsolatedCrossOrigin as ErrorResult).throwable is CrossOriginRedirectException)
                assertEquals(
                    listOf("https://commons.example/redirect.png"),
                    visited.drop(visitsBeforeMemoryIsolated),
                )

                // Clearing the memory cache leaves the unrestricted disk cache entry; same-origin must miss it too.
                loader.memoryCache?.clear()
                val visitsBeforeDiskIsolated = visited.size
                val diskIsolatedCrossOrigin =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://commons.example/redirect.png")
                            .apply { extras.set(SameOriginImageRedirectsKey, true) }
                            .build(),
                    )
                assertTrue(
                    "Expected disk-isolated cross-origin request to fail, got $diskIsolatedCrossOrigin",
                    diskIsolatedCrossOrigin is ErrorResult,
                )
                assertTrue((diskIsolatedCrossOrigin as ErrorResult).throwable is CrossOriginRedirectException)
                assertEquals(
                    listOf("https://commons.example/redirect.png"),
                    visited.drop(visitsBeforeDiskIsolated),
                )

                // Same-origin redirect on a marked review photo succeeds and caches for later same-origin loads,
                // without sharing cache entries with unrestricted loads of the same URL.
                val visitsBeforeSameOrigin = visited.size
                val sameOriginResult =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://files.mangrove.reviews/same.png")
                            .apply { extras.set(SameOriginImageRedirectsKey, true) }
                            .build(),
                    )
                assertTrue(sameOriginResult is SuccessResult)
                assertEquals(
                    listOf("https://files.mangrove.reviews/same.png", "https://files.mangrove.reviews/same-target.png"),
                    visited.drop(visitsBeforeSameOrigin),
                )

                val visitsBeforeSameOriginHit = visited.size
                val sameOriginCached =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://files.mangrove.reviews/same.png".toUri())
                            .apply { extras.set(SameOriginImageRedirectsKey, true) }
                            .build(),
                    )
                assertTrue(sameOriginCached is SuccessResult)
                assertEquals(emptyList<String>(), visited.drop(visitsBeforeSameOriginHit))

                // Unrestricted requests miss the same-origin cache and cannot spoof the internal cache key
                // extra or disk-cache prefix.
                val visitsBeforeUnrestrictedMiss = visited.size
                val unrestrictedAfterSameOrigin =
                    loader.execute(
                        ImageRequest.Builder(context).data("https://files.mangrove.reviews/same.png").build(),
                    )
                assertTrue(unrestrictedAfterSameOrigin is SuccessResult)
                assertEquals(
                    listOf("https://files.mangrove.reviews/same.png", "https://files.mangrove.reviews/same-target.png"),
                    visited.drop(visitsBeforeUnrestrictedMiss),
                )

                val sameOriginSpoofSeed =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://files.mangrove.reviews/spoof-target.png")
                            .apply { extras.set(SameOriginImageRedirectsKey, true) }
                            .build(),
                    )
                assertTrue(sameOriginSpoofSeed is SuccessResult)

                val visitsBeforeSpoofedUnrestricted = visited.size
                val spoofedUnrestricted =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://files.mangrove.reviews/spoof-target.png")
                            .memoryCacheKeyExtra("pubky#sameOrigin", "1")
                            .diskCacheKey("same-origin:https://files.mangrove.reviews/spoof-target.png")
                            .build(),
                    )
                assertTrue(spoofedUnrestricted is SuccessResult)
                assertEquals(
                    listOf("https://files.mangrove.reviews/spoof-target.png"),
                    visited.drop(visitsBeforeSpoofedUnrestricted),
                )

                // Non-network URIs marked for same-origin loading are rejected before Coil's local fetchers.
                val blockedUris =
                    listOf(
                        "file:///data/local/tmp/secret.png",
                        "content://media/external/1",
                        "data:image/png;base64,AA==",
                    )
                for (blockedUri in blockedUris) {
                    val refused =
                        loader.execute(
                            ImageRequest
                                .Builder(context)
                                .data(blockedUri)
                                .apply { extras.set(SameOriginImageRedirectsKey, true) }
                                .build(),
                        )
                    assertTrue("Expected $blockedUri to fail, got $refused", refused is ErrorResult)
                    assertTrue((refused as ErrorResult).throwable is CrossOriginRedirectException)
                }
            } finally {
                loader.shutdown()
                diskCache.shutdown()
                ShadowLooper.idleMainLooper()
            }
        }

    @Test
    fun explicitCallerCacheKeysStillIsolateSameOriginRequestsFromUnrestrictedLoads() =
        runTest {
            val engine =
                MockEngine { request ->
                    when (request.url.toString()) {
                        "https://commons.example/redirect.png" -> {
                            respond(
                                "",
                                HttpStatusCode.Found,
                                headersOf(HttpHeaders.Location, "https://upload.example/final.png"),
                            )
                        }

                        else -> {
                            respond(PNG_1X1, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
                        }
                    }
                }
            val diskCache = DiskCache.Builder().directory(cacheFolder.newFolder("coil-explicit").toOkioPath()).build()
            val loader =
                appImageLoader(context, "1.0-test", engine)
                    .newBuilder()
                    .diskCache { diskCache }
                    .imageDecoderEnabled(false)
                    .build()
            try {
                val unrestricted =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://commons.example/redirect.png")
                            .memoryCacheKey("custom-mem")
                            .diskCacheKey("custom-disk")
                            .build(),
                    )
                assertTrue(unrestricted is SuccessResult)

                val sameOriginMemoryMiss =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://commons.example/redirect.png")
                            .memoryCacheKey("custom-mem")
                            .diskCacheKey("custom-disk")
                            .apply { extras.set(SameOriginImageRedirectsKey, true) }
                            .build(),
                    )
                assertTrue(sameOriginMemoryMiss is ErrorResult)
                assertTrue((sameOriginMemoryMiss as ErrorResult).throwable is CrossOriginRedirectException)

                loader.memoryCache?.clear()
                val sameOriginDiskMiss =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://commons.example/redirect.png")
                            .memoryCacheKey("custom-mem")
                            .diskCacheKey("custom-disk")
                            .apply { extras.set(SameOriginImageRedirectsKey, true) }
                            .build(),
                    )
                assertTrue(sameOriginDiskMiss is ErrorResult)
                assertTrue((sameOriginDiskMiss as ErrorResult).throwable is CrossOriginRedirectException)
            } finally {
                loader.shutdown()
                diskCache.shutdown()
                ShadowLooper.idleMainLooper()
            }
        }

    @Test
    fun sameOriginHttpClientIsBuiltLazilyOnFirstReviewPhotoLoad() =
        runTest {
            val engine = MockEngine { respond(PNG_1X1, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png")) }
            var sameOriginClientsCreated = 0
            val diskCache = DiskCache.Builder().directory(cacheFolder.newFolder("coil-lazy").toOkioPath()).build()
            val loader =
                appImageLoader(
                    context = context,
                    appVersion = "1.0-test",
                    engine = engine,
                    createSameOriginClient = {
                        sameOriginClientsCreated += 1
                        sameOriginImageHttpClient("1.0-test", engine)
                    },
                ).newBuilder()
                    .diskCache { diskCache }
                    .imageDecoderEnabled(false)
                    .build()
            try {
                assertEquals(0, sameOriginClientsCreated)

                val normal =
                    loader.execute(
                        ImageRequest.Builder(context).data("https://commons.example/ok.png").build(),
                    )
                assertTrue(normal is SuccessResult)
                assertEquals(0, sameOriginClientsCreated)

                val refusedFile =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("file:///data/local/tmp/secret.png")
                            .apply { extras.set(SameOriginImageRedirectsKey, true) }
                            .build(),
                    )
                assertTrue(refusedFile is ErrorResult)
                assertEquals(0, sameOriginClientsCreated)

                val firstReviewPhoto =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://files.mangrove.reviews/one.png")
                            .apply { extras.set(SameOriginImageRedirectsKey, true) }
                            .build(),
                    )
                assertTrue(firstReviewPhoto is SuccessResult)
                assertEquals(1, sameOriginClientsCreated)

                val secondReviewPhoto =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://files.mangrove.reviews/two.png")
                            .apply { extras.set(SameOriginImageRedirectsKey, true) }
                            .build(),
                    )
                assertTrue(secondReviewPhoto is SuccessResult)
                assertEquals(1, sameOriginClientsCreated)

                // A fresh loader serving a disk-cached same-origin photo does not construct the client either.
                var freshLoaderClientsCreated = 0
                val freshLoader =
                    appImageLoader(
                        context = context,
                        appVersion = "1.0-test",
                        engine = engine,
                        createSameOriginClient = {
                            freshLoaderClientsCreated += 1
                            sameOriginImageHttpClient("1.0-test", engine)
                        },
                    ).newBuilder()
                        .diskCache { diskCache }
                        .imageDecoderEnabled(false)
                        .build()
                try {
                    val diskHit =
                        freshLoader.execute(
                            ImageRequest
                                .Builder(context)
                                .data("https://files.mangrove.reviews/one.png")
                                .apply { extras.set(SameOriginImageRedirectsKey, true) }
                                .build(),
                        )
                    assertTrue(diskHit is SuccessResult)
                    assertEquals(0, freshLoaderClientsCreated)
                } finally {
                    freshLoader.shutdown()
                }
            } finally {
                loader.shutdown()
                diskCache.shutdown()
                ShadowLooper.idleMainLooper()
            }
        }

    @Test
    fun publicPhotoRequestsAllowPublicRedirectsRefuseLocalRedirectsAndIsolateCaches() =
        runTest {
            val visited = mutableListOf<String>()
            val engine =
                MockEngine { request ->
                    visited += request.url.toString()
                    when (request.url.toString()) {
                        "https://commons.example/redirect.png" -> {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://upload.example/final.png"))
                        }

                        "https://evil.example/to-local.png" -> {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://127.0.0.1/secret.png"))
                        }

                        "https://public.example/to-local.png" -> {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://127.0.0.1:18492/secret.png"))
                        }

                        "http://127.0.0.1:18492/bounce.png" -> {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://public.example/bounce-mid.png"))
                        }

                        "https://public.example/bounce-mid.png" -> {
                            respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://127.0.0.1:18492/secret.png"))
                        }

                        else -> {
                            respond(PNG_1X1, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
                        }
                    }
                }
            var sameOriginClientsCreated = 0
            var publicPhotoClientsCreated = 0
            val diskCache = DiskCache.Builder().directory(cacheFolder.newFolder("coil-public").toOkioPath()).build()
            val loader =
                appImageLoader(
                    context = context,
                    appVersion = "1.0-test",
                    engine = engine,
                    createSameOriginClient = {
                        sameOriginClientsCreated += 1
                        sameOriginImageHttpClient("1.0-test", engine)
                    },
                    createPublicPhotoClient = {
                        publicPhotoClientsCreated += 1
                        publicPhotoImageHttpClient("1.0-test", engine)
                    },
                ).newBuilder()
                    .diskCache { diskCache }
                    .imageDecoderEnabled(false)
                    .build()
            try {
                // Unrestricted load caches https://evil.example/to-local.png in memory and disk.
                val unrestrictedLocal =
                    loader.execute(ImageRequest.Builder(context).data("https://evil.example/to-local.png").build())
                assertTrue(unrestrictedLocal is SuccessResult)
                assertEquals(0, publicPhotoClientsCreated)

                // PublicPhotoRedirectsKey must miss both memory and disk cache of unrestricted loads.
                visited.clear()
                val publicMemoryMiss =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://evil.example/to-local.png")
                            .apply { extras.set(PublicPhotoRedirectsKey, true) }
                            .build(),
                    )
                assertTrue(publicMemoryMiss is ErrorResult)
                assertTrue((publicMemoryMiss as ErrorResult).throwable is UnsafePhotoRedirectException)
                assertEquals(listOf("https://evil.example/to-local.png"), visited)
                assertEquals(1, publicPhotoClientsCreated)

                loader.memoryCache?.clear()
                visited.clear()
                val publicDiskMiss =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://evil.example/to-local.png")
                            .apply { extras.set(PublicPhotoRedirectsKey, true) }
                            .build(),
                    )
                assertTrue(publicDiskMiss is ErrorResult)
                assertTrue((publicDiskMiss as ErrorResult).throwable is UnsafePhotoRedirectException)
                assertEquals(listOf("https://evil.example/to-local.png"), visited)

                // Cross-origin public HTTPS redirect succeeds for PublicPhotoRedirectsKey...
                visited.clear()
                val publicCrossOrigin =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://commons.example/redirect.png")
                            .apply { extras.set(PublicPhotoRedirectsKey, true) }
                            .build(),
                    )
                assertTrue(publicCrossOrigin is SuccessResult)
                assertEquals(
                    listOf("https://commons.example/redirect.png", "https://upload.example/final.png"),
                    visited,
                )

                // ...and does NOT satisfy SameOriginImageRedirectsKey in memory or disk cache.
                visited.clear()
                val sameOriginAfterPublic =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://commons.example/redirect.png")
                            .apply { extras.set(SameOriginImageRedirectsKey, true) }
                            .build(),
                    )
                assertTrue(sameOriginAfterPublic is ErrorResult)
                assertTrue((sameOriginAfterPublic as ErrorResult).throwable is CrossOriginRedirectException)
                assertEquals(listOf("https://commons.example/redirect.png"), visited)
                assertEquals(1, sameOriginClientsCreated)

                loader.memoryCache?.clear()
                visited.clear()
                val sameOriginDiskMissAfterPublic =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://commons.example/redirect.png")
                            .apply { extras.set(SameOriginImageRedirectsKey, true) }
                            .build(),
                    )
                assertTrue(sameOriginDiskMissAfterPublic is ErrorResult)
                assertTrue((sameOriginDiskMissAfterPublic as ErrorResult).throwable is CrossOriginRedirectException)

                // A local Panoramax origin does NOT leak into un-scoped PublicPhotoRedirectsKey caches.
                visited.clear()
                val localOriginOk =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("http://127.0.0.1:18492/thumb.png")
                            .apply {
                                extras.set(PublicPhotoRedirectsKey, true)
                                extras.set(AllowedPhotoOriginKey, "http://127.0.0.1:18492")
                            }.build(),
                    )
                assertTrue(localOriginOk is SuccessResult)

                val unScopedLocalRejected =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("http://127.0.0.1:18492/thumb.png")
                            .apply { extras.set(PublicPhotoRedirectsKey, true) }
                            .build(),
                    )
                assertTrue(unScopedLocalRejected is ErrorResult)
                assertTrue((unScopedLocalRejected as ErrorResult).throwable is UnsafePhotoRedirectException)

                loader.memoryCache?.clear()
                val unScopedLocalDiskRejected =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("http://127.0.0.1:18492/thumb.png")
                            .apply { extras.set(PublicPhotoRedirectsKey, true) }
                            .build(),
                    )
                assertTrue(unScopedLocalDiskRejected is ErrorResult)
                assertTrue((unScopedLocalDiskRejected as ErrorResult).throwable is UnsafePhotoRedirectException)

                // A public photo while AllowedPhotoOriginKey is set does not get the local exception
                // and shares the public cache bucket rather than an origin-scoped bucket.
                visited.clear()
                val publicWithLocalKeyRefused =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://public.example/to-local.png")
                            .apply {
                                extras.set(PublicPhotoRedirectsKey, true)
                                extras.set(AllowedPhotoOriginKey, "http://127.0.0.1:18492")
                            }.build(),
                    )
                assertTrue(publicWithLocalKeyRefused is ErrorResult)
                assertTrue((publicWithLocalKeyRefused as ErrorResult).throwable is UnsafePhotoRedirectException)
                assertEquals(listOf("https://public.example/to-local.png"), visited)

                visited.clear()
                val bounceRefused =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("http://127.0.0.1:18492/bounce.png")
                            .apply {
                                extras.set(PublicPhotoRedirectsKey, true)
                                extras.set(AllowedPhotoOriginKey, "http://127.0.0.1:18492")
                            }.build(),
                    )
                assertTrue(bounceRefused is ErrorResult)
                assertTrue((bounceRefused as ErrorResult).throwable is UnsafePhotoRedirectException)
                assertEquals(
                    listOf("http://127.0.0.1:18492/bounce.png", "https://public.example/bounce-mid.png"),
                    visited,
                )

                visited.clear()
                val publicMemoryHitWithLocalKey =
                    loader.execute(
                        ImageRequest
                            .Builder(context)
                            .data("https://commons.example/redirect.png")
                            .apply {
                                extras.set(PublicPhotoRedirectsKey, true)
                                extras.set(AllowedPhotoOriginKey, "http://127.0.0.1:18492")
                            }.build(),
                    )
                assertTrue(publicMemoryHitWithLocalKey is SuccessResult)
                assertEquals(emptyList<String>(), visited)

                // Non-network URIs are rejected before Coil's local fetchers.
                for (blockedUri in listOf("file:///data/local/tmp/secret.png", "content://media/external/1")) {
                    val refused =
                        loader.execute(
                            ImageRequest
                                .Builder(context)
                                .data(blockedUri)
                                .apply { extras.set(PublicPhotoRedirectsKey, true) }
                                .build(),
                        )
                    assertTrue(refused is ErrorResult)
                    assertTrue((refused as ErrorResult).throwable is UnsafePhotoRedirectException)
                }

                // Fresh loader serving a disk-cached public photo does not construct publicPhotoClient.
                var freshPublicClientsCreated = 0
                val freshLoader =
                    appImageLoader(
                        context = context,
                        appVersion = "1.0-test",
                        engine = engine,
                        createPublicPhotoClient = {
                            freshPublicClientsCreated += 1
                            publicPhotoImageHttpClient("1.0-test", engine)
                        },
                    ).newBuilder()
                        .diskCache { diskCache }
                        .imageDecoderEnabled(false)
                        .build()
                try {
                    val diskHit =
                        freshLoader.execute(
                            ImageRequest
                                .Builder(context)
                                .data("https://commons.example/redirect.png")
                                .apply { extras.set(PublicPhotoRedirectsKey, true) }
                                .build(),
                        )
                    assertTrue(diskHit is SuccessResult)
                    val diskHitWithLocalKey =
                        freshLoader.execute(
                            ImageRequest
                                .Builder(context)
                                .data("https://commons.example/redirect.png")
                                .apply {
                                    extras.set(PublicPhotoRedirectsKey, true)
                                    extras.set(AllowedPhotoOriginKey, "http://127.0.0.1:18492")
                                }.build(),
                        )
                    assertTrue(diskHitWithLocalKey is SuccessResult)
                    assertEquals(0, freshPublicClientsCreated)
                } finally {
                    freshLoader.shutdown()
                }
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
