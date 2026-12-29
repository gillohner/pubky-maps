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

    @Test
    fun aPartIsMissingWhileAnyOfItsReportersHasAnOutage() {
        val health = ServiceHealth()
        val page = Any()
        val layer = Any()
        health.failed(ServicePart.StreetPhotos, reporter = page)
        health.failed(ServicePart.StreetPhotos, reporter = layer)
        // The page recovers or closes: the layer still finds no server.
        health.recovered(ServicePart.StreetPhotos, reporter = page)
        assertEquals(setOf(ServicePart.StreetPhotos), health.missing.value)
        // Taking back twice, or for a reporter that named nothing, changes nothing.
        health.recovered(ServicePart.StreetPhotos, reporter = page)
        health.recovered(ServicePart.StreetPhotos, reporter = Any())
        assertEquals(setOf(ServicePart.StreetPhotos), health.missing.value)
        health.recovered(ServicePart.StreetPhotos, reporter = layer)
        assertEquals(emptySet(), health.missing.value)
        // A part's only reporter leaves the key out, as before.
        health.failed(ServicePart.Search)
        health.recovered(ServicePart.Search)
        assertEquals(emptySet(), health.missing.value)
    }

    @Test
    fun aPartNoReporterCanAskIsTakenBackForAllOfThem() {
        val health = ServiceHealth()
        health.whenTriedAgain(ServicePart.StreetPhotos) { false }
        health.failed(ServicePart.StreetPhotos, reporter = "page")
        health.failed(ServicePart.StreetPhotos, reporter = "layer")
        health.tryAgain()
        assertEquals(emptySet(), health.missing.value)
        assertEquals(emptySet(), health.retrying.value)
    }

    @Test
    fun aPartWaitsForTryAgainUntilEveryReporterHasAnswered() {
        val health = ServiceHealth()
        health.whenTriedAgain(ServicePart.StreetPhotos) { true }
        health.failed(ServicePart.StreetPhotos, reporter = "layer")
        health.tryAgain()
        assertEquals(setOf(ServicePart.StreetPhotos), health.retrying.value)
        // A place page that never failed opens and closes: the layer has not answered yet.
        health.recovered(ServicePart.StreetPhotos, reporter = "page")
        assertEquals(setOf(ServicePart.StreetPhotos), health.retrying.value)
        health.recovered(ServicePart.StreetPhotos, reporter = "layer")
        assertEquals(emptySet(), health.missing.value)
        assertEquals(emptySet(), health.retrying.value)
    }

    @Test
    fun busyMarksRateLimitedPartWithoutClaimingRetryingAndClearsOnRecoveryOrFailure() {
        val health = ServiceHealth()
        health.whenTriedAgain(ServicePart.Pinakes) {
            health.busy(ServicePart.Pinakes)
            true
        }
        health.failed(ServicePart.Pinakes)
        health.tryAgain()
        assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
        assertEquals(emptySet(), health.retrying.value)
        assertEquals(setOf(ServicePart.Pinakes), health.busy.value)

        // A real retry that actually failed clears busy so the panel can report "Still no answer".
        health.failed(ServicePart.Pinakes)
        assertEquals(emptySet(), health.busy.value)

        health.tryAgain()
        assertEquals(setOf(ServicePart.Pinakes), health.busy.value)
        health.recovered(ServicePart.Pinakes)
        assertEquals(emptySet(), health.missing.value)
        assertEquals(emptySet(), health.busy.value)
    }

    @Test
    fun busyClearsWhenItsReportingOwnerRecoversEvenIfAnotherReporterRemains() {
        val health = ServiceHealth()
        val layer = Any()
        val link = Any()
        health.failed(ServicePart.Pinakes, reporter = layer)
        health.failed(ServicePart.Pinakes, reporter = link)
        health.busy(ServicePart.Pinakes, reporter = layer)
        assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
        assertEquals(setOf(ServicePart.Pinakes), health.busy.value)

        // The layer turns off while the link outage stays: busy clears with its owner.
        health.recovered(ServicePart.Pinakes, reporter = layer)
        assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
        assertEquals(emptySet(), health.busy.value)

        // Clearing the link reporter leaves busy intact when the layer still owns the cooldown.
        health.failed(ServicePart.Pinakes, reporter = layer)
        health.busy(ServicePart.Pinakes, reporter = layer)
        health.recovered(ServicePart.Pinakes, reporter = link)
        assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
        assertEquals(setOf(ServicePart.Pinakes), health.busy.value)
    }

    @Test
    fun cancelRetryClearsRetryingWithoutChangingMissingOrBusy() {
        val health = ServiceHealth()
        val layer = Any()
        val link = Any()
        health.whenTriedAgain(ServicePart.Pinakes) { true }
        health.failed(ServicePart.Pinakes, reporter = layer)
        health.failed(ServicePart.Pinakes, reporter = link)
        health.tryAgain()
        assertEquals(setOf(ServicePart.Pinakes), health.retrying.value)

        // Ending a retry early drops Pinakes from retrying while preserving missing.
        health.cancelRetry(ServicePart.Pinakes)
        assertEquals(emptySet(), health.retrying.value)
        assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
        assertEquals(emptySet(), health.busy.value)

        // Does not disturb busy when called while a reporter already marked the part busy.
        health.busy(ServicePart.Pinakes, reporter = link)
        health.cancelRetry(ServicePart.Pinakes)
        assertEquals(emptySet(), health.retrying.value)
        assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
        assertEquals(setOf(ServicePart.Pinakes), health.busy.value)
    }
}
