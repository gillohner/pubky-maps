package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.Anchor
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.config.layerMinZoom
import to.pubky.maps.place.Vegan
import to.pubky.maps.place.VeganLayer
import to.pubky.maps.place.VeganPlace
import to.pubky.maps.ui.ECO_GLYPH
import to.pubky.maps.ui.MapColors

/** The property that says a point's vegan level, by [Vegan]'s name. */
private const val VEGAN = "vegan"

private val VeganPinSize = DpSize(20.dp, 20.dp)

/** The map's points of [places], each with its vegan level and its element's link (for [veganPlaceOfPin]). */
internal fun veganPinFeatures(places: List<VeganPlace>): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        places.map { place ->
            Feature(
                geometry = Point(Position(longitude = place.lon, latitude = place.lat)),
                properties = JsonObject(mapOf(tapKeyProperty(place.osm.url), VEGAN to JsonPrimitive(place.vegan.name))),
            )
        },
    )

/** The place of [places] whose badge a tap hit, by the [properties] of the points the tap hit ([veganPinFeatures]). */
internal fun veganPlaceOfPin(
    properties: List<JsonObject?>,
    places: List<VeganPlace>,
): VeganPlace? = tappedItem(properties, places) { it.osm.url }

/** A badge's colour and its glyph's. */
internal fun Vegan.badgeColors(): Pair<Color, Color> =
    when (this) {
        Vegan.Only -> MapColors.VeganOnly to Color.White
        Vegan.Yes -> MapColors.VeganYes to Color.White
        Vegan.Limited -> MapColors.VeganLimited to MapColors.VeganLimitedGlyph
    }

/**
 * The vegan layer: small coloured dots from [VeganLayer.MIN_ZOOM] and 20 dp badges with the leaf
 * glyph from [VeganLayer.BADGE_MIN_ZOOM] on each place in view that caters for vegans
 * (`diet:vegan=only`, `yes`, `limited`). Where they crowd, the badges give way to each other,
 * vegan-only places first, then vegan options, then limited ([veganBadgeLayers]). Drawn under the
 * base map's street names ([under]), as [WheelchairPins]. Tapping a dot or badge opens its place.
 */
@Composable
fun VeganPins(
    places: List<VeganPlace>,
    under: String?,
    onSelect: (VeganPlace) -> Unit,
) {
    if (under != null) {
        key(under) { Anchor.Below(under) { VeganLayers(places, onSelect) } }
    } else {
        VeganLayers(places, onSelect)
    }
}

/** One of the badges' layers: the places of one [vegan] level. */
data class VeganBadgeLayer(
    val vegan: Vegan,
) {
    val id: String get() = "${APP_LAYER_PREFIX}vegan-${vegan.name.lowercase()}"
    val dotId: String get() = "${APP_LAYER_PREFIX}vegan-dots-${vegan.name.lowercase()}"
    val ignorePlacement: Boolean get() = false
    val allowOverlap: Boolean get() = false
}

/**
 * The badges' layers in the order they are composed: the last is the upper one, placed first by
 * MapLibre so vegan-only places win where badges meet, then vegan options, then limited.
 */
val veganBadgeLayers: List<VeganBadgeLayer> = Vegan.entries.asReversed().map(::VeganBadgeLayer)

@Composable
private fun VeganLayers(
    places: List<VeganPlace>,
    onSelect: (VeganPlace) -> Unit,
) {
    val source = rememberGeoJsonSource(GeoJsonData.Features(remember(places) { veganPinFeatures(places) }))
    val onClick: ClickEvent.(List<Feature<*, JsonObject?>>) -> ClickResult = { clicked ->
        val place = veganPlaceOfPin(clicked.map { it.properties }, places)
        if (place != null) {
            onSelect(place)
            ClickResult.Consume
        } else {
            ClickResult.Pass
        }
    }
    for (layer in veganBadgeLayers) {
        val vegan = layer.vegan
        key(vegan) {
            val (fill, _) = remember(vegan) { vegan.badgeColors() }
            val painter = rememberVectorPainter(remember(vegan) { veganBadge(vegan) })
            PlaceDotLayer(
                id = layer.dotId,
                source = source,
                minZoom = layerMinZoom(VeganLayer.MIN_ZOOM),
                maxZoom = layerMinZoom(VeganLayer.BADGE_MIN_ZOOM),
                filter = feature[VEGAN].asString() eq const(vegan.name),
                color = fill,
                onClick = onClick,
            )
            SymbolLayer(
                id = layer.id,
                source = source,
                minZoom = layerMinZoom(VeganLayer.BADGE_MIN_ZOOM),
                filter = feature[VEGAN].asString() eq const(vegan.name),
                iconImage = image(painter, VeganPinSize),
                iconAllowOverlap = const(layer.allowOverlap),
                iconIgnorePlacement = const(layer.ignorePlacement),
                onClick = onClick,
            )
        }
    }
}

private fun veganBadge(vegan: Vegan): ImageVector {
    val (fill, glyph) = vegan.badgeColors()
    return circleGlyphBadge("Vegan${vegan.name}", fill, glyph, ECO_GLYPH)
}
