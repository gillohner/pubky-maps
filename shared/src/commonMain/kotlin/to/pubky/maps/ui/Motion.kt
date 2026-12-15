package to.pubky.maps.ui

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.TweenSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.MotionDurationScale
import org.maplibre.compose.camera.CameraAnimation
import org.maplibre.compose.camera.CubicBezier
import kotlin.time.Duration.Companion.milliseconds

/**
 * How things move. The springs have the values of Material 3's standard motion scheme, written out:
 * Material 3 1.4.0 keeps `MaterialTheme.motionScheme` internal. Spatial springs move and size
 * things; effects springs fade and tint them. No screen sets a duration or a spring of its own.
 */
object Motion {
    /** Moves and resizes: about 300 ms. */
    fun <T> spatial(): SpringSpec<T> = spring(dampingRatio = 0.9f, stiffness = 700f)

    /** Small moves (a row, an icon): about 200 ms. */
    fun <T> spatialFast(): SpringSpec<T> = spring(dampingRatio = 0.9f, stiffness = 1400f)

    /** Large moves (a bar that grows into a page): about 450 ms. */
    fun <T> spatialSlow(): SpringSpec<T> = spring(dampingRatio = 0.9f, stiffness = 300f)

    /** Fades and tints: about 200 ms. */
    fun <T> effects(): SpringSpec<T> = spring(dampingRatio = 1f, stiffness = 1600f)

    /** Quick fades (a control that leaves): about 100 ms. */
    fun <T> effectsFast(): SpringSpec<T> = spring(dampingRatio = 1f, stiffness = 3800f)

    /** A bottom sheet settling: about 400 ms, the one spring that overshoots (about 1.5 %). */
    fun <T> sheet(): SpringSpec<T> = spring(dampingRatio = 0.8f, stiffness = 380f)

    /** A route's line drawing in from its start to its end: 600 ms on Material's standard curve. */
    val routeLine: TweenSpec<Float> = tween(durationMillis = 600, easing = CubicBezierEasing(0.2f, 0f, 0f, 1f))

    /** Between the starts of things that come in one after the other. */
    const val STAGGER_MS = 20

    /**
     * One of a row of things that come in one after the other (the search page's tiles): the effects'
     * 200 ms, started [STAGGER_MS] after the one before it. A spring cannot wait for its turn, so this is
     * a timed curve, as [routeLine] is.
     */
    fun <T> staggered(index: Int): FiniteAnimationSpec<T> =
        tween(durationMillis = 200, delayMillis = index * STAGGER_MS, easing = LinearOutSlowInEasing)

    /** The camera slows into its end: Material's emphasized curve. */
    private val CameraEasing = CubicBezier(0.2, 0.0, 0.0, 1.0)

    /** The camera to a place that is in view. */
    val cameraToPlace: CameraAnimation =
        CameraAnimation.Ease {
            duration = 350.milliseconds
            easing = CameraEasing
        }

    /** The camera to a fit: results, a route, a track, an area. */
    val cameraToFit: CameraAnimation =
        CameraAnimation.Ease {
            duration = 500.milliseconds
            easing = CameraEasing
        }

    /**
     * The camera to a place out of view: it zooms out, moves and zooms in. Within three screens of the
     * view ([far] false) it takes 600 ms, beyond that 1200 ms.
     */
    fun cameraFly(far: Boolean): CameraAnimation = CameraAnimation.Fly { duration = if (far) 1200.milliseconds else 600.milliseconds }
}

/**
 * Whether Android's "Remove animations" is on (the animator duration scale is 0). Compose ends its
 * own animations on their first frame then, and the map's camera and layers follow the same scale;
 * this is for what the app decides itself: a control that would blink out and in is not hidden at all.
 */
@Composable
fun reducedMotion(): Boolean = rememberCoroutineScope().coroutineContext[MotionDurationScale]?.scaleFactor == 0f
