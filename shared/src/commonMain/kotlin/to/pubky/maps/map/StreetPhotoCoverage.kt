package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathBuilder
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.maplibre.compose.expressions.dsl.asNumber
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.gt
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.interpolate
import org.maplibre.compose.expressions.dsl.linear
import org.maplibre.compose.expressions.dsl.neq
import org.maplibre.compose.expressions.dsl.zoom
import org.maplibre.compose.expressions.value.IconRotationAlignment
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.layers.Anchor
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.map.MapState
import org.maplibre.compose.sources.rememberVectorTileSource
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.layerMinZoom
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.GRID_LAYER
import to.pubky.maps.place.JUNCTION_RADIUS_M
import to.pubky.maps.place.PICTURES_LAYER
import to.pubky.maps.place.SEQUENCES_LAYER
import to.pubky.maps.place.StreetPhotoTiles
import to.pubky.maps.place.StreetViewStart
import to.pubky.maps.ui.MapColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow

/**
 * Lines start at this zoom, as in Panoramax' viewer: its tiles have the lines from zoom 6, but one
 * such tile over France is about 2.8 MB (6 MB unpacked). Further out the coverage grid shows where
 * photos are, read from tiles of zoom 5 at most.
 */
internal const val STREET_PHOTO_LINES_ZOOM = 7f

/** Panoramax' grid of where photos are (a dot per cell, stronger where there are more) from this zoom up to the lines. */
internal const val STREET_PHOTO_GRID_ZOOM = 3f

/** The grid is read from tiles of this zoom at most: Panoramax' tiles of zoom 6 hold the lines too. */
private const val GRID_TILES_MAX_ZOOM = 5

/** Each photo's point from this zoom on, as in Panoramax' viewer: a street's photos lie metres apart. */
internal const val STREET_PHOTO_POINTS_ZOOM = 16f

internal const val STREET_PHOTOS_LAYER_PREFIX = "street-photos-"
private const val SEQUENCES_ID = "${STREET_PHOTOS_LAYER_PREFIX}sequences"
private const val PANORAMAS_ID = "${STREET_PHOTOS_LAYER_PREFIX}panoramas"
private const val FLAT_PHOTOS_ID = "${STREET_PHOTOS_LAYER_PREFIX}pictures"

/**
 * Where Panoramax has street-level photos, drawn over the base map as Google Maps draws its Street View
 * layer: blue dots of coverage from zoom 3, a blue line along each sequence (the way a camera was
 * carried) from zoom 7, and from zoom 16 each photo's point: a dot for a 360° photo, a cone that
 * looks where the camera looked for a flat one. Drawn from [tiles]; at zooms past the server's last
 * tiles MapLibre draws those larger. A tap on a line or a point opens street view there
 * ([streetViewAt]). Drawn under [overlayAnchor] ([overlayAnchorOf]) so fills, buildings, roads,
 * and bridges never cut it while labels after it stay readable.
 */
@Composable
fun StreetPhotoCoverage(
    tiles: StreetPhotoTiles,
    overlayAnchor: String?,
) {
    // Keyed: another style has its overlay anchor in another layer.
    key(overlayAnchor) {
        if (overlayAnchor != null) {
            Anchor.Below(overlayAnchor) { StreetPhotoLayers(tiles) }
        } else {
            StreetPhotoLayers(tiles)
        }
    }
}

@Composable
private fun StreetPhotoLayers(tiles: StreetPhotoTiles) {
    val cone = rememberVectorPainter(remember { viewConeIcon() })
    key(tiles.tiles, tiles.maxZoom) {
        val source = rememberVectorTileSource(listOf(tiles.tiles)) { maxZoom = tiles.maxZoom }
        // The grid from tiles of zoom 5 at most, drawn larger at 6 and 7: a zoom 6 tile also holds every
        // line (about 2.8 MB over France), which the map would load for a few hundred dots.
        val gridSource = rememberVectorTileSource(listOf(tiles.tiles)) { maxZoom = minOf(tiles.maxZoom, GRID_TILES_MAX_ZOOM) }
        CircleLayer(
            id = "${STREET_PHOTOS_LAYER_PREFIX}grid",
            source = gridSource,
            sourceLayer = GRID_LAYER,
            minZoom = layerMinZoom(STREET_PHOTO_GRID_ZOOM),
            maxZoom = layerMinZoom(STREET_PHOTO_LINES_ZOOM),
            filter = feature["coef"].asNumber() gt const(0f),
            color = const(MapColors.StreetPhoto),
            opacity = interpolate(linear(), feature["coef"].asNumber(), 0 to const(0.25f), 1 to const(0.8f)),
            radius = interpolate(linear(), zoom(), 3 to const(2.dp), 7 to const(5.dp)),
        )
        LineLayer(
            id = SEQUENCES_ID,
            source = source,
            sourceLayer = SEQUENCES_LAYER,
            minZoom = layerMinZoom(STREET_PHOTO_LINES_ZOOM),
            color = const(MapColors.StreetPhoto),
            opacity = const(0.85f),
            width = interpolate(linear(), zoom(), 7 to const(1.5.dp), 12 to const(3.dp), 15 to const(4.dp), 18 to const(6.dp)),
            cap = const(LineCap.Round),
            join = const(LineJoin.Round),
        )
        CircleLayer(
            id = PANORAMAS_ID,
            source = source,
            sourceLayer = PICTURES_LAYER,
            minZoom = layerMinZoom(STREET_PHOTO_POINTS_ZOOM),
            filter = feature["type"].asString() eq const(PANORAMA_TYPE),
            color = const(MapColors.StreetPhoto),
            radius = interpolate(linear(), zoom(), 16 to const(4.dp), 19 to const(7.dp)),
            strokeColor = const(Color.White),
            strokeWidth = const(1.5.dp),
        )
        SymbolLayer(
            id = FLAT_PHOTOS_ID,
            source = source,
            sourceLayer = PICTURES_LAYER,
            minZoom = layerMinZoom(STREET_PHOTO_POINTS_ZOOM),
            filter = feature["type"].asString() neq const(PANORAMA_TYPE),
            iconImage = image(cone, ViewConeSize),
            iconRotate = feature["heading"].asNumber(),
            iconRotationAlignment = const(IconRotationAlignment.Map),
            iconAllowOverlap = const(true),
            iconIgnorePlacement = const(true),
        )
    }
}

/** A flat photo's mark: a dot with a cone towards where the camera looked (north up, turned by the photo's heading). */
private fun viewConeIcon(): ImageVector =
    ImageVector
        .Builder(
            name = "ViewCone",
            defaultWidth = ViewConeSize.width,
            defaultHeight = ViewConeSize.height,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).addPath(
            PathBuilder()
                .moveTo(12f, 12f)
                .lineTo(5f, 1.5f)
                .arcTo(12.6f, 12.6f, 0f, false, true, 19f, 1.5f)
                .close()
                .nodes,
            fill = SolidColor(MapColors.StreetPhoto.copy(alpha = 0.55f)),
        ).addPath(
            PathBuilder()
                .moveTo(12f, 7.5f)
                .arcTo(4.5f, 4.5f, 0f, true, true, 12f, 16.5f)
                .arcTo(4.5f, 4.5f, 0f, true, true, 12f, 7.5f)
                .close()
                .nodes,
            fill = SolidColor(MapColors.StreetPhoto),
            stroke = SolidColor(Color.White),
            strokeLineWidth = 1.5f,
        ).build()

private val ViewConeSize =
    androidx.compose.ui.unit
        .DpSize(24.dp, 24.dp)

/**
 * Where street view opens for a tap at [offset] on the coverage: at a photo's point the photo, on a
 * sequence's line the photo of that sequence nearest to the tap ([lineTapRadiusM]). Null when the
 * tap hit neither.
 */
internal suspend fun MapState.streetViewAt(offset: DpOffset): StreetViewStart? {
    val area = DpRect(offset.x - COVERAGE_SLOP, offset.y - COVERAGE_SLOP, offset.x + COVERAGE_SLOP, offset.y + COVERAGE_SLOP)
    val points = queryRenderedFeatures(area, setOf(PANORAMAS_ID, FLAT_PHOTOS_ID))
    points.firstNotNullOfOrNull { it.properties.text("id") }?.let { return StreetViewStart.AtId(it) }
    val line = queryRenderedFeatures(area, setOf(SEQUENCES_ID)).firstOrNull() ?: return null
    val at = positionFromScreenLocation(offset) ?: return null
    return StreetViewStart.Near(
        GeoPoint(at.latitude, at.longitude),
        line.properties.text("id"),
        lineTapRadiusM(at.latitude, cameraPosition.zoom),
    )
}

/** What a tap on the map opens. */
internal sealed interface MapTap<out P> {
    data class Place<P>(
        val place: P,
    ) : MapTap<P>

    data class TransitRoute(
        val route: TappedTransitRoute,
    ) : MapTap<Nothing>

    data class Street(
        val start: StreetViewStart,
    ) : MapTap<Nothing>

    /** Neither: closes an open place sheet, or does nothing. */
    data object Empty : MapTap<Nothing>
}

/**
 * What a tap opens: with the vector Transit layer active ([transitActive]), a tapped transit stop
 * wins first; else a named place under it ([placeAt]) wins, as lines of transit or street view run
 * past shops in a town; else a tapped transit line ([transitRouteAt]) wins over an unnamed place or
 * empty map; else an unnamed place; else, with street view coverage drawn, street view ([streetAt]).
 */
internal suspend fun <P : Any> mapTapAt(
    coverage: Boolean,
    placeAt: suspend () -> P?,
    streetAt: suspend () -> StreetViewStart?,
    transitActive: Boolean = false,
    transitStopAt: suspend () -> P? = { null },
    transitRouteAt: suspend () -> TappedTransitRoute? = { null },
    isNamedPlace: (P) -> Boolean = { true },
): MapTap<P> {
    if (transitActive) {
        transitStopAt()?.let { return MapTap.Place(it) }
    }
    val place = placeAt()
    if (place != null && isNamedPlace(place)) return MapTap.Place(place)
    if (transitActive) {
        transitRouteAt()?.let { return MapTap.TransitRoute(it) }
    }
    if (place != null) return MapTap.Place(place)
    if (!coverage) return MapTap.Empty
    return streetAt()?.let { MapTap.Street(it) } ?: MapTap.Empty
}

/**
 * How far from a tap on a line its sequence's photos are looked for, in metres: the ground the tap's
 * slop covers at [zoom] (MapLibre's 512 dp tiles), half again for the lines' simplified shape at low
 * zooms, at least [JUNCTION_RADIUS_M] and at most 2 km.
 */
internal fun lineTapRadiusM(
    latitude: Double,
    zoom: Double,
): Double {
    val metresPerDp = EARTH_CIRCUMFERENCE_M * cos(latitude * PI / 180) / (512 * 2.0.pow(zoom))
    return (COVERAGE_SLOP.value * metresPerDp * 1.5).coerceIn(JUNCTION_RADIUS_M, MAX_LINE_TAP_RADIUS_M)
}

private const val EARTH_CIRCUMFERENCE_M = 40_075_016.686
private const val MAX_LINE_TAP_RADIUS_M = 2_000.0

private fun JsonObject?.text(key: String): String? = (this?.get(key) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

/** How far from a line or a point a tap may land and still hit it: lines are thin. */
private val COVERAGE_SLOP = 16.dp

/** Panoramax' type of a 360° photo in its tiles. */
private const val PANORAMA_TYPE = "equirectangular"

/**
 * The credit for the layer's lines while the map draws them: Panoramax, linking to the server whose
 * tiles they are (its photos are credited by name on the place page and in street view).
 */
internal fun streetPhotoCredit(tiles: StreetPhotoTiles): AttributionLink =
    AttributionLink("Panoramax", tiles.server, chipLabel = "Panoramax")
