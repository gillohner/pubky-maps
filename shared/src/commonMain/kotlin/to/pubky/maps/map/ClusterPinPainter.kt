package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.expressions.ast.Expression
import org.maplibre.compose.expressions.dsl.asNumber
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.convertToString
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.plus
import org.maplibre.compose.expressions.dsl.step
import org.maplibre.compose.expressions.value.StringValue
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.MissingImageResolver
import org.maplibre.compose.map.ResolvedStyleImage
import org.maplibre.compose.sources.GeoJsonSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.ui.BITCOIN_SIGN
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.PLACE_GLYPH
import kotlin.math.roundToInt

/** Highest count shown verbatim on a cluster badge before switching to `"99+"`. */
internal const val CLUSTER_COUNT_CAP = 99

/** Maximum font scale applied to cluster badge bitmaps so text stays compact over the map. */
internal const val CLUSTER_MAX_FONT_SCALE = 1.3f

/** Maximum number of resolved cluster badge bitmaps kept in the per-map LRU cache. */
internal const val CLUSTER_IMAGE_CACHE_LIMIT = 64

internal const val CLUSTER_MIN_DENSITY_KEY = 50
internal const val CLUSTER_MAX_DENSITY_KEY = 1000

private const val CLUSTER_GRID_SIZE = 960f
private const val CLUSTER_BASE_TEXT_DP = 12f
private const val CLUSTER_BASE_HEIGHT_DP = 24f
private const val CLUSTER_BASE_MIN_WIDTH_DP = 38f
private const val CLUSTER_BASE_PAD_DP = 6.5f
private const val CLUSTER_BASE_ICON_DP = 13.5f
private const val CLUSTER_BASE_GAP_DP = 3f
private const val CLUSTER_BORDER_DP = 1.5f
private const val CLUSTER_EXPANSION_STEP = 0.25
private const val CLUSTER_MIN_TAP_STEP = 0.5
private const val CLUSTER_FALLBACK_STEP = 2.0
private const val CLUSTER_MAX_ZOOM = 20.0

/** The clustered layer a group badge represents, carrying its icon path and >= 4.5:1 colour pair. */
enum class ClusterLayerKind(
    val prefix: String,
    val glyphPath: String,
    val fillColor: Color,
    val foregroundColor: Color,
    val borderColor: Color = Color.White,
) {
    PubkyPlaces(
        prefix = "pubky-cluster",
        glyphPath = PLACE_GLYPH,
        fillColor = MapColors.PubkyPlaceCluster,
        foregroundColor = Color.White,
    ),
    Bitcoin(
        prefix = "bitcoin-cluster",
        glyphPath = BITCOIN_SIGN,
        fillColor = MapColors.Bitcoin,
        foregroundColor = MapColors.TransitBadgeDarkText,
    ),
    ;

    private val glyphNodes by lazy { PathParser().parsePathString(glyphPath).toNodes() }

    /** Returns a fresh [Path] copy for a drawing so background threads never share mutable path state. */
    fun createGlyphPath(): Path = glyphNodes.toPath()
}

/** Parsed dynamic cluster image request from [parseClusterImageId]. */
internal data class ClusterImageRequest(
    val kind: ClusterLayerKind,
    val fontScaleKey: Int,
    val densityKey: Int,
    val layoutDirection: LayoutDirection,
    val countLabel: String,
)

/** A tapped cluster feature together with the [GeoJsonSource] that produced it. */
data class ClusterTap(
    val source: GeoJsonSource,
    val feature: Feature<*, JsonObject?>,
    val position: Position,
)

/** Caps [fontScale] to `[1f, CLUSTER_MAX_FONT_SCALE]`. */
fun cappedClusterFontScale(fontScale: Float): Float = if (fontScale.isFinite()) fontScale.coerceIn(1f, CLUSTER_MAX_FONT_SCALE) else 1f

/** Integer bucket (`100`..`130`) identifying the capped font scale inside image IDs. */
internal fun clusterFontScaleKey(fontScale: Float): Int = (cappedClusterFontScale(fontScale) * 100f).roundToInt()

/** Integer bucket (`50`..`1000`) identifying the display density inside image IDs. */
internal fun clusterDensityKey(density: Float): Int =
    if (density.isFinite()) (density * 100f).roundToInt().coerceIn(CLUSTER_MIN_DENSITY_KEY, CLUSTER_MAX_DENSITY_KEY) else 100

/** Style image ID prefix shared between [clusterLabelExpression] and [parseClusterImageId]. */
internal fun clusterImageIdPrefix(
    prefix: String,
    fontScaleKey: Int,
    densityKey: Int,
    layoutDirection: LayoutDirection = LayoutDirection.Ltr,
): String = "$prefix@$fontScaleKey-$densityKey-${if (layoutDirection == LayoutDirection.Rtl) "rtl" else "ltr"}:"

/**
 * Parses `"<prefix>@<fontScaleKey>-<densityKey>-<ltr|rtl>:<countLabel>"` back into a
 * [ClusterImageRequest], or `null` when unknown or malformed.
 */
internal fun parseClusterImageId(id: String): ClusterImageRequest? {
    val at = id.indexOf('@')
    val colon = id.indexOf(':', startIndex = at + 1)
    if (at <= 0 || colon <= at + 1 || colon >= id.length - 1) return null
    val prefix = id.substring(0, at)
    val kind = ClusterLayerKind.entries.firstOrNull { it.prefix == prefix } ?: return null
    val meta = id.substring(at + 1, colon)
    val firstDash = meta.indexOf('-')
    val secondDash = meta.indexOf('-', startIndex = firstDash + 1)
    if (firstDash <= 0 || secondDash <= firstDash + 1 || secondDash >= meta.length - 1) return null
    val scalePart = meta.substring(0, firstDash)
    val densityPart = meta.substring(firstDash + 1, secondDash)
    val dirPart = meta.substring(secondDash + 1)
    if (!isCanonicalPositiveInt(scalePart) || !isCanonicalPositiveInt(densityPart)) return null
    val scaleKey = scalePart.toIntOrNull() ?: return null
    if (scaleKey !in 100..130) return null
    val densityKey = densityPart.toIntOrNull() ?: return null
    if (densityKey !in CLUSTER_MIN_DENSITY_KEY..CLUSTER_MAX_DENSITY_KEY) return null
    val layoutDirection =
        when (dirPart) {
            "ltr" -> LayoutDirection.Ltr
            "rtl" -> LayoutDirection.Rtl
            else -> return null
        }
    val label = id.substring(colon + 1)
    if (!isValidClusterCountLabel(label)) return null
    return ClusterImageRequest(
        kind = kind,
        fontScaleKey = scaleKey,
        densityKey = densityKey,
        layoutDirection = layoutDirection,
        countLabel = label,
    )
}

private fun isCanonicalPositiveInt(text: String): Boolean = text.isNotEmpty() && text[0] in '1'..'9' && text.all { it in '0'..'9' }

private fun isValidClusterCountLabel(label: String): Boolean =
    when (label.length) {
        1 -> label[0] in '2'..'9'
        2 -> label[0] in '1'..'9' && label[1] in '0'..'9'
        else -> label == "$CLUSTER_COUNT_CAP+"
    }

/** MapLibre expression mapping `point_count` to `"<prefix>@<fontScaleKey>-<densityKey>-<ltr|rtl>:<count|99+>"`. */
internal fun clusterLabelExpression(
    prefix: String,
    fontScaleKey: Int,
    densityKey: Int,
    layoutDirection: LayoutDirection = LayoutDirection.Ltr,
): Expression<StringValue> {
    val count = feature["point_count"].asNumber()
    val countLabel = step(count, count.convertToString(), CLUSTER_COUNT_CAP + 1 to const("$CLUSTER_COUNT_CAP+"))
    return const(clusterImageIdPrefix(prefix, fontScaleKey, densityKey, layoutDirection)) + countLabel
}

/** Target zoom for opening a tapped cluster, using [expansionZoom] when MapLibre reports it. */
internal fun clusterExpansionTargetZoom(
    currentZoom: Double,
    expansionZoom: Double?,
    maxZoom: Double = CLUSTER_MAX_ZOOM,
): Double {
    val ceiling = maxOf(maxZoom, currentZoom)
    return if (expansionZoom != null && expansionZoom.isFinite()) {
        maxOf(expansionZoom + CLUSTER_EXPANSION_STEP, currentZoom + CLUSTER_MIN_TAP_STEP).coerceAtMost(ceiling)
    } else {
        (currentZoom + CLUSTER_FALLBACK_STEP).coerceAtMost(ceiling)
    }
}

/** Bounded LRU cache of resolved cluster values keyed by style image ID. */
internal class ClusterImageCache<V : Any>(
    private val limit: Int = CLUSTER_IMAGE_CACHE_LIMIT,
) {
    private val entries = mutableMapOf<String, V>()
    private val mutex = Mutex()

    suspend fun getOrPut(
        id: String,
        create: suspend () -> V,
    ): V {
        mutex.withLock {
            entries.remove(id)?.let { hit ->
                entries[id] = hit
                return hit
            }
        }
        val created = create()
        return mutex.withLock {
            entries.remove(id)?.let { winner ->
                entries[id] = winner
                return@withLock winner
            }
            entries[id] = created
            while (entries.size > limit) {
                val eldest = entries.keys.firstOrNull() ?: break
                entries.remove(eldest)
            }
            created
        }
    }

    internal suspend fun size(): Int = mutex.withLock { entries.size }
}

/** Computes the pill size in dp for [textWidth] at [scale]. */
fun clusterPillSize(
    textWidth: Dp,
    scale: Float,
): DpSize {
    val contentWidth = (CLUSTER_BASE_PAD_DP * 2f + CLUSTER_BASE_ICON_DP + CLUSTER_BASE_GAP_DP) * scale + textWidth.value
    return DpSize(maxOf(CLUSTER_BASE_MIN_WIDTH_DP * scale, contentWidth).dp, (CLUSTER_BASE_HEIGHT_DP * scale).dp)
}

/** Pill badge painter showing a layer's icon and cluster count with a crisp outer rim. */
class ClusterPinPainter(
    private val textLayout: TextLayoutResult,
    private val glyph: Path,
    private val fillColor: Color,
    private val foregroundColor: Color,
    private val borderColor: Color,
    private val scale: Float,
    private val layoutDirection: LayoutDirection,
) : Painter() {
    override val intrinsicSize: Size get() = Size.Unspecified

    override fun DrawScope.onDraw() {
        val borderPx = CLUSTER_BORDER_DP.dp.toPx()
        val inset = borderPx / 2f
        val rectSize = Size((size.width - borderPx).coerceAtLeast(0f), (size.height - borderPx).coerceAtLeast(0f))
        val corner = rectSize.height / 2f
        drawRoundRect(
            color = fillColor,
            topLeft = Offset(inset, inset),
            size = rectSize,
            cornerRadius = CornerRadius(corner, corner),
        )
        drawRoundRect(
            color = borderColor,
            topLeft = Offset(inset, inset),
            size = rectSize,
            cornerRadius = CornerRadius(corner, corner),
            style = Stroke(width = borderPx),
        )
        val iconPx = (CLUSTER_BASE_ICON_DP * scale).dp.toPx()
        val gapPx = (CLUSTER_BASE_GAP_DP * scale).dp.toPx()
        val contentWidth = iconPx + gapPx + textLayout.size.width
        val contentStart = (size.width - contentWidth) / 2f
        val iconLeft = if (layoutDirection == LayoutDirection.Rtl) contentStart + textLayout.size.width + gapPx else contentStart
        val textLeft = if (layoutDirection == LayoutDirection.Rtl) contentStart else contentStart + iconPx + gapPx
        val iconTop = (size.height - iconPx) / 2f
        val glyphScale = iconPx / CLUSTER_GRID_SIZE
        withTransform({
            translate(left = iconLeft, top = iconTop + iconPx)
            scale(scaleX = glyphScale, scaleY = glyphScale, pivot = Offset.Zero)
        }) {
            drawPath(path = glyph, color = foregroundColor)
        }
        drawText(
            textLayoutResult = textLayout,
            topLeft = Offset(textLeft, (size.height - textLayout.size.height) / 2f),
        )
    }
}

/** Registers [MissingImageResolver] on [mapState] so clustered layers resolve their icon+count bitmaps lazily. */
@Composable
internal fun ClusterImageResolverEffect(mapState: MapState) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val textMeasurer = rememberClusterTextMeasurer()
    val cache = remember(density, layoutDirection) { ClusterImageCache<ResolvedStyleImage>() }
    val resolver =
        remember(density, layoutDirection, textMeasurer, cache) {
            MissingImageResolver { request ->
                val parsed = parseClusterImageId(request.id) ?: return@MissingImageResolver null
                cache.getOrPut(request.id) {
                    renderClusterImage(parsed, density, textMeasurer)
                }
            }
        }
    BindClusterResolver(
        ownerKey = mapState,
        resolver = resolver,
        getCurrent = { mapState.missingImageResolver },
        setCurrent = { mapState.missingImageResolver = it },
    )
}

@Composable
fun <T : Any> BindClusterResolver(
    ownerKey: Any,
    resolver: T,
    getCurrent: () -> T?,
    setCurrent: (T?) -> Unit,
) {
    DisposableEffect(ownerKey, resolver) {
        setCurrent(resolver)
        onDispose {
            if (getCurrent() === resolver) {
                setCurrent(null)
            }
        }
    }
}

/** Measures the cluster count on [measureDispatcher] and paints the pill bitmap on [paintDispatcher]. */
suspend fun renderClusterBitmap(
    kind: ClusterLayerKind,
    fontScaleKey: Int,
    densityKey: Int = 100,
    density: Density,
    layoutDirection: LayoutDirection,
    textMeasurer: TextMeasurer,
    countLabel: String,
    measureDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    paintDispatcher: CoroutineDispatcher = Dispatchers.Default,
): ImageBitmap =
    measureAndPaintCluster(
        kind = kind,
        fontScaleKey = fontScaleKey,
        densityKey = densityKey,
        density = density,
        layoutDirection = layoutDirection,
        textMeasurer = textMeasurer,
        countLabel = countLabel,
        measureDispatcher = measureDispatcher,
        paintDispatcher = paintDispatcher,
    ) { it }

private suspend fun renderClusterImage(
    request: ClusterImageRequest,
    density: Density,
    textMeasurer: TextMeasurer,
    measureDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    paintDispatcher: CoroutineDispatcher = Dispatchers.Default,
): ResolvedStyleImage =
    measureAndPaintCluster(
        kind = request.kind,
        fontScaleKey = request.fontScaleKey,
        densityKey = request.densityKey,
        density = density,
        layoutDirection = request.layoutDirection,
        textMeasurer = textMeasurer,
        countLabel = request.countLabel,
        measureDispatcher = measureDispatcher,
        paintDispatcher = paintDispatcher,
    ) { ResolvedStyleImage.fromBitmap(it) }

private suspend fun <T> measureAndPaintCluster(
    kind: ClusterLayerKind,
    fontScaleKey: Int,
    densityKey: Int,
    density: Density,
    layoutDirection: LayoutDirection,
    textMeasurer: TextMeasurer,
    countLabel: String,
    measureDispatcher: CoroutineDispatcher,
    paintDispatcher: CoroutineDispatcher,
    transform: (ImageBitmap) -> T,
): T {
    val scale = fontScaleKey / 100f
    val renderDensity =
        if (densityKey == clusterDensityKey(density.density)) {
            density
        } else {
            Density(density = densityKey / 100f, fontScale = scale)
        }
    val style =
        with(renderDensity) {
            TextStyle(
                color = kind.foregroundColor,
                fontSize = (CLUSTER_BASE_TEXT_DP * scale).dp.toSp(),
                fontWeight = FontWeight.Bold,
                textDirection = TextDirection.Ltr,
            )
        }
    val measured =
        withContext(measureDispatcher) {
            measureClusterCount(
                textMeasurer = textMeasurer,
                countLabel = countLabel,
                style = style,
                density = renderDensity,
                layoutDirection = layoutDirection,
            )
        }
    return withContext(paintDispatcher) {
        val textWidth = with(renderDensity) { measured.size.width.toDp() }
        val sizeDp = clusterPillSize(textWidth, scale)
        val widthPx = with(renderDensity) { sizeDp.width.toPx() }.roundToInt().coerceAtLeast(1)
        val heightPx = with(renderDensity) { sizeDp.height.toPx() }.roundToInt().coerceAtLeast(1)
        val bitmap = ImageBitmap(widthPx, heightPx)
        val canvas = Canvas(bitmap)
        val painter =
            ClusterPinPainter(
                textLayout = measured,
                glyph = kind.createGlyphPath(),
                fillColor = kind.fillColor,
                foregroundColor = kind.foregroundColor,
                borderColor = kind.borderColor,
                scale = scale,
                layoutDirection = layoutDirection,
            )
        CanvasDrawScope().draw(
            density = renderDensity,
            layoutDirection = layoutDirection,
            canvas = canvas,
            size = Size(widthPx.toFloat(), heightPx.toFloat()),
        ) {
            with(painter) { draw(size) }
        }
        transform(bitmap)
    }
}

/** Creates a cluster [TextMeasurer] whose layout cache is disabled so each badge owns its paragraph. */
@Composable
fun rememberClusterTextMeasurer(): TextMeasurer = rememberTextMeasurer(cacheSize = 0)

/** Measures a cluster count label without sharing cached paragraphs across badge colours. */
fun measureClusterCount(
    textMeasurer: TextMeasurer,
    countLabel: String,
    style: TextStyle,
    density: Density,
    layoutDirection: LayoutDirection,
): TextLayoutResult =
    textMeasurer.measure(
        countLabel,
        style,
        skipCache = true,
        density = density,
        layoutDirection = layoutDirection,
    )

/** Animates the camera to expand [tap] so the grouped places open up. */
@Composable
internal fun ClusterZoomEffect(
    mapState: MapState,
    tap: ClusterTap?,
    onHandled: () -> Unit,
    moves: CameraMoves,
) {
    LaunchedEffect(tap) {
        val current = tap ?: return@LaunchedEffect
        try {
            val props = current.feature.properties
            val expansionZoom =
                if (props != null) {
                    try {
                        mapState.style.sources
                            .get(current.source)
                            ?.getClusterExpansionZoom(
                                Feature(geometry = current.feature.geometry, properties = props, id = current.feature.id),
                            )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    null
                }
            val targetZoom = clusterExpansionTargetZoom(mapState.cameraPosition.zoom, expansionZoom)
            moves.step(CameraUpdate(center = current.position, zoom = targetZoom))
        } finally {
            if (isActive) onHandled()
        }
    }
}

/**
 * Draws the cluster badges of [source] for [kind] as bitmap [SymbolLayer]s showing the layer icon
 * and place count (`2..99`, `99+`). Tapping a cluster passes a [ClusterTap] to [onCluster], or passes
 * the click through when [onCluster] is `null`.
 */
@Composable
internal fun ClusterGroupLayer(
    id: String,
    source: GeoJsonSource,
    kind: ClusterLayerKind,
    onCluster: ((ClusterTap) -> Unit)?,
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val fontScaleKey = clusterFontScaleKey(density.fontScale)
    val densityKey = clusterDensityKey(density.density)
    SymbolLayer(
        id = id,
        source = source,
        filter = feature.has("point_count"),
        iconImage = image(clusterLabelExpression(kind.prefix, fontScaleKey, densityKey, layoutDirection)),
        iconAllowOverlap = const(true),
        iconIgnorePlacement = const(true),
        sortKey = feature["point_count"].asNumber(),
        hitPadding = 8.dp,
        onClick = { clicked ->
            val handler = onCluster ?: return@SymbolLayer ClickResult.Pass
            val hit = clicked.firstOrNull()
            val point = hit?.geometry as? Point
            if (hit != null && point != null) {
                handler(ClusterTap(source = source, feature = hit, position = point.coordinates))
                ClickResult.Consume
            } else {
                ClickResult.Pass
            }
        },
    )
}
