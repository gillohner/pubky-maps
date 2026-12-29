package to.pubky.maps.android

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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
import to.pubky.maps.place.MangroveReview
import to.pubky.maps.place.MangroveReviewImage
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSections
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.ui.PubkyMapsTheme
import java.util.Collections

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
@OptIn(DelicateCoilApi::class)
class PlaceMangroveRedirectTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val cacheFolder = TemporaryFolder()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private var activeLoader: ImageLoader? = null
    private var activeDiskCache: DiskCache? = null

    @After
    fun tearDownLoader() {
        SingletonImageLoader.reset()
        activeLoader?.shutdown()
        activeLoader = null
        activeDiskCache?.shutdown()
        activeDiskCache = null
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun mangroveReviewPhotosRefuseCrossHostRedirectsForAutoLoadedAndTappedPhotos() {
        runRedirectScenario(prewarmUnrestricted = false)
    }

    @Test
    fun cachedUnrestrictedImagesDoNotBypassSameOriginRedirectIsolationInPlacePage() {
        runRedirectScenario(prewarmUnrestricted = true)
    }

    private fun runRedirectScenario(prewarmUnrestricted: Boolean) {
        val visited = Collections.synchronizedList(mutableListOf<String>())
        val engine =
            MockEngine { request ->
                val url = request.url.toString()
                visited += url
                when (url) {
                    "https://files.mangrove.reviews/good.png" -> {
                        respond(
                            "",
                            HttpStatusCode.Found,
                            headersOf(HttpHeaders.Location, "https://files.mangrove.reviews/good-v2.png"),
                        )
                    }

                    "https://files.mangrove.reviews/good-v2.png" -> {
                        respond(PNG_1X1, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "image/png"))
                    }

                    "https://files.mangrove.reviews/redirect-auto.png" -> {
                        respond(
                            "",
                            HttpStatusCode.Found,
                            headersOf(HttpHeaders.Location, "https://tracker.example/auto-leaked.png"),
                        )
                    }

                    "https://cdn.example/external.png" -> {
                        respond(
                            "",
                            HttpStatusCode.Found,
                            headersOf(HttpHeaders.Location, "https://tracker.example/tap-leaked.png"),
                        )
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
                val autoPrewarm =
                    loader.execute(
                        ImageRequest.Builder(context).data("https://files.mangrove.reviews/redirect-auto.png").build(),
                    )
                val externalPrewarm =
                    loader.execute(
                        ImageRequest.Builder(context).data("https://cdn.example/external.png").build(),
                    )
                assertTrue(autoPrewarm is SuccessResult)
                assertTrue(externalPrewarm is SuccessResult)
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
        val page =
            PlacePageState(
                place =
                    PlaceRef(
                        uri = "https://www.openstreetmap.org/node/1924110438",
                        name = "Famiglia Tremonte",
                        point = GeoPoint(47.369829, 8.5207027),
                        osm = OsmId(OsmType.Node, 1924110438),
                        source = PlaceSource.Map,
                        address = "Schöneggstrasse 14, 8004 Zürich",
                        category = "Café",
                    ),
                mangroveReviews =
                    listOf(
                        MangroveReview(
                            signature = "sig-redirect-1",
                            subject = "geo:47.369829,8.5207027?u=30&q=Famiglia%20Tremonte",
                            author = "alice",
                            rating = 80,
                            opinion = "Great espresso",
                            writtenAtMillis = 1_797_968_920_000L,
                            images =
                                listOf(
                                    MangroveReviewImage("https://files.mangrove.reviews/good.png", "Good photo"),
                                    MangroveReviewImage("https://files.mangrove.reviews/redirect-auto.png", "Blocked auto photo"),
                                    MangroveReviewImage("https://cdn.example/external.png", "Blocked external photo"),
                                ),
                        ),
                    ),
            )
        val actions =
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
                        PlaceSections(page, placeContext, actions)
                    }
                }
            }
        }

        compose.onNodeWithText("Load photo").performScrollTo()
        compose.waitForIdle()
        compose.waitUntil(timeoutMillis = 5_000) {
            "https://files.mangrove.reviews/good-v2.png" in visited &&
                (
                    "https://files.mangrove.reviews/redirect-auto.png" in failedUrls ||
                        "https://tracker.example/auto-leaked.png" in visited
                )
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Good photo").assertIsDisplayed()
        assertFalse(
            "Expected auto-loaded review photo to refuse cross-host redirect, visited=$visited",
            visited.any { "tracker.example" in it },
        )
        compose.onAllNodesWithContentDescription("Blocked auto photo").assertCountEquals(0)

        compose.onNodeWithText("Load photo").performClick()
        compose.waitForIdle()
        compose.waitUntil(timeoutMillis = 5_000) {
            "https://cdn.example/external.png" in failedUrls ||
                "https://tracker.example/tap-leaked.png" in visited
        }
        compose.waitForIdle()
        assertFalse(
            "Expected tapped review photo to refuse cross-host redirect, visited=$visited",
            visited.any { "tracker.example" in it },
        )
        compose.onAllNodesWithContentDescription("Blocked external photo").assertCountEquals(0)
        assertTrue("https://cdn.example/external.png" in visited)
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
