package to.pubky.maps.place

import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import okio.BufferedSource
import okio.EOFException
import okio.IOException
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.distanceMeters
import kotlin.math.roundToLong
import kotlin.time.Instant

/** Freshness window for a live charger status feed before showing an `"Old"` indicator (30 minutes). */
internal const val CHARGER_STATUS_STALE_MS: Long = 30L * 60L * 1000L

/** Threshold past which a cached live charger status shows its check timestamp on search rows (5 minutes). */
internal const val CHARGER_STATUS_ROW_TIME_MS: Long = 5L * 60L * 1000L

private const val MIN_CHARGER_POWER_KW = 0.1
private const val MAX_CHARGER_POWER_KW = 1000.0
private const val MAX_CONNECTORS_PER_GROUP = 10_000
private const val MAX_CHARGER_EPOCH_SEC = 253_402_300_799L
private const val NO_UPDATED_EPOCH_SEC = Long.MIN_VALUE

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

    /** Check timestamp `"HH:mm"` shown on search/corridor rows when age is 5..30 min; null otherwise. */
    internal fun rowCheckTimeText(
        point: GeoPoint?,
        nowMillis: Long?,
        phoneZone: TimeZone = TimeZone.currentSystemDefault(),
    ): String? {
        val nowMs = nowMillis ?: return null
        val ageMs = nowMs - fetchedAtMs
        if (ageMs < CHARGER_STATUS_ROW_TIME_MS || isOld(nowMs)) return null
        val zone = point?.let(::placeTimeZone) ?: phoneZone
        val checkedAt = Instant.fromEpochMilliseconds(fetchedAtMs).toLocalDateTime(zone)
        return clock(checkedAt.hour * 60 + checkedAt.minute)
    }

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
            val existingPower = existing?.second
            val nextPower =
                when {
                    existingPower == null -> connector.powerKw
                    connector.powerKw == null -> existingPower
                    else -> maxOf(existingPower, connector.powerKw)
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

internal class CompactChargerStorage(
    val size: Int,
    val ids: Array<String>,
    val lats: DoubleArray,
    val lons: DoubleArray,
    val operatorIds: IntArray,
    val operatorTable: Array<String>,
    val addresses: Array<String?>,
    val lastUpdatedSec: LongArray,
    val connStart: IntArray,
    val connPlugIdx: ShortArray,
    val plugKeyTable: Array<String>,
    val plugLabelTable: Array<String>,
    val connTotal: IntArray,
    val connAvailable: IntArray,
    val connPowerKw: FloatArray,
    val cellKeys: LongArray,
    val cellStarts: IntArray,
    val gridStationIndices: IntArray,
)

/**
 * Compact spatial grid index of NDW EV charging locations backed by shared primitive arrays.
 * [fetchedAtMs], [sourceName], and [sourceUrl] live once on the index so 304 revalidations take O(1)
 * without copying ~76k station entries, and [LiveChargerStatus] objects are materialized only for
 * queried results.
 */
class ChargerStatusIndex private constructor(
    private val storage: CompactChargerStorage,
    val fetchedAtMs: Long,
    val sourceName: String,
    val sourceUrl: String,
) {
    constructor(
        stations: List<LiveChargerStatus>,
        fetchedAtMs: Long,
        sourceName: String,
        sourceUrl: String,
    ) : this(buildStorageFromList(stations), fetchedAtMs, sourceName, sourceUrl)

    /** Total number of indexed stations. */
    val size: Int get() = storage.size

    /** Materializes every station on demand (intended for tests; use [forEachInBox]/[forEachNear] in production). */
    val stations: List<LiveChargerStatus>
        get() = List(storage.size) { stationAt(it) }

    /** Returns a shallow copy sharing all station arrays with updated [fetchedAtMs], [sourceName], and [sourceUrl]. */
    fun withFetchedAt(
        fetchedAtMs: Long,
        sourceName: String = this.sourceName,
        sourceUrl: String = this.sourceUrl,
    ): ChargerStatusIndex = ChargerStatusIndex(storage, fetchedAtMs, sourceName, sourceUrl)

    internal fun stationIdAt(index: Int): String = storage.ids[index]

    internal fun latAt(index: Int): Double = storage.lats[index]

    internal fun lonAt(index: Int): Double = storage.lons[index]

    internal fun operatorAt(index: Int): String? {
        val opId = storage.operatorIds[index]
        return if (opId < 0) null else storage.operatorTable[opId]
    }

    /** Materializes a single [LiveChargerStatus] for station [index]. */
    internal fun stationAt(index: Int): LiveChargerStatus {
        val cStart = storage.connStart[index]
        val cEnd = storage.connStart[index + 1]
        val connectors =
            List(cEnd - cStart) { offset ->
                val ci = cStart + offset
                val pi = storage.connPlugIdx[ci].toInt()
                val kw = storage.connPowerKw[ci]
                ChargerConnectorAvailability(
                    plugKey = storage.plugKeyTable[pi],
                    label = storage.plugLabelTable[pi],
                    total = storage.connTotal[ci],
                    available = storage.connAvailable[ci],
                    powerKw = if (kw.isNaN()) null else kw.toDouble(),
                )
            }
        val updated = storage.lastUpdatedSec[index]
        return LiveChargerStatus(
            stationId = storage.ids[index],
            point = GeoPoint(storage.lats[index], storage.lons[index]),
            operator = operatorAt(index),
            address = storage.addresses[index],
            connectors = connectors,
            lastUpdatedEpochSec = if (updated == NO_UPDATED_EPOCH_SEC) null else updated,
            fetchedAtMs = fetchedAtMs,
            sourceName = sourceName,
            sourceUrl = sourceUrl,
        )
    }

    /** Visits every station index inside [box] (expanded by [padDeg] degrees). */
    internal inline fun forEachInBox(
        box: GeoBox,
        padDeg: Double = 0.0,
        visitor: (index: Int) -> Unit,
    ) {
        if (storage.size == 0) return
        val range = spatialCellRangeForDegrees(box, padDeg, DEFAULT_SPATIAL_GRID_STEP_DEG)
        for (latC in range.minLatCell..range.maxLatCell) {
            for (lonC in range.minLonCell..range.maxLonCell) {
                val cellPos = findCell(spatialCellKey(latC, lonC))
                if (cellPos < 0) continue
                val start = storage.cellStarts[cellPos]
                val end = storage.cellStarts[cellPos + 1]
                for (g in start until end) {
                    val idx = storage.gridStationIndices[g]
                    val lat = storage.lats[idx]
                    val lon = storage.lons[idx]
                    if (lat in range.south..range.north && lon in range.west..range.east) {
                        visitor(idx)
                    }
                }
            }
        }
    }

    /** Visits every station index within [radiusMeters] of [point]. */
    internal inline fun forEachNear(
        point: GeoPoint,
        radiusMeters: Double,
        visitor: (index: Int, distanceMeters: Double) -> Unit,
    ) {
        if (storage.size == 0) return
        val box = spatialExpandBox(point, radiusMeters)
        forEachInBox(box) { idx ->
            val d = distanceMeters(point, GeoPoint(storage.lats[idx], storage.lons[idx]))
            if (d <= radiusMeters) visitor(idx, d)
        }
    }

    /** Returns stations inside or near [box] (with optional [padDeg] margin). */
    fun inBox(
        box: GeoBox,
        padDeg: Double = 0.0,
    ): List<LiveChargerStatus> {
        if (storage.size == 0) return emptyList()
        val out = ArrayList<LiveChargerStatus>()
        forEachInBox(box, padDeg) { idx -> out.add(stationAt(idx)) }
        return out
    }

    /** Returns all stations within [radiusMeters] of [point]. */
    fun near(
        point: GeoPoint,
        radiusMeters: Double,
    ): List<LiveChargerStatus> {
        if (storage.size == 0) return emptyList()
        val out = ArrayList<LiveChargerStatus>()
        forEachNear(point, radiusMeters) { idx, _ -> out.add(stationAt(idx)) }
        return out
    }

    private fun findCell(key: Long): Int {
        val keys = storage.cellKeys
        var lo = 0
        var hi = keys.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val midVal = keys[mid]
            if (midVal < key) {
                lo = mid + 1
            } else if (midVal > key) {
                hi = mid - 1
            } else {
                return mid
            }
        }
        return -1
    }

    internal companion object {
        internal fun fromStorage(
            storage: CompactChargerStorage,
            fetchedAtMs: Long,
            sourceName: String,
            sourceUrl: String,
        ): ChargerStatusIndex = ChargerStatusIndex(storage, fetchedAtMs, sourceName, sourceUrl)
    }
}

private fun buildStorageFromList(stations: List<LiveChargerStatus>): CompactChargerStorage {
    val builder = ChargerIndexBuilder(initialCapacity = stations.size.coerceAtLeast(16))
    for (st in stations) {
        builder.addStation(
            id = st.stationId,
            lat = st.point.lat,
            lon = st.point.lon,
            operator = st.operator,
            address = st.address,
            lastUpdatedEpochSec = st.lastUpdatedEpochSec,
            connectors = st.connectors,
        )
    }
    return builder.build()
}

private class ChargerIndexBuilder(
    initialCapacity: Int = 4096,
) {
    private var size = 0
    private var ids = arrayOfNulls<String>(initialCapacity)
    private var lats = DoubleArray(initialCapacity)
    private var lons = DoubleArray(initialCapacity)
    private var operatorIds = IntArray(initialCapacity)
    private var addresses = arrayOfNulls<String>(initialCapacity)
    private var lastUpdatedSec = LongArray(initialCapacity)
    private var connStart = IntArray(initialCapacity + 1)

    private var connSize = 0
    private var connPlugIdx = ShortArray(initialCapacity)
    private var connTotal = IntArray(initialCapacity)
    private var connAvailable = IntArray(initialCapacity)
    private var connPowerKw = FloatArray(initialCapacity)

    private val operatorMap = HashMap<String, Int>(256)
    private val operatorList = ArrayList<String>(256)
    private val plugMap = HashMap<Pair<String, String>, Short>(32)
    private val plugKeys = ArrayList<String>(32)
    private val plugLabels = ArrayList<String>(32)

    fun addStation(
        id: String,
        lat: Double,
        lon: Double,
        operator: String?,
        address: String?,
        lastUpdatedEpochSec: Long?,
        connectors: List<ChargerConnectorAvailability>,
    ) {
        if (size == ids.size) growStations()
        val idx = size++
        ids[idx] = id
        lats[idx] = lat
        lons[idx] = lon
        operatorIds[idx] =
            if (operator == null) {
                -1
            } else {
                operatorMap.getOrPut(operator) {
                    val next = operatorList.size
                    operatorList.add(operator)
                    next
                }
            }
        addresses[idx] = address
        lastUpdatedSec[idx] = lastUpdatedEpochSec ?: NO_UPDATED_EPOCH_SEC
        connStart[idx] = connSize
        for (c in connectors) {
            if (connSize == connPlugIdx.size) growConnectors()
            val ci = connSize++
            val pIdx =
                plugMap.getOrPut(c.plugKey to c.label) {
                    val next = plugKeys.size.toShort()
                    plugKeys.add(c.plugKey)
                    plugLabels.add(c.label)
                    next
                }
            connPlugIdx[ci] = pIdx
            connTotal[ci] = c.total
            connAvailable[ci] = c.available
            connPowerKw[ci] = c.powerKw?.toFloat() ?: Float.NaN
        }
        connStart[size] = connSize
    }

    fun build(): CompactChargerStorage {
        val finalIds = Array(size) { checkNotNull(ids[it]) }
        val finalLats = lats.copyOf(size)
        val finalLons = lons.copyOf(size)
        val finalOpIds = operatorIds.copyOf(size)
        val finalAddrs = addresses.copyOf(size)
        val finalUpdated = lastUpdatedSec.copyOf(size)
        val finalConnStart = connStart.copyOf(size + 1)
        val (cellKeys, cellStarts, gridIndices) = buildCsrGrid(size, finalLats, finalLons)
        return CompactChargerStorage(
            size = size,
            ids = finalIds,
            lats = finalLats,
            lons = finalLons,
            operatorIds = finalOpIds,
            operatorTable = operatorList.toTypedArray(),
            addresses = finalAddrs,
            lastUpdatedSec = finalUpdated,
            connStart = finalConnStart,
            connPlugIdx = connPlugIdx.copyOf(connSize),
            plugKeyTable = plugKeys.toTypedArray(),
            plugLabelTable = plugLabels.toTypedArray(),
            connTotal = connTotal.copyOf(connSize),
            connAvailable = connAvailable.copyOf(connSize),
            connPowerKw = connPowerKw.copyOf(connSize),
            cellKeys = cellKeys,
            cellStarts = cellStarts,
            gridStationIndices = gridIndices,
        )
    }

    private fun growStations() {
        val newCap = (ids.size * 2).coerceAtLeast(16)
        ids = ids.copyOf(newCap)
        lats = lats.copyOf(newCap)
        lons = lons.copyOf(newCap)
        operatorIds = operatorIds.copyOf(newCap)
        addresses = addresses.copyOf(newCap)
        lastUpdatedSec = lastUpdatedSec.copyOf(newCap)
        connStart = connStart.copyOf(newCap + 1)
    }

    private fun growConnectors() {
        val newCap = (connPlugIdx.size * 2).coerceAtLeast(16)
        connPlugIdx = connPlugIdx.copyOf(newCap)
        connTotal = connTotal.copyOf(newCap)
        connAvailable = connAvailable.copyOf(newCap)
        connPowerKw = connPowerKw.copyOf(newCap)
    }
}

private fun buildCsrGrid(
    size: Int,
    lats: DoubleArray,
    lons: DoubleArray,
): Triple<LongArray, IntArray, IntArray> {
    if (size == 0) return Triple(LongArray(0), IntArray(1), IntArray(0))
    val stationKeys = LongArray(size)
    // Open-addressing hash table to discover unique cells without boxing Long keys.
    var tableCap = 16
    while (tableCap < size / 2 + 16) tableCap = tableCap shl 1
    val emptyMarker = Long.MIN_VALUE
    var hashKeys = LongArray(tableCap) { emptyMarker }
    var cellCount = 0
    for (i in 0 until size) {
        var key = spatialCellKey(spatialCellCoord(lats[i]), spatialCellCoord(lons[i]))
        if (key == emptyMarker) key = emptyMarker + 1L
        stationKeys[i] = key
        if (cellCount * 2 >= tableCap) {
            tableCap = tableCap shl 1
            val next = LongArray(tableCap) { emptyMarker }
            val mask = tableCap - 1
            for (k in hashKeys) {
                if (k == emptyMarker) continue
                var s = mix64(k) and mask
                while (next[s] != emptyMarker) s = (s + 1) and mask
                next[s] = k
            }
            hashKeys = next
        }
        val mask = tableCap - 1
        var s = mix64(key) and mask
        while (true) {
            val cur = hashKeys[s]
            if (cur == emptyMarker) {
                hashKeys[s] = key
                cellCount++
                break
            }
            if (cur == key) break
            s = (s + 1) and mask
        }
    }
    val cellKeys = LongArray(cellCount)
    var pos = 0
    for (k in hashKeys) {
        if (k != emptyMarker) cellKeys[pos++] = k
    }
    cellKeys.sort()

    val counts = IntArray(cellCount)
    val stationCellIdx = IntArray(size)
    for (i in 0 until size) {
        val ci = binarySearchLong(cellKeys, stationKeys[i])
        stationCellIdx[i] = ci
        counts[ci]++
    }
    val cellStarts = IntArray(cellCount + 1)
    for (c in 0 until cellCount) {
        cellStarts[c + 1] = cellStarts[c] + counts[c]
    }
    val offsets = cellStarts.copyOf(cellCount)
    val gridIndices = IntArray(size)
    for (i in 0 until size) {
        val ci = stationCellIdx[i]
        gridIndices[offsets[ci]++] = i
    }
    return Triple(cellKeys, cellStarts, gridIndices)
}

private fun mix64(z: Long): Int {
    var x = z xor (z ushr 30)
    x *= -4658895280553007687L
    x = x xor (x ushr 27)
    return (x xor (x ushr 31)).toInt()
}

private fun binarySearchLong(
    arr: LongArray,
    target: Long,
): Int {
    var lo = 0
    var hi = arr.size - 1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        val v = arr[mid]
        if (v < target) {
            lo = mid + 1
        } else if (v > target) {
            hi = mid - 1
        } else {
            return mid
        }
    }
    return -1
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
    val builder = ChargerIndexBuilder(initialCapacity = 4096)
    val connBuffer = ArrayList<ChargerConnectorAvailability>(4)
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
                        parseFeatureInto(reader, connBuffer, builder)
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
    return ChargerStatusIndex.fromStorage(
        storage = builder.build(),
        fetchedAtMs = fetchedAtMs,
        sourceName = safeName,
        sourceUrl = safeUrl,
    )
}

private fun parseFeatureInto(
    reader: StreamingJsonReader,
    connBuffer: MutableList<ChargerConnectorAvailability>,
    builder: ChargerIndexBuilder,
) {
    connBuffer.clear()
    var id: String? = null
    var lat: Double? = null
    var lon: Double? = null
    var operatorName: String? = null
    var suboperatorName: String? = null
    var ownerName: String? = null
    var address: String? = null
    var lastUpdatedSec: Long? = null

    reader.expectChar('{')
    if (reader.peekNonWhitespace() != '}'.code) {
        while (true) {
            val key = reader.readString()
            reader.expectChar(':')
            when (key) {
                "id" -> {
                    id = reader.readNullableScalarId()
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
                                                ?.takeIf { it in 0L..MAX_CHARGER_EPOCH_SEC }
                                    }

                                    "availabilities" -> {
                                        parseAvailabilities(reader, connBuffer)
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

    val safeLat = lat?.takeIf { it.isFinite() && it in -90.0..90.0 } ?: return
    val safeLon = lon?.takeIf { it.isFinite() && it in -180.0..180.0 } ?: return
    val mergedConnectors = mergeAndSortConnectors(connBuffer)
    if (mergedConnectors.isEmpty()) return
    val operator = operatorName ?: suboperatorName ?: ownerName
    val stationId = id?.trim()?.takeIf { it.isNotEmpty() } ?: "${safeLat}_$safeLon"
    builder.addStation(
        id = stationId,
        lat = safeLat,
        lon = safeLon,
        operator = operator,
        address = address,
        lastUpdatedEpochSec = lastUpdatedSec,
        connectors = mergedConnectors,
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
                        "total" -> {
                            total =
                                reader
                                    .readNullableNumber()
                                    ?.takeIf { it.isFinite() && it in 0.0..MAX_CONNECTORS_PER_GROUP.toDouble() }
                                    ?.toInt()
                                    ?: 0
                        }

                        "available" -> {
                            available =
                                reader
                                    .readNullableNumber()
                                    ?.takeIf { it.isFinite() && it in 0.0..MAX_CONNECTORS_PER_GROUP.toDouble() }
                                    ?.toInt()
                                    ?: 0
                        }

                        "power_max" -> {
                            powerWatts = reader.readNullableNumber()
                        }

                        "connector_type" -> {
                            connectorType = reader.readNullableString()
                        }

                        "connector_format" -> {
                            connectorFormat = reader.readNullableString()
                        }

                        else -> {
                            reader.skipValue()
                        }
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
    if (raw.size == 1) return listOf(raw[0])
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

    fun readNullableScalarId(): String? =
        when (peekNonWhitespace()) {
            'n'.code -> {
                readNull()
                null
            }

            '"'.code -> {
                readString()
            }

            '-'.code, in '0'.code..'9'.code -> {
                readNumberToken()
            }

            else -> {
                skipValue()
                null
            }
        }

    fun readNullableNumber(): Double? {
        val c = peekNonWhitespace()
        if (c == 'n'.code) {
            readNull()
            return null
        }
        return readNumberToken().toDoubleOrNull()
    }

    private fun readNumberToken(): String {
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
        return sb.toString()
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
