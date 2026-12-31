package to.pubky.maps.map

import to.pubky.maps.fuel.FuelCountryMeta
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelPriceEntry
import to.pubky.maps.fuel.FuelStation
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchResult
import to.pubky.maps.ui.MapColors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SearchPinsTest {
    private val nowEpochSec = 1_800_000_000L

    private val freshMeta =
        FuelCountryMeta(
            country = "fr",
            sourceName = "Prix des carburants",
            sourceUrl = "https://www.prix-carburants.gouv.fr/",
            rhythmHours = 24,
            priceRhythmHours = 168,
            fetchedAt = nowEpochSec - 3_600L,
            sourceUpdatedAt = nowEpochSec - 7_200L,
            stationCount = 4,
            file = "fr.json.gz",
            sha256 = "",
        )

    private val staleFeedMeta =
        freshMeta.copy(
            fetchedAt = nowEpochSec - 40 * 3_600L,
            sourceUpdatedAt = nowEpochSec - 40 * 3_600L,
        )

    private fun stationResult(
        id: Long,
        name: String,
        prices: List<FuelPriceEntry>?,
        meta: FuelCountryMeta = freshMeta,
        inView: Boolean? = true,
        latOffset: Double = 0.0,
    ): SearchResult {
        val osm = OsmId(OsmType.Node, id)
        val station =
            FuelStation(
                id = "st-$id",
                country = meta.country,
                lat = 48.8566 + latOffset,
                lon = 2.3522,
                name = name,
                prices = prices.orEmpty(),
            )
        return SearchResult(
            place =
                PlaceRef(
                    uri = osm.url,
                    name = name,
                    point = GeoPoint(station.lat, station.lon),
                    osm = osm,
                    source = PlaceSource.Map,
                ),
            kind = PlaceKind.Fuel,
            inView = inView,
            fuelPrices = prices?.let { FuelStationPrices(station, meta) },
        )
    }

    @Test
    fun fuelPinEntryUsesPreferredGradeAndHidesOldPrices() {
        val mixedStation =
            stationResult(
                1,
                "Total",
                listOf(
                    FuelPriceEntry(FuelGrade.Petrol95, 1.849, updatedAtEpochSec = nowEpochSec - 1_800L),
                    FuelPriceEntry(FuelGrade.Diesel, 1.679, updatedAtEpochSec = nowEpochSec - 1_800L),
                ),
            )
        assertEquals(1.679, fuelPinEntry(mixedStation.fuelPrices, FuelGrade.Diesel, nowEpochSec)?.price)
        assertEquals(1.849, fuelPinEntry(mixedStation.fuelPrices, FuelGrade.Petrol95, nowEpochSec)?.price)
        // Missing preferred grade hides the pin price rather than mixing another grade into a Diesel map.
        assertNull(fuelPinEntry(mixedStation.fuelPrices, FuelGrade.Lpg, nowEpochSec))
        // Without a preferred grade, price pills stay hidden rather than falling back to Diesel.
        assertNull(fuelPinEntry(mixedStation.fuelPrices, null, nowEpochSec))
        // Country-wide legal maximums never draw as pump-price pills or compete for Cheapest on pins.
        val countryMax = mixedStation.fuelPrices!!.copy(isCountryMax = true)
        assertNull(fuelPinEntry(countryMax, FuelGrade.Diesel, nowEpochSec))
        assertTrue(searchFuelPins(listOf(mixedStation.copy(fuelPrices = countryMax)), FuelGrade.Diesel, nowEpochSec).isEmpty())
        assertEquals(emptyList(), searchFuelPins(listOf(mixedStation), null, nowEpochSec))

        // Price older than priceRhythmHours is omitted on the pin.
        val oldEntryStation =
            stationResult(
                2,
                "Esso",
                listOf(FuelPriceEntry(FuelGrade.Diesel, 1.599, updatedAtEpochSec = nowEpochSec - 200 * 3_600L)),
            )
        assertNull(fuelPinEntry(oldEntryStation.fuelPrices, FuelGrade.Diesel, nowEpochSec))

        // Feed older than rhythmHours is omitted on the pin even without individual price timestamps.
        val oldFeedStation =
            stationResult(
                3,
                "Shell",
                listOf(FuelPriceEntry(FuelGrade.Diesel, 1.589)),
                meta = staleFeedMeta,
            )
        assertNull(fuelPinEntry(oldFeedStation.fuelPrices, FuelGrade.Diesel, nowEpochSec))
    }

    @Test
    fun cheapestFuelPinPrefersInViewStationsAndExcludesStaleOrElsewhereCheaper() {
        val cheapInView =
            stationResult(
                1,
                "Cheap A",
                listOf(FuelPriceEntry(FuelGrade.Diesel, 1.649, updatedAtEpochSec = nowEpochSec - 600L)),
                inView = true,
            )
        val cheapTieInView =
            stationResult(
                2,
                "Cheap B",
                listOf(FuelPriceEntry(FuelGrade.Diesel, 1.649, updatedAtEpochSec = nowEpochSec - 600L)),
                inView = true,
                latOffset = 0.002,
            )
        val dearerInView =
            stationResult(
                3,
                "Dearer",
                listOf(FuelPriceEntry(FuelGrade.Diesel, 1.799, updatedAtEpochSec = nowEpochSec - 600L)),
                inView = true,
                latOffset = 0.004,
            )
        val cheaperElsewhere =
            stationResult(
                4,
                "Far Cheaper",
                listOf(FuelPriceEntry(FuelGrade.Diesel, 1.499, updatedAtEpochSec = nowEpochSec - 600L)),
                inView = false,
                latOffset = 0.5,
            )
        val staleEvenCheaper =
            stationResult(
                5,
                "Stale",
                listOf(FuelPriceEntry(FuelGrade.Diesel, 1.399, updatedAtEpochSec = nowEpochSec - 300 * 3_600L)),
                inView = true,
                latOffset = 0.006,
            )
        val unpriced = stationResult(6, "Plain", prices = null, inView = true, latOffset = 0.008)

        val pins =
            searchFuelPins(
                results = listOf(cheapInView, cheapTieInView, dearerInView, cheaperElsewhere, staleEvenCheaper, unpriced),
                preferredGrade = FuelGrade.Diesel,
                nowEpochSec = nowEpochSec,
            )
        assertEquals(4, pins.size)
        val byUri = pins.associateBy { it.result.place.uri }
        assertTrue(byUri.getValue(cheapInView.place.uri).isCheapest)
        assertTrue(byUri.getValue(cheapTieInView.place.uri).isCheapest)
        assertEquals("€1.649", byUri.getValue(cheapInView.place.uri).label)
        assertEquals(false, byUri.getValue(dearerInView.place.uri).isCheapest)
        assertEquals(false, byUri.getValue(cheaperElsewhere.place.uri).isCheapest)
        assertNull(byUri[staleEvenCheaper.place.uri])
        assertNull(byUri[unpriced.place.uri])

        // If all in-view stations are unpriced, an Elsewhere priced station does not get cheapest highlight.
        val borderPins =
            searchFuelPins(
                results = listOf(unpriced, cheaperElsewhere),
                preferredGrade = FuelGrade.Diesel,
                nowEpochSec = nowEpochSec,
            )
        assertEquals(1, borderPins.size)
        assertEquals(false, borderPins.single().isCheapest)
    }

    @Test
    fun searchPinFeaturesMarksFreshPricedOnlyAndCapsFontScale() {
        val priced =
            stationResult(
                1,
                "Priced",
                listOf(FuelPriceEntry(FuelGrade.Diesel, 1.719, updatedAtEpochSec = nowEpochSec - 600L)),
            )
        val unpriced = stationResult(2, "Plain", prices = null)
        val collection =
            searchPinFeatures(
                results = listOf(priced, unpriced),
                selected = null,
                pricedUris = setOf(priced.place.uri),
            )
        assertEquals(2, collection.features.size)
        assertEquals(
            "true",
            collection.features[0]
                .properties["p"]
                ?.toString(),
        )
        assertEquals(
            "false",
            collection.features[1]
                .properties["p"]
                ?.toString(),
        )

        assertEquals(1.0f, cappedSearchPinFontScale(1.0f))
        assertEquals(1.0f, cappedSearchPinFontScale(0.8f))
        assertEquals(1.3f, cappedSearchPinFontScale(1.3f))
        assertEquals(1.3f, cappedSearchPinFontScale(2.0f))
        assertEquals(1.0f, cappedSearchPinFontScale(Float.NaN))
    }

    @Test
    fun searchPinPillSizeCapsWidthAndHeightForOversizedText() {
        val capped =
            searchPinPillSize(
                textWidthDp = 2_000.toDpForTest(),
                textHeightDp = 400.toDpForTest(),
                scale = 1.0f,
                selected = false,
            )
        assertTrue(capped.width.value <= 160f, "Expected width <= 160 dp, got ${capped.width}")
        assertTrue(capped.height.value <= 50f, "Expected height <= 50 dp, got ${capped.height}")

        val cappedSelected =
            searchPinPillSize(
                textWidthDp = 2_000.toDpForTest(),
                textHeightDp = 400.toDpForTest(),
                scale = 1.3f,
                selected = true,
            )
        assertTrue(cappedSelected.width.value <= 220f, "Expected selected width <= 220 dp, got ${cappedSelected.width}")
        assertTrue(cappedSelected.height.value <= 70f, "Expected selected height <= 70 dp, got ${cappedSelected.height}")
    }

    @Test
    fun danishKronerPinsFormatAndCompareFairlyAgainstEuroOnBorder() {
        val dkMeta =
            FuelCountryMeta(
                country = "dk",
                sourceName = "OK, Shell & Q8/F24",
                sourceUrl = "https://www.retsinformation.dk/eli/lta/2025/1351",
                currency = "DKK",
                rhythmHours = 24,
                priceRhythmHours = 168,
                fetchedAt = nowEpochSec - 3_600L,
                sourceUpdatedAt = nowEpochSec - 7_200L,
                stationCount = 1,
                file = "dk.json.gz",
            )
        val dkStation =
            stationResult(
                10,
                "OK Padborg",
                listOf(FuelPriceEntry(FuelGrade.Petrol95, 13.49, updatedAtEpochSec = nowEpochSec - 600L, currency = "DKK")),
                meta = dkMeta,
            )
        val deStation =
            stationResult(
                11,
                "Euro Flensburg",
                listOf(FuelPriceEntry(FuelGrade.Petrol95, 1.95, updatedAtEpochSec = nowEpochSec - 600L, currency = "EUR")),
                meta = freshMeta,
                latOffset = 0.002,
            )
        val pins = searchFuelPins(listOf(dkStation, deStation), FuelGrade.Petrol95, nowEpochSec).associateBy { it.result.place.uri }
        assertEquals("13.49 kr", pins.getValue(dkStation.place.uri).label)
        assertEquals("€1.950", pins.getValue(deStation.place.uri).label)
        // 13.49 DKK / 7.46 ≈ €1.808 < €1.950, so DK wins cheapest rather than raw numeric comparison.
        assertTrue(pins.getValue(dkStation.place.uri).isCheapest)
        assertEquals(false, pins.getValue(deStation.place.uri).isCheapest)
    }

    @Test
    fun resolveFuelPricePinsHandlesGenericItemsMissingGradesAndStaleEntries() {
        val nowEpochSec = 1_797_000_000L
        val staleEpochSec = nowEpochSec + 40L * 3600L
        val dkMeta =
            FuelCountryMeta(
                country = "dk",
                sourceName = "OK, Shell & Q8/F24",
                sourceUrl = "https://mobility-prices.ok.dk/",
                currency = "DKK",
                rhythmHours = 24,
                priceRhythmHours = 168,
                fetchedAt = nowEpochSec - 3_600L,
                file = "dk.json.gz",
            )
        val cheap =
            FuelStationPrices(
                FuelStation("dk1", "dk", 55.68, 12.57, prices = listOf(FuelPriceEntry(FuelGrade.Petrol95, 13.49, currency = "DKK"))),
                dkMeta,
            )
        val pricey =
            FuelStationPrices(
                FuelStation("dk2", "dk", 55.69, 12.58, prices = listOf(FuelPriceEntry(FuelGrade.Petrol95, 14.19, currency = "DKK"))),
                dkMeta,
            )
        val dieselOnly =
            FuelStationPrices(
                FuelStation("dk3", "dk", 55.70, 12.59, prices = listOf(FuelPriceEntry(FuelGrade.Diesel, 12.99, currency = "DKK"))),
                dkMeta,
            )
        val items = listOf("cheap" to cheap, "pricey" to pricey, "dieselOnly" to dieselOnly)
        val fresh =
            resolveFuelPricePins(
                items = items,
                preferredGrade = FuelGrade.Petrol95,
                nowEpochSec = nowEpochSec,
                pricesOf = { it.second },
            ).associateBy { it.item.first }
        assertEquals(setOf("cheap", "pricey"), fresh.keys)
        assertTrue(fresh.getValue("cheap").isCheapest)
        assertEquals("13.49 kr", fresh.getValue("cheap").label)
        assertEquals(false, fresh.getValue("pricey").isCheapest)

        val stale =
            resolveFuelPricePins(
                items = items,
                preferredGrade = FuelGrade.Petrol95,
                nowEpochSec = staleEpochSec,
                pricesOf = { it.second },
            )
        assertTrue(stale.isEmpty())
    }

    @Test
    fun searchOvernightPinsFormatPricesAndAssignKindColors() {
        val bern = GeoPoint(46.948, 7.447)
        val freeFacts = mapOf("tourism" to "caravan_site", "fee" to "no")
        val freeSite =
            SearchResult(
                place =
                    PlaceRef(
                        uri = OsmId(OsmType.Node, 901).url,
                        name = "Free Site",
                        point = bern,
                        osm = OsmId(OsmType.Node, 901),
                        source = PlaceSource.Map,
                        facts = freeFacts,
                    ),
                osmDetails = OsmDetails.from(freeFacts),
                kind = PlaceKind.CaravanSite,
            )
        val chargedFacts = mapOf("tourism" to "camp_site", "fee" to "yes", "charge" to "15 EUR")
        val chargedCamp =
            SearchResult(
                place =
                    PlaceRef(
                        uri = OsmId(OsmType.Node, 902).url,
                        name = "River Camp",
                        point = GeoPoint(46.949, 7.449),
                        osm = OsmId(OsmType.Node, 902),
                        source = PlaceSource.Map,
                        facts = chargedFacts,
                    ),
                osmDetails = OsmDetails.from(chargedFacts),
                kind = PlaceKind.CampSite,
            )
        val parkingFacts = mapOf("amenity" to "parking", "motorhome" to "designated")
        val plainParking =
            SearchResult(
                place =
                    PlaceRef(
                        uri = OsmId(OsmType.Node, 903).url,
                        name = "Station Parking",
                        point = GeoPoint(46.950, 7.450),
                        osm = OsmId(OsmType.Node, 903),
                        source = PlaceSource.Map,
                        facts = parkingFacts,
                    ),
                osmDetails = OsmDetails.from(parkingFacts),
                kind = PlaceKind.Parking,
            )
        val noPoint =
            SearchResult(
                place =
                    PlaceRef(
                        uri = OsmId(OsmType.Node, 904).url,
                        name = "Nowhere",
                        point = null,
                        osm = null,
                        source = PlaceSource.Map,
                    ),
                kind = PlaceKind.CaravanSite,
            )

        val pins = searchOvernightPins(listOf(freeSite, chargedCamp, plainParking, noPoint)).associateBy { it.result.place.uri }
        assertEquals(2, pins.size)
        assertNull(pins[plainParking.place.uri])
        assertNull(pins[noPoint.place.uri])

        assertEquals("Free", pins.getValue(freeSite.place.uri).priceLabel)
        assertEquals(MapColors.MotorhomeCamp, pins.getValue(freeSite.place.uri).accentColor)

        assertEquals("15 EUR", pins.getValue(chargedCamp.place.uri).priceLabel)
        assertEquals(MapColors.MotorhomeCamp, pins.getValue(chargedCamp.place.uri).accentColor)

        assertEquals(MapColors.MotorhomeSite, overnightPinColor(PlaceKind.CaravanSite))
        assertEquals(MapColors.MotorhomeCamp, overnightPinColor(PlaceKind.CampSite))
        assertEquals(MapColors.MotorhomeService, overnightPinColor(PlaceKind.Parking))
    }

    private fun Int.toDpForTest() =
        toFloat().let {
            androidx.compose.ui.unit
                .Dp(it)
        }
}
