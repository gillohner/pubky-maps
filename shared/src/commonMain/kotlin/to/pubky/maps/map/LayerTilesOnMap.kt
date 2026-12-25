package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.layers.Anchor
import org.maplibre.compose.layers.HillshadeLayer
import org.maplibre.compose.layers.RasterLayer
import org.maplibre.compose.sources.RasterDemEncoding
import org.maplibre.compose.sources.rememberRasterDemTileSource
import org.maplibre.compose.sources.rememberRasterTileSource
import org.maplibre.spatialk.geojson.BoundingBox
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapType
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.satelliteLayersToDraw
import to.pubky.maps.place.GeoBox
import to.pubky.maps.ui.MapColors
import kotlin.time.Duration.Companion.milliseconds

/** Every tile list of the Layers panel serves 256 px tiles, or tiles MapLibre reads at any size (a DEM). */
private const val TILE_SIZE = 256

/** AWS' Terrarium tiles end at zoom 15; MapLibre shades their hills larger beyond it. */
private const val TERRAIN_MAX_ZOOM = 15

/** Prefix of the raster and hillshade layers [MapTypeTiles] and [DetailTiles] add to the map. */
internal const val TILE_LAYER_PREFIX = "layers-"

/** Waymarked Trails and OpenRailwayMap draw to zoom 18 (their pages' zoom range). */
private const val OVERLAY_MAX_ZOOM = 18

/** How long a new tile of a layer takes to fade in; none with animations removed. */
private val TILE_FADE = 300.milliseconds

/**
 * The tiles of the map type [type] from [server]: Terrain draws under the base map's [labels]
 * layer, while Satellite draws the global base layer ([server]) plus any national aerial layers in
 * [satelliteServers] under [satelliteAnchor] (the lowest kept overlay layer of the hybrid style,
 * above all hidden fills, buildings and land cover).
 */
@Composable
internal fun MapTypeTiles(
    type: MapType,
    server: ServerEntry,
    labels: String?,
    satelliteAnchor: String? = null,
    satelliteServers: List<ServerEntry> = listOf(server),
    satelliteViewBoxes: List<GeoBox>? = null,
    satelliteIncludeRegional: Boolean = true,
    reducedMotion: Boolean,
) {
    val anchor = if (type == MapType.Satellite) satelliteAnchor else labels
    UnderLabels(anchor) {
        when (type) {
            // The base map alone: nothing to add.
            MapType.Default -> {}

            MapType.Terrain -> {
                key(type, server.url) {
                    val dem =
                        rememberRasterDemTileSource(
                            tiles = listOf(server.url),
                            tileSize = TILE_SIZE,
                            encoding = RasterDemEncoding.Terrarium,
                        ) { maxZoom = TERRAIN_MAX_ZOOM }
                    HillshadeLayer(
                        id = "${TILE_LAYER_PREFIX}terrain",
                        source = dem,
                        shadowColor = const(MapColors.HillShadow),
                        highlightColor = const(MapColors.HillHighlight),
                        accentColor = const(MapColors.HillShadow),
                        exaggeration = const(0.5f),
                    )
                }
            }

            MapType.Satellite -> {
                val drawn =
                    satelliteLayersToDraw(
                        satelliteServers,
                        server,
                        viewBoxes = satelliteViewBoxes,
                        includeRegional = satelliteIncludeRegional,
                    )
                for (layer in drawn) {
                    key(layer.idSuffix, layer.url, layer.minZoom, layer.maxZoom, layer.boundingBox) {
                        val imagery =
                            rememberRasterTileSource(listOf(layer.url), TILE_SIZE) {
                                minZoom = layer.minZoom
                                maxZoom = layer.maxZoom
                                layer.boundingBox?.let { box ->
                                    boundingBox = BoundingBox(box.west, box.south, box.east, box.north)
                                }
                            }
                        RasterLayer(
                            id = "$TILE_LAYER_PREFIX${layer.idSuffix}",
                            source = imagery,
                            fadeDuration = const(if (reducedMotion) 0.milliseconds else TILE_FADE),
                        )
                    }
                }
            }
        }
    }
}

/** The overlay of [detail] from [server]'s tiles, over the base map and the map type, under its [labels]. */
@Composable
internal fun DetailTiles(
    detail: MapDetail,
    server: ServerEntry,
    labels: String?,
    reducedMotion: Boolean,
) {
    UnderLabels(labels) {
        key(detail, server.url) {
            val tiles = rememberRasterTileSource(listOf(server.url), TILE_SIZE) { maxZoom = OVERLAY_MAX_ZOOM }
            RasterLayer(
                id = "$TILE_LAYER_PREFIX${detail.key}",
                source = tiles,
                opacity = const(0.9f),
                fadeDuration = const(if (reducedMotion) 0.milliseconds else TILE_FADE),
            )
        }
    }
}

@Composable
private fun UnderLabels(
    labels: String?,
    content: @Composable () -> Unit,
) {
    // Keyed: another style has its labels in another layer.
    key(labels) {
        if (labels != null) Anchor.Below(labels) { content() } else content()
    }
}
