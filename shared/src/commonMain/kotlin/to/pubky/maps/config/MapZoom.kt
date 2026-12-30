package to.pubky.maps.config

import kotlin.math.nextDown

/**
 * Whether this map zoom has reached [minZoom], compared against [layerMinZoom]`(minZoom)` so
 * data fetches and layer-status notices switch at the exact 64-bit threshold where MapLibre Native
 * begins drawing `minZoom = layerMinZoom(minZoom)` layers.
 */
internal infix fun Double.reaches(minZoom: Number): Boolean = this >= layerMinZoom(minZoom).toDouble()

/**
 * 32-bit `minZoom` (and paired dot `maxZoom`) to pass to MapLibre layers gated by [Double.reaches].
 *
 * Stepping down by 1 ULP in 32-bit float (`nextDown()`) moves a positive threshold just below any
 * 64-bit camera zoom that rounds to `minZoom.toFloat()` (for instance `14.0f` becomes `13.999999f`,
 * accepting flights settled at `13.999999995021922`). Because [Double.reaches] compares directly
 * with `layerMinZoom(minZoom).toDouble()`, Kotlin checks and MapLibre agree without a half-ULP gap.
 */
internal fun layerMinZoom(minZoom: Number): Float {
    val floatZoom = minZoom.toFloat()
    return if (floatZoom > 0f) floatZoom.nextDown() else floatZoom
}

/**
 * Whether this map zoom has moved strictly past [limitZoom], compared in 32 bits so a flight to
 * zoom 14 resting a rounding error above 14.0 does not trip past-14 notices.
 */
internal infix fun Double.isPast(limitZoom: Number): Boolean = toFloat() > limitZoom.toFloat()

/**
 * Margin added to an integer [minZoom] target when a tap zooms in to show a layer or category
 * marks, so settling slightly below the target still leaves floor-based tile zooms and [reaches]
 * checks inside the zoom band.
 */
internal const val LAYER_ZOOM_TARGET_EPS = 0.1
