package to.pubky.maps.routing

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

@Composable
internal actual fun rememberGuidanceVibrator(): GuidanceVibrator? {
    val context = LocalContext.current.applicationContext
    return remember(context) { AndroidGuidanceVibrator.of(context) }
}

/**
 * Guidance's vibrations through the phone's vibrator, as notifications vibrate: Android's
 * notification vibration setting turns them off or down, and a phone set to silent gives none (on
 * Android 13+ the system holds back notification vibrations in silent mode itself; before, [audio]'s
 * ringer mode is asked). [Turn][GuidanceCue.Turn] is one short pulse, [Arrival][GuidanceCue.Arrival]
 * one longer one.
 */
class AndroidGuidanceVibrator(
    private val vibrator: Vibrator,
    private val audio: AudioManager?,
) : GuidanceVibrator {
    override fun vibrate(cue: GuidanceCue) {
        if (audio?.ringerMode == AudioManager.RINGER_MODE_SILENT) return
        val effect = VibrationEffect.createOneShot(cue.millis, VibrationEffect.DEFAULT_AMPLITUDE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_NOTIFICATION))
        } else {
            vibrateBeforeTiramisu(effect)
        }
    }

    // Android 13 replaced the AudioAttributes form with VibrationAttributes, used above from 13 on.
    @Suppress("DEPRECATION")
    private fun vibrateBeforeTiramisu(effect: VibrationEffect) =
        vibrator.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).build())

    companion object {
        /** The phone's vibrator; null when it has none. */
        fun of(context: Context): AndroidGuidanceVibrator? {
            val vibrator =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.getSystemService(VibratorManager::class.java)?.defaultVibrator
                } else {
                    context.getSystemService(Vibrator::class.java)
                }
            if (vibrator?.hasVibrator() != true) return null
            return AndroidGuidanceVibrator(vibrator, context.getSystemService(AudioManager::class.java))
        }
    }
}

/** How long each cue vibrates: a turn a short tap, arrival a longer one. */
internal val GuidanceCue.millis: Long
    get() =
        when (this) {
            GuidanceCue.Turn -> 80L
            GuidanceCue.Arrival -> 250L
        }
