package to.pubky.maps.routing

import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import to.pubky.maps.config.CritAirSticker
import to.pubky.maps.config.EmissionClass
import to.pubky.maps.config.GermanPlate
import to.pubky.maps.config.GermanSticker
import to.pubky.maps.config.RegisteredCityZone
import to.pubky.maps.config.SpanishDgtLabel
import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.config.readBundledAssetText
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.BoundaryPolygon
import to.pubky.maps.place.BoundaryRing
import to.pubky.maps.place.OpeningSchedule
import to.pubky.maps.search.registerTestSearchAssets
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class RouteEmissionZonesTest {
    private lateinit var bundledZones: List<EmissionZone>

    // Representative Weekday 10:00 (inside active weekday hours) & Saturday 14:00 (outside weekday hours)
    private val weekdayMorning = LocalDateTime(2026, 12, 28, 10, 0)
    private val saturdayAfternoon = LocalDateTime(2026, 12, 26, 14, 0)

    private val euro4Diesel =
        VehicleProfile(
            kind = VehicleKind.Car,
            fuelOrPlug = "fuel:diesel",
            emissionClass = EmissionClass.Euro4,
        )

    private val euro4DieselWithGreenSticker =
        euro4Diesel.copy(germanSticker = GermanSticker.Green)

    private val electricCar =
        VehicleProfile(
            kind = VehicleKind.Car,
            fuelOrPlug = "socket:type2_combo",
        )

    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
        val text = requireNotNull(readBundledAssetText("routing/lez.tsv.gz"))
        bundledZones = EmissionZoneStore.parse(text)
    }

    private fun routeOf(vararg points: GeoPoint): Route = Route(points.toList(), seconds = 600.0, meters = 5_000.0)

    @Test
    fun euro4DieselIsBlockedInMunichEvenWithGreenSticker() {
        val toMunichCenter = routeOf(GeoPoint(48.05, 11.40), GeoPoint(48.137, 11.575))
        val warnings = evaluateRouteEmissionZones(toMunichCenter, euro4DieselWithGreenSticker, bundledZones) { weekdayMorning }
        val blocked = warnings.filter { it.severity == EmissionZoneSeverity.Blocked }
        assertTrue(blocked.any { it.line == "Munich: diesel below Euro 5 not allowed" }, "got=$warnings")
        val munichDetail = blocked.first { "Munich" in it.line }.details.single()
        assertEquals(ZoneCrossing.EndsInZone, munichDetail.crossing)
        assertTrue("Umweltbundesamt" in munichDetail.zone.source)
        assertTrue(munichDetail.zone.url.startsWith("http"))
    }

    @Test
    fun euro4DieselIsBlockedInStuttgartAmsterdamAndLyonAndParisAntwerpBrusselsAreCheck() {
        val blockedCases =
            listOf(
                "Stuttgart" to routeOf(GeoPoint(48.68, 9.05), GeoPoint(48.778, 9.180)),
                "Amsterdam" to routeOf(GeoPoint(52.32, 4.78), GeoPoint(52.370, 4.895)),
                "Lyon" to routeOf(GeoPoint(45.70, 4.78), GeoPoint(45.764, 4.835)),
            )
        for ((city, route) in blockedCases) {
            val warnings = evaluateRouteEmissionZones(route, euro4Diesel, bundledZones) { weekdayMorning }
            assertTrue(
                warnings.any { it.severity == EmissionZoneSeverity.Blocked && city in it.line },
                "Expected Blocked warning for $city, got $warnings",
            )
        }

        // Grand Paris and Antwerp lack stated hours in OSM -> Check ("check hours"), never Blocked.
        val noHoursCases =
            listOf(
                "Antwerp" to routeOf(GeoPoint(51.16, 4.32), GeoPoint(51.219, 4.405)),
                "Grand Paris" to routeOf(GeoPoint(48.75, 2.20), GeoPoint(48.856, 2.352)),
            )
        for ((city, route) in noHoursCases) {
            val warnings = evaluateRouteEmissionZones(route, euro4Diesel, bundledZones) { weekdayMorning }
            assertTrue(warnings.none { it.severity == EmissionZoneSeverity.Blocked }, "got=$warnings")
            assertTrue(
                warnings.any {
                    it.severity == EmissionZoneSeverity.Check &&
                        city in it.line &&
                        "check hours" in it.line.lowercase()
                },
                "Expected Check 'check hours' for $city, got $warnings",
            )
        }

        // Brussels uses permit @ (...): never red Blocked, always Check ("pass needed, check").
        val toBrussels = routeOf(GeoPoint(50.78, 4.25), GeoPoint(50.847, 4.355))
        val brusselsWarnings = evaluateRouteEmissionZones(toBrussels, euro4Diesel, bundledZones) { weekdayMorning }
        assertTrue(brusselsWarnings.none { it.severity == EmissionZoneSeverity.Blocked }, "got=$brusselsWarnings")
        assertTrue(
            brusselsWarnings.any {
                it.severity == EmissionZoneSeverity.Check &&
                    "Brussels" in it.line &&
                    "pass needed, check" in it.line.lowercase()
            },
            "got=$brusselsWarnings",
        )
    }

    @Test
    fun berlinRequiresOnlyGreenStickerForEuro4Diesel() {
        val toBerlin = routeOf(GeoPoint(52.45, 13.18), GeoPoint(52.517, 13.388))
        val withoutSticker = evaluateRouteEmissionZones(toBerlin, euro4Diesel, bundledZones) { weekdayMorning }
        assertEquals(listOf("Berlin: green sticker needed"), withoutSticker.map { it.line })
        assertEquals(listOf(EmissionZoneSeverity.Note), withoutSticker.map { it.severity })

        val withSticker = evaluateRouteEmissionZones(toBerlin, euro4DieselWithGreenSticker, bundledZones) { weekdayMorning }
        assertTrue(withSticker.isEmpty(), "Expected no warning with German green sticker in Berlin, got $withSticker")
    }

    @Test
    fun electricCarPassesBeneluxAndMilanAndNeedsOnlyStickersInGermanyOrParis() {
        val beneluxAndMilan =
            listOf(
                routeOf(GeoPoint(52.32, 4.78), GeoPoint(52.370, 4.895)), // Amsterdam
                routeOf(GeoPoint(50.78, 4.25), GeoPoint(50.847, 4.355)), // Brussels
                routeOf(GeoPoint(51.16, 4.32), GeoPoint(51.219, 4.405)), // Antwerp
                routeOf(GeoPoint(45.40, 9.05), GeoPoint(45.464, 9.190)), // Milan Area B & C
            )
        for (r in beneluxAndMilan) {
            val w = evaluateRouteEmissionZones(r, electricCar, bundledZones) { weekdayMorning }
            assertTrue(w.isEmpty(), "Expected electric car exempt on $r, got $w")
        }

        val toBerlin = routeOf(GeoPoint(52.45, 13.18), GeoPoint(52.517, 13.388))
        val evBerlinNoSticker = evaluateRouteEmissionZones(toBerlin, electricCar, bundledZones) { weekdayMorning }
        assertEquals(listOf(EmissionZoneSeverity.Note), evBerlinNoSticker.map { it.severity })
        val evBerlinWithSticker =
            evaluateRouteEmissionZones(
                toBerlin,
                electricCar.copy(germanSticker = GermanSticker.Green),
                bundledZones,
            ) { weekdayMorning }
        assertTrue(evBerlinWithSticker.isEmpty())

        val toParis = routeOf(GeoPoint(48.75, 2.20), GeoPoint(48.856, 2.352))
        val evParisWithCritAir0 =
            evaluateRouteEmissionZones(
                toParis,
                electricCar.copy(critAirSticker = CritAirSticker.CritAir0),
                bundledZones,
            ) { weekdayMorning }
        assertTrue(evParisWithCritAir0.isEmpty())
    }

    @Test
    fun noEmissionClassShowsOneNeutralLineAndUnknownRuleZoneNeverSaysAllowed() {
        // Multi-zone German route (Munich -> Berlin) with no emission class set collapses into one neutral Check line.
        val munichToBerlin =
            routeOf(
                GeoPoint(48.05, 11.40),
                GeoPoint(48.137, 11.575),
                GeoPoint(52.517, 13.388),
            )
        val noClass = VehicleProfile(kind = VehicleKind.Car, fuelOrPlug = "fuel:diesel", emissionClass = null)
        val warnings = evaluateRouteEmissionZones(munichToBerlin, noClass, bundledZones) { weekdayMorning }
        assertEquals(1, warnings.size, "Expected one neutral line when emission class is unset, got $warnings")
        assertEquals(EmissionZoneSeverity.Check, warnings.single().severity)
        assertTrue(warnings.single().needsEmissionClassAction)
        assertTrue(warnings.single().details.size >= 2)

        // Unknown-rule zone (Rome Fascia Verde) stays Check and never reports fine/allowed even for Euro 6.
        val toRome = routeOf(GeoPoint(41.80, 12.40), GeoPoint(41.893, 12.482))
        val euro6 = VehicleProfile(fuelOrPlug = "fuel:octane_95", emissionClass = EmissionClass.Euro6)
        val romeWarnings = evaluateRouteEmissionZones(toRome, euro6, bundledZones) { weekdayMorning }
        assertTrue(romeWarnings.any { it.severity == EmissionZoneSeverity.Check && "Fascia Verde" in it.line }, "got=$romeWarnings")
    }

    @Test
    fun distinguishesCrossingAZoneFromEndingInsideIt() {
        val endsInMunich = routeOf(GeoPoint(48.05, 11.40), GeoPoint(48.137, 11.575))
        val crossesMunich = routeOf(GeoPoint(48.05, 11.40), GeoPoint(48.137, 11.575), GeoPoint(48.25, 11.70))

        val endWarning = evaluateRouteEmissionZones(endsInMunich, euro4Diesel, bundledZones) { weekdayMorning }.first()
        val crossWarning = evaluateRouteEmissionZones(crossesMunich, euro4Diesel, bundledZones) { weekdayMorning }.first()

        assertEquals(ZoneCrossing.EndsInZone, endWarning.details.single().crossing)
        assertEquals(ZoneCrossing.Crosses, crossWarning.details.single().crossing)
    }

    @Test
    fun outOfHoursZonesShowMutedNoteInsteadOfErrorAndHolidaysReturnCheck() {
        // Non-holiday timed zone (Mo-Fr 07:30-19:30): Blocked on Monday 10:00, Note on Saturday 14:00.
        val boxZones =
            EmissionZoneStore.parse(
                "Z\ttest:timed\tIT\tTimed Zone\tlez\t\t6\t\t\t\t\t\tMo-Fr 07:30-19:30\t\t\tTest\t2026-12-29\t\tDiesel Euro 6+\n" +
                    "P\t9.10,45.40,9.25,45.50\t9.10,45.40;9.25,45.40;9.25,45.50;9.10,45.50\n",
            )
        val intoTimed = routeOf(GeoPoint(45.35, 9.05), GeoPoint(45.45, 9.18))
        val timedWeekday = evaluateRouteEmissionZones(intoTimed, euro4Diesel, boxZones) { weekdayMorning }
        assertTrue(timedWeekday.any { it.severity == EmissionZoneSeverity.Blocked }, "got=$timedWeekday")
        val timedSat = evaluateRouteEmissionZones(intoTimed, euro4Diesel, boxZones) { saturdayAfternoon }
        assertTrue(timedSat.none { it.severity == EmissionZoneSeverity.Blocked }, "got=$timedSat")
        assertTrue(timedSat.any { it.severity == EmissionZoneSeverity.Note && "outside active hours" in it.line }, "got=$timedSat")

        // Milan Area B (Mo-Fr 07:30-19:30; PH off): weekday could be a public holiday -> Check (not Blocked);
        // Saturday is closed regardless of PH -> outside active hours Note.
        val intoAreaB = routeOf(GeoPoint(45.40, 9.05), GeoPoint(45.464, 9.190))
        val weekday = evaluateRouteEmissionZones(intoAreaB, euro4Diesel, bundledZones) { weekdayMorning }
        assertTrue(weekday.none { it.severity == EmissionZoneSeverity.Blocked }, "Expected no Blocked when PH off could apply: $weekday")
        assertTrue(weekday.any { it.severity == EmissionZoneSeverity.Check && "Area B" in it.line }, "got=$weekday")

        val saturday = evaluateRouteEmissionZones(intoAreaB, euro4Diesel, bundledZones) { saturdayAfternoon }
        assertTrue(saturday.none { it.severity == EmissionZoneSeverity.Blocked }, "Expected no Blocked warning out of hours: $saturday")
        assertTrue(saturday.any { it.severity == EmissionZoneSeverity.Note && "outside active hours" in it.line }, "got=$saturday")

        // School holidays (SH off) also return Check when active weekday could be a school holiday.
        val shZones =
            EmissionZoneStore.parse(
                "Z\ttest:sh\tDE\tSchool Zone\tlez\t\t6\t\t\t\t\t\tMo-Fr 07:30-19:30; SH off\t\t\t" +
                    "Test\t2026-12-29\t\tDiesel Euro 6+\n" +
                    "P\t9.10,45.40,9.25,45.50\t9.10,45.40;9.25,45.40;9.25,45.50;9.10,45.50\n",
            )
        val shWeekday = evaluateRouteEmissionZones(intoTimed, euro4Diesel, shZones) { weekdayMorning }
        assertTrue(shWeekday.none { it.severity == EmissionZoneSeverity.Blocked }, "got=$shWeekday")
        assertTrue(shWeekday.any { it.severity == EmissionZoneSeverity.Check }, "got=$shWeekday")

        // London Congestion Charge (Mo-Fr 07:00-18:00; Sa-Su,PH 12:00-18:00): PH matters at 09:00 -> Check, both active at 14:00 -> Note.
        val toLondon = routeOf(GeoPoint(51.48, -0.18), GeoPoint(51.514, -0.095))
        val londonMorning = evaluateRouteEmissionZones(toLondon, euro4Diesel, bundledZones) { LocalDateTime(2026, 12, 28, 9, 0) }
        assertTrue(
            londonMorning.any { it.severity == EmissionZoneSeverity.Check && "London Congestion" in it.line },
            "got=$londonMorning",
        )
        val londonAfternoon = evaluateRouteEmissionZones(toLondon, euro4Diesel, bundledZones) { LocalDateTime(2026, 12, 28, 14, 0) }
        assertTrue(
            londonAfternoon.any {
                it.severity == EmissionZoneSeverity.Note &&
                    "London Congestion" in it.line &&
                    "charge applies" in it.line
            },
            "got=$londonAfternoon",
        )
    }

    @Test
    fun hoursAndValidityBoundaryCrossedDuringDriveReturnsCheck() {
        val timedZones =
            EmissionZoneStore.parse(
                "Z\ttest:timed\tDE\tCity Zone\tlez\t\t6\t\t\t\t\t\tMo-Fr 07:30-19:30\t2026-01-01\t2026-12-31\t" +
                    "Test\t2026-12-29\t\tDiesel Euro 6+\n" +
                    "P\t9.10,45.40,9.25,45.50\t9.10,45.40;9.25,45.40;9.25,45.50;9.10,45.50\n",
            )
        val drive45Min = Route(listOf(GeoPoint(45.35, 9.05), GeoPoint(45.45, 9.18)), seconds = 2700.0, meters = 30_000.0)

        // Start 19:00 -> arrive 19:45 (past 19:30 closing): must NOT say Blocked.
        val evening = evaluateRouteEmissionZones(drive45Min, euro4Diesel, timedZones) { LocalDateTime(2026, 12, 28, 19, 0) }
        assertTrue(evening.none { it.severity == EmissionZoneSeverity.Blocked }, "got=$evening")
        assertTrue(evening.any { it.severity == EmissionZoneSeverity.Check }, "got=$evening")

        // Start 07:15 -> arrive 08:00 (after 07:30 opening): must NOT say outside active hours.
        val earlyMorning = evaluateRouteEmissionZones(drive45Min, euro4Diesel, timedZones) { LocalDateTime(2026, 12, 28, 7, 15) }
        assertTrue(earlyMorning.none { "outside active hours" in it.line }, "got=$earlyMorning")
        assertTrue(earlyMorning.any { it.severity == EmissionZoneSeverity.Check }, "got=$earlyMorning")

        // Step timing: exits zone at 22 min (19:22) during a 3 h drive (19:00 -> 22:00) -> still Blocked inside active hours.
        val exitEarlyRoute =
            Route(
                points =
                    listOf(
                        GeoPoint(45.35, 9.05),
                        GeoPoint(45.45, 9.18),
                        GeoPoint(45.55, 9.30),
                        GeoPoint(46.50, 10.50),
                    ),
                seconds = 10_800.0,
                meters = 150_000.0,
                steps =
                    listOf(
                        RouteStep("Start", Turn.Depart, 20_000.0, GeoPoint(45.35, 9.05), shapeIndex = 0, seconds = 1_200.0),
                        RouteStep("Exit", Turn.Straight, 10_000.0, GeoPoint(45.45, 9.18), shapeIndex = 1, seconds = 120.0),
                        RouteStep("Highway", Turn.Straight, 120_000.0, GeoPoint(45.55, 9.30), shapeIndex = 2, seconds = 9_480.0),
                        RouteStep("Arrive", Turn.Arrive, 0.0, GeoPoint(46.50, 10.50), shapeIndex = 3, seconds = 0.0),
                    ),
            )
        val crossAndExitEarly =
            evaluateRouteEmissionZones(exitEarlyRoute, euro4Diesel, timedZones) { LocalDateTime(2026, 12, 28, 19, 0) }
        assertTrue(crossAndExitEarly.any { it.severity == EmissionZoneSeverity.Blocked }, "got=$crossAndExitEarly")

        // Crossing midnight onto validTo/validFrom boundary (2026-12-31 23:30 -> 2027-01-01 00:30) returns Check.
        val phaseZones =
            EmissionZoneStore.parse(
                "Z\ttest:p2\tFR\tPhase Zone\tlez\t\t\t\t\tcrit_air:3\t\t\t24/7\t2027-01-01\t\tTest\t2026-12-29\t\tCrit'Air 3+\n" +
                    "P\t9.10,45.40,9.25,45.50\t9.10,45.40;9.25,45.40;9.25,45.50;9.10,45.50\n",
            )
        val midnightDrive = Route(listOf(GeoPoint(45.35, 9.05), GeoPoint(45.45, 9.18)), seconds = 3600.0, meters = 40_000.0)
        val midnightWarn = evaluateRouteEmissionZones(midnightDrive, euro4Diesel, phaseZones) { LocalDateTime(2026, 12, 31, 23, 30) }
        assertTrue(midnightWarn.none { it.severity == EmissionZoneSeverity.Blocked }, "got=$midnightWarn")
        assertTrue(midnightWarn.any { it.severity == EmissionZoneSeverity.Check }, "got=$midnightWarn")
    }

    @Test
    fun frenchCritAirSelectsByKindAndWeightAndChecksUnknownWeight() {
        val frZones =
            EmissionZoneStore.parse(
                "Z\tfr:multi\tFR\tZFE Multi\tlez\t\t\t\t\tcrit_air:vp=4,vul=3,pl=2\t\t\t24/7\t2025-01-01\t\t" +
                    "Test\t2026-12-29\t\tCars 4, Vans 3, >3.5t 2\n" +
                    "P\t7.65,48.50,7.85,48.65\t7.65,48.50;7.85,48.50;7.85,48.65;7.65,48.65\n",
            )
        val intoZone = routeOf(GeoPoint(48.45, 7.60), GeoPoint(48.58, 7.75))
        val crit3DieselEuro4 =
            VehicleProfile(
                kind = VehicleKind.Car,
                fuelOrPlug = "fuel:diesel",
                emissionClass = EmissionClass.Euro4,
                critAirSticker = CritAirSticker.CritAir3,
            )

        // Car <= 3.5 t -> VP=4 -> Crit'Air 3 allowed
        assertTrue(evaluateRouteEmissionZones(intoZone, crit3DieselEuro4, frZones) { weekdayMorning }.isEmpty())
        // Light van <= 3.5 t -> VUL=3 -> Crit'Air 3 allowed
        assertTrue(
            evaluateRouteEmissionZones(
                intoZone,
                crit3DieselEuro4.copy(kind = VehicleKind.Van, weightTonnes = 2.8),
                frZones,
            ) { weekdayMorning }.isEmpty(),
        )
        // Heavy van > 3.5 t -> PL=2 -> Crit'Air 3 Blocked
        val heavyVan =
            evaluateRouteEmissionZones(
                intoZone,
                crit3DieselEuro4.copy(kind = VehicleKind.Van, weightTonnes = 4.2),
                frZones,
            ) { weekdayMorning }
        assertTrue(heavyVan.any { it.severity == EmissionZoneSeverity.Blocked }, "got=$heavyVan")
        // Heavy motorhome > 3.5 t -> PL=2 -> Crit'Air 3 Blocked
        val heavyMh =
            evaluateRouteEmissionZones(
                intoZone,
                crit3DieselEuro4.copy(kind = VehicleKind.Motorhome, weightTonnes = 4.2),
                frZones,
            ) { weekdayMorning }
        assertTrue(heavyMh.any { it.severity == EmissionZoneSeverity.Blocked }, "got=$heavyMh")
        // Van or Motorhome with unknown weight -> Check
        val unknownVan =
            evaluateRouteEmissionZones(
                intoZone,
                crit3DieselEuro4.copy(kind = VehicleKind.Van, weightTonnes = null),
                frZones,
            ) { weekdayMorning }
        assertTrue(
            unknownVan.any {
                it.severity == EmissionZoneSeverity.Check
            } && unknownVan.none { it.severity == EmissionZoneSeverity.Blocked },
            "got=$unknownVan",
        )
        val unknownMh =
            evaluateRouteEmissionZones(
                intoZone,
                crit3DieselEuro4.copy(kind = VehicleKind.Motorhome, weightTonnes = null),
                frZones,
            ) { weekdayMorning }
        assertTrue(
            unknownMh.any {
                it.severity == EmissionZoneSeverity.Check
            } && unknownMh.none { it.severity == EmissionZoneSeverity.Blocked },
            "got=$unknownMh",
        )
        // Unstickered EV Motorhome with unknown weight still needs Check (physical sticker may be needed)
        val unstickeredEvMh =
            evaluateRouteEmissionZones(
                intoZone,
                electricCar.copy(kind = VehicleKind.Motorhome, weightTonnes = null),
                frZones,
            ) { weekdayMorning }
        assertTrue(unstickeredEvMh.any { it.severity == EmissionZoneSeverity.Check }, "got=$unstickeredEvMh")
    }

    @Test
    fun bundledFrenchFuturePhaseActivatesIn2027AndDutchZeExemptionExpires() {
        // Strasbourg (246700488): Crit'Air 3 allowed in 2026 (-002, V4=3+ allowed), Blocked in 2027 (-003, V3=2+ allowed)
        val intoStrasbourg = routeOf(GeoPoint(48.50, 7.60), GeoPoint(48.584, 7.752))
        val crit3Petrol =
            VehicleProfile(
                kind = VehicleKind.Car,
                fuelOrPlug = "fuel:octane_95",
                emissionClass = EmissionClass.Euro3,
                critAirSticker = CritAirSticker.CritAir3,
            )
        assertTrue(
            evaluateRouteEmissionZones(intoStrasbourg, crit3Petrol, bundledZones) { LocalDateTime(2026, 12, 29, 10, 0) }.isEmpty(),
        )
        val stras2027 = evaluateRouteEmissionZones(intoStrasbourg, crit3Petrol, bundledZones) { LocalDateTime(2027, 1, 5, 10, 0) }
        assertTrue(stras2027.any { it.severity == EmissionZoneSeverity.Blocked && "Strasbourg" in it.line }, "got=$stras2027")

        // ZE Amsterdam: Euro 5 van exempt in 2026, Blocked in 2027; Euro 6 van exempt in 2027, Blocked in 2028
        val toZeAmsterdam = routeOf(GeoPoint(52.32, 4.78), GeoPoint(52.370, 4.895))
        val euro5Van = VehicleProfile(kind = VehicleKind.Van, fuelOrPlug = "fuel:diesel", emissionClass = EmissionClass.Euro5)
        val euro6Van = VehicleProfile(kind = VehicleKind.Van, fuelOrPlug = "fuel:diesel", emissionClass = EmissionClass.Euro6)
        assertTrue(
            evaluateRouteEmissionZones(toZeAmsterdam, euro5Van, bundledZones) { LocalDateTime(2026, 12, 29, 10, 0) }.isEmpty(),
        )
        val ams2027Euro5 = evaluateRouteEmissionZones(toZeAmsterdam, euro5Van, bundledZones) { LocalDateTime(2027, 1, 5, 10, 0) }
        assertTrue(ams2027Euro5.any { it.severity == EmissionZoneSeverity.Blocked && "ZE Amsterdam" in it.line }, "got=$ams2027Euro5")
        assertTrue(
            evaluateRouteEmissionZones(toZeAmsterdam, euro6Van, bundledZones) { LocalDateTime(2027, 1, 5, 10, 0) }.isEmpty(),
        )
        val ams2028Euro6 = evaluateRouteEmissionZones(toZeAmsterdam, euro6Van, bundledZones) { LocalDateTime(2028, 1, 5, 10, 0) }
        assertTrue(ams2028Euro6.any { it.severity == EmissionZoneSeverity.Blocked && "ZE Amsterdam" in it.line }, "got=$ams2028Euro6")

        // Crossing midnight on 2026-12-31 23:30 -> 2027-01-01 00:30 when Euro 5 exemption expires returns Check
        val midnightZeDrive = Route(toZeAmsterdam.points, seconds = 3600.0, meters = 10_000.0)
        val midnightZeWarn = evaluateRouteEmissionZones(midnightZeDrive, euro5Van, bundledZones) { LocalDateTime(2026, 12, 31, 23, 30) }
        assertTrue(midnightZeWarn.none { it.severity == EmissionZoneSeverity.Blocked }, "got=$midnightZeWarn")
        assertTrue(midnightZeWarn.any { it.severity == EmissionZoneSeverity.Check }, "got=$midnightZeWarn")
    }

    @Test
    fun boundaryTouchWithoutEnteringInteriorDoesNotTriggerZone() {
        val square =
            BoundaryPolygon(
                west = 0f,
                south = 0f,
                east = 1f,
                north = 1f,
                outer = BoundaryRing(floatArrayOf(0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f)),
                holes = emptyList(),
            )
        // Collinear along bottom edge and tangential graze at corner (0,0) must not count as crossing
        kotlin.test.assertFalse(square.crossesSegment(-1.0, 0.0, 2.0, 0.0))
        kotlin.test.assertFalse(square.crossesSegment(-1.0, 1.0, 1.0, -1.0))
        kotlin.test.assertFalse(square.crossesSegment(-1.0, 0.5, 0.0, 0.5))
        // Genuine interior crossing counts
        assertTrue(square.crossesSegment(-1.0, 0.5, 2.0, 0.5))
        assertTrue(square.crossesSegment(0.0, 0.0, 0.5, 0.5))
    }

    @Test
    fun repealedGermanZonesAreAbsentAndCitiesOutsideEuropeShowNothing() {
        val repealedGermanCities =
            listOf(
                routeOf(GeoPoint(48.98, 8.35), GeoPoint(49.009, 8.404)), // Karlsruhe
                routeOf(GeoPoint(52.34, 9.68), GeoPoint(52.375, 9.732)), // Hannover
                routeOf(GeoPoint(47.96, 7.80), GeoPoint(47.996, 7.849)), // Freiburg
                routeOf(GeoPoint(48.37, 9.95), GeoPoint(48.398, 10.002)), // Neu-Ulm
            )
        for (r in repealedGermanCities) {
            val w = evaluateRouteEmissionZones(r, euro4Diesel, bundledZones) { weekdayMorning }
            assertTrue(w.isEmpty(), "Repealed German zone should not appear: $w")
        }

        val outsideEurope =
            listOf(
                routeOf(GeoPoint(35.65, 139.70), GeoPoint(35.68, 139.76)), // Tokyo
                routeOf(GeoPoint(40.70, -74.02), GeoPoint(40.76, -73.98)), // New York
                routeOf(GeoPoint(-23.58, -46.66), GeoPoint(-23.54, -46.62)), // São Paulo
                routeOf(GeoPoint(-1.30, 36.80), GeoPoint(-1.28, 36.83)), // Nairobi
                routeOf(GeoPoint(25.18, 55.25), GeoPoint(25.25, 55.31)), // Dubai
                routeOf(GeoPoint(-33.89, 151.19), GeoPoint(-33.86, 151.21)), // Sydney
            )
        for (r in outsideEurope) {
            val w = evaluateRouteEmissionZones(r, euro4Diesel, bundledZones) { weekdayMorning }
            assertTrue(w.isEmpty(), "Expected no warnings outside Europe for $r, got $w")
        }
    }

    @Test
    fun directionsControllerReEvaluatesLezLocallyWhenEmissionClassChangesWithoutReRouting() =
        runTest {
            val munichRoute = routeOf(GeoPoint(48.05, 11.40), GeoPoint(48.137, 11.575))
            var routeCalls = 0
            val fakeRouting =
                object : Routing {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer {
                        routeCalls++
                        return RouteAnswer.Found(munichRoute, "https://v.test")
                    }
                }
            var activeVehicle = VehicleProfile.Default
            val controller =
                DirectionsController(
                    routing = fakeRouting,
                    scope = this,
                    vehicle = { activeVehicle },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as kotlinx.coroutines.CoroutineDispatcher,
                    emissionZonesProvider = { bundledZones },
                    nowAtPoint = { weekdayMorning },
                )
            controller.start("osm:node/1", munichRoute.points.last(), munichRoute.points.first())
            advanceUntilIdle()
            assertEquals(1, routeCalls)
            assertEquals(
                EmissionZoneSeverity.Check,
                controller.directions.value
                    ?.emissionZones
                    ?.single()
                    ?.severity,
            )

            // Updating emissionClass + fuel re-evaluates LEZ locally with zero extra Valhalla requests.
            activeVehicle = euro4Diesel
            controller.onVehicleChanged(activeVehicle)
            advanceUntilIdle()
            assertEquals(1, routeCalls)
            assertTrue(
                controller.directions.value
                    ?.emissionZones
                    ?.any { it.severity == EmissionZoneSeverity.Blocked && "Munich" in it.line } == true,
            )

            // Switching to Walk clears LEZ warnings.
            controller.selectMode(TravelMode.Walk)
            advanceUntilIdle()
            assertTrue(
                controller.directions.value
                    ?.emissionZones
                    .isNullOrEmpty(),
            )
        }

    @Test
    fun directionsControllerDoesNotReRouteWhenRoutingOptionsAreSetAndOnlyLezFieldsChange() =
        runTest {
            val munichRoute = routeOf(GeoPoint(48.05, 11.40), GeoPoint(48.137, 11.575))
            var routeCalls = 0
            val fakeRouting =
                object : Routing {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer {
                        routeCalls++
                        return RouteAnswer.Found(munichRoute, "https://v.test")
                    }
                }
            var activeVehicle =
                VehicleProfile(
                    kind = VehicleKind.Motorhome,
                    heightMeters = 3.2,
                    avoidTolls = true,
                    fuelOrPlug = "fuel:diesel",
                    emissionClass = EmissionClass.Euro4,
                )
            val controller =
                DirectionsController(
                    routing = fakeRouting,
                    scope = this,
                    vehicle = { activeVehicle },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as kotlinx.coroutines.CoroutineDispatcher,
                    emissionZonesProvider = { bundledZones },
                    nowAtPoint = { weekdayMorning },
                )
            controller.start("osm:node/1", munichRoute.points.last(), munichRoute.points.first())
            advanceUntilIdle()
            assertEquals(1, routeCalls)
            assertTrue(
                controller.directions.value
                    ?.emissionZones
                    ?.any { it.severity == EmissionZoneSeverity.Blocked } == true,
            )

            // Changing only emission class and stickers re-evaluates LEZ locally with zero extra Valhalla requests.
            activeVehicle = activeVehicle.copy(emissionClass = EmissionClass.Euro6, germanSticker = GermanSticker.Green)
            controller.onVehicleChanged(activeVehicle)
            advanceUntilIdle()
            assertEquals(1, routeCalls)
            assertTrue(
                controller.directions.value
                    ?.emissionZones
                    .isNullOrEmpty(),
            )
        }

    @Test
    fun frankfurtMatchesUbaStickerAndStickerOnlyZoneEvaluatesWithoutEmissionClass() {
        val toFrankfurt = routeOf(GeoPoint(50.06, 8.60), GeoPoint(50.1109, 8.6821))
        val noClassWithGreen = VehicleProfile(germanSticker = GermanSticker.Green)
        val cleared = evaluateRouteEmissionZones(toFrankfurt, noClassWithGreen, bundledZones) { weekdayMorning }
        assertTrue(cleared.isEmpty(), "Expected German green sticker to satisfy Berlin/Frankfurt without emission class, got $cleared")

        val noClassNoSticker = VehicleProfile(fuelOrPlug = "fuel:diesel", emissionClass = null)
        val needsCheck = evaluateRouteEmissionZones(toFrankfurt, noClassNoSticker, bundledZones) { weekdayMorning }
        assertEquals(1, needsCheck.size)
        assertEquals(EmissionZoneSeverity.Check, needsCheck.single().severity)

        // Stuttgart Euro 5 diesel without green sticker gets both inner-zone note and missing green sticker note.
        val toStuttgart = routeOf(GeoPoint(48.68, 9.05), GeoPoint(48.778, 9.180))
        val euro5NoSticker = VehicleProfile(fuelOrPlug = "fuel:diesel", emissionClass = EmissionClass.Euro5)
        val stuttgartWarnings = evaluateRouteEmissionZones(toStuttgart, euro5NoSticker, bundledZones) { weekdayMorning }
        assertTrue(stuttgartWarnings.any { "inner zone" in it.line }, "got=$stuttgartWarnings")
        assertTrue(stuttgartWarnings.any { "green sticker needed" in it.line }, "got=$stuttgartWarnings")

        // Dutch ZE van zone allows Euro 6 petrol van under transitional exemption.
        val toZeAmsterdam = routeOf(GeoPoint(52.32, 4.78), GeoPoint(52.370, 4.895))
        val petrolEuro6Van = VehicleProfile(kind = VehicleKind.Van, fuelOrPlug = "fuel:octane_95", emissionClass = EmissionClass.Euro6)
        val zeWarnings = evaluateRouteEmissionZones(toZeAmsterdam, petrolEuro6Van, bundledZones) { weekdayMorning }
        assertTrue(zeWarnings.none { it.severity == EmissionZoneSeverity.Blocked }, "got=$zeWarnings")
    }

    @Test
    fun dieselZoneTransitionalExemptionsExpireAndCheckAcrossMidnight() {
        val square =
            BoundaryPolygon(
                west = 4.0f,
                south = 52.0f,
                east = 5.0f,
                north = 53.0f,
                outer = BoundaryRing(floatArrayOf(4.0f, 52.0f, 5.0f, 52.0f, 5.0f, 53.0f, 4.0f, 53.0f)),
                holes = emptyList(),
            )
        val dieselZone =
            EmissionZone(
                id = "nl:test-diesel-exemption",
                country = "NL",
                name = "Milieuzone Test",
                isToll = false,
                unknownRule = false,
                vanOnly = false,
                zeroEmissionOnly = false,
                chargeNonCompliantOnly = false,
                permitNonCompliantOnly = false,
                dieselMinEuro = 4,
                petrolMinEuro = null,
                otherMinEuro = null,
                sticker = "",
                weightMinTonnes = null,
                charge = "",
                hours = "24/7",
                validFrom = "2025-01-01",
                validTo = "",
                source = "NDW",
                checkedDate = "2026-12-29",
                url = "https://example.org/lez",
                ruleNote = "Diesel Euro 4+ until 2026-12-31, Euro 5+ from 2027-01-01",
                polygons = listOf(square),
                exemptions =
                    listOf(
                        EuroExemption(minEuro = 4, validFrom = "2025-01-01", validTo = "2026-12-31"),
                        EuroExemption(minEuro = 5, validFrom = "2025-01-01", validTo = ""),
                    ),
            )
        val intoZone = routeOf(GeoPoint(51.9, 4.5), GeoPoint(52.5, 4.5))
        val euro3DieselCar = VehicleProfile(kind = VehicleKind.Car, fuelOrPlug = "fuel:diesel", emissionClass = EmissionClass.Euro3)
        val euro4DieselCar = VehicleProfile(kind = VehicleKind.Car, fuelOrPlug = "fuel:diesel", emissionClass = EmissionClass.Euro4)
        val euro5DieselCar = VehicleProfile(kind = VehicleKind.Car, fuelOrPlug = "fuel:diesel", emissionClass = EmissionClass.Euro5)

        // Exempt before expiry
        assertTrue(
            evaluateRouteEmissionZones(intoZone, euro4DieselCar, listOf(dieselZone)) { LocalDateTime(2026, 12, 29, 10, 0) }.isEmpty(),
        )

        // Crossing midnight onto expiry -> Check
        val midnightDrive = Route(intoZone.points, seconds = 3600.0, meters = 10_000.0)
        val midnightWarn =
            evaluateRouteEmissionZones(midnightDrive, euro4DieselCar, listOf(dieselZone)) { LocalDateTime(2026, 12, 31, 23, 30) }
        assertTrue(midnightWarn.any { it.severity == EmissionZoneSeverity.Check }, "got=$midnightWarn")
        assertTrue(midnightWarn.none { it.severity == EmissionZoneSeverity.Blocked }, "got=$midnightWarn")

        // Expired -> Blocked with active Euro 5 threshold for Euro 3 and Euro 4, still exempt for Euro 5
        val expiredEuro3Warn =
            evaluateRouteEmissionZones(intoZone, euro3DieselCar, listOf(dieselZone)) { LocalDateTime(2027, 1, 5, 10, 0) }
        assertTrue(
            expiredEuro3Warn.any { it.severity == EmissionZoneSeverity.Blocked && "Euro 5" in it.line },
            "got=$expiredEuro3Warn",
        )
        val expiredWarn =
            evaluateRouteEmissionZones(intoZone, euro4DieselCar, listOf(dieselZone)) { LocalDateTime(2027, 1, 5, 10, 0) }
        assertTrue(
            expiredWarn.any { it.severity == EmissionZoneSeverity.Blocked && "Euro 5" in it.line },
            "got=$expiredWarn",
        )
        assertTrue(
            evaluateRouteEmissionZones(intoZone, euro5DieselCar, listOf(dieselZone)) { LocalDateTime(2027, 1, 5, 10, 0) }.isEmpty(),
        )
    }

    @Test
    fun emptyHoursAlwaysReturnCheckNeverRedAndOsmChargesNeverShowAmounts() {
        val sundayNight = LocalDateTime(2026, 12, 27, 23, 0)
        // Grand Paris, Antwerp, Lille, Caen, Tours, Hornsgatan lack stated 24/7 hours -> Check, never Blocked.
        val osmNoHoursRoutes =
            listOf(
                "Grand Paris" to routeOf(GeoPoint(48.75, 2.20), GeoPoint(48.856, 2.352)),
                "Antwerp" to routeOf(GeoPoint(51.16, 4.32), GeoPoint(51.219, 4.405)),
                "Lille" to routeOf(GeoPoint(50.58, 2.98), GeoPoint(50.629, 3.057)),
                "Caen" to routeOf(GeoPoint(49.14, -0.42), GeoPoint(49.182, -0.370)),
                "Tours" to routeOf(GeoPoint(47.34, 0.64), GeoPoint(47.394, 0.684)),
                "Hornsgatan" to routeOf(GeoPoint(59.315, 18.040), GeoPoint(59.319, 18.065)),
            )
        val crit3Petrol =
            VehicleProfile(
                kind = VehicleKind.Car,
                fuelOrPlug = "fuel:octane_95",
                emissionClass = EmissionClass.Euro3,
                critAirSticker = CritAirSticker.CritAir3,
            )
        for ((city, route) in osmNoHoursRoutes) {
            for (vehicle in listOf(euro4Diesel, crit3Petrol)) {
                val warnings = evaluateRouteEmissionZones(route, vehicle, bundledZones) { sundayNight }
                assertTrue(
                    warnings.none { it.severity == EmissionZoneSeverity.Blocked },
                    "$city must never be red Blocked without stated hours for $vehicle: $warnings",
                )
            }
        }
        val parisWarnings = evaluateRouteEmissionZones(osmNoHoursRoutes.first().second, crit3Petrol, bundledZones) { sundayNight }
        assertTrue(
            parisWarnings.any { it.severity == EmissionZoneSeverity.Check && "check hours" in it.line.lowercase() },
            "Expected 'check hours' for Grand Paris, got=$parisWarnings",
        )

        // Synthetic OSM charge zones never display stale OSM amounts even if charge is non-empty on source=OpenStreetMap.
        val syntheticOsmZones =
            EmissionZoneStore.parse(
                "Z\tosm:test-toll\tGB\tLondon Congestion Charge\ttoll\t\t\t\t\t\t\t15.00 GBP/day\t" +
                    "Mo-Fr 07:00-18:00; Sa-Su,PH 12:00-18:00\t\t\tOpenStreetMap\t2026-12-29\t\tCharge 15.00 GBP/day\n" +
                    "P\t-2.0,52.4,-1.8,52.55\t-2.0,52.4;-1.8,52.4;-1.8,52.55;-2.0,52.55\n" +
                    "Z\tosm:test-caz\tGB\tBirmingham Clean Air Zone\tlez\tcharge_non_compliant\t6\t4\t\t\t\t£8 per day\t" +
                    "24/7\t\t\tOpenStreetMap\t2026-12-29\t\tdiesel Euro 6+; petrol Euro 4+; Fee £8 per day if non-compliant\n" +
                    "P\t-2.0,52.4,-1.8,52.55\t-2.0,52.4;-1.8,52.4;-1.8,52.55;-2.0,52.55\n",
            )
        val throughSquare = routeOf(GeoPoint(52.35, -1.9), GeoPoint(52.48, -1.9))
        val chargeWarnings =
            evaluateRouteEmissionZones(throughSquare, euro4Diesel, syntheticOsmZones) { LocalDateTime(2026, 12, 28, 14, 0) }
        assertTrue(chargeWarnings.none { "15.00" in it.line || "£8" in it.line }, "got=$chargeWarnings")
        assertTrue(chargeWarnings.all { "charge applies" in it.line.lowercase() }, "got=$chargeWarnings")
        assertTrue(chargeWarnings.none { it.severity == EmissionZoneSeverity.Blocked }, "got=$chargeWarnings")
    }

    @Test
    fun elevenCitiesForCritAir3PetrolAndEuro4DieselMatchVerifiedRules() {
        val crit3Petrol =
            VehicleProfile(
                kind = VehicleKind.Car,
                fuelOrPlug = "fuel:octane_95",
                emissionClass = EmissionClass.Euro3,
                critAirSticker = CritAirSticker.CritAir3,
            )
        val weekdayAfternoon = LocalDateTime(2026, 12, 28, 14, 0)
        val sundayNight = LocalDateTime(2026, 12, 27, 23, 0)
        val cityRoutes =
            listOf(
                "Paris" to routeOf(GeoPoint(48.75, 2.20), GeoPoint(48.856, 2.352)),
                "Lyon" to routeOf(GeoPoint(45.70, 4.78), GeoPoint(45.764, 4.835)),
                "Strasbourg" to routeOf(GeoPoint(48.50, 7.60), GeoPoint(48.584, 7.752)),
                "Munich" to routeOf(GeoPoint(48.05, 11.40), GeoPoint(48.137, 11.575)),
                "Stuttgart" to routeOf(GeoPoint(48.68, 9.05), GeoPoint(48.778, 9.180)),
                "Amsterdam" to routeOf(GeoPoint(52.32, 4.78), GeoPoint(52.370, 4.895)),
                "Brussels" to routeOf(GeoPoint(50.78, 4.25), GeoPoint(50.847, 4.355)),
                "Antwerp" to routeOf(GeoPoint(51.16, 4.32), GeoPoint(51.219, 4.405)),
                "London" to routeOf(GeoPoint(51.48, -0.18), GeoPoint(51.514, -0.095)),
                "Milan" to routeOf(GeoPoint(45.40, 9.05), GeoPoint(45.464, 9.190)),
                "Madrid" to routeOf(GeoPoint(40.55, -3.62), GeoPoint(40.453, -3.688)),
            )

        val actual = mutableMapOf<String, List<String>>()
        for ((city, route) in cityRoutes) {
            for ((label, vehicle) in listOf("crit3Petrol" to crit3Petrol, "euro4Diesel" to euro4Diesel)) {
                for ((timeLabel, at) in listOf("Mon14" to weekdayAfternoon, "Sun23" to sundayNight)) {
                    val w = evaluateRouteEmissionZones(route, vehicle, bundledZones) { at }
                    actual["$city/$label/$timeLabel"] = w.map { "${it.severity}:${it.line}" }
                }
            }
        }

        // Paris: always Check (never red)
        assertEquals(listOf("Check:Grand Paris: check hours"), actual["Paris/crit3Petrol/Mon14"])
        assertEquals(listOf("Check:Grand Paris: check hours"), actual["Paris/euro4Diesel/Sun23"])
        // Lyon: Blocked for Crit'Air 3 / Euro 4 diesel (24/7 Crit'Air 2+ since 2025)
        assertTrue(actual.getValue("Lyon/crit3Petrol/Mon14").any { it == "Blocked:Lyon: Crit'Air 2 or better needed" })
        assertTrue(actual.getValue("Lyon/euro4Diesel/Sun23").any { it == "Blocked:Lyon: Crit'Air 2 or better needed" })
        // Strasbourg: Crit'Air 3 allowed in 2026; Euro 4 diesel without sticker needs Crit'Air 3 sticker
        assertEquals(emptyList(), actual["Strasbourg/crit3Petrol/Mon14"])
        assertEquals(listOf("Note:Eurométropole de Strasbourg: Crit'Air 3 sticker needed"), actual["Strasbourg/euro4Diesel/Mon14"])
        // Munich & Stuttgart: green sticker Note for petrol without sticker, Blocked for Euro 4 diesel
        assertEquals(listOf("Note:Munich: green sticker needed"), actual["Munich/crit3Petrol/Mon14"])
        assertEquals(listOf("Blocked:Munich: diesel below Euro 5 not allowed"), actual["Munich/euro4Diesel/Mon14"])
        assertEquals(
            listOf("Note:Stuttgart (inner zone): green sticker needed", "Note:Stuttgart: green sticker needed"),
            actual["Stuttgart/crit3Petrol/Mon14"],
        )
        assertEquals(
            listOf(
                "Blocked:Stuttgart (inner zone): diesel below Euro 6 not allowed",
                "Blocked:Stuttgart: diesel below Euro 5 not allowed",
            ),
            actual["Stuttgart/euro4Diesel/Mon14"],
        )
        // Amsterdam: petrol exempt, Euro 4 diesel Blocked
        assertEquals(emptyList(), actual["Amsterdam/crit3Petrol/Mon14"])
        assertEquals(listOf("Blocked:Amsterdam: diesel below Euro 5 not allowed"), actual["Amsterdam/euro4Diesel/Mon14"])
        // Brussels: Euro 3 petrol allowed, Euro 4 diesel Check (pass needed)
        assertEquals(emptyList(), actual["Brussels/crit3Petrol/Mon14"])
        assertEquals(listOf("Check:Brussels: pass needed, check"), actual["Brussels/euro4Diesel/Mon14"])
        // Antwerp: Euro 3 petrol allowed, Euro 4 diesel Check (no hours in OSM)
        assertEquals(emptyList(), actual["Antwerp/crit3Petrol/Mon14"])
        assertEquals(listOf("Check:Antwerp: check hours"), actual["Antwerp/euro4Diesel/Mon14"])
        // London: Congestion Charge + London ULEZ (Euro 3 petrol < 4, Euro 4 diesel < 6)
        assertEquals(
            listOf(
                "Note:London Congestion Charge: charge applies",
                "Note:London ULEZ: charge applies (petrol below Euro 4 not allowed)",
            ),
            actual["London/crit3Petrol/Mon14"],
        )
        assertEquals(
            listOf(
                "Note:London Congestion Charge: outside charge hours (Mo-Fr 07:00-18:00; Sa-Su,PH 12:00-18:00)",
                "Note:London ULEZ: charge applies (diesel below Euro 6 not allowed)",
            ),
            actual["London/euro4Diesel/Sun23"],
        )
        // Milan: PH off -> Check on weekdays, Note outside hours on Sunday
        assertEquals(listOf("Check:Milan Area C: check active hours (Mo-Fr 7:30-19:30; PH off)"), actual["Milan/crit3Petrol/Mon14"])
        assertTrue(actual.getValue("Milan/euro4Diesel/Mon14").all { it.startsWith("Check:") })
        assertTrue(actual.getValue("Milan/euro4Diesel/Sun23").all { it.startsWith("Note:") && "outside active hours" in it })
        // Madrid: DGT B+ (diesel Euro 4+, petrol Euro 3+) allows both crit3Petrol and euro4Diesel
        assertEquals(emptyList(), actual["Madrid/crit3Petrol/Mon14"])
        assertEquals(emptyList(), actual["Madrid/euro4Diesel/Mon14"])
    }

    @Test
    fun directionsControllerAutoSelectsNonBlockedAlternativeWhenPrimaryCrossesBlockedLez() =
        runTest {
            val munichThrough =
                Route(
                    listOf(GeoPoint(48.248, 11.651), GeoPoint(48.137, 11.575), GeoPoint(48.066, 11.615)),
                    seconds = 1_476.0, // ~25 min
                    meters = 25_800.0,
                )
            val munichBypass =
                Route(
                    listOf(GeoPoint(48.248, 11.651), GeoPoint(48.160, 11.810), GeoPoint(48.066, 11.615)),
                    seconds = 1_728.0, // ~29 min (+4 min)
                    meters = 40_600.0,
                )
            val fakeRouting =
                object : Routing, AlternativeRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(munichThrough, "https://v.test")

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ): RouteAnswer = RouteAnswer.Found(munichThrough, "https://v.test", alternatives = listOf(munichBypass))
                }
            var activeVehicle = euro4Diesel
            val euro6DieselWithGreen =
                VehicleProfile(
                    kind = VehicleKind.Car,
                    fuelOrPlug = "fuel:diesel",
                    emissionClass = EmissionClass.Euro6,
                    germanSticker = GermanSticker.Green,
                )
            val controller =
                DirectionsController(
                    routing = fakeRouting,
                    scope = this,
                    vehicle = { activeVehicle },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as kotlinx.coroutines.CoroutineDispatcher,
                    emissionZonesProvider = { bundledZones },
                    nowAtPoint = { weekdayMorning },
                )
            controller.start("osm:node/1", munichThrough.points.last(), munichThrough.points.first())
            advanceUntilIdle()

            val dir = controller.directions.value!!
            val found = dir.status as RouteStatus.Found
            assertEquals(1, found.selectedIndex)
            assertEquals(munichBypass, found.route)
            assertTrue(dir.emissionZones.isEmpty())
            assertEquals(AlternativeEmissionNote.BlockedZone, found.alternativeOptions.single().emissionNote)
            assertEquals(0, found.alternativeOptions.single().routeIndex)

            // Tapping the faster blocked route selects it and marks the bypass pill as Avoids zone.
            controller.selectAlternative(0)
            advanceUntilIdle()
            val afterPick = controller.directions.value!!
            val foundAfterPick = afterPick.status as RouteStatus.Found
            assertEquals(0, foundAfterPick.selectedIndex)
            assertTrue(afterPick.emissionZones.any { it.severity == EmissionZoneSeverity.Blocked && "Munich" in it.line })
            assertEquals(AlternativeEmissionNote.AvoidsBlockedZone, foundAfterPick.alternativeOptions.single().emissionNote)

            // Clearing restrictions via My vehicle updates alternative pill notes without re-routing.
            activeVehicle = euro6DieselWithGreen
            controller.onVehicleChanged(activeVehicle)
            advanceUntilIdle()
            val afterClear = controller.directions.value!!
            assertTrue(afterClear.emissionZones.isEmpty())
            assertEquals(null, (afterClear.status as RouteStatus.Found).alternativeOptions.single().emissionNote)
        }

    @Test
    fun selectPreferredCarRouteIndexKeepsPrimaryWhenAllRoutesAreBlocked() {
        val blocked =
            listOf(
                RouteEmissionZoneWarning(
                    severity = EmissionZoneSeverity.Blocked,
                    line = "Berlin: green sticker needed",
                    details = emptyList(),
                    needsEmissionClassAction = false,
                ),
            )
        val noteOnly =
            listOf(
                RouteEmissionZoneWarning(
                    severity = EmissionZoneSeverity.Note,
                    line = "London: charge applies",
                    details = emptyList(),
                    needsEmissionClassAction = false,
                ),
            )
        assertEquals(0, selectPreferredCarRouteIndex(listOf(noteOnly, emptyList())))
        assertEquals(0, selectPreferredCarRouteIndex(listOf(blocked, blocked)))
        assertEquals(2, selectPreferredCarRouteIndex(listOf(blocked, blocked, noteOnly)))
    }

    @Test
    fun evaluateMapEmissionZoneDistinguishesComplianceAndFiltersInactivePhases() {
        val munich = bundledZones.first { it.id == "osm:r4016166" }
        val berlin = bundledZones.first { it.id == "osm:r14980" }
        val strasbourgPhases = bundledZones.filter { "Strasbourg" in it.name }
        assertTrue(strasbourgPhases.size >= 2, "Expected current and future Strasbourg phases")

        val munichBlocked = evaluateMapEmissionZone(munich, euro4Diesel) { weekdayMorning }
        assertEquals(EmissionZoneMapCompliance.Blocked, munichBlocked?.compliance)

        val euro6DieselWithGreen =
            VehicleProfile(
                kind = VehicleKind.Car,
                fuelOrPlug = "fuel:diesel",
                emissionClass = EmissionClass.Euro6,
                germanSticker = GermanSticker.Green,
            )
        val munichAllowed = evaluateMapEmissionZone(munich, euro6DieselWithGreen) { weekdayMorning }
        assertEquals(EmissionZoneMapCompliance.Allowed, munichAllowed?.compliance)

        val berlinNote =
            evaluateMapEmissionZone(
                berlin,
                VehicleProfile(kind = VehicleKind.Car, fuelOrPlug = "fuel:octane_95", emissionClass = EmissionClass.Euro5),
            ) { weekdayMorning }
        assertEquals(EmissionZoneMapCompliance.CheckOrNote, berlinNote?.compliance)

        val activeStrasbourg = strasbourgPhases.mapNotNull { evaluateMapEmissionZone(it, euro4Diesel) { weekdayMorning } }
        assertEquals(1, activeStrasbourg.size, "Future 2027 Strasbourg phase must not show in Dec 2026: $activeStrasbourg")
    }

    @Test
    fun selectPreferredCarRouteIndexSkipsCheckAlternativesAndPrefersWarningFree() {
        val munichZone = bundledZones.first { it.id == "osm:r4016166" }
        val grandParisZone = bundledZones.first { "Grand Paris" in it.name }
        val blockedMunich =
            listOf(
                RouteEmissionZoneWarning(
                    severity = EmissionZoneSeverity.Blocked,
                    line = "Munich: diesel below Euro 5 not allowed",
                    details =
                        listOf(
                            RouteEmissionZoneDetail(
                                zone = munichZone,
                                shortName = "Munich",
                                crossing = ZoneCrossing.Crosses,
                                severity = EmissionZoneSeverity.Blocked,
                                ruleText = "Euro 5",
                                hoursText = "24/7",
                                outOfHours = false,
                                needsEmissionClassAction = true,
                            ),
                        ),
                    needsEmissionClassAction = true,
                ),
            )
        val checkMunich =
            listOf(
                RouteEmissionZoneWarning(
                    severity = EmissionZoneSeverity.Check,
                    line = "Munich: check rules for this drive",
                    details =
                        listOf(
                            RouteEmissionZoneDetail(
                                zone = munichZone,
                                shortName = "Munich",
                                crossing = ZoneCrossing.Crosses,
                                severity = EmissionZoneSeverity.Check,
                                ruleText = "Euro 5",
                                hoursText = "24/7",
                                outOfHours = false,
                                needsEmissionClassAction = true,
                            ),
                        ),
                    needsEmissionClassAction = true,
                ),
            )
        val noteMunich =
            listOf(
                RouteEmissionZoneWarning(
                    severity = EmissionZoneSeverity.Note,
                    line = "Munich: outside active hours",
                    details =
                        listOf(
                            RouteEmissionZoneDetail(
                                zone = munichZone,
                                shortName = "Munich",
                                crossing = ZoneCrossing.Crosses,
                                severity = EmissionZoneSeverity.Note,
                                ruleText = "Euro 5",
                                hoursText = "07:00-20:00",
                                outOfHours = true,
                                needsEmissionClassAction = false,
                            ),
                        ),
                    needsEmissionClassAction = false,
                ),
            )
        val checkGrandParis =
            listOf(
                RouteEmissionZoneWarning(
                    severity = EmissionZoneSeverity.Check,
                    line = "Grand Paris: check hours",
                    details =
                        listOf(
                            RouteEmissionZoneDetail(
                                zone = grandParisZone,
                                shortName = "Grand Paris",
                                crossing = ZoneCrossing.Crosses,
                                severity = EmissionZoneSeverity.Check,
                                ruleText = "Crit'Air 2",
                                hoursText = null,
                                outOfHours = false,
                                needsEmissionClassAction = false,
                            ),
                        ),
                    needsEmissionClassAction = false,
                ),
            )
        val noteOther =
            listOf(
                RouteEmissionZoneWarning(
                    severity = EmissionZoneSeverity.Note,
                    line = "London: charge applies",
                    details = emptyList(),
                    needsEmissionClassAction = false,
                ),
            )

        assertEquals(0, selectPreferredCarRouteIndex(listOf(blockedMunich, checkGrandParis)))
        assertEquals(0, selectPreferredCarRouteIndex(listOf(blockedMunich, checkMunich)))
        assertEquals(2, selectPreferredCarRouteIndex(listOf(blockedMunich, checkGrandParis, emptyList())))
        assertEquals(2, selectPreferredCarRouteIndex(listOf(blockedMunich, noteOther, emptyList())))
        assertEquals(2, selectPreferredCarRouteIndex(listOf(blockedMunich, noteMunich, noteOther)))
    }

    @Test
    fun motorhomeAndVanWithoutWeightGetWeightCheckOnRouteAndMapInsteadOfAllowed() {
        val londonLez = bundledZones.first { it.id == "osm:r3937563" }
        val stuttgartHgv = bundledZones.first { it.id == "osm:r1015916" }
        val motorhomeNoWeight =
            VehicleProfile(
                kind = VehicleKind.Motorhome,
                fuelOrPlug = "fuel:diesel",
                emissionClass = EmissionClass.Euro4,
                weightTonnes = null,
            )
        val vanNoWeight = motorhomeNoWeight.copy(kind = VehicleKind.Van)
        val motorhomeLight = motorhomeNoWeight.copy(weightTonnes = 3.0)
        val carNoWeight = motorhomeNoWeight.copy(kind = VehicleKind.Car)
        val vanOnlyZone =
            EmissionZoneStore
                .parse(
                    "Z\ttest:van-only\tNL\tVan-only zone\tlez\tvan_only,zero_emission\t\t\t\t\t\t\t24/7\t\t\t" +
                        "NDW\t2026-12-30\t\tVan only\t\n" +
                        "P\t4.85,52.35,4.95,52.40\t4.85,52.35;4.95,52.35;4.95,52.40;4.85,52.40;4.85,52.35\n",
                ).single()

        for (zone in listOf(londonLez, stuttgartHgv)) {
            val mhMap = evaluateMapEmissionZone(zone, motorhomeNoWeight) { weekdayMorning }
            assertEquals(EmissionZoneMapCompliance.CheckOrNote, mhMap?.compliance, "zone=${zone.name}")
            assertEquals(EmissionZoneSeverity.Check, mhMap?.detail?.severity)
            assertTrue(mhMap?.detail?.needsEmissionClassAction == true)
            assertTrue(
                "weight" in
                    mhMap.detail
                        .ruleText
                        .orEmpty()
                        .lowercase(),
            )
            assertTrue(
                "my vehicle" in
                    mhMap.detail
                        .ruleText
                        .orEmpty()
                        .lowercase(),
            )

            val vanMap = evaluateMapEmissionZone(zone, vanNoWeight) { weekdayMorning }
            assertEquals(EmissionZoneMapCompliance.CheckOrNote, vanMap?.compliance, "zone=${zone.name}")
            assertEquals(EmissionZoneSeverity.Check, vanMap?.detail?.severity)

            assertEquals(EmissionZoneMapCompliance.Allowed, evaluateMapEmissionZone(zone, motorhomeLight) { weekdayMorning }?.compliance)
            assertEquals(EmissionZoneMapCompliance.Allowed, evaluateMapEmissionZone(zone, carNoWeight) { weekdayMorning }?.compliance)
        }
        assertEquals(
            EmissionZoneMapCompliance.Allowed,
            evaluateMapEmissionZone(vanOnlyZone, motorhomeNoWeight) { weekdayMorning }?.compliance,
        )

        // Route evaluation (live features-903) must also emit Check instead of silently skipping.
        val intoLondonLez = routeOf(GeoPoint(51.40, -0.55), GeoPoint(51.50, -0.35))
        val mhRouteWarn = evaluateRouteEmissionZones(intoLondonLez, motorhomeNoWeight, listOf(londonLez)) { weekdayMorning }
        assertTrue(
            mhRouteWarn.any {
                it.severity == EmissionZoneSeverity.Check && it.needsEmissionClassAction &&
                    "weight" in it.line.lowercase()
            },
            "got=$mhRouteWarn",
        )
        val vanRouteWarn = evaluateRouteEmissionZones(intoLondonLez, vanNoWeight, listOf(londonLez)) { weekdayMorning }
        assertTrue(vanRouteWarn.any { it.severity == EmissionZoneSeverity.Check && it.needsEmissionClassAction }, "got=$vanRouteWarn")
        assertTrue(evaluateRouteEmissionZones(intoLondonLez, motorhomeLight, listOf(londonLez)) { weekdayMorning }.isEmpty())
        assertTrue(evaluateRouteEmissionZones(intoLondonLez, carNoWeight, listOf(londonLez)) { weekdayMorning }.isEmpty())
    }

    @Test
    fun directionsControllerDoesNotSayAvoidsZoneWhenAlternativeHasCheckOrNoteWarning() =
        runTest {
            val munichThrough =
                Route(
                    listOf(GeoPoint(48.10, 11.40), GeoPoint(48.137, 11.575)),
                    seconds = 1_200.0,
                    meters = 14_000.0,
                )
            val grandParisAlt =
                Route(
                    listOf(GeoPoint(48.75, 2.20), GeoPoint(48.8566, 2.3522)),
                    seconds = 1_500.0,
                    meters = 18_000.0,
                )
            val clearAlt =
                Route(
                    listOf(GeoPoint(48.02, 11.40), GeoPoint(48.02, 11.70), GeoPoint(48.10, 11.70)),
                    seconds = 1_800.0,
                    meters = 28_000.0,
                )
            val fakeRouting =
                object : Routing, AlternativeRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(munichThrough, "https://v.test")

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ): RouteAnswer = RouteAnswer.Found(munichThrough, "https://v.test", alternatives = listOf(grandParisAlt, clearAlt))
                }
            val controller =
                DirectionsController(
                    routing = fakeRouting,
                    scope = this,
                    vehicle = { euro4Diesel },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as kotlinx.coroutines.CoroutineDispatcher,
                    emissionZonesProvider = { bundledZones },
                    nowAtPoint = { weekdayMorning },
                )
            controller.start("osm:node/1", munichThrough.points.last(), munichThrough.points.first())
            advanceUntilIdle()

            // Grand Paris (Check) is skipped and the completely clear alt (index 2) is picked.
            val picked = (controller.directions.value?.status as RouteStatus.Found)
            assertEquals(2, picked.selectedIndex)
            val opt0 = picked.alternativeOptions.first { it.routeIndex == 0 }
            val opt1 = picked.alternativeOptions.first { it.routeIndex == 1 }
            assertEquals(AlternativeEmissionNote.BlockedZone, opt0.emissionNote)
            assertEquals(null, opt1.emissionNote)

            // Switching to the blocked primary must only label the warning-free alt (2) as Avoids zone, not Check alt (1).
            controller.selectAlternative(0)
            advanceUntilIdle()
            val afterBlocked = (controller.directions.value?.status as RouteStatus.Found)
            assertEquals(null, afterBlocked.alternativeOptions.first { it.routeIndex == 1 }.emissionNote)
            assertEquals(
                AlternativeEmissionNote.AvoidsBlockedZone,
                afterBlocked.alternativeOptions.first { it.routeIndex == 2 }.emissionNote,
            )
        }

    @Test
    fun germanEPlateNeedsNoStickerAndHPlateOrAnnex3ExemptsGermanStickersAndChecksBans() {
        val toBerlin = routeOf(GeoPoint(52.45, 13.18), GeoPoint(52.517, 13.388))
        val toMunich = routeOf(GeoPoint(48.05, 11.40), GeoPoint(48.137, 11.575))

        // UBA 2026-10-01: German E plate needs no sticker in German Umweltzonen.
        val evEPlate = electricCar.copy(registrationCountry = "DE", germanPlate = GermanPlate.Electric)
        assertTrue(evaluateRouteEmissionZones(toBerlin, evEPlate, bundledZones) { weekdayMorning }.isEmpty())

        // H plate and 35. BImSchV Annex 3 exempt need no sticker in Berlin and show Check (not Blocked) in Munich.
        val dieselHPlate = euro4Diesel.copy(registrationCountry = "DE", germanPlate = GermanPlate.Historic)
        assertTrue(evaluateRouteEmissionZones(toBerlin, dieselHPlate, bundledZones) { weekdayMorning }.isEmpty())
        val munichH = evaluateRouteEmissionZones(toMunich, dieselHPlate, bundledZones) { weekdayMorning }
        assertTrue(munichH.none { it.severity == EmissionZoneSeverity.Blocked }, "got=$munichH")
        assertTrue(munichH.any { it.severity == EmissionZoneSeverity.Check && "H plate" in it.line }, "got=$munichH")

        val annex3NoEuro = VehicleProfile(fuelOrPlug = "fuel:diesel", germanAnnex3Exempt = true)
        assertTrue(evaluateRouteEmissionZones(toBerlin, annex3NoEuro, bundledZones) { weekdayMorning }.isEmpty())
        val munichAnnex3 = evaluateRouteEmissionZones(toMunich, annex3NoEuro, bundledZones) { weekdayMorning }
        assertTrue(munichAnnex3.none { it.severity == EmissionZoneSeverity.Blocked }, "got=$munichAnnex3")
        assertTrue(munichAnnex3.any { it.severity == EmissionZoneSeverity.Check && "Annex 3" in it.line }, "got=$munichAnnex3")

        // Yellow/Red/None sticker explicitly fails green-sticker Umweltzonen as Blocked.
        val yellowInBerlin =
            evaluateRouteEmissionZones(
                toBerlin,
                euro4Diesel.copy(germanSticker = GermanSticker.Yellow),
                bundledZones,
            ) { weekdayMorning }
        assertTrue(yellowInBerlin.any { it.severity == EmissionZoneSeverity.Blocked && "yellow sticker" in it.line }, "got=$yellowInBerlin")
    }

    @Test
    fun foreignPlateRegistrationAndSpanishDgtLabelEvaluateCleanly() {
        val toBrussels = routeOf(GeoPoint(50.78, 4.25), GeoPoint(50.847, 4.355))
        val toAntwerp = routeOf(GeoPoint(51.16, 4.32), GeoPoint(51.219, 4.405))
        val toLondon = routeOf(GeoPoint(51.45, -0.52), GeoPoint(51.48, -0.35))

        val deElectric = electricCar.copy(registrationCountry = "DE")
        val brusselsWarn = evaluateRouteEmissionZones(toBrussels, deElectric, bundledZones) { weekdayMorning }
        assertTrue(brusselsWarn.any { it.severity == EmissionZoneSeverity.Check && "foreign-plate" in it.line }, "got=$brusselsWarn")

        val antwerpWarn = evaluateRouteEmissionZones(toAntwerp, deElectric, bundledZones) { weekdayMorning }
        assertTrue(antwerpWarn.any { it.severity == EmissionZoneSeverity.Check && "foreign-plate" in it.line }, "got=$antwerpWarn")

        // Registering for Brussels clears Brussels while keeping Antwerp warning.
        val regBrussels = deElectric.copy(registeredZones = setOf(RegisteredCityZone.Brussels))
        assertTrue(evaluateRouteEmissionZones(toBrussels, regBrussels, bundledZones) { weekdayMorning }.isEmpty())
        assertTrue(evaluateRouteEmissionZones(toAntwerp, regBrussels, bundledZones) { weekdayMorning }.isNotEmpty())

        // Belgian plate needs no separate foreign-plate registration in Brussels/Antwerp.
        val beElectric = electricCar.copy(registrationCountry = "BE")
        assertTrue(evaluateRouteEmissionZones(toBrussels, beElectric, bundledZones) { weekdayMorning }.isEmpty())

        // Non-UK heavy motorhome compliant on Euro 6 (both London LEZ Euro 4+ and ULEZ Euro 6+) needs foreign-plate registration.
        val deHeavyCompliant =
            VehicleProfile(
                kind = VehicleKind.Motorhome,
                weightTonnes = 4.2,
                fuelOrPlug = "fuel:diesel",
                emissionClass = EmissionClass.Euro6,
                registrationCountry = "DE",
            )
        val ldnWarn = evaluateRouteEmissionZones(toLondon, deHeavyCompliant, bundledZones) { weekdayMorning }
        assertTrue(ldnWarn.any { it.severity == EmissionZoneSeverity.Check && "foreign-plate" in it.line }, "got=$ldnWarn")
        assertTrue(
            evaluateRouteEmissionZones(
                toLondon,
                deHeavyCompliant.copy(registeredZones = setOf(RegisteredCityZone.London)),
                bundledZones,
            ) { weekdayMorning }.isEmpty(),
        )
        assertTrue(
            evaluateRouteEmissionZones(
                toLondon,
                deHeavyCompliant.copy(registrationCountry = "GB"),
                bundledZones,
            ) { weekdayMorning }.isEmpty(),
        )

        // Spanish DGT None label blocks/checks Getafe and blocks on a 24/7 structured ES zone; DGT C passes.
        val toGetafe = routeOf(GeoPoint(40.25, -3.78), GeoPoint(40.308, -3.732))
        val dgtNone = VehicleProfile(fuelOrPlug = "fuel:diesel", spanishDgtLabel = SpanishDgtLabel.None)
        val getafeCheck = evaluateRouteEmissionZones(toGetafe, dgtNone, bundledZones) { weekdayMorning }
        assertTrue(getafeCheck.any { it.severity == EmissionZoneSeverity.Blocked && "Getafe" in it.line }, "got=$getafeCheck")
        assertTrue(getafeCheck.any { it.severity == EmissionZoneSeverity.Check && "Getafe" in it.line }, "got=$getafeCheck")
        val dgtC = VehicleProfile(fuelOrPlug = "fuel:diesel", spanishDgtLabel = SpanishDgtLabel.C)
        assertTrue(evaluateRouteEmissionZones(toGetafe, dgtC, bundledZones) { weekdayMorning }.isEmpty())

        val es247Zone =
            EmissionZoneStore.parse(
                "Z\tes:test-zbe\tES\tZBE Centro\tlez\t\t4\t3\t\t\t\t\t24/7\t\t\tTest\t2026-12-31\t\tDGT B or better\n" +
                    "P\t-3.8,40.3,-3.6,40.5\t-3.8,40.3;-3.6,40.3;-3.6,40.5;-3.8,40.5\n",
            )
        val esBlocked = evaluateRouteEmissionZones(toGetafe, dgtNone, es247Zone) { weekdayMorning }
        assertTrue(esBlocked.any { it.severity == EmissionZoneSeverity.Blocked && "DGT label" in it.line }, "got=$esBlocked")
        assertTrue(evaluateRouteEmissionZones(toGetafe, dgtC, es247Zone) { weekdayMorning }.isEmpty())

        // DGT B covers Euro 4/5 diesel, so a Euro 5+ diesel ES zone with unset Euro class must return Check, not silent allow.
        val esEuro5Zone =
            EmissionZoneStore.parse(
                "Z\tes:test-euro5\tES\tZBE Euro 5\tlez\t\t5\t3\t\t\t\t\t24/7\t\t\tTest\t2026-12-31\t\tDiesel Euro 5+\n" +
                    "P\t-3.8,40.3,-3.6,40.5\t-3.8,40.3;-3.6,40.3;-3.6,40.5;-3.8,40.5\n",
            )
        val dgtB = VehicleProfile(fuelOrPlug = "fuel:diesel", spanishDgtLabel = SpanishDgtLabel.B)
        val bWarn = evaluateRouteEmissionZones(toGetafe, dgtB, esEuro5Zone) { weekdayMorning }
        assertTrue(bWarn.any { it.severity == EmissionZoneSeverity.Check && "DGT B" in it.line }, "got=$bWarn")

        // Point 4a: German H plate / Annex 3 without Euro class in a zeroEmissionOnly DE zone must return Check, never Allowed.
        val deZevZone =
            EmissionZoneStore.parse(
                "Z\tde:test-zev\tDE\tTest ZEV\tlez\tzero_emission\t\t\t\t\t\t\t24/7\t\t\tTest\t2026-12-31\t\tZero-emission only\n" +
                    "P\t13.1,52.4,13.5,52.6\t13.1,52.4;13.5,52.4;13.5,52.6;13.1,52.6;13.1,52.4\n",
            )
        val toBerlin = routeOf(GeoPoint(52.45, 13.18), GeoPoint(52.517, 13.388))
        val hPlateNoEuro = VehicleProfile(fuelOrPlug = "fuel:diesel", germanPlate = GermanPlate.Historic)
        val hZev = evaluateRouteEmissionZones(toBerlin, hPlateNoEuro, deZevZone) { weekdayMorning }
        assertTrue(hZev.any { it.severity == EmissionZoneSeverity.Check }, "got=$hZev")
        assertEquals(
            EmissionZoneMapCompliance.CheckOrNote,
            evaluateMapEmissionZone(deZevZone.single(), hPlateNoEuro) { weekdayMorning }?.compliance,
        )

        // Point 4b: Spanish DGT B without Euro class in an otherMinEuro = 5 ES zone must return Check, never Allowed.
        val esOtherEuro5Zone =
            EmissionZoneStore.parse(
                "Z\tes:test-other5\tES\tZBE Other 5\tlez\t\t\t\t5\t\t\t\t24/7\t\t\tTest\t2026-12-31\t\tEuro 5+\n" +
                    "P\t-3.8,40.3,-3.6,40.5\t-3.8,40.3;-3.6,40.3;-3.6,40.5;-3.8,40.5\n",
            )
        val bOther5 = evaluateRouteEmissionZones(toGetafe, dgtB, esOtherEuro5Zone) { weekdayMorning }
        assertTrue(bOther5.any { it.severity == EmissionZoneSeverity.Check && "DGT B" in it.line }, "got=$bOther5")

        // Point 4c: Spanish DGT C petrol without Euro class in a petrolMinEuro = 5 ES zone must return Check (petrol C includes Euro 4).
        val esPetrolEuro5Zone =
            EmissionZoneStore.parse(
                "Z\tes:test-petrol5\tES\tZBE Petrol 5\tlez\t\t\t5\t\t\t\t\t24/7\t\t\tTest\t2026-12-31\t\tPetrol Euro 5+\n" +
                    "P\t-3.8,40.3,-3.6,40.5\t-3.8,40.3;-3.6,40.3;-3.6,40.5;-3.8,40.5\n",
            )
        val dgtCPetrol = VehicleProfile(fuelOrPlug = "fuel:octane_95", spanishDgtLabel = SpanishDgtLabel.C)
        val cPetrolWarn = evaluateRouteEmissionZones(toGetafe, dgtCPetrol, esPetrolEuro5Zone) { weekdayMorning }
        assertTrue(cPetrolWarn.any { it.severity == EmissionZoneSeverity.Check && "DGT C" in it.line }, "got=$cPetrolWarn")

        // Point 4d: Spanish DGT B without Euro class in a zeroEmissionOnly ES zone must return Check, never Allowed.
        val esZevZone =
            EmissionZoneStore.parse(
                "Z\tes:test-zev\tES\tZBE ZEV\tlez\tzero_emission\t\t\t\t\t\t\t24/7\t\t\tTest\t2026-12-31\t\tZero-emission only\n" +
                    "P\t-3.8,40.3,-3.6,40.5\t-3.8,40.3;-3.6,40.3;-3.6,40.5;-3.8,40.5\n",
            )
        val bZev = evaluateRouteEmissionZones(toGetafe, dgtB, esZevZone) { weekdayMorning }
        assertTrue(bZev.any { it.severity == EmissionZoneSeverity.Check }, "got=$bZev")

        // Point 5: Dutch (NL) plates do not need advance foreign-plate registration in Brussels (nor Antwerp/Ghent), while London still asks.
        val nlElectric = electricCar.copy(registrationCountry = "NL")
        assertTrue(evaluateRouteEmissionZones(toBrussels, nlElectric, bundledZones) { weekdayMorning }.isEmpty())
        assertTrue(evaluateRouteEmissionZones(toAntwerp, nlElectric, bundledZones) { weekdayMorning }.isEmpty())
        val nlLondon =
            evaluateRouteEmissionZones(toLondon, deHeavyCompliant.copy(registrationCountry = "NL"), bundledZones) { weekdayMorning }
        assertTrue(nlLondon.any { it.severity == EmissionZoneSeverity.Check && "foreign-plate" in it.line }, "got=$nlLondon")

        // Point 4e: diesel without Euro class in pure zeroEmissionOnly zone -> Blocked; unknown fuel -> PendingUnknownClass Check.
        val dieselNoEuro = VehicleProfile(fuelOrPlug = "fuel:diesel")
        val dieselZev = evaluateRouteEmissionZones(toBerlin, dieselNoEuro, deZevZone) { weekdayMorning }
        assertTrue(dieselZev.any { it.severity == EmissionZoneSeverity.Blocked && "zero-emission" in it.line }, "got=$dieselZev")
        val emptyZev = evaluateRouteEmissionZones(toBerlin, VehicleProfile.Default, deZevZone) { weekdayMorning }
        assertTrue(
            emptyZev.any { it.severity == EmissionZoneSeverity.Check && emptyZev.single().needsEmissionClassAction },
            "got=$emptyZev",
        )

        // Point 2: unconfirmed firstRegistrationYear never acts as Euro class in route/map zone checks, and EV plug alone keeps Berlin sticker note.
        val dieselYear2008Only = VehicleProfile(fuelOrPlug = "fuel:diesel", firstRegistrationYear = 2008)
        val toMunich = routeOf(GeoPoint(48.05, 11.40), GeoPoint(48.137, 11.575))
        val yearOnlyMunich = evaluateRouteEmissionZones(toMunich, dieselYear2008Only, bundledZones) { weekdayMorning }
        assertTrue(
            yearOnlyMunich.none { it.severity == EmissionZoneSeverity.Blocked } &&
                yearOnlyMunich.any { it.severity == EmissionZoneSeverity.Check && it.needsEmissionClassAction },
            "got=$yearOnlyMunich",
        )
        val evBerlin = evaluateRouteEmissionZones(toBerlin, electricCar, bundledZones) { weekdayMorning }
        assertEquals(listOf("Berlin: green sticker needed"), evBerlin.map { it.line })

        // Exemptions-only ES/DE zone without explicit *MinEuro or zeroEmissionOnly must still emit Check when Euro class is unknown.
        val esExemptOnlyZone =
            EmissionZoneStore.parse(
                "Z\tes:test-exempt-only\tES\tZBE Exempt\tlez\t\t\t\t\t\t\t\t24/7\t\t\tTest\t2026-12-31\t\tExemption\t5\n" +
                    "P\t-3.8,40.3,-3.6,40.5\t-3.8,40.3;-3.6,40.3;-3.6,40.5;-3.8,40.5\n",
            )
        val bExemptOnly = evaluateRouteEmissionZones(toGetafe, dgtB, esExemptOnlyZone) { weekdayMorning }
        assertTrue(bExemptOnly.any { it.severity == EmissionZoneSeverity.Check }, "got=$bExemptOnly")
    }

    @Test
    fun chargeAndPermitOnlyZonesWithoutEuroClassStillRequireCheck() {
        val toBerlin = routeOf(GeoPoint(52.45, 13.18), GeoPoint(52.517, 13.388))
        val toGetafe = routeOf(GeoPoint(40.25, -3.78), GeoPoint(40.308, -3.732))

        val deChargeOnly =
            EmissionZoneStore.parse(
                "Z\tde:test-charge\tDE\tTest Charge DE\tlez\tcharge_non_compliant\t\t\t\t\t\t\t24/7\t\t\tTest\t2026-12-31\t\t" +
                    "Charge applies\n" +
                    "P\t13.1,52.4,13.5,52.6\t13.1,52.4;13.5,52.4;13.5,52.6;13.1,52.6;13.1,52.4\n",
            )
        val dePermitOnly =
            EmissionZoneStore.parse(
                "Z\tde:test-permit\tDE\tTest Permit DE\tlez\tpermit_non_compliant\t\t\t\tde_green\t\t\t24/7\t\t\tTest\t2026-12-31\t\t" +
                    "Permit required\n" +
                    "P\t13.1,52.4,13.5,52.6\t13.1,52.4;13.5,52.4;13.5,52.6;13.1,52.6;13.1,52.4\n",
            )
        val deChargeWithEuro =
            EmissionZoneStore.parse(
                "Z\tde:test-charge-euro\tDE\tTest Charge DE Euro\tlez\tcharge_non_compliant\t6\t4\t\tde_green\t\t\t24/7\t\t\tTest\t" +
                    "2026-12-31\t\tdiesel Euro 6+; Charge applies\n" +
                    "P\t13.1,52.4,13.5,52.6\t13.1,52.4;13.5,52.4;13.5,52.6;13.1,52.6;13.1,52.4\n",
            )

        val hPlateNoEuro = VehicleProfile(fuelOrPlug = "fuel:diesel", germanPlate = GermanPlate.Historic)
        val annex3NoEuro = VehicleProfile(fuelOrPlug = "fuel:diesel", germanAnnex3Exempt = true)
        val greenStickerNoEuro = VehicleProfile(fuelOrPlug = "fuel:diesel", germanSticker = GermanSticker.Green)

        for (zoneSet in listOf(deChargeOnly, dePermitOnly, deChargeWithEuro)) {
            for (vehicle in listOf(hPlateNoEuro, annex3NoEuro, greenStickerNoEuro)) {
                val warnings = evaluateRouteEmissionZones(toBerlin, vehicle, zoneSet) { weekdayMorning }
                assertTrue(
                    warnings.any { it.severity == EmissionZoneSeverity.Check && it.needsEmissionClassAction },
                    "zone=${zoneSet.single().id} vehicle=$vehicle got=$warnings",
                )
                assertEquals(
                    EmissionZoneMapCompliance.CheckOrNote,
                    evaluateMapEmissionZone(zoneSet.single(), vehicle) { weekdayMorning }?.compliance,
                    "zone=${zoneSet.single().id} vehicle=$vehicle",
                )
            }
        }

        // Known Euro class on a charge/permit-only zone lacking any Euro/ZEV/sticker threshold still asks to check instead of Allowed.
        val euro6DieselWithGreen =
            VehicleProfile(
                kind = VehicleKind.Car,
                fuelOrPlug = "fuel:diesel",
                emissionClass = EmissionClass.Euro6,
                germanSticker = GermanSticker.Green,
            )
        val knownEuroOnRulelessCharge = evaluateRouteEmissionZones(toBerlin, euro6DieselWithGreen, deChargeOnly) { weekdayMorning }
        assertTrue(knownEuroOnRulelessCharge.any { it.severity == EmissionZoneSeverity.Check }, "got=$knownEuroOnRulelessCharge")
        assertEquals(
            EmissionZoneMapCompliance.CheckOrNote,
            evaluateMapEmissionZone(deChargeOnly.single(), euro6DieselWithGreen) { weekdayMorning }?.compliance,
        )

        // Alternative crossing an unchecked charge-only DE zone must not be selected automatically.
        val toMunich = routeOf(GeoPoint(48.05, 11.40), GeoPoint(48.137, 11.575))
        val blockedPrimary = evaluateRouteEmissionZones(toMunich, euro4Diesel, bundledZones) { weekdayMorning }
        val uncheckedAlt = evaluateRouteEmissionZones(toBerlin, hPlateNoEuro, deChargeOnly) { weekdayMorning }
        assertEquals(0, selectPreferredCarRouteIndex(listOf(blockedPrimary, uncheckedAlt)))

        val esChargeOnly =
            EmissionZoneStore.parse(
                "Z\tes:test-charge\tES\tZBE Charge\tlez\tcharge_non_compliant\t\t\t\t\t\t\t24/7\t\t\tTest\t2026-12-31\t\t" +
                    "Charge applies\n" +
                    "P\t-3.8,40.3,-3.6,40.5\t-3.8,40.3;-3.6,40.3;-3.6,40.5;-3.8,40.5\n",
            )
        val esPermitOnly =
            EmissionZoneStore.parse(
                "Z\tes:test-permit\tES\tZBE Permit\tlez\tpermit_non_compliant\t\t\t\t\t\t\t24/7\t\t\tTest\t2026-12-31\t\t" +
                    "Permit required\n" +
                    "P\t-3.8,40.3,-3.6,40.5\t-3.8,40.3;-3.6,40.3;-3.6,40.5;-3.8,40.5\n",
            )
        val esChargeWithEuro =
            EmissionZoneStore.parse(
                "Z\tes:test-charge-euro\tES\tZBE Charge Euro\tlez\tcharge_non_compliant\t6\t4\t\t\t\t\t24/7\t\t\tTest\t" +
                    "2026-12-31\t\tdiesel Euro 6+; Charge applies\n" +
                    "P\t-3.8,40.3,-3.6,40.5\t-3.8,40.3;-3.6,40.3;-3.6,40.5;-3.8,40.5\n",
            )

        val dgtB = VehicleProfile(fuelOrPlug = "fuel:diesel", spanishDgtLabel = SpanishDgtLabel.B)
        val dgtZeroDiesel = VehicleProfile(fuelOrPlug = "fuel:diesel", spanishDgtLabel = SpanishDgtLabel.Zero)
        for (zoneSet in listOf(esChargeOnly, esPermitOnly, esChargeWithEuro)) {
            for (vehicle in listOf(dgtB, dgtZeroDiesel)) {
                val warnings = evaluateRouteEmissionZones(toGetafe, vehicle, zoneSet) { weekdayMorning }
                assertTrue(
                    warnings.any { it.severity == EmissionZoneSeverity.Check && it.needsEmissionClassAction },
                    "zone=${zoneSet.single().id} vehicle=$vehicle got=$warnings",
                )
                assertEquals(
                    EmissionZoneMapCompliance.CheckOrNote,
                    evaluateMapEmissionZone(zoneSet.single(), vehicle) { weekdayMorning }?.compliance,
                    "zone=${zoneSet.single().id} vehicle=$vehicle",
                )
            }
        }
        // Electric/plug-in vehicles with a DGT label on ES charge-only / permit-only zones without Euro/ZEV
        // thresholds or an es_dgt:* sticker also keep the fallback Check instead of short-circuiting to Allowed.
        for (zoneSet in listOf(esChargeOnly, esPermitOnly)) {
            for (label in listOf(SpanishDgtLabel.Zero, SpanishDgtLabel.Eco, SpanishDgtLabel.B)) {
                val labelledPlug = electricCar.copy(spanishDgtLabel = label)
                val warnings = evaluateRouteEmissionZones(toGetafe, labelledPlug, zoneSet) { weekdayMorning }
                assertTrue(
                    warnings.any { it.severity == EmissionZoneSeverity.Check },
                    "zone=${zoneSet.single().id} label=$label got=$warnings",
                )
                assertEquals(
                    EmissionZoneMapCompliance.CheckOrNote,
                    evaluateMapEmissionZone(zoneSet.single(), labelledPlug) { weekdayMorning }?.compliance,
                    "zone=${zoneSet.single().id} label=$label",
                )
            }
        }

        // Spanish DGT None with known Euro class in charge-only / permit-only ES zone triggers DGT-label charge/permit warning.
        val dgtNoneEuro4 = euro4Diesel.copy(spanishDgtLabel = SpanishDgtLabel.None)
        val esChargeDgtNone = evaluateRouteEmissionZones(toGetafe, dgtNoneEuro4, esChargeOnly) { weekdayMorning }
        assertTrue(
            esChargeDgtNone.any { it.severity == EmissionZoneSeverity.Note && "charge applies" in it.line.lowercase() },
            "got=$esChargeDgtNone",
        )
        val esPermitDgtNone = evaluateRouteEmissionZones(toGetafe, dgtNoneEuro4, esPermitOnly) { weekdayMorning }
        assertTrue(
            esPermitDgtNone.any { it.severity == EmissionZoneSeverity.Check && "pass needed, check" in it.line.lowercase() },
            "got=$esPermitDgtNone",
        )

        // Sticker + permit/charge-only zone without Euro thresholds still checks when Euro class is set (no Allowed leak).
        for (vehicle in listOf(euro6DieselWithGreen, hPlateNoEuro.copy(emissionClass = EmissionClass.Euro1))) {
            val permitKnown = evaluateRouteEmissionZones(toBerlin, vehicle, dePermitOnly) { weekdayMorning }
            assertTrue(permitKnown.any { it.severity == EmissionZoneSeverity.Check }, "vehicle=$vehicle got=$permitKnown")
            assertEquals(
                EmissionZoneMapCompliance.CheckOrNote,
                evaluateMapEmissionZone(dePermitOnly.single(), vehicle) { weekdayMorning }?.compliance,
            )
        }

        // CritAirRequirement.NotApplicable + charge_non_compliant (pl=2 for a Car) must not bypass as NotApplicable/Allowed.
        val frCritPlCharge =
            EmissionZoneStore.parse(
                "Z\tfr:test-pl-charge\tFR\tTest PL Charge\tlez\tcharge_non_compliant\t\t\t\tcrit_air:pl=2\t\t\t24/7\t\t\t" +
                    "Test\t2026-12-31\t\tCharge applies\n" +
                    "P\t2.2,48.7,2.5,48.95\t2.2,48.7;2.5,48.7;2.5,48.95;2.2,48.95;2.2,48.7\n",
            )
        val toParis = routeOf(GeoPoint(48.75, 2.25), GeoPoint(48.85, 2.35))
        val carNoEuro = VehicleProfile(kind = VehicleKind.Car, fuelOrPlug = "fuel:diesel")
        val plUnknown = evaluateRouteEmissionZones(toParis, carNoEuro, frCritPlCharge) { weekdayMorning }
        assertTrue(plUnknown.any { it.severity == EmissionZoneSeverity.Check && it.needsEmissionClassAction }, "got=$plUnknown")
        assertEquals(
            EmissionZoneMapCompliance.CheckOrNote,
            evaluateMapEmissionZone(frCritPlCharge.single(), carNoEuro) { weekdayMorning }?.compliance,
        )
        val plKnown = evaluateRouteEmissionZones(toParis, euro6DieselWithGreen, frCritPlCharge) { weekdayMorning }
        assertTrue(plKnown.any { it.severity == EmissionZoneSeverity.Check }, "got=$plKnown")
        assertEquals(
            EmissionZoneMapCompliance.CheckOrNote,
            evaluateMapEmissionZone(frCritPlCharge.single(), euro6DieselWithGreen) { weekdayMorning }?.compliance,
        )

        // Diesel with DGT Zero label and no Euro class on a zeroEmissionOnly DE zone must prompt Check, not Allowed.
        val deZevZone =
            EmissionZoneStore.parse(
                "Z\tde:test-zev\tDE\tTest ZEV\tlez\tzero_emission\t\t\t\t\t\t\t24/7\t\t\tTest\t2026-12-31\t\t" +
                    "Zero-emission only\n" +
                    "P\t13.1,52.4,13.5,52.6\t13.1,52.4;13.5,52.4;13.5,52.6;13.1,52.6;13.1,52.4\n",
            )
        val zevDgtZero = evaluateRouteEmissionZones(toBerlin, dgtZeroDiesel, deZevZone) { weekdayMorning }
        assertTrue(zevDgtZero.any { it.severity == EmissionZoneSeverity.Check && it.needsEmissionClassAction }, "got=$zevDgtZero")
        assertEquals(
            EmissionZoneMapCompliance.CheckOrNote,
            evaluateMapEmissionZone(deZevZone.single(), dgtZeroDiesel) { weekdayMorning }?.compliance,
        )

        // Out-of-hours ruleless charge-only zone returns Note ("outside active hours") instead of Check.
        val deChargeTimed =
            EmissionZoneStore.parse(
                "Z\tde:test-charge-timed\tDE\tTest Charge Timed\tlez\tcharge_non_compliant\t\t\t\t\t\t\tMo-Fr 07:00-19:00\t\t\t" +
                    "Test\t2026-12-31\t\tCharge applies\n" +
                    "P\t13.1,52.4,13.5,52.6\t13.1,52.4;13.5,52.4;13.5,52.6;13.1,52.6;13.1,52.4\n",
            )
        val timedOutOfHours = evaluateRouteEmissionZones(toBerlin, euro6DieselWithGreen, deChargeTimed) { saturdayAfternoon }
        assertEquals(
            listOf("Test Charge Timed: outside active hours (Mo-Fr 07:00-19:00)"),
            timedOutOfHours.map { it.line },
        )
        assertEquals(listOf(EmissionZoneSeverity.Note), timedOutOfHours.map { it.severity })
        assertEquals(
            EmissionZoneMapCompliance.CheckOrNote,
            evaluateMapEmissionZone(deChargeTimed.single(), euro6DieselWithGreen) { saturdayAfternoon }?.compliance,
        )
    }

    @Test
    fun incompleteProfilesOutOfHoursShowMutedNoteInsteadOfCheck() {
        val toAreaB = routeOf(GeoPoint(45.40, 9.05), GeoPoint(45.464, 9.190))
        val noClassNoFuel = VehicleProfile()
        val dieselNoClass = VehicleProfile(kind = VehicleKind.Car, fuelOrPlug = "fuel:diesel")
        val areaB = bundledZones.first { it.id == "osm:r9633879" }

        // Default and diesel-without-Euro profiles outside Area B's active hours get muted Note, not Check.
        for (vehicle in listOf(noClassNoFuel, dieselNoClass)) {
            val satWarnings = evaluateRouteEmissionZones(toAreaB, vehicle, listOf(areaB)) { saturdayAfternoon }
            assertEquals(listOf("Milan Area B: outside active hours (Mo-Fr 07:30-19:30; PH off)"), satWarnings.map { it.line })
            assertEquals(listOf(EmissionZoneSeverity.Note), satWarnings.map { it.severity })
            assertTrue(satWarnings.single().needsEmissionClassAction)
            assertTrue(
                satWarnings
                    .single()
                    .details
                    .single()
                    .outOfHours,
            )

            val mapDetail = evaluateMapEmissionZone(areaB, vehicle) { saturdayAfternoon }
            assertEquals(EmissionZoneMapCompliance.CheckOrNote, mapDetail?.compliance)
            val detail = requireNotNull(mapDetail).detail
            assertEquals(EmissionZoneSeverity.Note, detail.severity)
            assertTrue(detail.outOfHours)
            assertTrue(detail.needsEmissionClassAction)

            // On a weekday when PH off turns hours into HoursEvaluation.Check, keep the emission-class Check.
            val weekdayWarnings = evaluateRouteEmissionZones(toAreaB, vehicle, listOf(areaB)) { weekdayMorning }
            assertEquals(listOf(EmissionZoneSeverity.Check), weekdayWarnings.map { it.severity })
            assertTrue("set emission class to check" in weekdayWarnings.single().line)
        }

        // Compliant Euro 6 diesel stays clear both inside and outside active hours.
        val euro6Diesel = VehicleProfile(kind = VehicleKind.Car, fuelOrPlug = "fuel:diesel", emissionClass = EmissionClass.Euro6)
        assertTrue(evaluateRouteEmissionZones(toAreaB, euro6Diesel, listOf(areaB)) { saturdayAfternoon }.isEmpty())
        assertEquals(EmissionZoneMapCompliance.Allowed, evaluateMapEmissionZone(areaB, euro6Diesel) { saturdayAfternoon }?.compliance)

        // Known hours required: empty hours stay Check; crossing validTo boundary while out of hours stays Check.
        val noHoursZone =
            EmissionZoneStore.parse(
                "Z\ttest:no-hours\tIT\tNo Hours Zone\tlez\t\t6\t\t\t\t\t\t\t\t\tTest\t2026-12-31\t\tDiesel Euro 6+\n" +
                    "P\t9.10,45.40,9.25,45.50\t9.10,45.40;9.25,45.40;9.25,45.50;9.10,45.50\n",
            )
        val noHoursWarnings = evaluateRouteEmissionZones(toAreaB, noClassNoFuel, noHoursZone) { saturdayAfternoon }
        assertEquals(listOf(EmissionZoneSeverity.Check), noHoursWarnings.map { it.severity })

        val expiringTimedZone =
            EmissionZoneStore.parse(
                "Z\ttest:expiring\tIT\tExpiring Zone\tlez\t\t6\t\t\t\t\t\tMo-Fr 07:30-19:30\t\t2026-12-26\t" +
                    "Test\t2026-12-31\t\tDiesel Euro 6+\n" +
                    "P\t9.10,45.40,9.25,45.50\t9.10,45.40;9.25,45.40;9.25,45.50;9.10,45.50\n",
            )
        val overnightDrive = Route(listOf(GeoPoint(45.40, 9.05), GeoPoint(45.464, 9.190)), seconds = 7_200.0, meters = 20_000.0)
        val crossingMidnightValidity =
            evaluateRouteEmissionZones(overnightDrive, noClassNoFuel, expiringTimedZone) { LocalDateTime(2026, 12, 26, 23, 0) }
        assertEquals(listOf(EmissionZoneSeverity.Check), crossingMidnightValidity.map { it.severity })

        // Combining an active 24/7 zone and an out-of-hours zone keeps only the active one in PendingUnknownClass.
        val alwaysZone =
            EmissionZoneStore
                .parse(
                    "Z\ttest:always\tIT\tAlways Zone\tlez\t\t6\t\t\t\t\t\t24/7\t\t\tTest\t2026-12-31\t\tDiesel Euro 6+\n" +
                        "P\t9.10,45.40,9.25,45.50\t9.10,45.40;9.25,45.40;9.25,45.50;9.10,45.50\n",
                ).single()
        val combined = evaluateRouteEmissionZones(toAreaB, noClassNoFuel, listOf(alwaysZone, areaB)) { saturdayAfternoon }
        assertEquals(
            listOf(
                "Milan Area B: outside active hours (Mo-Fr 07:30-19:30; PH off)",
                "Ends in Always Zone — set emission class to check",
            ),
            combined.map { it.line },
        )
        assertEquals(listOf(EmissionZoneSeverity.Note, EmissionZoneSeverity.Check), combined.map { it.severity })

        // Alternative crossing only an out-of-hours zone is selectable when primary crosses a blocked zone.
        val yellowDeCar = VehicleProfile(kind = VehicleKind.Car, fuelOrPlug = "fuel:diesel", germanSticker = GermanSticker.Yellow)
        val toBerlin = routeOf(GeoPoint(52.45, 13.18), GeoPoint(52.517, 13.388))
        val blockedBerlin = evaluateRouteEmissionZones(toBerlin, yellowDeCar, bundledZones) { saturdayAfternoon }
        val outOfHoursAlt = evaluateRouteEmissionZones(toAreaB, yellowDeCar, listOf(areaB)) { saturdayAfternoon }
        assertEquals(1, selectPreferredCarRouteIndex(listOf(blockedBerlin, outOfHoursAlt)))

        // Motorhome without weight on a timed Crit'Air vp/pl zone out of hours gets muted Note.
        val frTimedCritAir =
            EmissionZoneStore.parse(
                "Z\tfr:timed-crit\tFR\tTimed Crit Zone\tlez\t\t\t\t\tcrit_air:vp=4,pl=2\t\t\tMo-Fr 07:00-20:00\t\t\t" +
                    "Test\t2026-12-31\t\tCars 4, >3.5t 2\n" +
                    "P\t2.2,48.7,2.5,48.95\t2.2,48.7;2.5,48.7;2.5,48.95;2.2,48.95;2.2,48.7\n",
            )
        val toParis = routeOf(GeoPoint(48.75, 2.25), GeoPoint(48.85, 2.35))
        val motorhomeNoWeightEuro5 =
            VehicleProfile(
                kind = VehicleKind.Motorhome,
                fuelOrPlug = "fuel:diesel",
                emissionClass = EmissionClass.Euro5,
            )
        val critWeightSat = evaluateRouteEmissionZones(toParis, motorhomeNoWeightEuro5, frTimedCritAir) { saturdayAfternoon }
        assertEquals(listOf("Timed Crit Zone: outside active hours (Mo-Fr 07:00-20:00)"), critWeightSat.map { it.line })
        assertEquals(listOf(EmissionZoneSeverity.Note), critWeightSat.map { it.severity })

        // Spanish DGT B without Euro class on a timed ES Euro 6 zone out of hours gets muted Note.
        val esTimedEuro =
            EmissionZoneStore.parse(
                "Z\tes:timed-euro\tES\tTimed ZBE\tlez\t\t6\t4\t\t\t\t\tMo-Fr 07:00-20:00\t\t\tTest\t2026-12-31\t\tDiesel Euro 6+\n" +
                    "P\t-3.8,40.3,-3.6,40.5\t-3.8,40.3;-3.6,40.3;-3.6,40.5;-3.8,40.5\n",
            )
        val toGetafe = routeOf(GeoPoint(40.25, -3.78), GeoPoint(40.308, -3.732))
        val dgtBNoEuro = VehicleProfile(kind = VehicleKind.Car, fuelOrPlug = "fuel:diesel", spanishDgtLabel = SpanishDgtLabel.B)
        val esSat = evaluateRouteEmissionZones(toGetafe, dgtBNoEuro, esTimedEuro) { saturdayAfternoon }
        assertEquals(listOf("Timed ZBE: outside active hours (Mo-Fr 07:00-20:00)"), esSat.map { it.line })
        assertEquals(listOf(EmissionZoneSeverity.Note), esSat.map { it.severity })

        // Car with Euro 4 and no fuel set on a timed zone out of hours gets muted Note.
        val deTimedEuro =
            EmissionZoneStore.parse(
                "Z\tde:timed-euro\tDE\tTimed Euro DE\tlez\t\t6\t5\t\t\t\t\tMo-Fr 07:00-20:00\t\t\tTest\t2026-12-31\t\tEuro 6d/5p\n" +
                    "P\t13.1,52.4,13.5,52.6\t13.1,52.4;13.5,52.4;13.5,52.6;13.1,52.6;13.1,52.4\n",
            )
        val euro4NoFuel = VehicleProfile(kind = VehicleKind.Car, emissionClass = EmissionClass.Euro4)
        val noFuelSat = evaluateRouteEmissionZones(toBerlin, euro4NoFuel, deTimedEuro) { saturdayAfternoon }
        assertEquals(listOf("Timed Euro DE: outside active hours (Mo-Fr 07:00-20:00)"), noFuelSat.map { it.line })
        assertEquals(listOf(EmissionZoneSeverity.Note), noFuelSat.map { it.severity })

        // Foreign-registered compliant car on a timed registered-city zone out of hours gets muted Note.
        val beTimed =
            EmissionZoneStore.parse(
                "Z\tbe:timed-brussels\tBE\tBrussels Timed\tlez\t\t4\t2\t\t\t\t\tMo-Fr 07:00-20:00\t\t\tTest\t2026-12-31\t\tEuro 4+\n" +
                    "P\t4.25,50.75,4.50,50.95\t4.25,50.75;4.50,50.75;4.50,50.95;4.25,50.95;4.25,50.75\n",
            )
        val toBrussels = routeOf(GeoPoint(50.70, 4.20), GeoPoint(50.85, 4.35))
        val foreignEuro6 =
            VehicleProfile(
                kind = VehicleKind.Car,
                fuelOrPlug = "fuel:diesel",
                emissionClass = EmissionClass.Euro6,
                registrationCountry = "DE",
            )
        val brusselsSat = evaluateRouteEmissionZones(toBrussels, foreignEuro6, beTimed) { saturdayAfternoon }
        assertEquals(listOf("Brussels: outside active hours (Mo-Fr 07:00-20:00)"), brusselsSat.map { it.line })
        assertEquals(listOf(EmissionZoneSeverity.Note), brusselsSat.map { it.severity })

        // Motorhome/Van without weight on a weight-gated timed zone out of hours gets muted Note on both route and map.
        val weightTimed =
            EmissionZoneStore.parse(
                "Z\tde:timed-weight\tDE\tTimed Weight Zone\tlez\t\t5\t\t\t\t3.5\t\tMo-Fr 07:00-20:00\t\t2026-12-26\t" +
                    "Test\t2026-12-31\t\tOver 3.5 t Euro 5\n" +
                    "P\t13.1,52.4,13.5,52.6\t13.1,52.4;13.5,52.4;13.5,52.6;13.1,52.6;13.1,52.4\n",
            )
        val motorhomeNoWeightEuro4 =
            VehicleProfile(
                kind = VehicleKind.Motorhome,
                fuelOrPlug = "fuel:diesel",
                emissionClass = EmissionClass.Euro4,
                weightTonnes = null,
            )
        val weightRouteSat = evaluateRouteEmissionZones(toBerlin, motorhomeNoWeightEuro4, weightTimed) { saturdayAfternoon }
        assertEquals(listOf("Timed Weight Zone: outside active hours (Mo-Fr 07:00-20:00)"), weightRouteSat.map { it.line })
        assertEquals(listOf(EmissionZoneSeverity.Note), weightRouteSat.map { it.severity })
        assertTrue(weightRouteSat.single().needsEmissionClassAction)
        val weightMapSat = requireNotNull(evaluateMapEmissionZone(weightTimed.single(), motorhomeNoWeightEuro4) { saturdayAfternoon })
        assertEquals(EmissionZoneMapCompliance.CheckOrNote, weightMapSat.compliance)
        assertEquals(EmissionZoneSeverity.Note, weightMapSat.detail.severity)
        assertTrue(weightMapSat.detail.outOfHours)
        assertTrue(weightMapSat.detail.needsEmissionClassAction)

        val weightRouteCrossingDate =
            evaluateRouteEmissionZones(
                Route(toBerlin.points, seconds = 7_200.0, meters = 20_000.0),
                motorhomeNoWeightEuro4,
                weightTimed,
            ) { LocalDateTime(2026, 12, 26, 23, 0) }
        assertEquals(listOf(EmissionZoneSeverity.Check), weightRouteCrossingDate.map { it.severity })
        assertTrue(
            weightRouteCrossingDate
                .single()
                .details
                .single()
                .outOfHours,
        )

        // Timed zone with unknownRule out of hours gets muted Note on both route and map.
        val unknownTimed =
            EmissionZoneStore.parse(
                "Z\tes:timed-unknown\tES\tTimed Unknown ZBE\tlez\tunknown\t\t\t\t\t\t\tMo-Fr 07:00-20:00\t\t\t" +
                    "Test\t2026-12-31\t\t\n" +
                    "P\t-3.8,40.3,-3.6,40.5\t-3.8,40.3;-3.6,40.3;-3.6,40.5;-3.8,40.5\n",
            )
        val unknownRouteSat = evaluateRouteEmissionZones(toGetafe, noClassNoFuel, unknownTimed) { saturdayAfternoon }
        assertEquals(listOf("Timed Unknown ZBE: outside active hours (Mo-Fr 07:00-20:00)"), unknownRouteSat.map { it.line })
        assertEquals(listOf(EmissionZoneSeverity.Note), unknownRouteSat.map { it.severity })
        val unknownMapSat = requireNotNull(evaluateMapEmissionZone(unknownTimed.single(), noClassNoFuel) { saturdayAfternoon })
        assertEquals(EmissionZoneMapCompliance.CheckOrNote, unknownMapSat.compliance)
        assertEquals(EmissionZoneSeverity.Note, unknownMapSat.detail.severity)
        assertTrue(unknownMapSat.detail.outOfHours)
    }

    @Test
    fun bundledSpainLondonUlezAndStuttgartInnerZoneMatchVerifiedRules() {
        val euro3Diesel = VehicleProfile(fuelOrPlug = "fuel:diesel", emissionClass = EmissionClass.Euro3)
        val euro5DieselGreen =
            VehicleProfile(
                kind = VehicleKind.Car,
                fuelOrPlug = "fuel:diesel",
                emissionClass = EmissionClass.Euro5,
                germanSticker = GermanSticker.Green,
            )
        val euro6Diesel = VehicleProfile(fuelOrPlug = "fuel:diesel", emissionClass = EmissionClass.Euro6)
        val euro6Petrol = VehicleProfile(fuelOrPlug = "fuel:octane_95", emissionClass = EmissionClass.Euro6)
        val electricCar = VehicleProfile(fuelOrPlug = "socket:type2_combo", emissionClass = null)

        // Spain: Madrid ZBE (outside Distrito Centro) blocks Euro 3 diesel and allows Euro 4 diesel.
        val toMadridOuter = routeOf(GeoPoint(40.55, -3.62), GeoPoint(40.453, -3.688))
        val madridBlocked = evaluateRouteEmissionZones(toMadridOuter, euro3Diesel, bundledZones) { weekdayMorning }
        assertTrue(
            madridBlocked.any { it.severity == EmissionZoneSeverity.Blocked && "Madrid" in it.line },
            "got=$madridBlocked",
        )
        assertEquals(emptyList(), evaluateRouteEmissionZones(toMadridOuter, euro4Diesel, bundledZones) { weekdayMorning })

        // Spain: Madrid Distrito Centro blocks DGT A, warns Check (garage parking) for DGT B/C, and allows EV (DGT 0).
        val toMadridCentro = routeOf(GeoPoint(40.30, -3.80), GeoPoint(40.4168, -3.7038))
        val centroEuro6 = evaluateRouteEmissionZones(toMadridCentro, euro6Petrol, bundledZones) { weekdayMorning }
        assertTrue(
            centroEuro6.any { w ->
                w.severity == EmissionZoneSeverity.Check &&
                    w.details.any { "public garages" in it.ruleText }
            },
            "got=$centroEuro6",
        )
        assertEquals(emptyList(), evaluateRouteEmissionZones(toMadridCentro, electricCar, bundledZones) { weekdayMorning })

        // Spain: Barcelona ZBE (Mo-Fr 07:00-20:00; PH off) checks Euro 3 diesel on weekdays and is outside hours on Saturday.
        val toBarcelona = routeOf(GeoPoint(41.32, 2.05), GeoPoint(41.387, 2.170))
        val bcnWeekday = evaluateRouteEmissionZones(toBarcelona, euro3Diesel, bundledZones) { weekdayMorning }
        assertTrue(
            bcnWeekday.any { it.severity == EmissionZoneSeverity.Check && "Barcelona" in it.line },
            "got=$bcnWeekday",
        )
        val bcnSat = evaluateRouteEmissionZones(toBarcelona, euro3Diesel, bundledZones) { saturdayAfternoon }
        assertTrue(
            bcnSat.any { it.severity == EmissionZoneSeverity.Note && "outside active hours" in it.line },
            "got=$bcnSat",
        )
        assertEquals(emptyList(), evaluateRouteEmissionZones(toBarcelona, euro4Diesel, bundledZones) { weekdayMorning })

        // Spain: Bilbao requires B garage parking in 2026 (allows Euro 6 petrol) and tightens to C+ in 2030.
        val toBilbao = routeOf(GeoPoint(43.24, -2.97), GeoPoint(43.263, -2.935))
        assertEquals(emptyList(), evaluateRouteEmissionZones(toBilbao, euro6Petrol, bundledZones) { weekdayMorning })
        val bilbao2026B = evaluateRouteEmissionZones(toBilbao, euro4Diesel, bundledZones) { weekdayMorning }
        assertTrue(
            bilbao2026B.any { it.severity == EmissionZoneSeverity.Check && "garage parking" in it.line },
            "got=$bilbao2026B",
        )
        val bilbao2030 =
            evaluateRouteEmissionZones(toBilbao, euro4Diesel, bundledZones) { LocalDateTime(2030, 1, 7, 10, 0) }
        assertTrue(
            bilbao2030.any { it.severity == EmissionZoneSeverity.Check && "Bilbao" in it.line },
            "got=$bilbao2030",
        )

        // Spain: unknown-rule ECO+ zone (Córdoba) preserves its DGT ECO/0 explanation text.
        val toCordoba = routeOf(GeoPoint(37.86, -4.81), GeoPoint(37.884, -4.779))
        val cordobaWarnings = evaluateRouteEmissionZones(toCordoba, euro6Diesel, bundledZones) { weekdayMorning }
        assertTrue(
            cordobaWarnings.any { w -> w.details.any { "ECO or 0" in it.ruleText } },
            "got=$cordobaWarnings",
        )

        // London ULEZ: covers Heathrow (outside Congestion Charge), charges Euro 4 diesel, allows Euro 6 diesel, off Dec 25.
        val toHeathrow = routeOf(GeoPoint(51.40, -0.55), GeoPoint(51.472, -0.490))
        val ulezEuro4 = evaluateRouteEmissionZones(toHeathrow, euro4Diesel, bundledZones) { weekdayMorning }
        assertEquals(
            listOf("Note:London ULEZ: charge applies (diesel below Euro 6 not allowed)"),
            ulezEuro4.map { "${it.severity}:${it.line}" },
        )
        assertEquals(emptyList(), evaluateRouteEmissionZones(toHeathrow, euro6Diesel, bundledZones) { weekdayMorning })
        val ulezXmas =
            evaluateRouteEmissionZones(toHeathrow, euro4Diesel, bundledZones) { LocalDateTime(2026, 12, 25, 14, 0) }
        assertTrue(ulezXmas.any { it.severity == EmissionZoneSeverity.Note && "outside active hours" in it.line })

        // Stuttgart inner zone: Euro 5 diesel with green sticker is Blocked in Talkessel, allowed in outer Vaihingen and Botnang.
        val toStuttgartMitte = routeOf(GeoPoint(48.68, 9.05), GeoPoint(48.778, 9.180))
        val stuttgartInnerBlocked =
            evaluateRouteEmissionZones(toStuttgartMitte, euro5DieselGreen, bundledZones) { weekdayMorning }
        assertEquals(
            listOf("Blocked:Stuttgart (inner zone): diesel below Euro 6 not allowed"),
            stuttgartInnerBlocked.map { "${it.severity}:${it.line}" },
        )
        val toVaihingen = routeOf(GeoPoint(48.70, 9.05), GeoPoint(48.730, 9.108))
        assertEquals(emptyList(), evaluateRouteEmissionZones(toVaihingen, euro5DieselGreen, bundledZones) { weekdayMorning })
        val inBotnang = routeOf(GeoPoint(48.775, 9.120), GeoPoint(48.778, 9.126))
        assertEquals(emptyList(), evaluateRouteEmissionZones(inBotnang, euro5DieselGreen, bundledZones) { weekdayMorning })

        // Lisbon zones are classified under PT (not ES), and every non-24/7 schedule parses cleanly.
        assertTrue(bundledZones.any { it.country == "PT" && "Zona 1" in it.name })
        for (zone in bundledZones) {
            val h = zone.hours.trim()
            if (h.isNotEmpty() && h != "24/7") {
                assertNotNull(OpeningSchedule.parse(h), "Unparseable hours '$h' on ${zone.id}")
            }
        }
    }

    @Test
    fun dgtZeroZoneDecidesByTheLabelNotTheEngine() {
        // Sóller lets in only the DGT 0 label: a petrol plug-in hybrid with a Euro class but no label set is a Check, not a ban.
        val toSoller = routeOf(GeoPoint(39.73, 2.68), GeoPoint(39.766, 2.715))
        val phevNoLabel = VehicleProfile(fuelOrPlug = "fuel:octane_95", emissionClass = EmissionClass.Euro6)
        val noLabel = evaluateRouteEmissionZones(toSoller, phevNoLabel, bundledZones) { weekdayMorning }
        assertEquals(listOf("Check:Check ZBE Sóller — DGT 0 label required"), noLabel.map { "${it.severity}:${it.line}" })
        assertTrue(
            noLabel
                .single()
                .details
                .single()
                .needsEmissionClassAction,
        )
        val ecoLabel =
            evaluateRouteEmissionZones(toSoller, phevNoLabel.copy(spanishDgtLabel = SpanishDgtLabel.Eco), bundledZones) { weekdayMorning }
        assertEquals(listOf("Blocked:ZBE Sóller: DGT 0 label required"), ecoLabel.map { "${it.severity}:${it.line}" })
        val zeroLabel = phevNoLabel.copy(spanishDgtLabel = SpanishDgtLabel.Zero)
        assertEquals(emptyList(), evaluateRouteEmissionZones(toSoller, zeroLabel, bundledZones) { weekdayMorning })
        assertEquals(emptyList(), evaluateRouteEmissionZones(toSoller, electricCar, bundledZones) { weekdayMorning })
    }

    @Test
    fun aSetDgtLabelDecidesAlsoForACarWithAPlug() {
        // A plug-in hybrid has a socket picked in My vehicle: its label, once set, decides in a 0-only and an ECO zone.
        val pluginHybrid = electricCar.copy(emissionClass = EmissionClass.Euro6)
        val toSoller = routeOf(GeoPoint(39.73, 2.68), GeoPoint(39.766, 2.715))
        val ecoInSoller =
            evaluateRouteEmissionZones(toSoller, pluginHybrid.copy(spanishDgtLabel = SpanishDgtLabel.Eco), bundledZones) {
                weekdayMorning
            }
        assertEquals(listOf("Blocked:ZBE Sóller: DGT 0 label required"), ecoInSoller.map { "${it.severity}:${it.line}" })
        val zeroInSoller =
            evaluateRouteEmissionZones(toSoller, pluginHybrid.copy(spanishDgtLabel = SpanishDgtLabel.Zero), bundledZones) {
                weekdayMorning
            }
        assertEquals(emptyList(), zeroInSoller)
        // No label set: a car with a plug holds the 0 label, so it enters.
        assertEquals(emptyList(), evaluateRouteEmissionZones(toSoller, pluginHybrid, bundledZones) { weekdayMorning })

        val toCordoba = routeOf(GeoPoint(37.86, -4.81), GeoPoint(37.884, -4.779))
        val cInCordoba =
            evaluateRouteEmissionZones(toCordoba, pluginHybrid.copy(spanishDgtLabel = SpanishDgtLabel.C), bundledZones) {
                weekdayMorning
            }
        assertTrue(cInCordoba.any { it.severity == EmissionZoneSeverity.Check && "Córdoba" in it.line }, "got=$cInCordoba")
        val ecoInCordoba =
            evaluateRouteEmissionZones(toCordoba, pluginHybrid.copy(spanishDgtLabel = SpanishDgtLabel.Eco), bundledZones) {
                weekdayMorning
            }
        assertTrue(ecoInCordoba.none { "Córdoba" in it.line }, "got=$ecoInCordoba")
        val noLabelInCordoba = evaluateRouteEmissionZones(toCordoba, pluginHybrid, bundledZones) { weekdayMorning }
        assertTrue(noLabelInCordoba.none { "Córdoba" in it.line }, "got=$noLabelInCordoba")

        // An ECO zone with full rules (none bundled today) judges the set label the same way.
        val ecoZone =
            EmissionZone(
                id = "es:test-eco",
                country = "ES",
                name = "ZBE Prueba",
                isToll = false,
                unknownRule = false,
                vanOnly = false,
                zeroEmissionOnly = false,
                chargeNonCompliantOnly = false,
                permitNonCompliantOnly = false,
                dieselMinEuro = null,
                petrolMinEuro = null,
                otherMinEuro = null,
                sticker = "es_dgt:ECO",
                weightMinTonnes = null,
                charge = "",
                hours = "24/7",
                validFrom = "",
                validTo = "",
                source = "Atlas ZBE + DGT",
                checkedDate = "2026-12-31",
                url = "https://example.org/zbe",
                ruleNote = "DGT ECO or 0 label required",
                polygons =
                    listOf(
                        BoundaryPolygon(
                            west = -3.0f,
                            south = 40.0f,
                            east = -2.0f,
                            north = 41.0f,
                            outer = BoundaryRing(floatArrayOf(-3.0f, 40.0f, -2.0f, 40.0f, -2.0f, 41.0f, -3.0f, 41.0f)),
                            holes = emptyList(),
                        ),
                    ),
                exemptions = emptyList(),
            )
        val intoEcoZone = routeOf(GeoPoint(39.9, -2.5), GeoPoint(40.5, -2.5))
        val cInEcoZone =
            evaluateRouteEmissionZones(intoEcoZone, pluginHybrid.copy(spanishDgtLabel = SpanishDgtLabel.C), listOf(ecoZone)) {
                weekdayMorning
            }
        assertEquals(listOf(EmissionZoneSeverity.Check), cInEcoZone.map { it.severity }, "got=$cInEcoZone")
        assertEquals(
            emptyList(),
            evaluateRouteEmissionZones(intoEcoZone, pluginHybrid, listOf(ecoZone)) { weekdayMorning },
        )

        // Full-rules ECO zone: explicit Spanish DGT None blocks a car with a plug just like combustion, and
        // outside active hours both None and C return a muted Note instead of Blocked/Check.
        val noneInEcoZone =
            evaluateRouteEmissionZones(intoEcoZone, pluginHybrid.copy(spanishDgtLabel = SpanishDgtLabel.None), listOf(ecoZone)) {
                weekdayMorning
            }
        assertEquals(listOf("Blocked:ZBE Prueba: DGT label needed"), noneInEcoZone.map { "${it.severity}:${it.line}" })
        val petrolNoneInEcoZone =
            evaluateRouteEmissionZones(
                intoEcoZone,
                VehicleProfile(fuelOrPlug = "fuel:octane_95", emissionClass = EmissionClass.Euro6, spanishDgtLabel = SpanishDgtLabel.None),
                listOf(ecoZone),
            ) { weekdayMorning }
        assertEquals(noneInEcoZone.map { "${it.severity}:${it.line}" }, petrolNoneInEcoZone.map { "${it.severity}:${it.line}" })

        val timedEcoZone =
            EmissionZone(
                id = ecoZone.id,
                country = ecoZone.country,
                name = ecoZone.name,
                isToll = ecoZone.isToll,
                unknownRule = ecoZone.unknownRule,
                vanOnly = ecoZone.vanOnly,
                zeroEmissionOnly = ecoZone.zeroEmissionOnly,
                chargeNonCompliantOnly = ecoZone.chargeNonCompliantOnly,
                permitNonCompliantOnly = ecoZone.permitNonCompliantOnly,
                dieselMinEuro = ecoZone.dieselMinEuro,
                petrolMinEuro = ecoZone.petrolMinEuro,
                otherMinEuro = ecoZone.otherMinEuro,
                sticker = ecoZone.sticker,
                weightMinTonnes = ecoZone.weightMinTonnes,
                charge = ecoZone.charge,
                hours = "Mo-Fr 07:00-20:00",
                validFrom = ecoZone.validFrom,
                validTo = ecoZone.validTo,
                source = ecoZone.source,
                checkedDate = ecoZone.checkedDate,
                url = ecoZone.url,
                ruleNote = ecoZone.ruleNote,
                polygons = ecoZone.polygons,
                exemptions = ecoZone.exemptions,
            )
        val ecoSatC =
            evaluateRouteEmissionZones(intoEcoZone, pluginHybrid.copy(spanishDgtLabel = SpanishDgtLabel.C), listOf(timedEcoZone)) {
                saturdayAfternoon
            }
        assertEquals(listOf("Note:ZBE Prueba: outside active hours (Mo-Fr 07:00-20:00)"), ecoSatC.map { "${it.severity}:${it.line}" })
        val ecoSatNone =
            evaluateRouteEmissionZones(intoEcoZone, pluginHybrid.copy(spanishDgtLabel = SpanishDgtLabel.None), listOf(timedEcoZone)) {
                saturdayAfternoon
            }
        assertEquals(listOf("Note:ZBE Prueba: outside active hours (Mo-Fr 07:00-20:00)"), ecoSatNone.map { "${it.severity}:${it.line}" })

        // Full-rules ECO zone with no DGT label set: a combustion car (even Euro 6) shows Check, and Note outside active hours.
        val petrolUnsetInEco =
            evaluateRouteEmissionZones(
                intoEcoZone,
                VehicleProfile(fuelOrPlug = "fuel:octane_95", emissionClass = EmissionClass.Euro6),
                listOf(ecoZone),
            ) { weekdayMorning }
        assertEquals(
            listOf("Check:Check ZBE Prueba — DGT ECO or 0 label required"),
            petrolUnsetInEco.map { "${it.severity}:${it.line}" },
        )
        assertTrue(petrolUnsetInEco.single().needsEmissionClassAction)
        val petrolUnsetSatInEco =
            evaluateRouteEmissionZones(
                intoEcoZone,
                VehicleProfile(fuelOrPlug = "fuel:octane_95", emissionClass = EmissionClass.Euro6),
                listOf(timedEcoZone),
            ) { saturdayAfternoon }
        assertEquals(
            listOf("Note:ZBE Prueba: outside active hours (Mo-Fr 07:00-20:00)"),
            petrolUnsetSatInEco.map { "${it.severity}:${it.line}" },
        )
    }

    @Test
    fun spanishDgtNoneBlocksUnknownEcoZonesAndSetLabelsApplyWithAPlug() {
        val pluginHybrid = electricCar.copy(emissionClass = EmissionClass.Euro6)
        val petrolEuro6 = VehicleProfile(fuelOrPlug = "fuel:octane_95", emissionClass = EmissionClass.Euro6)

        // Córdoba (es_dgt:ECO + flags=unknown): explicit None is Blocked for both combustion and plug-in vehicles
        // on route and map checks, while C stays Check and Eco/Zero enter.
        val toCordoba = routeOf(GeoPoint(37.86, -4.81), GeoPoint(37.892, -4.767))
        val cordobaZone = bundledZones.first { it.id == "es:14021-zbe-cordoba" }
        for (vehicle in listOf(petrolEuro6, pluginHybrid, electricCar)) {
            val noneProfile = vehicle.copy(spanishDgtLabel = SpanishDgtLabel.None)
            val routeWarns = evaluateRouteEmissionZones(toCordoba, noneProfile, bundledZones) { weekdayMorning }
            assertEquals(
                listOf("Blocked:ZBE Córdoba (calles A.CI.RE. del casco histórico): DGT label needed"),
                routeWarns.filter { "Córdoba" in it.line }.map { "${it.severity}:${it.line}" },
                "vehicle=$noneProfile got=$routeWarns",
            )
            assertEquals(
                EmissionZoneMapCompliance.Blocked,
                evaluateMapEmissionZone(cordobaZone, noneProfile) { weekdayMorning }?.compliance,
                "vehicle=$noneProfile",
            )
        }

        // Timed unknown ECO zone still degrades to Note outside active hours for explicit None.
        val timedUnknownEco =
            EmissionZoneStore.parse(
                "Z\tes:test-unknown-eco-timed\tES\tZBE Timed ECO\tlez\tunknown\t\t\t\tes_dgt:ECO\t\t\tMo-Fr 07:00-20:00\t\t\t" +
                    "Test\t2026-12-31\t\tDGT ECO or 0 label required\n" +
                    "P\t-3.8,40.3,-3.6,40.5\t-3.8,40.3;-3.6,40.3;-3.6,40.5;-3.8,40.5\n",
            )
        val toGetafe = routeOf(GeoPoint(40.25, -3.78), GeoPoint(40.308, -3.732))
        val timedSatNone =
            evaluateRouteEmissionZones(toGetafe, petrolEuro6.copy(spanishDgtLabel = SpanishDgtLabel.None), timedUnknownEco) {
                saturdayAfternoon
            }
        assertEquals(
            listOf("Note:ZBE Timed ECO: outside active hours (Mo-Fr 07:00-20:00)"),
            timedSatNone.map { "${it.severity}:${it.line}" },
        )

        // Unknown ECO zones that allow a local permit or public garage parking (Valladolid 2030 phase) stay Check for None.
        val toValladolid = routeOf(GeoPoint(41.640, -4.740), GeoPoint(41.653, -4.725))
        val valladolid2030 = LocalDateTime(2030, 2, 1, 10, 0)
        val valladolidNone =
            evaluateRouteEmissionZones(toValladolid, petrolEuro6.copy(spanishDgtLabel = SpanishDgtLabel.None), bundledZones) {
                valladolid2030
            }
        assertTrue(valladolidNone.isNotEmpty(), "Expected Valladolid warning in 2030")
        assertTrue(valladolidNone.none { it.severity == EmissionZoneSeverity.Blocked }, "got=$valladolidNone")
        assertTrue(valladolidNone.any { it.severity == EmissionZoneSeverity.Check && "Valladolid" in it.line }, "got=$valladolidNone")

        // Bundled es_dgt:B (Madrid) and es_dgt:C (Torremolinos 2026, San Fernando permit-only) honor explicit labels
        // even when a plug is selected in My vehicle, while an unset label still treats EV/PHEV as allowed.
        val toMadridCentro = routeOf(GeoPoint(40.30, -3.80), GeoPoint(40.4168, -3.7038))
        val toTorremolinos = routeOf(GeoPoint(36.615, -4.510), GeoPoint(36.626, -4.501))
        val madridParkZone = bundledZones.first { it.id == "es:28079-madrid-zbedpe-distrito-centro-park" }
        val madridNonePlug =
            evaluateRouteEmissionZones(toMadridCentro, pluginHybrid.copy(spanishDgtLabel = SpanishDgtLabel.None), bundledZones) {
                weekdayMorning
            }
        assertTrue(
            madridNonePlug.any { it.severity == EmissionZoneSeverity.Blocked && "Madrid" in it.line },
            "got=$madridNonePlug",
        )
        assertTrue(
            madridNonePlug.none { it.severity == EmissionZoneSeverity.Blocked && "garage parking" in it.line },
            "Madrid garage-parking companion zone must remain Check, got=$madridNonePlug",
        )
        assertTrue(
            madridNonePlug.any { it.severity == EmissionZoneSeverity.Check && "garage parking" in it.line },
            "got=$madridNonePlug",
        )
        val madridParkCompliance =
            evaluateMapEmissionZone(madridParkZone, pluginHybrid.copy(spanishDgtLabel = SpanishDgtLabel.None)) {
                weekdayMorning
            }?.compliance
        assertEquals(EmissionZoneMapCompliance.CheckOrNote, madridParkCompliance)
        assertEquals(emptyList(), evaluateRouteEmissionZones(toMadridCentro, pluginHybrid, bundledZones) { weekdayMorning })
        val madridCPlug =
            evaluateRouteEmissionZones(toMadridCentro, pluginHybrid.copy(spanishDgtLabel = SpanishDgtLabel.C), bundledZones) {
                weekdayMorning
            }
        assertTrue(madridCPlug.none { it.details.any { d -> d.zone.sticker == "es_dgt:B" } }, "got=$madridCPlug")
        assertTrue(
            madridCPlug.any {
                it.severity == EmissionZoneSeverity.Check &&
                    "public garages" in it.details.first().ruleText
            },
            "got=$madridCPlug",
        )

        val torremolinosNonePlug =
            evaluateRouteEmissionZones(toTorremolinos, electricCar.copy(spanishDgtLabel = SpanishDgtLabel.None), bundledZones) {
                weekdayMorning
            }
        assertEquals(
            listOf("Blocked:Torremolinos: DGT label needed"),
            torremolinosNonePlug.map { "${it.severity}:${it.line}" },
        )
        val torremolinosBPlug =
            evaluateRouteEmissionZones(toTorremolinos, pluginHybrid.copy(spanishDgtLabel = SpanishDgtLabel.B), bundledZones) {
                weekdayMorning
            }
        assertEquals(
            listOf("Check:Torremolinos: check DGT B rules"),
            torremolinosBPlug.map { "${it.severity}:${it.line}" },
        )
        assertEquals(emptyList(), evaluateRouteEmissionZones(toTorremolinos, pluginHybrid, bundledZones) { weekdayMorning })
        assertEquals(
            emptyList(),
            evaluateRouteEmissionZones(toTorremolinos, pluginHybrid.copy(spanishDgtLabel = SpanishDgtLabel.C), bundledZones) {
                weekdayMorning
            },
        )

        // Torremolinos phase #2 (active 2027-01-01+, es_dgt:ECO + unknown) blocks explicit None in 2027 and yields Check on
        // validity boundary transition across midnight 2026-12-31 -> 2027-01-01.
        val torremolinos2027None =
            evaluateRouteEmissionZones(
                toTorremolinos,
                petrolEuro6.copy(spanishDgtLabel = SpanishDgtLabel.None),
                bundledZones,
            ) { LocalDateTime(2027, 1, 7, 10, 0) }
        assertEquals(
            listOf("Blocked:Torremolinos: DGT label needed"),
            torremolinos2027None.map { "${it.severity}:${it.line}" },
        )
        val torremolinosTransition =
            evaluateRouteEmissionZones(
                Route(listOf(GeoPoint(36.615, -4.510), GeoPoint(36.626, -4.501)), seconds = 1_200.0, meters = 1_500.0),
                petrolEuro6.copy(spanishDgtLabel = SpanishDgtLabel.None),
                bundledZones,
            ) { LocalDateTime(2026, 12, 31, 23, 50) }
        assertTrue(
            torremolinosTransition.isNotEmpty() &&
                torremolinosTransition.all { it.severity == EmissionZoneSeverity.Check && "check rules for this drive" in it.line },
            "got=$torremolinosTransition",
        )

        // Cádiz and Barrio Obrero are in Atlas ZBE's warning phase (warnings, no fines): an explicit None
        // is a Check there, never a ban, so no automatic detour starts. Cádiz's ECO phase from
        // 2027-05-27 says `unknown` too; the build carries the warning phase on it as well.
        val toCadiz = routeOf(GeoPoint(36.56, -6.25), GeoPoint(36.5326, -6.2958))
        val cadizEcoPhase = bundledZones.first { it.id == "es:11012-zbe-cadiz#2" }
        val toBarrioObrero = routeOf(GeoPoint(37.22, -6.90), GeoPoint(37.2552, -6.9386))
        val barrioObrero = bundledZones.first { it.id == "es:21041-zbe-barrio-obrero" }
        val cadizEcoDay = LocalDateTime(2027, 5, 28, 10, 0)
        for (vehicle in listOf(petrolEuro6, pluginHybrid)) {
            val noneProfile = vehicle.copy(spanishDgtLabel = SpanishDgtLabel.None)
            for ((route, zone) in listOf(toCadiz to cadizEcoPhase, toBarrioObrero to barrioObrero)) {
                val warns = evaluateRouteEmissionZones(route, noneProfile, bundledZones) { cadizEcoDay }
                val zoneWarns = warns.filter { w -> w.details.any { it.zone.id == zone.id } }
                assertEquals(listOf(EmissionZoneSeverity.Check), zoneWarns.map { it.severity }, "zone=${zone.id} got=$warns")
                assertTrue(
                    "(warning phase)" in
                        zoneWarns
                            .single()
                            .details
                            .single()
                            .ruleText,
                    "got=$zoneWarns",
                )
                assertFalse(routeHasBlockedEmissionZone(warns), "zone=${zone.id} got=$warns")
                assertEquals(
                    EmissionZoneMapCompliance.CheckOrNote,
                    evaluateMapEmissionZone(zone, noneProfile) { cadizEcoDay }?.compliance,
                    "zone=${zone.id} vehicle=$noneProfile",
                )
            }
        }
        // Córdoba fines (no warning phase): None stays Blocked on that day too.
        assertEquals(
            EmissionZoneMapCompliance.Blocked,
            evaluateMapEmissionZone(cordobaZone, petrolEuro6.copy(spanishDgtLabel = SpanishDgtLabel.None)) { cadizEcoDay }?.compliance,
        )

        // Manlleu (weight_min_inclusive 12.0 t, es_dgt:ECO + unknown): blocks explicit None at 12.0 t, skips at 11.9 t.
        val toManlleu = routeOf(GeoPoint(41.99, 2.26), GeoPoint(42.005, 2.283))
        val van12tNone =
            VehicleProfile(
                kind = VehicleKind.Van,
                weightTonnes = 12.0,
                fuelOrPlug = "fuel:diesel",
                emissionClass = EmissionClass.Euro6,
                spanishDgtLabel = SpanishDgtLabel.None,
            )
        val manlleu12t = evaluateRouteEmissionZones(toManlleu, van12tNone, bundledZones) { weekdayMorning }
        assertEquals(
            listOf("Blocked:ZBE Manlleu: DGT label needed"),
            manlleu12t.map { "${it.severity}:${it.line}" },
        )
        assertEquals(
            emptyList(),
            evaluateRouteEmissionZones(toManlleu, van12tNone.copy(weightTonnes = 11.9), bundledZones) { weekdayMorning },
        )

        // Timed permit-only es_dgt:C zone (San Fernando): Check when active at night, Note outside active hours.
        val toSanFernando = routeOf(GeoPoint(36.44, -6.24), GeoPoint(36.465, -6.198))
        val sanFernandoActiveNight = LocalDateTime(2026, 12, 28, 22, 0)
        val sfNoneNight =
            evaluateRouteEmissionZones(toSanFernando, pluginHybrid.copy(spanishDgtLabel = SpanishDgtLabel.None), bundledZones) {
                sanFernandoActiveNight
            }
        assertTrue(sfNoneNight.any { it.severity == EmissionZoneSeverity.Check && "San Fernando" in it.line }, "got=$sfNoneNight")
        val sfBDay =
            evaluateRouteEmissionZones(toSanFernando, pluginHybrid.copy(spanishDgtLabel = SpanishDgtLabel.B), bundledZones) {
                weekdayMorning
            }
        assertTrue(
            sfBDay.isNotEmpty() &&
                sfBDay.all { it.severity == EmissionZoneSeverity.Note && "outside active hours" in it.line },
            "got=$sfBDay",
        )
    }

    @Test
    fun spanishOsmZonesStayWhereNoAtlasZoneIsInForce() {
        // Málaga's Atlas ZBE is suspended: the OSM zone stays and asks to check; Madrid's OSM copy is covered by Atlas and gone.
        val toMalaga = routeOf(GeoPoint(36.69, -4.47), GeoPoint(36.721, -4.421))
        val malaga = evaluateRouteEmissionZones(toMalaga, euro4Diesel, bundledZones) { weekdayMorning }
        assertTrue(malaga.any { it.severity == EmissionZoneSeverity.Check && "Málaga" in it.line }, "got=$malaga")
        assertTrue(bundledZones.none { it.id == "osm:r21645317" })
        assertTrue(bundledZones.any { it.id.startsWith("es:28079-madrid-madrid-zbe") })
    }

    @Test
    fun atlasWeightMinimumCountsItselfAndUlezStopsAtThreeAndAHalfTonnes() {
        fun zoneText(flags: String) =
            "Z\tes:test-heavy\tES\tZBE Heavy\tlez\t$flags\t4\t3\t\tes_dgt:B\t12.0\t\t24/7\t\t\tAtlas ZBE + DGT\t2026-12-31\t\t" +
                "12 t or more: DGT B or better\n" +
                "P\t-3.8,40.3,-3.6,40.5\t-3.8,40.3;-3.6,40.3;-3.6,40.5;-3.8,40.5\n"
        val toZone = routeOf(GeoPoint(40.25, -3.78), GeoPoint(40.40, -3.70))
        val truck12t =
            VehicleProfile(kind = VehicleKind.Van, weightTonnes = 12.0, fuelOrPlug = "fuel:diesel", emissionClass = EmissionClass.Euro3)
        val inclusive =
            evaluateRouteEmissionZones(toZone, truck12t, EmissionZoneStore.parse(zoneText("weight_min_inclusive"))) { weekdayMorning }
        assertTrue(inclusive.any { it.severity == EmissionZoneSeverity.Blocked }, "got=$inclusive")
        assertEquals(emptyList(), evaluateRouteEmissionZones(toZone, truck12t, EmissionZoneStore.parse(zoneText(""))) { weekdayMorning })

        // TfL: vans and specialist vehicles over 3.5 t do not pay the ULEZ charge (the London LEZ covers them).
        val toHeathrow = routeOf(GeoPoint(51.40, -0.55), GeoPoint(51.472, -0.490))
        val gbMotorhome =
            VehicleProfile(
                kind = VehicleKind.Motorhome,
                weightTonnes = 4.2,
                fuelOrPlug = "fuel:diesel",
                emissionClass = EmissionClass.Euro4,
                registrationCountry = "GB",
            )
        val heavy = evaluateRouteEmissionZones(toHeathrow, gbMotorhome, bundledZones) { weekdayMorning }
        assertTrue(heavy.none { "ULEZ" in it.line }, "got=$heavy")
        val light = evaluateRouteEmissionZones(toHeathrow, gbMotorhome.copy(weightTonnes = 3.5), bundledZones) { weekdayMorning }
        assertTrue(light.any { it.line == "London ULEZ: charge applies (diesel below Euro 6 not allowed)" }, "got=$light")
        val unknownWeight = evaluateRouteEmissionZones(toHeathrow, gbMotorhome.copy(weightTonnes = null), bundledZones) { weekdayMorning }
        assertTrue(
            unknownWeight.any { it.severity == EmissionZoneSeverity.Check && "ULEZ" in it.line && "weight" in it.line },
            "got=$unknownWeight",
        )
    }

    @Test
    fun spanishDgtLabelsLondonUlezRegistrationAndStuttgartInnerExemptionsIntegrateTogether() {
        // Spanish DGT labels without Euro class work across bundled es_dgt:* zones without falling back to PendingUnknownClass.
        val toMadridCentro = routeOf(GeoPoint(40.30, -3.80), GeoPoint(40.4168, -3.7038))
        val dgtEcoNoEuro = VehicleProfile(fuelOrPlug = "fuel:octane_95", spanishDgtLabel = SpanishDgtLabel.Eco)
        val dgtZeroNoEuro = VehicleProfile(fuelOrPlug = "fuel:octane_95", spanishDgtLabel = SpanishDgtLabel.Zero)
        val dgtCNoEuro = VehicleProfile(fuelOrPlug = "fuel:diesel", spanishDgtLabel = SpanishDgtLabel.C)
        val dgtBNoEuro = VehicleProfile(fuelOrPlug = "fuel:diesel", spanishDgtLabel = SpanishDgtLabel.B)
        assertEquals(emptyList(), evaluateRouteEmissionZones(toMadridCentro, dgtEcoNoEuro, bundledZones) { weekdayMorning })
        assertEquals(emptyList(), evaluateRouteEmissionZones(toMadridCentro, dgtZeroNoEuro, bundledZones) { weekdayMorning })
        val centroC = evaluateRouteEmissionZones(toMadridCentro, dgtCNoEuro, bundledZones) { weekdayMorning }
        assertTrue(centroC.none { "set emission class" in it.line }, "got=$centroC")
        assertTrue(centroC.any { w -> w.details.any { "public garages" in it.ruleText } }, "got=$centroC")

        // Getafe has ZBE Getafe (B+) and ZBE Getafe garage parking (C+): DGT B checks only the garage-parking rule.
        val toGetafe = routeOf(GeoPoint(40.25, -3.78), GeoPoint(40.308, -3.732))
        val getafeB = evaluateRouteEmissionZones(toGetafe, dgtBNoEuro, bundledZones) { weekdayMorning }
        assertEquals(listOf("Check:ZBE Getafe (garage parking): check DGT B rules"), getafeB.map { "${it.severity}:${it.line}" })

        // Sóller (DGT 0 label only) allows PHEV DGT 0 even with petrol fuel + Euro 6; DGT C stays blocked.
        val toSoller = routeOf(GeoPoint(39.73, 2.68), GeoPoint(39.766, 2.715))
        val phevDgtZero =
            VehicleProfile(
                fuelOrPlug = "fuel:octane_95",
                emissionClass = EmissionClass.Euro6,
                spanishDgtLabel = SpanishDgtLabel.Zero,
            )
        assertEquals(emptyList(), evaluateRouteEmissionZones(toSoller, phevDgtZero, bundledZones) { weekdayMorning })
        val petrolDgtC =
            VehicleProfile(
                fuelOrPlug = "fuel:octane_95",
                emissionClass = EmissionClass.Euro6,
                spanishDgtLabel = SpanishDgtLabel.C,
            )
        val sollerC = evaluateRouteEmissionZones(toSoller, petrolDgtC, bundledZones) { weekdayMorning }
        assertTrue(sollerC.any { it.severity == EmissionZoneSeverity.Blocked && "Sóller" in it.line }, "got=$sollerC")

        // Synthetic sticker-only es_dgt:C zone enforces DGT label even without Euro thresholds, with or without emissionClass.
        val esStickerOnly =
            EmissionZoneStore.parse(
                "Z\tes:test-dgt-c\tES\tZBE Sticker C\tlez\t\t\t\t\tes_dgt:C\t\t\t24/7\t\t\tTest\t2026-12-31\t\tDGT C+\n" +
                    "P\t-3.8,40.3,-3.6,40.5\t-3.8,40.3;-3.6,40.3;-3.6,40.5;-3.8,40.5\n",
            )
        assertEquals(emptyList(), evaluateRouteEmissionZones(toGetafe, dgtCNoEuro, esStickerOnly) { weekdayMorning })
        assertTrue(
            evaluateRouteEmissionZones(toGetafe, dgtBNoEuro, esStickerOnly) { weekdayMorning }
                .any { it.severity == EmissionZoneSeverity.Check && "DGT B" in it.line },
        )
        val euro6DieselDgtB =
            VehicleProfile(
                fuelOrPlug = "fuel:diesel",
                emissionClass = EmissionClass.Euro6,
                spanishDgtLabel = SpanishDgtLabel.B,
            )
        assertTrue(
            evaluateRouteEmissionZones(toGetafe, euro6DieselDgtB, esStickerOnly) { weekdayMorning }
                .any { it.severity == EmissionZoneSeverity.Check && "DGT B" in it.line },
        )
        // Euro 6 diesel with explicit DGT B in Getafe still checks Getafe garage parking (requires DGT C+),
        // and LPG Euro 3 with DGT ECO passes.
        val getafeEuro6B = evaluateRouteEmissionZones(toGetafe, euro6DieselDgtB, bundledZones) { weekdayMorning }
        assertEquals(listOf("Check:ZBE Getafe (garage parking): check DGT B rules"), getafeEuro6B.map { "${it.severity}:${it.line}" })
        val lpgEuro3Eco =
            VehicleProfile(
                fuelOrPlug = "fuel:lpg",
                emissionClass = EmissionClass.Euro3,
                spanishDgtLabel = SpanishDgtLabel.Eco,
            )
        assertEquals(emptyList(), evaluateRouteEmissionZones(toGetafe, lpgEuro3Eco, bundledZones) { weekdayMorning })

        // Timed Spanish es_dgt:C zone outside active hours emits Note (not Check) for DGT B.
        val toSanFernando = routeOf(GeoPoint(36.44, -6.24), GeoPoint(36.465, -6.198))
        val sanFernandoDaytime = evaluateRouteEmissionZones(toSanFernando, dgtBNoEuro, bundledZones) { weekdayMorning }
        assertTrue(
            sanFernandoDaytime.all { it.severity == EmissionZoneSeverity.Note && "outside active hours" in it.line } &&
                sanFernandoDaytime.isNotEmpty(),
            "got=$sanFernandoDaytime",
        )

        // London Wide ULEZ (gb:london-ulez) prompts foreign-plate registration for compliant DE Car unless registered, GB, or Dec 25 off.
        val toHeathrow = routeOf(GeoPoint(51.40, -0.55), GeoPoint(51.472, -0.490))
        val deEuro6Car =
            VehicleProfile(
                kind = VehicleKind.Car,
                fuelOrPlug = "fuel:diesel",
                emissionClass = EmissionClass.Euro6,
                registrationCountry = "DE",
            )
        val heathrowDe = evaluateRouteEmissionZones(toHeathrow, deEuro6Car, bundledZones) { weekdayMorning }
        assertEquals(listOf("Check:London ULEZ: foreign-plate registration needed"), heathrowDe.map { "${it.severity}:${it.line}" })
        val heathrowXmas = evaluateRouteEmissionZones(toHeathrow, deEuro6Car, bundledZones) { LocalDateTime(2026, 12, 25, 14, 0) }
        assertEquals(
            listOf("Note:London ULEZ: outside active hours (24/7; Dec 25 off)"),
            heathrowXmas.map { "${it.severity}:${it.line}" },
        )
        assertEquals(
            emptyList(),
            evaluateRouteEmissionZones(
                toHeathrow,
                deEuro6Car.copy(registrationCountry = "GB"),
                bundledZones,
            ) { LocalDateTime(2026, 12, 25, 14, 0) },
        )
        assertEquals(
            emptyList(),
            evaluateRouteEmissionZones(
                toHeathrow,
                deEuro6Car.copy(registeredZones = setOf(RegisteredCityZone.London)),
                bundledZones,
            ) { weekdayMorning },
        )
        assertEquals(
            emptyList(),
            evaluateRouteEmissionZones(toHeathrow, deEuro6Car.copy(registrationCountry = "GB"), bundledZones) { weekdayMorning },
        )

        // Stuttgart inner zone respects German H plate, Annex 3 exemption, and E plate without duplicating outer inner-zone note.
        val toStuttgartMitte = routeOf(GeoPoint(48.68, 9.05), GeoPoint(48.778, 9.180))
        val hPlateEuro5 =
            VehicleProfile(
                fuelOrPlug = "fuel:diesel",
                emissionClass = EmissionClass.Euro5,
                germanPlate = GermanPlate.Historic,
            )
        val stuttgartH = evaluateRouteEmissionZones(toStuttgartMitte, hPlateEuro5, bundledZones) { weekdayMorning }
        assertEquals(
            listOf("Check:Stuttgart (inner zone): check H plate exemption"),
            stuttgartH.map { "${it.severity}:${it.line}" },
        )
        val annex3Euro5 = VehicleProfile(fuelOrPlug = "fuel:diesel", emissionClass = EmissionClass.Euro5, germanAnnex3Exempt = true)
        val stuttgartAnnex3 = evaluateRouteEmissionZones(toStuttgartMitte, annex3Euro5, bundledZones) { weekdayMorning }
        assertEquals(
            listOf("Check:Stuttgart (inner zone): check Annex 3 exemption"),
            stuttgartAnnex3.map { "${it.severity}:${it.line}" },
        )
        val evEPlate = VehicleProfile(fuelOrPlug = "socket:type2_combo", registrationCountry = "DE", germanPlate = GermanPlate.Electric)
        assertEquals(emptyList(), evaluateRouteEmissionZones(toStuttgartMitte, evEPlate, bundledZones) { weekdayMorning })

        // Cut through-motorway inside London ULEZ (M25) triggers no warning.
        val m25Stretch = routeOf(GeoPoint(51.48860, -0.49607), GeoPoint(51.48760, -0.49677))
        assertEquals(
            emptyList(),
            evaluateRouteEmissionZones(
                m25Stretch,
                euro4Diesel,
                bundledZones.filter { it.id == "gb:london-ulez" },
            ) { weekdayMorning },
        )
    }
}
