package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.Anchor
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.place.Wheelchair
import to.pubky.maps.place.WheelchairLayer
import to.pubky.maps.place.WheelchairPlace
import to.pubky.maps.ui.ACCESSIBLE_GLYPH
import to.pubky.maps.ui.MapColors

/** The property that says a point's access, by [Wheelchair]'s name. */
private const val ACCESS = "access"

/** As the Outdoor essentials' badges: small enough to leave the streets readable between them. */
private val WheelchairPinSize = DpSize(20.dp, 20.dp)

private const val CIRCLE = "M12 1a11 11 0 1 0 0 22a11 11 0 1 0 0-22z"
private const val GLYPH_SCALE = 0.62f

/** The map's points of [places], each with its access and its element's link (for [wheelchairPlaceOfPin]). */
internal fun wheelchairPinFeatures(places: List<WheelchairPlace>): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        places.map { place ->
            Feature(
                geometry = Point(Position(longitude = place.lon, latitude = place.lat)),
                properties = JsonObject(mapOf(tapKeyProperty(place.osm.url), ACCESS to JsonPrimitive(place.access.name))),
            )
        },
    )

/** The place of [places] whose badge a tap hit, by the [properties] of the points the tap hit ([wheelchairPinFeatures]). */
internal fun wheelchairPlaceOfPin(
    properties: List<JsonObject?>,
    places: List<WheelchairPlace>,
): WheelchairPlace? = tappedItem(properties, places) { it.osm.url }

/** A badge's colour and its glyph's. */
internal fun Wheelchair.badgeColors(): Pair<Color, Color> =
    when (this) {
        Wheelchair.Yes -> MapColors.WheelchairYes to Color.White
        Wheelchair.Limited -> MapColors.WheelchairLimited to MapColors.WheelchairLimitedGlyph
        Wheelchair.No -> MapColors.WheelchairNo to Color.White
    }

/**
 * The wheelchair access layer: a badge with the wheelchair glyph on each place in view whose access
 * OpenStreetMap knows, green for accessible, yellow for partly, red for not, from
 * [WheelchairLayer.MIN_ZOOM]. Where they crowd, the badges give way to each other, accessible places
 * first, then partly, then not ([wheelchairBadgeLayers]). Drawn under the base map's street names
 * ([under], its lowest street-name layer) and so under its labels above them and the Pubky highlights,
 * which go there too and are composed after, all placed first: a badge in a street's name gives way. A
 * badge wins over the base map's points of interest under it, the place's own icon and name among
 * them, as Outdoor essentials' do (composed after them, it wins over their toilet's badge too).
 * Tapping one opens its place.
 */
@Composable
internal fun WheelchairPins(
    places: List<WheelchairPlace>,
    under: String?,
    onSelect: (WheelchairPlace) -> Unit,
) {
    if (under != null) {
        // Keyed: another style has its street names in another layer.
        key(under) { Anchor.Below(under) { WheelchairLayers(places, onSelect) } }
    } else {
        WheelchairLayers(places, onSelect)
    }
}

/** One of the badges' layers: the places of one [access]. */
internal data class WheelchairBadgeLayer(
    val access: Wheelchair,
) {
    val id: String get() = "${APP_LAYER_PREFIX}wheelchair-${access.name.lowercase()}"

    /**
     * The badges take part in the placement, so they give way to each other where they crowd (a symbol
     * that ignores placement is seen by none) and to the labels placed before them.
     */
    val ignorePlacement: Boolean get() = false
    val allowOverlap: Boolean get() = false
}

/**
 * The badges' layers in the order they are composed: the last is the upper one, which MapLibre places
 * first, so accessible places win where badges meet, then partly, then not. A sort key would not do
 * it: it orders the symbols of one layer only, and each access has a layer for its own badge image.
 */
internal val wheelchairBadgeLayers: List<WheelchairBadgeLayer> = Wheelchair.entries.asReversed().map(::WheelchairBadgeLayer)

@Composable
private fun WheelchairLayers(
    places: List<WheelchairPlace>,
    onSelect: (WheelchairPlace) -> Unit,
) {
    val source = rememberGeoJsonSource(GeoJsonData.Features(remember(places) { wheelchairPinFeatures(places) }))
    for (layer in wheelchairBadgeLayers) {
        val access = layer.access
        key(access) {
            val painter = rememberVectorPainter(remember(access) { wheelchairBadge(access) })
            SymbolLayer(
                id = layer.id,
                source = source,
                minZoom = WheelchairLayer.MIN_ZOOM.toFloat(),
                filter = feature[ACCESS].asString() eq const(access.name),
                iconImage = image(painter, WheelchairPinSize),
                iconAllowOverlap = const(layer.allowOverlap),
                iconIgnorePlacement = const(layer.ignorePlacement),
                onClick = { clicked ->
                    val place = wheelchairPlaceOfPin(clicked.map { it.properties }, places)
                    if (place != null) {
                        onSelect(place)
                        ClickResult.Consume
                    } else {
                        ClickResult.Pass
                    }
                },
            )
        }
    }
}

private fun wheelchairBadge(access: Wheelchair): ImageVector {
    val (fill, glyph) = access.badgeColors()
    return ImageVector
        .Builder(name = "Wheelchair${access.name}", defaultWidth = 20.dp, defaultHeight = 20.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            PathParser().parsePathString(CIRCLE).toNodes(),
            fill = SolidColor(fill),
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2f,
        ).addGroup(
            // The glyph is drawn on Material Symbols' 960 grid, whose y runs from -960 to 0.
            scaleX = GLYPH_SCALE * 24f / 960f,
            scaleY = GLYPH_SCALE * 24f / 960f,
            translationX = 12f - 12f * GLYPH_SCALE,
            translationY = 12f - 12f * GLYPH_SCALE + 24f * GLYPH_SCALE,
        ).addPath(PathParser().parsePathString(ACCESSIBLE_GLYPH).toNodes(), fill = SolidColor(glyph))
        .clearGroup()
        .build()
}
