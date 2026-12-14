package to.pubky.maps.search

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The Pinakes servers of the user's list that said at `/v1/info` that they send cards in another
 * shape than the app reads ([PINAKES_API_SHAPE]). Search, place pages, the map's Pubky places and
 * opened links leave them out ([readable]), so a server that fills every answer with cards the
 * parsers cannot read does not stand before the next one; the server list says why under them ([pinakesServerNotes]).
 *
 * Each server is asked once per run, when [follow] first sees it in the list (at start, then when
 * the list changes), and again only after it left the list and came back. One that did not answer (offline, down, "too many requests") is asked again at
 * the next change of the list, and stays in use meanwhile; one that answered but not as a Pinakes
 * (an older Pinakes with no `/v1/info`, another page) stays in use too: its answers show whether it
 * can be read, and a failing one hands over to the next server as before.
 */
class PinakesCardShapes {
    private val skipped = MutableStateFlow<Map<String, PinakesInfo>>(emptyMap())

    /** The servers asked or being asked in this run, so a list change asks only the new ones. */
    private val asked = MutableStateFlow<Set<String>>(emptySet())

    /** Each server in another card shape, with what it said. */
    val otherShapes: StateFlow<Map<String, PinakesInfo>> = skipped.asStateFlow()

    /**
     * The lists [servers] gives without those in another card shape, given again whenever a server
     * is left out, for those that start over when the list changes (the names round).
     */
    fun readableAsChanged(servers: Flow<List<String>>): Flow<List<String>> = combine(servers, skipped) { list, _ -> readable(list) }

    /** [servers] without those in another card shape, in their order. */
    fun readable(servers: List<String>): List<String> {
        val other = skipped.value
        return if (other.isEmpty()) servers else servers.filterNot { it in other }
    }

    /**
     * Asks each server of the lists [servers] gives for its `/v1/info` through [readInfo], each at
     * once and on its own, until the caller is cancelled.
     */
    suspend fun follow(
        servers: Flow<List<String>>,
        readInfo: suspend (server: String) -> PinakesInfoRead,
    ) = coroutineScope {
        servers.distinctUntilChanged().collect { list ->
            // A server that left the list is forgotten: added again, it is asked again (it may have
            // been upgraded meanwhile).
            asked.update { it intersect list.toSet() }
            skipped.update { other -> other.filterKeys { it in list } }
            for (server in list.distinct()) {
                if (server in asked.getAndUpdate { it + server }) continue
                launch {
                    when (val read = readInfo(server)) {
                        is PinakesInfoRead.Read -> {
                            if (read.info.apiShape != PINAKES_API_SHAPE) {
                                skipped.update { it + (server to read.info) }
                            } else {
                                skipped.update { it - server }
                            }
                        }

                        PinakesInfoRead.NotPinakes -> {}

                        is PinakesInfoRead.Unreachable -> {
                            asked.update { it - server }
                        }
                    }
                }
            }
        }
    }
}

/** What the server list says under each Pinakes the app leaves out ([PinakesCardShapes.otherShapes]): why, in the words of the add check. */
fun pinakesServerNotes(other: Map<String, PinakesInfo>): Map<String, String> =
    other.mapValues { (_, info) -> "Not used. ${otherCardShape(info)}" }
