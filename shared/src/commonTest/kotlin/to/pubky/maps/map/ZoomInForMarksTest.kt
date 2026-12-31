package to.pubky.maps.map

import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.test.runTest
import org.maplibre.compose.camera.CameraAnimation
import org.maplibre.compose.camera.CameraFit
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.config.LAYER_ZOOM_TARGET_EPS
import to.pubky.maps.config.reaches
import to.pubky.maps.search.CATEGORY_MARKS_MIN_ZOOM
import to.pubky.maps.search.marksTooFarForZoom
import kotlin.math.abs
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Tapping the zoom-in line under a kind of place's empty results keeps the uncovered map centred and preserves location follow on phones. */
class ZoomInForMarksTest {
    private class RecordingMap(
        override val viewSize: DpSize?,
        override var zoom: Double,
    ) : CameraMap {
        val updates = mutableListOf<CameraUpdate>()
        override val movedByGesture = false

        override fun screenPoint(position: Position): DpOffset = DpOffset(100.dp, 100.dp)

        override suspend fun animate(
            update: CameraUpdate,
            animation: CameraAnimation,
        ) {
            updates += update
            update.zoom?.let { zoom = it }
        }

        override suspend fun animateToBounds(
            bounds: BoundingBox,
            fit: CameraFit,
            animation: CameraAnimation,
        ) = Unit
    }

    private fun assertNear(
        expected: DpOffset,
        actual: DpOffset,
    ) = assertTrue(abs(expected.x.value - actual.x.value) < 0.01f && abs(expected.y.value - actual.y.value) < 0.01f, "$expected vs $actual")

    /** Where a point at [screen] before the zoom is drawn after it, with the camera moved to [centre]. */
    private fun afterZoom(
        screen: DpOffset,
        centre: DpOffset,
        size: DpSize,
        levels: Double,
    ): DpOffset {
        val scale = 2.0.pow(levels).toFloat()
        return DpOffset(
            x = size.width / 2 + (screen.x - centre.x) * scale,
            y = size.height / 2 + (screen.y - centre.y) * scale,
        )
    }

    @Test
    fun onATabletTheMiddleBesideThePanelStaysInPlace() {
        val size = DpSize(1280.dp, 800.dp)
        val room = resultsFitPadding(size, LayoutDirection.Ltr)
        val targetZoom = CATEGORY_MARKS_MIN_ZOOM + LAYER_ZOOM_TARGET_EPS
        val centre = zoomInCentre(size, room.left, room.top, room.right, room.bottom, fromZoom = 10.5, toZoom = targetZoom)
        val anchor = DpOffset((room.left + size.width - room.right) / 2, (room.top + size.height - room.bottom) / 2)
        assertTrue(centre.x > size.width / 2, "$centre: towards the map beside the panel")
        assertNear(anchor, afterZoom(anchor, centre, size, levels = targetZoom - 10.5))
    }

    @Test
    fun onARtlTabletThePanelPaddingIsMirroredToTheRight() {
        val size = DpSize(1280.dp, 800.dp)
        val ltr = resultsFitPadding(size, LayoutDirection.Ltr)
        val rtl = resultsFitPadding(size, LayoutDirection.Rtl)
        assertEquals(ltr.left, rtl.right)
        assertEquals(ltr.right, rtl.left)

        val targetZoom = CATEGORY_MARKS_MIN_ZOOM + LAYER_ZOOM_TARGET_EPS
        val centre = zoomInCentre(size, rtl.left, rtl.top, rtl.right, rtl.bottom, fromZoom = 10.5, toZoom = targetZoom)
        val anchor = DpOffset((rtl.left + size.width - rtl.right) / 2, (rtl.top + size.height - rtl.bottom) / 2)
        assertTrue(centre.x < size.width / 2, "$centre: towards the uncovered map on the left in RTL")
        assertNear(anchor, afterZoom(anchor, centre, size, levels = targetZoom - 10.5))
    }

    @Test
    fun withNothingCoveringTheMapItZoomsAroundTheMiddle() {
        val size = DpSize(412.dp, 915.dp)
        assertEquals(DpOffset(206.dp, 457.5.dp), zoomInCentre(size, 0.dp, 0.dp, 0.dp, 0.dp, fromZoom = 11.0, toZoom = 14.1))
    }

    @Test
    fun phoneZoomInTargetsSlightlyPastFourteenAndKeepsFollowingMyLocation() =
        runTest {
            val size = DpSize(412.dp, 915.dp)
            val map = RecordingMap(size, zoom = 11.0)
            val moves = CameraMoves(map)
            moves.toUser(Position(8.54, 47.37), 11.0)
            assertTrue(moves.following)
            map.updates.clear()

            zoomInForMarks(
                from = 11.0,
                viewportSize = size,
                direction = LayoutDirection.Ltr,
                screenToPosition = { error("phone zoom does not pan to a screen point") },
                moves = moves,
            )
            assertTrue(moves.following, "zooming in place on a phone keeps My location follow mode")
            val update = map.updates.single()
            assertNull(update.center)
            val targetZoom = assertNotNull(update.zoom)
            assertEquals(CATEGORY_MARKS_MIN_ZOOM + LAYER_ZOOM_TARGET_EPS, targetZoom, 1e-9)
            assertTrue((targetZoom - 1e-5) reaches CATEGORY_MARKS_MIN_ZOOM, "settling slightly short still reaches 14")
        }

    @Test
    fun wideScreenZoomInMovesBesideThePanelInLtrAndRtl() =
        runTest {
            val size = DpSize(1280.dp, 800.dp)
            var pickedOffset: DpOffset? = null
            val map = RecordingMap(size, zoom = 11.0)
            val moves = CameraMoves(map)
            moves.toUser(Position(8.54, 47.37), 11.0)
            assertTrue(moves.following)
            map.updates.clear()

            zoomInForMarks(
                from = 11.0,
                viewportSize = size,
                direction = LayoutDirection.Rtl,
                screenToPosition = { offset ->
                    pickedOffset = offset
                    Position(8.52, 47.37)
                },
                moves = moves,
            )
            assertFalse(moves.following, "panning beside the wide panel ends My location follow mode")
            assertTrue(assertNotNull(pickedOffset).x < size.width / 2)
            val update = map.updates.single()
            assertEquals(Position(8.52, 47.37), update.center)
            assertEquals(CATEGORY_MARKS_MIN_ZOOM + LAYER_ZOOM_TARGET_EPS, assertNotNull(update.zoom), 1e-9)
        }

    @Test
    fun settlingJustBelowFourteenAlreadyReachesCategoryMarksAndSkipsZoomIn() =
        runTest {
            val settledBelow = CATEGORY_MARKS_MIN_ZOOM - 5e-9
            assertFalse(marksTooFarForZoom(settledBelow))
            assertTrue(marksTooFarForZoom(13.99999))
            assertFalse(marksTooFarForZoom(CATEGORY_MARKS_MIN_ZOOM))

            val map = RecordingMap(DpSize(412.dp, 915.dp), zoom = settledBelow)
            val moves = CameraMoves(map)
            zoomInForMarks(
                from = settledBelow,
                viewportSize = map.viewSize,
                direction = LayoutDirection.Ltr,
                screenToPosition = { null },
                moves = moves,
            )
            assertTrue(map.updates.isEmpty())
        }

    @Test
    fun phoneZoomInWithLowestSheetKeepsScreenMiddleAndFollowingMyLocation() =
        runTest {
            val size = DpSize(412.dp, 915.dp)
            val map = RecordingMap(size, zoom = 11.0)
            val moves = CameraMoves(map)
            moves.toUser(Position(8.54, 47.37), 11.0)
            assertTrue(moves.following)
            map.updates.clear()

            zoomInForMarks(
                from = 11.0,
                viewportSize = size,
                direction = LayoutDirection.Ltr,
                screenToPosition = { error("screen middle is in view above Lowest sheet") },
                moves = moves,
                phoneRoom = DpRect(0.dp, 112.dp, 412.dp, 650.dp),
            )
            assertTrue(moves.following)
            val update = map.updates.single()
            assertNull(update.center)
            assertEquals(CATEGORY_MARKS_MIN_ZOOM + LAYER_ZOOM_TARGET_EPS, assertNotNull(update.zoom), 1e-9)
        }

    @Test
    fun phoneZoomInWithHalfSheetAnchorsInUncoveredMapAboveSheet() =
        runTest {
            val size = DpSize(412.dp, 915.dp)
            val room = DpRect(0.dp, 112.dp, 412.dp, 388.dp)
            val targetZoom = CATEGORY_MARKS_MIN_ZOOM + LAYER_ZOOM_TARGET_EPS
            var pickedOffset: DpOffset? = null
            val map = RecordingMap(size, zoom = 11.0)
            val moves = CameraMoves(map)
            moves.toUser(Position(8.54, 47.37), 11.0)
            assertTrue(moves.following)
            map.updates.clear()

            zoomInForMarks(
                from = 11.0,
                viewportSize = size,
                direction = LayoutDirection.Ltr,
                screenToPosition = { offset ->
                    pickedOffset = offset
                    Position(8.54, 47.38)
                },
                moves = moves,
                phoneRoom = room,
            )
            val anchor = DpOffset((room.left + room.right) / 2, (room.top + room.bottom) / 2)
            assertNear(anchor, afterZoom(anchor, assertNotNull(pickedOffset), size, levels = targetZoom - 11.0))
            assertFalse(moves.following)
            val update = map.updates.single()
            assertEquals(Position(8.54, 47.38), update.center)
            assertEquals(targetZoom, assertNotNull(update.zoom), 1e-9)
        }

    @Test
    fun phoneZoomInWithFullSheetDoesNotPanAboveTheSearchBar() =
        runTest {
            val size = DpSize(412.dp, 915.dp)
            val map = RecordingMap(size, zoom = 11.0)
            val moves = CameraMoves(map)
            moves.toUser(Position(8.54, 47.37), 11.0)
            map.updates.clear()

            for (room in listOf(
                DpRect(0.dp, 112.dp, 412.dp, 100.dp),
                DpRect(0.dp, 112.dp, 412.dp, 160.dp),
            )) {
                map.zoom = 11.0
                map.updates.clear()
                zoomInForMarks(
                    from = 11.0,
                    viewportSize = size,
                    direction = LayoutDirection.Ltr,
                    screenToPosition = { error("Full sheet leaves no room to anchor: $room") },
                    moves = moves,
                    phoneRoom = room,
                )
                assertTrue(moves.following)
                val update = map.updates.single()
                assertNull(update.center)
                assertEquals(CATEGORY_MARKS_MIN_ZOOM + LAYER_ZOOM_TARGET_EPS, assertNotNull(update.zoom), 1e-9)
            }

            map.zoom = 11.0
            map.updates.clear()
            zoomInForMarks(
                from = 11.0,
                viewportSize = size,
                direction = LayoutDirection.Ltr,
                screenToPosition = { null },
                moves = moves,
                phoneRoom = DpRect(0.dp, 112.dp, 412.dp, 388.dp),
            )
            assertTrue(moves.following)
            val fallbackUpdate = map.updates.single()
            assertNull(fallbackUpdate.center)
            assertEquals(CATEGORY_MARKS_MIN_ZOOM + LAYER_ZOOM_TARGET_EPS, assertNotNull(fallbackUpdate.zoom), 1e-9)
        }

    @Test
    fun overnightFitPaddingUsesMeasuredCardRoomAndScalesOnShortScreens() {
        val phone = DpSize(412.dp, 915.dp)
        // Large-font card taller than the old 280 dp constant: bottom uncovered ends at 515 dp -> 400 dp card+controls.
        val largeFontRoom = DpRect(left = 0.dp, top = 210.dp, right = 412.dp, bottom = 515.dp)
        val padding = resultsFitPadding(phone, LayoutDirection.Ltr, overnightView = true, room = largeFontRoom)
        assertEquals(424.dp, padding.calculateBottomPadding())
        assertEquals(234.dp, padding.calculateTopPadding())

        // Very short screen scales padding so top + bottom still leave room for the map.
        val shortPhone = DpSize(360.dp, 400.dp)
        val crampedRoom = DpRect(left = 0.dp, top = 180.dp, right = 360.dp, bottom = 210.dp)
        val scaled = resultsFitPadding(shortPhone, LayoutDirection.Ltr, overnightView = true, room = crampedRoom)
        assertTrue(scaled.calculateTopPadding() + scaled.calculateBottomPadding() <= 280.1.dp)
    }
}
