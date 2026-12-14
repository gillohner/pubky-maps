package to.pubky.maps.net

import androidx.compose.runtime.Composable

/** Not followed on iOS yet: the map never says "no connection" there. */
@Composable
actual fun rememberConnected(): Boolean = true
