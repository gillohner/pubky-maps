package to.pubky.maps.status

import kotlin.test.Test
import kotlin.test.assertEquals

class ServiceHealthTest {
    @Test
    fun tryAgainAsksTheOwnersOfThePartsMissingNow() {
        val health = ServiceHealth()
        val asked = mutableListOf<String>()
        health.whenTriedAgain(ServicePart.Homeserver) {
            asked += "homeserver"
            true
        }
        health.whenTriedAgain(ServicePart.Pinakes) {
            asked += "places layer"
            true
        }
        health.whenTriedAgain(ServicePart.Pinakes) {
            asked += "another owner"
            false
        }
        health.whenTriedAgain(ServicePart.StreetPhotos) {
            asked += "photos"
            true
        }
        health.failed(ServicePart.Pinakes)
        health.failed(ServicePart.Homeserver)
        health.tryAgain()
        // Every owner of a missing part is asked, also after one that asked.
        assertEquals(setOf("homeserver", "places layer", "another owner"), asked.toSet())
        assertEquals(3, asked.size)
        // An answer takes the part out; it is not asked again.
        health.recovered(ServicePart.Homeserver)
        asked.clear()
        health.tryAgain()
        assertEquals(listOf("places layer", "another owner"), asked)
    }

    @Test
    fun thePartsAskedWaitForTheirAnswer() {
        val health = ServiceHealth()
        health.whenTriedAgain(ServicePart.Homeserver) { true }
        health.whenTriedAgain(ServicePart.Pinakes) { true }
        health.failed(ServicePart.Homeserver)
        health.failed(ServicePart.Pinakes)
        health.tryAgain()
        assertEquals(setOf(ServicePart.Homeserver, ServicePart.Pinakes), health.retrying.value)
        // Failing again is an answer too: the part stays missing and is no longer awaited.
        health.failed(ServicePart.Homeserver)
        assertEquals(setOf(ServicePart.Pinakes), health.retrying.value)
        assertEquals(setOf(ServicePart.Homeserver, ServicePart.Pinakes), health.missing.value)
        health.recovered(ServicePart.Pinakes)
        assertEquals(emptySet(), health.retrying.value)
        assertEquals(setOf(ServicePart.Homeserver), health.missing.value)
    }

    @Test
    fun anAnswerBeforeTheOwnerReturnsIsNotAwaited() {
        val health = ServiceHealth()
        health.whenTriedAgain(ServicePart.Homeserver) {
            health.recovered(ServicePart.Homeserver)
            true
        }
        health.failed(ServicePart.Homeserver)
        health.tryAgain()
        assertEquals(emptySet(), health.retrying.value)
        assertEquals(emptySet(), health.missing.value)
    }

    @Test
    fun aPartNoOwnerCanAskIsTakenBack() {
        val health = ServiceHealth()
        // The page whose photos failed has closed: its owner has nothing to ask.
        health.whenTriedAgain(ServicePart.StreetPhotos) { false }
        health.failed(ServicePart.StreetPhotos)
        // A part reported by no owner at all.
        health.failed(ServicePart.Departures)
        health.tryAgain()
        assertEquals(emptySet(), health.missing.value)
        assertEquals(emptySet(), health.retrying.value)
    }

    @Test
    fun nothingMissingAsksNothing() {
        val health = ServiceHealth()
        var asked = 0
        health.whenTriedAgain(ServicePart.Homeserver) {
            asked++
            true
        }
        health.tryAgain()
        assertEquals(0, asked)
    }
}
