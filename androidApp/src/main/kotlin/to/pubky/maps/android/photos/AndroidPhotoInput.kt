package to.pubky.maps.android.photos

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import to.pubky.maps.write.PhotoInput
import to.pubky.maps.write.PhotoLaunchers
import to.pubky.maps.write.PhotoResult
import to.pubky.maps.write.PreparedPhoto
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

private const val CAMERA_DIR = "camera"
private val nextCameraFileId = AtomicInteger(0)

/** Hands camera photos to the camera app: a file in the cache's camera/ folder (res/xml/photo_files.xml). */
class PhotoFileProvider : FileProvider()

/** Photos from Android's photo picker (no storage permission) or the camera app, prepared by [PhotoPreparer]. */
val AndroidPhotoInput = androidPhotoInput()

internal fun androidPhotoInput(io: CoroutineDispatcher = Dispatchers.IO): PhotoInput =
    PhotoInput(rememberLaunchers = { onResult -> rememberAndroidPhotoLaunchers(onResult, io) })

@Composable
private fun rememberAndroidPhotoLaunchers(
    onResult: (PhotoResult) -> Unit,
    io: CoroutineDispatcher,
): PhotoLaunchers {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val report by rememberUpdatedState(onResult)
    var keepLocation by rememberSaveable { mutableStateOf(false) }
    var cameraFile by rememberSaveable { mutableStateOf<String?>(null) }
    var launchingCamera by remember { mutableStateOf(false) }

    suspend fun runPrepare(read: () -> PreparedPhoto) {
        report(PhotoResult.Preparing)
        val result =
            withContext(io) {
                when (val outcome = tryPrepare(read)) {
                    is PrepareOutcome.Ok -> PhotoResult.Ready(outcome.photo)
                    is PrepareOutcome.Failed -> PhotoResult.Failed(outcome.message)
                }
            }
        report(result)
    }

    fun prepareMany(uris: List<Uri>) {
        report(PhotoResult.Preparing)
        scope.launch {
            val prepared = mutableListOf<PreparedPhoto>()
            var failure: String? = null
            withContext(io) {
                for (uri in uris) {
                    when (val outcome = tryPrepare { PhotoPreparer.prepare(context.contentResolver, uri, keepLocation) }) {
                        is PrepareOutcome.Ok -> prepared += outcome.photo
                        is PrepareOutcome.Failed -> if (failure == null) failure = outcome.message
                    }
                }
            }
            if (prepared.isNotEmpty()) report(PhotoResult.Ready(prepared))
            failure?.let { report(PhotoResult.Failed(it)) }
        }
    }

    val singlePicker =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
            if (uri == null) {
                report(PhotoResult.Cancelled)
            } else {
                prepareMany(listOf(uri))
            }
        }
    val multiPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris: List<Uri> ->
            if (uris.isEmpty()) {
                report(PhotoResult.Cancelled)
            } else {
                prepareMany(uris)
            }
        }
    val camera =
        rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
            val file = cameraFile?.let(::File)
            cameraFile = null
            if (file == null) {
                report(PhotoResult.Cancelled)
            } else if (!taken) {
                scope.launch(NonCancellable + io) { file.delete() }
                report(PhotoResult.Cancelled)
            } else {
                scope.launch {
                    val exists = withContext(io) { file.isFile }
                    if (!exists) {
                        withContext(NonCancellable + io) { file.delete() }
                        report(PhotoResult.Cancelled)
                    } else {
                        runPrepare {
                            try {
                                PhotoPreparer.prepare(context.contentResolver, Uri.fromFile(file), keepLocation)
                            } finally {
                                file.delete()
                            }
                        }
                    }
                }
            }
        }
    val hasCamera = remember(context) { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    return PhotoLaunchers(
        choose = { keep, remaining ->
            if (remaining != null && remaining <= 0) return@PhotoLaunchers
            keepLocation = keep
            when {
                remaining == 1 -> {
                    singlePicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }

                remaining != null -> {
                    multiPicker.launch(
                        PickVisualMediaRequest
                            .Builder()
                            .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            .setMaxItems(remaining)
                            .build(),
                    )
                }

                else -> {
                    multiPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                }
            }
        },
        take =
            if (hasCamera) {
                { keep ->
                    if (!launchingCamera) {
                        launchingCamera = true
                        keepLocation = keep
                        scope.launch {
                            val target =
                                try {
                                    withContext(io) { prepareCameraTarget(context) }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (
                                    // Storage, folder creation, or FileProvider failures report to the user instead of crashing.
                                    @Suppress("TooGenericExceptionCaught") _: Exception,
                                ) {
                                    null
                                } finally {
                                    launchingCamera = false
                                }
                            if (target == null) {
                                report(PhotoResult.Failed("The camera photo file could not be prepared."))
                                return@launch
                            }
                            cameraFile = target.file.path
                            try {
                                camera.launch(target.uri)
                            } catch (_: ActivityNotFoundException) {
                                cameraFile = null
                                scope.launch(NonCancellable + io) { target.file.delete() }
                                report(PhotoResult.Failed("There is no camera app on this phone."))
                            }
                        }
                    }
                }
            } else {
                null
            },
    )
}

private sealed interface PrepareOutcome {
    data class Ok(
        val photo: PreparedPhoto,
    ) : PrepareOutcome

    data class Failed(
        val message: String,
    ) : PrepareOutcome
}

private fun tryPrepare(read: () -> PreparedPhoto): PrepareOutcome =
    try {
        PrepareOutcome.Ok(read())
    } catch (e: PhotoException) {
        PrepareOutcome.Failed(e.message)
    } catch (e: OutOfMemoryError) {
        PrepareOutcome.Failed("The photo is too large for this phone (${e.message ?: "out of memory"}).")
    } catch (
        // Anything else a photo app or a decoder throws must not take the app down.
        @Suppress("TooGenericExceptionCaught") e: Exception,
    ) {
        PrepareOutcome.Failed("The photo could not be read (${e.message ?: e::class.simpleName}).")
    }

private class CameraTarget(
    val file: File,
    val uri: Uri,
)

/** Creates the cache/camera/ folder, removes prior camera files, and resolves a [FileProvider] URI. */
private fun prepareCameraTarget(context: Context): CameraTarget {
    val dir = File(context.cacheDir, CAMERA_DIR)
    if (!dir.isDirectory && !dir.mkdirs()) {
        throw IOException("The camera folder could not be created.")
    }
    dir.listFiles()?.forEach { it.delete() }
    val file = File(dir, "photo-${System.currentTimeMillis()}-${nextCameraFileId.incrementAndGet()}.jpg")
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.photos", file)
    return CameraTarget(file = file, uri = uri)
}
