package to.pubky.maps.status

import kotlin.test.Test
import kotlin.test.assertEquals

class ServiceHealthTest {
    @Test
    fun tryAgainAsksTheOwnersOfThePartsMissingNow() {
        val health = ServiceHealth()
        val asked = mutableListOf<String>()
        health.whenTriedAgain(ServicePart.Homeserver) { asked += "homeserver" }
        health.whenTriedAgain(ServicePart.Pinakes) { asked += "places layer" }
        health.whenTriedAgain(ServicePart.Pinakes) { asked += "another owner" }
        health.whenTriedAgain(ServicePart.StreetPhotos) { asked += "photos" }
        health.failed(ServicePart.Pinakes)
        health.failed(ServicePart.Homeserver)
        health.tryAgain()
        assertEquals(setOf("homeserver", "places layer", "another owner"), asked.toSet())
        assertEquals(3, asked.size)
        // An answer takes the part out; it is not asked again.
        health.recovered(ServicePart.Homeserver)
        asked.clear()
        health.tryAgain()
        assertEquals(listOf("places layer", "another owner"), asked)
    }

    @Test
    fun nothingMissingAsksNothing() {
        val health = ServiceHealth()
        var asked = 0
        health.whenTriedAgain(ServicePart.Homeserver) { asked++ }
        health.tryAgain()
        assertEquals(0, asked)
    }
}
