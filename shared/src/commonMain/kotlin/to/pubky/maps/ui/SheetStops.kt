package to.pubky.maps.ui

import kotlin.math.abs

/** Where a sheet over the map rests: closed, its lowest height, half the screen, or as high as it goes. */
enum class SheetStop {
    /** Off the screen: the sheet is closed, or opening from there. */
    Hidden,

    /** The least the sheet shows: a place's name, its line and its two actions. */
    Lowest,

    /** Half the screen. */
    Half,

    /** As high as the sheet goes: under the search bar, or the end of a shorter page. */
    Full,
}

/**
 * The heights of a sheet in px, and the rules for drags, flings, taps and TalkBack's actions. Plain
 * logic, so it is tested without Compose. Build it with [sheetStops], which leaves out the stops a
 * sheet does not have.
 *
 * [heights] holds the stops the sheet has, lowest first, each at least the minimum step above the
 * one under it. [closable]: a drag down from the lowest stop closes the sheet ([SheetStop.Hidden],
 * at 0).
 */
class SheetStops internal constructor(
    val heights: Map<SheetStop, Float>,
    val closable: Boolean,
) {
    /** The stops the sheet has, lowest first, without [SheetStop.Hidden]. */
    val stops: List<SheetStop> = heights.keys.sortedBy { heights.getValue(it) }

    /** The stop a wish for [stop] lands on: the stop itself, else the next one up that the sheet has, else its top. */
    fun resolve(stop: SheetStop): SheetStop {
        if (stop == SheetStop.Hidden) return SheetStop.Hidden
        if (stop in heights) return stop
        return SheetStop.entries.firstOrNull { it.ordinal > stop.ordinal && it in heights } ?: stops.last()
    }

    /** The height of [stop] ([resolve]d); 0 for [SheetStop.Hidden]. */
    fun height(stop: SheetStop): Float = if (stop == SheetStop.Hidden) 0f else heights.getValue(resolve(stop))

    /** The heights a release can end at: the stops, and 0 when the sheet closes by a drag. */
    private val targets: List<Pair<SheetStop, Float>> =
        buildList {
            if (closable) add(SheetStop.Hidden to 0f)
            stops.forEach { add(it to heights.getValue(it)) }
        }

    /**
     * Where a sheet let go at [height] with [velocity] (px/s, positive = upwards) settles: a fling (at
     * least [flingVelocity] px/s, from [SheetFlingVelocity]) goes to the next stop in its direction,
     * never past it; a slower release to the nearest stop. Down from the lowest stop of a [closable]
     * sheet is [SheetStop.Hidden].
     */
    fun settle(
        height: Float,
        velocity: Float,
        flingVelocity: Float,
    ): SheetStop {
        if (abs(velocity) >= flingVelocity) {
            val next =
                if (velocity > 0) {
                    targets.firstOrNull { it.second > height + 1f }
                } else {
                    targets.lastOrNull { it.second < height - 1f }
                }
            return (next ?: if (velocity > 0) targets.last() else targets.first()).first
        }
        return targets.minBy { abs(it.second - height) }.first
    }

    /** A tap on the handle: lowest → half → full → half, over the stops the sheet has. */
    fun afterTap(stop: SheetStop): SheetStop {
        val at = resolve(stop).takeUnless { stop == SheetStop.Hidden } ?: return stops.first()
        val index = stops.indexOf(at)
        return when {
            stops.size == 1 -> at
            index == stops.lastIndex -> stops[index - 1]
            else -> stops[index + 1]
        }
    }

    /** TalkBack's Expand from [stop]: the next stop up; null at the top. */
    fun expanded(stop: SheetStop): SheetStop? = stops.getOrNull(stops.indexOf(resolve(stop)) + 1)

    /** TalkBack's Collapse from [stop]: the next stop down; null at the lowest. */
    fun collapsed(stop: SheetStop): SheetStop? = stops.getOrNull(stops.indexOf(resolve(stop)) - 1)
}

/**
 * The stops of a sheet [lowest], [half] and [full] px high (null for a stop it does not have). A stop
 * is never higher than [full] (a short page ends there), and one less than [minStep] under the next
 * is left out: it would look like that one, and a tap or TalkBack's Expand from it would seem to do
 * nothing. Full is kept over half, half over the lowest.
 */
fun sheetStops(
    lowest: Float,
    half: Float?,
    full: Float?,
    closable: Boolean,
    minStep: Float,
): SheetStops {
    val top = full?.coerceAtLeast(lowest)
    val middle = half?.let { if (top != null) it.coerceAtMost(top) else it }?.coerceAtLeast(lowest)
    val heights = linkedMapOf<SheetStop, Float>()
    val wanted = listOfNotNull(SheetStop.Lowest to lowest, middle?.let { SheetStop.Half to it }, top?.let { SheetStop.Full to it })
    wanted.forEachIndexed { index, (stop, height) ->
        val next = wanted.getOrNull(index + 1)?.second
        if (next == null || next - height >= minStep) heights[stop] = height
    }
    return SheetStops(heights, closable)
}

/** What TalkBack says of a sheet resting at [stop] of [stops]: "Collapsed" at its lowest, "Open" at its top, "Half open" between; null for a sheet of one height. */
fun sheetStateText(
    stops: SheetStops,
    stop: SheetStop,
): String? {
    if (stops.stops.size < 2) return null
    return when (stops.resolve(stop)) {
        stops.stops.first() -> "Collapsed"
        stops.stops.last() -> "Open"
        else -> "Half open"
    }
}
