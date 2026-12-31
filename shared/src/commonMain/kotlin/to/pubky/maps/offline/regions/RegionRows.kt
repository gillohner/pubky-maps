package to.pubky.maps.offline.regions

import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.ui.factsLine
import kotlin.time.Instant

/** What a region's row in Offline maps shows. */
sealed interface RegionRowState {
    /** A continent or a country with parts: [onPhone] of its [regions] are on the phone, [bytes] is all of them. */
    data class Heading(
        val onPhone: Int,
        val regions: Int,
        val bytes: Long,
    ) : RegionRowState

    data class NotOnPhone(
        val bytes: Long,
    ) : RegionRowState

    data class Waiting(
        val reason: WaitReason,
        val bytes: Long,
    ) : RegionRowState

    data class Downloading(
        val done: Long,
        val bytes: Long,
    ) : RegionRowState

    data class Paused(
        val done: Long,
        val bytes: Long,
    ) : RegionRowState

    data object Checking : RegionRowState

    /** [date] is the month of the map data ("December 2026"), or null when unknown. */
    data class OnPhone(
        val bytes: Long,
        val date: String?,
    ) : RegionRowState

    /** On the phone, and the list names newer files: [bytes] is what the update fetches. */
    data class UpdateWaits(
        val bytes: Long,
    ) : RegionRowState

    data class Failed(
        val reason: String,
    ) : RegionRowState

    /** On the phone, and its update failed: the region still draws, with its files from before. */
    data class UpdateFailed(
        val reason: String,
    ) : RegionRowState
}

/** One row: a region or a heading. [context] names its country in search results and under "On this phone". */
data class RegionRow(
    val id: String,
    val name: String,
    val state: RegionRowState,
    val context: String? = null,
) {
    /** The row's second line. */
    val supportingLine: String
        get() {
            val line = stateLine(state)
            val failed = state is RegionRowState.Failed || state is RegionRowState.UpdateFailed
            return if (context == null || failed) line else factsLine(context, line)
        }

    /** The share of the download on the phone, 0 to 1; null where the row shows no ring with a value. */
    val progress: Float?
        get() =
            when (state) {
                is RegionRowState.Downloading -> fraction(state.done, state.bytes)
                is RegionRowState.Paused -> fraction(state.done, state.bytes)
                else -> null
            }
}

private fun fraction(
    done: Long,
    bytes: Long,
): Float = if (bytes <= 0) 0f else (done.toFloat() / bytes).coerceIn(0f, 1f)

internal fun stateLine(state: RegionRowState): String =
    when (state) {
        is RegionRowState.Heading -> {
            val size = formatRegionSize(state.bytes)
            when {
                state.onPhone > 0 -> factsLine("${state.onPhone} of ${state.regions} on this phone", size)
                state.regions == 1 -> factsLine("1 region", size)
                else -> factsLine("${state.regions} regions", size)
            }
        }

        is RegionRowState.NotOnPhone -> {
            formatRegionSize(state.bytes)
        }

        is RegionRowState.Waiting -> {
            val size = formatRegionSize(state.bytes)
            when (state.reason) {
                WaitReason.WiFi -> factsLine("Waits for Wi-Fi", size)
                WaitReason.Connection -> factsLine("Waits for a connection", size)
                WaitReason.Turn -> factsLine("Waits its turn", size)
            }
        }

        is RegionRowState.Downloading -> {
            doneOf(state.done, state.bytes)
        }

        is RegionRowState.Paused -> {
            factsLine("Paused", doneOf(state.done, state.bytes))
        }

        RegionRowState.Checking -> {
            "Checking the download…"
        }

        is RegionRowState.OnPhone -> {
            factsLine(formatRegionSize(state.bytes), state.date)
        }

        is RegionRowState.UpdateWaits -> {
            factsLine("Update", formatRegionSize(state.bytes))
        }

        is RegionRowState.Failed -> {
            "Failed: ${state.reason}"
        }

        is RegionRowState.UpdateFailed -> {
            "Update failed: ${state.reason}"
        }
    }

/** "128 of 312 MB": the unit once when both sizes have the same. */
internal fun doneOf(
    done: Long,
    bytes: Long,
): String {
    val total = formatRegionSize(bytes)
    val part = formatRegionSize(done.coerceIn(0, bytes))
    val unit = total.substringAfter('\u00A0')
    return if (part.endsWith(unit)) "${part.substringBefore('\u00A0')} of $total" else "$part of $total"
}

/** The row of [region] in a page of [tree]: a heading for a region with parts, else its state on the phone. */
fun rowOf(
    region: ManifestRegion,
    tree: RegionTree,
    phone: RegionsState,
    context: String? = null,
): RegionRow {
    if (!region.downloadable) {
        val parts = tree.downloadableUnder(region.id)
        val heading = RegionRowState.Heading(parts.count { phone.installed(it.id) != null }, parts.size, parts.sumOf { it.bytes })
        return RegionRow(region.id, region.name, heading, context)
    }
    return RegionRow(region.id, region.name, stateOf(region.id, region.bytes, tree, phone), context)
}

private fun stateOf(
    id: String,
    bytes: Long,
    tree: RegionTree?,
    phone: RegionsState,
): RegionRowState {
    val download = phone.download(id)
    val installed = phone.installed(id)
    if (download != null) {
        // An update counts only the files it fetches.
        val size = download.fetchBytes
        val done = download.fetchedBytes
        // An update the app began waits or runs out of sight until it is its turn on Wi-Fi.
        if (download.auto && installed != null && download.phase is DownloadPhase.Waiting) {
            return RegionRowState.UpdateWaits((size - done).coerceAtLeast(0))
        }
        // The region is still on the phone: its row keeps Show on map and Delete.
        if (installed != null && download.phase is DownloadPhase.Failed) return RegionRowState.UpdateFailed(download.phase.reason)
        return when (val phase = download.phase) {
            is DownloadPhase.Waiting -> RegionRowState.Waiting(phase.reason, size)
            DownloadPhase.Downloading -> RegionRowState.Downloading(done, size)
            DownloadPhase.Paused -> RegionRowState.Paused(done, size)
            DownloadPhase.Checking -> RegionRowState.Checking
            is DownloadPhase.Failed -> RegionRowState.Failed(phase.reason)
        }
    }
    if (installed != null) {
        val update = tree?.let { updateBytes(installed, it) }
        return if (update != null) RegionRowState.UpdateWaits(update) else RegionRowState.OnPhone(installed.bytes, monthOf(installed))
    }
    return RegionRowState.NotOnPhone(bytes)
}

/**
 * The rows of "On this phone": the downloads in the order they run, then the regions on the phone by
 * name, each named with its country. A region the list no longer names stays, without an update.
 */
fun onPhoneRows(
    tree: RegionTree?,
    phone: RegionsState,
): List<RegionRow> {
    val downloading = phone.downloads.filter { it.id != WORLD_ID && phone.installed(it.id) == null }.map { it.pack }
    return (downloading + phone.installed).map { pack ->
        RegionRow(pack.id, pack.name, stateOf(pack.id, pack.bytes, tree, phone), pack.ancestors.firstOrNull())
    }
}

/** What "Update all" would fetch: the updates that wait, or null when none does. */
fun updateAllBytes(rows: List<RegionRow>): Long? = rows.sumOf { (it.state as? RegionRowState.UpdateWaits)?.bytes ?: 0 }.takeIf { it > 0 }

/** What "Download all" on the page of [id] would fetch: how many regions and their size; null when none is left. */
fun downloadAllOf(
    id: String,
    tree: RegionTree,
    phone: RegionsState,
): Pair<Int, Long>? {
    val left = tree.downloadableUnder(id).filter { phone.installed(it.id) == null && phone.download(it.id) == null }
    return if (left.isEmpty()) null else left.size to left.sumOf { it.bytes }
}

private val MONTHS =
    listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")

/** The month of [pack]'s map data ("October 2026"), else of the list that named it. */
internal fun monthOf(pack: RegionPack): String = monthOf(pack.mapData ?: pack.built)

/** The month of a time ([epochMillis]) in words, "October 2026": a region's map data, or a custom area's. */
internal fun monthOf(epochMillis: Long): String {
    val date = Instant.fromEpochMilliseconds(epochMillis).toLocalDateTime(TimeZone.UTC)
    return "${MONTHS[date.month.number - 1]} ${date.year}"
}
