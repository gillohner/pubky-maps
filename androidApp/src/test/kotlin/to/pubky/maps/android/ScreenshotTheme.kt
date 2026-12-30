package to.pubky.maps.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalCursorBlinkEnabled
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * The app's theme for a screenshot taken by Roborazzi's `captureRoboImage { }`, with a focused text
 * field's cursor shown steadily. Its blink waits on the real clock (Compose's `delay(500)` runs on
 * kotlinx' own timer, not on Robolectric's paused looper), so a capture that takes more than half a
 * second on a busy machine would draw the field without its cursor and fail the comparison
 * (write-lists-new; search-typing is exposed the same way). Captures in a class with a Compose test
 * rule do not need it: the rule's clock drives that delay.
 *
 * Its first composition also lets Compose's main-thread dispatcher post itself again
 * ([ComposeDispatcherRevival.revive]): work sent from another thread just before Robolectric's looper
 * reset leaves it counting lost posts, and then the capture's effects never run (the likely reason the
 * place sheet of write-inline-tag-smallphone-dark once stayed hidden, its opening effect never run).
 */
@Composable
fun ScreenshotTheme(
    highContrast: Boolean = false,
    content: @Composable () -> Unit,
) {
    // In the composition, before any effect of the capture is dispatched; once per capture. It remembers
    // revive's result, so the remembered value is not Unit (lint checks test sources).
    remember { ComposeDispatcherRevival.revive() }
    CompositionLocalProvider(LocalCursorBlinkEnabled provides false) { PubkyMapsTheme(highContrast = highContrast) { content() } }
}
