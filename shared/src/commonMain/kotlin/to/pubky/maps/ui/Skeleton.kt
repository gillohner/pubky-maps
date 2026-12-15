package to.pubky.maps.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** What TalkBack says of grey bars that stand for a part still loading. */
const val LOADING = "Loading…"

/** One grey bar in [MapSurfaces.skeleton], [height] high, rounded at its ends; static, so the page does not flicker. */
@Composable
fun SkeletonBar(
    modifier: Modifier = Modifier,
    height: Dp = 14.dp,
) {
    Box(
        modifier
            .height(height)
            .clip(CircleShape)
            .background(MapSurfaces.skeleton),
    )
}

/**
 * Grey bars for a part with a known shape that is still loading, one per share of the width in
 * [lines]. TalkBack hears "Loading…" on the block, not each bar, and only where [spoken]: a page with
 * several parts loading says it once.
 */
@Composable
fun SkeletonBlock(
    lines: List<Float>,
    modifier: Modifier = Modifier,
    spoken: Boolean = true,
) {
    Column(
        modifier
            .padding(horizontal = Space.lg, vertical = Space.md)
            .clearAndSetSemantics { if (spoken) contentDescription = LOADING },
        verticalArrangement = Arrangement.spacedBy(Space.md),
    ) {
        lines.forEach { share -> SkeletonBar(Modifier.fillMaxWidth(share)) }
    }
}
