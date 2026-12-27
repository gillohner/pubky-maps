package to.pubky.maps.place

import okio.BufferedSource
import okio.EOFException
import okio.IOException
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.distanceMeters
import kotlin.math.floor
import kotlin.math.roundToLong
import kotlin.time.Instant

/** Freshness window for a live charger status feed before showing an `"Old"` indicator (30 minutes). */
internal const val CHARGER_STATUS_STALE_MS: Long = 30L * 60L * 1000L

private const val MIN_CHARGER_POWER_KW = 0.1
private const val MAX_CHARGER_POWER_KW = 1000.0
private const val GRID_STEP_DEG = 0.02

/** Availability counts for one connector group (plug kind and max kW) at an EV charging station. */
data class ChargerConnectorAvailability(
    /** Normalized plug key matching [ChargerPlug.osmKey] where known (e.g. `"type2_combo"`, `"type2"`). */
    val plugKey: String,
    /** Human-readable plug label (e.g. `"CCS"`, `"Type 2"`, `"Type 2 cable"`). */
    val label: String,
    val total: Int,
    val available: Int,
    val powerKw: Double? = null,
) {
    /** Formatted plug and power description, e.g. `"CCS 180 kW"` or `"Type 2 22 kW"`. */
    fun plugText(): String =
        if (powerKw != null) {
            "$label ${formatPowerKw(powerKw)}"
        } else {
            label
        }

    /** Availability count text, e.g. `"2 of 4 available"`. */
    fun availabilityText(): String = "$available of $total available"
}

/** Live or cached EV charging availability matched to a station (or standing as its own pin). */
data class LiveChargerStatus(
    val stationId: String,
    val point: GeoPoint,
    val operator: String? = null,
    val address: String? = null,
    val connectors: List<ChargerConnectorAvailability>,
    val lastUpdatedEpochSec: Long? = null,
    /** Epoch ms when this feed copy was fetched or verified from the server. */
    val fetchedAtMs: Long,
    val sourceName: String = ServerDefaults.ndwChargers.chipLabel ?: ServerDefaults.ndwChargers.label,
    val sourceUrl: String = ServerDefaults.ndwChargers.url,
) {
    val totalCount: Int get() = connectors.sumOf { it.total }

    val availableCount: Int get() = connectors.sumOf { it.available }

    val hasAvailable: Boolean get() = availableCount > 0

    /** True when the feed snapshot on this phone is older than [CHARGER_STATUS_STALE_MS]. */
    fun isOld(nowMs: Long): Boolean = nowMs - fetchedAtMs > CHARGER_STATUS_STALE_MS

    /** Short availability summary for search rows (`"4 of 6 available"`). */
    fun availabilitySummaryText(): String = "$availableCount of $totalCount available"

    /**
     * Converts live connector groups into [ChargerSocket]s ordered fastest-first so stations
     * lacking OSM `socket:*` tags still display plugs and kW in summaries and filters.
     */
    fun toOsmSockets(): List<ChargerSocket> {
        if (connectors.isEmpty()) return emptyList()
        val byKey = LinkedHashMap<String, Pair<Int, Double?>>()
        for (connector in connectors) {
            val existing = byKey[connector.plugKey]
            val nextTotal = (existing?.first ?: 0) + connector.total
            val nextPower =
                when {
                    existing?.second == null -> connector.powerKw
                    connector.powerKw == null -> existing.second
                    else -> maxOf(existing.second!!, connector.powerKw)
                }
            byKey[connector.plugKey] = nextTotal to nextPower
        }
        return byKey.entries
            .map { (key, info) ->
                ChargerSocket(
                    key = key,
                    label = chargerPlugLabel(key),
                    count = info.first,
                    powerKw = info.second,
                )
            }.sortedWith(
                compareByDescending<ChargerSocket> { it.powerKw ?: -1.0 }
                    .thenBy { chargerPlugOrder(it.key) }
                    .thenBy { it.label },
            )
    }

    /** True when this station matches optional [plugKey], [minPowerKw], and [availableOnly] constraints. */
    fun matchesFilter(
        plugKey: String?,
        minPowerKw: Int?,
        availableOnly: Boolean,
    ): Boolean {
        if (plugKey == null && minPowerKw == null) {
            return !availableOnly || hasAvailable
        }
        return connectors.any { connector ->
            val plugMatches = plugKey == null || connector.plugKey == plugKey
            val powerMatches = minPowerKw == null || (connector.powerKw != null && connector.powerKw >= minPowerKw)
            val availMatches = !availableOnly || connector.available > 0
            plugMatches && powerMatches && availMatches
        }
    }

    /** Converts this unmatched NDW station into a standalone [PlaceRef] that skips Pubky and OSM writes. */
    fun toStandalonePlaceRef(): PlaceRef {
        val cleanName = operator?.takeIf { it.isNotBlank() } ?: "Charging station"
        return PlaceRef(
            uri = "charger:ndw:$stationId",
            name = cleanName,
            point = point,
            osm = null,
            source = PlaceSource.ChargerStatus,
            address = address,
            category = "Charging station",
            hasPubkyUri = false,
            askedPlugs = true,
        )
    }
}

/** Spatial grid index of [LiveChargerStatus] stations for O(1) area and nearby-point queries. */
class ChargerStatusIndex(
    val stations: List<LiveChargerStatus>,
    val fetchedAtMs: Long,
    val sourceName: String,
    val sourceUrl: String,
) {
    private val grid: Map<Long, List<LiveChargerStatus>>

    init {
        val map = HashMap<Long, MutableList<LiveChargerStatus>>(stations.size / 2 + 16)
        for (station in stations) {
            val key = cellKey(cellOf(station.point.lat), cellOf(station.point.lon))
            map.getOrPut(key) { ArrayList(2) }.add(station)
        }
        grid = map
    }

    /** Returns stations inside or near [box] (with optional [padDeg] margin). */
    fun inBox(
        box: GeoBox,
        padDeg: Double = 0.0,
    ): List<LiveChargerStatus> {
        if (stations.isEmpty()) return emptyList()
        val south = (box.south - padDeg).coerceAtLeast(-90.0)
        val north = (box.north + padDeg).coerceAtMost(90.0)
        val west = (box.west - padDeg).coerceAtLeast(-180.0)
        val east = (box.east + padDeg).coerceAtMost(180.0)
        val minLatCell = cellOf(south)
        val maxLatCell = cellOf(north)
        val minLonCell = cellOf(west)
        val maxLonCell = cellOf(east)
        val out = ArrayList<LiveChargerStatus>()
        for (latC in minLatCell..maxLatCell) {
            for (lonC in minLonCell..maxLonCell) {
                val bucket = grid[cellKey(latC, lonC)] ?: continue
                for (station in bucket) {
                    if (station.point.lat in south..north && station.point.lon in west..east) {
                        out.add(station)
                    }
                }
            }
        }
        return out
    }

    /** Returns all stations within [radiusMeters] of [point]. */
    fun near(
        point: GeoPoint,
        radiusMeters: Double,
    ): List<LiveChargerStatus> {
        val latPad = radiusMeters / 111_000.0 + 0.002
        val lonPad = radiusMeters / 60_000.0 + 0.002
        val candidates =
            inBox(
                GeoBox(
                    west = point.lon - lonPad,
                    south = point.lat - latPad,
                    east = point.lon + lonPad,
                    north = point.lat + latPad,
                ),
            )
        return candidates.filter { distanceMeters(point, it.point) <= radiusMeters }
    }

    private fun cellOf(deg: Double): Int = floor(deg / GRID_STEP_DEG).toInt()

    private fun cellKey(
        latCell: Int,
        lonCell: Int,
    ): Long = (latCell.toLong() shl 32) or (lonCell.toLong() and 0xFFFF_FFFFL)
}

/** Maps an OCPI `connector_type` + `connector_format` pair to a normalized [ChargerPlug] key and label. */
internal fun mapOcpiConnector(
    connectorType: String?,
    connectorFormat: String?,
): Pair<String, String> {
    val type = connectorType?.trim()?.uppercase()
    val format = connectorFormat?.trim()?.uppercase()
    val plug =
        when (type) {
            "IEC_62196_T2_COMBO" -> ChargerPlug.Type2Combo
            "IEC_62196_T2" -> if (format == "CABLE") ChargerPlug.Type2Cable else ChargerPlug.Type2
            "CHADEMO" -> ChargerPlug.Chademo
            "TESLA_S", "TESLA_R" -> ChargerPlug.TeslaSupercharger
            "DOMESTIC_F" -> ChargerPlug.Schuko
            "DOMESTIC_E" -> ChargerPlug.TypeE
            "DOMESTIC_J" -> ChargerPlug.TypeJ
            "IEC_60309_2_SINGLE_16" -> ChargerPlug.CeeBlue
            "IEC_60309_2_THREE_16" -> ChargerPlug.CeeRed16A
            "IEC_60309_2_THREE_32" -> ChargerPlug.CeeRed32A
            "IEC_62196_T1" -> ChargerPlug.Type1
            "IEC_62196_T1_COMBO" -> ChargerPlug.Type1Combo
            else -> null
        }
    if (plug != null) return plug.osmKey to plug.label
    val fallbackKey =
        type
            ?.lowercase()
            ?.replace('_', ' ')
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "other"
    val fallbackLabel =
        when (type) {
            "IEC_62196_T3C", "IEC_62196_T3A" -> "Type 3"
            null, "" -> "Connector"
            else -> fallbackKey.replaceFirstChar { it.uppercaseChar() }
        }
    return fallbackKey to fallbackLabel
}

/**
 * Streams an NDW `charging_point_locations.geojson` FeatureCollection from [source] without
 * materializing the ~38 MB JSON text or DOM tree in memory. Throws [IOException] if the stream is
 * not a valid GeoJSON FeatureCollection object with a `features` array.
 */
fun parseNdwChargerGeoJsonStream(
    source: BufferedSource,
    fetchedAtMs: Long,
    sourceName: String = ServerDefaults.ndwChargers.chipLabel ?: ServerDefaults.ndwChargers.label,
    sourceUrl: String = ServerDefaults.ndwChargers.url,
): ChargerStatusIndex {
    val reader = StreamingJsonReader(source)
    val safeUrl = httpLink(sourceUrl) ?: ServerDefaults.ndwChargers.url
    val defaultName = ServerDefaults.ndwChargers.chipLabel ?: ServerDefaults.ndwChargers.label
    val safeName = sourceName.trim().ifEmpty { defaultName }
    val stations = ArrayList<LiveChargerStatus>(4096)
    val internedOperators = HashMap<String, String>(256)
    var sawFeatures = false

    reader.expectChar('{')
    if (reader.peekNonWhitespace() != '}'.code) {
        while (true) {
            val key = reader.readString()
            reader.expectChar(':')
            if (key == "features") {
                sawFeatures = true
                reader.expectChar('[')
                if (reader.peekNonWhitespace() != ']'.code) {
                    while (true) {
                        parseFeature(reader, fetchedAtMs, safeName, safeUrl, internedOperators)?.let(stations::add)
                        val sep = reader.readNextPunctuation()
                        if (sep == ']'.code) break
                        if (sep != ','.code) throw IOException("Expected ',' or ']' in features array")
                    }
                } else {
                    reader.readByte()
                }
            } else {
                reader.skipValue()
            }
            val sep = reader.readNextPunctuation()
            if (sep == '}'.code) break
            if (sep != ','.code) throw IOException("Expected ',' or '}' in GeoJSON root")
        }
    } else {
        reader.readByte()
    }
    if (!sawFeatures) throw IOException("GeoJSON missing features array")
    return ChargerStatusIndex(
        stations = stations,
        fetchedAtMs = fetchedAtMs,
        sourceName = safeName,
        sourceUrl = safeUrl,
    )
}

private fun parseFeature(
    reader: StreamingJsonReader,
    fetchedAtMs: Long,
    sourceName: String,
    sourceUrl: String,
    internedOperators: MutableMap<String, String>,
): LiveChargerStatus? {
    var id: String? = null
    var lat: Double? = null
    var lon: Double? = null
    var operatorName: String? = null
    var suboperatorName: String? = null
    var ownerName: String? = null
    var address: String? = null
    var lastUpdatedSec: Long? = null
    val connectors = ArrayList<ChargerConnectorAvailability>(2)

    reader.expectChar('{')
    if (reader.peekNonWhitespace() != '}'.code) {
        while (true) {
            val key = reader.readString()
            reader.expectChar(':')
            when (key) {
                "id" -> {
                    id = reader.readNullableString()
                }

                "geometry" -> {
                    val coords = parsePointGeometry(reader)
                    if (coords != null) {
                        lat = coords.first
                        lon = coords.second
                    }
                }

                "properties" -> {
                    if (reader.peekNonWhitespace() == 'n'.code) {
                        reader.readNull()
                    } else {
                        reader.expectChar('{')
                        if (reader.peekNonWhitespace() != '}'.code) {
                            while (true) {
                                val pKey = reader.readString()
                                reader.expectChar(':')
                                when (pKey) {
                                    "operator_name" -> {
                                        operatorName = reader.readNullableString()?.trim()?.ifEmpty { null }
                                    }

                                    "suboperator_name" -> {
                                        suboperatorName = reader.readNullableString()?.trim()?.ifEmpty { null }
                                    }

                                    "owner_name" -> {
                                        ownerName = reader.readNullableString()?.trim()?.ifEmpty { null }
                                    }

                                    "address" -> {
                                        address = reader.readNullableString()?.trim()?.ifEmpty { null }
                                    }

                                    "last_updated" -> {
                                        lastUpdatedSec =
                                            reader
                                                .readNullableString()
                                                ?.let { raw -> runCatching { Instant.parse(raw).epochSeconds }.getOrNull() }
                                    }

                                    "availabilities" -> {
                                        parseAvailabilities(reader, connectors)
                                    }

                                    else -> {
                                        reader.skipValue()
                                    }
                                }
                                val sep = reader.readNextPunctuation()
                                if (sep == '}'.code) break
                                if (sep != ','.code) throw IOException("Expected ',' or '}' in properties")
                            }
                        } else {
                            reader.readByte()
                        }
                    }
                }

                else -> {
                    reader.skipValue()
                }
            }
            val sep = reader.readNextPunctuation()
            if (sep == '}'.code) break
            if (sep != ','.code) throw IOException("Expected ',' or '}' in feature")
        }
    } else {
        reader.readByte()
    }

    val safeLat = lat?.takeIf { it.isFinite() && it in -90.0..90.0 } ?: return null
    val safeLon = lon?.takeIf { it.isFinite() && it in -180.0..180.0 } ?: return null
    val mergedConnectors = mergeAndSortConnectors(connectors)
    if (mergedConnectors.isEmpty()) return null
    val rawOp = operatorName ?: suboperatorName ?: ownerName
    val operator = rawOp?.let { internedOperators.getOrPut(it) { it } }
    val stationId = id?.trim()?.takeIf { it.isNotEmpty() } ?: "${safeLat}_$safeLon"
    return LiveChargerStatus(
        stationId = stationId,
        point = GeoPoint(safeLat, safeLon),
        operator = operator,
        address = address,
        connectors = mergedConnectors,
        lastUpdatedEpochSec = lastUpdatedSec,
        fetchedAtMs = fetchedAtMs,
        sourceName = sourceName,
        sourceUrl = sourceUrl,
    )
}

private fun parsePointGeometry(reader: StreamingJsonReader): Pair<Double, Double>? {
    if (reader.peekNonWhitespace() == 'n'.code) {
        reader.readNull()
        return null
    }
    var type: String? = null
    var coords: Pair<Double, Double>? = null
    reader.expectChar('{')
    if (reader.peekNonWhitespace() != '}'.code) {
        while (true) {
            val key = reader.readString()
            reader.expectChar(':')
            when (key) {
                "type" -> {
                    type = reader.readNullableString()
                }

                "coordinates" -> {
                    coords =
                        if (type != null && type != "Point") {
                            reader.skipValue()
                            null
                        } else {
                            parseCoordPair(reader)
                        }
                }

                else -> {
                    reader.skipValue()
                }
            }
            val sep = reader.readNextPunctuation()
            if (sep == '}'.code) break
            if (sep != ','.code) throw IOException("Expected ',' or '}' in geometry")
        }
    } else {
        reader.readByte()
    }
    return if (type == null || type == "Point") coords else null
}

private fun parseCoordPair(reader: StreamingJsonReader): Pair<Double, Double>? {
    if (reader.peekNonWhitespace() == 'n'.code) {
        reader.readNull()
        return null
    }
    if (reader.peekNonWhitespace() != '['.code) {
        reader.skipValue()
        return null
    }
    reader.expectChar('[')
    if (reader.peekNonWhitespace() == ']'.code) {
        reader.readByte()
        return null
    }
    val numbers = ArrayList<Double>(2)
    var valid = true
    while (true) {
        val next = reader.peekNonWhitespace()
        if (next == '['.code || next == '{'.code) {
            // Non-Point geometries (e.g. Polygon) nest coordinate arrays; skip safely.
            reader.skipValue()
            valid = false
        } else {
            val v = reader.readNullableNumber()
            if (v != null && numbers.size < 2) numbers.add(v)
        }
        val sep = reader.readNextPunctuation()
        if (sep == ']'.code) break
        if (sep != ','.code) throw IOException("Expected ',' or ']' in coordinates")
    }
    return if (valid && numbers.size == 2) numbers[1] to numbers[0] else null
}

private fun parseAvailabilities(
    reader: StreamingJsonReader,
    out: MutableList<ChargerConnectorAvailability>,
) {
    if (reader.peekNonWhitespace() == 'n'.code) {
        reader.readNull()
        return
    }
    reader.expectChar('[')
    if (reader.peekNonWhitespace() == ']'.code) {
        reader.readByte()
        return
    }
    while (true) {
        if (reader.peekNonWhitespace() == 'n'.code) {
            reader.readNull()
        } else {
            var total = 0
            var available = 0
            var powerWatts: Double? = null
            var connectorType: String? = null
            var connectorFormat: String? = null
            reader.expectChar('{')
            if (reader.peekNonWhitespace() != '}'.code) {
                while (true) {
                    val key = reader.readString()
                    reader.expectChar(':')
                    when (key) {
                        "total" -> total = reader.readNullableNumber()?.toInt() ?: 0
                        "available" -> available = reader.readNullableNumber()?.toInt() ?: 0
                        "power_max" -> powerWatts = reader.readNullableNumber()
                        "connector_type" -> connectorType = reader.readNullableString()
                        "connector_format" -> connectorFormat = reader.readNullableString()
                        else -> reader.skipValue()
                    }
                    val sep = reader.readNextPunctuation()
                    if (sep == '}'.code) break
                    if (sep != ','.code) throw IOException("Expected ',' or '}' in availability")
                }
            } else {
                reader.readByte()
            }
            if (total > 0) {
                val (plugKey, plugLabel) = mapOcpiConnector(connectorType, connectorFormat)
                val kw =
                    powerWatts
                        ?.takeIf { it.isFinite() && it > 0.0 }
                        ?.let { it / 1000.0 }
                        ?.takeIf { it in MIN_CHARGER_POWER_KW..MAX_CHARGER_POWER_KW }
                out.add(
                    ChargerConnectorAvailability(
                        plugKey = plugKey,
                        label = plugLabel,
                        total = total,
                        available = available.coerceIn(0, total),
                        powerKw = kw,
                    ),
                )
            }
        }
        val sep = reader.readNextPunctuation()
        if (sep == ']'.code) break
        if (sep != ','.code) throw IOException("Expected ',' or ']' in availabilities")
    }
}

private fun mergeAndSortConnectors(raw: List<ChargerConnectorAvailability>): List<ChargerConnectorAvailability> {
    if (raw.isEmpty()) return emptyList()
    val grouped = LinkedHashMap<Pair<String, Long>, ChargerConnectorAvailability>(raw.size)
    for (entry in raw) {
        val powerTenths = entry.powerKw?.let { (it * 10.0).roundToLong() } ?: -1L
        val key = entry.plugKey to powerTenths
        val existing = grouped[key]
        if (existing == null) {
            grouped[key] = entry
        } else {
            grouped[key] =
                existing.copy(
                    total = existing.total + entry.total,
                    available = existing.available + entry.available,
                )
        }
    }
    return grouped.values.sortedWith(
        compareByDescending<ChargerConnectorAvailability> { it.powerKw ?: -1.0 }
            .thenBy { chargerPlugOrder(it.plugKey) }
            .thenBy { it.label },
    )
}

/**
 * Lightweight streaming JSON scanner over [BufferedSource] for large GeoJSON feeds.
 */
private class StreamingJsonReader(
    private val source: BufferedSource,
) {
    private var started = false

    fun peekNonWhitespace(): Int {
        skipWhitespace()
        if (source.exhausted()) throw EOFException("Unexpected end of JSON")
        return source.buffer[0].toInt() and 0xFF
    }

    fun readByte(): Int {
        if (source.exhausted()) throw EOFException("Unexpected end of JSON")
        return source.readByte().toInt() and 0xFF
    }

    fun expectChar(expected: Char) {
        val c = peekNonWhitespace()
        if (c != expected.code) throw IOException("Expected '$expected', got '${c.toChar()}'")
        source.readByte()
    }

    fun readNextPunctuation(): Int {
        val c = peekNonWhitespace()
        source.readByte()
        return c
    }

    fun readNull() {
        skipWhitespace()
        if (!source.rangeEquals(0L, NULL_BYTES)) throw IOException("Expected null")
        source.skip(4L)
    }

    fun readNullableString(): String? {
        val c = peekNonWhitespace()
        return if (c == 'n'.code) {
            readNull()
            null
        } else {
            readString()
        }
    }

    fun readNullableNumber(): Double? {
        val c = peekNonWhitespace()
        if (c == 'n'.code) {
            readNull()
            return null
        }
        val sb = StringBuilder(16)
        while (!source.exhausted()) {
            val b = source.buffer[0].toInt() and 0xFF
            if (b in '0'.code..'9'.code || b == '-'.code || b == '+'.code || b == '.'.code || b == 'e'.code || b == 'E'.code) {
                source.readByte()
                sb.append(b.toChar())
            } else {
                break
            }
        }
        if (sb.isEmpty()) throw IOException("Expected number")
        return sb.toString().toDoubleOrNull()
    }

    fun readString(): String {
        expectChar('"')
        val sb = StringBuilder()
        while (true) {
            if (source.exhausted()) throw EOFException("Unterminated JSON string")
            val b = source.readByte().toInt() and 0xFF
            when {
                b == '"'.code -> {
                    return sb.toString()
                }

                b == '\\'.code -> {
                    val esc = readByte()
                    when (esc) {
                        '"'.code -> {
                            sb.append('"')
                        }

                        '\\'.code -> {
                            sb.append('\\')
                        }

                        '/'.code -> {
                            sb.append('/')
                        }

                        'b'.code -> {
                            sb.append('\b')
                        }

                        'f'.code -> {
                            sb.append('\u000C')
                        }

                        'n'.code -> {
                            sb.append('\n')
                        }

                        'r'.code -> {
                            sb.append('\r')
                        }

                        't'.code -> {
                            sb.append('\t')
                        }

                        'u'.code -> {
                            val codeUnit = readHex4()
                            sb.append(codeUnit.toChar())
                        }

                        else -> {
                            throw IOException("Invalid JSON escape \\${esc.toChar()}")
                        }
                    }
                }

                b < 0x80 -> {
                    sb.append(b.toChar())
                }

                (b and 0xE0) == 0xC0 -> {
                    val b2 = readByte()
                    sb.append((((b and 0x1F) shl 6) or (b2 and 0x3F)).toChar())
                }

                (b and 0xF0) == 0xE0 -> {
                    val b2 = readByte()
                    val b3 = readByte()
                    sb.append((((b and 0x0F) shl 12) or ((b2 and 0x3F) shl 6) or (b3 and 0x3F)).toChar())
                }

                (b and 0xF8) == 0xF0 -> {
                    val b2 = readByte()
                    val b3 = readByte()
                    val b4 = readByte()
                    val cp = ((b and 0x07) shl 18) or ((b2 and 0x3F) shl 12) or ((b3 and 0x3F) shl 6) or (b4 and 0x3F)
                    val hi = ((cp - 0x10000) ushr 10) + 0xD800
                    val lo = ((cp - 0x10000) and 0x3FF) + 0xDC00
                    sb.append(hi.toChar())
                    sb.append(lo.toChar())
                }

                else -> {
                    throw IOException("Invalid UTF-8 byte in JSON string")
                }
            }
        }
    }

    fun skipValue() {
        when (peekNonWhitespace()) {
            '"'.code -> {
                skipString()
            }

            '{'.code -> {
                var depth = 0
                do {
                    when (peekNonWhitespace()) {
                        '"'.code -> {
                            skipString()
                        }

                        '{'.code -> {
                            readByte()
                            depth++
                        }

                        '}'.code -> {
                            readByte()
                            depth--
                        }

                        else -> {
                            readByte()
                        }
                    }
                } while (depth > 0)
            }

            '['.code -> {
                var depth = 0
                do {
                    when (peekNonWhitespace()) {
                        '"'.code -> {
                            skipString()
                        }

                        '['.code -> {
                            readByte()
                            depth++
                        }

                        ']'.code -> {
                            readByte()
                            depth--
                        }

                        else -> {
                            readByte()
                        }
                    }
                } while (depth > 0)
            }

            't'.code -> {
                if (!source.rangeEquals(0L, TRUE_BYTES)) throw IOException("Invalid boolean")
                source.skip(4L)
            }

            'f'.code -> {
                if (!source.rangeEquals(0L, FALSE_BYTES)) throw IOException("Invalid boolean")
                source.skip(5L)
            }

            'n'.code -> {
                readNull()
            }

            '-'.code, in '0'.code..'9'.code -> {
                readNullableNumber()
            }

            else -> {
                throw IOException("Unexpected JSON token")
            }
        }
    }

    private fun skipString() {
        expectChar('"')
        while (true) {
            if (source.exhausted()) throw EOFException("Unterminated JSON string")
            val b = source.readByte().toInt() and 0xFF
            if (b == '"'.code) return
            if (b == '\\'.code) {
                val esc = readByte()
                if (esc == 'u'.code) source.skip(4L)
            }
        }
    }

    private fun readHex4(): Int {
        var acc = 0
        repeat(4) {
            val b = readByte()
            val d =
                when (b) {
                    in '0'.code..'9'.code -> b - '0'.code
                    in 'a'.code..'f'.code -> b - 'a'.code + 10
                    in 'A'.code..'F'.code -> b - 'A'.code + 10
                    else -> throw IOException("Invalid unicode escape")
                }
            acc = (acc shl 4) or d
        }
        return acc
    }

    private fun skipWhitespace() {
        if (!started) {
            started = true
            if (source.rangeEquals(0L, UTF8_BOM)) {
                source.skip(3L)
            }
        }
        while (!source.exhausted()) {
            val b = source.buffer[0].toInt() and 0xFF
            if (b == ' '.code || b == '\t'.code || b == '\n'.code || b == '\r'.code) {
                source.readByte()
            } else {
                break
            }
        }
    }

    private companion object {
        val UTF8_BOM = okio.ByteString.of(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val NULL_BYTES = okio.ByteString.of('n'.code.toByte(), 'u'.code.toByte(), 'l'.code.toByte(), 'l'.code.toByte())
        val TRUE_BYTES = okio.ByteString.of('t'.code.toByte(), 'r'.code.toByte(), 'u'.code.toByte(), 'e'.code.toByte())
        val FALSE_BYTES =
            okio.ByteString.of('f'.code.toByte(), 'a'.code.toByte(), 'l'.code.toByte(), 's'.code.toByte(), 'e'.code.toByte())
    }
}
