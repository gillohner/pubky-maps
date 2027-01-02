package to.pubky.maps.map

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.dsl.image
import org.maplibre.compose.expressions.dsl.interpolate
import org.maplibre.compose.expressions.dsl.linear
import org.maplibre.compose.expressions.dsl.zoom
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.layers.Anchor
import org.maplibre.compose.layers.FillLayer
import org.maplibre.compose.layers.SymbolLayer
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Polygon
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerUrl
import to.pubky.maps.config.Service
import to.pubky.maps.config.TemperatureUnit
import to.pubky.maps.config.formatDistanceIn
import to.pubky.maps.config.formatRainIn
import to.pubky.maps.config.formatTemperatureIn
import to.pubky.maps.config.layerMinZoom
import to.pubky.maps.config.reaches
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.CellRegionLookup
import to.pubky.maps.place.ForagingCell
import to.pubky.maps.place.ForagingFindArea
import to.pubky.maps.place.ForagingFindCell
import to.pubky.maps.place.ForagingFindLayer
import to.pubky.maps.place.ForagingForecast
import to.pubky.maps.place.ForagingForest
import to.pubky.maps.place.ForagingForestLayer
import to.pubky.maps.place.ForagingLayer
import to.pubky.maps.place.ForagingRating
import to.pubky.maps.place.ForagingRuleStatus
import to.pubky.maps.place.ForagingSpecies
import to.pubky.maps.place.ForestSummary
import to.pubky.maps.place.ForestType
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.SpeciesForecast
import to.pubky.maps.place.foragingCellOf
import to.pubky.maps.place.foragingRuleFor
import to.pubky.maps.place.formatForagingPoint
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.ECO_GLYPH
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.FOREST_GLYPH
import to.pubky.maps.ui.ListRow
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.NoteWithAction
import to.pubky.maps.ui.RowEnd
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.TAG_GLYPH
import to.pubky.maps.ui.currentDistanceUnit
import to.pubky.maps.ui.currentTemperatureUnit
import to.pubky.maps.ui.isAppHighContrast
import to.pubky.maps.ui.keepUnitSpaces
import to.pubky.maps.ui.pillShape
import to.pubky.maps.ui.rememberSafeLinkOpener
import kotlin.time.Clock
import kotlin.time.Instant

private const val RATING = "rating"
private const val LEAF_TYPE = "leaf_type"
private const val HEAT_OPACITY_LOW = 0.14f
private const val HEAT_OPACITY_FAIR = 0.18f
private const val HEAT_OPACITY_GOOD = 0.22f
private const val HEAT_OPACITY_PEAK = 0.26f
private const val HEAT_FADE_START_ZOOM = 12f
private const val HEAT_MAX_ZOOM = 13f

private val ForagingBadgeSize = DpSize(24.dp, 24.dp)
private val ForestBadgeSize = DpSize(20.dp, 20.dp)
private val FindBadgeSize = DpSize(22.dp, 22.dp)

const val FORAGING_PICKER_DOT_TAG = "foraging-picker-dot"
internal const val FORAGING_MUTED_SPECIES_ALPHA = 0.82f

/** The muted species' alpha in the higher-contrast colours: still muted, and its text at 7:1 there (ThemeContrastTest). */
internal const val FORAGING_MUTED_SPECIES_ALPHA_HIGH_CONTRAST = 0.88f
internal const val FORAGING_DISCLAIMER = "Forecast, not a guarantee. Never eat any wild mushroom unless you are certain of its identity."
internal const val FORAGING_LOCAL_RULES = "Check local picking rules (closed days, daily limits, and protected areas)."

/**
 * About how far across one forecast area (a 0.1° cell) is, in the distance unit of Settings, its
 * number held to its unit so large text never leaves "11" alone at a line's end.
 */
internal fun foragingForecastAreaSize(unit: DistanceUnit): String = keepUnitSpaces(formatDistanceIn(11_000.0, unit))

/** About how far across one area of Pubky finds (a 0.01° cell) is, as [foragingForecastAreaSize]. */
internal fun foragingFindAreaSize(unit: DistanceUnit): String = keepUnitSpaces(formatDistanceIn(1_000.0, unit))

/** Under the local picking rules: which point of the forecast area they were looked up for. */
internal fun foragingRulesAreaNote(unit: DistanceUnit): String =
    "These rules are for the middle of the surrounding forecast area (about ${foragingForecastAreaSize(unit)} across); " +
        "another canton or country may start inside it."

/**
 * The line over the Nature sheet's finds: how many finds in how many areas of about 1 km, and that
 * this layer shows none at its exact spot ("its exact spot" for one find, "their exact spots" for more).
 */
internal fun foragingFindsSummary(
    finds: Int,
    areas: Int,
    unit: DistanceUnit,
): String {
    val findWord = if (finds == 1) "find" else "finds"
    val areaWord = if (areas == 1) "area" else "areas"
    val spot = if (finds == 1) "not its exact spot" else "not their exact spots"
    return "$finds $findWord in $areas $areaWord of about ${foragingFindAreaSize(unit)}, $spot"
}

/** What the sheet and the picker say about an area of finds: its size, and that this layer shows no find at its exact spot. */
internal fun foragingFindAreaNote(unit: DistanceUnit): String =
    "An area about ${foragingFindAreaSize(unit)} across, not a find's exact spot"

/**
 * The forecast's weather for the sheet: rain in the length unit of Settings (inches with miles and feet),
 * temperatures in the phone's [temperature] unit, each number held to its unit at large text.
 */
internal fun foragingWeatherLine(
    forecast: ForagingForecast,
    distance: DistanceUnit,
    temperature: TemperatureUnit,
): String =
    "Rain in the last 14 days: ${formatRainIn(forecast.rain14dMm, distance)}, " +
        "${formatRainIn(forecast.rainRecent5dMm, distance)} of it in the last 5 days · " +
        "Last 7 days: average ${formatTemperatureIn(forecast.tempMean7dC, temperature)}, " +
        "low ${formatTemperatureIn(forecast.tempMin7dC, temperature)}"

/** Polygon heat cells for [forecasts], one 0.1° rectangle per cell. */
internal fun foragingHeatFeatures(forecasts: List<ForagingForecast>): FeatureCollection<Polygon, JsonObject> =
    FeatureCollection(
        forecasts.map { forecast ->
            val box = forecast.cell.box
            Feature(
                geometry =
                    Polygon(
                        listOf(
                            listOf(
                                Position(longitude = box.west, latitude = box.south),
                                Position(longitude = box.east, latitude = box.south),
                                Position(longitude = box.east, latitude = box.north),
                                Position(longitude = box.west, latitude = box.north),
                                Position(longitude = box.west, latitude = box.south),
                            ),
                        ),
                    ),
                properties =
                    JsonObject(
                        mapOf(
                            tapKeyProperty(forecast.cell.key),
                            RATING to JsonPrimitive(forecast.rating.name),
                        ),
                    ),
            )
        },
    )

/** Centre points for [forecasts], tapped to inspect the cell's 14-day weather and season breakdown. */
internal fun foragingBadgeFeatures(forecasts: List<ForagingForecast>): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        forecasts.map { forecast ->
            Feature(
                geometry = Point(Position(longitude = forecast.cell.centerLon, latitude = forecast.cell.centerLat)),
                properties =
                    JsonObject(
                        mapOf(
                            tapKeyProperty(forecast.cell.key),
                            RATING to JsonPrimitive(forecast.rating.name),
                        ),
                    ),
            )
        },
    )

/** The cell forecast tapped by [properties] ([foragingBadgeFeatures]). */
internal fun foragingForecastOfPin(
    properties: List<JsonObject?>,
    forecasts: List<ForagingForecast>,
): ForagingForecast? = tappedItem(properties, forecasts) { it.cell.key }

/** Woodland points for [forests], each carrying its OSM element link and [ForestType] name. */
internal fun foragingForestFeatures(forests: List<ForagingForest>): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        forests.map { forest ->
            Feature(
                geometry = Point(Position(longitude = forest.lon, latitude = forest.lat)),
                properties =
                    JsonObject(
                        mapOf(
                            tapKeyProperty(forest.osm.url),
                            LEAF_TYPE to JsonPrimitive(forest.leafType.name),
                        ),
                    ),
            )
        },
    )

/** The tagged forest tapped by [properties] ([foragingForestFeatures]). */
internal fun foragingForestOfPin(
    properties: List<JsonObject?>,
    forests: List<ForagingForest>,
): ForagingForest? = tappedItem(properties, forests) { it.osm.url }

/** 0.01° grid squares for S2 Pubky foraging finds (~1 km cells, never exact spots). */
internal fun foragingFindCellFeatures(areas: List<ForagingFindArea>): FeatureCollection<Polygon, JsonObject> =
    FeatureCollection(
        areas.map { area ->
            val box = area.cell.box
            Feature(
                geometry =
                    Polygon(
                        listOf(
                            listOf(
                                Position(longitude = box.west, latitude = box.south),
                                Position(longitude = box.east, latitude = box.south),
                                Position(longitude = box.east, latitude = box.north),
                                Position(longitude = box.west, latitude = box.north),
                                Position(longitude = box.west, latitude = box.south),
                            ),
                        ),
                    ),
                properties = JsonObject(mapOf(tapKeyProperty(area.cell.key))),
            )
        },
    )

/** Centre points for S2 Pubky foraging find grid cells, tapped to inspect or open the cell. */
internal fun foragingFindBadgeFeatures(areas: List<ForagingFindArea>): FeatureCollection<Point, JsonObject> =
    FeatureCollection(
        areas.map { area ->
            Feature(
                geometry = Point(Position(longitude = area.cell.centerLon, latitude = area.cell.centerLat)),
                properties = JsonObject(mapOf(tapKeyProperty(area.cell.key))),
            )
        },
    )

/** The S2 foraging find cell tapped by [properties] ([foragingFindBadgeFeatures]). */
internal fun foragingFindOfPin(
    properties: List<JsonObject?>,
    areas: List<ForagingFindArea>,
): ForagingFindArea? = tappedItem(properties, areas) { it.cell.key }

/** Fill color and badge glyph color for [ForestType]. */
internal fun ForestType.colors(): Pair<Color, Color> =
    when (this) {
        ForestType.Broadleaved -> MapColors.ForestBroadleaved to Color.White
        ForestType.Needleleaved -> MapColors.ForestNeedleleaved to Color.White
        ForestType.Mixed -> MapColors.ForestMixed to Color.White
    }

/** Fill color and badge glyph color for [ForagingRating]. */
internal fun ForagingRating.colors(): Pair<Color, Color> =
    when (this) {
        ForagingRating.Low -> MapColors.ForagingLow to MapColors.ForagingDarkGlyph
        ForagingRating.Fair -> MapColors.ForagingFair to MapColors.ForagingDarkGlyph
        ForagingRating.Good -> MapColors.ForagingGood to Color.White
        ForagingRating.Peak -> MapColors.ForagingPeak to Color.White
    }

private fun ForagingRating.heatOpacity(): Float =
    when (this) {
        ForagingRating.Low -> HEAT_OPACITY_LOW
        ForagingRating.Fair -> HEAT_OPACITY_FAIR
        ForagingRating.Good -> HEAT_OPACITY_GOOD
        ForagingRating.Peak -> HEAT_OPACITY_PEAK
    }

/**
 * The Foraging layer on the map: a tinted 0.1° heat overlay under street names ([under]) and a
 * tappable forest badge at each cell's centre. Tapping a badge opens [onSelect]; tapping anywhere
 * else falls through to points of interest and the map.
 */
@Composable
fun ForagingPins(
    forecasts: List<ForagingForecast>,
    under: String?,
    onSelect: (ForagingForecast) -> Unit,
) {
    if (under != null) {
        key(under) { Anchor.Below(under) { ForagingMapLayers(forecasts, onSelect) } }
    } else {
        ForagingMapLayers(forecasts, onSelect)
    }
}

@Composable
private fun ForagingMapLayers(
    forecasts: List<ForagingForecast>,
    onSelect: (ForagingForecast) -> Unit,
) {
    val heatSource = rememberGeoJsonSource(GeoJsonData.Features(remember(forecasts) { foragingHeatFeatures(forecasts) }))
    val badgeSource = rememberGeoJsonSource(GeoJsonData.Features(remember(forecasts) { foragingBadgeFeatures(forecasts) }))
    val minZoom = layerMinZoom(ForagingLayer.MIN_ZOOM)

    for (rating in ForagingRating.entries) {
        val (fillColor, _) = rating.colors()
        key("heat-${rating.name}") {
            FillLayer(
                id = "${APP_LAYER_PREFIX}foraging-heat-${rating.name.lowercase()}",
                source = heatSource,
                minZoom = minZoom,
                maxZoom = HEAT_MAX_ZOOM,
                filter = feature[RATING].asString() eq const(rating.name),
                color = const(fillColor),
                opacity =
                    interpolate(
                        linear(),
                        zoom(),
                        HEAT_FADE_START_ZOOM to const(rating.heatOpacity()),
                        HEAT_MAX_ZOOM to const(0f),
                    ),
                outlineColor = const(MapColors.ForagingLayer),
            )
        }
    }

    for (rating in ForagingRating.entries) {
        key("badge-${rating.name}") {
            val painter = rememberVectorPainter(remember(rating) { foragingBadge(rating) })
            SymbolLayer(
                id = "${APP_LAYER_PREFIX}foraging-badge-${rating.name.lowercase()}",
                source = badgeSource,
                minZoom = minZoom,
                filter = feature[RATING].asString() eq const(rating.name),
                iconImage = image(painter, ForagingBadgeSize),
                iconAllowOverlap = const(true),
                iconIgnorePlacement = const(true),
                hitPadding = 8.dp,
                onClick = { clicked ->
                    val picked = foragingForecastOfPin(clicked.map { it.properties }, forecasts)
                    if (picked != null) {
                        onSelect(picked)
                        ClickResult.Consume
                    } else {
                        ClickResult.Pass
                    }
                },
            )
        }
    }
}

private fun foragingBadge(rating: ForagingRating): ImageVector {
    val (fill, glyph) = rating.colors()
    return circleGlyphBadge("Foraging${rating.name}", fill, glyph, FOREST_GLYPH)
}

/**
 * Draws woodland leaf-type badges ([ForestType]) from [ForagingForestLayer.MIN_ZOOM] under street
 * names ([under]). Badges yield to each other and to street names where crowded.
 */
@Composable
fun ForagingForestPins(
    forests: List<ForagingForest>,
    under: String?,
    onSelect: (ForagingForest) -> Unit,
) {
    if (under != null) {
        key(under) { Anchor.Below(under) { ForagingForestLayers(forests, onSelect) } }
    } else {
        ForagingForestLayers(forests, onSelect)
    }
}

@Composable
private fun ForagingForestLayers(
    forests: List<ForagingForest>,
    onSelect: (ForagingForest) -> Unit,
) {
    val source = rememberGeoJsonSource(GeoJsonData.Features(remember(forests) { foragingForestFeatures(forests) }))
    val minZoom = layerMinZoom(ForagingForestLayer.MIN_ZOOM)
    for (type in ForestType.entries) {
        key("forest-${type.name}") {
            val painter = rememberVectorPainter(remember(type) { forestBadge(type) })
            SymbolLayer(
                id = "${APP_LAYER_PREFIX}foraging-forest-${type.name.lowercase()}",
                source = source,
                minZoom = minZoom,
                filter = feature[LEAF_TYPE].asString() eq const(type.name),
                iconImage = image(painter, ForestBadgeSize),
                iconAllowOverlap = const(false),
                iconIgnorePlacement = const(false),
                onClick = { clicked ->
                    val picked = foragingForestOfPin(clicked.map { it.properties }, forests)
                    if (picked != null) {
                        onSelect(picked)
                        ClickResult.Consume
                    } else {
                        ClickResult.Pass
                    }
                },
            )
        }
    }
}

private fun forestBadge(type: ForestType): ImageVector {
    val (fill, _) = type.colors()
    val glyph = if (type == ForestType.Broadleaved) ECO_GLYPH else FOREST_GLYPH
    return circleGlyphBadge("ForagingForest${type.name}", fill, Color.White, glyph)
}

/**
 * Draws S2 Pubky foraging find grid cells (`0.01°` ~1 km boxes and centre badges) from
 * [ForagingFindLayer.MIN_ZOOM] under street names ([under]). Exact spots are never drawn.
 */
@Composable
fun ForagingFindPins(
    finds: List<ForagingFindArea>,
    under: String?,
    onSelect: (ForagingFindArea) -> Unit,
) {
    if (under != null) {
        key(under) { Anchor.Below(under) { ForagingFindLayers(finds, onSelect) } }
    } else {
        ForagingFindLayers(finds, onSelect)
    }
}

@Composable
private fun ForagingFindLayers(
    finds: List<ForagingFindArea>,
    onSelect: (ForagingFindArea) -> Unit,
) {
    val boxSource = rememberGeoJsonSource(GeoJsonData.Features(remember(finds) { foragingFindCellFeatures(finds) }))
    val badgeSource = rememberGeoJsonSource(GeoJsonData.Features(remember(finds) { foragingFindBadgeFeatures(finds) }))
    val minZoom = layerMinZoom(ForagingFindLayer.MIN_ZOOM)
    FillLayer(
        id = "${APP_LAYER_PREFIX}foraging-find-cells",
        source = boxSource,
        minZoom = minZoom,
        color = const(MapColors.ForagingFind),
        opacity = const(0.16f),
        outlineColor = const(MapColors.ForagingFind),
    )
    val painter = rememberVectorPainter(remember { circleGlyphBadge("ForagingFind", MapColors.ForagingFind, Color.White, TAG_GLYPH) })
    SymbolLayer(
        id = "${APP_LAYER_PREFIX}foraging-find-badges",
        source = badgeSource,
        minZoom = minZoom,
        iconImage = image(painter, FindBadgeSize),
        iconAllowOverlap = const(true),
        iconIgnorePlacement = const(false),
        hitPadding = 8.dp,
        onClick = { clicked ->
            val picked = foragingFindOfPin(clicked.map { it.properties }, finds)
            if (picked != null) {
                onSelect(picked)
                ClickResult.Consume
            } else {
                ClickResult.Pass
            }
        },
    )
}

/** Highlights the single 0.01° square currently centred under the foraging grid picker. */
@Composable
internal fun ForagingFindPickerPin(
    cell: ForagingFindCell,
    under: String?,
) {
    val features = remember(cell) { foragingFindCellFeatures(listOf(ForagingFindArea(cell, count = 0))) }
    if (under != null) {
        key(under) {
            Anchor.Below(under) {
                ForagingPickerSquareLayer(features)
            }
        }
    } else {
        ForagingPickerSquareLayer(features)
    }
}

@Composable
private fun ForagingPickerSquareLayer(features: FeatureCollection<Polygon, JsonObject>) {
    val source = rememberGeoJsonSource(GeoJsonData.Features(features))
    FillLayer(
        id = "${APP_LAYER_PREFIX}foraging-picker-cell",
        source = source,
        color = const(MapColors.ForagingFind),
        opacity = const(0.28f),
        outlineColor = const(MapColors.ForagingFind),
    )
}

/** UI state for picking which 0.01° (~1 km) grid square to share a foraging find in. */
data class ForagingGridPickerUi(
    val cell: ForagingFindCell,
    val region: CellRegionLookup?,
    val mushroomPickingBans: Boolean,
    val now: Instant? = null,
    val onShareHere: () -> Unit,
    val onCancel: () -> Unit,
)

/**
 * Map overlay for picking a 0.01° (~1 km) foraging square by panning the map: shows a centre mark,
 * the snapped `geo:` grid coordinates, local picking rules evaluated for the picked square, and
 * "Share here" (disabled when local rules close picking for the picked square).
 */
@Composable
internal fun ForagingGridPickerOverlay(
    picker: ForagingGridPickerUi,
    attribution: List<AttributionLink>,
    onOpenMapData: () -> Unit,
    onOpenMushroomPickingBans: () -> Unit = {},
    snackbars: @Composable () -> Unit = {},
) {
    SystemBack { picker.onCancel() }
    val evaluatedAt = remember(picker.cell, picker.now) { picker.now ?: Clock.System.now() }
    val rule = (picker.region as? CellRegionLookup.Ready)?.region?.let(::foragingRuleFor)
    val status = rule?.statusAt(evaluatedAt)
    val closedStatus = status as? ForagingRuleStatus.Closed
    val closedEnforced = picker.mushroomPickingBans && closedStatus != null
    val ruleNote =
        when (picker.region) {
            CellRegionLookup.Loading -> {
                "Checking local picking rules…"
            }

            is CellRegionLookup.Ready -> {
                when {
                    closedStatus != null && picker.mushroomPickingBans -> {
                        "${rule.regionLabel} · ${closedStatus.bannerTitle}. Sharing is paused here."
                    }

                    closedStatus != null -> {
                        "${rule.regionLabel} · ${closedStatus.reason}"
                    }

                    rule != null && status is ForagingRuleStatus.Open -> {
                        "${rule.regionLabel} · ${status.label}"
                    }

                    rule != null -> {
                        rule.regionLabel
                    }

                    else -> {
                        picker.region.region
                            ?.country
                            ?.let { "$it · $FORAGING_LOCAL_RULES" } ?: FORAGING_LOCAL_RULES
                    }
                }
            }

            CellRegionLookup.Unavailable, null -> {
                FORAGING_LOCAL_RULES
            }
        }
    Box(Modifier.fillMaxSize()) {
        // Drawn at the full-screen map's centre so the dot matches mapState.cameraPosition.center
        // sampled for ForagingFindPickerPin and Share here.
        Box(
            Modifier
                .align(Alignment.Center)
                .size(16.dp)
                .testTag(FORAGING_PICKER_DOT_TAG)
                .background(MapColors.ForagingFind, CircleShape)
                .border(2.dp, Color.White, CircleShape),
        )
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(MapControlMargin),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth().heightIn(min = TopControlSize),
                shape = pillShape(TopControlSize),
                color = MapSurfaces.control,
                border = MapSurfaces.edge,
                shadowElevation = Elevation.raised,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = picker.onCancel) { Icon(AppIcons.Close, contentDescription = "Cancel") }
                    Text(
                        "Move the map to pick an area",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f).padding(end = Space.lg, top = Space.xs, bottom = Space.xs).semantics { heading() },
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            Surface(
                modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = MapSurfaces.control,
                border = MapSurfaces.edge,
                shadowElevation = Elevation.raised,
            ) {
                Column(Modifier.padding(start = Space.lg, end = Space.lg, top = Space.lg, bottom = Space.sm)) {
                    Text(
                        "Foraging area · ${foragingPointTitle(picker.cell.centerLat, picker.cell.centerLon)}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        foragingFindAreaNote(currentDistanceUnit),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = Space.xs),
                    )
                    Text(
                        ruleNote,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (closedEnforced) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = Space.xs),
                    )
                    if (closedStatus != null && !picker.mushroomPickingBans) {
                        NoteWithAction(
                            note = {
                                Text(
                                    foragingBanOverrideText(closedStatus),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(end = Space.sm),
                                )
                            },
                            action = {
                                TextButton(onClick = onOpenMushroomPickingBans) {
                                    Text("Change")
                                }
                            },
                            modifier = Modifier.fillMaxWidth().padding(top = Space.xs),
                        )
                    }
                    FlowRow(
                        Modifier.fillMaxWidth().padding(top = Space.sm),
                        horizontalArrangement = Arrangement.spacedBy(Space.sm, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(Space.xs),
                    ) {
                        TextButton(onClick = picker.onCancel) { Text("Cancel") }
                        Button(onClick = picker.onShareHere, enabled = !closedEnforced) { Text("Share here") }
                    }
                }
            }
            CreditsChip(attribution, onClick = onOpenMapData, modifier = Modifier.align(Alignment.Start).padding(top = Space.sm))
        }
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)),
        ) { snackbars() }
    }
}

/** Formats a cell's centroid coordinates concisely, e.g. `47.35° N, 8.55° E`. */
internal fun foragingCellTitle(forecast: ForagingForecast): String = foragingPointTitle(forecast.cell.centerLat, forecast.cell.centerLon)

internal fun foragingPointTitle(
    lat: Double,
    lon: Double,
): String = formatForagingPoint(lat, lon)

/** Preserves an open [ForagingForecast] across Android configuration changes and process death. */
internal val ForagingForecastSaver: Saver<ForagingForecast?, Any> =
    listSaver(
        save = { value ->
            if (value == null) {
                emptyList()
            } else {
                buildList {
                    add(value.cell.latTenths)
                    add(value.cell.lonTenths)
                    add(value.score)
                    add(value.rating.ordinal)
                    add(value.rain14dMm)
                    add(value.rainRecent5dMm)
                    add(value.tempMean7dC)
                    add(value.tempMin7dC)
                    add(value.fetchedAt)
                    add(value.inSeason.size)
                    for (item in value.inSeason) {
                        add(item.species.ordinal)
                        add(item.score)
                        add(item.rating.ordinal)
                    }
                }
            }
        },
        restore = { list ->
            if (list.size < 10) {
                null
            } else {
                var i = 0
                val latTenths = (list[i++] as? Int)?.takeIf { it in -900..899 } ?: return@listSaver null
                val lonTenths = (list[i++] as? Int)?.takeIf { it in -1800..1799 } ?: return@listSaver null
                val score = (list[i++] as? Int)?.takeIf { it in 0..100 } ?: return@listSaver null
                val rating = (list[i++] as? Int)?.let { ForagingRating.entries.getOrNull(it) } ?: return@listSaver null
                val rain14dMm = (list[i++] as? Double)?.takeIf { it.isFinite() && it >= 0.0 } ?: return@listSaver null
                val rainRecent5dMm = (list[i++] as? Double)?.takeIf { it.isFinite() && it >= 0.0 } ?: return@listSaver null
                val tempMean7dC = (list[i++] as? Double)?.takeIf { it.isFinite() } ?: return@listSaver null
                val tempMin7dC = (list[i++] as? Double)?.takeIf { it.isFinite() } ?: return@listSaver null
                val fetchedAt = list[i++] as? Long ?: return@listSaver null
                val speciesCount = (list[i++] as? Int)?.takeIf { it >= 0 && it <= (list.size - i) / 3 } ?: return@listSaver null
                val inSeason =
                    List(speciesCount) {
                        val species = (list[i++] as? Int)?.let { ForagingSpecies.entries.getOrNull(it) } ?: return@listSaver null
                        val speciesScore = (list[i++] as? Int)?.takeIf { it in 0..100 } ?: return@listSaver null
                        val speciesRating = (list[i++] as? Int)?.let { ForagingRating.entries.getOrNull(it) } ?: return@listSaver null
                        SpeciesForecast(species, speciesScore, speciesRating)
                    }
                ForagingForecast(
                    cell = ForagingCell(latTenths, lonTenths),
                    score = score,
                    rating = rating,
                    rain14dMm = rain14dMm,
                    rainRecent5dMm = rainRecent5dMm,
                    tempMean7dC = tempMean7dC,
                    tempMin7dC = tempMin7dC,
                    inSeason = inSeason,
                    fetchedAt = fetchedAt,
                )
            }
        },
    )

/** Preserves an open [ForagingForest] across Android configuration changes and process death. */
internal val ForagingForestSaver: Saver<ForagingForest?, Any> =
    listSaver(
        save = { value ->
            if (value == null) {
                emptyList()
            } else {
                listOf(
                    value.osm.type.ordinal,
                    value.osm.id,
                    value.lat,
                    value.lon,
                    value.name,
                    value.leafType.ordinal,
                )
            }
        },
        restore = { list ->
            if (list.size < 6) {
                null
            } else {
                val osmType = (list[0] as? Int)?.let { OsmType.entries.getOrNull(it) } ?: return@listSaver null
                val osmId = (list[1] as? Long)?.takeIf { it > 0L } ?: return@listSaver null
                val lat = list[2] as? Double ?: return@listSaver null
                val lon = list[3] as? Double ?: return@listSaver null
                val point = geoPointOrNull(lat, lon) ?: return@listSaver null
                val name = if (list[4] == null) null else (list[4] as? String ?: return@listSaver null)
                val leafType = (list[5] as? Int)?.let { ForestType.entries.getOrNull(it) } ?: return@listSaver null
                ForagingForest(OsmId(osmType, osmId), point.lat, point.lon, name, leafType)
            }
        },
    )

/** Preserves an open [ForagingFindArea] across Android configuration changes and process death. */
internal val ForagingFindAreaSaver: Saver<ForagingFindArea?, Any> =
    listSaver(
        save = { value ->
            if (value == null) {
                emptyList()
            } else {
                buildList {
                    add(value.cell.latHundredths)
                    add(value.cell.lonHundredths)
                    add(value.count)
                    add(value.speciesHints.size)
                    addAll(value.speciesHints)
                }
            }
        },
        restore = { list ->
            if (list.size < 4) {
                null
            } else {
                var i = 0
                val latHundredths = (list[i++] as? Int)?.takeIf { it in -9000..9000 } ?: return@listSaver null
                val lonHundredths = (list[i++] as? Int)?.takeIf { it in -18000..18000 } ?: return@listSaver null
                val count = (list[i++] as? Int)?.takeIf { it >= 0 } ?: return@listSaver null
                val hintCount = (list[i++] as? Int)?.takeIf { it in 0..(list.size - i) } ?: return@listSaver null
                val hints = List(hintCount) { list[i++] as? String ?: return@listSaver null }
                ForagingFindArea(ForagingFindCell(latHundredths, lonHundredths), count, hints)
            }
        },
    )

internal fun foragingAttributionHost(url: String): String = ServerUrl.hostOf(url) ?: url

internal fun foragingPillScore(
    forecast: ForagingForecast,
    forest: ForagingForest?,
): Pair<ForagingRating, Int>? {
    if (forest == null) return forecast.rating to forecast.score
    val best =
        forecast.inSeason
            .filter { it.species.matchesForest(forest.leafType) }
            .maxByOrNull { it.score }
            ?: return null
    return best.rating to best.score
}

internal data class ForagingSheetSpeciesRow(
    val species: ForagingSpecies,
    val score: Int?,
    val rating: ForagingRating?,
)

/** Evaluated header & body fields shared between [ForagingForecastPanel] and the Nature theme sheet. */
internal data class ForagingForecastDisplay(
    val active: ForagingForecast?,
    val activeForest: ForagingForest?,
    val activeFind: ForagingFindArea?,
    val evaluatedAt: Instant,
    val pillBg: Color,
    val pillFg: Color,
    val pillText: String,
    val titleLine: String,
    val subtitleLine: String,
    val summary: ForestSummary?,
    val orderedRows: List<ForagingSheetSpeciesRow>,
    val cellFinds: List<ForagingFindArea>,
    val findsUnreachable: Boolean,
    val region: CellRegionLookup?,
    val credits: List<AttributionLink>,
)

@Composable
internal fun rememberForagingForecastDisplay(
    forecast: ForagingForecast?,
    forest: ForagingForest?,
    forestSummary: ForestSummary?,
    findCell: ForagingFindArea?,
    cellFinds: List<ForagingFindArea>,
    findsUnreachable: Boolean,
    region: CellRegionLookup?,
    mushroomPickingBans: Boolean,
    evaluatedAt: Instant,
    centerLat: Double,
    credits: List<AttributionLink>,
): ForagingForecastDisplay {
    val rule = (region as? CellRegionLookup.Ready)?.region?.let(::foragingRuleFor)
    val status = rule?.statusAt(evaluatedAt)
    val closedEnforced = mushroomPickingBans && status is ForagingRuleStatus.Closed
    val matchedPill = forecast?.let { foragingPillScore(it, forest) }
    val (pillBg, pillFg, pillText) =
        when {
            findCell != null -> {
                Triple(
                    if (closedEnforced) MaterialTheme.colorScheme.surfaceVariant else MapColors.ForagingFind,
                    if (closedEnforced) MaterialTheme.colorScheme.onSurfaceVariant else Color.White,
                    "${findCell.count} ${if (findCell.count == 1) "find" else "finds"}",
                )
            }

            matchedPill != null -> {
                val (rating, score) = matchedPill
                val (bg, fg) = rating.colors()
                Triple(
                    if (closedEnforced) MaterialTheme.colorScheme.surfaceVariant else bg,
                    if (closedEnforced) MaterialTheme.colorScheme.onSurfaceVariant else fg,
                    "${rating.label} · $score / 100",
                )
            }

            forest != null -> {
                val (bg, fg) = forest.leafType.colors()
                Triple(
                    if (closedEnforced) MaterialTheme.colorScheme.surfaceVariant else bg,
                    if (closedEnforced) MaterialTheme.colorScheme.onSurfaceVariant else fg,
                    forest.leafType.shortLabel,
                )
            }

            else -> {
                Triple(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant, "")
            }
        }
    val titleLine =
        when {
            findCell != null -> "Foraging area · ${foragingPointTitle(findCell.cell.centerLat, findCell.cell.centerLon)}"
            forest != null -> forest.name ?: forest.leafType.title
            forecast != null -> foragingCellTitle(forecast)
            else -> ""
        }
    val subtitleLine =
        when {
            findCell != null -> {
                foragingFindAreaNote(currentDistanceUnit)
            }

            forest != null && forest.name != null -> {
                "${forest.leafType.title} · ${foragingPointTitle(forest.lat, forest.lon)}"
            }

            forest != null -> {
                foragingPointTitle(forest.lat, forest.lon)
            }

            forecast != null -> {
                "Forecast for an area about ${foragingForecastAreaSize(currentDistanceUnit)} across"
            }

            else -> {
                ""
            }
        }
    val cellForSpecies = forecast?.cell ?: forest?.let { foragingCellOf(it.lat, it.lon) } ?: findCell?.cell?.parentCell
    val baseRows: List<ForagingSheetSpeciesRow> =
        if (forecast != null) {
            forecast.inSeason.map { ForagingSheetSpeciesRow(it.species, it.score, it.rating) }
        } else {
            val month = evaluatedAt.toLocalDateTime(TimeZone.currentSystemDefault()).month.number
            val lat = forest?.lat ?: findCell?.cell?.centerLat ?: cellForSpecies?.centerLat ?: centerLat
            val localMonth = if (lat >= 0.0) month else ((month + 5) % 12) + 1
            ForagingSpecies.entries
                .filter { localMonth in it.months }
                .map { ForagingSheetSpeciesRow(it, null, null) }
        }
    val summary = forestSummary?.takeIf { it.total > 0 }
    val orderedRows =
        when {
            forest != null -> {
                baseRows.sortedWith(
                    compareByDescending<ForagingSheetSpeciesRow> { it.species.matchesForest(forest.leafType) }
                        .thenByDescending { it.score ?: 0 },
                )
            }

            summary != null -> {
                baseRows.sortedWith(
                    compareByDescending<ForagingSheetSpeciesRow> { summary.matches(it.species) }
                        .thenByDescending { it.score ?: 0 },
                )
            }

            else -> {
                baseRows
            }
        }
    return ForagingForecastDisplay(
        active = forecast,
        activeForest = forest,
        activeFind = findCell,
        evaluatedAt = evaluatedAt,
        pillBg = pillBg,
        pillFg = pillFg,
        pillText = pillText,
        titleLine = titleLine,
        subtitleLine = subtitleLine,
        summary = summary,
        orderedRows = orderedRows,
        cellFinds = cellFinds,
        findsUnreachable = findsUnreachable,
        region = region,
        credits = credits,
    )
}

@Composable
internal fun ForagingForecastTitleAndPill(
    titleLine: String,
    subtitleLine: String,
    pillText: String,
    pillBg: Color,
    pillFg: Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(Space.xs),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                titleLine,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(end = Space.md),
            )
            if (pillText.isNotEmpty()) {
                Surface(
                    shape = pillShape(32.dp),
                    color = pillBg,
                    contentColor = pillFg,
                ) {
                    Text(
                        pillText,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = Space.md, vertical = Space.xs),
                    )
                }
            }
        }
        if (subtitleLine.isNotEmpty()) {
            Spacer(Modifier.height(Space.xs))
            Text(
                subtitleLine,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun ForagingForecastBodyContent(
    display: ForagingForecastDisplay,
    mushroomPickingBans: Boolean,
    onRetryFinds: (() -> Unit)?,
    onShareFind: (() -> Unit)?,
    onOpenForestPlace: ((PlaceRef) -> Unit)?,
    onOpenMushroomPickingBans: () -> Unit,
    emptyStatusBlock: (@Composable () -> Unit)? = null,
    showHeaderTitleAndSubtitle: Boolean = true,
) {
    val active = display.active
    val activeForest = display.activeForest
    val activeFind = display.activeFind
    val summary = display.summary
    val openLink = rememberSafeLinkOpener()
    Column(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.xl)) {
            if (showHeaderTitleAndSubtitle && display.titleLine.isNotEmpty()) {
                ForagingForecastTitleAndPill(
                    titleLine = display.titleLine,
                    subtitleLine = display.subtitleLine,
                    pillText = display.pillText,
                    pillBg = display.pillBg,
                    pillFg = display.pillFg,
                )
            }
            if (active == null && activeForest == null && activeFind == null && emptyStatusBlock != null) {
                emptyStatusBlock()
            }
            if (active != null) {
                if (showHeaderTitleAndSubtitle) Spacer(Modifier.height(Space.md))
                Text(
                    foragingWeatherLine(active, currentDistanceUnit, currentTemperatureUnit),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (activeFind != null) {
                if (activeFind.speciesHints.isNotEmpty()) {
                    Spacer(Modifier.height(Space.sm))
                    Text(
                        "Reported here: ${activeFind.speciesHints.joinToString(", ")}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (onOpenForestPlace != null) {
                    Spacer(Modifier.height(Space.sm))
                    // "area", as the sheet names it: a 1 km square, not one place.
                    OutlinedButton(onClick = { onOpenForestPlace(activeFind.cell.toPlaceRef()) }) {
                        Text("View area")
                    }
                }
            } else {
                if (activeForest == null && summary != null) {
                    Spacer(Modifier.height(Space.sm))
                    Text(
                        "Forests loaded here: ${summary.formatSummary()}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (activeForest != null && onOpenForestPlace != null) {
                    Spacer(Modifier.height(Space.sm))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Space.sm),
                        verticalArrangement = Arrangement.spacedBy(Space.xs),
                    ) {
                        OutlinedButton(onClick = { onOpenForestPlace(activeForest.toPlaceRef()) }) {
                            Text("View place")
                        }
                        if (onShareFind != null) {
                            OutlinedButton(onClick = onShareFind) {
                                Text("Share a find")
                            }
                        }
                    }
                }
                if (activeForest == null && active != null) {
                    val finds = display.cellFinds
                    if (finds.isNotEmpty() || display.findsUnreachable) {
                        Spacer(Modifier.height(Space.sm))
                        Text(
                            "Finds on Pubky",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.semantics { heading() },
                        )
                        Spacer(Modifier.height(Space.xs))
                    }
                    if (finds.isNotEmpty()) {
                        Text(
                            foragingFindsSummary(finds.sumOf { it.count }, finds.size, currentDistanceUnit),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        for (area in finds.take(3)) {
                            val areaFindWord = if (area.count == 1) "find" else "finds"
                            val hints =
                                area.speciesHints
                                    .takeIf { it.isNotEmpty() }
                                    ?.joinToString(", ")
                                    ?.let { " · $it" }
                                    .orEmpty()
                            val label = "${foragingPointTitle(
                                area.cell.centerLat,
                                area.cell.centerLon,
                            )} · ${area.count} $areaFindWord$hints"
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .then(
                                        if (onOpenForestPlace != null) {
                                            Modifier.clickable(role = Role.Button, onClickLabel = "Open") {
                                                onOpenForestPlace(area.cell.toPlaceRef())
                                            }
                                        } else {
                                            Modifier
                                        },
                                    ).padding(vertical = Space.xs),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.weight(1f).padding(end = if (onOpenForestPlace != null) Space.sm else 0.dp),
                                )
                                if (onOpenForestPlace != null) {
                                    Icon(AppIcons.OpenInNew, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    } else if (display.findsUnreachable) {
                        NoteWithAction(
                            note = {
                                Text(
                                    "Could not load Pubky finds.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(end = if (onRetryFinds != null) Space.sm else 0.dp),
                                )
                            },
                            action =
                                onRetryFinds?.let { retry ->
                                    {
                                        TextButton(onClick = retry) {
                                            Text("Try again")
                                        }
                                    }
                                },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (onShareFind != null) {
                        Spacer(Modifier.height(Space.xs))
                        OutlinedButton(onClick = onShareFind) {
                            Text("Share a find")
                        }
                    }
                }
            }
            Spacer(Modifier.height(Space.md))
            Text(
                "In season",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(Space.xs))
            if (display.orderedRows.isEmpty()) {
                Text(
                    "No common mushroom group is in season this month.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                for (item in display.orderedRows) {
                    val habitatNote =
                        when {
                            activeForest != null -> {
                                "${item.species.habitat} · ${item.species.forestMatchHint(activeForest.leafType)}"
                            }

                            summary != null -> {
                                "${item.species.habitat} · " +
                                    if (summary.matches(item.species)) "Matches forests here" else "Not in loaded forest types"
                            }

                            else -> {
                                item.species.habitat
                            }
                        }
                    val mutedAlpha = if (isAppHighContrast) FORAGING_MUTED_SPECIES_ALPHA_HIGH_CONTRAST else FORAGING_MUTED_SPECIES_ALPHA
                    val speciesAlpha =
                        when {
                            activeForest != null && !item.species.matchesForest(activeForest.leafType) -> mutedAlpha
                            summary != null && !summary.matches(item.species) -> mutedAlpha
                            else -> 1f
                        }
                    val scoreText =
                        if (item.score != null && item.rating != null) {
                            "${item.rating.label} · ${item.score}"
                        } else {
                            null
                        }
                    NoteWithAction(
                        note = {
                            Column(Modifier.padding(end = if (scoreText != null) Space.sm else 0.dp)) {
                                Text(
                                    "${item.species.commonName} (${item.species.scientificName})",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = speciesAlpha),
                                )
                                Text(
                                    habitatNote,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = speciesAlpha),
                                )
                            }
                        },
                        action =
                            scoreText?.let { text ->
                                {
                                    Text(
                                        text,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = speciesAlpha),
                                    )
                                }
                            },
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = Space.xs)
                                .semantics(mergeDescendants = true) {},
                    )
                }
            }
            Spacer(Modifier.height(Space.md))
            ForagingLocalRulesBlock(display.region, mushroomPickingBans, display.evaluatedAt, onOpenMushroomPickingBans)
            Spacer(Modifier.height(Space.sm))
            Text(
                FORAGING_DISCLAIMER,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val weatherCredits =
            if (active != null) {
                display.credits.ifEmpty { ServerDefaults.lists[Service.OpenMeteo].first().attribution }
            } else {
                emptyList()
            }
        val osmCredits =
            if (activeForest != null || summary != null) {
                listOf(ServerDefaults.openStreetMap)
            } else {
                emptyList()
            }
        val shownCredits = (weatherCredits + osmCredits).distinctBy { it.url }
        Column(Modifier.padding(horizontal = Space.sm)) {
            for (credit in shownCredits) {
                ListRow(
                    title = credit.label,
                    summary = foragingAttributionHost(credit.url),
                    end = RowEnd.Link,
                    onClick = { openLink(credit.url) },
                    onClickLabel = "Open",
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                )
            }
        }
        Spacer(Modifier.height(Space.sm))
    }
}

/**
 * The sheet opened when tapping a foraging cell or woodland badge on the map when Nature is pinned
 * to the normal map: fruiting rating & score, 14-day rain and temperature summary, forest leaf type
 * and habitat matching, in-season species, local picking rules reminder, disclaimer and Open-Meteo
 * / OpenStreetMap credits.
 */
@Composable
internal fun ForagingForecastPanel(
    forecast: ForagingForecast?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    forest: ForagingForest? = null,
    forestSummary: ForestSummary? = null,
    findCell: ForagingFindArea? = null,
    cellFinds: List<ForagingFindArea> = emptyList(),
    findsUnreachable: Boolean = false,
    onRetryFinds: (() -> Unit)? = null,
    onShareFind: (() -> Unit)? = null,
    onOpenForestPlace: ((PlaceRef) -> Unit)? = null,
    region: CellRegionLookup? = null,
    mushroomPickingBans: Boolean = true,
    onOpenMushroomPickingBans: () -> Unit = {},
    now: Instant? = null,
    credits: List<AttributionLink> = ServerDefaults.lists[Service.OpenMeteo].first().attribution,
    snackbars: @Composable () -> Unit = {},
) {
    // Keep the last non-null forecast, forest, find cell, and region around while MapPanel slides out on close.
    val open = forecast != null || forest != null || findCell != null
    var shown by remember { mutableStateOf(forecast) }
    var shownForest by remember { mutableStateOf(forest) }
    var shownForestSummary by remember { mutableStateOf(forestSummary) }
    var shownFindCell by remember { mutableStateOf(findCell) }
    var shownCellFinds by remember { mutableStateOf(cellFinds) }
    var shownFindsUnreachable by remember { mutableStateOf(findsUnreachable) }
    var shownRegion by remember { mutableStateOf(region) }
    var wasOpen by remember { mutableStateOf(false) }
    var openedAt by remember { mutableStateOf(now ?: Clock.System.now()) }
    if (open) {
        if (!wasOpen || shown != forecast || shownForest != forest || shownFindCell != findCell) {
            openedAt = now ?: Clock.System.now()
        }
        shown = forecast
        shownForest = forest
        shownForestSummary = forestSummary
        shownFindCell = findCell
        shownCellFinds = cellFinds
        shownFindsUnreachable = findsUnreachable
        shownRegion = region
    }
    wasOpen = open
    MapPanel(
        visible = open,
        title = "Foraging forecast",
        onClose = onClose,
        modifier = modifier,
        snackbars = snackbars,
    ) {
        val active = shown
        val activeForest = shownForest
        val activeFind = shownFindCell
        if (active == null && activeForest == null && activeFind == null) return@MapPanel
        val display =
            rememberForagingForecastDisplay(
                forecast = active,
                forest = activeForest,
                forestSummary = shownForestSummary,
                findCell = activeFind,
                cellFinds = shownCellFinds,
                findsUnreachable = shownFindsUnreachable,
                region = shownRegion,
                mushroomPickingBans = mushroomPickingBans,
                evaluatedAt = now ?: openedAt,
                centerLat = active?.cell?.centerLat ?: activeForest?.lat ?: activeFind?.cell?.centerLat ?: 0.0,
                credits = credits,
            )
        ForagingForecastBodyContent(
            display = display,
            mushroomPickingBans = mushroomPickingBans,
            onRetryFinds = onRetryFinds,
            onShareFind = onShareFind,
            onOpenForestPlace = onOpenForestPlace,
            onOpenMushroomPickingBans = onOpenMushroomPickingBans,
            showHeaderTitleAndSubtitle = true,
        )
    }
}

internal fun foragingBanOverrideText(status: ForagingRuleStatus.Closed): String =
    if (status.bannerTitle == "Picking closed at night") {
        "Sharing is on although picking is banned at night"
    } else {
        "Sharing is on although picking is banned today"
    }

@Composable
private fun ForagingLocalRulesBlock(
    lookup: CellRegionLookup?,
    mushroomPickingBans: Boolean,
    now: Instant,
    onOpenMushroomPickingBans: () -> Unit,
) {
    when (lookup) {
        CellRegionLookup.Loading -> {
            Text(
                "Checking local picking rules…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        is CellRegionLookup.Ready -> {
            val region = lookup.region
            val rule = region?.let(::foragingRuleFor)
            if (rule == null) {
                val fallbackText =
                    region?.country?.let { "$it · $FORAGING_LOCAL_RULES" } ?: FORAGING_LOCAL_RULES
                Text(
                    fallbackText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                return
            }
            val status = rule.statusAt(now)
            if (status is ForagingRuleStatus.Closed) {
                val container =
                    if (mushroomPickingBans) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh
                val onContainer =
                    if (mushroomPickingBans) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface
                val detailColor =
                    if (mushroomPickingBans) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant
                val regionLine =
                    if (status.reason in rule.summary) rule.regionLabel else "${rule.regionLabel} · ${status.reason}"
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = container,
                    contentColor = onContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(Space.md), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        if (mushroomPickingBans) {
                            Text(
                                status.bannerTitle,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.semantics { heading() },
                            )
                        } else {
                            NoteWithAction(
                                note = {
                                    Text(
                                        foragingBanOverrideText(status),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.padding(end = Space.sm).semantics { heading() },
                                    )
                                },
                                action = {
                                    TextButton(onClick = onOpenMushroomPickingBans) {
                                        Text("Change")
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        Text(
                            regionLine,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            rule.summary,
                            style = MaterialTheme.typography.bodySmall,
                            color = detailColor,
                        )
                        rule.extraNote?.let { note ->
                            Text(
                                note,
                                style = MaterialTheme.typography.bodySmall,
                                color = detailColor,
                            )
                        }
                        Text(
                            foragingRulesAreaNote(currentDistanceUnit),
                            style = MaterialTheme.typography.bodySmall,
                            color = detailColor,
                        )
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    Text(
                        "Local picking rules",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.semantics { heading() },
                    )
                    val title =
                        if (status is ForagingRuleStatus.Open) "${rule.regionLabel} · ${status.label}" else rule.regionLabel
                    Text(
                        title,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        rule.summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    rule.extraNote?.let { note ->
                        Text(
                            note,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        foragingRulesAreaNote(currentDistanceUnit),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        CellRegionLookup.Unavailable, null -> {
            Text(
                FORAGING_LOCAL_RULES,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Target camera position and zoom when opening the foraging grid-square picker: centres on
 * [userPosition] when inside [cell], otherwise keeps [cameraCenter] and zooms in to at least 13.0
 * so a 0.01° square is large enough to aim. Returns `null` when neither move is needed.
 */
internal fun foragingPickerTarget(
    userPosition: Position?,
    cell: ForagingCell?,
    cameraCenter: Position,
    currentZoom: Double,
): Pair<Position, Double>? {
    val zoom = if (currentZoom reaches FORAGING_PICKER_MIN_ZOOM) currentZoom else FORAGING_PICKER_MIN_ZOOM
    val userPoint = userPosition?.toGeoPointOrNull()
    if (userPoint != null && cell?.box?.contains(userPoint) == true) {
        return userPosition to zoom
    }
    if (!(currentZoom reaches FORAGING_PICKER_MIN_ZOOM)) {
        return cameraCenter to FORAGING_PICKER_MIN_ZOOM
    }
    return null
}

private const val FORAGING_PICKER_MIN_ZOOM = 13.0
