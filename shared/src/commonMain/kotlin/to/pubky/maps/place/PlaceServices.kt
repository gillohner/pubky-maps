package to.pubky.maps.place

import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import to.pubky.maps.config.LookUpSite
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkTarget
import to.pubky.maps.links.OpenInAction
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.links.TravelMode
import to.pubky.maps.map.MapPlacesLayer
import to.pubky.maps.map.StyleIcons
import to.pubky.maps.osm.NoteController
import to.pubky.maps.osm.OsmEditController
import to.pubky.maps.routing.DirectionsController

/**
 * Place pages as the app runs them: the page controller and the map's Pubky places layer, for the life
 * of the process (rotation keeps an open page), and Pinakes and Nexus through the user's server lists
 * ([data]) for keeping the offline areas' Pubky places, [directions] to the open place (null
 * where routing is not available), and [notes] to OpenStreetMap about a place's map problems (null
 * where there are none), and [streetPhotos] of the open place from Panoramax and the map's
 * [streetPhotoLayer] of where Panoramax has photos, and the [departures] of the open public transport
 * stop (null where there are none).
 */
class PlaceServices(
    val pages: PlacePageController,
    val layer: MapPlacesLayer,
    val data: PlaceData,
    val directions: DirectionsController? = null,
    val notes: NoteController? = null,
    val osmEdits: OsmEditController? = null,
    /** The base map's own icons for the Pubky places it has as points of interest; without it they keep the kind's badge. */
    val styleIcons: StyleIcons? = null,
    val streetPhotos: StreetPhotosController? = null,
    val streetPhotoLayer: StreetPhotoLayer? = null,
    /** Street view's walk through Panoramax' photos. */
    val streetWalk: StreetWalk? = null,
    /** The Layers panel's tile layers (Terrain, Satellite, the overlays), each from the first server of its list that answers. */
    val tileLayers: to.pubky.maps.map.TileLayers? = null,
    val departures: DeparturesController? = null,
    /** The Layers panel's Bitcoin layer, from BTC Map's places kept on the phone. */
    val bitcoin: BitcoinLayer? = null,
    /** The Layers panel's wheelchair access layer, from Overpass for the part of the map in view. */
    val wheelchair: WheelchairLayer? = null,
    /** The Layers panel's vegan layer, from Overpass for the part of the map in view. */
    val vegan: VeganLayer? = null,
    /** The Layers panel's motorhomes layer, from Overpass and offline regions/areas. */
    val motorhomes: MotorhomeLayer? = null,
    /** The Layers panel's trail conditions layer, from Overpass for `sac_scale` ways in view. */
    val trailConditions: TrailConditionsLayer? = null,
    /** The Layers panel's z14+ Overpass passenger transit fallback outside published region packs. */
    val transitOverpass: TransitOverpassLayer? = null,
    /** The Layers panel's foraging layer, from Open-Meteo per 0.1° grid cell in view. */
    val foraging: ForagingLayer? = null,
    /** Forest leaf types on the foraging layer, from Overpass per 1/64° grid cell from zoom 14. */
    val foragingForests: ForagingForestLayer? = null,
    /** S2 Pubky foraging finds on the foraging layer, snapped to 0.01° (~1 km) grid cells. */
    val foragingFinds: ForagingFindLayer? = null,
    /** Typed posts (experimental) of the open place and the app index; they ask nothing while their switch is off. */
    val typed: to.pubky.maps.typed.TypedServices? = null,
    /** Looks up a bookmarked or collected Overture place in downloaded regions by target URI. */
    val findOverturePlace: (suspend (uri: String) -> PlaceRef?)? = null,
    val health: to.pubky.maps.status.ServiceHealth? = null,
    /** Shared European fuel-price lookup for map fuel pins and last-chosen grade tracking. */
    val fuelPrices: to.pubky.maps.fuel.FuelPriceLookup? = null,
)

/** What "Open in" and "Look it up on" offer for a place or route, and how an entry is opened; none where map links are missing. */
class OpenInApps(
    val actions: (PlaceRef) -> List<OpenInAction>,
    val open: (OpenInAction) -> Unit,
    val lookUpSites: Set<LookUpSite> = LookUpSite.entries.toSet(),
    val routeActions: (origin: LinkTarget?, waypoints: List<LinkTarget>, destination: LinkTarget, mode: TravelMode) -> List<OpenInAction> =
        { _, _, _, _ -> emptyList() },
)

/** Keeps a place across activity recreation (a tapped point of interest stays open on rotation). */
val PlaceRefSaver: Saver<PlaceRef?, Any> =
    listSaver(
        save = { place ->
            if (place == null) {
                emptyList()
            } else {
                listOf(
                    place.uri,
                    place.name,
                    place.point?.lat,
                    place.point?.lon,
                    place.osm?.type?.name,
                    place.osm?.id,
                    place.source.name,
                    place.zoom,
                    place.address,
                    place.category,
                    place.locality,
                    place.description,
                    place.overtureId,
                    place.hasPubkyUri,
                    place.query,
                    place.offline,
                    place.shortLinkUnfollowed,
                    place.pointIsView,
                    place.askedPlugs,
                    place.event?.startMillis,
                    place.event?.endMillis,
                    place.event?.allDay,
                    place.event?.zone,
                    place.event?.status?.name,
                    place.event?.venue,
                    place.event?.organizer?.name,
                    place.event?.organizer?.url,
                    place.facts.toFlatPairListOrNull(),
                )
            }
        },
        restore = { saved ->
            val uri = saved.getOrNull(0) as? String
            if (saved.size < 10 || uri == null) {
                null
            } else {
                val lat = (saved[2] as? Double)?.takeIf { it.isFinite() && it in -90.0..90.0 }
                val lon = (saved[3] as? Double)?.takeIf { it.isFinite() && it in -180.0..180.0 }
                val osmType = (saved[4] as? String)?.let { name -> OsmType.entries.firstOrNull { it.name == name } }
                val osmId = saved[5] as? Long
                PlaceRef(
                    uri = uri,
                    name = saved[1] as? String,
                    point = if (lat != null && lon != null) GeoPoint(lat, lon) else null,
                    osm = if (osmType != null && osmId != null) OsmId(osmType, osmId) else null,
                    source = PlaceSource.entries.firstOrNull { it.name == saved[6] } ?: PlaceSource.Map,
                    zoom = (saved[7] as? Double)?.takeIf { it.isFinite() },
                    query = saved.getOrNull(14) as? String,
                    offline = saved.getOrNull(15) as? Boolean ?: false,
                    shortLinkUnfollowed = saved.getOrNull(16) as? Boolean ?: false,
                    pointIsView = saved.getOrNull(17) as? Boolean ?: false,
                    address = saved[8] as? String,
                    category = saved[9] as? String,
                    locality = saved.getOrNull(10) as? String,
                    description = saved.getOrNull(11) as? String,
                    overtureId = saved.getOrNull(12) as? String,
                    hasPubkyUri = saved.getOrNull(13) as? Boolean ?: true,
                    event = restoreSavedEvent(saved),
                    facts = restoreSavedFacts(saved.getOrNull(27) as? List<*>),
                    askedPlugs = saved.getOrNull(18) as? Boolean ?: false,
                )
            }
        },
    )

private fun Map<String, String>.toFlatPairListOrNull(): ArrayList<String>? {
    if (isEmpty()) return null
    val flat = ArrayList<String>(size * 2)
    for ((key, value) in this) {
        flat.add(key)
        flat.add(value)
    }
    return flat
}

private fun restoreSavedEvent(saved: List<Any?>): CardEvent? {
    val startMillis = saved.getOrNull(19) as? Long ?: return null
    val organizerName = saved.getOrNull(25) as? String
    val organizerUrl = saved.getOrNull(26) as? String
    val organizer = if (organizerName != null || organizerUrl != null) EventOrganizer(organizerName, organizerUrl) else null
    val status =
        (saved.getOrNull(23) as? String)?.let { name -> EventStatus.entries.firstOrNull { it.name == name } } ?: EventStatus.Scheduled
    return CardEvent(
        startMillis = startMillis,
        endMillis = saved.getOrNull(20) as? Long,
        allDay = saved.getOrNull(21) as? Boolean ?: false,
        zone = saved.getOrNull(22) as? String,
        status = status,
        venue = saved.getOrNull(24) as? String,
        organizer = organizer,
    )
}

private fun restoreSavedFacts(rawFacts: List<*>?): Map<String, String> {
    if (rawFacts.isNullOrEmpty()) return emptyMap()
    return buildMap(rawFacts.size / 2) {
        var i = 0
        while (i + 1 < rawFacts.size) {
            val key = rawFacts[i] as? String
            val value = rawFacts[i + 1] as? String
            if (key != null && value != null) put(key, value)
            i += 2
        }
    }
}
