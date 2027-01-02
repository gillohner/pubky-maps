package to.pubky.maps.osm

import io.ktor.client.HttpClient
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.request.header
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import to.pubky.maps.config.ServerUrl
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.net.ResponseLimits
import to.pubky.maps.net.getLimited
import to.pubky.maps.net.isOfflineMode
import to.pubky.maps.net.putLimited
import to.pubky.maps.net.readLimitedText
import to.pubky.maps.place.formatOsmCoordinate
import to.pubky.maps.search.OsmPlaceCategory
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.categoryOf
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.search.normalizeForMatch
import kotlin.math.PI
import kotlin.math.cos

/** OpenStreetMap API v0.6 tag key/value length limit in Unicode characters. */
const val OSM_TAG_MAX_CHARS = 255

/** Maximum distance between queued edits grouped into a single OpenStreetMap changeset. */
internal const val OSM_CHANGESET_BATCH_METERS = 5_000.0

/** Ordered OSM primary feature tags moved to `disused:<key>` when marking a place closed for good. */
internal val PRIMARY_POI_KEYS =
    listOf("shop", "amenity", "tourism", "craft", "office", "leisure", "healthcare", "club")

/** OpenStreetMap site type whose overnight services ([OsmSiteService]) can be edited or added. */
enum class OsmSiteKind(
    val tag: OsmTag,
) {
    CaravanSite(OsmTag("tourism", "caravan_site")),
    CampSite(OsmTag("tourism", "camp_site")),
    Parking(OsmTag("amenity", "parking")),
}

/** Target OpenStreetMap element being corrected. */
data class OsmEditTarget(
    val osm: OsmId,
    val name: String? = null,
    val point: GeoPoint? = null,
    val siteKind: OsmSiteKind? = null,
)

/** Target coordinates and category for adding a missing OpenStreetMap place node. */
data class OsmCreateTarget(
    val point: GeoPoint,
    val name: String? = null,
    val categoryLabel: String? = null,
    val primaryKey: String,
    val primaryValue: String,
    val nearbyConfirmed: Boolean = false,
    val confirmedOsmIds: Set<String> = emptySet(),
)

/** An existing OpenStreetMap element found near a pin when checking for duplicates. */
data class OsmNearbyPlace(
    val osm: OsmId,
    val name: String? = null,
    val categoryLabel: String? = null,
    val primaryKey: String? = null,
    val primaryValue: String? = null,
    val point: GeoPoint,
    val distanceMeters: Double,
    val tags: Map<String, String> = emptyMap(),
) {
    val displayTitle: String
        get() = name?.trim()?.ifEmpty { null } ?: categoryLabel ?: osm.routeText
}

/** A nearby OpenStreetMap place paired with whether it likely matches what the user is adding. */
data class OsmNearbyMatch(
    val place: OsmNearbyPlace,
    val isLikelySame: Boolean,
)

/** Result of reading `/api/0.6/map?bbox=...` around a pin. */
sealed interface OsmNearbyFetchResult {
    data class Loaded(
        val places: List<OsmNearbyPlace>,
    ) : OsmNearbyFetchResult

    data object Unreachable : OsmNearbyFetchResult

    data object Failed : OsmNearbyFetchResult
}

/** One member of an OpenStreetMap relation, preserved unchanged when updating tags. */
data class OsmRelationMember(
    val type: String,
    val ref: Long,
    val role: String,
)

/** Live OpenStreetMap element snapshot fetched from `/api/0.6/<type>/<id>.json`. */
data class OsmElementSnapshot(
    val osm: OsmId,
    val version: Long,
    val visible: Boolean = true,
    val latText: String? = null,
    val lonText: String? = null,
    val nodeRefs: List<Long> = emptyList(),
    val members: List<OsmRelationMember> = emptyList(),
    val tags: Map<String, String> = emptyMap(),
)

/**
 * Only the tags the user chose to add, change, remove, or close for good—never the whole tag map,
 * so unrelated tags added or edited by other mappers stay intact.
 */
@Serializable
data class OsmEditPatch(
    val setTags: Map<String, String> = emptyMap(),
    val removeTags: Set<String> = emptySet(),
    val closedForGood: Boolean = false,
    /**
     * Exact values of the touched keys seen when the form opened (null = tag was absent). Empty
     * when the form opened offline without a live read.
     */
    val expectedOld: Map<String, String?> = emptyMap(),
    /** Primary POI tag key expected when [closedForGood] is true (single-tag form). */
    val expectedPrimaryKey: String? = null,
    val expectedPrimaryValue: String? = null,
    /** All primary POI tags expected when [closedForGood] is true. */
    val expectedPrimaryTags: Map<String, String> = emptyMap(),
    /** False when built offline without a live OpenStreetMap snapshot. */
    val hasBaseline: Boolean = true,
) {
    val isEmpty: Boolean
        get() = setTags.isEmpty() && removeTags.isEmpty() && !closedForGood

    internal fun effectiveExpectedPrimaryTags(): Map<String, String> =
        expectedPrimaryTags.ifEmpty {
            expectedPrimaryKey?.let { key -> expectedPrimaryValue?.let { mapOf(key to it) } }.orEmpty()
        }

    /** Applies only this patch to [tags], preserving every unknown or untouched tag. */
    fun applyTo(tags: Map<String, String>): Map<String, String> {
        val merged = tags.toMutableMap()
        if (closedForGood) {
            for ((key, value) in primaryPoiTags(merged)) {
                merged.remove(key)
                merged["disused:$key"] = value
            }
            merged.remove("opening_hours")
            return merged
        }
        removeTags.forEach { merged.remove(it) }
        for ((k, v) in setTags) {
            if (!hasBaseline) {
                val sibling = contactSiblingKey(k)
                if (sibling != null && !merged.containsKey(k) && merged[sibling] == v) continue
            }
            merged[k] = v
        }
        return merged
    }

    /** Whether [tags] already reflects everything in this patch. */
    fun isAlreadyAppliedTo(tags: Map<String, String>): Boolean {
        if (closedForGood) {
            return isAlreadyDisusedPoi(tags) && !tags.containsKey("opening_hours")
        }
        return setTags.all { (k, v) ->
            val sibling = if (!hasBaseline) contactSiblingKey(k) else null
            tags[k] == v || (sibling != null && !tags.containsKey(k) && tags[sibling] == v)
        } && removeTags.all { k -> !tags.containsKey(k) }
    }

    /** Combines [newer] on top of this patch so consecutive offline edits to the same object merge cleanly. */
    fun merge(newer: OsmEditPatch): OsmEditPatch {
        if (newer.isEmpty) return this
        if (newer.closedForGood) {
            val expected = effectiveExpectedPrimaryTags().ifEmpty { newer.effectiveExpectedPrimaryTags() }
            val first = expected.entries.firstOrNull()
            return OsmEditPatch(
                closedForGood = true,
                expectedPrimaryKey = first?.key,
                expectedPrimaryValue = first?.value,
                expectedPrimaryTags = expected,
                hasBaseline = hasBaseline && newer.hasBaseline,
            )
        }
        val combinedSet = (setTags - newer.removeTags) + newer.setTags
        val combinedRemove = (removeTags - newer.setTags.keys) + newer.removeTags
        // Keep the earliest seen baseline value for each key so conflict detection compares against live OSM.
        val combinedExpectedOld = newer.expectedOld + expectedOld
        // A later non-close edit means the place is open again (e.g. reopened on OSM).
        return OsmEditPatch(
            setTags = combinedSet,
            removeTags = combinedRemove,
            closedForGood = false,
            expectedOld = combinedExpectedOld,
            hasBaseline = hasBaseline && newer.hasBaseline,
        )
    }

    /**
     * Fills missing [expectedOld] entries for keys touched by this offline patch from what [prior]
     * (an earlier edit of the same place that already ran or is queued ahead) set or removed.
     */
    internal fun withPriorBaseline(prior: OsmEditPatch?): OsmEditPatch {
        if (prior == null || prior.isEmpty || hasBaseline || closedForGood) return this
        val extraExpected = linkedMapOf<String, String?>()
        for (key in setTags.keys + removeTags) {
            val checkKeys = listOfNotNull(key, contactSiblingKey(key))
            for (checkKey in checkKeys) {
                if (checkKey in expectedOld || checkKey in extraExpected) continue
                when {
                    checkKey in prior.setTags -> extraExpected[checkKey] = prior.setTags[checkKey]
                    checkKey in prior.removeTags -> extraExpected[checkKey] = null
                    prior.closedForGood && checkKey == "opening_hours" -> extraExpected[checkKey] = null
                }
            }
        }
        if (extraExpected.isEmpty()) return this
        return copy(expectedOld = expectedOld + extraExpected)
    }
}

/** One tag whose current value on OpenStreetMap changed since the user read the place. */
@Serializable
data class OsmTagConflict(
    val key: String,
    val label: String,
    val expectedOld: String?,
    val yourValue: String?,
    val currentOsmValue: String?,
)

/** Result of reading `/api/0.6/<type>/<id>.json` from OpenStreetMap. */
sealed interface OsmEditFetchResult {
    data class Loaded(
        val element: OsmElementSnapshot,
    ) : OsmEditFetchResult

    data object Deleted : OsmEditFetchResult

    data object Unreachable : OsmEditFetchResult

    data object Failed : OsmEditFetchResult
}

/** Result of sending a place correction or creation to OpenStreetMap API v0.6. */
sealed interface OsmEditAnswer {
    data class Sent(
        val newVersion: Long,
        val mergedTags: Map<String, String>,
        val createdOsm: OsmId? = null,
    ) : OsmEditAnswer

    data class Conflict(
        val liveElement: OsmElementSnapshot?,
        val conflicts: List<OsmTagConflict>,
    ) : OsmEditAnswer

    data class NearbyDuplicate(
        val matches: List<OsmNearbyPlace>,
    ) : OsmEditAnswer

    data object Deleted : OsmEditAnswer

    data class Refused(
        val reason: String,
    ) : OsmEditAnswer

    data object Unauthorized : OsmEditAnswer

    data object Unreachable : OsmEditAnswer

    data object Failed : OsmEditAnswer

    data object NoAnswer : OsmEditAnswer

    data object MaybeSent : OsmEditAnswer
}

/** One queued or single edit or place creation sent through [OsmEdits.submitBatch]. */
data class OsmEditBatchItem(
    val id: String,
    val target: OsmEditTarget? = null,
    val patch: OsmEditPatch,
    val comment: String,
    val surveyed: Boolean,
    val expectedServerUrl: String? = null,
    val expectedUserId: Long? = null,
    val expectedSignInId: String? = null,
    val createTarget: OsmCreateTarget? = null,
) {
    constructor(
        id: String,
        target: OsmEditTarget,
        patch: OsmEditPatch,
        comment: String,
        surveyed: Boolean,
        expectedServerUrl: String? = null,
        expectedUserId: Long? = null,
        expectedSignInId: String? = null,
    ) : this(
        id = id,
        target = target,
        patch = patch,
        comment = comment,
        surveyed = surveyed,
        expectedServerUrl = expectedServerUrl,
        expectedUserId = expectedUserId,
        expectedSignInId = expectedSignInId,
        createTarget = null,
    )

    val batchPoint: GeoPoint? get() = target?.point ?: createTarget?.point
    val batchPlaceName: String? get() = target?.name ?: createTarget?.name ?: createTarget?.categoryLabel
}

/** Reads and updates OpenStreetMap elements through OSM API v0.6. */
interface OsmEdits {
    suspend fun fetch(osm: OsmId): OsmEditFetchResult

    suspend fun fetchNearby(point: GeoPoint): OsmNearbyFetchResult = OsmNearbyFetchResult.Unreachable

    suspend fun submit(
        target: OsmEditTarget,
        patch: OsmEditPatch,
        comment: String,
        surveyed: Boolean,
    ): OsmEditAnswer = submitBatch(listOf(OsmEditBatchItem("single", target, patch, comment, surveyed)))["single"] ?: OsmEditAnswer.Failed

    suspend fun submitCreate(
        target: OsmCreateTarget,
        tags: Map<String, String>,
        comment: String,
        surveyed: Boolean,
    ): OsmEditAnswer =
        submitBatch(
            listOf(
                OsmEditBatchItem(
                    id = "single",
                    target = null,
                    patch = OsmEditPatch(setTags = tags),
                    comment = comment,
                    surveyed = surveyed,
                    createTarget = target,
                ),
            ),
        )["single"] ?: OsmEditAnswer.Failed

    suspend fun submitBatch(items: List<OsmEditBatchItem>): Map<String, OsmEditAnswer>
}

/** Finds all primary POI keys and values on [tags] in [PRIMARY_POI_KEYS] order. */
internal fun primaryPoiTags(tags: Map<String, String>): Map<String, String> =
    buildMap {
        for (key in PRIMARY_POI_KEYS) {
            val value = tags[key]?.trim()?.ifEmpty { null } ?: continue
            if (value.equals("no", ignoreCase = true)) continue
            put(key, value)
        }
    }

/** Finds the primary POI key and value on [tags], or null when none (or already `disused:*`). */
internal fun primaryPoiTag(tags: Map<String, String>): Pair<String, String>? =
    primaryPoiTags(tags).entries.firstOrNull()?.let { it.key to it.value }

/** True when [tags] already carries a `disused:<primary>` marker without an active primary POI tag. */
internal fun isAlreadyDisusedPoi(tags: Map<String, String>): Boolean =
    primaryPoiTag(tags) == null && PRIMARY_POI_KEYS.any { !tags["disused:$it"].isNullOrBlank() }

internal fun contactSiblingKey(key: String): String? =
    when (key) {
        "phone" -> "contact:phone"
        "contact:phone" -> "phone"
        "website" -> "contact:website"
        "contact:website" -> "website"
        else -> null
    }

/** Detects tag-level conflicts between [patch] and live OpenStreetMap [liveTags]. */
internal fun detectOsmConflicts(
    liveTags: Map<String, String>,
    patch: OsmEditPatch,
): List<OsmTagConflict> {
    val conflicts = mutableListOf<OsmTagConflict>()
    if (patch.closedForGood) {
        val livePrimaries = primaryPoiTags(liveTags)
        if (!patch.hasBaseline) {
            if (livePrimaries.isNotEmpty()) {
                val liveSummary = livePrimaries.entries.joinToString(", ") { "${it.key}=${it.value}" }
                conflicts +=
                    OsmTagConflict(
                        key = livePrimaries.keys.first(),
                        label = "Place status",
                        expectedOld = null,
                        yourValue = "Closed for good",
                        currentOsmValue = liveSummary,
                    )
            }
            return conflicts
        }
        val expected = patch.effectiveExpectedPrimaryTags()
        if (expected.isNotEmpty()) {
            val allAlreadyClosed =
                expected.keys.all { k -> liveTags[k].isNullOrBlank() && !liveTags["disused:$k"].isNullOrBlank() } &&
                    livePrimaries.isEmpty()
            if (!allAlreadyClosed && livePrimaries != expected) {
                val expectedSummary = expected.entries.joinToString(", ") { "${it.key}=${it.value}" }
                val liveSummary = livePrimaries.entries.joinToString(", ") { "${it.key}=${it.value}" }.ifEmpty { null }
                conflicts +=
                    OsmTagConflict(
                        key = expected.keys.first(),
                        label = "Place status",
                        expectedOld = expectedSummary,
                        yourValue = "Closed for good",
                        currentOsmValue = liveSummary,
                    )
            }
        }
        return conflicts
    }
    val seenConflictKeys = mutableSetOf<String>()
    for ((key, expected) in patch.expectedOld) {
        val touchedDirectly = key in patch.setTags || key in patch.removeTags
        val sibling = contactSiblingKey(key)
        val desired =
            when {
                touchedDirectly -> if (key in patch.removeTags) null else patch.setTags[key]
                sibling != null && sibling in patch.setTags -> patch.setTags[sibling]
                sibling != null && sibling in patch.removeTags -> null
                else -> continue
            }
        val actual = liveTags[key]?.trim()?.ifEmpty { null }
        if (actual == desired) continue
        if (actual != expected?.trim()?.ifEmpty { null }) {
            if (seenConflictKeys.add(key)) {
                conflicts +=
                    OsmTagConflict(
                        key = key,
                        label = osmTagLabel(key),
                        expectedOld = expected,
                        yourValue = desired,
                        currentOsmValue = actual,
                    )
            }
        }
    }
    if (!patch.hasBaseline) {
        for (key in patch.setTags.keys + patch.removeTags) {
            val desired = if (key in patch.removeTags) null else patch.setTags[key]
            val checkKeys = listOfNotNull(key, contactSiblingKey(key))
            for (checkKey in checkKeys) {
                if (checkKey in patch.expectedOld) continue
                val actual = liveTags[checkKey]?.trim()?.ifEmpty { null }
                if (actual != null && actual != desired && seenConflictKeys.add(checkKey)) {
                    conflicts +=
                        OsmTagConflict(
                            key = checkKey,
                            label = osmTagLabel(key),
                            expectedOld = null,
                            yourValue = desired,
                            currentOsmValue = actual,
                        )
                }
            }
        }
    }
    return conflicts
}

internal fun osmElementJsonUrl(
    server: String,
    osm: OsmId,
): String =
    URLBuilder(server.trimEnd('/'))
        .apply {
            appendPathSegments("api", "0.6", osm.type.name.lowercase(), "${osm.id}.json")
        }.buildString()

internal fun osmElementXmlUrl(
    server: String,
    osm: OsmId,
): String =
    URLBuilder(server.trimEnd('/'))
        .apply {
            appendPathSegments("api", "0.6", osm.type.name.lowercase(), osm.id.toString())
        }.buildString()

internal fun osmChangesetCreateUrl(server: String): String =
    URLBuilder(server.trimEnd('/')).apply { appendPathSegments("api", "0.6", "changeset", "create") }.buildString()

internal fun osmChangesetCloseUrl(
    server: String,
    changesetId: Long,
): String =
    URLBuilder(server.trimEnd('/'))
        .apply {
            appendPathSegments("api", "0.6", "changeset", changesetId.toString(), "close")
        }.buildString()

internal fun osmNodeCreateUrl(server: String): String =
    URLBuilder(server.trimEnd('/')).apply { appendPathSegments("api", "0.6", "node", "create") }.buildString()

internal fun osmMapBboxUrl(
    server: String,
    point: GeoPoint,
): String {
    val halfLat = 0.0005
    val cosLat = cos(point.lat * PI / 180.0).coerceAtLeast(0.1)
    val halfLon = (halfLat / cosLat).coerceIn(0.0005, 0.005)
    val minLon = formatOsmCoordinate((point.lon - halfLon).coerceIn(-180.0, 179.999))
    val maxLon = formatOsmCoordinate((point.lon + halfLon).coerceIn(-179.999, 180.0))
    val minLat = formatOsmCoordinate((point.lat - halfLat).coerceIn(-85.0, 84.999))
    val maxLat = formatOsmCoordinate((point.lat + halfLat).coerceIn(-84.999, 85.0))
    return URLBuilder(server.trimEnd('/'))
        .apply {
            appendPathSegments("api", "0.6", "map")
            parameters.append("bbox", "$minLon,$minLat,$maxLon,$maxLat")
        }.buildString()
}

internal fun xmlEscape(value: String): String =
    buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                '\t' -> append("&#9;")
                '\n' -> append("&#10;")
                '\r' -> append("&#13;")
                else -> if (ch.code >= 0x20) append(ch)
            }
        }
    }

internal fun changesetCreateXml(
    appVersion: String,
    comment: String,
    surveyed: Boolean,
): String =
    buildString {
        val createdBy = "Pubky Maps ${appVersion.trim().ifEmpty { "0" }}".take(OSM_TAG_MAX_CHARS)
        val cleanComment = comment.trim().ifEmpty { "Update place details" }.take(OSM_TAG_MAX_CHARS)
        append("<osm><changeset>")
        append("<tag k=\"created_by\" v=\"${xmlEscape(createdBy)}\"/>")
        append("<tag k=\"comment\" v=\"${xmlEscape(cleanComment)}\"/>")
        if (surveyed) append("<tag k=\"source\" v=\"survey\"/>")
        append("</changeset></osm>")
    }

internal fun elementUpdateXml(
    snapshot: OsmElementSnapshot,
    changesetId: Long,
    mergedTags: Map<String, String>,
): String =
    buildString {
        val typeTag =
            snapshot.osm.type.name
                .lowercase()
        append("<osm><$typeTag id=\"${snapshot.osm.id}\" changeset=\"$changesetId\" version=\"${snapshot.version}\"")
        if (snapshot.osm.type == OsmType.Node) {
            append(" lat=\"${xmlEscape(snapshot.latText.orEmpty())}\" lon=\"${xmlEscape(snapshot.lonText.orEmpty())}\"")
        }
        append(">")
        if (snapshot.osm.type == OsmType.Way) {
            for (nodeId in snapshot.nodeRefs) {
                append("<nd ref=\"$nodeId\"/>")
            }
        } else if (snapshot.osm.type == OsmType.Relation) {
            for (member in snapshot.members) {
                append(
                    "<member type=\"${xmlEscape(member.type)}\" ref=\"${member.ref}\" role=\"${xmlEscape(member.role)}\"/>",
                )
            }
        }
        for ((k, v) in mergedTags.entries.sortedBy { it.key }) {
            append("<tag k=\"${xmlEscape(k)}\" v=\"${xmlEscape(v)}\"/>")
        }
        append("</$typeTag></osm>")
    }

internal fun nodeCreateXml(
    point: GeoPoint,
    changesetId: Long,
    tags: Map<String, String>,
): String =
    buildString {
        append(
            "<osm><node changeset=\"$changesetId\" lat=\"${formatOsmCoordinate(point.lat)}\" lon=\"${formatOsmCoordinate(point.lon)}\">",
        )
        for ((k, v) in tags.entries.sortedBy { it.key }) {
            append("<tag k=\"${xmlEscape(k)}\" v=\"${xmlEscape(v)}\"/>")
        }
        append("</node></osm>")
    }

private val NON_PLACE_LINEAR_HIGHWAYS =
    setOf(
        "motorway",
        "trunk",
        "primary",
        "secondary",
        "tertiary",
        "unclassified",
        "residential",
        "living_street",
        "service",
        "pedestrian",
        "track",
        "footway",
        "cycleway",
        "path",
        "steps",
    )

internal fun parseOsmNearbyMapJson(
    body: String,
    origin: GeoPoint,
    maxDistanceMeters: Double = 60.0,
): List<OsmNearbyPlace>? {
    val root = runCatching { osmEditJson.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
    val elements = root["elements"] as? JsonArray ?: return null

    val nodePoints = HashMap<Long, GeoPoint>()
    val wayCenters = HashMap<Long, GeoPoint>()
    val parsedObjects = ArrayList<JsonObject>(elements.size)

    for (raw in elements) {
        val el = raw as? JsonObject ?: continue
        parsedObjects += el
        val type = (el["type"] as? JsonPrimitive)?.contentOrNull
        val visible = (el["visible"] as? JsonPrimitive)?.booleanOrNull ?: true
        if (type == "node" && visible) {
            val id = (el["id"] as? JsonPrimitive)?.longOrNull ?: continue
            val lat = (el["lat"] as? JsonPrimitive)?.doubleOrNull ?: continue
            val lon = (el["lon"] as? JsonPrimitive)?.doubleOrNull ?: continue
            val point = geoPointOrNull(lat, lon) ?: continue
            nodePoints[id] = point
        }
    }

    for (el in parsedObjects) {
        val type = (el["type"] as? JsonPrimitive)?.contentOrNull
        val visible = (el["visible"] as? JsonPrimitive)?.booleanOrNull ?: true
        if (type == "way" && visible) {
            val id = (el["id"] as? JsonPrimitive)?.longOrNull ?: continue
            val rawNodes = el["nodes"] as? JsonArray ?: continue
            var latSum = 0.0
            var lonSum = 0.0
            var count = 0
            for (n in rawNodes) {
                val nId = (n as? JsonPrimitive)?.longOrNull ?: continue
                val pt = nodePoints[nId] ?: continue
                latSum += pt.lat
                lonSum += pt.lon
                count++
            }
            if (count > 0) {
                geoPointOrNull(latSum / count, lonSum / count)?.let { wayCenters[id] = it }
            }
        }
    }

    val places = mutableListOf<OsmNearbyPlace>()
    for (el in parsedObjects) {
        val visible = (el["visible"] as? JsonPrimitive)?.booleanOrNull ?: true
        if (!visible) continue
        val typeName = (el["type"] as? JsonPrimitive)?.contentOrNull ?: continue
        val osmType =
            when (typeName) {
                "node" -> OsmType.Node
                "way" -> OsmType.Way
                "relation" -> OsmType.Relation
                else -> continue
            }
        val id = (el["id"] as? JsonPrimitive)?.longOrNull ?: continue
        val tags =
            (el["tags"] as? JsonObject)
                ?.entries
                ?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }
                ?.toMap()
                .orEmpty()
        if (tags.isEmpty()) continue
        val primary = primaryPoiTag(tags)
        val hasName = !tags["name"].isNullOrBlank()
        val isRoadOrTrack =
            tags["highway"] in NON_PLACE_LINEAR_HIGHWAYS || tags["waterway"] != null || tags["railway"] in setOf("rail", "tram", "subway")
        if (primary == null && (!hasName || isRoadOrTrack)) continue

        val point =
            when (osmType) {
                OsmType.Node -> {
                    nodePoints[id]
                }

                OsmType.Way -> {
                    wayCenters[id]
                }

                OsmType.Relation -> {
                    val members = el["members"] as? JsonArray
                    var latSum = 0.0
                    var lonSum = 0.0
                    var count = 0
                    if (members != null) {
                        for (m in members) {
                            val obj = m as? JsonObject ?: continue
                            val mType = (obj["type"] as? JsonPrimitive)?.contentOrNull ?: continue
                            val mRef = (obj["ref"] as? JsonPrimitive)?.longOrNull ?: continue
                            val pt =
                                when (mType) {
                                    "node" -> nodePoints[mRef]
                                    "way" -> wayCenters[mRef]
                                    else -> null
                                } ?: continue
                            latSum += pt.lat
                            lonSum += pt.lon
                            count++
                        }
                    }
                    if (count > 0) geoPointOrNull(latSum / count, lonSum / count) else null
                }
            } ?: continue

        val dist = distanceMeters(origin, point)
        if (dist > maxDistanceMeters) continue
        val label =
            primary?.let { categoryOf(it.first, it.second, photonType = null) }
                ?: tags["public_transport"]?.let { categoryOf("public_transport", it, photonType = null) }
                ?: tags["building"]?.let { categoryOf("building", it, photonType = null) }
        places +=
            OsmNearbyPlace(
                osm = OsmId(osmType, id),
                name = tags["name"]?.trim()?.ifEmpty { null },
                categoryLabel = label,
                primaryKey = primary?.first,
                primaryValue = primary?.second,
                point = point,
                distanceMeters = dist,
                tags = tags,
            )
    }
    return places.sortedBy { it.distanceMeters }
}

/** Scores [places] against the user's chosen [category] and typed [name] to spot likely duplicates. */
fun findNearbyPlaceMatches(
    places: List<OsmNearbyPlace>,
    category: OsmPlaceCategory?,
    name: String,
): List<OsmNearbyMatch> {
    val normName = normalizeForMatch(name)
    val inputWords = normName.split(' ').filter { it.length >= 2 }.toSet()
    return places
        .map { place ->
            val normPlace = place.name?.let(::normalizeForMatch).orEmpty()
            val placeWords = normPlace.split(' ').filter { it.length >= 2 }.toSet()
            val nameMatch =
                normName.isNotEmpty() &&
                    normPlace.isNotEmpty() &&
                    (
                        normPlace == normName ||
                            (normName.length >= 4 && normPlace.contains(normName)) ||
                            (normPlace.length >= 4 && normName.contains(normPlace)) ||
                            (
                                inputWords.isNotEmpty() &&
                                    placeWords.isNotEmpty() &&
                                    inputWords.intersect(placeWords).size.toDouble() / maxOf(inputWords.size, placeWords.size) >= 0.6
                            )
                    )
            val samePrimary =
                category != null &&
                    (
                        place.tags[category.tag.key] == category.tag.value ||
                            (place.primaryKey == category.tag.key && place.primaryValue == category.tag.value)
                    )
            val likelySame =
                nameMatch ||
                    (samePrimary && place.distanceMeters <= 35.0 && (normName.isEmpty() || normPlace.isEmpty() || nameMatch))
            OsmNearbyMatch(place = place, isLikelySame = likelySame)
        }.sortedWith(compareByDescending<OsmNearbyMatch> { it.isLikelySame }.thenBy { it.place.distanceMeters })
}

private const val CREATED_NODE_MATCH_METERS = 2.0

/** Finds an OpenStreetMap node at [point] carrying the same [tags] as an unconfirmed creation upload. */
internal fun findCreatedNodeMatch(
    places: List<OsmNearbyPlace>,
    point: GeoPoint,
    tags: Map<String, String>,
): OsmNearbyPlace? {
    if (tags.isEmpty()) return null
    return places
        .filter { place ->
            place.osm.type == OsmType.Node &&
                distanceMeters(point, place.point) <= CREATED_NODE_MATCH_METERS &&
                tags.all { (k, v) -> place.tags[k]?.trim() == v.trim() }
        }.sortedWith(compareByDescending<OsmNearbyPlace> { it.tags == tags }.thenBy { distanceMeters(point, it.point) })
        .firstOrNull()
}

private val osmEditJson =
    Json {
        ignoreUnknownKeys = true
    }

internal fun parseOsmElementJson(
    osm: OsmId,
    body: String,
): OsmElementSnapshot? {
    val root = runCatching { osmEditJson.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
    val elements = root["elements"] as? JsonArray ?: return null
    val el = elements.firstOrNull() as? JsonObject ?: return null
    val version = (el["version"] as? JsonPrimitive)?.longOrNull ?: return null
    val visible = (el["visible"] as? JsonPrimitive)?.booleanOrNull ?: true
    val tags =
        (el["tags"] as? JsonObject)
            ?.entries
            ?.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }
            ?.toMap()
            .orEmpty()
    if (!visible) {
        return OsmElementSnapshot(osm, version, visible = false, tags = tags)
    }
    return when (osm.type) {
        OsmType.Node -> {
            val latPrim = el["lat"] as? JsonPrimitive ?: return null
            val lonPrim = el["lon"] as? JsonPrimitive ?: return null
            val lat = latPrim.doubleOrNull ?: return null
            val lon = lonPrim.doubleOrNull ?: return null
            geoPointOrNull(lat, lon) ?: return null
            val latText = latPrim.contentOrNull ?: return null
            val lonText = lonPrim.contentOrNull ?: return null
            OsmElementSnapshot(osm, version, visible, latText = latText, lonText = lonText, tags = tags)
        }

        OsmType.Way -> {
            val rawNodes = el["nodes"] as? JsonArray ?: return null
            if (rawNodes.isEmpty()) return null
            val nodes = ArrayList<Long>(rawNodes.size)
            for (item in rawNodes) {
                val id = (item as? JsonPrimitive)?.longOrNull ?: return null
                nodes += id
            }
            OsmElementSnapshot(osm, version, visible, nodeRefs = nodes, tags = tags)
        }

        OsmType.Relation -> {
            val rawMembers = el["members"] as? JsonArray ?: return null
            val members = ArrayList<OsmRelationMember>(rawMembers.size)
            for (item in rawMembers) {
                val obj = item as? JsonObject ?: return null
                val mType = (obj["type"] as? JsonPrimitive)?.contentOrNull ?: return null
                val mRef = (obj["ref"] as? JsonPrimitive)?.longOrNull ?: return null
                val mRole = (obj["role"] as? JsonPrimitive)?.contentOrNull ?: ""
                members += OsmRelationMember(mType, mRef, mRole)
            }
            OsmElementSnapshot(osm, version, visible, members = members, tags = tags)
        }
    }
}

/** Groups consecutive batch items into nearby changeset batches (within 5 km and sharing [OsmEditBatchItem.surveyed]). */
internal fun groupNearbyEditBatches(items: List<OsmEditBatchItem>): List<List<OsmEditBatchItem>> {
    val batches = mutableListOf<MutableList<OsmEditBatchItem>>()
    for (item in items) {
        val targetBatch =
            batches.firstOrNull { batch ->
                val anchor = batch.first()
                if (anchor.surveyed != item.surveyed) return@firstOrNull false
                val p1 = anchor.batchPoint
                val p2 = item.batchPoint
                p1 != null && p2 != null && distanceMeters(p1, p2) <= OSM_CHANGESET_BATCH_METERS
            }
        if (targetBatch != null) {
            targetBatch += item
        } else {
            batches += mutableListOf(item)
        }
    }
    return batches
}

/**
 * Ktor OpenStreetMap API v0.6 client. Reads the live object right before writing, checks tag
 * conflicts, opens one changeset per nearby batch with `created_by=Pubky Maps <version>`,
 * `source=survey` only when the user said they saw it, preserves all unknown tags, and never
 * overwrites on HTTP 409.
 */
class HttpOsmEdits(
    private val client: HttpClient,
    private val appVersion: String,
    private val servers: suspend () -> List<String>,
    private val auth: suspend () -> OsmNoteAuth? = { null },
    private val onUnauthorized: (String) -> Unit = {},
) : OsmEdits {
    override suspend fun fetch(osm: OsmId): OsmEditFetchResult {
        val activeServers = servers()
        val authNow = auth()
        val candidates =
            if (authNow != null && activeServers.any { ServerUrl.parse(it) == ServerUrl.parse(authNow.serverUrl) }) {
                listOf(authNow.serverUrl)
            } else {
                activeServers
            }
        var reachedOne = false
        for (server in candidates) {
            when (val res = fetchFromServer(server, osm)) {
                is FetchOutcome.Loaded -> {
                    return OsmEditFetchResult.Loaded(res.snapshot)
                }

                FetchOutcome.Deleted -> {
                    return OsmEditFetchResult.Deleted
                }

                FetchOutcome.Unauthorized, FetchOutcome.Failed -> {
                    reachedOne = true
                }

                FetchOutcome.Unreachable -> {}
            }
        }
        return if (reachedOne) OsmEditFetchResult.Failed else OsmEditFetchResult.Unreachable
    }

    override suspend fun fetchNearby(point: GeoPoint): OsmNearbyFetchResult {
        val activeServers = servers()
        val authNow = auth()
        val candidates =
            if (authNow != null && activeServers.any { ServerUrl.parse(it) == ServerUrl.parse(authNow.serverUrl) }) {
                listOf(authNow.serverUrl)
            } else {
                activeServers
            }
        var reachedOne = false
        for (server in candidates) {
            when (val res = fetchNearbyFromServer(server, point)) {
                is NearbyOutcome.Loaded -> {
                    return OsmNearbyFetchResult.Loaded(res.places)
                }

                NearbyOutcome.Unauthorized, NearbyOutcome.Failed -> {
                    reachedOne = true
                }

                NearbyOutcome.Unreachable -> {}
            }
        }
        return if (reachedOne) OsmNearbyFetchResult.Failed else OsmNearbyFetchResult.Unreachable
    }

    override suspend fun submitBatch(items: List<OsmEditBatchItem>): Map<String, OsmEditAnswer> {
        if (items.isEmpty()) return emptyMap()
        val activeAuth = auth() ?: return items.associate { it.id to OsmEditAnswer.Unauthorized }
        val authParsed = ServerUrl.parse(activeAuth.serverUrl)
        val matchingServer = servers().firstOrNull { ServerUrl.parse(it) == authParsed }
        if (matchingServer == null) {
            return items.associate { it.id to OsmEditAnswer.Refused("Your OpenStreetMap sign-in is for another server") }
        }

        val results = mutableMapOf<String, OsmEditAnswer>()
        val readyItems = mutableListOf<OsmEditBatchItem>()
        val fetched = mutableMapOf<OsmId, FetchOutcome>()
        val projectedTags = mutableMapOf<OsmId, Map<String, String>>()
        val step1AppliedPrior = mutableMapOf<OsmId, OsmEditPatch>()
        val currentSnapshots = mutableMapOf<OsmId, OsmElementSnapshot>()
        val createdInBatch = mutableListOf<OsmNearbyPlace>()
        var batchCreateSeq = 0L

        // Step 1: read each distinct object (or nearby map box for creations) live right before writing.
        for ((itemIdx, item) in items.withIndex()) {
            if (!osmAccountMatches(item.expectedServerUrl, item.expectedUserId, item.expectedSignInId, activeAuth)) {
                results[item.id] = OsmEditAnswer.Unauthorized
                continue
            }
            val create = item.createTarget
            if (create != null) {
                if (item.patch.setTags.isEmpty() || create.primaryKey.isBlank() || create.primaryValue.isBlank()) {
                    results[item.id] = OsmEditAnswer.Refused("Missing required place type")
                    continue
                }
                when (val nearby = fetchNearbyFromServer(activeAuth.serverUrl, create.point, activeAuth.accessToken)) {
                    NearbyOutcome.Unauthorized -> {
                        onUnauthorized(activeAuth.accessToken)
                        for (i in itemIdx until items.size) {
                            val pending = items[i]
                            if (pending.id !in results) results[pending.id] = OsmEditAnswer.Unauthorized
                        }
                        return results
                    }

                    NearbyOutcome.Unreachable -> {
                        for (rest in items) {
                            if (rest.id !in results) results[rest.id] = OsmEditAnswer.Unreachable
                        }
                        return results
                    }

                    NearbyOutcome.Failed -> {
                        results[item.id] = OsmEditAnswer.Failed
                    }

                    is NearbyOutcome.Loaded -> {
                        val combined =
                            nearby.places +
                                createdInBatch.map { prior ->
                                    prior.copy(distanceMeters = distanceMeters(create.point, prior.point))
                                }
                        val cat =
                            OsmPlaceCategory(
                                tag = OsmTag(create.primaryKey, create.primaryValue),
                                label = create.categoryLabel ?: "",
                                allowsUnnamed = true,
                            )
                        val unconfirmedMatches =
                            findNearbyPlaceMatches(combined, cat, create.name.orEmpty())
                                .filter { match ->
                                    match.isLikelySame &&
                                        (!create.nearbyConfirmed || match.place.osm.routeText !in create.confirmedOsmIds)
                                }.map { it.place }
                        if (unconfirmedMatches.isNotEmpty()) {
                            results[item.id] = OsmEditAnswer.NearbyDuplicate(unconfirmedMatches)
                        } else {
                            batchCreateSeq++
                            createdInBatch +=
                                OsmNearbyPlace(
                                    osm = OsmId(OsmType.Node, -batchCreateSeq),
                                    name = create.name,
                                    categoryLabel = create.categoryLabel,
                                    primaryKey = create.primaryKey,
                                    primaryValue = create.primaryValue,
                                    point = create.point,
                                    distanceMeters = 0.0,
                                    tags = item.patch.setTags,
                                )
                            readyItems += item
                        }
                    }
                }
                continue
            }
            val editTarget = item.target
            if (editTarget == null) {
                results[item.id] = OsmEditAnswer.Failed
                continue
            }
            val outcome =
                fetched.getOrPut(editTarget.osm) {
                    fetchFromServer(activeAuth.serverUrl, editTarget.osm, activeAuth.accessToken)
                }
            when (outcome) {
                FetchOutcome.Unauthorized -> {
                    onUnauthorized(activeAuth.accessToken)
                    for (i in itemIdx until items.size) {
                        val pending = items[i]
                        if (pending.id !in results) results[pending.id] = OsmEditAnswer.Unauthorized
                    }
                    return results
                }

                FetchOutcome.Deleted -> {
                    results[item.id] = OsmEditAnswer.Deleted
                }

                FetchOutcome.Unreachable -> {
                    for (rest in items) {
                        if (rest.id !in results) results[rest.id] = OsmEditAnswer.Unreachable
                    }
                    return results
                }

                FetchOutcome.Failed -> {
                    results[item.id] = OsmEditAnswer.Failed
                }

                is FetchOutcome.Loaded -> {
                    if (editTarget.osm !in currentSnapshots) {
                        currentSnapshots[editTarget.osm] = outcome.snapshot
                    }
                    val baselineTags = projectedTags[editTarget.osm] ?: outcome.snapshot.tags
                    val effectivePatch = item.patch.withPriorBaseline(step1AppliedPrior[editTarget.osm])
                    val conflicts = detectOsmConflicts(baselineTags, effectivePatch)
                    if (conflicts.isNotEmpty()) {
                        results[item.id] = OsmEditAnswer.Conflict(outcome.snapshot, conflicts)
                    } else if (
                        effectivePatch.closedForGood &&
                        primaryPoiTag(baselineTags) == null &&
                        !isAlreadyDisusedPoi(baselineTags)
                    ) {
                        results[item.id] = OsmEditAnswer.Refused("This place cannot be marked closed from the app")
                    } else {
                        val merged = effectivePatch.applyTo(baselineTags)
                        if (merged == baselineTags) {
                            results[item.id] = OsmEditAnswer.Sent(outcome.snapshot.version, merged)
                        } else {
                            projectedTags[editTarget.osm] = merged
                            step1AppliedPrior[editTarget.osm] =
                                step1AppliedPrior[editTarget.osm]?.merge(effectivePatch) ?: effectivePatch
                            readyItems += item
                        }
                    }
                }
            }
        }

        // Step 2: group ready edits within 5 km and same survey flag into one changeset per batch.
        val uploadBatches = groupNearbyEditBatches(readyItems)
        val step2AppliedPrior = mutableMapOf<OsmId, OsmEditPatch>()

        fun fillRemaining(
            batchIndex: Int,
            itemStartIndex: Int,
            answer: OsmEditAnswer,
        ) {
            for (bIdx in batchIndex until uploadBatches.size) {
                val start = if (bIdx == batchIndex) itemStartIndex else 0
                val batchItems = uploadBatches[bIdx]
                for (i in start until batchItems.size) {
                    val pending = batchItems[i]
                    if (pending.id !in results) results[pending.id] = answer
                }
            }
        }

        for ((batchIndex, batch) in uploadBatches.withIndex()) {
            val batchComment =
                if (batch.size == 1) {
                    batch.single().comment
                } else {
                    val hasCreate = batch.any { it.createTarget != null }
                    val hasEdit = batch.any { it.target != null }
                    val verb =
                        when {
                            hasCreate && hasEdit -> "Update and add"
                            hasCreate -> "Add"
                            else -> "Update"
                        }
                    val firstPlace =
                        batch
                            .first()
                            .batchPlaceName
                            ?.trim()
                            ?.ifEmpty { null }
                    if (firstPlace != null) {
                        "$verb ${batch.size} places near $firstPlace"
                    } else {
                        "$verb ${batch.size} places"
                    }
                }
            val surveyed = batch.first().surveyed
            when (val cs = createChangeset(activeAuth, batchComment, surveyed)) {
                is ChangesetOutcome.Unauthorized -> {
                    onUnauthorized(activeAuth.accessToken)
                    fillRemaining(batchIndex, 0, OsmEditAnswer.Unauthorized)
                    return results
                }

                is ChangesetOutcome.Refused -> {
                    batch.forEach { results[it.id] = OsmEditAnswer.Refused(cs.reason) }
                }

                ChangesetOutcome.Unreachable -> {
                    fillRemaining(batchIndex, 0, OsmEditAnswer.Unreachable)
                    return results
                }

                ChangesetOutcome.Failed -> {
                    batch.forEach { results[it.id] = OsmEditAnswer.Failed }
                }

                is ChangesetOutcome.Created -> {
                    val csId = cs.id
                    try {
                        for ((itemIdx, item) in batch.withIndex()) {
                            val create = item.createTarget
                            if (create != null) {
                                val answer = uploadNewNode(activeAuth, csId, create, item.patch.setTags)
                                results[item.id] = answer
                                when (answer) {
                                    OsmEditAnswer.Unauthorized -> {
                                        onUnauthorized(activeAuth.accessToken)
                                        fillRemaining(batchIndex, itemIdx + 1, OsmEditAnswer.Unauthorized)
                                        return results
                                    }

                                    OsmEditAnswer.Unreachable -> {
                                        fillRemaining(batchIndex, itemIdx + 1, OsmEditAnswer.Unreachable)
                                        return results
                                    }

                                    else -> {}
                                }
                                continue
                            }
                            val editTarget = item.target ?: continue
                            val snapshot = currentSnapshots.getValue(editTarget.osm)
                            val effectivePatch = item.patch.withPriorBaseline(step2AppliedPrior[editTarget.osm])
                            val conflicts = detectOsmConflicts(snapshot.tags, effectivePatch)
                            if (conflicts.isNotEmpty()) {
                                results[item.id] = OsmEditAnswer.Conflict(snapshot, conflicts)
                                continue
                            }
                            if (
                                effectivePatch.closedForGood &&
                                primaryPoiTag(snapshot.tags) == null &&
                                !isAlreadyDisusedPoi(snapshot.tags)
                            ) {
                                results[item.id] = OsmEditAnswer.Refused("This place cannot be marked closed from the app")
                                continue
                            }
                            val merged = effectivePatch.applyTo(snapshot.tags)
                            if (merged == snapshot.tags) {
                                results[item.id] = OsmEditAnswer.Sent(snapshot.version, merged)
                                step2AppliedPrior[editTarget.osm] =
                                    step2AppliedPrior[editTarget.osm]?.merge(effectivePatch) ?: effectivePatch
                                continue
                            }
                            val answer = uploadElement(activeAuth, csId, snapshot, merged, effectivePatch)
                            results[item.id] = answer
                            when (answer) {
                                is OsmEditAnswer.Sent -> {
                                    currentSnapshots[editTarget.osm] =
                                        snapshot.copy(version = answer.newVersion, tags = answer.mergedTags)
                                    step2AppliedPrior[editTarget.osm] =
                                        step2AppliedPrior[editTarget.osm]?.merge(effectivePatch) ?: effectivePatch
                                }

                                is OsmEditAnswer.Conflict -> {
                                    answer.liveElement?.let { currentSnapshots[editTarget.osm] = it }
                                }

                                OsmEditAnswer.Unauthorized -> {
                                    onUnauthorized(activeAuth.accessToken)
                                    fillRemaining(batchIndex, itemIdx + 1, OsmEditAnswer.Unauthorized)
                                    return results
                                }

                                OsmEditAnswer.Unreachable -> {
                                    fillRemaining(batchIndex, itemIdx + 1, OsmEditAnswer.Unreachable)
                                    return results
                                }

                                else -> {}
                            }
                        }
                    } finally {
                        closeChangeset(activeAuth, csId)
                    }
                }
            }
        }
        return results
    }

    private sealed interface NearbyOutcome {
        data class Loaded(
            val places: List<OsmNearbyPlace>,
        ) : NearbyOutcome

        data object Unauthorized : NearbyOutcome

        data object Unreachable : NearbyOutcome

        data object Failed : NearbyOutcome
    }

    private suspend fun fetchNearbyFromServer(
        server: String,
        point: GeoPoint,
        token: String? = null,
    ): NearbyOutcome =
        try {
            client.getLimited(
                osmMapBboxUrl(server, point),
                ResponseLimits.SEARCH_AND_PLACE_BYTES,
                block = {
                    header(HttpHeaders.Accept, "application/json")
                    if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
                },
            ) { response ->
                when {
                    token != null && response.status == HttpStatusCode.Unauthorized -> {
                        NearbyOutcome.Unauthorized
                    }

                    response.status.value in 300..399 -> {
                        NearbyOutcome.Unreachable
                    }

                    !response.status.isSuccess() -> {
                        NearbyOutcome.Failed
                    }

                    else -> {
                        val body = response.readLimitedText(ResponseLimits.SEARCH_AND_PLACE_BYTES)
                        val parsed = parseOsmNearbyMapJson(body, point)
                        if (parsed != null) NearbyOutcome.Loaded(parsed) else NearbyOutcome.Failed
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is ConnectTimeoutException || failedBeforeSending(e) || e.isOfflineMode()) {
                NearbyOutcome.Unreachable
            } else {
                NearbyOutcome.Failed
            }
        }

    private sealed interface FetchOutcome {
        data class Loaded(
            val snapshot: OsmElementSnapshot,
        ) : FetchOutcome

        data object Unauthorized : FetchOutcome

        data object Deleted : FetchOutcome

        data object Unreachable : FetchOutcome

        data object Failed : FetchOutcome
    }

    private suspend fun fetchFromServer(
        server: String,
        osm: OsmId,
        token: String? = null,
    ): FetchOutcome =
        try {
            client.getLimited(
                osmElementJsonUrl(server, osm),
                ResponseLimits.SMALL_JSON_BYTES,
                block = {
                    header(HttpHeaders.Accept, "application/json")
                    if (token != null) header(HttpHeaders.Authorization, "Bearer $token")
                },
            ) { response ->
                when {
                    token != null && response.status == HttpStatusCode.Unauthorized -> {
                        FetchOutcome.Unauthorized
                    }

                    response.status == HttpStatusCode.Gone || response.status == HttpStatusCode.NotFound -> {
                        FetchOutcome.Deleted
                    }

                    response.status.value in 300..399 -> {
                        FetchOutcome.Unreachable
                    }

                    !response.status.isSuccess() -> {
                        FetchOutcome.Failed
                    }

                    else -> {
                        val body = response.readLimitedText(ResponseLimits.SMALL_JSON_BYTES)
                        val snap = parseOsmElementJson(osm, body)
                        when {
                            snap == null -> FetchOutcome.Failed
                            !snap.visible -> FetchOutcome.Deleted
                            else -> FetchOutcome.Loaded(snap)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is ConnectTimeoutException || failedBeforeSending(e) || e.isOfflineMode()) {
                FetchOutcome.Unreachable
            } else {
                FetchOutcome.Failed
            }
        }

    private sealed interface ChangesetOutcome {
        data class Created(
            val id: Long,
        ) : ChangesetOutcome

        data class Refused(
            val reason: String,
        ) : ChangesetOutcome

        data object Unauthorized : ChangesetOutcome

        data object Unreachable : ChangesetOutcome

        data object Failed : ChangesetOutcome
    }

    private suspend fun createChangeset(
        auth: OsmNoteAuth,
        comment: String,
        surveyed: Boolean,
    ): ChangesetOutcome =
        try {
            val xml = changesetCreateXml(appVersion, comment, surveyed)
            client.putLimited(
                url = osmChangesetCreateUrl(auth.serverUrl),
                maxBytes = ResponseLimits.SMALL_JSON_BYTES,
                block = {
                    header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
                    contentType(ContentType.Application.Xml)
                    setBody(xml)
                },
            ) { response ->
                when {
                    response.status == HttpStatusCode.Unauthorized -> {
                        ChangesetOutcome.Unauthorized
                    }

                    response.status.value in 300..399 -> {
                        ChangesetOutcome.Unreachable
                    }

                    response.status.isSuccess() -> {
                        val id = response.readLimitedText(ResponseLimits.SMALL_JSON_BYTES).trim().toLongOrNull()
                        if (id != null) ChangesetOutcome.Created(id) else ChangesetOutcome.Failed
                    }

                    response.status.value in 400..499 && response.status != HttpStatusCode.TooManyRequests -> {
                        ChangesetOutcome.Refused(readOsmError(response))
                    }

                    else -> {
                        ChangesetOutcome.Failed
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is ConnectTimeoutException || failedBeforeSending(e) || e.isOfflineMode()) {
                ChangesetOutcome.Unreachable
            } else {
                ChangesetOutcome.Failed
            }
        }

    private suspend fun uploadElement(
        auth: OsmNoteAuth,
        changesetId: Long,
        snapshot: OsmElementSnapshot,
        mergedTags: Map<String, String>,
        patch: OsmEditPatch,
    ): OsmEditAnswer =
        try {
            val xml = elementUpdateXml(snapshot, changesetId, mergedTags)
            client.putLimited(
                url = osmElementXmlUrl(auth.serverUrl, snapshot.osm),
                maxBytes = ResponseLimits.SMALL_JSON_BYTES,
                block = {
                    header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
                    contentType(ContentType.Application.Xml)
                    setBody(xml)
                },
            ) { response ->
                when {
                    response.status == HttpStatusCode.Unauthorized -> {
                        OsmEditAnswer.Unauthorized
                    }

                    response.status == HttpStatusCode.Conflict -> {
                        val refreshed = (fetchFromServer(auth.serverUrl, snapshot.osm, auth.accessToken) as? FetchOutcome.Loaded)?.snapshot
                        OsmEditAnswer.Conflict(refreshed, refreshed?.let { detectOsmConflicts(it.tags, patch) }.orEmpty())
                    }

                    response.status == HttpStatusCode.Gone || response.status == HttpStatusCode.NotFound -> {
                        OsmEditAnswer.Deleted
                    }

                    response.status.value in 300..399 -> {
                        OsmEditAnswer.Unreachable
                    }

                    response.status.isSuccess() -> {
                        val newVersion = response.readLimitedText(ResponseLimits.SMALL_JSON_BYTES).trim().toLongOrNull()
                        if (newVersion != null) OsmEditAnswer.Sent(newVersion, mergedTags) else OsmEditAnswer.NoAnswer
                    }

                    response.status.value in 400..499 && response.status != HttpStatusCode.TooManyRequests -> {
                        OsmEditAnswer.Refused(readOsmError(response))
                    }

                    else -> {
                        OsmEditAnswer.Failed
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: HttpRequestTimeoutException) {
            OsmEditAnswer.NoAnswer
        } catch (e: Exception) {
            when {
                e is ConnectTimeoutException || failedBeforeSending(e) || e.isOfflineMode() -> OsmEditAnswer.Unreachable
                e is SocketTimeoutException -> OsmEditAnswer.NoAnswer
                else -> OsmEditAnswer.Failed
            }
        }

    private suspend fun uploadNewNode(
        auth: OsmNoteAuth,
        changesetId: Long,
        create: OsmCreateTarget,
        tags: Map<String, String>,
    ): OsmEditAnswer =
        try {
            val xml = nodeCreateXml(create.point, changesetId, tags)
            client.putLimited(
                url = osmNodeCreateUrl(auth.serverUrl),
                maxBytes = ResponseLimits.SMALL_JSON_BYTES,
                block = {
                    header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
                    contentType(ContentType.Application.Xml)
                    setBody(xml)
                },
            ) { response ->
                when {
                    response.status == HttpStatusCode.Unauthorized -> {
                        OsmEditAnswer.Unauthorized
                    }

                    response.status.value in 300..399 -> {
                        OsmEditAnswer.Unreachable
                    }

                    response.status.isSuccess() -> {
                        val newNodeId = response.readLimitedText(ResponseLimits.SMALL_JSON_BYTES).trim().toLongOrNull()
                        if (newNodeId != null) {
                            OsmEditAnswer.Sent(1L, tags, createdOsm = OsmId(OsmType.Node, newNodeId))
                        } else {
                            OsmEditAnswer.NoAnswer
                        }
                    }

                    response.status.value in 400..499 && response.status != HttpStatusCode.TooManyRequests -> {
                        OsmEditAnswer.Refused(readOsmError(response))
                    }

                    response.status == HttpStatusCode.TooManyRequests -> {
                        OsmEditAnswer.Failed
                    }

                    else -> {
                        OsmEditAnswer.MaybeSent
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: HttpRequestTimeoutException) {
            OsmEditAnswer.NoAnswer
        } catch (e: Exception) {
            when {
                e is ConnectTimeoutException || failedBeforeSending(e) || e.isOfflineMode() -> OsmEditAnswer.Unreachable
                e is SocketTimeoutException -> OsmEditAnswer.NoAnswer
                else -> OsmEditAnswer.MaybeSent
            }
        }

    private suspend fun closeChangeset(
        auth: OsmNoteAuth,
        changesetId: Long,
    ) {
        try {
            client.putLimited(
                url = osmChangesetCloseUrl(auth.serverUrl, changesetId),
                maxBytes = ResponseLimits.SMALL_JSON_BYTES,
                block = {
                    header(HttpHeaders.Authorization, "Bearer ${auth.accessToken}")
                },
            ) { _ -> }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Closing an empty or finished changeset is best-effort; OSM auto-closes after timeout.
        }
    }

    internal suspend fun readOsmError(response: HttpResponse): String {
        val header = response.headers["Error"]?.trim()?.ifEmpty { null }
        if (header != null) return header
        val body =
            try {
                response.readLimitedText(ResponseLimits.SMALL_JSON_BYTES).trim().ifEmpty { null }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        return body ?: "HTTP ${response.status.value}"
    }
}
