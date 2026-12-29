package to.pubky.maps.config

import kotlin.math.nextDown

/**
 * Whether this map zoom has reached [minZoom], compared in 32 bits against [Double.toFloat].
 *
 * A camera flight to zoom 14 can come to rest just below 14.0 in 64-bit IEEE-754 (e.g.
 * `13.999999995021922`), which rounds to `14.0f`. Because MapLibre Native compares layer
 * `minzoom` against the 64-bit camera zoom, every layer gated by `reaches(minZoom)` must also
 * pass `layerMinZoom(minZoom)` as its `minZoom` (and paired dot `maxZoom`) so the map never
 * fetches a zoom tier that MapLibre hides.
 */
internal infix fun Double.reaches(minZoom: Number): Boolean = toFloat() >= minZoom.toFloat()

/**
 * 32-bit `minZoom` (and paired dot `maxZoom`) to pass to MapLibre layers gated by [Double.reaches].
 *
 * Stepping down by 1 ULP in 32-bit float (`nextDown()`) moves a positive threshold just below any
 * 64-bit camera zoom whose `toFloat()` satisfies `zoom.reaches(minZoom)` (for instance `14.0f`
 * becomes `13.999999f`, while `Double.reaches(14)` holds from `13.999999523...`).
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
