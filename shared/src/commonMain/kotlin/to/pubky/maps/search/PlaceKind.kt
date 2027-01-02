package to.pubky.maps.search

import to.pubky.maps.place.osmTagValues

/**
 * The kind of a place as search shows it: the icon on its row and on its pin. Coarser than its
 * category ("Museum", "Tram stop"), so a handful of icons cover everything; only the kinds the search
 * page offers as tiles ([SEARCH_GRID]) have their own, so a map of cafés does not read as one of
 * restaurants, and a tile, its rows and its marks on the map share one icon.
 */
enum class PlaceKind {
    /** A place to eat that is none of the kinds below: a restaurant, fast food, an ice cream parlour. */
    Food,

    /** A café, or a shop selling coffee. */
    Cafe,

    /** A bar, a pub or a beer garden. */
    Bar,

    /** A bakery or a pastry shop. */
    Bakery,

    /** A supermarket. */
    Supermarket,

    /** A hotel, a hostel, a guest house or a motel. */
    Hotel,

    /** A pharmacy. */
    Pharmacy,

    /** A petrol station. */
    Fuel,

    /** A caravan or motorhome site. */
    CaravanSite,

    /** A campsite. */
    CampSite,

    /** A car park. */
    Parking,
    Transit,
    Culture,
    Education,

    /** A shop that is none of the kinds above. */
    Shop,
    Nature,

    /** A town, district, region or country. */
    Area,

    /** A street or a street address. */
    Street,

    /** Typed coordinates. */
    Point,

    /** A spot no map has that people logged stays on: a bare `geo:` point on Pubky ([StaySpotSource]). */
    StaySpot,

    /** An event: a concert, a meetup, a talk. */
    Event,
    Other,
}

internal val FOOD_AMENITIES = setOf("restaurant", "fast_food", "ice_cream", "food_court")
internal val BAR_AMENITIES = setOf("bar", "pub", "biergarten")
internal val BAKERY_SHOPS = setOf("bakery", "pastry")
internal val FOOD_SHOPS = setOf("confectionery", "deli", "chocolate")
internal val HOTEL_TOURISM = setOf("hotel", "hostel", "guest_house", "motel")
internal val TRANSIT_TAGS =
    mapOf(
        "highway" to setOf("bus_stop", "platform"),
        "railway" to
            setOf(
                "station",
                "halt",
                "stop",
                "tram_stop",
                "platform",
                "subway_entrance",
                "subway",
                "light_rail",
                "monorail",
                "funicular",
            ),
        "amenity" to setOf("bus_station", "ferry_terminal"),
        "aerialway" to setOf("station"),
        "aeroway" to setOf("aerodrome", "terminal"),
    )
private val CULTURE_AMENITIES = setOf("theatre", "arts_centre", "cinema", "place_of_worship", "concert_hall")
private val CULTURE_TOURISM = setOf("museum", "gallery", "attraction", "artwork", "zoo", "aquarium", "theme_park")
internal val EDUCATION_AMENITIES = setOf("university", "college", "school", "library", "kindergarten")
private val NATURE_LEISURE = setOf("park", "nature_reserve", "garden", "playground")
private val AREA_TYPES = setOf("city", "district", "locality", "county", "state", "country")

/** The kind of an OSM place from its main tag (including `;`-delimited values) and Photon's type. */
internal fun placeKindOf(
    key: String?,
    value: String?,
    photonType: String?,
): PlaceKind {
    if (key == null || value == null) return placeKindForSingleValue(key, null, photonType)
    if (';' !in value) {
        val normalized = value.trim().lowercase().ifEmpty { null }
        return placeKindForSingleValue(key, normalized, photonType)
    }
    val values = value.osmTagValues()
    for (item in values) {
        val kind = placeKindForSingleValue(key, item, photonType)
        if (kind != PlaceKind.Other) return kind
    }
    return placeKindForSingleValue(key, values.firstOrNull(), photonType)
}

private fun placeKindForSingleValue(
    key: String?,
    value: String?,
    photonType: String?,
): PlaceKind =
    when {
        key == "public_transport" || TRANSIT_TAGS[key]?.contains(value) == true -> PlaceKind.Transit
        (key == "amenity" && value == "cafe") || (key == "shop" && value == "coffee") -> PlaceKind.Cafe
        key == "amenity" && value in BAR_AMENITIES -> PlaceKind.Bar
        key == "shop" && value in BAKERY_SHOPS -> PlaceKind.Bakery
        key == "amenity" && value in FOOD_AMENITIES -> PlaceKind.Food
        key == "shop" && value in FOOD_SHOPS -> PlaceKind.Food
        key == "shop" && value == "supermarket" -> PlaceKind.Supermarket
        key == "tourism" && value in HOTEL_TOURISM -> PlaceKind.Hotel
        key == "tourism" && value == "caravan_site" -> PlaceKind.CaravanSite
        key == "tourism" && value == "camp_site" -> PlaceKind.CampSite
        key == "amenity" && value == "parking" -> PlaceKind.Parking
        key == "amenity" && value == "pharmacy" -> PlaceKind.Pharmacy
        key == "amenity" && value == "fuel" -> PlaceKind.Fuel
        key == "amenity" && value in CULTURE_AMENITIES -> PlaceKind.Culture
        key == "tourism" && value in CULTURE_TOURISM -> PlaceKind.Culture
        key == "historic" -> PlaceKind.Culture
        key == "amenity" && value in EDUCATION_AMENITIES -> PlaceKind.Education
        key == "shop" -> PlaceKind.Shop
        key == "natural" || (key == "leisure" && value in NATURE_LEISURE) || (key == "tourism" && value == "viewpoint") -> PlaceKind.Nature
        key == "place" || key == "boundary" || photonType in AREA_TYPES -> PlaceKind.Area
        photonType == "street" || (key == "building" && photonType == "house") -> PlaceKind.Street
        else -> PlaceKind.Other
    }

/** The kind of a Pinakes card from its schema.org type and its ancestors. */
internal fun placeKindOf(typePath: List<String>): PlaceKind =
    when {
        "Event" in typePath -> {
            PlaceKind.Event
        }

        // Before FoodEstablishment, their ancestor in Pinakes' type path.
        "CafeOrCoffeeShop" in typePath -> {
            PlaceKind.Cafe
        }

        "BarOrPub" in typePath -> {
            PlaceKind.Bar
        }

        "Bakery" in typePath -> {
            PlaceKind.Bakery
        }

        "FoodEstablishment" in typePath -> {
            PlaceKind.Food
        }

        "GroceryStore" in typePath -> {
            PlaceKind.Supermarket
        }

        // Before LodgingBusiness, their ancestor in Pinakes' type path.
        "RVPark" in typePath -> {
            PlaceKind.CaravanSite
        }

        "Campground" in typePath -> {
            PlaceKind.CampSite
        }

        "ParkingFacility" in typePath -> {
            PlaceKind.Parking
        }

        "LodgingBusiness" in typePath -> {
            PlaceKind.Hotel
        }

        "Pharmacy" in typePath -> {
            PlaceKind.Pharmacy
        }

        "GasStation" in typePath -> {
            PlaceKind.Fuel
        }

        typePath.any { it in setOf("BusStop", "BusStation", "TrainStation", "SubwayStation", "Airport") } -> {
            PlaceKind.Transit
        }

        typePath.any { it in setOf("Museum", "PlaceOfWorship", "TouristAttraction", "PerformingArtsTheater", "MovieTheater", "Zoo") } -> {
            PlaceKind.Culture
        }

        typePath.any { it in setOf("EducationalOrganization", "Library") } -> {
            PlaceKind.Education
        }

        typePath.any { it == "Store" } -> {
            PlaceKind.Shop
        }

        typePath.any { it in setOf("Park", "Mountain", "BodyOfWater", "Landform") } -> {
            PlaceKind.Nature
        }

        typePath.any { it in setOf("AdministrativeArea", "City") } -> {
            PlaceKind.Area
        }

        else -> {
            PlaceKind.Other
        }
    }

/** The kind of an Overture Maps place from its snake_case category name (`coffee_shop`, `bakery`). */
internal fun overturePlaceKindOf(category: String?): PlaceKind {
    val raw = category?.trim()?.lowercase()?.ifEmpty { null } ?: return PlaceKind.Other
    val words = raw.split('_')
    return when {
        raw == "cafe" || raw == "coffee_shop" || raw == "tea_house" -> {
            PlaceKind.Cafe
        }

        raw == "bar" || raw == "pub" || raw.endsWith("_bar") || raw == "beer_garden" || raw == "nightclub" -> {
            PlaceKind.Bar
        }

        raw == "bakery" || raw == "pastry_shop" -> {
            PlaceKind.Bakery
        }

        raw == "restaurant" || raw.endsWith("_restaurant") || raw == "food_court" || raw == "deli" || raw == "ice_cream_shop" -> {
            PlaceKind.Food
        }

        raw == "supermarket" || raw == "grocery_store" -> {
            PlaceKind.Supermarket
        }

        raw in HOTEL_TOURISM || raw == "bed_and_breakfast" || raw == "resort" -> {
            PlaceKind.Hotel
        }

        raw == "rv_park" || raw == "caravan_site" -> {
            PlaceKind.CaravanSite
        }

        raw == "campground" || raw == "camp_site" -> {
            PlaceKind.CampSite
        }

        raw in setOf("parking", "parking_lot", "parking_garage", "parking_area") -> {
            PlaceKind.Parking
        }

        raw == "pharmacy" -> {
            PlaceKind.Pharmacy
        }

        raw == "gas_station" || raw == "fuel_station" -> {
            PlaceKind.Fuel
        }

        raw in setOf("museum", "art_gallery", "theater", "theatre", "cinema", "historic_site", "landmark") -> {
            PlaceKind.Culture
        }

        raw in setOf("school", "university", "college", "library", "kindergarten") -> {
            PlaceKind.Education
        }

        raw in setOf("park", "nature_reserve", "garden", "playground") -> {
            PlaceKind.Nature
        }

        raw in setOf("bus_station", "train_station", "airport", "ferry_terminal", "subway_station") -> {
            PlaceKind.Transit
        }

        "shop" in words || "store" in words || "market" in words || "shopping" in words ||
            raw in setOf("boutique", "florist", "hair_salon", "bookstore", "bookshop") -> {
            PlaceKind.Shop
        }

        else -> {
            PlaceKind.Other
        }
    }
}

/** Plain singular category fallback when an unnamed place has no brand, operator, or category tag. */
internal fun PlaceKind.alongRouteFallbackLabel(): String =
    when (this) {
        PlaceKind.Food -> "Restaurant"
        PlaceKind.Cafe -> "Café"
        PlaceKind.Bar -> "Bar"
        PlaceKind.Bakery -> "Bakery"
        PlaceKind.Supermarket -> "Supermarket"
        PlaceKind.Hotel -> "Hotel"
        PlaceKind.Pharmacy -> "Pharmacy"
        PlaceKind.Fuel -> "Petrol station"
        PlaceKind.CaravanSite -> "Caravan site"
        PlaceKind.CampSite -> "Campsite"
        PlaceKind.Parking -> "Parking"
        PlaceKind.Transit -> "Transit stop"
        PlaceKind.Culture -> "Place of interest"
        PlaceKind.Education -> "School"
        PlaceKind.Shop -> "Shop"
        PlaceKind.Nature -> "Park"
        PlaceKind.Area -> "Area"
        PlaceKind.Street -> "Street"
        PlaceKind.Point -> "Location"
        PlaceKind.StaySpot -> STAY_SPOT_NAME
        PlaceKind.Event -> "Event"
        PlaceKind.Other -> "Place"
    }
