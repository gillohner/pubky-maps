package to.pubky.maps.search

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
}
