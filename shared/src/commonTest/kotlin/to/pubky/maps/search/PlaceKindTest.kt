package to.pubky.maps.search

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import kotlin.test.Test
import kotlin.test.assertEquals

class PlaceKindTest {
    @Test
    fun cafesBarsAndBakeriesHaveTheirOwnKindOtherPlacesToEatStayFood() {
        assertEquals(PlaceKind.Cafe, placeKindOf("amenity", "cafe", photonType = null))
        assertEquals(PlaceKind.Cafe, placeKindOf("shop", "coffee", photonType = null))
        assertEquals(PlaceKind.Bar, placeKindOf("amenity", "bar", photonType = null))
        assertEquals(PlaceKind.Bar, placeKindOf("amenity", "pub", photonType = null))
        assertEquals(PlaceKind.Bar, placeKindOf("amenity", "biergarten", photonType = null))
        assertEquals(PlaceKind.Bakery, placeKindOf("shop", "bakery", photonType = null))
        assertEquals(PlaceKind.Bakery, placeKindOf("shop", "pastry", photonType = null))
        for (value in listOf("restaurant", "fast_food", "ice_cream", "food_court")) {
            assertEquals(PlaceKind.Food, placeKindOf("amenity", value, photonType = null), value)
        }
        for (value in listOf("confectionery", "deli", "chocolate")) {
            assertEquals(PlaceKind.Food, placeKindOf("shop", value, photonType = null), value)
        }
        // Another key with the same value is no bakery.
        assertEquals(PlaceKind.Other, placeKindOf("craft", "bakery", photonType = null))
    }

    /** The kinds the search page offers as tiles: a tile, its rows and its marks on the map share one icon. */
    @Test
    fun supermarketsHotelsPharmaciesAndPetrolStationsHaveTheirOwnKind() {
        assertEquals(PlaceKind.Supermarket, placeKindOf("shop", "supermarket", photonType = null))
        for (value in listOf("hotel", "hostel", "guest_house", "motel")) {
            assertEquals(PlaceKind.Hotel, placeKindOf("tourism", value, photonType = null), value)
        }
        assertEquals(PlaceKind.Pharmacy, placeKindOf("amenity", "pharmacy", photonType = null))
        assertEquals(PlaceKind.Fuel, placeKindOf("amenity", "fuel", photonType = null))
        // Other shops keep the bag, a drugstore is a shop, and a museum is no hotel.
        assertEquals(PlaceKind.Shop, placeKindOf("shop", "convenience", photonType = null))
        assertEquals(PlaceKind.Shop, placeKindOf("shop", "chemist", photonType = null))
        assertEquals(PlaceKind.Culture, placeKindOf("tourism", "museum", photonType = null))
        val business = listOf("Thing", "Organization", "Place", "LocalBusiness")
        assertEquals(PlaceKind.Supermarket, placeKindOf(business + "Store" + "GroceryStore"))
        assertEquals(PlaceKind.Hotel, placeKindOf(business + "LodgingBusiness" + "Hotel"))
        assertEquals(PlaceKind.Pharmacy, placeKindOf(business + "MedicalBusiness" + "Pharmacy"))
        assertEquals(PlaceKind.Fuel, placeKindOf(business + "AutomotiveBusiness" + "GasStation"))
        assertEquals(PlaceKind.Shop, placeKindOf(business + "Store" + "BookStore"))
    }

    /** Every kind has an icon for rows and a pin and a badge for the map, on the grids they are drawn on. */
    @Test
    fun everyKindHasItsIconPinAndBadge() {
        for (kind in PlaceKind.entries) {
            assertEquals(960f, kind.icon.viewportWidth, kind.name)
            assertEquals(24f, pinIcon(kind, Color.Red).viewportWidth, kind.name)
            assertEquals(30f, pinIcon(kind, Color.Red).viewportHeight, kind.name)
            assertEquals(24f, badgeIcon(kind, Color.Red).viewportWidth, kind.name)
            assertEquals(24f, badgeIcon(kind, Color.Red).viewportHeight, kind.name)
        }
        val overture = overturePinIcon(Color.Gray)
        assertEquals(24f, overture.viewportWidth)
        assertEquals(30f, overture.viewportHeight)
    }

    @Test
    fun bakeryGlyphIsScaledUpOnBadgesAndPinsForLegibility() {
        val foodBadge = glyphGroup(badgeIcon(PlaceKind.Food, Color.Red))
        val bakeryBadge = glyphGroup(badgeIcon(PlaceKind.Bakery, Color.Red))
        assertEquals(bakeryBadge.scaleX, bakeryBadge.scaleY)
        assertEquals(1.18f, bakeryBadge.scaleX / foodBadge.scaleX, 0.001f)

        val foodPin = glyphGroup(pinIcon(PlaceKind.Food, Color.Red))
        val bakeryPin = glyphGroup(pinIcon(PlaceKind.Bakery, Color.Red))
        assertEquals(bakeryPin.scaleX, bakeryPin.scaleY)
        assertEquals(1.18f, bakeryPin.scaleX / foodPin.scaleX, 0.001f)

        for (unscaled in listOf(PlaceKind.Cafe, PlaceKind.Bar, PlaceKind.Other)) {
            assertEquals(foodBadge.scaleX, glyphGroup(badgeIcon(unscaled, Color.Red)).scaleX, unscaled.name)
            assertEquals(foodPin.scaleX, glyphGroup(pinIcon(unscaled, Color.Red)).scaleX, unscaled.name)
        }
        assertEquals(foodPin.scaleX, glyphGroup(overturePinIcon(Color.Gray)).scaleX)
    }

    private fun glyphGroup(icon: ImageVector): VectorGroup =
        icon.root
            .filterIsInstance<VectorGroup>()
            .last()

    @Test
    fun aPinakesTypeGivesTheKindOfItsMostSpecificKnownType() {
        val food = listOf("Thing", "Organization", "Place", "LocalBusiness", "FoodEstablishment")
        assertEquals(PlaceKind.Cafe, placeKindOf(food + "CafeOrCoffeeShop"))
        assertEquals(PlaceKind.Bar, placeKindOf(food + "BarOrPub"))
        assertEquals(PlaceKind.Bakery, placeKindOf(food + "Bakery"))
        assertEquals(PlaceKind.Food, placeKindOf(food + "Restaurant"))
        assertEquals(PlaceKind.Food, placeKindOf(food))
        // A type kept offline has no ancestors.
        assertEquals(PlaceKind.Bar, placeKindOf(listOf("BarOrPub")))
    }

    @Test
    fun overtureCategoriesMatchWholeWordsSoMarketingIsNotShop() {
        for (marketing in listOf("internet_marketing_service", "b2b_marketing_consultant", "marketing_agency")) {
            assertEquals(PlaceKind.Other, overturePlaceKindOf(marketing), marketing)
        }
        for (shop in listOf("shopping", "shopping_mall", "flea_market", "shoe_shop", "pet_store", "bookstore")) {
            assertEquals(PlaceKind.Shop, overturePlaceKindOf(shop), shop)
        }
    }

    @Test
    fun aerialwayStationsAndFunicularsHaveTransitKind() {
        assertEquals(PlaceKind.Transit, placeKindOf("aerialway", "station", photonType = null))
        assertEquals(PlaceKind.Transit, placeKindOf("railway", "funicular", photonType = null))
        assertEquals(PlaceKind.Transit, placeKindOf("railway", "light_rail", photonType = null))
        assertEquals(PlaceKind.Transit, placeKindOf("railway", "monorail", photonType = null))
    }

    @Test
    fun caravanSitesCampsitesAndCarParksHaveDistinctKindsAndIcons() {
        assertEquals(PlaceKind.CaravanSite, placeKindOf("tourism", "caravan_site", photonType = null))
        assertEquals(PlaceKind.CampSite, placeKindOf("tourism", "camp_site", photonType = null))
        assertEquals(PlaceKind.Parking, placeKindOf("amenity", "parking", photonType = null))

        val business = listOf("Thing", "Organization", "Place", "LocalBusiness")
        assertEquals(PlaceKind.CaravanSite, placeKindOf(business + "LodgingBusiness" + "RVPark"))
        assertEquals(PlaceKind.CampSite, placeKindOf(business + "LodgingBusiness" + "Campground"))
        assertEquals(PlaceKind.Parking, placeKindOf(listOf("Thing", "Place", "CivicStructure", "ParkingFacility")))

        assertEquals(PlaceKind.CaravanSite, overturePlaceKindOf("rv_park"))
        assertEquals(PlaceKind.CaravanSite, overturePlaceKindOf("caravan_site"))
        assertEquals(PlaceKind.CampSite, overturePlaceKindOf("campground"))
        assertEquals(PlaceKind.CampSite, overturePlaceKindOf("camp_site"))
        assertEquals(PlaceKind.Parking, overturePlaceKindOf("parking"))
        assertEquals(PlaceKind.Parking, overturePlaceKindOf("parking_lot"))

        val overnightIcons = setOf(PlaceKind.CaravanSite.icon, PlaceKind.CampSite.icon, PlaceKind.Parking.icon, PlaceKind.Other.icon)
        assertEquals(4, overnightIcons.size)
    }

    @Test
    fun semicolonDelimitedOsmTagValuesResolveFirstKnownKind() {
        assertEquals(PlaceKind.CaravanSite, placeKindOf("tourism", "caravan_site;camp_site", photonType = null))
        assertEquals(PlaceKind.CaravanSite, placeKindOf("tourism", " Caravan_Site ; camp_site", photonType = null))
        assertEquals(PlaceKind.CampSite, placeKindOf("tourism", "camp_site;caravan_site", photonType = null))
        assertEquals(PlaceKind.CampSite, placeKindOf("tourism", "viewpoint_none;camp_site", photonType = null))
        assertEquals(PlaceKind.Parking, placeKindOf("amenity", "parking;sanitary_dump_station", photonType = null))
        assertEquals(PlaceKind.Culture, placeKindOf("tourism", "museum;attraction", photonType = null))
        assertEquals(PlaceKind.Other, placeKindOf("tourism", " ; ", photonType = null))
        assertEquals(PlaceKind.Area, placeKindOf(null, null, photonType = "city"))
        assertEquals(PlaceKind.Street, placeKindOf(null, null, photonType = "street"))
    }
}
