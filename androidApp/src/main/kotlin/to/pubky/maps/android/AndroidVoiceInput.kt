package to.pubky.maps.android

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import to.pubky.maps.routing.VoiceQueryInput

/**
 * Provides a speech-recognition launcher for guidance search when the device has an installed
 * speech recognizer activity, or null when none is available.
 */
@Composable
internal fun rememberAndroidVoiceQueryInput(): VoiceQueryInput? {
    val context = LocalContext.current
    val available =
        remember(context) {
            context.packageManager.resolveActivity(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH), 0) != null
        }
    if (!available) return null
    var pendingCallback by remember { mutableStateOf<((String) -> Unit)?>(null) }
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val callback = pendingCallback
            pendingCallback = null
            if (result.resultCode == Activity.RESULT_OK) {
                val spoken =
                    result.data
                        ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                        ?.firstOrNull { it.isNotBlank() }
                        ?.trim()
                if (!spoken.isNullOrEmpty()) callback?.invoke(spoken)
            }
        }
    return remember(launcher) {
        VoiceQueryInput { onResult ->
            pendingCallback = onResult
            val intent =
                Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_PROMPT, "Search along route")
                }
            try {
                launcher.launch(intent)
            } catch (_: ActivityNotFoundException) {
                pendingCallback = null
            }
        }
    }
}
