package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.interpolate
import org.maplibre.compose.expressions.dsl.linear
import org.maplibre.compose.expressions.dsl.zoom
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.Anchor
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.LineString
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.config.layerMinZoom
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.TrailConditionsLayer
import to.pubky.maps.place.TrailDifficultyTier
import to.pubky.maps.place.TrailWay
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.ui.MapColors

/** The property that carries a trail's [TrailDifficultyTier] name. */
private const val TIER = "tier"

/** The MapLibre line features of [trails], each carrying its tier and element key. */
internal fun trailLineFeatures(trails: List<TrailWay>): FeatureCollection<LineString, JsonObject> =
    FeatureCollection(
        trails.map { trail ->
            Feature(
                geometry = LineString(trail.points.map { Position(longitude = it.lon, latitude = it.lat) }),
                properties = JsonObject(mapOf(tapKeyProperty(trail.osm.url), TIER to JsonPrimitive(trail.sacScale.tier.name))),
            )
        },
    )

/** The trail in [trails] that a tap hit, matched by element key ([trailLineFeatures]). */
internal fun trailWayOfLine(
    properties: List<JsonObject?>,
    trails: List<TrailWay>,
): TrailWay? = tappedItem(properties, trails) { it.osm.url }

/** Fill and casing colours for each [TrailDifficultyTier], following Swiss SAC trail colours. */
internal fun TrailDifficultyTier.lineColors(): Pair<Color, Color> =
    when (this) {
        TrailDifficultyTier.Easy -> MapColors.TrailEasy to MapColors.TrailEasyCasing
        TrailDifficultyTier.Mountain -> MapColors.TrailMountain to MapColors.TrailMountainCasing
        TrailDifficultyTier.Alpine -> MapColors.TrailAlpine to MapColors.TrailAlpineCasing
    }

/** One line-layer tier for [TrailDifficultyTier]: easy trails first, alpine trails on top. */
internal data class TrailTierLayer(
    val tier: TrailDifficultyTier,
) {
    val casingId: String get() = "${APP_LAYER_PREFIX}trail-${tier.name.lowercase()}-casing"
    val id: String get() = "${APP_LAYER_PREFIX}trail-${tier.name.lowercase()}"
}

/** Ordered bottom-to-top so harder mountain/alpine trails remain visible where tiers meet. */
internal val trailTierLayers: List<TrailTierLayer> = TrailDifficultyTier.entries.map(::TrailTierLayer)

/**
 * Draws OpenStreetMap `sac_scale` trails over the map from [TrailConditionsLayer.MIN_ZOOM],
 * coloured by SAC difficulty tier (yellow T0–T1, red T2–T3, blue T4–T6) under [under]
 * ([overlayAnchorOf]), so base-map geometry sits beneath them while labels, tracks, routes and pins
 * stay above. Tapping a trail opens its place page at the tapped point.
 */
@Composable
fun TrailLines(
    trails: List<TrailWay>,
    under: String?,
    onSelect: (TrailWay, GeoPoint?) -> Unit,
) {
    if (under != null) {
        key(under) { Anchor.Below(under) { TrailLineLayers(trails, onSelect) } }
    } else {
        TrailLineLayers(trails, onSelect)
    }
}

@Composable
private fun TrailLineLayers(
    trails: List<TrailWay>,
    onSelect: (TrailWay, GeoPoint?) -> Unit,
) {
    val source = rememberGeoJsonSource(GeoJsonData.Features(remember(trails) { trailLineFeatures(trails) }))
    val minZoom = layerMinZoom(TrailConditionsLayer.MIN_ZOOM)
    for (layer in trailTierLayers) {
        val tier = layer.tier
        val (lineColor, casingColor) = tier.lineColors()
        key(tier) {
            LineLayer(
                id = layer.casingId,
                source = source,
                minZoom = minZoom,
                filter = feature[TIER].asString() eq const(tier.name),
                color = const(casingColor),
                width = interpolate(linear(), zoom(), 14 to const(4.5.dp), 18 to const(7.dp)),
                cap = const(LineCap.Round),
                join = const(LineJoin.Round),
            )
            LineLayer(
                id = layer.id,
                source = source,
                minZoom = minZoom,
                filter = feature[TIER].asString() eq const(tier.name),
                color = const(lineColor),
                width = interpolate(linear(), zoom(), 14 to const(2.5.dp), 18 to const(4.5.dp)),
                cap = const(LineCap.Round),
                join = const(LineJoin.Round),
                hitPadding = 8.dp,
                onClick = { clicked ->
                    val trail = trailWayOfLine(clicked.map { it.properties }, trails)
                    if (trail != null) {
                        val tapPoint = position?.let { geoPointOrNull(it.latitude, it.longitude) }
                        onSelect(trail, tapPoint)
                        ClickResult.Consume
                    } else {
                        ClickResult.Pass
                    }
                },
            )
        }
    }
}
