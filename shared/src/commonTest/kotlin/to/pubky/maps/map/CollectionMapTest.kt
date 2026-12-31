package to.pubky.maps.map

import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkedPlaceState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.write.BookmarkSort
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.SavedEntry
import to.pubky.maps.write.collectionPointOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CollectionMapTest {
    private val schober = "https://www.openstreetmap.org/node/270803095"
    private val lindenhof = "https://www.openstreetmap.org/way/4"
    private val geoPlace = "geo:47.37689,8.54169"
    private val unplaced = "https://www.openstreetmap.org/node/999"

    @Test
    fun firstCollectionRowEndIgnoresScrolledStateAndTargetsFirstPlace() {
        val descItem = FakeItem(key = "desc", index = 0, offset = 0, size = 40)
        val firstPlaceItem = FakeItem(key = "item:0", index = 1, offset = 40, size = 72)
        assertEquals(112, firstCollectionRowEnd(FakeLayout(listOf(descItem, firstPlaceItem)), "item:0"))
        assertNull(firstCollectionRowEnd(FakeLayout(listOf(descItem.copy(offset = -10), firstPlaceItem)), "item:0"))
        assertNull(firstCollectionRowEnd(FakeLayout(listOf(firstPlaceItem)), "item:0"))
    }

    private data class FakeItem(
        override val key: Any,
        override val index: Int,
        override val offset: Int,
        override val size: Int,
    ) : LazyListItemInfo {
        override val contentType: Any? = null
    }

    private class FakeLayout(
        override val visibleItemsInfo: List<LazyListItemInfo>,
    ) : LazyListLayoutInfo {
        override val viewportStartOffset: Int = 0
        override val viewportEndOffset: Int = 500
        override val totalItemsCount: Int = visibleItemsInfo.size
        override val viewportSize: IntSize = IntSize(400, 500)
        override val afterContentPadding: Int = 8
    }

    @Test
    fun shownCollectionReturnsNullForNullOrMissingUri() {
        val own = OwnData(lists = listOf(OwnList("phone:1", Kept.Phone, "Walks", listOf(schober))))
        assertNull(shownCollectionOf(null, own))
        assertNull(shownCollectionOf("phone:missing", own))
    }

    @Test
    fun collectionPointOfPrefersListThenAccountThenSavedThenGeo() {
        val listPoint = GeoPoint(1.0, 1.0)
        val accountPoint = GeoPoint(2.0, 2.0)
        val savedPoint = GeoPoint(3.0, 3.0)
        val list = OwnList("phone:1", Kept.Phone, "Walks", listOf(geoPlace), points = mapOf(geoPlace to listPoint))
        assertEquals(listPoint, collectionPointOf(geoPlace, list, mapOf(geoPlace to accountPoint)) { savedPoint })
        val noListPoint = list.copy(points = emptyMap())
        assertEquals(accountPoint, collectionPointOf(geoPlace, noListPoint, mapOf(geoPlace to accountPoint)) { savedPoint })
        assertEquals(savedPoint, collectionPointOf(geoPlace, noListPoint, emptyMap()) { savedPoint })
        assertEquals(GeoPoint(47.37689, 8.54169), collectionPointOf(geoPlace, noListPoint, emptyMap()) { null })
        assertNull(collectionPointOf(schober, noListPoint, emptyMap()) { null })
    }

    @Test
    fun shownCollectionNumbersPlacedItemsAndNotesMissingLocations() {
        val list =
            OwnList(
                uri = "phone:1",
                kept = Kept.Phone,
                name = "Zürich walk",
                items = listOf(schober, unplaced, geoPlace),
                names = mapOf(schober to "Conditorei Schober"),
                points = mapOf(schober to GeoPoint(47.3722, 8.5446)),
            )
        val own =
            OwnData(
                lists = listOf(list),
                names = mapOf(unplaced to "Hidden bench"),
                summaries = mapOf(schober to "Café · Napfgasse 4"),
                pointPlaces = setOf(geoPlace),
            )
        val shown = assertNotNull(shownCollectionOf("phone:1", own))
        assertEquals(2, shown.placedCount)
        assertEquals("2\u00A0of\u00A03 places on map", collectionMapCountText(shown))
        assertEquals(listOf(1, null, 2), shown.places.map { it.number })
        assertEquals("Conditorei Schober", shown.places[0].name)
        assertEquals("Café\u00A0· Napfgasse 4", shown.places[0].line)
        assertEquals("Hidden bench", shown.places[1].name)
        assertEquals(NO_COLLECTION_LOCATION_TEXT, shown.places[1].line)
        assertEquals(GeoPoint(47.37689, 8.54169), shown.places[2].point)
        assertTrue(shown.places[2].pointPage)
    }

    @Test
    fun shownCollectionTellsSameNamedPlacesApartByPoint() {
        val coop1 = "https://www.openstreetmap.org/node/1"
        val coop2 = "https://www.openstreetmap.org/node/2"
        val list =
            OwnList(
                uri = "pubky://me/pub/social/v1/posts/L1",
                kept = Kept.Public,
                name = "Shops",
                items = listOf(coop1, coop2),
            )
        val own =
            OwnData(
                lists = listOf(list),
                names = mapOf(coop1 to "Coop", coop2 to "Coop"),
                points = mapOf(coop1 to GeoPoint(47.37, 8.54), coop2 to GeoPoint(47.38, 8.55)),
            )
        val shown = assertNotNull(shownCollectionOf(list.uri, own))
        assertEquals("2 places", collectionMapCountText(shown))
        assertEquals("47.37, 8.54", shown.places[0].line)
        assertEquals("47.38, 8.55", shown.places[1].line)
    }

    @Test
    fun shownCollectionUsesSavedBookmarkPointFallback() {
        val list = OwnList("pubky://me/pub/social/v1/posts/L1", Kept.Private, "Spots", listOf(lindenhof))
        val own =
            OwnData(
                lists = listOf(list),
                saved = listOf(SavedEntry(lindenhof, Kept.Private, "Lindenhof", point = GeoPoint(47.373, 8.541))),
            )
        val shown = assertNotNull(shownCollectionOf(list.uri, own))
        assertEquals(GeoPoint(47.373, 8.541), shown.places.single().point)
        assertEquals(1, shown.places.single().number)
    }

    @Test
    fun pinFeaturesAndTapLookupMatchByNumberAndIgnoreUnplacedOrStale() {
        val places =
            listOf(
                CollectionMapPlace(schober, "Schober", null, GeoPoint(47.3722, 8.5446), number = 1, pointPage = false),
                CollectionMapPlace(unplaced, "No point", NO_COLLECTION_LOCATION_TEXT, null, number = null, pointPage = false),
                CollectionMapPlace(schober, "Schober again", null, GeoPoint(47.3722, 8.5446), number = 2, pointPage = false),
            )
        val features = collectionPinFeatures(places)
        assertEquals(2, features.features.size)
        val stale = JsonObject(mapOf(tapKeyProperty("99")))
        val hitTwo = features.features[1].properties
        assertEquals(2, collectionPlaceOfPin(listOf(stale, hitTwo), places)?.number)
        assertNull(collectionPlaceOfPin(listOf(stale), places))
        assertEquals(JsonPrimitive("1"), features.features[0].properties["n"])
    }

    @Test
    fun collectionFitBoundsFramesOneOrMorePointsAndClampsEdges() {
        assertNull(collectionFitBounds(emptyList()))
        val single =
            listOf(CollectionMapPlace(schober, "Schober", null, GeoPoint(47.3722, 8.5446), number = 1, pointPage = false))
        val oneBox = assertNotNull(collectionFitBounds(single))
        assertEquals(47.3722 - 0.001, oneBox.south, 1e-6)
        assertEquals(47.3722 + 0.001, oneBox.north, 1e-6)
        assertEquals(8.5446 - 0.001, oneBox.west, 1e-6)
        assertEquals(8.5446 + 0.001, oneBox.east, 1e-6)

        val poles =
            listOf(
                CollectionMapPlace(schober, "Edge", null, GeoPoint(-85.0, 0.0), number = 1, pointPage = false),
                CollectionMapPlace(lindenhof, "Other", null, GeoPoint(85.0, 10.0), number = 2, pointPage = false),
            )
        val clamped = assertNotNull(collectionFitBounds(poles))
        assertEquals(-85.0, clamped.south, 1e-6)
        assertEquals(85.0, clamped.north, 1e-6)
        assertEquals(-0.001, clamped.west, 1e-6)
        assertEquals(10.001, clamped.east, 1e-6)
    }

    @Test
    fun collectionFitBoundsFramesAntimeridianAndClampsBothLatitudesPast85() {
        val fiji =
            listOf(
                CollectionMapPlace(schober, "West", null, GeoPoint(-16.80, 179.95), number = 1, pointPage = false),
                CollectionMapPlace(lindenhof, "East", null, GeoPoint(-16.75, -179.95), number = 2, pointPage = false),
            )
        val fijiBox = assertNotNull(collectionFitBounds(fiji))
        assertEquals(179.949, fijiBox.west, 1e-6)
        assertEquals(180.051, fijiBox.east, 1e-6)

        val farNorth = listOf(CollectionMapPlace(schober, "North", null, GeoPoint(89.0, 0.0), number = 1, pointPage = false))
        val northBox = assertNotNull(collectionFitBounds(farNorth))
        assertTrue(northBox.south <= northBox.north, "south=${northBox.south} > north=${northBox.north}")
        assertEquals(85.0, northBox.south, 1e-6)
        assertEquals(85.0, northBox.north, 1e-6)

        val farSouth = listOf(CollectionMapPlace(schober, "South", null, GeoPoint(-89.0, 0.0), number = 1, pointPage = false))
        val southBox = assertNotNull(collectionFitBounds(farSouth))
        assertTrue(southBox.south <= southBox.north, "south=${southBox.south} > north=${southBox.north}")
        assertEquals(-85.0, southBox.south, 1e-6)
        assertEquals(-85.0, southBox.north, 1e-6)
    }

    @Test
    fun collectionPlaceRefUsesCoordinatesForPointPageAndMapForOsm() {
        val pointItem = CollectionMapPlace(geoPlace, "Dropped", null, GeoPoint(47.37689, 8.54169), number = 1, pointPage = true)
        val osmItem = CollectionMapPlace(schober, "Schober", null, GeoPoint(47.3722, 8.5446), number = 2, pointPage = false)
        assertEquals(PlaceSource.Coordinates, collectionPlaceRef(pointItem).source)
        val osmRef = collectionPlaceRef(osmItem)
        assertEquals(PlaceSource.Map, osmRef.source)
        assertEquals(270803095L, osmRef.osm?.id)
    }

    @Test
    fun isExternalLinkedPlaceOpeningAllowsCollectionOpeningAndRejectsExternalOnes() {
        assertFalse(isExternalLinkedPlaceOpening(linkedPlaceOpening = false, linkedPlaceGeneration = 1, collectionLinkedGeneration = null))
        assertFalse(isExternalLinkedPlaceOpening(linkedPlaceOpening = true, linkedPlaceGeneration = 3, collectionLinkedGeneration = 3))
        assertTrue(isExternalLinkedPlaceOpening(linkedPlaceOpening = true, linkedPlaceGeneration = 4, collectionLinkedGeneration = null))
        assertTrue(isExternalLinkedPlaceOpening(linkedPlaceOpening = true, linkedPlaceGeneration = 5, collectionLinkedGeneration = 3))
    }

    @Test
    fun resolvedPinnedPointUsesLinkedOrTappedOrCardPointWhenPlaceOpenedWithoutPoint() {
        val point = GeoPoint(47.3722, 8.5446)
        val osmWithoutPoint = PlaceRef(schober, "Schober", point = null, osm = null, source = PlaceSource.LinkText)
        assertEquals(
            point,
            resolvedPinnedPoint(
                pickingMapEnd = false,
                linkedPlace = LinkedPlaceState(place = osmWithoutPoint.copy(point = point)),
                tapped = null,
                shownPlace = osmWithoutPoint.copy(point = point),
                openCardPoint = null,
            ),
        )
        assertEquals(
            point,
            resolvedPinnedPoint(
                pickingMapEnd = false,
                linkedPlace = LinkedPlaceState(place = osmWithoutPoint),
                tapped = null,
                shownPlace = osmWithoutPoint,
                openCardPoint = schober to point,
            ),
        )
        assertNull(
            resolvedPinnedPoint(
                pickingMapEnd = true,
                linkedPlace = LinkedPlaceState(place = osmWithoutPoint.copy(point = point)),
                tapped = null,
                shownPlace = osmWithoutPoint.copy(point = point),
                openCardPoint = schober to point,
            ),
        )
        assertNull(
            resolvedPinnedPoint(
                pickingMapEnd = false,
                linkedPlace = LinkedPlaceState(place = osmWithoutPoint.copy(query = "Schober")),
                tapped = null,
                shownPlace = osmWithoutPoint.copy(query = "Schober"),
                openCardPoint = schober to point,
            ),
        )
    }

    @Test
    fun collectionFitPaddingClearsSearchBarSafeAreaNoticeAndTopPin() {
        val phone = collectionFitPadding(DpSize(412.dp, 915.dp), safeTop = 48.dp)
        assertTrue(phone.top >= 48.dp + 16.dp + 56.dp + 28.dp)

        val withNotice = collectionFitPadding(DpSize(412.dp, 915.dp), roomTop = 180.dp, safeTop = 48.dp)
        assertTrue(withNotice.top >= 180.dp + 28.dp)

        val tablet = collectionFitPadding(DpSize(1280.dp, 800.dp), safeTop = 32.dp)
        assertTrue(tablet.left > 300.dp)
        assertTrue(tablet.top >= 32.dp + 16.dp + 56.dp + 28.dp)

        val shortPhone = collectionFitPadding(DpSize(412.dp, 480.dp), safeTop = 48.dp)
        assertTrue(shortPhone.top + shortPhone.bottom < 480.dp)
    }

    @Test
    fun shownBookmarksReturnsNullForNullRequestOrEmptyMatch() {
        val own = OwnData(saved = listOf(SavedEntry(schober, Kept.Private, "Conditorei Schober", summary = "Café · Zürich")))
        assertNull(shownBookmarksOf(null, own))
        assertNull(shownBookmarksOf(BookmarksMapRequest(), OwnData()))
        assertNull(shownBookmarksOf(BookmarksMapRequest(query = "Berlin"), own))
    }

    @Test
    fun shownBookmarksFiltersSortsDeduplicatesAndFormatsDistance() {
        val coop = "https://www.openstreetmap.org/node/1"
        val refPoint = GeoPoint(47.3720, 8.5445)
        val own =
            OwnData(
                saved =
                    listOf(
                        SavedEntry(
                            schober,
                            Kept.Private,
                            "Conditorei Schober",
                            point = GeoPoint(47.3722, 8.5446),
                            summary = "Café · Napfgasse 4",
                            savedAt = 100L,
                        ),
                        SavedEntry(
                            schober,
                            Kept.Phone,
                            "Conditorei Schober",
                            point = null,
                            summary = "Café · Napfgasse 4",
                            savedAt = 200L,
                        ),
                        SavedEntry(
                            unplaced,
                            Kept.Private,
                            "Hidden Café",
                            point = null,
                            summary = "Café · Secret",
                            savedAt = 300L,
                        ),
                        SavedEntry(
                            coop,
                            Kept.Private,
                            "Coop",
                            point = GeoPoint(47.3759, 8.5425),
                            summary = "Supermarket · Bahnhofbrücke 1",
                            savedAt = 400L,
                        ),
                        SavedEntry(
                            geoPlace,
                            Kept.Phone,
                            "Bench",
                            point = GeoPoint(47.37689, 8.54169),
                            summary = "Café · Altstadt",
                            savedAt = 500L,
                            pointPage = true,
                        ),
                    ),
                pointPlaces = setOf(geoPlace),
            )
        val request =
            BookmarksMapRequest(
                sort = BookmarkSort.Nearest,
                kindFilter = "Café",
                query = "",
                referencePoint = refPoint,
            )
        val shown = assertNotNull(shownBookmarksOf(request, own, DistanceUnit.Kilometres))
        // Coop excluded by kindFilter; duplicate schober merged while preserving point from the Private entry.
        assertEquals(listOf(schober, geoPlace, unplaced), shown.places.map { it.place })
        assertEquals(2, shown.placedCount)
        assertEquals(listOf(null, null, null), shown.places.map { it.number })
        assertEquals("2\u00A0of\u00A03 places on map\u00A0· Café\u00A0· Nearest", bookmarksMapCountText(shown))
        assertTrue(shown.places[0].line?.contains("Café\u00A0· Napfgasse 4") == true)
        assertTrue(shown.places[0].line?.contains(" m\u00A0· ") == true)
        assertTrue(shown.places[1].pointPage)
        assertEquals(NO_COLLECTION_LOCATION_TEXT, shown.places[2].line)

        val imperial = assertNotNull(shownBookmarksOf(request.copy(query = "Schober"), own, DistanceUnit.MilesFeet))
        assertEquals(1, imperial.places.size)
        assertEquals("1 place\u00A0· Café\u00A0· “Schober”\u00A0· Nearest", bookmarksMapCountText(imperial))
        assertTrue(
            imperial.places
                .single()
                .line
                ?.contains(" ft\u00A0· ") == true,
        )
    }

    @Test
    fun bookmarksPinFeaturesAndTapLookupMatchByPlaceUri() {
        val places =
            listOf(
                CollectionMapPlace(schober, "Schober", null, GeoPoint(47.3722, 8.5446), number = null, pointPage = false),
                CollectionMapPlace(unplaced, "No point", NO_COLLECTION_LOCATION_TEXT, null, number = null, pointPage = false),
                CollectionMapPlace(lindenhof, "Lindenhof", null, GeoPoint(47.373, 8.541), number = null, pointPage = false),
            )
        val features = bookmarksPinFeatures(places)
        assertEquals(2, features.features.size)
        val stale = JsonObject(mapOf(tapKeyProperty("https://www.openstreetmap.org/node/404")))
        val hitSecond = features.features[1].properties
        assertEquals(lindenhof, bookmarksPlaceOfPin(listOf(stale, hitSecond), places)?.place)
        assertNull(bookmarksPlaceOfPin(listOf(stale), places))
    }

    @Test
    fun shownPlaceListSelectsCollectionOrBookmarks() {
        val own =
            OwnData(
                saved = listOf(SavedEntry(schober, Kept.Private, "Conditorei Schober", point = GeoPoint(47.3722, 8.5446))),
                lists = listOf(OwnList("phone:1", Kept.Phone, "Walks", listOf(schober))),
            )
        assertNull(shownPlaceListOf(CollectionMapConfig(), own))
        val col = shownPlaceListOf(CollectionMapConfig(shownUri = "phone:1"), own)
        assertTrue(col is ShownPlaceList.Collection)
        val bmk = shownPlaceListOf(CollectionMapConfig(bookmarks = BookmarksMapRequest()), own)
        assertTrue(bmk is ShownPlaceList.Bookmarks)
        assertEquals(BOOKMARKS_MAP_KEY, bmk.mapKey)
    }

    @Test
    fun shownBookmarksHandles500BookmarksAndBuildsOneFeaturePerPlacedBookmark() {
        val entries =
            (1..500).map { idx ->
                SavedEntry(
                    place = "https://www.openstreetmap.org/node/$idx",
                    kept = Kept.Private,
                    name = "Bookmark $idx",
                    point = GeoPoint(47.0 + idx * 0.0001, 8.5 + idx * 0.0001),
                    savedAt = idx.toLong(),
                )
            }
        val shown = assertNotNull(shownBookmarksOf(BookmarksMapRequest(), OwnData(saved = entries)))
        assertEquals(500, shown.places.size)
        assertEquals(500, shown.placedCount)
        assertEquals("500 places", bookmarksMapCountText(shown))
        assertEquals(500, bookmarksPinFeatures(shown.places).features.size)
    }

    @Test
    fun bookmarksMapRequestSaverIgnoresOutOfRangeAndNonFiniteReferencePoints() {
        val restored =
            assertNotNull(
                BookmarksMapRequest.Saver.restore(
                    listOf("Nearest", "", "Cafe", "95.0", "190.0"),
                ),
            )
        assertNull(restored.referencePoint)
        val nanRestored =
            assertNotNull(
                BookmarksMapRequest.Saver.restore(
                    listOf("Newest", "", "", "NaN", "8.5"),
                ),
            )
        assertNull(nanRestored.referencePoint)
        assertNull(BookmarksMapRequest.Saver.restore(listOf("Newest")))
    }
}
