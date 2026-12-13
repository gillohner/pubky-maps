package to.pubky.maps.map

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest
import to.pubky.maps.ui.Motion
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** A move by the user's fingers fades the controls once it has lasted this long: a tap's jiggle does not. */
internal val FadeAfterGesture: Duration = 250.milliseconds

/** The faded controls come back this long after the map came to rest. */
internal val ShowAfterRest: Duration = 400.milliseconds

/**
 * Whether the controls are faded while the map moves, from whether a move by the user's fingers runs
 * now ([gestureMoving]): faded once a move lasted [FadeAfterGesture], shown again [ShowAfterRest]
 * after the map rests. A move the app makes (a search's fit, My location) is no gesture and fades
 * nothing. Starts shown.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun fadedWhileMoving(gestureMoving: Flow<Boolean>): Flow<Boolean> =
    gestureMoving
        .distinctUntilChanged()
        .transformLatest { moving ->
            delay(if (moving) FadeAfterGesture else ShowAfterRest)
            emit(moving)
        }.onStart { emit(false) }
        .distinctUntilChanged()

/**
 * What the map's own rules may do: fade the controls while the user moves the map, and hide them
 * at a tap on the empty map. Neither while an assistive service drives the phone (TalkBack takes
 * the map's gestures, and a control must not leave by itself), nor with animations removed (a
 * control that blinks out and in is worse than one that stays), nor during guidance (its banner
 * and buttons stay while the user looks around).
 */
internal data class ChromeRules(
    val fadeOnMove: Boolean,
    val tapHides: Boolean,
)

internal fun chromeRules(
    assistive: Boolean,
    reducedMotion: Boolean,
    guidance: Boolean,
): ChromeRules {
    val own = !assistive && !reducedMotion && !guidance
    return ChromeRules(fadeOnMove = own, tapHides = own)
}

/** What shows over the map now. The credits always show. */
internal data class ChromeShown(
    /** The search bar, with Settings and the offline icon in it. */
    val bar: Boolean,
    /** Layers, My location and the zoom buttons. */
    val buttons: Boolean,
    /** The compass, while the map is turned or tilted. */
    val compass: Boolean,
    /** A notice of priority 2 and lower (the missing parts of the app). */
    val notice: Boolean,
    /** A notice of priority 1 ("The map could not load"): it says why the map is blank, so the map alone keeps it. */
    val urgentNotice: Boolean,
)

/**
 * What shows of the map's controls: [mapAlone] (the user tapped the empty map) leaves only the map,
 * the credits and a priority 1 notice; [faded] (the user moves the map) takes the buttons and the
 * notices away while the search bar, the credits and the compass stay. [turned]: the map is turned
 * or tilted.
 */
internal fun chromeShown(
    mapAlone: Boolean,
    faded: Boolean,
    turned: Boolean,
): ChromeShown =
    ChromeShown(
        bar = !mapAlone,
        buttons = !mapAlone && !faded,
        compass = !mapAlone && turned,
        notice = !mapAlone && !faded,
        urgentNotice = !faded,
    )

/** The zoom buttons show when the user switched them on, and always while an assistive service is on. */
internal fun zoomButtonsShown(
    setting: Boolean,
    assistive: Boolean,
): Boolean = setting || assistive

/**
 * The state the map's controls share with the live map: whether the user's fingers move the map
 * ([gestureMoving], set by the map route from the camera), whether the map is the screen alone
 * ([mapAlone], after a tap on the empty map), and whether the map is turned or tilted.
 */
@Stable
class MapChromeState {
    var gestureMoving by mutableStateOf(false)
    var turned by mutableStateOf(false)

    /** The search bar and the buttons are away: a tap on the empty map took them. */
    var mapAlone by mutableStateOf(false)
        internal set

    /** Whether a tap on the empty map may take the controls away now (nothing open, the map's own rules). */
    internal var tapMayHide by mutableStateOf(false)

    /** A tap on the map where there is no place: takes the controls away, or brings them back. */
    fun onEmptyMapTap() {
        mapAlone = if (mapAlone) false else tapMayHide
    }

    /** Back, or anything that opens over the map, brings the controls back. */
    internal fun showControls() {
        mapAlone = false
    }
}

@Composable
fun rememberMapChromeState(): MapChromeState = remember { MapChromeState() }

/** Whether the controls are faded now, by [fadedWhileMoving] of the chrome's gesture moves; never while [rules] forbid it. */
@Composable
internal fun rememberFaded(
    chrome: MapChromeState,
    rules: ChromeRules,
): Boolean {
    var faded by remember { mutableStateOf(false) }
    LaunchedEffect(chrome, rules.fadeOnMove) {
        if (!rules.fadeOnMove) {
            faded = false
            return@LaunchedEffect
        }
        fadedWhileMoving(snapshotFlow { chrome.gestureMoving }).collect { faded = it }
    }
    return faded
}

/**
 * A control that fades in and out with [shown]: out quickly (effects fast), in with the effects
 * spring, through the layer's alpha (no recomposition per frame). Under half its alpha it takes no
 * tap and TalkBack does not reach it; fully faded it is not placed at all, so it is neither drawn
 * nor in the way of a finger on the map, while it keeps its room (the controls around it stay put).
 */
@Composable
internal fun FadingControl(
    shown: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val alpha = animateFloatAsState(if (shown) 1f else 0f, if (shown) Motion.effects() else Motion.effectsFast(), label = "control")
    val interactive by remember { derivedStateOf { alpha.value >= 0.5f } }
    val drawn by remember { derivedStateOf { alpha.value > 0f } }
    Layout(
        content = content,
        modifier =
            modifier
                .graphicsLayer { this.alpha = alpha.value }
                .then(if (interactive) Modifier else Modifier.clearAndSetSemantics {})
                .then(if (drawn && !interactive) Modifier.pointerInput(Unit) { swallowTouches() } else Modifier),
    ) { measurables, constraints ->
        val placeables = measurables.map { it.measure(constraints) }
        layout(placeables.maxOfOrNull { it.width } ?: 0, placeables.maxOfOrNull { it.height } ?: 0) {
            if (drawn) placeables.forEach { it.place(0, 0) }
        }
    }
}

/** Takes every touch before the control under it sees one: it is on its way out. */
private suspend fun PointerInputScope.swallowTouches() {
    awaitPointerEventScope {
        while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
    }
}
