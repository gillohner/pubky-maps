package to.pubky.maps.offline.regions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class RegionManifestTest {
    private fun problemOf(manifest: String): ManifestProblem = assertIs<ManifestReadResult.Invalid>(readTest(signedFile(manifest))).problem

    @Test
    fun readsASignedManifest() {
        val manifest = assertIs<ManifestReadResult.Valid>(readTest(signedFile(manifestJson()))).manifest
        assertEquals(Instant.parse("2026-12-13T18:56:05Z"), manifest.built)
        assertEquals("shortbread@1.1", manifest.schema)
        assertEquals(Instant.parse("2026-10-19T00:00:04Z"), manifest.mapData)
        assertEquals("boundaries-europe.geojson.gz", manifest.boundaries?.name)
        assertEquals(6, manifest.world?.maxZoom)
        assertEquals(
            34_000,
            manifest.world
                ?.files
                ?.get(RegionFileKind.Tiles)
                ?.size,
        )
        assertEquals(listOf("europe", "germany", "liechtenstein", "switzerland", "berlin", "bayern"), manifest.regions.map { it.id })
        val europe = manifest.regions.first()
        assertNull(europe.parent)
        assertTrue(!europe.downloadable)
        val liechtenstein = manifest.regions.first { it.id == "liechtenstein" }
        assertEquals("europe", liechtenstein.parent)
        assertEquals(9.47, liechtenstein.bounds.west)
        assertEquals(47.28, liechtenstein.bounds.north)
        assertEquals(4_000 + 400, liechtenstein.bytes)
        assertEquals("liechtenstein.osm-vector.pmtiles", liechtenstein.files.getValue(RegionFileKind.Tiles).name)
        assertEquals(sha(2), liechtenstein.files.getValue(RegionFileKind.Tiles).sha256)
        assertEquals(sha(102), liechtenstein.files.getValue(RegionFileKind.Landcover).sha256)
    }

    @Test
    fun refusesABadSignature() {
        val manifest = manifestJson()
        // Signed by another key.
        assertEquals(
            ManifestReadResult.Invalid(ManifestProblem.BadSignature),
            readTest(signedFile(manifest, key = TestSignatures.otherKey)),
        )
        // The manifest changed after it was signed: one byte of a size.
        val signature = TestSignatures.sign(manifest.encodeToByteArray())
        val changed = manifest.replace("\"size\":4000", "\"size\":4001")
        assertTrue(changed != manifest)
        assertEquals(ManifestReadResult.Invalid(ManifestProblem.BadSignature), readTest(signedFile(changed, signature = signature)))
        // A signature of the wrong length, and one that is not base64.
        assertEquals(
            ManifestReadResult.Invalid(ManifestProblem.BadSignature),
            readTest(signedFile(manifest, signature = signature.copyOf(63))),
        )
        val notBase64 = signedFile(manifest).decodeToString().replace(Regex("\"signature\":\"[^\"]*\""), "\"signature\":\"***\"")
        assertEquals(ManifestReadResult.Invalid(ManifestProblem.BadSignature), readTest(notBase64.encodeToByteArray()))
        // No trusted key at all.
        assertEquals(ManifestReadResult.Invalid(ManifestProblem.BadSignature), readTest(signedFile(manifest), keys = emptyList()))
    }

    @Test
    fun theSignatureCoversTheExactBytes() {
        // The same document with a space added parses the same but was not signed.
        val manifest = manifestJson()
        val signature = TestSignatures.sign(manifest.encodeToByteArray())
        assertEquals(
            ManifestReadResult.Invalid(ManifestProblem.BadSignature),
            readTest(signedFile(manifest.replaceFirst(",", ", "), signature = signature)),
        )
    }

    @Test
    fun refusesAnotherTypeOrNone() {
        assertEquals(ManifestProblem.WrongType, problemOf(manifestJson(type = "pubky-maps-update")))
        assertEquals(ManifestProblem.WrongType, problemOf(manifestJson(type = null)))
    }

    @Test
    fun refusesAManifestThatCouldPassAsAnUpdateFeed() {
        // Correctly signed and typed, but with an update feed's names: the feed's reader ignores unknown names.
        for (name in listOf("app", "channel", "versionCode", "versionName", "minSdk", "apk", "feed", "published")) {
            assertEquals(ManifestProblem.WrongType, problemOf(manifestJson(extraTop = "\"$name\":1,")), name)
        }
    }

    @Test
    fun refusesAnUnknownFormat() {
        assertEquals(ManifestProblem.UnknownFormat, problemOf(manifestJson(format = 2)))
        assertEquals(ManifestProblem.UnknownFormat, problemOf(manifestJson().replace("\"format\":1,", "")))
    }

    @Test
    fun ignoresNamesItDoesNotKnow() {
        val regions =
            listOf(
                regionJson("europe", "Europe", null, files = false, extra = ",\"population\":746000000"),
                // A kind of file a later pipeline adds, and a name inside a file.
                """{"id":"malta","name":"Malta","parent":"europe","bbox":[14.1,35.7,14.6,36.1],"iso":"MT","files":{""" +
                    """"tiles":{"url":"https://packs.example/malta.osm-vector.pmtiles","size":10,"sha256":"${sha(1)}","etag":"x"},""" +
                    """"terrain":${fileJson("malta.terrain.pmtiles")},"search":${fileJson("malta.search.db", 77, sha(8))}}}""",
            ).joinToString(",")
        val manifest =
            assertIs<ManifestReadResult.Valid>(
                readTest(signedFile(manifestJson(extraTop = "\"notes\":{\"a\":[1,2]},\"later\":true,", regions = regions))),
            ).manifest
        val malta = manifest.regions.last()
        assertEquals(setOf(RegionFileKind.Tiles, RegionFileKind.Search), malta.files.keys)
        assertEquals(87, malta.bytes)
    }

    @Test
    fun readsOverturePlacesFileKindWhenListed() {
        val regions =
            listOf(
                regionJson("europe", "Europe", null, files = false),
                """{"id":"switzerland","name":"Switzerland","parent":"europe","bbox":[5.9,45.8,10.5,47.8],"files":{""" +
                    """"tiles":${fileJson("ch.openmaptiles.pmtiles", 300, sha(1))},""" +
                    """"search":${fileJson("ch.search.db", 130, sha(2))},""" +
                    """"overture":${fileJson("ch.overture.db", 60, sha(3))}}}""",
            ).joinToString(",")
        val manifest = assertIs<ManifestReadResult.Valid>(readTest(signedFile(manifestJson(regions = regions)))).manifest
        val ch = manifest.regions.last()
        assertEquals(setOf(RegionFileKind.Tiles, RegionFileKind.Search, RegionFileKind.Overture), ch.files.keys)
        assertEquals("ch.overture.db", ch.files.getValue(RegionFileKind.Overture).name)
        assertEquals(490L, ch.bytes)
    }

    @Test
    fun readsTransitFileKindWhenListed() {
        val regions =
            listOf(
                regionJson("europe", "Europe", null, files = false),
                """{"id":"switzerland","name":"Switzerland","parent":"europe","bbox":[5.9,45.8,10.5,47.8],"files":{""" +
                    """"tiles":${fileJson("ch.openmaptiles.pmtiles", 300, sha(1))},""" +
                    """"transit":${fileJson("ch.transit.pmtiles", 90, sha(4))}}}""",
            ).joinToString(",")
        val manifest = assertIs<ManifestReadResult.Valid>(readTest(signedFile(manifestJson(regions = regions)))).manifest
        val ch = manifest.regions.last()
        assertEquals(setOf(RegionFileKind.Tiles, RegionFileKind.Transit), ch.files.keys)
        val transit = ch.files.getValue(RegionFileKind.Transit)
        assertEquals("ch.transit.pmtiles", transit.name)
        val pack = RegionTree(manifest).packOf(ch, external = false)
        assertEquals("ch.transit.pmtiles", pack.file(RegionFileKind.Transit)?.name)
        assertEquals(390L, ch.bytes)
    }

    @Test
    fun readsAPlanetilerBuildWithSourcesByKindAndADateForEachRegion() {
        // The shape of the pipeline's OpenMapTiles builds: sources by kind of file, the world its own.
        val manifest =
            """{"format":1,"type":"$MANIFEST_TYPE","built":"2026-12-13T21:40:00Z",""" +
                """"sources":{"tiles":{"schema":"openmaptiles@3.16.0","tool":"planetiler@0.11.2",""" +
                """"inputs":{"natural-earth":{"files":22}}},""" +
                """"boundaries":{"release":"2026-12-13"}},""" +
                """"world":{"maxzoom":6,"sources":{"tiles":{"schema":"shortbread@1.1","data":"2026-10-19T00:00:04Z"}},""" +
                """"files":{"tiles":${fileJson("world.osm-vector.pmtiles", 34_000)}}},""" +
                """"regions":[${regionJson("europe", "Europe", null, files = false)},""" +
                """{"id":"switzerland","name":"Switzerland","parent":"europe","bbox":[5.95,45.81,10.49,47.81],""" +
                """"data":"2026-12-12T21:21:21Z","extract":{"size":553340901,"sha256":"${sha(7)}"},""" +
                """"files":{"tiles":${fileJson("switzerland.openmaptiles.pmtiles", 348_605_906, sha(8))}}}]}"""
        val read = assertIs<ManifestReadResult.Valid>(readTest(signedFile(manifest))).manifest
        assertEquals("openmaptiles@3.16.0", read.schema)
        assertNull(read.mapData)
        assertEquals("shortbread@1.1", read.world?.schema)
        val switzerland = read.regions.last()
        assertEquals(Instant.parse("2026-12-12T21:21:21Z"), switzerland.mapData)
        assertEquals(setOf(RegionFileKind.Tiles), switzerland.files.keys)
        val tree = RegionTree(read)
        val pack = tree.packOf(switzerland, external = false)
        assertEquals("openmaptiles@3.16.0", pack.schema)
        assertEquals(Instant.parse("2026-12-12T21:21:21Z").toEpochMilliseconds(), pack.mapData)
        val world = tree.worldPack()!!
        assertEquals("shortbread@1.1", world.schema)
        assertEquals(Instant.parse("2026-10-19T00:00:04Z").toEpochMilliseconds(), world.mapData)
        assertEquals("December 2026", monthOf(pack))
    }

    @Test
    fun readsAManifestWithoutWorldSourcesOrBoundaries() {
        val bare = """{"format":1,"type":"$MANIFEST_TYPE","built":"2026-12-13T00:00:00Z","regions":[${regionJson(
            "europe",
            "Europe",
            null,
            files = false,
        )}]}"""
        val manifest = assertIs<ManifestReadResult.Valid>(readTest(signedFile(bare))).manifest
        assertNull(manifest.world)
        assertNull(manifest.schema)
        assertNull(manifest.boundaries)
    }

    @Test
    fun aNameIsOneLineOfText() {
        val regions =
            listOf(
                regionJson("europe", "Europe", null, files = false),
                regionJson("sorlandet", "Sørlandet<br />(Southern Norway)", "europe"),
            ).joinToString(",")
        val manifest = assertIs<ManifestReadResult.Valid>(readTest(signedFile(manifestJson(regions = regions)))).manifest
        assertEquals("Sørlandet (Southern Norway)", manifest.regions.last().name)
    }

    @Test
    fun refusesWhatItCannotUse() {
        fun withRegions(vararg regions: String) = manifestJson(regions = regions.joinToString(","))
        val europe = regionJson("europe", "Europe", null, files = false)
        val cases =
            mapOf(
                "no built" to manifestJson().replace("\"built\":\"2026-12-13T18:56:05Z\",", ""),
                "built is no time" to manifestJson(built = "yesterday"),
                "no regions" to manifestJson().replace(Regex("\"regions\":\\[.*]"), "\"regions\":7"),
                "a part before its parent" to withRegions(regionJson("berlin", "Berlin", "germany"), europe),
                "a parent that is not there" to withRegions(europe, regionJson("berlin", "Berlin", "germany")),
                "an id twice" to withRegions(europe, regionJson("a", "A", "europe"), regionJson("a", "A again", "europe", seed = 9)),
                "a file name twice" to
                    withRegions(europe, regionJson("a", "A", "europe"), regionJson("b", "B", "europe").replace("b.osm", "a.osm")),
                "a region with files and parts" to withRegions(europe, regionJson("a", "A", "europe"), regionJson("b", "B", "a", seed = 9)),
                "a box with three numbers" to withRegions(europe, regionJson("a", "A", "europe", bbox = "[1,2,3]")),
                "a box outside the world" to withRegions(europe, regionJson("a", "A", "europe", bbox = "[1,2,300,4]")),
                "a box turned round" to withRegions(europe, regionJson("a", "A", "europe", bbox = "[9,47,8,48]")),
                "an empty name" to withRegions(europe, regionJson("a", " ", "europe")),
                "plain http" to manifestJson().replace("https://packs.example/2026-12-13/berlin.osm", "http://packs.example/berlin.osm"),
                "another scheme" to manifestJson().replace("https://packs.example/2026-12-13/berlin.osm", "file:///data/berlin.osm"),
                "a size of zero" to withRegions(europe, regionJson("a", "A", "europe", size = 0)),
                "a file of 2 GiB" to withRegions(europe, regionJson("a", "A", "europe", size = MAX_REGION_FILE_BYTES)),
                "a short hash" to manifestJson().replace(sha(4), "abc"),
                "an upper-case hash" to manifestJson().replace(sha(4), sha(4).uppercase().replace('0', 'A')),
                "a file name that leaves the folder" to manifestJson().replace("/berlin.osm-vector.pmtiles", "/..%2Fberlin.pmtiles"),
                "a hidden file name" to manifestJson().replace("/berlin.osm-vector.pmtiles", "/.berlin"),
                "the app's own list's name" to manifestJson().replace("/berlin.osm-vector.pmtiles", "/regions.json"),
                "a part's name" to manifestJson().replace("/berlin.osm-vector.pmtiles", "/bayern.osm-vector.pmtiles.part"),
                "an address with a query" to manifestJson().replace("berlin.osm-vector.pmtiles", "berlin.pmtiles?x=1"),
                "files without the map" to
                    withRegions(
                        europe,
                        """{"id":"a","name":"A","parent":"europe","bbox":[1,2,3,4],"files":{"landcover":${fileJson("a.lc")}}}""",
                    ),
                "a world pack without the map" to manifestJson(world = """{"maxzoom":6,"files":{}}"""),
                "a world pack without its zoom" to manifestJson(world = """{"files":{"tiles":${fileJson("w.pmtiles")}}}"""),
            )
        for ((what, manifest) in cases) assertEquals(ManifestProblem.Damaged, problemOf(manifest), what)
    }

    @Test
    fun refusesWhatIsNotASignedFile() {
        for (file in listOf("", "not json", "[]", """{"signature":"AAAA"}""", """{"manifest":7,"signature":"AAAA"}""")) {
            assertEquals(ManifestReadResult.Invalid(ManifestProblem.Unreadable), readTest(file.encodeToByteArray()), file)
        }
        // Signed, but the string is not a JSON object.
        assertEquals(ManifestReadResult.Invalid(ManifestProblem.Unreadable), readTest(signedFile("[1]")))
        // Larger than any manifest: not even parsed.
        assertEquals(
            ManifestReadResult.Invalid(ManifestProblem.Unreadable),
            readTest(ByteArray(MAX_MANIFEST_BYTES + 1) { ' '.code.toByte() }),
        )
    }

    @Test
    fun takesAddressesOnThePhoneOnlyWhenAllowed() {
        val local = manifestJson().replace("https://packs.example/2026-12-13/", "http://127.0.0.1:8765/")
        assertEquals(ManifestProblem.Damaged, problemOf(local))
        assertIs<ManifestReadResult.Valid>(readTest(signedFile(local), allowLocalHttp = true))
        val elsewhere = manifestJson().replace("https://packs.example/2026-12-13/", "http://192.168.1.2:8765/")
        assertIs<ManifestReadResult.Invalid>(readTest(signedFile(elsewhere), allowLocalHttp = true))
    }
}
