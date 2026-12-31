package to.pubky.maps.offline

import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LocalitiesTest {
    private fun label(
        name: String,
        kind: String,
        lat: Double,
        lon: Double,
    ) = OfflinePlace(name, null, "place", kind, null, GeoPoint(lat, lon))

    private fun cafe(
        lat: Double,
        lon: Double,
    ) = OfflinePlace("Café", null, "amenity", "cafe", "Café", GeoPoint(lat, lon))

    // About 111 m per 0.001° of latitude.
    private val zurich = label("Zürich", "city", 47.3700, 8.5400)
    private val hottingen = label("Hottingen", "quarter", 47.3700, 8.5600)
    private val zollikerberg = label("Zollikerberg", "village", 47.3450, 8.6000)
    private val winterthur = label("Winterthur", "town", 47.5000, 8.7240)
    private val winterthurOldTown = label("Winterthur", "suburb", 47.5000, 8.7250)

    private val localities = Localities(listOf(zurich, hottingen, zollikerberg, winterthur, winterthurOldTown))

    @Test
    fun aPlaceIsInTheNearestDistrictAndSettlementForTheirReach() {
        assertEquals("Hottingen, Zürich", localities.of(cafe(47.3705, 8.5590)))
        // 4.4 km from the city's centre and 0.9 km from the village: the city reaches six times as far.
        assertEquals("Zürich", localities.at(47.3500, 8.5900))
        // In the village's centre the village wins.
        assertEquals("Zollikerberg", localities.at(47.3452, 8.6002))
    }

    @Test
    fun aLabelFartherThanItsReachNamesNothing() {
        // 1.4 km from Hottingen (a quarter reaches 1.2 km), 0.2 km from Zürich's centre.
        assertEquals("Zürich", localities.at(47.3700, 8.5420))
        // 30 km from every label.
        assertNull(localities.at(47.1000, 8.2000))
        assertNull(Localities(emptyList()).at(47.37, 8.54))
    }

    @Test
    fun aDistrictNamedAsItsTownIsSaidOnce() {
        assertEquals("Winterthur", localities.at(47.5010, 8.7250))
    }

    @Test
    fun aSettlementHasNoLocalityAndADistrictOnlyItsSettlement() {
        assertNull(localities.of(zurich))
        assertNull(localities.of(winterthur))
        assertEquals("Zürich", localities.of(hottingen))
        // A label never names itself: the old town's suburb label is not "Winterthur" twice nor itself.
        assertNull(localities.of(winterthurOldTown))
        // A hamlet is a district: it is named after its village.
        assertEquals("Zollikerberg", localities.of(label("Waltikon", "hamlet", 47.3500, 8.6000)))
        // Other labels (a named locality without people) get their district too.
        assertEquals("Hottingen, Zürich", localities.of(label("Dolder", "locality", 47.3705, 8.5590)))
    }

    @Test
    fun aCityReachesOverManyCells() {
        // 11 km north of Zürich's centre, where no other label is: still within its 12 km.
        assertEquals("Zürich", localities.at(47.4690, 8.5400))
        assertNull(localities.at(47.4800, 8.5400))
    }

    @Test
    fun labelsReachAcrossTheAntimeridian() {
        // Taveuni / Rabi in Fiji: a town at 179.98° names places 4 km east at -179.98° across ±180°.
        val town = label("Somosomo", "town", -16.7900, 179.9800)
        val district = label("Wairiki", "quarter", -16.7900, -179.9950)
        val across = Localities(listOf(town, district))
        assertEquals("Wairiki, Somosomo", across.at(-16.7900, -179.9980))
        assertEquals("Wairiki, Somosomo", across.of(cafe(-16.7900, 179.9980)))
        assertEquals("Somosomo", across.at(-16.7900, -179.9800))
    }

    @Test
    fun namedSkipsLabelsSharingThePlacesName() {
        assertNull(localities.named("Zürich", 47.3700, 8.5400))
        assertEquals("Zürich", localities.named("Hottingen", 47.3705, 8.5590))
        assertEquals("Hottingen, Zürich", localities.named("Kunsthaus", 47.3705, 8.5590))
        assertEquals("Hottingen, Zürich", localities.named("   ", 47.3705, 8.5590))
    }

    @Test
    fun highLatitudeAndBoundaryLabelsWrapAcrossAntimeridianWithoutDuplicateCells() {
        // Near 89.5° N, cos(lat) clamps to MIN_COS = 0.01, so a city reaches > 500 cells east and west.
        val polarSettlement = label("North Pole", "city", 89.5000, 179.9900)
        val polarDistrict = label("Polar Quarter", "quarter", 89.5000, -179.9900)
        val polar = Localities(listOf(polarSettlement, polarDistrict))
        assertEquals("Polar Quarter, North Pole", polar.at(89.5000, 180.0))
        assertEquals("Polar Quarter, North Pole", polar.at(89.5000, -180.0))

        val seen = HashSet<Long>()
        var total = 0
        var sawSeam = false
        Localities.forEachCell(89.5, 179.99, 12_000.0) { row, column ->
            assertTrue(column in 0 until 18_000, "column out of range: $column")
            if (column == 9_000) sawSeam = true
            val key = (row.toLong() shl 32) or (column.toLong() and 0xffffffffL)
            assertTrue(seen.add(key), "duplicate cell ($row, $column)")
            total++
        }
        assertEquals(seen.size, total)
        assertTrue(sawSeam)
    }

    @Test
    fun fullCircleReachVisitsEveryColumnOncePerRow() {
        // Reach large enough at 89.5° N to exceed 18,000 raw columns.
        var checkedRow = Int.MIN_VALUE
        var total = 0
        val seenInRow = BooleanArray(18_000)
        var checkedRowColumns = 0
        val rowSet = HashSet<Int>()
        Localities.forEachCell(89.5, 179.99, 201_000.0) { row, column ->
            assertTrue(column in 0 until 18_000, "column out of range: $column")
            rowSet.add(row)
            if (checkedRow == Int.MIN_VALUE) checkedRow = row
            if (row == checkedRow) {
                assertTrue(!seenInRow[column], "duplicate column $column in row $row")
                seenInRow[column] = true
                checkedRowColumns++
            }
            total++
        }
        assertEquals(18_000, checkedRowColumns)
        assertEquals(rowSet.size * 18_000, total)
    }

    @Test
    fun nonFiniteOrNegativeGridInputsVisitNoCells() {
        var calls = 0
        Localities.forEachCell(Double.NaN, 8.54, 12_000.0) { _, _ -> calls++ }
        Localities.forEachCell(47.37, Double.POSITIVE_INFINITY, 12_000.0) { _, _ -> calls++ }
        Localities.forEachCell(47.37, 8.54, Double.NaN) { _, _ -> calls++ }
        Localities.forEachCell(47.37, 8.54, Double.POSITIVE_INFINITY) { _, _ -> calls++ }
        Localities.forEachCell(47.37, 8.54, -1.0) { _, _ -> calls++ }
        assertEquals(0, calls)
    }
}
