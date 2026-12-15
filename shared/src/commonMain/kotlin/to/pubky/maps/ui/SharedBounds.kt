package to.pubky.maps.ui

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale

/**
 * Where one thing may grow into another on the map screen: the screen's [shared] transition scope,
 * and the [visibility] scope of the part being shown or hidden (the search page, a sheet, a panel).
 * Null outside such a part: a row drawn elsewhere (a screenshot of the list alone) has no bounds to share.
 */
class TransitionScopes(
    val shared: SharedTransitionScope,
    val visibility: AnimatedVisibilityScope,
)

/** The scopes of the part of the map screen this is composed in ([TransitionScopes]). */
val LocalTransitionScopes = compositionLocalOf<TransitionScopes?> { null }

/** The two things that grow into what they open. */
internal const val SEARCH_BAR_BOUNDS = "search-bar"

internal fun placeBoundsKey(uri: String) = "place:$uri"

/**
 * This element's bounds are shared under [key] with the element of the same key in the part that
 * takes its place: one grows into the other with [Motion.spatialSlow] while their contents
 * cross-fade ([Motion.effects]), cut to [shape]. The content keeps its own size and its top (it is
 * not measured again on each frame), so a list under a bar is laid out once. Without
 * [LocalTransitionScopes], or with a null [key], it is as it was.
 */
@Composable
fun Modifier.sharedBoundsOf(
    key: String?,
    shape: Shape = RectangleShape,
): Modifier {
    val scopes = LocalTransitionScopes.current
    if (scopes == null || key == null) return this
    return with(scopes.shared) {
        this@sharedBoundsOf.sharedBounds(
            sharedContentState = rememberSharedContentState(key),
            animatedVisibilityScope = scopes.visibility,
            enter = fadeIn(Motion.effects()),
            exit = fadeOut(Motion.effects()),
            boundsTransform = GrowInto,
            resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.FillWidth, Alignment.TopCenter),
            clipInOverlayDuringTransition = OverlayClip(shape),
        )
    }
}

private val GrowInto = BoundsTransform { _, _ -> Motion.spatialSlow() }

/**
 * One of a row of things that come in with the part they are in ([LocalTransitionScopes]): it fades
 * in and grows from 0.92, [index] steps of [Motion.STAGGER_MS] after the first. It leaves with its part.
 */
@Composable
fun Modifier.staggeredEnter(index: Int): Modifier {
    val scopes = LocalTransitionScopes.current ?: return this
    return with(scopes.visibility) {
        this@staggeredEnter.animateEnterExit(
            enter = fadeIn(Motion.staggered(index)) + scaleIn(Motion.staggered(index), initialScale = TILE_START_SCALE),
            exit = ExitTransition.None,
        )
    }
}

internal const val TILE_START_SCALE = 0.92f
