package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/** The zoom buttons show when the user switched them on, and always while an assistive service is on. */
internal fun zoomButtonsShown(
    setting: Boolean,
    assistive: Boolean,
): Boolean = setting || assistive

/**
 * The state the map's controls share with the live map: whether the map is turned or tilted
 * ([turned], so the compass shows).
 */
@Stable
class MapChromeState {
    var turned by mutableStateOf(false)
}

@Composable
fun rememberMapChromeState(): MapChromeState = remember { MapChromeState() }
