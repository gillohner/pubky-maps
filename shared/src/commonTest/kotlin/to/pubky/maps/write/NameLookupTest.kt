package to.pubky.maps.write

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceFixtures
import to.pubky.maps.place.parsePinakesCards
import to.pubky.maps.search.SourceAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val KUNSTHAUS = "https://www.openstreetmap.org/relation/3768127"
private const val SCHOBER = "https://www.openstreetmap.org/node/270803095"
private const val UNKNOWN = "https://www.openstreetmap.org/node/1"

/** The names round's lookup: the cards of many places in one Pinakes request. */
class NameLookupTest {
    private val lookup = parsePinakesCards(PlaceFixtures.read("pinakes-lookup-zurich.json"))

    @Test
    fun aCardSettlesTheLinksThatAreItsUriOrItsRefs() {
        val asked = listOf(KUNSTHAUS, UNKNOWN, "https://openstreetmap.org/node/270803095", "https://osm.org/node/270803095")

        val settled = settledCards(asked, lookup)

        assertEquals("Kunsthaus", settled.getValue(KUNSTHAUS).name)
        assertEquals("Conditorei schober", settled.getValue("https://openstreetmap.org/node/270803095").name)
        // Not known, or under a spelling the card does not list: read on its own.
        assertEquals(setOf(KUNSTHAUS, "https://openstreetmap.org/node/270803095"), settled.keys)
    }

    @Test
    fun aLinkPinakesWouldRefuseIsLeftOutOfTheLookup() {
        assertTrue(lookupTakes(KUNSTHAUS))
        assertTrue(lookupTakes("pubky://8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo/pub/x"))
        assertFalse(lookupTakes("www.openstreetmap.org/node/1"))
        assertFalse(lookupTakes("https://example.org/" + "é".repeat(1020)))
        assertTrue(lookupTakes("https://example.org/" + "a".repeat(2028)))
        assertFalse(lookupTakes("https://example.org/" + "a".repeat(2029)))
    }

    @Test
    fun theRoundReadsOnItsOwnOnlyWhatTheLookupDidNotSettle() =
        runTest {
            val readAlone = mutableListOf<String>()
            val cards =
                object : PlaceCards {
                    override suspend fun card(place: String): SourceAnswer<PlaceCardInfo?> {
                        readAlone += place
                        return SourceAnswer.Answered(null, "p")
                    }

                    override suspend fun cards(places: List<String>) = SourceAnswer.Answered(settledCards(places, lookup), "p")
                }

            val reads = readNames(listOf(KUNSTHAUS, UNKNOWN, SCHOBER), cards)

            assertEquals(listOf(UNKNOWN), readAlone)
            assertEquals(CardName("Kunsthaus", lookup[0].point), reads.names.getValue(KUNSTHAUS))
            assertEquals("Conditorei schober", reads.names.getValue(SCHOBER).name)
            assertEquals(CardName(null, null), reads.names.getValue(UNKNOWN))
            assertFalse(reads.down)
        }

    @Test
    fun aReadThatFailsAfterTheLookupAnsweredHoldsBackNoOtherRead() =
        runTest {
            val others = List(5) { "https://www.openstreetmap.org/node/${it + 10}" }
            val readAlone = mutableListOf<String>()
            val cards =
                object : PlaceCards {
                    override suspend fun card(place: String): SourceAnswer<PlaceCardInfo?> {
                        readAlone += place
                        // The first one fails on its own (a timeout) before the two read with it are answered.
                        if (place == others[0]) {
                            delay(1)
                            return SourceAnswer.Unreachable
                        }
                        delay(10)
                        return SourceAnswer.Answered(null, "p")
                    }

                    override suspend fun cards(places: List<String>) = SourceAnswer.Answered(settledCards(places, lookup), "p")
                }

            val reads = readNames(listOf(KUNSTHAUS) + others, cards)

            // Pinakes answered the lookup, so it is not taken to be down before any read was answered.
            assertEquals(others, readAlone)
            assertEquals(setOf(others[0]), reads.failed)
            assertFalse(reads.down)
        }

    @Test
    fun aLookupThatThrowsLeavesEachPlaceToItsOwnRead() =
        runTest {
            val readAlone = mutableListOf<String>()
            val cards =
                object : PlaceCards {
                    override suspend fun card(place: String): SourceAnswer<PlaceCardInfo?> {
                        readAlone += place
                        return SourceAnswer.Answered(lookup.first { it.uri == place }, "p")
                    }

                    override suspend fun cards(places: List<String>): SourceAnswer<Map<String, PlaceCardInfo>> = error("broken")
                }

            val reads = readNames(listOf(KUNSTHAUS, SCHOBER), cards)

            assertEquals(listOf(KUNSTHAUS, SCHOBER), readAlone)
            assertEquals("Kunsthaus", reads.names.getValue(KUNSTHAUS).name)
        }

    @Test
    fun aLookupNoServerAnsweredCountsAsTheFirstFailedRead() =
        runTest {
            val readAlone = mutableListOf<String>()
            val cards =
                object : PlaceCards {
                    override suspend fun card(place: String): SourceAnswer<PlaceCardInfo?> {
                        readAlone += place
                        return SourceAnswer.Unreachable
                    }

                    override suspend fun cards(places: List<String>) = SourceAnswer.Unreachable
                }
            val places = List(6) { "https://www.openstreetmap.org/node/${it + 10}" }

            val reads = readNames(places, cards)

            // Pinakes is down: the lookup and two reads, three requests as before the lookup.
            assertEquals(places.take(2), readAlone)
            assertTrue(reads.down)
        }

    @Test
    fun anAnsweredLookupThatSettledNothingStillTellsPinakesIsUp() =
        runTest {
            val cards =
                object : PlaceCards {
                    override suspend fun card(place: String): SourceAnswer<PlaceCardInfo?> = SourceAnswer.Unreachable

                    override suspend fun cards(places: List<String>) = SourceAnswer.Answered(emptyMap<String, PlaceCardInfo>(), "p")
                }

            val reads = readNames(listOf(UNKNOWN), cards)

            // The one link failed on its own: asked again after the others, not Pinakes down.
            assertEquals(setOf(UNKNOWN), reads.failed)
            assertFalse(reads.down)
        }

    @Test
    fun aLinksOwnCardWinsOverAnotherCardThatListsIt() {
        val root = lookup[0].copy(refs = listOf(KUNSTHAUS, SCHOBER))

        val settled = settledCards(listOf(KUNSTHAUS, SCHOBER), listOf(root, lookup[1]))

        assertEquals("Conditorei schober", settled.getValue(SCHOBER).name)
    }
}
