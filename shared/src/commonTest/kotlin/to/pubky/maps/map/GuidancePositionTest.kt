package to.pubky.maps.map

import org.maplibre.compose.location.LocationAccuracyAuthorization
import org.maplibre.compose.location.LocationPermission
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** What guidance says when the map cannot follow the user. */
class GuidancePositionTest {
    private val precise = LocationPermission.Granted(LocationAccuracyAuthorization.Precise)

    private fun trouble(
        permission: LocationPermission = precise,
        unavailable: Boolean = false,
        quietFor: Duration = 1.seconds,
    ) = positionTrouble(permission, unavailable, quietFor)

    @Test
    fun aPositionEverySecondIsNoTrouble() {
        assertNull(trouble())
        assertNull(trouble(LocationPermission.Granted(accuracy = null)))
        assertNull(trouble(quietFor = NO_SIGNAL_AFTER - 1.seconds))
    }

    @Test
    fun onlyApproximateLocationIsSaidAlsoRightAfterAPosition() {
        val approximate = LocationPermission.Granted(LocationAccuracyAuthorization.Approximate)
        assertEquals(PositionTrouble.Approximate, trouble(approximate, quietFor = Duration.ZERO))
    }

    @Test
    fun locationOffComesBeforeApproximateWhichAloneWouldNotHelp() {
        val approximate = LocationPermission.Granted(LocationAccuracyAuthorization.Approximate)
        assertEquals(PositionTrouble.LocationOff, trouble(approximate, unavailable = true))
    }

    @Test
    fun accessOffLocationOffAndNoSignalAreToldApart() {
        assertEquals(PositionTrouble.AccessOff, trouble(LocationPermission.NotGranted(canRequest = false), unavailable = true))
        assertEquals(PositionTrouble.LocationOff, trouble(unavailable = true, quietFor = NO_SIGNAL_AFTER))
        assertEquals(PositionTrouble.NoSignal, trouble(quietFor = NO_SIGNAL_AFTER))
    }

    @Test
    fun tunnelEstimatedShowsAboveNoSignalAndOutsideGapStaysQuietUntilTimeout() {
        assertEquals(
            PositionTrouble.TunnelEstimated,
            positionTrouble(
                precise,
                unavailable = false,
                quietFor = 45.seconds,
                tunnelEstimated = true,
            ),
        )
        assertNull(
            positionTrouble(
                precise,
                unavailable = false,
                quietFor = 8.seconds,
                estimatingOutside = true,
            ),
        )
        assertEquals(
            PositionTrouble.NoSignal,
            positionTrouble(
                precise,
                unavailable = false,
                quietFor = NO_SIGNAL_AFTER,
                waitingAtTunnelEnd = true,
            ),
        )
    }
}
