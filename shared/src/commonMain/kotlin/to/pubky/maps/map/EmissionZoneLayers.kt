package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.maplibre.compose.expressions.dsl.asString
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.expressions.dsl.eq
import org.maplibre.compose.expressions.dsl.feature
import org.maplibre.compose.expressions.value.LineCap
import org.maplibre.compose.expressions.value.LineJoin
import org.maplibre.compose.layers.Anchor
import org.maplibre.compose.layers.FillLayer
import org.maplibre.compose.layers.LineLayer
import org.maplibre.compose.map.MapState
import org.maplibre.compose.sources.GeoJsonData
import org.maplibre.compose.sources.rememberGeoJsonSource
import org.maplibre.spatialk.geojson.Feature
import org.maplibre.spatialk.geojson.FeatureCollection
import org.maplibre.spatialk.geojson.Polygon
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.config.layerMinZoom
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.BoundaryRing
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.routing.EmissionZone
import to.pubky.maps.routing.EmissionZoneMapCompliance
import to.pubky.maps.routing.MapEmissionZoneDetail
import to.pubky.maps.routing.evaluateMapEmissionZone
import to.pubky.maps.ui.MapColors
import kotlin.time.Clock
import kotlin.time.Instant

/** Minimum map zoom at which bundled low emission and urban-toll zone polygons draw. */
internal const val EMISSION_ZONE_MIN_ZOOM = 9.0

private const val COMPLIANCE_KEY = "compliance"
private const val ZONE_FILL_ALPHA = 0.16f
private const val ZONE_BLOCKED_FILL_ALPHA = 0.22f
private val LEZ_TAP_SLOP = 8.dp

private fun lezFillLayerId(tier: EmissionZoneMapCompliance): String = "${APP_LAYER_PREFIX}lez-fill-${tier.name.lowercase()}"

private val LEZ_FILL_LAYER_IDS = EmissionZoneMapCompliance.entries.mapTo(linkedSetOf(), ::lezFillLayerId)

@Immutable
internal data class EmissionZoneMapData(
    val features: FeatureCollection<Polygon, JsonObject>,
    val detailsById: Map<String, MapEmissionZoneDetail>,
    val activeZones: List<EmissionZone> = emptyList(),
    val ready: Boolean = false,
)

internal val EmptyEmissionZoneMapData = EmissionZoneMapData(FeatureCollection(emptyList()), emptyMap(), emptyList(), ready = false)

private fun BoundaryRing.toClosedPositions(): List<Position>? {
    if (count < 3) return null
    val list = ArrayList<Position>(count + 1)
    for (i in 0 until count) {
        list += Position(longitude = coords[2 * i].toDouble(), latitude = coords[2 * i + 1].toDouble())
    }
    if (list.first() != list.last()) list += list.first()
    return list.takeIf { it.size >= 4 }
}

/**
 * Evaluates active [zones] for [vehicle] and converts each polygon (including interior holes) into
 * GeoJSON features keyed by [EmissionZone.id] and tagged with [EmissionZoneMapCompliance].
 */
internal fun emissionZoneMapData(
    zones: List<EmissionZone>,
    vehicle: VehicleProfile,
    nowAtPoint: (GeoPoint) -> LocalDateTime = { pt ->
        PlaceClock(Clock.System.now(), TimeZone.currentSystemDefault()).at(pt)
    },
): EmissionZoneMapData {
    if (zones.isEmpty()) return EmissionZoneMapData(FeatureCollection(emptyList()), emptyMap(), emptyList(), ready = true)
    val hasStuttgartInnerZone = zones.any { it.id == "de:stuttgart-kleine-umweltzone" }
    val features = ArrayList<Feature<Polygon, JsonObject>>(zones.size)
    val detailsById = LinkedHashMap<String, MapEmissionZoneDetail>(zones.size)
    val activeZones = ArrayList<EmissionZone>(zones.size)
    for (zone in zones) {
        val evaluated = evaluateMapEmissionZone(zone, vehicle, hasStuttgartInnerZone, nowAtPoint) ?: continue
        var addedAny = false
        for (poly in zone.polygons) {
            val outer = poly.outer.toClosedPositions() ?: continue
            val rings = ArrayList<List<Position>>(1 + poly.holes.size)
            rings += outer
            for (hole in poly.holes) {
                hole.toClosedPositions()?.let { rings += it }
            }
            features +=
                Feature(
                    geometry = Polygon(rings),
                    properties =
                        JsonObject(
                            mapOf(
                                tapKeyProperty(zone.id),
                                COMPLIANCE_KEY to JsonPrimitive(evaluated.compliance.name),
                            ),
                        ),
                )
            addedAny = true
        }
        if (addedAny) {
            detailsById[zone.id] = evaluated
            activeZones += zone
        }
    }
    return EmissionZoneMapData(FeatureCollection(features), detailsById, activeZones, ready = true)
}

/**
 * Evaluates [zones] against [vehicle] at [clockInstant] off the main thread, reusing [previous]
 * when [zones], [vehicle], and every evaluated zone's detail match.
 */
internal suspend fun resolveEmissionZoneMapData(
    zones: List<EmissionZone>,
    vehicle: VehicleProfile,
    clockInstant: Instant?,
    previous: EmissionZoneMapData,
    previousZones: List<EmissionZone>?,
    previousVehicle: VehicleProfile?,
    workDispatcher: CoroutineDispatcher = Dispatchers.Default,
): EmissionZoneMapData {
    if (zones.isEmpty()) return EmptyEmissionZoneMapData
    val evalInstant = clockInstant ?: Clock.System.now()
    val next =
        withContext(workDispatcher) {
            emissionZoneMapData(zones, vehicle) { pt ->
                PlaceClock(evalInstant, TimeZone.currentSystemDefault()).at(pt)
            }
        }
    val unchanged =
        previous.ready &&
            previousZones === zones &&
            previousVehicle == vehicle &&
            previous.detailsById == next.detailsById
    return if (unchanged) previous else next
}

private class EmissionZoneCacheInputs(
    var zones: List<EmissionZone>? = null,
    var vehicle: VehicleProfile? = null,
)

/**
 * Evaluates [zones] against [vehicle] off the main thread so toggling the layer, clock ticks,
 * app resumes, or updating vehicle emission settings never blocks UI frames.
 */
@Composable
internal fun rememberEmissionZoneMapData(
    zones: List<EmissionZone>,
    vehicle: VehicleProfile,
    timeZonesVersion: Int = 0,
    clockInstant: Instant? = null,
    workDispatcher: CoroutineDispatcher = Dispatchers.Default,
): EmissionZoneMapData {
    val lastInputs = remember { EmissionZoneCacheInputs() }
    val data by
        produceState(initialValue = EmptyEmissionZoneMapData, zones, vehicle, timeZonesVersion, clockInstant) {
            val resolved =
                resolveEmissionZoneMapData(
                    zones = zones,
                    vehicle = vehicle,
                    clockInstant = clockInstant,
                    previous = value,
                    previousZones = lastInputs.zones,
                    previousVehicle = lastInputs.vehicle,
                    workDispatcher = workDispatcher,
                )
            if (zones.isEmpty()) {
                lastInputs.zones = null
                lastInputs.vehicle = null
            } else {
                lastInputs.zones = zones
                lastInputs.vehicle = vehicle
            }
            value = resolved
        }
    return data
}

internal fun pickTappedEmissionZone(
    properties: List<JsonObject?>,
    detailsById: Map<String, MapEmissionZoneDetail>,
): MapEmissionZoneDetail? =
    properties
        .mapNotNull { props -> tapKeyOf(props)?.let(detailsById::get) }
        .minByOrNull { it.compliance.ordinal }

/** Returns the strictest drawn emission zone under [offset], or null when none is rendered there. */
internal suspend fun MapState.emissionZoneAt(
    offset: DpOffset,
    detailsById: Map<String, MapEmissionZoneDetail>,
): MapEmissionZoneDetail? {
    if (detailsById.isEmpty()) return null
    val activeLayers = LEZ_FILL_LAYER_IDS.filterTo(linkedSetOf()) { id -> style.layers.any { it.id == id } }
    if (activeLayers.isEmpty()) return null
    val area = DpRect(offset.x - LEZ_TAP_SLOP, offset.y - LEZ_TAP_SLOP, offset.x + LEZ_TAP_SLOP, offset.y + LEZ_TAP_SLOP)
    val features =
        try {
            queryRenderedFeatures(area, activeLayers)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
    return pickTappedEmissionZone(features.map { it.properties }, detailsById)
}

private fun EmissionZoneMapCompliance.color(): Color =
    when (this) {
        EmissionZoneMapCompliance.Blocked -> MapColors.EmissionZoneBlocked
        EmissionZoneMapCompliance.CheckOrNote -> MapColors.EmissionZoneCheck
        EmissionZoneMapCompliance.Allowed -> MapColors.EmissionZoneAllowed
    }

private fun EmissionZoneMapCompliance.fillOpacity(): Float =
    if (this == EmissionZoneMapCompliance.Blocked) ZONE_BLOCKED_FILL_ALPHA else ZONE_FILL_ALPHA

private fun EmissionZoneMapCompliance.lineWidth() = if (this == EmissionZoneMapCompliance.Blocked) 2.5.dp else 1.8.dp

/** Draws active zone polygons in [mapData] below [under] (`overlayAnchor`) coloured by compliance. */
@Composable
internal fun EmissionZoneMapLayers(
    mapData: EmissionZoneMapData,
    under: String?,
) {
    if (mapData.features.features.isEmpty()) return
    if (under != null) {
        key(under) {
            Anchor.Below(under) {
                EmissionZoneMapLayerStack(mapData)
            }
        }
    } else {
        EmissionZoneMapLayerStack(mapData)
    }
}

@Composable
private fun EmissionZoneMapLayerStack(mapData: EmissionZoneMapData) {
    val source = rememberGeoJsonSource(GeoJsonData.Features(mapData.features))
    val minZoom = layerMinZoom(EMISSION_ZONE_MIN_ZOOM)

    // Draw Allowed -> CheckOrNote -> Blocked so stricter bans stay visible along overlapping rings.
    val drawOrder =
        listOf(
            EmissionZoneMapCompliance.Allowed,
            EmissionZoneMapCompliance.CheckOrNote,
            EmissionZoneMapCompliance.Blocked,
        )
    for (tier in drawOrder) {
        val tierColor = tier.color()
        key("lez-${tier.name}") {
            FillLayer(
                id = lezFillLayerId(tier),
                source = source,
                minZoom = minZoom,
                filter = feature[COMPLIANCE_KEY].asString() eq const(tier.name),
                color = const(tierColor),
                opacity = const(tier.fillOpacity()),
            )
            LineLayer(
                id = "${APP_LAYER_PREFIX}lez-line-${tier.name.lowercase()}",
                source = source,
                minZoom = minZoom,
                filter = feature[COMPLIANCE_KEY].asString() eq const(tier.name),
                color = const(tierColor),
                width = const(tier.lineWidth()),
                cap = const(LineCap.Round),
                join = const(LineJoin.Round),
            )
        }
    }
}
