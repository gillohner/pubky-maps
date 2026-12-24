package to.pubky.maps.place

import kotlinx.coroutines.test.runTest
import to.pubky.maps.account.CoreFailure
import to.pubky.maps.core.PubkyMapsCore
import to.pubky.maps.core.defaultCoreConfig
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RealCoreFollowedPlacesTest {
    @Test
    fun coreNormalizesPlaceUrisAndRejectsInvalidUserKeys() =
        runTest {
            val core = PubkyMapsCore.create(defaultCoreConfig())
            try {
                val reader = UniffiFollowedPlaceReader { core }
                assertEquals("https://www.openstreetmap.org/node/42", reader.normalizeUri("https://osm.org/node/42"))
                assertFailsWith<CoreFailure.Other> {
                    reader.scanUser("not-a-valid-key", 10, null, 10, 4_000)
                }
            } finally {
                core.close()
            }
        }
}
