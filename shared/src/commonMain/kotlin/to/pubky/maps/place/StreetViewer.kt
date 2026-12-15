package to.pubky.maps.place

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.MapButton
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.TouchTarget
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Street view, as Google Maps' Street View and Apple's Look Around: one of Panoramax' photos over the
 * whole screen, walked through without leaving the app.
 *
 * - A 360° photo turns with a drag and zooms with a pinch; a flat photo zooms with a pinch.
 * - An arrow on the road for each step ([StreetWalkState.links]): forward and back along the photo's
 *   sequence, and into other sequences close by. A tap on an arrow, or on the road in its direction,
 *   steps there. A step out of view shows at the stage's edge, turned the way it lies.
 * - A minimap at the bottom start with where the photo was taken and the view cone; who took it,
 *   when, its licence, and **Report** (Panoramax' page of the photo, where it is reported).
 *
 * [yaw] is where the user looks, in degrees from north ([onYaw] as it turns); a flat photo looks
 * where its camera looked. [minimap] draws the map under the cone (the live map in the app, a
 * stand-in in tests, as MapLibre cannot draw on the JVM).
 */
@Composable
fun StreetViewer(
    state: StreetWalkState?,
    yaw: Double,
    onYaw: (Double) -> Unit,
    onStep: (StreetLink) -> Unit,
    onRetry: () -> Unit,
    onOpenLink: (String) -> Unit,
    onBack: () -> Unit,
    minimap: @Composable (point: GeoPoint, modifier: Modifier) -> Unit = { _, modifier -> MinimapStandIn(modifier) },
) {
    val photo = state?.photo
    // A flat photo cannot turn: the view looks where its camera looked.
    val looking = if (photo != null && !photo.panorama) photo.heading ?: yaw else yaw
    LaunchedEffect(photo?.id) { if (photo != null && !photo.panorama && photo.heading != null) onYaw(photo.heading) }
    // How much of the stage's bottom the minimap and the card take: the arrows stand above them.
    var bottomPx by remember { mutableIntStateOf(0) }
    // The row's height and the screen's edge under it; the arrows keep the system bars' room themselves.
    val bottom = with(LocalDensity.current) { bottomPx.toDp() } + Space.lg
    // How wide the stage's view is, for the minimap's cone: measured by the stage.
    var viewDegrees by remember { mutableDoubleStateOf(FLAT_VIEW_DEGREES) }
    Box(Modifier.fillMaxSize().background(MapColors.PhotoStage)) {
        if (photo != null) {
            Stage(photo, state.links, state.stepping, looking, bottom, onYaw, onStep) { viewDegrees = it }
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                when {
                    state == null || (!state.failed && !state.gone) -> StageText("Loading street view…")
                    state.failed -> StageText("No Panoramax server could be reached.", onRetry)
                    else -> StageText("Panoramax has no photo here.")
                }
            }
        }
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(Space.lg)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MapButton(icon = AppIcons.ArrowBack, contentDescription = "Back", onClick = onBack)
                AnimatedVisibility(
                    visible = photo != null && (state.failed || state.gone),
                    enter = fadeIn(Motion.effects()),
                    exit = fadeOut(Motion.effectsFast()),
                    modifier = Modifier.weight(1f).padding(start = Space.sm),
                ) {
                    StepNotice(
                        if (state?.failed ==
                            true
                        ) {
                            "Couldn't reach Panoramax"
                        } else {
                            "That photo is gone"
                        },
                        state?.failed == true,
                        onRetry,
                    )
                }
            }
            Box(Modifier.weight(1f))
            if (photo != null) {
                Row(
                    Modifier.onSizeChanged { bottomPx = it.height },
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(Space.sm),
                ) {
                    photo.point?.let { point -> Minimap(point, looking, viewDegrees, minimap) }
                    PhotoCard(photo, onOpenLink, Modifier.weight(1f, fill = false).widthIn(max = CARD_MAX_WIDTH))
                }
            }
        }
    }
}

/** The photo with its arrows; a step cross-fades the old photo out as it grows, the way a walk forward looks. */
@Composable
private fun Stage(
    photo: StreetPhoto,
    links: List<StreetLink>,
    stepping: String?,
    yaw: Double,
    bottom: Dp,
    onYaw: (Double) -> Unit,
    onStep: (StreetLink) -> Unit,
    onViewDegrees: (Double) -> Unit,
) {
    var zoom by remember(photo.id) { mutableFloatStateOf(1f) }
    val currentYaw by rememberUpdatedState(yaw)
    val currentLinks by rememberUpdatedState(links)
    val from = photo.point
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val widthPx = constraints.maxWidth.toFloat()
        val heightPx = constraints.maxHeight.toFloat()
        val turnWidth = max(maxWidth, maxHeight * 2) * zoom
        val turnPx = with(LocalDensity.current) { turnWidth.toPx() }
        val fov = if (photo.panorama) 360.0 * widthPx / turnPx else fieldOfView(photo, zoom)
        // Read by the gestures as they are now: a pinch changes both while a drag goes on.
        val currentTurnPx by rememberUpdatedState(turnPx)
        val currentFov by rememberUpdatedState(fov)
        SideEffect { onViewDegrees(fov) }
        val description = streetViewDescription(photo, yaw)
        val actions =
            buildList {
                if (photo.panorama) {
                    add(CustomAccessibilityAction("Turn left") { onYaw(currentYaw - TURN_STEP_DEGREES).let { true } })
                    add(CustomAccessibilityAction("Turn right") { onYaw(currentYaw + TURN_STEP_DEGREES).let { true } })
                }
            }
        Box(
            Modifier
                .fillMaxSize()
                .semantics {
                    contentDescription = description
                    liveRegion = LiveRegionMode.Polite
                    customActions = actions
                }.pointerInput(photo.id, photo.panorama) {
                    detectTransformGestures { _, pan, zoomChange, _ ->
                        zoom = (zoom * zoomChange).coerceIn(1f, MAX_ZOOM)
                        if (photo.panorama) onYaw(normalised(currentYaw - pan.x / currentTurnPx * 360))
                    }
                }.pointerInput(photo.id) {
                    detectTapGestures { tap ->
                        // A tap on the road (the lower half) steps to the arrow in that direction.
                        if (tap.y < size.height * ROAD_FROM || from == null) return@detectTapGestures
                        val direction = currentYaw + (tap.x - size.width / 2f) / size.width * currentFov
                        currentLinks
                            .map { it to angleBetween(bearingOf(from, it.point), direction) }
                            .filter { it.second <= ROAD_TAP_DEGREES }
                            .minByOrNull { it.second }
                            ?.let { onStep(it.first) }
                    }
                },
        ) {
            AnimatedContent(
                photo,
                contentKey = { it.id },
                transitionSpec = {
                    fadeIn(Motion.effects()) togetherWith (fadeOut(Motion.effects()) + scaleOut(Motion.spatial(), targetScale = STEP_SCALE))
                },
                label = "step",
            ) { shown ->
                if (shown.panorama) {
                    Panorama(shown, yaw, turnWidth, turnPx, widthPx, heightPx)
                } else {
                    FlatPhoto(shown, zoom)
                }
            }
        }
        if (from != null) RoadArrows(from, links, stepping, yaw, fov, bottom, onStep)
    }
}

/**
 * A 360° photo as an unrolled turn ([turnWidth] wide, half as high, at least as wide as the stage),
 * with [yaw] in the middle of the stage. Loaded once and drawn three times side by side, so the turn
 * goes all the way round either way. Left to right in every language: the turn is the photo's, not
 * the text's. No thumbnail stands in: Panoramax' thumbnail of a 360° photo is a crop of its front.
 */
@Composable
private fun Panorama(
    photo: StreetPhoto,
    yaw: Double,
    turnWidth: Dp,
    turnPx: Float,
    stageWidthPx: Float,
    stageHeightPx: Float,
) {
    var failed by remember(photo.id) { mutableStateOf(false) }
    if (failed) return Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { StageText("The photo could not be loaded.") }
    // Where yaw is across the photo, as a share of its width: its middle looks where the camera looked.
    val share = 0.5 + normalisedSigned(yaw - (photo.heading ?: 0.0)) / 360
    val left = stageWidthPx / 2 - (share * turnPx).toFloat()
    val top = (stageHeightPx - turnPx / 2) / 2
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(Modifier.fillMaxSize()) {
            LocalRemoteImage.current(
                photo.photoUrl,
                null,
                Modifier
                    .offset { IntOffset(left.roundToInt(), top.roundToInt()) }
                    .requiredSize(turnWidth, turnWidth / 2)
                    .drawWithContent {
                        translate(left = -size.width) { this@drawWithContent.drawContent() }
                        drawContent()
                        translate(left = size.width) { this@drawWithContent.drawContent() }
                    },
                false,
                ContentScale.FillBounds,
            ) { failed = true }
        }
    }
}

/** A flat photo fitted whole, its thumbnail under its larger copy until that loads; a pinch zooms into its middle. */
@Composable
private fun FlatPhoto(
    photo: StreetPhoto,
    zoom: Float,
) {
    var thumbnailFailed by remember(photo.id) { mutableStateOf(false) }
    var photoFailed by remember(photo.id) { mutableStateOf(photo.photoUrl == photo.thumbnailUrl) }
    val image = LocalRemoteImage.current
    Box(
        Modifier.fillMaxSize().graphicsLayer {
            scaleX = zoom
            scaleY = zoom
        },
        contentAlignment = Alignment.Center,
    ) {
        if (thumbnailFailed && photoFailed) {
            StageText("The photo could not be loaded.")
            return@Box
        }
        if (!thumbnailFailed) {
            image(
                photo.thumbnailUrl,
                null,
                Modifier.matchParentSize(),
                false,
                ContentScale.Fit,
            ) { thumbnailFailed = true }
        }
        if (!photoFailed) image(photo.photoUrl, null, Modifier.matchParentSize(), false, ContentScale.Fit) { photoFailed = true }
    }
}

/**
 * An arrow for each step on the road, where its direction is across the view; a step outside the
 * view sits at the stage's edge on its side, or under the others when it lies behind. The arrows
 * stand in the stage above [bottom] (the minimap and the card), on its lower part, the road's. Each
 * arrow points the way its photo lies and names it for TalkBack.
 */
@Composable
private fun RoadArrows(
    from: GeoPoint,
    links: List<StreetLink>,
    stepping: String?,
    yaw: Double,
    fov: Double,
    bottom: Dp,
    onStep: (StreetLink) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = bottom + Space.sm)) {
        // The road's arrows at seven tenths of the room, the one behind a row under them, both in the room.
        val behindY = maxHeight - TouchTarget
        val roadY = minOf(maxHeight * ROAD_ARROWS_AT, behindY - BEHIND_BELOW)
        val placed = spreadArrows(links.map { link -> normalisedSigned(bearingOf(from, link.point) - yaw) }, fov)
        for ((index, link) in links.withIndex()) {
            val (delta, place, spread) = placed[index]
            // Arrows on one spot (two steps out of view on one side, two behind) stand side by side
            // behind, or one over the other at an edge.
            val x = maxWidth * place.x - TouchTarget / 2 + if (place.behind) ARROW_SPACING * spread else 0.dp
            val y = (if (place.behind) minOf(roadY + BEHIND_BELOW, behindY) else roadY) - if (place.behind) 0.dp else ARROW_SPACING * spread
            val label = stepLabel(link, distanceM(from, link.point), delta)
            Surface(
                onClick = { onStep(link) },
                modifier =
                    Modifier
                        .offset(x, y.coerceAtLeast(0.dp))
                        .size(TouchTarget)
                        .semantics {
                            contentDescription = label
                            role = Role.Button
                        },
                shape = CircleShape,
                color = if (link.id == stepping) MaterialTheme.colorScheme.primary else MapColors.StreetArrow,
                contentColor = if (link.id == stepping) MaterialTheme.colorScheme.onPrimary else Color.White,
                border = BorderStroke(ARROW_EDGE, MapColors.StreetArrowEdge),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(AppIcons.Navigation, contentDescription = null, modifier = Modifier.rotate(delta.toFloat()))
                }
            }
        }
    }
}

/** Where an arrow for a step stands: [x] as a share of the stage's width; [behind] in the row under the road's arrows. */
internal data class ArrowPlace(
    val x: Float,
    val behind: Boolean = false,
)

/**
 * In view (within the [fov] less a margin): across the road at its direction ([delta] degrees from
 * the view's middle). Out of view: at the side it lies on, at the edge; behind (more than 135° off):
 * in the middle, a row under the others.
 */
internal fun arrowPlace(
    delta: Double,
    fov: Double,
): ArrowPlace {
    val half = fov / 2
    return when {
        abs(delta) <= half * IN_VIEW_SHARE -> ArrowPlace((0.5 + delta / fov).toFloat())
        abs(delta) >= BEHIND_DEGREES -> ArrowPlace(0.5f, behind = true)
        delta < 0 -> ArrowPlace(EDGE_SHARE)
        else -> ArrowPlace(1 - EDGE_SHARE)
    }
}

/** An arrow's direction ([delta]), its [place], and its share of a spot it shares with others ([spread], in arrows from the spot). */
internal data class PlacedArrow(
    val delta: Double,
    val place: ArrowPlace,
    val spread: Float,
)

/**
 * The places of the arrows for steps [deltas] degrees from the view's middle: as [arrowPlace] says,
 * and arrows on one spot (out of view on one side, or behind) spread over it in the order of their
 * direction: behind, centred side by side; at an edge, the nearest to the view lowest, the others
 * above it.
 */
internal fun spreadArrows(
    deltas: List<Double>,
    fov: Double,
): List<PlacedArrow> {
    val places = deltas.map { arrowPlace(it, fov) }
    val spread = FloatArray(deltas.size)
    for ((place, members) in deltas.indices.groupBy { places[it] }) {
        if (members.size < 2 || (!place.behind && place.x != EDGE_SHARE && place.x != 1 - EDGE_SHARE)) continue
        val ordered =
            if (place.behind) {
                members.sortedBy { normalised(deltas[it]) }
            } else {
                members.sortedBy { abs(deltas[it]) }
            }
        ordered.forEachIndexed { rank, i -> spread[i] = if (place.behind) rank - (members.size - 1) / 2f else rank.toFloat() }
    }
    return deltas.indices.map { PlacedArrow(deltas[it], places[it], spread[it]) }
}

/** "Next photo, 8 m ahead": what TalkBack says of a step's arrow. */
internal fun stepLabel(
    link: StreetLink,
    metres: Double,
    delta: Double,
): String {
    val what =
        when (link.kind) {
            StreetLinkKind.Next -> "Next photo"
            StreetLinkKind.Previous -> "Previous photo"
            StreetLinkKind.Other -> "Other street"
        }
    val side =
        when {
            abs(delta) <= 30 -> "ahead"
            abs(delta) >= 150 -> "behind"
            delta < 0 -> "to the left"
            else -> "to the right"
        }
    return "$what, ${metres.roundToInt().coerceAtLeast(1)} m $side"
}

/** "Street view, photo by Koreller, Jul 2025, looking north-east": the stage for TalkBack, said again after each step. */
internal fun streetViewDescription(
    photo: StreetPhoto,
    yaw: Double,
): String {
    val by = listOfNotNull(photo.author?.let { "photo by $it" }, photo.taken).joinToString(", ")
    return listOf("Street view", by.ifEmpty { null }, "looking ${compassWord(yaw)}").filterNotNull().joinToString(", ")
}

/** One of eight compass words for a bearing in degrees. */
internal fun compassWord(bearing: Double): String = CompassWords[((normalised(bearing) + 22.5) / 45).toInt() % 8]

private val CompassWords = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")

/** How wide the view is, in degrees: a flat photo's own field of view (or a phone camera's), less as it is zoomed. */
private fun fieldOfView(
    photo: StreetPhoto,
    zoom: Float,
): Double = if (photo.panorama) PANORAMA_VIEW_DEGREES else (photo.fieldOfView ?: FLAT_VIEW_DEGREES) / zoom

/**
 * The minimap: [content] (the map) with the photo's point in the middle and the view cone, the map
 * north up. Its words are the stage's ("looking north-east"), so TalkBack skips it.
 */
@Composable
private fun Minimap(
    point: GeoPoint,
    yaw: Double,
    fov: Double,
    content: @Composable (GeoPoint, Modifier) -> Unit,
) {
    val shape = MaterialTheme.shapes.large
    val cone = MaterialTheme.colorScheme.primary
    Box(
        Modifier
            .size(MINIMAP_SIZE)
            .clip(shape)
            .border(MapSurfaces.edge ?: BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), shape)
            .clearAndSetSemantics {},
    ) {
        content(point, Modifier.matchParentSize())
        Canvas(Modifier.matchParentSize()) {
            val centre = Offset(size.width / 2, size.height / 2)
            val radius = size.minDimension * 0.42f
            val sweep = fov.coerceIn(20.0, 120.0).toFloat()
            drawArc(
                color = cone.copy(alpha = 0.35f),
                startAngle = (yaw - 90 - sweep / 2).toFloat(),
                sweepAngle = sweep,
                useCenter = true,
                topLeft = Offset(centre.x - radius, centre.y - radius),
                size = Size(radius * 2, radius * 2),
            )
            drawCircle(Color.White, radius = 7.dp.toPx(), center = centre)
            drawCircle(cone, radius = 5.dp.toPx(), center = centre)
        }
    }
}

/** What stands in for the map in the minimap where the app draws no map (tests). */
@Composable
private fun MinimapStandIn(modifier: Modifier) {
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh))
}

/** Who took the photo and when, its licence, and Report: Panoramax' page of the photo, where a photo is reported. */
@Composable
private fun PhotoCard(
    photo: StreetPhoto,
    onOpenLink: (String) -> Unit,
    modifier: Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MapSurfaces.control,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f, fill = false).padding(start = Space.lg, top = Space.md, bottom = Space.xs)) {
                Text(
                    photo.author ?: "Panoramax",
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val about = listOfNotNull(photo.taken, if (photo.panorama) "360° photo" else null)
                if (about.isNotEmpty()) {
                    Text(
                        about.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val licence = photo.licence?.let { "Panoramax, ${licenceName(it)}" } ?: "Panoramax"
                val licenceUrl = photo.licenceUrl
                if (licenceUrl != null) {
                    // A link of its own, 48 high; its text starts in line with the lines above.
                    Box(
                        Modifier
                            .heightIn(min = TouchTarget)
                            .clickable(role = Role.Button, onClickLabel = "Open the licence") { onOpenLink(licenceUrl) },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(licence, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                } else {
                    Text(
                        licence,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = Space.md),
                    )
                }
            }
            IconButton(onClick = { onOpenLink(photo.viewerUrl) }, modifier = Modifier.padding(end = Space.xs)) {
                Icon(AppIcons.Flag, contentDescription = "Report")
            }
        }
    }
}

/** A failed step over the photo shown: the photo stays, the line says why, with Try again when a server failed. */
@Composable
private fun StepNotice(
    text: String,
    canRetry: Boolean,
    onRetry: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        shadowElevation = Elevation.raised,
    ) {
        Row(Modifier.padding(start = Space.lg), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text,
                style = MaterialTheme.typography.bodyMedium,
                modifier =
                    Modifier
                        .weight(1f, fill = false)
                        .padding(vertical = Space.md)
                        .semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (canRetry) TextButton(onClick = onRetry) { Text("Try again") } else Box(Modifier.size(Space.lg))
        }
    }
}

/** A line on the dark stage, with Try again when [onRetry] is given. */
@Composable
private fun StageText(
    text: String,
    onRetry: (() -> Unit)? = null,
) {
    Column(Modifier.padding(Space.xl), horizontalAlignment = Alignment.CenterHorizontally) {
        // Loading, then what failed: TalkBack says the change.
        Text(
            text,
            color = Color.White,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (onRetry != null) {
            TextButton(onClick = onRetry) { Text("Try again", color = Color.White) }
        }
    }
}

/**
 * Hands a picture's address to the image loader ahead of a step, so the step finds it loaded. The
 * app uses Coil's loader (the one [LocalRemoteImage] draws with); tests provide their own.
 */
val LocalImagePreload =
    staticCompositionLocalOf<@Composable () -> (String) -> Unit> {
        {
            val context = LocalPlatformContext.current
            remember(context) {
                val loader = SingletonImageLoader.get(context)
                val preload: (String) -> Unit = { url -> loader.enqueue(ImageRequest.Builder(context).data(url).build()) }
                preload
            }
        }
    }

/**
 * Street view on the live [walk], opened at its photo by the caller ([StreetWalk.open] or
 * [StreetWalk.openNear]); [minimap] draws the map under the cone.
 */
@Composable
fun StreetViewRoute(
    walk: StreetWalk,
    onOpenLink: (String) -> Unit,
    onBack: () -> Unit,
    minimap: @Composable (point: GeoPoint, modifier: Modifier) -> Unit,
) {
    val state by walk.state.collectAsStateWithLifecycle()
    var yaw by remember { mutableDoubleStateOf(walk.yaw) }
    // The walk sets the first photo's view (facing the place, or where the camera looked).
    LaunchedEffect(state?.photo == null) { yaw = walk.yaw }
    val preload = LocalImagePreload.current()
    // The walk holds the screen's loader only while the screen is there.
    DisposableEffect(walk, preload) {
        walk.attach(preload)
        onDispose { walk.detach() }
    }
    // Leaving street view stops what it asks; a turn of the phone does not.
    val close = {
        walk.close()
        onBack()
    }
    SystemBack(onBack = close)
    StreetViewer(
        state = state,
        yaw = yaw,
        onYaw = {
            yaw = normalised(it)
            walk.yaw = yaw
        },
        onStep = walk::step,
        onRetry = walk::retry,
        onOpenLink = onOpenLink,
        onBack = close,
        minimap = minimap,
    )
}

/** A bearing in 0 to 360 degrees. */
internal fun normalised(degrees: Double): Double = (degrees % 360 + 360) % 360

/** An angle in -180 to 180 degrees. */
internal fun normalisedSigned(degrees: Double): Double = (degrees % 360 + 540) % 360 - 180

private val ARROW_EDGE = 1.5.dp

private val MINIMAP_SIZE = 112.dp
private val CARD_MAX_WIDTH = 360.dp

/** The road starts at this share of the stage's height: a tap below it steps. */
private const val ROAD_FROM = 0.5f

/** A tap on the road steps to an arrow at most this far from its direction. */
private const val ROAD_TAP_DEGREES = 30.0

/** The road's arrows stand at this share of the room above the minimap and the card. */
private const val ROAD_ARROWS_AT = 0.7f

/** Arrows that share a spot stand this far apart. */
private val ARROW_SPACING = 56.dp

/** The arrow behind stands this far under the road's arrows. */
private val BEHIND_BELOW = 56.dp
private const val EDGE_SHARE = 0.08f
private const val IN_VIEW_SHARE = 0.85
private const val BEHIND_DEGREES = 135.0

private const val TURN_STEP_DEGREES = 45.0
private const val MAX_ZOOM = 4f
private const val STEP_SCALE = 1.08f

/** A flat photo without its own field of view: a phone camera's, about 70°. */
private const val FLAT_VIEW_DEGREES = 70.0

/** The cone of a 360° photo on the minimap: about what a phone's stage shows of it. */
private const val PANORAMA_VIEW_DEGREES = 90.0
