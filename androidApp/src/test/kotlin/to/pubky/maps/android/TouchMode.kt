package to.pubky.maps.android

import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager

/**
 * The phone in touch mode, as after a tap with a finger: there a clickable takes no focus of its own
 * (Robolectric itself stays in keyboard mode, where every clickable does).
 */
internal val TouchMode =
    object : InputModeManager {
        override val inputMode = InputMode.Touch

        override fun requestInputMode(inputMode: InputMode) = inputMode == InputMode.Touch
    }
