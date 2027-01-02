package to.pubky.maps.settings

import to.pubky.maps.config.DataKind
import to.pubky.maps.config.LookUpSite
import to.pubky.maps.config.OpenInApp
import to.pubky.maps.config.Service
import to.pubky.maps.config.StorageChoice

// What the settings screens call things. Inline until the first translation moves them to resources.

internal val Service.title: String
    get() =
        when (this) {
            Service.MapStyleLight -> "Map style, light"
            Service.MapStyleDark -> "Map style, dark"
            Service.Regions -> "Offline regions"
            Service.Photon -> "Search"
            Service.Pinakes -> "Places"
            Service.Wikipedia -> "Wikipedia"
            Service.Wikivoyage -> "Wikivoyage"
            Service.Mangrove -> "Mangrove reviews"
            Service.Nexus -> "Tags and posts"
            Service.Overpass -> "Place details and map layers"
            Service.ChargerStatus -> "Live charger status"
            Service.Valhalla -> "Routes"
            Service.PublicTransport -> "Transit routes"
            Service.OsmApi -> "Map notes"
            Service.Panoramax -> "Street-level photos"
            Service.Departures -> "Departures"
            Service.Terrain -> "Terrain map"
            Service.Satellite -> "Satellite map"
            Service.Transit -> "Transit layer"
            Service.Cycling -> "Cycling layer"
            Service.Hiking -> "Hiking layer"
            Service.BtcMap -> "Bitcoin layer"
            Service.OpenMeteo -> "Foraging forecast"
            Service.FuelPrices -> "Fuel prices"
            Service.PkarrRelay -> "Finding homeservers"
            Service.AuthRelay -> "Sign-in relay"
            Service.Passport -> "Pubky Passport"
            Service.ExperimentalNexus -> "Experimental Nexus"
        }

internal val Service.description: String
    get() =
        when (this) {
            Service.MapStyleLight -> {
                "The look of the map and its tiles in light mode."
            }

            Service.MapStyleDark -> {
                "The look of the map and its tiles in dark mode."
            }

            Service.Regions -> {
                "Where the list of regions to download comes from. Each address is a signed list (regions.json); " +
                    "a region's files are fetched from beside it, or from where the list names them. " +
                    "The server learns which regions you download."
            }

            Service.Photon -> {
                "Photon servers: addresses and places as you type, and the region of a tapped foraging cell."
            }

            Service.Pinakes -> {
                "Pinakes servers: place details, links and what people use."
            }

            Service.Wikipedia -> {
                "Wikipedia servers: place introductions in your language. They learn which article a place you open has, " +
                    "except in Offline mode where only cached text shows."
            }

            Service.Wikivoyage -> {
                "Wikivoyage servers: travel guides for towns, districts and sights in your language. " +
                    "They learn which place you open, except in Offline mode where only cached text shows."
            }

            Service.Mangrove -> {
                "Mangrove servers: open reviews of the places you open. They learn which place you open, " +
                    "except in Offline mode where only cached reviews show."
            }

            Service.Nexus -> {
                "Nexus servers: tags and posts people wrote about places."
            }

            Service.Overpass -> {
                "Overpass servers: opening hours, phone numbers and websites of the places in your offline maps, " +
                    "and the transit fallback outside published regions (from zoom 14), wheelchair access, vegan places, " +
                    "motorhome stops and trail conditions in view while those layers are on. " +
                    "They learn which areas you keep, and which part of the map you look at while a layer is on."
            }

            Service.ChargerStatus -> {
                "NDW open-data servers: live EV charger availability in the Netherlands. Downloads the whole national " +
                    "file (~4.3 MB) at most every few minutes so the server never learns which part of the map you look at. " +
                    "Off in Offline mode."
            }

            Service.Valhalla -> {
                "Valhalla servers: routes by car, bike and on foot. They learn where each route starts and ends."
            }

            Service.PublicTransport -> {
                "Transitous (MOTIS) servers: public transport routes worldwide. They learn where and when each trip starts and ends."
            }

            Service.OsmApi -> {
                "OpenStreetMap API servers: the map problems you report as notes (anonymous unless you sign in to " +
                    "OpenStreetMap and leave Stay anonymous off). They learn each note and where it is."
            }

            Service.Panoramax -> {
                "Panoramax servers: street-level photos of the places you open. They learn where each place you open is; " +
                    "each photo loads from the Panoramax instance that holds it."
            }

            Service.Terrain -> {
                "Elevation tiles the Terrain map shades hills from, while you show it. " +
                    "Each address has {z}, {x} and {y}, or {bbox-epsg-3857}, in it. They learn which part of the map you look at."
            }

            Service.Satellite -> {
                "Imagery tiles of the Satellite map, while you show it. National and regional aerial layers cover their " +
                    "regions only inside their bounds and zoom range; Sentinel-2 covers the rest. " +
                    "Each address has {z}, {x} and {y}, or {bbox-epsg-3857}, in it. They learn which part of the map you look at."
            }

            Service.Transit -> {
                "Custom raster transit tiles (such as OpenRailwayMap) used when you replace the default list; by default " +
                    "the Transit layer uses passenger transit vectors from region packs and Overpass outside them. " +
                    "Each custom address has {z}, {x} and {y}, or {bbox-epsg-3857}, in it and learns which part of the map you look at."
            }

            Service.Cycling -> {
                "Tiles of signed cycle routes, while the Cycling layer is on. " +
                    "Each address has {z}, {x} and {y}, or {bbox-epsg-3857}, in it. They learn which part of the map you look at."
            }

            Service.Hiking -> {
                "Tiles of signed hiking trails, while the Hiking layer is on. " +
                    "Each address has {z}, {x} and {y}, or {bbox-epsg-3857}, in it. They learn which part of the map you look at."
            }

            Service.BtcMap -> {
                "BTC Map servers: the places that take bitcoin, while the Bitcoin layer is on. The whole list (about 4 MB) " +
                    "comes once and is brought up to date when a day old, so they never learn which part of the map you look at."
            }

            Service.OpenMeteo -> {
                "Open-Meteo servers: the last 14 days of rain and temperature for the Foraging layer, asked by 0.1° " +
                    "grid cells (~11 km) rather than your exact view. Off in Offline mode."
            }

            Service.FuelPrices -> {
                "Per-country fuel price feeds for Denmark, France, Spain, Italy, Austria, Portugal, Slovenia, Croatia, " +
                    "Luxembourg, Belgium, Iceland, Western Australia, Mexico and Taiwan. The phone downloads whole-country files and never sends your position. Off in Offline mode."
            }

            Service.Departures -> {
                "Timetable servers: the next departures from the public transport stops you open. " +
                    "Transport API covers Switzerland and border towns; Transitous / MOTIS covers stops worldwide. " +
                    "They learn where each opened stop is."
            }

            Service.PkarrRelay -> {
                "Pkarr relays: find the homeserver that holds someone's Pubky data."
            }

            Service.AuthRelay -> {
                "Carries your sign-in from Pubky Ring or Pubky Passport to this app."
            }

            Service.Passport -> {
                "Opens in your browser to approve a sign-in without Pubky Ring. The first one opens; " +
                    "each keeps its own identities."
            }

            Service.ExperimentalNexus -> {
                "Nexus servers that index typed posts: which ones there are about a place you open, and how many of each " +
                    "kind. What each says is read from its author's homeserver. They learn the places you open."
            }
        }

internal val StorageChoice.title: String
    get() =
        when (this) {
            StorageChoice.PhoneOnly -> "Phone only"
            StorageChoice.HomeserverPrivate -> "Homeserver, private"
            StorageChoice.Public -> "Public"
        }

internal val StorageChoice.explanation: String
    get() =
        when (this) {
            StorageChoice.PhoneOnly -> "Stays on this phone. Pubky Maps never uploads it."
            StorageChoice.HomeserverPrivate -> "On your homeserver, not public, readable by the homeserver operator."
            StorageChoice.Public -> "On your homeserver, readable by anyone, marked Public in the app."
        }

internal val DataKind.title: String
    get() =
        when (this) {
            DataKind.SavedPlaces -> "Bookmarks"
            DataKind.HomeAndWork -> "Home and work"
            DataKind.Lists -> "Collections"
            DataKind.CheckIns -> "Check-ins"
            DataKind.RecordedTracks -> "Recorded tracks"
            DataKind.LocationHistory -> "Location history"
            DataKind.PhotoLocations -> "Photo locations"
            DataKind.Tags -> "Tags"
            DataKind.ReviewsAndPosts -> "Posts"
        }

internal val DataKind.description: String
    get() =
        when (this) {
            DataKind.SavedPlaces -> {
                "Places you bookmark for later."
            }

            DataKind.HomeAndWork -> {
                "Your home and work addresses."
            }

            DataKind.Lists -> {
                "New collections of places you make (you can pick another place for each collection)."
            }

            DataKind.CheckIns -> {
                "Places you say you were at."
            }

            DataKind.RecordedTracks -> {
                "Routes you record on the move."
            }

            DataKind.LocationHistory -> {
                "Where your phone has been, over time."
            }

            DataKind.PhotoLocations -> {
                "The spot stored inside a photo. Phone only removes it before a photo is posted; camera and phone details are always removed."
            }

            DataKind.Tags -> {
                "Tags you put on places."
            }

            DataKind.ReviewsAndPosts -> {
                "Posts you write about places."
            }
        }

/** Why a kind that is public by nature has no choice. */
internal const val PUBLIC_BY_NATURE = "Always public: anyone can read them and see they are yours."

/** The badge on a kind of data anyone can read. */
internal const val PUBLIC_BADGE = "Public"

internal val OpenInApp.title: String
    get() =
        when (this) {
            OpenInApp.GoogleMaps -> "Google Maps"
            OpenInApp.AppleMaps -> "Apple Maps"
            OpenInApp.Waze -> "Waze"
            OpenInApp.OrganicMaps -> "Organic Maps"
            OpenInApp.CoMaps -> "CoMaps"
            OpenInApp.OsmAnd -> "OsmAnd"
            OpenInApp.HereWeGo -> "HERE WeGo"
            OpenInApp.AnyGeoApp -> "Other map apps"
        }

/** A note under the app's name, where its name alone does not say what happens. */
internal val OpenInApp.note: String?
    get() =
        when (this) {
            OpenInApp.AppleMaps -> "Opens Apple's web map. There is no Apple Maps app for Android."
            OpenInApp.AnyGeoApp -> "Any map app on this phone, picked from a list (a geo: link)."
            else -> null
        }

internal val LookUpSite.title: String
    get() =
        when (this) {
            LookUpSite.BookingCom -> "Booking.com"
            LookUpSite.Tripadvisor -> "Tripadvisor"
            LookUpSite.GoogleMaps -> "Google Maps"
        }

internal val LookUpSite.note: String
    get() =
        when (this) {
            LookUpSite.BookingCom -> "Hotels: opens the place page or searches Booking.com."
            LookUpSite.Tripadvisor -> "Hotels, food and sights: opens the place page or searches Tripadvisor."
            LookUpSite.GoogleMaps -> "Hotels, food and sights: opens the place page or searches Google Maps."
        }

internal const val SYNONYM_BADGE = "Synonym"
internal const val SYNONYM_EXPLANATION =
    "Marked Synonym: run by Synonym, the company behind Pubky, or by the Pubky Maps team. " +
        "The map keeps working without them."
