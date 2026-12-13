package to.pubky.maps.ui

import androidx.compose.runtime.Composable

/**
 * Whether an assistive service drives the phone: a screen reader that explores by touch (TalkBack),
 * or a service that performs gestures for the user (Switch Access, Voice Access). The map then
 * shows every control and hides none by itself. A service that only reads the screen, as a password
 * manager's, does not count.
 */
@Composable
expect fun rememberAssistiveService(): Boolean
