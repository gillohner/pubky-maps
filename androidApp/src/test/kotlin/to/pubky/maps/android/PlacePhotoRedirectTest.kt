package to.pubky.maps.android

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.disk.DiskCache
import coil3.imageDecoderEnabled
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.net.appImageLoader
import to.pubky.maps.place.LocalRemoteImage
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePhoto
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.StreetLink
import to.pubky.maps.place.StreetLinkKind
import to.pubky.maps.place.StreetPhoto
import to.pubky.maps.place.StreetViewRoute
import to.pubky.maps.place.StreetWalk
import to.pubky.maps.place.StreetWalkSource
import to.pubky.maps.place.WebsitePreview
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.ui.PubkyMapsTheme
import java.util.Collections

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
@OptIn(DelicateCoilApi::class)
class PlacePhotoRedirectTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val cacheFolder = TemporaryFolder()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private var activeLoader: ImageLoader? = null
    private var activeDiskCache: DiskCache? = null
    private var activeWalkScope: CoroutineScope? = null

    @After
    fun tearDownLoader() {
        activeWalkScope?.cancel()
        activeWalkScope = null
        SingletonImageLoader.reset()
        activeLoader?.shutdown()
        activeLoader = null
        activeDiskCache?.shutdown()
        activeDiskCache = null
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun cardWebsitePreviewAndStreetPhotosFollowPublicRedirectsAndRefuseLocalRedirects() {
        runPlaceAndStreetScenario(prewarmUnrestricted = false)
    }

    @Test
    fun prewarmedUnrestrictedCacheDoesNotBypassPublicRedirectIsolation() {
        runPlaceAndStreetScenario(prewarmUnrestricted = true)
    }

    private fun runPlaceAndStreetScenario(prewarmUnrestricted: Boolean) {
        val localOrigin = "http://127.0.0.1:18492"
        val visited = Collections.synchronizedList(mutableListOf<String>())
        val engine =
            MockEngine { request ->
                val url = request.url.toString()
                visited += url
                when (url) {
                    "https://commons.example/card-ok.png" -> {
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://upload.example/card-final.png"))
                    }

                    "https://evil.example/card-local.png" -> {
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://127.0.0.1/card-leaked.png"))
                    }

                    "https://preview.example/hero-local.png" -> {
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://192.168.1.1/preview-leaked.png"))
                    }

                    "https://api.panoramax.example/thumb-ok.jpg" -> {
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://storage.example/thumb-final.jpg"))
                    }

                    "https://api.panoramax.example/thumb-local.jpg" -> {
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://localhost/thumb-leaked.jpg"))
                    }

                    "$localOrigin/section-thumb.png" -> {
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/section-thumb-v2.png"))
                    }

                    "$localOrigin/section-escape.png" -> {
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://127.0.0.1:9050/section-leaked.png"))
                    }

                    "https://nexus.example/attachment/feed" -> {
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://127.0.0.1:9000/cdn-attachment.jpg"))
                    }

                    else -> {
                        respond(PNG_1X1, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
                    }
                }
            }
        val diskCache =
            DiskCache
                .Builder()
                .directory(cacheFolder.newFolder(if (prewarmUnrestricted) "coil-prewarm" else "coil").toOkioPath())
                .build()
                .also { activeDiskCache = it }
        val loader =
            appImageLoader(context, "1.0-test", engine)
                .newBuilder()
                .diskCache { diskCache }
                .imageDecoderEnabled(false)
                .build()
                .also { activeLoader = it }
        if (prewarmUnrestricted) {
            runTest {
                for (url in listOf(
                    "https://evil.example/card-local.png",
                    "https://preview.example/hero-local.png",
                    "https://api.panoramax.example/thumb-local.jpg",
                )) {
                    assertTrue(loader.execute(ImageRequest.Builder(context).data(url).build()) is SuccessResult)
                }
            }
            visited.clear()
        }
        SingletonImageLoader.setUnsafe(loader)

        val failedUrls = Collections.synchronizedList(mutableListOf<String>())
        val placeContext =
            PlacePageContext(
                now = LocalDateTime(2026, 12, 24, 13, 0),
                nowMillis = 1_798_117_200_000L,
                timeZone = TimeZone.of("Europe/Zurich"),
                language = "en",
                distance = "790 m",
            )
        val place =
            PlaceRef(
                uri = "https://www.openstreetmap.org/node/1924110438",
                name = "Famiglia Tremonte",
                point = GeoPoint(47.369829, 8.5207027),
                osm = OsmId(OsmType.Node, 1924110438),
                source = PlaceSource.Map,
                address = "Schöneggstrasse 14, 8004 Zürich",
                category = "Café",
            )
        val cardOkPage =
            PlacePageState(
                place = place,
                card =
                    PlaceCardInfo(
                        id = "c1",
                        uri = place.uri,
                        name = "Famiglia Tremonte",
                        type = "Cafe",
                        category = "amenity/cafe",
                        address = "Schöneggstrasse 14, 8004 Zürich",
                        lat = 47.369829,
                        lon = 8.5207027,
                        description = null,
                        image = "https://commons.example/card-ok.png",
                        credits = emptyList(),
                        attribution = null,
                        alsoOn = emptyList(),
                        refs = emptyList(),
                        collections = 0,
                        facts = emptyMap(),
                    ),
                photos =
                    listOf(
                        PlacePhoto(
                            author = "alice",
                            url = "https://nexus.example/attachment/main",
                            thumbnailUrl = "https://nexus.example/attachment/feed",
                        ),
                    ),
            )
        val publicStreetPhotos =
            listOf(
                StreetPhoto(
                    id = "00000000-0000-4000-8000-000000000001",
                    thumbnailUrl = "https://api.panoramax.example/thumb-ok.jpg",
                    viewerUrl = "https://api.panoramax.example/#focus=pic&pic=00000000-0000-4000-8000-000000000001",
                    author = "Alice",
                    taken = "Jul 2025",
                    licence = null,
                    licenceUrl = null,
                ),
                StreetPhoto(
                    id = "00000000-0000-4000-8000-000000000002",
                    thumbnailUrl = "https://api.panoramax.example/thumb-local.jpg",
                    viewerUrl = "https://api.panoramax.example/#focus=pic&pic=00000000-0000-4000-8000-000000000002",
                    author = "Bob",
                    taken = "Jul 2025",
                    licence = null,
                    licenceUrl = null,
                ),
            )
        val localSectionPhotos =
            listOf(
                StreetPhoto(
                    id = "00000000-0000-4000-8000-000000000003",
                    thumbnailUrl = "$localOrigin/section-thumb.png",
                    viewerUrl = "$localOrigin/#focus=pic&pic=00000000-0000-4000-8000-000000000003",
                    author = "Fixtures",
                    taken = "Jul 2025",
                    licence = null,
                    licenceUrl = null,
                    sourceOrigin = localOrigin,
                ),
                StreetPhoto(
                    id = "00000000-0000-4000-8000-000000000004",
                    thumbnailUrl = "$localOrigin/section-escape.png",
                    viewerUrl = "$localOrigin/#focus=pic&pic=00000000-0000-4000-8000-000000000004",
                    author = "Fixtures",
                    taken = "Jul 2025",
                    licence = null,
                    licenceUrl = null,
                    sourceOrigin = localOrigin,
                ),
            )
        val localCardAndPreviewPage =
            PlacePageState(
                place = place,
                card =
                    cardOkPage.card?.copy(
                        image = "https://evil.example/card-local.png",
                        facts = mapOf("website" to "https://preview.example/"),
                    ),
                websitePreview =
                    WebsitePreview(
                        url = "https://preview.example/",
                        siteName = "Preview Site",
                        text = "Site text",
                        imageUrl = "https://preview.example/hero-local.png",
                    ),
            )
        val baseActions =
            PlacePageActions(
                onClose = {},
                onShare = null,
                openIn = emptyList(),
                onOpenIn = {},
                onOpenLink = {},
                onLoadMorePosts = {},
            )

        compose.setContent {
            PubkyMapsTheme {
                val defaultImage = LocalRemoteImage.current
                CompositionLocalProvider(
                    LocalRemoteImage provides { url, contentDescription, modifier, placeholder, contentScale, onError ->
                        defaultImage(url, contentDescription, modifier, placeholder, contentScale) {
                            failedUrls += url
                            onError()
                        }
                    },
                ) {
                    Column(Modifier.width(412.dp).verticalScroll(rememberScrollState())) {
                        PlaceSections(cardOkPage, placeContext, baseActions.copy(streetPhotos = localSectionPhotos))
                        PlaceSections(localCardAndPreviewPage, placeContext, baseActions.copy(streetPhotos = publicStreetPhotos))
                    }
                }
            }
        }

        compose.waitUntil(timeoutMillis = 5_000) {
            "https://upload.example/card-final.png" in visited &&
                "https://127.0.0.1:9000/cdn-attachment.jpg" in visited &&
                "https://storage.example/thumb-final.jpg" in visited &&
                "$localOrigin/section-thumb-v2.png" in visited &&
                "https://evil.example/card-local.png" in failedUrls &&
                "https://preview.example/hero-local.png" in failedUrls &&
                "https://api.panoramax.example/thumb-local.jpg" in failedUrls &&
                "$localOrigin/section-escape.png" in failedUrls
        }
        compose.waitForIdle()
        assertFalse("Unexpected redirect leak in visited=$visited", visited.any { "leaked.png" in it || "leaked.jpg" in it })
    }

    @Test
    fun streetViewerAndPreloadFollowPublicRedirectsAndRefuseLocalRedirects() {
        val visited = Collections.synchronizedList(mutableListOf<String>())
        val engine =
            MockEngine { request ->
                val url = request.url.toString()
                visited += url
                when (url) {
                    "https://api.panoramax.example/current-thumb.jpg" -> {
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://storage.example/current-thumb.jpg"))
                    }

                    "https://api.panoramax.example/current-sd.jpg" -> {
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://127.0.0.1/sd-leaked.jpg"))
                    }

                    "https://api.panoramax.example/next-sd.jpg" -> {
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://192.168.1.1/next-leaked.jpg"))
                    }

                    else -> {
                        respond(PNG_1X1, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
                    }
                }
            }
        val diskCache =
            DiskCache
                .Builder()
                .directory(
                    cacheFolder.newFolder("coil-street").toOkioPath(),
                ).build()
                .also { activeDiskCache = it }
        val loader =
            appImageLoader(context, "1.0-test", engine)
                .newBuilder()
                .diskCache { diskCache }
                .imageDecoderEnabled(false)
                .build()
                .also { activeLoader = it }
        SingletonImageLoader.setUnsafe(loader)

        val currentId = "00000000-0000-4000-8000-000000000010"
        val nextId = "00000000-0000-4000-8000-000000000011"
        val current =
            StreetPhoto(
                id = currentId,
                thumbnailUrl = "https://api.panoramax.example/current-thumb.jpg",
                viewerUrl = "https://api.panoramax.example/#focus=pic&pic=$currentId",
                author = "Alice",
                taken = "Jul 2025",
                licence = null,
                licenceUrl = null,
                photoUrl = "https://api.panoramax.example/current-sd.jpg",
                links = listOf(StreetLink(nextId, GeoPoint(47.37, 8.54), StreetLinkKind.Next)),
            )
        val next =
            StreetPhoto(
                id = nextId,
                thumbnailUrl = "https://api.panoramax.example/next-thumb.jpg",
                viewerUrl = "https://api.panoramax.example/#focus=pic&pic=$nextId",
                author = "Alice",
                taken = "Jul 2025",
                licence = null,
                licenceUrl = null,
                photoUrl = "https://api.panoramax.example/next-sd.jpg",
            )
        val walkScope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { activeWalkScope = it }
        val walk =
            StreetWalk(
                source =
                    object : StreetWalkSource {
                        override suspend fun photo(id: String): SourceAnswer<StreetPhoto?> =
                            SourceAnswer.Answered(if (id == nextId) next else current, server = "https://api.panoramax.example")

                        override suspend fun around(
                            point: GeoPoint,
                            radiusM: Double,
                            sequence: String?,
                        ): SourceAnswer<List<StreetPhoto>> = SourceAnswer.Answered(emptyList(), server = "https://api.panoramax.example")
                    },
                scope = walkScope,
            )
        walk.open(currentId, known = current)

        val failedUrls = Collections.synchronizedList(mutableListOf<String>())
        compose.setContent {
            PubkyMapsTheme {
                val defaultImage = LocalRemoteImage.current
                CompositionLocalProvider(
                    LocalRemoteImage provides { url, contentDescription, modifier, placeholder, contentScale, onError ->
                        defaultImage(url, contentDescription, modifier, placeholder, contentScale) {
                            failedUrls += url
                            onError()
                        }
                    },
                ) {
                    StreetViewRoute(walk, onOpenLink = {}, onBack = {}, minimap = { _, modifier -> Box(modifier) })
                }
            }
        }

        compose.waitUntil(timeoutMillis = 5_000) {
            "https://storage.example/current-thumb.jpg" in visited &&
                "https://api.panoramax.example/current-sd.jpg" in failedUrls &&
                "https://api.panoramax.example/next-sd.jpg" in visited
        }
        compose.waitForIdle()
        assertFalse("Unexpected redirect leak in visited=$visited", visited.any { "leaked.jpg" in it })
    }

    @Test
    fun localPanoramaxServerOriginLoadsOnItsOwnOriginAndRefusesOtherLocalPorts() {
        val visited = Collections.synchronizedList(mutableListOf<String>())
        val engine =
            MockEngine { request ->
                val url = request.url.toString()
                visited += url
                when (url) {
                    "http://127.0.0.1:18492/panoramax/thumb.png" -> {
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/panoramax/thumb-v2.png"))
                    }

                    "http://127.0.0.1:18492/panoramax/sd-escape.png" -> {
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "http://127.0.0.1:9050/leaked.png"))
                    }

                    else -> {
                        respond(PNG_1X1, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
                    }
                }
            }
        val diskCache =
            DiskCache.Builder().directory(cacheFolder.newFolder("coil-local-pano").toOkioPath()).build().also {
                activeDiskCache =
                    it
            }
        val loader =
            appImageLoader(context, "1.0-test", engine)
                .newBuilder()
                .diskCache { diskCache }
                .imageDecoderEnabled(false)
                .build()
                .also { activeLoader = it }
        SingletonImageLoader.setUnsafe(loader)

        val localOrigin = "http://127.0.0.1:18492"
        val id = "00000000-0000-4000-8000-000000000020"
        val photo =
            StreetPhoto(
                id = id,
                thumbnailUrl = "$localOrigin/panoramax/thumb.png",
                viewerUrl = "$localOrigin/#focus=pic&pic=$id",
                author = "Fixtures",
                taken = "Jul 2025",
                licence = null,
                licenceUrl = null,
                photoUrl = "$localOrigin/panoramax/sd-escape.png",
                sourceOrigin = localOrigin,
            )
        val walkScope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { activeWalkScope = it }
        val walk =
            StreetWalk(
                source =
                    object : StreetWalkSource {
                        override suspend fun photo(id: String): SourceAnswer<StreetPhoto?> =
                            SourceAnswer.Answered(photo, server = localOrigin)

                        override suspend fun around(
                            point: GeoPoint,
                            radiusM: Double,
                            sequence: String?,
                        ): SourceAnswer<List<StreetPhoto>> = SourceAnswer.Answered(emptyList(), server = localOrigin)
                    },
                scope = walkScope,
            )
        walk.open(id, known = photo)

        val failedUrls = Collections.synchronizedList(mutableListOf<String>())
        compose.setContent {
            PubkyMapsTheme {
                val defaultImage = LocalRemoteImage.current
                CompositionLocalProvider(
                    LocalRemoteImage provides { url, contentDescription, modifier, placeholder, contentScale, onError ->
                        defaultImage(url, contentDescription, modifier, placeholder, contentScale) {
                            failedUrls += url
                            onError()
                        }
                    },
                ) {
                    StreetViewRoute(walk, onOpenLink = {}, onBack = {}, minimap = { _, modifier -> Box(modifier) })
                }
            }
        }

        compose.waitUntil(timeoutMillis = 5_000) {
            "$localOrigin/panoramax/thumb-v2.png" in visited &&
                "$localOrigin/panoramax/sd-escape.png" in failedUrls
        }
        compose.waitForIdle()
        assertFalse("Unexpected redirect leak in visited=$visited", visited.any { "leaked.png" in it })
    }

    @Test
    fun preloadedPhotoUsesItsOwnOriginRatherThanCurrentPhotoOrigin() {
        val localOrigin = "http://127.0.0.1:18492"
        val visited = Collections.synchronizedList(mutableListOf<String>())
        val engine =
            MockEngine { request ->
                val url = request.url.toString()
                visited += url
                when (url) {
                    "$localOrigin/step-next-sd.png" -> {
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "/step-next-sd-v2.png"))
                    }

                    "https://api.panoramax.example/step-public-sd.jpg" -> {
                        respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "$localOrigin/leaked-preload.png"))
                    }

                    else -> {
                        respond(PNG_1X1, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
                    }
                }
            }
        val diskCache =
            DiskCache.Builder().directory(cacheFolder.newFolder("coil-preload-origin").toOkioPath()).build().also {
                activeDiskCache = it
            }
        val loader =
            appImageLoader(context, "1.0-test", engine)
                .newBuilder()
                .diskCache { diskCache }
                .imageDecoderEnabled(false)
                .build()
                .also { activeLoader = it }
        SingletonImageLoader.setUnsafe(loader)

        // Scenario 1: Public photo on screen preloads a next photo from the local Panoramax server.
        val publicId = "00000000-0000-4000-8000-000000000030"
        val localNextId = "00000000-0000-4000-8000-000000000031"
        val publicCurrent =
            StreetPhoto(
                id = publicId,
                thumbnailUrl = "https://api.panoramax.example/step-current-thumb.jpg",
                viewerUrl = "https://api.panoramax.example/#focus=pic&pic=$publicId",
                author = "Alice",
                taken = "Jul 2025",
                licence = null,
                licenceUrl = null,
                photoUrl = "https://api.panoramax.example/step-current-sd.jpg",
                links = listOf(StreetLink(localNextId, GeoPoint(47.37, 8.54), StreetLinkKind.Next)),
                sourceOrigin = null,
            )
        val localNext =
            StreetPhoto(
                id = localNextId,
                thumbnailUrl = "$localOrigin/step-next-thumb.png",
                viewerUrl = "$localOrigin/#focus=pic&pic=$localNextId",
                author = "Fixtures",
                taken = "Jul 2025",
                licence = null,
                licenceUrl = null,
                photoUrl = "$localOrigin/step-next-sd.png",
                sourceOrigin = localOrigin,
            )
        // Scenario 2: Local Panoramax photo on screen preloads a public photo that redirects to localOrigin.
        val localCurrentId = "00000000-0000-4000-8000-000000000032"
        val publicNextId = "00000000-0000-4000-8000-000000000033"
        val localCurrent =
            StreetPhoto(
                id = localCurrentId,
                thumbnailUrl = "$localOrigin/step-local-thumb.png",
                viewerUrl = "$localOrigin/#focus=pic&pic=$localCurrentId",
                author = "Fixtures",
                taken = "Jul 2025",
                licence = null,
                licenceUrl = null,
                photoUrl = "$localOrigin/step-local-sd.png",
                links = listOf(StreetLink(publicNextId, GeoPoint(47.38, 8.55), StreetLinkKind.Next)),
                sourceOrigin = localOrigin,
            )
        val publicNext =
            StreetPhoto(
                id = publicNextId,
                thumbnailUrl = "https://api.panoramax.example/step-public-thumb.jpg",
                viewerUrl = "https://api.panoramax.example/#focus=pic&pic=$publicNextId",
                author = "Bob",
                taken = "Jul 2025",
                licence = null,
                licenceUrl = null,
                photoUrl = "https://api.panoramax.example/step-public-sd.jpg",
                sourceOrigin = null,
            )

        val walkScope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { activeWalkScope = it }
        val walk1 =
            StreetWalk(
                source =
                    object : StreetWalkSource {
                        override suspend fun photo(id: String): SourceAnswer<StreetPhoto?> =
                            SourceAnswer.Answered(
                                if (id ==
                                    localNextId
                                ) {
                                    localNext
                                } else {
                                    publicCurrent
                                },
                                server = "https://api.panoramax.example",
                            )

                        override suspend fun around(
                            point: GeoPoint,
                            radiusM: Double,
                            sequence: String?,
                        ): SourceAnswer<List<StreetPhoto>> = SourceAnswer.Answered(emptyList(), server = "https://api.panoramax.example")
                    },
                scope = walkScope,
            )
        walk1.open(publicId, known = publicCurrent)
        val walk2 =
            StreetWalk(
                source =
                    object : StreetWalkSource {
                        override suspend fun photo(id: String): SourceAnswer<StreetPhoto?> =
                            SourceAnswer.Answered(if (id == publicNextId) publicNext else localCurrent, server = localOrigin)

                        override suspend fun around(
                            point: GeoPoint,
                            radiusM: Double,
                            sequence: String?,
                        ): SourceAnswer<List<StreetPhoto>> = SourceAnswer.Answered(emptyList(), server = localOrigin)
                    },
                scope = walkScope,
            )
        walk2.open(localCurrentId, known = localCurrent)

        compose.setContent {
            PubkyMapsTheme {
                StreetViewRoute(walk1, onOpenLink = {}, onBack = {}, minimap = { _, modifier -> Box(modifier) })
                StreetViewRoute(walk2, onOpenLink = {}, onBack = {}, minimap = { _, modifier -> Box(modifier) })
            }
        }

        compose.waitUntil(timeoutMillis = 5_000) {
            "$localOrigin/step-next-sd-v2.png" in visited &&
                "https://api.panoramax.example/step-public-sd.jpg" in visited
        }
        compose.waitForIdle()
        assertFalse("Unexpected preload redirect leak in visited=$visited", visited.any { "leaked-preload.png" in it })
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
