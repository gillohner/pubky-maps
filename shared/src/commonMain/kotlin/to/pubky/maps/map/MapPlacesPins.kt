package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expressions.dsl.and
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.not
import org.maplibre.compose.interaction.ClickEvent
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.CircleLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.config.layerMinZoom
import to.pubky.maps.place.MapPlace
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.badgeIcon
import to.pubky.maps.ui.MapColors

const val PUBKY_CLUSTERS_LAYER_ID = "${APP_LAYER_PREFIX}place-clusters"
const val PUBKY_PLACES_DOTS_LAYER_ID = "${APP_LAYER_PREFIX}places"
const val PUBKY_PLACES_BADGE_LAYER_PREFIX = "${APP_LAYER_PREFIX}place-badges-"
const val PUBKY_BADGE_MIN_ZOOM = 15.0

internal const val PUBKY_PLACE_KIND_PROPERTY = "k"
private val PubkyBadgeSize = DpSize(20.dp, 20.dp)

/**
 * The map's unhighlighted places of [places], each with its place's uri (for [placeOfDot]) and
 * resolved [PlaceKind] name (for zoom-15+ single-pin badges).
 */
internal fun placeDotFeatures(places: List<MapPlace>): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        places.map { place ->
            Feature(
                geometry = Point(Position(longitude = place.lon, latitude = place.lat)),
                properties =
                    JsonObject(
                        mapOf(
                            tapKeyProperty(place.uri),
                            PUBKY_PLACE_KIND_PROPERTY to JsonPrimitive((place.kind() ?: PlaceKind.Other).name),
                        ),
                    ),
            )
        },
    )

/**
 * The place whose dot or badge a tap hit, by the [properties] of the points the tap hit
 * ([placeDotFeatures]): one of [pois]' dots, else one of its highlights. The map draws the dots
 * again a moment after a place became a highlight, so a tap in between hits the place's old dot:
 * it opens that place wherever on the dot it landed, while the highlights by their point
 * ([tapTarget]) count only within 12 dp of it, less than the dot's reach (8 dp around the tap plus
 * its 8 dp radius with the stroke). Null when the area's places no longer hold it: the tap then goes
 * on to the base map.
 */
internal fun placeOfDot(
    properties: List<JsonObject?>,
    pois: PubkyPois,
): MapPlace? = tappedItem(properties, pois.dots) { it.uri } ?: tappedItem(properties, pois.highlights) { it.place.uri }?.place

/**
 * The Pubky places layer: clustered by MapLibre's GeoJSON clustering (radius 50 px, up to zoom 15)
 * into group badges with the layer icon and count (`2..99`, `99+`); unclustered single places of
 * [pois]' dots draw as 12 dp (6 dp radius) teal dots below [PUBKY_BADGE_MIN_ZOOM] and 20 dp circular
 * teal badges with their [PlaceKind] icon from [PUBKY_BADGE_MIN_ZOOM]. Tapping a dot or badge opens
 * its place; tapping a cluster zooms to open it ([onCluster] gets its [ClusterTap]).
 */
@Composable
fun MapPlacesPins(
    pois: PubkyPois,
    onSelect: (MapPlace) -> Unit,
    onCluster: ((ClusterTap) -> Unit)? = null,
) {
    val features = remember(pois.dots) { placeDotFeatures(pois.dots) }
    val kinds =
        remember(pois.dots) {
            pois.dots
                .mapTo(linkedSetOf()) { it.kind() ?: PlaceKind.Other }
                .sortedBy { if (it == PlaceKind.Other) -1 else it.ordinal }
        }
    val source =
        rememberGeoJsonSource(GeoJsonData.Features(features)) {
            cluster = true
            clusterRadius = 50
            clusterMaxZoom = 15
        }
    val onPlaceClick: ClickEvent.(List<Feature<*, JsonObject?>>) -> ClickResult = { clicked ->
        val place = placeOfDot(clicked.map { it.properties }, pois)
        if (place != null) {
            onSelect(place)
            ClickResult.Consume
        } else {
            ClickResult.Pass
        }
    }
    CircleLayer(
        id = PUBKY_PLACES_DOTS_LAYER_ID,
        source = source,
        maxZoom = layerMinZoom(PUBKY_BADGE_MIN_ZOOM),
        filter = !feature.has("point_count"),
        radius = const(6.dp),
        color = const(MapColors.PubkyPlace),
        strokeColor = const(Color.White),
        strokeWidth = const(2.dp),
        hitPadding = 8.dp,
        onClick = onPlaceClick,
    )
    for (kind in kinds) {
        key(kind) {
            val painter = rememberVectorPainter(remember(kind) { badgeIcon(kind, MapColors.PubkyPlace, size = PubkyBadgeSize.width) })
            SymbolLayer(
                id = "$PUBKY_PLACES_BADGE_LAYER_PREFIX${kind.name.lowercase()}",
                source = source,
                minZoom = layerMinZoom(PUBKY_BADGE_MIN_ZOOM),
                filter = !feature.has("point_count") and (feature[PUBKY_PLACE_KIND_PROPERTY].asString() eq const(kind.name)),
                iconImage = image(painter, PubkyBadgeSize),
                iconAllowOverlap = const(true),
                // Base-map labels (including highlighted place names) are laid out as if the badges were not there.
                iconIgnorePlacement = const(true),
                onClick = onPlaceClick,
            )
        }
    }
    ClusterGroupLayer(
        id = PUBKY_CLUSTERS_LAYER_ID,
        source = source,
        kind = ClusterLayerKind.PubkyPlaces,
        onCluster = onCluster,
    )
}
