package to.pubky.maps.baselineprofile

import android.util.Base64
import android.util.Log
import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.FrameTimingMetric
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Until
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.round

/**
 * Frame timing of the app's main paths, one test per path, on the shrunk build people install
 * (`benchmarkRelease`: the release build, profileable). Each test starts the app [ITERATIONS] times
 * and records every frame of the path with [FrameTimingMetric]; `scripts/ci/frame_timing.py` turns
 * the result file into P50, P90, P99 and the longest frame per path and compares them with the
 * recorded baseline.
 *
 * Run on a connected emulator by `scripts/ci/frame-timing.sh` (the `frame-timing` job of
 * `.github/workflows/android.yml`), which serves the app's servers on the runner and moves the
 * emulator's GPS: the app never asks a public server. A build that is not debuggable takes no files
 * through `run-as`, so each start is prepared by a broadcast to `BenchmarkSetupReceiver`
 * (`androidApp/src/benchmarkRelease/`), which writes the settings and the map's last view.
 *
 * The paths find the app's controls by their texts and labels, as the emulator tests do: a change
 * that renames or moves one changes its path here too.
 */
@RunWith(AndroidJUnit4::class)
class FrameTimingBenchmark {
    @get:Rule
    val rule = MacrobenchmarkRule()

    /**
     * Swipes over the idle map, each way and back, then pinches out and in [PAN_PINCHES] times: the
     * map draws itself on its own thread, so a pan alone gives the app next to no frames, while
     * zooming shows the scale bar and [PAN_PINCHES] pinch pairs draw enough frames for steady percentiles.
     */
    @Test
    fun mapPan() = panAndZoom("mapPan", Servers.PLACES, MAP_VIEW)

    /** Satellite pan and pinch over Lucerne with the view-box filter (2 raster layers). */
    @Test
    fun satellitePanLucerne() = panAndZoom("satellitePanLucerne", Servers.SATELLITE, LUCERNE_VIEW)

    private fun panAndZoom(
        pathName: String,
        servers: Servers,
        mapView: String,
    ) = measure(pathName, servers, mapView = mapView) {
        repeat(PAN_SWIPES / 2) {
            swipeMap(towardsStart = true)
            swipeMap(towardsStart = false)
        }
        val map = waitFor(By.pkg(PACKAGE).depth(0), "the app has no window")
        repeat(PAN_PINCHES) {
            map.pinchClose(PINCH_SHARE, PINCH_SPEED)
            settle(SWIPE_SETTLE_MS)
            map.pinchOpen(PINCH_SHARE, PINCH_SPEED)
            settle(ZOOM_SETTLE_MS)
        }
    }

    /** A place opened from its link, its sheet dragged to each stop, then closed by a drag down. */
    @Test
    fun placeSheet() =
        measure("placeSheet", Servers.PLACES) {
            openPlaceLink()
            // The sheet opens at half: down to the lowest stop, up to half and to the top, back down to
            // half and the lowest stop, then a flick down from there closes the place.
            for (up in listOf(false, true, true, false, false)) dragSheet(SHEET_HANDLE, up)
            flickSheetDown(SHEET_HANDLE)
            check(device.wait(Until.gone(SHEET_HANDLE), WAIT_MS)) { "a flick down from the lowest stop did not close the place" }
            waitFor(MY_LOCATION, "closing the place did not return to the map")
        }

    /**
     * Search opened on its page (the bar grows into it, the grid's tiles come in), a word typed, its
     * results shown on the map, their sheet dragged, a result picked (its row grows into the place's
     * sheet) and left again, back.
     */
    @Test
    fun searchOpen() =
        measure("searchOpen", Servers.SEARCH) {
            search(SEARCH_WORD)
            waitForLabel(SEARCH_RESULT, "no result for $SEARCH_WORD", LONG_WAIT_MS)
            device.pressEnter()
            waitFor(SHEET_HANDLE, "Search did not show the results on the map")
            for (up in listOf(true, false)) dragSheet(SHEET_HANDLE, up)
            tapLabel(SEARCH_RESULT, "no result to pick on the map")
            waitForLabel(PLACE_ACTION, "the picked result's place did not open", LONG_WAIT_MS)
            settle(SWIPE_SETTLE_MS)
            device.pressBack()
            waitForLabel(RESULT_ROW_ONLY, "Back from the place did not return to the results", LONG_WAIT_MS)
            settle(SWIPE_SETTLE_MS)
            backToTheMap()
        }

    /**
     * Directions to a place: the route panel takes the search bar's place and the route the place's
     * sheet; each mode's tab, the sheet raised to the steps, then guidance along the moving GPS and
     * its end, back to the route.
     */
    @Test
    fun routePlan() =
        measure("routePlan", Servers.PLACES, location = true) {
            openPlaceLink()
            tapLabel("Directions", "no Directions on the place sheet")
            waitForLabel(ROUTE_SUMMARY, "no route after Directions", LONG_WAIT_MS)
            waitForLabel(ROUTE_SWAP, "no route panel after Directions")
            for (mode in listOf("Walk", "Bike", "Car")) {
                tapLabel(mode, "no $mode tab in the route panel")
                waitForLabel(ROUTE_SUMMARY, "no route by $mode", LONG_WAIT_MS)
                settle(MODE_SETTLE_MS)
            }
            // The steps are the sheet's page: up a stop for them. Start stays in the sheet's header there.
            // (Not dragged down again: the route's lowest stop is low enough for a drag's release to
            // end nearer the closed sheet.)
            dragSheet(SHEET_HANDLE, up = true)
            waitForLabel(FIRST_STEP, "the route's steps are not on the raised sheet")
            tapLabel("Start", "no Start on the route")
            waitForLabel("End", "the guidance did not start", LONG_WAIT_MS)
            // scripts/ci/frame-timing.sh moves the GPS along the route meanwhile.
            settle(GUIDANCE_MS)
            tapLabel("End", "the guidance ended by itself")
            // The guidance bar shows the same time and way left as the route sheet: the route
            // panel's Swap is what only the route shows.
            waitForLabel(ROUTE_SWAP, "End did not show the route again")
            waitForLabel(ROUTE_SUMMARY, "End did not show the route's time and length again")
        }

    /** You -> Settings scrolled, Offline maps opened (its region list cannot be fetched: [CLOSED_PORT]), back to the map. */
    @Test
    fun settingsLists() =
        measure("settingsLists", Servers.PLACES) {
            // "You" or "You, update ready".
            waitFor(By.descStartsWith("You"), "no You button").click()
            waitFor(By.descStartsWith("Settings"), "You did not open").click()
            waitForLabel(SETTINGS_ROW, "Settings did not open")
            swipeList(up = true)
            swipeList(up = false)
            tapLabel("Offline maps", "no Offline maps row in Settings")
            waitForLabel("Custom area", "Offline maps did not open")
            device.pressBack()
            waitForLabel(SETTINGS_ROW, "Back did not return to Settings")
            device.pressBack()
            waitForLabel("You", "Back did not return to You")
            device.pressBack()
            waitFor(MY_LOCATION, "Back did not return to the map")
        }

    /**
     * The map's notice chip: no Pinakes answers this path ([Servers.NO_PUBKY_PLACES]), so the map says
     * "Can't reach Pubky places" once its layer asked. Twice: a tap on the chip opens the list of
     * missing parts, Try again asks again (and fails again), Back closes the list. Then a swipe puts
     * the chip away.
     */
    @Test
    fun notices() =
        measure("notices", Servers.NO_PUBKY_PLACES) {
            waitFor(NOTICE, "the map does not say \"$NOTICE_TEXT\" with no Pinakes answering", LONG_WAIT_MS)
            repeat(NOTICE_ROUNDS) {
                waitFor(NOTICE, "the notice did not come back after its list closed").click()
                waitFor(TRY_AGAIN, "a tap on the notice did not open the list of missing parts").click()
                settle(SWIPE_SETTLE_MS)
                device.pressBack()
                check(device.wait(Until.gone(TRY_AGAIN), WAIT_MS)) { "Back did not close the list of missing parts" }
                settle(SWIPE_SETTLE_MS)
            }
            val chip = waitFor(NOTICE, "no notice to swipe away").visibleBounds
            device.swipe(chip.left + chip.width() / 10, chip.centerY(), device.displayWidth - 1, chip.centerY(), SWIPE_STEPS)
            check(device.wait(Until.gone(NOTICE), WAIT_MS)) { "a swipe did not put the notice away" }
        }

    /**
     * The Layers panel opened from its round button (it slides up over a shaded map), the street-level
     * photo layer switched on and off, closed by Back; three times.
     */
    @Test
    fun layersPanel() =
        measure("layersPanel", Servers.PLACES) {
            repeat(LAYERS_ROUNDS) {
                waitFor(LAYERS_BUTTON, "the map has no Map layers button").click()
                waitFor(LAYERS_TITLE, "the Map layers panel did not open")
                settle(PANEL_SETTLE_MS)
                repeat(2) {
                    waitFor(STREET_PHOTOS, "the Map layers panel has no Street view").click()
                    settle(PANEL_SETTLE_MS)
                }
                device.pressBack()
                check(device.wait(Until.gone(LAYERS_TITLE), WAIT_MS)) { "Back did not close the Map layers panel" }
                settle(PANEL_SETTLE_MS)
            }
        }

    /**
     * Street view from a place's photo: the place's page scrolled to its street-level photos, the first
     * opened in street view (a 360° photo), turned by drags both ways and zoomed by a pinch, a step to
     * the next photo along its sequence and a turn there, back to the page and the map.
     */
    @Test
    fun streetView() =
        measure("streetView", Servers.PLACES) {
            openStreetView()
            repeat(STREET_TURNS) { turn(towardsStart = it % 2 == 0) }
            val stage = waitFor(STREET_STAGE, "street view does not name its view")
            stage.pinchOpen(PINCH_PERCENT)
            settle(SWIPE_SETTLE_MS)
            stage.pinchClose(PINCH_PERCENT)
            settle(SWIPE_SETTLE_MS)
            waitFor(NEXT_PHOTO, "street view has no arrow to the next photo").click()
            settle(STREET_SETTLE_MS)
            repeat(STREET_TURNS / 2) { turn(towardsStart = it % 2 == 0) }
            device.pressBack()
            waitForLabel(PLACE_NAME, "Back from street view did not return to the place", LONG_WAIT_MS)
            device.pressBack()
            waitFor(MY_LOCATION, "Back from the place did not return to the map")
        }

    /**
     * Only street view's drags: opened in the setup (not measured) from the place's first photo, then
     * eight turns and a pinch in and out, the frames of a 360° photo following the finger.
     */
    @Test
    fun streetViewDrag() =
        measure("streetViewDrag", Servers.PLACES, ready = { openStreetView() }) {
            repeat(DRAG_TURNS) { turn(towardsStart = it % 2 == 0) }
            val stage = waitFor(STREET_STAGE, "street view does not name its view")
            stage.pinchOpen(PINCH_PERCENT)
            settle(SWIPE_SETTLE_MS)
            stage.pinchClose(PINCH_PERCENT)
            settle(SWIPE_SETTLE_MS)
        }

    /** The place's page scrolled to its street-level photos, the first opened in street view. */
    private fun MacrobenchmarkScope.openStreetView() {
        openPlaceLink()
        dragSheet(SHEET_HANDLE, up = true)
        dragSheet(SHEET_HANDLE, up = true)
        var photo = device.findObject(STREET_PHOTO)
        repeat(STREET_SCROLLS) {
            if (photo != null) return@repeat
            swipeList(up = true)
            photo = device.findObject(STREET_PHOTO)
        }
        checkNotNull(photo) { "the place page has no street-level photo" }.click()
        waitFor(REPORT, "the photo did not open street view")
        settle(STREET_SETTLE_MS)
    }

    /** One drag across the upper half of street view's photo, three fifths of its width: a turn. */
    private fun MacrobenchmarkScope.turn(towardsStart: Boolean) {
        val y = device.displayHeight / 3
        val from = device.displayWidth * (if (towardsStart) 4 else 1) / 5
        val to = device.displayWidth * (if (towardsStart) 1 else 4) / 5
        device.swipe(from, y, to, y, SWIPE_STEPS)
        settle(SWIPE_SETTLE_MS)
    }

    /**
     * Measures [path] from the idle map, drawn at [mapView] with the server lists [servers] (from
     * where [ready] went, when given: not measured); with [location], the app may read the GPS.
     * Collects MapLibre's frame stats and live raster layer count across the measured iterations.
     */
    private fun measure(
        pathName: String,
        servers: Servers,
        location: Boolean = false,
        mapView: String = MAP_VIEW,
        ready: MacrobenchmarkScope.() -> Unit = {},
        path: MacrobenchmarkScope.() -> Unit,
    ) {
        val iterationStats = ArrayList<JSONObject>()
        rule.measureRepeated(
            packageName = PACKAGE,
            metrics = listOf(FrameTimingMetric()),
            // The profile the release build ships, compiled as an app store does at install.
            compilationMode = CompilationMode.Partial(BaselineProfileMode.UseIfAvailable),
            iterations = ITERATIONS,
            setupBlock = {
                prepare(servers, location, mapView)
                startUntilMapDrawn()
                waitFor(MY_LOCATION, "the map screen did not appear", LONG_WAIT_MS)
                settle(START_SETTLE_MS)
                ready()
                markBenchmarkStats(servers.expectedRasterLayers)
            },
            measureBlock = {
                path()
                // Read while the app process is still alive: Macrobenchmark stops it before returning.
                iterationStats.add(dumpBenchmarkStats())
            },
        )
        logMapStats(pathName, servers.expectedRasterLayers, iterationStats)
    }

    private fun MacrobenchmarkScope.markBenchmarkStats(expectedRasterLayers: Int?) {
        val deadline = System.currentTimeMillis() + SATELLITE_LAYERS_WAIT_MS
        var lastCount = -1
        while (true) {
            val mark = sendStatsBroadcast(ACTION_MARK)
            lastCount = mark.optInt("rasterLayers", 0)
            if (expectedRasterLayers == null || lastCount == expectedRasterLayers) return
            check(System.currentTimeMillis() < deadline) {
                "expected $expectedRasterLayers raster layers before measurement, saw $lastCount"
            }
            Thread.sleep(BACK_POLL_MS)
        }
    }

    private fun MacrobenchmarkScope.dumpBenchmarkStats(): JSONObject = sendStatsBroadcast(ACTION_DUMP)

    private fun MacrobenchmarkScope.sendStatsBroadcast(action: String): JSONObject {
        val out = device.executeShellCommand("am broadcast -a $action -n $PACKAGE/.android.BenchmarkSetupReceiver")
        val encoded =
            BROADCAST_DATA.find(out)?.groupValues?.get(1)
                ?: error("benchmark stats broadcast $action returned no data: $out")
        val json = String(Base64.decode(encoded, Base64.DEFAULT))
        return JSONObject(json)
    }

    private fun logMapStats(
        pathName: String,
        expectedRasterLayers: Int?,
        iterations: List<JSONObject>,
    ) {
        check(iterations.size == ITERATIONS) {
            "$pathName: expected $ITERATIONS MapLibre stat iterations, got ${iterations.size}"
        }
        val measured = iterations.drop(1)
        val layersPerRun = measured.map { it.optInt("maxRasterLayers", it.optInt("rasterLayers", 0)) }
        if (expectedRasterLayers != null) {
            check(layersPerRun.all { it == expectedRasterLayers }) {
                "$pathName: expected $expectedRasterLayers raster layers per run, got $layersPerRun"
            }
        }
        val renderMs = ArrayList<Double>()
        val encodeMs = ArrayList<Double>()
        val drawCalls = ArrayList<Double>()
        for (run in measured) {
            appendDoubles(run.optJSONArray("renderMs"), renderMs)
            appendDoubles(run.optJSONArray("encodeMs"), encodeMs)
            appendDoubles(run.optJSONArray("drawCalls"), drawCalls)
        }
        val payload =
            JSONObject()
                .put("path", pathName)
                .put("rasterLayers", layersPerRun.maxOrNull() ?: 0)
                .put("rasterLayersPerRun", JSONArray(layersPerRun))
                .put("frames", renderMs.size)
                .put("renderP50", roundOne(percentile(renderMs, 50.0)))
                .put("renderP90", roundOne(percentile(renderMs, 90.0)))
                .put("renderP99", roundOne(percentile(renderMs, 99.0)))
                .put("renderMax", roundOne(renderMs.maxOrNull() ?: 0.0))
                .put("encodeP50", roundOne(percentile(encodeMs, 50.0)))
                .put("encodeP90", roundOne(percentile(encodeMs, 90.0)))
                .put("encodeP99", roundOne(percentile(encodeMs, 99.0)))
                .put("drawCallsP50", roundOne(percentile(drawCalls, 50.0)))
                .put("drawCallsMax", roundOne(drawCalls.maxOrNull() ?: 0.0))
        Log.i(MAP_STATS_TAG, payload.toString())
    }

    private fun appendDoubles(
        array: JSONArray?,
        out: MutableList<Double>,
    ) {
        if (array == null) return
        for (i in 0 until array.length()) out.add(array.getDouble(i))
    }

    private fun percentile(
        values: List<Double>,
        share: Double,
    ): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val rank = (sorted.size - 1) * share / 100.0
        val low = rank.toInt()
        val high = minOf(low + 1, sorted.size - 1)
        return sorted[low] + (sorted[high] - sorted[low]) * (rank - low)
    }

    private fun roundOne(value: Double): Double = round(value * 10.0) / 10.0

    /** The settings and the map view of the next start, written by the app's own receiver (URL-safe Base64). */
    private fun MacrobenchmarkScope.prepare(
        servers: Servers,
        location: Boolean,
        mapView: String,
    ) {
        pressHome()
        val satExtras =
            if (servers.satelliteFixture) {
                " --es satelliteOrigin http://127.0.0.1:$MAP_PORT/sat"
            } else {
                ""
            }
        val sent =
            device.executeShellCommand(
                "am broadcast --include-stopped-packages -n $PACKAGE/.android.BenchmarkSetupReceiver" +
                    " --es settings ${base64(servers.settings)} --es mapView ${base64(mapView)}$satExtras",
            )
        check("result=1" in sent) { "the app did not take the benchmark's settings: $sent" }
        // The broadcast started the process; the path's start must read the new files.
        killProcess()
        for (permission in LOCATION_PERMISSIONS) {
            device.executeShellCommand("pm ${if (location) "grant" else "revoke"} $PACKAGE $permission")
        }
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            device.executeShellCommand("pm ${if (location) "grant" else "revoke"} $PACKAGE android.permission.POST_NOTIFICATIONS")
        }
    }

    /** The Conditorei Schober's page, from its openstreetmap.org link (the place fixtures' place). */
    private fun MacrobenchmarkScope.openPlaceLink() {
        device.executeShellCommand("am start -a android.intent.action.VIEW -d $PLACE_LINK -p $PACKAGE")
        waitForLabel(PLACE_NAME, "no place sheet for the link", LONG_WAIT_MS)
        waitFor(SHEET_HANDLE, "the place sheet has no handle")
    }

    /** One swipe across the middle of the map, three fifths of its width. */
    private fun MacrobenchmarkScope.swipeMap(towardsStart: Boolean) {
        val y = device.displayHeight / 2
        val from = device.displayWidth * (if (towardsStart) 4 else 1) / 5
        val to = device.displayWidth * (if (towardsStart) 1 else 4) / 5
        device.swipe(from, y, to, y, SWIPE_STEPS)
        settle(SWIPE_SETTLE_MS)
    }

    /** One swipe over a list page. */
    private fun MacrobenchmarkScope.swipeList(up: Boolean) {
        val x = device.displayWidth / 2
        val from = device.displayHeight * (if (up) 3 else 1) / 4
        val to = device.displayHeight * (if (up) 1 else 3) / 4
        device.swipe(x, from, x, to, SWIPE_STEPS)
        settle(SWIPE_SETTLE_MS)
    }

    /** Drags the sheet by its [handle] a third of the screen [up] or down: one stop. */
    private fun MacrobenchmarkScope.dragSheet(
        handle: BySelector,
        up: Boolean,
    ) {
        val at = waitFor(handle, "the sheet has no handle").visibleCenter
        // Two sevenths of the screen: past half way to the next stop from each stop of a place's sheet,
        // and from half not so far down that the nearest stop would be the closed one.
        val by = device.displayHeight * 2 / 7
        val to = (at.y + if (up) -by else by).coerceIn(device.displayHeight / 10, device.displayHeight * 19 / 20)
        device.swipe(at.x, at.y, at.x, to, SWIPE_STEPS)
        settle(SWIPE_SETTLE_MS)
    }

    /** A quick flick from the sheet's [handle] to the screen's bottom edge: faster than the sheet's 400 dp/s. */
    private fun MacrobenchmarkScope.flickSheetDown(handle: BySelector) {
        val at = waitFor(handle, "the sheet has no handle").visibleCenter
        device.swipe(at.x, at.y, at.x, device.displayHeight - 1, FLICK_STEPS)
        settle(SWIPE_SETTLE_MS)
    }

    /** Opens search from the map and types [word]. */
    private fun MacrobenchmarkScope.search(word: String) {
        tapLabel(SEARCH_HINT, "no search bar")
        waitForLabel("Back", "the search page did not open")
        device.executeShellCommand("input text $word")
    }

    /**
     * Back until the idle map shows again: My location and no Back arrow in the search bar. One press
     * from results on the map, more from a list no server filled.
     */
    private fun MacrobenchmarkScope.backToTheMap() {
        repeat(BACK_PRESSES) {
            device.pressBack()
            val deadline = System.currentTimeMillis() + BACK_WAIT_MS
            while (System.currentTimeMillis() < deadline) {
                if (device.hasObject(MY_LOCATION) && !device.hasObject(By.desc("Back"))) return
                Thread.sleep(BACK_POLL_MS)
            }
        }
        error("Back did not return to the idle map")
    }

    private fun settle(ms: Long) = Thread.sleep(ms)

    private fun base64(text: String): String = Base64.encodeToString(text.toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE)

    /** The server lists of a path: every list the paths use points at a fixture server on the runner. */
    private enum class Servers(
        pinakes: Int,
        mapType: String = "default",
        val satelliteFixture: Boolean = false,
        val expectedRasterLayers: Int? = null,
    ) {
        /** Pinakes with the place fixtures: the Pubky places of Zürich and the Conditorei Schober's card. */
        PLACES(PLACE_PORT),

        /** Default Satellite list (view-box filter active: 2 raster layers in Lucerne). */
        SATELLITE(PLACE_PORT, mapType = "satellite", satelliteFixture = true, expectedRasterLayers = 2),

        /** Pinakes with the search fixtures: the recorded answers for a typed word. */
        SEARCH(SEARCH_PORT),

        /** No Pinakes listens: the map's Pubky places layer cannot be had, and the map says so. */
        NO_PUBKY_PLACES(CLOSED_PORT),
        ;

        val settings: String =
            // Kilometres by choice: the emulator's region is the US, where Automatic shows miles.
            """{"schemaVersion": 1, "mapType": "$mapType", "distance": "kilometres", "servers": {""" +
                listOf(
                    "map_style_light" to "$MAP_PORT/light.json",
                    "map_style_dark" to "$MAP_PORT/dark.json",
                    "overpass" to "$MAP_PORT/overpass",
                    "photon" to "$SEARCH_PORT",
                    "pinakes" to "$pinakes",
                    "nexus" to "$PLACE_PORT",
                    "valhalla" to "$PLACE_PORT",
                    "panoramax" to "$PLACE_PORT",
                    "mangrove" to "$PLACE_PORT",
                    "departures" to "$PLACE_PORT",
                    // Nothing listens there: the region list cannot be fetched, at once and every time.
                    "regions" to "$CLOSED_PORT/regions.json",
                ).joinToString { (list, address) -> """"$list": [{"name": "Fixtures", "url": "http://127.0.0.1:$address"}]""" } +
                "}}"
    }

    private companion object {
        /** The first is left out as warm-up (`scripts/ci/frame_timing.py`). */
        const val ITERATIONS = 5

        const val ACTION_MARK = "to.pubky.maps.BENCHMARK_MARK"
        const val ACTION_DUMP = "to.pubky.maps.BENCHMARK_DUMP"
        const val MAP_STATS_TAG = "PubkyMapsMapStats"
        val BROADCAST_DATA = Regex("""data="([^"]*)"""")

        // The fixture servers of scripts/ci/frame-timing.sh, reached through `adb reverse`.
        const val MAP_PORT = 18493
        const val SEARCH_PORT = 18490
        const val PLACE_PORT = 18492

        /**
         * A port nothing on the runner listens on, for the region list: a list must be signed with the
         * release key, so no fixture can stand in for it, and Offline maps shows "could not be fetched".
         * The notices path's Pinakes too.
         */
        const val CLOSED_PORT = 18495

        /** Zürich's old town, close enough for the map's Pubky places (zoom 12 and closer). */
        const val MAP_VIEW = """{"version": 1, "view": {"lat": 47.3745, "lon": 8.5410, "zoom": 14.0}}"""
        const val LUCERNE_VIEW = """{"version": 1, "view": {"lat": 47.0502, "lon": 8.3093, "zoom": 15.0}}"""

        const val PLACE_LINK = "https://www.openstreetmap.org/node/270803095"
        const val PLACE_NAME = "Conditorei schober"
        const val SEARCH_WORD = "kunsthaus"

        /** The first result's address, on its row and on its place's page. */
        const val SEARCH_RESULT = "Heimplatz 1, 8001 Zürich"

        /** A line only the results' list has, and a word only a place's sheet has. */
        const val RESULT_ROW_ONLY = "Tram stop"
        const val PLACE_ACTION = "Directions"
        const val ROUTE_SUMMARY = "5\u00A0min\u00A0· 1.4\u00A0km"

        /** The route panel's swap button: the panel is in the search bar's place. */
        const val ROUTE_SWAP = "Swap start and destination"
        const val FIRST_STEP = "Turn right onto Museumstrasse."

        /** ServicePart.Pinakes' text on the map's notice chip. */
        const val NOTICE_TEXT = "Can't reach Pubky places"
        val NOTICE: BySelector = By.text(NOTICE_TEXT)

        /** The list of missing parts' button. */
        val TRY_AGAIN: BySelector = By.text("Try again")

        /** Settings' first row of the Map group: new rows below it cannot push it off the first screen. */
        const val SETTINGS_ROW = "Theme"

        const val SEARCH_HINT = "Search"

        val MY_LOCATION: BySelector = By.desc("Show my location")

        /** The handle of the one sheet on the map: a place's, or the results'. */
        val SHEET_HANDLE: BySelector = By.desc("Drag handle")

        /** The round Layers button, the panel's title, and the street-level photo layer's switch in it. */
        val LAYERS_BUTTON: BySelector = By.desc("Map layers")
        val LAYERS_TITLE: BySelector = By.text("Map layers")
        val STREET_PHOTOS: BySelector = By.text("Street view")

        /** The place's first street-level photo (the recorded Panoramax answer), street view's Report, its view and its next step. */
        val STREET_PHOTO: BySelector = By.desc("Street-level photo by Koreller taken Jul 2025")
        val REPORT: BySelector = By.desc("Report")
        val STREET_STAGE: BySelector = By.descStartsWith("Street view, ")
        val NEXT_PHOTO: BySelector = By.descStartsWith("Next photo, ")
        const val STREET_SCROLLS = 6
        const val STREET_TURNS = 4
        const val DRAG_TURNS = 8
        const val STREET_SETTLE_MS = 1_500L
        const val PINCH_PERCENT = 0.5f

        val LOCATION_PERMISSIONS =
            listOf("android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION")

        const val PAN_SWIPES = 6
        const val PAN_PINCHES = 4
        const val NOTICE_ROUNDS = 2
        const val LAYERS_ROUNDS = 3

        /** How far the fingers of a pinch travel, of the way to the middle, and how fast (px/s). */
        const val PINCH_SHARE = 0.5f
        const val PINCH_SPEED = 1500
        const val BACK_PRESSES = 3

        /** 5 ms a step: a swipe of a fifth of a second, fast enough to be a fling. */
        const val SWIPE_STEPS = 40

        /** About 50 ms (UiDevice moves 5 ms a step): a flick, where [SWIPE_STEPS] is a drag let go of. */
        const val FLICK_STEPS = 10

        const val LONG_WAIT_MS = 40_000L
        const val SATELLITE_LAYERS_WAIT_MS = 10_000L
        const val START_SETTLE_MS = 2_000L
        const val SWIPE_SETTLE_MS = 1_200L
        const val PANEL_SETTLE_MS = 1_000L
        const val MODE_SETTLE_MS = 2_500L
        const val GUIDANCE_MS = 10_000L
        const val ZOOM_SETTLE_MS = 2_500L
        const val BACK_WAIT_MS = 3_000L
        const val BACK_POLL_MS = 250L
    }
}
