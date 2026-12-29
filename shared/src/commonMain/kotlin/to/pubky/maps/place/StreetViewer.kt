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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.formatStepDistanceIn
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.MapButton
import to.pubky.maps.net.AllowedPhotoOriginKey
import to.pubky.maps.net.PublicPhotoRedirectsKey
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.NoteWithAction
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.currentDistanceUnit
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
    yaw: () -> Double,
    onYaw: (Double) -> Unit,
    onStep: (StreetLink) -> Unit,
    onRetry: () -> Unit,
    onOpenLink: (String) -> Unit,
    onBack: () -> Unit,
    minimap: @Composable (point: GeoPoint, modifier: Modifier) -> Unit = { _, modifier -> MinimapStandIn(modifier) },
) {
    val photo = state?.photo
    // A flat photo cannot turn: the view looks where its camera looked.
    val heading = photo?.takeIf { !it.panorama }?.heading
    val currentYaw by rememberUpdatedState(yaw)
    val looking: () -> Double = remember(heading) { { heading ?: currentYaw() } }
    LaunchedEffect(photo?.id) { if (heading != null) onYaw(heading) }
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
            Row(verticalAlignment = Alignment.Top) {
                MapButton(icon = AppIcons.ArrowBack, contentDescription = "Back", onClick = onBack)
                AnimatedVisibility(
                    visible = photo != null && (state.failed || state.gone),
                    enter = fadeIn(Motion.effects()),
                    exit = fadeOut(Motion.effectsFast()),
                    modifier = Modifier.weight(1f, fill = false).padding(start = Space.sm),
                ) {
                    val failed = state?.failed == true
                    StepNotice(if (failed) "Couldn't reach Panoramax" else "That photo is gone", failed, onRetry)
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

/**
 * The photo with its arrows; a step cross-fades the old photo out as it grows, the way a walk
 * forward looks. [yaw] is read where it is used (the photo's place, the arrows' places and turns,
 * the taps), so a drag moves them without composing the stage again; the words TalkBack reads
 * change only when the compass word or a step's side does.
 */
@Composable
private fun Stage(
    photo: StreetPhoto,
    links: List<StreetLink>,
    stepping: String?,
    yaw: () -> Double,
    bottom: Dp,
    onYaw: (Double) -> Unit,
    onStep: (StreetLink) -> Unit,
    onViewDegrees: (Double) -> Unit,
) {
    var zoom by remember(photo.id) { mutableFloatStateOf(1f) }
    val currentYaw by rememberUpdatedState(yaw)
    val currentOnYaw by rememberUpdatedState(onYaw)
    val currentLinks by rememberUpdatedState(links)
    val from = photo.point
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
        val widthPx = constraints.maxWidth.toFloat()
        val heightPx = constraints.maxHeight.toFloat()
        val turnWidth = max(maxWidth, maxHeight * 2) * zoom
        val turnPx = with(LocalDensity.current) { turnWidth.toPx() }
        val view = stageView(photo, zoom, widthPx, heightPx, turnPx)
        // Read by the gestures as they are now: a pinch changes them while a drag goes on.
        val currentTurnPx by rememberUpdatedState(turnPx)
        val currentView by rememberUpdatedState(view)
        SideEffect { onViewDegrees(view.degrees) }
        // Only the compass word follows the drag; the words are made again when it changes.
        val word by remember(photo) { derivedStateOf { compassWord(currentYaw()) } }
        val description = remember(photo, word) { streetViewDescriptionOf(photo, word) }
        val actions =
            remember(photo.panorama) {
                if (!photo.panorama) {
                    emptyList()
                } else {
                    listOf(
                        CustomAccessibilityAction("Turn left") { true.also { currentOnYaw(currentYaw() - TURN_STEP_DEGREES) } },
                        CustomAccessibilityAction("Turn right") { true.also { currentOnYaw(currentYaw() + TURN_STEP_DEGREES) } },
                    )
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
                        if (photo.panorama) currentOnYaw(normalised(currentYaw() - pan.x / currentTurnPx * 360))
                    }
                }.pointerInput(photo.id) {
                    detectTapGestures { tap ->
                        // A tap on the road (the lower half) steps to the arrow in that direction.
                        if (tap.y < size.height * ROAD_FROM || from == null) return@detectTapGestures
                        val shown = currentView
                        val direction = currentYaw() + (tap.x - size.width / 2f) / (size.width * shown.share) * shown.degrees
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
        if (from != null) RoadArrows(from, links, stepping, yaw, view, bottom, onStep)
    }
}

/**
 * What the stage shows of the turn: [degrees] across [share] of the stage's width (all of it for a
 * 360° photo and a zoomed flat one; a flat photo fitted with bars beside it spans less).
 */
internal data class StageView(
    val degrees: Double,
    val share: Double,
)

/**
 * The view of [photo] at [zoom] on a stage [widthPx] by [heightPx]: a 360° photo shows the stage's
 * part of its turn ([turnPx] wide); a flat photo is fitted whole (by its [StreetPhoto.aspect], else
 * a phone camera's 4:3) and its field of view spans the fitted width, less when zoomed past the stage.
 */
internal fun stageView(
    photo: StreetPhoto,
    zoom: Float,
    widthPx: Float,
    heightPx: Float,
    turnPx: Float,
): StageView {
    if (photo.panorama) return StageView(360.0 * widthPx / turnPx, 1.0)
    val aspect = photo.aspect ?: FLAT_ASPECT
    val shownWidth = minOf(widthPx.toDouble(), heightPx * aspect) * zoom
    val photoDegrees = photo.fieldOfView ?: FLAT_VIEW_DEGREES
    return if (shownWidth <= widthPx) {
        StageView(photoDegrees, shownWidth / widthPx)
    } else {
        StageView(photoDegrees * widthPx / shownWidth, 1.0)
    }
}

/**
 * A 360° photo as an unrolled turn ([turnWidth] wide, half as high, at least as wide as the stage),
 * with [yaw] in the middle of the stage, placed as the layout runs (a drag composes nothing). Loaded
 * once and drawn three times side by side, so the turn goes all the way round either way. Left to
 * right in every language: the turn is the photo's, not the text's. No thumbnail stands in:
 * Panoramax' thumbnail of a 360° photo is a crop of its front.
 */
@Composable
private fun Panorama(
    photo: StreetPhoto,
    yaw: () -> Double,
    turnWidth: Dp,
    turnPx: Float,
    stageWidthPx: Float,
    stageHeightPx: Float,
) {
    var failed by remember(photo.id) { mutableStateOf(false) }
    if (failed) return Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { StageText("The photo could not be loaded.") }
    val top = (stageHeightPx - turnPx / 2) / 2
    CompositionLocalProvider(
        LocalLayoutDirection provides LayoutDirection.Ltr,
        LocalPublicPhotoRedirects provides true,
        LocalAllowedPhotoOrigin provides photo.sourceOrigin,
    ) {
        Box(Modifier.fillMaxSize()) {
            LocalRemoteImage.current(
                photo.photoUrl,
                null,
                Modifier
                    .offset {
                        // Where yaw is across the photo, as a share of its width: its middle looks where the camera looked.
                        val share = 0.5 + normalisedSigned(yaw() - (photo.heading ?: 0.0)) / 360
                        IntOffset((stageWidthPx / 2 - share * turnPx).roundToInt(), top.roundToInt())
                    }.requiredSize(turnWidth, turnWidth / 2)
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
    CompositionLocalProvider(
        LocalPublicPhotoRedirects provides true,
        LocalAllowedPhotoOrigin provides photo.sourceOrigin,
    ) {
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
}

/**
 * An arrow for each step on the road, where its direction is across the view; a step outside the
 * view sits at the stage's edge on its side, or under the others when it lies behind. The arrows
 * stand in the stage above [bottom] (the minimap and the card), on its lower part, the road's, and
 * under Back. Each arrow points the way its photo lies and names it for TalkBack. Their places and
 * turns follow [yaw] as the layout and drawing run; an arrow composes again only when its words
 * change.
 */
@Composable
private fun RoadArrows(
    from: GeoPoint,
    links: List<StreetLink>,
    stepping: String?,
    yaw: () -> Double,
    view: StageView,
    bottom: Dp,
    onStep: (StreetLink) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(bottom = bottom + Space.sm)) {
        // The road's arrows at seven tenths of the room, the one behind a row under them, both in the room.
        val behindY = maxHeight - TouchTarget
        val roadY = minOf(maxHeight * ROAD_ARROWS_AT, behindY - BEHIND_BELOW)
        // How many arrows stack at an edge from the road's row up to under Back; more go beside them.
        val edgeRows = edgeRowsIn(roadY - ARROWS_TOP)
        val currentLinks by rememberUpdatedState(links)
        // By the step's id, never by its place in the list: a step or new turns change the list before
        // an arrow of the old list has gone, and its layout may still run once.
        // Worked out once per view direction (a drag frame), read by every arrow's place and turn.
        val placement by remember(from, view, edgeRows) {
            derivedStateOf {
                val shown = currentLinks
                val arrows =
                    spreadArrows(
                        shown.map { normalisedSigned(bearingOf(from, it.point) - yaw()) },
                        view.degrees,
                        view.share,
                        edgeRows,
                    )
                shown.indices.associate { shown[it].id to arrows[it] }
            }
        }
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val roadPx = with(density) { roadY.toPx() }
        val behindPx = with(density) { minOf(roadY + BEHIND_BELOW, behindY).toPx() }
        val arrowPx = with(density) { TouchTarget.toPx() }
        val spacingPx = with(density) { ARROW_SPACING.toPx() }
        val unit = currentDistanceUnit
        for (link in links) {
            key(link.id) {
                // Only the side word follows the drag; the words are made again when it changes.
                val side by remember(link, from) { derivedStateOf { stepSide(normalisedSigned(bearingOf(from, link.point) - yaw())) } }
                val label = remember(link, from, side, unit) { stepLabelOf(link, distanceM(from, link.point), side, unit) }
                Surface(
                    onClick = { onStep(link) },
                    modifier =
                        Modifier
                            .offset {
                                val arrow = placement[link.id] ?: return@offset IntOffset.Zero
                                val x = widthPx * arrow.place.x - arrowPx / 2 + spacingPx * arrow.dx
                                val y = (if (arrow.place.behind) behindPx else roadPx) - spacingPx * arrow.dy
                                IntOffset(x.roundToInt(), y.coerceAtLeast(0f).roundToInt())
                            }.size(TouchTarget)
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
                        Icon(
                            AppIcons.Navigation,
                            contentDescription = null,
                            modifier = Modifier.graphicsLayer { rotationZ = placement[link.id]?.delta?.toFloat() ?: 0f },
                        )
                    }
                }
            }
        }
    }
}

/** How many arrows fit one over the other in a room [height] high, 56 apart: at least one. */
internal fun edgeRowsIn(height: Dp): Int = (1 + (height / ARROW_SPACING).toInt()).coerceAtLeast(1)

/** Where an arrow for a step stands: [x] as a share of the stage's width; [behind] in the row under the road's arrows. */
internal data class ArrowPlace(
    val x: Float,
    val behind: Boolean = false,
)

/**
 * In view (within the [degrees] the stage shows, less a margin): across the road at its direction
 * ([delta] degrees from the view's middle), the view spanning [share] of the stage's width. Out of
 * view: at the side it lies on, at the edge; behind (more than 135° off): in the middle, a row under
 * the others.
 */
internal fun arrowPlace(
    delta: Double,
    degrees: Double,
    share: Double = 1.0,
): ArrowPlace {
    val half = degrees / 2
    return when {
        abs(delta) <= half * IN_VIEW_SHARE -> ArrowPlace((0.5 + delta / degrees * share).toFloat())
        abs(delta) >= BEHIND_DEGREES -> ArrowPlace(0.5f, behind = true)
        delta < 0 -> ArrowPlace(EDGE_SHARE)
        else -> ArrowPlace(1 - EDGE_SHARE)
    }
}

/**
 * An arrow's direction ([delta]), its [place], and how far it stands from that place to share it:
 * [dx] arrows to the end (towards the middle at an edge), [dy] arrows up.
 */
internal data class PlacedArrow(
    val delta: Double,
    val place: ArrowPlace,
    val dx: Float = 0f,
    val dy: Float = 0f,
)

/**
 * The places of the arrows for steps [deltas] degrees from the view's middle, as [arrowPlace] says.
 * Arrows on one spot spread over it in the order of their direction: behind, side by side around the
 * middle; at an edge, the nearest to the view lowest and the others above it, [edgeRows] at most,
 * then a column further in.
 */
internal fun spreadArrows(
    deltas: List<Double>,
    degrees: Double,
    share: Double = 1.0,
    edgeRows: Int = Int.MAX_VALUE,
): List<PlacedArrow> {
    val places = deltas.map { arrowPlace(it, degrees, share) }
    val placed = deltas.indices.map { PlacedArrow(deltas[it], places[it]) }.toMutableList()
    for ((place, members) in deltas.indices.groupBy { places[it] }) {
        val edge = place.x == EDGE_SHARE || place.x == 1 - EDGE_SHARE
        if (members.size < 2 || (!place.behind && !edge)) continue
        if (place.behind) {
            members.sortedBy { normalised(deltas[it]) }.forEachIndexed { rank, i ->
                placed[i] = placed[i].copy(dx = rank - (members.size - 1) / 2f)
            }
        } else {
            val inward = if (place.x == EDGE_SHARE) 1f else -1f
            members.sortedBy { abs(deltas[it]) }.forEachIndexed { rank, i ->
                val column = rank / edgeRows
                placed[i] = placed[i].copy(dx = if (column == 0) 0f else inward * column, dy = (rank % edgeRows).toFloat())
            }
        }
    }
    return placed
}

/** "Next photo, 8 m ahead": what TalkBack says of a step's arrow. */
internal fun stepLabel(
    link: StreetLink,
    metres: Double,
    delta: Double,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String = stepLabelOf(link, metres, stepSide(delta), unit)

/** Which way a step [delta] degrees from the view's middle lies: "ahead", "behind", "to the left" or "to the right". */
internal fun stepSide(delta: Double): String =
    when {
        abs(delta) <= 30 -> "ahead"
        abs(delta) >= 150 -> "behind"
        delta < 0 -> "to the left"
        else -> "to the right"
    }

internal fun stepLabelOf(
    link: StreetLink,
    metres: Double,
    side: String,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String {
    val what =
        when (link.kind) {
            StreetLinkKind.Next -> "Next photo"
            StreetLinkKind.Previous -> "Previous photo"
            StreetLinkKind.Other -> "Other street"
        }
    return "$what, ${formatStepDistanceIn(metres, unit)} $side"
}

/** "Street view, photo by Koreller, Jul 2025, looking north-east": the stage for TalkBack, said again after each step. */
internal fun streetViewDescription(
    photo: StreetPhoto,
    yaw: Double,
): String = streetViewDescriptionOf(photo, compassWord(yaw))

internal fun streetViewDescriptionOf(
    photo: StreetPhoto,
    compass: String,
): String {
    val by = listOfNotNull(photo.author?.let { "photo by $it" }, photo.taken).joinToString(", ")
    return listOf("Street view", by.ifEmpty { null }, "looking $compass").filterNotNull().joinToString(", ")
}

/** One of eight compass words for a bearing in degrees. */
internal fun compassWord(bearing: Double): String = CompassWords[((normalised(bearing) + 22.5) / 45).toInt() % 8]

private val CompassWords = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")

/**
 * The minimap: [content] (the map) with the photo's point in the middle and the view cone, the map
 * north up. Its words are the stage's ("looking north-east"), so TalkBack skips it.
 */
@Composable
private fun Minimap(
    point: GeoPoint,
    yaw: () -> Double,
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
                startAngle = (yaw() - 90 - sweep / 2).toFloat(),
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
                val licence = licenceLabel(photo.licence)?.let { "Panoramax, $it" } ?: "Panoramax"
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

/**
 * A failed step over the photo shown: the photo stays, the line says why, with Try again beside it
 * when both fit on one line, else under it at the end ([NoteWithAction]).
 */
@Composable
private fun StepNotice(
    text: String,
    canRetry: Boolean,
    onRetry: () -> Unit,
) {
    Surface(
        shape = MaterialTheme.shapes.extraLarge,
        color = MapSurfaces.notice,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        NoteWithAction(
            note = {
                Text(
                    text,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier =
                        Modifier
                            .padding(top = Space.md, bottom = Space.md, end = if (canRetry) Space.sm else 0.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                )
            },
            action = if (canRetry) ({ TextButton(onClick = onRetry) { Text("Try again") } }) else null,
            modifier =
                Modifier
                    .heightIn(min = TouchTarget)
                    .padding(start = Space.lg, end = if (canRetry) Space.xs else Space.lg),
            hug = true,
        )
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
            val allowedOrigin = LocalAllowedPhotoOrigin.current
            remember(context, allowedOrigin) {
                val loader = SingletonImageLoader.get(context)
                val preload: (String) -> Unit = { url ->
                    loader.enqueue(
                        ImageRequest
                            .Builder(context)
                            .data(url)
                            .apply {
                                extras.set(PublicPhotoRedirectsKey, true)
                                if (allowedOrigin != null) {
                                    extras.set(AllowedPhotoOriginKey, allowedOrigin)
                                }
                            }.build(),
                    )
                }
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
    CompositionLocalProvider(LocalAllowedPhotoOrigin provides state?.photo?.sourceOrigin) {
        val preload = LocalImagePreload.current()
        // The walk holds the screen's loader only while the screen is there.
        DisposableEffect(walk, preload) {
            walk.attach(preload)
            onDispose { walk.detach() }
        }
    }
    // Leaving street view stops what it asks; a turn of the phone does not.
    val close = {
        walk.close()
        onBack()
    }
    SystemBack(onBack = close)
    StreetViewer(
        state = state,
        yaw = { yaw },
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

/** A flat photo without its sensor's size: a phone camera's 4:3. */
private const val FLAT_ASPECT = 4.0 / 3.0

/** The arrows stay under Back (16 from the top, 48 high) and a little room. */
private val ARROWS_TOP = 72.dp
