package to.pubky.maps.settings

import to.pubky.maps.config.Service
import kotlin.test.Test
import kotlin.test.assertEquals

/** Server lists shows every list the user can edit, each once. */
class ServersScreenGroupsTest {
    @Test
    fun everyListedServiceIsInExactlyOneGroup() {
        val grouped = serviceGroups.flatMap { it.second }
        assertEquals(Service.listed.toSet(), grouped.toSet())
        assertEquals(grouped.size, grouped.toSet().size, "a list shown twice")
    }

    @Test
    fun theLayersPanelsListsAreTheirOwnGroup() {
        assertEquals(
            listOf(Service.Terrain, Service.Satellite, Service.Transit, Service.Cycling, Service.Hiking, Service.BtcMap, Service.OpenMeteo),
            serviceGroups.single { it.first == "Map layers" }.second,
        )
    }
}
