package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalDensity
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
import to.pubky.maps.config.Service
import to.pubky.maps.config.effectiveTileSpec
import to.pubky.maps.config.satelliteLayersToDraw
import to.pubky.maps.place.GeoBox
import to.pubky.maps.ui.MapColors
import kotlin.time.Duration.Companion.milliseconds

/** Prefix of the raster and hillshade layers [MapTypeTiles] and [DetailTiles] add to the map. */
internal const val TILE_LAYER_PREFIX = "layers-"

/** How long a new tile of a layer takes to fade in; none with animations removed. */
private val TILE_FADE = 300.milliseconds

/**
 * The tiles of the map type [type] from [server]: Terrain draws under [overlayAnchor] (above every
 * fill, building, road, and bridge of the base map and under the labels after it), while
 * Satellite draws the global base layer ([server]) plus any national aerial layers in
 * [satelliteServers] under [satelliteAnchor] (the lowest kept overlay layer of the hybrid style,
 * above all hidden fills, buildings and land cover).
 */
@Composable
internal fun MapTypeTiles(
    type: MapType,
    server: ServerEntry,
    overlayAnchor: String?,
    satelliteAnchor: String? = null,
    satelliteServers: List<ServerEntry> = listOf(server),
    satelliteViewBoxes: List<GeoBox>? = null,
    satelliteIncludeRegional: Boolean = true,
    reducedMotion: Boolean,
) {
    val anchor = if (type == MapType.Satellite) satelliteAnchor else overlayAnchor
    val density = LocalDensity.current.density
    UnderAnchor(anchor) {
        when (type) {
            // The base map alone: nothing to add.
            MapType.Default -> {}

            MapType.Terrain -> {
                val spec = effectiveTileSpec(Service.Terrain, server)
                val tileSize = spec.declaredTileSize(density)
                key(type, server.url, tileSize, spec.minZoom, spec.maxZoom) {
                    val dem =
                        rememberRasterDemTileSource(
                            tiles = listOf(server.url),
                            tileSize = tileSize,
                            encoding = RasterDemEncoding.Terrarium,
                        ) {
                            minZoom = spec.minZoom
                            maxZoom = spec.maxZoom
                        }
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
                    val tileSize = layer.declaredTileSize(density)
                    key(layer.idSuffix, layer.url, tileSize, layer.minZoom, layer.maxZoom, layer.boundingBox) {
                        val imagery =
                            rememberRasterTileSource(listOf(layer.url), tileSize) {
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

/** The overlay of [detail] from [server]'s tiles, over the base map and the map type, under [overlayAnchor]. */
@Composable
internal fun DetailTiles(
    detail: MapDetail,
    server: ServerEntry,
    overlayAnchor: String?,
    reducedMotion: Boolean,
) {
    val service = detail.service ?: return
    val density = LocalDensity.current.density
    val spec = effectiveTileSpec(service, server)
    val tileSize = spec.declaredTileSize(density)
    UnderAnchor(overlayAnchor) {
        key(detail, server.url, tileSize, spec.minZoom, spec.maxZoom) {
            val tiles =
                rememberRasterTileSource(listOf(server.url), tileSize) {
                    minZoom = spec.minZoom
                    maxZoom = spec.maxZoom
                }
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
private fun UnderAnchor(
    anchor: String?,
    content: @Composable () -> Unit,
) {
    // Keyed: another style has its overlay anchor in another layer.
    key(anchor) {
        if (anchor != null) Anchor.Below(anchor) { content() } else content()
    }
}
