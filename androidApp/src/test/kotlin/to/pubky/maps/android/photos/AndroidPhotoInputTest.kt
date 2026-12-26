package to.pubky.maps.android.photos

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.core.content.FileProvider
import kotlinx.coroutines.CoroutineDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.write.PhotoInput
import to.pubky.maps.write.PhotoLaunchers
import to.pubky.maps.write.PhotoResult
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext

/**
 * Android photo picker and camera launchers prepare camera targets, check/delete temporary files,
 * and decode/strip photos off the main thread while handling failures cleanly.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AndroidPhotoInputTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private lateinit var cameraDir: File
    private val ioExecutor = Executors.newSingleThreadExecutor()

    @Before
    fun setUp() {
        clearFileProviderCache()
        cameraDir = File(compose.activity.cacheDir, "camera")
        cameraDir.deleteRecursively()
        shadowOf(compose.activity.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
    }

    @After
    fun tearDown() {
        ioExecutor.shutdownNow()
    }

    private inner class HoldableIoDispatcher : CoroutineDispatcher() {
        private val lock = Any()
        private val heldTasks = ArrayDeque<Runnable>()
        var held = true
        val threads = mutableListOf<Thread>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            synchronized(lock) {
                if (held) {
                    heldTasks += block
                    return
                }
            }
            submit(block)
        }

        fun release() {
            val toRun: List<Runnable>
            synchronized(lock) {
                held = false
                toRun = heldTasks.toList()
                heldTasks.clear()
            }
            toRun.forEach(::submit)
        }

        fun heldCount(): Int = synchronized(lock) { heldTasks.size }

        private fun submit(block: Runnable) {
            ioExecutor.execute {
                synchronized(lock) { threads += Thread.currentThread() }
                block.run()
            }
        }
    }

    private fun clearFileProviderCache() {
        // Robolectric gives each test a new cacheDir in /tmp while FileProvider.sCache is static.
        val cache =
            FileProvider::class.java
                .getDeclaredField("sCache")
                .apply { isAccessible = true }
                .get(null) as MutableMap<*, *>
        cache.clear()
    }

    private fun composeLaunchers(
        input: PhotoInput = AndroidPhotoInput,
        results: MutableList<PhotoResult>,
    ): PhotoLaunchers {
        lateinit var launchers: PhotoLaunchers
        compose.setContent {
            launchers = input.rememberLaunchers { results += it }
        }
        compose.waitForIdle()
        return launchers
    }

    @Suppress("DEPRECATION")
    private fun outputUriOf(intent: Intent): Uri = checkNotNull(intent.getParcelableExtra(MediaStore.EXTRA_OUTPUT))

    private fun cameraFileForOutput(uri: Uri): File = File(cameraDir, checkNotNull(uri.lastPathSegment))

    private fun sampleCameraJpeg(): ByteArray {
        val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.rgb(40, 120, 200)) }
        val temp = File.createTempFile("sample", ".jpg")
        try {
            temp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            ExifInterface(temp.path).apply {
                setAttribute(ExifInterface.TAG_MAKE, "TestCam")
                setAttribute(ExifInterface.TAG_GPS_LATITUDE, "47/1,22/1,123456/10000")
                setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
                setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "8/1,32/1,301234/10000")
                setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "E")
                saveAttributes()
            }
            return temp.readBytes()
        } finally {
            temp.delete()
        }
    }

    @Test
    fun takeDefersCameraFolderAndFileProviderOffMainThread() {
        val results = mutableListOf<PhotoResult>()
        val launchers = composeLaunchers(results = results)
        val take = checkNotNull(launchers.take)

        assertFalse(cameraDir.exists())
        compose.runOnUiThread {
            take(false)
            // Must not run mkdirs/listFiles or FileProvider.getUriForFile synchronously on main.
            assertFalse("camera folder was created synchronously on main thread", cameraDir.exists())
            assertNull(
                "camera intent was launched synchronously on main thread",
                shadowOf(compose.activity).peekNextStartedActivityForResult(),
            )
        }

        compose.waitUntil(timeoutMillis = 5_000) {
            shadowOf(compose.activity).peekNextStartedActivityForResult() != null
        }
        val started = checkNotNull(shadowOf(compose.activity).nextStartedActivityForResult)
        assertEquals(MediaStore.ACTION_IMAGE_CAPTURE, started.intent.action)
        val uri = outputUriOf(started.intent)
        assertEquals("content", uri.scheme)
        assertEquals("${compose.activity.packageName}.photos", uri.authority)
        assertTrue(cameraDir.isDirectory)
        assertTrue(results.isEmpty())
    }

    @Test
    fun takeReportsFailureInsteadOfCrashingWhenCameraFolderCannotBeCreated() {
        val results = mutableListOf<PhotoResult>()
        val launchers = composeLaunchers(results = results)
        val take = checkNotNull(launchers.take)
        assertTrue(cameraDir.parentFile?.mkdirs() == true || cameraDir.parentFile?.isDirectory == true)
        cameraDir.writeText("not a directory")

        compose.runOnUiThread { take(false) }

        compose.waitUntil(timeoutMillis = 5_000) {
            results.any { it is PhotoResult.Failed }
        }
        assertNull(shadowOf(compose.activity).nextStartedActivityForResult)
        assertTrue(results.single() is PhotoResult.Failed)

        // Recovery: once the blocking file is gone, another tap launches the camera.
        assertTrue(cameraDir.delete())
        compose.runOnUiThread { take(false) }
        compose.waitUntil(timeoutMillis = 5_000) {
            shadowOf(compose.activity).peekNextStartedActivityForResult() != null
        }
    }

    @Test
    fun doubleTapWhilePreparingCameraFileLaunchesCameraOnlyOnce() {
        val io = HoldableIoDispatcher()
        val results = mutableListOf<PhotoResult>()
        val launchers = composeLaunchers(input = androidPhotoInput(io = io), results = results)
        val take = checkNotNull(launchers.take)

        compose.runOnUiThread {
            take(false)
            take(false)
            assertNull(shadowOf(compose.activity).peekNextStartedActivityForResult())
        }
        compose.waitUntil(timeoutMillis = 5_000) { io.heldCount() == 1 }
        compose.waitForIdle()
        assertEquals(1, io.heldCount())
        assertNull(shadowOf(compose.activity).peekNextStartedActivityForResult())

        io.release()
        compose.waitUntil(timeoutMillis = 5_000) {
            shadowOf(compose.activity).peekNextStartedActivityForResult() != null
        }

        val first = checkNotNull(shadowOf(compose.activity).nextStartedActivityForResult)
        assertNotNull(first.intent)
        assertNull(shadowOf(compose.activity).peekNextStartedActivityForResult())

        // Once the first launch completed, a later tap can launch again.
        compose.runOnUiThread { take(false) }
        compose.waitUntil(timeoutMillis = 5_000) {
            shadowOf(compose.activity).peekNextStartedActivityForResult() != null
        }
        assertNotNull(shadowOf(compose.activity).nextStartedActivityForResult)
    }

    @Test
    fun cameraCancelDeletesTemporaryFileOffMainThread() {
        val io = HoldableIoDispatcher().apply { held = false }
        val results = mutableListOf<PhotoResult>()
        val launchers = composeLaunchers(input = androidPhotoInput(io = io), results = results)
        val take = checkNotNull(launchers.take)

        compose.runOnUiThread { take(false) }
        compose.waitUntil(timeoutMillis = 5_000) {
            shadowOf(compose.activity).peekNextStartedActivityForResult() != null
        }
        val started = checkNotNull(shadowOf(compose.activity).nextStartedActivityForResult)
        val file = cameraFileForOutput(outputUriOf(started.intent))
        file.writeBytes(byteArrayOf(1, 2, 3))

        io.held = true
        compose.runOnUiThread {
            shadowOf(compose.activity).receiveResult(started.intent, Activity.RESULT_CANCELED, null)
            assertTrue("cancelled camera file was deleted synchronously on main thread", file.exists())
        }
        assertEquals(listOf(PhotoResult.Cancelled), results)
        assertEquals(1, io.heldCount())
        assertTrue(file.exists())

        io.release()
        compose.waitUntil(timeoutMillis = 5_000) { !file.exists() }
        assertFalse(file.exists())
    }

    @Test
    fun cameraSuccessPreparesPhotoOffMainThreadAndDeletesTemporaryFile() {
        val ioThreads = mutableListOf<Thread>()
        val realIo = kotlinx.coroutines.Dispatchers.IO
        val recordingIo =
            object : CoroutineDispatcher() {
                override fun dispatch(
                    context: kotlin.coroutines.CoroutineContext,
                    block: Runnable,
                ) {
                    realIo.dispatch(context) {
                        ioThreads += Thread.currentThread()
                        block.run()
                    }
                }
            }
        val results = mutableListOf<PhotoResult>()
        val launchers = composeLaunchers(input = androidPhotoInput(io = recordingIo), results = results)
        val take = checkNotNull(launchers.take)

        compose.runOnUiThread { take(true) }
        compose.waitUntil(timeoutMillis = 5_000) {
            shadowOf(compose.activity).peekNextStartedActivityForResult() != null
        }
        val started = checkNotNull(shadowOf(compose.activity).nextStartedActivityForResult)
        val file = cameraFileForOutput(outputUriOf(started.intent))
        file.writeBytes(sampleCameraJpeg())

        compose.runOnUiThread {
            shadowOf(compose.activity).receiveResult(started.intent, Activity.RESULT_OK, null)
        }

        compose.waitUntil(timeoutMillis = 5_000) {
            results.any { it is PhotoResult.Ready }
        }
        val ready = results.filterIsInstance<PhotoResult.Ready>().single()
        assertEquals(1, ready.photos.size)
        assertTrue(ready.photos.single().keptLocation)
        assertFalse(ready.photos.single().removedLocation)
        assertFalse(file.exists())
        assertEquals(PhotoResult.Preparing, results.first())
        val mainThread = Looper.getMainLooper().thread
        assertTrue(ioThreads.isNotEmpty())
        assertTrue(ioThreads.none { it === mainThread })
    }

    @Test
    fun cameraSuccessWithMissingFileChecksDiskOffMainThreadAndReportsCancelled() {
        val io = HoldableIoDispatcher().apply { held = false }
        val results = mutableListOf<PhotoResult>()
        val launchers = composeLaunchers(input = androidPhotoInput(io = io), results = results)
        val take = checkNotNull(launchers.take)

        compose.runOnUiThread { take(false) }
        compose.waitUntil(timeoutMillis = 5_000) {
            shadowOf(compose.activity).peekNextStartedActivityForResult() != null
        }
        val started = checkNotNull(shadowOf(compose.activity).nextStartedActivityForResult)
        val file = cameraFileForOutput(outputUriOf(started.intent))
        assertFalse(file.exists())

        io.held = true
        compose.runOnUiThread {
            shadowOf(compose.activity).receiveResult(started.intent, Activity.RESULT_OK, null)
            assertTrue("missing-file check ran synchronously on main thread", results.isEmpty())
        }
        compose.waitUntil(timeoutMillis = 5_000) { io.heldCount() == 1 }
        assertTrue(results.isEmpty())

        io.release()
        compose.waitUntil(timeoutMillis = 5_000) {
            results.contains(PhotoResult.Cancelled)
        }
        assertEquals(listOf(PhotoResult.Cancelled), results)
        val mainThread = Looper.getMainLooper().thread
        assertTrue(io.threads.isNotEmpty())
        assertTrue(io.threads.none { it === mainThread })
    }

    @Test
    fun takeIsNullWhenDeviceHasNoCamera() {
        shadowOf(compose.activity.packageManager).setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, false)
        val launchers = composeLaunchers(results = mutableListOf())
        assertNull(launchers.take)
    }

    @Test
    fun choosePhotoPickerPreparesPickedFilesAndReportsErrors() {
        val authority = "test.photo.picker"
        val validFile = File(compose.activity.cacheDir, "picked-valid.jpg").apply { writeBytes(sampleCameraJpeg()) }
        val corruptFile = File(compose.activity.cacheDir, "picked-bad.jpg").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val provider =
            Robolectric
                .buildContentProvider(TestReadProvider::class.java)
                .create(
                    android.content.pm
                        .ProviderInfo()
                        .apply { this.authority = authority },
                ).get()
        provider.files =
            mapOf(
                "/valid.jpg" to validFile,
                "/bad.jpg" to corruptFile,
            )

        val io = HoldableIoDispatcher().apply { held = false }
        val results = mutableListOf<PhotoResult>()
        val launchers = composeLaunchers(input = androidPhotoInput(io = io), results = results)

        compose.runOnUiThread { launchers.choose(false, 0) }
        assertNull(shadowOf(compose.activity).peekNextStartedActivityForResult())

        compose.runOnUiThread { launchers.choose(false, null) }
        val unlimited = checkNotNull(shadowOf(compose.activity).nextStartedActivityForResult)
        assertNotNull(unlimited.intent)

        compose.runOnUiThread { launchers.choose(false, 1) }
        val single = checkNotNull(shadowOf(compose.activity).nextStartedActivityForResult)
        compose.runOnUiThread {
            shadowOf(compose.activity).receiveResult(single.intent, Activity.RESULT_CANCELED, null)
        }
        compose.waitUntil(timeoutMillis = 5_000) { results.contains(PhotoResult.Cancelled) }
        results.clear()

        compose.runOnUiThread { launchers.choose(false, 3) }
        val multi = checkNotNull(shadowOf(compose.activity).nextStartedActivityForResult)
        val returnIntent =
            Intent().apply {
                clipData =
                    android.content.ClipData.newRawUri("photos", Uri.parse("content://$authority/valid.jpg")).apply {
                        addItem(android.content.ClipData.Item(Uri.parse("content://$authority/bad.jpg")))
                    }
            }
        compose.runOnUiThread {
            shadowOf(compose.activity).receiveResult(multi.intent, Activity.RESULT_OK, returnIntent)
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            results.any { it is PhotoResult.Ready } && results.any { it is PhotoResult.Failed }
        }
        val ready = results.filterIsInstance<PhotoResult.Ready>().single()
        assertEquals(1, ready.photos.size)
        assertTrue(ready.photos.single().removedLocation)
        assertEquals(PhotoResult.Preparing, results.first())
        val mainThread = Looper.getMainLooper().thread
        assertTrue(io.threads.isNotEmpty())
        assertTrue(io.threads.none { it === mainThread })
    }

    @Test
    fun disposingCompositionWhilePreparingCameraFileCancelsLaunchCleanly() {
        val io = HoldableIoDispatcher()
        val results = mutableListOf<PhotoResult>()
        var show by mutableStateOf(true)
        lateinit var launchers: PhotoLaunchers
        compose.setContent {
            if (show) {
                launchers = androidPhotoInput(io = io).rememberLaunchers { results += it }
            }
        }
        compose.waitForIdle()

        compose.runOnUiThread { checkNotNull(launchers.take)(false) }
        compose.waitUntil(timeoutMillis = 5_000) { io.heldCount() == 1 }

        compose.runOnUiThread { show = false }
        compose.waitForIdle()
        io.release()
        compose.waitForIdle()

        assertNull(shadowOf(compose.activity).peekNextStartedActivityForResult())
        assertTrue(results.isEmpty())
    }

    @Test
    fun cancelledCameraFileStillDeletesWhenCompositionDisposesImmediately() {
        val io = HoldableIoDispatcher().apply { held = false }
        val results = mutableListOf<PhotoResult>()
        var show by mutableStateOf(true)
        lateinit var launchers: PhotoLaunchers
        compose.setContent {
            if (show) {
                launchers =
                    androidPhotoInput(io = io).rememberLaunchers { result ->
                        results += result
                        if (result == PhotoResult.Cancelled) show = false
                    }
            }
        }
        compose.waitForIdle()

        compose.runOnUiThread { checkNotNull(launchers.take)(false) }
        compose.waitUntil(timeoutMillis = 5_000) {
            shadowOf(compose.activity).peekNextStartedActivityForResult() != null
        }
        val started = checkNotNull(shadowOf(compose.activity).nextStartedActivityForResult)
        val file = cameraFileForOutput(outputUriOf(started.intent))
        file.writeBytes(byteArrayOf(1, 2, 3))

        io.held = true
        compose.runOnUiThread {
            shadowOf(compose.activity).receiveResult(started.intent, Activity.RESULT_CANCELED, null)
        }
        compose.waitForIdle()
        assertEquals(listOf(PhotoResult.Cancelled), results)
        assertTrue(file.exists())

        io.release()
        compose.waitUntil(timeoutMillis = 5_000) { !file.exists() }
        assertFalse(file.exists())
    }

    @Test
    fun cameraFileAndKeepLocationSurviveSavedStateRestoration() {
        val restoration = StateRestorationTester(compose)
        val results = mutableListOf<PhotoResult>()
        lateinit var launchers: PhotoLaunchers
        restoration.setContent {
            launchers = AndroidPhotoInput.rememberLaunchers { results += it }
        }
        compose.waitForIdle()

        compose.runOnUiThread { checkNotNull(launchers.take)(true) }
        compose.waitUntil(timeoutMillis = 5_000) {
            shadowOf(compose.activity).peekNextStartedActivityForResult() != null
        }
        val started = checkNotNull(shadowOf(compose.activity).nextStartedActivityForResult)
        val file = cameraFileForOutput(outputUriOf(started.intent))
        file.writeBytes(sampleCameraJpeg())

        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()

        compose.runOnUiThread {
            shadowOf(compose.activity).receiveResult(started.intent, Activity.RESULT_OK, null)
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            results.any { it is PhotoResult.Ready }
        }
        val ready = results.filterIsInstance<PhotoResult.Ready>().single()
        assertTrue(ready.photos.single().keptLocation)
        assertFalse(file.exists())
    }

    class TestReadProvider : ContentProvider() {
        var files: Map<String, File> = emptyMap()

        override fun onCreate(): Boolean = true

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor {
            val file = files[uri.path] ?: throw FileNotFoundException(uri.toString())
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = "image/jpeg"

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }
}
