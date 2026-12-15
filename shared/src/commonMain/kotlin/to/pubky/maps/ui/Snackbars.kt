package to.pubky.maps.ui

import androidx.compose.material3.SnackbarHostState

/**
 * Takes the snackbar on screen away for a new message, which then shows at once instead of queueing
 * behind it: an answer to what the user just did is about now, the one before it no longer.
 */
fun SnackbarHostState.makeRoom() {
    currentSnackbarData?.dismiss()
}
