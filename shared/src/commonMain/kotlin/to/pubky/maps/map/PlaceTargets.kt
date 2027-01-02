package to.pubky.maps.map

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.osm.NoteTarget
import to.pubky.maps.osm.OsmEditTarget
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.TransitStop
import to.pubky.maps.place.isTransitStop
import to.pubky.maps.place.placeActionPoint
import to.pubky.maps.place.placePagePoint
import to.pubky.maps.place.resolveAddressPlaceName
import to.pubky.maps.place.stopKindOf
import to.pubky.maps.place.streetAddress
import to.pubky.maps.place.title
import to.pubky.maps.place.transitFacts
import to.pubky.maps.write.overnightSiteKind

/**
 * Where the page's place is, kept with a save for its pin on the map: the place's own point (not a map
 * view or a search centre), else its Pinakes card's.
 */
internal val PlacePageState.placePoint: GeoPoint? get() = placePagePoint(place, card)

/**
 * Where Panoramax is asked for street-level photos of the page's place: its own point, once the page
 * knows it (a link's may come with its card). Not for a point of the user's own (a dropped pin, typed
 * coordinates, such a point bookmarked as home): those are asked of no server.
 */
internal val PlacePageState.streetPhotoPoint: GeoPoint? get() = placePoint.takeUnless { place.source == PlaceSource.Coordinates }

/**
 * The public transport stop whose departures the page shows: a place the card, the map or search names
 * a stop ([isTransitStop]), with its own point. Not for a point of the user's own, which is asked
 * of no server.
 */
internal val PlacePageState.departureStop: TransitStop?
    get() {
        if (place.source == PlaceSource.Coordinates) return null
        val point = placePoint ?: return null
        val cardTypes = card?.typePath.orEmpty().ifEmpty { listOfNotNull(card?.type) }
        if (!isTransitStop(card?.category, cardTypes, place.category)) return null
        return TransitStop(card?.name ?: place.name, point, stopKindOf(card?.category, cardTypes, place.category, transitFacts()))
    }

/**
 * What a note about the page's place is about: its own point (none without one), its public name
 * (including a newly created OpenStreetMap place or resolved `"Street <number>"` address) and its
 * OpenStreetMap element (once known or sent). A point of its own without a newly created place
 * (typed coordinates, a dropped pin, one saved from its page) goes without a name: that is the
 * user's own label, not the map's, and the note is public. Overture places and stations known only
 * from the fuel price files never write back to OpenStreetMap, so they have no note target.
 */
internal val PlacePageState.noteTarget: NoteTarget?
    get() {
        if (
            place.source == PlaceSource.Overture ||
            place.source == PlaceSource.FuelPrice ||
            place.source == PlaceSource.ChargerStatus
        ) {
            return null
        }
        val osm = place.osm ?: localCreatedOsmPlace?.takeIf { it.sent }?.osm
        return placePoint?.let { point ->
            NoteTarget(point, resolvedPublicPlaceName(), osm)
        }
    }

/**
 * The OpenStreetMap element and public display context opened by "Correct this place": present for
 * known OpenStreetMap places and sent local place creations unless the place is only a map view or
 * comes from Overture, fuel price files, or live charger status.
 */
internal val PlacePageState.osmEditTarget: OsmEditTarget?
    get() {
        if (
            place.pointIsView ||
            place.source == PlaceSource.Overture ||
            place.source == PlaceSource.FuelPrice ||
            place.source == PlaceSource.ChargerStatus
        ) {
            return null
        }
        val osm = place.osm ?: localCreatedOsmPlace?.takeIf { it.sent }?.osm ?: return null
        return OsmEditTarget(
            osm = osm,
            name = resolvedPublicPlaceName(),
            point = placeActionPoint(place, card),
            siteKind = overnightSiteKind(),
        )
    }

/**
 * The coordinates where "Add a missing place" can create a new OpenStreetMap node: only for a
 * pinned user-dropped/typed point that has no OpenStreetMap element or local creation yet.
 */
internal val PlacePageState.addOsmPlacePoint: GeoPoint?
    get() =
        place.point?.takeIf {
            place.source == PlaceSource.Coordinates &&
                place.osm == null &&
                place.pinned &&
                localCreatedOsmPlace == null
        }

private fun PlacePageState.resolvedPublicPlaceName(): String? {
    val editPatch = localOsmEdit?.patch
    if (editPatch != null && ("name" in editPatch.setTags || "name" in editPatch.removeTags)) {
        return osmFacts?.get("name")?.trim()?.ifEmpty { null }
    }
    val cardName = card?.name?.trim()?.ifEmpty { null }
    val created = localCreatedOsmPlace
    val createdName = created?.let { (osmFacts ?: it.tags)["name"]?.trim()?.ifEmpty { null } }
    if (place.source == PlaceSource.Coordinates) {
        if (cardName != null) return resolveAddressName(cardName)
        return createdName
    }
    val placeName = place.name?.trim()?.ifEmpty { null }
    if (cardName == null && placeName == null) return createdName
    if (cardName == null && card?.name != null && placeName != null) {
        return resolveAddressName(placeName)
    }
    return title
}

private fun PlacePageState.resolveAddressName(rawName: String): String =
    resolveAddressPlaceName(
        name = rawName,
        address = streetAddress,
        facts = transitFacts(),
        category = card?.category ?: place.category,
        schemaType = card?.type,
    ) ?: rawName
