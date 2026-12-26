package to.pubky.maps.search

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import to.pubky.maps.links.OsmId
import to.pubky.maps.place.KeptPlaceDetails
import to.pubky.maps.place.OsmDetails

/** The opening hours and OSM details the offline areas keep for places, which search shows on its result rows. */
fun interface KeptOpeningHours {
    /** The OSM `opening_hours` kept for those of [elements] that have any; empty when none can be read. */
    suspend fun hoursOf(elements: Collection<OsmId>): Map<OsmId, String>

    /** The kept OSM tag maps for those of [elements] that have any; empty by default. */
    suspend fun factsOf(elements: Collection<OsmId>): Map<OsmId, Map<String, String>> = emptyMap()

    /** The subset of [elements] whose kept facts came from a source that queried EV charger `socket:*` tags. */
    suspend fun askedPlugsOf(elements: Collection<OsmId>): Set<OsmId> = emptySet()
}

/**
 * The opening hours and OSM tags of these kept details, read on [io], as the place page reads them
 * ([OsmDetails]); an element whose details cannot be read has none.
 */
fun KeptPlaceDetails.openingHours(io: CoroutineDispatcher = Dispatchers.IO): KeptOpeningHours =
    object : KeptOpeningHours {
        private fun readAll(elements: Collection<OsmId>): Map<OsmId, to.pubky.maps.place.KeptDetails> =
            elements
                .distinct()
                .mapNotNull { osm ->
                    val kept =
                        try {
                            detailsOf(osm)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            null
                        }
                    kept?.takeIf { it.facts.isNotEmpty() }?.let { osm to it }
                }.toMap()

        override suspend fun hoursOf(elements: Collection<OsmId>): Map<OsmId, String> =
            factsOf(elements)
                .mapNotNull { (osm, facts) -> OsmDetails.from(facts)?.openingHours?.let { osm to it } }
                .toMap()

        override suspend fun factsOf(elements: Collection<OsmId>): Map<OsmId, Map<String, String>> =
            withContext(io) {
                readAll(elements).mapValues { (_, kept) -> kept.facts }
            }

        override suspend fun askedPlugsOf(elements: Collection<OsmId>): Set<OsmId> =
            withContext(io) {
                readAll(elements)
                    .filterValues { it.askedPlugs }
                    .keys
            }
    }

/** Kept opening hours and full OSM detail maps resolved for a batch of elements. */
internal data class KeptData(
    val hours: Map<OsmId, String> = emptyMap(),
    val facts: Map<OsmId, Map<String, String>> = emptyMap(),
    val askedPlugs: Set<OsmId> = emptySet(),
)

/**
 * Reads kept OSM details (and opening hours) for non-null [elements], returning empty on error and
 * propagating cancellation. Falls back to [KeptOpeningHours.hoursOf] when [factsOf] returns none.
 */
internal suspend fun KeptOpeningHours?.readDetails(elements: Collection<OsmId?>): KeptData {
    val ids = elements.filterNotNull()
    if (this == null || ids.isEmpty()) return KeptData()
    return try {
        val facts = factsOf(ids)
        if (facts.isNotEmpty()) {
            val parsedHours =
                facts
                    .mapNotNull { (osm, tags) -> tags["opening_hours"]?.trim()?.ifEmpty { null }?.let { osm to it } }
                    .toMap()
            val askedPlugs = askedPlugsOf(facts.keys)
            KeptData(hours = parsedHours, facts = facts, askedPlugs = askedPlugs)
        } else {
            KeptData(hours = hoursOf(ids))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        KeptData()
    }
}
