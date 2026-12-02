package to.pubky.maps.search

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import to.pubky.maps.ui.AppIcons

/** The Material glyph of each kind of place (Apache-2.0, from google/material-design-icons). */
private val KIND_GLYPHS: Map<PlaceKind, String> =
    mapOf(
        PlaceKind.Food to
            "M11 9H9V2H7v7H5V2H3v7c0 2.12 1.66 3.84 3.75 3.97V22h2.5v-9.03C11.34 12.84 13 11.12 13 9V2h-2v7z" +
            "m5-3v8h2.5v8H21V2c-2.76 0-5 2.24-5 4z",
        // local_cafe
        PlaceKind.Cafe to
            "M20 3H4v10c0 2.21 1.79 4 4 4h6c2.21 0 4-1.79 4-4v-3h2c1.11 0 2-.9 2-2V5c0-1.11-.89-2-2-2z" +
            "m0 5h-2V5h2v3zM4 19h16v2H4z",
        // local_bar
        PlaceKind.Bar to "M21 5V3H3v2l8 9v5H6v2h12v-2h-5v-5l8-9zM7.43 7L5.66 5h12.69l-1.78 2H7.43z",
        // bakery_dining
        PlaceKind.Bakery to
            "M19.28,16.34C18.07,15.45,17.46,15,17.46,15s0.32-0.59,0.96-1.78 " +
            "c0.38-0.59,1.22-0.59,1.6,0l0.81,1.26c0.19,0.3,0.21,0.68,0.06,1l-0.22,0.47C20.42,16.49,19.76,16.67,19.28,16.34z " +
            "M4.72,16.34 " +
            "c-0.48,0.33-1.13,0.15-1.39-0.38L3.1,15.49c-0.15-0.32-0.13-0.7,0.06-1l0.81-1.26c0.38-0.59,1.22-0.59,1.6,0 " +
            "C6.22,14.41,6.54,15,6.54,15S5.93,15.45,4.72,16.34z " +
            "M15.36,9.37c0.09-0.68,0.73-1.06,1.27-0.75l1.59,0.9 " +
            "c0.46,0.26,0.63,0.91,0.36,1.41L16.5,15h-1.8L15.36,9.37z " +
            "M8.63,9.37L9.3,15H7.5l-2.09-4.08c-0.27-0.5-0.1-1.15,0.36-1.41l1.59-0.9 " +
            "C7.89,8.31,8.54,8.69,8.63,9.37z " +
            "M13.8,15h-3.6L9.46,8.12C9.39,7.53,9.81,7,10.34,7h3.3c0.53,0,0.94,0.53,0.88,1.12L13.8,15z",
        PlaceKind.Transit to
            "M12 2c-4.42 0-8 .5-8 4v9.5C4 17.43 5.57 19 7.5 19L6 20.5v.5h12v-.5L16.5 19c1.93 0 3.5-1.57 3.5-3.5V6" +
            "c0-3.5-3.58-4-8-4zM7.5 17c-.83 0-1.5-.67-1.5-1.5S6.67 14 7.5 14s1.5.67 1.5 1.5S8.33 17 7.5 17zm3.5-6H6V6h5v5z" +
            "m5.5 6c-.83 0-1.5-.67-1.5-1.5s.67-1.5 1.5-1.5 1.5.67 1.5 1.5-.67 1.5-1.5 1.5zm1.5-6h-5V6h5v5z",
        PlaceKind.Culture to "M4 10h3v7H4zm6.5 0h3v7h-3zM2 19h20v3H2zm15-9h3v7h-3zm-5-9L2 6v2h20V6z",
        PlaceKind.Education to "M5 13.18v4L12 21l7-3.82v-4L12 17l-7-3.82zM12 3L1 9l11 6 9-4.91V17h2V9L12 3z",
        PlaceKind.Shop to
            "M19 6h-2c0-2.76-2.24-5-5-5S7 3.24 7 6H5c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2V8" +
            "c0-1.1-.9-2-2-2zm-7-3c1.66 0 3 1.34 3 3H9c0-1.66 1.34-3 3-3zm0 10c-2.76 0-5-2.24-5-5h2c0 1.66 1.34 3 3 3" +
            "s3-1.34 3-3h2c0 2.76-2.24 5-5 5z",
        PlaceKind.Nature to "M14 6l-3.75 5 2.85 3.8-1.6 1.2C9.81 13.75 7 10 7 10l-6 8h22L14 6z",
        PlaceKind.Area to
            "M15 11V5l-3-3-3 3v2H3v14h18V11h-6zm-8 8H5v-2h2v2zm0-4H5v-2h2v2zm0-4H5V9h2v2zm6 8h-2v-2h2v2zm0-4h-2v-2h2v2z" +
            "m0-4h-2V9h2v2zm0-4h-2V5h2v2zm6 12h-2v-2h2v2zm0-4h-2v-2h2v2z",
        PlaceKind.Street to
            "M13 10h5l3-3-3-3h-5V2h-2v2H4v6h7v2H6l-3 3 3 3h5v4h2v-4h7v-6h-7v-2zM6 6h11.17l1 1-1 1H6V6z" +
            "m12 10H6.83l-1-1 1-1H18v2z",
        PlaceKind.Point to
            "M12 8c-2.21 0-4 1.79-4 4s1.79 4 4 4 4-1.79 4-4-1.79-4-4-4zm8.94 3c-.46-4.17-3.77-7.48-7.94-7.94V1h-2v2.06" +
            "C6.83 3.52 3.52 6.83 3.06 11H1v2h2.06c.46 4.17 3.77 7.48 7.94 7.94V23h2v-2.06c4.17-.46 7.48-3.77 7.94-7.94" +
            "H23v-2h-2.06zM12 19c-3.87 0-7-3.13-7-7s3.13-7 7-7 7 3.13 7 7-3.13 7-7 7z",
    )

/** A white dot: the glyph of a place of no particular kind on its pin. */
private const val DOT = "M12 8a4 4 0 1 0 0 8a4 4 0 1 0 0-8z"

private val kindIcons: Map<PlaceKind, ImageVector> =
    PlaceKind.entries.associateWith { kind ->
        val glyph = KIND_GLYPHS[kind]
        if (glyph == null) {
            AppIcons.Place
        } else {
            ImageVector
                .Builder(name = "Kind$kind", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
                .addPath(PathParser().parsePathString(glyph).toNodes(), fill = SolidColor(Color.Black))
                .build()
        }
    }

/** The icon of [kind] for lists (tinted by the list). */
val PlaceKind.icon: ImageVector get() = kindIcons.getValue(this)

/** The pin's outline: a round head over a point at the bottom middle, 24 x 30 units. */
private const val PIN =
    "M12 1C6.48 1 2 5.48 2 11c0 6.6 8.1 15.9 9.3 17.3c.38.44 1.02.44 1.4 0C13.9 26.9 22 17.6 22 11C22 5.48 17.52 1 12 1z"

/** Height of a pin's viewport; its tip is at the bottom, so the pin is drawn above its point. */
internal const val PIN_VIEWPORT_HEIGHT = 30f

/**
 * The map pin of [kind]: [fill] with a white outline and the kind's white glyph in its head. The tip
 * sits at the bottom middle, so the pin stands on its point and leaves the point's own map label
 * readable beside it.
 */
internal fun pinIcon(
    kind: PlaceKind,
    fill: Color,
): ImageVector {
    val glyph = KIND_GLYPHS[kind] ?: DOT
    return ImageVector
        .Builder(
            name = "Pin$kind",
            defaultWidth = 24.dp,
            defaultHeight = 30.dp,
            viewportWidth = 24f,
            viewportHeight = PIN_VIEWPORT_HEIGHT,
        ).addPath(
            PathParser().parsePathString(PIN).toNodes(),
            fill = SolidColor(fill),
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.5f,
        ).addGroup(
            scaleX = GLYPH_SCALE,
            scaleY = GLYPH_SCALE,
            translationX = 12f - 12f * GLYPH_SCALE,
            translationY =
                11f - 12f * GLYPH_SCALE,
        ).addPath(PathParser().parsePathString(glyph).toNodes(), fill = SolidColor(Color.White))
        .clearGroup()
        .build()
}

/** The glyph fills about half the pin's head. */
private const val GLYPH_SCALE = 0.5f

/** A round badge's outline: a circle filling its 24 x 24 units. */
private const val BADGE = "M12 1a11 11 0 1 0 0 22a11 11 0 1 0 0-22z"

/** The glyph fills a bit more than half of a badge. */
private const val BADGE_GLYPH_SCALE = 0.58f

/**
 * The round map badge of [kind]: [fill] with a white outline and the kind's white glyph (a dot for a
 * place of no particular kind), centred on its point.
 */
internal fun badgeIcon(
    kind: PlaceKind,
    fill: Color,
): ImageVector =
    ImageVector
        .Builder(name = "Badge$kind", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            PathParser().parsePathString(BADGE).toNodes(),
            fill = SolidColor(fill),
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2f,
        ).addGroup(
            scaleX = BADGE_GLYPH_SCALE,
            scaleY = BADGE_GLYPH_SCALE,
            translationX = 12f - 12f * BADGE_GLYPH_SCALE,
            translationY = 12f - 12f * BADGE_GLYPH_SCALE,
        ).addPath(PathParser().parsePathString(KIND_GLYPHS[kind] ?: DOT).toNodes(), fill = SolidColor(Color.White))
        .clearGroup()
        .build()

/** A round map badge's ring to hold another icon: [fill] inside a [ring] outline, the size of [badgeIcon]. */
internal fun ringIcon(
    fill: Color,
    ring: Color,
): ImageVector =
    ImageVector
        .Builder(name = "Ring", defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            PathParser().parsePathString(BADGE).toNodes(),
            fill = SolidColor(fill),
            stroke = SolidColor(ring),
            strokeLineWidth = 2f,
        ).build()
