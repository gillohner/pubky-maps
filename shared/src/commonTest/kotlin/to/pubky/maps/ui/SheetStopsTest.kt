package to.pubky.maps.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SheetStopsTest {
    private val fling = 1000f
    private val place = sheetStops(lowest = 300f, half = 900f, full = 1800f, closable = true, minStep = 48f)

    @Test
    fun aSlowReleaseGoesToTheNearestStop() {
        assertEquals(SheetStop.Lowest, place.settle(500f, velocity = 0f, flingVelocity = fling))
        assertEquals(SheetStop.Half, place.settle(700f, velocity = 0f, flingVelocity = fling))
        assertEquals(SheetStop.Full, place.settle(1500f, velocity = 100f, flingVelocity = fling))
    }

    @Test
    fun aFlingGoesToTheNextStopInItsDirectionAndNeverSkipsOne() {
        assertEquals(SheetStop.Half, place.settle(320f, velocity = 5000f, flingVelocity = fling))
        assertEquals(SheetStop.Full, place.settle(950f, velocity = 5000f, flingVelocity = fling))
        assertEquals(SheetStop.Half, place.settle(1700f, velocity = -5000f, flingVelocity = fling))
        assertEquals(SheetStop.Lowest, place.settle(850f, velocity = -5000f, flingVelocity = fling))
        assertEquals(SheetStop.Full, place.settle(1800f, velocity = 5000f, flingVelocity = fling))
    }

    @Test
    fun theFlingSpeedIsTheCallersInItsPixels() {
        // The caller turns 400 dp/s into its pixels: 800 px/s on a 2x phone, 1600 px/s on a 4x phone.
        // The same 1500 px/s is a flick on the first and a slower release on the second.
        assertEquals(SheetStop.Full, place.settle(950f, velocity = 1500f, flingVelocity = 800f))
        assertEquals(SheetStop.Half, place.settle(950f, velocity = 1500f, flingVelocity = 1600f))
    }

    @Test
    fun aDragDownFromTheLowestStopClosesAClosableSheet() {
        // A flick down from the lowest stop, and a slow release nearer the bottom than the stop.
        assertEquals(SheetStop.Hidden, place.settle(300f, velocity = -5000f, flingVelocity = fling))
        assertEquals(SheetStop.Hidden, place.settle(120f, velocity = 0f, flingVelocity = fling))
        // A slow release just under the stop goes back to it.
        assertEquals(SheetStop.Lowest, place.settle(250f, velocity = 0f, flingVelocity = fling))
        // A sheet that is not closable stays at its lowest stop.
        val kept = sheetStops(lowest = 300f, half = 900f, full = 1800f, closable = false, minStep = 48f)
        assertEquals(SheetStop.Lowest, kept.settle(300f, velocity = -5000f, flingVelocity = fling))
        assertEquals(SheetStop.Lowest, kept.settle(100f, velocity = 0f, flingVelocity = fling))
    }

    @Test
    fun aTapOnTheHandleStepsLowestHalfFullHalf() {
        assertEquals(SheetStop.Half, place.afterTap(SheetStop.Lowest))
        assertEquals(SheetStop.Full, place.afterTap(SheetStop.Half))
        assertEquals(SheetStop.Half, place.afterTap(SheetStop.Full))
    }

    @Test
    fun aStopTooCloseUnderTheNextIsLeftOut() {
        // A short page: its end is 30 px over half, so half is left out and the tap goes to the top.
        val short = sheetStops(lowest = 300f, half = 900f, full = 930f, closable = true, minStep = 48f)
        assertEquals(listOf(SheetStop.Lowest, SheetStop.Full), short.stops)
        assertEquals(SheetStop.Full, short.afterTap(SheetStop.Lowest))
        assertEquals(SheetStop.Lowest, short.afterTap(SheetStop.Full))
        // A wish for half lands on the next stop up.
        assertEquals(SheetStop.Full, short.resolve(SheetStop.Half))
        assertEquals(930f, short.height(SheetStop.Half))
        // A page shorter than half: full is never higher than the page, half never higher than full.
        val shorter = sheetStops(lowest = 300f, half = 900f, full = 500f, closable = true, minStep = 48f)
        assertEquals(listOf(SheetStop.Lowest, SheetStop.Full), shorter.stops)
        assertEquals(500f, shorter.height(SheetStop.Full))
        // A short window: the lowest stop is not 48 px under half, so it is left out.
        val window = sheetStops(lowest = 300f, half = 320f, full = 640f, closable = true, minStep = 48f)
        assertEquals(listOf(SheetStop.Half, SheetStop.Full), window.stops)
        assertEquals(SheetStop.Half, window.resolve(SheetStop.Lowest))
    }

    @Test
    fun aSheetOfOneHeightHasOneStopAndATapKeepsIt() {
        val layers = sheetStops(lowest = 260f, half = null, full = null, closable = true, minStep = 48f)
        assertEquals(listOf(SheetStop.Lowest), layers.stops)
        assertEquals(SheetStop.Lowest, layers.afterTap(SheetStop.Lowest))
        assertNull(layers.expanded(SheetStop.Lowest))
        assertNull(layers.collapsed(SheetStop.Lowest))
        assertNull(sheetStateText(layers, SheetStop.Lowest))
        assertEquals(SheetStop.Hidden, layers.settle(260f, velocity = -5000f, flingVelocity = fling))
    }

    @Test
    fun theHandleSaysTheStateAndExpandsAndCollapsesOneStopAtATime() {
        assertEquals("Collapsed", sheetStateText(place, SheetStop.Lowest))
        assertEquals("Half open", sheetStateText(place, SheetStop.Half))
        assertEquals("Open", sheetStateText(place, SheetStop.Full))
        assertEquals(SheetStop.Half, place.expanded(SheetStop.Lowest))
        assertEquals(SheetStop.Full, place.expanded(SheetStop.Half))
        assertNull(place.expanded(SheetStop.Full))
        assertEquals(SheetStop.Half, place.collapsed(SheetStop.Full))
        assertEquals(SheetStop.Lowest, place.collapsed(SheetStop.Half))
        assertNull(place.collapsed(SheetStop.Lowest))
    }

    @Test
    fun aTrackHasItsLowestStopAndHalf() {
        val track = sheetStops(lowest = 220f, half = 700f, full = null, closable = true, minStep = 48f)
        assertEquals(listOf(SheetStop.Lowest, SheetStop.Half), track.stops)
        assertEquals(SheetStop.Half, track.resolve(SheetStop.Full))
        assertEquals(SheetStop.Lowest, track.afterTap(SheetStop.Half))
        assertEquals("Open", sheetStateText(track, SheetStop.Half))
    }
}
