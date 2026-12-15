package to.pubky.maps.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.ui.unit.IntOffset

/**
 * How one full screen gives way to the next (Settings and its pages, Offline maps, Bookmarks,
 * Account, the write pages), for `NavHost`. Forward, the new screen slides in from the end by a
 * tenth of its width and fades in (spatial, about 300 ms) while the old one fades out; Back is the
 * reverse. A tenth, not the whole width: the eye reads a direction without the page crossing the
 * screen. The end follows the reading direction ([AnimatedContentTransitionScope.SlideDirection.Start]
 * is the end's way in), so a phone that reads from the right slides from the left. With animations
 * removed, Compose ends each on its first frame.
 */
object ScreenTransitions {
    /** The share of the screen's width a screen slides by. */
    private const val SLIDE_SHARE = 10

    /** A screen opened forward: in from the end. */
    val enter: AnimatedContentTransitionScope<*>.() -> EnterTransition = {
        slideIntoContainer(
            AnimatedContentTransitionScope.SlideDirection.Start,
            animationSpec = Motion.spatial<IntOffset>(),
            initialOffset = { it / SLIDE_SHARE },
        ) + fadeIn(Motion.effects())
    }

    /** The screen a forward move leaves: it fades where it is. */
    val exit: AnimatedContentTransitionScope<*>.() -> ExitTransition = { fadeOut(Motion.effects()) }

    /** The screen Back comes back to: it fades in where it was. */
    val popEnter: AnimatedContentTransitionScope<*>.() -> EnterTransition = { fadeIn(Motion.effects()) }

    /** The screen Back leaves: out towards the end. */
    val popExit: AnimatedContentTransitionScope<*>.() -> ExitTransition = {
        slideOutOfContainer(
            AnimatedContentTransitionScope.SlideDirection.End,
            animationSpec = Motion.spatial<IntOffset>(),
            targetOffset = { it / SLIDE_SHARE },
        ) + fadeOut(Motion.effects())
    }
}
