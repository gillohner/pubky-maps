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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
import to.pubky.maps.search.distanceMeters

/** OpenStreetMap API v0.6 tag key/value length limit in Unicode characters. */
const val OSM_TAG_MAX_CHARS = 255

/** Maximum distance between queued edits grouped into a single OpenStreetMap changeset. */
internal const val OSM_CHANGESET_BATCH_METERS = 5_000.0

/** Ordered OSM primary feature tags moved to `disused:<key>` when marking a place closed for good. */
internal val PRIMARY_POI_KEYS =
    listOf("shop", "amenity", "tourism", "craft", "office", "leisure", "healthcare", "club")

/** Target OpenStreetMap element being corrected. */
data class OsmEditTarget(
    val osm: OsmId,
    val name: String? = null,
    val point: GeoPoint? = null,
)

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

/** Result of sending a place correction to OpenStreetMap API v0.6. */
sealed interface OsmEditAnswer {
    data class Sent(
        val newVersion: Long,
        val mergedTags: Map<String, String>,
    ) : OsmEditAnswer

    data class Conflict(
        val liveElement: OsmElementSnapshot?,
        val conflicts: List<OsmTagConflict>,
    ) : OsmEditAnswer

    data object Deleted : OsmEditAnswer

    data class Refused(
        val reason: String,
    ) : OsmEditAnswer

    data object Unauthorized : OsmEditAnswer

    data object Unreachable : OsmEditAnswer

    data object Failed : OsmEditAnswer

    data object NoAnswer : OsmEditAnswer
}

/** One queued or single edit sent through [OsmEdits.submitBatch]. */
data class OsmEditBatchItem(
    val id: String,
    val target: OsmEditTarget,
    val patch: OsmEditPatch,
    val comment: String,
    val surveyed: Boolean,
    val expectedServerUrl: String? = null,
    val expectedUserId: Long? = null,
    val expectedSignInId: String? = null,
)

/** Reads and updates OpenStreetMap elements through OSM API v0.6. */
interface OsmEdits {
    suspend fun fetch(osm: OsmId): OsmEditFetchResult

    suspend fun submit(
        target: OsmEditTarget,
        patch: OsmEditPatch,
        comment: String,
        surveyed: Boolean,
    ): OsmEditAnswer = submitBatch(listOf(OsmEditBatchItem("single", target, patch, comment, surveyed)))["single"] ?: OsmEditAnswer.Failed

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

private val osmEditJson =
    Json {
        ignoreUnknownKeys = true
    }

internal fun parseOsmElementJson(
    osm: OsmId,
    body: String,
): OsmElementSnapshot? {
    val root = runCatching { osmEditJson.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
    val elements = root["elements"]?.jsonArray ?: return null
    val el = elements.firstOrNull()?.jsonObject ?: return null
    val version = el["version"]?.jsonPrimitive?.longOrNull ?: return null
    val visible = el["visible"]?.jsonPrimitive?.booleanOrNull ?: true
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
            val latText = (el["lat"] as? JsonPrimitive)?.contentOrNull ?: return null
            val lonText = (el["lon"] as? JsonPrimitive)?.contentOrNull ?: return null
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
                val p1 = anchor.target.point
                val p2 = item.target.point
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

        // Step 1: read each distinct object live right before writing, before opening any changeset.
        for ((itemIdx, item) in items.withIndex()) {
            if (!osmAccountMatches(item.expectedServerUrl, item.expectedUserId, item.expectedSignInId, activeAuth)) {
                results[item.id] = OsmEditAnswer.Unauthorized
                continue
            }
            val outcome =
                fetched.getOrPut(item.target.osm) {
                    fetchFromServer(activeAuth.serverUrl, item.target.osm, activeAuth.accessToken)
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
                    if (item.target.osm !in currentSnapshots) {
                        currentSnapshots[item.target.osm] = outcome.snapshot
                    }
                    val baselineTags = projectedTags[item.target.osm] ?: outcome.snapshot.tags
                    val effectivePatch = item.patch.withPriorBaseline(step1AppliedPrior[item.target.osm])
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
                            projectedTags[item.target.osm] = merged
                            step1AppliedPrior[item.target.osm] =
                                step1AppliedPrior[item.target.osm]?.merge(effectivePatch) ?: effectivePatch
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
                    val firstPlace =
                        batch
                            .first()
                            .target.name
                            ?.trim()
                            ?.ifEmpty { null }
                    if (firstPlace != null) {
                        "Update ${batch.size} places near $firstPlace"
                    } else {
                        "Update ${batch.size} places"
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
                            val snapshot = currentSnapshots.getValue(item.target.osm)
                            val effectivePatch = item.patch.withPriorBaseline(step2AppliedPrior[item.target.osm])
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
                                step2AppliedPrior[item.target.osm] =
                                    step2AppliedPrior[item.target.osm]?.merge(effectivePatch) ?: effectivePatch
                                continue
                            }
                            val answer = uploadElement(activeAuth, csId, snapshot, merged, effectivePatch)
                            results[item.id] = answer
                            when (answer) {
                                is OsmEditAnswer.Sent -> {
                                    currentSnapshots[item.target.osm] =
                                        snapshot.copy(version = answer.newVersion, tags = answer.mergedTags)
                                    step2AppliedPrior[item.target.osm] =
                                        step2AppliedPrior[item.target.osm]?.merge(effectivePatch) ?: effectivePatch
                                }

                                is OsmEditAnswer.Conflict -> {
                                    answer.liveElement?.let { currentSnapshots[item.target.osm] = it }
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
