package to.pubky.maps.map

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okio.FileSystem
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SatelliteOverlayTest {
    private val libertyLayers = recordedStyleLayers("liberty")
    private val darkLayers = recordedStyleLayers("dark")
    private val colorfulLayers = recordedStyleLayers("colorful")
    private val colorfulDarkLayers = recordedStyleLayers("colorful-dark")

    @Test
    fun anchorSitsAboveFillsAndBuildingsAndBelowVisibleOverlayAcrossSchemasAndThemes() {
        assertEquals("tunnel_motorway_link_casing", satelliteAnchorOf(libertyLayers))
        assertEquals("water_name", satelliteAnchorOf(darkLayers))
        assertEquals("tunnel-street-track:outline", satelliteAnchorOf(colorfulLayers))
        assertEquals("tunnel-street-track:outline", satelliteAnchorOf(colorfulDarkLayers))

        // Offline region styles start with world-ocean and world-water fills before world-boundaries.
        val regionDark =
            listOf(
                StyleLayerRef(null, null, "background", "background"),
                StyleLayerRef("world", "ocean", "world-ocean", "fill"),
                StyleLayerRef("world", "water_polygons", "world-water", "fill"),
                StyleLayerRef("world", "boundaries", "world-boundaries", "line"),
            ) + darkLayers.drop(1)
        assertEquals("world-boundaries", satelliteAnchorOf(regionDark))
    }

    @Test
    fun anchorSkipsAppAddedLayersAndSlotPlaceholders() {
        val withApp =
            listOf(
                StyleLayerRef("s", "l", "pubky-base-poi-r1", "symbol"),
                StyleLayerRef(null, null, "layers-satellite", "raster"),
                StyleLayerRef(null, null, "slot-below-fills", "background"),
                StyleLayerRef(null, null, "user-location", "circle"),
            ) + darkLayers
        assertEquals("water_name", satelliteAnchorOf(withApp))
    }

    @Test
    fun anchorAndEditsSkipEveryRealAppLayerId() {
        val realAppLayers =
            listOf(
                StyleLayerRef(null, null, USER_LOCATION_LAYER_ID, "circle"),
                StyleLayerRef(null, null, LINKED_PLACE_LAYER_ID, "circle"),
                StyleLayerRef(null, null, SAVED_PLACES_LAYER_ID, "symbol"),
                StyleLayerRef(null, null, PUBKY_PLACES_DOTS_LAYER_ID, "circle"),
                StyleLayerRef(null, null, "${PUBKY_PLACES_BADGE_LAYER_PREFIX}cafe", "symbol"),
                StyleLayerRef(null, null, PUBKY_CLUSTERS_LAYER_ID, "symbol"),
                StyleLayerRef("s", "l", "${APP_LAYER_PREFIX}base-poi-r1", "symbol"),
                StyleLayerRef("s", "l", "${APP_LAYER_PREFIX}pois-near-0-own", "symbol"),
                StyleLayerRef("s", "l", "${APP_LAYER_PREFIX}outdoor-0-water", "symbol"),
                StyleLayerRef(null, null, "${APP_LAYER_PREFIX}wheelchair-dots-yes", "circle"),
                StyleLayerRef(null, null, "${APP_LAYER_PREFIX}wheelchair-yes", "symbol"),
                StyleLayerRef(null, null, "${APP_LAYER_PREFIX}vegan-dots-only", "circle"),
                StyleLayerRef(null, null, "${APP_LAYER_PREFIX}vegan-only", "symbol"),
                StyleLayerRef(null, null, "${APP_LAYER_PREFIX}foraging-heat-peak", "fill"),
                StyleLayerRef(null, null, "${APP_LAYER_PREFIX}foraging-badge-peak", "symbol"),
                StyleLayerRef(null, null, BITCOIN_DOTS_LAYER_ID, "circle"),
                StyleLayerRef(null, null, BITCOIN_PLACES_LAYER_ID, "symbol"),
                StyleLayerRef(null, null, BITCOIN_CLUSTERS_LAYER_ID, "symbol"),
                StyleLayerRef(null, null, BITCOIN_OSM_DOTS_LAYER_ID, "circle"),
                StyleLayerRef(null, null, BITCOIN_OSM_LAYER_ID, "symbol"),
                StyleLayerRef(null, null, TRACK_CASING_LAYER_ID, "line"),
                StyleLayerRef(null, null, TRACK_LAYER_ID, "line"),
                StyleLayerRef(null, null, TRACK_MARK_LAYER_ID, "circle"),
                StyleLayerRef(null, null, TRACK_WAYPOINTS_LAYER_ID, "symbol"),
                StyleLayerRef(null, null, ROUTE_CASING_LAYER_ID, "line"),
                StyleLayerRef(null, null, ROUTE_LAYER_ID, "line"),
                StyleLayerRef(null, null, ROUTE_STEP_LAYER_ID, "circle"),
                StyleLayerRef(null, null, ROUTE_START_LAYER_ID, "circle"),
                StyleLayerRef(null, null, "${ROUTE_STOP_LAYER_PREFIX}1", "symbol"),
                StyleLayerRef("p", "grid", "${STREET_PHOTOS_LAYER_PREFIX}grid", "circle"),
                StyleLayerRef("p", "sequences", "${STREET_PHOTOS_LAYER_PREFIX}sequences", "line"),
                StyleLayerRef("p", "pictures", "${STREET_PHOTOS_LAYER_PREFIX}panoramas", "circle"),
                StyleLayerRef("p", "pictures", "${STREET_PHOTOS_LAYER_PREFIX}pictures", "symbol"),
                StyleLayerRef("s", "l", "${CATEGORY_LAYER_PREFIX}0", "symbol"),
                StyleLayerRef(null, null, SEARCH_OVERTURE_LAYER_ID, "symbol"),
                StyleLayerRef(null, null, "${SEARCH_RESULTS_LAYER_PREFIX}cafe", "symbol"),
                StyleLayerRef(null, null, SEARCH_SELECTED_LAYER_ID, "symbol"),
                StyleLayerRef(null, null, SEARCH_SELECTED_RING_LAYER_ID, "circle"),
                StyleLayerRef(null, null, "${TILE_LAYER_PREFIX}terrain", "hillshade"),
                StyleLayerRef(null, null, "${TILE_LAYER_PREFIX}satellite", "raster"),
                StyleLayerRef(null, null, "${TILE_LAYER_PREFIX}transit", "raster"),
                StyleLayerRef(null, null, "${CONDITION_LAYER_PREFIX}ok", "circle"),
                StyleLayerRef(null, null, "${CONDITION_LAYER_PREFIX}problem", "circle"),
                StyleLayerRef(null, null, HAZARD_LAYER_ID, "circle"),
            )
        for (layer in realAppLayers) {
            assertTrue(isAppMapLayer(layer.id), "expected app layer to be skipped: ${layer.id}")
        }
        assertEquals("water_name", satelliteAnchorOf(realAppLayers + darkLayers))
        val edits =
            satelliteLayerEdits(
                realAppLayers.map { SatelliteLayerSpec(it.id, it.type, it.sourceLayer) } + specsFor("dark"),
            ).associateBy { it.id }
        for (layer in realAppLayers) {
            assertNull(edits[layer.id], "expected no Satellite edit for app layer ${layer.id}")
        }
    }

    @Test
    fun fillsBuildingsLandcoverWaterwaysPiersAndOnewaysAreHiddenOnBothSchemasAndThemes() {
        for (name in listOf("liberty", "dark", "colorful", "colorful-dark")) {
            val specs = specsFor(name)
            val edits = satelliteLayerEdits(specs).associateBy { it.id }

            // Background becomes dark canvas; VersaTiles slot placeholders stay untouched.
            assertEquals(JsonPrimitive("#0C0C0C"), edits.getValue("background").paint["background-color"], name)
            for (slot in specs.filter { it.id.startsWith("slot-") }) {
                assertNull(edits[slot.id], "$name ${slot.id} should stay untouched")
            }

            // Every fill, fill-extrusion, and base raster (natural_earth) is hidden.
            for (layer in specs.filter { it.type in setOf("fill", "fill-extrusion", "raster") }) {
                assertEquals(JsonPrimitive("none"), edits.getValue(layer.id).layout["visibility"], "$name ${layer.id}")
            }

            // Waterways, parks, aeroways, piers, dams, ferries, aerialways are hidden.
            val hiddenLineSources = setOf("waterway", "water_lines", "park", "aeroway", "dam_lines", "pier_lines", "ferries", "aerialways")
            for (layer in specs.filter {
                it.type == "line" &&
                    (
                        it.sourceLayer in hiddenLineSources ||
                            "pier" in it.id ||
                            it.id.startsWith("airport-") ||
                            it.id.endsWith(":bridge")
                    )
            }) {
                assertEquals(JsonPrimitive("none"), edits.getValue(layer.id).layout["visibility"], "$name ${layer.id}")
            }

            // One-way arrows are hidden.
            for (layer in specs.filter { it.type == "symbol" && it.sourceLayer in setOf("transportation", "streets") }) {
                assertEquals(JsonPrimitive("none"), edits.getValue(layer.id).layout["visibility"], "$name ${layer.id}")
            }
        }
    }

    @Test
    fun roadsUseUniformLightSeeThroughLinesWithSoftDarkCasingAndSmallStreetsFromZoom15() {
        val libertyEdits = satelliteLayerEdits(specsFor("liberty")).associateBy { it.id }
        val darkEdits = satelliteLayerEdits(specsFor("dark")).associateBy { it.id }
        val colorfulEdits = satelliteLayerEdits(specsFor("colorful")).associateBy { it.id }
        val colorfulDarkEdits = satelliteLayerEdits(specsFor("colorful-dark")).associateBy { it.id }

        // Light and dark styles of each provider receive the exact same hybrid road look.
        assertEquals(
            libertyEdits.getValue("road_motorway").copy(id = "bridge_motorway"),
            libertyEdits.getValue("bridge_motorway"),
        )
        assertEquals(
            libertyEdits.getValue("road_motorway").paint["line-color"],
            darkEdits.getValue("highway_motorway_inner").paint["line-color"],
        )
        assertEquals(
            colorfulEdits.getValue("street-motorway"),
            colorfulDarkEdits.getValue("street-motorway"),
        )
        assertEquals(
            libertyEdits.getValue("road_motorway").paint["line-color"],
            colorfulEdits.getValue("street-motorway").paint["line-color"],
        )
        assertEquals(
            libertyEdits.getValue("road_motorway_casing").paint["line-color"],
            colorfulEdits.getValue("street-motorway:outline").paint["line-color"],
        )

        // Motorway line is stronger (higher alpha and wider at z16) than secondary and minor roads.
        val motorwayColor =
            libertyEdits
                .getValue("road_motorway")
                .paint["line-color"]!!
                .jsonPrimitive.content
        val secondaryColor =
            libertyEdits
                .getValue("road_secondary_tertiary")
                .paint["line-color"]!!
                .jsonPrimitive.content
        val minorColor =
            libertyEdits
                .getValue("road_minor")
                .paint["line-color"]!!
                .jsonPrimitive.content
        assertTrue(alphaOf(motorwayColor) > alphaOf(secondaryColor))
        assertTrue(alphaOf(secondaryColor) > alphaOf(minorColor))

        // Small streets and paths start at zoom 15; motorways and main roads do not rise to 15.
        assertNull(libertyEdits.getValue("road_motorway").minZoom)
        assertNull(darkEdits.getValue("highway_major_inner").minZoom)
        assertEquals(15.0, libertyEdits.getValue("road_minor").minZoom)
        assertEquals(15.0, libertyEdits.getValue("road_minor_casing").minZoom)
        assertEquals(15.0, libertyEdits.getValue("road_service_track").minZoom)
        assertEquals(15.0, libertyEdits.getValue("road_path_pedestrian").minZoom)
        assertEquals(15.0, libertyEdits.getValue("bridge_street").minZoom)
        assertEquals(15.0, darkEdits.getValue("highway_minor").minZoom)
        assertEquals(15.0, darkEdits.getValue("highway_path").minZoom)
        assertEquals(15.0, colorfulEdits.getValue("street-minor").minZoom)
        assertEquals(15.0, colorfulEdits.getValue("street-service").minZoom)
        assertEquals(15.0, colorfulEdits.getValue("way-footway").minZoom)

        // Tunnels stay translucent at 0.3 opacity; tunnel rails are hidden.
        assertEquals(JsonPrimitive(0.3), libertyEdits.getValue("tunnel_motorway").paint["line-opacity"])
        assertEquals(JsonPrimitive(0.3), colorfulEdits.getValue("tunnel-street-primary").paint["line-opacity"])
        assertEquals(JsonPrimitive("none"), libertyEdits.getValue("tunnel_major_rail").layout["visibility"])
        assertEquals(JsonPrimitive("none"), colorfulEdits.getValue("tunnel-transport-rail").layout["visibility"])
    }

    @Test
    fun bordersAndWhiteLabelsWithDarkHaloAndPoiIconsAreReadableAndShieldsPreserved() {
        val libertySpecs =
            specsFor("liberty").map { spec ->
                if ("shield" in spec.id) spec.copy(hasIconImage = true) else spec
            }
        val libertyEdits = satelliteLayerEdits(libertySpecs).associateBy { it.id }
        val darkEdits = satelliteLayerEdits(specsFor("dark")).associateBy { it.id }
        val colorfulEdits = satelliteLayerEdits(specsFor("colorful")).associateBy { it.id }

        // Borders remain visible with white lines (country stronger than state).
        assertNull(libertyEdits.getValue("boundary_2").layout["visibility"])
        assertNull(darkEdits.getValue("boundary_country_z5-").layout["visibility"])
        assertNull(colorfulEdits.getValue("boundary-country").layout["visibility"])
        val majorBorder =
            libertyEdits
                .getValue("boundary_2")
                .paint["line-color"]!!
                .jsonPrimitive.content
        val stateBorder =
            libertyEdits
                .getValue("boundary_3")
                .paint["line-color"]!!
                .jsonPrimitive.content
        assertTrue(alphaOf(majorBorder) > alphaOf(stateBorder))

        // Place, water, street, and POI labels become white with a dark halo in both themes.
        for (edit in listOf(
            libertyEdits.getValue("label_city"),
            libertyEdits.getValue("water_name_line_label"),
            libertyEdits.getValue("highway-name-minor"),
            libertyEdits.getValue("poi_r1"),
            darkEdits.getValue("place_city"),
            darkEdits.getValue("water_name"),
            darkEdits.getValue("highway_name_other"),
            darkEdits.getValue("highway_name_motorway"),
            colorfulEdits.getValue("label-place-city"),
            colorfulEdits.getValue("label-water-river"),
            colorfulEdits.getValue("label-street-residential"),
            colorfulEdits.getValue("poi-amenity"),
        )) {
            assertEquals(JsonPrimitive("rgba(255, 255, 255, 0.95)"), edit.paint["text-color"], edit.id)
            assertEquals(JsonPrimitive("rgba(0, 0, 0, 0.85)"), edit.paint["text-halo-color"], edit.id)
            assertEquals(JsonPrimitive(1.5), edit.paint["text-halo-width"], edit.id)
            assertEquals(JsonPrimitive("rgba(255, 255, 255, 0.95)"), edit.paint["icon-color"], edit.id)
            assertEquals(JsonPrimitive("rgba(0, 0, 0, 0.85)"), edit.paint["icon-halo-color"], edit.id)
            assertEquals(JsonPrimitive(1.0), edit.paint["icon-halo-width"], edit.id)
            assertEquals(JsonPrimitive(0.5), edit.paint["icon-halo-blur"], edit.id)
        }

        // OpenMapTiles sprite shields keep their own dark text inside the white shield icon;
        // VersaTiles text-only motorway shield gets white text + dark halo.
        assertNull(libertyEdits["highway-shield-non-us"])
        assertNull(libertyEdits["road_shield_us"])
        assertNotNull(colorfulEdits["label-motorway-shield"])

        // Shortbread transit icons keep 0.95 opacity; small street labels rise to z15.
        assertEquals(JsonPrimitive(0.95), colorfulEdits.getValue("symbol-transit-station").paint["icon-opacity"])
        assertEquals(15.0, colorfulEdits.getValue("label-street-residential").minZoom)
        assertNull(darkEdits.getValue("highway_name_other").minZoom)
    }

    @Test
    fun appLayersAreNeverEdited() {
        val appSpecs =
            listOf(
                SatelliteLayerSpec("${APP_LAYER_PREFIX}places", "circle", "places"),
                SatelliteLayerSpec("${APP_LAYER_PREFIX}pois-near-0-own", "symbol", "poi"),
                SatelliteLayerSpec("${MAP_FUEL_LAYER_PREFIX}pill-fuel:it:1", "symbol", null),
                SatelliteLayerSpec(SAVED_PLACES_LAYER_ID, "symbol", null),
                SatelliteLayerSpec(ROUTE_LAYER_ID, "line", null),
                SatelliteLayerSpec("${TILE_LAYER_PREFIX}satellite", "raster", null),
                SatelliteLayerSpec(USER_LOCATION_LAYER_ID, "circle", null),
            )
        assertEquals(emptyList(), satelliteLayerEdits(appSpecs))
    }

    @Test
    fun sessionAppliesAndRestoresEveryChangedPropertyAndSurvivesRepeatedToggles() =
        runTest {
            val layers =
                linkedMapOf(
                    "background" to
                        FakeSatLayer(
                            "background",
                            "background",
                            null,
                            paint = mutableMapOf("background-color" to JsonPrimitive("#f8f4f0")),
                        ),
                    "building" to FakeSatLayer("building", "fill", "building"),
                    "road_minor" to
                        FakeSatLayer(
                            "road_minor",
                            "line",
                            "transportation",
                            paint =
                                mutableMapOf(
                                    "line-color" to JsonPrimitive("#fff"),
                                    "line-width" to JsonPrimitive(2.5),
                                ),
                        ),
                    "highway-name-minor" to
                        FakeSatLayer(
                            "highway-name-minor",
                            "symbol",
                            "transportation_name",
                            minZoom = 15.0,
                            paint =
                                mutableMapOf("text-color" to JsonPrimitive("#444")),
                        ),
                )
            val session = SatelliteOverlaySession()
            assertFalse(session.hasApplied())

            assertTrue(session.apply(layers, FakeSatLayer::spec, FakeSatLayer::read, FakeSatLayer::write))
            assertTrue(session.hasApplied())
            assertEquals(JsonPrimitive("#0C0C0C"), layers.getValue("background").paint["background-color"])
            assertEquals(JsonPrimitive("none"), layers.getValue("building").layout["visibility"])
            assertEquals(15.0, layers.getValue("road_minor").minZoom)
            assertEquals(JsonPrimitive("rgba(255, 255, 255, 0.44)"), layers.getValue("road_minor").paint["line-color"])
            assertEquals(JsonPrimitive("rgba(0, 0, 0, 0.85)"), layers.getValue("highway-name-minor").paint["text-halo-color"])

            // Restoring puts every property back, including null minZoom -> 0.0, null visibility -> "visible", and unset paint -> JsonNull.
            assertTrue(session.restore(layers, FakeSatLayer::write))
            assertFalse(session.hasApplied())
            assertEquals(JsonPrimitive("#f8f4f0"), layers.getValue("background").paint["background-color"])
            assertEquals(JsonPrimitive("visible"), layers.getValue("building").layout["visibility"])
            assertEquals(0.0, layers.getValue("road_minor").minZoom)
            assertEquals(JsonPrimitive("#fff"), layers.getValue("road_minor").paint["line-color"])
            assertEquals(JsonPrimitive(2.5), layers.getValue("road_minor").paint["line-width"])
            assertEquals(JsonNull, layers.getValue("road_minor").paint["line-opacity"])
            assertEquals(JsonPrimitive("#444"), layers.getValue("highway-name-minor").paint["text-color"])
            assertEquals(JsonNull, layers.getValue("highway-name-minor").paint["text-halo-color"])
            assertEquals(JsonNull, layers.getValue("highway-name-minor").paint["icon-color"])
            assertEquals(JsonNull, layers.getValue("highway-name-minor").paint["icon-halo-color"])

            // A second toggle still restores back to the original base-style values, not Satellite's.
            assertTrue(session.apply(layers, FakeSatLayer::spec, FakeSatLayer::read, FakeSatLayer::write))
            assertTrue(session.restore(layers, FakeSatLayer::write))
            assertEquals(JsonPrimitive("#f8f4f0"), layers.getValue("background").paint["background-color"])
            assertEquals(JsonPrimitive("visible"), layers.getValue("building").layout["visibility"])
        }

    @Test
    fun sessionRetriesTransientFailuresAndSkipsRepeatedlyRefusedLayersOnApplyAndRestore() =
        runTest {
            val layers =
                linkedMapOf(
                    "background" to
                        FakeSatLayer(
                            "background",
                            "background",
                            null,
                            paint = mutableMapOf("background-color" to JsonPrimitive("#ffffff")),
                        ),
                    "building" to FakeSatLayer("building", "fill", "building", failWrites = 5),
                    "water" to FakeSatLayer("water", "fill", "water", failWrites = 1),
                )
            val session = SatelliteOverlaySession()

            // First try stops on building (1st failure).
            assertThrows<IllegalStateException> {
                session.apply(layers, FakeSatLayer::spec, FakeSatLayer::read, FakeSatLayer::write)
            }
            // Second try stops on building (2nd failure).
            assertThrows<IllegalStateException> {
                session.apply(layers, FakeSatLayer::spec, FakeSatLayer::read, FakeSatLayer::write)
            }
            // Third try skips building (3rd failure) and stops on water (1st failure).
            assertThrows<IllegalStateException> {
                session.apply(layers, FakeSatLayer::spec, FakeSatLayer::read, FakeSatLayer::write)
            }
            // Fourth try finishes water and completes.
            assertTrue(session.apply(layers, FakeSatLayer::spec, FakeSatLayer::read, FakeSatLayer::write))
            assertEquals(JsonPrimitive("#0C0C0C"), layers.getValue("background").paint["background-color"])
            assertEquals(JsonPrimitive("none"), layers.getValue("water").layout["visibility"])

            // Restore also retries transient failures and skips a layer refused 3 times so hasApplied() clears.
            layers.getValue("building").failWrites = 0
            layers.getValue("water").failWrites = 1
            assertThrows<IllegalStateException> {
                session.restore(layers, FakeSatLayer::write)
            }
            assertTrue(session.restore(layers, FakeSatLayer::write))
            assertFalse(session.hasApplied())
            assertEquals(JsonPrimitive("#ffffff"), layers.getValue("background").paint["background-color"])
            assertEquals(JsonPrimitive("visible"), layers.getValue("water").layout["visibility"])

            // If restore itself is refused SATELLITE_EDIT_TRIES times, that layer is skipped and others finish.
            assertTrue(session.apply(layers, FakeSatLayer::spec, FakeSatLayer::read, FakeSatLayer::write))
            layers.getValue("building").failWrites = 5
            repeat(SATELLITE_EDIT_TRIES - 1) {
                assertThrows<IllegalStateException> { session.restore(layers, FakeSatLayer::write) }
            }
            assertTrue(session.restore(layers, FakeSatLayer::write))
            assertFalse(session.hasApplied())
            assertEquals(JsonPrimitive("#ffffff"), layers.getValue("background").paint["background-color"])
            assertEquals(JsonPrimitive("visible"), layers.getValue("water").layout["visibility"])
        }

    @Test
    fun sessionHandlesPartialApplyInterruptedByRestoreAndMissingLayers() =
        runTest {
            val layers =
                linkedMapOf(
                    "background" to
                        FakeSatLayer(
                            "background",
                            "background",
                            null,
                            paint = mutableMapOf("background-color" to JsonPrimitive("#ffffff")),
                        ),
                    "water" to FakeSatLayer("water", "fill", "water", failWrites = 1),
                )
            val session = SatelliteOverlaySession()
            // Apply writes background, then fails on water.
            assertThrows<IllegalStateException> {
                session.apply(layers, FakeSatLayer::spec, FakeSatLayer::read, FakeSatLayer::write)
            }
            assertTrue(session.hasApplied())

            // Turning Satellite off mid-retry restores background and clears water (if missing from style, skipped safely).
            layers.getValue("water").failWrites = 0
            layers.remove("water")
            assertTrue(session.restore(layers, FakeSatLayer::write))
            assertFalse(session.hasApplied())
            assertEquals(JsonPrimitive("#ffffff"), layers.getValue("background").paint["background-color"])
        }

    @Test
    fun preservesHigherMinZoomChecksRailwaysSubwaysEmptyIconImagesAndStateBorders() {
        val custom =
            listOf(
                SatelliteLayerSpec("highway-name-path", "symbol", "transportation_name", minZoom = 15.5),
                SatelliteLayerSpec(
                    "highway-shield-empty",
                    "symbol",
                    "transportation_name",
                    hasIconImage = hasNonEmptyIconImage(JsonPrimitive("")),
                ),
                SatelliteLayerSpec(
                    "highway-shield-real",
                    "symbol",
                    "transportation_name",
                    hasIconImage = hasNonEmptyIconImage(JsonPrimitive("road_2")),
                ),
                SatelliteLayerSpec("road_major_rail", "line", "transportation"),
                SatelliteLayerSpec("railway_dashline", "line", "transportation"),
                SatelliteLayerSpec("transport-subway", "line", "streets"),
                SatelliteLayerSpec("bridge-transport-subway", "line", "streets"),
                SatelliteLayerSpec("boundary-state:outline", "line", "boundaries"),
                SatelliteLayerSpec("boundary-state", "line", "boundaries"),
            )
        val edits = satelliteLayerEdits(custom).associateBy { it.id }

        assertEquals(15.5, edits.getValue("highway-name-path").minZoom)
        assertNotNull(edits["highway-shield-empty"])
        assertNull(edits["highway-shield-real"])
        assertEquals(JsonPrimitive("rgba(255, 255, 255, 0.35)"), edits.getValue("road_major_rail").paint["line-color"])
        assertEquals(JsonPrimitive("rgba(0, 0, 0, 0.55)"), edits.getValue("railway_dashline").paint["line-color"])
        assertEquals(JsonPrimitive("none"), edits.getValue("transport-subway").layout["visibility"])
        assertEquals(JsonPrimitive("none"), edits.getValue("bridge-transport-subway").layout["visibility"])
        assertEquals(JsonPrimitive("rgba(0, 0, 0, 0.52)"), edits.getValue("boundary-state:outline").paint["line-color"])
        assertEquals(JsonPrimitive("rgba(255, 255, 255, 0.48)"), edits.getValue("boundary-state").paint["line-color"])
        assertFalse(hasNonEmptyIconImage(null))
        assertFalse(hasNonEmptyIconImage(JsonNull))
        assertFalse(hasNonEmptyIconImage(JsonPrimitive("")))
        assertTrue(hasNonEmptyIconImage(JsonPrimitive("road_2")))
    }

    private fun specsFor(name: String): List<SatelliteLayerSpec> {
        val styleJson =
            when (name) {
                "liberty" -> readFixtureJson("src/commonTest/fixtures/style/liberty.style.json")
                "colorful" -> readFixtureJson("src/commonTest/fixtures/style/colorful.style.json")
                else -> null
            }?.jsonObject
                ?.get(
                    "layers",
                )?.jsonArray
                ?.map { it.jsonObject }
                ?.associateBy { it.getValue("id").jsonPrimitive.content }
                .orEmpty()

        return recordedStyleLayers(name).map { ref ->
            val raw = styleJson[ref.id]
            SatelliteLayerSpec(
                id = ref.id,
                type = ref.type,
                sourceLayer = ref.sourceLayer,
                minZoom = raw?.get("minzoom")?.jsonPrimitive?.double,
            )
        }
    }

    private fun readFixtureJson(path: String): JsonElement = Json.parseToJsonElement(FileSystem.SYSTEM.read(path.toPath()) { readUtf8() })

    private fun alphaOf(rgba: String): Double =
        rgba
            .removePrefix("rgba(")
            .removeSuffix(")")
            .split(",")
            .last()
            .trim()
            .toDouble()

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            if (e is T) threw = true else throw e
        }
        assertTrue(threw, "expected ${T::class.simpleName}")
    }

    private class FakeSatLayer(
        val id: String,
        val type: String,
        val sourceLayer: String?,
        var minZoom: Double? = null,
        val layout: MutableMap<String, JsonElement> = mutableMapOf(),
        val paint: MutableMap<String, JsonElement> = mutableMapOf(),
        var failWrites: Int = 0,
    ) {
        fun spec(): SatelliteLayerSpec = SatelliteLayerSpec(id, type, sourceLayer, minZoom)

        fun read(name: String): JsonElement? =
            when (name) {
                "minzoom" -> minZoom?.let(::JsonPrimitive)
                "visibility" -> layout["visibility"]
                else -> layout[name] ?: paint[name]
            }

        fun write(edit: SatelliteLayerEdit) {
            if (failWrites > 0) {
                failWrites--
                error("refused $id")
            }
            edit.minZoom?.let { minZoom = it }
            for ((k, v) in edit.layout) layout[k] = v
            for ((k, v) in edit.paint) paint[k] = v
        }
    }
}
