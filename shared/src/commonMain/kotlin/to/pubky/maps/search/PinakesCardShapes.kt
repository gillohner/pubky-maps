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
 *
 * The servers in the app's card shape also say how much they take in one request ([limitsOf]), so
 * a smaller Pinakes gets the card lookups and map pages it can answer instead of refusing them, and
 * which kinds of link they read on demand ([resolvesOf]), so a place page asks one that reads it.
 */
class PinakesCardShapes {
    private val skipped = MutableStateFlow<Map<String, PinakesInfo>>(emptyMap())

    /** The info of each readable server; a server is here once its info was read. */
    private val infos = MutableStateFlow<Map<String, PinakesInfo>>(emptyMap())

    /** The servers asked or being asked in this run, so a list change asks only the new ones. */
    private val asked = MutableStateFlow<Set<String>>(emptySet())

    /** Each server in another card shape, with what it said. */
    val otherShapes: StateFlow<Map<String, PinakesInfo>> = skipped.asStateFlow()

    /**
     * The lists [servers] gives without those in another card shape, given again whenever a server
     * is left out, for those that start over when the list changes (the names round).
     */
    fun readableAsChanged(servers: Flow<List<String>>): Flow<List<String>> = combine(servers, skipped) { list, _ -> readable(list) }

    /**
     * What [server] said it takes in one request; null until its info is read (or for one in another
     * card shape), and limits of null where its info named none.
     */
    fun limitsOf(server: String): PinakesLimits? = infos.value[server]?.limits

    /**
     * The kinds of link [server] said it reads on demand; null until its info is read (or for one in
     * another card shape) and where its info has no `resolves` list; empty when it reads none.
     */
    fun resolvesOf(server: String): Set<String>? = infos.value[server]?.resolves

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
            infos.update { read -> read.filterKeys { it in list } }
            for (server in list.distinct()) {
                if (server in asked.getAndUpdate { it + server }) continue
                launch {
                    when (val read = readInfo(server)) {
                        is PinakesInfoRead.Read -> {
                            if (read.info.apiShape != PINAKES_API_SHAPE) {
                                skipped.update { it + (server to read.info) }
                                infos.update { it - server }
                            } else {
                                skipped.update { it - server }
                                infos.update { it + (server to read.info) }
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
