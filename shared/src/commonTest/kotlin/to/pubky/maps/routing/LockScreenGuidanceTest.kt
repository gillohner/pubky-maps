package to.pubky.maps.routing

import to.pubky.maps.config.AppSettings
import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LockScreenGuidanceTest {
    private val origin = GeoPoint(47.3769, 8.5417)
    private val destination = GeoPoint(47.3702, 8.5450)
    private val route = Route(points = listOf(origin, destination), seconds = 120.0, meters = 800.0)

    private fun guiding(arrived: Boolean = false): Directions =
        Directions(
            placeUri = "osm:node/1",
            place = destination,
            mode = TravelMode.Car,
            from = null,
            status = RouteStatus.Found(route, server = "https://valhalla.example"),
            guiding = true,
            progress =
                RouteProgress(
                    segment = 0,
                    along = 100.0,
                    offBy = 0.0,
                    offRoute = false,
                    arrived = arrived,
                    nextStep = 0,
                    toNextStep = 100.0,
                    metersLeft = 700.0,
                    secondsLeft = 100.0,
                    ahead = 0.0,
                ),
            position = origin,
        )

    @Test
    fun shouldStartLockedGuidanceChecksEveryConditionOneByOne() {
        val active = guiding()
        val settingsOn = AppSettings(guidanceOnLockScreen = true)

        assertTrue(
            shouldStartLockedGuidance(
                directions = active,
                settings = settingsOn,
                serviceRunning = true,
                mainInFront = true,
                onMapDestination = true,
                deviceSecure = true,
            ),
        )

        // 1. Guidance missing or not guiding
        assertFalse(shouldStartLockedGuidance(null, settingsOn, true, true, true, true))
        assertFalse(shouldStartLockedGuidance(active.copy(guiding = false), settingsOn, true, true, true, true))

        // 2. Guidance already arrived
        assertFalse(shouldStartLockedGuidance(guiding(arrived = true), settingsOn, true, true, true, true))

        // 3. Setting off (or unread)
        assertFalse(shouldStartLockedGuidance(active, AppSettings(guidanceOnLockScreen = false), true, true, true, true))
        assertFalse(shouldStartLockedGuidance(active, null, true, true, true, true))

        // 4. Guidance service not running for this session
        assertFalse(shouldStartLockedGuidance(active, settingsOn, false, true, true, true))

        // 5. App not in front
        assertFalse(shouldStartLockedGuidance(active, settingsOn, true, false, true, true))

        // 6. Map screen not open
        assertFalse(shouldStartLockedGuidance(active, settingsOn, true, true, false, true))

        // 7. Phone has no secure lock screen
        assertFalse(shouldStartLockedGuidance(active, settingsOn, true, true, true, false))
    }

    @Test
    fun shouldKeepLockedGuidanceOpenRequiresActivePreArrivalGuidanceAndSettingOn() {
        val active = guiding()
        val settingsOn = AppSettings(guidanceOnLockScreen = true)

        assertTrue(shouldKeepLockedGuidanceOpen(active, settingsOn, serviceRunning = true))
        assertFalse(shouldKeepLockedGuidanceOpen(null, settingsOn, serviceRunning = true))
        assertFalse(shouldKeepLockedGuidanceOpen(active.copy(guiding = false), settingsOn, serviceRunning = true))
        assertFalse(shouldKeepLockedGuidanceOpen(guiding(arrived = true), settingsOn, serviceRunning = true))
        assertFalse(shouldKeepLockedGuidanceOpen(active, AppSettings(guidanceOnLockScreen = false), serviceRunning = true))
        assertFalse(shouldKeepLockedGuidanceOpen(active, null, serviceRunning = true))
        assertFalse(shouldKeepLockedGuidanceOpen(active, settingsOn, serviceRunning = false))
    }

    @Test
    fun shouldFinishOnResumeForUnlockRequiresInteractiveAndUnlockedKeyguard() {
        assertTrue(shouldFinishOnResumeForUnlock(interactive = true, keyguardLocked = false))
        assertFalse(shouldFinishOnResumeForUnlock(interactive = true, keyguardLocked = true))
        assertFalse(shouldFinishOnResumeForUnlock(interactive = false, keyguardLocked = false))
        assertFalse(shouldFinishOnResumeForUnlock(interactive = false, keyguardLocked = true))
    }
}
