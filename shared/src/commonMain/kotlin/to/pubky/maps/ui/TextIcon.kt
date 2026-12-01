package to.pubky.maps.ui

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * An icon that sits in a line of text (a badge, a chip, a note), [size] in sp, so it grows with the
 * user's font size as the text beside it does, through the same font-scale curve (Android's is
 * non-linear: at 200 % 14 sp is drawn 26 dp tall). In dp a 14 dp icon beside 14 sp text drawn at
 * 26 dp reads as a dot. Icons that stand alone (icon buttons, the map's round buttons) stay in dp,
 * as Material's do.
 */
@Composable
internal fun TextIcon(
    icon: ImageVector,
    contentDescription: String?,
    size: TextUnit,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
) {
    Icon(icon, contentDescription, modifier.size(with(LocalDensity.current) { size.toDp() }), tint)
}

/**
 * The icon beside a button's, chip's or pill's label ("Start", "Share", "Add server"): Material's
 * 18 dp at the normal font size, in sp so at 200 % it is 30 dp beside the 26 dp label instead of
 * staying 18 dp; the same arrow is then as big on the route card's Start as on guidance's Re-centre.
 * The label says what it does, so the icon is decoration (no content description).
 */
@Composable
internal fun LabelIcon(
    icon: ImageVector,
    modifier: Modifier = Modifier,
) {
    TextIcon(icon, contentDescription = null, size = LABEL_ICON_SIZE, modifier = modifier)
}

/** [LabelIcon]'s size: Material's 18 dp button icon (`ButtonDefaults.IconSize`), in sp. */
internal val LABEL_ICON_SIZE = 18.sp
