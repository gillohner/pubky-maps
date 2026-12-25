package to.pubky.maps.net

import io.ktor.client.plugins.pluginOrNull
import to.pubky.maps.offline.offlineHttpClient
import to.pubky.maps.offline.overpassHttpClient
import to.pubky.maps.offline.regions.regionHttpClient
import to.pubky.maps.osm.osmHttpClient
import to.pubky.maps.place.departuresHttpClient
import to.pubky.maps.routing.routingHttpClient
import to.pubky.maps.routing.transitHttpClient
import to.pubky.maps.search.searchHttpClient
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * Every client of the map's services, as the app makes it, carries the Offline mode gate (except
 * the region and offline download clients, which the user starts) and the response size cap.
 */
class OfflineModeClientsTest {
    @Test
    fun theServicesClientsAreGated() {
        for (client in listOf(
            searchHttpClient("t"),
            routingHttpClient("t"),
            transitHttpClient("t"),
            overpassHttpClient("t"),
            osmHttpClient("t"),
            departuresHttpClient("t"),
        )) {
            assertNotNull(client.pluginOrNull(OfflineModeGate))
            assertNotNull(client.pluginOrNull(ResponseSizeLimit))
        }
        assertNull(regionHttpClient("t").pluginOrNull(OfflineModeGate))
        assertNull(offlineHttpClient("t").pluginOrNull(OfflineModeGate))
        assertNotNull(offlineHttpClient("t").pluginOrNull(ResponseSizeLimit))
    }
}
