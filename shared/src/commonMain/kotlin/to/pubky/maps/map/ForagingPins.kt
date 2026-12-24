package to.pubky.maps.map

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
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
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerUrl
import to.pubky.maps.config.Service
import to.pubky.maps.place.CellRegionLookup
import to.pubky.maps.place.ForagingCell
import to.pubky.maps.place.ForagingForecast
import to.pubky.maps.place.ForagingLayer
import to.pubky.maps.place.ForagingRating
import to.pubky.maps.place.ForagingRuleStatus
import to.pubky.maps.place.ForagingSpecies
import to.pubky.maps.place.SpeciesForecast
import to.pubky.maps.place.foragingRuleFor
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.FOREST_GLYPH
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.pillShape
import to.pubky.maps.ui.rememberSafeLinkOpener
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Instant

private const val RATING = "rating"
private const val HEAT_OPACITY_LOW = 0.14f
private const val HEAT_OPACITY_FAIR = 0.18f
private const val HEAT_OPACITY_GOOD = 0.22f
private const val HEAT_OPACITY_PEAK = 0.26f
private const val HEAT_FADE_START_ZOOM = 12f
private const val HEAT_MAX_ZOOM = 13f

private val ForagingBadgeSize = DpSize(24.dp, 24.dp)

internal const val FORAGING_DISCLAIMER = "Forecast, not a guarantee. Never eat any wild mushroom unless you are certain of its identity."
internal const val FORAGING_LOCAL_RULES = "Check local picking rules (closed days, daily limits, and protected areas)."
internal const val FORAGING_CELL_BOUNDARY_NOTE =
    "Rules are for the cell centre (~11 km grid); another canton or country may start inside it."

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
internal fun ForagingPins(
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
    val minZoom = ForagingLayer.MIN_ZOOM.toFloat()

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

/** Formats a cell's centroid coordinates concisely, e.g. `47.35° N, 8.55° E`. */
internal fun foragingCellTitle(forecast: ForagingForecast): String {
    val lat = forecast.cell.centerLat
    val lon = forecast.cell.centerLon
    val ns = if (lat >= 0.0) "N" else "S"
    val ew = if (lon >= 0.0) "E" else "W"
    return "${formatTwoDecimals(abs(lat))}° $ns, ${formatTwoDecimals(abs(lon))}° $ew"
}

private fun formatTwoDecimals(value: Double): String {
    val hundredths = (value * 100.0).roundToInt()
    val whole = hundredths / 100
    val frac = (hundredths % 100).toString().padStart(2, '0')
    return "$whole.$frac"
}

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
            if (list.isEmpty()) {
                null
            } else {
                var i = 0
                val latTenths = list[i++] as Int
                val lonTenths = list[i++] as Int
                val score = list[i++] as Int
                val rating = ForagingRating.entries[list[i++] as Int]
                val rain14dMm = list[i++] as Double
                val rainRecent5dMm = list[i++] as Double
                val tempMean7dC = list[i++] as Double
                val tempMin7dC = list[i++] as Double
                val fetchedAt = list[i++] as Long
                val speciesCount = list[i++] as Int
                val inSeason =
                    List(speciesCount) {
                        val species = ForagingSpecies.entries[list[i++] as Int]
                        val speciesScore = list[i++] as Int
                        val speciesRating = ForagingRating.entries[list[i++] as Int]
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

internal fun foragingAttributionHost(url: String): String = ServerUrl.hostOf(url) ?: url

/**
 * The sheet opened when tapping a foraging cell on the map: fruiting rating & score, 14-day rain and
 * temperature summary, in-season species, local picking rules reminder, disclaimer and Open-Meteo credit.
 */
@Composable
internal fun ForagingForecastPanel(
    forecast: ForagingForecast?,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    region: CellRegionLookup? = null,
    followLocalRules: Boolean = true,
    now: Instant? = null,
    credits: List<AttributionLink> = ServerDefaults.lists[Service.OpenMeteo].first().attribution,
    snackbars: @Composable () -> Unit = {},
) {
    // Keep the last non-null forecast and region around while MapPanel slides out on close.
    var shown by remember { mutableStateOf(forecast) }
    var shownRegion by remember { mutableStateOf(region) }
    var wasOpen by remember { mutableStateOf(false) }
    var openedAt by remember { mutableStateOf(now ?: Clock.System.now()) }
    if (forecast != null) {
        if (!wasOpen || shown != forecast) {
            openedAt = now ?: Clock.System.now()
        }
        shown = forecast
        shownRegion = region
    }
    wasOpen = forecast != null
    val openLink = rememberSafeLinkOpener()
    MapPanel(
        visible = forecast != null,
        title = "Foraging forecast",
        onClose = onClose,
        modifier = modifier,
        snackbars = snackbars,
    ) {
        val active = shown ?: return@MapPanel
        val evaluatedAt = now ?: openedAt
        val rule = (shownRegion as? CellRegionLookup.Ready)?.region?.let(::foragingRuleFor)
        val status = rule?.statusAt(evaluatedAt)
        val closedEnforced = followLocalRules && status is ForagingRuleStatus.Closed
        val (weatherBadgeColor, weatherBadgeTextColor) = active.rating.colors()
        val badgeColor = if (closedEnforced) MaterialTheme.colorScheme.surfaceVariant else weatherBadgeColor
        val badgeTextColor = if (closedEnforced) MaterialTheme.colorScheme.onSurfaceVariant else weatherBadgeTextColor
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.xl)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = Space.md)) {
                    Text(
                        foragingCellTitle(active),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        "~11 km grid area",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    shape = pillShape(32.dp),
                    color = badgeColor,
                    contentColor = badgeTextColor,
                ) {
                    Text(
                        "${active.rating.label} · ${active.score} / 100",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = Space.md, vertical = Space.xs),
                    )
                }
            }
            Spacer(Modifier.height(Space.md))
            Text(
                "Last 14 days: ${active.rain14dMm.roundToInt()} mm rain " +
                    "(${active.rainRecent5dMm.roundToInt()} mm in last 5 d) · " +
                    "7-day temp mean ${active.tempMean7dC.roundToInt()} °C, " +
                    "min ${active.tempMin7dC.roundToInt()} °C",
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(Space.md))
            Text(
                "In season",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(Space.xs))
            if (active.inSeason.isEmpty()) {
                Text(
                    "No common mushroom group is in season this month.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                for (item in active.inSeason) {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = Space.xs),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f).padding(end = Space.sm)) {
                            Text(
                                "${item.species.commonName} (${item.species.scientificName})",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                item.species.habitat,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            "${item.rating.label} · ${item.score}",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(Space.md))
            ForagingLocalRulesBlock(shownRegion, followLocalRules, evaluatedAt)
            Spacer(Modifier.height(Space.sm))
            Text(
                FORAGING_DISCLAIMER,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val shownCredits = credits.ifEmpty { ServerDefaults.lists[Service.OpenMeteo].first().attribution }
        for (credit in shownCredits) {
            ListItem(
                headlineContent = { Text(credit.label) },
                supportingContent = { Text(foragingAttributionHost(credit.url)) },
                trailingContent = { Icon(AppIcons.OpenInNew, contentDescription = null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier =
                    Modifier
                        .padding(horizontal = Space.sm)
                        .clickable(role = Role.Button, onClickLabel = "Open") { openLink(credit.url) },
            )
        }
        Spacer(Modifier.height(Space.sm))
    }
}

@Composable
private fun ForagingLocalRulesBlock(
    lookup: CellRegionLookup?,
    followLocalRules: Boolean,
    now: Instant,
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
                    if (followLocalRules) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh
                val onContainer =
                    if (followLocalRules) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface
                val detailColor =
                    if (followLocalRules) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant
                val headingText = if (followLocalRules) status.bannerTitle else "Local rule (Follow local rules is off)"
                val regionLine =
                    if (status.reason in rule.summary) rule.regionLabel else "${rule.regionLabel} · ${status.reason}"
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = container,
                    contentColor = onContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(Space.md), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        Text(
                            headingText,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.semantics { heading() },
                        )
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
                            FORAGING_CELL_BOUNDARY_NOTE,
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
                        FORAGING_CELL_BOUNDARY_NOTE,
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
