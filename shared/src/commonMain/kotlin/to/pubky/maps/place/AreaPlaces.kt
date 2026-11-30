package to.pubky.maps.place

import to.pubky.maps.search.SourceAnswer

/**
 * The places of an area over the pages read: each place once, the other links people referenced
 * for them ([refs]), and whether Pinakes had more pages than were read ([more]).
 */
class AreaPlaces(
    val places: List<MapPlace>,
    val refs: Map<String, List<String>>,
    val more: Boolean,
)

/**
 * The places [PlaceData.placesIn] gives for [box], at most [maxPages] pages of them; null when no
 * Pinakes server answered. [beforeRequest] runs before each request (a pause between them).
 *
 * A page asked with a cursor that gets no answer starts the area again from its first page, once,
 * with what the pages before gave dropped: Pinakes' cursor is invalid after the server restarted
 * (its OpenAPI: "Restart pagination on HTTP 400"), and the next server of the list knows nothing of
 * the first one's cursor, so it refuses it too. A server that restarts while an area is paged so
 * keeps its places and Pinakes is not named missing. The answer does not say why a page failed
 * ([to.pubky.maps.search.ServerFallback] tries the next server on any failure), so with every server
 * gone while an area is paged the restart's first page fails too: one more round of the list, at
 * most twice [maxPages] requests in all.
 */
suspend fun PlaceData.areaPlaces(
    box: GeoBox,
    maxPages: Int,
    beforeRequest: suspend () -> Unit = {},
): AreaPlaces? {
    val places = mutableListOf<MapPlace>()
    val refs = mutableMapOf<String, List<String>>()
    var cursor: String? = null
    var pages = 0
    var restarted = false
    while (true) {
        beforeRequest()
        when (val answer = placesIn(box, cursor)) {
            is SourceAnswer.Answered -> {
                places += answer.value.places
                refs += answer.value.refs
                cursor = answer.value.cursor
                pages++
            }

            SourceAnswer.Unreachable -> {
                if (cursor == null || restarted) return null
                restarted = true
                places.clear()
                refs.clear()
                cursor = null
                pages = 0
                continue
            }
        }
        if (cursor == null || pages >= maxPages) break
    }
    return AreaPlaces(places.distinctBy { it.uri }, refs, more = cursor != null)
}
