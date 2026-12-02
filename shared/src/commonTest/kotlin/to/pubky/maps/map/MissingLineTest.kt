package to.pubky.maps.map

import to.pubky.maps.status.ServicePart
import kotlin.test.Test
import kotlin.test.assertEquals

class MissingLineTest {
    @Test
    fun oneMissingPartIsItsText() {
        assertEquals("Can't reach your homeserver", missingLine(setOf(ServicePart.Homeserver)))
    }

    @Test
    fun partsComeInAFixedOrderAndTheSpaceBeforeEachDotDoesNotBreak() {
        assertEquals(
            "Can't reach your homeserver\u00A0· Can't reach Pinakes\u00A0· Search is offline",
            missingLine(setOf(ServicePart.Search, ServicePart.Homeserver, ServicePart.Pinakes)),
        )
    }
}
