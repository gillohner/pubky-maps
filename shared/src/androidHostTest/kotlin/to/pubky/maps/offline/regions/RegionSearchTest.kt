package to.pubky.maps.offline.regions

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okio.Path
import okio.Path.Companion.toOkioPath
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.OfflinePlaceSearch
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.KeptPlaceDetails
import to.pubky.maps.place.MotorhomeKind
import to.pubky.maps.place.MotorhomePlace
import to.pubky.maps.place.OfflineLocality
import to.pubky.maps.place.TimedBitcoin
import to.pubky.maps.place.TimedBitcoinPlaces
import to.pubky.maps.place.TimedMotorhome
import to.pubky.maps.place.TimedMotorhomePlaces
import to.pubky.maps.place.TimedVegan
import to.pubky.maps.place.TimedVeganPlaces
import to.pubky.maps.place.TimedWheelchair
import to.pubky.maps.place.TimedWheelchairPlaces
import to.pubky.maps.place.Vegan
import to.pubky.maps.place.VeganPlace
import to.pubky.maps.place.Wheelchair
import to.pubky.maps.place.WheelchairPlace
import to.pubky.maps.place.osmBitcoinPlace
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.SearchArea
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours

/**
 * The search files of the regions on the phone: which are opened and closed as regions come, change
 * and go, what they answer together, and how they share the answer with the custom areas
 * ([OfflineSources]). The files are copies of the pipeline's made-up region.
 */
class RegionSearchTest {
    private val dir: File = Files.createTempDirectory("region-search").toFile()
    private val phone = MutableStateFlow(RegionsState(loaded = true))
    private val readers = ArrayList<JdbcSqliteReader>()
    private val took = ArrayList<Pair<Long, Int>>()

    /** The file names whose storage is out of the phone. */
    private val out = HashSet<String>()

    private val regions =
        RegionSearch(
            phone = phone,
            pathOf = { _, file -> File(dir, file.name).toOkioPath().takeUnless { file.name in out } },
            open = { path: Path -> JdbcSqliteReader(path).also { readers += it } },
            lock =
                object : Lock {
                    override fun <T> withLock(block: () -> T): T = synchronized(this, block)
                },
            io = Dispatchers.Unconfined,
            searched = { millis, places -> took += millis to places },
        )

    @AfterTest
    fun cleanUp() {
        readers.forEach { runCatching { it.close() } }
        dir.deleteRecursively()
    }

    private val seldwyla =
        SearchArea(
            GeoPoint(47.0005, 8.0005),
            zoom = 15.0,
            halfDiagonalMeters = 1_500.0,
            view = GeoBox(west = 7.985, south = 46.99, east = 8.02, north = 47.012),
        )

    private fun node(id: Long) = OsmId(OsmType.Node, id)

    /** A region on the phone with a copy of the made-up search file (or [content] in its place), of data time [mapData]. */
    private fun region(
        id: String,
        sha256: String = "a".repeat(64),
        mapData: Long? = 1_000,
        search: Boolean = true,
        content: ByteArray? = null,
    ): RegionPack {
        val files = ArrayList<PackFile>()
        files += PackFile("tiles", "$id.openmaptiles.pmtiles", "https://example.org/$id.openmaptiles.pmtiles", 10, "b".repeat(64))
        if (search) {
            val name = "$id.search.db"
            if (content !=
                null
            ) {
                File(dir, name).writeBytes(content)
            } else {
                File(SELDWYLA.toString()).copyTo(File(dir, name), overwrite = true)
            }
            files += PackFile("search", name, "https://example.org/$name", File(dir, name).length(), sha256)
        }
        return RegionPack(id, id, emptyList(), 7.9, 46.9, 8.2, 47.1, files, built = 500, mapData = mapData, schema = "openmaptiles@3.16.0")
    }

    private fun search(query: String) = runBlocking { regions.search(query, seldwyla) }

    @Test
    fun withoutARegionOrWithoutItsSearchFileNothingAnswers() {
        assertNull(search("stubli"))
        phone.value = RegionsState(loaded = true, installed = listOf(region("old", search = false)))
        assertNull(search("stubli"), "a region of a build without search files")
        assertNull(regions.detailsOf(node(10)))
        assertNull(regions.localityOf(null, GeoPoint(47.0013, 8.0011), null))
        assertNull(regions.located(GeoPoint(47.0013, 8.0011), null))
        assertEquals(emptyList(), readers)
        assertEquals(emptyList(), took)
    }

    @Test
    fun aRegionAnswersSearchDetailsAndDistrictAndTown() {
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla", mapData = 1_700_000_000_000)))
        assertEquals(listOf(node(10), node(19)), search("stubli")?.map { it.osm })
        val details = regions.detailsOf(node(10))
        assertEquals("Mo-Fr 07:00-18:30; Sa 08:00-16:00", details?.facts?.get("opening_hours"))
        assertEquals(1_700_000_000_000, details?.fetchedAt, "the details are as old as the region's map data")
        assertNull(regions.detailsOf(node(999)))
        assertEquals("Altstadt, Seldwyla", regions.localityOf(null, GeoPoint(47.0013, 8.0011), null))
        assertEquals(1, readers.size, "the file is opened once and kept open")
        assertEquals(emptyList(), search("  "))
        assertEquals(listOf(2), took.map { it.second }, "each search of the regions is timed, with what it found")
    }

    @Test
    fun aRegionWithoutADataTimeDatesItsDetailsByItsBuild() {
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla", mapData = null)))
        assertEquals(500, regions.detailsOf(node(10))?.fetchedAt)
    }

    @Test
    fun aStreetAndANumberFindTheHouses() {
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla")))
        val all = search("Bahnhofstrasse 12").orEmpty()
        val found = all.filter { it.house }
        assertEquals(listOf("Bahnhofstrasse 12", "Bahnhofstrasse 12"), found.map { it.name })
        assertEquals(listOf("8999 Seldwyla", "8998 Unterwil"), found.map { it.address })
        // In view, the house named as typed first, then its street and the café at that address; the other town's house after them.
        assertEquals(listOf("Bahnhofstrasse 12", "Bahnhofstrasse", "Café Zürcher Stübli", "Bahnhofstrasse 12"), all.map { it.name })
        assertEquals("Bahnhofstrasse 12, 8999 Seldwyla", all[2].address)
        // The street alone lists the street, a number alone nothing.
        assertEquals(listOf("Bahnhofstrasse", "Bahnhofstrasse"), search("bahnhofstrasse")?.map { it.name })
        assertEquals(emptyList(), search("12"))
        // The address of a named place (the inn) is a house of its own, with no element, and the inn comes with it.
        assertEquals(listOf("Kirchgasse 3", "Gasthaus Krone"), search("kirchgasse 3")?.map { it.name })
        assertEquals(listOf(null, OsmId(OsmType.Way, 100)), search("kirchgasse 3")?.map { it.osm })
    }

    @Test
    fun aDeletedRegionIsClosedAndNoLongerAnswers() {
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla")))
        assertEquals(2, search("stubli")?.size)
        phone.value = RegionsState(loaded = true)
        assertNull(search("stubli"))
        assertTrue(readers.single().closed)
    }

    @Test
    fun aDeletedRegionsFileIsClosedWithoutWaitingForASearch() {
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla"), region("other")))
        assertEquals(2, search("stubli")?.size)
        regions.closeGone()
        assertEquals(listOf(false, false), readers.map { it.closed }, "nothing left: nothing is closed")
        val deleted =
            phone.value.installed
                .last()
                .id
        phone.value = RegionsState(loaded = true, installed = phone.value.installed.dropLast(1))
        regions.closeGone()
        assertEquals(1, readers.count { it.closed }, "the file of $deleted, and only it")
        assertEquals(2, readers.size, "closing opens nothing")
        assertEquals(2, search("stubli")?.size)
    }

    @Test
    fun anUpdatedFileIsOpenedAgain() {
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla", sha256 = "a".repeat(64))))
        assertEquals(2, search("stubli")?.size)
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla", sha256 = "c".repeat(64))))
        assertEquals(2, search("stubli")?.size)
        assertEquals(listOf(true, false), readers.map { it.closed }, "the replaced file is closed, the new one open")
        // A change of the region's other files leaves the search file open.
        val pack = phone.value.installed.single()
        phone.value =
            RegionsState(
                loaded = true,
                installed =
                    listOf(
                        pack.copy(
                            files =
                                pack.files.map {
                                    if (it.kind ==
                                        "tiles"
                                    ) {
                                        it.copy(sha256 = "d".repeat(64))
                                    } else {
                                        it
                                    }
                                },
                        ),
                    ),
            )
        assertEquals(2, search("stubli")?.size)
        assertEquals(2, readers.size)
    }

    @Test
    fun aFileThatIsNoSearchFileIsLeftOutAndNotTriedAgainUntilItChanges() {
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla", content = "not a database".toByteArray())))
        assertNull(search("stubli"))
        assertNull(search("stubli"))
        assertNull(regions.detailsOf(node(10)))
        assertEquals(1, readers.size + if (readers.isEmpty()) 1 else 0, "opened at most once")
        val tries = readers.size
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla", sha256 = "e".repeat(64))))
        assertEquals(2, search("stubli")?.size, "the file an update brought is read")
        assertEquals(tries + 1, readers.size)
    }

    @Test
    fun aRegionWhoseStorageIsOutOfThePhoneIsLeftOut() {
        out += "card.search.db"
        phone.value = RegionsState(loaded = true, installed = listOf(region("card"), region("seldwyla")))
        assertEquals(2, search("stubli")?.size)
        assertEquals(1, readers.size)
        // The card is back in the phone: its region answers again, without a restart.
        out.clear()
        assertEquals(2, search("stubli")?.size)
        assertEquals(2, readers.size)
    }

    @Test
    fun aRegionWhoseOnlyFileIsOutIsTriedAgainAtTheNextQuestion() {
        out += "card.search.db"
        phone.value = RegionsState(loaded = true, installed = listOf(region("card")))
        assertNull(search("stubli"))
        assertNull(regions.detailsOf(node(10)))
        out.clear()
        assertEquals(2, search("stubli")?.size)
        assertEquals(1_000, regions.detailsOf(node(10))?.fetchedAt)
    }

    @Test
    fun aFileThatCannotBeOpenedIsLeftAloneForAWhile() {
        var tries = 0

        fun failing(retryAfter: Duration) =
            RegionSearch(
                phone = phone,
                pathOf = { _, file -> File(dir, file.name).toOkioPath() },
                open = {
                    tries++
                    throw IOException("The card does not answer")
                },
                lock =
                    object : Lock {
                        override fun <T> withLock(block: () -> T): T = synchronized(this, block)
                    },
                io = Dispatchers.Unconfined,
                retryAfter = retryAfter,
            )
        phone.value = RegionsState(loaded = true, installed = listOf(region("card")))
        // A list of results asks for each row's details: one try, not one a row.
        val patient = failing(retryAfter = 1.hours)
        assertNull(runBlocking { patient.search("stubli", seldwyla) })
        assertNull(patient.detailsOf(node(10)))
        assertNull(patient.detailsOf(node(19)))
        assertEquals(1, tries)
        val eager = failing(retryAfter = Duration.ZERO)
        assertNull(eager.detailsOf(node(10)))
        assertNull(eager.detailsOf(node(10)))
        assertEquals(3, tries)
    }

    @Test
    fun aDiskThatFailsWhileTheFileIsReadIsTriedAgainNotTakenForAnotherFormat() {
        val opened = ArrayList<JdbcSqliteReader>()

        fun flaky(retryAfter: Duration) =
            RegionSearch(
                phone = phone,
                pathOf = { _, file -> File(dir, file.name).toOkioPath() },
                // The card answers the open and fails the first statement, the first time only.
                open = { path: Path -> JdbcSqliteReader(path).also { if (opened.isEmpty()) it.failing = 1 }.also { opened += it } },
                lock =
                    object : Lock {
                        override fun <T> withLock(block: () -> T): T = synchronized(this, block)
                    },
                io = Dispatchers.Unconfined,
                retryAfter = retryAfter,
            )
        phone.value = RegionsState(loaded = true, installed = listOf(region("card")))
        val regions = flaky(retryAfter = Duration.ZERO)
        assertNull(runBlocking { regions.search("stubli", seldwyla) }, "the disk failed")
        assertTrue(opened.single().closed, "the file that could not be read is closed")
        assertEquals(2, runBlocking { regions.search("stubli", seldwyla) }?.size, "the next question reads it")
        assertEquals(2, opened.size)
        opened.forEach { runCatching { it.close() } }
    }

    @Test
    fun theRegionsAnswerAlsoWhenTheAreasIndexCannotBeRead() {
        val broken =
            object : OfflinePlaceSearch {
                override suspend fun search(
                    query: String,
                    area: SearchArea,
                ): List<OfflinePlace>? = throw IOException("The areas' index cannot be read")
            }
        val both =
            OfflineSources(
                regions,
                broken,
                areaDetails = KeptPlaceDetails { null },
                areaLocalities =
                    OfflineLocality {
                        _,
                        _,
                        _,
                        ->
                        null
                    },
            )
        // No region on the phone: nothing can answer, and the failure is the caller's to show.
        assertTrue(runCatching { runBlocking { both.search("stubli", seldwyla) } }.exceptionOrNull() is IOException)
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla")))
        assertEquals(listOf(node(10), node(19)), runBlocking { both.search("stubli", seldwyla) }?.map { it.osm })
    }

    @Test
    fun aHouseNumberOfTheSameWordTwiceIsFound() {
        val crowded = crowdedSeldwyla(File(dir, "crowded.db")).readBytes()
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla", content = crowded)))
        assertEquals(listOf("Kirchgasse Hinterwil 1.1"), search("Kirchgasse Hinterwil 1.1")?.map { it.name })
    }

    @Test
    fun twoRegionsAnswerAsOneAndAnElementOfBothIsListedOnce() {
        phone.value = RegionsState(loaded = true, installed = listOf(region("west", mapData = 2_000), region("east", mapData = 3_000)))
        assertEquals(listOf(node(10), node(19)), search("stubli")?.map { it.osm })
        // Each region hands in its houses, the café and the street: what both have is listed once.
        assertEquals(
            listOf("Bahnhofstrasse 12", "Bahnhofstrasse", "Café Zürcher Stübli", "Bahnhofstrasse 12"),
            search("bahnhofstrasse 12")?.map { it.name },
        )
        assertEquals(3_000, regions.detailsOf(node(10))?.fetchedAt, "the details of the region with the newest data")
        assertEquals(2, readers.size)
    }

    // Regions and custom areas together

    private var areaPlaces: List<OfflinePlace>? = null
    private var areaDetails: KeptDetails? = null
    private var areaWheelchair: List<TimedWheelchair> = emptyList()
    private var areaBitcoin: List<TimedBitcoin> = emptyList()
    private var areaVegan: List<TimedVegan> = emptyList()
    private var areaMotorhome: List<TimedMotorhome> = emptyList()
    private var areaLocality: String? = "From the area's labels"
    private val sources =
        OfflineSources(
            regions = regions,
            areas =
                object : OfflinePlaceSearch {
                    override suspend fun search(
                        query: String,
                        area: SearchArea,
                    ) = areaPlaces

                    override suspend fun searchCategory(
                        tags: List<OsmTag>,
                        area: SearchArea,
                        requiredFacts: Map<String, Set<String>>,
                    ) = areaPlaces?.filter { p -> tags.any { it.key == p.key && it.value == p.value } }
                },
            areaDetails = KeptPlaceDetails { areaDetails },
            areaLocalities = OfflineLocality { _, _, _ -> areaLocality },
            areaWheelchair =
                object : TimedWheelchairPlaces {
                    override fun timedWheelchairIn(box: GeoBox) = areaWheelchair
                },
            areaBitcoin =
                object : TimedBitcoinPlaces {
                    override fun timedBitcoinIn(box: GeoBox) = areaBitcoin
                },
            areaVegan =
                object : TimedVeganPlaces {
                    override fun timedVeganIn(box: GeoBox) = areaVegan
                },
            areaMotorhome =
                object : TimedMotorhomePlaces {
                    override fun timedMotorhomeIn(box: GeoBox) = areaMotorhome
                },
        )

    private fun both(query: String) = runBlocking { sources.search(query, seldwyla) }

    @Test
    fun withoutARegionTheAreasAnswerAsBefore() {
        assertNull(both("stubli"))
        val area = listOf(OfflinePlace("Stübli", node(10), "amenity", "cafe", "Café", GeoPoint(47.0012, 8.0012)))
        areaPlaces = area
        assertSame(area, both("stubli"))
        areaDetails = KeptDetails(mapOf("phone" to "1"), fetchedAt = 5)
        assertEquals(areaDetails, sources.detailsOf(node(10)))
        assertEquals("From the area's labels", sources.localityOf(null, GeoPoint(47.0013, 8.0011), null))
    }

    @Test
    fun withoutAnAreaTheRegionsAnswer() {
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla")))
        assertEquals(listOf(node(10), node(19)), both("stubli")?.map { it.osm })
    }

    @Test
    fun aSearchOnlyTheAreasAnswerIsTheirs() {
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla")))
        areaPlaces =
            listOf(OfflinePlace("Berliner Dom", node(900), "amenity", "place_of_worship", "Place of worship", GeoPoint(52.519, 13.401)))
        assertEquals(listOf(node(10), node(19), node(900)), both("stubli")?.map { it.osm }, "the region's cafés and what the area hands in")
        assertEquals(listOf(node(900)), both("xyzzy")?.map { it.osm })
    }

    @Test
    fun aPlaceOfBothIsTheRegionsAndAnAreasOtherPlacesStay() {
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla")))
        areaPlaces =
            listOf(
                // The same café as the area's tiles have it: no address, the town alone.
                OfflinePlace("Café Zürcher Stübli", node(10), "amenity", "cafe", "Café", GeoPoint(47.0012, 8.0012), "Seldwyla"),
                // A place only the area has (it lies beyond the region, or is newer than its data).
                OfflinePlace("Stübli am See", node(700), "amenity", "cafe", "Café", GeoPoint(47.0009, 8.0009)),
                OfflinePlace("Stübli Fern", node(701), "amenity", "cafe", "Café", GeoPoint(47.3, 8.5)),
            )
        val found = both("stubli").orEmpty()
        assertEquals(listOf(node(700), node(10), node(19), node(701)), found.map { it.osm }, "in view first, each part nearest first")
        val cafe = found.first { it.osm == node(10) }
        assertEquals("Bahnhofstrasse 12, 8999 Seldwyla", cafe.address, "the region's row, with its address")
        assertEquals("Altstadt, Seldwyla", cafe.locality)
    }

    @Test
    fun anAreasStreetGivesWayToTheRegionsStreetOfItsNameNearby() {
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla")))
        areaPlaces =
            listOf(
                // The tiles' piece of the street the region has as way 111, 300 m from its point.
                OfflinePlace("Bahnhofstrasse", null, "highway", "residential", "Street", GeoPoint(47.0030, 8.0030)),
                // A street of the name in a town the region does not reach.
                OfflinePlace("Bahnhofstrasse", null, "highway", "residential", "Street", GeoPoint(47.3, 8.5)),
            )
        val found = both("bahnhofstrasse").orEmpty()
        assertEquals(listOf(OsmId(OsmType.Way, 111), OsmId(OsmType.Way, 113), null), found.map { it.osm })
        assertEquals(GeoPoint(47.3, 8.5), found.last().point)
    }

    @Test
    fun aPlaceNamedAsTypedComesFirstInItsPart() {
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla")))
        areaPlaces = listOf(OfflinePlace("Stübli", node(702), "amenity", "cafe", "Café", GeoPoint(47.011, 8.019)))
        assertEquals(listOf(node(702), node(10), node(19)), both("Stübli")?.map { it.osm }, "the exact name before the nearer café")
    }

    @Test
    fun ofTwoSetsOfDetailsTheOnesFetchedLastShow() {
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla", mapData = 1_000)))
        areaDetails = KeptDetails(mapOf("opening_hours" to "Mo-Su 00:00-24:00"), fetchedAt = 2_000)
        assertEquals("Mo-Su 00:00-24:00", sources.detailsOf(node(10))?.facts?.get("opening_hours"), "the area's Overpass answer is newer")
        areaDetails = KeptDetails(mapOf("opening_hours" to "Mo-Su 00:00-24:00"), fetchedAt = 900)
        assertEquals(
            "Mo-Fr 07:00-18:30; Sa 08:00-16:00",
            sources.detailsOf(node(10))?.facts?.get("opening_hours"),
            "the region's data is newer",
        )
        assertEquals(900, sources.detailsOf(node(999))?.fetchedAt, "an element only the area has")
        areaDetails = null
        assertEquals(1_000, sources.detailsOf(node(10))?.fetchedAt, "an element only the region has")
        assertNull(sources.detailsOf(node(999)))
    }

    @Test
    fun aRegionNamesDistrictAndTownWhereItHasPlacesAndAnAreaElsewhere() {
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla")))
        assertEquals("Altstadt, Seldwyla", sources.localityOf(null, GeoPoint(47.0013, 8.0011), null))
        assertNull(
            sources.localityOf(node(1), GeoPoint(47.0, 8.0), "Seldwyla"),
            "the region's answer also when it is none: a town's own page",
        )
        assertEquals("From the area's labels", sources.localityOf(null, GeoPoint(47.3, 8.5), null))
        // Inside the box of the region's places, but with none of them within 500 m: a neighbour
        // country under a country's box. The custom area there names its own.
        assertEquals("From the area's labels", sources.localityOf(null, GeoPoint(47.035, 8.07), null))
    }

    @Test
    fun wheelchairPlacesInViewMergeRegionsAndAreasByNewestFetch() {
        val box = seldwyla.view!!
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla", mapData = 1_000)))
        val fromRegions = regions.wheelchairIn(box).associateBy { it.osm }
        assertEquals(setOf(node(10), OsmId(OsmType.Way, 100), OsmId(OsmType.Relation, 200)), fromRegions.keys)
        assertEquals(Wheelchair.Yes, fromRegions[node(10)]?.access)

        val extra = WheelchairPlace(node(999), 47.001, 8.001, "Extra", Wheelchair.No)
        // Newer area overrides node(10), suppresses way(100) when it has no wheelchair tag, and adds extra.
        areaWheelchair =
            listOf(
                TimedWheelchair(node(10), WheelchairPlace(node(10), 47.0012, 8.0012, "Café Zürcher Stübli", Wheelchair.No), 2_000L),
                TimedWheelchair(OsmId(OsmType.Way, 100), null, 2_000L),
                TimedWheelchair(extra.osm, extra, 2_000L),
            )
        val mergedNewArea = sources.wheelchairIn(box).associateBy { it.osm }
        assertEquals(Wheelchair.No, mergedNewArea[node(10)]?.access)
        assertNull(mergedNewArea[OsmId(OsmType.Way, 100)], "newer area without wheelchair suppresses older region")
        assertEquals(Wheelchair.No, mergedNewArea[node(999)]?.access)

        // Older area yields to the region's newer map data for node(10) and way(100), while area-only places stay.
        // Node(13) (Bäckerei Weiß) has details in the region without wheelchair, so the newer region suppresses it too.
        areaWheelchair =
            listOf(
                TimedWheelchair(node(10), WheelchairPlace(node(10), 47.0012, 8.0012, "Café Zürcher Stübli", Wheelchair.No), 500L),
                TimedWheelchair(OsmId(OsmType.Way, 100), null, 500L),
                TimedWheelchair(node(13), WheelchairPlace(node(13), 47.0011, 8.0011, "Bäckerei Weiß", Wheelchair.Yes), 500L),
                TimedWheelchair(extra.osm, extra, 500L),
            )
        val mergedNewRegion = sources.wheelchairIn(box).associateBy { it.osm }
        assertEquals(Wheelchair.Yes, mergedNewRegion[node(10)]?.access)
        assertEquals(Wheelchair.Limited, mergedNewRegion[OsmId(OsmType.Way, 100)]?.access)
        assertNull(mergedNewRegion[node(13)], "newer region details without wheelchair suppress older area")
        assertEquals(Wheelchair.No, mergedNewRegion[node(999)]?.access)
    }

    @Test
    fun bitcoinPlacesInViewMergeRegionsAndAreasByNewestFetch() {
        val box = seldwyla.view!!
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla", mapData = 1_000)))
        val fromRegions = regions.bitcoinIn(box).associateBy { it.osmId }
        assertEquals(setOf(node(10)), fromRegions.keys)

        val extra = osmBitcoinPlace(node(999), 47.001, 8.001, "Extra XBT")
        // Newer area drops bitcoin from node(10) and adds extra.
        areaBitcoin =
            listOf(
                TimedBitcoin(node(10), null, 2_000L),
                TimedBitcoin(node(999), extra, 2_000L),
            )
        val mergedNewArea = sources.bitcoinIn(box).associateBy { it.osmId }
        assertNull(mergedNewArea[node(10)], "newer area without bitcoin tags suppresses older region")
        assertEquals("Extra XBT", mergedNewArea[node(999)]?.name)

        // Older area yields to the region's newer map data for node(10) and way(100), while area-only places stay.
        areaBitcoin =
            listOf(
                TimedBitcoin(node(10), null, 500L),
                TimedBitcoin(OsmId(OsmType.Way, 100), osmBitcoinPlace(OsmId(OsmType.Way, 100), 47.001, 8.001, "Gasthaus Krone"), 500L),
                TimedBitcoin(node(999), extra, 500L),
            )
        val mergedNewRegion = sources.bitcoinIn(box).associateBy { it.osmId }
        assertEquals("Café Zürcher Stübli", mergedNewRegion[node(10)]?.name)
        assertNull(mergedNewRegion[OsmId(OsmType.Way, 100)], "newer region details without bitcoin suppress older area")
        assertEquals("Extra XBT", mergedNewRegion[node(999)]?.name)
    }

    @Test
    fun veganPlacesInViewMergeRegionsAndAreasByNewestFetch() {
        val box = seldwyla.view!!
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla", mapData = 1_000)))
        val extra = VeganPlace(node(999), 47.001, 8.001, "Extra Vegan", Vegan.Only)
        areaVegan =
            listOf(
                TimedVegan(node(10), VeganPlace(node(10), 47.0012, 8.0012, "Café Zürcher Stübli", Vegan.Yes), 500L),
                TimedVegan(node(999), extra, 500L),
            )
        val mergedNewRegion = sources.veganIn(box).associateBy { it.osm }
        assertNull(mergedNewRegion[node(10)], "newer region details without diet:vegan suppress older area")
        assertEquals(Vegan.Only, mergedNewRegion[node(999)]?.vegan)
    }

    @Test
    fun newerRegionSuppressesOlderRegionWhenDetailsDropLayerTags() {
        val box = seldwyla.view!!
        val newer = region("seldwyla-new", sha256 = "b".repeat(64), mapData = 2_000)
        // Drop wheelchair, payment:lightning, and diet:vegan from node(10) in the newer region's details.
        java.sql.DriverManager.getConnection("jdbc:sqlite:${File(dir, "seldwyla-new.search.db").path}").use { db ->
            db.createStatement().use { st ->
                st.executeUpdate(
                    "UPDATE details SET facts = '{\"opening_hours\":\"Mo-Fr 07:00-18:30\"}' WHERE osm_type = 0 AND osm_id = 10",
                )
            }
        }
        val older = region("seldwyla-old", sha256 = "a".repeat(64), mapData = 1_000)
        java.sql.DriverManager.getConnection("jdbc:sqlite:${File(dir, "seldwyla-old.search.db").path}").use { db ->
            db.createStatement().use { st ->
                st.executeUpdate(
                    "UPDATE details SET facts = '{\"wheelchair\":\"yes\",\"payment:lightning\":\"yes\",\"diet:vegan\":\"only\"}' " +
                        "WHERE osm_type = 0 AND osm_id = 10",
                )
            }
        }
        phone.value = RegionsState(loaded = true, installed = listOf(older, newer))
        assertNull(regions.wheelchairIn(box).firstOrNull { it.osm == node(10) })
        assertNull(regions.bitcoinIn(box).firstOrNull { it.osmId == node(10) })
        assertNull(regions.veganIn(box).firstOrNull { it.osm == node(10) })
    }

    @Test
    fun veganPlacesInViewMergeAreasByNewestFetch() {
        val box = seldwyla.view!!
        val extra = VeganPlace(node(999), 47.001, 8.001, "Extra Vegan", Vegan.Only)
        areaVegan =
            listOf(
                TimedVegan(node(999), extra, 1_000L),
                TimedVegan(node(999), null, 2_000L),
                TimedVegan(node(1000), VeganPlace(node(1000), 47.001, 8.001, "Kept Vegan", Vegan.Yes), 2_000L),
            )
        val merged = sources.veganIn(box).associateBy { it.osm }
        assertNull(merged[node(999)], "newer fetch without diet:vegan suppresses older one")
        assertEquals(Vegan.Yes, merged[node(1000)]?.vegan)
    }

    @Test
    fun searchCategoryMergesRegionsAndCustomAreas() {
        phone.value = RegionsState(loaded = true, installed = listOf(region("seldwyla")))
        areaPlaces =
            listOf(
                OfflinePlace("Café Zürcher Stübli", node(10), "amenity", "cafe", "Café", GeoPoint(47.0012, 8.0012), "Seldwyla"),
                OfflinePlace("Area Only Cafe", node(705), "amenity", "cafe", "Café", GeoPoint(47.0008, 8.0008)),
            )
        val found = runBlocking { sources.searchCategory(listOf(OsmTag("amenity", "cafe")), seldwyla) }.orEmpty()
        assertEquals(listOf(node(705), node(10), node(19)), found.map { it.osm })
        assertEquals(
            "Bahnhofstrasse 12, 8999 Seldwyla",
            found.first { it.osm == node(10) }.address,
        )
    }

    @Test
    fun motorhomePlacesInViewMergeAreasByNewestFetch() {
        val box = seldwyla.view!!
        val oldSite = MotorhomePlace(node(998), 47.001, 8.001, "Old Aire", MotorhomeKind.CaravanSite)
        val newSite =
            MotorhomePlace(
                node(998),
                47.001,
                8.001,
                "Updated Aire",
                MotorhomeKind.CaravanSite,
                facts = mapOf("tourism" to "caravan_site", "fee" to "no"),
            )
        areaMotorhome =
            listOf(
                TimedMotorhome(node(998), oldSite, 1_000L),
                TimedMotorhome(node(998), newSite, 2_000L),
                TimedMotorhome(node(997), MotorhomePlace(node(997), 47.002, 8.002, null, MotorhomeKind.WaterPoint), 2_000L),
            )
        val merged = sources.motorhomeIn(box).associateBy { it.osm }
        assertEquals("Updated Aire", merged[node(998)]?.name)
        assertEquals("no", merged[node(998)]?.facts?.get("fee"))
        assertEquals(MotorhomeKind.WaterPoint, merged[node(997)]?.kind)
    }
}
