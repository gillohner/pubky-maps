package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import org.maplibre.compose.expressions.dsl.asNumber
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.not
import org.maplibre.compose.expressions.dsl.step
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
import to.pubky.maps.place.BitcoinLayer
import to.pubky.maps.place.BitcoinPlace
import to.pubky.maps.ui.BITCOIN_SIGN
import to.pubky.maps.ui.MapColors

private val BitcoinPinSize = DpSize(20.dp, 20.dp)

private const val CIRCLE = "M12 1a11 11 0 1 0 0 22a11 11 0 1 0 0-22z"
private const val GLYPH_SCALE = 0.6f

/** The unique key a badge carries for a tap: BTC Map's id when present, else its OpenStreetMap element. */
internal fun bitcoinTapKey(place: BitcoinPlace): String = if (place.id > 0) place.id.toString() else place.osm

/** The map's points of [places] that have a place page, each with its tap key (for [bitcoinPlaceOfPin]). */
internal fun bitcoinPinFeatures(places: List<BitcoinPlace>): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        places.filter { it.osmId != null }.map { place ->
            Feature(
                geometry = Point(Position(longitude = place.lon, latitude = place.lat)),
                properties = JsonObject(mapOf(tapKeyProperty(bitcoinTapKey(place)))),
            )
        },
    )

/** The place of [places] whose badge a tap hit, by the [properties] of the points the tap hit ([bitcoinPinFeatures]). */
internal fun bitcoinPlaceOfPin(
    properties: List<JsonObject?>,
    places: List<BitcoinPlace>,
): BitcoinPlace? = tappedItem(properties, places, ::bitcoinTapKey)

/**
 * The Bitcoin layer: small amber dots for unclustered places below [BitcoinLayer.BADGE_MIN_ZOOM]
 * (and for OpenStreetMap bitcoin places in kept regions and areas [osmPlaces] from
 * [BitcoinLayer.MIN_OSM_ZOOM]), amber cluster dots where BTC Map's places crowd up to zoom 14, and
 * 20 dp amber badges with the Bitcoin sign from [BitcoinLayer.BADGE_MIN_ZOOM]. Like the bookmarks'
 * badges they carry no text and never push the map's labels away. Tapping a dot or badge opens the
 * place; tapping a cluster zooms in on it ([onCluster] gets its position).
 */
const val BITCOIN_CLUSTERS_LAYER_ID = "bitcoin-place-clusters"
const val BITCOIN_DOTS_LAYER_ID = "bitcoin-place-dots"
const val BITCOIN_PLACES_LAYER_ID = "bitcoin-places"
const val BITCOIN_OSM_DOTS_LAYER_ID = "bitcoin-osm-place-dots"
const val BITCOIN_OSM_LAYER_ID = "bitcoin-osm-places"

@Composable
fun BitcoinPins(
    places: List<BitcoinPlace>,
    osmPlaces: List<BitcoinPlace> = emptyList(),
    onSelect: (BitcoinPlace) -> Unit,
    onCluster: (Position) -> Unit = {},
) {
    val painter = rememberBitcoinPinPainter()
    if (places.isNotEmpty()) {
        // Some 30,000 points: made off the main thread, and the map draws nothing of the layer until then.
        val features by produceState<FeatureCollection<Point, JsonObject>?>(null, places) {
            value = withContext(Dispatchers.Default) { bitcoinPinFeatures(places) }
        }
        features?.let { shown ->
            val source =
                rememberGeoJsonSource(GeoJsonData.Features(shown)) {
                    cluster = true
                    clusterRadius = 50
                    clusterMaxZoom = 14
                }
            val onPlaceClick: ClickEvent.(List<Feature<*, JsonObject?>>) -> ClickResult = { clicked ->
                val place = bitcoinPlaceOfPin(clicked.map { it.properties }, places)
                if (place != null) {
                    onSelect(place)
                    ClickResult.Consume
                } else {
                    ClickResult.Pass
                }
            }
            CircleLayer(
                id = BITCOIN_CLUSTERS_LAYER_ID,
                source = source,
                filter = feature.has("point_count"),
                radius = step(feature["point_count"].asNumber(), const(10.dp), 10 to const(13.dp), 100 to const(16.dp)),
                color = const(MapColors.Bitcoin),
                opacity = const(0.85f),
                strokeColor = const(Color.White),
                strokeWidth = const(2.dp),
                onClick = { clicked ->
                    val point = clicked.firstOrNull()?.geometry as? Point
                    if (point != null) {
                        onCluster(point.coordinates)
                        ClickResult.Consume
                    } else {
                        ClickResult.Pass
                    }
                },
            )
            PlaceDotLayer(
                id = BITCOIN_DOTS_LAYER_ID,
                source = source,
                maxZoom = layerMinZoom(BitcoinLayer.BADGE_MIN_ZOOM),
                filter = !feature.has("point_count"),
                color = MapColors.Bitcoin,
                onClick = onPlaceClick,
            )
            SymbolLayer(
                id = BITCOIN_PLACES_LAYER_ID,
                source = source,
                minZoom = layerMinZoom(BitcoinLayer.BADGE_MIN_ZOOM),
                filter = !feature.has("point_count"),
                iconImage = image(painter, BitcoinPinSize),
                iconAllowOverlap = const(true),
                // The map's own labels (the place's name among them) are placed as if the badges were not there.
                iconIgnorePlacement = const(true),
                onClick = onPlaceClick,
            )
        }
    }
    if (osmPlaces.isNotEmpty()) {
        BitcoinOsmPins(osmPlaces = osmPlaces, onSelect = onSelect, painter = painter)
    }
}

/**
 * The unclustered OpenStreetMap bitcoin dots ([BITCOIN_OSM_DOTS_LAYER_ID], from
 * [BitcoinLayer.MIN_OSM_ZOOM] below [BitcoinLayer.BADGE_MIN_ZOOM]) and badges ([BITCOIN_OSM_LAYER_ID],
 * from [BitcoinLayer.BADGE_MIN_ZOOM]) for places in kept regions and areas that BTC Map lacks.
 */
@Composable
fun BitcoinOsmPins(
    osmPlaces: List<BitcoinPlace>,
    onSelect: (BitcoinPlace) -> Unit,
    painter: Painter = rememberBitcoinPinPainter(),
) {
    if (osmPlaces.isEmpty()) return
    val features by produceState<FeatureCollection<Point, JsonObject>?>(null, osmPlaces) {
        value = withContext(Dispatchers.Default) { bitcoinPinFeatures(osmPlaces) }
    }
    features?.let { shown ->
        val source = rememberGeoJsonSource(GeoJsonData.Features(shown))
        val onPlaceClick: ClickEvent.(List<Feature<*, JsonObject?>>) -> ClickResult = { clicked ->
            val place = bitcoinPlaceOfPin(clicked.map { it.properties }, osmPlaces)
            if (place != null) {
                onSelect(place)
                ClickResult.Consume
            } else {
                ClickResult.Pass
            }
        }
        PlaceDotLayer(
            id = BITCOIN_OSM_DOTS_LAYER_ID,
            source = source,
            minZoom = layerMinZoom(BitcoinLayer.MIN_OSM_ZOOM),
            maxZoom = layerMinZoom(BitcoinLayer.BADGE_MIN_ZOOM),
            color = MapColors.Bitcoin,
            onClick = onPlaceClick,
        )
        SymbolLayer(
            id = BITCOIN_OSM_LAYER_ID,
            source = source,
            minZoom = layerMinZoom(BitcoinLayer.BADGE_MIN_ZOOM),
            iconImage = image(painter, BitcoinPinSize),
            iconAllowOverlap = const(true),
            iconIgnorePlacement = const(true),
            onClick = onPlaceClick,
        )
    }
}

@Composable
private fun rememberBitcoinPinPainter(): Painter = rememberVectorPainter(remember { bitcoinPinIcon() })

private fun bitcoinPinIcon(): ImageVector =
    ImageVector
        .Builder(name = "BitcoinPin", defaultWidth = 20.dp, defaultHeight = 20.dp, viewportWidth = 24f, viewportHeight = 24f)
        .addPath(
            PathParser().parsePathString(CIRCLE).toNodes(),
            fill = SolidColor(MapColors.Bitcoin),
            stroke = SolidColor(Color.White),
            strokeLineWidth = 2f,
        ).addGroup(
            // The glyph is drawn on Material Symbols' 960 grid, whose y runs from -960 to 0.
            scaleX = GLYPH_SCALE * 24f / 960f,
            scaleY = GLYPH_SCALE * 24f / 960f,
            translationX = 12f - 12f * GLYPH_SCALE,
            translationY = 12f - 12f * GLYPH_SCALE + 24f * GLYPH_SCALE,
        ).addPath(PathParser().parsePathString(BITCOIN_SIGN).toNodes(), fill = SolidColor(Color.White))
        .clearGroup()
        .build()
