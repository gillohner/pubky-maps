package to.pubky.maps.map

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.search.osmIdFromUrl
import kotlin.math.abs
import kotlin.math.hypot

/**
 * A place a tap the map's layers did not take could open, and its point on the screen: null for a
 * base map feature the map found at the tap but has no point for. [hit]: a base map feature whose
 * icon or name covers the tap's exact point, not only its box.
 */
internal data class TapCandidate(
    val at: DpOffset?,
    val place: PlaceRef,
    val hit: Boolean = false,
)

/**
 * The place a tap at [tap] opens, of the highlighted Pubky places whose point is within [slop] of it
 * on both axes ([highlights]) and the base map's points of interest the map found at it ([found]:
 * their icon or name touches the tap's box, wherever their point is): the one whose point is nearest
 * to the tap, else the first found one whose point is unknown; null when none. Of the found ones,
 * only those the tap [hit][TapCandidate.hit] count when there are any. On a tie a highlight wins,
 * then the earlier one.
 *
 * In a town at zoom 16 the tap's box holds a neighbour's icon too, so the nearest wins rather than
 * whichever the map lists first; a tap on a name, under its icon, is nearer to the icon of the
 * neighbour beside the name than to its own, so the point of interest drawn at the tap itself wins
 * over those that only touch the box. A highlighted place counts by its point because its ring can
 * be missing at the tap: the map lays out its labels a moment after the place stops being a dot, and
 * its own icon of the base map can be hidden by a neighbour's, whose name can then cover the tap.
 */
internal fun tapTarget(
    tap: DpOffset,
    slop: Dp,
    highlights: List<TapCandidate>,
    found: List<TapCandidate>,
): PlaceRef? {
    var best: TapCandidate? = null
    var bestDistance = Float.MAX_VALUE

    fun consider(
        candidate: TapCandidate,
        distance: Float,
    ) {
        if (best == null || distance < bestDistance) {
            best = candidate
            bestDistance = distance
        }
    }
    for (candidate in highlights) {
        val at = candidate.at ?: continue
        if (abs((at.x - tap.x).value) > slop.value || abs((at.y - tap.y).value) > slop.value) continue
        consider(candidate, hypot((at.x - tap.x).value, (at.y - tap.y).value))
    }
    val hits = found.filter { it.hit }
    for (candidate in hits.ifEmpty { found }) {
        val at = candidate.at
        consider(candidate, if (at == null) Float.MAX_VALUE else hypot((at.x - tap.x).value, (at.y - tap.y).value))
    }
    return best?.place
}

/**
 * The [highlighted] Pubky places a tap can open by their own point ([tapTarget]'s highlights), at
 * their point on the screen ([project] of latitude and longitude; null when the map cannot place it):
 * only those that are an OSM node, because Pinakes' point of a way (a café mapped as a building) can be
 * far from where the map draws it.
 */
internal fun highlightsByPoint(
    highlighted: List<PoiHighlight>,
    project: (lat: Double, lon: Double) -> DpOffset?,
): List<TapCandidate> =
    highlighted.mapNotNull { highlight ->
        val place = highlight.place
        if (osmIdFromUrl(place.uri)?.type != OsmType.Node) return@mapNotNull null
        project(place.lat, place.lon)?.let { TapCandidate(it, place.toPlaceRef()) }
    }

/**
 * The Pubky place a base map feature with the tile id [tileId] opens when it is one of the
 * [highlighted] (a way or a relation too), else null: its own feature of the base map stands for it.
 */
internal fun highlightOf(
    tileId: Long?,
    highlighted: List<PoiHighlight>,
): PlaceRef? = tileId?.let { PubkyPois(highlights = highlighted).placeOf(it) }?.toPlaceRef()
