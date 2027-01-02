package to.pubky.maps.map

import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapTheme
import to.pubky.maps.config.MapType
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.ForagingCell
import to.pubky.maps.place.ForagingFindArea
import to.pubky.maps.place.ForagingFindCell
import to.pubky.maps.place.ForagingForecast
import to.pubky.maps.place.ForagingForest
import to.pubky.maps.place.ForagingLayerState
import to.pubky.maps.place.ForagingRating
import to.pubky.maps.place.ForestType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** When the Nature theme closes, what the map and the Layers button show with it open, and what it may ask. */
class NatureThemeRouteTest {
    private val center = ForagingCell(473, 85)
    private val tappedCell = ForagingCell(474, 86)

    private fun closes(
        track: Boolean = false,
        collection: Boolean = false,
        directions: Boolean = false,
        guiding: Boolean = false,
        areaPicker: Boolean = false,
        search: Boolean = false,
    ) = themeClosesFor(track, collection, directions, guiding, areaPicker, search)

    @Test
    fun directionsGuidanceAreaPickerAndSearchCloseTheTheme() {
        assertFalse(closes())
        assertTrue(closes(directions = true))
        assertTrue(closes(guiding = true))
        assertTrue(closes(areaPicker = true))
        assertTrue(closes(search = true))
        assertTrue(closes(track = true))
        assertTrue(closes(collection = true))
    }

    @Test
    fun openThemeDrawsOnlyItsLayerAndClosingDrawsThePersonsLayersAgain() {
        val own =
            MapLayerChoice(
                MapType.Terrain,
                setOf(MapDetail.PubkyPlaces, MapDetail.Bookmarks, MapDetail.EmissionZones, MapDetail.Hiking),
                usable = true,
            )
        val open = themeDrawnLayers(own, MapTheme.Nature)
        assertEquals(setOf(MapDetail.Foraging), open.details)
        assertEquals(MapType.Terrain, open.type)
        assertEquals(own, themeDrawnLayers(own, null))
    }

    @Test
    fun layersButtonNeverNamesALayerTheThemeKeepsOffTheMap() {
        val own = MapLayerChoice(MapType.Default, MapLayerChoice.DEFAULT_DETAILS + MapDetail.Hiking, usable = true)
        assertEquals("Hiking on", own.changedFromDefault)
        val panel = themePanelChoice(own, themeDrawnLayers(own, MapTheme.Nature))
        assertNull(panel.changedFromDefault)
        assertEquals(own.details, panel.details)
        // Closed, the panel's choice is the person's own, as drawn.
        assertEquals("Hiking on", themePanelChoice(own, own).changedFromDefault)
    }

    @Test
    fun localRulesAreNeverAskedForWhileTheLayerIsHeld() {
        assertEquals(center, natureRegionCell(open = true, usable = true, zoomedOut = false, held = false, center))
        assertNull(natureRegionCell(open = true, usable = true, zoomedOut = false, held = true, center))
        assertNull(natureRegionCell(open = true, usable = false, zoomedOut = false, held = false, center))
        assertNull(natureRegionCell(open = true, usable = true, zoomedOut = true, held = false, center))
        assertNull(natureRegionCell(open = false, usable = true, zoomedOut = false, held = false, center))
    }

    @Test
    fun aTappedCellTakesBackToTheAreaForecastLikeAForestOrAFind() {
        val cell = ForagingForecast(tappedCell, 72, ForagingRating.Good, 42.0, 14.0, 14.0, 8.0, emptyList(), 0L)
        val forest = ForagingForest(OsmId(OsmType.Way, 1), 47.4, 8.6, "Wood", ForestType.Mixed)
        val find = ForagingFindArea(ForagingFindCell(4736, 855), 2, listOf("Chanterelle"))
        assertFalse(natureHasTappedItem(null, null, null))
        assertTrue(natureHasTappedItem(cell, null, null))
        assertTrue(natureHasTappedItem(null, forest, null))
        assertTrue(natureHasTappedItem(cell, null, find))
    }

    @Test
    fun forecastIsLoadingWhileTheLayerAsksOrANewCentreCellWaitsForIt() {
        val asking = ForagingLayerState(zoomedOut = false, loading = true)
        val answered = ForagingLayerState(zoomedOut = false, loading = false)
        val notLookedYet = ForagingLayerState(zoomedOut = true)
        assertTrue(natureForecastLoading(forecastVisible = true, held = false, layer = asking, waited = true))
        assertFalse(natureForecastLoading(forecastVisible = true, held = false, layer = answered, waited = true))
        // The centre moved before the layer looked at the new view: still "Checking", never a blink of "No forecast here".
        assertTrue(natureForecastLoading(forecastVisible = true, held = false, layer = answered, waited = false))
        assertTrue(natureForecastLoading(forecastVisible = true, held = false, layer = notLookedYet, waited = false))
        // A view the layer never looks at (across the antimeridian) ends in "No forecast here".
        assertFalse(natureForecastLoading(forecastVisible = true, held = false, layer = notLookedYet, waited = true))
        assertEquals(NATURE_FIRST_ANSWER_MS, natureAnswerWaitMs(layerLooking = false))
        assertEquals(NATURE_SETTLE_MS, natureAnswerWaitMs(layerLooking = true))
        // Held, offline, zoomed out or without the layer nothing is asked, so nothing is coming.
        assertFalse(natureForecastLoading(forecastVisible = true, held = true, layer = asking, waited = false))
        assertFalse(natureForecastLoading(forecastVisible = false, held = false, layer = asking, waited = false))
        assertFalse(natureForecastLoading(forecastVisible = true, held = false, layer = null, waited = false))
    }
}
