package to.pubky.maps.ui

import androidx.compose.animation.core.SpringSpec
import org.maplibre.compose.camera.CameraAnimation
import org.maplibre.compose.camera.CubicBezier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

/** The motion tokens hold the design's values: Material 3's standard springs, and the camera's three moves. */
class MotionTokensTest {
    private fun values(spec: SpringSpec<Float>) = spec.dampingRatio to spec.stiffness

    @Test
    fun theSpringsAreMaterialsStandardScheme() {
        assertEquals(0.9f to 700f, values(Motion.spatial()))
        assertEquals(0.9f to 1400f, values(Motion.spatialFast()))
        assertEquals(0.9f to 300f, values(Motion.spatialSlow()))
        assertEquals(1f to 1600f, values(Motion.effects()))
        assertEquals(1f to 3800f, values(Motion.effectsFast()))
    }

    /** Softer and less damped than the others: the one whose overshoot can be seen (about 1.5 %). */
    @Test
    fun aSheetSettlesWithASpringOfItsOwn() {
        assertEquals(0.8f to 380f, values(Motion.sheet()))
    }

    @Test
    fun theCameraEasesIntoPlaceAndFliesFurtherAway() {
        val easing = CubicBezier(0.2, 0.0, 0.0, 1.0)
        val toPlace = Motion.cameraToPlace as CameraAnimation.Ease
        assertEquals(350.milliseconds, toPlace.duration)
        assertEquals(easing, toPlace.easing)
        val toFit = Motion.cameraToFit as CameraAnimation.Ease
        assertEquals(500.milliseconds, toFit.duration)
        assertEquals(easing, toFit.easing)
        assertEquals(600.milliseconds, (Motion.cameraFly(far = false) as CameraAnimation.Fly).duration)
        assertEquals(1200.milliseconds, (Motion.cameraFly(far = true) as CameraAnimation.Fly).duration)
    }
}
