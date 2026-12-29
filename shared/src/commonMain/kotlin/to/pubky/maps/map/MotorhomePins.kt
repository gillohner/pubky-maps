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
import to.pubky.maps.place.MotorhomeKind
import to.pubky.maps.place.MotorhomeLayer
import to.pubky.maps.place.MotorhomePlace
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.RV_HOOKUP_GLYPH
import to.pubky.maps.ui.WATER_DROP_GLYPH

private const val KIND = "kind"

private val MotorhomePinSize = DpSize(20.dp, 20.dp)

/** The map's points of [places], each with its [MotorhomeKind] and its element's link. */
internal fun motorhomePinFeatures(places: List<MotorhomePlace>): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        places.map { place ->
            Feature(
                geometry = Point(Position(longitude = place.lon, latitude = place.lat)),
                properties = JsonObject(mapOf(tapKeyProperty(place.osm.url), KIND to JsonPrimitive(place.kind.name))),
            )
        },
    )

/** The place of [places] whose badge a tap hit. */
internal fun motorhomePlaceOfPin(
    properties: List<JsonObject?>,
    places: List<MotorhomePlace>,
): MotorhomePlace? = tappedItem(properties, places) { it.osm.url }

/** A badge's fill colour, glyph colour and 960-grid glyph path for [MotorhomeKind]. */
internal fun MotorhomeKind.badgeStyle(): Triple<Color, Color, String> =
    when (this) {
        MotorhomeKind.CaravanSite -> Triple(MapColors.MotorhomeSite, Color.White, RV_HOOKUP_GLYPH)
        MotorhomeKind.CampSite -> Triple(MapColors.MotorhomeCamp, Color.White, RV_HOOKUP_GLYPH)
        MotorhomeKind.DumpStation -> Triple(MapColors.MotorhomeService, Color.White, RV_HOOKUP_GLYPH)
        MotorhomeKind.WaterPoint -> Triple(MapColors.MotorhomeService, Color.White, WATER_DROP_GLYPH)
    }

/**
 * The Motorhomes layer: small coloured dots from [MotorhomeLayer.MIN_ZOOM] and 20 dp badges from
 * [MotorhomeLayer.BADGE_MIN_ZOOM] on each caravan site, camp site, sanitary dump station and
 * vehicle water point in view. Badges yield cleanly to street names and to each other in priority
 * order (`CaravanSite`, `CampSite`, `DumpStation`, `WaterPoint`). Tapping a dot or badge opens the place.
 */
@Composable
fun MotorhomePins(
    places: List<MotorhomePlace>,
    under: String?,
    onSelect: (MotorhomePlace) -> Unit,
) {
    if (under != null) {
        key(under) { Anchor.Below(under) { MotorhomeLayers(places, onSelect) } }
    } else {
        MotorhomeLayers(places, onSelect)
    }
}

data class MotorhomeBadgeLayer(
    val kind: MotorhomeKind,
) {
    val id: String get() = "${APP_LAYER_PREFIX}motorhome-${kind.name.lowercase()}"
    val dotId: String get() = "${APP_LAYER_PREFIX}motorhome-dots-${kind.name.lowercase()}"
    val ignorePlacement: Boolean get() = false
    val allowOverlap: Boolean get() = false
}

val motorhomeBadgeLayers: List<MotorhomeBadgeLayer> =
    MotorhomeKind.entries.asReversed().map(::MotorhomeBadgeLayer)

@Composable
private fun MotorhomeLayers(
    places: List<MotorhomePlace>,
    onSelect: (MotorhomePlace) -> Unit,
) {
    val source = rememberGeoJsonSource(GeoJsonData.Features(remember(places) { motorhomePinFeatures(places) }))
    val onClick: ClickEvent.(List<Feature<*, JsonObject?>>) -> ClickResult = { clicked ->
        val place = motorhomePlaceOfPin(clicked.map { it.properties }, places)
        if (place != null) {
            onSelect(place)
            ClickResult.Consume
        } else {
            ClickResult.Pass
        }
    }
    for (layer in motorhomeBadgeLayers) {
        val kind = layer.kind
        key(kind) {
            val (fill, _, _) = remember(kind) { kind.badgeStyle() }
            val painter = rememberVectorPainter(remember(kind) { motorhomeBadge(kind) })
            PlaceDotLayer(
                id = layer.dotId,
                source = source,
                minZoom = layerMinZoom(MotorhomeLayer.MIN_ZOOM),
                maxZoom = layerMinZoom(MotorhomeLayer.BADGE_MIN_ZOOM),
                filter = feature[KIND].asString() eq const(kind.name),
                color = fill,
                onClick = onClick,
            )
            SymbolLayer(
                id = layer.id,
                source = source,
                minZoom = layerMinZoom(MotorhomeLayer.BADGE_MIN_ZOOM),
                filter = feature[KIND].asString() eq const(kind.name),
                iconImage = image(painter, MotorhomePinSize),
                iconAllowOverlap = const(layer.allowOverlap),
                iconIgnorePlacement = const(layer.ignorePlacement),
                onClick = onClick,
            )
        }
    }
}

private fun motorhomeBadge(kind: MotorhomeKind): ImageVector {
    val (fill, glyphColor, glyphPath) = kind.badgeStyle()
    return circleGlyphBadge("Motorhome${kind.name}", fill, glyphColor, glyphPath)
}
